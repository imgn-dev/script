package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.LinkageProvider;
import java.util.List;
import java.util.Map;

/// The class loader of one compiled script unit (DESIGN.md 5.3): it defines the unit's classes and holds its linkage
/// table.
///
/// It has no parent: it resolves only its own classes and the classes it was given (the compiler runtime's and, from
/// milestone 3, the engine's declared classes). Any other name fails to load, so a script class can never link against
/// an undeclared class even if the compiler emitted such a reference by mistake.
public final class ScriptClassLoader extends ClassLoader implements LinkageProvider {

    private final List<Object> linkageTable;
    private final Map<String, Class<?>> visibleClasses;

    /// Creates the loader of the unit compiled from module `moduleName`, named `script:<moduleName>`.
    public ScriptClassLoader(String moduleName, List<Object> linkageTable, Map<String, Class<?>> visibleClasses) {
        super(ScriptStacks.LOADER_NAME_PREFIX + moduleName, null);
        this.linkageTable = List.copyOf(linkageTable);
        this.visibleClasses = Map.copyOf(visibleClasses);
    }

    @Override
    public Object linkageEntry(int index) {
        return linkageTable.get(index);
    }

    /// Defines one of the unit's classes.
    public Class<?> define(String binaryName, byte[] classBytes) {
        return defineClass(binaryName, classBytes, 0, classBytes.length);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            var alreadyDefined = findLoadedClass(name);
            if (alreadyDefined != null) {
                return alreadyDefined;
            }
            var visibleClass = visibleClasses.get(name);
            if (visibleClass == null) {
                throw new ClassNotFoundException(name + " is not visible to script code");
            }
            return visibleClass;
        }
    }
}
