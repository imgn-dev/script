## 6. Testing *(M0, grows every milestone)*

- **Script test suite** in `script/src/test/scripts/`, one directory per language area, run by `ScriptSuiteTest`, a
  JUnit `@TestFactory` that walks the tree and returns one `DynamicContainer` per directory and one `DynamicTest` per
  `.script` file, with the file's URI as its test source. Expectations are written in comments; the syntax is documented
  in `script/src/test/scripts/README.md`. Every test compiles with a standard test engine, verifies every generated
  class with `ClassFile.verify`, audits it against the sandbox allowlist and the engine's `JavaClasses` (5.4), runs it,
  and compares output, diagnostics and traps with the expectations. The standard test host (`StandardTestHost`) creates
  its engine and VM through the public API, and performs a file's setup directives (global definitions, fixture host
  functions, the generator's seed) through it; it compiles each module or snippet section through the internal compiler
  entry, with the file's name and lines, and installs it into the VM's own `VmRuntime`, bypassing the snippet caches.
  *(M3)* Every engine declares the fixture classes: one standard engine is built once per run and shared, and a file
  with `class` directives (declaration options, exception mappings) gets an engine of its own. `ScriptSuiteCoverageTest`
  guards the suite: it fails if a diagnostic code has no script test or is missing from `docs/DIAGNOSTICS.md`, or if a
  kind of trap has no script test. *(M4)* Every generated class is also checked by `RegisterDiscipline` before it is
  installed: each call of a compound-returning callee (a method of the class that writes registers, or a support method
  that does) is followed by its result's store and then the reads of all its registers, with only local loads and
  stores, constants, `checkcast` and other reads in between; no register read occurs elsewhere; and after a register
  write only local loads, constants and other writes come before the return (4.1). Struct directives (`// setup: struct
  RECORD [as NAME]`, `// setup: record RECORD as STRUCT`) give a file an engine declaring or mapping a fixture record
  its own way; `// snippet: RECORD` expects a record from a snippet, and `// setup: variable` accepts a record value for
  a struct global.
- **Fixture classes (M3)** live in the test package `be.imgn.script.testsuite.fixtures` (heroes, counters, overloads,
  nullness, exceptions and the escape routes of `java/sandbox/`). Surefire opens and exports to the unnamed modules only
  the test packages whose tests it runs, and `declareClass` requires that export (5.3), so the package holds a test of
  its own, `FixtureClassesTest`, which keeps the POM free of module flags; a single-test run of the suite must include
  it (`-Dtest='ScriptSuiteTest,FixtureClassesTest'`). Public non-final fixture fields carry the test-only `ScriptField`
  annotation (1.2). *(M4)* Every engine also declares the fixture records as structs (`Position` and `AltPosition`
  mapped to `vec3`, `Position` first and so primary, `Rotation` mapped to `quat`, `Stats`, `Placement`, `Strict`, `Pin`,
  and `Faulty`, whose accessor throws), and the fixture classes include sealed hierarchies for type
  patterns.
- **Java tests** for each compiler stage, the public API, the sandbox audit (hand-built escaping class files), class
  unloading (modules and snippets), background compilation (modules compiled on several threads give the same bytes),
  the snippet caches, and the module setup: `IsolatedLayerTest` defines `be.imgn.script` in a fresh module layer,
  because Surefire's own flags (`--add-reads be.imgn.script=ALL-UNNAMED`, opened test packages) would hide a missing
  read edge or export, and checks there that a host interface or a declared class in a package its module does not
  export is rejected, and that a script runs against a class of a generated module that exports its package. M3 adds
  tests of the class model (`JavaClassModelTest`, `NullnessTest`, `ForbiddenTypesTest`, `DeclaredClassesTest`, with
  classes from other loaders for the name collisions), of assignability and overload resolution as pure functions, of
  the restricted stack-map hierarchy against the JVM's verifier, and of the bytecode of Java calls, handlers and `if
  let`, of the size estimates against real classes, and of the warm-up's coverage of Java calls. M4 adds tests of the
  layouts (`LayoutTest`), of usefulness, decision trees and class cells as pure functions (`UsefulnessTest`,
  `DecisionTreeTest`, `ClassCellsTest`), of the lowering's invariants (`LoweringInvariantTest`, and `SpillingTest`,
  whose `StackDepthWalker` checks that every needy node runs on an empty operand stack, 3.4), of the bytecode of `match`
  and `Result` code (`MatchBytecodeTest`, `ResultBytecodeTest`), of the runtime support (`ReturnRegistersTest`,
  `NumbersTest`, and `VectorMathTest`, which pins the bits of the vector operations, 5.14), of record crossings and
  struct globals through the public API (`RecordMappingTest`, `GlobalStructVariableTest`), and of the compiler's limits
  (`CompilerLimitsTest`). `NoAllocationTest` checks allocation in two ways: the bytecode of struct, sum type, `Option`,
  `Result`, `match` and vector code contains no allocating instruction and no allocating call, and `AllocationProbe`,
  run in a child JVM with and without escape analysis on the build's classes alone, measures warmed-up code with
  `ThreadMXBean.getThreadAllocatedBytes`: 100,000 calls of a function using every kind of value allocate less than 1
  KiB, and 100,000 records passed to Java allocate what Java building them does, within 1 KiB. `WarmUpCoverageTest`
  checks each warm-up path against its `// warm-up:` markers and runs the warm-up in a child JVM without JSpecify (5.6).
  M7 adds the runtime properties scripts cannot express: serialization golden files and hostile inputs (below).
- *(M5)* **Collections.** The runner checks the VM after every host call of every file, traps included, with
  `VmInvariants` (test code): it recounts from the roots with `VmCounts` (4.3) and checks that each reachable mortal
  storage's `holders` equals the counted references found, that each immortal one has `Integer.MAX_VALUE` and each
  empty storage the length 0, that `pins` is 0 but for host arrays' permanent pin, `lends` is 0, the pin stack is
  empty, and no storage is reachable from itself; a failure names the file and the storage's path from a root. A file
  whose ordinary trap left the counts dirty fails too (`VmInvariants.countsDirty`): only an `Error` or `call depth
  exceeded` may. After such a call, `holders` is checked never to be below its recount, and the next host call
  recounts. *(M8)* In a metered VM with exact counts, it also checks that the VM size the meter accounted equals
  the size the walk finds (5.7), which the suite's metered run (`LimitSweepTest`) checks after every file and every
  injected trap, `VmSizeOracleTest` after every call through each place that stores data. The fixture host function
  `invariants.check()`, which programs call between statements, runs the same checks mid-call: `holders` at least the
  recount from the roots (counted locals are invisible to it), `pins` and `lends` equal to what the pin stack holds.
  Every engine `TestEngines` builds compiles with the **borrow checker** (3.4; `ApiAccess.Factory.enableBorrowChecks`),
  so the whole suite runs checked: a borrowed reference whose storage changed or was released before its last use, or an
  owned one no longer held, throws an `AssertionError` naming both lines. Production engines compile without it, and
  their code contains none of its calls. A `// setup: hostarray NAME: TYPE = [(v1, v2, ...), ...]` directive declares a
  host array on the file's own engine (after its structs) and binds it before the section that follows to new arrays
  holding the listed elements, each a parenthesised list of its scalars in column order (bare values for a scalar
  element type); the fixture record `Particle(Position position, Position velocity, boolean alive)` and the fixture
  functions `hostArrays.setLength(i32)`, `hostArrays.rebind()` and `hostArrays.setX(i32, f32)` act on every host array
  the file binds (`BoundHostArrays`), the first two reporting the host's `IllegalStateException` as a `java exception`
  trap under a pin or a loan.
- *(M5)* **Java tests of collections.** `RuntimeHooks`, a main-code class off the allowlist whose static field is `null`
  in production (one null test per hook point), holds per-thread test hooks: copy counts, injected `Error`s, and
  test-only maxima for a list's length and a map's size, so that concurrent test classes never affect each other.
  `ColumnStorageTest` and `MapStorageTest` cover growth, shifting and neutral values after every removal, detaches,
  immortal storages, iterative release of a chain a million levels deep, the maximum length and map size, tombstones,
  compaction and index rebuilds, hashes and key equality per scalar kind, and host storages; `PinStackTest` entries and
  exits per loop form and protection, counting against lending, idempotent exits and nested host entries; `VmCountsTest`
  and `VmInvariantsTest` the recount and the oracle; `OwnershipTest` the ownership nodes of every construct and exact
  counts after each host call and mid-call in programs of every construct, `return` from inside an argument, traps in
  nested frames and host entries, and the sections that run after a trap in a `for var` or a loan (the suite allows
  nothing after `expect trap`); `BorrowChecksTest` the checker catching what E0289 would reject, compiled with
  `CompilerSettings.aliasWriteCheck` off, through nested aliases and `match` guards included; `AliasWriteCoverageTest`,
  for every construct of an operation, a read in an operand and an alias write in a later part, rejected by E0289 or
  safe without it, and with E0289 off caught by the checker wherever it would be unsafe; `CountErrorTest` an injected
  `Error` at each call and allocation of every runtime sequence, leaving storages consistent, counts never too low and
  marked dirty, then recounted; `CleanupHandlerTest` the shape of the cleanup handler (3.5); `CopyCountTest` which
  frames copy (a module-variable list read, passed, iterated and changed every frame never is); `CollectionBytecodeTest`
  the loop shape of 3.5 and protections only where an operand has an effect; `TextFormsTest` quoting and escapes;
  `CollectionFormsTest` which types have `==` and a text form; `HostArrayTest` the public API of 5.17. M4's tests extend
  to collections: `NoAllocationTest` (bytecode of every collection operation but text forms, whose helper allocates only
  its `String[]`, and 100,000 calls of collection code, a `for var` over a host array included, allocating 0 bytes),
  `SandboxAuditTest` (provenance, the rejected array instructions and the overflow handler of a comparison, 5.4),
  `ModuleSizeCheckTest` (the weights of 3.5: for each kind of collection code, the estimate of N and 2N repetitions
  against the real code, at least it and at most 1.5 times it, and for every function of the script suite at least its
  real code) and `CompilerLimitsTest` (each kind at the limit), `RegisterDisciplineTest` (no release or unwinding
  between a register write and its reads), `LocalVariableTableTest` and `ScriptStacksTest` (helper frames left out).
- *(M6)* **Modules, function values and events in the suite.** `// module: name` lines split a file into module
  sections, installed one by one in file order, or as one batch with `loadAll` under `// setup: load together`; `//
  expect install trap: DESCRIPTION` expects the installation of its module section to trap at its line, after which
  the file goes on with the next section, so that state after a failed installation is testable (`VmInvariants` runs
  after it); `// setup: permit replacement PATH by MODULE` calls `vm.permitReplacement`; `// setup: event traps
  continue` and `stop` set a listener of event handler traps that prints each and returns, or rethrows it. Every test
  engine declares the events `entityHit(Creature, i32)`, `tick(f32)`, `named(string)` and `moved(Position)`, the
  host functional interfaces of `be.imgn.script.CallbackFixtures` (`IntCheck`, `Callback`, `PositionVisitor`,
  `PositionShift`, `Producer`), the JDK's `LongUnaryOperator` and `Predicate`, and the fixture classes `Creature` (a
  class whose field holds a callback) and `Callbacks`, whose instances, defined with `// setup: object`, store a
  callback per file rather than in a static field, since test classes run concurrently. The arena (5.2) of an engine
  compiled with the borrow checker, every test engine's, takes a fresh object per push and poisons it at its pop, and
  `VmInvariants` checks that no root reaches a scoped value and that the arena matches the pin stack; code compiled
  with the checker also records the versions of the storages a lambda's value captures at its creation and checks them
  at each read of a counted capture (`BorrowChecks.recordCaptures`, `checkCapture`), so a capture that changed under
  its value fails at once.
- *(M6)* **Java tests of function values, modules and events.** Five systematic tables, each generated over every
  combination and run with `VmInvariants`, the borrow checker and class verification: `FunctionHolderCoverageTest`
  (function scalars in every holder × every replacement form), `CalleeCoverageTest` (a call through a value read from
  each kind of place × each effect that can replace it during the call: a later argument, the callee's body, a callback
  from Java, a handler of a nested raise), `CaptureCoverageTest` (each capture source × each later change × the
  lambda's form), `FunctionMemberCoverageTest` (the actions a function can take × the receiver's form × inlined or
  not, for `removeWhere`, `sortBy`, `sortByDescending` and each search) and `ScopedValueCoverageTest` (a scoped value ×
  each site that retains it, and every file of `functions/scoped/`, run with the checker on and off, the outputs
  compared, so that real arena reuse is tested too). Tables 1 and 2 also run each row with a **mortal value injected
  from Java** (a slot whose layout counts a captured list, stored into a module variable's cell through a test hook), so
  a missing retain, release or protection shows as a wrong count even where scripts would only make immortal values.
  `FunctionValueRandomTest` stores, calls, subscribes, cancels and releases lambdas capturing nested collections in
  random steps and checks the recount after each. `FunctionIdentityTest` pins identities and the golden fingerprint;
  `FunctionValueTest` and `FunctionValueBytecodeTest` the runtime class and the call's bytecode; `JavaCallbacksTest`
  proxies, their cache, freezing (shared data frozen once), failed installations and the proxy that outlives an evicted
  snippet; `ModulesTest`, `ModuleBatchesTest`, `InterfaceFingerprintTest`, `GlobalPublishingTest` and `EventsTest` the
  public API of 5.8 and 5.12; `ParameterSlotLimitsTest` every parameter-slot limit (section 2) from the host and from
  callbacks generated with the Class-File API. `NoAllocationTest` adds inlined, direct and scoped lambdas, calls through
  values, `removeWhere`, `sortBy` and the searches at steady capacity, a cross-module call and a host raise to ten
  handlers: no allocating instruction or call in their bytecode, and less than 1 KiB for 100,000 calls of each, while a
  stored capturing lambda allocates what Java allocates for as many values of its layout; `SandboxAuditTest` the rules
  of 5.4 for function values, adapter units and the event bridge unit; `WarmUpCoverageTest` a first call through a
  value, a first raise, a first conversion and a first proxy call, each deep in a recursion. `ModuleSizeCheckTest`
  weighs the boundary code of modules and events (cross-module calls and values, imported variables, path calls and
  values, raises, subscriptions) at N and 2N repetitions, within 1.5 times the real code; conversions of functions to
  Java interfaces it only checks for coverage, since their estimate is 1.6 to 2.7 times the real code: the generic
  weight of a Java call (`JAVA_CALL_ALLOWANCE`), which covers the largest call and its handler, is about twice a small
  call's real code.
- *(M7)* **Saves, restores and reloads** (5.13). **Round trips**: `SaveRoundTripTest` saves every kind of value and
  holder, restores it into a new VM with the same modules, checks it with `VmInvariants` and a second save equal to the
  first, and continues both VMs side by side; `ContinuationTest` runs a game loop uninterrupted and with a save and
  restore after each step, then seeded operation sequences with chained saves, and requires the same output, the same
  counted objects with the same holders and the same final bytes; `SaveDeterminismTest` checks that one state saves to
  the same bytes whatever the creation order, identity hashes or map history. **Golden files**: `GoldenSaveTest` pins
  format 1 with committed cases under `src/test/resources/saves/v1/` (a script, its save, and what the VM prints when it
  goes on): running the script saves exactly the golden bytes, restoring them and resuming prints the expected lines,
  and saving again gives the same bytes. The golden files of a format are never regenerated: a change of the bytes
  written for some state is a new format version, whose reader keeps reading the old files. **Hostile input**: every
  prefix of every seed save (`SaveTruncationTest`), every byte changed four ways (`SaveMutationTest`) and seeded random
  edits (`SaveFuzzTest`, longer runs through the properties `save.fuzz.count` and `save.fuzz.restored`), each with its
  checksum as written and recomputed, must parse or be rejected with `InvalidSaveException` alone, within 64 bytes
  allocated per byte of input plus a constant (`ParseOracle`); a seeded sample of those that parse is restored under
  `RestoreOracle`. `HostileSaveTest` and `HostileRestoreTest` hold hand-written files, one per rule `parse` or only
  `restore` can check, each within work linear in its bytes (`WorkMeter`); `SaveSandboxTest` checks that the save
  packages call no method that loads or finds a class or member by name. **Evolution**: `SchemaEvolutionTest` runs each
  row of 5.13.8's table with its default outcome and every resolution it accepts, through `restore` and, for the rows a
  reload can meet, through `reload` too, requiring the same outcome from both; `StateMatcherTest`, `FunctionBindingTest`
  and `ConversionPlanTest` test the matcher, binding and plans directly. **Reload**: `HotReloadTest` and
  `GlobalReloadTest` the model of 5.13.10; `ReloadRollbackTest` fails the reload after each change of its switch in
  turn, and in phase 3 by a trapping initialiser, a throwing host function and a handler registration that fails
  partway, and compares a save, the counts, the slots and a `LinkageSnapshot` of every holder before and after, then
  tests each documented exception of the rollback; `ReloadUnloadingTest` that the replaced versions' classes unload;
  `IdentityModeTest` the round trip's identity entries, which `parse` rejects. **Agreement**: `StateSchemaAgreement`
  checks, after each installation of the script suite, each schema variable against its cells and each lambda's capture
  layout against its slot's linkage. The `ValueRejected` reasons that need a faulty codec are reached only by the
  fixture codecs of these tests, since scripts cannot register codecs. **The script suite** saves its VM at the end of
  every file, restores the save into a new VM with the same modules and host bindings, checks it and saves it again,
  requiring the same bytes; a file opts out with `// setup: no round trip: <reason>` (the suite's README lists them).
- *(M8)* **Metering.** Files with `// setup: metered` or `// setup: limits ...` run on a metered engine, and the
  `limits/` directory holds the adversarial files of each limit. `LimitSweepTest` runs every suite file once more
  metered, under `NONE` and the file's own limits, with its own expectations, and audits every class with
  `MeteringAudit` (test code): a metered method calls `Meter.enter` first and `Meter.leave` before each return, every
  loop calls `Meter.chunk` or is charged by `Meter.chargeIterations` right before it starts, its weights cover its code at one step per 256 bytes, and every method on a cycle or
  reachable other than by a direct call is metered. `ScriptSuiteTest` checks every class the unmetered suite compiles
  against a committed digest of milestone 7's (`src/test/resources/classes/unmetered.sha256`, written only by a full
  build with `-Dclasses.digest.output`, never regenerated), so metering changes no unmetered byte. The digests of the
  suite files' classes were rewritten once since, when every method gained its `CharacterRangeTable` (5.6): their
  lines were removed on purpose and written again, the engine units' kept. `MeterTest`,
  `MeteringPlanTest`, `MeteringAuditTest`, `MeteringSwitchTest` and `ResourceLimitsTest` test the parts, and
  `WarmUpCoverageTest` runs its probe in both modes.
  The sweep then reruns each file with a trap injected at the first and the last charge of each site (a class-file
  offset) of the execution budget and of the depth: a test meter, which `RuntimeHooks` gives the VMs of the run,
  forces the meter's own check there; after each, the VM keeps its invariants, round-trips its save with equal
  bytes, and a host call into each module runs with limits off. The default build reruns every site of the files
  under `limits/`, `transactions/`, `faults/`, `events/` and `traps/` and every eighth site of the others;
  `-Dlimits.sweep=full` reruns them all. Fifteen Java test classes (reload, restore, saves, events, host calls,
  host arrays, snippets, background compilation, threads and the VM) run in both modes through the `Metering`
  fixture, the metered one under `ResourceLimits.DEFAULT`.
  `VmSizeOracleTest` checks the accounted size against the walk through every place that stores data,
  `RuntimeChargeAuditTest` that every runtime member whose work grows with its operands is charged or bounded,
  `DeterminismTest` that charges are the same across reloads, saves and an interpreted JVM, `CallDepthStackTest`
  that every call path is charged at least 1.25 times the stack it takes, and `AllocationBoundTest` that a warmed
  call allocates at most what it was charged plus 4,096 bytes, over adversarial shapes of script code
  (milestone 8 design AL5).
- *(M9)* **Tooling.** `// inspect: NAME` prints a definition as `Vm.inspect()` gives it, after its section, and
  `// setup: watch PATH [in MODULE]` prints `changed PATH` each time a watch fires (the suite's README); the files are
  under `inspection/` and `watches/`. `InspectionTest` covers every definition kind and inspection text form, and
  `WatchTest` the delivery points, sameness, field paths, reloads, batches, re-entrant listeners and their exceptions.
  `ReloadUnloadingTest` checks that a pending watch on a function value keeps no replaced loader, and
  `NoAllocationTest` that an unchanged watched `i32` and an unchanged watched `List<f32>` allocate nothing at delivery.
  `// snippet in MODULE: TYPE` runs a snippet section in an installed module's scope, as `vm.evaluateInModule` does
  (files under `console/`); `ConsoleTest`, `ModuleScopeChecksTest` and `SandboxAuditTest` cover the console (5.18.4).
  **Debugger test.** `DebuggerTest` runs `src/test/debugger/DebuggerProbe.java` with the JDK's source launcher, whose
  unnamed module resolves `jdk.jdi` by default, so neither the POM nor the test JVM needs it. The probe launches the
  fixture `DebugTarget` (two modules, a call, a snippet) on the test JVM's class path through JDI's `CommandLineLaunch`
  connector, which picks a free port, and prints what it sees: a breakpoint by line, variables by name and value, a step
  over, a step into another module, the script frames and a snippet's breakpoint (5.3). The test waits at most two
  minutes (the probe takes about two seconds), always destroys the probe and the debuggee, and puts the probe's output
  in its failure messages. `LocalVariableTableTest` checks the attributes of snippet and handler methods.
  *(M10)* The fixture also starts a coroutine, and the probe stops at a breakpoint after its `wait`, in the resume
  method a tick runs, with its variables and its script frame.
- *(M10)* **Coroutines.** `// advance: SECONDS [xN]` ticks the VM after a section and `// expect coroutines: N` counts
  the live coroutines `vm.inspect()` lists; `// inspect: <coroutines>` prints them. The files are under `coroutines/`,
  and coroutines are covered in the other directories too: their saves and reloads (`saves/`, `reload/`), limits,
  transactions, faults, tooling. Every file's end state, its suspended coroutines included, passes the suite's round
  trip of a save. `InspectionTest`, `ConsoleTest`, `SourceAnalysisTest` and `DebuggerTest` cover the tooling (5.18,
  3.8, 5.3).
- *(after M10)* **Allocation and preparation** (5.20). `NoAllocationTest` asserts every row of 5.20.1 that allocates
  nothing: besides the rows above, a string passed and returned and string comparisons, orderings, searches and
  matches; a record a Java method returns; calls in a metered and in a timed engine; a raise of an event of a struct
  and a call taking its record; and host variables through their typed accessors. `PreparationTest` runs
  `PreparationProbe` in a JVM of its own: after `Vm.prepare()`, the first call of each kind of host path loads no class
  (`ClassLoadingMXBean`), code that links nothing allocates no more at its first call than at its second, and the
  calls after the 128th load none; an unprepared proxy is its control. `AllocatedBytesTest` covers `Vm.allocatedBytes()`
  (unmetered VMs, calls that charge nothing, determinism across VMs, trapped calls, raises, the module timings' sum, a
  budget of 0), and the suite's `limits/allocation/zeroBudget.script` and `numberTexts.script` a budget of 0 and the
  charges of text forms of numbers (`// setup: limits allocationBudget=0`). `PerformanceExamplesTest` measures a
  prepared frame of the guide's example with `ThreadMXBean` and asserts 0 bytes.
- **Examples and benchmarks** as described in 1.4; `TurretsExampleTest` (M4), `ParticlesExampleTest` (M5),
  `EventsExampleTest` (M6), `ModsExampleTest` (M8) and `CutsceneExampleTest` (M10) compare the turrets, particles,
  events, mods and cutscene examples' output with their transcripts; the cutscene's test also saves and restores after
  every tick and compares with the uninterrupted run.
