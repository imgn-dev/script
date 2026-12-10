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

/// Binds the conditions of `if` arms: a `bool` expression, or `let pattern = scrutinee` (milestone 3 design 4.6),
/// whose binding is declared for the arm's block only. The statement and expression binders bind an arm in two calls,
/// [#bind(IfCondition)] then [#bindBlock(BoundCondition, Block, Function)], so that each can note in between what the
/// condition means for the reachability of the block.
final class IfConditionBinder {

    /// The name of the hidden variable that holds the value of an `if let` scrutinee.
    private static final String SCRUTINEE_NAME = "scrutinee";

    /// How a type mismatch names the type `Ok` and `Err` patterns match.
    private static final String RESULT_TYPE_NAME = "Result";

    /// How a type mismatch names the type a name or `_` pattern matches: any nullable type.
    private static final String NULLABLE_TYPE_NAME = "T?";

    /// The name of the pattern that matches the value of a call that returned.
    private static final String OK_NAME = "Ok";

    /// The variants milestone 3's patterns name: those of `Result`.
    private static final Set<String> RESULT_VARIANT_NAMES = Set.of(OK_NAME, "Err");

    private final BindingContext context;
    private final ExpressionBinder expressions;

    IfConditionBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds the condition of an arm. The variable an `if let` binds is created here but declared by
    /// [#bindBlock(BoundCondition, Block, Function)], so that the scrutinee cannot see it: `if let hero = hero`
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
    /// variable the condition binds, if any, is declared.
    BoundBlock bindBlock(BoundCondition condition, Block block, Function<Block, BoundBlock> blockBinder) {
        var binding = condition.binding();
        if (binding == null) {
            return blockBinder.apply(block);
        }
        context.enterScope();
        try {
            declare(binding);
            return blockBinder.apply(block);
        } finally {
            context.exitScope();
        }
    }

    /// Binds the block of an arm of an `if` used as a value, whose condition is `condition`, as
    /// [#bindBlock(BoundCondition, Block, Function)] does, where a value of type `expected` is expected, if not
    /// `null` ([StatementBinder#bindValueBlock(Block, Type)]).
    BoundBlock bindValueBlock(BoundCondition condition, Block block, @Nullable Type expected) {
        var binding = condition.binding();
        if (binding == null) {
            return expressions.statements().bindValueBlock(block, expected);
        }
        context.enterScope();
        try {
            declare(binding);
            return expressions.statements().bindValueBlock(block, expected);
        } finally {
            context.exitScope();
        }
    }

    private void declare(LocalVariable binding) {
        if (context.checkDeclarable(binding.name(), binding.declarationSpan())) {
            context.scope().declare(binding);
        }
    }

    /// Binds `let pattern = scrutinee`. The scrutinee must have a value, or be a call that maps exceptions to
    /// results; a pattern that cannot match it is reported, and its binding, if any, gets the error type, so that
    /// its uses report nothing more. Only milestone 3's patterns are bound yet: a name, `_`, and `Ok` or `Err`
    /// around a name or `_`. Any other pattern is reported (E0246) and binds nothing; so is a script `Option` or
    /// `Result` value, whatever the pattern: their patterns come later in milestone 4.
    private BoundCondition bindLet(IfCondition.LetCondition letCondition) {
        var stackEmpty = context.stackEmpty();
        var scrutinee = expressions.bindScrutinee(letCondition.head());
        var pattern = letCondition.pattern();
        if (!isMilestoneThreePattern(pattern)) {
            context.report(DiagnosticCode.PATTERN_NOT_SUPPORTED, pattern.span());
            var wildcard = new Pattern.WildcardPattern(pattern.span());
            return nonNullMatch(context.requireValue(scrutinee), wildcard, BuiltinType.ERROR);
        }
        return bindMilestoneThreePattern(letCondition, scrutinee, stackEmpty);
    }

    /// Binds `let pattern = scrutinee` whose pattern is one of milestone 3's, `scrutinee` being already bound where
    /// the operand stack is empty if `stackEmpty`.
    private BoundCondition bindMilestoneThreePattern(
            IfCondition.LetCondition letCondition, BoundExpression scrutinee, boolean stackEmpty) {
        var pattern = letCondition.pattern();
        if (MappedCalls.isMappedCall(scrutinee)
                && scrutinee.type() instanceof ResultType resultType
                && pattern instanceof Pattern.VariantPattern variant) {
            if (!stackEmpty) {
                context.report(DiagnosticCode.RESULT_IF_LET_NESTED, letCondition.span());
                return nonNullMatch(scrutinee, pattern, BuiltinType.ERROR);
            }
            return bindResultMatch(scrutinee, resultType, variant);
        }
        var head = context.requireValue(scrutinee);
        if (!MappedCalls.isMappedCall(head)
                && (head.type() instanceof ResultType || head.type() instanceof OptionType)) {
            context.report(DiagnosticCode.PATTERN_NOT_SUPPORTED, pattern.span());
            return nonNullMatch(head, pattern, BuiltinType.ERROR);
        }
        var matchedType = head.type().isError() ? BuiltinType.ERROR : matchedType(pattern, head);
        return nonNullMatch(head, pattern, matchedType);
    }

    /// Returns whether `pattern` is one of milestone 3's: a name, `_`, or `Ok` or `Err` around a name or `_`.
    private static boolean isMilestoneThreePattern(Pattern pattern) {
        return switch (pattern) {
            case Pattern.BindingPattern _, Pattern.WildcardPattern _ -> true;
            case Pattern.VariantPattern variant ->
                variant.path().size() == 1
                        && RESULT_VARIANT_NAMES.contains(variant.path().getFirst())
                        && variant.arguments().size() == 1
                        && isNameOrWildcard(variant.arguments().getFirst());
            default -> false;
        };
    }

    private static boolean isNameOrWildcard(Pattern pattern) {
        return pattern instanceof Pattern.BindingPattern || pattern instanceof Pattern.WildcardPattern;
    }

    /// Returns the test of a nullable `head` against `pattern`, whose binding, if any, has the type `matchedType`.
    private static BoundCondition nonNullMatch(BoundExpression head, Pattern pattern, Type matchedType) {
        var scrutinee = new LocalVariable(SCRUTINEE_NAME, head.type(), LocalKind.HIDDEN, head.span());
        return new BoundCondition.NonNullMatch(head, scrutinee, bindingOf(pattern, matchedType));
    }

    /// Binds `Ok(p)` or `Err(p)` over `head`, a call that maps exceptions to results (milestone 3 design 6.2): `Ok`
    /// binds the call's value, which a `void` method does not have (E0256 for a binding), and `Err` its error.
    private BoundCondition bindResultMatch(
            BoundExpression head, ResultType resultType, Pattern.VariantPattern variant) {
        var member = MappedCalls.memberOf(head);
        var isOk = variant.path().getFirst().equals(OK_NAME);
        var boundType = isOk ? resultType.valueType() : resultType.errorType();
        if (boundType == BuiltinType.UNIT && variant.arguments().getFirst() instanceof Pattern.BindingPattern binding) {
            context.report(DiagnosticCode.OK_OF_VOID, binding.span(), MappedCalls.displayName(member));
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

    /// Returns the type of the value `pattern` matches in `head`: the non-null type `T` of a nullable `T?` for a name
    /// or `_`. Anything else is reported, and gives the error type: a name or `_` on a value that is never `null`
    /// (E0247) or on a `Result` (E0210), and an `Ok` or `Err` pattern on a value that is not a `Result` (E0210).
    private Type matchedType(Pattern pattern, BoundExpression head) {
        var type = head.type();
        if (pattern instanceof Pattern.VariantPattern) {
            context.report(DiagnosticCode.TYPE_MISMATCH, head.span(), RESULT_TYPE_NAME, type.displayName());
            return BuiltinType.ERROR;
        }
        if (type instanceof NullableType(var base)) {
            return base;
        }
        if (type instanceof ResultType) {
            context.report(DiagnosticCode.TYPE_MISMATCH, head.span(), NULLABLE_TYPE_NAME, type.displayName());
            return BuiltinType.ERROR;
        }
        context.report(DiagnosticCode.IF_LET_ALWAYS_MATCHES, head.span(), type.displayName());
        return BuiltinType.ERROR;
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
