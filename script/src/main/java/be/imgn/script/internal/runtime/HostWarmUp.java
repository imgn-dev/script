package be.imgn.script.internal.runtime;

import be.imgn.script.Engine;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.SwitchPoint;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Runs, once per process, the host's paths that [RuntimeWarmUp] leaves out because they are the host's choice
/// rather than a script's (design 5.20): the conversions of collections, `Option`s, enums and maps at the host
/// boundary in both directions, a save, its parsing and its restore, and the profiling of a snippet handle's guard.
/// The first use of each loads classes of the library and makes the JDK generate some (the classifiers of pattern
/// switches, string concatenations, method handle forms); after it, a host's first conversion, save or snippet
/// handle call generates none. `Vm.prepare()` runs it, and so does the creation of an entry point that converts.
///
/// The snippet handle's guard ([java.lang.invoke.SwitchPoint#guardWithTest]) counts its first calls, then, at the
/// 31st, replaces its form by one that no longer counts (`java.lang.invoke.MethodHandle.DONT_INLINE_THRESHOLD`,
/// 30), which the JDK compiles once per erased type; the warm-up calls a guard of each type a snippet's method can
/// have [#GUARD_CALLS] times.
final class HostWarmUp {

    /// The calls after which a guard of a switch point stops counting, and one more.
    private static final int GUARD_CALLS = 32;

    /// An `f32` the conversions pass.
    private static final float HALF = 0.5f;

    /// The return types of a snippet's method, erased: every type a snippet handle's guard can have.
    private static final List<Class<?>> SNIPPET_RESULTS =
            List.of(int.class, long.class, float.class, boolean.class, Object.class, void.class);

    /// Exported functions and values of every form that converts at the host boundary: lists of each scalar kind,
    /// of strings and nested, an `Array`, `Option`s of each kind, an enum without fields and a map.
    private static final String MODULE = """
            export enum Mode { Calm, Angry }
            export let numbers: Array<i32> = [1, 2];
            export let modes = [Mode.Calm, Mode.Angry];
            export let counts = ["a": 1, "b": 2];
            export fn lists(
                a: List<i32>, b: List<i64>, c: List<f32>, d: List<bool>, e: List<string>, f: List<List<i32>>,
            ) -> List<List<string>> {
                return [e, ["${a.length + b.length + c.length + d.length + f.length}"]];
            }
            export fn options(a: Option<i32>, b: Option<i64>, c: Option<f32>, d: Option<string>) -> Option<string> {
                return match a { Some(_) => d, None => None };
            }
            export fn changed(mode: Mode) -> Mode {
                return match mode { Mode.Calm => Mode.Angry, Mode.Angry => Mode.Calm };
            }
            export fn table() -> Map<string, i32> {
                return ["a": 1, "b": 2];
            }
            """;

    static {
        run();
    }

    private HostWarmUp() {}

    /// Returns once the warm-up has run; the first call runs it.
    static void ensureDone() {
        // Calling a static method initialises the class, which runs the warm-up; there is nothing else to do.
    }

    private static void run() {
        var engine = Engine.builder().build();
        var vm = engine.newVm(_ -> {});
        var module = vm.load(Source.of("warm.script", MODULE));
        var _ = vm.call(
                "warm",
                "lists",
                List.of(1, 2),
                new long[] {1},
                new float[] {HALF},
                List.of(true),
                new String[] {"warm"},
                List.of(List.of(1)));
        var _ = vm.call("warm", "options", Optional.of(1), Optional.of(2L), Optional.empty(), Optional.of("up"));
        var _ = vm.call("warm", "options", Optional.empty(), Optional.empty(), Optional.of(HALF), Optional.empty());
        var _ = vm.call("warm", "changed", "Calm");
        var _ = vm.call("warm", "table");
        var _ = vm.value("warm", "numbers", int[].class);
        var _ = vm.value("warm", "numbers", List.class);
        var _ = vm.value("warm", "modes", String[].class);
        var _ = vm.value("warm", "counts", Map.class);
        var restored = engine.newVm(_ -> {});
        var _ = restored.restore(SavedVm.parse(vm.save()), List.of(module));
        warmUpGuards();
    }

    /// Calls a guard of a switch point of each erased type a snippet's method can have [#GUARD_CALLS] times, so that
    /// the JDK compiles the form it switches to once it stops counting.
    private static void warmUpGuards() {
        for (var result : SNIPPET_RESULTS) {
            var type = MethodType.methodType(result);
            var guard = new SwitchPoint().guardWithTest(MethodHandles.empty(type), MethodHandles.empty(type));
            // A Runnable proxy calls the guard without the engine's Java code catching Throwable.
            var call = MethodHandleProxies.asInterfaceInstance(Runnable.class, MethodHandles.dropReturn(guard));
            for (var calls = 0; calls < GUARD_CALLS; calls++) {
                call.run();
            }
        }
    }
}
