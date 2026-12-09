package be.imgn.script;

/// A type of the script language, as the host API names it: the type of a global variable or constant, or the result
/// type of a snippet.
///
/// Where Java types meet script types, the mapping is exact: `int` is [#I32], `float` [#F32], `boolean` [#BOOL],
/// [String] [#STRING], and `void` [#VOID]. Boxed classes and every other Java type have no script type.
///
/// Two tokens are equal when they name the same type. This version has only the constants of this class, so each
/// type has one token; later versions add factories for further types (declared Java classes, structs, collections,
/// function types) that return equal tokens for equal types.
///
/// @since 0.1.0
public final class ScriptType {

    /// The 32-bit signed integer type `i32`.
    ///
    /// @since 0.1.0
    public static final ScriptType I32 = new ScriptType("i32");

    /// The 32-bit floating-point type `f32`.
    ///
    /// @since 0.1.0
    public static final ScriptType F32 = new ScriptType("f32");

    /// The boolean type `bool`.
    ///
    /// @since 0.1.0
    public static final ScriptType BOOL = new ScriptType("bool");

    /// The string type `string`.
    ///
    /// @since 0.1.0
    public static final ScriptType STRING = new ScriptType("string");

    /// No value: the result type of a function or snippet that produces none. It is not the type of any variable or
    /// constant.
    ///
    /// @since 0.1.0
    public static final ScriptType VOID = new ScriptType("void");

    private final String name;

    private ScriptType(String name) {
        this.name = name;
    }

    /// Returns the name of the type as a script writes it (`i32`, `string`), or `void` for [#VOID].
    ///
    /// @return the name of this type
    /// @since 0.1.0
    public String name() {
        return name;
    }

    /// Returns the name of the type; the same as [#name()].
    ///
    /// @return the name of this type
    /// @since 0.1.0
    @Override
    public String toString() {
        return name;
    }
}
