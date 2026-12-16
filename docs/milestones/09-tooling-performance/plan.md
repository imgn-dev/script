# Milestone 9: Tooling and performance — plan

Five steps, each a whole feature with its tests, documentation and diagnostics, for one agent each, run one at a time
in the worktree `.claude/worktrees/milestone-9` (branch `milestone-9`). Section numbers refer to this milestone's
`design.md`. Benchmarks run once, in step 5.

**For every step.** Java 25, Class-File API only, no third-party runtime dependency; NullAway, Error Prone and
Checkstyle as the parent configures them, with no suppression and no override; doc comments as `///` Markdown; new
public types in `be.imgn.script` with Javadoc, everything else in `internal.*`; descriptive names. Tests first for a
bug. A deviation from this plan is an amendment at the end of this file, never silent. Narrow builds while working
(`./mvnw -o -q -Pfast compile`, `./mvnw -o -q -pl script test -Dtest=...`); before the commit, `./mvnw -B clean verify`
and `./mvnw -B -Pfast compile javadoc:javadoc`. One commit per step. Generated code of existing features must not
change: `ClassDigests` (the suite's digests of generated classes) stays green for every existing file without
regenerating its committed digests; new script files add classes only as its rules for new files allow.

Steps 1 and 2 both touch `HostEntryState` and `HostEntry`; step 2 places its timing layer inside the entry, before
step 1's delivery in `exit()` (design 3.3, 4.3).

---

## Step 1 — Inspection and change notifications (design 2, 3)

The largest step; the two features share one value walker.

**Code.**
- `internal.inspect` (new package): `ValueWalker` (visits a value of a semantic `Type` from its scalars by field and
  variant name through `Layouts`, optionally from a struct field path), `ValueVisitor`, `InspectionText` (the texts of
  2.2, caps of 100 elements and 16 levels), `ValueCapture` (reusable `long[]` and `Object[]` buffers; compares and
  stores in one pass, no allocation when unchanged), `InspectionBuilder` (modules from each installation's
  `ModuleStateSchema`: variables, `functions` without the initialiser, `types`; globals; handlers from
  `EventRegistry.entries()`).
- `internal.save`: make `ScalarSource`, `CellScalars`, `StorageScalars` (and what they need) reachable from
  `internal.inspect`; no behaviour change.
- `internal.runtime`: `Watches` (registry; target resolution by module or longest global prefix, then struct fields;
  cells cached per installation; `pending` flags; the `delivering` flag and the batch suppression counter of 3.2);
  a field in `HostEntryState` (`null` until the first watch) and `deliverIfWatched()` at the end of `exit()` and on the
  trap path in `HostEntry`'s cleanup, adding a listener's exception to the trap as suppressed. Delivery after
  `Transaction`, after `GlobalVariable.set`, `setInt`, `setFloat` and `setBoolean` and `defineVariable` outside a call,
  after `install` and `load`; suppression around the initialisers of `loadAll`, `ReloadInstaller` and
  `StateRestorer`, with one delivery at their end. A comparison clears the capture when the target is absent and
  re-captures after a reload even while pending.
- Public: `Inspection` (nested `Module`, `Definition`, `Handler`, `Kind`), `Watch`; `Vm.inspect()`,
  `Vm.watch(String, String, Runnable)`, `Vm.watch(String, Runnable)`. The `IllegalArgumentException` messages of
  `vm.variable`, `vm.function` and `vm.call` for types the host cannot hold point to `inspect()` and the console (2.4).

**Java tests.** `InspectionTest`: every definition kind and every row of 2.2 (each scalar type, `NaN`, `-0.0`, escapes,
nested structs, each sum form, `Option`, `Result`, list, map, array, the element and depth caps, named and lambda
function values, live and cancelled subscriptions, Java objects, `null`, host arrays); private functions and types
with their `exported` flag; handlers in dispatch order; module order, publications' owners, faults and the enabled
flag; the refusal during a save; no script code runs (a printing `toString` is not called). `WatchTest`: fires once
per changed outermost call; not for a change undone in the same call; not inside a call; after a trapping call (trap
thrown, listener's exception suppressed); after a rolled-back (silent) and a committed transaction; each of the four
setters outside and inside a call; element writes in a watched list; field paths (`player.position.x` fires on `x`,
not on `y`; a path through a sum value compares it whole; an unresolvable path); `f32` sameness; a reload that keeps,
changes and removes the variable; `loadAll` of three modules whose initialisers write a watched global delivers once
at the end; a listener that calls the VM and writes (no nested delivery, delivered at the next outermost call, no
loop); listener exceptions leaving the rest pending; cancel during delivery; an old installation's loader collectable
after a reload while a watch on a function-valued variable is pending (as `ReloadUnloadingTest` checks loaders).
`NoAllocationTest`: an unchanged watched `i32` and an unchanged watched `List<f32>` allocate nothing at delivery.

**Script tests.** Directives `// inspect: NAME` (prints `NAME: TYPE = TEXT` after the section) and `// setup: watch
NAME` (prints `changed NAME` when delivered) in `StandardTestHost` and `SetupDirectiveParser`, documented in
`script/src/test/scripts/README.md`. New directories `inspection/` (one file per text form) and `watches/` (changes in
functions, handlers and snippets; field paths; unchanged values; a trap; a transaction rollback; a reload).

**Docs.** New `docs/design/05-18-tooling.md` (Inspection, Change notifications) and its index entry; 02-public-api,
05-02 (watched values), 05-08 (note (a)), 05-13 (5.13.17), 06 (directives); language 9.9.

**Risks.** The walker must follow layouts by name for every compound form (pools of sum types, collections in struct
fields): reuse the save's readers. Delivery inside the `tryFinally` cleanup must not swallow or replace a trap. The
suppression must cover every path that runs initialisers in a batch, including failures and rollbacks.

---

## Step 2 — Timing and budget consumed (design 4)

**Code.**
- `Engine.Builder.timing(boolean)`, kept in the engine's settings; each VM of a timed engine gets an
  `internal.runtime.Timer` (accumulators by module index and entry-point index, a stack of current modules, a
  `LongSupplier` clock, the meter if any).
- `HostEntry.wrap` takes an entry-point index and an owner (a module index, none, or "from the function value" for
  `AdapterUnits.entryOf`); in a timed VM it composes the timing layer inside today's entry (after `enter`, before
  `exit`). `wrapRaise` selects `ENTER`, `ENTER_RAISE` or a new `enterRaiseTimed` at wrap time. Wrap sites pass their
  entry point: `Vm.function`, `Vm.call`, snippet slots and `evaluate`, `runInitializer`, raise handles, the Java
  adapter converter, `Transaction`.
- Dispatch: `EventRegistry` gets a final `recording` flag (meter or timer present) replacing the `meter != null` test
  in `snapshot()`; `DispatchStack.push` takes the meter's depth only with a meter; `isFast()` is false in a timed VM;
  `attend` calls the timer's switch in every recorded dispatch; `switchShare` is split into its meter part and the
  timer switch, which reads steps and bytes left before the meter part and re-baselines after it; the dispatch's end
  restores the timer's module, using the meter's existing `stepsLeft()` and `bytesLeft()`.
- Public: `Timing`; `Vm.moduleTimings()`, `entryPointTimings()`, `resetTimings()`.
- `RuntimeWarmUp`: timed probes for the timed entry, the timed raise and the switch.

**Java tests.** `TimingTest`, with a test clock: an untimed engine's methods throw; each entry-point kind of 4.1; a
host raise to handlers of three modules charges each module and the event; a **script raise** from module A to a
handler of module B charges B for the handler and A for the rest; a callback is charged to its function's module and
named by its identity; a cross-module call is charged to the caller; nested entries with an owner switch and restore;
calls counted; reset; a trapping call still charged; steps and bytes in a metered engine equal the meter's consumption
for a known loop and handler (deterministic), with a granting host raise (shares reset between modules) and a script
raise; 0 unmetered. `WarmUpCoverageTest` in timed mode. A test that an untimed, unmetered VM builds today's entry and
raise handles and keeps `isFast()` true (`MeteringSwitchTest` style), so the untimed path is unchanged.

**Script tests.** None: time is not deterministic.

**Docs.** 05-18 (Timing); 05-08 (attribution implemented; the boundary-wrapping plan replaced); 02; language 11.3 and
15 (time per module).

**Risks.** Splitting `switchShare` must leave metered dispatch exactly as M8 built it (the M8 dispatch tests and the
limit sweep are the check). Abandoned entries (traps, stack overflow) and dispatches ended by a trap must restore the
timer's module stack.

---

## Step 3 — Console path and debugger confirmation (design 5, 7)

**Code, console.**
- `CompiledModule` keeps its `Source`; `InstalledModule` reaches it.
- Compiler: a module-scope snippet compile: front end of the module's source against the VM's current definitions,
  `SnippetBinder` in its top-level scope, lowering and emission of the snippet only; module-own symbols emitted as
  `ImportedVariable`, `FunctionConstant` and the new `LinkageRequest.ModuleMethod(module, methodName, descriptor)`;
  the checks of re-bound symbols against `ModuleStateSchema` (method name and descriptor per function identity, type
  layout fingerprints, variable types); the module's own warnings filtered out. A console expected result: the value
  assigned to a hidden `$result` module variable of the snippet's unit, `$snippet` returning `void`.
- Runtime: `ModuleLinks` creates a `MutableCallSite` per `ModuleMethod` on first use (`privateLookupIn` on the module
  class) and lists it in `sortedCallSites()`, so `ModuleFaults.disable` and `enable` retarget it. Console results:
  render the `$result` cells with `InspectionText`, then `releaseCells`. `VmSnippets` / `VmSnippetCache`: key with
  the module scope and the console result; module-scope entries valid while their installation is current, never in
  `EngineSnippetCache`, purged when the installation ends (reload, restore, failed installation).
- Public: `ConsoleResult`; `Vm.console(String)`, `Vm.console(String, String)`, `Vm.evaluateInModule(String, String)`;
  budget, faults and time go to the module, entry points `console <module>` and `console`.

**Code, debugger.** `script/src/test/debugger/DebuggerProbe.java` (single-file program for the source launcher), the
fixture `DebugTarget` (a `main` in test sources), `DebuggerTest` (command from `java.home`, `java.class.path` and
`jdk.module.path`; the probe run with a timeout; its output lines asserted, design 7).

**Java tests.** `ConsoleTest`: private variable read and write; private function, method and operator calls; module
types constructed and matched; imports and globals visible; E0216, E0110, E0309, E0294 in module scope; no module
warning in the snippet's diagnostics; unknown module; a **disabled module**: console snippet runs, reads and writes,
and its calls of the module's functions trap `module disabled`, then run again after `enableModule`; limits apply
(budget trap owner is the module); console results of a list, a struct, a sum value, `()` and an `i32`, and no counted
object held after the call (`VmInvariants`); cache hit on a second call; a reload of the module purges its entries
(new code seen) and **the old loader is collectable** (as `SnippetUnloadingTest`), a reload of another module does
not purge; a restore; a schema mismatch reported. `SandboxAuditTest` covers console snippet classes. `DebuggerTest`.
`LocalVariableTableTest` gains snippet classes, lambdas and handlers if not covered.

**Script tests.** Directive `// snippet in MODULE: TYPE`, documented in the suite README; directory `console/`
(private reads, writes, calls, types, diagnostics E0216 and E0110 in module scope, a trap, a disabled module).

**Docs.** 05-18 (Console); 05-10 (module scope, console results); 05-03 (Debugging); 05-02 (the new linkage kind);
06 (the JDI test); language 11.2; `Vm.disableModule`'s Javadoc checked against the behaviour.

**Risks.** Re-binding must match the installation (the schema checks report it otherwise). `privateLookupIn` from the
runtime's module to `ScriptClassLoader` classes on both module and class paths. The JDI test depends on process
launching in CI: no fixed port, under ten seconds, the probe's output in the failure message.

---

## Step 4 — Compiler API for editors (design 6)

**Code.**
- Lexer: an option to record comment spans (off for `compile`).
- `internal.semantics`: `SymbolRecorder` in `BindingContext` (`null` for `compile`), called at each name resolution
  and declaration (`Scope`, `MemberResolver`, `TypeResolver`, `GlobalPathResolver`, `ModuleImports`, patterns and
  field names, Java members).
- `internal.vm`: each `ModuleExport` records its declaration's `SourceLocation`, outside the interface fingerprint.
- `internal.compiler`: an analysis entry running the ordinary compile with the recorder, without throwing;
  `internal.syntax`: `SyntaxTrees`, the reflective walk from the sealed AST records to `SyntaxNode`s; the mapping from
  internal `TokenKind` / `TokenCategory` to `SourceToken.Kind`.
- Public: `Engine.analyze(Source, VmDefinitions)`, `SourceAnalysis`, `SourceToken`, `SyntaxNode`, `SymbolInfo`.

**Java tests.** `SourceAnalysisTest`: tokens of every kind including comments and interpolations, contiguous with the
gaps; the tree's kinds and spans for a module with every declaration form, children within their parents;
diagnostics equal to `compile`'s for erroneous sources (several errors, no exception); `symbolAt` on locals,
parameters, module variables, functions, types, fields, variants, methods, operators' functions, an import (definition
in the other module's source), a published name (module named, definition located), a host function (no
definition), a declared Java class and member, a declaration itself, whitespace (empty), an unresolved name (empty);
analysis on a background thread against a snapshot; no class defined. `InterfaceFingerprintTest`: moving an exported
declaration changes no fingerprint. A coverage test walking every AST record class (sealed permits) through
`SyntaxTrees`.

**Script tests.** None (the API has no script form).

**Docs.** New `docs/design/03-08-editor-api.md` and its index entry; 03-01 (comment spans; the tree exposed); 03-03
(the recorder); 05-08 (export locations); 02.

**Risks.** A missed name site gives an empty `symbolAt`, not an error; the test list is the check. The reflective walk
must not descend into non-syntax components (strings, enums, `SourceSpan`).

---

## Step 5 — Performance pass and benchmarks (design 8, 9)

**Code.** The four fixes of design 9, in rank order, each measured before the next; one that does not measure better
is reverted and recorded.
- P1: `sort()` of `Array<i32>` and `List<i32>` without a key sorts the column with `Arrays.sort`; the metered path
  keeps the merge sort's scratch charge (design 9).
- P2: `ColumnStorage.removeMarked` (and its metered twin) copies kept entries in primitive columns, swaps in
  reference columns.
- P3: `HostEntryState` and the handles' checks read one `refusal` field.
- P4: `VmSnippets.evaluate` looks up untyped snippets in a text-keyed map.

**Benchmarks** (`script-benchmarks`), one run with the method of milestone 8 step 10 (`-f 2 -wi 3 -i 5 -w 1s -r 1s
-prof gc`; milestone 8's jars beside this step's, in one session). New rows: `CallOverhead.scriptTimed`,
`Event.scriptDispatchTimed`, `Watch.unchangedTen`, `Watch.unchangedList` (1,000 `f32`), `Snippet.coldInstallOnly`
and `Snippet.coldInstallOnlyFreshJvm` (single-shot; the fresh-JVM rows over 20 fresh forks). Then every row against
milestone 8. Thresholds:
- untimed, unwatched rows: geometric mean ≤ 1.02 against milestone 8, no row above 1.05 by the noise rule;
- `CallOverhead.scriptTimed` ≤ milestone 8's row plus 60 ns; `Watch.unchangedTen` ≤ `CallOverhead.script` plus
  100 ns, 0 B/op;
- `sortInts` ≤ 1.10 of Java, 0 B/op unmetered; `removeWhere` ≤ 2.0 of Java (its milestone 6 threshold of 1.25 stays
  recorded as missed if missed); `Snippet.cachedHandle` ≤ 4.9 ns; `cachedEvaluate` 0 B/op;
- cold snippets (design 8): install-only ≤ 100 µs warm, cold in a warm VM ≤ 500 µs, first in a fresh JVM ≤ 5 ms.
  **A breach of a cold-snippet threshold stops the step**: record the numbers and add an amendment for the owner (an
  evaluator step, or a revised decision with the numbers) before anything else.

**Java tests.** P1: results equal the merge sort's on random, sorted, reversed, run-structured and duplicate-heavy
`i32` data, in arrays and lists, metered and unmetered; a borrowed collection traps as before. P2: `removeWhere` with
counted elements (lists of lists, function values) still releases each exactly once (`VmInvariants`), on primitive-only
and mixed shapes, metered size accounting unchanged. P3 and P4: existing refusal and snippet tests, plus `evaluate` of
one text with and without a stated type.

**Script tests.** `collections/` files for `sort()` of `i32` with duplicates and negatives, and `removeWhere` over
structs mixing primitive and collection fields, if not already present.

**Docs.** `docs/milestones/09-tooling-performance/benchmarks.md` (method, rows, thresholds, misses with causes);
05-10 (cold-snippet decision with the numbers; the untyped map); 05-05 (adapters and inlining decided); 05-13
(5.13.15, 5.13.17); 04-data-layout 4.2 (sort of an `i32` column and its possible allocation; compaction).

**Risks.** P2 touches release accounting (R8) and the metered VM-size twins: the metered twin must account exactly as
before. Benchmark noise: follow milestone 8's noise rule and rerun only the rows above a threshold, once.

---

## Amendments

1. *(step 1)* `InspectionBuilder` lives in `internal.runtime`, not `internal.inspect`: it reads the package-private
   installations, event registries and fault counters. `internal.inspect` also holds `FieldPath`, the resolution of a
   watch's struct fields, and `StorageScalars` gained a reusable form (`readFrom`, `clear`) so the walker allocates no
   reader per collection.
2. *(step 1)* A function value, and a handler's function, are named by their identity's own text: the module, the
   enclosing functions outermost first, and a lambda's or handler's ordinal (`fn combat.make.<lambda>#2`,
   `combat.on hit#1`), not `lambda at combat:12`; an identity carries no line. Events are listed among the globals as
   `events.PATH`. Design 2.1 and 2.2 updated.
3. *(step 1)* `Inspection.Definition` is a final class with nullable fields and `Optional` getters, not a record with
   `Optional` components: `Optional` stays a return type only. Design 2.1 updated.
4. *(step 1)* A Java reference is written with the script name of its declared type (`<Entity>` for a `Hero` held as
   `Entity`), which the schema knows, not of the object's class. Design 2.2 updated.
5. *(step 1)* The batch counter lives in `HostEntryState`, next to the nesting it is tested with, not in `Watches`; a
   delivery also waits while the VM is held exclusively, and a VM made unusable by a failed restore, reload or rollback
   delivers nothing. Every `install` and `load` is a batch too, so its delivery comes after the module is published
   rather than at the end of its initialiser's entry. Design 3.2 and 3.3 updated.
6. *(step 1)* The refusals of `vm.variable`, `vm.function` and `vm.call` point to `Vm.inspect()` and to a snippet: the
   console is step 3's, which may extend the messages. Design 2.4 updated.
7. *(step 1)* The suite's watch directive is `// setup: watch PATH [in MODULE]`, since a module's private variable needs
   its module. The suite installs module sections one by one, so `loadAll`'s single delivery is checked by `WatchTest`
   only.
8. *(step 2)* The timing flag lives in `Engine` and is passed to `VmRuntime`, not in `EngineState`, whose
   constructor is at Checkstyle's parameter limit; the `Timer` hangs off the VM's `DispatchStack`, which every place
   that switches a share already reaches. Design 4.3 updated.
9. *(step 2)* No `enterRaiseTimed`: a raise gets the general timing layer, and its dispatch record comes from
   `snapshot()` testing `recording`. M8's `switchShare` is not split: `attend` charges before it and re-reads after.
   Design 4.3 updated.
10. *(step 2)* Entry points are `EntryPoint` records (name and owner) passed to `HostEntry.wrap`, whose two-argument
    form means `snippet`; ids are interned when the entry is wrapped. A callback is named `callback ` plus its
    function's inspection name. Design 4.3 updated.
11. *(step 2)* Modules are timed by name, through a dense id per name, so a reload or a reinstallation keeps a
    module's figures; a save carries none, so a restored VM reports only what it consumed. Design 4.3 updated.
12. *(step 2)* The test clock is installed through `RuntimeHooks.clock`, not passed in by tests. Design 4.3 updated.
13. *(step 2)* The trap listener's share (`VmEvents.reportToListener`) is bracketed by a charge and a re-read too, and
    a transaction is timed in `VmRuntime.transaction` with Java `try`/`finally`, as it is not a host entry. Design 4.3
    updated.
14. *(step 2)* `AdapterUnits.warmUp` takes the engine's timing flag, so a timed engine's converters warm up with their
    timing layer; the timed warm-up raises an event of a reference too, whose boxed raise builds a layer of its own.
15. *(step 3)* The module's `Source` is kept in `CompilationResult.source()`, which `CompiledModule` and
    `InstalledModule` reach, rather than in a field of `CompiledModule`: the runtime installs compilation results.
16. *(step 3)* Module variables of a console line link as `ImportedVariable` through the class context's *scope
    module* (`ClassContext.scopeModule`), and the module scope is rebuilt by `ModuleScope` (the checker's
    `BindingContext` after `Checker.check`), whose `DiagnosticBag` forwards every later report to the snippet's
    (`forwardTo`): the module's warnings stay out without filtering by position. A source that no longer compiles
    against the VM's definitions throws `IllegalStateException` too. Design 5.2 updated.
17. *(step 3)* A call site or function slot a console line creates in a disabled module is retargeted when the line's
    unit is defined (`ModuleFaults.disableNewTargets`, for every module the line links), since `disable` retargeted
    only what existed; enabling restores it with the rest. Every unit does the same once linked (`defineAndLink`):
    a module installed, or an importer reloaded, while a module it imports is disabled makes new call sites and
    slots in that module's links too, which trap until it is enabled.
18. *(step 3)* Console results are emptied by `VmRuntime.emptyCells`, not `releaseCells`: the hidden result's cells
    are no installation's, a `string` cell is reset too, and a metered VM gives back the bytes storing the value added
    (design VS2), so the VM's size is unchanged after a line. A console line's own trap counts against no module, as a
    global snippet's; a budget trap counts against the owner, the module. Design 5.2 updated.
19. *(step 3)* A snippet's trailing value gets a line number of its own (`ControlFlowEmitter.emitSnippetBody`): the
    debugger check found no line for it, so a breakpoint on it never stopped. Thirteen committed digests of suite
    snippet classes whose value is on its own line were removed and written again. The debugger's step filters add
    `be.imgn.script.*` to `java.*`, `jdk.*` and `sun.*`, so that a step never stops in the engine's code that links
    call sites. Design 7 updated.
20. *(step 4)* The declaration locations live in `ModuleInterface` (the source's name, and a map from export name, or
    `Type.member` for the fields, variants, methods and operator functions of exported types, to the location of the
    declaration's name), not in each `ModuleExport`: a publication's signature compares its export, so a location in
    the export would make a moved publication a changed definition. An imported constant keeps its exporter
    (`ConstantSymbol.importedFrom`) so that its definition can be found. Design 6.1 updated.
21. *(step 4)* `SymbolInfo` is a final class with nullable fields behind `Optional` getters, not a record with
    `Optional` components, as amendment 3 did for `Inspection.Definition`. Design 6.1 updated.
22. *(step 4)* Checking the API against completion found nothing to list a receiver's members or the names visible
    at a position, so `SourceAnalysis.completionsAt(line, column)` is added: the binders also record each member
    access's receiver and, through `BindingContext.declare`, each declaration with whether it is the module's, and
    `Completions` lists from them and from the tree's scopes. `SymbolInfo.Kind` gains `NAMESPACE` and `BUILTIN`, for
    global namespaces and what the language predeclares (`print`, `math.sqrt`, a `string`'s `length`), which `symbolAt`
    now reports too; a type that depends on use is written with the placeholders `T`, `E` and `K`. A source ending at
    `x.` has no member access, so an editor completes it with a placeholder name after the `.`. Design D8, 6.1, 6.2
    and 14 updated.
23. *(step 4)* `SourceAnalysis.diagnostics()` lists the diagnostics in source order (`DiagnosticOrder`), as
    `CompilationException` and `CompiledModule.warnings()` give them, rather than in the order the phases reported
    them. Design 6.1 updated.
24. *(step 4)* `InterfaceFingerprintTest` checks that an importer compiled against a module installs where the
    module's declarations moved and that an analysis finds them at their new place, which covers "moving an exported
    declaration changes no fingerprint" through the installation check itself.
25. *(step 5)* P2 is reverted: copying kept entries in primitive columns measured no gain on `removeWhere`
    (`RemoveWhere.scriptInlined` 64.37 ± 0.85 µs on milestone 8, 64.73 ± 0.99 µs with the copy), so the compaction
    keeps `Columns.swapEntries`, and `removeWhere` stays at 3.51 of Java, its thresholds (2.0, and 1.25 from milestone
    6) recorded as missed. The step's tests of removal (every column kept, each removed object released once, metered
    size) stay, as they cover the swap code too. Design 9 and 4.2 updated.
26. *(step 5)* P1 covers `sortDescending()` of `i32` too: it sorts ascending with `Arrays.sort` and reverses in place.
    A metered sort charges the steps and the work the merge sort charges, as well as its scratch, and allocates no
    order array (80,037 to 2 B/op). Design 9 and 4.2 updated.
27. *(step 5)* P4 keys an untyped global snippet by its text in the VM cache's one access-ordered map, other snippets
    by their `SnippetKey`, rather than in a map of their own: one capacity and one least-recently-used order cover
    both, as before. Design 9 and 5.10 updated.
28. *(step 5)* Rows added beyond the step's list, for the claims and the tools design 8 measures:
    `Watch.noneWatched` and `Watch.unchangedOne` (the cost of no watch and of one), and `Tooling.inspect`,
    `Tooling.consoleLine` and `Tooling.analyze` on the realistic world. The timed rows (`CallOverhead.scriptTimed`,
    `Event.scriptDispatchTimed`) use JMH states of their own, so that the untimed rows build no timed VM.
29. *(step 5)* Thresholds missed in the campaign ([benchmarks](benchmarks.md)): `Watch.unchangedTen` at 201.2 ns
    against `CallOverhead.script` plus 100 ns (about 20 ns per watched `i32`; 0 B/op met); `CopyOnWrite.script`
    (1.39) and `Transaction.emptyWithoutHostArray` (1.15) above 1.05 by the noise rule after their rerun, slowed by
    steps 1 to 4 (as slow on step 4's commit), not by this step, and located afterwards (amendment 30);
    `removeWhere` (amendment 25). The cold snippets meet design 8's limits (76 µs, 113 µs, 1.15 ms), so no evaluator
    is needed.
30. *(step 5, after review)* Each milestone 9 commit was measured on the two slower rows ([benchmarks](benchmarks.md)).
    Both moved at step 1. `Transaction.emptyWithoutHostArray` was found and fixed: the end of a batch operation, a
    lambda behind the `Batch` interface, closed by the transaction's `try` with resources, made C2 compile the
    commit loop slower; `HostEntryState.Batch` is now a final class, with the same delivery and suppression
    (1.764 to 1.536 µs, 1.004 of milestone 8), and `WatchTest` checks a listener's exception after a commit and
    delivery after a rollback. `CopyOnWrite.script` was located, not fixed. Milestone 8 measures 13.5, 20.4 or 23.4 ns
    depending on the fork; milestone 9 measures 18.5 ns in every fork. The frame's bytecode and its compiled callees
    are unchanged, and the same compiled code runs at 13.5 ns in one JVM until only the JMH loop is recompiled. The
    difference is how the JIT lays out the code; finding which layout effect needs `perf`, which this container lacks.
31. *(implementation review round 1, B1)* A watched value's collections are compared through a work list, not
    recursion: the walker defers each collection to the visitor (`ValueVisitor.defersCollection`, and
    `visitsEntry` in place of `maxEntries`), and `ValueCapture` numbers each storage by identity in the order met and
    flattens it once per comparison (`ValueWalker.walkCollection`). Storages carry no version, so none is skipped.
    A comparison costs the storages the value reaches, each once, without recursion as deep as the data; a value
    rebuilt with equal elements but other sharing reports a change. `WatchedGraphTest` checks a chain of 200,000
    lists, 40 levels each holding the level below twice, and five levels of 100 lists sharing one storage, on both
    engines. Design 3.3 and 14 updated.
32. *(implementation review round 1, S2)* An inspection text has two totals besides the 100 entries per collection
    and 16 levels: 1,000 entries of all its collections (`InspectionText.MAX_TOTAL_ENTRIES`), past which each open
    collection shows no more entries and says how many it leaves out, and 10,000 characters (`MAX_CHARACTERS`), past
    which the text is cut and ends with `…`. The console shows the same text. Design 2.2 and 14 updated.
33. *(implementation review round 1, S3)* A console line whose result follows code that never completes
    (`while true {} 1`) links no cell of its hidden result; `InstalledSnippet` takes that as a result no code writes
    rather than failing before the line runs, so the line traps as `evaluate` does.
34. *(implementation review round 1, M4)* A watch's target keeps the deep layout fingerprint of the watched value's
    type, and a comparison against a target of another fingerprint clears the capture first, so a reload that changes
    the type fires even where the bits match (`1` to `true`, `0` to `0.0`). Design 3.3 updated.
35. *(implementation review round 1, M5)* Amendment 18's rule stands: a trap in a console line's own code counts
    against no module, a budget trap against the module, a trap in the module's functions against it. Design 5.1,
    language 11.2 and `Vm.console`'s Javadoc said that every fault counted; they are corrected.
36. *(implementation review round 2, S1)* A watch's capture keeps room for the value of its last comparison, not for
    the largest it ever compared: `ValueCapture.StorageNumbers.clear` empties only the buckets of the storages the
    comparison numbered, and the identity table, the storage arrays and the bit and reference buffers shrink to twice
    what a comparison used when it used under a quarter of them, so a value that keeps its size never reallocates.
    `WatchCaptureTest` checks the capacity after a value of 100,000 lists shrinks to `[[1]]`, and that an unchanged
    value keeps it (`ValueCapture.capacity()`, read through `Watches.captureCapacities()`). The reviewer's probe:
    about 1,470 µs to 2 µs per call.
37. *(implementation review round 2, S2)* The walker asks for a map's next entry before it skips the removed entries
    in front of it, and asks the visitor for each removed entry it skips (`ValueVisitor.skipsRemovedEntry`).
    `InspectionText` skips at most 100,000 of them per text (`MAX_REMOVED_SKIPPED`), past which each map leaves its
    other entries out; the capture skips all of them, since it compares the whole value. `ValueWalkerTest` counts the
    removed entries skipped, and `InspectionTextTest` checks the total on a list of 1,000 references to one map. The
    reviewer's probe: 1,055 ms to about 1 ms.
38. *(implementation review round 2, M3, M4)* A string's text is quoted only up to the room left
    (`TextForms.appendQuoted`), stopping before an escape or a surrogate pair that does not fit whole, and the other
    parts of a text are cut before a surrogate pair's second half. A string of 33.5 million characters costs about
    47 µs, the same as one of 20,000.
39. *(implementation review round 2, M5)* No code change: the Javadoc of both `Vm.watch` methods says that a value
    rebuilt with equal contents but other sharing of its storages may notify (design 14).
