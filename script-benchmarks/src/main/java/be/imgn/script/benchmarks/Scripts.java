package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;

/// Loads the scripts of the benchmarks and exposes their exported functions as Java interfaces.
final class Scripts {

    private Scripts() {}

    /// Loads `text` as the module `moduleName` in a new VM, and returns its exported function `functionName` as an
    /// instance of `type`, a functional interface whose method has the function's signature.
    static <T> T exportedFunction(String moduleName, String text, String functionName, Class<T> type) {
        return loaded(Engine.create(), moduleName, text).function(moduleName, functionName, type);
    }

    /// Returns a new VM of `engine` in which `text` is loaded as the module `moduleName`.
    static Vm loaded(Engine engine, String moduleName, String text) {
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of(moduleName + ".script", text));
        return vm;
    }
}
