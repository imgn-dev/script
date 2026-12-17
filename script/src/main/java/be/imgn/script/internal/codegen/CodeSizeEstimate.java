package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.LoopTarget;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;

/// An estimate of the code of lowered statements, never less than its real size (`docs/design/03-05-emitter.md`
/// 3.5, milestone 4 design 7.11), in two parts: the bytes of code known to hold no jump, and the bytes of the
/// rest.
///
/// **Exact weights.** The code that scalar expansion and collection lowering multiply is weighed by what it
/// emits at most. As statements: the store of a local declaration, assignment or whole-value assignment, a cell
/// write, a register write, an expression statement, a column write, the release of what a jump leaves (the
/// counted slots it really leaves: its loop's for a `break` or `continue`, the whole pool for a `return`), an
/// `if`, a lowered `while` or collection loop besides its body, and the jumps. As an operand of one of them or
/// of another of the following: a literal, a local read, a cell read, a register read, an arithmetic operator,
/// a comparison, the eager `&` of a compound equality, a conversion, a call of a script or host function, a
/// block value, a `print`, a call of a built-in that takes no array, a call of a runtime member or a collection
/// helper, an empty or a new storage, and a column read. Those parents emit nothing for an operand besides its
/// own code, so these weights hold no slack for them. A column read or write that loads a column its loop
/// hoisted is weighed so, its storage unloaded, as the innermost loop over that storage decides. Each is
/// measured on real classes (`ModuleSizeCheckTest`). A block statement emits nothing itself. The code that
/// holds jumps, a comparison's, the overflow handler of `$equals$n`, and that of the statements with jumps, is
/// counted with the rest.
///
/// **Local accesses.** In a method whose slots, as the code generator allocates them, all fit in a one-byte
/// index, a local access is at most two bytes; otherwise, or when the slots are not known, it is a `wide` one
/// of four.
///
/// **Generic weights.** Every other node, and any of the above as the operand of another parent, counts as
/// [#BYTES_PER_NODE] bytes, more than any node emits, plus the allowances of the nodes whose code depends on a
/// layout or a call; a parent such as an `if` value's arm, the array of a long interpolation or a call's
/// argument list emits some code per operand that its operands' slack covers. A lowered `match` is weighed by
/// its decision tree.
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

    /// The code a metered method adds at its entry and its last return (milestone 8 design 4.2): `enter` (the
    /// meter's linkage constant, two constants of at most three bytes each, `invokevirtual`) and a `leave`.
    static final int METERED_METHOD_BYTES = 12 + 9;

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
    /// a runtime helper (an `i32` division or remainder, an `i64` operation that traps, a concatenation, a
    /// conversion to `string`), at most three bytes.
    private static final int OPERATOR_BYTES = 3;

    /// A comparison besides its operands: at most an `fcmpl` or a call of `String.compareTo` (three bytes), the
    /// branch on it and the push of `0` or `1` on each path, joined by a `goto`, 11 bytes; an equality of strings,
    /// a call and a negation, emits five. Its code holds jumps.
    private static final int COMPARISON_BYTES = 11;

    /// The read of a module or global variable's cell, the module's own or one another module exports (milestone
    /// 6 design 6.6): its `ldc_w` and the `invokevirtual` of its getter, six bytes, and a `checkcast`
    /// ([#CHECKCAST_BYTES]) when its cell holds an `Object` that the variable's class narrows.
    private static final int CELL_READ_BYTES = 6;

    /// The read of a linkage entry used as it is, such as a host array's storage: its `ldc_w`, three bytes.
    private static final int LINKAGE_READ_BYTES = 3;

    /// The store of one scalar in a cell by a whole-value assignment: the cell's `ldc_w` before the source and the
    /// `invokevirtual` of its setter after it, six bytes.
    private static final int CELL_WRITE_BYTES = 6;

    /// The read of a return register (milestone 4 design 7.4): the registers' `ldc_w`, the index (at most three
    /// bytes), the accessor's `invokevirtual` and a `checkcast`, twelve bytes.
    private static final int REGISTER_READ_BYTES = 12;

    /// The write of a return register besides its value: the registers' `ldc_w`, the index and the accessor's
    /// `invokevirtual`, nine bytes.
    private static final int REGISTER_WRITE_BYTES = 9;

    /// The call of a script function of the module, an `invokestatic`, or of another module through its script
    /// call site or of a host function, an `invokedynamic` (milestone 6 design 6.6), besides its arguments: at
    /// most five bytes.
    private static final int CALL_BYTES = 5;

    /// The bytes of a call through a function value besides its operands (milestone 6 design 2.3): `dup`, the
    /// `invokevirtual` of `target()`, `swap` and the `invokevirtual` of `invokeExact`.
    private static final int VALUE_CALL_BYTES = 8;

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

    /// The load or the store of a local in a method of at most [#NARROW_LOCAL_SLOTS] slots: the instruction and
    /// a one-byte index, or a one-byte `aload_<n>` and the like.
    private static final int NARROW_LOCAL_ACCESS_BYTES = 2;

    /// The most local slots a method can have for every slot to fit in an instruction's one-byte index.
    private static final int NARROW_LOCAL_SLOTS = 256;

    /// An `iinc` of a local: `wide`, the instruction, a two-byte index and a two-byte increment.
    private static final int WIDE_INCREMENT_BYTES = 6;

    /// An `iinc` of a local with a one-byte index and a one-byte increment.
    private static final int NARROW_INCREMENT_BYTES = 3;

    /// An `invokestatic` or an `invokevirtual`.
    private static final int INVOKE_BYTES = 3;

    /// An array load or store, a `pop` or a `pop2`, an `athrow`, a value's `return`: one instruction of one
    /// byte.
    private static final int ONE_BYTE = 1;

    /// The mask of a tag read from a column: `sipush 255`, `iand`.
    private static final int TAG_MASK_BYTES = 4;

    /// A `checkcast`.
    private static final int CHECKCAST_BYTES = 3;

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

    /// The jump offset of one case in a `tableswitch`.
    private static final int SWITCH_CASE_BYTES = 4;

    /// What the resume method of a coroutine (milestone 10 design 4.3) emits before its `tableswitch`'s cases: the
    /// `aload` of the frame, the `invokevirtual` of `state()`, the `tableswitch` itself, its padding of at most 3
    /// bytes and its default, low and high, 12 bytes.
    private static final int STATE_SWITCH_BYTES = 1 + 3 + 1 + 3 + 12;

    /// The bytes a lowered `match` (milestone 4 design 7.7) emits for a `bool`, `null`, type, Java enum or `f32`
    /// test of its decision tree: at most two comparisons, each a load (four bytes with `wide`), a constant
    /// (three with `ldc_w`), for `f32` an `fcmpl` or an `fcmpg` (one), and a jump (three); an `f32` NaN test or a
    /// call of `Floats.identical` (three); a `null` or `bool` test; or a type or Java enum test, a load, an
    /// `instanceof` or a `getstatic` (three) and a jump (three): at most 22 bytes.
    private static final int TREE_TEST_BYTES = 24;

    /// The bytes of each bound an `i32` range test compares at: a load (four bytes with `wide`), the bound (three)
    /// and an `if_icmplt` or `if_icmpgt` (three).
    private static final int RANGE_BOUND_BYTES = 10;

    /// The bytes of each bound an `i64` range test compares at: a load (four bytes with `wide`), the bound (three),
    /// an `lcmp` (one) and an `iflt` or `ifgt` (three).
    private static final int LONG_RANGE_BOUND_BYTES = 11;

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

    /// A `leave` before a return, or a `charge` at the head of a heavy branch, in a metered method: the meter's
    /// linkage constant, a constant of at most three bytes, and `invokevirtual`.
    private static final int METER_CALL_BYTES = 9;

    /// What a store of a metered method adds where its value may count in the size (milestone 8 design VS2): the
    /// meter's
    /// linkage constant before a cell's setter, or the storage pushed again and an `invokestatic` in place of the
    /// array store, counted besides; taken for every such store.
    private static final int METERED_STORE_BYTES = 3;

    /// What a cell whose value may count in the size adds to a store of several scalars that checks its change
    /// of the VM's size once (milestone 8 design 9), besides the load of its source: the cell's
    /// linkage constant, its `get`, two calls of `Meter.referenceBytes`, `lsub` and `ladd`.
    private static final int WHOLE_STORE_CELL_BYTES = LINKAGE_READ_BYTES + 3 * INVOKE_BYTES + 2 * ONE_BYTE;

    /// What a loop adds in a metered method: the start of its chunks (`iconst_0`, `istore`, twice, 10 bytes) and
    /// the count at each iteration (`iinc`, `iload`, `ifge`, the meter's linkage constant, `iload`, a constant,
    /// `invokevirtual`, `dup`, `istore`, `iconst_1`, `isub`, `istore`, 37 bytes), every local access wide. A loop
    /// charged once before it starts adds less: the meter, its iterations (at most two loads and five arithmetic
    /// instructions), its weight and `invokevirtual`, 22 bytes.
    private static final int METERED_LOOP_BYTES = 10 + 37;

    /// Returns the estimate of the code of `statement`, in a method whose local slots are not known: every
    /// local access is taken as wide.
    static CodeSizeEstimate of(BoundStatement statement) {
        return of(statement, Long.MAX_VALUE);
    }

    /// Returns the estimate of the code of `statement`, in a method that uses at most `localSlots` local slots:
    /// when they all fit in a one-byte index, no local access is wide.
    static CodeSizeEstimate of(BoundStatement statement, long localSlots) {
        return of(statement, localSlots, false);
    }

    /// Returns the estimate of the code of `statement`, in a method whose local slots are not known, metered if
    /// `metered`: every local access is taken as wide.
    static CodeSizeEstimate of(BoundStatement statement, boolean metered) {
        return of(statement, Long.MAX_VALUE, metered);
    }

    /// Returns the estimate of the code of `statement`, in a method that uses at most `localSlots` local slots,
    /// metered if `metered` (milestone 8 design 4.2). In an unmetered method whose slots all fit in a one-byte
    /// index, no local access is wide; a metered method's every access is taken as wide, since its loops take slots
    /// that `localSlots` does not count.
    static CodeSizeEstimate of(BoundStatement statement, long localSlots, boolean metered) {
        var pool = CleanupHandlerEmitter.countedLocalsOf(statement).size();
        var weigher = new Weigher(!metered && localSlots <= NARROW_LOCAL_SLOTS, pool, metered);
        new BoundTreeWalker(weigher::weighStatement, weigher::weighExpression).walk(statement);
        var methodBytes = metered ? METERED_METHOD_BYTES : 0;
        return new CodeSizeEstimate(
                Math.toIntExact(weigher.jumpFreeBytes + weigher.poolBytes() + methodBytes),
                Math.toIntExact(weigher.otherBytes));
    }

    /// Returns the estimate of what the resume method of `function`, a lowered coroutine function, emits
    /// besides its statements and the suspensions they hold (milestone 10 design 4.3), metered if `metered`,
    /// with every local access wide: the `tableswitch` on its state and the case of state 0, the reload of
    /// each scalar parameter, the pool slots of its counted parameters, their release at each end of its body
    /// (the end and each `return`), with the push of [CoroutineFrame#FINISHED] that a `return` adds.
    static CodeSizeEstimate coroutineOf(BoundFunction function, boolean metered) {
        var parameters = function.parameters();
        var counted = 0L;
        for (var parameter : parameters) {
            if (parameter.type() instanceof CountedType) {
                counted++;
            }
        }
        var body = new BoundStatement.BlockStatement(function.body());
        var ends = 1L + returnsIn(body);
        var reload = LOCAL_ACCESS_BYTES + CONSTANT_BYTES + INVOKE_BYTES + CHECKCAST_BYTES + LOCAL_ACCESS_BYTES;
        var poolSlot = SMALL_CONSTANT_BYTES + 2 * LOCAL_ACCESS_BYTES + INVOKE_BYTES + ONE_BYTE;
        var release = LOCAL_ACCESS_BYTES + INVOKE_BYTES + LOCAL_ACCESS_BYTES;
        var finish = SMALL_CONSTANT_BYTES + ONE_BYTE + (metered ? METER_CALL_BYTES : 0);
        var jumpFree =
                parameters.size() * (long) reload + counted * poolSlot + ONE_BYTE + ends * (counted * release + finish);
        var other = STATE_SWITCH_BYTES + (long) SWITCH_CASE_BYTES * (1 + suspensionsIn(body));
        return new CodeSizeEstimate(Math.toIntExact(jumpFree), Math.toIntExact(other));
    }

    /// Returns the number of suspensions in `statement`, lowered.
    private static long suspensionsIn(BoundStatement statement) {
        var count = new long[1];
        walkStatements(statement, node -> {
            if (node instanceof BoundStatement.Suspend) {
                count[0]++;
            }
        });
        return count[0];
    }

    private static long returnsIn(BoundStatement statement) {
        var count = new long[1];
        walkStatements(statement, node -> {
            if (node instanceof BoundStatement.Return) {
                count[0]++;
            }
        });
        return count[0];
    }

    private static void walkStatements(BoundStatement statement, Consumer<BoundStatement> visitor) {
        new BoundTreeWalker(visitor, _ -> {}).walk(statement);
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
            default -> BYTES_PER_NODE;
        };
    }

    /// Returns whether `expression` calls a runtime member whose work grows with its strings, which a metered
    /// compile calls through its metered entry point (milestone 8 design 4.3): any operator on strings, and a call
    /// of a built-in whose member has one.
    private static boolean chargesStringWork(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Binary binary ->
                NullableType.nonNullBase(binary.left().type()) == BuiltinType.STRING;
            case BoundExpression.BuiltinCall call ->
                switch (call.function().compilation()) {
                    case BuiltinFunction.Helper(var member) ->
                        !CompilerRuntime.meteredTwin(member).equals(member);
                    case BuiltinFunction.ArrayHelper(var member) ->
                        !CompilerRuntime.meteredTwin(member).equals(member);
                    case BuiltinFunction.CompoundHelper(var member) ->
                        !CompilerRuntime.meteredTwin(member).equals(member);
                    default -> false;
                };
            default -> false;
        };
    }

    /// Returns how many comparisons of strings the decision tree of `match` emits: one per literal of a switch on
    /// strings, two per range test.
    private static long stringComparisons(BoundStatement.LoweredMatch match) {
        var comparisons = 0L;
        Deque<DecisionTree> pending = new ArrayDeque<>();
        pending.push(match.tree());
        while (!pending.isEmpty()) {
            var tree = pending.pop();
            if (tree instanceof DecisionTree.StringSwitch stringSwitch) {
                comparisons += stringSwitch.cases().size();
            } else if (tree instanceof DecisionTree.StringRangeTest) {
                comparisons += 2;
            }
            for (var child : tree.children()) {
                pending.push(child);
            }
        }
        return comparisons;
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
            case DecisionTree.LongRangeTest rangeTest -> LONG_RANGE_BOUND_BYTES * comparedBounds(rangeTest);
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

    private static int comparedBounds(DecisionTree.LongRangeTest rangeTest) {
        var lowIsCompared = rangeTest.low() != Long.MIN_VALUE;
        var highIsCompared = rangeTest.high() != Long.MAX_VALUE || !lowIsCompared;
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

    /// Adds up the weights of the nodes of a tree, visited by a [BoundTreeWalker] in prefix order: a node
    /// weighed exactly as an operand of its parent is weighed when its parent is, and skipped when the walker
    /// reaches it, as many times as it was weighed so.
    private static final class Weigher {

        /// The weight of a node whose code [#exactBytes(BoundExpression)] does not know.
        private static final int NOT_EXACT = -1;

        /// The bytes of the load or the store of a local: narrow when every slot of the method fits in a
        /// one-byte index, wide otherwise.
        private final int localBytes;

        /// The bytes of the `iinc` of a collection loop's index.
        private final int incrementBytes;

        /// The counted slots of the method's pool.
        private final int pool;

        /// Whether the method is metered.
        private final boolean metered;

        private long jumpFreeBytes;
        private long otherBytes;

        /// The operands weighed exactly with their parent that the walker has yet to reach, each counted once
        /// per time it was weighed: lowering may use one node in several places, and the emitter emits each.
        private final IdentityHashMap<BoundExpression, Integer> weighed = new IdentityHashMap<>();

        /// Whether each read or write of a column of a collection loop's storage in the loop's body loads the
        /// column the loop hoisted, recorded when the walker reaches the loop, before its body: so the
        /// innermost loop over a storage decides, as when the code is emitted. A read or write that is absent
        /// fetches its column. Only looked up, never iterated.
        private final IdentityHashMap<Object, Boolean> hoisted = new IdentityHashMap<>();

        /// The counted slots a `break` or `continue` of each loop releases, recorded when the walker reaches
        /// the loop, before its jumps. Only looked up, never iterated.
        private final IdentityHashMap<LoopTarget, Integer> releasedByJumps = new IdentityHashMap<>();

        Weigher(boolean narrowLocals, int pool, boolean metered) {
            this.metered = metered;
            this.localBytes = narrowLocals ? NARROW_LOCAL_ACCESS_BYTES : LOCAL_ACCESS_BYTES;
            this.incrementBytes = narrowLocals ? NARROW_INCREMENT_BYTES : WIDE_INCREMENT_BYTES;
            this.pool = pool;
        }

        /// Returns the bytes of the pool of counted slots (milestone 5 design 5.4 rule 6): the prologue that
        /// sets each to `null` (`aconst_null`, `astore`), and the cleanup handler that releases each (`aload`,
        /// `invokestatic`, `pop`) and rethrows.
        long poolBytes() {
            if (pool == 0) {
                return 0;
            }
            var perSlot = SMALL_CONSTANT_BYTES + localBytes + localBytes + INVOKE_BYTES + ONE_BYTE;
            return (long) pool * perSlot + ONE_BYTE;
        }

        void weighStatement(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.VariableDeclaration declaration -> {
                    jumpFreeBytes += localBytes;
                    weighOperand(declaration.initializer());
                }
                case BoundStatement.Assignment assignment -> {
                    jumpFreeBytes += localBytes;
                    weighOperand(assignment.value());
                }
                case BoundStatement.ScalarAssignment assignment -> weighScalarAssignment(assignment);
                case BoundStatement.RegisterWrite write -> {
                    jumpFreeBytes += REGISTER_WRITE_BYTES;
                    weighOperand(write.value());
                }
                case BoundStatement.ExpressionStatement expressionStatement -> {
                    // The `pop` or `pop2` of its value, if it has one.
                    jumpFreeBytes += ONE_BYTE;
                    weighOperand(expressionStatement.expression());
                }
                case BoundStatement.ColumnWrite write -> weighColumnWrite(write);
                case BoundStatement.BlockStatement _ -> {
                    // A block emits nothing itself: its slots and the scope of its locals are bookkeeping.
                }
                case BoundStatement.ExitCleanup cleanup -> weighExitCleanup(cleanup);
                case BoundStatement.If ifStatement -> weighIf(ifStatement);
                case BoundStatement.Looping looping -> weighLooping(looping);
                case BoundStatement.Jump jump -> weighJump(jump);
                default -> weighCellWriteOrOther(statement);
            }
        }

        /// Weighs the whole-value assignment of a module or global variable as its cell's `ldc_w` and setter around
        /// the value, a suspension as [#weighSuspend] does, and any other statement generically.
        private void weighCellWriteOrOther(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.Suspend suspend -> weighSuspend(suspend);
                case BoundStatement.ModuleVariableAssignment assignment -> {
                    jumpFreeBytes += cellWriteBytes();
                    weighOperand(assignment.value());
                }
                case BoundStatement.GlobalVariableAssignment assignment -> {
                    jumpFreeBytes += cellWriteBytes();
                    weighOperand(assignment.value());
                }
                case BoundStatement.LoweredMatch match
                when metered -> {
                    // The charge of each arm and of the block of a failed match, which only a heavy one emits, and
                    // the meter each comparison of a string takes (milestone 8 design 4.3).
                    otherBytes += genericBytes(match)
                            + (long) METER_CALL_BYTES * (match.arms().size() + 1)
                            + (long) LINKAGE_READ_BYTES * stringComparisons(match);
                }
                case BoundStatement.ModuleVariableDeclaration declaration
                when metered -> otherBytes += genericBytes(declaration) + METERED_STORE_BYTES;
                default -> otherBytes += genericBytes(statement);
            }
        }

        /// Returns the bytes of the store of one scalar in a cell, with the meter of a metered method.
        private int cellWriteBytes() {
            return metered ? CELL_WRITE_BYTES + METERED_STORE_BYTES : CELL_WRITE_BYTES;
        }

        private void weighScalarAssignment(BoundStatement.ScalarAssignment assignment) {
            var cells = 0;
            for (var target : assignment.targets()) {
                jumpFreeBytes += target instanceof ScalarPlace.LocalPlace ? localBytes : cellWriteBytes();
                cells += target instanceof ScalarPlace.LocalPlace ? 0 : 1;
            }
            if (metered && cells > 1) {
                // A store into cells whose values may count in the size checks its change of the VM's size once
                // (milestone 8
                // design 9): each source through a local of its own, and what each cell's old and new values count.
                jumpFreeBytes += 2L * localBytes * assignment.targets().size()
                        + (long) cells * (WHOLE_STORE_CELL_BYTES + localBytes)
                        + METER_CALL_BYTES;
            }
            assignment.sources().forEach(this::weighOperand);
        }

        /// Weighs the write of one scalar of an element: the column, hoisted or fetched by its accessor, the
        /// index and the value, then the array store.
        private void weighColumnWrite(BoundStatement.ColumnWrite write) {
            var isHoisted = hoisted.getOrDefault(write, false);
            jumpFreeBytes += columnBytes(write.column(), isHoisted) + ONE_BYTE;
            var pending = new ArrayDeque<BoundExpression>();
            pending.push(write.value());
            pending.push(write.index());
            pushStorage(write.storage(), isHoisted ? 0 : 1, pending);
            if (metered && write.column().kind() == ColumnKind.REFERENCE) {
                // The storage pushed again for `storeReference`; and, for a store of several scalars that checks
                // its change of the VM's size once (milestone 8 design 9), the write's operands once more, the call
                // of `referenceChange`, the sum and the meter's `change`.
                jumpFreeBytes += METERED_STORE_BYTES
                        + columnBytes(write.column(), isHoisted)
                        + INVOKE_BYTES
                        + ONE_BYTE
                        + METER_CALL_BYTES;
                pushStorage(write.storage(), 1, pending);
                pushStorage(write.storage(), isHoisted ? 1 : 2, pending);
                pending.push(write.value());
                pending.push(write.index());
            }
            weighOperands(pending);
        }

        /// Weighs what a jump releases (milestone 5 design 5.4 rule 4): each counted slot it leaves (`aload`,
        /// `invokestatic`, `astore`), those its loop declares for a `break` or a `continue` and the whole pool
        /// for a `return`, then the unwinding of the pin stack (its linkage constant, `iload`,
        /// `invokevirtual`), which it emits when an operation it leaves recorded a depth.
        private void weighExitCleanup(BoundStatement.ExitCleanup cleanup) {
            var target = cleanup.target();
            var released = target == null ? pool : releasedByJumps.getOrDefault(target, pool);
            var unwind = LINKAGE_READ_BYTES + localBytes + INVOKE_BYTES;
            jumpFreeBytes += (long) released * (localBytes + INVOKE_BYTES + localBytes) + unwind;
        }

        /// Weighs an `if` statement: each arm's condition, then its `ifeq` and the `goto` after its block.
        private void weighIf(BoundStatement.If ifStatement) {
            if (metered) {
                // The charge of each arm, which only a heavy one emits.
                var branches = ifStatement.arms().size() + (ifStatement.elseBlock() == null ? 0 : 1);
                otherBytes += (long) METER_CALL_BYTES * branches;
            }
            for (var arm : ifStatement.arms()) {
                otherBytes += JUMP_BYTES + JUMP_BYTES;
                if (arm.condition() instanceof BoundCondition.BooleanCondition condition) {
                    weighOperand(condition.head());
                }
            }
        }

        /// Weighs a suspension (milestone 10 design 4.3): its operand and the store of its seconds, the spill
        /// of each scalar of its live set (`aload` of the frame, the slot's constant, the load of the local,
        /// `invokevirtual`), the borrow checker's assertion if it makes one, the record of its wait (`aload`,
        /// the state's constant, the load of the seconds, `invokevirtual`), the `leave` of a metered method
        /// and the `ireturn`; then its reload block, apart from the chunks it starts again, which
        /// [#weighLooping] counts: the reload of each scalar (`aload`, the slot's constant, `invokevirtual`,
        /// `checkcast`, the store) and the `goto` back, with the case of the `tableswitch` that reaches it.
        /// A join first records its wait (`aload` of the frame, the state's constant, the load of the
        /// coroutine, the ownership flag, `invokevirtual`) and jumps past the suspension when it goes on
        /// at once.
        private void weighSuspend(BoundStatement.Suspend suspend) {
            var operand = suspend.operand();
            if (operand != null) {
                jumpFreeBytes += localBytes;
                weighOperand(operand);
            }
            var form = suspend.form();
            if (form == BoundStatement.WaitForm.HANDLE || form == BoundStatement.WaitForm.CALL) {
                jumpFreeBytes += localBytes + CONSTANT_BYTES + localBytes + ONE_BYTE + INVOKE_BYTES;
                otherBytes += JUMP_BYTES;
            }
            var scalars = 0L;
            for (var variable : suspend.liveSet()) {
                scalars += variable.scalars().size();
            }
            var spill = localBytes + CONSTANT_BYTES + localBytes + INVOKE_BYTES;
            var reload = localBytes + CONSTANT_BYTES + INVOKE_BYTES + CHECKCAST_BYTES + localBytes;
            jumpFreeBytes += scalars * (spill + reload);
            if (suspend.checksPins()) {
                jumpFreeBytes += localBytes + CONSTANT_BYTES + INVOKE_BYTES;
            }
            jumpFreeBytes += localBytes + CONSTANT_BYTES + localBytes + INVOKE_BYTES + ONE_BYTE;
            if (form == BoundStatement.WaitForm.TICKS) {
                // The i2l of an i32 count.
                jumpFreeBytes += ONE_BYTE;
            }
            if (metered) {
                jumpFreeBytes += METER_CALL_BYTES;
            }
            otherBytes += JUMP_BYTES + SWITCH_CASE_BYTES;
        }

        /// Weighs a loop besides its body, and records what its jumps release.
        private void weighLooping(BoundStatement.Looping looping) {
            if (metered) {
                otherBytes += METERED_LOOP_BYTES;
                // The restart of its chunks in the reload block of each suspension in its body: two `iconst_0`
                // and `istore`.
                jumpFreeBytes += 2L * (SMALL_CONSTANT_BYTES + localBytes) * suspensionsIn(looping);
            }
            releasedByJumps.put(
                    looping.target(),
                    CleanupHandlerEmitter.countedLocalsLeftBy(looping).size());
            switch (looping) {
                case BoundStatement.Loop loop -> {
                    // The `ifeq` after its condition, if it has one, and the `goto` back to it.
                    otherBytes += JUMP_BYTES + JUMP_BYTES;
                    var condition = loop.condition();
                    if (condition != null) {
                        weighOperand(condition);
                    }
                }
                case BoundStatement.CollectionLoop loop -> weighCollectionLoop(loop);
                default -> otherBytes += genericBytes(looping);
            }
        }

        /// Weighs what a collection loop (milestone 5 design 5.2) emits besides its body: the read of the
        /// length (`aload`, `invokevirtual`, `istore`), the start of the index (`iconst_0`, `istore`), the
        /// fetch of each column it hoists (`aload`, the column's number, `invokevirtual`, `astore`) and for a
        /// map of its `removed` array; then, with jumps, the test at its head (two `iload`s, `if_icmpge`), for
        /// a map the test that skips a removed entry (`aload`, `iload`, `baload`, `ifne`), and the increment
        /// and the jump back (`iinc`, `goto`). Records which column reads and writes of its body load the
        /// hoisted columns.
        private void weighCollectionLoop(BoundStatement.CollectionLoop loop) {
            // A loop that suspends hoists nothing, and reads at its head what the others read before it.
            var columns = CoroutineEmitter.suspends(loop.body())
                    ? List.<BoundExpression.ColumnAccess>of()
                    : CollectionLoopEmitter.hoistedColumns(loop);
            var fetch = localBytes + INVOKE_BYTES + localBytes;
            jumpFreeBytes += fetch + SMALL_CONSTANT_BYTES + localBytes;
            for (var column : columns) {
                jumpFreeBytes += fetch + constantBytes(column.number());
            }
            otherBytes += localBytes + localBytes + JUMP_BYTES + incrementBytes + JUMP_BYTES;
            if (loop.storage().type() instanceof MapType) {
                jumpFreeBytes += fetch;
                otherBytes += localBytes + localBytes + ONE_BYTE + JUMP_BYTES;
            }
            new BoundTreeWalker(
                            statement -> {
                                if (statement instanceof BoundStatement.ColumnWrite write) {
                                    recordHoisting(loop, columns, write, write.storage(), write.column());
                                }
                            },
                            expression -> {
                                if (expression instanceof BoundExpression.ColumnRead read) {
                                    recordHoisting(loop, columns, read, read.storage(), read.column());
                                }
                            })
                    .walk(new BoundStatement.BlockStatement(loop.body()));
        }

        /// Records whether `use`, a read or write of `column` of `storage`, loads a column `loop` hoists, if
        /// `storage` is the loop's.
        private void recordHoisting(
                BoundStatement.CollectionLoop loop,
                List<BoundExpression.ColumnAccess> columns,
                Object use,
                BoundExpression storage,
                BoundExpression.ColumnAccess column) {
            if (storage instanceof BoundExpression.LocalRead read && read.variable() == loop.storage()) {
                hoisted.put(use, columns.contains(column));
            }
        }

        private void weighJump(BoundStatement.Jump jump) {
            switch (jump) {
                case BoundStatement.Return returnStatement -> {
                    jumpFreeBytes += ONE_BYTE;
                    if (metered) {
                        jumpFreeBytes += METER_CALL_BYTES;
                    }
                    var value = returnStatement.value();
                    if (value != null) {
                        weighOperand(value);
                    }
                }
                case BoundStatement.Break _, BoundStatement.Continue _ -> otherBytes += JUMP_BYTES;
            }
        }

        void weighExpression(BoundExpression expression) {
            if (metered && chargesStringWork(expression)) {
                // The meter that the metered entry point of its runtime call takes (milestone 8 design 4.3).
                jumpFreeBytes += LINKAGE_READ_BYTES;
            }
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

        /// Weighs exactly each of `pending` whose kind's code is known, and its operands in turn, with a stack
        /// of its own rather than by recursion: the walker already recurses as deep as the tree.
        private void weighOperands(Deque<BoundExpression> pending) {
            while (!pending.isEmpty()) {
                var operand = pending.pop();
                var bytes = exactBytes(operand);
                if (bytes != NOT_EXACT) {
                    weighed.merge(operand, 1, Integer::sum);
                    jumpFreeBytes += bytes;
                    otherBytes += jumpBytes(operand);
                    pushOperands(operand, pending);
                }
            }
        }

        /// Returns whether `binary` is a comparison or the eager `&` of a compound equality, which emit nothing
        /// for their operands besides their own code.
        private static boolean isComparisonOrEagerAnd(BoundExpression.Binary binary) {
            return ComparisonEmitter.handles(binary.operator())
                    || binary.operator() == BoundBinaryOperator.BOOL_EAGER_AND;
        }

        /// Pushes the operands of `expression` if it emits no code for them but their own: an arithmetic
        /// operator, a conversion, a call of a script or host function, the value of a block value, or a
        /// lowered collection node. The storage of a column read is pushed as many times as it is emitted.
        private void pushOperands(BoundExpression expression, Deque<BoundExpression> pending) {
            switch (expression) {
                case BoundExpression.Binary binary
                when ArithmeticEmitter.handles(binary.operator()) || isComparisonOrEagerAnd(binary) -> {
                    pending.push(binary.right());
                    pending.push(binary.left());
                }
                case BoundExpression.Unary unary -> pending.push(unary.operand());
                case BoundExpression.Conversion conversion -> pending.push(conversion.operand());
                case BoundExpression.Invocation invocation -> pushArguments(invocation, pending);
                case BoundExpression.BlockValue block -> pushValue(block, pending);
                case BoundExpression.Lowered lowered -> pushLoweredOperands(lowered, pending);
                default -> {
                    // Other parents are weighed generically, and so are their operands.
                }
            }
        }

        /// Pushes the arguments of `invocation` if it is a call of a script or host function, a `print` or a
        /// call of a built-in that takes no array, and the callee and arguments of a call through a value.
        private static void pushArguments(BoundExpression.Invocation invocation, Deque<BoundExpression> pending) {
            switch (invocation) {
                case BoundExpression.Call call -> pushAll(call.arguments(), pending);
                case BoundExpression.HostFunctionCall call -> pushAll(call.arguments(), pending);
                case BoundExpression.SubscriptionCall call -> pending.push(call.operand());
                case BoundExpression.ValueCall call -> {
                    pushAll(call.arguments(), pending);
                    pending.push(call.callee());
                }
                case BoundExpression.Print print -> pending.push(print.argument());
                case BoundExpression.BuiltinCall call
                when !(call.function().compilation() instanceof BuiltinFunction.ArrayHelper) ->
                    pushAll(call.arguments(), pending);
                default -> {
                    // Its arguments are weighed generically.
                }
            }
        }

        /// Pushes the operands of `lowered` if it is a call of a runtime member or a collection helper, a new
        /// storage, a capture read or a column read, whose storage is pushed as many times as it is emitted.
        private void pushLoweredOperands(BoundExpression.Lowered lowered, Deque<BoundExpression> pending) {
            switch (lowered) {
                case BoundExpression.RuntimeCall call -> pushAll(call.operands(), pending);
                case BoundExpression.HelperCall call -> pushAll(call.operands(), pending);
                case BoundExpression.NewStorage storage -> pending.push(storage.length());
                case BoundExpression.CaptureRead read -> pending.push(read.value());
                case BoundExpression.ColumnRead read -> {
                    pending.push(read.index());
                    var fetches = hoisted.getOrDefault(read, false) ? 0 : 1;
                    pushStorage(read.storage(), fetches + (read.checksIndex() ? 1 : 0), pending);
                }
                default -> {
                    // Its operands, if any, are weighed generically.
                }
            }
        }

        /// Pushes `storage` `times` times; when it is emitted no time, the read of a hoisted column without an
        /// index check, it is weighed as emitting nothing, which only a local read can be.
        private void pushStorage(BoundExpression storage, int times, Deque<BoundExpression> pending) {
            if (times == 0) {
                weighed.merge(storage, 1, Integer::sum);
            }
            for (var time = 0; time < times; time++) {
                pending.push(storage);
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

        /// Returns the most bytes holding no jump that `expression` itself emits, or [#NOT_EXACT] for a kind
        /// weighed generically.
        private int exactBytes(BoundExpression expression) {
            return switch (expression) {
                case BoundExpression.Literal literal -> literalBytes(literal);
                case BoundExpression.LocalRead _ -> localBytes;
                case BoundExpression.ModuleVariableRead read -> cellReadBytes(read.type());
                case BoundExpression.GlobalVariableRead read -> cellReadBytes(read.type());
                case BoundExpression.HostArrayRead _ -> LINKAGE_READ_BYTES;
                case BoundExpression.Binary binary -> binaryBytes(binary);
                case BoundExpression.Unary _, BoundExpression.Conversion _ -> OPERATOR_BYTES;
                case BoundExpression.Invocation invocation -> invocationBytes(invocation);
                case BoundExpression.BlockValue _ -> BLOCK_VALUE_BYTES;
                case BoundExpression.Lowered lowered -> loweredBytes(lowered);
                default -> NOT_EXACT;
            };
        }

        /// Returns the bytes holding no jump that `binary` itself emits: an arithmetic operator's or the eager
        /// `&`'s, none for a comparison, whose code holds jumps; [#NOT_EXACT] for `&&` and `||`.
        private static int binaryBytes(BoundExpression.Binary binary) {
            if (ArithmeticEmitter.handles(binary.operator())
                    || binary.operator() == BoundBinaryOperator.BOOL_EAGER_AND) {
                return OPERATOR_BYTES;
            }
            return ComparisonEmitter.handles(binary.operator()) ? 0 : NOT_EXACT;
        }

        /// Returns the bytes `invocation` itself emits: a call of a script or host function or through a
        /// function value, a `print` (the VM's services, the conversion of its argument to text and the call)
        /// or a call of a built-in, a subscription or a cancellation; [#NOT_EXACT] for another kind.
        private static int invocationBytes(BoundExpression.Invocation invocation) {
            return switch (invocation) {
                case BoundExpression.Call _, BoundExpression.HostFunctionCall _ -> CALL_BYTES;
                case BoundExpression.ValueCall _ -> VALUE_CALL_BYTES;
                case BoundExpression.SubscriptionCall call -> subscriptionCallBytes(call);
                case BoundExpression.Print _ -> LINKAGE_READ_BYTES + INVOKE_BYTES + INVOKE_BYTES;
                case BoundExpression.BuiltinCall call -> builtinCallBytes(call);
                default -> NOT_EXACT;
            };
        }

        /// Returns the bytes a subscription (the installation's subscriber and the call) or a cancellation (the
        /// call) itself emits (milestone 6 design 9.3).
        private static int subscriptionCallBytes(BoundExpression.SubscriptionCall call) {
            var subscriber = call.member() == BoundExpression.SubscriptionMember.SUBSCRIBE ? LINKAGE_READ_BYTES : 0;
            return subscriber + INVOKE_BYTES;
        }

        /// Returns the bytes of the read of a cell holding a value of `type`, its `checkcast` included.
        private static int cellReadBytes(Type type) {
            return VariableEmitter.castClassOf(type) == null ? CELL_READ_BYTES : CELL_READ_BYTES + CHECKCAST_BYTES;
        }

        /// Returns the most bytes holding no jump that `lowered` itself emits, or [#NOT_EXACT] for a kind
        /// weighed generically.
        private int loweredBytes(BoundExpression.Lowered lowered) {
            return switch (lowered) {
                case BoundExpression.GlobalScalarRead read -> cellReadBytes(read.type());
                case BoundExpression.RegisterRead _ -> REGISTER_READ_BYTES;
                case BoundExpression.EmptyStorage _ -> LINKAGE_READ_BYTES;
                case BoundExpression.RuntimeCall call -> (call.onPinStack() ? LINKAGE_READ_BYTES : 0) + INVOKE_BYTES;
                case BoundExpression.HelperCall call -> helperCallBytes(call);
                case BoundExpression.NewStorage _ -> LINKAGE_READ_BYTES + INVOKE_BYTES;
                case BoundExpression.ColumnRead read -> columnReadBytes(read);
                case BoundExpression.NewFunctionValue value ->
                    (value.scoped() ? LINKAGE_READ_BYTES : 0) + LINKAGE_READ_BYTES + INVOKE_BYTES;
                case BoundExpression.CaptureRead read -> captureReadBytes(read);
                default -> NOT_EXACT;
            };
        }

        /// Returns the bytes holding jumps that `expression`, weighed exactly, emits: a comparison's, or the
        /// `goto` over the overflow handler of a call of `$equals$n`.
        private static int jumpBytes(BoundExpression expression) {
            return switch (expression) {
                case BoundExpression.Binary binary
                when ComparisonEmitter.handles(binary.operator()) -> COMPARISON_BYTES;
                case BoundExpression.HelperCall call
                when call.helper() == BoundExpression.CollectionHelper.EQUALS -> JUMP_BYTES;
                default -> 0;
            };
        }

        /// Returns the bytes of the call of a collection helper: its `invokestatic`, and for `$equals$n` the
        /// overflow handler besides its `goto`, an `invokestatic` and an `athrow`.
        private static int helperCallBytes(BoundExpression.HelperCall call) {
            var handler = call.helper() == BoundExpression.CollectionHelper.EQUALS ? INVOKE_BYTES + ONE_BYTE : 0;
            return INVOKE_BYTES + handler;
        }

        /// Returns the bytes of the call of a built-in besides its arguments: what the helper takes first, the
        /// registers or the generator, then its invoke instruction, or the instructions of one compiled inline,
        /// at most three; [#NOT_EXACT] for one taking a `String[]` of its arguments.
        private static int builtinCallBytes(BoundExpression.BuiltinCall call) {
            return switch (call.function().compilation()) {
                case BuiltinFunction.Helper _, BuiltinFunction.Inline _ -> INVOKE_BYTES;
                case BuiltinFunction.GeneratorMethod _, BuiltinFunction.CompoundHelper _ ->
                    LINKAGE_READ_BYTES + INVOKE_BYTES;
                case BuiltinFunction.ArrayHelper _ -> NOT_EXACT;
            };
        }

        /// Returns the bytes of a column read besides its operands: the column, the `invokevirtual` of the
        /// index check if it has one, the array load, then a tag's mask or a reference's `checkcast`.
        private int columnReadBytes(BoundExpression.ColumnRead read) {
            var check = read.checksIndex() ? INVOKE_BYTES : 0;
            var conversion = switch (read.column().kind()) {
                case TAG -> TAG_MASK_BYTES;
                case REFERENCE -> CHECKCAST_BYTES;
                case BOOL, INT, FLOAT, LONG -> 0;
            };
            return columnBytes(read.column(), hoisted.getOrDefault(read, false)) + check + ONE_BYTE + conversion;
        }

        /// Returns the bytes of the read of a capture of a function value besides the value: its number, the
        /// accessor's `invokevirtual`, and a reference's `checkcast` (milestone 6 design 2.1).
        private static int captureReadBytes(BoundExpression.CaptureRead read) {
            var conversion = read.kind() == ScalarKind.REFERENCE ? CHECKCAST_BYTES : 0;
            return constantBytes(read.capture()) + INVOKE_BYTES + conversion;
        }

        /// Returns the bytes of the push of `column` besides its storage: the load of the hoisted column, or
        /// its number and the accessor's `invokevirtual`.
        private int columnBytes(BoundExpression.ColumnAccess column, boolean isHoisted) {
            return isHoisted ? localBytes : constantBytes(column.number()) + INVOKE_BYTES;
        }

        /// Returns the bytes the push of `literal` emits.
        private static int literalBytes(BoundExpression.Literal literal) {
            return switch (literal) {
                case BoundExpression.IntegerLiteral integer -> constantBytes(integer.value());
                case BoundExpression.FloatLiteral floatingPoint -> constantBytes(floatingPoint.value());
                case BoundExpression.LongLiteral integer -> constantBytes(integer.value());
                case BoundExpression.BooleanLiteral _, BoundExpression.NullLiteral _ -> SMALL_CONSTANT_BYTES;
                case BoundExpression.StringLiteral _ -> CONSTANT_BYTES;
                case BoundExpression.FunctionConstant _ -> LINKAGE_READ_BYTES;
            };
        }

        /// Returns the bytes `CodeBuilder.loadConstant` emits for `value`.
        private static int constantBytes(int value) {
            return value >= SMALL_INT_MINIMUM && value <= SMALL_INT_MAXIMUM ? SMALL_CONSTANT_BYTES : CONSTANT_BYTES;
        }

        /// Returns the bytes `CodeBuilder.loadConstant` emits for `value`: `lconst_<n>` for zero and one, an `ldc2_w`
        /// otherwise.
        private static int constantBytes(long value) {
            return value == 0L || value == 1L ? SMALL_CONSTANT_BYTES : CONSTANT_BYTES;
        }

        /// Returns the bytes `CodeBuilder.loadConstant` emits for `value`: `fconst_<n>` for positive zero, one
        /// and two.
        private static int constantBytes(float value) {
            var isSmall = Float.floatToRawIntBits(value) == 0 || value == 1.0f || value == 2.0f;
            return isSmall ? SMALL_CONSTANT_BYTES : CONSTANT_BYTES;
        }
    }
}
