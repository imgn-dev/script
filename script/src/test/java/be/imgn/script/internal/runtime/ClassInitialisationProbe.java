package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;

/// Runs in a JVM of its own, started by [WarmUpCoverageTest] with class initialisation logged: it runs the warm-up,
/// compiles and installs a module, initialises [Start], calls every support method with extreme arguments and runs
/// the module's generated code (prints, calls, traps, a stack overflow), then initialises [End]. A class initialised
/// between the two markers is one the warm-up missed, which a script could initialise first at the edge of the stack
/// (design 4).
public final class ClassInitialisationProbe {

    /// Mode 0 returns at once. It runs before [Start], so that the host's first call of the exported function, which
    /// links the handle and the proxy on the host's side, stays out of the check. Other modes run generated code.
    private static final String MODULE = """
            fn twice(n: i32) -> i32 { return n * 2; }
            fn forever(n: i32) -> i32 { return forever(n + 1) + 1; }
            export fn run(mode: i32) -> i32 {
                if mode == 0 { return 0; }
                print(twice(mode));
                print(0.5 * f32(mode));
                print(mode > 1);
                print("a${mode}b${0.25}c");
                print("abc".substring(1, 2));
                if mode == 2 { return 1 / (mode - 2); }
                if mode == 3 { print("abc".substring(mode, 1)); }
                if mode == 4 { return forever(mode); }
                return mode;
            }
            """;

    private static final int LAST_MODE = 4;

    private static final float[] FLOATS = {
        Float.NaN,
        Float.POSITIVE_INFINITY,
        Float.NEGATIVE_INFINITY,
        0f,
        -0f,
        Float.MIN_VALUE,
        Float.MIN_NORMAL,
        -Float.MIN_VALUE,
        0.5f,
        -1.5f,
        3f,
        1e8f,
        -1e8f,
        0x1p30f,
        Float.MAX_VALUE,
        -Float.MAX_VALUE
    };

    private static final int[] INTEGERS = {Integer.MIN_VALUE, -7, -1, 0, 1, 7, Integer.MAX_VALUE};

    private static final List<String> STRINGS = List.of("", " ", "a", " ab ", " éā ", "😀", "\u0000");

    private ClassInitialisationProbe() {}

    public static void main(String[] arguments) {
        var printed = new ArrayList<String>();
        var runtime = new VmRuntime(printed::add);
        runtime.install(Compiler.compile(Source.of("probe.script", MODULE), "probe"));
        var handle = runtime.exportedFunction("probe", "run", MethodType.methodType(int.class, int.class));
        var module = MethodHandleProxies.asInterfaceInstance(IntUnaryOperator.class, handle);
        var results = new ArrayList<Object>();
        results.add(module.applyAsInt(0));
        var _ = Start.mark();
        for (var mode = 1; mode <= LAST_MODE; mode++) {
            generatedCode(results, module, mode);
        }
        for (var x : FLOATS) {
            unaryFloats(results, x);
            for (var y : FLOATS) {
                binaryFloats(results, x, y);
            }
        }
        for (var i : INTEGERS) {
            for (var j : INTEGERS) {
                integers(results, i, j);
            }
        }
        for (var s : STRINGS) {
            for (var t : STRINGS) {
                strings(results, s, t);
            }
        }
        var _ = End.mark(results.size() + printed.size());
    }

    private static void generatedCode(List<Object> results, IntUnaryOperator module, int mode) {
        try {
            results.add(module.applyAsInt(mode));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
            results.add(trap.moduleName());
            results.add(trap.scriptStackTrace());
        }
    }

    private static void unaryFloats(List<Object> results, float x) {
        results.add(TextForms.of(x));
        results.add(DeterministicMath.isFinite(x));
        results.add(DeterministicMath.abs(x));
        results.add(DeterministicMath.sign(x));
        results.add(DeterministicMath.floor(x));
        results.add(DeterministicMath.ceil(x));
        results.add(DeterministicMath.trunc(x));
        results.add(DeterministicMath.round(x));
        results.add(DeterministicMath.sqrt(x));
        results.add(DeterministicMath.exp(x));
        results.add(DeterministicMath.log(x));
        results.add(DeterministicMath.sin(x));
        results.add(DeterministicMath.cos(x));
        results.add(DeterministicMath.tan(x));
        results.add(DeterministicMath.asin(x));
        results.add(DeterministicMath.acos(x));
        results.add(DeterministicMath.atan(x));
        results.add((int) x);
        results.add((float) (int) x);
    }

    private static void binaryFloats(List<Object> results, float x, float y) {
        results.add(DeterministicMath.min(x, y));
        results.add(DeterministicMath.max(x, y));
        results.add(DeterministicMath.clamp(x, y, y));
        results.add(DeterministicMath.clamp(x, -Math.abs(y), Math.abs(y)));
        results.add(DeterministicMath.pow(x, y));
        results.add(DeterministicMath.atan2(x, y));
        results.add(DeterministicMath.hypot(x, y));
        results.add(DeterministicMath.lerp(x, y, x));
        results.add(DeterministicMath.lerp(x, y, 0.5f));
    }

    private static void integers(List<Object> results, int i, int j) {
        results.add(TextForms.of(i));
        results.add(TextForms.of(i < j));
        results.add(DeterministicMath.abs(i));
        results.add(DeterministicMath.sign(i));
        results.add(DeterministicMath.min(i, j));
        results.add(DeterministicMath.max(i, j));
        results.add(DeterministicMath.clamp(i, Math.min(i, j), Math.max(i, j)));
        try {
            results.add(IntegerArithmetic.divide(i, j));
            results.add(IntegerArithmetic.remainder(i, j));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    private static void strings(List<Object> results, String s, String t) {
        results.add(s.length());
        results.add(s.equals(t));
        results.add(s.compareTo(t));
        results.add(s.startsWith(t));
        results.add(s.endsWith(t));
        results.add(Strings.contains(s, t));
        results.add(Strings.trim(s));
        results.add(Strings.concat(s, t));
        results.add(Strings.interpolate(s, t));
        results.add(Strings.interpolate(s, t, s));
        results.add(Strings.interpolate(s, t, s, t));
        results.add(Strings.interpolate(new String[] {s, t, s, t, s}));
        for (var start = -1; start <= s.length() + 1; start++) {
            try {
                results.add(Strings.substring(s, start, s.length()));
            } catch (ScriptTrap trap) {
                results.add(trap.kind());
            }
        }
    }

    /// Initialised when the calls with extreme arguments start.
    static final class Start {

        private static int marks;

        private Start() {}

        static int mark() {
            return ++marks;
        }
    }

    /// Initialised when they end.
    static final class End {

        private static int results;

        private End() {}

        static int mark(int count) {
            results += count;
            return results;
        }
    }
}
