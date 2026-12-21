package be.imgn.script.internal.codegen;

import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.internal.compiler.CanonicalSyntax;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.function.Consumer;

/// Generates the class of a module (`docs/design/03-05-emitter.md` 3.5): a public final class `script.<module>`
/// with no fields and no constructor, whose static method `$initialize` runs the module's top-level statements,
/// with one static method per function ([FunctionEmitter]), and one private static method `$init$<name>` per module
/// variable that computes its initial value (design 2.4). State lives in the VM, never in the class: the code
/// reaches the VM's objects through the unit's linkage list, built while the class is generated.
public final class ModuleClassEmitter {

    /// The package of every generated class.
    public static final String SCRIPT_PACKAGE = "script";

    private static final MethodTypeDesc INITIALIZER_TYPE = MethodTypeDesc.of(CD_void);
    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
    private static final int PRIVATE_STATIC = ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC;

    /// Part of the message of the Class-File API when it cannot compute a stack map frame for dead code.
    private static final String DEAD_CODE = "dead code";

    private ModuleClassEmitter() {}

    /// Returns the binary name of the class generated for `moduleName`.
    public static String classNameOf(String moduleName) {
        return SCRIPT_PACKAGE + "." + moduleName;
    }

    /// Returns the type of the method the function `function` of a module compiles to (milestone 4 design 7.3):
    /// its parameters as their scalars, a compound result as its first scalar.
    public static MethodTypeDesc methodTypeOf(FunctionSymbol function) {
        return new MethodDescriptors(new Layouts()).of(function);
    }

    /// Returns the type of a static method of the function type `type`, `(P...)R`, its parameters as their
    /// scalars, a compound result as its first scalar: a published function's, or, for a type without
    /// parameters, the initialiser method `$init$name` of a module variable of the result type.
    public static MethodTypeDesc methodTypeOf(FunctionType type) {
        return new MethodDescriptors(new Layouts()).of(type);
    }

    /// Returns the type of the method of a lambda of type `type` that has a value form (milestone 6 design
    /// 2.1): `(FunctionValue, P...)R`, its parameters as their scalars, a compound result as its first scalar.
    public static MethodTypeDesc valueCallTypeOf(FunctionType type) {
        return new MethodDescriptors(new Layouts()).ofValueCall(type);
    }

    /// Returns the type of the module initialiser `$initialize`: no parameter, no result.
    public static MethodTypeDesc initializerType() {
        return INITIALIZER_TYPE;
    }

    /// Returns the class of `module`, compiled for an engine declaring `javaClasses`, and its linkage list.
    ///
    /// @throws IllegalStateException if the code of `module` has dead code, which lowering should have removed
    /// @throws IllegalArgumentException if the class exceeds a JVM limit
    public static EmittedModule emit(BoundModule module, JavaClasses javaClasses) {
        return emit(module, javaClasses, false);
    }

    /// Returns the class of `module`, compiled for an engine declaring `javaClasses`, metered if `metered`
    /// (milestone 8 design 4.2), and its linkage list.
    ///
    /// @throws IllegalStateException if the code of `module` has dead code, which lowering should have removed
    /// @throws IllegalArgumentException if the class exceeds a JVM limit
    public static EmittedModule emit(BoundModule module, JavaClasses javaClasses, boolean metered) {
        var className = classNameOf(module.moduleName());
        var linkage = new LinkageTable();
        var classBytes = build(
                className,
                "module '" + module.moduleName() + "'",
                javaClasses,
                classBuilder -> emitClass(classBuilder, module, linkage, metered));
        return new EmittedModule(
                new GeneratedClass(className, classBytes, module.source()),
                linkage.requests(),
                linkage.valueCallTypes());
    }

    /// Builds the class `className` of a unit, which `unit` describes in messages, with `classBody`, for an engine
    /// declaring `javaClasses`.
    ///
    /// @throws IllegalStateException if the code has dead code, which lowering should have removed
    /// @throws IllegalArgumentException if the class exceeds a JVM limit
    static byte[] build(String className, String unit, JavaClasses javaClasses, Consumer<ClassBuilder> classBody) {
        try {
            return LinkSites.build(classFileApi(javaClasses), ClassDesc.of(className), classBody);
        } catch (IllegalArgumentException exception) {
            // The Class-File API reports dead code and JVM limits with the same exception type; only its message
            // tells them apart. Dead code is a compiler bug, which must not pass for a module that is too large.
            var message = exception.getMessage();
            if (message != null && message.contains(DEAD_CODE)) {
                throw new IllegalStateException("lowering left dead code in " + unit, exception);
            }
            throw exception;
        }
    }

    /// Returns the Class-File API configured with the class hierarchy of an engine declaring `javaClasses`, from
    /// which it computes stack map frames, and which tests also use to verify generated classes: restricted to the
    /// classes generated code may name (milestone 3 design 8.1), without a fallback to looking classes up, so a
    /// frame never names an undeclared class.
    ///
    /// Dead code is kept, so the API rejects it when it computes the stack maps: lowering removes every instruction
    /// that cannot run (design 9.3), and patching dead code would hide a disagreement between the checker and
    /// lowering behind an `athrow` whose stack map names `Throwable`, which the sandbox audit rejects.
    public static ClassFile classFileApi(JavaClasses javaClasses) {
        return ClassFile.of(
                ClassFile.ClassHierarchyResolverOption.of(javaClasses.classHierarchyResolver()),
                ClassFile.DeadCodeOption.KEEP_DEAD_CODE);
    }

    private static void emitClass(
            ClassBuilder classBuilder, BoundModule module, LinkageTable linkage, boolean metered) {
        classBuilder
                .withVersion(ClassFile.JAVA_25_VERSION, 0)
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                .with(SourceFileAttribute.of(module.source().name()));
        var moduleClass = ClassDesc.of(classNameOf(module.moduleName()));
        var layouts = new Layouts();
        var classContext = new ClassContext(
                module.moduleName(),
                module.source(),
                moduleClass,
                linkage,
                new MethodDescriptors(layouts),
                new CollectionHelpers(layouts),
                metered ? new MeteringPlan(module.functions(), module.statements()) : null,
                null);
        for (var function : module.functions()) {
            var frame = function.frame();
            if (frame != null) {
                CoroutineEmitter.emit(classBuilder, classContext, function, frame);
            } else {
                FunctionEmitter.emit(classBuilder, classContext, function);
            }
            var symbol = function.symbol();
            var eventPath = symbol.eventPath();
            if (eventPath != null) {
                // Never loaded: installation registers the handler's value once the initialiser returns.
                linkage.indexOf(new LinkageRequest.DeclaredHandler(
                        CanonicalSyntax.identityOf(module.moduleName(), symbol),
                        eventPath,
                        symbol.methodName(),
                        methodTypeOf(symbol)));
            }
        }
        for (var statement : module.statements()) {
            if (statement instanceof BoundStatement.ModuleVariableDeclaration declaration) {
                emitVariableInitializer(classBuilder, classContext, declaration);
            }
        }
        emitInitializer(classBuilder, classContext, module);
        // The helpers come last: the unit's methods number the map types they use.
        classContext.collectionHelpers().emitAll(classBuilder, classContext);
    }

    /// Emits the module initialiser `$initialize`.
    private static void emitInitializer(ClassBuilder classBuilder, ClassContext classContext, BoundModule module) {
        var statementGroups = ModuleSizeCheck.splitIntoMethods(module.statements(), classContext.metering() != null);
        if (statementGroups.size() == 1) {
            emitInitializerPart(
                    classBuilder, classContext, ScriptStacks.INITIALIZER_METHOD_NAME, statementGroups.getFirst());
            return;
        }
        // A large initialiser is split into parts, each small enough for one method, which the initialiser method calls
        // in order.
        for (var partIndex = 0; partIndex < statementGroups.size(); partIndex++) {
            emitInitializerPart(classBuilder, classContext, partName(partIndex), statementGroups.get(partIndex));
        }
        classBuilder.withMethodBody(ScriptStacks.INITIALIZER_METHOD_NAME, INITIALIZER_TYPE, PUBLIC_STATIC, code -> {
            for (var partIndex = 0; partIndex < statementGroups.size(); partIndex++) {
                code.invokestatic(classContext.moduleClass(), partName(partIndex), INITIALIZER_TYPE);
            }
            code.return_();
        });
    }

    /// Emits the method `$init$<name>` of a module variable: it evaluates the initialiser and returns its value. The
    /// module initialiser calls it at the declaration's place (design 2.4).
    private static void emitVariableInitializer(
            ClassBuilder classBuilder,
            ClassContext classContext,
            BoundStatement.ModuleVariableDeclaration declaration) {
        var variable = declaration.variable();
        var methodName = VariableEmitter.initializerName(variable);
        var methodType = VariableEmitter.initializerType(variable);
        classBuilder.withMethodBody(methodName, methodType, PRIVATE_STATIC, code -> {
            var context = classContext.newMethodContext(code);
            var initializer = declaration.initializer();
            context.markLine(initializer.span());
            context.slots().enterBlock();
            CleanupHandlerEmitter.emit(context, initializer, () -> {
                new StatementEmitter(context).expressions().emit(initializer);
                code.return_(JvmTypes.typeKindOf(variable.type()));
            });
            context.slots().exitBlock();
        });
    }

    private static void emitInitializerPart(
            ClassBuilder classBuilder, ClassContext classContext, String methodName, List<BoundStatement> statements) {
        classBuilder.withMethodBody(methodName, INITIALIZER_TYPE, PUBLIC_STATIC, code -> {
            var context = classContext.newMethodContext(code);
            var statementEmitter = new StatementEmitter(context);
            var metering = classContext.metering();
            if (metering != null) {
                if (!statements.isEmpty()) {
                    context.markLine(statements.getFirst().span());
                }
                context.enterMeter(metering.entryWeight(statements), metering.depthWeight(statements));
            }
            context.slots().enterBlock();
            CleanupHandlerEmitter.emit(context, statements, () -> {
                statements.forEach(statementEmitter::emit);
                // After a statement that cannot complete, such as `while true { }`, a return could never run.
                if (statements.stream().allMatch(BoundStatement::completesNormally)) {
                    context.leaveMeter();
                    code.return_();
                }
            });
            context.slots().exitBlock();
        });
    }

    /// Returns the name of initialiser part `partIndex`; script stack traces show every part as the module
    /// initialiser.
    private static String partName(int partIndex) {
        return ScriptStacks.INITIALIZER_METHOD_NAME + ScriptStacks.INITIALIZER_PART_INFIX + (partIndex + 1);
    }

    /// The generated class of a module and its linkage list.
    ///
    /// @param moduleClass the class
    /// @param linkage the VM objects its code uses, in the order of the indices its linkage constants hold
    /// @param valueCallTypes the method types of its calls through function values (milestone 6 design 2.3)
    public record EmittedModule(
            GeneratedClass moduleClass, List<LinkageRequest> linkage, List<MethodTypeDesc> valueCallTypes) {

        public EmittedModule {
            linkage = List.copyOf(linkage);
            valueCallTypes = List.copyOf(valueCallTypes);
        }
    }
}
