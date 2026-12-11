package be.imgn.script.internal.semantics;

import be.imgn.script.internal.semantics.LambdaSymbol.Capture;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The captures of one lambda being bound (milestone 6 design 1.3): each local of an enclosing body that its body
/// mentions, captured at its first mention, in the order of first mentions, which is the order of the capture
/// layout. The scope of the lambda's parameters holds it, so that a name found beyond that scope is captured.
final class LambdaCaptures {

    private final LambdaSymbol lambda;

    /// The captures by the local they capture, in the order of their first mention.
    private final Map<LocalVariable, Capture> captures = new LinkedHashMap<>();

    LambdaCaptures(LambdaSymbol lambda) {
        this.lambda = lambda;
    }

    LambdaSymbol lambda() {
        return lambda;
    }

    /// Returns the capture of `source`, a local of the enclosing body mentioned at `mention`: the one made at
    /// its first mention, or a new one.
    LocalVariable capture(LocalVariable source, SourceSpan mention) {
        var known = captures.get(source);
        if (known != null) {
            return known.variable();
        }
        var variable = new LocalVariable(source.name(), source.type(), LocalKind.CAPTURE, mention);
        captures.put(source, new Capture(variable, source, mention));
        return variable;
    }

    /// Returns the captures, in the order of their first mention.
    List<Capture> captures() {
        return new ArrayList<>(captures.values());
    }
}
