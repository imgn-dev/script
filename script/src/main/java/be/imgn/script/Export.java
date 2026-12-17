package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// An exported declaration of a module, as [CompiledModule#exports()] and [Vm#exports(String)] list it: what the
/// host can read ([Vm#value(String, String)]), call ([Vm#function(String, String, Class)]) or name, and where the
/// module declares it, so that a host that checks a value can report its error at the declaration
/// ([Diagnostic#error(SourceLocation, String, String, Source)]).
///
/// @param name the declaration's name, such as `SKELETON`
/// @param kind what it is: a variable, a read-only variable, a constant, a function, a struct or an enum
/// @param type its type: a variable's or a constant's, a function's [TypeInfo.FunctionOf], a type's own
/// @param location where its name is written in the module's source, whose [SourceLocation#sourceName()] is the
///     source's full name, such as `monsters/skeleton.script`
/// @since 0.1.0
public record Export(String name, Inspection.Kind kind, TypeInfo type, SourceLocation location) {

    /// Creates the description of an exported declaration.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public Export {
        requireNonNull(name, "name");
        requireNonNull(kind, "kind");
        requireNonNull(type, "type");
        requireNonNull(location, "location");
    }
}
