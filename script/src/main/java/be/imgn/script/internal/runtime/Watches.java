package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.inspect.FieldPath;
import be.imgn.script.internal.inspect.ValueCapture;
import be.imgn.script.internal.inspect.ValueWalker;
import be.imgn.script.internal.save.CellScalars;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/// The watches of one VM (milestone 9 design 3): each names a module variable or a global variable, optionally
/// followed by struct field names, and its listener, which the VM calls once the watched value changed.
///
/// **Comparison.** At the end of each outermost host operation ([HostEntryState#deliverIfWatched(Throwable)]), each
/// watch compares its value with the one it captured at the last comparison, or at its creation, stores the new one
/// at once ([ValueCapture]) and is **pending** if it differed. A watch follows its variable by name: it resolves its
/// cells once per installation of the variable's module, or per definition of the global, and again when they
/// change; a target that does not resolve is **absent**, which differs once from a present value, and its capture
/// is cleared, so that no capture keeps an old installation's function values, nor its loader, reachable.
///
/// **Delivery.** Then the listeners of the pending watches run, in creation order, each made not pending first.
/// While they run the VM is **delivering**: the VM operations a listener starts run, but deliver nothing; their
/// changes are compared at the next outermost operation. A listener's exception propagates from the operation that
/// delivered it, and the watches not delivered yet stay pending; when that operation trapped, the trap propagates
/// instead, the listener's exception added to it as suppressed. A watch cancelled meanwhile is not delivered.
///
/// Used on the VM's thread only.
public final class Watches {

    /// Runs a listener after a trap: `(Runnable listener, Throwable trap)Z`, which answers `false` once it added the
    /// listener's exception to the trap as suppressed. Built from method handle combinators, as the host entry is
    /// ([HostEntry]), so that no Java code catches the listener's throwable.
    private static final MethodHandle RUN_AFTER_TRAP;

    static {
        try {
            var lookup = MethodHandles.lookup();
            var run = lookup.findStatic(
                    Watches.class,
                    "runListener",
                    MethodType.methodType(boolean.class, Runnable.class, Throwable.class));
            var suppress = lookup.findStatic(
                    Watches.class,
                    "suppressInTrap",
                    MethodType.methodType(boolean.class, Throwable.class, Runnable.class, Throwable.class));
            RUN_AFTER_TRAP = MethodHandles.catchException(run, Throwable.class, suppress);
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private final VmRuntime runtime;

    /// The watches, in creation order, cancelled ones included until no delivery runs.
    private final List<Watch> watches = new ArrayList<>();

    private boolean delivering;

    Watches(VmRuntime runtime) {
        this.runtime = runtime;
    }

    /// Returns a new watch of the variable `variable` of the module `moduleName`, or of the global variable
    /// `variable` when `moduleName` is `null`, at the struct field names `fields`, which calls `listener` when the
    /// value changes; its capture is the value now.
    ///
    /// @throws IllegalArgumentException if the target does not resolve now, saying why
    Watch add(@Nullable String moduleName, String variable, List<String> fields, Runnable listener) {
        var watch = new Watch(moduleName, variable, List.copyOf(fields), listener);
        watch.compareWith(requireNonNull(watch.resolve(true), "a required target"));
        watches.add(watch);
        return watch;
    }

    /// Compares every watch, then calls the listeners of the pending ones, unless a delivery runs. `thrown` is what
    /// leaves the host operation that delivers, `null` if it returned: a listener's exception is then added to it
    /// as suppressed, rather than thrown.
    void deliver(@Nullable Throwable thrown) {
        if (delivering) {
            return;
        }
        delivering = true;
        try {
            for (var index = 0; index < watches.size(); index++) {
                watches.get(index).compare();
            }
            runListeners(thrown);
        } finally {
            delivering = false;
            removeCancelled();
        }
    }

    /// Calls the listener of each pending watch, in creation order, until one throws. A watch a listener creates is
    /// not pending.
    private void runListeners(@Nullable Throwable thrown) {
        for (var index = 0; index < watches.size(); index++) {
            var watch = watches.get(index);
            if (!watch.active || !watch.pending) {
                continue;
            }
            watch.pending = false;
            if (thrown == null) {
                watch.listener.run();
            } else if (!runAfterTrap(watch.listener, thrown)) {
                return;
            }
        }
    }

    private void removeCancelled() {
        watches.removeIf(watch -> !watch.active);
    }

    /// Returns the capacity of each watch's capture ([ValueCapture#capacity()]), in the order added: what the
    /// watches keep between comparisons.
    List<Integer> captureCapacities() {
        return watches.stream().map(watch -> watch.capture.capacity()).toList();
    }

    /// Runs `listener` after the host operation threw `thrown`, and returns whether it returned; otherwise its
    /// throwable was added to `thrown` as suppressed.
    private static boolean runAfterTrap(Runnable listener, Throwable thrown) {
        var bound = MethodHandles.insertArguments(RUN_AFTER_TRAP, 0, listener, thrown);
        return MethodHandleProxies.asInterfaceInstance(BooleanSupplier.class, bound)
                .getAsBoolean();
    }

    /// Runs `listener` and returns `true`: the guarded part of [#RUN_AFTER_TRAP], `thrown` left for the handler.
    static boolean runListener(Runnable listener, Throwable thrown) {
        listener.run();
        return true;
    }

    /// Adds `failure`, what `listener` threw, to `thrown` as suppressed, and returns `false`: the handler of
    /// [#RUN_AFTER_TRAP].
    static boolean suppressInTrap(Throwable failure, Runnable listener, Throwable thrown) {
        // Throwable.equals is identity: a listener that rethrows the trap adds nothing to it.
        if (!failure.equals(thrown)) {
            thrown.addSuppressed(failure);
        }
        return false;
    }

    /// One watch: its target, its listener, its capture, and its target's cells as it last resolved them.
    public final class Watch {

        private final @Nullable String moduleName;
        private final String variable;
        private final List<String> fields;
        private final Runnable listener;
        private final ValueCapture capture = new ValueCapture();

        /// The deep layout fingerprint of the type of the value [#capture] holds.
        private long capturedFingerprint;
        private boolean active = true;
        private boolean pending;

        /// The target as it last resolved, `null` while it is absent or not resolved yet.
        private @Nullable Target target;

        private Watch(@Nullable String moduleName, String variable, List<String> fields, Runnable listener) {
            this.moduleName = moduleName;
            this.variable = variable;
            this.fields = fields;
            this.listener = listener;
        }

        /// Stops the watch: its listener is not called again. Does nothing if it is stopped.
        public void cancel() {
            if (!active) {
                return;
            }
            active = false;
            pending = false;
            target = null;
            capture.clear();
            if (!delivering) {
                removeCancelled();
            }
        }

        /// Returns whether the watch is not cancelled.
        public boolean isActive() {
            return active;
        }

        /// Compares the value with the capture, stores it, and marks the watch pending if it differed.
        private void compare() {
            if (!active) {
                return;
            }
            var current = resolve(false);
            pending |= current == null ? capture.clear() : compareWith(current);
        }

        /// Compares the value at `current` with the capture, stores it, and returns whether it differed:
        /// always when its type is another, as after a reload, even where its scalars hold the bits of the
        /// former value (`1` and `true`).
        private boolean compareWith(Target current) {
            if (current.typeFingerprint != capturedFingerprint) {
                capture.clear();
                capturedFingerprint = current.typeFingerprint;
            }
            return capture.compareAndStore(
                    current.walker, current.path.type(), current.source, current.path.slots(), 0);
        }

        /// Returns the target as it resolves now, resolving it again if its installation or definition changed;
        /// `null` if it is absent, unless `required`.
        ///
        /// @throws IllegalArgumentException if `required` and the target does not resolve, saying why
        private @Nullable Target resolve(boolean required) {
            var owner = moduleName == null ? null : runtime.installedModuleOrNull(moduleName);
            var entry = moduleName == null ? runtime.globals().entry(variable) : null;
            var publisher = entry == null ? null : publisherOf(entry);
            var known = target;
            if (known != null && known.isCurrent(owner, entry, publisher)) {
                return known;
            }
            target = null;
            try {
                var resolved =
                        moduleName == null ? resolveGlobal(entry, publisher) : resolveModuleVariable(moduleName, owner);
                target = resolved;
                return resolved;
            } catch (IllegalArgumentException absent) {
                if (required) {
                    throw absent;
                }
                return null;
            }
        }

        private Target resolveModuleVariable(String module, @Nullable InstalledModule owner) {
            if (owner == null) {
                throw new IllegalArgumentException("no module named '" + module + "' is installed");
            }
            var schemaVariable = owner.schema().variableNamed(variable);
            if (schemaVariable == null) {
                throw new IllegalArgumentException("module '" + module + "' has no variable '" + variable + "'");
            }
            var cells = new ArrayList<Object>();
            for (var cellName : schemaVariable.cellNames()) {
                cells.add(owner.links().cell(cellName));
            }
            return Target.of(schemaVariable.type(), cells, fields, owner.links(), null);
        }

        private Target resolveGlobal(@Nullable GlobalEntry entry, @Nullable InstalledModule publisher) {
            if (entry == null || entry.retired()) {
                throw new IllegalArgumentException("'" + variable + "' is not a global variable");
            }
            return switch (entry.record().signature()) {
                case VariableSignature signature ->
                    Target.of(signature.type(), VmRoots.cellsOfHostVariable(entry), fields, null, entry);
                case PublishedSignature(ModuleExport.VariableExport published)
                when publisher != null -> {
                    var cells = new ArrayList<Object>();
                    var schemaVariable = publisher.schema().variableNamed(published.name());
                    if (schemaVariable == null) {
                        throw new IllegalArgumentException("'" + variable + "' is not a variable of its module");
                    }
                    for (var cellName : schemaVariable.cellNames()) {
                        cells.add(publisher.links().cell(cellName));
                    }
                    yield Target.of(published.type(), cells, fields, publisher.links(), entry);
                }
                default -> throw new IllegalArgumentException("'" + variable + "' is not a global variable");
            };
        }

        /// Returns the installed module that publishes the variable of `entry`, `null` for a host variable or one
        /// whose module is not installed.
        private @Nullable InstalledModule publisherOf(GlobalEntry entry) {
            var module = entry.record().module();
            return module == null ? null : runtime.installedModuleOrNull(module);
        }
    }

    /// A watch's target as it resolved: the variable's cells, read through `source`, and where the watched value is
    /// among them; the links of the installation whose cells they are, or the global entry, for which they hold.
    private static final class Target {

        private final ValueWalker walker;
        private final FieldPath path;
        private final CellScalars source;
        private final @Nullable ModuleLinks links;
        private final @Nullable GlobalEntry entry;

        /// The deep layout fingerprint of the watched value's type, which tells a type a reload changed from the
        /// former one even where both have the same name or scalars.
        private final long typeFingerprint;

        private Target(
                ValueWalker walker,
                FieldPath path,
                CellScalars source,
                @Nullable ModuleLinks links,
                @Nullable GlobalEntry entry) {
            this.walker = walker;
            this.path = path;
            this.source = source;
            this.links = links;
            this.entry = entry;
            this.typeFingerprint = new DeepLayoutFingerprint().ofType(path.type());
        }

        /// Returns the target of the value at `fields` in the variable of type `type` whose cells are `cells`.
        ///
        /// @throws IllegalArgumentException if `fields` does not resolve in `type`
        static Target of(
                Type type,
                List<Object> cells,
                List<String> fields,
                @Nullable ModuleLinks links,
                @Nullable GlobalEntry entry) {
            var walker = new ValueWalker();
            var path = FieldPath.resolve(type, fields, walker.layouts());
            return new Target(walker, path, new CellScalars(cells), links, entry);
        }

        /// Returns whether this target still holds for the variable's module `owner`, or its global entry `entry`
        /// and the module `publisher` that publishes it, as they are now.
        boolean isCurrent(
                @Nullable InstalledModule owner, @Nullable GlobalEntry current, @Nullable InstalledModule publisher) {
            if (current == null) {
                return owner != null && owner.links() == links;
            }
            var publisherLinks = publisher == null ? null : publisher.links();
            return current == entry && !current.retired() && publisherLinks == links;
        }
    }
}
