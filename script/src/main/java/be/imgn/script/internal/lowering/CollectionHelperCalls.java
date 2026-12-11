package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.orNever;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionForms;
import be.imgn.script.internal.semantics.CollectionType;
import java.util.List;

/// Lowers `==`, `!=` and the text form of collections (milestone 5 design 1.6, 2.6) into calls of the unit's helpers
/// `$equals$n` and `$text$n` ([BoundExpression.HelperCall]), each an operation under R3 in a frame of its own: its
/// owned operands are released once it returns (R4), and a borrowed operand is protected when a later operand may
/// change it or, for a text form whose elements have a script `toString`, when the helper may (design 5.3).
final class CollectionHelperCalls {

    private final Lowerer lowerer;
    private final OwnershipFrames frames;

    CollectionHelperCalls(Lowerer lowerer, OwnershipFrames frames) {
        this.lowerer = lowerer;
        this.frames = frames;
    }

    /// Lowers `left == right`, or `left != right`, on two collections of one type: the call of its `$equals$n`.
    BoundExpression equality(BoundExpression.CompoundEquality equality) {
        var span = equality.span();
        var type = (CollectionType) equality.left().type();
        var frame = frames.openOperation(List.of(equality.left(), equality.right()), false, span);
        var left = lowerer.lowerExpression(equality.left());
        var right = lowerer.lowerExpression(equality.right());
        BoundExpression result =
                new BoundExpression.HelperCall(CollectionHelper.EQUALS, type, List.of(left, right), span);
        if (equality.negated()) {
            result = new BoundExpression.Unary(BoundUnaryOperator.BOOL_NOT, result, BuiltinType.BOOL, span, span);
        }
        return frames.close(frame, orNever(result, List.of(left, right)));
    }

    /// Lowers the text form of a collection: the call of its `$text$n`, which runs script code when an element's
    /// text is its type's `toString`.
    BoundExpression text(BoundExpression.CollectionText text) {
        var span = text.span();
        var type = text.collectionType();
        var runsScriptCode = CollectionForms.textRunsScriptCode(type);
        var frame = frames.openOperation(List.of(text.collection()), runsScriptCode, span);
        var collection = lowerer.lowerExpression(text.collection());
        var call = new BoundExpression.HelperCall(CollectionHelper.TEXT, type, List.of(collection), span);
        return frames.close(frame, orNever(call, List.of(collection)));
    }
}
