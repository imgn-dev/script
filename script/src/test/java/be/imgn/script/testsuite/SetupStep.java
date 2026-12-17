package be.imgn.script.testsuite;

import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptType;
import java.lang.reflect.Constructor;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A host setup step stated by a `// setup:` directive (milestone 2 design 12.1), which the standard test host performs
/// through the public `Vm` API before the module section that follows it.
sealed interface SetupStep {

    /// The 1-based line of the directive.
    int line();

    /// `// setup: variable PATH: TYPE = VALUE` (`vm.defineVariable`), or `// setup: readonly PATH: TYPE = VALUE`
    /// (`vm.defineReadOnlyVariable`) when `readOnly`.
    ///
    /// @param value the boxed value of the literal, `null` for `null` under a nullable type, or the record of a
    ///     variable of a fixture record's type
    record DefineVariable(
            int line,
            String path,
            ScriptType type,
            @Nullable Object value,
            boolean readOnly) implements SetupStep {}

    /// `// setup: object PATH = FIXTURE(ARGS)` (`vm.defineVariable`), or `// setup: readonly object PATH =
    /// FIXTURE(ARGS)` (`vm.defineReadOnlyVariable`) when `readOnly`: a global variable of the fixture class's type
    /// holding a new instance, created when the step is performed.
    ///
    /// @param constructor the fixture class's constructor that takes the arguments
    /// @param arguments the boxed values of the literal arguments, in order
    record DefineObject(int line, String path, Constructor<?> constructor, List<Object> arguments, boolean readOnly)
            implements SetupStep {

        public DefineObject {
            arguments = List.copyOf(arguments);
        }
    }

    /// `// setup: constant PATH: TYPE = VALUE` (`vm.defineConstant`).
    ///
    /// @param value the boxed value of the literal
    record DefineConstant(int line, String path, ScriptType type, Object value) implements SetupStep {}

    /// `// setup: function FIXTURE [as PATH]` (`vm.defineFunction`): one of the test engine's fixture functions,
    /// under its own name or `PATH`.
    ///
    /// @param fixture the fixture's name
    /// @param path the path it is defined under
    record DefineFunction(int line, String fixture, String path) implements SetupStep {}

    /// `// setup: hostarray PATH: TYPE = [v1, v2, ...]` (milestone 5 design 6): the file's engine declares the host
    /// array `PATH` of `TYPE` (`i32`, `f32`, `bool` or a fixture record of a struct), and the step binds it to new
    /// arrays holding `elements` (`vm.hostArray(PATH).bind`).
    ///
    /// @param elements the boxed elements, or the records, in order
    record DefineHostArray(int line, String path, ScriptType type, List<Object> elements) implements SetupStep {

        public DefineHostArray {
            elements = List.copyOf(elements);
        }
    }

    /// `// setup: permit replacement PATH by MODULE` (`vm.permitReplacement`, milestone 6 design 7.3): the host
    /// permits the module `MODULE` to replace the function at `PATH`.
    ///
    /// @param path the function's path
    /// @param moduleName the module permitted to replace it
    record PermitReplacement(int line, String path, String moduleName) implements SetupStep {}

    /// `// setup: event traps continue` or `// setup: event traps stop` (`vm.setEventTrapListener`, milestone 6
    /// design 9.5): the host prints each trap of an event handler, then lets the dispatch go on, or rethrows
    /// the trap, which stops it.
    ///
    /// @param stop whether the listener rethrows the trap
    record EventTraps(int line, boolean stop) implements SetupStep {}

    /// `// setup: seed N` (`vm.random().seed(N)`).
    ///
    /// @param seed the seed, any `long`
    record Seed(int line, long seed) implements SetupStep {}

    /// `// setup: save and restore` (milestone 7 design 16.6): the host saves the VM, creates a new one,
    /// declares again on it the host bindings of the steps performed so far, with the same fixture objects,
    /// restores the save into it with the modules installed so far, checks that it keeps the VM's invariants
    /// and saves the same bytes, and goes on in it. `// setup: save modules A, B and restore` saves the state of
    /// the modules named only (`vm.save(Set)`), and checks that the restored VM saves the same bytes of them.
    ///
    /// @param modules the modules whose state the host saves, `null` for all
    record SaveAndRestore(int line, @Nullable List<String> modules) implements SetupStep {

        /// The step that saves every module.
        SaveAndRestore(int line) {
            this(line, null);
        }
    }

    /// `// setup: migration ANSWER` (milestone 7 design 16.6): the migration of the host's restores answers the
    /// mismatches `answer` names.
    ///
    /// @param answer the answer
    record Migrate(int line, MigrationAnswer answer) implements SetupStep {}

    /// `// setup: limits NAME=VALUE ...` or `// setup: limits none` (`vm.setLimits`, milestone 8 plan, step 1): the
    /// limits of the calls after it, each component named set and the others off. A file with one runs on a metered
    /// engine.
    ///
    /// @param limits the limits
    record Limits(int line, ResourceLimits limits) implements SetupStep {}

    /// `// setup: disable NAME` or `// setup: enable NAME` (`vm.disableModule`, `vm.enableModule`, milestone 8
    /// design 16.1): the host disables or enables the module `NAME`.
    ///
    /// @param moduleName the module's name
    /// @param enable whether the host enables the module, rather than disabling it
    record SwitchModule(int line, String moduleName, boolean enable) implements SetupStep {}

    /// `// setup: watch PATH` or `// setup: watch PATH in MODULE` (`vm.watch`, milestone 9 design 3): the host watches
    /// the global variable, or the variable of the module `MODULE`, that `PATH` names, with its struct fields, and
    /// prints `changed PATH` each time the watch fires.
    ///
    /// @param path the watched path
    /// @param moduleName the module of the variable, `null` for a global one
    record Watch(int line, String path, @Nullable String moduleName) implements SetupStep {}
}
