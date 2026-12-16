package be.imgn.script;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.SnippetKey;
import java.util.List;
import java.util.Optional;

/// A snippet compiled by an [Engine] and not yet installed: the result of
/// [Engine#compileSnippet(String, ScriptType, VmDefinitions)] and [Engine#compileSnippet(String, VmDefinitions)].
///
/// A compiled snippet holds no VM state. [Vm#snippet(CompiledSnippet, Class)] installs one with a stated result type
/// into any VM of the engine that compiled it whose definitions still match, and returns a handle on it; one with no
/// stated type cannot be installed, and only fills the engine's cache for [Vm#evaluate(String)]. It is immutable and
/// thread-safe.
///
/// @since 0.1.0
public final class CompiledSnippet {

    private final Engine engine;
    private final SnippetKey key;
    private final CompilationResult result;
    private final List<Diagnostic> warnings;

    CompiledSnippet(Engine engine, SnippetKey key, CompilationResult result) {
        this.engine = engine;
        this.key = key;
        this.result = result;
        this.warnings = DiagnosticOrder.sorted(result.diagnostics()).stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.WARNING)
                .toList();
    }

    /// Returns the snippet's text.
    ///
    /// @return the text the snippet was compiled from
    /// @since 0.1.0
    public String text() {
        return key.text();
    }

    /// Returns the result type the snippet was compiled for: [ScriptType#VOID] for a snippet without a value, the
    /// type of the record it returns for a struct (`ScriptType.of(Position.class)`), and nothing for a snippet
    /// compiled with no stated type.
    ///
    /// @return the stated result type, or an empty optional
    /// @since 0.1.0
    public Optional<ScriptType> resultType() {
        return switch (key.expected()) {
            case ExpectedResult.Exactly(var type) -> Optional.of(HostTypes.toScriptType(type));
            case ExpectedResult.AsRecord(var _, var record) -> Optional.of(ScriptType.of(record));
            // A compiled snippet is never a console line, whose result has no host type either.
            case ExpectedResult.Any _, ExpectedResult.Console _ -> Optional.empty();
        };
    }

    /// Returns the warnings the compiler reported, in source order (by start, then in the order they were reported).
    ///
    /// @return the warnings, unmodifiable; empty if there are none
    /// @since 0.1.0
    public List<Diagnostic> warnings() {
        return warnings;
    }

    /// Returns a description of the snippet with its text and stated result type, for debugging.
    ///
    /// @return a description of this compiled snippet
    /// @since 0.1.0
    @Override
    public String toString() {
        var type = resultType().map(ScriptType::name).orElse("no stated type");
        return "CompiledSnippet[" + type + ": " + key.text() + "]";
    }

    Engine engine() {
        return engine;
    }

    SnippetKey key() {
        return key;
    }

    CompilationResult compilationResult() {
        return result;
    }
}
