# Milestone 9 reviews

## Design and plan review, round 1

One reviewer, fresh context, both documents in one pass, pointed at timing, change notifications and module-scope
console snippets. 0 blockers, 12 should fix, 5 minor; all addressed in the revised documents.

| Id  | Finding | Resolution |
|-----|---------|------------|
| S1  | A listener's own VM call is outermost and delivers again, nested, without bound. | A `delivering` flag: operations a listener starts do not deliver; their changes go out at the next outermost operation (design 3.2); `WatchTest` keeps the case. |
| S2  | Initialisers of batch installs, reloads and restores are outermost entries and would deliver mid-batch. | A suppression counter around those initialisers, one delivery at the batch's end; tested with `loadAll`. |
| S3  | Delivery inside a timing layer charged listener time to the module and let a listener's grant reset steps before the timer read them. | Timing is a layer inside the entry, after `enter` and before `exit`; delivery ends `exit()`, after the timer charged (3.3, 4.3). |
| S4  | "Watch a value or path" was limited to whole variables. | Struct field paths are accepted; a sum, `Option`, `Result` or collection ends the path and is compared whole (3.1, 14). |
| M5  | A baseline capture could pin an old loader through function values. | A comparison stores the new capture at once with a `pending` flag; absent targets clear it; reloads re-capture; loader test added. |
| M6  | Step 1 named only `GlobalVariable.set`. | All four setters named, each tested. |
| S7  | Unmetered timed dispatch was underspecified (record push, grant flag, raise entry, `switchShare`'s meter). | Timed raise entry chosen at wrap time; `recording` final flag replaces the meter test; `push` and `switchShare` split; untimed path asserted unchanged (4.3, step 2). |
| S8  | Callbacks have no owner (`AdapterUnits.entryOf` wraps with none). | The timing layer reads the module from the function value's slot; entry point named by the function's identity; the M8 claim corrected. |
| S9  | Handlers of a script raise were charged to the raiser. | The timer switches at every dispatch's handlers, script raises included; M8's budget rules unchanged (4.2). |
| S10 | The console contradicted `disableModule`'s Javadoc, and `ConstantCallSite`s could not be disabled. | Javadoc followed: console snippets run, calls of the module's functions trap; `ModuleMethod` links through `MutableCallSite`s in `ModuleLinks` that `ModuleFaults` retargets. |
| S11 | Stale console entries pinned old installations until evicted. | Purged when the installation ends; `ConsoleTest` checks the old loader is collectable. |
| S12 | The console could not show collections, structs or sum values. | `vm.console` returns `ConsoleResult` (static type, inspection text) through a hidden `$result` variable released after rendering; `evaluateInModule` stays the typed path. |
| M13 | Re-bound symbols were not checked; module warnings would leak into the snippet's. | Checked against `ModuleStateSchema` (method name and descriptor, layout fingerprints, types); module warnings filtered. |
| S14 | Inspection wrongly assumed private symbols are not kept. | Private functions and types listed from the schema with an `exported` flag; event handlers listed from `EventRegistry.entries()`. |
| S15 | Cold-snippet thresholds had no consequence; no fresh-fork row. | A breach stops step 5 and becomes an amendment for the owner; fresh-JVM rows over fresh forks added. |
| M16 | `Arrays.sort(int[])` may allocate a merge buffer for run-structured input. | Metered path keeps the merge sort's scratch charge; the unmetered allocation is documented; run-structured data tested. |
| M17 | `symbolAt` gave no definition for another module's symbols. | Module exports record their declaration's location outside the fingerprint; `definition` filled for imports and publications. |

## Implementation review, round 1

One reviewer, fresh context, one targeted round with probes on change notifications, the module console and
disabling, timing, and the editor API and inspection on hostile input. 1 blocker, 2 should fix, 2 minor; all
addressed, each with tests written first from the probes.

| Id  | Finding | Resolution |
|-----|---------|------------|
| B1  | A watched value of a recursive or shared type exhausted the stack (a chain of 200,000 lists) or the heap (lists sharing storages, 5 KB of state) on every host call, since the capture recursed without limit and walked shared storages once per path. | The capture defers collections to a work list and flattens each storage once per comparison, numbered by identity: linear time and memory in the reachable storages, no recursion as deep as the data (amendment 31). |
| S2  | `Vm.inspect()` and `vm.console` ran out of memory on small state: no total bounded a text of shared or nested collections. | Totals of 1,000 entries and 10,000 characters per text, named constants of `InspectionText` (amendment 32). |
| S3  | A console line whose result follows a loop that never exits threw an internal `NullPointerException` before running. | A result no code writes links no cells and is never read; the line traps as `evaluate` does (amendment 33). |
| M4  | A reload that changed a watched variable's type without changing its bits (`1` to `true`) did not notify. | The target keeps its type's deep layout fingerprint; a capture of another type is cleared before comparing (amendment 34). |
| M5  | A console line's own trap did not count as the module's fault, against design 5.1. | Amendment 18's rule kept, so that a typo in a console does not push a mod toward being disabled; design 5.1, language 11.2 and the Javadoc corrected (amendment 35). |

Not probed by the reviewer: NaN bit variants and class-loader retention for watches, lambdas outliving a console
line, timing in dispatch, the event trap listener and the stack-overflow fallback.

## Implementation review, round 2

One reviewer, fresh context, targeted at the round-1 fixes, with probes on the work-list capture, the text totals
and the console result. 0 blockers, 2 should fix, 3 minor, all reproduced; all addressed, the four with code changes
with tests written first.

| Id  | Finding | Resolution |
|-----|---------|------------|
| S1  | An unchanged watch comparison cost the watch's largest past value: the identity table, the storage arrays and the buffers only grew, and every comparison cleared the whole table (1,470 µs per call and 40 MB kept after a list of 1,000,000 lists became `[[1]]`). | The table empties only the buckets a comparison used; table and buffers shrink when a comparison uses under a quarter of them (amendment 36). About 2 µs per call. |
| S2  | Inspecting a map cost its removed entries at every visit, scanned before the walker asked for the entry, even past the entry total (1,055 ms for a map of 999,999 removed entries referenced 1,000 times). | The walker asks before it skips, and the text skips at most 100,000 removed entries in all, then leaves each map's other entries out (amendment 37). About 1 ms. |
| M3  | The text cut could split a surrogate pair or an escape, leaving a lone high surrogate or `\` before `…`. | The cut falls between code points and before an escape that does not fit (amendment 38). |
| M4  | A string was quoted whole before the text was cut: 81 ms and a full copy for a 33.5M-character string. | Only what fits the room is quoted (amendment 38): about 47 µs. |
| M5  | A change in sharing scripts cannot observe was reported as a change (known limit, design 14). | No code change; the `Vm.watch` Javadoc says it (amendment 39). |

Also checked, outside the round's scope: on a metered engine, removing a map's sequential `i32` keys in insertion
order is quadratic, unlike the unmetered path (with no limits: 50,000 keys 2.9 s, 100,000 keys 10.8 s, 200,000 keys
35.7 s; unmetered 6, 8 and 11 ms; metered in reverse order or with scattered keys 7 to 15 ms). The metered index
(milestone 8 design EB5) has `2 × cap(length)` slots and spreads a hash by `h ^ (h >>> 16)`, so sequential keys fill
one contiguous cluster; a removal deletes its slot by backward shift, which scans to the end of the cluster, and so
removing from the cluster's front scans it all every time. The scan is charged (`clusterAfter`), so a budget bounds
it. Not fixed: a stronger spread or another deletion scheme changes every metered map's index and probe charges,
and with them the recorded charges and goldens, which is not a small change.

Not probed by the reviewer: host arrays and function values capturing collections under a watch, the VM size after
released console result cells.
