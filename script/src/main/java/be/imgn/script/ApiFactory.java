package be.imgn.script;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.save.evolution.Answer;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The implementation of [ApiAccess.Factory]: lets internal code call the package-private members of the public
/// API.
final class ApiFactory implements ApiAccess.Factory {

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind) {
        return new ScriptTrap(kind);
    }

    @Override
    public ScriptTrap newScriptTrap(TrapKind kind, String moduleName) {
        return new ScriptTrap(kind, moduleName);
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
    public InvalidSaveException newInvalidSaveException(int offset, String message) {
        return new InvalidSaveException(offset, message);
    }

    @Override
    public StateMismatchException newStateMismatchException(List<Mismatch> unresolved, List<String> notes, int count) {
        return new StateMismatchException(unresolved, notes, count);
    }

    @Override
    public Answer answerOf(Resolution resolution) {
        return resolution.answer();
    }

    @Override
    public byte[] bytesOf(SavedVm save) {
        return save.bytes();
    }

    @Override
    public CompilationResult compilationResultOf(CompiledModule module) {
        return module.compilationResult();
    }

    @Override
    public CompilationException newCompilationException(String sourceName, List<Diagnostic> diagnostics) {
        return CompilationException.of(sourceName, diagnostics);
    }

    @Override
    public VmRuntime runtimeOf(Vm vm) {
        return vm.runtime();
    }

    @Override
    public void declareRuntimeSupportClass(
            Engine.Builder builder, Class<?> type, Consumer<ClassDeclaration> configuration) {
        builder.declareRuntimeSupportClass(type, configuration);
    }

    @Override
    public void declareRuntimeSupportStruct(Engine.Builder builder, Class<? extends Record> record) {
        builder.declareRuntimeSupportStruct(record);
    }

    @Override
    public void enableBorrowChecks(Engine.Builder builder) {
        builder.enableBorrowChecks();
    }

    @Override
    public void disableAliasWriteCheck(Engine.Builder builder) {
        builder.disableAliasWriteCheck();
    }

    @Override
    public @Nullable Class<?> javaClassOf(ScriptType scriptType) {
        return scriptType.javaClass();
    }
}
