package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Subscription;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The state of a save decoded against the current code (milestone 7 design 9, 10.1 phase 1), built detached
/// from any VM: what a restore attaches. Each value is given as its scalars in its current type's layout order:
/// an `Integer` for an `i32`, a tag or an `int` pool slot, a `Boolean` for a `bool`, a `Float`, or a reference
/// (a `String`, a Java object, a storage, a function value, a subscription, a coroutine, or `null`). The objects
/// are detached: their counts are those of a new object, which the restore's recount sets (V8), and the function
/// values' slots are not linked; the [be.imgn.script.internal.save.SlotProvider] that made them hands them to the
/// installation.
///
/// @param modules the kept saved modules, in saved order: their positions are 1, 2, ... (design 10.2)
/// @param hostVariables the values of the saved host variables kept, in saved order
/// @param registries the registry lists of the events kept, in saved order, each with its subscriptions in
///     dispatch order
/// @param generator the state of the VM's random generator
/// @param hostArrays the saved host arrays kept, in saved order
/// @param report every mismatch resolved otherwise than by `fail`, in the matcher's order (design 9.6)
/// @param keptSubscriptions the subscriptions a reload's round trip kept by identity (plan refinement 9), in the
///     order it read them, each with its rebuilt handler; empty for a restore
/// @param coroutines the scheduler's clock, tick and live coroutines (milestone 10 design 6.4)
public record DetachedState(
        List<ModuleValues> modules,
        List<HostValue> hostVariables,
        List<Registry> registries,
        long generator,
        List<HostArrayValues> hostArrays,
        List<Mismatch> report,
        List<KeptSubscription> keptSubscriptions,
        Coroutines coroutines) {

    public DetachedState {
        keptSubscriptions = List.copyOf(keptSubscriptions);
        modules = List.copyOf(modules);
        hostVariables = List.copyOf(hostVariables);
        registries = List.copyOf(registries);
        hostArrays = List.copyOf(hostArrays);
        report = List.copyOf(report);
    }

    /// What a save keeps of the scheduler (milestone 10 design 6.4): its clock and tick, and the live coroutines,
    /// rebuilt against the current code, in start order. Their counts and sequence numbers are those of new
    /// coroutines until the restore's scheduler takes them.
    ///
    /// @param clock the saved clock
    /// @param tick the saved tick
    /// @param live the live coroutines, in start order
    public record Coroutines(double clock, long tick, List<CoroutineFrame> live) {

        public Coroutines {
            live = List.copyOf(live);
        }
    }

    /// A kept saved module, by its current name, with the values of its kept variables. A current variable
    /// without a value here (a new one, or one reset) runs its initialiser.
    ///
    /// @param name its current name
    /// @param variables its variables' values, in saved order
    public record ModuleValues(String name, List<VariableValue> variables) {

        public ModuleValues {
            variables = List.copyOf(variables);
        }
    }

    /// The value of a module variable: the variable's current name and its value's scalars.
    public static final class VariableValue extends NamedValue {

        /// Creates the value `scalars` of the variable `name`.
        public VariableValue(String name, @Nullable Object[] scalars) {
            super(name, scalars);
        }
    }

    /// The value of a saved host variable: its current path and its value's scalars.
    public static final class HostValue extends NamedValue {

        /// Creates the value `scalars` of the host variable `path`.
        public HostValue(String path, @Nullable Object[] scalars) {
            super(path, scalars);
        }

        /// Returns the host variable's current path.
        public String path() {
            return name();
        }
    }

    /// A value held by a name.
    public abstract static sealed class NamedValue permits VariableValue, HostValue {

        private final String name;
        private final @Nullable Object[] scalars;

        NamedValue(String name, @Nullable Object[] scalars) {
            this.name = name;
            this.scalars = scalars.clone();
        }

        /// Returns the name.
        public String name() {
            return name;
        }

        /// Returns the scalars, in the layout order of the current type.
        public @Nullable Object[] scalars() {
            return scalars.clone();
        }

        @Override
        public String toString() {
            return name + Arrays.toString(scalars);
        }
    }

    /// The restored subscriptions of an event.
    ///
    /// @param eventPath the event's current path, without `events.`
    /// @param subscriptions its active subscriptions, in dispatch order
    public record Registry(String eventPath, List<Subscription> subscriptions) {

        public Registry {
            subscriptions = List.copyOf(subscriptions);
        }
    }

    /// A subscription a reload's round trip kept by identity (milestone 7 design 11.2, R2-S2): the very object
    /// registries and handles hold, and its rebuilt handler, which the reload sets; `null` if it loads cancelled.
    ///
    /// @param subscription the subscription
    /// @param handler its rebuilt handler, or `null`
    public record KeptSubscription(
            Subscription subscription, @Nullable FunctionValue handler) {}

    /// A saved host array's contents.
    ///
    /// @param name its name
    /// @param length its saved length
    /// @param columns its columns that the current element type has, in saved order
    public record HostArrayValues(String name, int length, List<HostColumnValues> columns) {

        public HostArrayValues {
            columns = List.copyOf(columns);
        }
    }

    /// A column of a saved host array.
    ///
    /// @param name its name
    /// @param values its values: an `int[]`, a `long[]`, a `float[]` or a `boolean[]`
    public record HostColumnValues(String name, Object values) {}
}
