package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// `fn name(parameters) -> type { body }`, possibly preceded by `export` (design 4).
///
/// A declaration whose header could not be parsed after its name, or whose body was nested too deeply to parse, is
/// kept with `broken` set, so that its name is still declared and its calls report nothing more.
///
/// @param exported whether `export` precedes it
/// @param returnType the declared return type, or `null` for a function that returns no value
/// @param broken whether the parameters or the return type had a syntax error, or the body was abandoned (then empty)
public record FunctionDeclaration(
        boolean exported,
        String name,
        SourceSpan nameSpan,
        List<Parameter> parameters,
        @Nullable TypeSyntax returnType,
        Block body,
        boolean broken,
        SourceSpan span)
        implements TopLevelItem {

    public FunctionDeclaration {
        parameters = List.copyOf(parameters);
    }

    /// Returns this declaration, broken and with an empty body: what is kept of a function whose body was abandoned.
    public FunctionDeclaration abandoned() {
        var emptyBody =
                new Block(List.of(), null, SourceSpan.emptyAt(body.span().start()));
        return new FunctionDeclaration(exported, name, nameSpan, parameters, returnType, emptyBody, true, span);
    }

    /// A parameter: a name and its type.
    public record Parameter(String name, SourceSpan nameSpan, TypeSyntax type) {}
}
