package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.LinkageProvider;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The class loader of one compiled script unit (`docs/design/05-03-class-loading.md` 5.3): it defines the unit's
/// classes and holds its linkage table.
///
/// It has no parent: it resolves only its own classes and the classes it was given (the compiler runtime's, and the
/// engine's declared classes and boundary types). Any other name fails to load, so a script class can never link
/// against an undeclared class even if the compiler emitted such a reference by mistake.
public final class ScriptClassLoader extends ClassLoader implements LinkageProvider {

    private final List<Object> linkageTable;
    private final Map<String, Class<?>> visibleClasses;
    private final @Nullable UnitPositions positions;
    private final Set<Class<? extends RuntimeException>> plainTrapMessages;

    /// Creates the loader of the unit compiled from module `moduleName`, named `script:<moduleName>`, which
    /// resolves `visibleClasses` by binary name: an immutable map, which the loaders of an engine share rather than
    /// copy. The unit's code stands at `positions`, `null` for a unit of no script source.
    public ScriptClassLoader(
            String moduleName,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            @Nullable UnitPositions positions) {
        this(moduleName, linkageTable, visibleClasses, positions, Set.of());
    }

    /// Creates the loader of the unit compiled from module `moduleName`, as
    /// [#ScriptClassLoader(String, List, Map, UnitPositions)] does, of an engine whose host names the exception
    /// types `plainTrapMessages`, whose traps read their message alone (`Engine.Builder.plainTrapMessages`).
    public ScriptClassLoader(
            String moduleName,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            @Nullable UnitPositions positions,
            Set<Class<? extends RuntimeException>> plainTrapMessages) {
        super(ScriptStacks.LOADER_NAME_PREFIX + moduleName, null);
        this.linkageTable = List.copyOf(linkageTable);
        this.visibleClasses = visibleClasses;
        this.positions = positions;
        this.plainTrapMessages = plainTrapMessages;
    }

    /// {@inheritDoc}
    ///
    /// During phase 3 of a restore or a reload, the cell of a variable whose initialiser has not run is refused
    /// ([PendingVariables]).
    @Override
    public Object linkageEntry(int index) {
        var entry = linkageTable.get(index);
        PendingVariables.checkResolution(this, entry);
        return entry;
    }

    /// Returns the unit's linkage table, an immutable list; for the checks of tests.
    public List<Object> linkageTable() {
        return linkageTable;
    }

    /// Returns the positions of the unit's code, which a trap's frames are resolved by (design 5.6), or `null`
    /// for a unit the runtime generates, which has no script source.
    public @Nullable UnitPositions positions() {
        return positions;
    }

    /// Returns the exception types whose traps read their message alone, of the unit's engine: the trap of an
    /// exception that a Java call of the unit's code threw reads its message alone if the exception is of one of
    /// them (design 5.6).
    public Set<Class<? extends RuntimeException>> plainTrapMessages() {
        return plainTrapMessages;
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
