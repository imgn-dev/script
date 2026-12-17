package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.compiler.GeneratedClass;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What happened when a test file ran.
///
/// @param output the printed lines
/// @param diagnostics every diagnostic of every compiled section
/// @param installTraps the traps of the installations that were expected to trap, and did, in file order
/// @param trap the trap that ended the run, if any
/// @param classProblems verification errors and sandbox violations found in the generated classes
/// @param roundTripProblems what went wrong in the round trip of the end state (milestone 7 plan, refinement
///     10)
/// @param batches how each batch of reload or restore sections that ran ended, in file order (milestone 7
/// design
///     16.6)
/// @param classes the classes the run compiled in an unmetered engine, modules', snippets' and global
/// variables'
///     bridges, in the order they were compiled, for the digest of unmetered classes ([ClassDigests])
/// @param faultCounts the fault count of each module of the file installed at its end, by name (milestone 8)
/// @param liveCoroutines the number of coroutines live at the end of the file (milestone 10)
record Outcome(
        List<String> output,
        List<Diagnostic> diagnostics,
        List<InstallTrap> installTraps,
        @Nullable ScriptTrap trap,
        List<String> classProblems,
        List<String> roundTripProblems,
        List<BatchResult> batches,
        List<GeneratedClass> classes,
        Map<String, Long> faultCounts,
        int liveCoroutines) {

    Outcome {
        output = List.copyOf(output);
        diagnostics = List.copyOf(diagnostics);
        installTraps = List.copyOf(installTraps);
        classProblems = List.copyOf(classProblems);
        roundTripProblems = List.copyOf(roundTripProblems);
        batches = List.copyOf(batches);
        classes = List.copyOf(classes);
        faultCounts = Collections.unmodifiableMap(new LinkedHashMap<>(faultCounts));
    }

    /// Creates the outcome of a run without a round trip of its end state.
    Outcome(
            List<String> output,
            List<Diagnostic> diagnostics,
            List<InstallTrap> installTraps,
            @Nullable ScriptTrap trap,
            List<String> classProblems) {
        this(output, diagnostics, installTraps, trap, classProblems, List.of(), List.of(), List.of(), Map.of(), 0);
    }

    /// The trap of an installation that was expected to trap (milestone 6 plan, refinement 3).
    ///
    /// @param moduleName the module whose installation trapped
    /// @param trap the trap
    record InstallTrap(String moduleName, ScriptTrap trap) {}

    /// How a batch of reload or restore sections ended (milestone 7 design 16.6).
    ///
    /// @param line the line of the batch's first section
    /// @param failure the first line of the message of the exception the batch failed with, `null` if it
    ///     succeeded
    record BatchResult(int line, @Nullable String failure) {}
}
