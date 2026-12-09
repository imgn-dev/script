package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.LocalVariableInfo;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Struct locals and parameters in the debugging attributes (milestone 4 design 7.2, 7.3): one `LocalVariableTable`
/// entry per scalar, named with `$`, none for hidden locals, and `MethodParameters` naming each scalar parameter.
class LocalVariableTableTest {

    private static final String SOURCE = """
            struct Vec { x: f32, y: f32 }
            struct Body { position: Vec, hp: i32, name: string }
            fn half(value: f32) -> f32 { return value / 2.0; }
            fn f(position: Vec, scale: f32) -> f32 {
                let body = Body { position, hp: 3, name: "a" };
                let swapped = Vec { y: half(scale), x: half(scale) };
                return body.position.x * scale + swapped.y;
            }
            """;

    @Test
    void aStructParameterIsPassedAsItsScalars() {
        assertThat(method("f").methodTypeSymbol().descriptorString()).isEqualTo("(FFF)F");
    }

    @Test
    void methodParametersNameEachScalar() {
        var parameters = method("f")
                .findAttribute(Attributes.methodParameters())
                .orElseThrow()
                .parameters();

        assertThat(parameters)
                .extracting(parameter -> parameter.name().orElseThrow().stringValue())
                .containsExactly("position$x", "position$y", "scale");
        assertThat(parameters).extracting(MethodParameterInfo::flagsMask).containsOnly(0);
    }

    @Test
    void eachScalarHasAnEntryWithItsDescriptorAndNoHiddenLocalHasOne() {
        var entries = localVariables(method("f"));

        assertThat(entries)
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder(
                        "position$x F",
                        "position$y F",
                        "scale F",
                        "body$position$x F",
                        "body$position$y F",
                        "body$hp I",
                        "body$name Ljava/lang/String;",
                        "swapped$x F",
                        "swapped$y F");
    }

    @Test
    void eachScalarIsInScopeFromItsStoreToTheEndOfItsBlock() {
        var method = method("f");
        var codeLength = method.findAttribute(Attributes.code()).orElseThrow().codeLength();
        var entries = localVariables(method);

        var parameter = entry(entries, "position$y");
        assertThat(parameter.startPc()).isZero();
        assertThat(parameter.length()).isEqualTo(codeLength);
        var hp = entry(entries, "body$hp");
        var name = entry(entries, "body$name");
        assertThat(hp.startPc()).isPositive();
        assertThat(name.startPc()).isGreaterThan(hp.startPc());
        assertThat(name.startPc() + name.length()).isEqualTo(codeLength);
    }

    private static LocalVariableInfo entry(List<LocalVariableInfo> entries, String name) {
        return entries.stream()
                .filter(entry -> entry.name().stringValue().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static List<LocalVariableInfo> localVariables(MethodModel method) {
        return method.code()
                .orElseThrow()
                .findAttribute(Attributes.localVariableTable())
                .orElseThrow()
                .localVariables();
    }

    private static MethodModel method(String name) {
        var result = Compiler.compile(Source.of("test.script", SOURCE), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }
}
