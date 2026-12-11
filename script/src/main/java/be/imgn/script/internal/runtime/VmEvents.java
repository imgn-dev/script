package be.imgn.script.internal.runtime;

import be.imgn.script.EventTrapListener;
import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.runtime.support.EventRegistry;
import be.imgn.script.internal.runtime.support.EventSubscriber;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.EventSignature;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The events of one VM (milestone 6 design 9): a registry per event of its engine, created with the VM; the
/// call site of each event through which its scripts raise it; the host's raises; and the trap policy of
/// dispatch (design 9.5) with the host's listener.
///
/// A raise, from a script or from the host, calls the engine's raiser of the event (the event bridge unit's
/// dispatch method, or its host-facing method for an event with record parameters, [EventBridgeCompiler]) bound
/// to the VM's registry. A script's call site wraps it with the exception mapping of host functions, so that an
/// exception of the listener becomes a `java exception` trap at the raise's line; the host's raise is a host
/// entry into the VM ([HostEntry]), which lets every exception through unchanged.
///
/// Used on the VM's thread only.
public final class VmEvents {

    private final EngineState engineState;
    private final HostEntryState entryState;

    /// The registry of each event of the engine, by path, in declaration order.
    private final Map<String, EventRegistry> registries = new LinkedHashMap<>();

    /// The call site of each event a unit of the VM raises, created the first time one does. Looked up only.
    private final Map<String, ConstantCallSite> callSites = new HashMap<>();

    private @Nullable EventTrapListener listener;

    /// Creates the events of a VM of the engine `engineState`, whose host entries keep `entryState`: an empty
    /// registry per event.
    VmEvents(EngineState engineState, HostEntryState entryState) {
        this.engineState = engineState;
        this.entryState = entryState;
        for (var event : engineState.definitions().events().all()) {
            registries.put(event.path(), new EventRegistry(event.path(), entryState.pinStack(), this));
        }
    }

    /// Sets the listener of handler traps, `null` for none (design 9.5).
    public void setListener(@Nullable EventTrapListener listener) {
        this.listener = listener;
    }

    /// Applies the trap policy to `trap`, which a handler of the event `path` threw after the dispatch found
    /// the pin stack at `depth` (design 9.5 step 4): first unwinds what the handler left, as a host entry does,
    /// then passes the trap to the listener, if there is one, and returns `first`, `null` with a listener;
    /// without one, returns the first trap of the dispatch, `first` if it is not `null`, with `trap` added to
    /// it as suppressed. An exception the listener throws leaves the dispatch.
    public @Nullable ScriptTrap trapped(String path, ScriptTrap trap, int depth, @Nullable ScriptTrap first) {
        entryState.abandon(trap, depth);
        var current = listener;
        if (current != null) {
            current.handlerTrapped(path, trap);
            return first;
        }
        if (first == null) {
            return trap;
        }
        first.addSuppressed(trap);
        return first;
    }

    /// Returns the registry of the event `path`, which the engine declares.
    EventRegistry registry(String path) {
        var registry = registries.get(path);
        if (registry == null) {
            throw new IllegalStateException("the engine declares no event '" + path + "'");
        }
        return registry;
    }

    /// Returns the registries, in the order the engine declares its events; for the checks of tests.
    List<EventRegistry> registries() {
        return List.copyOf(registries.values());
    }

    /// Returns the call site through which the VM's scripts raise the event `path`, of the event's Java type:
    /// the engine's raiser bound to the event's registry, with the exception mapping of host functions.
    ConstantCallSite callSite(String path) {
        var callSite = callSites.get(path);
        if (callSite == null) {
            callSite = new ConstantCallSite(HostCallAdapter.adapt(boundRaiser(path)));
            callSites.put(path, callSite);
        }
        return callSite;
    }

    /// Registers the declared handler `value` of the event `path`, owned by the module `owner` in its
    /// installation `installation`, at position `sequence` among the installation's handlers (design 9.2).
    void register(String path, FunctionValue value, String owner, long installation, int sequence) {
        registry(path).register(value, owner, installation, sequence);
    }

    /// Returns the subscriber of the event `path` for the module `owner` in its installation `installation`
    /// (design 9.3): the linkage entry through which the installation's code subscribes handlers to it.
    EventSubscriber subscriber(String path, String owner, long installation) {
        return new EventSubscriber(registry(path), owner, installation);
    }

    /// Cancels, in every registry, the entries of the installation `installation`, which failed, and every
    /// entry whose handler's slot is one of `slots`, that installation's (design 2.5 rule 3), releasing their
    /// handlers unless the counts are dirty: the next recount then sets them without the entries.
    void cancelInstallation(long installation, Set<FunctionSlot> slots) {
        var release = !entryState.countsDirty();
        for (var registry : registries.values()) {
            registry.cancelInstallation(installation, slots, release);
        }
    }

    /// Returns the counted references the registries hold (design 9.6): the handler of each active entry, in
    /// the order the engine declares its events, then dispatch order, each named after its event, its owner and
    /// its position, `events.tick[2] (module waves)`.
    List<VmCounts.Root> roots() {
        var roots = new ArrayList<VmCounts.Root>();
        for (var registry : registries.values()) {
            var entries = registry.snapshot();
            for (var index = 0; index < entries.length; index++) {
                var value = entries[index].value();
                if (value != null) {
                    var name = "events." + registry.path() + "[" + index + "] (module " + entries[index].owner() + ")";
                    roots.add(new VmCounts.Root(name, value));
                }
            }
        }
        return roots;
    }

    /// Returns an instance of the host interface `functionalInterface` whose method raises the event `path`
    /// (design 9.4), through a host entry into the VM. Its reference arguments are checked for `null` before
    /// anything runs.
    ///
    /// @throws IllegalArgumentException if the engine declares no event `path`, `functionalInterface` is not a
    ///     host interface, or its method does not take exactly the event's Java types or does not return `void`
    public <F> F event(String path, Class<F> functionalInterface) {
        var event = signature(path);
        var method = HostInterfaces.functionalMethod(functionalInterface);
        var methodType = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        if (!methodType.equals(event.methodType())) {
            throw new IllegalArgumentException("cannot raise event '" + path + "' through "
                    + functionalInterface.getName() + ": its method " + method.getName() + " is " + methodType
                    + ", and it must be " + event.methodType());
        }
        var entry = HostEntry.wrap(boundRaiser(path), entryState);
        var parameterTypes = event.parameterTypes();
        for (var index = 0; index < parameterTypes.size(); index++) {
            if (!event.methodType().parameterType(index).isPrimitive()) {
                var message = "argument " + (index + 1) + " of event '" + path + "' is null, but its type '"
                        + parameterTypes.get(index).displayName() + "' is not nullable";
                entry = HostCalls.withNullCheck(entry, index, message);
            }
        }
        return MethodHandleProxies.asInterfaceInstance(functionalInterface, entry);
    }

    /// Raises the event `path` with `arguments`, boxed, through a host entry into the VM (design 9.4).
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if the engine declares no event `path`, the number of arguments differs
    ///     from its parameters', or an argument is not a value of its parameter's type: of the exact boxed
    ///     class of a built-in type, an instance of a declared class, or of the record class the event names
    public void raise(String path, @Nullable Object[] arguments) {
        var event = signature(path);
        var arity = event.parameterTypes().size();
        if (arguments.length != arity) {
            throw new IllegalArgumentException("event '" + path + "' takes " + arity
                    + (arity == 1 ? " argument" : " arguments") + ", not " + arguments.length);
        }
        for (var index = 0; index < arity; index++) {
            var argument = "argument " + (index + 1);
            var type = event.parameterTypes().get(index);
            var recordClass = type instanceof StructType
                    ? event.methodType().parameterType(index).asSubclass(Record.class)
                    : null;
            HostTypes.requireValue(
                    type, recordClass, arguments[index], argument, argument + " of event '" + path + "'");
        }
        var boxedCall = HostEntry.wrap(boundRaiser(path), entryState)
                .asSpreader(Object[].class, arity)
                .bindTo(arguments);
        // A proxy calls the handle without the engine's Java code catching Throwable, as HostCalls.call does.
        MethodHandleProxies.asInterfaceInstance(Runnable.class, boxedCall).run();
    }

    /// Returns the signature of the event `path`.
    ///
    /// @throws IllegalArgumentException if the engine declares no event `path`
    private EventSignature signature(String path) {
        var event = engineState.definitions().events().lookup(path);
        if (event == null) {
            throw new IllegalArgumentException("no event named '" + path + "' is declared");
        }
        return event;
    }

    /// Returns the engine's raiser of the event `path`, `(P...)V`, bound to the VM's registry of the event.
    private MethodHandle boundRaiser(String path) {
        return MethodHandles.insertArguments(engineState.eventRaiser(path), 0, registry(path));
    }
}
