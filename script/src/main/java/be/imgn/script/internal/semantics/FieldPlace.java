package be.imgn.script.internal.semantics;

import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.List;

/// A field of a struct variable that an assignment stores into (milestone 4 design 1.4): the variable, then the
/// fields from it to the one assigned, `hero.position.x` being the root `hero` and the path `position`, `x`.
///
/// @param root the variable that holds the struct
/// @param path the fields from the root's value to the place, at least one
public record FieldPlace(PlaceRoot root, List<FieldSymbol> path) {

    public FieldPlace {
        path = List.copyOf(path);
    }

    /// Returns the field assigned: the last of the path.
    public FieldSymbol field() {
        return path.getLast();
    }

    /// The variable at the root of a [FieldPlace]: one whose fields are places.
    public sealed interface PlaceRoot {

        /// A `var` local, or, in an [ElementPlace] only, a `for var` alias (milestone 5 design 3.1 rule 2).
        record LocalRoot(LocalVariable variable) implements PlaceRoot {}

        /// A `var` module variable.
        record ModuleVariableRoot(ModuleVariableSymbol variable) implements PlaceRoot {}

        /// A global variable that is not read-only (design 8.3).
        ///
        /// @param path its path
        /// @param signature its signature, which gives its type
        record GlobalVariableRoot(String path, VariableSignature signature) implements PlaceRoot {}

        /// A host array (milestone 5 design 6.3), in an [ElementPlace] only: its elements are places, and a `for var`
        /// loop iterates it in place, but it is never replaced.
        ///
        /// @param path its path
        /// @param signature its signature, which gives its type
        record HostArrayRoot(String path, HostArraySignature signature) implements PlaceRoot {}
    }
}
