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
import org.jspecify.annotations.Nullable;

/// R5's release points (milestone 5 design 2.3): a `let` or `var` local of a collection type is released right after
/// the last statement of its declaring block that mentions it, where a statement includes everything nested in it,
/// or after the block's value when the value mentions it. A local no later statement mentions is released right
/// after its declaration.
///
/// @param afterStatement for each statement, the locals released right after it
/// @param afterValue the locals released after the block's value
record LastMentions(List<List<LocalVariable>> afterStatement, List<LocalVariable> afterValue) {

    LastMentions {
        afterStatement = List.copyOf(afterStatement);
        afterValue = List.copyOf(afterValue);
    }

    /// Returns the release points of the counted locals that the declarations directly in `statements` declare, in
    /// the block whose value is `value`, if any.
    static LastMentions of(List<BoundStatement> statements, @Nullable BoundExpression value) {
        var afterStatement = new ArrayList<List<LocalVariable>>();
        var declared = new ArrayList<LocalVariable>();
        var declaredAt = new ArrayList<Integer>();
        for (var index = 0; index < statements.size(); index++) {
            afterStatement.add(new ArrayList<>());
            if (statements.get(index) instanceof BoundStatement.VariableDeclaration declaration
                    && isNamedCounted(declaration.variable())) {
                declared.add(declaration.variable());
                declaredAt.add(index);
            }
        }
        var afterValue = new ArrayList<LocalVariable>();
        if (declared.isEmpty()) {
            return new LastMentions(afterStatement, afterValue);
        }
        var valueMentions = value == null ? Set.<LocalVariable>of() : mentionsIn(value);
        for (var index = 0; index < declared.size(); index++) {
            var local = declared.get(index);
            if (valueMentions.contains(local)) {
                afterValue.add(local);
            } else {
                afterStatement
                        .get(lastMention(local, declaredAt.get(index), statements))
                        .add(local);
            }
        }
        return new LastMentions(afterStatement, afterValue);
    }

    /// Returns whether `variable` is a named counted local: a `let` or `var` of a collection type.
    static boolean isNamedCounted(LocalVariable variable) {
        return variable.isCounted() && (variable.kind() == LocalKind.LET || variable.kind() == LocalKind.VAR);
    }

    private static int lastMention(LocalVariable local, int declaredAt, List<BoundStatement> statements) {
        for (var index = statements.size() - 1; index > declaredAt; index--) {
            if (mentionsIn(statements.get(index)).contains(local)) {
                return index;
            }
        }
        return declaredAt;
    }

    /// Returns the counted locals `statement` mentions, at any depth.
    private static Set<LocalVariable> mentionsIn(BoundStatement statement) {
        var finder = new MentionFinder();
        finder.walker.walk(statement);
        return finder.mentioned;
    }

    private static Set<LocalVariable> mentionsIn(BoundExpression expression) {
        var finder = new MentionFinder();
        finder.walker.walk(expression);
        return finder.mentioned;
    }

    /// Walks a bound tree and records the counted locals it reads, assigns or changes a place of.
    private static final class MentionFinder {

        /// Only looked up, never iterated.
        private final Set<LocalVariable> mentioned = Collections.newSetFromMap(new IdentityHashMap<>());

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);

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
            if (variable != null && variable.isCounted()) {
                mentioned.add(variable);
            }
        }
    }
}
