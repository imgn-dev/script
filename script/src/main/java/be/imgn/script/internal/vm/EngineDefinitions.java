package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/// The global definitions of an engine (design 1.3): constants, host functions, declared Java classes (milestone 3
/// design 1.4), engine struct types (milestone 4 design 8.1) and host arrays (milestone 5 design 6.4) that every VM
/// of the engine starts with and cannot redefine. Immutable and thread-safe.
///
/// Each host function has one [ConstantCallSite], shared by every VM of the engine: its implementation never changes,
/// so the JIT inlines through it as through a direct call. Each unit calls it through a mutable call site of its own
/// over its target (`Linkage.callSite`), which the JIT inlines alike.
public final class EngineDefinitions {

    /// An engine without definitions.
    public static final EngineDefinitions NONE = new Builder().build();

    private final DefinitionTable.Snapshot table;
    private final Map<String, ConstantCallSite> callSites;

    private EngineDefinitions(DefinitionTable.Snapshot table, Map<String, ConstantCallSite> callSites) {
        this.table = table;
        this.callSites = Map.copyOf(callSites);
    }

    /// Returns the definitions, which a VM's definition table starts with.
    DefinitionTable.Snapshot table() {
        return table;
    }

    /// Returns the definitions as a global scope: what a new VM of the engine starts with.
    public GlobalScope scope() {
        return table;
    }

    /// Returns the signatures of the host arrays the engine declares, in declaration order.
    public List<HostArraySignature> hostArrays() {
        var hostArrays = new ArrayList<HostArraySignature>();
        for (var record : table.definitions()) {
            if (record.signature() instanceof HostArraySignature hostArray) {
                hostArrays.add(hostArray);
            }
        }
        return hostArrays;
    }

    /// Returns the events the engine declares (milestone 6 design 9.1).
    public EngineEvents events() {
        return table.events();
    }

    /// Returns whether the engine has the built-in random generator, which scripts reach through `random`.
    public boolean builtInRandom() {
        return table.builtInRandom();
    }

    /// Returns the number of ticks per second of the engine, whose clock then counts whole ticks, or 0 if its clock
    /// counts seconds.
    public int ticksPerSecond() {
        return table.ticksPerSecond();
    }

    /// Returns the call site of the host function `path`.
    ///
    /// @throws IllegalStateException if the engine defines no host function `path`
    ConstantCallSite callSite(String path) {
        var callSite = callSites.get(path);
        if (callSite == null) {
            throw new IllegalStateException("the engine defines no host function '" + path + "'");
        }
        return callSite;
    }

    /// Collects the definitions of an engine being built. Not thread-safe; the engines it builds are.
    ///
    /// A builder states one configuration: it has no redefinition, so defining a path twice is an
    /// error, as is a path that conflicts with a namespace (design 1.3). Its callers have checked the
    /// arguments.
    public static final class Builder {

        /// What this builder's table holds for a host function or a host array, whose signature
        /// [#build(JavaClasses)] computes: it reserves the path, so that the definition conflicts with other
        /// definitions as any definition does, and no engine sees it.
        private static final FunctionSignature PENDING_SIGNATURE = new FunctionSignature(List.of(), BuiltinType.UNIT);

        private final DefinitionTable table = new DefinitionTable();

        /// How [#build(JavaClasses)] computes the signature of each host function and host array, by path. Only
        /// looked up, never iterated.
        private final Map<String, Function<JavaClasses, ? extends Signature>> pendingSignatures = new HashMap<>();

        /// The target of the calls of each host function, by path, from the engine's Java classes.
        private final Map<String, Function<JavaClasses, MethodHandle>> pendingTargets = new HashMap<>();

        /// The script names of the engine struct types declared so far, whose definitions are made when the engine
        /// is built, once their fields are known.
        private final Set<String> structNames = new HashSet<>();

        /// The paths of the events declared so far, in their own namespace (milestone 6 design 9.1).
        private final EngineEvents.Builder events = new EngineEvents.Builder();

        /// How [#build(JavaClasses)] computes the signature of each event, in declaration order.
        private final List<Function<JavaClasses, EventSignature>> pendingEvents = new ArrayList<>();

        /// Defines a constant.
        ///
        /// @throws IllegalStateException if the path is defined already, is a namespace, or extends a
        ///     definition
        public void defineConstant(String path, Type type, Object value) {
            add(DefinitionRecord.newEngineDefinition(path, new ConstantSignature(type, value)));
        }

        /// Defines a host function. [#build(JavaClasses)] computes its signature with `signature` from the
        /// engine's Java classes: a struct record in its Java type is a struct type, which each engine this
        /// builder builds makes anew (milestone 4 design 8.2); then the target of its calls with `target`,
        /// from the classes and the signature: the implementation adapted to the script semantics, which
        /// copies a collection argument into the Java form the implementation takes (design 5.19).
        ///
        /// @throws IllegalStateException if the path is defined already, is a namespace, or extends a
        ///     definition
        public void defineFunction(
                String path,
                Function<JavaClasses, FunctionSignature> signature,
                BiFunction<JavaClasses, FunctionSignature, MethodHandle> target) {
            add(DefinitionRecord.newEngineDefinition(path, PENDING_SIGNATURE));
            pendingSignatures.put(path, signature);
            pendingTargets.put(path, javaClasses -> target.apply(javaClasses, signature.apply(javaClasses)));
        }

        /// Declares a host array (milestone 5 design 6.4) at `path`, whose signature [#build(JavaClasses)] computes
        /// with `signature` from the engine's Java classes, which give a struct element type its fields.
        ///
        /// @throws IllegalStateException if the path is defined already, is a namespace, or extends a
        ///     definition
        public void declareHostArray(String path, Function<JavaClasses, HostArraySignature> signature) {
            add(DefinitionRecord.newEngineDefinition(path, PENDING_SIGNATURE));
            pendingSignatures.put(path, signature);
        }

        /// Defines a declared Java class at the path of its script name (milestone 3 design 1.4).
        ///
        /// @throws IllegalStateException if the path is defined already or is a namespace
        public void declareClass(DeclaredClass declaredClass) {
            add(DefinitionRecord.newEngineDefinition(declaredClass.scriptName(), new ClassSignature(declaredClass)));
        }

        /// Declares an event (milestone 6 design 9.1) at `path`, in the namespace of events, whose signature
        /// [#build(JavaClasses)] computes with `signature` from the engine's Java classes.
        ///
        /// @throws IllegalStateException if the path is declared already, is a namespace of events, or extends
        ///     an event's path
        public void declareEvent(String path, Function<JavaClasses, EventSignature> signature) {
            events.declare(path);
            pendingEvents.add(signature);
        }

        /// Sets the host's description of the definition at `path`, which this builder defines.
        public void describe(String path, HostDescription description) {
            table.describe(path, description);
        }

        /// Reserves the path of the script name of an engine struct type (milestone 4 design 8.1), which
        /// [#build(JavaClasses)] defines from the engine's struct records.
        ///
        /// @throws IllegalStateException if the path is defined already or is a namespace
        public void declareStruct(String name) {
            if (table.lookup(name) != null || table.isNamespace(name) || structNames.contains(name)) {
                throw new IllegalStateException("'" + name + "' is already defined by this engine builder");
            }
            structNames.add(name);
        }

        /// Returns the definitions made so far, of an engine that declares no class; later definitions do not
        /// change them.
        public EngineDefinitions build() {
            return build(JavaClasses.EMPTY);
        }

        /// Returns the definitions made so far, of an engine whose Java classes are `javaClasses`, which a VM's
        /// definitions and their snapshots carry (milestone 3 plan, amendment 23); later definitions do not
        /// change them.
        public EngineDefinitions build(JavaClasses javaClasses) {
            return build(javaClasses, true, 0);
        }

        /// Returns the definitions made so far, as [#build(JavaClasses)] does, of an engine with the built-in random
        /// generator if `builtInRandom`, whose clock counts `ticksPerSecond` ticks per second, 0 for seconds.
        public EngineDefinitions build(JavaClasses javaClasses, boolean builtInRandom, int ticksPerSecond) {
            var snapshot = pendingSignatures.isEmpty()
                    ? table.snapshot().withJavaClasses(javaClasses)
                    : withComputedSignatures(javaClasses);
            var structs = javaClasses.structRecords().engineStructs();
            if (!structs.isEmpty()) {
                // A table of its own, so that this builder's table does not change.
                var withStructs = new DefinitionTable(snapshot);
                for (var struct : structs) {
                    withStructs.add(DefinitionRecord.newEngineDefinition(struct.name(), new StructSignature(struct)));
                }
                snapshot = withStructs.snapshot();
            }
            var eventSignatures = new ArrayList<EventSignature>();
            for (var signature : pendingEvents) {
                eventSignatures.add(signature.apply(javaClasses));
            }
            snapshot = snapshot.withEvents(events.build(eventSignatures)).withSettings(builtInRandom, ticksPerSecond);
            var callSites = new HashMap<String, ConstantCallSite>();
            for (var target : pendingTargets.entrySet()) {
                callSites.put(
                        target.getKey(), new ConstantCallSite(target.getValue().apply(javaClasses)));
            }
            return new EngineDefinitions(snapshot, callSites);
        }

        /// Returns this builder's definitions, in definition order, with the signature of each host function
        /// computed from `javaClasses`; in a table of its own, so that this builder's table does not change.
        private DefinitionTable.Snapshot withComputedSignatures(JavaClasses javaClasses) {
            var computed = new DefinitionTable(javaClasses);
            for (var record : table.definitions()) {
                var signature = pendingSignatures.get(record.path());
                computed.add(
                        signature == null
                                ? record
                                : DefinitionRecord.newEngineDefinition(record.path(), signature.apply(javaClasses)));
                computed.describe(record.path(), table.description(record.path()));
            }
            return computed.snapshot();
        }

        private void add(DefinitionRecord record) {
            var reservedPrefix = GlobalPaths.namespacesOf(record.path()).stream()
                    .filter(structNames::contains)
                    .findFirst();
            if (reservedPrefix.isPresent()) {
                throw new IllegalStateException("cannot define '" + record.path() + "': '" + reservedPrefix.get()
                        + "' is a struct, so it cannot be a namespace");
            }
            if (table.lookup(record.path()) != null || structNames.contains(record.path())) {
                throw new IllegalStateException("'" + record.path() + "' is already defined by this engine builder");
            }
            table.add(record);
        }
    }
}
