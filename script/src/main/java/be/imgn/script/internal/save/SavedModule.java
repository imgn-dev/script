package be.imgn.script.internal.save;

import java.util.List;

/// A module of a save's `MODULES` section (milestone 7 design 4.4): its name and its variables in declaration
/// order; its position is its index in the section.
///
/// @param name the module's name
/// @param variables its variables
public record SavedModule(String name, List<Variable> variables) {

    public SavedModule {
        variables = List.copyOf(variables);
    }

    /// A module variable: its name, whether it is a `var`, and the index of its declared type.
    ///
    /// @param name the variable's name
    /// @param mutable `true` for `var`, `false` for `let`
    /// @param type the index of its type
    public record Variable(String name, boolean mutable, int type) {}
}
