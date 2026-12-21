## 2. Public API *(M0 subset, M2, M3, M4, M5, M6, M7, M8, M9, M10; shape for all milestones)*

The embedding API is small and lives in the exported package `be.imgn.script`. Everything else is in
`be.imgn.script.internal.*`, which `module-info.java` does not export. Planned shape:

| Type                 | Role                                                                                  | Milestone |
|----------------------|---------------------------------------------------------------------------------------|-----------|
| `Engine`             | Immutable configuration: settings, global constants and host functions, the compiled-snippet cache, the declared Java classes, the events, the codecs. Compiles modules, batches of modules (M6), reloads (M7) and snippets off the VM's thread; analyses sources for editors (M9). Thread-safe. | M0 (minimal), M2, M3, M6, M7, M9 |
| `Engine.Builder`     | Defines constants and host functions, sets the snippet cache capacity (M2); declares Java classes (M3); declares records as structs and maps records to structs (M4); declares host arrays (M5); declares events (M6); declares codecs and opts host arrays into saves (M7); `metering(boolean)`, off by default, and the limits of new VMs, `limits(ResourceLimits)` (M8); `timing(boolean)`, off by default (M9); `ticksPerSecond(int)`, the clock in ticks (M10); `moduleState(boolean)`, `globalDeclarations(boolean)` and `restrictImports(String, String...)`, what modules may declare and import, and `restrictDeclaration(String, String...)`, which modules see a definition (after M10) | M2, M3, M4, M5, M6, M7, M8, M9 |
| `ClassDeclaration`   | The configuration of one declared Java class: script name, exposed and hidden members, nullness, exceptions mapped to results | M3 |
| `Vm`                 | Mutable state container, confined to one thread at a time: modules, global definitions, snippets, random generator; host arrays (M5); batches of modules, replacement permissions, owners of paths, events and their trap listener (M6); save, restore and reload (M7), and saves of chosen modules (after M10); `limits()` and `setLimits`, from the next call, `size()`, the bytes of its live script data, `transaction(action)`, which commits the action's writes or rolls the VM's state back, and `faultCount`, `disableModule`, `enableModule` and `isModuleEnabled`, the fault isolation of modules (M8); `inspect()`, `watch`, `moduleTimings()`, `entryPointTimings()`, `resetTimings()`, `console` and `evaluateInModule` (M9), and `timing(boolean)` (after M10); `advance(seconds)`, `advanceTick()`, `advanceTicks(count)` and `ticks()`, the clock of coroutines (M10); `allocatedBytes()`, the bytes a metered VM charged, and `prepare()`, the first calls of its host paths and the first run of every instruction of its modules ahead of time (after M10, 5.20) | M0 (minimal), M2, M5, M6, M7, M8, M9, M10, after M10 |
| `Source`             | A named piece of script text, its module named after its path or given (2, language 2) | M0        |
| `CompiledModule`, `CompiledSnippet` | The result of compiling a module or a snippet, on any thread; installed into a VM on its thread | M2 |
| `VmDefinitions`      | An immutable snapshot of a VM's definitions, compiled against off the VM's thread      | M2        |
| `DefinitionsChangedException` | Thrown by an installation whose definitions changed since its snapshot; also for imports and publications (M6) | M2, M6 |
| `ScriptType`         | The script types as the host names them (`I32`, `I64`, `F32`, `BOOL`, `STRING`, `VOID`; `of(Class)` and `nullable()` for Java class and nullable types, `of(Class)` of a record for its struct (M4); factories for later types) | M2, M3, M4, later |
| `GlobalVariable`     | The host's handle on a global variable: unboxed reads and writes without a lookup (`getLong`, `setLong` for `i64`); records for a struct variable | M2, M3, M4 |
| `VmRandom`           | The host's face of the VM's random generator                                           | M2        |
| `HostArray`, `HostColumn` | The host's handle on a host array of a VM: its columns, binding and length (5.17)          | M5        |
| `Diagnostic`, `SourceLocation` | A compile error or warning with source position; `Diagnostic.codes()`, every code with its severity and title (after M10) | M0, after M10 |
| `CompilationException` | Thrown when compilation reports errors; carries all diagnostics                      | M0        |
| `ScriptTrap`, `TrapKind`, `ScriptStackFrame`, `ScriptFunction` | The single exception type for runtime faults (trap kind, script stack, module, cause; the limit hit and the module the budget was granted to, `limit()` and `budgetOwner()`, the subscriber of the handler that threw it, `subscriber()`, and the traps a dispatch left out, `omittedTraps()` (M8); the function at fault and the entry point, `function()` and `entryPoint()` (after M10)) | M0 (minimal), M2, M3, M5, M6, M8, after M10 |
| `ResourceLimits`     | The limits of a metered engine's VMs, per call: the execution budget in steps, the allocation budget in bytes, the call depth in units, the longest collection and string; and caps on state: the subscriptions one module may own, `maxSubscriptions`, the VM's size, `maxVmSize`, and the live coroutines one module may start, `maxCoroutines` (M10); `NONE`, `DEFAULT` and a wither per component; an allocation budget of 0, which lets nothing be charged (after M10) | M8, M10, after M10 |
| `EventTrapListener`  | The host's receiver of event handler traps                                             | M6        |
| `PrintSink`          | Host-provided destination of `print`                                                   | M0        |
| `SavedVm`            | A validated save, parsed on any thread, restored on a VM's (5.13)                    | M7        |
| `ValueCodec`         | The host's writer and reader of the objects of one Java class in saves (5.13.7)       | M7        |
| `Migration`, `Mismatch`, `Resolution` | The host's answers to the differences between saved state and current code (5.13.8) | M7 |
| `InvalidSaveException`, `UnsupportedSaveVersionException`, `StateMismatchException` | Malformed saves; saves of a format version the library does not read (after M10); unresolved mismatches (5.13.5, 5.13.8) | M7, after M10 |
| `Inspection`         | A snapshot of everything a VM holds, for debug views: modules with their definitions and values, globals, handlers, *(M10)* live coroutines (5.18.1) | M9, M10 |
| `Watch`              | A change notification on a variable or a struct field of one, cancellable (5.18.2)    | M9        |
| `Timing`             | What a module or an entry point consumed: calls, nanoseconds, steps, allocated bytes (5.18.3) | M9 |
| `ConsoleResult`      | What a console line returned: its result's static type and inspection text (5.18.4)   | M9        |
| `SourceAnalysis`     | What an editor needs of a module's source: tokens, syntax tree, diagnostics, the symbol at a position and the completions there (3.8) | M9 |
| `SourceToken`, `SyntaxNode`, `SymbolInfo` | A token with its kind; a node of the syntax tree; what a name refers to, its type and where it is declared (3.8) | M9 |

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
- calls into scripts (5.5): `vm.function(module, function, interface)`, typed and unboxed, prepared as it is made
  (after M10, 5.20.4), and `vm.call(module, function, arguments...)`, boxed;
- snippets (5.10): `vm.snippet(text, interface)`, a typed handle, and `vm.evaluate(text)`, with no stated type;
  *(M9)* `vm.console(text)` and `vm.console(module, text)`, a value of any type as text, and
  `vm.evaluateInModule(module, text)`, in a module's scope (5.18.4);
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

- `Engine.Builder.declareHostArray(String, ScriptType)`, which declares a **host array** among the engine's definitions,
  an `Array<T>` of `I32`, `F32`, `BOOL`, `I64` or a record declared or mapped as a struct whose components are, at any
  depth, `int`, `float`, `boolean`, `long` or such records, all non-null; `Vm.hostArray(String)`, the VM's `HostArray`
  for it; and the types `HostArray` (`name`, `elementType`, `columns`, `length`, `bind(int, Object...)`, `setLength`)
  and `HostColumn` (a record of a column's `name` and `arrayClass`) (5.17);
- the `TrapKind`s `KEY_NOT_FOUND`, `COLLECTION_MODIFIED_DURING_ITERATION`, `COLLECTION_BORROWED` and
  `COLLECTION_TOO_LARGE`, with `INDEX_OUT_OF_BOUNDS`, `INVALID_ARGUMENT` and `CALL_DEPTH_EXCEEDED` documented for
  their causes in collection code (5.6);
- `vm.function` and `vm.call` refusing an exported function whose signature holds a collection, and `vm.variable` a
  host array's name, with `IllegalArgumentException`. No `ScriptType` names a collection: host arrays are the
  host's way to share bulk data with scripts. Values at the host boundary (below) let collections cross as copies.

Milestone 6 adds (milestone 6 design 10.1):

- **Batches of modules** (5.8): `Engine.compileAll(List<Source>, VmDefinitions)`, which orders sources by their
  imports (each after the sources of the batch it imports, the first by module name among those free to come
  next) and compiles each against the snapshot plus the interfaces of the sources before it, returning the compiled
  modules in that order; and `Vm.loadAll(List<Source>)`, `compileAll` against `definitions()` followed by `install` of
  each, stopping at the first initialiser that traps (the modules before it stay installed). A cycle is E0304 on each
  of its imports and compiles nothing; a source with errors makes `compileAll` throw one `CompilationException` with
  the diagnostics of every source compiled, in dependency order (the sources that import a failing one, directly or
  not, are not compiled). Two sources of one module, or a source of a module the snapshot has installed, are an
  `IllegalArgumentException` before anything is compiled.
- **The global scope's owners** (5.8): `Vm.permitReplacement(String path, String moduleName)`, which lets one module
  replace a function the host defined in this VM or a module published, and is part of the definitions snapshot;
  `Vm.definingModule(String path)`, the module that published or replaced a path, empty for the host's and the
  engine's definitions and for namespaces. `vm.variable(path)` also returns a variable a module published, of a type
  a host variable can have, whose setters throw `IllegalStateException`; `defineVariable`, `defineFunction` and their
  kinds throw `IllegalStateException` on a path a module owns or one that would make it a namespace.
- **Events** (5.12): `Engine.Builder.declareEvent(String path, ScriptType... parameterTypes)`, whose parameter types
  are a host function's, in at most 252 slots (`build()` checks the count); `Vm.event(String path, Class<F>)`, an
  implementation of a host functional interface whose method raises the event, unboxed, allocating nothing for an
  event without records and reading every record's components before any handler runs; `Vm.raise(String path,
  Object...)`, its boxed form; `Vm.setEventTrapListener(EventTrapListener)` and the interface `EventTrapListener`
  (`void handlerTrapped(String eventPath, ScriptTrap trap)`): returning continues the dispatch, throwing stops it;
  without a listener every handler runs, then the first trap is thrown with the later ones suppressed, at most 63 of
  them, the others counted in `omittedTraps()` (M8). In every engine, a module whose handlers trapped eight times in
  one dispatch has its remaining handlers of that dispatch skipped (M8). In a metered VM, an outermost host raise, or one a transaction's
  action makes directly, gives each module a share of the budget for its handlers, and the listener's calls into the
  VM run on a share of their own (M8).
- **Coroutines** (5.12, M10): `Vm.advance(float seconds)` adds `seconds` to the VM's clock and runs one tick, a host
  entry, which resumes once each ready coroutine in start order, then throws the first trap a coroutine ended with;
  it throws `IllegalArgumentException` for a negative or non-finite number of seconds, and `IllegalStateException`
  during a tick or a reload. Hosts start coroutines through script code: `vm.function` and `vm.call` refuse a
  coroutine function (`function 'f' is a coroutine: start it from script code`). `ResourceLimits.maxCoroutines`
  caps, in a metered VM, the live coroutines each module started (`too many coroutines`). An engine may count time in
  ticks instead of seconds (`Engine.Builder.ticksPerSecond`, below), advanced by `Vm.advanceTick()` and
  `advanceTicks(count)`. A tick handles a coroutine's trap as a dispatch handles a handler's (5.6), and holds the coroutines of a disabled
  module; in a metered VM, an outermost tick, or one a transaction's action makes directly, gives each module a share
  of the budget for the coroutines it started, and in a timed VM a tick is the entry point `tick`. A transaction
  rolls back the coroutines its action started, resumed, cancelled or ended, with the clock and the tick.
  `Vm.cancelCoroutines(String module)` cancels the coroutines a module started or whose function it defines, and
  returns how many.
- **Installation checks** (5.8): `install` throws `DefinitionsChangedException` when a module the unit imports or
  links is not installed, when the interface fingerprint of a definition of another module it uses differs (a
  function's, method's or operator's signature, a variable's type and `let` or `var`, a constant's type and value, the
  layout of any struct or enum these reach), when a path it publishes was defined, reserved or made a namespace since
  its compilation, when a replacement permission it relied on went to another module, or when a publication it uses
  changed owner or signature. `definitionName()` then names the module (`combat`), its definition (`combat.apply`,
  `combat.Damage.scaled`), the changed type (`combat.Damage`) or the path.
- **Parameter-slot limits**, one slot per scalar of a parameter, two for an `i64`, so that every call the host or a
  script makes stays within the JVM's 255 slots once the method handles around it are counted: a private function takes
  at most 255 (E0234); an exported or published one 251, since the host calls it through a host entry (E0234), 250 when
  it returns an `i64`, whose result takes a slot more in the entry's `finally` handler; a method or operator of an
  exported type 253, called through a call site's invoker (E0234); a function type 253, the value passed first (E0258);
  a declared functional interface's method at most 243 parameter slots, two per `long`, or it is not a callback
  interface (E0292), and one whose records need more than 253 slots leaves the interface unmapped; an event 252
  (`IllegalArgumentException` from `build()`). A function type held by a recursive type counts all the slots of that
  type's values, so `Option<fn(Node, Node)>` in a field of a large `Node` is E0258 on `Node`.
- `TrapKind.FUNCTION_UNAVAILABLE` (`function unavailable`): a call through a function value of a module whose
  installation failed, from a script or from Java through a callback; the trap names that module.
- **Changed behaviour.** `vm.function` and `vm.call` refuse an exported function whose signature holds a function type
  or a `Subscription` (`IllegalArgumentException`); an exported function takes at most 251 parameter slots (E0234),
  within what the host entry around a call of it allows. Script functions reach Java as implementations of declared
  functional interfaces (5.12): each call of one is a host entry into its VM, on the VM's thread only, which `Vm`'s
  class Javadoc and `declareClass` warn about. No `ScriptType` names a function type, a `Subscription` or a module's
  type: the host never holds a function value (it holds proxies) and reads module state through published variables of
  host types; it sees every value as text through `Vm.inspect()` (M9, 5.18.1).

Milestone 7 adds (5.13.12):

- **Saves**: `Vm.save()`, a new `byte[]` in the format of 5.13.3, between calls only; `SavedVm.parse(byte[])`, which
  validates a save on any thread and gives its `formatVersion()` and `moduleNames()`; `Vm.restore(SavedVm,
  List<CompiledModule>)` and `restore(SavedVm, List<CompiledModule>, Migration)`, into a VM in which no module was ever
  installed, returning the list of mismatches the migration resolved; `InvalidSaveException`, an
  `IllegalArgumentException` whose `offset()` is the byte where decoding failed.
- **Java values in saves**: `Engine.Builder.declareCodec(String name, Class<T>, ValueCodec<? super T>)` and the
  interface `ValueCodec` (`write(T, DataOutput)`, `read(DataInput)`); `Engine.Builder.saveHostArray(String)`, which
  opts a declared host array's contents into saves.
- **Schema evolution**: the functional interface `Migration` (`Resolution resolve(Mismatch)`, and `Migration.DEFAULT`,
  which accepts only unique lambda substitutions); the sealed interface `Mismatch` and its 17 records, each with a
  `description()`; the class `Resolution` and its factories (`fail`, `accept`, `drop`, `reset`, `rename`, `replace`,
  `convert`, `rebind`, `unavailable`, `cancel`); `StateMismatchException`, an `IllegalStateException` whose
  `unresolved()` lists every mismatch resolved by `fail`.
- **Hot reload**: `Engine.compileReload(List<Source>, VmDefinitions)`, on any thread; `Vm.installReload(
  List<CompiledModule>, Migration)` and `Vm.reload(List<Source>)`, `reload(List<Source>, Migration)`, on the VM's
  thread, between calls, atomic (5.13.10).
- **Changed behaviour.** Every method of `Vm`, `VmRandom`, `GlobalVariable` and `HostArray`, and every host entry,
  throws `IllegalStateException` while a save, restore or reload matches state to code, and once a restore, or a
  reload's rollback, failed; the methods that change modules or definitions also while a restore or reload runs new
  initialisers (5.13.2, SP3). `TrapKind.FUNCTION_UNAVAILABLE` also covers values bound or loaded unavailable and
  slots and call sites a reload retired.

Milestone 9 adds (5.18, 3.8):

- **Inspection**: `Vm.inspect()`, on the VM's thread inside or outside a call, refused while a save, restore or reload
  holds the VM; the record `Inspection` with its nested `Module`, `Definition`, `Handler` and `Kind`, *(M10)* and
  `Coroutine`.
- **Change notifications**: `Vm.watch(String moduleName, String path, Runnable)` and `Vm.watch(String globalPath,
  Runnable)`, which throw `IllegalArgumentException` for a path that does not resolve; `Watch`, with `cancel()` and
  `isActive()`.
- **Timing**: `Engine.Builder.timing(boolean)`, off by default; `Vm.timing(boolean)`, on by default in a VM of a timed
  engine, which turns it off and on between calls, `true` throwing `IllegalStateException` in an untimed engine (after
  M10); `Vm.moduleTimings()`, `Vm.entryPointTimings()` and `Vm.resetTimings()`, which throw `IllegalStateException`
  in a VM of an untimed engine; the record `Timing(name, calls,
  nanoseconds, steps, allocatedBytes)`, which rejects a negative figure.
- **Console**: `Vm.console(String text)`, `Vm.console(String moduleName, String text)` and
  `Vm.evaluateInModule(String moduleName, String text)`, which throw `IllegalArgumentException` for a module that is
  not installed and `CompilationException` with the snippet's diagnostics only; the record `ConsoleResult(type, text)`.
- **Editor API** (3.8): `Engine.analyze(Source, VmDefinitions)`, on any thread against a snapshot, which throws
  `IllegalArgumentException` for definitions of another engine or a source name that is no module name, and no
  `CompilationException`; the final class `SourceAnalysis` with `source()`, `tokens()`, `syntaxTree()`,
  `diagnostics()`, `symbolAt(line, column)` and `completionsAt(line, column)`, which throw `IllegalArgumentException`
  for a line or a column below 1; the records `SourceToken(kind, location)`, with the enum `SourceToken.Kind`, and
  `SyntaxNode(kind, location, children)`; the final class `SymbolInfo`, with `name()`, `kind()`, `type()`,
  `reference()`, `definition()` and `module()`, and the enum `SymbolInfo.Kind`.
- **Changed behaviour.** The `IllegalArgumentException` of `vm.variable`, `vm.function` and `vm.call` for a type the
  host cannot hold points to `Vm.console()` and `Vm.inspect()`.

`i64` at the host boundary adds:

- `ScriptType.I64`, accepted wherever `I32` is: constants (`defineConstant` with a `Long`), global variables, with the
  unboxed `GlobalVariable.getLong()` and `setLong(long)`, host functions, exported functions (`vm.function`,
  `vm.call`), events, typed snippets, host arrays (a `long[]` column) and struct records (a `long` component). A Java
  `long` is `i64` in every host interface and every declared member, unboxed; a boxed `Long` is checked as `Integer`
  is for `i32`.
- `VmRandom.nextI64(long)` and `rangeI64(long, long)`, the host's forms of `random.nextI64` and the `i64`
  `random.range`, from the same generator (5.14), each attempt taking two outputs.
- **Changed behaviour.** A declared class's `long` members are `i64`: an `i32` no longer widens to a `long` parameter
  (it widens to `double` only, so `wide(long)` and `wide(double)` resolve to `wide(double)` for an `i32`), and the
  result forms `i32.fromLong` and `i32.wrapLong` are gone, `i32(x)` and the general `i32.wrap(x)` converting an `i64`.
  A functional interface's parameter limit counts slots, two per `long`. A saved `int[]` host column restores into a
  `long[]` column.

Modules in folders (language 2, 11.3) add:

- **Module names from paths.** `Source` is a final class, no longer a record: `Source.of(name, text)` as before, and
  `withModuleName(String)`, a copy whose module is the name given, for a source whose name gives none (an absolute
  path, a URL, a database key) or that the host names otherwise. `moduleName()` is that name, else the name derived
  from the source's name: its segments split at `/` and `\`, the last without `.script`, joined by `.`
  (`monsters/skeleton.script` is `monsters.skeleton`); a source whose name gives no module name throws
  `IllegalArgumentException` naming the source and why (an empty, `.` or `..` segment, an absolute path, a segment
  that is not an identifier or is a keyword), the first time a module name is needed. `equals` compares the name, the
  text and the explicit module name. Every method that takes a module name (`call`, `function`, `console`,
  `evaluateInModule`, `watch`, `disableModule`, `faultCount`, `cancelCoroutines`, `permitReplacement`, `timing`,
  `definingModule`'s result, `SavedVm.moduleNames()`, migrations' `ModuleMissing` and `rename`) takes or gives the
  whole dotted name.
- **Folders.** `Source.allIn(Path root)` reads every regular file whose name ends with `.script` under `root`, at any
  depth, as UTF-8 (`MalformedInputException` otherwise), each named by its path relative to `root` with `/` between
  segments whatever the platform, and returns them in the order of their module names. Symbolic links are not
  followed, neither to folders nor to files, so the scripts are those the tree holds and the walk always ends. A
  `root` that is not a folder is a `NotDirectoryException`; an empty folder gives an empty list. A file whose path
  gives no module name is an `IllegalArgumentException` naming the path, and so are two paths of one module name,
  which only a file name holding a `\` can give (`a\b.script` beside `a/b.script`, on Unix).
- **Batch order.** `compileAll`, `loadAll`, `compileReload` and `reload` order a batch by its imports, then by module
  name, never by the order of the list: among the sources whose imports of the batch are all placed, the one whose
  module name sorts first comes next, names sorting segment by segment by the UTF-16 code units of each segment, a
  name before the longer names it is a prefix of (`a` < `a.b` < `a.c` < `ab`). `ModuleNames.ORDER` is that order:
  `String.compareTo` on the dotted names, which is the same, since `.` sorts before every character of an identifier.
  So a batch installs, runs its handlers, saves and compiles to the same classes whatever the order of its list; a
  cycle is named from its module whose name sorts first.
- **Tooling.** `Inspection.Module` gains `sourceName()`, the name of the source the module was compiled from, beside
  its dotted `name()`; `ScriptStackFrame.sourceName()`, `SourceLocation.sourceName()` and `Diagnostic.render()` give
  the source's whole name, folders and all.

Values at the host boundary (5.19) add:

- **Reading content.** `Vm.value(String module, String name)` and `Vm.value(String, String, Class<T>)`, the value of
  an exported constant or module variable in its default form or as the class given; `IllegalArgumentException` for a
  module that is not installed, a name the module does not declare or does not export, a function or a type, a
  primitive class, and a type that cannot cross as the class given.
- **Collections, `Option`s and enums.** `vm.function` and `vm.call` call exported functions whose signatures hold
  collections (as Java arrays, `List` or `Collection` copies), `Option`s (`Optional`, `OptionalInt`, `OptionalLong`, a
  nullable reference) and enums without fields; host functions take Java arrays and, through a host interface, `List<X>`
  parameters, as copies. `Engine.Builder.mapEnum(Class<? extends Enum<?>>, String)` maps a Java enum to a module's enum,
  checked at compile time (E0298).
- **Exports.** `Vm.exports(String)` and `CompiledModule.exports()`, a list of the record `Export(name, kind, type,
  location)`, whose `type` is the sealed interface `TypeInfo` (`Builtin`, `Struct`, `EnumType`, `ListOf`, `ArrayOf`,
  `MapOf`, `OptionOf`, `ResultOf`, `NullableOf`, `JavaClass`, `FunctionOf`, `Other`, and `Opaque` with the listing
  below).
- **Host errors.** `Diagnostic.error(SourceLocation, String code, String message, Source)`, an error the host reports
  at a location of a script, rendered with the source line and carets; the exception `HostFunctionException`, whose
  message is a host function's trap's whole message; `ScriptTrap.location()`, the innermost script frame's position,
  and `ScriptTrap.render()`, the trap as `source:line:column: message` and its script stack trace. *(After M10)*
  `ScriptTrap.diagnostic(String code)`, the trap as such an error at its position, with the source line the trap
  took from its unit, empty without a known source; `ScriptStackFrame(moduleName, functionName, location)`, each
  frame with its position, a `SourceLocation`, and `sourceName()`, `line()` and `column()` from it (5.6).
- **Changed behaviour.** The message of a `java exception` trap ends with its cause's class and message. Exported
  functions with an `Option`, a collection or an enum without fields are callable from the host, and the messages of
  `vm.function` and `vm.call` for a Java type a value cannot cross as name the parameter and both types.

An engine without the built-in generator (5.14) adds:

- **The switch.** `Engine.Builder.builtInRandom(boolean)`, on by default and fixed when the engine is built, and
  `Engine.builtInRandom()`. Off, every use of `random` in a module, a snippet or a console line is E0314 (language
  14.5), `random` stays a reserved name, and the editor API (3.8) neither completes nor resolves it.
- **The host's generator.** `Vm.random()` throws `IllegalStateException` in a VM of such an engine: there is no
  generator for the host to seed or draw from, and the host passes scripts generators of its own.
- **Saves.** `SavedVm.holdsGenerator()`, whether a save holds generator state. A VM of such an engine saves none, and a
  save restores only into a VM whose engine agrees: generator state into an engine without the generator, or none into
  an engine with it, is an `InvalidSaveException` naming the cause (5.13.3, 5.13.9).

An engine whose clock counts ticks (5.12, 5.14) adds:

- **The setting.** `Engine.Builder.ticksPerSecond(int)`, positive (`IllegalArgumentException` otherwise), unset by
  default and fixed when the engine is built, and `Engine.ticksPerSecond()`, an `OptionalInt`, empty for the default
  clock in seconds. Set, `wait n ticks;` compiles (language 13.3); unset, it is E0315.
- **The clock.** `Vm.advanceTick()` runs one tick, as `advance(seconds)` does, and `Vm.advanceTicks(long count)` runs
  `count` ticks, each a host entry of its own, stopping after the first tick in which a coroutine trapped, whose first
  trap it throws (`IllegalArgumentException` for a negative count). Each throws `IllegalStateException` on a clock in
  seconds, and `advance(seconds)` throws it on a clock in ticks, so that no host mixes the two. `Vm.ticks()`, on
  either clock, is the number of ticks the VM ran; a rollback puts it back.
- **Saves.** `SavedVm.ticksPerSecond()`, the clock a save holds. A save restores only into a VM whose engine has the
  same clock; any other restore is an `InvalidSaveException` naming both clocks (5.13.3, 5.13.9).

Naming the definition at fault (5.6, 3.6) adds:

- **The functions of a trap.** The record `ScriptFunction(kind, moduleName, name)`, its `Kind` one of `FUNCTION`,
  `LAMBDA`, `HANDLER`, `COROUTINE`, `INITIALIZER` and `SNIPPET`, usable as a map key; `ScriptTrap.function()`, the
  innermost script frame's function, and `ScriptTrap.entryPoint()`, the definition the VM ran for the host, a dispatch
  or a tick: the exported function called, the handler or subscribed function, the coroutine, the module initialiser,
  the snippet, or the function value Java called. Each is an `Optional`, empty for a trap without a script frame and
  after Java serialization.
- **The codes.** `Diagnostic.codes()`, the list of `Diagnostic.Code(code, severity, title)` the compiler can report,
  sorted by code, the same as `docs/DIAGNOSTICS.md`. It and `TrapKind` are documented as stable lists: an entry keeps
  its meaning, later versions add entries.

Saving chosen modules and the compatibility of saves (5.13.2, 5.13.3) add:

- **The subset.** `Vm.save(Set<String> moduleNames)`, the state of the installed modules named only
  (`IllegalArgumentException` for a name not installed, `NullPointerException` for `null`): the other modules'
  variables, subscriptions and live coroutines are left out, their functions and types saved as code, and a save whose
  state holds a subscription or a live coroutine of a module left out is refused (`IllegalStateException` naming the
  path). A module left out restores as a module new to the save.
- **The promise.** Every release reads the format versions earlier releases wrote (FMT10). A save of a version the
  library does not read throws `UnsupportedSaveVersionException`, an `InvalidSaveException` (a sealed class, with that one
  subclass) carrying `version()`, `oldestReadable()`, `newestReadable()` and `isNewer()`.
- **Size.** `Vm.size()` is a model of the live data, which the VM size limit bounds; it bounds no save's length, which
  adds the schema's names and the codecs' bytes: only saving gives it.

Listing and restricting what scripts reach (5.15) adds:

- **Deny by default.** `Engine.Builder.exposedMembersOnly(boolean)`, off by default, and
  `Engine.exposedMembersOnly()`. On, every class declaration is narrowed as if it used `expose`: scripts see only the
  members it exposes, an inherited member only if the declared supertype's declaration exposes it too, and a member
  that is not exposed is E0230 (E0251 for `new`), as a hidden one is. Struct records and mapped enums are not narrowed.
- **The listing.** `Engine.definitions()`, the engine's definitions as a new VM starts with them (usable with
  `compile` and `analyze`), and on any `VmDefinitions` (`Vm.definitions()` as before): `functions()`,
  `constants()`, `variables()`, `events()`, `hostArrays()`, `classes()`, `structs()`, `enums()` and
  `builtInNamespaces()`, each a list sorted by name of the final classes `FunctionDefinition` (`name`,
  `parameterTypes`, `resultType`, `type()` as a `TypeInfo.FunctionOf`), `ConstantDefinition` (`name`, `type`,
  `value`), `VariableDefinition` (`name`, `type`, `readOnly`), `EventDefinition` (`name`, `parameterTypes`),
  `HostArrayDefinition` (`name`, `elementType`), `ClassDefinition` (`name`, `javaClass`, `supertypes`,
  `constructors`, `methods`, `fields`), `MethodDefinition` (`name`, `isStatic`, `parameterTypes`, `resultType`),
  `FieldDefinition` (`name`, `isStatic`, `type`, `writable`, `writeType`), `StructDefinition` (`name`, `fields`
  as records `StructDefinition.Field(name, type)`, `records`) and `EnumDefinition` (`name`, `javaClass`,
  `variants`), all with `description()`, an `Optional<String>`. Types are `TypeInfo`, with the new `Opaque(name,
  javaClass)` for an undeclared class a member exposes as opaque. What modules publish is not listed.
- **Descriptions.** An overload with a last `String description` parameter of `Engine.Builder.defineConstant`,
  `defineFunction` (both forms), `declareEvent(String, List<ScriptType>, String)`, `declareHostArray`,
  `declareStruct`, `mapRecord` and `mapEnum`, and of `Vm.defineConstant`, `defineFunction` (both forms),
  `defineVariable` and `defineReadOnlyVariable`; `ClassDeclaration.description(text)` and `describe(memberName,
  text)`, which rejects a name the class has no public member of. The forms without a description stay; a VM
  redefinition states its description anew, so one without removes it. Descriptions are never saved and change
  neither compilation nor class bytes.
- **Changed behaviour.** An opaque Java type is `TypeInfo.Opaque` in `exports()` too, where it was `Other`.
  `TypeInfo.FunctionOf.name()` leaves out the result `()` of a function without a value (`fn(i32)`), as scripts write
  it.

What an engine forbids its modules (5.8) adds:

- **The settings.** `Engine.Builder.moduleState(boolean)` and `Engine.Builder.globalDeclarations(boolean)`, both on by
  default, and `Engine.Builder.restrictImports(String modulePrefix, String... importablePrefixes)`, callable several
  times, a later call with the same prefix adding importable prefixes; each prefix a module name optionally followed by
  `.`, stored without it (`IllegalArgumentException` otherwise, `NullPointerException` for `null`). All three are fixed
  when the engine is built, read back with `Engine.moduleState()`, `Engine.globalDeclarations()` and
  `Engine.importRules()`, an unmodifiable `Map<String, List<String>>` in the order the prefixes were first given.
- **The errors.** Off, `moduleState` makes a top-level `var` E0316 and a `coroutine fn` E0317, at their keywords;
  `globalDeclarations` makes `global` E0318, at `global`; an import outside its module's rule is E0319, at the
  imported module's name (language 2, 11.3).

The syntax tree as stable API, and the analysis of a compiled source (3.8), add:

- **The tree.** `SyntaxNode` becomes a final class: `kind()`, now the enum `SyntaxNode.Kind` (one constant per
  construct; the `String` kind is gone), `role()`, an `Optional<SyntaxNode.Role>`, its role in its parent, empty for
  the root, `location()`, `children()`, `child(Role)`, an `Optional<SyntaxNode>`, and `children(Role)`, `text()`, an
  `Optional<String>`, the name or the operator a node writes, `value()`, an `Optional<Object>`, a literal's value,
  and `flags()`, a `Set<SyntaxNode.Flag>`; a public constructor with all seven, which rejects a value that is no
  literal's (`IllegalArgumentException`); equality by value, children included.
- **The analysis of a compiled source.** `CompiledModule.analysis()`, the `SourceAnalysis` `analyze` gives for the
  same source against the definitions it was compiled against, built when first asked, and
  `CompilationException.analyses()`, those of the sources compiled, empty for a snippet and after Java serialization.
- **Changed behaviour.** `Vm.load` compiles against a snapshot of the VM's definitions, as `compile(source,
  definitions())` does, so that its module's analysis is checked against definitions that do not change.

Typed readers, declared enums and signature checks without a VM (5.19, 5.15, 5.5) add:

- **Typed readers.** `Vm.value(String, String, Class<T>)` returns a non-null `T`, and refuses a form that could read
  `null` (a nullable type, an `Option` as its payload's class, or a collection of those as an array) with
  `IllegalArgumentException`; `Vm.optionalValue(String, String, Class<T>)`, an `Optional<T>`, empty for `null` and
  `None`; `Vm.values(String, String, Class<T>)`, the elements of a `List` or `Array` export as an unmodifiable
  `List<T>`. `Vm.value(String, String)` stays `@Nullable`.
- **Declared enums.** `Engine.Builder.declareEnum(Class<?>)` and `declareEnum(Class<?>, Consumer<ClassDeclaration>)`,
  which declare an enum with every constant exposed; they take any class, so that a host passes an enum it found by
  reflection without a cast, and refuse one that is no enum with `IllegalArgumentException`.
- **Signature checks.** `CompiledModule.functionMismatch(String functionName, Class<?> functionalInterface)`, an
  `Optional<String>`: empty when `Vm.function` accepts the function through the interface, else the message it would
  throw; `IllegalArgumentException` for a name that is no exported function or a class that is no host functional
  interface. `TypeInfo.Builtin.I32`, `I64`, `F32`, `BOOL`, `STRING` and `UNIT`, its constructor refusing any other name.
- **Changed behaviour.** `Vm.value(String, String, Class<T>)` is no longer `@Nullable`; it refuses the forms above,
  among them an `Option` read as its payload's class, which gave `null` for `None`. The message of `Vm.function` for
  an interface that does not fit names what differs, a parameter with both types, the counts or the result, not both
  method types.

Types opened through a lookup (5.15) add:

- **The lookups.** `Engine.Builder.lookup(MethodHandles.Lookup)`, callable several times, which refuses a lookup
  without full privilege access (`IllegalArgumentException`, `NullPointerException` for `null`). A record, enum, class
  or interface that is not public, or whose package its module does not export to the unit loaders, is accepted by
  `declareStruct`, `declareClass`, `declareEnum`, `mapRecord`, `defineFunction(name, Class<F>, F)` (on the builder and on
  a VM), `Vm.function`, `Vm.event`, `Vm.snippet` and `CompiledModule.functionMismatch` when one of the builder's
  lookups can access it (`mapEnum` never needed one); scripts still see only its public members, and a record's
  components.
- **Changed behaviour.** A refusal of a type for its access adds that the builder has no lookup that could open it
  (naming `Engine.Builder.lookup`) or that none of its lookups can access it. `build()` refuses
  (`IllegalStateException`) a class opened through a lookup that extends a public declared class.

Definitions limited to modules (5.8), and the engine of a compiled module, add:

- **The setting.** `Engine.Builder.restrictDeclaration(String path, String... modulePrefixes)`, callable several
  times, a later call with the same path adding prefixes; the path valid (`GlobalPaths`), each prefix a module name
  optionally followed by `.`, stored without it (`IllegalArgumentException` otherwise, `NullPointerException` for
  `null`); `build()` refuses (`IllegalArgumentException`) a path at which and under which the builder defines nothing.
  Read back with `Engine.declarationRules()`, an unmodifiable `Map<String, List<String>>` in the order the paths were
  first given.
- **The errors.** To a module no prefix of a rule covers, the definitions at and under its path do not exist: E0201 or
  E0229 as for any unknown name, E0306 still for a publication at such a path (language 11.3).
- **The engine of a module.** `CompiledModule.engine()`, public, so a host handed compiled modules checks that they
  belong to the engine it makes a VM of.
- **Changed behaviour.** A refused import (E0319) of a module that is not installed no longer reports E0301 too.

A host's checks without a VM (3.6, 5.19) add:

- **Diagnostics without a position.** `SourceLocation.of(String sourceName)`, a location that names a source and no
  position in it (line, column and offsets 0; the canonical constructor accepts exactly that besides a position), and
  `SourceLocation.hasPosition()`; `toString()` gives `name:line:column`, or `name`. `Diagnostic.error(String
  sourceName, String code, String message)`, an error of a whole source, and `Diagnostic.error(String code, String
  message)`, one of the whole program, whose `location()` is `null`; `Diagnostic.error(SourceLocation, ...)` takes a
  location without a position too. `Diagnostic.sourceOrder()`, the `Comparator` of the API's lists, for a host that
  sorts its own.
- **Constants without a VM.** `CompiledModule.value(String name, Class<T> type)` and `optionalValue(String, Class<T>)`,
  an exported constant's value as `Vm.value` and `Vm.optionalValue` read it, from the value the compiler folded.
- **Exact results.** `CompiledModule.exactFunctionMismatch(String functionName, Class<?> functionalInterface)`, the
  message of `functionMismatch`, or else what of the result would not reach the host whole.
- **Changed behaviour.** `Diagnostic.location()` is `@Nullable`; the compiler's diagnostics always have a positioned
  location. `declareEnum` takes a `Class<?>`. The method of a host interface that inherits it from a generic interface
  takes and returns the types the interface gives it (`String` for `get` through `interface Naming extends
  Supplier<String>`), for `Vm.function` and both checks, where it took their erasures.

Exact member descriptions, parameter names and plain trap messages (5.15, 5.6) add:

- **Exact descriptions.** `ClassDeclaration.describe(Member member, String text)`, the description of one constructor,
  method or field, which wins over that of its name for that member, a later call for it replacing it; it refuses a
  member that is not a public member of the class as `expose(Member...)` does.
- **Parameter names.** `MethodDefinition.parameterNames()` and `FunctionDefinition.parameterNames()`, a `List<String>`
  as long as `parameterTypes()`, and `parameterNamesPresent()`, whether they are the parameters' names rather than
  `arg0`, `arg1`... (true without parameters). `Engine.Builder.defineFunction(String, MethodHandle, String description,
  List<String> parameterNames)` and the same on `Vm`, which refuse a count other than the handle's, a name given twice,
  and one that is not an identifier or is a keyword (`IllegalArgumentException`).
- **Plain trap messages.** `Engine.Builder.plainTrapMessages(Class<? extends RuntimeException>...)`, callable several
  times, which refuses `ScriptTrap` and its supertypes (`IllegalArgumentException`), and `Engine.plainTrapMessages()`,
  an unmodifiable `Set` in the order the types were first given.
- **Changed behaviour.** `MethodDefinition.toString()` and `FunctionDefinition.toString()` show the parameter names
  when they are present (`targetsInArc(range: f32, degrees: f32) -> i32`); a function without them keeps `name: type`.
  A `HostFunctionException` with a blank message gives its trap the usual message, which names its class.

Light traps (5.6) add:

- **The setting.** `Engine.Builder.lightTraps(boolean)`, false by default, and `Engine.lightTraps()`: an engine with
  light traps creates its traps without a Java stack trace, `getStackTrace()` empty, but for the trap of a stack
  overflow, which keeps the overflow's; every other accessor of `ScriptTrap` gives what it gives in an ordinary engine.

Every method checks its arguments before it changes anything: `NullPointerException` for `null`,
`IllegalArgumentException` for an invalid name, type or value, `IllegalStateException` for a conflict with the VM's
state (a module name in use, a redefinition the rules of 5.9 reject).

**Script types and host interfaces.** Where Java types meet script types (the method types of host functions and of host
interfaces), the mapping is exact: `int` is `i32`, `long` `i64`, `float` `f32`, `boolean` `bool`, `String` `string`, a
class the engine declares its class type (M3), a record the engine declares or maps as a struct that struct (M4), `void`
no value; boxed classes and every other type are rejected, except the forms of 5.19: a Java array or `List<X>` parameter
of a host function, and the collection, `Option` and enum forms of the methods of `vm.function`'s interfaces. A Java
method type carries no nullness, so these types are all non-null (a `null` result traps, 5.5, and a `null` argument is
rejected, 5.6). Values passed as `Object` (`vm.call`, `vm.defineVariable`, `GlobalVariable.set`) are boxed (`Integer`,
`Long`, `Float`, `Boolean`, `String`) or, for a Java class type, the object itself, or for a struct an instance of its
record, and are checked against the type before anything changes (`HostTypes.requireValue`): of the exact boxed class,
or an instance of the declared class, and `null` only for a nullable type (`NullPointerException` otherwise, naming the
parameter), so that no `null` or object of the wrong class reaches script code as a raw `NullPointerException` or
`ClassCastException`. `vm.function`, `vm.snippet` and `defineFunction(path, interface, implementation)` take a **host
functional interface**: a public, non-sealed interface with exactly one abstract method in the sense of JLS 9.8
(abstract methods matching a public method of `Object` do not count), in a package its module exports to everyone (any
package on the class path), or such an interface that one of the engine builder's lookups opens (5.15), whose method
is found and whose instances are made through that lookup instead. The engine finds the method with `Class.getMethods()`, reaches it with
`MethodHandles.publicLookup().findVirtual` on the interface itself, and builds instances with
`MethodHandleProxies.asInterfaceInstance`, which need exactly those access conditions: the method may be inherited from
an interface that is not public, since it is reached through the public one, as Java code would call it. A generic
interface's erased types do not map (`Supplier<String>` returns `Object`), so an `f32` or `string` result needs an
interface of the host's own; the JDK's primitive interfaces (`IntBinaryOperator`, `LongUnaryOperator`,
`BooleanSupplier`, `Runnable`) fit where their types do.
