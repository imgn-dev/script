package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The JVM mapping of the types of Java values (milestone 3 design 7.3): descriptors, local variables, module
/// variables in a `ReferenceCell` with a cast after each read, and reference equality. The classes are compiled
/// against a global scope declaring [TypeFixtures]' classes and verified, not loaded: running scripts of declared
/// classes is the script suite's part.
class JavaTypeEmissionTest {

    private static final String ENTITY = "Lbe/imgn/script/internal/semantics/TypeFixtures$Entity;";
    private static final String HERO = "Lbe/imgn/script/internal/semantics/TypeFixtures$Hero;";
    private static final String NAMED = "Lbe/imgn/script/internal/semantics/TypeFixtures$Named;";
    private static final String STRING = "Ljava/lang/String;";
    private static final String REFERENCE_CELL = "Lbe/imgn/script/internal/runtime/support/ReferenceCell;";

    private static final GlobalScope GLOBALS = declaring();

    @Test
    void functionsTakeAndReturnTheirClasses() {
        var model = compile("fn f(hero: Hero, target: Entity?, name: string?) -> Named { return hero; }");

        var function = method(model, "f");
        assertThat(function.methodType().stringValue()).isEqualTo("(" + HERO + ENTITY + STRING + ")" + NAMED);
        assertThat(localVariables(function)).containsExactly("hero:" + HERO, "target:" + ENTITY, "name:" + STRING);
        assertThat(opcodes(function)).containsExactly(Opcode.ALOAD_0, Opcode.ARETURN);
    }

    @Test
    void localsOfJavaTypesAreReferences() {
        var model = compile("fn f(hero: Hero) { let entity: Entity? = hero; let none: Hero? = null; }");

        var function = method(model, "f");
        assertThat(localVariables(function))
                .containsExactlyInAnyOrder("hero:" + HERO, "entity:" + ENTITY, "none:" + HERO);
        assertThat(opcodes(function))
                .containsExactly(Opcode.ALOAD_0, Opcode.ASTORE_1, Opcode.ACONST_NULL, Opcode.ASTORE_2, Opcode.RETURN);
    }

    @Test
    void aModuleVariableOfAClassTypeIsAReferenceCellReadWithACast() {
        var model = compile("var last: Entity? = null;\nfn get() -> Entity? { return last; }\n"
                + "fn set(hero: Hero) { last = hero; }");

        var get = method(model, "get");
        assertThat(opcodes(get)).containsExactly(Opcode.LDC, Opcode.INVOKEVIRTUAL, Opcode.CHECKCAST, Opcode.ARETURN);
        var cell = constantLoads(get).getFirst();
        assertThat(cell.typeSymbol().descriptorString()).isEqualTo(REFERENCE_CELL);
        assertThat(invocations(get)).containsExactly("ReferenceCell.get()Ljava/lang/Object;");
        assertThat(castClasses(get)).containsExactly(ENTITY);
        assertThat(invocations(method(model, "set"))).containsExactly("ReferenceCell.set(Ljava/lang/Object;)V");
        assertThat(method(model, "$init$last").methodType().stringValue()).isEqualTo("()" + ENTITY);
    }

    @Test
    void aNullableStringModuleVariableIsAReferenceCellReadWithACastToString() {
        var bytes = compiledBytes("var name: string? = null;\nfn get() -> string? { return name; }\nname = \"a\";");

        var get = method(ClassFile.of().parse(bytes), "get");
        assertThat(castClasses(get)).containsExactly(STRING);
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
    }

    @Test
    void comparingWithNullTestsTheOtherOperandWithoutLoadingNull() {
        var model = compile("fn f(hero: Hero?) -> bool { return hero == null; }\n"
                + "fn g(hero: Hero?) -> bool { return null != hero; }");

        assertThat(opcodes(method(model, "f"))).contains(Opcode.IFNULL).doesNotContain(Opcode.ACONST_NULL);
        assertThat(opcodes(method(model, "g"))).contains(Opcode.IFNONNULL).doesNotContain(Opcode.ACONST_NULL);
    }

    @Test
    void identityBetweenDeclaredClassesComparesReferences() {
        var model = compile("fn f(hero: Hero, entity: Entity?) -> bool { return hero == entity; }\n"
                + "fn g(hero: Hero, entity: Entity?) -> bool { return hero != entity; }");

        assertThat(opcodes(method(model, "f"))).contains(Opcode.IF_ACMPEQ);
        assertThat(opcodes(method(model, "g"))).contains(Opcode.IF_ACMPNE);
    }

    @Test
    void nullableStringsCompareThroughTheSupportMethod() {
        var bytes = compiledBytes("fn f(a: string?, b: string) -> bool { return a == b; }\n"
                + "fn g(a: string?, b: string?) -> bool { return a != b; }");

        var model = ClassFile.of().parse(bytes);
        assertThat(invocations(method(model, "f")))
                .containsExactly("Strings.equalsNullable(Ljava/lang/String;Ljava/lang/String;)Z");
        assertThat(opcodes(method(model, "g"))).contains(Opcode.INVOKESTATIC, Opcode.IXOR);
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
    }

    @Test
    void codeWithJavaTypesVerifies() {
        var bytes = compiledBytes("""
                var last: Entity? = null;
                var name: string? = null;
                fn pick(flag: bool, hero: Hero, villain: Villain) -> Entity {
                    var entity: Entity = hero;
                    if flag { entity = villain; }
                    let maybe: Hero? = hero;
                    let other: Entity? = if flag { maybe } else { null };
                    last = other;
                    return if flag { entity } else { hero };
                }
                fn same(hero: Hero, entity: Entity?) -> bool {
                    return hero == entity || entity != null || last == null || name == "a" || null == name;
                }
                """);

        assertThat(ModuleClassEmitter.classFileApi(GLOBALS.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
    }

    private static GlobalScope declaring() {
        return TypeFixtures.scopeDeclaring(
                TypeFixtures.NAMED, TypeFixtures.ENTITY, TypeFixtures.HERO, TypeFixtures.VILLAIN);
    }

    private static ClassModel compile(String text) {
        return ClassFile.of().parse(compiledBytes(text));
    }

    private static byte[] compiledBytes(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GLOBALS);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return result.classes().getFirst().classBytes();
    }

    private static MethodModel method(ClassModel model, String name) {
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    private static List<Opcode> opcodes(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof Instruction)
                .map(element -> ((Instruction) element).opcode())
                .toList();
    }

    private static List<String> localVariables(MethodModel method) {
        var table = method.code()
                .orElseThrow()
                .findAttribute(Attributes.localVariableTable())
                .orElseThrow();
        return table.localVariables().stream()
                .map(local -> local.name().stringValue() + ":" + local.type().stringValue())
                .toList();
    }

    private static List<ConstantDynamicEntry> constantLoads(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof ConstantInstruction.LoadConstantInstruction)
                .map(element -> ((ConstantInstruction.LoadConstantInstruction) element).constantEntry())
                .filter(entry -> entry instanceof ConstantDynamicEntry)
                .map(entry -> (ConstantDynamicEntry) entry)
                .toList();
    }

    /// Returns the methods `method` invokes, as `SimpleClassName.nameDescriptor`.
    private static List<String> invocations(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof InvokeInstruction)
                .map(element -> (InvokeInstruction) element)
                .map(invoke -> invoke.owner().asSymbol().displayName()
                        + "." + invoke.name().stringValue()
                        + invoke.typeSymbol().descriptorString())
                .toList();
    }

    private static List<String> castClasses(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof TypeCheckInstruction check && check.opcode() == Opcode.CHECKCAST)
                .map(element ->
                        ((TypeCheckInstruction) element).type().asSymbol().descriptorString())
                .toList();
    }
}
