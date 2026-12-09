package be.imgn.script.internal.runtime;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// Runs in a JVM of its own, started by [StackOverflowRecoveryTest]: recursion overflows the stack while the
/// innermost frames use every runtime helper, a module variable and a host function, then the same VM and a new VM
/// must still run them all and trap normally (design 4). Reports through its exit code, since a JVM whose classes an
/// overflow broke may not even be able to print.
public final class OverflowProbe {

    static final int SUCCESS = 0;
    static final int NO_OVERFLOW = 3;
    static final int UNEXPECTED_OUTCOME = 4;
    static final int HELPERS_BROKEN = 5;

    /// The module variable the helpers use; each module that runs them declares it.
    private static final String MODULE_VARIABLES = "var counter = 0;\n";

    /// Every runtime helper, a module variable, and a call of the VM's host function `helper.twice`.
    private static final String HELPERS = """
            print(1);
            print(0.1);
            print(true);
            print("a" + "b");
            print("a" == "b");
            print(7 / 2);
            print(7 % 2);
            print("ab".length);
            print(" a ".trim());
            print("abc".substring(1, 2));
            print("abc".contains("b"));
            print("abc".startsWith("a"));
            print("abc".endsWith("c"));
            print("a" < "b");
            print("x${1}y${2.5}z");
            print("${1}${2}${3}${4}${5}");
            print(f32(3));
            print(i32(2.5));
            print(math.abs(-2));
            print(math.sqrt(4.0));
            print(math.pow(2.0, 10.0));
            print(math.sin(100000000.0));
            print(math.atan2(1.0, 1.0));
            print(math.round(2.5));
            counter += 1;
            print(counter);
            print(helper.twice(21));
            """;

    private static final List<String> HELPERS_OUTPUT = List.of(
            "1",
            "0.1",
            "true",
            "ab",
            "false",
            "3",
            "1",
            "2",
            "a",
            "b",
            "true",
            "true",
            "true",
            "true",
            "x1y2.5z",
            "12345",
            "3.0",
            "2",
            "2",
            "2.0",
            "1024.0",
            "0.931639",
            "0.7853982",
            "3.0",
            "1",
            "42");

    /// At the bottom of the recursion, the probe returns at once when `helpers` is 0; otherwise it runs every
    /// helper, then divides by zero. Both kinds of call recurse through the same frames, so the edge found by calls
    /// that skip the helpers is also the edge of the calls that run them.
    private static final String PROBE = MODULE_VARIABLES
            + "export fn probe(depth: i32, helpers: i32) -> i32 {\n"
            + "    if depth > 0 {\n"
            + "        return probe(depth - 1, helpers) + 1;\n"
            + "    }\n"
            + "    if helpers == 0 {\n"
            + "        return 0;\n"
            + "    }\n"
            + HELPERS.indent(4)
            + "    return 1 / depth;\n"
            + "}\n";

    private static final int SKIP_HELPERS = 0;
    private static final int RUN_HELPERS = 1;

    /// How many depths above the edge the calls that run the helpers start. The child JVM runs interpreted only
    /// (`-Xint`), so frames keep their size and the first of these calls overflows in the recursion: with the JIT,
    /// compilation would shrink the frames and deoptimisation grow them, moving the edge between the search and the
    /// calls that run the helpers.
    private static final int MARGIN = 16;

    private static final int MAXIMUM_DEPTH = 1 << 24;

    private OverflowProbe() {}

    public static void main(String[] arguments) {
        System.exit(run());
    }

    private static int run() {
        var printed = new ArrayList<String>();
        var vm = newVm(printed);
        var runtime = ApiAccess.factory().runtimeOf(vm);
        runtime.install(compile(runtime, "probe", PROBE));
        var probe = vm.function("probe", "probe", IntBinaryOperator.class);
        var outcome = overflowAtTheEdge(probe);
        if (outcome != SUCCESS) {
            return outcome;
        }
        printed.clear();
        var freshPrinted = new ArrayList<String>();
        var helpersWork = helpersWork(runtime, printed, "same")
                && helpersWork(ApiAccess.factory().runtimeOf(newVm(freshPrinted)), freshPrinted, "fresh");
        return helpersWork ? SUCCESS : HELPERS_BROKEN;
    }

    /// Returns a new VM that prints to `printed`, with the host function the helpers call.
    private static Vm newVm(List<String> printed) {
        var vm = Engine.create().newVm(printed::add);
        vm.defineFunction("helper.twice", IntUnaryOperator.class, value -> value * 2);
        return vm;
    }

    /// Finds the edge of the stack with calls that skip the helpers, then calls the probe with the helpers from just
    /// above the edge downward, one depth at a time, until a call completes. The calls above the edge overflow in
    /// the recursion; the first call whose recursion fits is the first to reach the helpers, so it runs them, and
    /// overflows in them, at the very edge of the stack, and each following call overflows one frame further into
    /// them, until one has room to run them all.
    private static int overflowAtTheEdge(IntBinaryOperator probe) {
        var edge = deepestCompletingDepth(probe);
        if (edge < 0) {
            return NO_OVERFLOW;
        }
        var depth = edge + MARGIN;
        var kind = trapKindAt(probe, depth, RUN_HELPERS);
        if (kind != TrapKind.CALL_DEPTH_EXCEEDED) {
            // The helpers ran before the edge was reached, so the probe proved nothing.
            return UNEXPECTED_OUTCOME;
        }
        while (kind == TrapKind.CALL_DEPTH_EXCEEDED && depth > 0) {
            depth--;
            kind = trapKindAt(probe, depth, RUN_HELPERS);
        }
        return kind == TrapKind.INTEGER_DIVISION_BY_ZERO ? SUCCESS : UNEXPECTED_OUTCOME;
    }

    /// Returns the deepest depth at which a call that skips the helpers completes, found by doubling the depth until
    /// a call overflows, then by binary search; or -1 if no call overflows.
    private static int deepestCompletingDepth(IntBinaryOperator probe) {
        var depth = 1;
        var kind = trapKindAt(probe, depth, SKIP_HELPERS);
        while (kind == null && depth < MAXIMUM_DEPTH) {
            depth *= 2;
            kind = trapKindAt(probe, depth, SKIP_HELPERS);
        }
        if (kind == null) {
            return -1;
        }
        var completed = depth / 2;
        var overflowed = depth;
        while (overflowed - completed > 1) {
            var middle = (completed + overflowed) >>> 1;
            if (trapKindAt(probe, middle, SKIP_HELPERS) == null) {
                completed = middle;
            } else {
                overflowed = middle;
            }
        }
        return completed;
    }

    /// Returns the kind of the trap a call at `depth` ends with, or `null` if it completes.
    private static @Nullable TrapKind trapKindAt(IntBinaryOperator probe, int depth, int helpers) {
        try {
            var _ = probe.applyAsInt(depth, helpers);
            return null;
        } catch (ScriptTrap trap) {
            return trap.kind();
        }
    }

    private static boolean helpersWork(VmRuntime runtime, List<String> printed, String moduleName) {
        runtime.install(compile(runtime, moduleName, MODULE_VARIABLES + HELPERS));
        try {
            runtime.install(compile(runtime, moduleName + "Trap", "print(1 / 0);"));
            return false;
        } catch (ScriptTrap trap) {
            return trap.kind() == TrapKind.INTEGER_DIVISION_BY_ZERO && printed.equals(HELPERS_OUTPUT);
        }
    }

    private static CompilationResult compile(VmRuntime runtime, String moduleName, String text) {
        return Compiler.compile(
                Source.of(moduleName + ".script", text),
                moduleName,
                runtime.globals().scope());
    }
}
