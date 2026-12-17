package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// What an ended coroutine keeps (milestone 10 design 4.1): a handle may outlive its coroutine for as long as the
/// script likes, while the VM size counts it as 8 bytes, so the handle drops its coroutine's frame, its run state,
/// at the end, and keeps it only while it holds a result its owner can still take. A rolled-back end gives the
/// handle its frame back.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class EndedCoroutineTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// The `i32` frame variables of the probe's coroutine, live across its suspension.
    private static final int VARIABLES = 400;

    /// The coroutines the probe starts, each ending inside its `start`.
    private static final int STARTED = 1000;

    /// The bytes of the result of the held-result test's child in the VM size: three `f32` and one `i32` scalar.
    private static final long RESULT_BYTES = 16;

    private final List<String> printed = new ArrayList<>();

    /// The review's probe: coroutines with a large frame, each ending inside its `start`, kept by handles in a
    /// list. Each ended one keeps no frame, so the heap it keeps is its handle's, a constant; a suspended one of
    /// the same function has its full frame.
    @Test
    void anEndedHandleKeepsNoFrame() {
        var vm = Engine.builder().metering(true).build().newVm(printed::add);
        vm.load(Source.of("m.script", probeModule()));
        vm.call("m", "fill", 1);
        var empty = vm.size();

        vm.call("m", "fill", STARTED);

        var handles = (ColumnStorage) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "hs"));
        var column = handles.referenceColumn(0);
        for (var index = 0; index < handles.length(); index++) {
            var handle = (CoroutineHandle) Objects.requireNonNull(column[index]);
            assertThat(handle.done()).isTrue();
            assertThat(handle.isFinished()).isTrue();
            assertThat(handle.frame()).isNull();
        }
        assertThat(vm.size() - empty).isLessThan(16L * STARTED);
        VmInvariants.check(vm);
        vm.call("m", "keepOne");
        var suspended = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "kept"));
        assertThat(Objects.requireNonNull(suspended.frame()).slotArraysLength()).isGreaterThanOrEqualTo(VARIABLES);
        VmInvariants.check(vm);
    }

    /// A handle keeps its function's resume slot, its frame and how its coroutine ended, nothing more: two
    /// references and an `int`, so that an ended handle, without its frame, is 24 bytes of heap with compressed
    /// references, its header included (design 14).
    @Test
    void aHandleHoldsTwoReferencesAndAnInt() {
        var fields = Arrays.stream(CoroutineHandle.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .map(field -> field.getType().getSimpleName() + " " + field.getName())
                .toList();

        assertThat(fields).containsExactlyInAnyOrder("FunctionSlot resumeSlot", "CoroutineFrame frame", "int status");
    }

    /// Handles whose coroutines ended without frames still answer joins: `wait handle;` on one that finished goes
    /// on at once, on one that was cancelled ends the waiter as cancelled; `cancel()` on either changes nothing.
    @Test
    void anEndedHandleAnswersJoinsWithoutItsFrame() {
        var vm = Engine.builder().build().newVm(printed::add);
        vm.load(Source.of("m.script", """
                coroutine fn quick() {}
                coroutine fn slow() { wait next; }
                coroutine fn joiner(a: Coroutine, b: Coroutine) {
                    wait next;
                    wait a;
                    print("after a");
                    wait b;
                    print("after b");
                }
                var a = start quick();
                var b = start slow();
                var w = start joiner(a, b);
                export fn stop() { b.cancel(); a.cancel(); b.cancel(); }
                """));
        vm.call("m", "stop");
        var a = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "a"));
        var b = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "b"));
        var w = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "w"));

        assertThat(a.isFinished()).isTrue();
        assertThat(a.frame()).isNull();
        assertThat(b.done()).isTrue();
        assertThat(b.isFinished()).isFalse();
        assertThat(b.frame()).isNull();
        VmInvariants.check(vm);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("after a");
        assertThat(w.done()).isTrue();
        assertThat(w.isFinished()).isFalse();
        assertThat(w.frame()).isNull();
        VmInvariants.check(vm);
    }

    /// An owned child that finished keeps its frame, with its result arrays and no slot arrays, until its owner
    /// takes the result: here its owner's starting module is disabled, so the result waits; enabled, the owner
    /// takes it, and the child's handle drops the frame.
    @Test
    void anEndedChildKeepsItsResultUntilItsOwnerTakesIt() {
        var vm = Engine.builder().build().newVm(printed::add);
        vm.load(Source.of("quests.script", """
                coroutine fn child() -> List<i32> {
                    var n = 3;
                    wait next;
                    return [1, 2, n];
                }
                export coroutine fn parent() {
                    let items = wait child();
                    print(items.length);
                }
                """));
        vm.load(Source.of("game.script", """
                import quests;
                var handle = start quests.parent();
                """));
        vm.disableModule("game");
        vm.advance(FRAME);
        vm.advance(FRAME);
        var parent = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "game", "handle"));
        var child =
                Objects.requireNonNull(Objects.requireNonNull(parent.frame()).joined());
        var childFrame = Objects.requireNonNull(child.frame());

        assertThat(child.isFinished()).isTrue();
        assertThat(childFrame.holdsResult()).isTrue();
        assertThat(childFrame.hasResultArrays()).isTrue();
        assertThat(childFrame.slotArraysLength()).isZero();
        VmInvariants.check(vm);
        vm.enableModule("game");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("3");
        assertThat(childFrame.holdsResult()).isFalse();
        assertThat(childFrame.hasResultArrays()).isFalse();
        assertThat(child.frame()).isNull();
        assertThat(parent.done()).isTrue();
        assertThat(parent.frame()).isNull();
        VmInvariants.check(vm);
    }

    /// In a metered VM, the scalars of a result an owned child holds stay in the VM size until its owner takes it
    /// (design 7.2): the size a disabled module's held owner leaves is the walk's, and it drops by the result's
    /// scalars once the owner took them, the child's ended frame counting nothing.
    @Test
    void aHeldResultStaysInTheVmSizeUntilItsOwnerTakesIt() {
        var vm = Engine.builder().metering(true).build().newVm(printed::add);
        vm.load(Source.of("quests.script", """
                struct Point { x: f32, y: f32, z: f32, w: i32 }
                coroutine fn child() -> Point {
                    wait next;
                    return Point { x: 1.0, y: 2.0, z: 3.0, w: 4 };
                }
                export coroutine fn parent() {
                    let p = wait child();
                    print(p.w);
                }
                """));
        vm.load(Source.of("game.script", """
                import quests;
                var handle = start quests.parent();
                """));
        vm.disableModule("game");
        var waiting = vm.size();
        vm.advance(FRAME);
        vm.advance(FRAME);
        var parent = Objects.requireNonNull(
                ((CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "game", "handle"))).frame());
        var child =
                Objects.requireNonNull(Objects.requireNonNull(parent.joined()).frame());

        assertThat(child.holdsResult()).isTrue();
        VmInvariants.check(vm);
        var held = vm.size();
        assertThat(waiting - held).isEqualTo(child.bytes() - RESULT_BYTES);
        vm.enableModule("game");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("4");
        assertThat(held - vm.size()).isEqualTo(RESULT_BYTES + parent.bytes());
        VmInvariants.check(vm);
    }

    /// A cancel inside a transaction that rolls back gives the handle its frame back, with its slots and their
    /// values: the coroutine resumes as if it had never ended, and so does one whose end a rolled-back tick made.
    @Test
    void aRolledBackEndGetsItsSlotsBack() {
        var vm = Engine.builder().build().newVm(printed::add);
        vm.load(Source.of("m.script", """
                coroutine fn steps(n: i32, items: List<i32>) {
                    wait next;
                    print(n + items.length);
                }
                var first = start steps(10, [1, 2]);
                var second = start steps(20, [1]);
                export fn stop() { first.cancel(); }
                """));
        var first = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "first"));
        var second = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "second"));
        var firstFrame = Objects.requireNonNull(first.frame());
        var slots = firstFrame.slotArraysLength();

        rollBack(vm, () -> vm.call("m", "stop"));
        assertThat(first.done()).isFalse();
        assertThat(first.frame()).isSameAs(firstFrame);
        assertThat(firstFrame.slotArraysLength()).isEqualTo(slots);
        VmInvariants.check(vm);
        rollBack(vm, () -> vm.advance(FRAME));
        assertThat(second.done()).isFalse();
        assertThat(Objects.requireNonNull(second.frame()).slotArraysLength()).isEqualTo(slots);
        VmInvariants.check(vm);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("12", "21", "12", "21");
        assertThat(first.frame()).isNull();
        assertThat(second.frame()).isNull();
        VmInvariants.check(vm);
    }

    /// Returns the probe's module: `big`, a coroutine of [#VARIABLES] `i32` variables live across a suspension
    /// that happens only if `flag` is set, `fill(n)`, which starts `n` of them with `flag` unset and keeps their
    /// handles in `hs`, and `keepOne()`, which starts one that suspends, kept in `kept`.
    private static String probeModule() {
        var text = new StringBuilder("var hs: List<Coroutine> = [];\nvar flag = false;\n");
        text.append("coroutine fn big() {\n");
        for (var index = 0; index < VARIABLES; index++) {
            text.append("    var v").append(index).append(" = ").append(index).append(";\n");
        }
        text.append("    if flag { wait next; }\n    var sum = 0;\n");
        for (var index = 0; index < VARIABLES; index++) {
            text.append("    sum += v").append(index).append(";\n");
        }
        text.append("}\n");
        text.append("export fn fill(n: i32) { for i in 0..n { hs.add(start big()); } }\n");
        text.append("var kept = start big();\n");
        text.append("export fn keepOne() {\n    flag = true;\n    kept = start big();\n}\n");
        return text.toString();
    }

    /// Runs `action` in a transaction that the host aborts once it ran.
    private static void rollBack(Vm vm, Runnable action) {
        assertThatThrownBy(() -> vm.transaction(() -> {
                    action.run();
                    throw new IllegalStateException("aborted");
                }))
                .hasMessage("aborted");
    }
}
