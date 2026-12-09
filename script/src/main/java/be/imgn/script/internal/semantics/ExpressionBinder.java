package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Expression.ControlExpression;
import be.imgn.script.internal.syntax.Expression.Literal;
import be.imgn.script.internal.syntax.Expression.Operation;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Binds expressions used as values: resolves names, checks operand types and resolves operators (LANGUAGE.md 6).
///
/// One mistake gives one diagnostic: an expression with an error has the error type, and no diagnostic is ever
/// reported about an expression of the error type (as an operand, a printed value, a callee or an initialiser).
final class ExpressionBinder {

    /// The name of the built-in `print` function.
    private static final String PRINT_FUNCTION_NAME = "print";

    private static final Set<Type> PRINTABLE_TYPES =
            Set.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);

    /// The types whose name converts a value when called (design 6.2).
    private static final Map<String, BuiltinType> CONVERSION_TARGETS =
            Map.of("i32", BuiltinType.I32, "f32", BuiltinType.F32, "string", BuiltinType.STRING);

    private final BindingContext context;
    private final StatementBinder statements;
    private final MemberResolver members;
    private final GlobalPathResolver globalPaths;

    ExpressionBinder(BindingContext context) {
        this.context = context;
        this.globalPaths = new GlobalPathResolver(context, this);
        this.statements = new StatementBinder(context, this);
        this.members = new MemberResolver(context, this);
    }

    StatementBinder statements() {
        return statements;
    }

    GlobalPathResolver globalPaths() {
        return globalPaths;
    }

    MemberResolver members() {
        return members;
    }

    BoundExpression bind(Expression expression) {
        return switch (expression) {
            case Literal literal -> bindLiteral(literal);
            case Operation operation -> bindOperation(operation);
            case ControlExpression control -> bindControlValue(control);
            case Expression.NameExpression name -> bindNameAsValue(name);
            case Expression.ParenthesizedExpression parenthesized -> bind(parenthesized.inner());
            case Expression.CallExpression call -> bindCall(call);
            case Expression.MemberAccess access -> members.bindValue(access);
            case Expression.InterpolatedString interpolated -> bindInterpolation(interpolated);
            case Expression.ErrorExpression error -> new BoundExpression.ErrorExpression(error.span());
        };
    }

    /// Binds a string with interpolations. Every M1 type with a value has a text form, so a part can only be wrong by
    /// having no value.
    private BoundExpression bindInterpolation(Expression.InterpolatedString interpolated) {
        var parts = new ArrayList<BoundExpression>();
        for (var part : interpolated.parts()) {
            parts.add(bindValue(part));
        }
        return new BoundExpression.Interpolation(interpolated.pieces(), parts, interpolated.span());
    }

    /// Binds an expression whose value is needed: an expression without a value is reported and becomes erroneous.
    BoundExpression bindValue(Expression expression) {
        return context.requireValue(bind(expression));
    }

    private static BoundExpression bindLiteral(Literal literal) {
        return switch (literal) {
            case Expression.IntegerLiteral integer ->
                new BoundExpression.IntegerLiteral(integer.value(), integer.span());
            case Expression.FloatLiteral floatingPoint ->
                new BoundExpression.FloatLiteral(floatingPoint.value(), floatingPoint.span());
            case Expression.BooleanLiteral bool -> new BoundExpression.BooleanLiteral(bool.value(), bool.span());
            case Expression.StringLiteral string -> new BoundExpression.StringLiteral(string.value(), string.span());
        };
    }

    private BoundExpression bindOperation(Operation operation) {
        return switch (operation) {
            case Expression.UnaryExpression unary -> bindUnary(unary);
            case Expression.BinaryExpression binary -> bindBinary(binary);
            case Expression.RangeExpression range -> bindRangeOutsideFor(range);
        };
    }

    /// A range is only valid as the iterable of a `for`, which binds it itself (design 5.3); its operands are still
    /// checked here, so that their own errors are reported.
    private BoundExpression bindRangeOutsideFor(Expression.RangeExpression range) {
        bind(range.start());
        bind(range.end());
        context.report(DiagnosticCode.RANGE_OUTSIDE_FOR, range.span());
        return new BoundExpression.ErrorExpression(range.span());
    }

    private BoundExpression bindControlValue(ControlExpression control) {
        context.enterValue();
        try {
            return switch (control) {
                case Expression.BlockExpression block -> {
                    var boundBlock = statements.bindValueBlock(block.block());
                    yield new BoundExpression.BlockValue(boundBlock, valueType(boundBlock));
                }
                case Expression.IfExpression ifExpression -> bindIfValue(ifExpression);
            };
        } finally {
            context.exitValue();
        }
    }

    /// Binds an `if` used as a value: it needs an `else`, and every branch must have the same type (design 5.2).
    private BoundExpression bindIfValue(Expression.IfExpression ifExpression) {
        var arms = new ArrayList<BoundIfArm>();
        for (var arm : ifExpression.arms()) {
            var condition = context.requireType(bindValue(arm.condition()), BuiltinType.BOOL);
            arms.add(new BoundIfArm(condition, statements.bindValueBlock(arm.block())));
        }
        var elseSyntax = ifExpression.elseBlock();
        if (elseSyntax == null) {
            context.report(DiagnosticCode.IF_WITHOUT_ELSE, ifExpression.span());
            return new BoundExpression.ErrorExpression(ifExpression.span());
        }
        var elseBlock = statements.bindValueBlock(elseSyntax);
        var branches = new ArrayList<BoundBlock>();
        arms.forEach(arm -> branches.add(arm.block()));
        branches.add(elseBlock);
        var type = commonType(branches);
        if (type == null) {
            return new BoundExpression.ErrorExpression(ifExpression.span());
        }
        return new BoundExpression.IfValue(arms, elseBlock, type, ifExpression.span());
    }

    /// Returns the type every branch has, the error type if a branch has an error, or `null` after reporting branches
    /// of different types.
    private @Nullable Type commonType(List<BoundBlock> branches) {
        var firstType = valueType(branches.getFirst());
        if (branches.stream().anyMatch(branch -> valueType(branch).isError())) {
            return BuiltinType.ERROR;
        }
        for (var branch : branches) {
            var type = valueType(branch);
            if (type != firstType) {
                var value = branch.value();
                var span = value == null ? branch.span() : value.span();
                context.report(
                        DiagnosticCode.IF_BRANCH_TYPES_DIFFER, span, firstType.displayName(), type.displayName());
                return null;
            }
        }
        return firstType;
    }

    /// Returns the type of a value block: its value's type, or unit without one.
    static Type valueType(BoundBlock block) {
        var value = block.value();
        return value == null ? BuiltinType.UNIT : value.type();
    }

    /// Binds a name used as a value (design 3.1): a local variable, a constant, a module variable, a global definition
    /// or namespace, or a predeclared name, which is not a value in this milestone.
    private BoundExpression bindNameAsValue(Expression.NameExpression name) {
        var symbol = context.scope().lookup(name.name());
        if (symbol != null) {
            return bindSymbolAsValue(symbol, name);
        }
        if (context.noteUndeclaredModuleVariable(name.name())) {
            // A top-level constant's initialiser names a module variable: its binder reports the constant as not
            // constant.
            return new BoundExpression.ErrorExpression(name.span());
        }
        if (globalPaths.names(name.name())) {
            return globalPaths.bindPath(name.name(), name.span());
        }
        reportPredeclaredOrUnknown(name);
        return new BoundExpression.ErrorExpression(name.span());
    }

    private BoundExpression bindSymbolAsValue(Symbol symbol, Expression.NameExpression name) {
        return switch (symbol) {
            case LocalVariable variable -> new BoundExpression.LocalRead(variable, name.span());
            case ConstantSymbol constant -> bindConstantUse(constant, name);
            case ModuleVariableSymbol variable -> bindModuleVariableUse(variable, name);
            case FunctionSymbol _ -> {
                context.report(DiagnosticCode.FUNCTION_NOT_CALLED, name.span(), name.name());
                yield new BoundExpression.ErrorExpression(name.span());
            }
        };
    }

    /// Reports a name that is neither declared by the script nor global: a predeclared name, which is not a value in
    /// this milestone, or an unknown one.
    private void reportPredeclaredOrUnknown(Expression.NameExpression name) {
        var predeclared = PredeclaredNames.lookup(name.name());
        if (predeclared == null) {
            context.report(DiagnosticCode.UNKNOWN_NAME, name.span(), name.name());
        } else if (!predeclared.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, name.span(), name.name());
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, name.span(), name.name());
        } else {
            context.report(
                    DiagnosticCode.NOT_A_VALUE,
                    name.span(),
                    name.name(),
                    predeclared.kind().description());
        }
    }

    /// A use of a constant is the literal of its value. Top-level code (other constants' initialisers and top-level
    /// statements) may use a top-level constant only after its declaration; functions may use it anywhere
    /// (design 2).
    private BoundExpression bindConstantUse(ConstantSymbol constant, Expression.NameExpression name) {
        if (context.isUsedBeforeDeclaration(name.span(), constant.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, name.span(), name.name());
            return new BoundExpression.ErrorExpression(name.span());
        }
        var value = constant.value();
        if (value == null) {
            return new BoundExpression.ErrorExpression(name.span());
        }
        return ConstantFolder.literalOf(value, name.span());
    }

    /// A use of a module variable reads its cell. Like a constant, top-level code may use it only after its
    /// declaration, which also keeps a variable's initialiser from reading the variable itself; a use reached
    /// through a call is checked by [InitialisationOrder].
    private BoundExpression bindModuleVariableUse(ModuleVariableSymbol variable, Expression.NameExpression name) {
        if (context.isUsedBeforeDeclaration(name.span(), variable.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, name.span(), name.name());
            return new BoundExpression.ErrorExpression(name.span());
        }
        return new BoundExpression.ModuleVariableRead(variable, name.span());
    }

    /// Binds the initialiser of a variable declaration and gives the variable's type: the annotation's when there is
    /// one, which the initialiser must then have, and the initialiser's otherwise.
    TypedInitializer bindInitializer(Expression initializer, @Nullable TypeSyntax annotation) {
        var value = bindValue(initializer);
        if (annotation == null) {
            return new TypedInitializer(value.type(), value);
        }
        var type = context.resolveType(annotation);
        return new TypedInitializer(type, context.requireType(value, type));
    }

    private BoundExpression bindUnary(Expression.UnaryExpression unary) {
        var operand = bindValue(unary.operand());
        if (operand.type().isError()) {
            return new BoundExpression.ErrorExpression(unary.span());
        }
        var resolution = OperatorTable.resolveUnary(unary.operator(), operand.type());
        if (resolution == null) {
            context.report(
                    DiagnosticCode.UNARY_OPERATOR_TYPE_MISMATCH,
                    unary.span(),
                    unary.operator().text(),
                    operand.type().displayName());
            return new BoundExpression.ErrorExpression(unary.span());
        }
        return new BoundExpression.Unary(
                resolution.operator(), operand, resolution.resultType(), unary.operatorSpan(), unary.span());
    }

    private BoundExpression bindBinary(Expression.BinaryExpression binary) {
        var left = bindValue(binary.left());
        var right = left.type().isError() ? bind(binary.right()) : bindValue(binary.right());
        if (left.type().isError() || right.type().isError()) {
            return new BoundExpression.ErrorExpression(binary.span());
        }
        var resolution = OperatorTable.resolveBinary(binary.operator(), left.type(), right.type());
        if (resolution == null) {
            context.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    binary.span(),
                    binary.operator().text(),
                    left.type().displayName(),
                    right.type().displayName());
            return new BoundExpression.ErrorExpression(binary.span());
        }
        return new BoundExpression.Binary(
                resolution.operator(), left, right, resolution.resultType(), binary.operatorSpan(), binary.span());
    }

    private BoundExpression bindCall(Expression.CallExpression call) {
        var callee = withoutParentheses(call.callee());
        return switch (callee) {
            case Expression.MemberAccess access -> members.bindCall(access, call);
            case Expression.NameExpression name -> bindCallOfName(name, call);
            default -> bindCallOfValue(callee, call);
        };
    }

    /// Binds a call of a name: a function of the module, a host function of the global scope, `print`, or a
    /// conversion (design 6.2), unless a local or a constant shadows the name.
    private BoundExpression bindCallOfName(Expression.NameExpression name, Expression.CallExpression call) {
        var symbol = context.scope().lookup(name.name());
        if (symbol instanceof FunctionSymbol function) {
            return bindFunctionCall(function, call);
        }
        if (context.reachesGlobalScope(name.name()) && globalPaths.names(name.name())) {
            return globalPaths.bindCall(name.name(), name, call);
        }
        if (symbol == null && name.name().equals(PRINT_FUNCTION_NAME)) {
            return bindPrint(call);
        }
        var target = symbol == null ? CONVERSION_TARGETS.get(name.name()) : null;
        return target == null ? bindCallOfValue(name, call) : bindConversion(target, call);
    }

    /// Binds a call of something that is not callable: the callee and the arguments are bound for their own
    /// diagnostics, and the call has no value.
    BoundExpression bindCallOfValue(Expression callee, Expression.CallExpression call) {
        var boundCallee = bind(callee);
        bindArguments(call.arguments());
        if (!boundCallee.type().isError()) {
            context.report(
                    DiagnosticCode.NOT_CALLABLE,
                    callee.span(),
                    boundCallee.type().displayName());
        }
        return new BoundExpression.ErrorExpression(call.span());
    }

    /// Binds `i32(x)`, `f32(x)` or `string(x)`: between `i32` and `f32`, from `i32`, `f32` or `bool` to `string`, or
    /// from a type to itself.
    private BoundExpression bindConversion(BuiltinType target, Expression.CallExpression call) {
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(bindValue(argument));
        }
        if (arguments.size() != 1) {
            reportArgumentCount(target.displayName(), 1, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var operand = arguments.getFirst();
        var source = operand.type();
        var convertible = source == target
                || (target == BuiltinType.STRING && PRINTABLE_TYPES.contains(source))
                || (source == BuiltinType.I32 && target == BuiltinType.F32)
                || (source == BuiltinType.F32 && target == BuiltinType.I32);
        if (!convertible && !source.isError()) {
            context.report(DiagnosticCode.INVALID_CONVERSION, call.span(), source.displayName(), target.displayName());
        }
        return convertible
                ? new BoundExpression.Conversion(target, operand, call.span())
                : new BoundExpression.ErrorExpression(call.span());
    }

    private BoundExpression bindPrint(Expression.CallExpression call) {
        var arguments = bindArguments(call.arguments());
        if (arguments.size() != 1) {
            reportArgumentCount(PRINT_FUNCTION_NAME, 1, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var argument = arguments.getFirst();
        if (argument.type().isError()) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (!PRINTABLE_TYPES.contains(argument.type())) {
            context.report(
                    DiagnosticCode.UNPRINTABLE_TYPE,
                    argument.span(),
                    argument.type().displayName());
            return new BoundExpression.ErrorExpression(call.span());
        }
        return new BoundExpression.Print(argument, call.span());
    }

    /// Binds a call of a function of the module: each argument must be a value of its parameter's exact type.
    private BoundExpression bindFunctionCall(FunctionSymbol function, Expression.CallExpression call) {
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(bindValue(argument));
        }
        if (!function.signatureKnown()) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var checked = checkArguments(function.name(), function.parameterTypes(), arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.Call(function, checked, call.span());
    }

    /// Checks the arguments of a call of `name`: their count, then each one's type. Returns the checked arguments, or
    /// `null` after reporting a wrong count.
    @Nullable
    List<BoundExpression> checkArguments(
            String name, List<Type> parameterTypes, List<BoundExpression> arguments, SourceSpan span) {
        if (arguments.size() != parameterTypes.size()) {
            reportArgumentCount(name, parameterTypes.size(), arguments.size(), span);
            return null;
        }
        var checked = new ArrayList<BoundExpression>();
        for (var index = 0; index < arguments.size(); index++) {
            checked.add(context.requireType(arguments.get(index), parameterTypes.get(index)));
        }
        return checked;
    }

    private void reportArgumentCount(String functionName, int expected, int actual, SourceSpan span) {
        var plural = expected == 1 ? "" : "s";
        context.report(DiagnosticCode.ARGUMENT_COUNT, span, functionName, expected, plural, actual);
    }

    private List<BoundExpression> bindArguments(List<Expression> arguments) {
        var bound = new ArrayList<BoundExpression>();
        for (var argument : arguments) {
            bound.add(bind(argument));
        }
        return bound;
    }

    static Expression withoutParentheses(Expression expression) {
        var current = expression;
        while (current instanceof Expression.ParenthesizedExpression parenthesized) {
            current = parenthesized.inner();
        }
        return current;
    }

    /// The bound initialiser of a variable declaration, and the variable's type.
    ///
    /// @param type the declared or inferred type; the error type when it cannot be computed
    /// @param value the initialiser, of that type or erroneous
    record TypedInitializer(Type type, BoundExpression value) {}
}
