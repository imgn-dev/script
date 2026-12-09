package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VmServices;
import java.util.ArrayList;
import java.util.List;

/// Runs every support method generated code can reach, on every path, creates one trap of each kind, and runs a small
/// generated module, once per process before any script runs (design 4).
///
/// A [StackOverflowError] thrown while the JVM initialises a class leaves that class unusable for the rest of the
/// process. A script can recurse to near the end of the stack and then make the first call that initialises a class
/// (the JDK's float formatting, the trap classes, the method handles behind a dynamic constant...); after the warm-up,
/// every such class is already initialised and linked. Each support method added to [CompilerRuntime] must be called
/// here, which `RuntimeWarmUpTest` checks; `WarmUpCoverageTest` checks that calling them with extreme arguments, and
/// running generated code, afterwards initialises no class, so a path that needs a class of its own (such as the
/// large angles of `sin`) must be run here too.
///
/// It runs from the static initialiser of [VmRuntime], so it installs its module through [ModuleInstaller] directly,
/// never through a [VmRuntime].
final class RuntimeWarmUp {

    /// An angle large enough for `StrictMath`'s sine, cosine and tangent to reduce it with their large-argument path
    /// (`FdLibm.RemPio2` and `FdLibm.KernelRemPio2`), whose classes a small angle leaves uninitialised.
    private static final float LARGE_ANGLE = 0x1p30f;

    /// A module that prints, calls a function and traps in it, for the paths only generated code reaches: the first
    /// execution of each `ldc` of the VM's services resolves a dynamic constant through `Linkage.entry`, which
    /// links method handles and spins `LambdaForm` classes; and a trap raised under script frames builds script
    /// stack frames.
    private static final String MODULE = """
            fn inverse(n: i32) -> i32 { return 1 / n; }
            print(inverse(1));
            print(inverse(0));
            """;

    private static final String MODULE_NAME = "warmUp";

    private RuntimeWarmUp() {}

    /// Compiles [#MODULE] and runs it in a unit of its own, as a VM installs a module; returns the innermost frame of
    /// its trap.
    private static ScriptStackFrame runGeneratedCode() {
        var compiled = Compiler.compile(Source.of(MODULE_NAME + ".script", MODULE), MODULE_NAME);
        if (compiled.hasErrors()) {
            throw new IllegalStateException("the warm-up module does not compile: " + compiled.diagnostics());
        }
        var loader = ModuleInstaller.defineUnit(compiled, List.of(new VmServices(_ -> {})));
        try {
            ModuleInstaller.runInitializer(loader, MODULE_NAME);
        } catch (ScriptTrap trap) {
            return trap.scriptStackTrace().getFirst();
        }
        throw new IllegalStateException("the warm-up module did not trap");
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
        results.add(runGeneratedCode());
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
}
