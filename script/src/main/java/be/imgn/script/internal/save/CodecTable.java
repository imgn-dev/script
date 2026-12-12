package be.imgn.script.internal.save;

import be.imgn.script.ValueCodec;
import be.imgn.script.internal.java.Supertypes;
import java.io.DataOutput;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;

/// The codecs an engine registers (milestone 7 design 8.1), in registration order, and the choice of the codec
/// of a Java object (K4). Immutable and thread-safe.
public final class CodecTable {

    /// The table of an engine that registers no codec.
    public static final CodecTable NONE = new CodecTable(List.of());

    /// `(ValueCodec, Object, DataOutput)Exception`: calls the codec's `write` and returns `null`, or returns
    /// the exception it threw, so that the writer reports it with the value's path without catching every
    /// exception in Java code.
    private static final MethodHandle GUARDED_WRITE = guardedWrite();

    /// Calls a [Callable] and returns `null`, or the exception it threw: how a save is read with codecs and
    /// converters (milestone 7 design K2, X10) without catching every exception in Java code.
    private static final GuardedCall GUARDED_CALL = guardedCall();

    private final List<Codec> codecs;

    /// Each codec by the class it is registered for. Looked up only, never iterated.
    private final Map<Class<?>, Codec> byClass = new HashMap<>();

    /// Creates the table of `codecs`, in registration order, each for a class of its own.
    ///
    /// @throws IllegalArgumentException if two codecs have one name or one class
    public CodecTable(List<Codec> codecs) {
        this.codecs = List.copyOf(codecs);
        // Looked up only, never iterated.
        var names = new HashMap<String, Codec>();
        for (var codec : this.codecs) {
            if (names.putIfAbsent(codec.name(), codec) != null) {
                throw new IllegalArgumentException("two codecs are named '" + codec.name() + "'");
            }
            if (byClass.putIfAbsent(codec.type(), codec) != null) {
                throw new IllegalArgumentException(
                        "two codecs are registered for " + codec.type().getName());
            }
        }
    }

    /// Returns the codecs, in registration order.
    public List<Codec> codecs() {
        return codecs;
    }

    /// Returns the codec registered for `type` itself, or `null` if there is none.
    public @Nullable Codec registeredFor(Class<?> type) {
        return byClass.get(type);
    }

    /// Returns the codec of an object of class `objectClass` (K4): the codec of the class, else of its nearest
    /// superclass that has one, else of its first interface that has one, breadth first, in the order in which
    /// the class model looks for a class's nearest declared supertype; `null` if none has one.
    public @Nullable Codec codecOf(Class<?> objectClass) {
        var own = byClass.get(objectClass);
        if (own != null || byClass.isEmpty()) {
            return own;
        }
        for (var supertype : Supertypes.of(objectClass)) {
            var inherited = byClass.get(supertype);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    private static MethodHandle guardedWrite() {
        try {
            var write = MethodHandles.publicLookup()
                    .findVirtual(
                            ValueCodec.class,
                            "write",
                            MethodType.methodType(void.class, Object.class, DataOutput.class));
            // ()Exception returning null, applied to the void result: (ValueCodec, Object, DataOutput)Exception.
            var returningNull = MethodHandles.filterReturnValue(write, MethodHandles.constant(Exception.class, null));
            // (Exception, ValueCodec, Object, DataOutput)Exception: returns the exception caught.
            var returningCaught = MethodHandles.dropArguments(
                    MethodHandles.identity(Exception.class), 1, ValueCodec.class, Object.class, DataOutput.class);
            return MethodHandles.catchException(returningNull, Exception.class, returningCaught);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the write method of codecs cannot be found", exception);
        }
    }

    /// Calls `call` and returns `null`, or the exception it threw; an [Error] propagates. What `call` computes it
    /// keeps itself: its own result is ignored.
    public static @Nullable Exception callGuarded(Callable<?> call) {
        return GUARDED_CALL.call(call);
    }

    private static GuardedCall guardedCall() {
        try {
            var call = MethodHandles.publicLookup()
                    .findVirtual(Callable.class, "call", MethodType.methodType(Object.class));
            // (Callable)Exception returning null, whatever the call returned.
            var returningNull = MethodHandles.filterReturnValue(
                    call, MethodHandles.dropArguments(MethodHandles.constant(Exception.class, null), 0, Object.class));
            // (Exception, Callable)Exception: returns the exception caught.
            var returningCaught =
                    MethodHandles.dropArguments(MethodHandles.identity(Exception.class), 1, Callable.class);
            var guarded = MethodHandles.catchException(returningNull, Exception.class, returningCaught);
            return MethodHandleProxies.asInterfaceInstance(GuardedCall.class, guarded);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the call method of callables cannot be found", exception);
        }
    }

    /// Calls a [Callable] and returns the exception it threw, `null` if none: a proxy of a method handle that
    /// catches it.
    @FunctionalInterface
    public interface GuardedCall {
        @Nullable
        Exception call(Callable<?> call);
    }

    /// A codec registered on an engine.
    ///
    /// @param name its name, which goes into saves
    /// @param type the class it is registered for
    /// @param codec the host's codec
    /// @param guardedWrite calls the codec's `write`, and returns `null`, or the exception it threw
    public record Codec(String name, Class<?> type, ValueCodec<?> codec, GuardedWrite guardedWrite) {

        /// Creates the entry of `codec`, named `name`, for `type`.
        public static Codec of(String name, Class<?> type, ValueCodec<?> codec) {
            var call = MethodHandleProxies.asInterfaceInstance(GuardedWrite.class, GUARDED_WRITE.bindTo(codec));
            return new Codec(name, type, codec, call);
        }

        /// Writes `value` to `output` with the codec, and returns `null`, or the exception the codec threw.
        public @Nullable Exception write(Object value, DataOutput output) {
            return guardedWrite.write(value, output);
        }
    }

    /// Calls a codec's `write` and returns the exception it threw, `null` if none: a proxy of a method handle
    /// that catches it, so that no Java code catches every exception.
    @FunctionalInterface
    public interface GuardedWrite {
        @Nullable
        Exception write(Object value, DataOutput output);
    }
}
