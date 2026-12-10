package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of `if let` over calls that map exceptions to results (milestone 3 design 7.5): the test of the mapping
/// in the handler, the conversion of the error, and the linkage constants of the mappings (plan amendment 10). The
/// classes are compiled against [MemberFixtures#mappingScope()], verified and audited; they are not loaded.
class ResultBytecodeTest {

    private static final String SUPPORT = "be/imgn/script/internal/runtime/support/";
    private static final GlobalScope GLOBALS = MemberFixtures.mappingScope();

    @Test
    void theHandlerTestsTheMappingThenCastsTheErrorToItsDeclaredClass() {
        var code = codeOf(
                "fn f(lookup: Lookup) -> i32 { if let Err(e) = lookup.find(1) { return e.code(); } " + "return 0; }");

        var instructions = instructions(code);
        var test = instructions.indexOf("LDC Lookup$find") - 1;
        assertThat(instructions.subList(test, test + 7))
                .containsExactly(
                        "DUP",
                        "LDC Lookup$find",
                        "SWAP",
                        "INVOKEVIRTUAL " + SUPPORT + "ExceptionMapping.matches(Ljava/lang/Exception;)Z",
                        "IFEQ",
                        "CHECKCAST be/imgn/script/internal/semantics/MemberFixtures$BoxException",
                        "STORE REFERENCE");
    }

    @Test
    void aStringErrorIsTheExceptionsMessage() {
        var code = codeOf("fn f(lookup: Lookup) -> string { if let Err(e) = lookup.parse(\"x\") { return e; } "
                + "return \"\"; }");

        assertThat(instructions(code))
                .contains("INVOKESTATIC " + SUPPORT + "JavaBoundary.messageOf(Ljava/lang/Exception;)Ljava/lang/String;")
                .noneMatch(instruction -> instruction.startsWith("CHECKCAST"));
    }

    /// `getMessage()` is host code, so an exception it throws while the error is converted must trap like one from
    /// the call itself: `messageOf` has a handler of its own, which runs the call's trap sequence.
    @Test
    void readingTheMessageOfAStringErrorTrapsWhatItThrows() {
        var code = codeOf("fn f(lookup: Lookup) -> string { if let Err(e) = lookup.parse(\"x\") { return e; } "
                + "return \"\"; }");

        var elements = code.elementList();
        var messageOf = elements.stream()
                .filter(element -> element instanceof InvokeInstruction invoke
                        && invoke.name().equalsString("messageOf"))
                .findFirst()
                .orElseThrow();
        var catches = code.exceptionHandlers().stream()
                .filter(handler -> covered(elements, handler).equals(List.of(messageOf)))
                .toList();
        assertThat(catches).hasSize(1);
        var handler = catches.getFirst();
        assertThat(handler.catchType().orElseThrow().asInternalName()).isEqualTo("java/lang/Exception");
        var handlerStart = elements.indexOf(labelTarget(elements, handler.handler()));
        assertThat(elements.subList(handlerStart, elements.size()).stream()
                        .filter(Instruction.class::isInstance)
                        .limit(2)
                        .map(element -> describe((Instruction) element)))
                .containsExactly(
                        "INVOKESTATIC " + SUPPORT + "JavaBoundary.trap(Ljava/lang/Exception;)Ljava/lang/Exception;",
                        "ATHROW");
    }

    /// An `if let` nested in an operand runs once the operand before it is spilled (milestone 4 design 7.5): where
    /// its handler resumes, at the arm or after it, the normal path joins it with an empty operand stack, so
    /// nothing was pending under the call.
    @Test
    void theHandlerOfANestedIfLetResumesOnAnEmptyStack() {
        var code = codeOf(
                "fn f(lookup: Lookup) -> i32 { return 1 + if let Ok(n) = lookup.parse(\"2\") { n } else { 0 }; }");

        var elements = code.elementList();
        var mappingTest = elements.stream()
                .filter(element -> element instanceof InvokeInstruction invoke
                        && invoke.name().equalsString("matches"))
                .findFirst()
                .orElseThrow();
        var handler = code.exceptionHandlers().stream()
                .filter(entry ->
                        elements.indexOf(labelTarget(elements, entry.handler())) < elements.indexOf(mappingTest))
                .reduce((first, second) -> second)
                .orElseThrow();
        var handlerStart = elements.indexOf(labelTarget(elements, handler.handler()));
        var resumeTargets = elements.subList(handlerStart, elements.size()).stream()
                .takeWhile(element ->
                        !(element instanceof Instruction instruction && instruction.opcode() == Opcode.ATHROW))
                .filter(element -> element instanceof BranchInstruction branch && branch.opcode() == Opcode.GOTO)
                .map(element -> ((BranchInstruction) element).target())
                .toList();
        var frames =
                code.findAttribute(Attributes.stackMapTable()).orElseThrow().entries();
        assertThat(resumeTargets)
                .isNotEmpty()
                .allSatisfy(target -> assertThat(frames.stream()
                                .filter(frame -> frame.target().equals(target))
                                .findFirst()
                                .orElseThrow()
                                .stack())
                        .isEmpty());
    }

    @Test
    void eachMappedMemberHasOneLinkageEntryNamedAfterItsClassAndName() {
        var result = compile("""
                fn f(lookup: Lookup) {
                    if let Ok(_) = lookup.parse("1") { }
                    if let Err(_) = lookup.parse("2") { }
                    if let Ok(_) = new Lookup(1) { }
                    if let Ok(_) = lookup.pick("a") { }
                    if let Ok(_) = lookup.check(1) { }
                }
                """);

        var pickOfString = MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_String);
        assertThat(result.linkage())
                .contains(new LinkageRequest.ExceptionMapping(MemberFixtures.LOOKUP, "pick", pickOfString))
                .filteredOn(LinkageRequest.ExceptionMapping.class::isInstance)
                .hasSize(4);
        var names = new ArrayList<String>();
        for (var entry :
                ClassFile.of().parse(result.classes().getFirst().classBytes()).constantPool()) {
            if (entry instanceof ConstantDynamicEntry dynamic
                    && dynamic.name().stringValue().startsWith("Lookup")) {
                names.add(dynamic.name().stringValue());
            }
        }
        // pick(int), sorted first by descriptor, maps nothing, so the overloads differ and pick(String) is numbered.
        assertThat(names).containsExactlyInAnyOrder("Lookup$parse", "Lookup$new", "Lookup$pick$1", "Lookup$check");
    }

    private static CodeModel codeOf(String text) {
        var model = ClassFile.of().parse(compile(text).classes().getFirst().classBytes());
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString("f"))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    private static CompilationResult compile(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GLOBALS);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GLOBALS.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
        return result;
    }

    /// Returns the instructions of `code`: opcode, then the owner, name and descriptor of an invocation, the class of
    /// a type check, the name of a dynamic constant loaded, or the type of a store.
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
                        + invoke.name().stringValue() + invoke.type().stringValue();
            case TypeCheckInstruction check ->
                check.opcode() + " " + check.type().asInternalName();
            case ConstantInstruction.LoadConstantInstruction load
            when load.constantEntry() instanceof ConstantDynamicEntry dynamic ->
                "LDC " + dynamic.name().stringValue();
            case StoreInstruction store -> "STORE " + store.typeKind();
            default -> instruction.opcode().name();
        };
    }

    /// Returns the instructions `handler` covers.
    private static List<CodeElement> covered(List<CodeElement> elements, ExceptionCatch handler) {
        var start = elements.indexOf(labelTarget(elements, handler.tryStart()));
        var end = elements.indexOf(labelTarget(elements, handler.tryEnd()));
        return elements.subList(start, end).stream()
                .filter(Instruction.class::isInstance)
                .toList();
    }

    private static LabelTarget labelTarget(List<CodeElement> elements, Label label) {
        return elements.stream()
                .filter(element ->
                        element instanceof LabelTarget target && target.label().equals(label))
                .map(LabelTarget.class::cast)
                .findFirst()
                .orElseThrow();
    }
}
