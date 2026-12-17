package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.save.evolution.Answer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What a [Migration] answers to a [Mismatch] (milestone 7 design 9.5). Each mismatch documents the answers it
/// accepts; any other answer counts as [#fail()], and the failure says so.
///
/// `replace` and `convert` work on **scalar host values** only, as `Vm.call` boxes them: an `Integer`, a `Long`, a
/// `Float`, a `Boolean`, a `String`, an object of a Java type, or `null` for a nullable type. Structs, sum types and
/// collections are not accepted: a host rebuilds compound state with `reset`, or with an exported function it
/// calls after the restore.
///
/// Instances are immutable.
///
/// @since 0.1.0
public final class Resolution {

    private static final Resolution FAIL = new Resolution(Answer.of(Answer.Kind.FAIL));
    private static final Resolution ACCEPT = new Resolution(Answer.of(Answer.Kind.ACCEPT));
    private static final Resolution DROP = new Resolution(Answer.of(Answer.Kind.DROP));
    private static final Resolution RESET = new Resolution(Answer.of(Answer.Kind.RESET));
    private static final Resolution UNAVAILABLE = new Resolution(Answer.of(Answer.Kind.UNAVAILABLE));
    private static final Resolution CANCEL = new Resolution(Answer.of(Answer.Kind.CANCEL));

    private final Answer answer;

    private Resolution(Answer answer) {
        this.answer = answer;
    }

    /// Fails: the mismatch is reported, and restoring throws [StateMismatchException] once every mismatch was
    /// asked. The default answer.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution fail() {
        return FAIL;
    }

    /// Accepts a [Mismatch.LambdaSubstituted]: the saved lambda binds to the edited one.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution accept() {
        return ACCEPT;
    }

    /// Drops what is missing: a module's state, a variable's, a host variable's, a field's or a host array's
    /// contents are not restored; for the keys of a map that a conversion made equal, the later entry is dropped;
    /// a missing type is gone, so each holder whose saved type mentions it is asked about its own type change.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution drop() {
        return DROP;
    }

    /// Resets what changed: a module variable runs its initialiser, a field takes its default or its type's zero
    /// value, a host variable keeps the host's value, a changed coroutine function's saved coroutines restart.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution reset() {
        return RESET;
    }

    /// Renames what is missing: the saved module, variable, host variable, type, field, variant, event or named
    /// function goes to the current one named `currentName`. A module is named whole (`undead.skeleton`); a type
    /// as outside every module (`combat.Hit`, `undead.skeleton.Bone`); a function by its name in its module
    /// (`heal`, `Hit.total`), of the same type, and the lambdas inside it follow it.
    ///
    /// @param currentName the current name
    /// @return the resolution
    /// @throws NullPointerException if `currentName` is `null`
    /// @since 0.1.0
    public static Resolution rename(String currentName) {
        requireNonNull(currentName, "currentName");
        return new Resolution(new Answer(Answer.Kind.RENAME, currentName, null, null, null));
    }

    /// Replaces the value: a new field's value, a value of a missing codec or enum constant, or a rejected value
    /// becomes `value`, a scalar host value. A replacement of a missing codec's or enum constant's values is
    /// checked at each position that holds one: where its class, or `null` where the type is not nullable, does
    /// not fit, the value is a [Mismatch.ValueRejected], whose replacement must fit.
    ///
    /// @param value the value, `null` for a nullable type
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution replace(@Nullable Object value) {
        return new Resolution(new Answer(Answer.Kind.REPLACE, null, null, value, null));
    }

    /// Converts each value of a variable, host variable or field whose scalar type changed with `converter`, which
    /// receives the saved value as a scalar host value and returns the current one. It runs once per value; an
    /// exception it throws, or a result the place cannot hold, makes the value a [Mismatch.ValueRejected].
    ///
    /// @param converter the converter
    /// @return the resolution
    /// @throws NullPointerException if `converter` is `null`
    /// @since 0.1.0
    public static Resolution convert(Function<@Nullable Object, @Nullable Object> converter) {
        requireNonNull(converter, "converter");
        return new Resolution(new Answer(Answer.Kind.CONVERT, null, null, null, converter));
    }

    /// Rebinds the values of a missing function to the named function `function` of the module `module`, of the
    /// same type; their captures are dropped, and the lambdas inside the missing function do not follow.
    ///
    /// @param module the current module's name
    /// @param function the function's name
    /// @return the resolution
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public static Resolution rebind(String module, String function) {
        requireNonNull(module, "module");
        requireNonNull(function, "function");
        return new Resolution(new Answer(Answer.Kind.REBIND, function, module, null, null));
    }

    /// Makes the values of a missing function unavailable: they load, and calling one traps with `function
    /// unavailable`.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution unavailable() {
        return UNAVAILABLE;
    }

    /// Cancels: the subscriptions whose handler is a missing function, or that are active on a missing event,
    /// load cancelled; other holders of a missing function's values get unavailable values; the saved coroutines of
    /// a changed coroutine function load cancelled.
    ///
    /// @return the resolution
    /// @since 0.1.0
    public static Resolution cancel() {
        return CANCEL;
    }

    /// Returns what the resolution says, for the matcher.
    Answer answer() {
        return answer;
    }

    /// Returns a description of this resolution, such as `Resolution.rename("health")`.
    ///
    /// @return a description of this resolution
    /// @since 0.1.0
    @Override
    public String toString() {
        return "Resolution." + answer.text();
    }
}
