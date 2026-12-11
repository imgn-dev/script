package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The code of element reads and of the borrow checker (milestone 5 design 5.1, 13): a column load with a cast only
/// on reference columns and a mask on tags, and the calls of `BorrowChecks` only in classes compiled with the
/// setting.
class CollectionBytecodeTest {

    private static final String BORROW_CHECKS = "be/imgn/script/internal/runtime/support/BorrowChecks";

    /// A function that passes a borrowed parameter, uses an owned list last, and changes a list in place.
    private static final String BORROWING = """
            fn g(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }
            fn f(xs: List<i32>) -> i32 {
                var ys = [1, 2];
                ys.add(g(xs, 3));
                return g(ys, ys[0]);
            }
            """;

    @Test
    void anIntColumnReadHasNoCast() {
        var code = instructions(codeOf("fn f(xs: List<i32>) -> i32 { return xs[1]; }", false));

        var load = code.indexOf("IALOAD");
        assertThat(load).isPositive();
        assertThat(code).noneMatch(instruction -> instruction.startsWith("CHECKCAST"));
    }

    @Test
    void aFloatAndABoolColumnReadHaveNoCast() {
        var code = instructions(codeOf("""
                struct P { x: f32, lit: bool }
                fn f(ps: List<P>) -> f32 { return if ps[0].lit { ps[0].x } else { 0.0 }; }
                """, false));

        assertThat(code).contains("FALOAD", "BALOAD");
        assertThat(code).noneMatch(instruction -> instruction.startsWith("CHECKCAST"));
    }

    @Test
    void aReferenceColumnReadIsCastToItsClass() {
        var code = instructions(codeOf("fn f(xs: List<string>) -> string { return xs[0]; }", false));

        var load = code.indexOf("AALOAD");
        assertThat(code.get(load + 1)).isEqualTo("CHECKCAST java/lang/String");
    }

    @Test
    void aTagReadIsMasked() {
        var code = instructions(codeOf(
                "enum S { A, B(i32) }\nfn f(xs: List<S>) -> i32 { return match xs[0] { S.A => 0, S.B(n) => n }; }",
                false));

        var load = code.indexOf("BALOAD");
        assertThat(code.subList(load, load + 3)).containsExactly("BALOAD", "SIPUSH 255", "IAND");
    }

    @Test
    void aClassCompiledWithoutTheSettingHasNoBorrowCheck() {
        var code = instructions(codeOf(BORROWING, false));

        assertThat(code).noneMatch(instruction -> instruction.contains(BORROW_CHECKS));
    }

    @Test
    void aClassCompiledWithTheSettingPairsEachReadWithACheck() {
        var code = instructions(codeOf(BORROWING, true));

        var reads = code.stream()
                .filter(instruction -> instruction.contains(BORROW_CHECKS + ".read"))
                .count();
        var checks = code.stream()
                .filter(instruction -> instruction.contains(BORROW_CHECKS + ".check"))
                .count();
        assertThat(reads).isPositive().isEqualTo(checks);
        assertThat(code).anyMatch(instruction -> instruction.contains(BORROW_CHECKS + ".held"));
        assertThat(code).anyMatch(instruction -> instruction.contains(BORROW_CHECKS + ".changed"));
    }

    /// A loop without `var` over an immutable local (milestone 5 design 5.2): the length and the columns the body
    /// reads are read once, before the head; between the head's `if_icmpge` and the back edge, a call-free body
    /// calls nothing; the index advances by `iinc`; nothing touches the pin stack.
    @Test
    void aLoopOverAnImmutableLocalIsAPlainCountedLoop() {
        var code = instructions(codeOf("""
                struct P { x: f32, y: f32, name: string }
                fn f(ps: List<P>) -> f32 {
                    var sum = 0.0;
                    for p in ps { sum += p.x * p.y; }
                    return sum;
                }
                """, false));

        var head = code.indexOf("IF_ICMPGE");
        var backEdge = code.lastIndexOf("GOTO");
        assertThat(head).isPositive();
        assertThat(backEdge).isGreaterThan(head);
        var prologue = code.subList(0, head);
        assertThat(prologue)
                .filteredOn(instruction -> instruction.endsWith(".floatColumn"))
                .hasSize(2);
        assertThat(prologue)
                .filteredOn(instruction -> instruction.endsWith(".length"))
                .hasSize(1);
        assertThat(code).noneMatch(instruction -> instruction.endsWith(".referenceColumn"));
        var loop = code.subList(head, backEdge);
        assertThat(loop).noneMatch(instruction -> instruction.startsWith("INVOKE"));
        assertThat(loop).contains("FALOAD", "IINC");
        assertThat(code).noneMatch(instruction -> instruction.contains("PinStack"));
    }

    /// A loop over a module variable whose body calls a function protects it, after recording the pin stack's
    /// depth, and unwinds to that depth after the loop.
    @Test
    void aProtectedLoopRecordsTheDepthAndUnwindsAfterIt() {
        var code = instructions(codeOf("""
                var items = [1, 2];
                fn grow(n: i32) { items.add(n); }
                fn f() { for item in items { grow(item); } }
                """, false));

        var head = code.indexOf("IF_ICMPGE");
        var depth = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.depth");
        var protect = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.protect");
        var unwind = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.unwindTo");
        assertThat(depth).isNotNegative().isLessThan(protect);
        assertThat(protect).isLessThan(head);
        assertThat(unwind).isGreaterThan(head);
    }

    /// A `for var` loop (milestone 5 design 5.2): after the pin, the columns the alias reads and writes are hoisted
    /// with the length, and the body reads and stores the elements' scalars in the hoisted arrays, calling nothing;
    /// the alias has no local of its own.
    @Test
    void aForVarPinsThenReadsAndWritesTheHoistedColumnsInPlace() {
        var code = instructions(codeOf("""
                struct P { x: f32, y: f32 }
                fn f(ps: List<P>) -> f32 {
                    var local = ps;
                    for var p in local { p.x += p.y; }
                    return 0.0;
                }
                """, false));

        var head = code.indexOf("IF_ICMPGE");
        var backEdge = code.lastIndexOf("GOTO");
        var pin = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.pin");
        var unwind = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.unwindTo");
        assertThat(pin).isPositive().isLessThan(head);
        assertThat(code.subList(pin, head))
                .filteredOn(instruction -> instruction.endsWith(".floatColumn"))
                .hasSize(2);
        var loop = code.subList(head, backEdge);
        assertThat(loop).noneMatch(instruction -> instruction.startsWith("INVOKE"));
        assertThat(loop).contains("FALOAD", "FASTORE", "IINC");
        assertThat(unwind).isGreaterThan(backEdge);
    }

    /// A loop without `var` over a list a `for var` pins first compares their storages (design 5.2): when they are
    /// the same, the loop is live and protects nothing.
    @Test
    void aLoopNestedInAForVarTestsWhetherItIsLive() {
        var code = instructions(codeOf("""
                var items = [1, 2];
                fn grow() -> i32 { return 0; }
                fn f() {
                    for var a in items { for b in items { a += b + grow(); } }
                }
                """, false));

        var pin = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.pin");
        var identity = code.indexOf(code.stream()
                .filter(instruction -> instruction.startsWith("IF_ACMP"))
                .findFirst()
                .orElse(""));
        var protect = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.protect");
        assertThat(pin).isPositive();
        assertThat(identity).isGreaterThan(pin);
        assertThat(protect).isGreaterThan(identity);
    }

    /// A module variable read as the receiver of a lookup whose key is computed by arithmetic and a construction
    /// (milestone 5 design 2.3, R3): no later operand has an effect, so nothing touches the pin stack.
    @Test
    void aReceiverWhoseLaterOperandsHaveNoEffectIsNotProtected() {
        var code = instructions(codeOf("""
                struct Cell { x: i32, y: i32 }
                var cells: Map<Cell, i32> = [:];
                var numbers = [1, 2];
                fn f(i: i32) -> i32 {
                    let found = match cells.get(Cell { x: i % 40, y: i / 40 }) { Some(n) => n, None => 0 };
                    return found + numbers[i * 2 - 1];
                }
                """, false));

        assertThat(code).noneMatch(instruction -> instruction.contains("PinStack"));
    }

    /// A module variable read as the receiver of a read whose index calls a function (milestone 5 design 2.3, R3):
    /// the call may change the variable, so the receiver is protected for the read.
    @Test
    void aReceiverWhoseLaterOperandCallsAFunctionIsProtected() {
        var code = instructions(codeOf("""
                var numbers = [1, 2];
                fn next() -> i32 { return 1; }
                fn f() -> i32 { return numbers[next()]; }
                """, false));

        assertThat(code).contains("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.protect");
    }

    /// The lookup helper of a map whose key has no `string` (milestone 5 design 4.4, 5.3) compares the key scalars
    /// without reading the entries' hashes, which equal keys share anyway.
    @Test
    void aLookupOfAKeyWithoutStringsComparesNoHash() {
        var code = instructions(helperOf("""
                struct Cell { x: i32, y: i32 }
                fn f(cells: Map<Cell, f32>) -> bool { return cells.contains(Cell { x: 1, y: 2 }); }
                """, "$find$"));

        assertThat(code).noneMatch(instruction -> instruction.endsWith(".hashColumn"));
        assertThat(code).contains("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/MapStorage.removedColumn");
    }

    /// The lookup helper of a map whose key has a `string` compares an entry's hash before calling the comparison
    /// of texts.
    @Test
    void aLookupOfAKeyWithAStringComparesTheHashFirst() {
        var code = instructions(
                helperOf("fn f(names: Map<string, i32>) -> bool { return names.contains(\"a\"); }", "$find$"));

        var hashes = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/MapStorage.hashColumn");
        var equals = code.indexOf("INVOKESTATIC be/imgn/script/internal/runtime/support/Strings.equalsNullable");
        assertThat(hashes).isNotNegative().isLessThan(equals);
    }

    /// A search whose predicate is a lambda literal (milestone 6 design 4.2) is one counted loop over the hoisted
    /// columns, with the lambda's body inlined: no call at all between the head and the back edge, so none through
    /// a function value, and no function value made.
    @Test
    void anInlinedSearchIsOneLoopWithoutACall() {
        var code = instructions(codeOf("""
                struct P { x: f32, y: f32 }
                fn f(ps: List<P>, limit: f32) -> bool { return ps.any(fn(p) => p.x * p.y > limit); }
                """, false));

        assertThat(code).filteredOn("IF_ICMPGE"::equals).hasSize(1);
        var head = code.indexOf("IF_ICMPGE");
        var backEdge = code.lastIndexOf("GOTO");
        assertThat(backEdge).isGreaterThan(head);
        var loop = code.subList(head, backEdge);
        assertThat(loop).noneMatch(instruction -> instruction.startsWith("INVOKE"));
        assertThat(loop).contains("FALOAD", "IINC");
        assertThat(code).noneMatch(instruction -> instruction.contains("FunctionValue"));
    }

    /// `removeWhere` with an inlined predicate (milestone 6 design 4.2): the list is checked, then pinned, pass 1
    /// writes a mark per index in a loop that calls nothing else, the pins are undone, and pass 2 removes; the
    /// sandbox audit accepts the runtime members it calls.
    @Test
    void anInlinedRemoveWhereMarksInPassOneAndRemovesAfterTheUnwind() {
        var code = instructions(codeOf("""
                var xs = [1, 2, 3];
                fn f(limit: i32) -> i32 { return xs.removeWhere(fn(x) => x > limit); }
                """, false));

        var check = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/ColumnStorage.checkUnpinned");
        var pin = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.pin");
        var head = code.indexOf("IF_ICMPGE");
        var backEdge = code.lastIndexOf("GOTO");
        var unwind = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/PinStack.unwindTo");
        var remove = code.indexOf("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/ColumnStorage.removeMarked");
        assertThat(check).isNotNegative().isLessThan(pin);
        assertThat(pin).isLessThan(head);
        assertThat(code.subList(head, backEdge))
                .filteredOn(instruction -> instruction.startsWith("INVOKE"))
                .containsExactly("INVOKEVIRTUAL be/imgn/script/internal/runtime/support/ColumnStorage.markForRemoval");
        assertThat(unwind).isGreaterThan(backEdge);
        assertThat(remove).isGreaterThan(unwind);
    }

    private static CodeModel helperOf(String text, String prefix) {
        var bytes =
                compile(text, CompilerSettings.PRODUCTION).classes().getFirst().classBytes();
        return ClassFile.of().parse(bytes).methods().stream()
                .filter(method -> method.methodName().stringValue().startsWith(prefix))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    private static CodeModel codeOf(String text, boolean borrowChecks) {
        var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
        var bytes = compile(text, settings).classes().getFirst().classBytes();
        return ClassFile.of().parse(bytes).methods().stream()
                .filter(method -> method.methodName().equalsString("f"))
                .findFirst()
                .orElseThrow()
                .code()
                .orElseThrow();
    }

    private static CompilationResult compile(String text, CompilerSettings settings) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY, settings);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(GlobalScope.EMPTY.javaClasses())
                        .verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes, GlobalScope.EMPTY.javaClasses()))
                .isEmpty();
        return result;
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
                        + invoke.name().stringValue();
            case TypeCheckInstruction check ->
                check.opcode() + " " + check.type().asInternalName();
            case ConstantInstruction.ArgumentConstantInstruction argument ->
                argument.opcode() + " " + argument.constantValue();
            default -> instruction.opcode().name();
        };
    }
}
