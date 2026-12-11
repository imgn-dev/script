package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/// Assigns JVM local slots to the local variables of one method, and describes them in its `LocalVariableTable` so
/// that debuggers show script variables by name (design 3.1).
///
/// Slots are allocated in stack order: a block's variables take the next free slots, which are free again when the
/// block ends. Every variable here holds one scalar: lowering has taken each local of a compound type apart into one
/// variable per scalar (milestone 4 design 7.2), so the table has an entry per scalar, such as `position$x`. A
/// scalar takes one slot, except a Java `long` or `double`, which only a hidden variable of the spilling holds. A
/// variable's scope starts after its declaration stores its value and ends with its block; the end label is always
/// bound, even after code that cannot complete, since the Class-File API rejects a table entry with an unbound label.
///
/// The counted locals of a method (milestone 5 design 5.4 rule 6) take the slots of its **pool**, reserved after the
/// parameters for the whole method: each keeps its slot from the method's start, whatever block declares it, so
/// that the cleanup handler finds every counted reference in a known slot, which never holds anything else.
final class LocalSlots {

    private final CodeBuilder code;
    private final Map<LocalVariable, Integer> slots = new HashMap<>();
    private final Map<LocalVariable, Integer> poolSlots = new HashMap<>();
    private final List<Integer> pool = new ArrayList<>();

    /// The storage class of each pool slot's counted references, by slot. Only looked up, never iterated.
    private final Map<Integer, ClassDesc> poolClasses = new HashMap<>();
    private final Deque<BlockLocals> blocks = new ArrayDeque<>();
    private int nextSlot;

    LocalSlots(CodeBuilder code, int firstFreeSlot) {
        this.code = code;
        this.nextSlot = firstFreeSlot;
    }

    void enterBlock() {
        blocks.push(new BlockLocals(nextSlot, new ArrayList<>(), new ArrayList<>()));
    }

    /// Ends the innermost block: its variables' scopes end here, and their slots become free.
    void exitBlock() {
        var block = blocks.pop();
        var end = code.newLabel();
        code.labelBinding(end);
        for (var local : block.locals()) {
            code.localVariable(
                    local.slot(),
                    local.variable().name(),
                    JvmTypes.descriptorOf(local.variable().type()),
                    local.start(),
                    end);
        }
        nextSlot = block.firstSlot();
    }

    /// Reserves the slots of the pool, one per variable of `counted`, in the innermost block, which must last for
    /// the whole method.
    void reservePool(List<LocalVariable> counted) {
        for (var variable : counted) {
            var slot = nextSlot++;
            poolSlots.put(variable, slot);
            slots.put(variable, slot);
            pool.add(slot);
            poolClasses.put(slot, JvmTypes.descriptorOf(variable.type()));
        }
    }

    /// Returns the slots of the pool, in the order of [#reservePool(List)].
    List<Integer> pool() {
        return List.copyOf(pool);
    }

    /// Returns the storage class of the counted references pool slot `slot` holds: `ColumnStorage` or `MapStorage`.
    ClassDesc storageClassOf(int slot) {
        var storageClass = poolClasses.get(slot);
        if (storageClass == null) {
            throw new IllegalArgumentException("not a pool slot: " + slot);
        }
        return storageClass;
    }

    /// Allocates the slot of a variable declared in the innermost block, or returns its pool slot for a counted
    /// local; call [#startScope(LocalVariable)] once its value is stored.
    int declare(LocalVariable variable) {
        var pooled = poolSlots.get(variable);
        if (pooled != null) {
            return pooled;
        }
        var slot = nextSlot;
        nextSlot += JvmTypes.typeKindOf(variable.type()).slotSize();
        slots.put(variable, slot);
        if (variable.kind() == LocalKind.PIN_DEPTH) {
            blocks.element().pinDepths().add(slot);
        }
        return slot;
    }

    /// Allocates a slot of `kind` in the innermost block for a value the emitter holds itself, which no variable
    /// names and the `LocalVariableTable` leaves out: a collection loop's length or a column it hoists.
    int reserve(TypeKind kind) {
        var slot = nextSlot;
        nextSlot += kind.slotSize();
        return slot;
    }

    /// Starts the scope of a declared variable at the current position, recording it for the `LocalVariableTable`. A
    /// hidden variable is left out of the table.
    void startScope(LocalVariable variable) {
        if (variable.isHidden()) {
            // Lowering's own variables have no script name for a debugger to show.
            return;
        }
        var start = code.newLabel();
        code.labelBinding(start);
        blocks.element().locals().add(new ScopedLocal(variable, slotOf(variable), start));
    }

    int slotOf(LocalVariable variable) {
        var slot = slots.get(variable);
        if (slot == null) {
            throw new IllegalStateException("no slot for " + variable);
        }
        return slot;
    }

    /// Returns how many blocks are open.
    int blockDepth() {
        return blocks.size();
    }

    /// Returns the slot of the first pin depth declared in the open blocks after the first `blockDepth`, outermost
    /// first: the lowest depth of the pin stack that the code since then protected from, or `-1` if there is none.
    int outermostPinDepth(int blockDepth) {
        var skipped = 0;
        for (Iterator<BlockLocals> outermostFirst = blocks.descendingIterator(); outermostFirst.hasNext(); ) {
            var block = outermostFirst.next();
            if (skipped++ < blockDepth || block.pinDepths().isEmpty()) {
                continue;
            }
            return block.pinDepths().getFirst();
        }
        return -1;
    }

    /// The variables of one open block, its first slot, and the slots of the pin depths it declares, in order.
    private record BlockLocals(int firstSlot, List<ScopedLocal> locals, List<Integer> pinDepths) {}

    private record ScopedLocal(LocalVariable variable, int slot, Label start) {}
}
