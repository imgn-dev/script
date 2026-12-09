package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class ReturnRegistersTest {

    private static final int LAST_REGISTER = Limits.REGISTER_COUNT - 1;

    private final ReturnRegisters registers = new ReturnRegisters();

    @Test
    void eachRegisterKeepsWhatWasWritten() {
        registers.setInt(0, 7);
        registers.setInt(LAST_REGISTER, -1);
        registers.setFloat(0, 0.5f);
        registers.setFloat(LAST_REGISTER, -0.0f);
        registers.setReference(0, "first");
        registers.setReference(LAST_REGISTER, "last");

        assertThat(registers.getInt(0)).isEqualTo(7);
        assertThat(registers.getInt(LAST_REGISTER)).isEqualTo(-1);
        assertThat(registers.getFloat(0)).isEqualTo(0.5f);
        assertThat(Float.floatToRawIntBits(registers.getFloat(LAST_REGISTER)))
                .isEqualTo(Float.floatToRawIntBits(-0.0f));
        assertThat(registers.takeReference(0)).isEqualTo("first");
        assertThat(registers.takeReference(LAST_REGISTER)).isEqualTo("last");
    }

    @Test
    void thereAreAsManyRegistersAsScalarsAfterTheFirst() {
        assertThat(Limits.REGISTER_COUNT).isEqualTo(Limits.MAX_SCALARS - 1);
        assertThatThrownBy(() -> registers.setInt(Limits.REGISTER_COUNT, 0))
                .isInstanceOf(ArrayIndexOutOfBoundsException.class);
    }

    @Test
    void takingAReferenceClearsItsRegister() {
        registers.setReference(3, "held");

        assertThat(registers.takeReference(3)).isEqualTo("held");
        assertThat(registers.takeReference(3)).isNull();
    }

    @Test
    void clearingTheReferencesClearsEveryReferenceRegisterOnly() {
        registers.setReference(0, "first");
        registers.setReference(LAST_REGISTER, "last");
        registers.setInt(0, 1);

        registers.clearReferences();

        assertThat(registers.takeReference(0)).isNull();
        assertThat(registers.takeReference(LAST_REGISTER)).isNull();
        assertThat(registers.getInt(0)).isEqualTo(1);
    }

    @Test
    void aHostEntryKeepsTheReferencesWhenItsTargetReturns() throws ReflectiveOperationException {
        var entry = entry("writeAndReturn");

        entry.run();

        assertThat(registers.takeReference(0)).isEqualTo("written");
    }

    @Test
    void aHostEntryClearsTheReferencesWhenItsTargetTraps() throws ReflectiveOperationException {
        var entry = entry("writeAndTrap");

        assertThatThrownBy(entry::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INVALID_ARGUMENT));
        assertThat(registers.takeReference(0)).isNull();
    }

    @Test
    void aHostEntryClearsTheReferencesWhenItsTargetThrowsAnUncheckedException() throws ReflectiveOperationException {
        var entry = entry("writeAndFail");

        assertThatThrownBy(entry::run).isInstanceOf(IllegalStateException.class);
        assertThat(registers.takeReference(0)).isNull();
    }

    @Test
    void aHostEntryClearsTheReferencesWhenItsTargetOverflowsTheStack() throws ReflectiveOperationException {
        var entry = entry("writeAndOverflow");

        assertThatThrownBy(entry::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED));
        assertThat(registers.takeReference(0)).isNull();
    }

    /// An entry with parameters and a result: the handlers take the target's arguments and return its type.
    @Test
    void aHostEntryOfAnyTypeClearsTheReferences() throws ReflectiveOperationException {
        var target = MethodHandles.lookup()
                .findStatic(
                        ReturnRegistersTest.class,
                        "writeAndOverflowWith",
                        MethodType.methodType(int.class, ReturnRegisters.class, int.class))
                .bindTo(registers);
        var entry = MethodHandleProxies.asInterfaceInstance(IntUnaryOperator.class, HostEntry.wrap(target, registers));

        assertThat(entry.applyAsInt(-1)).isEqualTo(-1);
        assertThat(registers.takeReference(0)).isEqualTo("written");
        assertThatThrownBy(() -> entry.applyAsInt(1)).isInstanceOf(ScriptTrap.class);
        assertThat(registers.takeReference(0)).isNull();
    }

    /// Returns a host entry, as a [Runnable], into a VM of [#registers], whose target is the static method
    /// `methodName` of this class bound to the registers.
    private Runnable entry(String methodName) throws ReflectiveOperationException {
        MethodHandle target = MethodHandles.lookup()
                .findStatic(
                        ReturnRegistersTest.class, methodName, MethodType.methodType(void.class, ReturnRegisters.class))
                .bindTo(registers);
        return MethodHandleProxies.asInterfaceInstance(Runnable.class, HostEntry.wrap(target, registers));
    }

    // The targets below are package-private, not private, because only their method handles use them.

    static void writeAndReturn(ReturnRegisters registers) {
        registers.setReference(0, "written");
    }

    static void writeAndTrap(ReturnRegisters registers) {
        registers.setReference(0, "written");
        throw ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
    }

    static void writeAndFail(ReturnRegisters registers) {
        registers.setReference(0, "written");
        throw new IllegalStateException("the target fails");
    }

    /// Writes a register, then throws the error a script's runaway recursion raises.
    static void writeAndOverflow(ReturnRegisters registers) {
        registers.setReference(0, "written");
        throw new StackOverflowError();
    }

    /// Writes a register, then returns `value` if it is negative and overflows otherwise.
    static int writeAndOverflowWith(ReturnRegisters registers, int value) {
        registers.setReference(0, "written");
        if (value >= 0) {
            throw new StackOverflowError();
        }
        return value;
    }
}
