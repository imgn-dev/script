package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptTrap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// What happened when a test file ran.
///
/// @param output the printed lines
/// @param diagnostics every diagnostic of every compiled section
/// @param installTraps the traps of the installations that were expected to trap, and did, in file order
/// @param trap the trap that ended the run, if any
/// @param classProblems verification errors and sandbox violations found in the generated classes
record Outcome(
        List<String> output,
        List<Diagnostic> diagnostics,
        List<InstallTrap> installTraps,
        @Nullable ScriptTrap trap,
        List<String> classProblems) {

    Outcome {
        output = List.copyOf(output);
        diagnostics = List.copyOf(diagnostics);
        installTraps = List.copyOf(installTraps);
        classProblems = List.copyOf(classProblems);
    }

    /// The trap of an installation that was expected to trap (milestone 6 plan, refinement 3).
    ///
    /// @param moduleName the module whose installation trapped
    /// @param trap the trap
    record InstallTrap(String moduleName, ScriptTrap trap) {}
}
