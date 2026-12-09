package be.imgn.script.internal.semantics;

import be.imgn.script.internal.runtime.CompilerRuntime;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A built-in function of `i32` or `f32` that converts between script values and the Java primitives that are not
/// script types (milestone 3 design 4.5), valid in one position only.
///
/// A **result form** (`i32.fromLong(e)`) converts a Java `long`, `double`, `short`, `byte` or `char` to a script
/// value; its argument must be directly a Java call or field read of that type (E0255 otherwise). An **argument
/// form** (`i32.toShort(x)`) converts an `i32` to a Java `short`, `byte` or `char`, a value that only a Java argument
/// or the value of a Java field assignment accepts (E0250 elsewhere).
///
/// @param scriptType the built-in type whose function it is, `i32` or `f32`
/// @param javaType the Java primitive type it converts from (a result form) or to (an argument form)
/// @param isResultForm whether it is a result form rather than an argument form
/// @param function the built-in function a call of it compiles as
record JavaConversionForm(
        BuiltinType scriptType, JavaPrimitiveType javaType, boolean isResultForm, BuiltinFunction function) {

    /// Every conversion form. `i32.fromLong` traps unless the value fits, `i32.wrapLong` keeps the low 32 bits
    /// and `f32.fromDouble` rounds to nearest, as Java's casts do; `i32.fromShort`, `i32.fromByte` and
    /// `i32.fromChar` are exact. `i32.toShort`, `i32.toByte` and `i32.toChar` trap unless the value fits.
    private static final List<JavaConversionForm> FORMS = List.of(
            resultForm(
                    BuiltinType.I32,
                    "fromLong",
                    JavaPrimitiveKind.LONG,
                    new BuiltinFunction.Helper(CompilerRuntime.JAVA_CONVERSIONS_FROM_LONG)),
            resultForm(BuiltinType.I32, "wrapLong", JavaPrimitiveKind.LONG, BuiltinFunction.Inline.LONG_LOW_BITS),
            resultForm(
                    BuiltinType.F32,
                    "fromDouble",
                    JavaPrimitiveKind.DOUBLE,
                    BuiltinFunction.Inline.DOUBLE_TO_NEAREST_F32),
            resultForm(BuiltinType.I32, "fromShort", JavaPrimitiveKind.SHORT, BuiltinFunction.Inline.INT_UNCHANGED),
            resultForm(BuiltinType.I32, "fromByte", JavaPrimitiveKind.BYTE, BuiltinFunction.Inline.INT_UNCHANGED),
            resultForm(BuiltinType.I32, "fromChar", JavaPrimitiveKind.CHAR, BuiltinFunction.Inline.INT_UNCHANGED),
            argumentForm("toShort", JavaPrimitiveKind.SHORT, CompilerRuntime.JAVA_CONVERSIONS_TO_SHORT),
            argumentForm("toByte", JavaPrimitiveKind.BYTE, CompilerRuntime.JAVA_CONVERSIONS_TO_BYTE),
            argumentForm("toChar", JavaPrimitiveKind.CHAR, CompilerRuntime.JAVA_CONVERSIONS_TO_CHAR));

    /// Returns the form `name` of the built-in type `typeName` (`i32` or `f32`), or `null` if it has none.
    static @Nullable JavaConversionForm lookup(String typeName, String name) {
        for (var form : FORMS) {
            if (form.scriptType.displayName().equals(typeName)
                    && form.function.name().equals(name)) {
                return form;
            }
        }
        return null;
    }

    /// Returns the functions of the forms of the built-in type `type`.
    static List<BuiltinFunction> functionsOf(BuiltinType type) {
        return FORMS.stream()
                .filter(form -> form.scriptType == type)
                .map(JavaConversionForm::function)
                .toList();
    }

    /// Returns the argument form `expression` is a call of, or `null` if it is not one.
    static @Nullable JavaConversionForm argumentFormOf(BoundExpression expression) {
        if (!(expression instanceof BoundExpression.BuiltinCall call)) {
            return null;
        }
        for (var form : FORMS) {
            if (!form.isResultForm && form.function.equals(call.function())) {
                return form;
            }
        }
        return null;
    }

    /// Returns the form as scripts write it: `i32.fromLong`.
    String qualifiedName() {
        return scriptType.displayName() + "." + function.name();
    }

    /// Returns the type the form's argument must have: the Java type for a result form, `i32` for an argument form.
    Type parameterType() {
        return function.parameterTypes().getFirst();
    }

    /// Returns the result form `scriptType.name`, from the Java type of `javaKind` to `scriptType`.
    private static JavaConversionForm resultForm(
            BuiltinType scriptType, String name, JavaPrimitiveKind javaKind, BuiltinFunction.Compilation compilation) {
        var javaType = new JavaPrimitiveType(javaKind);
        var function = new BuiltinFunction(name, null, List.of(javaType), scriptType, false, compilation);
        return new JavaConversionForm(scriptType, javaType, true, function);
    }

    /// Returns the argument form `i32.name`, from `i32` to the Java type of `javaKind`, a call of `helper`.
    private static JavaConversionForm argumentForm(
            String name, JavaPrimitiveKind javaKind, CompilerRuntime.RuntimeMember helper) {
        var javaType = new JavaPrimitiveType(javaKind);
        var function = new BuiltinFunction(
                name, null, List.of(BuiltinType.I32), javaType, false, new BuiltinFunction.Helper(helper));
        return new JavaConversionForm(BuiltinType.I32, javaType, false, function);
    }
}
