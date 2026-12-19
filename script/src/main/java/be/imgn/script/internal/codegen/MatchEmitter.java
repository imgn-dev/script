package be.imgn.script.internal.codegen;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.BindingSource;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.patterns.Occurrence;
import be.imgn.script.internal.patterns.Occurrences;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement.LoweredMatch;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.LocalVariable;
import java.lang.classfile.Label;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Emits a lowered `match` or `if let` (milestone 4 design 7.7): the code of its decision tree, then each arm's body
/// once, at its label, then the block of a failed match.
///
/// The tree tests the scrutinee's locals: a tag switch is a `tableswitch` over the tags present, without default path
/// when they are every tag (the last case is the default); a switch on `i32` literals a `tableswitch` or a
/// `lookupswitch`, chosen by javac's cost rule; a range test compares at the bounds the binary search left open; a
/// `bool` test is an `ifeq`, a `null` test an `ifnonnull`, a type test an `instanceof` and a Java enum test an
/// `if_acmpne` against the constant's static field; [ValueTestEmitter] emits the `f32` and `string` tests. Each
/// leaf stores its arm's bindings (the same locals on every path to the arm, so the stack map frames agree at its
/// label) and jumps to the arm. So no path of the code is dead and none can fail: there is no default that traps.
///
/// A guard is emitted once per arm. When a single leaf reaches it, it is emitted at that leaf, going on with the
/// leaf's `otherwise` when it is `false`. When several leaves reach it, each stores its index in a hidden local and
/// jumps to the guard, emitted at the first of them, after which a `tableswitch` on the index goes on with that
/// leaf's `otherwise`; so a guard's code, which may be large, is never repeated. A guard that cannot complete
/// normally ends its leaves: the rows after it are never tried, and the lowering left out what only they reach.
///
/// A tree may be as deep as its scrutinee has positions, so its nodes are emitted from a stack of pending subtrees,
/// each but the first behind the label its test jumps to, rather than by recursion.
final class MatchEmitter {

    /// javac's estimate of the bytes of a `tableswitch` besides its entries (`Gen.visitSwitch`).
    private static final long TABLE_SWITCH_SPACE = 4;

    /// javac's estimate of the bytes of a `lookupswitch` besides its pairs.
    private static final long LOOKUP_SWITCH_SPACE = 3;

    /// javac's estimate of the time of a `tableswitch`, whatever its size.
    private static final long TABLE_SWITCH_TIME = 3;

    /// javac's weight of time against space in its choice of switch.
    private static final long TIME_WEIGHT = 3;

    /// The words of a `lookupswitch` pair.
    private static final long LOOKUP_PAIR_SPACE = 2;

    /// The name of the hidden local that holds the index of the leaf that jumped to a shared guard.
    private static final String CONTINUATION_NAME = "continuation";

    private final EmissionContext context;
    private final ExpressionEmitter expressions;
    private final ControlFlowEmitter controlFlow;

    MatchEmitter(EmissionContext context, ExpressionEmitter expressions, ControlFlowEmitter controlFlow) {
        this.context = context;
        this.expressions = expressions;
        this.controlFlow = controlFlow;
    }

    /// Emits `match`, whose scrutinee is already in its locals: the bindings of every arm are declared first, in a
    /// block of their own, so that every leaf of an arm stores into the same slots.
    void emit(LoweredMatch match) {
        var slots = context.slots();
        slots.enterBlock();
        for (var arm : match.arms()) {
            for (var binding : arm.bindings()) {
                for (var scalar : binding.scalars()) {
                    slots.declare(scalar);
                }
            }
        }
        var emission = new Emission(match, context.descriptors().layouts());
        emission.emitTree();
        emission.emitBlocks();
        slots.exitBlock();
    }

    /// Returns how many leaves the paths of the tree of `match` reach for each arm with a guard, by the rule the
    /// lowering follows: the rows after a guard that cannot complete normally are never tried.
    private static int[] guardLeafCounts(LoweredMatch match) {
        var counts = new int[match.arms().size()];
        Deque<DecisionTree> pending = new ArrayDeque<>();
        pending.push(match.tree());
        while (!pending.isEmpty()) {
            var tree = pending.pop();
            if (tree instanceof DecisionTree.GuardLeaf leaf) {
                counts[leaf.arm()]++;
                if (!ExpressionCompletion.completesNormally(
                        requireNonNull(match.arms().get(leaf.arm()).guard()))) {
                    continue;
                }
            }
            for (var child : tree.children()) {
                pending.push(child);
            }
        }
        return counts;
    }

    /// Returns the descriptor of the class `declaredClass` declares.
    private static ClassDesc describe(DeclaredClass declaredClass) {
        return declaredClass.javaClass().describeConstable().orElseThrow();
    }

    /// Returns whether javac would compile a switch over `count` keys from `low` to `high` as a `tableswitch`
    /// rather than a `lookupswitch` (`Gen.visitSwitch`).
    static boolean prefersTableSwitch(int low, int high, int count) {
        var tableCost = TABLE_SWITCH_SPACE + ((long) high - low + 1) + TIME_WEIGHT * TABLE_SWITCH_TIME;
        var lookupCost = LOOKUP_SWITCH_SPACE + LOOKUP_PAIR_SPACE * count + TIME_WEIGHT * count;
        return tableCost <= lookupCost;
    }

    /// The emission of one lowered match: the labels of its arms and blocks, and the subtrees still to emit.
    private final class Emission {

        private final LoweredMatch match;
        private final Layouts layouts;
        private final Deque<PendingTree> pending = new ArrayDeque<>();
        private final @Nullable Label[] armLabels;
        private final Label end;
        private @Nullable Label failLabel;
        private boolean endIsUsed;

        /// For each arm whose guard several leaves reach, how the leaves share it; `null` for the other arms.
        private final @Nullable SharedGuard[] sharedGuards;

        Emission(LoweredMatch match, Layouts layouts) {
            this.match = match;
            this.layouts = layouts;
            this.armLabels = new Label[match.arms().size()];
            this.end = context.code().newLabel();
            this.sharedGuards = sharedGuardsOf(match);
        }

        void emitTree() {
            pending.push(new PendingTree(null, match.tree()));
            while (!pending.isEmpty()) {
                var next = pending.pop();
                var label = next.label();
                if (label != null) {
                    context.code().labelBinding(label);
                }
                emitNode(next.tree());
            }
        }

        private void emitNode(DecisionTree tree) {
            switch (tree) {
                case DecisionTree.Leaf leaf -> {
                    storeBindings(leaf.arm(), leaf.bindings());
                    context.code().goto_(armLabel(leaf.arm()));
                }
                case DecisionTree.GuardLeaf leaf -> emitGuardLeaf(leaf);
                case DecisionTree.Fail _ -> context.code().goto_(failTarget());
                default -> emitTest(tree);
            }
        }

        private void emitTest(DecisionTree tree) {
            switch (tree) {
                case DecisionTree.TagSwitch tagSwitch -> emitTagSwitch(tagSwitch);
                case DecisionTree.IntSwitch intSwitch -> emitIntSwitch(intSwitch);
                case DecisionTree.IntRangeTest rangeTest -> emitRangeTest(rangeTest);
                case DecisionTree.LongRangeTest rangeTest -> emitLongRangeTest(rangeTest);
                case DecisionTree.BoolTest boolTest -> emitBoolTest(boolTest);
                case DecisionTree.NullTest nullTest -> emitNullTest(nullTest);
                case DecisionTree.TypeTest typeTest -> emitTypeTest(typeTest);
                case DecisionTree.EnumTest enumTest -> emitEnumTest(enumTest);
                default -> emitFloatOrStringTest(tree);
            }
        }

        private void emitFloatOrStringTest(DecisionTree tree) {
            switch (tree) {
                case DecisionTree.FloatTest floatTest -> emitFloatTest(floatTest);
                case DecisionTree.StringSwitch stringSwitch -> emitStringSwitch(stringSwitch);
                case DecisionTree.StringRangeTest rangeTest -> emitStringRangeTest(rangeTest);
                default -> throw new IllegalStateException("not a test: " + tree.getClass());
            }
        }

        private void emitFloatTest(DecisionTree.FloatTest floatTest) {
            var no = context.code().newLabel();
            ValueTestEmitter.emitFloatCheck(context.code(), slotAt(floatTest.occurrence()), floatTest.check(), no);
            branch(floatTest.yes(), no, floatTest.no());
        }

        /// A switch on the content of a string, whose `otherwise`, where the column's ranges are still to be
        /// tested, follows its code.
        private void emitStringSwitch(DecisionTree.StringSwitch stringSwitch) {
            var code = context.code();
            var otherwise = code.newLabel();
            var trees = new ArrayList<PendingTree>();
            trees.add(new PendingTree(otherwise, stringSwitch.otherwise()));
            var caseLabels = new ArrayList<Label>();
            for (var caseTree : stringSwitch.cases().values()) {
                var label = code.newLabel();
                caseLabels.add(label);
                trees.add(new PendingTree(label, caseTree));
            }
            var literals = List.copyOf(stringSwitch.cases().keySet());
            ValueTestEmitter.emitStringSwitch(
                    code, slotAt(stringSwitch.occurrence()), literals, caseLabels, otherwise, meter());
            scheduleInOrder(trees);
        }

        /// Returns the unit's linkage list in a metered compile, which holds the meter; `null` in an unmetered one.
        private @Nullable LinkageTable meter() {
            return context.metering() == null ? null : context.linkage();
        }

        private void emitStringRangeTest(DecisionTree.StringRangeTest rangeTest) {
            var outside = context.code().newLabel();
            ValueTestEmitter.emitStringRange(
                    context.code(),
                    slotAt(rangeTest.occurrence()),
                    rangeTest.low(),
                    rangeTest.high(),
                    rangeTest.inclusive(),
                    outside,
                    meter());
            branch(rangeTest.inside(), outside, rangeTest.outside());
        }

        private void emitBoolTest(DecisionTree.BoolTest boolTest) {
            var whenFalse = context.code().newLabel();
            load(valueAt(boolTest.occurrence()));
            context.code().ifeq(whenFalse);
            branch(boolTest.whenTrue(), whenFalse, boolTest.whenFalse());
        }

        private void emitNullTest(DecisionTree.NullTest nullTest) {
            var notNull = context.code().newLabel();
            load(valueAt(nullTest.occurrence()));
            context.code().ifnonnull(notNull);
            branch(nullTest.whenNull(), notNull, nullTest.otherwise());
        }

        /// An `instanceof` of the tested class, or the type test of a host member for a class opened through a
        /// lookup ([HostMemberEmitter]); the bindings of the *yes* path cast the value to it as
        /// they store it. A type pattern that the cells still possible settle has no test of its own: the
        /// builder left none.
        private void emitTypeTest(DecisionTree.TypeTest typeTest) {
            var code = context.code();
            var no = code.newLabel();
            load(valueAt(typeTest.occurrence()));
            var testedClass = typeTest.type().javaClass();
            if (HostLookups.needsLookup(testedClass)) {
                HostMemberEmitter.testType(code, testedClass);
            } else {
                code.instanceOf(describe(typeTest.type()));
            }
            // Stack: whether the value is an instance of the class.
            code.ifeq(no);
            branch(typeTest.yes(), no, typeTest.no());
        }

        /// A comparison by identity with the enum constant, read from its static field, through its handle for an
        /// enum opened through a lookup: a declared enum's constants are its only instances, so identity is
        /// equality.
        private void emitEnumTest(DecisionTree.EnumTest enumTest) {
            var code = context.code();
            var other = code.newLabel();
            var enumClass = enumTest.enumClass().javaClass();
            load(valueAt(enumTest.occurrence()));
            if (HostLookups.needsLookup(enumClass)) {
                HostMemberEmitter.readStatic(code, enumClass, enumTest.constant(), enumClass);
            } else {
                var enumDescriptor = describe(enumTest.enumClass());
                code.getstatic(enumDescriptor, enumTest.constant(), enumDescriptor);
            }
            // Stack: value, constant.
            code.if_acmpne(other);
            branch(enumTest.yes(), other, enumTest.no());
        }

        /// Schedules `first`, emitted right after the test, then `second`, emitted at `secondLabel`.
        private void branch(DecisionTree first, Label secondLabel, DecisionTree second) {
            pending.push(new PendingTree(secondLabel, second));
            pending.push(new PendingTree(null, first));
        }

        /// A `tableswitch` on the tag over the tags of the cases, the last case being the default when the cases
        /// list every tag; a case alone, which then covers every value, needs no test.
        private void emitTagSwitch(DecisionTree.TagSwitch tagSwitch) {
            var cases = tagSwitch.cases();
            var otherwise = tagSwitch.otherwise();
            var tested = otherwise == null ? cases.subList(0, cases.size() - 1) : cases;
            var defaultTree = otherwise == null ? cases.getLast().tree() : otherwise;
            if (tested.isEmpty()) {
                pending.push(new PendingTree(null, defaultTree));
                return;
            }
            var code = context.code();
            var defaultLabel = code.newLabel();
            var switchCases = new ArrayList<SwitchCase>();
            var trees = new ArrayList<PendingTree>();
            for (var tagCase : tested) {
                var label = code.newLabel();
                switchCases.add(SwitchCase.of(tagCase.tag(), label));
                trees.add(new PendingTree(label, tagCase.tree()));
            }
            trees.add(new PendingTree(defaultLabel, defaultTree));
            // The tag is the first scalar of a sum value's layout.
            load(scalarsAt(tagSwitch.occurrence()).getFirst());
            // Stack: tag, which the switch consumes.
            code.tableswitch(tested.getFirst().tag(), tested.getLast().tag(), defaultLabel, switchCases);
            scheduleInOrder(trees);
        }

        /// A `tableswitch` or a `lookupswitch` on the literals of the cases, chosen as javac chooses.
        private void emitIntSwitch(DecisionTree.IntSwitch intSwitch) {
            var cases = intSwitch.cases();
            if (cases.isEmpty()) {
                pending.push(new PendingTree(null, intSwitch.otherwise()));
                return;
            }
            var code = context.code();
            var defaultLabel = code.newLabel();
            var switchCases = new ArrayList<SwitchCase>();
            var trees = new ArrayList<PendingTree>();
            for (var entry : cases.entrySet()) {
                var label = code.newLabel();
                switchCases.add(SwitchCase.of(entry.getKey(), label));
                trees.add(new PendingTree(label, entry.getValue()));
            }
            trees.add(new PendingTree(defaultLabel, intSwitch.otherwise()));
            load(valueAt(intSwitch.occurrence()));
            // Stack: the value, which the switch consumes.
            int low = cases.firstKey();
            int high = cases.lastKey();
            if (prefersTableSwitch(low, high, cases.size())) {
                code.tableswitch(low, high, defaultLabel, switchCases);
            } else {
                code.lookupswitch(defaultLabel, switchCases);
            }
            scheduleInOrder(trees);
        }

        /// Tests that the value lies from `low` to `high`, comparing only at the bounds that are not the limits of
        /// `i32`. When both are, the upper one is still compared, so that both branches stay reachable, as the
        /// lowering counts them.
        private void emitRangeTest(DecisionTree.IntRangeTest rangeTest) {
            var code = context.code();
            var value = valueAt(rangeTest.occurrence());
            var outside = code.newLabel();
            var low = rangeTest.low();
            var high = rangeTest.high();
            var lowIsCompared = low != Integer.MIN_VALUE;
            if (lowIsCompared) {
                load(value);
                code.loadConstant(low);
                // Stack: value, low.
                code.if_icmplt(outside);
            }
            if (high != Integer.MAX_VALUE || !lowIsCompared) {
                load(value);
                code.loadConstant(high);
                // Stack: value, high.
                code.if_icmpgt(outside);
            }
            branch(rangeTest.inside(), outside, rangeTest.outside());
        }

        /// A test that the `i64` lies in a range, a literal being a range of one value: `lcmp` against each bound that
        /// is not the type's extreme, or against the one bound of `i64.min..=i64.max`.
        private void emitLongRangeTest(DecisionTree.LongRangeTest rangeTest) {
            var code = context.code();
            var value = valueAt(rangeTest.occurrence());
            var outside = code.newLabel();
            var low = rangeTest.low();
            var high = rangeTest.high();
            var lowIsCompared = low != Long.MIN_VALUE;
            if (lowIsCompared) {
                load(value);
                code.loadConstant(low);
                // Stack: value, low -> their order.
                code.lcmp();
                code.iflt(outside);
            }
            if (high != Long.MAX_VALUE || !lowIsCompared) {
                load(value);
                code.loadConstant(high);
                // Stack: value, high -> their order.
                code.lcmp();
                code.ifgt(outside);
            }
            branch(rangeTest.inside(), outside, rangeTest.outside());
        }

        /// A leaf whose arm has a guard: the bindings, then the guard, here or shared with the arm's other leaves.
        private void emitGuardLeaf(DecisionTree.GuardLeaf leaf) {
            var arm = leaf.arm();
            storeBindings(arm, leaf.bindings());
            var guard = requireNonNull(match.arms().get(arm).guard());
            var shared = sharedGuards[arm];
            if (shared == null) {
                emitGuard(guard, arm);
                if (ExpressionCompletion.completesNormally(guard)) {
                    pending.push(new PendingTree(null, leaf.otherwise()));
                }
                return;
            }
            var code = context.code();
            var index = shared.nextLeaf();
            code.loadConstant(index);
            code.istore(context.slots().slotOf(shared.continuation()));
            if (index > 0) {
                code.goto_(shared.guardLabel());
            } else {
                code.labelBinding(shared.guardLabel());
                emitGuard(guard, arm);
                emitContinuationSwitch(guard, shared);
            }
            if (ExpressionCompletion.completesNormally(guard)) {
                pending.push(new PendingTree(shared.continuations().get(index), leaf.otherwise()));
            }
        }

        /// Evaluates `guard` and, when it can complete normally, jumps to the arm when it is `true`; when it is
        /// `false`, the counted bindings of the arm are released before the next row (milestone 5 design 1.7).
        private void emitGuard(BoundExpression guard, int arm) {
            context.markLine(guard.span());
            expressions.emit(guard);
            if (ExpressionCompletion.completesNormally(guard)) {
                // Stack: the guard's value.
                context.code().ifne(armLabel(arm));
                releaseBindings(arm);
            }
        }

        /// Releases each counted binding scalar of arm `arm`, which a failed guard leaves unused.
        private void releaseBindings(int arm) {
            var code = context.code();
            for (var binding : match.arms().get(arm).bindings()) {
                for (var scalar : binding.scalars()) {
                    if (scalar.isCounted()) {
                        var slot = context.slots().slotOf(scalar);
                        code.aload(slot);
                        RuntimeReferences.invokeStatic(
                                code,
                                CollectionEmitter.onStorage(CompilerRuntime.COLUMN_STORAGE_RELEASE, scalar.type()));
                        code.astore(slot);
                    }
                }
            }
        }

        /// After a shared guard that is `false`, goes on with the `otherwise` of the leaf whose index is stored.
        private void emitContinuationSwitch(BoundExpression guard, SharedGuard shared) {
            if (!ExpressionCompletion.completesNormally(guard)) {
                return;
            }
            var continuations = shared.continuations();
            var last = continuations.size() - 1;
            var switchCases = new ArrayList<SwitchCase>();
            for (var index = 0; index < last; index++) {
                switchCases.add(SwitchCase.of(index, continuations.get(index)));
            }
            var code = context.code();
            code.iload(context.slots().slotOf(shared.continuation()));
            // Stack: the index of the leaf, which the switch consumes; the last leaf is the default.
            code.tableswitch(0, last - 1, continuations.get(last), switchCases);
        }

        /// Stores the bindings of arm `arm` from the scrutinee's locals that `sources` name, cast to the class
        /// a type test established; a counted binding retains what it binds (milestone 5 design 1.7).
        private void storeBindings(int arm, List<BindingSource> sources) {
            var code = context.code();
            var matchArm = match.arms().get(arm);
            for (var source : sources) {
                var targets = matchArm.scalarsOf(source.local());
                var values = scalarsAt(source.occurrence());
                for (var index = 0; index < targets.size(); index++) {
                    var target = targets.get(index);
                    load(values.get(index));
                    if (source.cast() != null) {
                        code.checkcast(JvmTypes.descriptorOf(target.type()));
                    }
                    if (target.isCounted()) {
                        RuntimeReferences.invokeStatic(
                                code,
                                CollectionEmitter.onStorage(CompilerRuntime.COLUMN_STORAGE_RETAIN, target.type()));
                    }
                    code.storeLocal(
                            JvmTypes.typeKindOf(target.type()), context.slots().slotOf(target));
                }
            }
        }

        /// Emits the body of each arm a leaf jumped to, in arm order, then the block of a failed match; each that
        /// completes normally jumps to the end, but the last, which falls through to it.
        void emitBlocks() {
            var code = context.code();
            var blocks = new ArrayList<TargetBlock>();
            for (var arm = 0; arm < armLabels.length; arm++) {
                var label = armLabels[arm];
                if (label != null) {
                    blocks.add(new TargetBlock(
                            label, requireNonNull(match.arms().get(arm).body()), arm));
                }
            }
            var otherwise = match.otherwise();
            if (failLabel != null && otherwise != null) {
                blocks.add(new TargetBlock(failLabel, otherwise, -1));
            }
            for (var index = 0; index < blocks.size(); index++) {
                var target = blocks.get(index);
                code.labelBinding(target.label());
                emitTargetBlock(target);
                if (target.block().completesNormally()) {
                    endIsUsed = true;
                    if (index < blocks.size() - 1) {
                        code.goto_(end);
                    }
                }
            }
            if (endIsUsed) {
                code.labelBinding(end);
            }
        }

        /// Emits an arm's body, in whose block its bindings are in scope, or the block of a failed match.
        private void emitTargetBlock(TargetBlock target) {
            if (target.arm() < 0) {
                context.chargeBranch(target.block());
                controlFlow.emitBlock(target.block());
                return;
            }
            var slots = context.slots();
            slots.enterBlock();
            for (var binding : match.arms().get(target.arm()).bindings()) {
                for (var scalar : binding.scalars()) {
                    slots.startScope(scalar);
                }
            }
            context.chargeBranch(target.block());
            controlFlow.emitBlock(target.block());
            slots.exitBlock();
        }

        private Label armLabel(int arm) {
            var label = armLabels[arm];
            if (label == null) {
                label = context.code().newLabel();
                armLabels[arm] = label;
            }
            return label;
        }

        /// Returns where a failed match goes: the block of a failed match, or the end when there is none.
        private Label failTarget() {
            if (match.otherwise() == null) {
                endIsUsed = true;
                return end;
            }
            if (failLabel == null) {
                failLabel = context.code().newLabel();
            }
            return failLabel;
        }

        /// Schedules `trees` to be emitted in their order.
        private void scheduleInOrder(List<PendingTree> trees) {
            for (var tree : trees.reversed()) {
                pending.push(tree);
            }
        }

        /// Returns the local of the scalar value at `occurrence`.
        private LocalVariable valueAt(Occurrence occurrence) {
            return scalarsAt(occurrence).getFirst();
        }

        /// Returns the locals of the scalars of the value at `occurrence`, in the order of its layout.
        private List<LocalVariable> scalarsAt(Occurrence occurrence) {
            var scrutinee = match.scrutinee();
            if (!Layouts.isCompound(match.scrutineeType())) {
                return scrutinee;
            }
            var locals = new ArrayList<LocalVariable>();
            for (var index : Occurrences.scalars(layouts, match.scrutineeType(), occurrence)) {
                locals.add(scrutinee.get(index));
            }
            return locals;
        }

        /// Returns the local slot of the scalar value at `occurrence`.
        private int slotAt(Occurrence occurrence) {
            return context.slots().slotOf(valueAt(occurrence));
        }

        private void load(LocalVariable local) {
            context.code()
                    .loadLocal(
                            JvmTypes.typeKindOf(local.type()), context.slots().slotOf(local));
        }

        /// Returns, for each arm whose guard several leaves reach, its shared guard; declares their hidden locals.
        private @Nullable SharedGuard[] sharedGuardsOf(LoweredMatch match) {
            var leafCounts = guardLeafCounts(match);
            var shared = new SharedGuard[leafCounts.length];
            for (var arm = 0; arm < leafCounts.length; arm++) {
                if (leafCounts[arm] > 1) {
                    shared[arm] = newSharedGuard(leafCounts[arm]);
                }
            }
            return shared;
        }

        private SharedGuard newSharedGuard(int leafCount) {
            var code = context.code();
            var continuation =
                    new LocalVariable(CONTINUATION_NAME, BuiltinType.I32, LocalVariable.LocalKind.HIDDEN, match.span());
            context.slots().declare(continuation);
            var continuations = new ArrayList<Label>();
            for (var index = 0; index < leafCount; index++) {
                continuations.add(code.newLabel());
            }
            return new SharedGuard(code.newLabel(), continuation, continuations);
        }
    }

    /// A subtree still to emit, at `label` if a test jumps to it.
    private record PendingTree(@Nullable Label label, DecisionTree tree) {}

    /// A block emitted after the tree: the body of arm `arm`, or, when `arm` is negative, that of a failed match.
    private record TargetBlock(Label label, BoundBlock block, int arm) {}

    /// The guard of an arm that several leaves reach, emitted once at its label: each leaf stores its index in the
    /// continuation local, and the label of each leaf's `otherwise` follows the guard when it is `false`.
    private static final class SharedGuard {

        private final Label guardLabel;
        private final LocalVariable continuation;
        private final List<Label> continuations;
        private int leavesSoFar;

        SharedGuard(Label guardLabel, LocalVariable continuation, List<Label> continuations) {
            this.guardLabel = guardLabel;
            this.continuation = continuation;
            this.continuations = List.copyOf(continuations);
        }

        Label guardLabel() {
            return guardLabel;
        }

        LocalVariable continuation() {
            return continuation;
        }

        List<Label> continuations() {
            return continuations;
        }

        /// Returns the index of the next leaf that reaches the guard.
        int nextLeaf() {
            return leavesSoFar++;
        }
    }
}
