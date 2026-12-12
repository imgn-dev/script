package be.imgn.script.internal.save;

import be.imgn.script.internal.semantics.Type;

/// A counted object or subscription the writer's walk met (milestone 7 design 4.6): a storage, a function value
/// written as an object, or a subscription, with its static type, the path by which the walk first met it, and
/// its index once its walk is complete (post-order, FMT7).
final class WalkedObject {

    /// The index of an object whose walk is in progress.
    static final int IN_PROGRESS = -1;

    private final Object object;
    private final Type type;
    private final LeafPath origin;
    private final int originEntry;
    private int index = IN_PROGRESS;

    WalkedObject(Object object, Type type, LeafPath origin, int originEntry) {
        this.object = object;
        this.type = type;
        this.origin = origin;
        this.originEntry = originEntry;
    }

    Object object() {
        return object;
    }

    /// Returns the static type of the reference by which the walk first met it.
    Type type() {
        return type;
    }

    /// Returns its index among the objects, or [#IN_PROGRESS] while its walk is.
    int index() {
        return index;
    }

    void complete(int objectIndex) {
        index = objectIndex;
    }

    /// Returns the path by which the walk first met it.
    String path() {
        return origin.of(originEntry);
    }
}
