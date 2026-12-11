package be.imgn.script.internal.semantics;

import java.util.List;

/// The type of a function value (milestone 6 design 1.1): `fn(i32, i32) -> bool`, `fn(Enemy)` without a result.
/// Function types are structural, so two are equal when their parameter types are equal in order and their
/// results are equal, and invariant: no function type is assignable to another. A value is one counted
/// reference scalar, a `FunctionValue` (design 2.1).
///
/// @param parameterTypes the parameter types, in order
/// @param resultType the result type; the unit type for a function without a result
public record FunctionType(List<Type> parameterTypes, Type resultType) implements CountedType {

    public FunctionType {
        parameterTypes = List.copyOf(parameterTypes);
    }

    /// Returns whether a call of a function of this type has a value.
    public boolean hasResult() {
        return !resultType.equals(BuiltinType.UNIT);
    }

    @Override
    public String displayName() {
        var text = new StringBuilder("fn(");
        for (var index = 0; index < parameterTypes.size(); index++) {
            if (index > 0) {
                text.append(", ");
            }
            text.append(parameterTypes.get(index).displayName());
        }
        text.append(')');
        if (hasResult()) {
            text.append(" -> ").append(resultType.displayName());
        }
        return text.toString();
    }
}
