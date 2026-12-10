package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/// The global definitions of an engine (design 1.3): constants, host functions, declared Java classes (milestone 3
/// design 1.4) and engine struct types (milestone 4 design 8.1) that every VM of the engine starts with and cannot
/// redefine. Immutable and
/// thread-safe.
///
/// Each host function has one [ConstantCallSite], shared by every VM of the engine: its implementation never changes,
/// so the JIT inlines through it as through a direct call.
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

        private final DefinitionTable table = new DefinitionTable();
        private final Map<String, ConstantCallSite> callSites = new HashMap<>();

        /// The script names of the engine struct types declared so far, whose definitions are made when the engine
        /// is built, once their fields are known.
        private final Set<String> structNames = new HashSet<>();

        /// Defines a constant.
        ///
        /// @throws IllegalStateException if the path is defined already, is a namespace, or extends a
        ///     definition
        public void defineConstant(String path, Type type, Object value) {
            add(DefinitionRecord.newEngineDefinition(path, new ConstantSignature(type, value)));
        }

        /// Defines a host function whose calls go to `target`, the implementation adapted to the
        /// script semantics, whose type is the JVM type of `signature`.
        ///
        /// @throws IllegalStateException if the path is defined already, is a namespace, or extends a
        ///     definition
        public void defineFunction(String path, FunctionSignature signature, MethodHandle target) {
            add(DefinitionRecord.newEngineDefinition(path, signature));
            callSites.put(path, new ConstantCallSite(target));
        }

        /// Defines a declared Java class at the path of its script name (milestone 3 design 1.4).
        ///
        /// @throws IllegalStateException if the path is defined already or is a namespace
        public void declareClass(DeclaredClass declaredClass) {
            add(DefinitionRecord.newEngineDefinition(declaredClass.scriptName(), new ClassSignature(declaredClass)));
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
            var snapshot = table.snapshot().withJavaClasses(javaClasses);
            var structs = javaClasses.structRecords().engineStructs();
            if (!structs.isEmpty()) {
                // A table of its own, so that this builder's table does not change.
                var withStructs = new DefinitionTable(snapshot);
                for (var struct : structs) {
                    withStructs.add(DefinitionRecord.newEngineDefinition(struct.name(), new StructSignature(struct)));
                }
                snapshot = withStructs.snapshot();
            }
            return new EngineDefinitions(snapshot, callSites);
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
