# Milestone 7: reviews

## Design review, round 1

Reviewer: one fresh-context agent, given the brief and the design at `9df7fea`; it read the runtime code its claims
rest on (`EventRegistry`, `Subscription`, `FunctionSlot`, `FunctionValue`, `MapStorage`, `VmRuntime`) and ran probes on
a copy of the worktree (31 nested two-variant enums compile, install and run). Verdict: **5 blockers**, 11 should
fix, 13 minor. The owner decided B1 to B5 (the reviewer's changes), the four cuts of S16, S12 (Java-typed host
variables are bindings) and question 1 (capacities stay out of the state). All findings are addressed in design.md;
none is rejected. Five are resolved otherwise than, or more precisely than, proposed: B5, S11, m18, m20 and m21, as
their rows say.

| #   | Finding | Resolution |
|-----|---------|------------|
| B1  | Values were encoded as a flat list of a type's leaves, which is exponential in nested sum types (31 nested two-variant enums compile), so a tiny file or legal code could exhaust memory. | 4.3 FMT4: recursive column sequences that descend only into variants some value selects; FMT5: no leaf list on either side, an explicit work list, allocation that follows the data; X5: conversion plans per (saved type, current type) pair. 16.1 and 16.5: 31 nested sums, with a list of a million elements in the hostile case. |
| B2  | Nothing checked that a referenced object's type and kind equal the reference's static type, so a file could hand a map to a list position or a function value of another type. | FMT6: each type once in the schema, so type equality is index equality; FMT8 and V11: a reference's static type equals its object's, the object's kind agrees, a function value's function has the leaf's function type (objects, constants and unavailable values). 16.5: three hostile cases. |
| B3  | Subscriptions and registry lists were not validated: an active subscription missing from the lists made a later `cancel()` throw `AssertionError` in `FunctionValue.removeHolder`, and `EventRegistry.remove` ignores entries it does not hold. | V10: every active subscription listed exactly once, under its own event; every listed one active; handler type, owner and dispatch order checked; registries built from the lists alone. 16.5: seven hostile cases. |
| B4  | Lambdas bound by ordinal first, so inserting a lambda rebound every later saved value to its neighbour of the same type, silently. | B2 (7.2): the lambdas of one enclosing function bound as one assignment: exact by fingerprint and whole function type (equal fingerprints paired by rank), then substitution among unmatched lambdas of the same type and captures, never two saved identities on one lambda; the same for `on` handlers. `LambdaSubstituted` carries `unique`; `DEFAULT` accepts only unique ones; restore and reload return a report of every accepted substitution (9.6, 13.1). 16.3: insertion, edit, ambiguous and handler cases. |
| B5  | Slots and call sites were kept when type names matched, so a Java-held value whose captured or parameter layout changed ran new code on stale columns. | 7.3: a deep layout fingerprint per function signature, captures and variable; 11.2: slots, call sites, cells and bridges kept only when it is unchanged, others retired with `function unavailable`. The reviewer's static HR6 condition is moot: the code-only path is gone (S16b). 16.4: a Java-held callback capturing `List<Damage>` and a struct-parameter value across a layout change. |
| S6  | Reload rollback used `cancelInstallation`, which goes by installation number and so also cancelled the module's earlier subscriptions. | 11.5: the journal holds each registry's entry array and subscription counter; rollback cancels only entries at or above the counter or whose handler slot is new, and restores the counters. 16.4 test. |
| S7  | The reload journal was not enumerated, and the byte-equality test contradicted the accepted exceptions. | 11.5: a table of every mutable holder (call sites, slot targets and identities, root cells, registries and counters, `modulesByName` and `InstalledModule`, `installations`, definitions and dependant registrations, `pathValues`, struct-global bridges and `GlobalEntry`, generator, host variables). 16.4: byte equality for initialisers without effects, plus one test per documented exception. |
| S8  | A kept slot kept its old identity (final `FunctionSlot.identity`), so a save after a substituting reload wrote a stale identity; `rebind` and `unavailable` were unspecified for reload. | 11.2: a kept slot takes the identity it binds to, journaled; rebound and unavailable slots retarget the old slot. 16.4: reload with substitution, save, restore under a fail-everything migration, no mismatch. |
| S9  | Handlers ran in phase 3 against variables not yet initialised, and the reload initialiser order was wrong. | 10.1 and 11.5 phase 3: per module in dependency order, its new initialisers, then its handlers and subscriptions at their positions. 16.4 test. |
| S10 | Host code could change modules or definitions during phases 2 to 4, outside the journal. | SP3: `load`, `install`, `reload`, `restore`, `define*`, `permitReplacement`, `HostArray.bind`, `setLength` throw `IllegalStateException`; calls, raises and reads allowed. 13.3; 16.4 tests each. |
| S11 | Rebuilding map indices from hostile colliding keys is quadratic; section 14 claimed linear time. | V9: a probe budget of 64 probes per input byte, `InvalidSaveException` when exceeded (simpler than a `KeySort` pass, 18). 14 corrected; 16.5: 2^17 colliding keys with a time bound. |
| S12 | Host variables of Java types were saved, against the brief's "bindings cannot be saved". | Decided: script-value host variables saved by path and type; Java-typed ones are bindings, the host's value kept, name and type checked (3.1, 9.2); no opt-in; question 24.2 open to overrule. |
| S13 | Ordering rules contradicted each other (registry lists, host arrays, schema order), and the checking sink dropped the references it needed. | 4.4: types in pre-order; 4.7: registry lists by event schema index, the event index in each; 4.9: host arrays by name; 6.3: the checking sink keeps references; reader-side canonical enforcement dropped (S16c), and what the reader relies on (dispatch order, event order, backward references) is validated (V7, V10). |
| S14 | The round-trip pass lost host bindings and fixture state, and its opt-outs and cost were unspecified. | 16.6: bindings re-declared with the same fixture instances, fixture codecs resolve by id, opt-out categories listed, cost measured in the plan's first step with a fallback (23). |
| S15 | The restore threshold mixed state decoding with module installation. | 17: `restoreState` gated, `restoreInstall` reported with the fixed cost per module. |
| S16 | Scope too large: restore rollback, two reload paths, reader-side canonicity, two continuation tests. | All four cuts: restore has no rollback and a failed one leaves the VM unusable (10.3); one reload path, the code-only one left to M9 (11.4, 19), latency reported without threshold (17); the reader validates, the writer is tested for determinism with a new hostile-input oracle (4.10, 16.5); `RandomContinuationTest` folded into `ContinuationTest` (16.2). |
| m17 | Not saving capacities departs from M5 16's promise that M8 charges allocated array bytes. | 19 (constraint on M8: charge observable sizes) and 20.2. D4 argues operation by operation that no observable behaviour depends on capacity. |
| m18 | A function value's immortal flag was trusted from the file. | 4.5: not in the file at all, derived from the current capture layout (simpler than rejecting and fixing it up); saturated values and frozen copies load mortal with exact holders, unobservable since values are immutable. Departure in 20.2. |
| m19 | Only the current installation's empty constant was recognised, and the loader's constant was unspecified. | 4.2: a storage flag marks every installation's empty constant; the loader uses one VM-wide immortal empty storage per shape. |
| m20 | Codec versioning, allocation and side effects were unspecified. | 8.1: codecs version their own bytes (no aliases, 18); allocation in `read` and side effects are the host's responsibility, outside V2's bound. |
| m21 | The restore journal did not cover host array contents. | With no restore rollback (S16a), documentation only: K8 and 10.3 say a failed restore leaves the host's arrays overwritten. |
| m22 | Cancelled subscriptions carried event and owner, so they raised spurious mismatches; no factory made a cancelled marker. | 4.5: a cancelled one has no event or owner; 4.6: a cancelled-marker factory; X8: never `EventMissing` or `ModuleMissing`. |
| m23 | Unavailable values were saved with captures that can never be read. | 4.2: a reference to their function only; loaded without captures. |
| m24 | `replace` and `convert` were ambiguous for record-mapped struct host variables. | X9: scalar host values only; compound state through `reset` or an exported function. |
| m25 | V2's allocation factor depends on the current code's widest type. | V2 states it; 16.5 chooses test modules accordingly. |
| m26 | The mutation oracle failed under `DEFAULT`, which accepts substitutions. | 16.5: every hostile case runs with a migration that fails on everything. |
| m27 | The lambda fingerprint algorithm was not frozen. | 4.11: frozen with format 1, pinned by golden files; a change is a compatibility event. |
| m28 | After a restore, installation numbers no longer follow installation order. | 10.2: stated, and M6's cancellation, dependants and attribution checked not to rely on it. |
| m29 | Module-scope snippets (M9) link private cells a reload replaces. | 19: a reload must invalidate them; the switch point covers only publications. |

## Design review, round 2

Reviewer: one fresh-context agent, given the brief, the design and this file at `cd9d02b`; it compiled the worktree and
ran one probe (an engine struct of a record without components, 1,000,000 elements in a `List`). Verdict: **0
blockers**, 9 should fix, 12 minor; the design phase passes once they are addressed. All are addressed in design.md
and none is rejected; the design cites them as R2-S1 to R2-S9 and R2-m1 to R2-m12. Where the reviewer offered two
changes the simpler is taken (R2-S8, R2-S9, R2-m8); R2-m11's second case is resolved by a rule of this design's own.

Round-1 blockers:

- **B1** closed; round 2 added the zero-width case: a fieldless struct costs one byte per value (R2-S1).
- **B2** closed; round 2 added the check of a file's capture lists against the binding (R2-S3).
- **B3** closed; round 2 defined subscriptions in the reload round trip: passed by identity, handlers journaled (R2-S2).
- **B4** closed; round 2 added enclosing lambdas without values or slots (R2-S4) and renamed functions (R2-S5).
- **B5** closed; round 2 made the deep fingerprint cover the physical capture layout (R2-S6).

| #      | Finding | Resolution |
|--------|---------|------------|
| R2-S1  | A struct without fields (a legal engine struct, or one a file claims) costs 0 bytes per element, so a tiny file could make the loader allocate `n × current width`. | FMT4: a fieldless struct writes one `0` byte per value; V4: a fieldless struct is malformed unless the restoring engine has an engine struct of that name without components; V12: the byte must be 0. 16.5: a zero-field `combat.Damage` with 2^32-1 elements. |
| R2-S2  | The fate of `Subscription` objects in the reload round trip was undefined: rebuilt ones made `cancel()` a silent no-op, kept ones had an unjournaled handler, and rollback withdrew pre-existing subscriptions rebound to new slots. | 11.2, 11.4: subscriptions pass by identity in every registry; phase 2 sets each handler to its rebuilt value, journaled (11.5 table); phase 3 adds declared handlers only; rollback restores handlers and withdraws only subscriptions created after the journaled counters. 16.4: cancels through a VM-held handle and a Java-held frozen copy; a failed reload keeps a rebound pre-existing subscription. |
| R2-S3  | A file's capture lists were never checked against the binding, so a forged fingerprint could bind a value with a missing reference capture and crash generated code. | B4: saved and current captures must be equal as sets of names, else `FunctionMissing` (`captures differ`); a type difference converts by 9.1, asked as `FieldTypeChanged` on the lambda. V11: only lambdas declare captures; `f = 1` only for functions with a constant; `f = 3` malformed. 16.3 and 16.5 cases. |
| R2-S4  | Lambdas inside a lambda with no saved value, or inside an inlined or direct lambda, never bound, even with identical code. | B2: every enclosing identity the schema lists takes part in its parent's assignment; candidates are all current lambda literals; a value binds only to one with a slot. 4.4 and 7.3 list every lambda literal. 16.3: a curried factory and a value lambda inside an inlined lambda. |
| R2-S5  | Renaming a function stranded every saved lambda inside it; type renames did not say what happens to methods and operators. | B1: `FunctionMissing` is asked for enclosing named functions saved lambdas need; B6 and 9.5: `rename` accepted for a named function, method or operator, its lambdas following; B1 and 9.4: a type rename renames its methods and operators. 16.3 row. |
| R2-S6  | The deep fingerprint might not cover capture order, so a substituted lambda with reordered captures kept its slot and read Java-held captures at the wrong positions. | 7.3: the capture part covers the physical layout (per kind, ordered names, deep layouts, counted flags), so a reorder retires the slot. 16.4: a Java-held lambda whose two reference captures swapped. |
| R2-S7  | The redefinition switch point was invalidated only at commit and not journaled, so snippet handles made in phase 3 survived a rollback linked to released cells. | 11.5: invalidated in phase 2 when a publication changes and again on rollback; journal row; 11.2 row. 16.4: a snippet evaluated in phase 3, the reload fails, the handle works on the old definitions. |
| R2-S8  | The probe budget counted probes, not comparisons, so colliding long keys with a common prefix ran for hours. | V9: each probe costs 1 plus the key units it compares (bytes for struct keys); the rebuilt index's load factor is at most 0.5, as at run time. 16.5: colliding keys with a 1,000-unit common prefix. |
| R2-S9  | A file could write a host variable the host now declares read-only, or a constant. | 9.2 and 14: a saved host variable binds only to a current writable one of a script-value type; otherwise `HostVariableMissing` with reason `now read-only` (the record gains `reason`). 16.3 and 16.5 cases. |
| R2-m1  | "Unusable" after a failed restore missed raise proxies, function handles and `VmRandom`, and named no mechanism. | 10.3: one flag checked in `HostEntryState.enter` and explicitly in `Vm`, `GlobalVariable`, `HostArray`, `VmRandom`, covering handles obtained before `restore`. 16.4: one call of each kind. |
| R2-m2  | After a restore the `installations` counter was unspecified, so a later `load` could reuse number 1. | 10.2: set to the highest position. |
| R2-m3  | Counts above the storages' maxima were accepted, and `MapStorage.emptyIndex` loops past 2^30 entries. | V2: lengths above `maximumLength()` and counts above `maximumEntries()` malformed; varints decoded unsigned into `long`, `n × width` in `long`. 16.5 cases. |
| R2-m4  | The numbering of events met only in registry lists was unstated. | 4.4 and D1: events in engine declaration order. |
| R2-m5  | D3 and the goldens need codecs to be idempotent, not only deterministic. | K2: `write(read(bytes))` gives `bytes` back, a codec obligation; risk 23. |
| R2-m6  | The VM-wide empty storages did not carry `isEmptyConstant`, so a restored VM would write them as objects. | 4.2: they carry the flag. |
| R2-m7  | 9.2 offered `replace` and `reset` for fields of types X9 and X4 cannot serve. | X4: a field of a sum, function or `Subscription` type accepts only `fail` and needs a default in code. 16.3 case. |
| R2-m8  | The golden rule confused a state change (math, compiler) with a format change. | 16.3: golden scripts build their state from literals and integer, string and collection operations only. |
| R2-m9  | Install checks and HR3 threw at the first difference, apart from the collected mismatches; a converter's exception was unspecified. | 10.1, HR3: every difference in one `DefinitionsChangedException`, before matching; X10: a converter's exception is `ValueRejected`. |
| R2-m10 | Reload holds about twice the state, and `ReloadBenchmark` reported time only. | 11.4 states the memory; 17 reports allocation too. |
| R2-m11 | Ranks over referenced lambdas only can shift; two saved lambdas with the same single candidate were both "unique". | B2: the rank shift is stated as harmless; a candidate claimed by several saved lambdas makes their substitutions ambiguous, paired by source order. |
| R2-m12 | Coroutine frames can be cyclic, so they cannot be post-order objects of kind 4. | 4.5, 4.11, 19: kind 4 stays reserved; M10 writes frames as `COROUTINES` entries referenced by index. |

Checked and not reported: round 1's S6, S9, S10, S11 and S12 resolutions are sound apart from R2-S2, R2-S7 and R2-S9;
D4 (capacities and removed map entries are not state) was verified against `ColumnStorage` and `MapStorage` (growth,
compaction, `collection too large`, iteration order, loans and pins) with no observable difference; the reader-side
canonicity cut and its oracle are sound apart from R2-m5 and R2-m6; reload preserves Java identity, host arrays, the
generator and pins; no leftover of a removed concept remains; the milestone fits about 13 large steps.

## Plan review, round 1

Reviewer: one fresh-context agent, given the brief, the design, this file, the plan at `e8f024e`, the standing agent
brief and the M6 plan; it checked every class the plan names and ran one probe (`ScriptSuiteTest`: 7.05 s of class
time over 1,781 script files). Verdict: **1 blocker**, 12 should fix, 10 minor. All are addressed in plan.md and none
is rejected. The owner decided S4 (the round-trip check and the hostile-test split), S10 (thirteen steps), S7, m1, m6
and m8; elsewhere the reviewer's change is taken as written. m1 also edits design.md: one bullet, "Trap text", added
to 20.2.

| #   | Finding | Resolution |
|-----|---------|------------|
| B1  | Most of 9.2's evolution rows never went through `restore` or `installReload`, so "one mechanism for both" was untested. | Step 5 creates `SchemaEvolutionTest`: every non-function row and column of 9.2 through `vm.restore` (default outcome word for word, each accepted resolution, `reset` running the initialiser, a renamed variable's initialiser not run, X8) and 16.3's named non-function cases. Step 6 adds the function rows. Step 8 runs every row except the restore-only ones (host variables, codecs, host arrays) through `installReload` with the same outcomes. Traceability rows 9.2, 9.3, 9.4, 16.3 and the brief's row fixed. |
| S1  | The interim binding left out B4, opening R2-S3's hole in steps 4–5. | B4 is part of the interim binding from step 4 (interim rules, step 4's Design, `CaptureCheckTest`); step 6's deliberate break catches its removal; R2-S3 traced to steps 4 and 6. |
| S2  | `parse` has no engine, yet step 3 gave it engine-dependent checks. | Refinement 4: `parse` does the file-only rules; `restore`'s phase 1 does V4's engine-struct rule (`InvalidSaveException`), V6's lookups and every X and B mismatch. 16.5's hand-written files are split into "rejected by `parse`" (step 3) and "rejected by `restore`" (step 5); the API and exceptions tables say `restore` may throw `InvalidSaveException`. |
| S3  | Fixture codecs came in a later step than the save directive that needs them. | Fixture codecs move to step 7, with the save directives. |
| S4  | The build-time budget did not fit the measured suite time, and the round-trip pass's cost was measured late. | Refinement 10 (owner): the suite round-trip check saves at the end of each file and at free pauses, restores into a fresh VM with the same `CompiledModule`s and fixture instances, checks `VmInvariants`, saves again and compares bytes; it replaces design 16.6's second run, with continuation proved by `ContinuationTest` and the directive. It is built and measured in step 7 (target 6 s, share set from the measurement, end-of-file only as the fallback). Refinement 11: every offset through `parse`, a seeded sample through `restore` (64 per save; 500 of the fuzz inputs). The schema agreement check runs inside the existing suite run (0.5 s). Refinement 12: one 2 KB limit for goldens and every-offset saves. |
| S5  | "`VmInvariants` after every restore and reload, success and failure" contradicted the unusable VM. | Conventions: after every success, every phase-1 failure and every rolled-back reload; never on an unusable VM, where the test checks that every handle kind throws. |
| S6  | The boundary between `internal.runtime` and `internal.save` was not fixed. | Refinement 3 names two public interfaces of `internal.save` implemented in `internal.runtime`: `VmStateView` (step 2, what the writer walks) and `SlotProvider` (step 4, one `ModuleLinks` per module, created in phase 1, handed over in phase 2). Step 1 adds the schema to `InstalledModule`. |
| S7  | The identity table for reload was underspecified and built in step 2 without a caller. | Refinement 9 and "Format constants": a subscription is written as kind 3 with its handler plus its identity index (flag 2); Java objects as Java kind 2; `parse` and `restore` reject both. Writer and decoder side built and tested in step 8 (`IdentityModeTest`). |
| S8  | A separate key checker could probe differently from `MapStorage`, leaving the final index build unbudgeted. | Refinement 5: `MapStorage` gains a budgeted index builder (its own hash and probe sequence); `parse` runs it on the saved keys, the building sink on the converted keys and keeps the index, so no index is built uncharged. `HostileSaveTest`: 2^17 colliding keys through `restore` within 2 s. |
| S9  | `ReloadRollbackTest`'s oracle missed most journal rows. | Step 10: a test-side `LinkageSnapshot` of every holder of 11.5's table compared before the reload and after the rollback; the old code called through every handle kind; a failure injected at each `ReloadSwitch` call; four deliberate breaks by row group. |
| S10 | Step 8 (reload) was too large for one session. | Split (owner): 8 reload core (with every phase-2 mutation through one `ReloadSwitch`), 9 reload of global definitions and unloading, 10 atomicity; thirteen steps. An interim rule refuses global-definition batches in step 8. |
| S11 | Step 3 fixed the sink contract without the building sink as a client. | Step 3 lists the `SaveSink` callbacks at the building sink's granularity (schema first, Java table before objects, per-sequence and bulk column callbacks, post-order object ends, map keys) and tests them with a `RecordingSink`. |
| S12 | The last step omitted parts of "Finishing a milestone". | Step 13 adds `script-examples/README.md`, the sweep for interim names and messages, the sweep for M7 future-tense comments (`LayoutDescription`, `FunctionIdentity`, `ColumnShape`, `VmCounts`, `ModuleLinks`), `docs/DIAGNOSTICS.md` checked whole, the suite README against the tree, reference examples run as scratch tests, and "`docs/MILESTONES.md` and CI are left to the main session". |
| m1  | Refinement 2 departs from design 15 without a record, and a retired slot appears in no report. | Fixed text kept (owner); design.md 20.2 gains the "Trap text" bullet; the success report lists slots retired by a layout change as `FunctionMissing` with reason `was retired by a reload: its layout changed`; `HotReloadTest` asserts the reason through the report. |
| m2  | Refinement 7's benchmark left `parse`, setup and the error of a difference unstated. | Refinement 8: `parse` + `restore` in both measurements, VMs with host bindings in `@Setup(Level.Invocation)`, the gate on the difference with the combined error. |
| m3  | Duplicate keys checked twice: acceptable, given S8. | Kept as refinement 5, with S8's change. |
| m4  | Packages: acceptable, given S6. | Kept as refinement 3, with S6's change. |
| m5  | `HostVariableMissing` lacked the Java-typed reason. | Fourth fixed reason `is now of a Java type`; `StateMatcherTest` covers the four. |
| m6  | Goldens: engine, continuation and protection unspecified; "regenerated with an amendment" departs from 16.3. | "Golden files": one engine fixed in `GoldenSaveTest` (codec, declared enum, opted-in host array, host variables), continuing through an exported `resume()`; the generator refuses to overwrite; free regeneration only before step 7's commit; afterwards never, except an approved amendment changing format 1 before the milestone ends (refinement 13). |
| m7  | SP2, 13.2's threads, section 14's "no class loaded" and R2-m4 had no named test. | `SaveRefusalTest` (SP2), `SaveParseTest`, `RestoreTest` and `HotReloadTest` (threads), `SaveSandboxTest` (a class-file scan of `internal.save`), `SaveWriterTest` (events met only in registry lists). |
| m8  | Plan and standing brief disagreed on width, commit range and the last step's commits. | The plan is the authority (stated in its introduction): 112 columns, `df77006..HEAD`, step 13 may make two commits. |
| m9  | Step 5 had no cut point. | Cut after `SaveRoundTripTest`, `RestoreTest` and `FunctionBindingTest`; listed under "Large steps". |
| m10 | Steps cite review ids an agent cannot look up. | The introduction says the ids appear inline in design.md, found with `grep`. |

## Plan review, round 2

Reviewer: one fresh-context agent, given the brief, the design, this file, the plan at `210fe47` and the standing agent
brief; it checked the code a step's feasibility depends on (`Vm`, `VmRuntime.install`, `ModuleInstaller`, `ModuleLinks`,
`HostCalls`, `EventRegistry`, `Engine.Builder`, `ScriptSuiteCoverageTest`, the `$init$` emitters); no probes. Verdict:
**0 blockers**, 5 should fix, 7 minor; the plan phase passes once they are addressed. All are addressed in plan.md and
none is rejected; where the reviewer offered two changes, the owner chose (S2, S3, S4, m3, m5, m6, m7). design.md 20.2
gains two bullets: "Tests" (m3) and "Rows a reload cannot meet" (S1).

Round 1's blocker: **B1** closed for restore (step 5 the non-function rows, step 6 the function rows); its last gap
through `installReload` is S1 below.

| #   | Finding | Resolution |
|-----|---------|------------|
| S1  | Step 8 required rows through `installReload` that a reload cannot meet (module removed or renamed, events, enum constants, Java classes and codecs, the publication row it refuses). | Step 8 names the rows a reload cannot meet (host variables, codecs and Java classes, enum constants, host arrays, events, a module removed or renamed) as "not reachable"; step 9 runs the publication row through `installReload`; traceability 9.2, 16.3 and the brief's "one mechanism" row fixed; design.md 20.2 corrects section 9's preamble. |
| S2  | Step 8 tested `vm.function` handles whose host call sites step 9 built. | Host call-site retargeting (the per-installation `MutableCallSite`s, a bridged `f$host` included) moves to step 8, through `ReloadSwitch`, with its tests; removed from step 9; traceability 11.2 fixed. |
| S3  | Step 7 could reach no `Mismatch` from a script nor exercise `// setup: migration`. | Step 7 adds only the directive's parser and runner support with its `TestScriptParserTest` cases; the `Mismatch` scripts stay in step 11 under `reload/`; `saves/` keeps round trips, sharing, subscriptions, the generator, host arrays and fixture objects. |
| S4  | The cut points of steps 3, 4 and 8 sat in "Risks", which agents do not read; step 8 was underestimated. | Each of steps 3, 4 and 8 has its own **Cut point** paragraph, as step 5 has; step 8 cuts after `compileReload`, identity mode with `IdentityModeTest` and `HotReloadTest`'s core and type-safety cases, with `SchemaEvolutionTest` through reload and additions second; step 8 re-estimated at about 4,200 lines; "Risks" points to the steps. |
| S5  | Phase 3 changes holders no `ReloadSwitch` call touches, so the journal had no place for them. | Step 8: phase 3's handler registration (and, from step 9, publication) go through `ReloadSwitch`. Step 10: at the start of phase 2 the journal records every registry's entry array and counter, the generator, the writable host variables and the `installations` counter; per-call entries cover the rest. |
| m1  | SP1 and SP3 for reload's phase 1 were in no test. | Step 8's `HotReloadTest`: `installReload` and `reload` during a call refused; a migration hook calling the VM in phase 1 refused; traceability SP3 row fixed. |
| m2  | Step 7's fresh-instances deliberate break cannot fail under refinement 10. | Replaced: restore skips the generator's state; the round-trip check must catch it. |
| m3  | Refinements 10 and 11 change design 16.5, 16.6 and 23 without a record. | Both: design.md 20.2 gains a "Tests" bullet, and the plan's introduction says its refinements override the design sections they name. |
| m4  | Step 5's restore-side oracle omitted the allocation bound. | Step 5: 64 × input + a constant over the whole restore, the module installation counted in the constant (measured with an empty save). |
| m5  | The interim refusal did not say what happens to additions that publish. | Refused in step 8 as well; step 9 lifts both refusals. |
| m6  | Step 5 named `ModuleInstaller` for the installation sequence; `ScriptSuiteCoverageTest` does not check directives. | Step 5 names `VmRuntime.install` (step 8 reads it too); the conventions say "directory", not "directive". |
| m7  | `HostileSaveTest`'s 2 s share was below its own bounds, and the prefix case was a file over 130 MB. | The prefix case is 2,048 keys with a 1,000-unit common prefix (about 2 MB; the short case 2^17 keys, about 1 MB); each case's 2 s bound is a failure threshold for quadratic work, not its expected time; step 3 reports the class's time against the share. |

## Implementation review, round 1

Reviewer: one fresh-context agent, attack-style, at `f3381d7`, forbidden to modify the worktree; probes compiled and run
outside it against the built classes. Verdict: **6 blockers**, 2 should fix, 0 minor. All are fixed in `48eea83`, each
with a test that fails on the code before the fix, except B1, whose test passes on the old code and whose evidence is the
probe's timing. The save format and the golden files are unchanged.

| #   | Finding | Resolution |
|-----|---------|------------|
| B1  | `SavedVm.parse` took quadratic time on duplicate-name checks: names sorted with `compareTo`, and names can be one-byte back-references to long strings (1.28 MB parsed in 13.9 s). | Equal strings are one object when read and duplicate checks compare by identity; the probe takes 11 ms. |
| B2  | `restore` built a whole type name per mismatch before cutting it to 80 characters (2.5 MB restored in 15 s). | Names are appended only up to the cut and memoised per type. |
| B3  | `restore` concatenated variant and field names into a path step for every object (3.4 MB in 14.6 s). | A path step keeps the names apart; they are joined only when a path is built. |
| B4  | A deep chain of enclosing lambdas made `restore` throw `OutOfMemoryError` (780 KB, 4 GB heap). | `parse` refuses a chain deeper than 256 (`Limits.MAX_SOURCE_NESTING`, the parser's own nesting limit, so no save a script made can meet it); binding walks each chain once; displays are cut at 200 characters. |
| B5  | Restore and reload were quadratic in object depth for legitimate state (80,000 nested lists: 11 s for each restore and each hot reload). | Paths are computed only when a mismatch is built; restore 127 ms, reload 328 ms. |
| B6  | `Resolution.replace(null)` put `null` into a non-null Java-typed position (`CodecMissing`, `ValueRejected`, `EnumConstantMissing`). | A `null` replacement is a `ValueRejected` where the type is not nullable. |
| S7  | The linear-work tests counted only sequence reads and map probes, on saves of at most 2 KB. | `RuntimeHooks.SAVE_WORK` carries units; every loop the save controls charges its steps and text its characters; `LinearWorkTest` asserts that work and allocation grow at most 4.5× when the save grows 4×, over the review's shapes and others. The meter's budget went from 2 to 8 units per byte because characters are now counted and a restore reads each three times. |
| S8  | The documents claimed linear time and memory. | Design 5.13, the milestone design and the Javadoc state what is linear in what and which caps bound the texts and the report (`StateMismatchException.unresolved()` keeps the first 1,000 mismatches). |

Found while fixing: a renamed module's types were reported as `TypeMissing` (the rename map was copied before modules were
matched); restore attached subscriptions one at a time, copying the registry each time. Both fixed, test first. The
reviewer's unverified candidate (`reloadSlots` adding slots to modules outside the batch in a failed phase 1) is harmless
and now pinned by a test. Left open: a duplicate-name `InvalidSaveException` quotes the whole name; subscribing in a
script loop is quadratic at runtime (the copy-on-write registry, older code).

## Implementation review, round 2

One reviewer, fresh context, on the state after the round 1 fixes. 5 blockers, 1 should fix, 1 minor; all fixed (plan
amendments 132 to 142). The owner chose to fix them and merge without a third round, so these fixes are not reviewed.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | `TypeMatcher.currentOf` unfolded a saved type that shares its components (`Result<T, T>` nested k times) into 2^k nodes: a 200-byte save ended in `OutOfMemoryError`. | The walk is memoised and charged; a type larger than both 1,024 nodes and the current code's widest type is not built; comparing a saved with a current type is bounded by the current type (amendment 132). |
| B2  | Building the text of a map key scanned the key columns once per mismatch (3.25 MB restored in 28.6 s). | A key index is built once per map and charged (133). |
| B3  | A converted value whose rejection stayed unresolved was written as `null` into a scalar column: `ClassCastException`. | An unresolved rejection writes nothing; the restore or reload fails with a `StateMismatchException` naming the path (134). |
| B4  | A new variable's initialiser could run stored code that read another new variable before its initialiser: a non-null variable held `null` and every later save failed. | No zero values are made up. A raw failure in an initialiser, and a `null` the final state walk finds in a non-null position, end in an `IllegalStateException` naming the variables; a reload is rolled back, a restore leaves the VM unusable (135). |
| B5  | The documents' linear-cost claims were false for B1 and B2, and the meter did not charge those loops. | Every loop of the save, restore and reload code is classified (542: 259 charged, 40 constant, 243 bounded by the current code or the engine); the new shapes are in `LinearWorkTest`; the documents state the exact claims (136). |
| S1  | Restore and reload deliver an event raised by a new initialiser to different subscribers. | Kept and documented: a restore lists a module's subscriptions after its initialisers ran, a reload's subscriptions never leave their registries. Pinned by a test on each route (137). |
| M1  | The `@throws` of `restore` and `reload` were silent on a migration that throws. | What `resolve` throws, and an `Error` from a converter, propagates with the VM unchanged; an ordinary exception from a converter rejects the value. Documented and tested (138). |

Also closed: the two leftovers of round 1 (a name quoted in an `InvalidSaveException` is cut at the text cap; a return
to sorting names with `compareTo` fails a test, 139); the reviewer's untested case of a layout change reaching an
importer only through a function-typed field (refused, 140). Found while fixing: a map key of variant 128 or higher
selected no entries, so a repeated key was accepted (141); three variant selections were tags × variants; the writer's
chain table hashed recursively. The restore oracle's own saves are bounded apart from the restore, at 8 units a byte
(142).

Fixed after the milestone: a struct field whose type held an imported struct inside a generic or function type
(`List<a.P>`, `fn(a.P) -> i32`) failed code generation, a compiler bug older than this milestone (amendments 140, 143).
B4's checks saw a read before an initialiser only through a `null` dereferenced or left in the state: a `null` passed to
a host function or handed to Java, a value computed from a `null`, an assignment, and every scalar variable, which read
as `0`, `0.0`, `false` or `""`, went unnoticed. The use now fails where it happens, on both routes and for every
storage, at no cost outside phase 3; B4's checks remain behind it (amendment 144). A snippet a host function compiled
during a restore's phase 3 could not name a publication of a restored module, whose interface joined the definitions
only in phase 4, and failed with an internal `NullPointerException`; the interface now joins with the paths in phase 2,
and a reload never gives a variable it initialises the cells of the version it replaces (amendment 145).
