package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Layouts;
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

/// Binds expressions used as values: resolves names, checks operand types and resolves operators
/// (`docs/language/06-expressions.md` 6).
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
    private final JavaMemberBinder javaMembers;
    private final JavaValueChecks javaValues;
    private final StructBinder structs;
    private final VariantBinder variants;
    private final ConstantResolution constantResolution;

    ExpressionBinder(BindingContext context) {
        this.context = context;
        this.globalPaths = new GlobalPathResolver(context, this);
        this.statements = new StatementBinder(context, this);
        this.members = new MemberResolver(context, this);
        this.javaMembers = new JavaMemberBinder(context, this);
        this.javaValues = new JavaValueChecks(context);
        this.structs = new StructBinder(context, this);
        this.variants = new VariantBinder(context, this);
        this.constantResolution = new ConstantResolution(context, this);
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

    JavaMemberBinder javaMembers() {
        return javaMembers;
    }

    StructBinder structs() {
        return structs;
    }

    VariantBinder variants() {
        return variants;
    }

    /// Returns the resolution that folds the top-level constants and the fields' defaults on demand.
    ConstantResolution constantResolution() {
        return constantResolution;
    }

    /// Binds `expression`. A call that maps exceptions to results is valid only as the scrutinee of an `if let`
    /// (milestone 3 design 6.3), which [#bindScrutinee(Expression)] binds: here it is reported (E0248). Any other
    /// value of a `Result` type is an ordinary value (milestone 4 design 3.2).
    BoundExpression bind(Expression expression) {
        return rejectUnmatchedResult(bindAnywhere(expression));
    }

    /// Binds the scrutinee of an `if let`, the one place where a call that maps exceptions to results, of a
    /// [ResultType], is valid (milestone 3 design 6.3).
    BoundExpression bindScrutinee(Expression expression) {
        return bindAnywhere(expression);
    }

    /// Binds `expression`, a mapped call included. A block or `if` used as a value runs where it stands, so it
    /// keeps the stack-empty flag of its position (milestone 3 design 6.3), as parentheses do; any other
    /// expression clears it while its operands are bound.
    private BoundExpression bindAnywhere(Expression expression) {
        return switch (expression) {
            case ControlExpression control -> bindControlValue(control);
            case Expression.ParenthesizedExpression parenthesized -> bindAnywhere(parenthesized.inner());
            default -> context.withStackEmpty(false, () -> bindWithOperands(expression));
        };
    }

    private BoundExpression bindWithOperands(Expression expression) {
        return switch (expression) {
            case Literal literal -> bindLiteral(literal);
            case Operation operation -> bindOperation(operation);
            case Expression.NameExpression name -> bindNameAsValue(name);
            case Expression.CallExpression call -> bindCall(call);
            case Expression.MemberAccess access -> members.bindValue(access);
            case Expression.NewExpression newExpression -> javaMembers.bindNew(newExpression);
            case Expression.InterpolatedString interpolated -> bindInterpolation(interpolated);
            case Expression.ConstructionExpression construction -> structs.bindConstruction(construction);
            case Expression.ErrorExpression error -> new BoundExpression.ErrorExpression(error.span());
            case ControlExpression _, Expression.ParenthesizedExpression _ ->
                throw new IllegalStateException("bound where it stands: " + expression);
        };
    }

    /// Returns `expression`, or an erroneous expression after reporting that it is a call that maps exceptions to
    /// results, whose `Result` must be matched with `if let` until the lowering materialises such calls (E0248): it
    /// cannot be stored, passed, returned, used as an operand or discarded. A script `Result` value passes.
    private BoundExpression rejectUnmatchedResult(BoundExpression expression) {
        if (!MappedCalls.isMappedCall(expression)) {
            return expression;
        }
        var member = MappedCalls.memberOf(expression);
        context.report(
                DiagnosticCode.RESULT_NOT_MATCHED,
                expression.span(),
                MappedCalls.displayName(member),
                MappedCalls.exceptionNames(member));
        return new BoundExpression.ErrorExpression(expression.span());
    }

    /// Binds a string with interpolations. A part is converted with the rules of `string(...)` (design 6.5), so a
    /// part without a value, or of a type without a text form (a Java reference, `string?` included: milestone 3
    /// design 3.3; a struct or sum type without `toString`: milestone 4 design 1.5), is reported.
    private BoundExpression bindInterpolation(Expression.InterpolatedString interpolated) {
        var parts = new ArrayList<BoundExpression>();
        var valid = true;
        for (var part : interpolated.parts()) {
            var value = withTextForm(bindValue(part));
            if (!value.type().isError() && !PRINTABLE_TYPES.contains(value.type())) {
                context.report(
                        DiagnosticCode.INVALID_CONVERSION,
                        value.span(),
                        value.type().displayName(),
                        BuiltinType.STRING.displayName());
                valid = false;
            }
            parts.add(value);
        }
        return valid
                ? new BoundExpression.Interpolation(interpolated.pieces(), parts, interpolated.span())
                : new BoundExpression.ErrorExpression(interpolated.span());
    }

    /// Returns `value`, or the call of its `toString` when it is a value of a struct or a sum type that has one
    /// (milestone 4 design 1.5), so that `print`, `string(...)` and interpolation give its text form.
    private BoundExpression withTextForm(BoundExpression value) {
        var type = TypeSymbol.of(value.type());
        if (type != null) {
            var textForm = structs.textFormOf(value, type);
            if (textForm != null) {
                return textForm;
            }
        }
        return value;
    }

    /// Binds an expression whose value is needed: an expression without a value is reported and becomes erroneous.
    BoundExpression bindValue(Expression expression) {
        return context.requireValue(bind(expression));
    }

    /// Binds an argument of a Java call (milestone 3 design 4.5): an expression without a value is reported and
    /// becomes erroneous, but a Java primitive value directly from a Java call, field read or argument form is kept
    /// ([JavaValueChecks#requireJavaValue(BoundExpression)]).
    BoundExpression bindJavaValue(Expression expression) {
        return javaValues.requireJavaValue(bind(expression));
    }

    private static BoundExpression bindLiteral(Literal literal) {
        return switch (literal) {
            case Expression.IntegerLiteral integer ->
                new BoundExpression.IntegerLiteral(integer.value(), integer.span());
            case Expression.FloatLiteral floatingPoint ->
                new BoundExpression.FloatLiteral(floatingPoint.value(), floatingPoint.span());
            case Expression.BooleanLiteral bool -> new BoundExpression.BooleanLiteral(bool.value(), bool.span());
            case Expression.StringLiteral string -> new BoundExpression.StringLiteral(string.value(), string.span());
            case Expression.NullLiteral nullLiteral -> new BoundExpression.NullLiteral(nullLiteral.span());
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

    /// Binds an `if` used as a value: it needs an `else`, and its branches must have one type, or types assignable to
    /// the widest of them (design 5.2, milestone 3 design 3.2).
    private BoundExpression bindIfValue(Expression.IfExpression ifExpression) {
        var arms = new ArrayList<BoundIfArm>();
        var conditions = statements.conditions();
        for (var arm : ifExpression.arms()) {
            var condition = conditions.bind(arm.condition());
            arms.add(new BoundIfArm(
                    condition, conditions.bindBlock(condition, arm.block(), statements::bindValueBlock)));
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

    /// Returns the type of the `if`: the type every branch's value is assignable to, which is one of theirs; the
    /// error type if a branch has an error; or `null` after reporting the first branch whose type is neither
    /// assignable to nor from the type of the branches before it. A branch of type `never` is assignable to every
    /// type, so it is ignored, and the `if` has type `never` only when every branch has (milestone 4 design 3.5).
    private @Nullable Type commonType(List<BoundBlock> branches) {
        if (branches.stream().anyMatch(branch -> valueType(branch).isError())) {
            return BuiltinType.ERROR;
        }
        var commonType = valueType(branches.getFirst());
        for (var branch : branches) {
            var type = valueType(branch);
            var wider = Assignability.widerOf(commonType, type);
            if (wider == null) {
                var value = branch.value();
                var span = value == null ? branch.span() : value.span();
                context.report(
                        DiagnosticCode.IF_BRANCH_TYPES_DIFFER, span, commonType.displayName(), type.displayName());
                return null;
            }
            commonType = wider;
        }
        return commonType;
    }

    /// Returns the type of a value block: its value's type, even when its end cannot be reached (M1's placeholder
    /// `{ return 1; 2 }` is an `i32`); without a value, `never` when its end cannot be reached, and unit otherwise
    /// (milestone 4 design 3.5).
    static Type valueType(BoundBlock block) {
        var value = block.value();
        if (value != null) {
            return value.type();
        }
        return block.completesNormally() ? BuiltinType.UNIT : NeverType.NEVER;
    }

    /// Binds a name used as a value (design 3.1): a local variable, a constant, a module variable, a global definition
    /// or namespace, a built-in variant (milestone 4 design 3.2), or another predeclared name, which is not a
    /// value.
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
            case TypeSymbol type -> {
                context.report(DiagnosticCode.NOT_A_VALUE, name.span(), name.name(), type.description());
                yield new BoundExpression.ErrorExpression(name.span());
            }
        };
    }

    /// Reports a name that is neither declared by the script nor global: a predeclared name, which is not a value
    /// alone (a built-in variant is reported by [VariantBinder#reportBuiltinName(Expression.NameExpression)]),
    /// or an unknown one.
    private void reportPredeclaredOrUnknown(Expression.NameExpression name) {
        var predeclared = PredeclaredNames.lookup(name.name());
        if (predeclared == null) {
            context.report(DiagnosticCode.UNKNOWN_NAME, name.span(), name.name());
        } else if (!predeclared.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, name.span(), name.name());
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, name.span(), name.name());
        } else if (VariantBinder.isBuiltinVariant(name.name())) {
            variants.reportBuiltinName(name);
        } else {
            context.report(
                    DiagnosticCode.NOT_A_VALUE,
                    name.span(),
                    name.name(),
                    predeclared.kind().description());
        }
    }

    /// A use of a constant is the literal of its value, or the value of a struct constant (milestone 4 design 1.8).
    /// Top-level code (other constants' initialisers and top-level statements) may use a top-level constant only
    /// after its declaration; functions and fields' defaults may use it anywhere (design 2): a constant not folded
    /// yet is folded first.
    private BoundExpression bindConstantUse(ConstantSymbol constant, Expression.NameExpression name) {
        if (context.isUsedBeforeDeclaration(name.span(), constant.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, name.span(), name.name());
            return new BoundExpression.ErrorExpression(name.span());
        }
        constantResolution.resolve(constant);
        var value = constant.value();
        if (value == null) {
            return new BoundExpression.ErrorExpression(name.span());
        }
        return ConstantFolder.expressionOf(value, name.span());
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
    /// one, to which the initialiser must then be assignable, and the initialiser's otherwise, which cannot be the
    /// type of `null` (milestone 3 design 3.2).
    TypedInitializer bindInitializer(Expression initializer, @Nullable TypeSyntax annotation) {
        var value = bindValue(initializer);
        if (annotation == null && value.type() == NullType.NULL) {
            context.report(DiagnosticCode.NULL_TYPE_NOT_INFERRED, value.span(), "write the variable's type");
            return new TypedInitializer(BuiltinType.ERROR, new BoundExpression.ErrorExpression(value.span()));
        }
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
        if (Layouts.isCompound(left.type()) || Layouts.isCompound(right.type())) {
            return structs.bindOperation(binary, left, right);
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

    /// Binds a call of a name: a function of the module, a host function of the global scope, `print`, a built-in
    /// variant (milestone 4 design 3.2) or a conversion (design 6.2), unless a local or a constant shadows the
    /// name.
    private BoundExpression bindCallOfName(Expression.NameExpression name, Expression.CallExpression call) {
        var symbol = context.scope().lookup(name.name());
        if (symbol instanceof FunctionSymbol function) {
            return bindFunctionCall(function, call);
        }
        if (context.reachesGlobalScope(name.name()) && globalPaths.names(name.name())) {
            return globalPaths.bindCall(name.name(), name, call);
        }
        // Conversions nest deepest in practice (`f32(f32(...))`): they are bound without a further frame.
        var target = symbol == null ? CONVERSION_TARGETS.get(name.name()) : null;
        if (target != null) {
            return bindConversion(target, call);
        }
        return symbol == null ? bindCallOfPredeclared(name, call) : bindCallOfValue(name, call);
    }

    /// Binds a call of a name that neither the script nor the global scope declares, other than a conversion:
    /// `print`, a built-in variant, or a name that cannot be called.
    private BoundExpression bindCallOfPredeclared(Expression.NameExpression name, Expression.CallExpression call) {
        if (name.name().equals(PRINT_FUNCTION_NAME)) {
            return bindPrint(call);
        }
        return VariantBinder.isBuiltinVariant(name.name())
                ? variants.bindBuiltinCall(name, call)
                : bindCallOfValue(name, call);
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
        var operand = conversionOperand(target, arguments.getFirst());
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

    /// Returns what `string(...)` converts: a struct's text form, the result of its `toString` (milestone 4 design
    /// 1.5), or `value` itself.
    private BoundExpression conversionOperand(BuiltinType target, BoundExpression value) {
        return target == BuiltinType.STRING ? withTextForm(value) : value;
    }

    private BoundExpression bindPrint(Expression.CallExpression call) {
        var arguments = bindArguments(call.arguments());
        if (arguments.size() != 1) {
            reportArgumentCount(PRINT_FUNCTION_NAME, 1, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var argument = withTextForm(arguments.getFirst());
        var type = argument.type();
        var isPrintable = PRINTABLE_TYPES.contains(type);
        if (type instanceof JavaPrimitiveType) {
            // Reported as a value that is not a script type (milestone 3 design 4.5).
            context.requireValue(argument);
        } else if (!isPrintable && !type.isError()) {
            context.report(DiagnosticCode.UNPRINTABLE_TYPE, argument.span(), type.displayName());
        }
        return isPrintable
                ? new BoundExpression.Print(argument, call.span())
                : new BoundExpression.ErrorExpression(call.span());
    }

    /// Binds a call of a function of the module: each argument must be assignable to its parameter's type.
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

    void reportArgumentCount(String functionName, int expected, int actual, SourceSpan span) {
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

    /// Returns a path as written: names separated by `.`.
    ///
    /// @throws IllegalArgumentException if `path` is not a path, which the parser only keeps where one is written
    static String pathText(Expression path) {
        return switch (path) {
            case Expression.MemberAccess access -> pathText(access.receiver()) + "." + access.name();
            case Expression.NameExpression name -> name.name();
            default -> throw new IllegalArgumentException("not a path: " + path);
        };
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
