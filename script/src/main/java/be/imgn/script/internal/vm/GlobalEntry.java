package be.imgn.script.internal.vm;

import java.lang.invoke.MutableCallSite;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The VM-side state of one global definition of a VM (design 7.1): its record, the cell of a variable or the call
/// site of a host function, and the modules that depend on it. Used on the VM's thread only.
///
/// An entry is retired when an incompatible redefinition replaces its definition; the host's handles on a retired
/// variable refuse every use, so that the host never writes to a cell no code reads any more.
public final class GlobalEntry {

    private final DefinitionRecord record;
    private final @Nullable Object cell;
    private final @Nullable MutableCallSite callSite;
    private final Set<String> dependants = new LinkedHashSet<>();
    private boolean retired;

    GlobalEntry(DefinitionRecord record, @Nullable Object cell, @Nullable MutableCallSite callSite) {
        this.record = record;
        this.cell = cell;
        this.callSite = callSite;
    }

    public DefinitionRecord record() {
        return record;
    }

    /// Returns the cell of a variable.
    ///
    /// @throws IllegalStateException if the definition is not a variable
    public Object cell() {
        if (cell == null) {
            throw new IllegalStateException("'" + record.path() + "' is not a variable");
        }
        return cell;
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
