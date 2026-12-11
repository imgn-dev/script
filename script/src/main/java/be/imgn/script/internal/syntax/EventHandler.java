package be.imgn.script.internal.syntax;

import be.imgn.script.internal.syntax.Expression.LambdaParameter;
import java.util.List;

/// `on path(parameters) { body }`, a declared handler of the engine's event `path` (milestone 6 design 9.2):
/// its parameters are written as a lambda's, each with an optional type.
///
/// A handler whose header could not be parsed after its path is kept with `broken` set and its parameters as
/// far as they were parsed, so that its body is still checked.
///
/// @param path the event's path, its segments joined by `.`, without `events.`
/// @param pathSpan the span of the path
/// @param broken whether the parameters had a syntax error
public record EventHandler(
        String path, SourceSpan pathSpan, List<LambdaParameter> parameters, Block body, boolean broken, SourceSpan span)
        implements TopLevelItem {

    public EventHandler {
        parameters = List.copyOf(parameters);
    }
}
