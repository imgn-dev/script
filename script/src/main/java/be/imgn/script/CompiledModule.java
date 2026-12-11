package be.imgn.script;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import java.util.List;

/// A module compiled by an [Engine] and not yet installed: the result of [Engine#compile(Source, VmDefinitions)] and
/// [Vm#load(Source)], and of [Engine#compileAll(List, VmDefinitions)] and [Vm#loadAll(List)].
///
/// A compiled module holds no VM state. It can be installed with [Vm#install(CompiledModule)] into every VM of
/// the engine that compiled it where the definitions it uses, those of the modules it imports included, are
/// unchanged; each VM defines its own classes from it. It is immutable and thread-safe.
///
/// @since 0.1.0
public final class CompiledModule {

    private final Engine engine;
    private final CompilationResult result;
    private final List<Diagnostic> warnings;

    CompiledModule(Engine engine, CompilationResult result) {
        this.engine = engine;
        this.result = result;
        this.warnings = DiagnosticOrder.sorted(result.diagnostics()).stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.WARNING)
                .toList();
    }

    /// Returns the module's name, derived from its source name (see [Source]).
    ///
    /// @return the name of the module
    /// @since 0.1.0
    public String moduleName() {
        return result.moduleName();
    }

    /// Returns the name of the source the module was compiled from.
    ///
    /// @return the source name
    /// @since 0.1.0
    public String sourceName() {
        return result.sourceName();
    }

    /// Returns the warnings the compiler reported, in source order (by start, then in the order they were reported).
    ///
    /// @return the warnings, unmodifiable; empty if there are none
    /// @since 0.1.0
    public List<Diagnostic> warnings() {
        return warnings;
    }

    Engine engine() {
        return engine;
    }

    CompilationResult compilationResult() {
        return result;
    }
}
