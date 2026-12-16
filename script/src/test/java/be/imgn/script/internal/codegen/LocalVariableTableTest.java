package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.LocalVariableInfo;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.instruction.LineNumber;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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

    /// The variables of a loop over a list (milestone 5 design 5.2): the index variable is the loop's counter, and
    /// the element's scalars that the body reads have entries named as M4 names them; the storage, the length and
    /// the hoisted columns have none.
    @Test
    void theVariablesOfACollectionLoopHaveEntries() {
        var result = Compiler.compile(Source.of("test.script", """
                        struct Vec { x: f32, y: f32 }
                        fn g(points: List<Vec>) -> f32 {
                            var sum = 0.0;
                            for i, point in points { sum += point.x * f32(i); }
                            return sum;
                        }
                        """), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString("g"))
                .findFirst()
                .orElseThrow();

        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder(
                        "points Lbe/imgn/script/internal/runtime/support/ColumnStorage;", "sum F", "i I", "point$x F");
    }

    /// A `for var` alias has no local of its own (milestone 5 design 5.2): its loop's counter is named after it, so
    /// that a debugger finds the element, unless the loop has an index variable, which is the counter.
    @Test
    void anAliasHasNoEntryAndItsCounterIsNamedAfterIt() {
        var result = Compiler.compile(Source.of("test.script", """
                        struct Vec { x: f32, y: f32 }
                        fn g(scale: f32) -> f32 {
                            var points = [Vec { x: 1.0, y: 2.0 }];
                            for var point in points { point.x *= scale; }
                            for i, var other in points { other.y += f32(i); }
                            return points[0].x;
                        }
                        """), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString("g"))
                .findFirst()
                .orElseThrow();

        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder(
                        "scale F",
                        "points Lbe/imgn/script/internal/runtime/support/ColumnStorage;",
                        "point$index I",
                        "i I");
    }

    /// A lambda's method (milestone 6 design 2.1) takes its function value first, then its parameters; its
    /// prologue copies each capture into a local named as the source names it, a struct's scalars named with
    /// `$`. The function value itself is hidden.
    @Test
    void aLambdasCapturesHaveEntriesNamedAsTheSourceNamesThem() {
        var result = Compiler.compile(Source.of("test.script", """
                        struct Vec { x: f32, y: f32 }
                        fn g(scale: f32, points: List<Vec>) -> f32 {
                            let origin = Vec { x: 1.0, y: 2.0 };
                            let count = points.length;
                            let f = fn(z: f32) => z * scale + origin.y + f32(count + points.length);
                            let h = f;
                            return h(1.0);
                        }
                        """), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString("g$lambda$1"))
                .findFirst()
                .orElseThrow();

        assertThat(method.methodTypeSymbol().descriptorString())
                .isEqualTo("(Lbe/imgn/script/internal/runtime/support/FunctionValue;F)F");
        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder(
                        "z F",
                        "scale F",
                        "origin$x F",
                        "origin$y F",
                        "count I",
                        "points Lbe/imgn/script/internal/runtime/support/ColumnStorage;");
    }

    /// The method of a direct lambda (milestone 6 design 2.2) takes its captures first, as parameters named as
    /// the source names them, a struct's scalars named with `$`, then its own parameters.
    @Test
    void aDirectLambdasCapturesAreParametersNamedAsTheSourceNamesThem() {
        var result = Compiler.compile(Source.of("test.script", """
                        struct Vec { x: f32, y: f32 }
                        fn g(scale: f32, points: List<Vec>) -> f32 {
                            let origin = Vec { x: 1.0, y: 2.0 };
                            let count = points.length;
                            let f = fn(z: f32) => z * scale + origin.y + f32(count + points.length);
                            return f(1.0);
                        }
                        """), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString("g$lambda$1"))
                .findFirst()
                .orElseThrow();

        assertThat(method.methodTypeSymbol().descriptorString())
                .isEqualTo("(FFFILbe/imgn/script/internal/runtime/support/ColumnStorage;F)F");
        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder(
                        "scale F",
                        "origin$x F",
                        "origin$y F",
                        "count I",
                        "points Lbe/imgn/script/internal/runtime/support/ColumnStorage;",
                        "z F");
    }

    /// A console snippet's method has an entry for each of its locals and a line number for each statement, as a
    /// function's method does, so that a Java debugger shows a snippet's locals by their names (milestone 9 design
    /// 7).
    @Test
    void aSnippetsLocalsHaveEntriesAndItsStatementsLines() {
        var moduleSource = Source.of("test.script", SOURCE + "var hits = 2;\n");
        var module = Compiler.compile(moduleSource, "test", GlobalScope.EMPTY);
        var result = Compiler.compileInModule(
                Source.of("line", "let a = hits + 1;\nlet b = Vec { x: 1.0, y: half(2.0) };\nb.x + f32(a)"),
                ExpectedResult.CONSOLE,
                moduleSource,
                Objects.requireNonNull(module.stateSchema()),
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = methodOf(result, ScriptStacks.SNIPPET_METHOD_NAME);

        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder("a I", "b$x F", "b$y F");
        assertThat(lineNumbers(method)).contains(1, 2, 3);
    }

    /// A snippet's trailing value has a line number of its own, as a statement has, so that a debugger stops at it
    /// by its line (milestone 9 design 7).
    @Test
    void aSnippetsTrailingValueHasItsOwnLine() {
        var result = Compiler.compileSnippet(
                Source.of("line", "let base = 4;\nbase * 3"), ExpectedResult.ANY, GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();

        assertThat(lineNumbers(methodOf(result, ScriptStacks.SNIPPET_METHOD_NAME)))
                .containsExactly(1, 2);
    }

    /// A handler's method has an entry for its parameter and each of its locals.
    @Test
    void aHandlersParametersAndLocalsHaveEntries() {
        var engine = Engine.builder().declareEvent("tick", ScriptType.F32).build();
        var globals =
                ApiAccess.factory().runtimeOf(engine.newVm(_ -> {})).globals().scope();
        var result = Compiler.compile(
                Source.of("test.script", "on tick(dt) {\n    let half = dt / 2.0;\n    print(\"${half}\");\n}\n"),
                "test",
                globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var method = ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().stringValue().contains("tick"))
                .findFirst()
                .orElseThrow();

        assertThat(localVariables(method))
                .extracting(
                        entry -> entry.name().stringValue() + " " + entry.type().stringValue())
                .containsExactlyInAnyOrder("dt F", "half F");
        assertThat(lineNumbers(method)).contains(2, 3);
    }

    private static MethodModel methodOf(CompilationResult result, String name) {
        return ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    private static List<Integer> lineNumbers(MethodModel method) {
        var lines = new ArrayList<Integer>();
        for (var element : method.code().orElseThrow()) {
            if (element instanceof LineNumber lineNumber) {
                lines.add(lineNumber.line());
            }
        }
        return lines;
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
