package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Expression.ControlExpression;
import be.imgn.script.internal.syntax.Expression.Literal;
import be.imgn.script.internal.syntax.Expression.Operation;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.syntax.UnaryOperator;
import java.util.ArrayList;
import java.util.HashMap;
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

    /// How E0231 describes a module bound by an import (milestone 6 design 6.2).
    static final String MODULE_DESCRIPTION = "a module";

    /// The name of the built-in `print` function.
    private static final String PRINT_FUNCTION_NAME = "print";

    /// How the type mismatch of the branches of an `if` (E0211) names the construct and its parts.
    private static final String IF_KEYWORD = "if";

    private static final String IF_PARTS = "branches";

    private static final Set<Type> PRINTABLE_TYPES =
            Set.of(BuiltinType.I32, BuiltinType.I64, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);

    /// The types whose name converts a value when called (design 6.2).
    private static final Map<String, BuiltinType> CONVERSION_TARGETS = Map.of(
            "i32", BuiltinType.I32, "i64", BuiltinType.I64, "f32", BuiltinType.F32, "string", BuiltinType.STRING);

    private final BindingContext context;
    private final StatementBinder statements;
    private final MemberResolver members;
    private final GlobalPathResolver globalPaths;
    private final JavaMemberBinder javaMembers;
    private final JavaValueChecks javaValues;
    private final StructBinder structs;
    private final VariantBinder variants;
    private final MatchBinder matches;
    private final ConstantResolution constantResolution;
    private final OperatorResolver operators;
    private final LambdaBinder lambdas;
    private final CollectionBinder collections;
    private final CoroutineBinder coroutines;

    ExpressionBinder(BindingContext context) {
        this.context = context;
        this.globalPaths = new GlobalPathResolver(context, this);
        this.statements = new StatementBinder(context, this);
        this.members = new MemberResolver(context, this);
        this.collections = new CollectionBinder(context, this);
        this.javaMembers = new JavaMemberBinder(context, this);
        this.javaValues = new JavaValueChecks(context);
        this.structs = new StructBinder(context, this);
        this.variants = new VariantBinder(context, this);
        this.matches = new MatchBinder(context, this);
        this.constantResolution = new ConstantResolution(context, this);
        this.operators = new OperatorResolver(context);
        this.lambdas = new LambdaBinder(context, this);
        this.coroutines = new CoroutineBinder(context, this);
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

    OperatorResolver operators() {
        return operators;
    }

    VariantBinder variants() {
        return variants;
    }

    MatchBinder matches() {
        return matches;
    }

    CollectionBinder collections() {
        return collections;
    }

    CoroutineBinder coroutines() {
        return coroutines;
    }

    LambdaBinder lambdas() {
        return lambdas;
    }

    /// Returns the resolution that folds the top-level constants and the fields' defaults on demand.
    ConstantResolution constantResolution() {
        return constantResolution;
    }

    /// Binds `expression` where no type is expected. A call that maps exceptions to results is a value of type
    /// `Result` like any other (milestone 4 design 3.3): only discarding one is reported, by [StatementBinder].
    BoundExpression bind(Expression expression) {
        // Not a call of the overload below, which would add a stack frame per level of nesting.
        return bindAnywhere(expression, null);
    }

    /// Binds `expression` where a value of type `expected` is expected, if not `null` (milestone 4 design 3.4). The
    /// expected type gives `None`, `Ok(...)`, `Err(...)` and `Some(...)` their type, through parentheses, the
    /// values of blocks and the branches of `if`s; any other expression keeps its own type, which the caller
    /// checks.
    BoundExpression bind(Expression expression, @Nullable Type expected) {
        return bindAnywhere(expression, expected);
    }

    private BoundExpression bindAnywhere(Expression expression, @Nullable Type expected) {
        return switch (expression) {
            case ControlExpression control -> bindControlValue(control, expected);
            case Expression.ParenthesizedExpression parenthesized -> bindAnywhere(parenthesized.inner(), expected);
            default -> bindWithOperands(expression, expected);
        };
    }

    /// Returns what a lambda written where a value of `expected` is expected takes its types from: the mapped
    /// function type of a host functional interface (milestone 6 design 5.1), else `expected` itself.
    private @Nullable Type lambdaExpectation(@Nullable Type expected) {
        var mapped = CallbackInterfaces.expectedFunctionType(expected, context.javaClasses());
        return mapped == null ? expected : mapped;
    }

    private BoundExpression bindWithOperands(Expression expression, @Nullable Type expected) {
        return switch (expression) {
            case Literal literal -> bindLiteral(literal);
            case Operation operation -> bindOperation(operation);
            case Expression.NameExpression name -> bindNameAsValue(name, expected);
            case Expression.CallExpression call -> bindCall(call, expected);
            case Expression.MemberAccess access -> members.bindValue(access);
            case Expression.NewExpression newExpression -> javaMembers.bindNew(newExpression);
            case Expression.InterpolatedString interpolated -> bindInterpolation(interpolated);
            case Expression.ConstructionExpression construction -> structs.bindConstruction(construction);
            case Expression.Lambda lambda -> lambdas.bind(lambda, lambdaExpectation(expected));
            case Expression.StartExpression start -> coroutines.bindStart(start);
            case Expression.WaitExpression wait -> coroutines.bindWaitExpression(wait);
            default -> bindCollectionOrError(expression, expected);
        };
    }

    /// Binds a list or map literal, an index, or an erroneous expression.
    private BoundExpression bindCollectionOrError(Expression expression, @Nullable Type expected) {
        return switch (expression) {
            case Expression.ListLiteral literal -> collections.bindLiteral(literal, expected);
            case Expression.MapLiteral literal -> collections.bindMapLiteral(literal, expected);
            case Expression.IndexExpression index -> collections.bindIndex(index);
            case Expression.ErrorExpression error -> new BoundExpression.ErrorExpression(error.span());
            default -> throw new IllegalStateException("bound where it stands: " + expression);
        };
    }

    /// Binds a string with interpolations. A part is converted with the rules of `string(...)` (design 6.5), so a
    /// part without a value, or of a type without a text form (a Java reference, `string?` included: milestone 3
    /// design 3.3; a struct or sum type without `toString`: milestone 4 design 1.5), is reported.
    private BoundExpression bindInterpolation(Expression.InterpolatedString interpolated) {
        var parts = new ArrayList<BoundExpression>();
        var valid = true;
        for (var part : interpolated.parts()) {
            var value = withTextForm(bindValue(part));
            if (!value.type().isError() && !NeverOperands.isNever(value) && !PRINTABLE_TYPES.contains(value.type())) {
                context.report(
                        DiagnosticCode.INVALID_CONVERSION,
                        value.span(),
                        value.type().displayName(),
                        BuiltinType.STRING.displayName());
                valid = false;
            }
            parts.add(value);
        }
        if (!valid) {
            return new BoundExpression.ErrorExpression(interpolated.span());
        }
        var never = NeverOperands.firstNever(parts, interpolated.span());
        if (never != null) {
            return never;
        }
        return new BoundExpression.Interpolation(interpolated.pieces(), parts, interpolated.span());
    }

    /// Returns `value`, or the call of its `toString` when it is a value of a struct or a sum type that has one
    /// (milestone 4 design 1.5), or its text form when it is a collection whose elements have one (milestone 5
    /// design 1.6), so that `print`, `string(...)` and interpolation give its text form.
    private BoundExpression withTextForm(BoundExpression value) {
        if (value.type() instanceof CollectionType && CollectionForms.hasTextForm(value.type())) {
            return new BoundExpression.CollectionText(value, value.span());
        }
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

    /// Binds an expression whose value is needed where a value of type `expected` is expected, if not `null`
    /// ([#bind(Expression, Type)]).
    BoundExpression bindValue(Expression expression, @Nullable Type expected) {
        return context.requireValue(bind(expression, expected));
    }

    /// Binds an expression whose value must be of type `expected`, or assignable to it: the expected type of its
    /// constructors ([#bind(Expression, Type)]), and the type its value is checked against (E0210).
    BoundExpression bindAs(Expression expression, Type expected) {
        return context.requireType(bindValue(expression, expected), expected);
    }

    /// Binds the arguments of a call whose parameters have the types `parameterTypes`, which give each argument its
    /// expected type ([#bind(Expression, Type)]); arguments beyond the parameters have none. The arguments are not
    /// checked against the parameters' types.
    List<BoundExpression> bindArgumentValues(List<Expression> arguments, List<Type> parameterTypes) {
        var bound = new ArrayList<BoundExpression>();
        for (var index = 0; index < arguments.size(); index++) {
            var expected = index < parameterTypes.size() ? parameterTypes.get(index) : null;
            bound.add(bindValue(arguments.get(index), expected));
        }
        return bound;
    }

    /// Returns `arguments`, the arguments of a call of a host function whose parameters have the types
    /// `parameterTypes`, with each function value passed where a host functional interface is expected converted
    /// to it (milestone 6 design 5.1), or erroneous after its report; the others are not checked here.
    List<BoundExpression> convertCallbacks(List<BoundExpression> arguments, List<Type> parameterTypes) {
        var converted = new ArrayList<BoundExpression>();
        for (var index = 0; index < arguments.size(); index++) {
            var argument = arguments.get(index);
            var callback = argument.type() instanceof FunctionType function && index < parameterTypes.size()
                    ? javaValues.toCallback(argument, function, parameterTypes.get(index))
                    : null;
            converted.add(callback == null ? argument : callback);
        }
        return converted;
    }

    /// Binds an argument of a Java call (milestone 3 design 4.5) where a value of type `expected` is expected, if
    /// not `null` ([#bind(Expression, Type)]): an expression without a value is reported and becomes erroneous, but
    /// a Java primitive value directly from a Java call, field read or argument form is kept
    /// ([JavaValueChecks#requireJavaValue(BoundExpression)]).
    BoundExpression bindJavaValue(Expression expression, @Nullable Type expected) {
        return javaValues.requireJavaValue(bind(expression, expected));
    }

    private static BoundExpression bindLiteral(Literal literal) {
        return switch (literal) {
            case Expression.IntegerLiteral integer ->
                new BoundExpression.IntegerLiteral(integer.value(), integer.span());
            case Expression.LongLiteral integer -> new BoundExpression.LongLiteral(integer.value(), integer.span());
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

    private BoundExpression bindControlValue(ControlExpression control, @Nullable Type expected) {
        context.enterValue();
        try {
            return switch (control) {
                case Expression.BlockExpression block -> {
                    var boundBlock = statements.bindValueBlock(block.block(), expected);
                    yield new BoundExpression.BlockValue(boundBlock, valueType(boundBlock));
                }
                case Expression.IfExpression ifExpression -> bindIfValue(ifExpression, expected);
                case Expression.MatchExpression match -> matches.bindValue(match, expected);
            };
        } finally {
            context.exitValue();
        }
    }

    /// Binds an `if` used as a value: it needs an `else`, and its branches must have one type, or types assignable to
    /// the widest of them (design 5.2, milestone 3 design 3.2). Each branch's value is expected to be of type
    /// `expected` if not `null`, or else of the type of the first branch whose value needs no expected type
    /// (milestone 4 design 3.4): that branch is bound before the others.
    private BoundExpression bindIfValue(Expression.IfExpression ifExpression, @Nullable Type expected) {
        var conditions = new ArrayList<BoundCondition>();
        for (var arm : ifExpression.arms()) {
            conditions.add(statements.conditions().bind(arm.condition()));
        }
        var elseSyntax = ifExpression.elseBlock();
        var branchSyntax = new ArrayList<Block>();
        ifExpression.arms().forEach(arm -> branchSyntax.add(arm.block()));
        if (elseSyntax != null) {
            branchSyntax.add(elseSyntax);
        }
        var branches = bindBranches(new IfBranches(conditions, branchSyntax), expected);
        var arms = new ArrayList<BoundIfArm>();
        for (var index = 0; index < conditions.size(); index++) {
            arms.add(new BoundIfArm(conditions.get(index), branches.get(index)));
        }
        if (elseSyntax == null) {
            context.report(DiagnosticCode.IF_WITHOUT_ELSE, ifExpression.span());
            return new BoundExpression.ErrorExpression(ifExpression.span());
        }
        var type = commonType(branches, IF_KEYWORD, IF_PARTS);
        if (type == null) {
            return new BoundExpression.ErrorExpression(ifExpression.span());
        }
        return new BoundExpression.IfValue(arms, branches.getLast(), type, ifExpression.span());
    }

    /// Binds the branches of an `if` or the arms of a `match` used as a value, in their order. Each value is expected
    /// to be of type `expected`; without one, of the type of the first branch whose value needs no expected type
    /// (milestone 4 design 3.4), bound first. A branch of type `never` or of the error type gives no expected type.
    List<BoundBlock> bindBranches(ValueBranches branches, @Nullable Type expected) {
        // Looked up by index only, never iterated.
        var boundFirst = new HashMap<Integer, BoundBlock>();
        var branchExpected = expected;
        for (var index = 0; index < branches.count() && branchExpected == null; index++) {
            if (!branches.needsExpectedType(index)) {
                var branch = branches.bind(index, null);
                boundFirst.put(index, branch);
                branchExpected = givenExpectedType(valueType(branch));
            }
        }
        var bound = new ArrayList<BoundBlock>();
        for (var index = 0; index < branches.count(); index++) {
            var branch = boundFirst.get(index);
            bound.add(branch == null ? branches.bind(index, branchExpected) : branch);
        }
        return bound;
    }

    /// Returns `type`, the type of a branch, as the expected type of the other branches, or `null` for `never` and
    /// the error type, which say nothing of the type of the `if` or `match`.
    private static @Nullable Type givenExpectedType(Type type) {
        return type.isError() || type == NeverType.NEVER ? null : type;
    }

    /// Returns the type of an `if` or a `match` whose branches or arms are `branches`, at least one: the type every
    /// branch's value is assignable to, which is one of theirs; the error type if a branch has an error; or `null`
    /// after reporting the first branch whose type is neither assignable to nor from the type of the branches
    /// before it (E0211, naming the construct `keyword` and its `parts`). A branch of type `never` is assignable to
    /// every type, so it is ignored, and the result has type `never` only when every branch has (milestone 4 design
    /// 3.5).
    @Nullable
    Type commonType(List<BoundBlock> branches, String keyword, String parts) {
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
                        DiagnosticCode.BRANCH_TYPES_DIFFER,
                        span,
                        keyword,
                        parts,
                        commonType.displayName(),
                        type.displayName());
                return null;
            }
            commonType = wider;
        }
        return commonType;
    }

    /// Returns the type of a value block: its value's type, even when its end cannot be reached (M1's placeholder
    /// `{ return 1; 2 }` is an `i32`); without a value, `never` when its end cannot be reached, and unit otherwise
    /// (milestone 4 design 3.5). A block without a value that holds a rejected statement, such as a `continue`
    /// that would leave it (E0218), is erroneous instead: the statement was meant to leave the block, so neither
    /// unit nor `never` is its type, and an `if` or `match` with an erroneous branch reports no more.
    static Type valueType(BoundBlock block) {
        var value = block.value();
        if (value != null) {
            return value.type();
        }
        if (holdsRejectedStatement(block)) {
            return BuiltinType.ERROR;
        }
        return block.completesNormally() ? BuiltinType.UNIT : NeverType.NEVER;
    }

    private static boolean holdsRejectedStatement(BoundBlock block) {
        for (var statement : block.statements()) {
            if (statement instanceof BoundStatement.ExpressionStatement(BoundExpression.ErrorExpression _, var _)) {
                return true;
            }
        }
        return false;
    }

    /// Binds a name used as a value (design 3.1): a local variable, a constant, a module variable, a global definition
    /// or namespace, a built-in variant (milestone 4 design 3.2), or another predeclared name, which is not a
    /// value.
    private BoundExpression bindNameAsValue(Expression.NameExpression name, @Nullable Type expected) {
        var symbol = context.scope().resolve(name.name(), name.span());
        context.recordName(name.name(), name.span());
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
        return bindPredeclaredOrUnknown(name, expected);
    }

    /// Binds the value of `symbol`, which `name` names: written alone, or through an imported module, as in
    /// `combat.lastHit`, where `name` stands for the whole member.
    BoundExpression bindSymbolAsValue(Symbol symbol, Expression.NameExpression name) {
        return switch (symbol) {
            case LocalVariable variable -> new BoundExpression.LocalRead(variable, name.span());
            case ConstantSymbol constant -> bindConstantUse(constant, name);
            case ModuleVariableSymbol variable -> bindModuleVariableUse(variable, name);
            case FunctionSymbol function -> bindFunctionValue(function, name.span());
            case TypeSymbol type -> {
                context.report(DiagnosticCode.NOT_A_VALUE, name.span(), name.name(), type.description());
                yield new BoundExpression.ErrorExpression(name.span());
            }
            case ModuleSymbol _ -> {
                context.report(DiagnosticCode.NOT_A_VALUE, name.span(), name.name(), MODULE_DESCRIPTION);
                yield new BoundExpression.ErrorExpression(name.span());
            }
        };
    }

    /// Binds a function of the module named as a value (milestone 6 design 1.4): its installation's immortal
    /// value, whose type is the function type of its signature. A method is not a value (E0207), nor a function
    /// whose parameters need more slots than a function value passes (E0258), nor a coroutine function (E0311,
    /// milestone 10 design 2.1).
    BoundExpression bindFunctionValue(FunctionSymbol function, SourceSpan span) {
        if (reportedNotAValue(function, span) || !function.signatureKnown()) {
            return new BoundExpression.ErrorExpression(span);
        }
        var type = new FunctionType(function.parameterTypes(), function.returnType());
        var measurable = type.parameterTypes().stream().noneMatch(Type::isError)
                && !type.resultType().isError();
        if (measurable && !context.types().fitsLimits(type, span)) {
            return new BoundExpression.ErrorExpression(span);
        }
        return new BoundExpression.FunctionConstant(function, type, span);
    }

    /// Reports `function` if it cannot be a value: a coroutine function (E0311) or a method (E0207); returns whether
    /// it did.
    private boolean reportedNotAValue(FunctionSymbol function, SourceSpan span) {
        if (function.coroutine()) {
            coroutines.reportMisuse(function, span);
            return true;
        }
        if (function.owner() != null) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, span, function.name());
            return true;
        }
        return false;
    }

    /// Binds a name that is neither declared by the script nor global: a built-in variant, or a predeclared name,
    /// which is not a value alone, or an unknown one, reported.
    private BoundExpression bindPredeclaredOrUnknown(Expression.NameExpression name, @Nullable Type expected) {
        if (VariantBinder.isBuiltinVariant(name.name())) {
            return variants.bindBuiltinName(name, expected);
        }
        var predeclared = PredeclaredNames.lookup(name.name());
        if (predeclared == null) {
            context.reportUnknown(DiagnosticCode.UNKNOWN_NAME, name.span(), name.name());
        } else if (context.reportedUnavailable(predeclared, name.span())) {
            return new BoundExpression.ErrorExpression(name.span());
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, name.span(), name.name());
        } else {
            context.report(
                    DiagnosticCode.NOT_A_VALUE,
                    name.span(),
                    name.name(),
                    predeclared.kind().description());
        }
        return new BoundExpression.ErrorExpression(name.span());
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
    /// one, the initialiser's expected type (milestone 4 design 3.4), to which it must then be assignable; and the
    /// initialiser's otherwise, which cannot be the type of `null` (milestone 3 design 3.2).
    TypedInitializer bindInitializer(Expression initializer, @Nullable TypeSyntax annotation) {
        if (annotation != null) {
            var type = context.resolveType(annotation);
            return new TypedInitializer(type, bindAs(initializer, type));
        }
        var value = bindValue(initializer);
        if (value.type() == NullType.NULL) {
            context.report(DiagnosticCode.NULL_TYPE_NOT_INFERRED, value.span(), "write the variable's type");
            return new TypedInitializer(BuiltinType.ERROR, new BoundExpression.ErrorExpression(value.span()));
        }
        return new TypedInitializer(value.type(), value);
    }

    private BoundExpression bindUnary(Expression.UnaryExpression unary) {
        var operand = bindValue(unary.operand());
        var unchecked = NeverOperands.unchecked(operand, unary.span());
        if (unchecked != null) {
            return unchecked;
        }
        if (unary.operator() == UnaryOperator.NEGATE && TypeSymbol.of(operand.type()) != null) {
            // A built-in struct has unary '-' (milestone 4 design 6.1); another struct or sum type may define it
            // (design 5).
            var call = BuiltinStructs.isBuiltin(operand.type())
                    ? VectorOperators.bindNegation(operand, unary.span())
                    : operators.resolveNegation(operand, unary.span());
            if (call instanceof BoundExpression.UnaryOperatorCall defined) {
                context.recordSymbol(unary.operatorSpan(), defined.operator());
            }
            if (call != null) {
                return call;
            }
        }
        var resolution = OperatorTable.resolveUnary(unary.operator(), operand.type());
        if (resolution == null) {
            reportUnaryMismatch(unary, operand.type());
            return new BoundExpression.ErrorExpression(unary.span());
        }
        return new BoundExpression.Unary(
                resolution.operator(), operand, resolution.resultType(), unary.operatorSpan(), unary.span());
    }

    /// Reports that the operator of `unary` does not apply to an operand of type `type`: E0296 for `~` on an `i64`,
    /// E0203 otherwise.
    private void reportUnaryMismatch(Expression.UnaryExpression unary, Type type) {
        if (unary.operator() == UnaryOperator.BIT_NOT && type == BuiltinType.I64) {
            context.report(
                    DiagnosticCode.BITWISE_ON_I64,
                    unary.span(),
                    unary.operator().text());
        } else {
            context.report(
                    DiagnosticCode.UNARY_OPERATOR_TYPE_MISMATCH,
                    unary.span(),
                    unary.operator().text(),
                    type.displayName());
        }
    }

    /// Binds a binary operation. The operands have no expected type, except those of `==` and `!=`: each is expected
    /// to be of the other's type when that one needs no expected type (milestone 4 design 3.4), so the right one is
    /// bound first when only the left one needs it (`None == target`). The operands are bound here rather than by a
    /// helper, which would add a stack frame per level of nesting.
    private BoundExpression bindBinary(Expression.BinaryExpression binary) {
        var equality = binary.operator() == BinaryOperator.EQUAL || binary.operator() == BinaryOperator.NOT_EQUAL;
        BoundExpression left;
        BoundExpression right;
        if (equality && variants.needsExpectedType(binary.left())) {
            right = bindValue(binary.right());
            left = right.type().isError()
                    ? bind(binary.left())
                    : bindValue(binary.left(), givenExpectedType(right.type()));
        } else {
            left = bindValue(binary.left());
            var rightExpected = equality
                    ? givenExpectedType(left.type())
                    : variants.needsExpectedType(binary.right())
                            ? OperatorResolver.expectedRightOperand(binary.operator(), left.type())
                            : null;
            right = left.type().isError() ? bind(binary.right()) : bindValue(binary.right(), rightExpected);
        }
        return resolveBinary(binary, left, right);
    }

    /// Resolves the operator of `binary`, whose operands are bound as `left` and `right`.
    private BoundExpression resolveBinary(
            Expression.BinaryExpression binary, BoundExpression left, BoundExpression right) {
        var unchecked = uncheckedBinary(binary, left, right);
        if (unchecked != null) {
            return unchecked;
        }
        // `&&` and `||` may not evaluate their right operand: one of type `never` is taken for the `bool` it would be.
        var rightType = NeverOperands.isNever(right) ? BuiltinType.BOOL : right.type();
        if (Layouts.isCompound(left.type()) || Layouts.isCompound(rightType)) {
            return structs.bindOperation(binary, left, right);
        }
        var resolution = OperatorTable.resolveBinary(binary.operator(), left.type(), rightType);
        if (resolution == null) {
            return unresolvedBinary(binary, left, right, rightType);
        }
        return new BoundExpression.Binary(
                resolution.operator(), left, right, resolution.resultType(), binary.operatorSpan(), binary.span());
    }

    /// Binds `binary`, which the operator table does not resolve: `==` or `!=` on two collections whose element
    /// types have `==` (milestone 5 design 1.6), or else reported (E0202).
    private BoundExpression unresolvedBinary(
            Expression.BinaryExpression binary, BoundExpression left, BoundExpression right, Type rightType) {
        if (isCollectionEquality(binary.operator(), left.type(), rightType)) {
            var negated = binary.operator() == BinaryOperator.NOT_EQUAL;
            return new BoundExpression.CompoundEquality(left, right, negated, binary.span());
        }
        OperatorTable.reportMismatch(context, binary.span(), binary.operator().text(), left.type(), rightType);
        return new BoundExpression.ErrorExpression(binary.span());
    }

    /// Returns whether `operator` is `==` or `!=` on two collections of one type whose element types have `==`
    /// (milestone 5 design 1.6).
    private static boolean isCollectionEquality(BinaryOperator operator, Type left, Type right) {
        var isEquality = operator == BinaryOperator.EQUAL || operator == BinaryOperator.NOT_EQUAL;
        return isEquality && left instanceof CollectionType && left.equals(right) && CollectionForms.hasEquality(left);
    }

    /// Returns what `binary` binds to when it is not checked, or `null`: an erroneous expression when an operand has
    /// an error, and the evaluation of the operands up to one of type `never`, unless it is the right operand of
    /// `&&` or `||`, which may not evaluate it (milestone 4 design 3.5).
    private static @Nullable BoundExpression uncheckedBinary(
            Expression.BinaryExpression binary, BoundExpression left, BoundExpression right) {
        if (left.type().isError() || right.type().isError()) {
            return new BoundExpression.ErrorExpression(binary.span());
        }
        var shortCircuit = binary.operator() == BinaryOperator.AND || binary.operator() == BinaryOperator.OR;
        return shortCircuit && !NeverOperands.isNever(left)
                ? null
                : NeverOperands.firstNever(List.of(left, right), binary.span());
    }

    private BoundExpression bindCall(Expression.CallExpression call, @Nullable Type expected) {
        var callee = withoutParentheses(call.callee());
        return switch (callee) {
            case Expression.MemberAccess access -> members.bindCall(access, call, expected);
            case Expression.NameExpression name -> bindCallOfName(name, call, expected);
            default -> bindCallOfValue(callee, call);
        };
    }

    /// Binds a call of a name: a function of the module, a host function of the global scope, `print`, a built-in
    /// variant (milestone 4 design 3.2), a built-in struct (design 6.1) or a conversion (design 6.2), unless a
    /// local or a constant shadows the name.
    private BoundExpression bindCallOfName(
            Expression.NameExpression name, Expression.CallExpression call, @Nullable Type expected) {
        var symbol = context.scope().lookup(name.name());
        context.recordName(name.name(), name.span());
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
        return symbol == null ? bindCallOfPredeclared(name, call, expected) : bindCallOfSymbol(symbol, name, call);
    }

    /// Binds a call of a name the script or the language declares that is not a function: the construction of a
    /// built-in struct in its call form (milestone 4 design 6.1), or else a value that cannot be called.
    private BoundExpression bindCallOfSymbol(
            Symbol symbol, Expression.NameExpression name, Expression.CallExpression call) {
        if (symbol instanceof StructSymbol struct && BuiltinStructs.isBuiltin(struct.type())) {
            return structs.bindCallConstruction(struct, call);
        }
        return bindCallOfValue(name, call);
    }

    /// Binds a call of a name that neither the script nor the global scope declares, other than a conversion:
    /// `print`, a built-in variant, or a name that cannot be called.
    private BoundExpression bindCallOfPredeclared(
            Expression.NameExpression name, Expression.CallExpression call, @Nullable Type expected) {
        if (name.name().equals(PRINT_FUNCTION_NAME)) {
            return bindPrint(call);
        }
        return VariantBinder.isBuiltinVariant(name.name())
                ? variants.bindBuiltinCall(name, call, expected)
                : bindCallOfValue(name, call);
    }

    /// Binds a call of a value: a call through a function value when the callee has a function type (milestone
    /// 6 design 1.5); otherwise the value is not callable, the arguments are bound for their own diagnostics,
    /// and the call has no value.
    BoundExpression bindCallOfValue(Expression callee, Expression.CallExpression call) {
        var boundCallee = bind(callee);
        if (boundCallee.type() instanceof FunctionType type) {
            return bindValueCall(boundCallee, type, nameOf(callee, type), call);
        }
        bindArguments(call.arguments());
        if (!boundCallee.type().isError()) {
            context.report(
                    DiagnosticCode.NOT_CALLABLE,
                    callee.span(),
                    boundCallee.type().displayName());
        }
        return new BoundExpression.ErrorExpression(call.span());
    }

    /// Binds a call through `callee`, a value of the function type `type` (milestone 6 design 1.5), named
    /// `name` in the diagnostics of its arguments: each argument must be assignable to its parameter's type.
    BoundExpression bindValueCall(
            BoundExpression callee, FunctionType type, String name, Expression.CallExpression call) {
        var arguments = bindArgumentValues(call.arguments(), type.parameterTypes());
        var checked = checkArguments(name, type.parameterTypes(), arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.ValueCall(callee, checked, call.span());
    }

    /// Returns the name of `callee`, of the function type `type`, in a diagnostic: the name it reads, the
    /// member it accesses, or else its type.
    private static String nameOf(Expression callee, FunctionType type) {
        return switch (callee) {
            case Expression.NameExpression name -> name.name();
            case Expression.MemberAccess access -> access.name();
            default -> type.displayName();
        };
    }

    /// Binds `i32(x)`, `i64(x)`, `f32(x)` or `string(x)`: between two of `i32`, `i64` and `f32`, from one of them or
    /// `bool` to `string`, or from a type to itself.
    private BoundExpression bindConversion(BuiltinType target, Expression.CallExpression call) {
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(bindValue(argument));
        }
        if (arguments.size() != 1) {
            reportArgumentCount(target.displayName(), 1, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var unchecked = NeverOperands.unchecked(arguments.getFirst(), call.span());
        if (unchecked != null) {
            return unchecked;
        }
        var operand = conversionOperand(target, arguments.getFirst());
        var source = operand.type();
        var convertible = source == target
                || (target == BuiltinType.STRING && PRINTABLE_TYPES.contains(source))
                || (isNumeric(source) && isNumeric(target));
        if (!convertible) {
            context.report(DiagnosticCode.INVALID_CONVERSION, call.span(), source.displayName(), target.displayName());
        }
        return convertible
                ? new BoundExpression.Conversion(target, operand, call.span())
                : new BoundExpression.ErrorExpression(call.span());
    }

    private static boolean isNumeric(Type type) {
        return type == BuiltinType.I32 || type == BuiltinType.I64 || type == BuiltinType.F32;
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
        if (NeverOperands.isNever(arguments.getFirst())) {
            return arguments.getFirst();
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

    /// Binds a call of a function of the module: each argument must be assignable to its parameter's type. A
    /// coroutine function is not called plainly (E0311, milestone 10 design 2.1).
    BoundExpression bindFunctionCall(FunctionSymbol function, Expression.CallExpression call) {
        var parameterTypes = function.signatureKnown() ? function.parameterTypes() : List.<Type>of();
        var arguments = bindArgumentValues(call.arguments(), parameterTypes);
        if (function.coroutine()) {
            coroutines.reportMisuse(function, call.callee().span());
            return new BoundExpression.ErrorExpression(call.span());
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

    /// The branches of an `if` used as a value: the blocks of its arms, each in the scope of its condition, then its
    /// `else` block, if any.
    private final class IfBranches implements ValueBranches {

        private final List<BoundCondition> conditions;
        private final List<Block> blocks;

        IfBranches(List<BoundCondition> conditions, List<Block> blocks) {
            this.conditions = conditions;
            this.blocks = blocks;
        }

        @Override
        public int count() {
            return blocks.size();
        }

        @Override
        public boolean needsExpectedType(int index) {
            return variants.needsExpectedType(blocks.get(index));
        }

        @Override
        public BoundBlock bind(int index, @Nullable Type expected) {
            var block = blocks.get(index);
            return index < conditions.size()
                    ? statements.conditions().bindValueBlock(conditions.get(index), block, expected)
                    : statements.bindValueBlock(block, expected);
        }
    }
}
