package be.imgn.script.internal.vm;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import org.junit.jupiter.api.Test;

/// The engine's cache of compiled snippets (milestone 2 design 6.5): variants validated by signature, at most four per
/// key, and least-recently-used eviction of keys.
class EngineSnippetCacheTest {

    private static final SnippetKey X = new SnippetKey("x", ExpectedResult.ANY);

    @Test
    void aLookupFindsTheVariantWhoseDependenciesHaveTheirSignatures() {
        var cache = new EngineSnippetCache(8);
        var integerGlobals = globalsWithX(BuiltinType.I32, 1);
        var floatGlobals = globalsWithX(BuiltinType.F32, 1f);
        var integerVariant = compile(X, integerGlobals);
        var floatVariant = compile(X, floatGlobals);

        cache.store(X, integerVariant);
        cache.store(X, floatVariant);

        assertThat(cache.variantCount(X)).isEqualTo(2);
        assertThat(cache.lookup(X, integerGlobals.scope())).containsSame(integerVariant);
        assertThat(cache.lookup(X, floatGlobals.scope())).containsSame(floatVariant);
        assertThat(cache.lookup(X, globalsWithX(BuiltinType.STRING, "x").scope()))
                .isEmpty();
        assertThat(cache.lookup(new SnippetKey("x", ExpectedResult.of(BuiltinType.I32)), integerGlobals.scope()))
                .isEmpty();
    }

    @Test
    void aVariantWithTheSameDependenciesIsReplaced() {
        var cache = new EngineSnippetCache(8);
        var globals = globalsWithX(BuiltinType.I32, 1);
        var newer = compile(X, globals);

        cache.store(X, compile(X, globals));
        cache.store(X, newer);

        assertThat(cache.variantCount(X)).isEqualTo(1);
        assertThat(cache.lookup(X, globals.scope())).containsSame(newer);
    }

    @Test
    void aKeyKeepsAtMostFourVariantsAndReplacesTheOldestFirst() {
        var cache = new EngineSnippetCache(8);
        var oldest = new GlobalState();
        oldest.defineConstant("x", BuiltinType.I32, 0);
        cache.store(X, compile(X, oldest));
        for (var value = 1; value <= EngineSnippetCache.MAXIMUM_VARIANTS; value++) {
            var globals = new GlobalState();
            globals.defineConstant("x", BuiltinType.I32, value);
            cache.store(X, compile(X, globals));
        }

        assertThat(cache.variantCount(X)).isEqualTo(EngineSnippetCache.MAXIMUM_VARIANTS);
        assertThat(cache.lookup(X, oldest.scope())).isEmpty();
    }

    @Test
    void theLeastRecentlyUsedKeysAreDroppedBeyondTheCapacity() {
        var cache = new EngineSnippetCache(2);
        var globals = new GlobalState();
        var first = new SnippetKey("1", ExpectedResult.ANY);
        var second = new SnippetKey("2", ExpectedResult.ANY);
        var third = new SnippetKey("3", ExpectedResult.ANY);
        cache.store(first, compile(first, globals));
        cache.store(second, compile(second, globals));

        assertThat(cache.lookup(first, globals.scope())).isPresent();
        cache.store(third, compile(third, globals));

        assertThat(cache.keys()).containsExactly(first, third);
        assertThat(cache.lookup(second, globals.scope())).isEmpty();
    }

    private static GlobalState globalsWithX(BuiltinType type, Object value) {
        var globals = new GlobalState();
        globals.defineVariable("x", type, false, value);
        return globals;
    }

    private static CompilationResult compile(SnippetKey key, GlobalState globals) {
        var compiled = Compiler.compileSnippet(Source.of("<snippet>", key.text()), key.expected(), globals.scope());
        assertThat(compiled.hasErrors()).isFalse();
        return compiled;
    }
}
