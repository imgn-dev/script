package be.imgn.script.internal.compiler;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.ConstantSymbol;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.ModuleSymbol;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.Symbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeOrigin;
import be.imgn.script.internal.semantics.TypeSymbol;
import be.imgn.script.internal.semantics.ValueFunction;
import be.imgn.script.internal.semantics.VariantSymbol;
import be.imgn.script.internal.syntax.VariantForm;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.TypeFingerprint;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/// Computes the interface fingerprints of a module's exported definitions (milestone 6 design 6.5): for each
/// exported function, type, constant and variable, and for each method and operator of an exported type, the
/// canonical text of its signature and the layout of every struct and sum type of a module that the signature
/// reaches at any depth, through fields, variants, `Option`, `Result`, collections and function types.
///
/// Types are written as they are named outside every module (`a.Damage` in every module, `a` included), so that
/// the same definition has the same fingerprint wherever it is computed, and a same-named type of another
/// module differs. A type's layout is computed once per interface and memoised; the types of the engine and the
/// built-in types are named but have no layout, since every VM of an engine shares them.
public final class InterfaceFingerprints {

    private final String moduleName;

    /// The layout of each type met so far, and the types its fields hold. Only looked up, never iterated.
    private final Map<TypeSymbol, Layout> layouts = new HashMap<>();

    private InterfaceFingerprints(String moduleName) {
        this.moduleName = moduleName;
    }

    /// Returns the fingerprints of `exports`, the exported symbols of the module `moduleName` in source order,
    /// by key: each export by its name, each type followed by its methods and operators by their method names.
    public static SequencedMap<String, DefinitionFingerprint> of(String moduleName, List<Symbol> exports) {
        var fingerprints = new InterfaceFingerprints(moduleName);
        return CompilingModule.outsideEveryModule(() -> fingerprints.fingerprintsOf(exports));
    }

    /// Returns the fingerprints of `published`, the symbols the module `moduleName` publishes into the global
    /// scope in source order (milestone 6 design 7.2), by path, each named by its path: a function's signature
    /// is written with the path instead of the module and name, so that a module permitted to replace it, whose
    /// function has the same signature, has the same fingerprint (design 7.3); any other publication's is its
    /// export's, since it stays its module's.
    public static SequencedMap<String, DefinitionFingerprint> ofPublications(
            String moduleName, List<Symbol> published) {
        var fingerprints = new InterfaceFingerprints(moduleName);
        return CompilingModule.outsideEveryModule(() -> fingerprints.publicationFingerprintsOf(published));
    }

    private SequencedMap<String, DefinitionFingerprint> publicationFingerprintsOf(List<Symbol> published) {
        var fingerprints = new LinkedHashMap<String, DefinitionFingerprint>();
        for (var symbol : published) {
            var path = symbol.name();
            var export = fingerprintOf(symbol);
            var signature = symbol instanceof FunctionSymbol function
                    ? "fn " + path + "(" + typeList(function.parameterTypes()) + ") -> "
                            + function.returnType().displayName()
                    : export.signature();
            fingerprints.put(path, new DefinitionFingerprint(moduleName, path, path, signature, export.types()));
        }
        return fingerprints;
    }

    private SequencedMap<String, DefinitionFingerprint> fingerprintsOf(List<Symbol> exports) {
        var fingerprints = new LinkedHashMap<String, DefinitionFingerprint>();
        for (var symbol : exports) {
            var fingerprint = fingerprintOf(symbol);
            fingerprints.put(fingerprint.key(), fingerprint);
            if (symbol instanceof TypeSymbol type) {
                for (var method : membersOf(type)) {
                    var member = functionFingerprint(method.methodName(), method);
                    fingerprints.put(member.key(), member);
                }
            }
        }
        return fingerprints;
    }

    private DefinitionFingerprint fingerprintOf(Symbol symbol) {
        return switch (symbol) {
            case FunctionSymbol function -> functionFingerprint(function.name(), function);
            case TypeSymbol type -> {
                var kind = type instanceof StructSymbol ? "struct " : "enum ";
                yield fingerprint(type.name(), kind + qualified(type.name()), List.of(type.type()));
            }
            case ConstantSymbol constant -> {
                var signature = "const " + qualified(constant.name()) + ": "
                        + constant.type().displayName() + " = " + valueText(constant.value());
                yield fingerprint(constant.name(), signature, List.of(constant.type()));
            }
            case ModuleVariableSymbol variable -> {
                var keyword = variable.mutable() ? "var " : "let ";
                var signature = keyword + qualified(variable.name()) + ": "
                        + variable.type().displayName();
                yield fingerprint(variable.name(), signature, List.of(variable.type()));
            }
            case LocalVariable local -> throw new IllegalArgumentException("a local is never exported: " + local);
            case ModuleSymbol module -> throw new IllegalArgumentException("a module is never exported: " + module);
        };
    }

    private static List<FunctionSymbol> membersOf(TypeSymbol type) {
        var members = new ArrayList<>(type.methods());
        for (var operator : type.operators()) {
            members.add(operator.function());
        }
        return members;
    }

    /// Returns the fingerprint of a function, method or operator: its parameter and result types.
    private DefinitionFingerprint functionFingerprint(String key, FunctionSymbol function) {
        var types = new ArrayList<>(function.parameterTypes());
        types.add(function.returnType());
        var signature = "fn " + qualified(function.qualifiedName()) + "(" + typeList(function.parameterTypes())
                + ") -> " + function.returnType().displayName();
        return new DefinitionFingerprint(
                moduleName, key, qualified(function.qualifiedName()), signature, reachedLayouts(types));
    }

    private DefinitionFingerprint fingerprint(String key, String signature, List<Type> types) {
        return new DefinitionFingerprint(moduleName, key, qualified(key), signature, reachedLayouts(types));
    }

    private String qualified(String name) {
        return moduleName + "." + name;
    }

    /// Returns the layout of each type of a module that `types` reach at any depth, each once, in the order of
    /// a breadth-first walk.
    private List<TypeFingerprint> reachedLayouts(List<Type> types) {
        var reached = new ArrayList<TypeFingerprint>();
        var seen = new HashSet<TypeSymbol>();
        var pending = new ArrayDeque<Type>(types);
        while (!pending.isEmpty()) {
            var type = pending.removeFirst();
            var symbol = TypeSymbol.of(type);
            if (symbol != null && symbol.origin() instanceof TypeOrigin.ModuleOrigin && seen.add(symbol)) {
                var layout = layoutOf(symbol);
                reached.add(layout.fingerprint());
                pending.addAll(layout.fieldTypes());
            }
            pending.addAll(typeArgumentsOf(type));
        }
        return reached;
    }

    /// Returns the types `type` is built from besides its fields: the payloads of an `Option` or a `Result`,
    /// the elements, keys and values of a collection, the parameters and result of a function type. A nullable
    /// type's base is never a type of a module.
    private static List<Type> typeArgumentsOf(Type type) {
        return switch (type) {
            case OptionType(var valueType) -> List.of(valueType);
            case ResultType(var valueType, var errorType) -> List.of(valueType, errorType);
            case ListType(var elementType) -> List.of(elementType);
            case ArrayType(var elementType) -> List.of(elementType);
            case MapType(var keyType, var valueType) -> List.of(keyType, valueType);
            case FunctionType(var parameterTypes, var resultType) -> {
                var types = new ArrayList<>(parameterTypes);
                types.add(resultType);
                yield types;
            }
            default -> List.of();
        };
    }

    private Layout layoutOf(TypeSymbol symbol) {
        var known = layouts.get(symbol);
        if (known != null) {
            return known;
        }
        var parts = new ArrayList<String>();
        var fieldTypes = new ArrayList<Type>();
        switch (symbol) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    parts.add("field " + fieldText(field));
                    fieldTypes.add(field.type());
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    for (var field : variant.fields()) {
                        fieldTypes.add(field.type());
                    }
                    parts.add("variant " + variantText(variant));
                }
            }
        }
        var layout = new Layout(new TypeFingerprint(symbol.type().displayName(), parts), fieldTypes);
        layouts.put(symbol, layout);
        return layout;
    }

    /// Returns `variant` as it is declared, its form told by its punctuation: `Hit { amount: i32 }`,
    /// `Hit(i32)` or `Miss`.
    private static String variantText(VariantSymbol variant) {
        var named = variant.form() == VariantForm.NAMED;
        var fields = new ArrayList<String>();
        for (var field : variant.fields()) {
            fields.add(named ? fieldText(field) : field.type().displayName());
        }
        return switch (variant.form()) {
            case NAMED -> variant.name() + " { " + String.join(", ", fields) + " }";
            case POSITIONAL -> variant.name() + "(" + String.join(", ", fields) + ")";
            case UNIT -> variant.name();
        };
    }

    /// Returns `amount: i32`, or `amount: i32 = 3` for a field with a default, which importers fold into their
    /// constructions.
    private static String fieldText(FieldSymbol field) {
        var text = field.name() + ": " + field.type().displayName();
        var defaultValue = field.defaultValue();
        return defaultValue == null ? text : text + " = " + valueText(defaultValue);
    }

    /// Returns the canonical text of a folded value: a constant's value or a field's default. A function in it
    /// is written as its identity (milestone 6 design 1.6, plan amendment 63), so that an importer that links
    /// it from the exporting installation finds the same function there.
    static String valueText(@Nullable Object value) {
        return switch (value) {
            case null -> "null";
            case Integer integer -> integer.toString();
            case Float number -> "f32(0x" + Integer.toHexString(Float.floatToRawIntBits(number)) + ")";
            case Boolean bool -> bool.toString();
            case String string -> "string(" + string.length() + ":" + string + ")";
            case BoundExpression expression -> expressionText(expression);
            default -> throw new IllegalArgumentException("not a folded value: " + value);
        };
    }

    private static String expressionText(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.IntegerLiteral literal -> valueText(literal.value());
            case BoundExpression.FloatLiteral literal -> valueText(literal.value());
            case BoundExpression.BooleanLiteral literal -> valueText(literal.value());
            case BoundExpression.StringLiteral literal -> valueText(literal.value());
            case BoundExpression.NullLiteral _ -> valueText(null);
            case BoundExpression.FunctionConstant function -> functionText(function.function());
            case BoundExpression.EmptyCollection empty ->
                "empty " + empty.type().displayName();
            case BoundExpression.CompoundConstant compound -> {
                var scalars = new ArrayList<String>();
                for (var scalar : compound.scalars()) {
                    scalars.add(valueText(scalar));
                }
                yield compound.type().displayName() + "{" + String.join(", ", scalars) + "}";
            }
            default -> throw new IllegalArgumentException("not a folded value: " + expression);
        };
    }

    /// Returns the text of a function a folded value holds: its identity, its module included, or for a value
    /// taken through a global path, `global` and the path (milestone 6 design 1.6).
    private static String functionText(ValueFunction function) {
        return switch (function) {
            case FunctionSymbol named when named.globalPath() != null -> "fn global." + named.globalPath();
            case FunctionSymbol named -> "fn " + named.module() + "." + named.qualifiedName();
            case LambdaSymbol lambda -> "lambda " + identityText(CanonicalSyntax.identityOf(lambda.module(), lambda));
        };
    }

    private static String identityText(FunctionIdentity identity) {
        var text = new StringBuilder(identity.module());
        var parts = new ArrayList<String>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            parts.addFirst(part.name() + "#" + part.ordinal() + "@" + Long.toHexString(part.fingerprint()));
        }
        for (var part : parts) {
            text.append('/').append(part);
        }
        return text.toString();
    }

    private static String typeList(List<Type> types) {
        var names = new ArrayList<String>();
        for (var type : types) {
            names.add(type.displayName());
        }
        return String.join(", ", names);
    }

    /// The layout of one type, and the types of its fields, which the walk visits next.
    private record Layout(TypeFingerprint fingerprint, List<Type> fieldTypes) {}
}
