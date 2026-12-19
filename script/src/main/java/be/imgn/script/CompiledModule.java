package be.imgn.script;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.host.Exports;
import java.util.List;
import java.util.Objects;

/// A module compiled by an [Engine] and not yet installed: the result of [Engine#compile(Source, VmDefinitions)] and
/// [Vm#load(Source)], and of [Engine#compileAll(List, VmDefinitions)] and [Vm#loadAll(List)]; or, compiled for a
/// reload, of [Engine#compileReload(List, VmDefinitions)], which only [Vm#installReload(List, Migration)] installs.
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
    private final boolean compiledForReload;
    private final LazyAnalysis analysis;

    CompiledModule(Engine engine, ModuleCompilation compilation, boolean compiledForReload) {
        this.engine = engine;
        this.result = compilation.result();
        this.analysis = new LazyAnalysis(compilation);
        this.compiledForReload = compiledForReload;
        this.warnings = DiagnosticOrder.sorted(result.diagnostics()).stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.WARNING)
                .toList();
    }

    /// Returns the module's name, its source's [Source#moduleName()]: given, or derived from its path
    /// (`monsters.skeleton` for `monsters/skeleton.script`).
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

    /// Returns the module's exported declarations, in source order, with their kinds, types and locations: what
    /// [Vm#exports(String)] lists once the module is installed, known here before any VM installs it.
    ///
    /// @return the exports, unmodifiable; empty if the module exports nothing
    /// @since 0.1.0
    public List<Export> exports() {
        var moduleInterface = Objects.requireNonNull(result.moduleInterface(), "moduleInterface");
        return Exports.of(moduleInterface, engine.state().javaClasses());
    }

    /// Returns the analysis of the module's source, the one [Engine#analyze(Source, VmDefinitions)] gives for the
    /// same source against the definitions it was compiled against: the same tokens, syntax tree, diagnostics (its
    /// warnings) and symbols, without parsing the source again. A host that reads the syntax tree of the sources it
    /// compiles, to check their content, takes it from here rather than analysing them as well. For a module of a
    /// batch ([Engine#compileAll(List, VmDefinitions)]), the definitions are those of the batch plus the
    /// interfaces of the modules compiled before it, which it may import.
    ///
    /// The analysis is built the first time this method is called, from what compiling kept: the module's syntax
    /// tree is checked again to record the symbols of its names, which compiling does not record, and nothing is
    /// lowered or generated. Until then, a compiled module keeps its source's tokens and syntax tree and the
    /// snapshot of the definitions it was compiled against; afterwards, the analysis too, which is returned again
    /// on every call.
    ///
    /// @return the analysis of the source
    /// @since 0.1.0
    public SourceAnalysis analysis() {
        return analysis.get();
    }

    /// Returns whether the module was compiled for a reload ([Engine#compileReload(List, VmDefinitions)]), so that
    /// only [Vm#installReload(List, Migration)] installs it.
    boolean compiledForReload() {
        return compiledForReload;
    }

    Engine engine() {
        return engine;
    }

    CompilationResult compilationResult() {
        return result;
    }
}
