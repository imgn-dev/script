package be.imgn.script.internal.codegen;

import be.imgn.script.internal.codegen.ModuleClassEmitter.EmittedModule;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundSnippet;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/// Generates the class of a snippet (milestone 2 design 6.2): a public final class `script.$snippet` with no
/// fields and no constructor, whose public static method `$snippet` runs the snippet and returns its result, or
/// nothing without one, and a static method per direct lambda (milestone 6 design 2.2). Like a module's, its
/// code reaches the VM's objects through the unit's linkage list.
public final class SnippetClassEmitter {

    /// The binary name of every snippet's class; each snippet has a class loader of its own.
    public static final String CLASS_NAME = ModuleClassEmitter.classNameOf(ScriptStacks.SNIPPET_METHOD_NAME);

    private SnippetClassEmitter() {}

    /// Returns the class of `snippet`, compiled for an engine declaring `javaClasses`, and its linkage list.
    ///
    /// @throws IllegalStateException if the code of `snippet` has dead code, which lowering should have removed
    /// @throws IllegalArgumentException if the class exceeds a JVM limit
    public static EmittedModule emit(BoundSnippet snippet, JavaClasses javaClasses) {
        var linkage = new LinkageTable();
        var classBytes = ModuleClassEmitter.build(
                CLASS_NAME, "a snippet", javaClasses, classBuilder -> emitClass(classBuilder, snippet, linkage));
        return new EmittedModule(
                new GeneratedClass(CLASS_NAME, classBytes), linkage.requests(), linkage.valueCallTypes());
    }

    private static void emitClass(ClassBuilder classBuilder, BoundSnippet snippet, LinkageTable linkage) {
        classBuilder
                .withVersion(ClassFile.JAVA_25_VERSION, 0)
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                .with(SourceFileAttribute.of(snippet.source().name()));
        var layouts = new Layouts();
        var classContext = new ClassContext(
                ScriptStacks.SNIPPET_NAME,
                snippet.source(),
                ClassDesc.of(CLASS_NAME),
                linkage,
                new MethodDescriptors(layouts),
                new CollectionHelpers(layouts));
        for (var function : snippet.functions()) {
            FunctionEmitter.emit(classBuilder, classContext, function);
        }
        var methodType = MethodTypeDesc.of(JvmTypes.descriptorOf(snippet.resultType()));
        var body = snippet.body();
        classBuilder.withMethodBody(
                ScriptStacks.SNIPPET_METHOD_NAME, methodType, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                    var context = classContext.newMethodContext(code);
                    // The first instruction gets the snippet's first line, so that every frame of the method has one.
                    context.markLine(body.span());
                    context.slots().enterBlock();
                    CleanupHandlerEmitter.emit(context, body, () -> {
                        new StatementEmitter(context).controlFlow().emitBlock(body);
                        // A body that cannot complete normally, such as `while true { }`, needs no return.
                        if (body.completesNormally()) {
                            code.return_(JvmTypes.typeKindOf(snippet.resultType()));
                        }
                    });
                    context.slots().exitBlock();
                });
        classContext.collectionHelpers().emitAll(classBuilder, classContext.moduleClass(), classContext.descriptors());
    }
}
