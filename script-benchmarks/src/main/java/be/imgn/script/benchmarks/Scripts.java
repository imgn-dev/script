package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.Source;
import be.imgn.script.Vm;

/// Loads the scripts of the benchmarks and exposes their exported functions as Java interfaces.
final class Scripts {

    /// The system property that makes every benchmark's engine metered (milestone 8 plan, refinement 10): a
    /// metered run passes `-jvmArgsAppend -Dscript.metered=true`, under the same benchmark names as an unmetered
    /// one.
    private static final String METERED_PROPERTY = "script.metered";

    private Scripts() {}

    /// Returns the builder of every engine of the benchmarks: metered if the system property `script.metered` is
    /// `true`, with every limit off, since a limited budget runs the same code as an unlimited one.
    static Engine.Builder builder() {
        return Engine.builder().metering(Boolean.getBoolean(METERED_PROPERTY)).limits(ResourceLimits.NONE);
    }

    /// Loads `text` as the module `moduleName` in a new VM, and returns its exported function `functionName` as an
    /// instance of `type`, a functional interface whose method has the function's signature.
    static <T> T exportedFunction(String moduleName, String text, String functionName, Class<T> type) {
        return loaded(builder().build(), moduleName, text).function(moduleName, functionName, type);
    }

    /// Returns a new VM of `engine` in which `text` is loaded as the module `moduleName`.
    static Vm loaded(Engine engine, String moduleName, String text) {
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of(moduleName + ".script", text));
        return vm;
    }
}
