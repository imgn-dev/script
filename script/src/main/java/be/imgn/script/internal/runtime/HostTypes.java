package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import java.util.Map;

/// The exact mapping between the host API's [ScriptType] tokens, the compiler's [Type]s and JVM classes (design 1.2):
/// `int` is `i32`, `float` `f32`, `boolean` `bool`, [String] `string`, and `void` no value. Boxed classes and every
/// other class have no script type.
public final class HostTypes {

    /// The rule of the mapping, for messages.
    static final String MAPPED_TYPES =
            "only int, float, boolean, String and, as a return type, void map to script types";

    private static final Map<ScriptType, Type> TYPES = Map.of(
            ScriptType.I32, BuiltinType.I32,
            ScriptType.F32, BuiltinType.F32,
            ScriptType.BOOL, BuiltinType.BOOL,
            ScriptType.STRING, BuiltinType.STRING,
            ScriptType.VOID, BuiltinType.UNIT);

    private static final Map<Type, ScriptType> SCRIPT_TYPES = Map.of(
            BuiltinType.I32, ScriptType.I32,
            BuiltinType.F32, ScriptType.F32,
            BuiltinType.BOOL, ScriptType.BOOL,
            BuiltinType.STRING, ScriptType.STRING,
            BuiltinType.UNIT, ScriptType.VOID);

    private static final Map<ScriptType, Class<?>> CLASSES = Map.of(
            ScriptType.I32, int.class,
            ScriptType.F32, float.class,
            ScriptType.BOOL, boolean.class,
            ScriptType.STRING, String.class,
            ScriptType.VOID, void.class);

    private static final Map<ScriptType, Class<?>> BOXED_CLASSES = Map.of(
            ScriptType.I32, Integer.class,
            ScriptType.F32, Float.class,
            ScriptType.BOOL, Boolean.class,
            ScriptType.STRING, String.class);

    private static final Map<Class<?>, ScriptType> SCRIPT_TYPES_BY_CLASS = Map.of(
            int.class, ScriptType.I32,
            float.class, ScriptType.F32,
            boolean.class, ScriptType.BOOL,
            String.class, ScriptType.STRING,
            void.class, ScriptType.VOID);

    private HostTypes() {}

    /// Returns whether the JVM class `type` has a script type.
    static boolean hasScriptType(Class<?> type) {
        return SCRIPT_TYPES_BY_CLASS.containsKey(type);
    }

    /// Returns the compiler's type for `scriptType`; [ScriptType#VOID] is the unit type.
    public static Type toType(ScriptType scriptType) {
        return lookUp(TYPES, scriptType);
    }

    /// Returns the token of `type`; the unit type is [ScriptType#VOID].
    ///
    /// @throws IllegalArgumentException if the host API cannot name `type` (the error type)
    public static ScriptType toScriptType(Type type) {
        var scriptType = SCRIPT_TYPES.get(type);
        if (scriptType == null) {
            throw new IllegalArgumentException("the type '" + type.displayName() + "' has no host API token");
        }
        return scriptType;
    }

    /// Returns the JVM class of `scriptType`: a primitive class, [String], or `void.class` for [ScriptType#VOID].
    public static Class<?> toClass(ScriptType scriptType) {
        return lookUp(CLASSES, scriptType);
    }

    /// Returns the script type of the JVM class `type`.
    ///
    /// @throws IllegalArgumentException if `type` has no script type, such as a boxed class or [Object]
    public static ScriptType fromClass(Class<?> type) {
        var scriptType = SCRIPT_TYPES_BY_CLASS.get(type);
        if (scriptType == null) {
            throw new IllegalArgumentException("the Java type " + type.getTypeName() + " has no script type: only "
                    + "int, float, boolean, String and void map to script types");
        }
        return scriptType;
    }

    /// Checks that `value` is a value of `scriptType` as the host API passes it: boxed, of the type's exact class
    /// (`Integer` for `i32`, `Float` for `f32`, `Boolean` for `bool`, `String` for `string`).
    ///
    /// @param what how the message names the value, such as `the initial value of 'gold'`
    /// @throws IllegalArgumentException if it is not
    public static void requireValueOf(ScriptType scriptType, Object value, String what) {
        var expected = lookUp(BOXED_CLASSES, scriptType);
        if (value.getClass() != expected) {
            throw new IllegalArgumentException(what + " must be " + article(expected) + " " + expected.getSimpleName()
                    + " for type '" + scriptType.name() + "', not " + article(value.getClass()) + " "
                    + value.getClass().getName());
        }
    }

    private static String article(Class<?> type) {
        return "AEIOU".indexOf(type.getSimpleName().charAt(0)) >= 0 ? "an" : "a";
    }

    private static <T> T lookUp(Map<ScriptType, T> map, ScriptType scriptType) {
        var value = map.get(scriptType);
        if (value == null) {
            // Every token is one of the constants while ScriptType has no factory.
            throw new IllegalArgumentException("unknown script type " + scriptType);
        }
        return value;
    }
}
