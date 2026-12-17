package be.imgn.script.testsuite;

import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.parallel.ResourceLock;

/// The limit sweep (milestone 8 design 16.2), over every suite file in a metered engine, each under
/// `ResourceLimits.NONE` but for its own `// setup: limits` directives (plan refinement 19).
///
/// - **The first run** must meet the file's own expectations, the VM's invariants after each section and the
///   metering audit over every class it compiles ([be.imgn.script.internal.runtime.MeteringAudit]), as the
///   standard test host checks them: so metered code changes no behaviour, and misses no charge anywhere in the
///   suite. The run's [LimitSweep] hook records the site of every charge of the execution budget and the depth,
///   and of every growth of the VM size (plan step 4).
/// - **The injected traps**: for each of those sites, at its first and its last charge, the file runs again in
///   fresh VMs with a trap of that limit injected there. The trap must be raised at that site; then the VM must
///   keep its invariants after each section, round-trip its end state through a save with equal bytes, and run a
///   host call into each module with limits off ([LimitSweep#probe]). So no charge sits after a write that a trap
///   would leave half done, and every host entry restores the depth it found; the invariants include "the VM's
///   size equals the walk" (milestone 8 design VS5). The default build samples the sites of most files
///   ([#sampling], [#sweepsSizes]); `-Dlimits.sweep=full` reruns every site.
/// - **The transactional leg** (design 16.2 point 3, plan refinement 6), for a file with snippet sections: the
///   file runs again with each snippet section in a transaction of its own (`// setup: transactional`), which must
///   meet its expectations too; the sites of the charges inside the transactions get injected traps as above, and
///   one more rerun has the host abort every transaction after its section. After each rollback the VM must save
///   the bytes it saved before the transaction, its scheduler of coroutines be as it was, and it must keep its
///   invariants, as the standard test host checks.
@ResourceLock(SuiteFiles.SUITE_RUN)
class LimitSweepTest {

    /// The property that runs every site of every file when it is [#FULL].
    private static final String SWEEP_PROPERTY = "limits.sweep";

    private static final String FULL = "full";

    /// The directories whose files rerun at every site in the default build too.
    private static final List<String> SWEPT_IN_FULL = List.of("limits", "transactions", "faults", "events", "traps");

    /// The sampling of the other files in the default build, which keeps the sweep within its 40 s of build time
    /// (milestone 8 benchmarks, investigation item 5); the steps that add limits and legs measure it again.
    private static final int SAMPLED_EVERY = 8;

    /// The directory whose files sweep the sites of the VM size in the default build too.
    private static final String SIZE_DIRECTORY = "limits/size/";

    /// The share of the other files that sweep the sites of the VM size in the default build, one in this many,
    /// chosen by name (plan amendment 4.11): nearly every allocation is such a site, and recording one walks the
    /// stack, so that recording them in every file would add about 12 s to the sweep.
    private static final int SIZE_FILES_EVERY = 8;

    /// Runs the metered warm-up, which the first metered VM of the process runs, before any sweep is installed: its
    /// charges are no file's.
    @BeforeAll
    static void runTheMeteredWarmUp() {
        Engine.builder().metering(true).build().newVm(_ -> {});
    }

    @TestFactory
    Stream<DynamicNode> sweep() {
        return SuiteFiles.childrenOf(SuiteFiles.suiteRoot()).stream()
                .filter(LimitSweepTest::isScriptOrDirectory)
                .map(LimitSweepTest::nodeFor);
    }

    private static DynamicNode nodeFor(Path path) {
        var name = path.getFileName().toString();
        if (Files.isDirectory(path)) {
            var children = SuiteFiles.childrenOf(path).stream()
                    .filter(LimitSweepTest::isScriptOrDirectory)
                    .map(LimitSweepTest::nodeFor);
            return dynamicContainer(name, path.toUri(), children);
        }
        return dynamicTest(name, path.toUri(), () -> sweepFile(path));
    }

    private static void sweepFile(Path file) {
        var script = TestScriptParser.parse(SuiteFiles.sourceNameOf(file), SuiteFiles.read(file))
                .asMetered();
        var problems = new ArrayList<>(sweepLeg(script, LimitSweep.Leg.PLAIN));
        if (script.sections().stream().anyMatch(TestScript.SnippetSection.class::isInstance)) {
            var transactional = script.asTransactional();
            problems.addAll(sweepLeg(transactional, LimitSweep.Leg.TRANSACTIONAL));
            problems.addAll(rerun(transactional, LimitSweep.aborting(), "aborted transactions"));
        }
        if (!problems.isEmpty()) {
            throw new AssertionError(String.join("\n", problems));
        }
    }

    /// Runs `script` once recording the sites of `leg`, then once per sampled injection, and returns the problems
    /// found.
    private static List<String> sweepLeg(TestScript script, LimitSweep.Leg leg) {
        var recording = LimitSweep.recording(leg, sweepsSizes(script.sourceName()));
        var mismatches = OutcomeComparison.mismatches(script, runWith(recording, script, _ -> {}));
        if (!mismatches.isEmpty()) {
            throw new AssertionError(leg + " first run:\n" + String.join("\n", mismatches));
        }
        var problems = new ArrayList<String>();
        for (var injection : recording.injections(sampling(script.sourceName()))) {
            problems.addAll(rerun(script, LimitSweep.injecting(injection, leg), leg + " " + injection));
        }
        return problems;
    }

    /// Returns how sparsely the reruns of the file `sourceName` sample its sites (plan refinement 8): every site
    /// under `-Dlimits.sweep=full` and in the directories of [#SWEPT_IN_FULL], every [#SAMPLED_EVERY]-th elsewhere.
    private static int sampling(String sourceName) {
        var full = FULL.equals(System.getProperty(SWEEP_PROPERTY))
                || SWEPT_IN_FULL.stream().anyMatch(directory -> sourceName.startsWith(directory + "/"));
        return full ? 1 : SAMPLED_EVERY;
    }

    /// Returns whether the file `sourceName` sweeps the sites of the VM size: under `-Dlimits.sweep=full`, in
    /// [#SIZE_DIRECTORY], and one file in [#SIZE_FILES_EVERY] elsewhere, a function of its name. They are sampled
    /// as the file's other sites are ([#sampling]).
    private static boolean sweepsSizes(String sourceName) {
        return FULL.equals(System.getProperty(SWEEP_PROPERTY))
                || sourceName.startsWith(SIZE_DIRECTORY)
                || Math.floorMod(sourceName.hashCode(), SIZE_FILES_EVERY) == 0;
    }

    /// Reruns `script` with `sweep`, and returns the problems found, each prefixed with `label`.
    private static List<String> rerun(TestScript script, LimitSweep sweep, String label) {
        var probeProblems = new ArrayList<String>();
        Outcome outcome;
        try {
            outcome = runWith(sweep, script, vm -> probeProblems.addAll(sweep.probe(vm)));
        } catch (TestScriptException | AssertionError failure) {
            return List.of(label + ": " + failure.getMessage());
        }
        var problems = new ArrayList<String>();
        var injectedAt = sweep.injectedAt();
        var injection = sweep.injection();
        if (injectedAt != null && injection != null && !injectedAt.equals(injection.site())) {
            problems.add("trapped at " + injectedAt);
        }
        problems.addAll(outcome.classProblems());
        outcome.roundTripProblems().stream()
                .filter(problem -> !problem.startsWith(StandardTestHost.NEEDLESS_OPT_OUT))
                .forEach(problems::add);
        problems.addAll(probeProblems);
        return problems.stream().map(problem -> label + ": " + problem).toList();
    }

    /// Runs `script` with `sweep` installed on the thread, so that every metered VM of the run gets its meter.
    private static Outcome runWith(LimitSweep sweep, TestScript script, Consumer<Vm> atEnd) {
        RuntimeHooks.install(sweep);
        try {
            return StandardTestHost.run(script, atEnd, sweep);
        } finally {
            RuntimeHooks.remove();
        }
    }

    private static boolean isScriptOrDirectory(Path path) {
        return Files.isDirectory(path) || path.getFileName().toString().endsWith(SuiteFiles.SCRIPT_EXTENSION);
    }
}
