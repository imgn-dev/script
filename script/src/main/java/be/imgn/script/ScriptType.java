package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.DeclarableClasses;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A type of the script language, as the host API names it: the type of a global variable or constant, or the
/// result type of a snippet.
///
/// Where Java types meet script types, the mapping is exact: `int` is [#I32], `long` [#I64], `float` [#F32],
/// `boolean` [#BOOL], [String] [#STRING], and `void` [#VOID]. Boxed classes and every other Java type have no
/// script type, except the Java classes a host declares on an engine ([Engine.Builder#declareClass(Class)]), whose
/// types [#of(Class)] names, and the records it declares or maps as structs ([Engine.Builder#declareStruct(Class)],
/// [Engine.Builder#mapRecord(Class, String)]), whose [#of(Class)] names the struct, seen through that record.
///
/// Two tokens are equal when they name the same type: the constants of this class are the only tokens of their
/// types, and [#of(Class)] and [#nullable()] return equal tokens for equal types.
///
/// @since 0.1.0
public final class ScriptType {

    /// The 32-bit signed integer type `i32`.
    ///
    /// @since 0.1.0
    public static final ScriptType I32 = new ScriptType("i32", null, false);

    /// The 64-bit signed integer type `i64`.
    ///
    /// @since 0.1.0
    public static final ScriptType I64 = new ScriptType("i64", null, false);

    /// The 32-bit floating-point type `f32`.
    ///
    /// @since 0.1.0
    public static final ScriptType F32 = new ScriptType("f32", null, false);

    /// The boolean type `bool`.
    ///
    /// @since 0.1.0
    public static final ScriptType BOOL = new ScriptType("bool", null, false);

    /// The string type `string`.
    ///
    /// @since 0.1.0
    public static final ScriptType STRING = new ScriptType("string", null, false);

    /// No value: the result type of a function or snippet that produces none. It is not the type of any variable or
    /// constant.
    ///
    /// @since 0.1.0
    public static final ScriptType VOID = new ScriptType("void", null, false);

    private final String name;
    private final @Nullable Class<?> javaClass;
    private final boolean nullable;

    private ScriptType(String name, @Nullable Class<?> javaClass, boolean nullable) {
        this.name = name;
        this.javaClass = javaClass;
        this.nullable = nullable;
    }

    /// Returns the type of the Java class `declaredClass`, whose values are its instances, never `null`; its
    /// [#nullable()] form also admits `null`.
    ///
    /// For a record that an engine declares or maps as a struct, the type is that struct, seen through the record:
    /// a typed snippet of this type returns an instance of the record. Its nullable form would be an `Option` of
    /// the struct, which the host cannot receive: an engine rejects it with an [IllegalArgumentException].
    ///
    /// The token belongs to no engine: an engine accepts it where it has declared the class, or declared or mapped
    /// the record, under whatever script name it gave it, and rejects it elsewhere with an
    /// [IllegalArgumentException]. This method rejects only the classes that no engine can declare.
    ///
    /// @param declaredClass a class declared, or to be declared, on an engine, or a record declared or mapped as a
    ///     struct
    /// @return the class's type
    /// @throws NullPointerException if `declaredClass` is `null`
    /// @throws IllegalArgumentException if no engine can declare `declaredClass`: it is a primitive type, `void`,
    ///     an array, [String] (whose type is [#STRING]), a boxed primitive class, [Object], or a class that leads
    ///     to reflection, class loading or method handles, such as [Class] or the types of `java.lang.reflect`
    /// @since 0.1.0
    public static ScriptType of(Class<?> declaredClass) {
        requireNonNull(declaredClass, "declaredClass");
        DeclarableClasses.requireNamable(declaredClass);
        return new ScriptType(declaredClass.getName(), declaredClass, false);
    }

    /// Returns the nullable form of this type, `T?`, whose values are this type's and `null`. Only the types of
    /// Java classes ([#of(Class)]) and [#STRING] have one; the nullable form of a nullable type is itself.
    ///
    /// @return the nullable form of this type
    /// @throws IllegalArgumentException if this type has no nullable form, such as [#I32], [#I64] or [#VOID]
    /// @since 0.1.0
    public ScriptType nullable() {
        if (nullable) {
            return this;
        }
        if (javaClass == null && !equals(STRING)) {
            throw new IllegalArgumentException(
                    "'" + name + "' cannot be nullable: only Java class types and 'string' can be nullable");
        }
        return new ScriptType(name + "?", javaClass, true);
    }

    /// Returns whether this type admits `null`: whether it is the [#nullable()] form of a type.
    ///
    /// @return whether this type is nullable
    /// @since 0.1.0
    public boolean isNullable() {
        return nullable;
    }

    /// Returns the name of the type: for a built-in type, as a script writes it (`i32`, `string`, `string?`), or
    /// `void` for [#VOID]; for the type of a Java class, the class's name ([Class#getName()]), such as
    /// `com.example.Monster` or `com.example.Monster?`, since each engine may give the class another script name.
    ///
    /// @return the name of this type
    /// @since 0.1.0
    public String name() {
        return name;
    }

    /// Returns the Java class of a type made by [#of(Class)], nullable or not; `null` for a built-in type.
    @Nullable
    Class<?> javaClass() {
        return javaClass;
    }

    /// Returns whether `other` is a token of the same type: the same built-in type, or the same Java class, with
    /// the same nullability.
    ///
    /// @param other the object to compare with
    /// @return whether `other` names the same type
    /// @since 0.1.0
    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof ScriptType type
                && name.equals(type.name)
                && javaClass == type.javaClass
                && nullable == type.nullable;
    }

    /// Returns a hash code consistent with [#equals(Object)].
    ///
    /// @return the hash code of this token
    /// @since 0.1.0
    @Override
    public int hashCode() {
        return Objects.hash(name, javaClass, nullable);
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
