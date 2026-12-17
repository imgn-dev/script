package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;

/// The JVM method types of the functions of the unit being generated (milestone 4 design 7.3, 7.4): each
/// parameter is passed as its scalars, in layout order, so `fn move(p: vec2, speed: f32)` is `move(FFF)`; a
/// compound result is returned as its first scalar, the others through the return registers, so `fn mid(a:
/// vec2, b: vec2) -> vec2` is `mid(FFFF)F`. A call through a function value (milestone 6 design 2.1) has the
/// same type, its function value first: `fn(vec2, f32)` is `(FunctionValue, FFF)V`.
final class MethodDescriptors {

    private final Layouts layouts;

    MethodDescriptors(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the layouts of the unit being generated.
    Layouts layouts() {
        return layouts;
    }

    /// Returns the type of the static method `function` compiles to; for a coroutine function, its start method
    /// (milestone 10 design 4.1): `(CoroutineStarter, P...)CoroutineHandle`, its parameters scalarised.
    MethodTypeDesc of(FunctionSymbol function) {
        if (function.coroutine()) {
            return MethodTypeDesc.of(
                    CompilerRuntime.COROUTINE_HANDLE,
                    scalarClassesOf(List.of(CompilerRuntime.COROUTINE_STARTER), function.parameterTypes()));
        }
        return MethodTypeDesc.of(
                resultOf(function.returnType()), scalarClassesOf(List.of(), function.parameterTypes()));
    }

    /// Returns the type of a static method of the function type `type`: `(P...)R`, scalarised.
    MethodTypeDesc of(FunctionType type) {
        return MethodTypeDesc.of(resultOf(type.resultType()), scalarClassesOf(List.of(), type.parameterTypes()));
    }

    /// Returns the type of the resume method of a coroutine function (milestone 10 design 4.1): `(CoroutineFrame)I`.
    static MethodTypeDesc resumeType() {
        return MethodTypeDesc.of(ConstantDescs.CD_int, CompilerRuntime.COROUTINE_FRAME);
    }

    /// Returns the type of `MethodHandle.invokeExact` in a call through a value of `type`, the type of the
    /// target of its slot: `(FunctionValue, P...)R`.
    MethodTypeDesc ofValueCall(FunctionType type) {
        var parameters = scalarClassesOf(List.of(CompilerRuntime.FUNCTION_VALUE), type.parameterTypes());
        return MethodTypeDesc.of(resultOf(type.resultType()), parameters);
    }

    /// Returns `leading`, then the JVM classes of the scalars of `types`, in order.
    private List<ClassDesc> scalarClassesOf(List<ClassDesc> leading, List<Type> types) {
        var parameters = new ArrayList<>(leading);
        for (var type : types) {
            for (var scalar : layouts.layoutOf(type).scalars()) {
                parameters.add(scalar.jvmClass());
            }
        }
        return parameters;
    }

    /// Returns the JVM type a method returning `type` returns: its first scalar for a compound type, and `void`
    /// for a compound type without scalars, such as an engine struct without fields.
    private ClassDesc resultOf(Type type) {
        if (!Layouts.isCompound(type)) {
            return JvmTypes.descriptorOf(type);
        }
        var scalars = layouts.layoutOf(type).scalars();
        return scalars.isEmpty() ? ConstantDescs.CD_void : scalars.getFirst().jvmClass();
    }
}
