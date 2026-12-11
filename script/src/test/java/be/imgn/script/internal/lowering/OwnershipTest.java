package be.imgn.script.internal.lowering;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/// The ownership pass of lowering (milestone 5 design 2.3, 2.6, 5.4): the runtime calls each row of 2.6 that a
/// collection value reaches lowers to, and programs that keep exact counts at each host call, through returns from
/// inside an argument, traps in nested frames, and traps a host catches between two script frames.
class OwnershipTest {

    private static final String MAKE = "fn make() -> List<i32> { return [1, 2]; }\n";

    private static final String TWICE = "fn twice(x: i32) -> i32 { return x * 2; }\n";

    private static final String BAG = "struct Bag { items: List<i32>, n: i32 }\n";

    @Test
    void aBorrowedParameterReadIsNeitherRetainedNorReleased() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) -> i32 { return xs[0] + xs.length; }"))
                .doesNotContain("retain", "release");
    }

    @Test
    void aCopyIntoALetRetainsAndItsLastMentionReleases() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) -> i32 { let ys = xs; return ys.length; }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void aCallsValueIsOwnedAndMovedWithoutARetain() {
        var calls = runtimeCallsOf(MAKE + "fn f() -> i32 { let ys = make(); let n = ys.length; return n; }");

        assertThat(calls).doesNotContain("retain").contains("release");
    }

    @Test
    void aDiscardedCollectionIsReleased() {
        assertThat(runtimeCallsOf(MAKE + "fn f() { make(); }")).containsExactly("release");
    }

    @Test
    void anAssignmentReleasesTheOldValueAfterRetainingTheNewOne() {
        assertThat(runtimeCallsOf("fn f(xs: List<i32>) { var ys = [1]; ys = xs; ys.add(2); }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void anArgumentReadFromAModuleVariableIsProtectedWhileLaterArgumentsRunScriptCode() {
        var calls = runtimeCallsOf("""
                var log = [1];
                fn push() -> i32 { log.add(2); return 0; }
                fn show(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }
                fn f() -> i32 { return show(log, push()); }
                """);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
    }

    /// A read of another module's variable is a read of that module's place (milestone 6 design 3.2, R3): an
    /// argument read from it is protected while a later argument calls the owner, which changes it, and the call
    /// sees the value it read.
    @Test
    void anArgumentReadFromAnotherModulesVariableIsProtectedWhileLaterArgumentsCallTheOwner() {
        var vm = vmWith("""
                export var log = [1];
                export fn push() -> i32 { log.add(2); return 0; }
                """);
        var text = """
                import ownership;
                fn show(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }
                export fn f() -> i32 { return show(ownership.log, ownership.push()); }
                """;
        var globals = ApiAccess.factory().runtimeOf(vm).globals().scope();
        var calls = new ArrayList<String>();
        var walker = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.RuntimeCall call) {
                calls.add(call.member().name());
            }
        });
        var functions = lower(text, globals).functions().stream()
                .filter(function -> function.symbol().name().equals("f"))
                .toList();
        functions.getFirst().body().statements().forEach(walker::walk);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
        vm.load(Source.of("reader.script", text));
        assertThat(vm.function("reader", "f", IntSupplier.class).getAsInt()).isEqualTo(1);
        VmInvariants.check(vm);
    }

    @Test
    void anArgumentReadFromAParameterNeedsNoProtection() {
        var calls = runtimeCallsOf("fn show(xs: List<i32>, n: i32) -> i32 { return xs.length + n; }\n"
                + "fn f(xs: List<i32>, n: i32) -> i32 { return show(xs, n + 1); }");

        assertThat(calls).doesNotContain("protect", "retain", "release");
    }

    @Test
    void aReturnInACountingBodyReleasesWhatItLeaves() {
        var statements = statementsOf("fn f(n: i32) -> i32 { var xs = [n]; if n > 0 { return 1; } return xs.length; }");

        assertThat(statements).anyMatch(BoundStatement.ExitCleanup.class::isInstance);
    }

    @Test
    void aBreakInACountingLoopReleasesWhatItLeaves() {
        var statements =
                statementsOf("fn f(n: i32) { var i = 0; while i < n { var xs = [i]; if i > 2 { break; } i += 1; } }");

        assertThat(statements)
                .filteredOn(BoundStatement.ExitCleanup.class::isInstance)
                .extracting(statement -> ((BoundStatement.ExitCleanup) statement).target())
                .doesNotContainNull();
    }

    @Test
    void aModuleVariableAssignmentReleasesTheOldValue() {
        assertThat(runtimeCallsOf("var xs = [1];\nfn f(ys: List<i32>) { xs = ys; }"))
                .containsSubsequence("retain", "release");
    }

    @Test
    void aReturnFromInsideAnArgumentKeepsTheCountsExact() {
        var vm = vmWith("""
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn early(n: i32) -> i32 {
                    let fresh = [9, n];
                    return show(log, { if n > 0 { return fresh.length; } 1 });
                }
                """);
        var early = vm.function("ownership", "early", IntUnaryOperator.class);

        assertThat(early.applyAsInt(1)).isEqualTo(2);
        VmInvariants.check(vm);
        assertThat(early.applyAsInt(0)).isEqualTo(3);
        VmInvariants.check(vm);
    }

    @Test
    void aTrapInNestedFramesKeepsTheCountsExact() {
        var vm = vmWith("""
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                fn inner(rows: List<List<i32>>, n: i32) -> i32 {
                    var local = rows;
                    local[0].add(n);
                    return show(log, 10 / n);
                }
                export fn outer(n: i32) -> i32 {
                    let rows = [[1], [n]];
                    var kept = rows[1];
                    kept.add(n);
                    return inner(rows, n) + kept.length;
                }
                """);
        var outer = vm.function("ownership", "outer", IntUnaryOperator.class);

        assertThatThrownBy(() -> outer.applyAsInt(0)).isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
        assertThat(outer.applyAsInt(2)).isEqualTo(9);
        VmInvariants.check(vm);
    }

    @Test
    void aTrapCaughtByAHostBetweenScriptFramesKeepsTheCountsExact() {
        var engine = Engine.create();
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("host.attempt", IntUnaryOperator.class, n -> {
            try {
                return (Integer) requireNonNull(vm.call("ownership", "inner", n));
            } catch (ScriptTrap trap) {
                return -1;
            }
        });
        vm.load(Source.of("ownership.script", """
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn inner(n: i32) -> i32 {
                    var local = [n];
                    local.add(n);
                    return show(log, 10 / n);
                }
                export fn outer(n: i32) -> i32 {
                    var held = [n, n];
                    return show(log, host.attempt(n)) + held.length;
                }
                """));
        var outer = vm.function("ownership", "outer", IntUnaryOperator.class);

        assertThat(outer.applyAsInt(0)).isEqualTo(3);
        VmInvariants.check(vm);
        assertThat(outer.applyAsInt(5)).isEqualTo(8);
        VmInvariants.check(vm);
    }

    @Test
    void aConstructionRetainsABorrowedCollectionAndTheLetReleasesIt() {
        var calls = runtimeCallsOf(BAG + "fn f(xs: List<i32>) -> i32 { let b = Bag { items: xs, n: 1 }; return b.n; }");

        assertThat(calls).containsSubsequence("retain", "release");
    }

    @Test
    void aConstructionMovesAnOwnedCollectionWithoutARetain() {
        var calls = runtimeCallsOf(BAG + MAKE + "fn f() -> i32 { let b = Bag { items: make(), n: 1 }; return b.n; }");

        assertThat(calls).doesNotContain("retain").containsExactly("release");
    }

    @Test
    void aFieldOfAFreshValueMovesThatFieldAndReleasesTheOthers() {
        var calls = runtimeCallsOf("""
                struct Pair { a: List<i32>, b: List<i32> }
                fn pair() -> Pair { return Pair { a: [1], b: [2, 3] }; }
                fn f() -> i32 { let xs = pair().a; return xs.length; }
                """);

        assertThat(calls).doesNotContain("retain").filteredOn("release"::equals).hasSize(2);
    }

    @Test
    void aReturnedConstructionMovesItsCollectionsOut() {
        var calls = runtimeCallsOf(BAG + "fn f(xs: List<i32>) -> Bag { return Bag { items: xs, n: 1 }; }");

        assertThat(calls).containsExactly("retain");
    }

    @Test
    void aDiscardedCompoundValueReleasesItsCollections() {
        var calls = runtimeCallsOf(BAG + "fn make() -> Bag { return Bag { items: [1], n: 1 }; }\nfn f() { make(); }");

        assertThat(calls).containsExactly("release");
    }

    @Test
    void aCompoundArgumentReadFromAModuleVariableIsProtectedWhileLaterArgumentsRunScriptCode() {
        var calls = runtimeCallsOf(BAG + """
                var bag = Bag { items: [1], n: 1 };
                fn push() -> i32 { bag.items.add(2); return 0; }
                fn show(b: Bag, n: i32) -> i32 { return b.items.length + n; }
                fn f() -> i32 { return show(bag, push()); }
                """);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
    }

    @Test
    void aStoreOfACompoundElementReleasesTheCollectionsItReplaces() {
        var calls = runtimeCallsOf(BAG + "fn f(xs: List<i32>) { var bags = [Bag { items: [], n: 0 }]; "
                + "bags[0] = Bag { items: xs, n: 1 }; }");

        assertThat(calls).containsSubsequence("retain", "release", "release");
    }

    @Test
    void aFieldOfAVariableIsBorrowed() {
        var calls = runtimeCallsOf(BAG + "fn f(bag: Bag) -> i32 { return bag.items.length + bag.items[0]; }");

        assertThat(calls).doesNotContain("retain", "release");
    }

    @Test
    void aBindingOfACollectionIsReleasedAfterItsLastMention() {
        var calls = runtimeCallsOf(
                "fn f(o: Option<List<i32>>) -> i32 { return match o { Some(l) => l.length, None => 0 }; }");

        assertThat(calls).containsExactly("length", "release");
    }

    @Test
    void anOwnedScrutineeIsReleasedOnceAnArmIsChosen() {
        var calls = runtimeCallsOf("""
                fn make() -> Option<List<i32>> { return Some([1, 2]); }
                fn f() -> i32 { return match make() { Some(l) => l.length, None => 0 }; }
                """);

        // One release of the scrutinee in each arm, then the one of the binding.
        assertThat(calls).doesNotContain("retain").filteredOn("release"::equals).hasSize(3);
    }

    @Test
    void guardsThatFailReleaseTheirBindingsAndKeepTheCountsExact() {
        var vm = vmWith("""
                fn make(n: i32) -> Option<List<i32>> { return if n > 0 { Some([1, 2, 3, 4, 5, 6]) } else { None }; }
                export fn pick(n: i32) -> i32 {
                    return match make(n) {
                        Some(l) if l.length > 10 => 0,
                        Some(l) if l.length > n => l[n],
                        Some(l) => l.length,
                        None => -1,
                    };
                }
                export fn chosen(n: i32) -> i32 {
                    var total = 0;
                    match make(n) {
                        Some(l) if l.length > 5 => {},
                        Some(l) => { total = l.length; },
                        None => {},
                    }
                    return total;
                }
                """);
        var pick = vm.function("ownership", "pick", IntUnaryOperator.class);
        var chosen = vm.function("ownership", "chosen", IntUnaryOperator.class);

        assertThat(pick.applyAsInt(2)).isEqualTo(3);
        VmInvariants.check(vm);
        assertThat(pick.applyAsInt(8)).isEqualTo(6);
        VmInvariants.check(vm);
        assertThat(pick.applyAsInt(0)).isEqualTo(-1);
        VmInvariants.check(vm);
        assertThat(chosen.applyAsInt(1)).isZero();
        VmInvariants.check(vm);
    }

    @Test
    void anIfLetReleasesItsOwnedScrutineeOnEachPath() {
        var vm = vmWith(BAG + """
                fn make(n: i32) -> Option<Bag> {
                    return if n > 0 { Some(Bag { items: [n, n], n: n }) } else { None };
                }
                export fn sum(n: i32) -> i32 {
                    let y = if let Some(bag) = make(n) { bag.items } else { [] };
                    if let Some(bag) = make(n) { return bag.n + y.length; } else { return -1; }
                }
                """);
        var sum = vm.function("ownership", "sum", IntUnaryOperator.class);

        assertThat(sum.applyAsInt(3)).isEqualTo(5);
        VmInvariants.check(vm);
        assertThat(sum.applyAsInt(0)).isEqualTo(-1);
        VmInvariants.check(vm);
    }

    @Test
    void anElementRemovedFromAListOfStructsIsMovedOut() {
        var vm = vmWith(BAG + """
                var bags = [Bag { items: [1], n: 1 }, Bag { items: [1, 2], n: 2 }];
                export fn take(n: i32) -> i32 {
                    let first = bags.get(0);
                    bags.add(Bag { items: [n], n: n });
                    let last = bags.removeLast();
                    return match last { Some(bag) => bag.items[0], None => 0 }
                            + match first { Some(bag) => bag.n, None => 0 };
                }
                """);
        var take = vm.function("ownership", "take", IntUnaryOperator.class);

        assertThat(take.applyAsInt(7)).isEqualTo(8);
        VmInvariants.check(vm);
    }

    @Test
    void aLoopOverAParameterTakesNothing() {
        var calls = runtimeCallsOf("fn f(xs: List<i32>) -> i32 { var n = 0; for x in xs { n += x; } return n; }");

        assertThat(calls).isEmpty();
    }

    @Test
    void aLoopOverAModuleVariableIsProtectedWhenItsBodyHasAnEffect() {
        var calls = runtimeCallsOf("""
                var log = [1];
                fn push() { log.add(2); }
                fn f() { for x in log { push(); } }
                """);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
    }

    @Test
    void aLoopOverAModuleVariableWhoseBodyHasNoEffectTakesNothing() {
        var calls = runtimeCallsOf("var log = [1];\nfn f() -> i32 { var n = 0; for x in log { n += x; } return n; }");

        assertThat(calls).doesNotContain("protect", "retain", "release");
    }

    @Test
    void aLoopOverAVarLocalIsProtectedOnlyWhenItsBodyChangesTheLocal() {
        var changing = runtimeCallsOf("fn f() { var xs = [1]; for x in xs { xs.add(x); } }");
        var reading = runtimeCallsOf("fn f() -> i32 { var xs = [1]; var n = 0; for x in xs { n += x; } return n; }");

        assertThat(changing).containsSubsequence("depth", "protect", "unwindTo");
        assertThat(reading).doesNotContain("protect");
    }

    @Test
    void aLoopOverAnOwnedValueReleasesItAfterTheLoop() {
        var calls = runtimeCallsOf(MAKE + "fn f() -> i32 { var n = 0; for x in make() { n += x; } return n; }");

        assertThat(calls).doesNotContain("retain", "protect").containsExactly("release");
    }

    @Test
    void loopVariablesOfAnUnprotectedLoopAreBorrowed() {
        var calls = runtimeCallsOf("fn f(rows: List<List<i32>>) -> i32 { var n = 0; "
                + "for row in rows { for x in row { n += x; } } return n; }");

        assertThat(calls).doesNotContain("retain", "release", "protect");
    }

    @Test
    void exitsFromNestedLoopsKeepTheCountsExact() {
        var vm = vmWith("""
                var grid = [[1, 2], [3, 4]];
                fn grow() { grid.add([0]); }
                export fn find(target: i32) -> i32 {
                    var steps = 0;
                    for i, row in grid {
                        let held = [row];
                        for value in held[0] {
                            grow();
                            steps += 1;
                            if value == target { return i * 100 + steps; }
                            if value > target { break; }
                            if value % 2 == 0 { continue; }
                        }
                    }
                    return -steps;
                }
                """);
        var find = vm.function("ownership", "find", IntUnaryOperator.class);

        assertThat(find.applyAsInt(3)).isEqualTo(103);
        VmInvariants.check(vm);
        assertThat(find.applyAsInt(9)).isEqualTo(-7);
        VmInvariants.check(vm);
        assertThat(find.applyAsInt(0)).isEqualTo(203);
        VmInvariants.check(vm);
    }

    @Test
    void aLoopOverATemporaryKeepsItsElementWhileItsSourceChanges() {
        var vm = vmWith("""
                var source = [[1, 2, 3]];
                fn snapshot() -> List<List<i32>> { return source; }
                export fn sum(n: i32) -> i32 {
                    var total = 0;
                    for value in snapshot()[0] {
                        source[0].add(n);
                        total += value;
                    }
                    return total + source[0].length;
                }
                """);
        var sum = vm.function("ownership", "sum", IntUnaryOperator.class);

        assertThat(sum.applyAsInt(5)).isEqualTo(12);
        VmInvariants.check(vm);
    }

    /// A `for var` resolves its place, then pins each collection on its path, root first; the frame's end unwinds
    /// them (milestone 5 design 3.2, 5.2). It takes no holder.
    @Test
    void aForVarPinsEachCollectionOnItsPathRootFirst() {
        var calls = runtimeCallsOf("""
                struct Squad { members: List<i32> }
                var squads = [Squad { members: [1] }];
                fn f(i: i32) { for var m in squads[i].members { m += 1; } }
                """);

        assertThat(calls).containsSubsequence("depth", "isShared", "isShared", "pin", "pin", "unwindTo");
        assertThat(calls).doesNotContain("protect", "retain");
    }

    /// `removeWhere` and `sortBy` run in milestone 6 design 4.2's steps: the path resolved, the list checked, each
    /// collection on the path pinned, pass 1, the pins undone, then pass 2; a sort resolves its place and sorts.
    @Test
    void removeWhereAndSortByPinThePathForPassOneAndUnwindBeforePassTwo() {
        var removal = runtimeCallsOf("""
                struct Squad { members: List<i32> }
                var squads = [Squad { members: [1] }];
                fn f(i: i32) -> i32 { return squads[i].members.removeWhere(fn(m) => m > 1); }
                """);
        var sortBy = runtimeCallsOf("fn f() { var xs = [[2], [1]]; xs.sortBy(fn(x) => x.length); }");
        var sort = runtimeCallsOf("fn f() { var xs = [2, 1]; xs.sortDescending(); }");

        assertThat(removal)
                .containsSubsequence(
                        "isShared",
                        "isShared",
                        "checkUnpinned",
                        "depth",
                        "pin",
                        "pin",
                        "markForRemoval",
                        "unwindTo",
                        "removeMarked");
        assertThat(removal).doesNotContain("retain", "protect");
        assertThat(sortBy)
                .containsSubsequence(
                        "checkUnpinned", "pin", "retain", "setIntKey", "release", "unwindTo", "sortByKeys");
        assertThat(sort).containsSubsequence("isShared", "sortElements").doesNotContain("pin", "checkUnpinned");
    }

    /// A predicate that traps on the third element leaves nothing removed and the counts and pins exact; the next
    /// `removeWhere`, whose predicate is always false, finds no stale mark (design 4.3). A predicate that changes
    /// the list's length traps with `collection modified during iteration`, and the next statement's `add` on the
    /// same list works: nothing stays pinned. A key function that traps moves no element.
    @Test
    void aTrapInPassOneChangesNothingAndLeavesNothingPinned() {
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(_ -> {});
        vm.load(Source.of("ownership.script", """
                var rows = [[1], [2], [3], [4]];
                var values = [3, 0, 1];
                export fn prune(n: i32) -> i32 { return rows.removeWhere(fn(r) => 10 / (r[0] - n) < 100); }
                export fn keepAll(n: i32) -> i32 { return rows.removeWhere(fn(r) => r.length == n); }
                export fn grow(n: i32) -> i32 {
                    if n > 0 { return rows.removeWhere(fn(r) => { rows.add([n]); false }); }
                    rows.add([n]);
                    return rows.length;
                }
                export fn order(n: i32) {
                    values.sortBy(fn(v) => n / v);
                }
                export fn show() -> i32 { return values[0] * 100 + values[1] * 10 + values[2]; }
                """));
        var prune = vm.function("ownership", "prune", IntUnaryOperator.class);
        var keepAll = vm.function("ownership", "keepAll", IntUnaryOperator.class);
        var grow = vm.function("ownership", "grow", IntUnaryOperator.class);
        var order = vm.function("ownership", "order", IntConsumer.class);

        assertTrapKind(() -> prune.applyAsInt(3), TrapKind.INTEGER_DIVISION_BY_ZERO);
        VmInvariants.check(vm);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
        assertThat(keepAll.applyAsInt(0)).isZero();
        VmInvariants.check(vm);
        assertTrapKind(() -> grow.applyAsInt(7), TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(0)).isEqualTo(5);
        VmInvariants.check(vm);
        assertTrapKind(() -> order.accept(6), TrapKind.INTEGER_DIVISION_BY_ZERO);
        VmInvariants.check(vm);
        assertThat(prune.applyAsInt(100)).isEqualTo(5);
        assertThat(vm.call("ownership", "show")).isEqualTo(301);
        VmInvariants.check(vm);
    }

    /// `removeWhere` releases the collections its removed elements held (R6), and a sort moves them without a
    /// count: with each removed list also held by another variable, a missing release would leave its count above
    /// its holders, which `VmInvariants` reports.
    @Test
    void removedElementsReleaseTheirCollectionsAndSortsMoveThemWithoutACount() {
        var vm = vmWith("""
                struct Squad { members: List<i32>, n: i32 }
                var rows = [[1], [2, 2], [3, 3, 3]];
                var squads = [Squad { members: [1], n: 1 }, Squad { members: [2, 2], n: 2 }];
                var held: List<List<i32>> = [];
                export fn run(n: i32) -> i32 {
                    held = [rows[0], rows[2], squads[1].members];
                    rows.sortByDescending(fn(r) => r.length);
                    let removed = rows.removeWhere(fn(r) => r.length != n) + squads.removeWhere(fn(s) => s.n != n);
                    return removed * 10 + rows.length + squads.length;
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        assertThat(run.applyAsInt(2)).isEqualTo(32);
        VmInvariants.check(vm);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
    }

    /// `subscribe` borrows its handler, which the registry retains (milestone 6 design 9.3, F9): a handler read from
    /// a module variable is neither retained, released nor protected by the caller, since the call runs no script
    /// code, and a new lambda, owned, is released once the call returns. The counts are exact either way.
    @Test
    void subscribeBorrowsItsHandlerAndAnOwnedOneIsReleasedAfterTheCall() {
        var vm = Engine.builder().declareEvent("tick", ScriptType.F32).build().newVm(_ -> {});
        var globals = ApiAccess.factory().runtimeOf(vm).globals().scope();
        var text = """
                fn report(dt: f32) {}
                var g: fn(f32) = report;
                var first: Option<Subscription> = None;
                var second: Option<Subscription> = None;
                export fn stored() { first = Some(events.tick.subscribe(g)); }
                export fn fresh(n: i32) {
                    let items = [n];
                    second = Some(events.tick.subscribe(fn(dt) => print(items.length)));
                }
                export fn stop() {
                    if let Some(s) = first { s.cancel(); }
                    if let Some(s) = second { s.cancel(); }
                }
                """;
        var calls = new ArrayList<List<String>>();
        for (var name : List.of("stored", "fresh")) {
            var names = new ArrayList<String>();
            var walker = new BoundTreeWalker(_ -> {}, expression -> {
                if (expression instanceof BoundExpression.RuntimeCall call) {
                    names.add(call.member().name());
                }
            });
            lower(text, globals).functions().stream()
                    .filter(function -> function.symbol().name().equals(name))
                    .findFirst()
                    .orElseThrow()
                    .body()
                    .statements()
                    .forEach(walker::walk);
            calls.add(names);
        }

        assertThat(calls.getFirst()).doesNotContain("retain", "release", "protect");
        assertThat(calls.getLast()).doesNotContain("protect").containsSubsequence("initReference", "release");
        vm.load(Source.of("game.script", text));
        vm.function("game", "stored", Runnable.class).run();
        vm.call("game", "fresh", 2);
        VmInvariants.check(vm);
        vm.function("game", "stop", Runnable.class).run();
        VmInvariants.check(vm);
    }

    private static void assertTrapKind(ThrowingCallable call, TrapKind kind) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(kind));
    }

    /// A `return` of an inlined lambda's body ends that element's call: it stores its value, releases what the
    /// body holds and unwinds the pins the body made. Each body retains an element of `grid` into a `let`, so a
    /// missed release leaves a count above its holders, and changes `grid`'s length first, which traps if a pin
    /// of an earlier element's `for var` survived its `return`.
    @Test
    void aReturnFromAnInlinedBodyReleasesWhatTheBodyHoldsAndUnwindsItsPins() {
        var vm = vmWith("""
                var grid = [[1, 2], [3, 4]];
                var list = [1, 2, 3, 4, 5];
                export fn run(target: i32) -> i32 {
                    let removed = list.removeWhere(fn(x) => {
                        grid.add([x]);
                        grid.removeLast();
                        let held = grid[0];
                        for var row in grid {
                            for var cell in row {
                                if cell == x + target { return true; }
                                if cell > 100 { return false; }
                            }
                        }
                        held.length == 3
                    });
                    let found = match list.find(fn(x) => {
                        for var row in grid { if row[0] == x { return true; } }
                        false
                    }) { Some(x) => x, None => 0 };
                    grid.add([9]);
                    list.add(target);
                    return removed * 10 + found;
                }
                export fn held(n: i32) -> i32 {
                    return list.removeWhere(fn(x) => {
                        let first = grid[0];
                        grid.add([x]);
                        grid.removeLast();
                        if x == n { return first.length == 7; }
                        false
                    });
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        var held = vm.function("ownership", "held", IntUnaryOperator.class);
        assertThat(held.applyAsInt(3)).isZero();
        VmInvariants.check(vm);
        assertThat(run.applyAsInt(1)).isEqualTo(30);
        VmInvariants.check(vm);
        assertThat(run.applyAsInt(0)).isEqualTo(20);
        VmInvariants.check(vm);
    }

    /// A loop without `var` over the list an enclosing `for var` pins is live: it takes nothing, and retains the
    /// lists its element holds only when it is live (design 3.1 rule 4, R5).
    @Test
    void aLiveLoopTakesNothingAndRetainsItsElementsCollections() {
        var scalars = runtimeCallsOf("fn f() { var xs = [1, 2]; for var a in xs { for b in xs { a += b; } } }");
        var lists = runtimeCallsOf("fn f() { var xs = [[1]]; for var a in xs { for b in xs { a.add(b.length); } } }");

        assertThat(scalars).doesNotContain("protect", "retain");
        assertThat(lists).doesNotContain("protect").containsSubsequence("retain", "release");
    }

    /// A `for var` over an empty place reads it without resolving it: over an empty list inside a lent one, it
    /// neither detaches nor traps (design 5.2), while a non-empty one traps.
    @Test
    void aForVarOverAnEmptyListInsideALentOneChangesNothing() {
        var vm = vmWith("""
                var grid: List<List<i32>> = [[1], []];
                fn touch() -> i32 { for var x in grid[1] { x += 1; } return 0; }
                fn show(values: List<List<i32>>, n: i32) -> i32 { return values.length + n; }
                export fn run(n: i32) -> i32 {
                    if n > 0 { grid[1].add(n); }
                    for var value in grid[0] { value += show(grid, touch()); }
                    return grid[0][0];
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        assertThat(run.applyAsInt(0)).isEqualTo(3);
        VmInvariants.check(vm);
        assertThatThrownBy(() -> run.applyAsInt(1))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_BORROWED));
        VmInvariants.check(vm);
    }

    /// `return`, `break` and `continue` out of `for var` loops and live loops unwind their pins: the counts are exact
    /// after each, and the list's length can change again.
    @Test
    void exitsFromForVarAndLiveLoopsUnwindThePins() {
        var vm = vmWith("""
                var grid = [[1, 2], [3, 4]];
                export fn grow(n: i32) -> i32 { grid.add([n]); grid[0].add(n); return grid.length; }
                export fn find(target: i32) -> i32 {
                    var steps = 0;
                    for i, var row in grid {
                        for var value in row {
                            for other in grid {
                                steps += 1;
                                if other[0] == target { return -steps; }
                            }
                            value += 10;
                            if value == target { return i * 100 + steps; }
                            if value > 12 { break; }
                            if value % 2 == 0 { continue; }
                            steps += 100;
                        }
                    }
                    return steps;
                }
                """);
        var find = vm.function("ownership", "find", IntUnaryOperator.class);
        var grow = vm.function("ownership", "grow", IntUnaryOperator.class);

        assertThat(find.applyAsInt(3)).isEqualTo(-2);
        VmInvariants.check(vm);
        assertThat(find.applyAsInt(12)).isEqualTo(104);
        VmInvariants.check(vm);
        assertThat(find.applyAsInt(50)).isEqualTo(4);
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(5)).isEqualTo(3);
        VmInvariants.check(vm);
    }

    /// `continue`, `break` and `return` out of a live loop release the lists its element variable retained for the
    /// iteration (R5); a loop over another list nested in the same `for var` retains nothing.
    @Test
    void exitsFromALiveLoopReleaseItsIterationsRetains() {
        var vm = vmWith("""
                var lists = [[1], [2, 2]];
                var others = [[3]];
                export fn run(n: i32) -> i32 {
                    var total = 0;
                    for var outer in lists {
                        for inner in lists {
                            outer.add(n);
                            if inner.length > 2 { continue; }
                            total += inner.length;
                            if total > 6 { break; }
                            if total == n { return -total; }
                        }
                        for inner in others {
                            if inner.length > n { continue; }
                            total += inner.length;
                        }
                    }
                    return total;
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        for (var n : new int[] {0, 3, 4, 9}) {
            var _ = run.applyAsInt(n);
            VmInvariants.check(vm);
        }
    }

    /// A trap inside a `for var` loop and inside a loan unwinds the pin and the loan: the counts are exact, and the
    /// next call changes the list's length.
    @Test
    void aTrapInsideAForVarOrALoanUnwindsItsPins() {
        var vm = vmWith("""
                var items = [1, 2, 0];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn divide(n: i32) -> i32 {
                    var sum = 0;
                    for var item in items { item = 10 / item; sum += item; }
                    return sum;
                }
                export fn lend(n: i32) -> i32 {
                    for var item in items { item += show(items, 10 / n); }
                    return items[0];
                }
                export fn grow(n: i32) -> i32 { items.add(n); return items.length; }
                """);
        var divide = vm.function("ownership", "divide", IntUnaryOperator.class);
        var lend = vm.function("ownership", "lend", IntUnaryOperator.class);
        var grow = vm.function("ownership", "grow", IntUnaryOperator.class);

        assertThatThrownBy(() -> divide.applyAsInt(0)).isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(4)).isEqualTo(4);
        VmInvariants.check(vm);
        assertThatThrownBy(() -> lend.applyAsInt(0)).isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(5)).isEqualTo(5);
        assertThat(lend.applyAsInt(5)).isEqualTo(17);
        VmInvariants.check(vm);
    }

    /// A host function called in a `for var` loop that catches the trap of a call back into the VM leaves the
    /// loop's pin: the inner host entry undoes only its own entries, and the loop goes on pinned.
    @Test
    void aTrapCaughtByAHostInsideAForVarLeavesTheOuterPin() {
        var engine = Engine.create();
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("host.attempt", IntUnaryOperator.class, n -> {
            try {
                return (Integer) requireNonNull(vm.call("ownership", "inner", n));
            } catch (ScriptTrap trap) {
                return -1;
            }
        });
        vm.load(Source.of("ownership.script", """
                var items = [1, 2];
                export fn inner(n: i32) -> i32 {
                    for var item in items { item += 10 / n; }
                    return items[0];
                }
                export fn outer(n: i32) -> i32 {
                    var total = 0;
                    for var item in items { total += host.attempt(n); item += 1; }
                    return total + items[0];
                }
                export fn grow(n: i32) -> i32 { items.add(n); return items.length; }
                """));
        var outer = vm.function("ownership", "outer", IntUnaryOperator.class);
        var grow = vm.function("ownership", "grow", IntUnaryOperator.class);

        assertThat(outer.applyAsInt(0)).isZero();
        VmInvariants.check(vm);
        assertThat(outer.applyAsInt(5)).isEqualTo(18);
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(1)).isEqualTo(3);
    }

    /// A removal at an index checks the index, reads the element into locals that count nothing, removes it, then
    /// moves its lists into owned locals: no retain, and one release for the discarded result (plan refinement 13).
    @Test
    void aRemovalsResultIsMovedOutOfTheStorageWithoutARetain() {
        var removeAt = runtimeCallsOf("fn f(i: i32) { var rows = [[1], [2]]; rows.removeAt(i); }");
        var swapRemove = runtimeCallsOf(
                "fn f(i: i32) -> i32 { var rows = [[1]]; let row = rows.swapRemove(i); " + "return row.length; }");

        assertThat(removeAt)
                .containsSubsequence("checkIndex", "removeAt", "release")
                .doesNotContain("retain");
        assertThat(swapRemove).containsSubsequence("checkIndex", "swapRemove").doesNotContain("retain");
    }

    /// The results of removals, kept, discarded and taken apart, leave the counts exact; so does `filled`, whose
    /// list is counted once per element, and `toList` and `toArray`, which share their storage.
    @Test
    void removalsFilledAndConversionsKeepTheCountsExact() {
        var vm = vmWith(BAG + """
                var rows = [[1], [2, 3], [4]];
                var bags = [Bag { items: [1], n: 1 }, Bag { items: [2, 2], n: 2 }];
                export fn run(n: i32) -> i32 {
                    let row = rows.removeAt(n % rows.length);
                    rows.swapRemove(0);
                    let bag = bags.swapRemove(0);
                    bags.insert(0, bag);
                    bags.insert(bags.length, Bag { items: row, n: n });
                    rows.insert(0, row);
                    let grid = List.filled(n, rows[0]);
                    var fixed = Array.filled(2, grid);
                    fixed[0].add(row);
                    let listed = fixed.toList();
                    rows.add([n]);
                    rows.add(grid[0]);
                    bags.clear();
                    bags.add(bag);
                    return row.length + grid.length + listed[1].length + listed.toArray()[0].length;
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        assertThat(run.applyAsInt(1)).isEqualTo(6);
        VmInvariants.check(vm);
        assertThat(run.applyAsInt(4)).isEqualTo(15);
        VmInvariants.check(vm);
        assertThat(run.applyAsInt(2)).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// `filled` of a list a `for var` pins copies it once, whatever the length, and counts the copy once per
    /// element (R1).
    @Test
    void filledOfAPinnedListCopiesItOnce() {
        var vm = vmWith("""
                var rows = [[1], [2]];
                export fn run(n: i32) -> i32 {
                    var total = 0;
                    for var row in rows {
                        let copies = List.filled(n, row);
                        row.add(n);
                        total += copies.length + copies[n - 1].length;
                    }
                    return total;
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);
        var copies = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.COPY)) {
                copies[0]++;
            }
        });
        try {
            assertThat(run.applyAsInt(5)).isEqualTo(12);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(copies[0]).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// `removeAt` and `swapRemove` reached through a call on a pinned and on a lent list of lists trap before any
    /// change: the counts are exact after each trap, and the list's length can change again.
    @Test
    void removalsOfAPinnedOrALentListTrapAndLeaveTheCountsExact() {
        var vm = vmWith("""
                var lists = [[1], [2], [3]];
                fn removeAt(n: i32) -> i32 { lists.removeAt(0); return n; }
                fn swapRemove(n: i32) -> i32 { lists.swapRemove(0); return n; }
                fn show(values: List<List<i32>>, n: i32) -> i32 { return values.length + n; }
                export fn pinned(n: i32) -> i32 {
                    for var row in lists { row.add(n); if n > 0 { removeAt(n); } else { swapRemove(n); } }
                    return lists.length;
                }
                export fn lent(n: i32) -> i32 {
                    for var cell in lists[0] { cell += show(lists, if n > 0 { removeAt(n) } else { swapRemove(n) }); }
                    return lists.length;
                }
                export fn shrink(n: i32) -> i32 { lists.removeAt(n); lists.swapRemove(0); return lists.length; }
                """);
        var pinned = vm.function("ownership", "pinned", IntUnaryOperator.class);
        var lent = vm.function("ownership", "lent", IntUnaryOperator.class);
        var shrink = vm.function("ownership", "shrink", IntUnaryOperator.class);

        for (var n : new int[] {1, 0}) {
            assertThatThrownBy(() -> pinned.applyAsInt(n))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class,
                            trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION));
            VmInvariants.check(vm);
            assertThatThrownBy(() -> lent.applyAsInt(n))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_BORROWED));
            VmInvariants.check(vm);
        }
        assertThat(shrink.applyAsInt(1)).isOne();
        VmInvariants.check(vm);
    }

    /// A map's `remove` looks the key up, reads the value into locals that count nothing, removes the entry, then
    /// moves its lists into owned locals: no retain (plan refinement 13). A lookup and a store under a key go
    /// through the unit's helpers, not through runtime calls.
    @Test
    void aMapRemovalsResultIsMovedOutOfTheStorageWithoutARetain() {
        var remove = runtimeCallsOf("fn f(k: string) -> i32 { var m = [\"a\": [1]]; m[k] = [2]; let l = m.remove(k); "
                + "return match l { Some(x) => x.length, None => 0 }; }");

        assertThat(remove).containsSubsequence("appendEntry", "removeEntry").doesNotContain("retain");
    }

    /// Insertions and removals reached through a call on a pinned and on a lent map of lists trap before any
    /// change, a removal even of an absent key: the counts are exact after each trap, and the map changes again
    /// afterwards.
    @Test
    void changesOfAPinnedOrALentMapTrapAndLeaveTheCountsExact() {
        var vm = vmWith("""
                var groups: Map<i32, List<i32>> = [1: [1], 2: [2]];
                fn insert(n: i32) -> i32 { groups[n + 10] = [n]; return n; }
                fn remove(n: i32) -> i32 { groups.remove(n); return n; }
                fn show(values: Map<i32, List<i32>>, n: i32) -> i32 { return values.length + n; }
                export fn pinned(n: i32) -> i32 {
                    for key, var group in groups { group.add(n); if n > 0 { remove(n); } else { insert(n); } }
                    return groups.length;
                }
                export fn lent(n: i32) -> i32 {
                    for var cell in groups[1] { cell += show(groups, if n > 0 { remove(n) } else { insert(n) }); }
                    return groups.length;
                }
                export fn change(n: i32) -> i32 { groups[n] = [n]; groups.remove(2); return groups.length; }
                """);
        var pinned = vm.function("ownership", "pinned", IntUnaryOperator.class);
        var lent = vm.function("ownership", "lent", IntUnaryOperator.class);
        var change = vm.function("ownership", "change", IntUnaryOperator.class);

        for (var n : new int[] {2, 7, 0}) {
            assertThatThrownBy(() -> pinned.applyAsInt(n))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class,
                            trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION));
            VmInvariants.check(vm);
            assertThatThrownBy(() -> lent.applyAsInt(n))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_BORROWED));
            VmInvariants.check(vm);
        }
        assertThat(change.applyAsInt(3)).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// Maps of lists and lists of maps changed one level at a time, copied and released, keep the counts exact.
    @Test
    void nestedMapsKeepTheCountsExact() {
        var vm = vmWith("""
                var byName: Map<string, List<i32>> = ["a": [1]];
                var rows = [["x": [1]], [:]];
                export fn run(n: i32) -> i32 {
                    let saved = byName;
                    byName["n${n}"] = [n];
                    byName["a"].add(n);
                    rows[0]["x"].add(n);
                    rows[1]["y${n}"] = byName["a"];
                    let copied = rows;
                    rows.add(["z": saved["a"]]);
                    if let Some(list) = byName.remove("n${n - 1}") { rows[0]["x"] = list; }
                    rows[1].clear();
                    return byName.length + copied[1].length + rows[0]["x"].length + saved.length;
                }
                """);
        var run = vm.function("ownership", "run", IntUnaryOperator.class);

        assertThat(run.applyAsInt(1)).isEqualTo(6);
        VmInvariants.check(vm);
        assertThat(run.applyAsInt(2)).isEqualTo(6);
        VmInvariants.check(vm);
    }

    /// A trap inside the body of a scoped lambda, two arena entries deep (milestone 6 design F11 rule 7): the
    /// unwind pops both, so after the host entry the arena and the pin stack are empty and the counts exact,
    /// with the borrow checker off (real reuse) and on; the next scoped call works.
    @Test
    void aTrapInsideAScopedLambdaLeavesTheArenaEmptyAndTheNextScopedCallWorks() {
        for (var checked : List.of(false, true)) {
            var builder = Engine.builder();
            if (checked) {
                ApiAccess.factory().enableBorrowChecks(builder);
            }
            var vm = builder.build().newVm(_ -> {});
            vm.load(Source.of("ownership.script", """
                    fn apply(f: fn(i32) -> i32, x: i32) -> i32 { return f(x); }
                    fn nested(f: fn(i32) -> i32, x: i32) -> i32 { return apply(fn(y) => f(y) + 1, x); }
                    export fn run(n: i32) -> i32 {
                        let items = [10, 20];
                        return nested(fn(i) => items[i], n);
                    }
                    """));
            var run = vm.function("ownership", "run", IntUnaryOperator.class);

            assertThatThrownBy(() -> run.applyAsInt(5)).isInstanceOf(ScriptTrap.class);
            VmInvariants.check(vm);
            assertThat(run.applyAsInt(1)).isEqualTo(21);
            VmInvariants.check(vm);
        }
    }

    private static Vm vmWith(String text) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("ownership.script", text));
        return vm;
    }

    /// Returns the names of the runtime calls in the lowered body of the last function of `text`, in tree
    /// order; the initialisers of module variables, which lowering adds as functions, are not functions of the
    /// text. A function value follows the rules of a counted scalar (milestone 6 design 3.2): a named function
    /// is an installation constant, borrowed like a stable read; a copy into a `let` retains, its last mention
    /// releases.
    @Test
    void aNamedFunctionCopiedIntoALetIsRetainedAndReleased() {
        var calls = runtimeCallsOf(TWICE + "fn f() -> i32 { let g = twice; return g(1); }");

        assertThat(calls).containsSubsequence("retain", "release").doesNotContain("protect");
    }

    @Test
    void aCallThroughAValuesOwnedResultIsMovedWithoutARetain() {
        var calls = runtimeCallsOf(TWICE
                + "fn pick() -> fn(i32) -> i32 { return twice; }\nfn f() -> i32 { let g = pick(); return g(2); }");

        assertThat(calls).doesNotContain("retain").contains("release");
    }

    @Test
    void aDiscardedFunctionValueIsReleased() {
        assertThat(runtimeCallsOf(TWICE + "fn pick() -> fn(i32) -> i32 { return twice; }\nfn f() { pick(); }"))
                .containsExactly("release");
    }

    @Test
    void aStoreOfAFunctionValueReleasesTheOldOneAfterRetainingTheNewOne() {
        var calls = runtimeCallsOf(
                TWICE + "var current: fn(i32) -> i32 = twice;\nfn f(g: fn(i32) -> i32) { current = g; }");

        assertThat(calls).containsSubsequence("retain", "release");
    }

    /// The callee is the call's first operand (design F6): read from a module variable, it is protected while
    /// the arguments run script code; read from a parameter, it needs nothing.
    @Test
    void aCalleeReadFromAModuleVariableIsProtectedWhileTheArgumentsRunScriptCode() {
        var calls = runtimeCallsOf(TWICE + """
                var current: fn(i32) -> i32 = twice;
                fn change() -> i32 { current = twice; return 1; }
                fn f() -> i32 { return current(change()); }
                """);

        assertThat(calls).containsSubsequence("depth", "protect", "unwindTo");
    }

    @Test
    void aCalleeReadFromAParameterNeedsNoProtection() {
        var calls = runtimeCallsOf("fn f(g: fn(i32) -> i32, n: i32) -> i32 { return g(n + 1); }");

        assertThat(calls).doesNotContain("protect", "retain", "release");
    }

    /// A lambda's creation is a construction (milestone 6 design F4): a borrowed counted capture is retained
    /// into an owner of the creation's frame, written into the new value, and moved there: the owner is
    /// cleared, so the frame's end, which would release it after a trap (R4), releases nothing.
    @Test
    void aLambdaRetainsABorrowedCaptureAndMovesItIntoTheValue() {
        var calls = runtimeCallsOf("fn f(xs: List<i32>) -> fn() -> i32 { return fn() => xs.length; }", "f", false);

        assertThat(calls).containsExactly("retain", "initReference", "release");
    }

    /// A lambda capturing only scalars retains nothing; each capture is written with the `init` of its kind, in
    /// the order of first mention.
    @Test
    void aLambdaCapturingScalarsRetainsNothing() {
        var calls = runtimeCallsOf("fn f(n: i32, x: f32) -> fn() -> f32 { return fn() => x * f32(n); }", "f", false);

        assertThat(calls).containsExactly("initFloat", "initInt");
    }

    /// A capture read in the body is a borrowed binding (design F6): read in place without a count, but
    /// retained when the body returns or stores it (R1).
    @Test
    void aCaptureIsBorrowedInTheBodyAndRetainedWhenReturned() {
        var read =
                runtimeCallsOf("fn f(xs: List<i32>) -> fn() -> i32 { return fn() => xs.length; }", "f$lambda$1", false);
        var returned =
                runtimeCallsOf("fn f(xs: List<i32>) -> fn() -> List<i32> { return fn() => xs; }", "f$lambda$1", false);

        assertThat(read).doesNotContain("retain", "release");
        assertThat(returned).containsExactly("retain");
    }

    /// Under the borrow checker, a lambda's creation records the versions of what it captures, and each read
    /// of a counted capture in its body checks it (plan refinement 10).
    @Test
    void theBorrowCheckerRecordsAndChecksCountedCaptures() {
        var text = "fn f(xs: List<i32>, n: i32) -> fn() -> i32 { return fn() => xs.length + n; }";

        assertThat(runtimeCallsOf(text, "f", true)).containsSubsequence("initInt", "recordCaptures");
        assertThat(runtimeCallsOf(text, "f$lambda$1", true)).containsOnlyOnce("checkCapture");
    }

    /// Returns the runtime calls of the lowered function `name` of `text`, in tree order.
    private static List<String> runtimeCallsOf(String text, String name, boolean borrowChecks) {
        var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
        var names = new ArrayList<String>();
        var walker = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.RuntimeCall call) {
                names.add(call.member().name());
            }
        });
        var function = lower(text, settings).functions().stream()
                .filter(candidate -> candidate.symbol().name().equals(name))
                .findFirst()
                .orElseThrow();
        function.body().statements().forEach(walker::walk);
        return names;
    }

    private static List<String> runtimeCallsOf(String text) {
        var names = new ArrayList<String>();
        walkLastFunction(text, _ -> {}, expression -> {
            if (expression instanceof BoundExpression.RuntimeCall call) {
                names.add(call.member().name());
            }
        });
        return names;
    }

    /// Returns every lowered statement of the last function of `text`, in tree order.
    private static List<BoundStatement> statementsOf(String text) {
        var statements = new ArrayList<BoundStatement>();
        walkLastFunction(text, statements::add, _ -> {});
        return statements;
    }

    private static void walkLastFunction(
            String text, Consumer<BoundStatement> onStatement, Consumer<BoundExpression> onExpression) {
        var walker = new BoundTreeWalker(onStatement, onExpression);
        var functions = lower(text).functions().stream()
                .filter(function -> !function.symbol().name().startsWith("$init$"))
                .toList();
        for (var statement : functions.getLast().body().statements()) {
            walker.walk(statement);
        }
    }

    private static BoundModule lower(String text) {
        return lower(text, CompilerSettings.PRODUCTION);
    }

    private static BoundModule lower(String text, CompilerSettings settings) {
        return lower(text, settings, GlobalScope.EMPTY);
    }

    private static BoundModule lower(String text, GlobalScope globals) {
        return lower(text, CompilerSettings.PRODUCTION, globals);
    }

    private static BoundModule lower(String text, CompilerSettings settings, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        assertThat(bag.hasErrors()).as("%s", bag).isFalse();
        return Lowerer.lower(module, globals.javaClasses().structRecords(), settings);
    }
}
