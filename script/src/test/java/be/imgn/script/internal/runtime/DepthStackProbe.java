package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.testsuite.fixtures.Callbacks;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/// Runs in a JVM of its own, started by [CallDepthStackTest] with an explicit stack size: recurses through every
/// call path of milestone 8 design CD2, with frames of 1 and of 60 locals, and writes one line per path and frame
/// to the file its first argument names: `PATH LOCALS LEVELS UNITS OUTCOME`. `LEVELS` is how many levels an
/// unmetered VM reached before the stack overflowed, and `UNITS` the units of depth a metered VM charged per level,
/// both `-1` unless the second argument is `measure`; `OUTCOME` is how a metered recursion under the call depth of
/// the third argument ended: `counted` for the counted trap, `fallback` for the [StackOverflowError] fallback, or
/// what else happened.
public final class DepthStackProbe {

    /// The locals of the frames of each recursion.
    static final List<Integer> LOCALS = List.of(1, 60);

    /// The two call depths whose levels give the units a metered VM charges per level: both fit a stack of 512 KB.
    private static final int LOWER_DEPTH = 1000;

    private static final int UPPER_DEPTH = 2000;

    /// The paths of design CD2's table and 5.1's measurements.
    enum Path {
        /// A direct call of a named function.
        DIRECT,
        /// A lambda called through a function value.
        LAMBDA,
        /// A named function called through a function value, its slot.
        NAMED_VALUE,
        /// Another module's exported function, through its call site, calling back through a function value.
        EXPORT,
        /// A function that Java calls back: a host function, Java code, a host entry.
        JAVA_CALLBACK,
        /// A handler whose host function raises its event from Java.
        HOST_RAISE,
        /// A handler that raises its own event.
        SCRIPT_RAISE
    }

    private DepthStackProbe() {}

    /// Probes every path; see the class comment for the arguments.
    public static void main(String[] arguments) throws IOException {
        var measure = arguments[1].equals("measure");
        var callDepth = Integer.parseInt(arguments[2]);
        var lines = new ArrayList<String>();
        for (var path : Path.values()) {
            for (var locals : LOCALS) {
                var levels = measure ? unmeteredLevels(path, locals) : -1;
                var units = measure ? unitsPerLevel(path, locals) : -1;
                var outcome = outcome(path, locals, callDepth);
                lines.add(String.format(Locale.ROOT, "%s %d %d %.3f %s", path, locals, levels, units, outcome));
            }
        }
        Files.write(java.nio.file.Path.of(arguments[0]), lines);
    }

    /// Returns how many levels an unmetered VM reaches through `path` before the stack overflows.
    private static int unmeteredLevels(Path path, int locals) {
        var vm = newVm(Engine.builder(), path, locals);
        var trap = run(vm);
        if (trap == null || !(trap.getCause() instanceof StackOverflowError)) {
            throw new IllegalStateException(path + " did not overflow the stack: " + trap);
        }
        return count(vm);
    }

    /// Returns the units of depth a metered VM charges per level of `path`: the difference of two call depths over
    /// the difference of the levels they let run.
    private static double unitsPerLevel(Path path, int locals) {
        var vm = newVm(Engine.builder().metering(true), path, locals);
        vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(LOWER_DEPTH));
        var _ = run(vm);
        var lower = count(vm);
        vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(UPPER_DEPTH));
        var _ = run(vm);
        var upper = count(vm);
        return (UPPER_DEPTH - LOWER_DEPTH) / (double) (upper - lower);
    }

    /// Returns how a metered recursion through `path` under the call depth `callDepth` ends.
    private static String outcome(Path path, int locals, int callDepth) {
        var vm = newVm(Engine.builder().metering(true), path, locals);
        vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(callDepth));
        var trap = run(vm);
        if (trap == null) {
            return "returned";
        }
        if (trap.kind() != TrapKind.CALL_DEPTH_EXCEEDED) {
            return trap.kind().name();
        }
        return trap.getCause() instanceof StackOverflowError ? "fallback" : "counted";
    }

    /// Starts the recursion of `vm`, and returns the trap that ended it, `null` if it returned.
    private static @Nullable ScriptTrap run(Vm vm) {
        try {
            vm.call("main", "launch");
            return null;
        } catch (ScriptTrap trap) {
            return trap;
        }
    }

    private static int count(Vm vm) {
        return (Integer) requireNonNull(vm.call("main", "count"));
    }

    /// Returns a VM of an engine `builder` makes, whose module `main` recurses through `path` with frames of
    /// `locals` locals when its `launch` is called, counting the levels in `n`.
    private static Vm newVm(Engine.Builder builder, Path path, int locals) {
        var engine = builder.declareEvent("tick", ScriptType.F32)
                .declareClass(CallbackFixtures.Callback.class)
                .declareClass(Callbacks.class)
                .build();
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("probe.raise", Runnable.class, () -> vm.raise("tick", 0f));
        if (path == Path.EXPORT) {
            vm.load(Source.of("relay.script", """
                    export fn bounce(next: fn(i32) -> i32, k: i32) -> i32 {
                        return next(k + 1);
                    }
                    """));
        }
        vm.load(Source.of("main.script", moduleOf(path, locals)));
        return vm;
    }

    /// Returns the module `main` of `path` with frames of `locals` locals.
    private static String moduleOf(Path path, int locals) {
        var body = new StringBuilder("let a0 = n + 1;\n");
        for (var local = 1; local < locals; local++) {
            body.append("let a").append(local).append(" = a").append(local - 1).append(" + 1;\n");
        }
        body.append("n = a").append(locals - 1).append(" - ").append(locals - 1).append(";\n");
        var imports = path == Path.EXPORT ? "import relay;\n" : "";
        var common = imports + "var n = 0;\nexport fn count() -> i32 { return n; }\n";
        return common
                + switch (path) {
                    case DIRECT ->
                        "fn level(k: i32) -> i32 {\n" + body + "return level(k + 1) + 1;\n}\n"
                                + "export fn launch() -> i32 { n = 0; return level(0); }\n";
                    case LAMBDA ->
                        "var f: fn(i32) -> i32 = fn(x: i32) => x;\n"
                                + "export fn launch() -> i32 {\nn = 0;\nf = fn(k: i32) -> i32 {\n" + body
                                + "return f(k + 1) + 1;\n};\nreturn f(0);\n}\n";
                    case NAMED_VALUE ->
                        "fn stop(k: i32) -> i32 { return k; }\nvar g: fn(i32) -> i32 = stop;\n"
                                + "fn level(k: i32) -> i32 {\n" + body + "return g(k + 1) + 1;\n}\n"
                                + "export fn launch() -> i32 { n = 0; g = level; return level(0); }\n";
                    case EXPORT ->
                        "fn level(k: i32) -> i32 {\n" + body
                                + "return relay.bounce(level, k) + 1;\n}\n"
                                + "export fn launch() -> i32 { n = 0; return level(0); }\n";
                    case JAVA_CALLBACK ->
                        "fn level() {\n" + body + "Callbacks.runNow(level);\n}\n"
                                + "export fn launch() -> i32 { n = 0; level(); return 0; }\n";
                    case HOST_RAISE ->
                        "on tick(dt) {\n" + body + "probe.raise();\n}\n"
                                + "export fn launch() -> i32 { n = 0; probe.raise(); return 0; }\n";
                    case SCRIPT_RAISE ->
                        "on tick(dt) {\n" + body + "events.tick.raise(dt);\n}\n"
                                + "export fn launch() -> i32 { n = 0; events.tick.raise(0.0); return 0; }\n";
                };
    }
}
