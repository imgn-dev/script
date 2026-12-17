package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// The exact mapping between the host API's [ScriptType] tokens, the compiler's [Type]s and JVM classes (design
/// 1.2, milestone 3 design 1.3): `int` is `i32`, `long` `i64`, `float` `f32`, `boolean` `bool`, [String] `string`,
/// `void` no value, and a class declared on the engine its class type, a record declared or mapped as a struct its
/// struct (milestone 4 design 8.3). Boxed classes and every other class have no script type.
///
/// The built-in types map the same way on every engine. A class token maps only against an engine, or an engine
/// builder, that declares its class, under the script name the engine gave it; a record token only against an
/// engine that declares or maps it.
public final class HostTypes {

    /// The rule of the mapping, for messages.
    static final String MAPPED_TYPES = "only int, long, float, boolean, String, the classes declared on the engine, "
            + "the records declared or mapped as structs and, as a return type, void map to script types";

    /// The rule of the mapping of the built-in types, for messages.
    private static final String BUILT_IN_TYPES = "only int, long, float, boolean, String and void map to script types";

    private static final Map<ScriptType, Type> TYPES = Map.of(
            ScriptType.I32, BuiltinType.I32,
            ScriptType.I64, BuiltinType.I64,
            ScriptType.F32, BuiltinType.F32,
            ScriptType.BOOL, BuiltinType.BOOL,
            ScriptType.STRING, BuiltinType.STRING,
            ScriptType.VOID, BuiltinType.UNIT);

    private static final Map<Type, ScriptType> SCRIPT_TYPES = Map.of(
            BuiltinType.I32, ScriptType.I32,
            BuiltinType.I64, ScriptType.I64,
            BuiltinType.F32, ScriptType.F32,
            BuiltinType.BOOL, ScriptType.BOOL,
            BuiltinType.STRING, ScriptType.STRING,
            BuiltinType.UNIT, ScriptType.VOID);

    private static final Map<ScriptType, Class<?>> CLASSES = Map.of(
            ScriptType.I32, int.class,
            ScriptType.I64, long.class,
            ScriptType.F32, float.class,
            ScriptType.BOOL, boolean.class,
            ScriptType.STRING, String.class,
            ScriptType.VOID, void.class);

    private static final Map<ScriptType, Class<?>> BOXED_CLASSES = Map.of(
            ScriptType.I32, Integer.class,
            ScriptType.I64, Long.class,
            ScriptType.F32, Float.class,
            ScriptType.BOOL, Boolean.class,
            ScriptType.STRING, String.class);

    private static final Map<Class<?>, ScriptType> SCRIPT_TYPES_BY_CLASS = Map.of(
            int.class, ScriptType.I32,
            long.class, ScriptType.I64,
            float.class, ScriptType.F32,
            boolean.class, ScriptType.BOOL,
            String.class, ScriptType.STRING,
            void.class, ScriptType.VOID);

    private HostTypes() {}

    /// Returns the compiler's type for the built-in type `scriptType`; [ScriptType#VOID] is the unit type.
    ///
    /// @throws IllegalArgumentException if `scriptType` is the type of a Java class or a nullable type
    public static Type toType(ScriptType scriptType) {
        return lookUp(TYPES, scriptType);
    }

    /// Returns the compiler's type for `scriptType` on an engine whose classes and records are `classes`: a
    /// built-in type, the nullable `string?`, the type of a declared class, nullable or not, or the struct of a
    /// record declared or mapped as a struct (milestone 4 design 8.3).
    ///
    /// @throws IllegalArgumentException if `scriptType` is the type of a class that `classes` neither declares nor
    ///     declares or maps as a struct, or the nullable type of a struct record, which would mean an `Option` of
    ///     its struct, a value the host cannot receive
    public static Type toType(ScriptType scriptType, JavaClasses classes) {
        var javaClass = ApiAccess.factory().javaClassOf(scriptType);
        if (javaClass == null) {
            return scriptType.isNullable() ? new NullableType(BuiltinType.STRING) : toType(scriptType);
        }
        var structRecord = classes.structRecords().of(javaClass);
        if (structRecord.isPresent()) {
            return structTypeOf(scriptType, structRecord.get());
        }
        var declaredClass = classes.declaredClassOf(javaClass)
                .orElseThrow(() -> new IllegalArgumentException("the type '" + scriptType.name()
                        + "' cannot be used: its class is not declared on this engine"));
        var classType = new JavaClassType(declaredClass);
        return scriptType.isNullable() ? new NullableType(classType) : classType;
    }

    /// Returns what the host expects of a snippet whose result type is `scriptType`, on an engine whose classes and
    /// records are `classes`: for a record declared or mapped as a struct, a value of its struct received as that
    /// record (milestone 4 design 8.3); else a value of the type [#toType(ScriptType, JavaClasses)] gives.
    ///
    /// @throws IllegalArgumentException if [#toType(ScriptType, JavaClasses)] rejects `scriptType`
    public static ExpectedResult expectedResultOf(ScriptType scriptType, JavaClasses classes) {
        var type = toType(scriptType, classes);
        var javaClass = ApiAccess.factory().javaClassOf(scriptType);
        if (javaClass != null && type instanceof StructType) {
            var record = classes.structRecords().of(javaClass).orElseThrow().record();
            return new ExpectedResult.AsRecord(type, record);
        }
        return ExpectedResult.of(type);
    }

    /// Returns the struct of `structRecord`, the record of the token `scriptType`, which must not be nullable.
    private static Type structTypeOf(ScriptType scriptType, StructRecord structRecord) {
        if (scriptType.isNullable()) {
            throw new IllegalArgumentException("the type '" + scriptType.name() + "' cannot be used: the record "
                    + structRecord.record().getName() + " stands for the struct '"
                    + structRecord.struct().name() + "', and its nullable form would be an Option, which the host "
                    + "cannot receive");
        }
        return structRecord.struct().type();
    }

    /// Returns whether a variable the host defines can have the type `type`, so that the host can read a module's
    /// published variable of it (milestone 6 design 7.2): `i32`, `i64`, `f32`, `bool`, `string`, or a declared
    /// class, a string or a class nullable or not. A struct is not one: a module's variable stores its fields,
    /// which no record bridge reads.
    public static boolean isHostVariableType(Type type) {
        var base = type instanceof NullableType nullable ? nullable.base() : type;
        return base instanceof JavaClassType
                || base.equals(BuiltinType.STRING)
                || type.equals(BuiltinType.I32)
                || type.equals(BuiltinType.I64)
                || type.equals(BuiltinType.F32)
                || type.equals(BuiltinType.BOOL);
    }

    /// Returns the token of `type`; the unit type is [ScriptType#VOID].
    ///
    /// @throws IllegalArgumentException if the host API cannot name `type`, such as the error type
    public static ScriptType toScriptType(Type type) {
        var scriptType = SCRIPT_TYPES.get(type);
        if (scriptType != null) {
            return scriptType;
        }
        return switch (type) {
            case JavaClassType classType ->
                ScriptType.of(classType.declaredClass().javaClass());
            case NullableType nullable -> toScriptType(nullable.base()).nullable();
            default ->
                throw new IllegalArgumentException("the type '" + type.displayName() + "' has no host API token");
        };
    }

    /// Returns the JVM class of the built-in type `scriptType`: a primitive class, [String], or `void.class` for
    /// [ScriptType#VOID].
    public static Class<?> toClass(ScriptType scriptType) {
        return lookUp(CLASSES, scriptType);
    }

    /// Returns the built-in script type of the JVM class `type`.
    ///
    /// @throws IllegalArgumentException if `type` has no built-in script type, such as a boxed class or [Object]
    public static ScriptType fromClass(Class<?> type) {
        var scriptType = SCRIPT_TYPES_BY_CLASS.get(type);
        if (scriptType == null) {
            throw new IllegalArgumentException(
                    "the Java type " + type.getTypeName() + " has no script type: " + BUILT_IN_TYPES);
        }
        return scriptType;
    }

    /// Returns the script type of the JVM class `type` in a host function's or host interface's signature, on an
    /// engine whose classes `classes` finds: a built-in type, or the non-null type of a declared class (milestone 3
    /// design 1.3); nothing if it has none.
    static Optional<ScriptType> fromClass(Class<?> type, ClassLookup classes) {
        var builtIn = SCRIPT_TYPES_BY_CLASS.get(type);
        if (builtIn != null) {
            return Optional.of(builtIn);
        }
        return classes.declaredClassOf(type).map(declaredClass -> ScriptType.of(declaredClass.javaClass()));
    }

    /// Returns the compiler's type of the JVM class `type` in a host function's signature, on an engine whose
    /// classes `classes` finds, as [#fromClass(Class, ClassLookup)] maps it; nothing if it has none.
    static Optional<Type> typeOfClass(Class<?> type, JavaClasses classes) {
        return fromClass(type, classes).map(scriptType -> toType(scriptType, classes));
    }

    /// Checks that `value` is a value of the built-in type `scriptType` as the host API passes it: boxed, of the
    /// type's exact class (`Integer` for `i32`, `Long` for `i64`, `Float` for `f32`, `Boolean` for `bool`, `String`
    /// for `string`).
    ///
    /// @param what how the message names the value, such as `the initial value of 'gold'`
    /// @throws IllegalArgumentException if it is not
    public static void requireValueOf(ScriptType scriptType, Object value, String what) {
        var expected = lookUp(BOXED_CLASSES, scriptType);
        if (value.getClass() != expected) {
            throw wrongClass(what, article(expected) + " " + expected.getSimpleName(), scriptType.name(), value);
        }
    }

    /// Checks that `value` is a value of `type` as the host API passes it (milestone 3 design 1.3): boxed, of the
    /// exact class of a built-in type; an instance of a declared class; and `null` only for a nullable type. A
    /// struct type needs the record class it expects, which
    /// [#requireValue(Type, Class, Object, String, String)] takes.
    ///
    /// @param parameter the name of the parameter that passed the value, for a `null` one
    /// @param what how the message names the value, such as `the initial value of 'gold'`
    /// @throws NullPointerException if `value` is `null` and `type` is not nullable
    /// @throws IllegalArgumentException if `value` is not a value of `type`
    public static void requireValue(Type type, @Nullable Object value, String parameter, String what) {
        requireValue(type, null, value, parameter, what);
    }

    /// Checks that `value` is a value of `type` as the host API passes it, as
    /// [#requireValue(Type, Object, String, String)] does, and for a struct type, an instance of exactly
    /// `recordClass`, the record class the caller expects (milestone 4 design 8.3): another record mapped to
    /// the same struct is not.
    ///
    /// @param recordClass the record class of a struct type; `null` for any other type
    /// @param parameter the name of the parameter that passed the value, for a `null` one
    /// @param what how the message names the value, such as `argument 1 of function 'move'`
    /// @throws NullPointerException if `value` is `null` and `type` is not nullable
    /// @throws IllegalArgumentException if `value` is not a value of `type`
    public static void requireValue(
            Type type,
            @Nullable Class<? extends Record> recordClass,
            @Nullable Object value,
            String parameter,
            String what) {
        if (value == null) {
            if (!(type instanceof NullableType)) {
                throw new NullPointerException(parameter);
            }
            return;
        }
        var baseType = NullableType.nonNullBase(type);
        if (baseType instanceof JavaClassType classType) {
            var javaClass = classType.declaredClass().javaClass();
            if (!javaClass.isInstance(value)) {
                throw wrongClass(what, "an instance of " + javaClass.getName(), type.displayName(), value);
            }
            return;
        }
        var expected = baseType instanceof StructType
                ? requireNonNull(recordClass, "the record class of a struct type")
                : lookUp(BOXED_CLASSES, toScriptType(baseType));
        if (value.getClass() != expected) {
            var expectedText = baseType instanceof StructType
                    ? "an instance of " + expected.getName()
                    : article(expected) + " " + expected.getSimpleName();
            throw wrongClass(what, expectedText, type.displayName(), value);
        }
    }

    private static IllegalArgumentException wrongClass(String what, String expected, String typeName, Object value) {
        return new IllegalArgumentException(what + " must be " + expected + " for type '" + typeName + "', not "
                + article(value.getClass()) + " " + value.getClass().getName());
    }

    /// Returns the indefinite article of the class's name: its simple name, or its binary name for an anonymous
    /// class, which has no simple name.
    private static String article(Class<?> type) {
        var simpleName = type.getSimpleName();
        var name = simpleName.isEmpty() ? type.getName() : simpleName;
        return "AEIOU".indexOf(name.charAt(0)) >= 0 ? "an" : "a";
    }

    private static <T> T lookUp(Map<ScriptType, T> map, ScriptType scriptType) {
        var value = map.get(scriptType);
        if (value == null) {
            // Only the constants of ScriptType map here: neither Java class types nor nullable types.
            throw new IllegalArgumentException("the type '" + scriptType + "' cannot be used here");
        }
        return value;
    }
}
