package be.imgn.script.internal.patterns;

import be.imgn.script.internal.semantics.BoundPattern;
import java.util.List;

/// What a pattern is at the head of a column, as the usefulness algorithm sees it ([PatternHeads]).
sealed interface Head {

    /// A pattern that matches every value of the column, `null` included.
    record Wildcard() implements Head {}

    /// Alternatives, which the algorithm splits into one row each when they reach the head.
    record Alternatives(List<BoundPattern> alternatives) implements Head {}

    /// A constructor with the patterns of its arguments, in order.
    record Constructed(Constructor constructor, List<BoundPattern> arguments) implements Head {}
}
