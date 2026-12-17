package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import org.jspecify.annotations.Nullable;

/// Creates the traps the runtime library throws.
final class Traps {

    private Traps() {}

    static ScriptTrap integerDivisionByZero() {
        return ApiAccess.factory().newScriptTrap(TrapKind.INTEGER_DIVISION_BY_ZERO);
    }

    static ScriptTrap integerOverflow() {
        return ApiAccess.factory().newScriptTrap(TrapKind.INTEGER_OVERFLOW);
    }

    static ScriptTrap indexOutOfBounds() {
        return ApiAccess.factory().newScriptTrap(TrapKind.INDEX_OUT_OF_BOUNDS);
    }

    static ScriptTrap invalidArgument() {
        return ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
    }

    static ScriptTrap conversionOutOfRange() {
        return ApiAccess.factory().newScriptTrap(TrapKind.CONVERSION_OUT_OF_RANGE);
    }

    static ScriptTrap collectionModifiedDuringIteration() {
        return ApiAccess.factory().newScriptTrap(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
    }

    static ScriptTrap collectionBorrowed() {
        return ApiAccess.factory().newScriptTrap(TrapKind.COLLECTION_BORROWED);
    }

    static ScriptTrap collectionTooLarge() {
        return ApiAccess.factory().newScriptTrap(TrapKind.COLLECTION_TOO_LARGE);
    }

    static ScriptTrap keyNotFound() {
        return ApiAccess.factory().newScriptTrap(TrapKind.KEY_NOT_FOUND);
    }

    /// Returns a `java exception` trap caused by `exception`, whose script frames are those of the stack where it is
    /// created.
    static ScriptTrap javaException(Exception exception) {
        return ApiAccess.factory().newScriptTrapAtCaller(TrapKind.JAVA_EXCEPTION, exception);
    }

    /// Returns a `call depth exceeded` trap caused by `overflow`, whose script frames are those of the stack
    /// where it is created.
    static ScriptTrap callDepthExceeded(StackOverflowError overflow) {
        return ApiAccess.factory().newScriptTrapAtCaller(TrapKind.CALL_DEPTH_EXCEEDED, overflow);
    }

    /// Returns the trap of a call that exceeded `budget`, the execution budget granted to `owner`, `null` for none.
    static ScriptTrap executionBudgetExceeded(long budget, @Nullable String owner) {
        return ApiAccess.factory().newLimitTrap(TrapKind.EXECUTION_BUDGET_EXCEEDED, budget, owner);
    }

    /// Returns the trap of a write that would have made the VM's size exceed `limit`, in a call whose budget was
    /// granted to `owner`, `null` for none.
    static ScriptTrap vmSizeExceeded(long limit, @Nullable String owner) {
        return ApiAccess.factory().newLimitTrap(TrapKind.VM_SIZE_EXCEEDED, limit, owner);
    }

    /// Returns the trap of a call that exceeded `budget`, the allocation budget granted to `owner`, `null` for none.
    static ScriptTrap allocationBudgetExceeded(long budget, @Nullable String owner) {
        return ApiAccess.factory().newLimitTrap(TrapKind.ALLOCATION_BUDGET_EXCEEDED, budget, owner);
    }

    /// Returns the trap of an array, a list or a map that would have been longer than `limit`, the longest a
    /// metered VM's limits allow.
    static ScriptTrap collectionLimitExceeded(int limit) {
        return ApiAccess.factory().newLimitTrap(TrapKind.COLLECTION_TOO_LARGE, limit, null);
    }

    /// Returns the trap of a subscription its module could not own, owning `limit` already, the most a metered VM's
    /// limits allow (milestone 8 design AL7).
    static ScriptTrap tooManySubscriptions(int limit) {
        return ApiAccess.factory().newLimitTrap(TrapKind.TOO_MANY_SUBSCRIPTIONS, limit, null);
    }

    /// Returns the trap of a coroutine its starting module could not have started, having started `limit` live
    /// ones already, the most a metered VM's limits allow (milestone 10 design 7.2).
    static ScriptTrap tooManyCoroutines(int limit) {
        return ApiAccess.factory().newLimitTrap(TrapKind.TOO_MANY_COROUTINES, limit, null);
    }

    /// Returns the trap of a string that would have been longer than `limit`, the longest a metered VM's limits
    /// allow.
    static ScriptTrap stringTooLarge(int limit) {
        return ApiAccess.factory().newLimitTrap(TrapKind.STRING_TOO_LARGE, limit, null);
    }

    /// Returns the counted trap of a call depth beyond `limit`.
    static ScriptTrap callDepthLimitExceeded(int limit) {
        return ApiAccess.factory().newLimitTrap(TrapKind.CALL_DEPTH_EXCEEDED, limit, null);
    }

    static ScriptTrap javaReturnedNull() {
        return ApiAccess.factory().newScriptTrap(TrapKind.JAVA_RETURNED_NULL);
    }

    /// Returns the `function unavailable` trap of a call through a function value of the module `moduleName`, whose
    /// installation failed (milestone 6 design 2.5): its script frames are those of the stack where it is created,
    /// the caller's, but it names that module. A retired slot's target calls it.
    static ScriptTrap functionUnavailable(String moduleName) {
        return ApiAccess.factory().newScriptTrap(TrapKind.FUNCTION_UNAVAILABLE, moduleName);
    }

    /// Returns the `module disabled` trap of a call into the module `moduleName`, which the host disabled
    /// (milestone 8 design FI3): its script frames are the caller's, but it names that module. A disabled
    /// module's slots and call sites call it.
    static ScriptTrap moduleDisabled(String moduleName) {
        return ApiAccess.factory().newScriptTrap(TrapKind.MODULE_DISABLED, moduleName);
    }
}
