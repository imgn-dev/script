package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.vm.GlobalScope;
import org.jspecify.annotations.Nullable;

/// The compilation of a module's source: its result, and what its analysis is built from when a host asks for it
/// (design 3.8), so that the source is parsed once.
///
/// @param result what compiling it produced
/// @param source the source
/// @param moduleName the module's name
/// @param parsed the source lexed and parsed, or `null` for a source of a batch that was not compiled, whose
///     imports form a cycle
/// @param globals the definitions it was compiled against, which never change
/// @param settings the settings it was compiled with
public record ModuleCompilation(
        CompilationResult result,
        Source source,
        String moduleName,
        @Nullable ParsedModule parsed,
        GlobalScope globals,
        CompilerSettings settings) {

    /// Returns the analysis of the source, the one [Compiler#analyze] gives against the same definitions: its
    /// syntax tree checked again, with the symbols of its names recorded, since compiling records none; nothing is
    /// lowered or generated, and the diagnostics are the result's.
    ///
    /// @throws IllegalStateException if the source was not compiled
    public Analysis analysis() {
        var compiled = parsed;
        if (compiled == null) {
            throw new IllegalStateException("'" + source.name() + "' was not compiled");
        }
        return Compiler.analysisOf(compiled, moduleName, globals, settings, result.diagnostics());
    }
}
