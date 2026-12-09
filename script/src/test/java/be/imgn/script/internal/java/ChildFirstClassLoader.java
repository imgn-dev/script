package be.imgn.script.internal.java;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/// A class loader that defines itself the classes whose names start with one of its prefixes, from the bytes its
/// parent finds, refuses those whose names start with one of its refused prefixes, and delegates the others to its
/// parent. So the tests get a second class of the same name, or a class without the annotations it was compiled
/// with. It never finds a `package-info` class, so that the packages it defines carry no annotations.
final class ChildFirstClassLoader extends ClassLoader {

    private static final String PACKAGE_INFO = "package-info";

    private final List<String> definedPrefixes;
    private final List<String> refusedPrefixes;

    ChildFirstClassLoader(String name, List<String> definedPrefixes, List<String> refusedPrefixes) {
        super(name, ChildFirstClassLoader.class.getClassLoader());
        this.definedPrefixes = List.copyOf(definedPrefixes);
        this.refusedPrefixes = List.copyOf(refusedPrefixes);
    }

    @Override
    protected Class<?> loadClass(String className, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(className)) {
            if (className.endsWith(PACKAGE_INFO) || startsWithAny(className, refusedPrefixes)) {
                throw new ClassNotFoundException(className);
            }
            if (!startsWithAny(className, definedPrefixes)) {
                return super.loadClass(className, resolve);
            }
            var loaded = findLoadedClass(className);
            return loaded == null ? defineFromParent(className) : loaded;
        }
    }

    private Class<?> defineFromParent(String className) throws ClassNotFoundException {
        var resource = className.replace('.', '/') + ".class";
        try (var input = getParent().getResourceAsStream(resource)) {
            if (input == null) {
                throw new ClassNotFoundException(className);
            }
            var bytes = input.readAllBytes();
            return defineClass(className, bytes, 0, bytes.length);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static boolean startsWithAny(String className, List<String> prefixes) {
        return prefixes.stream().anyMatch(className::startsWith);
    }
}
