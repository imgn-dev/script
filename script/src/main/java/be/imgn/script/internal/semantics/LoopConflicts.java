package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.FieldPlace.PlaceRoot;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Reports the changes that the body of a loop without `var` makes to the collection it iterates (W0007, milestone 5
/// design 3.1 rule 7): the loop iterates the value its collection had when it began, so such a change copies the
/// whole collection, and an index the loop gives may no longer name the element it named.
///
/// The loop's collection is a place when it is a variable, then fields and elements, at any depth. A change is one
/// that R3 counts (design 2.3): an assignment or a compound assignment, a store into a field or an element, or a
/// changing method, made by the body's own statements, not by the functions they call. It conflicts with the loop
/// when its target names the same root, and, along the steps both paths have, the same fields and the same indices:
/// two indices are the same when they are the same literal or reads of the same immutable local. So a change of the
/// loop's place, of a place on its path (`squads` for `squads[i].members`) or inside it (`list[0].hp` for `list`) is
/// reported; any other change is not, whatever indices it takes at run time.
final class LoopConflicts {

    private LoopConflicts() {}

    /// Reports, in `context`, each change that `body`, the body of a loop without `var` over `collection`, makes to
    /// the collection.
    static void report(BoundExpression collection, BoundBlock body, BindingContext context) {
        var place = placeOf(collection);
        if (place == null) {
            return;
        }
        var walker = new BoundTreeWalker(
                statement -> check(place, changeOf(statement), collection, context),
                expression -> check(place, changeOf(expression), collection, context));
        walker.walk(new BoundStatement.BlockStatement(body));
    }

    private static void check(
            Path loopPlace, @Nullable Change change, BoundExpression collection, BindingContext context) {
        if (change == null || !overlaps(loopPlace, change.target())) {
            return;
        }
        context.reportOnce(
                DiagnosticCode.SNAPSHOT_LOOP_CHANGED,
                change.span(),
                context.sourceText(collection.span()),
                describe(change.target(), context));
    }

    /// Returns the place `expression` reads, or `null` if it reads none: a variable, then fields and elements.
    private static @Nullable Path placeOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.LocalRead read -> new Path(new PlaceRoot.LocalRoot(read.variable()), List.of());
            case BoundExpression.ModuleVariableRead read ->
                new Path(new PlaceRoot.ModuleVariableRoot(read.variable()), List.of());
            case BoundExpression.FieldRead read ->
                extended(placeOf(read.target()), new PlaceStep.FieldStep(read.field()));
            case BoundExpression.ElementRead read
            when read.collection().type() instanceof CollectionType type ->
                extended(placeOf(read.collection()), new PlaceStep.ElementStep(type, read.index()));
            default -> null;
        };
    }

    private static @Nullable Path extended(@Nullable Path path, PlaceStep step) {
        if (path == null) {
            return null;
        }
        var steps = new ArrayList<>(path.steps());
        steps.add(step);
        return new Path(path.root(), steps);
    }

    /// Returns the change `statement` makes, or `null` if it changes no place.
    private static @Nullable Change changeOf(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Assignment assignment -> localChange(assignment.variable(), assignment.span());
            case BoundStatement.CompoundAssignment assignment -> localChange(assignment.variable(), assignment.span());
            case BoundStatement.ModuleVariableAssignment assignment ->
                rootChange(new PlaceRoot.ModuleVariableRoot(assignment.variable()), assignment.span());
            case BoundStatement.ModuleVariableCompoundAssignment assignment ->
                rootChange(new PlaceRoot.ModuleVariableRoot(assignment.variable()), assignment.span());
            case BoundStatement.FieldStore store -> fieldChange(store.place(), store.span());
            case BoundStatement.ElementStore store ->
                new Change(new Path(store.place().root(), store.place().steps()), store.span());
            default -> null;
        };
    }

    /// Returns the change `expression` makes, or `null` if it is no changing method.
    private static @Nullable Change changeOf(BoundExpression expression) {
        if (expression instanceof BoundExpression.CollectionChange change) {
            return new Change(new Path(change.place().root(), change.place().steps()), change.span());
        }
        return null;
    }

    private static Change localChange(LocalVariable variable, SourceSpan span) {
        return rootChange(new PlaceRoot.LocalRoot(variable), span);
    }

    private static Change rootChange(PlaceRoot root, SourceSpan span) {
        return new Change(new Path(root, List.of()), span);
    }

    private static Change fieldChange(FieldPlace place, SourceSpan span) {
        var steps = new ArrayList<PlaceStep>();
        for (var field : place.path()) {
            steps.add(new PlaceStep.FieldStep(field));
        }
        return new Change(new Path(place.root(), steps), span);
    }

    /// Returns whether `target` is `loopPlace`, on its path or inside it: the same root, and the same steps as far as
    /// both go.
    private static boolean overlaps(Path loopPlace, Path target) {
        if (!loopPlace.root().equals(target.root())) {
            return false;
        }
        var common = Math.min(loopPlace.steps().size(), target.steps().size());
        for (var index = 0; index < common; index++) {
            if (!sameStep(loopPlace.steps().get(index), target.steps().get(index))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameStep(PlaceStep first, PlaceStep second) {
        return switch (first) {
            case PlaceStep.FieldStep(var field) ->
                second instanceof PlaceStep.FieldStep(var other) && field.equals(other);
            case PlaceStep.ElementStep(var _, var index) ->
                second instanceof PlaceStep.ElementStep(var _, var other) && sameIndex(index, other);
        };
    }

    /// Returns whether two indices are the same at compile time: the same integer literal, or reads of the same
    /// immutable local.
    private static boolean sameIndex(BoundExpression first, BoundExpression second) {
        if (first instanceof BoundExpression.IntegerLiteral(var value, var _)) {
            return second instanceof BoundExpression.IntegerLiteral(var other, var _) && value == other;
        }
        return first instanceof BoundExpression.LocalRead(var variable, var _)
                && second instanceof BoundExpression.LocalRead(var other, var _)
                && variable == other
                && variable.kind() != LocalKind.VAR;
    }

    /// Returns how the warning names `target`: its root, then each field, and each index as written.
    private static String describe(Path target, BindingContext context) {
        var text = new StringBuilder(rootName(target.root()));
        for (var step : target.steps()) {
            switch (step) {
                case PlaceStep.FieldStep(var field) -> text.append('.').append(field.name());
                case PlaceStep.ElementStep(var _, var index) ->
                    text.append('[').append(context.sourceText(index.span())).append(']');
            }
        }
        return text.toString();
    }

    private static String rootName(PlaceRoot root) {
        return switch (root) {
            case PlaceRoot.LocalRoot(var variable) -> variable.name();
            case PlaceRoot.ModuleVariableRoot(var variable) -> variable.name();
            case PlaceRoot.GlobalVariableRoot(var path, var _) -> path;
        };
    }

    /// A place: its root variable, then the fields and elements from it.
    private record Path(PlaceRoot root, List<PlaceStep> steps) {

        Path {
            steps = List.copyOf(steps);
        }
    }

    /// A change the body makes to the place `target`, written at `span`.
    private record Change(Path target, SourceSpan span) {}
}
