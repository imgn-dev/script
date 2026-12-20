package be.imgn.script;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.host.Exports;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.runtime.HostCalls;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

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

    /// Returns why the host could not take the exported function `functionName` through `functionalInterface`,
    /// known before any VM installs the module: what [Vm#function(String, String, Class)] would throw, by exactly
    /// its rules, in a VM where the module is installed. A host checks a mod's functions with it when it loads
    /// them, and reports each wrong signature at the function's declaration ([#exports()]).
    ///
    /// ```java
    /// // spells.script: export fn cost(level: i32) -> i32 { ... }
    /// module.functionMismatch("cost", IntUnaryOperator.class); // empty
    /// module.functionMismatch("cost", IntSupplier.class);
    /// // "cannot call function 'cost' of module 'spells' through java.util.function.IntSupplier: its method
    /// // getAsInt takes 0 parameters, and the function 1"
    /// ```
    ///
    /// The message says what differs: the number of parameters; a parameter, by its index and name, with its
    /// script type and the Java type the interface declares, or what it would have to be; or the result. A
    /// function the host cannot call at all, a coroutine function or one whose signature has a type that cannot
    /// cross to the host, has a message whatever the interface.
    ///
    /// @param functionName the name of the exported function
    /// @param functionalInterface the host functional interface, as [Vm#function(String, String, Class)] takes it
    /// @return the message of what differs, or empty if the host can take the function through the interface
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionalInterface` is not a host functional interface, or the module
    ///     exports no function `functionName`
    /// @since 0.1.0
    public Optional<String> functionMismatch(String functionName, Class<?> functionalInterface) {
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(functionalInterface, "functionalInterface");
        return HostCalls.functionMismatch(
                moduleName(),
                result.exportedFunctions(),
                functionName,
                functionalInterface,
                new HostForms(engine.state().javaClasses()));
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

    /// Returns the engine that compiled the module: only the VMs of that engine install it
    /// ([Vm#install(CompiledModule)] refuses it in any other), so a host that is handed compiled modules and an
    /// engine can check that they belong together before it makes a VM.
    ///
    /// @return the engine that compiled the module
    /// @since 0.1.0
    public Engine engine() {
        return engine;
    }

    CompilationResult compilationResult() {
        return result;
    }
}
