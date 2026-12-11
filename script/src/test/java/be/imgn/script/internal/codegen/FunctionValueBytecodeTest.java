package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of function values (milestone 6 design 2.3): a call through a value reads its target and calls it
/// with `invokeExact`, the value first; a named function's value is one linkage constant, which a constant of
/// function type compiles to as well; and nothing goes through `LambdaMetafactory`.
class FunctionValueBytecodeTest {

    private static final String FUNCTION_VALUE = "be/imgn/script/internal/runtime/support/FunctionValue";

    private static final String FUNCTION_SLOT = "be/imgn/script/internal/runtime/support/FunctionSlot";

    private static final String PIN_STACK = "be/imgn/script/internal/runtime/support/PinStack";

    @Test
    void aCallThroughAValueReadsItsTargetAndCallsItExactlyWithTheValueFirst() {
        var result = compile("fn f(g: fn(i32, string) -> f32) -> f32 { return g(1, \"a\"); }");

        var code = instructions(codeOf(result, "f"));

        var target = code.indexOf("INVOKEVIRTUAL " + FUNCTION_VALUE + ".target");
        assertThat(target).isPositive();
        assertThat(code.get(target - 1)).isEqualTo("DUP");
        assertThat(code.get(target + 1)).isEqualTo("SWAP");
        assertThat(code)
                .contains("INVOKEVIRTUAL java/lang/invoke/MethodHandle.invokeExact" + " (L" + FUNCTION_VALUE
                        + ";ILjava/lang/String;)F");
        assertThat(result.valueCallTypes())
                .containsExactly(MethodTypeDesc.ofDescriptor("(L" + FUNCTION_VALUE + ";ILjava/lang/String;)F"));
    }

    @Test
    void aNamedFunctionsValueIsOneLinkageConstant() {
        var result = compile("""
                fn square(x: i32) -> i32 { return x * x; }
                fn f() -> i32 { let a = square; let b = square; return a(2) + b(3); }
                """);

        var code = instructions(codeOf(result, "f"));

        assertThat(code.stream().filter(instruction -> instruction.equals("LDC square")))
                .hasSize(2);
        assertThat(result.linkage().stream().filter(LinkageRequest.FunctionConstant.class::isInstance))
                .containsExactly(new LinkageRequest.FunctionConstant(
                        "test", "square", "square", MethodTypeDesc.ofDescriptor("(I)I"), false));
    }

    @Test
    void aConstantOfFunctionTypeCompilesToTheLinkageConstantOfItsValue() {
        var result = compile("""
                fn square(x: i32) -> i32 { return x * x; }
                const pick: fn(i32) -> i32 = square;
                fn f() -> i32 { let a = square; return pick(2) + a(3); }
                """);

        var code = instructions(codeOf(result, "f"));

        assertThat(code.stream().filter(instruction -> instruction.equals("LDC square")))
                .hasSize(2);
        assertThat(result.linkage().stream().filter(LinkageRequest.FunctionConstant.class::isInstance))
                .hasSize(1);
    }

    @Test
    void noFunctionValueGoesThroughLambdaMetafactory() {
        var result = compile("""
                fn square(x: i32) -> i32 { return x * x; }
                var all: List<fn(i32) -> i32> = [square];
                fn f() -> i32 { all.add(square); return all[1](2); }
                """);

        for (var generated : result.classes()) {
            for (var method : ClassFile.of().parse(generated.classBytes()).methods()) {
                var code = method.code();
                if (code.isPresent()) {
                    assertThat(code.get()
                                    .elementStream()
                                    .filter(InvokeDynamicInstruction.class::isInstance)
                                    .map(element -> ((InvokeDynamicInstruction) element)
                                            .bootstrapMethod()
                                            .owner()
                                            .descriptorString()))
                            .doesNotContain("Ljava/lang/invoke/LambdaMetafactory;");
                }
            }
        }
    }

    @Test
    void aDirectLambdaIsAStaticMethodTakingItsCapturesCalledWithInvokestatic() {
        var result = compile("fn f(k: i32) -> i32 { let g = fn(x: i32) => x + k; return g(1) + g(2); }");

        var code = instructions(codeOf(result, "f"));

        assertThat(code.stream().filter(instruction -> instruction.endsWith(".f$lambda$1")))
                .hasSize(2)
                .allMatch(instruction -> instruction.startsWith("INVOKESTATIC "));
        assertThat(code).noneMatch(FunctionValueBytecodeTest::allocates);
        assertThat(code).noneMatch(instruction -> instruction.contains(FUNCTION_VALUE));
        var method = methodOf(result, "f$lambda$1");
        assertThat(method.flags().has(AccessFlag.STATIC)).isTrue();
        assertThat(method.methodTypeSymbol().descriptorString()).isEqualTo("(II)I");
    }

    @Test
    void aCapturingLambdaPassedToAHelperThatOnlyCallsItIsPushedOnTheArenaAndAllocatesNothing() {
        var result = compile("""
                fn apply(g: fn(i32) -> i32) -> i32 { return g(1); }
                fn f(k: i32, items: List<i32>) -> i32 { return apply(fn(x) => x + k + items.length); }
                """);

        var caller = instructions(codeOf(result, "f"));
        var helper = instructions(codeOf(result, "apply"));

        assertThat(caller).containsOnlyOnce("INVOKEVIRTUAL " + PIN_STACK + ".pushScoped");
        assertThat(caller).doesNotContain("INVOKEVIRTUAL " + FUNCTION_SLOT + ".newValue");
        assertThat(caller).noneMatch(FunctionValueBytecodeTest::allocates);
        assertThat(helper).noneMatch(FunctionValueBytecodeTest::allocates);
        assertThat(caller).noneMatch(instruction -> instruction.endsWith(".retain"));
    }

    @Test
    void aLambdaWhoseMethodWouldNeedMoreThan255ParameterSlotsAllocates() {
        var result = compile("""
                struct Quad { a: vec4, b: vec4, c: vec4, d: vec4 }
                struct Block { a: Quad, b: Quad, c: Quad, d: Quad }
                fn f(b1: Block) -> f32 {
                    let b2 = b1;
                    let b3 = b1;
                    let b4 = b1;
                    let wide = fn(x: f32) => b1.a.a.x + b2.b.b.y + b3.c.c.z + b4.d.d.w + x;
                    let narrow = fn(x: f32) => b1.a.a.x + b2.b.b.y + b3.c.c.z + x;
                    return wide(1.0) + narrow(1.0);
                }
                """);

        assertThat(methodOf(result, "f$lambda$1").methodTypeSymbol().descriptorString())
                .isEqualTo("(L" + FUNCTION_VALUE + ";F)F");
        assertThat(methodOf(result, "f$lambda$2").methodTypeSymbol().parameterCount())
                .isEqualTo(193);
        assertThat(instructions(codeOf(result, "f"))).contains("INVOKEVIRTUAL " + FUNCTION_SLOT + ".newValue");
    }

    private static boolean allocates(String instruction) {
        return List.of("NEW", "NEWARRAY", "ANEWARRAY", "MULTIANEWARRAY").contains(instruction);
    }

    private static MethodModel methodOf(CompilationResult result, String name) {
        return ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    private static CompilationResult compile(String text) {
        var result = Compiler.compile(
                Source.of("test.script", text), "test", GlobalScope.EMPTY, CompilerSettings.PRODUCTION);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GlobalScope.EMPTY.javaClasses())
                        .verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GlobalScope.EMPTY.javaClasses()))
                .isEmpty();
        return result;
    }

    private static CodeModel codeOf(CompilationResult result, String name) {
        return ClassFile.of().parse(result.classes().getFirst().classBytes()).methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    private static List<String> instructions(CodeModel code) {
        return code.elementStream()
                .filter(Instruction.class::isInstance)
                .map(element -> describe((Instruction) element))
                .toList();
    }

    private static String describe(Instruction instruction) {
        return switch (instruction) {
            case InvokeInstruction invoke ->
                invoke.opcode() + " " + invoke.owner().asInternalName() + "."
                        + invoke.name().stringValue()
                        + (invoke.name().equalsString("invokeExact")
                                ? " " + invoke.typeSymbol().descriptorString()
                                : "");
            case ConstantInstruction.LoadConstantInstruction load
            when load.constantEntry() instanceof ConstantDynamicEntry dynamic ->
                "LDC " + dynamic.name().stringValue();
            default -> instruction.opcode().name();
        };
    }
}
