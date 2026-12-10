package be.imgn.script.internal.patterns;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The results of the pattern analysis of a module or snippet, by bound node: each
/// [be.imgn.script.internal.semantics.BoundExpression.MatchValue],
/// [be.imgn.script.internal.semantics.BoundStatement.MatchStatement], and condition of an `if let`
/// ([be.imgn.script.internal.semantics.BoundCondition.PatternMatch], `NonNullMatch` or `ResultMatch`). Nodes are
/// told apart by identity, not by `equals`: two equal records written at different places are different matches.
public final class PatternResults {

    private final IdentityHashMap<Object, PatternResult> results = new IdentityHashMap<>();
    private final List<Object> nodes = new ArrayList<>();

    PatternResults() {}

    /// Records the result of `node`.
    void put(Object node, PatternResult result) {
        if (results.put(node, result) == null) {
            nodes.add(node);
        }
    }

    /// Returns the result of `node`, a bound `match` or `if let` condition, or `null` if it has none.
    public @Nullable PatternResult get(Object node) {
        return results.get(node);
    }

    /// Returns the nodes that have a result, in the order they were analysed: the order of their source offsets.
    public List<Object> nodes() {
        return List.copyOf(nodes);
    }
}
