package be.imgn.script.internal.lowering;

import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Which exported functions the host calls through a host bridge (milestone 4 design 8.3): those whose compound
/// types are all structs with a primary record, at least one. Any other compound type (a sum type, an `Option`,
/// a `Result`, a struct the module declares, or a built-in struct no record is mapped to), and any collection
/// type (milestone 5 design 9), function type or `Subscription` (milestone 6 design 10.1), makes a function
/// impossible to bridge: the host calls such a function through conversions if every type can cross (design
/// 5.19), and cannot call it otherwise. A struct holding a collection is one the module declares, since an
/// engine's structs hold only Java values.
public final class HostBridges {

    private HostBridges() {}

    /// Returns the first type of the signature of `function`, in parameter order, then its result, that the
    /// host can neither pass nor receive: a collection, a function type or `Subscription` (milestone 6 design
    /// 10.1), or a compound type that is not a struct with a primary record in `records`; `null` if it has none.
    /// A coroutine function's is `Coroutine`, the handle its start returns (milestone 10 design 2.5): only script
    /// code starts it.
    public static @Nullable Type typeWithoutRecord(FunctionSymbol function, StructRecords records) {
        if (function.coroutine()) {
            return CoroutineType.COROUTINE;
        }
        for (var type : signatureTypesOf(function)) {
            if (type instanceof CountedType
                    || type == SubscriptionType.SUBSCRIPTION
                    || (Layouts.isCompound(type) && primaryRecordOf(type, records) == null)) {
                return type;
            }
        }
        return null;
    }

    /// Returns the first type of the signature of `function`, in parameter order, then its result, that the host
    /// can neither pass nor receive even converted (design 5.19): a function type, a `Subscription`, a `Result`, a
    /// struct without a primary record in `records`, an enum whose variants have fields, a map as a parameter, or
    /// a collection or an `Option` of one of those. A coroutine function's is `Coroutine`. `null` if it has none.
    public static @Nullable Type typeThatCannotCross(FunctionSymbol function, StructRecords records) {
        if (function.coroutine()) {
            return CoroutineType.COROUTINE;
        }
        for (var type : function.parameterTypes()) {
            if (!crosses(type, true, records)) {
                return type;
            }
        }
        var result = function.returnType();
        return result == BuiltinType.UNIT || crosses(result, false, records) ? null : result;
    }

    /// Returns whether a value of `type` crosses converted, as a parameter if `parameter`, or as a result.
    private static boolean crosses(Type type, boolean parameter, StructRecords records) {
        return switch (type) {
            case BuiltinType builtin -> builtin != BuiltinType.UNIT && builtin != BuiltinType.ERROR;
            case JavaClassType _ -> true;
            case StructType _ -> primaryRecordOf(type, records) != null;
            case SumType(var symbol) ->
                symbol.variants().stream().allMatch(variant -> variant.fields().isEmpty());
            case MapType(var key, var value) ->
                !parameter && crosses(key, false, records) && crosses(value, false, records);
            default -> {
                var inner = wrappedType(type);
                yield inner != null && crosses(inner, parameter, records);
            }
        };
    }

    /// Returns the type a nullable type, an `Option`, a list or an array wraps; `null` for any other type.
    private static @Nullable Type wrappedType(Type type) {
        return switch (type) {
            case NullableType(var base) -> base;
            case OptionType(var value) -> value;
            case ListType(var element) -> element;
            case ArrayType(var element) -> element;
            default -> null;
        };
    }

    /// Returns whether the host calls the exported function `function` through a host bridge: it has a compound
    /// type, and each of them is a struct with a primary record in `records`.
    static boolean isBridged(FunctionSymbol function, StructRecords records) {
        if (typeWithoutRecord(function, records) != null) {
            return false;
        }
        for (var type : signatureTypesOf(function)) {
            if (Layouts.isCompound(type)) {
                return true;
            }
        }
        return false;
    }

    /// Returns the primary record of `type` in `records`, or `null` if it is not a struct or has none.
    static @Nullable Class<? extends Record> primaryRecordOf(Type type, StructRecords records) {
        if (type instanceof StructType(var symbol)) {
            return records.primaryRecord(symbol).map(StructRecord::record).orElse(null);
        }
        return null;
    }

    /// Returns the parameter types of `function`, in order, then its return type.
    private static List<Type> signatureTypesOf(FunctionSymbol function) {
        var types = new ArrayList<>(function.parameterTypes());
        types.add(function.returnType());
        return types;
    }
}
