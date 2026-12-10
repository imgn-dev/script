package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.GlobalScalar;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayList;
import java.util.List;

/// The scalars of the global variables of struct types that one unit uses (milestone 4 design 7.6): one per scalar
/// of the variable's layout, each kept by the VM in a cell of its own, which the unit links to by the variable's
/// path, its signature and the scalar's index.
final class GlobalVariableScalars {

    private final Layouts layouts;

    GlobalVariableScalars(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the scalars of the global variable `path` of signature `signature`, in layout order.
    List<GlobalScalar> scalarsOf(String path, VariableSignature signature) {
        var scalars = new ArrayList<GlobalScalar>();
        var layoutScalars = layouts.layoutOf(signature.type()).scalars();
        for (var index = 0; index < layoutScalars.size(); index++) {
            var scalar = layoutScalars.get(index);
            scalars.add(new GlobalScalar(path, signature, index, scalar.path(), scalar.type()));
        }
        return scalars;
    }

    /// Returns the cells of the scalars of the global variable `path`, in layout order.
    List<ScalarPlace> placesOf(String path, VariableSignature signature) {
        var places = new ArrayList<ScalarPlace>();
        for (var scalar : scalarsOf(path, signature)) {
            places.add(new ScalarPlace.GlobalCellPlace(scalar));
        }
        return places;
    }

    /// Returns the reads of the cells of the scalars of the global variable `path`, in layout order.
    List<BoundExpression> readsOf(String path, VariableSignature signature, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : scalarsOf(path, signature)) {
            reads.add(new BoundExpression.GlobalScalarRead(scalar, span));
        }
        return reads;
    }
}
