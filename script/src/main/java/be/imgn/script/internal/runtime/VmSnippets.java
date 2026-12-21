package be.imgn.script.internal.runtime;

import be.imgn.script.CompilationException;
import be.imgn.script.ConsoleResult;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.SnippetClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// The snippets of one VM (milestone 2 design 6): its cache of installed snippets, their installation, and the ways
/// the host runs them: handles, `evaluate` and the console, in the global scope or a module's (milestone 9 design 5).
/// Used on the VM's thread only.
///
/// A snippet is looked up in the VM's cache, then in the engine's (installing the bytes), and compiled against the
/// VM's live definitions only when both miss (design 6.5). A snippet in a module's scope is compiled against that
/// module's installation, and cached in the VM's cache only, until that installation ends.
public final class VmSnippets {

    private final EngineState engineState;
    private final GlobalState globals;
    private final HostEntryState entryState;
    private final VmSnippetCache cache;
    private final Function<CompilationResult, ScriptClassLoader> unitDefiner;

    /// The slots of the handles the host holds, which [#prepare()] relinks; a dropped handle's slot is collected.
    private final List<WeakReference<SnippetSlot>> slots = new ArrayList<>();

    /// Creates the snippets of a VM whose definitions are `globals` and whose host entries keep `entryState`
    /// consistent, which defines a compiled unit, with its linkage resolved in the VM, with `unitDefiner`.
    VmSnippets(
            EngineState engineState,
            GlobalState globals,
            HostEntryState entryState,
            Function<CompilationResult, ScriptClassLoader> unitDefiner) {
        this.engineState = engineState;
        this.globals = globals;
        this.entryState = entryState;
        this.cache = new VmSnippetCache(engineState.snippetCacheCapacity());
        this.unitDefiner = unitDefiner;
    }

    /// Returns a handle on the snippet `text`: an instance of `functionalInterface`, whose method returns what
    /// `expected` states (checked by the caller with [SnippetInterfaces]).
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    public <F> F handle(String text, ExpectedResult expected, Class<F> functionalInterface) {
        var key = new SnippetKey(text, expected);
        return handleOn(key, installed(key), functionalInterface);
    }

    /// Returns a handle on `compiled`, the snippet `key` compiled by this VM's engine, after installing it: an
    /// instance of `functionalInterface`, whose method returns what `key` expects.
    ///
    /// @throws be.imgn.script.DefinitionsChangedException if a definition the snippet uses changed since it was
    ///     compiled (design 7.3)
    public <F> F handle(SnippetKey key, CompilationResult compiled, Class<F> functionalInterface) {
        globals.validate(compiled.dependencies(), "snippet");
        var installed = cache.lookup(key, globals).orElse(null);
        if (installed == null) {
            installed = install(compiled, EntryPoint.snippet(), null);
            cache.store(key, installed);
        }
        return handleOn(key, installed, functionalInterface);
    }

    /// Runs the snippet `text` with no stated type and returns its result, boxed, or `null` without a value.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object evaluate(String text) {
        var cached = cache.lookupUntyped(text, globals);
        var installed = cached != null ? cached : installed(new SnippetKey(text, ExpectedResult.ANY));
        return installed.evaluator().get();
    }

    /// Runs the snippet `text` in the global scope as a console line (milestone 9 design 5.1), and returns the static
    /// type and the inspection text of its result.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public ConsoleResult console(String text) {
        return installed(new SnippetKey(text, ExpectedResult.CONSOLE)).runInConsole();
    }

    /// Runs the snippet `text` in the scope of `module`, an installed module, as a console line, and returns the
    /// static type and the inspection text of its result.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    /// @throws IllegalStateException if the module's scope cannot be rebuilt ([Compiler#compileInModule])
    ConsoleResult console(InstalledModule module, String text) {
        return installedInModule(new SnippetKey(text, ExpectedResult.CONSOLE, module.name()), module)
                .runInConsole();
    }

    /// Runs the snippet `text` with no stated type in the scope of `module`, an installed module, and returns its
    /// result, boxed, or `null` without a value.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    /// @throws IllegalStateException if the module's scope cannot be rebuilt ([Compiler#compileInModule])
    @Nullable
    Object evaluateInModule(InstalledModule module, String text) {
        return installedInModule(new SnippetKey(text, ExpectedResult.ANY, module.name()), module)
                .evaluator()
                .get();
    }

    /// Installs `compiled`, a snippet compiled without errors against this VM's live definitions, without the caches,
    /// runs it, and returns its result, boxed, or `null` without a value: for the script test suite, which compiles
    /// snippets with its own source names (milestone 2 design 12.2).
    ///
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object run(CompilationResult compiled) {
        globals.validate(compiled.dependencies(), "snippet");
        return install(compiled, EntryPoint.snippet(), null).evaluator().get();
    }

    /// Installs `compiled`, a snippet compiled without errors in the scope of `module` against this VM's live
    /// definitions, without the caches, runs it, and returns its result, boxed, or `null` without a value: for the
    /// script test suite, as [#run(CompilationResult)].
    ///
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    @Nullable
    Object runInModule(InstalledModule module, CompilationResult compiled) {
        globals.validate(compiled.dependencies(), "snippet");
        return install(compiled, EntryPoint.console(module.name()), module)
                .evaluator()
                .get();
    }

    /// Drops the snippets of the VM's cache compiled in a module's scope that link the installation of the module
    /// `moduleName`, which ends (milestone 9 design 5.2).
    void purgeModule(String moduleName) {
        cache.purgeModule(moduleName);
    }

    GlobalState globals() {
        return globals;
    }

    /// Returns a valid installation of the snippet `key`, in the global scope: from the VM's cache, or installed from
    /// the engine's cache or a new compilation, and then stored in the VM's cache.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet must be compiled and has compile errors
    InstalledSnippet installed(SnippetKey key) {
        var cached = cache.lookup(key, globals);
        if (cached.isPresent()) {
            return cached.get();
        }
        var entryPoint = key.expected() instanceof ExpectedResult.Console ? EntryPoint.console() : EntryPoint.snippet();
        var installed = install(SnippetCompiler.compile(engineState, key, globals.scope()), entryPoint, null);
        cache.store(key, installed);
        return installed;
    }

    /// Returns a valid installation of the snippet `key` in the scope of `module`, an installed module: from the
    /// VM's cache if it was compiled against that installation, or compiled now and stored in the VM's cache only,
    /// since the engine's cache shares snippets by fingerprints that do not cover a module's private names.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws IllegalStateException if the module's scope cannot be rebuilt ([Compiler#compileInModule])
    private InstalledSnippet installedInModule(SnippetKey key, InstalledModule module) {
        var cached = cache.lookup(key, globals).orElse(null);
        var scope = cached == null ? null : cached.scope();
        if (cached != null && scope != null && scope.loader() == module.loader()) {
            return cached;
        }
        var source = Source.of(ScriptStacks.SNIPPET_NAME, key.text());
        var compiled = compileInModule(module, source, key.expected());
        if (compiled.hasErrors()) {
            throw ApiAccess.factory().newCompilationException(source.name(), compiled.diagnostics());
        }
        var installed = install(compiled, EntryPoint.console(module.name()), module);
        cache.store(key, installed);
        return installed;
    }

    /// Compiles the snippet `source`, which must produce `expected`, in the scope of `module`, an installed module,
    /// with the engine's settings: its diagnostics, its classes if it has no error.
    ///
    /// @throws IllegalStateException if the module's scope cannot be rebuilt ([Compiler#compileInModule])
    CompilationResult compileInModule(InstalledModule module, Source source, ExpectedResult expected) {
        var moduleSource = Objects.requireNonNull(module.compiled().source(), "the source of an installed module");
        return Compiler.compileInModule(
                source, expected, moduleSource, module.schema(), globals.scope(), engineState.compilerSettings());
    }

    /// Returns the class loaders of the snippets in the VM's cache; for tests.
    List<ScriptClassLoader> cachedLoaders() {
        return cache.loaders();
    }

    /// Returns the keys of the VM's cache, least recently used first; for tests.
    List<SnippetKey> cachedKeys() {
        return cache.keys();
    }

    /// Creates the slot of a handle on the snippet `key`, targeting `installed`; for tests.
    SnippetSlot newSlot(SnippetKey key, InstalledSnippet installed) {
        return new SnippetSlot(this, key, installed);
    }

    /// Relinks each handle whose snippet a redefinition retired since it was linked (design 5.20), so that its
    /// next call compiles nothing: the snippet found in a cache or compiled now, whose unit is then linked
    /// ([ScriptClassLoader#link()]). A handle whose snippet no longer compiles is left as it is, to throw at its
    /// next call as it would have.
    void prepare() {
        for (var reference : slots) {
            var slot = reference.get();
            if (slot != null) {
                try {
                    slot.prepare();
                } catch (CompilationException _) {
                    // The handle's next call throws it again, where the host expects it.
                }
                slot.installed().loader().link();
            }
        }
    }

    private <F> F handleOn(SnippetKey key, InstalledSnippet installed, Class<F> functionalInterface) {
        installed.loader().link();
        var slot = newSlot(key, installed);
        slots.removeIf(reference -> reference.refersTo(null));
        slots.add(new WeakReference<>(slot));
        return PreparedProxy.prepared(functionalInterface, HostEntry.wrap(slot.invoker(), entryState));
    }

    /// Installs a snippet validated against the current definitions, compiled in the scope of `scope`, `null` for
    /// the global scope: defines its unit, and records the definitions it links against; its evaluations
    /// and console runs enter the VM as `entryPoint`.
    private InstalledSnippet install(
            CompilationResult compiled, EntryPoint entryPoint, @Nullable InstalledModule scope) {
        var records = globals.currentRecords(compiled.dependencies());
        var loader = unitDefiner.apply(compiled);
        return new InstalledSnippet(compiled, loader, findMethod(loader), records, entryState, entryPoint, scope);
    }

    private static MethodHandle findMethod(ScriptClassLoader loader) {
        try {
            // Initialised now rather than at the first call, which a host function may make deep in a script's
            // recursion (milestone 2 design 10.2).
            var snippetClass = Class.forName(SnippetClassEmitter.CLASS_NAME, true, loader);
            var method = snippetClass.getMethod(ScriptStacks.SNIPPET_METHOD_NAME);
            return MethodHandles.publicLookup().unreflect(method);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated snippet class is not loadable", exception);
        }
    }
}
