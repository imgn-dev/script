package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/// The VM size a metered VM accounts equals the size the walk of its state finds (milestone 8 design VS5) after each
/// call through the places of VS2 that store data, and an unmetered VM, which walks its state, finds the same size.
/// Each test runs its calls in both, checking `VmInvariants`, whose rule "the counter equals the walk" catches a place
/// that stores data without accounting it or drops data without taking it back.
class VmSizeOracleTest {

    private static final Engine METERED = engine(true);

    private static final Engine UNMETERED = engine(false);

    private static final String MODULE = """
            enum Drop { Gold(i32), Gem(string), Nothing }
            var nick: string? = null;
            var title = "start";
            var drop = Drop.Nothing;
            var names: List<string> = [];
            var drops: List<Drop> = [];
            var scores: Map<string, string> = [:];
            var makers: List<fn() -> string> = [];
            var kept: List<string> = [];
            var keptLists: List<List<string>> = [];
            var subscriptions: List<Subscription> = [];
            var frozenMakers: List<fn() -> i32> = [];
            export fn setNick(s: string) { nick = s + s; }
            export fn clearNick() { nick = null; }
            export fn setTitle(s: string) { title = s.substring(0, 1); }
            export fn gem(s: string) {
                drop = Drop.Gem(s);
                drops.add(Drop.Gem(s + "!"));
                drops.add(Drop.Gold(1));
            }
            export fn add(s: string) {
                names.add(s);
                names.insert(0, s + "?");
                names[names.length - 1] = s + s;
            }
            export fn removeSome() {
                if names.length >= 3 {
                    names.removeAt(0);
                    names.swapRemove(0);
                    names.removeLast();
                }
                names.removeWhere(fn(n: string) => n.length > 3);
            }
            export fn put(k: string, v: string) {
                scores[k] = v;
                scores[k + k] = v + v;
            }
            export fn remove(k: string) {
                scores.remove(k);
            }
            export fn capture(s: string, n: i32) {
                for i in 0..n {
                    let k = i;
                    makers.add(fn() => s + "${k}");
                }
            }
            export fn copy() {
                var other = names;
                other.add("copied");
                names = other;
            }
            export fn fill(n: i32, s: string) {
                names = List.filled(n, s);
            }
            export fn keepCallback() {
                let words = ["a", "bb"];
                stash.keep(fn() {
                    kept = words;
                    keptLists.add(words);
                });
            }
            export fn keepSpreader() {
                let words = ["a", "bb"];
                stash.keep(fn() {
                    keptLists.add([]);
                    keptLists[keptLists.length - 1] = words;
                    let copies = List.filled(3, words);
                    keptLists.add(copies[1]);
                    var other = keptLists;
                    other.add(words);
                    keptLists = other;
                    frozenMakers.add(fn() => words.length);
                });
            }
            export fn dropSpread() {
                keptLists.removeAt(0);
                keptLists.clear();
                frozenMakers.clear();
            }
            export fn dropKept() {
                kept = [];
                keptLists.removeLast();
            }
            export fn subscribe(n: i32) {
                for i in 0..n {
                    subscriptions.add(events.tick.subscribe(fn(dt) => print("tick")));
                }
            }
            export fn cancelFirst() {
                subscriptions[0].cancel();
                subscriptions.removeAt(0);
            }
            export fn dropAll() {
                names.clear();
                scores.clear();
                makers.clear();
                drops.clear();
                nick = null;
            }
            """;

    /// `string?` variables and sum types with a string payload, in cells and in columns (VS2's cell rows).
    @Test
    void stringsInCells() {
        assertSameSize(vm -> {
            vm.call("m", "setNick", "ab");
            check(vm);
            vm.call("m", "setNick", "abc");
            check(vm);
            vm.call("m", "clearNick");
            check(vm);
            vm.call("m", "setTitle", "xyz");
            check(vm);
            vm.call("m", "gem", "ruby");
            check(vm);
            vm.call("m", "gem", "emerald");
            check(vm);
        });
    }

    /// Strings in list columns: added, inserted, replaced, removed each way, copied and filled (VS2's column rows).
    @Test
    void stringsInLists() {
        assertSameSize(vm -> {
            for (var name : new String[] {"a", "bb", "ccc", "dddd"}) {
                vm.call("m", "add", name);
                check(vm);
            }
            vm.call("m", "copy");
            check(vm);
            vm.call("m", "removeSome");
            check(vm);
            vm.call("m", "fill", 5, "filled");
            check(vm);
            vm.call("m", "dropAll");
            check(vm);
        });
    }

    /// Strings in map keys and values: put, replaced, removed and cleared.
    @Test
    void stringsInMaps() {
        assertSameSize(vm -> {
            vm.call("m", "put", "k", "v");
            check(vm);
            vm.call("m", "put", "k", "longer value");
            check(vm);
            vm.call("m", "remove", "k");
            check(vm);
            vm.call("m", "dropAll");
            check(vm);
        });
    }

    /// Lambdas capturing a string and a scalar, created in a loop and kept: every value with captures counts (VS3).
    @Test
    void lambdasCapturingStrings() {
        assertSameSize(vm -> {
            vm.call("m", "capture", "s", 3);
            check(vm);
            vm.call("m", "capture", "longer", 2);
            check(vm);
            vm.call("m", "dropAll");
            check(vm);
        });
    }

    /// A frozen copy, the list a callback Java kept captured, counts its deep size per reference the state holds to
    /// it, while it holds it (VS1, VS3: a callback that stores its capture later).
    @Test
    void frozenCapturesStoredByACallbackJavaKept() {
        assertSameSize(vm -> {
            vm.call("m", "keepCallback");
            check(vm);
            var stash = (TransactionFixtures.Stash)
                    requireNonNull(vm.variable("stash").get());
            stash.run(0);
            check(vm);
            stash.run(0);
            check(vm);
            vm.call("m", "dropKept");
            check(vm);
            vm.call("m", "dropAll");
            check(vm);
        });
    }

    /// A frozen copy counts per reference through every place that stores one: a published element, a new slot,
    /// `fill`, a copy of the list that holds it, a capture, and a local list that dies with its call; and every
    /// removal takes it back (VS2).
    @Test
    void frozenCopiesStoredThroughEveryPlace() {
        assertSameSize(vm -> {
            vm.call("m", "keepSpreader");
            var stash = (TransactionFixtures.Stash)
                    requireNonNull(vm.variable("stash").get());
            stash.run(0);
            check(vm);
            stash.run(0);
            check(vm);
            vm.call("m", "dropSpread");
            check(vm);
        });
    }

    /// Subscriptions count while they are active, until they are cancelled.
    @Test
    void subscriptionsCreatedAndCancelled() {
        assertSameSize(vm -> {
            vm.call("m", "subscribe", 3);
            check(vm);
            vm.call("m", "cancelFirst");
            check(vm);
            vm.call("m", "subscribe", 1);
            check(vm);
        });
    }

    /// A host variable the host defines and writes (VS2's host row).
    @Test
    void hostVariables() {
        assertSameSize(vm -> {
            var greeting = vm.defineVariable("greeting", ScriptType.STRING, "hello");
            check(vm);
            greeting.set("hello, world");
            check(vm);
            vm.call("m", "setNick", "after");
            check(vm);
        });
    }

    /// A failed installation leaves the size of the state without it, whatever its initialiser had stored.
    @Test
    void aFailedInstallation() {
        assertSameSize(vm -> {
            var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("broken.script", """
                            var kept = ["a", "b"];
                            var more = kept;
                            var zero = 0;
                            var n = 1 / zero;
                            """)));
            assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
            check(vm);
        });
    }

    /// A rollback sets the size back to the one at the start of the transaction (TX4).
    @Test
    void aRollbackSetsTheSizeBack() {
        var vm = newVm(METERED);
        vm.load(Source.of("m.script", MODULE));
        vm.call("m", "add", "a");
        var before = vm.size();

        var thrown = catchThrowableOfType(
                IllegalStateException.class,
                () -> vm.transaction(() -> {
                    vm.call("m", "add", "bbbbbbbb");
                    vm.call("m", "capture", "c", 4);
                    throw new IllegalStateException("rolled back");
                }));

        assertThat(thrown).hasMessage("rolled back");
        assertThat(vm.size()).isEqualTo(before);
        check(vm);
    }

    /// A restored VM's size is its walk's, and a VM restored over its maximum traps at its first growth, not at the
    /// restore (VS4, MS6).
    @Test
    void aRestoreSetsTheSizeAndAVmOverItsMaximumTrapsAtItsFirstGrowth() {
        var vm = newVm(METERED);
        vm.load(Source.of("m.script", MODULE));
        vm.call("m", "add", "abcdef");
        vm.call("m", "capture", "c", 2);
        var size = vm.size();
        var saved = vm.save();

        var restored = newVm(METERED);
        restored.setLimits(ResourceLimits.NONE.withMaxVmSize(size - 1));
        restored.restore(
                SavedVm.parse(saved), List.of(METERED.compile(Source.of("m.script", MODULE), restored.definitions())));

        assertThat(restored.size()).isEqualTo(size);
        check(restored);
        var trap = catchThrowableOfType(ScriptTrap.class, () -> restored.call("m", "add", "x"));
        assertThat(trap.kind()).isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
        assertThat(restored.size()).isEqualTo(size);
        check(restored);
    }

    /// Runs `calls` on a metered VM and an unmetered one, each with the module loaded, and checks that they end with
    /// the same size.
    private static void assertSameSize(Consumer<Vm> calls) {
        var sizes = new long[2];
        var engines = new Engine[] {METERED, UNMETERED};
        for (var index = 0; index < engines.length; index++) {
            var vm = newVm(engines[index]);
            vm.load(Source.of("m.script", MODULE));
            check(vm);
            calls.accept(vm);
            sizes[index] = vm.size();
        }
        assertThat(sizes[0]).as("the metered size").isEqualTo(sizes[1]).isPositive();
    }

    /// Returns a new VM of `engine` that defines the variable `stash`, which the module uses.
    private static Vm newVm(Engine engine) {
        var vm = engine.newVm(_ -> {});
        vm.defineVariable("stash", ScriptType.of(TransactionFixtures.Stash.class), new TransactionFixtures.Stash());
        return vm;
    }

    /// Returns an engine, metered if `metered`, that declares the event `tick` and the class
    /// [TransactionFixtures.Stash].
    private static Engine engine(boolean metered) {
        return Engine.builder()
                .metering(metered)
                .declareEvent("tick", ScriptType.F32)
                .declareClass(TransactionFixtures.Action.class)
                .declareClass(TransactionFixtures.Stash.class)
                .build();
    }

    private static void check(Vm vm) {
        VmInvariants.check(vm);
    }
}
