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
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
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

    /// Returns the compound value of `blockValue` taken apart.
    Expansion expandBlock(BoundExpression.BlockValue blockValue) {
        var block = blockValue.block();
        var value = block.value();
        if (block.statements().isEmpty() && value != null) {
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
            var condition = arm.condition();
            var head = lowerer.lowerExpression(condition.head());
            arms.add(new BoundIfArm(condition.withHead(head), lowerBranch(arm.block(), results)));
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
    /// scalars are the reads of `results`; or, when `statements` cannot complete normally, theirs alone.
    private static Expansion withResults(
            List<LocalVariable> results, List<BoundStatement> statements, boolean completes) {
        if (!completes) {
            return Expansion.never(statements);
        }
        var prelude = new ArrayList<BoundStatement>();
        var reads = new ArrayList<BoundExpression>();
        for (var result : results) {
            var span = result.declarationSpan();
            prelude.add(new BoundStatement.VariableDeclaration(result, neutralValueOf(result.type(), span), span));
            reads.add(new BoundExpression.LocalRead(result, span));
        }
        prelude.addAll(statements);
        return new Expansion(prelude, reads, true);
    }

    /// Lowers `block`, a branch of a compound value, into a statement block that ends with the assignment of its value
    /// into `results`, when its value is reached.
    private BoundBlock lowerBranch(BoundBlock block, List<LocalVariable> results) {
        var statements = new ArrayList<>(lowerer.lowerStatements(block.statements()));
        var value = block.value();
        if (value == null || !allComplete(block.statements())) {
            return new BoundBlock(statements, null, block.completesNormally(), block.span());
        }
        var places = new ArrayList<ScalarPlace>();
        for (var result : results) {
            places.add(new ScalarPlace.LocalPlace(result));
        }
        statements.addAll(expansion.assignWhole(places, value, value.span()));
        var completes = statements.isEmpty() || statements.getLast().completesNormally();
        return new BoundBlock(statements, null, completes, block.span());
    }

    /// Returns one hidden local per scalar of `type`, which the branches assign.
    private List<LocalVariable> resultLocals(Type type, SourceSpan span) {
        var locals = new ArrayList<LocalVariable>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            locals.add(new LocalVariable(RESULT_NAME, scalar.type(), LocalKind.HIDDEN, span));
        }
        return locals;
    }

    /// Returns the value a result local of type `type` holds until a branch assigns it: `0`, `0.0`, `false` or
    /// `null`.
    private static BoundExpression neutralValueOf(Type type, SourceSpan span) {
        if (type == BuiltinType.I32) {
            return new BoundExpression.IntegerLiteral(0, span);
        }
        if (type == BuiltinType.F32) {
            return new BoundExpression.FloatLiteral(0.0f, span);
        }
        if (type == BuiltinType.BOOL) {
            return new BoundExpression.BooleanLiteral(false, span);
        }
        return new BoundExpression.NullLiteral(span);
    }

    private static boolean allComplete(List<BoundStatement> statements) {
        for (var statement : statements) {
            if (!statement.completesNormally()) {
                return false;
            }
        }
        return true;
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
