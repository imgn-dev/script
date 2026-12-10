package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.StructDeclaration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Declares the types of a module (milestone 4 design 1.1, 1.5, 1.7), before anything else of the module is bound,
/// so that every function, constant and variable sees every type, wherever it is declared.
///
/// It creates a [StructSymbol] per declaration and makes its name a top-level name of the module, then resolves the
/// fields' types, which may name any type of the module, and finally checks that no type contains itself and that
/// each fits the limits ([TypeContainment]). [#declareMethods(FunctionBinder, Map)] then declares the methods,
/// whose signatures may name any type.
///
/// A type that cannot have a layout is **erroneous**: a broken declaration, one without fields, one with a field
/// whose type has an error, one that contains itself or exceeds a limit, and one that contains an erroneous type.
/// Its name then resolves to the error type, so that its uses report nothing more; it never gets a layout, and the
/// `self` of its methods has the error type.
///
/// The fields' defaults, which [#defaults()] lists, are folded on demand by [ConstantResolution] (design 1.8).
final class TypeDeclarationBinder {

    /// The name of the method that gives a type its text form (design 1.5).
    static final String TO_STRING = "toString";

    private final BindingContext context;
    private final String moduleName;

    /// The struct declarations of the module and their symbols, in declaration order.
    private final List<StructDeclaration> declarations = new ArrayList<>();

    private final List<StructSymbol> symbols = new ArrayList<>();

    /// The erroneous structs. Only looked up, never iterated.
    private final Set<StructSymbol> erroneous = new HashSet<>();

    /// The fields declared with a default, in declaration order.
    private final List<DeclaredDefault> defaults = new ArrayList<>();

    /// The valid types declared, in declaration order.
    private final List<Type> declaredTypes = new ArrayList<>();

    TypeDeclarationBinder(BindingContext context, String moduleName) {
        this.context = context;
        this.moduleName = moduleName;
    }

    /// Declares every type of `module` in its scope and its type resolver.
    void declare(ModuleSyntax module) {
        for (var item : module.items()) {
            if (item instanceof StructDeclaration declaration) {
                declarations.add(declaration);
            }
        }
        var declared = new ArrayList<StructSymbol>();
        for (var declaration : declarations) {
            var symbol = createSymbol(declaration);
            symbols.add(symbol);
            if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
                context.scope().declare(symbol);
                context.types().declareModuleType(symbol.name(), new StructType(symbol));
                declared.add(symbol);
            }
        }
        for (var index = 0; index < declarations.size(); index++) {
            var declaration = declarations.get(index);
            var symbol = symbols.get(index);
            var fieldsValid = defineFields(declaration, symbol);
            if (!fieldsValid || declaration.broken() || symbol.fields().isEmpty()) {
                erroneous.add(symbol);
            }
        }
        new TypeContainment(context, symbols, erroneous).check();
        for (var symbol : declared) {
            if (erroneous.contains(symbol)) {
                context.types().declareModuleType(symbol.name(), BuiltinType.ERROR);
            } else {
                declaredTypes.add(new StructType(symbol));
            }
        }
    }

    /// Declares the methods of every type with `functions`, once [#declare(ModuleSyntax)] has run, and records the
    /// symbol of each method's declaration in `methodSymbols`, so that its body is bound with the functions'.
    /// A method named like a field or an earlier method of its type is reported (E0214) and left out of the type,
    /// its body still bound; a `toString` that does not give a text form is reported (E0268).
    void declareMethods(FunctionBinder functions, Map<FunctionDeclaration, FunctionSymbol> methodSymbols) {
        for (var index = 0; index < declarations.size(); index++) {
            var symbol = symbols.get(index);
            Type selfType = erroneous.contains(symbol) ? BuiltinType.ERROR : new StructType(symbol);
            var names = new HashSet<String>();
            for (var field : symbol.fields()) {
                names.add(field.name());
            }
            var methods = new ArrayList<FunctionSymbol>();
            for (var declaration : declarations.get(index).methods()) {
                var method = functions.declareMethod(declaration, symbol, selfType);
                methodSymbols.put(declaration, method);
                if (!names.add(declaration.name())) {
                    context.report(DiagnosticCode.ALREADY_DEFINED, declaration.nameSpan(), declaration.name());
                    continue;
                }
                methods.add(method);
                if (declaration.name().equals(TO_STRING) && method.signatureKnown() && !givesTextForm(method)) {
                    context.report(DiagnosticCode.INVALID_TO_STRING, declaration.nameSpan());
                }
            }
            symbol.defineMethods(methods);
        }
    }

    /// Returns whether `method`, a method named `toString`, gives its type a text form: it takes only `self` and
    /// returns a `string` (design 1.5).
    static boolean givesTextForm(FunctionSymbol method) {
        return method.parameterTypes().size() == 1 && method.returnType() == BuiltinType.STRING;
    }

    /// Returns the valid types of the module, in declaration order, once [#declare(ModuleSyntax)] has run.
    List<Type> declaredTypes() {
        return List.copyOf(declaredTypes);
    }

    /// Returns the fields declared with a default, in declaration order, once [#declare(ModuleSyntax)] has run.
    List<DeclaredDefault> defaults() {
        return List.copyOf(defaults);
    }

    private StructSymbol createSymbol(StructDeclaration declaration) {
        return new StructSymbol(declaration.name(), new TypeOrigin.ModuleOrigin(moduleName), declaration.nameSpan());
    }

    /// Resolves the types of the fields of `declaration` and defines them in `symbol`; a field named like an earlier
    /// one is reported and left out. Returns whether every field's type is valid.
    private boolean defineFields(StructDeclaration declaration, StructSymbol symbol) {
        var fields = new ArrayList<FieldSymbol>();
        var names = new HashSet<String>();
        var valid = true;
        for (var field : declaration.fields()) {
            var type = context.resolveType(field.type());
            valid &= !type.isError();
            if (names.add(field.name())) {
                var defaultValue = field.defaultValue();
                var symbolOfField = new FieldSymbol(field.name(), type, field.nameSpan(), defaultValue != null);
                fields.add(symbolOfField);
                if (defaultValue != null) {
                    defaults.add(new DeclaredDefault(symbol.name() + "." + field.name(), symbolOfField, defaultValue));
                }
            } else {
                context.report(DiagnosticCode.ALREADY_DEFINED, field.nameSpan(), field.name());
            }
        }
        symbol.defineFields(List.copyOf(fields));
        return valid;
    }

    /// A field declared with a default.
    ///
    /// @param qualifiedName how diagnostics name the field: `Point.x`
    /// @param field the field
    /// @param value the default as written
    record DeclaredDefault(String qualifiedName, FieldSymbol field, Expression value) {}
}
