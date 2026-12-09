package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VmServices;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.EngineState;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// Runs every support method generated code can reach, on every path, creates one trap of each kind, runs small
/// generated modules, and calls into script code as a host does (typed entry points, boxed calls, snippet handles and
/// evaluations), once per process before any script runs (design 4, milestone 2 design 10.2).
///
/// A [StackOverflowError] thrown while the JVM initialises a class leaves that class unusable for the rest of the
/// process. A script can recurse to near the end of the stack and then make the first call that initialises a class
/// (the JDK's float formatting, the trap classes, the method handles behind a dynamic constant...); after the warm-up,
/// every such class is already initialised and linked. Each support method added to [CompilerRuntime] must be called
/// here, which `RuntimeWarmUpTest` checks; `WarmUpCoverageTest` checks that calling them with extreme arguments, and
/// running generated code, afterwards initialises no class, so a path that needs a class of its own (such as the
/// large angles of `sin`) must be run here too.
///
/// It runs from the static initialiser of [WarmUp], before the first [VmRuntime] is created, and installs its modules
/// through a [VmRuntime] of its own, as a VM installs any module.
final class RuntimeWarmUp {

    /// The seed of the generator of [#warmUpRandom(List)].
    static final long RANDOM_SEED = 1;

    /// The draws of [#warmUpRandom(List)] over 2³¹ + 1 values: enough that, from [#RANDOM_SEED], several take
    /// the rejection loop of the bounded draw, which `DeterministicRandomTest` checks.
    static final int REDRAWING_DRAWS = 16;

    /// An angle large enough for `StrictMath`'s sine, cosine and tangent to reduce it with their large-argument path
    /// (`FdLibm.RemPio2` and `FdLibm.KernelRemPio2`), whose classes a small angle leaves uninitialised.
    private static final float LARGE_ANGLE = 0x1p30f;

    /// A module that prints, calls a function, reads and writes a module variable of each type and a global
    /// variable, calls host functions, draws from the random generator, and traps, for the paths only generated
    /// code reaches: the first execution of each `ldc` of a linkage entry (the VM's services and generator, a cell
    /// of each class, a global's cell) resolves a dynamic constant through `Linkage.entry`, which links method
    /// handles and spins `LambdaForm` classes; the first call of a host function links its `invokedynamic` through
    /// `Linkage.callSite`, and a call after the host function was redefined goes through its retargeted call site;
    /// installation creates the cells and the call site of the exported function; a variable's initialiser method
    /// runs; and a trap raised under script frames builds script stack frames.
    private static final String MODULE = """
            var calls = 0;
            var ratio = 0.5;
            var ready = false;
            var label = "warm";
            game.level += 1;
            fn inverse(n: i32) -> i32 {
                calls += 1;
                ratio = ratio * 2.0;
                ready = !ready;
                label = label + "ed";
                return 1 / n;
            }
            export fn identity(n: i32) -> i32 { return n; }
            print(inverse(1));
            print("${calls} ${ratio} ${ready} ${label} ${game.level}");
            print(warm.twice(2));
            warm.retarget();
            print(warm.twice(2));
            print(random.nextI32(6) + random.range(1, 6) + random.range(i32.min, i32.max));
            print(random.nextF32() + random.range(0.0, 1.0));
            print(inverse(0));
            """;

    /// A module whose host function throws: the adapter's exception path creates a `java exception` trap.
    private static final String THROWING_HOST_FUNCTION_MODULE = "warm.fail();";

    /// A module whose host function returns `null` for a `string`: the adapter creates a `java returned null` trap.
    private static final String NULL_RESULT_MODULE = "print(warm.nothing());";

    /// A module that installs, so that the host can call its exported function through a typed entry point and
    /// through a boxed call.
    private static final String ENTRIES_MODULE = "export fn identity(n: i32) -> i32 { return n; }";

    private static final String MODULE_NAME = "warmUp";

    /// The capacity of the warm-up's snippet caches: smaller than the number of snippets it evaluates, so that both
    /// caches evict as well as hit.
    private static final int SNIPPET_CACHE_CAPACITY = 4;

    /// The snippets of the warm-up's handles and evaluations, one of each result shape (plan amendment 25). Each uses
    /// the constant `warm.bonus`, so that redefining it makes each handle compile its snippet again.
    private static final String I32_SNIPPET = "warm.bonus + game.level";

    private static final String F32_SNIPPET = "f32(warm.bonus) * 0.5";
    private static final String BOOL_SNIPPET = "warm.bonus > 0";
    private static final String STRING_SNIPPET = "\"${warm.bonus}\"";
    private static final String VOID_SNIPPET = "game.level += warm.bonus;";

    private RuntimeWarmUp() {}

    /// Defines the globals the warm-up modules use in a runtime of its own, then compiles and installs each module;
    /// returns the innermost frame of each module's trap. Then runs the host's calls into script code: the exported
    /// function of a module, and snippets.
    private static List<ScriptStackFrame> runGeneratedCode(List<Object> results) {
        var runtime = new VmRuntime(new EngineState(SNIPPET_CACHE_CAPACITY), _ -> {});
        runtime.globals().defineVariable("game.level", BuiltinType.I32, false, 1);
        runtime.globals().defineConstant("warm.bonus", BuiltinType.I32, 1);
        runtime.globals().defineConstant("warm.unused", BuiltinType.I32, 1);
        defineHostFunction(runtime, "warm.twice", lookUp("twice", MethodType.methodType(int.class, int.class)));
        defineHostFunction(
                runtime,
                "warm.retarget",
                lookUp("retarget", MethodType.methodType(void.class, VmRuntime.class))
                        .bindTo(runtime));
        defineHostFunction(runtime, "warm.fail", lookUp("fail", MethodType.methodType(void.class)));
        defineHostFunction(runtime, "warm.nothing", lookUp("nothing", MethodType.methodType(String.class)));
        var frames = new ArrayList<ScriptStackFrame>();
        frames.add(installToTrap(runtime, MODULE_NAME, MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "Throwing", THROWING_HOST_FUNCTION_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "NullResult", NULL_RESULT_MODULE));
        warmUpHostCalls(runtime, results);
        warmUpSnippets(runtime, results);
        return frames;
    }

    /// Compiles and installs the module `text`, which must trap; returns the innermost frame of its trap.
    private static ScriptStackFrame installToTrap(VmRuntime runtime, String moduleName, String text) {
        try {
            runtime.install(compile(runtime, moduleName, text));
        } catch (ScriptTrap trap) {
            return trap.scriptStackTrace().getFirst();
        }
        throw new IllegalStateException("the warm-up module " + moduleName + " did not trap");
    }

    private static CompilationResult compile(VmRuntime runtime, String moduleName, String text) {
        var compiled = Compiler.compile(
                Source.of(moduleName + ".script", text),
                moduleName,
                runtime.globals().scope());
        if (compiled.hasErrors()) {
            throw new IllegalStateException("the warm-up module does not compile: " + compiled.diagnostics());
        }
        return compiled;
    }

    /// Calls an exported function through a typed entry point and through a boxed call, as a host function deep in
    /// a script's recursion may (design 5.3).
    private static void warmUpHostCalls(VmRuntime runtime, List<Object> results) {
        var moduleName = MODULE_NAME + "Entries";
        runtime.install(compile(runtime, moduleName, ENTRIES_MODULE));
        results.add(
                runtime.function(moduleName, "identity", IntUnaryOperator.class).applyAsInt(1));
        results.add(String.valueOf(runtime.call(moduleName, "identity", new Object[] {1})));
    }

    /// Calls a snippet handle of each result shape, and evaluates a snippet of each, through the proxies and the
    /// adapters a host's handles and evaluations use (plan amendment 25). Then invalidates the redefinition switch
    /// point with a redefinition no snippet uses, so that the next call of each handle relinks it to the same
    /// snippet, and redefines the constant every snippet uses, so that the next call compiles it again
    /// (design 6.4).
    private static void warmUpSnippets(VmRuntime runtime, List<Object> results) {
        var snippets = runtime.snippets();
        var handles = new SnippetHandles(
                snippets.handle(I32_SNIPPET, ExpectedResult.of(BuiltinType.I32), IntSupplier.class),
                snippets.handle(F32_SNIPPET, ExpectedResult.of(BuiltinType.F32), FloatSnippet.class),
                snippets.handle(BOOL_SNIPPET, ExpectedResult.of(BuiltinType.BOOL), BooleanSupplier.class),
                snippets.handle(STRING_SNIPPET, ExpectedResult.of(BuiltinType.STRING), StringSnippet.class),
                snippets.handle(VOID_SNIPPET, ExpectedResult.of(BuiltinType.UNIT), Runnable.class));
        handles.callEach(results);
        evaluateEach(snippets, results);
        runtime.globals().defineConstant("warm.unused", BuiltinType.I32, 2);
        handles.callEach(results);
        evaluateEach(snippets, results);
        runtime.globals().defineConstant("warm.bonus", BuiltinType.I32, 2);
        handles.callEach(results);
        evaluateEach(snippets, results);
    }

    /// Evaluates the snippet of each result shape twice: the second evaluation finds it in the VM's cache.
    private static void evaluateEach(VmSnippets snippets, List<Object> results) {
        for (var text : List.of(I32_SNIPPET, F32_SNIPPET, BOOL_SNIPPET, STRING_SNIPPET, VOID_SNIPPET)) {
            for (var evaluation = 0; evaluation < 2; evaluation++) {
                // A snippet without a value evaluates to null, which the results must not contain.
                results.add(String.valueOf(snippets.evaluate(text)));
            }
        }
    }

    private static void defineHostFunction(VmRuntime runtime, String path, MethodHandle implementation) {
        runtime.defineFunction(path, HostFunctions.signatureOf(path, implementation.type()), implementation);
    }

    private static MethodHandle lookUp(String methodName, MethodType type) {
        try {
            return MethodHandles.lookup().findStatic(RuntimeWarmUp.class, methodName, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("a warm-up host function is missing: " + methodName, exception);
        }
    }

    // The host functions below are package-private, not private, because only their method handles use them.

    /// The host function `warm.twice`, until [#retarget(VmRuntime)] redefines it as [#negated(int)].
    static int twice(int value) {
        return value * 2;
    }

    static int negated(int value) {
        return -value;
    }

    /// The host function `warm.retarget`: redefines `warm.twice` with the same signature, which retargets its call
    /// site while the module that calls it runs.
    static void retarget(VmRuntime runtime) {
        defineHostFunction(runtime, "warm.twice", lookUp("negated", MethodType.methodType(int.class, int.class)));
    }

    /// The host function `warm.fail`.
    static void fail() {
        throw new IllegalStateException("the warm-up's failing host function");
    }

    /// The host function `warm.nothing`.
    static @Nullable String nothing() {
        return null;
    }

    /// Calls the accessors of each cell class.
    private static void warmUpCells(List<Object> results) {
        var i32Cell = new I32Cell();
        i32Cell.set(1);
        results.add(i32Cell.get());
        var f32Cell = new F32Cell();
        f32Cell.set(1f / 2);
        results.add(f32Cell.get());
        var boolCell = new BoolCell();
        boolCell.set(true);
        results.add(boolCell.get());
        var stringCell = new StringCell();
        stringCell.set("a");
        results.add(stringCell.get());
    }

    /// Calls every method of the random generator on every path: seeding, bounded draws that take the rejection
    /// loop of Lemire's method, the full range of `i32`, and each trap.
    private static void warmUpRandom(List<Object> results) {
        var random = new DeterministicRandom(RANDOM_SEED);
        // A draw over 2³¹ + 1 values is drawn again with a probability of almost 1/2, so some of these redraw.
        for (var draw = 0; draw < REDRAWING_DRAWS; draw++) {
            results.add(random.rangeI32(-1, Integer.MAX_VALUE));
        }
        random.seed(RANDOM_SEED);
        results.add(random.nextI32(Integer.MAX_VALUE));
        results.add(random.nextF32());
        results.add(random.rangeI32(Integer.MIN_VALUE, Integer.MAX_VALUE));
        results.add(random.rangeF32(-1, 1));
        results.add(random.rangeF32(1, 1));
        try {
            results.add(random.nextI32(0));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(random.rangeI32(1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(random.rangeF32(Float.NaN, 1));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    private static void warmUpMath(List<Object> results, int i, float x) {
        results.add(DeterministicMath.abs(i));
        results.add(DeterministicMath.abs(x));
        results.add(DeterministicMath.min(i, i));
        results.add(DeterministicMath.min(x, x));
        results.add(DeterministicMath.max(i, i));
        results.add(DeterministicMath.max(x, x));
        results.add(DeterministicMath.clamp(i, i, i));
        results.add(DeterministicMath.clamp(x, x, x));
        results.add(DeterministicMath.sign(i));
        results.add(DeterministicMath.sign(x));
        results.add(DeterministicMath.floor(x));
        results.add(DeterministicMath.ceil(x));
        results.add(DeterministicMath.trunc(x));
        results.add(DeterministicMath.trunc(-x));
        results.add(DeterministicMath.round(x));
        results.add(DeterministicMath.round(Float.MAX_VALUE));
        results.add(DeterministicMath.sqrt(x));
        results.add(DeterministicMath.pow(x, x));
        results.add(DeterministicMath.exp(x));
        results.add(DeterministicMath.log(x));
        results.add(DeterministicMath.sin(x));
        results.add(DeterministicMath.cos(x));
        results.add(DeterministicMath.tan(x));
        results.add(DeterministicMath.sin(LARGE_ANGLE));
        results.add(DeterministicMath.cos(LARGE_ANGLE));
        results.add(DeterministicMath.tan(LARGE_ANGLE));
        results.add(DeterministicMath.asin(x));
        results.add(DeterministicMath.acos(x));
        results.add(DeterministicMath.atan(x));
        results.add(DeterministicMath.atan2(x, x));
        results.add(DeterministicMath.hypot(x, x));
        results.add(DeterministicMath.lerp(x, x, x));
    }

    static void run() {
        var results = new ArrayList<Object>();
        results.add(TextForms.of(1));
        results.add(TextForms.of(1f / 2));
        results.add(TextForms.of(true));
        results.add(Strings.concat("a", "b"));
        results.add("a".equals(results.getLast()));
        results.add("a".compareTo("b"));
        // Latin-1 and UTF-16 strings take different paths through the `String` methods.
        for (var receiver : List.of(" ab ", " \u00e9\u0101 ")) {
            results.add(receiver.length());
            results.add(receiver.startsWith(receiver));
            results.add(receiver.endsWith(receiver));
            results.add(receiver.compareTo("a\u0101"));
            results.add(receiver.equals("a\u0101"));
            results.add(Strings.substring(receiver, 1, 2));
            results.add(Strings.contains(receiver, "a\u0101"));
            results.add(Strings.trim(receiver));
            results.add(Strings.concat(receiver, "a\u0101"));
            results.add(Strings.interpolate(receiver, "a"));
            results.add(Strings.interpolate(receiver, "a", "\u0101"));
            results.add(Strings.interpolate(receiver, "a", "\u0101", receiver));
            results.add(Strings.interpolate(new String[] {receiver, "a", "\u0101", receiver, "b"}));
        }
        results.add(IntegerArithmetic.divide(2, 1));
        results.add(IntegerArithmetic.remainder(2, 1));
        results.add(DeterministicMath.isFinite(1f / 2));
        warmUpMath(results, results.size(), 1f / results.size());
        new VmServices(_ -> {}).print("");
        warmUpCells(results);
        warmUpRandom(results);
        results.add(runGeneratedCode(results));
        try {
            results.add(IntegerArithmetic.divide(1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.scriptStackTrace());
        }
        try {
            results.add(IntegerArithmetic.remainder(1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.moduleName());
        }
        try {
            results.add(Strings.substring("", 1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        results.add(CallDepth.trap(new StackOverflowError()).scriptStackTrace());
        if (results.contains(null)) {
            throw new IllegalStateException("the runtime warm-up failed");
        }
    }

    /// A snippet handle's interface with an `f32` result, which no JDK functional interface has. Public, as every
    /// interface of a handle must be.
    public interface FloatSnippet {
        float get();
    }

    /// A snippet handle's interface with a `string` result: `Supplier<String>` returns an `Object` once erased.
    public interface StringSnippet {
        String get();
    }

    /// A handle of each result shape.
    private record SnippetHandles(
            IntSupplier i32, FloatSnippet f32, BooleanSupplier bool, StringSnippet string, Runnable none) {

        void callEach(List<Object> results) {
            results.add(i32.getAsInt());
            results.add(f32.get());
            results.add(bool.getAsBoolean());
            results.add(string.get());
            none.run();
        }
    }
}
