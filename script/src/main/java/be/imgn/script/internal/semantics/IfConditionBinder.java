package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.ClassModel;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.IfCondition;
import be.imgn.script.internal.syntax.Pattern;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// Binds the conditions of `if` arms: a `bool` expression, or `let pattern = scrutinee` (milestone 3 design 4.6,
/// milestone 4 design 4.5), whose bindings are declared for the arm's block only. The statement and expression
/// binders bind an arm in two calls, [#bind(IfCondition)] then [#bindBlock(BoundCondition, Block, Function)], so that
/// each can note in between what the condition means for the reachability of the block.
final class IfConditionBinder {

    /// The name of the hidden variable that holds the value of an `if let` scrutinee.
    private static final String SCRUTINEE_NAME = "scrutinee";

    /// The name of the pattern that matches the value of a call that returned.
    private static final String OK_NAME = "Ok";

    /// The variants milestone 3's patterns name: those of `Result`.
    private static final Set<String> RESULT_VARIANT_NAMES = Set.of(OK_NAME, "Err");

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final PatternBinder patterns;

    IfConditionBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.patterns = new PatternBinder(context);
    }

    /// Binds the condition of an arm. The variables an `if let` binds are created here but declared by
    /// [#bindBlock(BoundCondition, Block, Function)], so that the scrutinee cannot see them: `if let hero = hero`
    /// reads an outer `hero`.
    BoundCondition bind(IfCondition condition) {
        return switch (condition) {
            case IfCondition.BooleanCondition booleanCondition ->
                new BoundCondition.BooleanCondition(
                        context.requireType(expressions.bindValue(booleanCondition.head()), BuiltinType.BOOL));
            case IfCondition.LetCondition letCondition -> bindLet(letCondition);
        };
    }

    /// Binds the block of an arm whose condition is `condition` with `blockBinder`, in a scope of its own where the
    /// variables the condition binds, if any, are declared.
    BoundBlock bindBlock(BoundCondition condition, Block block, Function<Block, BoundBlock> blockBinder) {
        if (!bindsVariables(condition)) {
            return blockBinder.apply(block);
        }
        context.enterScope();
        try {
            declareBindings(condition);
            return blockBinder.apply(block);
        } finally {
            context.exitScope();
        }
    }

    /// Binds the block of an arm of an `if` used as a value, whose condition is `condition`, as
    /// [#bindBlock(BoundCondition, Block, Function)] does, where a value of type `expected` is expected, if not
    /// `null` ([StatementBinder#bindValueBlock(Block, Type)]).
    BoundBlock bindValueBlock(BoundCondition condition, Block block, @Nullable Type expected) {
        if (!bindsVariables(condition)) {
            return expressions.statements().bindValueBlock(block, expected);
        }
        context.enterScope();
        try {
            declareBindings(condition);
            return expressions.statements().bindValueBlock(block, expected);
        } finally {
            context.exitScope();
        }
    }

    private static boolean bindsVariables(BoundCondition condition) {
        return condition instanceof BoundCondition.PatternMatch match
                ? !match.bindings().isEmpty()
                : condition.binding() != null;
    }

    /// Declares the variables `condition` binds in the current scope. Those of a pattern were checked to be
    /// declarable when it was bound; that of a condition of milestone 3 is checked here.
    private void declareBindings(BoundCondition condition) {
        if (condition instanceof BoundCondition.PatternMatch match) {
            for (var binding : match.bindings()) {
                context.scope().declare(binding);
            }
            return;
        }
        var binding = condition.binding();
        if (binding != null && context.checkDeclarable(binding.name(), binding.declarationSpan())) {
            context.scope().declare(binding);
        }
    }

    /// Binds `let pattern = scrutinee` (milestone 4 design 4.5). The scrutinee must have a value, or be a call that
    /// maps exceptions to results. Milestone 3's forms keep their meaning: a name or `_` over a value that is
    /// neither a `Result` nor an `Option` tests it for `null`, and `Ok` or `Err` around a name or `_` over a mapped
    /// call tests its outcome. Any other pattern is bound by [PatternBinder], except over a mapped call, whose
    /// other patterns are not bound until such calls are lowered as values (E0246). Whether the pattern can fail
    /// (E0247) is checked by the pattern analysis, after binding.
    private BoundCondition bindLet(IfCondition.LetCondition letCondition) {
        var stackEmpty = context.stackEmpty();
        var scrutinee = expressions.bindScrutinee(letCondition.head());
        if (MappedCalls.isMappedCall(scrutinee)) {
            return bindOnMappedCall(letCondition, scrutinee, stackEmpty);
        }
        var head = context.requireValue(scrutinee);
        var pattern = letCondition.pattern();
        if (isNullTest(pattern, head.type())) {
            return nonNullMatch(head, pattern, matchedType(head.type()));
        }
        return bindPatternMatch(letCondition, head);
    }

    /// Binds `let pattern = head` with [PatternBinder], in a scope of its own.
    private BoundCondition bindPatternMatch(IfCondition.LetCondition letCondition, BoundExpression head) {
        context.enterScope();
        try {
            var bound = patterns.bind(letCondition.pattern(), head.type());
            return new BoundCondition.PatternMatch(head, bound.pattern(), bound.bindings(), letCondition.span());
        } finally {
            context.exitScope();
        }
    }

    /// Binds `let pattern = call`, `call` a mapped Java call bound where the operand stack is empty if
    /// `stackEmpty`: `Ok` or `Err` around a name or `_` tests its outcome (E0249 where the stack may not be empty);
    /// a name or `_` is a pattern that cannot fail, which the pattern analysis reports (E0247); any other
    /// pattern is not supported yet (E0246). After an error, the names the pattern would bind get the error type.
    private BoundCondition bindOnMappedCall(
            IfCondition.LetCondition letCondition, BoundExpression call, boolean stackEmpty) {
        var pattern = letCondition.pattern();
        if (isOutcomeTest(pattern)) {
            if (!stackEmpty) {
                context.report(DiagnosticCode.RESULT_IF_LET_NESTED, letCondition.span());
                return invalidPatternMatch(letCondition, call);
            }
            return bindResultMatch(call, (ResultType) call.type(), (Pattern.VariantPattern) pattern);
        }
        if (isNameOrWildcard(pattern)) {
            return bindPatternMatch(letCondition, call);
        }
        context.report(DiagnosticCode.PATTERN_NOT_SUPPORTED, pattern.span());
        return invalidPatternMatch(letCondition, call);
    }

    /// Returns the condition of `let pattern = call` after an error in it, whose pattern is left out of the pattern
    /// analysis: the names the pattern would bind get the error type.
    private BoundCondition invalidPatternMatch(IfCondition.LetCondition letCondition, BoundExpression call) {
        var pattern = letCondition.pattern();
        var invalid = new BoundPattern.Invalid(pattern.span());
        return new BoundCondition.PatternMatch(call, invalid, patterns.erroneousBindings(pattern), letCondition.span());
    }

    /// Returns whether `pattern`, over a value of type `type`, is milestone 3's test for `null`: a name or `_` over a
    /// value that is neither a `Result` nor an `Option`, the name naming no variant of it.
    private static boolean isNullTest(Pattern pattern, Type type) {
        if (type instanceof ResultType || type instanceof OptionType || !isNameOrWildcard(pattern)) {
            return false;
        }
        return !(pattern instanceof Pattern.BindingPattern name
                && type instanceof SumType(var sum)
                && sum.variant(name.name()) != null);
    }

    /// Returns whether `pattern` is milestone 3's test of the outcome of a mapped call: `Ok` or `Err` around a name
    /// or `_`.
    private static boolean isOutcomeTest(Pattern pattern) {
        return pattern instanceof Pattern.VariantPattern variant
                && variant.path().size() == 1
                && RESULT_VARIANT_NAMES.contains(variant.path().getFirst())
                && variant.arguments().size() == 1
                && isNameOrWildcard(variant.arguments().getFirst());
    }

    /// Returns whether `pattern` is `_` or a name that is not a built-in variant, which is never a binding.
    private static boolean isNameOrWildcard(Pattern pattern) {
        return pattern instanceof Pattern.WildcardPattern
                || (pattern instanceof Pattern.BindingPattern name && !VariantBinder.isBuiltinVariant(name.name()));
    }

    /// Returns the test of `head` for `null` against `pattern`, whose binding, if any, has the type `matchedType`.
    private static BoundCondition nonNullMatch(BoundExpression head, Pattern pattern, Type matchedType) {
        var scrutinee = new LocalVariable(SCRUTINEE_NAME, head.type(), LocalKind.HIDDEN, head.span());
        return new BoundCondition.NonNullMatch(head, scrutinee, bindingOf(pattern, matchedType));
    }

    /// Binds `Ok(p)` or `Err(p)` over `head`, a call that maps exceptions to results (milestone 3 design 6.2): `Ok`
    /// binds the call's value, which a `void` method does not have (E0256 for a binding, milestone 4 design 3.7),
    /// and `Err` its error.
    private BoundCondition bindResultMatch(
            BoundExpression head, ResultType resultType, Pattern.VariantPattern variant) {
        var member = MappedCalls.memberOf(head);
        var variantName = variant.path().getFirst();
        var isOk = variantName.equals(OK_NAME);
        var boundType = isOk ? resultType.valueType() : resultType.errorType();
        if (boundType == BuiltinType.UNIT && variant.arguments().getFirst() instanceof Pattern.BindingPattern binding) {
            context.report(
                    DiagnosticCode.NO_VALUE_TO_BIND,
                    binding.span(),
                    variantName,
                    binding.name(),
                    variantName,
                    variantName);
            boundType = BuiltinType.ERROR;
        }
        var resultVariant = isOk ? BoundCondition.ResultVariant.OK : BoundCondition.ResultVariant.ERR;
        var mapping = MappedCalls.constantOf(member, modelSeenThrough(head, member));
        return new BoundCondition.ResultMatch(head, resultVariant, bindingOf(variant, boundType), mapping);
    }

    /// Returns the model of the declared class `head` names `member` through: the class of its receiver, or the
    /// class that declares a static method or a constructor.
    private ClassModel modelSeenThrough(BoundExpression head, JavaMethod member) {
        var seenThrough = head instanceof BoundExpression.JavaCall call
                        && call.receiver() != null
                        && call.receiver().type() instanceof JavaClassType(var receiverClass)
                ? receiverClass
                : member.declaringClass();
        return context.javaClasses().model(seenThrough);
    }

    /// Returns the type of the value a name or `_` matches in a scrutinee of type `type`: the non-null type `T` of
    /// a nullable `T?`, else the type itself, every value of which the name matches (E0247, which the pattern
    /// analysis reports). The literal `null` gives the error type, since no variable can have its type.
    private static Type matchedType(Type type) {
        if (type == NullType.NULL) {
            return BuiltinType.ERROR;
        }
        return NullableType.nonNullBase(type);
    }

    /// Returns the immutable variable of type `type` that `pattern` binds, or `null` if it binds none.
    private static @Nullable LocalVariable bindingOf(Pattern pattern, Type type) {
        return switch (pattern) {
            case Pattern.BindingPattern binding ->
                new LocalVariable(binding.name(), type, LocalKind.LET, binding.span());
            case Pattern.WildcardPattern _ -> null;
            case Pattern.VariantPattern variant -> bindingOf(variant.arguments().getFirst(), type);
            default -> throw new IllegalArgumentException("not a pattern of milestone 3: " + pattern);
        };
    }
}
