# Milestone 10: Coroutines — reviews

## Design and plan review, round 1

One reviewer with fresh context reviewed both documents against the brief, pointed at the transformation, saved
frames, and ends, cascades and transactions. Findings: 6 blockers, 10 should fix, 4 minor; all addressed in
`design.md` and `plan.md`.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | Moving borrowed counted scalars (loop elements, parameters) into the frame releases counts no one retained. | Every counted frame variable owns its count: start retains parameters, resume reloads them into owned pool locals, suspending loops retain their element per iteration (design 4.1, 4.3); tests in step 2. |
| B2 | "In scope" live sets include counted locals R5 already released (null slots). | Live = in scope and not released by R5 (`LastMentions`), still syntactic (4.2, 4.3); `releasedLocalNotSpilled`. |
| B3 | The VM reaches states the reader rejects (self-join, join cycles, `+∞` deadline). | Self-join traps `invalid argument`; cycles and `+∞` accepted; NaN and negative waits are `wait next` (2.3, 6.3); `ReachableStatesRoundTripTest`. |
| B4 | Map loops index entries including removed ones; saves keep live ones only. | A suspending map loop over a map with removed entries holds a compacted copy (`MapStorage.compactedCopy`), so its index is the live ordinal (4.4); tests in steps 2 and 5. |
| B5 | Matching fingerprints with other saved layouts, double owners, joins to ended entries undefined. | Saved frame variables and live sets must equal the current function's; at most one owner, exactly one for status 2; joins to ended entries are satisfied joins (6.1, 6.3); hostile rows. |
| B6 | Rollback cannot restore a list compacted in place; `join` and `takeResult*` not journalled. | Scheduler journal: list array copied on first change, every frame-mutating method journals; rollback releases then writes back (7.4). |
| S7 | A resume method `(CoroutineFrame)int` as slot target contradicts `FunctionSlot`/`SlotTarget`. | Start method has its named-function slot; the resume slot (kind 4) uses the named-method factory, target `(FunctionValue, CoroutineFrame)int` (4.1); step 1 checks `SlotTarget`, `ReloadSwitch`, `retire`. |
| S8 | A waiter of a disabled module is never resumed after its child ends. | Satisfied join, resumed at the first tick after enabling; encoded as a join to an ended entry (3.2, 3.3, 4.6, 6.1). |
| S9 | Cancelled waiters accumulate; sorted insertion is quadratic and uncharged. | Append, sort once at the end (charged), mark and purge when the list doubles (3.3). |
| S10 | Ended frames keep arrays, waiters and unreachable results. | An ended frame is cleared; a non-owned result is released at finish; status 2 only for owned children (3.3, 6.1). |
| S11 | An `Error` leaving a resume, start or tick leaves a frame "running". | Ended as trapped in `finally`, tick state restored, recount via the dirty flag (3.3); `RuntimeHooks` test in step 3. |
| S12 | Reload rollback and `reset` with a pending owned child undefined. | Reload rollback opens the scheduler journal; `reset` cancels its owned child (6.4); tests in step 5. |
| S13 | `x = wait f()` to any place loses indices; `+=` unaddressed. | Only a `var` local; other places and compound assignments are E0313 (2.3). |
| S14 | Recount learns about frames only in step 4; transactions unaware before step 4. | Recount roots moved to step 2; transactions touching coroutines refused until step 4 (plan). |
| S15 | Print comparison cannot catch count or journal errors. | Runner checks `VmInvariants` with a recount after every `// advance:` and file end; pin-depth assertion under the borrow checker (4.3, plan). |
| S16 | Clock and tick unvalidated; one shell per input byte is heavy. | Clock finite and ≥ 0, tick in [0, 2⁶²); shells created lazily from an array of nulls (6.1, 6.3). |
| M17 | Polling cost of `wait until` unstated; `wait 2;`. | Cost and next-tick visibility of raises stated (3.1); `wait 2;` is E0312 with a hint: no implicit conversions (2.3). |
| M18 | "At most once per tick" false for cascades. | Corrected with the bound `1 + j` (3.2). |
| M19 | Direct lambdas' capture snapshots can span a `wait`. | Registered as frame variables (4.2); `directLambdaAcrossWait`. |
| M20 | Rollback order unstated. | Release what is held now, then write back, as `Transaction` does for cells (7.4). |

## Design and plan review, round 2

One reviewer with fresh context reviewed both revised documents, pointed again at the transformation, saved frames,
and ends, cascades and transactions. Findings: 3 blockers, 9 should fix, 3 minor; all addressed.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | The reader does not check a frame's wait against its state's form (NPE, wrong result arrays, leaks). | Each state has a form byte (and the callee for `wait f()`); the reader matches wait, owner, callee and result type (6.1, 6.3); hostile rows in step 5. |
| B2 | A `reset` state 0 and an owned join to a `()` child that finished are reachable but rejected. | State 0 accepted (parameters, form 0); owned join to a status-0 entry accepted for a `()` callee (6.1, 6.3); `ReachableStatesRoundTripTest` rows. |
| B3 | The compacted map copy costs a metered never-saved run what a restored run does not pay. | No copy: maps held by a retain; the writer translates the entry index into its live ordinal, a frame-variable role in the schema (4.4, 6.1). |
| S4 | The resume itself changes collections in place before any journalled method runs. | The scheduler journals a frame before invoking its resume (7.4); the `grow` case in step 4. |
| S5 | Hostile loop indices (−5, `Integer.MAX_VALUE`) pass the header test. | Loop index roles; the reader checks `0..length` of the held collection (6.1, 6.3). |
| S6 | R5 releasing parameters contradicts "parameters in every live set". | In a coroutine, R5 never releases parameters before the body's end (4.2, 4.3). |
| S7 | `CollectionLoops.lowerBody` copies only read scalars; spills write all. | A suspending loop copies and retains every scalar of its element and key (4.3, 4.4). |
| S8 | A cascade can release a running child's frame under its feet. | Cancelling a running frame, directly or by cascade, only sets the flag (2.5). |
| S9 | A cascade resumes a waiter whose module's share is spent, which then traps. | "Held" covers disabled and blocked; such a waiter becomes a satisfied join (3.2, 3.3). |
| S10 | Caps and shares keyed by the function's module let a mod exhaust another's. | Keyed by the starting module, recorded in the frame and saved (4.1, 6.1, 7.1, 7.2). |
| S11 | Per-entry questions clash with load cascades and repeat per coroutine. | One question per function; answers applied together; cascades once, skipping ended entries (6.4). |
| S12 | Unsound committed intermediate steps. | Step-1 refusal of counted/compound frames and `wait` in `for`/`match`; held results in the recount in step 3; scheduler changes refused under a reload journal until step 5; cap and allocation charge in step 1 (plan). |
| M13 | An `Error` mid-cascade leaves waiters of a cancelled frame saved as satisfied joins. | Ends skip ended waiters; such waiters are cancelled at the next tick; status 3 keeps the distinction in saves (3.3, 6.1). |
| M14 | Departures from M6, M8 and M9 promises unlisted. | Listed in 13. |
| M15 | Named helpers do not fit (`compactedCopy` private, `releaseContents(Counted)`); host bridges. | `compactedCopy` dropped with B3; new `Counted.releaseAll(Object[])`; no host bridge for coroutine functions (4.1, 4.3). |

Blockers remained after the second round; the owner's instruction from the milestone 8 gates was applied (fix, then
review that part only).

## Design and plan review, targeted round on saved coroutines

One reviewer with fresh context reviewed the saved form of coroutines (design 3.2, 3.3, 4.1, 6, 7.2 and plan step 5).
Findings: 3 blockers, 3 should fix, 2 minor; all addressed.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | On a matching fingerprint, forms, callees and roles are not compared; an import change keeps the fingerprint. | The whole description must equal the current one, else malformed; form-3 callees' names and result types are in the fingerprint text (6.2, 6.3). |
| B2 | With a differing fingerprint, nothing ties the saved description to the function type. | Code-independent well-formedness rules: parameters first and in every live set, roles, loop indices and their held variables (6.3). |
| B3 | Sequence numbers given at `create` differ from list order; nested starts reorder joins after a load. | The number is given when the frame joins the list (4.1); the program is a `ContinuationTest` case. |
| S4 | A dropped starting module whose function survives is undefined. | As X8: its coroutines load cancelled with the cascade; a renamed one's follow the rename (6.4). |
| S5 | Sort and purge charges depend on waiters the save drops. | Marked waiters dropped uncharged; only the sort of live waiters is charged (3.3); metered `ContinuationTest` row. |
| S6 | A snippet has no starting module; a global snippet cannot name a coroutine function. | A module-scoped snippet's module starts it; global snippets cannot name one; examples use `vm.console("quests", ...)` (3.1, 7.2, 8). |
| M7 | A map ordinal checked on the saved map can exceed the length after X7 drops entries. | Stated safe: the header ends on `index >= length` (6.3). |
| M8 | Completeness of statuses unstated. | Cited SP1: no running frame or set flag at a save (6.1). |

The design was not reviewed again, as at the milestone 8 gates; the implementation review probes hostile saves and
continuation after a round trip.

## Implementation review, round 1

One reviewer with fresh context reviewed the implementation of the whole milestone, with adversarial probes on
ownership across suspension, saved coroutines, and limits, faults and transactions. Findings: 1 blocker, 1 should fix,
2 minor; all addressed.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | An ended coroutine a handle keeps holds its slot and result arrays, which neither the VM size nor `maxCoroutines` limits: 400 `i32` locals cost about 1,777 bytes of heap per handle charged 8. | At its end a frame swaps its slot arrays for empty ones its scheduler shares and drops its result arrays unless its owner can still take the result; a rollback restores them; an ended frame is a constant object of about 128 bytes (amendment 51); `EndedCoroutineTest`, through public accessors of the internal `CoroutineFrame`, since a test class in the `support` package would open it to script class loaders. |
| S2 | The hostile-save seeds have no coroutines: mutation, truncation and fuzzing never reach the coroutine section. | A coroutine seed of 530 bytes: joins, a map loop after a removal, a range loop, `wait 3.0`, an ended child holding its result, handles to a finished and a cancelled coroutine (`SaveSeeds.coroutines`); the three tests pass on it. |
| M3 | Language 13.5 says a tick resumes each coroutine at most once; joins allow `1 + j`. | 13.5 reworded with the bound. |
| M4 | Inspection names the function's module as the starting module once that module is not installed. | `Inspection.Coroutine.module()` is an `Optional`, empty then (amendment 52); `CoroutineInspectionTest`. |

Found sound: saves restored at every tick matched a never-saved VM, unmetered and metered; about 2,500 byte mutations
and every truncation of two coroutine saves gave no failure; `maxCoroutines` exact; rollback byte-identical.

Not probed: cancelling from an event handler, a failed reload, a changed parameter type, cascades over thousands of
waiters.

## Implementation review, round 2

One reviewer with fresh context reviewed the round-1 fix, targeted at what an ended coroutine keeps and at every way a
frame ends. Findings: 1 blocker, 1 should fix, 2 minor; the blocker and the minors fixed, the should-fix recorded as a
known limit.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | A finished coroutine keeps its waiter list when a throwable cuts a tick short: only the resume of its waiters took the list. Probe: 1,000 waiters of a coroutine whose tick an `Error` left kept a list of 1,024; 100 cycles added 13.3 MB of heap. The same by code reading for a cascade cut short, and for a budget trap leaving a tick that grants no shares. | By construction (amendment 54): an end takes the live waiters and the owned child from the frame first, drops its slot arrays, then releases what it held; the waiters and the child go to the scheduler's work lists, which a throwable drops. A child whose owner ended no longer keeps its result. `VmInvariants` checks that every ended coroutine reachable from the VM's state or listed by the scheduler references no waiter, joined coroutine or slot array, and has result arrays only while it holds its result. `CoroutineFaultTest`: an `Error` leaving a tick, and an `Error` cutting a cascade short (a new hook point, `RuntimeHooks.CASCADE`), before a waiter and before an owned child. |
| S1 | An ended coroutine kept by a handle weighs about 138.5 bytes of heap against the 8 bytes the VM size counts, about 17 times (a one-element list 2.3 times, a cancelled subscription 8.3 times). | Recorded as a known limit (design 4.1 and 14, the `maxVmSize` Javadoc of `ResourceLimits`, language 13.5), with the fix not taken: the run state in a separate object the end drops, leaving a shell of about 24 to 32 bytes (amendment 56). |
| M1 | The restore oracle never runs a restored VM: restored coroutines never resume under the hostile-save tests. | `RestoreOracle` enables every module of the VM restored again, runs three ticks with the invariants after each, then checks that its save round-trips (amendment 55); every hostile-save test passes. |
| M2 | Design 3.3 says waiters are cleared at an end as if at every end. | Reworded with the fix: every end clears them by construction, and what a throwable leaves in the work lists (3.3). |

The reviewer also asked whether a finished owned child's result is counted while its owner holds it: it was not, the
end giving back all the frame's bytes. The result's scalars now stay in the VM size until the owner takes or releases
them, and the walk of the VM size counts them through the owner (amendment 57); `EndedCoroutineTest`.

Found sound: every way a frame ends; rollback byte-identical over repeated transactions; the coroutine seed reached
and restored.

A blocker remained after the second round; the owner's instruction from the milestone 8 gates was applied (fix, then
review that part only).

## Implementation review, targeted round on the round-2 fix

One reviewer with fresh context reviewed the round-2 fix. Findings: 1 blocker, 0 should fix, 1 minor; both fixed.

| Id | Finding | Resolution |
|----|---------|------------|
| B1 | A stack overflow inside `Scheduler.endQuietly`, after the count was freed and before the status changed, left the coroutine live but uncounted; its later end freed the count again, so its module could start past `maxCoroutines` for good (probe: `started past cap 4: 5`). The dirty recount never rebuilt the scheduler's per-module counts. | The recount rebuilds them from the live coroutines, and an end frees the count only after its status changed (amendment 58); `VmInvariants` compares the counts with the live list; `CoroutineFaultTest` injects an `Error` before and after the status write and checks the counts and the cap. The rest of the scheduler's incremental state was checked and needs no rebuild (design 3.3). |
| M2 | The Javadoc of `runCancellations` said an orphaned child ends at its next resume. | Reworded: it runs on unowned and drops its result when it finishes. |

Found sound: waiters dropped by an error are cancelled or resumed at the next tick; an orphaned child stays
cancellable and exact in counts and size; results are taken or released exactly once, rollback included; held-result
bytes are exact through save and restore.

Not probed: errors injected at `start` and inside `cancelInstallation`, whose cleanup in `VmRuntime` (about lines 802
to 803) stops on any `Error`, older than this milestone.

The fix was not reviewed again, as at the milestone 8 gates.

## Review of the fixes after the milestone

One reviewer, fresh context, one round with probes on the follow-up commits (plan, "After the milestone", notes 1 to
7): the small handle for ended coroutines, the repair of coroutines after an error, the metered map index, the
`removeWhere` compaction, the identity comparison of watched objects and the README test. 1 blocker, 2 should fix,
1 minor; all fixed (notes 8 and 9). The fixes were not reviewed again.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | A `start` whose first run trapped never left the scheduler's stack of first runs, so ordinary traps piled up for the life of the VM, holding ended frames no limit counted. | A start leaves the stack on every exit; `VmInvariants` requires it empty between calls (note 8). |
| S2  | An `Error` during the repair itself could orphan a coroutine whose start was cut short; it was later resumed and left holder counts and the VM size wrong. | The end is pending before its first hook point and the repair clears a stack entry only after that end returns; the injected-error matrix (756 cases) includes errors during the repair (note 8). |
| S3  | A map add or remove crossing a power of two allocated a new index and a build scratch but was charged a few rows. | The new index is charged before anything changes; the scratch is no longer allocated (note 9). |
| M4  | No test pinned what an `Error` during a transaction's rollback does. | Tested: the VM is unusable, as TX8 says (note 8). |

The transaction cases added for S2 and M4 exposed one more defect, fixed with them: a rollback kept the cancellations
an `Error` inside the transaction had queued, and the repair then cancelled coroutines the rollback had restored.

Found sound: a restored VM equal to the never-saved one byte for byte over six randomised seeds with handles in
lists, maps, struct fields and lambda captures (about 60 restores and 115 rolled-back transactions each); the map
index, iteration order and lookups against an independent reference over 336,000 checks, with charges identical
across more than 100 restores; `removeWhere` against a reference over 693 runs per mode; the single suppression in
main code and the README test.

Not probed: errors during a restore's or reload's cancel answers and disabled modules under the repair (tests were
added for the first afterwards, note 8); equality of `removeWhere`'s metered charges with the code before the fix.

## Open after the fixes

- `CopyOnWrite.script` is slower than in milestone 8 and varies by fork; the cause is unconfirmed (it needs `perf`).
- `removeWhere` is 1.83 times the Java loop: within milestone 9's 2.0, over milestone 6's 1.25.
- Ten unchanged watches add about 218 ns to a host call, over milestone 9's limit of 104 ns.
- A tick over 2,000 suspended coroutines is 34 times a hand-written Java state machine (no threshold was set).
- Adding and removing one key at a power-of-two size of a metered map rebuilds its index each time; each rebuild is
  charged in full, in steps and in bytes.
- No test raises a real out-of-memory error; every error test injects one at a hook point. The injected-error matrix
  cannot make a rollback's own repair throw, since that repair has nothing left to do.
- The benchmark thresholds missed in milestones 4 to 8 (their `benchmarks.md`) were not revisited.
- The fixes of the last review round of each phase were not reviewed again.
