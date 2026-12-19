package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Inspection;
import be.imgn.script.Mismatch;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.BatchCompiler;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.runtime.MeteringAudit;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.runtime.StateSchemaAgreement;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.runtime.support.TextForms;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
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

    /// The start of the round-trip problem of a file that opts out of the round trip needlessly, which the limit
    /// sweep's reruns ignore: a trap injected early may leave an end state that round-trips.
    static final String NEEDLESS_OPT_OUT = "the file opts out of the round trip";

    /// The name of `// inspect:` that prints the live coroutines rather than a definition (milestone 10 design 8):
    /// no definition has a name in angle brackets.
    static final String COROUTINES_INSPECTION = "<coroutines>";

    private final List<String> output = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<String> classProblems = new ArrayList<>();
    private final List<Outcome.InstallTrap> installTraps = new ArrayList<>();
    private final List<String> roundTripProblems = new ArrayList<>();
    private final List<Outcome.BatchResult> batches = new ArrayList<>();
    /// The watch steps performed so far, which the host performs again on each VM it goes on in after a restore.
    private final List<SetupStep.Watch> watches = new ArrayList<>();

    /// The classes compiled unmetered so far, in order, for the digest of unmetered classes ([ClassDigests]).
    private final List<GeneratedClass> unmeteredClasses = new ArrayList<>();
    private final SuiteRoundTrip roundTrip = new SuiteRoundTrip();
    private final TestScript script;
    private final boolean borrowChecks;

    /// What the limit sweep does around each transaction of a `// setup: transactional` run.
    private final Transactions transactions;

    /// The text of each installed module, by name, in installation order: a restore of changed code compiles
    /// them again for its new VM.
    private Map<String, Source> moduleSources = new LinkedHashMap<>();

    private Engine engine;
    private @Nullable Engine restoreEngine;
    private Vm vm;
    private VmRuntime runtime;
    private BoundHostArrays hostArrays;
    private @Nullable ScriptTrap trap;

    private StandardTestHost(TestScript script, Engine engine, boolean borrowChecks, Transactions transactions) {
        this.script = script;
        this.transactions = transactions;
        this.engine = engine;
        this.borrowChecks = borrowChecks;
        vm = newVm(engine);
        runtime = ApiAccess.factory().runtimeOf(vm);
        hostArrays = new BoundHostArrays(vm);
    }

    /// Runs `script` on its engine: the standard engine, or one of its own if it has class directives. The VM is
    /// created once the engine is known.
    ///
    /// @throws TestScriptException if a setup step fails, or a snippet section produces a Java object it cannot
    ///     print
    static Outcome run(TestScript script) {
        return run(script, _ -> {});
    }

    /// Runs `script` as [#run(TestScript)] does, then passes the VM the file ends in to `atEnd`, after the round trip
    /// of its end state: the limit sweep's way to call into the VM afterwards (milestone 8 design 16.2).
    ///
    /// @throws TestScriptException as [#run(TestScript)] does
    static Outcome run(TestScript script, Consumer<Vm> atEnd) {
        return run(script, atEnd, Transactions.NONE);
    }

    /// Runs `script` as [#run(TestScript, Consumer)] does, telling `transactions` of each transaction a
    /// `// setup: transactional` run makes: the limit sweep's transactional leg (milestone 8 design 16.2 point 3).
    ///
    /// @throws TestScriptException as [#run(TestScript)] does
    static Outcome run(TestScript script, Consumer<Vm> atEnd, Transactions transactions) {
        return runOn(script, TestEngines.forScript(script), true, true, atEnd, transactions);
    }

    /// Runs `script` as [#run(TestScript)] does, with the borrow checker off: on the unchecked engine of its
    /// directives (milestone 6 design F11 rule 8).
    ///
    /// @throws TestScriptException as [#run(TestScript)] does
    static Outcome runUnchecked(TestScript script) {
        return runOn(
                script,
                TestEngines.uncheckedForDirectives(
                        script.classDirectives(),
                        script.structDirectives(),
                        script.hostArrays(),
                        script.engineOptions()),
                false,
                false,
                _ -> {},
                Transactions.NONE);
    }

    /// Runs `script`'s sections in order. Under `// setup: load together`, the first module section loads every
    /// module section as one batch (milestone 6 design 6.4, 13), and the later ones are skipped. With
    /// `roundTrip`, the VM's end state is then saved and restored ([#checkEndRoundTrip]). A batch of reload or
    /// restore sections runs at its first section ([#runBatchStartingWith]); `borrowChecks` says whether the
    /// engine of its restores checks borrows.
    private static Outcome runOn(
            TestScript script,
            Engine engine,
            boolean roundTrip,
            boolean borrowChecks,
            Consumer<Vm> atEnd,
            Transactions transactions) {
        var host = new StandardTestHost(script, engine, borrowChecks, transactions);
        var batchLoaded = false;
        for (var section : script.sections()) {
            boolean proceed;
            if (script.loadTogether() && section instanceof TestScript.ModuleSection) {
                proceed = batchLoaded || host.loadBatch(script.sourceName(), moduleSectionsOf(script));
                batchLoaded = true;
            } else {
                proceed = host.runSection(section);
            }
            if (!proceed) {
                break;
            }
        }
        if (roundTrip) {
            host.checkEndRoundTrip(script.noRoundTrip());
        }
        atEnd.accept(host.vm);
        return new Outcome(
                host.output,
                host.diagnostics,
                host.installTraps,
                host.trap,
                host.classProblems,
                host.roundTripProblems,
                host.batches,
                host.unmeteredClasses,
                host.faultCounts(script),
                host.vm.inspect().coroutines().size());
    }

    /// Returns the fault count of each module of `script` installed in the VM now, by name, in section order
    /// (milestone 8 design FI2).
    private Map<String, Long> faultCounts(TestScript script) {
        var counts = new LinkedHashMap<String, Long>();
        for (var section : script.sections()) {
            if (section instanceof TestScript.ModuleSection module) {
                try {
                    counts.put(module.moduleName(), vm.faultCount(module.moduleName()));
                } catch (IllegalArgumentException | IllegalStateException notInstalled) {
                    // A module that failed to install, or a VM a restore left unusable, has no count.
                }
            }
        }
        return counts;
    }

    /// Runs one section: performs its setup steps, then loads its module or evaluates its snippet, or runs the
    /// batch it starts; returns whether the next section should run.
    private boolean runSection(TestScript.Section section) {
        if (section instanceof TestScript.BatchSection batchSection) {
            return runBatchStartingWith(batchSection);
        }
        if (!section.setup().stream().allMatch(this::performed)) {
            return false;
        }
        return switch (section) {
            case TestScript.ModuleSection module ->
                loadSection(script.sourceName(), module)
                        && advance(module.advances())
                        && inspect(module.inspections(), module.moduleName());
            case TestScript.SnippetSection snippet ->
                evaluateSection(script.sourceName(), snippet)
                        && advance(snippet.advances())
                        && inspect(snippet.inspections(), null);
            case TestScript.BatchSection _ -> throw new IllegalStateException("a batch runs at its first section");
        };
    }

    /// Runs the ticks `advances` give, in order (milestone 10), and checks the VM after each; returns whether the
    /// next section should run: not after a tick trapped.
    private boolean advance(List<TestScript.Advance> advances) {
        for (var advance : advances) {
            for (var count = 0; count < advance.times(); count++) {
                try {
                    if (advance.ticks() >= 0) {
                        vm.advanceTicks(advance.ticks());
                    } else {
                        vm.advance(advance.seconds());
                    }
                } catch (ScriptTrap raised) {
                    trapped(raised);
                    return false;
                } finally {
                    VmInvariants.check(vm);
                }
            }
        }
        return true;
    }

    /// Prints each definition `inspections` name as the VM's inspection describes it (milestone 9 design 2), looked
    /// up in the module `moduleName` first, if any, then among the globals, then as `MODULE.NAME`; returns `true`,
    /// the file going on.
    private boolean inspect(List<TestScript.Inspect> inspections, @Nullable String moduleName) {
        if (inspections.isEmpty()) {
            return true;
        }
        var inspection = vm.inspect();
        for (var inspect : inspections) {
            if (inspect.name().equals(COROUTINES_INSPECTION)) {
                printCoroutines(inspection);
                continue;
            }
            var definition = findDefinition(inspection, inspect.name(), moduleName);
            if (definition == null) {
                throw new TestScriptException(
                        "line " + inspect.line() + ": the VM's inspection has no definition '" + inspect.name() + "'");
            }
            var value = definition.value().map(text -> " = " + text).orElse("");
            capturePrintedText(inspect.name() + ": " + definition.type() + value);
        }
        return true;
    }

    /// Prints the live coroutines of `inspection` (milestone 10 design 8), one line each in start order, or that
    /// there is none.
    private void printCoroutines(Inspection inspection) {
        if (inspection.coroutines().isEmpty()) {
            capturePrintedText("coroutines: none");
        }
        for (var coroutine : inspection.coroutines()) {
            capturePrintedText("coroutine " + coroutine);
        }
    }

    /// Returns the definition `name` of `inspection`: of the module `moduleName`, if any, else a global one, else
    /// `MODULE.NAME`'s, `MODULE` dotted or not, its shortest prefix first; `null` if there is none.
    private static Inspection.@Nullable Definition findDefinition(
            Inspection inspection, String name, @Nullable String moduleName) {
        var own = moduleName == null ? null : moduleDefinition(inspection, moduleName, name);
        if (own != null) {
            return own;
        }
        for (var global : inspection.globals()) {
            if (global.name().equals(name)) {
                return global;
            }
        }
        for (var dot = name.indexOf('.'); dot >= 0; dot = name.indexOf('.', dot + 1)) {
            var found = moduleDefinition(inspection, name.substring(0, dot), name.substring(dot + 1));
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Inspection.@Nullable Definition moduleDefinition(
            Inspection inspection, String moduleName, String name) {
        for (var module : inspection.modules()) {
            if (module.name().equals(moduleName)) {
                for (var definition : module.definitions()) {
                    if (definition.name().equals(name)) {
                        return definition;
                    }
                }
            }
        }
        return null;
    }

    /// Performs `step` as [#perform(SetupStep)] does, and returns whether the file goes on: a save and restore
    /// stops it when an initialiser the restore runs traps, such as one of a module a save of chosen modules left
    /// out, the trap being the file's, and the file staying in the VM it saved.
    private boolean performed(SetupStep step) {
        if (!(step instanceof SetupStep.SaveAndRestore)) {
            perform(step);
            return true;
        }
        try {
            perform(step);
            return true;
        } catch (ScriptTrap raised) {
            trapped(raised);
            return false;
        }
    }

    /// Performs a setup step: a save and restore, an answer of the restores' migration, a watch, or a step performed
    /// through the public API, which the host notes so that it can declare the same bindings on a restored VM.
    private void perform(SetupStep step) {
        switch (step) {
            case SetupStep.SaveAndRestore saveAndRestore ->
                continueInRestoredVm(saveAndRestore.line(), saveAndRestore.modules());
            case SetupStep.Migrate migrate -> roundTrip.addAnswer(migrate.answer());
            case SetupStep.Watch watch -> {
                watches.add(watch);
                performWatch(vm, watch);
            }
            default -> roundTrip.recordBinding(step, performOn(vm, hostArrays, step, null));
        }
    }

    /// Watches the path of `watch` in `target` (`vm.watch`), printing `changed PATH` each time the watch fires.
    private void performWatch(Vm target, SetupStep.Watch watch) {
        Runnable listener = () -> capturePrintedText("changed " + watch.path());
        var moduleName = watch.moduleName();
        try {
            if (moduleName == null) {
                target.watch(watch.path(), listener);
            } else {
                target.watch(moduleName, watch.path(), listener);
            }
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            var failure = new TestScriptException(
                    "line " + watch.line() + ": the VM rejected the setup directive: " + rejected.getMessage());
            failure.initCause(rejected);
            throw failure;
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
                case SetupStep.Seed _,
                        SetupStep.PermitReplacement _,
                        SetupStep.EventTraps _,
                        SetupStep.Limits _,
                        SetupStep.SwitchModule _ -> configure(target, step);
                case SetupStep.SaveAndRestore _, SetupStep.Migrate _, SetupStep.Watch _ ->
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
            case SetupStep.Limits limits -> target.setLimits(limits.limits());
            case SetupStep.PermitReplacement permit -> target.permitReplacement(permit.path(), permit.moduleName());
            case SetupStep.EventTraps traps ->
                target.setEventTrapListener(traps.stop() ? this::stopAtHandlerTrap : this::printHandlerTrap);
            case SetupStep.SwitchModule module when module.enable() -> target.enableModule(module.moduleName());
            case SetupStep.SwitchModule module -> target.disableModule(module.moduleName());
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
        var results = results(BatchCompiler.compileAll(
                batch, runtime.globals().scope(), runtime.engineState().compilerSettings()));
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
            moduleSources.put(section.moduleName(), Source.of(script.sourceName(), section.text()));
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
    /// and installed without the caches, whose keys hold only the text (milestone 2 design 12.2); in the
    /// scope of its module, if it names one (milestone 9 design 5).
    private boolean evaluateSection(String sourceName, TestScript.SnippetSection section) {
        var source = Source.of(sourceName, section.text());
        var expected = section.expectedOn(runtime.engineState().javaClasses());
        var module = section.module();
        var compiled = module == null
                ? Compiler.compileSnippet(
                        source,
                        expected,
                        runtime.globals().scope(),
                        runtime.engineState().compilerSettings())
                : runtime.compileInModule(module, source, expected);
        diagnostics.addAll(compiled.diagnostics());
        if (compiled.hasErrors() || !checkClasses(compiled)) {
            return false;
        }
        var before = script.transactional() ? RecordedState.of(vm) : null;
        try {
            var result = runSnippet(compiled, module);
            if (result != null) {
                output.add(textForm(result));
            }
            return true;
        } catch (ScriptTrap raised) {
            trapped(raised);
            requireRolledBack(before);
            return false;
        } catch (AbortedTransaction aborted) {
            requireRolledBack(before);
            return true;
        } finally {
            VmInvariants.check(vm);
        }
    }

    /// Runs the snippet `compiled`, in the scope of `module` if it is not `null`, in a transaction of its own under
    /// `// setup: transactional` (milestone 8 design 16.1), which the sweep's transactional leg may abort once the
    /// snippet ran ([Transactions]).
    ///
    /// @throws AbortedTransaction if the sweep aborted the transaction
    private @Nullable Object runSnippet(CompilationResult compiled, @Nullable String module) {
        if (!script.transactional()) {
            return runIn(compiled, module);
        }
        var result = new Object[1];
        transactions.running(true);
        try {
            vm.transaction(() -> {
                result[0] = runIn(compiled, module);
                if (transactions.abortAfterSection()) {
                    throw new AbortedTransaction();
                }
            });
        } finally {
            transactions.running(false);
        }
        return result[0];
    }

    private @Nullable Object runIn(CompilationResult compiled, @Nullable String module) {
        return module == null ? runtime.snippets().run(compiled) : runtime.runInModule(module, compiled);
    }

    /// Checks that the VM's state is `before`, its state before a transaction that rolled back, unless `before` is
    /// `null`: the section ran outside any transaction.
    private void requireRolledBack(@Nullable RecordedState before) {
        if (before == null) {
            return;
        }
        var after = RecordedState.of(vm);
        var beforeBytes = before.bytes();
        var afterBytes = after.bytes();
        if (!Arrays.equals(beforeBytes, afterBytes)) {
            classProblems.add("a rolled-back transaction changed the VM: its state differs from before, first at byte "
                    + Arrays.mismatch(beforeBytes, afterBytes));
        }
        if (!before.scheduler().equals(after.scheduler())) {
            classProblems.add("a rolled-back transaction changed the VM's coroutines:\n" + before.scheduler()
                    + "\nbecame\n" + after.scheduler());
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
        var fallback = raised.kind() == TrapKind.CALL_DEPTH_EXCEEDED && raised.getCause() instanceof StackOverflowError;
        if (!fallback && VmInvariants.countsDirty(vm)) {
            classProblems.add("the trap '" + raised.getMessage() + "' left the counts dirty");
        }
    }

    /// Runs the batch whose first section is `first`, reloaded or restored (milestone 7 design 16.6); returns
    /// whether the next section should run. The later sections of a batch run with its first.
    private boolean runBatchStartingWith(TestScript.BatchSection first) {
        var batch = script.batches().stream()
                .filter(sections -> sections.getFirst().equals(first))
                .findFirst()
                .orElse(null);
        if (batch == null) {
            return true;
        }
        return first.route() == TestScript.Route.RELOAD ? reloadBatch(batch) : restoreBatch(batch);
    }

    /// `// reload:` sections: performs the batch's setup steps, compiles its modules for a reload against the
    /// VM's definitions and reloads them with the file's migration (`vm.reload`), printing each entry of the
    /// report, or each unresolved mismatch, as `migration: DESCRIPTION`; returns whether the next section should
    /// run. After it, the VM keeps [VmInvariants#checkAfterReload(Vm, VmInvariants.Slots)]; a reload that fails
    /// must leave it as it was, saving the same bytes, and the file goes on in it.
    private boolean reloadBatch(List<TestScript.BatchSection> batch) {
        batch.getFirst().setup().forEach(this::perform);
        var results = results(BatchCompiler.compileReload(
                batchSources(batch, new LinkedHashMap<>()),
                runtime.globals().scope(),
                runtime.engineState().compilerSettings()));
        if (!acceptCompiled(results, runtime)) {
            return false;
        }
        var slots = VmInvariants.slotsOf(vm);
        var before = roundTrip.save(vm);
        @Nullable String failure = null;
        try {
            printMigration(runtime.reload(results, roundTrip.migration()));
            roundTrip.recordReloaded(results);
            batch.forEach(section -> moduleSources.put(section.moduleName(), sourceOf(section)));
        } catch (StateMismatchException unresolved) {
            printMigration(unresolved.unresolved());
            failure = firstLine(unresolved);
        } catch (IllegalArgumentException | IllegalStateException | ScriptTrap refused) {
            failure = firstLine(refused);
        }
        VmInvariants.checkAfterReload(vm, slots);
        if (failure != null) {
            requireSameSave(before, batch.getFirst());
        }
        batches.add(new Outcome.BatchResult(batch.getFirst().line(), failure));
        return true;
    }

    /// `// restore:` sections: saves the VM, creates a new VM of the file's restore engine, performs on it again
    /// the host bindings of the steps performed so far but those the batch's setup steps define again, then the
    /// batch's setup steps, compiles for it every installed module, the batch's versions instead of their
    /// own and its new modules besides, and restores the save into it with the file's migration (`vm.restore`),
    /// printing each entry of the report, or each unresolved mismatch, as `migration: DESCRIPTION`; returns
    /// whether the next section should run. The file goes on in the new VM, which keeps [VmInvariants], or, if
    /// the restore fails, in the VM it saved, unchanged.
    private boolean restoreBatch(List<TestScript.BatchSection> batch) {
        var setup = batch.getFirst().setup();
        setup.stream()
                .filter(SetupStep.Migrate.class::isInstance)
                .forEach(step -> roundTrip.addAnswer(((SetupStep.Migrate) step).answer()));
        var bytes = roundTrip.save(vm);
        var targetEngine = restoreEngine();
        var target = newVm(targetEngine);
        var targetArrays =
                hostArrays.sameArraysOn(target, script.restoreEngine().hostArraysNotBoundAgain());
        script.restoreEngine().hostArrays().forEach(targetArrays::bind);
        var bindings = bindingsOfRestore(target, targetArrays, setup);
        var targetRuntime = ApiAccess.factory().runtimeOf(target);
        var sources = new LinkedHashMap<>(moduleSources);
        var results = results(BatchCompiler.compileAll(
                batchSources(batch, sources),
                targetRuntime.globals().scope(),
                targetRuntime.engineState().compilerSettings()));
        if (!acceptCompiled(results, targetRuntime)) {
            return false;
        }
        @Nullable String failure = null;
        try {
            printMigration(roundTrip.restoreChanged(targetRuntime, bytes, results));
            VmInvariants.check(target);
            results.forEach(module -> StateSchemaAgreement.check(targetRuntime, module));
            vm = target;
            runtime = targetRuntime;
            hostArrays = targetArrays;
            engine = targetEngine;
            moduleSources = sources;
            roundTrip.recordRestored(results, bindings);
            watchAgain();
        } catch (StateMismatchException unresolved) {
            printMigration(unresolved.unresolved());
            failure = firstLine(unresolved);
        } catch (IllegalArgumentException | IllegalStateException | ScriptTrap refused) {
            failure = firstLine(refused);
        }
        if (failure != null) {
            VmInvariants.check(vm);
            requireSameSave(bytes, batch.getFirst());
        }
        batches.add(new Outcome.BatchResult(batch.getFirst().line(), failure));
        return true;
    }

    /// Performs on `target`, a new VM whose host arrays are bound to `arrays`, the host bindings performed so
    /// far, but those whose path a step of `setup` defines, then the steps of `setup` but its migration answers;
    /// returns them, each with the object it created.
    private List<SuiteRoundTrip.Binding> bindingsOfRestore(Vm target, BoundHostArrays arrays, List<SetupStep> setup) {
        var redefined = setup.stream()
                .map(StandardTestHost::pathOf)
                .filter(Objects::nonNull)
                .toList();
        var bindings = new ArrayList<SuiteRoundTrip.Binding>();
        for (var binding : roundTrip.bindings()) {
            if (!redefined.contains(pathOf(binding.step()))) {
                bindings.add(binding);
            }
        }
        bindAgain(target, arrays, bindings);
        for (var step : setup) {
            if (!(step instanceof SetupStep.Migrate)) {
                bindings.add(new SuiteRoundTrip.Binding(step, performOn(target, arrays, step, null)));
            }
        }
        return bindings;
    }

    /// Returns the global path `step` defines, or `null` if it defines none.
    private static @Nullable String pathOf(SetupStep step) {
        return switch (step) {
            case SetupStep.DefineVariable variable -> variable.path();
            case SetupStep.DefineObject object -> object.path();
            case SetupStep.DefineConstant constant -> constant.path();
            case SetupStep.DefineFunction function -> function.path();
            default -> null;
        };
    }

    /// Returns the engine of the file's restores of changed code, built once ([TestEngines#forRestore]).
    private Engine restoreEngine() {
        var built = restoreEngine;
        if (built == null) {
            built = script.restoreEngine().isSame() ? engine : TestEngines.forRestore(script, borrowChecks);
            restoreEngine = built;
        }
        return built;
    }

    /// Returns the sources of a batch's compilation: the modules of `sources`, the texts of installed modules by
    /// name, with each section of `batch` replacing the text of its module or added after them, and each
    /// `// restore: name removed` section removing its module; `sources` is updated so.
    private static List<CompilationResult> results(List<ModuleCompilation> compilations) {
        return compilations.stream().map(ModuleCompilation::result).toList();
    }

    private List<BatchCompiler.BatchSource> batchSources(
            List<TestScript.BatchSection> batch, Map<String, Source> sources) {
        for (var section : batch) {
            if (section.removed()) {
                sources.remove(section.moduleName());
            } else {
                sources.put(section.moduleName(), sourceOf(section));
            }
        }
        var batchSources = new ArrayList<BatchCompiler.BatchSource>();
        sources.forEach((name, source) -> batchSources.add(new BatchCompiler.BatchSource(source, name)));
        return batchSources;
    }

    private Source sourceOf(TestScript.BatchSection section) {
        return Source.of(script.sourceName(), section.text());
    }

    /// Records the diagnostics of `results`, compiled for `target`, and checks their classes against its engine;
    /// returns whether they may be installed.
    private boolean acceptCompiled(List<CompilationResult> results, VmRuntime target) {
        var compiles = true;
        for (var compiled : results) {
            diagnostics.addAll(compiled.diagnostics());
            compiles &= !compiled.hasErrors() && checkClasses(compiled, target);
        }
        return compiles;
    }

    /// Prints each mismatch of a reload's or a restore's report, or of those it left unresolved, as
    /// `migration: DESCRIPTION` (milestone 7 design 16.6).
    private void printMigration(List<Mismatch> mismatches) {
        mismatches.forEach(mismatch -> output.add("migration: " + mismatch.description()));
    }

    /// Checks that the VM, after the failed batch starting with `first`, saves `before`, the bytes it saved
    /// before the batch.
    private void requireSameSave(byte[] before, TestScript.BatchSection first) {
        var after = roundTrip.save(vm);
        if (!Arrays.equals(before, after)) {
            classProblems.add("the failed " + first.route().word() + " of line " + first.line() + " changed the VM: "
                    + "it saves other bytes than before, first at byte " + Arrays.mismatch(before, after));
        }
    }

    private static String firstLine(RuntimeException failure) {
        var message = String.valueOf(failure.getMessage());
        var end = message.indexOf('\n');
        return end < 0 ? message : message.substring(0, end);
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
    private void continueInRestoredVm(int line, @Nullable List<String> modules) {
        try {
            if (modules == null) {
                restoredCopy(roundTrip.save(vm), true);
            } else {
                var saved = Set.copyOf(modules);
                restoredCopy(roundTrip.save(vm, saved), saved, true);
            }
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
        restoredCopy(bytes, null, goOn);
    }

    /// Restores `bytes`, a save of the state of the modules `saved`, or of all if it is `null`, as
    /// [#restoredCopy(byte\[\], boolean)] does, checking that the restored VM saves the same bytes of them.
    private void restoredCopy(byte[] bytes, @Nullable Set<String> saved, boolean goOn) {
        var restoredVm = newVm(engine);
        var restoredArrays = hostArrays.sameArraysOn(restoredVm);
        bindAgain(restoredVm, restoredArrays, roundTrip.bindings());
        var restoredRuntime = ApiAccess.factory().runtimeOf(restoredVm);
        roundTrip.restore(restoredVm, restoredRuntime, bytes, saved, this::capturePrintedText);
        if (goOn) {
            vm = restoredVm;
            runtime = restoredRuntime;
            hostArrays = restoredArrays;
            watchAgain();
        }
    }

    /// Watches again, in the VM the host now goes on in, the paths of the watch steps performed so far: watches are
    /// not saved (milestone 9 design 3.2), so a host that goes on in a restored VM watches it anew.
    private void watchAgain() {
        watches.forEach(watch -> performWatch(vm, watch));
    }

    /// Performs again on `target`, a new VM whose host arrays are bound to `arrays`, the steps of `bindings`,
    /// each with the object it created (milestone 7 design 16.6, S14): host arrays are bound already, and the
    /// generator is restored.
    private void bindAgain(Vm target, BoundHostArrays arrays, List<SuiteRoundTrip.Binding> bindings) {
        for (var binding : bindings) {
            var step = binding.step();
            switch (step) {
                case SetupStep.DefineHostArray _, SetupStep.Seed _ -> {
                    // Bound to the same arrays; the generator is restored.
                }
                case SetupStep.SwitchModule _ -> {
                    // A restore enables every module (milestone 8 design FI4).
                }
                case SetupStep.PermitReplacement permit -> permitAgain(target, permit);
                default -> performOn(target, arrays, step, binding.instance());
            }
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
            roundTripProblems.add(NEEDLESS_OPT_OUT + " (" + noRoundTrip + "), but its end state round-trips: remove "
                    + "the directive");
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
            case Integer _, Long _, Boolean _, String _ -> result.toString();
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

    /// Creates a VM of `target` that prints into the output, whose bridges of global variables are recorded for
    /// the digest of unmetered classes.
    private Vm newVm(Engine target) {
        var created = target.newVm(this::capturePrintedText);
        if (target.metering()) {
            // A metered file runs under no limit but those its own directives set (milestone 8 plan refinement 19).
            created.setLimits(ResourceLimits.NONE);
        } else {
            ApiAccess.factory()
                    .runtimeOf(created)
                    .captureGlobalBridges(
                            (unitName, classBytes) -> unmeteredClasses.add(new GeneratedClass(unitName, classBytes)));
        }
        return created;
    }

    private boolean checkClasses(CompilationResult compiled) {
        return checkClasses(compiled, runtime);
    }

    /// Verifies the classes of `compiled`, audits them against the sandbox and the Java classes of `target`'s
    /// engine, checks their register discipline and, compiled metered, their charges of the meter
    /// ([MeteringAudit]); returns whether no class has a problem. Unmetered classes are kept for the digest.
    private boolean checkClasses(CompilationResult compiled, VmRuntime target) {
        var javaClasses = target.engineState().javaClasses();
        var metered = target.engineState().compilerSettings().metered();
        for (var generatedClass : compiled.classes()) {
            if (!metered) {
                unmeteredClasses.add(generatedClass);
            }
            var bytes = generatedClass.classBytes();
            ModuleClassEmitter.classFileApi(javaClasses)
                    .verify(bytes)
                    .forEach(error ->
                            classProblems.add(generatedClass.binaryName() + " does not verify: " + error.getMessage()));
            SandboxAudit.violations(bytes, javaClasses, metered)
                    .forEach(violation ->
                            classProblems.add(generatedClass.binaryName() + " leaves the sandbox: " + violation));
            RegisterDiscipline.violations(bytes)
                    .forEach(violation -> classProblems.add(
                            generatedClass.binaryName() + " breaks the register discipline: " + violation));
            if (metered) {
                MeteringAudit.violations(bytes)
                        .forEach(violation -> classProblems.add(
                                generatedClass.binaryName() + " misses a charge of the meter: " + violation));
            }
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

    /// What the limit sweep's transactional leg does around each transaction of a `// setup: transactional` run
    /// (milestone 8 design 16.2 point 3).
    interface Transactions {

        /// Does nothing, and aborts no transaction.
        Transactions NONE = new Transactions() {
            @Override
            public void running(boolean running) {
                // Nothing to tell.
            }

            @Override
            public boolean abortAfterSection() {
                return false;
            }
        };

        /// Tells that a transaction's action begins to run, or has ended, `running` saying which.
        void running(boolean running);

        /// Returns whether the action of the transaction that runs throws a host exception once its snippet ran,
        /// which rolls it back.
        boolean abortAfterSection();
    }

    /// The host exception that aborts a transaction once its snippet ran.
    private static final class AbortedTransaction extends RuntimeException {

        private static final long serialVersionUID = 1L;

        AbortedTransaction() {
            super("the host aborts the transaction");
        }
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

    /// The state of a VM that a rolled-back transaction must leave as it was: the bytes of its state, and the
    /// description of its scheduler of coroutines, which also shows what the bytes do not: frame slots out of their
    /// live sets.
    private static final class RecordedState {

        private final byte[] bytes;
        private final String scheduler;

        private RecordedState(byte[] bytes, String scheduler) {
            this.bytes = bytes;
            this.scheduler = scheduler;
        }

        static RecordedState of(Vm vm) {
            return new RecordedState(VmInvariants.stateBytes(vm), VmInvariants.schedulerState(vm));
        }

        byte[] bytes() {
            return bytes;
        }

        String scheduler() {
            return scheduler;
        }
    }
}
