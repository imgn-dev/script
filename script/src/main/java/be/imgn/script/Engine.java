package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.DefinitionChecks.HostParameters;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.BatchCompiler;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.compiler.ParsedModule;
import be.imgn.script.internal.java.ClassDeclarations;
import be.imgn.script.internal.java.DeclarableClasses;
import be.imgn.script.internal.java.DeclarableClasses.ExportCheck;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructDeclaration;
import be.imgn.script.internal.runtime.AdapterUnits;
import be.imgn.script.internal.runtime.EventBridgeCompiler;
import be.imgn.script.internal.runtime.HostArrays;
import be.imgn.script.internal.runtime.HostEvents;
import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.SnippetCompiler;
import be.imgn.script.internal.runtime.TrapSettings;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SaveConfiguration;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.HostDescription;
import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.SequencedSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The immutable configuration VMs are created from: settings, the global constants, host functions and host arrays
/// every VM of the engine starts with, the Java classes scripts may use, and the Java records that stand for
/// structs ([Builder]). An engine is thread-safe and can be shared by many VMs.
///
/// ```java
/// var engine = Engine.create();
/// var vm = engine.newVm(System.out::println);
/// vm.load(Source.of("hello.script", "print(\"Hello\");"));
/// ```
///
/// An engine also compiles modules on any thread, against a snapshot of a VM's definitions
/// ([#compile(Source, VmDefinitions)], or several that import each other with
/// [#compileAll(List, VmDefinitions)]) and snippets ([#compileSnippet(String, ScriptType, VmDefinitions)]), so
/// that a host can compile in the background and install on the VM's thread.
///
/// Compiling recurses once per level of nesting of the code, which the language limits to 256 levels: the deepest
/// programs it accepts compile on a thread whose stack is 512 KiB or more. On a smaller stack, compiling a deeply
/// nested source, here or in a VM ([Vm#load(Source)], snippets), may throw a [StackOverflowError].
///
/// @since 0.1.0
public final class Engine {

    static {
        ApiAccess.register(new ApiFactory());
    }

    private final EngineState state;

    /// The limits of every new VM ([Builder#limits(ResourceLimits)]).
    private final ResourceLimits limits;

    /// Whether every VM of the engine times its modules and entry points ([Builder#timing(boolean)]).
    private final boolean timing;

    /// How the engine's traps are made: the exception types whose traps read their message alone
    /// ([Builder#plainTrapMessages(Class...)]), and whether they are light ([Builder#lightTraps(boolean)]).
    private final TrapSettings trapSettings;

    /// Whether scripts see only the members of declared classes that their declarations expose
    /// ([Builder#exposedMembersOnly(boolean)]).
    private final boolean exposedMembersOnly;

    /// The host's descriptions of the events, classes, structs and mapped enums.
    private final EngineDescriptions descriptions;

    private Engine(Builder builder) {
        this.limits = builder.limitsOfNewVms();
        this.timing = builder.timing;
        this.trapSettings = new TrapSettings(
                Collections.unmodifiableSequencedSet(new LinkedHashSet<>(builder.plainTrapMessages)),
                builder.lightTraps);
        this.exposedMembersOnly = builder.exposedMembersOnly;
        this.descriptions = builder.descriptions.build();
        var declarations = builder.classes.declarations().stream()
                .map(declaration -> exposedMembersOnly ? declaration.withExposedOnly() : declaration)
                .toList();
        var javaClasses = JavaClasses.of(declarations, List.copyOf(builder.structs), builder.lookups)
                .withEnumMappings(builder.enumMappings)
                .withLookups(builder.lookups);
        var definitions = builder.definitions.build(javaClasses, builder.builtInRandom, builder.ticksPerSecond);
        for (var path :
                builder.compilerSettings.moduleRules().declarationRules().keySet()) {
            if (definitions.scope().lookup(path) == null && !definitions.scope().isNamespace(path)) {
                throw new IllegalArgumentException(
                        "cannot restrict '" + path + "': the engine defines nothing at that path nor under it");
            }
        }
        var saveConfiguration = builder.saveConfiguration(definitions);
        this.state = new EngineState(
                builder.snippetCacheCapacity,
                definitions,
                javaClasses,
                builder.compilerSettings,
                EventBridgeCompiler.compile(definitions.events(), javaClasses, builder.unitSink),
                saveConfiguration,
                builder.unitSink);
        AdapterUnits.warmUp(javaClasses, timing);
    }

    /// Creates an engine with the default configuration; the same as `builder().build()`.
    ///
    /// @return a new engine
    /// @since 0.1.0
    public static Engine create() {
        return builder().build();
    }

    /// Returns a builder of an engine, with the default configuration.
    ///
    /// @return a new builder
    /// @since 0.1.0
    public static Builder builder() {
        return new Builder();
    }

    /// Creates a VM that runs scripts against this engine's configuration.
    ///
    /// @param printSink where the script function `print` writes
    /// @return a new, empty VM
    /// @throws NullPointerException if `printSink` is `null`
    /// @since 0.1.0
    public Vm newVm(PrintSink printSink) {
        requireNonNull(printSink, "printSink");
        return new Vm(this, printSink);
    }

    /// Compiles `source` as a module against `definitions`, without installing it. This method may be called on any
    /// thread, concurrently with other compilations and with the VMs of this engine.
    ///
    /// The module is named after the source ([Source#moduleName()]). The result can be installed with
    /// [Vm#install(CompiledModule)] into any VM of this engine.
    ///
    /// @param source the module's source
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled module, with its warnings
    /// @throws NullPointerException if `source` or `definitions` is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, or if the
    ///     source gives no module name ([Source#moduleName()])
    /// @throws CompilationException if the source has compile errors; it carries every diagnostic
    /// @since 0.1.0
    public CompiledModule compile(Source source, VmDefinitions definitions) {
        requireNonNull(source, "source");
        requireNonNull(definitions, "definitions");
        if (definitions.engine() != this) {
            throw new IllegalArgumentException("the definitions were taken from a VM of another engine");
        }
        return compileModule(source, source.moduleName(), definitions.scope());
    }

    /// Analyses `source` as a module against `definitions` for an editor: its tokens, its syntax tree, its
    /// diagnostics and the symbols of its names. This method may be called on any thread, concurrently with other
    /// compilations and with the VMs of this engine.
    ///
    /// The module is named after the source ([Source#moduleName()]) and checked as
    /// [#compile(Source, VmDefinitions)] checks it, but a source with errors throws no exception: its diagnostics
    /// are part of the analysis. Nothing is installed, and no class is defined or run. A host that compiles the
    /// source anyway takes its analysis from the compiled module, [CompiledModule#analysis()], or from the
    /// [CompilationException], rather than parsing it again here.
    ///
    /// @param source the module's source
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the analysis of the source
    /// @throws NullPointerException if `source` or `definitions` is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, or if the
    ///     source gives no module name ([Source#moduleName()])
    /// @since 0.1.0
    public SourceAnalysis analyze(Source source, VmDefinitions definitions) {
        requireNonNull(source, "source");
        requireNonNull(definitions, "definitions");
        if (definitions.engine() != this) {
            throw new IllegalArgumentException("the definitions were taken from a VM of another engine");
        }
        var analysis = Compiler.analyze(source, source.moduleName(), definitions.scope(), state.compilerSettings());
        return new SourceAnalysis(source, analysis);
    }

    /// Compiles several sources as modules against `definitions`, in an order where each comes after the
    /// sources it imports, without installing them. This method may be called on any thread, concurrently with
    /// other compilations and with the VMs of this engine.
    ///
    /// Each module is named after its source ([Source#moduleName()]). The sources are ordered by their imports
    /// first, then by their module names, whatever the order of `sources`: each comes after the sources of the
    /// batch it imports, and among those free to come next, the one whose module name sorts first. Module names
    /// sort segment by segment, each segment by the UTF-16 code units of its text, and a name before every longer
    /// name it is a prefix of: `a` before `a.b`, `a.b` before `a.c`, and `a.b` before `ab`, since the segment `a`
    /// sorts before `ab`. Each is compiled against `definitions` plus the interfaces of the sources compiled
    /// before it, so a source may import another of the batch as if it were installed. Modules that import each
    /// other form a cycle, which has no order: each import of it is an error (E0304), and nothing is compiled.
    ///
    /// The result lists the compiled modules in that order, which is the order to install them in with
    /// [Vm#install(CompiledModule)]; [Vm#loadAll(List)] does both. Since event handlers run in the order their
    /// modules were installed, the same sources give the same order of handlers, however the host listed them.
    ///
    /// @param sources the modules' sources, in any order
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled modules, with their warnings, in dependency order
    /// @throws NullPointerException if `sources`, one of its elements or `definitions` is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, a source gives
    ///     no module name ([Source#moduleName()]), two sources are of the same module, or a source's module is
    ///     installed in `definitions`
    /// @throws CompilationException if a source has compile errors, or sources import each other; it carries
    ///     the diagnostics of every source compiled, source after source in dependency order: a source that
    ///     imports a source with errors, directly or not, is not compiled, and every other is
    /// @since 0.1.0
    public List<CompiledModule> compileAll(List<Source> sources, VmDefinitions definitions) {
        var batch = batchOf(sources, definitions);
        var results = BatchCompiler.compileAll(batch, definitions.scope(), state.compilerSettings());
        return compiledModules(results, false);
    }

    /// Compiles several sources for a reload of a VM whose definitions are `definitions` (see
    /// [Vm#installReload(List, Migration)]), without installing them. This method may be called on any thread,
    /// concurrently with other compilations and with the VMs of this engine.
    ///
    /// A source whose module is installed in `definitions` is a **replacement** of it; any other is an
    /// **addition**. The sources are ordered and compiled as [#compileAll(List, VmDefinitions)] does, against
    /// `definitions` without the interfaces and global publications of the modules the batch replaces, plus the
    /// interfaces of the sources compiled before each, so that a replacement never compiles against the version it
    /// replaces. A replacement that imports, directly or not, an installed module outside the batch that imports
    /// it would form a cycle once installed (E0304), as sources that import each other do.
    ///
    /// The modules are marked as compiled for a reload: [Vm#installReload(List, Migration)] installs them, and
    /// [Vm#install(CompiledModule)] refuses them.
    ///
    /// @param sources the modules' sources
    /// @param definitions a snapshot of the definitions of the VM to reload, from [Vm#definitions()]
    /// @return the compiled modules, with their warnings, in dependency order
    /// @throws NullPointerException if `sources`, one of its elements or `definitions` is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, a source gives
    ///     no module name ([Source#moduleName()]), or two sources are of the same module
    /// @throws CompilationException if a source has compile errors, or sources import each other, directly or
    ///     through an installed module; it carries the diagnostics of every source compiled
    /// @since 0.1.0
    public List<CompiledModule> compileReload(List<Source> sources, VmDefinitions definitions) {
        var batch = batchOf(sources, definitions);
        var results = BatchCompiler.compileReload(batch, definitions.scope(), state.compilerSettings());
        return compiledModules(results, true);
    }

    private List<BatchCompiler.BatchSource> batchOf(List<Source> sources, VmDefinitions definitions) {
        requireNonNull(sources, "sources");
        requireNonNull(definitions, "definitions");
        var batch = new ArrayList<BatchCompiler.BatchSource>();
        for (var source : sources) {
            requireNonNull(source, "an element of sources");
            batch.add(new BatchCompiler.BatchSource(source, source.moduleName()));
        }
        if (definitions.engine() != this) {
            throw new IllegalArgumentException("the definitions were taken from a VM of another engine");
        }
        return batch;
    }

    private List<CompiledModule> compiledModules(List<ModuleCompilation> compilations, boolean forReload) {
        var diagnostics = new LinkedHashMap<String, List<Diagnostic>>();
        var analyses = new ArrayList<LazyAnalysis>();
        var failed = false;
        for (var compilation : compilations) {
            var result = compilation.result();
            diagnostics.put(result.sourceName(), result.diagnostics());
            failed |= result.hasErrors();
            if (compilation.parsed() != null) {
                analyses.add(new LazyAnalysis(compilation));
            }
        }
        if (failed) {
            throw CompilationException.ofBatch(diagnostics, analyses);
        }
        return compilations.stream()
                .map(compilation -> new CompiledModule(this, compilation, forReload))
                .toList();
    }

    /// Compiles the snippet `text`, which must produce a result of type `resultType`, against `definitions`,
    /// without installing it. This method may be called on any thread, concurrently with other compilations and
    /// with the VMs of this engine.
    ///
    /// A snippet is the contents of a block: statements, each ending with `;` (the last one too), then an optional
    /// trailing expression, which gives its result. For `resultType` [ScriptType#VOID], the snippet is a statement
    /// block and produces no value; for any other type, it must end with a trailing expression of that type, or one
    /// assignable to it, such as a `Hero` for `Hero?`. For the type of a record the engine declares or maps as a
    /// struct, it must end with a value of that struct, which the snippet returns as a new instance of that record
    /// (another record of the same struct is another result type). It sees the global definitions of
    /// `definitions` and the predeclared names, such as `print` and `math`.
    ///
    /// The compiled snippet is also kept in the engine's snippet cache, so that a VM of this engine evaluating the
    /// same text for the same type finds it there instead of compiling it again: a host that changed definitions
    /// can precompile the snippets its handles use, so that relinking them only installs. The result can be
    /// installed with [Vm#snippet(CompiledSnippet, Class)] into any VM of this engine.
    ///
    /// @param text the snippet's text, such as `roll("1d20") + character.current.MOD >= 12`
    /// @param resultType the type of the snippet's result, or [ScriptType#VOID] for a snippet without a value; the
    ///     type of a Java class, nullable or not, if the engine declares the class, the type of a record the engine
    ///     declares or maps as a struct, not nullable, or [ScriptType#STRING] nullable
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled snippet, with its warnings
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, `resultType` is
    ///     the type of a class the engine neither declares nor declares or maps as a struct, or the nullable
    ///     type of a record the engine declares or maps as a struct
    /// @throws CompilationException if the snippet has compile errors, among them a result that is not of type
    ///     `resultType`; it carries every diagnostic
    /// @since 0.1.0
    public CompiledSnippet compileSnippet(String text, ScriptType resultType, VmDefinitions definitions) {
        requireNonNull(text, "text");
        requireNonNull(resultType, "resultType");
        requireNonNull(definitions, "definitions");
        var expected = HostTypes.expectedResultOf(resultType, state.javaClasses());
        return compileSnippet(new SnippetKey(text, expected), definitions);
    }

    /// Compiles the snippet `text`, with no stated result type, against `definitions`, to fill the engine's snippet
    /// cache: its trailing expression, if it has a value, gives its result, whatever its type. Such a snippet is
    /// what [Vm#evaluate(String)] runs.
    ///
    /// No method installs or runs the result: [Vm#snippet(CompiledSnippet, Class)] rejects it, since it has no
    /// stated type. Its only effect is the cache entry, so that a VM of this engine evaluating the same text with
    /// [Vm#evaluate(String)] finds it there instead of compiling it again. Otherwise the same as
    /// [#compileSnippet(String, ScriptType, VmDefinitions)].
    ///
    /// @param text the snippet's text, such as `gold += 100; gold`
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled snippet, with its warnings: only for inspection, since it cannot be installed
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine
    /// @throws CompilationException if the snippet has compile errors; it carries every diagnostic
    /// @since 0.1.0
    public CompiledSnippet compileSnippet(String text, VmDefinitions definitions) {
        requireNonNull(text, "text");
        requireNonNull(definitions, "definitions");
        return compileSnippet(new SnippetKey(text, ExpectedResult.ANY), definitions);
    }

    private CompiledSnippet compileSnippet(SnippetKey key, VmDefinitions definitions) {
        if (definitions.engine() != this) {
            throw new IllegalArgumentException("the definitions were taken from a VM of another engine");
        }
        return new CompiledSnippet(this, key, SnippetCompiler.compile(state, key, definitions.scope()));
    }

    /// Compiles `source` as the module `moduleName`, already validated, against the global definitions `globals`, a
    /// snapshot, which the module's analysis is checked against when asked for.
    ///
    /// @throws CompilationException if the source has compile errors
    CompiledModule compileModule(Source source, String moduleName, GlobalScope globals) {
        var compilation =
                Compiler.compile(source, ParsedModule.parse(source), moduleName, globals, state.compilerSettings());
        var result = compilation.result();
        if (result.hasErrors()) {
            throw CompilationException.of(source.name(), result.diagnostics(), List.of(new LazyAnalysis(compilation)));
        }
        return new CompiledModule(this, compilation, false);
    }

    EngineState state() {
        return state;
    }

    EngineDescriptions descriptions() {
        return descriptions;
    }

    /// Returns what every new VM of this engine starts with: the engine's own definitions, as [VmDefinitions]
    /// lists them, without the definitions any VM adds. A host generates the reference of what its scripts can use
    /// from it, or compiles against it as against [Vm#definitions()] of a new VM.
    ///
    /// @return the definitions of a new VM of this engine
    /// @since 0.1.0
    public VmDefinitions definitions() {
        return new VmDefinitions(this, state.definitions().scope());
    }

    /// Returns whether scripts see only the members of declared classes that their declarations expose
    /// ([Builder#exposedMembersOnly(boolean)]).
    ///
    /// @return `true` if the engine shows scripts only exposed members
    /// @since 0.1.0
    public boolean exposedMembersOnly() {
        return exposedMembersOnly;
    }

    /// Returns the exception types whose traps read their message alone ([Builder#plainTrapMessages(Class...)]),
    /// in the order they were first given.
    ///
    /// @return the exception types; unmodifiable
    /// @since 0.1.0
    public Set<Class<? extends RuntimeException>> plainTrapMessages() {
        return trapSettings.plainMessages();
    }

    /// Returns whether this engine's traps are light ([Builder#lightTraps(boolean)]): whether a trap of script code
    /// has no Java stack trace.
    ///
    /// @return `true` if the engine's traps are light
    /// @since 0.1.0
    public boolean lightTraps() {
        return trapSettings.light();
    }

    TrapSettings trapSettings() {
        return trapSettings;
    }

    /// Returns whether this engine was built with metering ([Builder#metering(boolean)]): whether its scripts are
    /// compiled with the checks that resource limits need.
    ///
    /// @return `true` if the engine is metered
    /// @since 0.1.0
    public boolean metering() {
        return state.compilerSettings().metered();
    }

    /// Returns whether this engine has the built-in random generator ([Builder#builtInRandom(boolean)]): whether its
    /// scripts can use `random`, and each of its VMs has a generator, [Vm#random()], whose state its saves hold.
    ///
    /// @return `true` if the engine has the built-in generator
    /// @since 0.1.0
    public boolean builtInRandom() {
        return state.definitions().builtInRandom();
    }

    /// Returns the number of ticks per second of this engine's clock ([Builder#ticksPerSecond(int)]), or nothing if
    /// its clock counts seconds, the default.
    ///
    /// @return the ticks per second, if the engine's clock counts whole ticks
    /// @since 0.1.0
    public OptionalInt ticksPerSecond() {
        var ticksPerSecond = state.definitions().ticksPerSecond();
        return ticksPerSecond == 0 ? OptionalInt.empty() : OptionalInt.of(ticksPerSecond);
    }

    /// Returns whether this engine lets modules hold state of their own ([Builder#moduleState(boolean)]): declare
    /// top-level variables and coroutine functions.
    ///
    /// @return `true` if modules may declare top-level variables and coroutine functions
    /// @since 0.1.0
    public boolean moduleState() {
        return state.compilerSettings().moduleRules().moduleState();
    }

    /// Returns whether this engine lets modules publish declarations into the global scope with `export global`
    /// ([Builder#globalDeclarations(boolean)]).
    ///
    /// @return `true` if modules may declare with `export global`
    /// @since 0.1.0
    public boolean globalDeclarations() {
        return state.compilerSettings().moduleRules().globalDeclarations();
    }

    /// Returns the import rules of this engine ([Builder#restrictImports(String, String...)]): for each module
    /// prefix, the prefixes of the modules that the modules it covers may import, in the order they were first
    /// given, every prefix without a final `.`. Empty if modules import freely.
    ///
    /// @return the import rules, by module prefix; unmodifiable
    /// @since 0.1.0
    public Map<String, List<String>> importRules() {
        return rulesOf(state.compilerSettings().moduleRules().importRules());
    }

    /// Returns the declaration rules of this engine ([Builder#restrictDeclaration(String, String...)]): for each
    /// path, the prefixes of the modules that see the definition at that path and those under it, in the order
    /// they were first given, every prefix without a final `.`. Empty if every module sees every definition.
    ///
    /// @return the declaration rules, by path; unmodifiable
    /// @since 0.1.0
    public Map<String, List<String>> declarationRules() {
        return rulesOf(state.compilerSettings().moduleRules().declarationRules());
    }

    private static Map<String, List<String>> rulesOf(Map<String, SequencedSet<String>> rules) {
        var copy = new LinkedHashMap<String, List<String>>();
        rules.forEach((key, prefixes) -> copy.put(key, List.copyOf(prefixes)));
        return Collections.unmodifiableMap(copy);
    }

    /// Returns whether every VM of this engine times its modules and entry points ([Builder#timing(boolean)]).
    boolean timing() {
        return timing;
    }

    /// Returns the limits every new VM of this engine starts with.
    ResourceLimits limits() {
        return limits;
    }

    /// Checks that a VM of an engine, metered if `metered`, may run under `requested`: an engine without metering
    /// accepts only [ResourceLimits#NONE] (milestone 8 design MS2).
    ///
    /// @throws IllegalStateException if it may not
    static void checkLimits(boolean metered, ResourceLimits requested) {
        if (!metered && !requested.equals(ResourceLimits.NONE)) {
            throw new IllegalStateException("resource limits need an engine built with metering(true)");
        }
    }

    /// Builds an [Engine]. A builder is not thread-safe; it can build several engines, each with the configuration
    /// the builder has when [#build()] is called.
    ///
    /// @since 0.1.0
    public static final class Builder {

        private static final int DEFAULT_SNIPPET_CACHE_CAPACITY = 1024;

        private final EngineDefinitions.Builder definitions = new EngineDefinitions.Builder();
        private final ClassDeclarations classes = new ClassDeclarations();
        private final List<StructDeclaration> structs = new ArrayList<>();
        private final List<CodecTable.Codec> codecs = new ArrayList<>();
        private final List<String> savedHostArrays = new ArrayList<>();
        private final Map<String, Class<?>> enumMappings = new LinkedHashMap<>();
        private final List<MethodHandles.Lookup> lookups = new ArrayList<>();
        private int snippetCacheCapacity = DEFAULT_SNIPPET_CACHE_CAPACITY;
        private CompilerSettings compilerSettings = CompilerSettings.PRODUCTION;

        /// Whether the VMs of the engines this builder builds time their modules and entry points.
        private boolean timing;

        /// Whether the engines this builder builds have the built-in random generator.
        private boolean builtInRandom = true;

        /// The ticks per second of the clock of the engines this builder builds, 0 for a clock in seconds.
        private int ticksPerSecond;

        /// Whether the engines this builder builds show scripts only the members their declarations expose.
        private boolean exposedMembersOnly;
        private final Set<Class<? extends RuntimeException>> plainTrapMessages = new LinkedHashSet<>();

        /// Whether the traps of the engines this builder builds have no Java stack trace.
        private boolean lightTraps;

        private final EngineDescriptions.Builder descriptions = new EngineDescriptions.Builder();

        /// Where the engines this builder builds pass the bytes of each unit of their own, the event bridge and the
        /// adapters, by unit name: for the digest of the test suite's classes; `null` for none.
        private @Nullable BiConsumer<String, byte[]> unitSink;

        /// The limits of the VMs of the engines this builder builds, or `null` for the default of their mode.
        private @Nullable ResourceLimits limits;

        private Builder() {}

        /// Defines a global constant that every VM of the engine starts with (see
        /// [Vm#defineConstant(String, ScriptType, Object)] for how scripts use constants). A VM cannot
        /// redefine it.
        ///
        /// @param name the constant's path, such as `maxLevel` or `rules.maxLevel`
        /// @param type the constant's type: [ScriptType#I32], [ScriptType#I64], [ScriptType#F32],
        ///     [ScriptType#BOOL] or [ScriptType#STRING]
        /// @param value the constant's value, boxed: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for
        ///     `f32`, a `Boolean` for `bool`, a `String` for `string`
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, `type` is not one of those five,
        ///     `value` is not of the exact class of `type`, or a string longer than
        ///     65535 bytes in the class file's modified UTF-8
        /// @throws IllegalStateException if this builder defines the path already, or the path is a
        ///     namespace or extends a definition of this builder
        /// @since 0.1.0
        public Builder defineConstant(String name, ScriptType type, Object value) {
            DefinitionChecks.checkConstant(name, type, value);
            definitions.defineConstant(name, HostTypes.toType(type), value);
            return this;
        }

        /// Defines a global constant that every VM of the engine starts with, as
        /// [#defineConstant(String, ScriptType, Object)] does, with a description that
        /// [VmDefinitions#constants()] lists with it, for the host's reference documentation or tooling. A
        /// description never changes how scripts compile.
        ///
        /// @param name the constant's path, such as `maxLevel` or `rules.maxLevel`
        /// @param type the constant's type, as for [#defineConstant(String, ScriptType, Object)]
        /// @param value the constant's value, as for [#defineConstant(String, ScriptType, Object)]
        /// @param description the constant's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#defineConstant(String, ScriptType, Object)] does
        /// @throws IllegalStateException as [#defineConstant(String, ScriptType, Object)] does
        /// @since 0.1.0
        public Builder defineConstant(String name, ScriptType type, Object value, String description) {
            requireNonNull(description, "description");
            defineConstant(name, type, value);
            definitions.describe(name, new HostDescription(description, null));
            return this;
        }

        /// Defines a host function that every VM of the engine starts with (see
        /// [Vm#defineFunction(String, MethodHandle)] for the signature and the traps). A VM cannot
        /// redefine it.
        ///
        /// The implementation is shared by every VM of the engine, and may be called by several of them
        /// at once when they run on different threads; a function that needs one VM's state is defined
        /// on that VM instead.
        ///
        /// A parameter or the return type may be a class this builder declares already, or a record it
        /// declares or maps as a struct already: one it declares or maps later has no script type yet.
        /// The function then takes or returns that struct, once [#build()] has checked the record.
        ///
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param implementation the function's implementation
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, or a parameter or the return
        ///     type of `implementation` has no script type, such as a class this builder does not declare yet
        ///     or a record it does not declare or map yet
        /// @throws IllegalStateException if this builder defines the path already, or the path is a
        ///     namespace or extends a definition of this builder
        /// @since 0.1.0
        public Builder defineFunction(String name, MethodHandle implementation) {
            requireNonNull(implementation, "implementation");
            return defineFunction(name, implementation, HostParameters.of(implementation), null);
        }

        /// Defines a host function implemented by an instance of a host functional interface that every
        /// VM of the engine starts with (see [Vm#defineFunction(String, Class, Object)] for the rules of
        /// host interfaces). A VM cannot redefine it.
        ///
        /// @param <F> the interface's type
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param functionalInterface the host interface
        /// @param implementation the function's implementation, shared by every VM of the engine
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, `functionalInterface` is not a
        ///     host interface, `implementation` does not implement it, or a parameter or the return type
        ///     of its method has no script type
        /// @throws IllegalStateException if this builder defines the path already, or the path is a
        ///     namespace or extends a definition of this builder
        /// @since 0.1.0
        public <F> Builder defineFunction(String name, Class<F> functionalInterface, F implementation) {
            var boundImplementation =
                    DefinitionChecks.boundImplementation(name, functionalInterface, implementation, lookups);
            return defineFunction(name, boundImplementation, HostParameters.of(functionalInterface, lookups), null);
        }

        /// Defines a host function that every VM of the engine starts with, as
        /// [#defineFunction(String, MethodHandle)] does, with a description that [VmDefinitions#functions()]
        /// lists with it. A description never changes how scripts compile.
        ///
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param implementation the function's implementation
        /// @param description the function's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#defineFunction(String, MethodHandle)] does
        /// @throws IllegalStateException as [#defineFunction(String, MethodHandle)] does
        /// @since 0.1.0
        public Builder defineFunction(String name, MethodHandle implementation, String description) {
            requireNonNull(implementation, "implementation");
            requireNonNull(description, "description");
            return defineFunction(name, implementation, HostParameters.of(implementation), description);
        }

        /// Defines a host function that every VM of the engine starts with, as
        /// [#defineFunction(String, MethodHandle, String)] does, with the names of its parameters, which
        /// [VmDefinitions#functions()] lists with it ([VmDefinitions.FunctionDefinition#parameterNames()]): a
        /// handle's parameters have no names otherwise. Names never change how scripts compile.
        ///
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param implementation the function's implementation
        /// @param description the function's description
        /// @param parameterNames the names of its parameters, in order
        /// @return this builder
        /// @throws NullPointerException if an argument or one of `parameterNames` is `null`
        /// @throws IllegalArgumentException as [#defineFunction(String, MethodHandle)] does, or if
        ///     `parameterNames` does not have one name per parameter of `implementation`, has a name twice,
        ///     or has one that is not an identifier or is a keyword
        /// @throws IllegalStateException as [#defineFunction(String, MethodHandle)] does
        /// @since 0.1.0
        public Builder defineFunction(
                String name, MethodHandle implementation, String description, List<String> parameterNames) {
            requireNonNull(name, "name");
            requireNonNull(implementation, "implementation");
            requireNonNull(description, "description");
            requireNonNull(parameterNames, "parameterNames");
            return defineFunction(
                    name, implementation, HostParameters.of(name, implementation, parameterNames), description);
        }

        /// Defines a host function implemented by an instance of a host functional interface that every VM of the
        /// engine starts with, as [#defineFunction(String, Class, Object)] does, with a description that
        /// [VmDefinitions#functions()] lists with it. A description never changes how scripts compile.
        ///
        /// @param <F> the interface's type
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param functionalInterface the host interface
        /// @param implementation the function's implementation, shared by every VM of the engine
        /// @param description the function's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#defineFunction(String, Class, Object)] does
        /// @throws IllegalStateException as [#defineFunction(String, Class, Object)] does
        /// @since 0.1.0
        public <F> Builder defineFunction(
                String name, Class<F> functionalInterface, F implementation, String description) {
            requireNonNull(description, "description");
            var boundImplementation =
                    DefinitionChecks.boundImplementation(name, functionalInterface, implementation, lookups);
            return defineFunction(
                    name, boundImplementation, HostParameters.of(functionalInterface, lookups), description);
        }

        private Builder defineFunction(
                String name, MethodHandle implementation, HostParameters hostParameters, @Nullable String description) {
            var parameters = hostParameters.types();
            DefinitionChecks.checkFunction(name, implementation, parameters, classes, this::declaresStructRecord);
            var type = implementation.type();
            definitions.defineFunction(
                    name,
                    javaClasses -> HostFunctions.signatureOf(name, type, parameters, javaClasses),
                    (javaClasses, signature) -> HostFunctions.prepare(HostFunctions.withCollectionParameters(
                            implementation, signature, parameters, javaClasses)));
            definitions.describe(name, new HostDescription(description, hostParameters.names()));
            return this;
        }

        /// Declares a host array that every VM of the engine has (see [HostArray]): an `Array<T>` global
        /// named `name`, of the elements `elementType` gives, whose elements live in primitive arrays that the
        /// host binds in each VM ([Vm#hostArray(String)]). Every module and snippet of the engine's VMs reads
        /// and writes its elements in place (`particles[i].hp -= 1`, `for var p in particles { ... }`); none
        /// can assign the host array itself, and no VM can define the path again.
        ///
        /// The element type is [ScriptType#I32], [ScriptType#I64], [ScriptType#F32], [ScriptType#BOOL], or the
        /// type of a record this builder declares or maps as a struct already, whose components are, at any
        /// depth, `int`, `long`, `float`, `boolean` or records of the same kind, none nullable: each scalar of
        /// the element is one column, an `int[]`, a `long[]`, a `float[]` or a `boolean[]`
        /// ([HostArray#columns()]). [#build()] checks the record's components, and fails with an
        /// [IllegalArgumentException] that names the host array and the component, unless each is of one of
        /// those types: a [String] or class component, a nullable record component (an `Option`, whose tag no
        /// host array could validate) and a record without components are refused.
        ///
        /// @param name the host array's path, such as `particles` or `world.particles`
        /// @param elementType the type of its elements
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, or `elementType` is not one of those
        ///     types, such as [ScriptType#STRING], a nullable type, or the type of a class or of a record this
        ///     builder does not declare or map as a struct yet
        /// @throws IllegalStateException if this builder defines the path already, or the path is a namespace
        ///     or extends a definition of this builder
        /// @since 0.1.0
        public Builder declareHostArray(String name, ScriptType elementType) {
            requireNonNull(name, "name");
            requireNonNull(elementType, "elementType");
            GlobalPaths.validate(name);
            HostArrays.checkDeclaredType(name, elementType, this::declaresStructRecord);
            definitions.declareHostArray(name, javaClasses -> HostArrays.signatureOf(name, elementType, javaClasses));
            return this;
        }

        /// Declares a host array that every VM of the engine has, as [#declareHostArray(String, ScriptType)] does,
        /// with a description that [VmDefinitions#hostArrays()] lists with it. A description never changes how
        /// scripts compile or what a save holds.
        ///
        /// @param name the host array's path, such as `particles` or `world.particles`
        /// @param elementType the type of its elements
        /// @param description the host array's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#declareHostArray(String, ScriptType)] does
        /// @throws IllegalStateException as [#declareHostArray(String, ScriptType)] does
        /// @since 0.1.0
        public Builder declareHostArray(String name, ScriptType elementType, String description) {
            requireNonNull(description, "description");
            declareHostArray(name, elementType);
            definitions.describe(name, new HostDescription(description, null));
            return this;
        }

        /// Declares an event that every VM of the engine has: modules handle it with
        /// `on path(...) { ... }`, scripts raise it with `events.path.raise(...)`, and the host with
        /// [Vm#event(String, Class)] and [Vm#raise(String, Object...)]. Events have a namespace of their
        /// own, which scripts reach through `events`: the path `player.enteredArea` is
        /// `events.player.enteredArea`, and does not conflict with a global definition of the same path. A
        /// path is an event or a namespace of events, never both.
        ///
        /// Each parameter type is [ScriptType#I32], [ScriptType#I64], [ScriptType#F32], [ScriptType#BOOL],
        /// [ScriptType#STRING], the type of a class this builder declares already, or of a record it declares
        /// or maps as a struct already; none is nullable. An event has no result. Its handlers receive its
        /// arguments in order.
        ///
        /// @param path the event's path, such as `entityHit` or `player.enteredArea`
        /// @param parameterTypes the types of its parameters, in order
        /// @return this builder
        /// @throws NullPointerException if an argument or a parameter type is `null`
        /// @throws IllegalArgumentException if `path` is not a valid path, or a parameter type is not one of
        ///     those types, such as [ScriptType#VOID], a nullable type, or the type of a class this builder
        ///     does not declare yet; [#build()] throws it too if the parameters need more than 252 slots, one
        ///     per value and two per `i64`: a struct takes one per field at any depth, two for an `i64`
        /// @throws IllegalStateException if this builder declares the event already, or its path is a
        ///     namespace of other events or extends the path of an event of this builder
        /// @since 0.1.0
        public Builder declareEvent(String path, ScriptType... parameterTypes) {
            requireNonNull(path, "path");
            requireNonNull(parameterTypes, "parameterTypes");
            var types = List.of(parameterTypes);
            GlobalPaths.validate(path);
            HostEvents.checkDeclaredTypes(path, types, classes, this::declaresStructRecord);
            definitions.declareEvent(path, javaClasses -> HostEvents.signatureOf(path, types, javaClasses));
            return this;
        }

        /// Declares an event that every VM of the engine has, as [#declareEvent(String, ScriptType...)] does, with
        /// a description that [VmDefinitions#events()] lists with it. A description never changes how scripts
        /// compile.
        ///
        /// @param path the event's path, such as `entityHit` or `player.enteredArea`
        /// @param parameterTypes the types of its parameters, in order
        /// @param description the event's description
        /// @return this builder
        /// @throws NullPointerException if an argument or a parameter type is `null`
        /// @throws IllegalArgumentException as [#declareEvent(String, ScriptType...)] does
        /// @throws IllegalStateException as [#declareEvent(String, ScriptType...)] does
        /// @since 0.1.0
        public Builder declareEvent(String path, List<ScriptType> parameterTypes, String description) {
            requireNonNull(parameterTypes, "parameterTypes");
            requireNonNull(description, "description");
            declareEvent(path, parameterTypes.toArray(ScriptType[]::new));
            descriptions.event(path, description);
            return this;
        }

        /// Opens to scripts the types `lookup` can access: a record, enum, class or interface that is not
        /// public, or is nested in a class that is not, or whose package is not exported to the unnamed modules
        /// of script class loaders, which this builder would otherwise refuse. Such a type can then be declared
        /// ([#declareClass(Class, Consumer)], [#declareEnum(Class, Consumer)]), declared or mapped as a struct
        /// ([#declareStruct(Class, String)], [#mapRecord(Class, String)]), and be a host interface
        /// ([#defineFunction(String, Class, Object)], [Vm#function(String, String, Class)],
        /// [Vm#event(String, Class)]), as long as one of the builder's lookups can access it, and for a record
        /// its canonical constructor: test fixtures can stay private or package-private.
        ///
        /// ```java
        /// // In the test class: private record Hit(int damage) {}
        /// var engine = Engine.builder()
        ///         .lookup(MethodHandles.lookup())
        ///         .declareStruct(Hit.class)
        ///         .build();
        /// ```
        ///
        /// Pass the lookup of a class that can access the types, such as `MethodHandles.lookup()` in a class of
        /// their package, or in the class that nests private types; call this method once per package or nest
        /// opened this way. A class, enum or host interface is checked against the lookups given before its
        /// declaration or definition, a record when [#build()] checks the structs, so give the lookup first.
        ///
        /// Scripts reach such a type through method handles found with the lookup, which the JIT compiles as it
        /// would direct calls, while public types keep the direct instructions of generated code. They see the
        /// same members as on a public type, its public members and a record's components: the lookup gives
        /// them nothing else. A class opened this way cannot extend a declared class that scripts reach
        /// directly ([#build()] refuses it).
        ///
        /// @param lookup a lookup with full privilege access ([MethodHandles.Lookup#hasFullPrivilegeAccess()])
        /// @return this builder
        /// @throws NullPointerException if `lookup` is `null`
        /// @throws IllegalArgumentException if `lookup` does not have full privilege access, which a host
        ///     interface opened through it needs, since the engine defines its proxies with the lookup
        /// @since 0.1.0
        public Builder lookup(MethodHandles.Lookup lookup) {
            requireNonNull(lookup, "lookup");
            if (!lookup.hasFullPrivilegeAccess()) {
                throw new IllegalArgumentException(
                        "the lookup of " + lookup.lookupClass().getName()
                                + " does not have full privilege access: pass MethodHandles.lookup() of a class that"
                                + " can access the types it opens");
            }
            lookups.add(lookup);
            return this;
        }

        /// Declares the Java class `type` with its default configuration: scripts name it by its simple
        /// name and see every public member it declares or inherits from a declared class. The same as
        /// `declareClass(type, declaration -> {})`; see [#declareClass(Class, Consumer)].
        ///
        /// @param type the class to declare
        /// @return this builder
        /// @throws NullPointerException if `type` is `null`
        /// @throws IllegalArgumentException if `type` cannot be declared, or is declared already, or its
        ///     simple name is not a valid script name or is the script name of another declared class (see
        ///     [#declareClass(Class, Consumer)])
        /// @throws IllegalStateException if this builder defines a constant or function at the path of the
        ///     class's script name, or one under it
        /// @since 0.1.0
        public Builder declareClass(Class<?> type) {
            requireNonNull(type, "type");
            return declare(type, _ -> {}, ExportCheck.EVERY_CLASS);
        }

        /// Declares the Java class `type`, configured by `configuration`, which receives the class's
        /// [ClassDeclaration] and may use it only during the call. Scripts can then use the class under its
        /// script name: as a type, to construct instances, and to reach its members, as the declaration
        /// allows. The script name is a definition of the engine at a one-segment path, so it conflicts
        /// with the builder's constants and functions at that path or under it.
        ///
        /// The class must be a public class, interface, enum or record, top level or nested in public
        /// classes, and its package must be exported to the unnamed modules of script class loaders:
        /// unconditionally, or to all unnamed modules (`--add-exports` or `--add-opens` with
        /// `ALL-UNNAMED`), as every package of the class path is; or else one of the lookups given before to
        /// [#lookup(MethodHandles.Lookup)] must be able to access it. It cannot be a primitive type, an array,
        /// [String] (the script type `string`), a boxed primitive class, [Object] (whose members would be
        /// members of every declared class), nor a class that leads to reflection, class loading or method
        /// handles: [Class], [ClassLoader] and its subclasses, [Module], [ModuleLayer], [Package],
        /// [StackWalker], the types nested in these, and the types of `java.lang.reflect`,
        /// `java.lang.invoke`, `java.lang.constant` and `java.lang.runtime`. Nor can it be a class
        /// of this library itself: of the package `be.imgn.script`, or of `be.imgn.script.internal` and its
        /// subpackages.
        ///
        /// **Initialisation.** [#build()] initialises every declared class, so its static initialiser runs
        /// then, on the thread that builds the engine, and never later from script code. A script could
        /// otherwise make the first use of a class near the end of the stack, where a [StackOverflowError] in
        /// the static initialiser would leave the class unusable for the rest of the process.
        ///
        /// **Functional interfaces.** A public interface of a package its module exports to every module, or an
        /// interface one of the builder's lookups opens ([#lookup(MethodHandles.Lookup)]), with
        /// a single abstract method whose parameter and result types each map to a script type (`int`, `long`,
        /// `float`, `boolean`, `String`, a declared class, a record declared or mapped as a struct, and `void`
        /// for no result), is a host functional interface: scripts pass functions where it is expected, which
        /// Java receives as objects implementing it. Each call of such an object enters the VM whose script
        /// passed it, as a call of an entry point of [Vm#function(String, String, Class)] does: on the thread
        /// that VM is confined to only, never concurrently with another call into it (see [Vm]).
        ///
        /// @param type the class to declare
        /// @param configuration configures the declaration
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `type` cannot be declared, saying why, or is declared
        ///     already; if an option of the declaration is invalid (see [ClassDeclaration]); or if the
        ///     script name is not an identifier, is a keyword or a predeclared name, or is the script name
        ///     of another declared class
        /// @throws IllegalStateException if this builder defines a constant or function at the path of the
        ///     class's script name, or one under it
        /// @since 0.1.0
        public Builder declareClass(Class<?> type, Consumer<ClassDeclaration> configuration) {
            requireNonNull(type, "type");
            requireNonNull(configuration, "configuration");
            return declare(type, configuration, ExportCheck.EVERY_CLASS);
        }

        /// Declares the Java enum `type` with each of its constants exposed: the same as
        /// `declareEnum(type, declaration -> {})`; see [#declareEnum(Class, Consumer)].
        ///
        /// @param type the enum to declare
        /// @return this builder
        /// @throws NullPointerException if `type` is `null`
        /// @throws IllegalArgumentException if `type` is not an enum, cannot be declared, or is declared
        ///     already, or its simple name is not a valid script name or is the script name of another declared
        ///     class (see [#declareClass(Class, Consumer)])
        /// @throws IllegalStateException if this builder defines a constant or function at the path of the
        ///     enum's script name, or one under it
        /// @since 0.1.0
        public Builder declareEnum(Class<?> type) {
            return declareEnum(type, _ -> {});
        }

        /// Declares the Java enum `type` as [#declareClass(Class, Consumer)] does, with each of its constants
        /// exposed ([ClassDeclaration#expose(String...)]) before `configuration` runs: scripts see the
        /// constants (`Element.FIRE`), and the other members `configuration` exposes. The declaration is
        /// narrowed to them on every engine: on one that shows only exposed members
        /// ([#exposedMembersOnly(boolean)]), this is how an enum that a struct's record or a member uses
        /// becomes usable without naming each constant; on any other, it shows the same, rather than every
        /// public member as [#declareClass(Class)] does. `configuration` may still hide a constant, since
        /// hiding wins.
        ///
        /// ```java
        /// var engine = Engine.builder()
        ///         .exposedMembersOnly(true)
        ///         .declareEnum(Element.class)
        ///         .declareStruct(MonsterDef.class) // record MonsterDef(String name, Element weakness)
        ///         .build();
        /// ```
        ///
        /// `type` is any class, so that a host declares the enums it finds by reflection, such as the type of a
        /// record component, without a cast; one that is no enum is refused. An enum without a constant is
        /// declared too, with no constant to expose.
        ///
        /// @param type the enum to declare
        /// @param configuration configures the declaration further
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `type` is not an enum, cannot be declared, saying why, or is
        ///     declared already; if an option of the declaration is invalid (see [ClassDeclaration]); or if the
        ///     script name is not an identifier, is a keyword or a predeclared name, or is the script name of
        ///     another declared class
        /// @throws IllegalStateException if this builder defines a constant or function at the path of the
        ///     enum's script name, or one under it
        /// @since 0.1.0
        public Builder declareEnum(Class<?> type, Consumer<ClassDeclaration> configuration) {
            requireNonNull(type, "type");
            requireNonNull(configuration, "configuration");
            if (!type.isEnum()) {
                throw new IllegalArgumentException("cannot declare " + type.getName() + " as an enum: it is not one");
            }
            var constants = Arrays.stream(type.getDeclaredFields())
                    .filter(Field::isEnumConstant)
                    .map(Field::getName)
                    .toArray(String[]::new);
            return declare(
                    type,
                    declaration -> {
                        if (constants.length > 0) {
                            declaration.expose(constants);
                        }
                        configuration.accept(declaration);
                    },
                    ExportCheck.EVERY_CLASS);
        }

        /// Declares `type`, configured by `configuration`, as [#declareClass(Class, Consumer)] does, except that a
        /// class of the runtime library's package, which is not exported, is accepted: for the engine of the
        /// runtime warm-up (milestone 3 design 10).
        Builder declareRuntimeSupportClass(Class<?> type, Consumer<ClassDeclaration> configuration) {
            return declare(type, configuration, ExportCheck.EXCEPT_RUNTIME_SUPPORT);
        }

        /// Checks the class and its configuration, then defines the class's script name and records the
        /// declaration; nothing changes if a check fails.
        private Builder declare(Class<?> type, Consumer<ClassDeclaration> configuration, ExportCheck exportCheck) {
            DeclarableClasses.requireDeclarable(type, exportCheck, lookups);
            classes.requireNotDeclared(type);
            var options = ClassDeclaration.configure(type, configuration);
            classes.requireScriptNameAvailable(options.declaredClass());
            requireNoStructNamed(options.declaredClass().scriptName(), type);
            definitions.declareClass(options.declaredClass());
            classes.add(options);
            descriptions.javaClass(
                    type, options.description(), options.memberDescriptions(), options.exactDescriptions());
            return this;
        }

        /// Declares the Java record `record` as a struct type of the engine, named by its simple name; the same
        /// as `declareStruct(record, record.getSimpleName())`. See [#declareStruct(Class, String)].
        ///
        /// @param record the record to declare
        /// @return this builder
        /// @throws NullPointerException if `record` is `null`
        /// @throws IllegalArgumentException if the record's simple name is not a valid script name, or is the
        ///     script name of a declared class or of another struct
        /// @throws IllegalStateException if this builder defines a constant or function at the path of the
        ///     simple name, or one under it
        /// @since 0.1.0
        public Builder declareStruct(Class<? extends Record> record) {
            requireNonNull(record, "record");
            return declareStruct(record, record.getSimpleName());
        }

        /// Declares the Java record `record` as a struct type of the engine named `scriptName`: every module
        /// and snippet of the engine's VMs can use the struct, whose fields are the record's components, in
        /// order, and which no VM can redefine. The record is the struct's **primary record**: the record class
        /// through which the host exchanges the struct's values with scripts (see [#mapRecord(Class, String)]).
        /// A type that a module declares under the same name hides it in that module.
        ///
        /// Scripts construct and read the struct as any struct (`Stats { hp: 10, mana: 5 }`); the record itself
        /// is no class to them: they cannot name it, construct it with `new`, call its methods nor test for it
        /// in a pattern.
        ///
        /// [#build()] checks the record, and fails with an [IllegalArgumentException] that names the record and
        /// the reason, unless the record passes the checks of [#declareClass(Class, Consumer)] on the class
        /// itself (with each lookup of [#lookup(MethodHandles.Lookup)], whenever it was given; a record opened
        /// through one needs its canonical constructor accessible too), is a record class without type
        /// parameters, is declared once on the builder (as a class, as a struct or by
        /// [#mapRecord(Class, String)]), names each component as a script can name a field (an identifier
        /// of ASCII letters, digits and `_` that is not a keyword: no `$`), and has components of these
        /// types only: `int` (`i32`), `long` (`i64`), `float` (`f32`), `boolean` (`bool`), [String]
        /// (`string`, or `string?` when nullable), a declared class or enum (`T`, or `T?` when nullable), or
        /// a record declared or mapped as a struct (`S`, or `Option<S>` when nullable). A component is
        /// nullable as the result of a declared class's method is: by a JSpecify annotation on its type, else
        /// by the null-marked scope of its record. The struct must not contain itself, and must have at most
        /// 127 values and nest types at most 32 levels deep, as a script's struct.
        ///
        /// @param record the record to declare
        /// @param scriptName the struct's name in scripts
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `scriptName` is not an identifier, is a keyword or a predeclared
        ///     name, or is the script name of a declared class or of another struct
        /// @throws IllegalStateException if this builder defines a constant or function at the path of
        ///     `scriptName`, or one under it
        /// @since 0.1.0
        public Builder declareStruct(Class<? extends Record> record, String scriptName) {
            requireNonNull(record, "record");
            requireNonNull(scriptName, "scriptName");
            return defineStruct(record, scriptName, ExportCheck.EVERY_CLASS);
        }

        /// Declares the Java record `record` as a struct type of the engine named `scriptName`, as
        /// [#declareStruct(Class, String)] does, with a description that [VmDefinitions#structs()] lists with
        /// it. A description never changes how scripts compile.
        ///
        /// @param record the record to declare
        /// @param scriptName the struct's name in scripts
        /// @param description the struct's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#declareStruct(Class, String)] does
        /// @throws IllegalStateException as [#declareStruct(Class, String)] does
        /// @since 0.1.0
        public Builder declareStruct(Class<? extends Record> record, String scriptName, String description) {
            requireNonNull(description, "description");
            declareStruct(record, scriptName);
            descriptions.declaredStruct(scriptName, description);
            return this;
        }

        /// Declares `record` as a struct under its simple name, as [#declareStruct(Class)] does, except that a record
        /// of the runtime library's package, which is not exported, is accepted: for the engine of the runtime
        /// warm-up (milestone 4 design 10.4).
        Builder declareRuntimeSupportStruct(Class<? extends Record> record) {
            return defineStruct(record, record.getSimpleName(), ExportCheck.EXCEPT_RUNTIME_SUPPORT);
        }

        /// Makes every compilation of the engines this builder builds call the test-only borrow checker (milestone 5
        /// plan refinement 6): for the tests' engines.
        void enableBorrowChecks() {
            compilerSettings = compilerSettings.withBorrowChecks();
        }

        /// Makes the compilations of the engines this builder builds accept what E0289 rejects, so that a test can see
        /// the borrow checker catch it (milestone 5 plan refinement 6).
        void disableAliasWriteCheck() {
            compilerSettings = compilerSettings.withoutAliasWriteCheck();
        }

        /// Makes the engines this builder builds pass the bytes of each unit of their own to `sink`, by unit name.
        void captureUnits(BiConsumer<String, byte[]> sink) {
            unitSink = sink;
        }

        /// Checks the script name, then defines it and records the declaration of `record`, whose class `build()`
        /// checks with `exportCheck`; nothing changes if a check fails.
        private Builder defineStruct(Class<? extends Record> record, String scriptName, ExportCheck exportCheck) {
            GlobalPaths.validateName(scriptName, "script name for " + record.getName());
            if (classes.isScriptName(scriptName)) {
                throw new IllegalArgumentException("cannot declare " + record.getName() + " as '" + scriptName
                        + "': a class is declared under that name");
            }
            requireNoStructNamed(scriptName, record);
            definitions.declareStruct(scriptName);
            structs.add(new StructDeclaration(record, StructDeclaration.Kind.STRUCT, scriptName, exportCheck));
            return this;
        }

        /// Maps the Java record `record` to the existing struct `structName`: a built-in type (`vec2`, `vec3`,
        /// `vec4` or `quat`) or a struct this builder declares with [#declareStruct(Class, String)], before or
        /// after this call. A value of the struct then crosses the Java boundary as a `record` where a Java
        /// signature names it, so that a host can use its own vector class, or those of two libraries.
        ///
        /// **Primary records.** Several records may map to one struct, but the host-facing forms that name no
        /// record class ([Vm#call], [Vm#function] and the untyped [Vm#evaluate(String)]) exchange a struct's
        /// values through one record class: its primary record, the record of
        /// [#declareStruct(Class, String)], or for a built-in type the first record mapped to it, in the
        /// order of the calls to this method. A host whose interfaces use another mapped record must map that
        /// one first. A typed snippet and a struct global variable name their record class, which may be any
        /// record declared or mapped to the struct.
        ///
        /// [#build()] checks the mapping, and fails with an [IllegalArgumentException] that names the record
        /// and the reason, unless the record passes the checks of [#declareStruct(Class, String)] on a record,
        /// its component names among them, the struct `structName` exists, and the record's components
        /// match its fields exactly: in name, order and type.
        ///
        /// @param record the record to map
        /// @param structName the name of the struct it stands for
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public Builder mapRecord(Class<? extends Record> record, String structName) {
            requireNonNull(record, "record");
            requireNonNull(structName, "structName");
            structs.add(new StructDeclaration(record, StructDeclaration.Kind.MAPPING, structName));
            return this;
        }

        /// Maps the Java record `record` to the existing struct `structName`, as [#mapRecord(Class, String)]
        /// does, with a description of the struct that [VmDefinitions#structs()] lists with it, unless the
        /// struct's declaration ([#declareStruct(Class, String, String)]) or an earlier mapping gives one.
        ///
        /// @param record the record to map
        /// @param structName the name of the struct it stands for
        /// @param description the struct's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public Builder mapRecord(Class<? extends Record> record, String structName, String description) {
            requireNonNull(description, "description");
            mapRecord(record, structName);
            descriptions.mappedRecord(structName, description);
            return this;
        }

        /// Maps the Java enum `enumClass` to the script enum `enumName`, the enum a module declares, named by
        /// the module's whole name, a `.` and the enum's own name (`monsters.Element` for `enum Element` of the
        /// module `monsters`, `monsters.undead.Kind` for `enum Kind` of `monsters.undead`). A value of that
        /// enum then reaches the host as the constant of the same name, where the host reads it untyped
        /// ([Vm#value(String, String)], [Vm#call]) or as `enumClass` ([Vm#value(String, String, Class)], the
        /// interfaces of [Vm#function]); without a mapping, it reaches the host as the name of its variant, a
        /// [String].
        ///
        /// The variants must correspond to the constants by name, all of them, and have no fields: the compiler
        /// checks it where the module declares the enum, an error (E0298) otherwise. Only enums whose variants
        /// have no fields cross to the host.
        ///
        /// ```java
        /// public enum Element { FIRE, ICE }
        /// var engine = Engine.builder().mapEnum(Element.class, "monsters.Element").build();
        /// // monsters.script: export enum Element { FIRE, ICE }
        /// ```
        ///
        /// @param enumClass the Java enum
        /// @param enumName the script enum's module and name
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `enumClass` is not an enum class, if `enumName` is not a
        ///     module's name followed by `.` and an identifier that is not a keyword, or if this builder maps
        ///     another Java enum to `enumName` or `enumClass` to another script enum
        /// @since 0.1.0
        public Builder mapEnum(Class<? extends Enum<?>> enumClass, String enumName) {
            requireNonNull(enumClass, "enumClass");
            requireNonNull(enumName, "enumName");
            if (!enumClass.isEnum()) {
                throw new IllegalArgumentException(enumClass.getName() + " is not an enum class");
            }
            var dot = enumName.lastIndexOf('.');
            if (dot < 0
                    || !ModuleNames.isValid(enumName.substring(0, dot))
                    || !ModuleNames.isSegment(enumName.substring(dot + 1))) {
                throw new IllegalArgumentException("'" + enumName + "' does not name a script enum: it must be a "
                        + "module's name, a '.' and the enum's name, such as 'monsters.Element'");
            }
            var mapped = enumMappings.get(enumName);
            if (mapped != null && mapped != enumClass) {
                throw new IllegalArgumentException("cannot map " + enumClass.getName() + " to '" + enumName + "': "
                        + mapped.getName() + " is mapped to it");
            }
            for (var mapping : enumMappings.entrySet()) {
                if (mapping.getValue() == enumClass && !mapping.getKey().equals(enumName)) {
                    throw new IllegalArgumentException("cannot map " + enumClass.getName() + " to '" + enumName
                            + "': it is mapped to '" + mapping.getKey() + "'");
                }
            }
            enumMappings.put(enumName, enumClass);
            return this;
        }

        /// Maps the Java enum `enumClass` to the script enum `enumName`, as [#mapEnum(Class, String)] does, with
        /// a description that [VmDefinitions#enums()] lists with it; a later description replaces it.
        ///
        /// @param enumClass the Java enum
        /// @param enumName the script enum's module and name
        /// @param description the enum's description
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException as [#mapEnum(Class, String)] does
        /// @since 0.1.0
        public Builder mapEnum(Class<? extends Enum<?>> enumClass, String enumName, String description) {
            requireNonNull(description, "description");
            mapEnum(enumClass, enumName);
            descriptions.mappedEnum(enumName, description);
            return this;
        }

        /// Returns whether this builder declares `type` as a struct or maps it to one.
        private boolean declaresStructRecord(Class<?> type) {
            for (var struct : structs) {
                if (struct.record() == type) {
                    return true;
                }
            }
            return false;
        }

        /// Checks that no struct is declared under `scriptName`, the name `type` would have.
        private void requireNoStructNamed(String scriptName, Class<?> type) {
            for (var struct : structs) {
                if (struct.kind() == StructDeclaration.Kind.STRUCT
                        && struct.name().equals(scriptName)) {
                    throw new IllegalArgumentException("cannot declare " + type.getName() + " as '" + scriptName + "': "
                            + struct.record().getName() + " is declared as a struct under that name");
                }
            }
        }

        /// Registers `codec` under `name` for the Java objects of class `type`, so that [Vm#save()] can
        /// save VM state that holds them, in cells, elements, fields and captures. The name, not the class,
        /// goes into the save: a host can rename the class and keep reading its saves.
        ///
        /// A save writes an object with the codec of its class, else of its nearest superclass that has
        /// one, else of its first interface that has one, superinterfaces breadth first. Each distinct
        /// object (by identity) is written once, so two holders of one object hold one object again after
        /// a restore. A constant of a declared enum class without a codec is saved by its class's script
        /// name and its own name, without one.
        ///
        /// @param <T> the class of the objects
        /// @param name the codec's name: an identifier, not a keyword, unique on this builder
        /// @param type the class it writes; at most one codec per class
        /// @param codec the codec
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not an identifier or is a keyword, or `type` is a
        ///     primitive type, [String], a boxed primitive class, a type that leads to reflection, class
        ///     loading or method handles, or a record this builder declares or maps as a struct, whose
        ///     values are struct values; [#build()] throws it too if a record with a codec is declared or
        ///     mapped as a struct later
        /// @throws IllegalStateException if this builder registers a codec of that name, or for that class,
        ///     already
        /// @since 0.1.0
        public <T> Builder declareCodec(String name, Class<T> type, ValueCodec<? super T> codec) {
            requireNonNull(name, "name");
            requireNonNull(type, "type");
            requireNonNull(codec, "codec");
            if (!ModuleNames.isSegment(name)) {
                throw new IllegalArgumentException(
                        "'" + name + "' is not a valid codec name: it must be an identifier and not a keyword");
            }
            var reason = DeclarableClasses.whyNoCodec(type);
            if (reason == null && declaresStructRecord(type)) {
                reason = "it is declared or mapped as a struct";
            }
            if (reason != null) {
                throw new IllegalArgumentException("cannot register a codec for " + type.getName() + ": " + reason);
            }
            for (var registered : codecs) {
                if (registered.name().equals(name)) {
                    throw new IllegalStateException("a codec named '" + name + "' is registered already");
                }
                if (registered.type() == type) {
                    throw new IllegalStateException(
                            "a codec for " + type.getName() + " is registered already: '" + registered.name() + "'");
                }
            }
            codecs.add(CodecTable.Codec.of(name, type, codec));
            return this;
        }

        /// Opts the host array `name` into saves: [Vm#save()] then saves its length and the contents of
        /// its columns, which are otherwise the host's and not saved. A restore copies them into the arrays
        /// the host bound to the VM's host array before it, which must be long enough.
        ///
        /// @param name the path of a host array this builder declares, before or after this call
        /// @return this builder
        /// @throws NullPointerException if `name` is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path; [#build()] throws it too if this
        ///     builder declares no host array `name`
        /// @throws IllegalStateException if this builder opts the host array in already
        /// @since 0.1.0
        public Builder saveHostArray(String name) {
            requireNonNull(name, "name");
            GlobalPaths.validate(name);
            if (savedHostArrays.contains(name)) {
                throw new IllegalStateException("host array '" + name + "' is opted into saves already");
            }
            savedHostArrays.add(name);
            return this;
        }

        /// Returns what saving the VMs of the engine needs, once `definitions` are built: its codecs and the
        /// host arrays it opts in.
        ///
        /// @throws IllegalArgumentException if a codec's class is a record declared or mapped as a struct, or a
        ///     host array opted in is not declared
        private SaveConfiguration saveConfiguration(EngineDefinitions definitions) {
            for (var codec : codecs) {
                if (declaresStructRecord(codec.type())) {
                    throw new IllegalArgumentException("cannot register a codec for "
                            + codec.type().getName() + ": it is declared or mapped as a struct");
                }
            }
            for (var name : savedHostArrays) {
                var declared = definitions.hostArrays().stream()
                        .anyMatch(hostArray -> hostArray.name().equals(name));
                if (!declared) {
                    throw new IllegalArgumentException(
                            "cannot save host array '" + name + "': the engine declares no host array of that name");
                }
            }
            return new SaveConfiguration(new CodecTable(codecs), savedHostArrays);
        }

        /// Sets how many compiled snippets the engine keeps, and how many installed snippets each of its VMs keeps;
        /// the least recently used ones are dropped first. The default is 1024.
        ///
        /// @param capacity the number of snippets each cache keeps
        /// @return this builder
        /// @throws IllegalArgumentException if `capacity` is not positive
        /// @since 0.1.0
        public Builder snippetCacheCapacity(int capacity) {
            if (capacity < 1) {
                throw new IllegalArgumentException("the snippet cache capacity must be positive: " + capacity);
            }
            this.snippetCacheCapacity = capacity;
            return this;
        }

        /// Builds engines that compile their scripts with the checks resource limits need, or without them, the
        /// default (milestone 8 design MS1). A metered engine enforces the limits of [ResourceLimits] on every
        /// call into its VMs, and by default [ResourceLimits#DEFAULT]'s call depth, so that a runaway recursion
        /// traps before the thread's stack overflows; its scripts run a little slower, even with every limit
        /// off (see [ResourceLimits]). An engine without metering runs its scripts at full speed, accepts no
        /// limit but [ResourceLimits#NONE], and ends a runaway recursion when the JVM's stack overflows. A host
        /// that runs untrusted mods builds a metered engine.
        ///
        /// @param metering whether the engine is metered
        /// @return this builder
        /// @since 0.1.0
        public Builder metering(boolean metering) {
            compilerSettings = compilerSettings.withMetering(metering);
            return this;
        }

        /// Builds engines whose VMs time their modules and their entry points, or do not, the default: each VM then
        /// reports how much time, and in a metered engine how many steps and allocated bytes of its budgets,
        /// each module and each entry point consumed ([Vm#moduleTimings()], [Vm#entryPointTimings()]). Timing
        /// reads the clock twice per call from the host and once per event handler: it is cheap enough to
        /// leave on in development builds; an engine without it pays nothing for it. Each VM starts with its
        /// timing on, and the host can turn it off and on again between calls ([Vm#timing(boolean)]): a VM
        /// whose timing is off pays nothing for it either.
        ///
        /// @param timing whether the engine's VMs time their modules and entry points
        /// @return this builder
        /// @since 0.1.0
        public Builder timing(boolean timing) {
            this.timing = timing;
            return this;
        }

        /// Builds engines with the built-in random generator, the default, or without it. With it, each VM has a
        /// deterministic generator ([Vm#random()]) that scripts draw from through the namespace `random`
        /// (`random.range(1, 6)`), and a save holds its state.
        ///
        /// Without it, the namespace `random` does not exist for scripts: every use of it, in a module, a
        /// snippet or a console line, is a compile error (E0314), and editors do not offer it. The name stays
        /// reserved, so no script can declare its own `random`, and a script means the same on every engine.
        /// [Vm#random()] throws, a save holds no generator state, and a save that holds one cannot be restored
        /// into a VM of such an engine, nor a save without one into a VM of an engine with the generator
        /// ([Vm#restore(SavedVm, List, Migration)]). A host that wants scripts to draw only from generators it
        /// chooses, such as a world generator for the scripts that generate zones and another for gameplay,
        /// gives them its own generator objects, of a class it declares ([#declareClass(Class, Consumer)]), as
        /// arguments or variables; their state is then the host's to save.
        ///
        /// @param builtInRandom whether the engine has the built-in generator
        /// @return this builder
        /// @since 0.1.0
        public Builder builtInRandom(boolean builtInRandom) {
            this.builtInRandom = builtInRandom;
            return this;
        }

        /// Builds engines whose VMs keep time in whole **ticks** of exactly `1 / ticksPerSecond` seconds, for a
        /// game that advances in fixed steps; by default a VM's clock counts seconds instead, and the host
        /// moves it by any number of seconds ([Vm#advance(float)]).
        ///
        /// The clock of a VM of such an engine is a tick count, a `long`: [Vm#advanceTick()] and
        /// [Vm#advanceTicks(long)] move it by whole ticks, and [Vm#advance(float)] throws, so that a host
        /// cannot mix the two clocks by accident. Scripts wait for ticks (`wait 30 ticks;`, `wait 1 tick;`) as
        /// well as for seconds: `wait seconds;` lasts the whole number of ticks nearest to `seconds ×
        /// ticksPerSecond`, computed exactly from the `f32` value, a half rounded up, and at least one tick,
        /// whatever the tick it starts at; so `wait 0.5;` lasts exactly 30 ticks at 60 ticks per second, and
        /// `wait 0.1;` 6 ticks. No floating-point step is ever accumulated: a coroutine resumes on the same
        /// tick on every machine. On an engine without a tick rate, `wait n ticks;` is a compile error (E0315).
        ///
        /// A save of a VM of such an engine holds its tick count and its coroutines' tick deadlines, and
        /// restores only into a VM of an engine with the same tick rate; a save of a VM whose clock counts
        /// seconds, older saves included, restores only into a VM of an engine without one
        /// ([Vm#restore(SavedVm, List, Migration)]).
        ///
        /// @param ticksPerSecond the number of ticks per second, such as 60 for steps of 1/60 s
        /// @return this builder
        /// @throws IllegalArgumentException if `ticksPerSecond` is not positive
        /// @since 0.1.0
        public Builder ticksPerSecond(int ticksPerSecond) {
            if (ticksPerSecond <= 0) {
                throw new IllegalArgumentException("ticksPerSecond must be positive, not " + ticksPerSecond);
            }
            this.ticksPerSecond = ticksPerSecond;
            return this;
        }

        /// Sets whether scripts see only the members of declared classes that their declarations expose; off by
        /// default, when a declaration that exposes nothing shows every public member. On, the engine denies by
        /// default: every declaration is narrowed as if it exposed something
        /// ([ClassDeclaration#expose(String...)]), so a class whose declaration exposes nothing is a type
        /// scripts can name, hold and pass, with no member. A member that is not exposed is, to scripts, a
        /// member the class does not have.
        ///
        /// Exposing follows the rules of [ClassDeclaration]: a name exposes every overload of it and a field of
        /// that name, a [java.lang.reflect.Member] one member; `"new"` the constructors; hiding wins. A member
        /// inherited from a declared supertype is visible through a subclass only if both declarations expose
        /// it; an enum's constants are static fields, which the declaration of the enum exposes by name. Struct
        /// records are not declared classes: their components are always the struct's fields, and mapped enums
        /// ([#mapEnum(Class, String)]) are unaffected. Mapping exceptions of a member that is not exposed fails
        /// [#build()], as for a hidden member, and so does exposing, as a [java.lang.reflect.Member], an
        /// inherited member that the supertype's declaration does not expose.
        ///
        /// @param exposedMembersOnly whether scripts see only exposed members
        /// @return this builder
        /// @since 0.1.0
        public Builder exposedMembersOnly(boolean exposedMembersOnly) {
            this.exposedMembersOnly = exposedMembersOnly;
            return this;
        }

        /// Names exception types whose traps read their message alone, as those of a [HostFunctionException]
        /// do: a host whose code must not depend on this library throws its own exceptions, or the JDK's,
        /// with a message for the script's author. When a host function, a method or constructor of a declared
        /// class, or any other Java call of script code throws an exception of one of these types or of their
        /// subclasses, the call traps, still a [TrapKind#JAVA_EXCEPTION] trap caused by the exception, whose
        /// message is the exception's message alone: `skills/probe.script:5:32: bound must be positive: 0`
        /// rather than `skills/probe.script:5:32: java exception: java.lang.IllegalArgumentException: bound
        /// must be positive: 0`. An exception whose message is `null` or blank keeps the usual message, which
        /// names its class. Several calls add up.
        ///
        /// ```java
        /// builder.plainTrapMessages(IllegalArgumentException.class, IllegalStateException.class);
        /// ```
        ///
        /// Neither [ScriptTrap] nor one of its supertypes can be named, since every exception would then read
        /// as the host's message.
        ///
        /// @param types the exception types
        /// @return this builder
        /// @throws NullPointerException if `types` or one of its elements is `null`
        /// @throws IllegalArgumentException if one of `types` is [ScriptTrap] or one of its supertypes, such as
        ///     [RuntimeException]
        /// @since 0.1.0
        @SafeVarargs
        public final Builder plainTrapMessages(Class<? extends RuntimeException>... types) {
            requireNonNull(types, "types");
            var named = new ArrayList<Class<? extends RuntimeException>>();
            for (var type : types) {
                if (requireNonNull(type, "types element").isAssignableFrom(ScriptTrap.class)) {
                    throw new IllegalArgumentException("cannot give the traps of " + type.getName()
                            + " their message alone: it is ScriptTrap or one of its supertypes");
                }
                named.add(type);
            }
            plainTrapMessages.addAll(named);
            return this;
        }

        /// Builds engines whose traps are light, or not, the default. A light trap has no Java stack trace: its
        /// [ScriptTrap#getStackTrace()] is empty, and a log of it shows its message, its suppressed traps and
        /// its cause. Everything else is the same: its kind, message, script stack trace, location and
        /// diagnostic. Filling in a Java stack trace costs time and memory for every Java frame of the thread,
        /// the host's included, which a light trap does not spend: it costs the calling thread a few
        /// microseconds and about two kilobytes, whatever the depth of its stack. A game whose scripts may trap
        /// in every frame builds light traps; a host that reads where in the library a trap was raised keeps
        /// the default. A `call depth exceeded` trap made from a stack overflow keeps the overflow's stack
        /// trace, which the JVM made already.
        ///
        /// @param lightTraps whether the engine's traps have no Java stack trace
        /// @return this builder
        /// @since 0.1.0
        public Builder lightTraps(boolean lightTraps) {
            this.lightTraps = lightTraps;
            return this;
        }

        /// Sets whether modules may hold state of their own, which they may by default. Off, a module that
        /// declares a top-level `var` (E0316) or a `coroutine fn` (E0317), exported or not, `global` or not,
        /// does not compile, each reported at its keyword: a module then keeps no value that changes between
        /// calls, and no coroutine that waits between ticks, so the host holds the whole state of the game, and
        /// every call of a module's function depends only on its arguments and on what the host gives it.
        /// A top-level `let` or `const`, and every `var` in a block, a function or a `for var` loop, stays
        /// allowed.
        ///
        /// @param moduleState whether modules may declare top-level variables and coroutine functions
        /// @return this builder
        /// @since 0.1.0
        public Builder moduleState(boolean moduleState) {
            compilerSettings = compilerSettings.withModuleRules(
                    compilerSettings.moduleRules().withModuleState(moduleState));
            return this;
        }

        /// Sets whether modules may publish declarations into the global scope with `export global`, which they
        /// may by default. Off, every `global` declaration is a compile error (E0318), reported at `global`:
        /// the module does not compile, so it publishes nothing, and a module that uses a name it would have
        /// published does not compile either. Modules then share what they define only through `export` and
        /// imports, so each module's dependencies are written in its imports. What the engine and the host
        /// define in the global scope stays reachable from every module.
        ///
        /// @param globalDeclarations whether modules may declare with `export global`
        /// @return this builder
        /// @since 0.1.0
        public Builder globalDeclarations(boolean globalDeclarations) {
            compilerSettings = compilerSettings.withModuleRules(
                    compilerSettings.moduleRules().withGlobalDeclarations(globalDeclarations));
            return this;
        }

        /// Adds an import rule: the modules whose name starts with `modulePrefix` may import only the modules
        /// whose name starts with one of `importablePrefixes`. An import outside its module's rule is a compile
        /// error (E0319), reported at the imported module's name, whatever path compiles the module.
        ///
        /// A prefix is a module name, whole segments, optionally written with a final `.`, which changes
        /// nothing: `generation` and `generation.` both cover the module `generation` and every module whose
        /// name starts with `generation.`, such as `generation.zones.cave`, but not `generations`. A module
        /// follows the rule of the longest prefix that covers it, and only that one: with rules for
        /// `generation` and `generation.debug`, the modules of `generation.debug` follow the second alone. A
        /// module that no rule covers imports any module. A rule does not let a module import its own prefix
        /// unless it lists it:
        ///
        /// ```java
        /// builder.restrictImports("generation", "generation", "balance");
        /// ```
        ///
        /// Calling this method again with the same `modulePrefix` adds to the prefixes its modules may import;
        /// with no importable prefix, the modules it covers may import no module.
        ///
        /// @param modulePrefix the prefix of the modules the rule applies to
        /// @param importablePrefixes the prefixes of the modules they may import
        /// @return this builder
        /// @throws NullPointerException if `modulePrefix`, `importablePrefixes` or one of its
        ///     elements is `null`
        /// @throws IllegalArgumentException if a prefix, without its final `.`, is not a valid module name
        ///     ([Source#moduleName()])
        /// @since 0.1.0
        public Builder restrictImports(String modulePrefix, String... importablePrefixes) {
            var importable = new ArrayList<String>();
            for (var prefix : requireNonNull(importablePrefixes, "importablePrefixes")) {
                importable.add(modulePrefix(requireNonNull(prefix, "importablePrefixes element")));
            }
            var prefix = modulePrefix(requireNonNull(modulePrefix, "modulePrefix"));
            compilerSettings = compilerSettings.withModuleRules(
                    compilerSettings.moduleRules().withImportRule(prefix, importable));
            return this;
        }

        /// Limits the global definition at `path`, and every definition under it, to the modules whose name
        /// starts with one of `modulePrefixes`: to any other module, nothing is defined at the path, so a use
        /// of it is the error of an unknown name (E0201) or type (E0229), whatever path compiles the module,
        /// and an editor neither completes it nor resolves it there. The prefixes cover modules as those of
        /// [#restrictImports(String, String...)] do.
        ///
        /// `path` is a definition this builder makes, or a namespace of them: a declared class or enum by its
        /// script name, a struct, a host function, a constant or a host array. A namespace limits every
        /// definition under it, a VM's own included, and a definition under two limited paths is seen by the
        /// modules both allow. Two host classes are kept apart in one engine by limiting each to its modules:
        ///
        /// ```java
        /// builder.declareClass(WorldRandom.class)
        ///         .declareClass(GameplayRandom.class)
        ///         .restrictDeclaration("WorldRandom", "generation")
        ///         .restrictDeclaration("GameplayRandom", "skills", "monsters");
        /// ```
        ///
        /// A limit hides a name, not a type: a value of a limited class or struct that reaches a module another
        /// way, from a function it sees or another module's export, keeps its type and its members there, but
        /// the module cannot name the type. A module may declare a name of its own that a limit hides from it,
        /// but not publish it with `export global` (E0306). A snippet outside any module sees every definition;
        /// one in a module's scope ([Vm#evaluateInModule(String, String)]) sees what the module sees. Events,
        /// in their own namespace, are not limited.
        ///
        /// Calling this method again with the same `path` adds to the prefixes of the modules that see it; with
        /// no prefix, no module sees it.
        ///
        /// @param path the path of a definition of this builder, or of a namespace of them
        /// @param modulePrefixes the prefixes of the modules that see it
        /// @return this builder
        /// @throws NullPointerException if `path`, `modulePrefixes` or one of its elements is `null`
        /// @throws IllegalArgumentException if `path` is not a valid path or a prefix, without its final `.`,
        ///     is not a valid module name ([Source#moduleName()]); [#build()] throws it too if this builder
        ///     defines nothing at `path` nor under it
        /// @since 0.1.0
        public Builder restrictDeclaration(String path, String... modulePrefixes) {
            GlobalPaths.validate(requireNonNull(path, "path"));
            var prefixes = new ArrayList<String>();
            for (var prefix : requireNonNull(modulePrefixes, "modulePrefixes")) {
                prefixes.add(modulePrefix(requireNonNull(prefix, "modulePrefixes element")));
            }
            compilerSettings = compilerSettings.withModuleRules(
                    compilerSettings.moduleRules().withDeclarationRule(path, prefixes));
            return this;
        }

        /// Returns `prefix` without its final `.`.
        ///
        /// @throws IllegalArgumentException if that is not a valid module name
        private static String modulePrefix(String prefix) {
            var name = prefix.endsWith(".") ? prefix.substring(0, prefix.length() - 1) : prefix;
            if (!ModuleNames.isValid(name)) {
                throw new IllegalArgumentException("'" + prefix + "' is not a valid module prefix: it must be"
                        + " identifiers separated by '.', none of them a keyword, optionally followed by '.'");
            }
            return name;
        }

        /// Sets the limits every new VM of the engines this builder builds starts with ([Vm#setLimits]); by
        /// default [ResourceLimits#DEFAULT] in a metered engine and [ResourceLimits#NONE] otherwise.
        ///
        /// @param limits the limits of new VMs
        /// @return this builder
        /// @throws NullPointerException if `limits` is `null`; [#build()] throws an [IllegalStateException] if
        ///     the engine is not metered and `limits` is not [ResourceLimits#NONE]
        /// @since 0.1.0
        public Builder limits(ResourceLimits limits) {
            this.limits = requireNonNull(limits, "limits");
            return this;
        }

        /// Returns the limits of the VMs of the engine being built.
        ///
        /// @throws IllegalStateException if the engine is not metered and its limits are not
        ///     [ResourceLimits#NONE]
        private ResourceLimits limitsOfNewVms() {
            var metered = compilerSettings.metered();
            var requested = limits != null ? limits : metered ? ResourceLimits.DEFAULT : ResourceLimits.NONE;
            checkLimits(metered, requested);
            return requested;
        }

        /// Creates an engine with this builder's configuration.
        ///
        /// This checks the records declared and mapped as structs, computes which members of the declared
        /// classes scripts can use, from reflection, and initialises the declared classes in declaration order,
        /// then the records declared or mapped as structs in declaration order: their static initialisers run
        /// here, on the calling thread (see [#declareClass(Class, Consumer)]). A static initialiser that fails
        /// makes this method throw the JVM's error, such as an [ExceptionInInitializerError].
        ///
        /// @return a new engine
        /// @throws IllegalArgumentException if a record declared or mapped as a struct fails a check of
        ///     [#declareStruct(Class, String)] or [#mapRecord(Class, String)], naming the record and the
        ///     reason; if a record with a codec ([#declareCodec(String, Class, ValueCodec)]) is declared or
        ///     mapped as a struct; if a host array opted into saves ([#saveHostArray(String)]) is not declared;
        ///     or if this builder defines nothing at or under a path it limits
        ///     ([#restrictDeclaration(String, String...)])
        /// @throws IllegalStateException if a declaration maps exceptions of a method or constructor that
        ///     scripts cannot see through its class (it is hidden, has a parameter of an unsafe generic type,
        ///     mentions a forbidden or inaccessible type, or is declared by a class that is not declared); or
        ///     if the engine is not metered ([#metering(boolean)]) and its limits ([#limits(ResourceLimits)])
        ///     are not [ResourceLimits#NONE]; or
        ///     if two classes scripts can reach, declared classes or the types their members mention, have the
        ///     same binary name, as two classes of one name from two class loaders do; or if a declaration
        ///     exposes a [java.lang.reflect.Member] that scripts cannot see through its class
        /// @since 0.1.0
        public Engine build() {
            return new Engine(this);
        }
    }
}
