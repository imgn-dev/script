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
import java.lang.invoke.MethodHandleProxies;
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
import java.util.function.IntSupplier;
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
/// The host interfaces are the JDK's, which `java.base` exports (milestone 2 plan, amendment 28); only declared classes
/// and the rejection of a host interface or a class in a package its module does not export need a module of their
/// own, generated in a temporary directory.
class IsolatedLayerTest {

    /// The end of the message that refuses a type when the engine builder has no lookup (design 5.15).
    private static final String NO_LOOKUP =
            ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)";

    /// The module of the generated host interface.
    private static final String HOSTS_MODULE = "isolated.hosts";

    /// The package of the generated host interface and of a class, which its module does not export.
    private static final String HIDDEN_PACKAGE = HOSTS_MODULE + ".internal";

    private static final String HIDDEN_INTERFACE = HIDDEN_PACKAGE + ".Hidden";

    /// A public class in the package its module does not export.
    private static final String HIDDEN_CLASS = HIDDEN_PACKAGE + ".Secret";

    /// The package of a class scripts can use, which its module exports.
    private static final String API_PACKAGE = HOSTS_MODULE + ".api";

    /// A public class with a public constructor, in the exported package.
    private static final String TOKEN_CLASS = API_PACKAGE + ".Token";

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
                .isEqualTo("[<module initialiser> (trapping.script:1:9)]");
        // The script frames come from the loader names, which must also work in a fresh layer.
        assertThat(failure.getClass().getMethod("moduleName").invoke(failure)).isEqualTo("trapping");
        assertThat(failure.getClass()
                        .getMethod("scriptStackTrace")
                        .invoke(failure)
                        .toString())
                .isEqualTo("[<module initialiser> (trapping.script:1:9)]");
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
                        + "does not export its package isolated.hosts.internal to everyone" + NO_LOOKUP);
    }

    /// A class of a named module in a fresh layer can be declared when its package is exported (milestone 3 design
    /// 8.2): scripts take, pass and return its objects through a global variable, a host function and an exported
    /// function, and the script class loaders resolve it in the layer.
    @Test
    void declaresAClassOfAnExportedPackageAndRunsAScriptUsingIt(@TempDir Path hostsModule)
            throws ReflectiveOperationException, URISyntaxException, IOException {
        writeHostsModule(hostsModule);
        var api = new IsolatedApi(hostsModule);
        var tokenClass = api.loadClass(HOSTS_MODULE, TOKEN_CLASS);
        var printed = new ArrayList<String>();
        var vm = api.newVm(api.newEngine(tokenClass), printed);
        var token = tokenClass.getConstructor().newInstance();
        api.invoke(
                vm,
                "defineReadOnlyVariable",
                List.of(String.class, api.scriptTypeClass, Object.class),
                "token",
                api.typeOf(tokenClass),
                token);
        api.invoke(
                vm,
                "defineFunction",
                List.of(String.class, MethodHandle.class),
                "same",
                MethodHandles.identity(tokenClass));

        api.invoke(vm, "load", List.of(api.sourceClass), api.source("tokens.script", """
                export fn echo(other: Token) -> Token { return same(other); }
                print(same(token) == token);
                """));
        var echoed = api.invoke(
                vm, "call", List.of(String.class, String.class, Object[].class), "tokens", "echo", new Object[] {token
                });

        assertThat(printed).containsExactly("true");
        assertThat(echoed).isSameAs(token);
    }

    /// A class whose package its module does not export cannot be declared: script classes could not access it.
    @Test
    void rejectsAClassOfAPackageItsModuleDoesNotExport(@TempDir Path hostsModule)
            throws ReflectiveOperationException, URISyntaxException, IOException {
        writeHostsModule(hostsModule);
        var api = new IsolatedApi(hostsModule);
        var secretClass = api.loadClass(HOSTS_MODULE, HIDDEN_CLASS);

        var failure = api.newEngineExpectingFailure(secretClass);

        assertThat(failure)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare isolated.hosts.internal.Secret: its module isolated.hosts does not export "
                        + "its package isolated.hosts.internal to the unnamed modules of script class loaders"
                        + NO_LOOKUP);
    }

    /// A class and a host interface whose package their module does not export are opened through a lookup of
    /// that package (design 5.15): scripts construct the class and return it to the host through its handles, and
    /// a snippet is called through the interface, the module's exports unchanged.
    @Test
    void opensAClassAndAnInterfaceOfAPackageItsModuleDoesNotExportThroughALookup(@TempDir Path hostsModule)
            throws ReflectiveOperationException, URISyntaxException, IOException {
        writeHostsModule(hostsModule);
        var api = new IsolatedApi(hostsModule);
        var secretClass = api.loadClass(HOSTS_MODULE, HIDDEN_CLASS);
        // The lookup of Secret, which Token passes on from the exported package: a host would take
        // MethodHandles.lookup() in its own code.
        var tokenClass = api.loadClass(HOSTS_MODULE, TOKEN_CLASS);
        var lookup = (MethodHandles.Lookup) tokenClass.getMethod("lookup").invoke(null);
        var builder = api.engineClass.getMethod("builder").invoke(null);
        api.invoke(builder, "lookup", List.of(MethodHandles.Lookup.class), lookup);
        api.invoke(builder, "declareClass", List.of(Class.class), secretClass);
        var vm = api.newVm(api.invoke(builder, "build", List.of()), new ArrayList<>());

        api.invoke(vm, "load", List.of(api.sourceClass), api.source("secrets.script", """
                export fn make() -> Secret { return new Secret(); }
                """));
        var made = api.invoke(
                vm, "call", List.of(String.class, String.class, Object[].class), "secrets", "make", new Object[0]);
        var hidden = api.loadClass(HOSTS_MODULE, HIDDEN_INTERFACE);
        var snippet = api.invoke(vm, "snippet", List.of(String.class, Class.class), "41 + 1", hidden);
        var value = MethodHandleProxies.asInterfaceInstance(
                        IntSupplier.class,
                        lookup.findVirtual(hidden, "value", MethodType.methodType(int.class))
                                .bindTo(snippet))
                .getAsInt();

        assertThat(made).isInstanceOf(secretClass);
        assertThat(value).isEqualTo(42);
        assertThat(secretClass.getModule().isExported(HIDDEN_PACKAGE)).isFalse();
    }

    private static MethodHandle addExact() throws ReflectiveOperationException {
        return MethodHandles.lookup()
                .findStatic(Math.class, "addExact", MethodType.methodType(int.class, int.class, int.class));
    }

    /// Writes an exploded module `isolated.hosts` to `directory`: a public interface `Hidden`, with one abstract
    /// method `int value()`, and a public class `Secret`, in a package the module does not export; and a public
    /// class `Token`, with a public constructor, in a package it exports. Each class has a public static method
    /// `lookup()`: `Secret`'s returns its own lookup, and `Token`'s passes it on.
    private static void writeHostsModule(Path directory) throws IOException {
        var classFile = ClassFile.of();
        var moduleInfo = classFile.buildModule(
                ModuleAttribute.of(
                        ModuleDesc.of(HOSTS_MODULE),
                        module -> module.requires(ModuleDesc.of("java.base"), ClassFile.ACC_MANDATED, null)
                                .exports(PackageDesc.of(API_PACKAGE), 0)),
                module -> module.with(
                        ModulePackagesAttribute.ofNames(PackageDesc.of(HIDDEN_PACKAGE), PackageDesc.of(API_PACKAGE))));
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
        writeClass(directory, HIDDEN_CLASS, publicClass(classFile, HIDDEN_CLASS, ConstantDescs.CD_MethodHandles));
        writeClass(directory, TOKEN_CLASS, publicClass(classFile, TOKEN_CLASS, ClassDesc.of(HIDDEN_CLASS)));
    }

    /// Returns a public final class `name` with a public constructor without parameters, and a public static method
    /// `lookup()` that returns `lookupOwner.lookup()`: for `MethodHandles`, the class's own lookup.
    private static byte[] publicClass(ClassFile classFile, String name, ClassDesc lookupOwner) {
        var lookupType = MethodTypeDesc.of(ConstantDescs.CD_MethodHandles_Lookup);
        return classFile.build(ClassDesc.of(name), type -> {
            type.withMethodBody(
                    "lookup",
                    lookupType,
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> code.invokestatic(lookupOwner, "lookup", lookupType).areturn());
            type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                    .withSuperclass(ConstantDescs.CD_Object)
                    .withMethodBody(
                            ConstantDescs.INIT_NAME,
                            ConstantDescs.MTD_void,
                            ClassFile.ACC_PUBLIC,
                            code -> code.aload(0)
                                    .invokespecial(
                                            ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                                    .return_());
        });
    }

    private static void writeClass(Path directory, String className, byte[] bytes) throws IOException {
        var file = directory.resolve(className.replace('.', '/') + ".class");
        Files.createDirectories(requireNonNull(file.getParent(), "a class file has a parent directory"));
        Files.write(file, bytes);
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
            return newVm(engineClass.getMethod("create").invoke(null), printed);
        }

        /// Returns a VM of `engine`, whose print sink adds each line to `printed`.
        Object newVm(Object engine, List<String> printed) throws ReflectiveOperationException {
            var sink =
                    Proxy.newProxyInstance(layerLoader, new Class<?>[] {printSinkClass}, (proxy, method, arguments) -> {
                        if (method.getName().equals("printLine") && arguments != null) {
                            printed.add((String) arguments[0]);
                        }
                        return null;
                    });
            return engineClass.getMethod("newVm", printSinkClass).invoke(engine, sink);
        }

        /// Returns a new engine that declares `declaredClasses`.
        Object newEngine(Class<?>... declaredClasses) throws ReflectiveOperationException {
            var builder = engineClass.getMethod("builder").invoke(null);
            for (var declaredClass : declaredClasses) {
                invoke(builder, "declareClass", List.of(Class.class), declaredClass);
            }
            return invoke(builder, "build", List.of());
        }

        /// Returns what building an engine that declares `declaredClasses` throws.
        Throwable newEngineExpectingFailure(Class<?>... declaredClasses) throws ReflectiveOperationException {
            try {
                newEngine(declaredClasses);
            } catch (InvocationTargetException exception) {
                return requireNonNull(exception.getCause(), "the failure has no cause");
            }
            throw new AssertionError("declaring the classes should have failed");
        }

        Object source(String sourceName, String text) throws ReflectiveOperationException {
            return sourceClass.getMethod("of", String.class, String.class).invoke(null, sourceName, text);
        }

        Object i32() throws ReflectiveOperationException {
            return scriptTypeClass.getField("I32").get(null);
        }

        /// Returns the script type of the class `type`.
        Object typeOf(Class<?> type) throws ReflectiveOperationException {
            return scriptTypeClass.getMethod("of", Class.class).invoke(null, type);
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
