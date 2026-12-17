package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.reflect.AccessFlag;
import org.junit.jupiter.api.Test;

/// The two methods of a coroutine function (milestone 10 design 4.1, 4.3): the start method's shape, and the resume
/// method's state machine, which verifies and keeps each local's `LocalVariableTable` entry.
class CoroutineBytecodeTest {

    private static final String SUPPORT = "Lbe/imgn/script/internal/runtime/support/";

    private static final String SOURCE = """
            coroutine fn walk(steps: i32, speed: f32) {
                var count = 0;
                let label = "walk";
                while count < steps {
                    wait speed;
                    count += 1;
                }
                if count > 1 {
                    wait next;
                }
                print(label);
            }
            export coroutine fn shared() {
                wait next;
            }
            coroutine fn straight(n: i32) {
                print(n);
            }
            """;

    private final ClassModel model = compiled();

    @Test
    void theModuleClassVerifies() {
        assertThat(ClassFile.of().verify(model)).isEmpty();
    }

    @Test
    void theStartMethodTakesTheStarterAndTheParametersAndReturnsTheHandle() {
        var start = method("walk$start");

        assertThat(start.methodTypeSymbol().descriptorString())
                .isEqualTo("(" + SUPPORT + "CoroutineStarter;IF)" + SUPPORT + "CoroutineHandle;");
        assertThat(start.flags().has(AccessFlag.PRIVATE)).isTrue();
        assertThat(start.flags().has(AccessFlag.STATIC)).isTrue();
        assertThat(start.findAttribute(Attributes.methodParameters())
                        .orElseThrow()
                        .parameters())
                .extracting(parameter -> parameter.name().orElseThrow().stringValue())
                .containsExactly("starter", "steps", "speed");
        assertThat(method("shared$start").flags().has(AccessFlag.PUBLIC)).isTrue();
    }

    @Test
    void theResumeMethodSwitchesOnTheStateOfEachSuspension() {
        var resume = method("walk$$resume");

        assertThat(resume.methodTypeSymbol().descriptorString()).isEqualTo("(" + SUPPORT + "CoroutineFrame;)I");
        assertThat(resume.flags().has(AccessFlag.PRIVATE)).isTrue();
        var switches = resume.code()
                .orElseThrow()
                .elementStream()
                .filter(TableSwitchInstruction.class::isInstance)
                .map(TableSwitchInstruction.class::cast)
                .toList();
        assertThat(switches).hasSize(1);
        assertThat(switches.getFirst().lowValue()).isZero();
        assertThat(switches.getFirst().highValue()).isEqualTo(2);
    }

    @Test
    void aCoroutineThatNeverSuspendsHasNoSwitch() {
        var resume = method("straight$$resume");

        assertThat(resume.code().orElseThrow().elementStream()).noneMatch(TableSwitchInstruction.class::isInstance);
    }

    @Test
    void theResumeMethodKeepsAnEntryForTheFrameAndEachLocal() {
        var entries = method("walk$$resume")
                .code()
                .orElseThrow()
                .findAttribute(Attributes.localVariableTable())
                .orElseThrow()
                .localVariables();

        assertThat(entries)
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .contains(
                        "frame " + SUPPORT + "CoroutineFrame;",
                        "steps I",
                        "speed F",
                        "count I",
                        "label Ljava/lang/String;");
    }

    private MethodModel method(String name) {
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    private static ClassModel compiled() {
        var result = Compiler.compile(Source.of("test.script", SOURCE), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return ClassFile.of().parse(result.classes().getFirst().classBytes());
    }
}
