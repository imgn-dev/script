package be.imgn.script.internal.codegen;

import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;

/// Generates the class of a module (DESIGN.md 3.5): a public final class `script.<module>` with no fields and no
/// constructor, whose static method `$initialize` runs the module's top-level statements. State lives in the VM, never
/// in the class.
public final class ModuleClassEmitter {

    /// The package of every generated class.
    public static final String SCRIPT_PACKAGE = "script";

    private static final MethodTypeDesc INITIALIZER_TYPE = MethodTypeDesc.of(CD_void);
    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    private ModuleClassEmitter() {}

    /// Returns the binary name of the class generated for `moduleName`.
    public static String classNameOf(String moduleName) {
        return SCRIPT_PACKAGE + "." + moduleName;
    }

    /// Returns the class file of `module`.
    public static byte[] emit(BoundModule module) {
        var classDescriptor = ClassDesc.of(classNameOf(module.moduleName()));
        return classFileApi().build(classDescriptor, classBuilder -> emitClass(classBuilder, module));
    }

    /// Returns the Class-File API configured with the class hierarchy of the compiler runtime, which it needs to
    /// compute stack map frames, and which tests also use to verify generated classes.
    public static ClassFile classFileApi() {
        return ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(CompilerRuntime.classHierarchyResolver()));
    }

    private static void emitClass(ClassBuilder classBuilder, BoundModule module) {
        classBuilder
                .withVersion(ClassFile.JAVA_25_VERSION, 0)
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                .with(SourceFileAttribute.of(module.source().name()));
        var statementGroups = ModuleSizeCheck.splitIntoMethods(module.statements());
        if (statementGroups.size() == 1) {
            emitInitializerPart(classBuilder, module, ScriptStacks.INITIALIZER_METHOD_NAME, statementGroups.getFirst());
            return;
        }
        // A large initialiser is split into parts, each small enough for one method, which the initialiser method calls
        // in order.
        var classDescriptor = ClassDesc.of(classNameOf(module.moduleName()));
        for (var partIndex = 0; partIndex < statementGroups.size(); partIndex++) {
            emitInitializerPart(classBuilder, module, partName(partIndex), statementGroups.get(partIndex));
        }
        classBuilder.withMethodBody(ScriptStacks.INITIALIZER_METHOD_NAME, INITIALIZER_TYPE, PUBLIC_STATIC, code -> {
            for (var partIndex = 0; partIndex < statementGroups.size(); partIndex++) {
                code.invokestatic(classDescriptor, partName(partIndex), INITIALIZER_TYPE);
            }
            code.return_();
        });
    }

    private static void emitInitializerPart(
            ClassBuilder classBuilder, BoundModule module, String methodName, List<BoundStatement> statements) {
        classBuilder.withMethodBody(methodName, INITIALIZER_TYPE, PUBLIC_STATIC, code -> {
            var statementEmitter = new StatementEmitter(new EmissionContext(code, module.source()));
            statements.forEach(statementEmitter::emit);
            code.return_();
        });
    }

    /// Returns the name of initialiser part `partIndex`; script stack traces show every part as the module
    /// initialiser.
    private static String partName(int partIndex) {
        return ScriptStacks.INITIALIZER_METHOD_NAME + "$part" + (partIndex + 1);
    }
}
