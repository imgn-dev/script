package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// `fn name(parameters) -> type { body }`, possibly preceded by `export` (design 4), or a coroutine function,
/// `coroutine fn ...` (milestone 10 design 2.1).
///
/// A declaration whose header could not be parsed after its name, or whose body was nested too deeply to parse, is
/// kept with `broken` set, so that its name is still declared and its calls report nothing more.
///
/// @param exported whether `export` precedes it
/// @param published whether `export global` precedes it, which publishes it into the global scope (milestone 6
///     design 7.2); a published function is exported too
/// @param coroutine whether `coroutine` precedes `fn`: a coroutine function, which only `start` runs
/// @param returnType the declared return type, or `null` for a function that returns no value
/// @param broken whether the parameters or the return type had a syntax error, or the body was abandoned (then empty)
public record FunctionDeclaration(
        boolean exported,
        boolean published,
        boolean coroutine,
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
        return new FunctionDeclaration(
                exported, published, coroutine, name, nameSpan, parameters, returnType, emptyBody, true, span);
    }

    /// A parameter: a name and its type, or `self`, which has no type written (milestone 4 design 1.5).
    ///
    /// @param type the type, or `null` for `self`
    public record Parameter(
            String name, SourceSpan nameSpan, @Nullable TypeSyntax type) {

        /// The name of the parameter that receives the value a method is called on.
        public static final String SELF = "self";

        /// Returns whether this is `self`.
        public boolean isSelf() {
            return type == null;
        }
    }
}
