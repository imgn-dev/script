package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.EventHandler;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.EventSignature;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Declares the module's functions and binds their bodies (design 4). Every function is declared before any code is
/// bound, so that calls may precede the declaration and functions may call each other.
final class FunctionBinder {

    private final BindingContext context;
    private final StatementBinder statements;

    FunctionBinder(BindingContext context, StatementBinder statements) {
        this.context = context;
        this.statements = statements;
    }

    /// Creates the symbol of a function and declares it in the module scope, unless its name cannot be declared there;
    /// the symbol is returned either way, so that its body is still checked.
    FunctionSymbol declare(FunctionDeclaration declaration) {
        var symbol = createSymbol(declaration, null, null);
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.declare(symbol, declaration.nameSpan());
        }
        return symbol;
    }

    /// Creates the symbol of a method of `owner` (milestone 4 design 1.5), whose `self` has the type `selfType`;
    /// the type declares it, not a scope. A method whose first parameter is not `self` is reported (E0112),
    /// unless a later parameter is `self`, which is reported as misplaced (E0113): one mistake, one diagnostic.
    /// Either way its signature is unknown, so that its calls report nothing more.
    FunctionSymbol declareMethod(FunctionDeclaration declaration, TypeSymbol owner, Type selfType) {
        var parameters = declaration.parameters();
        var takesSelf = !parameters.isEmpty() && parameters.getFirst().isSelf();
        if (!takesSelf && parameters.stream().noneMatch(FunctionDeclaration.Parameter::isSelf)) {
            context.report(DiagnosticCode.METHOD_WITHOUT_SELF, declaration.nameSpan());
        }
        return createSymbol(declaration, owner, takesSelf ? selfType : null);
    }

    /// Creates the symbol of an operator definition of `owner` (milestone 4 design 5), given as the function it
    /// is, whose `self`, of type `selfType`, may be any one of its parameters; another `self` is reported (E0113)
    /// and has the error type. `shape` reports what is wrong with the definition's shape and returns whether it is
    /// well-formed; a malformed or broken definition has an unknown signature and returns the error type, so that
    /// its uses report nothing more.
    FunctionSymbol declareOperator(
            FunctionDeclaration declaration, TypeSymbol owner, Type selfType, OperatorShape shape) {
        var parameterTypes = parameterTypesOf(declaration, selfType, true);
        var returnType = returnTypeOf(declaration);
        var wellFormed = !declaration.broken() && shape.check(parameterTypes, returnType);
        var symbol = new FunctionSymbol(
                declaration.name(),
                parameterTypes,
                wellFormed ? returnType : BuiltinType.ERROR,
                false,
                wellFormed,
                declaration.nameSpan(),
                new FunctionSymbol.DeclaredIn(context.moduleName(), owner));
        checkParameterSlots(symbol);
        return symbol;
    }

    /// Creates the symbol of a function, or of a method of `owner` whose first parameter is `self` of type
    /// `selfType` when that is not `null`. Any other `self` is reported (E0113) and has the error type.
    private FunctionSymbol createSymbol(
            FunctionDeclaration declaration, @Nullable TypeSymbol owner, @Nullable Type selfType) {
        var parameterTypes = parameterTypesOf(declaration, selfType, false);
        var returnType = returnTypeOf(declaration);
        var symbol = new FunctionSymbol(
                declaration.name(),
                parameterTypes,
                declaration.broken() ? BuiltinType.ERROR : returnType,
                declaration.exported(),
                !declaration.broken() && (owner == null || selfType != null),
                declaration.nameSpan(),
                new FunctionSymbol.DeclaredIn(context.moduleName(), owner));
        checkParameterSlots(symbol);
        return declaration.coroutine() ? symbol.asCoroutine(declaration) : symbol;
    }

    /// Returns the types of the parameters of `declaration`. A `self` has the type `selfType`, when that is not
    /// `null`, if it is the first parameter or, `selfAnywhere`, the first `self`; any other is reported (E0113) and
    /// has the error type.
    private List<Type> parameterTypesOf(
            FunctionDeclaration declaration, @Nullable Type selfType, boolean selfAnywhere) {
        var parameterTypes = new ArrayList<Type>();
        var selfTaken = false;
        for (var parameter : declaration.parameters()) {
            var typeSyntax = parameter.type();
            if (typeSyntax != null) {
                parameterTypes.add(context.resolveType(typeSyntax));
            } else if (selfType != null && !selfTaken && (selfAnywhere || parameterTypes.isEmpty())) {
                parameterTypes.add(selfType);
                selfTaken = true;
            } else {
                context.report(DiagnosticCode.SELF_MISPLACED, parameter.nameSpan());
                parameterTypes.add(BuiltinType.ERROR);
            }
        }
        return parameterTypes;
    }

    private Type returnTypeOf(FunctionDeclaration declaration) {
        var returnTypeSyntax = declaration.returnType();
        return returnTypeSyntax == null ? BuiltinType.UNIT : context.resolveType(returnTypeSyntax);
    }

    /// Reports a function whose parameters need more slots than the JVM allows (E0234). An exported function and
    /// the methods of an exported type have lower limits, which [ExportChecks] checks.
    private void checkParameterSlots(FunctionSymbol symbol) {
        var slots = parameterSlots(context, symbol.parameterTypes());
        if (slots > Limits.MAX_PARAMETER_SLOTS) {
            context.report(
                    DiagnosticCode.TOO_MANY_PARAMETER_SLOTS,
                    symbol.nameSpan(),
                    symbol.qualifiedName(),
                    slots,
                    Limits.MAX_PARAMETER_SLOTS,
                    "");
        }
    }

    /// Returns how many parameter slots parameters of `types` take: the JVM slots of the scalars of each type's
    /// layout, two for an `i64` and one for any other, and one for a type with an error, which has no layout.
    static int parameterSlots(BindingContext context, List<Type> types) {
        var slots = 0;
        for (var type : types) {
            slots += type.isError() ? 1 : context.layouts().layoutOf(type).slotCount();
        }
        return slots;
    }

    /// Binds the body of a declared function. A function that returns a value must not reach the end of its body: if
    /// it can, the error says to use `return` when the body ends with a value or a call of a `Result` (directly, or
    /// in the blocks of a final `if`, `match` or block), and that a value is missing otherwise.
    BoundFunction bind(FunctionDeclaration declaration, FunctionSymbol symbol) {
        var topLevelReachable = context.enterFunction(symbol);
        context.enterScope();
        try {
            var parameters = declareParameters(declaration, symbol);
            var body = statements.bindFunctionBody(declaration.body(), returnsValue(symbol));
            checkEnd(context, body, symbol, declaration.nameSpan());
            return new BoundFunction(symbol, parameters, body.block());
        } finally {
            context.exitScope();
            context.exitFunction(topLevelReachable);
        }
    }

    /// Binds the declared handler `handler` (milestone 6 design 9.2), the `ordinal`-th of its event in the
    /// module: a function body without a result, its parameters immutable bindings of the event's parameter
    /// types. An unknown event (E0307), another number of parameters (E0308) and a written type other than the
    /// event's (E0210) are reported; the body is bound all the same, for its own errors.
    BoundFunction bindHandler(EventHandler handler, int ordinal) {
        var types = handlerParameterTypes(handler);
        var symbol = FunctionSymbol.handler(context.moduleName(), handler.path(), ordinal, types, handler.pathSpan());
        var topLevelReachable = context.enterFunction(symbol);
        context.enterScope();
        try {
            var parameters = new ArrayList<LocalVariable>();
            for (var index = 0; index < handler.parameters().size(); index++) {
                var parameter = handler.parameters().get(index);
                var variable = new LocalVariable(
                        parameter.name(), types.get(index), LocalKind.PARAMETER, parameter.nameSpan());
                if (context.checkDeclarable(parameter.name(), parameter.nameSpan())) {
                    context.declare(variable, parameter.nameSpan());
                }
                parameters.add(variable);
            }
            var body = statements.bindFunctionBody(handler.body(), false);
            checkEnd(context, body, symbol, handler.pathSpan());
            return new BoundFunction(symbol, parameters, body.block());
        } finally {
            context.exitScope();
            context.exitFunction(topLevelReachable);
        }
    }

    /// Returns the types of the parameters of `handler`: its event's, after reporting an unknown event (E0307),
    /// another number of parameters (E0308) or a written type that differs (E0210); a written type, or the
    /// error type, where the event has no parameter.
    private List<Type> handlerParameterTypes(EventHandler handler) {
        var event = context.events().lookup(handler.path());
        if (event != null) {
            context.recordEvent(handler.pathSpan(), event);
        }
        var parameters = handler.parameters();
        reportEventMismatch(handler, event);
        var eventTypes = event == null ? List.<Type>of() : event.parameterTypes();
        var types = new ArrayList<Type>();
        for (var index = 0; index < parameters.size(); index++) {
            var typeSyntax = parameters.get(index).type();
            var written = typeSyntax == null ? null : context.resolveType(typeSyntax);
            if (index >= eventTypes.size()) {
                types.add(written == null ? BuiltinType.ERROR : written);
                continue;
            }
            var eventType = eventTypes.get(index);
            if (typeSyntax != null && written != null && !written.isError() && !written.equals(eventType)) {
                context.report(
                        DiagnosticCode.TYPE_MISMATCH,
                        typeSyntax.span(),
                        eventType.displayName(),
                        written.displayName());
            }
            types.add(eventType);
        }
        return types;
    }

    /// Reports `handler` if its event `event` is unknown, `null` (E0307), or has another number of parameters
    /// (E0308).
    private void reportEventMismatch(EventHandler handler, @Nullable EventSignature event) {
        if (event == null) {
            context.report(DiagnosticCode.EVENT_NOT_FOUND, handler.pathSpan(), handler.path());
        } else if (!handler.broken()
                && event.parameterTypes().size() != handler.parameters().size()) {
            context.report(
                    DiagnosticCode.HANDLER_PARAMETER_COUNT,
                    handler.pathSpan(),
                    handler.path(),
                    event.parameterCountText(),
                    handler.parameters().size());
        }
    }

    /// Reports a body of `symbol` whose end is reachable when it returns a value: the error says to use `return`
    /// when the body ends with a value or a call of a `Result` (directly, or in the blocks of a final `if`,
    /// `match` or block), and that a value is missing otherwise, at `nameSpan`. The expressions ending a body
    /// without a result that are unused are reported.
    static void checkEnd(
            BindingContext context, StatementBinder.FunctionBody body, FunctionSymbol symbol, SourceSpan nameSpan) {
        var returnType = symbol.returnType();
        var unusedAtEnd = body.unusedAtEnd();
        if (returnsValue(symbol) && body.block().completesNormally()) {
            if (unusedAtEnd.isEmpty()) {
                context.report(DiagnosticCode.MISSING_RETURN, nameSpan, symbol.displayName(), returnType.displayName());
            } else {
                context.report(
                        DiagnosticCode.TRAILING_EXPRESSION_INSTEAD_OF_RETURN,
                        unusedAtEnd.getFirst().span());
            }
        } else {
            for (var unused : unusedAtEnd) {
                unused.report(context);
            }
        }
    }

    /// Returns whether `symbol` returns a value, so that the end of its body must not be reachable.
    static boolean returnsValue(FunctionSymbol symbol) {
        var returnType = symbol.returnType();
        return returnType != BuiltinType.UNIT && !returnType.isError();
    }

    /// Declares the parameters of `declaration` in the current scope. A second `self` was reported as misplaced
    /// (E0113) and is not declared again, which would report it a second time.
    private List<LocalVariable> declareParameters(FunctionDeclaration declaration, FunctionSymbol symbol) {
        var parameters = new ArrayList<LocalVariable>();
        var types = symbol.parameterTypes();
        var selfDeclared = false;
        for (var index = 0; index < declaration.parameters().size(); index++) {
            var parameter = declaration.parameters().get(index);
            var variable =
                    new LocalVariable(parameter.name(), types.get(index), LocalKind.PARAMETER, parameter.nameSpan());
            var repeatedSelf = parameter.isSelf() && selfDeclared;
            selfDeclared |= parameter.isSelf();
            if (!repeatedSelf && context.checkDeclarable(parameter.name(), parameter.nameSpan())) {
                context.declare(variable, parameter.nameSpan());
            }
            parameters.add(variable);
        }
        return parameters;
    }

    /// Checks the shape of an operator definition (milestone 4 design 5), once the types of its parameters and its
    /// return type are resolved.
    @FunctionalInterface
    interface OperatorShape {

        /// Reports what is wrong with a definition whose parameters have `parameterTypes` and which returns
        /// `returnType`, and returns whether it is well-formed.
        boolean check(List<Type> parameterTypes, Type returnType);
    }
}
