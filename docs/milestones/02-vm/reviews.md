# Milestone 2: reviews

## Design review, round 1

Reviewer: fresh-context agent, given the brief, the design, DESIGN.md, LANGUAGE.md, the milestone-1 records and the
code. It checked claims with throwaway programs on JDK 25 (`MethodHandleProxies` with a non-public interface,
`OmitStackTraceInFastThrow` producing traceless exceptions, the cost of a `SwitchPoint`-guarded `MutableCallSite`
behind a proxy: 2.51 ns against 2.50 ns unguarded), and confirmed the PCG32 and Lemire specifications. Verdict: 1
blocker, 4 should fix, 4 minor. All findings are addressed in design.md.

| #  | Finding | Resolution |
|----|---------|------------|
| B1 | A host function called by an initialiser could load a second module of the same name, or retire a global the module is linked to, because the checks and dependant registration happened only around the initialiser. | 2.5: the name is reserved and the module registered as a dependant before the initialiser runs (state *installing*), both undone on a trap; 4.1 counts installing modules; Java tests for both cases. |
| S1 | Host-function traps took their script stack from the cause, which can be empty (`OmitStackTraceInFastThrow`) or foreign. | 9: the trap is created in the handler with its own stack trace, as DESIGN.md 5.6 plans for M3; only `call depth exceeded` keeps the cause's. |
| S2 | `Class<?>` cannot name later types (structs, collections, function types). | 1.2: a public `ScriptType` token (`I32`, `F32`, `BOOL`, `STRING`, `VOID`, factories in later milestones); the internal hierarchy is renamed `Type`. |
| S3 | Host interface requirements unstated; the examples' package-private interfaces fail; generic interfaces erase. | 1.2 "Host interfaces": public, non-sealed, one abstract method, package exported unconditionally; lookup and exception stated; examples made public; `Supplier<String>` rejected; `IsolatedLayerTest` covers a named module. |
| S4 | Snippet sections could not test the cache (padded texts, internal entry). | 12.2: sections bypass the caches and test meaning after a redefinition; caching is tested in Java (13). |
| 1  | A handle call may compile deep in a recursion. | 6.4: documented on `vm.snippet`, precompiling advised; the warm-up runs the relink path (10.2). |
| 2  | Map order, dependency order and snapshot cost unspecified. | 4.1 definition order (`LinkedHashMap`); 4.2 dependencies in source order; 7.1 only `vm.definitions()` snapshots, the VM's own compilations use the live map. |
| 3  | API gaps: no untyped off-thread snippet, cache entry of `vm.snippet(CompiledSnippet)`, `vm.variable` of a non-variable, naming. | 1.2 and 6.3: `compileSnippet(text, definitions)`; installed snippets enter the VM cache; 3.5: `IllegalArgumentException`; naming rationale recorded. |
| 4  | `StringCell` departs from DESIGN.md 5.2's `ReferenceCell` without a record. | 2.3: recorded as a refinement, `ReferenceCell` for Java objects in M3. |

## Design review, round 2

Reviewer: a new fresh-context agent, given the same documents plus the round-1 record. It measured on JDK 25 that the
first execution of an `invokedynamic` of a new erased shape spins `LambdaForm` classes at the executing depth even
when the call site is a pre-existing `MutableCallSite`, that `Class.getMethods()` lists redeclared `Object` methods as
abstract while `asInterfaceInstance` accepts such interfaces, and that sealed interfaces are rejected. Verdict:
**0 blockers**, 3 should fix, 4 minor. Round-1 resolutions hold, B1 only in part (finding 1). **The design phase
passes.** All findings are addressed in design.md.

| # | Finding | Resolution |
|---|---------|------------|
| S1 | The *installing* state was undone only on a trap; a failure while defining the class, or a non-trap error, left it forever. | 2.5: class definition and linkage first (no VM change), then reservation and registration, undone in a `finally` on every abnormal exit; Java tests. |
| S2 | A snapshot from another engine would fold that engine's constants into this engine's code. | 7.2: `compile` and `compileSnippet` reject a foreign snapshot; test (13). |
| S3 | The warm-up cannot link the call shapes of host functions defined later. | 10.2: each new shape is pre-linked once per process, when a host function of that shape is defined, by a generated linker unit; coverage test with an unwarmed shape. |
| 1 | 7.3 checked only installed names. | 7.3: installed or installing. |
| 2 | The snapshot's contents and immutability were unclear. | 7.1: immutable definition records (kind, signature, identity token) in the copied table; mutable state kept apart on the VM's thread; module names removed. |
| 3 | "Exactly one abstract method" rejected interfaces redeclaring `Object` methods. | 1.2: JLS 9.8's rule. |
| 4 | DESIGN.md 5.4's adapter row and duplicate builder paths unrecorded. | 17: the row moves to the milestone that generates adapters; 1.3: duplicates on a builder are an `IllegalStateException`. |

## Plan review, round 1

Reviewer: fresh-context agent, given the brief, the design and its reviews, the plan, the project documents, the code
and the parent's static-analysis configuration. It checked that the JDK rejects `.` in dynamic-constant and
`invokedynamic` names, and in the JDK 25 sources that `ConstantCallSite` and `MutableCallSite` link through different
`LambdaForm`s. Verdict: 0 blockers, 9 should fix, 8 minor. All findings are addressed in plan.md, section "Amendments
from the plan review, round 1" (numbers below); design 1.2 and 3.1 aligned.

| # | Finding | Resolution |
|---|---------|------------|
| S1 | Dotted paths are invalid class-file member names, and the failure would surface as E0209. | Amendment 1: `.` becomes `$` in every linkage name; tests. |
| S2 | Step 2 contradicted itself on when module variables are declared; a forward use would miss E0225 or resolve to a global. | Amendment 2: declared up front; script for a forward use shadowing a global. |
| S3 | `invokeWithArguments` cannot be used under the parent's Checkstyle. | Amendment 3: JDK interface proxies for `call`, the linker and `evaluate`. |
| S4 | Pre-linking through a `MutableCallSite` does not cover `ConstantCallSite`s. | Amendment 4: both kinds, normal and throwing targets; coverage with an engine-level function. |
| S5 | No access path from the test host to a `Vm`'s runtime. | Amendment 5: `ApiAccess.runtimeOf(Vm)`. |
| S6 | `$initialize` would be callable as an "exported" function. | Amendment 6: function names must be identifiers. |
| S7 | Where the warm-up runs, given that it needs VM machinery. | Amendment 7: a `WarmUp` holder class triggered by `VmRuntime`'s constructor. |
| S8 | No concurrent compilation test. | Amendment 8. |
| S9 | No test of a non-trap failure in an initialiser. | Amendment 9. |
| Minor 1–8 | `rollDie` needs step 6; trap kind order; E0230 wording; the linker's `String` target and throwing path; no `+` in support classes; stale step-2 text and undecided linkage indices; engine records and copy-on-write; documents and missing tests. | Amendments 10–17. |

## Plan review, round 2

Reviewer: a new fresh-context agent, same inputs plus the round-1 record. It checked the round-1 amendments against the
code and the JDK 25 sources (`Invokers.callSiteForm` keys `invokedynamic` linker forms by basic type, so pre-linking
erased shapes is sound; `addExports`/`addReads` do not block unloading). Verdict: **0 blockers**, 2 should fix, 9
minor; all 17 round-1 amendments hold. **The plan phase passes.** All findings are addressed in plan.md, section
"Amendments from the plan review, round 2".

| # | Finding | Resolution |
|---|---------|------------|
| S1 | Snippet validity checked only linked records; a redefined constant would leave a stale snippet. | Amendment 18, with a test. |
| S2 | Where definitions, slots and caches live, and what an engine-less warm-up runtime means. | Amendment 19: `VmRuntime`/`internal.vm` hold them, with an internal `EngineState`. |
| Minor 1–9 | The sorted-warnings example was already sorted; E0241/E0242 spans; caps in report order; dotted assignment codes; `ConstantCallSite` wording; snippet invoker shapes; snippet size; setup placement; isolated-layer interfaces. | Amendments 20–28. |

## Implementation review, round 1

Reviewer: fresh-context agent, given the brief, the design, the plan with its amendments, the earlier reviews, the
project documents and the code (`5c63d36..373f235`). It built a copy and ran throwaway probes: snippet relinking across
type changes, precompiled snippets after constant redefinition, engine-cache variants across VMs, reentrant
redefinition inside a snippet, install after retire-and-recreate, namespace conflicts, initialisation-order errors,
eight concurrent VMs on one engine, and the README example. All behaved as specified. Verdict: 0 blockers, 1 should fix,
2 minor; all addressed in `c26195f` (plan amendment 42).

| # | Finding | Resolution |
|---|---------|------------|
| S1 | Name reservation and dependant registration ran before the `try` whose `finally` undoes them; a stack overflow there would leave the module installing forever. | Both moved inside the `try`; a test with a registrar failing partway (written first, failing before the fix); DESIGN.md 5.11 wording. |
| Minor 1 | `vm.evaluate("gold += 100")` fails with E0102, surprising at a console. | Grammar kept (design 6.1); rule documented in LANGUAGE.md 11.2 and the snippet Javadoc; script test `snippets/statementNeedsSemicolon`. |
| Minor 2 | No test of several VMs of one engine on different threads. | `ConcurrentVmsTest`: eight VMs, shared engine cache under eviction, engine constant and function, redefinitions every round. |

## Implementation review, round 2

Reviewer: a new fresh-context agent, same inputs plus the round-1 record, steered to what round 1 did not probe: the
compiler (checker order, shadowing, E0239, dotted places, constant folding, snippet typing), code generation (linkage
determinism, split initialisers with 3,000 variables, 1,500 dotted globals, size estimates, stack frames), the sandbox
allowlist and audit, unloading (nothing static or cached pins a script class loader), the public API, the benchmarks
and readability. About 90 throwaway probes found no wrong behaviour; the round-1 resolutions hold. Verdict:
**0 blockers**, 0 should fix, 2 minor. **The implementation review passes.** Both minors are addressed in `8231ef3`
(plan amendment 43).

| # | Finding | Resolution |
|---|---------|------------|
| Minor 1 | An untyped `CompiledSnippet` cannot be installed or run through the public API; the Javadoc only hinted that it fills the engine cache for `vm.evaluate`. | Javadoc of `Engine.compileSnippet`, `CompiledSnippet`, `Vm.snippet` and `Vm.evaluate` says so plainly; no API added. |
| Minor 2 | `export var v = 1;` dropped the declaration, so each use of `v` also reported E0201. | The parser reads the declaration as if `export` were absent after reporting E0108; scripts extended with a use (failing first). |
