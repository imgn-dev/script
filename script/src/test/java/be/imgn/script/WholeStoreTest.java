package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.GlobalStructVariableTest.Flags;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// A store of a value holding two strings or more happens whole or not at all (milestone 8 design 9): a `vm size
/// exceeded` trap at any growth of the VM size that the store makes, injected through the meter, leaves the place
/// holding the value it held before, and the VM's size equal to the walk of its state. Each case's module stores a
/// value of two strings in one kind of place, `store(s)`, and shows the place, `show()`.
class WholeStoreTest {

    private static final String TYPES = """
            struct Pair { a: string, b: string? }
            struct Outer { n: i32, inner: Pair }
            enum Drop { Two(string, string), Nothing }
            fn opt(s: string?) -> string { return match s { null => "-", found => found }; }
            fn text(p: Pair) -> string { return p.a + "," + opt(p.b); }
            """;

    static Stream<StoreCase> cases() {
        return Stream.of(
                new StoreCase("a struct variable", """
                        var p = Pair { a: "a", b: "b" };
                        export fn store(s: string) { p = Pair { a: s, b: s + "!" }; }
                        export fn show() -> string { return text(p); }
                        """),
                new StoreCase("a struct field of a struct variable", """
                        var o = Outer { n: 1, inner: Pair { a: "a", b: "b" } };
                        export fn store(s: string) { o.inner = Pair { a: s, b: s + "!" }; }
                        export fn show() -> string { return text(o.inner); }
                        """),
                new StoreCase("a sum variable", """
                        var d = Drop.Two("a", "b");
                        export fn store(s: string) { d = Drop.Two(s, s + "!"); }
                        export fn show() -> string {
                            return match d { Drop.Two(x, y) => x + "," + y, Drop.Nothing => "-" };
                        }
                        """),
                new StoreCase("a list element", """
                        var items = [Pair { a: "a", b: "b" }];
                        export fn store(s: string) { items[0] = Pair { a: s, b: s + "!" }; }
                        export fn show() -> string { return text(items[0]); }
                        """),
                new StoreCase("a field of a list element", """
                        var outers = [Outer { n: 1, inner: Pair { a: "a", b: "b" } }];
                        export fn store(s: string) { outers[0].inner = Pair { a: s, b: s + "!" }; }
                        export fn show() -> string { return text(outers[0].inner); }
                        """),
                new StoreCase("a list element through a for var", """
                        var items = [Pair { a: "a", b: "b" }];
                        export fn store(s: string) { for var e in items { e = Pair { a: s, b: s + "!" }; } }
                        export fn show() -> string { return text(items[0]); }
                        """),
                new StoreCase("a map value", """
                        var m: Map<string, Pair> = ["k": Pair { a: "a", b: "b" }];
                        export fn store(s: string) { m["k"] = Pair { a: s, b: s + "!" }; }
                        export fn show() -> string { return match m.get("k") { Some(v) => text(v), None => "-" }; }
                        """),
                new StoreCase("a new map entry with a struct key", """
                        var m: Map<Pair, string> = [:];
                        export fn store(s: string) { m[Pair { a: s, b: s + "!" }] = s + "?"; }
                        export fn show() -> string { return "${m.length}"; }
                        """),
                new StoreCase("an added list element", """
                        var items = [Pair { a: "a", b: "b" }];
                        export fn store(s: string) { items.add(Pair { a: s, b: s + "!" }); }
                        export fn show() -> string { return "${items.length}"; }
                        """),
                new StoreCase("a filled list", """
                        var items = [Pair { a: "a", b: "b" }];
                        export fn store(s: string) { items = List.filled(3, Pair { a: s, b: s + "!" }); }
                        export fn show() -> string { return "${items.length} " + text(items[0]); }
                        """),
                new StoreCase("a list literal", """
                        var items = [Pair { a: "a", b: "b" }];
                        export fn store(s: string) { items = [Pair { a: s, b: s + "!" }, Pair { a: s, b: null }]; }
                        export fn show() -> string { return "${items.length} " + text(items[0]); }
                        """),
                new StoreCase("a lambda's captures", """
                        var makers: List<fn() -> string> = [];
                        export fn store(s: string) {
                            let t = s + "!";
                            makers.add(fn() => s + t);
                        }
                        export fn show() -> string { return "${makers.length}"; }
                        """),
                new StoreCase("a host variable of a struct", """
                        export fn store(s: string) { flags = Flags { enabled: true, name: s, note: s + "!" }; }
                        export fn show() -> string { return flags.name + "," + opt(flags.note); }
                        """));
    }

    /// Injects a trap at each growth of the VM size that `store` makes, in turn, each in a VM of its own, and
    /// checks the place and the size after it; the first run counts the growths, and checks that there is one.
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void aTrappedStoreLeavesThePlaceAsItWas(StoreCase storeCase) {
        var counting = new InjectingMeter(0);
        var vm = storeCase.newVm(counting);
        var before = vm.call("m", "show");
        counting.armed = true;
        vm.call("m", "store", "longer string");
        assertThat(counting.growths).as("the growths of the store").isPositive();
        assertThat(vm.call("m", "show")).isNotEqualTo(before);

        for (var ordinal = 1; ordinal <= counting.growths; ordinal++) {
            var injecting = new InjectingMeter(ordinal);
            var trappedVm = storeCase.newVm(injecting);
            injecting.armed = true;
            var trap = catchThrowableOfType(ScriptTrap.class, () -> trappedVm.call("m", "store", "longer string"));
            injecting.armed = false;

            assertThat(trap.kind()).as("growth %d", ordinal).isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
            assertThat(trappedVm.call("m", "show")).as("growth %d", ordinal).isEqualTo(before);
            VmInvariants.check(trappedVm);
        }
    }

    /// A case: its name and its module's code, after the types they share.
    record StoreCase(String name, String code) {

        /// Returns a metered VM whose meter is `meter`, with a host variable `flags` and the case's module loaded.
        Vm newVm(InjectingMeter meter) {
            var engine =
                    Engine.builder().metering(true).declareStruct(Flags.class).build();
            RuntimeHooks.install(new RuntimeHooks.Hook() {
                @Override
                public void reached(String point) {
                    // Only the meter is replaced.
                }

                @Override
                public Meter newMeter() {
                    return meter;
                }
            });
            try {
                var vm = engine.newVm(_ -> {});
                vm.setLimits(ResourceLimits.NONE.withMaxVmSize(Long.MAX_VALUE / 2));
                vm.defineVariable("flags", ScriptType.of(Flags.class), new Flags(true, "a", "b"));
                vm.load(Source.of("m.script", TYPES + code));
                return vm;
            } finally {
                RuntimeHooks.remove();
            }
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /// A meter that counts the growths of the VM size while armed, and makes the growth `trapAt` trap, through the
    /// meter's own check, if it is positive.
    static final class InjectingMeter extends Meter {

        private final int trapAt;
        private boolean armed;
        private int growths;

        InjectingMeter(int trapAt) {
            this.trapAt = trapAt;
        }

        @Override
        public void grow(long bytes) {
            if (armed && bytes > 0 && ++growths == trapAt) {
                super.grow(Long.MAX_VALUE - size());
            }
            super.grow(bytes);
        }
    }
}
