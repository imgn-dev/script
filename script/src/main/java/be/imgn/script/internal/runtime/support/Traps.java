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
}
