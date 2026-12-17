package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.semantics.Type;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// How the values of a saved type become values of a current type (milestone 7 design 9.1, X5): built once per
/// pair of a saved type and a current type, and memoised, or once per holder whose type changed. The building of
/// the state follows a value's plan as the decoder reports its sequences: a struct's plan says, per saved field,
/// the current field it becomes and that field's plan, and what fills the current fields no saved field gives; a
/// sum type's, per saved variant, the current variant and its fields' plans.
sealed interface ConversionPlan {

    /// Returns whether the values are kept, converted or replaced.
    default boolean keepsValues() {
        return !(this instanceof Discard) && !(this instanceof Initialise);
    }

    /// The values are not kept.
    record Discard() implements ConversionPlan {}

    /// A module variable whose type changed and is reset: its initialiser runs (design 9.2); or a host variable
    /// that keeps the host's value.
    record Initialise() implements ConversionPlan {}

    /// A value of a leaf type copied as it is, or widened (X3).
    ///
    /// @param kind what the leaf holds
    /// @param current its current type
    /// @param javaClass for a Java value, the class each value must be an instance of
    record Leaf(LeafKind kind, Type current, @Nullable Class<?> javaClass) implements ConversionPlan {}

    /// A scalar value given to a host's converter (X9), whose result is checked against the current type.
    ///
    /// @param converter the converter
    /// @param current the current type
    record Converted(Function<@Nullable Object, @Nullable Object> converter, Type current) implements ConversionPlan {}

    /// What a leaf holds.
    enum LeafKind {
        INT,
        LONG,
        FLOAT,
        BOOL,
        STRING,
        JAVA,
        COLLECTION,
        FUNCTION,
        SUBSCRIPTION,
        COROUTINE
    }

    /// Each value is replaced by the same value of the current type: a default, a zero value or a host's
    /// replacement (X4), given as its scalars in its layout's order (`Integer`, `Float`, `Boolean`, a reference or
    /// `null`).
    final class Fill implements ConversionPlan {

        private final @Nullable Object[] scalars;

        Fill(@Nullable Object[] scalars) {
            this.scalars = scalars;
        }

        @Nullable
        Object[] scalars() {
            return scalars;
        }
    }

    /// The plan of a struct's values, made once its holder needs it, filled in when the pair's turn comes: per
    /// saved field, the current field it becomes (-1 if dropped) and its plan; per current field, what fills it
    /// when no saved field gives it (`null` when one does), the position of its first scalar in the struct's
    /// layout, and its scalar count.
    final class Struct implements ConversionPlan {

        private final Type current;
        private final int[] currentField;
        private final ConversionPlan[] fieldPlans;
        private final Object[] @Nullable [] fillers;
        private final int[] offsets;
        private final int[] counts;

        /// Creates the plan into `current` of a struct of `savedFields` fields, `current` having `currentFields`.
        Struct(Type current, int savedFields, int currentFields) {
            this.current = current;
            this.currentField = new int[savedFields];
            this.fieldPlans = new ConversionPlan[savedFields];
            this.fillers = new Object[currentFields][];
            this.offsets = new int[currentFields];
            this.counts = new int[currentFields];
        }

        Type current() {
            return current;
        }

        int[] currentField() {
            return currentField;
        }

        ConversionPlan[] fieldPlans() {
            return fieldPlans;
        }

        Object[] @Nullable [] fillers() {
            return fillers;
        }

        int[] offsets() {
            return offsets;
        }

        int[] counts() {
            return counts;
        }
    }

    /// The plan of the values of a sum type, an `Option` or a `Result`, filled in when the pair's turn comes:
    /// per saved variant, the current variant (-1 if it has none); per saved variant and saved field, the current
    /// field it becomes (-1 if dropped) and its plan; per saved variant and current field of its current variant,
    /// what fills it when no saved field gives it (`null` when one does), and the positions of its scalars in the
    /// current type's layout.
    final class Sum implements ConversionPlan {

        private final Type current;
        private final int[] currentVariant;
        private final int[][] currentField;
        private final ConversionPlan[][] fieldPlans;
        private final Object[] @Nullable [][] fillers;
        private final int[][][] fieldSlots;

        /// Creates the plan into `current` of a type of `savedVariants` variants.
        Sum(Type current, int savedVariants) {
            this.current = current;
            this.currentVariant = new int[savedVariants];
            this.currentField = new int[savedVariants][];
            this.fieldPlans = new ConversionPlan[savedVariants][];
            this.fillers = new Object[savedVariants][][];
            this.fieldSlots = new int[savedVariants][][];
            for (var variant = 0; variant < savedVariants; variant++) {
                currentVariant[variant] = -1;
                currentField[variant] = new int[0];
                fieldPlans[variant] = new ConversionPlan[0];
                fillers[variant] = new Object[0][];
                fieldSlots[variant] = new int[0][];
            }
        }

        Type current() {
            return current;
        }

        int[] currentVariant() {
            return currentVariant;
        }

        int[][] currentField() {
            return currentField;
        }

        ConversionPlan[][] fieldPlans() {
            return fieldPlans;
        }

        Object[] @Nullable [][] fillers() {
            return fillers;
        }

        int[][][] fieldSlots() {
            return fieldSlots;
        }
    }
}
