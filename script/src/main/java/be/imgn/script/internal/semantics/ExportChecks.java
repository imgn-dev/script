package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.Set;

/// Checks that the exported declarations of a module use no type private to it (E0305, milestone 6 design 6.1):
/// otherwise an importer could hold values of a type it cannot name.
///
/// What is checked, at any depth (inside `Option`, `Result`, collections and function types): the parameters
/// and result of an exported function, the type of an exported variable or constant, the fields of an exported
/// struct, the fields of an exported enum's variants, and the parameters and results of their methods and
/// operators, which are exported with their type. Each private type is reported once per declaration, at the
/// declaration's name.
///
/// It also checks the parameter slots of what other modules and the host call (E0234, plan amendment 105): an
/// exported function, published or not, takes at most [Limits#MAX_EXPORTED_PARAMETER_SLOTS], since the host calls
/// it; a method or operator of an exported type at most [Limits#MAX_FUNCTION_VALUE_PARAMETER_SLOTS], since an
/// importer calls it through a call site's invoker. Beyond the JVM's 255, [FunctionBinder] has reported it.
final class ExportChecks {

    private static final String METHOD_OF_EXPORTED_TYPE = " for a method of an exported type";

    private final BindingContext context;
    private final String moduleName;

    /// The module's exported types. Only looked up, never iterated.
    private final Set<TypeSymbol> exportedTypes = new HashSet<>();

    private ExportChecks(BindingContext context, String moduleName) {
        this.context = context;
        this.moduleName = moduleName;
    }

    /// Checks `declarations`, the exported declarations of the module `moduleName` in source order, and returns
    /// their symbols in that order.
    static List<Symbol> check(List<ExportedDeclaration> declarations, String moduleName, BindingContext context) {
        var checks = new ExportChecks(context, moduleName);
        var symbols = new ArrayList<Symbol>();
        for (var declaration : declarations) {
            symbols.add(declaration.symbol());
            if (declaration.symbol() instanceof TypeSymbol type) {
                checks.exportedTypes.add(type);
            }
        }
        for (var declaration : declarations) {
            checks.check(declaration);
        }
        return symbols;
    }

    private void check(ExportedDeclaration declaration) {
        var span = declaration.nameSpan();
        switch (declaration.symbol()) {
            case FunctionSymbol function -> {
                checkTypes("function", function.name(), function.name(), signatureOf(function), span);
                checkSlots(function, Limits.MAX_EXPORTED_PARAMETER_SLOTS, " for an exported function");
            }
            case StructSymbol struct -> {
                checkTypes("struct", struct.name(), struct.name(), typesOf(struct.fields()), span);
                checkMembers(struct);
            }
            case SumTypeSymbol sum -> {
                var fieldTypes = new ArrayList<Type>();
                for (var variant : sum.variants()) {
                    fieldTypes.addAll(typesOf(variant.fields()));
                }
                checkTypes("enum", sum.name(), sum.name(), fieldTypes, span);
                checkMembers(sum);
            }
            case ConstantSymbol constant ->
                checkTypes("constant", constant.name(), constant.name(), List.of(constant.type()), span);
            case ModuleVariableSymbol variable ->
                checkTypes("variable", variable.name(), variable.name(), List.of(variable.type()), span);
            case LocalVariable local ->
                throw new IllegalArgumentException("a local is never exported: " + local.name());
            case ModuleSymbol module ->
                throw new IllegalArgumentException("an imported module is never exported: " + module.name());
        }
    }

    /// Checks the methods and operator definitions of `type`, an exported type, which are exported with it.
    private void checkMembers(TypeSymbol type) {
        for (var method : type.methods()) {
            checkTypes("method", method.qualifiedName(), type.name(), signatureOf(method), method.nameSpan());
            checkSlots(method, Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS, METHOD_OF_EXPORTED_TYPE);
        }
        for (var operator : type.operators()) {
            var function = operator.function();
            checkTypes("operator", function.qualifiedName(), type.name(), signatureOf(function), function.nameSpan());
            checkSlots(function, Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS, METHOD_OF_EXPORTED_TYPE);
        }
    }

    /// Reports `function` if its parameters need more than `limit` slots, but no more than the JVM allows: E0234,
    /// its message ending with `where`.
    private void checkSlots(FunctionSymbol function, int limit, String where) {
        var slots = FunctionBinder.parameterSlots(context, function.parameterTypes());
        if (slots > limit && slots <= Limits.MAX_PARAMETER_SLOTS) {
            context.report(
                    DiagnosticCode.TOO_MANY_PARAMETER_SLOTS,
                    function.nameSpan(),
                    function.qualifiedName(),
                    slots,
                    limit,
                    where);
        }
    }

    /// Reports each private type `types` use, at `span`: the declaration of kind `kind` (as E0305 names it) is
    /// named `name`, and keeping `keptName` private is the other fix.
    private void checkTypes(String kind, String name, String keptName, List<Type> types, SourceSpan span) {
        for (var privateType : privateTypesIn(types)) {
            var typeName = privateType.name();
            context.report(DiagnosticCode.PRIVATE_TYPE_EXPORTED, span, kind, name, typeName, typeName, keptName);
        }
    }

    /// Returns the types private to the module that `types` name at any depth, each once, in the order a
    /// breadth-first walk finds them.
    private SequencedSet<TypeSymbol> privateTypesIn(List<Type> types) {
        var found = new LinkedHashSet<TypeSymbol>();
        var pending = new ArrayDeque<Type>(types);
        while (!pending.isEmpty()) {
            var type = pending.removeFirst();
            var symbol = TypeSymbol.of(type);
            if (symbol != null && isPrivate(symbol)) {
                found.add(symbol);
            }
            pending.addAll(typeArgumentsOf(type));
        }
        return found;
    }

    private boolean isPrivate(TypeSymbol symbol) {
        return symbol.origin() instanceof TypeOrigin.ModuleOrigin(var declaringModule)
                && declaringModule.equals(moduleName)
                && !exportedTypes.contains(symbol);
    }

    /// Returns the types `type` is built from: the payloads of an `Option` or a `Result`, the elements, keys
    /// and values of a collection, the parameters and result of a function type. A struct or sum type is not
    /// built from its fields here: an exported one has its fields checked as a declaration of its own.
    private static List<Type> typeArgumentsOf(Type type) {
        return switch (type) {
            case OptionType(var valueType) -> List.of(valueType);
            case ResultType(var valueType, var errorType) -> List.of(valueType, errorType);
            case ListType(var elementType) -> List.of(elementType);
            case ArrayType(var elementType) -> List.of(elementType);
            case MapType(var keyType, var valueType) -> List.of(keyType, valueType);
            case FunctionType function -> signatureOf(function.parameterTypes(), function.resultType());
            default -> List.of();
        };
    }

    private static List<Type> signatureOf(FunctionSymbol function) {
        return signatureOf(function.parameterTypes(), function.returnType());
    }

    private static List<Type> signatureOf(List<Type> parameterTypes, Type resultType) {
        var types = new ArrayList<>(parameterTypes);
        types.add(resultType);
        return types;
    }

    private static List<Type> typesOf(List<FieldSymbol> fields) {
        var types = new ArrayList<Type>();
        for (var field : fields) {
            types.add(field.type());
        }
        return types;
    }

    /// An exported declaration of a module: its symbol, where its name is written, where E0305 and E0306 are
    /// reported, and whether it is also published into the global scope.
    ///
    /// @param symbol the symbol of the function, type, constant or module variable
    /// @param nameSpan where its name is written
    /// @param published whether `export global` publishes it (milestone 6 design 7.2)
    record ExportedDeclaration(Symbol symbol, SourceSpan nameSpan, boolean published) {}
}
