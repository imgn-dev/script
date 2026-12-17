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
    private static final String ADD = "INVOKESTATIC be/imgn/script/internal/runtime/support/IntegerArithmetic.add(II)I";

    private static final String RECORD_PREFIX = "be/imgn/script/internal/codegen/RecordFixtures$";
    private static final String SURVEY = RECORD_PREFIX + "Survey";
    private static final String MARK = RECORD_PREFIX + "Mark";
    private static final String PLOT = RECORD_PREFIX + "Plot";

    private static final GlobalScope GLOBALS = MemberFixtures.scope();
    private static final GlobalScope RECORDS = RecordFixtures.scope();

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
                        ADD,
                        "INVOKESTATIC " + BOX + ".of(I)L" + BOX + ";",
                        ADD,
                        ADD);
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

    /// A record a Java method returns (milestone 4 design 8.2): the result is checked for `null` and stored, then
    /// each accessor is called in component order, each covered by a handler of its own, and nothing is allocated.
    /// The scalars of `p` outlive the statement's scope, so they take the first slots and the record the next.
    @Test
    void aRecordResultIsCheckedThenReadThroughItsAccessorsInOrder() {
        var code = codeOf("fn f(survey: Survey) -> f32 { let p = survey.mark(); return p.x + p.y + p.z; }", RECORDS);

        assertThat(invocations(code))
                .containsExactly(
                        "INVOKEVIRTUAL " + SURVEY + ".mark()L" + MARK + ";",
                        "INVOKESTATIC " + BOUNDARY + ".checkReturned(Ljava/lang/Object;)V",
                        "INVOKEVIRTUAL " + MARK + ".x()F",
                        "INVOKEVIRTUAL " + MARK + ".y()F",
                        "INVOKEVIRTUAL " + MARK + ".z()F");
        assertThat(opcodes(code))
                .containsSubsequence(
                        Opcode.INVOKEVIRTUAL,
                        Opcode.DUP,
                        Opcode.INVOKESTATIC,
                        Opcode.ATHROW,
                        Opcode.ASTORE,
                        Opcode.ALOAD,
                        Opcode.INVOKEVIRTUAL,
                        Opcode.GOTO,
                        Opcode.INVOKESTATIC,
                        Opcode.ATHROW,
                        Opcode.FSTORE_1)
                .doesNotContain(Opcode.NEW, Opcode.CHECKCAST);
        var covered = new ArrayList<String>();
        for (var handler : handlers(code)) {
            var instructions = instructionsBetween(code, handler.tryStart(), handler.tryEnd());
            assertThat(instructions).hasSize(1);
            covered.add(((InvokeInstruction) instructions.getFirst()).name().stringValue());
        }
        assertThat(covered).containsExactly("mark", "x", "y", "z");
    }

    /// A nested record's component is checked for `null` after its accessor; a nullable one is not, and a nullable
    /// result becomes an `Option`'s tag by a `null` test.
    @Test
    void nestedRecordsAreCheckedUnlessNullable() {
        var plot = codeOf("fn f(survey: Survey) -> f32 { let p = survey.plot(); return p.at.x; }", RECORDS);
        var maybe = codeOf(
                "fn f(survey: Survey) -> i32 { return match survey.maybeMark() { Some(_) => 1, None => 0 }; }",
                RECORDS);

        assertThat(invocations(plot))
                .containsExactly(
                        "INVOKEVIRTUAL " + SURVEY + ".plot()L" + PLOT + ";",
                        "INVOKESTATIC " + BOUNDARY + ".checkReturned(Ljava/lang/Object;)V",
                        "INVOKEVIRTUAL " + PLOT + ".label()Ljava/lang/String;",
                        "INVOKESTATIC " + BOUNDARY + ".checkReturned(Ljava/lang/Object;)V",
                        "INVOKEVIRTUAL " + PLOT + ".at()L" + MARK + ";",
                        "INVOKESTATIC " + BOUNDARY + ".checkReturned(Ljava/lang/Object;)V",
                        "INVOKEVIRTUAL " + MARK + ".x()F",
                        "INVOKEVIRTUAL " + MARK + ".y()F",
                        "INVOKEVIRTUAL " + MARK + ".z()F",
                        "INVOKEVIRTUAL " + PLOT + ".next()L" + MARK + ";",
                        "INVOKEVIRTUAL " + MARK + ".x()F",
                        "INVOKEVIRTUAL " + MARK + ".y()F",
                        "INVOKEVIRTUAL " + MARK + ".z()F");
        assertThat(invocations(maybe)).noneMatch(invocation -> invocation.contains("checkReturned"));
        assertThat(opcodes(maybe)).contains(Opcode.IFNULL);
    }

    /// Records read from Java in every position (results, field reads, nullable ones, a mapped call's `Ok`) give
    /// code that verifies and passes the audit, which accepts the accessors of a struct record.
    @Test
    void codeReadingRecordsVerifiesAndPassesTheAudit() {
        var bytes = compiledBytes("""
                fn f(survey: Survey, name: string) -> f32 {
                    let plot = survey.plot();
                    let next = match plot.next { Some(m) => m.x, None => 0.0 };
                    let found = match survey.locate(name) { Ok(m) => m.y, Err(_) => 0.0 };
                    if let Some(w) = survey.waypoint { return w.z; }
                    return survey.origin.x + survey.mark().y + next + found;
                }
                """, RECORDS);

        assertThat(SandboxAudit.violations(bytes, RECORDS.javaClasses())).isEmpty();
    }

    /// A struct passed to a Java method taking a record (milestone 4 design 8.2): the receiver, then `new R; dup`,
    /// the scalars, and the canonical constructor, covered by a handler of its own, then the call.
    @Test
    void aRecordArgumentIsConstructedUnderAHandlerBeforeTheCall() {
        var code = codeOf("fn f(survey: Survey, target: vec3) { survey.moveTo(target); }", RECORDS);

        assertThat(invocations(code))
                .containsExactly(
                        "INVOKESPECIAL " + MARK + ".<init>(FFF)V",
                        "INVOKEVIRTUAL " + SURVEY + ".moveTo(L" + MARK + ";)V");
        assertThat(opcodes(code))
                .containsSubsequence(
                        Opcode.ALOAD_0,
                        Opcode.NEW,
                        Opcode.DUP,
                        Opcode.FLOAD_1,
                        Opcode.FLOAD_2,
                        Opcode.FLOAD_3,
                        Opcode.INVOKESPECIAL,
                        Opcode.GOTO,
                        Opcode.INVOKESTATIC,
                        Opcode.ATHROW,
                        Opcode.INVOKEVIRTUAL);
        var covered = new ArrayList<String>();
        for (var handler : handlers(code)) {
            var instructions = instructionsBetween(code, handler.tryStart(), handler.tryEnd());
            assertThat(instructions).hasSize(1);
            covered.add(((InvokeInstruction) instructions.getFirst()).name().stringValue());
        }
        assertThat(covered).containsExactly("<init>", "moveTo");
    }

    /// A nested record is built first, into a hidden local; a nullable one is `null` for `None` and built under a
    /// test of the tag otherwise; a tag known from a literal needs no test.
    @Test
    void nestedAndNullableRecordsAreBuiltFirst() {
        var plot = codeOf(
                "fn f(survey: Survey, at: vec3) { survey.survey(Plot { label: \"p\", at: at, next: None }); }",
                RECORDS);
        var maybe = codeOf("fn f(survey: Survey, target: Option<vec3>) { survey.aim(target); }", RECORDS);
        var plain = codeOf("fn f(survey: Survey, target: vec3) { survey.aim(target); survey.aim(None); }", RECORDS);

        assertThat(invocations(plot))
                .filteredOn(invocation -> !invocation.contains(BOUNDARY))
                .containsExactly(
                        "INVOKESPECIAL " + MARK + ".<init>(FFF)V",
                        "INVOKESPECIAL " + PLOT + ".<init>(Ljava/lang/String;L" + MARK + ";L" + MARK + ";)V",
                        "INVOKEVIRTUAL " + SURVEY + ".survey(L" + PLOT + ";)V");
        assertThat(opcodes(plot)).containsSubsequence(Opcode.INVOKESPECIAL, Opcode.ASTORE, Opcode.ACONST_NULL);
        assertThat(opcodes(maybe))
                .containsSubsequence(
                        Opcode.ACONST_NULL, Opcode.ASTORE, Opcode.ILOAD_1, Opcode.IF_ICMPEQ, Opcode.IFEQ, Opcode.NEW);
        assertThat(opcodes(plain)).doesNotContain(Opcode.IF_ICMPNE, Opcode.IF_ICMPEQ, Opcode.IFNE, Opcode.IFEQ);
    }

    /// Records built for Java in every position (method, static method and constructor arguments, a mapped call's
    /// argument, nested and nullable records, field writes, a compound assignment) give code that verifies and
    /// passes the audit, which accepts the canonical constructor of a struct record.
    @Test
    void codeBuildingRecordsVerifiesAndPassesTheAudit() {
        var bytes = compiledBytes("""
                fn f(survey: Survey, at: vec3, maybe: Option<vec3>) -> f32 {
                    survey.moveTo(at);
                    survey.aim(maybe);
                    survey.aim(at);
                    survey.aim(Some(at + vec3(1.0, 1.0, 1.0)));
                    survey.survey(Plot { label: "p", at: at, next: maybe });
                    let other = new Survey(at);
                    let third = Survey.at(vec3(1.0, 2.0, 3.0));
                    survey.origin = at;
                    survey.waypoint = maybe;
                    other.origin += at;
                    let settled = match third.settle(at) { Ok(x) => x, Err(_) => 0.0 };
                    return settled;
                }
                """, RECORDS);

        assertThat(SandboxAudit.violations(bytes, RECORDS.javaClasses())).isEmpty();
    }

    private static CodeModel codeOf(String text) {
        return codeOf(text, GLOBALS);
    }

    private static CodeModel codeOf(String text, GlobalScope globals) {
        var model = ClassFile.of().parse(compiledBytes(text, globals));
        return method(model, "f").code().orElseThrow();
    }

    private static byte[] compiledBytes(String text) {
        return compiledBytes(text, GLOBALS);
    }

    private static byte[] compiledBytes(String text, GlobalScope globals) {
        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, globals.javaClasses())).isEmpty();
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
