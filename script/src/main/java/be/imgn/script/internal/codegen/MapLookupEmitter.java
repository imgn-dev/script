package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.MapType;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import org.jspecify.annotations.Nullable;

/// Emits the lookup helpers of a map type (milestone 5 design 4.4, 5.3), which [CollectionHelpers] names: `$find$n`,
/// which returns the entry of a key or `-1`, and `$slot$n`, which also reserves an entry holding the key when it is
/// absent and returns `-1 - entry`. They take the map's storage and the key's scalars in layout order.
///
/// ```
/// $find$n(storage, key...):
///     hash = h(key); index = storage.indexColumn(); hashes = ...; removed = ...; slot = storage.firstSlot(hash)
/// probe:
///     entry = index[slot]; if entry < 0: return -1
///     if (no string scalar || hashes[entry] == hash) && !removed[entry]
///             && each key column at entry is identical to its scalar: return entry
///     slot = storage.nextSlot(slot); goto probe
/// ```
///
/// In a metered compile, `$find$n` counts the slots it moves on in a local, `probes`, and before each return
/// charges them once (milestone 8 design 4.3, EB5), `probes / 16` steps with `meter.charge` when there are at
/// least 16: the constant part of a lookup is charged with the code that calls it, by its loop's iterations or
/// its weight, and the branch keeps the common lookup, which probes a few slots, as small as the JIT needs to
/// inline it. Linear probing ends at the key or at an empty slot, and the index has at least twice as many
/// slots as entries, so the loop is bounded by the index, which the VM size bounds; the string keys it compares
/// charge their own work.
final class MapLookupEmitter {

    /// The multiplier of the key hash (design 4.4).
    private static final int HASH_MULTIPLIER = 31;

    /// The shift that divides the probes of a metered lookup by the 16 a step covers (milestone 8 design EB1).
    private static final int PROBE_STEP_SHIFT = 4;

    /// The shift that folds the high half of a `long` key scalar onto its low half, as [Long#hashCode(long)] does.
    private static final int LONG_HALF_BITS = 32;

    /// The mask that reads a tag column's byte without its sign.
    private static final int TAG_MASK = 0xFF;

    private MapLookupEmitter() {}

    /// Emits `$find$n`: hashes the key, then probes the index (design 4.4), charging the probes in a metered
    /// compile.
    static void emitFind(CodeBuilder code, Key key, HelperUnit unit) {
        var meter = unit.meter();
        var hash = code.allocateLocal(TypeKind.INT);
        var index = code.allocateLocal(TypeKind.REFERENCE);
        var hashes = code.allocateLocal(TypeKind.REFERENCE);
        var removed = code.allocateLocal(TypeKind.REFERENCE);
        var slot = code.allocateLocal(TypeKind.INT);
        var entry = code.allocateLocal(TypeKind.INT);
        emitHash(code, key);
        code.istore(hash);
        storeArray(code, CompilerRuntime.MAP_STORAGE_INDEX_COLUMN, index);
        var testsHash = comparesTexts(key);
        if (testsHash) {
            storeArray(code, CompilerRuntime.MAP_STORAGE_HASH_COLUMN, hashes);
        }
        storeArray(code, CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN, removed);
        code.aload(storage(code));
        code.iload(hash);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_FIRST_SLOT);
        code.istore(slot);
        var probes = meter == null ? -1 : zeroLocal(code);
        var probe = code.newBoundLabel();
        var next = code.newLabel();
        var absent = code.newLabel();
        code.aload(index);
        code.iload(slot);
        code.iaload();
        code.istore(entry);
        code.iload(entry);
        // Stack: entry; -1 for an empty slot.
        code.iflt(absent);
        if (testsHash) {
            code.aload(hashes);
            code.iload(entry);
            code.iaload();
            code.iload(hash);
            // Stack: the entry's hash, the key's.
            code.if_icmpne(next);
        }
        code.aload(removed);
        code.iload(entry);
        code.baload();
        // Stack: whether the entry was removed: its slot is a tombstone.
        code.ifne(next);
        for (var position = 0; position < key.columns().columns().size(); position++) {
            emitKeyTest(code, key, position, entry, next, meter);
        }
        emitProbeCharge(code, meter, probes);
        code.iload(entry);
        code.ireturn();
        code.labelBinding(next);
        emitNextProbe(code, slot, probes, probe);
        code.labelBinding(absent);
        emitProbeCharge(code, meter, probes);
        code.iconst_m1();
        code.ireturn();
    }

    /// Emits the move of `$find$n` to the slot after local `slot`, counting it in local `probes` in a metered
    /// compile (`probes` not -1), and the jump back to `probe`.
    private static void emitNextProbe(CodeBuilder code, int slot, int probes, Label probe) {
        if (probes >= 0) {
            code.iinc(probes, 1);
        }
        code.aload(storage(code));
        code.iload(slot);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_NEXT_SLOT);
        code.istore(slot);
        code.goto_(probe);
    }

    /// Stores 0 into a new `int` local, and returns that local.
    private static int zeroLocal(CodeBuilder code) {
        var local = code.allocateLocal(TypeKind.INT);
        code.iconst_0();
        code.istore(local);
        return local;
    }

    /// Emits, in a metered compile (`meter` the unit's linkage list), the charge of the probes of `$find$n` as it
    /// leaves the loop, `probes` slots after its first: `meter.charge(probes / 16)` if `probes` is at least 16.
    private static void emitProbeCharge(CodeBuilder code, @Nullable LinkageTable meter, int probes) {
        if (meter == null) {
            return;
        }
        var cheap = code.newLabel();
        code.iload(probes);
        code.loadConstant(1 << PROBE_STEP_SHIFT);
        code.if_icmplt(cheap);
        MeterEmitter.loadMeter(code, meter);
        code.iload(probes);
        code.loadConstant(PROBE_STEP_SHIFT);
        code.iushr();
        // Stack: the meter, the steps of the probes.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_CHARGE);
        code.labelBinding(cheap);
    }

    /// Returns whether the key has a `string` scalar. Only then does a probe compare the entry's hash before the key
    /// scalars: that one load saves a call of `Strings.equalsNullable` for an entry of another key; for a key of
    /// `int`s, tags, `bool`s, `f32`s and `i64`s, it costs more than it saves, and equal scalars give equal hashes
    /// anyway.
    private static boolean comparesTexts(Key key) {
        for (var column : key.columns().columns()) {
            if (column.kind() == ColumnKind.REFERENCE) {
                return true;
            }
        }
        return false;
    }

    /// Emits `$slot$n`: the key's entry as `$find$n` finds it; for an absent key, an entry reserved with its hash,
    /// the key's columns written there, and `-1 - entry` returned (design 4.4, 5.3).
    static void emitSlot(CodeBuilder code, Key key, ClassDesc moduleClass, String findName) {
        var found = code.allocateLocal(TypeKind.INT);
        var entry = code.allocateLocal(TypeKind.INT);
        var parameterCount = key.methodType().parameterCount();
        for (var parameter = 0; parameter < parameterCount; parameter++) {
            code.loadLocal(TypeKind.from(key.methodType().parameterType(parameter)), code.parameterSlot(parameter));
        }
        code.invokestatic(moduleClass, findName, key.methodType());
        code.istore(found);
        var absent = code.newLabel();
        code.iload(found);
        code.iflt(absent);
        code.iload(found);
        code.ireturn();
        code.labelBinding(absent);
        code.aload(storage(code));
        emitHash(code, key);
        // Stack: storage, hash.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_RESERVE_ENTRY);
        code.aload(storage(code));
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_ENTRY_COUNT);
        code.istore(entry);
        var columns = key.columns().columns();
        for (var position = 0; position < columns.size(); position++) {
            var column = columns.get(position);
            emitColumn(code, column);
            code.iload(entry);
            loadScalar(code, key, position);
            // Stack: column, entry, scalar.
            code.arrayStore(column.kind().arrayKind());
        }
        code.iconst_m1();
        code.iload(entry);
        code.isub();
        code.ireturn();
    }

    /// Pushes the hash of the key: `h = 31 * h + s` over its scalars from `h = 0` (design 4.4).
    private static void emitHash(CodeBuilder code, Key key) {
        code.iconst_0();
        var columns = key.columns().columns();
        for (var position = 0; position < columns.size(); position++) {
            code.bipush(HASH_MULTIPLIER);
            code.imul();
            loadScalar(code, key, position);
            switch (columns.get(position).kind()) {
                case FLOAT -> RuntimeReferences.invokeStatic(code, CompilerRuntime.FLOATS_KEY_BITS);
                case LONG -> {
                    code.dup2();
                    code.loadConstant(LONG_HALF_BITS);
                    code.lushr();
                    code.lxor();
                    code.l2i();
                }
                case REFERENCE -> RuntimeReferences.invokeStatic(code, CompilerRuntime.STRINGS_HASH_NULLABLE);
                default -> {
                    // An int scalar, a tag or a bool is its own hash.
                }
            }
            // Stack: 31 * h, s.
            code.iadd();
        }
    }

    /// Emits the test of key scalar `position` against key column `position` at `entry`: jumps to `differs` unless
    /// they are identical (design 4.4). A metered compile (`meter` the unit's linkage list) charges a string
    /// comparison's work.
    private static void emitKeyTest(
            CodeBuilder code, Key key, int position, int entry, Label differs, @Nullable LinkageTable meter) {
        var column = key.columns().columns().get(position);
        emitColumn(code, column);
        code.iload(entry);
        code.arrayLoad(column.kind().arrayKind());
        // Stack: the entry's scalar.
        switch (column.kind()) {
            case TAG -> {
                code.sipush(TAG_MASK);
                code.iand();
                loadScalar(code, key, position);
                code.if_icmpne(differs);
            }
            case FLOAT -> {
                loadScalar(code, key, position);
                RuntimeReferences.invokeStatic(code, CompilerRuntime.FLOATS_IDENTICAL);
                code.ifeq(differs);
            }
            case LONG -> {
                loadScalar(code, key, position);
                code.lcmp();
                code.ifne(differs);
            }
            case REFERENCE -> {
                code.checkcast(ConstantDescs.CD_String);
                loadScalar(code, key, position);
                RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRINGS_EQUALS_NULLABLE, meter);
                code.ifeq(differs);
            }
            default -> {
                // A bool or an int.
                loadScalar(code, key, position);
                code.if_icmpne(differs);
            }
        }
    }

    /// Pushes key column `column` of the storage, fetched by its accessor.
    private static void emitColumn(CodeBuilder code, ColumnLayout.Column column) {
        code.aload(storage(code));
        code.loadConstant(column.number());
        RuntimeReferences.invokeVirtual(code, CollectionEmitter.accessorOf(column.kind(), CompilerRuntime.MAP_STORAGE));
    }

    /// Stores the array that `accessor` returns for the storage into local `slot`.
    private static void storeArray(CodeBuilder code, CompilerRuntime.RuntimeMember accessor, int slot) {
        code.aload(storage(code));
        RuntimeReferences.invokeVirtual(code, accessor);
        code.astore(slot);
    }

    /// Pushes key scalar `position`, the parameter after the storage.
    private static void loadScalar(CodeBuilder code, Key key, int position) {
        var parameter = position + 1;
        code.loadLocal(TypeKind.from(key.methodType().parameterType(parameter)), code.parameterSlot(parameter));
    }

    private static int storage(CodeBuilder code) {
        return code.parameterSlot(0);
    }

    /// What the helpers of a map type need of its key.
    ///
    /// @param type the map type
    /// @param columns the key's columns, in layout order: one per key scalar
    /// @param methodType the helpers' method type
    record Key(MapType type, ColumnLayout columns, MethodTypeDesc methodType) {}
}
