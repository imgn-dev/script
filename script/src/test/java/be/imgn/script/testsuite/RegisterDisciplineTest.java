package be.imgn.script.testsuite;

import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/// [RegisterDiscipline] on hand-made classes: a callee `make()I` that writes the `float` register 0 and returns, and a
/// caller written for each case, which may also call `VectorMath`. The registers object is pushed as `null`: the
/// classes are only checked, never run.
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
}
