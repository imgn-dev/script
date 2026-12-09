package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.constant.ClassDesc;
import java.util.Optional;

/// Generates the static method of a function (design 4): named after the function, `public` if exported and `private`
/// otherwise, with the JVM types of its parameters and return type, and a `MethodParameters` attribute naming its
/// parameters. The parameters take the first local slots, and are described in the `LocalVariableTable` for the whole
/// method.
final class FunctionEmitter {

    private FunctionEmitter() {}

    static void emit(ClassBuilder classBuilder, SourceText source, ClassDesc moduleClass, BoundFunction function) {
        var symbol = function.symbol();
        var access = symbol.exported() ? ClassFile.ACC_PUBLIC : ClassFile.ACC_PRIVATE;
        var parameterInfos = function.parameters().stream()
                .map(parameter -> MethodParameterInfo.ofParameter(Optional.of(parameter.name()), 0))
                .toList();
        classBuilder.withMethod(
                symbol.name(),
                JvmTypes.methodTypeOf(symbol),
                access | ClassFile.ACC_STATIC,
                method -> method.with(MethodParametersAttribute.of(parameterInfos))
                        .withCode(code -> emitBody(code, source, moduleClass, function)));
    }

    private static void emitBody(CodeBuilder code, SourceText source, ClassDesc moduleClass, BoundFunction function) {
        var context = new EmissionContext(code, source, moduleClass, 0);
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
