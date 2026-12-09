package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.StructDeclaration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/// Declares the types of a module (milestone 4 design 1.1, 1.7), before anything else of the module is bound, so that
/// every function, constant and variable sees every type, wherever it is declared.
///
/// It creates a [StructSymbol] per declaration and makes its name a top-level name of the module, then resolves the
/// fields' types, which may name any type of the module, and finally checks that no type contains itself and that
/// each fits the limits ([TypeContainment]).
///
/// A type that cannot have a layout is **erroneous**: a broken declaration, one without fields, one with a field
/// whose type has an error, one that contains itself or exceeds a limit, and one that contains an erroneous type. Its
/// name then resolves to the error type, so that its uses report nothing more; it never gets a layout.
final class TypeDeclarationBinder {

    private final BindingContext context;
    private final String moduleName;

    TypeDeclarationBinder(BindingContext context, String moduleName) {
        this.context = context;
        this.moduleName = moduleName;
    }

    /// Declares every type of `module` in its scope and its type resolver.
    void declare(ModuleSyntax module) {
        var declarations = new ArrayList<StructDeclaration>();
        for (var item : module.items()) {
            if (item instanceof StructDeclaration declaration) {
                declarations.add(declaration);
            }
        }
        var symbols = new ArrayList<StructSymbol>();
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
        var erroneous = new HashSet<StructSymbol>();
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
            }
        }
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
                fields.add(new FieldSymbol(field.name(), type, field.nameSpan()));
            } else {
                context.report(DiagnosticCode.ALREADY_DEFINED, field.nameSpan(), field.name());
            }
        }
        symbol.defineFields(List.copyOf(fields));
        return valid;
    }
}
