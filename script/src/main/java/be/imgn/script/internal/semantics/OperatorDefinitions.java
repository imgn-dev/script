package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.OperatorDeclaration;
import be.imgn.script.internal.syntax.TokenKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// Declares the operator definitions of a type (milestone 4 design 5). Each is a function of the type, named as
/// [OverloadableOperator] says, whose body is bound with the functions'.
///
/// A definition is well-formed when it takes as many parameters as its operator (E0265: two for `+ * / % <`, one or
/// two for `-`), one of them of the declaring type (E0264: `self`, or a parameter of that type), and when a `<`
/// returns a `bool` (E0266). A malformed definition stays among the type's definitions with an unknown signature,
/// so that the operations that would call it report nothing more. A well-formed definition of an operator with the
/// same parameter types as an earlier one is reported (E0214) and left out of the type, its body still bound.
final class OperatorDefinitions {

    private final BindingContext context;

    OperatorDefinitions(BindingContext context) {
        this.context = context;
    }

    /// Declares `declarations`, the operator definitions of `owner`, whose `self` has the type `selfType`, with
    /// `functions`, and defines them in `owner`. Records each definition's function with its symbol in
    /// `functionSymbols`, and returns those functions in declaration order.
    List<FunctionDeclaration> declare(
            TypeSymbol owner,
            Type selfType,
            List<OperatorDeclaration> declarations,
            FunctionBinder functions,
            Map<FunctionDeclaration, FunctionSymbol> functionSymbols) {
        var definitions = new ArrayList<OperatorDefinition>();
        var declared = new ArrayList<FunctionDeclaration>();
        for (var index = 0; index < declarations.size(); index++) {
            var declaration = declarations.get(index);
            var operator = OverloadableOperator.declaredAs(
                    declaration.operator(), declaration.parameters().size());
            var function = declaration.asFunction(operator.functionName(index));
            var symbol = functions.declareOperator(
                    function,
                    owner,
                    selfType,
                    (parameterTypes, returnType) ->
                            checkShape(declaration, operator, owner, parameterTypes, returnType));
            functionSymbols.put(function, symbol);
            declared.add(function);
            if (isDuplicate(operator, symbol, definitions)) {
                context.report(DiagnosticCode.ALREADY_DEFINED, declaration.operatorSpan(), symbol.displayName());
            } else {
                definitions.add(new OperatorDefinition(operator, symbol));
            }
        }
        owner.defineOperators(definitions);
        return declared;
    }

    /// Returns whether `symbol`, a definition of `operator`, is well-formed and takes the same parameter types as
    /// one of the well-formed `definitions` of the same operator.
    private static boolean isDuplicate(
            OverloadableOperator operator, FunctionSymbol symbol, List<OperatorDefinition> definitions) {
        if (!symbol.signatureKnown()) {
            return false;
        }
        for (var definition : definitions) {
            var earlier = definition.function();
            if (definition.operator() == operator
                    && earlier.signatureKnown()
                    && earlier.parameterTypes().equals(symbol.parameterTypes())) {
                return true;
            }
        }
        return false;
    }

    /// Reports what is wrong with the shape of `declaration`, a definition of `operator` in `owner` whose parameters
    /// have `parameterTypes` and which returns `returnType`, and returns whether it is well-formed. A type with an
    /// error was reported already, and leaves the definition malformed without a further report.
    private boolean checkShape(
            OperatorDeclaration declaration,
            OverloadableOperator operator,
            TypeSymbol owner,
            List<Type> parameterTypes,
            Type returnType) {
        if (parameterTypes.size() != operator.parameterCount()) {
            var expected = declaration.operator() == TokenKind.MINUS ? "one or two parameters" : "two parameters";
            context.report(
                    DiagnosticCode.OPERATOR_PARAMETER_COUNT,
                    declaration.operatorSpan(),
                    declaration.symbol(),
                    expected);
            return false;
        }
        return hasNoError(parameterTypes, returnType)
                && takesOwnType(declaration, owner, parameterTypes)
                && returnsBoolIfLess(declaration, operator, returnType);
    }

    private static boolean hasNoError(List<Type> parameterTypes, Type returnType) {
        for (var type : parameterTypes) {
            if (type.isError()) {
                return false;
            }
        }
        return !returnType.isError();
    }

    /// Returns whether one of `parameterTypes` is the declaring type `owner`'s, and reports the definition otherwise
    /// (E0264).
    private boolean takesOwnType(OperatorDeclaration declaration, TypeSymbol owner, List<Type> parameterTypes) {
        var ownType = owner.type();
        if (parameterTypes.contains(ownType)) {
            return true;
        }
        context.report(
                DiagnosticCode.OPERATOR_WITHOUT_OWN_TYPE,
                declaration.operatorSpan(),
                declaration.symbol(),
                ownType.displayName(),
                ownType.displayName());
        return false;
    }

    /// Returns whether `returnType` suits `operator`: any type does, but `<` must return a `bool`, which is reported
    /// otherwise (E0266) on the return type.
    private boolean returnsBoolIfLess(OperatorDeclaration declaration, OverloadableOperator operator, Type returnType) {
        if (operator != OverloadableOperator.LESS || returnType.equals(BuiltinType.BOOL)) {
            return true;
        }
        var returnTypeSyntax = declaration.returnType();
        var span = returnTypeSyntax == null ? declaration.operatorSpan() : returnTypeSyntax.span();
        context.report(DiagnosticCode.LESS_THAN_NOT_BOOL, span);
        return false;
    }
}
