package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;

/// Checks that no module variable is used before its initialiser runs (design 2.2).
///
/// Top-level code cannot name a variable before its declaration (E0225), but it can call a function that uses
/// one. After binding, this check computes the variables each function uses, directly or through the functions
/// it calls ([CallGraph]), then walks the top-level statements in order, keeping the variables declared so far:
/// a call of a function, or a named function taken as a value (milestone 6 design 1.4), that uses a variable
/// not yet declared is an error, once per call and variable, in declaration order; so is such a call in the
/// body of a lambda written in top-level code, at any depth, which may run as soon as the lambda exists. A variable's
/// own initialiser
/// runs before it is declared. The check is conservative: a call on a path that never runs still counts.
final class InitialisationOrder {

    private final BindingContext context;
    private final List<ModuleVariableSymbol> variables;
    private final IdentityHashMap<ModuleVariableSymbol, Integer> variableIndices = new IdentityHashMap<>();
    private final CallGraph callGraph;
    private final List<BitSet> usesByFunction;

    /// The variables whose declarations have run, by declaration number.
    private final BitSet declared = new BitSet();

    private InitialisationOrder(
            List<BoundFunction> functions, List<ModuleVariableSymbol> variables, BindingContext context) {
        this.context = context;
        this.variables = variables;
        for (var variable : variables) {
            variableIndices.put(variable, variableIndices.size());
        }
        this.callGraph = new CallGraph(functions, variableIndices);
        this.usesByFunction = callGraph.transitiveUses();
    }

    /// Reports every call in `topLevelStatements` that uses one of `variables` before its declaration has run.
    static void check(
            List<BoundFunction> functions,
            List<BoundStatement> topLevelStatements,
            List<ModuleVariableSymbol> variables,
            BindingContext context) {
        if (variables.isEmpty()) {
            return;
        }
        var order = new InitialisationOrder(functions, variables, context);
        Consumer<BoundExpression> onExpression = expression -> {
            var called = CallGraph.usedFunction(expression);
            if (called != null) {
                order.checkCall(called, expression.span());
            }
        };
        for (var statement : topLevelStatements) {
            LambdaBodies.walk(statement, _ -> {}, onExpression);
            if (statement instanceof BoundStatement.ModuleVariableDeclaration declaration) {
                order.declared.set(order.indexOf(declaration.variable()));
            }
        }
    }

    private void checkCall(FunctionSymbol function, SourceSpan span) {
        var usedTooEarly =
                (BitSet) usesByFunction.get(callGraph.indexOf(function)).clone();
        usedTooEarly.andNot(declared);
        for (var index = usedTooEarly.nextSetBit(0); index >= 0; index = usedTooEarly.nextSetBit(index + 1)) {
            context.report(
                    DiagnosticCode.USED_BEFORE_INITIALISATION,
                    span,
                    variables.get(index).name(),
                    function.qualifiedName());
        }
    }

    private int indexOf(ModuleVariableSymbol variable) {
        var index = variableIndices.get(variable);
        if (index == null) {
            throw new IllegalStateException("not a variable of the module: " + variable);
        }
        return index;
    }
}
