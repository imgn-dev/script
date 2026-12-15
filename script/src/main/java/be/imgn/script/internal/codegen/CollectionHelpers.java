package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The helpers of the collection types a unit uses (milestone 5 design 5.3), private static methods of its class:
/// `$find$n` and `$slot$n` of a map type ([MapLookupEmitter]), `$equals$n` ([EqualityHelperEmitter]) and `$text$n`
/// ([TextHelperEmitter]) of any collection type. `n` numbers the collection types in the order of their first use
/// in the unit, so the same source gives the same bytes; a helper's use is its call, or a call from another helper.
///
/// A helper is requested with the helpers it calls: `$slot$n` calls `$find$n`; a map's `$equals$n` calls its
/// `$find$n`; `$equals$n` calls the `$equals$m` of each collection type its elements hold by value, and `$text$n`
/// the `$text$m` of its elements when they are collections. The class emitter writes them all once every method of
/// the unit is emitted. They have no line numbers: [ScriptStacks] leaves their frames out.
final class CollectionHelpers {

    private static final int PRIVATE_STATIC = ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC;

    private final Layouts layouts;

    /// The collection types, in the order of their numbers.
    private final List<CollectionType> types = new ArrayList<>();

    /// The number of each collection type, from 1. Only looked up, never iterated.
    private final Map<CollectionType, Integer> numbers = new HashMap<>();

    /// The helpers requested. Only looked up, never iterated.
    private final Set<Request> requested = new HashSet<>();

    CollectionHelpers(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the name of `helper` of `type`, requesting it and the helpers it calls, and numbering the types they
    /// are of at their first use.
    String nameOf(CollectionHelper helper, CollectionType type) {
        request(new Request(helper, type));
        return prefixOf(helper) + numbers.get(type);
    }

    /// Returns the method type of `helper` of `type`: `(MapStorage, key scalars...)I` for `$find$n` and `$slot$n`,
    /// `(S, S)Z` for `$equals$n` and `(S)String` for `$text$n`, `S` being the type's storage class.
    MethodTypeDesc typeOf(CollectionHelper helper, CollectionType type) {
        var storageClass = JvmTypes.descriptorOf(type);
        return switch (helper) {
            case FIND, SLOT -> lookupTypeOf((MapType) type);
            case EQUALS -> MethodTypeDesc.of(ConstantDescs.CD_boolean, storageClass, storageClass);
            case TEXT -> MethodTypeDesc.of(ConstantDescs.CD_String, storageClass);
        };
    }

    /// Returns how many helpers were requested.
    int count() {
        return requested.size();
    }

    /// Adds to `classBuilder`, the class `classContext` describes, every helper requested, by the number of its
    /// type, then in the order of [CollectionHelper]; in a metered compile, their loops charge the meter.
    void emitAll(ClassBuilder classBuilder, ClassContext classContext) {
        var moduleClass = classContext.moduleClass();
        var meter = classContext.metering() == null ? null : classContext.linkage();
        var unit = new HelperUnit(this, layouts, moduleClass, classContext.descriptors(), meter);
        for (var type : types) {
            for (var helper : CollectionHelper.values()) {
                if (requested.contains(new Request(helper, type))) {
                    var methodType = typeOf(helper, type);
                    classBuilder.withMethodBody(
                            nameOf(helper, type), methodType, PRIVATE_STATIC, code -> unit.emit(code, helper, type));
                }
            }
        }
    }

    /// Requests `first` and, transitively, every helper it calls.
    private void request(Request first) {
        var pending = new ArrayDeque<Request>();
        pending.push(first);
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (!requested.add(next)) {
                continue;
            }
            numbers.computeIfAbsent(next.type(), this::nextNumber);
            pending.addAll(calledBy(next));
        }
    }

    private int nextNumber(CollectionType type) {
        types.add(type);
        return types.size();
    }

    /// Returns the helpers that `request`'s helper calls.
    private static List<Request> calledBy(Request request) {
        var type = request.type();
        return switch (request.helper()) {
            case FIND -> List.of();
            case SLOT -> List.of(new Request(CollectionHelper.FIND, type));
            case EQUALS -> calledByEquals(type);
            case TEXT ->
                type.elementType() instanceof CollectionType element
                        ? List.of(new Request(CollectionHelper.TEXT, element))
                        : List.of();
        };
    }

    /// Returns the helpers `$equals$n` of `type` calls: a map's `$find$n`, and the `$equals$m` of each collection
    /// type its elements hold by value.
    private static List<Request> calledByEquals(CollectionType type) {
        var called = new ArrayList<Request>();
        if (type instanceof MapType) {
            called.add(new Request(CollectionHelper.FIND, type));
        }
        for (var held : collectionsHeldBy(type.elementType())) {
            called.add(new Request(CollectionHelper.EQUALS, held));
        }
        return called;
    }

    /// Returns the collection types a value of `type` holds by value: itself if it is one, the collections of the
    /// fields of a struct, a sum type, an `Option` or a `Result`, at any depth. Values hold no value of their
    /// own type (E0257), so the walk ends.
    static List<CollectionType> collectionsHeldBy(Type type) {
        var held = new ArrayList<CollectionType>();
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case CollectionType collection -> held.add(collection);
                case StructType struct -> struct.symbol().fields().forEach(field -> pending.push(field.type()));
                case SumType sum -> pushVariantFields(sum, pending);
                case OptionType option -> pushVariantFields(option, pending);
                case ResultType result -> pushVariantFields(result, pending);
                default -> {
                    // A scalar holds no collection.
                }
            }
        }
        return held;
    }

    private static void pushVariantFields(Type type, ArrayDeque<Type> pending) {
        for (var tag = 0; tag < BuiltinVariants.variantCount(type); tag++) {
            BuiltinVariants.fieldsOf(type, tag).forEach(field -> pending.push(field.type()));
        }
    }

    /// Returns the method type of the lookup helpers of `type`: `(MapStorage, key scalars...)I`.
    private MethodTypeDesc lookupTypeOf(MapType type) {
        var parameters = new ArrayList<ClassDesc>();
        parameters.add(CompilerRuntime.MAP_STORAGE);
        for (var scalar : layouts.layoutOf(type.keyType()).scalars()) {
            parameters.add(JvmTypes.descriptorOf(scalar.type()));
        }
        return MethodTypeDesc.of(ConstantDescs.CD_int, parameters);
    }

    /// Returns the columns of the elements of `type`, or of a map's entries.
    ColumnLayout columnsOf(CollectionType type) {
        return type instanceof MapType map
                ? ColumnLayout.ofMap(map, layouts)
                : ColumnLayout.of(type.elementType(), layouts);
    }

    private static String prefixOf(CollectionHelper helper) {
        return switch (helper) {
            case FIND -> ScriptStacks.FIND_HELPER_PREFIX;
            case SLOT -> ScriptStacks.SLOT_HELPER_PREFIX;
            case EQUALS -> ScriptStacks.EQUALS_HELPER_PREFIX;
            case TEXT -> ScriptStacks.TEXT_HELPER_PREFIX;
        };
    }

    /// A helper of a collection type.
    private record Request(CollectionHelper helper, CollectionType type) {}
}
