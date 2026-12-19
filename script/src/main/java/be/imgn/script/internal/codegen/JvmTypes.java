package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.JavaPrimitiveType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NeverType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.Map;

/// The JVM types of script types: `i32` is `int`, `f32` is `float`, `bool` is `boolean`, `string` is `String`,
/// and unit is `void` as a return type. A Java class type is its class, a nullable type its base's JVM type, an
/// opaque type its class, a Java primitive type its primitive, and the type of `null` is `Object` (milestone 3
/// design 7.3). An array or a list is a `ColumnStorage`, a map a `MapStorage` (milestone 5 design 2.2), a
/// function type a `FunctionValue` (milestone 6 design 2.1). An expression of type `never` leaves nothing on
/// the stack, as its end is never reached: its JVM type is `void`.
///
/// A class that the host opened through a lookup, which generated code cannot name, is its carrier, [Object]
/// ([HostLookups#carrierOf(Class)]), as a Java class type and as an opaque type (a record object).
final class JvmTypes {

    private static final Map<Type, ClassDesc> DESCRIPTORS = Map.of(
            BuiltinType.I32, ConstantDescs.CD_int,
            BuiltinType.I64, ConstantDescs.CD_long,
            BuiltinType.F32, ConstantDescs.CD_float,
            BuiltinType.BOOL, ConstantDescs.CD_boolean,
            BuiltinType.STRING, ConstantDescs.CD_String,
            BuiltinType.UNIT, ConstantDescs.CD_void);

    private JvmTypes() {}

    static ClassDesc descriptorOf(Type type) {
        return switch (type) {
            case BuiltinType builtin -> builtinDescriptorOf(builtin);
            case JavaClassType(var declaredClass) -> describe(HostLookups.carrierOf(declaredClass.javaClass()));
            case NullableType(var base) -> descriptorOf(base);
            case OpaqueType(var opaqueClass) -> describe(HostLookups.carrierOf(opaqueClass));
            case CountedType counted -> countedDescriptorOf(counted);
            case SubscriptionType _ -> CompilerRuntime.SUBSCRIPTION;
            case CoroutineType _ -> CompilerRuntime.COROUTINE_HANDLE;
            case JavaPrimitiveType(var kind) -> describe(kind.javaClass());
            case NullType _ -> ConstantDescs.CD_Object;
            case NeverType _ -> ConstantDescs.CD_void;
            case StructType _, SumType _, OptionType _, ResultType _ -> throw notLowered(type);
        };
    }

    /// Returns the class of the counted objects of `type`: a map's storage, an array's or a list's, or a function
    /// value.
    private static ClassDesc countedDescriptorOf(CountedType type) {
        return switch (type) {
            case MapType _ -> CompilerRuntime.MAP_STORAGE;
            case CollectionType _ -> CompilerRuntime.COLUMN_STORAGE;
            case FunctionType _ -> CompilerRuntime.FUNCTION_VALUE;
        };
    }

    private static ClassDesc builtinDescriptorOf(BuiltinType type) {
        var descriptor = DESCRIPTORS.get(type);
        if (descriptor == null) {
            throw new IllegalStateException("no JVM type for " + type.displayName());
        }
        return descriptor;
    }

    /// Returns the error for a compound type reaching code generation: lowering takes every value of a struct, sum,
    /// `Option` or `Result` type apart into its scalars first (milestone 4 design 7.5).
    private static IllegalStateException notLowered(Type type) {
        return new IllegalStateException("not lowered: " + type.displayName());
    }

    static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    /// Returns the descriptor of a call of a host function of `signature`: its JVM type, which names the record
    /// class through which each struct crosses (milestone 4 design 8.2), each class that needs a lookup as its
    /// carrier.
    static MethodTypeDesc methodTypeOf(FunctionSignature signature) {
        return HostLookups.carrierType(signature.methodType())
                .describeConstable()
                .orElseThrow();
    }

    /// Returns how the JVM loads, stores and returns a value of `type`.
    static TypeKind typeKindOf(Type type) {
        return switch (type) {
            case BuiltinType.F32 -> TypeKind.FLOAT;
            case BuiltinType.I64 -> TypeKind.LONG;
            case BuiltinType.UNIT -> TypeKind.VOID;
            case BuiltinType.STRING -> TypeKind.REFERENCE;
            case BuiltinType _ -> TypeKind.INT;
            case JavaPrimitiveType(var kind) -> TypeKind.from(describe(kind.javaClass()));
            case JavaClassType _,
                    NullableType _,
                    OpaqueType _,
                    NullType _,
                    CountedType _,
                    SubscriptionType _,
                    CoroutineType _ -> TypeKind.REFERENCE;
            case NeverType _ -> TypeKind.VOID;
            case StructType _, SumType _, OptionType _, ResultType _ -> throw notLowered(type);
        };
    }
}
