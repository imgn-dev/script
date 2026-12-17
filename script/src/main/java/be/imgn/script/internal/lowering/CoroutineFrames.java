package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.semantics.CoroutineFrameLayout.FrameRole;
import be.imgn.script.internal.semantics.CoroutineFrameLayout.FrameState;
import be.imgn.script.internal.semantics.CoroutineFrameLayout.FrameVariable;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.LocalVariable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// The frame variables of the coroutine function whose body the [Lowerer] lowers (milestone 10 design 4.2): a stack
/// of the variables live in the blocks around the statement being lowered, the parameters at its bottom, from which
/// each `wait` takes its live set and its state index, from 1 in source order.
///
/// A variable is live from its declaration to the end of its block, unless R5 releases it first
/// ([#release(LocalVariable)]): a released counted local, whose JVM local is `null`, is never spilled. The
/// parameters are never released before the body's end. Besides the named variables, the hidden variables of
/// the statements around a `wait` that live across their bodies are frame variables too: a range `for`'s end, a
/// suspending
/// collection loop's held collection and counter, and the snapshots of a direct lambda's captures, which its
/// lowering declares here.
///
/// The frame variables are the parameters, then every variable of a live set, each in the order it is first met.
final class CoroutineFrames {

    /// The prefix of the frame name of a hidden variable, which no script variable's name starts with.
    private static final String HIDDEN_PREFIX = "$";

    /// What separates a hidden variable's name from the ordinal of its loop in its frame name.
    private static final String ORDINAL_SEPARATOR = "#";

    private final Layouts layouts;

    /// Whether the borrow checker asserts at each suspension that nothing of the call is on the pin stack.
    private final boolean checksPins;

    /// The scalar locals of a variable of a compound type.
    private final Function<LocalVariable, List<LocalVariable>> scalarsOf;

    /// The frame variables live in the blocks being lowered, innermost last, each in declaration order.
    private final ArrayDeque<List<FrameVariable>> scopes = new ArrayDeque<>();

    private final List<FrameVariable> variables = new ArrayList<>();

    /// The position of each of [#variables] in it, by variable; looked up only.
    private final IdentityHashMap<FrameVariable, Integer> positions = new IdentityHashMap<>();

    private final List<FrameState> states = new ArrayList<>();

    /// The number of hidden-variable groups declared so far, the ordinal of the next one's names.
    private int nextOrdinal = 1;

    /// Creates the frame variables of a coroutine function whose parameters, before scalarisation, are
    /// `parameters`, whose scalars `layouts` lays out and `scalarsOf` gives for a variable of a compound type, with
    /// the borrow checker's assertion at each suspension when `checksPins`.
    CoroutineFrames(
            List<LocalVariable> parameters,
            Layouts layouts,
            Function<LocalVariable, List<LocalVariable>> scalarsOf,
            boolean checksPins) {
        this.layouts = layouts;
        this.checksPins = checksPins;
        this.scalarsOf = scalarsOf;
        scopes.addLast(new ArrayList<>());
        for (var parameter : parameters) {
            declare(parameter);
        }
        for (var parameter : scopes.getLast()) {
            add(parameter);
        }
    }

    /// Returns whether `body`, a bound block of a coroutine's body, holds a `wait` at any depth: a loop with that
    /// body suspends (design 4.4).
    static boolean suspends(BoundBlock body) {
        var found = new boolean[1];
        new BoundTreeWalker(
                        statement -> {
                            if (statement instanceof BoundStatement.Wait) {
                                found[0] = true;
                            }
                        },
                        _ -> {})
                .walk(new BoundStatement.BlockStatement(body));
        return found[0];
    }

    /// Starts a block: the variables declared from now on go out of scope at its end.
    void enterBlock() {
        scopes.addLast(new ArrayList<>());
    }

    void exitBlock() {
        scopes.removeLast();
    }

    /// Returns the ordinal of a new statement whose hidden variables are declared next, which their frame names
    /// carry so that each is unique.
    int nextOrdinal() {
        return nextOrdinal++;
    }

    /// Records that `variable`, a named variable, is declared in the current block. A variable without scalars, of
    /// the unit type, is no frame variable.
    void declare(LocalVariable variable) {
        declare(variable, FrameRole.PLAIN, null);
    }

    /// Records that `variable`, a named variable, is declared in the current block with the role `role` and, for a
    /// loop's counter, the held collection `held`.
    void declare(LocalVariable variable, FrameRole role, @Nullable LocalVariable held) {
        declareNamed(variable, variable.name(), role, held);
    }

    /// Records that `variable`, a hidden variable of the statement of ordinal `ordinal`, is declared in the
    /// current block with the role `role` and, for a loop's counter, the held collection `held`.
    void declareHidden(LocalVariable variable, int ordinal, FrameRole role, @Nullable LocalVariable held) {
        declareNamed(variable, HIDDEN_PREFIX + variable.name() + ORDINAL_SEPARATOR + ordinal, role, held);
    }

    private void declareNamed(LocalVariable variable, String name, FrameRole role, @Nullable LocalVariable held) {
        if (layouts.layoutOf(variable.type()).scalarCount() == 0) {
            return;
        }
        var scalars = Layouts.isCompound(variable.type()) ? scalarsOf.apply(variable) : List.of(variable);
        scopes.getLast().add(new FrameVariable(name, variable, scalars, role, held));
    }

    /// Records that R5 released `variable` (milestone 5 design 2.3): it is no longer live.
    void release(LocalVariable variable) {
        for (var scope : scopes.reversed()) {
            for (var index = scope.size() - 1; index >= 0; index--) {
                if (scope.get(index).variable() == variable) {
                    scope.remove(index);
                    return;
                }
            }
        }
    }

    /// Returns the suspension `wait` becomes, its operand lowered to `operand`: the next state index, and the
    /// variables live here as its live set, in frame order; `line` is the source line of `wait`, which its state
    /// keeps for inspection.
    BoundStatement.Suspend suspend(BoundStatement.Wait wait, @Nullable BoundExpression operand, int line) {
        var liveSet = new ArrayList<FrameVariable>();
        for (var scope : scopes) {
            for (var variable : scope) {
                add(variable);
                liveSet.add(variable);
            }
        }
        liveSet.sort(Comparator.comparingInt(positions::get));
        var callee =
                wait.form() == BoundStatement.WaitForm.CALL && wait.operand() instanceof BoundExpression.Start start
                        ? start.function()
                        : null;
        states.add(new FrameState(wait.form(), callee, liveSet, line, wait.until()));
        return new BoundStatement.Suspend(states.size(), liveSet, wait.form(), operand, checksPins, wait.span());
    }

    /// Returns the frame of the coroutine, once its whole body is lowered, without its fingerprint.
    CoroutineFrameLayout layout() {
        var intNames = new ArrayList<String>();
        var floatNames = new ArrayList<String>();
        var longNames = new ArrayList<String>();
        var referenceNames = new ArrayList<String>();
        var counted = new ArrayList<Integer>();
        for (var variable : variables) {
            var layoutScalars = layouts.layoutOf(variable.variable().type()).scalars();
            for (var position = 0; position < layoutScalars.size(); position++) {
                var scalar = layoutScalars.get(position);
                var name = scalarNameOf(variable, position);
                switch (scalar.kind()) {
                    case INT -> intNames.add(name);
                    case FLOAT -> floatNames.add(name);
                    case LONG -> longNames.add(name);
                    default -> {
                        if (scalar.type() instanceof CountedType) {
                            counted.add(referenceNames.size());
                        }
                        referenceNames.add(name);
                    }
                }
            }
        }
        var shape = new CaptureShape(intNames, floatNames, longNames, referenceNames, counted);
        return new CoroutineFrameLayout(variables, states, shape, 0);
    }

    /// Returns the name of the scalar at `position` of `variable` in the frame's layout: a named variable's scalar
    /// local's name (`position$x`), a hidden variable's frame name.
    private static String scalarNameOf(FrameVariable variable, int position) {
        var scalars = variable.scalars();
        return variable.variable().isHidden() || (scalars.size() == 1 && scalars.getFirst() == variable.variable())
                ? variable.name()
                : scalars.get(position).name();
    }

    private void add(FrameVariable variable) {
        if (positions.putIfAbsent(variable, variables.size()) == null) {
            variables.add(variable);
        }
    }
}
