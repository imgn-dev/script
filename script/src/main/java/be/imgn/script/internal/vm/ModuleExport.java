package be.imgn.script.internal.vm;

import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeSymbol;
import org.jspecify.annotations.Nullable;

/// What an installed module exports under one name (milestone 6 design 6.1), as its [ModuleInterface] records
/// it for the modules that import it: a function, a type, a constant or a module variable.
public sealed interface ModuleExport {

    /// Returns the name the module exports it under.
    String name();

    /// An exported function: its symbol, whose parameter and result types are its signature.
    ///
    /// @param function the function's symbol
    record FunctionExport(FunctionSymbol function) implements ModuleExport {

        @Override
        public String name() {
            return function.name();
        }
    }

    /// An exported struct or sum type, with its members (fields or variants, methods and operator definitions,
    /// which are exported with it) and its layout.
    ///
    /// @param type the type's symbol, which its values' type names: importers share it, so that the type is the
    ///     same in every module
    /// @param layout which scalars hold each field, and each variant's tag
    record TypeExport(TypeSymbol type, LayoutDescription layout) implements ModuleExport {

        @Override
        public String name() {
            return type.name();
        }
    }

    /// An exported constant: its type, and its value, which importers fold into their code. A function the value
    /// holds names this installation's function or lambda, whose value importers link from this installation
    /// (milestone 6 design 1.2 rule 5, plan amendment 63).
    ///
    /// @param name the constant's name
    /// @param type its type
    /// @param value its folded value, as [be.imgn.script.internal.semantics.ConstantSymbol#value()] gives it,
    ///     or `null` if its declaration has an error
    record ConstantExport(String name, Type type, @Nullable Object value) implements ModuleExport {}

    /// An exported module variable, which importers read but never change.
    ///
    /// @param name the variable's name
    /// @param type its type
    /// @param mutable whether it was declared with `var`, so that its own module may assign it
    record VariableExport(String name, Type type, boolean mutable) implements ModuleExport {}
}
