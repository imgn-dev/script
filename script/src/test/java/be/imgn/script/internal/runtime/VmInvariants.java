package be.imgn.script.internal.runtime;

import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The test oracle of value semantics (milestone 5 design 13, plan refinements 4 and 7): it recounts a VM's storages
/// from its roots with [VmCounts#count(List)] and checks the counters against what it found.
///
/// - [#check(Vm)], after a call from the host: each reachable mortal storage's `holders` equals its counted
///   references, each immortal one's is [Integer#MAX_VALUE], `pins` and `lends` are 0, the pin stack is empty, each
///   installation's empty storage is immortal and empty, and no storage reaches itself. When the counts are dirty (an
///   `Error` or a trap left them too high, until the next host entry recounts), `holders` need only be at least the
///   references found.
/// - [#checkMidCall(Vm)], between statements of a running script: each storage's `holders` is at least its
///   references from the roots plus the pin stack's counting protections of it (counted locals are invisible from
///   here), `pins` and `lends` are the numbers of the pin stack's pins and loans of it, and no storage reaches
///   itself.
///
/// A failure throws an [AssertionError] that names each storage by its path from its root.
public final class VmInvariants {

    private VmInvariants() {}

    /// Checks `vm` after a call from the host, as the class comment says.
    ///
    /// @throws AssertionError if an invariant does not hold
    public static void check(Vm vm) {
        checkState(stateOf(ApiAccess.factory().runtimeOf(vm)));
    }

    /// Checks `vm` from inside a call, as the class comment says.
    ///
    /// @throws AssertionError if an invariant does not hold
    public static void checkMidCall(Vm vm) {
        checkStateMidCall(stateOf(ApiAccess.factory().runtimeOf(vm)));
    }

    /// Returns whether the counts of `vm` may be too high, until its next outermost host entry recounts them.
    public static boolean countsDirty(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).entryState().countsDirty();
    }

    /// Checks `state` as [#check(Vm)] checks a VM's.
    static void checkState(State state) {
        var violations = new ArrayList<String>();
        if (state.pinStack().depth() != 0) {
            violations.add("the pin stack holds " + state.pinStack().depth() + " entries between host calls");
        }
        var counted = VmCounts.count(state.roots());
        for (var found : counted) {
            checkHolders(found.storage(), found.references(), state.countsDirty(), found.path(), violations);
            checkPinsAndLends(found.storage(), 0, 0, found.path(), violations);
        }
        for (var empty : state.emptyStorages()) {
            if (!empty.isImmortal() || empty.length() != 0 || empty.holders() != Integer.MAX_VALUE) {
                violations.add("an empty storage of shape " + empty.shape().descriptor() + " is no longer the empty "
                        + "storage: length " + empty.length() + ", holders " + empty.holders());
            }
        }
        checkAcyclic(startsOf(counted, state.pinStack()), pathsOf(counted), violations);
        failOn(violations);
    }

    /// Checks `state` as [#checkMidCall(Vm)] checks a VM's.
    static void checkStateMidCall(State state) {
        var violations = new ArrayList<String>();
        var counted = VmCounts.count(state.roots());
        var references = new LinkedHashMap<ColumnStorage, Integer>();
        var paths = pathsOf(counted);
        for (var found : counted) {
            references.put(found.storage(), found.references());
        }
        var pinStack = state.pinStack();
        var pins = new HashMap<ColumnStorage, Integer>();
        var lends = new HashMap<ColumnStorage, Integer>();
        for (var index = 0; index < pinStack.depth(); index++) {
            if (pinStack.storageAt(index) instanceof ColumnStorage storage) {
                var kind = pinStack.kindAt(index);
                switch (kind) {
                    case PinStack.COUNTING -> references.merge(storage, 1, Integer::sum);
                    case PinStack.LENDING -> lends.merge(storage, 1, Integer::sum);
                    case PinStack.PINNING -> pins.merge(storage, 1, Integer::sum);
                    default -> violations.add("entry " + index + " of the pin stack has the unknown kind " + kind);
                }
                references.putIfAbsent(storage, 0);
                paths.putIfAbsent(storage, "the storage of entry " + index + " of the pin stack");
            }
        }
        for (var entry : references.entrySet()) {
            var storage = entry.getKey();
            var path = paths.getOrDefault(storage, "?");
            checkHolders(storage, entry.getValue(), true, path, violations);
            checkPinsAndLends(storage, pins.getOrDefault(storage, 0), lends.getOrDefault(storage, 0), path, violations);
        }
        checkAcyclic(List.copyOf(references.keySet()), paths, violations);
        failOn(violations);
    }

    /// Checks the holders of `storage`, which `references` counted references hold: exactly, or at least that many if
    /// `atLeast`; [Integer#MAX_VALUE] if it is immortal.
    private static void checkHolders(
            ColumnStorage storage, int references, boolean atLeast, String path, List<String> violations) {
        if (storage.isImmortal()) {
            if (storage.holders() != Integer.MAX_VALUE) {
                violations.add(path + ": immortal with holders " + storage.holders());
            }
            return;
        }
        var wrong = atLeast ? storage.holders() < references : storage.holders() != references;
        if (wrong) {
            var expected = atLeast ? "at least " + references : String.valueOf(references);
            violations.add(path + ": holders " + storage.holders() + ", expected " + expected);
        }
    }

    private static void checkPinsAndLends(
            ColumnStorage storage, int pins, int lends, String path, List<String> violations) {
        if (storage.pins() != pins || storage.lends() != lends) {
            violations.add(path + ": pins " + storage.pins() + " and lends " + storage.lends() + ", expected " + pins
                    + " and " + lends);
        }
    }

    /// Adds a violation for each storage reachable from `starts` that reaches itself: a depth-first walk with an
    /// explicit stack, which finds an element on the path it is walking.
    private static void checkAcyclic(
            List<ColumnStorage> starts, Map<ColumnStorage, String> paths, List<String> violations) {
        // Looked up only, never iterated.
        var finished = new HashSet<ColumnStorage>();
        var onPath = new HashSet<ColumnStorage>();
        for (var start : starts) {
            if (!finished.contains(start)) {
                walkFrom(start, finished, onPath, paths, violations);
            }
        }
    }

    private static void walkFrom(
            ColumnStorage start,
            Set<ColumnStorage> finished,
            Set<ColumnStorage> onPath,
            Map<ColumnStorage, String> paths,
            List<String> violations) {
        var stack = new ArrayDeque<Visit>();
        stack.push(new Visit(start, childrenOf(start).iterator()));
        onPath.add(start);
        while (!stack.isEmpty()) {
            var visit = stack.peek();
            if (!visit.children().hasNext()) {
                stack.pop();
                onPath.remove(visit.storage());
                finished.add(visit.storage());
                continue;
            }
            var child = visit.children().next();
            if (onPath.contains(child)) {
                violations.add(paths.getOrDefault(child, "a storage") + ": reaches itself");
            } else if (!finished.contains(child)) {
                stack.push(new Visit(child, childrenOf(child).iterator()));
                onPath.add(child);
            }
        }
    }

    /// Returns the storages the first `length` entries of the collection columns of `storage` hold.
    private static List<ColumnStorage> childrenOf(ColumnStorage storage) {
        var children = new ArrayList<ColumnStorage>();
        var shape = storage.shape();
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = storage.referenceColumn(shape.collectionColumn(index));
            for (var entry = 0; entry < storage.length(); entry++) {
                if (column[entry] instanceof ColumnStorage child) {
                    children.add(child);
                }
            }
        }
        return children;
    }

    private static List<ColumnStorage> startsOf(List<VmCounts.CountedStorage> counted, PinStack pinStack) {
        var starts = new ArrayList<ColumnStorage>();
        for (var found : counted) {
            starts.add(found.storage());
        }
        for (var index = 0; index < pinStack.depth(); index++) {
            if (pinStack.storageAt(index) instanceof ColumnStorage storage) {
                starts.add(storage);
            }
        }
        return starts;
    }

    private static Map<ColumnStorage, String> pathsOf(List<VmCounts.CountedStorage> counted) {
        // Looked up only, never iterated.
        var paths = new HashMap<ColumnStorage, String>();
        for (var found : counted) {
            paths.put(found.storage(), found.path());
        }
        return paths;
    }

    private static void failOn(List<String> violations) {
        if (!violations.isEmpty()) {
            throw new AssertionError("the VM's counts are wrong:\n  " + String.join("\n  ", violations));
        }
    }

    /// Returns the state of `runtime` the checks read.
    static State stateOf(VmRuntime runtime) {
        var loaders = new ArrayList<ScriptClassLoader>(runtime.unitLoaders());
        loaders.addAll(runtime.snippets().cachedLoaders());
        var emptyStorages = new ArrayList<ColumnStorage>();
        for (var loader : loaders) {
            for (var entry : loader.linkageTable()) {
                if (entry instanceof ColumnStorage storage && storage.isImmortal()) {
                    emptyStorages.add(storage);
                }
            }
        }
        var entryState = runtime.entryState();
        return new State(runtime.countRoots(), entryState.pinStack(), entryState.countsDirty(), emptyStorages);
    }

    /// What the checks read of a VM.
    ///
    /// @param roots the counted references outside storages
    /// @param pinStack the VM's pin stack
    /// @param countsDirty whether the counts may be too high until the next host entry
    /// @param emptyStorages the empty storages of the installed units
    record State(List<VmCounts.Root> roots, PinStack pinStack, boolean countsDirty, List<ColumnStorage> emptyStorages) {

        State {
            roots = List.copyOf(roots);
            emptyStorages = List.copyOf(emptyStorages);
        }
    }

    /// A storage the walk of [#checkAcyclic] is in, and its children not yet walked.
    private record Visit(ColumnStorage storage, Iterator<ColumnStorage> children) {}
}
