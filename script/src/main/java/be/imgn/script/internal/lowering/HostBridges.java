package be.imgn.script.internal.lowering;

import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Which exported functions the host calls through a host bridge (milestone 4 design 8.3): those whose compound
/// types are all structs with a primary record, at least one. Any other compound type (a sum type, an `Option`,
/// a `Result`, a struct the module declares, or a built-in struct no record is mapped to), and any collection
/// type (milestone 5 design 9), function type or `Subscription` (milestone 6 design 10.1), makes a function
/// impossible to call from the host. A struct holding a collection is one the module declares, since an engine's
/// structs hold only
/// Java values.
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
