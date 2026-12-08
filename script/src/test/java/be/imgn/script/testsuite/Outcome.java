package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptTrap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// What happened when a test file ran.
///
/// @param output the printed lines
/// @param diagnostics every diagnostic of every compiled section
/// @param trap the trap that ended the run, if any
/// @param classProblems verification errors and sandbox violations found in the generated classes
record Outcome(
        List<String> output,
        List<Diagnostic> diagnostics,
        @Nullable ScriptTrap trap,
        List<String> classProblems) {

    Outcome {
        output = List.copyOf(output);
        diagnostics = List.copyOf(diagnostics);
        classProblems = List.copyOf(classProblems);
    }
}
