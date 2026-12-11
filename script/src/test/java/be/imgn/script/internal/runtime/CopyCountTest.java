package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The copies value semantics costs (milestone 5 design 2.3, 13), counted through [RuntimeHooks]: a module variable
/// changed every frame by a function that iterates it, reads it into `let`s whose last mention precedes the change,
/// and passes it to functions, is never copied, nor is one changed in the arm of an `if let` whose scrutinee is its
/// element; with a `let` mentioned after the change, or written in the body of a loop that iterates it, it is copied
/// once per frame. A map of lists behaves as a list does.
class CopyCountTest {

    private static final int FRAMES = 20;

    private static final String MODULE = """
            var enemies = [1, 2, 3];
            fn total(xs: List<i32>) -> i32 { return xs.length; }
            fn first(xs: List<i32>, n: i32) -> i32 { return xs[0] + n; }
            export fn frame(n: i32) -> i32 {
                var alive = 0;
                for enemy in enemies {
                    if enemy > 0 { alive += 1; }
                }
                let seen = enemies;
                let count = total(seen) + first(enemies, n);
                enemies.add(n);
                enemies[0] = count;
                return count + alive;
            }
            var groups = [[1], [2]];
            export fn frameGroups(n: i32) -> i32 {
                if let Some(_) = groups.get(1) { groups[1].add(n); }
                if let Some(group) = groups.get(0) {
                    let length = group.length;
                    groups[0].add(length);
                }
                return groups[1].length;
            }
            export fn frameSnapshot(n: i32) -> i32 {
                var sum = 0;
                for enemy in enemies {
                    enemies[0] = enemy + n;
                    sum += enemy;
                }
                return sum;
            }
            export fn frameKeeping(n: i32) -> i32 {
                let seen = enemies;
                enemies.add(n);
                return seen.length;
            }
            struct Context { all: List<i32>, me: i32 }
            fn pick(context: Context) -> i32 { return context.all.length + context.me; }
            export fn frameLoans(n: i32) -> i32 {
                var sum = 0;
                for var enemy in enemies {
                    enemy += 1;
                    sum += total(enemies) + first(enemies, n);
                }
                return sum;
            }
            export fn frameBranchValue(n: i32) -> i32 {
                var sum = 0;
                for var enemy in enemies {
                    sum += total(if n < 0 { [] } else { enemies });
                }
                return sum;
            }
            export fn frameConstruction(n: i32) -> i32 {
                var sum = 0;
                for var enemy in enemies {
                    sum += pick(Context { all: enemies, me: enemy });
                }
                return sum;
            }
            export fn frameGroupsPinned(n: i32) -> i32 {
                var sum = 0;
                for var group in groups {
                    if let Some(_) = groups.get(1) { groups[1].add(n); }
                    sum += group.length;
                }
                return sum;
            }
            var byId: Map<i32, List<i32>> = [1: [1], 2: [2]];
            export fn frameMap(n: i32) -> i32 {
                if let Some(_) = byId.get(2) { byId[2].add(n); }
                return byId[2].length;
            }
            export fn frameMapPinned(n: i32) -> i32 {
                var sum = 0;
                for id, var group in byId {
                    if let Some(_) = byId.get(id) { byId[id].add(n); }
                    sum += group.length;
                }
                return sum;
            }
            """;

    private final Vm vm = Engine.create().newVm(_ -> {});

    @Test
    void aVariableWhoseLetsAreReleasedBeforeTheChangeIsNeverCopied() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frame", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isZero();
        VmInvariants.check(vm);
    }

    @Test
    void anIfLetScrutineeIsNotHeldIntoItsArm() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameGroups", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isZero();
        VmInvariants.check(vm);
    }

    @Test
    void aSnapshotLoopWhoseBodyChangesItsCollectionCopiesOncePerLoop() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameSnapshot", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isEqualTo(FRAMES);
        VmInvariants.check(vm);
    }

    @Test
    void aLetMentionedAfterTheChangeCopiesOncePerFrame() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameKeeping", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isEqualTo(FRAMES);
        VmInvariants.check(vm);
    }

    /// In the body of a `for var`, passing the pinned list lends it: nothing is copied (design 3.1 rule 5).
    @Test
    void aPinnedListPassedToCallsIsLentNotCopied() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameLoans", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isZero();
        VmInvariants.check(vm);
    }

    /// Storing a pinned list into a branch value or a construction copies it, once per iteration (design 3.1 rule
    /// 5, R1).
    @Test
    void aPinnedListInABranchValueOrAConstructionIsCopiedAtEachIteration() {
        vm.load(Source.of("copies.script", MODULE));
        var branch = vm.function("copies", "frameBranchValue", IntUnaryOperator.class);
        var construction = vm.function("copies", "frameConstruction", IntUnaryOperator.class);

        assertThat(copiesOver(branch)).isEqualTo(FRAMES * 3);
        assertThat(copiesOver(construction)).isEqualTo(FRAMES * 3);
        VmInvariants.check(vm);
    }

    /// The scrutinee of an `if let` is not held into its arm, also in the body of a `for var` over the same list:
    /// the change of an element neither copies nor traps (design 3.3).
    @Test
    void anIfLetScrutineeIsNotHeldIntoItsArmInAForVar() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameGroupsPinned", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isZero();
        VmInvariants.check(vm);
    }

    /// The same holds for a map of lists: `if let Some(_) = groups.get(id) { groups[id].add(x); }` neither copies
    /// nor traps, alone or in the body of a `for var` over the map (design 3.3).
    @Test
    void anIfLetScrutineeOfAMapIsNotHeldIntoItsArm() {
        vm.load(Source.of("copies.script", MODULE));
        var frame = vm.function("copies", "frameMap", IntUnaryOperator.class);
        var pinned = vm.function("copies", "frameMapPinned", IntUnaryOperator.class);

        assertThat(copiesOver(frame)).isZero();
        assertThat(copiesOver(pinned)).isZero();
        VmInvariants.check(vm);
    }

    /// A host array passed to functions, iterated and indexed is lent, never copied (design 6.3); stored into a
    /// module variable, it is copied once per frame, into a storage whose capacity is its length, not its arrays'.
    @Test
    void aHostArrayPassedToFunctionsIsNeverCopied() {
        var hostVm = Engine.builder()
                .declareHostArray("speeds", ScriptType.F32)
                .build()
                .newVm(_ -> {});
        hostVm.hostArray("speeds").bind(3, new float[] {1, 2, 3, 4, 5, 6, 7, 8});
        hostVm.load(Source.of("copies.script", """
                fn total(xs: Array<f32>) -> i32 { return xs.length; }
                fn first(xs: Array<f32>, n: i32) -> f32 { return xs[0] + f32(n); }
                var kept: Array<f32> = [];
                export fn frame(n: i32) -> i32 {
                    var sum = total(speeds);
                    for var speed in speeds {
                        speed += first(speeds, n);
                        sum += total(speeds);
                    }
                    for speed in speeds { sum += total(speeds); }
                    speeds[0] = 1.0;
                    return sum;
                }
                export fn frameKeeping(n: i32) -> i32 {
                    kept = speeds;
                    return kept.length;
                }
                """));

        assertThat(copiesOver(hostVm.function("copies", "frame", IntUnaryOperator.class)))
                .isZero();
        assertThat(copiesOver(hostVm.function("copies", "frameKeeping", IntUnaryOperator.class)))
                .isEqualTo(FRAMES);
        var kept = VmCounts.count(ApiAccess.factory().runtimeOf(hostVm).countRoots()).stream()
                .filter(found -> found.path().equals("copies.kept"))
                .findFirst()
                .orElseThrow();
        assertThat(((ColumnStorage) kept.storage()).capacity()).isEqualTo(3);
        VmInvariants.check(hostVm);
    }

    /// Calls `frame` [#FRAMES] times and returns the number of storages copied meanwhile.
    private static int copiesOver(IntUnaryOperator frame) {
        var copies = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.COPY)) {
                copies[0]++;
            }
        });
        try {
            for (var n = 0; n < FRAMES; n++) {
                var _ = frame.applyAsInt(n);
            }
        } finally {
            RuntimeHooks.remove();
        }
        return copies[0];
    }
}
