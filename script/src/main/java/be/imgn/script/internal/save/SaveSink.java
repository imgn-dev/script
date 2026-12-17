package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.Subscription;
import java.util.List;

/// What the decoder of a save delivers, in file order, once each part is read and checked (milestone 7 design
/// 6.3): the one decoder reads every save, `parse` into a sink that keeps the module directory, `restore` into one
/// that builds objects. Nothing reaches a sink before the checks of what it receives passed: the schema whole, each
/// sequence's columns, each object's references (backward, typed), so a sink never sees a malformed part, though
/// a later part may still fail and end the decoding.
///
/// The order: [#schema(SavedSchema)]; [#modules(List)]; [#hostVariables(List)]; the Java table, each entry
/// [#codecValue(int, int, byte[])] or [#enumConstant(int, int, String)], all before any object; the objects in
/// post-order, each [#beginList(int, int, boolean, int)], [#beginMap(int, int, boolean, int)],
/// [#beginFunction(int, int)] or [#beginSubscription(int, boolean, int, int)], then the sequences of its content
/// ([SequenceListener]), then [#endObject(int)]; every object it refers to has ended before; the roots, each
/// [#moduleVariable(int, int)] or [#hostVariable(int)] followed by the sequence of its one value; each
/// [#registryList(int, int[])]; [#generator(long)]; each host array, [#beginHostArray(String, int)] and its
/// columns; [#coroutineClock(double, long, int, int)] and each coroutine, [#coroutine(int, SavedCoroutineEntry)]
/// followed by
/// its values; and [#end()].
///
/// Every method but [#modules(List)] and the two of a reload's round trip ignores what it receives, so that an
/// implementation overrides what it needs.
public interface SaveSink extends SequenceListener {

    /// Receives the schema, before anything else.
    default void schema(SavedSchema schema) {}

    /// Receives the modules, in position order.
    void modules(List<SavedModule> modules);

    /// Receives the writable host variables, in the file's order.
    default void hostVariables(List<SavedHostVariable> hostVariables) {}

    /// Receives the Java table entry `index`: a value the codec of index `codec` wrote as `block`.
    default void codecValue(int index, int codec, byte[] block) {}

    /// Receives the Java table entry `index`: the constant `name` of the enum class of index `enumClass`.
    default void enumConstant(int index, int enumClass, String name) {}

    /// Begins the object `index`: an array or a list of type `type`, its immortal flag, and `length` elements,
    /// one sequence.
    default void beginList(int index, int type, boolean immortal, int length) {}

    /// Begins the object `index`: a map of type `type`, its immortal flag, and `count` entries, the sequence of
    /// their keys, then of their values, in insertion order; the keys are distinct (V9).
    default void beginMap(int index, int type, boolean immortal, int count) {}

    /// Begins the object `index`: a function value of the function `function`, then one sequence of one value per
    /// logical capture of a lambda, in capture order.
    default void beginFunction(int index, int function) {}

    /// Begins the object `index`: a subscription, cancelled, or active on the event `event`, owned by the module
    /// of position `owner`, then the sequence of its one handler, of the event's handler type.
    default void beginSubscription(int index, boolean active, int event, int owner) {}

    /// Ends the object `index`.
    default void endObject(int index) {}

    /// Begins the value of the variable `variable` of the module of position `module`: a sequence of one value.
    default void moduleVariable(int module, int variable) {}

    /// Begins the value of the host variable `hostVariable`, one marked saved: a sequence of one value.
    default void hostVariable(int hostVariable) {}

    /// Receives the registry list of the event `event`: its active subscriptions, object indices in dispatch
    /// order.
    default void registryList(int event, int[] subscriptions) {}

    /// Receives the generator's state, if the save holds one.
    default void generator(long state) {}

    /// Receives the offset of the section of the generator's state, once it is read, and whether the save holds
    /// a state: a save of a VM of an engine without the built-in generator holds none.
    default void generatorSection(int offset, boolean holdsState) {}

    /// Begins the host array `name` of length `length`; its columns follow.
    default void beginHostArray(String name, int length) {}

    /// Receives the `i32` column `name` of the host array begun last.
    default void hostColumn(String name, int[] values) {}

    /// Receives the `i64` column `name` of the host array begun last.
    default void hostColumn(String name, long[] values) {}

    /// Receives the `f32` column `name` of the host array begun last.
    default void hostColumn(String name, float[] values) {}

    /// Receives the `bool` column `name` of the host array begun last.
    default void hostColumn(String name, boolean[] values) {}

    /// Receives the clock, the tick and the ticks per second of the VM's scheduler (milestone 10 design 6.1), 0 for
    /// a clock in seconds, and the offset of the section's content: 0, 0 and 0 in version 1, and 0 ticks per second
    /// in version 2.
    default void coroutineClock(double clock, long tick, int ticksPerSecond, int offset) {}

    /// Begins the entry `entry` of `COROUTINES`, `header` as read and checked: for a suspended one, the sequences of
    /// its live variables follow, each after [#coroutineVariable(int, int)]; for one with a result, its sequence
    /// follows, after [#coroutineResult(int)].
    default void coroutine(int entry, SavedCoroutineEntry header) {}

    /// Begins the value of the frame variable `variable`, a position among its function's frame variables, of the
    /// suspended entry `entry`: a sequence of one value.
    default void coroutineVariable(int entry, int variable) {}

    /// Begins the result of the entry `entry`, an owned child that finished: a sequence of one value.
    default void coroutineResult(int entry) {}

    /// Receives the Java table entry `index` of a reload's round trip: `object`, passed by identity (plan
    /// refinement 9). Only a reload's sinks read such bytes.
    ///
    /// @throws IllegalStateException for any other sink
    default void identityValue(int index, Object object) {
        throw new IllegalStateException("this sink reads no bytes of a reload's round trip");
    }

    /// Receives, after the handler of the active subscription `index` of a reload's round trip, the subscription
    /// it is, kept by identity (plan refinement 9). Only a reload's sinks read such bytes.
    ///
    /// @throws IllegalStateException for any other sink
    default void subscriptionIdentity(int index, Subscription subscription) {
        throw new IllegalStateException("this sink reads no bytes of a reload's round trip");
    }

    /// Ends the save: everything was read and checked.
    default void end() {}
}
