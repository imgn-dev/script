# Milestone 8 reviews

## Design review, round 1

One reviewer, fresh context. 5 blockers, 10 should fix, 8 minor; all addressed in the revised design.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | `for` loop bodies were charged one step per iteration whatever their size; a million iterations of a large body froze a frame under a normal budget. | Every loop is charged in chunks of iterations × body weight; an early exit is charged at most twice what ran plus 16 iterations. |
| B2  | The allocation budget did not bound the heap: a cleared list kept its capacity and copies allocated it (16 MB per iteration for about 20 charged bytes); strings were counted once per content. | Capacity is a deterministic function of length; each allocation point is tabled as charged against real bytes; strings count once per reference. |
| B3  | The VM-size cap did not cap: the call that went over kept its effects. | The size is accounted where data changes and checked before every increase, so the cap holds at every moment. |
| B4  | Measuring the VM size was unmetered whole-VM work a script could trigger after every call. | No measurement remains (see B3). |
| B5  | Transactional rollback was unsound: data reachable only through an event registry could change in place. | One root enumeration is shared by the save, the recount and transactions; the transaction holds everything every root references and records each subscription's value and registry; soundness argued in five steps. |
| S1  | The local-counter optimisation for `while` loops missed loops that read a collection or divide. | The allowlist is gone; the chunked local counter covers every `while`. |
| S2  | An always-on cost of ×3 on recursive calls was not justified by hand-written spikes. | Measured on generated code: non-recursive module-private functions are folded into their callers. The remaining cost led to the metering switch below. |
| S3  | The depth model ignored method-handle frames; indirect recursion overflowed a small stack before the counted limit. | Depth weights per call path, measured interpreted, each charged at least 25% above its use. |
| S4  | Creating a collection with a length was not step-charged. | Charged; a test audits every runtime member for its charge. |
| S5  | Captures of Java-held callbacks re-entered the state uncounted. | Stored values are counted wherever they come from. |
| S6  | A budget trap blamed the budget's owner, not the running code. | `moduleName()` stays the running code's; the budget's owner is reported apart. |
| S7  | The dispatcher swallowed every `module disabled` trap, including one raised deep inside an enabled handler. | A disabled module's handlers are left out of the dispatch arrays; a trap inside a handler is an ordinary handler trap. |
| S8  | One looping handler of a host raise stopped every later handler. | Each handler of a host raise runs as its own call with its own budget, with no configuration. |
| S9  | Rollback always recounted the whole state; writes to host arrays were not undone. | Recount only when counts are dirty; writes to host arrays the host opted into saving are undone; Java fields and other host arrays are a listed departure and an owner question. |
| S10 | The consistency sweep's cost was unmeasured and its full mode infeasible. | One rerun per distinct charge site; the first plan step measures it. |

Minor findings M1 to M8 (default depth, reported lines, wording, unneeded machinery, compile-time work, rule numbering,
reproducible spikes) are fixed as reported; `vm.run`, the limits overload of `transaction`, the host-entry flag check,
the slack and the per-module subtotals are removed.

After the revision the checks, measured on generated code, still cost ×1.58 on the entity update loop, ×2.18 on a
`while` reading a list and about 2 ns per recursive, exported or indirect call with every limit off. The orchestrator
decided that metering is an engine setting fixed when the engine is built, off by default: an unmetered engine emits
the code of milestone 7 and refuses limits; a metered engine emits the checks. This is an owner-level choice, reported
as such.

## Design review, round 2

One reviewer, fresh context, on the revised design. 1 blocker, 12 should fix, 11 minor; all addressed.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | Every handler of a host raise started with a full budget, so a module that subscribed in a loop multiplied its budget by its subscriptions. | A host raise grants one share per module; a table lists every place a budget is granted, each bounded by something the host controls. |
| S1  | VM-size accounting missed reference cells holding strings, immortal lambdas and failed installations. | A table of every storage location with its add and subtract; in a metered VM every function value with captures is mortal; the incremental size is compared with a walk of the state as a `VmInvariants` rule. |
| S2  | After a shared budget ran out in a script raise, every later handler trapped at entry and was counted as a fault. | The dispatcher rethrows a script raise's budget trap at once. |
| S3  | A trapped handler left the call depth raised. | The registry records the depth on entry and restores it on a trap. |
| S4  | The depth test could not pass on a 512 KB stack, and every measurement was on aarch64. | The limit follows a rule from the stack size with a 25% margin; the test measures each call path on the platform it runs on. |
| S5  | Map probe charges depended on capacity and tombstones, which a restore does not rebuild. | A metered map's index is sized from its length and removal shifts entries back, so the live index equals the restored one. |
| S6  | Rollback never released the function values of subscriptions the action created. | Rollback releases them; the sweep also checks counts and invariants, not only save bytes. |
| S7  | Rollback restored stale dispatch arrays. | Rollback rebuilds them from the modules disabled now. |
| S8  | Folded branch weights overcharged untaken branches by far more than stated; `sipush` cannot hold large weights. | Branches heavier than 4 steps are charged where they start; weights are loaded with `ldc`. |
| S9  | The sweep's choice of trap points failed for limits that go down as well as up. | A meter hook traps at the n-th charge of a limit; first and last execution of each site, files that expect a trap included. |
| S10 | The allocation bound test was calibrated on the suite it checks. | Allowances are fixed per event before the run; only the warmed run is measured. |
| S11 | The departure from "cheap enough to leave on" was not recorded. | Listed among the departures. |
| S12 | Java tests ran unmetered only. | Fifteen test classes run in both modes through a class parameter. |

Minor findings are fixed as reported; the per-element storage operations keep separate metered entry points because a
single null test measured about +5% on `swapRemove`.

Blockers remained after the second round, so the owner was asked, and answered: fix, then review that part and what it
touches, not the rest again.

## Design review, targeted round on event dispatch

One reviewer, fresh context, on the dispatch and budget sections only. 1 blocker, 5 should fix, 4 minor; all
addressed. The fixes were not reviewed again; the plan reviewers are asked to attack these sections.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | Handler traps were free: dispatch continues after a trap, and building, counting and reporting each trap was uncharged (about 2 µs and 1.3 KB each, reproduced), so a module with a million trapping handlers froze a raise. | Each handler trap is charged 8,192 steps and 2,048 bytes; a dispatch allows 8 traps per module, then skips that module's remaining handlers; at most 64 traps are kept and the rest counted; a module may hold at most `maxSubscriptions` live subscriptions (65,536 by default when metered). The work of one host raise is bounded by a formula of host-controlled quantities. |
| S1  | Handlers subscribed through a library's wrapper shared the library's budget and blame. | Shares are keyed by the module of the handler's function: the code that runs pays, is blamed and can be disabled; the subscriber is reported apart. |
| S2  | Which dispatch grants per-module shares was not specified; a nested script raise could have reset budgets. | The host raise's entry sets a flag the dispatch reads and clears before its first handler. |
| S3  | Transactions and dispatch contradicted each other on budget traps. | A host raise inside a transaction grants shares; a module's exhaustion rolls back only if the trap leaves the action. |
| S4  | The listener ran on the trapped module's budget. | The listener has its own share per outermost call. |
| S5  | An immediate rethrow dropped the dispatch's earlier traps. | They are attached to the rethrown trap as suppressed. |

Decisions taken by the orchestrator, as the owner delegated them: metering is an engine setting, off by default; the
per-module trap allowance also applies to unmetered engines, which changes language 12.5 (a module's ninth trapping
handler in one dispatch is skipped).

## Plan review, round 1

One reviewer, fresh context. 1 blocker, 10 should fix, 10 minor; all addressed in the revised plan and design.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | The design's bound on one host raise was false after a restore, which could keep more subscriptions than the cap. | The cap holds at every moment: a restore into a metered VM reports the excess as a `TooManySubscriptions` mismatch the migration answers; `setLimits` refuses a cap below a module's count. |
| S1  | A rollback left the subscription count used by the cap stale. | Rollback recomputes it; `VmInvariants` checks it. |
| S2  | The share of a handler belonging to no module was undefined. | It cannot occur (a snippet can neither create a function value nor subscribe); the handler's module comes from an index stored on its function slot. |
| S3  | A trap crossing nested dispatches was charged and counted at every level. | Charged and counted on its first report only. |
| S4  | The sweep's first run under no limits would hang on files that end only through their own limits. | The sweep applies the file's own limit directives. |
| S5  | A step named the wrong layer for the per-element storage calls. | The lowering classes are named. |
| S6  | Step 1 was too large and its cut point backwards. | Split in two; the plan has ten steps. |
| S7  | Byte identity of unmetered classes was checked only in the first and last steps. | A committed digest per suite class, checked by every suite run. |
| S8  | The dispatch record stack was missing from the fixed allocation allowances. | Added. |
| S9  | A planned test duplicated the sandbox audit. | Dropped; the allowlist lists meter members only for metered compiles. |
| S10 | Cap edge cases after restore and across reload were untested. | Covered by `SubscriptionCapTest`. |

Minor findings M1 to M10 are fixed as reported: no separate size walk, no refusal scaffolding, one commit per step,
a named test for each of six requirements that had none.

## Plan review, round 2

One reviewer, fresh context, on the revised plan. 1 blocker, 8 should fix, 3 minor; all addressed.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | A trap that crossed a nested host entry reached the dispatcher already flagged as counted, so it was never charged nor counted toward the allowance. | A separate "reported by a dispatch" flag; the design tables every route a trap takes to a dispatcher, checked by `TrapRoutesTest`. |
| S1  | A restore could leave a module at twice the subscription cap. | The count changes only where a handler is set or cleared, and a restore counts loaded subscriptions before any initialiser runs. |
| S2  | `setLimits` inside a transaction, then a rollback, left a module above the cap. | `setLimits` is refused while the VM may roll back. |
| S3, S4 | The planned `TooManySubscriptions` mismatch did not fit the coverage test and left "the first ones" undefined. | Dropped: a metered restore refuses a save over the cap with an `IllegalStateException`, the VM unchanged and usable. |
| S5, S6 | Retired slots and global paths had no or a stale module index. | Indices are never reused; a slot's index is written where its identity is; a path's index lives in a holder owned by its entry. |
| S7  | A nested entry cleared the "disabled meanwhile" flag. | No flag: the dispatcher reads the disabled state per handler. Filtered dispatch arrays are gone. |
| S8  | The class digest depended on test order. | Keyed by suite file and unit name. |

Blockers remained after the second round; the owner's instruction from the design gate was applied (fix, then review
that part only).

## Plan review, targeted round on the fixes

One reviewer, fresh context. 1 blocker, 3 should fix, 4 minor; all addressed. The plan was not reviewed again.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | A rolled-back reload dropped the entries its initialisers subscribed without uncounting them. | Both rollbacks withdraw the dropped entries; the design lists every place an entry enters or leaves a registry, counted or not; `VmInvariants` checks the count after every installation and reload, failed and rolled back included. |
| S1  | A handler whose function was retired while its module stayed installed charged that module. | A retired or unavailable slot carries a reserved index and runs on its subscriber's share; indices are per installation. |
| S2  | Index assignment in a restore was not implementable as written. | Assigned at the start of phase 1; only `disableModule` and `enableModule` write the disabled flags. |
| S3  | Global bridges are per-VM units whose names differ between files. | Keyed by suite file and unit name; the writer refuses a second digest under a key. |

Left open: a retired function's `function unavailable` trap is still counted as a fault of the module the trap names.

## Implementation review

One reviewer, fresh context, one targeted round on the three areas where a host running untrusted mods would be
hurt: work, allocation or growth that escapes the limits; transactions; event dispatch under limits and fault
isolation. The owner asked for a lean run, so the round was time-boxed and the rest of the code was not reviewed.
0 blockers, 1 should fix, 2 minor; all addressed. Every finding was reproduced with a probe.

| Id  | Finding | Resolution |
|-----|---------|------------|
| S1  | A budget trap was counted as a fault of the module whose code was running, so a mod looping into a shared library got the library counted, and a host disabling by fault count disabled the library. | A fault is counted against the module of the handler the trap left, else the budget's owner, else the module the trap names. The fix moved the blame to the raiser of a script raise whose handler loops; the first rule of that order closes it. |
| M1  | The Javadoc of `ScriptTrap.budgetOwner()` did not list allocation budget traps. | Listed. |
| M2  | A caller can make a library fault with a bad argument, and the fault counts against the library. | By design; language chapter 15 tells hosts to read the trap's script stack before disabling a shared library. |

Not probed by the reviewer: an unmetered engine against milestone 7, the subscription cap across restore and reload,
saved host arrays inside transactions, the size of values kept by Java callbacks. The test suite covers them.
