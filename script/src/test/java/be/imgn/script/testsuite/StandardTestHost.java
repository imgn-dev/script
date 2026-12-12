package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.BatchCompiler;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.runtime.StateSchemaAgreement;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.runtime.support.TextForms;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The test host: runs a test file's modules and snippets in one VM of the file's engine ([TestEngines]), the way a
/// host loads and evaluates them, and records what happened.
///
/// The VM is created through the public API, and setup steps are performed through it, so that the
/// suite uses the code a game uses. Modules and snippets are compiled through the internal compiler entry, with the
/// file's name and its line numbers, against the VM's live definitions, and installed into the VM's runtime (plan
/// amendment 5); snippets bypass the snippet caches.
///
/// Every generated class is verified with `ClassFile.verify`, audited against the sandbox allowlist and the
/// engine's Java classes, and checked for the discipline of the return registers ([RegisterDiscipline]) before
/// it is installed. After every call into the VM, a module's installation or a snippet's run, traps included,
/// the VM's counts are checked by [VmInvariants] (milestone 5 design 13), and each installed module's state
/// schema against its installation by [StateSchemaAgreement] (milestone 7 design 7.3). Host functions come from
/// [TestFixtures] and declared classes from [FixtureClasses], selected by `// setup:` directives.
final class StandardTestHost {

    private final List<String> output = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<String> classProblems = new ArrayList<>();
    private final List<Outcome.InstallTrap> installTraps = new ArrayList<>();
    private final List<String> roundTripProblems = new ArrayList<>();
    private final Engine engine;
    private final SuiteRoundTrip roundTrip = new SuiteRoundTrip();
    private Vm vm;
    private VmRuntime runtime;
    private BoundHostArrays hostArrays;
    private @Nullable ScriptTrap trap;

    private StandardTestHost(Engine engine) {
        this.engine = engine;
        vm = engine.newVm(this::capturePrintedText);
        runtime = ApiAccess.factory().runtimeOf(vm);
        hostArrays = new BoundHostArrays(vm);
    }

    /// Runs `script` on its engine: the standard engine, or one of its own if it has class directives. The VM is
    /// created once the engine is known.
    ///
    /// @throws TestScriptException if a setup step fails, or a snippet section produces a Java object it cannot
    ///     print
    static Outcome run(TestScript script) {
        return runOn(
                script,
                TestEngines.forDirectives(script.classDirectives(), script.structDirectives(), script.hostArrays()),
                true);
    }

    /// Runs `script` as [#run(TestScript)] does, with the borrow checker off: on the unchecked engine of its
    /// directives (milestone 6 design F11 rule 8).
    ///
    /// @throws TestScriptException as [#run(TestScript)] does
    static Outcome runUnchecked(TestScript script) {
        return runOn(
                script,
                TestEngines.uncheckedForDirectives(
                        script.classDirectives(), script.structDirectives(), script.hostArrays()),
                false);
    }

    /// Runs `script`'s sections in order. Under `// setup: load together`, the first module section loads every
    /// module section as one batch (milestone 6 design 6.4, 13), and the later ones are skipped. With
    /// `roundTrip`, the VM's end state is then saved and restored ([#checkEndRoundTrip]).
    private static Outcome runOn(TestScript script, Engine engine, boolean roundTrip) {
        var host = new StandardTestHost(engine);
        var batchLoaded = false;
        for (var section : script.sections()) {
            boolean proceed;
            if (script.loadTogether() && section instanceof TestScript.ModuleSection) {
                proceed = batchLoaded || host.loadBatch(script.sourceName(), moduleSectionsOf(script));
                batchLoaded = true;
            } else {
                section.setup().forEach(host::perform);
                proceed = switch (section) {
                    case TestScript.ModuleSection module -> host.loadSection(script.sourceName(), module);
                    case TestScript.SnippetSection snippet -> host.evaluateSection(script.sourceName(), snippet);
                };
            }
            if (!proceed) {
                break;
            }
        }
        if (roundTrip) {
            host.checkEndRoundTrip(script.noRoundTrip());
        }
        return new Outcome(
                host.output,
                host.diagnostics,
                host.installTraps,
                host.trap,
                host.classProblems,
                host.roundTripProblems);
    }

    /// Performs a setup step: a save and restore, an answer of the restores' migration, or a step performed
    /// through the public API, which the host notes so that it can declare the same bindings on a restored VM.
    private void perform(SetupStep step) {
        switch (step) {
            case SetupStep.SaveAndRestore saveAndRestore -> continueInRestoredVm(saveAndRestore.line());
            case SetupStep.Migrate migrate -> roundTrip.addAnswer(migrate.answer());
            default -> roundTrip.recordBinding(step, performOn(vm, hostArrays, step, null));
        }
    }

    /// Performs a setup step through the public API on `target`, whose host arrays are bound to `arrays`, and
    /// returns the object a `// setup: object` step defines a variable holding: `instance`, or a new one when
    /// it is `null`. A step the VM rejects fails the test, naming the directive's line.
    private @Nullable Object performOn(Vm target, BoundHostArrays arrays, SetupStep step, @Nullable Object instance) {
        try {
            switch (step) {
                case SetupStep.DefineVariable variable
                when variable.readOnly() ->
                    target.defineReadOnlyVariable(variable.path(), variable.type(), variable.value());
                case SetupStep.DefineVariable variable ->
                    target.defineVariable(variable.path(), variable.type(), variable.value());
                case SetupStep.DefineObject object -> {
                    return defineObject(target, object, instance);
                }
                case SetupStep.DefineConstant constant ->
                    target.defineConstant(constant.path(), constant.type(), constant.value());
                case SetupStep.DefineFunction function ->
                    TestFixtures.define(target, function.fixture(), function.path(), this::capturePrintedText, arrays);
                case SetupStep.DefineHostArray hostArray -> arrays.bind(hostArray);
                case SetupStep.Seed _, SetupStep.PermitReplacement _, SetupStep.EventTraps _ -> configure(target, step);
                case SetupStep.SaveAndRestore _, SetupStep.Migrate _ ->
                    throw new IllegalArgumentException("not a step performed through the VM: " + step);
            }
            return null;
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            var failure = new TestScriptException(
                    "line " + step.line() + ": the VM rejected the setup directive: " + rejected.getMessage());
            failure.initCause(rejected);
            throw failure;
        }
    }

    /// Performs a setup step that defines nothing, but configures the VM.
    private void configure(Vm target, SetupStep step) {
        switch (step) {
            case SetupStep.Seed seed -> target.random().seed(seed.seed());
            case SetupStep.PermitReplacement permit -> target.permitReplacement(permit.path(), permit.moduleName());
            case SetupStep.EventTraps traps ->
                target.setEventTrapListener(traps.stop() ? this::stopAtHandlerTrap : this::printHandlerTrap);
            default -> throw new IllegalArgumentException("not a step that configures the VM: " + step);
        }
    }

    /// Compiles, checks and installs one module; returns whether the next module should be loaded. An installation
    /// that traps as the section expects is recorded, and the file goes on (milestone 6 plan, refinement 3).
    private boolean loadSection(String sourceName, TestScript.ModuleSection section) {
        var compiled = Compiler.compile(
                Source.of(sourceName, section.text()),
                section.moduleName(),
                runtime.globals().scope(),
                runtime.engineState().compilerSettings());
        diagnostics.addAll(compiled.diagnostics());
        if (compiled.hasErrors() || !checkClasses(compiled)) {
            return false;
        }
        return install(section, compiled) != Installation.STOPPED;
    }

    /// Compiles every module section of a `// setup: load together` file as one batch, in dependency order,
    /// after their setup steps, then checks and installs them in that order; returns whether the next section
    /// should run. An installation that traps as its section expects ends the batch: the later modules are not
    /// installed, and the file goes on with its next snippet section (milestone 6 plan, refinement 3).
    private boolean loadBatch(String sourceName, List<TestScript.ModuleSection> sections) {
        var batch = new ArrayList<BatchCompiler.BatchSource>();
        for (var section : sections) {
            section.setup().forEach(this::perform);
            batch.add(new BatchCompiler.BatchSource(Source.of(sourceName, section.text()), section.moduleName()));
        }
        var results = BatchCompiler.compileAll(
                batch, runtime.globals().scope(), runtime.engineState().compilerSettings());
        var compiles = true;
        for (var compiled : results) {
            diagnostics.addAll(compiled.diagnostics());
            compiles &= !compiled.hasErrors() && checkClasses(compiled);
        }
        return compiles && installInOrder(sections, results);
    }

    /// Installs the modules of a batch in order, up to the first that traps; returns whether the next section
    /// should run.
    private boolean installInOrder(List<TestScript.ModuleSection> sections, List<CompilationResult> results) {
        for (var compiled : results) {
            var section = sections.stream()
                    .filter(candidate -> candidate.moduleName().equals(compiled.moduleName()))
                    .findFirst()
                    .orElseThrow();
            var installation = install(section, compiled);
            if (installation != Installation.INSTALLED) {
                return installation == Installation.EXPECTED_TRAP;
            }
        }
        return true;
    }

    /// Installs the module of `section`, checking the counts after, and records an install trap the section
    /// expects (milestone 6 plan, refinement 3) or the trap that ends the file. An installed module's state
    /// schema is checked against its installation ([StateSchemaAgreement]).
    private Installation install(TestScript.ModuleSection section, CompilationResult compiled) {
        try {
            runtime.install(compiled);
            roundTrip.recordInstalled(compiled);
            StateSchemaAgreement.check(runtime, compiled);
            return Installation.INSTALLED;
        } catch (ScriptTrap raised) {
            if (section.installTrap() == null) {
                trapped(raised);
                return Installation.STOPPED;
            }
            installTraps.add(new Outcome.InstallTrap(section.moduleName(), raised));
            requireCleanCounts(raised);
            return Installation.EXPECTED_TRAP;
        } finally {
            VmInvariants.check(vm);
        }
    }

    private static List<TestScript.ModuleSection> moduleSectionsOf(TestScript script) {
        var modules = new ArrayList<TestScript.ModuleSection>();
        for (var section : script.sections()) {
            if (section instanceof TestScript.ModuleSection module) {
                modules.add(module);
            }
        }
        return modules;
    }

    /// Compiles, checks, installs and runs one snippet, printing the text form of its result as one output line;
    /// returns whether the next section should run. The snippet is compiled with the file's name and line numbers,
    /// and installed without the caches, whose keys hold only the text (milestone 2 design 12.2).
    private boolean evaluateSection(String sourceName, TestScript.SnippetSection section) {
        var compiled = Compiler.compileSnippet(
                Source.of(sourceName, section.text()),
                section.expectedOn(runtime.engineState().javaClasses()),
                runtime.globals().scope(),
                runtime.engineState().compilerSettings());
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
            trapped(raised);
            return false;
        } finally {
            VmInvariants.check(vm);
        }
    }

    /// Records the trap that ended a section. An ordinary trap leaves the counts exact, since the cleanup handlers of
    /// the script frames it crossed released their counted references (milestone 5 design 8.6): one that left them
    /// dirty fails the file. Only `call depth exceeded`, from an error no handler catches, may leave them so.
    private void trapped(ScriptTrap raised) {
        trap = raised;
        requireCleanCounts(raised);
    }

    private void requireCleanCounts(ScriptTrap raised) {
        if (raised.kind() != TrapKind.CALL_DEPTH_EXCEEDED && VmInvariants.countsDirty(vm)) {
            classProblems.add("the trap '" + raised.getMessage() + "' left the counts dirty");
        }
    }

    /// Defines on `target` the global variable of a `setup: object` step, holding `instance`, or a new instance
    /// of its fixture class when it is `null`; returns the object.
    private static Object defineObject(Vm target, SetupStep.DefineObject object, @Nullable Object instance) {
        var type = ScriptType.of(object.constructor().getDeclaringClass());
        var value = instance != null ? instance : newInstance(object);
        if (object.readOnly()) {
            target.defineReadOnlyVariable(object.path(), type, value);
        } else {
            target.defineVariable(object.path(), type, value);
        }
        return value;
    }

    /// `// setup: save and restore`: goes on in a VM restored from a save of the VM ([#restoredCopy]).
    ///
    /// @throws TestScriptException if the save, the restore or a check of the restored VM fails, naming the
    ///     line
    private void continueInRestoredVm(int line) {
        try {
            restoredCopy(roundTrip.save(vm), true);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            var wrapped =
                    new TestScriptException("line " + line + ": save and restore failed: " + failure.getMessage());
            wrapped.initCause(failure);
            throw wrapped;
        }
    }

    /// Creates a new VM of the engine, declares on it the bindings of the setup steps performed so far, with
    /// the same fixture objects and host arrays (milestone 7 design 16.6, S14), restores `bytes`, a save of the
    /// VM, into it with the modules installed so far, and checks it ([SuiteRoundTrip#restore]). With `goOn`,
    /// the host then goes on in the new VM.
    ///
    /// @throws TestScriptException if the restore leaves a mismatch unresolved or the restored VM saves other
    ///     bytes
    private void restoredCopy(byte[] bytes, boolean goOn) {
        var restoredVm = engine.newVm(this::capturePrintedText);
        var restoredArrays = hostArrays.sameArraysOn(restoredVm);
        for (var binding : roundTrip.bindings()) {
            var step = binding.step();
            switch (step) {
                case SetupStep.DefineHostArray _, SetupStep.Seed _ -> {
                    // Bound above to the same arrays; the generator is restored.
                }
                case SetupStep.PermitReplacement permit -> permitAgain(restoredVm, permit);
                default -> performOn(restoredVm, restoredArrays, step, binding.instance());
            }
        }
        var restoredRuntime = ApiAccess.factory().runtimeOf(restoredVm);
        roundTrip.restore(restoredVm, restoredRuntime, bytes, this::capturePrintedText);
        if (goOn) {
            vm = restoredVm;
            runtime = restoredRuntime;
            hostArrays = restoredArrays;
        }
    }

    /// Gives `target`, a VM about to be restored, the replacement permission of `permit` again, where it can: a
    /// path that a module publishes is not defined before the restore installs that module, and the restore then
    /// lets the replacing module, which the save lists, replace it without the permission the saved VM gave
    /// (milestone 7 design 10.1).
    private static void permitAgain(Vm target, SetupStep.PermitReplacement permit) {
        try {
            target.permitReplacement(permit.path(), permit.moduleName());
        } catch (IllegalArgumentException notDefinedYet) {
            // The save attests the permission.
        }
    }

    /// Saves the VM's end state, restores it into a new VM and checks that VM, as [#restoredCopy] does, without
    /// going on in it (milestone 7 plan, refinement 10). A file whose end state cannot be round-tripped states
    /// the refusal with `noRoundTrip`, the start of the message of the save's or the restore's exception, and
    /// the round trip must then fail with it, so that a file that no longer needs to opt out does not stay out
    /// silently.
    private void checkEndRoundTrip(@Nullable String noRoundTrip) {
        @Nullable String refusal;
        try {
            restoredCopy(roundTrip.save(vm), false);
            refusal = null;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            refusal = String.valueOf(failure.getMessage());
        }
        if (refusal == null && noRoundTrip != null) {
            roundTripProblems.add("the file opts out of the round trip (" + noRoundTrip + "), but its end state "
                    + "round-trips: remove the directive");
        } else if (refusal != null && (noRoundTrip == null || !refusal.startsWith(noRoundTrip))) {
            roundTripProblems.add("the round trip of the end state failed: " + refusal);
        }
    }

    private static Object newInstance(SetupStep.DefineObject object) {
        try {
            return object.constructor().newInstance(object.arguments().toArray());
        } catch (ReflectiveOperationException exception) {
            var failure = new TestScriptException("line " + object.line() + ": the fixture constructor "
                    + object.constructor() + " failed: " + exception);
            failure.initCause(exception);
            throw failure;
        }
    }

    /// Returns the text form of a snippet's result, as `print` shows it; a record, which a struct result is
    /// returned as, as its simple name and its components in order (plan refinement 10). A Java object other
    /// than a string or a record has none, since `print` rejects it: a snippet section that produces one fails the
    /// test (plan amendment 27).
    private static String textForm(@Nullable Object result) {
        return switch (result) {
            case null -> "null";
            case Float value -> TextForms.of(value);
            case Integer _, Boolean _, String _ -> result.toString();
            case Record record -> recordTextForm(record);
            default ->
                throw new TestScriptException("a snippet section cannot print a Java object: it produced a "
                        + result.getClass().getName());
        };
    }

    /// Returns the text form of `record`: `Position(1.0, 2.0, 3.0)`, each component as a script prints a value of
    /// its type, a nested record the same way, `null` as `null`.
    ///
    /// @throws TestScriptException if a component is of a class type, which `print` rejects
    private static String recordTextForm(Record record) {
        var components = new ArrayList<String>();
        for (var component : record.getClass().getRecordComponents()) {
            var type = component.getType();
            if (!type.isPrimitive() && type != String.class && !type.isRecord()) {
                throw new TestScriptException("a snippet section cannot print the record "
                        + record.getClass().getSimpleName() + ": its component '" + component.getName()
                        + "' is of the class " + type.getName());
            }
            components.add(textForm(componentValue(record, component)));
        }
        return record.getClass().getSimpleName() + "(" + String.join(", ", components) + ")";
    }

    private static @Nullable Object componentValue(Record record, RecordComponent component) {
        try {
            return component.getAccessor().invoke(record);
        } catch (ReflectiveOperationException exception) {
            var failure = new TestScriptException("the accessor of " + component + " failed: " + exception);
            failure.initCause(exception);
            throw failure;
        }
    }

    private boolean checkClasses(CompilationResult compiled) {
        var javaClasses = runtime.engineState().javaClasses();
        for (var generatedClass : compiled.classes()) {
            var bytes = generatedClass.classBytes();
            ModuleClassEmitter.classFileApi(javaClasses)
                    .verify(bytes)
                    .forEach(error ->
                            classProblems.add(generatedClass.binaryName() + " does not verify: " + error.getMessage()));
            SandboxAudit.violations(bytes, javaClasses)
                    .forEach(violation ->
                            classProblems.add(generatedClass.binaryName() + " leaves the sandbox: " + violation));
            RegisterDiscipline.violations(bytes)
                    .forEach(violation -> classProblems.add(
                            generatedClass.binaryName() + " breaks the register discipline: " + violation));
        }
        return classProblems.isEmpty();
    }

    /// Each printed text becomes one output line per `\n`-separated part, empty parts included. The listener of
    /// `// setup: event traps continue`: prints `trap` of a handler of the event `eventPath` as `event PATH:
    /// DESCRIPTION (module MODULE, line LINE)`, its innermost script frame's, and returns, which lets the
    /// dispatch go on (milestone 6 design 9.5).
    private void printHandlerTrap(String eventPath, ScriptTrap trap) {
        var frame = trap.scriptStackTrace().getFirst();
        output.add("event " + eventPath + ": " + trap.getMessage() + " (module " + frame.moduleName() + ", line "
                + frame.line() + ")");
    }

    /// The listener of `// setup: event traps stop`: prints `trap` as [#printHandlerTrap] does, then rethrows
    /// it, which stops the dispatch.
    private void stopAtHandlerTrap(String eventPath, ScriptTrap trap) {
        printHandlerTrap(eventPath, trap);
        throw trap;
    }

    private void capturePrintedText(String text) {
        output.addAll(Arrays.asList(text.split("\n", -1)));
    }

    /// How the installation of a module section ended.
    private enum Installation {
        /// The module is installed.
        INSTALLED,
        /// It trapped as its section expects: the file goes on.
        EXPECTED_TRAP,
        /// It trapped unexpectedly: the file stops.
        STOPPED
    }
}
