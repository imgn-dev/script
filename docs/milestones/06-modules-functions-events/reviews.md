# Milestone 6: reviews

## Design review, round 1

Reviewer: one fresh-context agent, given the brief and the design at `4241622`; it probed the behaviour of JDK
25.0.5's `MethodHandleProxies` and checked the existing tests and diagnostics it cites by reading them. Verdict:
**1 blocker**, 12 should fix, 14 minor. The orchestrator decided the direction of B1 (fingerprints over the transitive
closure of the types an export reaches), S3 (scoped function values on a VM-owned arena), S12 (the systematic tables
are required tests) and m13. All findings are addressed in design.md; none is rejected. Five are resolved otherwise
than, or more precisely than, proposed: S3, S4, S8, m9 and m14, as their rows say.

| #   | Finding | Resolution |
|-----|---------|------------|
| B1  | Install checks fingerprinted only the signatures of the exports a module uses, so a changed layout of a type it never names (`a.apply(a.make())`), or a changed field default, passed silently or failed with a raw `WrongMethodTypeException`. | 6.5: the interface fingerprint covers the transitive closure of the types each used definition mentions (fields in order with types and defaults, variants, method and operator signatures, through `Option`, `Result`, collections and function types, of any module), for published definitions too; `install` checks every one before linking and throws `DefinitionsChangedException` naming the first difference. 6.9 cases: field swap, retype, changed default, variant added to a type reached only through a result, and the `compileAll`/`load`/`install` path. |
| S1  | `removeWhere` marks set in an abandoned pass 1 survived a trap and removed the wrong elements later. | 4.2 step 4: pass 1 writes every index's mark, set or cleared, so no stale mark is ever read. 4.3 case: a trapping predicate, then an always-false one that removes nothing. |
| S2  | `removeWhere` and `sortBy` pinned and checked only the list, not its path, so `squads.clear()` in the predicate could release `members` under pass 1. | 4.2 steps 2 and 3: the whole path is resolved (`collection is borrowed` if any storage on it is lent) and every collection on it pinned root first, as `for var` does; the same for `sortBy` and `sortByDescending`. 4.3 case for both members. |
| S3  | A capturing lambda passed to a script function allocated even when the callee only calls it, against the brief's "avoid allocating for function values that never leave the scope". | Adopted as decided, with one deviation. 2.2 and F11 (nine numbered rules): a lambda literal that captures and is written directly as an argument of a script call is a **scoped value** from a VM-owned arena kept with the pin stack (a `SCOPED` entry, popped by `unwindTo`); its captures are operands of the call (R3-protected, aliases copied), so it holds no counted reference; it is borrowed, never owned or released; a retain copies it to the heap (F4's creation), a protection does nothing. Rule 6 enumerates every location a function value can be written to and the retain on each path. Rule 7 covers traps, `Error`s and re-entrant host entries; rule 8 the checks (`VmInvariants`: arena empty at depth 0, no root reaches a scoped value; borrow checker: arena objects never reused and poisoned on pop, borrowed scoped references checked live at last use); rule 9 the cost. **Deviation:** the arena is not a root set of the recount, since it holds no counted reference and the recount runs with it empty; an invariant checks that no root reaches it instead (16). **Cost, stated honestly:** the mortal retain keeps a single test; immortal and scoped values share the slow path, which needs a second test, so an immortal retain costs one test more than before. 3.1, 3.2, 3.3 (ten cases), 13 (table 5, allocation, poisoning), 15 (`LambdaBenchmark.scoped`, ≤ 1.25×, 0 B/op), 17 (M10: a suspending call takes no scoped argument) and 18 (the promise is now kept) are updated. |
| S4  | Proxies were bound to an adapter method of the converting unit and cached in the function's immortal value, pinning snippet classes and blocking M7's unloading; 10.3 contradicted 5.2. | 5.2: adapter methods live in the **engine's** adapter units (the reviewer offered VM- or engine-owned; engine-owned, since adapters depend only on a function type and an interface), generated at the host's depth when a unit that needs a new pair is installed or linked; a proxy references the engine's unit, its VM and the function's own class, never the converter. 5.3, 10.2, 10.3, 12, 16 agree. 13: a snippet converting a published function is collected after eviction (`WeakReference`). |
| S5  | The first `asInterfaceInstance` for an interface defines a hidden class at script depth. | 5.2 "Warm-up": `Engine.Builder.build()` creates one proxy per declared host functional interface and pre-links the adapter's shape. 13: `WarmUpCoverageTest` covers a first conversion deep in a recursion. |
| S6  | Freezing deep-copied shared data exponentially. | F8 and 5.2: identity-memoised freezing through a work list, linear in the distinct objects; M8 charges per object copied (17). 13: the 40-level case freezes 41 storages. |
| S7  | A published function taken as a value ignored a later replacement, so `spawnWave(3)` and `f(3)` disagreed. | 1.4: a value taken through a global path is the path's: a path slot targeting the global call site's invoker (2.1, 7.2, new `GlobalFunctionValue` linkage), identity `global` + path (1.6), bound by M7 to the current owner (17); through an import or own name it stays the module's. A host-defined path is not a value even after replacement (7.3). 7.4 case. |
| S8  | A failed installation's function subscribed by another module trapped at every later raise. | 2.5, F10, 9.5: a failed installation also cancels and releases every registry entry whose value's slot is its own, whoever owns the entry (the reviewer's first alternative; skipping retired slots in the dispatcher would keep dead entries and their captures forever). 9.7 case. |
| S9  | E0239 missed lambdas created in called functions and calls through values. | 1.4: a function uses the module variables of the lambdas written in it and of the named functions it takes as values; 11 lists E0239's change; 13 has the `make` script. |
| S10 | Inlined lambdas left `return`, exits, frames and static checks open. | 4.2: `return e` stores the element's result, unwinds to the body's entry depth, releases the body's owned locals and continues; no frame of its own (the enclosing function's at the lambda's line); other code for rule 7, so no E0285 or W0007, with the run-time checks covering it. 4.3 case. |
| S11 | Immortal run-time values could not be "recreated"; subscription handles and the fingerprint hash were unspecified for saving. | F3 splits installation constants from immortal run-time values; 17 saves the former as identities and the latter like mortal values with their flag; handles are saved as references to their entry (path and order key), a cancelled entry as a shared cancelled marker; 1.6 names the hash (first 64 bits of SHA-256 of the canonical text, UTF-8), pinned by a golden test (13). |
| S12 | Testing lacked the systematic tables that found M5's bugs. | 13: five required tables, run with `VmInvariants`, `BorrowChecks` and verification (function scalars × replacement forms; callee positions × places × effects; capture sources × changes × lambda forms; `removeWhere`/`sortBy`/search actions × receivers × inlining; scoped values × retain sites); 3 and 13: the borrow checker records each captured storage's version at creation and checks it at every capture read. |
| m1  | Ordinal of lambdas was ambiguous. | 1.6: every lambda literal counts, whatever the compiler makes of it; 13 tests that a change of form does not shift ordinals. |
| m2  | A direct lambda mentioned in another direct lambda's body needed hidden locals the other method lacks. | 2.2: such a mention is not a callee position, so the lambda allocates (simpler than passing the locals on). |
| m3  | The register rule forbade the wrappers 8 plans for M9. | 2.3: restated as "never wrapped by code that writes return registers, allocates script values or runs script code". |
| m4  | Dispatch step 5 undid a protection already undone on the trap path. | 9.5: step 5 is `unwindTo(recorded depth)`, idempotent. |
| m5  | `compileAll` both returned and threw. | 6.4: it throws one `CompilationException` with every source's diagnostics and returns nothing if any source fails. |
| m6  | Replacement left the host bridge, snapshot, unused permission and later host definitions open. | 7.3: retarget to `f$host` inside the host function's wrapper; permissions are in the snapshot and rechecked at install; an unused permission changes nothing and the host may still redefine meanwhile; once module-owned, the host can never define the path again. 7.4 cases. |
| m7  | E0305 breaks `HostCallsTest` and `RecordMappingTest`. | 13 lists them among the existing tests that change. |
| m8  | A cancelled entry kept its released value alive through handles. | F9, 9.6: the entry's reference is cleared after the release. |
| m9  | Generic functional interfaces had no mapping. | Resolved more precisely: 5.1 applies language 10.2's erasure, so `Predicate<Monster>`'s method takes `Object`, which maps only if the host declares `Object`; otherwise E0292 (11). |
| m10 | Callbacks invite calls from other threads. | 5.3: the Javadoc of `Vm` and `Engine.Builder.declareClass` warns in `vm.function`'s words; no thread check, as nowhere else in the VM. |
| m11 | `sort()` relied on unobservable stability and the JDK's algorithm. | 4.2: `sort()` uses the runtime's stable merge sort, never `Arrays.sort`, so results are the same bits on every JDK. |
| m12 | Shapes did not say which module's type they record. | 6.6 note (a): a shape built for `a.Damage` in any module records `a.Damage`. |
| m13 | The searches belonged with the inlining step. | 14: step 4 holds direct and scoped lambdas, inlining and the searches; step 5 only the members that pin. |
| m14 | Accessor exceptions in a host raise had no stated outcome. | 9.4: they reach the host unchanged and no handler runs. Applied to adapter methods too (5.2), which previously turned them into a trap at the conversion's line, a frame the engine-owned adapters no longer have. |

## Design review, round 2

Reviewer: one fresh-context agent, given the brief and the design at `3eeae04`; it checked the claims about `PinStack`,
`HostEntry`, `ColumnStorage.retain`, `Storage` and `VmCounts` against the code, and tried every write site of a scoped
value. Verdict: **0 blockers**, 4 should fix, 12 minor; F11's memory model holds, each defect has a local fix, and the
design passes. The orchestrator took the reviewer's fix or stated decision for each finding, narrowed m1 to the layout
(with signatures checked per member used) and asked for m12's line for the owner. All findings are addressed.

| #   | Finding | Resolution |
|-----|---------|------------|
| S1  | A scoped lambda's capture of a pinned collection saw an alias write made by a later operand; 1.3 and 3.2 claimed a copy. | F11 rule 3: a scoped lambda's captures are operand reads for E0289. 1.3 and 3.2 corrected per lambda form (allocating and direct copy, scoped holds it uncounted or lent, inlined reads in place); 3.2's table, a 3.3 case and a table 3 row in 13. |
| S2  | Freezing copied only mortal objects reached through captures, so it could share a scoped one with Java. | F8, 5.2 step 1 and F11 rule 6 copy every mortal **or scoped** object reached; a 3.3 case stores a wrapper of a scoped parameter for Java and calls it after reuse. |
| S3  | Tests never exercised arena reuse; poisoning did not reach retain, freeze or protect. | F11 rule 8: a popped state that `retain`, `toJava` and `protect` test first; the scoped cases of 3.3 and table 5 run with the checker on and off, outputs compared (3.3, 13); the reuse is by a different lambda with more captures of each kind. |
| S4  | The `log.add(fn() => log.length)` case contradicted the capture rules for module variables. | 3.3: 0 on a local, 1 on a module variable (read live); 3.1 states its example is inside a function. |
| m1  | Fingerprints included method and operator signatures, rejecting compatible changes. | 6.5: a type's fingerprint covers its layout only (fields with types and defaults, variants with fields), memoised per type per installation; each method or operator an importer calls is a recorded definition with its own signature. Two 6.9 cases. |
| m2  | A saturated function value became immortal while holding mortal captures. | F3: a retain that would saturate a function value returns a heap copy. |
| m3  | The acyclicity argument said no value reaches a registry entry. | 3.1: a `Subscription` handle does, through an uncounted edge that the recount and M7's cycle check do not follow. |
| m4  | `pushScoped`'s order under `OutOfMemoryError`; arena retention. | F11 rule 2: grow, push (recording the arena index), take; a pop sets the top from the index; rule 8 checks the top against the `SCOPED` entries; 17 records retention under M8's VM size. |
| m5  | Avoidable copies of scoped values. | F11 rule 6 and 2.2: a direct lambda's capture of a scoped value is borrowed. The repeated-store cost is documented in 2.2, F11 rule 6 and language 6.11's performance note (19); no memoised copy. |
| m6  | Failed installations did not cancel entries wrapping their values. | Decided as stated: the direct-slot rule stays; 2.5 and 9.5 document the wrapped case (traps per raise, reported to the listener, M8's fault hooks the remedy), a 9.7 case, and the language chapter (19). |
| m7  | Table 5's Java and registry rows needed later steps. | 14: step 4 covers the rows it can reach; steps 6 and 11 add theirs. |
| m8  | Counter encoding and cost claim were inconsistent. | 10.2: `Counted` holds `holders`, the version and `next`; `Storage` keeps its flag; `FunctionValue` encodes its state in `holders`. F11 rule 9: "a `null` test and one unsigned comparison", for retain, protect and release. |
| m9  | The invariant claimed to see every frozen copy. | F11 rule 8 names what it walks (proxies cached in installation constants); the S2 test covers the rest. |
| m10 | Underspecified points. | 6.4: earlier batch sources' publications are in later ones' snapshots, and a use not ordered after its publisher is a new code, **E0310** (11, 6.9, step 9). 7.2: `ImportedVariable` on the owner's cell, by path. 2.2: calling a direct lambda is a script call. 4.1: `sortBy`'s lambda takes its parameters from `T` and its result from its body, then E0293. 11: E0206 among the reused codes (and E0289 with its new reach). |
| m11 | Exceptions after the script returns had no attribution. | 5.2 and 8: they carry no module and are no module's fault for M8. |
| m12 | The time-per-module deferral needed to reach the owner. | 18: a line for the owner, to be flagged in the milestone report, that per-module timing is delivered in milestone 9. |

## Plan review, round 1

Reviewer: one fresh-context agent, given the brief, `design.md` and `plan.md` at `3f38866`; it checked the interim
rules for reachable half-features, sampled 32 names against the code (29 correct, 3 wrong or incomplete, 2 imprecise)
and traced each design section to a step. Verdict: **0 blockers**, 7 should fix, 16 minor; the plan passes once they
are addressed. The orchestrator took the reviewer's fix for each finding, decided S7's re-cut (merge the two document
steps, split exports from imports) and the overrun policy, asked for S1's single predicate and injected mortal value,
and decided m14 in the design; per-module time stays in milestone 9 and the orchestrator flags it to the owner. All
findings are addressed.

| #   | Finding | Resolution |
|-----|---------|------------|
| S1  | Step 2's immortal values hide counting bugs (F3 makes their retains no-ops), and several M5 sites test `instanceof CollectionType` directly, so a function type silently takes the "not counted" branch. | Refinement 6 and step 2: a sealed `CountedType` (`CollectionType`, `FunctionType`) replaces every `instanceof CollectionType` meaning "counted" (the sites named) and the private copies of `holdsCollection`; step 2 classifies the others. Refinement 16: tables 1 and 2 also run every step-2 row with a mortal value built from Java and injected into a module variable. "Order of the steps" and Risks corrected. |
| S2  | `function unavailable` would be attributed to the caller's module, since `ScriptTrap` takes its module from the innermost frame. | Step 6: the retired handle throws a trap created with an explicit module (`ApiAccess.Factory.newScriptTrap(kind, moduleName)`, a package-private `ScriptTrap` constructor); frames unchanged; `moduleName()`'s Javadoc gains the exception; `JavaCallbacksTest` and `ModulesTest` (step 8) assert it. Design 2.5 states the mechanism. |
| S3  | Scoped cases outside `functions/scoped/` never ran with the checker off. | Refinement 13 and table 5: every scoped case of design 3.3 lives in `functions/scoped/`, from whichever step adds it; steps 6, 8, 11 and 12 place theirs there; step 13's audit checks it. |
| S4  | Step 11 (was 10) lacked design 3.3's trap in a scoped lambda through the dispatcher. | `EventsTest`: a handler whose scoped call traps, the next handler's scoped call works, arena and pin stack at depth 0, `VmInvariants`; a `functions/scoped/` script ending at the trap. |
| S5  | Step 12 (was 11) lacked the `Subscription` refusal of `vm.function` and `vm.call`. | Step 12: design 10.1 (changed behaviour), `HostCalls` and `ExportedFunction` with Javadoc, `VmTest` for a parameter, a result and a struct field. |
| S6  | The install-trap directive was under-specified. | Refinement 3: `expect:` lines may follow; the directive goes on the line of the innermost frame, wherever it is; several install traps, at most one `expect trap` after them; kind by description; under `load together` an install trap ends the batch and the runner goes on with the next snippet section. Step 9 tests the batch combination. |
| S7  | The 15-step cap and the overrun policy contradicted each other; steps 3 and 7 were oversized. | Steps 14 and 15 merged into step 15, "Documents and final check" (two commits allowed); step 7 split into 7 "Exports" and 8 "Imports", `import` rejected by the parser in between; old steps 8–13 renumbered 9–14. Overrun policy at the top of the plan and in Risks: the same agent finishes an oversized step in a second commit, recorded as an amendment; no new step. |
| m1  | E0108 before `on` could not be written cleanly in the exports step. | Moved to step 11's scripts; E0108 before `import` likewise moved to step 8. |
| m2  | `CompilerRuntimeTest` and `SandboxAuditTest` have no `Object.<init>` row. | Sentence removed from step 6; the allowlist chapter's row is removed in step 15. |
| m3  | `HostCallsTest` also exports a function over a private `Bag`. | Step 7 names `Point`, `Outcome` and `Bag`. |
| m4  | Step 6's fixtures did not cover its tests; `Named` is already a declared functional interface. | Step 6 lists `Callbacks.runCatching`, the three `refuse` parameters (`LongUnaryOperator`, a two-method interface, `Predicate<Monster>`), `Monster` (moved from the events step, refinement 12) and a host function `callTwice`. Step 2 notes `Named` and `Overloads.meet(Named)` for `valueNotYetConverted`. |
| m5  | The interim search file could also get E0290. | Step 3: its lambdas are written with typed parameters. |
| m6  | The events step named no class for registry entries. | Step 11 creates `support.Subscription` as the entry class (value, owner, order key, cancelled flag); step 12 adds `cancel()` and the script type. |
| m7  | The pre-linking of cross-module and event call shapes was left to `WarmUpCoverageTest`. | Step 8 pre-links each script call site's erased shape at install, step 11 each event's shapes at `Engine.Builder.build()`, both through `HostCallShapes`. |
| m8  | Some script tests could not check what they claimed. | Moved to Java: the cross-module trap's module and frames (`ModulesTest`, step 8), a trap in a replacement (`GlobalPublishingTest`, step 10), `add` after `collection modified during iteration` (`OwnershipTest`, step 5). |
| m9  | Rows of design 3.2, 5.2, 7.3, 9.5 and 9.7 had no test. | `EventsTest` (step 11): a JVM `Error` in a handler, the suppressed second trap, namespaced event paths and their frames. `GlobalPublishingTest` (step 10): a host path still no value after replacement (E0207), the same proxy for the same published path. |
| m10 | Step 1 is a layer, not a feature. | "Order of the steps" states design 14's "riskiest first" justification. |
| m11 | Step 1's "Done when" overclaimed. | "Steps 2 to 4". |
| m12 | Refinement 15 corrected a design text already correct. | The correction clause is gone. |
| m13 | Refinement 11 makes the immutable `ColumnShape` hold scratch, per installation and shape. | Refinement 11 states the cost and why it is sound; step 5 updates `ColumnShape`'s Javadoc and records the cost. |
| m14 | Constants of function type were unspecified. | Design 1.2 rule 5: a named function (own, imported, published), another such constant or a capture-free lambda is a constant expression, all immortal; anything else E0226. Exported and published ones are linked, not folded, with a type-only fingerprint (6.2, 6.5, 6.6, 10.3, 11). Planned in steps 2, 3, 7, 8, 9 and 10. |
| m15 | Small gaps in step texts. | Step 11: F9 and 3.2's raising and dispatch rows; step 8: 3.2's cross-module read row; step 4: `lambdaCalledWhereWritten` under existing tests; step 5: E0216 on a `let` and E0285 with `reorder`. |
| m16 | The per-module-time deferral was left to the final report. | The plan's front matter: the orchestrator raises it with the owner before step 1; traceability rows 18 and the brief's attribution item say so. |
| —   | Refinement 9's `EngineState` field is new; refinement 6 omitted the direct `instanceof` sites. | Refinement 9 says step 1 adds the field; refinement 6 names the sites (S1). |

## Implementation review, round 1

One reviewer with fresh context, attacking with probes. Verdict: 0 blockers, 1 should fix, 2 minor. Fixed in one
commit; plan amendments 116 to 118.

| Id | Finding | Resolution |
|----|---------|------------|
| S1 | A recursive type met again inside a function type counted as 0 parameter slots (amendment 105's gap), so a call through a value of more than 255 JVM slots compiled and `vm.load` threw `IllegalArgumentException`. Reproduced. | `TypeContainment` measures the function types of a recursive group again with the completed sizes and reports E0258; scripts for a field behind `Option`, mutual recursion, an enum variant, `List`, `Map`, `Result`, at the limit and one past it. The exported limits (251, 253) already counted exact layouts; tests added. |
| m1 | A snippet using a publication whose signature names a module type was refused in another VM of the engine with "changed from X to X". Reproduced. | A snippet's dependency on a publication carries the publication's fingerprint; `GlobalState.validate` and `EngineSnippetCache.isCurrent` compare it, and the message names what changed. Two tests in `GlobalPublishingTest`; skipping the comparison fails the second. |
| m2 | The language reference did not say that `call depth exceeded` in a handler ends the dispatch without calling the listener. | Table 12.5, design chapter 5.6 and design 9.5 say so; `EventsTest` also covers the later handlers. |

Probed and found sound: 33 ways to retain a scoped value (checker on and off), the arena after traps, fingerprints
and batches, failed installations, subscribing and cancelling during a dispatch, listeners that throw, the event
bridge's audit mode, predicates that change their receiver. Not reached, left to round 2: callback interfaces with
erased, default, inherited or overloaded methods, frozen copies, a replacement permission withdrawn between
compilation and installation, the stability of `sortBy` at large sizes, test quality.

Left open: E0283 (and E0262) reported after the error of an erroneous written type on a collection literal; a fix
needs a general rule for literals whose expected type is an error.

## Implementation review, round 2

One reviewer with fresh context, attacking round 1's fixes and the areas round 1 did not reach. Verdict: 0 blockers,
1 should fix, 1 minor. Fixed in one commit; plan amendments 119 and 120. The fixes were not reviewed again.

| Id | Finding | Resolution |
|----|---------|------------|
| S1 | `Engine.Builder.build()` threw `IllegalStateException` when a declared callback interface inherits its method from a non-public interface: the warm-up called the method by reflection on its declaring interface. `defineFunction` refused the same interface. Reproduced. | `HostInterfaces.handleOf` finds the method with `MethodHandles.publicLookup().findVirtual` on the host interface itself; the warm-up and `boundMethod` use it, and the adapter units name the host interface. Tests in `JavaCallbacksTest`, `HostFunctionsTest` and `EventsTest`. |
| m1 | Fingerprint difference messages printed Java enum names for variants (`variant X POSITIONAL(0: i32)`). Reproduced. | Variants are written as declared (`Hit(i32)`, `Hit { amount: i32 }`, `Miss`); `InterfaceFingerprintTest` checks the whole message of each case. |

Probed and found sound: round 1's slot fix on nested, cyclic and inferred function types; snippet fingerprints
across VMs and the engine cache; callback interfaces with bridge, default, static and `Object` methods; frozen
copies after later changes, from another thread and after the call returns; replacement, including a permission
moved between compilation and installation and a replacer that fails; `sortBy` on 40,000 structs with NaN and
signed-zero keys, a key function that traps midway, `removeWhere` at its edges; assertions removed from earlier
tests. Not reached in either round: readability beyond method lengths, sampling `CaptureCoverageTest`,
`ScopedValueCoverageTest` and `EventsTest` assertion by assertion, an object-level proof that nothing mortal stays
reachable from a proxy, and the audit of adapter units beyond interface shapes.
