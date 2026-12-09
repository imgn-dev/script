package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import java.util.ArrayList;
import java.util.List;

/// Declares the module's functions and binds their bodies (design 4). Every function is declared before any code is
/// bound, so that calls may precede the declaration and functions may call each other.
final class FunctionBinder {

    /// The JVM's limit on parameter slots. A parameter takes one slot per scalar of its type (milestone 4 design 1.7).
    private static final int MAXIMUM_PARAMETER_SLOTS = 255;

    private final BindingContext context;
    private final StatementBinder statements;

    FunctionBinder(BindingContext context, StatementBinder statements) {
        this.context = context;
        this.statements = statements;
    }

    /// Creates the symbol of a function and declares it in the module scope, unless its name cannot be declared there;
    /// the symbol is returned either way, so that its body is still checked.
    FunctionSymbol declare(FunctionDeclaration declaration) {
        var parameterTypes = new ArrayList<Type>();
        for (var parameter : declaration.parameters()) {
            parameterTypes.add(context.resolveType(parameter.type()));
        }
        var returnTypeSyntax = declaration.returnType();
        Type returnType = returnTypeSyntax == null ? BuiltinType.UNIT : context.resolveType(returnTypeSyntax);
        if (declaration.broken()) {
            returnType = BuiltinType.ERROR;
        }
        var slots = parameterSlots(parameterTypes);
        if (slots > MAXIMUM_PARAMETER_SLOTS) {
            context.report(DiagnosticCode.TOO_MANY_PARAMETER_SLOTS, declaration.nameSpan(), declaration.name(), slots);
        }
        var symbol = new FunctionSymbol(
                declaration.name(),
                parameterTypes,
                returnType,
                declaration.exported(),
                !declaration.broken(),
                declaration.nameSpan());
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.scope().declare(symbol);
        }
        return symbol;
    }

    /// Returns how many parameter slots parameters of `types` take: the scalars of each type's layout, and one for a
    /// type with an error, which has no layout.
    private int parameterSlots(List<Type> types) {
        var slots = 0;
        for (var type : types) {
            slots += type.isError() ? 1 : context.layouts().layoutOf(type).scalarCount();
        }
        return slots;
    }

    /// Binds the body of a declared function. A function that returns a value must not reach the end of its body: if
    /// it can, the error says to use `return` when the body ends with a value (directly, or in the blocks of a
    /// final `if` or block), and that a value is missing otherwise.
    BoundFunction bind(FunctionDeclaration declaration, FunctionSymbol symbol) {
        var topLevelReachable = context.enterFunction(symbol);
        context.enterScope();
        try {
            var parameters = declareParameters(declaration, symbol);
            var returnType = symbol.returnType();
            var returnsValue = returnType != BuiltinType.UNIT && !returnType.isError();
            // A function body starts with an empty operand stack (milestone 3 design 6.3).
            var body =
                    context.withStackEmpty(true, () -> statements.bindFunctionBody(declaration.body(), returnsValue));
            var unusedAtEnd = body.unusedAtEnd();
            if (returnsValue && body.block().completesNormally()) {
                if (unusedAtEnd.isEmpty()) {
                    context.report(
                            DiagnosticCode.MISSING_RETURN,
                            declaration.nameSpan(),
                            symbol.name(),
                            returnType.displayName());
                } else {
                    context.report(DiagnosticCode.TRAILING_EXPRESSION_INSTEAD_OF_RETURN, unusedAtEnd.getFirst());
                }
            } else {
                for (var unused : unusedAtEnd) {
                    context.report(DiagnosticCode.UNUSED_EXPRESSION, unused);
                }
            }
            return new BoundFunction(symbol, parameters, body.block());
        } finally {
            context.exitScope();
            context.exitFunction(topLevelReachable);
        }
    }

    private List<LocalVariable> declareParameters(FunctionDeclaration declaration, FunctionSymbol symbol) {
        var parameters = new ArrayList<LocalVariable>();
        var types = symbol.parameterTypes();
        for (var index = 0; index < declaration.parameters().size(); index++) {
            var parameter = declaration.parameters().get(index);
            var variable =
                    new LocalVariable(parameter.name(), types.get(index), LocalKind.PARAMETER, parameter.nameSpan());
            if (context.checkDeclarable(parameter.name(), parameter.nameSpan())) {
                context.scope().declare(variable);
            }
            parameters.add(variable);
        }
        return parameters;
    }
}
