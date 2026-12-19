package be.imgn.script;

import be.imgn.script.internal.compiler.DiagnosticOrder;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Thrown when a source does not compile. It carries every diagnostic the compiler reported, so that a host can show
/// them all at once.
///
/// @since 0.1.0
public final class CompilationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// The diagnostics, in source order. Records are not serializable, so the field is transient, and `null` in a
    /// deserialized exception.
    private final transient @Nullable List<Diagnostic> diagnostics;

    /// The analyses of the sources compiled, built when first asked; transient, and `null` in a deserialized
    /// exception.
    private final transient @Nullable List<LazyAnalysis> analyses;

    private CompilationException(
            String quotedSourceNames, List<Diagnostic> sortedDiagnostics, List<LazyAnalysis> analyses) {
        super(describe(quotedSourceNames, sortedDiagnostics));
        this.diagnostics = sortedDiagnostics;
        this.analyses = List.copyOf(analyses);
    }

    /// Creates the exception for the diagnostics of `sourceName`, given in any order, without an analysis.
    static CompilationException of(String sourceName, List<Diagnostic> diagnostics) {
        return of(sourceName, diagnostics, List.of());
    }

    /// Creates the exception for the diagnostics of `sourceName`, given in any order, whose analysis, if it was
    /// compiled as a module, is in `analyses`.
    static CompilationException of(String sourceName, List<Diagnostic> diagnostics, List<LazyAnalysis> analyses) {
        return new CompilationException("'" + sourceName + "'", DiagnosticOrder.sorted(diagnostics), analyses);
    }

    /// Creates the exception for a batch whose sources, in dependency order, have the diagnostics
    /// `diagnosticsBySource`, each source's in any order: they are listed source after source, each source's in
    /// source order, and the message names the sources with errors; `analyses` are those of the sources compiled,
    /// in the same order.
    static CompilationException ofBatch(
            Map<String, List<Diagnostic>> diagnosticsBySource, List<LazyAnalysis> analyses) {
        var all = new ArrayList<Diagnostic>();
        var failing = new ArrayList<String>();
        for (var entry : diagnosticsBySource.entrySet()) {
            var sorted = DiagnosticOrder.sorted(entry.getValue());
            all.addAll(sorted);
            if (sorted.stream().anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)) {
                failing.add("'" + entry.getKey() + "'");
            }
        }
        return new CompilationException(namesOf(failing), List.copyOf(all), analyses);
    }

    /// Returns every diagnostic reported for the source, errors and warnings, in source order: by start, then in the
    /// order they were reported. For a batch ([Engine#compileAll(List, VmDefinitions)]), those of each source
    /// compiled, source after source in dependency order.
    ///
    /// @return the diagnostics; empty only for an exception that went through Java serialization, which does not
    ///     keep them (its message still lists them)
    /// @since 0.1.0
    public List<Diagnostic> diagnostics() {
        return diagnostics == null ? List.of() : diagnostics;
    }

    /// Returns the analyses of the sources that were compiled, each the one [Engine#analyze(Source, VmDefinitions)]
    /// gives for the source against the definitions it was compiled against: its tokens, its syntax tree, its
    /// diagnostics and its symbols, so that a host can read the tree of a source that failed without parsing it
    /// again. For [Engine#compile(Source, VmDefinitions)] and [Vm#load(Source)], the source's; for a batch
    /// ([Engine#compileAll(List, VmDefinitions)], [Engine#compileReload(List, VmDefinitions)] and the methods of
    /// [Vm] that call them), those of the sources compiled, in dependency order, a source with errors or not: a
    /// source not compiled, because it imports a source with errors or because sources import each other, has
    /// none. Each is built the first time this method is called, as [CompiledModule#analysis()] builds it; until
    /// then, the exception keeps each source's tokens and syntax tree and the definitions it was compiled against.
    ///
    /// @return the analyses, unmodifiable; empty for a snippet, which is no module, and for an exception that
    ///     went through Java serialization, which does not keep them
    /// @since 0.1.0
    public List<SourceAnalysis> analyses() {
        return analyses == null
                ? List.of()
                : analyses.stream().map(LazyAnalysis::get).toList();
    }

    /// Returns `'a'`, `'a' and 'b'`, or `'a', 'b' and 'c'`.
    private static String namesOf(List<String> quotedNames) {
        if (quotedNames.size() < 2) {
            return String.join("", quotedNames);
        }
        var allButLast = quotedNames.subList(0, quotedNames.size() - 1);
        return String.join(", ", allButLast) + " and " + quotedNames.getLast();
    }

    private static String describe(String quotedSourceNames, List<Diagnostic> diagnostics) {
        var errorCount = diagnostics.stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                .count();
        var description = new StringBuilder();
        description
                .append("compilation of ")
                .append(quotedSourceNames)
                .append(" failed with ")
                .append(errorCount);
        description.append(errorCount == 1 ? " error" : " errors");
        for (var diagnostic : diagnostics) {
            description.append('\n').append(diagnostic);
        }
        return description.toString();
    }
}
