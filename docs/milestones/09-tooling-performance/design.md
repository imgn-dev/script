# Milestone 9: Tooling and performance — design

**Scope** (brief, milestone 9): inspection, timing, change notifications, the compiler API for editors, the console
path, debugger confirmation, the cold-snippet measurement and its consequence, and a performance pass driven by the
benchmark. Requirements are the brief's sections "Tooling and observability", "Change notifications", the cold-snippet
bullet of "What the VM holds and how it grows", "Scopes" (time per module) and "Examples and benchmarks".

The milestone is deliberately lean: every feature is built on a structure that exists (host entries, the meter's
shares, the dispatch's attended path, the state schema, the snippet caches, the linkage kinds, the compiler front
end). **No generated code of existing features changes**; console snippets add links to a module's private members
through `invokedynamic`, and a console result is held in cells of the snippet's own unit.

## 1. Decisions in brief

| #  | Decision | Section |
|----|----------|---------|
| D1 | Inspection is one read-only snapshot, `vm.inspect()`: modules with their variables (values), functions and types (private ones included, from the state schema), global definitions, and event handlers. It never runs script code. | 2 |
| D2 | Values the host cannot hold cross only as inspection text, console text or through snippets returning host types. No new `ScriptType`; `vm.variable` keeps refusing them. | 2.4 |
| D3 | Change notifications **compare** each watched variable, or a struct field path in it, at the end of each outermost host operation. Unwatched state pays nothing: generated code is unchanged. | 3 |
| D4 | Timing is an **engine setting**, `Engine.Builder.timing(boolean)`, off by default; its code is selected when handles are built, so an untimed engine runs today's paths. | 4 |
| D5 | Time, steps and bytes go to the **module whose code was entered last**: an entry's owner, a callback's function's module, each handler's module in every dispatch (host and script raises), inclusive of what that code calls. | 4.2 |
| D6 | Steps and bytes are counted by a metered engine only; an unmetered timed engine reports them as 0. | 4.3 |
| D7 | The console is `vm.console(text)` and `vm.console(module, text)`, returning the static type and the inspection text of any result; `vm.evaluateInModule` is the typed path. A module-scope snippet re-binds the module's kept source, links private methods named by the state schema through retargetable call sites, and is cached per VM, purged when its module's installation ends. | 5 |
| D8 | The editor API is `Engine.analyze(Source, VmDefinitions)`: tokens (comments included), a generic syntax tree, diagnostics, the symbol at a position with its definition, in this source or another module's, and the completions at a position. | 6 |
| D9 | Debugger support is confirmed by an automated JDI test and documented. | 7 |
| D10 | No direct evaluator for cold snippets; measured thresholds decide, and a breach stops the last step. | 8 |
| D11 | The performance pass is four ranked fixes, one step; everything else is left alone with its reason. | 9 |

## 2. Inspection

### 2.1 API

```java
// Vm
public Inspection inspect();

public record Inspection(List<Module> modules, List<Definition> globals, List<Handler> handlers) {
    public record Module(String name, boolean enabled, long faultCount, List<Definition> definitions) {}
    public static final class Definition {     // name(), kind(), type(), exported(), Optional owner(), value()
        public Definition(String name, Kind kind, String type, boolean exported, @Nullable String owner,
                          @Nullable String value);
    }
    public record Handler(String event, String owner, String function) {}
    public enum Kind { VARIABLE, READ_ONLY_VARIABLE, CONSTANT, FUNCTION, STRUCT, ENUM, EVENT, HOST_ARRAY }
}
```

- `modules`: installed modules in installation order (5.9's order, no hash order). Each lists, from its
  installation's state schema (`ModuleStateSchema`): every module variable with its value (`VARIABLE` for `var`,
  `READ_ONLY_VARIABLE` for `let`); every named function, method and operator (`schema.functions`, whose `exported`
  flag is the definition's), the initialiser left out; every declared struct and enum (`schema.types`); and its
  exported constants (the interface, 5.8). Private constants are folded at compile time and not kept.
- `globals`: the global scope's definitions in definition order: host and engine variables and constants (with
  value), host functions, events (named `events.PATH`), host arrays (with value), and publications, whose `owner`
  names the module (`vm.definingModule`). A definition's `name` is its full path; namespaces are not entries.
- `handlers`: every active subscription of every event, in dispatch order (`EventRegistry.entries()`): the event's
  path, the owning module and the handler's function identity (`combat.on hit#1`, `combat.make.<lambda>#2`).
- `type` is the script text of the type (`List<Monster>`, `fn(i32) -> bool`), as diagnostics write it. Faults and the
  enabled flag are M8's; limits and size stay on `Vm`.

`inspect()` runs on the VM's thread, inside or outside a call, and throws `IllegalStateException` while a save,
restore or reload holds the VM exclusively (M7). It allocates its result: a debug tool, not a per-frame path.

### 2.2 Inspection text

The text of a value is the language's canonical text form (language 6.10) where the type has one, and otherwise the
value as script source would construct it:

| Value | Text |
|-------|------|
| `i32`, `f32`, `bool`, vectors, `quat` | as 6.10: `3`, `0.1`, `NaN`, `true`, `vec3(1.0, 2.0, 3.0)` |
| `string` | quoted and escaped, as a string element in 6.10: `"a\tb"` |
| struct | `Point { x: 1, y: 2 }`, fields in declaration order; a declared `toString` is **not** called |
| sum type, `Option`, `Result` | the variant as its construction: `Some(3)`, `None`, `Ok(1)`, `Shape.Circle { radius: 1.0 }` |
| array, list, map | as 6.10 (`[1, 2]`, `["a": 1]`), at most 100 elements, then `, … 900 more]`; 1,000 entries, 100,000 removed map entries skipped and 10,000 characters per text (amendments 32, 37) |
| function value | `fn combat.heal`, or `fn combat.make.<lambda>#2` (its stable identity, 5.13.6: module, enclosing functions, ordinal) |
| `Subscription` | `subscription entity.hit` or `subscription cancelled` |
| Java reference | `<Monster>`, the script name of its declared type; `null` |
| `()` | `()` |

Nesting deeper than 16 levels writes `…`. A text shows at most 1,000 entries of all its collections, skips at most
100,000 removed map entries and has at most 10,000 characters, cut between escapes and code points, a long string
quoted only up to the cut (amendments 32, 37, 38). No script code runs, so inspecting cannot trap, change state,
charge a budget or depend on anything but the value.

### 2.3 Mechanism

A new internal package `internal.inspect` holds one **value walker**, `ValueWalker`, that visits a value of a semantic
`Type` from its scalars, recursively, by field and variant name through `Layouts` (milestone 4 design 7.1), reading
scalars with the save package's `ScalarSource`, `CellScalars` and `StorageScalars` (made reachable from the new
package; no copy). It drives a `ValueVisitor` with two implementations: `InspectionText` (2.2) and `ValueCapture`
(3.3). The types come from each installation's state schema (5.13.17: "Inspection reads the state schema") and from
host definitions. The save's `SequenceWalker` walks columns in file order (FMT4), not values one by one, so only its
scalar readers are reused.

### 2.4 What the host can hold

The items deferred "until M9" (design 5.8 note (a), 02-public-api on M6, language 9.9) are settled at their minimum:
no `ScriptType` names a collection, a function type, a sum type or a struct without a record, and `vm.variable`,
`vm.function` and `vm.call` keep refusing them with `IllegalArgumentException`, whose message now points to
`console()` and `inspect()` (plan amendment 6). A host that needs a typed value asks a snippet for it
(`evaluateInModule("inventory", "items.length")`). A host-side object model of script collections would be a second
API over the storages, with copy and lifetime rules, for no requirement the brief states.

## 3. Change notifications

### 3.1 API

```java
// Vm
public Watch watch(String moduleName, String path, Runnable listener);
public Watch watch(String globalPath, Runnable listener);

public final class Watch {
    public void cancel();
    public boolean isActive();
}
```

A watch names a **variable**, optionally followed by **struct field names**: `watch("combat", "player.position.x",
...)` for a module variable (private ones included), `watch("player.hp", ...)` for a host, engine or published global
(the longest prefix that is a global variable names it, the rest are fields). Each field segment must name a field of
a struct type; a sum type, `Option`, `Result` or collection ends the path and is compared whole. A path that does not
resolve now throws `IllegalArgumentException`. The listener reads what it needs (`inspect()`, `vm.variable`, the
console).

### 3.2 Semantics

- **When.** At the end of each **outermost host operation**: an outermost host entry (exported function, snippet,
  `evaluate`, console, raise, callback), a transaction (after its commit or rollback), a host write outside a call
  (`GlobalVariable.set`, `setInt`, `setFloat`, `setBoolean`, and `defineVariable` of an existing path), and the end
  of `install`, `load`, `loadAll`, `reload`, `installReload` and `restore` as a whole: the initialisers those run are
  host entries, but delivery is suppressed until the batch ends, after publication, then happens once.
  Inside a call (nesting > 0), nothing is delivered; a host write during a call is seen at the call's end.
- **What.** A watch fires when its value at that moment differs from its value at the previous comparison (or at its
  creation). Equality is **sameness**: bit patterns for `f32` (`NaN` equals itself, `-0.0` differs from `0.0`),
  `equals` for strings, identity for Java objects, function values and subscriptions, element by element for
  collections, tag first then field by field for structs and sum types. A value changed and changed back within one
  call is not a change. A variable that a reload removes, or gives a type in which the path no longer resolves, fires
  once; the watch follows its variable by name across reloads (cells may change, 5.13.17), stays registered while it
  is absent, and fires again when it returns.
- **Order.** Listeners run in watch creation order, after the call has returned or trapped, and after the timing
  layer charged the call (4.3).
- **Re-entrance.** While listeners run, the VM is **delivering**: VM operations a listener starts (calls, `evaluate`,
  host writes) run normally but do not deliver. Their changes are compared at the next outermost operation after the
  delivery, never during it, so a listener that writes a watched value cannot loop.
- **Exceptions.** A listener's exception propagates from the host operation that delivered it; the watches not yet
  delivered stay pending for the next delivery. When the call itself trapped, the trap propagates and a listener's
  exception is added to it as suppressed.
- **Not watched:** host arrays (the host's own data), subscriptions, definitions. Watches are not saved: a restore
  into a new VM starts with none.

### 3.3 Mechanism

`internal.runtime.Watches`, held by `HostEntryState` in a field that is `null` until the first watch, with a
`delivering` flag; `HostEntryState` counts the open batches, next to the nesting. Each watch keeps its target (module
or global path, field path), its cells resolved and cached with the installation they belong to (re-resolved when it
changes), a **capture** of the last compared value and a `pending` flag. `ValueCapture` (2.3) flattens the value at
the path into a reusable `long[]` of primitive bits and an `Object[]` of references, compared without allocating when
nothing changed. Collections are deferred to a work list, each storage numbered by identity and flattened once per
comparison, so a comparison costs the storages the value reaches, each once, with no recursion as deep as the data
(amendment 31); a capture of another type is cleared first (amendment 34). The capture keeps room for its last
value, not its largest (amendment 36). A comparison **stores the new capture at once** and sets `pending` if it
differed, so a capture never outlives one comparison: a removed variable clears it, and a reload re-captures even
while a notification is pending; no capture keeps an old installation's loader reachable through a function value.

**Layering.** The delivery is the outermost layer of a host entry: `HostEntryState.exit(Throwable)`, which runs in the
entry's `tryFinally` cleanup after the target and after the timing layer (4.3) and receives the trap if any, ends with
`deliverIfWatched`, which returns at once unless watches exist, the nesting is zero, no batch is open, the VM is not
held exclusively and no failed restore, reload or rollback made it unusable, and while delivering. Batch operations
open a batch (`HostEntryState.beginBatch()`, try-with-resources) around their initialisers and publication; closing
it delivers once.

**Cost.** Unwatched: no change to generated code or to any cell write; one load and null test of a field of an object
the exit already touches, once per outermost host operation. Watched: one capture of each watched value per outermost
operation, proportional to the storages it reaches, each counted once. Verified in step 5: `CallOverhead.script`,
`Snippet.cachedHandle` and `Event.scriptDispatch` without watches within the noise of milestone 8, and new rows for
ten unchanged watched `i32`s and an unchanged watched list.

**Plan of record replaced.** Design 5.2 planned a switchable call site per cell write. It was dropped: an
`invokedynamic` on every write of every variable (inlining budget, code size) for a feature only debug UIs use; it
would still miss element writes into collections, which are column stores; and comparison handles transaction
rollbacks, which leave nothing to notify, for free.

## 4. Timing

### 4.1 API

```java
// Engine.Builder
public Builder timing(boolean enabled);          // off by default

// Vm
public List<Timing> moduleTimings();
public List<Timing> entryPointTimings();
public void resetTimings();

public record Timing(String name, long calls, long nanoseconds, long steps, long allocatedBytes) {}
```

`moduleTimings()` lists every module charged, in installation order; `entryPointTimings()` every entry point in
first-use order. The three methods throw `IllegalStateException` in an untimed engine. Values accumulate from the
VM's creation or the last `resetTimings()`; a host wanting per-frame figures subtracts two snapshots.

**Entry points** are outermost host entries only, named from a fixed vocabulary: `function combat.update`
(`vm.function`, `vm.call`), `initializer combat`, `event entity.hit` (a host raise), `callback combat.onHit` (a Java
call of a function value, by its function's identity), `snippet` (every global-scope snippet together; per-text
entries would grow without bound), `console combat`, `console` (global scope), `transaction`.

### 4.2 Attribution

**Rule: the module whose code was entered last is charged**, inclusive of what that code calls (other modules,
function values of other modules, host functions, Java code). The current module changes, and is restored when the
inner part ends, at:

- every host entry with an owner, at any nesting: an exported function, an initialiser, a console snippet (its
  module), and a callback, whose module is read at run time from the function value's slot (`slot().moduleIndex()`):
  M8 grants a callback's budget to no module (`HostEntry.wrap` without owner in `AdapterUnits.entryOf`), so timing
  derives the module itself;
- every handler of every dispatch, host and script raises alike: the handler's module (its function's, or the
  owner's when the slot is retired, M8's `keyOf`).

A global-scope snippet, a transaction and a raise have no module of their own: until a handler or an entry with an
owner runs, time goes to no module and appears in the entry point only. Steps and bytes follow the same switches:
at each switch the timer charges the module it leaves with the steps and bytes left that decreased since its last
switch, then re-reads them after any share change (4.3). So a slow handler of a mod, raised by another module's
script, is charged to the mod, while M8's budget rules are unchanged (a script raise's handlers still spend the
raiser's share, ED5).

Exclusive time per module (callee time charged to callees) would need a wrapper on every cross-module call site and
function-value call, which 5.5 keeps unwrapped for inlining and the return-register rule (4.1); rejected (13).

### 4.3 Mechanism

`internal.runtime.Timer`, one per VM of a timed engine, held by its `DispatchStack` (`null` otherwise; the engine holds
the flag): accumulators by module name (a dense id per name, so a reload or a reinstallation keeps a module's
figures; a save carries none) and by entry point, a small stack of current modules, a `LongSupplier` clock
(`System::nanoTime`; tests install their own through `RuntimeHooks.clock`), and, in a metered VM, the meter.

- **Host entries.** `HostEntry.wrap` takes an `EntryPoint` (its name and owner); `wrapCallback` reads the module and
  the name from the function value. In a timed VM it composes a timing layer **inside** today's entry: after the entry's `enter` (so
  after a metered grant has reset the share), before its `exit` (so before watch delivery). The layer pushes the
  module, reads the clock, and charges on the way out, normally or not (`tryFinally`). The untimed VM gets exactly
  today's handle.
- **Raises.** `wrapRaise` takes the event's path and composes the same timing layer; the dispatch record the timer
  needs comes from `snapshot()` (next item), so no timed raise entry is needed. A transaction enters and exits the
  timer in `VmRuntime`, after its grant.
- **Dispatches.** `EventRegistry.snapshot()` pushes a dispatch record when the VM is metered **or** timed: its test of
  `meter != null` becomes a test of one final field `recording`, set at construction, so an untimed unmetered
  dispatch does the same work as today. `DispatchStack.push` takes the meter's depth only when there is a meter.
  `EventRegistry.isFast()` is false in a timed VM, so handlers take the attended path; `DispatchStack.attend` calls the
  timer's switch for every recorded dispatch: it charges, lets a granting dispatch run M8's `switchShare` unchanged,
  then switches the module and re-reads steps and bytes. The dispatch's end restores the timer's module, bracketed
  the same way around the share it resumes, as is the trap listener's share (`VmEvents.reportToListener`).
- **Warm-up.** A timed engine's `RuntimeWarmUp` probes run the timed entry, the timed raise and the switch once, so no
  class is first initialised deep in a recursion (`WarmUpCoverageTest`, timed mode).

**Cost.** Untimed: none; handles and registries are chosen when built, and the dispatch's one test of a final field
replaces today's. Timed: two clock reads per host entry with an owner, one per module switch in a dispatch, measured
in step 5 (`CallOverhead.scriptTimed`, `Event.scriptDispatchTimed`); tens of nanoseconds per entry, "cheap enough to
leave on in development builds" next to frame budgets of milliseconds. `System.nanoTime` is host-side only: no script
reads it, so determinism (5.14) is untouched.

## 5. The console: snippets in a module's scope

### 5.1 API and semantics

```java
// Vm
public ConsoleResult console(String text);                          // global scope
public ConsoleResult console(String moduleName, String text);       // the module's scope
public @Nullable Object evaluateInModule(String moduleName, String text);

public record ConsoleResult(String type, String text) {}
```

`console` evaluates a snippet of any result type and returns its static type's text (`()` for none) and the
inspection text of its value (2.2), so a developer sees collections, structs and sum values, which `evaluate` refuses
with E0279. `evaluateInModule` is the typed path, like `evaluate` (boxed result, E0279 for types the host cannot
hold).

In a module's scope, the snippet sees the module's private and exported names, its imports, then the global scope,
as a function body of the module would (language 11.1). It may read and assign the module's `var` variables
(assigning a `let` is E0216, as in the module), call its private functions and methods, construct and match its
types, and use its functions as values. Every rule of a global-scope snippet holds otherwise: no declarations of
functions or types (E0110), no `subscribe` (E0309), lambdas inlined or direct (E0294), the same limits (a host entry
owned by the module: budget and time go to it, and the faults of its functions and of budget traps; a trap in the
line's own code counts against no module, amendment 35). An unknown or not installed module throws
`IllegalArgumentException`. **A disabled module** follows `Vm.disableModule`'s Javadoc: snippets in its scope run and
its variables stay readable and writable, and every call of its functions, methods and operators traps `module
disabled`, from a console snippet too.

### 5.2 Mechanism

- **Binding.** The compilation result keeps the module's `Source` (`CompilationResult.source()`, amendment 15). A
  module-scope compile re-runs the front end on the installed module's source against the VM's current definitions to
  rebuild its top-level scope (no lowering or emission of the module), then binds the snippet in that scope
  (`SnippetBinder` with a module scope). The re-bound symbols are checked against the installation's
  `ModuleStateSchema`: each function the snippet uses must have the method name and descriptor the schema records for
  its identity (`NamedFunction.method`), each type the layout fingerprint of `schema.types`, each variable the schema's
  type; a difference throws `IllegalStateException` naming the symbol. The module's own warnings are filtered out; the
  snippet's diagnostics are its own: the module's bag forwards every report made after the module was checked to the
  snippet's (amendment 16). A module source that no longer compiles throws `IllegalStateException` too.
- **Linkage.** Module variables link through `ImportedVariable(module, name, type)`, whose resolution already finds a
  cell by name in the module's links, private ones included (`installedLinks(module).cell(name)`); writes are allowed
  for `var`. Named functions used as values link through `FunctionConstant`. Calls of the module's functions, methods
  and operators link through a new kind, `ModuleMethod(module, methodName, descriptor)`, resolved to a
  `MutableCallSite` kept in the installation's `ModuleLinks` (one per method, created on first use) over the method
  found with `MethodHandles.privateLookupIn` on the module class, as `FunctionConstants` does. `ModuleFaults.disable`
  retargets these call sites with the others (`ModuleLinks.sortedCallSites()`) and `enable` restores them; a reload
  does not adopt them, since the snippets using them are purged. The snippet's bytes name no module class, so
  `SandboxAudit` passes unchanged and nothing joins the allowlist (5.4).
- **Console results.** A console snippet compiles with a console expected result: its value is assigned to a hidden
  module variable `$result` of the snippet's own unit (the existing `ModuleVariable` linkage, new cells per
  installation), and `$snippet` returns nothing. After the call the runtime renders the cells with `InspectionText`,
  then empties them (`VmRuntime.emptyCells`, amendment 18), so no counted object stays held and a metered VM's size is
  unchanged.
- **Caching.** Module-scope snippets are cached in the VM cache only, under a key extended with the module, valid
  while that installation is current; they never enter the engine cache, whose sharing by publication fingerprints
  does not cover private members. When a module's installation ends (reload, restore, failed installation) its
  entries are **purged at once**, so no stale snippet keeps the old loader alive until eviction. Global console
  snippets use both caches like any snippet, the console result being part of the key.
- **Compile cost.** Re-binding a module costs about its front end's compile time (milliseconds); console use is
  interactive, and the VM cache makes repeated lines a lookup.

## 6. Compiler API for editors

### 6.1 API

```java
// Engine (any thread, like compile)
public SourceAnalysis analyze(Source source, VmDefinitions definitions);

public final class SourceAnalysis {
    public Source source();
    public List<SourceToken> tokens();
    public SyntaxNode syntaxTree();
    public List<Diagnostic> diagnostics();
    public Optional<SymbolInfo> symbolAt(int line, int column);
    public List<SymbolInfo> completionsAt(int line, int column);
}

public record SourceToken(Kind kind, SourceLocation location) {
    public enum Kind { KEYWORD, IDENTIFIER, NUMBER, STRING, OPERATOR, PUNCTUATION, COMMENT, BAD }
}

public record SyntaxNode(String kind, SourceLocation location, List<SyntaxNode> children) {}

public final class SymbolInfo {      // final class: Optional stays a return type (plan amendment 21)
    public String name();
    public Kind kind();
    public String type();
    public SourceLocation reference();
    public Optional<SourceLocation> definition();
    public Optional<String> module();
    public enum Kind { LOCAL, PARAMETER, MODULE_VARIABLE, GLOBAL_VARIABLE, CONSTANT, FUNCTION, HOST_FUNCTION,
                       STRUCT, ENUM, VARIANT, FIELD, METHOD, MODULE, EVENT, JAVA_CLASS, JAVA_MEMBER, HOST_ARRAY,
                       NAMESPACE, BUILTIN }
}
```

- **Tokens** in source order, comments included; whitespace is the gaps. String interpolations are split into their
  string parts and the tokens of their expressions.
- **Syntax tree**: one generic node per syntax record, `kind` the record's simple name (`FunctionDeclaration`,
  `BinaryExpression`, `MatchExpression`), its exact span (3.2 keeps it), children in source order. Built by one
  reflective walk over the sealed record AST in the library's own module (components that are syntax nodes or lists of
  them), so the AST stays internal and new syntax (M10) appears without new code. This is library code, never script
  code: the sandbox is unaffected.
- **Diagnostics**: exactly those `compile` reports for the source (errors and warnings, all phases), in source order,
  without throwing; nothing is installed and no class is defined.
- **`symbolAt(line, column)`** (1-based, UTF-16 columns, as `SourceLocation`): the symbol whose name covers the
  position, as a use or a declaration; `type` the script text of its type. `definition` is the declaration's location:
  in this source, or in another module's source for an import or a publication, since each module interface now
  records the location of each exported declaration (kept out of the exports and of the interface fingerprint, so
  moving a declaration changes no fingerprint); `module` names that module. Engine, host and language definitions
  have no definition location. Empty when the position is not on a name or the name did not resolve.
- **`completionsAt(line, column)`**: after `receiver.`, the members of the receiver (a value's fields, methods and
  built-in members, a sum type's variants, a module's exports, a namespace's definitions, a Java class's static
  members, a predeclared type's or namespace's constants and functions); elsewhere, the names visible there (locals
  declared before it around it, innermost first, then the module's declarations and imports, the global top-level
  definitions and namespaces, and the predeclared names). Each completion's `reference` is the name being written,
  which the completion replaces. `NAMESPACE` and `BUILTIN` name the global namespaces and what the language
  predeclares (`print`, `math`, `i32`, `Some`, a `string`'s `length`), which both lists need.

### 6.2 Mechanism

`analyze` runs the ordinary `Compiler` path with a `SymbolRecorder` in its `BindingContext` (null in `compile`, so
compilation pays one null test per name resolution) and with the lexer keeping comment spans (a list it fills only
when asked). The binder reports each resolved name (`Scope` lookups, `MemberResolver`, `TypeResolver`,
`GlobalPathResolver`, imports, pattern and field names), each declaration with its span, and the receiver of each
member access; the recorder keeps the names sorted by offset for `symbolAt`, and `Completions` lists what a position
offers from the declarations, the receivers and the syntax tree's scopes. A language server is out of scope (brief);
the API is what one would wrap.

## 7. Debugger confirmation

Script classes are ordinary classes (design 5.3: not hidden, so their frames show), with `SourceFile` (the source's
name), `LineNumberTable` and `LocalVariableTable` (M1; a struct local is one variable per scalar, `p$x`, `p$y`).
Confirmed by an **automated JDI test**, `DebuggerTest`:

- The debugger side is a single-file program, `script/src/test/debugger/DebuggerProbe.java`, run by the test with the
  JDK's source launcher (`java DebuggerProbe.java ...`): the launcher's unnamed module resolves `jdk.jdi` by default,
  so neither the POM nor the test setup needs `--add-modules`. The probe launches a debuggee JVM through JDI's
  `CommandLineLaunch` connector, running a test fixture `DebugTarget` (loads two modules, calls a function, runs a
  snippet) on the test's class and module paths.
- The probe requests the preparation of `script.*` classes, sets a breakpoint by line in `script.combat`, and prints,
  for the test to assert: the stop's source name, line and method; the visible variables and values (an `i32`, an
  `f32`, a string, a struct's scalars); a step over; a step into a cross-module call, landing in the other module's
  frame with step filters on `java.*`, `jdk.*`, `sun.*` and `be.imgn.script.*` (amendment 19; call sites'
  `java.lang.invoke` frames are hidden frames); the stack, whose script frames carry source names and lines; and a
  breakpoint in a snippet class (`script.$snippet`).
- Plus Java tests of the attributes where not already covered (snippet classes, lambdas, handlers).

What is confirmed goes into a new section of design 5.3, "Debugging": `jdb` (`stop at script.combat:12`), an IDE
(step into the host's `vm.function` call, or a class-and-line breakpoint; source display needs the file under a source
root at `script/<source name>`), and the limits (VM cells are not locals; a breakpoint stops the game thread).

## 8. Cold snippets: the decision

Recorded numbers (5.10): a new condition costs about 80 µs (M2) to 107 to 131 µs (M7) to compile, define and run once
in a warm VM, about 1 ms for the first in a fresh JVM; afterwards a cached handle costs 5.3 ns and `vm.evaluate` of a
cached text 28.8 ns. A dialogue line showing ten new conditions spends about 1.3 ms once, under a tenth of a 60 Hz
frame, and nothing on later visits; a host can compile the conditions with `engine.compileSnippet` on a background
thread when it loads the dialogue (M2), leaving only the installation on the VM's thread.

**Decision: no direct evaluator.** It would be a second execution engine whose semantics must equal the compiled
path's, over the whole suite, for a cost below a frame and avoidable off-thread. Step 5 measures, single-shot, with
the rows the decision rests on: a cold snippet in a warm VM (`coldInWarmVm`, exists), the first snippet in a fresh
JVM, where the JIT has optimised nothing (`coldInFreshJvm`, exists, run over fresh forks), and the on-thread cost of a
snippet compiled off-thread, in a warm VM and in a fresh fork (`coldInstallOnly`, `coldInstallOnlyFreshJvm`, new). **Thresholds:** install-only ≤ 100 µs warm, cold in a warm VM ≤ 500 µs, first snippet in a fresh JVM ≤ 5 ms.
A breach stops step 5 and becomes a plan amendment for the owner: either an evaluator step, or a revised decision
with the numbers.

**Measured (step 5, [benchmarks](benchmarks.md)):** install-only 76 µs warm (median 64), cold in a warm VM 113 µs
(median 98), the first snippet of a fresh JVM 1.15 ms (median 1.05), its installation alone 0.75 ms. No limit is
breached; the decision stands.

## 9. Performance pass

From the recorded misses (milestones 4 to 8), ranked by gain over code and risk; each fix is measured and kept only if
it helps.

| Rank | Fix | Evidence | Expected | Code |
|------|-----|----------|----------|------|
| P1 | `sort()` of an `i32` array or list sorts the column in place with `Arrays.sort(int[], 0, length)`: equal `i32`s are indistinguishable, so stability is unobservable | `sortInts` 1.94 against ≤ 1.10 (M6); metered scratch allocation 80 KB (M8) | ratio ≈ 1.0 | ~20 lines |
| P2 | `removeWhere`'s compaction copies kept entries in primitive columns and swaps only in reference columns, which hold the counted objects R8 keeps until release | `removeWhere` 3.41 against ≤ 1.25 (M6); time in `swapEntries` | ratio ≤ 2.0 | ~40 lines |
| P3 | `HostEntryState` folds `failure` and `exclusive` into one `refusal` field read once per entry; `VmRandom` and the other handles test the same field | cached handle +0.65 ns, host entry +0.19 ns (M7) | back to 4.65 ns and 3.56 ns | ~30 lines |
| P4 | `vm.evaluate(text)` looks up untyped snippets by text in a map of their own, so a cached evaluation allocates no `SnippetKey` | `cachedEvaluate` 24 B/op, +2 to 3 ns since M6 | 0 B/op | ~30 lines |

P1 and allocation: the JDK's `Arrays.sort(int[])` may allocate a merge buffer for input made of a few long sorted runs
(its run-merging path). A metered sort therefore keeps charging the scratch the merge sort charged (four bytes per
element), conservatively; the unmetered allocation is documented in design 4.2 as possible for run-structured input
and none for other input (`sortInts`' random data: 0 B/op).

**Outcome (step 5, [benchmarks](benchmarks.md)).** P1 kept: `sortInts` 0.99 of Java, and a metered sort allocates
no order array (80,037 to 2 B/op); `sortDescending()` of `i32` sorts the same way and reverses (plan amendment 26).
P2 reverted: no gain (64.4 against 64.7 µs), so `removeWhere` keeps its swaps and its miss (3.51 of Java; amendment
25). P3 kept: the cached handle 5.28 to 4.95 ns, the host entry unchanged within the noise. P4 kept, with the untyped
snippets keyed by their text in the VM cache's one map rather than in a map of their own (amendment 27):
`cachedEvaluate` 28.5 to 26.2 ns, 24 to 0 B/op.

**Left alone, and why:**

- **Calls through function values are not inlined** (`Lambda.scoped` 6.53, `callMonomorphic` 11.3, 5.5): an inline
  cache on the slot at each value-call site is new emitter and linkage machinery that must handle slot retirement,
  reloads and relinking deep in a recursion (5.5's warm-up guarantees). The largest gain, but not a small, safe fix;
  lambdas passed to built-ins are already inlined.
- **Generated adapter classes for `vm.function`** (5.5): about 3 ns per host call, a few calls per frame.
- **Code-only reload** (5.13.17): 1.9 ms per reload, imperceptible at editing pace; keeping objects means retargeting
  function slots in place, where M7's blockers were.
- **Save and restore** (2.37 and 8.73 against 2.0 and 3.0): 0.4 and 1.3 ms, outside frames; redesigns of M7 6.3, 4.3.
- **`smallLoops`, `addStructs`, `swapRemove`** (M5): the pin entry per pinned loop is required by design 3.2; the
  others need per-shape generated code for runtime operations.
- **`CopyOnWrite`** (M5): the gap is the host entry of a single-call benchmark.
- **`ModuleVariable`** (M4, documented exception): a cell class per variable would multiply classes per module.
- **Metered costs** (M8: dispatch 9 to 14 ns per handler, list operations, `Lambda.create`, `Match.strings`) and the
  unmetered dispatch's per-handler index store: design decisions or not investigated; an investigation is open-ended.

## 10. Items deferred to M9 by earlier milestones

| Where | Item | Settled |
|-------|------|---------|
| 5.8, M8 15, language 11.3 and 15 | time per module and entry point | 4 |
| M8 15 | budget consumed; an unmetered engine has no counter | 4.2, D6: metered engines only; a counter of its own would add code to unmetered generated code |
| 5.8 | wrapping VM-owned handles at module boundaries | not needed: switches at entries and handlers (4.2) |
| 5.2 | watched values through a switchable call site | replaced by comparison (3.3) |
| 5.8 (a), 02, language 9.9 | host variables of other types; collections seen by the host | 2.4 |
| 5.10, language 11.2 | snippets in a module's scope | 5 |
| 5.10, brief | cold-snippet evaluator | 8 |
| 5.13.17 | inspection reads the state schema; watches by path; module snippets invalidated by reload | 2.3, 3.2, 5.2 |
| 5.13.17 | code-only reload path | 9, left alone |
| 5.5 | adapter classes for `vm.function`; function-value inlining | 9, left alone |
| 3.2 | the syntax tree exposed with exact spans | 6 |
| 04-data-layout 4.1 | timing or breakpoints running code after a compound return | no M9 code runs between a call and its register reads: the timer acts at host entries and dispatch handlers only |
| M8 15 | inspection lists faults and the enabled flag | 2.1 |

## 11. Interactions

**Earlier milestones.** Host entries (M2, M5, M8) gain an optional inner timing layer, chosen when built, and a null
test at exit (watches). Dispatch (M8) records dispatches in timed VMs too, and `switchShare` is split. The snippet
caches (M2, M6) gain a module scope, a console result and untyped snippets keyed by their text (amendment 27).
`CompiledModule` keeps its source; module exports record their declaration's location outside the fingerprint.
`ModuleLinks` gains the console's call sites, which `ModuleFaults` retargets. The save package's scalar readers are
shared with inspection. Saves, the format, golden files and the allowlist are unchanged; nothing here is saved.

**Milestone 10 (coroutines).** A resume from the host is a host entry with an owner (the coroutine's module): timed,
entry point `coroutine combat`, and followed by delivery. Inspection will list suspended coroutines (M10 adds a
`Kind`). The editor API's generic tree shows new syntax with no change; `symbolAt` and completion need the binder's
new name sites recorded. Console snippets cannot suspend (M10 gives the error). The state-machine transformation moves
locals that live across a suspension into VM state: M10 should keep their `LocalVariableTable` entries where they are
reloaded.

## 12. Documentation and tests

**Design:** new chapters `05-18-tooling.md` (inspection, watches, timing, console) and `03-08-editor-api.md`, with
index entries; updates to 02, 05-02 (watched values, the new linkage kind), 05-03 (Debugging), 05-05, 05-08
(attribution, note (a)), 05-10 (module scope, console results, cold decision, untyped map), 05-13 (5.13.17), 06.
**Language:** 11.2 (module-scope snippets, the console), 11.3 and 15 (time per module), 9.9. **Script tests** use
three new directives (plan): `// snippet in MODULE: TYPE`, `// setup: watch PATH [in MODULE]`, which prints `changed
PATH` when delivered, and `// inspect: NAME`, which prints a variable's inspection text. Timing, the editor API and
the debugger are covered by Java tests.

## 13. Alternatives considered

- **Exclusive per-module time** by wrapping cross-module call sites and function slots: a wrapper on hot call paths.
  Rejected.
- **Time following M8's budget shares only**: hides a mod's slow handler behind the module that raised the event, and
  charges callbacks to no module. Rejected for 4.2's rule.
- **Timing as a VM switch** (`vm.setTiming`): a flag test on every entry even when off. Rejected, as for metering.
- **Timing only in metered engines**: every timed figure would include metering's overhead (geometric mean 1.2).
- **A sampling profiler** reading a "current module" field from another thread: breaks thread confinement.
- **Notifying setters** (plan of record) and **per-storage version counters**: see 3.3; counters would miss element
  writes, which are plain column stores.
- **Re-delivering in a loop until stable** after listeners: unbounded with a listener that writes. Rejected for the
  deferral of 3.2.
- **A host object model for collections**: 2.4.
- **Keeping the binder's module scope** in `CompiledModule`: every installation would hold its bound trees.
- **`ConstantCallSite`s for console calls**: could not follow `disableModule`. Rejected for `MutableCallSite`s.
- **Exporting the AST records** for the editor API: freezes compiler internals as public API.
- **A visitor per syntax record**: about a hundred methods to keep in step with the AST.
- **A manual debugger procedure only**: the JDI test runs in CI.
- **A direct evaluator for cold snippets**: 8.

## 14. Known limits

- Time is inclusive of callees; a library module's time shows in its callers unless the host enters it directly or
  its handlers run.
- Inspection and console texts never call `toString`; collections show 100 elements, nesting 16 levels, a text
  1,000 entries, 100,000 removed map entries skipped and 10,000 characters.
- A watch reports a value rebuilt with equal elements but other sharing of its storages as changed; `Vm.watch` says
  so (amendment 39).
- A watch path goes through struct fields only: a field inside a sum variant, an element of a collection or a key of
  a map is watched through the whole value that holds it.
- A watch compares a whole value at its path; watching a large collection costs a walk of it per outermost operation.
- Changes made by listeners are delivered at the next outermost operation, not right after the delivery.
- Steps and bytes per module need a metered engine.
- Debugging shows scalarised struct locals as `name$field` variables, and module state only through the VM.
- Completion after `receiver.` needs a name after the `.`: an editor analyses the text with a placeholder name there.
  The completions are not filtered by what is written; the editor filters them.
