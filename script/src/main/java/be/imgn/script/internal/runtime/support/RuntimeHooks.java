package be.imgn.script.internal.runtime.support;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/// The test hooks of the runtime's counting code (milestone 5 design 13, plan refinement 5): the points where a test
/// counts the copies of storages, or injects a JVM `Error` to check that every sequence leaves storages consistent and
/// counts never too low (design 2.3, R8); and a smaller maximum length of arrays and lists (design 4.3) and number of
/// entries of maps (4.4), which a test reaches without allocating gigabytes; and the meter of a new metered VM, which
/// the limit sweep replaces with its own (milestone 8 design 16.2); and the clock of a new timed VM, which a test of
/// timing replaces (milestone 9 design 4.3).
///
/// In production no hook is ever installed: each hook point costs one test of a static field that stays `null`.
/// Tests install a hook for their own thread only, so that test classes running concurrently never see each other's
/// hooks. Generated code never calls this class: it is not on the allowlist, and runtime code reaches its points.
public final class RuntimeHooks {

    /// Reached before every allocation of a storage, of a storage's columns, of the pin stack's and the arena's
    /// arrays, of a function value and of an arena object's capture arrays.
    public static final String ALLOCATION = "allocation";

    /// Reached when a storage is copied (a detach), right before the copy is allocated, and when a function
    /// value is copied to the heap (a retain of a scoped value or of one that would saturate), before anything
    /// is allocated.
    public static final String COPY = "copy";

    /// Reached when a retain is called, before it changes anything.
    public static final String RETAIN = "retain";

    /// Reached when a release is called, before it changes anything.
    public static final String RELEASE = "release";

    /// Reached when a protection is called, before it changes anything.
    public static final String PROTECT = "protect";

    /// Reached when a `for var` loop pins a storage, before it changes anything.
    public static final String PIN = "pin";

    /// Reached when the pin stack is unwound, before it changes anything.
    public static final String UNWIND = "unwind";

    /// Reached when a scoped function value is pushed on the arena, before anything changes.
    public static final String SCOPED = "scoped";

    /// Reached once for each counted object a freezing copies (milestone 6 design 5.2), before the copy is
    /// allocated: the objects a function value passed to Java reaches.
    public static final String FREEZE = "freeze";

    /// Reached after each change the switch of a reload makes to the VM (milestone 7 design 11.5, phases 2 to
    /// 4), so that a test fails the reload after any of them and checks its rollback.
    public static final String RELOAD_SWITCH = "reload switch";

    /// Reached when the rollback of a failed reload begins, before it changes anything, so that a test fails the
    /// rollback itself.
    public static final String RELOAD_ROLLBACK = "reload rollback";

    /// Reached when the rollback of a transaction begins, before it changes anything (milestone 8 design TX8), so
    /// that a test fails the rollback itself.
    public static final String TRANSACTION_ROLLBACK = "transaction rollback";

    /// Reached before each step of the cascades of coroutine ends (milestone 10 design 3.3), so that a test cuts a
    /// cascade short.
    public static final String CASCADE = "cascade";

    /// Reached at each step of the end of a coroutine (milestone 10 design 3.3): as it begins, then, in each run of
    /// its steps, after its status changed, after its waiters and child were taken and after its frame was
    /// released, so that a test fails an end at any step.
    public static final String COROUTINE_END = "coroutine end";

    /// Reached in a coroutine's start once its first run suspended, before the coroutine joins the list (milestone
    /// 10 design 4.1).
    public static final String COROUTINE_START = "coroutine start";

    /// Reached for the work of a save, a restore and the round trip of a reload (milestone 7 design 4.3, FMT5,
    /// 5.13 "Bounded cost"), so that a test bounds that work by the size of the save rather than by the time it
    /// takes: once for each sequence the reader begins, each sequence the writer walks and each converted map key
    /// a restore hashes, and with a number of units, [#reach(String, long)], for the passes whose loops the input
    /// or the saved state controls otherwise: a character of a string read, written, hashed, compared or copied,
    /// an element read or written, an entry checked, a step of a walk.
    public static final String SAVE_WORK = "save work";

    /// Reached once by each build of a metered map's index from its live entries (milestone 8 design EB5), with the
    /// slots and entries its passes visit as units, [#reach(String, long)], so that a test bounds that work by the
    /// steps the build is charged rather than by the time it takes.
    public static final String MAP_INDEX_WORK = "map index work";

    /// Reached by each allocation of a map's index or of the scratch a metered map's index build lists its entries
    /// in, with the bytes of the array as units, [#reach(String, long)], so that a test compares them with what the
    /// allocation budget is charged.
    public static final String MAP_INDEX_ALLOCATION = "map index allocation";

    /// The hook of each thread that installed one; `null` while none is installed, which is always the case in
    /// production. Written only under the class's lock; [#reach(String)] reads it without the lock, which is safe:
    /// a thread that installed a hook sees its own write, and a stale value seen by another thread only sends it to
    /// [#hookOfCurrentThread()], which finds no hook for it under the lock.
    private static @Nullable Map<Thread, Hook> hooksByThread;

    private RuntimeHooks() {}

    /// Installs `hook` for the current thread, until [#remove()].
    ///
    /// @throws IllegalStateException if the current thread has a hook already
    public static synchronized void install(Hook hook) {
        var hooks = hooksByThread;
        if (hooks == null) {
            hooks = new HashMap<>();
            hooksByThread = hooks;
        }
        if (hooks.putIfAbsent(Thread.currentThread(), hook) != null) {
            throw new IllegalStateException("the current thread has a runtime hook already");
        }
    }

    /// Removes the current thread's hook, if it has one.
    public static synchronized void remove() {
        var hooks = hooksByThread;
        if (hooks == null) {
            return;
        }
        hooks.remove(Thread.currentThread());
        if (hooks.isEmpty()) {
            hooksByThread = null;
        }
    }

    /// Tells the current thread's hook, if it has one, that the runtime reached `point`; the hook may throw.
    public static void reach(String point) {
        if (hooksByThread != null) {
            reachInstalled(point);
        }
    }

    /// Tells the current thread's hook, if it has one, that the runtime reached `point` worth `units` units of
    /// work at once; the hook may throw.
    public static void reach(String point, long units) {
        if (hooksByThread != null) {
            reachInstalled(point, units);
        }
    }

    /// Returns the maximum length of an array or a list (milestone 5 design 4.3): `standard`, unless the current
    /// thread's hook sets a smaller one, so that a test reaches the limit without allocating gigabytes.
    public static int maximumLength(int standard) {
        if (hooksByThread == null) {
            return standard;
        }
        var hook = hookOfCurrentThread();
        return hook == null ? standard : hook.maximumLength(standard);
    }

    /// Returns the maximum number of entries of a map (milestone 5 design 4.4): `standard`, unless the current
    /// thread's hook sets a smaller one, so that a test reaches the limit without allocating gigabytes.
    public static int maximumMapEntries(int standard) {
        if (hooksByThread == null) {
            return standard;
        }
        var hook = hookOfCurrentThread();
        return hook == null ? standard : hook.maximumMapEntries(standard);
    }

    /// Returns the meter of a new VM of a metered engine: a new [Meter], unless the current thread's hook makes
    /// another (the limit sweep's, milestone 8 design 16.2).
    public static Meter newMeter() {
        if (hooksByThread == null) {
            return new Meter();
        }
        var hook = hookOfCurrentThread();
        return hook == null ? new Meter() : hook.newMeter();
    }

    /// Returns the clock of the timer of a new VM of a timed engine (milestone 9 design 4.3), in nanoseconds:
    /// `standard`, unless the current thread's hook gives another, so that a test controls the time it reads.
    public static LongSupplier clock(LongSupplier standard) {
        if (hooksByThread == null) {
            return standard;
        }
        var hook = hookOfCurrentThread();
        return hook == null ? standard : hook.clock(standard);
    }

    private static void reachInstalled(String point) {
        var hook = hookOfCurrentThread();
        if (hook != null) {
            hook.reached(point);
        }
    }

    private static void reachInstalled(String point, long units) {
        var hook = hookOfCurrentThread();
        if (hook != null) {
            hook.reached(point, units);
        }
    }

    private static synchronized @Nullable Hook hookOfCurrentThread() {
        var hooks = hooksByThread;
        return hooks == null ? null : hooks.get(Thread.currentThread());
    }

    /// What a test does at the hook points its thread reaches.
    @FunctionalInterface
    public interface Hook {

        /// Called at each hook point the thread reaches, one of the constants of [RuntimeHooks].
        void reached(String point);

        /// Called at a hook point the thread reaches worth `units` units of work at once: by default as
        /// [#reached(String)] once.
        default void reached(String point, long units) {
            reached(point);
        }

        /// Returns the maximum length of an array or a list for the thread: `standard` unless the test sets another.
        default int maximumLength(int standard) {
            return standard;
        }

        /// Returns the maximum number of entries of a map for the thread: `standard` unless the test sets another.
        default int maximumMapEntries(int standard) {
            return standard;
        }

        /// Returns the meter of a new VM of a metered engine that the thread creates: a new [Meter] unless the test
        /// makes another.
        default Meter newMeter() {
            return new Meter();
        }

        /// Returns the clock of the timer of a new VM of a timed engine that the thread creates: `standard` unless
        /// the test gives another.
        default LongSupplier clock(LongSupplier standard) {
            return standard;
        }
    }
}
