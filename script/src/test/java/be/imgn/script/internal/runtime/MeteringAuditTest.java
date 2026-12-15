package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class MeteringAuditTest {

    private static final ClassDesc CLASS = ClassDesc.of("audited.Unit");

    private static final MethodTypeDesc VOID_TYPE = MethodTypeDesc.of(ConstantDescs.CD_void);

    /// The depth units of the frame of each method these tests build, of at most 13 local and stack slots.
    private static final int FRAME_UNITS = 2;

    /// A module whose functions take each metered form: recursion, an exported function, a loop of each kind,
    /// charged before it starts or in chunks, a heavy branch, a `match` and the helpers of a collection's equality
    /// and text form.
    private static final String MODULE = """
            struct Point { x: i32, y: i32 }
            fn work(k: i32) -> i32 {
                var total = k;
                total = total * 31 + k * 7 + (total / 3) * (k % 5) + (total ^ k) * 13 + (total + k) * (total - k);
                total = total * 31 + k * 7 + (total / 3) * (k % 5) + (total ^ k) * 13 + (total + k) * (total - k);
                total = total * 31 + k * 7 + (total / 3) * (k % 5) + (total ^ k) * 13 + (total + k) * (total - k);
                return total;
            }
            fn down(n: i32) -> i32 {
                if n > 0 {
                    return down(n - 1) + 1;
                }
                return 0;
            }
            export fn run(k: i32) -> i32 {
                var sum = down(k);
                if k > 1 {
                    sum += work(k) + work(k + 1) + work(k + 2);
                }
                while sum < 10 {
                    sum += 1;
                }
                for i in 0..k {
                    sum += i;
                }
                for i in 0..=k {
                    if i == 2 {
                        break;
                    }
                    sum += i;
                }
                let points = [Point { x: k, y: 1 }];
                for point in points {
                    sum += point.x;
                }
                let named = [1: "a"];
                for key, name in named {
                    sum += key;
                }
                if points == [Point { x: 1, y: 1 }] {
                    print("${named}");
                }
                return match sum {
                    0 => 1,
                    1..10 => 2,
                    otherwise => 3,
                };
            }
            print(run(3));
            """;

    @Test
    void aMeteredClassOfTheCompilerHasNoViolation() {
        var compiled = Compiler.compile(
                Source.of("audited.script", MODULE),
                "audited",
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION.withMetering(true));

        assertThat(compiled.diagnostics()).isEmpty();
        assertThat(compiled.classes())
                .isNotEmpty()
                .allSatisfy(generated -> assertThat(MeteringAudit.violations(generated.classBytes()))
                        .isEmpty());
    }

    @Test
    void anEnterAfterAnotherCallIsReported() {
        var violations = MeteringAudit.violations(classWith("late", ClassFile.ACC_PUBLIC, code -> {
            charge(code, 1);
            enter(code, 1);
            leave(code);
            code.return_();
        }));

        assertThat(violations).containsExactly("late: Meter.enter is not its first call");
    }

    @Test
    void aReturnWithoutLeaveIsReported() {
        var violations = MeteringAudit.violations(classWith("leaky", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            var other = code.newLabel();
            code.iconst_1();
            code.ifeq(other);
            leave(code);
            code.return_();
            code.labelBinding(other);
            code.return_();
        }));

        assertThat(violations).singleElement().asString().startsWith("leaky: the return at element");
    }

    @Test
    void aLoopWithoutChunkIsReported() {
        var violations = MeteringAudit.violations(classWith("spin", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            var head = code.newLabel();
            code.labelBinding(head);
            code.goto_(head);
        }));

        assertThat(violations).singleElement().asString().startsWith("spin: a loop back to element");
    }

    @Test
    void onlyALoopChargedJustBeforeItStartsNeedsNoChunk() {
        var charged = MeteringAudit.violations(classWith("counted", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            chargeIterations(code);
            var head = code.newLabel();
            code.labelBinding(head);
            code.goto_(head);
        }));
        var chargedEarlier = MeteringAudit.violations(classWith("counted", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            chargeIterations(code);
            code.iconst_0();
            code.pop();
            var head = code.newLabel();
            code.labelBinding(head);
            code.goto_(head);
        }));

        assertThat(charged).isEmpty();
        assertThat(chargedEarlier).singleElement().asString().startsWith("counted: a loop back to element");
    }

    @Test
    void aJumpBackThatNoPathRepeatsIsNoLoop() {
        var violations = MeteringAudit.violations(classWith("guards", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            var back = code.newLabel();
            var forward = code.newLabel();
            var end = code.newLabel();
            code.goto_(forward);
            code.labelBinding(back);
            code.goto_(end);
            code.labelBinding(forward);
            code.goto_(back);
            code.labelBinding(end);
            leave(code);
            code.return_();
        }));

        assertThat(violations).isEmpty();
    }

    @Test
    void weightsBelowTheCodeSizeAreReported() {
        var violations = MeteringAudit.violations(classWith("light", ClassFile.ACC_PUBLIC, code -> {
            enter(code, 1);
            for (var i = 0; i < 300; i++) {
                code.nop();
            }
            leave(code);
            code.return_();
        }));

        assertThat(violations).singleElement().asString().startsWith("light: its weights, 1 steps, do not cover its");
    }

    /// A metered method's depth weight must cover its own frame and those of the unmetered methods it calls
    /// (milestone 8 design CD2): two frames of [#FRAME_UNITS] units each.
    @Test
    void aDepthWeightBelowItsFramesIsReported() {
        var bytes = ClassFile.of()
                .build(
                        CLASS,
                        classBuilder -> classBuilder
                                .withMethodBody(
                                        "folded",
                                        VOID_TYPE,
                                        ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                                        CodeBuilder::return_)
                                .withMethodBody(
                                        "deep", VOID_TYPE, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                                            enter(code, 1, 2 * FRAME_UNITS - 1);
                                            code.invokestatic(CLASS, "folded", VOID_TYPE);
                                            leave(code);
                                            code.return_();
                                        }));

        assertThat(MeteringAudit.violations(bytes))
                .containsExactly("deep: its depth weight, 3 units, does not cover its frames, 4 units");
    }

    @Test
    void anUnmeteredPublicMethodIsReported() {
        var violations = MeteringAudit.violations(classWith("open", ClassFile.ACC_PUBLIC, CodeBuilder::return_));

        assertThat(violations).containsExactly("open: not metered, but on a cycle of calls or reachable indirectly");
    }

    @Test
    void anUnmeteredMethodOnACycleIsReported() {
        var violations = MeteringAudit.violations(classWith("again", ClassFile.ACC_PRIVATE, code -> {
            code.invokestatic(CLASS, "again", VOID_TYPE);
            code.return_();
        }));

        assertThat(violations).containsExactly("again: not metered, but on a cycle of calls or reachable indirectly");
    }

    @Test
    void theHelpersOfCollectionTypesAreExempt() {
        var violations = MeteringAudit.violations(classWith("$equals$0", ClassFile.ACC_PRIVATE, code -> {
            code.invokestatic(CLASS, "$equals$0", VOID_TYPE);
            code.return_();
        }));

        assertThat(violations).isEmpty();
    }

    private static byte[] classWith(String name, int access, Consumer<CodeBuilder> body) {
        return ClassFile.of()
                .build(
                        CLASS,
                        classBuilder ->
                                classBuilder.withMethodBody(name, VOID_TYPE, access | ClassFile.ACC_STATIC, body));
    }

    private static void enter(CodeBuilder code, int weight) {
        enter(code, weight, FRAME_UNITS);
    }

    private static void enter(CodeBuilder code, int weight, int depth) {
        code.aconst_null();
        code.loadConstant(weight);
        code.loadConstant(depth);
        invoke(code, CompilerRuntime.METER_ENTER);
    }

    private static void leave(CodeBuilder code) {
        code.aconst_null();
        code.loadConstant(FRAME_UNITS);
        invoke(code, CompilerRuntime.METER_LEAVE);
    }

    private static void charge(CodeBuilder code, int weight) {
        code.aconst_null();
        code.loadConstant(weight);
        invoke(code, CompilerRuntime.METER_CHARGE);
    }

    private static void chargeIterations(CodeBuilder code) {
        code.aconst_null();
        code.lconst_1();
        code.iconst_1();
        invoke(code, CompilerRuntime.METER_CHARGE_ITERATIONS);
    }

    private static void invoke(CodeBuilder code, RuntimeMember member) {
        code.invokevirtual(member.owner(), member.name(), member.type());
    }
}
