package be.imgn.script;

import be.imgn.script.internal.vm.GlobalScope;

/// An immutable snapshot of a VM's definitions, taken with [Vm#definitions()], against which
/// [Engine#compile(Source, VmDefinitions)] compiles on any thread.
///
/// A snapshot is opaque and thread-safe. It belongs to the engine of the VM it was taken from, and only that engine
/// compiles against it. It holds the definitions' names, kinds and types and the constants' values, but no variable's
/// value, so keeping it keeps no VM state alive.
///
/// @since 0.1.0
public final class VmDefinitions {

    private final Engine engine;
    private final GlobalScope scope;

    VmDefinitions(Engine engine, GlobalScope scope) {
        this.engine = engine;
        this.scope = scope;
    }

    Engine engine() {
        return engine;
    }

    GlobalScope scope() {
        return scope;
    }

    /// Returns a description of the snapshot with its number of definitions, for debugging.
    ///
    /// @return a description of this snapshot
    /// @since 0.1.0
    @Override
    public String toString() {
        return "VmDefinitions[definitions=" + scope.definitions().size() + "]";
    }
}
