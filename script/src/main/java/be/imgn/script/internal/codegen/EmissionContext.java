package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LoopTarget;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.constant.ClassDesc;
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
    private final SourceText source;
    private final ClassDesc moduleClass;
    private final LocalSlots slots;
    private final LinkageTable linkage;
    private final MethodDescriptors descriptors;
    private final CollectionHelpers collectionHelpers;
    private final Map<LoopTarget, LoopLabels> loopLabels = new HashMap<>();

    /// The columns that the collection loops being emitted hoisted, by the local holding their storage. Only looked
    /// up, never iterated.
    private final Map<LocalVariable, Map<BoundExpression.ColumnAccess, Integer>> hoistedColumns = new HashMap<>();
    private int currentLine = NO_LINE;

    /// Creates the context of a method of the class `shared` describes, whose code `code` builds and whose first
    /// free local slot is `firstFreeSlot`.
    EmissionContext(CodeBuilder code, ClassContext shared, int firstFreeSlot) {
        this.code = code;
        this.moduleName = shared.moduleName();
        this.source = shared.source();
        this.moduleClass = shared.moduleClass();
        this.slots = new LocalSlots(code, firstFreeSlot);
        this.linkage = shared.linkage();
        this.descriptors = shared.descriptors();
        this.collectionHelpers = shared.collectionHelpers();
    }

    CodeBuilder code() {
        return code;
    }

    /// Returns the name of the module being generated, which the identities of its lambdas name.
    String moduleName() {
        return moduleName;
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

    LocalSlots slots() {
        return slots;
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
