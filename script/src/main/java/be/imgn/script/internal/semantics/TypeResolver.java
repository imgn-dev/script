package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Resolves the types written in a module (milestone 4 design 1.1): of fields, parameters, returns, `let` and `const`
/// annotations and module variables. A name is looked up as a built-in type, then a type of the module, then a Java
/// class (milestone 3 design 1.4) or a struct type (milestone 4 design 8.1) the engine declares, so that a module's
/// type hides an engine definition of the same name. Local names never hide a type.
///
/// Type arguments are written only on `Option`, `Result`, `Array` and `List`: one for `Option<T>`, `Array<T>`
/// and `List<T>`, two for `Result<T, E>` (design 3.1, 3.2; milestone 5 design 1.1); any other count, and any type
/// argument on another type, is an error (E0277). `()` is written only as a type argument of `Option` or `Result`
/// (E0280), where it is the unit type (design 3.7): the elements of a collection are values a local can hold.
final class TypeResolver {

    /// The built-in types, scalars and structs (milestone 4 design 6.1), by name.
    private static final Map<String, Type> BUILTIN_TYPES_BY_NAME = Map.of(
            "i32",
            BuiltinType.I32,
            "f32",
            BuiltinType.F32,
            "bool",
            BuiltinType.BOOL,
            "string",
            BuiltinType.STRING,
            "vec2",
            BuiltinStructs.VEC2.type(),
            "vec3",
            BuiltinStructs.VEC3.type(),
            "vec4",
            BuiltinStructs.VEC4.type(),
            "quat",
            BuiltinStructs.QUAT.type());

    /// The name of `Option<T>`.
    private static final String OPTION = "Option";

    /// The name of `Result<T, E>`.
    private static final String RESULT = "Result";

    /// The name of `Array<T>`.
    private static final String ARRAY = "Array";

    /// The name of `List<T>`.
    private static final String LIST = "List";

    /// The name of `Map<K, V>`.
    private static final String MAP = "Map";

    private final DiagnosticBag diagnostics;
    private final GlobalScope globals;

    /// The types the module declares, by name; the error type for a type that is erroneous (see
    /// [TypeDeclarationBinder]). Only looked up, never iterated, so its order does not matter.
    private final Map<String, Type> moduleTypes = new HashMap<>();

    /// What measures the `Option` and `Result` types formed here against the limits, once the types they may contain
    /// are checked; `null` while the module's own types are resolved, whose checks cover the types of their fields.
    private @Nullable TypeContainment limits;

    /// The key types of the maps formed while the module's own types are resolved, with where each was written:
    /// checked (E0283) once those types are, since a key's struct may not have its fields yet.
    private final List<PendingKey> pendingKeys = new ArrayList<>();

    TypeResolver(DiagnosticBag diagnostics, GlobalScope globals) {
        this.diagnostics = diagnostics;
        this.globals = globals;
    }

    /// Makes `name` name `type` in the module, replacing what it named before.
    void declareModuleType(String name, Type type) {
        moduleTypes.put(name, type);
    }

    /// Measures every `Option` and `Result` type formed from now on with `containment` (milestone 4 design 1.7).
    void checkLimitsWith(TypeContainment containment) {
        limits = containment;
        for (var pending : pendingKeys) {
            reportInvalidKey(pending.keyType(), pending.span());
        }
        pendingKeys.clear();
    }

    /// Returns whether `type`, an `Option` or a `Result` formed in code, fits the limits, or reports at `span` the
    /// limit it exceeds (E0258, E0259) and returns `false`.
    boolean fitsLimits(Type type, SourceSpan span) {
        return limits == null || limits.fitsLimits(type, span);
    }

    /// Resolves a type as written; reports and returns the error type for a type that cannot be written there.
    Type resolve(TypeSyntax type) {
        return switch (type) {
            case TypeSyntax.Named named -> resolveNamed(named);
            case TypeSyntax.Function function -> resolveFunction(function);
            case TypeSyntax.Empty empty -> {
                diagnostics.report(DiagnosticCode.EMPTY_TYPE_MISPLACED, empty.span());
                yield BuiltinType.ERROR;
            }
        };
    }

    /// Resolves a function type (milestone 6 design 1.1): its parameter types and its result type, each as a
    /// parameter's or a result's type is resolved. No function type can be nullable (E0253): `Option<fn()>` is
    /// written instead.
    private Type resolveFunction(TypeSyntax.Function type) {
        var parameterTypes = new ArrayList<Type>();
        var valid = true;
        for (var parameter : type.parameters()) {
            var parameterType = resolve(parameter);
            valid &= !parameterType.isError();
            parameterTypes.add(parameterType);
        }
        var resultSyntax = type.result();
        var resultType = resultSyntax == null ? BuiltinType.UNIT : resolve(resultSyntax);
        if (!valid || resultType.isError()) {
            return BuiltinType.ERROR;
        }
        if (type.nullable()) {
            diagnostics.report(DiagnosticCode.NOT_NULLABLE_TYPE, type.span());
            return BuiltinType.ERROR;
        }
        var formed = new FunctionType(parameterTypes, resultType);
        return fitsLimits(formed, type.span()) ? formed : BuiltinType.ERROR;
    }

    /// Resolves a named type: `Option`, `Result`, `Array`, `List` or `Map` with their type arguments, or another name
    /// without any, then `?` after a type that can be nullable (milestone 3 design 3.1).
    private Type resolveNamed(TypeSyntax.Named type) {
        var named = switch (type.name()) {
            case OPTION, RESULT, ARRAY, LIST, MAP -> resolveGeneric(type);
            default -> resolveWithoutArguments(type);
        };
        if (named.isError()) {
            return named;
        }
        return type.nullable() ? nullableFormOf(named, type) : named;
    }

    /// Resolves `Option<T>`, `Result<T, E>`, `Array<T>`, `List<T>` or `Map<K, V>`. A wrong count of type arguments is
    /// reported
    /// without looking at them.
    private Type resolveGeneric(TypeSyntax.Named type) {
        var name = type.name();
        var takesOne = !name.equals(RESULT) && !name.equals(MAP);
        var expectedCount = takesOne ? 1 : 2;
        var arguments = type.arguments();
        if (arguments.size() != expectedCount) {
            var expected = takesOne ? "one type argument" : "two type arguments";
            diagnostics.report(
                    DiagnosticCode.TYPE_ARGUMENT_COUNT, type.span(), type.name(), expected, arguments.size());
            return BuiltinType.ERROR;
        }
        var resolved = new ArrayList<Type>();
        var valid = true;
        for (var argument : arguments) {
            var argumentType = resolveArgument(argument, name);
            valid &= !argumentType.isError();
            resolved.add(argumentType);
        }
        if (!valid) {
            return BuiltinType.ERROR;
        }
        if (name.equals(MAP)
                && !checkKey(resolved.getFirst(), arguments.getFirst().span())) {
            return BuiltinType.ERROR;
        }
        var formed = formGeneric(name, resolved);
        return fitsLimits(formed, type.span()) ? formed : BuiltinType.ERROR;
    }

    /// Returns the type `name` forms from the type arguments `arguments`, resolved and as many as it takes.
    private static Type formGeneric(String name, List<Type> arguments) {
        return switch (name) {
            case OPTION -> new OptionType(arguments.getFirst());
            case RESULT -> new ResultType(arguments.getFirst(), arguments.get(1));
            case ARRAY -> new ArrayType(arguments.getFirst());
            case MAP -> new MapType(arguments.getFirst(), arguments.get(1));
            default -> new ListType(arguments.getFirst());
        };
    }

    /// Resolves a type argument of the type named `name`: `()` is the unit type in one of `Option` or `Result`, and
    /// nowhere else.
    private Type resolveArgument(TypeSyntax argument, String name) {
        var unitAllowed = name.equals(OPTION) || name.equals(RESULT);
        return argument instanceof TypeSyntax.Empty && unitAllowed ? BuiltinType.UNIT : resolve(argument);
    }

    /// Resolves a named type other than `Option`, `Result`, `Array`, `List` and `Map`: it takes no type arguments
    /// (E0277).
    private Type resolveWithoutArguments(TypeSyntax.Named type) {
        var named = resolveName(type);
        if (named.isError() || type.arguments().isEmpty()) {
            return named;
        }
        diagnostics.report(
                DiagnosticCode.TYPE_ARGUMENT_COUNT,
                type.span(),
                type.name(),
                "no type arguments",
                type.arguments().size());
        return BuiltinType.ERROR;
    }

    /// Returns the type the engine defines at the path `name`: a declared Java class or an engine struct type; `null`
    /// for any other definition, or none.
    private @Nullable Type engineType(String name) {
        var definition = globals.lookup(name);
        if (definition == null) {
            return null;
        }
        return switch (definition.signature()) {
            case ClassSignature(var declaredClass) -> new JavaClassType(declaredClass);
            case StructSignature(var struct) -> struct.type();
            default -> null;
        };
    }

    /// Returns the nullable form of `named`, written `type`, or reports and returns the error type for a type that
    /// cannot be nullable.
    private Type nullableFormOf(Type named, TypeSyntax.Named type) {
        if (!NullableType.canBeNullable(named)) {
            diagnostics.report(DiagnosticCode.NOT_NULLABLE_TYPE, type.span());
            return BuiltinType.ERROR;
        }
        return new NullableType(named);
    }

    /// Resolves the name of a type. A predeclared type of a later milestone is reported without looking at its type
    /// arguments.
    private Type resolveName(TypeSyntax.Named type) {
        var builtin = BUILTIN_TYPES_BY_NAME.get(type.name());
        if (builtin != null) {
            return builtin;
        }
        var moduleType = moduleTypes.get(type.name());
        if (moduleType != null) {
            return moduleType;
        }
        var engineType = engineType(type.name());
        if (engineType != null) {
            return engineType;
        }
        var predeclared = PredeclaredNames.lookup(type.name());
        if (predeclared != null && !predeclared.available() && predeclared.kind() == NameKind.TYPE) {
            diagnostics.report(DiagnosticCode.NOT_SUPPORTED_YET, type.span(), type.name());
        } else {
            diagnostics.report(DiagnosticCode.UNKNOWN_TYPE, type.span(), type.name());
        }
        return BuiltinType.ERROR;
    }

    /// Checks `keyType`, the key type of a map written at `span` (E0283), and returns whether the map can be formed:
    /// a key type met while the module's own types are resolved is checked once they are, and the map is formed
    /// meanwhile.
    private boolean checkKey(Type keyType, SourceSpan span) {
        if (limits == null) {
            pendingKeys.add(new PendingKey(keyType, span));
            return true;
        }
        return !reportInvalidKey(keyType, span);
    }

    /// Reports E0283 at `span` if `keyType` cannot be a map key, and returns whether it did.
    private boolean reportInvalidKey(Type keyType, SourceSpan span) {
        if (MapKeys.isValidKey(keyType)) {
            return false;
        }
        diagnostics.report(DiagnosticCode.INVALID_MAP_KEY, span, keyType.displayName());
        return true;
    }

    /// A map key type whose check waits for the module's types.
    private record PendingKey(Type keyType, SourceSpan span) {}
}
