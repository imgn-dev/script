package be.imgn.script;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmRuntime;
import java.util.List;

/// The implementation of [ApiAccess.Factory]: lets internal code call the package-private members of the public
/// API.
final class ApiFactory implements ApiAccess.Factory {

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind) {
        return new ScriptTrap(kind);
    }

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind, Throwable cause) {
        return new ScriptTrap(kind, cause);
    }

    @Override
    public ScriptTrap newScriptTrapAtCaller(TrapKind kind, Throwable cause) {
        return new ScriptTrap(kind, cause, true);
    }

    @Override
    public DefinitionsChangedException newDefinitionsChangedException(String definitionName, String message) {
        return new DefinitionsChangedException(definitionName, message);
    }

    @Override
    public CompilationException newCompilationException(String sourceName, List<Diagnostic> diagnostics) {
        return CompilationException.of(sourceName, diagnostics);
    }

    @Override
    public VmRuntime runtimeOf(Vm vm) {
        return vm.runtime();
    }
}
