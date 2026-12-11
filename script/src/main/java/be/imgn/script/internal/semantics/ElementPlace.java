package be.imgn.script.internal.semantics;

import java.util.List;

/// A place reached through the elements of collections (milestone 5 design 1.4): a variable, then fields and elements
/// from it to the place, `squads[i].members[j].hp` being the root `squads` and the steps `[i]`, `.members`, `[j]`,
/// `.hp`. An assignment stores into it, and a changing method changes the collection it is.
///
/// @param root the variable the path starts from: a `var` local, a `for var` alias, a `var` module variable, a
///     global variable or a host array
/// @param steps the fields and elements from the root's value to the place; none when the place is the root itself,
///     the collection a method changes
/// @param type the type of the place's value
public record ElementPlace(FieldPlace.PlaceRoot root, List<PlaceStep> steps, Type type) {

    public ElementPlace {
        steps = List.copyOf(steps);
    }

    /// Returns the name of the root variable, as diagnostics name the collection it holds.
    public String rootName() {
        return switch (root) {
            case FieldPlace.PlaceRoot.LocalRoot(var variable) -> variable.name();
            case FieldPlace.PlaceRoot.ModuleVariableRoot(var variable) -> variable.name();
            case FieldPlace.PlaceRoot.GlobalVariableRoot(var path, var _) -> path;
            case FieldPlace.PlaceRoot.HostArrayRoot(var path, var _) -> path;
        };
    }

    /// One step of the path of an [ElementPlace].
    public sealed interface PlaceStep {

        /// A field of the struct value the path reached.
        record FieldStep(FieldSymbol field) implements PlaceStep {}

        /// An element of the collection the path reached.
        ///
        /// @param collection the type of that collection
        /// @param index the element's index, evaluated once, in path order, before the assigned value
        record ElementStep(CollectionType collection, BoundExpression index) implements PlaceStep {}
    }
}
