package be.imgn.script.isolation;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ModuleAttribute;
import java.lang.classfile.attribute.ModulePackagesAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.constant.ModuleDesc;
import java.lang.constant.PackageDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.module.ModuleFinder;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs scripts with `be.imgn.script` defined in a fresh module layer, exactly as a modular host would see it.
///
/// Surefire runs the other tests with `--add-reads be.imgn.script=ALL-UNNAMED` and opens the packages that hold tests,
/// which would hide a missing read edge or a missing export to the script class loaders. Here the module comes
/// straight from the compiled classes, with none of those flags, so these tests fail if the engine does not set up its
/// own module access correctly. The API is called reflectively, since its classes in the fresh layer are not the ones
/// this test was compiled against.
///
/// The host interfaces are the JDK's, which `java.base` exports (milestone 2 plan, amendment 28); only the rejection of
/// an interface in a package its module does not export needs a module of its own, generated in a temporary
/// directory.
class IsolatedLayerTest {

    /// The module of the generated host interface.
    private static final String HOSTS_MODULE = "isolated.hosts";

    /// The package of the generated host interface, which its module does not export.
    private static final String HIDDEN_PACKAGE = HOSTS_MODULE + ".internal";

    private static final String HIDDEN_INTERFACE = HIDDEN_PACKAGE + ".Hidden";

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

    /// Globals, host functions in both forms, `random`, typed entry points, snippet handles and `evaluate`, each of
    /// which reaches classes, cells, call sites or proxies the script class loaders and the engine must be able to
    /// access in a layer of their own.
    @Test
    void runsGlobalsHostFunctionsRandomAndSnippetsInAFreshLayer()
            throws ReflectiveOperationException, URISyntaxException {
        var api = new IsolatedApi();
        var printed = new ArrayList<String>();
        var vm = api.newVm(printed);
        api.invoke(
                vm,
                "defineVariable",
                List.of(String.class, api.scriptTypeClass, Object.class),
                "game.level",
                api.i32(),
                3);
        api.invoke(vm, "defineFunction", List.of(String.class, MethodHandle.class), "dice.add", addExact());
        IntBinaryOperator times = Math::multiplyExact;
        api.invoke(
                vm,
                "defineFunction",
                List.of(String.class, Class.class, Object.class),
                "dice.times",
                IntBinaryOperator.class,
                times);

        api.invoke(vm, "load", List.of(api.sourceClass), api.source("game.script", """
                export fn score(a: i32, b: i32) -> i32 { return dice.add(a, b) * game.level; }
                game.level += 1;
                print(random.range(1, 6) >= 1);
                print(dice.times(game.level, 10));
                """));
        var score = (IntBinaryOperator) api.invoke(
                vm,
                "function",
                List.of(String.class, String.class, Class.class),
                "game",
                "score",
                IntBinaryOperator.class);
        var levelIsFour = (BooleanSupplier)
                api.invoke(vm, "snippet", List.of(String.class, Class.class), "game.level == 4", BooleanSupplier.class);
        var levelUp = (Runnable)
                api.invoke(vm, "snippet", List.of(String.class, Class.class), "game.level += 1;", Runnable.class);

        assertThat(printed).containsExactly("true", "40");
        assertThat(score.applyAsInt(2, 3)).isEqualTo(20);
        assertThat(levelIsFour.getAsBoolean()).isTrue();
        levelUp.run();
        assertThat(levelIsFour.getAsBoolean()).isFalse();
        assertThat(api.invoke(vm, "evaluate", List.of(String.class), "dice.add(game.level, 1)"))
                .isEqualTo(6);
    }

    @Test
    void rejectsAnInterfaceInAPackageItsModuleDoesNotExport(@TempDir Path hostsModule)
            throws ReflectiveOperationException, URISyntaxException, IOException {
        writeHostsModule(hostsModule);
        var api = new IsolatedApi(hostsModule);
        var hidden = api.loadClass(HOSTS_MODULE, HIDDEN_INTERFACE);
        var vm = api.newVm(new ArrayList<>());

        var failure = api.invokeExpectingFailure(vm, "snippet", List.of(String.class, Class.class), "1", hidden);

        assertThat(failure)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use isolated.hosts.internal.Hidden as a host interface: its module isolated.hosts "
                        + "does not export its package isolated.hosts.internal to everyone");
    }

    private static MethodHandle addExact() throws ReflectiveOperationException {
        return MethodHandles.lookup()
                .findStatic(Math.class, "addExact", MethodType.methodType(int.class, int.class, int.class));
    }

    /// Writes an exploded module `isolated.hosts` to `directory`: a public interface `Hidden`, with one abstract
    /// method `int value()`, in a package the module does not export.
    private static void writeHostsModule(Path directory) throws IOException {
        var classFile = ClassFile.of();
        var moduleInfo = classFile.buildModule(
                ModuleAttribute.of(
                        ModuleDesc.of(HOSTS_MODULE),
                        module -> module.requires(ModuleDesc.of("java.base"), ClassFile.ACC_MANDATED, null)),
                module -> module.with(ModulePackagesAttribute.ofNames(PackageDesc.of(HIDDEN_PACKAGE))));
        Files.write(directory.resolve("module-info.class"), moduleInfo);
        var hidden = classFile.build(
                ClassDesc.of(HIDDEN_INTERFACE),
                type -> type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)
                        .withSuperclass(ConstantDescs.CD_Object)
                        .withMethod(
                                "value",
                                MethodTypeDesc.of(ConstantDescs.CD_int),
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT,
                                _ -> {}));
        var packageDirectory = directory.resolve(HIDDEN_PACKAGE.replace('.', '/'));
        Files.createDirectories(packageDirectory);
        Files.write(packageDirectory.resolve("Hidden.class"), hidden);
    }

    /// The public API of a `be.imgn.script` module defined in its own layer, with the modules of `extraModules`.
    private static final class IsolatedApi {

        private final ModuleLayer layer;
        private final ClassLoader layerLoader;
        private final Class<?> engineClass;
        private final Class<?> sourceClass;
        private final Class<?> printSinkClass;
        private final Class<?> scriptTypeClass;

        IsolatedApi(Path... extraModules) throws ReflectiveOperationException, URISyntaxException {
            var compiledClasses = Path.of(Engine.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
            var modulePath = new ArrayList<Path>();
            modulePath.add(compiledClasses);
            modulePath.addAll(List.of(extraModules));
            var roots = new ArrayList<String>();
            roots.add("be.imgn.script");
            if (extraModules.length > 0) {
                roots.add(HOSTS_MODULE);
            }
            var bootLayer = ModuleLayer.boot();
            var configuration = bootLayer
                    .configuration()
                    .resolve(ModuleFinder.of(modulePath.toArray(Path[]::new)), ModuleFinder.of(), Set.copyOf(roots));
            this.layer = bootLayer.defineModulesWithOneLoader(configuration, ClassLoader.getPlatformClassLoader());
            this.layerLoader = layer.findLoader("be.imgn.script");
            this.engineClass = layerLoader.loadClass("be.imgn.script.Engine");
            this.sourceClass = layerLoader.loadClass("be.imgn.script.Source");
            this.printSinkClass = layerLoader.loadClass("be.imgn.script.PrintSink");
            this.scriptTypeClass = layerLoader.loadClass("be.imgn.script.ScriptType");
            assertThat(engineClass).isNotSameAs(Engine.class);
        }

        Class<?> loadClass(String moduleName, String className) throws ClassNotFoundException {
            return layer.findLoader(moduleName).loadClass(className);
        }

        /// Returns a VM of a new engine, whose print sink adds each line to `printed`.
        Object newVm(List<String> printed) throws ReflectiveOperationException {
            var sink =
                    Proxy.newProxyInstance(layerLoader, new Class<?>[] {printSinkClass}, (proxy, method, arguments) -> {
                        if (method.getName().equals("printLine") && arguments != null) {
                            printed.add((String) arguments[0]);
                        }
                        return null;
                    });
            var engine = engineClass.getMethod("create").invoke(null);
            return engineClass.getMethod("newVm", printSinkClass).invoke(engine, sink);
        }

        Object source(String sourceName, String text) throws ReflectiveOperationException {
            return sourceClass.getMethod("of", String.class, String.class).invoke(null, sourceName, text);
        }

        Object i32() throws ReflectiveOperationException {
            return scriptTypeClass.getField("I32").get(null);
        }

        /// Calls the public method `methodName` of `target`, of parameter types `parameterTypes`, with `arguments`;
        /// returns its result.
        Object invoke(Object target, String methodName, List<Class<?>> parameterTypes, Object... arguments)
                throws ReflectiveOperationException {
            return target.getClass()
                    .getMethod(methodName, parameterTypes.toArray(Class<?>[]::new))
                    .invoke(target, arguments);
        }

        /// Calls the public method `methodName` of `target`, which must throw; returns what it throws.
        Throwable invokeExpectingFailure(
                Object target, String methodName, List<Class<?>> parameterTypes, Object... arguments)
                throws ReflectiveOperationException {
            try {
                invoke(target, methodName, parameterTypes, arguments);
            } catch (InvocationTargetException exception) {
                return requireNonNull(exception.getCause(), "the failure has no cause");
            }
            throw new AssertionError(methodName + " should have failed");
        }

        void load(List<String> printed, String sourceName, String text) throws ReflectiveOperationException {
            invoke(newVm(printed), "load", List.of(sourceClass), source(sourceName, text));
        }

        Throwable loadExpectingFailure(String sourceName, String text) throws ReflectiveOperationException {
            return invokeExpectingFailure(
                    newVm(new ArrayList<>()), "load", List.of(sourceClass), source(sourceName, text));
        }
    }
}
