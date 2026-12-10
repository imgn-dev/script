# Milestone 5: Collections and data layout — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"). It has 13 steps. Each step is delegated to one
implementation agent, which reads the sections of this plan before "Steps" and its own step, and nothing else of this
plan. It works in the worktree `.claude/worktrees/milestone-5` on the branch `milestone-5`, and ends with
`./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what now
works (Conventional Commits, subject only, no attribution lines). Steps run one at a time, in order; each builds on the
commits before it.

**What every agent reads before its step:** `docs/PROJECT_BRIEF.md` ("How a run works", "Code readability",
"Testing"), the root `CLAUDE.md`, the sections of this plan before "Steps", the design sections its step lists, the
indexes `docs/design/README.md` and `docs/language/README.md`, the chapters its step lists, and
`script/src/test/scripts/README.md`. The chapters of `docs/design/` and `docs/language/` are drafts of record for M5:
where they disagree with `design.md`, `design.md` wins (steps 12 and 13 rewrite them).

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
- **Counting discipline** (design 2.3, 13). Every runtime method and emitted sequence follows R8's order (allocate
  before changing, retain or copy before storing, publish before releasing, record a pin-stack entry before the
  increment it undoes, pop before undoing). Every collection scalar a step makes flow is classified owned or borrowed
  and meets the coverage rule (2.3) by the row of 2.6 for its construct. Nothing is placed between a call and the reads
  of its return registers: no release, protection or unwinding (design 16, M4 7.4); `RegisterDiscipline` checks it.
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
  every path (normal and each branch) in the same commit. The names are design 8.2's; a renamed member is recorded as
  an amendment, since design 8.2 and `docs/design/05-04-compiler-runtime-allowlist.md` follow it. No test class may
  live in the `support` package. Runtime methods that generated code calls are static or final and small, except the
  allocating ones and a release reaching 0 holders, which are out of line (design 8.1).
- **Sandbox.** Every generated class of the suite is verified (`ClassFile.verify`), audited (`SandboxAudit`) and
  checked by `RegisterDiscipline` by the runner; a step adds adversarial `SandboxAuditTest` cases for each kind of
  reference it admits.
- **Warm-up.** A step that adds a generated-code path adds it to `RuntimeWarmUp`'s module text and to
  `ClassInitialisationProbe` (run deep in its recursion), each marked with a comment `// warm-up: <path>`, and adds the
  path's name to a list `MILESTONE_5_PATHS` in `WarmUpCoverageTest` (created by step 1), which checks the markers.
  The paths of each step are named in it. `WarmUpCoverageTest` must stay green: a failure means a missing path.
- **Code size.** A step that adds a lowered node or a generated method gives it a weight in `ModuleSizeCheck` and
  `CodeSizeEstimate` (design 5.4) and checks the weight against real classes in `ModuleSizeCheckTest`.
- **Concurrency of tests.** Test classes run concurrently; a test class must not depend on state another changes. The
  runtime's test hooks (`RuntimeHooks`, step 1) act only on the thread that installed them.
- **Script tests:** one behaviour per file, a lower-camel-case name that is a valid module name, at least one
  expectation, under the directories of design 12.2 (`collections/...`, `java/hostarrays/`, `traps/`). A test of a
  valid program runs and prints. A new directive or fixture is documented in the suite README (fixture classes and
  records get a table row: `ScriptSuiteCoverageTest` checks) and tested in `TestScriptParserTest`.
- **Documents.** Each step updates `docs/DIAGNOSTICS.md` and the suite README for what it adds. The chapters of
  `docs/language/` and `docs/design/` are rewritten in steps 12 and 13, except `docs/design/05-17-host-arrays.md`,
  written with its feature in step 8. Code comments and Javadoc are kept accurate in every step.

## Order of the steps

The order puts the risk first and keeps value semantics sound at the end of every step:

1. **Counting, part 1** (step 1): the storages, the pin stack, the recount and both checkers, before any rule.
2. **Types and the audit** (step 2): `Array` and `List` as types, with no way to make a value, so nothing needs
   counting; the audit's provenance analysis, so that generated code may index columns.
3. **Counting, part 2** (step 3): values, element access, the first members, ownership and stores for every construct
   but collection loops. No loop iterates a collection and nothing pins or lends, so copy-on-write alone keeps values
   independent.
4. **Counting, part 3** (step 4): loops of every form, pins, loans, live loops, replacement checks, cleanup handlers.
5. Then features on that base: the other list members (5), maps (6), equality and text forms (7), host arrays (8);
   then the allocation tests (9), the example (10), the benchmarks (11) and the documents (12, 13).

A construct whose rules come in a later step is rejected until then by an existing diagnostic (E0237, E0228, E0230,
E0202, E0205, E0102), never compiled half-way; "Interim rules" lists each.

## Diagnostic codes

New codes, each with its constant, template and step:

- **E0116** `LITERAL_FORMS_MIXED`, step 6: `a literal cannot mix list elements and map entries`.
- **E0283** `INVALID_MAP_KEY`, step 6: `'%s' cannot be a map key: keys are i32, f32, bool, string, string?, and
  structs and sum types made only of those`.
- **E0284** `CHANGE_NEEDS_PLACE`, steps 3 and 4: `%s, so it needs a variable or field that can be assigned`, with
  `'add' changes its collection` (the method's name; step 3) or `'for var' changes the elements it iterates` (step 4).
- **E0285** `CHANGED_DURING_FOR_VAR`, step 4: `cannot %s '%s' while a 'for var' loop iterates it`, with `change the
  length of` or `assign`.
- **E0286** `HOST_ARRAY_ASSIGNED`, step 8: `'%s' is a host array: its elements can be changed, but not the array
  itself`.
- **E0287** `WRONG_LOOP_VARIABLES`, steps 4 and 6: `%s`, one of `a range has one loop variable`, `'var' applies to the
  element: write 'for i, var e in c'`, `a range's variable cannot be 'var'` (step 4), `a map is iterated with two
  variables: 'for key, value in map'` (step 6).
- **E0288** `NOT_INDEXABLE`, step 3: `cannot index a value of type '%s'`.
- **E0289** `ALIAS_WRITTEN_AFTER_READ`, step 4: `'%s' is written in an operand after '%s', which its loop iterates, was
  read: compute that operand in a 'let' first`.
- **W0007** `SNAPSHOT_LOOP_CHANGED`, step 4: `the loop iterates the value '%s' had when it began, and its body changes
  '%s': write 'for var' to change elements in place`.

Changed codes, each in the step named, with the scripts that pin it:

- **E0216** (step 3): template `cannot %s '%s' because %s`; `assign to` keeps every existing message, `change` serves
  changing methods and element places (`cannot change 'items' because it is a 'let' variable`).
- **E0226** (steps 3, 5): a non-empty collection literal (or `filled`) appends `: collection literals with elements are
  not constant` to the message.
- **E0228** (step 4): its description in `docs/DIAGNOSTICS.md` covers ranges and collections; the message is unchanged.
- **E0237** (steps 2, 6): no longer for `Array` and `List` (step 2), then `Map` (step 6).
- **E0257**, **E0259** (step 2): no cycle through a collection; a collection counts one nesting level, and a type met
  again through one is not counted again.
- **E0262** (steps 3, 5): literals, then `filled`, without an expected type.
- **E0277** (steps 2, 6): `'List' takes one type argument, found 0`; `'Map' takes two type arguments, found 1`.
- **E0279** (step 3): collections, and compound values holding them.
- **E0280** (step 2): template `'()' can only be a type argument of 'Option' or 'Result'`.

Reused: E0111 (`[` in a pattern), E0202 (`==` on collections without element `==`), E0204, E0205 and E0232 (no text
form), E0210 (element, key and index types, invariance, patterns on collections), E0230 (unknown members,
`removeWhere` and `sort` included).

## Trap kinds

- `INDEX_OUT_OF_BOUNDS` (extended), step 3: `c[i]` outside `0..length`; `insert`, `removeAt`, `swapRemove` in step 5.
- `COLLECTION_MODIFIED_DURING_ITERATION` and `COLLECTION_BORROWED` (new), step 4: a length change or replacement of a
  pinned collection; a change of a lent collection, or a `for var` over it.
- `INVALID_ARGUMENT` (extended) and `COLLECTION_TOO_LARGE` (new), step 5: `filled` with a negative length;
  `List.filled(2147483640, 0)` (and maps beyond 2^29 entries in step 6, tested from Java).
- `KEY_NOT_FOUND` (new), step 6: `m[k]` read, or updated with `op=` or through a field.
- `CALL_DEPTH_EXCEEDED` (extended), step 7: `==` or the text form of data nested deeper than the call depth.

Runtime checks that raise a kind are written in the step that adds the kind: step 1's storages have the `pins` and
`lends` counters but no check on them, step 4 adds every such check, step 5 the maximum length.

## Interim rules

Rules whose meaning changes from step to step. The files named assert the rule in force; the step that ends a rule
changes or deletes them.

- **Counts after a trap.** Steps 1–3: every throwable leaving a host entry marks the VM's counts dirty (there are no
  cleanup handlers yet), and the next outermost host entry recounts; the `traps/` files of step 3 run under
  `VmInvariants` (refinement 4). From step 4: only a throwable that is not a `ScriptTrap`, and the `call depth
  exceeded` trap made from a `StackOverflowError`, marks them dirty (design 8.6; `CountErrorTest`).
- **`Map`.** Steps 1–5: E0237, as today (`collections/types/mapNotYetSupported`, added in step 2, deleted in step 6).
- **Map literals.** Steps 3–5: `[k: v]` and `[:]` are not parsed, E0102 at the `:`
  (`collections/literals/mapLiteralNotYet`, added in step 3, deleted in step 6).
- **Loops over collections.** Steps 2–3: E0228 with M1's message, and `for var` is E0102
  (`collections/iteration/notYetIterable`, added in step 2, deleted in step 4; `loops/forVarNotYetSupported`).
- **Members.** Steps 3–4: `length`, `[]`, `get`, `add` and `removeLast` only; the others are E0230
  (`collections/lists/removeAtNotYet`, added in step 3, deleted in step 5).
- **`==`, `!=` and text forms.** Steps 3–6: E0202 for `==` on collections and on structs holding them, E0205 for
  `print` and interpolation (`collections/equality/notYetComparable`, `collections/text/notYetPrintable`, added in
  step 3, deleted in step 7).
- **Replacement checks.** Step 3 emits none: nothing can be pinned or lent before step 4.

## Where the plan refines the design

Each refinement is decided in the step named; steps 12 and 13 carry them into the chapters.

1. **The three counting steps** are steps 1, 3 and 4, with step 2 (types and audit) between the first two. Design 13
   puts "exits" in the third: releases at `return`, `break` and `continue` out of blocks, functions and M1 loops come
   in step 3, since counts cannot be exact without them; step 4 adds the pin-stack exits of collection loops.
2. **Pins, loans and replacement checks** all come in step 4 (`PinStack.pin`, the loan branch of `protect`,
   `requireReplaceable`, the `lends` test of `isShared` and `detach`, the `pins`/`lends` checks of every
   length-changing method), with their two trap kinds.
3. **Interim dirty counts** (steps 1–3): see "Interim rules". Step 4's cleanup handlers end it.
4. **`VmInvariants` on dirty counts.** After a host call that leaves the counts dirty (a JVM `Error`, `call depth
   exceeded`, and in steps 1–3 any trap), `VmInvariants` checks that no mortal storage's `holders` is below its
   recount (never too low), with `pins`, `lends`, the empty pin stack, empty storages and acyclicity exact; the next
   host entry recounts, after which the exact check applies. Design 13's exact check cannot hold between an `Error`
   and the recount.
5. **Test hooks** (design 13: copy counts, injected errors) are one main-code class, `support.RuntimeHooks`: a static
   field that is `null` in production (one null test at each hook point, no static initialiser), not on the
   allowlist, whose installed hook acts only on the thread that installed it, so concurrent test classes are
   unaffected. It also holds the test-only maximum length (step 5) and map size (step 6).
6. **The borrow-check switch** is `ApiAccess.Factory.enableBorrowChecks(Engine.Builder)`, kept in `EngineState` and
   passed to every compilation of the engine (modules, snippets, background compilation) as a `CompilerSettings`
   record. Design 13's exemption applies to recording: a borrowed reference read from a storage that a `for var` of
   the same function pins, or that a live loop reads, is not checked; alias writes still advance versions.
7. **`OwnershipTest`'s running checks** (design 13, "after each statement") are made at host-call granularity: each
   statement of interest ends a snippet section or an exported-function call, after which `VmInvariants` runs, while
   the borrow checker covers the points between. Counted locals are invisible to a recount from the roots, and no
   collection can cross to Java to be inspected mid-call.
8. **Members by step:** `length`, `[]`, `get`, `add`, `removeLast` in step 3; `filled`, `toList`, `toArray`,
   `insert`, `removeAt`, `swapRemove`, `clear` in step 5; the map members in step 6.
9. **`MapStorage`** is written in step 6 with maps, on step 1's counting code, rather than in step 1.
10. **Message wordings** the design leaves open: E0216's template, E0226's suffix (lists above).
11. **Warm-up markers** are written in each step, not at the end as in M4.

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. "Internal"
packages are under `be.imgn.script.internal`; `support` is `internal.runtime.support`. Sizes count changed lines,
tests included.

### Step 1 — Storages, counts, the pin stack and the checkers (counting, part 1; about 3,000 lines)

**Goal.** The runtime of array and list storage with exact holder counts, immortal storages, copy and release, the
pin stack with counting protections, the recount, and the two test-only checkers wired into the script suite: all
before any counting rule. No language change; scripts cannot make a collection yet.

**For scripts and hosts.** Nothing visible. Every file of the suite now runs under `VmInvariants` and with the borrow
checker compiled in (both vacuous until step 3).

**Design:** 2.2, 2.3 (R1's retain, R2's order, R3's counting `protect`, R6, R7, R8, the invariant, dirty counts and
the recount), 2.4 (`detach`), 3.2 (`depth`, `protect` counting only, `unwindTo`, host entries), 4.1, 4.2 (`ColumnShape`,
`ColumnStorage`), 4.3 (growth, `reserveSlot`/`appendSlot`/`insertSlot`, removals, `clear`; no maximum yet), 8.1, 8.2
(the `ColumnStorage`, `PinStack` and `BorrowChecks` rows that exist in this step), 8.4 (pin stack, collection shape,
empty collection), 8.6 (with interim rule "Counts after a trap", steps 1–3), 13 (`VmInvariants`, borrow checker,
`ColumnStorageTest`, `PinStackTest`, `CountErrorTest`). **Read:** `docs/design/04-data-layout.md` (4.2, 4.3 drafts),
`05-02-generated-code-and-vm-state.md`, `05-04-compiler-runtime-allowlist.md`, `05-06-traps.md`, `06-testing.md`.

**Classes.**

- `internal.layout`: `ColumnKind { TAG, BOOL, INT, FLOAT, REFERENCE }` and `ColumnLayout`, built from a `Layout`: per
  scalar its column kind (4.1: a tag `TAG`, a `bool` field `BOOL`, an `int` pool slot `INT`), its number within its
  kind, which reference columns hold collections (none can before step 2), and `descriptor()`, the shape descriptor
  string of 8.4 (kinds, collection flags, logical layout from `LayoutDescription`), deterministic.
- `support.ColumnShape` (immutable; built from a descriptor at installation), `support.ColumnStorage` (fields of 4.2:
  `length`, `capacity`, `holders`, `pins`, `lends`, `immortal`, `version`, `next`, one column array per kind;
  `create`, `length`, the five column accessors, `checkIndex` (existing `index out of bounds` trap), `checkInsertIndex`,
  `isShared` (`holders > 1` for now), `detach`, `reserveSlot`, `appendSlot`, `insertSlot`, `removeAt`, `swapRemove`,
  `removeLast`, `clear`, static `retain` and `release`, a release of 0 holders walking nested collections with the
  `next` work list; neutral values in every vacated entry), `support.PinStack` (`depth`, `protect(ColumnStorage)`
  counting only, `unwindTo`; arrays doubled on first reaching a depth), `support.BorrowChecks` (`read` returns the
  storage's version, `check(storage, version, readLine, useLine)` throws an `AssertionError` naming both lines unless
  the storage is still held (`holders > 0` or immortal) at that version, `changed` advances it), and
  `support.RuntimeHooks` (refinement 5).
- `internal.runtime.VmCounts`: the recount of 2.3 from a VM's roots (installed units' `ReferenceCell`s holding
  storages), explicit work list, immortal storages left as they are, entries beyond each length neutralised.
- `VmRuntime`: one `PinStack` per VM; a dirty flag; the host-entry nesting depth, so that the outermost entry
  recounts when dirty; resolution of the new requests. `internal.compiler.LinkageRequest` gains `PinStack()`,
  `CollectionShape(String descriptor)` and `EmptyCollection(String descriptor)`; `ModuleInstaller` and
  `InstalledModule` build each installation's shapes and immortal empty storages (one per descriptor per installed
  unit); `codegen.RuntimeReferences` gains their constant loads.
- `HostEntry.wrap` gains the pin stack (8.6): records the depth on entry (`foldArguments` reading `depth()`), unwinds
  to it in the existing throwable handler, marks the counts dirty (interim: for every throwable), and recounts at the
  outermost entry when dirty. Every caller passes its VM's runtime.
- `CompilerRuntime`: the members above (not `RuntimeHooks`, `VmCounts`), operand classes; `RuntimeWarmUp` calls each
  directly on every path. Warm-up path `recount`: the warm-up's existing trapping paths now mark the counts dirty, so
  a call after one of them runs the recount; it is marked as such and `MILESTONE_5_PATHS` is created with it.
- Borrow-check switch (refinement 6): `ApiAccess.Factory.enableBorrowChecks`, `ApiFactory`, `EngineState`,
  `Compiler.compile`/`compileSnippet` and `SnippetCompiler` take a `CompilerSettings` record; `Lowerer` receives it
  (it emits nothing until step 3).
- Tests: `testsuite.TestEngines` turns the borrow checker on for every engine it builds; `StandardTestHost` calls
  `VmInvariants.check(vm)` after every host call of a file (module load, snippet section, traps included) and fails
  the file with the storage's path from its root.

**Tests.**

- `internal.runtime.ColumnStorageTest` (new): `create` per column kind; growth to 8 then doubling; reservation then
  publication (`reserveSlot`, column writes, `appendSlot`; `insertSlot` shifting); `removeAt`, `swapRemove`,
  `removeLast` and `clear` shifting and writing neutral values per kind, never shrinking; `detach` keeping the capacity
  and retaining collection entries, the original released after the copy is published; `retain`/`release` counts;
  immortal storages (the empty storage, and one saturated by retains: more releases than retains leave both
  immortal); a release reaching 0 releasing nested collections iteratively along a chain of a million levels.
- `internal.runtime.PinStackTest` (new; extended in step 4): depth, counting protections, `unwindTo` popping then
  undoing, a protection that was the last holder releasing the contents, idempotent exits, growth; a host entry
  unwinding after a trap, and nested host entries undoing only their own entries.
- `internal.runtime.VmCountsTest` (new): shared storages, deep chains, immortal storages untouched, unpublished
  entries neutralised.
- `internal.runtime.CountErrorTest` (new; extended in steps 3 and 4): an `Error` injected through `RuntimeHooks` at
  each call and allocation of `detach`, growth, `retain`, `release`, `protect` and `unwindTo` leaves storages
  consistent and counts never too low; a host entry marks the counts dirty and the next one recounts.
- `internal.runtime.BorrowChecksTest` (new): held, released and changed storages; the error names both lines.
- `internal.runtime.VmInvariants` (test code, public final) and `VmInvariantsTest`: design 13's checks with refinement
  4, on hand-built states (a wrong count named by its path, a storage reaching itself, a non-empty pin stack, a dirty
  state never too low passing, then exact after a recount).
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `ReturnRegistersTest` (host entries still clear registers),
  `VmRuntimeTest` (the new requests resolve per VM; empty storages are immortal, one per descriptor per
  installation), `SandboxAuditTest` (a generated class calling `RuntimeHooks` or `VmCounts` is rejected),
  `layout.LayoutTest` (`ColumnLayout` kinds, numbers and descriptors for M4's struct, sum-type and vector layouts).

**Documents.** None beyond Javadoc.

**Done when** the whole suite runs under `VmInvariants` and the borrow-check switch, and every runtime method
generated code will call in steps 3 and 4 (except pins and loans) exists, is listed and warmed up.

### Step 2 — Collection types and the column audit (about 1,800 lines)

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
  collection as one nesting level, a type met again through one not counted again (E0259).
- `internal.layout.Layouts`: a collection type is one `REFERENCE` scalar whose JVM class is `ColumnStorage`, in the
  reference pool of that class in sum types (M4 7.1); `ColumnLayout` flags collection columns. `codegen.JvmTypes`
  maps the types to `ColumnStorage`.
- `internal.patterns`: a collection column has no constructors (as an `f32` column without literals); only a name and
  `_` cover it; any other pattern on it is E0210 and `[` is E0111 (`PatternParser`, `PatternBinder`).
- `internal.runtime.HostCalls` (and `vm.function`/`vm.call`): refuse signatures holding a collection, directly or in a
  struct, naming the function and the type, as for sum types.
- `internal.runtime.SandboxAudit`: the forward, flow-sensitive provenance analysis of 8.3 over each method's control
  flow, for the operand stack and the locals, on {column, read-only column, text array, other}; array instructions
  admitted only as 8.3 says (`removedColumn`, `hashColumn` and `indexColumn` are added to the read-only sources in
  step 6). The existing interpolation `String[]` passes as a text array.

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
  `names/laterTypeName` (E0277 per 12.3).

**Diagnostics:** E0277, E0280, E0237, E0257, E0259 changed (tables above). **Documents.** `docs/DIAGNOSTICS.md` for
those; the suite README's layout paragraph names `collections/`.

**Done when** collection types are complete except maps, no value of one can be made, and the audit admits column
accesses only by provenance.

### Step 3 — Arrays and lists as values (counting, part 2; about 5,000 lines)

**Goal.** Scripts make arrays and lists, read and write their elements, and store them anywhere a value goes, with
exact holder counts and copy-on-write: the ownership classification of design 2.3 and its rules for every construct
of 2.6 except collection loops and alias writes. The largest step: its core is the lowering.

**For scripts and hosts.** List literals (`[1, 2]`, `[]`, an `Array` through its expected type); `length`, `c[i]`,
`c.get(i)`, `c[i] = v`, `c[i] op= v`, `c[i].f = v` at any depth, `list.add(v)`, `list.removeLast()`; collections in
locals, parameters, returns, module variables, struct fields, variants, `Option` and `Result`, nested collections,
pattern bindings, snippets (not as their value); every element type of 1.1 stored as columns (structs flattened, sum
types as tag and pools, zero-scalar types without columns). Iteration over a collection stays E0228 (interim).

**Design:** 1.1, 1.2 (list literals, `[]`, expected types, constants), 1.3 (the members above), 1.4, 1.7 (counted
bindings), 2.1, 2.2, 2.3 (R1 to R5, with R2 and R3 as for unpinned storages), 2.4 (place resolution), 2.5, 2.6 (every
row but loops, alias writes and loop exits), 3.3 (the cases without loops), 4.1, 4.3 (`add`'s publication order,
`removeLast`), 5.1, 5.4 (rules 1, 2, 3 without the replacement check, 4, 7), 8.2 (members used), 8.7 (paths below),
9, 10, 12.2, 12.3 (`java/sandbox/arrayIndexing`), 13 (`OwnershipTest`, `CopyCountTest`, borrow-checker emission,
`CollectionBytecodeTest` column reads). **Read:** `docs/language/05-declarations.md` (5.1, 5.2, 5.6),
`06-expressions.md` (6.1, 6.7), `07-statements.md`, `09-collections.md` (draft), `11-scopes-snippets-and-modules.md`
(11.2); `docs/design/03-01-pipeline-lexer-and-parser.md`, `03-03-binder-and-checker.md`, `03-04-lowering.md`,
`03-05-emitter.md`, `04-data-layout.md`, `05-05-calls.md`.

**Classes.**

- `internal.syntax`: `Expression.ListLiteral` and `Expression.IndexExpression` (postfix `[` at precedence 13 in
  `ExpressionParser`; a literal is a primary expression, usable in a head without parentheses); `SyntaxPrinter`.
- `internal.semantics`: a `CollectionBinder` for literals (expected types and the first-element inference of 1.2,
  E0262 on the literal), indexing (E0288, `i32` indices), and members (`MemberResolver` routes collection receivers to
  it; E0230 for the others); new bound nodes in a sealed group `BoundExpression.CollectionExpression` (literal,
  empty literal, element read, member call); places generalise `FieldPlace`'s path to field and element steps
  (`PlaceStep`), with `AssignmentBinder` and `StatementBinder` binding element places, `op=` and changing methods
  (E0216 with its new template, E0284); `ConstantBinder`/`ConstantFolder` accept `[]` as a constant and field default
  (E0226 suffix for non-empty literals); `SnippetBinder` reports E0279 for collection values; expected types flow
  into elements, `add`'s argument and `c[i] = v`.
- `internal.lowering`: the ownership pass inside the one lowering walk (5.4): an `Ownership` classifier (owned or
  borrowed per collection scalar, 2.3), `LastMentions` (R5's release points), `Protections` (R3's decisions, the
  `var`-local change set shared with W0007 in step 4), place resolution per 1.4's order and 2.4; `Purity` treats element
  reads as impure (rule 1); `ResultLocals`, `MatchLowering` (scrutinee protection ending at the arm's choice, counted
  bindings), `RegisterTransfers` (register reads moved into counted hidden locals) and `StatementScopes` follow 2.6;
  `return`, `break` and `continue` release what they leave (refinement 1); new lowered nodes `ColumnRead`,
  `ColumnWrite`, `PlaceResolution` and `Ownership`; with the borrow-check setting, `BorrowChecks.read` at each
  borrowed read and `check` at its last use, `changed` after each in-place change.
- `internal.codegen`: a `CollectionEmitter` (column fetch and `checkIndex` of 5.1, `emitTagRead`, `checkcast` on
  reference columns only, place resolution with detach published before the release, `add` as reserve, column
  writes, `appendSlot`); an `OwnershipEmitter` (retain, move setting the source to `null`, `release` storing its `null`
  result, `protect`, `depth`, `unwindTo`); `VariableEmitter` cells per collection scalar (`ReferenceCell`);
  `ModuleSizeCheck`/`CodeSizeEstimate` weights.
- `support`: nothing new beyond step 1, except what the step finds missing (an amendment).
- Warm-up paths: `collection-literal`, `element-access`, `collection-change`, `copy-on-write`, `protected-argument`,
  `nested-release`, `collection-module-variable` (a list, an array of `i32`, of `string`, of a struct with a `bool`, a
  sum type and a nested collection).

**Tests.**

- `ParserTest` (literals, indexing, precedence); `CheckerTest` (expected types in every position of 1.2, places,
  E0216/E0284/E0288); `LowererTest` and `LoweringInvariantTest` (new nodes).
- `internal.lowering.OwnershipTest` (new; extended in step 4): lowered trees of each 2.6 construct carry the right
  ownership nodes; running programs for each construct and each loop-free case of 3.3 keep exact counts (refinement
  7), `return` from inside an argument and a construction included.
- `internal.runtime.CopyCountTest` (new; extended in steps 4 and 6): through `RuntimeHooks`, a module-variable list
  changed every frame by a function that reads it into `let`s whose last mention precedes the change and passes it
  to functions is never copied; the same with a local mentioned after the change, one copy per frame.
- `CountErrorTest`: an `Error` between `reserveSlot` and `appendSlot` leaves the element unseen and neutralised after
  the recount; after an `Error` and a recount, `add` on a module variable holding `[]` detaches the empty storage, and
  a fresh `[]` and a field default are still empty.
- `internal.codegen.CollectionBytecodeTest` (new; extended in step 4): reads with `checkcast` only on reference
  columns, tag reads masked, no `BorrowChecks` reference in a class compiled without the setting, `read`/`check` pairs
  with it; `RegisterDisciplineTest`: no release between a register write and its reads; `ModuleSizeCheckTest`.
- Scripts:
  - `collections/literals/`: literals, `[]`, an `Array` literal, expected types in each position of 1.2 (variables,
    arguments, fields, returns, `add`, `[]=`, nested literals), first-element inference, E0262 (incl. all `never`),
    `[]` as field default and constant, E0226, `[]` stored and released ten million times staying empty,
    `mapLiteralNotYet` (interim).
  - `collections/arrays/`, `collections/lists/`: each member of this step on scalar, string, struct, sum-type,
    zero-scalar and nested element types; bounds traps; `get` and `removeLast` on empty collections; growth past
    several capacities; `removeAtNotYet` (E0230, interim).
  - `collections/values/`: value semantics through every way of storing (assignment, fields, elements, returns,
    pattern bindings); parameters keeping their value when the callee changes the module variable; 3.3's `show`,
    `Bag`, `ys[f()]`, `stack[popIndex()]`, `n.children.add(n)`, `n.children[0] = n`, `snapshot()[0]` and its variants
    (all but `for e in make()[0]`), `let y = { let t = make(); t }` and through `match` and `if let`, guards falling
    through with an owned scrutinee, `if let Some(_) = groups.get(id) { groups[id].add(x); }` on a list of lists,
    `f(log, { if c { return; } 1 })`, nested collections changed one level at a time, structs holding collections.
  - `collections/types/`: opaque elements (inferred), collections in `Option`, `Result`, fields and variants.
  - `collections/equality/notYetComparable`, `collections/text/notYetPrintable` (interim).
  - `traps/`: `index out of bounds` for a read, a write and `op=`; `modulevariables/` and `snippets/`: collection
    module variables, collections in snippets, E0279.
  - `java/sandbox/arrayIndexing`: `heroes[0]` is E0288 (`cannot index a value of type '<opaque ...Hero[]>'`).

**Diagnostics:** E0284 (first form), E0288; E0216, E0226, E0262, E0279 changed. **Traps:** `index out of bounds`
extended. **Documents.** `docs/DIAGNOSTICS.md`; suite README (the `collections/` directories).

**Done when** the whole suite passes under `VmInvariants` and the borrow checker, every row of 2.6 that this step's
constructs reach has a script and an `OwnershipTest` case, and production classes contain no borrow-check call.

### Step 4 — Loops, `for var`, pins, loans and cleanup handlers (counting, part 3; about 4,000 lines)

**Goal.** Every `for` form over arrays and lists, compiled to design 5.2's loop shape; `for var` aliases with pins;
live inner loops; loans; replacement checks; the cleanup handler of every method with counted locals; E0289 and the
static conflict diagnostics. Value semantics is then complete for arrays and lists.

**For scripts and hosts.** `for e in c`, `for i, e in c`, `for var e in c`, `for i, var e in c`, `_`; `collection
modified during iteration` and `collection is borrowed` traps; the n-body loop without copies.

**Design:** 1.5 (array and list forms), 2.3 (pins, loans, R5's live-loop variables), 2.4 (lent storages), 2.6 (loops,
alias writes in operands, loop exits), 3.1, 3.2 (`pin`, loans, the complete pin stack), 3.3 (loop and loan cases),
3.4, 4.3 (pinned and lent checks), 5.2, 5.4 (rules 3, 4, 5, 6), 8.2 (`pin`, `requireReplaceable`), 8.5, 8.6, 8.7
(paths below), 10, 12.2, 12.3 (`loops/`), 13 (`PinStackTest`, `CleanupHandlerTest`, `CopyCountTest`,
`CollectionBytecodeTest` loop shape, `LocalVariableTableTest`, `RegisterDisciplineTest`, `CountErrorTest`). **Read:**
`docs/language/07-statements.md`, `09-collections.md`; `docs/design/03-04-lowering.md`, `03-05-emitter.md`,
`05-06-traps.md`.

**Classes.**

- `internal.syntax`: `Statement.ForStatement` carries the loop variables of 1.5 (an optional index name, the element
  name, `var`, `_`); `Parser` parses them.
- `internal.semantics`: `StatementBinder` binds each form (E0228 for other values, E0287's range and collection
  messages, E0284/E0216 for a `for var` whose collection is not a place), the `var` alias as a place (a new
  `LocalKind`), a bound `BoundStatement.CollectionFor`; `LoopConflicts` for E0285 and W0007 (the path comparison of
  3.1 rule 7, with `Protections`' change set) and E0289 (2.6, indices and keys compared as possibly equal).
- `internal.lowering`: the lowered `CollectionLoop` (5.2: the entry reading without resolving and ending on empty, then
  resolution and `pin` root first; the live-loop identity test against enclosing pins; protection or nothing for
  immutable and owned sources; hoisting the used columns and the length; per-iteration copies of loop variables,
  retained in live loops), loop exits unwinding to the recorded depth (rule 4), replacement checks before every store
  over collection scalars (rule 3); `NeedyNodes` and `Spiller` treat the loop as needy.
- `internal.codegen`: a `CollectionLoopEmitter`; `LocalSlots` gains the method-wide pool of counted reference slots
  (rule 6); a `CleanupHandlerEmitter` (prologue setting the pool to `null`, one `java/lang/Exception` entry last in
  the table, its range excluding the handler, releasing each slot and rethrowing), used by `FunctionEmitter`, the
  module initialiser and `SnippetClassEmitter`; `LocalVariableTable` entries (`p$index` for an alias).
- `support`: `PinStack.pin`, the loan branch of `protect`, `ColumnStorage.requireReplaceable`, the `lends` test of
  `isShared` and `detach`, the pinned and lent checks of `reserveSlot`, `insertSlot`, `removeAt`, `swapRemove`,
  `removeLast` and `clear`; `Traps` and `TrapKind` gain `COLLECTION_MODIFIED_DURING_ITERATION` and
  `COLLECTION_BORROWED`. `HostEntry` marks counts dirty per 8.6 only (interim ends). `BorrowChecks` exemptions
  (refinement 6).
- Warm-up paths: `snapshot-loop`, `for-var`, `live-loop`, `loan`, `pinned-store-copy`, `trap-in-for-var` (the cleanup
  handler and the host entry's unwinding).

**Tests.**

- `ParserTest`, `CheckerTest` (forms, places, E0285/W0007 path comparisons, E0289 cases); `OwnershipTest` (loops,
  live loops, loans, exits); `PinStackTest` (pins and loans, counting against lending decided by pins, nested host
  entries: a host function that catches the trap of an inner `vm.call` leaves the outer loop's pins intact).
- `internal.codegen.CleanupHandlerTest` (new): one `Exception` entry, last, range after the prologue and excluding the
  handler; the handler releases and rethrows; pool slots hold one storage class throughout; releases and moves set
  slots to `null`; no handler without counted locals.
- `CollectionBytecodeTest`: the loop shape (columns and length hoisted, no call between head and back edge for a
  call-free body, `iinc` counter, `if_icmpge` exit, no pin-stack call over an immutable local), an alias with no
  local of its own. `LocalVariableTableTest`, `RegisterDisciplineTest` (pin-stack exits), `ModuleSizeCheckTest`.
- `CopyCountTest`: a snapshot loop whose body changes its collection copies once per loop; in `for var e in enemies`,
  passing `enemies` copies nothing, passing it in a construction or a branch value copies once per iteration.
- `CountErrorTest`: the cleanup path; an `Error` after a pin leaves `pins` exact.
- Scripts:
  - `collections/iteration/`: every form over empty and non-empty arrays and lists, `_`, index variables,
    `break`/`continue`/`return` out of nested collection loops, snapshot loops whose collection changes (rule 6),
    loop variables holding nested collections (3.3's `inner`), loops over temporaries (`for e in make()[0]`), E0228,
    E0287, W0007 (`for e in list { list.add(e); }`); `notYetIterable` deleted.
  - `collections/aliases/`: writes and whole-element assignment through aliases, nested paths, live inner loops
    (n-body), each trap of rule 3 reached directly (E0285) and through a call, E0284, E0216, E0289.
  - `collections/loans/`: 3.3's loan cases (a pinned list passed and read, written by the callee through a module
    variable, iterated by a callee's loop, changed in a callee's loop, passed inside a struct, nested collections of a
    lent list changed, loans in snippets), `total`/`damageAll`, rule 5's `nearest` and `pick`.
  - `collections/values/`: `show(v[0], { for var x in v[0] { x = 5; } 0 })` and the snapshot-loop variant;
    `for var m in squads[0].members { let snap = squads; ... }`.
  - `traps/`: both new traps with their lines; a trap inside a `for var` and inside a loan, each followed by a section
    that changes the same list's length.
  - `loops/forVarNotYetSupported` renamed `forVarOverRange` (E0287); `loops/forOverNonRange`'s comment (12.3).

**Diagnostics:** E0284 (second form), E0285, E0287 (three forms), E0289, W0007; E0228's description. **Traps:** the two
new kinds. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every case of 3.3 for arrays and lists has a script, the interim dirty marking is gone, and
`CleanupHandlerTest` and the loop-shape tests pass.

### Step 5 — The other array and list members (about 1,000 lines)

**Goal.** The rest of design 1.3 for arrays and lists, and `filled`, with the maximum length.

**For scripts and hosts.** `Array.filled(n, v)`, `List.filled(n, v)`, `array.toList()`, `list.toArray()`,
`list.insert(i, v)`, `list.removeAt(i)`, `list.swapRemove(i)`, `list.clear()`; `invalid argument` and `collection too
large` traps.

**Design:** 1.2 (`filled`, its expected types and E0262), 1.3, 2.3 (R1's `filled`), 2.4 (`toList`/`toArray` share),
3.3 (stale-index removal), 4.3 (maximum length, `insert`, removals), 7 (E0230), 8.2, 8.5, 12.2. **Read:**
`docs/language/09-collections.md`.

**Classes.** `CollectionBinder` (the members; `filled` as a static member of `Array` and `List` with E0262 and E0226);
lowering and emission of each (removals' owned results, `insert`'s reserve, writes and `insertSlot`, `toList` and
`toArray` as retains); `support.ColumnStorage` maximum length in `create`, growth and `filled` (test-only maximum
through `RuntimeHooks`); `TrapKind.COLLECTION_TOO_LARGE` and `Traps`. Warm-up path: `list-removal`.

**Tests.** `ColumnStorageTest` (maximum length, with the test-only maximum); `OwnershipTest` (removal results, `filled`
of a collection value counting `n` holders, of a pinned value copied once). Scripts: `collections/arrays/` and
`lists/` for each member on the element types of step 3, `insert` at `length`, `swapRemove` of the last element,
`clear` of nested lists; `removeAtNotYet` deleted; `collections/lists/removeWhereIsNotAMember` and
`sortIsNotAMember` (E0230); `collections/iteration/staleIndexRemoval` (W0007) and `backwardRemoval`; under `for var`,
each member's `collection modified during iteration` trap and E0285; `traps/` for `filled` with a negative and with a
too-large length.

**Diagnostics:** E0262 and E0226 for `filled`. **Traps:** `COLLECTION_TOO_LARGE`, `INVALID_ARGUMENT` extended.
**Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every array and list member of design 1.3 works on every element type.

### Step 6 — Maps (about 3,000 lines)

**Goal.** `Map<K, V>` complete: the storage of design 4.4, keys, literals, members, places, iteration, and the
generated lookup helpers.

**For scripts and hosts.** `["sword": 10]`, `[:]`, `map[key]`, `get`, `contains`, `map[key] = v`, `op=`, field writes,
`remove`, `clear`, `length`, `for k, v in m`, `for k, var v in m`; keys of scalars and of structs and sum types made
of them; `key not found` traps.

**Design:** 1.1 (`Map`, keys, E0283), 1.2 (map literals, duplicate keys, expected types of `K` and `V`), 1.3 (maps),
1.4 (map-value places), 1.5 (map forms), 2.3 to 2.6 for maps, 3.1 and 3.3 (map cases), 4.2 (`MapStorage`), 4.4, 5.2
(map loops), 5.3 (`$find$n`, `$slot$n`), 8.1 (`Floats.keyBits`, `Strings.hashNullable`), 8.2 (`MapStorage` rows,
`protect`/`pin` for maps), 8.3 (read-only columns), 8.5, 10, 12.2. **Read:** `docs/language/06-expressions.md` (6.3),
`09-collections.md`; `docs/design/03-05-emitter.md`, `05-04-compiler-runtime-allowlist.md`, `05-14-determinism.md`.

**Classes.**

- `support.MapStorage` (4.2, 4.4: insertion-ordered entry columns, `hashes`, `removed`, the open-addressing `index`,
  `firstSlot`, `reserveEntry`, `appendEntry`, `removeEntry`, `clear`, compaction and growth, `isShared`, `detach`,
  `retain`, `release`, `requireReplaceable`, counters and checks as `ColumnStorage`'s; 2^29 entries, a test-only limit
  through `RuntimeHooks`); `PinStack.pin` and `protect` overloads for maps; `Floats.keyBits`,
  `Strings.hashNullable`; `TrapKind.KEY_NOT_FOUND`. `VmCounts` and `VmInvariants` walk maps.
- `internal.semantics`: `MapType(Type keyType, Type valueType)`; `PredeclaredNames` and `TypeResolver` (E0237 ends,
  E0277, E0283); `Expression.MapLiteral` and `[:]` in `ExpressionParser` (E0116); members and places in
  `CollectionBinder`, `AssignmentBinder`; map forms of `for` (E0287's map message).
- Lowering and emission: a lowered `HelperCall`; `ModuleClassEmitter` and `SnippetClassEmitter` emit helpers as private
  static methods numbered in order of first use (5.3); `$slot$n` returns `-1 - entry`, the caller writes the value's
  columns and calls `appendEntry`; map loops hoist `removed` and skip removed entries; `ScriptStacks` leaves helper
  frames out. `SandboxAudit` gains the read-only column sources.
- Warm-up paths: `map-lookup`, `map-insertion`, `map-removal`, `map-iteration` (keys of `i32`, `string` and a struct).

**Tests.** `internal.runtime.MapStorageTest` (new): tombstones, compaction keeping order, index rebuilds, growth, the
size limit with a test-only limit, hash and identity-rule equality per scalar kind with `null`, NaN and `-0.0`.
`SandboxAuditTest`: an `iastore` into an `indexColumn` result is rejected. `ScriptStacksTest`: a trap inside `$slot$n`
reported at the script line. `CopyCountTest`: `if let Some(_) = groups.get(id) { groups[id].add(x); }` never copies,
nor traps in the body of a `for var` over `groups`. `OwnershipTest`, `CountErrorTest` (between `reserveEntry` and
`appendEntry`), `ModuleSizeCheckTest`. Scripts: `collections/maps/` (every member on scalar, string, struct and
sum-type keys and values, insertion order, replacement keeping position, removal and re-insertion, compaction after
many removals, `f32` keys with NaN and `-0.0`, `string?` keys with `null`, E0283), `collections/literals/` (map
literals, `[:]`, duplicate keys, E0116, expected types; `mapLiteralNotYet` deleted), `collections/iteration/` and
`aliases/` (map forms, E0287), `collections/values/` and `loans/` (map cases), `collections/types/`
(`mapNotYetSupported` deleted; `Map` arguments, E0277), `traps/` (`key not found` for a read, `op=` and a field
write).

**Diagnostics:** E0116, E0283, E0287 (map form); E0237, E0277 changed. **Traps:** `KEY_NOT_FOUND`. **Documents.**
`docs/DIAGNOSTICS.md`; suite README.

**Done when** maps pass every script and Java test above under `VmInvariants` and the borrow checker.

### Step 7 — Equality and text forms (about 1,500 lines)

**Goal.** `==`, `!=` and text forms of arrays, lists and maps (design 1.6), through the generated helpers
`$equals$n` and `$text$n`, with structs and sum types holding collections.

**For scripts and hosts.** `list == [1, 2]`, maps equal in any order, `print(list)`, interpolation of collections,
strings quoted and escaped; `call depth exceeded` for data nested deeper than the call depth.

**Design:** 1.6, 2.6 (interpolation and `==`), 5.3 (the two helpers, depth, R3 for a text helper that runs script
code), 8.1 (`TextForms.quoted`, `list`, `map`), 8.2, 8.5 (`CALL_DEPTH_EXCEEDED`), 10, 12.2. **Read:**
`docs/language/06-expressions.md` (6.3, 6.9, 6.10); `docs/design/03-05-emitter.md`, `05-06-traps.md`.

**Classes.** The binder of `==` and of text forms (`OperatorResolver`, the `print` and interpolation checks): defined
when the element types have them (E0202, E0205, E0232 otherwise), struct and sum-type `==` over collection fields;
lowering of both as `HelperCall`s (a text helper calling a script `toString` is a call under R3); helpers emitted per
collection type, comparing lengths then elements and stopping at the first difference, maps through `$find$n`;
`TextForms` gains `quoted`, `list` and `map`. Warm-up paths: `collection-equality`, `collection-text`.

**Tests.** `ScriptStacksTest`: a trap in a `toString` called by a text form. Scripts `collections/equality/` (per
element type: NaN, `-0.0`, strings, Java references; nested; maps in different orders; structs holding lists; E0202)
and `collections/text/` (quoting and escapes, `null` in `string?` lists, nested collections, maps in insertion order,
E0205 and E0232, a `toString` that changes the printed list through a module variable copying it, recursive data
deeper than the call depth trapping with `call depth exceeded`, followed by a section that runs); the interim files
deleted.

**Diagnostics:** E0202, E0205, E0232 for collections. **Traps:** `CALL_DEPTH_EXCEEDED` extended. **Documents.**
`docs/DIAGNOSTICS.md`.

**Done when** every collection type whose elements have `==` or a text form has them, and deep data traps cleanly
with `VmInvariants` holding after the recount.

### Step 8 — Host arrays (about 2,000 lines)

**Goal.** Host-owned columns (design 6): the engine declares a host array, each VM binds the host's primitive arrays,
and scripts read and write them in place as an always-pinned `Array<T>` global.

**For scripts and hosts.** `Engine.Builder.declareHostArray`, `Vm.hostArray`, `HostArray`, `HostColumn`; in scripts
and snippets, `particles[i].hp -= 1`, `for var p in particles`, copies, loans; E0286.

**Design:** 2.2 (host-array row), 3.1 rules 3 and 5 for host arrays, 3.3 (host-array cases), 6.1–6.4, 8.4 (host-array
entry), 9, 11, 12.1, 12.2 (`java/hostarrays/`), 13 (`HostArrayTest`), 18 (`05-17-host-arrays.md`). **Read:**
`docs/language/10-java-integration.md`, `11-scopes-snippets-and-modules.md` (11.1); `docs/design/02-public-api.md`,
`05-01-engine-and-vm.md`, `05-02-generated-code-and-vm-state.md`, `05-09-redefinition.md`,
`05-11-threading-and-snapshots.md`.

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
arrays, the snapshot compile path. `TestScriptParserTest` (the directive). `CopyCountTest`: a host array passed to a
function copies nothing. Scripts `java/hostarrays/`: reads and writes in modules and snippets, loops with and without
`var`, copies independent of later host writes, host writes seen during a loop, loans (passed, iterated without `var`,
written during the loan: trap), `setLength` and `rebind` inside a loop or a loan (`java exception` trap) and outside,
`for p in particles { particles[0].x = 1.0; }` (W0007 and a trap), E0286.

**Diagnostics:** E0286. **Documents.** `docs/design/05-17-host-arrays.md` (new, design 6 and this step's choices) and
its entry in `docs/design/README.md`; suite README (directive, fixture functions, `Particle` row);
`docs/DIAGNOSTICS.md`.

**Done when** a host's arrays are read and written in place by scripts with no copy, every refusal of 6.1 and 6.2 is
tested, and `VmInvariants` holds with host arrays as roots.

### Step 9 — Allocation tests, size weights and coverage audit (about 800 lines)

**Goal.** Prove design 2.5's allocation claims, check the size weights on real classes, and audit that the tests of
design 12.2, 13 and 8.7 are complete.

**Design:** 2.5, 5.4 (size), 8.7, 12.2, 13 (`NoAllocationTest`, `ModuleSizeCheckTest`, `CompilerLimitsTest`). **Read:**
`docs/design/06-testing.md`; `NoAllocationTest` and `AllocationProbe` as M4 left them.

**Work.**

- `NoAllocationTest`: generated code for element reads and writes, loops of every form, `get`, map lookups and updates
  of present keys contains no `new`, `newarray`, `anewarray` (but the text form's) or `multianewarray`, and no boxing
  call; measured in `AllocationProbe`'s child JVM as M4 does (with and without escape analysis, minimum of three runs):
  100,000 calls of a warmed-up function doing element reads and writes on lists of structs and sum types, `for var`,
  live and snapshot loops, loans of a pinned list, map lookups by `i32`, `string` and struct keys, `get` returning
  `Option`s, and a `swapRemove` then `add` at a steady capacity allocate less than 1 KiB in total.
- `CompilerLimitsTest` and `ModuleSizeCheckTest`: the weights of loops, ownership nodes, cleanup handlers and helpers
  against real classes, at the limits.
- `WarmUpCoverageTest`: every path of 8.7 has its markers (the steps' paths, and any missing one added now).
- A pass over design 12.2's directories and 13's test list: each named case exists; a missing one is an earlier step's
  gap, added here and recorded as an amendment.

**Documents.** Suite README checked against the tree.

**Done when** the measured allocation is below the bound and no case of 12.2 or 13 is missing.

### Step 10 — Example `particles` (about 600 lines)

**Goal.** The example of design 14 with its transcript test.

**Design:** 14 (example). **Read:** the `turrets` and `guards` examples in `script-examples`.

**Classes.** `script-examples/src/main/java/be/imgn/script/examples/particles/`: a host owning `float[]` positions and
velocities and a `boolean[]` alive flag, declared as a host array on its engine and bound in its VM; a script (a
resource, as the other examples keep theirs) integrating them each frame with `for var`, spawning bursts into a
script-owned `List` of structs merged into the host's columns through a host function, keeping a `Map<string, i32>` of
counters, and removing dead entries with a backward index loop and `swapRemove`; a `main` printing the transcript.
`ParticlesExampleTest` compares it with a golden file.

**Documents.** `script-examples/README.md` lists `particles`.

### Step 11 — Benchmarks (about 1,200 lines)

**Goal.** The benchmarks of design 14 with their Java baselines, run under M4's noise rule, recorded in
`docs/milestones/05-collections/benchmarks.md`.

**Design:** 14 (benchmarks, thresholds). **Read:** `docs/milestones/04-data-types/benchmarks.md`, `Scripts.java` and
`VectorBenchmark.java` in `script-benchmarks`.

**Classes** (`script-benchmarks/src/main/java/be/imgn/script/benchmarks/`): `StructArrayBenchmark` (`update`,
`hostUpdate`, `sum`, `scale`, `nbody`, `indexed`, `smallLoops`, with the object-per-entity Java version reported),
`ListBenchmark` (`addStructs`, with an `ArrayList` of records reported; `swapRemove`), `MapBenchmark` (`lookupInt`,
`lookupString`, `lookupStruct`, `insert`), `CopyOnWriteBenchmark`, each with the Java baseline design 14 names in the
same class; the host array of `hostUpdate` declared by the benchmark's engine.

**Run.** `./mvnw -B -pl script-benchmarks -am package -DskipTests`, then each benchmark on the built jars with
`-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`. A threshold is missed only when the lower bound of the script's 99.9% interval
divided by the upper bound of the baseline's exceeds it; an interval wider than 5% of its score reruns the pair with
`-f 5`. "0 B/op" means `gc.alloc.rate.norm` below 0.5.

**Documents.** `benchmarks.md`: machine, JDK, command lines, a table per benchmark (score, error, allocation, ratio,
threshold, verdict). A missed threshold is recorded with its numbers for the implementation review; the step does not
tune code to pass.

### Step 12 — Language reference (about 1,500 lines of documentation)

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

### Step 13 — Design documents and final check (about 1,200 lines of documentation)

**Goal.** Bring `docs/design/` up to date with M5, as design 18 lists, and verify the milestone as a whole before the
implementation review.

**Design:** 18 (design part), 16, 15 (alternatives worth keeping in the chapters). **Read:** each chapter named there.

**Documents.** `01-project-and-build.md` 1.4; `02-public-api.md`; `03-01-pipeline-lexer-and-parser.md`;
`03-03-binder-and-checker.md`; `03-04-lowering.md`; `03-05-emitter.md`; `04-data-layout.md` 4.2 and 4.3 (rewritten);
`05-01-engine-and-vm.md`; `05-02-generated-code-and-vm-state.md`; `05-04-compiler-runtime-allowlist.md` (8.2's rows
under their final names, 8.3); `05-05-calls.md`; `05-06-traps.md`; `05-07-resource-limits.md`; `05-10-snippets.md`;
`05-11-threading-and-snapshots.md`; `05-13-serialization-and-hot-reload.md`; `05-14-determinism.md`; `06-testing.md`
(the `hostarray` directive, `VmInvariants` and the borrow checker over the suite, `RuntimeHooks`, the new test
classes); the index `docs/design/README.md` (titles and milestone tags).

**Final check.**

- `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean tree; the examples' transcripts.
- The traceability table below: each design section's step is done, each refinement and amendment is in the
  documents of steps 12 and 13.
- `docs/DIAGNOSTICS.md`: every code of the tables above has its entry and its script, E0228's and E0237's examples
  updated; the suite README matches the tree (directories, directive, fixtures).
- No interim file is left (`notYet` in a file name); a sweep for stale comments and Javadoc ("not supported yet",
  "until milestone 5", E0102 for `for var`, `aastore` admitted without provenance) fixed where found.
- The root `README.md`: its "**Status:**" line says what M5 adds (arrays, lists and maps stored as columns, value
  semantics with copy-on-write, `for var`, host arrays), in the style of the line as it stands.
- `docs/MILESTONES.md` is left to the main session.

## Risks

- **Counts wrong, or a borrowed reference changed or released under its reader** (the design's three review rounds
  each found such constructs). Both checkers exist before any counting rule (step 1) and run over the whole suite from
  step 3; `OwnershipTest` covers each row of 2.6, `CopyCountTest` the copies, and 3.3's cases are scripts.
- **Step 3 is the largest step** (the lowering of every loop-free construct). Its members are limited to five; its
  tests are written construct by construct in 2.6's order; a construct the agent cannot finish stays rejected by its
  existing diagnostic and is recorded as an amendment, never half-compiled.
- **Cleanup handlers and the slot pool** (verifier failures, a slot released twice or not at all).
  `CleanupHandlerTest`, `ClassFile.verify` of every suite class, moves and releases setting slots to `null`.
- **A JVM `Error` mid-sequence** leaving counts too low or a half-written element visible. R8's order everywhere;
  `CountErrorTest` injects at each call and allocation (steps 1, 3, 4, 6); dirty counts and the recount.
- **The audit's provenance analysis** rejecting what the emitter emits, or accepting an opaque array. Written in
  step 2, before any column access; adversarial `SandboxAuditTest` cases; every suite class audited.
- **The loop shape** not compiled as a counted loop by C2. `CollectionBytecodeTest` (step 4); the `scale`, `update`
  and `nbody` thresholds (step 11).
- **Map determinism.** Insertion order; hashes decide only where a lookup looks; `MapStorageTest`.
- **Nested host entries** undoing another entry's pins. Depth recorded per entry; `PinStackTest`'s nested case.
- **Missed thresholds.** Recorded with their numbers for the implementation review, which decides between a fix and
  a documented exception.

## Traceability

| Design section | Steps |
|----------------|-------|
| 1.1 Types | 2 (`Array`, `List`), 3 (element types in use), 6 (`Map`, keys) |
| 1.2 Literals and creation | 3 (lists, `[]`, constants), 5 (`filled`), 6 (maps) |
| 1.3 Members and indexing | 3, 5 (with design 7's E0230 cases), 6 |
| 1.4 Places and evaluation order | 3, 6 |
| 1.5 `for` loops | 4, 6 (map forms) |
| 1.6 Equality and text form | 7 |
| 1.7 Patterns | 2 (analysis, E0210, E0111), 3 (counted bindings) |
| 2.1 The rule | 3, 4 |
| 2.2 Representation | 1, 2 (layout), 3 (cells, locals), 8 (host arrays) |
| 2.3 Reference counts | 1 (runtime, R6–R8, invariant, recount), 3 (R1–R5), 4 (pins, loans) |
| 2.4 Copy-on-write | 1 (`detach`), 3 (place resolution), 4 (lent), 5 (`toList`, `toArray`) |
| 2.5 What allocates | 1, 3, 9 |
| 2.6 Each construct | 3 (all but loops), 4 (loops, alias writes, loop exits), 6 (maps), 7 (`==`, interpolation) |
| 3.1 The language rules | 4; 5 (members), 8 (host arrays) |
| 3.2 Pins, loans, pin stack | 1 (`depth`, `protect`, `unwindTo`, host entries), 4 (`pin`, loans) |
| 3.3 Checked cases | 3, 4, 5, 6, 8 |
| 3.4 Why the rules hold | 4 (tests), 13 (documented) |
| 4.1 Columns | 1 (`ColumnLayout`), 3 |
| 4.2 Storage classes | 1, 6 |
| 4.3 Growth and removal | 1, 3, 4, 5 |
| 4.4 Maps | 6 |
| 5.1 Element access | 3 |
| 5.2 Loops | 4, 6 |
| 5.3 Generated helpers | 6, 7 |
| 5.4 Lowering | 3 (rules 1–4, 7), 4 (rules 3–6), 9 (size) |
| 6.1–6.4 Host arrays | 8 |
| 7 Operations that take a function | 5 (E0230), 12, 13 |
| 8.1 Support classes | 1, 6, 7 |
| 8.2 Allowlist | 1, 4, 6, 7 (each member with its step), 13 |
| 8.3 Audit | 2, 6 |
| 8.4 Linkage entries | 1, 8 |
| 8.5 Traps | 3, 4, 5, 6, 7 |
| 8.6 Host entries | 1, 4 |
| 8.7 Warm-up | each step, 9 |
| 9 VM, modules and snippets | 2 (host calls), 3 (module variables, snippets, E0279), 8 (host arrays) |
| 10 Diagnostics | the step of each code (tables above), 13 |
| 11 Public API | 4 to 7 (trap kinds), 8 |
| 12.1 Fixtures | 8 |
| 12.2 Directories | 2 to 8, 9 (audit) |
| 12.3 Existing scripts | 2, 3, 4 |
| 13 Java tests | 1, 2, 3, 4, 5, 6, 7, 8, 9 |
| 14 Examples and benchmarks | 10, 11 |
| 15 Alternatives | 13 (kept where a chapter explains a choice) |
| 16 Later milestones | 12, 13 |
| 17 Departures | 12, 13 |
| 18 Documents | 8 (`05-17`), 12, 13 |
