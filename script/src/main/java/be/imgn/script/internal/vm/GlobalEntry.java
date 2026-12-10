package be.imgn.script.internal.vm;

import java.lang.invoke.MutableCallSite;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The VM-side state of one global definition of a VM (design 7.1): its record, the cell of a variable or the call
/// site of a host function, and the modules that depend on it. Used on the VM's thread only.
///
/// A variable of a struct type has one cell per scalar instead of one cell, and the bridge through which the host
/// reads and writes it (milestone 4 design 7.6, 8.3).
///
/// An entry is retired when an incompatible redefinition replaces its definition; the host's handles on a retired
/// variable refuse every use, so that the host never writes to a cell no code reads any more. Retiring drops the
/// bridge of a struct variable, the only reference to its unit, so that the unit unloads.
public final class GlobalEntry {

    private final DefinitionRecord record;
    private final @Nullable Object cell;
    private final List<Object> scalarCells;
    private @Nullable StructBridge structBridge;
    private final @Nullable MutableCallSite callSite;
    private final Set<String> dependants = new LinkedHashSet<>();
    private boolean retired;

    GlobalEntry(DefinitionRecord record, @Nullable Object cell, @Nullable MutableCallSite callSite) {
        this.record = record;
        this.cell = cell;
        this.scalarCells = List.of();
        this.structBridge = null;
        this.callSite = callSite;
    }

    /// Creates the entry of a variable of a struct type, whose cells are `scalarCells`, in layout order.
    GlobalEntry(DefinitionRecord record, List<Object> scalarCells, StructBridge structBridge) {
        this.record = record;
        this.cell = null;
        this.scalarCells = List.copyOf(scalarCells);
        this.structBridge = structBridge;
        this.callSite = null;
    }

    public DefinitionRecord record() {
        return record;
    }

    /// Returns the cell of a variable of a type that is not a struct.
    ///
    /// @throws IllegalStateException if the definition is not a variable, or is a variable of a struct type
    public Object cell() {
        if (cell == null) {
            var isStruct =
                    record.signature() instanceof Signature.VariableSignature variable && variable.record() != null;
            var reason =
                    isStruct ? "' is a variable of a struct type, with one cell per scalar" : "' is not a variable";
            throw new IllegalStateException("'" + record.path() + reason);
        }
        return cell;
    }

    /// Returns the cells of a variable of a struct type, one per scalar of its layout, in layout order; empty for
    /// any other definition.
    public List<Object> scalarCells() {
        return scalarCells;
    }

    /// Returns the bridge of a variable of a struct type; `null` for any other definition, and once retired.
    public @Nullable StructBridge structBridge() {
        return structBridge;
    }

    /// Returns the call site of a host function, which every unit that calls the function links to: a compatible
    /// redefinition retargets it (design 4.1).
    ///
    /// @throws IllegalStateException if the definition is not a function
    MutableCallSite callSite() {
        if (callSite == null) {
            throw new IllegalStateException("'" + record.path() + "' is not a function");
        }
        return callSite;
    }

    /// Returns whether an incompatible redefinition has replaced this definition.
    public boolean retired() {
        return retired;
    }

    void retire() {
        retired = true;
        structBridge = null;
    }

    /// Returns the names of the modules, installed or installing, that depend on this definition, in the order they
    /// registered.
    List<String> dependants() {
        return List.copyOf(dependants);
    }

    void addDependant(String moduleName) {
        dependants.add(moduleName);
    }

    void removeDependant(String moduleName) {
        dependants.remove(moduleName);
    }
}
