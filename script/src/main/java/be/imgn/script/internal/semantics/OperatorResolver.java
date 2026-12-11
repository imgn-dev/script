package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Resolves the operators that structs and sum types define (milestone 4 design 5).
///
/// For `a op b`, the candidates are the definitions of `op` in the bodies of the operands' types whose parameter
/// types are the operands' types, exactly, except that a parameter of a Java class type takes any value assignable
/// to it. One candidate is called; two, one in each type, are ambiguous (E0267); none is reported by the caller
/// (E0202), unless one of the types has a malformed definition of `op`, which was reported already. `a > b`, `a <= b`
/// and `a >= b` call `<` with the operands swapped or the result negated. Unary `-` resolves in its operand's type.
final class OperatorResolver {

    private final BindingContext context;

    OperatorResolver(BindingContext context) {
        this.context = context;
    }

    /// Returns `left op right` as a call of the definition it resolves to, an erroneous expression after reporting an
    /// ambiguity or when a malformed definition stands in the way, or `null` when no type defines it for these
    /// operands, which the caller reports.
    ///
    /// @param operationText how the operation is written, as E0267 quotes it: `a * b`
    @Nullable
    BoundExpression resolveBinary(
            BinaryOperator operator,
            BoundExpression left,
            BoundExpression right,
            String operationText,
            SourceSpan span) {
        var called = OverloadableOperator.calledBy(operator);
        if (called == null) {
            return null;
        }
        var swapped = operator == BinaryOperator.GREATER || operator == BinaryOperator.LESS_OR_EQUAL;
        var negated = operator == BinaryOperator.LESS_OR_EQUAL || operator == BinaryOperator.GREATER_OR_EQUAL;
        var argumentTypes = swapped ? List.of(right.type(), left.type()) : List.of(left.type(), right.type());
        var lookup = lookUp(called, argumentTypes);
        if (lookup.candidates().isEmpty()) {
            return lookup.malformed() ? new BoundExpression.ErrorExpression(span) : null;
        }
        var function = single(lookup, operationText, span);
        if (function == null) {
            return new BoundExpression.ErrorExpression(span);
        }
        var type = negated ? BuiltinType.BOOL : function.returnType();
        return new BoundExpression.OperatorCall(function, left, right, swapped, negated, type, span);
    }

    /// Returns the function type the right operand of `operator` is expected to have when the left one is of type
    /// `leftType` (milestone 6 design 1.2 rule 1): the type of the second parameter of the one definition of the
    /// operator by `leftType` whose second parameter has a function type; `null` if there is not exactly one, or
    /// for an operator that swaps its operands.
    @Nullable
    static Type expectedRightOperand(BinaryOperator operator, Type leftType) {
        var called = OverloadableOperator.calledBy(operator);
        var owner = TypeSymbol.of(leftType);
        if (called == null
                || owner == null
                || operator == BinaryOperator.GREATER
                || operator == BinaryOperator.LESS_OR_EQUAL) {
            return null;
        }
        Type expected = null;
        for (var definition : owner.operators()) {
            var parameterTypes = definition.function().parameterTypes();
            if (definition.operator() == called
                    && definition.function().signatureKnown()
                    && parameterTypes.size() == 2
                    && parameterTypes.getFirst().equals(leftType)
                    && parameterTypes.get(1) instanceof FunctionType function) {
                if (expected != null) {
                    return null;
                }
                expected = function;
            }
        }
        return expected;
    }

    /// Returns `-operand` as a call of its type's unary `-`, an erroneous expression when a malformed definition
    /// stands in the way, or `null` when its type defines none for it, which the caller reports.
    @Nullable
    BoundExpression resolveNegation(BoundExpression operand, SourceSpan span) {
        var lookup = lookUp(OverloadableOperator.NEGATE, List.of(operand.type()));
        if (lookup.candidates().isEmpty()) {
            return lookup.malformed() ? new BoundExpression.ErrorExpression(span) : null;
        }
        // A unary operator is looked up in one type, which has at most one definition for its operand's type.
        var function = lookup.candidates().getFirst();
        return new BoundExpression.UnaryOperatorCall(function, operand, function.returnType(), span);
    }

    /// Returns the one candidate of `lookup`, which has some, or `null` after reporting two (E0267).
    ///
    /// @param operationText how the operation is written, as E0267 quotes it
    @Nullable
    FunctionSymbol single(Lookup lookup, String operationText, SourceSpan span) {
        var candidates = lookup.candidates();
        if (candidates.size() > 1) {
            context.report(
                    DiagnosticCode.AMBIGUOUS_OPERATOR,
                    span,
                    operationText,
                    ownerName(candidates.get(0)),
                    ownerName(candidates.get(1)));
            return null;
        }
        return candidates.getFirst();
    }

    private static String ownerName(FunctionSymbol function) {
        var owner = function.owner();
        return owner == null ? function.name() : owner.name();
    }

    /// Returns the well-formed definitions of `operator`, in the types of `argumentTypes` in order, that take
    /// arguments of those types, and whether one of those types has a malformed definition of it.
    static Lookup lookUp(OverloadableOperator operator, List<Type> argumentTypes) {
        var candidates = new ArrayList<FunctionSymbol>();
        var malformed = false;
        var searched = new ArrayList<TypeSymbol>();
        for (var argumentType : argumentTypes) {
            var owner = TypeSymbol.of(argumentType);
            if (owner == null || searched.contains(owner)) {
                continue;
            }
            searched.add(owner);
            for (var definition : owner.operators()) {
                var function = definition.function();
                if (definition.operator() != operator) {
                    continue;
                }
                if (!function.signatureKnown()) {
                    malformed = true;
                } else if (accepts(function.parameterTypes(), argumentTypes)) {
                    candidates.add(function);
                }
            }
        }
        return new Lookup(candidates, malformed);
    }

    /// Returns whether parameters of `parameterTypes` take arguments of `argumentTypes`: each of the same type, or
    /// assignable to a parameter of a Java class type.
    private static boolean accepts(List<Type> parameterTypes, List<Type> argumentTypes) {
        for (var index = 0; index < parameterTypes.size(); index++) {
            var parameterType = parameterTypes.get(index);
            var argumentType = argumentTypes.get(index);
            var accepted = parameterType.equals(argumentType)
                    || (isJavaClass(parameterType) && Assignability.isAssignable(argumentType, parameterType));
            if (!accepted) {
                return false;
            }
        }
        return true;
    }

    private static boolean isJavaClass(Type type) {
        var base = type instanceof NullableType(var nonNull) ? nonNull : type;
        return base instanceof JavaClassType;
    }

    /// The definitions found for an operation, and whether a malformed one was met: when none is found, that one
    /// was reported already, and nothing more is.
    ///
    /// @param candidates the well-formed definitions that take the operands, at most one per type
    /// @param malformed whether a type of the operands has a malformed definition of the operator
    record Lookup(List<FunctionSymbol> candidates, boolean malformed) {

        Lookup {
            candidates = List.copyOf(candidates);
        }
    }
}
