package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.patterns.CellFixtures;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of a `match` compiled from its decision tree (milestone 4 design 7.7): switches on tags and literals,
/// no path for a value a complete match cannot see, each arm's body and guard once, type and Java enum tests, and
/// `f32` and `string` tests.
/// The classes are verified and audited; they are not loaded.
class MatchBytecodeTest {

    private static final String OUTCOME = "enum Outcome { Hit(i32), Heal(i32), Miss, Taunt(string) }\n";

    /// A scope declaring a sealed interface whose permitted classes are all declared, and a Java enum.
    private static final GlobalScope JAVA_TYPES = TypeFixtures.scopeDeclaring(
            CellFixtures.SHAPE, CellFixtures.CIRCLE, CellFixtures.SQUARE, CellFixtures.TRIANGLE, TypeFixtures.COMPASS);

    @Test
    void theTagsOfASumTypeAreATableSwitch() {
        var code = codeOf(OUTCOME + """
                fn f(o: Outcome) -> i32 {
                    return match o { Outcome.Hit(n) => n, Outcome.Heal(n) => -n, Outcome.Miss => 0, _ => 1 };
                }
                """);

        var switches = instructionsOf(code, TableSwitchInstruction.class);
        assertThat(switches).hasSize(1);
        assertThat(switches.getFirst().lowValue()).isZero();
        assertThat(instructionsOf(code, LookupSwitchInstruction.class)).isEmpty();
    }

    @Test
    void sparseLiteralsAreALookupSwitch() {
        var code = codeOf("fn f(n: i32) -> i32 { return match n { 1 => 1, 1000 => 2, 100000 => 3, _ => 0 }; }");

        assertThat(instructionsOf(code, LookupSwitchInstruction.class)).hasSize(1);
        assertThat(instructionsOf(code, TableSwitchInstruction.class)).isEmpty();
    }

    @Test
    void denseLiteralsAreATableSwitch() {
        var code = codeOf("fn f(n: i32) -> i32 { return match n { 1 => 1, 2 => 2, 3 => 3, 5 => 5, _ => 0 }; }");

        var switches = instructionsOf(code, TableSwitchInstruction.class);
        assertThat(switches).hasSize(1);
        assertThat(switches.getFirst().lowValue()).isEqualTo(1);
        assertThat(switches.getFirst().highValue()).isEqualTo(5);
        assertThat(instructionsOf(code, LookupSwitchInstruction.class)).isEmpty();
    }

    @Test
    void aMatchNeedsNoInvokeDynamic() {
        var code = codeOf(OUTCOME + """
                fn f(o: Option<Outcome>, n: i32) -> i32 {
                    let a = match o { Some(Outcome.Hit(x)) if x > 2 => x, Some(Outcome.Heal(_) | Outcome.Miss) => 1,
                        Some(_) => 2, None => 3 };
                    let b = match n { 0..=9 => 1, 10 | 20 => 2, _ => 3 };
                    if let Some(Outcome.Taunt(t)) = o { return t.length; }
                    return a + b;
                }
                """);

        assertThat(opcodesOf(code)).doesNotContain(Opcode.INVOKEDYNAMIC);
    }

    /// A complete match has no default path: the last case of a tag switch is its default, and nothing throws.
    @Test
    void aCompleteMatchHasNoPathForOtherValues() {
        var code = codeOf(OUTCOME + """
                fn f(o: Outcome) -> i32 {
                    return match o {
                        Outcome.Hit(n) => n, Outcome.Heal(n) => -n, Outcome.Miss => 0, Outcome.Taunt(_) => 1,
                    };
                }
                """);

        var switches = instructionsOf(code, TableSwitchInstruction.class);
        assertThat(switches).hasSize(1);
        assertThat(switches.getFirst().cases()).hasSize(3);
        assertThat(opcodesOf(code)).doesNotContain(Opcode.ATHROW);
    }

    @Test
    void anArmThatSeveralPathsReachHasItsBodyAndGuardOnce() {
        var code = codeOf(OUTCOME + """
                fn mark(n: i32) -> i32 { return n; }
                fn guard(n: i32) -> bool { return n > 0; }
                fn f(o: Outcome) -> i32 {
                    return match o {
                        Outcome.Hit(n) | Outcome.Heal(n) if guard(n) => mark(1),
                        Outcome.Miss | Outcome.Hit(_) => mark(2),
                        _ => mark(3),
                    };
                }
                """);

        assertThat(callsOf(code, "mark")).isEqualTo(3);
        assertThat(callsOf(code, "guard")).isEqualTo(1);
    }

    /// The type patterns of a sealed interface are tested with `instanceof` in arm order, but the last, whose cell
    /// is the only one left: each binding is stored after a `checkcast` to its class.
    @Test
    void typePatternsAreInstanceofTestsAndTheLastCellIsTakenWithoutATest() {
        var code = codeOf(JAVA_TYPES, """
                fn f(shape: Shape) -> i32 {
                    return match shape { Circle c => 1, Square s => 2, Triangle t => 3 };
                }
                """);

        assertThat(typeChecks(code, Opcode.INSTANCEOF))
                .containsExactly(className(CellFixtures.Circle.class), className(CellFixtures.Square.class));
        assertThat(typeChecks(code, Opcode.CHECKCAST))
                .containsExactlyInAnyOrder(
                        className(CellFixtures.Circle.class),
                        className(CellFixtures.Square.class),
                        className(CellFixtures.Triangle.class));
        assertThat(opcodesOf(code)).doesNotContain(Opcode.ATHROW);
    }

    /// The constants of a Java enum are compared by identity with their static fields, in arm order; when the arms
    /// list every constant, the last is taken without a test.
    @Test
    void enumConstantsAreReadWithGetstaticAndComparedByIdentity() {
        var code = codeOf(JAVA_TYPES, """
                fn f(compass: Compass) -> i32 {
                    return match compass { Compass.NORTH => 1, Compass.SOUTH => 2 };
                }
                """);

        var reads = instructionsOf(code, FieldInstruction.class);
        assertThat(reads).hasSize(1);
        assertThat(reads.getFirst().opcode()).isEqualTo(Opcode.GETSTATIC);
        assertThat(reads.getFirst().name().stringValue()).isEqualTo("NORTH");
        assertThat(reads.getFirst().owner().asInternalName()).isEqualTo(className(TypeFixtures.Compass.class));
        assertThat(opcodesOf(code)).contains(Opcode.IF_ACMPNE).doesNotContain(Opcode.ATHROW);
    }

    /// More than two `string` literals are a `lookupswitch` on their hash codes, then an `equals` test per literal in
    /// its bucket: `"Aa"` and `"BB"` share a bucket.
    @Test
    void threeStringLiteralsAreASwitchOnTheirHashCodes() {
        var code = codeOf("""
                fn f(s: string) -> i32 { return match s { "Aa" => 1, "BB" => 2, "north" => 3, _ => 0 }; }
                """);

        assertThat(callsOf(code, "hashCode")).isEqualTo(1);
        var switches = instructionsOf(code, LookupSwitchInstruction.class);
        assertThat(switches).hasSize(1);
        assertThat(switches.getFirst().cases())
                .extracting(SwitchCase::caseValue)
                .containsExactly("Aa".hashCode(), "north".hashCode());
        assertThat(callsOf(code, "equals")).isEqualTo(3);
    }

    @Test
    void twoStringLiteralsAreAChainOfEqualsTests() {
        var code = codeOf("fn f(s: string) -> i32 { return match s { \"north\" => 1, \"south\" => 2, _ => 0 }; }");

        assertThat(callsOf(code, "equals")).isEqualTo(2);
        assertThat(callsOf(code, "hashCode")).isZero();
        assertThat(instructionsOf(code, LookupSwitchInstruction.class)).isEmpty();
    }

    @Test
    void aStringRangeComparesAtEachBound() {
        var code = codeOf("fn f(s: string) -> i32 { return match s { \"a\"..\"n\" => 1, _ => 0 }; }");

        assertThat(callsOf(code, "compareTo")).isEqualTo(2);
    }

    /// Only the zeros, which IEEE equality does not tell apart, call `Floats.identical`; other literals compare
    /// with `fcmpl`, and `f32.nan` compares the value with itself.
    @Test
    void onlyZeroLiteralsCallTheIdentityRule() {
        var code = codeOf("""
                fn f(x: f32) -> i32 {
                    return match x { 0.0 => 1, -0.0 => 2, 1.5 => 3, f32.nan => 4, 2.0..3.0 => 5, _ => 0 };
                }
                """);

        assertThat(callsOf(code, "identical")).isEqualTo(2);
        assertThat(opcodesOf(code)).contains(Opcode.FCMPL, Opcode.FCMPG);
    }

    @Test
    void floatLiteralsOtherThanZerosNeedNoCall() {
        var code = codeOf("fn f(x: f32) -> i32 { return match x { 1.5 => 1, f32.nan => 2, _ => 0 }; }");

        assertThat(instructionsOf(code, InvokeInstruction.class)).isEmpty();
    }

    private static CodeModel codeOf(String text) {
        return codeOf(GlobalScope.EMPTY, text);
    }

    private static CodeModel codeOf(GlobalScope scope, String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", scope);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(scope.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, scope.javaClasses())).isEmpty();
        return ClassFile.of().parse(bytes).methods().stream()
                .filter(method -> method.methodName().equalsString("f"))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    private static <T> List<T> instructionsOf(CodeModel code, Class<T> kind) {
        return code.elementStream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private static List<Opcode> opcodesOf(CodeModel code) {
        return instructionsOf(code, Instruction.class).stream()
                .map(Instruction::opcode)
                .toList();
    }

    /// Returns the internal names of the classes of the type checks of `code` of opcode `opcode`, in order.
    private static List<String> typeChecks(CodeModel code, Opcode opcode) {
        return instructionsOf(code, TypeCheckInstruction.class).stream()
                .filter(check -> check.opcode() == opcode)
                .map(check -> check.type().asInternalName())
                .toList();
    }

    private static String className(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static long callsOf(CodeModel code, String name) {
        return instructionsOf(code, InvokeInstruction.class).stream()
                .filter(invoke -> invoke.name().equalsString(name))
                .count();
    }
}
