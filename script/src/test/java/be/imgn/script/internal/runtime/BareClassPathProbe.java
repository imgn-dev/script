package be.imgn.script.internal.runtime;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import java.util.ArrayList;
import java.util.List;

/// Runs in a JVM of its own, started by [WarmUpCoverageTest] on a class path of the build's classes only: without
/// JSpecify, which the library requires statically only, so that annotations read by reflection are missing. It
/// creates a VM, whose runtime runs the warm-up first, and runs a module; it fails with an exception if either fails.
public final class BareClassPathProbe {

    private BareClassPathProbe() {}

    public static void main(String[] arguments) {
        var printed = new ArrayList<String>();
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of("bare.script", "print(1 + 1);"));
        if (!printed.equals(List.of("2"))) {
            throw new IllegalStateException("the module printed " + printed);
        }
    }
}
