package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.LinkageProvider;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The class loader of one compiled script unit (`docs/design/05-03-class-loading.md` 5.3): it defines the unit's
/// classes and holds its linkage table.
///
/// It has no parent: it resolves only its own classes and the classes it was given (the compiler runtime's, and the
/// engine's declared classes and boundary types). Any other name fails to load, so a script class can never link
/// against an undeclared class even if the compiler emitted such a reference by mistake.
///
/// It links the unit's code ahead of its first run ([#link()], `docs/design/05-20-allocation-and-preparation.md`
/// 5.20.4), and keeps for that the call sites of its own that the unit's call instructions link to.
public final class ScriptClassLoader extends ClassLoader implements LinkageProvider {

    private final List<Object> linkageTable;
    private final Map<String, Class<?>> visibleClasses;
    private final @Nullable UnitPositions positions;
    private final TrapSettings trapSettings;

    /// The unit's classes, until the unit is linked, and the bytes of each.
    private final List<Class<?>> unlinkedClasses = new ArrayList<>();

    private final List<byte[]> unlinkedClassBytes = new ArrayList<>();

    /// The call sites of the unit's own ([#ownCallSite(MethodHandle)]), and their targets.
    private final List<OwnCallSite> ownCallSites = new ArrayList<>();

    /// Whether [#link()] runs, during which a new call site of the unit's own starts with an empty target.
    private boolean linking;

    /// Creates the loader of the unit compiled from module `moduleName`, named `script:<moduleName>`, which
    /// resolves `visibleClasses` by binary name: an immutable map, which the loaders of an engine share rather than
    /// copy. The unit's code stands at `positions`, `null` for a unit of no script source.
    public ScriptClassLoader(
            String moduleName,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            @Nullable UnitPositions positions) {
        this(moduleName, linkageTable, visibleClasses, positions, TrapSettings.DEFAULT);
    }

    /// Creates the loader of the unit compiled from module `moduleName`, as
    /// [#ScriptClassLoader(String, List, Map, UnitPositions)] does, of an engine whose traps are made as
    /// `trapSettings` says.
    public ScriptClassLoader(
            String moduleName,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            @Nullable UnitPositions positions,
            TrapSettings trapSettings) {
        super(ScriptStacks.LOADER_NAME_PREFIX + moduleName, null);
        this.linkageTable = List.copyOf(linkageTable);
        this.visibleClasses = visibleClasses;
        this.positions = positions;
        this.trapSettings = trapSettings;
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

    /// {@inheritDoc}
    ///
    /// While [#link()] runs, the call site's target is an empty handle until it returns.
    @Override
    public CallSite ownCallSite(MethodHandle target) {
        synchronized (ownCallSites) {
            var callSite = new MutableCallSite(linking ? MethodHandles.empty(target.type()) : target);
            ownCallSites.add(new OwnCallSite(callSite, target));
            return callSite;
        }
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

    /// Returns how the unit's engine makes traps: the trap of an exception that a Java call of the unit's code
    /// threw reads its message alone if the exception is of one of the plain types, and a trap the unit's code
    /// raises has no Java stack trace if they are light (design 5.6).
    public TrapSettings trapSettings() {
        return trapSettings;
    }

    /// Defines one of the unit's classes.
    public Class<?> define(String binaryName, byte[] classBytes) {
        var defined = defineClass(binaryName, classBytes, 0, classBytes.length);
        synchronized (ownCallSites) {
            unlinkedClasses.add(defined);
            unlinkedClassBytes.add(classBytes);
        }
        return defined;
    }

    /// Links every instruction of the unit's classes that the JVM links at its first run, so that none of them
    /// allocates then (design 5.20.4), without running script or host code: once per unit, every later call
    /// returning at once. It resolves each class and string constant of the classes, as their loader, and calls
    /// each class's `$link` method, which links its call sites, dynamic constants and `invokeExact` calls, while
    /// every call site those may link to has an empty target: the mutable call sites of the linkage table and the
    /// unit's own. It restores their targets before it returns, however it ends.
    ///
    /// Its caller runs it on the thread the unit's VM is confined to, outside every call into the VM, or before
    /// the unit's code can run, for a unit its engine shares.
    ///
    /// @throws IllegalStateException if a class of the unit has no `$link` method, which the compiler never causes
    public void link() {
        List<Class<?>> classes;
        List<byte[]> classBytes;
        synchronized (ownCallSites) {
            if (unlinkedClasses.isEmpty()) {
                return;
            }
            classes = List.copyOf(unlinkedClasses);
            classBytes = List.copyOf(unlinkedClassBytes);
            unlinkedClasses.clear();
            unlinkedClassBytes.clear();
            linking = true;
        }
        var linkageCallSites = new ArrayList<MutableCallSite>();
        var linkageTargets = new ArrayList<MethodHandle>();
        for (var entry : linkageTable) {
            if (entry instanceof MutableCallSite callSite) {
                linkageCallSites.add(callSite);
                linkageTargets.add(callSite.getTarget());
                callSite.setTarget(MethodHandles.empty(callSite.type()));
            }
        }
        try {
            synchronized (ownCallSites) {
                ownCallSites.forEach(own -> own.callSite()
                        .setTarget(MethodHandles.empty(own.callSite().type())));
            }
            for (var index = 0; index < classes.size(); index++) {
                resolveConstants(classBytes.get(index));
                var link = MethodHandles.lookup()
                        .findStatic(
                                classes.get(index), ScriptStacks.LINK_METHOD_NAME, MethodType.methodType(void.class));
                // A proxy runs the method without Java code catching Throwable.
                MethodHandleProxies.asInterfaceInstance(Runnable.class, link).run();
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "a class of " + getName() + " has no " + ScriptStacks.LINK_METHOD_NAME, exception);
        } finally {
            for (var index = 0; index < linkageCallSites.size(); index++) {
                linkageCallSites.get(index).setTarget(linkageTargets.get(index));
            }
            synchronized (ownCallSites) {
                linking = false;
                ownCallSites.forEach(own -> own.callSite().setTarget(own.target()));
            }
        }
    }

    /// Resolves the class and string constants of the class `classBytes` as its code would at their first use: a
    /// class through this loader, which records it as the class's initiating loader, so that the JVM never asks it
    /// again, and a string by interning an equal one, which the JVM then finds.
    private void resolveConstants(byte[] classBytes) {
        for (var entry : ClassFile.of().parse(classBytes).constantPool()) {
            if (entry instanceof ClassEntry type) {
                try {
                    Class.forName(type.asInternalName().replace('/', '.'), false, this);
                } catch (ClassNotFoundException _) {
                    // The code that names the class fails at its first run, as it would have.
                }
            } else if (entry instanceof StringEntry text) {
                var _ = text.stringValue().intern();
            }
        }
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

    /// A call site of the unit's own and the target it has outside [#link()].
    private record OwnCallSite(MutableCallSite callSite, MethodHandle target) {}
}
