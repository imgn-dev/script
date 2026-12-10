package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The copies value semantics costs (milestone 5 design 2.3, 13), counted through [RuntimeHooks]: a module variable
/// changed every frame by a function that iterates it, reads it into `let`s whose last mention precedes the change,
/// and passes it to functions, is never copied, nor is one changed in the arm of an `if let` whose scrutinee is its
/// element; with a `let` mentioned after the change, or written in the body of a loop that iterates it, it is copied
/// once per frame.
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
