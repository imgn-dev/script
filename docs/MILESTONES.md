# Milestones

Status tracker for the milestones defined in [PROJECT_BRIEF.md](PROJECT_BRIEF.md#milestones). Each milestone goes
through four phases (design, implementation plan, implementation, implementation review), each with at most two review
rounds. Records live in `docs/milestones/<number>-<short-name>/`.

| #  | Milestone                                  | Status      | Phase          | Review round |
|----|--------------------------------------------|-------------|----------------|--------------|
| 0  | Foundations                                | complete    |                |              |
| 1  | Core language                              | complete    |                |              |
| 2  | The VM                                     | complete    |                |              |
| 3  | Java integration                           | complete    |                |              |
| 4  | Data types                                 | complete    |                |              |
| 5  | Collections and data layout                | complete    |                |              |
| 6  | Modules, functions as values, events       | complete    |                |              |
| 7  | Serialization and hot reload               | complete    |                |              |
| 8  | Limits and fault handling                  | complete    |                |              |
| 9  | Tooling and performance                    | complete    |                |              |
| 10 | Coroutines                                 | complete    |                |              |

## Log

- Milestone 0: design phase started.
- Milestone 0: design review round 1 done (2 blockers, 15 should fix, 12 minor; all addressed).
- Milestone 0: design review round 2 done (0 blockers, 6 should fix, 9 minor; all addressed). Design approved; plan phase started.
- Milestone 0: plan review round 1 done (1 blocker, 12 should fix, 13 minor; all addressed); round 2 next.
- Milestone 0: plan review round 2 done (0 blockers, 4 should fix, 12 minor; all addressed as plan amendments). Plan approved; implementation started.
- Milestone 0: implementation done (steps 1–6, 336 tests including 149 script tests).
- Milestone 0: implementation review round 1 done (0 blockers, 6 should fix, 10 minor; all addressed: 367 tests, 163 script
  files). Milestone 0 complete.
- Milestone 1: design phase started.
- Milestone 1: design review round 1 done (1 blocker, 6 should fix, 11 minor; all addressed); round 2 next.
- Milestone 1: design review round 2 done (1 blocker, 3 should fix, 8 minor; all addressed in the design). The
  blocker was found in round 2, so the phase waits for the owner (brief, "How reviews work").
- Milestone 1: the owner asked for a third design review round (2026-12-08).
- Milestone 1: design review round 3 done (0 blockers, 3 should fix, 11 minor; all addressed). Design approved;
  plan phase started.
- Milestone 1: plan review round 1 done (1 blocker, 9 should fix, 19 minor; all addressed); round 2 next.
- Milestone 1: plan review round 2 done (0 blockers, 7 should fix, 13 minor; all addressed). Plan approved;
  implementation phase started.
- Milestone 1: implementation done (steps 1–10, 916 tests including 406 script files, 243 of them new; plan
  amendments 13–20 record where it differs from the plan). Implementation review started.
- Milestone 1: implementation review round 1 done (2 blockers, 4 should fix, 10 minor; blockers and should-fix
  addressed, see reviews.md); round 2 next.
- Milestone 1: implementation review round 2 done (0 blockers, 3 should fix, 7 minor; all addressed except the
  deferred follow-on diagnostics). Milestone 1 complete (969 tests, 419 script files).
- Milestone 2: design phase started.
- Milestone 2: design review round 1 done (1 blocker, 4 should fix, 4 minor; all addressed); round 2 next.
- Milestone 2: design review round 2 done (0 blockers, 3 should fix, 4 minor; all addressed). Design approved; plan phase started.
- Milestone 2: plan review round 1 done (0 blockers, 9 should fix, 8 minor; all addressed); round 2 next.
- Milestone 2: plan review round 2 done (0 blockers, 2 should fix, 9 minor; all addressed). Plan approved; implementation phase started.
- Milestone 2: implementation done (11 plan steps, 41 amendments; 1299 tests green). Implementation review round 1 started.
- Milestone 2: implementation review round 1 done (0 blockers, 1 should fix, 2 minor; all addressed); round 2 next.
- Milestone 2: implementation review round 2 done (0 blockers, 0 should fix, 2 minor; addressed). Milestone 2 complete (1302 tests green).
- Milestone 3: design phase started.
- Milestone 3: design review round 1 done (2 blockers, 9 should fix, 6 minor; all addressed, one minor deferred to M4); round 2 next.
- Milestone 3: design review round 2 done (0 blockers, 5 should fix, 10 minor; all addressed). Design approved; plan phase started.
- Milestone 3: plan review round 1 done (1 blocker, 7 should fix, 10 minor; all addressed); round 2 next.
- Milestone 3: plan review round 2 done (0 blockers, 4 should fix, 7 minor; all addressed). Plan approved; implementation phase started.
- Milestone 3: implementation done (steps 1a–10, amendments 31–61); implementation review round 1 started.
- Milestone 3: implementation review round 1 done (three reviewers; 0 blockers, 5 should fix, 24 minor; all addressed); round 2 next.
- Milestone 3: implementation review round 2 done (0 blockers, 1 should fix, 4 minor; all addressed). Milestone 3 complete (1881 tests green; 795 script files, 255 of them under `java/`). Deferred to milestone 8: auditing what exception handlers and reference-array stores do in hand-built classes, and converting Java `Error`s to traps. Deferred to milestone 4: both outcomes of one mapped call, and `if let` on a `Result` nested in an expression.
- Milestone 4: design started.
- Milestone 4: design review round 1 done (3 blockers, 16 should fix, 21 minor; all addressed); round 2 next.
- Milestone 4: design review round 2 done (0 blockers, 11 should fix, 16 minor; all addressed). Design approved; plan phase started.
- Milestone 4: plan review round 1 done (2 blockers, 22 should fix, 17 minor; all addressed); round 2 next.
- Milestone 4: plan review round 2 done (0 blockers, 13 should fix, 16 minor; all addressed). Plan approved (39 steps); implementation phase started.
- Milestone 4: implementation complete (39 steps).
- Milestone 4: implementation review round 1 done (0 blockers, 4 should fix, 12 minor; all addressed); round 2 next.
- Milestone 4: implementation review round 2 done (0 blockers, 4 should fix, 15 minor; all addressed, amendment 40).
- Milestone 4 complete (3339 tests green, 2 skipped; 1316 script files).
- Milestone 5: design phase started.
- Milestone 5: design review round 1 done (2 blockers, 11 should fix, 10 minor; all addressed); round 2 next.
- Milestone 5: design review round 2 done (1 blocker, 9 should fix, 11 minor); the blocker was found in round 2, so the phase waited for the owner.
- Milestone 5: the owner asked for a third design review round (2026-12-10); round 2 findings all addressed.
- Milestone 5: design review round 3 done (1 blocker, 5 should fix, 8 minor; all addressed).
- Milestone 5: the owner accepted the design after the round-3 fixes, without a fourth round (2026-12-10). Design approved; plan phase started.
- Milestone 5: plan review round 1 done (0 blockers, 9 should fix, 12 minor; all addressed). Plan approved (14 steps); implementation phase started.
- Milestone 5: implementation complete (14 steps).
- Milestone 5: implementation review round 1 done (2 blockers, 1 should fix, 1 minor; all addressed, amendments 80 to 85); round 2 next.
- Milestone 5: implementation review round 2 done (1 blocker, 0 should fix, 0 minor; addressed, amendment 86). The fix was not reviewed again.
- Milestone 5 complete (4884 tests green, 2 skipped; 1517 script files). Open for the owner: four benchmark thresholds are missed and host entry is slower than in milestone 4 (`docs/milestones/05-collections/benchmarks.md`).
- Milestone 6: design phase started.
- Milestone 6: design review round 1 done (1 blocker, 12 should fix, 14 minor; all addressed); round 2 next.
- Milestone 6: design review round 2 done (0 blockers, 4 should fix, 12 minor; all addressed). Design approved; plan phase started.
- Milestone 6: plan review round 1 done (0 blockers, 7 should fix, 16 minor; all addressed). Plan approved (15 steps); implementation phase started.
- Milestone 6: implementation complete (15 steps).
- Milestone 6: implementation review round 1 done (0 blockers, 1 should fix, 2 minor; all addressed, amendments 116 to 118); round 2 next.
- Milestone 6: implementation review round 2 done (0 blockers, 1 should fix, 1 minor; all addressed, amendments 119 and 120). The fixes were not reviewed again.
- Milestone 6 complete (7871 tests green, 2 skipped; 1781 script files). Per-module time accounting is delivered in milestone 9. Open for the owner: three benchmark thresholds are missed and `vm.evaluate` of a cached text is slower than in milestone 5 (`docs/milestones/06-modules-functions-events/benchmarks.md`).
- Milestone 7: design phase started.
- Milestone 7: design review round 1 done (5 blockers, 11 should fix, 13 minor; all addressed); round 2 next.
- Milestone 7: design review round 2 done (0 blockers, 9 should fix, 12 minor; all addressed). Design approved; plan phase started.
- Milestone 7: plan review round 1 done (1 blocker, 12 should fix, 10 minor; all addressed); round 2 next.
- Milestone 7: plan review round 2 done (0 blockers, 5 should fix, 7 minor; all addressed). Plan approved (13 steps); implementation phase started.
- Milestone 7: implementation complete (13 steps; 8,381 tests, 1,831 script files); implementation review started.
- Milestone 7: implementation review round 1 done (6 blockers, 2 should fix; all fixed in one commit); round 2 next.
- Milestone 7: implementation review round 2 done (5 blockers, 1 should fix, 1 minor; all fixed, amendments 132 to 142, not reviewed again by the owner's decision). Milestone complete: 8,420 tests, 1,831 script files.
- Milestone 7, open for the owner: three benchmark thresholds are missed and three older benchmarks are slower than in milestone 6 (`docs/milestones/07-serialization-hot-reload/benchmarks.md`, design 5.13.15).
- Milestone 7, after the merge: a compiler bug on imported types held in collection and function types, and uses of a variable before its initialiser during a restore or reload, fixed (amendments 143 to 145); 9,265 tests, 1,837 script files.
- Milestone 8: design phase started.
- Milestone 8: design review round 1 done (5 blockers, 10 should fix, 8 minor; all addressed; metering made an engine setting); round 2 next.
- Milestone 8: design review round 2 done (1 blocker, 12 should fix, 11 minor; all addressed). The owner asked for a targeted round on event dispatch (1 blocker, 5 should fix, 4 minor; all addressed). Design approved; plan phase started.
- Milestone 8: plan review round 1 done (1 blocker, 10 should fix, 10 minor; all addressed); round 2 next.
- Milestone 8: plan review round 2 done (1 blocker, 8 should fix, 3 minor; all addressed); targeted round on the fixes (1 blocker, 3 should fix, 4 minor; all addressed). Plan approved (10 steps); implementation phase started.
- Milestone 8: implementation complete (10 steps); implementation review started.
- Milestone 8: implementation review done, one targeted round (0 blockers, 1 should fix, 2 minor; all addressed). Milestone complete: 11,857 tests, 1,932 script files.
- Milestone 9: design phase started.
- Milestone 9: design and plan review done, one round on both documents (0 blockers, 12 should fix, 5 minor; all addressed). Design and plan approved (5 steps); implementation phase started.
- Milestone 9: implementation complete (5 steps; 12,062 tests); implementation review started.
- Milestone 9: implementation review round 1 done (1 blocker, 2 should fix, 2 minor; all addressed); round 2 next.
- Milestone 9: implementation review round 2 done, targeted at the round-1 fixes (0 blockers, 2 should fix, 3 minor; all addressed, amendments 36 to 39). The fixes were not reviewed again. Milestone complete: 12,090 tests, 1,963 script files.
- Milestone 9, open for the owner: `removeWhere` and the ten-watch row miss their thresholds and `CopyOnWrite.script` is slower than in milestone 8 (`docs/milestones/09-tooling-performance/benchmarks.md`); removing sequential keys from a map is quadratic on a metered engine (reviews.md, round 2); the identity comparison in `ValueCapture.isStoredAt` awaits a decision on Error Prone's `ReferenceEquality`.
- Milestone 10: design phase started (branch `milestone-10`, on top of milestone 9's commit).
- Milestone 10: design and plan review round 1 done (6 blockers, 10 should fix, 4 minor; all addressed); round 2 next.
- Milestone 10: design and plan review round 2 done (3 blockers, 9 should fix, 3 minor; all addressed); targeted round on the blocker fixes next.
- Milestone 10: targeted design review round on saved coroutines done (3 blockers, 3 should fix, 2 minor; all addressed; not reviewed again). Design and plan approved (6 steps); implementation phase started.
- Milestone 10: implementation complete (6 steps; 12,472 tests, 2,054 script files); implementation review started.
- Milestone 10: implementation review round 1 done (1 blocker, 1 should fix, 2 minor; all addressed); round 2 next.
- Milestone 10: implementation review round 2 done (1 blocker, 1 should fix, 2 minor; blocker and minors fixed, the should-fix recorded as a known limit); targeted round on the blocker fix next.
- Milestone 10: targeted implementation review round on the round-2 fix done (1 blocker, 1 minor; both fixed, amendment 58; not reviewed again). Milestone complete: 12,482 tests, 2,054 script files.
- Milestone 10, open for the owner: an ended coroutine kept by a handle costs about 17 times its VM-size charge (design 14); an `Error` striking inside the end of a coroutine can leave it live but stuck (reviews.md, targeted round); a tick over 2,000 coroutines is 34 times a hand-written Java state machine and `CopyOnWrite.script` stays slower than in milestone 8 (`docs/milestones/10-coroutines/benchmarks.md`).
- All milestones are complete.
- After milestone 10, at the owner's request: open points closed (`docs/milestones/10-coroutines/plan.md`, "After the milestone", notes 1 to 9): identity comparison of watched objects, the README examples run in the build, coroutines repaired after an error, a small handle for ended coroutines (about 3 times its VM-size charge, was 17), linear removal from metered maps, `removeWhere` at 1.83 times Java, map index builds and their allocation within their charge. One review round on these fixes (1 blocker, 2 should fix, 1 minor; all fixed, not reviewed again). 13,261 tests.
- Open after the fixes: listed at the end of `docs/milestones/10-coroutines/reviews.md`, with the review round on the fixes.
