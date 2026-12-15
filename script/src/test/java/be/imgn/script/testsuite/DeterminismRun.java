package be.imgn.script.testsuite;

import be.imgn.script.Engine;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Runs suite files metered under a [ChargeTrace] and returns the fingerprint of each run (milestone 8 design
/// 16.3, `DeterminismTest`): in the test JVM, and, through [#main], in a child JVM with `-Xint`, which writes
/// them to a file.
public final class DeterminismRun {

    /// The separator of a file's source name and its fingerprint in the child's output.
    static final String SEPARATOR = "\t";

    private DeterminismRun() {}

    /// Runs the files whose source names follow the output path in `arguments`, in that order, and writes one line
    /// per file to the output: its source name and its fingerprint.
    public static void main(String[] arguments) throws IOException {
        var lines = new ArrayList<String>();
        for (var entry :
                fingerprints(List.of(arguments).subList(1, arguments.length)).entrySet()) {
            lines.add(entry.getKey() + SEPARATOR + entry.getValue());
        }
        Files.write(Path.of(arguments[0]), lines);
    }

    /// Returns the fingerprint of the metered run of each file of `sourceNames`, by source name, in order.
    static Map<String, String> fingerprints(List<String> sourceNames) {
        warmUp();
        var fingerprints = new LinkedHashMap<String, String>();
        for (var sourceName : sourceNames) {
            fingerprints.put(sourceName, fingerprint(scriptOf(sourceName)));
        }
        return fingerprints;
    }

    /// Runs the metered warm-up, which the first metered VM of the process runs, before any trace is installed: its
    /// charges are no file's.
    static void warmUp() {
        Engine.builder().metering(true).build().newVm(_ -> {});
    }

    /// Returns the metered form of the suite file `sourceName`.
    static TestScript scriptOf(String sourceName) {
        var file = SuiteFiles.suiteRoot().resolve(sourceName);
        return TestScriptParser.parse(sourceName, SuiteFiles.read(file)).asMetered();
    }

    /// Runs `script` under a trace, and returns the trace's fingerprint, followed by the mismatches of the run with
    /// the file's expectations, if any.
    static String fingerprint(TestScript script) {
        var traced = traced(script);
        return traced.mismatches().isEmpty() ? traced.fingerprint() : traced.fingerprint() + " " + traced.mismatches();
    }

    /// Runs `script` under a trace, and returns the trace's fingerprint and the mismatches of the run with the
    /// file's expectations.
    static Traced traced(TestScript script) {
        var trace = new ChargeTrace();
        RuntimeHooks.install(trace);
        Outcome outcome;
        try {
            outcome = StandardTestHost.run(script);
        } finally {
            RuntimeHooks.remove();
        }
        return new Traced(trace.fingerprint(), OutcomeComparison.mismatches(script, outcome));
    }

    /// The fingerprint of a traced run, and the mismatches of the run with its file's expectations.
    record Traced(String fingerprint, List<String> mismatches) {}
}
