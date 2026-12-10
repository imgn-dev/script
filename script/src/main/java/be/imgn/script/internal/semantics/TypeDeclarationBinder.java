package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.StructDeclaration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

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
///
/// Once every top-level constant is folded, [#bindDefaults(ExpressionBinder, ConstantBinder)] binds the fields'
/// defaults (design 1.8).
final class TypeDeclarationBinder {

    /// How E0226 names a field's default: `the default of field 'Point.x' is not a constant expression`.
    private static final String FIELD_DEFAULT = "default of field";

    private final BindingContext context;
    private final String moduleName;

    /// The fields declared with a default, in declaration order, as [#bindDefaults(ExpressionBinder, ConstantBinder)]
    /// binds them.
    private final List<DeclaredDefault> defaults = new ArrayList<>();

    /// The valid types declared, in declaration order.
    private final List<Type> declaredTypes = new ArrayList<>();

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
            } else {
                declaredTypes.add(new StructType(symbol));
            }
        }
    }

    /// Returns the valid types of the module, in declaration order, once [#declare(ModuleSyntax)] has run.
    List<Type> declaredTypes() {
        return List.copyOf(declaredTypes);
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

    /// Binds and folds the defaults of the fields (design 1.8), after every top-level constant is folded and while
    /// the module variables are not declared yet, so that a default may use every constant of the module and naming
    /// a module variable is not constant (E0226).
    ///
    /// A default is a scalar constant or `null`; a default of a struct type is not constant until struct constants
    /// exist (E0226). The defaults of the other fields are bound first, so that a construction in a struct-typed
    /// default sees them.
    void bindDefaults(ExpressionBinder expressions, ConstantBinder constants) {
        for (var declared : defaults) {
            if (!(declared.field().type() instanceof StructType)) {
                bindDefault(declared, expressions, constants);
            }
        }
        for (var declared : defaults) {
            if (declared.field().type() instanceof StructType) {
                bindDefault(declared, expressions, constants);
            }
        }
    }

    /// Binds the default of one field: it must be assignable to the field's type and fold to a constant, or be
    /// `null` for a nullable field.
    private void bindDefault(DeclaredDefault declared, ExpressionBinder expressions, ConstantBinder constants) {
        var field = declared.field();
        field.resolveDefault(foldDefault(declared, expressions, constants));
    }

    /// Returns the folded default of a field, or `null` after reporting why it has none; a default with an error
    /// gives `null` silently.
    private BoundExpression.@Nullable Literal foldDefault(
            DeclaredDefault declared, ExpressionBinder expressions, ConstantBinder constants) {
        var field = declared.field();
        var syntax = declared.value();
        var value = context.requireType(context.inFieldDefault(() -> expressions.bindValue(syntax)), field.type());
        if (context.takeUndeclaredModuleVariableUse()) {
            context.report(DiagnosticCode.NOT_CONSTANT, syntax.span(), FIELD_DEFAULT, declared.qualifiedName());
            return null;
        }
        if (value.type().isError() || field.type().isError()) {
            return null;
        }
        if (value instanceof BoundExpression.NullLiteral nullLiteral) {
            return nullLiteral;
        }
        return switch (context.folder().fold(value)) {
            case ConstantFolder.Value folded -> ConstantFolder.literalOf(folded.value(), value.span());
            case ConstantFolder.Failure failure -> {
                constants.reportFailure(failure, syntax.span(), field.span(), FIELD_DEFAULT, declared.qualifiedName());
                yield null;
            }
        };
    }

    /// A field declared with a default.
    ///
    /// @param qualifiedName how diagnostics name the field: `Point.x`
    /// @param field the field
    /// @param value the default as written
    private record DeclaredDefault(String qualifiedName, FieldSymbol field, Expression value) {}
}
