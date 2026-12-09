package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.SnippetCompiler;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandle;

/// The immutable configuration VMs are created from: settings, and the global constants and host functions every VM
/// of the engine starts with ([Builder]); in later versions also the Java classes scripts may use. An engine is
/// thread-safe and can be shared by many VMs.
///
/// ```java
/// var engine = Engine.create();
/// var vm = engine.newVm(System.out::println);
/// vm.load(Source.of("hello.script", "print(\"Hello\");"));
/// ```
///
/// An engine also compiles modules on any thread, against a snapshot of a VM's definitions
/// ([#compile(Source, VmDefinitions)]) and snippets ([#compileSnippet(String, ScriptType, VmDefinitions)]), so that
/// a host can compile in the background and install on the VM's thread.
///
/// @since 0.1.0
public final class Engine {

    static {
        ApiAccess.register(new ApiFactory());
    }

    private final EngineState state;

    private Engine(Builder builder) {
        this.state = new EngineState(builder.snippetCacheCapacity, builder.definitions.build());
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
    /// The module is named after the source (see [Source]). The result can be installed with
    /// [Vm#install(CompiledModule)] into any VM of this engine.
    ///
    /// @param source the module's source
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled module, with its warnings
    /// @throws NullPointerException if `source` or `definitions` is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine, or if the
    ///     module name derived from the source name is not an identifier, or is a keyword
    /// @throws CompilationException if the source has compile errors; it carries every diagnostic
    /// @since 0.1.0
    public CompiledModule compile(Source source, VmDefinitions definitions) {
        requireNonNull(source, "source");
        requireNonNull(definitions, "definitions");
        if (definitions.engine() != this) {
            throw new IllegalArgumentException("the definitions were taken from a VM of another engine");
        }
        return compileModule(source, moduleNameOf(source), definitions.scope());
    }

    /// Compiles the snippet `text`, which must produce a result of type `resultType`, against `definitions`,
    /// without installing it. This method may be called on any thread, concurrently with other compilations and
    /// with the VMs of this engine.
    ///
    /// A snippet is the contents of a block: statements, each ending with `;` (the last one too), then an optional
    /// trailing expression, which gives its result. For `resultType` [ScriptType#VOID], the snippet is a statement
    /// block and produces no value; for any other type, it must end with a trailing expression of exactly that
    /// type. It sees the global definitions of `definitions` and the predeclared names, such as `print` and
    /// `random`.
    ///
    /// The compiled snippet is also kept in the engine's snippet cache, so that a VM of this engine evaluating the
    /// same text for the same type finds it there instead of compiling it again: a host that changed definitions
    /// can precompile the snippets its handles use, so that relinking them only installs. The result can be
    /// installed with [Vm#snippet(CompiledSnippet, Class)] into any VM of this engine.
    ///
    /// @param text the snippet's text, such as `roll("1d20") + character.current.MOD >= 12`
    /// @param resultType the type of the snippet's result, or [ScriptType#VOID] for a snippet without a value
    /// @param definitions a snapshot of the definitions of a VM of this engine, from [Vm#definitions()]
    /// @return the compiled snippet, with its warnings
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `definitions` was taken from a VM of another engine
    /// @throws CompilationException if the snippet has compile errors, among them a result that is not of type
    ///     `resultType`; it carries every diagnostic
    /// @since 0.1.0
    public CompiledSnippet compileSnippet(String text, ScriptType resultType, VmDefinitions definitions) {
        requireNonNull(text, "text");
        requireNonNull(resultType, "resultType");
        requireNonNull(definitions, "definitions");
        return compileSnippet(new SnippetKey(text, ExpectedResult.of(HostTypes.toType(resultType))), definitions);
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
        return new CompiledSnippet(this, key, SnippetCompiler.compile(state.snippetCache(), key, definitions.scope()));
    }

    /// Compiles `source` as the module `moduleName`, already validated, against the global definitions `globals`.
    ///
    /// @throws CompilationException if the source has compile errors
    CompiledModule compileModule(Source source, String moduleName, GlobalScope globals) {
        var result = Compiler.compile(source, moduleName, globals);
        if (result.hasErrors()) {
            throw CompilationException.of(source.name(), result.diagnostics());
        }
        return new CompiledModule(this, result);
    }

    EngineState state() {
        return state;
    }

    /// Returns the name of the module compiled from `source`.
    ///
    /// @throws IllegalArgumentException if the name derived from the source name is not a valid module name
    static String moduleNameOf(Source source) {
        var moduleName = ModuleNames.fromSourceName(source.name());
        if (!ModuleNames.isValid(moduleName)) {
            throw new IllegalArgumentException("'" + moduleName + "' (from source '" + source.name()
                    + "') is not a valid module name: it must be an identifier and not a keyword");
        }
        return moduleName;
    }

    /// Builds an [Engine]. A builder is not thread-safe; it can build several engines, each with the configuration
    /// the builder has when [#build()] is called.
    ///
    /// @since 0.1.0
    public static final class Builder {

        private static final int DEFAULT_SNIPPET_CACHE_CAPACITY = 1024;

        private final EngineDefinitions.Builder definitions = new EngineDefinitions.Builder();
        private int snippetCacheCapacity = DEFAULT_SNIPPET_CACHE_CAPACITY;

        private Builder() {}

        /// Defines a global constant that every VM of the engine starts with (see
        /// [Vm#defineConstant(String, ScriptType, Object)] for how scripts use constants). A VM cannot
        /// redefine it.
        ///
        /// @param name the constant's path, such as `maxLevel` or `rules.maxLevel`
        /// @param type the constant's type; not [ScriptType#VOID]
        /// @param value the constant's value, boxed: an `Integer` for `i32`, a `Float` for `f32`, a
        ///     `Boolean` for `bool`, a `String` for `string`
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, `type` is
        ///     [ScriptType#VOID], `value` is not of the exact class of `type`, or a string longer than
        ///     65535 bytes in the class file's modified UTF-8
        /// @throws IllegalStateException if this builder defines the path already, or the path is a
        ///     namespace or extends a definition of this builder
        /// @since 0.1.0
        public Builder defineConstant(String name, ScriptType type, Object value) {
            DefinitionChecks.checkConstant(name, type, value);
            definitions.defineConstant(name, HostTypes.toType(type), value);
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
        /// @param name the function's path, such as `roll` or `dice.roll`
        /// @param implementation the function's implementation
        /// @return this builder
        /// @throws NullPointerException if an argument is `null`
        /// @throws IllegalArgumentException if `name` is not a valid path, or a parameter or the return
        ///     type of `implementation` has no script type
        /// @throws IllegalStateException if this builder defines the path already, or the path is a
        ///     namespace or extends a definition of this builder
        /// @since 0.1.0
        public Builder defineFunction(String name, MethodHandle implementation) {
            var signature = DefinitionChecks.functionSignature(name, implementation);
            definitions.defineFunction(name, signature, HostFunctions.prepare(implementation));
            return this;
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
            var boundImplementation = DefinitionChecks.boundImplementation(name, functionalInterface, implementation);
            return defineFunction(name, boundImplementation);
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

        /// Creates an engine with this builder's configuration.
        ///
        /// @return a new engine
        /// @since 0.1.0
        public Engine build() {
            return new Engine(this);
        }
    }
}
