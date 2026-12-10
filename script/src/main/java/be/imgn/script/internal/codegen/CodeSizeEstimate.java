package be.imgn.script.internal.codegen;

import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.ScalarPlace;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;

/// An estimate of the code of lowered statements, never less than its real size (`docs/design/03-05-emitter.md`
/// 3.5, milestone 4 design 7.11), in two parts: the bytes of code known to hold no jump, and the bytes of the rest.
///
/// **Exact weights.** The code that scalar expansion multiplies is weighed by what it emits at most: the store of
/// a local declaration, assignment or whole-value assignment, a cell write and a register write; and, as an operand
/// of one of them or of another of the following, a literal, a local read, a cell read, a register read, an
/// arithmetic operator, a comparison, the eager `&` of a compound equality, a conversion, a call of a script or
/// host function, and a block value. Those parents emit nothing for an operand besides its own code, so these
/// weights hold no slack for them. Each is measured on real classes, with `wide` local accesses and `ldc_w`
/// constants (`ModuleSizeCheckTest`), and none of this code holds a jump but a comparison's, counted with the
/// rest. A block statement emits nothing itself.
///
/// **Generic weights.** Every other node, and any of the above as the operand of another parent, counts as
/// [#BYTES_PER_NODE] bytes, more than any node emits, plus the allowances of the nodes whose code depends on a
/// layout or a call; a parent such as an `if` arm, the array of a long interpolation or a call's argument list
/// emits some code per operand that its operands' slack covers. A lowered `match` is weighed by its decision tree.
///
/// **Jumps.** The weights count every jump as its short form, three bytes. They bound the real code when the
/// method holds at most 32767 bytes, since then no jump offset can overflow. Beyond that, the Class-File API
/// rebuilds the method with every forward jump long: a `goto` becomes a five-byte `goto_w`, a conditional jump an
/// inverted one over a `goto_w`, eight bytes. Only the bytes of the rest can hold jumps, so the code with long
/// jumps is at most the jump-free bytes plus eight thirds of the rest.
///
/// @param jumpFreeBytes the bytes of the code that holds no jump
/// @param otherBytes the bytes of the rest of the code, with its jumps short
record CodeSizeEstimate(int jumpFreeBytes, int otherBytes) {

    /// The largest code whose jumps are all short: no offset within it exceeds a signed 16-bit value.
    static final int SHORT_JUMP_CODE_LIMIT = Short.MAX_VALUE;

    /// The most bytes of code a JVM method can have (JVMS 4.7.3, `code_length`).
    static final int MAXIMUM_CODE_BYTES = 65_535;

    /// The `return` that ends a method, besides the code of its statements.
    static final int RETURN_BYTES = 1;

    /// A long jump's bytes over a short one's: eight bytes for three, at most.
    private static final int LONG_JUMP_NUMERATOR = 8;

    private static final int LONG_JUMP_DENOMINATOR = 3;

    /// More bytes than the code of any bound node: the largest, a string ordering, emits eleven (checked by
    /// `ModuleSizeCheckTest`).
    private static final int BYTES_PER_NODE = 16;

    /// The load or the store of a local: `wide`, the instruction and a two-byte index.
    private static final int LOCAL_ACCESS_BYTES = 4;

    /// A constant that is not one of the one-byte `iconst_<n>`, `fconst_<n>` or `aconst_null`: a `bipush`, a
    /// `sipush`, an `ldc` or an `ldc_w`, at most three bytes.
    private static final int CONSTANT_BYTES = 3;

    /// A one-byte constant: `iconst_<n>` from -1 to 5 (which `false` and `true` use), `fconst_<n>`, `aconst_null`.
    private static final int SMALL_CONSTANT_BYTES = 1;

    /// The `iconst_<n>` constants run from -1 to 5.
    private static final int SMALL_INT_MINIMUM = -1;

    private static final int SMALL_INT_MAXIMUM = 5;

    /// An arithmetic or bitwise operator, a prefix operator or a conversion: one or two instructions, or the call of
    /// a runtime helper (an `i32` division or remainder, a concatenation, a conversion to `string`), at most three
    /// bytes.
    private static final int OPERATOR_BYTES = 3;

    /// A comparison besides its operands: at most an `fcmpl` or a call of `String.compareTo` (three bytes), the
    /// branch on it and the push of `0` or `1` on each path, joined by a `goto`, 11 bytes; an equality of strings,
    /// a call and a negation, emits five. Its code holds jumps.
    private static final int COMPARISON_BYTES = 11;

    /// The read of a module or global variable's cell: its `ldc_w`, the `invokevirtual` of its getter and a
    /// `checkcast`, nine bytes.
    private static final int CELL_READ_BYTES = 9;

    /// The store of one scalar in a cell by a whole-value assignment: the cell's `ldc_w` before the source and the
    /// `invokevirtual` of its setter after it, six bytes.
    private static final int CELL_WRITE_BYTES = 6;

    /// The read of a return register (milestone 4 design 7.4): the registers' `ldc_w`, the index (at most three
    /// bytes), the accessor's `invokevirtual` and a `checkcast`, twelve bytes.
    private static final int REGISTER_READ_BYTES = 12;

    /// The write of a return register besides its value: the registers' `ldc_w`, the index and the accessor's
    /// `invokevirtual`, nine bytes.
    private static final int REGISTER_WRITE_BYTES = 9;

    /// The call of a script function, an `invokestatic`, or of a host function, an `invokedynamic`, besides its
    /// arguments: at most five bytes.
    private static final int CALL_BYTES = 5;

    /// A block value besides its statements and its value: nothing.
    private static final int BLOCK_VALUE_BYTES = 0;

    /// The bytes a Java method or constructor call may emit beyond [#BYTES_PER_NODE] (milestone 3 design 7.7): its
    /// invoke instruction (five bytes for `invokeinterface`), the cast and the null check of its result, the jump
    /// over its handler and the handler, at most 19 bytes in all (checked by `ModuleSizeCheckTest`). The read of a
    /// record component (milestone 4 design 8.2) is such a call (`invokevirtual`) with the load of the record
    /// object, at most four bytes, before it: at most 21 bytes, which its node and this allowance cover. Each such
    /// call has one exception-table entry, which needs no count of its own: a method's code budget lets it hold
    /// far fewer than the 65535 entries a table may have. The construction of a record that goes to Java is such a
    /// call too (`new`, `dup`, `invokespecial`, the jump over its handler and the handler: 14 bytes), its
    /// components nodes of their own, so that each component weighs 16 bytes (milestone 4 design 7.11).
    private static final int JAVA_CALL_ALLOWANCE = 16;

    /// The bytes that set a pool slot to `null` in the prologue: `aconst_null`, a wide `astore`.
    private static final int POOL_PROLOGUE_SLOT_BYTES = 5;

    /// The bytes that release a pool slot in the cleanup handler: a wide `aload`, `invokestatic`, `pop`.
    private static final int POOL_HANDLER_SLOT_BYTES = 8;

    /// The bytes that release a pool slot on an exit: a wide `aload`, `invokestatic`, a wide `astore`.
    private static final int POOL_EXIT_SLOT_BYTES = 11;

    /// The bytes that unwind the pin stack on an exit: its load, a wide `iload`, `invokevirtual`.
    private static final int POOL_UNWIND_BYTES = 12;

    /// The bytes a materialised call (milestone 4 design 7.8) emits besides its call's, whose allowance covers the
    /// normal path's jump to the join and the trap: the test of the mapping in its handler (`dup`, `ldc_w`, `swap`,
    /// `invokevirtual`, `ifeq`: 11 bytes), the conversion of the error, or the `pop` and `aconst_null` of an unread
    /// one (3), and the handler's jump to the join (3), at most 17 bytes in all (checked by `ModuleSizeCheckTest`).
    /// With [#MATERIALISED_SCALAR_BYTES], it bounds the node's code, which is weighed by them alone.
    private static final int MAPPED_HANDLER_ALLOWANCE = 24;

    /// The bytes a materialised call emits for each scalar of its `Result`: on each of its two paths, the push of a
    /// neutral value or of the tag (one byte) and the store (four bytes at most, with `wide`), 10 bytes in all.
    private static final int MATERIALISED_SCALAR_BYTES = 12;

    /// The bytes a transfer through a return register (milestone 4 design 7.4) emits beyond [#BYTES_PER_NODE] where
    /// it is weighed generically: the registers' `ldc_w`, the index's `bipush`, the accessor's `invokevirtual`, a
    /// `checkcast` and the store or load of its local, at most 15 bytes in all (milestone 4 design 7.11).
    private static final int REGISTER_TRANSFER_ALLOWANCE = 16;

    /// The bytes a switch value (milestone 4 design 7.5, rule 5) emits beyond [#BYTES_PER_NODE] and its cases' nodes:
    /// its `tableswitch` without the jump offsets of its cases, at most 3 bytes of padding and 13 more.
    private static final int SWITCH_ALLOWANCE = 16;

    /// The bytes each case of a switch value emits beyond its node: its jump offset in the `tableswitch` and its
    /// `goto` to the end, 7 bytes.
    private static final int SWITCH_CASE_ALLOWANCE = 8;

    /// The bytes a lowered `match` (milestone 4 design 7.7) emits for a `bool`, `null`, type, Java enum or `f32`
    /// test of its decision tree: at most two comparisons, each a load (four bytes with `wide`), a constant
    /// (three with `ldc_w`), for `f32` an `fcmpl` or an `fcmpg` (one), and a jump (three); an `f32` NaN test or a
    /// call of `Floats.identical` (three); a `null` or `bool` test; or a type or Java enum test, a load, an
    /// `instanceof` or a `getstatic` (three) and a jump (three): at most 22 bytes.
    private static final int TREE_TEST_BYTES = 24;

    /// The bytes of each bound an `i32` range test compares at: a load (four bytes with `wide`), the bound (three)
    /// and an `if_icmplt` or `if_icmpgt` (three).
    private static final int RANGE_BOUND_BYTES = 10;

    /// The bytes of a `string` range test: at each bound, a load (four bytes with `wide`), the bound (three with
    /// `ldc_w`), the `compareTo` call (three) and a jump (three): 26 bytes.
    private static final int STRING_RANGE_TEST_BYTES = 28;

    /// The bytes of a `tableswitch` or `lookupswitch` of a decision tree besides its entries: the load of its value
    /// (four bytes with `wide`), the instruction, at most 3 bytes of padding, and the default and the bounds or the
    /// count, 4 bytes each: at most 20 bytes.
    private static final int TREE_SWITCH_BYTES = 20;

    /// The bytes of each entry of a `tableswitch`: its jump offset.
    private static final int TABLE_ENTRY_BYTES = 4;

    /// The bytes of each pair of a `lookupswitch`: its key and its jump offset.
    private static final int LOOKUP_PAIR_BYTES = 8;

    /// The bytes of a switch on `string` literals besides its literals: as for [#TREE_SWITCH_BYTES], at most 24.
    private static final int STRING_SWITCH_BYTES = 24;

    /// The bytes of each literal of a switch on `string` literals: its pair in the hash code's `lookupswitch`
    /// (eight), its `equals` test, the literal (three with `ldc_w`), a load (four with `wide`), the call and a jump
    /// (three each), and its bucket's `goto` (three, short as every jump here): 24 bytes.
    private static final int STRING_CASE_BYTES = 28;

    /// The bytes of a jump: a `goto` to an arm, to the failed path or to the end of a `match`.
    private static final int JUMP_BYTES = 3;

    /// The bytes of a guarded leaf besides its bindings: its `goto` (three bytes, short as every jump here), the
    /// store of its index for a shared guard (five) and the guard's `ifne` (three), 11 bytes.
    private static final int GUARD_LEAF_BYTES = 16;

    /// The bytes of each tag of a tag switch's range, and of each continuation of a shared guard: its jump offset in
    /// the `tableswitch`.
    private static final int TAG_ENTRY_BYTES = 4;

    /// The bytes of each scalar a leaf binds: its load and its store (four bytes each with `wide`) and a
    /// `checkcast` (three).
    private static final int BINDING_SCALAR_BYTES = 11;

    /// The bytes of each counted scalar a leaf binds besides [#BINDING_SCALAR_BYTES]: the `invokestatic` of its
    /// retain (three).
    private static final int COUNTED_BINDING_BYTES = 3;

    /// The bytes of each counted scalar a guarded leaf binds, released when its guard is `false`: its load and its
    /// store (four bytes each with `wide`) and the `invokestatic` of the release (three).
    private static final int GUARD_RELEASE_BYTES = 11;

    /// The bytes of an arm whose guard several leaves share besides its jumps: the load of the continuation index
    /// and its `tableswitch`, at most 20 bytes besides its entries (four bytes each, counted with the leaves).
    private static final int SHARED_GUARD_BYTES = 24;

    /// The bytes a collection loop (milestone 5 design 5.2) emits besides its body and its hoisted columns: the
    /// read of the length (a wide `aload`, `invokevirtual`, a wide `istore`: 11 bytes), the start of the index (a
    /// one-byte constant and a wide `istore`: 5), the test at its head (two wide `iload`s and `if_icmpge`: 11) and
    /// the increment and back edge (a wide `iinc` and `goto`: 9), 36 bytes in all. Its code holds jumps.
    private static final int COLLECTION_LOOP_BYTES = 40;

    /// The bytes of each column a collection loop hoists: a wide `aload` of the storage, the column's number (at most
    /// three bytes), the accessor's `invokevirtual` and a wide `astore`, 14 bytes.
    private static final int HOISTED_COLUMN_BYTES = 16;

    /// Returns the estimate of the code of `statement`.
    static CodeSizeEstimate of(BoundStatement statement) {
        var weigher = new Weigher();
        new BoundTreeWalker(weigher::weighStatement, weigher::weighExpression).walk(statement);
        var pool = CleanupHandlerEmitter.countedLocalsOf(statement).size();
        var poolBytes = poolBytes(pool, weigher.exitCleanups);
        return new CodeSizeEstimate(
                Math.toIntExact(weigher.jumpFreeBytes + poolBytes), Math.toIntExact(weigher.otherBytes));
    }

    /// Returns the bytes of the pool of `slots` counted slots (milestone 5 design 5.4 rule 6): the prologue that
    /// sets each to `null`, the cleanup handler that releases each and rethrows, and `exitCleanups` releases of the
    /// whole pool followed by an unwinding of the pin stack, the most a `return`, `break` or `continue` emits.
    private static long poolBytes(int slots, int exitCleanups) {
        if (slots == 0) {
            return 0;
        }
        var handler = (long) slots * (POOL_PROLOGUE_SLOT_BYTES + POOL_HANDLER_SLOT_BYTES) + RETURN_BYTES;
        return handler + (long) exitCleanups * ((long) slots * POOL_EXIT_SLOT_BYTES + POOL_UNWIND_BYTES);
    }

    /// Returns the estimate of this code followed by `other`'s.
    CodeSizeEstimate plus(CodeSizeEstimate other) {
        return new CodeSizeEstimate(jumpFreeBytes + other.jumpFreeBytes, otherBytes + other.otherBytes);
    }

    /// Returns the bytes of the code with short jumps, never less than its real size when that is at most
    /// [#SHORT_JUMP_CODE_LIMIT].
    int shortJumpBytes() {
        return jumpFreeBytes + otherBytes;
    }

    /// Returns the bytes of the code with every jump long, never less than its real size whatever it is.
    int longJumpBytes() {
        var inflated = ((long) otherBytes * LONG_JUMP_NUMERATOR + LONG_JUMP_DENOMINATOR - 1) / LONG_JUMP_DENOMINATOR;
        return Math.toIntExact(jumpFreeBytes + inflated);
    }

    /// Returns whether this code, with the `return` that ends a method, fits in one method: with short jumps, or
    /// with long ones.
    boolean fitsInOneMethod() {
        return shortJumpBytes() + RETURN_BYTES <= SHORT_JUMP_CODE_LIMIT
                || (long) longJumpBytes() + RETURN_BYTES <= MAXIMUM_CODE_BYTES;
    }

    /// Returns the generic weight of `expression` itself, without its operands.
    private static int genericBytes(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.JavaNew _,
                    BoundExpression.JavaCall _,
                    BoundExpression.RecordAccessor _,
                    BoundExpression.RecordConstruction _ -> BYTES_PER_NODE + JAVA_CALL_ALLOWANCE;
            case BoundExpression.RegisterRead _ -> BYTES_PER_NODE + REGISTER_TRANSFER_ALLOWANCE;
            case BoundExpression.SwitchValue switchValue ->
                BYTES_PER_NODE
                        + SWITCH_ALLOWANCE
                        + SWITCH_CASE_ALLOWANCE * switchValue.cases().size();
            default -> BYTES_PER_NODE;
        };
    }

    /// Returns the generic weight of `statement` itself, without its parts.
    private static int genericBytes(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.MaterialisedCall call ->
                MAPPED_HANDLER_ALLOWANCE
                        + MATERIALISED_SCALAR_BYTES * call.targets().size();
            case BoundStatement.LoweredMatch match -> matchBytes(match);
            case BoundStatement.CollectionLoop loop ->
                COLLECTION_LOOP_BYTES
                        + HOISTED_COLUMN_BYTES
                                * CollectionLoopEmitter.hoistedColumns(loop).size();
            default -> BYTES_PER_NODE;
        };
    }

    /// Returns the bytes a lowered `match` emits beyond the nodes of its guards and blocks: the code of each node of
    /// its decision tree, walked with a stack of its own since a tree may be thousands of nodes deep, the jumps of
    /// its arms and of its failed path, and the dispatch of each guard that several leaves share.
    private static int matchBytes(BoundStatement.LoweredMatch match) {
        var bytes = JUMP_BYTES * (match.arms().size() + 1);
        var guardLeaves = new int[match.arms().size()];
        Deque<DecisionTree> pending = new ArrayDeque<>();
        pending.push(match.tree());
        while (!pending.isEmpty()) {
            var tree = pending.pop();
            bytes += treeNodeBytes(tree, match);
            if (tree instanceof DecisionTree.GuardLeaf leaf && ++guardLeaves[leaf.arm()] == 2) {
                bytes += SHARED_GUARD_BYTES;
            }
            for (var child : tree.children()) {
                pending.push(child);
            }
        }
        return bytes;
    }

    /// Returns the bytes of the code of `tree`'s own node in `match`.
    private static int treeNodeBytes(DecisionTree tree, BoundStatement.LoweredMatch match) {
        return switch (tree) {
            case DecisionTree.TagSwitch tagSwitch -> tagSwitchBytes(tagSwitch);
            case DecisionTree.IntSwitch intSwitch -> intSwitchBytes(intSwitch);
            case DecisionTree.IntRangeTest rangeTest -> RANGE_BOUND_BYTES * comparedBounds(rangeTest);
            case DecisionTree.StringSwitch stringSwitch ->
                STRING_SWITCH_BYTES + STRING_CASE_BYTES * stringSwitch.cases().size();
            case DecisionTree.StringRangeTest _ -> STRING_RANGE_TEST_BYTES;
            case DecisionTree.Leaf leaf -> JUMP_BYTES + bindingBytes(match, leaf.arm());
            case DecisionTree.GuardLeaf leaf ->
                GUARD_LEAF_BYTES
                        + TAG_ENTRY_BYTES
                        + bindingBytes(match, leaf.arm())
                        + GUARD_RELEASE_BYTES * countedBindingScalars(match, leaf.arm());
            case DecisionTree.Fail _ -> JUMP_BYTES;
            default -> TREE_TEST_BYTES;
        };
    }

    /// Returns the bytes of the `tableswitch` of `tagSwitch` over the tags it tests: none when a case alone is
    /// left, which then needs no test.
    private static int tagSwitchBytes(DecisionTree.TagSwitch tagSwitch) {
        var cases = tagSwitch.cases();
        var tested = tagSwitch.otherwise() == null ? cases.subList(0, cases.size() - 1) : cases;
        if (tested.isEmpty()) {
            return 0;
        }
        var range = tested.getLast().tag() - tested.getFirst().tag() + 1;
        return TREE_SWITCH_BYTES + TABLE_ENTRY_BYTES * range;
    }

    /// Returns the bytes of the switch of `intSwitch`: a `tableswitch` or a `lookupswitch`, as [MatchEmitter]
    /// chooses, or nothing when it has no case.
    private static int intSwitchBytes(DecisionTree.IntSwitch intSwitch) {
        var cases = intSwitch.cases();
        if (cases.isEmpty()) {
            return 0;
        }
        int low = cases.firstKey();
        int high = cases.lastKey();
        if (MatchEmitter.prefersTableSwitch(low, high, cases.size())) {
            return Math.toIntExact(TREE_SWITCH_BYTES + TABLE_ENTRY_BYTES * ((long) high - low + 1));
        }
        return TREE_SWITCH_BYTES + LOOKUP_PAIR_BYTES * cases.size();
    }

    /// Returns at how many of its bounds `rangeTest` compares: the upper one is compared even when both are the
    /// limits of `i32` (see [MatchEmitter]).
    private static int comparedBounds(DecisionTree.IntRangeTest rangeTest) {
        var lowIsCompared = rangeTest.low() != Integer.MIN_VALUE;
        var highIsCompared = rangeTest.high() != Integer.MAX_VALUE || !lowIsCompared;
        return (lowIsCompared ? 1 : 0) + (highIsCompared ? 1 : 0);
    }

    /// Returns the bytes of the stores of the bindings of arm `arm` of `match`, with the retains of the counted
    /// ones.
    private static int bindingBytes(BoundStatement.LoweredMatch match, int arm) {
        return BINDING_SCALAR_BYTES * bindingScalars(match, arm)
                + COUNTED_BINDING_BYTES * countedBindingScalars(match, arm);
    }

    /// Returns the number of counted scalars that arm `arm` of `match` binds.
    private static int countedBindingScalars(BoundStatement.LoweredMatch match, int arm) {
        var count = 0;
        for (var binding : match.arms().get(arm).bindings()) {
            for (var scalar : binding.scalars()) {
                if (scalar.isCounted()) {
                    count++;
                }
            }
        }
        return count;
    }

    /// Returns the number of scalars the bindings of arm `arm` of `match` hold.
    private static int bindingScalars(BoundStatement.LoweredMatch match, int arm) {
        var count = 0;
        for (var binding : match.arms().get(arm).bindings()) {
            count += binding.scalars().size();
        }
        return count;
    }

    /// Adds up the weights of the nodes of a tree, visited by a [BoundTreeWalker] in prefix order: a node weighed
    /// exactly as an operand of its parent is weighed when its parent is, and skipped when the walker reaches it,
    /// as many times as it was weighed so.
    private static final class Weigher {

        /// The weight of a node whose code [#exactBytes(BoundExpression)] does not know.
        private static final int NOT_EXACT = -1;

        private long jumpFreeBytes;
        private long otherBytes;

        /// The `return`s, `break`s and `continue`s that release the pool, which [#poolBytes] weighs.
        private int exitCleanups;

        /// The operands weighed exactly with their parent that the walker has yet to reach, each counted once per
        /// time it was weighed: lowering may use one node in several places, and the emitter emits each.
        private final IdentityHashMap<BoundExpression, Integer> weighed = new IdentityHashMap<>();

        void weighStatement(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.VariableDeclaration declaration -> {
                    jumpFreeBytes += LOCAL_ACCESS_BYTES;
                    weighOperand(declaration.initializer());
                }
                case BoundStatement.Assignment assignment -> {
                    jumpFreeBytes += LOCAL_ACCESS_BYTES;
                    weighOperand(assignment.value());
                }
                case BoundStatement.ScalarAssignment assignment -> {
                    for (var target : assignment.targets()) {
                        jumpFreeBytes +=
                                target instanceof ScalarPlace.LocalPlace ? LOCAL_ACCESS_BYTES : CELL_WRITE_BYTES;
                    }
                    assignment.sources().forEach(this::weighOperand);
                }
                case BoundStatement.RegisterWrite write -> {
                    jumpFreeBytes += REGISTER_WRITE_BYTES;
                    weighOperand(write.value());
                }
                case BoundStatement.BlockStatement _ -> {
                    // A block emits nothing itself: its slots and the scope of its locals are bookkeeping.
                }
                case BoundStatement.ExitCleanup _ -> exitCleanups++;
                default -> otherBytes += genericBytes(statement);
            }
        }

        void weighExpression(BoundExpression expression) {
            var pendingVisits = weighed.getOrDefault(expression, 0);
            if (pendingVisits > 0) {
                weighed.put(expression, pendingVisits - 1);
                return;
            }
            otherBytes += genericBytes(expression);
            var pending = new ArrayDeque<BoundExpression>();
            pushOperands(expression, pending);
            weighOperands(pending);
        }

        /// Weighs `operand` exactly if its kind's code is known; otherwise the walker weighs it generically.
        private void weighOperand(BoundExpression operand) {
            var pending = new ArrayDeque<BoundExpression>();
            pending.push(operand);
            weighOperands(pending);
        }

        /// Weighs exactly each of `pending` whose kind's code is known, and its operands in turn, with a stack of
        /// its own rather than by recursion: the walker already recurses as deep as the tree.
        private void weighOperands(Deque<BoundExpression> pending) {
            while (!pending.isEmpty()) {
                var operand = pending.pop();
                var bytes = exactBytes(operand);
                var comparison = bytes == NOT_EXACT
                        && operand instanceof BoundExpression.Binary binary
                        && ComparisonEmitter.handles(binary.operator());
                if (bytes != NOT_EXACT || comparison) {
                    weighed.merge(operand, 1, Integer::sum);
                    if (comparison) {
                        // Its code holds jumps, which may grow long.
                        otherBytes += COMPARISON_BYTES;
                    } else {
                        jumpFreeBytes += bytes;
                    }
                    pushOperands(operand, pending);
                }
            }
        }

        /// Returns whether `binary` is a comparison or the eager `&` of a compound equality, which emit nothing for
        /// their operands besides their own code.
        private static boolean isComparisonOrEagerAnd(BoundExpression.Binary binary) {
            return ComparisonEmitter.handles(binary.operator())
                    || binary.operator() == BoundBinaryOperator.BOOL_EAGER_AND;
        }

        /// Pushes the operands of `expression` if it emits no code for them but their own: an arithmetic operator, a
        /// conversion, a call of a script or host function, or the value of a block value.
        private static void pushOperands(BoundExpression expression, Deque<BoundExpression> pending) {
            switch (expression) {
                case BoundExpression.Binary binary
                when ArithmeticEmitter.handles(binary.operator()) || isComparisonOrEagerAnd(binary) -> {
                    pending.push(binary.right());
                    pending.push(binary.left());
                }
                case BoundExpression.Unary unary -> pending.push(unary.operand());
                case BoundExpression.Conversion conversion -> pending.push(conversion.operand());
                case BoundExpression.Call call -> pushAll(call.arguments(), pending);
                case BoundExpression.HostFunctionCall call -> pushAll(call.arguments(), pending);
                case BoundExpression.BlockValue block -> pushValue(block, pending);
                default -> {
                    // Other parents are weighed generically, and so are their operands.
                }
            }
        }

        private static void pushAll(List<BoundExpression> operands, Deque<BoundExpression> pending) {
            for (var operand : operands) {
                pending.push(operand);
            }
        }

        private static void pushValue(BoundExpression.BlockValue block, Deque<BoundExpression> pending) {
            var value = block.block().value();
            if (value != null) {
                pending.push(value);
            }
        }

        /// Returns the most bytes `expression` itself emits, or [#NOT_EXACT] for a kind weighed generically.
        private static int exactBytes(BoundExpression expression) {
            return switch (expression) {
                case BoundExpression.Literal literal -> literalBytes(literal);
                case BoundExpression.LocalRead _ -> LOCAL_ACCESS_BYTES;
                case BoundExpression.ModuleVariableRead _,
                        BoundExpression.GlobalVariableRead _,
                        BoundExpression.GlobalScalarRead _ -> CELL_READ_BYTES;
                case BoundExpression.RegisterRead _ -> REGISTER_READ_BYTES;
                case BoundExpression.Binary binary
                when ArithmeticEmitter.handles(binary.operator())
                        || binary.operator() == BoundBinaryOperator.BOOL_EAGER_AND -> OPERATOR_BYTES;
                case BoundExpression.Unary _, BoundExpression.Conversion _ -> OPERATOR_BYTES;
                case BoundExpression.Call _, BoundExpression.HostFunctionCall _ -> CALL_BYTES;
                case BoundExpression.BlockValue _ -> BLOCK_VALUE_BYTES;
                default -> NOT_EXACT;
            };
        }

        /// Returns the bytes the push of `literal` emits.
        private static int literalBytes(BoundExpression.Literal literal) {
            return switch (literal) {
                case BoundExpression.IntegerLiteral integer -> constantBytes(integer.value());
                case BoundExpression.FloatLiteral floatingPoint -> constantBytes(floatingPoint.value());
                case BoundExpression.BooleanLiteral _, BoundExpression.NullLiteral _ -> SMALL_CONSTANT_BYTES;
                case BoundExpression.StringLiteral _ -> CONSTANT_BYTES;
            };
        }

        /// Returns the bytes `CodeBuilder.loadConstant` emits for `value`.
        private static int constantBytes(int value) {
            return value >= SMALL_INT_MINIMUM && value <= SMALL_INT_MAXIMUM ? SMALL_CONSTANT_BYTES : CONSTANT_BYTES;
        }

        /// Returns the bytes `CodeBuilder.loadConstant` emits for `value`: `fconst_<n>` for positive zero, one and
        /// two.
        private static int constantBytes(float value) {
            var isSmall = Float.floatToRawIntBits(value) == 0 || value == 1.0f || value == 2.0f;
            return isSmall ? SMALL_CONSTANT_BYTES : CONSTANT_BYTES;
        }
    }
}
