package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.StackMapFixtures.Base;
import be.imgn.script.internal.codegen.StackMapFixtures.Entity;
import be.imgn.script.internal.codegen.StackMapFixtures.Named;
import be.imgn.script.internal.codegen.StackMapFixtures.Rival;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.runtime.VmRuntime;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapTableAttribute;
import java.lang.invoke.MethodHandles;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/// The stack map frames of generated classes see the restricted class hierarchy of their engine (milestone 3 design
/// 8.1): where two paths meet with values of two declared classes whose only common superclass is undeclared, the
/// frame names [Object], never that superclass, which the sandbox audit would reject and the script class loader
/// could not resolve. The JVM's verifier, which uses the real hierarchy, accepts it, so the classes load and run.
class StackMapHierarchyTest {

    /// `reassigned` merges the two classes in a variable, `chosen` as the value of an `if`: the `let` keeps the
    /// entity's class in its local, so the branches leave an `Entity` and a `Rival` on the stack.
    private static final String MODULE = """
            export fn reassigned(flag: bool, entity: Entity, rival: Rival) -> Named {
                var named: Named = entity;
                if flag { named = rival; }
                return named;
            }
            export fn chosen(flag: bool, entity: Entity, rival: Rival) -> Named {
                let named: Named = entity;
                return if flag { rival } else { named };
            }
            """;

    private static final String BASE = Base.class.getName().replace('.', '/');

    private final Engine engine = Engine.builder()
            .declareClass(Named.class)
            .declareClass(Entity.class)
            .declareClass(Rival.class)
            .build();
    private final Vm vm = engine.newVm(_ -> {});
    private final VmRuntime runtime = ApiAccess.factory().runtimeOf(vm);
    private final JavaClasses javaClasses = runtime.engineState().javaClasses();

    @Test
    void theRealHierarchyWouldNameTheUndeclaredSuperclass() {
        var bytes = compiledBytes();

        var withRealHierarchy = ClassFile.of(
                        ClassFile.ClassHierarchyResolverOption.of(
                                ClassHierarchyResolver.ofClassLoading(MethodHandles.lookup())),
                        ClassFile.StackMapsOption.GENERATE_STACK_MAPS)
                .transformClass(
                        ClassFile.of().parse(bytes), ClassTransform.transformingMethodBodies(CodeTransform.ACCEPT_ALL));

        assertThat(frameClasses(withRealHierarchy, "reassigned")).contains(BASE);
        assertThat(frameClasses(withRealHierarchy, "chosen")).contains(BASE);
    }

    @Test
    void framesNameOnlyClassesTheEngineDeclaresAndObject() {
        var bytes = compiledBytes();

        for (var function : List.of("reassigned", "chosen")) {
            assertThat(frameClasses(bytes, function)).doesNotContain(BASE).contains("java/lang/Object");
        }
        assertThat(ModuleClassEmitter.classFileApi(javaClasses).verify(bytes)).isEmpty();
        assertThat(SandboxAudit.violations(bytes, javaClasses)).isEmpty();
    }

    @Test
    void theMergedValuesLoadAndRun() {
        runtime.install(compiled());
        var entity = new Entity();
        var rival = new Rival();

        assertThat(vm.call("hierarchy", "reassigned", true, entity, rival)).isSameAs(rival);
        assertThat(vm.call("hierarchy", "reassigned", false, entity, rival)).isSameAs(entity);
        assertThat(vm.call("hierarchy", "chosen", true, entity, rival)).isSameAs(rival);
        assertThat(vm.call("hierarchy", "chosen", false, entity, rival)).isSameAs(entity);
    }

    private CompilationResult compiled() {
        var result = Compiler.compile(
                Source.of("hierarchy.script", MODULE),
                "hierarchy",
                runtime.globals().scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return result;
    }

    private byte[] compiledBytes() {
        return compiled().classes().getFirst().classBytes();
    }

    /// Returns the internal names of the classes the stack map frames of the method `methodName` of `classBytes`
    /// name, in locals and on the stack.
    private static Set<String> frameClasses(byte[] classBytes, String methodName) {
        var classes = new TreeSet<String>();
        var methods = ClassFile.of().parse(classBytes).methods().stream()
                .filter(method -> method.methodName().equalsString(methodName))
                .toList();
        for (var method : methods) {
            var table = method.code().flatMap(code -> code.findAttribute(Attributes.stackMapTable()));
            for (var frame : table.map(StackMapTableAttribute::entries).orElse(List.of())) {
                Stream.concat(frame.locals().stream(), frame.stack().stream())
                        .filter(ObjectVerificationTypeInfo.class::isInstance)
                        .map(type ->
                                ((ObjectVerificationTypeInfo) type).className().asInternalName())
                        .forEach(classes::add);
            }
        }
        return classes;
    }
}
