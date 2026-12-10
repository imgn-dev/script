package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of a `match` compiled from its decision tree (milestone 4 design 7.7): switches on tags and literals,
/// no path for a value a complete match cannot see, and each arm's body and guard once. The classes are verified
/// and audited; they are not loaded.
class MatchBytecodeTest {

    private static final String OUTCOME = "enum Outcome { Hit(i32), Heal(i32), Miss, Taunt(string) }\n";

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

    private static CodeModel codeOf(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GlobalScope.EMPTY.javaClasses())
                        .verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GlobalScope.EMPTY.javaClasses()))
                .isEmpty();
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

    private static long callsOf(CodeModel code, String name) {
        return instructionsOf(code, InvokeInstruction.class).stream()
                .filter(invoke -> invoke.name().equalsString(name))
                .count();
    }
}
