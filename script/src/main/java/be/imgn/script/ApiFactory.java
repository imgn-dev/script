package be.imgn.script;

import be.imgn.script.internal.ApiAccess;

/// The implementation of [ApiAccess.Factory]: lets internal code call the package-private constructor of [ScriptTrap].
final class ApiFactory implements ApiAccess.Factory {

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind) {
        return new ScriptTrap(kind);
    }

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind, Throwable cause) {
        return new ScriptTrap(kind, cause);
    }
}
