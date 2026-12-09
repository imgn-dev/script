package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.FunctionSymbol;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;

/// The JVM method types of the functions of the unit being generated (milestone 4 design 7.3): each parameter is
/// passed as its scalars, in layout order, so `fn move(p: vec2, speed: f32)` is `move(FFF)`.
final class MethodDescriptors {

    private final Layouts layouts;

    MethodDescriptors(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Returns the type of the static method `function` compiles to.
    ///
    /// @throws IllegalStateException if the function returns a compound value, which is not compiled yet
    MethodTypeDesc of(FunctionSymbol function) {
        var parameters = new ArrayList<ClassDesc>();
        for (var type : function.parameterTypes()) {
            for (var scalar : layouts.layoutOf(type).scalars()) {
                parameters.add(scalar.jvmClass());
            }
        }
        var returnType = function.returnType();
        if (Layouts.isCompound(returnType)) {
            throw new IllegalStateException(
                    "not lowered: function '" + function.name() + "' returns a '" + returnType.displayName() + "'");
        }
        return MethodTypeDesc.of(JvmTypes.descriptorOf(returnType), parameters);
    }
}
