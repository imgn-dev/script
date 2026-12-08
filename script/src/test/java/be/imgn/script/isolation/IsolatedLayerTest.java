package be.imgn.script.isolation;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import java.lang.module.ModuleFinder;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// Runs scripts with `be.imgn.script` defined in a fresh module layer, exactly as a modular host would see it.
///
/// Surefire runs the other tests with `--add-reads be.imgn.script=ALL-UNNAMED` and opens the packages that hold tests,
/// which would hide a missing read edge or a missing export to the script class loaders. Here the module comes
/// straight from the compiled classes, with none of those flags, so these tests fail if the engine does not set up its
/// own module access correctly. The API is called reflectively, since its classes in the fresh layer are not the ones
/// this test was compiled against.
class IsolatedLayerTest {

    @Test
    void printsThroughTheSinkInAFreshLayer() throws ReflectiveOperationException, URISyntaxException {
        var api = new IsolatedApi();
        var printed = new ArrayList<String>();

        api.load(printed, "isolated.script", "print(\"from a fresh layer\");\nprint(6 * 7);");

        assertThat(printed).containsExactly("from a fresh layer", "42");
    }

    @Test
    void trapsInAFreshLayer() throws ReflectiveOperationException, URISyntaxException {
        var api = new IsolatedApi();

        var failure = api.loadExpectingFailure("trapping.script", "print(1 / 0);");

        assertThat(failure.getClass().getName()).isEqualTo("be.imgn.script.ScriptTrap");
        assertThat(failure.getMessage()).isEqualTo("integer division by zero");
        // The script frames come from the loader names, which must also work in a fresh layer.
        assertThat(failure.getClass().getMethod("moduleName").invoke(failure)).isEqualTo("trapping");
        assertThat(failure.getClass()
                        .getMethod("scriptStackTrace")
                        .invoke(failure)
                        .toString())
                .isEqualTo("[<module initialiser> (trapping.script:1)]");
        // The script frames come from the loader names, which must also work in a fresh layer.
        assertThat(failure.getClass().getMethod("moduleName").invoke(failure)).isEqualTo("trapping");
        assertThat(failure.getClass()
                        .getMethod("scriptStackTrace")
                        .invoke(failure)
                        .toString())
                .isEqualTo("[<module initialiser> (trapping.script:1)]");
    }

    /// The public API of a `be.imgn.script` module defined in its own layer.
    private static final class IsolatedApi {

        private final ClassLoader layerLoader;
        private final Class<?> engineClass;
        private final Class<?> sourceClass;
        private final Class<?> printSinkClass;

        IsolatedApi() throws ReflectiveOperationException, URISyntaxException {
            var compiledClasses = Path.of(Engine.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
            var bootLayer = ModuleLayer.boot();
            var configuration = bootLayer
                    .configuration()
                    .resolve(ModuleFinder.of(compiledClasses), ModuleFinder.of(), Set.of("be.imgn.script"));
            var layer = bootLayer.defineModulesWithOneLoader(configuration, ClassLoader.getPlatformClassLoader());
            this.layerLoader = layer.findLoader("be.imgn.script");
            this.engineClass = layerLoader.loadClass("be.imgn.script.Engine");
            this.sourceClass = layerLoader.loadClass("be.imgn.script.Source");
            this.printSinkClass = layerLoader.loadClass("be.imgn.script.PrintSink");
            assertThat(engineClass).isNotSameAs(Engine.class);
        }

        void load(List<String> printed, String sourceName, String text)
                throws ReflectiveOperationException, URISyntaxException {
            var sink =
                    Proxy.newProxyInstance(layerLoader, new Class<?>[] {printSinkClass}, (proxy, method, arguments) -> {
                        if (method.getName().equals("printLine") && arguments != null) {
                            printed.add((String) arguments[0]);
                        }
                        return null;
                    });
            var engine = engineClass.getMethod("create").invoke(null);
            var vm = engineClass.getMethod("newVm", printSinkClass).invoke(engine, sink);
            var source = sourceClass.getMethod("of", String.class, String.class).invoke(null, sourceName, text);
            vm.getClass().getMethod("load", sourceClass).invoke(vm, source);
        }

        Throwable loadExpectingFailure(String sourceName, String text)
                throws ReflectiveOperationException, URISyntaxException {
            try {
                load(new ArrayList<>(), sourceName, text);
            } catch (InvocationTargetException exception) {
                return requireNonNull(exception.getCause(), "the failure has no cause");
            }
            throw new AssertionError("loading " + sourceName + " should have failed");
        }
    }
}
