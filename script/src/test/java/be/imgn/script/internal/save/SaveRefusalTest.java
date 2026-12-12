package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SaveFixtures.Item;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.ValueCodec;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// What a save refuses (milestone 7 design 3.2, 5.2): a Java object it cannot write, named by its path (W1,
/// W2); a save that is not between calls (SP1); any use of the VM while it saves (SP3); and VM state that
/// breaks the invariants of the moment between calls (SP2), after the recount of dirty counts.
class SaveRefusalTest {

    private static final String MONSTER = SaveFixtures.Monster.class.getName();
    private static final String NOT_BETWEEN_CALLS = "a VM can be saved only between calls into it";
    private static final String IN_USE = "the VM cannot be used while it is saved, restored or reloaded";

    private final List<String> printed = new ArrayList<>();

    private Engine.Builder builder() {
        return Engine.builder()
                .declareClass(SaveFixtures.Monster.class)
                .declareClass(Item.class)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(SaveFixtures.CheckBox.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .declareClass(CallbackFixtures.Callback.class)
                .declareEvent("a")
                .defineFunction("monster", SaveFixtures.MonsterSource.class, SaveFixtures.Monster::new)
                .defineFunction("item", SaveFixtures.ItemSource.class, Item::new);
    }

    private Vm vmOf(String script) {
        var vm = builder().build().newVm(printed::add);
        vm.load(Source.of("m.script", script));
        return vm;
    }

    private Vm vmWithCodec(ValueCodec<Item> codec, String script) {
        var vm = builder().declareCodec("item", Item.class, codec).build().newVm(printed::add);
        vm.load(Source.of("m.script", script));
        return vm;
    }

    private static void assertRefused(Vm vm, String path) {
        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: no codec for " + MONSTER + " at '" + path + "'");
        VmInvariants.check(vm);
    }

    @Test
    void aJavaObjectWithoutCodecInAFieldIsNamedByItsPath() {
        var vm = vmOf("""
                struct Combat { hp: i32, target: Monster }
                var combat = Combat { hp: 3, target: monster(3) };
                """);

        assertRefused(vm, "m.combat.target");
    }

    @Test
    void aVariantFieldIsNamedByVariantAndFieldOrPosition() {
        var positional = vmOf("""
                enum Slot { Empty, Held { what: Monster }, Pair(i32, Monster) }
                var slot = Slot.Pair(1, monster(3));
                """);
        var named = vmOf("""
                enum Slot { Empty, Held { what: Monster }, Pair(i32, Monster) }
                var slot = Slot.Held { what: monster(3) };
                """);

        assertRefused(positional, "m.slot.Pair.1");
        assertRefused(named, "m.slot.Held.what");
    }

    @Test
    void anElementIsNamedByItsIndex() {
        var vm = vmOf("""
                var list: List<Monster?> = [null, monster(2)];
                """);

        assertRefused(vm, "m.list[1]");
    }

    @Test
    void aMapValueIsNamedByTheTextOfItsKey() {
        var vm = vmOf("""
                var bosses = [3: monster(9)];
                var named = ["Ogre": monster(9)];
                """);
        var byName = vmOf("var named = [\"Ogre\": monster(9)];");

        assertRefused(vm, "m.bosses[3]");
        assertRefused(byName, "m.named[\"Ogre\"]");
    }

    @Test
    void aCaptureIsNamedByItsName() {
        var vm = vmOf("""
                fn make(target: Monster) -> fn() -> i32 {
                    return fn() => target.hp();
                }
                var f = make(monster(1));
                """);

        assertRefused(vm, "m.f.target");
    }

    /// A subscription only its event's registry holds is named by the event and its position there (W2).
    @Test
    void aSubscriptionHandlerIsNamedThroughItsEvent() {
        var vm = vmOf("""
                fn watch(target: Monster) {
                    events.a.subscribe(fn() => print("${target.hp()}"));
                }
                events.a.subscribe(fn() => print("first"));
                watch(monster(1));
                """);

        assertRefused(vm, "events.a[1].handler.target");
    }

    /// A function a script gave the host is a Java proxy there; stored back into VM state, it is a Java object
    /// like any other, without a codec (K7).
    @Test
    void aJavaProxyStoredBackHasNoCodec() {
        var vm = builder().build().newVm(printed::add);
        vm.defineReadOnlyVariable("box", ScriptType.of(SaveFixtures.CheckBox.class), new SaveFixtures.CheckBox());
        vm.load(Source.of("m.script", """
                box.put(fn(n) => n > 1);
                var check = box.get();
                """));

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("cannot save: no codec for ")
                .hasMessageEndingWith(" at 'm.check'");
        VmInvariants.check(vm);
    }

    /// A codec's exception is the cause of the save's failure, which names the codec and the path; the VM is
    /// usable afterwards.
    @Test
    void aCodecThatThrowsFailsTheSaveWithItsExceptionAsCause() {
        var failure = new IOException("disk full");
        var vm = vmWithCodec(
                new ItemCodec() {
                    @Override
                    public void write(Item value, DataOutput output) throws IOException {
                        throw failure;
                    }
                },
                """
                var list = [item(1)];
                export fn length() -> i32 { return list.length; }
                """);

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: codec 'item' failed at 'm.list[0]'")
                .hasCause(failure);
        assertThat(vm.call("m", "length")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    @Test
    void aCodecThatThrowsAnUncheckedExceptionFailsTheSaveToo() {
        var failure = new IllegalArgumentException("no id");
        var vm = vmWithCodec(
                new ItemCodec() {
                    @Override
                    public void write(Item value, DataOutput output) {
                        throw failure;
                    }
                },
                "var held = item(1);");

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: codec 'item' failed at 'm.held'")
                .hasCause(failure);
    }

    @Test
    void aHostFunctionCannotSave() {
        var vm = builder().build().newVm(printed::add);
        var refusals = new ArrayList<Throwable>();
        vm.defineFunction("saveNow", CallbackFixtures.Callback.class, () -> refusals.add(catchThrowable(vm::save)));
        vm.load(Source.of("m.script", "export fn run() { saveNow(); }"));

        vm.call("m", "run");

        assertThat(refusals)
                .singleElement()
                .satisfies(refusal -> assertThat(refusal)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(NOT_BETWEEN_CALLS));
        VmInvariants.check(vm);
    }

    /// A script function the host calls through its proxy, outside any call, is a call into the VM: a host
    /// function it calls cannot save.
    @Test
    void aCallbackCannotSave() {
        var vm = builder().build().newVm(printed::add);
        var keeper = new CallbackFixtures.Keeper();
        var refusals = new ArrayList<Throwable>();
        vm.defineReadOnlyVariable("keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        vm.defineFunction("saveNow", CallbackFixtures.Callback.class, () -> refusals.add(catchThrowable(vm::save)));
        vm.load(Source.of("m.script", "keeper.keep(fn() => saveNow());"));

        keeper.runFirst();

        assertThat(refusals)
                .singleElement()
                .satisfies(refusal -> assertThat(refusal)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(NOT_BETWEEN_CALLS));
        VmInvariants.check(vm);
    }

    @Test
    void anEventTrapListenerCannotSave() {
        var vm = vmOf("""
                on a() {
                    let zero = 0;
                    print("${1 / zero}");
                }
                """);
        var refusals = new ArrayList<Throwable>();
        vm.setEventTrapListener((_, _) -> refusals.add(catchThrowable(vm::save)));

        vm.raise("a");

        assertThat(refusals)
                .singleElement()
                .satisfies(refusal -> assertThat(refusal)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(NOT_BETWEEN_CALLS));
        VmInvariants.check(vm);
    }

    /// A codec runs inside the save: it can neither save again (SP1) nor use the VM or any of its handles (SP3).
    /// The save, whose codec caught those refusals, completes, and the VM is usable afterwards.
    @Test
    void aCodecCanNeitherSaveNorUseTheVm() {
        var refusals = new ArrayList<Throwable>();
        var vms = new ArrayList<Vm>();
        var handles = new ArrayList<Runnable>();
        var vm = builder()
                .declareCodec("item", Item.class, new ItemCodec() {
                    @Override
                    public void write(Item value, DataOutput output) throws IOException {
                        var current = vms.getFirst();
                        refusals.add(catchThrowable(current::save));
                        refusals.add(catchThrowable(() -> current.call("m", "length")));
                        refusals.add(catchThrowable(() -> current.evaluate("1 + 1")));
                        refusals.add(catchThrowable(() -> current.variable("gold")));
                        refusals.add(catchThrowable(() -> current.random().nextF32()));
                        for (var handle : handles) {
                            refusals.add(catchThrowable(handle::run));
                        }
                        super.write(value, output);
                    }
                })
                .declareHostArray("speeds", ScriptType.F32)
                .build()
                .newVm(printed::add);
        vms.add(vm);
        vm.load(Source.of("m.script", """
                var held = item(1);
                export fn length() -> i32 { return 1; }
                """));
        var gold = vm.defineVariable("gold", ScriptType.I32, 7);
        var speeds = vm.hostArray("speeds");
        var random = vm.random();
        var length = vm.function("m", "length", IntSupplier.class);
        var snippet = vm.snippet("2 + 2", IntSupplier.class);
        var results = new int[1];
        handles.add(() -> results[0] = gold.getInt());
        handles.add(() -> gold.setInt(8));
        handles.add(() -> results[0] = speeds.length());
        handles.add(() -> random.seed(3));
        handles.add(() -> results[0] = length.getAsInt());
        handles.add(() -> results[0] = snippet.getAsInt());

        var save = vm.save();

        assertThat(save).isNotEmpty();
        assertThat(refusals)
                .hasSize(11)
                .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(IllegalStateException.class));
        assertThat(refusals.getFirst()).hasMessage(NOT_BETWEEN_CALLS);
        assertThat(refusals.subList(1, refusals.size()))
                .allSatisfy(refusal -> assertThat(refusal).hasMessage(IN_USE));
        assertThat(gold.getInt()).isEqualTo(7);
        assertThat(length.getAsInt()).isEqualTo(1);
        assertThat(snippet.getAsInt()).isEqualTo(4);
        VmInvariants.check(vm);
    }

    /// A codec that lets SP3's refusal escape fails the save with it as the cause.
    @Test
    void aCodecCallingTheVmFailsTheSave() {
        var vms = new ArrayList<Vm>();
        var vm = vmWithCodec(
                new ItemCodec() {
                    @Override
                    public void write(Item value, DataOutput output) {
                        vms.getFirst().call("m", "length");
                    }
                },
                """
                var held = item(1);
                export fn length() -> i32 { return 1; }
                """);
        vms.add(vm);

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: codec 'item' failed at 'm.held'")
                .cause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(IN_USE);
        assertThat(vm.call("m", "length")).isEqualTo(1);
    }

    /// Dirty counts are recounted by the save first, as the next call would (SP2): the bytes are those the VM
    /// saves after a call recounted them.
    @Test
    void dirtyCountsAreRecountedBeforeTheSave() {
        var dirty = dirtyVm();
        var recounted = dirtyVm();
        recounted.call("m", "touch");
        assertThat(VmInvariants.countsDirty(recounted)).isFalse();

        var save = dirty.save();

        assertThat(VmInvariants.countsDirty(dirty)).isFalse();
        VmInvariants.check(dirty);
        assertThat(save).isEqualTo(recounted.save());
    }

    private Vm dirtyVm() {
        var vm = vmOf("""
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn divide(n: i32) -> i32 {
                    var local = [n];
                    local.add(n);
                    return show(log, 10 / n) + local.length;
                }
                export fn touch() {}
                """);
        var divide = vm.function("m", "divide", IntUnaryOperator.class);
        // The division traps before any release in the body: the first release is the cleanup handler's.
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.RELEASE)) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> divide.applyAsInt(0)).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(VmInvariants.countsDirty(vm)).isTrue();
        return vm;
    }

    /// A pin a failed unwind left on the stack breaks the invariant of the moment between calls: the save
    /// refuses the state rather than write it (SP2).
    @Test
    void aPinLeftOnTheStackIsRefused() {
        var vm = vmOf("""
                var items = [1, 2];
                export fn spin(n: i32) -> i32 {
                    var total = 0;
                    for var item in items {
                        total += 10 / n;
                    }
                    return total;
                }
                """);
        var spin = vm.function("m", "spin", IntUnaryOperator.class);
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.UNWIND)) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> spin.applyAsInt(0)).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: the pin stack is not empty between calls: its depth is 1");
    }

    /// The codec of [Item], whose methods tests override.
    private static class ItemCodec implements ValueCodec<Item> {

        @Override
        public void write(Item value, DataOutput output) throws IOException {
            output.writeInt(value.id());
        }

        @Override
        public Item read(DataInput input) throws IOException {
            return new Item(input.readInt());
        }
    }

    /// The error the hooks inject.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;

        InjectedError() {
            super("injected");
        }
    }
}
