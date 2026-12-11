## 2. Public API *(M0 subset, M2, M3, M4, M5; shape for all milestones)*

The embedding API is small and lives in the exported package `be.imgn.script`. Everything else is in
`be.imgn.script.internal.*`, which `module-info.java` does not export. Planned shape:

| Type                 | Role                                                                                  | Milestone |
|----------------------|---------------------------------------------------------------------------------------|-----------|
| `Engine`             | Immutable configuration: settings, global constants and host functions, the compiled-snippet cache, the declared Java classes. Compiles off the VM's thread. Thread-safe. | M0 (minimal), M2, M3 |
| `Engine.Builder`     | Defines constants and host functions, sets the snippet cache capacity (M2); declares Java classes (M3); declares records as structs and maps records to structs (M4); declares host arrays (M5); codecs, events, limits (M6+) | M2, M3, M4, M5, M6+ |
| `ClassDeclaration`   | The configuration of one declared Java class: script name, exposed and hidden members, nullness, exceptions mapped to results | M3 |
| `Vm`                 | Mutable state container, confined to one thread at a time: modules, global definitions, snippets, random generator; host arrays (M5) | M0 (minimal), M2, M5 |
| `Source`             | A named piece of script text                                                           | M0        |
| `CompiledModule`, `CompiledSnippet` | The result of compiling a module or a snippet, on any thread; installed into a VM on its thread | M2 |
| `VmDefinitions`      | An immutable snapshot of a VM's definitions, compiled against off the VM's thread      | M2        |
| `DefinitionsChangedException` | Thrown by an installation whose definitions changed since its snapshot        | M2        |
| `ScriptType`         | The script types as the host names them (`I32`, `F32`, `BOOL`, `STRING`, `VOID`; `of(Class)` and `nullable()` for Java class and nullable types, `of(Class)` of a record for its struct (M4); factories for later types) | M2, M3, M4, later |
| `GlobalVariable`     | The host's handle on a global variable: unboxed reads and writes without a lookup; records for a struct variable | M2, M3, M4 |
| `VmRandom`           | The host's face of the VM's random generator                                           | M2        |
| `HostArray`, `HostColumn` | The host's handle on a host array of a VM: its columns, binding and length (5.17)          | M5        |
| `Diagnostic`, `SourceLocation` | A compile error or warning with source position                           | M0        |
| `CompilationException` | Thrown when compilation reports errors; carries all diagnostics                      | M0        |
| `ScriptTrap`, `TrapKind`, `ScriptStackFrame` | The single exception type for runtime faults (trap kind, script stack, module, cause) | M0 (minimal), M2, M3, M5 |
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

Milestone 4 adds (milestone 4 design 8, 12):

- `Engine.Builder.declareStruct(Class)` and `declareStruct(Class, String)`, which make a Java record an engine struct
  type, its **primary record**, and `mapRecord(Class, String)`, which maps another record to a built-in vector type,
  `quat` or a declared struct; the first record mapped to a built-in type is its primary record (5.16);
- records declared or mapped as structs in the signatures of declared classes' members and of host functions (as the
  struct, or as an `Option` of it where nullable), crossing by copy;
- `ScriptType.of(R)` for such a record `R`, which names its struct, seen through `R`: accepted by typed snippets
  (`vm.snippet`, `Engine.compileSnippet`) and by `defineVariable` and `defineReadOnlyVariable`, rejected by
  `defineConstant`, and its nullable form rejected where the engine resolves it;
- exported functions taking or returning structs with a primary record, called from the host through generated
  bridges with `vm.function` and `vm.call`, records in place of the structs; `vm.evaluate` of a struct value returns
  its primary record;
- global variables of struct types, whose `GlobalVariable.get()` returns a new record and `set(Object)` reads every
  component of a record of exactly the variable's record class before any field changes;
- the `java exception` and `java returned null` traps cover record crossings: an exception of a record's constructor or
  accessor, and a `null` component declared non-null.

Milestone 5 adds (milestone 5 design 6, 9, 11):

- `Engine.Builder.declareHostArray(String, ScriptType)`, which declares a **host array** among the engine's
  definitions, an `Array<T>` of `I32`, `F32`, `BOOL` or a record declared or mapped as a struct whose components are,
  at any depth, `int`, `float`, `boolean` or such records, all non-null; `Vm.hostArray(String)`, the VM's `HostArray`
  for it; and the types `HostArray` (`name`, `elementType`, `columns`, `length`, `bind(int, Object...)`, `setLength`)
  and `HostColumn` (a record of a column's `name` and `arrayClass`) (5.17);
- the `TrapKind`s `KEY_NOT_FOUND`, `COLLECTION_MODIFIED_DURING_ITERATION`, `COLLECTION_BORROWED` and
  `COLLECTION_TOO_LARGE`, with `INDEX_OUT_OF_BOUNDS`, `INVALID_ARGUMENT` and `CALL_DEPTH_EXCEEDED` documented for
  their causes in collection code (5.6);
- `vm.function` and `vm.call` refusing an exported function whose signature holds a collection, and `vm.variable` a
  host array's name, with `IllegalArgumentException`. No collection crosses to Java as an object, and no
  `ScriptType` names a collection: host arrays are the host's way to share bulk data with scripts.

Every method checks its arguments before it changes anything: `NullPointerException` for `null`,
`IllegalArgumentException` for an invalid name, type or value, `IllegalStateException` for a conflict with the VM's
state (a module name in use, a redefinition the rules of 5.9 reject).

**Script types and host interfaces.** Where Java types meet script types (the method types of host functions and of host
interfaces), the mapping is exact: `int` is `i32`, `float` `f32`, `boolean` `bool`, `String` `string`, a class the
engine declares its class type (M3), a record the engine declares or maps as a struct that struct (M4), `void` no value;
boxed classes and every other type are rejected. A Java method type carries no nullness, so these types are all non-null
(a `null` result traps, 5.5, and a `null` argument is rejected, 5.6). Values passed as `Object` (`vm.call`,
`vm.defineVariable`, `GlobalVariable.set`) are boxed (`Integer`, `Float`, `Boolean`, `String`) or, for a Java class
type, the object itself, or for a struct an instance of its record, and are checked against the type before anything
changes (`HostTypes.requireValue`): of the exact boxed class, or an instance of the declared class, and `null` only for
a nullable type (`NullPointerException` otherwise, naming the parameter), so that no `null` or object of the wrong class
reaches script code as a raw `NullPointerException` or `ClassCastException`. `vm.function`, `vm.snippet` and
`defineFunction(path, interface, implementation)` take a **host functional interface**: a public, non-sealed interface
with exactly one abstract method in the sense of JLS 9.8 (abstract methods matching a public method of `Object` do not
count), in a package its module exports to everyone (any package on the class path). The engine finds the method with
`Class.getMethods()`, reaches it with `MethodHandles.publicLookup()`, and builds instances with
`MethodHandleProxies.asInterfaceInstance`, which need exactly those access conditions. A generic interface's erased
types do not map (`Supplier<String>` returns `Object`), so an `f32` or `string` result needs an interface of the host's
own; the JDK's primitive interfaces (`IntBinaryOperator`, `BooleanSupplier`, `Runnable`) fit where their types do.
