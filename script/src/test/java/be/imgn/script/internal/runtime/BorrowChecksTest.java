package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The test-only borrow checker (milestone 5 design 13, plan refinement 6).
class BorrowChecksTest {

    /// A `for var` body whose call reads the list it iterates, then writes through the alias in a later argument.
    private static final String LOAN = """
            var xs = [1, 2];
            fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
            export fn run() -> i32 {
                var sum = 0;
                for var x in xs { sum += show(xs, { x += 1; 0 }); }
                return sum;
            }
            """;

    @Test
    void aHeldAndUnchangedStoragePassesItsChecks() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        assertThatCode(() -> BorrowChecks.check(storage, version, 3, 5)).doesNotThrowAnyException();
        assertThatCode(() -> BorrowChecks.held(storage, 5)).doesNotThrowAnyException();
    }

    @Test
    void anImmortalStorageIsAlwaysHeld() {
        var empty = ColumnStorage.createEmpty(INTEGERS);
        var version = BorrowChecks.read(empty);
        ColumnStorage.release(empty);

        assertThatCode(() -> BorrowChecks.check(empty, version, 1, 2)).doesNotThrowAnyException();
        assertThatCode(() -> BorrowChecks.held(empty, 2)).doesNotThrowAnyException();
    }

    @Test
    void aReleasedStorageFailsTheCheckNamingBothLines() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        ColumnStorage.release(storage);

        assertThatThrownBy(() -> BorrowChecks.check(storage, version, 3, 5))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 3 was released before its use on line 5");
    }

    @Test
    void aChangedStorageFailsTheCheckNamingBothLines() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        BorrowChecks.changed(storage);

        assertThat(BorrowChecks.read(storage)).isNotEqualTo(version);
        assertThatThrownBy(() -> BorrowChecks.check(storage, version, 4, 9))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 4 was changed before its use on line 9");
    }

    @Test
    void heldFailsForAReleasedStorage() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        ColumnStorage.release(storage);

        assertThatThrownBy(() -> BorrowChecks.held(storage, 7))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection used on line 7 was released before that use");
    }

    /// With E0289 off, an alias write in an operand after the one that lent the iterated list changes it under the
    /// call: the checker throws at the call, naming the line of the read and that of the use.
    @Test
    void anAliasWriteAfterALoanFailsTheCheckWhenE0289IsOff() {
        var vm = vmWith(false, LOAN);
        var run = vm.function("loans", "run", IntSupplier.class);

        assertThatThrownBy(run::getAsInt)
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 5 was changed before its use on line 5");
    }

    /// With E0289 off, a write through the alias of a `for var` nested in another, after an operand that lent
    /// the outer loop's collection, changes a collection inside the lent one: the checker sees it, since an
    /// alias write advances the version of every storage on the alias's path, through a list, a field path and
    /// a map value.
    @ParameterizedTest
    @ValueSource(strings = {"""
                var grid = [[1, 2], [3, 4]];
                fn f(g: List<List<i32>>, n: i32) -> i32 { return g[0][0] + n; }
                export fn run() -> i32 {
                    var sum = 0;
                    for var row in grid { for var c in row { sum += f(grid, { c = 100; 0 }); } }
                    return sum;
                }
                """, """
                struct P { a: i32, items: List<i32> }
                var ps = [P { a: 1, items: [1, 2] }];
                fn f(g: List<P>, n: i32) -> i32 { return g[0].items[0] + n; }
                export fn run() -> i32 {
                    var sum = 0;
                    for var p in ps { for var c in p.items { sum += f(ps, { c = 100; 0 }); } }
                    return sum;
                }
                """, """
                var m: Map<string, List<i32>> = ["a": [1, 2]];
                fn f(g: Map<string, List<i32>>, n: i32) -> i32 { return g["a"][0] + n; }
                export fn run() -> i32 {
                    var sum = 0;
                    for k, var v in m { for var c in v { sum += f(m, { c = 100; 0 }); } }
                    return sum;
                }
                """})
    void aNestedAliasWriteAfterALoanFailsTheCheckWhenE0289IsOff(String text) {
        var run = vmWith(false, text).function("loans", "run", IntSupplier.class);

        assertThatThrownBy(run::getAsInt)
                .isInstanceOf(AssertionError.class)
                .hasMessageMatching(
                        "borrow check: the collection read on line \\d+ was changed before its use on" + " line \\d+");
    }

    /// With E0289 off, a guard that writes through an alias changes the scrutinee it follows: the checker
    /// checks a protected scrutinee when an arm is chosen.
    @Test
    void aGuardsAliasWriteFailsTheCheckOfTheScrutineeWhenE0289IsOff() {
        var vm = vmWith(false, """
                var xs = [1, 2];
                export fn run() -> i32 {
                    var sum = 0;
                    for var e in xs {
                        match xs {
                            l if { e = 100; false } => {},
                            l => { sum += l[0]; },
                        }
                    }
                    return sum;
                }
                """);
        var run = vm.function("loans", "run", IntSupplier.class);

        assertThatThrownBy(run::getAsInt)
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 5 was changed before its use on line 5");
    }

    /// With E0289 off, an alias write in a later operand of an operation that runs no script code (an index,
    /// `==`) changes the protected collection under it: the checker checks every borrowed operand of an
    /// operation.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "for var x in xs { sum += xs[{ x = 9; 0 }]; }",
                "for var x in xs { let same = xs == { x = 9; [9, 2] }; if same { sum += 1; } }"
            })
    void anAliasWriteInALaterOperandOfAnyOperationFailsTheCheckWhenE0289IsOff(String loop) {
        var vm = vmWith(false, """
                var xs = [1, 2];
                export fn run() -> i32 {
                    var sum = 0;
                    %s
                    return sum;
                }
                """.formatted(loop));
        var run = vm.function("loans", "run", IntSupplier.class);

        assertThatThrownBy(run::getAsInt)
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 4 was changed before its use on line 4");
    }

    @Test
    void anAliasWriteAfterALoanIsE0289WithTheCheckOn() {
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(_ -> {});

        assertThatThrownBy(() -> vm.load(Source.of("loans.script", LOAN)))
                .isInstanceOfSatisfying(
                        CompilationException.class,
                        failure -> assertThat(failure.diagnostics())
                                .extracting(Diagnostic::code)
                                .containsExactly("E0289"));
    }

    /// A loop nested in a `for var` is checked unless the identity test finds it live: a live loop's reads pass
    /// though the alias writes change its storage, and a loop over another list, whose version is recorded, passes
    /// as long as nothing changes that list.
    @Test
    void aLiveLoopsReadsPassAndANonLiveNestedLoopStaysChecked() {
        var vm = vmWith(true, """
                var xs = [1, 2, 3];
                var ys = [10, 20];
                export fn run() -> i32 {
                    var sum = 0;
                    for var x in xs {
                        for other in xs { x += other; }
                        for y in ys { sum += y + x; }
                    }
                    return sum + xs[2];
                }
                """);
        var run = vm.function("loans", "run", IntSupplier.class);

        assertThat(run.getAsInt()).isEqualTo(332);
        VmInvariants.check(vm);
    }

    @Test
    void theLiveVersionPassesWhateverTheStoragesVersion() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        BorrowChecks.changed(storage);

        assertThatCode(() -> BorrowChecks.check(storage, BorrowChecks.LIVE_VERSION, 1, 2))
                .doesNotThrowAnyException();
    }

    @Test
    void nullPassesEveryCheck() {
        assertThat(BorrowChecks.read((ColumnStorage) null)).isZero();
        assertThatCode(() -> {
                    BorrowChecks.check((ColumnStorage) null, 1, 1, 2);
                    BorrowChecks.held((ColumnStorage) null, 2);
                    BorrowChecks.changed((ColumnStorage) null);
                })
                .doesNotThrowAnyException();
    }

    /// The overloads for maps check as those for arrays and lists do.
    @Test
    void theMapOverloadsCheckVersionsAndHolders() {
        var map = MapStorage.create(MapStorageTest.INTS_BY_INT, 0);
        var version = BorrowChecks.read(map);

        assertThatCode(() -> BorrowChecks.check(map, version, 1, 2)).doesNotThrowAnyException();
        BorrowChecks.changed(map);
        assertThatThrownBy(() -> BorrowChecks.check(map, version, 3, 5))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 3 was changed before its use on line 5");
        assertThatCode(() -> BorrowChecks.check(map, BorrowChecks.LIVE_VERSION, 1, 2))
                .doesNotThrowAnyException();
        assertThatCode(() -> BorrowChecks.held(map, 2)).doesNotThrowAnyException();
        MapStorage.release(map);
        assertThatThrownBy(() -> BorrowChecks.held(map, 7))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection used on line 7 was released before that use");
        assertThat(BorrowChecks.read((MapStorage) null)).isZero();
        assertThatCode(() -> {
                    BorrowChecks.check((MapStorage) null, 1, 1, 2);
                    BorrowChecks.held((MapStorage) null, 2);
                    BorrowChecks.changed((MapStorage) null);
                })
                .doesNotThrowAnyException();
    }

    /// Returns a VM of an engine with the borrow checker on and E0289 as `aliasWriteCheck` says, with the module
    /// `loans` of `text` loaded.
    private static Vm vmWith(boolean aliasWriteCheck, String text) {
        var builder = Engine.builder();
        var api = ApiAccess.factory();
        api.enableBorrowChecks(builder);
        if (!aliasWriteCheck) {
            api.disableAliasWriteCheck(builder);
        }
        var vm = builder.build().newVm(_ -> {});
        vm.load(Source.of("loans.script", text));
        return vm;
    }
    /// The overloads for function values check holders as those for collections do (milestone 6 plan refinement
    /// 10): a scoped value on the arena is held, a released one fails, and `null` passes.
    @Test
    void theFunctionValueOverloadsCheckHolders() {
        var value = FunctionValueTest.countingValue(null, null);
        var version = BorrowChecks.read(value);
        var pinStack = new PinStack();
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());

        assertThatCode(() -> {
                    BorrowChecks.check(value, version, 1, 2);
                    BorrowChecks.held(value, 2);
                    BorrowChecks.check(scoped, BorrowChecks.read(scoped), 1, 2);
                    BorrowChecks.held(scoped, 2);
                    BorrowChecks.check((FunctionValue) null, 1, 1, 2);
                    BorrowChecks.held((FunctionValue) null, 2);
                })
                .doesNotThrowAnyException();
        assertThat(BorrowChecks.read((FunctionValue) null)).isZero();
        FunctionValue.release(value);
        assertThatThrownBy(() -> BorrowChecks.check(value, version, 3, 5))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the function value read on line 3 was released before its use on line 5");
        assertThatThrownBy(() -> BorrowChecks.held(value, 7))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the function value used on line 7 was released before that use");
        pinStack.unwindTo(0);
    }

    /// Generated code compiled with the checker that uses a scoped value after its arena entry was popped fails
    /// with the poison error, naming the lambda (milestone 6 design F11 rule 8): here a host function pops the
    /// entry from under the helper, as a missed retain would leave a reference to it, and the helper then calls
    /// its parameter.
    @Test
    void aGeneratedUseOfAScopedValueAfterItsPopFailsWithThePoisonError() {
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(_ -> {});
        var pinStack = ApiAccess.factory().runtimeOf(vm).entryState().pinStack();
        vm.defineFunction("host.popArena", Runnable.class, () -> {
            var depth = pinStack.depth();
            while (depth > 0 && pinStack.kindAt(depth - 1) != PinStack.SCOPED) {
                depth--;
            }
            pinStack.unwindTo(depth - 1);
        });
        vm.load(Source.of("scoped.script", """
                fn apply(f: fn() -> i32) -> i32 {
                    host.popArena();
                    return f();
                }
                export fn run() -> i32 {
                    let items = [1, 2];
                    return apply(fn() => items.length);
                }
                """));
        var run = vm.function("scoped", "run", IntSupplier.class);

        assertThatThrownBy(run::getAsInt)
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: a scoped value of run.<lambda> was used after its arena entry was popped "
                        + "on line 2");
    }

    /// Captures are immutable: a capture read checks that the captured collection is still held and at the
    /// version recorded when the value was created (plan refinement 10), and that the versions were recorded at
    /// all.
    @Test
    void aCaptureReadFailsOnceTheCapturedCollectionChanged() {
        var list = ColumnStorage.create(INTEGERS, 0);
        ColumnStorage.retain(list);
        var value = FunctionValueTest.countingValue(list, null);
        var unrecorded = FunctionValueTest.countingValue(null, null);

        BorrowChecks.recordCaptures(value);

        assertThatCode(() -> BorrowChecks.checkCapture(value, 1, 4)).doesNotThrowAnyException();
        BorrowChecks.changed(list);
        assertThatThrownBy(() -> BorrowChecks.checkCapture(value, 1, 6))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: capture 'list' of update.<lambda> was released or changed before its read "
                        + "on line 6");
        assertThatThrownBy(() -> BorrowChecks.checkCapture(unrecorded, 1, 6))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("were not recorded");
    }

    /// A heap copy of a value keeps its recorded versions, so that its capture reads are checked as the
    /// original's.
    @Test
    void aHeapCopyKeepsTheRecordedVersions() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var pinStack = new PinStack();
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());
        scoped.initReference(1, list);
        BorrowChecks.recordCaptures(scoped);

        var copy = requireNonNull(FunctionValue.retain(scoped));
        pinStack.unwindTo(0);

        assertThatCode(() -> BorrowChecks.checkCapture(copy, 1, 2)).doesNotThrowAnyException();
        BorrowChecks.changed(list);
        assertThatThrownBy(() -> BorrowChecks.checkCapture(copy, 1, 3)).isInstanceOf(AssertionError.class);
    }
}
