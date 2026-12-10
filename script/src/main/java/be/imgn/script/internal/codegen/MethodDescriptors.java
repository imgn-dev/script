package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.FunctionSymbol;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;

/// The JVM method types of the functions of the unit being generated (milestone 4 design 7.3, 7.4): each parameter is
/// passed as its scalars, in layout order, so `fn move(p: vec2, speed: f32)` is `move(FFF)`; a compound result is
/// returned as its first scalar, the others through the return registers, so `fn mid(a: vec2, b: vec2) -> vec2` is
/// `mid(FFFF)F`.
final class MethodDescriptors {

    private final Layouts layouts;

    MethodDescriptors(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the layouts of the unit being generated.
    Layouts layouts() {
        return layouts;
    }

    /// Returns the type of the static method `function` compiles to.
    MethodTypeDesc of(FunctionSymbol function) {
        var parameters = new ArrayList<ClassDesc>();
        for (var type : function.parameterTypes()) {
            for (var scalar : layouts.layoutOf(type).scalars()) {
                parameters.add(scalar.jvmClass());
            }
        }
        var returnType = function.returnType();
        var result = Layouts.isCompound(returnType)
                ? layouts.layoutOf(returnType).scalars().getFirst().jvmClass()
                : JvmTypes.descriptorOf(returnType);
        return MethodTypeDesc.of(result, parameters);
    }
}
