package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundFunction;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.util.Optional;

/// Generates the static method of a function (design 4): named after the function, `public` if exported and `private`
/// otherwise, with the JVM types of its parameters and return type, and a `MethodParameters` attribute naming its
/// parameters. A parameter of a compound type is passed as its scalars (milestone 4 design 7.3), which lowering has
/// made parameters of their own, named like their locals: `p$x`, `p$y`. The parameters take the first local slots,
/// and are described in the `LocalVariableTable` for the whole method.
final class FunctionEmitter {

    private FunctionEmitter() {}

    static void emit(ClassBuilder classBuilder, ClassContext classContext, BoundFunction function) {
        var symbol = function.symbol();
        var access = symbol.exported() ? ClassFile.ACC_PUBLIC : ClassFile.ACC_PRIVATE;
        var parameterInfos = function.parameters().stream()
                .map(parameter -> MethodParameterInfo.ofParameter(Optional.of(parameter.name()), 0))
                .toList();
        classBuilder.withMethod(
                symbol.name(),
                classContext.descriptors().of(symbol),
                access | ClassFile.ACC_STATIC,
                method -> method.with(MethodParametersAttribute.of(parameterInfos))
                        .withCode(code -> emitBody(code, classContext, function)));
    }

    private static void emitBody(CodeBuilder code, ClassContext classContext, BoundFunction function) {
        var context = classContext.newMethodContext(code);
        var slots = context.slots();
        slots.enterBlock();
        for (var parameter : function.parameters()) {
            slots.declare(parameter);
            slots.startScope(parameter);
        }
        new StatementEmitter(context).controlFlow().emitBlock(function.body());
        // Only a function without a return type can reach the end of its body (design 4).
        if (function.body().completesNormally()) {
            code.return_();
        }
        slots.exitBlock();
    }
}
