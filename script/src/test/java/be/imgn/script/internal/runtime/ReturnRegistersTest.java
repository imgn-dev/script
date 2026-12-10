package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class ReturnRegistersTest {

    private static final int LAST_REGISTER = Limits.REGISTER_COUNT - 1;

    private final ReturnRegisters registers = new ReturnRegisters();
    private final HostEntryState entryState = new HostEntryState(registers, new PinStack(), List::of);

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
        var entry = MethodHandleProxies.asInterfaceInstance(IntUnaryOperator.class, HostEntry.wrap(target, entryState));

        assertThat(entry.applyAsInt(-1)).isEqualTo(-1);
        assertThat(registers.takeReference(0)).isEqualTo("written");
        assertThatThrownBy(() -> entry.applyAsInt(1)).isInstanceOf(ScriptTrap.class);
        assertThat(registers.takeReference(0)).isNull();
    }

    /// A function returning a struct whose value calls a host function that calls back into the VM, where an exported
    /// function calls another struct-returning function: each evaluates its value into locals before it writes a
    /// register, so the inner call cannot overwrite the outer's registers (milestone 4 design 7.4).
    @Test
    void aStructReturnedAroundACallBackIntoTheVmKeepsItsOwnScalars() throws ReflectiveOperationException {
        var printed = new ArrayList<String>();
        var vm = Engine.create().newVm(printed::add);
        var callBack = MethodHandles.lookup()
                .findStatic(
                        ReturnRegistersTest.class, "callBack", MethodType.methodType(int.class, Vm.class, int.class));
        vm.defineFunction("host.back", MethodHandles.insertArguments(callBack, 0, vm));
        vm.load(Source.of("game.script", """
                struct Pair { a: i32, b: f32, c: string }
                fn inner(n: i32) -> Pair { return Pair { a: n, b: 1.5, c: "inner" }; }
                export fn callback(n: i32) -> i32 {
                    let p = inner(n + 100);
                    return p.a;
                }
                fn outer(n: i32) -> Pair { return Pair { c: "outer", a: host.back(n), b: 2.5 }; }
                export fn run() -> i32 {
                    let r = outer(5);
                    print("${r.a} ${r.b} ${r.c}");
                    return r.a;
                }
                """));

        assertThat(vm.function("game", "run", IntSupplier.class).getAsInt()).isEqualTo(105);
        assertThat(printed).containsExactly("105 2.5 outer");
    }

    /// A host bridge calls every accessor of its record arguments before it calls its function, and reads all the
    /// function's registers before it builds the result's record (milestone 4 design 8.3): an accessor that calls
    /// back into the VM, where the bridge of another struct-returning function writes and reads the registers,
    /// cannot disturb the outer call's value.
    @Test
    void aBridgeWhoseAccessorCallsBackIntoTheVmReturnsItsOwnValue() {
        var vm = Engine.builder().declareStruct(CallingBackSpot.class).build().newVm(_ -> {});
        vm.load(Source.of("game.script", """
                export fn far() -> CallingBackSpot { return CallingBackSpot { x: 100.0, y: 200.0 }; }
                export fn flipped(spot: CallingBackSpot) -> CallingBackSpot {
                    return CallingBackSpot { x: spot.y, y: spot.x };
                }
                """));
        var far = entryPoint(vm, "game", "far", SpotSource.class);
        var flipped = entryPoint(vm, "game", "flipped", SpotFlip.class);
        var farAway = new ArrayList<CallingBackSpot>();
        CallingBackSpot.callBackOnRead(() -> {
            farAway.add(far.get());
            return 0;
        });
        try {
            assertThat(flipped.flip(new CallingBackSpot(1, 2))).isEqualTo(new CallingBackSpot(2, 1));
            assertThat(vm.call("game", "flipped", new CallingBackSpot(3, 4))).isEqualTo(new CallingBackSpot(4, 3));
        } finally {
            CallingBackSpot.callBackOnRead(null);
        }
        assertThat(farAway).containsExactly(new CallingBackSpot(100, 200), new CallingBackSpot(100, 200));
    }

    /// A record crosses an engine's host function in generated code, not through registers (milestone 4 design 8.2):
    /// two VMs on two threads call the function's one call site many times at once, and each reads the values of
    /// its own calls.
    @Test
    void twoVmsOnTwoThreadsReadTheirOwnRecordsFromOneEnginesHostFunction()
            throws ReflectiveOperationException, InterruptedException, ExecutionException {
        var spot = MethodHandles.lookup()
                .findStatic(ReturnRegistersTest.class, "spot", MethodType.methodType(ProbeSpot.class, int.class));
        var engine = Engine.builder()
                .declareStruct(ProbeSpot.class)
                .defineFunction("host.spot", spot)
                .build();
        var source = Source.of("game.script", """
                export fn mismatches(first: i32) -> i32 {
                    var mismatches = 0;
                    var n = first;
                    while n < first + 2000 {
                        let found = host.spot(n);
                        if found.x != f32(n) || found.y != f32(-n) { mismatches += 1; }
                        n += 1;
                    }
                    return mismatches;
                }
                """);
        var vms = List.of(engine.newVm(_ -> {}), engine.newVm(_ -> {}));
        for (var vm : vms) {
            vm.load(source);
        }
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(vms.size())) {
            var results = new ArrayList<Future<Integer>>();
            for (var index = 0; index < vms.size(); index++) {
                var mismatches = vms.get(index).function("game", "mismatches", IntUnaryOperator.class);
                var first = index * 1_000_000;
                results.add(executor.submit(() -> {
                    start.await();
                    var total = 0;
                    for (var round = 0; round < 50; round++) {
                        total += mismatches.applyAsInt(first + round);
                    }
                    return total;
                }));
            }
            start.countDown();
            for (var result : results) {
                assertThat(result.get()).isZero();
            }
        }
    }

    /// Every caller reads every register of a result, whether it uses it or not, and reading a reference register
    /// clears it: no host object stays reachable through the registers.
    @Test
    void noObjectStaysInTheRegistersAfterAStructWithAnObjectIsReturnedUsedOrDiscarded() {
        var printed = new ArrayList<String>();
        var engine = Engine.builder().declareClass(ProbeGadget.class).build();
        var vm = engine.newVm(printed::add);

        vm.load(Source.of("spawn.script", """
                struct Spawn { delay: i32, gadget: ProbeGadget, label: string }
                fn spawn(name: string) -> Spawn {
                    return Spawn { delay: 1, gadget: new ProbeGadget(2), label: name };
                }
                fn play() {
                    let used = spawn("Aria");
                    print("${used.label} ${used.gadget.count}");
                    spawn("Brom");
                }
                play();
                """));

        assertThat(printed).containsExactly("Aria 2");
        assertNoReferenceIsHeld(ApiAccess.factory().runtimeOf(vm).registers());
    }

    /// A stack overflow can strike between a register write and its read; the host entry then clears the reference
    /// registers (milestone 4 design 7.4).
    @Test
    void noObjectStaysInTheRegistersAfterARecursionOfStructReturningFunctionsOverflows() {
        var vm = Engine.create().newVm(_ -> {});

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("deep.script", """
                struct Node { depth: i32, label: string, note: string }
                fn leaf(n: i32) -> Node { return Node { depth: n, label: "leaf", note: "note" }; }
                fn down(n: i32) -> Node {
                    let here = leaf(n);
                    let next = down(n + 1);
                    return Node { depth: next.depth, label: here.label, note: next.note };
                }
                print(down(0).depth);
                """)));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertNoReferenceIsHeld(ApiAccess.factory().runtimeOf(vm).registers());
    }

    private static void assertNoReferenceIsHeld(ReturnRegisters registers) {
        for (var register = 0; register < Limits.REGISTER_COUNT; register++) {
            assertThat(registers.takeReference(register))
                    .as("register %d", register)
                    .isNull();
        }
    }

    /// The host function `host.spot`: the record `(n, -n)`.
    static ProbeSpot spot(int n) {
        return new ProbeSpot(n, -n);
    }

    /// The host function `host.back`: calls the exported function `callback` of the module `game` of `vm`.
    static int callBack(Vm vm, int value) {
        return vm.function("game", "callback", IntUnaryOperator.class).applyAsInt(value);
    }

    /// Returns a host entry, as a [Runnable], into a VM of [#registers], whose target is the static method
    /// `methodName` of this class bound to the registers.
    private Runnable entry(String methodName) throws ReflectiveOperationException {
        MethodHandle target = MethodHandles.lookup()
                .findStatic(
                        ReturnRegistersTest.class, methodName, MethodType.methodType(void.class, ReturnRegisters.class))
                .bindTo(registers);
        return MethodHandleProxies.asInterfaceInstance(Runnable.class, HostEntry.wrap(target, entryState));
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

    /// Returns an entry point into the exported function `functionName` of the module `moduleName` of `vm` through
    /// `functionalInterface`, made as `vm.function` makes it but without its check of a host interface: the
    /// interfaces of this package are not host interfaces, since the module does not export it.
    private static <F> F entryPoint(Vm vm, String moduleName, String functionName, Class<F> functionalInterface) {
        var method = functionalInterface.getMethods()[0];
        return ApiAccess.factory().runtimeOf(vm).function(moduleName, functionName, functionalInterface, method);
    }

    /// A host interface returning the record [CallingBackSpot], declared as a struct.
    public interface SpotSource {
        CallingBackSpot get();
    }

    /// A host interface taking and returning the record [CallingBackSpot], declared as a struct.
    public interface SpotFlip {
        CallingBackSpot flip(CallingBackSpot spot);
    }
}
