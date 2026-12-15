package be.imgn.script.internal.codegen;

import be.imgn.script.internal.codegen.MeterEmitter.Chunks;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.MapType;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import org.jspecify.annotations.Nullable;

/// What the emitters of a unit's collection helpers share (milestone 5 design 5.3): the unit's helpers, its layouts,
/// its class and its functions' method types, through which a helper calls another, or a `toString`.
///
/// @param helpers the unit's helpers, which name the helpers called
/// @param layouts the unit's layouts
/// @param moduleClass the unit's class, which holds the helpers and the functions
/// @param descriptors the method types of the unit's functions
/// @param meter the unit's linkage list in a metered compile, which holds the meter; `null` in an unmetered one
record HelperUnit(
        CollectionHelpers helpers,
        Layouts layouts,
        ClassDesc moduleClass,
        MethodDescriptors descriptors,
        @Nullable LinkageTable meter) {

    /// The steps of one iteration of a helper's loop: its body is short, and what it calls, another helper or a
    /// `toString`, charges its own.
    private static final int ITERATION_STEPS = 1;

    /// The local slots a helper of equality or text form takes besides two per column of its type: its
    /// parameters, its length, its loop's index and chunks, and its operands.
    private static final int HELPER_SLOTS = 24;

    /// Emits the body of `helper` of `type` into `code`.
    void emit(CodeBuilder code, CollectionHelper helper, CollectionType type) {
        if (helper == CollectionHelper.FIND) {
            MapLookupEmitter.emitFind(code, lookupKeyOf((MapType) type), this);
        } else if (helper == CollectionHelper.SLOT) {
            var findName = helpers.nameOf(CollectionHelper.FIND, type);
            MapLookupEmitter.emitSlot(code, lookupKeyOf((MapType) type), moduleClass, findName);
        } else if (helper == CollectionHelper.EQUALS) {
            new EqualityHelperEmitter(this, code, type).emit();
        } else {
            new TextHelperEmitter(this, code, type).emit();
        }
    }

    /// Emits the call of `helper` of `type`, its operands on the stack.
    void invoke(CodeBuilder code, CollectionHelper helper, CollectionType type) {
        code.invokestatic(moduleClass, helpers.nameOf(helper, type), helpers.typeOf(helper, type));
    }

    /// Emits the call of `function`, a function of the unit, its arguments' scalars on the stack.
    void invoke(CodeBuilder code, FunctionSymbol function) {
        code.invokestatic(moduleClass, FunctionEmitter.methodNameOf(function), descriptors.of(function));
    }

    /// Emits, in a metered compile, the entry of a helper of equality or text form of `type`, whose recursion
    /// through nested data is a recursion like any (milestone 8 design CD3): adds its frame's units to the depth,
    /// which [#emitReturn(CodeBuilder, CollectionType, TypeKind)] gives back. Its steps are its loop's, charged
    /// per chunk.
    void enterDepth(CodeBuilder code, CollectionType type) {
        if (meter != null) {
            MeterEmitter.emitEnter(code, meter, 0, depthUnitsOf(type));
        }
    }

    /// Emits a return of `kind` of a helper of equality or text form of `type`, giving back its depth in a metered
    /// compile.
    void emitReturn(CodeBuilder code, CollectionType type, TypeKind kind) {
        if (meter != null) {
            MeterEmitter.emitLeave(code, meter, depthUnitsOf(type));
        }
        code.return_(kind);
    }

    /// Returns the depth units of the frame of a helper of `type` (design CD2): two slots per column, for the
    /// columns of one storage or two, and [#HELPER_SLOTS].
    private int depthUnitsOf(CollectionType type) {
        var slots = HELPER_SLOTS + 2 * columnsOf(type).columns().size();
        return FrameSizeEstimate.unitsOf(slots);
    }

    /// Emits the start of the chunks of a helper's loop in a metered compile, and returns them; returns `null` in
    /// an unmetered one.
    @Nullable
    Chunks startChunks(CodeBuilder code) {
        if (meter == null) {
            return null;
        }
        var left = code.allocateLocal(TypeKind.INT);
        var chunk = code.allocateLocal(TypeKind.INT);
        return MeterEmitter.startChunks(code, meter, left, chunk, ITERATION_STEPS);
    }

    /// Emits the count of an iteration of a helper's loop whose chunks are `chunks`, if it has any.
    static void count(CodeBuilder code, @Nullable Chunks chunks) {
        if (chunks != null) {
            chunks.count(code);
        }
    }

    /// Returns the columns of the elements of `type`, or of a map's entries: its key's, then its value's.
    ColumnLayout columnsOf(CollectionType type) {
        return helpers.columnsOf(type);
    }

    private MapLookupEmitter.Key lookupKeyOf(MapType type) {
        var key = ColumnLayout.ofMap(type, layouts).keyLayout();
        return new MapLookupEmitter.Key(type, key, helpers.typeOf(CollectionHelper.FIND, type));
    }
}
