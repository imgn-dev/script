package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The `for var` aliases whose loops are being lowered (milestone 5 design 3.1 rule 2, 5.2): each is the element, at
/// its loop's counter, of the storage the loop resolved and pinned, and has no local of its own. Its reads are column
/// reads at the counter, which the loop hoists, and its writes column writes ([ElementPlaces]), so that two uses see
/// each other's writes and those of the calls between them.
final class Aliases {

    /// The alias of each `for var` loop being lowered. Only looked up, never iterated.
    private final IdentityHashMap<LocalVariable, Alias> aliases = new IdentityHashMap<>();

    private final Layouts layouts;

    Aliases(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Makes `variable` the alias `alias` while its loop's body is lowered, until [#unbind(LocalVariable)].
    void bind(LocalVariable variable, Alias alias) {
        aliases.put(variable, alias);
    }

    void unbind(LocalVariable variable) {
        aliases.remove(variable);
    }

    /// Returns the alias `variable` is, or `null` if it is no `for var` alias.
    @Nullable
    Alias of(LocalVariable variable) {
        return variable.kind() == LocalKind.ALIAS ? aliases.get(variable) : null;
    }

    /// Returns whether `expression` reads a `for var` alias.
    static boolean isAliasRead(BoundExpression expression) {
        return expression instanceof BoundExpression.LocalRead read
                && read.variable().kind() == LocalKind.ALIAS;
    }

    /// Returns the reads of the scalars of the alias `read` reads, in layout order.
    List<BoundExpression> readsOf(BoundExpression.LocalRead read) {
        return readsOf(read, 0, layouts.layoutOf(read.type()).scalarCount());
    }

    /// Returns the reads of the scalars from `from`, inclusive, to `to`, exclusive, of the alias `read` reads: a
    /// field's slice.
    List<BoundExpression> readsOf(BoundExpression.LocalRead read, int from, int to) {
        var alias = aliases.get(read.variable());
        if (alias == null) {
            throw new IllegalStateException("an alias read outside its loop: " + read.variable());
        }
        var scalars = layouts.layoutOf(read.type()).scalars();
        var reads = new ArrayList<BoundExpression>();
        for (var position = from; position < to; position++) {
            reads.add(alias.read(position, scalars.get(position).type(), read.span()));
        }
        return reads;
    }

    /// The element a `for var` alias is.
    ///
    /// @param storage the local holding the storage the loop pinned
    /// @param index the loop's counter
    /// @param columns the columns of the storage's elements
    /// @param path the locals holding the storages on the whole path of the alias's element, root first,
    ///     through the enclosing loops whose aliases the loop's place is rooted at: `storage` last
    record Alias(LocalVariable storage, LocalVariable index, ColumnLayout columns, List<LocalVariable> path) {

        Alias {
            path = List.copyOf(path);
        }

        /// Returns the read of the scalar at `position`, of type `type`, at the counter, which needs no check.
        BoundExpression read(int position, Type type, SourceSpan span) {
            return CollectionLowering.columnRead(
                    RuntimeCalls.read(storage, span),
                    columns,
                    position,
                    RuntimeCalls.read(index, span),
                    false,
                    type,
                    span);
        }
    }
}
