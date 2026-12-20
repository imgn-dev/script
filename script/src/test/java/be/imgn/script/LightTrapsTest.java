package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A light engine's trap ([Engine.Builder#lightTraps(boolean)], design 5.6) gives what an ordinary engine's gives
/// from every accessor, the Java stack trace aside: for each way a call traps, the same trap in both engines has
/// the same kind, message, cause, functions, limit, location, script frames, diagnostic and rendering, and the
/// script frames are those of every Java frame of the stack, nested entries into the VM included.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class LightTrapsTest {

    private static final String DOWN = "fn down(n: i32) -> i32 { return down(n + 1) + 1; }\nprint(down(0));";

    /// A way a call traps, and the script frames of its trap.
    enum Case {
        TOP_LEVEL("<module initialiser> (rules/arena.script:3:7)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get().build().newVm(_ -> {});
                return trapOf(() -> vm.load(Source.of(
                        "rules/arena.script", "let rewards = [10, 20];\nlet pick = 3;\nprint(rewards[pick]);")));
            }
        },
        IMPORTED_FUNCTION("hit (monsters/skeleton.script:2:16)", "<module initialiser> (game.script:2:7)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get().build().newVm(_ -> {});
                vm.load(Source.of(
                        "monsters/skeleton.script", "export fn hit(hp: i32) -> i32 {\n    return 100 / hp;\n}"));
                return trapOf(
                        () -> vm.load(Source.of("game.script", "import monsters.skeleton;\nprint(skeleton.hit(0));")));
            }
        },
        HANDLER("split (combat.script:1:41)", "on hit (combat.script:2:24)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = combat(builders);
                return trapOf(() -> vm.raise("hit", 0));
            }
        },
        SCRIPT_RAISE("split (combat.script:1:41)", "on hit (combat.script:2:24)", "strike (combat.script:3:22)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = combat(builders);
                return trapOf(() -> vm.call("combat", "strike"));
            }
        },
        COROUTINE("rations (patrols.script:1:44)", "patrol (patrols.script:4:11)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get().build().newVm(_ -> {});
                vm.load(Source.of("patrols.script", """
                        fn rations(guards: i32) -> i32 { return 12 / guards; }
                        coroutine fn patrol(guards: i32) {
                            wait next;
                            print(rations(guards));
                        }
                        start patrol(0);
                        """));
                return trapOf(() -> vm.advance(1));
            }
        },
        HOST_EXCEPTION("<module initialiser> (spawn.script:2:11)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get()
                        .defineFunction("check", IntUnaryOperator.class, value -> {
                            throw new HostFunctionException("no monster has " + value + " health");
                        })
                        .build()
                        .newVm(_ -> {});
                return trapOf(() -> vm.load(Source.of("spawn.script", "let health = -5;\nprint(1 + check(health));")));
            }
        },
        JAVA_EXCEPTION("go (spawn.script:1:25)", "<module initialiser> (spawn.script:2:7)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get()
                        .defineFunction("fail", IntUnaryOperator.class, value -> {
                            throw new IllegalStateException("no such monster: " + value);
                        })
                        .build()
                        .newVm(_ -> {});
                return trapOf(
                        () -> vm.load(Source.of("spawn.script", "fn go() -> i32 { return fail(3); }\nprint(go());")));
            }
        },
        JAVA_CALLBACK("onClick (ui.script:1:25)", "click (ui.script:2:28)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get()
                        .declareClass(CallbackFixtures.Callback.class)
                        .declareClass(CallbackFixtures.Keeper.class)
                        .build()
                        .newVm(_ -> {});
                vm.load(Source.of("ui.script", """
                        fn onClick() { print(12 / 0); }
                        export fn click() { Keeper.runNow(onClick); }
                        """));
                return trapOf(() -> vm.call("ui", "click"));
            }
        },
        NESTED_LOAD(
                "<module initialiser> (broken.script:1:9)",
                "go (loader.script:1:11)",
                "<module initialiser> (loader.script:2:1)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var self = new ArrayList<Vm>();
                var vm = builders.get()
                        .defineFunction(
                                "loadBroken",
                                Runnable.class,
                                () -> self.getFirst().load(Source.of("broken.script", "print(1 / 0);")))
                        .build()
                        .newVm(_ -> {});
                self.add(vm);
                return trapOf(() -> vm.load(Source.of("loader.script", "fn go() { loadBroken(); }\ngo();")));
            }
        },
        HOST_RECURSION(
                "go (echo.script:2:26)", "go (echo.script:2:40)", "go (echo.script:2:40)", "go (echo.script:2:40)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var self = new ArrayList<Vm>();
                var vm = builders.get()
                        .defineFunction("again", IntUnaryOperator.class, n ->
                                (int) Objects.requireNonNull(self.getFirst().call("echo", "go", n)))
                        .build()
                        .newVm(_ -> {});
                self.add(vm);
                vm.load(Source.of("echo.script", """
                        export fn go(n: i32) -> i32 {
                            if n == 0 { return 1 / n; } return again(n - 1);
                        }
                        """));
                return trapOf(() -> vm.call("echo", "go", 3));
            }
        },
        OTHER_VM("hit (far.script:2:16)", "go (near.script:2:12)", "<module initialiser> (near.script:4:7)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var far = builders.get().build().newVm(_ -> {});
                far.load(Source.of("far.script", "export fn hit(hp: i32) -> i32 {\n    return 100 / hp;\n}"));
                var vm = builders.get()
                        .defineFunction(
                                "farHit", IntUnaryOperator.class, far.function("far", "hit", IntUnaryOperator.class))
                        .build()
                        .newVm(_ -> {});
                return trapOf(() -> vm.load(Source.of(
                        "near.script", "fn go(n: i32) -> i32 {\n    return farHit(n) + 1;\n}\nprint(go(0));")));
            }
        },
        COUNTED_RECURSION(Collections.nCopies(1018, "down (deep.script:1:33)")) {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get().metering(true).build().newVm(_ -> {});
                return trapOf(() -> vm.load(Source.of("deep.script", DOWN)));
            }
        },
        STACK_OVERFLOW(Collections.nCopies(1024, "down (deep.script:1:33)")) {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get().build().newVm(_ -> {});
                return trapOf(() -> vm.load(Source.of("deep.script", DOWN)));
            }
        },
        BUDGET("spin (spin.script:3:5)") {
            @Override
            ScriptTrap trap(Supplier<Engine.Builder> builders) {
                var vm = builders.get()
                        .metering(true)
                        .limits(ResourceLimits.DEFAULT.withExecutionBudget(10_000))
                        .build()
                        .newVm(_ -> {});
                vm.load(Source.of("spin.script", """
                        export fn spin(n: i32) -> i32 {
                            var i = 0;
                            while true { i += n; }
                            return i;
                        }
                        """));
                return trapOf(() -> vm.call("spin", "spin", 1));
            }
        };

        /// The frames of the case's trap; unmodifiable, from [List#of(Object...)] or [Collections#nCopies(int,
        /// Object)].
        @SuppressWarnings("ImmutableEnumChecker")
        private final List<String> frames;

        Case(String... frames) {
            this(List.of(frames));
        }

        Case(List<String> frames) {
            this.frames = frames;
        }

        /// Returns the trap of a VM of an engine that a builder of `builders` builds, with what the case needs
        /// added; any other engine the case needs is built from one too.
        abstract ScriptTrap trap(Supplier<Engine.Builder> builders);

        private static Vm combat(Supplier<Engine.Builder> builders) {
            var vm = builders.get().declareEvent("hit", ScriptType.I32).build().newVm(_ -> {});
            vm.load(Source.of("combat.script", """
                    fn split(parts: i32) -> i32 { return 12 / parts; }
                    on hit(damage) { print(split(damage)); }
                    export fn strike() { events.hit.raise(0); }
                    """));
            return vm;
        }
    }

    @ParameterizedTest
    @EnumSource
    void aLightTrapGivesWhatAnOrdinaryTrapGives(Case trapCase) {
        var ordinary = trapCase.trap(Engine::builder);
        var light = trapCase.trap(() -> Engine.builder().lightTraps(true));

        assertThat(ordinary.scriptStackTrace()).map(ScriptStackFrame::toString).isEqualTo(trapCase.frames);
        assertThat(accessors(light)).isEqualTo(accessors(ordinary));
        assertThat(ordinary.getStackTrace()).isNotEmpty();
        if (trapCase == Case.STACK_OVERFLOW) {
            // Made from the stack overflow, whose stack trace it keeps.
            assertThat(light.getStackTrace()).hasSameSizeAs(ordinary.getStackTrace());
        } else {
            assertThat(light.getStackTrace()).isEmpty();
        }
    }

    @Test
    void anEngineSaysWhetherItsTrapsAreLight() {
        assertThat(Engine.builder().build().lightTraps()).isFalse();
        assertThat(Engine.builder().lightTraps(true).build().lightTraps()).isTrue();
        assertThat(Engine.builder().lightTraps(true).lightTraps(false).build().lightTraps())
                .isFalse();
    }

    /// Returns what each accessor of `trap` but the Java stack trace gives.
    private static List<@Nullable Object> accessors(ScriptTrap trap) {
        var cause = trap.getCause();
        return Arrays.asList(
                trap.kind(),
                trap.getMessage(),
                cause == null ? null : cause.getClass(),
                cause == null ? null : cause.getMessage(),
                trap.moduleName(),
                trap.function(),
                trap.entryPoint(),
                trap.limit(),
                trap.budgetOwner(),
                trap.subscriber(),
                trap.omittedTraps(),
                trap.location(),
                trap.scriptStackTrace(),
                trap.diagnostic("TEST01"),
                trap.render(),
                List.of(trap.getSuppressed()).size());
    }

    private static ScriptTrap trapOf(ThrowingCallable call) {
        return catchThrowableOfType(ScriptTrap.class, call);
    }
}
