package be.imgn.script.internal.codegen;

import be.imgn.script.internal.codegen.CoroutineEmitter.ResumeMethod;
import be.imgn.script.internal.codegen.MeterEmitter.Chunks;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LoopJumps;
import be.imgn.script.internal.semantics.LoopTarget;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What every emitter of one method shares: the code builder, the local slots, the unit's linkage list, the labels of
/// the enclosing loops, and the source line the code being emitted belongs to.
final class EmissionContext {

    /// What [#hoistedColumn] returns for a column that is not hoisted.
    static final int NOT_HOISTED = -1;

    private static final int NO_LINE = -1;

    private final CodeBuilder code;
    private final String moduleName;

    /// The module whose scope the console snippet being generated is compiled in; `null` for any other unit.
    private final @Nullable String scopeModule;
    private final SourceText source;
    private final ClassDesc moduleClass;
    private final LocalSlots slots;
    private final LinkageTable linkage;
    private final MethodDescriptors descriptors;
    private final CollectionHelpers collectionHelpers;
    private final Map<LoopTarget, LoopLabels> loopLabels = new HashMap<>();

    /// The metering of the unit in a metered compile; `null` in an unmetered one.
    private final @Nullable MeteringPlan metering;

    /// The depth weight of the method if it is metered, which each return gives back; 0 otherwise.
    private int meteredDepth;

    /// Whether the return being emitted gave back the depth already: from the `leave` before the register writes of
    /// a compound value, which nothing but local loads and constants may follow (milestone 4 design 7.4).
    private boolean leaveEmitted;

    /// The columns that the collection loops being emitted hoisted, by the local holding their storage. Only looked
    /// up, never iterated.
    private final Map<LocalVariable, Map<BoundExpression.ColumnAccess, Integer>> hoistedColumns = new HashMap<>();
    private int currentLine = NO_LINE;

    /// The chunks of the metered loops being emitted, innermost last (milestone 8 design EB2), which the reload of
    /// a coroutine's state starts again (milestone 10 design 4.3).
    private final Deque<Chunks> activeChunks = new ArrayDeque<>();

    /// The resume method of a coroutine function being emitted, `null` for any other method (milestone 10 design
    /// 4.3).
    private @Nullable ResumeMethod resumeMethod;

    /// Creates the context of a method of the class `shared` describes, whose code `code` builds and whose first
    /// free local slot is `firstFreeSlot`.
    EmissionContext(CodeBuilder code, ClassContext shared, int firstFreeSlot) {
        this.code = code;
        this.moduleName = shared.moduleName();
        this.scopeModule = shared.scopeModule();
        this.source = shared.source();
        this.moduleClass = shared.moduleClass();
        this.slots = new LocalSlots(code, firstFreeSlot);
        this.linkage = shared.linkage();
        this.descriptors = shared.descriptors();
        this.collectionHelpers = shared.collectionHelpers();
        this.metering = shared.metering();
    }

    CodeBuilder code() {
        return code;
    }

    /// Returns the name of the module being generated, which the identities of its lambdas name.
    String moduleName() {
        return moduleName;
    }

    /// Returns the module whose scope the console snippet being generated is compiled in (milestone 9 design 5.2),
    /// whose functions it calls through the console's call sites and whose variables it links as cells of that
    /// module; `null` for a module and a global-scope snippet.
    @Nullable
    String scopeModule() {
        return scopeModule;
    }

    /// Returns the class being generated, which declares the module's functions.
    ClassDesc moduleClass() {
        return moduleClass;
    }

    /// Returns the linkage list of the unit being generated, shared by all its methods.
    LinkageTable linkage() {
        return linkage;
    }

    /// Returns the method types of the module's functions.
    MethodDescriptors descriptors() {
        return descriptors;
    }

    /// Returns the helpers of the unit's collection types, shared by all its methods.
    CollectionHelpers collectionHelpers() {
        return collectionHelpers;
    }

    /// Returns the metering of the unit in a metered compile, `null` in an unmetered one.
    @Nullable
    MeteringPlan metering() {
        return metering;
    }

    /// Emits the entry of a metered method (milestone 8 design 4.2): charges `weight` steps and `depth` units of
    /// depth, which each return of the method gives back.
    void enterMeter(int weight, int depth) {
        MeterEmitter.emitEnter(code, linkage, weight, depth);
        meteredDepth = depth;
    }

    /// Emits, in a metered method, the `leave` of the return being emitted, unless it gave back its depth already.
    void leaveMeter() {
        if (meteredDepth > 0 && !leaveEmitted) {
            MeterEmitter.emitLeave(code, linkage, meteredDepth);
            leaveEmitted = true;
        }
    }

    /// Records that the return being emitted is complete: the next one gives back the depth again.
    void returned() {
        leaveEmitted = false;
    }

    /// Emits the charge of `branch`, an arm of an `if` statement or of a `match`, at its head, if it is heavy.
    void chargeBranch(BoundBlock branch) {
        if (metering != null && metering.isHeavy(branch)) {
            MeterEmitter.emitCharge(code, linkage, metering.branchWeight(branch));
        }
    }

    /// Emits, in a metered compile, the charge of the iterations of `loop` (design EB2), before it starts: one
    /// charge of all of them when `iterations`, which pushes their number as a `long`, is given and the body cannot
    /// leave the loop early nor suspend, then returns `null`; otherwise the start of its chunks, in two
    /// locals of the innermost block, which it returns: a suspending loop's iterations run in several
    /// calls, each charging its own (milestone 10 design 4.3). Returns `null` in an unmetered compile.
    @Nullable
    Chunks chargeLoop(BoundStatement.Looping loop, BoundBlock body, @Nullable Runnable iterations) {
        if (metering == null) {
            return null;
        }
        if (iterations != null && !LoopJumps.leavesEarly(body) && !CoroutineEmitter.suspends(body)) {
            MeterEmitter.emitChargeIterations(code, linkage, iterations, metering.loopWeight(loop));
            return null;
        }
        var left = slots.reserve(TypeKind.INT);
        var chunk = slots.reserve(TypeKind.INT);
        return MeterEmitter.startChunks(code, linkage, left, chunk, metering.loopWeight(loop));
    }

    LocalSlots slots() {
        return slots;
    }

    /// Records that the iterations of a metered loop being emitted are counted in `chunks`, until
    /// [#endChunks()].
    void startChunks(Chunks chunks) {
        activeChunks.addLast(chunks);
    }

    void endChunks() {
        activeChunks.removeLast();
    }

    /// Returns the chunks of the metered loops being emitted, outermost first.
    List<Chunks> activeChunks() {
        return List.copyOf(activeChunks);
    }

    /// Makes this the context of the resume method `method` (milestone 10 design 4.3).
    void emitResumeMethod(ResumeMethod method) {
        resumeMethod = method;
    }

    /// Returns the resume method of the coroutine function being emitted, `null` in any other method.
    @Nullable
    ResumeMethod resumeMethod() {
        return resumeMethod;
    }

    void registerLoop(LoopTarget target, LoopLabels labels) {
        loopLabels.put(target, labels);
    }

    LoopLabels labelsOf(LoopTarget target) {
        var labels = loopLabels.get(target);
        if (labels == null) {
            throw new IllegalStateException("a jump to a loop that is not being emitted");
        }
        return labels;
    }

    /// Makes the reads of `storage`'s columns load the hoisted columns `columns`, the slot of each by its column,
    /// while a collection loop over it is emitted; returns the columns hoisted before, by an enclosing loop
    /// over the same local, for [#restoreColumns].
    @Nullable
    Map<BoundExpression.ColumnAccess, Integer> hoistColumns(
            LocalVariable storage, Map<BoundExpression.ColumnAccess, Integer> columns) {
        return hoistedColumns.put(storage, Map.copyOf(columns));
    }

    /// Ends the hoisting of [#hoistColumns]: the reads of `storage`'s columns load `enclosing`, or fetch them when
    /// it is `null`.
    void restoreColumns(LocalVariable storage, @Nullable Map<BoundExpression.ColumnAccess, Integer> enclosing) {
        if (enclosing == null) {
            hoistedColumns.remove(storage);
        } else {
            hoistedColumns.put(storage, enclosing);
        }
    }

    /// Returns the slot of the hoisted column `column` of the storage `storage` reads, or `-1` if it is not hoisted.
    int hoistedColumn(BoundExpression storage, BoundExpression.ColumnAccess column) {
        if (!(storage instanceof BoundExpression.LocalRead read)) {
            return NOT_HOISTED;
        }
        var columns = hoistedColumns.get(read.variable());
        var slot = columns == null ? null : columns.get(column);
        return slot == null ? NOT_HOISTED : slot;
    }

    /// Returns the line where `span` starts.
    int lineOf(SourceSpan span) {
        return source.lineOf(span.start());
    }

    /// Attributes the code emitted from now on to the line where `span` starts, adding a `LineNumberTable` entry if
    /// the line changes. Called at each statement and condition, before each call and right before each operation
    /// that can trap, so that a trap reports the line of the operator that caused it and a call the line it is
    /// written on.
    void markLine(SourceSpan span) {
        var line = source.lineOf(span.start());
        if (line != currentLine) {
            code.lineNumber(line);
            currentLine = line;
        }
    }

    /// Returns a label bound where the code emitted next starts: the start of a statement, or of an expression that
    /// can trap, whose code [#endPosition] then records as its position.
    Label startPosition() {
        return code.newBoundLabel();
    }

    /// Records the code emitted since `start` as the position `span` in the method's `CharacterRangeTable`, so that
    /// a trap raised by an instruction of it reports `span`, unless a range inside it holds the instruction too
    /// (`docs/design/05-06-traps.md` 5.6). The range's character positions are the span's offsets in the source,
    /// not `javac`'s packed lines and columns; `flags` is `FLAG_STATEMENT` for a statement,
    /// `FLAG_INVOKE` for a call and 0 for another operation ([java.lang.classfile.instruction.CharacterRange]). The
    /// code must not be empty.
    void endPosition(Label start, SourceSpan span, int flags) {
        code.characterRange(start, code.newBoundLabel(), span.start(), span.end(), flags);
    }

    /// The labels a `continue` and a `break` jump to, and what they leave behind (milestone 5 design 5.4 rule 4).
    ///
    /// @param continueLabel where the next iteration starts: before the loop's step
    /// @param exit the first instruction after the loop
    /// @param counted the pool slots of the counted locals the loop declares or assigns, which a jump releases
    /// @param blockDepth the number of blocks open at the loop, whose pin depths a jump leaves untouched
    record LoopLabels(Label continueLabel, Label exit, List<Integer> counted, int blockDepth) {

        LoopLabels {
            counted = List.copyOf(counted);
        }
    }
}
