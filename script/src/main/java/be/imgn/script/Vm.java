package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.HostCalls;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.SnippetInterfaces;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import java.lang.invoke.MethodHandle;
import java.util.LinkedHashMap;
import java.util.Map;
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
/// @since 0.1.0
public final class Vm {

    private final Engine engine;
    private final VmRuntime runtime;
    private final VmRandom random;
    private final Map<String, HostArray> hostArrays = new LinkedHashMap<>();

    Vm(Engine engine, PrintSink printSink) {
        this.engine = engine;
        this.runtime = new VmRuntime(engine.state(), printSink);
        this.random = new VmRandom(runtime.random());
        for (var binding : runtime.hostArrays().all()) {
            hostArrays.put(binding.name(), new HostArray(binding, elementTypeOf(binding.signature())));
        }
    }

    /// Compiles `source` as a module against this VM's current definitions, installs it, and runs its top-level
    /// statements: the same as `install(engine.compile(source, definitions()))`.
    ///
    /// The module is named after the source (see [Source]). Installation is all or nothing: if compilation
    /// fails or the top-level statements trap, the module is not installed, and a module of the same name can
    /// be loaded later. Compiling needs a thread stack of 512 KiB for the most deeply nested sources ([Engine]).
    ///
    /// @param source the module's source
    /// @return the compiled module, with its warnings
    /// @throws NullPointerException if `source` is `null`
    /// @throws IllegalArgumentException if the module name derived from the source name is not an identifier,
    ///     or is a keyword
    /// @throws IllegalStateException if a module of that name is installed or being installed in this VM
    /// @throws CompilationException if the source has compile errors; it carries every diagnostic
    /// @throws ScriptTrap if the module's top-level statements trap
    /// @since 0.1.0
    public CompiledModule load(Source source) {
        requireNonNull(source, "source");
        var moduleName = Engine.moduleNameOf(source);
        runtime.requireNameIsFree(moduleName);
        var module = engine.compileModule(source, moduleName, runtime.globals().scope());
        runtime.install(module.compilationResult());
        return module;
    }

    /// Returns a snapshot of this VM's definitions, against which [Engine#compile(Source, VmDefinitions)] compiles
    /// modules on any thread. The snapshot is immutable: later definitions do not change it.
    ///
    /// @return a snapshot of the current definitions
    /// @since 0.1.0
    public VmDefinitions definitions() {
        return new VmDefinitions(engine, runtime.globals().snapshot());
    }

    /// Installs a module compiled by this VM's engine, and runs its top-level statements.
    ///
    /// The global definitions the module uses must still have the signatures they had in the snapshot it was
    /// compiled against; definitions added since do not matter. Installation is all or nothing: if the top-level
    /// statements trap, the module is not installed, and a module of the same name can be installed later.
    ///
    /// @param module the compiled module
    /// @throws NullPointerException if `module` is `null`
    /// @throws IllegalArgumentException if `module` was compiled by another engine
    /// @throws IllegalStateException if a module of that name is installed or being installed in this VM
    /// @throws DefinitionsChangedException if a global definition the module uses changed, or is not defined in
    ///     this VM; it names the first such definition, in the order the module first uses them
    /// @throws ScriptTrap if the module's top-level statements trap
    /// @since 0.1.0
    public void install(CompiledModule module) {
        requireNonNull(module, "module");
        if (module.engine() != engine) {
            throw new IllegalArgumentException(
                    "module '" + module.moduleName() + "' was compiled by another engine than this VM's");
        }
        runtime.install(module.compilationResult());
    }

    /// Defines a global variable that scripts can read and assign, or redefines one (see the class description).
    ///
    /// @param name the variable's path, such as `gold` or `character.current.level`
    /// @param type the variable's type; not [ScriptType#VOID]; the type of a Java class, nullable or not, if the
    ///     engine declares the class; the non-null type of a record the engine declares or maps as a struct, for a
    ///     variable of that struct (see [GlobalVariable])
    /// @param initialValue the variable's value, boxed: an `Integer` for `i32`, a `Float` for `f32`, a `Boolean`
    ///     for `bool`, a `String` for `string`, an instance of the class for the type of a Java class, an instance
    ///     of exactly the record class for a record's type; `null` only for a nullable type, such as `string?`
    /// @return the handle of the variable
    /// @throws NullPointerException if `name` or `type` is `null`, or `initialValue` is `null` and `type` is not
    ///     nullable
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is [ScriptType#VOID], the type of a
    ///     class the engine does not declare, or the nullable type of a record, or `initialValue` is not of `type`
    /// @throws IllegalStateException if the path is a namespace or extends a definition, if the redefinition
    ///     changes the definition while an installed module uses it, or if the code of the record defines the path
    ///     while the initial value is written; this definition then changes nothing
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if a component of the record that its struct
    ///     declares non-null is `null`, with no script frame and no module at fault; no definition changes
    /// @throws RuntimeException any exception an accessor of the record throws, unchanged; no definition changes
    /// @since 0.1.0
    public GlobalVariable defineVariable(String name, ScriptType type, @Nullable Object initialValue) {
        return define(name, type, initialValue, false);
    }

    /// Defines a global variable that scripts can read but not assign, or redefines one (see the class
    /// description). The host can still set it, for example every frame, through the returned handle.
    ///
    /// @param name the variable's path, such as `character.current.level`
    /// @param type the variable's type; not [ScriptType#VOID]; the type of a Java class, nullable or not, if the
    ///     engine declares the class; the non-null type of a record the engine declares or maps as a struct, for a
    ///     variable of that struct (see [GlobalVariable])
    /// @param initialValue the variable's value, boxed: an `Integer` for `i32`, a `Float` for `f32`, a `Boolean`
    ///     for `bool`, a `String` for `string`, an instance of the class for the type of a Java class, an instance
    ///     of exactly the record class for a record's type; `null` only for a nullable type, such as `string?`
    /// @return the handle of the variable
    /// @throws NullPointerException if `name` or `type` is `null`, or `initialValue` is `null` and `type` is not
    ///     nullable
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is [ScriptType#VOID], the type of a
    ///     class the engine does not declare, or the nullable type of a record, or `initialValue` is not of `type`
    /// @throws IllegalStateException if the path is a namespace or extends a definition, if the redefinition
    ///     changes the definition while an installed module uses it, or if the code of the record defines the path
    ///     while the initial value is written; this definition then changes nothing
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if a component of the record that its struct
    ///     declares non-null is `null`, with no script frame and no module at fault; no definition changes
    /// @throws RuntimeException any exception an accessor of the record throws, unchanged; no definition changes
    /// @since 0.1.0
    public GlobalVariable defineReadOnlyVariable(String name, ScriptType type, @Nullable Object initialValue) {
        return define(name, type, initialValue, true);
    }

    /// Defines a global constant, or redefines one (see the class description). Scripts use a constant like one
    /// they declare with `const`: each use compiles to its value, and it may appear in the initialiser of a
    /// `const`.
    ///
    /// A `float` value compares by its bits: every NaN is the same value, and `-0.0f` differs from `0.0f`.
    ///
    /// @param name the constant's path, such as `maxLevel`
    /// @param type the constant's type: [ScriptType#I32], [ScriptType#F32], [ScriptType#BOOL] or
    ///     [ScriptType#STRING], since a constant is folded into the code that uses it, which an object cannot be
    /// @param value the constant's value, boxed: an `Integer` for `i32`, a `Float` for `f32`, a `Boolean` for
    ///     `bool`, a `String` for `string`
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, `type` is not one of those four, `value` is
    ///     not of the exact class of `type`, or a string longer than 65535 bytes in the class file's modified UTF-8
    /// @throws IllegalStateException if the path is a namespace or extends a definition, or if the redefinition
    ///     changes the definition while an installed module uses it
    /// @since 0.1.0
    public void defineConstant(String name, ScriptType type, Object value) {
        DefinitionChecks.checkConstant(name, type, value);
        runtime.globals().defineConstant(name, HostTypes.toType(type), value);
    }

    /// Defines a host function that scripts call by its path, or redefines one (see the class description).
    ///
    /// The handle's type gives the function's signature: each parameter is an `int` (`i32`), `float` (`f32`),
    /// `boolean` (`bool`), `String` (`string`), a class the engine declares (its type, never `null`) or a
    /// record the engine declares or maps as a struct (that struct, never `null`), and the return type one of
    /// those, or `void` for a function without a value. Scripts call it with exactly those types; the arguments
    /// and the result are never boxed. A struct crosses as a new record of the class the handle's type names,
    /// built from the struct's values for each call; a record the function returns is read component by
    /// component.
    ///
    /// ```java
    /// var type = MethodType.methodType(int.class, int.class, int.class);
    /// vm.defineFunction("arithmetic.add", MethodHandles.lookup().findStatic(Math.class, "addExact", type));
    /// ```
    ///
    /// An exception the function throws becomes a [TrapKind#JAVA_EXCEPTION] trap at the script call, and a `null`
    /// it returns for a `String`, a class or a record a [TrapKind#JAVA_RETURNED_NULL] trap, as does a `null` that
    /// a record returned from it holds in a non-null component; a [ScriptTrap] it throws passes through. A host
    /// function may call back into this VM: call script code, use globals, even define globals or load modules.
    /// Loading a module compiles it at the script's current stack depth, so a host function should not do that deep
    /// in a script's recursion.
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
    ///     or if the redefinition changes the definition while an installed module uses it
    /// @since 0.1.0
    public void defineFunction(String name, MethodHandle implementation) {
        var signature = DefinitionChecks.functionSignature(
                name, implementation, engine.state().javaClasses());
        runtime.defineFunction(name, signature, implementation);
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
    /// class path), and have exactly one abstract method, not counting those that match a public method of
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
    ///     or if the redefinition changes the definition while an installed module uses it
    /// @since 0.1.0
    public <F> void defineFunction(String name, Class<F> functionalInterface, F implementation) {
        defineFunction(name, DefinitionChecks.boundImplementation(name, functionalInterface, implementation));
    }

    /// Returns a handle on the global variable `name`.
    ///
    /// @param name the variable's path
    /// @return a handle of the variable
    /// @throws NullPointerException if `name` is `null`
    /// @throws IllegalArgumentException if `name` is not a valid path, is not defined, or names a namespace, a
    ///     constant, a function, a class, a struct or a host array ([#hostArray(String)])
    /// @since 0.1.0
    public GlobalVariable variable(String name) {
        requireNonNull(name, "name");
        GlobalPaths.validate(name);
        return new GlobalVariable(runtime.globals().variable(name));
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
        requireNonNull(name, "name");
        var hostArray = hostArrays.get(name);
        if (hostArray == null) {
            throw new IllegalArgumentException("the engine declares no host array '" + name + "'");
        }
        return hostArray;
    }

    /// Returns an entry point into an exported function of an installed module: an instance of a host functional
    /// interface whose method calls the function. Arguments and results are passed unboxed.
    ///
    /// ```java
    /// public interface Update { void update(float dt); }
    /// Update update = vm.function("game", "update", Update.class);
    /// update.update(0.016f); // calls `export fn update(dt: f32)` of the module `game`
    /// ```
    ///
    /// The interface follows the rules of [#defineFunction(String, Class, Object)]. Its method must take exactly
    /// the function's parameter types (`int` for `i32`, `float` for `f32`, `boolean` for `bool`, `String` for
    /// `string` and `string?`, the class for the type of a Java class, nullable or not, the primary record for a
    /// struct), and return the function's type, or `void` to discard the result. JDK interfaces fit where their
    /// types do (`IntBinaryOperator`, `BooleanSupplier`, `Runnable`); `f32` needs an interface of its own, since
    /// the JDK has no `float` functional interfaces.
    ///
    /// A struct crosses as a record: its **primary record**, the record of
    /// [Engine.Builder#declareStruct(Class)], or for a built-in vector type or `quat` the first record
    /// [Engine.Builder#mapRecord(Class, String)] maps to it. The call reads every component of each record
    /// argument, then runs the function, then builds a new record of its result. The components are read inside
    /// the call: an accessor of a record argument that throws makes the call trap
    /// ([TrapKind#JAVA_EXCEPTION]) at the line where the function is declared, before any of its statements runs.
    /// A function whose signature has a sum type, an `Option`, a `Result`, a collection, a function type, a struct
    /// the module declares, or a struct without a record cannot be called from the host.
    ///
    /// An argument passed as `null` for a parameter of a type that is not nullable, such as `string`, throws a
    /// [NullPointerException] naming the parameter, before the call enters script code.
    ///
    /// A trap in the call is thrown as a [ScriptTrap], and a stack overflow becomes a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap. The entry point stays valid for the life of the VM. Its first call may
    /// make the JVM generate classes for its method type at the depth of that call; so, as for loading a module, a
    /// host function should not create an entry point, nor call a new one for the first time, deep in a script's
    /// recursion.
    ///
    /// @param <F> the interface's type
    /// @param moduleName the name of the installed module
    /// @param functionName the name of the exported function
    /// @param functionalInterface the host interface
    /// @return an implementation of `functionalInterface` that calls the function
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `functionName` is not an identifier, `functionalInterface` is not a host
    ///     interface, no module of that name is installed (a module whose top-level statements are running is not
    ///     installed yet), the module exports no function of that name, the function's signature has a type
    ///     the host cannot pass or receive (a sum type, an `Option`, a `Result`, a collection, a function type,
    ///     or a struct without a primary record), or the interface's method does not match the function's
    ///     signature, such as a record that is not the primary record of its struct; the message then shows both
    /// @since 0.1.0
    public <F> F function(String moduleName, String functionName, Class<F> functionalInterface) {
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
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap. A struct crosses as its primary record, as for
    /// [#function(String, String, Class)]: the components of a record argument are read inside the call, so an
    /// accessor that throws makes the call trap ([TrapKind#JAVA_EXCEPTION]) at the line where the function is
    /// declared.
    ///
    /// @param moduleName the name of the installed module
    /// @param functionName the name of the exported function
    /// @param arguments the arguments, one per parameter, boxed: an `Integer` for `i32`, a `Float` for `f32`, a
    ///     `Boolean` for `bool`, a `String` for `string`, an instance of the class for the type of a Java class,
    ///     an instance of the primary record for a struct; `null` only for a parameter of a nullable type, such
    ///     as `string?`
    /// @return the result, boxed the same way (an object as it is, a new record for a struct), or `null` for a
    ///     function without a return type or a `null` result of a nullable type
    /// @throws NullPointerException if `moduleName`, `functionName` or `arguments` is `null`, or an element of
    ///     `arguments` is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if `functionName` is not an identifier, no module of that name is
    ///     installed (a module whose top-level statements are running is not installed yet), the module exports
    ///     no function of that name, the function's signature has a type the host cannot pass or receive (a sum
    ///     type, an `Option`, a `Result`, a collection, a function type, or a struct without a primary record),
    ///     `arguments` has not one element per parameter, or an argument is not of its parameter's type: of the
    ///     exact class of a built-in type, an instance of a Java class, or of exactly the primary record of a
    ///     struct
    /// @throws ScriptTrap if the call traps
    /// @since 0.1.0
    public @Nullable Object call(String moduleName, String functionName, @Nullable Object... arguments) {
        requireNonNull(moduleName, "moduleName");
        requireNonNull(functionName, "functionName");
        requireNonNull(arguments, "arguments");
        HostCalls.validateFunctionName(functionName);
        return runtime.call(moduleName, functionName, arguments);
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
    /// `random`; its `let`, `var` and `const` declare locals. The interface follows the rules of
    /// [#defineFunction(String, Class, Object)]; its method takes no parameters, and its return type states the
    /// snippet's result: `int` (`i32`), `float` (`f32`), `boolean` (`bool`), `String` (`string`) or a class the
    /// engine declares (its type) for a snippet that must end with a trailing expression of that type, or one
    /// assignable to it; a record the engine declares or maps as a struct, for a snippet that must end with a value
    /// of that struct, returned as a new instance of that record; or `void` for a statement block (`Runnable`).
    /// The snippet is compiled now, unless this VM or its engine has it in its snippet cache already.
    ///
    /// The handle stays valid for the life of the VM, whatever happens to the definitions it uses. After a
    /// redefinition that retired one of them, its next call compiles the snippet again (or finds it in a cache), so
    /// **a call of the handle may compile**, and throws a [CompilationException] if the snippet no longer compiles;
    /// a later call tries again. A host that calls handles from host functions deep in a script's recursion should
    /// precompile them with [Engine#compileSnippet(String, ScriptType, VmDefinitions)] after changing definitions,
    /// so that their next call only installs the compiled snippet. A trap in a call is thrown as a
    /// [ScriptTrap], and a stack overflow becomes a [TrapKind#CALL_DEPTH_EXCEEDED] trap.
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
    /// @return the result, boxed: an `Integer` for `i32`, a `Float` for `f32`, a `Boolean` for `bool`, a `String`
    ///     for `string`, the object itself for the type of a Java class, a new instance of its primary record for a
    ///     struct; `null` without a value, or for a `null` result
    /// @throws NullPointerException if `text` is `null`
    /// @throws CompilationException if the snippet has compile errors, among them a value the host cannot
    ///     receive: a sum type, an `Option`, a `Result`, or a struct without a primary record; it carries every
    ///     diagnostic
    /// @throws ScriptTrap if the snippet traps
    /// @since 0.1.0
    public @Nullable Object evaluate(String text) {
        requireNonNull(text, "text");
        return runtime.snippets().evaluate(text);
    }

    /// Returns this VM's random generator: the one scripts draw from with `random`, so that host functions, such as
    /// a dice roller, draw from the same deterministic sequence. A new VM's generator is seeded with `0`; the host
    /// seeds it with [VmRandom#seed(long)].
    ///
    /// @return the generator of this VM, always the same object
    /// @since 0.1.0
    public VmRandom random() {
        return random;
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

    private GlobalVariable define(String name, ScriptType type, @Nullable Object initialValue, boolean readOnly) {
        var signature = DefinitionChecks.checkVariable(
                name, type, readOnly, initialValue, engine.state().javaClasses());
        return new GlobalVariable(runtime.defineVariable(name, signature, initialValue));
    }
}
