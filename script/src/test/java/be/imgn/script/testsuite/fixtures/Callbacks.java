package be.imgn.script.testsuite.fixtures;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.ScriptTrap;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Java methods that take script functions as host functional interfaces (milestone 6 design 5.1): the static ones
/// call them at once, an instance keeps one to call later, as a host keeps a callback.
public final class Callbacks {

    private CallbackFixtures.@Nullable Callback stored;

    /// Creates an object with no stored callback.
    public Callbacks() {}

    /// Runs `callback` at once.
    public static void runNow(CallbackFixtures.Callback callback) {
        callback.run();
    }

    /// Returns what `check` says of `value`.
    public static boolean check(CallbackFixtures.IntCheck check, int value) {
        return check.test(value);
    }

    /// Visits `(1, 2, 3)`, then `(4, 5, 6)`.
    public static void visitAll(CallbackFixtures.PositionVisitor visitor) {
        visitor.visit(new CallbackFixtures.Spot(1, 2, 3));
        visitor.visit(new CallbackFixtures.Spot(4, 5, 6));
    }

    /// Returns what `shift` gives for `(1, 2, 3)` and `steps`.
    public static CallbackFixtures.Spot shifted(CallbackFixtures.PositionShift shift, int steps) {
        return shift.shift(new CallbackFixtures.Spot(1, 2, 3), steps);
    }

    /// Runs `callback`, and returns whether it ran without a trap: a trap is caught, as a host catches one.
    public static boolean runCatching(CallbackFixtures.Callback callback) {
        try {
            callback.run();
            return true;
        } catch (ScriptTrap _) {
            return false;
        }
    }

    /// Returns which overload ran: `int check`.
    public static String choose(CallbackFixtures.IntCheck check) {
        return "int check";
    }

    /// Returns which overload ran: `callback`.
    public static String choose(CallbackFixtures.Callback callback) {
        return "callback";
    }

    /// Returns `operator` applied to `value`: `applyAsLong(long)` maps to `fn(i64) -> i64`.
    public static long applyLong(LongUnaryOperator operator, long value) {
        return operator.applyAsLong(value);
    }

    /// Does nothing; no script can call it: its parameter's method takes a `double`, which no script type maps to.
    public static void refuseDouble(DoubleUnaryOperator operator) {}

    /// Does nothing; no script can call it: its parameter has two abstract methods.
    public static void refuseTwoMethods(CallbackFixtures.TwoMethods methods) {}

    /// Does nothing; no script can call it: its parameter's method takes an `Object` after erasure, which the engine
    /// does not declare.
    public static void refusePredicate(Predicate<Creature> predicate) {}

    /// Keeps `callback`, which [#runStored()] runs later.
    public void store(CallbackFixtures.Callback callback) {
        stored = callback;
    }

    /// Runs the callback [#store(CallbackFixtures.Callback)] kept; does nothing if there is none.
    public void runStored() {
        var callback = stored;
        if (callback != null) {
            callback.run();
        }
    }

    /// Returns what `producer` gives.
    public String produce(CallbackFixtures.Producer producer) {
        return producer.get();
    }
}
