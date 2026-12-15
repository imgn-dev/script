# Milestone 8: Limits and fault handling — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N", its rules by their ids: MS, MT, EB, CD, AL, VS, TR,
TX, FI, ED). It has **10 steps**. Each step is delegated to one implementation agent with a fresh context, which reads
the standing brief it is given, the sections of this plan before "Steps", its own step and any amendment recorded
under its number, the design sections its step lists under **Design**, and the chapters and classes it lists under
**Read** (each directory of `docs/design/` and `docs/language/` has a `README.md` index), plus
`script/src/test/scripts/README.md` when it adds script tests. It works in the worktree
`.claude/worktrees/milestone-8` on the branch `milestone-8`, and ends with `./mvnw -B clean verify` and `./mvnw -B
-Pfast compile javadoc:javadoc` green and **one commit** whose subject says what now works (Conventional Commits,
subject only, at most 50 characters, no body, no attribution lines). Step 10 alone makes two commits, as its text
says. Steps run one at a time, in order; each builds on the commits before it (`git log --oneline baf3b6d..HEAD`
lists them; `baf3b6d` is `main`, milestone 7). Where this plan and the standing brief differ, this plan is the
authority. Each refinement in "Decisions and refinements" overrides the design sections it names; a step reads the
design through them.

**A step that runs out of time** brings the build to green at the **cut point** its text names, does not commit, and
reports exactly what remains. The orchestrator resumes **the same agent**, which finishes the step and makes its one
commit. A step is never split into a new step number.

The chapters of `docs/design/` and `docs/language/` are updated **in the step that changes the behaviour they
describe**, so that no step leaves a document stating old behaviour; step 10 makes the whole-document pass. Where a
chapter disagrees with `design.md`, `design.md` wins. A deviation from this plan found during implementation is
recorded in a section "Amendments during implementation" at the end of this file (the first amendment creates it),
under the number of the step it concerns, and the step's text is changed to say what was built; never made silently.

Review findings are cited as `R1-B1` (design review round 1, blocker 1), `R2-S4` (round 2), `RT-S1` (the targeted
round on event dispatch) and `P1-S3` (plan review round 1); "Traceability" maps each to the step and the test that
close it.

## Conventions for every step

- **Git.** Work only in the worktree, on `milestone-8`. Never push, never touch `main` or git config, never use `git
  stash`, never `./mvnw install`, never spawn agents. One commit per step after the full build passes; no `wip`
  commits, no amend, no rebase, no reset. In any `rm`, literal absolute paths. Scratch work (`main`'s jars, spike
  copies, dumps) goes under `/tmp/claude-1000/s/842572619934/scratchpad/m8-impl/`.
- **Tests first.** The tests of a behaviour before its code; for a bug in existing code, first a test that reproduces
  it, then the fix, reported. Every test this plan names says the bug it catches; a test that cannot fail is not a
  test. Each step that adds an oracle runs its **deliberate break** (a one-line sabotage, reverted) and reports which
  test caught it.
- **Builds.** While working: `./mvnw -o -q -Pfast compile`, `./mvnw -o -q -pl script test -Dtest=<classes>` (add
  `ScriptSuiteTest,FixtureClassesTest` for the suite, `LimitSweepTest` for the sweep). Once, before the commit:
  `./mvnw -B clean verify` and `./mvnw -B -Pfast compile javadoc:javadoc`. The step that adds a costly test reports its
  class time against its share ("Build-time budget"). Never commit a red build.
- **No weakened checks.** No `@SuppressWarnings` in main code; in test code only `@SuppressWarnings("NullAway")` on a
  local variable or a method. No exclusion, `@Disabled`, skipped, loosened or deleted test, no test edited only to
  make it pass. The existing oracles stay on everywhere they run and on every new path: `VmInvariants`,
  `BorrowChecks`, `RegisterDiscipline`, `SandboxAudit` and `ClassFile.verify` on every generated class,
  `StateSchemaAgreement`, `WarmUpCoverageTest`, `ScriptSuiteCoverageTest` (every directory, fixture and trap kind
  documented and tested), the suite round trip, and from step 1 the class digest (refinement 16). If a check seems
  wrong, stop and record the question as an amendment.
- **Existing tests changed on purpose** only where the rule they pin changes, in the step that changes it, named under
  the step; the changed test pins the new rule as strictly.
- **Readability and static analysis** as in the standing brief. Emission of metering code is grouped in methods named
  for what they produce (`emitEntryCharge`, `emitChunkedRangeLoop`), with operand-stack comments. No hash order
  anywhere that reaches charges, sites, reports or bytes.
- **Two modes, one code base.** The unmetered path stays milestone 7's: no metering code is emitted, and the runtime's
  metered work is reached only through twin entry points or one null test next to an allocation (MT6). A metered path
  that is not reached by any test of its step is a gap of that step.
- **Runtime support rules.** New members of `internal.runtime.support` that generated code calls go on the allowlist
  (`CompilerRuntime`), are probed by `RuntimeWarmUp` with a `// warm-up:` marker in the same commit, and the probes of
  metered paths run only in a metered engine's warm-up (design 4.5). No static initialiser, lambdas or string `+` in
  that package. `Meter` is the only new class there besides what a step names.
- **Concurrency of tests.** Test classes run concurrently: no static mutable state in fixtures, the meter's test hook
  is per VM (not static), runtime hooks through `RuntimeHooks` (keyed by thread).
- **Script tests:** one behaviour per file, lower-camel-case names, in the directories of "Suite layout"; new directives
  documented in the suite README and tested in `TestScriptParserTest` in the step that adds them. A file that needs
  metering says so (`// setup: metered`, implied by `// setup: limits`); the main suite run stays unmetered.
- **Benchmarks.** M7's command and noise rule (`docs/milestones/07-serialization-hot-reload/benchmarks.md`: `-f 3 -wi 5
  -i 5 -w 1s -r 1s -prof gc`, every pair wider than 5% reruns with `-f 5`, the ratio taken in the script's favour),
  against `main`'s jars (`baf3b6d`, from `git archive` into the scratch directory, built with `-Pfast package`, nothing
  installed), in the same session, alternately. A metered run adds `-jvmArgsAppend -Dscript.metered=true` (refinement
  10). Each step from step 2 runs only the classes its feature touches and records the results under its own heading
  in `docs/milestones/08-limits-fault-handling/benchmarks.md`; step 10 runs everything.

## Order of the steps

What could invalidate the design comes first: the cost of metering on generated code (steps 1 and 2), the soundness
of transactional rollback (step 3) and the completeness of the VM size's accounting (step 4), the three riskiest
parts the design names. Each brings its oracle with it, so every later step is attacked by them as it lands: the
class digest keeps unmetered code byte-identical from step 1; the consistency sweep (`LimitSweepTest`) runs the whole
suite metered from step 1 and gains a leg with each limit (budget and depth injection in 2, transactional in 3, VM
size in 4, depth weights in 5, runtime charges in 6, bytes in 7, dispatch in 9); `VmInvariants`' "the counter equals
the walk" arrives in step 4 with the accounting it checks. Step 1 builds the metered code with its audit; step 2
measures it on real benchmarks and applies the outcomes decided in advance before anything else builds on the loop
shapes. Call depth (5) comes once the meter's entry shape is fixed; the runtime's charges (6, 7) reuse the twin entry
points and the meter path step 4 builds; fault isolation (8) before the dispatch rules (9), which need its module
indices, its disabled flags and the allocation charges. Step 10 is the record and the whole-document pass.

1. **Metering switch, meter and execution budget** on generated code, with its audit and the class digest.
2. **Measurements**: `LimitsBenchmark`, the investigation outcomes, the sweep's injection legs, both modes.
3. **Transactions** and the one enumeration of the VM's roots.
4. **VM size**: accounting, the walk, the invariant, the cap.
5. **Call depth** in units, per call path; depth restored per handler.
6. **Runtime work** charged in steps; the deterministic map index.
7. **Allocation budget**, capacity policy and caps.
8. **Fault counts, enable and disable.**
9. **Event dispatch under limits**, and the subscription cap.
10. **Examples, benchmark record, documents and dead code.**

This differs from design 21 in six places: the measurements are a step of their own; transactions and VM size move
before call depth and runtime work (risk first, and VM size builds the meter path the runtime charges reuse); runtime
work and allocation are two steps; fault isolation and dispatch are two steps; the sweep, the adversarial files and
the directives are spread over the steps of their limits instead of a step of their own; documents follow behaviour.

## Trap kinds, diagnostic codes and mismatches

No new diagnostic code (design 14). `E0209`'s entry gains the metered case in step 1 (`docs/DIAGNOSTICS.md`).
`TrapKind` gains six kinds, each added by the step that first raises it, with its row in language 15 and at least one
script test in the same commit (`ScriptSuiteCoverageTest` requires it):

| Kind | Description | Step | First script test |
|------|-------------|------|-------------------|
| `EXECUTION_BUDGET_EXCEEDED` | `execution budget exceeded` | 1 | `limits/budget/infiniteWhile.script` |
| `VM_SIZE_EXCEEDED` | `vm size exceeded` | 4 | `limits/size/growthOverCalls.script` |
| `ALLOCATION_BUDGET_EXCEEDED` | `allocation budget exceeded` | 7 | `limits/allocation/listDoubling.script` |
| `STRING_TOO_LARGE` | `string too large` | 7 | `limits/allocation/stringCap.script` |
| `MODULE_DISABLED` | `module disabled` | 8 | `faults/disabledFunctionCall.script` |
| `TOO_MANY_SUBSCRIPTIONS` | `too many subscriptions` | 9 | `limits/events/subscriptionCap.script` |

`CALL_DEPTH_EXCEEDED` becomes a counted trap in metered engines in step 1 (interim weights) and step 5 (units);
`COLLECTION_TOO_LARGE` gains the configured cap in step 7. A limit trap's message appends the configured value and its
unit (TR1): `execution budget exceeded (limit 5000000 steps)`, `call depth exceeded (limit 4096 units)`, `allocation
budget exceeded (limit 16777216 bytes)`, `vm size exceeded (limit 67108864 bytes)`, `collection too large (limit 1000
elements)`, `string too large (limit 1000 units)`, `too many subscriptions (limit 65536)`. `limit()` is present
exactly when a `ResourceLimits` check raised the trap; empty for the unmetered JVM-maximum checks and the
`StackOverflowError` fallback (TR3).

No new `Mismatch` record: a restore whose module owns more subscriptions than the cap is refused (design AL7, step 9),
so `ScriptSuiteCoverageTest`'s mismatch rules are unchanged.

## Exceptions and messages of the API

- `ResourceLimits`: a component ≤ 0 → `IllegalArgumentException` (`executionBudget must be positive: 0`).
- An unmetered engine given a limit other than `NONE`, at `Engine.Builder.build()` or `Vm.setLimits` →
  `IllegalStateException` (`resource limits need an engine built with metering(true)`), MS2.
- `Vm.setLimits` with a `maxSubscriptions` below a module's count → `IllegalArgumentException` (`module 'm' owns 70000
  subscriptions, more than maxSubscriptions 65536`), AL7, step 9. `Vm.setLimits` during a transaction's action, a
  reload or a restore → `IllegalStateException` (`the VM's limits cannot change during a transaction`, `... during a
  reload`, `... during a restore`), TX2, AL7, step 3.
- `Vm.restore` into a metered VM whose `maxSubscriptions` a saved module exceeds → `IllegalStateException` (`the save's
  module 'm' owns 70000 subscriptions, more than maxSubscriptions 65536`), in phase 1, the VM unchanged and usable,
  AL7, step 9: a row of design 5.13.12's exception table, and `Vm.restore`'s `@throws` clause tells it from the
  failures that leave the VM unusable.
- `Vm.transaction` during a call, a transaction, a save, a restore or a reload → `IllegalStateException` (`a
  transaction can start only between calls`); inside the action, `load`, `install`, `reload`, `restore` and
  definitions → `IllegalStateException` (`the VM's modules and definitions cannot change during a transaction`),
  `save` → (`the VM cannot be saved during a transaction`); a rollback that throws marks the VM unusable (`this VM's
  transaction rollback failed; create a new VM`), TX2, TX8. `HostEntryState.setDefinitionsLocked` takes the reason
  its refusal names (a restore or reload, or a transaction), so each refusal keeps its own message.
- `faultCount`, `disableModule`, `enableModule`, `isModuleEnabled` of an unknown module → `IllegalArgumentException`
  (`no module named 'x' is installed`); `reload` of a disabled module → `IllegalStateException` (`enable the module
  before reloading it`), FI2, FI4.

## Interim rules

Each rule names the step that ends it; that step changes the tests that pin it.

1. **`ResourceLimits` grows with its checks** (ends in step 9). Each component is added, with its wither, its value in
   `NONE` and `DEFAULT` and its Javadoc, by the step that enforces it: `executionBudget` and `callDepth` in step 1,
   `maxVmSize` in 4, `allocationBudget`, `maxCollectionLength` and `maxStringLength` in 7, `maxSubscriptions` in 9.
   The record's canonical constructor changes with each; tests build limits through `NONE`, `DEFAULT` and the
   withers, never the constructor, so no test changes for it. No refusal code exists for components not built yet.
2. **Depth weights before step 5.** A metered function's depth weight is its frame count: 1 plus the longest chain of
   unmetered functions it folds; a host entry adds 1; call paths add nothing; `DEFAULT.callDepth` is 4,096 (frames).
   The `StackOverflowError` fallback catches what the interim weights let through. Before step 5, a handler that traps
   in a metered dispatch leaves the depth its frames added until the outermost call ends (ED7 comes in step 5).
3. **Runtime work before step 6.** Runtime operations charge no steps; generated code (entries, heavy branches, loop
   chunks of every form, generated helpers' loops) does. A metered map keeps today's index (tombstones) until step 6,
   so its probe charges are not yet a function of the state.
4. **Allocation before step 7.** Nothing charges bytes; metered storages keep today's capacity policy.
5. **Dispatch before step 9.** A host raise is one call with one share (the outermost host entry's); handler traps are
   uncharged, there is no per-module allowance or kept-trap cap, `budgetOwner()` of a handler's trap is empty,
   `subscriber()` and `omittedTraps()` do not exist yet. A budget trap in a dispatch is an ordinary handler trap: the
   later handlers on the exhausted share each trap at their `enter`, and from step 8 those traps are counted against
   their modules (the bug ED5 fixes in step 9). So **no test of steps 1 to 8 combines a finite budget with a
   dispatch**, other than the sweep, whose checks (invariants, save round trip) hold under either rule; the files and
   cases that do (`limits/events/`, `FaultIsolationTest`'s dispatch cases) come in step 9. Refinement 12's metered
   leg runs under `DEFAULT`, whose execution and allocation budgets are unlimited (MT4), so it combines none.
6. **Transactions** exist from step 3. In a metered VM before step 4 there is no size to set back; before step 8 no
   module is disabled and no fault is counted; before step 9 a host raise inside the action is one more host entry of
   the transaction's one share, and no subscription count exists.
7. **The sweep's legs** grow with the limits: step 1 runs every file metered once (the first run, with the metering
   audit); step 2 injects execution-budget and depth traps; step 3 adds the transactional leg; step 4 the VM size and
   the "size equals the walk" check after every injection; step 7 the allocation budget; step 9 the dispatch checks of
   ED4 and ED7 on `events/` and `traps/` files.
8. **Byte identity.** The class digest (refinement 16) is taken in step 1 from milestone 7's code; it is never
   regenerated. Step 5 changes the event bridge's `finish` call in both modes (refinement 2) and replaces the bridge's
   entries only, listing them in its report; from then on the bridge is the one exception.

## Decisions and refinements

The design's section 22 asked the owner two questions; the owner delegated them, so the design's recommendations are
decisions here: **metering is an engine setting, `Engine.Builder.metering(boolean)`, off by default** (22.2; an
unmetered engine refuses limits and keeps the `StackOverflowError` fallback for depth, as MS5 states, and the Javadoc
of `Engine.Builder.metering` and `ResourceLimits` tells hosts of untrusted mods to build a metered engine); and **a
transaction does not undo script writes to Java fields or to host arrays the host did not opt into saving** (22.1;
documented as a departure). Each refinement below is decided in the step named; step 10 checks the chapters carry it.

1. **Ten steps** (step 1). See "Order of the steps".
2. **The event bridge's `finish` becomes an instance call, in both modes** (step 5; design 12, ED2, ED7 and MS2). The
   bridge (`EventBridgeEmitter`) calls `registry.snapshot()` first and the static `EventRegistry.finish(first)` last;
   nothing in a normal dispatch tells the runtime where it ends, so per-dispatch state (the depth to restore per
   handler, ED7; the shares, allowance and kept traps of ED1 to ED4) cannot be popped. `finish` becomes
   `registry.finish(first)`. A per-VM stack of **dispatch records** (proposal: `DispatchStack` in
   `internal.runtime.support`), reused like the pin stack, gets a record at `snapshot()` and loses it at `finish`;
   `snapshot` charges the dispatch's 6 units of depth before it pushes, so a depth trap there leaves no record, and the
   record holds the depth after that charge, which `trapped` restores and `finish` gives back as it pops. Every runtime
   method of the dispatch that lets a throwable out of it pops the record first, and each record holds the nesting of
   host entries its dispatch began in, which a host entry a throwable leaves pops down to (step 6 amendment 2), so the top
   record is always the running dispatch's. Step 5 creates it with the depth; step 9 adds the rest. The bridge is then
   the one generated class whose unmetered bytes differ from `main`'s (one `aload` and an `invokevirtual`).
3. **Range loops keep their form through lowering** (step 1; dropped by amendment 1.2, then taken up again by
   amendment 2.2 to count a range loop's iterations for its up-front charge, without strip-mining).
   `Lowerer.lowerFor` turns `for i in a..b` into a `BoundStatement.Loop` indistinguishable from a `while`. `Loop`
   gains its range (proposal: a nullable component holding the loop variable, the hidden end local and `inclusive`),
   `null` for a `while`; every place that rebuilds a `Loop` carries it (`Spiller.lowerLoop`, `FunctionMembers`' loop
   at its line 436); the metered emitter strip-mines a range loop over its remaining count, in `long` for `..=` up to
   `i32.max`; the unmetered emitter ignores it.
4. **The sweep's hook is a per-VM test callback** (steps 1, 2; design 16.2; amended by 2.6: the callback is a test
   subclass of `Meter`, which `RuntimeHooks` gives the VMs of a run, since any returning path in `Meter`'s slow path
   costs production loops). `Meter` gets a test-only setter taking a callback (`charged(limit)`, returning whether
   to trap); in sweep mode the meter keeps its fast fields so that every charge and every `enter` falls to its
   out-of-line slow path (steps at 0, the fast depth limit at -1, the real values kept apart), where it calls the
   callback and, when told to, raises the trap through the real check.
   Everything else lives in the test helper `LimitSweep`, where lambdas are allowed: the ordinals per limit; in the
   first run only, the **site** of each charge from `StackWalker` (the innermost generated frame: class name without
   the hidden class's suffix, method, bytecode index; a host entry's depth charge has the fixed key `<host entry>`),
   with each site's first and last ordinal. Reruns count ordinals only. Production code pays nothing: the fast paths
   are unchanged.
5. **Audits run inside the runs that already compile the suite, and the allowlist keeps unmetered code clean**
   (steps 1, 5). The metering audit (`MeteringAudit`, a test helper) checks every class of the sweep's first run,
   metered, beside `VmInvariants`; it exempts the event bridge's loop over a dispatch's entries, whose handler calls
   are metered entries and whose scan is ED8's. `CompilerRuntime`'s allowlist gains `Meter`'s charging members for
   metered compiles only, so `SandboxAudit`, which already checks every class the suite compiles (and the adapters and
   global bridges in production), rejects an unmetered class that references `Meter`: no `UnmeteredCodeTest` and no
   second suite hook. `MeteringAuditTest` and `SandboxAuditTest` test the checks themselves (each reports each kind of
   wrong code). No second suite-wide compilation.
6. **The transactional leg covers what runs after installation** (step 3; design 16.1 and 16.2). TX2 refuses loads
   inside a transaction, and most suite files do their work in module initialisers, so the sweep's transactional leg
   installs a file's modules outside, then runs each later section (snippet sections, and the calls and raises they
   make) in its own `vm.transaction`; `// setup: transactional` likewise wraps every later snippet section. Files whose
   work is all in initialisers have no transactional leg; `transactions/` and `TransactionTest`'s seeded run (step 3)
   cover rollback over every kind of state instead.
7. **Shares and owners** (steps 1, 9). `budgetOwner()` is the module of the function an outermost host entry calls
   (an entry point, a function handle, a Java callback outside a call), the module installed for an initialiser, the
   handler function's module for a host raise's share (step 9); empty for snippets (they are the host's code, FI4)
   and for the listener's share. `HostEntry.wrap` gains the owner's name, `null` for none.
8. **Sweep budget and sampling** (step 2; refines design 16.2's "two minutes"). The default build's sweep gets 40 s of
   class time (all its legs, as of step 10). If the full sweep exceeds it, the default build samples
   deterministically: every site of the files under `limits/`, `transactions/`, `faults/`, `events/` and `traps/`; in
   the other files, every k-th site in (class, method, bytecode index) order, k the smallest power of two that fits
   the share, both ordinals kept. `-Dlimits.sweep=full` runs every site; the orchestrator runs it before each review
   round and before the squash, and reports its time.
9. **One property for the full checks.** `-Dlimits.sweep=full` also runs what a share pushed out of the default build
   (refinements 8, 12; `DeterminismTest`'s full file list, step 6).
10. **Benchmarks in both modes** (step 2). `script-benchmarks`' `Scripts` gains `builder()`, which returns
    `Engine.builder().metering(Boolean.getBoolean("script.metered"))`; every benchmark builds its engines through it,
    so every existing benchmark runs metered with `-jvmArgsAppend -Dscript.metered=true` under the same name as
    `main`'s, and a metered run sets `ResourceLimits.NONE`.
11. **Test directories** (steps 1 to 9): `limits/` for the adversarial files of each limit, `transactions/` and
    `faults/` for those features ("Suite layout").
12. **The fifteen Java classes in both modes** (step 2). A test fixture `be.imgn.script.Metering` (enum `UNMETERED`,
    `METERED` with `ResourceLimits.DEFAULT`, a `builder()` each) and `@ParameterizedClass @EnumSource(Metering.class)`
    on the fifteen classes of design 16. `GoldenSaveTest` (the same golden bytes in both modes) and `RestoreTest` (the
    golden and saved files restored in both) are MS6's cross-mode check: no `SaveModeTest`. Their share is 30 s of
    added class time; if they add more, the classes whose metered run adds the most beyond the share run metered only
    under `-Dlimits.sweep=full`, listed in an amendment, never dropped.
13. **Child JVMs** (`CallDepthStackTest`, step 5; `DeterminismTest`, step 6) reuse `StackOverflowRecoveryTest`'s
    launcher (`java.home`, `-Xint`, the test class path), extracted into a small shared test helper in the step that
    first needs it.
14. **The sizes model lives in `Meter`** (steps 4, 7): the constants of AL2 and VS1 (`H = 64 + 24 × columns`, `48 +
    2n`, `96 + 8 × slots`, 56 per subscription, row widths) are named constants of `Meter`, used by the charges, the
    accounting and the walk alike.
15. **Investigation outcomes** of step 2 are decided in advance (step 2's text); a threshold missed after its fallback
    is recorded as **missed** in `benchmarks.md` with its cause, as M7 did, and the milestone goes on.
16. **Byte identity is a build-time check** (step 1; design MS2, 16). Before changing any code, step 1 records the
    SHA-256 of every class the unmetered suite compiles in a committed resource (proposal:
    `script/src/test/resources/classes/unmetered.sha256`), taken from the code the branch holds at the plan's commit,
    which is milestone 7's. The capture does not depend on test order:
    - **module units** (modules, snippets) are captured as `StandardTestHost` sees them (`compiled.classes()`), keyed
      by the suite file's path and the unit's name;
    - **global bridges** are per-VM units (`GlobalBridgeCompiler` is created per VM and names each class
      `script.$global` and a per-VM counter, deterministic within one file's run): they are captured with the module
      units, through a test-only sink on the VM (`VmRuntime`, set through `ApiAccess` by `StandardTestHost`), keyed by
      the suite file's path and the unit's name;
    - **engine units** (the event bridge, adapters) pass through no test hook today: `EngineState` gains a test-only
      sink of unit name and bytes, set through `ApiAccess` by `TestEngines` on the engines the suite harness builds and
      called by `EventBridgeCompiler` and `AdapterUnits`. They are keyed by unit, not by the file that caused them:
      `<adapter I>` (I's binary name), `<events>` with a hash of the engine's event signatures in declaration order;
      every engine unit a run captures must be in the file, whichever file or test class compiled it first;
    - classes of `// setup: metered` or `// setup: limits` files and of any metered engine are not digested.

    **One key, one digest.** `ScriptSuiteTest`'s run checks module and global-bridge units per file and, at its end, the
    engine units captured so far (a few milliseconds of hashing). The file is written only by a full `./mvnw -B verify
    -Dclasses.digest.output=<path>`, like the golden saves: the writer adds a key only if it is absent and fails on a
    key present with another digest, so no key ever carries two; if the generating run itself meets one engine key with
    two digests (two engines whose adapters for one interface differ), the key gains what tells them apart (a hash of
    the engine's declarations), recorded as an amendment. A changed class fails until a step removes its entries on
    purpose and lists them (only step 5, for the bridge). **Fallback decided now:** if step 1 finds the bytes not
    reproducible between runs (a name or constant that depends on the engine's history), the digest is dropped, and
    every step's definition of done includes the scratch dump of every unmetered class compared with `main`'s by `diff
    -r`, the bridge excepted, reported to the orchestrator before the next step.
17. **Module indices: one per module, never reused, `NONE` where no module's code runs** (step 8; design ED1). Every
    handler's function belongs to a module: a snippet can neither create a function value (E0294) nor subscribe
    (E0309). `ModuleFaults` (step 8) holds the index table, which is bookkeeping, not state.
    - **When an index is assigned:** a fresh one at each installation of a module (`VmRuntime`'s installation; a
      reload's added modules in its switch); a restore's modules at the start of phase 1, before `StateMatcher.decode`
      builds their slots and loaded subscriptions through `RestoreSlots` (a refused restore leaves indices nothing
      holds). A reload keeps the indices of the modules it keeps, renames included; a name a rename frees, or a
      removed module's or failed installation's, gets a fresh index when a module takes it later. No index is reused.
    - **Slots:** a `FunctionSlot`'s index is its identity's module's, written where the identity is written
      (constructor, `rebind`, `reinstate`, which restores it with `retired`; the journal records both already), and
      `NONE` written by `retire` and `linkUnavailable` (a failed installation's slots through
      `FunctionConstants.retire`, a reload's retired slots, a restore's unavailable links, a rolled-back reload's new
      code).
    - **Global paths:** one holder per path, owned by its `GlobalEntry`, written by its constructor and
      `replaceRecord` (the record names the publisher), `NONE` by `GlobalEntry.retire`, restored by
      `GlobalEntry.reinstate`; the path's slot gets the holder in `VmRuntime.linkPathValue` (its three callers have
      the entry), not at creation, since `RestoreSlots.pathValue` builds path slots in phase 1, before any entry.
    - **Subscriptions** carry their owner's index (constructor argument; `loadedSubscription` gets it in phase 1).
    - **The share:** a handler runs on, and takes the allowance of, its slot's index, or its owner's when that is
      `NONE`, so a module whose function was removed, or one installed later under an old name, is never charged for
      a handler that runs none of its code.
18. **One place keeps the subscription count, and the cap is never exceeded** (step 9; design AL7, the bound of 12,
    TX2, TX4). The per-module count changes only where a subscription becomes active or stops being active
    (`Subscription`'s writes of `value` from `null` and back, which `subscribe`, `cancel`, `withdraw`,
    `cancelUncounted` and the rollbacks' `reinstateHandler` go through, subscribed entries only, never declared
    handlers) and in a restore's switch (phase 2), which adds the loaded active subscriptions before any initialiser
    runs (`loadedSubscription` itself counts nothing); `subscribe` checks the cap there; nothing recounts. The two
    places where entries leave a registry with no write of `value` are made counted writes: a reload's rollback
    (`ReloadJournal.reinstateRegistries`) withdraws each entry made since the journal began with `withdraw(false)`
    before `EventRegistry.reinstate`, and a transaction's rollback with `withdraw(true)`. Design AL7's table lists
    every write and every place, from the code; step 9 implements from it.
    `setLimits` refuses a cap below a module's count and is refused while the VM may roll back (a transaction's action,
    a reload, a restore). A restore into a metered VM refuses, in phase 1, a save whose module owns more than the cap:
    no mismatch record and no resolution (the host restores under a higher cap if it wants the save). So `M × S + H`
    bounds a host raise's scan with no exception, and `VmInvariants` checks count = active entries ≤ cap.
19. **The sweep honours the file's directives** (steps 1, 2; design 16.2). Each run applies `NONE` before the file runs,
    then performs the file's own `// setup: limits` directives in order; the injection legs keep them, so a site past
    the file's own trap is reported as not reached. A file without limit directives (the six of TR4 included) runs
    under `NONE` throughout.
20. **A trap is charged and counted toward an allowance once** (step 9; design ED4). `trapped` records on the trap the
    VM whose dispatch first reported it, in both modes, and charges and counts toward the allowance only if no dispatch
    of this VM reported it before; FI1's counted flag stays separate, since a trap can be counted as a fault at a nested
    host entry before any dispatch reports it, and `module disabled` traps and traps naming no module are never counted.
    ED4's table lists every route by which a trap reaches a dispatcher; `TrapRoutesTest` checks each.
21. **Disabled modules are read per handler** (step 8; design ED3). A per-VM array of disabled flags by index, written
    only by `disableModule` and `enableModule` (a fresh index starts enabled). `activeValue` reads the owner's flag
    and, unless the slot's index is `NONE`, the slot's, and skips the entry if either is set: no filtered dispatch
    arrays, no rebuild on disable, enable, subscribe, cancel or rollback, and no "disabled meanwhile" flag to set or
    clear. Per entry, in both modes: the owner's index, the slot's index (through the value and slot, or the path's
    holder after a type test), two array loads.

## Build-time budget

`./mvnw -B clean verify` took 2 min 26 s of wall time in the dev container on 2026-12-14 (`ScriptSuiteTest` 33 s of
class time, the fifteen classes of design 16 together 26.6 s; classes run concurrently, so class times overlap). Step 1
measures the baseline again on `main` at its start. **Milestone 8 may add at most 60 s of wall time.** Shares, in class
time from `script/target/surefire-reports/TEST-*.xml`, measured and reported by the step that adds or extends the
test:

| Test | Steps | Share | How it keeps within it |
|------|-------|-------|------------------------|
| `LimitSweepTest` (all legs) | 1–9 | 40 s | refinement 8's sampling; full mode on demand |
| the fifteen parameterised classes | 2 | +30 s | refinement 12 |
| `CallDepthStackTest` | 5 | 10 s | one child JVM per stack size, all paths in it |
| `DeterminismTest` | 6, 7 | 10 s | the `-Xint` leg on `limits/` and one file per directory; every file under full mode |
| `AllocationBoundTest` | 7 | 10 s | compiled modules reused across its two runs |
| `TransactionTest`, `VmSizeOracleTest`, `FaultIsolationTest`, `MeterTest`, the rest | 1–9 | 8 s together | small modules |

If the milestone's total would exceed 60 s, the orchestrator decides before the next step.

## Suite layout

New directories, documented in the suite README's "Layout" by the step that creates them:

- `limits/budget/` (step 1, extended in 6), `limits/size/` (4), `limits/depth/` (5), `limits/allocation/` (7),
  `limits/events/` (9): the adversarial files of design 16.4, each with its `// setup: limits` and the trap expected
  on its line;
- `transactions/` (3): `// setup: transactional` files;
- `faults/` (8): fault counts, enable and disable.

New directives, each in the step named, performed in order as the existing setup directives are (design 16.1):
`// setup: metered` (the VM runs under `DEFAULT`), `// setup: limits NAME=VALUE ...` (implies `metered`; components
named as in `ResourceLimits`, a value a decimal number or `unlimited`, the others `DEFAULT`'s) and `// setup: limits
none` (`NONE`), each applying from its position, so that a file can install under `none` and then limit, `// expect
trap owner: NAME` (step 1); `// setup: transactional` (step 3); `// setup: disable NAME`, `// setup: enable NAME`,
`// expect faults: NAME=N ...` (step 8). For a limit trap, `// expect trap:` also checks `limit()` against the value
the file set.

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. Class names
marked *(proposal)* do not exist yet and may be replaced by a better or existing class, recorded as an amendment.
Sizes count changed lines, tests included.

### Step 1 — Metering switch, meter and execution budget (about 3,600 lines)

**Works afterwards.** `Engine.builder().metering(true)` builds an engine whose modules, snippets, reloads and bridges
are compiled metered; `ResourceLimits` (with `executionBudget` and `callDepth`), `Engine.Builder.limits`,
`Engine.metering()`, `Vm.limits()`, `Vm.setLimits`; an execution budget traps `execution budget exceeded` at the
entry, heavy branch or loop chunk that exceeds it, with `limit()` and `budgetOwner()`, reported at the call for an
entry trap (TR4); depth is counted with the interim weights; an unmetered engine refuses limits and emits exactly
`main`'s class files, checked by the committed digest; the whole suite runs metered once, under the metering audit.

**Design:** 1, 2, 3.1 (MS1–MS7), 3.2 (MT1–MT5; MT6 for what this step emits), 4.1 (EB1–EB4), 4.2, 4.5, 5.2 CD4
(host entries) and CD5, 8 (TR1 for one kind, TR2 for host entries, TR3, TR4), 13 (the API of this step), 16 (intro,
16.1, 16.2 point 1, 16.3 `MeterTest`, `ResourceLimitsTest`, `MeteringSwitchTest`, `MeteringAuditTest`). Refinements
3, 4, 5, 7, 16, 19.

**Reuses / folds.** `CompilerSettings` carries the mode (no new settings object) and already reaches the `Lowerer`;
`LinkageRequest` gains one kind resolved like `Services`; `CodeSizeEstimate` gives step weights (EB3);
`HostEntryState.enter`/`abandon`, which record and unwind the pin stack, also grant the share and record and restore
the depth; `HostEntryState.isOrdinaryTrap` tells a counted depth trap from the fallback by its cause; the
`CompilerRuntime` allowlist and `SandboxAudit` keep unmetered code free of `Meter` (refinement 5); the golden saves'
"written only by a property, never rewritten" pattern for the digest. Nothing removed.

**Read:** `docs/design/03-04-lowering.md`, `03-05-emitter.md`, `05-02-generated-code-and-vm-state.md`,
`05-04-compiler-runtime-allowlist.md`, `05-06-traps.md`, `05-07-resource-limits.md`, `06-testing.md`;
`docs/language/15-runtime-errors.md`; classes `Engine`, `Vm`, `ScriptTrap`, `TrapKind`, `ApiFactory`,
`internal/ApiAccess`, `internal/compiler/CompilerSettings`, `Compiler`, `LinkageRequest`,
`internal/semantics/BoundStatement` (`Loop`, `CollectionLoop`), `internal/lowering/Lowerer` (`lowerFor`), `Spiller`
(`lowerLoop`), `FunctionMembers`, `internal/codegen/FunctionEmitter`, `ControlFlowEmitter`, `CollectionLoopEmitter`,
`MatchEmitter`, `LogicEmitter`, `MapLookupEmitter`, `EqualityHelperEmitter`, `TextHelperEmitter`, `LambdaEmitter`,
`SnippetClassEmitter`, `GlobalBridgeEmitter`, `CodeSizeEstimate`, `ModuleSizeCheck`, `LinkageTable`,
`RuntimeReferences`, `internal/runtime/VmRuntime` (linkage resolution), `HostEntry`, `HostEntryState`, `CallDepth`,
`HostCalls`, `VmSnippets`, `ScriptStacks`, `RuntimeWarmUp`, `CompilerRuntime`, `SandboxAudit`, `support/Traps`;
`internal/vm/EngineState`, `internal/runtime/EventBridgeCompiler`, `AdapterUnits`, `GlobalBridgeCompiler`; tests
`ScriptSuiteTest`, `GoldenSaveTest` (the generation pattern), `testsuite/StandardTestHost`, `TestEngines`,
`SetupDirectiveParser`, `TestScriptParser`, `internal/runtime/WarmUpCoverageTest`, `SandboxAuditTest`.

**Classes.**

- Public: `ResourceLimits` (new record with `executionBudget` and `callDepth`, `UNLIMITED`, `NONE`, `DEFAULT`, a
  wither per component, validation; Javadoc with MS4's guarantees, MT4's example for untrusted mods as far as its
  components exist, and the cost of a step); `Engine.Builder.metering`, `Engine.Builder.limits`, `Engine.metering()`,
  `Vm.limits()`, `Vm.setLimits`; `ScriptTrap.limit()`, `budgetOwner()`; `TrapKind.EXECUTION_BUDGET_EXCEEDED`;
  `ApiFactory` creates such traps.
- Compiler: `CompilerSettings.metered`; `LinkageRequest.Meter` (new kind); `BoundStatement.Loop` unchanged
  (amendment 1.2); `internal.codegen.MeteringPlan`: per unit, the call graph of its functions, which are metered
  (EB3: on a cycle, reachable other than by a direct call, or heavier than 256 steps), each function's entry and depth
  weights (folded, saturating at 2^20), each loop body's weight and each heavy branch (over 4 steps);
  `internal.codegen.MeterEmitter`: the emission of `enter`, `leave`, `charge` and the chunk countdown, which
  `FunctionEmitter`, `ControlFlowEmitter` (`while` and range loops, `if` arms), `CollectionLoopEmitter` (a map loop
  counts live entries), `MatchEmitter`, `MapLookupEmitter` (probe loop of `$find$n`), `EqualityHelperEmitter`,
  `TextHelperEmitter` (helper loops), `ModuleClassEmitter` (initialiser parts) and `SnippetClassEmitter` call
  (amendments 1.2, 1.5 to 1.8); `CodeSizeEstimate` and `ModuleSizeCheck` count metering code in a metered compile
  (E0209, 4.2; amendment 1.10).
- Runtime: `internal.runtime.support.Meter` (new: `steps`/`reserve`, `depth`/`depthLimit`; `enter(II)V`, `leave(I)V`,
  `charge(I)V`, `chunk(II)I` with an out-of-line slow path that refills from the reserve or traps; share grant);
  `VmRuntime` creates it for a metered engine and resolves the linkage entry; `HostEntryState` grants a share at the
  outermost entry, records and restores the meter's depth beside the pin stack's, and tells a counted depth trap from
  the fallback by its cause; `HostEntry.wrap` takes the owner (refinement 7, amendment 1.4); `CallDepth` unchanged
  but for its comment; `ScriptStacks`: a trap thrown under `Meter.enter` omits the callee frame when a script frame
  lies below (TR4, amendment 1.9); `CompilerRuntime` allowlists `Meter`'s four charging methods for metered compiles
  only; `SandboxAudit` takes the mode and rejects every other `Meter` member, and every `Meter` member in an
  unmetered class; `RuntimeWarmUp` gains the metered probes (steps at an entry, a heavy branch and each loop form,
  depth), run only by a metered engine's warm-up (`MeteredWarmUp`).
- Test support: `testsuite`: `TestEngines` (a metered standard engine, shared like the unmetered one),
  `SetupDirectiveParser`/`SetupStep`/`TestScriptParser` (the directives of this step), `StandardTestHost` (limits);
  `internal.runtime.MeteringAudit`; the sweep's first run, `testsuite.LimitSweepTest` (amendments 1.12, 1.13);
  `testsuite.ClassDigests`: the digest's generation and check, called from `ScriptSuiteTest`'s run;
  `internal.vm.EngineState`'s test-only sink of engine units, set by `TestEngines`, and
  `internal.runtime.VmRuntime`'s of global bridges, set by `StandardTestHost` (refinement 16, amendment 1.1); the
  digest resource, generated **first**, before any other code change.
- Benchmarks: `EventBenchmark.scriptDispatchMany` *(proposal)*, a host raise to 1,000 handlers with empty bodies
  (`fn(a, b) => {}`, subscribed in a loop), so that the dispatcher's per-handler cost is not hidden behind handler
  bodies; added first, with the digest, and measured on milestone 7's code before any other change, as `main`'s row
  in `benchmarks.md`. Every later `Event` threshold applies to it as well as to the existing ten-handler rows.

**Tests.**

- `ResourceLimitsTest`: validation, withers, `NONE` and `DEFAULT` values — catches a wither that resets another
  component or a default that differs from MT4's table.
- `MeteringSwitchTest`: an unmetered engine refuses every limit but `NONE` at `build()` and at `setLimits` with MS2's
  message; a metered engine defaults to `DEFAULT`; `setLimits` applies from the next call, not to the running one
  (MT5) — catches a limit silently ignored.
- `MeterTest`: exactness across refills from the reserve (a budget of `Integer.MAX_VALUE + 10` steps traps at the
  right charge), `chunk(II)I` with chunk products over 2^31, unlimited budgets refill forever, depth restored on every
  exit of a host entry (normal, trap, `Error`) and of nested entries — catches an `int` overflow in the slow path or a
  depth leaked by a nested callback.
- `BudgetGrantTest` *(proposal)*: one share per row of MT3's table that exists in this step: each outermost entry, a
  Java callback Java calls outside a call, a module's initialiser, a nested entry sharing its caller's share, and a
  restore whose migration adds a variable whose initialiser loops under a budget (the restore's initialiser traps
  `execution budget exceeded` on its own share, reported as an initialiser trap of a restore is today, M7 5.13.9) —
  catches a grant per something a script can multiply, or a restore's initialiser running unbounded (P1-M8).
- `MeteringPlanTest` *(proposal)*: which functions are metered (self and mutual recursion, generated helpers of a
  recursive type, exported, value taken, handler, lambda, initialiser, over 256 steps); folded weights; saturation at
  2^20; a weight over 32,767 loaded with `ldc`; heavy branches chosen by the threshold — catches a cycle left
  unmetered (unbounded uncharged recursion) or a `sipush` truncation (R2-S8).
- `MeteringAuditTest`: the audit reports a metered method without `enter` first, a return without `leave`, a loop
  back-edge with no chunk charge in its loop, a recorded weight below the real code size, and an unmetered method on
  a cycle or reachable indirectly (amendment 1.14; the event bridge is unmetered and not audited, amendment 1.6) —
  catches an audit that passes everything.
- `LimitSweepTest`, first run: every suite file metered, `NONE` then the file's own directives (refinement 19), its
  own expectations, `VmInvariants` after every section and `MeteringAudit` over every class — catches metered code that
  changes behaviour, breaks an invariant, or misses a charge anywhere in the suite.
- `ScriptSuiteTest` with the digest: every unmetered class equals milestone 7's — catches any change to unmetered
  emission or to the descriptors of the runtime members it calls (P1-S7).
- `SandboxAuditTest`: generated code calling a non-charging `Meter` member is rejected; an unmetered class referencing
  `Meter` at all is rejected — catches the allowlist rule of refinement 5 missing (P1-S9).
- `WarmUpCoverageTest` in both modes: no class initialised after the warm-up on a metered path; an unmetered engine
  loads no metered probe.
- `TestScriptParserTest`: the directives of this step, their errors (unknown component, non-positive value).
- Script tests, `limits/budget/` (each `// setup: limits executionBudget=N` unless said): `infiniteWhile`,
  `infiniteWhileCallingHelper`, `infiniteWhileReadingList` (R1-S1), `infiniteRangeLoop` (`0..i32.max` nested),
  `infiniteForOverGrowingList`, `earlyExitSearch` (a search returning at element 3 of a large list under a budget
  just above twice its work: catches overcharging an early exit), `largeBodyLoop` (R1-B1: a `while` loop whose body
  has many steps, trapping at the iteration its weight predicts; a `while` so that step 2's fallback for collection
  loops cannot change it), `matchHeavyArms` (100 kinds, heavy arms, under a budget the taken arms fit: catches folding
  every arm into the entry, R2-S8), `unboundedRecursion`, `mutualRecursionAcrossModules`, `recursionThroughValue`,
  `exponentialRecursion`, `entryTrapLine` (TR4: the trap at the call's line), `entryTrapFromHost` (a host entry's own
  callee: its header line), `budgetPerCall` (each host call a fresh budget), `reentryDoesNotMultiplyBudget` (a Java
  callback re-entering: one budget), `greedyCallerInnocentLibrary` (`// expect trap owner:` names the caller,
  `moduleName()` the library: R1-S6), `initializerLoops` (`// expect install trap:`), `snippetLoops`,
  `reloadInitializerLoops` (rolled back: `// expect reload error:`), `deepEqualityLoops` and `deepTextFormLoops`
  (generated helpers metered and chunked), `meteredBehavesAsUnmetered` (`// setup: metered`, no limit hit: the same
  output as unmetered, catching a behaviour change metering must not make).

**Benchmarks.** None recorded; step 2 measures this step's code.

**Documents.** Javadoc of the new API; `docs/DIAGNOSTICS.md` (E0209); the suite README (`limits/budget/`, the
directives); language 15 (the trap row, and a subsection "Limits": metering is the host's engine setting, the step,
chunked loops, the line of an entry trap); design 5.7 rewritten for the switch, the meter and the execution budget, 2
(API), 3.5 (metered emission), 5.4 (allowlist per mode), 6 (the first run, the audit, the digest).

**Deliberate break.** Emit no chunk charge for map loops; report which test caught it (expected: the metering audit in
`LimitSweepTest`). And change one unmetered emission (an `iconst` for a `bipush`) to see the digest fail.

**Not yet.** Benchmarks, investigation items, the sweep's injection legs and the two-mode fixture (2); runtime charges
(6), bytes (7), VM size (4), transactions (3), CD2's units (5), dispatch shares (9).

**Cut point.** The digest, the switch, the API, the meter, `MeteringPlan`, the metered emission with
`MeteringAuditTest`, refusals, warm-up and allowlist, and the `limits/budget/` files through `matchHeavyArms`. What
remains after it: TR4's frame omission and its files, the owner directive, the sweep's first run.

### Step 2 — Measurements, investigation outcomes, injection legs and both modes (about 2,000 lines)

**Works afterwards.** `LimitsBenchmark` and every existing benchmark run in both modes; the investigation items are
settled and their decided outcomes applied (including any rework of loop emission and the documents it changes); the
sweep injects execution-budget and depth traps at every site's first and last charge; the fifteen Java classes run in
both modes; the costs of step 1 are recorded.

**Design:** 4.4 (investigation items), 16 (intro: the fifteen classes), 16.2 points 1 and 2 (budget and depth), 17,
20 (if a fallback changes a bound). Refinements 4, 8, 10, 12, 15, 19.

**Reuses / folds.** The benchmark classes and M7's comparison method against `main`; step 1's `LimitSweep` first run
(the injection legs rerun the same files); `GoldenSaveTest` and `RestoreTest` under the fixture replace a separate
cross-mode save test.

**Read:** `docs/milestones/07-serialization-hot-reload/benchmarks.md` (method), design 4.4 and 17 in full; step 1's
`MeterEmitter`, `MeteringPlan`, `CollectionLoopEmitter`, `ControlFlowEmitter`, `LimitSweep`; `script-benchmarks`'
`Scripts`, `StructArrayBenchmark`, `ModuleBenchmark`, `MatchBenchmark`, `VectorBenchmark`; the fifteen test classes.

**Classes.** `script-benchmarks`: `Scripts.builder()` (refinement 10), used by every benchmark; `LimitsBenchmark` (new:
`fib(20)`, cross-module calls in a loop, `while` over locals, `while` reading a list, range sum, early-exit search,
helper loop, a `match` with heavy arms, clear-and-refill). Test support: `be.imgn.script.Metering` (refinement 12);
`LimitSweep` injection legs. Compiler: whatever the outcomes below change in `MeterEmitter`, `MeteringPlan` and the
loop emitters.

**Investigation items, with their outcomes decided now.** The step reports each measurement and applies:

1. **Chunked collection loops** (`StructArray.scriptUpdate`, `scriptIndexed`, `scriptSmallLoops`, target 1.10): first
   the emitted shape (the inner loop's induction variable and exit against C2's range-check elimination and
   vectorisation, `-XX:+PrintCompilation` and the disassembly) and the first chunk. If any of the three stays above
   1.10, apply the fallback: **a collection or range loop whose body cannot leave it early** (no `break` or `return`
   leaving it, no `?`) **is charged once, before the loop, for all its iterations**, and emitted as `main` emits it;
   strip-mining stays for loops with an early exit. The up-front count is exact: a `for` loop copies or pins its
   collection (language 9, W0007) and a range's bounds are fixed (language 7). A trap in such a loop's body may have
   been charged for the rest of the loop; the overcharge is kept where the call goes on: in a dispatch (the share), in
   a nested entry whose trap host code catches (a Java callback inside a call, MT2), and in a transaction's action
   that catches a raise's trap. EB2's text and design 20 are amended in the same commit, naming all three; the script
   tests are unaffected (`largeBodyLoop` is a `while`). If the bound 1.65 is still missed, it is recorded as missed.
2. **`while` reading a list** (target 1.5, bound 2.3): the shape of the local counter (decrement and test placement)
   only; no other fallback, since a `while` loop's iterations are not known in advance. Missed is recorded.
3. **The first chunk** (1 against 16): keep 1 unless 16 improves `scriptSmallLoops` or `LimitsBenchmark.search` by
   more than 5% with non-overlapping intervals; if 16 is taken, EB2's early-exit bound becomes "at most
   `max(16, 2 × executed)`" in the design, the language reference and `earlyExitSearch.script`.
4. **The heavy-branch threshold** (4 steps): measure `Match.script*` and the vector benchmarks with 4, 8 and 16; take
   the smallest whose ratios to the same build without branch charges are ≤ 1.05; EB3's bound ("4 steps more per
   conditional"), `MeteringPlanTest` and design 20 follow the value taken.
5. **The sweep's run time**: measured on the full suite in both legs of this step, extrapolated to four limits and two
   legs; refinement 8's sampling applies if the projection exceeds 40 s.
6. **The fifteen classes in both modes**: their added class time; refinement 12 applies above 30 s.

**Tests.**

- `LimitSweepTest`, legs of this step: for the execution budget and the depth, each site at its first and last
  charge, in a fresh VM: the trap of that limit at that site, `VmInvariants` with exact counts, a save round trip with
  equal bytes, and a host call into each module running under `NONE` afterwards (amendment 2.7) — catches a charge
  placed after a write (a half-done operation) or a depth not restored by a host entry.
- The fifteen classes of design 16 under `Metering` — catch behaviour that differs between modes in reload, restore,
  callbacks, dispatch, background installation and threading; `GoldenSaveTest` checks equal bytes in both modes and
  `RestoreTest` restores in both (MS6: catches meter state leaking into a save).
- Tests the outcomes change (`MeteringPlanTest` for the threshold, `earlyExitSearch` for the first chunk), named in
  the report.

**Benchmarks.** `LimitsBenchmark` and the metered rows of design 17.2 that step 1's code reaches, against `main`:
`Module`, helper loops, `Vector`, `Match` ≤ 1.10; `Vector.scriptCallLarge`, `Vector.scriptLoop`, `Spring`,
`StructArray.scriptNbody`, `scriptSum`, `scriptScale`, range loops ≤ 1.05; `StructArray.scriptUpdate`,
`scriptIndexed`, `scriptSmallLoops` ≤ 1.65 (target 1.10); `while` over locals ≤ 1.05, reading a list ≤ 2.3 (target
1.5); `fib`, cross-module calls, `FunctionValue`, `CallOverhead`, `Event` ≤ 2.5 ns per metered call; 0 B/op where
`main` allocates none. Unmetered: `CallOverhead`, `Event`, `JavaCallback`, `HostFunction` ≤ 1.05 of `main` (the host
entry's null test of the meter).

**Documents.** `benchmarks.md` (method, results, outcomes); design 4.4 and 17 (the outcomes), EB2, EB3 and 20 if a
fallback changes them; language 15 ("Limits") if the loop rule changes; design 6 (the injection legs, sampling).

**Deliberate break.** Move one loop's chunk charge after the first store of its body; report which test caught it
(expected: the sweep's budget leg).

**Outcomes** (amendments 2.1 to 2.13, `benchmarks.md`): the long counter with a throw-only slow path; range and
collection loops without an early exit charged up front; first chunk 1; heavy-branch threshold 4; `while` over
locals missed (1.08); the sweep sampled at every eighth site outside the five directories; the fifteen classes add
2.3 s; the sweep's meter a test subclass given by `RuntimeHooks`.

**Not yet.** Every limit but the budget and depth (3 to 9).

**Cut point.** `Scripts.builder()`, `LimitsBenchmark`, items 1 to 4 with their outcomes applied and recorded. What
remains after it: the injection legs and item 5, the fixture and item 6.

### Step 3 — Transactions and the VM's roots (about 2,200 lines)

**Works afterwards.** `vm.transaction(action)` commits or rolls back the VM's state, in both modes, with TX2's
refusals; in a metered VM the action is one call with one share; a rollback that throws marks the VM unusable; one
enumeration of the roots serves the recount, the save and transactions; `// setup: transactional`; the sweep's
transactional leg.

**Design:** 10 (TX1–TX10, except the size in TX4's rollback item 5, step 4; the subscription counts its item 2
keeps, step 9; TX8's raise shares, step 9), 3.2 MT2–MT3 (a transaction is a call), 9 (the transaction
row), 16.1, 16.2 point 3, 17.2 (transaction rows), 19, 22.1. Refinement 6.

**Reuses / folds.** `VmRuntime.countRoots()` and the root parts of `VmSaveView` (modules' cells, writable host
variables, registries, the generator, opted-in host arrays) fold into `VmRoots`, which the recount's walk will also
use for the size; the rollback reuses M7's reload rollback primitives: `EventRegistry.subscriptionCount` and
`reinstate`, `Subscription.reinstateHandler`, `DeterministicRandom.state`/`restoreState`, `HostEntryState.markFailed`
and `setDefinitionsLocked` (which gains the reason its refusal names), and copy-on-write's holder counts (a
transaction is one more holder, TX4); `ReloadRollbackTest`'s save-equality oracle.

**Read:** `docs/design/05-06-traps.md`, `05-13-serialization-and-hot-reload.md` (roots, rollback), `04-data-layout.md`
4.3; classes `Vm`, `internal/runtime/VmRuntime` (`countRoots`), `VmSaveView`, `HostEntryState`, `ReloadJournal`,
`HostArrays`, `support/EventRegistry`, `Subscription`, `Counted`, `Storage`, `FunctionValue`,
`DeterministicRandom`; tests `ReloadRollbackTest`, `ContinuationTest` (its seeded generator), `VmInvariants`.

**Classes.** `Vm.transaction`; `internal.runtime.VmRoots` *(proposal)*; `internal.runtime.Transaction`
*(proposal)*: the start's records and retains, commit, rollback in TX4's order (the size from step 4);
`HostEntryState` (a transaction flag: outermost entries inside the action share the transaction's share and do not
reset it; the refusals of TX2, each with its reason, `setLimits` among the operations the definitions lock refuses,
so it is refused during a reload and a restore too); `VmSaveView` reads `VmRoots`;
`StandardTestHost` and the directive parser (`// setup: transactional`); `LimitSweep` (the transactional leg).
Benchmarks: `TransactionBenchmark` (new: `empty`, `oneListChanged` on 5,000 entities, `rollback`), `RealisticState`
gains an opted-in host array of 200 KB, which only `TransactionBenchmark` declares and binds (amendment 3.10).

**Tests.**

- `TransactionTest` (TX9, except the cases of steps 8 and 9): a handler that stores its capture in a module variable
  while the script cancels its subscription, changes the variable and traps (catches a registry change made in place,
  R1-B5); a lambda capturing a pre-transaction collection subscribed inside the action, a rollback, then an in-place
  change of that collection that must not copy (catches a holder left by the action's subscriptions, R2-S6); an
  opted-in host array written by the host inside the action (restored) and one not opted in (kept: TX3); a commit
  keeping every write; the refusals of TX2 with their messages, `setLimits` among them, from a host function, a
  callback and the action (the restore's and reload's own refusal messages unchanged: catches a shared lock flag that
  names the wrong reason); a
  rollback that throws (a `RuntimeHooks` hook) leaving the VM unusable; dirty counts (an `Error` in the action)
  recounted by the rollback, clean counts not (R1-S9); a seeded run: 20 seeds × 200 operations of a module with
  lists, maps, nested collections, capturing lambdas and subscriptions, each sequence in a transaction rolled back by
  the host after a seeded prefix, by a host function's exception or `Error`, or, metered, by a seeded execution
  budget (amendment 3.7), the end state compared with a VM that ran only the committed sequences. After each
  rollback: save bytes equal to those before, `VmInvariants`, counts equal to a recount.
- `VmRootsTest` *(proposal)*: a VM with every kind of root (scalar and reference cells, host variables, registries
  with active and cancelled entries, restored subscriptions pending, the generator, opted-in host arrays) lists each
  once, and the recount, the save view and a transaction see the same list — catches a root kind missing from one
  consumer.
- `BudgetGrantTest`: a transaction is one share, whatever the action calls — catches a fresh share per nested entry
  of the action.
- `LimitSweepTest`, transactional leg (refinement 6): for each file with sections after installation, each such
  section in its own transaction, a trap injected at the first and last charge of each site of that run, and once a
  host exception after it; after each rollback, equal save bytes, `VmInvariants`, counts equal to a recount.
- Script tests, `transactions/` (`// setup: transactional`, work in exported functions that snippet sections call):
  `rollbackRestoresVariables`, `rollbackRestoresNestedCollections`, `rollbackCancelsNewSubscriptions`,
  `rollbackRestoresCancelledSubscription`, `rollbackRestoresGenerator`, `commitKeepsWrites`, `rollbackAfterBudget`
  (metered, `executionBudget`), `printedOutputStays` (output is not undone, TX3).

**Benchmarks.** `TransactionBenchmark`, both modes: `empty` ≤ 25 µs on the realistic state, ≤ 2 µs without the host
array; `oneListChanged` ≤ 2 × `empty` + 21 µs; `rollback` ≤ 2 × `empty`. TX6: `CopyOnWrite`, `List`, `Map` unmetered
within the unmetered rule.

**Documents.** Javadoc of `Vm.transaction` (TX1, TX3's list of what is not undone); language 15 (state after a trap:
transactional calls); design 5.6 (transactions as built), 5.13 (`VmRoots`), 2; the suite README (`transactions/`, the
directive).

**Deliberate break.** Leave subscriptions out of the transaction's retains; report which test caught it (expected:
`TransactionTest`'s first case or the seeded run).

**Not yet.** The size (4), fault counts (8), raise shares inside the action and the subscription counts (9).

**Cut point.** `VmRoots`, `Transaction`, the API, `TransactionTest` without the seeded run, the `transactions/` files.
What remains after it: the seeded run, the sweep's leg, `TransactionBenchmark`.

### Step 4 — VM size (about 3,500 lines)

**Works afterwards.** A metered VM accounts its size where data changes (VS2), checks every increase against
`maxVmSize` (now a component of `ResourceLimits`) before the change and traps `vm size exceeded`; every value with
captures is mortal (VS3); `Vm.size()` returns the counter (metered) or the walk (unmetered); `VmInvariants` checks
that the counter equals the walk; a failed installation, a reload, a restore and a recount set the size by the walk;
a rollback sets it back.

**Design:** 6.2 AL6, 7 (VS1–VS7), 3.1 MS6 (size after restore), 3.2 MT6 (twins and null tests), 9 (the rows of this
step), 10 TX4 rollback item 5, 16.2 (the size leg), 16.3 `VmSizeOracleTest`, 17.2 (`List`, `Map`, `CopyOnWrite`,
`Lambda`, `RecordBoundary`, `WideStruct`). Refinement 14.

**Reuses / folds.** `ColumnShape` (per installation, created only by `VmRuntime` and `HostArrayBinding`) and
`FunctionSlot` carry the meter as a final field (AL6), `null` unmetered; the release walk (`Counted.releaseContents`)
subtracts; **the recount's walk is the size's walk**: `VmCounts` accumulates the size in the pass it already makes
from `VmRoots` (step 3), so there is no second walk class; `FunctionSlot.holdersOfNewValue` gives mortality;
`Freezing` computes a frozen copy's deep size once; `HostEntryState.recount` and the recount after a restore or
reload set the size. Per-element operations get metered twins (MT6), chosen at emission (amended by 4.1);
allocating ones get a null test.

**Read:** `docs/design/04-data-layout.md` 4.2, 4.3, `05-12-function-values-events-coroutines.md`,
`05-17-host-arrays.md`; classes `support/ColumnShape`, `ColumnStorage`, `MapStorage`, `Columns`, `Storage`, `Counted`,
`FunctionSlot`, `FunctionValue`, `StringCell`, `ReferenceCell`, `EventRegistry`, `EventSubscriber`, `Subscription`,
`Freezing`, `internal/runtime/VmRuntime` (`resolveCollectionLinkage`, `loadedShape`), `HostArrayBinding`,
`VmCounts`, `ModuleInstaller`, `ReloadInstaller`, `StateRestorer`, `GlobalVariable`, `internal/lowering/
ElementPlaces`, `FunctionMembers`, `Lowerer`, `RuntimeCalls`, `internal/codegen/MapLookupEmitter`, `ModuleSizeCheck`,
`VariableEmitter`, `CollectionEmitter`, `LiteralEmitter`, `LambdaEmitter`.

**Classes.** `ResourceLimits.maxVmSize` (interim rule 1); `Vm.size()`; `TrapKind.VM_SIZE_EXCEEDED`; `Meter` (size,
`maxVmSize`, the model constants, `setString`, `setReference`, add/subtract with the check before; amended by 4.2,
4.3: `ColumnStorage.storeReference`, `MapStorage.storeReference` and `FunctionValue.initReferenceMetered` in place
of `replaceString` and `initString`); `VmCounts` (the size accumulated by the recount's walk, VS5); `ColumnShape`,
`FunctionSlot` (meter field; mortal values with captures when metered); `ColumnStorage`, `MapStorage` (metered
twins of `reserveSlot`, `appendSlot`, `insertSlot`, `removeAt`, `swapRemove`, `removeLast`, `removeMarked`, map
`reserveEntry`, `appendEntry` and `removeEntry`, each reading a removed element's strings before neutralising
them; null tests in creation, copy, growth, shrink, `clear` and the release walk); emission picks the twin
(amended by 4.1): `CollectionEmitter.emitRuntimeCall` calls `CompilerRuntime.meteredTwin` of each runtime call in a
metered compile, and `ModuleSizeCheck` counts every meter member; `EventRegistry` (56 per subscription);
`GlobalVariable` and host variable setters; `Freezing`; codegen: metered string stores call
the `Meter` twins (`VariableEmitter`, `CollectionEmitter`, `LiteralEmitter`, `LambdaEmitter`'s capture stores);
`VmRuntime`, `ModuleInstaller`, `ReloadInstaller`, `StateRestorer`, `HostEntryState` (the walk after a failed
installation, a reload, a restore, a recount; a test hook counting the walks); `Transaction` (counter set back);
`CompilerRuntime`, `RuntimeWarmUp` (the new members, metered probes); test `VmInvariants` ("the counter equals
the walk", metered VMs, between calls).

**Tests.**

- `VmSizeOracleTest`: one case per row of VS2 (`string?` variables and sum payloads with strings, strings in map keys
  and values, lambdas capturing strings and scalars created in a loop, a frozen capture stored by a callback Java kept,
  subscriptions created and cancelled, a failed installation, host and global variables written by the host), each
  checking the counter against the walk after every call — catches a store path that forgets to add or subtract
  (R2-S1, R1-S5); the walk-count hook reads zero walks during metered calls with clean counts and one at the recount
  after a dirty exit — catches a size measured by walking during calls (R1-B4, P1-M4); a restored metered VM's size
  equals the walk, and a VM restored over its cap traps at its first growth, not at the restore (VS4, MS6).
- `VmCountsTest`: the size model on built states: a storage held twice counts once, two references to equal strings
  twice (R1-B2's per-reference rule), a frozen copy per reference by its deep size, installation constants once —
  catches a walk that disagrees with VS1.
- `VmInvariantsTest`: the new rule reports a counter that differs from the walk.
- `MeterTest`: a size increase over the cap traps before the change; the counter never exceeds the cap within a call.
- `TransactionTest`: the size after a rollback equals the size before.
- `LimitSweepTest`: the size leg (every increase site at its first and last charge), and "counter equals walk" after
  every injected trap of every leg.
- Script tests, `limits/size/` (`// setup: limits maxVmSize=N`): `growthOverCalls` (each call traps at the cap, the
  size never exceeds it: R1-B3), `stringVariableGrows` (a `string?` variable), `lambdaCapturesStringEachCall`,
  `callbackStoresCapture` (a Java-kept callback storing its capture later: R1-S5), `substringsKeptInList`,
  `mapStringKeysGrow`, `subscriptionsCount`, `copiesCountUntilDropped`, `initializerOverCap` (`// expect install
  trap:`), `sizeNotChangedByTrap` (a trapping store leaves the size where it was).

**Benchmarks.** Measure `MapBenchmark` with string keys first, before the other twins (design 17.2). Metered: `List`,
`Map`, `CopyOnWrite`, `RecordBoundary`, `WideStruct` ≤ 1.20; `Lambda` ≤ 1.30. Unmetered: the same classes within the
unmetered rule (geometric mean ≤ 1.02, none above 1.05): the null tests of MT6. A missed threshold is recorded.

**Documents.** Javadoc of `Vm.size()` and `maxVmSize`; language 15 (the trap row, the VM size in "Limits"); design
5.7 (VM size), 4.3 (mortality in metered VMs), 5.12, 6 (the invariant), 3.4 (twins chosen in lowering); the suite
README (`limits/size/`).

**Deliberate break.** Skip the subtraction in `removeLast`'s twin; report which test caught it (expected: the
invariant in the sweep's metered run or `VmSizeOracleTest`).

**Not yet.** Byte charges and the capacity policy (7); step charges of runtime work (6).

**Cut point.** AL6's path, storages, function values, strings in cells and columns, the walk, the invariant,
`Vm.size()`, the trap. What remains after it: frozen copies, subscriptions, host and global variables, the walk after
failures, reloads and restores, the transaction's counter, the sweep's leg, the benchmarks.

### Step 5 — Call depth (about 1,800 lines)

**Works afterwards.** Depth is counted in units of 128 bytes of interpreted stack with CD2's frame and path weights;
`DEFAULT.callDepth` is 4,096 units; runaway recursion on every call path ends in the counted trap before the stack
runs out, on a 1 MB and a 512 KB stack; a handler that traps leaves the depth where the dispatch found it (ED7).

**Design:** 5 (CD1–CD6), 6.1 AL4 (the dispatch stack's row), 8 TR4, 12 ED2 (the record stack), ED7, 16.3
`CallDepthStackTest`, 20. Refinements 2, 13.

**Reuses / folds.** `MeteringPlan`'s folding carries the frame weights; `HostEntryState` adds 12 units where it
records the depth; the dispatch record stack mirrors the pin stack (refinement 2); `StackOverflowRecoveryTest`'s
child-JVM launcher, extracted for this and step 6. The interim frame weights of step 1 are removed.

**Read:** `docs/design/05-06-traps.md`, `05-07-resource-limits.md`, `05-12-function-values-events-coroutines.md`
(dispatch); classes step 1's `MeteringPlan`, `Meter`, `HostEntryState`, `internal/codegen/EventBridgeEmitter`,
`support/EventRegistry`, `internal/runtime/VmEvents`, `CallDepth`, `CompilerRuntime`; tests
`internal/runtime/StackOverflowRecoveryTest`, `OverflowProbe`.

**Classes.** `internal.codegen.FrameSizeEstimate` *(proposal)*: `max_locals + max_stack`, generously, from the lowered
method; `MeteringPlan` (CD2 weights: own frame plus the deepest unmetered chain, plus 3 units on a callee reachable
through a value, slot or call site); `HostEntryState` (12 units; the dispatch stack's depth beside the pin stack's);
`EventBridgeEmitter` (`registry.finish(first)`, refinement 2); `support.DispatchStack` *(proposal)*, in both modes
(step 9's allowance needs it unmetered; until then an unmetered record holds nothing), with the depth after the
dispatch's 10 units (amendment 4); `EventRegistry` (`snapshot` charges the 10 units, then pushes; `trapped`
restores the depth; `finish` gives the units back and pops), `VmEvents`; `ResourceLimits` (`DEFAULT.callDepth` in
units; Javadoc with CD1's rule and table); `CompilerRuntime` (the new `finish`); `RuntimeWarmUp`; `MeteringAudit`
(frame weights against `max_locals + max_stack`); `CallDepth` (comment only); the class digest (the bridge's entries
replaced, listed).

**Tests.**

- `CallDepthStackTest`, in child JVMs with `-Xint` on the platform the build runs on: each path of design 5.1 measured
  at 512 KB and 1 MB, each charged at least 1.25 times its bytes per level, the stack below the first script frame
  under 128 KB; then on a 1 MB stack with the default and on a 512 KB stack with 2,457 units, recursion through every
  path of CD2's table (direct, function value, named function value, another module's export, Java callback, host
  raise, script raise), with frames of 1 and of 60 locals, each ending in the counted trap, never the fallback; a
  failure names the path and the measured bytes per level; the measurements are printed to the test's report so the
  orchestrator can record CI's x64 figures (R1-S3, R2-S4) — catches a path whose adapter frames the weights miss.
- `MeteringPlanTest`: weights per path; a function of 300 locals weighs more than one of 3 — catches unweighted frames.
- `EventsTest` (metered): a handler trapping 50 frames deep leaves the depth where the dispatch found it, and the
  next handler traps at the same depth as the first would have (R2-S3); a listener that throws, a nested dispatch
  that traps, and a dispatch whose `snapshot` traps on its 10 units leave the dispatch stack balanced — catches a
  record leaked by an abnormal exit (P1-M10).
- `VmInvariants`: the dispatch stack is empty between calls.
- The six files of TR4 (`traps/runawayRecursion`, `functions/lambdas/recursionDepth`, `functions/values/
  recursionThroughValue`, `events/dispatch/recursiveRaise`, `collections/text/deepData`, `collections/equality/
  deepRecursiveData`) run in the sweep's first run under `NONE` (fallback), unchanged; their counted twins below
  expect the same lines.
- Script tests, `limits/depth/` (`// setup: limits callDepth=N`, small N): `directRecursion`,
  `mutualRecursionAcrossModules`, `throughFunctionValue`, `throughNamedFunctionValue`, `throughExportedCallback`,
  `throughJavaCallback`, `handlerRaisesItsOwnEvent`, `deepEquality`, `deepTextForm`, `depthPerCallNotCumulative`, and
  `entryTrapAtCall` (each of TR4's six shapes counted, at the line the fallback reports).

**Benchmarks.** `fib`, cross-module calls, `FunctionValue`, `Event` metered (weights change only constants; ≤ 2.5 ns
per metered call); `Event` unmetered (the bridge's instance `finish` and the record's push and pop) ≤ 1.05.

**Documents.** `ResourceLimits.callDepth` Javadoc (CD1's rule and table, the 512 KB example); language 15 ("call depth
exceeded" row and "Limits"; the paragraph "Call depth before M8" rewritten for unmetered engines); design 5.6, 5.7, 3.5
(the bridge's `finish`), 5.12; the suite README (`limits/depth/`).

**Deliberate break.** Drop the 3 units of the value path; report which test caught it (expected:
`CallDepthStackTest`'s named-value row).

**Not yet.** Shares, allowances and kept traps in the dispatch record (9); the stack's growth counted as an AL4
event (7).

**Cut point.** Weights, units, the default, the bridge and the dispatch stack, the script tests. What remains after
it: `CallDepthStackTest`.

### Step 6 — Runtime work and deterministic maps (about 3,000 lines)

**Works afterwards.** Every row of design 4.3 that charges steps does, before its work: creation with a length, string
operations, searches, map probes (counted and charged as the lookup ends, plus string-key compares; amendment 4) and
index rebuilds, copies, shifts, sorts and `removeWhere`'s finishing work, `subscribe` and `cancel`; a metered map's
index is a function of its live keys (EB5), so probe charges survive a save and a restore; steps and trap points are
deterministic.

**Design:** 4.1 EB1 (runtime work), EB5, 4.3, 3.2 MT6, 9, 16.3 `RuntimeChargeAuditTest`, `MapLayoutTest`,
`DeterminismTest`, 16.4 (the files below). Refinement 13.

**Reuses / folds.** Step 4's twins gain their step charges (no new entry points for operations that have one); `Strings`
and `TextForms` gain metered entry points taking the meter; EB5's rebuild reuses M7's index builder
(`MapStorage.indexLoadedKeys`); the probe loop of `$find$n`, chunked in step 1, counts its probes instead (amendment 4);
the child-JVM helper of step 5, made public (amendment 14).

**Read:** `docs/design/04-data-layout.md` 4.2 (maps), `05-14-determinism.md`; classes `support/MapStorage`,
`ColumnStorage`, `Strings`, `TextForms`, `KeySort`, `EventSubscriber`, `Subscription`, `ProbeBudget`,
`internal/codegen/MapLookupEmitter`, `TextHelperEmitter`, `ExpressionEmitter`, `CollectionEmitter`,
`internal/lowering/RuntimeCalls`; `internal/runtime/CompilerRuntime`.

**Classes.** `MapStorage` (metered index of `2 × cap(length)` slots rebuilt in entry order when `cap(length)` changes,
removal by backward shift; amendments 9, 10); `ColumnStorage`, `KeySort` (copy, shift, sort and `removeWhere` charges
before the work); `Strings`, `TextForms` (metered entry points); `EventSubscriber`, `EventRegistry` (`entries / 16`);
lowering and codegen call the metered entry points in a metered compile; `CompilerRuntime`, `RuntimeWarmUp`. Also, from
step 5's open items: frozen copies counted per reference (amendment 1) and the host entry split per mode (amendment 2).

**Tests.**

- `RuntimeChargeAuditTest`: every member of `CompilerRuntime` whose work or allocation depends on a length (a loop
  reading one, an array of non-constant size, from its class file) is in a table mirroring design 4.3 and charges
  before it works — catches a new member that does neither (R1-S4).
- `MapLayoutTest`: random insertions and removals on a metered map, the index compared after each with a fresh build
  of the live keys in entry order — catches a tombstone or a capacity-sized index (R2-S5).
- `DeterminismTest`: each file's charges equal in a child JVM with `-Xint` (refinement 9's sample), when saved and
  restored before each snippet, and when reloaded before the snippets, maps with removals included — catches a charge
  that depends on the JIT, a capacity or history (amendment 12).
- `MeterTest`: string operations charge `length / 16` of the result before building it.
- Script tests, `limits/budget/`: `filledHugeInLoop` (step budget only: R1-S4), `stringDoubling`,
  `containsCraftedNeedle`, `sortLargeList`, `mapCollidingStringKeys`, `mapCrossesPowerOfTwo` (EB5's rebuild paid),
  `copyStorm`, `removeWhereLarge`, `subscribeCancelStorm` (steps); `mapRemovalsInCluster` (amendment 13).

**Benchmarks.** Metered: `Map`, `Sort`, `RemoveWhere`, `List` ≤ 1.20; unmetered unchanged (twins).

**Documents.** Language 9.8 (runtime work is charged; maps' charges are deterministic), 15 ("Limits": runtime work);
design 4.2 (the metered map index), 5.7, 5.14; the suite README.

**Deliberate break.** Leave a tombstone on a metered removal; report which test caught it (expected: `MapLayoutTest`
and `DeterminismTest`).

**Not yet.** Bytes and the capacity policy (7); the script raise's scan (9).

**Cut point.** The charges, the metered map index, `RuntimeChargeAuditTest`, `MapLayoutTest`, the script tests. What
remains after it: `DeterminismTest`.

### Step 7 — Allocation budget, capacity policy and caps (about 2,800 lines)

**Works afterwards.** `ResourceLimits` gains `allocationBudget`, `maxCollectionLength` and `maxStringLength`; a metered
VM's storages follow AL1's capacity policy; every allocation point charges bytes before it allocates (AL2), so an
allocation budget traps `allocation budget exceeded`; the two caps trap `collection too large` and `string too
large`. Measuring what the runtime allocates against what was charged (`AllocationBoundTest`) is cut (amendment 7.1).

**Design:** 6 (AL1–AL5, AL7 for collections and strings), 4.3 (byte rows), 9, 16.3 `AllocationBoundTest`, 16.4, 17.2
(clear-and-refill, `List`, `Sort`, `RemoveWhere`, `CopyOnWrite`).

**Reuses / folds.** The twins and null-test points of step 4 and the charge points of step 6 gain byte charges
(one place per allocation point); `RuntimeHooks.maximumLength` and `maximumMapEntries` stay the test path to the
JVM maxima; the model constants in `Meter` (refinement 14); `DeterminismTest` gains bytes.

**Read:** `docs/design/04-data-layout.md` 4.2, 4.3; `docs/language/09-collections.md` 9.8, `06-expressions.md` 6.5;
classes `support/Columns`, `ColumnStorage`, `MapStorage`, `ColumnShape` (order arrays), `KeySort`, `Strings`,
`TextForms`, `FunctionSlot`, `Freezing`, `PinStack`, `DispatchStack`, `JavaBoundary`, `RuntimeHooks`.

**Classes.** `ResourceLimits` (three components); `TrapKind.ALLOCATION_BUDGET_EXCEEDED`, `STRING_TOO_LARGE`; `Meter`
(allocation, caps, per-kind event counts of AL4 in test mode, the dispatch stack's growth among them); `Columns`,
`ColumnStorage`, `MapStorage` (AL1 policy when metered; charges); `ColumnShape` (shared order arrays kept up to 4,096
entries); `Strings`, `TextForms` (bytes, `long` length check); `FunctionSlot.newValue`, `Freezing`; `DispatchStack`
(reports its growth); `CompilerRuntime`, `RuntimeWarmUp`.

**Tests.**

- *Cut (amendment 7.1).* `AllocationBoundTest` (AL5): every suite file twice in two fresh VMs of one metered engine,
  the second run measured per call with
  `com.sun.management.ThreadMXBean.getCurrentThreadAllocatedBytes`: allocated ≤ charged + AL4's fixed
  allowances for the events counted + the capacity alive at the call's start — catches an allocation point that
  forgets to charge, even a few bytes per step (R1-B2, R2-S10). Allowances are AL4's, never fitted to the run; the
  dispatch stack's growth is AL4's row (P1-S8).
- `ColumnStorageTest`, `MapStorageTest` (metered shapes): capacity after creation, copy, growth, shrink and `clear`
  as AL1 says; the columns within `max(256, (4 × length + 8) × row)` after any sequence — catches capacity kept by
  history.
- `MeterTest`: every byte charge before the allocation; the caps checked in `long`.
- `DeterminismTest`: bytes equal in both runs and across a save and restore.
- Script tests, `limits/allocation/` (`// setup: limits allocationBudget=N` unless said): `listDoubling`,
  `stringDoubling`, `filledHugeLengths`, `copyStorm`, `clearedLargeListCopies` (R1-B2), `substringsKeptInList` (with
  `maxVmSize`), `mapGrowth`, `sortScratch`, `collectionCap` (`maxCollectionLength=1000`), `stringCap`
  (`maxStringLength=1000`), `capCheckedBeforeBuilding` (an interpolation over the cap leaves nothing changed).

**Benchmarks.** Metered: `List`, `Sort`, `RemoveWhere`, `CopyOnWrite` ≤ 1.20; clear-and-refill ≤ 12 × `main`.
Unmetered: those classes within the unmetered rule.

**Documents.** Language 9.8 (caps, capacity not observable), 6.5 (string cap), 15 (rows, "Limits": bytes);
design 4.2 and 4.3 (capacity policy when metered), 5.7; the suite README (`limits/allocation/`).

**Deliberate break.** Charge nothing on map growth; report which test caught it (`limits/allocation/mapGrowth`,
amendment 7.1).

**Not yet.** The 2,048 bytes of a handler trap and the per-module tables of the dispatch record (9).

**Cut point.** Capacity policy, charges, caps, the traps and the script tests. What remains after it:
`AllocationBoundTest`.

### Step 8 — Fault counts, enable and disable (about 2,300 lines)

**Works afterwards.** In both modes, each trap is counted once against its module where it first leaves script control
(`vm.faultCount`); `disableModule` retargets every way into the module's code to a `module disabled` trap and
`enableModule` restores it; every installation of a module has a fresh dense index, never reused, which function
slots (`NONE` once retired), global paths' holders and subscriptions carry; the dispatcher reads each handler's owner
and function module's disabled flags by index and skips a disabled one's handlers, before or during a dispatch.

**Design:** 11 (FI1–FI5), 12 ED1 (module indices, which share a handler runs on), ED3, 10 TX8 (disable inside the
action; traps of a rolled-back transaction counted), 14, 16.1 (directives), 16.3 `FaultIsolationTest`. Refinements 17,
21.

**Reuses / folds.** Retargeting reuses the targets that retire a failed installation (`FunctionSlot.unavailableTarget`,
`linkUnavailable`) and the call sites a reload retargets (`ModuleLinks`' call sites, `HostCalls`' host call sites);
counting happens on the existing trap paths (`HostEntryState.abandon`, `VmEvents.trapped`); the trap's counted flag
goes through `internal/ApiAccess`, as the other internal trap fields do; a slot's index is written where its identity
is (`FunctionSlot`'s constructor, `rebind`, `reinstate`) and `NONE` where it is retired (`retire`,
`linkUnavailable`), a path's where its record is (`GlobalEntry`'s constructor, `replaceRecord`) and `NONE` by
`GlobalEntry.retire` (refinement 17). `activeValue` is static: it reaches the disabled flags through the entry's
registry.

**Read:** `docs/design/05-08-modules-and-global-scope.md`, `05-09-redefinition.md`, `05-12-function-values-events-
coroutines.md`; classes `Vm`, `ScriptTrap`, `internal/ApiAccess`, `internal/vm/GlobalEntry`, `GlobalPublications`
(`publish`, `define`, `replace`), `internal/runtime/VmRuntime` (`linkPathValue`, `pathValue`, `replaceRestored`),
`FunctionIdentity`, `ModuleLinks`, `HostCalls`, `ReloadSwitch` (`retire`, `retarget`, `retirePublication`),
`ReloadJournal`, `ReloadInstaller` (`switchOver`), `RestoreSlots`, `StateRestorer` (`prepare`, phase 1),
`RestoredLinks`, `FunctionConstants` (`retire`), `GlobalState` (`retirePublication`), `HostEntryState`, `VmEvents`,
`support/FunctionSlot`,
`EventRegistry`, `Subscription`; step 3's `Transaction`.

**Classes.** `Vm.faultCount`, `disableModule`, `enableModule`, `isModuleEnabled`; `TrapKind.MODULE_DISABLED`;
`ScriptTrap` (a counted flag, reached through `ApiAccess`); `internal.runtime.ModuleFaults` *(proposal)*: counts by
module index (kept by a reload for modules it keeps), the index table (refinement 17: a fresh index at `VmRuntime`'s
installation, at a reload's addition in its switch, and for each module of a restore's list at the start of
`StateRestorer`'s phase 1; the reserved `NONE`), the per-VM array of disabled flags by index, the targets each
disable replaced. **The disabled-flag array's writers** are exactly `disableModule` and `enableModule`, journaled by
a transaction (TX8); installation, failed installation, a reload's addition and its rollback
(`ReloadJournal.ModuleRecord.undo` → `removeModule`), a restore's `markRestoredInstalled` and a removal write
nothing, since a fresh index starts clear and an old index is never given again. `FunctionSlot` (the index, written
with the identity, `NONE` by `retire` and `linkUnavailable`); `GlobalEntry` (the path's index holder, written with the
record, `NONE` by `retire`, restored by `reinstate`; proposal: a small holder type in `internal.runtime.support`);
`VmRuntime.linkPathValue` (gives the path's slot the entry's holder); `RestoreSlots` (the slots and loaded
subscriptions of phase 1 take the indices assigned at its start); `Subscription` (its owner's index);
`EventRegistry.activeValue` (the flag reads, refinement 21); `ReloadInstaller` (refuses a disabled module);
`VmInvariants` (each slot's index is its identity's module's, or `NONE` for a retired slot; each path holder's is its
publisher's, or `NONE`; each installed module has one index, and a renamed module keeps its own; a set disabled flag
belongs to an installed module's index);
the directives `// setup: disable`, `// setup: enable`, `// expect faults:`.

**Tests.**

- `FaultIsolationTest` (fault and disable rows of design 16.3): counted once through nested entries and through the
  dispatcher, not for `module disabled`, not for a JVM `Error`; a trap of a module whose installation then fails is
  counted against it (FI2); every row of FI4 and every way in of FI3 (host call, handle, another module's import,
  snippet, function value, Java callback, operator slots of map keys and sorting) — catches a call site or slot the
  disable misses (R1-S7); `disableModule` called by a host function during a call into that module: its running frames
  finish, its next call traps (FI3); a handler skipped by its owner's and by its function's module; a `module disabled`
  trap from inside a handler reported as a handler trap; a module disabled by the listener mid-dispatch, its later
  handlers neither called nor reported, also when the listener then makes a VM call that traps (a nested abandon) —
  catches state cached and cleared at the wrong time (P2-S7); enable restores, both idempotent; reload of a disabled
  module refused; counts kept by a reload, restarted for a removed-then-added module.
- `ModuleIndexTest` *(proposal)*: an unavailable handler (a reload retiring the function it holds), then a new module
  installed, then a raise in a metered VM: the new module's share and allowance untouched, the unavailable handler's
  trap on its owner's — catches an index reused or a retired slot keyed to a live module (P2-S5); a rebind and its
  reload rolled back restore the slot's index; a global-path handler whose publisher changes between two raises, by a
  replacement, by a reload, by a reload rolled back and by a restore's replacements, runs on the publisher of the
  moment, also for a path slot created after the publication — catches a stale holder (P1-S2, P2-S6); X subscribed
  to L's exported `f` 8 times, then L reloaded without `f` (`unavailable`), then a raise: X's 8 `function
  unavailable` traps take X's share and allowance, L's own later handlers run, and L's fault count is unchanged by
  them — catches a retired slot keeping a live module's index (P3-S1a); a save with X subscribed to L's functions
  restored with L dropped and its functions `unavailable`, then a module named L installed, then a raise: the new L's
  share and allowance untouched — catches an index per name (P3-S1b); a rename, then a new module under the old name:
  two distinct indices, the renamed module's count and share kept; a restore refused in phase 1, then an
  installation: the VM works, indices never repeated (P3-S2).
- `TransactionTest`: a module disabled and one enabled inside a rolled-back action, then a raise follows the modules
  disabled now (R2-S7); a trap inside a rolled-back action is still counted (TX8, P1-M8).
- Script tests, `faults/`: `disabledFunctionCall`, `disabledThroughValue`, `disabledHandlerSkipped`,
  `handlerOfDisabledFunctionSkipped`, `disabledVariablesReadable`, `snippetInDisabledScope`, `enableRestores`,
  `faultsCountedPerModule` (`// expect faults:`), `nestedTrapCountedOnce`, `disabledTrapNotCounted`,
  `disabledCalledFromHandler`, `subscribeWhileDisabled` (a module subscribing and cancelling while another is
  disabled: the disabled module's handlers still skipped, ED3, P1-M8).

**Benchmarks.** `Event` unmetered and metered, `scriptDispatchMany` included: the per-handler index and flag reads
(refinement 21) within the unmetered rule (none above 1.05 of `main`, cumulative with step 5's record push and pop)
and ≤ 2.5 ns per metered call.

**Documents.** Javadoc of the four methods; language 15 (`module disabled` row, fault isolation), 12.5 (skipped
handlers of disabled modules); design 5.6, 5.12, 2; the suite README (`faults/`, the directives).

**Deliberate break.** Leave `HostCalls`' host call sites out of the disable; report which test caught it (expected:
`FaultIsolationTest`). And give a removed module's index to the next new module (expected: `ModuleIndexTest`).

**Not yet.** Shares, the per-module allowance and the kept-trap cap (9).

**Cut point.** Counts and their API, disable and enable, the script tests. What remains after it: module indices,
their holders, `NONE`, the per-handler flag reads, `ModuleIndexTest`.

### Step 9 — Event dispatch under limits and the subscription cap (about 3,200 lines)

**Works afterwards.** A host raise gives each module whose functions its handlers run one share; handler traps are
charged 8,192 steps and 2,048 bytes, once, whatever route they reach a dispatcher by; a dispatch allows 8 traps per
module (both modes) and keeps at most 64; a script raise's budget trap ends the call with the earlier traps
suppressed; the listener has its own share; a module owns at most `maxSubscriptions` subscriptions at every moment,
restores, reloads and rollbacks included; `budgetOwner()`, `subscriber()` and `omittedTraps()` report what the host
needs; one host raise stays within design 12's bound, and its invariants are checked.

**Design:** 12 (ED1–ED8, ED4's route table, the bound and its invariants), 3.2 MT2–MT3 (raise and listener grants),
MT5, 6.1 AL4, 6.3 AL7 (subscriptions), 8 TR2, TR5, 10 TX4 (counts kept by the rollback), TX8, 13, 14 (language 12,
design 5.13), 16.3 (dispatch cases of `FaultIsolationTest`, `SubscriptionCapTest`, `TrapRoutesTest`), 16.4
(`subscribeStorm`, `trapStorm`), 19. Interim rules 1 and 5 end here. Refinements 18, 20.

**Reuses / folds.** The dispatch record stack of step 5 gains each record's shares per module and trap counts per
module (both indexed by step 8's module index and cleared lazily by serial number) and its kept and omitted counts;
`HostEntry` sets the grant flag for a host raise; the meter saves and restores the current share around a listener
call; the "reported by a dispatch" mark (the VM whose dispatch first reported the trap) goes through `ApiAccess`
beside step 8's counted flag; the count's one place
is `Subscription`'s writes of `value` and the restore's switch (refinement 18), so rollbacks and reloads need no
recount; step 3's definitions lock refuses `setLimits` during a transaction, a reload or a restore already.

**Read:** `docs/design/05-12-function-values-events-coroutines.md`, `05-13-serialization-and-hot-reload.md` (5.13.9: the
phases); `docs/language/12-events.md`; classes `support/EventRegistry`, `DispatchStack`, `EventSubscriber`,
`Subscription`, `JavaBoundary`, `Meter`, `internal/runtime/VmEvents`, `HostEntry`, `HostEntryState`, `ModuleFaults`,
`StateRestorer` (phases 1 and 2), `RestoreSlots`, `ReloadInstaller`, `ReloadJournal` (`rollBack`,
`reinstateRegistries`), `Transaction`, `ScriptTrap`, `EventTrapListener`; tests `EventsTest`, `FaultIsolationTest`,
`RestoreTest`.

**Classes.** `ResourceLimits.maxSubscriptions` (interim rule 1 ends; `DEFAULT` 65,536); `ScriptTrap.subscriber()`,
`omittedTraps()`, and the "reported by a dispatch" mark (the VM, through `ApiAccess`);
`TrapKind.TOO_MANY_SUBSCRIPTIONS`; `DispatchStack`, `EventRegistry`, `VmEvents` (ED1, ED2, ED4 to ED8; charge and
allowance only for a trap no dispatch of this VM reported); `HostEntry`/`HostEntryState` (the grant flag, cleared on
exit); `Meter` (shares saved and restored; `maxSubscriptions` read from the VM's limits at once);
`internal.runtime.support.SubscriptionCounts` *(proposal)*: counts by module index, `activated`/`deactivated`, the cap
check; `Subscription` (its writes of `value` call it, for subscribed entries only); `ReloadJournal.reinstateRegistries`
and `Transaction`'s rollback (each entry the recorded array lacks is withdrawn, counted, before
`EventRegistry.reinstate`; design AL7's table); `Vm.setLimits` (refuses a cap below a module's count); `StateRestorer`
(phase 1: refuses a module over the cap; phase 2: adds the loaded active subscriptions); `Transaction` (a raise made
directly by the action grants shares); `VmInvariants` (each module's count equals its active subscribed entries and,
metered, is at most the cap), a rule of `VmInvariants.check`, so it already runs after every installation, failed ones
included (`StandardTestHost`'s `finally`), and after every reload batch, rolled-back ones included (`checkAfterReload`);
step 9 adds `VmInvariants.check(vm)` at the end of each `ReloadRollbackTest`, `TransactionTest` and `VmTest` case of a
rolled-back reload, a rolled-back action or a failed installation that lacks it; `RuntimeWarmUp`.

**Tests.**

- `TrapRoutesTest` *(proposal)*, both modes: one row per route of design ED4's table (a handler's own trap; through a
  Java callback fixture that rethrows; through a host function calling back; a nested script raise; a nested host raise;
  `module disabled`; a trap naming no module; a trap the listener lets out; a budget trap; a transaction's action; a
  trap of another VM that a host function rethrows into a handler), each checking the charges (metered), the allowance
  taken and the fault counts — catches a trap charged twice, or never (P2-B1: with handlers whose traps come back
  through a Java callback, 8 reported per module per dispatch, each charged).
- `FaultIsolationTest` (dispatch cases of design 16.3): a host raise where one module exhausts its share (its other
  handlers skipped, one fault, the others run: R1-S8); a module subscribing, through two library modules, lambdas of
  its own that loop, the libraries' own handlers running (RT-S1); a module whose ninth handler would trap, in both
  modes (RT-B1); 100 trapping handlers of 20 modules without a listener: the first trap, 63 suppressed,
  `omittedTraps()` 36; a script raise in a loop inside a host raise's handler, on that module's one share, and a host
  raise by a host function inside a handler sharing it (RT-S2); a listener calling a logging module after an
  exhaustion without trapping, and a listener looping in script code exhausting its own share (RT-S4); a script raise
  whose handlers trap before one exhausts the share: the budget trap leaves with the earlier ones suppressed (R2-S2,
  RT-S5); a `module disabled` trap from inside a handler charged 8,192 steps (ED3 with ED4, P1-M8).
- `SubscriptionCapTest` *(proposal)*, metered (AL7, refinement 18): `subscribe` past `maxSubscriptions`, then after a
  `cancel`; a reload of a module at the cap keeps its count, so its initialiser's `subscribe` traps (P1-S10);
  `setLimits` below a module's count refused, lowered during a call applying to the call's next `subscribe`, and
  refused inside a transaction's action (P2-S2); an action that subscribes up to the cap and is rolled back, then a
  `subscribe` that succeeds (P1-S1); a save at exactly the cap whose migration adds a variable to the module with an
  initialiser that subscribes: that initialiser traps `too many subscriptions` (P2-S1); a save holding a million
  subscriptions of one module, made under `NONE`: refused under `DEFAULT`, the VM unchanged and usable; restored under
  a cap of a million, then one host raise scans at most `M × S + H` entries, does at most `(M + 1) × B` steps and
  reports at most 8 traps for the module (P1-B1, P2-S3, P2-S4); library Y exporting `onTick(f)` (which subscribes
  `f`, Y the owner) and owning 100 subscriptions under a cap of 65,536, then a reload of X whose initialiser calls
  `Y.onTick` 65,436 times and then traps: after the rollback Y's count is 100, `VmInvariants` holds, a Java-held
  handle of a dropped entry cancels nothing, and Y's next `subscribe` succeeds (P3-B1); a failed installation whose
  initialiser subscribed through Y and whose own declared handlers were registered: Y's count back, no count taken
  for the declared handlers (P3-M1).
- `TransactionTest`: an action raising twice, one module exhausting its share in the first raise, the other modules
  running in both with fresh shares; the action catching the raise's trap commits; letting it leave rolls back (RT-S3).
- `EventsTest`: a recursive script raise `d` levels deep whose innermost handler traps charges the trap once; the same
  with an innermost handler calling a disabled module (P2-B1).
- `AllocationBoundTest`: unchanged, now measuring the dispatch files with their per-module tables (P1-S8).
- `LimitSweepTest`: on `events/` and `traps/`, ED4's allowance and ED7's depth checked after each injected handler
  trap.
- Script tests, `limits/events/`: `subscribeStorm` (65,536 looping handlers, then host raises under 5,000,000 steps:
  R2-B1), `trapStorm` and `trapStormWithListener` (65,536 trapping handlers: eight reported per raise: RT-B1),
  `greedyHandlerOfHostRaise`, `greedyHandlerOfScriptRaise` (one fault, ED5: R2-S2), `subscriptionCap`,
  `cancelFreesSubscription`, `capAfterReload` (P1-S10), `scriptRaiseScanCharged`, `recursiveRaiseUnderBudget`
  (`callDepth` small, a budget set: expects `call depth exceeded`, P1-S3); `events/traps/ninthTrapSkipsModule`
  (unmetered: the allowance in both modes).

**Benchmarks.** `Event` metered ≤ 2.5 ns per metered call; unmetered within the unmetered rule; 0 B/op for a raise in
both modes.

**Documents.** Javadoc of `subscriber()`, `omittedTraps()`, `budgetOwner()` (dispatch), `maxSubscriptions`,
`setLimits`, `Vm.restore` (the refusal: its `@throws IllegalStateException` says which cases leave the VM usable,
phase 1's refusals, and which do not); language 12.3 (the cap, the restore's refusal), 12.4 and 12.5 (a host raise's
per-module budget, the eighth trap, 63 kept, a script raise's budget trap), 15; design 5.12 (dispatch per module),
5.13 (phase 1's check, phase 2's counts, and 5.13.12's exception table: "a metered restore whose module owns more
subscriptions than `maxSubscriptions` → `IllegalStateException`, the VM unchanged and usable"), 5.7, 2; the suite
README (`limits/events/`).

**Deliberate break.** Key shares by the subscriber; report which test caught it (expected: `FaultIsolationTest`'s
library case). Test the charge against FI1's counted flag instead of the reported flag (expected: `TrapRoutesTest`).
Add no loaded subscriptions to the counts in the restore's switch (expected: `SubscriptionCapTest`, P2-M2). Leave a
reload's rollback's dropped entries uncleared (expected: `SubscriptionCapTest`'s library case and `VmInvariants` in
the suite's rolled-back reloads, P3-B1).

**Not yet.** Nothing of the milestone's behaviour.

**Cut point.** Shares, the grant flag, the reported flag and charges, the allowance, the kept-trap cap,
`subscriber()`, `omittedTraps()`, `TrapRoutesTest`. What remains after it: the listener's share, ED5's rethrow, the
subscription counts and cap with the restore's rules, the storms, the bound test.

### Step 10 — Examples, benchmark record, documents and dead code (about 2,500 lines; two commits)

**Works afterwards.** An example host runs untrusted mods under limits; the benchmark record is complete in both
modes; every document states the milestone as built; nothing left dead.

**Design:** 14, 17, 19, 20, 21; every refinement and amendment.

**Classes.** `script-examples`: a `mods` example *(proposal)*: a metered engine, the game's module and two mods (one
looping, one whose handlers trap), limits per call, a transactional tick, fault counts and `disableModule` after a
policy threshold, with its test and transcript and its README section. Dead code: what milestone 8 made obsolete
(comments and documents saying "until milestone 8", the interim code of earlier steps if any remains, unused members
found by the review of the diff since `baf3b6d`).

**Work.** The full benchmark run in both modes against `main` (design 17.2, every threshold; unmetered geometric mean
≤ 1.02 and none above 1.05) into `benchmarks.md` with the investigation outcomes of step 2; `LimitSweepTest` with
`-Dlimits.sweep=full`, its time reported; the whole-document pass: design 2, 3.4, 3.5, 4.2, 4.3, 5.4, 5.6, 5.7, 5.12,
5.13, 5.14, 6; language 6.5, 9.8, 12, 15 (no "(M8)" mark left for what is built); `docs/DIAGNOSTICS.md`; the suite
README; the two indexes; `design.md` against the code (every refinement and amendment carried, design 19 and 20
complete); the traceability table checked.

**Tests.** The example's test; nothing else new.

**Commits.** First: benchmarks, example, dead code. Second: the document pass.

## Risks

- **Metering costs more than measured on the spike** (steps 1, 2). Every cost comes from generated code the spike
  approximated. Mitigation: step 2 measures before anything else builds on the loop shapes; the fallbacks of its
  investigation items are decided above; a threshold missed after them is recorded, not hidden.
- **The class digest is not reproducible** (step 1). Mitigation: refinement 16's fallback (per-step `diff -r` against
  `main`'s dump), decided now.
- **The sweep is too slow or misses sites** (steps 1–9). Mitigation: one site per class-file offset, not per
  execution; refinement 8's sampling with full mode on demand; the audits prove every entry, loop and branch is a
  site.
- **Rollback misses a holder or a count** (steps 3, 8, 9). Mitigation: one root enumeration (`VmRoots`) and
  `VmRootsTest`; the save-equality oracle after every rollback; the seeded run; the transactional leg (whose coverage
  is limited to what runs after installation, refinement 6); `VmInvariants`' dispatch-array and subscription-count
  rules; the deliberate break.
- **VM-size accounting misses a store** (step 4, and every later step that adds a store). Mitigation: VS2's table as
  the checklist; "counter equals walk" after every section of every file run metered and after every injected trap;
  `VmSizeOracleTest` per row; the deliberate break.
- **x64 stacks differ** (step 5). The figures are aarch64. Mitigation: `CallDepthStackTest` measures on the platform
  and prints its figures; CI runs it after the owner pushes; if CI fails, the orchestrator sends the figures back to
  the step's agent, which raises the failing path's weight (CD2's table) or lowers the default by CD1's rule, as an
  amendment.
- **Child-JVM tests are slow or flaky** (steps 5, 6). Mitigation: one JVM per stack size, samples in the default
  build, full under the property; no timing assertion.
- **The allocation bound is noisy** (steps 7, 9): JVM-internal allocations on the test thread (lambda forms spun on a
  first use in the measured run). Mitigation: the second run measured; a failure is analysed and the source charged
  or its event added to AL4 with a fixed allowance, as an amendment; never an allowance fitted to the run.
- **The dispatch rules are the least reviewed part of the design** (steps 5, 8, 9). Mitigation: fewer moving parts
  (disabled flags read per handler, no filtered arrays or flag; one place for the subscription count; no mismatch
  record); `TrapRoutesTest`'s table of every route; the bound's invariants in `VmInvariants`; one
  `FaultIsolationTest`, `ModuleIndexTest` or `SubscriptionCapTest` case per rule and per review finding; the bound
  test on a million subscriptions restored; the sweep's dispatch checks.
- **The restore refuses saves it accepted before** (step 9): only in metered VMs with a finite cap, which did not
  exist before this milestone; the host restores under a higher cap if it wants the save; recorded in design 19.
- **Unmetered code changes unnoticed** (every step). Mitigation: the class digest in every suite run; the allowlist
  rule in `SandboxAudit`.
- **Large steps** (1, 4, 9). Each has a cut point; the same agent finishes the step.
- **Build time** (every step). Shares per test, measured by the adding step; the orchestrator decides if the total
  passes 60 s.
- **Misnamed classes.** Names marked *(proposal)* may change, recorded as amendments.

## Traceability

### Review findings

| Finding | Step | Test |
|---------|------|------|
| R1-B1 loop bodies charged by weight | 1 | `limits/budget/largeBodyLoop`, the metering audit |
| R1-B2 allocation bounds the heap; strings per reference | 7, 4 | `AllocationBoundTest`, `limits/allocation/clearedLargeListCopies`; `VmCountsTest` |
| R1-B3 the VM-size cap holds at every moment | 4 | `limits/size/growthOverCalls`, `MeterTest` |
| R1-B4 no measurement of the size | 4 | `VmSizeOracleTest` (walk-count hook) |
| R1-B5 rollback through registries | 3 | `TransactionTest` (handler storing its capture) |
| R1-S1 every `while` loop charged | 1 | `limits/budget/infiniteWhileReadingList`, the metering audit |
| R1-S2 costs measured on generated code | 2 | `LimitsBenchmark` |
| R1-S3 depth model and adapter frames | 5 | `CallDepthStackTest` |
| R1-S4 creation with a length charged | 6 | `RuntimeChargeAuditTest`, `limits/budget/filledHugeInLoop` |
| R1-S5 captures of Java-held callbacks | 4 | `VmSizeOracleTest`, `limits/size/callbackStoresCapture` |
| R1-S6 the running code named; owner apart | 1 | `limits/budget/greedyCallerInnocentLibrary` |
| R1-S7 disabled handlers left out of dispatch | 8 | `FaultIsolationTest` |
| R1-S8 a looping handler of a host raise | 9 | `FaultIsolationTest`, `limits/events/greedyHandlerOfHostRaise` |
| R1-S9 recount only when dirty; host arrays | 3 | `TransactionTest`, `TransactionBenchmark.rollback` |
| R1-S10 sweep cost | 2 | investigation item 5 |
| R2-B1 one share per module | 9 | `limits/events/subscribeStorm` |
| R2-S1 size accounting complete | 4 | `VmSizeOracleTest`, the invariant |
| R2-S2 a script raise's budget trap | 9 | `FaultIsolationTest`, `limits/events/greedyHandlerOfScriptRaise` |
| R2-S3 depth restored per handler | 5 | `EventsTest` (metered) |
| R2-S4 depth rule per stack and platform | 5 | `CallDepthStackTest` |
| R2-S5 map index a function of the keys | 6 | `MapLayoutTest`, `DeterminismTest` |
| R2-S6 rollback releases new subscriptions | 3 | `TransactionTest` (pre-transaction collection) |
| R2-S7 a raise after a rollback follows the modules disabled now | 8 | `TransactionTest` (disable inside the action); nothing to rebuild (refinement 21) |
| R2-S8 heavy branches; `ldc` weights | 1 | `MeteringPlanTest`, `limits/budget/matchHeavyArms` |
| R2-S9 sweep at the n-th charge | 2 | `LimitSweepTest` |
| R2-S10 allowances fixed in advance | 7 | `AllocationBoundTest` |
| R2-S11 departure recorded | 1, 10 | the Javadoc of `metering` and `ResourceLimits`; design 19 checked |
| R2-S12 Java tests in both modes | 2 | the fifteen classes under `Metering` |
| RT-B1 handler traps charged; allowance; kept cap | 9 | `limits/events/trapStorm`, `FaultIsolationTest` |
| RT-S1 shares keyed by the function's module | 9 | `FaultIsolationTest` (library case) |
| RT-S2 who grants shares | 9 | `FaultIsolationTest` (script raise in a handler) |
| RT-S3 transactions and dispatch | 9 | `TransactionTest` (action raising twice) |
| RT-S4 the listener's share | 9 | `FaultIsolationTest` (logging listener) |
| RT-S5 earlier traps kept on a rethrow | 9 | `FaultIsolationTest` (suppressed) |
| P1-B1 the host-raise bound after a restore | 9 | `SubscriptionCapTest` (restore of a million subscriptions refused, then under a higher cap) |
| P1-S1 subscription count after rollback | 9 | `SubscriptionCapTest` (subscribe to the cap, roll back), `VmInvariants` |
| P1-S2 a handler's module | 8 | `ModuleIndexTest` (global-path publisher), `VmInvariants` (slot index) |
| P1-S3 a trap charged once | 9 | `limits/events/recursiveRaiseUnderBudget`, `EventsTest` |
| P1-S4 the sweep and file directives | 1 | `LimitSweepTest` first run (refinement 19) |
| P1-S5 twins chosen in lowering | 4 | `VmSizeOracleTest`, the sweep's size leg |
| P1-S6 step 1 too large | 1, 2 | the split |
| P1-S7 byte identity between steps | 1 | the class digest in `ScriptSuiteTest` |
| P1-S8 the dispatch stack in AL4 | 5, 7, 9 | `AllocationBoundTest` |
| P1-S9 no second unmetered checker | 1 | `SandboxAuditTest` |
| P1-S10 cap after restore and reload | 9 | `SubscriptionCapTest`, `limits/events/capAfterReload` |
| P1-M1 the fallback's overcharge | 2 | item 1's text; `largeBodyLoop` a `while` |
| P1-M2 budget and dispatch before step 9 | 1–8 | interim rule 5 |
| P1-M3 one walk | 4 | `VmCountsTest` |
| P1-M4 a check that can fail | 4 | `VmSizeOracleTest` (walk-count hook) |
| P1-M5 no scaffolding | 1, 2 | interim rule 1; `GoldenSaveTest`, `RestoreTest` in both modes |
| P1-M6 unmetered dispatch cost stated | 5 | design MT6; `Event` unmetered ≤ 1.05 |
| P1-M7 the sweep hook | 1 | refinement 4 |
| P1-M8 requirements without a test | 1, 8, 9 | `BudgetGrantTest`, `FaultIsolationTest`, `TransactionTest`, `faults/subscribeWhileDisabled` |
| P1-M9 commits | all | one commit per step; step 10 two |
| P1-M10 small gaps | 3, 5, 8 | the TX2 messages, `EventsTest` (balanced stack), `ApiAccess` |
| P2-B1 a trap through a nested host entry | 9 | `TrapRoutesTest` (every route), `EventsTest` (disabled module in a recursive raise) |
| P2-S1 a restore's initialisers and the cap | 9 | `SubscriptionCapTest` (save at the cap, subscribing initialiser) |
| P2-S2 `setLimits` and a rollback | 3, 9 | `TransactionTest` (refusals), `SubscriptionCapTest` |
| P2-S3 the restore over the cap in the suite's model | 9 | no mismatch record (refinement 18); `SubscriptionCapTest` |
| P2-S4 which subscriptions a restore keeps | 9 | none kept selectively: the restore is refused (refinement 18) |
| P2-S5 retired slots and index reuse | 8 | `ModuleIndexTest` (unavailable handler, new module) |
| P2-S6 a global path's publisher | 8 | `ModuleIndexTest` (replacement, reload, rollback, restore, late slot) |
| P2-S7 the mid-dispatch flag | 8 | no flag (refinement 21); `FaultIsolationTest` (listener's trapping call) |
| P2-S8 the digest's capture | 1 | refinement 16; `ScriptSuiteTest` |
| P2-M1 `DEFAULT` and interim rule 5 | 2 | interim rule 5 |
| P2-M2 a break on the restore path | 9 | the third deliberate break |
| P2-M3 the bound's invariants | 9, 10 | design 12; `VmInvariants`, `TrapRoutesTest` |
| P3-B1 a rolled-back reload's subscriptions | 9 | design AL7's table; `SubscriptionCapTest` (library case), `VmInvariants` after every rolled-back reload and failed installation |
| P3-S1 retired slots and a name met again | 8 | `NONE` (refinement 17); `ModuleIndexTest` (removed function, name reinstalled, rename) |
| P3-S2 indices in a restore; the flag array's writers | 8 | refinement 17 (phase 1, `linkPathValue`); step 8's Classes; `ModuleIndexTest` (refused restore) |
| P3-S3 global bridges in the digest | 1 | refinement 16 (per file; one key, one digest) |
| P3-M1 declared handlers never counted | 9 | design AL7's table; `SubscriptionCapTest` (failed installation) |
| P3-M2 first reports; a trap from another VM | 9 | design 12's bound; ED4 (keyed by VM); `TrapRoutesTest` |
| P3-M3 the restore refusal's exception | 9 | design 5.13.12's row; `Vm.restore`'s `@throws` |
| P3-M4 the per-handler cost | 1, 5, 8, 9 | design 3.2, ED3; `EventBenchmark.scriptDispatchMany` |

### Rule ids

| Rules | Step |
|-------|------|
| MS1–MS5, MS7 | 1 |
| MS6 | 2 (both modes), extended in 4 |
| MT1–MT5 | 1; transaction 3; MT2–MT3 raise and listener grants 9; MT5 for the cap 9 |
| MT6 | 1 (generated code), 4 (twins, null tests), 6, 7 |
| EB1–EB4 | 1 (generated code), 2 (outcomes), 6 (runtime work) |
| EB5 | 6 |
| CD1–CD3, CD6 | 5 |
| CD4, CD5 | 1 (host entries), 5 (dispatch) |
| AL1–AL5, AL7 (collections, strings) | 7; AL4's dispatch stack row 5 and 7 |
| AL6 | 4 |
| AL7 (subscriptions) | 9 |
| VS1–VS7 | 4 |
| TR1 | 1, 4, 7, 8, 9 (one kind each) |
| TR2, TR3, TR4 | 1; TR2 for handler shares 9 |
| TR5 | 9 |
| TX1–TX7, TX9, TX10 | 3; the size in 4; the subscription counts in 9 |
| TX8 | 3, 8, 9 |
| FI1–FI5 | 8 |
| ED1 (module indices, which share a handler runs on), ED3 | 8 |
| ED2 (the stack), ED7 | 5 |
| ED1, ED2, ED4–ED6, ED8 | 9 |

## Amendments during implementation

### Step 1

1. **Digest keys.** A class of a file's run is keyed by the file's source name, the class's position among the classes
   the run compiled, and its name: a file that reloads or restores compiles one module more than once. The event
   bridge's key carries the hex `String.hashCode` of the engine's event signatures in declaration order.
2. **One loop mechanism.** Every loop, `while`, range, collection and map loops and the loops of the generated
   helpers, counts down its chunk in two `int` locals after its test (after the skip of removed entries in a map
   loop) and calls `Meter.chunk(II)I`, which charges the next chunk and returns its iterations. There is no
   strip-mining, so `BoundStatement.Loop` keeps no range (refinement 3 is dropped) and there is no `charge(J)V`: the
   allowlist holds `enter`, `leave`, `charge(I)V` and `chunk(II)I`. Step 2's measurements decide whether range and
   collection loops need strip-mining after all.
3. **Interim depth unit.** Until step 5, `callDepth` counts frames: each metered entry adds its depth weight, its own
   frame plus the longest chain of folded callees, and a host entry one; a trap's message says `frames`.
4. **Owners.** A Java callback called outside a call, a host raise and a snippet grant their share to no module;
   `budgetOwner()` is empty for them. Step 9 gives a host raise's shares their modules.
5. **No charge for the right side of `&&` and `||`, nor for the arms of an `if` value.** Expressions are counted in
   their enclosing region as light branches; only statement `if` arms, `else` blocks and `match` arms can be heavy.
6. **Global bridges, adapters and the event bridge stay unmetered.** They hold no script loop: their calls into script
   code reach metered entries.
7. **Generated helpers have no entry charge.** The helpers of equality, text forms and map lookups recurse only
   through their own loops, which charge one step per iteration, so deep data is charged per element.
8. **Declaration initialisers** (`$init$`) are not metered: their code is counted in the region of the initialiser
   part that calls them. Initialiser parts and snippets charge at their entry like functions.
9. **TR4 in `ScriptStacks`.** A trap thrown while `Meter.enter` runs (its budget or depth trap, or a stack overflow
   there) drops the callee's frame when a script frame lies below it, so it is reported at the call. No flag on the
   trap is needed. The metered entry marks the line of the function's first statement, so an entry trap with no
   script frame below (a host entry's own callee) reports that line, not the header: `entryTrapFromHost` expects it.
10. **Metered size estimates.** A metered compile estimates every local access as wide, adds the meter's calls to each
    method, loop, heavy branch and return, and adds two local slots per loop and the meter's constant pool entries,
    so E0209 still holds for metered code.
11. **The suite's limits.** The test host applies `NONE` to every metered VM it creates, and each
    `// setup: limits` directive starts from `NONE` and sets the components it names: a metered file without limits
    runs as an unmetered one does, its deep recursions included.
12. **Where the sweep and the audit live.** The first run is `testsuite.LimitSweepTest`, which runs every suite file
    metered and audits its classes with `internal.runtime.MeteringAudit` (test code). `LimitSweep` and the test
    callback of refinement 4 come with step 2's injection legs.
13. **Suite runs exclude each other.** `ScriptSuiteTest` and `LimitSweepTest` run the same files, which change the
    static fields of fixture classes, so both hold the JUnit resource lock `SuiteFiles.SUITE_RUN`.
14. **What the audit checks.** `MeteringAudit` checks the entry, the returns, the loops, the weights against the code
    length and which methods are metered. It does not look for heavy branches nor for a charge between the writes of
    one store: `MeteringPlanTest` checks the choice of heavy branches, and charges sit only at entries, loop tests
    and branch heads, never inside the straight-line writes of one store.
15. **The metered warm-up** runs from `MeteredWarmUp`'s static initialiser when the first VM of a metered engine is
    created, so a process that never meters runs none of it; `WarmUpCoverageTest` runs its probe in both modes.
16. **Regions are weighed whole.** A region's weight is the estimate of all its code, every light branch included,
    not of its heaviest path, and the code after a construct that may `return`, `break` or `continue` is no charge
    point of its own: it stays in its region. A call is then charged at most its path's weight plus 4 steps per light
    branch it skips and the rest of a region it leaves early (design EB3's bound); `earlyExitSearch` checks that an
    early exit from a loop is still charged only its chunks.

### Step 2

1. **The counter is a `long` and the slow path only throws** (design EB4). Step 1's `int` counter refilled from a
   `long` reserve in an out-of-line slow path that returned. The warm-up traps make that path warm, so C2 compiled it
   as a call inside every loop, which kept it from unrolling and vectorising: metered `while` reading a list ×5.3 of
   `main`, range sum ×5.9 (`benchmarks.md`, one fork). Any path that returns, even behind a test of a field that
   is always `null`, did the same. `Meter` now keeps `steps` in a `long`, each charge subtracts and throws when it
   goes negative, and nothing else; after a budget trap the share stays exhausted. `MeterTest` checks budgets over
   `Integer.MAX_VALUE` and an unlimited budget instead of refills.
2. **Range and collection loops that cannot leave early are charged up front** (item 1's fallback, applied; design
   EB2, 4.2). `LoopJumps.leavesEarly` decides it on the lowered body (a `return`, which `?` lowers to, or a `break`
   out of the loop or a loop around it). Such a loop calls the new `Meter.chargeIterations(JI)V` once its variable
   and end, or its length, are set, and is emitted as `main` emits it; a loop with an early exit, a `while` and the
   loops of the generated helpers keep step 1's chunks. A range loop counts its iterations from `BoundStatement`'s new
   `LoopRange` (refinement 3 taken up again, without strip-mining: `Lowerer.lowerFor` sets it, `Spiller` and
   `FunctionMembers` carry it); a collection loop from its length; a **map loop from its live length**
   (`MapStorage.length`), so removed entries are not charged, as with chunks. The allowlist and `CompilerRuntime`
   gain `chargeIterations`, with its warm-up probe. `MeteringAudit` accepts a loop whose first instruction is
   preceded by a call of `chargeIterations` instead of a chunk. `infiniteRangeLoop` now traps at the outer loop,
   before it starts; `rangeLoopLeavingEarly` checks that a range loop with a `break` is still charged in chunks.
3. **The first chunk stays 1** (item 3). The search gains more than 5% with intervals apart in two of four
   alternated `-f 5` pairs, 3.9% in one and nothing in one; `scriptSmallLoops` does not move (`benchmarks.md`).
4. **The heavy-branch threshold stays 4** (item 4): 4, 8 and 16 are all within 1.05 of no heavy branch on
   `Match.script*`, the vector benchmarks and `LimitsBenchmark.scriptHeavyArms`, so the smallest is kept.
5. **`while` loops** (item 2). Reading a list, 1.34 of `main` (noise rule), within the target of 1.5 with step
   1's counter shape. Over locals, 1.08 against the threshold of 1.05: **recorded as missed**.
6. **The sweep's meter is a subclass** (refinement 4 changed; design 16.2). Amendment 2.1 leaves no room for a hook in
   `Meter`'s slow path, so `Meter` is no longer final and has no sweep code. `RuntimeHooks.newMeter()` creates each
   metered VM's meter: a plain `Meter`, unless a hook installed on the creating thread supplies another
   (`Hook.newMeter()`). `LimitSweep` is such a hook; its `Swept` meter overrides the five charging methods, tells the
   sweep before each charge, and when told to trap forces the condition of the meter's own check: it spends the
   share's steps, or raises the depth past the limit (an unlimited depth is kept one below `Integer.MAX_VALUE` so that
   it can), then calls the real method, which throws, so a depth trap at an entry still comes from `Meter.enter`
   (TR4). Generated code loads the meter as a constant, so a production VM's calls compile against `Meter` alone.
   `LimitSweepTest` runs the metered warm-up before installing the sweep, so that its charges are no file's.
7. **The probe after a rerun is a host call** (16.2 point 2): a snippet cannot name modules, so `VmInvariants
   .probeFunctions` picks each installed module's first exported function without parameters, and the probe calls
   it under `NONE`; any trap but a limit passes. `StandardTestHost.run(script, atEnd)` hands the probe the VM the file
   ends in, after the round trip.
8. **What a rerun ignores.** A rerun's round trip ignores the "needless opt-out" problem
   (`StandardTestHost.NEEDLESS_OPT_OUT`): a file that opts out of the round trip may end, once trapped early, in a
   state that round-trips. Everything else a rerun reports is a failure: the injected trap not raised at its site,
   invariants, the round trip's bytes, and the probe.
9. **Sampling** (refinement 8, item 5). The full budget and depth legs take 35 s (6,081 injections), which
   extrapolates to about 120 s with four limits and two legs, so the default build reruns every site of the files
   under `limits/`, `transactions/`, `faults/`, `events/` and `traps/` and every eighth site of the others, by
   limit, class, method and offset (17 to 22 s); `-Dlimits.sweep=full` reruns every site. Sampled at 8, the four
   limits and two legs extrapolate to 47 to 69 s: steps 3 to 7 measure again and sample the other files more sparsely.
10. **The deliberate break** moved the chunk countdown of `ControlFlowEmitter`'s loops after the whole body, in a
    copy of the tree, rather than after one store. `ScriptSuiteTest` (11 files of `limits/budget`) and the sweep's
    first run (the same files and `MeteringAudit` on `ifLetInLoop`) caught it; the injection legs found nothing more,
    since an injected trap comes from the meter's own check wherever the charge sits.
11. **Both modes** (item 6). `Metering`'s two constants build the engine of each of the fifteen classes; the metered
    one sets `ResourceLimits.DEFAULT`. The fixtures that were public nested types of `EventsTest`, `HostArrayTest` and
    `ConcurrentVmsTest` move to `EventsFixtures`, `HostArrayFixtures` and `ConcurrentVmsFixtures`, since a public class
    annotated with `@ParameterizedClass` makes javac warn about exports, which fails the build; the three test
    classes become package-private. `ReloadRollbackTest` builds its modules per instance. `GoldenSaveTest`'s generator
    runs unmetered only (it writes the golden files once); its checks run in both modes, so MS6 holds. Three tests
    expect a stack overflow and get, metered, the depth limit instead: `VmTest` and `HostCallsTest` a `call depth
    exceeded` trap without a cause, `EventsTest` a handler trap per handler that `vm.raise` reports instead of throwing,
    leaving the depth raised (interim rule 2, until step 5's ED7). The metered mode adds 2.3 s of test time (item 6), so
    refinement 12's fallback does not apply.
12. **What step 1 listed and did not add.** The directive `// expect trap owner: NAME` (the test host checks the trap's
    `budgetOwner()`; scripts README), `BudgetGrantTest` (one share per outermost entry, per Java callback outside a
    call, per module initialiser and per initialiser a restore adds; a nested entry shares its caller's) and the
    `limits/budget` files step 1 listed but did not add: `entryTrapFromHost`, `entryTrapLine`,
    `greedyCallerInnocentLibrary`, `mutualRecursionAcrossModules`, `reentryDoesNotMultiplyBudget`,
    `reloadInitializerLoops`.
13. **`LimitsBenchmark` leaves calls across modules to `ModuleBenchmark`**, whose `scriptCrossModuleCall` measures
    them already (0.04 ns per metered call).

### Step 3

1. **A transaction is one more level of host entry** (TX1, MT2–MT3). `HostEntryState.beginTransaction` recounts dirty
   counts, grants a metered VM one share owned by no module and adds a level of nesting; `endTransaction` removes it.
   The action's entries are nested entries, which neither recount nor grant, so the entry path (`enter`, `exit`,
   `abandon`) is unchanged and tests no flag (TX6): the unmetered suite's class digests are unchanged, the digest
   file gaining only the keys of the `transactions/` files.
2. **One lock, with its reason.** `HostEntryState`'s `definitionsLocked` flag becomes a `Lock` (`RESTORE`, `RELOAD`,
   `TRANSACTION`) whose refusals name it: definitions keep the message of M7 during a restore or a reload and get
   `the VM's modules and definitions cannot change during a transaction`; `setLimits` is refused under each lock
   (`the VM's limits cannot change during a restore`, `... a reload`, `... a transaction`). `save` inside the action
   throws `the VM cannot be saved during a transaction`, before the check between calls; `transaction` during a call,
   another transaction, a save, a restore or a reload throws `a transaction can start only between calls`.
3. **`VmRoots` replaces four lists.** `InstalledModule.rootCells`, `VmEvents.roots`, `HostArrayBindings.roots`,
   `VmRuntime`'s `rootCellsOf` and `RootCell`, and the `cellsOf` of `VmSaveView` and `ReloadJournal` fold into
   `VmRoots`. Each module's cells are derived from its state schema once, as it is installed
   (`InstalledModule.cells`, made by `InstalledModule.installing`): they equal the linkage's former list over the whole
   suite and the reload and restore tests (checked once), and their names are made only for a recount's roots.
   `ReloadJournal`'s registry and host-variable records become `VmRoots.RecordedRegistry` and `VmRoots.RecordedCell`;
   `Transaction` shares the registry records and keeps its cells and handlers in flat arrays, which took `empty` without
   the host array from 8.9 to 1.6 µs (a first version built named records per cell and copied each registry's array
   into a list).
4. **The action's subscriptions are found by sequence.** `EventRegistry.withdrawSince(formerCount, release)` withdraws
   the active entries whose sequence is at least the recorded subscription count (TX4 rollback item 2), releasing
   their handlers unless the counts are dirty; `RecordedRegistry.reinstate` then puts the recorded entries back.
5. **A retain that would copy is an error.** `Transaction` checks that each retain returns the object it retained
   (`ColumnStorage.retain` copies a pinned storage), and throws otherwise, before the action runs: between calls no
   storage a root references is pinned, so the check documents the assumption TX5 rests on.
6. **The directive is file-level and compares identity bytes.** `// setup: transactional` comes before everything,
   once, like `// setup: metered`, and wraps each snippet section. On a trap the runner compares the state's bytes
   as a reload's round trip writes them (`VmInvariants.stateBytes`, Java objects and subscriptions by identity), not
   `save()`'s, so a file holding objects without codecs is checked too. Since nothing runs after an expected trap,
   the `transactions/` files show what a rollback restores through that check and put their `expect:` lines first.
7. **The seeded run cuts its transactions with host failures and a seeded budget**, not with the sweep's hook: after a
   seeded prefix the host throws, or a script call reaches a host function that throws an exception (a `java
   exception` trap) or an `Error` (dirty counts), or, metered, the transaction runs under a seeded `executionBudget`.
   The sweep's transactional leg injects at every charge site already. A reference VM replays only the committed
   sequences without transactions, and the two VMs' final saves must be equal; the host trims the callbacks Java
   kept (`TransactionFixtures.Stash`) after each rollback, as TX3 leaves Java's state to the host.
8. **Refusals from a callback** are tested from the event trap listener, beside the action and a host function.
9. **The sweep's transactional leg** (refinement 6) runs for each file with snippet sections: the file runs with
   `// setup: transactional` and must meet its expectations; its hook (`LimitSweep.Leg.TRANSACTIONAL`) counts only
   the charges inside transactions, which the test host tells it of (`StandardTestHost.Transactions`); one more rerun
   (`Leg.ABORTING`) has the host throw after every section. The checks after each rollback are the directive's.
   The leg adds 152 files, 518 sampled injections (1,088 in full) and 152 aborting reruns to the plain legs' 2,205
   (6,212); `LimitSweepTest` took 22 to 38 s alone (the machine's other load varies) and 36.7 s inside the full build,
   within its 40 s, so the sampling stays every eighth site.
10. **`RealisticState`'s host array is the transaction benchmark's.** `declareTerrain` and `bindTerrain` add the
    opted-in 200 KB array `terrain` to the engine and VM of `TransactionBenchmark` only, so that `SaveBenchmark` and
    `ReloadBenchmark` keep measuring the state they measured. The module `world` gains a variable `hurts` (in place of
    a filler) and the functions `hurt(index)` and `countHurt()`. The rows without the host array are methods of their
    own (`emptyWithoutHostArray`, ...), since a JMH parameter needs a public field, which Checkstyle refuses. The
    actions call `world` through function handles, as a host's update loop does (`vm.call` by name resolves method
    handles on every call, which doubled `rollback`), and `rollback` ends with a host exception without a stack
    trace rather than a trap, so that it measures the rollback, not a trap's construction.
11. **The deliberate break** (subscriptions' handlers left out of the retains, and so of the releases) failed
    `TransactionTest`'s first case (`aCancelledHandlersCaptureIsNotChangedInPlace`), `aCancelledSubscriptionIsRestored`
    and the seeded run, in both modes.
12. **The TX6 reruns were not made.** No generated class changed (the digests of every unmetered class of the suite
    are those of step 2), and the host entry's path is unchanged: `enter`, `exit` and `abandon` of `HostEntryState`
    run the same code, the transaction being only a level of nesting, so `CopyOnWrite`, `List` and `Map` run the code
    step 2 measured.

### Step 4

1. **Twins are chosen at emission, not in lowering.** Lowering stays as it is in both modes: in a metered compile
   `CollectionEmitter.emitRuntimeCall` replaces each runtime call by `CompilerRuntime.meteredTwin(member)`, a fixed
   list of pairs (`appendSlot`, `insertSlot`, `removeAt`, `swapRemove`, `removeLast`, map `appendEntry` and
   `removeEntry`, `FunctionValue.initReference`), so no lowering class tests the setting and unmetered emission is
   untouched. `reserveSlot`, `reserveEntry` and `removeMarked` need no twin: a reserved slot holds nothing yet, and
   `removeMarked` and `clear` test the meter themselves (an operation per call, not per element). The design
   chapter that documents them is 3.5 (the emitter), not 3.4.
2. **A published element's string store is `storeReference(column, index, value, storage)`**, on `ColumnStorage` and
   `MapStorage`, in place of `Meter.replaceString(old, new)`: the store needs the storage to reach the meter (AL6)
   and its length to tell a published element from a slot being written. Metered code emits it for a reference
   column whose type may hold a string (`MeterEmitter.mayHoldString`: not a collection, a function or a
   subscription), pushing the storage once more; `CodeSizeEstimate` and `ModuleSizeCheck` count it.
3. **A string capture is counted by `FunctionValue.initReferenceMetered`**, the twin of `initReference`, in place of
   `Meter.initString(value, capture, string)`: the value reaches the meter through its slot; a scoped value's
   captures are not state and are not counted.
4. **The strings of a new slot are counted when it is published.** Generated code writes a new slot's elements before
   `appendSlot`, `insertSlot` or `appendEntry` publishes it, so the twin adds the row and the strings in one check.
   A twin that traps releases what the unpublished slot holds and neutralises it, as the storage does not own it yet;
   `fill`, which copies one element into `n` slots, checks the whole growth first, and on a trap clears its source
   element, which the frame releases.
5. **Restores, reloads and failed installations set the size by the walk, between calls.** `HostEntryState.settle()`
   recounts dirty counts or walks the size; a restore and a reload settle after their phase 3 (the initialisers of
   the variables they add), and a failed installation settles once the host entry is outermost again. A failed
   installation inside a call takes back the cells it added (`adjustSize(-cellBytes)`) instead: temporaries are alive
   then, and only the walk between calls sees no temporary.
6. **Installation cells are added exactly, constants count 0.** `VmRuntime.install` adds the widths of the cells of
   the module's schema as it registers it and takes them back if it fails. An installation's constants (the empty
   storages `createEmpty` makes, the frozen shells of `unretainedCopy`, capture-free values) are immortal, count 0
   and the walk skips them, so VS1's "constants" term is 0.
7. **The walk counts every cell with its width.** `VmRoots.countRoots` adds every cell, not only those holding counted
   objects; a struct host variable's cells, one per scalar, are named `path$index` so no two roots share a name, and a
   cell is read by `instanceof` (`StringCell`, `ReferenceCell`) rather than `Cells.get`, whose type switch the
   unmetered warm-up does not initialise.
8. **Host variables are accounted by difference.** `Vm.defineVariable` and `GlobalVariable.set` take the bytes of the
   writable host variables (`VmRuntime.hostVariableBytes`) before and after the change and adjust the size by the
   difference; the host's change never traps (VS4 checks growth by scripts), and the next script growth traps if the
   host took the size over the maximum.
9. **`maxVmSize` is a setup directive** (`// setup: limits maxVmSize=N`), and the sweep's charge sites of the size
   include those below no script frame (`LimitSweep.HOST_CODE`), such as an installation's cells.
10. **A pre-existing bug of milestone 5 is fixed, and three digests change.** A trap inside a later scalar of a struct
    `let` initialiser (`let bag = Bag { items: b, n: { a[5] = 2; 1 } }`) released a counted local and its owner both:
    `ScalarExpansion.lowerDeclaration` cleared the owners of the targets only after the last scalar. A counted local's
    owner is now cleared as soon as the local takes its scalar; a hidden target's owner, which the cleanup handler
    releases in its place, after the last scalar. The test is `traps/trapAfterProtectedInitialiser.script`, which
    failed before the fix in both modes. The change alters the unmetered classes of three files, whose digests were
    deleted and regenerated: `collections/values/ownedCompoundReads.script`,
    `collections/values/replacedByValueWithoutCollection.script` and `functions/values/everyHolder.script` (unit 0).
    Plan rule 8 allowed only step 5 to change digests; this is a second, listed exception.
11. **The size leg sweeps a share of the files.** Nearly every allocation is a site of the VM size, and the first run
    finds each charge's site by walking the stack: recording them in every file added about 12 s to the sweep alone (36
    to 39 s against 24), and sampling the reruns more sparsely saved little (31 s), the recording being the cost. So a
    first run records the size's sites (`LimitSweep.recording(leg, recordsSizes)`) only in the files under
    `limits/size/`, under `-Dlimits.sweep=full`, and in one file in eight elsewhere, chosen by the hash of its name
    (`LimitSweepTest.sweepsSizes`); their sites are sampled as the file's other sites are. Alone, alternated,
    `LimitSweepTest` took 22.3, 23.2 and 22.7 s with the size leg and 30.4 (an outlier of the machine's load), 21.5,
    21.8, 23.6 and 24.7 s without it; inside the full build, 36.7 s (as at step 3)
    and 52.8 s in a later build under a load of 4.6, the build's own tests running beside it.
12. **Known gap: a multi-column string store checks per column.** A store of a struct with two or more string fields
    into a published element checks each column in turn, so a trap at the second leaves the first written (with the
    size following it: the counter still equals the walk). A store that checks the whole element first would need
    one more runtime member per element shape. Closed by step 5 amendment 1.
13. **Tests placed differently.** `VmSizeOracleTest` covers the rows of VS2 this step implements (`string?` variables
    and sum payloads, strings in list and map columns through every store and removal, copies and `filled`, lambdas
    capturing strings and scalars in a loop, host variables, a failed installation), each checked after every call
    and in both modes, where the unmetered size must equal the metered one; it also holds the rollback case
    (`aRollbackSetsTheSizeBack`, in place of a `TransactionTest` case) and the restore over the maximum. The
    walk-count hook was not added: nothing walks the size during a call, by construction (`settle` runs only when the
    outermost host entry ends, a failed installation inside a call adjusts instead), and the timings of the
    benchmarks below would show a walk per call. `sizeNotChangedByTrap` is `MeterTest`'s
    `aSizeIncreaseOverTheMaximumTrapsBeforeTheChange` and the sweep, which checks "the counter equals the walk"
    after every injected size trap. `limits/size/` holds `growthOverCalls`, `stringVariableGrows`,
    `lambdaCapturesStringEachCall`, `substringsKeptInList`, `mapStringKeysGrow`, `copiesCountUntilDropped` and
    `initializerOverCap`; each but the last two traps at exactly its maximum (one byte less traps earlier, checked
    once).
14. **Cut point.** Frozen copies and subscriptions are not counted yet: a frozen copy is immortal and counts 0, so a
    callback Java kept that stores its frozen collection capture adds nothing for it, and a subscription adds
    nothing. What remains for them: `Freezing`'s deep size, the immortal branches of `retain`, `release` and the
    release walk, `EventRegistry`'s 56 bytes, their rows in the walk, and the files `callbackStoresCapture` and
    `subscriptionsCount`. Everything else of the step is done. Done in step 5 (amendments 2 and 3).
15. **Deliberate breaks**, one per kind of place, each run against `VmSizeOracleTest` and the sweep, then reverted:
    - the add of a new slot skipped (`ColumnStorage.growForSlot`): caught by `VmSizeOracleTest`'s `stringsInCells`,
      `stringsInLists`, `lambdasCapturingStrings`, `aRollbackSetsTheSizeBack` and
      `aRestoreSetsTheSizeAndAVmOverItsMaximumTrapsAtItsFirstGrowth`, and 89 files of the sweep;
    - the subtract of `removeLastMetered` skipped (the plan's break): caught by `stringsInLists` and 8 files of the
      sweep;
    - a string stored into a published reference column without its replace (`ColumnStorage.storeReference`):
      caught by `stringsInLists`, `aRollbackSetsTheSizeBack`, the restore case and 34 files of the sweep;
    - a string capture not added (`FunctionValue.initReferenceMetered`): caught by `lambdasCapturingStrings`, the
      restore case and 8 files of the sweep;
    - a removed map entry not subtracted (`MapStorage.removeEntryMetered`): caught by `stringsInMaps` and 9 files of
      the sweep.
    Each failure is "the VM's size is wrong: accounted A bytes, but the walk of its state finds W". The sweep then
    recorded the size's sites in every file (before amendment 11).
16. **Benchmarks** (`benchmarks.md`, step 4): unmetered within the rule (geometric mean 0.986, largest 1.042); metered,
    every threshold holds but two, recorded as missed: `Lambda.scriptCreate` (×2.17 over `main` against ≤ 1.30),
    whose cost is VS3's mortality of values with scalar captures, not the accounting, and `Map.scriptLookupInt`
    (×1.41 against ≤ 1.20), already so before this step. Step 4 has no fallback; the lambda's is a design decision.

### Step 5

1. **Whole stores (step 4 amendment 12 closed).** A store of several scalars that may hold strings checks the change
   of the whole store once, before its first write, so a `vm size exceeded` trap leaves the place as it was. Two
   shapes, both chosen at emission in metered code only (the unmetered bytes are unchanged): a multi-target
   `ScalarAssignment` with two or more cells that may hold a string evaluates its sources into temporaries, sums
   `stringBytes(new) − stringBytes(old)` over those cells and calls `Meter.change` once, then stores; consecutive
   `ColumnWrite`s of one element (equal storage and index operands, each a literal or a local) sum
   `ColumnStorage.referenceChange` or `MapStorage.referenceChange` over their reference columns, call
   `Meter.change`, then store plainly (`CollectionEmitter.wholeElementStore`, `StatementEmitter.emitAll`).
   Captures, literals, `fill`, added slots and host variables were whole already: what they write is not published
   until their single check passes. `CodeSizeEstimate` and `ModuleSizeCheck` weigh the temporaries and the calls.
   The test is `WholeStoreTest`: thirteen store shapes (cells, a struct field, a sum, a list element, a field of
   one, `for var`, a map value, a map key, `add`, `fill`, a literal, captures, a host struct variable), each run
   once per size charge it makes with the trap injected at that charge, the stored value compared with the one
   before; eight failed before the fix. The language has no `addAll`, so the brief's case for it does not exist.
2. **Frozen copies count by deep size, measured when first needed.** `Counted` holds a frozen copy's deep size,
   computed by the walk (`VmCounts.deepSize`, the sum of `sizeBytes` over the frozen copies it reaches) the first
   time a reference is counted, instead of at freezing: most frozen copies are never stored in the state. A frozen
   copy is marked by `Freezing` (`frozenShell` of storages and function values) and by a load
   (`makeLoadedImmortal`: a save holds no other immortal storage). A retain that stores one in the state
   (`ColumnStorage.retain`, `MapStorage.retain`, `FunctionValue.retain`) adds its deep size with a check, as such
   a retain may already trap by copying a pinned storage; a protection (`PinStack`) and `fill` add it without one,
   the first being taken back when the call ends, the second adding to a storage counted already, which the next
   growth checks. Releases and the release walk subtract it. The walk counts each frozen copy once per reference
   the state holds, not those other frozen copies hold (`CountedObject.stateReferences`).
3. **Subscriptions count 56 bytes, from the registry's meter.** A handler's slot carries no meter unless it is a
   lambda's, so `EventRegistry` takes the VM's meter (`HostEntryState.meter()`, passed by `VmEvents`); step 5's
   dispatch charge uses it too. `subscribe` grows the size first, and gives it back if the handler's heap copy
   traps; `Subscription.cancel` shrinks it; `cancelUncounted` (a reload's migration) and the withdrawals of a
   failed installation leave it to the walk that follows them. `VmRoots` gives each active subscription and each
   pending restored one 56 bytes; declared handlers count 0, as installation constants. Tests: `VmSizeOracleTest`'s
   `frozenCapturesStoredByACallbackJavaKept` and `subscriptionsCreatedAndCancelled`, and `limits/size/
   callbackStoresCapture` and `subscriptionsCount`, each trapping at exactly its maximum (one byte less traps
   earlier, checked once). Deliberate breaks: a frozen retain adding nothing was caught by
   `frozenCapturesStoredByACallbackJavaKept`, `callbackStoresCapture` and its sweep; a cancel giving nothing back by
   `subscriptionsCreatedAndCancelled`, `subscriptionsCount` and the sweep of every file that cancels (`events/
   subscriptions/cancelTwice` and the others).
4. **An event dispatch weighs 10 units, not 6.** `CallDepthStackTest` measured two paths that 6 units leave under
   CD1's margin on aarch64, interpreted: a handler raising its own event with frames of 60 locals (1,664 bytes per
   level, charged 1.24 times) and a handler whose host function raises its event from Java (host function,
   `vm.raise`, host entry, dispatcher: 2,689 bytes per level, charged 1.13 times). With 10 units
   (`Meter.DISPATCH_DEPTH`) every path is charged at least 1.29 times its bytes. Design CD2's table and figures,
   ED2, ED7 and 5.12 updated; `EventsTest.aDispatchThatTrapsOnItsOwnDepthLeavesNoRecord` keeps its limit of 17.
5. **A small frame weighs 3 units.** `FrameSizeEstimate` counts, besides the parameters and the lowered code's
   locals and counted locals, 8 temporary slots every emitted method may take and 4 slots per level of nested
   operands, so the smallest recursive function weighs 3 units, not 2. CD1's levels under the default are 1,365
   direct, 682 through a function value and 227 through a Java callback (design updated); every path keeps its margin.
6. **The trap's unit is "units":** `call depth exceeded (limit 4096 units)` (`TrapKind`, `ScriptTrap`).
   `limits/budget/entryTrapLine` sets 21 units, the least that lets `outer` in (12 to 20 trap in the initialiser).
7. **Helpers charge their own depth.** `$equals$n` and `$text$n` are not functions of a `MeteringPlan`, so CD3 is met
   in the helper unit: each charges `FrameSizeEstimate.unitsOf(24 + 2 × columns)` at its entry
   (`HelperUnit.enterDepth`, `Meter.enter(0, units)`) and gives it back before each return. The metering audit exempts
   them from its coverage and must-be-metered rules and leaves them out of the folded chains it checks.
8. **The initialiser's depth adds its variables' initialisers.** A module variable's initialiser is a method of its
   own (`$init$`), called by `$initialize`; the initialiser's depth weight adds the deepest of their frames, which the
   audit found missing.
9. **Only traps pop a dispatch record in the dispatcher.** `EventRegistry.enter` is unchanged; `trapped` pops in a
   `finally` if the listener throws, and `finish` pops. Any other throwable leaves through a host entry, which records
   the dispatch stack's size (`HostEntryState.enter`) and unwinds to it (`abandonEntry`, which `HostEntry`'s handler
   now calls in place of `abandon`). `VmInvariants` checks the stack empty between calls.
10. **The registry takes the dispatch stack and the meter.** `EventRegistry` is built with the VM's `DispatchStack`
    and meter (`VmEvents`); `snapshot` charges and pushes, so the readers that only look at the entries (`VmRoots`,
    `VmSaveView`, `ReloadSwitch`, `VmRootsTest`, `LinkageSnapshot`) call the new passive `entries()`.
11. **Two event tests change their metered expectations**, as ED7 intends: in `EventsTest`, a handler raising its own
    event without end now traps once, in the innermost dispatch, and every outer handler goes on
    (`aHandlerThatRaisesItsOwnEventWithoutEndTrapsWithTheCallDepth`); a handler's stack overflow lets the later
    handlers run (`aStackOverflowInAHandlerEndsTheDispatchWithoutTheListener`: one trap; `first`, `third`, `later`
    printed). Unmetered, unchanged.
12. **The class digest's three `<events>` entries are replaced** (the bridge's instance `finish`): keys `523984de`,
    `9e6f1d2d` and `b2080f71`.
13. **`CallDepthStackTest`'s shape.** `ChildJvm` is the launcher extracted from `StackOverflowRecoveryTest`;
    `DepthStackProbe` is the child. Four children run at once: interpreted at 512 KB and 1 MB, which measure (an
    unmetered recursion's levels to the overflow, and the units a metered one charges per level from the levels two
    limits allow) and check, and compiled at both, which check only, compiled depth varying between runs (design
    5.1). The measurements are logged (`System.Logger`): Surefire keeps no `TestReporter` entry, and Error Prone
    rejects `System.out`. `mutualRecursionAcrossModules` recurses through a lambda the importing module hands to the
    other's export, since two modules cannot import each other (E0304). The deliberate break (no value-path units)
    was caught by `CallDepthStackTest` alone, at least eight rows under 1.25, the named-value rows among them; the
    suite, the sweep and `MeteringPlanTest` stay green.
14. **The frozen accounting reads its meter only for a frozen copy.** `Counted.addFrozenReference()` and
    `countFrozenReferences(int)` reach the VM's meter through the abstract `sizeMeter()` (`slot.meter()`,
    `shape.meter()`) after the frozen test, so the immortal paths of retain and release load nothing more for other
    immortal objects. `FunctionValue.scriptCallMegamorphic` unmetered still misses (×1.06 to ×1.12): `benchmarks.md`,
    step 5.
15. **The warm-ups' depth traps move past the host entry.** In units, the limits of 8 (`RuntimeWarmUp`) and 6
    (`ClassInitialisationProbe`'s metered paths) made the host entry's 12 units trap before any script frame, so the
    counted trap in script code was no longer warmed; both are 40 units, with `down` recursing 40 levels, which traps
    at a recursive call. `ClassInitialisationProbe` builds its metered engine with an unlimited call depth: its `deep`
    runs every path 256 frames deep, more units than the default allows (every path trapped on depth, which
    `WarmUpCoverageTest.noMeteredPathInitialisesAClassAfterTheWarmUp` caught); its metered paths set their own
    limits. `LimitSweepTest` took 25.9 s alone, and 61.3 and 55.9 s inside full builds whose `CallDepthStackTest`
    ran four child JVMs beside it; its site key still walks the stack down to the charge's site.

### Step 6

1. **Frozen copies count per reference, as strings do (step 5 amendments 2 and 14 replaced).** A frozen copy's deep size
   counts once per reference the state holds, by the same stores that count a string's bytes: a cell, a column or a
   capture store calls `Meter.referenceBytes`, which gives a string's `48 + 2n`, a frozen copy's deep size and 0 for
   anything else; a storage's and a function value's `sizeBytes` add what each of their references counts. The retain,
   release, protection and `fill` paths of `Counted` no longer touch the size (`addFrozenReference`,
   `countFrozenReferences` and `sizeMeter` are gone), so the unmetered retain and release paths execute milestone 7's
   code again. `Counted.ownBytes` is the deep-size walk's per-object part, which counts each frozen copy once. A
   `ReferenceCell` whose value may count (any type but a subscription handle's) stores through `Meter.setReference`.
   Design VS1's frozen copy bullet and VS2's `ReferenceCell` and frozen copy rows updated.
   `FunctionValue.scriptCallMegamorphic` unmetered is back at `main`'s: 1.01 on average over two alternated pairs
   (`benchmarks.md`, step 6).
2. **Host entries split per mode; dispatch records are metered only.** `HostEntryState.enter()` and `exit()` are
   milestone 7's code; `enterMetered(owner)` and `exitMetered()` grant, charge and restore the depth, and
   `HostEntry.wrap` binds the pair the VM's mode needs. A host entry records nothing about the dispatch stack: each
   dispatch record holds the nesting of host entries its dispatch began in (`DispatchStack.push(depth, nesting)`,
   `VmEvents.hostNesting()`), and a host entry a throwable leaves pops the records whose nesting is at least its own
   (`unwindEntry`). An unmetered VM keeps no dispatch records (`EventRegistry.snapshot` pushes only with a meter).
   Refinement 2, design ED2 and 5.12 and the overhead table of design 3 updated. `JavaCallback.scriptCall` and
   `Event.scriptDispatch`, unmetered, which this step's first version made 1.15 and 1.10, are back at `main`'s.
3. **Metered entry points carry the `Metered` suffix and take the meter last**, and a metered compile picks them at
   emission (`CompilerRuntime.meteredTwin`, `RuntimeReferences.invokeRuntime`): `Strings`, `TextForms` and `Numbers`
   (`parseI32Metered`, `parseF32Metered`) for string work, `String`'s instance methods through static `Strings` entries.
   A storage operation whose charge must stay out of unmetered code, or out of host work, has a twin:
   `ColumnStorage.createMetered` and `MapStorage.createMetered` (so that a restore, host work, is not charged, and the
   sweep's "a charge below no script code" holds), `insertSlotMetered`, `removeAtMetered`, `appendEntryMetered`,
   `removeEntryMetered` and `removeMarkedMetered` (so that `removeWhere`'s unmetered finishing pass is milestone 7's
   code). Copies (`detach`, `retain`, `JavaAdapter.toJava`) and sorts test the shape's meter for `null` next to their
   allocation, as step 4's twins do.
4. **The probe charge counts probes and charges as the lookup ends.** `$find$n` counts the slots it moves on in a local
   and, before each return, charges `probes / 16` steps with an inline `Meter.charge` when there are at least 16; the
   constant part of a lookup is charged with the calling code, by its loop's iterations or its weight. The step 5
   proposal, `1 + ((end − start) & mask) / 16` through a `MapStorage.chargeProbes` call, measured
   `Map.scriptLookupInt` at 1.61 µs in one run, but bimodal in the next ones (1.6 µs in some forks, 3.7 in others),
   and an inline unconditional `1 + probes / 16` at 2.1 and 3.5 µs: the larger helper did not always inline. Counting
   in a local with the branch measures 1.51 µs in every fork, 1.05 of `main`. The metering audit exempts `$find$n`'s
   backward jump when `Meter.charge` comes before each return, past the label the branch skips to.
5. **`trim` and `quoted` charge the operand's length**, which finding the bounds and escaping scan, not the
   result's; `contains` and `indexOf` charge their worst case, `(s − t + 1) × t`.
6. **A sort's comparisons are weighted by its longest string key**: `n × ceil(log2 n)` iterations of `1 + longest /
   16` steps (`chargeIterations`), plus the permutation, `length × columns / 16`.
7. **String comparisons charge their work everywhere**: `==` and the order operators, a `match` arm's string literal
   or range, and the string fields of `$equals$n`, through `equalsMetered`, `equalsNullableMetered` and
   `compareToMetered` (`ComparisonEmitter`, `ValueTestEmitter`, `MatchEmitter`, `EqualityHelperEmitter`).
8. **Copies and creations charge by length, not capacity**: `length × columns / 16`, the work a copy does (it copies
   the live elements; the rest of the capacity is zeroed by the JVM, as for any allocation, and counted as bytes in
   step 7).
9. **A metered removal charges the rest of its cluster**: the backward shift moves up to the slots after the
   removed one until an empty slot (`clusterAfter`); the lookup that found the entry charged the probes before it.
   A removal that changes `cap(length)` charges the rebuild instead.
10. **A restore rebuilds a metered map's index** at `2 × cap(count)` slots in entry order
    (`MapStorage.publishLoadedEntries`), after the load's index (milestone 7 V9) has checked the keys: the index is
    then exactly what the running VM had. The rebuild is host work and is not charged.
11. **`RuntimeChargeAuditTest`'s rules.** It takes the members from `CompilerRuntime.members()`, `meterMembers()` and
    `eventBridgeMembers()`, less bootstrap methods and metered twins, and walks each member's code from its class
    file: proportional work is a backward branch, a `newarray` or `anewarray` of a non-constant size, a
    `multianewarray`, or a call of a JDK method in a fixed list (`String` and `StringBuilder` work,
    `System.arraycopy`, `Arrays.fill`, `copyOf`, `copyOfRange`, `Float.parseFloat`). The walk skips the code of
    blocks that end in `athrow` (trap messages), does not follow calls into `Meter`, stops at other support members
    (each judged on its own) and resolves an abstract method to its implementations. Its table names each such
    member as charged (the walk from its metered twin reaches a charge) or bounded, with the reason. Deliberate
    breaks: `subscribe` without its charge, and a loop added to `FunctionValue.target`, each failed one test.
12. **`DeterminismTest`'s design.** A charge's fingerprint is a hash of `stepsLeft()` and `depth()` after every
    charge, from a meter subclass (`ChargeTrace`, installed through `RuntimeHooks`); bytes are step 7's. Three legs
    over refinement 9's sample (everything under `limits/` and the first file of each directory; every file with
    `-Dlimits.sweep=full`): a child JVM with `-Xint` (`DeterminismRun`) against the in-process fingerprints; a save
    and restore before each snippet; a reload of each module before the first snippet. A leg skips the files whose
    shape it cannot change without changing their meaning (batches, `loadTogether`, no round trip, install traps).
    Its class time is 17.7 s alone and 30 to 32 s inside the full test run, against a share of 10 s: the `-Xint`
    child's start and warm-up cost 8.2 s, and the in-process legs run each file three times more. The `-Xint` leg on
    `limits/` alone would take 13.9 s. For the orchestrator: the share is exceeded.
13. **One more script file, `limits/budget/mapRemovalsInCluster`**: 31 removals inside one cluster, then lookups in
    a snippet. The deliberate break (a tombstone left by a metered removal, `deleteSlot` a no-op) failed
    `MapLayoutTest` (3 of 3) and, with this file, `DeterminismTest`'s save-and-restore and reload legs; the first
    sample held no map with removals before a lookup. The `-Xint` leg does not catch it: a tombstone is
    deterministic.
14. **`ChildJvm` is public** (`internal.runtime`), for `DeterminismTest` in `testsuite`.

### Step 7

1. **`AllocationBoundTest` cut (the step's cut point).** AL5's test, AL4's per-kind event counts in `Meter` and
   `DispatchStack`'s growth report are not written; the map-growth break failed `limits/allocation/mapGrowth` instead.
2. **Built strings cost `128 + 6n`, not `48 + 6n`.** The builder object, its first 16-unit buffer and the headers of
   its arrays pass 48 bytes; `Meter.BUILT_STRING_BYTES` is 128, used by interpolation, text forms and `f32` parsing.
3. **A number's text form checks the cap after building.** An `i32` or `f32` text is at most 15 units; it is charged
   before, and `string too large` raised after it is built, which only a cap below 15 can reach.
4. **`trim` is not checked against the cap**: its result is never longer than its operand, which was checked.
5. **The collection cap applies only below the JVM maximum.** At `Integer.MAX_VALUE - 8`, the default, the M5 traps
   stay as they were, without a limit in their message (`Meter.collectionCap`).
6. **`FunctionSlot.newValueMetered`**: a value's `96 + 8 × captures` bytes are charged in a twin generated code calls;
   a restore's `newValue` is the host's work (the limit sweep found the charge below no script code).
7. **`ColumnStorage.checkUnpinnedMetered`**: `removeWhere` and `sortBy` charge their scratch, `240 + 48n`, at the
   check before their first pass, so the trap comes before any script code; `sort()` charges in `sortElements`.
8. **`Meter.setAllocationLimits`** sets the three new components, next to `setLimits(long, int, long)`, whose
   callers and tests stay as they were.
9. **A collection text form's `String[]`** is allocated by its generated helper, and charged by `TextForms` with the
   result it builds: after the array exists, before the string is built.
10. **Two script files are shaped by the suite's rules.** `capCheckedBeforeBuilding` traps an installation;
    `substringsKeptInList` calls from modules, since the transactional leg rolls back snippets' growth.

### Step 8

1. **Dispatch records in both modes.** `snapshot` pushes a record in an unmetered VM too, `activeValue` noting the
   current entry for the retired-slot rule and step 9's allowance; the step's benchmark checks the cost.
2. **Indices of reload additions and restored modules** are taken in phase 1, when `RestoreSlots` creates their links
   (`VmRuntime.indexForReloadOrRestore`), not in the switch; a refused batch only wastes them.
3. **Only an installed module can be disabled**: the four methods throw `IllegalArgumentException` ("no module named
   'x' is installed") for a module still installing, so a set flag always belongs to an installed module.
4. **No operator slots to retarget.** The runtime calls no operator of a script type (sorts and map keys use built-in
   orders); methods, operators and text forms go through the module's call sites, which `FaultIsolationTest` covers.
5. **`function unavailable` of a handler through a retired slot** counts against the subscribing module, whose code
   the handler runs on, not the module the trap names (decided for step 8; `ModuleIndexTest`).
6. **Renames and removals exist only in restores**, which build a new VM, so "counts kept by a rename" and "restarted
   for a removed module" are checked as distinct indices with their own counts (`ModuleIndexTest`).
7. **Deliberate breaks.** Leaving `HostCalls`' call sites out of the disable failed three `FaultIsolationTest` cases
   per mode; giving a failed installation's index to the next module failed `ModuleIndexTest`'s failed-install case.

### Step 9

1. **The cap lives in `SubscriptionCounts`**, a per-VM support class next to the counts it checks, not in `Meter`:
   the cap is on state, set by `setLimits` in a metered VM only; an unmetered VM keeps `Integer.MAX_VALUE`.
2. **The reload rollback's withdrawal** is in `EventRegistry.reinstate` (`withdrawSince(formerCount)` before it puts
   the array back), which both rollbacks reach; the transaction's earlier `withdrawSince` makes it a no-op there.
3. **ED5's rethrow suppresses the charged trap too**: the budget trap leaves with the dispatch's first trap and the
   handler trap whose charge spent the budget attached, so no reported trap is lost.
4. **The omitted count** is also added to the first trap when the dispatch is left by a rethrow, not only by `finish`.
5. **The warm-up** calls `activeValue` before its trapped dispatch, since `trapped` now reads the current entry.
6. **The reported mark keeps the last VM only**: a trap that goes A → B → A is charged again in A. No route in
   `TrapRoutesTest` does that; a set of VMs would cost an allocation per trap.
7. **`too many subscriptions (limit N)`** has no unit, as refinement 18's example gives; `ScriptSuiteCoverageTest`'s
   limit pattern accepts a message without one.
8. **`HostEntryState.enterRaise` reads `Lock` only once a lock is set**, so that no metered raise initialises the enum
   (`WarmUpCoverageTest`).
9. **No host raise in the suite**: a snippet is itself a host entry, so a suite raise never grants shares.
   `greedyHandlerOfHostRaise` and `subscribeStorm` are `FaultIsolationTest` cases (65,536 handlers, 5,000,000 steps).
10. **Smaller storms and caps**: `trapStorm` and `trapStormWithListener` use 4,096 handlers, and `SubscriptionCapTest`
    uses 3,000 subscriptions over a cap of 2,000 and a library at 100 of 1,000, since copy-on-write `subscribe` is
    quadratic; the rules checked are the same. The scan bound (`M × S + H`) is checked through `scriptRaiseScanCharged`.
11. **Deliberate breaks.** Keying shares by the subscriber failed `FaultIsolationTest`'s library case (metered);
    charging by the counted flag failed `TrapRoutesTest`'s callback, host-function and other-VM routes in both modes;
    counting no loaded subscriptions failed two `SubscriptionCapTest` restore cases; leaving a reload rollback's
    entries active failed `SubscriptionCapTest`'s library case and 8 `ReloadRollbackTest` cases through `VmInvariants`.
12. **The current handler is recorded by index** into the record's snapshot (`DispatchStack.setCurrent(int)`), one
    `int` store per handler, after the short check measured the two reference stores (benchmarks.md, steps 8 and 9).
    A handler that cancels its own entry and then traps is keyed by its owner, since its value is gone.
13. **Unmetered dispatch keeps no record until a trap** (after review of the short check; supersedes 12). A dispatch
    of an unmetered VM pushes its record at its first handler trap; `snapshot` only saves the index of an outer
    dispatch of the same registry that calls a handler. `activeValue` reads the entry's live value, its value while
    the VM is unmetered and the registry's attention count (disabled modules plus its records that blocked a module)
    is 0, `null` otherwise, when the full check runs as before; a change of the count sets the live values, so
    disabling during a dispatch still skips the remaining handlers. Shares switch in that full check, so `enter` and
    `leave` are milestone 7's again. One `int` store per handler stays, `registry.calling = index`: the bridge, whose
    bytes do not change, passes `trapped` neither the entry nor its value, and an immortal handler leaves nothing on
    the pin stack, so without it a trap could not be attributed to its subscriber nor counted toward its module's
    allowance. The trap path finds the entry by that index in the array the dispatch loops over, kept with its version
    when a handler replaces it, the value of an entry removed meanwhile kept beside it. A throwable that crosses
    dispatches unseen and that a host catches inside an outer entry may leave a registry's index until the outermost
    entry ends; the next dispatch of it then saves that stale index and gives it back, which attributes nothing wrongly.
    Three `FaultIsolationTest` cases cover a handler that replaces the entries, one that cancels itself, and a nested
    raise of the same event; dropping the kept arrays, or the saved index, fails them.

### Step 10

1. **`AllocationBoundTest` is built here (step 7 amendment 1 closed), on shapes, not on the suite.** It runs eight
   adversarial shapes of script code (list growth, clear and refill, copies of a cleared list, map growth, strings,
   lambdas with captures, small collections, subscriptions) in a metered VM, warmed, and checks that each call
   allocates at most what it was charged plus 4,096 bytes; the meter counts no events per kind. Its first run found a
   missed allocation: a storage's objects (the storage, its `Columns` and its five arrays of columns) take about 192
   bytes plus 24 per column, not AL2's `64 + 24 × columns`; copies of a one-element list allocated 1.16 times their
   charge. A creation or a copy now also charges `Meter.STORAGE_OBJECT_BYTES`, 128 bytes; the VM size's model is
   unchanged. Skipping `FunctionSlot.newValueMetered`'s charge fails the lambdas shape.
2. **The benchmark record** is one run per mode, `-f 2 -wi 3 -i 5`, of the rows that run script code (no `java*`
   reference rows, no cold snippet rows), and of the same rows on step 2's `main` jars (milestone 7's code) in the same
   session, interleaved by group, since no complete record of milestone 7's figures exists. `LimitSweepTest` with
   `-Dlimits.sweep=full` was not run.
3. **Dead code:** `Meter.chargeWorkIfMetered` had no caller.
