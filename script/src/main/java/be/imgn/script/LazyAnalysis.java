package be.imgn.script;

import be.imgn.script.internal.compiler.ModuleCompilation;
import org.jspecify.annotations.Nullable;

/// The [SourceAnalysis] of a compiled source, built the first time it is asked for, from what compiling it kept
/// (design 3.8): the source is not parsed again.
final class LazyAnalysis {

    private final ModuleCompilation compilation;
    private @Nullable SourceAnalysis analysis;

    LazyAnalysis(ModuleCompilation compilation) {
        this.compilation = compilation;
    }

    synchronized SourceAnalysis get() {
        var built = analysis;
        if (built == null) {
            built = new SourceAnalysis(compilation.source(), compilation.analysis());
            analysis = built;
        }
        return built;
    }
}
