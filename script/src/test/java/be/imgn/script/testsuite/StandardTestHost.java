package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.runtime.VmRuntime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The standard test engine: runs a test file's modules in one VM, the way a host loads them, and records what
/// happened.
///
/// Every generated class is verified with `ClassFile.verify` and audited against the sandbox allowlist before it is
/// installed. Later milestones add fixtures here (declared Java classes, host functions, snippets, save and load),
/// selected by `// setup:` directives.
final class StandardTestHost {

    private final List<String> output = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<String> classProblems = new ArrayList<>();
    private final VmRuntime runtime = new VmRuntime(this::capturePrintedText);
    private @Nullable ScriptTrap trap;

    private StandardTestHost() {}

    static Outcome run(TestScript script) {
        var host = new StandardTestHost();
        for (var section : script.sections()) {
            if (!host.loadSection(script.sourceName(), section)) {
                break;
            }
        }
        return new Outcome(host.output, host.diagnostics, host.trap, host.classProblems);
    }

    /// Compiles, checks and installs one module; returns whether the next module should be loaded.
    private boolean loadSection(String sourceName, TestScript.ModuleSection section) {
        var compiled = Compiler.compile(Source.of(sourceName, section.text()), section.moduleName());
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
