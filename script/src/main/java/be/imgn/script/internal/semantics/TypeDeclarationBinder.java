package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.EnumDeclaration;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.FieldDeclaration;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.StructDeclaration;
import be.imgn.script.internal.syntax.TypeDeclaration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Declares the types of a module (milestone 4 design 1.1, 1.5, 1.7, 2.1), before anything else of the module is
/// bound, so that every function, constant and variable sees every type, wherever it is declared.
///
/// It creates a [StructSymbol] or a [SumTypeSymbol] per declaration and makes its name a top-level name of the
/// module, then resolves the types of the fields and variants, which may name any type of the module, and finally
/// checks that no type contains itself and that each fits the limits ([TypeContainment]).
/// [#declareMethods(FunctionBinder, Map)] then declares the methods and operator definitions, whose signatures may
/// name any type.
///
/// A type that cannot have a layout is **erroneous**: a broken declaration, one without fields or variants, one with
/// a field whose type has an error, one that contains itself or exceeds a limit, and one that contains an erroneous
/// type. Its name then resolves to the error type, so that its uses report nothing more; it never gets a layout, and
/// the `self` of its methods has the error type.
///
/// The fields' defaults, which [#defaults()] lists, are folded on demand by [ConstantResolution] (design 1.8).
final class TypeDeclarationBinder {

    /// The name of the method that gives a type its text form (design 1.5).
    static final String TO_STRING = "toString";

    private final BindingContext context;
    private final String moduleName;

    /// The type declarations of the module and their symbols, in declaration order.
    private final List<TypeDeclaration> declarations = new ArrayList<>();

    private final List<TypeSymbol> symbols = new ArrayList<>();

    /// The symbol of each type declaration, by declaration. Only looked up, never iterated.
    private final IdentityHashMap<TypeDeclaration, TypeSymbol> symbolsByDeclaration = new IdentityHashMap<>();

    /// The erroneous types. Only looked up, never iterated.
    private final Set<TypeSymbol> erroneous = new HashSet<>();

    /// The fields declared with a default, in declaration order.
    private final List<DeclaredDefault> defaults = new ArrayList<>();

    /// The valid types declared, in declaration order.
    private final List<Type> declaredTypes = new ArrayList<>();

    /// The methods and operator definitions of each type declaration, in source order. Only looked up, never
    /// iterated.
    private final IdentityHashMap<TypeDeclaration, List<FunctionDeclaration>> memberFunctions = new IdentityHashMap<>();

    TypeDeclarationBinder(BindingContext context, String moduleName) {
        this.context = context;
        this.moduleName = moduleName;
    }

    /// Declares every type of `module` in its scope and its type resolver.
    void declare(ModuleSyntax module) {
        for (var item : module.items()) {
            if (item instanceof TypeDeclaration declaration) {
                declarations.add(declaration);
            }
        }
        var declared = new ArrayList<TypeSymbol>();
        for (var declaration : declarations) {
            var symbol = createSymbol(declaration);
            symbols.add(symbol);
            symbolsByDeclaration.put(declaration, symbol);
            if (context.checkTypeDeclarable(declaration.name(), declaration.nameSpan())) {
                context.declare(symbol, declaration.nameSpan());
                context.types().declareModuleType(symbol.name(), symbol.type());
                declared.add(symbol);
            }
        }
        for (var index = 0; index < declarations.size(); index++) {
            var declaration = declarations.get(index);
            var symbol = symbols.get(index);
            var membersValid = defineMembers(declaration, symbol);
            if (!membersValid || declaration.broken() || hasNoMembers(symbol)) {
                erroneous.add(symbol);
            }
        }
        var containment = new TypeContainment(context, symbols, erroneous);
        containment.check();
        context.types().checkLimitsWith(containment);
        for (var symbol : declared) {
            if (erroneous.contains(symbol)) {
                context.types().declareModuleType(symbol.name(), BuiltinType.ERROR);
            } else {
                declaredTypes.add(symbol.type());
            }
        }
    }

    /// Declares the methods and operator definitions of every type with `functions`, once
    /// [#declare(ModuleSyntax)] has run, and records the symbol of each one's function in `methodSymbols`, so that
    /// its body is bound with the functions'. [OperatorDefinitions] declares the operator definitions.
    void declareMethods(FunctionBinder functions, Map<FunctionDeclaration, FunctionSymbol> methodSymbols) {
        var operatorDefinitions = new OperatorDefinitions(context);
        for (var index = 0; index < declarations.size(); index++) {
            var declaration = declarations.get(index);
            var symbol = symbols.get(index);
            var selfType = erroneous.contains(symbol) ? BuiltinType.ERROR : symbol.type();
            declareMethodsOf(declaration, symbol, selfType, functions, methodSymbols);
            var members = new ArrayList<>(declaration.methods());
            members.addAll(
                    operatorDefinitions.declare(symbol, selfType, declaration.operators(), functions, methodSymbols));
            members.sort(Comparator.comparingInt(member -> member.span().start()));
            memberFunctions.put(declaration, List.copyOf(members));
            context.recordMemberDeclarations(symbol);
        }
    }

    /// Declares the methods of `declaration`, whose symbol is `symbol` and whose `self` has the type `selfType`. A
    /// method named like a field (of a struct), a variant (of a sum type) or an earlier method of its type is
    /// reported (E0214) and left out of the type, its body still bound; a `toString` that does not give a text form
    /// is reported (E0268).
    private void declareMethodsOf(
            TypeDeclaration declaration,
            TypeSymbol symbol,
            Type selfType,
            FunctionBinder functions,
            Map<FunctionDeclaration, FunctionSymbol> methodSymbols) {
        var names = memberNamesOf(symbol);
        var methods = new ArrayList<FunctionSymbol>();
        for (var methodDeclaration : declaration.methods()) {
            var method = functions.declareMethod(methodDeclaration, symbol, selfType);
            methodSymbols.put(methodDeclaration, method);
            if (!names.add(methodDeclaration.name())) {
                context.report(DiagnosticCode.ALREADY_DEFINED, methodDeclaration.nameSpan(), methodDeclaration.name());
                continue;
            }
            methods.add(method);
            if (methodDeclaration.name().equals(TO_STRING) && method.signatureKnown() && !givesTextForm(method)) {
                context.report(DiagnosticCode.INVALID_TO_STRING, methodDeclaration.nameSpan());
            }
        }
        symbol.defineMethods(methods);
    }

    /// Returns the functions of `declaration`, a type declaration of the module, once
    /// [#declareMethods(FunctionBinder, Map)] has run: its methods and operator definitions in source order.
    List<FunctionDeclaration> functionsOf(TypeDeclaration declaration) {
        var functions = memberFunctions.get(declaration);
        if (functions == null) {
            throw new IllegalArgumentException("not a declaration of the module: " + declaration.name());
        }
        return functions;
    }

    /// Returns the names of the fields of a struct, or of the variants of a sum type, which no method may take.
    private static Set<String> memberNamesOf(TypeSymbol symbol) {
        var names = new HashSet<String>();
        switch (symbol) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    names.add(field.name());
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    names.add(variant.name());
                }
            }
        }
        return names;
    }

    /// Returns whether `method`, a method named `toString`, gives its type a text form: it takes only `self` and
    /// returns a `string` (design 1.5).
    static boolean givesTextForm(FunctionSymbol method) {
        return method.parameterTypes().size() == 1 && method.returnType() == BuiltinType.STRING;
    }

    /// Returns the symbol of `declaration`, a type declaration of the module, once [#declare(ModuleSyntax)] has
    /// run.
    TypeSymbol symbolOf(TypeDeclaration declaration) {
        var symbol = symbolsByDeclaration.get(declaration);
        if (symbol == null) {
            throw new IllegalArgumentException("not a declaration of the module: " + declaration.name());
        }
        return symbol;
    }

    /// Returns the valid types of the module, in declaration order, once [#declare(ModuleSyntax)] has run.
    List<Type> declaredTypes() {
        return List.copyOf(declaredTypes);
    }

    /// Returns the fields declared with a default, in declaration order, once [#declare(ModuleSyntax)] has run.
    List<DeclaredDefault> defaults() {
        return List.copyOf(defaults);
    }

    private TypeSymbol createSymbol(TypeDeclaration declaration) {
        var origin = new TypeOrigin.ModuleOrigin(moduleName);
        return switch (declaration) {
            case StructDeclaration struct -> new StructSymbol(struct.name(), origin, struct.nameSpan());
            case EnumDeclaration sum -> new SumTypeSymbol(sum.name(), origin, sum.nameSpan());
        };
    }

    /// Defines the fields of a struct, or the variants of a sum type, of `declaration` in `symbol`, its symbol.
    /// Returns whether every field's type is valid.
    private boolean defineMembers(TypeDeclaration declaration, TypeSymbol symbol) {
        return switch (declaration) {
            case StructDeclaration struct -> defineFields(struct, (StructSymbol) symbol);
            case EnumDeclaration sum -> defineVariants(sum, (SumTypeSymbol) symbol);
        };
    }

    private static boolean hasNoMembers(TypeSymbol symbol) {
        return switch (symbol) {
            case StructSymbol struct -> struct.fields().isEmpty();
            case SumTypeSymbol sum -> sum.variants().isEmpty();
        };
    }

    /// Resolves the types of the fields of `declaration` and defines them in `symbol`. Returns whether every field's
    /// type is valid.
    private boolean defineFields(StructDeclaration declaration, StructSymbol symbol) {
        var fields = new ArrayList<FieldSymbol>();
        var valid = resolveFields(declaration.fields(), symbol.name(), fields);
        symbol.defineFields(List.copyOf(fields));
        return valid;
    }

    /// Resolves the variants of `declaration` and defines them in `symbol`, each with its tag, its index among the
    /// variants defined. A variant named like an earlier one (E0214), or like a predeclared variant (E0215), is
    /// reported and left out, its fields still resolved. Returns whether every field's type is valid.
    private boolean defineVariants(EnumDeclaration declaration, SumTypeSymbol symbol) {
        var variants = new ArrayList<VariantSymbol>();
        var names = new HashSet<String>();
        var valid = true;
        for (var variant : declaration.variants()) {
            var fields = new ArrayList<FieldSymbol>();
            valid &= resolveFields(variant.fields(), null, fields);
            var predeclared = PredeclaredNames.lookup(variant.name());
            if (predeclared != null && predeclared.kind() == NameKind.VARIANT) {
                context.report(DiagnosticCode.BUILT_IN_NAME_REDEFINED, variant.nameSpan(), variant.name());
            } else if (!names.add(variant.name())) {
                context.report(DiagnosticCode.ALREADY_DEFINED, variant.nameSpan(), variant.name());
            } else {
                variants.add(
                        new VariantSymbol(variant.name(), variants.size(), variant.form(), fields, variant.nameSpan()));
            }
        }
        symbol.defineVariants(variants);
        checkEnumMapping(declaration, symbol);
        return valid;
    }

    /// Checks the variants of `symbol`, the enum `declaration` declares, against the Java enum the engine maps to
    /// it with `Engine.Builder.mapEnum`, if any (design 5.19): each variant without fields, and one per constant,
    /// by name (E0298).
    private void checkEnumMapping(EnumDeclaration declaration, SumTypeSymbol symbol) {
        var mapping = context.javaClasses().enumMapping(moduleName + "." + symbol.name());
        if (mapping.isEmpty()) {
            return;
        }
        var javaEnum = mapping.get();
        var constants = new ArrayList<String>();
        for (var constant : javaEnum.getEnumConstants()) {
            constants.add(((Enum<?>) constant).name());
        }
        var reason = mismatchOf(symbol.variants(), constants, javaEnum);
        if (reason != null) {
            context.report(
                    DiagnosticCode.ENUM_MAPPING_MISMATCH,
                    declaration.nameSpan(),
                    symbol.name(),
                    javaEnum.getName(),
                    reason);
        }
    }

    /// Returns why `variants` do not match the constants `constants` of `javaEnum`, or `null` if they do.
    private static @Nullable String mismatchOf(
            List<VariantSymbol> variants, List<String> constants, Class<?> javaEnum) {
        var names = new HashSet<String>();
        for (var variant : variants) {
            if (!variant.fields().isEmpty()) {
                return "its variant '" + variant.name() + "' has fields";
            }
            if (!constants.contains(variant.name())) {
                return javaEnum.getSimpleName() + " has no constant " + variant.name();
            }
            names.add(variant.name());
        }
        for (var constant : constants) {
            if (!names.contains(constant)) {
                return "it has no variant '" + constant + "'";
            }
        }
        return null;
    }

    /// Resolves the types of `declarations` into `fields`; a field named like an earlier one is reported and left
    /// out. Records the defaults of a struct's fields, `structName` being the struct's name; a variant's fields,
    /// with `null`, have none. Returns whether every field's type is valid.
    private boolean resolveFields(
            List<FieldDeclaration> declarations, @Nullable String structName, List<FieldSymbol> fields) {
        var names = new HashSet<String>();
        var valid = true;
        for (var field : declarations) {
            var type = context.resolveType(field.type());
            valid &= !type.isError();
            if (!names.add(field.name())) {
                context.report(DiagnosticCode.ALREADY_DEFINED, field.nameSpan(), field.name());
                continue;
            }
            var defaultValue = structName == null ? null : field.defaultValue();
            var symbolOfField = new FieldSymbol(field.name(), type, field.nameSpan(), defaultValue != null);
            fields.add(symbolOfField);
            if (defaultValue != null) {
                defaults.add(new DeclaredDefault(structName + "." + field.name(), symbolOfField, defaultValue));
            }
        }
        return valid;
    }

    /// A field declared with a default.
    ///
    /// @param qualifiedName how diagnostics name the field: `Point.x`
    /// @param field the field
    /// @param value the default as written
    record DeclaredDefault(String qualifiedName, FieldSymbol field, Expression value) {}
}
