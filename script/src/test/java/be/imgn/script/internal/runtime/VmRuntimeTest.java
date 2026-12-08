package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import java.lang.ref.WeakReference;
import org.junit.jupiter.api.Test;

class VmRuntimeTest {

    private static final int MAXIMUM_COLLECTION_ROUNDS = 50;

    @Test
    void aModulesClassesAreUnloadedWhenItsVmIsDropped() throws InterruptedException {
        var loaderReference = loadModuleAndForgetTheVm();

        for (var round = 0; round < MAXIMUM_COLLECTION_ROUNDS && loaderReference.get() != null; round++) {
            System.gc();
            Thread.sleep(10);
        }

        assertThat(loaderReference.get())
                .as("the module's class loader should be collected once nothing references its VM; if this fails, "
                        + "something outside the VM (a cache, a static field, a proxy) still holds a script class")
                .isNull();
    }

    private static WeakReference<ScriptClassLoader> loadModuleAndForgetTheVm() {
        var runtime = new VmRuntime(line -> {});
        runtime.install(Compiler.compile(Source.of("transient.script", "print(1 + 1);"), "transient"));
        var loader = runtime.unitLoaders().getFirst();
        assertThat(loader.getName()).isEqualTo("script:transient");
        return new WeakReference<>(loader);
    }
}
