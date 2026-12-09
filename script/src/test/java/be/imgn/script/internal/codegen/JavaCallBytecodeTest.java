package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of the uses of Java members (milestone 3 design 7.1 to 7.5): the instructions and owners of the member
/// references, the casts and null checks of results, and the exception handler of each call. The classes are
/// compiled against [MemberFixtures], verified and audited; they are not loaded.
class JavaCallBytecodeTest {

    private static final String PREFIX = "be/imgn/script/internal/semantics/MemberFixtures$";
    private static final String BOX = PREFIX + "Box";
    private static final String SHAPE = PREFIX + "Shape";
    private static final String BOUNDARY = "be/imgn/script/internal/runtime/support/JavaBoundary";

    private static final GlobalScope GLOBALS = MemberFixtures.scope();

    @Test
    void callsAllocateNothingButTheConstructedObject() {
        var code = codeOf("fn f() -> i32 { let box = new Box(2); box.touch(); "
                + "return box.grow(1).area() + Box.of(3).size + Box.MAX + Shape.square(2).area(); }");

        var news = code.elementStream()
                .filter(NewObjectInstruction.class::isInstance)
                .map(element -> ((NewObjectInstruction) element).className().asInternalName())
                .toList();
        assertThat(news).containsExactly(BOX);
        assertThat(opcodes(code))
                .doesNotContain(Opcode.NEWARRAY, Opcode.ANEWARRAY, Opcode.MULTIANEWARRAY, Opcode.INVOKEDYNAMIC);
    }

    @Test
    void eachMemberIsReferencedThroughItsDeclaringClassTheRightWay() {
        var code = codeOf("fn f(crate: Crate, shape: Shape) -> i32 { crate.touch(); let box = new Crate(1); "
                + "return shape.area() + Shape.square(2).area() + Box.of(crate.size).size + Box.MAX; }");

        assertThat(invocations(code))
                .filteredOn(invocation -> !invocation.contains(BOUNDARY))
                .containsExactly(
                        "INVOKEVIRTUAL " + BOX + ".touch()V",
                        "INVOKESPECIAL " + PREFIX + "Crate.<init>(I)V",
                        "INVOKEINTERFACE " + SHAPE + ".area()I",
                        "INVOKESTATIC interface " + SHAPE + ".square(I)L" + SHAPE + ";",
                        "INVOKEINTERFACE " + SHAPE + ".area()I",
                        "INVOKESTATIC " + BOX + ".of(I)L" + BOX + ";");
        assertThat(fieldInstructions(code))
                .containsExactly(
                        "GETFIELD " + BOX + ".size:I", "GETFIELD " + BOX + ".size:I", "GETSTATIC " + BOX + ".MAX:I");
    }

    @Test
    void eachCallHasItsOwnHandlerCoveringExactlyItsInvoke() {
        var code = codeOf("fn f(box: Box) -> i32 { box.touch(); let other = new Box(box.size); "
                + "return other.grow(1).area() + Box.MAX; }");

        var handlers = handlers(code);
        assertThat(handlers).hasSize(4);
        var covered = new ArrayList<String>();
        for (var handler : handlers) {
            assertThat(handler.catchType().orElseThrow().asInternalName()).isEqualTo("java/lang/Exception");
            var instructions = instructionsBetween(code, handler.tryStart(), handler.tryEnd());
            assertThat(instructions).hasSize(1);
            covered.add(((InvokeInstruction) instructions.getFirst()).name().stringValue());
            var handlerCode = instructionsFrom(code, handler.handler(), 2);
            assertThat(handlerCode.getFirst()).isInstanceOfSatisfying(InvokeInstruction.class, invoke -> {
                assertThat(invoke.owner().asInternalName()).isEqualTo(BOUNDARY);
                assertThat(invoke.name().stringValue()).isEqualTo("trap");
            });
            assertThat(handlerCode.getLast().opcode()).isEqualTo(Opcode.ATHROW);
        }
        assertThat(covered).containsExactlyInAnyOrder("touch", "<init>", "grow", "area");
    }

    @Test
    void eachHandlerIsUnderItsCallsLine() {
        var code = codeOf("fn f(box: Box) -> i32 {\n    box.touch();\n    let other = box\n        .grow(1);\n"
                + "    return other.area()\n        + new Box(2).area();\n}");

        var attribute = (CodeAttribute) code;
        var lines = new ArrayList<String>();
        for (var handler : handlers(code)) {
            var callLine = lineAt(attribute, attribute.labelToBci(handler.tryStart()));
            assertThat(lineAt(attribute, attribute.labelToBci(handler.handler())))
                    .isEqualTo(callLine);
            var invoke = (InvokeInstruction) instructionsBetween(code, handler.tryStart(), handler.tryEnd())
                    .getFirst();
            lines.add(invoke.name().stringValue() + "@" + callLine);
        }
        assertThat(lines).containsExactlyInAnyOrder("touch@2", "grow@4", "area@5", "<init>@6", "area@6");
    }

    @Test
    void aResultOfAnInaccessibleClassIsCastToTheClassScriptsSee() {
        var code = codeOf("fn f(box: Box) -> i32 { return box.secret().size; }");

        assertThat(opcodes(code))
                .containsSubsequence(Opcode.INVOKEVIRTUAL, Opcode.CHECKCAST, Opcode.DUP, Opcode.INVOKESTATIC);
        var casts = code.elementStream()
                .filter(TypeCheckInstruction.class::isInstance)
                .map(element -> ((TypeCheckInstruction) element).type().asInternalName())
                .toList();
        assertThat(casts).containsExactly(BOX);
    }

    @Test
    void nonNullReferenceResultsAreCheckedAndOthersAreNot() {
        var checked = codeOf("fn f(box: Box) -> string { return box.label(); }");
        var nullable = codeOf("fn f(box: Box) -> string? { return box.maybeLabel(); }");
        var constructed = codeOf("fn f() -> Box { return new Box(1); }");
        var primitive = codeOf("fn f(box: Box) -> i32 { return box.area(); }");

        assertThat(invocations(checked)).contains("INVOKESTATIC " + BOUNDARY + ".checkReturned(Ljava/lang/Object;)V");
        assertThat(opcodes(checked)).containsSubsequence(Opcode.INVOKEVIRTUAL, Opcode.DUP, Opcode.INVOKESTATIC);
        for (var code : List.of(nullable, constructed, primitive)) {
            assertThat(invocations(code)).noneMatch(invocation -> invocation.contains("checkReturned"));
        }
    }

    @Test
    void aDiscardedLongResultPopsBothSlots() {
        var code = codeOf("fn f(box: Box) { box.big(); }");

        assertThat(opcodes(code)).containsSubsequence(Opcode.INVOKEVIRTUAL, Opcode.POP2);
    }

    @Test
    void fieldStoresNameTheirDeclaringClassAndUseTheRightInstruction() {
        var code = codeOf("fn f(crate: Crate) { crate.size = 3; Box.count = 4; crate.contents.size = 5; }");

        assertThat(fieldInstructions(code))
                .containsExactly(
                        "PUTFIELD " + BOX + ".size:I",
                        "PUTSTATIC " + BOX + ".count:I",
                        "GETFIELD " + PREFIX + "Crate.contents:L" + BOX + ";",
                        "PUTFIELD " + BOX + ".size:I");
    }

    @Test
    void aCompoundFieldAssignmentEvaluatesItsReceiverOnce() {
        var instance = codeOf("fn f(crate: Crate) { crate.contents.size += 1; }");
        var statics = codeOf("fn f() { Box.count *= 2; }");

        assertThat(fieldInstructions(instance))
                .containsExactly(
                        "GETFIELD " + PREFIX + "Crate.contents:L" + BOX + ";",
                        "GETFIELD " + BOX + ".size:I",
                        "PUTFIELD " + BOX + ".size:I");
        assertThat(opcodes(instance))
                .containsSubsequence(Opcode.GETFIELD, Opcode.ASTORE_1, Opcode.ALOAD_1, Opcode.ALOAD_1, Opcode.GETFIELD);
        assertThat(fieldInstructions(statics))
                .containsExactly("GETSTATIC " + BOX + ".count:I", "PUTSTATIC " + BOX + ".count:I");
    }

    @Test
    void codeStoringJavaFieldsVerifiesAndPassesTheAudit() {
        var bytes = compiledBytes("""
                var kept = new Crate(1);
                fn f(flag: bool, crate: Crate) {
                    crate.size = if flag { new Box(1).size } else { crate.grow(2).area() };
                    kept.contents.size -= crate.size;
                    Box.count += kept.size;
                    while Box.count < Box.MAX { crate.size = Box.count; Box.count += 1; }
                }
                """);

        assertThat(ModuleClassEmitter.classFileApi(GLOBALS.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
    }

    @Test
    void codeUsingJavaMembersVerifiesAndPassesTheAudit() {
        var bytes = compiledBytes("""
                var kept: Box? = null;
                fn f(flag: bool, crate: Crate, shape: Shape) -> i32 {
                    let box = if flag { new Box(1) } else { crate.grow(2) };
                    kept = box.secret();
                    box.touch();
                    box.big();
                    let label: string? = if flag { box.label() } else { box.maybeLabel() };
                    while box.area() < Box.MAX { box.touch(); break; }
                    return shape.area() + Shape.square(crate.size).area() + box.secret().size;
                }
                """);

        assertThat(ModuleClassEmitter.classFileApi(GLOBALS.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
    }

    private static CodeModel codeOf(String text) {
        var model = ClassFile.of().parse(compiledBytes(text));
        return method(model, "f").code().orElseThrow();
    }

    private static byte[] compiledBytes(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GLOBALS);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GLOBALS.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GLOBALS.javaClasses())).isEmpty();
        return bytes;
    }

    private static MethodModel method(ClassModel model, String name) {
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    private static List<Opcode> opcodes(CodeModel code) {
        return code.elementStream()
                .filter(Instruction.class::isInstance)
                .map(element -> ((Instruction) element).opcode())
                .toList();
    }

    /// Returns the methods `code` invokes, as `OPCODE [interface ]owner.nameDescriptor`.
    private static List<String> invocations(CodeModel code) {
        return code.elementStream()
                .filter(InvokeInstruction.class::isInstance)
                .map(element -> (InvokeInstruction) element)
                .map(invoke -> invoke.opcode() + " "
                        + (invoke.opcode() == Opcode.INVOKESTATIC && invoke.isInterface() ? "interface " : "")
                        + invoke.owner().asInternalName() + "." + invoke.name().stringValue()
                        + invoke.type().stringValue())
                .filter(invocation -> !invocation.contains("JavaBoundary.trap"))
                .toList();
    }

    private static List<String> fieldInstructions(CodeModel code) {
        return code.elementStream()
                .filter(FieldInstruction.class::isInstance)
                .map(element -> (FieldInstruction) element)
                .map(field -> field.opcode() + " " + field.owner().asInternalName() + "."
                        + field.name().stringValue() + ":" + field.type().stringValue())
                .toList();
    }

    private static List<ExceptionCatch> handlers(CodeModel code) {
        return code.exceptionHandlers();
    }

    /// Returns the instructions between the labels `start` and `end`.
    private static List<Instruction> instructionsBetween(CodeModel code, Label start, Label end) {
        var instructions = new ArrayList<Instruction>();
        var inside = false;
        for (CodeElement element : code) {
            if (element instanceof LabelTarget target) {
                if (target.label().equals(start)) {
                    inside = true;
                } else if (target.label().equals(end)) {
                    inside = false;
                }
            } else if (inside && element instanceof Instruction instruction) {
                instructions.add(instruction);
            }
        }
        return instructions;
    }

    /// Returns the first `count` instructions after the label `start`.
    private static List<Instruction> instructionsFrom(CodeModel code, Label start, int count) {
        var instructions = new ArrayList<Instruction>();
        var started = false;
        for (CodeElement element : code) {
            if (element instanceof LabelTarget target && target.label().equals(start)) {
                started = true;
            } else if (started && element instanceof Instruction instruction && instructions.size() < count) {
                instructions.add(instruction);
            }
        }
        return instructions;
    }

    /// Returns the source line of the instruction at `bci` in `code`.
    private static int lineAt(CodeAttribute code, int bci) {
        var table = code.findAttribute(Attributes.lineNumberTable()).orElseThrow();
        var line = 0;
        var start = -1;
        for (var entry : table.lineNumbers()) {
            if (entry.startPc() <= bci && entry.startPc() > start) {
                start = entry.startPc();
                line = entry.lineNumber();
            }
        }
        return line;
    }
}
