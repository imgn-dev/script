package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;

/// Creates the traps the runtime library throws.
final class Traps {

    private Traps() {}

    static ScriptTrap integerDivisionByZero() {
        return ApiAccess.factory().newScriptTrap(TrapKind.INTEGER_DIVISION_BY_ZERO);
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

    static ScriptTrap javaReturnedNull() {
        return ApiAccess.factory().newScriptTrap(TrapKind.JAVA_RETURNED_NULL);
    }

    /// Returns the `function unavailable` trap of a call through a function value of the module `moduleName`, whose
    /// installation failed (milestone 6 design 2.5): its script frames are those of the stack where it is created,
    /// the caller's, but it names that module. A retired slot's target calls it.
    static ScriptTrap functionUnavailable(String moduleName) {
        return ApiAccess.factory().newScriptTrap(TrapKind.FUNCTION_UNAVAILABLE, moduleName);
    }
}
