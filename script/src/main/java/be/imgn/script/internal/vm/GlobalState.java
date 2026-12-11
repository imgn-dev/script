package be.imgn.script.internal.vm;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.SwitchPoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The global definitions of one VM and their state (design 3, 4, 7): the definition table compilations read, and
/// for each definition of the VM its entry: cell or call site, and dependants. Used on the VM's thread only.
///
/// The table starts with the engine's definitions (design 1.3), which have no entry here: they cannot be redefined,
/// no module registers as their dependant, and the engine holds their call sites.
///
/// It applies the redefinition rules of design 4.1. Its callers have checked the arguments: paths are valid, types
/// can hold a value, values have the type's exact boxed class, a function's target has the JVM type of its signature.
public final class GlobalState {

    private final EngineDefinitions engineDefinitions;
    private final DefinitionTable table;
    private final Map<String, GlobalEntry> entries = new HashMap<>();

    /// Valid until the next incompatible redefinition; snippet handles guard their target with it (design 6.4).
    private SwitchPoint redefinitionSwitchPoint = new SwitchPoint();

    /// Creates the state of a VM of an engine without definitions.
    public GlobalState() {
        this(EngineDefinitions.NONE);
    }

    /// Creates the state of a VM of an engine with `engineDefinitions`.
    public GlobalState(EngineDefinitions engineDefinitions) {
        this.engineDefinitions = engineDefinitions;
        this.table = new DefinitionTable(engineDefinitions.table());
    }

    /// Returns the live definitions, for compilations on the VM's thread.
    public GlobalScope scope() {
        return table;
    }

    /// Returns an immutable snapshot of the definitions, for compilations on any thread.
    public GlobalScope snapshot() {
        return table.snapshot();
    }

    /// Defines a global variable, or redefines one, and sets its value to `initialValue`, a value of `type` checked by
    /// the caller.
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public GlobalEntry defineVariable(String path, Type type, boolean readOnly, @Nullable Object initialValue) {
        var entry = define(path, new VariableSignature(type, readOnly));
        Cells.set(entry.cell(), initialValue);
        return entry;
    }

    /// Defines a global variable of a struct type, or redefines one, and sets its value to `initialValue`, an
    /// instance of the record of `signature` checked by the caller (milestone 4 design 8.3).
    ///
    /// A redefinition with the same signature keeps the definition, its cells and its bridge, and sets the value
    /// through the bridge. Any other definition runs in three phases, so that a failure leaves the old definition,
    /// if any, as it was (plan refinement 14): the checks (the engine's definitions, the dependants of the old
    /// definition, the path); then the new cells, the bridge `bridges` compiles for them and the value written
    /// through it, where an exception of the record's code propagates unchanged; last, the new entry is
    /// installed and the old one retired. The record's code is host code and may itself define the path: once the
    /// value is written, the path must still have the definition it had, and the checks are run again, so that
    /// what the record's code did stays whole and this definition installs nothing (plan amendment 33).
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the definition or the redefinition is not allowed (design 4.1), or the
    ///     record's code changed the definition of the path while the value was written
    public GlobalEntry defineStructVariable(
            String path, VariableSignature signature, Object initialValue, StructBridgeCompiler bridges) {
        var current = checkStructDefinition(path, signature);
        if (current != null && current.record().signature().equals(signature)) {
            requireBridge(current).setter().set(initialValue);
            requireUnchangedBy(current, path);
            return current;
        }
        var cells = new ArrayList<Object>();
        for (var scalar : new Layouts().layoutOf(signature.type()).scalars()) {
            cells.add(Cells.newCell(scalar.type()));
        }
        var bridge = bridges.compile(path, signature, cells);
        bridge.setter().set(initialValue);
        requireUnchangedBy(current, path);
        checkStructDefinition(path, signature);
        if (current != null) {
            retire(current);
        }
        var record = DefinitionRecord.newDefinition(path, signature);
        table.add(record);
        var entry = new GlobalEntry(record, cells, bridge);
        entries.put(path, entry);
        return entry;
    }

    /// Defines a global constant, or redefines one.
    ///
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public void defineConstant(String path, Type type, Object value) {
        define(path, new ConstantSignature(type, value));
    }

    /// Defines a host function whose calls go to `target`, the implementation adapted to the script semantics, or
    /// redefines one. A redefinition with the same signature retargets the function's call site, so every unit that
    /// calls it uses `target` from its next call (design 4.1).
    ///
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public void defineFunction(String path, FunctionSignature signature, MethodHandle target) {
        define(path, signature).callSite().setTarget(target);
    }

    /// Returns the entry of the global variable `path`.
    ///
    /// @throws IllegalArgumentException if `path` is not defined, or is not a variable
    public GlobalEntry variable(String path) {
        var record = table.lookup(path);
        if (record == null) {
            var reason = table.isNamespace(path) ? "it is a namespace" : "it is not defined";
            throw new IllegalArgumentException("'" + path + "' is not a global variable: " + reason);
        }
        var kind = switch (record.signature()) {
            case VariableSignature _ -> "";
            case ConstantSignature _ -> "a constant";
            case FunctionSignature _ -> "a function";
            case ClassSignature _ -> "a class";
            case StructSignature _ -> "a struct";
            case HostArraySignature _ -> "a host array";
        };
        if (!kind.isEmpty()) {
            throw new IllegalArgumentException("'" + path + "' is not a global variable: it is " + kind);
        }
        return entryOf(path);
    }

    /// Checks that each dependency of a unit has a current definition with the signature it was compiled against
    /// (design 7.3).
    ///
    /// @param unit how messages name the unit: `module` or `snippet`
    /// @throws be.imgn.script.DefinitionsChangedException naming the first dependency, in `dependencies`' order,
    ///     that changed
    public void validate(List<Dependency> dependencies, String unit) {
        for (var dependency : dependencies) {
            var current = table.lookup(dependency.path());
            if (current == null || !current.signature().equals(dependency.signature())) {
                var was = "'" + dependency.signature().describe() + "'";
                var message = current == null
                        ? "global '" + dependency.path() + "' (" + was + " when the " + unit
                                + " was compiled) is not defined"
                        : "global '" + dependency.path() + "' changed from " + was + " to '"
                                + current.signature().describe() + "' since the " + unit + " was compiled";
                throw ApiAccess.factory().newDefinitionsChangedException(dependency.path(), message);
            }
        }
    }

    /// Returns the current definition of each dependency of a unit validated against the current definitions, in
    /// order: what an installed snippet linked against, which it compares by identity to decide whether it is still
    /// valid (design 6.4, plan amendment 18).
    public List<DefinitionRecord> currentRecords(List<Dependency> dependencies) {
        var records = new ArrayList<DefinitionRecord>();
        for (var dependency : dependencies) {
            var record = table.lookup(dependency.path());
            if (record == null) {
                throw new IllegalStateException("global '" + dependency.path() + "' is not defined");
            }
            records.add(record);
        }
        return records;
    }

    /// Returns whether each of `records` is still the current definition of its path: no incompatible redefinition
    /// has replaced it (design 6.4).
    public boolean areCurrent(List<DefinitionRecord> records) {
        for (var record : records) {
            var current = table.lookup(record.path());
            if (current == null || !current.identity().equals(record.identity())) {
                return false;
            }
        }
        return true;
    }

    /// Returns the VM's redefinition switch point (design 6.4): it is valid until the next incompatible redefinition,
    /// which invalidates it and replaces it with a new one.
    public SwitchPoint redefinitionSwitchPoint() {
        return redefinitionSwitchPoint;
    }

    /// Returns the cell of the variable a unit's linkage entry names; the unit was validated against the current
    /// definitions.
    public Object cellOf(String path, VariableSignature signature) {
        var entry = entries.get(path);
        if (entry == null || !entry.record().signature().equals(signature)) {
            throw new IllegalStateException("global variable '" + path + "' does not match the validated unit");
        }
        return entry.cell();
    }

    /// Returns the cell of scalar `scalar` of the variable of a struct type a unit's linkage entry names (milestone
    /// 4 design 7.6); the unit was validated against the current definitions.
    public Object scalarCellOf(String path, VariableSignature signature, int scalar) {
        var entry = entries.get(path);
        if (entry == null || !entry.record().signature().equals(signature)) {
            throw new IllegalStateException("global variable '" + path + "' does not match the validated unit");
        }
        return entry.scalarCells().get(scalar);
    }

    /// Returns the call site of the host function a unit's linkage entry names: the VM's own for a function of the
    /// VM, the engine's shared one for a function of the engine. The unit was validated against the current
    /// definitions, and was compiled by this VM's engine.
    public CallSite callSiteOf(String path, FunctionSignature signature) {
        var record = table.lookup(path);
        if (record == null || !record.signature().equals(signature)) {
            throw new IllegalStateException("host function '" + path + "' does not match the validated unit");
        }
        return record.engineLevel()
                ? engineDefinitions.callSite(path)
                : entryOf(path).callSite();
    }

    /// Registers `moduleName` as a dependant of the current definition of each dependency (design 2.5), so that an
    /// incompatible redefinition of one of them is rejected.
    public void addDependant(String moduleName, List<Dependency> dependencies) {
        for (var dependency : dependencies) {
            entryOf(dependency.path()).addDependant(moduleName);
        }
    }

    /// Undoes [#addDependant(String, List)] for a module whose installation failed, including a registration that
    /// stopped partway.
    public void removeDependant(String moduleName, List<Dependency> dependencies) {
        for (var dependency : dependencies) {
            var entry = entries.get(dependency.path());
            if (entry != null) {
                entry.removeDependant(moduleName);
            }
        }
    }

    private GlobalEntry define(String path, Signature signature) {
        var current = checkDefinition(path, signature);
        if (current != null) {
            if (current.record().signature().equals(signature)) {
                return current;
            }
            retire(current);
        }
        var record = DefinitionRecord.newDefinition(path, signature);
        table.add(record);
        var cell = signature instanceof VariableSignature variable ? Cells.newCell(variable.type()) : null;
        var callSite =
                signature instanceof FunctionSignature function ? new MutableCallSite(function.methodType()) : null;
        var entry = new GlobalEntry(record, cell, callSite);
        entries.put(path, entry);
        return entry;
    }

    /// Checks that the VM may define `path` with `signature`: the engine does not define it, and a definition of
    /// the VM with another signature has no dependants. Returns the VM's current entry of the path, if any.
    private @Nullable GlobalEntry checkDefinition(String path, Signature signature) {
        var existing = table.lookup(path);
        if (existing != null && existing.engineLevel()) {
            throw new IllegalStateException("cannot define '" + path + "': the engine defines it, and a VM cannot "
                    + "redefine the engine's definitions");
        }
        var current = entries.get(path);
        if (current != null && !current.record().signature().equals(signature)) {
            requireNoDependants(current, signature);
        }
        return current;
    }

    /// Checks that the VM may define `path` with the struct signature `signature`, as [#checkDefinition] does, and,
    /// for a new definition, that the path is free. Returns the VM's current entry of the path, if any.
    private @Nullable GlobalEntry checkStructDefinition(String path, VariableSignature signature) {
        var current = checkDefinition(path, signature);
        if (current == null) {
            table.requireDefinable(path);
        }
        return current;
    }

    /// Checks that the definition of `path` is still `before`, the entry it had (`null` for none) before a record's
    /// code ran: that code may define or redefine the path itself, and then the definition that wrote its value is
    /// no longer the one to install or keep.
    ///
    /// @throws IllegalStateException if the record's code changed the definition of `path`
    private void requireUnchangedBy(@Nullable GlobalEntry before, String path) {
        var now = entries.get(path);
        if (now != before || (before != null && before.retired())) {
            throw new IllegalStateException("cannot define '" + path + "': the code of its record changed its "
                    + "definition while the initial value was being written");
        }
    }

    private static StructBridge requireBridge(GlobalEntry entry) {
        var bridge = entry.structBridge();
        if (bridge == null) {
            throw new IllegalStateException("global variable '" + entry.record().path() + "' has no struct bridge");
        }
        return bridge;
    }

    private static void requireNoDependants(GlobalEntry current, Signature signature) {
        var dependants = current.dependants();
        if (!dependants.isEmpty()) {
            var modules = dependants.size() == 1
                    ? "module '" + dependants.getFirst() + "' depends"
                    : "modules '" + String.join("', '", dependants) + "' depend";
            throw new IllegalStateException("cannot redefine '"
                    + current.record().path() + "' from '"
                    + current.record().signature().describe() + "' to '" + signature.describe() + "': " + modules
                    + " on it");
        }
    }

    /// Retires a definition that an incompatible redefinition replaces: its handles fail from now on, it leaves the
    /// definition order, and the redefinition switch point is invalidated, so that every snippet handle checks at
    /// its next call whether it used the definition (design 6.4).
    private void retire(GlobalEntry entry) {
        entry.retire();
        var path = entry.record().path();
        table.remove(path);
        entries.remove(path);
        SwitchPoint.invalidateAll(new SwitchPoint[] {redefinitionSwitchPoint});
        redefinitionSwitchPoint = new SwitchPoint();
    }

    private GlobalEntry entryOf(String path) {
        var entry = entries.get(path);
        if (entry == null) {
            throw new IllegalStateException("global '" + path + "' is not defined by the VM");
        }
        return entry;
    }
}
