package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/// The decision tree of a `match` or an `if let` (milestone 4 design 7.7; Maranget, "Compiling pattern matching to
/// good decision trees", 2008), which [DecisionTreeBuilder] builds and the lowering compiles: inner nodes test the
/// value at an [Occurrence] of the scrutinee, leaves name the arm that runs and where its bindings come from.
///
/// A test over a complete set of values has no default path: a [TagSwitch] without `otherwise` takes its last case
/// without testing, and so does a chain of [EnumTest]s over every constant of an enum. A [Fail] only appears in the
/// tree of an `if let`, as its `else` path: the tree of a `match` covers every value.
///
/// A tree may be as deep as its scrutinee has positions, far deeper than the thread's stack allows recursion over
/// it: a stage that walks it keeps its own stack.
public sealed interface DecisionTree {

    /// Returns the trees this node goes on with, in the order of its branches; none for a leaf.
    List<DecisionTree> children();

    /// An inner node, which tests the value at an occurrence of the scrutinee.
    sealed interface Test extends DecisionTree {

        /// Returns the position in the scrutinee of the value this node tests.
        Occurrence occurrence();
    }

    /// Switches on the tag of the sum type, `Option` or `Result` at `occurrence`.
    ///
    /// @param cases a case per tag that some row matches, in ascending tag order
    /// @param otherwise the tree for every other tag; `null` when the cases list every tag, the last case
    ///     then being taken without a test
    record TagSwitch(
            Occurrence occurrence,
            List<Case> cases,
            @Nullable DecisionTree otherwise) implements Test {

        public TagSwitch {
            cases = List.copyOf(cases);
        }

        @Override
        public List<DecisionTree> children() {
            var children = new ArrayList<DecisionTree>(cases.size() + 1);
            for (var tagCase : cases) {
                children.add(tagCase.tree());
            }
            if (otherwise != null) {
                children.add(otherwise);
            }
            return children;
        }
    }

    /// A case of a [TagSwitch]: the tree for the values of tag `tag`.
    ///
    /// @param tag the tag
    /// @param tree the tree for the values of that tag
    record Case(int tag, DecisionTree tree) {}

    /// Switches on the `i32` at `occurrence`, when every `i32` pattern of its column is a literal.
    ///
    /// @param cases the tree for each literal
    /// @param otherwise the tree for every other value
    record IntSwitch(Occurrence occurrence, SortedMap<Integer, DecisionTree> cases, DecisionTree otherwise)
            implements Test {

        public IntSwitch {
            cases = Collections.unmodifiableSortedMap(new TreeMap<>(cases));
        }

        @Override
        public List<DecisionTree> children() {
            var children = new ArrayList<DecisionTree>(cases.values());
            children.add(otherwise);
            return children;
        }
    }

    /// Tests whether the `i32` at `occurrence` lies from `low` to `high`, both included. A bound equal to
    /// `i32.min` or `i32.max` needs no comparison: the builder orders the tests of a column of ranges as a binary
    /// search over its disjoint intervals, each test bounded on one side only.
    record IntRangeTest(Occurrence occurrence, int low, int high, DecisionTree inside, DecisionTree outside)
            implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(inside, outside);
        }
    }

    /// Tests whether the `i64` at `occurrence` lies from `low` to `high`, both included: a literal is a range of one
    /// value.
    record LongRangeTest(Occurrence occurrence, long low, long high, DecisionTree inside, DecisionTree outside)
            implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(inside, outside);
        }
    }

    /// Tests the `bool` at `occurrence`.
    record BoolTest(Occurrence occurrence, DecisionTree whenTrue, DecisionTree whenFalse) implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(whenTrue, whenFalse);
        }
    }

    /// Tests the `f32` at `occurrence` against a literal or a range.
    record FloatTest(Occurrence occurrence, FloatCheck check, DecisionTree yes, DecisionTree no) implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(yes, no);
        }
    }

    /// Switches on the content of the `string` at `occurrence`.
    ///
    /// @param cases the tree for each literal of the column, in the order of the rows
    /// @param otherwise the tree for every other string, in which the column's ranges are still to be tested
    record StringSwitch(Occurrence occurrence, SequencedMap<String, DecisionTree> cases, DecisionTree otherwise)
            implements Test {

        public StringSwitch {
            cases = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(cases));
        }

        @Override
        public List<DecisionTree> children() {
            var children = new ArrayList<DecisionTree>(cases.values());
            children.add(otherwise);
            return children;
        }
    }

    /// Tests whether the `string` at `occurrence` lies in a range, with the order of `<` (`String.compareTo`).
    ///
    /// @param inclusive whether `high` belongs to the range
    record StringRangeTest(
            Occurrence occurrence,
            String low,
            String high,
            boolean inclusive,
            DecisionTree inside,
            DecisionTree outside)
            implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(inside, outside);
        }
    }

    /// Tests whether the value at `occurrence`, of a nullable type, is `null`.
    record NullTest(Occurrence occurrence, DecisionTree whenNull, DecisionTree otherwise) implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(whenNull, otherwise);
        }
    }

    /// Tests whether the non-null value at `occurrence` is an instance of `type` (`instanceof`).
    record TypeTest(Occurrence occurrence, DeclaredClass type, DecisionTree yes, DecisionTree no) implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(yes, no);
        }
    }

    /// Tests whether the value at `occurrence` is the constant `constant` of the Java enum `enumClass`.
    record EnumTest(Occurrence occurrence, DeclaredClass enumClass, String constant, DecisionTree yes, DecisionTree no)
            implements Test {

        @Override
        public List<DecisionTree> children() {
            return List.of(yes, no);
        }
    }

    /// Runs arm `arm`, with its bindings stored from `bindings` (an `if let`'s `then` block is arm 0).
    record Leaf(int arm, List<BindingSource> bindings) implements DecisionTree {

        public Leaf {
            bindings = List.copyOf(bindings);
        }

        @Override
        public List<DecisionTree> children() {
            return List.of();
        }
    }

    /// Stores the bindings of arm `arm` from `bindings` and evaluates its guard: when `true`, runs the arm;
    /// when `false`, goes on with `otherwise`, the tree of the rows after the arm's. The guard of an arm runs
    /// at most once: `otherwise` holds none of the arm's other alternatives.
    record GuardLeaf(int arm, List<BindingSource> bindings, DecisionTree otherwise) implements DecisionTree {

        public GuardLeaf {
            bindings = List.copyOf(bindings);
        }

        @Override
        public List<DecisionTree> children() {
            return List.of(otherwise);
        }
    }

    /// No pattern matches: the `else` path of an `if let`.
    record Fail() implements DecisionTree {

        @Override
        public List<DecisionTree> children() {
            return List.of();
        }
    }

    /// How a [FloatTest] compares its value.
    sealed interface FloatCheck {

        /// Equal to `value`, a literal that is neither NaN nor a zero, so that IEEE equality is identity.
        record Equals(float value) implements FloatCheck {}

        /// Identical to `value`, `0.0` or `-0.0`, which IEEE equality does not tell apart (`Floats.identical`).
        record Identical(float value) implements FloatCheck {}

        /// Any NaN: `f32.nan` as a pattern matches every NaN (design 4.7).
        record IsNaN() implements FloatCheck {}

        /// In a range, with IEEE comparisons, which NaN fails.
        ///
        /// @param inclusive whether `high` belongs to the range
        record InRange(float low, float high, boolean inclusive) implements FloatCheck {}
    }
}
