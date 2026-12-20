package be.imgn.script.internal;

import be.imgn.script.ClassDeclaration;
import be.imgn.script.CompilationException;
import be.imgn.script.CompiledModule;
import be.imgn.script.DefinitionsChangedException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.StateMismatchException;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.save.evolution.Answer;
import java.lang.invoke.MethodHandles;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// Gives internal code access to the package-private members of the public API: the constructors of the
/// exceptions the runtime throws, the internal state behind a [Vm], and the internal entry of class declarations.
///
/// The public exceptions have no public constructors, so hosts cannot create them and the API does not grow a
/// constructor it would have to keep. `be.imgn.script` registers the one [Factory] when [Engine] is initialised, which
/// always happens before anything is compiled or run; [#factory()] forces that initialisation in case internal code
/// runs first (the pattern of the JDK's shared secrets).
public final class ApiAccess {

    private static volatile @Nullable Factory registeredFactory;

    private ApiAccess() {}

    /// Registers the factory; called once, by [Engine]'s static initialiser.
    public static void register(Factory factory) {
        registeredFactory = factory;
    }

    public static Factory factory() {
        var factory = registeredFactory;
        if (factory == null) {
            ensureEngineInitialized();
            factory = registeredFactory;
        }
        if (factory == null) {
            throw new IllegalStateException("the public API did not register its factory");
        }
        return factory;
    }

    private static void ensureEngineInitialized() {
        try {
            MethodHandles.lookup().ensureInitialized(Engine.class);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("cannot initialise " + Engine.class.getName(), exception);
        }
    }

    /// Creates the public API's exceptions that internal code throws, reaches the internal state of its objects,
    /// and calls its internal entries.
    public interface Factory {

        ScriptTrap newScriptTrap(TrapKind kind);

        /// Creates a trap whose script frames come from the stack where it is created, but which names the module
        /// `moduleName` rather than that of its innermost frame: the `function unavailable` trap of a function
        /// value of a failed installation (milestone 6 design 2.5, 8).
        ScriptTrap newScriptTrap(TrapKind kind, String moduleName);

        /// Creates a trap whose script frames come from `cause`, the error raised where the fault happened, their
        /// positions from the units `units` finds (design 5.6).
        ScriptTrap newScriptTrap(TrapKind kind, Throwable cause, ScriptStacks.Units units);

        /// Creates a trap caused by `cause` whose script frames come from the stack where it is created: for a fault
        /// raised while the script frames that caused it are still on the stack (milestone 2 design 9).
        ScriptTrap newScriptTrapAtCaller(TrapKind kind, Throwable cause);

        /// Creates the trap of a resource limit whose configured value is `limit` (milestone 8 design TR1), the
        /// call's budget granted to `owner`, `null` for none.
        ScriptTrap newLimitTrap(TrapKind kind, long limit, @Nullable String owner);

        /// Marks `trap` counted as a fault of a module (milestone 8 design FI1), and returns whether it was not
        /// counted before: a trap is counted once, where it first leaves script control.
        boolean markCounted(ScriptTrap trap);

        /// Marks `trap` reported by an event dispatch of the VM `vm` (milestone 8 design ED4), and returns whether no
        /// dispatch of that VM reported it last: a trap is charged and counted toward an allowance once per VM.
        boolean markReported(ScriptTrap trap, Object vm);

        /// Names `module` as the subscriber of the handler that threw `trap`, unless one is named already (TR5).
        void noteSubscriber(ScriptTrap trap, String module);

        /// Adds the script frames of the stack where it is called to those of `trap`, a trap of a nested call into
        /// the VM that passes back through the call of a host function or a Java method (design 5.6).
        void addOuterFrames(ScriptTrap trap);

        /// Notes that `trap` left a host entry, so that [#addOuterFrames(ScriptTrap)] adds the frames of the script
        /// code that called the host's code it passes back through (design 5.6).
        void noteEntryLeft(ScriptTrap trap);

        /// Notes `function` as the entry point of the run `trap` ended, unless one is noted already.
        void noteEntryPoint(ScriptTrap trap, ScriptFunction function);

        /// Notes the module of index `index` as the one whose handler `trap`, a budget or VM-size trap, left,
        /// unless a handler's module is noted already (FI1).
        void noteFaultModule(ScriptTrap trap, int index);

        /// Returns the index of the module whose handler `trap` left first, 0 for none (FI1).
        int faultModule(ScriptTrap trap);

        /// Adds `count` to the omitted traps of `trap`, the first trap of a dispatch (ED4).
        void addOmittedTraps(ScriptTrap trap, int count);

        DefinitionsChangedException newDefinitionsChangedException(String definitionName, String message);

        /// Creates the exception of malformed save bytes, found at byte `offset`, its message whole (milestone 7
        /// design V13).
        InvalidSaveException newInvalidSaveException(int offset, String message);

        /// Returns the exception of a save at `offset` written in the format version `version`, which this
        /// library does not read, its readable versions being `oldest` to `newest`.
        InvalidSaveException newUnsupportedSaveVersionException(int offset, long version, int oldest, int newest);

        /// Creates the exception of a save that does not match the current code (milestone 7 design 9.6):
        /// `count` mismatches, of which the first are `unresolved`, each with the note of `notes` its line in
        /// the message adds in parentheses, empty for none.
        StateMismatchException newStateMismatchException(List<Mismatch> unresolved, List<String> notes, int count);

        /// Returns what `resolution` says, for the matcher (milestone 7 design 9.5).
        Answer answerOf(Resolution resolution);

        /// Returns the bytes of `save`, which no one may change.
        byte[] bytesOf(SavedVm save);

        /// Returns the compilation result behind `module`.
        CompilationResult compilationResultOf(CompiledModule module);

        /// Creates the exception for the compile errors of a snippet compiled on the VM's thread, when a handle
        /// relinks or the VM evaluates a snippet; `diagnostics` may be in any order.
        CompilationException newCompilationException(String sourceName, List<Diagnostic> diagnostics);

        /// Returns the runtime behind `vm`, for the script test suite, which installs units compiled with its own
        /// source names through the internal entry points.
        VmRuntime runtimeOf(Vm vm);

        /// Declares `type` on `builder`, configured by `configuration`, as
        /// [Engine.Builder#declareClass(Class, Consumer)] does, except that a class of the runtime library's
        /// package, which is not exported, is accepted: for the engine of the runtime warm-up (milestone 3
        /// design 10).
        void declareRuntimeSupportClass(
                Engine.Builder builder, Class<?> type, Consumer<ClassDeclaration> configuration);

        /// Declares `record` on `builder` as a struct under its simple name, as
        /// [Engine.Builder#declareStruct(Class)] does, except that a record of the runtime library's
        /// package, which is not exported, is accepted: for the engine of the runtime warm-up (milestone 4
        /// design 10.4).
        void declareRuntimeSupportStruct(Engine.Builder builder, Class<? extends Record> record);

        /// Makes every compilation of the engines `builder` builds (modules, snippets and background compilations)
        /// call the test-only borrow checker (milestone 5 plan refinement 6): the script test suite's
        /// engines, and the tests of the counting rules.
        void enableBorrowChecks(Engine.Builder builder);

        /// Makes the compilations of the engines `builder` builds accept an operand that writes an alias after a
        /// read it changes, which E0289 otherwise rejects, so that a test can see the borrow checker catch it
        /// (milestone 5 plan refinement 6). No engine of the script test suite turns it off.
        void disableAliasWriteCheck(Engine.Builder builder);

        /// Makes the engines `builder` builds pass the bytes of each unit of their own, the event bridge and the
        /// adapters, to `sink`, by unit name: for the digest of the classes the script test suite compiles
        /// (milestone 8 plan refinement 16).
        void captureUnits(Engine.Builder builder, BiConsumer<String, byte[]> sink);

        /// Returns the Java class of a token made by [be.imgn.script.ScriptType#of(Class)], nullable or not, or
        /// `null` for a built-in type.
        @Nullable
        Class<?> javaClassOf(ScriptType scriptType);
    }
}
