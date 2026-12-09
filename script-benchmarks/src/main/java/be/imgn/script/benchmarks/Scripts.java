package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.Source;

/// Loads the scripts of the benchmarks and exposes their exported functions as Java interfaces.
final class Scripts {

    private Scripts() {}

    /// Loads `text` as the module `moduleName` in a new VM, and returns its exported function `functionName` as an
    /// instance of `type`, a functional interface whose method has the function's signature.
    static <T> T exportedFunction(String moduleName, String text, String functionName, Class<T> type) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of(moduleName + ".script", text));
        return vm.function(moduleName, functionName, type);
    }
}
