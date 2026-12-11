package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.ArrayProvenance.Provenance;
import java.util.ArrayList;
import java.util.List;

/// The provenance of each word of the operand stack and of each local at one point of a method's code, as
/// [ArrayProvenance] computes it. An instruction that pops more than the stack holds, or reaches a local the method
/// does not have, marks the frame malformed instead of failing.
final class ProvenanceFrame {

    private final List<Provenance> locals;
    private final List<Provenance> stack;
    private boolean underflow;
    private boolean outsideLocals;

    ProvenanceFrame(List<Provenance> locals, List<Provenance> stack) {
        this.locals = new ArrayList<>(locals);
        this.stack = new ArrayList<>(stack);
    }

    ProvenanceFrame copy() {
        return new ProvenanceFrame(locals, stack);
    }

    /// Returns the frame an exception handler starts with from this one: the same locals, one word on the stack.
    ProvenanceFrame atHandler() {
        return new ProvenanceFrame(locals, List.of(Provenance.OTHER));
    }

    int stackHeight() {
        return stack.size();
    }

    /// Returns whether an instruction popped more than the stack held or reached a local the method does not
    /// have.
    boolean isMalformed() {
        return underflow || outsideLocals;
    }

    /// Joins `other`, of the same stack height, into this frame: equal values stay, different ones become
    /// [Provenance#OTHER]. Returns whether this frame changed.
    boolean join(ProvenanceFrame other) {
        var localsChanged = joinInto(locals, other.locals);
        var stackChanged = joinInto(stack, other.stack);
        return localsChanged || stackChanged;
    }

    private static boolean joinInto(List<Provenance> target, List<Provenance> source) {
        var changed = false;
        for (var index = 0; index < target.size(); index++) {
            if (target.get(index) != source.get(index) && target.get(index) != Provenance.OTHER) {
                target.set(index, Provenance.OTHER);
                changed = true;
            }
        }
        return changed;
    }

    void push(Provenance value) {
        stack.add(value);
    }

    void pushOther(int words) {
        for (var word = 0; word < words; word++) {
            stack.add(Provenance.OTHER);
        }
    }

    Provenance pop() {
        if (stack.isEmpty()) {
            underflow = true;
            return Provenance.OTHER;
        }
        return stack.removeLast();
    }

    void pop(int words) {
        for (var word = 0; word < words; word++) {
            pop();
        }
    }

    /// Returns the word `depth` words under the top of the stack (0 for the top).
    Provenance stackWord(int depth) {
        var index = stack.size() - 1 - depth;
        return index >= 0 ? stack.get(index) : Provenance.OTHER;
    }

    /// Copies the top `words` words and inserts the copy `skipped` words under them.
    void duplicate(int words, int skipped) {
        if (stack.size() < words + skipped) {
            underflow = true;
            return;
        }
        var copied = new ArrayList<>(stack.subList(stack.size() - words, stack.size()));
        stack.addAll(stack.size() - words - skipped, copied);
    }

    void swap() {
        var top = pop();
        var under = pop();
        stack.add(top);
        stack.add(under);
    }

    Provenance local(int slot) {
        if (slot >= locals.size()) {
            outsideLocals = true;
            return Provenance.OTHER;
        }
        return locals.get(slot);
    }

    void setLocal(int slot, Provenance value) {
        if (slot >= locals.size()) {
            outsideLocals = true;
            return;
        }
        locals.set(slot, value);
    }

    /// Sets the `words` locals from `slot` to [Provenance#OTHER].
    void setOther(int slot, int words) {
        for (var word = 0; word < words; word++) {
            setLocal(slot + word, Provenance.OTHER);
        }
    }
}
