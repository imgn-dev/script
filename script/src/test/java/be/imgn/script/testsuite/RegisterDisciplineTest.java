package be.imgn.script.testsuite;

import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/// [RegisterDiscipline] on hand-made classes: a callee `make()I` that writes the `float` register 0 and
/// returns, and a caller written for each case, which may also call `VectorMath`. The registers object is
/// pushed as `null`: the classes are only checked, never run. Last, the classes the compiler emits for
/// collection code and for calls through function values.
class RegisterDisciplineTest {

    private static final ClassDesc CLASS = ClassDesc.of("script.registers");
    private static final MethodTypeDesc MAKE_TYPE = MethodTypeDesc.of(CD_int);
    private static final MethodTypeDesc CALLER_TYPE = MethodTypeDesc.of(CD_float);

    @Test
    void aCallFollowedByTheStoreOfItsResultAndTheReadOfItsRegisterKeepsTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callMake(code);
            code.istore(0);
            readFloatRegister(code);
            code.fstore(1);
            code.fload(1);
            code.freturn();
        }));

        assertThat(violations).isEmpty();
    }

    /// `VectorMath`'s methods write registers as a script function does (milestone 4 design 7.9).
    @Test
    void aVectorMathCallFollowedByTheReadOfItsRegisterKeepsTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callNormalized2(code);
            code.fstore(0);
            readFloatRegister(code);
            code.fstore(1);
            code.fload(1);
            code.freturn();
        }));

        assertThat(violations).isEmpty();
    }

    @Test
    void anInstructionBetweenAVectorMathCallAndItsReadsBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callNormalized2(code);
            code.fstore(0);
            code.fload(0);
            code.fload(0);
            code.fadd();
            code.fstore(1);
            readFloatRegister(code);
            code.freturn();
        }));

        assertThat(violations)
                .contains("method caller: the call of normalized2 is followed by FADD before the reads of all its"
                        + " registers");
    }

    @Test
    void aCallBetweenACallAndItsReadsBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callMake(code);
            code.istore(0);
            callMake(code);
            code.istore(1);
            readFloatRegister(code);
            readFloatRegister(code);
            code.fadd();
            code.freturn();
        }));

        assertThat(violations)
                .contains("method caller: the call of make is followed by INVOKESTATIC before the reads of all its"
                        + " registers");
    }

    @Test
    void aMissingReadBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callMake(code);
            code.i2f();
            code.freturn();
        }));

        assertThat(violations)
                .contains("method caller: the result of the call of make is not stored right after the call");
    }

    @Test
    void aReadThatFollowsNoCallBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            readFloatRegister(code);
            code.freturn();
        }));

        assertThat(violations).contains("method caller: a register is read at instruction 2, not right after a call");
    }

    @Test
    void aCallBetweenAWriteAndTheReturnBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(ClassFile.of().build(CLASS, classBuilder -> {
            classBuilder.withMethodBody("make", MAKE_TYPE, ClassFile.ACC_STATIC, code -> {
                writeFloatRegister(code);
                code.invokestatic(CLASS, "other", MethodTypeDesc.of(CD_int));
                code.ireturn();
            });
            classBuilder.withMethodBody("other", MethodTypeDesc.of(CD_int), ClassFile.ACC_STATIC, code -> {
                code.iconst_1();
                code.ireturn();
            });
        }));

        assertThat(violations).contains("method make: INVOKESTATIC runs between a register write and the return");
    }

    /// A release of a counted reference (milestone 5 design 5.4 rule 4) is a call like any other: placed between a
    /// call and the reads of its registers, it breaks the discipline.
    @Test
    void aReleaseBetweenACallAndItsReadsBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            callMake(code);
            code.istore(0);
            code.aconst_null();
            invokeStatic(code, CompilerRuntime.COLUMN_STORAGE_RELEASE);
            code.astore(1);
            readFloatRegister(code);
            code.freturn();
        }));

        assertThat(violations)
                .contains("method caller: the call of make is followed by INVOKESTATIC before the reads of all its"
                        + " registers");
    }

    /// An exit unwinds the pin stack (milestone 5 design 3.2) before the return registers are written, never between
    /// a register write and the return.
    @Test
    void anUnwindingBetweenAWriteAndTheReturnBreaksTheDiscipline() {
        var violations = RegisterDiscipline.violations(ClassFile.of().build(CLASS, classBuilder -> {
            classBuilder.withMethodBody("make", MAKE_TYPE, ClassFile.ACC_STATIC, code -> {
                writeFloatRegister(code);
                code.aconst_null();
                code.iconst_0();
                invoke(code, CompilerRuntime.PIN_STACK_UNWIND_TO);
                code.iconst_1();
                code.ireturn();
            });
        }));

        assertThat(violations).contains("method make: INVOKEVIRTUAL runs between a register write and the return");
    }

    /// The code of collections keeps the discipline, with the borrow checker on: structs returned from inside a
    /// `for var`, a protected loop and a nested loop, with counted locals released and the pin stack unwound before
    /// the registers are written; struct results passed as arguments beside a protected collection; and a struct
    /// holding a list returned, read from a list and matched.
    @Test
    void theCodeOfCollectionsKeepsTheDiscipline() {
        var text = """
                struct Hit { at: i32, by: f32 }
                struct Bag { items: List<i32>, weight: f32 }
                var cells = [1, 2, 3];
                var bags = [Bag { items: [1], weight: 0.5 }];
                fn grow() -> i32 { cells.add(1); return 0; }
                fn first(limit: i32) -> Hit {
                    let local = [Hit { at: 1, by: 0.5 }];
                    for var cell in cells {
                        for other in cells { if other > limit { return Hit { at: cell + other, by: 1.0 }; } }
                        cell += 1;
                    }
                    for hit in local { if hit.at == limit { return hit; } }
                    return Hit { at: cells.length + grow(), by: 0.0 };
                }
                fn both(a: Hit, items: List<i32>, b: Hit) -> f32 { return a.by + b.by + f32(items.length); }
                fn bag(i: i32) -> Bag {
                    let found = match bags.get(i) { Some(b) => b, None => Bag { items: [], weight: 0.0 } };
                    return found;
                }
                print(both(first(1), cells, first(2)) + bag(0).weight + f32(bag(1).items.length));
                """;
        var result = Compiler.compile(
                Source.of("registers.script", text),
                "registers",
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION.withBorrowChecks());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();

        for (var compiled : result.classes()) {
            assertThat(RegisterDiscipline.violations(compiled.classBytes())).isEmpty();
        }
    }

    /// A call through a function value returning a struct (milestone 6 design 2.3) reads its registers right
    /// after the store of its result, with the borrow checker on: from a local, an element, a field and a
    /// constant, and a struct holding a list.
    @Test
    void theCallsThroughFunctionValuesKeepTheDiscipline() {
        var text = """
                struct Hit { at: i32, by: f32 }
                struct Bag { items: List<i32>, weight: f32 }
                struct Maker { make: fn(i32) -> Hit }
                fn hit(n: i32) -> Hit { return Hit { at: n, by: 0.5 }; }
                fn bag(n: i32) -> Bag { return Bag { items: [n], weight: 1.5 }; }
                const picked: fn(i32) -> Hit = hit;
                var makers: List<fn(i32) -> Hit> = [hit];
                fn run(maker: Maker) -> f32 {
                    let local = bag;
                    let made = local(2);
                    return makers[0](1).by + maker.make(2).by + picked(3).by + made.weight + f32(made.items[0]);
                }
                print(run(Maker { make: hit }));
                """;
        var result = Compiler.compile(
                Source.of("registers.script", text),
                "registers",
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION.withBorrowChecks());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();

        for (var compiled : result.classes()) {
            assertThat(RegisterDiscipline.violations(compiled.classBytes())).isEmpty();
        }
    }

    /// The resume method of a coroutine (milestone 10 design 4.3) reads the registers of a struct call right after
    /// it, with the borrow checker on, though a reload block or a spill stands around it: struct results stored
    /// into frame variables before a suspension, read after it, in a suspending loop over a list of structs.
    @Test
    void theResumeMethodsOfCoroutinesKeepTheDiscipline() {
        var text = """
                struct Hit { at: i32, by: f32 }
                fn hit(n: i32) -> Hit { return Hit { at: n, by: 0.5 }; }
                coroutine fn walk(hits: List<Hit>) {
                    var best = hit(0);
                    for h in hits {
                        wait next;
                        let next = hit(h.at + 1);
                        if next.by > best.by { best = next; }
                        wait 0.5;
                    }
                    print(best.at);
                }
                start walk([hit(1), hit(2)]);
                """;
        var result = Compiler.compile(
                Source.of("registers.script", text),
                "registers",
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION.withBorrowChecks());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();

        for (var compiled : result.classes()) {
            assertThat(RegisterDiscipline.violations(compiled.classBytes())).isEmpty();
        }
    }

    /// An instruction between a call through a function value and the reads of its registers breaks the
    /// discipline.
    @Test
    void anInstructionBetweenACallThroughAValueAndItsReadsBreaksTheDiscipline() {
        var value = CompilerRuntime.FUNCTION_VALUE;
        var violations = RegisterDiscipline.violations(classWithCaller(code -> {
            code.aconst_null();
            code.aconst_null();
            code.invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", MethodTypeDesc.of(CD_int, value));
            code.istore(0);
            code.iload(0);
            code.iload(0);
            code.iadd();
            code.istore(1);
            readFloatRegister(code);
            code.freturn();
        }));

        assertThat(violations).isNotEmpty();
    }

    /// Returns a class with the callee `make` and a method `caller` whose code `callerCode` writes.
    private static byte[] classWithCaller(Consumer<CodeBuilder> callerCode) {
        return ClassFile.of().build(CLASS, classBuilder -> {
            classBuilder.withMethodBody("make", MAKE_TYPE, ClassFile.ACC_STATIC, code -> {
                writeFloatRegister(code);
                code.iconst_1();
                code.ireturn();
            });
            classBuilder.withMethodBody("caller", CALLER_TYPE, ClassFile.ACC_STATIC, callerCode);
        });
    }

    /// Calls `VectorMath.normalized2` on `(1.0, 1.0)`, with the registers pushed as `null`.
    private static void callNormalized2(CodeBuilder code) {
        var member = CompilerRuntime.VECTOR_MATH_NORMALIZED_2;
        code.aconst_null();
        code.fconst_1();
        code.fconst_1();
        code.invokestatic(member.owner(), member.name(), member.type());
    }

    private static void callMake(CodeBuilder code) {
        code.invokestatic(CLASS, "make", MAKE_TYPE);
    }

    /// Writes `2.0` into the `float` register 0.
    private static void writeFloatRegister(CodeBuilder code) {
        code.aconst_null();
        code.iconst_0();
        code.fconst_2();
        invoke(code, CompilerRuntime.RETURN_REGISTERS_SET_FLOAT);
    }

    /// Reads the `float` register 0.
    private static void readFloatRegister(CodeBuilder code) {
        code.aconst_null();
        code.iconst_0();
        invoke(code, CompilerRuntime.RETURN_REGISTERS_GET_FLOAT);
    }

    private static void invoke(CodeBuilder code, RuntimeMember accessor) {
        code.invokevirtual(accessor.owner(), accessor.name(), accessor.type());
    }

    private static void invokeStatic(CodeBuilder code, RuntimeMember member) {
        code.invokestatic(member.owner(), member.name(), member.type());
    }
}
