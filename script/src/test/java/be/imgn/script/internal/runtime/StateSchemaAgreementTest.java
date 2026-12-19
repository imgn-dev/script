package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.Lambda;
import be.imgn.script.internal.vm.ModuleStateSchema.MethodRef;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// [StateSchemaAgreement] accepts the schema the compiler computed and reports each kind of wrong schema, so
/// that the suite run, which calls it after each installation, cannot pass vacuously.
class StateSchemaAgreementTest {

    private static final String SOURCE = """
            struct Point { x: f32, y: f32 }
            fn apply(f: fn(i32) -> i32, x: i32) -> i32 {
                return f(x);
            }
            fn shifted(by: i32, offset: i32) -> i32 {
                return apply(fn(x: i32) => x + by + offset, 1);
            }
            fn twice(x: i32) -> i32 {
                return x * 2;
            }
            var origin = Point { x: 1.0, y: 2.0 };
            var total = shifted(2, 1);
            var callback: fn(i32) -> i32 = twice;
            on tick(dt) {
                total = total + 1;
            }
            """;

    @Test
    void theCompiledSchemaAgrees() {
        var installed = install();

        assertThat(StateSchemaAgreement.violations(installed.module(), installed.compiled(), installed.schema()))
                .isEmpty();
        StateSchemaAgreement.check(installed.runtime(), installed.compiled());
    }

    @Test
    void wrongCellNamesAreReported() {
        var installed = install();
        var schema = installed.schema();
        var variables = new ArrayList<>(schema.variables());
        var origin = variables.getFirst();
        variables.set(0, withCells(origin, List.of("origin$y", "origin$x")));
        var wrong = withVariables(schema, variables);

        assertThat(violationsOf(installed, wrong)).hasSize(2).allMatch(violation -> violation.contains("is named"));
        assertThat(violationsOf(installed, withVariables(schema, variables.subList(1, 2))))
                .anyMatch(violation -> violation.contains("cells"));
    }

    @Test
    void aWrongInitialiserFlagIsReported() {
        var installed = install();
        var schema = installed.schema();
        var total = schema.variables().get(1);
        var flipped = new Variable(
                total.name(),
                total.type(),
                total.mutable(),
                !total.hasInitializer(),
                total.cellNames(),
                total.layoutFingerprint());

        assertThat(violationsOf(
                        installed,
                        withVariables(
                                schema,
                                List.of(
                                        schema.variables().getFirst(),
                                        flipped,
                                        schema.variables().get(2)))))
                .singleElement()
                .asString()
                .contains("initialiser method");
    }

    @Test
    void aWrongCaptureLayoutIsReported() {
        var installed = install();
        var schema = installed.schema();
        var lambda = schema.lambdas().getFirst();
        var layout = lambda.captureLayout();
        var swapped =
                new CaptureShape(layout.intNames().reversed(), layout.floatNames(), layout.referenceNames(), List.of());

        assertThat(violationsOf(installed, withLambda(schema, withLayout(lambda, swapped))))
                .singleElement()
                .asString()
                .contains("captures as");
    }

    @Test
    void aWrongValueMethodIsReported() {
        var installed = install();
        var schema = installed.schema();
        var lambda = schema.lambdas().getFirst();
        var method = Objects.requireNonNull(lambda.valueMethod());
        var wrongMethod = new MethodRef(method.name() + "$other", method.descriptor());
        var wrong = new Lambda(
                lambda.identity(),
                lambda.type(),
                lambda.captures(),
                lambda.captureLayout(),
                wrongMethod,
                lambda.layoutFingerprint());

        assertThat(violationsOf(installed, withLambda(schema, wrong))).hasSize(2);
    }

    @Test
    void aMissingHandlerOrFunctionIsReported() {
        var installed = install();
        var schema = installed.schema();
        var withoutHandlers = new ModuleStateSchema(
                schema.moduleName(),
                schema.variables(),
                schema.types(),
                schema.functions().subList(0, 1),
                schema.lambdas(),
                List.of(),
                schema.coroutines());

        assertThat(violationsOf(installed, withoutHandlers))
                .anyMatch(violation -> violation.contains("no handler 'on tick'"))
                .anyMatch(violation -> violation.contains("no function 'twice'"));
    }

    @Test
    void aDuplicatedIdentityIsReported() {
        var installed = install();
        var schema = installed.schema();
        var lambdas = new ArrayList<>(schema.lambdas());
        lambdas.add(lambdas.getFirst());
        var duplicated = new ModuleStateSchema(
                schema.moduleName(),
                schema.variables(),
                schema.types(),
                schema.functions(),
                lambdas,
                schema.handlers(),
                schema.coroutines());

        assertThat(violationsOf(installed, duplicated))
                .singleElement()
                .asString()
                .contains("twice");
    }

    @Test
    void aModuleNotInstalledFailsTheCheck() {
        var installed = install();
        var other = compile("other", "export let x = 1;", installed.runtime());

        assertThatThrownBy(() -> StateSchemaAgreement.check(installed.runtime(), other))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("not installed");
    }

    private static List<String> violationsOf(Installed installed, ModuleStateSchema schema) {
        return StateSchemaAgreement.violations(installed.module(), installed.compiled(), schema);
    }

    private static Variable withCells(Variable variable, List<String> cellNames) {
        return new Variable(
                variable.name(),
                variable.type(),
                variable.mutable(),
                variable.hasInitializer(),
                cellNames,
                variable.layoutFingerprint());
    }

    private static Lambda withLayout(Lambda lambda, CaptureShape layout) {
        return new Lambda(
                lambda.identity(),
                lambda.type(),
                lambda.captures(),
                layout,
                lambda.valueMethod(),
                lambda.layoutFingerprint());
    }

    private static ModuleStateSchema withVariables(ModuleStateSchema schema, List<Variable> variables) {
        return new ModuleStateSchema(
                schema.moduleName(),
                variables,
                schema.types(),
                schema.functions(),
                schema.lambdas(),
                schema.handlers(),
                schema.coroutines());
    }

    private static ModuleStateSchema withLambda(ModuleStateSchema schema, Lambda lambda) {
        return new ModuleStateSchema(
                schema.moduleName(),
                schema.variables(),
                schema.types(),
                schema.functions(),
                List.of(lambda),
                schema.handlers(),
                schema.coroutines());
    }

    private static Installed install() {
        var engine = Engine.builder().declareEvent("tick", ScriptType.F32).build();
        var runtime = ApiAccess.factory().runtimeOf(engine.newVm(_ -> {}));
        var compiled = compile("agreement", SOURCE, runtime);
        runtime.install(compiled);
        var module = Objects.requireNonNull(runtime.module("agreement"));
        return new Installed(runtime, compiled, module);
    }

    private static CompilationResult compile(String moduleName, String text, VmRuntime runtime) {
        var compiled = Compiler.compile(
                Source.of(moduleName + ".script", text),
                moduleName,
                runtime.globals().scope());
        assertThat(compiled.diagnostics()).isEmpty();
        return compiled;
    }

    /// A module installed in its own VM.
    private record Installed(VmRuntime runtime, CompilationResult compiled, InstalledModule module) {

        ModuleStateSchema schema() {
            return module.schema();
        }
    }
}
