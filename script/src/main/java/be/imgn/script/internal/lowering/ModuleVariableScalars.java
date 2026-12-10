package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/// The scalar module variables of the compound module variables of one module (milestone 4 design 7.6): one per
/// scalar of the variable's layout, named `name$path` (`player$position$x`), mutable as the variable is, each with a
/// cell of its own that the VM creates when it installs the module.
final class ModuleVariableScalars {

    /// Joins a variable's name and a scalar's path in the name of a scalar variable, as in the names of scalar locals.
    private static final String PATH_SEPARATOR = "$";

    private final Layouts layouts;

    /// The scalar variables of each compound variable, made at its first use. Only looked up, never iterated.
    private final IdentityHashMap<ModuleVariableSymbol, List<ModuleVariableSymbol>> scalarVariables =
            new IdentityHashMap<>();

    ModuleVariableScalars(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the scalar variables of the compound module variable `compound`, in layout order.
    List<ModuleVariableSymbol> scalarsOf(ModuleVariableSymbol compound) {
        var known = scalarVariables.get(compound);
        if (known != null) {
            return known;
        }
        var scalars = new ArrayList<ModuleVariableSymbol>();
        for (var scalar : layouts.layoutOf(compound.type()).scalars()) {
            var name = compound.name() + PATH_SEPARATOR + scalar.path();
            scalars.add(
                    ModuleVariableSymbol.scalar(name, compound.mutable(), scalar.type(), compound.declarationSpan()));
        }
        var made = List.copyOf(scalars);
        scalarVariables.put(compound, made);
        return made;
    }

    /// Returns the cells of the scalar variables of `compound`, in layout order.
    List<ScalarPlace> placesOf(ModuleVariableSymbol compound) {
        var places = new ArrayList<ScalarPlace>();
        for (var scalar : scalarsOf(compound)) {
            places.add(new ScalarPlace.CellPlace(scalar));
        }
        return places;
    }

    /// Returns the reads of the cells of the scalar variables of `compound`, in layout order.
    List<BoundExpression> readsOf(ModuleVariableSymbol compound, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : scalarsOf(compound)) {
            reads.add(new BoundExpression.ModuleVariableRead(scalar, span));
        }
        return reads;
    }
}
