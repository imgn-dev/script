package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.runtime.support.TextForms;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The standard test engine: runs a test file's modules and snippets in one VM, the way a host loads and evaluates
/// them, and records what happened.
///
/// The engine and the VM are created through the public API, and setup steps are performed through it, so that the
/// suite uses the code a game uses. Modules and snippets are compiled through the internal compiler entry, with the
/// file's name and its line numbers, against the VM's live definitions, and installed into the VM's runtime (plan
/// amendment 5); snippets bypass the snippet caches.
///
/// Every generated class is verified with `ClassFile.verify` and audited against the sandbox allowlist before it is
/// installed. Host functions come from [TestFixtures]; later milestones add fixtures here (declared Java classes,
/// save and load), selected by `// setup:` directives.
final class StandardTestHost {

    private final List<String> output = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<String> classProblems = new ArrayList<>();
    private final Vm vm = Engine.create().newVm(this::capturePrintedText);
    private final VmRuntime runtime = ApiAccess.factory().runtimeOf(vm);
    private @Nullable ScriptTrap trap;

    private StandardTestHost() {}

    static Outcome run(TestScript script) {
        var host = new StandardTestHost();
        for (var section : script.sections()) {
            section.setup().forEach(host::perform);
            var proceed = switch (section) {
                case TestScript.ModuleSection module -> host.loadSection(script.sourceName(), module);
                case TestScript.SnippetSection snippet -> host.evaluateSection(script.sourceName(), snippet);
            };
            if (!proceed) {
                break;
            }
        }
        return new Outcome(host.output, host.diagnostics, host.trap, host.classProblems);
    }

    /// Performs a setup step through the public API. A step the VM rejects fails the test, naming the directive's line.
    private void perform(SetupStep step) {
        try {
            switch (step) {
                case SetupStep.DefineVariable variable
                when variable.readOnly() ->
                    vm.defineReadOnlyVariable(variable.path(), variable.type(), variable.value());
                case SetupStep.DefineVariable variable ->
                    vm.defineVariable(variable.path(), variable.type(), variable.value());
                case SetupStep.DefineConstant constant ->
                    vm.defineConstant(constant.path(), constant.type(), constant.value());
                case SetupStep.DefineFunction function ->
                    TestFixtures.define(vm, function.fixture(), function.path(), this::capturePrintedText);
                case SetupStep.Seed seed -> vm.random().seed(seed.seed());
            }
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            var failure = new TestScriptException(
                    "line " + step.line() + ": the VM rejected the setup directive: " + rejected.getMessage());
            failure.initCause(rejected);
            throw failure;
        }
    }

    /// Compiles, checks and installs one module; returns whether the next module should be loaded.
    private boolean loadSection(String sourceName, TestScript.ModuleSection section) {
        var compiled = Compiler.compile(
                Source.of(sourceName, section.text()),
                section.moduleName(),
                runtime.globals().scope());
        diagnostics.addAll(compiled.diagnostics());
        if (compiled.hasErrors() || !checkClasses(compiled)) {
            return false;
        }
        try {
            runtime.install(compiled);
            return true;
        } catch (ScriptTrap raised) {
            trap = raised;
            return false;
        }
    }

    /// Compiles, checks, installs and runs one snippet, printing the text form of its result as one output line;
    /// returns whether the next section should run. The snippet is compiled with the file's name and line numbers,
    /// and installed without the caches, whose keys hold only the text (milestone 2 design 12.2).
    private boolean evaluateSection(String sourceName, TestScript.SnippetSection section) {
        var compiled = Compiler.compileSnippet(
                Source.of(sourceName, section.text()),
                section.expected(),
                runtime.globals().scope());
        diagnostics.addAll(compiled.diagnostics());
        if (compiled.hasErrors() || !checkClasses(compiled)) {
            return false;
        }
        try {
            var result = runtime.snippets().run(compiled);
            if (result != null) {
                output.add(textForm(result));
            }
            return true;
        } catch (ScriptTrap raised) {
            trap = raised;
            return false;
        }
    }

    /// Returns the text form of a snippet's result, as `print` shows it.
    private static String textForm(Object result) {
        return result instanceof Float value ? TextForms.of(value) : result.toString();
    }

    private boolean checkClasses(CompilationResult compiled) {
        for (var generatedClass : compiled.classes()) {
            var bytes = generatedClass.classBytes();
            ModuleClassEmitter.classFileApi()
                    .verify(bytes)
                    .forEach(error ->
                            classProblems.add(generatedClass.binaryName() + " does not verify: " + error.getMessage()));
            SandboxAudit.violations(bytes)
                    .forEach(violation ->
                            classProblems.add(generatedClass.binaryName() + " leaves the sandbox: " + violation));
        }
        return classProblems.isEmpty();
    }

    /// Each printed text becomes one output line per `\n`-separated part, empty parts included.
    private void capturePrintedText(String text) {
        output.addAll(Arrays.asList(text.split("\n", -1)));
    }
}
