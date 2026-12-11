package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.FieldPlace.PlaceRoot;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Reports the conflicts that the body of a collection loop, its own statements and not the functions they call
/// nor the bodies of the lambdas written in it, inlined ones included (milestone 6 design 4.2 rule 3), makes with
/// the collection it iterates (milestone 5 design 3.1 rule 7, 2.6):
///
/// - **W0007**, in the body of a loop without `var`, for each change of the collection: the loop iterates the value
///   its collection had when it began, so such a change copies the whole collection, and an index the loop gives may
///   no longer name the element it named;
/// - **E0285**, in the body of a `for var` loop, for each assignment or changing method whose target is the loop's
///   place or on its path: it would replace a pinned collection, change its length or reorder it (a sort), which
///   always traps;
/// - **E0289**, in the body of a `for var` loop, for each operation in which an operand reads a collection on the
///   loop's whole path and a later operand writes through the loop's alias: the collection is lent to the
///   operation, and an alias write is a plain store that no loan sees. The whole path of a loop whose place is
///   rooted at an enclosing `for var`'s alias runs through that loop's whole path, at any depth; a `match`'s
///   operands are its scrutinee, then its guards; a block holding only a value reads what the value reads.
///
/// The loop's collection is a place when it is a variable, then fields and elements, at any depth. A change is one
/// that R3 counts (design 2.3): an assignment or a compound assignment, a store into a field or an element, a
/// changing method, or a `for var` loop. Its target names a place on the loop's path, or the loop's place itself,
/// when it names the same root and the same fields, and each of its indices or map keys is the same as the loop's:
/// the same integer or string literal or a read of the same immutable local. So any other target is checked at run
/// time, whatever indices it takes then. W0007 also reports a target inside the loop's place (`list[0].hp` for
/// `list`), and a map insertion `m[k] = v` is one. E0289 compares the indices and keys of the read and of the path as
/// possibly equal: only two different integer literals, or two different string literals, differ.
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

    /// Reports, in `context`, each assignment and changing method of `body`, the body of a `for var` loop over
    /// `place` whose alias is `alias` (or `null` for `_`), whose target is on the loop's path (E0285), and each
    /// operation in it that reads a collection on the loop's whole path before an operand that writes through
    /// the alias (E0289).
    static void reportForVar(
            ElementPlace place, @Nullable LocalVariable alias, BoundBlock body, BindingContext context) {
        var loopPlace = new Path(place.root(), place.steps());
        var fullPlace = expanded(loopPlace, context);
        var walker = new BoundTreeWalker(
                statement -> checkForVar(loopPlace, fullPlace, alias, statement, context),
                expression -> checkForVar(loopPlace, fullPlace, alias, expression, context));
        walker.walk(new BoundStatement.BlockStatement(body));
    }

    /// Checks `statement`, in the body of a `for var` loop over `loopPlace`, whose whole path is `fullPlace`:
    /// E0285 for an assignment on the path, E0289 for a `match` whose guard writes through `alias` after its
    /// scrutinee.
    private static void checkForVar(
            Path loopPlace,
            Path fullPlace,
            @Nullable LocalVariable alias,
            BoundStatement statement,
            BindingContext context) {
        var change = changeOf(statement);
        if (change != null && !(statement instanceof BoundStatement.CollectionFor)) {
            reportIfOnPath(loopPlace, change, "assign", context);
        }
        if (alias != null && context.aliasWriteCheck() && statement instanceof BoundStatement.MatchStatement match) {
            checkOperands(fullPlace, alias, matchOperands(match.scrutinee(), match.arms()), context);
        }
    }

    /// Checks `expression`, in the body of a `for var` loop over `loopPlace`, whose whole path is `fullPlace`:
    /// E0285 for a changing method on the path, E0289 for an operation whose operand writes through `alias`
    /// after an earlier one read a collection on the whole path.
    private static void checkForVar(
            Path loopPlace,
            Path fullPlace,
            @Nullable LocalVariable alias,
            BoundExpression expression,
            BindingContext context) {
        var change = changeOf(expression);
        if (change != null) {
            var reorders =
                    ((BoundExpression.CollectionChange) expression).member().reorders();
            reportIfOnPath(loopPlace, change, reorders ? "reorder" : "change the length of", context);
        }
        if (alias != null && context.aliasWriteCheck()) {
            checkOperands(fullPlace, alias, operandsOf(expression, context.inSnippet()), context);
        }
    }

    /// Reports E0285 for `change` if its target is `loopPlace` or on its path: `cannot <verb> '<target>'`.
    private static void reportIfOnPath(Path loopPlace, Change change, String verb, BindingContext context) {
        var target = change.target();
        if (target.steps().size() <= loopPlace.steps().size() && overlaps(loopPlace, target)) {
            context.reportOnce(DiagnosticCode.CHANGED_DURING_FOR_VAR, change.span(), verb, describe(target, context));
        }
    }

    /// Reports E0289 if one of `operands`, in evaluation order, reads a collection on `fullPlace`, the whole
    /// path of the loop of `alias`, and a later one writes through `alias`. A read rooted at an alias is
    /// compared through the whole path of that alias's element ([#expanded(Path, BindingContext)]).
    private static void checkOperands(
            Path fullPlace, LocalVariable alias, List<BoundExpression> operands, BindingContext context) {
        for (var index = 0; index < operands.size(); index++) {
            var read = placeOf(operands.get(index));
            if (read == null || !possiblyOnPath(fullPlace, expanded(read, context))) {
                continue;
            }
            for (var later : operands.subList(index + 1, operands.size())) {
                var write = aliasWriteIn(later, alias);
                if (write != null) {
                    context.reportOnce(
                            DiagnosticCode.ALIAS_WRITTEN_AFTER_READ, write, alias.name(), describe(read, context));
                    return;
                }
            }
        }
    }

    /// Returns the operands of `expression`, in evaluation order: those of a call, a construction, a collection
    /// expression, a binary operation or an interpolation, and a `match`'s scrutinee then its guards; none for
    /// any other expression. A lambda that will be scoped stands for its captures, which are operand reads of
    /// its call (milestone 6 design F11 rule 3), outside a snippet (`inSnippet`); so does one that will be inlined
    /// into the member it is passed to (design 4.2).
    private static List<BoundExpression> operandsOf(BoundExpression expression, boolean inSnippet) {
        return switch (expression) {
            case BoundExpression.MatchValue match -> matchOperands(match.scrutinee(), match.arms());
            case BoundExpression.Invocation invocation -> LambdaForms.withFutureScopedCaptures(invocation, inSnippet);
            case BoundExpression.Compound compound -> Operands.of(compound);
            case BoundExpression.CollectionExpression collection -> LambdaForms.withFutureInlinedCaptures(collection);
            case BoundExpression.Binary binary -> List.of(binary.left(), binary.right());
            case BoundExpression.Interpolation interpolation -> interpolation.parts();
            default -> List.of();
        };
    }

    /// Returns the scrutinee of a `match`, then the guards of its `arms`: the scrutinee is protected until an
    /// arm is chosen, so the guards are the later code of its operation (design 2.6).
    private static List<BoundExpression> matchOperands(BoundExpression scrutinee, List<BoundArm> arms) {
        var operands = new ArrayList<BoundExpression>();
        operands.add(scrutinee);
        for (var arm : arms) {
            var guard = arm.guard();
            if (guard != null) {
                operands.add(guard);
            }
        }
        return operands;
    }

    /// Returns `path` with its root, if it is the alias of an enclosing `for var` loop, replaced by the whole
    /// path of that alias's element: the loop's place, itself expanded, then the element at the loop's counter,
    /// which compares as possibly equal to any index or key. An alias write is a store into every collection on
    /// that path, so a read of any of them, by whatever root it is written, may see it.
    private static Path expanded(Path path, BindingContext context) {
        if (!(path.root() instanceof PlaceRoot.LocalRoot(var variable))) {
            return path;
        }
        var place = context.placeOfAlias(variable);
        if (place == null) {
            return path;
        }
        var outer = expanded(new Path(place.root(), place.steps()), context);
        var steps = new ArrayList<>(outer.steps());
        var counter = new BoundExpression.LocalRead(variable, variable.declarationSpan());
        steps.add(new PlaceStep.ElementStep((CollectionType) place.type(), counter));
        steps.addAll(path.steps());
        return new Path(outer.root(), steps);
    }

    /// Returns whether `read` may be the place `loopPlace` or on its path: the same root, at most as many steps, the
    /// same fields, and indices that are not two different integer literals.
    private static boolean possiblyOnPath(Path loopPlace, Path read) {
        if (!loopPlace.root().equals(read.root())
                || read.steps().size() > loopPlace.steps().size()) {
            return false;
        }
        for (var index = 0; index < read.steps().size(); index++) {
            if (!possiblySameStep(loopPlace.steps().get(index), read.steps().get(index))) {
                return false;
            }
        }
        return true;
    }

    private static boolean possiblySameStep(PlaceStep first, PlaceStep second) {
        return switch (first) {
            case PlaceStep.FieldStep(var field) ->
                second instanceof PlaceStep.FieldStep(var other) && field.equals(other);
            case PlaceStep.ElementStep(var _, var index) ->
                second instanceof PlaceStep.ElementStep(var _, var other) && !differentLiterals(index, other);
        };
    }

    private static boolean differentLiterals(BoundExpression first, BoundExpression second) {
        if (first instanceof BoundExpression.StringLiteral(var value, var _)) {
            return second instanceof BoundExpression.StringLiteral(var other, var _) && !value.equals(other);
        }
        return first instanceof BoundExpression.IntegerLiteral(var value, var _)
                && second instanceof BoundExpression.IntegerLiteral(var other, var _)
                && value != other;
    }

    /// Returns the span of the first write through `alias` in `operand`: a store or a changing method whose place
    /// is rooted at it, or a `for var` loop over such a place; `null` if there is none.
    private static @Nullable SourceSpan aliasWriteIn(BoundExpression operand, LocalVariable alias) {
        var finder = new AliasWriteFinder(alias);
        finder.walker.walk(operand);
        return finder.found;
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
    /// A block holding only a value reads what that value reads.
    private static @Nullable Path placeOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.BlockValue block
            when block.block().statements().isEmpty() -> {
                var value = block.block().value();
                yield value == null ? null : placeOf(value);
            }
            case BoundExpression.LocalRead read -> new Path(new PlaceRoot.LocalRoot(read.variable()), List.of());
            case BoundExpression.ModuleVariableRead read ->
                new Path(new PlaceRoot.ModuleVariableRoot(read.variable()), List.of());
            case BoundExpression.HostArrayRead read ->
                new Path(new PlaceRoot.HostArrayRoot(read.path(), read.signature()), List.of());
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
            case BoundStatement.ElementStore store -> placeChange(store.place(), store.span());
            case BoundStatement.CollectionFor loop -> forVarChange(loop);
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

    /// Returns the local that `statement` changes (M5 R3's changes: an assignment, a compound assignment, a field
    /// or element write rooted at it, or a `for var` over it), or `null` if it changes none; for the captures of
    /// lambdas (milestone 6 design 1.3, W0008).
    static @Nullable LocalVariable changedLocal(BoundStatement statement) {
        return localOf(changeOf(statement));
    }

    /// Returns the local that `expression`, a changing method, changes, or `null`.
    static @Nullable LocalVariable changedLocal(BoundExpression expression) {
        return localOf(changeOf(expression));
    }

    private static @Nullable LocalVariable localOf(@Nullable Change change) {
        return change != null && change.target().root() instanceof PlaceRoot.LocalRoot(var variable) ? variable : null;
    }

    /// Returns the change a `for var` loop makes to the place it iterates, or `null` for a loop without `var`.
    private static @Nullable Change forVarChange(BoundStatement.CollectionFor loop) {
        var place = loop.place();
        return place == null ? null : placeChange(place, loop.collection().span());
    }

    private static Change placeChange(ElementPlace place, SourceSpan span) {
        return new Change(new Path(place.root(), place.steps()), span);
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

    /// Returns whether two indices or keys are the same at compile time: the same integer or string literal, or reads
    /// of the same immutable local.
    private static boolean sameIndex(BoundExpression first, BoundExpression second) {
        if (first instanceof BoundExpression.StringLiteral(var value, var _)) {
            return second instanceof BoundExpression.StringLiteral(var other, var _) && value.equals(other);
        }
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
            case PlaceRoot.HostArrayRoot(var path, var _) -> path;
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

    /// Walks a bound tree and records the span of its first write through an alias.
    private static final class AliasWriteFinder {

        private final LocalVariable alias;
        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);
        private @Nullable SourceSpan found;

        AliasWriteFinder(LocalVariable alias) {
            this.alias = alias;
        }

        private void visit(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.ElementStore store -> note(store.place(), store.span());
                case BoundStatement.CollectionFor loop -> {
                    var place = loop.place();
                    if (place != null) {
                        note(place, loop.collection().span());
                    }
                }
                default -> {
                    // Writes through no alias.
                }
            }
        }

        private void visit(BoundExpression expression) {
            if (expression instanceof BoundExpression.CollectionChange change) {
                note(change.place(), change.span());
            }
        }

        private void note(ElementPlace place, SourceSpan span) {
            if (found == null && place.root() instanceof PlaceRoot.LocalRoot(var variable) && variable == alias) {
                found = span;
            }
        }
    }
}
