package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.MapType;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;

/// What the emitters of a unit's collection helpers share (milestone 5 design 5.3): the unit's helpers, its layouts,
/// its class and its functions' method types, through which a helper calls another, or a `toString`.
///
/// @param helpers the unit's helpers, which name the helpers called
/// @param layouts the unit's layouts
/// @param moduleClass the unit's class, which holds the helpers and the functions
/// @param descriptors the method types of the unit's functions
record HelperUnit(CollectionHelpers helpers, Layouts layouts, ClassDesc moduleClass, MethodDescriptors descriptors) {

    /// Emits the body of `helper` of `type` into `code`.
    void emit(CodeBuilder code, CollectionHelper helper, CollectionType type) {
        if (helper == CollectionHelper.FIND) {
            MapLookupEmitter.emitFind(code, lookupKeyOf((MapType) type));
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

    /// Returns the columns of the elements of `type`, or of a map's entries: its key's, then its value's.
    ColumnLayout columnsOf(CollectionType type) {
        return helpers.columnsOf(type);
    }

    private MapLookupEmitter.Key lookupKeyOf(MapType type) {
        var key = ColumnLayout.ofMap(type, layouts).keyLayout();
        return new MapLookupEmitter.Key(type, key, helpers.typeOf(CollectionHelper.FIND, type));
    }
}
