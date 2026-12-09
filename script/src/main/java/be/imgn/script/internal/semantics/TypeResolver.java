package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import java.util.HashMap;
import java.util.Map;

/// Resolves the types written in a module (milestone 4 design 1.1): of fields, parameters, returns, `let` and `const`
/// annotations and module variables. A name is looked up as a built-in type, then a type of the module, then a Java
/// class the engine declares (milestone 3 design 1.4), so that a module's type hides an engine definition of the
/// same name. Local names never hide a type.
///
/// Type arguments are written only on `Option` and `Result`, which come later in this milestone: on any other type
/// they are an error (E0277). `()` is written only as a type argument (E0280).
final class TypeResolver {

    private static final Map<String, BuiltinType> BUILTIN_TYPES_BY_NAME = Map.of(
            "i32", BuiltinType.I32, "f32", BuiltinType.F32, "bool", BuiltinType.BOOL, "string", BuiltinType.STRING);

    private final DiagnosticBag diagnostics;
    private final GlobalScope globals;

    /// The types the module declares, by name; the error type for a type that is erroneous (see
    /// [TypeDeclarationBinder]). Only looked up, never iterated, so its order does not matter.
    private final Map<String, Type> moduleTypes = new HashMap<>();

    TypeResolver(DiagnosticBag diagnostics, GlobalScope globals) {
        this.diagnostics = diagnostics;
        this.globals = globals;
    }

    /// Makes `name` name `type` in the module, replacing what it named before.
    void declareModuleType(String name, Type type) {
        moduleTypes.put(name, type);
    }

    /// Resolves a type as written; reports and returns the error type for a type that cannot be written there.
    Type resolve(TypeSyntax type) {
        return switch (type) {
            case TypeSyntax.Named named -> resolveNamed(named);
            case TypeSyntax.Empty empty -> {
                diagnostics.report(DiagnosticCode.EMPTY_TYPE_MISPLACED, empty.span());
                yield BuiltinType.ERROR;
            }
        };
    }

    /// Resolves a named type: its name, without type arguments, then `?` after a type that can be nullable (milestone
    /// 3 design 3.1).
    private Type resolveNamed(TypeSyntax.Named type) {
        var named = resolveName(type);
        if (named.isError()) {
            return named;
        }
        if (!type.arguments().isEmpty()) {
            diagnostics.report(
                    DiagnosticCode.TYPE_ARGUMENT_COUNT,
                    type.span(),
                    type.name(),
                    "no type arguments",
                    type.arguments().size());
            return BuiltinType.ERROR;
        }
        return type.nullable() ? nullableFormOf(named, type) : named;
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
        var definition = globals.lookup(type.name());
        if (definition != null && definition.signature() instanceof ClassSignature(var declaredClass)) {
            return new JavaClassType(declaredClass);
        }
        var predeclared = PredeclaredNames.lookup(type.name());
        if (predeclared != null && !predeclared.available() && predeclared.kind() == NameKind.TYPE) {
            diagnostics.report(DiagnosticCode.NOT_SUPPORTED_YET, type.span(), type.name());
        } else {
            diagnostics.report(DiagnosticCode.UNKNOWN_TYPE, type.span(), type.name());
        }
        return BuiltinType.ERROR;
    }
}
