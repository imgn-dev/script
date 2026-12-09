package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The state the statement and expression binders share while they check one module: the diagnostics, the current
/// scope, whether the code being bound can be reached, the enclosing loops, and the constant folder.
final class BindingContext {

    private static final Map<String, BuiltinType> TYPES_BY_NAME = Map.of(
            "i32", BuiltinType.I32, "f32", BuiltinType.F32, "bool", BuiltinType.BOOL, "string", BuiltinType.STRING);

    private final DiagnosticBag diagnostics;
    private final ConstantFolder folder = new ConstantFolder();
    private final Deque<EnclosingLoop> loops = new ArrayDeque<>();
    private Scope scope;
    private boolean reachable = true;
    private @Nullable FunctionSymbol currentFunction;

    /// How many blocks and `if`s used as values enclose the code being bound; a `break` or `continue` may not leave
    /// one (design 5.4).
    private int valueDepth;

    BindingContext(DiagnosticBag diagnostics) {
        this.diagnostics = diagnostics;
        this.scope = new Scope(null);
    }

    void report(DiagnosticCode code, SourceSpan span, Object... arguments) {
        diagnostics.report(code, span, arguments);
    }

    ConstantFolder folder() {
        return folder;
    }

    Scope scope() {
        return scope;
    }

    void enterScope() {
        scope = new Scope(scope);
    }

    void exitScope() {
        var parent = scope.parent();
        if (parent == null) {
            throw new IllegalStateException("exited the module scope");
        }
        scope = parent;
    }

    boolean isAtTopLevel() {
        return scope.parent() == null;
    }

    boolean reachable() {
        return reachable;
    }

    void setReachable(boolean reachable) {
        this.reachable = reachable;
    }

    /// Returns the function whose body is being bound, or `null` in top-level code.
    @Nullable
    FunctionSymbol currentFunction() {
        return currentFunction;
    }

    /// Starts binding the body of `function`: its code is reachable, and no loop or value encloses it. Returns the
    /// reachability of the top-level code, for [#exitFunction(boolean)].
    boolean enterFunction(FunctionSymbol function) {
        currentFunction = function;
        var topLevelReachable = reachable;
        reachable = true;
        return topLevelReachable;
    }

    void exitFunction(boolean topLevelReachable) {
        currentFunction = null;
        reachable = topLevelReachable;
    }

    void enterValue() {
        valueDepth++;
    }

    void exitValue() {
        valueDepth--;
    }

    void enterLoop(LoopTarget target) {
        loops.push(new EnclosingLoop(target, valueDepth));
    }

    void exitLoop() {
        loops.pop();
    }

    /// Returns the innermost loop, or `null` outside any loop.
    @Nullable
    EnclosingLoop innermostLoop() {
        return loops.peek();
    }

    /// Returns whether a jump to `loop` would leave a block or `if` used as a value.
    boolean jumpLeavesValue(EnclosingLoop loop) {
        return valueDepth > loop.valueDepth();
    }

    /// Resolves a type annotation; reports and returns the error type for a name that is not a type of this milestone.
    ScriptType resolveType(TypeSyntax type) {
        var builtin = TYPES_BY_NAME.get(type.name());
        if (builtin != null) {
            return builtin;
        }
        var predeclared = PredeclaredNames.lookup(type.name());
        if (predeclared != null && !predeclared.available() && predeclared.kind() == NameKind.TYPE) {
            report(DiagnosticCode.NOT_SUPPORTED_YET, type.span(), type.name());
        } else {
            report(DiagnosticCode.UNKNOWN_TYPE, type.span(), type.name());
        }
        return BuiltinType.ERROR;
    }

    /// Checks that a name can be declared in the current scope: not predeclared, and not already declared in this same
    /// scope. Returns whether it can. Shadowing a parameter is allowed, with a warning (design 2).
    boolean checkDeclarable(String name, SourceSpan nameSpan) {
        if (PredeclaredNames.lookup(name) != null) {
            report(DiagnosticCode.BUILT_IN_NAME_REDEFINED, nameSpan, name);
            return false;
        }
        if (scope.lookupHere(name) != null) {
            report(DiagnosticCode.ALREADY_DEFINED, nameSpan, name);
            return false;
        }
        if (scope.lookup(name) instanceof LocalVariable outer && outer.kind() == LocalVariable.LocalKind.PARAMETER) {
            report(DiagnosticCode.PARAMETER_SHADOWED, nameSpan, name);
        }
        return true;
    }

    /// Returns `expression`, or an erroneous expression after reporting that it has no value when it is of the unit
    /// type.
    BoundExpression requireValue(BoundExpression expression) {
        if (expression.type() == BuiltinType.UNIT) {
            report(DiagnosticCode.NO_VALUE, expression.span());
            return new BoundExpression.ErrorExpression(expression.span());
        }
        return expression;
    }

    /// Returns `expression`, or an erroneous expression after reporting that it does not have the `expected` type.
    /// An expression of the error type passes silently.
    BoundExpression requireType(BoundExpression expression, ScriptType expected) {
        var value = requireValue(expression);
        var type = value.type();
        if (type.isError() || expected.isError() || type == expected) {
            return value;
        }
        report(DiagnosticCode.TYPE_MISMATCH, value.span(), expected.displayName(), type.displayName());
        return new BoundExpression.ErrorExpression(value.span());
    }

    /// A loop enclosing the code being bound.
    ///
    /// @param target the loop's target
    /// @param valueDepth the value depth at the loop
    record EnclosingLoop(LoopTarget target, int valueDepth) {}
}
