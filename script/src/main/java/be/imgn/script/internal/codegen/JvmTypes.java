package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.Map;

/// The JVM types of script types: `i32` is `int`, `f32` is `float`, `bool` is `boolean`, `string` is `String`, and
/// unit is `void` as a return type.
final class JvmTypes {

    private static final Map<Type, ClassDesc> DESCRIPTORS = Map.of(
            BuiltinType.I32, ConstantDescs.CD_int,
            BuiltinType.F32, ConstantDescs.CD_float,
            BuiltinType.BOOL, ConstantDescs.CD_boolean,
            BuiltinType.STRING, ConstantDescs.CD_String,
            BuiltinType.UNIT, ConstantDescs.CD_void);

    private JvmTypes() {}

    static ClassDesc descriptorOf(Type type) {
        var descriptor = DESCRIPTORS.get(type);
        if (descriptor == null) {
            throw new IllegalStateException("no JVM type for " + type.displayName());
        }
        return descriptor;
    }

    /// Returns the descriptor of the static method a function compiles to.
    static MethodTypeDesc methodTypeOf(FunctionSymbol function) {
        var parameters =
                function.parameterTypes().stream().map(JvmTypes::descriptorOf).toList();
        return MethodTypeDesc.of(descriptorOf(function.returnType()), parameters);
    }

    /// Returns the descriptor of a call of a host function of `signature`.
    static MethodTypeDesc methodTypeOf(FunctionSignature signature) {
        var parameters =
                signature.parameterTypes().stream().map(JvmTypes::descriptorOf).toList();
        return MethodTypeDesc.of(descriptorOf(signature.returnType()), parameters);
    }

    /// Returns how the JVM loads, stores and returns a value of `type`.
    static TypeKind typeKindOf(Type type) {
        if (type == BuiltinType.F32) {
            return TypeKind.FLOAT;
        }
        if (type == BuiltinType.UNIT) {
            return TypeKind.VOID;
        }
        return type == BuiltinType.STRING ? TypeKind.REFERENCE : TypeKind.INT;
    }
}
