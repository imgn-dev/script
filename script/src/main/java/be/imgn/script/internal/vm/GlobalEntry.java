package be.imgn.script.internal.vm;

import be.imgn.script.internal.runtime.support.ModuleIndex;
import java.lang.invoke.MutableCallSite;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The VM-side state of one global definition of a VM (design 7.1): its record, the cell of a variable or the call
/// site of a function, and the modules that depend on it. Used on the VM's thread only.
///
/// The definition of a path a module publishes or replaces (milestone 6 design 7.2, 7.3) is an entry too: a
/// published function's call site, which every call through the path links to, targets the module's function,
/// and a published variable not of a struct type holds the module's own cell. A replacement keeps the entry and
/// its call site, retargets it to the replacing module's function and changes the record's owner, so that the
/// code linked before follows.
///
/// A variable of a struct type has one cell per scalar instead of one cell, and the bridge through which the host
/// reads and writes it (milestone 4 design 7.6, 8.3).
///
/// An entry is retired when an incompatible redefinition replaces its definition, or a reload changes or removes
/// the publication (milestone 7 design 11.2); the host's handles on a retired variable refuse every use, so that
/// the host never writes to a cell no code reads any more. Retiring drops the bridge of a struct variable, the
/// only reference to its unit, so that the unit unloads.
public final class GlobalEntry {

    private DefinitionRecord record;
    private final @Nullable Object cell;
    private final List<Object> scalarCells;
    private @Nullable StructBridge structBridge;
    private final @Nullable MutableCallSite callSite;
    private final Set<String> dependants = new LinkedHashSet<>();
    private @Nullable String retiredBy;

    /// The index of the module that publishes the path (milestone 8 plan refinement 17), written with the record,
    /// [ModuleIndex#NONE] for a host definition or once retired; the slot of the path's value holds it.
    private final ModuleIndex publisherIndex;

    GlobalEntry(
            DefinitionRecord record, @Nullable Object cell, @Nullable MutableCallSite callSite, int publisherIndex) {
        this.record = record;
        this.publisherIndex = new ModuleIndex(publisherIndex);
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
        this.publisherIndex = new ModuleIndex(ModuleIndex.NONE);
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
    public MutableCallSite callSite() {
        if (callSite == null) {
            throw new IllegalStateException("'" + record.path() + "' is not a function");
        }
        return callSite;
    }

    /// Makes `newRecord`, the same definition with another owner (milestone 6 design 7.3) or with the signature
    /// a reload's new version states (milestone 7 design 11.2), this entry's record.
    void replaceRecord(DefinitionRecord newRecord, int newPublisherIndex) {
        record = newRecord;
        publisherIndex.set(newPublisherIndex);
    }

    /// Returns the holder of the index of the module that publishes the path (milestone 8 plan refinement 17),
    /// which the slot of the path's value reads.
    public ModuleIndex publisherIndex() {
        return publisherIndex;
    }

    /// Returns whether the definition is a function, which has a call site.
    public boolean isFunction() {
        return callSite != null;
    }

    /// Returns whether an incompatible redefinition has replaced this definition, or a reload changed or removed
    /// it.
    public boolean retired() {
        return retiredBy != null;
    }

    /// Returns what retired this definition, as messages say it: `an incompatible redefinition` or `a reload`;
    /// `null` while it is live.
    public @Nullable String retiredBy() {
        return retiredBy;
    }

    /// Retires this definition; `cause` is what [#retiredBy()] then returns.
    void retire(String cause) {
        retiredBy = cause;
        structBridge = null;
        publisherIndex.set(ModuleIndex.NONE);
    }

    /// Returns the names of the modules, installed or installing, that depend on this definition, in the order they
    /// registered.
    public List<String> dependants() {
        return List.copyOf(dependants);
    }

    /// Returns what of this entry may change: its record, bridge, retirement and dependants, which a reload's
    /// journal records (milestone 7 design 11.5).
    State state() {
        return new State(record, structBridge, retiredBy, List.copyOf(dependants), publisherIndex.value());
    }

    /// Puts back `former`, what [#state()] returned before a reload changed this entry.
    void reinstate(State former) {
        record = former.record();
        structBridge = former.structBridge();
        retiredBy = former.retiredBy();
        publisherIndex.set(former.publisherIndex());
        dependants.clear();
        dependants.addAll(former.dependants());
    }

    void addDependant(String moduleName) {
        dependants.add(moduleName);
    }

    void removeDependant(String moduleName) {
        dependants.remove(moduleName);
    }

    /// What of an entry may change, as [#state()] records it.
    ///
    /// @param record its record
    /// @param structBridge the bridge of a variable of a struct type, `null` for any other definition and once
    ///     retired
    /// @param retiredBy what retired it, `null` while it is live
    /// @param dependants the modules that depend on it, in the order they registered
    /// @param publisherIndex the index of the module that publishes it
    record State(
            DefinitionRecord record,
            @Nullable StructBridge structBridge,
            @Nullable String retiredBy,
            List<String> dependants,
            int publisherIndex) {}
}
