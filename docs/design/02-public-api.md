## 2. Public API *(M0 subset, M2, M3; shape for all milestones)*

The embedding API is small and lives in the exported package `be.imgn.script`. Everything else is in
`be.imgn.script.internal.*`, which `module-info.java` does not export. Planned shape:

| Type                 | Role                                                                                  | Milestone |
|----------------------|---------------------------------------------------------------------------------------|-----------|
| `Engine`             | Immutable configuration: settings, global constants and host functions, the compiled-snippet cache, the declared Java classes. Compiles off the VM's thread. Thread-safe. | M0 (minimal), M2, M3 |
| `Engine.Builder`     | Defines constants and host functions, sets the snippet cache capacity (M2); declares Java classes (M3); record mappings, codecs, events, limits (M4+) | M2, M3, M4+ |
| `ClassDeclaration`   | The configuration of one declared Java class: script name, exposed and hidden members, nullness, exceptions mapped to results | M3 |
| `Vm`                 | Mutable state container, confined to one thread at a time: modules, global definitions, snippets, random generator | M0 (minimal), M2 |
| `Source`             | A named piece of script text                                                           | M0        |
| `CompiledModule`, `CompiledSnippet` | The result of compiling a module or a snippet, on any thread; installed into a VM on its thread | M2 |
| `VmDefinitions`      | An immutable snapshot of a VM's definitions, compiled against off the VM's thread      | M2        |
| `DefinitionsChangedException` | Thrown by an installation whose definitions changed since its snapshot        | M2        |
| `ScriptType`         | The script types as the host names them (`I32`, `F32`, `BOOL`, `STRING`, `VOID`; `of(Class)` and `nullable()` for Java class and nullable types; factories for later types) | M2, M3, M4+ |
| `GlobalVariable`     | The host's handle on a global variable: unboxed reads and writes without a lookup      | M2, M3    |
| `VmRandom`           | The host's face of the VM's random generator                                           | M2        |
| `Diagnostic`, `SourceLocation` | A compile error or warning with source position                           | M0        |
| `CompilationException` | Thrown when compilation reports errors; carries all diagnostics                      | M0        |
| `ScriptTrap`, `TrapKind`, `ScriptStackFrame` | The single exception type for runtime faults (trap kind, script stack, module, cause) | M0 (minimal), M2, M3 |
| `PrintSink`          | Host-provided destination of `print`                                                   | M0        |
| `VmSnapshot` / save and load API | The binary format                                                          | M7        |
| inspection, timing, watch, tooling API | Debug views, change notifications, editor support                    | M9        |

Milestone 0 provides: `Engine.create()`, `Vm` created by `engine.newVm(PrintSink)`, `vm.load(Source)` (compile,
install and run the module initialiser), `Source.of(name, text)`, `Diagnostic`, `CompilationException`, `ScriptTrap`
and `PrintSink`.

Milestone 2 adds (milestone 2 design 1.2):

- `Engine.builder()`, whose `defineConstant`, `defineFunction` and `snippetCacheCapacity` configure every VM of the
  engine (5.1);
- compilation on any thread against a snapshot, `engine.compile(source, vm.definitions())` and
  `engine.compileSnippet(...)`, and installation on the VM's thread, `vm.install(compiledModule)` and
  `vm.snippet(compiledSnippet, interface)`; `vm.load` stays the convenience that does both, and returns the
  `CompiledModule`, whose `warnings()` the host can show (5.11);
- global definitions (5.9): `vm.defineVariable`, `defineReadOnlyVariable`, `defineConstant`, `defineFunction` and
  `variable`;
- calls into scripts (5.5): `vm.function(module, function, interface)`, typed and unboxed, and `vm.call(module,
  function, arguments...)`, boxed;
- snippets (5.10): `vm.snippet(text, interface)`, a typed handle, and `vm.evaluate(text)`, with no stated type;
- `vm.random()`, the VM's generator (5.14).

Milestone 3 adds (milestone 3 design 1.1, 1.3, 12):

- `Engine.Builder.declareClass(Class)` and `declareClass(Class, Consumer<ClassDeclaration>)`, and `ClassDeclaration`
  (`name`, `expose` and `hide` by name or by `java.lang.reflect.Member`, `nullMarked`, `nullable`, `nonNull`,
  `mapException` by name or by `Member`, `allowErasedParameters`), valid only during the configuration call (5.15);
- `ScriptType.of(Class)`, `nullable()` and `isNullable()`, tokens with value equality: a token belongs
  to no engine, and its `name()` is the class's Java name (`com.example.Monster?`); a token of a class the engine does
  not declare is an `IllegalArgumentException` where it is used;
- Java class types, their nullable forms and `string?` for global variables, and Java class types for host functions,
  host interfaces and snippet results (below); `GlobalVariable.get()` is `@Nullable`;
- `TrapKind.CONVERSION_OUT_OF_RANGE`.

Every method checks its arguments before it changes anything: `NullPointerException` for `null`,
`IllegalArgumentException` for an invalid name, type or value, `IllegalStateException` for a conflict with the VM's
state (a module name in use, a redefinition the rules of 5.9 reject).

**Script types and host interfaces.** Where Java types meet script types (the method types of host functions and of
host interfaces), the mapping is exact: `int` is `i32`, `float` `f32`, `boolean` `bool`, `String` `string`, a class
the engine declares its class type (M3), `void` no value; boxed classes and every other type are rejected. A Java
method type carries no nullness, so these types are all non-null (a `null` result traps, 5.5, and a `null` argument
is rejected, 5.6). Values passed as `Object` (`vm.call`, `vm.defineVariable`, `GlobalVariable.set`) are boxed
(`Integer`, `Float`, `Boolean`, `String`) or, for a Java class type, the object itself, and are checked against the
type before anything changes (`HostTypes.requireValue`): of the exact boxed class, or an instance of the declared
class, and `null` only for a nullable type (`NullPointerException` otherwise, naming the parameter), so that no
`null` or object of the wrong class reaches script code as a raw `NullPointerException` or `ClassCastException`.
`vm.function`, `vm.snippet` and
`defineFunction(path, interface, implementation)` take a **host functional interface**: a public, non-sealed interface
with exactly one abstract method in the sense of JLS 9.8 (abstract methods matching a public method of `Object` do not
count), in a package its module exports to everyone (any package on the class path). The engine finds the method with
`Class.getMethods()`, reaches it with `MethodHandles.publicLookup()`, and builds instances with
`MethodHandleProxies.asInterfaceInstance`, which need exactly those access conditions. A generic interface's erased
types do not map (`Supplier<String>` returns `Object`), so an `f32` or `string` result needs an interface of the
host's own; the JDK's primitive interfaces (`IntBinaryOperator`, `BooleanSupplier`, `Runnable`) fit where their types
do.
