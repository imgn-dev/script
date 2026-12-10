package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.LocalVariable;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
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
final class LocalSlots {

    private final CodeBuilder code;
    private final Map<LocalVariable, Integer> slots = new HashMap<>();
    private final Deque<BlockLocals> blocks = new ArrayDeque<>();
    private int nextSlot;

    LocalSlots(CodeBuilder code, int firstFreeSlot) {
        this.code = code;
        this.nextSlot = firstFreeSlot;
    }

    void enterBlock() {
        blocks.push(new BlockLocals(nextSlot, new ArrayList<>()));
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

    /// Allocates the slot of a variable declared in the innermost block; call [#startScope(LocalVariable)] once its
    /// value is stored.
    int declare(LocalVariable variable) {
        var slot = nextSlot;
        nextSlot += JvmTypes.typeKindOf(variable.type()).slotSize();
        slots.put(variable, slot);
        return slot;
    }

    /// Starts the scope of a declared variable at the current position, recording it for the `LocalVariableTable`. A
    /// hidden variable is left out of the table.
    void startScope(LocalVariable variable) {
        if (variable.kind() == LocalVariable.LocalKind.HIDDEN) {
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

    private record BlockLocals(int firstSlot, List<ScopedLocal> locals) {}

    private record ScopedLocal(LocalVariable variable, int slot, Label start) {}
}
