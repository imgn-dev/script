package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.StackMapFrameInfo;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/// The method-wide pool of counted slots and its cleanup handler (milestone 5 design 5.4 rule 6): a prologue that
/// sets each slot to `null`, one `java/lang/Exception` entry, last in the table, whose range starts after the
/// prologue and excludes the handler, a handler that releases each slot and rethrows, and slots that only ever hold
/// a storage or `null`.
class CleanupHandlerTest {

    private static final String STORAGE = "be/imgn/script/internal/runtime/support/ColumnStorage";
    private static final String RELEASE = "INVOKESTATIC " + STORAGE + ".release";

    private static final String COUNTING = """
            fn f(n: i32) -> i32 {
                var xs = [1, 2];
                let ys = [[n], []];
                if n > 0 {
                    var zs = xs;
                    zs.add(n);
                    return zs.length;
                }
                xs.add(ys[0][0]);
                return xs.length;
            }
            """;

    @Test
    void oneExceptionEntryComesLastAndCoversTheBodyButNotTheHandler() {
        var code = codeOf(COUNTING);
        var elements = code.elementList();
        var catches = code.exceptionHandlers();

        var cleanup = catches.getLast();
        assertThat(cleanup.catchType())
                .hasValueSatisfying(type -> assertThat(type.asInternalName()).isEqualTo("java/lang/Exception"));
        assertThat(catches.stream()
                        .filter(entry -> entry.catchType()
                                .map(type -> type.asInternalName().equals("java/lang/Exception"))
                                .orElse(false)))
                .hasSize(1);
        var start = positionOf(elements, cleanup.tryStart());
        var end = positionOf(elements, cleanup.tryEnd());
        var handler = positionOf(elements, cleanup.handler());
        assertThat(instructionsBetween(elements, 0, start)).allMatch(CleanupHandlerTest::isPrologue);
        assertThat(handler).isGreaterThanOrEqualTo(end);
    }

    @Test
    void theHandlerReleasesEachSlotThenRethrows() {
        var code = codeOf(COUNTING);
        var elements = code.elementList();
        var handler = positionOf(elements, code.exceptionHandlers().getLast().handler());
        var handlerCode = describe(instructionsBetween(elements, handler, elements.size()));
        var pool = poolOf(code);

        assertThat(handlerCode.getLast()).isEqualTo("ATHROW");
        var released = new TreeSet<Integer>();
        for (var index = 0; index + 2 < handlerCode.size(); index++) {
            if (handlerCode.get(index + 1).startsWith(RELEASE)) {
                assertThat(handlerCode.get(index)).startsWith("ALOAD ");
                assertThat(handlerCode.get(index + 2)).isEqualTo("POP");
                released.add(Integer.parseInt(handlerCode.get(index).substring("ALOAD ".length())));
            }
        }
        assertThat(released).isEqualTo(pool);
    }

    @Test
    void releasesOfPoolSlotsInTheBodyStoreTheirNullResult() {
        var code = codeOf(COUNTING);
        var elements = code.elementList();
        var handler = positionOf(elements, code.exceptionHandlers().getLast().handler());
        var body = describe(instructionsBetween(elements, 0, handler));
        var pool = poolOf(code);

        var slotReleases = 0;
        for (var index = 1; index < body.size(); index++) {
            var argument = body.get(index - 1);
            if (body.get(index).startsWith(RELEASE)
                    && argument.startsWith("ALOAD ")
                    && pool.contains(Integer.parseInt(argument.substring("ALOAD ".length())))) {
                assertThat(body.get(index + 1))
                        .as("after a release at %d", index)
                        .isEqualTo("ASTORE " + argument.substring("ALOAD ".length()));
                slotReleases++;
            }
        }
        assertThat(slotReleases).isPositive();
    }

    @Test
    void poolSlotsHoldOnlyAStorageOrNull() {
        var code = codeOf(COUNTING);
        var pool = poolOf(code);
        var frames =
                code.findAttribute(Attributes.stackMapTable()).orElseThrow().entries();

        assertThat(pool).isNotEmpty();
        assertThat(frames).isNotEmpty();
        for (var frame : frames) {
            var locals = frame.locals();
            for (var slot : pool) {
                if (slot < locals.size()) {
                    assertThat(locals.get(slot))
                            .satisfiesAnyOf(
                                    type -> assertThat(type)
                                            .isEqualTo(StackMapFrameInfo.SimpleVerificationTypeInfo.NULL),
                                    type -> assertThat(type)
                                            .isInstanceOfSatisfying(
                                                    StackMapFrameInfo.ObjectVerificationTypeInfo.class,
                                                    object -> assertThat(object.className()
                                                                    .asInternalName())
                                                            .isEqualTo(STORAGE)));
                }
            }
        }
    }

    @Test
    void aFunctionWithoutCountedLocalsHasNoHandler() {
        var code = codeOf("fn f(n: i32) -> i32 { let m = n + 1; return m * 2; }");

        assertThat(code.exceptionHandlers()).isEmpty();
    }

    @Test
    void aFunctionThatOnlyReadsAParameterHasNoHandler() {
        var code = codeOf("fn f(xs: List<i32>) -> i32 { return xs[0] + xs.length; }");

        assertThat(code.exceptionHandlers()).isEmpty();
    }

    private static CodeModel codeOf(String text) {
        var result = Compiler.compile(
                Source.of("test.script", text), "test", GlobalScope.EMPTY, CompilerSettings.PRODUCTION);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GlobalScope.EMPTY.javaClasses())
                        .verify(bytes))
                .isEmpty();
        return ClassFile.of().parse(bytes).methods().stream()
                .filter(method -> method.methodName().equalsString("f"))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    /// Returns the pool's slots: those the prologue sets to `null`.
    private static Set<Integer> poolOf(CodeModel code) {
        var elements = code.elementList();
        var start = positionOf(elements, code.exceptionHandlers().getLast().tryStart());
        var pool = new TreeSet<Integer>();
        for (var instruction : instructionsBetween(elements, 0, start)) {
            if (instruction instanceof StoreInstruction store) {
                pool.add(store.slot());
            }
        }
        return pool;
    }

    private static boolean isPrologue(Instruction instruction) {
        return instruction.opcode() == Opcode.ACONST_NULL || instruction instanceof StoreInstruction;
    }

    private static int positionOf(List<CodeElement> elements, Label label) {
        for (var index = 0; index < elements.size(); index++) {
            if (elements.get(index) instanceof LabelTarget target
                    && target.label().equals(label)) {
                return index;
            }
        }
        throw new AssertionError("no label target " + label);
    }

    private static List<Instruction> instructionsBetween(List<CodeElement> elements, int from, int to) {
        var instructions = new ArrayList<Instruction>();
        for (var element : elements.subList(from, to)) {
            if (element instanceof Instruction instruction) {
                instructions.add(instruction);
            }
        }
        return instructions;
    }

    private static List<String> describe(List<Instruction> instructions) {
        return instructions.stream()
                .map(instruction -> switch (instruction) {
                    case InvokeInstruction invoke ->
                        invoke.opcode() + " " + invoke.owner().asInternalName() + "."
                                + invoke.name().stringValue() + invoke.type().stringValue();
                    case LoadInstruction load
                    when load.typeKind().slotSize() == 1 && load.opcode().name().startsWith("ALOAD") ->
                        "ALOAD " + load.slot();
                    case StoreInstruction store
                    when store.opcode().name().startsWith("ASTORE") -> "ASTORE " + store.slot();
                    default -> instruction.opcode().name();
                })
                .toList();
    }
}
