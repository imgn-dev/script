package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.DefinitionChecks.HostParameters;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.runtime.HostCalls;
import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.SnippetInterfaces;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.HostDescription;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// A VM: the long-lived state scripts run against. A VM is confined to one thread at a time and is not thread-safe.
///
/// Besides the modules installed in it, a VM holds **global definitions** that the host makes and every module and
/// snippet of the VM sees: variables, read-only variables, constants and host functions, each under a path of
/// identifiers separated by `.` (`gold`, `character.current.level`, `dice.roll`). A VM starts with the constants,
/// host functions and host arrays of its engine ([Engine.Builder]), which it cannot redefine; it binds its own
/// arrays to each host array ([#hostArray(String)]). Every proper prefix of a defined
/// path, such as `character` and `character.current`, is a **namespace**: scripts reach its members with `.`, but it
/// is not a value. A path is either a definition or a namespace, never both.
///
/// ```java
/// var gold = vm.defineVariable("gold", ScriptType.I32, 100);
/// vm.defineReadOnlyVariable("character.current.level", ScriptType.I32, 3);
/// vm.defineConstant("maxLevel", ScriptType.I32, 20);
/// vm.load(Source.of("shop.script", "gold -= 10; print(\"${character.current.level} / ${maxLevel}\");"));
/// gold.getInt(); // 90
/// ```
///
/// A path can be defined again. With the same kind and signature (the same type, record class and read-only flag for
/// a variable, the same type and value for a constant, the same parameter and return types for a function), the
/// definition is kept: a variable gets the new initial value and its handles stay valid, and a function's calls go to
/// the new implementation. Otherwise the old definition is **retired** and the new one replaces it, unless a module
/// that is installed or being installed uses the path, in which case the redefinition is rejected, so that
/// installed code never sees a definition change type. A redefinition that fails, such as one whose record's
/// accessor throws, leaves the old definition as it was.
///
/// **Definitions of modules.** A module publishes a definition into the global scope with `export global` (a
/// function, a variable, a constant, a struct or an enum), at the one-segment path of its name, where the code
/// compiled after it finds it by name. A path has one owner: the engine, the host, or the module that published
/// it ([#definingModule(String)]). The host cannot define a path a module owns, nor a path a module being
/// installed publishes, and it reads a published variable of a host type ([#variable(String)]) but cannot set it.
/// A module may replace a function another owner defined only with the host's permission
/// ([#permitReplacement(String, String)]); every call through the path then runs the module's function.
///
/// **Module names.** A module is named after its source ([Source#moduleName()]): `monsters/skeleton.script` is the
/// module `monsters.skeleton`. Every method that takes or returns a module's name, to call it, run a console line in
/// it, watch it, disable it, time it or name it in a save, uses that whole dotted name.
///
/// **Functions passed to Java.** A script passes a function to Java as an object of a declared functional
/// interface ([Engine.Builder#declareClass(Class)]). Each call of that object enters this VM, as a call of
/// an entry point of [#function(String, String, Class)] does: it must be made on the thread the VM is confined to,
/// never concurrently with another call into the VM, which does not check. A Java API that runs its callbacks on
/// another thread, such as an executor or a UI toolkit, must be given a function that hands the work back to the
/// VM's thread through the host's own means.
///
/// **Saves and restores.** [#save()] writes the VM's state; [#restore(SavedVm, List, Migration)] puts it into a
/// new VM with the modules the host compiled for it. `let` and `var` module variables are state: a restore
/// keeps their saved values and does not run their initialisers again, while `const` declarations are code, and
/// show the restoring code's values. Effects that must happen on every load belong in an exported function the
/// host calls after the restore. Host variables of Java types are never restored: the host binds them. While a
/// save runs, and while a restore matches the save to the code, every method of the VM and of its handles
/// throws an [IllegalStateException]; while a restore runs the new initialisers, the methods that change the
/// VM's modules or definitions do. A restore that fails once it began changing the VM leaves it unusable: every
/// later call of a method of the VM or of its handles, those obtained before the restore included, throws an
/// [IllegalStateException]. [#reload(List, Migration)] replaces modules of a live VM and keeps its state,
/// through the same matching; a reload that fails is rolled back, and the VM stays usable.
///
/// **Transactions.** [#transaction(Runnable)] runs host code whose calls into the VM form one call: if it throws,
/// the VM's state is put back as it was before it.
///
/// @since 0.1.0
public final class Vm {

    private final Engine engine;
    private final VmRuntime runtime;
    private final VmRandom random;
    private final Map<String, HostArray> hostArrays = new LinkedHashMap<>();

    Vm(Engine engine, PrintSink printSink) {
        this.engine = engine;
        this.runtime = new VmRuntime(engine.state(), printSink, engine.timing(), engine.trapSettings());
        runtime.setLimits(engine.limits());
        this.random = new VmRandom(runtime.random(), runtime);
        for (var binding : runtime.hostArrays().all()) {
            hostArrays.put(binding.name(), new HostArray(binding, elementTypeOf(binding.signature()), runtime));
        }
    }

    /// Compiles `source` as a module against this VM's current definitions, installs it, and runs its top-level
    /// statements: the same as `install(engine.compile(source, definitions()))`.
    ///
    /// The module is named after the source ([Source#moduleName()]). Installation is all or nothing: if
    /// compilation fails or the top-level statements trap, the module is not installed, and a module of the same
    /// name can be loaded later. Compiling needs a thread stack of 512 KiB for the most deeply nested sources
    /// ([Engine]).
    ///
    /// @param source the module's source
    /// @return the compiled module, with its warnings
    /// @throws NullPointerException if `source` is `null`
    /// @throws IllegalArgumentException if the source gives no module name ([Source#moduleName()])
    /// @throws IllegalStateException if a module of that name is installed or being installed in this VM
    /// @throws CompilationException if the source has compile errors; it carries every diagnostic
    /// @throws ScriptTrap if the module's top-level statements trap
    /// @since 0.1.0
    public CompiledModule load(Source source) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(source, "source");
        var moduleName = source.moduleName();
        runtime.requireNameIsFree(moduleName);
        var module = engine.compileModule(source, moduleName, runtime.globals().snapshot());
        runtime.install(module.compilationResult());
        return module;
    }

    /// Compiles several sources as modules against this VM's current definitions, then installs them one by one
    /// in dependency order, running each one's top-level statements: the same as
    /// `engine.compileAll(sources, definitions())` followed by [#install(CompiledModule)] of each module it
    /// returns, in order.
    ///
    /// The sources may come in any order of the list: they are installed in the order of
    /// [Engine#compileAll(List, VmDefinitions)], each after the modules it imports, then by module name, so the
    /// same sources always install in the same order, which is the order their event handlers run in
    /// ([Source#allIn(java.nio.file.Path)] lists the scripts of a folder). If compilation fails, nothing is
    /// installed. If a module's top-level statements trap, the installation stops there: the modules installed
    /// before it stay installed, it and the modules after it are not, and the trap, which names its module, is
    /// thrown. Those modules can be loaded again later.
    ///
    /// @param sources the modules' sources
    /// @return the compiled modules, with their warnings, in the order they were installed
    /// @throws NullPointerException if `sources` or one of its elements is `null`
    /// @throws IllegalArgumentException if a source gives no module name ([Source#moduleName()]), two sources are
    ///     of the same module, or a source's module is installed in this VM
    /// @throws IllegalStateException if a module of the batch is being installed in this VM
    /// @throws CompilationException if a source has compile errors, or sources import each other; it carries
    ///     the diagnostics of every source compiled, in dependency order
    /// @throws ScriptTrap if the top-level statements of a module trap; the modules before it stay installed
    /// @since 0.1.0
    public List<CompiledModule> loadAll(List<Source> sources) {
        runtime.requireDefinitionsUnlocked();
        var modules = engine.compileAll(sources, definitions());
        runtime.installAll(
                modules.stream().map(CompiledModule::compilationResult).toList());
        return modules;
    }

    /// Returns a snapshot of this VM's definitions, against which [Engine#compile(Source, VmDefinitions)] compiles
    /// modules on any thread. The snapshot is immutable: later definitions do not change it.
    ///
    /// @return a snapshot of the current definitions
    /// @since 0.1.0
    public VmDefinitions definitions() {
        runtime.requireUsable();
        return new VmDefinitions(engine, runtime.globals().snapshot());
    }

    /// Installs a module compiled by this VM's engine, and runs its top-level statements.
    ///
    /// The global definitions the module uses must still have the signatures they had in the snapshot it was
    /// compiled against; definitions added since do not matter. Each module it imports must be installed, and
    /// each definition of another module it uses must be unchanged: the signature of each function, method and
    /// operator it calls, the type of each variable it reads, the type and value of each constant, and the
    /// layout (fields, variants and defaults) of every struct and enum these reach, whether or not the module
    /// names them. A module compiled against another VM installs wherever those are the same; methods it does
    /// not call may differ. Installation is all or nothing: if the top-level statements trap, the module is not
    /// installed, and a module of the same name can be installed later.
    ///
    /// @param module the compiled module
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if `module` was compiled by another engine, or for a reload
    /// @throws IllegalStateException if a module of that name is installed or being installed in this VM
    /// @throws DefinitionsChangedException if a global definition the module uses changed, or is not defined in
    ///     this VM, if a module it imports is not installed, or if a definition of another module it uses
    ///     changed; it names the first such module or definition, in the order the module first uses them, or
    ///     the changed type the definition reaches (`combat.Damage`)
    /// @throws ScriptTrap if the module's top-level statements trap
    /// @since 0.1.0
    public void install(CompiledModule module) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(module, "module");
        if (module.engine() != engine) {
            throw new IllegalArgumentException(
                    "module '" + module.moduleName() + "' was compiled by another engine than this VM's");
        }
        if (module.compiledForReload()) {
            throw new IllegalArgumentException(
                    "module '" + module.moduleName() + "' was compiled for a reload; install it with installReload");
        }
        runtime.install(module.compilationResult());
    }

    /// Defines a global variable that scripts can read and assign, or redefines one (see the class description).
    ///
    /// @param name the variable's path, such as `gold` or `character.current.level`
    /// @param type the variable's type; not [ScriptType#VOID]; the type of a Java class, nullable or not, if the
    ///     engine declares the class; the non-null type of a record the engine declares or maps as a struct, for a
    ///     variable of that struct (see [GlobalVariable])
    /// @param initialValue the variable's value, boxed: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for
    ///     `f32`, a `Boolean` for `bool`, a `String` for `string`, an instance of the class for the type of a Java
    ///     class, an instance of exactly the record class for a record's type; `null` only for a nullable type,
    ///     such as `string?`
    /// @return the handle of the variable
    /// @throws NullPointerException if `name` or `type` is `null`, or `initialValue` is `null` and `type` is not
    ///     nullable
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is [ScriptType#VOID], the type of a
    ///     class the engine does not declare, or the nullable type of a record, or `initialValue` is not of `type`
    /// @throws IllegalStateException if the path is a namespace or extends a definition, if a module owns it or
    ///     publishes it while it is installed, if the redefinition changes the definition while an installed module
    ///     uses it, or if the code of the record defines the path while the initial value is written; this
    ///     definition then changes nothing
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if a component of the record that its struct
    ///     declares non-null is `null`, with no script frame and no module at fault; no definition changes
    /// @throws RuntimeException any exception an accessor of the record throws, unchanged; no definition changes
    /// @since 0.1.0
    public GlobalVariable defineVariable(String name, ScriptType type, @Nullable Object initialValue) {
        runtime.requireDefinitionsUnlocked();
        return define(name, type, initialValue, false, null);
    }

    /// Defines a global variable that scripts can read and assign, or redefines one, as
    /// [#defineVariable(String, ScriptType, Object)] does, with a description that [VmDefinitions#variables()]
    /// lists with it. A description never changes how scripts compile or what a save holds; a redefinition states
    /// the description anew, a redefinition without one removing it.
    ///
    /// @param name the variable's path, such as `gold` or `character.current.level`
    /// @param type the variable's type, as for [#defineVariable(String, ScriptType, Object)]
    /// @param initialValue the variable's value, as for [#defineVariable(String, ScriptType, Object)]
    /// @param description the variable's description
    /// @return the handle of the variable
    /// @throws NullPointerException if `name`, `type` or `description` is `null`, or `initialValue` is `null`
    ///     and `type` is not nullable
    /// @throws IllegalArgumentException as [#defineVariable(String, ScriptType, Object)] does
    /// @throws IllegalStateException as [#defineVariable(String, ScriptType, Object)] does
    /// @throws ScriptTrap as [#defineVariable(String, ScriptType, Object)] does
    /// @since 0.1.0
    public GlobalVariable defineVariable(
            String name, ScriptType type, @Nullable Object initialValue, String description) {
        requireNonNull(description, "description");
        runtime.requireDefinitionsUnlocked();
        return define(name, type, initialValue, false, description);
    }

    /// Defines a global variable that scripts can read but not assign, or redefines one (see the class
    /// description). The host can still set it, for example every frame, through the returned handle.
    ///
    /// @param name the variable's path, such as `character.current.level`
    /// @param type the variable's type; not [ScriptType#VOID]; the type of a Java class, nullable or not, if the
    ///     engine declares the class; the non-null type of a record the engine declares or maps as a struct, for a
    ///     variable of that struct (see [GlobalVariable])
    /// @param initialValue the variable's value, boxed: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for
    ///     `f32`, a `Boolean` for `bool`, a `String` for `string`, an instance of the class for the type of a Java
    ///     class, an instance of exactly the record class for a record's type; `null` only for a nullable type,
    ///     such as `string?`
    /// @return the handle of the variable
    /// @throws NullPointerException if `name` or `type` is `null`, or `initialValue` is `null` and `type` is not
    ///     nullable
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is [ScriptType#VOID], the type of a
    ///     class the engine does not declare, or the nullable type of a record, or `initialValue` is not of `type`
    /// @throws IllegalStateException if the path is a namespace or extends a definition, if a module owns it or
    ///     publishes it while it is installed, if the redefinition changes the definition while an installed module
    ///     uses it, or if the code of the record defines the path while the initial value is written; this
    ///     definition then changes nothing
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if a component of the record that its struct
    ///     declares non-null is `null`, with no script frame and no module at fault; no definition changes
    /// @throws RuntimeException any exception an accessor of the record throws, unchanged; no definition changes
    /// @since 0.1.0
    public GlobalVariable defineReadOnlyVariable(String name, ScriptType type, @Nullable Object initialValue) {
        runtime.requireDefinitionsUnlocked();
        return define(name, type, initialValue, true, null);
    }

    /// Defines a global variable that scripts can read but not assign, or redefines one, as
    /// [#defineReadOnlyVariable(String, ScriptType, Object)] does, with a description that
    /// [VmDefinitions#variables()] lists with it. A description never changes how scripts compile or what a save
    /// holds; a redefinition states the description anew, a redefinition without one removing it.
    ///
    /// @param name the variable's path, such as `character.current.level`
    /// @param type the variable's type, as for [#defineReadOnlyVariable(String, ScriptType, Object)]
    /// @param initialValue the variable's value, as for [#defineReadOnlyVariable(String, ScriptType, Object)]
    /// @param description the variable's description
    /// @return the handle of the variable
    /// @throws NullPointerException if `name`, `type` or `description` is `null`, or `initialValue` is `null`
    ///     and `type` is not nullable
    /// @throws IllegalArgumentException as [#defineReadOnlyVariable(String, ScriptType, Object)] does
    /// @throws IllegalStateException as [#defineReadOnlyVariable(String, ScriptType, Object)] does
    /// @throws ScriptTrap as [#defineReadOnlyVariable(String, ScriptType, Object)] does
    /// @since 0.1.0
    public GlobalVariable defineReadOnlyVariable(
            String name, ScriptType type, @Nullable Object initialValue, String description) {
        requireNonNull(description, "description");
        runtime.requireDefinitionsUnlocked();
        return define(name, type, initialValue, true, description);
    }

    /// Defines a global constant, or redefines one (see the class description). Scripts use a constant like one
    /// they declare with `const`: each use compiles to its value, and it may appear in the initialiser of a
    /// `const`.
    ///
    /// A `float` value compares by its bits: every NaN is the same value, and `-0.0f` differs from `0.0f`.
    ///
    /// @param name the constant's path, such as `maxLevel`
    /// @param type the constant's type: [ScriptType#I32], [ScriptType#I64], [ScriptType#F32], [ScriptType#BOOL] or
    ///     [ScriptType#STRING], since a constant is folded into the code that uses it, which an object cannot be
    /// @param value the constant's value, boxed: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for `f32`, a
    ///     `Boolean` for `bool`, a `String` for `string`
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is not one of those five, `value` is
    ///     not of the exact class of `type`, or a string longer than 65535 bytes in the class file's modified UTF-8
    /// @throws IllegalStateException if the path is a namespace or extends a definition, if a module owns it or
    ///     publishes it while it is installed, or if the redefinition changes the definition while an installed
    ///     module uses it
    /// @since 0.1.0
    public void defineConstant(String name, ScriptType type, Object value) {
        runtime.requireDefinitionsUnlocked();
        defineDescribedConstant(name, type, value, null);
    }

    /// Defines a global constant, or redefines one, as [#defineConstant(String, ScriptType, Object)] does, with a
    /// description that [VmDefinitions#constants()] lists with it. A description never changes how scripts
    /// compile; a redefinition states the description anew, a redefinition without one removing it.
    ///
    /// @param name the constant's path, such as `maxLevel`
    /// @param type the constant's type, as for [#defineConstant(String, ScriptType, Object)]
    /// @param value the constant's value, as for [#defineConstant(String, ScriptType, Object)]
    /// @param description the constant's description
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException as [#defineConstant(String, ScriptType, Object)] does
    /// @throws IllegalStateException as [#defineConstant(String, ScriptType, Object)] does
    /// @since 0.1.0
    public void defineConstant(String name, ScriptType type, Object value, String description) {
        requireNonNull(description, "description");
        runtime.requireDefinitionsUnlocked();
        defineDescribedConstant(name, type, value, description);
    }

    private void defineDescribedConstant(String name, ScriptType type, Object value, @Nullable String description) {
        DefinitionChecks.checkConstant(name, type, value);
        runtime.globals().defineConstant(name, HostTypes.toType(type), value);
        runtime.globals().describe(name, new HostDescription(description, null));
    }

    /// Defines a host function that scripts call by its path, or redefines one (see the class description).
    ///
    /// The handle's type gives the function's signature: each parameter is an `int` (`i32`), `long` (`i64`),
    /// `float` (`f32`), `boolean` (`bool`), `String` (`string`), a class the engine declares (its type, never
    /// `null`) or a record the engine declares or maps as a struct (that struct, never `null`), and the return type
    /// one of those, or `void` for a function without a value. Scripts call it with exactly those types; the
    /// arguments and the result are never boxed. A struct crosses as a new record of the class the handle's type
    /// names, built from the struct's values for each call; a record the function returns is read component by
    /// component.
    ///
    /// A parameter may also be a Java array of one of those types, or of arrays (`int[]`, `String[]`, `Monster[]`,
    /// `int[][]`): an `Array<T>` of the element's script type, which the function receives as a fresh array for
    /// each call, a copy of the script's collection. A [List] parameter is a `List<T>`, received as an
    /// unmodifiable copy, but only the generic method of a host interface declares its element type, so a handle
    /// cannot take one. The function cannot return a collection.
    ///
    /// ```java
    /// var type = MethodType.methodType(int.class, int.class, int.class);
    /// vm.defineFunction("arithmetic.add", MethodHandles.lookup().findStatic(Math.class, "addExact", type));
    /// ```
    ///
    /// A [HostFunctionException] the function throws reports a problem of the script: it becomes a
    /// [TrapKind#JAVA_EXCEPTION] trap whose message is the exception's alone, which [ScriptTrap#render()] shows
    /// at the script's line, as `monsters/skeleton.script:12: no monster named 'skeletn'`, and so does an
    /// exception of a type the engine names ([Engine.Builder#plainTrapMessages(Class...)]). Any other exception
    /// the function throws becomes a [TrapKind#JAVA_EXCEPTION] trap at the script call, whose message names the
    /// exception and its message, and a `null` it returns for a `String`, a class or a record a
    /// [TrapKind#JAVA_RETURNED_NULL] trap, as does a `null` that a record returned from it holds in a non-null
    /// component; a [ScriptTrap] it throws passes through. A host function may call back into this VM: call
    /// script code, use globals, even define globals or load modules. Loading a module compiles it at the
    /// script's current stack depth, so a host function should not do that deep in a script's recursion.
    ///
    /// Redefining the function with the same signature makes every call, from code installed before or after, use
    /// the new implementation from its next call. The record classes of the handle's type are part of the
    /// signature: a redefinition with another record of the same struct changes it.
    ///
    /// @param name the function's path, such as `roll` or `dice.roll`
    /// @param implementation the function's implementation
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, or a parameter or the return type of
    ///     `implementation` has no script type, such as a class the engine does not declare
    /// @throws IllegalStateException if the path is a namespace, extends a definition, or is defined by the engine,
    ///     if a module owns it or publishes it while it is installed, or if the redefinition changes the definition
    ///     while an installed module uses it
    /// @since 0.1.0
    public void defineFunction(String name, MethodHandle implementation) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(implementation, "implementation");
        defineFunction(name, implementation, HostParameters.of(implementation), null);
    }

    /// Defines a host function that scripts call by its path, or redefines one, as
    /// [#defineFunction(String, MethodHandle)] does, with a description that [VmDefinitions#functions()] lists
    /// with it. A description never changes how scripts compile; a redefinition states the description anew, a
    /// redefinition without one removing it.
    ///
    /// @param name the function's path, such as `roll` or `dice.roll`
    /// @param implementation the function's implementation
    /// @param description the function's description
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException as [#defineFunction(String, MethodHandle)] does
    /// @throws IllegalStateException as [#defineFunction(String, MethodHandle)] does
    /// @since 0.1.0
    public void defineFunction(String name, MethodHandle implementation, String description) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(implementation, "implementation");
        requireNonNull(description, "description");
        defineFunction(name, implementation, HostParameters.of(implementation), description);
    }

    /// Defines a host function that scripts call by its path, or redefines one, as
    /// [#defineFunction(String, MethodHandle, String)] does, with the names of its parameters, which
    /// [VmDefinitions#functions()] lists with it ([VmDefinitions.FunctionDefinition#parameterNames()]): a handle's
    /// parameters have no names otherwise. Names never change how scripts compile; a redefinition states them anew,
    /// as it does the description.
    ///
    /// @param name the function's path, such as `roll` or `dice.roll`
    /// @param implementation the function's implementation
    /// @param description the function's description
    /// @param parameterNames the names of its parameters, in order
    /// @throws NullPointerException if an argument or one of `parameterNames` is `null`
    /// @throws IllegalArgumentException as [#defineFunction(String, MethodHandle)] does, or if `parameterNames`
    ///     does not have one name per parameter of `implementation`, has a name twice, or has one that is not an
    ///     identifier or is a keyword
    /// @throws IllegalStateException as [#defineFunction(String, MethodHandle)] does
    /// @since 0.1.0
    public void defineFunction(
            String name, MethodHandle implementation, String description, List<String> parameterNames) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(name, "name");
        requireNonNull(implementation, "implementation");
        requireNonNull(description, "description");
        requireNonNull(parameterNames, "parameterNames");
        defineFunction(name, implementation, HostParameters.of(name, implementation, parameterNames), description);
    }

    /// Defines a host function implemented by an instance of a host functional interface, or redefines one: the
    /// convenient form for lambdas.
    ///
    /// ```java
    /// public interface Roll { int roll(String dice); }
    /// vm.defineFunction("roll", Roll.class, dice -> Dice.roll(dice));
    /// ```
    ///
    /// The interface must be public, not sealed, in a package its module exports to everyone (any package on the
    /// class path), or opened to scripts by a lookup given to the engine builder ([Engine.Builder#lookup]), and
    /// have exactly one abstract method, not counting those that match a public method of
    /// [Object], such as a redeclared `equals`. That method's parameter and return types give the function's
    /// signature, as for [#defineFunction(String, MethodHandle)]. A generic interface's erased types do not map:
    /// `Supplier<String>` returns an `Object`, so a `string` result needs an interface of its own.
    ///
    /// @param <F> the interface's type
    /// @param name the function's path, such as `roll` or `dice.roll`
    /// @param functionalInterface the host interface
    /// @param implementation the function's implementation
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, `functionalInterface` is not a host
    ///     interface, `implementation` does not implement it, or a parameter or the return type of its method has
    ///     no script type
    /// @throws IllegalStateException if the path is a namespace, extends a definition, or is defined by the engine,
    ///     if a module owns it or publishes it while it is installed, or if the redefinition changes the definition
    ///     while an installed module uses it
    /// @since 0.1.0
    public <F> void defineFunction(String name, Class<F> functionalInterface, F implementation) {
        runtime.requireDefinitionsUnlocked();
        defineFunction(
                name,
                DefinitionChecks.boundImplementation(name, functionalInterface, implementation, lookups()),
                HostParameters.of(functionalInterface, lookups()),
                null);
    }

    /// Defines a host function implemented by an instance of a host functional interface, or redefines one, as
    /// [#defineFunction(String, Class, Object)] does, with a description that [VmDefinitions#functions()] lists
    /// with it. A description never changes how scripts compile; a redefinition states the description anew, a
    /// redefinition without one removing it.
    ///
    /// @param <F> the interface's type
    /// @param name the function's path, such as `roll` or `dice.roll`
    /// @param functionalInterface the host interface
    /// @param implementation the function's implementation
    /// @param description the function's description
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException as [#defineFunction(String, Class, Object)] does
    /// @throws IllegalStateException as [#defineFunction(String, Class, Object)] does
    /// @since 0.1.0
    public <F> void defineFunction(String name, Class<F> functionalInterface, F implementation, String description) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(description, "description");
        defineFunction(
                name,
                DefinitionChecks.boundImplementation(name, functionalInterface, implementation, lookups()),
                HostParameters.of(functionalInterface, lookups()),
                description);
    }

    private void defineFunction(
            String name, MethodHandle implementation, HostParameters hostParameters, @Nullable String description) {
        var parameters = hostParameters.types();
        var javaClasses = engine.state().javaClasses();
        var signature = DefinitionChecks.functionSignature(name, implementation, parameters, javaClasses);
        runtime.defineFunction(
                name,
                signature,
                HostFunctions.withCollectionParameters(implementation, signature, parameters, javaClasses));
        runtime.globals().describe(name, new HostDescription(description, hostParameters.names()));
    }

    /// Permits the module `moduleName` to replace the function at `path`, which the host defined in this VM or a
    /// module published, with a function it publishes there with `export global fn` (see the class description).
    ///
    /// The permission names one module, in place of any permitted before, and is part of the definitions snapshot,
    /// so it applies to the modules compiled after it: a module compiled before it gets an error at the path. It
    /// lasts until that module's installation succeeds; meanwhile the host may still redefine the function. The
    /// module's function must have the same signature, and for a host function take and return only `i32`, `i64`,
    /// `f32`, `bool`, `string`, declared classes and structs whose primary record is the record the host function
    /// takes. Once its installation succeeds, every call through the path, from code compiled before or after, and
    /// every function value taken through the path, runs the module's function, and the module owns the path: the
    /// host can no longer define it.
    ///
    /// ```java
    /// vm.permitReplacement("roll", "loadedDice");
    /// vm.load(Source.of("loadedDice.script", "export global fn roll(sides: i32) -> i32 { return sides; }"));
    /// ```
    ///
    /// @param path the function's path, such as `roll` or `spawnWave`
    /// @param moduleName the name of the module that may replace it, such as `loadedDice` or `mods.loadedDice`
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `path` is not a valid path, or names no function of this VM: it is not
    ///     defined, is a namespace, is a definition of the engine, which every VM of the engine shares, or is not a
    ///     function; or if `moduleName` is not a valid module name
    /// @since 0.1.0
    public void permitReplacement(String path, String moduleName) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(path, "path");
        requireNonNull(moduleName, "moduleName");
        GlobalPaths.validate(path);
        if (!ModuleNames.isValid(moduleName)) {
            throw new IllegalArgumentException(ModuleNames.invalidMessage(moduleName));
        }
        runtime.globals().permitReplacement(path, moduleName);
    }

    /// Returns the name of the module that defined the global definition `path`: the module that published it with
    /// `export global`, or that replaced it with the host's permission ([#permitReplacement(String, String)]).
    ///
    /// @param path the definition's path, such as `spawnWave`
    /// @return the name of its module; empty for a definition of the host or of the engine, and for a namespace
    /// @throws NullPointerException if `path` is `null`
    /// @throws IllegalArgumentException if `path` is not a valid path, or is neither defined nor a namespace
    /// @since 0.1.0
    public Optional<String> definingModule(String path) {
        runtime.requireUsable();
        requireNonNull(path, "path");
        GlobalPaths.validate(path);
        return Optional.ofNullable(runtime.globals().definingModule(path));
    }

    /// Returns a handle on the global variable `name`: a variable the host defined, or one a module published
    /// with `export global var`, which only that module changes: its handle's setters throw
    /// [IllegalStateException].
    ///
    /// @param name the variable's path
    /// @return a handle of the variable
    /// @throws NullPointerException if `name` is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, is not defined, or names a namespace, a
    ///     constant, a function, a class, a struct or a host array ([#hostArray(String)]); or if it names a
    ///     variable a module published whose type a host variable cannot have: a type other than `i32`, `i64`,
    ///     `f32`, `bool`, `string` and the declared classes, nullable or not
    /// @throws IllegalStateException if a restore runs the initialisers of the variables new to its state, from a
    ///     host function they call, and `name` is a variable a module published whose initialiser has not run yet
    /// @since 0.1.0
    public GlobalVariable variable(String name) {
        runtime.requireUsable();
        requireNonNull(name, "name");
        GlobalPaths.validate(name);
        var entry = runtime.globals().variable(name);
        var variable = new GlobalVariable(entry, runtime);
        runtime.requireInitialised(entry);
        return variable;
    }

    /// Returns the host array `name` that this VM's engine declares
    /// ([Engine.Builder#declareHostArray(String, ScriptType)]), through which the host binds its arrays in this VM.
    /// A new VM's host arrays have length 0 and empty columns.
    ///
    /// @param name the host array's path
    /// @return the host array, the same object at each call
    /// @throws NullPointerException if `name` is `null`
    /// @throws IllegalArgumentException if the engine declares no host array `name`
    /// @since 0.1.0
    public HostArray hostArray(String name) {
        runtime.requireUsable();
        requireNonNull(name, "name");
        var hostArray = hostArrays.get(name);
        if (hostArray == null) {
            throw new IllegalArgumentException("the engine declares no host array '" + name + "'");
        }
        return hostArray;
    }

    /// Does ahead of time the one-time work of this VM's host paths, so that the game's first frames generate no
    /// class for them and allocate no more than later frames: a host calls it once its modules are loaded and its
    /// handles taken, during a loading screen, and again after a reload or a redefinition.
    ///
    /// ```java
    /// vm.load(Source.of("swarm.script", text));
    /// update = vm.function("swarm", "update", Update.class); // prepared as it is made
    /// vm.prepare();
    /// ```
    ///
    /// The handles [#function(String, String, Class)], [#event(String, Class)] and [#snippet(String, Class)] return
    /// are prepared as they are made: their first calls through the JDK's machinery, which links the call and, at
    /// the 128th, compiles a form of its own for the handle into a new class, are made then, without running
    /// anything of the VM. This method prepares the rest:
    ///
    /// - every instruction of the installed modules, whatever branch it lies in: each call of a host function, of
    ///   another module's function or of a Java member, each module variable and constant, each class and string
    ///   it names, is linked now, through calls that reach no host function and no script code, so that its first
    ///   run allocates no more than the next ones;
    /// - the ticks of [#advance(float)] and [#advanceTick()], and the resumes of coroutines, the same way;
    /// - the snippet handles a redefinition or a reload made stale, which would compile at their next call: each is
    ///   relinked now, to the snippet found in a cache or compiled again; one that no longer compiles is left to
    ///   throw at its next call;
    /// - once per process, the host's paths no script reaches: the conversions of collections, `Option`s, enums and
    ///   maps at the boundary, a save and a restore, and the profiling of snippet handles. The paths scripts reach,
    ///   collections, strings, traps, events and coroutines, are initialised once per process before the first VM
    ///   is created.
    ///
    /// It runs no script code and calls no host function, and so leaves out what only running them does: the JDK
    /// compiles a form of its own for each script function the VM calls through a call site, the function behind an
    /// entry point, a snippet, an event handler, a coroutine's resume or a Java callback, at its 128th call (one to
    /// three classes, once per function); and the JIT compiles code as the JVM sees fit, the first calls running
    /// interpreted. A module loaded or reloaded later, a handle taken later and a snippet compiled later are not
    /// prepared by an earlier call: call this method again. The guide's performance page lists what allocates and
    /// when.
    ///
    /// @throws IllegalStateException if the VM is unusable after a failed restore
    /// @since 0.1.0
    public void prepare() {
        runtime.requireUsable();
        runtime.prepare();
    }

    /// Returns an entry point into an exported function of an installed module: an instance of a host
    /// functional interface whose method calls the function. Arguments and results are passed unboxed.
    ///
    /// ```java
    /// public interface Update { void update(float dt); }
    /// Update update = vm.function("game", "update", Update.class);
    /// update.update(0.016f); // calls `export fn update(dt: f32)` of the module `game`
    /// ```
    ///
    /// The interface follows the rules of [#defineFunction(String, Class, Object)]. Its method must take exactly
    /// the function's parameter types (`int` for `i32`, `long` for `i64`, `float` for `f32`, `boolean` for `bool`,
    /// `String` for `string` and `string?`, the class for the type of a Java class, nullable or not, the primary
    /// record for a struct), and return the function's type, or `void` to discard the result. JDK interfaces fit
    /// where their types do (`IntBinaryOperator`, `LongUnaryOperator`, `BooleanSupplier`, `Runnable`); `f32` needs
    /// an interface of its own, since the JDK has no `float` functional interfaces. A method inherited from a
    /// generic interface has the types the interface gives it: through `interface Naming extends
    /// Supplier<String>`, `get` returns a `String`. [CompiledModule#exactFunctionMismatch(String, Class)] tells,
    /// before installation, whether a result reaches the host whole: a `void` method drops a value, and a
    /// `String` method gets `null` for a `string?` or an `Option<string>`.
    ///
    /// A struct crosses as a record: its **primary record**, the record of
    /// [Engine.Builder#declareStruct(Class)], or for a built-in vector type or `quat` the first record
    /// [Engine.Builder#mapRecord(Class, String)] maps to it. The call reads every component of each record
    /// argument, then runs the function, then builds a new record of its result. The components are read inside
    /// the call: an accessor of a record argument that throws makes the call trap ([TrapKind#JAVA_EXCEPTION])
    /// at the line where the function is declared, before any of its statements runs.
    ///
    /// The other values that cross take the forms of [#value(String, String, Class)], converted at each call:
    /// a collection as a Java array or a [List] (an array or any [java.util.Collection] as an argument, a fresh
    /// array or an unmodifiable list as a result, never a view of the VM's storage), an `Option` as an
    /// [Optional], an [java.util.OptionalInt] or [java.util.OptionalLong], or a nullable reference, and an
    /// enum without fields as its Java enum ([Engine.Builder#mapEnum(Class, String)]) or the name of its variant.
    /// A `Map` crosses as a result only, as an unmodifiable [java.util.SequencedMap]. Those calls allocate; the
    /// calls of functions whose types are all primitives, strings, Java classes and structs with a record do
    /// not convert anything. A function whose signature has a sum type with fields, a `Result`, a function type,
    /// a `Subscription`, a struct the module declares or a struct without a record cannot be called from the
    /// host.
    ///
    /// An argument passed as `null` for a parameter of a type that is not nullable, such as `string`, throws a
    /// [NullPointerException] naming the parameter, before the call enters script code.
    ///
    /// A trap in the call is thrown as a [ScriptTrap], and a stack overflow becomes a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap. The entry point stays valid for the life of the VM. It is prepared
    /// as it is made: its first calls through the JDK's machinery are made then, without running the function,
    /// so that its first real call generates no class ([#prepare()] lists what remains). Making one takes a
    /// fraction of a millisecond and may generate a class or two: a host takes its entry points once, when it
    /// loads its modules, and keeps them; as for loading a module, a host function should not make one deep in
    /// a script's recursion.
    ///
    /// @param <F> the interface's type
    /// @param moduleName the name of the installed module
    /// @param functionName the name of the exported function
    /// @param functionalInterface the host interface
    /// @return an implementation of `functionalInterface` that calls the function
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionName` is not an identifier, `functionalInterface` is not a
    ///     host interface, no module of that name is installed (a module whose top-level statements are running
    ///     is not installed yet), the module exports no function of that name, the function is a coroutine
    ///     function, which script code starts, the function's signature has a type the host cannot pass or
    ///     receive (a sum type with fields, a `Result`, a `Map` parameter, a function type, a `Subscription`, or a
    ///     struct without a primary record), or the interface's method does not match the function's signature,
    ///     such as a record that is not the primary record of its struct, or a Java type a collection, an
    ///     `Option` or an enum cannot cross as; the message then says what differs, the text that
    ///     [CompiledModule#functionMismatch(String, Class)] gives before installation
    /// @since 0.1.0
    public <F> F function(String moduleName, String functionName, Class<F> functionalInterface) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(functionName, "functionName");
        requireNonNull(functionalInterface, "functionalInterface");
        HostCalls.validateFunctionName(functionName);
        return runtime.function(moduleName, functionName, functionalInterface);
    }

    /// Calls an exported function of an installed module with boxed arguments: the convenient form of
    /// [#function(String, String, Class)] for occasional calls.
    ///
    /// ```java
    /// var total = (Integer) vm.call("game", "add", 2, 3); // calls `export fn add(a: i32, b: i32) -> i32`
    /// ```
    ///
    /// A trap in the call is thrown as a [ScriptTrap], and a stack overflow becomes a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap. A struct crosses as its primary record, as for [#function(String,
    /// String, Class)]: the components of a record argument are read inside the call, so an accessor that
    /// throws makes the call trap ([TrapKind#JAVA_EXCEPTION]) at the line where the function is declared.
    /// Collections, `Option`s and enums without fields cross as for [#function(String, String, Class)], the
    /// result in its default form ([#value(String, String)]).
    ///
    /// @param moduleName the name of the installed module
    /// @param functionName the name of the exported function
    /// @param arguments the arguments, one per parameter, boxed: an `Integer` for `i32`, a `Long` for `i64`, a
    ///     `Float` for `f32`, a `Boolean` for `bool`, a `String` for `string`, an instance of the class for the
    ///     type of a Java class, an instance of the primary record for a struct, a Java array or a
    ///     [java.util.Collection] for a `List` or an `Array`, an [Optional] for an `Option`, and the Java enum's
    ///     constant or the variant's name for an enum; `null` only for a parameter of a nullable type, such as
    ///     `string?`
    /// @return the result, boxed the same way (an object as it is, a new record for a struct, a copy of a
    ///     collection), or `null` for a function without a return type or a `null` result of a nullable type
    /// @throws NullPointerException if `moduleName`, `functionName` or `arguments` is `null`, or an element of
    ///     `arguments` is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if `functionName` is not an identifier, no module of that name is
    ///     installed (a module whose top-level statements are running is not installed yet), the module exports
    ///     no function of that name, the function is a coroutine function, which script code starts, the
    ///     function's signature has a type the host cannot pass or receive (a sum type with fields, a `Result`, a
    ///     `Map` parameter, a function type, a `Subscription`, or a struct without a primary record), `arguments`
    ///     has not one element per parameter, or an argument is not of its parameter's type: of the exact class of
    ///     a built-in type, an instance of a Java class, of exactly the primary record of a struct, or of the
    ///     forms above for a collection, an `Option` or an enum
    /// @throws ScriptTrap if the call traps
    /// @since 0.1.0
    public @Nullable Object call(String moduleName, String functionName, @Nullable Object... arguments) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(functionName, "functionName");
        requireNonNull(arguments, "arguments");
        HostCalls.validateFunctionName(functionName);
        return runtime.call(moduleName, functionName, arguments);
    }

    /// Returns the value of an exported constant or module variable of an installed module, in its default form: a
    /// new Java object that holds a copy of the value, never a view of the VM's storage.
    ///
    /// ```java
    /// // monsters.script: export let names: List<string> = ["skeleton", "ghoul"];
    /// var names = (List<?>) vm.value("monsters", "names"); // an unmodifiable list of "skeleton" and "ghoul"
    /// ```
    ///
    /// The default form of each type: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for `f32`, a `Boolean`
    /// for `bool`, a `String` for `string`, the object for the type of a Java class, the primary record for a
    /// struct ([Engine.Builder#mapRecord(Class, String)]), an unmodifiable [List] for a `List` or an `Array`, an
    /// unmodifiable [java.util.SequencedMap] in iteration order for a `Map`, an [Optional] for an `Option`, and for
    /// an enum whose variants have no fields, the constant of the Java enum mapped to it
    /// ([Engine.Builder#mapEnum(Class, String)]), or else the variant's name. `null` stands for the `null` of a
    /// nullable type, such as `string?`. A sum type with fields, a `Result`, a function type and a struct without a
    /// record cannot be read. The typed readers [#value(String, String, Class)], [#optionalValue(String, String,
    /// Class)] and [#values(String, String, Class)] give the value as the host's own type, without a cast.
    ///
    /// The host reads exported declarations only: the module's `export` is its interface, to the host as to other
    /// modules, and a declaration that is not exported can change or disappear in a reload without breaking it. A
    /// value read after a reload or a restore is the module's current one.
    ///
    /// @param moduleName the name of the installed module
    /// @param name the name of the exported constant or variable
    /// @return the value, or `null` for the `null` of a nullable type
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed (a module whose top-level statements
    ///     are running is not installed yet), the module declares no constant or module variable `name`, does not
    ///     export it, or its type cannot cross to the host
    /// @throws IllegalStateException if this VM is unusable after a failed restore, or if a host function reads,
    ///     during a restore, a variable new to the save whose initialiser has not run yet
    /// @since 0.1.0
    public @Nullable Object value(String moduleName, String name) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(name, "name");
        return runtime.value(moduleName, name, Object.class, false);
    }

    /// Returns the value of an exported constant or module variable of an installed module, as `type`: a new Java
    /// object that holds a copy of the value, never a view of the VM's storage, and never `null`.
    ///
    /// ```java
    /// // monsters.script: export const SKELETON: MonsterDef = MonsterDef { name: "skeleton", health: 30 }
    /// MonsterDef skeleton = vm.value("monsters", "SKELETON", MonsterDef.class);
    /// // export var spawnRates: Array<i32> = [3, 1, 4]
    /// int[] rates = vm.value("monsters", "spawnRates", int[].class);
    /// ```
    ///
    /// `type` chooses the form among those the value's type allows, as the method of an interface does for
    /// [#function(String, String, Class)], with boxes for the primitive types: `Integer` for `i32`, `Long` for
    /// `i64`, `Float` for `f32`, `Boolean` for `bool`, `String` for `string`, the class for the type of a Java
    /// class, any record declared or mapped to a struct; for a `List` or an `Array`, a new Java array of its
    /// element's form (`int[]`, `long[]`, `float[]`, `boolean[]`, `String[]`, a record's array, or arrays of those
    /// for nested collections) or an unmodifiable [List] of the elements' default forms; for a `Map`, an
    /// unmodifiable [java.util.SequencedMap]; for an `Option`, an [Optional], an [java.util.OptionalInt] for an
    /// `Option<i32>` or an [java.util.OptionalLong] for an `Option<i64>`; for an enum whose variants have no
    /// fields, the Java enum mapped to it ([Engine.Builder#mapEnum(Class, String)]) or `String` for the variant's
    /// name. [Object] gives the default form of [#value(String, String)]. The rules on exported declarations, on
    /// copies and on reloads are those of [#value(String, String)].
    ///
    /// The value is never `null`, nor the elements of the array it is: a form that could read `null` is refused
    /// whatever the value is now, so that a module's change of value never breaks a host that read it before. Such
    /// are the forms of a nullable type, such as `string?` or a Java class's, of an `Option` read as its
    /// payload's own class (`MonsterDef` for an `Option<MonsterDef>`, `null` for `None`), and of a collection of
    /// those read as an array. [#optionalValue(String, String, Class)] reads the first two as an [Optional], empty
    /// for `null` and `None`; [#value(String, String)] reads them all, with `null`.
    ///
    /// @param <T> the type of the value
    /// @param moduleName the name of the installed module
    /// @param name the name of the exported constant or variable
    /// @param type the class to read the value as
    /// @return the value
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed (a module whose top-level statements
    ///     are running is not installed yet), the module declares no constant or module variable `name`, does not
    ///     export it, `type` is a primitive class, or the value's type cannot cross to the host as `type`, or only
    ///     in a form that can read `null`; the message then shows both
    /// @throws IllegalStateException if this VM is unusable after a failed restore, or if a host function reads,
    ///     during a restore, a variable new to the save whose initialiser has not run yet
    /// @since 0.1.0
    public <T> T value(String moduleName, String name, Class<T> type) {
        requireReadable(moduleName, name, type, "type");
        return type.cast(requireNonNull(runtime.value(moduleName, name, type, true), name));
    }

    /// Returns the value of an exported constant or module variable of an installed module, as `type`, or empty
    /// for the `null` of a nullable type or the `None` of an `Option`: the reader of a value the module may leave
    /// out.
    ///
    /// ```java
    /// // monsters.script: export const BOSS: Option<MonsterDef> = None; export let title: string? = "crypt";
    /// Optional<MonsterDef> boss = vm.optionalValue("monsters", "BOSS", MonsterDef.class); // empty
    /// Optional<String> title = vm.optionalValue("monsters", "title", String.class); // "crypt"
    /// ```
    ///
    /// `type` is the class of the value itself: of the payload of an `Option<T>`, such as `MonsterDef` or
    /// `Integer`, when `T` is not itself an `Option` nor nullable. Every other form is that of
    /// [#value(String, String, Class)], whose rules apply, and a value of a type that is neither nullable nor an
    /// `Option` is always present.
    ///
    /// @param <T> the type of the value
    /// @param moduleName the name of the installed module
    /// @param name the name of the exported constant or variable
    /// @param type the class to read the value, or the payload of an `Option`, as
    /// @return the value, or empty for `null` or `None`
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed (a module whose top-level statements
    ///     are running is not installed yet), the module declares no constant or module variable `name`, does not
    ///     export it, `type` is a primitive class, or the value's type cannot cross to the host as `type`; the
    ///     message then shows both
    /// @throws IllegalStateException if this VM is unusable after a failed restore, or if a host function reads,
    ///     during a restore, a variable new to the save whose initialiser has not run yet
    /// @since 0.1.0
    public <T> Optional<T> optionalValue(String moduleName, String name, Class<T> type) {
        requireReadable(moduleName, name, type, "type");
        return Optional.ofNullable(type.cast(runtime.value(moduleName, name, type, false)));
    }

    /// Returns the elements of an exported `List` or `Array` constant or variable of an installed module, each as
    /// `elementType`: a new unmodifiable list, never a view of the VM's storage, whose elements are never `null`.
    ///
    /// ```java
    /// // monsters.script: export let all: List<MonsterDef> = [SKELETON, GHOUL];
    /// List<MonsterDef> all = vm.values("monsters", "all", MonsterDef.class);
    /// ```
    ///
    /// Each element takes the form [#value(String, String, Class)] gives a value of the element's type as
    /// `elementType`: a record declared or mapped to a struct, a box, `String`, a Java class, a Java enum or
    /// `String` for an enum, a Java array or a list for a nested collection. Its rules apply: an element type
    /// whose form could read `null`, such as `string?`, is refused.
    ///
    /// @param <T> the type of the elements
    /// @param moduleName the name of the installed module
    /// @param name the name of the exported constant or variable
    /// @param elementType the class to read each element as
    /// @return the elements, in order; empty for an empty collection
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed (a module whose top-level statements
    ///     are running is not installed yet), the module declares no constant or module variable `name`, does not
    ///     export it, its type is no `List` nor `Array`, `elementType` is a primitive class, or the elements cannot
    ///     cross to the host as `elementType`, or only in a form that can read `null`; the message then shows the
    ///     types
    /// @throws IllegalStateException if this VM is unusable after a failed restore, or if a host function reads,
    ///     during a restore, a variable new to the save whose initialiser has not run yet
    /// @since 0.1.0
    public <T> List<T> values(String moduleName, String name, Class<T> elementType) {
        requireReadable(moduleName, name, elementType, "elementType");
        var elements = (Object[]) requireNonNull(runtime.value(moduleName, name, elementType.arrayType(), true), name);
        return Arrays.stream(elements).map(elementType::cast).toList();
    }

    /// Checks the arguments of a typed reader of values.
    private void requireReadable(String moduleName, String name, Class<?> type, String typeParameter) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(name, "name");
        requireValueClass(type, typeParameter);
    }

    /// Checks `type`, named `typeParameter`, the class a typed reader of values reads as, here or in
    /// [CompiledModule#value(String, Class)].
    static void requireValueClass(Class<?> type, String typeParameter) {
        requireNonNull(type, typeParameter);
        if (type.isPrimitive()) {
            throw new IllegalArgumentException("cannot read a value as the primitive class " + type.getName()
                    + ": read it as its box, such as Integer.class for an i32");
        }
    }

    /// Returns the exported declarations of an installed module, in source order, with their kinds, types and the
    /// locations of their declarations: what the host can read with [#value(String, String)], call with
    /// [#function(String, String, Class)] or name, as [CompiledModule#exports()] lists them before installation.
    ///
    /// ```java
    /// for (var export : vm.exports("monsters")) {
    ///     if (export.type() instanceof TypeInfo.Struct struct && struct.records().contains(MonsterDef.class)) {
    ///         register(vm.value("monsters", export.name(), MonsterDef.class), export.location());
    ///     }
    /// }
    /// ```
    ///
    /// @param moduleName the name of the installed module
    /// @return the exports, unmodifiable; empty if the module exports nothing
    /// @throws NullPointerException if `moduleName` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed (a module whose top-level
    ///     statements are running is not installed yet)
    /// @throws IllegalStateException if this VM is unusable after a failed restore
    /// @since 0.1.0
    public List<Export> exports(String moduleName) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        return runtime.exports(moduleName);
    }

    /// Returns an instance of a host functional interface whose method raises an event the engine declares
    /// ([Engine.Builder#declareEvent(String, ScriptType...)]): each call runs the event's handlers, then
    /// returns.
    ///
    /// ```java
    /// public interface EntityHit { void hit(Monster target, int damage); }
    /// EntityHit entityHit = vm.event("entityHit", EntityHit.class);
    /// entityHit.hit(monster, 3);
    /// ```
    ///
    /// The interface follows the rules of [#defineFunction(String, Class, Object)]. Its method must take exactly
    /// the event's Java types (`int` for `i32`, `long` for `i64`, `float` for `f32`, `boolean` for `bool`, `String`
    /// for `string`, the class for the type of a Java class, the record the event was declared with for a struct)
    /// and return `void`. A call allocates nothing beyond what its handlers allocate, with or without records:
    /// the host builds its records, and the handlers read their components. The raiser is prepared as it is
    /// made, as an entry point is ([#function(String, String, Class)]); a module installed later subscribes its
    /// handlers without changing the raiser. The components of each record argument are read before any handler
    /// runs: an accessor that throws reaches the caller unchanged, and no handler runs. An argument passed as
    /// `null` throws a [NullPointerException] naming the parameter before anything runs.
    ///
    /// The handlers run in order: the modules in the order their installations began, and each module's
    /// handlers in declaration order. A handler that traps ends; what happens next is the listener's choice
    /// ([#setEventTrapListener(EventTrapListener)]): without one, the other handlers run, then the first trap
    /// is thrown with the later ones suppressed. A stack overflow becomes a [TrapKind#CALL_DEPTH_EXCEEDED]
    /// trap. A call from Java code a script called raises the event in the middle of that script, as a nested
    /// raise.
    ///
    /// @param <F> the interface's type
    /// @param path the event's path, such as `entityHit` or `player.enteredArea`
    /// @param functionalInterface the host interface
    /// @return an implementation of `functionalInterface` that raises the event
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if the engine declares no event `path`, `functionalInterface` is not a
    ///     host interface, or its method does not take exactly the event's Java types or does not return
    ///     `void`; the message then shows both
    /// @since 0.1.0
    public <F> F event(String path, Class<F> functionalInterface) {
        runtime.requireUsable();
        requireNonNull(path, "path");
        requireNonNull(functionalInterface, "functionalInterface");
        return runtime.events().event(path, functionalInterface);
    }

    /// Raises an event the engine declares with boxed arguments: the convenient form of
    /// [#event(String, Class)] for tools and tests.
    ///
    /// @param path the event's path, such as `entityHit` or `player.enteredArea`
    /// @param arguments the arguments, one per parameter, boxed: an `Integer` for `i32`, a `Long` for `i64`, a
    ///     `Float` for `f32`, a `Boolean` for `bool`, a `String` for `string`, an instance of the class for the
    ///     type of a Java class, an instance of the record the event was declared with for a struct
    /// @throws NullPointerException if `path` or `arguments` is `null`, or an element of `arguments` is `null`
    /// @throws IllegalArgumentException if the engine declares no event `path`, `arguments` has not one element
    ///     per parameter, or an argument is not of its parameter's type
    /// @throws ScriptTrap if a handler traps and there is no listener, or the listener throws it
    /// @since 0.1.0
    public void raise(String path, @Nullable Object... arguments) {
        runtime.requireUsable();
        requireNonNull(path, "path");
        requireNonNull(arguments, "arguments");
        runtime.events().raise(path, arguments);
    }

    /// Sets the listener that receives each trap of an event handler, or removes it. With a listener, each
    /// handler that traps is reported to it once its frames are unwound; returning continues the dispatch with
    /// the next handler, and throwing stops it ([EventTrapListener]). Without one, the default, every handler
    /// runs, then the first trap is thrown with the later ones as suppressed exceptions
    /// ([Throwable#getSuppressed()]).
    ///
    /// @param listener the listener, or `null` for none
    /// @since 0.1.0
    public void setEventTrapListener(@Nullable EventTrapListener listener) {
        runtime.requireUsable();
        runtime.events().setListener(listener);
    }

    /// Returns a handle on the snippet `text`: an instance of a host functional interface whose method evaluates the
    /// snippet on each call and returns its result. Results are passed unboxed.
    ///
    /// ```java
    /// var check = "roll(\"1d20\") + character.current.MOD >= 12";
    /// BooleanSupplier condition = vm.snippet(check, BooleanSupplier.class);
    /// if (condition.getAsBoolean()) { ... }
    /// ```
    ///
    /// A snippet is the contents of a block: statements, each ending with `;` (the last one too), then an optional
    /// trailing expression. It sees this VM's global definitions and the predeclared names, such as `print` and
    /// `math`; its `let`, `var` and `const` declare locals. The interface follows the rules of
    /// [#defineFunction(String, Class, Object)]; its method takes no parameters, and its return type states the
    /// snippet's result: `int` (`i32`), `long` (`i64`), `float` (`f32`), `boolean` (`bool`), `String` (`string`) or
    /// a class the engine declares (its type) for a snippet that must end with a trailing expression of that type,
    /// or one assignable to it; a record the engine declares or maps as a struct, for a snippet that must end with
    /// a value of that struct, returned as a new instance of that record; or `void` for a statement block
    /// (`Runnable`). The snippet is compiled now, unless this VM or its engine has it in its snippet cache already.
    ///
    /// The handle stays valid for the life of the VM, whatever happens to the definitions it uses. After a
    /// redefinition that retired one of them, its next call compiles the snippet again (or finds it in a cache), so
    /// **a call of the handle may compile**, and throws a [CompilationException] if the snippet no longer compiles;
    /// a later call tries again. A host that calls handles from host functions deep in a script's recursion should
    /// precompile them with [Engine#compileSnippet(String, ScriptType, VmDefinitions)] after changing definitions,
    /// so that their next call only installs the compiled snippet, or call [#prepare()], which relinks every stale
    /// handle now. A trap in a call is thrown as a [ScriptTrap], and a stack overflow becomes a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap.
    ///
    /// The handle is prepared as it is made, as an entry point is ([#function(String, String, Class)]): a call of a
    /// compiled handle allocates nothing beyond what the snippet allocates and the record it returns; taking one
    /// takes a fraction of a millisecond, so a host takes it once and keeps it.
    ///
    /// @param <F> the interface's type
    /// @param text the snippet's text
    /// @param functionalInterface the host interface
    /// @return an implementation of `functionalInterface` that evaluates the snippet
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or its method takes
    ///     parameters or returns a type with no script type
    /// @throws CompilationException if the snippet has compile errors, among them a result that is not of the
    ///     interface's return type; it carries every diagnostic
    /// @since 0.1.0
    public <F> F snippet(String text, Class<F> functionalInterface) {
        runtime.requireUsable();
        requireNonNull(text, "text");
        requireNonNull(functionalInterface, "functionalInterface");
        var javaClasses = engine.state().javaClasses();
        var resultType = SnippetInterfaces.resultTypeOf(functionalInterface, javaClasses);
        var expected = HostTypes.expectedResultOf(resultType, javaClasses);
        return runtime.snippets().handle(text, expected, functionalInterface);
    }

    /// Installs a snippet compiled by this VM's engine, and returns a handle on it: the same as
    /// [#snippet(String, Class)], for a snippet compiled in the background with
    /// [Engine#compileSnippet(String, ScriptType, VmDefinitions)]. A snippet compiled with no stated result
    /// type, by [Engine#compileSnippet(String, VmDefinitions)], has no handle: it only fills the engine's cache for
    /// [#evaluate(String)].
    ///
    /// The global definitions the snippet uses must still have the signatures they had in the snapshot it was
    /// compiled against; definitions added since do not matter. The interface's method must return the type the
    /// snippet was compiled for; a snippet compiled for `string?` or the nullable type of a class also fits a
    /// method returning `String` or that class, which then returns `null` when the snippet's result is `null`.
    /// Like any handle, the returned one may compile the snippet's text again at a call after a redefinition
    /// retired a definition it uses.
    ///
    /// @param <F> the interface's type
    /// @param snippet the compiled snippet
    /// @param functionalInterface the host interface
    /// @return an implementation of `functionalInterface` that evaluates the snippet
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `snippet` was compiled by another engine or with no stated result
    ///     type, `functionalInterface` is not a host interface, its method takes parameters, or its return type is
    ///     not the snippet's result type
    /// @throws DefinitionsChangedException if a global definition the snippet uses changed, or is not defined in
    ///     this VM; it names the first such definition, in the order the snippet first uses them
    /// @since 0.1.0
    public <F> F snippet(CompiledSnippet snippet, Class<F> functionalInterface) {
        runtime.requireUsable();
        requireNonNull(snippet, "snippet");
        requireNonNull(functionalInterface, "functionalInterface");
        if (snippet.engine() != engine) {
            throw new IllegalArgumentException("the snippet was compiled by another engine than this VM's");
        }
        var compiledType = snippet.resultType()
                .orElseThrow(() -> new IllegalArgumentException(
                        "the snippet was compiled with no stated result type, so it cannot be given a typed handle; "
                                + "compile it with a result type"));
        var interfaceType = SnippetInterfaces.resultTypeOf(
                functionalInterface, engine.state().javaClasses());
        if (!returnsCompiledType(interfaceType, compiledType)) {
            throw new IllegalArgumentException("the snippet was compiled for the result type '" + compiledType
                    + "', but the method of " + functionalInterface.getName() + " returns '" + interfaceType + "'");
        }
        return runtime.snippets().handle(snippet.key(), snippet.compilationResult(), functionalInterface);
    }

    /// Evaluates the snippet `text` with no stated result type, and returns its result: the convenient form for a
    /// console or a one-off condition.
    ///
    /// ```java
    /// vm.evaluate("gold += 100; gold"); // 200, an Integer
    /// ```
    ///
    /// The snippet's trailing expression, if it has a value, gives the result, of any type the host can receive;
    /// otherwise the snippet has no value. A statement ends with `;`, the last one too: `gold += 100` is a compile
    /// error, and `gold += 100;` a snippet without a value. It is compiled, unless this VM or its engine has it in
    /// its snippet cache already (see [#snippet(String, Class)] for what a snippet sees); a host fills the engine's
    /// cache ahead of time with [Engine#compileSnippet(String, VmDefinitions)]. A stack overflow becomes a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap.
    ///
    /// @param text the snippet's text
    /// @return the result, boxed: an `Integer` for `i32`, a `Long` for `i64`, a `Float` for `f32`, a `Boolean` for
    ///     `bool`, a `String` for `string`, the object itself for the type of a Java class, a new instance of its
    ///     primary record for a struct; `null` without a value, or for a `null` result
    /// @throws NullPointerException if `text` is `null`
    /// @throws CompilationException if the snippet has compile errors, among them a value the host cannot
    ///     receive: a sum type, an `Option`, a `Result`, or a struct without a primary record; it carries every
    ///     diagnostic
    /// @throws ScriptTrap if the snippet traps
    /// @since 0.1.0
    public @Nullable Object evaluate(String text) {
        runtime.requireUsable();
        requireNonNull(text, "text");
        return runtime.snippets().evaluate(text);
    }

    /// Runs the snippet `text` as a console line in the global scope, and returns the static type of its result and
    /// the inspection text of its value, as [#inspect()] shows values: the developer's view of a value of any type,
    /// collections, structs and sum values included, which [#evaluate(String)] refuses.
    ///
    /// ```java
    /// vm.console("[1, 2, 3]"); // ConsoleResult[type=List<i32>, text=[1, 2, 3]]
    /// ```
    ///
    /// The snippet is the one [#evaluate(String)] would run, and is cached the same way; without a value, both the
    /// type and the text are `()`. The value is held only while it is shown: the VM keeps nothing of it.
    ///
    /// @param text the snippet's text
    /// @return the result's type and text
    /// @throws NullPointerException if `text` is `null`
    /// @throws CompilationException if the snippet has compile errors; it carries every diagnostic
    /// @throws ScriptTrap if the snippet traps
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public ConsoleResult console(String text) {
        runtime.requireUsable();
        requireNonNull(text, "text");
        return runtime.snippets().console(text);
    }

    /// Runs the snippet `text` as a console line in the scope of the installed module `moduleName`, and returns the
    /// static type of its result and the inspection text of its value, as [#console(String)] does.
    ///
    /// ```java
    /// vm.console("combat", "hits += 1; hits");    // a private variable, read and written
    /// vm.console("combat", "damage(Enemy { hp: 3 })"); // a private function and type
    /// ```
    ///
    /// The snippet sees what a function body of the module sees: its private and exported names, its imports, then
    /// the global scope. It can read and assign the module's `var` variables, call its private functions, methods
    /// and operators, construct and match its types, and take its functions as values; it declares nothing, and
    /// cannot subscribe, as any snippet. It runs as the module's code, on the module's budget and time. A trap in
    /// the module's functions, or a budget trap, counts as the module's fault ([#faultCount(String)]); another trap
    /// in the snippet's own code counts against no module, so that a mistake typed in a console does not bring the
    /// module closer to being disabled.
    /// In a disabled module ([#disableModule(String)]), it runs and reaches the module's variables, and every call
    /// of the module's functions traps with [TrapKind#MODULE_DISABLED]. It is compiled against the module's
    /// installation, and cached in this VM until that installation ends.
    ///
    /// @param moduleName the name of an installed module
    /// @param text the snippet's text
    /// @return the result's type and text
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws CompilationException if the snippet has compile errors; it carries the snippet's diagnostics only,
    ///     never the module's own
    /// @throws ScriptTrap if the snippet traps
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public ConsoleResult console(String moduleName, String text) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(text, "text");
        return runtime.console(moduleName, text);
    }

    /// Evaluates the snippet `text` with no stated result type in the scope of the installed module `moduleName`,
    /// and returns its result, as [#evaluate(String)] does: what [#console(String, String)] sees, with the result
    /// a host can receive.
    ///
    /// @param moduleName the name of an installed module
    /// @param text the snippet's text
    /// @return the result, boxed as [#evaluate(String)] boxes it; `null` without a value, or for a `null` result
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws CompilationException if the snippet has compile errors, among them a value the host cannot
    ///     receive; it carries the snippet's diagnostics only
    /// @throws ScriptTrap if the snippet traps
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public @Nullable Object evaluateInModule(String moduleName, String text) {
        runtime.requireUsable();
        requireNonNull(moduleName, "moduleName");
        requireNonNull(text, "text");
        return runtime.evaluateInModule(moduleName, text);
    }

    /// Saves this VM's state: the values of the variables of its installed modules, of its writable host variables
    /// of script-value types (`i32`, `i64`, `f32`, `bool`, `string`, their nullable forms, and structs whose fields
    /// are of such types), the collections, function values and subscriptions they reach, the subscriptions of its
    /// events, its random generator if its engine has one, the host arrays the engine opts into saves
    /// ([Engine.Builder#saveHostArray(String)]), its coroutines (the clock, in seconds or in ticks
    /// ([#advance(float)], [#advanceTick()]), each live coroutine's function, starting module, wait and live frame
    /// variables, and the ended ones a handle or an owner still names), and the Java objects all of these hold,
    /// through the engine's codecs ([Engine.Builder#declareCodec(String, Class, ValueCodec)]). Code is not saved:
    /// the modules' names and the types and identities of their functions are, so that the state can be matched to
    /// the code it is restored with. `let` and `var` module variables are state; their initialisers do not run
    /// again on a restore. Host variables of Java types are the host's: a save records their paths and types only.
    /// A collection's capacity and a map's removed entries are not state, since no script can observe them: a
    /// restored collection's capacity is its length.
    ///
    /// The same state always saves to the same bytes, provided the codecs are deterministic. That is a property
    /// of the writer: [SavedVm#parse(byte\[\])] also accepts a file whose encodings differ from the writer's. A
    /// VM is saved only between calls into it: never from a host function, a callback, an event handler's trap
    /// listener or a codec. While it saves, every method of the VM and of its handles ([GlobalVariable],
    /// [HostArray], [VmRandom], entry points, snippet handles) throws an [IllegalStateException], so a codec
    /// cannot call it. Saving changes nothing in the VM.
    ///
    /// @return the save, a new array
    /// @throws IllegalStateException if a call into the VM or a transaction is running or the VM is being saved;
    ///     if VM state holds a Java object whose class has no codec and which is no constant of a declared enum
    ///     class, or a codec throws, naming the value's path (`combat.target`, `global player.gold`,
    ///     `game.items[3].owner`), with the codec's exception as the cause
    /// @since 0.1.0
    public byte[] save() {
        return runtime.save();
    }

    /// Saves the state of the installed modules named `moduleNames` only, with everything else [#save()] saves:
    /// the writable host variables, the host arrays, the random generator and the clock. The other modules' state
    /// is left out: their variables, the subscriptions they own and the coroutines they started. A game saves this
    /// way when some modules' state is not the player's, such as a tool's or a mod's that rebuilds itself.
    ///
    /// What the saved state refers to of a module left out is saved as code, never dropped: a function value of
    /// one of its functions, lambdas or handlers is saved as that function's identity, and a value of one of its
    /// types as a value of that type, as for any module. What is state of a module left out cannot be saved
    /// without it: a variable, element or capture of the saved state that holds an active subscription the module
    /// owns, or a live coroutine it started, or a saved coroutine that waits for one, fails the save with an
    /// [IllegalStateException] naming where. Subscriptions a module left out owns, and live coroutines it
    /// started, that the saved state does not hold are not saved: the event lists keep the saved modules'
    /// subscriptions only, in their order. A coroutine a saved module started is saved whatever module its
    /// function belongs to.
    ///
    /// The save restores as a save of a VM in which only the saved modules were installed
    /// ([#restore(SavedVm, List, Migration)]): a module left out and passed to the restore is a module new to the
    /// save, which runs its top-level statements, comes after the saved modules in the order of event handlers,
    /// and from then on is the module the saved function values of it call.
    ///
    /// @param moduleNames the names of the installed modules whose state to save, possibly none
    /// @return the save, a new array
    /// @throws NullPointerException if `moduleNames` or one of its elements is `null`
    /// @throws IllegalArgumentException if a name is not that of an installed module
    /// @throws IllegalStateException as [#save()] does; if the saved state holds an active subscription of a
    ///     module left out, a live coroutine one started, or a coroutine waiting for one, naming where
    /// @since 0.1.0
    public byte[] save(Set<String> moduleNames) {
        requireNonNull(moduleNames, "moduleNames");
        var names = Set.copyOf(moduleNames);
        return runtime.save(names);
    }

    /// Restores `save` into this VM with `modules`, resolving every mismatch between the save and the modules with
    /// [Migration#DEFAULT]: the same as `restore(save, modules, Migration.DEFAULT)`.
    ///
    /// @param save the save, parsed
    /// @param modules the modules to install, in a dependency order, as [Engine#compileAll(List, VmDefinitions)]
    ///     returns them for this VM's definitions
    /// @return every mismatch resolved otherwise than by `fail`, in the order the matcher met them
    /// @throws NullPointerException if an argument or a module is `null`
    /// @throws IllegalArgumentException if a module was compiled by another engine, or two have one name
    /// @throws InvalidSaveException if the save holds what this VM's engine refuses: a struct without fields
    ///     whose name is no engine struct without fields; or if the save holds the state of the built-in random
    ///     generator and this VM's engine has none, or the other way round ([SavedVm#holdsGenerator()])
    /// @throws StateMismatchException if a mismatch is not resolved, the VM unchanged
    /// @throws DefinitionsChangedException if a module does not match this VM's definitions, the VM unchanged
    /// @throws IllegalStateException if a module was ever installed in this VM, a call into it is running, it is
    ///     being saved or restored, or a restore failed in it; if, in a metered VM, a module owns more
    ///     subscriptions in the save than [ResourceLimits#maxSubscriptions()] allows, or started more live
    ///     coroutines than [ResourceLimits#maxCoroutines()] allows, refused before anything changed, the VM
    ///     unchanged and usable; if the restore fails once it began changing the VM, which is then
    ///     unusable; among such failures, if code an initialiser ran used a variable before its
    ///     initialiser ran: the message names the variable used and the initialiser running
    /// @throws ScriptTrap if an initialiser of a variable new to the state traps, the VM then unusable
    /// @see #restore(SavedVm, List, Migration)
    /// @since 0.1.0
    public List<Mismatch> restore(SavedVm save, List<CompiledModule> modules) {
        return restore(save, modules, Migration.DEFAULT);
    }

    /// Restores `save` into this VM, a VM in which no module was ever installed, with `modules`, which the host
    /// compiled for it: binds the saved state to the modules, asking `migration` how to resolve each mismatch
    /// between them, and continues exactly where the saved VM stopped.
    ///
    /// The host first declares on this VM everything that is not script state, as it did on the saved VM: host
    /// functions, constants, read-only variables, host variables of Java types, replacement permissions and the
    /// arrays of host arrays. A module the save lists replaces the functions its code replaces without this VM's
    /// permission, which the saved VM gave: so a module that replaces a function another module of the list
    /// publishes, which this VM cannot permit before the restore installs the publisher, is restored too; where
    /// two modules replace one function, the one later in the saved order is in force, as it was in the saved
    /// VM. A module new to the save needs this VM's permission. The modules are installed in list order
    /// without running their top-level statements: each module variable takes its saved value; a variable new
    /// to the code, or one a resolution resets, runs its initialiser, in declaration order, module by module; a
    /// module new to the save runs its top-level statements. Saved modules keep their order among each other,
    /// which orders event handlers; new modules come after them, in list order, which `compileAll` fixes by
    /// imports and module names. The saved writable host variables of script-value types, the host arrays the
    /// engine saves and the random generator take their saved values; event subscriptions are listed again in
    /// their saved order. A save holds the generator's state exactly when the engine that wrote it has the
    /// built-in generator ([Engine.Builder#builtInRandom(boolean)]), and restores only into a VM of an engine that
    /// agrees: the state is never dropped, and a generator never seeded in its place.
    ///
    /// Every mismatch is collected first, and the migration asked about each (see [Mismatch]); while the save is
    /// matched, codecs and the migration run, and every method of this VM throws an [IllegalStateException]. If a
    /// mismatch is left unresolved, or a module does not match this VM's definitions, the restore throws before it
    /// changes anything, and this VM can be used as before. Once it began changing the VM, there is no going back:
    /// if an initialiser traps, or anything else fails, this VM is unusable, and every later call of a method of
    /// it or of its handles throws an [IllegalStateException]; the host discards it. While the initialisers run,
    /// the methods that change the VM's modules or definitions throw an [IllegalStateException].
    ///
    /// The initialisers run with the restored state live, so a function value or a subscription it holds may run
    /// code that uses a variable new to the state, or one a resolution reset, before its initialiser ran, which the
    /// compiler forbids in a module's own code: the use itself, a read or an assignment, whatever the variable's
    /// type, fails the restore with an [IllegalStateException] naming the variable used and the initialiser
    /// running, and so does a handle a host function takes with [#variable(String)] on a published variable whose
    /// initialiser has not run. An event an initialiser raises reaches the handlers and restored subscriptions of
    /// the modules before its own, and the subscriptions its module's initialisers made; its module's restored
    /// subscriptions and those of later modules are listed once its initialisers ran.
    ///
    /// @param save the save, parsed; it may be restored into several VMs
    /// @param modules the modules to install, in a dependency order, as [Engine#compileAll(List, VmDefinitions)]
    ///     returns them for this VM's definitions
    /// @param migration how to resolve each mismatch
    /// @return every mismatch resolved otherwise than by `fail`, in the order the matcher met them
    /// @throws NullPointerException if an argument or a module is `null`
    /// @throws IllegalArgumentException if a module was compiled by another engine, or two have one name
    /// @throws InvalidSaveException if the save holds what this VM's engine refuses: a struct without fields
    ///     whose name is no engine struct without fields; or if the save holds the state of the built-in random
    ///     generator and this VM's engine has none, or the other way round ([SavedVm#holdsGenerator()])
    /// @throws StateMismatchException if a mismatch is not resolved, the VM unchanged
    /// @throws DefinitionsChangedException if a module does not match this VM's definitions, every difference
    ///     listed, the VM unchanged
    /// @throws IllegalStateException if a module was ever installed in this VM, a call into it is running, it is
    ///     being saved or restored, or a restore failed in it; if, in a metered VM, a module owns more
    ///     subscriptions in the save than [ResourceLimits#maxSubscriptions()] allows, or started more live
    ///     coroutines than [ResourceLimits#maxCoroutines()] allows, refused before anything changed, the VM
    ///     unchanged and usable; if the restore fails once it began changing the VM, which is then
    ///     unusable; among such failures, if code an initialiser ran used a variable before its
    ///     initialiser ran: the message names the variable used and the initialiser running
    /// @throws ScriptTrap if an initialiser of a variable new to the state traps, the VM then unusable
    /// @throws RuntimeException what [Migration#resolve(Mismatch)] throws, as it is, before anything changed: this
    ///     VM can be used as before; an [Error] it or a converter throws propagates the same way (an exception a
    ///     converter throws rejects its value instead: [Mismatch.ValueRejected])
    /// @since 0.1.0
    public List<Mismatch> restore(SavedVm save, List<CompiledModule> modules, Migration migration) {
        requireNonNull(save, "save");
        requireNonNull(modules, "modules");
        requireNonNull(migration, "migration");
        var results = new ArrayList<CompilationResult>();
        for (var module : modules) {
            requireNonNull(module, "a module");
            if (module.engine() != engine) {
                throw new IllegalArgumentException(
                        "module '" + module.moduleName() + "' was compiled by another engine than this VM's");
            }
            results.add(module.compilationResult());
        }
        return runtime.restore(save.bytes(), save.directory(), results, migration);
    }

    /// Reloads `sources` into this VM with [Migration#DEFAULT]: compiles them for a reload against its definitions
    /// ([Engine#compileReload(List, VmDefinitions)]), then installs them ([#installReload(List, Migration)]).
    ///
    /// @param sources the sources of the modules to replace and add
    /// @return every mismatch resolved otherwise than by `fail`, then every function slot retired because its
    ///     function's layout changed or it is not in the new code ([Mismatch.FunctionMissing])
    /// @throws NullPointerException if `sources` or one of its elements is `null`
    /// @throws IllegalArgumentException as [Engine#compileReload(List, VmDefinitions)] does
    /// @throws CompilationException if a source has compile errors, or sources import each other, directly or
    ///     through an installed module
    /// @throws StateMismatchException as [#installReload(List, Migration)] does
    /// @throws DefinitionsChangedException as [#installReload(List, Migration)] does
    /// @throws IllegalStateException as [#installReload(List, Migration)] does
    /// @throws ScriptTrap as [#installReload(List, Migration)] does
    /// @since 0.1.0
    public List<Mismatch> reload(List<Source> sources) {
        return reload(sources, Migration.DEFAULT);
    }

    /// Reloads `sources` into this VM, asking `migration` how to resolve each mismatch: compiles them for a reload
    /// against its definitions ([Engine#compileReload(List, VmDefinitions)]), then installs them
    /// ([#installReload(List, Migration)]).
    ///
    /// @param sources the sources of the modules to replace and add
    /// @param migration how to resolve each mismatch
    /// @return every mismatch resolved otherwise than by `fail`, then every function slot retired because its
    ///     function's layout changed or it is not in the new code ([Mismatch.FunctionMissing])
    /// @throws NullPointerException if `sources`, one of its elements or `migration` is `null`
    /// @throws IllegalArgumentException as [Engine#compileReload(List, VmDefinitions)] does
    /// @throws CompilationException if a source has compile errors, or sources import each other, directly or
    ///     through an installed module
    /// @throws StateMismatchException as [#installReload(List, Migration)] does
    /// @throws DefinitionsChangedException as [#installReload(List, Migration)] does
    /// @throws IllegalStateException as [#installReload(List, Migration)] does
    /// @throws ScriptTrap as [#installReload(List, Migration)] does
    /// @throws RuntimeException as [#installReload(List, Migration)] does: what `migration`'s `resolve` throws
    /// @since 0.1.0
    public List<Mismatch> reload(List<Source> sources, Migration migration) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(migration, "migration");
        return installReload(engine.compileReload(sources, definitions()), migration);
    }

    /// Replaces modules of this VM with new versions, and adds new modules, in one step, keeping its state: the
    /// modules, compiled by [Engine#compileReload(List, VmDefinitions)], are replacements of the modules of their
    /// names installed in this VM, or additions.
    ///
    /// The state of every module goes through a save and a restore in memory, against the modules as they will
    /// be: a value whose type changed is converted as a [restore][#restore(SavedVm, List, Migration)] converts
    /// it, asking `migration` about each mismatch, with the same outcome; Java objects and event subscriptions
    /// stay the same objects. A replaced module keeps its position, so its event handlers keep their place
    /// among the other modules'; additions come after the installed modules. What a replaced module's old
    /// version handed out stays valid as long as its meaning did not change, decided by the layouts of the
    /// types it reaches, never by their names: a variable keeps its cells, an exported function its call sites,
    /// those of handles from [#function(String, String, Class)] included, and a function value Java holds runs
    /// the new version of its function. Otherwise calls through them trap with `function unavailable`; such a
    /// function value is listed in the result. A function value Java holds follows its function by its exact
    /// identity only: one of a lambda whose body changed, or of a function the migration renamed or rebound,
    /// traps, even where the state's values of it are bound to the edited lambda or to the other function.
    ///
    /// Then, module by module in the list's order, a replaced module's new variables, and those a resolution reset,
    /// run their initialisers in declaration order, and an addition runs its top-level statements; then the
    /// module's declared event handlers are registered. An event an initialiser raises reaches every subscription
    /// the reload kept, with its new handler, and the declared handlers of the modules outside the batch and of
    /// those before its own, but neither its own module's declared handlers nor a later one's. As on a
    /// [restore][#restore(SavedVm, List, Migration)], code the state holds may use a variable new to the state, or
    /// one a resolution reset, before its initialiser ran: the use fails the reload with an [IllegalStateException]
    /// naming the variable used and the initialiser running, and the reload is rolled back. A module's published
    /// variables are defined once its initialisers ran, as at an installation.
    ///
    /// Every check runs, and every mismatch is collected, before anything changes: if one fails, this VM can be
    /// used as before. While the state is matched, the migration runs, and every method of this VM throws an
    /// [IllegalStateException]. Once the reload began changing the VM, until it returns, a method that changes
    /// this VM's modules or definitions throws an [IllegalStateException], whatever calls it: an initialiser's
    /// host function included. If an initialiser traps, or anything else fails, an [Error] included, the reload
    /// is rolled back: this VM is as it was before, its modules, definitions, state, subscriptions, random
    /// generator and host variables, and every handle taken before runs the old code. What the new code handed
    /// out meanwhile, a handle to a new function or a new function value Java holds, traps with `function
    /// unavailable`; a [GlobalVariable] of a new definition refuses every use; and the subscriptions it made
    /// are withdrawn from their events. The rollback does not undo what the new code did outside this VM's
    /// state: what it printed, what the host functions it called did, the objects it gave Java and the Java
    /// objects it changed, the elements it wrote into host arrays, the subscriptions that existed before and
    /// that it cancelled through their handles, and what the handlers its events ran did outside this VM. Only
    /// if the rollback itself fails is this VM unusable, every later call of a method of it or of its handles
    /// then throwing an [IllegalStateException].
    ///
    /// A global definition a replaced module published and its new version publishes again, with a signature that
    /// reaches the same layouts, is kept: handles from [#variable(String)], snippet handles and the values of
    /// its path stay valid. Any other the old version published is retired: its [GlobalVariable] handles refuse
    /// every use, snippet handles compile their text again at their next call, and a module outside the batch
    /// that uses it refuses the reload. A function a replaced module replaced must be replaced again by its new
    /// version, since the function it replaced is gone; a function another module replaced cannot change. The
    /// batch's new definitions, and the functions it replaces for the first time with this VM's permission, are
    /// defined once their module's initialiser ran, as [#install(CompiledModule)] does.
    ///
    /// One batch cannot hold both a module that publishes a function and a module that replaces it: each fails
    /// to compile (E0306), as in one [#loadAll(List)]; so no reload changes the signature of a function a
    /// module replaced.
    ///
    /// @param modules the modules, as [Engine#compileReload(List, VmDefinitions)] returns them
    /// @param migration how to resolve each mismatch
    /// @return every mismatch resolved otherwise than by `fail`, in the order the matcher met them, then every
    ///     function slot retired because its function's layout changed or it is not in the new code
    ///     ([Mismatch.FunctionMissing])
    /// @throws NullPointerException if an argument or a module is `null`
    /// @throws IllegalArgumentException if a module was compiled by another engine, or not for a reload, or two
    ///     have one name
    /// @throws StateMismatchException if a mismatch is not resolved, the VM unchanged
    /// @throws DefinitionsChangedException if a module of the batch does not match this VM's definitions, if an
    ///     installed module outside the batch uses a definition the batch changes or removes, if a replaced
    ///     module's new version no longer replaces a function it replaced, or if the batch changes or removes a
    ///     function another module replaced, every difference listed, the VM unchanged
    /// @throws IllegalStateException if a call into this VM is running, it is being saved, restored or reloaded,
    ///     or a restore or a reload failed in it; if a module of the batch is disabled ([#disableModule(String)]),
    ///     the VM unchanged; if the reload's rollback fails, the VM then unusable; if code an
    ///     initialiser ran used a variable before its initialiser ran, the reload rolled back: the message names
    ///     the variable used and the initialiser running
    /// @throws ScriptTrap if an initialiser traps, the reload rolled back
    /// @throws RuntimeException what [Migration#resolve(Mismatch)] throws, as it is, before anything changed: the
    ///     VM unchanged; an [Error] it or a converter throws propagates the same way (an exception a converter
    ///     throws rejects its value instead: [Mismatch.ValueRejected])
    /// @since 0.1.0
    public List<Mismatch> installReload(List<CompiledModule> modules, Migration migration) {
        requireNonNull(modules, "modules");
        requireNonNull(migration, "migration");
        var results = new ArrayList<CompilationResult>();
        for (var module : modules) {
            requireNonNull(module, "a module");
            if (module.engine() != engine) {
                throw new IllegalArgumentException(
                        "module '" + module.moduleName() + "' was compiled by another engine than this VM's");
            }
            if (!module.compiledForReload()) {
                throw new IllegalArgumentException("module '" + module.moduleName()
                        + "' was not compiled for a reload; compile it with compileReload");
            }
            results.add(module.compilationResult());
        }
        return runtime.reload(results, migration);
    }

    /// Returns this VM's random generator: the one scripts draw from with `random`, so that host functions, such as
    /// a dice roller, draw from the same deterministic sequence. A new VM's generator is seeded with `0`; the host
    /// seeds it with [VmRandom#seed(long)]. A VM of an engine without the built-in generator
    /// ([Engine.Builder#builtInRandom(boolean)]) has none.
    ///
    /// @return the generator of this VM, always the same object
    /// @throws IllegalStateException if this VM is unusable after a failed restore, or its engine has no built-in
    ///     generator
    /// @since 0.1.0
    public VmRandom random() {
        runtime.requireUsable();
        if (!engine.builtInRandom()) {
            throw new IllegalStateException("this VM has no random generator: its engine was built with "
                    + "builtInRandom(false), so the host passes scripts generators of its own");
        }
        return random;
    }

    /// Returns the size of this VM: the bytes of its live script data, in a model of what the data takes, which
    /// [ResourceLimits#maxVmSize()] limits. Each collection counts a header of 64 bytes and 24 per column, and
    /// a row per element: 1 byte per `bool` or tag, 4 per `i32` or `f32`, 8 per `i64` or reference, 21 more per map
    /// entry. Each string held by a variable, an element or a capture counts 48 bytes and 2 per UTF-16 unit,
    /// once per place that holds it; each function value with captures counts 96 bytes and 8 per capture; each live
    /// coroutine 96 bytes and 4 or 8 per frame variable and result value; each variable its width. Between calls it
    /// depends on the state alone, whatever led to it.
    ///
    /// It is not the length of a save, and bounds none: a save writes the data more compactly, each string once,
    /// but adds the names its schema needs and the bytes the codecs write for Java objects, which this counts as a
    /// reference each. Only saving gives a save's length.
    ///
    /// A VM of an engine built with metering ([Engine.Builder#metering(boolean)]) keeps the size up to date as its
    /// data changes, so this returns at once; any other VM computes it by walking its state.
    ///
    /// @return the size of this VM, in bytes
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public long size() {
        runtime.requireUsable();
        return runtime.size();
    }

    /// Returns the bytes charged to the allocation budget ([ResourceLimits#allocationBudget()]) of this VM since it
    /// was created: a counter that only grows, which a host samples before and after a call to learn what the call
    /// charged, or around a frame, a test or a session.
    ///
    /// ```java
    /// var before = vm.allocatedBytes();
    /// update.update(dt);
    /// assert vm.allocatedBytes() == before : "the frame allocated script data";
    /// ```
    ///
    /// It counts what scripts allocate in the budget's model, each string, collection storage and growth,
    /// copy on write, function value with captures, subscription and coroutine frame, charged before it is made,
    /// whether the call then returned or trapped, and the bytes an event handler's trap is charged; nothing else.
    /// It is exact and deterministic: the same calls on the same state charge the same bytes on every machine,
    /// whatever the JIT, the garbage collector or the heap do. It is not the JVM's allocation: a call that
    /// charges nothing may still allocate on the heap (a record returned to the host, a trap's exception, the
    /// JVM's own linking of a first call), which only the JVM can measure; the guide's performance page lists
    /// both. Every call, the host's and the nested ones, transactions, installations, restores' initialisers and
    /// ticks, adds to the same counter; [#moduleTimings()] splits it per module in a timed engine.
    ///
    /// Reading it costs a few additions, and keeping it nothing beyond the charges a metered VM makes anyway.
    /// [ResourceLimits#withAllocationBudget(long)] with a budget of 0 makes a call that charges anything trap
    /// instead.
    ///
    /// @return the bytes charged since this VM was created
    /// @throws IllegalStateException if this VM's engine is not metered ([Engine.Builder#metering(boolean)]), so
    ///     that nothing is charged
    /// @since 0.1.0
    public long allocatedBytes() {
        var meter = runtime.meter();
        if (meter == null) {
            throw new IllegalStateException("this VM's engine is not metered, so no allocation is charged: build it "
                    + "with metering(true) to count what scripts allocate");
        }
        return meter.chargedBytes();
    }

    /// Returns how many traps of the module `module` left script control since this VM was created: each trap
    /// whose [ScriptTrap#moduleName()] names the module counts once, where it first left script code, whether it
    /// left a call from the host, a Java callback that host code then caught, or an event handler, which the
    /// dispatch went on after. A trap of a handler that calls a function a reload or a failed installation made
    /// unavailable counts against the module that subscribed the handler, whose code called it. A budget or
    /// VM-size trap that left an event handler counts against the handler's module, which spent the share, even one
    /// a script raise lent it; any other trap with a [ScriptTrap#budgetOwner()] counts against that module, whose
    /// call spent the budget, not against the module whose code was running when it ran out, which may be a
    /// library the owner called. Not counted:
    /// [TrapKind#MODULE_DISABLED] traps, a trap naming no module, and JVM errors other than a stack overflow. A
    /// reload keeps the counts of the modules it reloads; a module installed again after its removal starts at 0.
    /// Counts are not saved.
    ///
    /// @param module the name of an installed module
    /// @return the module's fault count
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public long faultCount(String module) {
        requireNonNull(module, "module");
        runtime.requireUsable();
        return runtime.faultCount(module);
    }

    /// Disables the module `module`: from now on, every call of its functions, methods and operators, from the
    /// host, another module, a snippet, a function value or a Java callback, traps with
    /// [TrapKind#MODULE_DISABLED], and event dispatches skip its handlers and the handlers of other modules whose
    /// function is one of its own, without calling or reporting them, also in a dispatch that runs. Frames of the
    /// module that run already finish. Its variables stay readable and writable, snippets in its scope
    /// ([#console(String, String)]) run, their calls of its functions trapping too, and a save saves its
    /// state; the module stays disabled after a transaction's rollback. It can be called between calls and
    /// during a call, from a host function or the event trap listener; disabling a disabled module does
    /// nothing. A disabled module cannot be reloaded until [#enableModule(String)] enables it.
    ///
    /// @param module the name of an installed module
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public void disableModule(String module) {
        requireNonNull(module, "module");
        runtime.requireUsable();
        runtime.disableModule(module);
    }

    /// Enables the module `module` again ([#disableModule(String)]): its code runs and its handlers are called
    /// again. Enabling an enabled module does nothing.
    ///
    /// @param module the name of an installed module
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public void enableModule(String module) {
        requireNonNull(module, "module");
        runtime.requireUsable();
        runtime.enableModule(module);
    }

    /// Returns whether the module `module` is enabled: not disabled by [#disableModule(String)].
    ///
    /// @param module the name of an installed module
    /// @return whether the module is enabled
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable
    /// @since 0.1.0
    public boolean isModuleEnabled(String module) {
        requireNonNull(module, "module");
        runtime.requireUsable();
        return runtime.isModuleEnabled(module);
    }

    /// Returns the limits of the calls into this VM ([ResourceLimits]): its engine's
    /// ([Engine.Builder#limits(ResourceLimits)]) until [#setLimits(ResourceLimits)] sets others.
    ///
    /// @return the limits in force
    /// @since 0.1.0
    public ResourceLimits limits() {
        return runtime.limits();
    }

    /// Sets the limits of the calls into this VM. They apply from the next call from the host, not to a call that
    /// runs: a host that wants other limits for one call, such as an untrusted module's installation, sets them
    /// before it and back after. The cap on subscriptions, [ResourceLimits#maxSubscriptions()], is on
    /// state rather than per call: it applies to the next `subscribe`, a running call's included.
    ///
    /// @param limits the new limits
    /// @throws NullPointerException if `limits` is `null`
    /// @throws IllegalStateException if the VM's engine is not metered ([Engine.Builder#metering(boolean)]) and
    ///     `limits` is not [ResourceLimits#NONE]
    /// @throws IllegalStateException if a transaction's action, a reload or a restore is running: each may roll
    ///     this VM back
    /// @throws IllegalArgumentException if a module of this VM owns more subscriptions than `limits` allow
    /// @since 0.1.0
    public void setLimits(ResourceLimits limits) {
        requireNonNull(limits, "limits");
        runtime.requireUsable();
        Engine.checkLimits(engine.metering(), limits);
        runtime.setLimits(limits);
    }

    /// Advances this VM's clock by `seconds` and runs one **tick**: resumes, once each, in the order they were
    /// started, the coroutines that were suspended when the tick began and are ready, those waiting for the next
    /// tick, those whose wait for seconds is over and those waiting for a coroutine that finished while their
    /// module was disabled. A coroutine waiting for another one is resumed when that one finishes, during the tick
    /// that finishes it. A coroutine started during the tick waits for the next one. A coroutine whose module, or
    /// the module whose code started it, is disabled is skipped, deadlines passing, until the module is enabled. A
    /// host typically calls it once per frame with the frame's duration; `advance(0)` runs a tick without moving
    /// the clock.
    ///
    /// The tick is one host entry into this VM, timed as the entry point `tick` ([#entryPointTimings()]), each
    /// resume timed under the module of the coroutine's function. In a metered engine, it grants each module, as an
    /// event raised from the host does, a share of the execution budget ([ResourceLimits]) that the coroutines the
    /// module **started** spend, whichever module's function they run, and each resume counts its call depth from
    /// the tick's. A coroutine that traps ends, and so do the coroutines waiting for it; the trap counts as a fault
    /// of the module it names ([#faultCount(String)]), and the tick goes on with the others, as an event dispatch
    /// goes on with the next handler: it skips the coroutines a module started once they trapped 8 times in the
    /// tick, or spent the module's share. The first trap is thrown at the tick's end, with the later ones as
    /// suppressed exceptions ([Throwable#getSuppressed()]). Called by a host function during a script call, the
    /// tick is part of that call: it grants no share, and a trap that spent the call's budget ends it at once.
    /// Called by a transaction's action, it grants shares as an outermost tick does, and a rollback undoes it with
    /// the rest of the action ([#transaction(Runnable)]).
    ///
    /// The clock in seconds is a `double`, and each deadline is the clock at the suspension plus the `f32` seconds
    /// of the wait, computed in `double`: two VMs advanced by the same sequence of `seconds`, bit for bit, resume
    /// the same coroutines at the same ticks, on every machine. A host that advances in fixed steps builds its
    /// engine with a tick rate instead ([Engine.Builder#ticksPerSecond(int)]), whose clock counts whole ticks.
    ///
    /// @param seconds the time elapsed since the last tick, in seconds
    /// @throws IllegalArgumentException if `seconds` is negative, infinite or NaN
    /// @throws IllegalStateException if the VM is unusable, a tick runs (a host function a coroutine calls cannot
    ///     advance the VM), or a reload is running; or if its engine's clock counts ticks
    ///     ([Engine.Builder#ticksPerSecond(int)]), so that a host cannot mix the two clocks
    /// @throws ScriptTrap the first trap a coroutine ended with
    /// @since 0.1.0
    public void advance(float seconds) {
        if (!(seconds >= 0) || Float.isInfinite(seconds)) {
            throw new IllegalArgumentException("seconds must be finite and not negative, not " + seconds);
        }
        runtime.advance(seconds);
    }

    /// Advances this VM's clock by one tick, on an engine whose clock counts ticks
    /// ([Engine.Builder#ticksPerSecond(int)]), and runs that tick as [#advance(float)] runs one: resumes, once
    /// each, in the order they were started, the coroutines that are ready, those whose wait in ticks or seconds
    /// ends at this tick among them. The clock is a count of ticks, a `long`, and every deadline a tick computed
    /// exactly when the coroutine suspends, so a coroutine resumes on the same tick on every machine.
    ///
    /// @throws IllegalStateException if the VM is unusable, a tick runs (a host function a coroutine calls cannot
    ///     advance the VM), a reload is running, or its engine's clock counts seconds
    /// @throws ScriptTrap the first trap a coroutine ended with
    /// @since 0.1.0
    public void advanceTick() {
        runtime.advanceTicks(1);
    }

    /// Advances this VM's clock by `count` ticks, on an engine whose clock counts ticks
    /// ([Engine.Builder#ticksPerSecond(int)]): runs [#advanceTick()] `count` times, each tick a host entry of its
    /// own, which grants its own shares of the budget in a metered engine. A tick in which a coroutine traps is the
    /// last: the call throws its first trap at its end, and the ticks after it do not run, so the host knows from
    /// [#ticks()] how far the clock went. `advanceTicks(0)` does nothing.
    ///
    /// @param count the number of ticks to run
    /// @throws IllegalArgumentException if `count` is negative
    /// @throws IllegalStateException if the VM is unusable, a tick runs (a host function a coroutine calls cannot
    ///     advance the VM), a reload is running, or its engine's clock counts seconds
    /// @throws ScriptTrap the first trap a coroutine ended with, in the tick that ended the call
    /// @since 0.1.0
    public void advanceTicks(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative, not " + count);
        }
        runtime.advanceTicks(count);
    }

    /// Returns the number of ticks this VM has run since it was created, or since the VM a restore brought back was
    /// created: on an engine whose clock counts ticks ([Engine.Builder#ticksPerSecond(int)]), its clock; otherwise
    /// the number of calls of [#advance(float)]. A transaction's rollback puts it back.
    ///
    /// @return the number of ticks run
    /// @throws IllegalStateException if the VM is unusable after a failed restore
    /// @since 0.1.0
    public long ticks() {
        runtime.requireUsable();
        return runtime.scheduler().ticks();
    }

    /// Cancels every live coroutine that the module `module` started or whose function it defines, and returns how
    /// many it cancelled: the host's way to stop a misbehaving module's coroutines. A suspended coroutine ends at
    /// once, and so do the coroutines waiting for it and the one its `wait f(args)` started; a running one, when
    /// a host function a coroutine calls cancels it, ends at its next suspension or return. It is allowed whether
    /// the module is enabled or disabled.
    ///
    /// @param module the name of an installed module
    /// @return how many coroutines it cancelled
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable, or a reload is running
    /// @since 0.1.0
    public int cancelCoroutines(String module) {
        requireNonNull(module, "module");
        runtime.requireUsable();
        return runtime.cancelCoroutines(module);
    }

    /// Runs `action` as one **transactional call**: if it returns, every change it made to this VM's state stays;
    /// if any throwable leaves it, a trap, an exception of the host or an [Error], this VM's state is first put
    /// back to what it was when the transaction began, then the throwable is rethrown, unchanged.
    ///
    /// ```java
    /// try {
    ///     vm.transaction(() -> update.update(dt));
    /// } catch (ScriptTrap trap) {
    ///     // The update's writes are undone: the VM is as it was before the call.
    /// }
    /// ```
    ///
    /// The state is what [#save()] writes: the module variables, the writable host variables and everything they
    /// reach, the event subscriptions, the coroutines (those the action started, resumed with [#advance(float)] or
    /// [#advanceTicks(long)], cancelled or ended, their frames and the values they hold) with the clock and the
    /// tick, the random generator, and the contents of the host arrays the engine opts into saves
    /// ([Engine.Builder#saveHostArray(String)]), whoever wrote them, the host included. **Not undone**, because
    /// they are not the VM's state: writes to fields and objects of Java and to the elements of host arrays the
    /// engine does not save, whatever else host functions did, printed output, the execution budget spent, and the
    /// event trap listener set meanwhile. A host that needs its own effects undone catches the rethrown throwable,
    /// the rollback done, and undoes them itself.
    ///
    /// Every call into this VM that `action` makes, entry points, snippets, evaluations, event raises and Java
    /// callbacks alike, belongs to the transaction's one call: in a metered engine they share one execution
    /// budget and one call depth ([ResourceLimits]), which this VM's limits give when the transaction begins. While
    /// `action` runs, the methods that change this VM's modules, definitions or limits throw an
    /// [IllegalStateException], and so do [#save()], [#restore(SavedVm, List, Migration)] and another transaction:
    /// a transaction starts only between calls. A transaction costs a record of each variable and subscription and
    /// a copy of the saved host arrays at its start, and a copy of each coroutine the action changes, and of the
    /// list of coroutines, before its first change; a collection the action changes is copied once, where a plain
    /// call would change it in place. If the rollback itself fails, this VM is unusable: every later call of a
    /// method of it or of its handles throws an [IllegalStateException].
    ///
    /// @param action the host code to run, which may call into this VM
    /// @throws NullPointerException if `action` is `null`
    /// @throws IllegalStateException if a call into this VM, a transaction, a save, a restore or a reload is
    ///     running, or a restore or a rollback failed in it; if the rollback fails, this VM then unusable, the
    ///     rollback's throwable thrown
    /// @since 0.1.0
    public void transaction(Runnable action) {
        requireNonNull(action, "action");
        runtime.transaction(action);
    }

    /// Returns a description of this VM as it is now ([Inspection]): its installed modules, in installation order,
    /// with their variables and values, functions, types and exported constants; its global definitions, in
    /// definition order, with the values of its variables, constants and host arrays; its active event handlers;
    /// and its live coroutines, in start order, with what each waits for and where. It runs no script code, so it
    /// cannot trap, change the VM or charge a budget. It can be called between calls and during a call, from a host
    /// function. It allocates its result: it is meant for debugging tools, not for every frame.
    ///
    /// @return the description
    /// @throws IllegalStateException if the VM is unusable, saved, restored or reloaded
    /// @since 0.1.0
    public Inspection inspect() {
        return runtime.inspect();
    }

    /// Watches the variable of the installed module `moduleName` that `path` names, private or not, or a struct field
    /// inside it: `path` is the variable's name, optionally followed by struct field names, joined by `.`
    /// (`player.position.x`). `listener` is called once the value changed, after the host operation that changed it
    /// ([Watch]). A sum type, an `Option`, a `Result` or a collection ends a path: it is compared whole.
    /// Collections are compared with how they share their storages: a value rebuilt with equal contents
    /// but other sharing (`[a, a]` where it was `[a, b]`, `a` and `b` equal) may notify, though no script
    /// can tell the two apart.
    ///
    /// @param moduleName the name of an installed module
    /// @param path the variable's name, then struct field names
    /// @param listener what to call once the value changed
    /// @return the watch, active
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no module of that name is installed, it has no such variable, or a field
    ///     name is not a field of the struct the path reached
    /// @throws IllegalStateException if the VM is unusable, saved, restored or reloaded
    /// @since 0.1.0
    public Watch watch(String moduleName, String path, Runnable listener) {
        requireNonNull(moduleName, "moduleName");
        requireNonNull(path, "path");
        requireNonNull(listener, "listener");
        return new Watch(runtime.watch(moduleName, path, listener));
    }

    /// Watches the global variable that `globalPath` names, a host variable or a variable a module publishes, or a
    /// struct field inside it: the longest prefix of `globalPath` that is a global variable names the variable, the
    /// rest struct field names (`player.hp`, `player.position.x`). `listener` is called once the value changed,
    /// after the host operation that changed it ([Watch]). A sum type, an `Option`, a `Result` or a collection ends
    /// a path: it is compared whole.
    /// Collections are compared with how they share their storages: a value rebuilt with equal contents
    /// but other sharing (`[a, a]` where it was `[a, b]`, `a` and `b` equal) may notify, though no script
    /// can tell the two apart.
    ///
    /// @param globalPath the variable's path, then struct field names
    /// @param listener what to call once the value changed
    /// @return the watch, active
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if no prefix of `globalPath` is a global variable, or a field name is not a
    ///     field of the struct the path reached
    /// @throws IllegalStateException if the VM is unusable, saved, restored or reloaded
    /// @since 0.1.0
    public Watch watch(String globalPath, Runnable listener) {
        requireNonNull(globalPath, "globalPath");
        requireNonNull(listener, "listener");
        return new Watch(runtime.watch(null, globalPath, listener));
    }

    /// Turns this VM's timing on, or off if `on` is `false`, between calls. A VM of an engine built with timing
    /// ([Engine.Builder#timing(boolean)]) starts with its timing on; while it is off, its calls are neither timed
    /// nor counted, and cost what they cost in an engine without timing, and [#moduleTimings()] and
    /// [#entryPointTimings()] keep the figures of the calls made while it was on. Turning it off in a VM of an
    /// engine without timing does nothing.
    ///
    /// @param on whether this VM times its modules and entry points
    /// @throws IllegalStateException if `on` is `true` and this VM's engine is not timed, if it is called during a
    ///     call into this VM, or if the VM is unusable
    /// @since 0.1.0
    public void timing(boolean on) {
        runtime.timing(on);
    }

    /// Returns what each module consumed, in a VM of an engine built with timing ([Engine.Builder#timing(boolean)]):
    /// every module charged since this VM's creation or the last [#resetTimings()], in installation order, a module
    /// reloaded, or removed and installed again, keeping its figures under its name, while its timing was on
    /// ([#timing(boolean)]). A save carries no figures: a VM restored from one reports what it consumed itself.
    ///
    /// **The module whose code was entered last is charged**, inclusive of what that code calls: other modules'
    /// functions, function values, host functions and Java code. Code is entered by a call from the host of an
    /// exported function or an initialiser, at any nesting; by a Java callback of a function value, charged to the
    /// module of the function it denotes; and by each event handler, of a raise from the host or from a script,
    /// charged to its function's module. A snippet, a transaction and a raise belong to no module: until a handler
    /// or an entry of a module runs, their time is charged to their entry point only. A module's `calls` counts how
    /// many times its code was entered. In a metered engine, the steps and allocated bytes of the budgets follow
    /// the same rule, though the budget of a script raise's handlers is still the raiser's ([ResourceLimits]);
    /// in an unmetered engine they are 0. The time event trap listeners and code of the host take inside a call
    /// is charged to the module whose code called them; the listeners of watches ([Watch]) run outside every
    /// call.
    ///
    /// During a call, the figures do not include the calls that have not ended.
    ///
    /// @return the figures of each module charged
    /// @throws IllegalStateException if this VM's engine is not timed
    /// @since 0.1.0
    public List<Timing> moduleTimings() {
        return runtime.moduleTimings();
    }

    /// Returns what each entry point consumed, in a VM of an engine built with timing
    /// ([Engine.Builder#timing(boolean)]): every entry point called since this VM's creation or the last
    /// [#resetTimings()] while its timing was on ([#timing(boolean)]), in the order of their first call. An entry
    /// point is a call from the host that is not nested in another call into this VM: `function combat.update` for
    /// [#function(String, String, Class)] and [#call(String, String, Object...)], `initializer combat` for a
    /// module's installation, `event entity.hit` for a raise, `callback combat.onHit` for a Java callback of a
    /// function value, named by its function as [Inspection] names it, `snippet` for every global-scope snippet and
    /// evaluation together, `console` for every line of [#console(String)] together, `console combat` for the lines
    /// of [#console(String, String)] and the evaluations of [#evaluateInModule(String, String)] in the module
    /// `combat`, `tick` for every tick of [#advance(float)], [#advanceTick()] and [#advanceTicks(long)], and
    /// `transaction`. Each counts everything its calls consumed, the calls nested in them included; see
    /// [#moduleTimings()] for steps and bytes.
    ///
    /// @return the figures of each entry point called
    /// @throws IllegalStateException if this VM's engine is not timed
    /// @since 0.1.0
    public List<Timing> entryPointTimings() {
        return runtime.entryPointTimings();
    }

    /// Sets every figure of [#moduleTimings()] and [#entryPointTimings()] back to 0; a host wanting figures per frame
    /// can instead subtract two of their snapshots.
    ///
    /// @throws IllegalStateException if this VM's engine is not timed
    /// @since 0.1.0
    public void resetTimings() {
        runtime.resetTimings();
    }

    /// Returns whether a host interface method returning `interfaceType` can return the result of a snippet compiled
    /// for `compiledType`: a Java method's result carries no nullness, so a method returning a class or a `String`
    /// also fits a snippet compiled for the nullable form of its type.
    private static boolean returnsCompiledType(ScriptType interfaceType, ScriptType compiledType) {
        if (interfaceType.equals(compiledType)) {
            return true;
        }
        var hasNullableForm = interfaceType.equals(ScriptType.STRING) || interfaceType.javaClass() != null;
        return compiledType.isNullable()
                && hasNullableForm
                && interfaceType.nullable().equals(compiledType);
    }

    /// Returns the token of the element type of a host array of signature `signature`.
    private static ScriptType elementTypeOf(HostArraySignature signature) {
        var record = signature.record();
        return record == null ? HostTypes.toScriptType(signature.elementType()) : ScriptType.of(record);
    }

    VmRuntime runtime() {
        return runtime;
    }

    private GlobalVariable define(
            String name,
            ScriptType type,
            @Nullable Object initialValue,
            boolean readOnly,
            @Nullable String description) {
        var signature = DefinitionChecks.checkVariable(
                name, type, readOnly, initialValue, engine.state().javaClasses());
        var variable = new GlobalVariable(runtime.defineVariable(name, signature, initialValue), runtime);
        runtime.globals().describe(name, new HostDescription(description, null));
        runtime.afterHostWrite();
        return variable;
    }

    /// Returns the lookups through which the engine's builder opened types that are not public (design 5.15).
    private List<MethodHandles.Lookup> lookups() {
        return engine.state().javaClasses().lookups();
    }
}
