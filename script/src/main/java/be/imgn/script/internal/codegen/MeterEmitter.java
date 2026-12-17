package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.CompilerRuntime;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;

/// Emits the code of a metered compile that charges the VM's meter (milestone 8 design 4.2), a linkage entry of
/// the unit: the entry and the returns of a metered method, the head of a heavy branch, and the iterations of a
/// loop, all at once before it starts or in chunks. An unmetered compile emits none of it.
final class MeterEmitter {

    /// The name of the dynamic constant of the meter; it only documents the constant in the class file.
    private static final String METER_CONSTANT_NAME = "meter";

    private MeterEmitter() {}

    /// Emits the entry of a metered method, its first instruction: charges `weight` steps and `depth` units of
    /// depth.
    static void emitEnter(CodeBuilder code, LinkageTable linkage, int weight, int depth) {
        loadMeter(code, linkage);
        code.loadConstant(weight);
        code.loadConstant(depth);
        // Stack: meter, weight, depth.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_ENTER);
    }

    /// Emits what a metered method does before it returns: gives back its `depth` units of depth.
    static void emitLeave(CodeBuilder code, LinkageTable linkage, int depth) {
        loadMeter(code, linkage);
        code.loadConstant(depth);
        // Stack: meter, depth.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_LEAVE);
    }

    /// Emits the charge of a heavy branch of `weight` steps, at its head.
    static void emitCharge(CodeBuilder code, LinkageTable linkage, int weight) {
        loadMeter(code, linkage);
        code.loadConstant(weight);
        // Stack: meter, weight.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_CHARGE);
    }

    /// Emits the charge of all the iterations of a loop that cannot leave early, before it starts (design EB2):
    /// `iterations` pushes their number, a `long`, and each weighs `weight` steps.
    static void emitChargeIterations(CodeBuilder code, LinkageTable linkage, Runnable iterations, int weight) {
        loadMeter(code, linkage);
        iterations.run();
        code.loadConstant(weight);
        // Stack: meter, iterations (long), weight.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_CHARGE_ITERATIONS);
    }

    /// Emits the start of a loop's chunks, before its first iteration, in the `int` locals `left` and `chunk`, and
    /// returns them; the loop's iterations weigh `weight` steps.
    static Chunks startChunks(CodeBuilder code, LinkageTable linkage, int left, int chunk, int weight) {
        code.iconst_0();
        code.istore(left);
        code.iconst_0();
        code.istore(chunk);
        return new Chunks(linkage, left, chunk, weight);
    }

    /// Emits the start of `chunks` again, as [#startChunks] emits it: what the reload of a coroutine's state does
    /// for its enclosing metered loops (milestone 10 design 4.3), so that the next iteration charges a chunk.
    static void restartChunks(CodeBuilder code, Chunks chunks) {
        code.iconst_0();
        code.istore(chunks.left());
        code.iconst_0();
        code.istore(chunks.chunk());
    }

    static void loadMeter(CodeBuilder code, LinkageTable linkage) {
        RuntimeReferences.loadLinkageEntry(
                code, linkage.indexOf(new LinkageRequest.Meter()), METER_CONSTANT_NAME, CompilerRuntime.METER);
    }

    /// Returns whether a reference of the class `valueClass` may count in the VM's size, a string or a frozen copy
    /// (`Meter.referenceBytes`), whose store a metered compile accounts (milestone 8 design VS2): any class but a
    /// subscription's, so that no store of a string or a frozen copy, whatever its static type, escapes the
    /// accounting. A mortal counted object counts nothing per reference, but a collection or a function value
    /// may be a frozen copy a Java callback kept or a restore loaded. A coroutine's handle counts nothing either:
    /// the scheduler counts its frame (milestone 10 design 7.2).
    static boolean mayCountInSize(ClassDesc valueClass) {
        return !valueClass.equals(CompilerRuntime.SUBSCRIPTION) && !valueClass.equals(CompilerRuntime.COROUTINE_HANDLE);
    }

    /// The chunks of a loop (design EB2): `left` counts the iterations left in the current chunk, `chunk` holds its
    /// size, both 0 before the first iteration. Each iteration, once the loop's test lets it run, decrements
    /// `left`; when it goes negative, `Meter.chunk` charges the next chunk, of twice the iterations, up to 4,096,
    /// and returns its size:
    ///
    /// ```
    ///     iinc left -1; iload left; ifge body
    ///     ldc meter; iload chunk; ldc weight; invokevirtual Meter.chunk(II)I
    ///     dup; istore chunk; iconst_1; isub; istore left
    /// body:
    /// ```
    ///
    /// @param linkage the unit's linkage list, which holds the meter
    /// @param left the slot of the iterations left in the chunk
    /// @param chunk the slot of the chunk's size
    /// @param weight the steps of one iteration
    record Chunks(LinkageTable linkage, int left, int chunk, int weight) {

        /// Emits the count of one iteration, where it starts to run.
        void count(CodeBuilder code) {
            var body = code.newLabel();
            code.iinc(left, -1);
            code.iload(left);
            // Stack: the iterations left.
            code.ifge(body);
            loadMeter(code, linkage);
            code.iload(chunk);
            code.loadConstant(weight);
            // Stack: meter, the last chunk's size, weight.
            RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_CHUNK);
            // Stack: the new chunk's size; this iteration is its first.
            code.dup();
            code.istore(chunk);
            code.iconst_1();
            code.isub();
            code.istore(left);
            code.labelBinding(body);
        }
    }
}
