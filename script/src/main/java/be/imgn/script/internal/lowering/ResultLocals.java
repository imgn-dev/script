package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.conditionAsElse;
import static be.imgn.script.internal.lowering.Completion.firstConditionThatCannotComplete;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.NeverType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Takes apart a block or an `if` whose value is compound (milestone 4 design 7.5, rule 7): it gets **result locals**,
/// hidden scalar locals declared with neutral values (`0`, `0.0`, `false`, `null`) before it, so that every path
/// into the join assigns them; each branch that completes normally ends with the assignment of its value into them,
/// and the node becomes a statement whose value is the result locals. A branch that cannot complete normally, such
/// as M1's placeholder `{ return q; q }`, assigns nothing. When no branch completes, the node gets no result locals and
/// becomes its statement form, so that no read of them follows it.
///
/// A block made of its value alone is that value, taken apart directly.
///
/// [MatchLowering] gives the arms of a `match` value, and the blocks of an `if let` value, result locals the same
/// way, through [#resultLocals] and [#lowerBranch], even when the value is a scalar: one local then, and none for
/// `()` and for a value that cannot complete normally.
final class ResultLocals {

    /// The name of the result locals; hidden variables are never shown, so it is only for reading lowered trees.
    private static final String RESULT_NAME = "result";

    private final ScalarExpansion expansion;
    private final Lowerer lowerer;
    private final Layouts layouts;

    ResultLocals(ScalarExpansion expansion, Lowerer lowerer, Layouts layouts) {
        this.expansion = expansion;
        this.lowerer = lowerer;
        this.layouts = layouts;
    }

    /// Returns the compound value of `blockValue` taken apart. A block holding only a value is that value,
    /// which takes the protection the operation holding the block decided for it.
    Expansion expandBlock(BoundExpression.BlockValue blockValue) {
        var block = blockValue.block();
        var value = block.value();
        if (block.statements().isEmpty() && value != null) {
            lowerer.collections().frames().moveMarks(blockValue, value);
            return expansion.expand(value);
        }
        var results = resultLocals(blockValue.type(), block.span());
        var lowered = lowerBranch(block, results);
        return withResults(results, List.of(new BoundStatement.BlockStatement(lowered)), lowered.completesNormally());
    }

    /// Returns the compound value of `ifValue` taken apart. A condition that cannot complete normally ends the `if`,
    /// as it does for an `if` of a scalar type.
    Expansion expandIf(BoundExpression.IfValue ifValue) {
        var span = ifValue.span();
        var results = resultLocals(ifValue.type(), span);
        List<BoundIfArm> arms = new ArrayList<>();
        for (var arm : ifValue.arms()) {
            arms.add(new BoundIfArm(lowerer.lowerCondition(arm.condition()), lowerBranch(arm.block(), results)));
        }
        var elseBlock = lowerBranch(ifValue.elseBlock(), results);
        var cut = firstConditionThatCannotComplete(arms);
        if (cut == 0) {
            var head = arms.getFirst().condition().head();
            return Expansion.never(List.of(asStatement(head, head.span())));
        }
        if (cut > 0) {
            elseBlock = conditionAsElse(arms.get(cut));
            arms = arms.subList(0, cut);
        }
        var completes = elseBlock.completesNormally() || anyCompletes(arms);
        var ifStatement = new BoundStatement.If(arms, elseBlock, completes, span);
        return withResults(results, List.of(ifStatement), completes);
    }

    /// Returns the expansion whose prelude declares `results` with neutral values and runs `statements`, and whose
    /// scalars are the reads of `results`; or, when `statements` cannot complete normally, theirs alone. The
    /// innermost frame owns the owned collections of `results`, which it releases unless their value moves out.
    Expansion withResults(List<LocalVariable> results, List<BoundStatement> statements, boolean completes) {
        if (!completes) {
            return Expansion.never(statements);
        }
        var prelude = new ArrayList<BoundStatement>();
        var reads = new ArrayList<BoundExpression>();
        for (var result : results) {
            var span = result.declarationSpan();
            if (result.kind() == LocalKind.OWNED) {
                lowerer.collections().frames().adopt(result);
            }
            prelude.add(new BoundStatement.VariableDeclaration(result, neutralValueOf(result.type(), span), span));
            reads.add(new BoundExpression.LocalRead(result, span));
        }
        prelude.addAll(statements);
        return new Expansion(prelude, reads, true);
    }

    /// Lowers `block`, a branch of a value, into a statement block that ends with the assignment of its value into
    /// `results`, when its value is reached.
    BoundBlock lowerBranch(BoundBlock block, List<LocalVariable> results) {
        return lowerBranch(block, results, List.of());
    }

    /// Lowers `block`, the body of an arm whose pattern binds `bindings`, as [#lowerBranch(BoundBlock, List)] does.
    BoundBlock lowerBranch(BoundBlock block, List<LocalVariable> results, List<LocalVariable> bindings) {
        var value = block.value();
        var body = lowerer.lowerBody(block.statements(), value, bindings);
        var statements = new ArrayList<>(body.statements());
        if (value != null && Completion.endsNormally(statements)) {
            var frames = lowerer.collections().frames();
            var frame = frames.open(value.span());
            statements.addAll(frames.closeStatements(frame, assignValue(value, results)));
            if (Completion.endsNormally(statements)) {
                statements.addAll(lowerer.releasesAfterValue(body, block.span()));
            }
        }
        var completes = block.completesNormally() && Completion.endsNormally(statements);
        return new BoundBlock(statements, null, completes, block.span());
    }

    /// Returns the statements that assign `value` to `results`: a whole-value assignment of a compound value, the
    /// assignment of a scalar one, or, without result locals or for a value that cannot complete normally, the
    /// statement that evaluates it.
    private List<BoundStatement> assignValue(BoundExpression value, List<LocalVariable> results) {
        var span = value.span();
        if (Layouts.isCompound(value.type())) {
            var places = new ArrayList<ScalarPlace>();
            for (var result : results) {
                places.add(new ScalarPlace.LocalPlace(result));
            }
            return expansion.initialiseWhole(places, value, span);
        }
        if (value.type() instanceof CountedType && !results.isEmpty()) {
            return lowerer.collections().assignOwned(value, results.getFirst());
        }
        var lowered = lowerer.lowerExpression(value);
        if (results.isEmpty() || !Completion.completes(lowered)) {
            return List.of(asStatement(lowered, span));
        }
        return List.of(new BoundStatement.Assignment(results.getFirst(), lowered, span));
    }

    /// Returns one hidden local per scalar of `type`, which the branches assign: one for a scalar type, none for
    /// `()` and `never`.
    List<LocalVariable> resultLocals(Type type, SourceSpan span) {
        var locals = new ArrayList<LocalVariable>();
        if (!Layouts.isCompound(type)) {
            if (type != BuiltinType.UNIT && type != NeverType.NEVER) {
                // A counted result holds the owned value its branches move in (milestone 5 design 2.6).
                var kind = type instanceof CountedType ? LocalKind.OWNED : LocalKind.HIDDEN;
                locals.add(new LocalVariable(RESULT_NAME, type, kind, span));
            }
            return locals;
        }
        for (var scalar : layouts.layoutOf(type).scalars()) {
            var kind = scalar.type() instanceof CountedType ? LocalKind.OWNED : LocalKind.HIDDEN;
            locals.add(new LocalVariable(RESULT_NAME, scalar.type(), kind, span));
        }
        return locals;
    }

    /// Returns the value a result local of type `type` holds until a branch assigns it: `0`, `0.0`, `false` or
    /// `null`.
    static BoundExpression neutralValueOf(Type type, SourceSpan span) {
        return switch (type) {
            case BuiltinType.I32 -> new BoundExpression.IntegerLiteral(0, span);
            case BuiltinType.F32 -> new BoundExpression.FloatLiteral(0.0f, span);
            case BuiltinType.I64 -> new BoundExpression.LongLiteral(0L, span);
            case BuiltinType.BOOL -> new BoundExpression.BooleanLiteral(false, span);
            default -> new BoundExpression.NullLiteral(span);
        };
    }

    private static boolean anyCompletes(List<BoundIfArm> arms) {
        for (var arm : arms) {
            if (arm.block().completesNormally()) {
                return true;
            }
        }
        return false;
    }
}
