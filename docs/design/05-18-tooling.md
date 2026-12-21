### 5.18 Tooling *(M9, M10)*

Debug UIs read a VM through two host-side features that run no script code: an **inspection** of everything the VM
holds, and **change notifications** on variables. Both use one walker over values by their semantic type. A third,
**timing**, measures what each module and each entry point consumes (5.18.3), and the **console** runs snippets of any
result type in the global scope or in a module's, showing their results as inspection text (5.18.4). Editors read a
module's source rather than a VM, through the editor API (3.8). On an engine without the built-in generator (5.14), the
console reports `random` as E0314 like any snippet, and the editor API offers no `random` to complete or hover. A host
that checks its content in scripts reads their syntax tree, stable API, from the analysis of each compiled module
(`CompiledModule.analysis()`, 3.8), without parsing the sources again. A tool that documents the host's API rather
than a module, such as a generated reference for modders or an editor's library pane, reads `Engine.definitions()` or
`Vm.definitions()` (5.15): everything scripts reach, by name, with script types and the host's descriptions.
`SymbolInfo` does not carry descriptions: a hover that wants one looks the symbol's path up in that listing.

#### 5.18.1 Inspection

```java
Inspection inspection = vm.inspect();
for (Inspection.Module module : inspection.modules()) {          // installation order
    for (Inspection.Definition definition : module.definitions()) {
        // "hp", VARIABLE, "i32", exported=false, owner=empty, value="10"
    }
}
inspection.globals();      // the global scope in definition order, publications with their owner module
inspection.handlers();     // every live subscription in dispatch order: event path, owner module, function
inspection.coroutines();   // (M10) every live coroutine in start order: function, module, state, location
```

`Inspection` is a record of four lists. `Inspection.Module` gives a module's name (dotted, `monsters.skeleton`), the
name of the source it was compiled from (`monsters/skeleton.script`, `sourceName()`, which a debug view shows to open
the file), its enabled flag and its fault count (5.6, M8) and its definitions: its variables (`VARIABLE` for
`var`, `READ_ONLY_VARIABLE` for `let`) with their values, its named functions, methods and operators (the initialiser
left out), its structs and enums, and its exported constants; each with the flag saying whether the module exports
it. Private constants are folded at compile time and not kept. `globals` lists host and engine variables and constants, host functions, published definitions (whose
`owner` names the publishing module), host arrays and events (`events.PATH`); a name is a full path, and namespaces
are not entries. `Inspection.Handler` names a subscription's event, the module that owns it and its function.

*(M10)* `Inspection.Coroutine` names a live coroutine's function (`quests.ask`), its starting module (5.7; `module()` is
empty when no installed module has the frame's starting index, rather than naming the function's module), its state
and its location, `source:line` of the function's module. The states are `waiting 1.25 s` (the time left on the
VM's clock), `waiting for the next tick`, `waiting until a condition`, `waiting for quests.ask` (a join; `waiting for a
coroutine that ended` when the joined one is an ended coroutine a restore rebuilt) and `running`, for one whose code
runs when a host function it calls inspects the VM. The location is the line of the wait it suspended at, or resumed
from while it runs; a coroutine a reset restarted (5.13) is at its declaration's line. A coroutine is listed from its
first suspension: during its first run it is not in the scheduler's list yet. Its frame variables are not listed. A
coroutine function is a `FUNCTION` definition whose type reads `coroutine fn(i32) -> i32`. The texts come from the
scheduler's frames and the installation's state schema (`ModuleStateSchema.Coroutine` and its `FrameState`s, which
keep each wait's line and whether it is a `wait until`), so listing coroutines runs no script code either.

`Inspection.Definition` is a final class rather than a record: its `owner` and `value` are absent for most kinds, and
`Optional` stays a return type only, so the class keeps nullable fields behind `Optional` getters.

A definition's `type` is the script text of its type, as diagnostics write it (`List<Monster>`, `fn(i32) -> bool`).
Its `value` is the **inspection text**: the language's canonical text form (language 6.10) where the type has one,
otherwise the value as script source would construct it.

| Value | Text |
|-------|------|
| `i32`, `i64`, `f32`, `bool`, vectors, `quat` | as 6.10: `3`, `0.1`, `NaN`, `true`, `vec3(1.0, 2.0, 3.0)` (an `i64` without its suffix) |
| `string` | quoted and escaped, as a string element in 6.10: `"a\tb"` |
| struct | `Point { x: 1, y: 2 }`, fields in declaration order; a declared `toString` is not called |
| sum type, `Option`, `Result` | the variant as its construction: `Some(3)`, `None`, `Ok(1)`, `Shape.Circle { radius: 1.0 }` |
| array, list, map | as 6.10 (`[1, 2]`, `["a": 1]`, `[:]`), at most 100 elements, then `, … 900 more]`; 1,000 entries, 100,000 removed map entries skipped and 10,000 characters per text |
| function value | `fn` and its stable identity (5.13.6): `fn combat.heal`, `fn combat.make.<lambda>#2` |
| `Subscription` | `subscription entity.hit`, or `subscription cancelled` |
| `Coroutine` (M10) | `<coroutine quests.intro>`, its function; `<coroutine ended>` for an ended coroutine a restore rebuilt |
| Java reference | `<Monster>`, the script name of the declared type; `null` |
| `()` | `()` |

A function's identity is its module, then the enclosing functions outermost first, with the ordinal of a lambda or a
handler in its scope (`combat.on hit#1`). Nesting deeper than 16 levels writes `…`. A value's text has three totals
besides, so that collections sharing their storages, nesting many levels or holding many removed entries never cost
more than a debug view shows: once it showed 1,000 entries of all its collections (`InspectionText.MAX_TOTAL_ENTRIES`),
each collection still open shows no more entries and says how many it leaves out (`[[0, 1, … 98 more], … 99 more]`);
once it skipped 100,000 removed map entries to reach live ones (`MAX_REMOVED_SKIPPED`: a map keeps its removed
entries until it grows or compacts), each map does the same, the walker asking for an entry before it skips the
removed ones in front of it; a text longer than 10,000 characters (`MAX_CHARACTERS`) is cut there, never inside an
escape or a surrogate pair, and ends with `…`, a string being quoted only up to the cut. Since no script code runs,
inspecting cannot trap, change state, charge a budget or depend on anything but the values.

`inspect()` runs on the VM's thread, inside or outside a call, and throws `IllegalStateException` while a save,
restore or reload holds the VM exclusively (5.13). It allocates its result: it is a debug tool, not a per-frame path.

**Mechanism.** `internal.inspect.ValueWalker` visits a value of a semantic `Type` from its scalars, recursively, by
field and variant name through `Layouts` (4.1), and drives a `ValueVisitor`. It reads scalars with the save's readers
(`ScalarSource`, `CellScalars` for a variable's cells, `StorageScalars` for the rows of a column storage), which it
keeps per nesting level and reuses, and caches each struct's field offsets and each sum type's variant layouts.
`InspectionText` is the visitor that writes the text above. `internal.runtime.InspectionBuilder` assembles the result
from each installation's state schema (5.13.17), the global scope, the host arrays, the event registries and,
*(M10)*, the scheduler's live coroutines.

**What the host can hold.** No `ScriptType` names a collection, a function type, a sum type or a struct without a
record, and `vm.variable` refuses them with `IllegalArgumentException`. Collections, `Option`s and enums without fields
reach the host as copies, through `Vm.value` and the converted calls of `vm.function` and `vm.call` (5.19); a function
type, a sum type with fields, a `Result` and a struct without a record never do, and the message of `vm.function` and
`vm.call` for them points to `Vm.console()` (5.18.4) and `Vm.inspect()`; a snippet can also compute a value the host can
hold (`items.length`). A host-side object model of script collections, views over the storages rather than copies, would
be a second API with its own lifetime rules, for no requirement the brief states.

#### 5.18.2 Change notifications

```java
Watch watch = vm.watch("combat", "player.position.x", () -> ui.refresh());   // a module's variable, private too
vm.watch("gold", () -> ui.refreshGold());                                     // a host, engine or published global
watch.cancel();
```

A watch names a variable, optionally followed by struct field names. For a global path the longest prefix that names
a global variable is the variable and the rest are fields. Each field must belong to a struct; a sum type, `Option`,
`Result` or collection ends the path and is compared whole. A path that does not resolve when the watch is created
throws `IllegalArgumentException`. The listener reads what it needs through `inspect()`, `vm.variable` or a snippet.

- **When.** At the end of each **outermost host operation**: an outermost host entry (an exported function, a snippet,
  `evaluate`, a raise, a callback, the initialiser of an `install` or `load`, *(M10)* a tick, `advance`), a
  transaction after its commit or rollback, and a host write outside a call (`GlobalVariable.set`, `setInt`,
  `setFloat`, `setBoolean`, and `defineVariable` or `defineReadOnlyVariable` of an existing path). `loadAll`,
  `install`, `load`, `reload`, `installReload` and `restore` are **batches**: the initialisers they run are host
  entries, but delivery waits for the batch to end and then happens once, after the new modules are published. Inside
  a call nothing is delivered; a host write during a call is seen at the call's end. *(M10)* The changes the
  coroutines of a tick make are delivered once, when `advance` returns.
- **What.** A watch fires when its value differs from its value at the previous comparison, or at its creation.
  Equality is **sameness**: bit patterns for `f32` (`NaN` equals itself, `-0.0` differs from `0.0`), `equals` for
  strings, identity for Java objects, function values and subscriptions, element by element for collections, tag
  first then field by field for structs and sum types. A value changed and changed back within one operation is not a
  change, and a rolled-back transaction leaves nothing to notify. A value rebuilt with equal elements but shared
  otherwise (`[a, a]` where it was `[a, b]`, `a` and `b` equal) is reported as changed: the comparison follows
  storages, below. The watch follows its variable by name across reloads: a reload that removes the variable, or
  changes its type so that the path no longer resolves, fires once; one that gives the value another type fires, even
  where the new value's scalars hold the old one's bits (`1` and `true`); the watch stays registered and fires again
  when the variable returns.
- **Order.** Listeners run in watch creation order, after the operation has returned or trapped.
- **Re-entrance.** While listeners run the VM is **delivering**: operations a listener starts run normally but do not
  deliver. Their changes are compared at the next outermost operation after the delivery, so a listener that writes a
  watched value cannot loop.
- **Exceptions.** A listener's exception propagates from the operation that delivered it, and the watches not yet
  delivered stay pending for the next delivery. When the operation itself trapped, the trap propagates and the
  listener's exception is added to it as suppressed.
- **Not watched:** host arrays (the host's own data), events and definitions. Watches are not saved: a restored VM
  starts with none.

**Mechanism.** `internal.runtime.Watches` is held by `HostEntryState` in a field that stays `null` until the first
watch. `HostEntryState` also counts open batches; `exit(Throwable)` and `exitMetered(Throwable)`, which run in the
host entry's `tryFinally` cleanup and receive its throwable, end with `deliverIfWatched`, which returns at once
unless watches exist, the nesting is zero, no batch is open, the VM is not held exclusively and it is usable: a
failed restore, reload or rollback delivers nothing, since no listener could use the VM. On the trap path the
listeners run under a method-handle `catchException` that adds a listener's exception to the trap, so no Java code
catches the trap itself. Batches are a reusable `AutoCloseable` from `HostEntryState.beginBatch()`, whose `close`
delivers once. Host writes outside a call deliver through `VmRuntime.afterHostWrite()`.

Each watch keeps its target: the field path resolved against the variable's type (`FieldPath`), the cells read
through `CellScalars`, and the installation they belong to, re-resolved when the installation changes. Its
`ValueCapture` flattens the value at the path into a reusable `long[]` of primitive bits and an `Object[]` of
references and compares while storing, so an unchanged value allocates nothing. Collections are not walked where
they are met: the walker defers each to the capture (`ValueVisitor.defersCollection`), which numbers its storage by
identity, in the order met, and flattens each storage once, after the parts met before it, from a work list. A
comparison thus costs what the storages reachable from the value hold, each once however many parts share it, and
recurses no deeper than the value's type nests its fields and variants, whatever the data's depth: a chain of 200,000
nested lists, or 40 levels each holding the level below twice, is compared in linear time and stack. With the
watched value's type the target keeps its deep layout fingerprint, and a capture of another type is cleared before
the comparison. A comparison **stores the new capture
at once** and sets the watch's `pending` flag when it differed, so a capture never outlives one comparison: a removed
variable clears it, and a reload re-captures even while a notification is pending; no capture keeps an old
installation's loader reachable through a function value.
The capture and its storage table keep room for the value of the last comparison, not the largest ever compared:
the table empties only the buckets the comparison used, and the table and the buffers shrink when a comparison uses
under a quarter of them, so a watch whose value shrank for good compares at the cost of its new value.

**Cost.** Unwatched: no change to generated code or to any cell write; one null test of a field the exit already
touches, once per outermost host operation. Watched: one capture of each watched value per outermost operation,
proportional to the storages it reaches, each counted once, and to nothing it held before.

A switchable call site per cell write is not used: it would put an `invokedynamic` on every write
of every variable for a feature only debug UIs use, it would miss element writes into collections, which are column
stores, and comparing at the end of the operation handles transaction rollbacks for free.

#### 5.18.3 Timing

```java
var engine = Engine.builder().timing(true).build();   // off by default
vm.timing(false);         // a VM's timing starts on; off and on again between calls
vm.moduleTimings();       // every module charged, in installation order
vm.entryPointTimings();   // every entry point called, in first-use order
vm.resetTimings();
// record Timing(String name, long calls, long nanoseconds, long steps, long allocatedBytes)
```

Timing is an **engine setting**: its code is chosen when a VM's handles and registries are built, so a VM of an
untimed engine runs exactly the paths it runs without the feature. The three methods throw `IllegalStateException` in
an untimed engine. *(after M10)* Within a timed engine, each VM can turn its timing off and on between calls
(`Vm.timing(boolean)`): it starts on, as `timing(true)` has always promised, and a host turns it off where it wants
no figures and no cost, for a VM of a test or a tool, say. Off, its calls are neither timed nor counted and the
figures keep what the calls made while it was on. `Vm.timing(true)` throws `IllegalStateException` in an untimed
engine, as the three methods do, while `timing(false)` there does nothing, the VM's timing being off already; a call
during a call into the VM throws, so that no entry begins timed and ends untimed. Figures accumulate from the VM's creation or the last `resetTimings()`; a host wanting figures per
frame subtracts two snapshots. A module is timed by name: a reload, or a removal and a new installation, keep its
figures. A save carries no figures: a restored VM reports what it consumed since its creation, a restore's
initialisers of variables the save lacks under `initializer combat`. Steps and bytes are those of the meter's budgets,
counted in a metered engine only, 0 otherwise.

**Entry points** are the outermost host entries, named from a fixed vocabulary: `function combat.update` (`vm.function`,
`vm.call`), `initializer combat` (an installation, and a restore's variable initialisers), `event entity.hit` (a host
raise), `callback combat.onHit` (a Java call of a function value, named by its function as inspection names it),
`snippet` (every global-scope snippet and evaluation together, since entries per text would grow without bound) and
`transaction`; the console adds `console combat` and `console` (milestone 9 design 5), and `vm.advance` adds `tick`
(M10). An entry point counts everything its call consumed, nested calls included.

**Attribution: the module whose code was entered last is charged**, inclusive of what that code calls (other modules'
functions, function values of other modules, host functions, Java code). The current module changes, and is restored
when the inner part ends, at every host entry with an owner, at any nesting (an exported function, an initialiser, a
callback, whose module is read at run time from the function value's slot), and at every handler of every dispatch,
host and script raises alike (the handler's function's module, or its owner's when the slot is retired, as the
budget's key, 5.12). A snippet, a transaction and a raise have no module: until a handler or an entry with an owner
runs, their time goes to their entry point only. So a slow handler of a mod raised by another module's script is
charged to the mod, while the budget rules of 5.7 are unchanged: a script raise's handlers still spend the raiser's
share. *(M10)* A tick's resumes are its handlers: each is charged to the module of the coroutine's function, the code
that runs, while its budget is the share of the coroutine's starting module (5.7, `DispatchStack.startCoroutine`). A
module's `calls` counts how often its code was entered: an entry with it as owner, a callback of its function,
a handler. Exclusive time per module would need a wrapper on every cross-module call site and function-value call,
which 5.5 keeps unwrapped; it is not offered.

**Mechanism.** `internal.runtime.Timer`, one per VM of a timed engine, held by the VM's `DispatchStack` (`null`
otherwise, and `HostEntryState.timer()` reads it there; `activeTimer()` reads the same timer while the VM's timing is
on, `null` while it is off, for the run-time checks of dispatches and transactions): accounts by module id (a dense id per module name, mapped from
each module index as `ModuleFaults` gives it, through `DispatchStack.nameModule`) and by entry-point id, a stack of the
modules to return to, a `LongSupplier` clock (`System::nanoTime`; `RuntimeHooks.clock` lets a test give its own), and
the meter, if any. At each change of module it **charges** the module it leaves with the time since the last charge
and with the steps and bytes left in the meter's running share that decreased since then, then re-reads them.

- **Host entries.** `HostEntry.wrap` takes an `EntryPoint`, a record of the entry point's name and its owner (the
  module a metered VM grants the call's share to); `wrapCallback` builds a callback's entry, whose module and name the
  timer reads from the function value; `wrapRaise` takes the event's path, and `wrapTick` (M10) the entry point `tick`.
  In a timed VM, each composes a **timing layer** inside the entry: after its `enter`, so after an outermost metered
  entry granted the share, and before its
  `exit`, so before watch delivery (5.18.2), which no module is charged for. The layer is a `tryFinally`:
  `Timer.enterEntry` (or `enterCallback`) returns the depth of the timer's stack it found, pushes the current module
  and switches to the owner's, if any; `exitEntry` charges and restores that depth however the entry ends, which also
  ends the timer's part of any dispatch a throwable left inside it. The outermost entry (depth 0) then charges its entry
  point with everything charged since it began. The layer stands behind `MethodHandles.guardWithTest` on the timer's
  switch, a `MutableCallSite` whose target is a constant `true` or `false` (`Timer.onTest`, `setRunning`): the JIT
  folds the test, so a VM whose timing is off runs the entry without its layer, and turning it on or off recompiles
  the entries once. A transaction is not a host entry: `VmRuntime.transaction` enters and
  exits the timer around it, after the transaction's share was granted.
- **Dispatches.** `EventRegistry` has a final flag `recording`, set when the VM is metered or its engine timed: `snapshot()` pushes
  the dispatch's record when it is set (the meter's depth only with a meter), and `isFast()` is false, so every handler
  takes the attended path; an unmetered, untimed dispatch tests the one final field. `DispatchStack.push` begins the
  dispatch on the timer and records the timer's depth; before each handler, `DispatchStack.attend` charges, lets a
  granting dispatch switch the meter's share (`switchShare`, unchanged), then makes the handler's module current and
  re-reads the share. The record's `pop` ends the dispatch on the timer, charging before a granting dispatch resumes
  the share it set aside, and re-reads after; it does nothing once a host entry restored the timer's stack, as for a
  dispatch a throwable crossed unseen.
- **Other share changes.** The event trap listener's share (5.12) is entered and left between a charge and a re-read,
  in `VmEvents.reportToListener`. The meter changes shares nowhere else during a call: an outermost entry's and a
  transaction's grant comes before the timer begins.
- **Warm-up.** A timed engine's first VM runs `RuntimeWarmUp.runTimed()` once per process (`TimedWarmUp`): an
  installation, a call, a trapping call, a script raise with a handler, host raises of an `i32` and of a reference,
  a Java callback, a snippet and a transaction, so that no class of the timing layer is first initialised deep in a
  recursion; `AdapterUnits.warmUp` builds the converters' entries of a timed engine with their timing layer.
  `WarmUpCoverageTest` runs the probe in timed mode.

**Cost.** Untimed: none. Handles, registries and the dispatch stack are chosen when built; the dispatch's test of the
final `recording` field takes the place of a test of the meter. Timed: two clock reads per outermost host entry, one per
nested entry and per handler, and the attended dispatch path; measured in milestone 9's step 5
(`CallOverhead.scriptTimed`, `Event.scriptDispatchTimed`). *(after M10)* A VM of a timed engine whose timing is off costs
what an untimed one does: `CallOverheadBenchmark.scriptTimingOff` 3.9 ns, `script` 3.8 ns (within the error), against
50.7 ns timed; its dispatches still take the attended path, the registries' flag being final. `System.nanoTime` is read on the host side only: no script
reads it, so determinism (5.14) is untouched. The timer runs no host or script code between a call and its register
reads (4.1): it acts at host entries and before handlers only.

**Tests.** `TimingTest`, with a test clock that only a host function advances: an untimed engine's refusals, each
entry-point kind, a host raise to handlers of three modules, a script raise, callbacks outside and inside a call,
calls of another module's function, nested entries, the reset, a trapping call, a dispatch a trap ends, a reload; and,
in a metered engine, steps and bytes equal to the least budget under which the same call does not trap, for a call, a
granting host raise and a script raise; a VM's timing turned off and on, counting only the calls made while it is on,
and its refusals in an untimed engine and during a call. `TimingSwitchTest`: an untimed, unmetered VM has no timer and its dispatches
keep no record; a timed VM's dispatches all keep one.

#### 5.18.4 Console

```java
vm.console("[1, 2, 3]");                        // ConsoleResult[type=List<i32>, text=[1, 2, 3]]
vm.console("combat", "hits += 1; enemies");     // the module's scope: its private names too
vm.evaluateInModule("combat", "damage(Enemy { hp: 3 })"); // typed, boxed like evaluate
// record ConsoleResult(String type, String text)
```

`console` evaluates a snippet of **any result type** and returns its static type's text, as the scope names it (`()`
for none), and the inspection text of its value (5.18.1), so a developer sees collections, structs, sum values and
`Option`s, which `evaluate` refuses with E0279. `evaluateInModule` is the typed path of a module's scope: a boxed result
and E0279, as `evaluate`. A global console line is the snippet `evaluate` would run, cached the same way (both caches,
the console result being part of the key).

**A module's scope.** The snippet sees the module's private and exported names, its imports, then the global scope, as
a function body of the module does (language 11.2). It may read and assign the module's `var` variables (a `let` is
E0216, as in the module), call its private functions, methods and operators, construct and match its types and take
its functions as values. Every other rule of a snippet holds: no declarations (E0106, E0110), no `subscribe` (E0309),
lambdas inlined or direct (E0294). It is a host entry owned by the module, entry point `console combat` (`console` for
a global line): the module's budget share in a metered VM, its timing (5.18.3), and its faults: a trap in the module's
functions counts against it as usual, and a budget trap in the line's own code against the owner, the module; another
trap in the line's own code names the frame module `<snippet>` and counts against no module (5.6). An unknown or not
installed module throws `IllegalArgumentException`. In a **disabled module** (`Vm.disableModule`) the line runs and its
variables stay readable and writable, and every call of the module's functions, methods and operators traps `module
disabled`, as every other way into its code does.

*(M10)* **Coroutines.** A module's line may start one of its coroutines (`vm.console("quests", "start
intro(\"hero\")")`), the module being its starting module (5.7), and shows the handle as `<coroutine quests.intro>`;
the coroutine runs to its first `wait` during the line, then on the VM's ticks. A global line cannot name a coroutine
function, which no global publishes, and `wait` in any console line is E0313, as in every snippet.

**Binding.** A compiled module keeps its `Source` (`CompilationResult.source()`, which `CompiledModule` and
`InstalledModule` reach). `Compiler.compileInModule` checks the module's source again against the VM's current
definitions without the module's interface and the paths it published, as a reload of it would (`ReloadScope`, 5.13.10),
since its `export global` declarations are the publications the VM holds; under the module's name, it rebuilds its
top-level scope (`ModuleScope`: the checker's `BindingContext` with the module's statements bound, nothing lowered or
emitted), then binds the snippet in it with `SnippetBinder`.
The module's bag forwards every later report to the snippet's (`DiagnosticBag.forwardTo`), so the module's own warnings
never reach the line's diagnostics. A source that no longer compiles against the definitions throws
`IllegalStateException` naming its first error. `ModuleScopeChecks` then checks what the line links against the
installation's `ModuleStateSchema`: each type of the module the layout fingerprint `schema.types` records, each function
the line calls or takes as a value the method name and descriptor the schema records for its identity, each variable
whose cells it uses the schema's mutability, layout fingerprint and cells; a difference throws `IllegalStateException`
naming the symbol, since the line links the installation by those names.

**Linkage** (5.2). The line's class is a snippet's (`script.$snippet`), emitted with the module as its *scope module*
(`ClassContext.scopeModule`). Module variables link as `ImportedVariable` of the module, private ones included, since
`installedLinks(module).cell(name)` finds any cell by name; functions used as values as `FunctionConstant`, whose slot
the installation's links make on first use; calls of the module's functions, methods and operators as
`ModuleMethod(module, methodName, descriptor)`, resolved to the `MutableCallSite` the installation's `ModuleLinks`
keeps per method (`callSite`, over a private lookup in the module class), which `sortedCallSites()` lists, so
`ModuleFaults.disable` and `enable` retarget it. A call site or slot a line creates after its module was disabled is
retargeted when the line's unit is linked (`ModuleFaults.disableNewTargets`, for each module the line links, as for
every unit: design 5.6), so enabling restores it with the others. The class names no module class: the sandbox audit
(5.4) accepts it unchanged.

**Results.** A console snippet is bound with the expected result `ExpectedResult.CONSOLE`: a value of any type is not
returned but assigned to a hidden module variable `$result` of the snippet's own unit (`BoundSnippet.consoleResult`,
the existing `ModuleVariable` linkage, new cells per installation), and `$snippet` returns nothing. A `null` alone is
E0254, as for `evaluate`; a value of type `()` or one that never completes leaves no result. After the run,
`InstalledSnippet.runInConsole` reads the cells with `InspectionText`, the module's types named as the module names
them, then empties them however the run ended (`VmRuntime.emptyCells`): a counted reference is released unless the
counts are dirty, which the next recount settles, every cell is reset, and a metered VM's size takes back the string or
frozen copy each held. So the VM keeps nothing of a shown value.

**Caching** (5.10). A module's lines are cached in the VM cache only, under a `SnippetKey` with the module, valid while
the installation they were compiled against is the module's (`InstalledSnippet.scope()`); the engine cache, which shares
snippets by publication fingerprints, does not cover private names. When an installation ends, by a reload of it or of
a module a line links, a reload's rollback, a restore's attachment or a failed installation, `VmSnippets.purgeModule`
drops every line linking it at once, so no stale line keeps its loader alive until eviction.

**Tests.** `ConsoleTest`, metered and not: private reads and writes, private calls, methods, operators and function
values, private types constructed and matched, imports and globals, results of a list, a struct, a sum value, `()` and
an `i32`, the snippet's diagnostics only (E0216, E0110, E0309, E0294, no module warning), an unknown module, traps and
their faults, the budget's owner, a disabled module and its re-enabling, no counted object nor size left afterwards
(`VmInvariants`), a cache hit, a reload purging the module's lines and its old loader collected, a reload of an import
purging the lines that link it, a restore; *(M10)* a coroutine a module's line starts, its handle, E0313.
`ModuleScopeChecksTest`: a function, variable or type bound otherwise than installed, and a source that no longer
compiles. `SandboxAuditTest`: console classes, metered and not. The suite's `console/` files (`// snippet in MODULE:
TYPE`, 6).
