package be.imgn.script.internal.runtime;

import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.SnippetKey;

/// Compiles snippets through an engine's cache (milestone 2 design 6.5): a compiled variant valid for the definitions
/// is reused, and a new compilation is stored, unless it failed, so that its errors are reported each time.
public final class SnippetCompiler {

    private SnippetCompiler() {}

    /// Returns the compiled snippet `key` for `definitions`, from the cache of the engine whose state is `engine`, or
    /// compiled with the engine's settings and stored in it. Thread-safe as `definitions` is: a snapshot on any
    /// thread, a VM's live definitions on its thread.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    public static CompilationResult compile(EngineState engine, SnippetKey key, GlobalScope definitions) {
        var cache = engine.snippetCache();
        var cached = cache.lookup(key, definitions);
        if (cached.isPresent()) {
            return cached.get();
        }
        var source = Source.of(ScriptStacks.SNIPPET_NAME, key.text());
        var compiled = Compiler.compileSnippet(source, key.expected(), definitions, engine.compilerSettings());
        if (compiled.hasErrors()) {
            throw ApiAccess.factory().newCompilationException(source.name(), compiled.diagnostics());
        }
        cache.store(key, compiled);
        return compiled;
    }
}
