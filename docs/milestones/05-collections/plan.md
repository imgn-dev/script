# Milestone 5: Collections and data layout — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"). It has 14 steps. Each step is delegated to one
implementation agent, which reads the sections of this plan before "Steps", its own step, and the amendments recorded
under its step's number (the orchestrator passes them in its brief); step 11 also reads every step's warm-up paths and
test lists, and step 14 the traceability table and every amendment. It works in the worktree
`.claude/worktrees/milestone-5` on the branch `milestone-5`, and ends with `./mvnw -B clean verify` and
`./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what now works (Conventional Commits,
subject only, no attribution lines). Steps run one at a time, in order; each builds on the commits before it.

**What every agent reads before its step:** `docs/PROJECT_BRIEF.md` ("How a run works", "Code readability",
"Testing"), the root `CLAUDE.md`, the sections of this plan before "Steps", the design sections its step lists, the
indexes `docs/design/README.md` and `docs/language/README.md`, the chapters its step lists, and
`script/src/test/scripts/README.md`. The chapters of `docs/design/` and `docs/language/` are drafts of record for M5:
where they disagree with `design.md`, `design.md` wins (steps 13 and 14 rewrite them).

A deviation from this plan found during implementation is recorded in a section "Amendments during implementation" at
the end of this file (the first amendment creates it), under the number of the step it concerns, never made silently.
A bug found in earlier code is first reproduced by a test.

## Conventions for every step

- **Git.** Work only in the worktree, on `milestone-5`. Never push, never touch `main`, never change the git identity
  (no `git config user.*`, no author or committer flags), never use `git stash`. One commit per step, made after the
  full build passes.
- **Tests first.** Write the tests of a behaviour (Java tests and script files) before the code that makes them pass;
  for a bug, first a test that reproduces it. Every new behaviour has a Java test or a script test.
- **Builds.** While working, the narrowest build that answers the question: `./mvnw -o -q -Pfast compile` for main
  code, `./mvnw -o -q -pl script test -Dtest=<classes>` for the tests touched (add `ScriptSuiteTest,FixtureClassesTest`
  for the script suite). Before the commit, once: `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc`.
  Report failures verbatim; never commit a red build.
- **No weakened checks.** No `@SuppressWarnings` in main code; in test code only `@SuppressWarnings("NullAway")` on a
  local variable or a method. No Checkstyle, Error Prone or NullAway exclusion, no skipped or loosened test, no test
  edited only to make it pass. **`VmInvariants` and the borrow checker (step 1) stay on for every file of the script
  suite from the step that adds them; a failure of either is a bug of the step, never a reason to exempt a file.** If
  a check seems wrong, stop and record the question as an amendment.
- **Readability** (brief, "Code readability"): descriptive names, no dense expressions or nested ternaries, small
  methods named for what they produce in script terms, named constants instead of magic numbers, comments that say
  why. Emitters comment the operand stack (`// Stack: storage, index.`) wherever it is not obvious. Comments and
  Javadoc describe the code as it is now, never its history; a step that changes behaviour sweeps the comments and
  docs that describe the old behaviour.
- **The parent's static analysis** (enforced by the build): NullAway (every package `@NullMarked`, nullable values
  `@Nullable` from JSpecify); Error Prone (`ReferenceEquality`: compare `Type` and records with `equals`;
  `ImmutableEnumChecker`; `ArrayRecordComponent`: no array components in records); Checkstyle (lines of at most 120
  columns, methods of at most 60 lines, cyclomatic complexity at most 12 where **each `case` counts**, so new cases of
  a sealed type are grouped under a sealed sub-interface with a method per group; at most 4 `return`s, 2 in a `void`
  method; at most 7 parameters; **no trailing comments**; no catching or throwing `Exception`, `RuntimeException`,
  `Throwable` or `Error`; `FinalClass`, `HideUtilityClassConstructor`, `DeclarationOrder`, `InnerTypeLast`,
  `VisibilityModifier`); Spotless (run `./mvnw -B spotless:apply` if formatting fails).
- **Doc comments** are `///` Markdown comments (JEP 467), reflowed to fill the 120 columns. Public API types and
  methods get Javadoc with `@since 0.1.0` and check their arguments first (`NullPointerException`,
  `IllegalArgumentException`, `IllegalStateException`), as M2 to M4 do.
- **Recursion.** Every stage that walks a tree recursively uses plain loops, not streams, in the recursion (see
  `Lowerer`'s class comment). Runtime code never recurses over data: it uses explicit work lists (design 2.3 R6, 5.3).
- **Exhaustive switches.** A new case of a sealed type (`Type`, `BoundExpression`, `BoundStatement`, `Expression`,
  `Statement`, `Pattern`, `TypeSyntax`, `LinkageRequest`, `Signature`, `ExpectedResult`) breaks every pattern switch
  over it at compile time; fix them all. Known sites: over the bound tree `BoundTreeWalker`, `ExpressionCompletion`,
  `Operands`, `ConstantFolder`, `MappedCalls`, `Purity`, `Lowerer`, `ScalarExpansion`, `Completion`, `Spiller`,
  `NeedyNodes`, the emitters (`ExpressionEmitter`, `StatementEmitter`, `ControlFlowEmitter`, `VariableEmitter`,
  `JavaEmitter`, `MatchEmitter`), `ModuleSizeCheck`, `CodeSizeEstimate` and the walker of `LoweringInvariantTest`;
  over `Type` `JvmTypes`, `Assignability`, `HostTypes`, `Signature`, `Cells`, `JavaTypes`, `OverloadResolver`,
  `Layouts`, `TypeContainment`; over syntax `Parser`, `ExpressionParser`, `PatternParser`, the binders and the test
  helper `SyntaxPrinter`. A node that lowering removes is rejected by the emitter with the existing `notLowered`.
- **Counting discipline** (design 2.3, 13).
  - Every runtime method and emitted sequence follows R8's order (allocate before changing, retain or copy before
    storing, publish before releasing, record a pin-stack entry before the increment it undoes, pop before undoing).
  - Every collection scalar a step makes flow is classified owned or borrowed and meets the coverage rule (2.3) by the
    row of 2.6 for its construct.
  - **Removals** (`removeAt`, `swapRemove`, `removeLast`, map `remove`): generated code reads the removed element's
    scalars into uncounted hidden locals, then calls the runtime method, whose pinned, lent and bounds checks come
    before any change, and only after it returns moves the collection scalars into counted pool slots (refinement 13).
    A removal that traps thus leaves the storage holding its entries with their counts, and the cleanup handler
    releases nothing it did not own.
  - Nothing is placed between a call and the reads of its return registers: no release, protection, unwinding or
    borrow-check call (`BorrowChecks.check` or `held` at an argument's last use comes after the call's register reads)
    (design 16, M4 7.4); `RegisterDiscipline` checks it, with the borrow checker on.
- **Diagnostics.** A new code gets its `DiagnosticCode` constant (the name and template of the table below), an entry
  `### Exxxx` in `docs/DIAGNOSTICS.md` (message, explanation, a short example) and at least one script test, all in
  the commit that adds it (`ScriptSuiteCoverageTest`). A changed message updates its entry and every script that pins
  it in the same commit. Templates are formatted with `Locale.ROOT`.
- **Trap kinds.** A new `TrapKind` is added only in the step where a script reaches it, with a script file that
  expects it (`ScriptSuiteCoverageTest.everyKindOfTrapHasAScriptTest`); see "Trap kinds" below.
- **Support members.** A runtime method that generated code calls lives in a public final class of
  `be.imgn.script.internal.runtime.support` (no static initialiser, no lambdas, no string `+`, no `invokedynamic`:
  `RuntimeWarmUpTest` checks), is a `CompilerRuntime.RuntimeMember` listed in `MEMBERS`, its class an operand class
  (`CompilerRuntimeTest`, and `StackMapHierarchy` then resolves it), and is called **directly by `RuntimeWarmUp`** on
  every path (normal and each branch) in the same commit. The names are design 8.2's; a renamed or added member
  is recorded as an amendment (or a refinement below), since design 8.2 and
  `docs/design/05-04-compiler-runtime-allowlist.md` follow it. No test class may live in the `support` package.
  Runtime methods that generated code calls are static or final and small, except the allocating ones and a release
  reaching 0 holders, which are out of line (design 8.1).
- **Sandbox.** Every generated class of the suite is verified (`ClassFile.verify`), audited (`SandboxAudit`) and
  checked by `RegisterDiscipline` by the runner; a step adds adversarial `SandboxAuditTest` cases for each kind of
  reference it admits.
- **Warm-up.** A step that adds a generated-code path adds it to `RuntimeWarmUp`'s module text and to
  `ClassInitialisationProbe` (run deep in its recursion), each marked with a comment `// warm-up: <path>`, and adds the
  path's name to a list `MILESTONE_5_PATHS` in `WarmUpCoverageTest` (created by step 1), which checks the markers.
  The paths of each step are named in it. `WarmUpCoverageTest` must stay green: a failure means a missing path.
- **Code size.** A step that adds a lowered node or a generated method gives it a weight in `ModuleSizeCheck` and
  `CodeSizeEstimate` (design 5.4) and checks the weight against real classes in `ModuleSizeCheckTest`. The weights
  include the borrow checker's calls when the compilation's setting turns it on, so a checked class never exceeds
  what its estimate admitted; `ModuleSizeCheckTest` checks the weights in both settings, and `CompilerLimitsTest`
  runs with the checker off (the production limits).
- **Concurrency of tests.** Test classes run concurrently; a test class must not depend on state another changes. The
  runtime's test hooks (`RuntimeHooks`, step 1) are a registry keyed by thread: a hook acts only on the thread that
  installed it, and two classes installing hooks at once never see each other's (refinement 5). No test relies on
  `@ResourceLock` for them.
- **Script tests:** one behaviour per file, a lower-camel-case name that is a valid module name, at least one
  expectation, under the directories of design 12.2 (`collections/...`, `java/hostarrays/`, `traps/`). A test of a
  valid program runs and prints. A new directive or fixture is documented in the suite README (fixture classes, records
  and host functions get a table row: `ScriptSuiteCoverageTest` checks) and tested in `TestScriptParserTest`.
- **Documents.** Each step updates `docs/DIAGNOSTICS.md` and the suite README for what it adds. The chapters of
  `docs/language/` and `docs/design/` are rewritten in steps 13 and 14, except `docs/design/05-17-host-arrays.md`,
  written with its feature in step 10. Code comments and Javadoc are kept accurate in every step.

## Order of the steps

The order puts the risk first and keeps value semantics sound at the end of every step:

1. **Counting, part 1** (step 1): the storages, the pin stack, the recount and both checkers, before any rule.
2. **Types and the audit** (step 2): `Array` and `List` as types, with no way to make a value, so nothing needs
   counting; the audit's provenance analysis, so that generated code may index columns.
3. **Counting, part 2** (steps 3 and 4): collection values with the counted-slot pool and the cleanup handler (3), then
   collections inside structs, variants, `Option` and `Result` (4): ownership and stores for every construct but
   collection loops. No loop iterates a collection and nothing pins or lends, so copy-on-write alone keeps values
   independent.
4. **Counting, part 3** (steps 5 and 6): loops without `var` and their protections (5), then `for var`, pins, loans,
   live loops and replacement checks (6).
5. Then features on that base: the other list members (7), maps (8), equality and text forms (9), host arrays (10);
   then the allocation tests, coverage audit and example (11), the benchmarks (12) and the documents (13, 14).

A construct whose rules come in a later step is rejected until then by a diagnostic (E0101, E0102, E0202, E0205,
E0228, E0230, E0237, E0251), never compiled half-way; "Interim rules" lists each with the files that pin it.

## Diagnostic codes

New codes, each with its constant, template and step:

- **E0116** `LITERAL_FORMS_MIXED`, step 8: `a literal cannot mix list elements and map entries`.
- **E0283** `INVALID_MAP_KEY`, step 8: `'%s' cannot be a map key: keys are i32, f32, bool, string, string?, and
  structs and sum types made only of those`.
- **E0284** `CHANGE_NEEDS_PLACE`, steps 3 and 6: `%s, so it needs a variable or field that can be assigned`, with
  `'add' changes its collection` (the method's name; step 3) or `'for var' changes the elements it iterates` (step 6).
- **E0285** `CHANGED_DURING_FOR_VAR`, steps 6 and 8: `cannot %s '%s' while a 'for var' loop iterates it`, with `change
  the length of` or `assign`.
- **E0286** `HOST_ARRAY_ASSIGNED`, step 10: `'%s' is a host array: its elements can be changed, but not the array
  itself`.
- **E0287** `WRONG_LOOP_VARIABLES`, steps 5, 6 and 8: `%s`, one of `a range has one loop variable` (step 5), `'var'
  applies to the element: write 'for i, var e in c'`, `a range's variable cannot be 'var'` (step 6), `a map is iterated
  with two variables: 'for key, value in map'` (step 8).
- **E0288** `NOT_INDEXABLE`, step 3: `cannot index a value of type '%s'`.
- **E0289** `ALIAS_WRITTEN_AFTER_READ`, steps 6 and 8: `'%s' is written in an operand after '%s', which its loop
  iterates, was read: compute that operand in a 'let' first`.
- **W0007** `SNAPSHOT_LOOP_CHANGED`, steps 5 and 8: `the loop iterates the value '%s' had when it began, and its body
  changes '%s': write 'for var' to change elements in place`.

Changed codes, each in the step named, with the scripts that pin it:

- **E0107** (step 3): message unchanged (`only a variable can be assigned`); its rule and its entry say that a place
  is a name, a field of a place or an element `c[i]` of a place, so `make()[0] = 5`, `make()[0] += 1` and
  `make()[0].x = 1` are E0107, while a changing method on a value that is not a place is E0284 (refinement 10).
- **E0216** (steps 3, 6): template `cannot %s '%s' because %s`; `assign to` keeps every existing message, `change`
  serves changing methods, element places (`cannot change 'items' because it is a 'let' variable`) and, in step 6,
  `for var` over a `let` local or a parameter.
- **E0226** (steps 3, 7): a non-empty collection literal (or `filled`) appends `: collection literals with elements are
  not constant` to the message.
- **E0228** (step 5): its description in `docs/DIAGNOSTICS.md` covers ranges and collections; the message is unchanged.
- **E0237** (steps 2, 8): no longer for `Array` and `List` (step 2), then `Map` (step 8).
- **E0251** (steps 3, 4): the interim reason `it holds a collection` exists in step 3 only (see "Interim rules").
- **E0257**, **E0259** (step 2): no cycle through a collection; a collection counts one nesting level, and a type met
  again through one is not counted again.
- **E0262** (steps 3, 7): literals, then `filled`, without an expected type.
- **E0277** (steps 2, 8): `'List' takes one type argument, found 0`; `'Map' takes two type arguments, found 1`.
- **E0279** (step 3): collections, and compound values holding them.
- **E0280** (step 2): template `'()' can only be a type argument of 'Option' or 'Result'`.

Reused: E0111 (`[` in a pattern), E0202 (`==` on collections without element `==`), E0204, E0205 and E0232 (no text
form), E0210 (element, key and index types, invariance, patterns on collections), E0230 (unknown members,
`removeWhere` and `sort` included).

## Trap kinds

- `INDEX_OUT_OF_BOUNDS` (extended), step 3: `c[i]` outside `0..length`; `insert`, `removeAt`, `swapRemove` in step 7.
- `COLLECTION_MODIFIED_DURING_ITERATION` and `COLLECTION_BORROWED` (new), step 6: a length change or replacement of a
  pinned collection; a change of a lent collection, or a `for var` over it.
- `INVALID_ARGUMENT` (extended) and `COLLECTION_TOO_LARGE` (new), step 7: `filled` with a negative length;
  `List.filled(2147483640, 0)` (and maps beyond 2^29 entries in step 8, tested from Java).
- `KEY_NOT_FOUND` (new), step 8: `m[k]` read, or updated with `op=` or through a field.
- `CALL_DEPTH_EXCEEDED` (extended), step 9: `==` or the text form of data nested deeper than the call depth.

Runtime checks that raise a kind are written in the step that adds the kind: step 1's storages have the `pins` and
`lends` counters but no check on them, step 6 adds every such check, step 7 the maximum length.

## Interim rules

Rules whose meaning changes from step to step. The files named assert the rule in force; the step that ends a rule
changes or deletes them.

- **Counts after a trap.** Steps 1–2: every throwable leaving a host entry marks the VM's counts dirty (there are no
  cleanup handlers yet, and no script can make a collection), and the next outermost host entry recounts; asserted by
  `CountErrorTest.everyThrowableMarksTheCountsDirty` and `PinStackTest.hostEntryUnwindsAndMarksDirtyOnTrap`. From
  step 3: only a throwable that is not a `ScriptTrap`, and the `call depth exceeded` trap made from a
  `StackOverflowError`, marks them dirty (design 8.6). Step 3 replaces both tests with
  `CountErrorTest.ordinaryTrapLeavesTheCountsClean` and `PinStackTest.hostEntryUnwindsWithoutMarkingDirty`, and the
  runner fails a file whose ordinary `ScriptTrap` left the counts dirty.
- **`Map`.** Steps 1–7: E0237, as today (`collections/types/mapNotYetSupported`, added in step 2, deleted in step 8).
- **Map literals.** Steps 3–7: `[k: v]` is E0102 at the `:` (the list literal's missing `,` or `]`), and `[:]` is
  E0101 (`expected an expression, found ':'`) (`collections/literals/mapLiteralNotYet` and `emptyMapLiteralNotYet`,
  added in step 3, deleted in step 8).
- **Compound values holding collections.** Step 3 only: constructing a struct, a variant, `Some`, `Ok` or `Err` whose
  layout holds a collection scalar is E0251 with the reason `it holds a collection` (`'Bag' cannot be constructed: it
  holds a collection`), and `get` and `removeLast` on element types that hold collection scalars are E0230
  (`collections/values/structWithListNotYet`, `someOfListNotYet`, `collections/lists/getOfNestedListNotYet`, added in
  step 3, deleted in step 4). So every compound value holding a collection is still a `null` slot in step 3, as in
  step 2.
- **Loops over collections.** Steps 2–4: E0228 with M1's message (`collections/iteration/notYetIterable`, added in
  step 2, deleted in step 5). Steps 1–5: `for var` is E0102 (`loops/forVarNotYetSupported`, renamed in step 6).
- **Members.** Steps 3–6: `length`, `[]`, `get`, `add` and `removeLast` only; the others are E0230
  (`collections/lists/removeAtNotYet`, added in step 3, deleted in step 7). Steps 2–6: `Array.filled` and
  `List.filled` are rejected by the binder's diagnostic for a member named through a type
  (`collections/lists/filledNotYet`, added in step 2 with the code the binder gives then, updated by a step that
  changes it, deleted in step 7).
- **`==`, `!=` and text forms.** Steps 2–8: E0202 for `==` and `!=` on collections and on structs, sum types,
  `Option`s and `Result`s holding them, E0205 for `print`, E0232 for `string(...)` and interpolation (amendment 7)
  (`collections/equality/notYetComparable`, `collections/text/notYetPrintable`, added in step 2 on parameters in
  function bodies that never run, one case per kind of holder, deleted in step 9).
- **Replacement checks.** Steps 3–5 emit none: nothing can be pinned or lent before step 6.

## Where the plan refines the design

Each refinement is decided in the step named; steps 13 and 14 carry them into the chapters.

1. **The three counting parts** of design 13 are steps 1, 3–4 and 5–6, with step 2 (types and audit) between the first
   two. Design 13 puts "exits" and cleanup handlers in the third: releases at `return`, `break` and `continue` out of
   blocks, functions and M1 loops, the counted-slot pool and the cleanup handler come in step 3, since counts cannot be
   exact without them, and no step then leaves "every trap marks counts dirty" in force once counting rules exist;
   step 5 adds the pin-stack exits of collection loops.
2. **Pins, loans and replacement checks** all come in step 6 (`PinStack.pin`, the loan branch of `protect`,
   `requireReplaceable`, the `lends` test of `isShared` and `detach`, the `pins`/`lends` checks of every
   length-changing method), with their two trap kinds, R1's **copy on a retain of a pinned storage** and R6's **copy
   of pinned entries**. Until then `retain` only counts.
3. **Interim dirty counts** (steps 1–2): see "Interim rules". Step 3's cleanup handlers end it.
4. **`VmInvariants` on dirty counts.** After a host call that leaves the counts dirty (a JVM `Error`, `call depth
   exceeded`, and in steps 1–2 any trap), `VmInvariants` checks that no mortal storage's `holders` is below its
   recount (never too low), with `pins`, `lends`, the empty pin stack, empty storages and acyclicity exact; the next
   host entry recounts, after which the exact check applies. Design 13's exact check cannot hold between an `Error`
   and the recount.
5. **Test hooks** (design 13: copy counts, injected errors) are one main-code class, `support.RuntimeHooks`, not on
   the allowlist: a static field that is `null` in production (one null test at each hook point, no static
   initialiser) and otherwise holds a registry keyed by thread, whose installation and removal are synchronised; a
   hook point looks up the current thread's hooks only, so concurrent test classes that install hooks
   (`CountErrorTest`, `CopyCountTest`, `ColumnStorageTest`, `MapStorageTest`) never affect each other. The registry
   also holds the test-only maximum length (step 7) and map size (step 8).
6. **The borrow checker.** The switch is `ApiAccess.Factory.enableBorrowChecks(Engine.Builder)`, kept in
   `EngineState` and passed to every compilation of the engine (modules, snippets, background compilation) as a
   `CompilerSettings` record.
   - *Owned values too* (beyond design 13): at each owned value's last use, checked code asserts that its storage is
     still held (`holders > 0` or immortal; no version), through the added member `BorrowChecks.held(storage, useLine)`.
   - *Exemption*, narrower than design 13's: only (a) a `for var` loop's own path references (the resolved storages,
     hoisted columns and pin entries), which alias writes change by design, and (b) the iteration reads of a loop
     without `var` that the run-time identity test found **live**, for which that branch records a sentinel version
     that its checks accept, so a non-live loop nested in a `for var` stays checked. Every operand read from a pinned
     storage (call arguments, `==`, interpolation, index receivers) is checked, so an alias write that E0289 failed to
     reject is caught as a version change. Alias writes advance versions; host writes to host arrays advance none.
   - *A test-only switch* `CompilerSettings.aliasWriteCheck` (on by default; off only through
     `ApiAccess.Factory.disableAliasWriteCheck`, never in `TestEngines`) lets `BorrowChecksTest` compile an
     E0289-violating sequence and see the checker throw.
7. **`OwnershipTest`'s running checks** (design 13, "after each statement") are made at host-call granularity
   (`VmInvariants` exact after each snippet section or exported-function call), plus **mid-call checks**: the fixture
   host function `invariants.check()`, called between statements by `OwnershipTest`'s programs and the
   `collections/values/` scripts, runs `VmInvariants` in a mid-call mode (each mortal storage's `holders` at least its
   recount from the roots, `pins` and `lends` equal to what the pin stack holds, no storage reaching itself). Counted
   locals are invisible to a recount from the roots, and no collection can cross to Java to be inspected mid-call; the
   borrow checker's owned and borrowed checks cover the points between.
8. **Members by step:** `length`, `[]`, `get`, `add`, `removeLast` in step 3 (`get` and `removeLast` on element types
   without collection scalars), on every element type in step 4; `filled`, `toList`, `toArray`, `insert`, `removeAt`,
   `swapRemove`, `clear` in step 7; the map members in step 8.
9. **`MapStorage`** is written in step 8 with maps, on step 1's counting code, rather than in step 1. Step 1 writes
   the release, detach, copy and recount walks, and `ColumnLayout`'s collection flags, over entries that dispatch on
   the storage class, so that step 8 adds the map branch and nothing is rewritten.
10. **Message wordings** the design leaves open: E0216's template, E0226's suffix, E0107's rule for element places
    (`make()[0] = 5` is E0107; E0284 is for changing methods and `for var`), E0251's interim reason (lists above).
11. **Warm-up markers** are written in each step, not at the end as in M4.
12. **Host-entry nesting.** Recounting "at the outermost entry" needs a nesting depth that every host entry
    increments and decrements (through its `tryFinally`), plus a dirty test: the normal path is not unchanged, as
    design 8.6 says, but costs that counter. Step 12 measures it against the earlier recorded numbers.
13. **Order of removals** (design 4.3 leaves it open): see "Counting discipline". Values never pass through runtime
    code, and a removal's checks must precede the moment its scalars become counted locals.

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. "Internal"
packages are under `be.imgn.script.internal`; `support` is `internal.runtime.support`. Sizes count changed lines,
tests included.

### Step 1 — Storages, counts, the pin stack and the checkers (counting, part 1; about 3,200 lines)

**Goal.** The runtime of array and list storage with exact holder counts, immortal storages, copy and release, the
pin stack with counting protections, the recount, and the two test-only checkers wired into the script suite: all
before any counting rule. No language change; scripts cannot make a collection yet.

**For scripts and hosts.** Nothing visible. Every file of the suite now runs under `VmInvariants` and with the borrow
checker compiled in (both vacuous until step 3).

**Design:** 2.2, 2.3 (R1's retain, counting only; R2's order, R3's counting `protect`, R6, R7, R8, the invariant,
dirty counts and the recount), 2.4 (`detach`), 3.2 (`depth`, `protect` counting only, `unwindTo`, host entries), 4.1,
4.2 (`ColumnShape`, `ColumnStorage`), 4.3 (growth, `reserveSlot`/`appendSlot`/`insertSlot`, removals, `clear`; no
maximum yet), 8.1, 8.2 (the `ColumnStorage`, `PinStack` and `BorrowChecks` rows that exist in this step), 8.4 (pin
stack, collection shape, empty collection), 8.6 (with interim rule "Counts after a trap", steps 1–2), 13
(`VmInvariants`, borrow checker, `ColumnStorageTest`, `PinStackTest`, `CountErrorTest`). **Read:**
`docs/design/04-data-layout.md` (4.2, 4.3 drafts), `05-02-generated-code-and-vm-state.md`,
`05-04-compiler-runtime-allowlist.md`, `05-06-traps.md`, `06-testing.md`.

**Classes.**

- `internal.layout`: `ColumnKind { TAG, BOOL, INT, FLOAT, REFERENCE }` and `ColumnLayout`, built from the element
  type and its `Layouts` (amendment 2): per scalar its column kind (4.1: a tag `TAG`, a `bool` field `BOOL`, an
  `int` pool slot `INT`), its number within its kind, which reference columns hold collections and of which storage
  class (`ColumnStorage` only until step 8; none can before step 2), and `descriptor()`, the shape descriptor string
  of 8.4 (kinds, collection flags, logical layout from `LayoutDescription`), deterministic, in the format of
  amendment 5.
- `support.ColumnShape` (immutable; built from a descriptor at installation), `support.ColumnStorage` (fields of 4.2:
  `length`, `capacity`, `holders`, `pins`, `lends`, `immortal`, `version`, `next` (declared `Object`, so that one
  work list chains both storage classes), one column array per kind; `create`, `length`, the five column accessors,
  `checkIndex` (existing `index out of bounds` trap), `checkInsertIndex`, `isShared` (`holders > 1` for now),
  `detach`, `reserveSlot`, `appendSlot`, `insertSlot`, `removeAt`, `swapRemove`, `removeLast`, `clear`, static
  `retain` (counting only: refinement 2) and `release`; neutral values in every vacated entry).
- The walks over collection entries (a release reaching 0 holders with the `next` work list, the retains of
  `detach`'s copy, the recount) take each entry through one dispatch on its storage class per walk, with the
  `ColumnStorage` branch only (refinement 9).
- `support.PinStack` (`depth`, `protect(ColumnStorage)` counting only, `unwindTo`; arrays doubled on first reaching a
  depth), `support.BorrowChecks` (`read` returns the storage's version; `check(storage, version, readLine, useLine)`
  throws an `AssertionError` naming both lines unless the storage is still held (`holders > 0` or immortal) at that
  version; `held(storage, useLine)` the same without a version (refinement 6); `changed` advances the version), and
  `support.RuntimeHooks` (refinement 5).
- `internal.runtime.VmCounts`: a pure counting entry point over an explicit root set (the references found per
  storage, writing nothing), which `recount` applies to a VM's roots (installed units' `ReferenceCell`s holding
  storages): explicit work list, immortal storages left as they are, entries beyond each length neutralised.
- `VmRuntime`: one `PinStack` per VM; a dirty flag; the host-entry nesting depth, so that the outermost entry
  recounts when dirty (refinement 12); resolution of the new requests. `internal.compiler.LinkageRequest` gains
  `PinStack()`, `CollectionShape(String descriptor)` and `EmptyCollection(String descriptor)`; `VmRuntime`'s linkage
  resolution builds each installation's shapes and immortal empty storages (one per descriptor per installed unit;
  amendment 3); `codegen.RuntimeReferences` gains their constant loads.
- `HostEntry.wrap` gains the pin stack (8.6): records the depth on entry (`foldArguments` reading `depth()`), unwinds
  to it in the existing throwable handler, marks the counts dirty (interim: for every throwable), and recounts at the
  outermost entry when dirty. Every caller passes its VM's `HostEntryState` (amendment 1).
- `CompilerRuntime`: the members above (not `RuntimeHooks`, `VmCounts`), operand classes; `RuntimeWarmUp` calls each
  directly on every path. Warm-up path `recount`: the warm-up's existing trapping paths now mark the counts dirty, so
  a call after one of them runs the recount; it is marked as such and `MILESTONE_5_PATHS` is created with it.
- Borrow-check switch (refinement 6): `ApiAccess.Factory.enableBorrowChecks` and `disableAliasWriteCheck`,
  `ApiFactory`, `EngineState`, `Compiler.compile`/`compileSnippet` (amendment 4) and `SnippetCompiler` take a
  `CompilerSettings` record; `Lowerer` receives it (it emits nothing until step 3).
- Tests: `testsuite.TestEngines` turns the borrow checker on for every engine it builds; `StandardTestHost` calls
  `VmInvariants.check(vm)` after every host call of a file (module load, snippet section, traps included) and fails
  the file with the storage's path from its root.

**Tests.**

- `internal.runtime.ColumnStorageTest` (new; extended in steps 6 to 8): `create` per column kind; growth to 8 then
  doubling; reservation then publication (`reserveSlot`, column writes, `appendSlot`; `insertSlot` shifting);
  `removeAt`, `swapRemove`, `removeLast` and `clear` shifting and writing neutral values per kind, never shrinking;
  `detach` keeping the capacity and retaining collection entries, the original released after the copy is published;
  `retain`/`release` counts; immortal storages (the empty storage, and one saturated by retains: more releases than
  retains leave both immortal); a release reaching 0 releasing nested collections iteratively along a chain of a
  million levels.
- `internal.runtime.PinStackTest` (new; extended in steps 3 and 6): depth, counting protections, `unwindTo` popping
  then undoing, a protection that was the last holder releasing the contents, idempotent exits, growth; nested host
  entries undoing only their own entries; `hostEntryUnwindsAndMarksDirtyOnTrap` (interim).
- `internal.runtime.VmCountsTest` (new): on hand-built root sets, shared storages, deep chains, immortal storages
  untouched, unpublished entries neutralised; the pure count writes nothing.
- `internal.runtime.CountErrorTest` (new; extended in steps 3 to 8): an `Error` injected through `RuntimeHooks` at
  each call and allocation of `detach`, growth, `retain`, `release`, `protect` and `unwindTo` leaves storages
  consistent and counts never too low; `everyThrowableMarksTheCountsDirty` (interim): a host entry marks the counts
  dirty and the next one recounts.
- `internal.runtime.BorrowChecksTest` (new; extended in steps 6 and 8): held, released and changed storages; `held` on a
  released storage; the error names both lines.
- `internal.runtime.VmInvariants` (test code, public final) and `VmInvariantsTest`: design 13's checks with refinement
  4 and the mid-call mode of refinement 7, comparing against `VmCounts`' pure count, on hand-built states (a wrong
  count named by its path, a storage reaching itself, a non-empty pin stack, a dirty state never too low passing,
  then exact after a recount; mid-call: counts above the recount passing, below failing, `pins` and `lends` against
  the pin stack).
- `RuntimeHooksTest` (new): two threads installing different hooks at once each see only their own; a thread without
  hooks sees none.
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `ReturnRegistersTest` (host entries still clear registers),
  `VmRuntimeTest` (the new requests resolve per VM; empty storages are immortal, one per descriptor per
  installation), `SandboxAuditTest` (a generated class calling `RuntimeHooks` or `VmCounts` is rejected),
  `layout.LayoutTest` (`ColumnLayout` kinds, numbers and descriptors for M4's struct, sum-type and vector layouts).

**Documents.** The suite README gains a paragraph: every file runs under `VmInvariants` and the borrow checker, and a
failure of either is a bug of the implementation, never of the file.

**Done when** the whole suite runs under `VmInvariants` and the borrow-check switch, and every runtime method
generated code will call in steps 3 to 5 exists, is listed and warmed up.

### Step 2 — Collection types and the column audit (about 1,900 lines)

**Goal.** `Array<T>` and `List<T>` become types with every type rule of design 1.1 (maps excepted), their layouts
(one reference scalar), their patterns (1.7), and the exported-function rule of 9; and the sandbox audit gains its
provenance analysis (8.3), so that generated code may index storage columns. No expression makes a collection yet, so
nothing needs counting: a value of these types can only be `null` inside an unused sum-type slot.

**For scripts and hosts.** Types in declarations (`fn f(xs: List<Enemy>)`, `struct Node { value: i32, children:
List<Node> }`, `Option<Array<i32>>`), with their diagnostics; hosts get `IllegalArgumentException` from `vm.function`
and `vm.call` for an exported function whose signature holds a collection.

**Design:** 1.1 (without `Map`), 1.7, 2.2 (layout row), 8.3, 9 (host calls), 12.3 (`names/laterTypeName`). **Read:**
`docs/language/03-lexical-structure.md` (3.2), `04-types.md`, `05-declarations.md` (5.4), `08-pattern-matching.md`
(8.2, 8.3); `docs/design/03-03-binder-and-checker.md`, `03-07-pattern-analysis.md`,
`05-04-compiler-runtime-allowlist.md`, `05-05-calls.md`.

**Classes.**

- `internal.semantics`: `Type` gains a sealed `CollectionType` with `ArrayType(Type elementType)` and
  `ListType(Type elementType)` (`displayName` `List<Enemy>`); `PredeclaredNames` makes `Array` and `List` available;
  `TypeResolver` resolves them (E0277, E0280 for `List<()>`, element types of 1.1); `Assignability` keeps type
  arguments invariant (E0210); `TypeContainment` lets a cycle pass through a collection (no E0257) and counts a
  collection as one nesting level, a type met again through one not counted again (E0259): a type of the holder's
  strongly connected component (`TypeComponents`) counts no level inside a collection (amendment 6).
- `internal.layout.Layouts`: a collection type is one `REFERENCE` scalar whose JVM class is `ColumnStorage`, in the
  reference pool of that class in sum types (M4 7.1), whose slot type is the first collection type met (amendment 8);
  `ColumnLayout` flags collection columns by their scalar's JVM class. `codegen.JvmTypes` maps the types to
  `ColumnStorage`, and a module variable's collection scalar lives in a `ReferenceCell` (amendment 9).
- `internal.patterns`: a collection column has no constructors (as an `f32` column without literals); only a name and
  `_` cover it; any other pattern on it is E0210 and `[` is E0111 (`PatternParser`, `PatternBinder`).
- `internal.runtime.HostCalls` (and `vm.function`/`vm.call`): refuse signatures holding a collection, directly or in a
  struct, naming the function and the type, as for sum types.
- `internal.runtime.SandboxAudit`: the forward, flow-sensitive provenance analysis of 8.3 over each method's control
  flow, for the operand stack and the locals, on {column, text array, other} (`internal.runtime.ArrayProvenance`;
  step 8 adds the read-only column with its sources `removedColumn`, `hashColumn` and `indexColumn`: amendment 10);
  array instructions admitted only as 8.3 says. The existing interpolation `String[]` passes as a text array.

**Tests.**

- `CheckerTest` and `semantics.AssignabilityTest`: resolution, display names, invariance, E0257/E0259 changes;
  `LayoutTest`: a collection field, a variant holding a collection (pool slot), nested collections; `UsefulnessTest`:
  collection columns covered by a name.
- `SandboxAuditTest`: hand-built classes (Class-File API) whose column loads and stores pass, and each rejected case of
  8.3: an array instruction on a declared method's array result, on a parameter, on a local also stored from
  elsewhere, an `aastore` into an opaque `Object[]`, `arraylength`, `newarray`, a `char[]` load; every existing suite
  class still passes.
- `HostCallsTest`: the refusal for a parameter, a result and a struct holding a list.
- Scripts `collections/types/`: `listOfUnitType` (E0280), `listWithoutArgument`, `arrayWithTwoArguments` (E0277),
  `recursionThroughList` (declared and printing `ok`), `optionOfSelfStillContainsItself` (E0257), `nestingThroughList`
  (E0259 counting), `listInvariance` (E0210 in a function body that never runs), `patternOnList` (E0210),
  `listPatternNotSupported` (E0111), `listInSumType` and `noneOfOptionList` (declared, run, print), `mapNotYetSupported`
  (E0237, interim); `collections/iteration/notYetIterable` (E0228 on a `List` parameter, interim);
  `collections/equality/notYetComparable` and `collections/text/notYetPrintable` (interim, on parameters: a list, a
  struct, a sum type, an `Option` and a `Result` holding one); `collections/lists/filledNotYet` (interim);
  `names/laterTypeName` (E0277 per 12.3).

**Diagnostics:** E0277, E0280, E0237, E0257, E0259 changed (tables above). **Documents.** `docs/DIAGNOSTICS.md` for
those; the suite README's layout paragraph names `collections/`.

**Done when** collection types are complete except maps, no value of one can be made, and the audit admits column
accesses only by provenance.

### Step 3 — Collection values and cleanup handlers (counting, part 2a; about 3,300 lines)

**Goal.** Scripts make arrays and lists, read and write their elements, and store them anywhere a collection value
goes, with exact holder counts and copy-on-write: the ownership classification of design 2.3 and its rules for every
row of 2.6 that a value whose type *is* a collection reaches, loops excepted. The method-wide pool of counted slots
and the cleanup handler come here, so a trap leaves counts exact from the first counting rule on. Compound values
holding collections stay unconstructible (interim E0251).

**For scripts and hosts.** List literals (`[1, 2]`, `[]`, an `Array` through its expected type); `length`, `c[i]`,
`c[i] = v`, `c[i] op= v`, `c[i].f = v` at any depth, `list.add(v)`, and `c.get(i)` and `list.removeLast()` on element
types without collection scalars; collections in locals, parameters, returns, module variables, nested collections,
scrutinees bound by name, snippets (not as their value); every element type of 1.1 stored as columns (structs
flattened, sum types as tag and pools, zero-scalar types without columns). Iteration over a collection stays E0228.

**Design:** 1.1, 1.2 (list literals, `[]`, expected types, constants), 1.3 (the members above), 1.4, 1.7 (bindings
by name), 2.1, 2.2, 2.3 (R1 to R5 for unpinned storages; traps and errors), 2.4 (place resolution), 2.5, 2.6
(declarations, changes of places, reads, calls, literals, block, `if` and `match` values, scrutinees bound by name,
`return`/`break`/`continue`, return registers, module variables, constants, expression statements, snippets, host
entries), 3.3 (the cases below), 4.1, 4.3 (`add`'s publication order, `removeLast`), 5.1, 5.4 (rules 1, 2, 3 without
the replacement check, 4, 6, 7), 8.2 (members used), 8.6, 8.7 (paths below), 9, 10, 12.2, 12.3
(`java/sandbox/arrayIndexing`), 13 (`OwnershipTest`, `CopyCountTest`, `CleanupHandlerTest`, `CountErrorTest`,
borrow-checker emission, `CollectionBytecodeTest` column reads). **Read:** `docs/language/05-declarations.md` (5.1,
5.6), `06-expressions.md` (6.1, 6.7), `07-statements.md`, `09-collections.md` (draft),
`11-scopes-snippets-and-modules.md` (11.2); `docs/design/03-01-pipeline-lexer-and-parser.md`,
`03-03-binder-and-checker.md`, `03-04-lowering.md`, `03-05-emitter.md`, `04-data-layout.md`, `05-05-calls.md`,
`05-06-traps.md`.

**Classes.** Amendments 11 to 21 record where the code departs from this list and from the tests below.

- `internal.syntax`: `Expression.ListLiteral` and `Expression.IndexExpression` (postfix `[` at precedence 13 in
  `ExpressionParser`; a literal is a primary expression, usable in a head without parentheses); `SyntaxPrinter`.
- `internal.semantics`: a `CollectionBinder` for literals (expected types and the first-element inference of 1.2,
  E0262 on the literal), indexing (E0288, `i32` indices), and members (`MemberResolver` routes collection receivers to
  it; E0230 for the others, and for `get` and `removeLast` on element types holding collection scalars, interim); new
  bound nodes in a sealed group `BoundExpression.CollectionExpression` (literal, empty literal, element read, member
  call); places generalise `FieldPlace`'s path to field and element steps (`PlaceStep`), with `AssignmentBinder` and
  `StatementBinder` binding element places, `op=` and changing methods (E0107, E0216 with its new template, E0284);
  `ConstantBinder`/`ConstantFolder` accept `[]` as a constant and field default (E0226 suffix for non-empty
  literals); `SnippetBinder` reports E0279 for collections and compound values holding them; the construction binders
  report E0251 (`it holds a collection`, interim); expected types flow into elements, `add`'s argument and
  `c[i] = v`.
- `internal.lowering`: the ownership pass inside the one lowering walk (5.4): an `Ownership` classifier (owned or
  borrowed per collection scalar, 2.3), `LastMentions` (R5's release points), `Protections` (R3's decisions, the
  `var`-local change set shared with W0007 in step 5), place resolution per 1.4's order and 2.4; `Purity` treats element
  reads as impure (rule 1); `ResultLocals`, `MatchLowering` (scrutinee protection ending at the arm's choice, bindings
  by name counted), `RegisterTransfers` (register reads moved into counted hidden locals) and `StatementScopes` follow
  2.6; `return`, `break` and `continue` release what they leave (refinement 1); new lowered nodes `ColumnRead`,
  `ColumnWrite`, `PlaceResolution` and `Ownership`; with the borrow-check setting, `BorrowChecks.read` at each borrowed
  read and `check` at its last use, `held` at each owned value's last use, `changed` after each in-place change.
- `internal.codegen`: a `CollectionEmitter` (column fetch and `checkIndex` of 5.1, `emitTagRead`, `checkcast` on
  reference columns only, place resolution with detach published before the release, `add` as reserve, column
  writes, `appendSlot`); an `OwnershipEmitter` (retain, move setting the source to `null`, `release` storing its `null`
  result, `protect`, `depth`, `unwindTo`); `LocalSlots` gains the method-wide pool of counted reference slots (rule 6);
  a `CleanupHandlerEmitter` (prologue setting the pool to `null`, one `java/lang/Exception` entry last in the table,
  its range excluding the handler, releasing each slot and rethrowing), used by `FunctionEmitter`, the module
  initialiser and `SnippetClassEmitter`; `VariableEmitter` cells per collection scalar (`ReferenceCell`);
  `ModuleSizeCheck`/`CodeSizeEstimate` weights, the pool's slots counted in a method's locals (5.4 rule 6).
- Runtime: `HostEntry` marks the counts dirty per 8.6 only (the interim ends); the warm-up path `recount` is routed
  through the host entry's dirty branch (a `call depth exceeded` trap, or a warm-up host function throwing a JVM
  `Error`), so that `ClassInitialisationProbe` still exercises the recount.
- Test fixtures: the host function `invariants.check()` of the standard test engine (refinement 7; a README row).
- Warm-up paths: `collection-literal`, `element-access`, `collection-change`, `copy-on-write`, `protected-argument`,
  `nested-release`, `collection-module-variable` (a list, an array of `i32`, of `string`, of a struct with a `bool`, a
  sum type and a nested collection), `trap-with-counted-locals` (the cleanup handler and the host entry's unwinding
  of a protection).

**Tests.**

- `ParserTest` (literals, indexing, precedence); `CheckerTest` (expected types in every position of 1.2 but fields,
  places, E0107/E0216/E0284/E0288, interim E0251); `LowererTest` and `LoweringInvariantTest` (new nodes).
- `internal.lowering.OwnershipTest` (new; extended in steps 4 to 8): lowered trees of each 2.6 row this step reaches
  carry the right ownership nodes; running programs for each such row and each loop-free case of 3.3 keep exact
  counts at each host call and pass `invariants.check()` between statements (refinement 7); `return` from inside an
  argument; traps in nested frames and host entries leave counts exact.
- `internal.codegen.CleanupHandlerTest` (new): one `Exception` entry, last, range after the prologue and excluding the
  handler; the handler releases and rethrows; pool slots hold one storage class throughout; releases and moves set
  slots to `null`; no handler without counted locals.
- `internal.runtime.CopyCountTest` (new; extended in steps 4, 5, 6, 8, 10): through `RuntimeHooks`, a module-variable
  list changed every frame by a function that reads it into `let`s whose last mention precedes the change and passes
  it to functions is never copied; the same with a local mentioned after the change, one copy per frame.
- `CountErrorTest`: an `Error` between `reserveSlot` and `appendSlot` leaves the element unseen and neutralised after
  the recount; after an `Error` and a recount, `add` on a module variable holding `[]` detaches the empty storage, and
  a fresh `[]` and a constant are still empty; an `Error` in the cleanup path; `ordinaryTrapLeavesTheCountsClean`
  replaces the interim test. `PinStackTest`: `hostEntryUnwindsWithoutMarkingDirty` replaces the interim test.
- `internal.codegen.CollectionBytecodeTest` (new; extended in steps 5 and 6): reads with `checkcast` only on reference
  columns, tag reads masked, no `BorrowChecks` reference in a class compiled without the setting, `read`/`check` pairs
  and `held` with it; `RegisterDisciplineTest`: no release and no borrow-check call between a register write and its
  reads; `ModuleSizeCheckTest` (both settings; pool slots).
- `ScriptSuiteTest`'s runner: a file whose ordinary `ScriptTrap` left the counts dirty fails.
- Scripts:
  - `collections/literals/`: literals, `[]`, an `Array` literal, expected types in each position of 1.2 but fields
    (variables, arguments, returns, `add`, `[]=`, nested literals), first-element inference, E0262 (incl. all
    `never`), `[]` as a constant, E0226, `[]` stored and released ten million times staying empty,
    `mapLiteralNotYet` and `emptyMapLiteralNotYet` (interim).
  - `collections/arrays/`, `collections/lists/`: each member of this step on scalar, string, struct, sum-type,
    zero-scalar and nested element types (`get` and `removeLast` on nested ones in step 4); bounds traps; `get` and
    `removeLast` on empty collections; growth past several capacities; `removeAtNotYet` and `getOfNestedListNotYet`
    (E0230, interim); `addToCall` (E0284).
  - `collections/values/`, each calling `invariants.check()` between statements: value semantics through assignment,
    elements, returns and bindings by name; parameters keeping their value when the callee changes the module
    variable; 3.3's `show`, `ys[f()]`, `stack[popIndex()]`, `snapshot()[0]` and its variants without compound values
    or loops (`(if c { a } else { b })[0]`, `{ let t = make(); t }[0]`, `make()[0][0]` over three levels,
    `match make()[0]` with an effectful guard, `let mid = make()[0]`), `let y = { let t = make(); t }` and through a
    `match` arm, guards falling through with an owned scrutinee bound by name, `f(log, { if c { return; } 1 })`,
    nested collections changed one level at a time; `assignToElementOfCall`, `compoundAssignToElementOfCall` and
    `assignToFieldOfElementOfCall` (E0107); `structWithListNotYet` and `someOfListNotYet` (E0251, interim).
  - `collections/types/`: opaque elements (inferred).
  - `traps/`: `index out of bounds` for a read, a write and `op=`; a trap in a function holding counted locals and a
    protection, followed by a section whose counts are exact. `modulevariables/` and `snippets/`: collection module
    variables, collections in snippets, E0279 (a list, and a struct holding one).
  - `java/sandbox/arrayIndexing`: `heroes[0]` is E0288 (`cannot index a value of type '<opaque ...Hero[]>'`).

**Diagnostics:** E0284 (first form), E0288; E0107, E0216, E0226, E0251 (interim reason), E0262, E0279 changed.
**Traps:** `index out of bounds` extended. **Documents.** `docs/DIAGNOSTICS.md`; suite README (the `collections/`
directories, `invariants.check()`).

**Done when** the whole suite passes under `VmInvariants` (exact after every ordinary trap) and the borrow checker,
every row of 2.6 that a collection-typed value reaches has a script and an `OwnershipTest` case,
`CleanupHandlerTest` passes, and production classes contain no borrow-check call.

### Step 4 — Collections in compound values (counting, part 2b; about 2,000 lines)

**Goal.** Structs, variants, `Option` and `Result` holding collections: constructions that retain at their reads,
projections that release the other fields, counted pattern bindings of collection fields, `get` and `removeLast`
returning `Option`s of collections, `if let` values, and field defaults `= []` used in constructions. The interim
files of step 3 are deleted.

**For scripts and hosts.** `Bag { items: a, n: 1 }`, `Some(list)`, `Ok(list)`, variants with list fields; `get` and
`removeLast` on lists of lists and of structs holding lists; `if let Some(l) = ...`; `match` binding collection
fields; struct module variables holding lists; field defaults `[]`.

**Design:** 1.2 (field defaults, expected types of fields), 1.3 (`get`, `removeLast` on every element type), 1.7
(counted bindings), 2.3 (owned constructions and projections, R4 for scrutinees), 2.6 (constructions, `if let`
values, scrutinees, bindings and guards), 3.3 (the cases below), 4.3 (removals' owned results), 5.4 (rules 2 and 3 for
compound targets), 9 (compound module variables), 12.2, 13 (`OwnershipTest`, `CopyCountTest`). **Read:**
`docs/language/05-declarations.md` (5.2), `08-pattern-matching.md`; `docs/design/03-04-lowering.md`,
`03-05-emitter.md`.

**Classes.**

- `internal.semantics`: the construction binders accept collection fields (E0251's interim reason removed); expected
  types flow into fields; `CollectionBinder` allows `get` and `removeLast` on every element type.
- `internal.lowering`: constructions retain borrowed collection fields at their reads and are owned; a projection of
  an owned compound value moves one field and releases the others; `MatchLowering` makes bindings of collection fields
  counted locals, retained when made and released when their guard fails or at their last mention, and releases an
  owned scrutinee once an arm is chosen and its bindings made, or when an `if let` fails; `if let` values go into
  counted result locals; `removeLast` of a collection-holding element follows the removal order of the conventions;
  field defaults `= []` load the installation's empty storage.
- `internal.codegen`: their emission; `ModuleSizeCheck`/`CodeSizeEstimate` weights.
- Warm-up paths: `collection-in-compound` (a struct holding a list constructed, projected, matched, and held in a
  module variable), `collection-option` (`get` and `removeLast` on a list of lists, `if let`).

**Tests.**

- `CheckerTest` (expected types in fields; constructions); `OwnershipTest` (constructions, projections, bindings,
  guards, `if let`, `match make() { Some(l) if l.length > 5 => {}, Some(l) => { ... } }` holding the owned scrutinee
  until the second arm is chosen); `CopyCountTest`: `if let Some(_) = groups.get(id) { groups[id].add(x); }` on a list
  of lists never copies; `CountErrorTest`: an `Error` at each retain of a construction.
- Scripts, each in `collections/values/` calling `invariants.check()` between statements:
  - `collections/values/`: structs holding collections copied and changed; value semantics through fields and
    pattern bindings; 3.3's `Bag`, `make().items[0]`, `make().get(0)`, `n.children.add(n)`, `n.children[0] = n`,
    `if let Some(_) = groups.get(id) { groups[id].add(x); }` on a list of lists, `let y = { let t = make(); t }` through
    an `if let` binding, `match make()` with guards falling through on an `Option`; the interim files deleted.
  - `collections/types/`: collections in `Option`, `Result`, fields and variants, constructed and run.
  - `collections/literals/`: expected types in fields; `[]` as a field default used in constructions, then changed.
  - `collections/lists/`: `get` and `removeLast` on nested and struct-with-list elements; `getOfNestedListNotYet`
    deleted. `modulevariables/`: a struct module variable holding lists.

**Diagnostics:** E0251's interim reason removed. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every row of 2.6 but loops has scripts and `OwnershipTest` cases for compound values, every loop-free
case of 3.3 has a script, and no interim file of step 3 but `mapLiteralNotYet`, `emptyMapLiteralNotYet` and
`removeAtNotYet` remains.

### Step 5 — Loops without `var` (counting, part 3a; about 1,600 lines)

**Goal.** Every form of `for` without `var` over arrays and lists, compiled to design 5.2's loop shape: R3's
protection (counting only, since nothing pins yet), owned and immutable sources, per-iteration copies of loop
variables, exits unwinding the pin stack; W0007; E0287's first range message. `for var` stays E0102, so nothing pins
or lends.

**For scripts and hosts.** `for e in c`, `for i, e in c`, `_`; warning W0007.

**Design:** 1.5 (forms without `var`), 2.3 (R3 for loops, R5's loop variables), 2.6 (loops; `return`, `break` and
`continue` out of collection loops), 3.1 (rules 6 and 7, W0007), 3.3 (`for e in list { list.add(e); }`), 5.2 (entry of
a loop without `var` outside any `for var`, hoisting, loop and index variables, exits), 5.4 (rules 4, 5), 8.7, 10,
12.2, 12.3 (`loops/forOverNonRange`), 13 (`CollectionBytecodeTest` loop shape, `LocalVariableTableTest`,
`RegisterDisciplineTest`, `CopyCountTest`). **Read:** `docs/language/07-statements.md`, `09-collections.md`;
`docs/design/03-04-lowering.md`, `03-05-emitter.md`.

**Classes.**

- `internal.syntax`: `Statement.ForStatement` carries the loop variables of 1.5 (an optional index name, the element
  name, `_`, as `LoopName`s); `Parser` parses them (`var` still E0102).
- `internal.semantics`: `StatementBinder` binds each form (E0228 for other values, E0287 `a range has one loop
  variable`), a bound `BoundStatement.CollectionFor`; a new `LoopConflicts` for W0007 (the path comparison of 3.1 rule
  7, with `Protections`' change set; amendment 33).
- `internal.lowering`: `CollectionLoops` lowers to `CollectionLoop` (amendments 29, 30): an immutable local or an
  owned value takes nothing, the owned one released at the exits; otherwise `protect` when R3 protects it; hoisting
  the used columns and the length; loop variables copied per iteration, borrowed; loop exits unwinding to the
  recorded depth (rule 4); `NeedyNodes` and `Spiller` treat the loop as needy.
- `internal.codegen`: a `CollectionLoopEmitter`, hoisting through `EmissionContext` (amendment 31);
  `LocalVariableTable` entries for the loop variables.
- Warm-up path: `snapshot-loop` (over a local, a protected module variable and an owned temporary).

**Tests.**

- `ParserTest`, `CheckerTest` (forms, W0007's path comparisons); `OwnershipTest` (loops, exits from nested loops,
  loops over temporaries); `CopyCountTest`: a snapshot loop whose body changes its collection copies once per loop;
  the frame case also iterates the list and still never copies; `CountErrorTest`: an `Error` inside a protected loop.
- `CollectionBytecodeTest`: the loop shape (columns and length hoisted, no call between head and back edge for a
  call-free body, `iinc` counter, `if_icmpge` exit, no pin-stack call over an immutable local).
  `LocalVariableTableTest`, `RegisterDisciplineTest` (pin-stack exits), `ModuleSizeCheckTest`.
- Scripts:
  - `collections/iteration/`: every form without `var` over empty and non-empty arrays and lists, `_`, index
    variables, `break`/`continue`/`return` out of nested collection loops, snapshot loops whose collection changes
    (rule 6), loop variables holding nested collections, loops over temporaries (`for e in make()[0]`, followed by a
    change of the source), E0228, E0287 (range form, in `loops/`: amendment 32), W0007
    (`for e in list { list.add(e); }`); `notYetIterable` deleted.
  - `traps/`: a trap inside a protected loop over a module variable (the change of its length after it is a Java
    test: amendment 34).
  - `loops/forOverNonRange`'s comment (12.3).

**Diagnostics:** E0287 (range form), W0007; E0228's description. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every form without `var` works on every element type of step 3, the loop-shape tests pass, and the
suite holds under both checkers.

### Step 6 — `for var`, pins, loans and live loops (counting, part 3b; about 2,500 lines)

**Goal.** `for var` aliases with pins; live inner loops; loans; replacement checks; the copy of a pinned storage on a
retain and of pinned entries in a copy; E0285, E0289 and the two trap kinds. Value semantics is then complete for
arrays and lists.

**For scripts and hosts.** `for var e in c`, `for i, var e in c`; `collection modified during iteration` and
`collection is borrowed` traps; the n-body loop without copies.

**Design:** 1.5 (`var` forms), 2.3 (pins, loans, R1's pinned retain, R5's live-loop variables, R6's pinned entries),
2.4 (lent storages), 2.6 (loops, alias writes in operands, loop exits), 3.1, 3.2 (`pin`, loans, the complete pin
stack), 3.3 (loop and loan cases), 3.4, 4.3 (pinned and lent checks), 5.2 (entry of a `for var`, the live-loop
identity test, aliases), 5.4 (rules 3, 4, 5), 8.2 (`pin`, `requireReplaceable`), 8.5, 8.6, 8.7 (paths below), 9
(state after a trap), 10, 12.2, 12.3 (`loops/`), 13 (`PinStackTest`, `CopyCountTest`, `CollectionBytecodeTest`
aliases, `LocalVariableTableTest`, `RegisterDisciplineTest`, `CountErrorTest`, the borrow checker's exemption).
**Read:** `docs/language/07-statements.md`, `09-collections.md`; `docs/design/03-04-lowering.md`, `03-05-emitter.md`,
`05-06-traps.md`.

**Classes.**

- `internal.syntax`: loop variables gain `var`; `Parser` parses it.
- `internal.semantics`: E0287's two `var` messages, E0284/E0216 for a `for var` whose collection is not a place or is
  a `let`; the `var` alias as a place (a new `LocalKind`); `LoopConflicts` gains E0285 (3.1 rule 7) and E0289 (2.6,
  indices and keys compared as possibly equal), and counts a `for var` as a change for W0007.
- `internal.lowering`: the `for var` entry (reading without resolving and ending on empty, then resolution and `pin`
  root first); the live-loop identity test against enclosing pins, with loop variables retained per iteration in live
  loops; alias reads and writes as column accesses at the counter; replacement checks before every store over
  collection scalars (rule 3); the borrow-check exemption (refinement 6).
- `internal.codegen`: `CollectionLoopEmitter` for `for var` and live loops; `LocalVariableTable` entries (`p$index`
  for an alias).
- `support`: `PinStack.pin`, the loan branch of `protect`, `ColumnStorage.requireReplaceable`, the `lends` test of
  `isShared` and `detach`, the pinned and lent checks of `reserveSlot`, `insertSlot`, `removeAt`, `swapRemove`,
  `removeLast` and `clear`; the **pinned branch of `retain`** (a copy, R1) and the **copy of pinned entries** when a
  copy retains them (R6); `Traps` and `TrapKind` gain `COLLECTION_MODIFIED_DURING_ITERATION` and
  `COLLECTION_BORROWED`.
- Warm-up paths: `for-var`, `live-loop`, `loan`, `pinned-store-copy`, `trap-in-for-var` (the cleanup handler and the
  host entry's unwinding of pins).

**Tests.**

- `ParserTest`, `CheckerTest` (`var` forms, E0285's path comparisons, E0289 cases); `OwnershipTest` (`for var`, live
  loops, loans, exits; a trap in a nested host entry with pins); `PinStackTest` (pins and loans, counting against
  lending decided by pins, nested host entries: a host function that catches the trap of an inner `vm.call` leaves
  the outer loop's pins intact).
- `ColumnStorageTest`: a retain of a pinned storage copies it; the copy of a storage whose entry is pinned copies that
  entry; each length-changing method traps on a pinned and on a lent storage before changing anything.
- `BorrowChecksTest`: with `aliasWriteCheck` off, `for var x in xs { show(xs, { x += 1; 0 }); }` compiles and the
  checker throws naming both lines; a non-live loop nested in a `for var` stays checked; a live loop's reads pass.
- `CollectionBytecodeTest`: the `for var` shape, an alias with no local of its own. `LocalVariableTableTest`,
  `RegisterDisciplineTest`, `ModuleSizeCheckTest`.
- `CopyCountTest`: in `for var e in enemies`, passing `enemies` copies nothing, passing it in a construction or a
  branch value copies once per iteration; `if let Some(_) = groups.get(id) { groups[id].add(x); }` in the body of
  `for var g in groups` (a list) neither copies nor traps.
- `CountErrorTest`: an `Error` after a pin leaves `pins` exact; an `Error` in a pinned retain's copy.
- Scripts:
  - `collections/iteration/`: the `var` forms over empty and non-empty arrays and lists; 3.3's `inner` case.
  - `collections/aliases/`: writes and whole-element assignment through aliases, nested paths, live inner loops
    (n-body), each trap of rule 3 reached directly (E0285) and through a call, E0284, E0216, E0289.
  - `collections/loans/`: 3.3's loan cases (a pinned list passed and read, written by the callee through a module
    variable, iterated by a callee's loop, changed in a callee's loop, passed inside a struct, nested collections of a
    lent list changed, loans in snippets, through a host function calling back with `callingBack()`),
    `total`/`damageAll`, rule 5's `nearest` and `pick`.
  - `collections/values/`: `show(v[0], { for var x in v[0] { x = 5; } 0 })` and the snapshot-loop variant;
    `for var m in squads[0].members { let snap = squads; ... }`.
  - `traps/`: both new traps with their lines; a trap inside a `for var` and inside a loan, each followed by a section
    that changes the same list's length; a `removeLast` reached through a call on a pinned and on a lent
    `List<List<i32>>` (both trapping), each followed by a section whose counts are exact.
  - `loops/forVarNotYetSupported` renamed `forVarOverRange` (E0287).

**Diagnostics:** E0284 (second form), E0285, E0287 (two `var` forms), E0289; E0216 for `for var`. **Traps:** the two
new kinds. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every case of 3.3 for arrays and lists has a script, `BorrowChecksTest`'s E0289 case throws, and the
loop-shape tests pass.

### Step 7 — The other array and list members (about 1,100 lines)

**Goal.** The rest of design 1.3 for arrays and lists, and `filled`, with the maximum length.

**For scripts and hosts.** `Array.filled(n, v)`, `List.filled(n, v)`, `array.toList()`, `list.toArray()`,
`list.insert(i, v)`, `list.removeAt(i)`, `list.swapRemove(i)`, `list.clear()`; `invalid argument` and `collection too
large` traps.

**Design:** 1.2 (`filled`, its expected types and E0262), 1.3, 2.3 (R1's `filled`), 2.4 (`toList`/`toArray` share),
3.1 rule 7, 3.3 (stale-index removal, `squads.removeAt(j)`), 4.3 (maximum length, `insert`, removals), 7 (E0230), 8.2,
8.5, 12.2. **Read:** `docs/language/09-collections.md`.

**Classes.** `CollectionBinder` (the members; `filled` as a static member of `Array` and `List` with E0262 and E0226);
lowering and emission of each (removals' owned results in the conventions' order, `insert`'s reserve, writes and
`insertSlot`, `toList` and `toArray` as retains); `support.ColumnStorage` maximum length in `create`, growth and
`filled` (test-only maximum through `RuntimeHooks`); `TrapKind.COLLECTION_TOO_LARGE` and `Traps`. Warm-up path:
`list-removal`.

**Tests.** `ColumnStorageTest` (maximum length, with the test-only maximum); `OwnershipTest` (removal results, `filled`
of a collection value counting `n` holders, of a pinned value copied once). Scripts: `collections/arrays/` and
`lists/` for each member on the element types of step 3, `insert` at `length`, `swapRemove` of the last element,
`clear` of nested lists; `removeAtNotYet` and `filledNotYet` deleted; `collections/lists/removeWhereIsNotAMember` and
`sortIsNotAMember` (E0230); `collections/iteration/staleIndexRemoval` (W0007) and `backwardRemoval`; under `for var`,
each member's `collection modified during iteration` trap and E0285, and
`for var m in squads[i].members { squads.removeAt(j); }` (E0285 on the path); `traps/`: `removeAt` and `swapRemove`
reached through a call on a pinned and on a lent `List<List<i32>>`, each followed by a section whose counts are exact,
and `filled` with a negative and with a too-large length.

**Diagnostics:** E0262 and E0226 for `filled`. **Traps:** `COLLECTION_TOO_LARGE`, `INVALID_ARGUMENT` extended.
**Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every array and list member of design 1.3 works on every element type.

### Step 8 — Maps (about 3,300 lines)

**Goal.** `Map<K, V>` complete: the storage of design 4.4, keys, literals, members, places, iteration with its static
conflict rules, the generated lookup helpers, and the map branch of every walk step 1 wrote.

**For scripts and hosts.** `["sword": 10]`, `[:]`, `map[key]`, `get`, `contains`, `map[key] = v`, `op=`, field writes,
`remove`, `clear`, `length`, `for k, v in m`, `for k, var v in m`; keys of scalars and of structs and sum types made
of them; `key not found` traps.

**Design:** 1.1 (`Map`, keys, E0283), 1.2 (map literals, duplicate keys, expected types of `K` and `V`), 1.3 (maps),
1.4 (map-value places), 1.5 (map forms), 2.3 to 2.6 for maps, 3.1 (rules 3, 5 and 7 for maps) and 3.3 (map cases),
4.2 (`MapStorage`), 4.4, 5.2 (map loops), 5.3 (`$find$n`, `$slot$n`), 8.1 (`Floats.keyBits`, `Strings.hashNullable`),
8.2 (`MapStorage` rows, `protect`/`pin` for maps), 8.3 (read-only columns), 8.5, 10, 12.2. **Read:**
`docs/language/06-expressions.md` (6.3), `09-collections.md`; `docs/design/03-05-emitter.md`,
`05-04-compiler-runtime-allowlist.md`, `05-14-determinism.md`.

**Classes.**

- `support.MapStorage` (4.2, 4.4: insertion-ordered entry columns, `hashes`, `removed`, the open-addressing `index`,
  `firstSlot`, `reserveEntry`, `appendEntry`, `removeEntry`, `clear`, compaction and growth, `isShared`, `detach`,
  `retain` (with its pinned branch), `release`, `requireReplaceable`, counters and checks as `ColumnStorage`'s; 2^29
  entries, a test-only limit through `RuntimeHooks`); `PinStack.pin` and `protect` overloads for maps;
  `Floats.keyBits`, `Strings.hashNullable`; `TrapKind.KEY_NOT_FOUND`.
- What step 1's code gains for maps (refinement 9): the map branch of the release, detach, copy and recount walks
  (`MapStorage` entries in lists and list entries in maps, `next` chaining both); `ColumnLayout`'s collection flags
  naming `MapStorage` columns; `Layouts` and `JvmTypes` mapping `MapType` to a `MapStorage` reference scalar in its own
  pool; `BorrowChecks.read`, `check`, `held` and `changed` overloads for `MapStorage`, with their allowlist entries and
  warm-up calls; `VmCounts` and `VmInvariants` walking maps, with paths naming map entries by key.
- `internal.semantics`: `MapType(Type keyType, Type valueType)`; `PredeclaredNames` and `TypeResolver` (E0237 ends,
  E0277, E0283); `Expression.MapLiteral` and `[:]` in `ExpressionParser` (E0116); members and places in
  `CollectionBinder`, `AssignmentBinder`; map forms of `for` (E0287's map message); `LoopConflicts` gains map-value
  places and keys: E0285 for `remove` and `clear` of the iterated map in a `for k, var v` body, W0007 over a map, E0289
  with map reads, keys compared as possibly equal.
- Lowering and emission: a lowered `HelperCall`; `ModuleClassEmitter` and `SnippetClassEmitter` emit helpers as private
  static methods numbered in order of first use (5.3); `$slot$n` returns `-1 - entry`, the caller writes the value's
  columns and calls `appendEntry`; map loops hoist `removed` and skip removed entries; `remove` follows the removal
  order of the conventions; `ScriptStacks` leaves helper frames out. `ArrayProvenance` (the audit's analysis) gains the
  read-only column value and its sources (amendment 10).
- Warm-up paths: `map-lookup`, `map-insertion`, `map-removal`, `map-iteration` (keys of `i32`, `string` and a struct),
  `map-nesting` (a list of maps and a map of lists released and detached).

**Tests.** `internal.runtime.MapStorageTest` (new): tombstones, compaction keeping order, index rebuilds, growth, the
size limit with a test-only limit, hash and identity-rule equality per scalar kind with `null`, NaN and `-0.0`; a map
of lists released and detached; the pinned branch of `retain`. `ColumnStorageTest`: a list of maps released (a chain
mixing both classes) and detached. `CountErrorTest`: between `reserveEntry` and `appendEntry`; an `Error` in a release
of mixed nesting. `SandboxAuditTest`: an `iastore` into an `indexColumn` result is rejected. `ScriptStacksTest`: a trap
inside `$slot$n` reported at the script line. `CopyCountTest`: `if let Some(_) = groups.get(id) { groups[id].add(x); }`
never copies, nor traps in the body of a `for var` over `groups`. `BorrowChecksTest`: the `MapStorage` overloads.
`OwnershipTest`, `ModuleSizeCheckTest`. Scripts:
`collections/maps/` (every member on scalar, string, struct and sum-type keys and values, insertion order,
replacement keeping position, removal and re-insertion, compaction after many removals, `f32` keys with NaN and
`-0.0`, `string?` keys with `null`, E0283, lists of maps and maps of lists changed one level at a time),
`collections/literals/` (map literals, `[:]`, duplicate keys, E0116, expected types; the two interim files deleted),
`collections/iteration/` (map forms, E0287, W0007 over a map), `collections/aliases/` (map forms, E0285 for `remove`
and `clear` of the iterated map, E0289 with a map read), `collections/values/` and `loans/` (map cases),
`collections/types/` (`mapNotYetSupported` deleted; `Map` arguments, E0277), `traps/` (`key not found` for a read,
`op=` and a field write; an insertion of a new key under `for var` reached through a call; a `remove` reached through
a call on a pinned and on a lent `Map<i32, List<i32>>`, each followed by a section whose counts are exact).

**Diagnostics:** E0116, E0283, E0285 and E0289 (map cases), E0287 (map form), W0007 (maps); E0237, E0277 changed.
**Traps:** `KEY_NOT_FOUND`. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** maps pass every script and Java test above under `VmInvariants` and the borrow checker, and every walk
handles both storage classes at any nesting.

### Step 9 — Equality and text forms (about 1,500 lines)

**Goal.** `==`, `!=` and text forms of arrays, lists and maps (design 1.6), through the generated helpers
`$equals$n` and `$text$n`, with structs and sum types holding collections.

**For scripts and hosts.** `list == [1, 2]`, maps equal in any order, `print(list)`, interpolation of collections,
strings quoted and escaped; `call depth exceeded` for data nested deeper than the call depth.

**Design:** 1.2 (the other operand of `==` as expected type), 1.6, 2.6 (interpolation and `==`), 5.3 (the two
helpers, depth, R3 for a text helper that runs script code), 8.1 (`TextForms.quoted`, `list`, `map`), 8.2, 8.5
(`CALL_DEPTH_EXCEEDED`), 10, 12.2. **Read:** `docs/language/06-expressions.md` (6.3, 6.9, 6.10);
`docs/design/03-05-emitter.md`, `05-06-traps.md`.

**Classes.** The binder of `==` and of text forms (`OperatorResolver`, the `print` and interpolation checks): defined
when the element types have them (E0202, E0205, E0232 otherwise), struct and sum-type `==` over collection fields, the
other operand's type as the expected type of a literal (`list == []`); lowering of both as `HelperCall`s (a text helper
calling a script `toString` is a call under R3); helpers emitted per collection type, comparing lengths then elements
and stopping at the first difference, maps through `$find$n`; `TextForms` gains `quoted`, `list` and `map`. Warm-up
paths: `collection-equality`, `collection-text`.

**Tests.** `ScriptStacksTest`: a trap in a `toString` called by a text form. Scripts `collections/equality/` (per
element type: NaN, `-0.0`, strings, Java references; nested; maps in different orders; structs holding lists; E0202)
and `collections/text/` (quoting and escapes, `null` in `string?` lists, nested collections, maps in insertion order,
E0205 and E0232, a `toString` that changes the printed list through a module variable copying it, recursive data
deeper than the call depth trapping with `call depth exceeded`, followed by a section that runs);
`collections/literals/` (`list == []` and `[] == list`); the interim files deleted.

**Diagnostics:** E0202, E0205, E0232 for collections. **Traps:** `CALL_DEPTH_EXCEEDED` extended. **Documents.**
`docs/DIAGNOSTICS.md`.

**Done when** every collection type whose elements have `==` or a text form has them, and deep data traps cleanly
with `VmInvariants` holding after the recount.

### Step 10 — Host arrays (about 2,000 lines)

**Goal.** Host-owned columns (design 6): the engine declares a host array, each VM binds the host's primitive arrays,
and scripts read and write them in place as an always-pinned `Array<T>` global.

**For scripts and hosts.** `Engine.Builder.declareHostArray`, `Vm.hostArray`, `HostArray`, `HostColumn`; in scripts
and snippets, `particles[i].hp -= 1`, `for var p in particles`, copies, loans; E0286.

**Design:** 2.2 (host-array row), 2.4 (the copy of a host array), 3.1 rules 3 and 5 for host arrays, 3.3 (host-array
cases), 6.1–6.4, 8.4 (host-array entry), 9, 11, 12.1, 12.2 (`java/hostarrays/`), 13 (`HostArrayTest`), 18
(`05-17-host-arrays.md`). **Read:** `docs/language/10-java-integration.md`, `11-scopes-snippets-and-modules.md`
(11.1); `docs/design/02-public-api.md`, `05-01-engine-and-vm.md`, `05-02-generated-code-and-vm-state.md`,
`05-09-redefinition.md`, `05-11-threading-and-snapshots.md`.

**Classes.**

- Public API (`be.imgn.script`): `HostArray` (`name`, `elementType`, `columns`, `length`, `bind`, `setLength`),
  `HostColumn` (a record), `Engine.Builder.declareHostArray(String, ScriptType)`, `Vm.hostArray(String)`; `vm.variable`
  refuses a host array's name.
- `internal.vm`: `Signature.HostArraySignature(name, element type, record class)` in `EngineDefinitions`, checked as
  6.1 says (refused component kinds named); `GlobalScope` resolves the name as an `Array<T>` global; a VM cannot
  define it again.
- `internal.semantics`: E0286 for assigning the host array as a whole (`AssignmentBinder`); its elements are places.
- `internal.compiler.LinkageRequest.HostArray(name, signature)`; `VmRuntime` creates each host array's storage
  (counted by the VM, one permanent pin, capacity equal to the length); `ColumnStorage` gains host binding (6.2's
  checks before any change, `IllegalStateException` while pinned by a loop or lent); `VmCounts` and `VmInvariants`
  count host arrays as roots with `pins` 1.
- Test fixtures: the record `Particle(Position position, Position velocity, boolean alive)` in `FixtureClasses.STRUCTS`;
  the directive `// setup: hostarray NAME: TYPE = [...]` (`SetupDirectiveParser`, `SetupStep.DefineHostArray`, its own
  engine per file); host functions `hostArrays.setLength(i32)`, `hostArrays.rebind()`, `hostArrays.setX(i32, f32)` in
  `StandardTestHost`. Warm-up path: `host-array` (bound, iterated, copied).

**Tests.** `HostArrayTest` (new, public API): every check of 6.1 and 6.2, `columns()` names and classes for scalar,
record and nested-record element types, lengths and host writes seen by scripts, a loop and a lent parameter,
`IllegalStateException` from `bind` and `setLength` during a loop and a loan, two VMs of one engine binding different
arrays, the snapshot compile path, the copy of a host array having exactly its length as capacity.
`TestScriptParserTest` (the directive). `CopyCountTest`: a host array passed to a function copies nothing. Scripts
`java/hostarrays/`: reads and writes in modules and snippets, loops with and without `var`, copies independent of
later host writes, host writes seen during a loop, loans (passed, iterated without `var`, written during the loan:
trap), `setLength` and `rebind` inside a loop or a loan (`java exception` trap) and outside,
`for p in particles { particles[0].x = 1.0; }` (W0007 and a trap), E0286.

**Diagnostics:** E0286. **Documents.** `docs/design/05-17-host-arrays.md` (new, design 6 and this step's choices) and
its entry in `docs/design/README.md`; suite README (directive, fixture functions, `Particle` row);
`docs/DIAGNOSTICS.md`.

**Done when** a host's arrays are read and written in place by scripts with no copy, every refusal of 6.1 and 6.2 is
tested, and `VmInvariants` holds with host arrays as roots.

### Step 11 — Allocation tests, coverage audit and the example (about 1,400 lines)

**Goal.** Prove design 2.5's allocation claims, check the size weights on real classes, audit that the tests of
design 12.2, 13 and 8.7 are complete, and write the example of design 14 with its transcript test. This step reads
every step's warm-up paths and test lists and the amendments recorded so far.

**Design:** 2.5, 5.4 (size), 8.7, 12.2, 13 (`NoAllocationTest`, `ModuleSizeCheckTest`, `CompilerLimitsTest`), 14
(example). **Read:** `docs/design/06-testing.md`; `NoAllocationTest` and `AllocationProbe` as M4 left them; the
`turrets` and `guards` examples in `script-examples`.

**Work.**

- `NoAllocationTest`: generated code for element reads and writes, loops of every form, `get`, map lookups and updates
  of present keys contains no `new`, `newarray`, `anewarray` (but the text form's) or `multianewarray`, and no boxing
  call; measured in `AllocationProbe`'s child JVM as M4 does (with and without escape analysis, minimum of three runs):
  100,000 calls of a warmed-up function doing element reads and writes on lists of structs and sum types, `for var`,
  live and snapshot loops, loans of a pinned list, map lookups by `i32`, `string` and struct keys, `get` returning
  `Option`s, and a `swapRemove` then `add` at a steady capacity allocate less than 1 KiB in total.
- `CompilerLimitsTest` and `ModuleSizeCheckTest`: the weights of loops, ownership nodes, cleanup handlers, the pool's
  slots and helpers against real classes, at the limits.
- `WarmUpCoverageTest`: every path of 8.7 has its markers (the steps' paths, and any missing one added now).
- A pass over design 12.2's directories and 13's test list: each named case exists; a missing one is an earlier step's
  gap, added here and recorded as an amendment.
- The example `script-examples/src/main/java/be/imgn/script/examples/particles/`: a host owning `float[]` positions and
  velocities and a `boolean[]` alive flag, declared as a host array on its engine and bound in its VM; a script (a
  resource, as the other examples keep theirs) integrating them each frame with `for var`, spawning bursts into a
  script-owned `List` of structs, keeping a `Map<string, i32>` of counters, and removing dead entries with a backward
  index loop and `swapRemove`. No collection crosses to Java, so the burst is merged into the host's columns through a
  host function taking one element's scalars, which writes the host's arrays and calls `setLength`; the script calls
  it outside any loop or loan over `particles`, since `setLength` throws during either. A `main` prints the
  transcript; `ParticlesExampleTest` compares it with a golden file.

**Documents.** Suite README checked against the tree; `script-examples/README.md` lists `particles`.

**Done when** the measured allocation is below the bound, no case of 12.2 or 13 is missing, and the example's
transcript test passes.

### Step 12 — Benchmarks (about 1,200 lines)

**Goal.** The benchmarks of design 14 with their Java baselines, run under M4's noise rule, recorded in
`docs/milestones/05-collections/benchmarks.md`; and the cost of the host-entry nesting counter (refinement 12).

**Design:** 14 (benchmarks, thresholds), 8.6. **Read:** `docs/milestones/04-data-types/benchmarks.md`,
`docs/milestones/02-vm/benchmarks.md`, `Scripts.java` and `VectorBenchmark.java` in `script-benchmarks`.

**Classes** (`script-benchmarks/src/main/java/be/imgn/script/benchmarks/`): `StructArrayBenchmark` (`update`,
`hostUpdate`, `sum`, `scale`, `nbody`, `indexed`, `smallLoops`, with the object-per-entity Java version reported),
`ListBenchmark` (`addStructs`, with an `ArrayList` of records reported; `swapRemove`), `MapBenchmark` (`lookupInt`,
`lookupString`, `lookupStruct`, `insert`), `CopyOnWriteBenchmark`, each with the Java baseline design 14 names in the
same class; the host array of `hostUpdate` declared by the benchmark's engine.

**Run.** `./mvnw -B -pl script-benchmarks -am package -DskipTests`, then each benchmark on the built jars with
`-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`. A threshold is missed only when the lower bound of the script's 99.9% interval
divided by the upper bound of the baseline's exceeds it; an interval wider than 5% of its score reruns the pair with
`-f 5`. "0 B/op" means `gc.alloc.rate.norm` below 0.5. Also rerun `CallOverheadBenchmark` and `SnippetBenchmark`
(last recorded in M2) and `BridgeBenchmark` (M4), and compare with those numbers.

**Documents.** `benchmarks.md`: machine, JDK, command lines, a table per benchmark (score, error, allocation, ratio,
threshold, verdict), and the three reruns against their earlier numbers. A missed threshold or a slower host entry is
recorded with its numbers for the implementation review; the step does not tune code to pass.

### Step 13 — Language reference (about 1,500 lines of documentation)

**Goal.** Bring `docs/language/` up to date with M5, as design 18 lists, with this plan's refinements and amendments.

**Design:** 18 (language part), 17, 16 (what waits for later milestones), 7. **Read:** each chapter named there.

**Documents.** `03-lexical-structure.md` 3.2; `04-types.md` 4.1, 4.2; `05-declarations.md` 5.1, 5.2, 5.4, 5.6;
`06-expressions.md` 6.1, 6.3, 6.7, 6.10, 6.11; `07-statements.md` 7; `08-pattern-matching.md` 8.2, 8.3;
`09-collections.md` (rewritten, with the warnings design 18 lists: what lends and what copies, the snapshot loop over
a module variable changed through a call and its copy-free form, places resolving after their value, the n-body loop
inline and extracted, the copy-free styles); `10-java-integration.md` 10.2 and host arrays;
`11-scopes-snippets-and-modules.md` 11.1, 11.2; `15-runtime-errors.md` 15; `16-grammar-summary.md` 16, 16.1; the index
`docs/language/README.md` for changed titles and milestone tags. Every example is checked against the implementation
through a scratch script test, not committed.

### Step 14 — Design documents and final check (about 1,200 lines of documentation)

**Goal.** Bring `docs/design/` up to date with M5, as design 18 lists, and verify the milestone as a whole before the
implementation review. This step reads the traceability table and every amendment.

**Design:** 18 (design part), 16, 15 (alternatives worth keeping in the chapters). **Read:** each chapter named there.

**Documents.** `01-project-and-build.md` 1.4; `02-public-api.md`; `03-01-pipeline-lexer-and-parser.md`;
`03-03-binder-and-checker.md`; `03-04-lowering.md`; `03-05-emitter.md`; `04-data-layout.md` 4.2 and 4.3 (rewritten);
`05-01-engine-and-vm.md`; `05-02-generated-code-and-vm-state.md`; `05-04-compiler-runtime-allowlist.md` (8.2's rows
under their final names, `BorrowChecks.held` included, 8.3); `05-05-calls.md`; `05-06-traps.md`;
`05-07-resource-limits.md`; `05-10-snippets.md`; `05-11-threading-and-snapshots.md`;
`05-13-serialization-and-hot-reload.md`; `05-14-determinism.md`; `06-testing.md` (the `hostarray` directive,
`VmInvariants` and its mid-call mode, the borrow checker over the suite, `RuntimeHooks`, the new test classes); the
index `docs/design/README.md` (titles and milestone tags).

**Final check.**

- `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean tree; the examples' transcripts.
- The traceability table below: each design section's step is done, each refinement and amendment is in the
  documents of steps 13 and 14.
- `docs/DIAGNOSTICS.md`: every code of the tables above has its entry and its script, E0228's and E0237's examples
  updated, E0251's interim reason gone; the suite README matches the tree (directories, directive, fixtures).
- No interim file is left (`notYet` in a file name); a sweep for stale comments and Javadoc ("not supported yet",
  "until milestone 5", E0102 for `for var`, `aastore` admitted without provenance) fixed where found.
- The root `README.md`: its "**Status:**" line says what M5 adds (arrays, lists and maps stored as columns, value
  semantics with copy-on-write, `for var`, host arrays), in the style of the line as it stands.
- `docs/MILESTONES.md` is left to the main session.

## Risks

- **Counts wrong, or a borrowed reference changed or released under its reader** (the design's three review rounds
  each found such constructs). Both checkers exist before any counting rule (step 1) and run over the whole suite from
  step 3; the borrow checker also checks owned values at their last use and every operand read from a pinned storage
  (refinement 6), `invariants.check()` checks counts between statements, `OwnershipTest` covers each row of 2.6,
  `CopyCountTest` the copies, and 3.3's cases are scripts.
- **Steps 3 and 6 are the largest** (the lowering of collection values with the cleanup handler; `for var` with pins
  and loans). Each ends at a cut that an interim diagnostic closes (E0251 and E0230 after step 3; E0102 for `for var`
  until step 6), so a construct of the later step never compiles half-way. Their tests are written construct by
  construct in 2.6's order; a construct the agent cannot finish is a reason to stop and record an amendment, never to
  commit a half-compiled construct.
- **Cleanup handlers and the slot pool** (verifier failures, a slot released twice or not at all).
  `CleanupHandlerTest`, `ClassFile.verify` of every suite class, moves and releases setting slots to `null`.
- **A JVM `Error` mid-sequence** leaving counts too low or a half-written element visible. R8's order everywhere;
  `CountErrorTest` injects at each call and allocation (steps 1, 3 to 8); dirty counts and the recount.
- **A trapping removal** releasing scalars its storage still holds. The removal order of the conventions; trapping
  removals on nested collections in steps 6 to 8.
- **The audit's provenance analysis** rejecting what the emitter emits, or accepting an opaque array. Written in
  step 2, before any column access; adversarial `SandboxAuditTest` cases; every suite class audited.
- **The loop shape** not compiled as a counted loop by C2. `CollectionBytecodeTest` (steps 5, 6); the `scale`,
  `update` and `nbody` thresholds (step 12).
- **Map determinism.** Insertion order; hashes decide only where a lookup looks; `MapStorageTest`.
- **Nested host entries** undoing another entry's pins. Depth recorded per entry; `PinStackTest`'s nested case.
- **Missed thresholds**, or host entries slower than before (refinement 12). Recorded with their numbers for the
  implementation review, which decides between a fix and a documented exception.

## Traceability

| Design section | Steps |
|----------------|-------|
| 1.1 Types | 2 (`Array`, `List`), 3 (element types in use), 8 (`Map`, keys) |
| 1.2 Literals and creation | 3 (lists, `[]`, constants), 4 (field defaults), 7 (`filled`), 8 (maps), 9 (`==`) |
| 1.3 Members and indexing | 3, 4 (`get`, `removeLast` of compound elements), 7 (with design 7's E0230 cases), 8 |
| 1.4 Places and evaluation order | 3, 4, 8 |
| 1.5 `for` loops | 5 (without `var`), 6 (`for var`), 8 (map forms) |
| 1.6 Equality and text form | 9 |
| 1.7 Patterns | 2 (analysis, E0210, E0111), 3 (bindings by name), 4 (bindings of collection fields) |
| 2.1 The rule | 3, 4, 5, 6 |
| 2.2 Representation | 1, 2 (layout), 3 (cells, locals), 10 (host arrays) |
| 2.3 Reference counts | 1 (runtime, R6–R8, invariant, recount), 3 and 4 (R1–R5), 5 (loop protections), 6 (pins) |
| 2.4 Copy-on-write | 1 (`detach`), 3 (place resolution), 6 (lent), 7 (`toList`, `toArray`), 10 (host-array copy) |
| 2.5 What allocates | 1, 3, 11 |
| 2.6 Each construct | 3 (collection values), 4 (compound values), 5 (loops), 6 (`for var`, alias writes), 8, 9 |
| 3.1 The language rules | 5 (rules 6, 7), 6; 7 (members), 8 (maps, map pins), 10 (host arrays) |
| 3.2 Pins, loans, pin stack | 1 (`depth`, `protect`, `unwindTo`, host entries), 3 (protections), 6 (`pin`, loans) |
| 3.3 Checked cases | 3, 4, 5, 6, 7, 8, 10 |
| 3.4 Why the rules hold | 6 (tests), 14 (documented) |
| 4.1 Columns | 1 (`ColumnLayout`), 3 |
| 4.2 Storage classes | 1, 8 |
| 4.3 Growth and removal | 1, 3, 4, 6, 7 |
| 4.4 Maps | 8 |
| 5.1 Element access | 3 |
| 5.2 Loops | 5, 6, 8 |
| 5.3 Generated helpers | 8, 9 |
| 5.4 Lowering | 3 (rules 1–4, 6, 7), 4 (rules 2, 3), 5 (rules 4, 5), 6 (rules 3–5), 11 (size) |
| 6.1–6.4 Host arrays | 10 |
| 7 Operations that take a function | 7 (E0230), 13, 14 |
| 8.1 Support classes | 1, 8, 9 |
| 8.2 Allowlist | 1, 6, 8, 9 (each member with its step), 14 |
| 8.3 Audit | 2, 8 |
| 8.4 Linkage entries | 1, 10 |
| 8.5 Traps | 3, 6, 7, 8, 9 |
| 8.6 Host entries | 1, 3, 12 (cost) |
| 8.7 Warm-up | each step, 11 |
| 9 VM, modules and snippets | 2 (host calls), 3 (variables, snippets, E0279, state after a trap), 4, 6, 10 |
| 10 Diagnostics | the step of each code (tables above), 14 |
| 11 Public API | 6 to 9 (trap kinds), 10 |
| 12.1 Fixtures | 10 |
| 12.2 Directories | 2 to 10, 11 (audit) |
| 12.3 Existing scripts | 2, 3, 5, 6 |
| 13 Java tests | 1 to 10, 11 |
| 14 Examples and benchmarks | 11 (example), 12 |
| 15 Alternatives | 14 (kept where a chapter explains a choice) |
| 16 Later milestones | 13, 14 |
| 17 Departures | 13, 14 |
| 18 Documents | 10 (`05-17`), 13, 14 |

## Amendments during implementation

1. **Step 1: host entries take a `HostEntryState`, not the runtime.** The state a host entry reads and writes (the
   return registers, the pin stack, the roots to recount, the dirty flag and the nesting depth) is one
   package-private `HostEntryState` per VM, which `VmRuntime` owns and passes to `HostEntry.wrap`, `HostCalls` and
   the snippets. It keeps `VmRuntime` from escaping its constructor, and lets tests wrap a target without a VM.
2. **Step 1: `ColumnLayout.of(Type, Layouts)`.** The columns are computed from the element type and its layouts
   rather than from a `Layout` alone: a flattened struct's scalar names cannot tell a nested sum type's tag from a
   field named `tag`, while the type walk knows which scalar is a tag (a `TAG` column) and which a `bool` field (a
   `BOOL` column), as against a `bool` in an `int` pool slot (an `INT` column).
3. **Step 1: shapes and empty storages are resolved by `VmRuntime`.** Its linkage resolution, which already resolves
   each unit's entries, builds one `ColumnShape` per descriptor per unit, which that unit's empty storages share, and
   one immortal empty storage per `EmptyCollection` entry (a unit lists each request once). `ModuleInstaller` and
   `InstalledModule` are unchanged but for the module's root cells, which `VmInvariants` and the recount read.
4. **Step 1: `Compiler.compile` and `compileSnippet` keep their overloads without settings.** They compile with
   `CompilerSettings.PRODUCTION`; the overloads taking a `CompilerSettings` are what engines and the suite use. This
   keeps the many compiler tests unchanged.
5. **Step 1: the shape descriptor format.** `<codes>/<logical layout>/<display name>`. The codes are one per column
   in layout order: `T` tag, `Z` `bool`, `I` `int`, `F` `float`, `R` reference, and `C` a reference column whose
   values are `ColumnStorage`s (the collection flag; step 8 adds the map storage's code). The logical layout is empty
   for a scalar element; for a struct, each field with its column numbers in layout order (`{hp:0;position:1,2,3}`);
   for a sum type, an `Option` or a `Result`, each variant with its tag and fields
   (`[Some#0{0:1}|None#1{}]`).
6. **Step 2: how a collection counts in the nesting depth.** Design 1.1 says a collection counts one level and "a type
   met again through one is not counted again"; counting the longest simple path is costly in general, so the rule
   is made exact this way: `TypeContainment` splits the module's types into the strongly connected components of
   what they contain, through collections included (`TypeComponents`, Tarjan's algorithm on an explicit stack), and
   measures one component at a time, each after those its types contain. A collection is one level deeper than its
   element type, where a struct or sum type of the component being measured (one that holds the collection's holder
   in turn: recursive data) counts no level. So `struct Node { value: i32, children: List<Node> }` is two levels
   deep, and the depth of every type is finite and independent of declaration order. Cycles of values held by value
   (E0257) are still found by the walk that does not pass through collections.
7. **Step 2: interpolating a collection is E0232.** The interim rule for text forms said E0205 for `print` and
   interpolation; interpolation has always reported a part without a text form as E0232 (`cannot convert
   'List<i32>' to 'string'`), as `string(...)` does, so `collections/text/notYetPrintable` pins E0205 for `print`
   and E0232 for interpolation and `string(...)`.
8. **Step 2: the slot type of a pool of storages.** A reference pool slot's type is the nullable form of its class's
   type, but a collection type cannot be nullable: a pool of `ColumnStorage` slots takes the first collection type
   met among the variants (`Layouts`), which only its JVM class matters for. `StructBinder` finds a value holding a
   collection by its scalars' types (`CollectionType`), and `ColumnLayout` flags a column of collections by its
   scalar's JVM class (`CollectionStorage.holding`), so a pool slot of storages is flagged like a field.
9. **Step 2: module variables holding collections.** A module variable of a sum type with a collection in a variant
   (`let squad = Squad.Empty;`) already has a cell for the collection's pool slot, so `VariableEmitter` keeps a
   collection scalar in a `ReferenceCell` (cast to `ColumnStorage` when read) from step 2, as design 9 says for
   step 3's collection-typed module variables. Step 2 adds no generated-code path that runs runtime code, so it adds
   no warm-up path.
10. **Step 2: the provenance analysis without the read-only column.** No source of a read-only column exists before
    step 8, so step 2's lattice is {column, text array, other} (`ArrayProvenance.Provenance`), the column sources
    being `CompilerRuntime.COLUMN_ACCESSORS`; step 8 adds the read-only value, its sources and its rule (loads
    only). The analysis finds labels by their offsets in the code, since a class parsed without stack maps lists
    no label targets. Every array element instruction of code it cannot follow (a stack that underflows or whose
    heights differ at a join, a local outside the method's, a path off the end of the code, `jsr`, `ret`) or that no
    path reaches is a violation; code without array instructions is left to the verifier, so the audit's existing
    hand-built probes, which need not verify, keep their own violations only.
11. **Step 3: the classes of the ownership pass.** The step text's `Ownership` classifier, `PlaceResolution` and
    `Ownership` lowered nodes, and `OwnershipEmitter` are, in the code: `OwnershipFrames` (operation frames, R3's
    protections, borrow-check reads and checks), `Protections` (each operand's source and R3's decisions),
    `LastMentions` (R5), `CollectionLowering` (ownership of each value, declarations, assignments, discards, module
    variables, exits) and `ElementPlaces` (1.4's order, 2.4's resolution, `add`, `removeLast`). Lowering expresses
    every counting operation as a `RuntimeCall` of a support member (`retain`, `release`, `protect`, `depth`,
    `unwindTo`, `detach`, `reserveSlot`, `appendSlot`, the borrow checks) beside `ColumnRead`, `ColumnWrite`,
    `NewStorage` and `EmptyStorage`, so one `CollectionEmitter` emits them all; a tag read is part of its column
    read.
12. **Step 3: element places beside field places.** `ElementPlace` (a root and a path of `PlaceStep`s, fields and
    elements) is a new place for every path through an element; `FieldPlace` keeps the paths of fields only, which
    the scalar expansion already resolves, rather than being generalised. Members are a `CollectionMember` enum.
13. **Step 3: the pool and exits.** Each counted local, and each hidden owned local, has a pool slot of its own,
    never reused (`LocalSlots.reservePool`), so the cleanup handler and the exits need no liveness. `return`,
    `break` and `continue` lower to an `ExitCleanup` statement before the jump; the emitter releases what it leaves
    from the slots it knows: the whole pool for a `return`, the slots declared or owned-assigned inside the loop for
    a loop jump, each slot set to `null` after its release; then it unwinds the pin stack to the outermost frame
    depth the jump leaves.
14. **Step 3: operation frames.** A frame opens per statement, per `while` condition, per call with collection
    operands, per block value, per list-literal element and per module-variable initialiser; a protection lasts to
    the end of its frame. The locals of borrow-check reads and `held` checks are declared at the frame's start, since
    a check at the frame's end can run after the block that made the read is closed.
15. **Step 3: bindings by name.** A collection scrutinee bound by name binds an uncounted alias (`LocalKind.BINDING`,
    immutable for `Purity`), not a counted local: a scrutinee read from a `var` local or a module variable is
    protected to the end of its frame, which covers the guards and the arm, and an owned scrutinee stays held in its
    hidden local until the frame ends. Design 1.7's counted bindings come with compound scrutinees in step 4.
16. **Step 3: conservative ownership.** Reads of nested elements used as whole values, and the values of `if`,
    `match` and blocks, are retained into owned locals rather than borrowed; only reads of parameters, `let`s,
    bindings and module variables, under 2.3's rules, stay borrowed.
17. **Step 3: collection module variables.** A collection module variable's initialiser runs in its own `$init$`
    method with its own pool and frame; the module initialiser's pool leaves those initialisers out.
18. **Step 3: changing members as statements.** `list.add(x);` and the other method calls of collections are calls
    for the rule of discarded values (`StatementRule`), as the design's examples write them; `c.length;` stays
    E0206.
19. **Step 3: the recount path of the warm-up.** The warm-up reaches the host entry's dirty branch through the host
    function `warm.overflow`, which throws a `StackOverflowError` (`call depth exceeded`); `ClassInitialisationProbe`
    reaches it through its stack overflow mode. The test-only `VmInvariants.countsDirty(Vm)` lets the suite's runner
    fail a file whose ordinary trap left the counts dirty.
20. **Step 3: the size of the pool.** `CodeSizeEstimate` adds the pool's prologue and cleanup handler, and weighs
    every exit as releasing the whole pool and unwinding the pin stack, an overestimate for loop jumps. The local
    slots need no change: `ModuleSizeCheck` already counts every declared local once, pool slots included.
21. **Step 3: tests not written as the step lists them.** E0279 for a struct holding a list has no script, since no
    such value can be built before step 4 (E0251); `CheckerTest` pins E0251 instead. `RegisterDisciplineTest` gains
    no case: the suite checks the register discipline of every generated class, collection code included.
22. **Step 4: `CompoundOwnership`.** The ownership of compound values is one lowering class beside
    `CollectionLowering`. An owned value taken apart has each collection scalar either a read of an owned hidden
    local that a frame releases unless a store moves it out, or the empty storage or `null`, never counted; a
    borrowed one is retained into such a local (`retainBorrowed`), a call's result moved into them (`adoptResult`).
    Declarations and result locals take an owned value and clear its owners (`initialise`); a whole assignment reads
    the old collection scalars, stores, clears, then releases them (`replace`, 5.4 rule 3); a `return` moves them
    into hidden locals (`movedOut`). A compound local of a counted kind holds counted references when its type holds
    a collection: its collection scalars, which take its kind, are pool slots released at its last mention.
23. **Step 4: field reads.** A field of a variable, at any depth, is borrowed from that variable: `Protections`
    takes the source of a field read from the variable at its root, so it is protected and checked as the variable
    is. A field of an element (`bags[0].items`) reads only that field's columns at the checked index
    (`CollectionLowering.readFields`), and retains its collections before the read's frame ends, as a whole element
    read does. A field of any other compound value is a slice of the value owned: the frame releases the other
    fields' collections when it ends. `OwnershipFrames.closeExpansion` passes the owned locals its result reads to
    the enclosing frame, so that a value read out of an operation outlives the operation's frame.
24. **Step 4: counted bindings.** Amendment 15's `LocalKind.BINDING` is removed: a pattern binding is a `let`
    local, counted when its type is a collection, its collection scalars when compound. `MatchEmitter` retains each
    counted binding scalar as it stores it at a leaf, and releases them when the arm's guard is `false`; the arm's
    body releases them after their last mention (`LastMentions` takes the arm's bindings, and releases one the body
    never mentions before its first statement). `CleanupHandlerEmitter` gives the counted binding scalars of every
    lowered `match` pool slots and releases them at loop exits; `CodeSizeEstimate` weighs the retains and the
    releases of a failed guard, and `ModuleSizeCheck` the runtime methods they call.
25. **Step 4: the frame of a scrutinee.** Each `match` and `if let` opens a frame around its scrutinee. Once the
    scrutinee is stored, `OwnershipFrames.takeChoice` takes the frame's owned values and protection depth, which the
    choice (`choiceStatements`) releases and unwinds at the start of each reached arm's body and of the failed path,
    after the bindings are made; an `if let` without `else` whose match can fail gets a block that runs only the
    choice. Each guard is lowered in a frame of its own. A scrutinee read from a `var` local or a module variable is
    protected when any arm has a guard, not only one with an effect (design 2.6): a guard's effects are not
    analysed. This ends amendment 15's protection of collection scrutinees to the end of their frame.
26. **Step 4: results of `get`, `removeLast` and branches.** `optionResults` makes uncounted hidden locals. `get`
    retains the element's collections straight into owned locals made before its operation frame, so they outlive
    it; `removeLast` reads them into its hidden results and moves them into owned locals after the removal (plan
    refinement 13). The collection result locals of a block, `if` or `match` value of a compound type are owned
    hidden locals, as a collection one is since step 3; `ResultLocals.withResults` makes the innermost frame own
    them, in place of `CollectionLowering.adopted`.
27. **Step 4: smaller changes.** `CompoundConstant.values()` replaces `literals()`: a collection field of a constant
    holding `[]` is the empty storage. `CollectionLowering.handlesCollections` and `anyCollection` look at every
    expression's type, so that a body or a call whose values only hold collections in compound values counts and
    frames them. A list literal moves the owned collections of a compound element into its columns.
28. **Step 4: tests not written as the step lists them.** A snippet declares no struct and names no module's
    (language 11.2), so E0279 for a value holding a collection is shown on `Some([1])`
    (`snippets/optionOfListSnippetValue`). Design 2.6's row for interpolation and `==` has no compound case: both
    stay rejected on values holding collections until step 9.
29. **Step 5: nodes and classes.** `Statement.ForStatement` carries an optional index `LoopName` and an element
    `LoopName`, whose `null` name is `_`. A collection loop binds to `BoundStatement.CollectionFor` and lowers to
    `BoundStatement.CollectionLoop` (the storage local, the counter, the body with the element copies first); both
    are `Looping`, so labels, exits, `NeedyNodes`, `Spiller`'s rebuild and the walkers treat them as loops. The
    lowering is a class of its own, `CollectionLoops`, owned by `CollectionLowering` beside the element reads it
    reuses (`value`, `columnRead`).
30. **Step 5: what a loop takes.** An owned value is iterated through its owner local, which the loop's frame
    releases. A borrowed value read straight from a local that only its declaration assigns (`let`, parameter, loop
    variable, hidden or owned local) is iterated through that local; any other borrowed value that R3 does not
    protect is read into an uncounted hidden `storage` local. R3's tests are `Protections.bodyChanges` (any change
    rooted at the `var` local, at any field) and `Protections.bodyHasEffect` (a store outside the function's locals,
    a call, an interpolation, a compound `==`) for a module variable. With the borrow checker on, every borrowed
    source goes through `OwnershipFrames.capture`, protected or not, so that its version is checked at the frame's
    end.
31. **Step 5: hoisting.** `CollectionLoopEmitter` finds the `ColumnRead`s of the loop's storage local at its counter
    (`hoistedColumns`), reads each column accessor once into a slot it reserves (`LocalSlots.reserve`), before the
    length, and registers them in `EmissionContext` (`hoistColumns`, `restoreColumns`), so that
    `CollectionEmitter.emitColumnRead` loads the hoisted column in place of the accessor call. Only the element's
    scalars the lowered body reads are copied, a lowered `match`'s scrutinee included. `CodeSizeEstimate` weighs a
    loop as 40 bytes and each hoisted column as 16; `ModuleSizeCheck` counts two slots per loop and one per hoisted
    column, and the counter's `LocalVariableTable` entry.
32. **Step 5: ranges.** `for i, j in 0..3` is E0287 `a range has one loop variable`, reported by the binder, so
    `syntax/forTwoVariables.script` (E0102) moves to `loops/rangeHasOneVariable.script`, which is where the step's
    E0287 script lives, rather than in `collections/iteration/`. A range loop whose variable is `_` counts with a
    hidden local named `index`.
33. **Step 5: W0007.** The message's second argument is the changed place, written as its root, its fields and the
    source text of its indices (`values[i]`, `bag.items`). Two indices are the same when they are the same integer
    literal or the same local that only its declaration assigns; a `var` local index is never the same. The changes
    compared are assignments (local and module variable), compound assignments, field and element stores, and
    changing methods; a change through a called function is not seen. Nested loops over the same place find the
    same change, so it is reported once per place and change (`DiagnosticBag.reportOnce`).
34. **Step 5: tests not written as the step lists them.** The suite allows nothing after `expect trap`, so
    `traps/trapInProtectedLoop` ends at its trap, whose exact counts and pin stack the runner checks; a later change
    of the list's length is `CountErrorTest.anErrorInsideAProtectedLoopLeavesCountsNeverTooLow`, after an `Error`.
    `RegisterDisciplineTest` gains no case: the suite checks the discipline on every class it compiles, and
    `collections/iteration/returnStructFromProtectedLoop` returns a struct out of a protected loop and a nested
    loop. Design 3.3's `removeAt(i)` case waits for `removeAt` (step 7); `CheckerTest` shows W0007 for
    `removeLast`.
