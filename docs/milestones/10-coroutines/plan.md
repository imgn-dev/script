# Milestone 10: Coroutines — plan

Six steps, each a whole feature with its tests, diagnostics and documentation, for one agent each, run one at a time
in the worktree `.claude/worktrees/milestone-10` (branch `milestone-10`). Section numbers refer to this milestone's
`design.md`. Benchmarks run once, in step 6.

**For every step.** Java 25, Class-File API only, no third-party runtime dependency; NullAway, Error Prone and
Checkstyle as the parent configures them, with no suppression and no override; doc comments as `///` Markdown; new
public API in `be.imgn.script` with Javadoc, everything else in `internal.*`; descriptive names, emission grouped in
methods named for what they produce (brief, "Code readability"). Tests first for a bug. A deviation from this plan is
an amendment at the end of this file, never silent. Narrow builds while working (`./mvnw -o -q -Pfast compile`,
`./mvnw -o -q -pl script test -Dtest=...`); before the commit, `./mvnw -B clean verify` and `./mvnw -B -Pfast compile
javadoc:javadoc`. One commit per step. **Generated code of existing features must not change**: `ClassDigests` stays
green for every existing suite file without regenerating its committed digests (`unmetered.sha256`); new files add
digests as its rules for new files allow. Every new generated-code reference goes on the allowlist (design 5.4) and
is documented there; `SandboxAudit` and `ClassFile.verify` run on every generated class as today.

**Saves before step 5.** Until step 5, `vm.save()` (and so a reload's round trip) refuses a VM holding a live
coroutine or a handle with `IllegalStateException` (`saving coroutines is not supported yet`), and the coroutine
suite files of steps 1–4 carry `// setup: no round trip: ...`; step 5 removes the refusal and those directives.
**Transactions before step 4.** Until step 4, every scheduler method that changes state throws
`IllegalStateException` (`coroutines in a transaction are not supported yet`) while a transaction or a reload journal is open (so a reload's phase-3 initialiser cannot start one that its rollback
would not undo); steps 4 and 5 replace this with the scheduler journal.
**Step 1 refusals.** Until step 2 lowers them, a coroutine whose frame variables include a counted or compound type,
or whose `wait` is inside a `for` or a `match`, is refused with an internal compile error (`not supported yet`), so
that no committed step runs a frame it cannot keep sound.

**Test directive** (step 1, documented in `script/src/test/scripts/README.md`): `// advance: SECONDS [xN]`, alone on
its line, ends the current section and calls `vm.advance(SECONDS)` `N` times (default 1); prints and traps of the
ticks are compared like a section's (a trap of `advance` with `// expect trap:` on the line of the coroutine's
code). `// expect coroutines: N` at the end of a file checks the number of live coroutines (through inspection, or a
test hook until step 6). **From step 2**, the runner checks `VmInvariants` after every `// advance:` section and at
the end of every coroutine file, extended with a recount compared with the running counts and the VM size (design
12, risk 1).

---

## Step 1 — A thin coroutine, end to end (design 2.1, 2.2, 2.5, 3.1, 3.2, 4.1–4.3)

Declare, start, suspend, resume, finish, cancel, over parameters and named scalar and string locals in straight-line
code, `if` and `while`.

**Code.**
- Syntax: `coroutine fn` (top level, `export`), `start` expression, `wait next;` and `wait SECONDS;` statements
  (`Parser`, `ExpressionParser`, `Statement`, `Expression`, `TopLevelItem`; `next` contextual). Grammar summary.
- Semantics: `FunctionSymbol` coroutine flag; `CoroutineType` (a `Type` singleton beside `SubscriptionType`; E0237 no
  longer for `Coroutine`); `BoundExpression.Start`, `BoundStatement.Wait` (form, operand); handle members `done` and
  `cancel()` (`MemberResolver`); E0311 (used as value, plain call, `publish`), E0312 (operand type), E0313 for the
  first two places (outside a coroutine fn; in an expression) in `StatementBinder`/`FunctionBinder`; `CallGraph`
  counts a start as a call. New codes in `DiagnosticCode` and `docs/DIAGNOSTICS.md`.
- Lowering: `CoroutineFrames` (scope stack of frame variables, state indices, live sets); `BoundStatement.Suspend`;
  parameters always frame variables; the frame layout as a `CaptureShape`. `BoundFunction` carries the coroutine's
  frame shape and live sets.
- Emitter: `CoroutineEmitter` (new, `internal.codegen`): the start method; the resume method's prologue (pool,
  `tableswitch`, per-state reload blocks, `goto`) and each `Suspend` (record the wait, spill, `return SUSPENDED`);
  `return` stores the result arrays (unit only in this step). `ModuleClassEmitter` emits both methods;
  `FunctionTable`/`FunctionIdentity` give the start method its named-function slot and the resume method its resume
  slot (design 4.1): `SlotTarget` (named-method factory for the resume slot), `ReloadSwitch` and `FunctionSlot.retire`
  checked to need no new case, with tests; `LinkageTable` a scheduler linkage entry.
- Runtime (`internal.runtime.support`): `CoroutineFrame`, `Scheduler` (clock, tick, start-ordered list, `create`,
  `start` giving the start sequence number when the frame is appended to the list, the tick walk and in-place
  compaction, cancel); `Vm.advance(float)` as a host entry (`HostEntry`,
  `HostEntryState`), refused during a tick; `vm.function`/`vm.call` refuse coroutines; `RuntimeReferences` and the
  allowlist; the save, transaction, reload and step-1 refusals above.
- Limits from the start: `ResourceLimits.maxCoroutines`, `withMaxCoroutines` (default as `maxSubscriptions`,
  unlimited unmetered), `TrapKind.TOO_MANY_COROUTINES`, counted per **starting module** (recorded in the frame) by a
  second `SubscriptionCounts`; `start` an allocation point (`Meter.FRAME_BYTES`, new), frames in the VM size, released
  at end; `setLimits` refusing a cap below the current counts as for subscriptions. No host bridge for coroutine
  functions (`HostBridges.isBridged`).

**Java tests.** `CoroutineTest` (start runs at once; `wait next` resumes once per tick; `wait 0.5` against ticks of
0.2; start order; a coroutine started during a tick waits for the next; `done`, `cancel` of suspended and ended;
`advance` argument checks and re-entry refusal; `vm.call` refusal; the step-1 refusals; the cap per starting
module (B starting A's exported coroutine counts against B); frame bytes in the VM size; the slots of a coroutine function across a reload
without live coroutines, and its retirement by a failed installation); `CoroutineBytecodeTest` (resume method verifies;
`LocalVariableTable` entries kept; the start method's shape); `ClassDigests` unchanged for existing files.

**Script tests.** New `coroutines/`: `startRunsAtOnce`, `waitNext`, `waitSeconds`, `waitZeroAndNegative`,
`startOrder`, `localsSurviveWait` (i32, f32, bool, string), `parametersSurviveWait`, `waitInIfAndWhile`,
`cancelSuspended`, `cancelEnded`, `done`, `noSuspension`, `startInHandler`, `startInLambda`, `handleInVariable`,
`handleInList`; `diagnostics/`: one file per E0311 and E0312 case and the two E0313 places; `names/` files for
`Coroutine` updated (E0237 no longer); `limits/`: `tooManyCoroutines`, `coroutineVmSize`.

**Docs.** Language 13 rewritten for the features of this step (2.1, 2.2, 2.5, the time model), 5.8, 3.2 (contextual
words), 4 (type table), 7 (`wait` statements), 16 grammar; design 5.12 (the transformation's outline), 03-04 and 03-05
(new nodes and methods), 05-04 allowlist, 02 public API (`advance`).

**Risks.** The `tableswitch` into the body and the pool's initialisation before it (stack maps, cleanup handler range).
Keeping existing digests unchanged while touching `ModuleClassEmitter` and `FunctionTable`.

---

## Step 2 — The whole transformation (design 2.3, 2.4, 4.2–4.5)

Suspension everywhere the language allows it, over every kind of local.

**Code.**
- `wait until` (lowered to a loop of `wait next`); E0313's remaining places (lambda, snippet and console, `for var`
  body) with their messages.
- Frame variables of compound types (structs, sum types, `Option`, `Result`, vectors) through `ScalarExpansion
  .scalarsOf`; live sets by scope **and** R5 (`LastMentions`): a released counted local is not spilled (design 4.2).
- Ownership (design 4.3): counted parameters retained by the start method (scoped and pinned ones copied),
  reloaded into owned pool locals, never released by R5 before the body's end; a suspending loop's element retained per iteration; counted locals moved at spill
  and reload; a direct lambda's capture snapshots (`LambdaLowering.releasesOfDirect`) as frame variables.
- `VmRoots` gains the scheduler and `VmCounts` (the recount) descends into suspended frames' counted slots, since
  frames now hold collections; the borrow checker's pin-depth assertion at each suspension.
- Loops: range `for` (its end a frame variable); **suspending loops** over arrays, lists and maps in their held form
  (owned retained collection and index as frame variables, header re-reading length and element; no hoisted columns)
  in `CollectionLoops` and `CollectionLoopEmitter`, every scalar of the element and key copied (not only those the
  body reads, `CollectionLoops.lowerBody`) and retained per iteration; maps held by a retain, never a copy; `break`/`continue`/`return` across suspensions; `match` and `if
  let` statement arms with bindings.
- Metering: each reload block resets the chunk counters of its enclosing metered loops (`MeteringPlan`,
  `MeterEmitter`); `CodeSizeEstimate` and `ModuleSizeCheck` count suspensions.
- The fingerprint text of 6.2 computed now (`CanonicalSyntax`), so step 5 only writes it.

**Java tests.** `CoroutineTransformTest`: every generated class of the new suite files verifies; a coroutine whose
locals hold every kind of value; **`WaitTransparencyTest`**: each file of a set of coroutine sources run with ticks
prints the same lines as the same source with its `wait next;` statements removed and run with no tick (design 12,
risk 1); the metered sweep (`LimitSweep`) passes over the new files; `ScopedValueCoverageTest` and
`RegisterDisciplineTest` cover the new paths; `NoAllocationTest` row: a tick resuming 1,000 coroutines that each
`wait next` in a loop allocates nothing.

**Script tests.** `coroutines/`: `waitUntil`, `waitUntilAlreadyTrue`, `waitInRangeFor`, `waitInListFor`,
`waitInMapFor`, `loopIteratesSnapshot` (the collection changed by others meanwhile), `waitInMatchArm`,
`waitInIfLetArm`, `breakAcrossWait`, `continueAcrossWait`, `returnAcrossWait`, `structLocalsSurvive`,
`sumLocalsSurvive`, `collectionLocalsSurvive` (copy-on-write counts unchanged: a later change copies as without the
wait), `functionLocalsSurvive`, `nestedBlocks`, `releasedLocalNotSpilled`, `cancelDuringListFor` (the review's `grid`
case: `grid[0]` keeps its holder), `collectionParameterSurvives`, `waitInMapForAfterRemove`, `directLambdaAcrossWait`, `meteredLoopAcrossWait` (`// setup: metered`); `diagnostics/` for
each remaining E0313 message.

**Docs.** Language 13 (where suspension is allowed, loops across suspensions), 9.4 and 9.6 (suspending loops, `for
var`); design 04-data-layout 4.3 (frames as holders; the M10 paragraph made present tense), 03-04 lowering, 03-05
emitter, 05-07 (chunks across suspensions).

**Risks.** Hidden variables that live across a body but are not registered as frame variables (verify errors or stale
values), and ownership mistakes (wrong counts): verification, `WaitTransparencyTest` and the recount comparison after
every tick and cancel catch them. The held form of collection loops
must not change the emission of non-suspending loops (digests).

---

## Step 3 — Joins, results, ends and faults (design 2.3, 3.3, 4.5, 4.6, 7.1, 7.3)

**Code.**
- `wait handle;`, `wait f(args);`, `let`/`var`/assignment `= wait f(args)`, the assignment to a `var` local only (E0313
  for other places and compound assignments); non-unit results (`return e` into the
  result arrays; `takeResult*`); ownership of joined children.
- `Scheduler`: waiters (appended; marked ones dropped uncharged, live ones sorted by start sequence
  once at an end, only that sort charged; cancelled waiters marked
  and purged when the list doubles), ends with their cascades on work lists (finish resumes waiters or marks satisfied
  joins of held coroutines (disabled module, or share spent this tick), resumed by the first tick no longer held;
  a running coroutine cancelled directly or by cascade only flagged; an end skipping ended waiters; a waiter of a frame
  that ended without finishing cancelled at the next tick (after an `Error`); `VmCounts` descending into held results; cancel and trap cancel them; a cancelled waiter
  cancels its owned child); an ended frame cleared (design 3.3), a non-owned result released at finish;
  self-cancellation flag; a self-join trapping `invalid argument`; `+∞` deadlines; `Error`s leaving a resume, a start
  or a tick handled in `finally` (frame ended as trapped, tick state restored); traps in a tick
  handled as a dispatch's handlers (`DispatchStack` record, trap policy, `advance` throwing the first trap with the
  later ones suppressed); a trap during `start` propagating to the caller.
- Cross-module: exported coroutine functions imported and started through M6 call sites.
- Modules: disabled modules' coroutines skipped by ticks, `start` trapping `module disabled`; a failed installation
  cancels its coroutines; `Vm.cancelCoroutines(String)`.

**Java tests.** `CoroutineJoinTest` (join order by start order; join of an ended coroutine; a chain of 10,000 joins
cancelled without stack overflow; results of every kind delivered once and released; owned child cancelled with its
waiter; 1,000 waiters cancelled leave the awaited list bounded; disable, child ends, enable resumes the waiter with
its result); `CoroutineFaultTest` (`RuntimeHooks` `Error` injected in a resume, a start and a tick walk; fault counts per module; a tick going on after a trap; first trap and suppressed ones;
blocked module skipped this tick; disable and enable; failed installation; `cancelCoroutines`).

**Script tests.** `coroutines/`: `waitHandle`, `waitHandleEnded`, `waitCall`, `waitCallResult` (i32, struct, sum, list,
string), `waitCallNoSuspension`, `waitCallDiscardsResult`, `cancelCascadesToWaiters`, `cancelOwnedChild`,
`selfCancel`, `selfJoinTraps`, `joinCycleWaits`, `waitInfinity`, `trapEndsCoroutine`, `trapCancelsWaiters`, `trapDuringStart`, `importedCoroutine` (two modules);
`faults/`: `coroutineOfDisabledModule`, `coroutineTrapCounts`.

**Docs.** Language 13 (joins, results, ends), 15 (traps in coroutines), 12 (handlers starting coroutines); design
5.12 (scheduler, cascades), 05-06 traps, 05-08 attribution.

**Risks.** Cascades re-entering the scheduler while it walks its list (index walk over the entries live at the tick's
start, compaction only at the end). Exactly-once release of results on every path.

---

## Step 4 — Limits, transactions and time (design 7)

**Code.**
- Shares per **starting module** in a tick, call depth from the resumer (CD4), restored at suspension and trap.
- The scheduler journal (design 7.4) for `Transaction`: clock, tick, the list array copied on its first change, counts,
  and every frame journalled before its first change by every frame-mutating method (`start`, the resume
  itself before the scheduler invokes it, `suspend*`, `join`, `takeResult*`, `cancel`, ends); rollback releasing what changed frames hold, then writing back; the step-1
  transaction refusal removed.
- Timing (M9 `Timer`): `advance` an entry point `tick`; resumes attributed to the coroutine function's module.

**Java tests.** `CoroutineLimitsTest` (budget share per starting module in a tick, A's share untouched by B's
starts of A's coroutines; depth units; VM size grows and shrinks; allocation budget trap at `start`); `CoroutineTransactionTest`
(rollback of starts, resumes, cancels, ends and clock; the review's `grow` case: a resume that changes a
collection in place then traps inside a transaction leaves it unchanged and the frame suspended; the review's case: cancel A, `advance`, trap: A is back in the
list and resumes at the next tick; a join made inside a rolled-back action leaves no waiter behind; commit keeps; a trap rolls back; counts exact after rollback,
checked by a recount); `TimingTest` rows for ticks; the recount after an `Error` inside a resume.

**Script tests.** `limits/`: `coroutineBudgetPerResume`, `coroutineSharePerStarter`;
`transactions/`: `rollbackStart`, `rollbackResume`, `rollbackCancel`.

**Docs.** Design 05-07 resource limits, 04-data-layout (recount roots), 05-18 timing; language 13 (limits), 15
(`too many coroutines`); 02 public API.

**Risks.** Journalling must cover every runtime method that changes a frame, and rollback must not run cascades a
second time. The transaction's "nothing when unused" (one field test).

---

## Step 5 — Saved coroutines, restore and hot reload (design 6)

**Code.**
- `SaveFormat` version 2: type kind 17, the `Coroutine` leaf, function kind 4 with fingerprint, frame variables and
  live sets, the `SCHEMA` count, the `COROUTINES` section; the version 1 reader path kept.
- Writer (`SaveWriter`, `VmSaveView`, `ReferenceCollector`): live frames in start order, then ended and finished
  ones as met (statuses 0 to 3); frame variable roles and state forms in the schema; starting modules; a map loop's
  entry index translated to its live ordinal; frame live sets as one value through a `FrameScalars` source modelled on `CaptureScalars`.
- Reader (`SaveDecoder`, `SchemaReader`, `RootReader`, a `CoroutineReader`): shells from the count; every check of
  6.3: clock and tick ranges, deadlines (`+∞` accepted), state range 0..n (state 0 only with form 0 and the
  parameters), each wait against its state's form (callee and result type for owned joins; status 0 accepted for a
  callee returning `()`), loop indices in `0..length` of their held collections, starting module indices, live sets and frame variables equal to the
  current function's on a matching fingerprint (else `InvalidSaveException`); the description (frame variables, roles,
  held variables, state count, forms, callees, live sets) equal to the current one on a matching fingerprint, else
  well-formed against the function type by the code-independent rules of design 6.3 (parameters first and in every
  live set, roles, loop indices `i32` over a live held collection of the right kind, forms, callees); join targets, owners (at most one; exactly
  one for status 2), join cycles accepted, caps; shells made lazily from an array of `null`s.
- The fingerprint text (step 2) gains each form-3 callee's qualified name and result type text.
- Evolution (`StateMatcher`, `FunctionBinding`, `SavedFunctions`): `Mismatch.CoroutineChanged` (public record,
  `MismatchTexts`), asked once per function, resolutions `cancel` and `reset` applied together, then the cascades run
  once in entry order skipping ended entries; restore and reload in memory share it; frames bound to current
  slots; `reset` loads state 0 with saved parameters and cancels the owned child it was joining; coroutines a dropped
  module started load cancelled (X8), a renamed one's follow the rename. The reload rollback
  (`ReloadJournal`) opens the scheduler journal of step 4.
- Remove the save refusal and the steps' `no round trip` directives.

**Java tests.** `GoldenSaveTest` v2 files (a VM with suspended coroutines of each wait kind, joins, a finished owned
child with its result, handles to ended coroutines, a self-referencing handle in a frame); v1 files still load;
`SaveRoundTripTest` (same bytes twice); `ContinuationTest` (save, load, continue for 100 ticks equals uninterrupted,
with joins and deadlines; the review's nested-start program (`c`, `a` starting `b`, both waiting on `h`) prints the
same order; metered, with cancelled waiters, charges the same); `HostileSaveTest` rows (bad state index, live set of another state, a matching fingerprint with another form, callee, role or
state count; a differing fingerprint whose description puts a `string` or nothing in an `i32` parameter, a loop index
whose held variable is not live or is an `i32`, a role 3; wrong types and tags,
join to self, owned flag 2, a wait that does not match its state's form (`next` at a `wait f()` state; an owned
join to another function's child; an owned join at a `wait h` state), loop index −5 and `Integer.MAX_VALUE`, a
starting module out of range, two owners of one child, a status-2 entry without owner, NaN and negative deadlines,
NaN clock, tick at 2⁶², future suspension tick, too many coroutines for the cap, a matching fingerprint with another
live set or frame variable type, truncated section); **`ReachableStatesRoundTripTest`**: every state the VM can reach
round-trips (self-referencing handle, join cycle, `+∞` deadline, satisfied join of a disabled module, owned finished
child, an owner held while its `()` child finished, a coroutine started from a module-scoped console line, a coroutine `reset` and saved before the next tick, a waiter of a
frame ended by an `Error`, map loop after removals, metered: a restored map loop charges what the never-saved run
charges); `SchemaEvolutionTest` and `HotReloadTest` (edited body: cancel, reset, fail; only an import changed to a callee of another result type: a
mismatch, not a crash; a dropped starting module cancels the coroutines it started; 1,000 coroutines of one edited function make one question; a reset owner
whose owned child is of a cancelled function; removed function; changed
parameters accepts only cancel; unchanged fingerprint keeps running on the new class; struct field added in a frame
variable's type converted; a phase-3 failure of a reload that started coroutines rolls the scheduler back; `reset`
of a coroutine joining an owned child).

**Script tests.** `saves/`: `suspendedCoroutineRoundTrip`, `deadlineRoundTrip`, `joinRoundTrip`, `waitInMapForAfterRemoveRoundTrip`,
`handleToEndedRoundTrip` (`// setup: save and restore`); `reload/`: `coroutineEditedCancel`,
`coroutineEditedReset`, `coroutineUnchangedKeepsRunning` (`// setup: migration ...`).

**Docs.** Design 05-13 (format version 2 tables, FMT9, 5.13.5 checks, 5.13.6, 5.13.8–5.13.10, 5.13.17 made present
tense); language 13 (saves, changed code), 2 (restore and reload).

**Risks.** Validation completeness on hostile frames; the waiters' derived order matching the VM's; golden files
pinning the fingerprint (changing its text later is a format version).

---

## Step 6 — Tooling, benchmarks and closing the project documents (design 8, 9)

**Code.** `Inspection.coroutines()` and `Inspection.Coroutine` (`InspectionBuilder`, the state texts of 3.1);
coroutine functions listed as `FUNCTION` with their `coroutine fn` type; console results for handles
(`<coroutine quests.intro>`); editor API name sites for `coroutine fn`, `start` and `wait f(...)` (`SymbolRecorder`,
`Completions`); `DebuggerTest` (JDI) steps through a resumed coroutine.
**Benchmark** (`script-benchmarks`, new `CoroutineBenchmark`): start and finish without suspension; a tick of 1,000
coroutines resuming and suspending, against a hand-written Java state machine; save and load of 1,000 suspended
frames; then every existing row once, compared with milestone 9's `benchmarks.md`, recorded in this milestone's
`benchmarks.md` with thresholds set from the numbers (a regression of existing rows beyond noise stops the step).
**Examples** (`script-examples`): a cutscene and a quest with dialogue choices as coroutines (`dialogue/quest.script`
rewritten with `wait until dialogue.choice`, a new `cutscene/` example), the host advancing ticks, and a save taken
mid-scene and resumed.

**Java tests.** `InspectionTest` rows (each state text, start order, module), `SourceAnalysisTest` (symbol at a start
and at a coroutine declaration), `DebuggerTest`, examples' tests run as today.

**Script tests.** `inspection/coroutines`, `console/startCoroutine`, `console/waitRefused`.

**Docs.** Design 05-18 tooling, 05-03 Debugging (stepping over `wait`); the language and design indexes' status lines
(every chapter tagged as implemented, M10 included), chapter tags; `README.md` (coroutines in the feature list and an
example); `docs/MILESTONES.md` is the orchestrator's.

**Risks.** Benchmark noise hiding a regression of existing rows: run the comparison twice before concluding.

## Amendments

**Step 1.**

1. **Method names and the starter.** The start method is `f$start(CoroutineStarter, P...)CoroutineFrame`, public when
   `f` is exported, and the resume method `f$$resume(CoroutineFrame)I`, private; stack traces show both as `f`. The
   start method takes, instead of a scheduler linkage entry, the `CoroutineStarter` of the module whose code runs
   `start` (a linkage entry, `LinkageRequest.CoroutineStarter`), which carries the scheduler and that module's index
   for the cap (design 7.2). A cross-module start calls `f$start` through the importing module's call site, and the
   unit's interface uses name it by `f`.
2. **No named-function slot for the start method.** A coroutine function is never a value, so only its resume method
   has a slot: a resume slot of identity kind `FunctionIdentity.Kind.COROUTINE`, held by `ModuleLinks.coroutineSlots`
   and linked with `SlotTarget.ignoringValue`, retargeted by reloads and retired by failed installations like a named
   function's (`LinkageRequest.CoroutineSlot`).
3. **Refusals are diagnostics.** The step-1 refusals are compile errors E0237, whose message becomes the generic
   `%s is not supported yet` (`a 'wait' inside a 'for' loop is not supported yet`), not internal compile errors. They
   also cover a `wait` inside an `if let` (which lowers to a `match`) and waiting for a coroutine (`wait handle;`,
   `wait f(args);`). A counted or compound local is refused at each `wait` it outlives, parameters included.
4. **`start` of anything else is E0312** (`'start' takes a call of a coroutine fn`), whether the call is of another
   function or the operand is no call.
5. **Chunk counters.** A reload block sets the counters of every enclosing chunked loop to the start of a chunk (0, 0;
   `MeterEmitter.restartChunks`), so the first iteration after a resume charges a chunk.
6. **The start method is metered** in a metered compile: it enters and leaves the meter with one step per 16
   parameters and the depth of its own frame, as an exported function does, so that the metering audit's depth
   chains hold; the resume method it reaches through the scheduler charges its own.
7. **Tick traps, simplified until step 3.** A trap ends its coroutine only; the tick unwinds what the resume left
   (registers, pin stack, meter depth), goes on, and `advance` throws the first trap with the later ones suppressed.
   No `DispatchStack` record, trap policy or fault count yet.
8. **Frame bytes.** A frame adds `Meter.FRAME_BYTES` (96) and 4 bytes per `int` or `float` slot and 8 per reference
   slot to the VM size, the `<coroutines>` root of the size walk; the characters of a string a frame slot holds are not
   counted yet.
9. **Saves refuse handles too.** A save, and a reload's round trip, refuse a VM holding a live coroutine or any value
   of type `Coroutine` in its state (a module variable, a field, an element), through the save schema; a restore needs
   no check, since it requires a fresh VM.
10. **Host refusal message.** `vm.call` and `vm.function` refuse a coroutine function with `IllegalArgumentException`
    (`function 'ask' is a coroutine: start it from script code`), the form of the other refusals of `HostCalls`.
11. **The suite directives.** `// advance: SECONDS [xN]` does not end its section: the advances of a section run after
    it, before its inspections, in file order, and a trap of a tick ends the file, as a section's does. `// expect
    coroutines: N` reads the scheduler's live count through a test hook. The runner checks `VmInvariants` after each
    advance from step 1 on.
12. **The limit sweep.** Until steps 4 and 5, `LimitSweepTest` runs no transactional leg for the files of
    `coroutines/`, and accepts that an injected trap leaves an end state that cannot round-trip because it holds a
    coroutine (`saving coroutines is not supported yet`). The coroutine files of `limits/` use no snippet section.
13. **Coroutines of a failed installation.** Until step 3 cancels them, a coroutine whose function a failed
    installation retired traps `function unavailable` at its next resume, and ends.
14. **Frames keep their arrays.** A coroutine's end clears the references of its frame but keeps its slot arrays,
    since a support class has no static initialiser for shared empty arrays. Superseded by amendment 51.

15. **Frame roots leave strings and frozen copies out.** The recount and the size walk add one root per counted slot
    of a suspended frame that holds a storage or a function value; a string, and a frozen copy, which counts nothing,
    stay out, so the characters of a string a frame holds are still not counted (extends amendment 8).
16. **A frame releases what it holds at its end.** A coroutine that ends while suspended (a cancel, a failed
    installation's retired function) releases its counted slots through `Counted.releaseAll`, holders first, then
    their contents, and clears them; a frame that finishes holds nothing, since its resume method moved its locals out.
17. **The fingerprint travels with the resume slot.** `CoroutineFrameLayout` and `LinkageRequest.CoroutineSlot` carry
    the 64-bit fingerprint, computed in `Lowerer` from the function's declaration, which `FunctionSymbol` keeps, its
    frame variables (name, type, role, held collection's position) and its states' forms and live sets.
18. **Held loop variables.** The binder gives the element and key variables of a collection loop whose body holds a
    `wait` (a syntactic scan, `WaitFinder`, at any depth but lambdas) the local kind `HELD_LOOP_VARIABLE`: counted
    locals that own their iteration's values, so R5 and the cleanup release them, where a loop variable borrows.
19. **Suspending loops are charged by chunks.** A range or collection loop whose body suspends is always charged by
    chunks, even when it cannot leave early, since its iterations run in several calls, each with its own budget.
20. **`start` with compound arguments.** A `start` whose coroutine takes a struct, sum, `Option`, `Result` or vector
    parameter passes its arguments' scalars, as a call does (`ScalarExpansion.lowerStart`).
21. **The pin-depth assertion.** The scheduler records the pin stack's depth at each resume; with the borrow checker
    on, each suspension calls `BorrowChecks.checkSuspension`, which throws an `AssertionError` when the depth differs,
    as the borrow checker's other checks do.
22. **One more script test.** `coroutines/waitInMatchOnElement` suspends in a `match` arm over a held loop's element,
    whose bindings borrow from the element variable, and the scripts `diagnostics/waitInLambda`, `waitInSnippet`,
    `waitInConsoleSnippet` and `waitInForVar` cover E0313's places, with one erroneous snippet section per file, since
    the runner compares no section after one that fails to compile.
23. **Two starters per module.** A module links a second starter, `owningStarter$M` beside `starter$M`
    (`LinkageRequest.CoroutineStarter(module, owning)`): `wait f(args)` starts its child through it, and only its
    frames keep their result when they finish. `CoroutineStarter.create(FunctionSlot, I, I, I)` takes the counts of
    the result's `int`, `float` and reference scalars, and a frame's bytes count them as slots (extends amendment 8).
24. **Results travel as a call's.** `return e` calls `finishInt`, `finishFloat` or `finishReference` with the first
    scalar, the others read from the return registers; the take after the join (`takeResult*`, or `endJoin` for a
    result without scalars) returns the first and writes the others there. The frame is loaded before the value, so
    no `swap` comes between a register write and the store; `RegisterDiscipline` counts a `finish*` as the end of the
    writes and a `takeResult*` as a call whose reads follow.
25. **Binding of the result forms.** `wait f(args)` binds to a `Wait` of form `CALL` over an owned `Start`, then a
    statement holding a `JoinResult` expression: a `Discard` for the statement form, the local's declaration or the
    store of the assignment form. `let x = wait f()` of a unit `f` is E0213, as any unit initialiser.
26. **A failed join suspends flagged.** A join to a coroutine that ended without finishing, or by a waiter cancelled
    while it ran, flags the waiter and the emitted code returns `SUSPENDED`; the scheduler ends the flagged frame as
    cancelled, so the cancellation path is the one of a cancel during a resume.
27. **Tick work.** A tick charges the sort of an end's live waiters as `k * ceil(log2 k)` steps of work; the tick's
    record on the `DispatchStack` (`pushTick`, `popTick`) keys a coroutine's allowance by its starting module, and a
    trap a script dispatch inside the resume reported already is not charged or counted again.
28. **A failed installation cancels its coroutines** (supersedes amendment 13): those its module started and those
    whose resume slot it installed. `limits/events/tooManyCoroutines` now expects no live coroutine.
29. **`cancelCoroutines` counts first.** It returns the number of live, unflagged coroutines the module started or
    whose function it defines, counted before any is cancelled, so that those a cascade ends count too.
30. **E0237 is retired.** No construct reports it any more: every predeclared name is available and every form of
    `wait` is supported. `PredeclaredName.available` and the binder's branches for it are removed, the code moves to
    the retired codes, and `diagnostics/waitNotSupportedYet` is deleted.
31. **Test harness.** `LimitSweep` gives the tick's charge of a coroutine's trap, below no script code, the site
    `<tick>`; `LimitSweepTest` runs no transactional leg for the coroutine files of other directories either (names
    beginning with `coroutine`); `DeterminismTest` reloads before the snippets of no file whose end state holds a
    coroutine; `RuntimeChargeAuditTest` bounds the new members; `RuntimeWarmUp` drives a Java joiner through every
    `finish`, `takeResult` and `endJoin`.
32. **Only the reload refusal stays.** Step 4 lifts the transaction refusal; the scheduler's methods that change
    state, and `advance`, refuse while a reload's journal is open (`HostEntryState.reloadJournalOpen`), with the
    message `coroutines in a reload are not supported yet` (`Scheduler.RELOAD_REFUSAL`), until step 5.
33. **The journal's mechanics.** `SchedulerJournal` has a mark of its own, which a frame keeps once recorded
    (`CoroutineFrame.journalMark`), so the one-field test records each frame once per transaction. A frame created
    inside the journal is only listed, and a rollback discards it; a frame that predates it is recorded as a copy
    frame (`CoroutineFrame.recorded`) whose references are held by `Storage.addHolder`, pinned storages included
    (no pin outlives a call, and the hold is what makes a later in-place change copy), and by `FunctionValue.retain`.
    Slot stores are not journalled: they run only on a running frame, which `markRunning` recorded before the
    resume, or on a frame `create` just made. When the counts are dirty, the rollback and the commit drop references
    instead of releasing them, and the recount that follows sets every count.
34. **The tick grants shares as a host raise.** `advance` enters through `HostEntry.wrapTick`, the raise's entry
    (`ENTER_RAISE`) with the entry point `tick` (`EntryPoint.tick()`), so an outermost tick, or one a transaction's
    action makes directly, sets the grant flag that `DispatchStack.pushTick` consumes; `startCoroutine(starting,
    function)` switches the share to the starting module and the timer to the function's module. The tick adds
    `Meter.DISPATCH_DEPTH` depth units, given back as it ends.
35. **The sort of an end's waiters is the ended coroutine's work** (amends amendment 27): charged on its starting
    module's share; a budget trap of the charge is handled as that coroutine's trap (`Scheduler.chargeSort`).
36. **Test harness for step 4.** The transactional suite check compares `Scheduler.describe()` before and after a
    rollback, beside the save bytes, which it skips while saves refuse coroutines; `LimitSweep`'s `<tick>` site
    covers the charges of `Scheduler.tick`, `trapped` and `chargeSort`; the fixture `advance(f32)` lets a snippet
    advance the VM inside its transaction; the step's `limits/` files are in `limits/budget/`;
    `RuntimeChargeAuditTest` bounds `suspendNext` and `suspendFor` by the journal's copy of a frame; `RuntimeWarmUp`
    advances in a rolled-back and in a committed transaction.
37. **The coroutine cap is checked by the restore, not the reader** (amends design 6.3): `parse` has no VM, so a
    metered restore checks `maxCoroutines` per starting module in phase 1 (`StateRestorer`), with
    `IllegalStateException` as for `maxSubscriptions`, the VM unchanged.
38. **`CoroutineChanged` is asked right after modules**, before variables (amends design 6.4: after functions and
    events): a reset or cancelled frame's values must not be asked about. A fifth reason, `has other parameter
    names`, accepts only `cancel`, since a reset hands the saved parameters to the current ones by position.
39. **Kind-4 entries write each frame variable whole** (amends design 6.1): its name, type index, role byte and held
    variable together, rather than the names and types first and the roles after.
40. **Ended coroutines a restore rebuilds have no function** (`Scheduler.endedCoroutine`, a slot named `<ended>`): a
    handle or an owner can ask nothing else of them. The writer saves such a shell by its status alone
    (`Scheduler.isEndedShell`), an owned `()` child that finished included; a shell holds no result arrays, so its VM
    size is that of an empty frame.
41. **A frame variable whose type changed under the same type text** (a struct's layout) is asked as a
    `VariableTypeChanged` of the module, named `function.variable`, with a zero filler, as a module variable's is.
    The fingerprint holds a callee's qualified name, so moving a callee to another module asks `was edited`.
42. **Golden files of format 2** (amends the plan's file list): `saves/v2/` holds the six format 1 scripts again, which
    a format 1 save restores to the same bytes as, and `coroutines`, every status and wait kind; a golden script may
    hold `// disable:` and `// advance:` lines, and going on runs `resume`, enables what the run disabled and runs four
    ticks.
43. **Hostile coroutine rows start from a real save** (`CoroutineSaves`, a test helper that takes a save apart into
    its frame descriptions and `COROUTINES` entries and puts it together with one change); the rows that need the
    current code (a matching fingerprint with another frame) are in `HostileRestoreTest`, and the cap row restores
    directly, since `RestoreOracle` accepts only `InvalidSaveException` and `StateMismatchException`.
44. **Continuation under the meter** compares outputs, traps (with their suppressed count), VM sizes and saves under
    budgets tight enough to change the run; fault counts are not saved, so they are compared through the traps.
45. **Class digests of the coroutine suite files** that lost their `no round trip` line changed only by their line
    numbers (one file checked with its old line numbers against its old digest): their 37 lines were removed and
    written again with `-Dclasses.digest.output`; no other digest changed.
46. **What inspection lists of a coroutine** (amends design 3.1, 8): a coroutine is listed from its first suspension
    (one in its first run is not in the scheduler's list yet); a resumed coroutine whose code runs, inspected from a
    host function it calls, is `running`, at the line of the wait it resumed from; one a reset restarted (state 0)
    is at its declaration's line; a join on a coroutine a restore rebuilt as ended is `waiting for a coroutine that
    ended`. `module` is the starting module (7.2), the location's source that of the function's module. The wait's
    line and whether it is a `wait until` (`BoundStatement.Wait.until`, lowered to `wait next`) are kept in
    `CoroutineFrameLayout.FrameState` and `ModuleStateSchema.FrameState`, not saved; the schema's `Coroutine` keeps
    its declaration line.
47. **Handles and coroutine functions in tools.** A handle's inspection and console text is `<coroutine quests.ask>`,
    or `<coroutine ended>` for a rebuilt shell (amendment 40). A coroutine function's type is `coroutine fn(...)` in
    inspection and in the editor API's `SymbolInfo.type()`.
48. **The script suite reads coroutines through inspection**: `// inspect: <coroutines>` prints each live coroutine
    (`coroutine F from M: STATE at LOC`), and `// expect coroutines:` counts `vm.inspect().coroutines()`. No
    `console/waitRefused` file: `diagnostics/waitInConsoleSnippet` and `ConsoleTest` cover E0313 in a console line.
    Added: `inspection/coroutineHandles`, `watches/inCoroutines`, and `saves/evolution/coroutineMapLoopPastEnd` (a
    restore whose map loop's index is past the end after a key collision drops entries).
49. **Examples:** the coroutine quest with dialogue choices is the new `cutscene/` example (`village.script`: a
    cutscene, a quest waiting until `dialogue.choice` and until the host has slain three wolves, a save after every
    tick checked against the uninterrupted run); `dialogue/quest.script` stays the condition-snippet example it is.
50. **Benchmarks:** the tick and the saves hold 2,000 coroutines rather than 1,000; the existing rows are those
    coroutines could have moved, measured against milestone 9's code in the same session rather than against its
    `benchmarks.md`, once, with the two rows whose forks disagreed run again. `Transaction.emptyWithoutHostArray`
    was 1.166 of milestone 9, +144 B per transaction: every transaction allocated a `SchedulerJournal` and its three
    lists (amends design 7.4). The scheduler now keeps a flag and the clock, tick and next sequence number when a
    journal opens, and makes the journal at the first change of the list, the counts or a coroutine since; a
    compaction records the list only when it drops a coroutine. A transaction that touches no coroutine allocates
    nothing more than milestone 9's, and each change site tests one `boolean` instead of one reference
    (`CoroutineTransactionTest.aTransactionWithoutCoroutineActivityMakesNoJournal`, through
    `Scheduler.journalsMade()`). The transaction rows, run again, are within noise of milestone 9 (1.028 for that
    row); `CopyOnWrite.script`, 1.050 then 1.099 within noise, varies by fork and does not use the scheduler.
51. **An ended frame keeps no arrays** (supersedes amendment 14; implementation review B1). At its end a coroutine
    swaps its slot arrays for empty ones its scheduler holds as instance fields (no static initialiser), and drops
    its result arrays unless it holds a result its owner can still take, then drops them when the owner takes or
    releases it; a restore's ended coroutines get the same shape. A journal's record copies the arrays (an empty one
    stays shared), so a rolled-back end gets them back. What an ended frame keeps is its resume slot, its scheduler,
    its status and numbers: about 128 bytes of heap with compressed references, which the VM size does not count,
    since a handle is not counted; the 8 bytes each place holding a handle is charged stand for it (design 4.1).
52. **Inspection's starting module is optional** (implementation review M4). `Inspection.Coroutine` is a class
    whose `module()` is an `Optional<String>`, empty when no installed module has the frame's starting index,
    rather than the function's module; the suite prints such a coroutine without `from MODULE`.
53. **A coroutine save seed** (implementation review S2). `SaveSeeds` gains a coroutine seed of two modules, saved
    while the owner's starting module is disabled so that an owned child holds its result; `Seed.ofSources` makes a
    seed of several modules.
54. **An end leaves nothing half-processed** (implementation review round 2, B1). `Scheduler.endQuietly` takes the
    frame's live waiters and its owned child before it ends the frame, and the frame drops its slot and result
    arrays before it releases what they held; the waiters of a coroutine that finished in a tick are queued with it
    for the tick, those of one that ended otherwise and a live owned child go to the cancellation stack, which now
    holds coroutines to cancel rather than ended ones whose cascade is pending. A throwable that leaves the tick or
    the cancellations drops the queues: no ended frame references a waiter, a child, a joined coroutine or a slot
    array whatever leaves the scheduler. A live owned child whose owner ends is disowned (`keepsResult`, no longer
    final, is journaled), so that one left over by a throwable drops its result when it finishes. A hook point,
    `RuntimeHooks.CASCADE`, before each cancellation of the work list, lets a test cut a cascade short.
    `VmInvariants` checks the invariant on every coroutine reachable from the VM's state or listed by the scheduler.
55. **The restore oracle runs the restored VM** (implementation review round 2, M1). After the round trip of a
    hostile save, the VM restored again has every module enabled and runs three ticks, a trap allowed, with the
    invariants after each; its save then round-trips again, outside the restore's work budget.
56. **The ended-handle residual is a known limit** (implementation review round 2, S1): about 138.5 bytes of heap
    per ended coroutine a handle keeps, against the 8 bytes the VM size counts (design 14). Moving the run state
    into an object the end drops would leave a shell of 24 to 32 bytes, but adds an indirection to every resume and
    slot access; not done.
57. **A held result stays in the VM size** (implementation review round 2). An end that keeps the result gives back
    the frame's bytes but its result scalars', which leave when the owner takes or releases the result
    (`Scheduler.resultReleased`); `Scheduler.liveBytes`, the walk's root of the coroutines' bytes, counts the held
    results of the live coroutines' owned children.
58. **The recount rebuilds the coroutine counts** (implementation review, targeted round on the round-2 fix, B1). An
    `Error` inside `Scheduler.endQuietly` could leave a module's count of live coroutines off by one for good, since
    the dirty recount rebuilt holders and the VM size only. `HostEntryState.recount` now also runs
    `Scheduler.recountCoroutines`, which zeroes the counts in place (the journal records them first) and counts the
    list's live coroutines; `endQuietly` frees the count and the VM size after the status write, so that before the
    recount a count is at worst one too high, never past the cap. `RuntimeHooks.COROUTINE_END` is reached before and
    after the status write; `VmInvariants` compares the counts with the live list whenever the counts are not dirty.
    Nothing else the scheduler keeps incrementally needs rebuilding (design 3.3).

## After the milestone

1. **Watched objects compared by identity, plainly.** `ValueCapture.isStoredAt` tested identity with a
   compare-and-set that wrote back the value it expected, since Error Prone's `ReferenceEquality` rejects `==` on two
   `Object` operands. It now calls `isSameObject`, a one-line `==` whose `@SuppressWarnings("ReferenceEquality")` is
   the only suppression in main code, on the owner's decision; the `VarHandle` is gone.
2. **The README's examples run in the build.** `ReadmeExamplesTest` (`script-examples`) extracts each fenced `java`
   block of the root `README.md`, compiles it at test time as the body of a method of a class whose nested `System`
   stands for `java.lang.System`, so that the example is compiled unchanged and its output captured, runs it and
   checks what it prints; the coroutine example gets the VM of the embedding example. The README has no other code
   example but the build command.
3. **Coroutines repaired after an error** (design 3.3). An end is a sequence of steps that a second run skips once
   done: the status write first, then the waiters and the owned child taken, the frame released, and the count and
   VM size freed once, while the coroutine is the scheduler's pending end. A throwable inside the steps has them run
   once more; if that fails too, the end stays pending. `HostEntryState.recount`, which follows a non-ordinary
   throwable at the next outermost host entry, first runs `Scheduler.recountCoroutines`, whose repair completes a
   pending end, ends as trapped every coroutine a throwable left in its start (a stack of first runs that only a
   return pops) or running in the list, runs the cancellations left queued (`runCancellations` no longer drops its
   list), and then rebuilds the counts; the walk runs after it. A resume marks its coroutine running inside its
   `try`. A throwable that cuts short the undoing of a failed installation (`VmRuntime.undoInstallation`) leaves the
   VM unusable. `VmInvariants`: between calls, no end pending, no listed coroutine running, every join referencing
   its coroutine. `CoroutineRepairTest` injects an `Error`, once and twice in a row, at every reach of the end's,
   the cascade's and the start's hook points (`COROUTINE_END`, `CASCADE`, `COROUTINE_START`) inside a cancel, a tick
   and a `start`, then ticks to quiescence, `cancelCoroutines`, a save and restore, with the invariants throughout.
4. **A small handle for ended coroutines** (design 4.1, 4.3, 14; option B of the S1 fix). The `Coroutine` handle is
   a separate class, `CoroutineHandle`: the resume slot, how the coroutine ended, and the `CoroutineFrame`, the run
   state, which the resume method keeps working on directly. The start method creates the frame and returns the
   handle (`(CoroutineStarter, P...)CoroutineHandle`); `done()` and `cancel()` moved to the handle and `join` takes
   one (design 5.4 lists the allowlist changes). The frame makes its handle and keeps it in step at every change of
   its status: the handle drops the frame at the end, unless it holds a result its owner can take, and then once the
   owner took or released it; a rollback that undoes an end gives it back. A restore rebuilds a coroutine the save
   names no function of as a handle without a frame. Saves are byte-identical (goldens unchanged); the digests of
   the 105 classes of the coroutine script tests were regenerated, as the start method's descriptor changed.
   Measured: an ended handle keeps 24.0 bytes of heap (128.0 before, the review's 138.5 with its own probe); a
   `start` allocates 208 bytes instead of 184. `CoroutineBenchmark` before and after, the campaign's settings:
   `startWithoutSuspending` 34.35 ± 2.68 and 34.33 ± 0.35 ns, `startSuspendResume` 57.86 ± 0.68 and 61.62 ± 0.56
   ns, `tick` 28,016 ± 1,211 and 26,815 ± 557 ns (within noise). The VM size still counts a handle as 8 bytes, now
   a factor of 3 (design 14). `EndedCoroutineTest` checks that an ended handle keeps no frame, that a held result
   still reaches its owner and then leaves with the frame, that ended handles answer joins and `cancel()` without
   their frames, and that the handle has two references and an `int`; `VmInvariants` checks each handle against its
   frame.
5. **Linear removal from metered maps** (design 4.2, 5.7, 5.14; milestone 9's review, implementation round 2).
   Verified cause: an `i32` key is its own hash, so sequential keys fill one cluster of a metered map's index, each
   at its first slot; the backward shift of Knuth's Algorithm R cannot stop before the cluster's end, since in a
   first-come layout a later entry may still belong before the hole, so each removal of the oldest key scanned, and
   was charged, the rest of the cluster. The metered index keeps each cluster ordered by first slot, then by entry
   number (Robin Hood hashing with linear probing): an insertion takes its place in that order and moves the later
   entries of the cluster one slot on, touching the slots its lookup probed; a removal moves the later entries back
   until an empty slot or one at its first slot, and is charged the entries it moves. The layout is still the one
   inserting the live keys in entry order builds, which is what a restore builds, so charges stay a function of the
   state; lookups, the hash, the save format and the unmetered path are unchanged (no digest, golden, suite
   expectation or `RuntimeChargeAuditTest` bound changed; two treatment texts were reworded). Work of removing
   every key oldest first (lookup probes plus charged steps), 50k, 100k and 200k keys: 78,205,067, 294,113,969 and
   967,771,925 before (2.9, 11.4 and 37.4 s), 112,274, 224,561 and 449,136 after (under 50 ms). Keys chosen to
   collide make one cluster, whose oldest key's removal moves, and is charged, every later one: `n² / 32` steps for
   `n` keys removed oldest first, no more than before. Not changed: a rebuild when the length crosses a power of two
   is charged `3 × cap / 16` steps but walks every cluster, `n² / 2` slots for `n` colliding keys (2^14 such keys:
   about 180 ms per rebuild against about 4,600 steps), in either layout. `MapLayoutTest` compares the index with a
   fresh build whose clusters are sorted, counts the work of removing 20,000 and 40,000 keys oldest first, newest
   first and scattered (at most 4 per key, and at most 2.5 times as much for twice the keys), and checks the charge
   of removing 1,000 colliding keys.
6. **`removeWhere` at 1.83 times Java** (design 4.2; milestone 9's benchmarks, 3.51). Diagnosed with JFR on
   `RemoveWhereBenchmark.scriptInlined`: the predicate is already inlined (a lambda literal argument), so neither a
   call through a function value nor pin or loan bookkeeping costs anything; the time went to `markForRemoval`'s
   read, change and write of a shared `long` word per element (a quarter) and to `removeMarked`'s `swapEntries`,
   which visited every column kind at each kept element (44%). The marks are a `boolean` per element, written with
   one store, and `Columns.compactUnmarked` compacts from the first marked element with one loop per column, copying
   in primitive columns and exchanging in reference columns, which keep the removed elements' counted objects until
   their release. Signatures, generated code, unmetered digests and metered charges unchanged; no inlining of
   function values was needed, so no other member changed. 64.42 to 33.20 µs against Java's 18.1 (3.54 to 1.83;
   milestone 6's 1.25 stays missed); the other collection rows within noise (benchmarks, after the milestone).
   `ColumnStorageTest`'s tests of `removeMarked` (every column kind kept in order, each removed object released
   once, the metered size) cover the new compaction.
7. **Map index builds within their charge** (design 4.2, 5.7; found while fixing note 5). Every build of a metered
   map's index from its entries inserted them one by one, walking a cluster once per entry: for keys chosen to
   collide, `n² / 2` slots against the `3 × cap / 16` steps a rebuild is charged, and a script could repeat it at
   will by adding and removing one key where the length crosses a power of two. `indexEntriesInOrder` now builds
   the same layout in time linear in the index's slots and the entries: it counts the live entries of each first
   slot in the new index, finds how many entries the clusters reaching the last slot wrap into the first ones (laid
   out from slot 0 without wrapping, the layout joins the true one at an empty slot, which the index always has),
   lists the entries grouped by first slot, in entry order within one, in a scratch `int[]` of the length (allocated
   with the new index, before anything changes, R8), and lays them out from the slot after the wrapped ones. The
   layout, the charges and the save format are unchanged (no `limits/` expectation, golden or `RuntimeChargeAuditTest`
   bound changed), so a never-saved VM and a restored one are charged alike. The ping-pong stays: the index's size
   is a function of the length (EB5), and the unmetered map's index, which never shrinks, keeps a size that depends
   on history, so no hysteresis fits; each crossing now costs work in proportion to its charge. Measured with the
   new `RuntimeHooks.MAP_INDEX_WORK` hook (the slots and entries a build visits), four add-and-remove crossings over
   2^10, 2^12 and 2^14 colliding keys, charged 2,304, 9,216 and 36,864 steps: 4,222,976, 67,223,552 and
   1,074,200,576 units before (114 to 1,821 units per charged unit, growing with the length), 122,912, 491,552 and
   1,966,112 after (3.33 at every size); one crossing over 2^14 colliding keys takes about 0.18 ms instead of 180 ms.
   The other index-wide operations: growth keeps the index (nothing to build); a rebuild at a power of two, a
   compaction when the entries are full, a shrink into half the capacity, a copy-on-write copy (`detach`, charged
   its entries' columns) and the layout a restore publishes all used the quadratic build and now use the linear one,
   each charged in proportion (a copy about 5.5 units per charged unit, removals with their rebuilds and shrinks
   about 1.03); `clear` makes an index of 16 slots; the restore's own load index, which finds repeated keys, is
   charged to the restore's probe budget (milestone 7 V9), linear in the save's size; maps have no `removeWhere`.
   Not changed: the allocation budget is prepaid by rows per addition and removal (milestone 8 AL3), so the index a
   crossing allocates, `8 × cap` bytes, and the build's scratch, `4 × length`, are charged a few rows per crossing.
   `MapLayoutTest` counts the work against the steps for the crossings, for four copies and for removing every key
   newest first, at the three sizes.
8. **Failed starts leave the stack of first runs** (design 3.3, 7.4; review of notes 3 and 4: B1, S2, M4). A start
   whose first run trapped stayed on the scheduler's stack of first runs, which only a return popped, so the traps
   a host catches piled up ended frames for the life of the VM. A start now leaves the stack in a `finally` when its
   coroutine ended or its end is pending, keeping only one a throwable left neither ended nor listed, for the
   repair. The repair takes a coroutine off the stack only once its end returned and empties the stack only once
   all ended, and an end is the pending end before its first hook point, so an `Error` inside the repair leaves its
   work for the next one instead of orphaning a coroutine. The new transaction cases found that a rollback kept the
   cancellations an `Error` inside the action had queued, which the rollback's repair then ran against the restored
   coroutines: a rollback, and a restore, now forget the pending end, the stack of first runs and the queue.
   `VmInvariants` checks the stack is empty between calls. `CoroutineRepairTest`'s matrix is {cancel, tick,
   `start`} × {plain, in a transaction} × {end, cascade, start hook points} × reaches 1 to 14 × {once, twice,
   twice and once more in the repair at the next host entry}, 756 cases, a transaction's rollback restoring its
   coroutines exactly; with an `Error` in a transaction's rollback, the VM is unusable; an `Error` at each of the
   hook points a reload and a restore reach while they apply `cancel` answers (allocation, save work and the
   reload's switch: the answers are decided in the matching, so no coroutine hook point is reached) leaves a VM
   rolled back, empty or unusable, then consistent; a reload keeps the ended handles of a list.
   `CoroutineFaultTest` starts 2,000 trapping coroutines from host calls and 50 from ticks.
9. **Map index allocation charged** (design 4.2, 5.7; note 7's open point, confirmed by review). An addition or a
   removal that moves a metered map's length across a power of two allocated a new index, `16 + 8 × cap` bytes, and
   a build scratch of `16 + 4 × length`, but charged the allocation budget only its 4 or 2 rows, the prepayment of
   milestone 8 AL3, which a script defeats by adding and removing one key at the boundary. Such an addition or
   removal now also charges the new index's bytes (`rebuiltIndexBytes`, a function of the new length alone, so a
   never-saved VM and a restored one are charged alike) before anything changes: a refused charge traps with
   `allocation budget exceeded` and leaves the map as it was. The scratch is gone rather than charged: a map that
   replaces its index lists the entries in the old one, as long as the length or longer (a crossing, a compaction
   when the entries are full, a shrink, and a restore, which lends its load index), and only a copy allocates a
   scratch, which its creation charge, three rows per row of `cap(length)`, covers. A VM-wide reusable scratch
   would have needed growing before each build and keeping across them; the old index needs neither. Compactions
   and shrinks stay prepaid by the rows of additions and removals: their triggers depend on the capacity, which a
   restore does not keep, so charging them where they happen would make the charge depend on history. The
   restore's own build is a host operation, outside any share: it charges nothing, as before. Four add-and-remove
   crossings after a warm-up round over 2^10, 2^12 and 2^14 keys allocate 131,328, 524,544 and 2,097,408 bytes of
   index and scratch (the new `RuntimeHooks.MAP_INDEX_ALLOCATION` hook) against 696 bytes charged before; 98,432,
   393,344 and 1,572,992 bytes against 99,128, 394,040 and 1,573,688 charged after. No recorded expectation changed
   (`limits/` suite files, goldens, `RuntimeChargeAuditTest` bounds, unmetered digests); the metered map benchmarks
   were not rerun, as only an operation at a power of two charges more. `MapLayoutTest` checks the charge against
   the bytes for the crossings, for copies, for a compaction and for removing every key; `MapIndexAllocationTest`
   traps an addition and a removal at 1,024 entries on a budget of 2,048 bytes, then checks the map unchanged and
   `VmInvariants`.
