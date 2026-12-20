package be.imgn.script;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.host.Exports;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.runtime.HostCalls;
import be.imgn.script.internal.vm.ModuleExport;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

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

    /// Returns the value of an exported constant of the module, as `type`, known before any VM installs it: the
    /// value [Vm#value(String, String, Class)] reads in a VM where the module is installed, since the compiler
    /// computes every `const`'s value and each VM's is that one. A host that only checks content, or reads balance
    /// values to generate data, needs no VM, and reads the constants of a module whose top-level code would trap.
    ///
    /// ```java
    /// // balance/hero.script: export const HEALTH = 30; export const START: HeroDef = HeroDef { ... };
    /// int health = module.value("HEALTH", Integer.class);
    /// HeroDef start = module.value("START", HeroDef.class);
    /// ```
    ///
    /// `type` chooses the form as for [Vm#value(String, String, Class)], whose forms and rules apply: `Integer`
    /// for `i32`, `Long` for `i64`, `Float` for `f32`, `Boolean` for `bool`, `String` for `string`, any record
    /// declared or mapped to a struct, an [Optional] for an `Option`, the Java enum mapped to an enum or `String`,
    /// [Object] for the default form; a form that could read `null` is refused, and
    /// [#optionalValue(String, Class)] reads it. The value is a new Java object on every call. Every constant of
    /// a compiled module has its value; one whose type cannot cross to the host, such as a function type, is
    /// refused as [Vm#value(String, String, Class)] refuses it. A module variable (`let` or `var`) has a value only
    /// in a VM, once the module's top-level code has run, and is refused.
    ///
    /// @param <T> the type of the value
    /// @param name the name of the exported constant
    /// @param type the class to read the value as
    /// @return the value
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if the module exports no constant `name`, saying what it is if it exports
    ///     a variable, a function or a type of that name; if `type` is a primitive class; or if the value's type
    ///     cannot cross to the host as `type`, or only in a form that can read `null`; the message then shows both
    /// @since 0.1.0
    public <T> T value(String name, Class<T> type) {
        Objects.requireNonNull(name, "name");
        Vm.requireValueClass(type, "type");
        return type.cast(Objects.requireNonNull(constantValue(name, type, true), name));
    }

    /// Returns the value of an exported constant of the module, as `type`, or empty for the `None` of an `Option`
    /// or the `null` of a nullable type, known before any VM installs it: the value
    /// [Vm#optionalValue(String, String, Class)] reads in a VM where the module is installed, whose forms apply.
    /// The rules on constants are those of [#value(String, Class)].
    ///
    /// ```java
    /// // balance/hero.script: export const BOSS: Option<HeroDef> = None;
    /// Optional<HeroDef> boss = module.optionalValue("BOSS", HeroDef.class); // empty
    /// ```
    ///
    /// @param <T> the type of the value
    /// @param name the name of the exported constant
    /// @param type the class to read the value, or the payload of an `Option`, as
    /// @return the value, or empty for `null` or `None`
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException as [#value(String, Class)] does, except for a form that can read `null`
    /// @since 0.1.0
    public <T> Optional<T> optionalValue(String name, Class<T> type) {
        Objects.requireNonNull(name, "name");
        Vm.requireValueClass(type, "type");
        return Optional.ofNullable(type.cast(constantValue(name, type, false)));
    }

    /// Returns the exported constant `name` as `type`; with `nonNull`, a form that reads `null` is refused.
    private @Nullable Object constantValue(String name, Class<?> type, boolean nonNull) {
        var moduleInterface = Objects.requireNonNull(result.moduleInterface(), "moduleInterface");
        var what = "'" + name + "' of module '" + moduleName() + "'";
        return switch (moduleInterface.export(name)) {
            case ModuleExport.ConstantExport(var _, var constantType, var value) ->
                Exports.constantValue(
                        Exports.valueForm(
                                new HostForms(engine.state().javaClasses()),
                                constantType,
                                type,
                                nonNull,
                                what,
                                "CompiledModule.optionalValue()"),
                        value);
            case ModuleExport.VariableExport(var _, var _, var mutable) ->
                throw new IllegalArgumentException(what + " is a module variable, declared with "
                        + (mutable ? "var" : "let") + ": it has a value only in a VM where the module is installed; "
                        + "read it with Vm.value()");
            case ModuleExport.FunctionExport _ ->
                throw new IllegalArgumentException(what + " is a function: only a constant is read without a VM; "
                        + "check the function with functionMismatch()");
            case ModuleExport.TypeExport _ ->
                throw new IllegalArgumentException(what + " is a type: only a constant is read without a VM");
            case null ->
                throw new IllegalArgumentException("module '" + moduleName() + "' exports no constant '" + name
                        + "': the host reads exported constants only");
        };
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
    /// cross to the host, has a message whatever the interface. The method's types are those the interface gives
    /// them: through `interface Naming extends Supplier<String>`, `get` returns a `String`, as for
    /// [Vm#function(String, String, Class)]; a type variable the interface leaves unbound, as the raw `Supplier`
    /// does, stands for its bound.
    ///
    /// These rules let some results reach the host other than whole: a `void` method drops a function's value, a
    /// `String` method takes a `string?` or an `Option<string>` (`None` as `null`), and an `Optional<String>` an
    /// `Option<string?>`, whose `Some(null)` reads as empty. [#exactFunctionMismatch(String, Class)] refuses them.
    ///
    /// @param functionName the name of the exported function
    /// @param functionalInterface the host functional interface, as [Vm#function(String, String, Class)] takes it
    /// @return the message of what differs, or empty if the host can take the function through the interface
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionalInterface` is not a host functional interface, or the module
    ///     exports no function `functionName`
    /// @since 0.1.0
    public Optional<String> functionMismatch(String functionName, Class<?> functionalInterface) {
        return mismatchOf(functionName, functionalInterface, false);
    }

    /// Returns why the host could not take the exported function `functionName` through `functionalInterface`
    /// with its result whole, known before any VM installs the module: the message of
    /// [#functionMismatch(String, Class)], or else what would not reach the host as the function returns it. A host
    /// that never wants a `null` from a mod's function, nor a value dropped, checks the function with it.
    ///
    /// ```java
    /// // names.script: export fn title() -> string? { ... }
    /// module.functionMismatch("title", Naming.class); // empty: a null title crosses as null
    /// module.exactFunctionMismatch("title", Naming.class);
    /// // "cannot call function 'title' of module 'names' through Naming: the result of type 'string?' can be
    /// // or hold null as java.lang.String"
    /// ```
    ///
    /// On top of the rules of [#functionMismatch(String, Class)], it reports a function that returns a value
    /// through a method that returns `void`, which would drop it; a result whose form can be or hold `null`: a
    /// nullable type, such as `string?`, or an `Option` through a method that returns its value's class rather
    /// than an [Optional], `None` crossing as `null`, or a collection of those as a Java array or list; and an
    /// `Option` whose value is nullable through an `Optional`, such as `Option<string?>` through
    /// `Optional<String>`, whose `Some(null)` would cross as an empty `Optional`. A function that passes it passes
    /// [#functionMismatch(String, Class)] too, so [Vm#function(String, String, Class)] then takes it, with its
    /// result whole.
    ///
    /// @param functionName the name of the exported function
    /// @param functionalInterface the host functional interface, as [Vm#function(String, String, Class)] takes it
    /// @return the message of what differs, or empty if the host can take the function through the interface with
    ///     its result whole
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionalInterface` is not a host functional interface, or the module
    ///     exports no function `functionName`
    /// @since 0.1.0
    public Optional<String> exactFunctionMismatch(String functionName, Class<?> functionalInterface) {
        return mismatchOf(functionName, functionalInterface, true);
    }

    private Optional<String> mismatchOf(String functionName, Class<?> functionalInterface, boolean exact) {
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(functionalInterface, "functionalInterface");
        return HostCalls.functionMismatch(
                moduleName(),
                result.exportedFunctions(),
                functionName,
                functionalInterface,
                new HostForms(engine.state().javaClasses()),
                exact);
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
