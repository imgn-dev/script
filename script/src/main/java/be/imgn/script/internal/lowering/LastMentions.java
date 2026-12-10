package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// R5's release points (milestone 5 design 2.3): a `let` or `var` local holding counted references, a collection or
/// a compound value holding collections, is released right after the last statement of its declaring block that
/// mentions it, where a statement includes everything nested in it, or after the block's value when the value
/// mentions it. A local no later statement mentions is released right after its declaration. The pattern bindings
/// of an arm, made before its body, are released the same way, before its first statement when the body never
/// mentions them (design 1.7).
///
/// @param atStart the locals released before the first statement
/// @param afterStatement for each statement, the locals released right after it
/// @param afterValue the locals released after the block's value
record LastMentions(
        List<LocalVariable> atStart, List<List<LocalVariable>> afterStatement, List<LocalVariable> afterValue) {

    LastMentions {
        atStart = List.copyOf(atStart);
        afterStatement = List.copyOf(afterStatement);
        afterValue = List.copyOf(afterValue);
    }

    /// Returns the release points of `bindings`, made before `statements`, and of the locals that the declarations
    /// directly in `statements` declare, in the block whose value is `value`, if any; `counted` tells which locals
    /// hold counted references.
    static LastMentions of(
            List<BoundStatement> statements,
            @Nullable BoundExpression value,
            List<LocalVariable> bindings,
            Predicate<LocalVariable> counted) {
        var afterStatement = new ArrayList<List<LocalVariable>>();
        var declared = new ArrayList<LocalVariable>();
        var declaredAt = new ArrayList<Integer>();
        for (var binding : bindings) {
            if (counted.test(binding)) {
                declared.add(binding);
                declaredAt.add(-1);
            }
        }
        for (var index = 0; index < statements.size(); index++) {
            afterStatement.add(new ArrayList<>());
            if (statements.get(index) instanceof BoundStatement.VariableDeclaration declaration
                    && isNamed(declaration.variable())
                    && counted.test(declaration.variable())) {
                declared.add(declaration.variable());
                declaredAt.add(index);
            }
        }
        var atStart = new ArrayList<LocalVariable>();
        var afterValue = new ArrayList<LocalVariable>();
        if (declared.isEmpty()) {
            return new LastMentions(atStart, afterStatement, afterValue);
        }
        var valueMentions = value == null ? Set.<LocalVariable>of() : mentionsIn(value, counted);
        for (var index = 0; index < declared.size(); index++) {
            var local = declared.get(index);
            if (valueMentions.contains(local)) {
                afterValue.add(local);
            } else {
                var last = lastMention(local, declaredAt.get(index), statements, counted);
                (last < 0 ? atStart : afterStatement.get(last)).add(local);
            }
        }
        return new LastMentions(atStart, afterStatement, afterValue);
    }

    /// Returns whether `variable` is a named local: a `let` or a `var`.
    private static boolean isNamed(LocalVariable variable) {
        return variable.kind() == LocalKind.LET || variable.kind() == LocalKind.VAR;
    }

    private static int lastMention(
            LocalVariable local, int declaredAt, List<BoundStatement> statements, Predicate<LocalVariable> counted) {
        for (var index = statements.size() - 1; index > declaredAt; index--) {
            if (mentionsIn(statements.get(index), counted).contains(local)) {
                return index;
            }
        }
        return declaredAt;
    }

    /// Returns the counted locals `statement` mentions, at any depth.
    private static Set<LocalVariable> mentionsIn(BoundStatement statement, Predicate<LocalVariable> counted) {
        var finder = new MentionFinder(counted);
        finder.walker.walk(statement);
        return finder.mentioned;
    }

    private static Set<LocalVariable> mentionsIn(BoundExpression expression, Predicate<LocalVariable> counted) {
        var finder = new MentionFinder(counted);
        finder.walker.walk(expression);
        return finder.mentioned;
    }

    /// Walks a bound tree and records the counted locals it reads, assigns or changes a place of.
    private static final class MentionFinder {

        /// Only looked up, never iterated.
        private final Set<LocalVariable> mentioned = Collections.newSetFromMap(new IdentityHashMap<>());

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);
        private final Predicate<LocalVariable> counted;

        MentionFinder(Predicate<LocalVariable> counted) {
            this.counted = counted;
        }

        private void visit(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.Store store -> add(store.variable());
                case BoundStatement.ElementStore store ->
                    add(Protections.rootLocal(store.place().root()));
                case BoundStatement.FieldStore store ->
                    add(Protections.rootLocal(store.place().root()));
                default -> {
                    // Mentions no local itself.
                }
            }
        }

        private void visit(BoundExpression expression) {
            switch (expression) {
                case BoundExpression.LocalRead read -> add(read.variable());
                case BoundExpression.CollectionChange change ->
                    add(Protections.rootLocal(change.place().root()));
                default -> {
                    // Mentions no local itself.
                }
            }
        }

        private void add(@Nullable LocalVariable variable) {
            if (variable != null && counted.test(variable)) {
                mentioned.add(variable);
            }
        }
    }
}
