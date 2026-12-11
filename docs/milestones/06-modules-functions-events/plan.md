# Milestone 6: Modules, functions as values, events — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"; milestone 5's design as "M5 N.N"). It has 15
steps. Each step is delegated to one implementation agent, which reads the sections of this plan before "Steps", its
own step, and the amendments recorded under its step's number; step 13 also reads every step's warm-up paths and test
lists, and step 15 the traceability table and every amendment. It works in the worktree
`.claude/worktrees/milestone-6` on the branch `milestone-6`, and ends with `./mvnw -B clean verify` and
`./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what now works (Conventional Commits,
subject only, at most 50 characters, no body, no attribution lines); step 15 may make two, one for the language
reference and one for the design chapters with the final check. Steps run one at a time, in order; each builds on the
commits before it (`git log --oneline 650544d..HEAD` lists them).

**A step that runs out of time** stops at a green, coherent point of its own list and commits it, reporting exactly
what remains. The orchestrator then resumes **the same agent** (`SendMessage`) for a second commit of the same step,
recorded as an amendment under that step. A step is never split into a new step number: the milestone keeps its 15
steps.

**Per-module time** stays in milestone 9, as design 8 and 18 decide; the orchestrator raises this with the owner
before step 1, since it changes the milestone cut the brief describes, rather than only in the final report.

**What every agent reads before its step:** the standing brief it is given; `docs/PROJECT_BRIEF.md` ("Code
readability", and "Testing" when it adds script tests); the sections of this plan before "Steps" and its own step; the
design sections its step lists under **Design**; the chapters and classes its step lists under **Read** (each
directory of `docs/design/` and `docs/language/` has a `README.md` index); and `script/src/test/scripts/README.md`.
The chapters of `docs/design/` and `docs/language/` are drafts of record for M6: where they disagree with `design.md`,
`design.md` wins (step 15 rewrites them). Milestone 5's counting rules (R1 to R8, the coverage rule, rules 1 to
7 of M5 3.1) are in `docs/milestones/05-collections/design.md` 2.3, 2.6, 3.1, 3.2 and 5.4, which the counting steps
name.

A deviation from this plan found during implementation is recorded in a section "Amendments during implementation" at
the end of this file (the first amendment creates it), under the number of the step it concerns, and the step's text
is changed to say what was built; never made silently. A bug found in earlier code is first reproduced by a test.

## Conventions for every step

- **Git.** Work only in the worktree, on `milestone-6`. Never push, never touch `main`, never change the git identity
  (no `git config`, no author or committer flags), never use `git stash`. One commit per step, made after the full
  build passes. In any `rm`, write literal absolute paths.
- **Tests first.** Write the tests of a behaviour (Java tests and script files) before the code that makes them pass;
  for a bug, first a test that reproduces it. Every new behaviour has a Java test or a script test.
- **Builds.** While working, the narrowest build that answers the question: `./mvnw -o -q -Pfast compile` for main
  code, `./mvnw -o -q -pl script test -Dtest=<classes>` for the tests touched (add `ScriptSuiteTest,FixtureClassesTest`
  for the script suite). Before the commit, once: `./mvnw -B clean verify` (clean: an incremental compile can hide
  Error Prone failures) and `./mvnw -B -Pfast javadoc:javadoc`. Report failures verbatim; never commit a red build.
- **No weakened checks.** No `@SuppressWarnings` in main code; in test code only `@SuppressWarnings("NullAway")` on a
  local variable or a method. No Checkstyle, Error Prone or NullAway exclusion, no skipped or loosened test, no test
  edited only to make it pass. **`VmInvariants` and the borrow checker stay on for every file of the script suite,
  and every extension a step makes to them (step 1 for function values and the arena, step 12 for registries) is on
  from that step; a failure of either is a bug of the step, never a reason to exempt a file.** If a check seems wrong,
  stop and record the question as an amendment.
- **Existing tests changed on purpose.** A test is changed only when the rule it pins changes, in the step that
  changes the rule, and the step says so (the lists under "Existing tests that change" in each step). The changed test
  pins the new rule as strictly as the old one pinned the old rule; a test is never deleted without a test of the
  behaviour that replaces it.
- **Readability** (brief, "Code readability"): descriptive names, no dense expressions or nested ternaries, small
  methods named for what they produce in script terms, named constants instead of magic numbers, comments that say
  why. Emitters comment the operand stack (`// Stack: function value, method handle.`) wherever it is not obvious.
  Comments and Javadoc describe the code as it is now, never its history or a plan step; a step that changes behaviour
  sweeps the comments, Javadoc and documents that describe the old behaviour.
- **The parent's static analysis** (enforced by the build): NullAway (every package `@NullMarked`, nullable values
  `@Nullable` from JSpecify); Error Prone (`ReferenceEquality`: compare `Type` and records with `equals`;
  `ImmutableEnumChecker`; `ArrayRecordComponent`: no array components in records); Checkstyle (lines of at most 120
  columns, methods of at most 60 lines, cyclomatic complexity at most 12 where **each `case` counts**, so new cases of
  a sealed type are grouped under a sealed sub-interface with a method per group; at most 4 `return`s, 2 in a `void`
  method; at most 7 parameters; **no trailing comments**; no catching or throwing `Exception`, `RuntimeException`,
  `Throwable` or `Error`; `FinalClass`, `HideUtilityClassConstructor`, `DeclarationOrder`, `InnerTypeLast`,
  `VisibilityModifier`); Spotless (palantir format, applied in `validate`; run `./mvnw -B spotless:apply` if it fails).
- **Doc comments** are `///` Markdown comments (JEP 467), reflowed to lines of **at most 112 columns**: Spotless
  mis-splits longer `///` lines. Public API types and methods get Javadoc with `@since 0.1.0` and check their
  arguments first (`NullPointerException`, `IllegalArgumentException`, `IllegalStateException`), as M2 to M5 do.
- **Recursion and determinism.** Every stage that walks a tree recursively uses plain loops, not streams, in the
  recursion (see `Lowerer`'s class comment). Runtime code never recurses over data: releases, copies, heap copies of
  scoped values, freezing and the recount use explicit work lists (design F5, F8, F11 rule 5). Nothing iterates in hash
  order: maps whose order is observable (identities, interfaces, registries, batches, diagnostics) are
  `LinkedHashMap`s or sorted.
- **Exhaustive switches.** A new case of a sealed type (`Type`, `BoundExpression`, `BoundStatement`, `Expression`,
  `Statement`, `TopLevelItem`, `TypeSyntax`, `Pattern`, `LinkageRequest`, `Signature`, `ExpectedResult`) breaks every
  pattern switch over it at compile time; fix them all. Known sites: over the bound tree `BoundTreeWalker`,
  `ExpressionCompletion`, `Operands`, `ConstantFolder`, `MappedCalls`, `Purity`, `Lowerer`, `ScalarExpansion`,
  `Completion`, `Spiller`, `NeedyNodes`, the emitters (`ExpressionEmitter`, `StatementEmitter`, `ControlFlowEmitter`,
  `VariableEmitter`, `JavaEmitter`, `MatchEmitter`, `CollectionEmitter`), `ModuleSizeCheck`, `CodeSizeEstimate` and
  the walker of `LoweringInvariantTest`; over `Type` `JvmTypes`, `Assignability`, `TypeRelations`, `HostTypes`,
  `Signature`, `Cells`, `JavaTypes`, `OverloadResolver`, `Layouts`, `ColumnLayout`, `TypeContainment`,
  `CollectionForms`; over syntax `Parser`, `ExpressionParser`, `PatternParser`, the binders and the test helper
  `SyntaxPrinter`. A node that lowering removes is rejected by the emitter with the existing `notLowered`.
- **Counting discipline** (M5 2.3, 2.6; design 3).
  - **Counted scalars** (F1): from step 2, every rule, predicate and emitted call that M5 wrote for "a collection
    scalar" applies to every counted scalar, a collection or a function value. The single test is a sealed
    `CountedType` implemented by `CollectionType` and `FunctionType` (refinement 6): `Layouts.holdsCollection` becomes
    `holdsCounted`, and every `instanceof CollectionType` that means "counted" becomes `instanceof CountedType`; every
    retain, release, protection and borrow check is emitted for the scalar's own class (`ColumnStorage`, `MapStorage`
    or `FunctionValue`).
  - Every runtime method and emitted sequence follows R8's order (allocate before changing, retain or copy before
    storing, publish before releasing, record a pin-stack entry before the increment it undoes, pop before undoing).
    A scoped value follows F11 rule 2's order: grow, push the `SCOPED` entry, take the object.
  - Every counted scalar a step makes flow is classified owned or borrowed and meets the coverage rule by the row of M5
    2.6 or design 3.2 for its construct; a step that adds a construct adds its row to the systematic table it owns
    ("The systematic tables" below).
  - Nothing is placed between a call and the reads of its return registers: no release, protection, unwinding, arena
    pop or borrow-check call (M5 16, M4 7.4); `RegisterDiscipline` checks it on every class of the suite, calls
    through function values (`invokeExact`) included.
- **The systematic tables** (design 13) are Java tests generated over every combination, run with `VmInvariants`, the
  borrow checker and `ClassFile.verify`, in the manner of `AliasWriteCoverageTest` and
  `CompoundReplacementCoverageTest` (package `be.imgn.script.internal.runtime`). Their classes (proposed names) and
  the steps that add their rows:
  1. `FunctionHolderCoverageTest`: function scalars in every holder of 2.4 × the replacement forms of
     `CompoundReplacementCoverageTest`. Step 2 (named, immortal values, and the injected mortal value of refinement 16,
     in every holder but captures and registries), step 3 (lambdas and captures), step 12 (registry entries).
  2. `CalleeCoverageTest`: the callee position of F6 × place kinds × effects. Step 2 (`let` and `var` locals,
     parameters, a field of `self`, module variables, elements, map values, `Option` bindings, aliases; effects: a
     later argument, the callee's own body; each row with a named value and with the injected mortal value), step 3
     (lambdas), step 4 (a scoped parameter), step 6 (a callback from Java), step 8 (an imported variable), step 11 (a
     nested raise).
  3. `CaptureCoverageTest`: capture sources × changes after the capture × the lambda's form. Step 3 (allocating),
     step 4 (direct, scoped, and the E0289 row of design 13), step 5 (inlined).
  4. `FunctionMemberCoverageTest`: the actions of design 4.2's table × receiver forms × inlined or called, for
     `removeWhere`, `sortBy` and each search. Step 5.
  5. `ScopedValueCoverageTest`: a scoped value × every retain site of F11 rule 6, each producing a heap copy that
     outlives a reuse of the arena object by a different lambda with more captures of each kind, run with the borrow
     checker on and off and the outputs compared (F11 rule 8). Step 4 (locals, returns, cells, fields and payloads,
     elements and map values, captures of allocating, direct and scoped lambdas, arguments of further script calls),
     step 5 (an inlined lambda's capture, an argument of a member of 4.1), step 6 (Java), step 12 (registry entries). It
     also runs both ways every file of `functions/scoped/`, which holds every scoped case of design 3.3 from whichever
     step adds it (4, 6, 8, 11, 12; refinement 13).
- **Diagnostics.** A new code gets its `DiagnosticCode` constant (the name and template of the table below), an entry
  `### Exxxx` in `docs/DIAGNOSTICS.md` (message, explanation, a short example) and at least one script test, all in
  the commit that adds it (`ScriptSuiteCoverageTest`). A changed message updates its constant, its entry and every
  script that pins it in the same commit. Templates are formatted with `Locale.ROOT`.
- **Trap kinds.** `FUNCTION_UNAVAILABLE` is added in the step where a script reaches it (step 6), with a script that
  expects it (`ScriptSuiteCoverageTest.everyKindOfTrapHasAScriptTest`).
- **Support members.** A runtime method that generated code calls lives in a public final class of
  `be.imgn.script.internal.runtime.support` (no static initialiser, no lambdas, no string `+`, no `invokedynamic`:
  `RuntimeWarmUpTest` checks), is a `CompilerRuntime.RuntimeMember` listed in `MEMBERS`, its class an operand class
  (`CompilerRuntimeTest`; `StackMapHierarchy` then resolves it), and is called **directly by `RuntimeWarmUp`** on
  every path (normal and each branch, the borrow checker's included) in the same commit. The names are design 12's,
  with the refinements below; a renamed or added member is recorded as an amendment, since design 12 and
  `docs/design/05-04-compiler-runtime-allowlist.md` follow it. No test class may live in the `support` package.
  Runtime methods that generated code calls are static or final and small, except the allocating ones, the heap copy
  of a scoped value and a release reaching 0 holders, which are out of line.
- **Sandbox.** Every generated class of the suite is verified (`ClassFile.verify`), audited (`SandboxAudit`) and
  checked by `RegisterDiscipline` by the runner; a step adds adversarial `SandboxAuditTest` cases for each kind of
  reference it admits, and the engine-owned units it adds (adapter units, step 6; the event bridge unit, step 11) are
  audited like the global bridges.
- **Warm-up.** A step that adds a generated-code path adds it to `RuntimeWarmUp`'s module text and to
  `ClassInitialisationProbe` (run deep in its recursion), each marked with a comment `// warm-up: <path>`, and adds the
  path's name to a list `MILESTONE_6_PATHS` in `WarmUpCoverageTest` (created by step 2, the first step that generates
  a new path), which checks the markers. The paths of each step are named in it. A path whose first use spins JDK
  classes (`invokeExact` of a new erased shape, `asInterfaceInstance` of a new interface, a first raise) is pre-linked
  at the host's depth as design 2.3 and 5.2 say, and `WarmUpCoverageTest.noPathInitialisesAClassAfterTheWarmUp` checks
  that the probe's deep use initialises nothing.
- **Code size.** A step that adds a lowered node or a generated method gives it a weight in `ModuleSizeCheck` and
  `CodeSizeEstimate` (design 5.4 of milestone 1, M5 amendment 85) that is **at least its real code and at most 1.5
  times it**. Step 2 adds the parameterised test
  `ModuleSizeCheckTest.theEstimateOfEachKindOfFunctionCodeIsCloseToItsRealCode` (proposed name), which compiles each
  kind at N and 2N repetitions and asserts the bound for both functions and their difference, with the borrow checker
  on and off; each later step adds its kinds to it. A lambda's method, a handler's method and a direct lambda's method
  are methods of the module class: their own code is weighed against the method limit, and their constant-pool entries
  against the class's. `theEstimateCoversTheRealCodeOfEveryFunctionOfTheScriptSuite` stays green.
- **Concurrency of tests.** Test classes run concurrently; a test class must not depend on state another changes.
  Fixtures keep no static mutable state (refinement 12); runtime test hooks go through `RuntimeHooks`, keyed by thread.
- **Script tests:** one behaviour per file, a lower-camel-case name that is a valid module name, at least one
  expectation, under the directories of design 13 (and refinement 13). A test of a valid program runs and prints.
  Nothing may follow an expected trap in a file (`// expect trap` ends it; the suite's rules): **the state after a
  trap is checked in Java tests** (`OwnershipTest`, the coverage tables, the API tests), or, for a failed installation
  only, with the `// expect install trap` directive of refinement 3. A new directive or fixture is documented in the
  suite README (fixture classes, records, host functions and events get a table row: `ScriptSuiteCoverageTest` checks
  the classes) and tested in `TestScriptParserTest`.
- **Documents.** Each step updates `docs/DIAGNOSTICS.md` and the suite README for what it adds, and the Javadoc of the
  public API it adds or changes. The chapters of `docs/language/` and `docs/design/` are rewritten in step 15;
  `docs/design/05-04-compiler-runtime-allowlist.md` follows design 12 and the amendments in step 15.

## Order of the steps

The order puts the counting risk first, so that every later step exercises it, and keeps value semantics sound at the
end of every step:

1. **Counted objects** (step 1): `Counted`, `FunctionValue`, `FunctionSlot`, the arena, R1–R8 over both kinds, the
   recount and both checkers, driven from Java before any language change. This step is a runtime layer, not a
   vertical feature, against the root `CLAUDE.md`'s rule; design 14 puts it first on purpose ("riskiest first": the
   plan extends the checkers before any rule is implemented), as M5's step 1 did, so that every later step's counting
   is checked from its first line.
2. **Counted scalars before lambdas** (step 2): function types and named functions as values. Every holder of 2.4
   learns to hold a function scalar and every counting rule is generalised to counted scalars, through one sealed
   `CountedType` (refinement 6). Named values are immortal, so they alone would hide a missing retain or release (F3
   makes both no-ops); step 2's tables therefore also move a **mortal** function value built from Java and injected
   into a module variable (refinement 16) through every holder, so that a missing retain, release or protection fails
   `VmInvariants` or the borrow checker in step 2, not in step 3.
3. **Mortal values from scripts** (step 3): lambdas that capture, allocating, under F4 to F6.
4. **The riskiest rules** (step 4): direct lambdas and scoped values on the arena (F11), with the poisoning checker,
   then (step 5) the members that pin and call script code per element, with inlining.
5. **The boundaries** (steps 6 to 12): Java callbacks and freezing (6); modules, in four steps: exports (7), imports
   (8), interface fingerprints and batches (9), the global scope (10); events (11) and subscriptions (12). Each
   boundary is also a way for a value to escape a failed installation, so the parts of design 2.5 come with the
   boundary that needs them (refinement 2). Every one of these steps runs the counting rules of steps 1 to 5 through
   its own holders and calls (the systematic tables gain their rows).
6. **Proof and documents** (steps 13 to 15): allocation tests, coverage audit and the example (13), benchmarks (14),
   the language reference, the design chapters and the final check (15).

A construct whose rules come in a later step is rejected until then by a diagnostic (E0101, E0108, E0207, E0230,
E0237, E0294, or the binder's mismatch diagnostic), never compiled half-way; "Interim rules" lists each with the files
that pin it.

## Diagnostic codes

The header of `docs/DIAGNOSTICS.md` gains a fourth range, `E03xx` for errors about modules, the global scope and
events (design 11), in step 7, which adds the first such code. New codes, each with its constant, template and step:

- **E0117** `IMPORT_AFTER_OTHER_ITEMS`, step 8: `imports must come before every other item of a module` (also an
  import in a snippet).
- **E0118** `HANDLER_NOT_AT_TOP_LEVEL`, step 11: `event handlers can only be declared at the top level of a module`.
- **E0290** `LAMBDA_PARAMETERS_NOT_INFERRED`, steps 3 and 6: `the parameter types of this lambda cannot be inferred;
  write them, as in 'fn(x: i32) => ...'` (step 6: also with several candidate overloads, design 5.1).
- **E0291** `LAMBDA_PARAMETER_COUNT`, step 3: `this lambda takes %s, but '%s' takes %d` (`1 parameter`, `2
  parameters`).
- **E0292** `NOT_A_CALLBACK_INTERFACE`, step 6: `a function of type '%s' cannot be passed as '%s': %s` (`its method
  takes 'long'`, `it is not a functional interface the host can implement`, `its method takes 'Object', which the
  engine does not declare`).
- **E0293** `NOT_SORTABLE`, step 5: `%s`, one of `'%s' cannot be sorted: 'sort' needs elements of type i32, f32 or
  string; use 'sortBy'` and `a sort key must be of type i32, f32 or string, found '%s'`.
- **E0294** `LAMBDA_IN_SNIPPET`, steps 3 to 5: `a lambda written in a snippet must be called or passed to a collection
  member where it is written` (see "Interim rules").
- **E0301** `MODULE_NOT_INSTALLED`, step 8: `no module named '%s' is installed`.
- **E0302** `NOT_EXPORTED`, step 8: `module '%s' exports no '%s'`.
- **E0303** `IMPORT_CONFLICT`, step 8: `'%s' is imported from module '%s' and already defined in this module%s`, the
  last part empty for the module's own name, or ` by the import from module '%s'`.
- **E0304** `IMPORT_CYCLE`, steps 8 and 9: `%s`, one of `module '%s' imports itself` (step 8) and `modules %s import
  each other: %s; move what both need into another module` (step 9; `'a' and 'b'`, `'a', 'b' and 'c'`; `a imports b,
  b imports a`).
- **E0305** `PRIVATE_TYPE_EXPORTED`, step 7: `exported %s '%s' uses '%s', which is private to this module; export '%s'
  or keep '%s' private` (`function`, `variable`, `constant`, `struct`, `enum`, `method`, `operator`; amendment 60).
- **E0306** `GLOBAL_PATH_TAKEN`, step 10: `%s`, one of `'%s' is already defined in the global scope by %s; a module
  cannot replace another's definition unless the host permits it` (`module 'waves'`, `the host`, `the engine`), `'%s'
  is a namespace in the global scope`, `'%s' is inside '%s', which is a definition of the global scope`, and `'%s' can
  be replaced only by a function of type '%s'`.
- **E0307** `UNKNOWN_EVENT`, step 11: `no event named '%s' is declared`.
- **E0308** `HANDLER_PARAMETER_COUNT`, step 11: `event '%s' has %s, but this handler takes %d`.
- **E0309** `SUBSCRIBE_OUTSIDE_MODULE`, step 12: `'subscribe' can only be called in a module's code`.
- **E0310** `PUBLISHED_IN_BATCH`, step 10: `'%s' is published by module '%s' of this batch; import '%s' to use it`.
- **W0008** `CAPTURED_THEN_CHANGED`, step 3: `'%s' is captured by value here and changed afterwards; the lambda keeps
  the value it had when it was created`.

Changed codes, each in the step named, with the scripts that pin it:

- **E0108** (step 7; its scripts before `import` and `on` in steps 8 and 11, once those parse): template `only
  declarations of functions, types, constants and variables can be exported`; `functions/exportNonFunction` moves the
  error to an exported statement, `modulevariables/exportVar` becomes a test of an exported variable.
- **E0207** (steps 2, 3): step 2 stops reporting it for the module's own functions (`functions/functionUsedAsValue`
  becomes a test of design 1.4); step 3 gives the template the hint `'%s' is a function and must be called; to use it
  as a value, wrap it in a lambda`, with the 15 other scripts that pin it (refinement 7). Steps 8 and 10 stop
  reporting it for imported and published functions.
- **E0216** (steps 3, 5): the reason `it is captured by value` (step 3); `removeWhere` and the sorts on a `let`, a
  parameter or a capture (step 5).
- **E0230** (steps 5, 11, 12): no longer for `sort`, `sortDescending`, `sortBy`, `sortByDescending`, `indexWhere`,
  `find`, `any`, nor `removeWhere` on a list (step 5); still for `removeWhere` on an array and these members on maps.
  An event's members other than `raise` and `subscribe` (step 11; `subscribe` from step 12).
- **E0231** (steps 8, 11): `'combat' is a module, not a value` (step 8); `'events.entityHit' is an event, not a value`
  (step 11).
- **E0237** (steps 11, 12): no longer for `events` (step 11) and `Subscription` (step 12); `Coroutine` keeps it, and
  step 11 makes sure a script still pins it.
- **E0239** (steps 2, 3): the call graph gains the named functions a function takes as values (step 2) and the lambdas
  written in it (step 3).
- **E0240** (steps 8, 10): template `cannot assign to '%s' because %s`, with `it is read-only` (every existing
  message), `it belongs to module '%s'` (step 8, for exported variables; step 10, published ones).
- **E0285** (step 5): the verb `reorder`.
- **E0289** (step 4): also for a later operand writing through a `for var` alias whose collection a scoped lambda's
  capture holds (F11 rule 3).

Reused as they are: E0202, E0205 and E0232 for function values and the compound values and collections holding them
(step 2) and for `Subscription` (step 12); E0210 (lambda parameter types, step 3; struct types of different modules,
step 8; handler parameter types, step 11); E0215 (an import binding a predeclared name, step 8); E0206, E0217, E0222
(lambdas, step 3); E0226 (constants of function type: named functions in step 2, lambdas in step 3; its entry gains
them); E0253, E0279, E0283 (function types, step 2; `Subscription`, step 12); E0284, E0286 (members, step 5).

## Trap kinds

- `FUNCTION_UNAVAILABLE` (new, `function unavailable`), step 6: a call through a function value of an installation
  that failed, from a script or from Java through a proxy (design 2.5, 5.3). Script: `traps/functionUnavailable`,
  through the directive of refinement 3; the trap names the failed installation's module (step 6's explicit module).
- `CALL_DEPTH_EXCEEDED` (extended): recursion through function values (step 2, named values; step 3, lambdas), a
  handler raising its own event (step 11).
- `COLLECTION_MODIFIED_DURING_ITERATION` and `COLLECTION_BORROWED` (extended): lambda bodies (step 3), `removeWhere`,
  the sorts and the searches (step 5), handlers (step 11).
- `JAVA_EXCEPTION` (extended), step 11: a listener that throws an exception other than a `ScriptTrap` during a raise
  from a script.

## Interim rules

Rules whose meaning changes from step to step. The files named assert the rule in force; the step that ends a rule
changes or deletes them, in the same commit as the tests of the working behaviour.

- **Function values where Java expects an interface.** Steps 2–5: a function value is rejected where a declared
  functional interface is expected, by the diagnostic the binder gives then (a mismatch, E0210 or E0238), and a lambda
  there has no expected function type (E0290 from step 3) (`java/callbacks/valueNotYetConverted`, added in step 2;
  `java/callbacks/lambdaNotYetConverted`, added in step 3; both deleted in step 6). So no function value reaches Java,
  and none can escape a failed installation, before step 6.
- **The hint of E0207.** Step 2: the message is unchanged for host functions, built-ins and methods; step 3 adds the
  hint (refinement 7).
- **Lambdas in snippets.** Step 3: every lambda in a snippet is E0294 (`snippets/lambdaCalledWhereWritten`, added in
  step 3 with E0294, changed in step 4 to run and print). Step 4: direct lambdas run; others stay E0294. Step 5:
  lambdas inlined into a member run too, which is the final rule.
- **Members that take a function.** Steps 1–4: E0230, as today (`collections/lists/sortIsNotAMember`,
  `removeWhereIsNotAMember`; step 3 adds `collections/lists/searchIsNotAMember` for `indexWhere`, `find` and `any`
  with a lambda argument). Step 5 deletes `sortIsNotAMember` and `searchIsNotAMember` and keeps
  `removeWhereIsNotAMember` for arrays and maps.
- **Lambdas that do not need a value.** Step 3: a lambda bound to a `let` that is only called, or passed directly to
  a script call, allocates (correct semantics, one allocation); step 4 makes them direct and scoped. No rejection;
  only the allocation differs, and step 4's tests check it.
- **Exports.** Steps 1–6: `export` before anything but a function is E0108 with its current message
  (`functions/exportNonFunction`, `modulevariables/exportVar`); step 7 changes both.
- **`import`, `from`, `export global`, `on`.** Rejected by the parser as today (the keywords are reserved) until the
  steps that add them (8, 8, 10, 11). Step 7 adds `globalscope/publishing/exportGlobalNotYet`, pinning the diagnostic
  `export global` gets once `export` accepts every declaration; step 10 deletes it.
- **Installing an importer.** Step 8: `install` of a module that imports refuses, with `DefinitionsChangedException`,
  unless each imported module is installed in this VM as the very installation it was compiled against (refinement
  4); `ModulesTest.anImporterInstallsOnlyAgainstTheInstallationItWasCompiledAgainst` pins it. Step 9 replaces it by
  the interface fingerprints of design 6.5 and replaces that test by `InterfaceFingerprintTest`.
- **Failed installations.** Before step 6 no function value can leave a failed installation; step 6 retires slots.
  Before step 8 no counted object a failed installation's cells hold can be held elsewhere (collections and mortal
  function values never reach Java: Java gets frozen copies); step 8 releases the cells. Step 10 frees reserved global
  paths, step 12 cancels subscriptions and registry entries (refinement 2).
- **Events.** Steps 1–9: `events` is E0237 (`names/laterNamespace`, `names/laterNamespaceAsValue`); step 11 rewrites
  them as event tests (E0307, E0231, E0230) and makes sure `Coroutine` still pins E0237.
- **Subscriptions.** Steps 1–10: `Subscription` is E0237; step 11: `events.e.subscribe(...)` is E0230
  (`events/subscriptions/subscribeNotYet`, added in step 11, deleted in step 12).

## Where the plan refines the design

Each refinement is decided in the step named; step 15 carries them into the chapters.

1. **Fifteen steps, not fourteen** (design 14). Modules are four steps: exports, with every kind of exported
   declaration and the interfaces in the snapshot (7), imports (8), interface fingerprints and batches (9), the global
   scope (10). Events are two: declarations, handlers, raising and dispatch (11), then subscriptions, the only counted
   registry entries (12). Design 14's step 13 (failed installations and attribution) is spread by refinements 2 and 8,
   and its step 14 (sandbox, warm-up, example, documents) by the conventions (sandbox and warm-up in every step), step
   13 (example) and step 15 (documents). The searches stay with inlining (design review m13), in step 5 with the
   members that pin, since inlining serves all of them; direct lambdas and scoped values are step 4.
2. **Failed installations by escape route** (design 2.5, F10). Each part of 2.5 comes with the first step through
   which what it cleans up can be held outside the installation: retiring slots and `function unavailable` in step 6
   (Java proxies); releasing cells in step 8 (another module's cells and columns); freeing reserved paths in step 10;
   cancelling subscriptions and every entry holding one of the installation's values in step 12.
3. **The `// expect install trap: DESCRIPTION` directive** (new, step 6; batches in step 9). Design 13 needs scripts
   for `function unavailable` and for state after a failed installation, which the suite's rule "nothing after an
   expected trap" forbids. The directive says that the installation of the module section it is in traps with this
   description; the runner records the trap, runs `VmInvariants`, and goes on with the next section, which the VM must
   accept (the brief's "the VM stays valid and usable"). Its rules:
   - it goes on the line of the trap's innermost script frame, wherever that line is in the section (top-level code,
     or the body of a function or lambda the initialiser calls), and names its section by position;
   - `expect:` lines may follow an install trap, in later sections;
   - a file may hold several install traps, and at most one `expect trap`, which comes after every install trap and
     keeps its rule (nothing after it);
   - the trap's kind is checked through its description only, as `expect trap` does;
   - under `// setup: load together` (step 9), an install trap ends the batch: the trapping section and the later
     module sections are not installed, and the runner goes on with the next snippet section only. The directive's rules are amendment 79's.
   `TestScriptParserTest` and `StandardTestHostTest` cover each rule (step 9 the batch rule); the README documents it.
4. **An interim install rule** (design 6.5): step 8 records, for each imported module, the installation it was
   compiled against, and `install` refuses any other ("Interim rules"); step 9 implements the fingerprints, which
   accept a module compiled against another installation with the same interface.
5. **E0310 is step 10's** (design 14 puts it with batches): it concerns publications, which step 10 adds; step 9's
   batches have none to reject.
6. **A sealed `CountedType`** (step 2), implemented by `CollectionType` and `FunctionType`, is the single test of "a
   counted scalar": `Layouts.holdsCollection` becomes `holdsCounted` over it, its private copies
   (`CompoundOwnership`, `SnippetBinder`) go, and every direct `instanceof CollectionType` that means "counted"
   (`LocalVariable.isCounted()`, `Lowerer.lowerBlockValue`, `MatchLowering`, `ScalarPairs`, `ResultLocals`,
   `ScalarExpansion`, `VariableEmitter.isReference`, `HostBridges`, and any other step 2 finds) becomes a test of it.
   The predicates and pool slots of M5's ownership classes (`CompoundOwnership`, `ElementPlaces`,
   `CollectionLowering`, `LastMentions`, `OwnershipFrames`, `Protections`, `ScalarExpansion`, `ResultLocals`,
   `CleanupHandlerEmitter`) follow: a pool slot holds one counted class, so function values get pool slots of their
   own (M5 amendment 86's rule).
7. **E0207's hint comes with lambdas** (step 3), since the hint tells the author to write one; step 2 only stops
   reporting it for the module's own functions.
8. **Attribution by step** (design 8): lambda frames and their module in step 3; adapter methods without a module, and
   the explicit module of `function unavailable`, in step 6; a trap in another module's function in step 8;
   `definingModule` and replacements in step 10; handler frames and listener attribution in step 11.
9. **The arena's checking mode** (F11 rule 8): each VM's `PinStack` is created in checking mode when its engine was
   built with the borrow checker. That flag is a compiler setting (`Engine.Builder.enableBorrowChecks` into the
   compiler settings), which `VmRuntime` reads from the engine's state (amendment 3); the arena then takes a fresh
   object per push and poisons popped ones in tests, and reuses objects in production.
10. **The capture-version check** (design 3, "the borrow checker"): generated code compiled with the borrow checker
    calls two added members, `BorrowChecks.recordCaptures(FunctionValue)` after a lambda's value is created (it
    records the version of each storage the value captures) and `BorrowChecks.checkCapture(FunctionValue, int, int)`
    at each read of a counted capture (the capture's number and the reading line), which throws an `AssertionError`
    naming the lambda, the capture and the line if the version advanced. Production code calls neither.
11. **The sort's scratch** (design 4.2): the permutation and merge scratch arrays "VM-owned" are kept by the storage's
    `ColumnShape`, which each VM resolves per installation (`VmRuntime`), so `sortByKeys(Z)` and `sortElements(Z)`
    take no extra operand; the key scratch records the kind of key last written (`int`, `float` or `string`). This
    makes `ColumnShape`, documented as immutable, hold mutable scratch, and multiplies the scratch per installation
    and per shape instead of once per VM; it is sound because a VM is single-threaded and a sort never re-enters
    another on the same shape before it finishes. Step 5 updates `ColumnShape`'s Javadoc and records the cost. If the
    agent needs another place, it records the member's changed signature as an amendment.
12. **Test fixtures** (design 13). `Callbacks` keeps a stored callback per instance, not in a static field (test
    classes run concurrently, and a static store would keep a VM alive across files): scripts reach one through
    `// setup: object callbacks = Callbacks()`; its methods that call a callback at once or once per element of a
    Java array are static. A new fixture class `Monster` (`Monster(string name)`, a `@ScriptField` `hp`) comes in
    step 6, where `Predicate<Monster>` gives E0292's third reason, and is declared on every test engine; step 11's
    event `entityHit` takes it, with the four events of design 13.
13. **A directory `functions/scoped/`** (design 13 lists none for them): every scoped-value case of design 3.3, from
    whichever step adds it (4, 6, 8, 11, 12), lives there, because `ScopedValueCoverageTest` finds by directory the
    files it also runs with the borrow checker off and compares (F11 rule 8), the only run with real arena reuse.
14. **Published variables in `ImportedVariable`** (design 6.6, 7.2): the request is `(module, name, type)` for both;
    for a published variable, the compiler fills the module and name from the path's owner in the snapshot, and the
    published definition's fingerprint (6.5) checks at install that the path still has that owner.
15. **`ColumnStorage.markForRemoval(IZ)`** (design 12): 4.2 step 4 writes every index's mark, set or cleared, so that
    no mark of an abandoned `removeWhere` survives; a member that only sets marks could not do that.
16. **The injected mortal value** (step 2; design 13's tables): until step 3 scripts can only make immortal function
    values, whose retains and releases are no-ops (F3), so the tables would not see a missing count. Tables 1 and 2
    therefore also run each row of step 2 with a mortal value built from Java with step 1's API (a slot whose layout
    counts a captured list) and stored into a module variable's cell through a test-only hook, so that a missing
    retain, release or protection is a wrong count in step 2.

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. "Internal"
packages are under `be.imgn.script.internal`; `support` is `internal.runtime.support`. Class names marked
*(proposal)* do not exist yet: the agent may choose a better name and records it as an amendment. Sizes count changed
lines, tests included.

### Step 1 — Counted objects, function values and the arena (runtime and checkers; about 2,800 lines)

**Goal.** The runtime of function values as a second kind of counted object, the arena of scoped values, and both
checkers extended to them, all before any language change: every counting rule a later step emits already exists,
is warmed up and is tested from Java.

**For scripts and hosts.** Nothing visible. The suite runs under the extended `VmInvariants` and borrow checker
(vacuous for function values until step 2).

**Design:** 2.1 (`FunctionValue`, `FunctionSlot`, captures, the `holders` states), 3 (F1, F2 and F3 at run time:
retains, protections, the saturating retain that copies; F5; F7; F11 rules 2, 4, 5, 7, 8 and 9; the recount; the
borrow checker), 3.1, 10.2, 12 (the rows of `Counted`, `FunctionValue`, `FunctionSlot`, `PinStack` and
`BorrowChecks`). **Read:** M5 2.3 (R1–R8, the recount, dirty counts), 3.2 (the pin stack), 13 (the checkers);
`docs/design/05-02-generated-code-and-vm-state.md`, `05-04-compiler-runtime-allowlist.md`, `05-06-traps.md`,
`06-testing.md`; the classes `Storage`, `ColumnStorage`, `MapStorage`, `ColumnShape`, `Columns`, `PinStack`,
`BorrowChecks`, `RuntimeHooks`, `VmCounts`, `HostEntry`, `HostEntryState`, `CompilerRuntime`, `RuntimeWarmUp`, and the
test classes `VmInvariants`, `PinStackTest`, `ColumnStorageTest`, `CountErrorTest`.

**Classes.**

- `support.Counted` (new): a public abstract sealed class (`permits Storage, FunctionValue`) holding `holders`, the
  borrow checker's version and `next`, the link of R6's work list, which now chains storages and function values.
  `Storage` extends it and keeps its immortal flag, pins and loans; the release, copy and recount walks dispatch on
  the class of each entry of a counted column (`ColumnStorage`, `MapStorage` or `FunctionValue`).
- `support.FunctionValue` (new, final): its slot; `holders` encoding the states of F11 rule 9 (mortal: the positive
  range below `Integer.MAX_VALUE`; immortal: `Integer.MAX_VALUE`; scoped: a reserved negative value; popped: another,
  under the checker only); captures in an `int[]`, a `float[]` and an `Object[]`, each allocated only when non-empty;
  `target()`, `intCapture(I)`, `floatCapture(I)`, `referenceCapture(I)`, `initInt(II)`, `initFloat(IF)`,
  `initReference(ILjava/lang/Object;)`; static `retain` (returns what to store: the value itself, or a heap copy of a
  scoped value or of a value that would saturate, F3, F11 rule 5, made through a work list so that a scoped value
  capturing scoped values is copied without recursion), `release` (a release reaching 0 holders releases the counted
  captures through R6's work list, out of line) and the test used by both. A protection that would saturate makes the
  value immortal (amendment 1); a release of a scoped value always fails an assertion (amendment 2). The slot of proxy
  cache (5.2) is step 6's (amendment 4).
- `support.FunctionSlot` (new, final): the identity (as a display text for frames and poison messages, and an
  identity object the VM keys slots by: `internal.runtime.FunctionIdentity`, a record of module, kind, name,
  enclosing identity, ordinal and fingerprint, filled in by steps 2 and 3, amendment 5), the capture layout
  (`support.CaptureLayout`: names per kind, which reference captures are counted), the current target (a
  `MethodHandle` of type `(FunctionValue, P...)R`), `newValue()` (a mortal value with one holder, or an immortal one
  when the layout holds no counted scalar, F3), and `immortalValue()` for installation constants, of slots without
  captures. `retire(MethodHandle)` is step 6's (amendment 4).
- `support.PinStack`: entries become `Counted`; `protect(FunctionValue)` (counting for a mortal value, nothing for an
  immortal or scoped one, F2); the arena of scoped values: a new kind `SCOPED`, `pushScoped(FunctionSlot)` returning
  the arena object in F11 rule 2's order (grow, push, take), `unwindTo` popping `SCOPED` entries by setting the arena's
  top from the recorded index and clearing the object's reference captures; in checking mode (refinement 9) a fresh
  object per push, and a popped object marked popped and given a poison slot whose target, like its capture
  accessors, throws an `AssertionError` naming the lambda and the line where it was popped. `retain`, `protect` and
  (step 6) `JavaAdapter.toJava` test the popped state first. `RuntimeHooks` points in the arena's growth and the heap
  copy, for `CountErrorTest`: a new point `SCOPED` at each push, and the existing `ALLOCATION` and `COPY` (amendment 7).
- `support.ColumnShape`: a column code `V` for counted function-value columns beside the collection codes, so that a
  copy retains function entries and a release releases them (R6); the walks follow, over the "counted columns"
  (amendment 6).
- `support.BorrowChecks`: the `FunctionValue` overloads of `read`, `check` and `held` (a function value's version
  never advances), and `recordCaptures` and `checkCapture` (refinement 10).
- `internal.runtime.VmCounts`: descends into the counted captures of function values as into counted columns, immortal
  ones included (amendment 1), never into scoped or popped ones; the recount resets mortal values only. The root kind
  for registries is step 12's (amendment 4).
- `VmRuntime`: the `PinStack` in checking mode per refinement 9, read from the compiler settings (amendment 3).
- `CompilerRuntime`: the new members and operand classes; `RuntimeWarmUp` calls each directly on every path,
  including a push, a pop, a heap copy and the poisoned paths in checking mode.
- Test code: `VmInvariants` checks each reachable mortal function value's `holders` against the recount, immortal ones
  at `Integer.MAX_VALUE`, none scoped or popped, no counted object reachable from itself (function values included),
  and the arena's top equal to the number of `SCOPED` entries on the pin stack, both 0 at depth 0, each holding a scoped
  value; its mid-call mode (M5 refinement 7) learns function values.

**Tests.**

- `internal.runtime.FunctionValueTest` (new): values built from Java over slots whose targets are test methods:
  creation mortal or immortal by layout; retain, release, protection counts; a release reaching 0 releasing captured
  lists, maps and function values along a chain of a million levels without recursion; the saturating retain returning
  a copy; immortal values unchanged by retains and releases.
- `PinStackTest`: protections of function values; `pushScoped` and `unwindTo` (order, top restored from the index,
  captures cleared); a retain of a scoped value copies it, recursively through scoped captures; nested host entries
  leave the outer arena entries untouched; checking mode: no reuse, and a call, a capture read, a retain and a
  protection of a popped value each throw the poison error (the freeze is added in step 6).
- `ColumnStorageTest`, `MapStorageTest`: function entries in counted columns, retained by a copy, released by a
  release, recounted.
- `VmCountsTest`, `VmInvariantsTest`: hand-built states with function values (a wrong count named by its path, a
  scoped value reachable from a root, a function value reaching itself through a captured list, a scoped entry whose
  value left the scoped state; amendment 8).
- `CountErrorTest`: an `Error` injected in the arena's growth, the heap copy and a release of a function value leaves
  counts never too low and the arena consistent.
- `BorrowChecksTest`: the `FunctionValue` overloads; `checkCapture` after a captured storage's version advanced.
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `SandboxAuditTest` (a generated class calling `RuntimeHooks` or the
  arena's internals is rejected).

**Existing tests that change.** `PinStackTest` and `VmInvariantsTest` where they read entries as `Storage` (now
`Counted`), with the same assertions; the renames of amendment 6 in `LayoutTest`, `ColumnStorageTest`,
`VmCountsTest`, `MapStorageTest`, `CountErrorTest` and `CopyCountTest`; `CompilerRuntimeTest`'s lists of the
pin stack's and the borrow checker's members.

**Diagnostics, traps:** none. **Still rejected:** everything a script could write about functions, as before.
**Warm-up:** members called directly by `RuntimeWarmUp`; no generated path yet. **Size weights:** none.
**Documents.** The suite README's paragraph on `VmInvariants` and the borrow checker mentions function values and the
arena.

**Done when** every runtime member steps 2 to 4 emit exists, is listed, warmed up and tested from Java, and the whole
suite passes under the extended checkers.

### Step 2 — Function types and named function values (about 3,900 lines)

**Goal.** Function types everywhere a type can be written, the module's own named functions as values, constants of
function type, and calls through values; every holder of design 2.4 (but captures, Java and registries) holds
function scalars, and every counting rule is generalised from collection scalars to counted scalars through one sealed
`CountedType`. Scripts can only make immortal values yet, so the tables also move a mortal value built from Java
(refinement 16) through every holder, which makes a missing retain, release or protection fail here.

**For scripts and hosts.** `fn(i32) -> i32` as a type; `let f = square;`, `handlers.add(onDeath)`, `f(3)`,
`handlers[i](x)`, `self.onDone()`, `make()(x)`; function types in fields, variants, `Option`, `Result`, collections,
map values and module variables; `const pick: fn(i32) -> i32 = square;` (design 1.2 rule 5); `vm.function` and
`vm.call` refuse signatures holding a function type.

**Design:** 1.1, 1.2 rule 5 (constants holding a named function), 1.4 (the module's own functions; the E0239 edge for
named values), 1.5, 1.6 (named functions), 2.1 (slots of named functions, `dropArguments`, the JVM type
`FunctionValue`), 2.2 (first row), 2.3, 2.4, F1, F2, F3 (installation constants of named functions), F6, 3.2 (rows:
named value, call through a value, store, collections), 10.1 (changed `function` and `call`), 10.3 (`FunctionConstant`),
11 (E0207's first change, E0239; reused E0202, E0205, E0226, E0232, E0253, E0257, E0259, E0279, E0283), 12
(`FunctionValue.target()`, `invokeExact` admitted only with a descriptor whose first parameter is `FunctionValue`), 13
(tables 1 and 2, first rows). **Read:** `docs/language/04-types.md`, `05-declarations.md` (constants),
`06-expressions.md` (6.11 draft); `docs/design/03-04-lowering.md`, `03-05-emitter.md`, `05-05-calls.md`; M5 2.6 and 5.4;
the classes `TypeSyntax`, `Parser`, `TypeResolver`, `Type`, `CollectionType`, `Assignability`, `TypeContainment`,
`CollectionForms`, `ExpressionBinder`, `MemberResolver`, `ConstantFolder`, `ConstantBinder`, `ConstantResolution`,
`CallGraph`, `InitialisationOrder`, `Layouts`, `ColumnLayout`, `JvmTypes`, `Protections`, `CompoundOwnership`,
`ElementPlaces`, `CollectionLowering`, `LastMentions`, `OwnershipFrames`, `CleanupHandlerEmitter`, `RuntimeCalls`,
`ExpressionEmitter`, `LinkageRequest`, `VmRuntime`, `RuntimeHooks`, `HostCallShapes`, `HostCalls`,
`CompoundReplacementCoverageTest`; every class of refinement 6's list.

**Classes.**

- `internal.syntax`: `TypeSyntax.Function` *(proposal)*: `fn(T, ...) -> R`, `->` binding to the right; `Parser` and
  `SyntaxPrinter`.
- `internal.semantics`: `FunctionType` *(proposal)*, a new `Type` (parameter types, optional result; structural
  equality, invariant); `CountedType` (new, sealed, `permits CollectionType, FunctionType`; refinement 6);
  `TypeResolver` (E0253 for `fn()?`), `Assignability`, `TypeContainment` (a reference: one level for E0259, never
  E0257), `CollectionForms` (no `==`, no text form; E0283 as a map key), snippet results (E0279).
  `BoundExpression.FunctionConstant` *(proposal)*: a module function used as a value instead of E0207;
  `BoundExpression.ValueCall` *(proposal)*: a call whose callee is an expression of a function type, including a field
  of a function type called with the member syntax (`MemberResolver`); `CallGraph` and `InitialisationOrder`: a
  function uses the module variables of the named functions it takes as values (top-level code included).
- **Constants of function type** (design 1.2 rule 5): a named function of the module, another constant of function
  type, and a construction, variant or field of a constant whose function-typed parts are these, are constant
  expressions; each use of such a constant compiles to the `FunctionConstant` linkage constant of its value, so the
  constant has no storage. Any other initialiser of function type is E0226, as today.
- **Counted scalars** (refinement 6): `Layouts.holdsCollection` becomes `holdsCounted`, a test of `CountedType`; the
  private copies (`CompoundOwnership.holdsCollection`, `SnippetBinder.holdsCollection`) are deleted in favour of it;
  and every direct `instanceof CollectionType` that means "a counted scalar" becomes `instanceof CountedType`: at
  least `LocalVariable.isCounted()` (pool slot and cleanup-handler release), `Lowerer.lowerBlockValue` (moving a
  block's value out), `MatchLowering`, `ScalarPairs`, `ResultLocals`, `ScalarExpansion`, `VariableEmitter.isReference`
  and `HostBridges`. The agent classifies every `instanceof CollectionType` of main code (today in `Layouts`,
  `LocalVariable`, `LoopConflicts`, `ExpressionBinder`, `CollectionBinder`, `MemberResolver`, `StatementBinder`,
  `HostBridges`, `CompoundOwnership`, `MatchLowering`, `ResultLocals`, `CollectionLoops`, `ScalarExpansion`,
  `ScalarPairs`, `Lowerer`, `CollectionHelpers`, `CollectionLowering`, `VariableEmitter`, `TextHelperEmitter`) as
  "counted" or "a collection" (members, loops, text forms) and lists the classification in its report.
- `internal.layout`: a function type is one counted reference scalar of class `FunctionValue` (`Layouts`,
  `ColumnLayout`, the function column code of step 1).
- `internal.lowering`: F6's callee as the first operand (`Protections`: protected when read from a place the call
  could change; held in an owned hidden local when owned; nothing from a `let` local, a parameter or `self`); stores
  of function scalars under R1 and R2 without the replacement check (F2); function entries in collections, cells and
  fields through the existing paths.
- `internal.codegen`: `JvmTypes` (`FunctionValue`), the value call (`target()`, then `invokeExact` with the scalarised
  descriptor `(FunctionValue, P...)R`, compound results through the return registers), the `FunctionConstant`
  linkage constant through `RuntimeReferences`.
- `internal.compiler.LinkageRequest.FunctionConstant(String functionName, ...)` *(fields: proposal)*;
  `VmRuntime` resolves it to the installation's immortal value of that function, creating per installation one
  `FunctionSlot` per function identity (module and name) whose target is the function's static method with the
  `FunctionValue` parameter dropped (`MethodHandles.dropArguments`), through the unit's lookup.
- Pre-linking (2.3): at install, `HostCallShapes` (the linker unit of design 5.5) pre-links the erased shape of each
  function-value call the unit makes, once per shape per process, as a third method kind beside its `MutableCallSite`
  and `ConstantCallSite` ones.
- Public API: `vm.function` and `vm.call` throw `IllegalArgumentException` for a function whose signature holds a
  function type (`HostCalls`, `ExportedFunction`); Javadoc says so.
- `SandboxAudit`: `MethodHandle.invokeExact` only with a `FunctionValue`-first descriptor; `FunctionValue.target()`.
- **The injected mortal value** (refinement 16), test code with one narrow main hook: a test builds, with step 1's
  API, a `FunctionSlot` whose layout holds one counted reference capture (a list storage) and whose target is a test
  method of the scalarised type the row needs, and a mortal value of it with one holder; it stores the value into a
  module variable's cell of a freshly installed module through a test-only hook (a `RuntimeHooks` point or a
  package-private `VmRuntime` accessor reached through `ApiAccess`; the agent picks the narrowest and records it), so
  that the script moves a value with real counts. Generated code never reaches the hook (`SandboxAudit`).

**Tests.**

- `ParserTest` (function types, right association, `fn()?`), `CheckerTest` (equality, invariance, E0253, E0283,
  E0279, E0202, E0205, E0232, E0207 for host functions and built-ins; constants of function type: a named function,
  another constant, a struct constant with a function field accepted, a call or a variable of function type E0226),
  `AssignabilityTest`, `LayoutTest`, `OwnershipTest` (a function value through each construct of 3.2's rows),
  `VmTest` (the refusals), `SandboxAuditTest` (`invokeExact` with another descriptor rejected; a hand-built class
  obtaining a method handle any other way rejected), `ReturnRegistersTest` or `RegisterDisciplineTest` (a call
  through a value returning a struct).
- `internal.codegen.FunctionValueBytecodeTest` *(proposal)*: the call's shape (`target`, `invokeExact`), a named
  function's value as one linkage constant, a constant of function type compiled to the same linkage constant, no
  `invokedynamic` of `LambdaMetafactory`.
- `FunctionHolderCoverageTest` and `CalleeCoverageTest` (new, first rows; see the conventions): every row runs twice,
  with a named (immortal) value and with the injected mortal value; `VmInvariants` after each, so a missing retain,
  release or protection is a wrong count, and the borrow checker on.
- `ModuleSizeCheckTest.theEstimateOfEachKindOfFunctionCodeIsCloseToItsRealCode` (new): value calls, function
  constants, function stores.
- Scripts, `functions/values/`: a named function in each holder of 2.4 (local, parameter, return, field, variant,
  `Option`, `Result`, list, array, map value, module variable) and called from it; calls through each place kind;
  `make()(x)`; a field called with the member syntax; a call of a function without a result as a statement only; a
  value of a function returning a struct (registers); recursion through a value until `call depth exceeded`; E0253,
  E0283, E0202, E0205, E0232, E0279 (a snippet's result), E0259 and no E0257 for a struct holding a function
  returning it; E0239 through a named function taken as a value in top-level code; a constant of function type, top
  level and in a block, and a struct constant with a function field, each called; E0226 for a constant initialised
  with a call returning a function; `java/callbacks/valueNotYetConverted` (interim: the existing fixture `Named`, a
  declared functional interface with one abstract method, taken by `Overloads.meet(Named)`, is the parameter; step
  6's `Engine.Builder.build()` will create a warm-up proxy for it on every test engine).

**Existing tests that change.** `functions/functionUsedAsValue` becomes a test of design 1.4 (it prints).

**Diagnostics:** E0207's first change; E0239's edge; E0226's entry in `docs/DIAGNOSTICS.md` gains constants of
function type. **Traps:** `call depth exceeded` through values.
**Still rejected:** lambdas (no syntax yet: `fn(` in an expression stays the parser's error); values to Java (interim
rule); imported and published functions (no imports yet).
**Warm-up paths:** `function-value-call` (a first call of a new erased shape, made deep in the probe's recursion),
`function-constant`, `function-value-store` (a store into a counted column and a cell). `MILESTONE_6_PATHS` is
created with them. **Size weights:** the value call, the constant, the stores.
**Documents.** `docs/DIAGNOSTICS.md` (E0207, E0226, E0239); suite README (the directory).

**Done when** a named function can be held by every holder of 2.4 but captures, Java and registries, and called from
every place kind; every `instanceof CollectionType` of main code is classified; and tables 1 and 2's first rows are
green with both the named and the injected mortal value.

### Step 3 — Lambdas and captures (about 4,200 lines)

**Goal.** Anonymous functions with typed inference and captures by value, allocating where they must; their
identities and frames; mortal function values in every holder.

**For scripts and hosts.** `fn(x: i32) => x * 2`, block bodies, parameters from the expected type, captures of
locals, parameters, `self`, loop variables, bindings and aliases by value; W0008; stack traces naming
`update.<lambda>`.

**Design:** 1.2, 1.3, 1.4 (E0239's lambda edges; the `make` example), 1.6 (lambdas: ordinals, fingerprints, the
canonical text and its SHA-256), 2.1 (lambda methods `update$lambda$n`, the capture prologue, the
`LocalVariableTable`), 2.2 (the capture-free and allocating rows), 2.3 (stack traces, call depth), F1, F3 (immortal
run-time values), F4, F5, F6 (captures as borrowed bindings), 3.1, 3.2 (rows: allocating lambda, capture read,
returning a capture), 3.3 (the cases listed below), 6.8 (E0294, interim), 8 (lambda frames), 10.3
(`FunctionSlotEntry`), 11 (E0290, E0291, E0216, W0008, E0207's hint; E0206, E0217, E0222, E0226), 12 (`newValue`, the
`init` and capture accessors), 13 (identity tests; tables 1 to 3; the randomised test). **Read:**
`docs/language/06-expressions.md` (6.11), `07-statements.md`; `docs/design/05-12-function-values-events-coroutines.md`,
`03-03-binder-and-checker.md`, `05-06-traps.md`; M5 2.6 ("Constructions and literals", "Calls"); the classes
`ExpressionParser`, `ExpressionBinder`, `BindingContext`, `Scope`, `LocalVariable`, `LoopConflicts` (M5 R3's
"changes"), `ExpectedResult`, `FunctionBinder`, `Lowerer`, `ScalarExpansion`, `FunctionEmitter`,
`ModuleClassEmitter`, `LocalSlots`, `ScriptStacks`, `SnippetBinder`.

**Classes.**

- `internal.syntax`: `Expression.Lambda` *(proposal)*: parameters with optional types, optional result, an expression
  or block body; `ExpressionParser` (a primary expression; the expression body extends as far right as possible; the
  head-expression rule; `fn name(` at the start of a statement stays E0106, `fn(` starts a lambda).
- `internal.semantics`: lambda binding with the expected function type (`ExpectedResult` in every position 1.2 lists),
  E0290, E0291, E0210 for a written type, E0222 (`lambda`), E0217, E0206; a capture-free lambda as a constant expression
  (design 1.2 rule 5, the `FunctionConstant` of its installation constant), and E0226 for a lambda that captures in a
  constant's initialiser (a constant in a block); captures computed per lambda in order of first mention
  (`LambdaCaptures` *(proposal)*), captured names immutable in the body (E0216, `it is captured by value`); W0008 from
  M5 R3's changes of a captured `var` local after the lambda, lexically or around a loop (`CaptureChanges`
  *(proposal)*); E0239's edges for lambdas, at any depth; E0207's hint (refinement 7); E0294 for every lambda in a
  snippet (interim).
- `internal.compiler`: identities (`FunctionIdentity` of step 1): ordinals counted per enclosing body over every lambda
  literal; fingerprints from a canonical text of the syntax tree (node kinds, names, literals and types; no positions
  or comments) *(class: `CanonicalSyntax`, proposal)*, the first 64 bits of its UTF-8 SHA-256 (`MessageDigest`).
- `internal.lowering`: F4's creation (borrowed counted captures retained at their read, owned ones held in counted
  hidden locals, then `newValue()`, then the moves; a pinned storage copied by the retain, M5 3.1 rule 5); an alias's
  element captured as a copy; capture reads in the body as borrowed bindings, retained when stored or returned (R1);
  the borrow checker's `recordCaptures` and `checkCapture` (refinement 10).
- `internal.codegen`: one method per lambda in its module class, `<enclosing>$lambda$<ordinal>` (nested:
  `update$lambda$1$lambda$2`), of type `(FunctionValue, P...)R`, whose prologue copies each capture into a local slot
  (`intCapture`, `floatCapture`, `referenceCapture` then `checkcast`), with `LocalVariableTable` entries named as the
  source names them; a capture-free lambda as a `LambdaConstant` (an installation constant, amendment 21); an
  allocating one through `FunctionSlotEntry` and `newValue()` then the `init` writes.
- `internal.compiler.LinkageRequest.FunctionSlotEntry` (fields: amendment 22); `VmRuntime` creates the slot per
  lambda identity per installation, targeting the lambda's method.
- `ScriptStacks`: lambda frames as `update.<lambda>`, `update.<lambda>.<lambda>`, `<module initialiser>.<lambda>`,
  `Money.dollars.<lambda>`, attributed to the module whose source contains the lambda.

**Tests.**

- `ParserTest`, `CheckerTest` (inference in each position, E0290, E0291, E0216, W0008 lexically after and around a loop
  and not before, E0239 through the `make` example; a capture-free lambda accepted as a constant, top level and in a
  block, and a capturing one in a block E0226), `ScriptStacksTest`, `LocalVariableTableTest` (captures by their source
  names), `OwnershipTest` (F4 and the capture reads), `CountErrorTest` (an `Error` between the retains of the captures
  and the allocation).
- `internal.compiler.FunctionIdentityTest` *(proposal)*: the same source compiled twice gives the same identities; a
  changed body changes only its lambda's fingerprint; a lambda inserted before another shifts the latter's ordinal; a
  golden fingerprint of a fixed source.
- `FunctionHolderCoverageTest` and `CalleeCoverageTest` gain mortal values; `CaptureCoverageTest` (new, allocating
  form); `FunctionValueRandomTest` *(proposal)*: lambdas capturing nested collections, stored in collections and module
  variables, called and released, with `VmInvariants` and the recount after each step (subscriptions join in step 12).
- `ModuleSizeCheckTest`: lambda creation, capture prologue, lambda methods.
- Scripts:
  - `functions/lambdas/`: each form of 1.2 (expression and block bodies, written and inferred types, `-> R`, no result,
    a lambda called where written, as an argument, a field value, an element of a typed literal, a returned value), the
    expression body's extent, E0290, E0291, E0222, E0217, E0206, E0106 vs `fn(`; a constant holding a capture-free
    lambda, called; E0226 for a lambda capturing a local in a block constant; recursion through lambdas until `call
    depth exceeded`; a trap in a lambda inside a lambda with its frames.
  - `functions/captures/`: each capture source of 1.3, values seen at creation, loop variables fresh per iteration,
    E0216, W0008 (and its absence), module and global variables read live, constants folded, design 3.3's cases: the
    local `xs` captured then added to; the module variable `handler` that reassigns itself; `log.add(fn() =>
    log.length)` on a local (0) and on a module variable (1); a struct holding a list pinned by an enclosing `for var`;
    a `for var` alias; `apply(fn() => enemies.add(spawn()))` in a `for var` (`collection modified during iteration`);
    `visit(enemies, logger)` (`collection is borrowed`); `fns[i](x)` clearing `fns`; a value captured by another.
  - `snippets/lambdaCalledWhereWritten` (E0294, interim); `collections/lists/searchIsNotAMember` (E0230, interim; its
    lambdas written with typed parameters, so that the unknown member yields E0230 alone and no E0290);
    `java/callbacks/lambdaNotYetConverted` (interim).

**Existing tests that change.** The 15 scripts that pin E0207 for host functions, built-ins, methods and Java methods
gain the hint in their expected message (refinement 7).

**Diagnostics:** E0290, E0291, E0294 (interim form), W0008; E0216's reason; E0207's hint. **Traps:** none new.
**Still rejected:** lambdas in snippets (E0294); lambdas to Java; members taking a function (E0230).
**Warm-up paths:** `lambda-create`, `capture-read`, `lambda-release` (a release reaching 0 that releases captures),
`trap-in-lambda`. **Size weights:** creation, prologue, lambda methods.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (directories).

**Done when** every case of 3.3 listed above has a script, the identity tests pass, and tables 1 to 3 are green with
mortal values.

### Step 4 — Direct lambdas and scoped values (about 3,200 lines)

**Goal.** Function values that never leave the scope that created them allocate nothing: direct lambdas, and scoped
values from the VM's arena, under F11 and its poisoning checker.

**For scripts and hosts.** `let g = fn(x: i32) => x + k; g(1); g(2);` and `forEachInRange(pos, r, fn(e) => hit(e,
damage))` allocate nothing; a callee that keeps its argument keeps a heap copy; lambdas called where written or bound
to a `let` and only called work in snippets.

**Design:** 2.2 (direct lambdas, scoped values), F11 (rules 1, 3 and 6 in the compiler; 2, 4, 5, 7, 8 and 9 through
step 1's runtime), 3.2 (rows: direct, scoped), 3.3 (the case of `k` changed after a direct lambda; the scoped cases
listed below), 6.8 (E0294 for what is neither direct nor inlined), 11 (E0289's new reach), 13 (tables 3 and 5, the
on/off comparison). **Read:** M5 2.6 ("Calls"), 3.1 rule 5, 5.4;
`docs/design/05-12-function-values-events-coroutines.md`; the classes `LoopConflicts` (E0289), `Protections`,
`OwnershipFrames`, `LastMentions`, `CollectionLowering`, `ScalarExpansion`, `FunctionEmitter`, `PinStack` (step 1's
arena), `AliasWriteCoverageTest`.

**Classes.**

- `internal.semantics` or `internal.lowering`: the lambda's form (`LambdaForms` *(proposal)*): direct when bound to a
  `let` local whose every mention, in its own function outside every non-inlined lambda body, is a callee, or when
  called where written; scoped when it captures, is written directly as an argument of a script call (a module
  function, a method or operator, a call through a value, a direct lambda; imported and published functions join in
  steps 8 and 10) and is not in a snippet; otherwise allocating. The form never changes an identity (1.6).
- Direct lambdas: a method taking its captures as leading parameters, called with `invokestatic`; the captures
  evaluated at the `let` into hidden locals (counted ones owned and released at the local's last mention, R5; a
  scoped parameter captured held borrowed; a parameter or a capture of the enclosing body is passed at each call,
  amendment 33); more than 255 parameter slots makes it allocate.
- Scoped values: the captures read as operands of the call at the lambda's position (protected by R3 when a later
  operand can change their source, an alias's element copied into owned hidden locals), then
  `PinStack.pushScoped(FunctionSlot)` and the uncounted `init` writes; the entry popped by the call's operation frame
  after the register reads (`OwnershipFrames`); `LoopConflicts` treats the captures as operand reads for E0289.
- Every retain site of F11 rule 6 (locals, returns, cells, constructions, elements, captures of allocating lambdas,
  hidden capture locals of direct lambdas) goes through `FunctionValue.retain`, which copies a scoped value; the
  borrow checker records a borrowed scoped reference at its read and checks it at its last use.
- E0294 relaxed to direct lambdas, static methods of the snippet's class (amendment 36);
  `snippets/lambdaCalledWhereWritten` now runs.

**Tests.**

- `ScopedValueCoverageTest` (new: table 5's rows for this step, and every file of `functions/scoped/`, each run with the
  checker on and off, outputs compared); `CaptureCoverageTest` (direct and scoped forms; the row of a scoped lambda
  capturing a collection on the path of an enclosing `for var` with a later operand writing through the alias: E0289);
  `CalleeCoverageTest` (a scoped parameter as callee); `CheckerTest` (forms; E0289's new case); `FunctionIdentityTest`
  (changing a lambda from allocating to direct or scoped shifts no identity); `BorrowChecksTest` (a generated use after
  the pop, compiled with the checker, fails with the poison error); `FunctionValueBytecodeTest` (a direct lambda's
  `invokestatic`; a scoped argument's push and no `new` in the caller).
- Scripts, `functions/scoped/` (refinement 13), design 3.3's scoped cases: `forEachInRange` with a captured local list
  (holders unchanged); helpers that keep their argument (store into a module variable, return it, return it in `Some`,
  add it to a list, capture it in a stored lambda, pass it to a second helper that stores it), each called after another
  scoped call with more captures has reused the arena object; a helper with a direct lambda over its scoped parameter; a
  scoped lambda capturing a `var` local list assigned by a later argument; one capturing a `for var` alias whose element
  a helper writes through the module variable; three levels of calls with recursion and a second scoped lambda; a trap
  inside a scoped lambda's body (the file ends at the trap; the state after it, arena and pin stack empty and the next
  scoped call working, is an `OwnershipTest` case). `functions/lambdas/`: direct lambdas (called twice, `k` changed
  between the `let` and the calls; `directCapturesAtLet`), the 255-slot fallback (`directTooWideAllocates`), a
  `return`, `break` or trap between the `let` and the calls (`directLambdaLeftEarly`). `snippets/`: a direct lambda
  (`directLambdaInSnippet`), a trap inside one (`trapInDirectLambda`), a stored one (`lambdaStoredInSnippet`, E0294).
  E0289 cases of 3.3 (`apply(fn() => print(xs[0].hp), { x.hp = 99; 0 })`, and through a struct local `team`). A later
  argument that returns after the push (`functions/scoped/laterOperandReturns`).
- `ModuleSizeCheckTest`: direct calls and methods, scoped pushes.

**Existing tests that change.** `snippets/lambdaCalledWhereWritten` (added in step 3 expecting E0294) now runs and
prints its results. Tests and warm-up paths that inspect an allocating lambda keep one by storing it (amendment 38).

**Diagnostics:** E0289's new reach; E0294 narrowed. **Still rejected:** other lambdas in snippets (E0294); members
taking a function (E0230); Java (interim).
**Warm-up paths:** `direct-lambda`, `scoped-call`, `scoped-copy` (a callee storing its scoped parameter),
`trap-in-scoped-lambda`. **Size weights:** the direct method and call, the push and its `init` writes.
**Documents.** `docs/DIAGNOSTICS.md` (E0289, E0294); suite README (`functions/scoped/`).

**Done when** the scoped and direct cases of 3.3 pass with the checker on and off, table 5's rows of this step are
green, and a capturing lambda passed to a helper that only calls it allocates nothing in `FunctionValueBytecodeTest`.

### Step 5 — Members that take a function (about 3,800 lines)

**Goal.** The members milestone 5 deferred: the searches, `removeWhere` and the sorts, with inlining of a lambda
literal passed to any of them.

**For scripts and hosts.** `enemies.removeWhere(fn(e) => e.hp <= 0)`, `xs.sort()`, `xs.sortDescending()`,
`drops.sortBy(fn(d) => d.value)`, `sortByDescending`, `indexWhere`, `find`, `any`.

**Design:** 4.1, 4.2, 4.3 (all but the 100,000-frame test, step 13), F11 rule 6 (an inlined lambda's capture; an
argument of a member of 4.1), 3.2 (row: members of 4.1), 6.8 (E0294 relaxed to inlined lambdas), 11 (E0293, E0285's
`reorder`, E0230's change, E0216, E0284, E0286, W0007), 12 (the `ColumnStorage` members, with refinement 15), 13
(table 4; table 3's inlined form; table 5's two rows). **Read:** `docs/language/09-collections.md` (9.3, 9.9); M5 2.4,
2.6 ("Loops"), 3.1 (rules 2 to 7), 3.2; the classes `CollectionMember`, `CollectionBinder`, `CollectionLoops`,
`CollectionLowering`, `ElementPlaces` (path resolution), `LoopConflicts` (rule 7), `CollectionLoopEmitter`,
`HoistedColumns`, `ColumnStorage`, `Columns`, `ColumnShape`.

**Classes.**

- `internal.semantics`: the eight members in `CollectionMember` and `CollectionBinder` (expected types: `fn(T) ->
  bool`, `fn(T) -> K` with `K` from the body then E0293); places for `removeWhere` and the sorts (E0284, E0216, E0286),
  E0230 for `removeWhere` on arrays and every member on maps; `LoopConflicts`: E0285 (`change the length of`,
  `reorder`) and W0007 for them; an inlined body is other code for rules 4 and 7.
- `internal.lowering`: the searches as loops without `var` (the collection an operand protected by R3, lent if pinned;
  elements borrowed; `find`'s result owned); `removeWhere` and `sortBy` in 4.2's steps (path resolved, checked and
  pinned root first; pass 1 writing every mark or key; the pins undone; pass 2 in the runtime); inlining of a lambda
  literal into the member's loop (its parameter bound to the element, its captures read per 3.2, `return e` storing the
  per-element result, unwinding to the body's entry depth and releasing the body's owned locals, no frame of its own);
  any other function called through its value per element.
- `support.ColumnStorage` (and `Columns`): the marks (a bit set allocated at the first `removeWhere` with the
  capacity, grown with it, never copied by a detach), `markForRemoval(IZ)` (refinement 15), `removeMarked()`,
  `checkUnpinned()` (amendment 42); the key scratch and `setIntKey(II)`, `setFloatKey(IF)`,
  `setReferenceKey(ILjava/lang/Object;)`; `sortByKeys(Z)` and `sortElements(Z)`: one stable merge sort of a
  permutation, written in the runtime (never `Arrays.sort`), with `Float.compare` order for `f32` and `compareTo` for
  strings, then every column permuted in place by its cycles; the string key scratch cleared after; the scratch per
  refinement 11, with `ColumnShape`'s Javadoc (which calls the class immutable) updated to say what it holds and why,
  and the cost (the scratch arrays per installation and shape) recorded in the step's report.

**Tests.**

- `ColumnStorageTest`: marks (every index written; stale marks from an abandoned pass never read), `removeMarked`
  releasing removed counted entries and neutralising freed entries; the merge sort (stability, NaN, `-0.0` and `0.0`,
  descending, permutation cycles over each column kind, a million elements without recursion).
- `FunctionMemberCoverageTest` (new, table 4); `CaptureCoverageTest` (inlined form); `ScopedValueCoverageTest` (the
  inlined-capture and member-argument rows); `CheckerTest` (E0293, E0285 with `reorder`, W0007, E0230 on arrays and
  maps, inlined bodies as other code); `OwnershipTest` (a predicate that traps leaves nothing removed and `VmInvariants`
  exact; the next `removeWhere` with an always-false predicate removes nothing; after `collection modified during
  iteration` from a predicate, the next statement's `add` on the same list works, design 4.3); `CollectionBytecodeTest`
  (an inlined search is one loop with no call through a value).
- Scripts:
  - `collections/searching/`: `indexWhere`, `find`, `any` over each element kind, inlined and called, empty
    collections, the first match only; a search over a list pinned by an enclosing `for var` whose predicate writes the
    list (`collection is borrowed`); a predicate held in a module variable that it reassigns.
  - `collections/removeWhere/`: design 4.3's cases (structs, sum types, nested lists and function values as elements;
    none, some, all removed; order kept; a predicate reading the length through the module variable; writing
    `enemies[0].hp`; adding to or assigning the list: `collection modified during iteration`; trapping on the third
    element; `squads[0].members.removeWhere(fn(m) => { squads.clear(); false })` and `squads = []`; an inlined block
    body returning from inside a `for var` over another list; a list shared with a `let` local; E0285 in a `for var`
    over the same list and the trap at step 2 through a call; a predicate calling `removeWhere` on the same list and on
    another).
  - `collections/sorting/`: `sort()` on `Array<i32>`, `List<f32>`, `List<string>`; descending; `sortBy` with `f32` keys
    holding NaN, `-0.0` and `0.0`, equal keys, ascending and descending; a trapping key function (no element moved); a
    key function that sorts another list; E0293 for `List<vec3>` and for a `vec3` key; E0286 on a host array; E0284 on a
    call's result; E0216 for sorting a `let` local; E0285 with `reorder` for a sort in a `for var` over the same list;
    the `squads` case for `sortBy`.
  - `snippets/`: a lambda inlined into a member in a snippet; another lambda in a snippet stays E0294.

**Existing tests that change.** `collections/lists/sortIsNotAMember` and `searchIsNotAMember` are deleted (E0293 and
the working members replace them); `removeWhereIsNotAMember` keeps only arrays and maps.

**Diagnostics:** E0293; E0285's verb; E0230, E0294 narrowed. **Traps:** the two collection traps, reached by the new
members.
**Warm-up paths:** `search-called` (a non-inlined predicate), `remove-where`, `sort-elements`, `sort-by`,
`trap-in-remove-where`. **Size weights:** the search loop, the two passes, the sort calls, an inlined body.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (directories).

**Done when** every case of 4.3 but the allocation test has a script or a Java test, and table 4 is green.

### Step 6 — Java callbacks and unavailable functions (about 3,400 lines)

**Goal.** A function value passes to Java wherever a declared functional interface is expected, as a frozen copy
behind a proxy; and a function value of an installation that failed traps with `function unavailable`.

**For scripts and hosts.** `Callbacks.runNow(fn() => print("now"))`, `callbacks.store(onTick)`, lambdas taking
their parameter types from the interface's method; proxies of named functions keep their identity; calls back from
Java are nested host entries.

**Design:** 5.1, 5.2, 5.3, F8, F11 rule 6 (the Java row), 2.3 (`function unavailable`), 2.5 rule 1 (retiring slots;
refinement 2), 8 (adapter methods carry no module), 10.1 (`TrapKind.FUNCTION_UNAVAILABLE`; the Javadoc warnings),
10.2 (`JavaAdapter`, adapter units), 10.3 (`JavaAdapter`), 11 (E0292; E0290 with several candidates), 12
(`JavaAdapter.toJava`, the `checkcast`, adapter units audited; the allowlist chapter's `Object.<init>` row is step
15's), 13 (Java callbacks
tests; fixtures; table 2's callback row; table 5's Java row; the sandbox's adversarial scripts). **Read:**
`docs/language/10-java-integration.md`; `docs/design/05-03-class-loading.md`, `05-05-calls.md`,
`05-15-declared-java-classes.md`, `05-16-struct-records.md`, `02-public-api.md`; the classes `HostInterfaces`,
`OverloadResolver`, `JavaCallArguments`, `JavaMemberBinder`, `JavaEmitter`, `RecordLowering`, `HostEntry`,
`GlobalBridgeCompiler`, `GlobalBridgeEmitter`, `ScriptClassLoader`, `ModuleInstaller`, `InstalledModule`, `Engine`,
`EngineState`, `StandardTestHost`, `TestScriptParser`.

**Classes.**

- `internal.semantics`: host functional interfaces as expected types (5.1: the exact mapping, erasure for generic
  interfaces, the `vm.function` test of `HostInterfaces`), a lambda's parameter types from the method, E0292, overload
  resolution with function arguments (a lambda without written types only with one candidate of the arity; E0290
  otherwise); Java parameters, host function parameters and Java field stores.
- `internal.lowering` and `internal.codegen`: the conversion as an operand of the Java call: `JavaAdapter.toJava` on an
  adapter linkage entry, then `checkcast` to the interface; record components read and records built by the adapter.
- `support.JavaAdapter` (new): `toJava(FunctionValue)Object`: freezing (F8: an installation constant or immortal value
  as is; otherwise an identity-memoised work list copying every mortal or scoped counted object reached into immortal
  copies), the proxy (`MethodHandleProxies.asInterfaceInstance` over a host entry around null checks around the
  adapter method bound to the frozen value), the proxy cache in the installation constant's slot (one interface;
  amendment 52).
- `internal.runtime.AdapterUnits`: the engine's adapter units, one per interface (the exact mapping gives each
  interface one function type), generated under the engine's lock at the host's depth when a module or snippet that
  converts to the interface is installed or linked, each in a loader of its own, `<adapter I>`, kept by
  `EngineState.adapterOf`; `SandboxAudit` audits them like the global bridges (amendment 51).
- `LinkageRequest.JavaAdapter(DeclaredClass functionalInterface)`: the VM's converter to the interface.
- `Engine.Builder.build()`: one proxy per declared host functional interface over a throwing handle, called once, the
  converter's chain of handles called once around a stand-in adapter, and the pre-linking of the adapter's call shape
  (5.2's warm-up; amendment 54).
- Failed installations (2.5 rule 1): the installer retires every slot of the installation
  (`FunctionSlot.retire(String moduleName)`, amendment 52) before freeing its name: the target becomes a handle of the same type that traps with `function unavailable` inside
  the target. `TrapKind.FUNCTION_UNAVAILABLE`, `Traps`.
- **Attribution of `function unavailable`** (design 2.5, 8): `ScriptTrap` takes its module from its innermost script
  frame, which for a retired target is the caller's (a script line, or nothing behind a Java proxy). The retired
  handle therefore throws a trap created with an explicit module, the failed installation's: a new
  `ApiAccess.Factory.newScriptTrap(TrapKind, String moduleName)` over a new package-private `ScriptTrap` constructor.
  The trap's script frames are unchanged, so its innermost frame stays the line of the call through the value, which
  the `expect trap` directive checks; `ScriptTrap.moduleName()`'s Javadoc gains the exception (a trap of a function of
  a failed installation names that installation's module).
- Public API: Javadoc warnings on `Vm` and `Engine.Builder.declareClass` (functional interfaces) about threads, in
  `vm.function`'s words.
- Test support: the directive `// expect install trap: DESCRIPTION` (refinement 3) in `TestScriptParser`,
  `Expectation`, `Outcome` and `StandardTestHost`; fixtures, each with its README row (amendments 49 and 50):
  - in `be.imgn.script.CallbackFixtures` (a host interface must be in a package exported to every module), interfaces
    `IntCheck` (`boolean test(int)`), `Callback` (`void run()`), `PositionVisitor` (`void visit(Spot)`),
    `PositionShift` (`Spot shift(Spot, int)`), `Producer` (`String get()`) and `TwoMethods` (two abstract methods),
    and the record `Spot`, mapped to `vec3` after `AltPosition`, declared on every test engine;
    `java.util.function.LongUnaryOperator` and `Predicate` declared too, for E0292's reasons;
  - in `testsuite.fixtures`, `Callbacks`: static `runNow(Callback)`, `check(IntCheck, int)`,
    `visitAll(PositionVisitor)`, `shifted(PositionShift, int)`, `runCatching(Callback) -> boolean` (calls the
    callback, catches a `ScriptTrap`, returns whether it ran without one), `choose(IntCheck)` and `choose(Callback)`,
    and `refuseLong(LongUnaryOperator)`, `refuseTwoMethods(TwoMethods)`, `refusePredicate(Predicate<Creature>)`, one
    for each reason of E0292; instance `store(Callback)`, `runStored()`, `produce(Producer)`;
  - `Creature` (`Creature(string name)`, ``s `hp` and `onDeath`, a nullable `Callback`, and `die()`),
    declared on every test engine: `Predicate<Creature>` erases to `test(Object)`, E0292's third reason; step 11's
    `entityHit` takes it too;
  - a host function of the test engines taking a `Callback` (`callTwice`), for "a host function taking an interface".

**Tests.**

- `internal.runtime.JavaCallbacksTest` (amendment 55): the same named function converted twice gives the same proxy;
  a capturing lambda gives a frozen copy unaffected by later changes of what it captured; a capture of a list holding
  each of 40 lists twice freezes 41 storages and the value (counted through `RuntimeHooks`); a proxy of a failed installation traps
  with `function unavailable`, whose `moduleName()` is the failed module's and whose innermost frame is the caller's;
  a proxy called while a script runs is a nested entry; an exception of a record accessor in an adapter reaches the
  Java caller unchanged, with no module. (The snippet that passes a published function to Java and is collected after
  eviction is step 10's: no snippet can pass a function to Java before publications exist.)
- `PinStackTest` or `JavaCallbacksTest`: freezing a popped scoped value fails with the poison error (step 1's list
  completed). `ScopedValueCoverageTest` (the Java row: `fn outer(f: fn()) { inner(fn() => f()); }` with
  `inner` storing for Java); `CalleeCoverageTest` (a callback from Java as the effect); `VmInvariants` walks the frozen
  values behind proxies cached in installation constants.
- `SandboxAuditTest`: adapter units; a conversion to `java.util.function.Function` (E0292: `Object` is not declared);
  to an interface of an undeclared class; `TestScriptParserTest`, `StandardTestHostTest` (the install-trap directive,
  with every rule of refinement 3 but batches, which are step 9's).
- `WarmUpCoverageTest`: a first conversion to an interface and a first proxy call, deep in the recursion.
- Scripts:
  - `java/callbacks/`: each fixture interface with a lambda and a named function; record parameters and results;
    E0292 for each reason (`refuseLong`, `refuseTwoMethods`, `refusePredicate`);
    overloads with function arguments and E0290 with two candidates; `callTwice`, a host function taking an
    interface; a Java field of an interface type assigned; `Callbacks.runCatching` over a callback that traps, then
    the script going on.
  - `functions/scoped/` (refinement 13), design 3.3's scoped cases through Java: a helper passing its argument to
    `callbacks.store`, then `callbacks.runStored()` after another scoped call has reused the arena object; Java
    calling a script callback that passes its own scoped lambda and traps, Java catching the trap
    (`Callbacks.runCatching`), the helper calling the first lambda again.
  - `traps/functionUnavailable`: a module whose initialiser stores a lambda with `callbacks.store` and then traps
    (`expect install trap`), then a section calling `callbacks.runStored()` (`expect trap: function unavailable`).

**Existing tests that change.** `java/callbacks/valueNotYetConverted` and `lambdaNotYetConverted` are deleted; the
working conversions replace them.

**Diagnostics:** E0292; E0290's second case. **Traps:** `FUNCTION_UNAVAILABLE`.
**Warm-up paths:** `java-conversion`, `proxy-call`, `function-unavailable`. **Size weights:** the conversion.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (fixtures, the directive, `java/callbacks/`).

**Done when** every Java-callback test of design 13 passes, a frozen copy shares nothing mortal with the VM, and
`function unavailable` has its script.

### Step 7 — Exports (about 1,300 lines)

**Goal.** `export` on every kind of declaration, with the rule that an export uses no private type, and each
installed module's interface in the snapshot, ready for importers. Nothing is imported yet: `import` and `from` stay
rejected by the parser until step 8.

**For scripts and hosts.** `export struct`, `export enum`, `export const`, `export let`, `export var` beside `export
fn`; each behaves in its own module as without `export`; `vm.function` and `vm.call` over exported functions whose
signatures hold exported structs and enums.

**Design:** 6.1 (the `export` forms, what an export makes visible, types export their members, E0305), 6.7 (private
names), 10.3 (`ModuleInterface` in the snapshot), 11 (E0305; E0108's template; the `E03xx` range), 13
(`modules/exports/`, the part without importers). **Read:** `docs/language/02-source-files-and-modules.md`,
`05-declarations.md`, `11-scopes-snippets-and-modules.md` (11.3); `docs/design/05-01-engine-and-vm.md`,
`05-08-modules-and-global-scope.md`; the classes `Parser`, `TopLevelItem`, `ModuleSyntax`, `FunctionDeclaration`,
`TypeDeclaration`, `StructSymbol`, `SumTypeSymbol`, `ModuleVariableSymbol`, `ConstantSymbol`, `Checker`, `Signature`,
`VmDefinitions`, `Compiler`, `ExportedFunction`, `ModuleInstaller`, `InstalledModule`, `HostCalls`, and the tests
`HostCallsTest`, `RecordMappingTest`.

**Classes.**

- `internal.syntax`: `export` before `struct`, `enum`, `const`, `let` and `var`: an `exported` flag on
  `StructDeclaration`, `EnumDeclaration` (`TypeDeclaration.exported()`), `Statement.ConstantDeclaration` and
  `Statement.VariableDeclaration`, whose spans then start at the `export`; E0108's new template
  (`DiagnosticCode.ONLY_DECLARATIONS_EXPORTED`) for `export` before a statement or `let _` at the top level, where
  only the `export` is reported and skipped, and for `export` in a block or a snippet as before (before `import` and
  `on` too once they parse: steps 8 and 11 add those scripts); `export global` is reported once and skipped as a whole
  until step 10 (amendment 59).
- `internal.semantics`: E0305 over every exported declaration's signature at any depth (a function's parameters and
  result, a variable's or constant's type, a struct's fields, a variant's fields, a method's or operator's signature,
  through `Option`, `Result`, collections and function types), naming the declaration's kind (`ExportChecks`,
  amendment 60); `BoundModule.exports()` lists the symbols of the exported declarations in source order.
- `internal.vm` and `VmDefinitions`: `ModuleInterface(moduleName, exports)` of `ModuleExport`s (amendment 61): an
  installed module's exports with their signatures, layouts and constant values, carried by the compilation result and
  added to the snapshot (`GlobalScope.moduleInterface(name)`, `moduleInterfaces()`) when its initialiser returns, never
  for a failed installation; every installed module has one, with or without exports. A constant whose value holds a
  function records its type only: importers link its value rather than fold it (design 1.2 rule 5, step 8).
- Public API: `vm.function` resolves exported types in signatures as before; nothing new in its contract.

**Tests.**

- `ParserTest` (each export form; E0108 before a statement), `CheckerTest` (E0305 for each declaration kind and through
  `Option<List<Hit>>` and a function type), `GlobalDefinitionsTest` (a module's interface in the snapshot after install,
  with its signatures, layouts and constant values; absent after a failed installation), `VmTest` (`vm.function` over a
  function of exported types of every kind).
- Scripts, `modules/exports/`: each declaration kind exported and used in its own module as before; E0305 for each
  declaration kind and through `Option<List<Hit>>`; E0108 before a statement; `globalscope/publishing/
  exportGlobalNotYet` (interim).

**Existing tests that change.** `HostCallsTest` (its `Point`, `Outcome` and `Bag`, the last in
`aFunctionWhoseSignatureHoldsACollectionCannotBeCalledFromTheHost`, and its `Rule` in step 2's
`aFunctionWhoseSignatureHoldsAFunctionTypeCannotBeCalledFromTheHost`) and `RecordMappingTest` (its `Outcome` and
`Local`) export functions over private types, which E0305 now rejects: their types become `export`ed, the assertions
unchanged (the review found no other exported function over a private type in the suite, the examples or the
benchmarks). `functions/exportNonFunction` moves E0108 to an exported statement with the new message;
`modulevariables/exportVar` becomes a test of an exported variable used in its own module (step 8 adds the read from
another module). `ParserTest`'s `anExportedStructIsReportedAndKept`, `anExportedEnumIsReportedAndKept` and
`onlyFunctionsCanBeExported` become tests of exported declarations and of exported statements.

**Diagnostics:** E0305; E0108 changed; the `E03xx` range in `docs/DIAGNOSTICS.md`'s header. **Still rejected:**
`import`, `from` (parser, until step 8); `export global` (interim file).
**Warm-up paths:** none new. **Size weights:** none.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (`modules/exports/`).

**Done when** every export form compiles and runs in its module, E0305 covers every declaration kind, and every
installed module's interface is in the snapshot.

### Step 8 — Imports (about 3,300 lines)

**Goal.** Modules that use what others export: `import` and `from ... import`, qualified names and types,
cross-module calls, values and variable reads through linkage, isolation, and the release of a failed installation's
cells.

**For scripts and hosts.** `import combat;`, `import inventory as inv;`, `from combat import applyDamage, Damage;`,
`combat.log("tick")`, `let slot: inv.Slot = inv.first();`; another module's exported functions and constants of
function type as values; exported variables read-only outside their module.

**Design:** 6.1 (use by importers), 6.2, 6.3, 6.4 (first paragraph: imports name installed modules; E0301; a module
importing itself, E0304), 6.6, 6.7, 1.2 rule 5 (an exported constant of function type linked, not folded), 1.4 (values
through a module name, an import or a `from` import; slots of exported functions targeting the call site's dynamic
invoker), 2.5 rule 2 (refinement 2), 3.2 (row: another module's variable read), 8 (a trap inside another module's
function), 10.3 (`ImportedFunction`, `ImportedVariable`, `FunctionConstant` of another module), 11 (E0117, E0301, E0302,
E0303, E0304's first form, E0215, E0231, E0240, E0210 across modules), 12 (the audit: no other module's class), 13
(`modules/exports/` with importers, `modules/imports/`; table 2's imported-variable row; the adversarial script reaching
another module's private function). 6.5 comes in step 9; until then refinement 4. **Read:** the documents of step 7, and
`docs/design/05-02-generated-code-and-vm-state.md`, `05-05-calls.md`, `05-09-redefinition.md`; the classes `TypeSyntax`,
`TypeResolver`, `BindingContext`, `Scope`, `PredeclaredNames`, `AssignmentBinder`, `GlobalScope`, `DefinitionTable`,
`Dependency`, `VmRuntime`, `Linkage`, `HostCallShapes`, `SandboxAudit`.

**Classes.**

- `internal.syntax`: `TopLevelItem` gains the imports (`ImportDeclaration`, `FromImportDeclaration` *(proposals)*);
  `import` and `from` parse; E0117 for an import after any other item, and in a snippet; `TypeSyntax.Named` with a
  module qualifier (`inv.Slot`).
- `internal.semantics`: the module's imported names (`import m`, `import m as n`, `from m import a, b`) between its own
  names and the global scope (6.3); E0301 against the snapshot's installed modules; E0302 (one message for private and
  missing names); E0303; E0215 for an import binding a predeclared name; E0304 for an import of itself; members through
  a module name (`m.f(...)`, `m.T { ... }`, `m.E.V`, `m.x`, `m.T` in types); E0231 for a module used as a value;
  types of other modules (their symbols come from the snapshot's interface, displayed `combat.Damage`; same-named
  structs of two modules differ, E0210); calls of methods and operators of imported types; E0240 (`it belongs to
  module '%s'`) for assignments, changing methods, field and element writes rooted at an imported variable, and `for
  var` over one; a read of another module's variable as a read from a place (R3) of that module.
- `internal.vm`: `ModuleInterface` gains the identity of the installation (refinement 4).
- `internal.compiler`: `LinkageRequest.ImportedFunction(module, name, signature)` and `ImportedVariable(module, name,
  type)`; `FunctionConstant` gains the module, so that an imported named function and an exported constant of
  function type resolve to the exporting installation's immortal value; a compiled module records each imported
  installation (refinement 4).
- `internal.runtime`: a VM-owned **script call site** (a `MutableCallSite` of the scalarised type, targeting the
  method itself, never wrapped) per exported function, method and operator per installation, reached through
  `Linkage.callSite` by `ImportedFunction`; each new script call site's erased shape pre-linked at install through
  `HostCallShapes` (as step 2 does for value calls), so that no first cross-module call initialises a class;
  `ImportedVariable` resolves to the owner's cell; the slots of exported functions target their call site's dynamic
  invoker (so that M7 retargets one place); `install` checks refinement 4's rule; a failed installation releases each
  counted reference its cells hold (2.5 rule 2) before freeing its name.
- Column shapes built for another module's type record the declaring module's type (`a.Damage`, 6.6 note (a)).
- `SandboxAudit`: a module's class references no other module's class nor any snippet's.

**Tests.**

- `be.imgn.script.ModulesTest` *(proposal)*: imports through the API (`vm.load` in order), the interim install rule
  (`anImporterInstallsOnlyAgainstTheInstallationItWasCompiledAgainst`), a failed initialiser that passed a list to an
  installed module's exported function leaving that list with exactly one holder, `vm.function` on an exported
  function of every kind of export; `b` calling `a.f`, which traps: the trap's `moduleName()` is `a` and `b`'s frame
  is below `a`'s; a function value of a module whose initialiser trapped, stored into another module's variable, then
  called: `function unavailable` whose `moduleName()` is the failed module's (step 6's mechanism).
- `ParserTest` (imports, E0117, qualified types), `CheckerTest` (lookup order, every code above),
  `SandboxAuditTest` (a module class naming another module's class is rejected; a script that tries to reach another
  module's private function gets only what that module handed out), `CalleeCoverageTest` (an imported variable as
  callee), `OwnershipTest` (a cross-module read protected while a call of the owner changes it),
  `ModuleSizeCheckTest` (cross-module calls and reads), `WarmUpCoverageTest` (a first cross-module call, deep in the
  recursion).
- Scripts, in `// module:` sections:
  - `modules/exports/`: `a` exports a `fn`, `struct`, `enum`, `const`, `let` and `var`; `b` imports `a` both ways and
    uses each (calls, construction, matching, field reads and writes of values, methods and operators, constants
    folded, a constant of function type called, variables read as they are now); E0108 before `import`; E0240 for
    each change from another module (assign, `add`, `a.items[0].hp =`, `for var`).
  - `modules/imports/`: `import m`, `as`, `from`; E0117; E0301; E0302 for a private and a missing name (same
    message); E0303 for each conflict of 6.3; E0215; E0304 for `import self;`; E0231; an imported name hiding a global
    one silently, a local hiding an imported one; same-named private structs passed across (E0210); two modules with
    a private `var count`; `b` calling `a.f`, which traps (the file checks the trap's line; its module and frames are
    `ModulesTest`'s); a read of `a.items` while calling `a.addItem()` in the same expression (the old value); imported
    functions as values (by module name and by `from`); design 3.3's case of a function value of a module whose
    initialiser trapped, stored into another module's variable, then called (`expect install trap`, then `expect
    trap: function unavailable`).
  - `functions/scoped/` (refinement 13): a scoped lambda passed to an imported function (allocates nothing), and one
    the imported function stores, called after another scoped call has reused the arena object.

**Existing tests that change.** `modulevariables/exportVar` gains a second module that reads the exported variable.

**Diagnostics:** E0117, E0301, E0302, E0303, E0304 (first form); E0231, E0240 changed. **Still rejected:** `export
global` (interim file); batches (no API yet).
**Warm-up paths:** `cross-module-call` (a script call site linked and called deep in the recursion),
`imported-variable`, `imported-function-value`. **Size weights:** the `invokedynamic` of a script call site, the
imported cell read.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (directories).

**Done when** every case of design 6.9 but the batches and the fingerprints has a script or a Java test, and no
module's class references another module's class.

### Step 9 — Interface fingerprints and batches (about 2,600 lines)

**Goal.** A compiled module installs wherever the interfaces it was compiled against are unchanged, and nowhere
else; several sources load together in dependency order.

**For scripts and hosts.** `engine.compileAll(sources, vm.definitions())`, `vm.loadAll(sources)`; cycles reported on
each import; `DefinitionsChangedException` naming the first changed definition, type, field, variant or default.

**Design:** 6.4 (`compileAll`, `loadAll`, cycles, failing sources, duplicates), 6.5, 6.9 (the batch and fingerprint
cases), 10.1 (`compileAll`, `loadAll`), 10.3 (`ModuleInterface`'s fingerprints), 11 (E0304's second form), 13 (the
`// setup: load together` directive, `modules/loadOrder/`). **Read:** `docs/design/02-public-api.md`,
`05-08-modules-and-global-scope.md`, `05-11-threading-and-snapshots.md`; the classes `Engine`, `Vm`, `Compiler`,
`CompilationException`, `DiagnosticOrder`, `DefinitionsChangedException`, `Dependency`, `ModuleInstaller`,
`StandardTestHost`, `SetupDirectiveParser`, step 7's `ModuleInterface` and step 8's install check.

**Classes.**

- `internal.vm` or `internal.compiler`: interface fingerprints *(class: `InterfaceFingerprints`, proposal)*: per
  recorded definition (a function, method or operator the importer uses: its parameter and result types; a variable: its
  type; a constant: its type and value, functions by identity, amendment 63; plus `let` or `var`, amendment 76) plus
  the layout of every struct and sum type reached at any depth, through fields, variants, `Option`, `Result`,
  collections and function types, each by module and name, computed once per type with the exporter's interface
  (amendments 74, 75); methods are recorded one by one, so adding or changing a method an importer does not call
  changes nothing it depends on.
- `install`: checks before linking that each used module is installed in this VM and every recorded fingerprint, the
  types reached included, equals the installed one, in the order the module first uses them; otherwise
  `DefinitionsChangedException` naming the first difference. Refinement 4's rule and its test are removed. The uses
  and their order are amendment 77's.
- Public API: `Engine.compileAll(List<Source>, VmDefinitions)` (orders sources by imports, earliest first among those
  free; each compiled against the snapshot plus the interfaces of those compiled before it; E0304 on every import of a
  cycle, nothing compiled; on errors one `CompilationException` carrying every source's diagnostics in dependency
  order, sources not importing a failing one still compiled; `IllegalArgumentException` for duplicate module names or
  a module installed in the snapshot) and `Vm.loadAll(List<Source>)` (`compileAll` against `definitions()`, then
  `install` in order, stopping at the first trap, which is thrown; the modules before it stay installed). Javadoc
  with `@since 0.1.0`. `compileAll`'s details are amendment 78's.
- Test support: `// setup: load together` (the file's `// module:` sections load as a batch, amendment 79), with
  refinement 3's rule for an install trap in a batch: it ends the batch, the trapping section and the later module
  sections are not installed, and the runner goes on with the next snippet section only.

**Tests.**

- `be.imgn.script.ModuleBatchesTest` *(proposal)*: ordering (`a → b → c` listed `c, a, b` gives `c, b, a`), cycles of
  two and three modules, diagnostics of several sources in dependency order, sources still compiled beside a failing
  one, the `IllegalArgumentException`s, `loadAll` stopping at the second module's trap (first installed, second and
  third not; loading the second again works).
- `InterfaceFingerprintTest` *(proposal)*: a module compiled against VM 1's `a` (`fn f(x: i32)`) installed in VM 2
  where `f` takes `f32`; `b` using only `a.apply(a.make())` installed where `a.Damage`'s two `i32` fields are swapped,
  a field is retyped, a default changed, or a variant added to an enum reached only through a result: each a
  `DefinitionsChangedException` naming `a.Damage`, never a `WrongMethodTypeException`, through `compileAll([a, b])`,
  `load(a')` in another VM and `install(b)` there; a method added to `a.Damage`, or one `b` does not call changed:
  installs; a called method's signature changed: refused naming it; a compatible install in another VM works.
- `TestScriptParserTest` and `StandardTestHostTest` (the directive; with `expect install trap` in the second of three
  sections: the third is not installed, a later snippet section runs, an `expect:` after the install trap is checked);
  scripts `modules/loadOrder/`: sections listed out of order load in
  dependency order; a cycle (E0304 on each import); a self-import inside a batch.

**Existing tests that change.** `ModulesTest.anImporterInstallsOnlyAgainstTheInstallationItWasCompiledAgainst` is
replaced by `InterfaceFingerprintTest`'s cases of the same situations (refinement 4).

**Diagnostics:** E0304's second form. **Warm-up:** the warm-up compiles its two modules as a batch, and its importer
reaches a struct's method (amendment 80). **Size weights:** none. **Documents.** `docs/DIAGNOSTICS.md` (E0304); suite README (the directive, `modules/loadOrder/`).

**Done when** every batch and fingerprint case of 6.9 passes and refinement 4's interim rule is gone.

### Step 10 — The global scope: publishing and replacement (about 3,400 lines)

**Goal.** Modules publish definitions into the global scope under one owner per path, values taken through a path
follow it, the host permits a module to replace a function, and the host learns which module defined a path.

**For scripts and hosts.** `export global fn spawnWave(...)`, `export global const`, `export global var`, `export
global struct`; snippets and other modules use them; `vm.permitReplacement("roll", "dice2")`,
`vm.definingModule("spawnWave")`, `vm.variable("waveNumber")` (read only).

**Design:** 7.1, 7.2, 7.3, 7.4, 1.4 (values through a global path), 1.6 (identity `global` and the path), 2.1 (path
slots), 2.5 rule 4 (refinement 2), 6.4 (E0310; publications in a batch's later snapshots), 6.5 (fingerprints of
published definitions), 6.8 (snippets see publications; published functions are values in snippets), 8
(`definingModule`), 10.1 (`permitReplacement`, `definingModule`, the changed `variable` and `define*`), 10.3
(`GlobalFunctionValue`, `ScriptFunctionSignature`, permissions in the snapshot), 11 (E0306, E0310, E0240's published
form), 13 (`globalscope/publishing/`, `globalscope/replacement/`, `// setup: permit replacement`; the snippet-eviction
test of Java callbacks). **Read:** `docs/language/11-scopes-snippets-and-modules.md` (11.1, 11.2);
`docs/design/05-08-modules-and-global-scope.md`, `05-09-redefinition.md`, `05-10-snippets.md`, `05-05-calls.md`; the
classes `GlobalScope`, `GlobalState`, `GlobalEntry`, `GlobalPaths`, `DefinitionTable`, `DefinitionRecord`,
`Signature`, `GlobalPathResolver`, `HostCallAdapter`, `HostBridges`, `BridgeLowering`, `VmSnippetCache`, `Vm`, steps
7 and 8's interfaces, call sites and fingerprints.

**Classes.**

- `internal.syntax`: `export global` before every declaration kind; `globalscope/publishing/exportGlobalNotYet`
  deleted.
- `internal.semantics`: published paths checked at compile time (E0306: defined by the engine, the host or a module, a
  namespace (no prefix form, amendment 84); a permitted replacement with another signature or, for a host function, with
  types outside the host's); the module's own code reaches its published definitions by their names; other modules and
  snippets by path (functions called and taken as values, constants folded, a constant of function type linked like an
  imported one (design 1.2 rule 5, the owner from the snapshot as in refinement 14), variables read, E0240 for changes,
  types named, constructed and matched; a host-defined path stays no value, E0207, even after a module replaced it);
  E0310 when a source of a batch uses a path another source publishes without importing it (amendment 87); the
  classes are those of amendment 83, the recorded uses those of amendment 89.
- `internal.vm`: global entries owned by a module (`GlobalEntry`, `DefinitionTable`); `ScriptFunctionSignature`
  *(proposal from design 7.2)* beside `FunctionSignature`; permissions in the snapshot; a module's paths reserved when
  its installation starts (`DefinitionsChangedException` if one was defined since), defined when its initialiser
  returns, freed when it fails (the order of amendment 83); host `define*` of a module-owned path, or one that would
  make it a namespace, throws `IllegalStateException`.
- `internal.runtime`: the `GlobalFunction` linkage of a published function targets the module's script call site;
  `ImportedVariable` per refinement 14; `GlobalFunctionValue` resolves to the installation constant of the VM's path
  slot, which targets the global call site's dynamic invoker; replacement: when the permitted module's initialiser
  returns, the path's call site is retargeted (to the new script call site, or for a host function to the module
  function's host bridge `f$host` inside the same `HostCallAdapter` wrapper) and the module becomes the owner
  (amendments 85, 90).
- Public API: `Vm.permitReplacement(String, String)`, `Vm.definingModule(String)`, `Vm.variable` on published
  variables (`set` throws `IllegalStateException`; types a host variable cannot have refused with
  `IllegalArgumentException`), `define*` refusals; Javadoc with `@since 0.1.0`.
- Batches: `compileAll` adds each source's publications to the snapshot of the sources that import it (amendment 87).
- Test support: `// setup: permit replacement PATH by MODULE`.

**Tests.**

- `be.imgn.script.GlobalPublishingTest` *(proposal)*: `definingModule` for module, host and engine paths and
  namespaces; `vm.variable` reading a published variable, `set` refused, unsupported types refused; host definitions
  of module-owned paths refused; a path reserved between compilation and installation; a failed installation frees its
  paths; `permitReplacement`'s refusals (an engine definition, a non-function); a permission given to `mod3` between
  `mod2`'s compilation and installation; the host redefining a replaced path; a snippet passing a published function
  to Java, unreachable once the snippet cache evicts it (`WeakReference` on its loader), the proxy still working
  (design 13); converting the same published path to the same interface twice returns the same proxy (design 5.2); a
  trap in a replacement function: its `moduleName()` is the replacing module's, its frames the replacement's (design
  7.4); a host function `roll` replaced by a module: `roll` still not a value (E0207, design 7.3). The two tests of
  Java callbacks are in `JavaCallbacksTest` (amendment 97).
- `ModuleBatchesTest`: E0310 and its fix by an import; `InterfaceFingerprintTest`: a published function's changed
  signature or reached layout refused at install.
- `CheckerTest`, `TestScriptParserTest` (the directive), `ModuleSizeCheckTest` (path values).
- Scripts:
  - `globalscope/publishing/`: each kind published and used by another module and by a snippet; E0306 for each
    conflict; E0240 (`it belongs to module 'waves'`); a published function's value in a snippet; inside the
    publishing module, its own names; a published constant of function type called by another module and a snippet.
  - `globalscope/replacement/`: design 7.4's cases (`spawnWave(3)`, `f(3)` and `handlers[0](3)` all run `mod2`'s
    function after replacement, while `waves` runs its own; a host function `roll` replaced by a module function on
    `i32` and one on a record-mapped struct, called by scripts compiled before and after; a trap in the replacement (the
    line; its module is `GlobalPublishingTest`'s); E0306 without permission and with another signature).

**Diagnostics:** E0306, E0310; E0240's published form; E0207 no longer for published functions.
**Warm-up paths:** `path-value-call`, `replaced-host-function`. **Size weights:** the path value.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (the directive, directories).

**Done when** every case of 7.4 passes and `definingModule` names each module-owned path.

### Step 11 — Events: declarations, handlers, raising and dispatch (about 3,800 lines)

**Goal.** Events the host declares on the engine, handlers declared with `on`, raises from the host and from
scripts, dispatch in order with the trap policy and its listener, through the engine's event bridge unit.

**For scripts and hosts.** `Engine.Builder.declareEvent("entityHit", ...)`, `on entityHit(target, damage: i32) {
... }`, `events.entityHit.raise(m, 3);`, `vm.event("entityHit", EntityHit.class)`, `vm.raise(...)`,
`vm.setEventTrapListener(...)`.

**Design:** 9.1, 9.2, 9.4, 9.5, 9.6 (registries holding declared handlers; subscriptions are step 12), F9 (registry
entries: here only installation constants), 3.2 (rows: raising, dispatch), 3.3 (a trap inside a scoped lambda's body
through the dispatcher), 1.6 (handler identities), 8 (handler frames and the listener's attribution), 10.1
(`declareEvent`, `event`, `raise`, `setEventTrapListener`, `EventTrapListener`), 10.2 (`EventRegistry`, the event bridge
unit), 10.3 (`Event`, `EventSubscriber`, `EventSignature`), 11 (E0118, E0307, E0308, E0210 for handlers, E0231, E0230,
E0237's change), 12 (the event bridge unit's audit, its `ScriptTrap` handler), 13 (`events/handlers/`,
`events/dispatch/`, the fixtures, `// setup: event traps continue` and `stop`; table 2's nested-raise row), 9.7 (the
cases listed below). **Read:** `docs/language/12-events.md`; `docs/design/05-12-function-values-events-coroutines.md`,
`05-06-traps.md`, `02-public-api.md`; the classes `Engine`, `EngineDefinitions`, `PredeclaredNames`,
`GlobalPathResolver`, `HostEntry`, `HostInterfaces`, `GlobalBridgeCompiler`, `GlobalBridgeEmitter`, `SandboxAudit`,
`ScriptStacks`, `TestEngines`, `StandardTestHost`.

**Classes.**

- `internal.syntax`: `EventHandler` *(proposal)*, a `TopLevelItem`: `on path(parameters) block`; E0118 elsewhere
  (in a function, a block, a snippet).
- `internal.semantics`: `events` as the namespace of the engine's events (no longer E0237); `events.e` not a value
  (E0231); its members `raise` and, from step 12, `subscribe` (others E0230); handler binding (E0307, E0308, E0210 for
  a written type differing from the event's; parameters as immutable bindings; a body without a result; not top-level
  code for E0239); `raise` as a statement that runs script code (R3, W0007, E0289), in snippets and handlers too.
- `internal.vm`: `EventSignature` on the engine (paths in their own namespace, an event or a namespace of events,
  parameter types of a host function's parameters, at most 255 slots).
- `internal.runtime`: `EventRegistry` (support; one per event per VM, an array of entries replaced on change,
  copy-on-write); its entries are `support.Subscription` objects (design 9.6), created here as the entry class with the
  value, the owner installation, the order key and the cancelled flag, without `cancel()` and without a script type,
  which step 12 adds; the declared handlers of a module registered when its initialiser returns, in declaration order;
  each handler a method `on$entityHit$1` of its module class and an installation constant; the **event bridge unit**
  *(class `EventBridgeCompiler`, proposal)*, compiled once per engine, with one dispatch method per event (a loop over
  the snapshot: skip cancelled entries, record the pin-stack depth, protect the value, `invokeExact`, on a `ScriptTrap`
  unwind and clear the reference return registers and apply the policy, then `unwindTo`) and one host-facing method per
  event with record parameters; the `Event` linkage (an `invokedynamic` to a per-VM constant call site bound to the
  registry, wrapped with the host functions' exception mapping) and `EventSubscriber`; the trap policy (with a listener:
  report each handler trap after its frames are unwound, continue on return, stop on a throw, a non-trap exception
  becoming `java exception` at the raise's line for a script raise and unchanged for a host raise; without one: run
  every handler, then throw the first trap with the later ones suppressed); order by module installation, then
  declaration; each event's call shapes (the `Event` call site and the dispatch `invokeExact`) pre-linked at
  `Engine.Builder.build()` through `HostCallShapes`, so that no first raise initialises a class.
- `ScriptStacks`: handler frames `on entityHit`, `on entityHit.<lambda>`.
- Public API: `Engine.Builder.declareEvent(String, ScriptType...)`, `Vm.event(String, Class<F>)` (the interface's
  method takes exactly the event's Java types and returns `void`; no allocation when no record parameter; a
  `NullPointerException` naming the parameter), `Vm.raise(String, Object...)`, `Vm.setEventTrapListener`,
  `EventTrapListener` (new public interface), each with Javadoc and `@since 0.1.0`.
- `SandboxAudit`: the event bridge unit like the global bridges, its one handler catching `ScriptTrap`.
- Test support: the events `entityHit(Monster, i32)`, `tick(f32)`, `named(string)` and
  `moved(Position)` on every test engine (`TestEngines`), with README rows; `// setup: event traps continue` and `//
  setup: event traps stop`, installing a listener that prints each trap it receives as `event EVENT: DESCRIPTION
  (module MODULE, line LINE)` and returns or rethrows.

**Tests.**

- `be.imgn.script.EventsTest` *(proposal)*: `declareEvent` refusals (a path that is also a namespace, bad types, too
  many slots); `vm.event` with an interface of the wrong types, a `null` argument, a call from a script's Java callback
  (nested); `vm.raise`; listeners that return and that throw; a record parameter whose accessor throws (reaches the host
  unchanged, no handler ran); the state after a handler trap (`VmInvariants`, the next raise works); a handler whose
  scoped call traps, then the next handler's scoped call works, with the arena and the pin stack at depth 0 after the
  raise and `VmInvariants` holding (design 3.3); a handler that raises a JVM `Error` (design 9.5: the dispatch and the
  host's call end, as anywhere else; the later handlers do not run, counts are never too low, M5's rule for an `Error`);
  without a listener, two handlers trapping: the first trap thrown with the second in `getSuppressed()` (design 9.7);
  events at namespaced paths (`player.enteredArea`) declared, raised and handled, with handler frames `on
  player.enteredArea`.
- `EngineTest`, `CheckerTest`, `ParserTest`, `SandboxAuditTest` (the bridge unit; a handler catching anything else
  rejected), `ScriptStacksTest`, `CalleeCoverageTest` (a nested raise as the effect), `TestScriptParserTest`,
  `WarmUpCoverageTest` (a first raise deep in the recursion), `ModuleSizeCheckTest` (raises, handler methods).
- Scripts:
  - `events/handlers/`: `on` with written and inferred parameter types; several handlers per module; E0118 (in a
    function, a snippet), E0307, E0308, E0210; `return;` in a handler; handler frames in a trap.
  - `events/dispatch/`: modules `b` then `a` with declared handlers (installation order, then declaration order); a
    raise from a script, from a handler (nested), from a snippet; a handler raising its own event until `call depth
    exceeded`; traps with no listener (all handlers ran, the first trap thrown), with `event traps continue` (each
    printed, all ran) and `stop` (the remaining handlers did not run); a handler trapping while it pins a list and
    holds a protected value (the state after it in `EventsTest`); a raise inside a `for var` over a module variable a
    handler writes (`collection modified during iteration` or `collection is borrowed`, reported by the policy); E0231,
    E0230 on events; E0108 before `on`; `events/subscriptions/subscribeNotYet` (interim).
  - `functions/scoped/` (refinement 13): a handler whose scoped call traps through the dispatcher, the file ending at
    the trap (its state after the trap is `EventsTest`'s).

**Existing tests that change.** `names/laterNamespace` and `laterNamespaceAsValue` become event tests (E0307 for
`events.anything`, E0231 for `events.e` as a value); E0237 keeps a script on `Coroutine` (`names/laterTypeName` gains
it, or a new file).

**Diagnostics:** E0118, E0307, E0308; E0230, E0231, E0237 changed. **Traps:** `java exception` from a listener.
**Still rejected:** `subscribe` (E0230) and `Subscription` (E0237) until step 12.
**Warm-up paths:** `raise` (a first raise deep in the recursion), `handler-trap`, `host-raise`. **Size weights:** the
raise's `invokedynamic`, handler methods.
**Documents.** `docs/DIAGNOSTICS.md`; suite README (fixtures, events, directives, directories).

**Done when** the 9.7 cases of declared handlers and raising pass and the event bridge unit is audited.

### Step 12 — Subscriptions (about 2,400 lines)

**Goal.** Handlers subscribed and cancelled at run time, held by the registry as counted references, with the
changes during dispatch of 9.5 and the cancellation of a failed installation's entries.

**For scripts and hosts.** `var logging: Subscription = events.entityHit.subscribe(fn(t, d) => log(d));`,
`logging.cancel();`.

**Design:** 9.3, 9.5 (rows: a handler subscribes, a handler cancels), 9.6 (subscription entries, copy-on-write on
`subscribe` and `cancel`, the registry as roots of the recount), F9, F10 (refinement 2), 2.5 rule 3, 3.2 (rows:
`subscribe`, `cancel`), 3.3 (a subscription whose handler cancels itself), 1.1 (`Subscription`: no `==`, no text form,
no map key, not returned to the host), 6.8 (E0309), 10.1 (changed behaviour: `function` and `call` refuse a signature
holding a `Subscription`), 10.2 (`Subscription`), 11 (E0309; E0237 for `Subscription` gone; E0202, E0205, E0232, E0279,
E0283 for it), 12 (`EventSubscriber.subscribe(FunctionValue)`, `Subscription.cancel()`), 13 (`events/subscriptions/`;
table 1's and table 5's registry rows; the randomised test's subscriptions), 9.7 (the cases listed below). **Read:**
`docs/language/12-events.md`; `docs/design/05-12-function-values-events-coroutines.md`; step 11's `EventRegistry`,
`Subscription` entries, dispatch and bridge unit; `VmCounts`, `VmInvariants`, `ModuleInstaller`, `HostCalls`,
`ExportedFunction`.

**Classes.**

- `internal.semantics`: `Subscription` as a type (a reference scalar, not counted; E0202, E0205, E0232, E0279, E0283);
  `subscribe` taking exactly the event's function type (a lambda takes its types from it), returning a `Subscription`;
  `cancel()` its one member; E0309 in snippets.
- `internal.lowering`: `subscribe`'s argument borrowed, and retained by the registry (a scoped value copied) after the
  new array is allocated (F9, R8); an owned one released by the call's operation frame (amendment 99).
- `support.EventSubscriber.subscribe(FunctionValue)` (amendment 100); step 11's `support.Subscription` becomes the
  scripts' handle too: `cancel()` unpublishes, marks, releases and clears the value;
  entries in dispatch order (a module's declared handlers, then its subscriptions).
- `VmCounts` and `VmInvariants`: active entries as roots; each active entry's value held.
- Failed installations: cancel and release the installation's subscriptions and every entry whose value's slot is the
  installation's, whoever owns it (2.5 rule 3); an entry that only wraps such a value stays and traps at each raise.
- Public API: `vm.function` and `vm.call` throw `IllegalArgumentException` for a function whose signature holds a
  `Subscription` (a parameter, a result, a field at any depth), as step 2 made them do for function types (`HostCalls`,
  `ExportedFunction`); the Javadoc says so.

**Tests.**

- `EventsTest` or `SubscriptionsTest` *(proposal)*: subscribe and cancel through the API's raises; copies of a handle
  share the subscription; a cancelled handle keeps no value alive; the registry in the recount.
- `FunctionHolderCoverageTest` and `ScopedValueCoverageTest` (registry rows); `FunctionValueRandomTest` (subscribe and
  cancel); `OwnershipTest`; `VmTest` (`vm.function` and `vm.call` refusing a parameter, a result and a struct field of
  type `Subscription`).
- Scripts, `events/subscriptions/`: subscription and cancel; cancelling twice; handles in variables, fields and
  elements; E0309 in a snippet; E0202, E0205, E0279, E0283 for `Subscription`; two modules with declared handlers and
  subscriptions (`b`'s first, declared before subscribed); a handler that cancels a later handler, an earlier one,
  itself (then reads its captured list whole), and one of another event; a handler that subscribes; each in a nested
  raise, the outer dispatch skipping what the inner cancelled; a module whose initialiser subscribes and then traps
  (`expect install trap`; the next raise does not run it); `a`'s initialiser calling `b.register(fn(m, d) => ...)`,
  where `b` subscribes what it is given, then trapping (`b`'s entry cancelled; later raises run `b`'s other handlers);
  the wrapped case (`b` subscribes `fn(m, d) => f(m, d)`: its entry stays and traps with `function unavailable` at each
  raise, reported by `event traps continue`, or thrown after the other handlers with no listener).
- Scripts, `functions/scoped/` (refinement 13): a helper that subscribes its scoped argument (a heap copy), then a
  raise after another scoped call has reused the arena object.

**Existing tests that change.** `events/subscriptions/subscribeNotYet` is deleted; a script pinning E0237 for
`Subscription`, if any, moves to `Coroutine`.

**Diagnostics:** E0309; E0237 narrowed. **Warm-up paths:** `subscribe`, `cancel`, `dispatch-skips-cancelled`.
**Size weights:** `subscribe` and `cancel` calls. **Documents.** `docs/DIAGNOSTICS.md`; suite README.

**Done when** every case of 9.7 but the allocation test passes and the registry rows of tables 1 and 5 are green.

### Step 13 — Allocation tests, coverage audit and the example (about 1,800 lines)

**Goal.** Prove the allocation claims of design 2.2, 4.2, 9.6 and 13; check the size weights; audit that the tests of
design 13 and the checked cases are complete; write the events example. This step reads every step's warm-up paths
and test lists and every amendment recorded so far.

**Design:** 2.2, 4.3 (the 100,000-frame case), 9.7 (the 1,000-raise case), 13 (allocation, the directories, the
checked cases of 3.3, 4.3, 6.9, 7.4 and 9.7, the five tables), 13's example. **Read:** `docs/design/06-testing.md`;
`NoAllocationTest`, `AllocationProbe`, `ModuleSizeCheckTest`, `CompilerLimitsTest`, `WarmUpCoverageTest`; the
`particles` and `guards` examples in `script-examples`.

**Work.**

- `NoAllocationTest`: generated code of inlined, direct and scoped lambdas, named and capture-free values, calls
  through values, the searches, cross-module calls and raises contains no `new`, `newarray` or `anewarray` (but where a
  rule allows one); measured in `AllocationProbe`'s child JVM as M4 and M5 do (with and without escape analysis,
  minimum of three runs): 100,000 frames of a capturing lambda passed to a helper that calls it, direct lambdas,
  calls through named and capture-free values, `removeWhere`, `sortBy` and each search at a steady capacity, a
  cross-module call, and 1,000 host raises of a 10-handler event allocate less than 1 KiB in total; a capturing
  lambda that is stored allocates exactly its value and its capture arrays.
- `ModuleSizeCheckTest` and `CompilerLimitsTest`: every kind of function code of steps 2 to 12 at N and 2N, with the
  borrow checker on and off, and at the limits by M4's criterion.
- `WarmUpCoverageTest`: every path of the steps has its markers.
- A pass over design 13's directories, the checked cases and the tables: each named case exists where its step or an
  amendment put it, and every scoped case of design 3.3 is in `functions/scoped/` (refinement 13); a missing one is an
  earlier step's gap, added here and recorded as an amendment.
- The example `script-examples/src/main/java/be/imgn/script/examples/events/`: a host whose monsters raise `entityHit`
  and `entityDied`; a `combat` module exporting damage rules; `achievements` and `loot` modules importing it, handling
  the events with declared handlers and subscriptions; `loot` sorting drops with `sortBy` and removing expired ones
  with `removeWhere`; a host-side timer to which a script passes a callback; the sources loaded with `loadAll`; a
  `main` printing the transcript; `EventsExampleTest` comparing it with a golden file.

**Documents.** Suite README checked against the tree; `script-examples/README.md` lists `events`.

**Done when** the measured allocation is below the bound, no case of design 13 is missing, and the example's
transcript test passes.

### Step 14 — Benchmarks (about 1,400 lines)

**Goal.** The benchmarks of design 15 with their Java baselines, under M4's noise rule, recorded in
`docs/milestones/06-modules-functions-events/benchmarks.md`; and reruns of earlier benchmarks against their last
recorded numbers.

**Design:** 15. **Read:** `docs/milestones/05-collections/benchmarks.md`, `04-data-types/benchmarks.md`,
`02-vm/benchmarks.md`; `Scripts.java`, `ListBenchmark.java` and `CallOverheadBenchmark.java` in `script-benchmarks`.

**Classes** (`script-benchmarks/src/main/java/be/imgn/script/benchmarks/`): `FunctionValueBenchmark`
(`callMegamorphic` ≤ 1.5×, 0 B/op; `callMonomorphic` reported), `RemoveWhereBenchmark` (`inlined` ≤ 1.25×, 0 B/op;
`ArrayList.removeIf` reported), `SortBenchmark` (`sortBy` ≤ 1.5×, 0 B/op; `sortInts` ≤ 1.10×, 0 B/op),
`EventBenchmark` (`dispatch` ≤ 2.0×, 0 B/op; mortal handlers reported), `ModuleBenchmark` (`crossModuleCall` ≤ 1.10×,
0 B/op), `LambdaBenchmark` (`scoped` ≤ 1.25×, 0 B/op; `create`, B/op reported), `JavaCallbackBenchmark` (`call`,
reported), each with the Java baseline design 15 names in the same class. The workloads design 15 leaves open
are amendment 110's.
**Run.** `./mvnw -B -pl script-benchmarks -am package -DskipTests`, then each benchmark on the built jars with
`-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`. A threshold is missed only when the lower bound of the script's 99.9% interval
divided by the upper bound of the baseline's exceeds it; an interval wider than 5% of its score reruns the pair with
`-f 5`. "0 B/op" means `gc.alloc.rate.norm` below 0.5, or, for a call of a millisecond or more,
JMH's bookkeeping alone (amendment 111). Reruns against their last recorded numbers:
`CallOverheadBenchmark` and `SnippetBenchmark` (M2, M5's reruns), `BridgeBenchmark` (M4, M5's rerun), and M5's
`StructArrayBenchmark`, `ListBenchmark`, `MapBenchmark` and `CopyOnWriteBenchmark` (the retains, releases and
protections now go through `Counted`; design F11 rule 9 states an immortal retain costs one test more).

**Documents.** `benchmarks.md`: machine, JDK, command lines, a summary table (score, error, allocation, ratio,
threshold, verdict), a section per benchmark, and the reruns against their earlier numbers. A missed threshold or a
slower rerun is recorded with its numbers and, where found, its cause, for the implementation review; the step does
not tune code to pass and does not change a threshold.

### Step 15 — Documents and final check (about 3,300 lines of documentation)

**Goal.** Bring `docs/language/` and `docs/design/` up to date with M6, as design 19 lists, with this plan's
refinements and amendments, and verify the milestone as a whole before the implementation review. This step reads
the traceability table and every amendment. It may end in two commits, the language reference first, then the design
chapters with the final check.

**Design:** 19, 16 (alternatives worth keeping in the chapters), 17, 18. **Read:** each chapter named there; the
amendments.

**Language reference.** `02-source-files-and-modules.md` (imports, batches, failed installations); `04-types.md`
(function types, `Subscription`); `05-declarations.md` (5.1, 5.3, 5.4, 5.5 exports; constants of function type; 5.8
points to 12); `06-expressions.md` (6.11: lambdas, captures, W0008, calls through values, identities, and the
performance note on what allocates, including a callee that stores a scoped parameter several times);
`09-collections.md` (9.3 the new members, 9.9 trimmed); `10-java-integration.md` (functions as Java callbacks,
freezing, threads); `11-scopes-snippets-and-modules.md` (11.1 publishing and replacement, 11.2 snippets, 11.3
modules); `12-events.md` (rewritten: declarations, handlers, subscriptions, raising, order, changes during dispatch,
traps and listeners, the wrapped function of a failed installation); `16-grammar-summary.md` (function types,
lambdas, imports, `export global`, handlers, type paths); the index `docs/language/README.md`. Every example is
checked against the implementation through a scratch script test, not committed.

**Design chapters.** `02-public-api.md`; `04-data-layout.md` (function-type scalars, counted columns);
`05-01-engine-and-vm.md` (no negative dependencies); `05-02-generated-code-and-vm-state.md` (linkage kinds, counted
objects, the arena); `05-03-class-loading.md` (adapter units, the event bridge unit);
`05-04-compiler-runtime-allowlist.md` (design 12's rows under their final names, refinements 10 and 15, every
amendment, and the unused `Object.<init>` row of adapter classes removed, design 12); `05-05-calls.md` (script call
sites, calls through values, pre-linking, proxy warm-up); `05-06-traps.md` (`function unavailable` and its explicit
module, handler traps, listeners); `05-08-modules-and-global-scope.md` (interfaces and fingerprints, ownership of
paths, path values, replacement); `05-12-function-values-events-coroutines.md` (slots, scoped values, freezing,
dispatch); `06-testing.md` (the new directives, fixtures, the five tables, the injected mortal value, the arena's
checking mode); the index `docs/design/README.md`; `docs/DIAGNOSTICS.md` (checked whole); `script-examples/README.md`.

**Final check.**

- `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean tree; the examples' transcripts.
- The traceability table below: each design section's step is done; each refinement and amendment is in the
  documents of this step.
- `docs/DIAGNOSTICS.md`: every code of the tables above has its entry and its script; the `E03xx` range in the
  header; the suite README matches the tree (directories, directives, fixtures, events).
- No interim file is left (`NotYet` in a file name), no interim rule in code; a sweep for stale comments and Javadoc
  ("function values come later", "not supported yet" for `events`, E0108's old text, `Storage` where `Counted` is
  meant) fixed where found.
- The root `README.md`: its "**Status:**" line says what M6 adds (modules with imports and exports, the global scope,
  function values and lambdas, events, Java callbacks), in the style of the line as it stands.
- `docs/MILESTONES.md` is left to the main session.

## Risks

- **Counts wrong, or a borrowed function value released or changed under its reader** (M5 needed three design rounds
  for its rules; F11 is new). Both checkers are extended before any rule (step 1); step 2 generalises every counting
  path through one sealed `CountedType` and runs tables 1 and 2 with a mortal value injected from Java as well as
  named values; tables 1 to 5 are generated over every combination and grow with each step that adds a holder or a
  place; the capture-version check (refinement 10) and the arena's poisoning (refinement 9) catch a missed retain at
  its first use; `FunctionValueRandomTest` checks the recount after each random step. Steps 1–5 and 12.
- **A scoped value outliving its arena entry** (a missed retain site of F11 rule 6). Rule 6's list is table 5, one row
  per site, each run with the checker on (fresh objects, poisoned on pop) and off (real reuse by a lambda with more
  captures), outputs compared, and every scoped script of design 3.3 lives in `functions/scoped/`, which the table
  also runs both ways (refinement 13); `VmInvariants` checks that no root reaches a scoped value and that the arena
  matches the pin stack after every host entry. Steps 1, 4, 5, 6, 8, 11, 12.
- **Steps 3, 2 and 5 are the largest** (about 4,200, 3,900 and 3,800 lines: lambdas with inference, captures and
  identities; counted scalars, function types and constants; the members with inlining), and steps 8 and 11 are close.
  Each has a cut an interim rule closes (lambdas absent before step 3; E0294 in snippets and the allocating forms after
  step 3; E0230 for the members before step 5; `import` rejected by the parser between steps 7 and 8). A step that runs
  out of time follows the rule at the top of this plan: it commits a green point of its own list, and the same agent
  finishes the step in a second commit, recorded as an amendment; no step is added.
- **The generalisation to counted scalars** (refinement 6) missing a site of M5's lowering, which would let a function
  scalar through without its retain or release. Several M5 sites test `instanceof CollectionType` directly rather than
  through `Layouts.holdsCollection`, and none is a switch, so a new type would silently take the "not counted" branch.
  Step 2 therefore introduces the sealed `CountedType`, replaces every such test that means "counted", classifies the
  others in its report, and runs tables 1 and 2 with a mortal value injected from Java (refinement 16): a missed site
  is a wrong count in `VmInvariants` or a borrow-checker failure in step 2, not in step 3. Steps 2, 3.
- **Calls through values and the return registers**: a value call returning a compound value must read the registers
  right after `invokeExact`. `RegisterDiscipline` checks every class of the suite; `FunctionValueBytecodeTest` pins the
  shape. Step 2.
- **Pre-linking and proxy warm-up** missing a shape, so a first call deep in a recursion spins `LambdaForm`s or
  defines a class under a script's stack. `WarmUpCoverageTest` makes each first use deep in `ClassInitialisationProbe`
  and checks that nothing is initialised after the warm-up. Steps 2, 6, 8, 11.
- **Freezing**: sharing a mortal or scoped object with Java, or exponential copies. The identity-memoised work list;
  the shared-lists test; the frozen-copy row of table 5; `VmInvariants` walks the cached proxies' values. Step 6.
- **Layout changes passing install silently** (the round-1 blocker). Refinement 4 refuses any other installation until
  step 9's fingerprints exist; `InterfaceFingerprintTest` covers the swaps, retypes, defaults and variants of 6.9,
  through every path that compiles and installs separately. Steps 8, 9.
- **A cross-module class reference** breaking isolation or M7's unloading. `SandboxAudit` rejects any reference from a
  module's class to another module's or snippet's class, on every class of the suite. Step 8.
- **Dispatch under changes and traps**: a handler cancelling, subscribing or trapping mid-dispatch. The snapshot array,
  per-handler protection and `unwindTo`, the 9.7 cases in nested raises, the listener directives. Steps 11, 12.
- **A failed installation leaving a value, a cell, a path or an entry behind.** Refinement 2 places each part of 2.5
  with the boundary that can hold it, each with its script through the install-trap directive (refinement 3) and its
  `VmInvariants` check after the failed host entry. Steps 6, 8, 10, 12.
- **Code size** of lambda methods, handlers and inlined bodies underestimated, so that a module the size check admits
  fails at class definition. The N/2N test from step 2, extended by every step, and step 13's limits. Steps 2–12.
- **Missed thresholds**: `callMegamorphic` (an `invokeExact` of a non-constant handle against Java's megamorphic
  interface call) and `EventBenchmark.dispatch` (a host entry plus ten such calls) are at risk, as design 15 says, and
  the counted-object refactor may slow M5's retains. Recorded with their numbers for the implementation review, which
  decides between a fix and a documented exception; the step does not tune code to pass. Step 14.
- **Misnamed classes in this plan.** Names marked *(proposal)* are proposals; an agent that finds an existing class
  serving the purpose, or a better name, uses it and records an amendment. Every step.

## Traceability

| Design section | Steps |
|----------------|-------|
| Introduction, scope | 1–12 (features), 15 (documents) |
| 1.1 Function types | 2 (types, holders, refusals), 12 (`Subscription` beside them) |
| 1.2 Lambdas | 3 (syntax, inference), 6 (expected types from Java interfaces), 12 (from `subscribe`) |
| 1.2 rule 5 Constants of function type | 2 (named functions), 3 (capture-free lambdas), 7 (exported: type only), 8 (linked by importers), 9 (fingerprint), 10 (published) |
| 1.3 Captures | 3 (allocating), 4 (direct, scoped), 5 (inlined) |
| 1.4 Named functions as values | 2 (own functions, E0239), 3 (E0207's hint), 8 (imported), 10 (published, path values) |
| 1.5 Calls through function values | 2 |
| 1.6 Identity | 2 (named), 3 (lambdas, fingerprints, golden test), 4 (forms shift nothing), 10 (`global`), 11 (handlers) |
| 2.1 Representation | 1 (runtime), 2 (slots of named functions), 3 (lambda methods), 8 (exported: call-site invokers), 10 (path slots) |
| 2.2 Creation and allocation | 2 (named), 3 (capture-free, allocating), 4 (direct, scoped), 5 (inlined), 13 (measured) |
| 2.3 Calls | 2 (shape, cost, pre-linking, call depth), 3 (frames), 6 (`function unavailable`) |
| 2.4 Where function values are held | 1 (counted columns), 2 (every holder), 3 (captures), 6 (Java), 12 (registries) |
| 2.5 Failed installations | 6 (rule 1, the trap's explicit module), 8 (rule 2), 12 (rule 3), 10 (rule 4); refinement 2 |
| 3 F1 counted scalars | 1 (runtime), 2 (lowering, `CountedType`, the injected mortal value), 3, 4 |
| 3 F2 immutability | 1, 2 |
| 3 F3 immortal values | 1 (saturation copy), 2 (installation constants), 3 (run-time values), 6 (frozen copies) |
| 3 F4 creation | 3 |
| 3 F5 release | 1 |
| 3 F6 calls | 2 (callee), 3 (captures as borrowed bindings) |
| 3 F7 acyclicity | 1 (invariant), 3 (3.1's cases) |
| 3 F8 freezing | 6 |
| 3 F9 subscriptions and dispatch | 11 (registry entries, dispatch protection), 12 (subscribe, cancel) |
| 3 F10 failed installations | 6, 8, 10, 12 (refinement 2) |
| 3 F11 scoped values | 1 (rules 2, 4, 5, 7, 8, 9 at run time), 4 (rules 1, 3, 6), 5, 6, 8, 11, 12 (rule 6's other rows and scripts) |
| 3 The recount, `VmInvariants`, the borrow checker | 1, 2 (the injected mortal value), 12 (registry roots); refinements 9, 10 |
| 3.1 Acyclicity | 1, 3 |
| 3.2 Each construct | 2, 3, 4, 5, 6, 8, 11, 12 (each row with its construct) |
| 3.3 Checked cases | 2, 3, 4 (scoped, direct), 6 (Java), 8 (failed module's value; imported function), 11 (dispatcher), 12 (subscription); every scoped case in `functions/scoped/` (refinement 13), audited in 13 |
| 4.1 Members | 5 |
| 4.2 How they run | 5 (refinements 11, 15) |
| 4.3 Checked cases | 5, 13 (allocation) |
| 5.1 Where a function crosses | 6 |
| 5.2 The conversion | 6, 10 (the same proxy for a published path) |
| 5.3 Lifetime, leaks and threads | 6, 10 (snippet eviction with a published function) |
| 6.1 Exports | 7 (export forms, E0305), 8 (use by importers) |
| 6.2 Imports | 8 |
| 6.3 Name lookup and conflicts | 8 |
| 6.4 Resolution, load order and cycles | 8 (installed modules, self-import), 9 (batches, cycles), 10 (E0310) |
| 6.5 Installation checks | 8 (refinement 4), 9 (fingerprints), 10 (published definitions) |
| 6.6 Cross-module linkage | 8 |
| 6.7 Isolation | 7 (private names in the interface), 8 (imports, audit) |
| 6.8 Snippets | 3, 4, 5 (E0294), 10 (publications in snippets), 11 (raises), 12 (E0309) |
| 6.9 Checked cases | 7, 8, 9, 10 (E0310) |
| 7.1–7.4 The global scope | 10 |
| 8 Attribution | 3 (lambdas), 6 (adapters, failed installations), 8 (cross-module traps), 10 (`definingModule`, replacements), 11 (handlers) |
| 9.1 Declaring events | 11 |
| 9.2 Declared handlers | 11 |
| 9.3 Subscriptions | 12 |
| 9.4 Raising | 11 |
| 9.5 Dispatch | 11, 12 (subscribing and cancelling during dispatch) |
| 9.6 Registries | 11 (declared handlers, the entry class), 12 (subscriptions, recount roots) |
| 9.7 Checked cases | 11, 12, 13 (allocation) |
| 10.1 Public API | 6 (`TrapKind`), 9 (`compileAll`, `loadAll`), 10 (`permitReplacement`, `definingModule`), 11 (events) |
| 10.1 Changed behaviour | 2 (`function`, `call`), 10 (`variable`, `define*`), 12 (`Subscription` in signatures) |
| 10.2 Support classes | 1 (`Counted`, `FunctionValue`, `FunctionSlot`, arena), 5 (`ColumnStorage`), 6 (`JavaAdapter`, adapter units), 11 (`EventRegistry`, `Subscription` entries, bridge unit), 12 (`Subscription.cancel`) |
| 10.3 Linkage and signatures | 2 (`FunctionConstant`), 3 (`FunctionSlotEntry`), 6 (`JavaAdapter`), 7 (`ModuleInterface`), 8 (`ImportedFunction`, `ImportedVariable`, `FunctionConstant` of another module), 10 (`GlobalFunctionValue`, `ScriptFunctionSignature`, permissions), 11 (`Event`, `EventSubscriber`, `EventSignature`) |
| 11 Diagnostics and traps | the step of each code ("Diagnostic codes", "Trap kinds"), 15 (checked whole) |
| 12 Sandbox | 1, 2, 3, 5, 6, 8, 11, 12 (each member and audit rule with its step), 15 (allowlist chapter) |
| 13 Testing: script directories | 2 (`functions/values`), 3 (`functions/lambdas`, `functions/captures`), 4 (`functions/scoped`), 5 (`collections/searching`, `removeWhere`, `sorting`), 6 (`java/callbacks`), 7 (`modules/exports`), 8 (`modules/exports` with importers, `modules/imports`), 9 (`modules/loadOrder`), 10 (`globalscope/publishing`, `replacement`), 11 (`events/handlers`, `dispatch`), 12 (`events/subscriptions`), 13 (audit) |
| 13 Fixtures and directives | 6 (interfaces, `Callbacks`, `Monster`, install traps), 9 (`load together`, install traps in batches), 10 (`permit replacement`), 11 (events, `event traps`) |
| 13 Existing scripts and Java tests that change | 2, 3 (E0207), 4 (`lambdaCalledWhereWritten`), 5 (sort, removeWhere), 7 (exports, `HostCallsTest`, `RecordMappingTest`), 8 (`exportVar`), 11 (`laterNamespace*`) |
| 13 Java tests: API | 2, 6, 7, 8, 9, 10, 11, 12 |
| 13 Java tests: identity | 3, 4 |
| 13 Java tests: callbacks | 6, 10 (eviction, proxy identity of a path) |
| 13 Java tests: allocation | 4 (bytecode), 13 (measured) |
| 13 Java tests: ownership, randomised test | 1, 3, 5, 12 |
| 13 Systematic tables 1–5 | table 1: steps 2, 3, 12; table 2: 2, 3, 4, 6, 8, 11; table 3: 3, 4, 5; table 4: 5; table 5: 4, 5, 6, 12 |
| 13 Initialisation check | 2, 3 |
| 13 Sandbox adversarial scripts | 2 (`invokeExact`), 6 (`Function`, undeclared interface), 8 (private functions, class references), 11 (bridge unit) |
| 13 `WarmUpCoverageTest` | 2, 3, 4, 5, 6, 8, 10, 11, 12 (paths), 13 (audit) |
| 13 Example | 13 |
| 14 Plan and cost | this plan (refinement 1) |
| 15 Benchmarks | 14 |
| 16 Alternatives | 15 (kept where a chapter explains a choice) |
| 17 Later milestones | 15 |
| 18 Promises and departures | 15; per-module time stays M9's, which the orchestrator raises with the owner before step 1 |
| 19 Documents | 15; `docs/DIAGNOSTICS.md` and the suite README in each step |

| Diagnostic, trap or API member | Step |
|--------------------------------|------|
| E0305; E0108 | 7 |
| E0117, E0301, E0302, E0303; E0231 (module), E0240 (module) | 8 |
| E0118, E0307, E0308; E0230, E0231 (event), E0237 (`events`); E0108 before `on` | 11 |
| E0207 (own functions), E0239 (named values), E0226 (constants of function type), E0202/E0205/E0232/E0253/E0279/E0283 for function types | 2 |
| E0290, E0291, W0008, E0294 (interim); E0207 (hint), E0216 (captures), E0239 (lambdas), E0226 (capturing lambdas) | 3 |
| E0289 (scoped captures), E0294 (direct) | 4 |
| E0293, E0285 (`reorder`), E0230 (members), E0294 (inlined) | 5 |
| E0292, E0290 (overloads); `TrapKind.FUNCTION_UNAVAILABLE`; `ApiAccess.Factory.newScriptTrap(kind, moduleName)` | 6 |
| E0304 (self-import) | 8 |
| E0304 (cycles) | 9 |
| E0306, E0310, E0240 (published) | 10 |
| E0309, E0237 (`Subscription`) | 12 |
| `Engine.Builder.declareEvent`, `Vm.event`, `Vm.raise`, `Vm.setEventTrapListener`, `EventTrapListener` | 11 |
| `Engine.compileAll`, `Vm.loadAll` | 9 |
| `Vm.permitReplacement`, `Vm.definingModule`, changed `Vm.variable` and `define*` | 10 |
| changed `Vm.function`, `Vm.call` | 2 (function types), 12 (`Subscription`) |

| Adversarial case list | Steps |
|-----------------------|-------|
| 3.3 (ownership) | 2, 3, 4, 6, 8, 11, 12 |
| 4.3 (members) | 5, 13 |
| 6.9 (modules) | 7, 8, 9, 10 |
| 7.4 (global scope) | 10 |
| 9.7 (events) | 11, 12, 13 |
| 12 and 13 (sandbox) | 2, 6, 8, 11 |

| Benchmark (design 15) | Step |
|-----------------------|------|
| `FunctionValueBenchmark`, `RemoveWhereBenchmark`, `SortBenchmark`, `EventBenchmark`, `ModuleBenchmark`, `LambdaBenchmark`, `JavaCallbackBenchmark`; reruns of M2, M4 and M5 benchmarks | 14 |

| The brief's milestone 6 item | Steps |
|------------------------------|-------|
| Module isolation with imports and exports | 7 (exports), 8 (imports, isolation), 9 (load order, cycles, install checks) |
| The global scope rules | 10 (publishing, ownership, replacement with the host's permission) |
| Per-module attribution | 3, 6, 8, 10, 11 (definitions, traps, handlers); time per module is M9's (design 8, 18), raised with the owner before step 1 |
| Function values and anonymous functions | 1 (runtime), 2 (types, named values), 3 (lambdas, capture by value), 4 and 5 (no allocation for values that never leave their scope) |
| Event registration and dispatch | 11 (declaration, handlers, raising, ordering, traps), 12 (subscription, removal, changes during dispatch) |
| Script functions as Java functional interfaces | 6 |
| Stable identity for saved functions (brief, "Functions as values") | 2, 3, 11 (computed; saving is M7's) |
| A trap in one handler does not stop the others (brief, "Event dispatch") | 11 |

## Amendments during implementation

1. **Step 1: a protection that would saturate makes a function value immortal.** A protection returns nothing, so it
   cannot hand back F3's heap copy: a protection of a mortal value with `Integer.MAX_VALUE - 1` holders makes it
   immortal, as R7 makes a storage, and the unwinding's release then changes nothing. A retain, and `fill`, still
   copy instead. Such a value may hold mortal captures, so `VmCounts` and `VmInvariants` descend into the captures
   of immortal values too (an installation constant has none), and design F3 says so.
2. **Step 1: a release of a scoped value always fails.** Design F11 rule 5 makes it fail under the borrow checker;
   the release's slow path, which a scoped value reaches anyway, throws the `AssertionError` in production too, at
   no cost to the fast path. A release of a released or popped value fails the same way.
3. **Step 1: the arena's checking mode reads the compiler settings.** Refinement 9 planned a field of `EngineState`;
   the engine already keeps the borrow checker's flag in its compiler settings, which `VmRuntime` reads
   (`compilerSettings().borrowChecks()`), so no field and no `ApiAccess` member were added.
4. **Step 1: three members move to the steps that use them.** The slot of proxy cache in `FunctionValue` and
   `FunctionSlot.retire(MethodHandle)` are step 6's, the registry root kind of `VmCounts` step 12's (`VmCounts.Root`
   may already name any root): unused members would be untested and unwarmed.
5. **Step 1: `FunctionIdentity` has a name.** The record is `FunctionIdentity(module, kind, name, enclosing, ordinal,
   fingerprint)` with the kinds `FUNCTION`, `HANDLER`, `LAMBDA` and `GLOBAL_PATH`: the name is what a frame shows
   (`update`, `on entityHit`, `<lambda>` or the path), and `displayText()` joins the enclosing names, as in
   `update.<lambda>`. The capture layout is a class of its own, `support.CaptureLayout`.
6. **Step 1: "collection columns" become "counted columns".** `ColumnShape.collectionColumnCount()` and
   `collectionColumn(int)` are renamed `countedColumnCount()` and `countedColumn(int)`, `isCountedCode(char)` is public,
   `VmCounts.CountedStorage` is `VmCounts.CountedObject` (`object()` for `storage()`), and `PinStack.storageAt` is
   `entryAt`; the tests that used the old names follow.
7. **Step 1: the hook points of the arena and the heap copy.** A new point `RuntimeHooks.SCOPED` is reached at each
   push; the arena's growth and each arena object or capture array reach `ALLOCATION`, and a heap copy reaches
   `COPY` before its allocations, as a storage's copy does.
8. **Step 1: the arena's top is checked, not forged.** `PinStack` keeps its top and its scoped entries in step, and no
   test API can make them disagree, so `VmInvariantsTest` checks the hand-built state it can make instead: a scoped
   entry whose value left the scoped state. The top check stands in `VmInvariants`, run after every suite file.
9. **Step 1: the poison target is not called by the warm-up.** The warm-up creates poisoned values and runs every
   other poisoned path, but calls no target: no main code invokes a `MethodHandle` before step 2 emits the calls, and
   checking mode runs only under the borrow checker, in tests. `PinStackTest` calls it.
10. **Step 2: `CollectionStorage` is `CountedClass`.** The enum of `internal.layout` that names a counted column's
    class gains `FUNCTION_VALUE` beside `COLUMN_STORAGE` and `MAP_STORAGE`, so it is renamed after what it now
    names; `Layouts`, `ColumnLayout`, `JvmTypes` and their tests follow.
11. **Step 2: a function type without a result has the result `()`.** `FunctionType(parameterTypes, resultType)`
    holds `BuiltinType.UNIT` for `fn(T)`, as a function symbol does, and `hasResult()` tells; its display name
    leaves the `-> ()` out.
12. **Step 2: the slots of named functions are linked after their unit is defined.** The method a named function's
    slot targets belongs to the class of the unit being installed, which does not exist while `VmRuntime` resolves
    the linkage list. So `FunctionConstants.create` resolves a `LinkageRequest.FunctionConstant` to the immortal
    value of a new **unlinked** slot (`FunctionSlot.unlinked(identity, layout)`), and `VmRuntime.defineAndLink`, right
    after defining the unit and before any of its code runs, links each such slot (`FunctionSlot.link(MethodHandle)`,
    once) to the method found through a private lookup of the unit's class, with the `FunctionValue` parameter
    dropped. A slot's target is therefore not final; `target()` of an unlinked slot throws.
13. **Step 2: `LinkageRequest.FunctionConstant(String functionName, String methodName, MethodTypeDesc descriptor)`.**
    The method name and descriptor are the emitter's, so linking needs no symbol; the linkage table deduplicates
    requests, so a unit has one slot per function it takes as a value. Snippets cannot name a module's functions,
    so no slot is shared between units.
14. **Step 2: how the value-call shapes reach `HostCallShapes`.** The emitter records the method type of each call
    through a value (`LinkageTable.recordValueCall`); `EmittedModule` and `CompilationResult` carry them as
    `valueCallTypes`, and `VmRuntime.defineAndLink` calls `HostCallShapes.ensureValueCallLinked` for each before it
    defines the unit. The erased shape keeps `FunctionValue` first and erases the other references to `Object`;
    shapes are recorded in a set of their own. The third method kind, `$linkValueCall`, loads linkage entry 0, a
    function value whose slot targets the shape's returning handle with the value dropped, then calls it as
    generated code does (`dup`, `target()`, `swap`, default arguments, `invokeExact`). It needs no trap: an
    `invokeExact` links on its first call. Without it, `WarmUpCoverageTest` sees three `LambdaForm` classes
    initialised at the bottom of the probe's recursion.
15. **Step 2: the injection hook is `VmRuntime.moduleVariableCell(String, String)`.** Package-private, reached
    through `ApiAccess.factory().runtimeOf(vm)`; it returns the `ReferenceCell` of a module variable that holds a
    counted reference. The tests' `InjectedFunctionValue` replaces the named value of `g` (immortal, so no release
    is due) with a mortal value of step 1's counting layout whose target is the named function's own target: the
    injected value runs the script function's body, so table 2's "the callee's own body" rows run with it too.
    Holders at module level are left out of table 1, since top-level code runs before the injection; the
    element of a module variable is filled from `run` instead. Table 2's places are the module variable, `let` and
    `var` locals, a parameter, a field of `self`, a list element, a map value, an `Option` binding and a `for var`
    alias; a place that needs a protection holds the only reference when the call starts. Removing the callee's
    protection fails six mortal rows (module variable, parameter, field of `self`; both effects) under the borrow
    checker, and no named row.
16. **Step 2: the refusal of function types by `vm.function` and `vm.call` is tested in `HostCallsTest`**, beside
    the other refusals of those methods, rather than in `VmTest`.
17. **Step 2: `fn` is a function type only before `(`.** In a type position, `fn` not followed by `(` is parsed
    as a named type, so that a broken header still resumes at the next declaration
    (`ParserTest.aBrokenHeaderWithoutBodyResumesAtTheNextDeclaration`).
18. **Step 2: the names of value callees.** `StatementRule` names the callee of a call through a value in its
    messages: the local, module or global variable, the field, or the named function it reads, and otherwise
    "function value". `CallGraph.calledFunction` is renamed `usedFunction`, since a `FunctionConstant` counts as a
    use (design 1.4's E0239 edge); `InitialisationOrder` follows.
19. **Step 2: `RegisterDiscipline` knows calls through values.** A register read right after the stored result
    of an `invokeExact` whose descriptor takes a `FunctionValue` first is expected, as after a call of a script
    method; `RegisterDisciplineTest` checks both directions.
20. **Step 2: `CheckerTest`'s case of E0207 for a function of the module** becomes a case for a struct's method,
    since a module's function is now a value (design 1.4).
21. **Step 3: a capture-free lambda links through `LinkageRequest.LambdaConstant`.** `FunctionConstant` names a
    function of the module by name, and the runtime builds its identity from the module and that name; a lambda's
    identity has an enclosing identity, an ordinal and a fingerprint, so a request of its own,
    `LambdaConstant(FunctionIdentity, String methodName, MethodTypeDesc)`, carries it. It resolves, as
    `FunctionConstant` does, to the immortal value of an unlinked slot, linked to the lambda's method once the unit
    is defined. Design 10.3 lists it.
22. **Step 3: `FunctionSlotEntry(FunctionIdentity, String methodName, MethodTypeDesc, CaptureShape)`.** The shape
    (`internal.semantics.CaptureShape`) names the `int`, `float` and reference captures in layout order and the
    counted reference captures; the runtime builds the slot's `CaptureLayout` from it. One `FunctionConstants.create`
    resolves the three function requests.
23. **Step 3: identities.** Ordinals count from 1 in each enclosing body, in source order; the module initialiser's
    lambdas are numbered together, whichever part of it holds them. A lambda's method is
    `<enclosing method>$lambda$<ordinal>`, with `$initialize` for the module initialiser (`$initialize$lambda$1`).
    The canonical text is the parameter types, the captures' names and types, then a serialisation of the lambda's
    syntax records, walked with a stack of their own: each record by its simple name and its components in order,
    positions left out, lists, strings (quoted), numbers, booleans and enum constants written out
    (`CanonicalSyntax`). `FunctionIdentityTest` pins the fingerprint of a fixed source.
24. **Step 3: where E0290, E0291 and a written type's mismatch are reported.** E0290 and E0291 are at the lambda's
    `fn`, once per lambda. A written parameter type that differs from the expected one makes the lambda's type
    differ from the expected type, which the caller reports as E0210 on the whole lambda. After E0291 the lambda's
    body is still checked, with no expected type, and the lambda is erroneous.
25. **Step 3: the result of an expression body with nothing expected.** The body is bound first with no result;
    if its type is a value's, that is the result, and a `return` without a value in it is E0220 (a `return` with a
    value is E0221 in any lambda without a result). The lambda's slots are checked with one leading slot, its
    function value (E0234 names it `lambda`).
26. **Step 3: lambdas in top-level code and in constants.** A lambda written directly in top-level code that names
    a module variable declared later is E0225, as any top-level use before the declaration; calls inside such a
    lambda reach E0239 through `InitialisationOrder`, which walks lambda bodies at any depth (`LambdaBodies`). A
    lambda in a top-level constant or a field default that names a module variable is E0226: constants are bound
    before module variables are declared.
27. **Step 3: an operator's right operand gets an expected function type.** When the right operand of a binary
    operator needs one (a lambda without parameter types) and the left operand's type defines that operator with
    exactly one definition whose second parameter is a function type, that type is expected (design 1.2 rule 1's
    "an argument of an operator"). `>` and `<=`, which swap their operands, expect nothing.
28. **Step 3: capture checks are at reads.** Under the borrow checker, each read of a counted capture in a
    lambda's body, through a collection value or a compound value's scalars, is preceded by `checkCapture`; a
    lambda's creation opens a frame of its own, whose end releases the owners of the captures, which the moves have
    cleared (R4). The module name reaches the emitter through `ClassContext` and `EmissionContext`, for the
    lambdas' identities.
29. **Step 3: W0008 is per body.** `CaptureChanges` checks each body (top-level code, each function, each lambda)
    on its own: the captures' names are immutable in the lambda's body (E0216), so only the body that creates a
    lambda changes what it captured. A change of a `var` local is M5 R3's (`LoopConflicts.changedLocal`); it counts
    when it starts after the lambda ends, or when a loop that starts after the local's declaration encloses both.
    A `for var` over a struct whose field the lambda captures is such a change (`pinnedListInStruct.script`).
30. **Step 3: tables 1 and 2 use lambdas, and the injection hook is gone.** The mortal rows hold a lambda
    capturing a list of three elements that adds three (`addLength([1, 2, 3])`, `hitting([1, 2, 3])`), whose body
    runs the row's body effect in table 2; `InjectedFunctionValue` and `VmRuntime.moduleVariableCell` are removed.
    Removing the callee's protection fails the mortal rows of the module variable and the parameter (both effects)
    and `calleeClearsItsList.script`; an element, a map value and an `Option` binding hold their callee by a
    retain of the read, so those rows pass either way.
31. **Step 3: E0283 is reported twice for `let m: Map<fn(), i32> = [f: 1];`**, once at the type and once at the
    literal, which is bound without an expected type once the written type is erroneous. Each report is correct
    where it stands; merging them would need the literal to know why it has no expected type, so it is left.
32. **Step 3: the size check names a lambda's method `this lambda`** (E0209), at its `fn`. Lambda methods are
    lowered functions of the module, weighed as functions; `NewFunctionValue` and `CaptureRead` have exact weights,
    and the constant pool counts the slot, `newValue`, the `init` writes, the capture accessors and the borrow
    checker's members.
33. **Step 4: a direct lambda's parameter and capture captures are passed at each call.** A direct lambda's capture of a
    local is evaluated at the `let` into a snapshot local named `g$name` (`$` keeps it apart from every script name and
    is valid in the local variable table), owned, and released at `g`'s last mention, where `g`'s own release is
    replaced by the snapshots' (R5). A capture of a parameter, or of a capture of the enclosing lambda's body, gets no
    snapshot: nothing in the body can change it and the caller covers it for the whole body, so each call passes it as
    it is, and a scoped parameter so captured stays borrowed with no hidden local at all (F11 rule 6). Design 2.2 says
    so.
34. **Step 4: which lambdas are direct.** A lambda that captures nothing is direct too when it is bound to a `let` local
    only called or called where it is written: an `invokestatic` is cheaper than a call through the installation's
    constant. A `let` local bound to a lambda and never mentioned is direct (no value is needed; its captures are still
    evaluated and released). The form is decided once the whole body is bound (`LambdaForms.decide`, called by `Checker`
    and `SnippetBinder`) and stored in the `LambdaSymbol`; the 255-slot fallback counts the scalars of the captures and
    the slots of the parameters. A literal called where it is written becomes a block: its snapshot declarations, then
    the call.
35. **Step 4: a scoped value is a `NewFunctionValue` with a `scoped` flag**, not a node of its own: the capture writes
    are the same, only the object's source differs (`PinStack.pushScoped` instead of `newValue`). The value is held in a
    hidden local, and the innermost operation frame records the pin depth (`OwnershipFrames.unwindAtEnd`), so its unwind
    pops the entry after the call's register reads. A call that has no frame of its own (an operator call whose compound
    result is expanded into scalars) leaves the pop to the enclosing frame: later, but still after the call and before
    anything else uses the arena. `OwnershipFrames.openOperation` and `LoopConflicts` see a scoped lambda's captures in
    its place among the operands (`LambdaForms.withScopedCaptures`, `withFutureScopedCaptures`); the latter decides
    structurally, before the forms are stored, and leaves the callee of a call through a value unexpanded.
36. **Step 4: lambdas in snippets.** `BoundSnippet` gains the snippet's lambdas and, once lowered, the functions they
    lift into: a direct lambda of a snippet is a static method `$snippet$lambda$n` of the snippet's class
    (`SnippetClassEmitter`), weighed by `ModuleSizeCheck.check(BoundSnippet)` as a function, and its frames name
    `<snippet>.<lambda>`. E0294 stays on every lambda of a snippet that is not direct; no snippet lambda is ever scoped
    (F11 rule 1).
37. **Step 4: test placement and the forms in the tables.** `ScopedValueCoverageTest` lives in
    `be.imgn.script.testsuite`, beside `ScriptSuiteTest`, since it reads `functions/scoped/` and uses the suite's
    fixtures; it runs with `FixtureClassesTest`, as the suite does, and its off run goes through
    `TestEngines.uncheckedForDirectives` and `StandardTestHost.runUnchecked`. Table 5 has 25 sites, each with the
    checker on and off. In `CaptureCoverageTest`'s direct and scoped forms the change happens where the form allows it
    (between the `let` and the calls; in a later argument), and two sources run without one (`CHANGED_OUT_OF_SCOPE`): in
    that scope the enclosing lambda's capture is immutable (E0216), and the list a `for var` pins in the captured struct
    cannot be changed (E0285).
38. **Step 4: existing tests that keep an allocating lambda.** Tests that inspect an allocating lambda's code now store
    or pass on the value so that it stays allocating: `LocalVariableTableTest` (`let h = f;`), `ModuleSizeCheckTest`'s
    function-code kinds (a lambda stored in a variable or an element, beside new direct, called-where-written and scoped
    kinds), and the `trap-in-lambda` warm-up path (`var divide`), whose `let` would now be direct.
39. **Step 4: every retain site of F11 rule 6 was broken on purpose.** With the copy-on-retain removed for function
    values at one site at a time, each of the 22 sites of table 5 that copies fails with the checker on (the poison
    error, or the assertion that a scoped value is never released) and off (a wrong result or a `NullPointerException`
    from the reused or cleared arena object); the three that do not copy (a direct lambda's capture, a scoped lambda's
    capture, an argument of a further call) pass, as designed. In the compiler, the retain of an owned write
    (`CollectionLowering`) is the one every site goes through; the retains of a read-back element, `Some` payload or
    `match` result are caught by the count and release assertions; the other retain helpers never see a scoped value,
    which only exists as a read of a parameter or a capture.
40. **Step 4: the allocation proof is bytecode.** That a capturing lambda passed to a helper that only calls it
    allocates nothing is shown by `FunctionValueBytecodeTest` (no `new` in the caller or the helper, one `pushScoped`,
    no `newValue` or retain); the measured allocation tests stay in step 13.
41. **Step 5: a key that is not a function is E0210 naming the key `K`.** `sortBy(1)` on a `List<i32>` reports
    `expected a value of type 'fn(i32) -> K', found 'i32'`: the key's type is unknown until a function gives it, so
    the expected type is written with `K`, as the language reference writes it.
42. **Step 5: `ColumnStorage.checkUnpinned()V`.** Step 2 of 4.2 checks the resolved list before pass 1, when nothing
    else changes it: no existing member traps on a pin without changing the storage, so the runtime gains this one
    (design 12's list names it). It is allowlisted, called by `RuntimeWarmUp` (also on a pinned and a lent storage)
    and accepted by `SandboxAudit`.
43. **Step 5: the marks and the key scratch are made lazily.** The marks are allocated by the first `markForRemoval`
    for the storage's capacity, and made again, not copied, when they cover less than the length: pass 1 writes every
    index before pass 2 reads any, so no old mark needs to survive. Each key scratch (`int[]`, `float[]`, `Object[]`)
    is made the same way by the first `setXKey` of its kind, and `writtenKeys` records which one pass 1 wrote. The
    sort's permutation and merge scratch are the shape's (refinement 11): two `int[]`, grown to the longest list sorted
    with that shape, an allocation point when they grow. Cost: per installation and per shape that is ever sorted, 8
    bytes per element of the longest list sorted, kept for the installation's life; nothing for shapes never sorted.
44. **Step 5: how an inlined body is lowered.** The parameter is bound to the element's scalars (retained per call in
    `removeWhere` and `sortBy`, borrowed in a search) and the captures to their sources' scalars (an alias capture to
    an owned copy). The body is lowered with the pins of the enclosing `for var` loops hidden from `CollectionLoops`
    (`suspendPins` and `resumePins`), so that its loops are other code (rule 4) and never live, inside a counting body.
    A body that holds a `return` is wrapped in a one-shot `Loop` whose last statement breaks it; each `return e`
    becomes the result's assignment, an `ExitCleanup` of that loop (the release of the body's counted locals and the
    unwind to the outermost pin depth inside it, exactly as a `break`) and the `break`. Inlined lambdas are not lifted
    into methods.
45. **Step 5: the operands of a member that takes a function.** An inlined lambda stands for its captures among the
    member's operands, as a scoped one does (`LambdaForms.withScopedCaptures`), and while binding, before the forms
    are decided, `LambdaForms.withFutureInlinedCaptures` expands every lambda passed to such a member, for
    `LoopConflicts` (E0289 and rule 7). `CaptureChanges` (W0008) now runs after `LambdaForms.decide` and skips inlined
    lambdas: an inlined lambda ends with its member, before any later change.
46. **Step 5: no new size weights.** The search loop, the two passes, the sort calls and an inlined body lower to
    nodes the estimate already weighs (counted loops, runtime calls, `ExitCleanup`, the one-shot loop); the eleven new
    function-code kinds of `ModuleSizeCheckTest` (inlined and called searches, `removeWhere` and `sortBy`, string
    keys, element sorts, inlined returns) stay within the bounds.
47. **Step 5: table 4's forms.** `FunctionMemberCoverageTest` runs each search, `removeWhere`, `sortBy` and
    `sortByDescending` × six actions (none, a write of element 0, a change of the length, a store and a pass of the
    collection, a trap) × four receivers (a module variable, a field of a module struct, an element of a module list,
    and a list pinned by an enclosing `for var`, reached through a call) × inlined or called by name: 288 cases with
    the borrow checker on. Locals are not receivers there: a named function cannot reach them, and an inlined body
    cannot change a capture. An inlined key function whose block body uses `return` writes its result type
    (`fn(x) -> i32 { ... }`): amendment 25's rule binds an expression body's `return` before its result is known.
    `CaptureCoverageTest`'s inlined form prints from the body of an `any`, and the change follows the member.
48. **Step 5: the four parts broken on purpose.** Without the pins of the receiver's path, 6 scripts
    (`removeWhere/nestedOnSameList`, `pathHolderAssigned`, `pathHolderCleared`, `predicateAddsToTheList`,
    `predicateAssignsTheList`, `sorting/pathHolderCleared`), 36 cases of table 4, two `OwnershipTest` cases and
    `CollectionBytecodeTest` fail. With marks only ever set, `OwnershipTest`'s inlined-return case and
    `ScopedValueCoverageTest`'s member row failed; the stale-mark tests of `ColumnStorageTest` and `OwnershipTest`,
    which a growth of the marks or a predicate setting no mark before its trap made vacuous, now fail too. Without the
    release of removed elements, only `ColumnStorageTest` failed at first (a leaked count of an unreachable list is
    invisible to `VmInvariants`), so `OwnershipTest` gained a case whose removed lists are also held elsewhere. Without
    the cleanup of an inlined `return`, nothing failed at first (the member's own frame unwinds the pins later, and the
    function's return releases the last element's locals), so `OwnershipTest`'s inlined-return case now changes
    `grid`'s length in each body (a surviving pin traps) and retains an element of `grid` in a `removeWhere` body that
    returns early for one element (a missed release shows in the counts).
49. **Step 6: the fixture interfaces live in `be.imgn.script.CallbackFixtures`.** `MethodHandleProxies` implements only
    interfaces of packages exported to every module, and under Surefire only `be.imgn.script` is (the test packages
    are opened to the unnamed modules only), so the interfaces are nested in a test class of that package. A method
    of an exported interface that names a record of `testsuite.fixtures` is an `[exports]` warning, an error under
    `-Werror`, so the interfaces taking a `vec3` take the record `CallbackFixtures.Spot`, which every test engine
    maps to `vec3` after `AltPosition`. `PositionShift` (`Spot shift(Spot, int)`) covers record results, and
    `visitAll(PositionVisitor)` takes no array. `CallbackFixtures` also holds `Keeper`, `Brittle` and `BrittleCheck`
    for the Java tests (amendment 55), which no test engine declares.
50. **Step 6: fixture names.** `Monster` is `Creature`: existing scripts use `Monster` as an unknown name, which a
    declared class would make known; step 11's `entityHit` takes a `Creature`. The three `refuse` overloads are
    `refuseLong`, `refuseTwoMethods` and `refusePredicate`: an overloaded call with no applicable candidate is E0238,
    which would hide E0292. `refusePredicate` is visible only with `// setup: class Callbacks allowerased` (its
    parameter is an unsafe generic otherwise). `choose(IntCheck)` and `choose(Callback)` serve the overload scripts,
    and `runCatching` returns whether the callback ran without a trap.
51. **Step 6: one adapter per interface.** The exact mapping gives an interface one function type, so the pair is
    the interface: `LinkageRequest.JavaAdapter(DeclaredClass functionalInterface)`, and one adapter unit per
    interface, the class `script.$adapter` in a loader of its own named `<adapter I>`, whose frames are not script
    frames. The engine keeps them through `EngineState.adapterOf(Class, generator)`, so that `internal.vm` imports
    nothing of `internal.runtime`; each VM makes one converter (`JavaAdapter`) per interface, a VM object its units
    share, as they share the return registers. The adapter runs inside the host entry, so an exception of a record
    accessor marks the counts dirty, which the next outermost entry recounts, and reaches Java as it is.
52. **Step 6: retiring and caching live in `FunctionSlot`.** `FunctionSlot.retire(String moduleName)` builds the
    trapping target itself, of the slot's type: it throws `Traps.functionUnavailable(moduleName)`, created where it
    is called, so that the innermost frame is the caller's. The proxy cache is in the slot, for the installation's
    immortal value only (one interface), rather than in `FunctionValue`; `FunctionSlot.proxiedValue()` lets
    `VmInvariants` walk the value behind it. A frozen function value copies its capture versions and records them
    again over its frozen captures, which the borrow checker requires.
53. **Step 6: the mapping (design 5.1 updated).** Any record declared or mapped as a struct maps to the struct, not
    only the primary record: the adapter reads and builds the interface's own record. E0292 has a `returns` reason,
    and concerns declared interfaces only: a function where another declared class is expected, or of another type
    than an interface's mapped type, is E0210 naming the mapped type. A lambda without written parameter types takes
    them from the parameter type every candidate of the arity shares at its position (M3's shared types, mapped),
    E0290 when they differ, rather than only with one candidate.
54. **Step 6: the proxy warm-up (design 5.2 updated).** The throwing proxy alone left `WarmUpCoverageTest` failing:
    the first call through a proxy of `fn(ProbeSpot) -> ProbeSpot` deep in the probe initialised a `LambdaForm` of the
    converter's chain (the null-check filter of a reference argument; the shapes of the warm-up's `Runnable` and
    `IntUnaryOperator` have none), and the adapter class was initialised at its first call. `AdapterUnits.warmUp` now
    calls the throwing proxy once, and calls the converter's chain once returning and once throwing around a
    stand-in adapter of the same basic types (`String` for each class) in a host entry state of its own; an adapter
    class is initialised when it is generated. `RuntimeWarmUp` declares `Runnable` and `IntUnaryOperator`, passes
    `WarmUpTarget` a named function and capturing lambdas (`java-conversion`, `proxy-call`), and has it call the kept
    function of a failed installation (`function-unavailable`); it calls `JavaAdapter.toJava` directly too.
55. **Step 6: the Java tests.** `JavaCallbacksTest` is in `internal.runtime`, where the nesting of host entries is
    readable. Design 5.2's `var x = [0]; for i in 0..40 { x = [x, x]; }` does not type-check (each step changes the
    element type), so the memoisation test captures a list holding each of 40 lists twice: 42 `FREEZE` points, the
    value and 41 storages, against 82 without the memo. The poison case is in `PinStackTest`. A capture-free lambda
    converted twice also gives the same proxy.
56. **Step 6: size weights.** A conversion is weighed as a use of a function: its converter's linkage constant, one
    per interface, and `toJava`; its code (a linkage load, a `swap`, an `invokevirtual` and a `checkcast`) is within
    the default node weight. `ModuleSizeCheckTest` checks the code and pool of conversions to five interfaces and what
    one conversion adds to the pool (the estimate without the converters fails it: 1 against 14).
57. **Step 6: the install-trap directive.** Refinement 3's rules but batches: at most one `expect install trap` per
    module section; none in a snippet section or in the comment-only text before the first section; none in a file
    that expects compile errors; the file's `expect trap` after its last install trap. After an expected install
    trap the runner checks the counts and goes on with the next section.
58. **Step 6: the parts broken on purpose.** Without the converter chain's warm-up, `WarmUpCoverageTest` fails.
    Without the converters in the pool estimate, `ModuleSizeCheckTest.aConversionCountsItsConverterInTheConstantPool`
    fails. Without the freezing memo, `JavaCallbacksTest.sharedDataIsFrozenOnce` fails (82 points); without
    freezing, it and the frozen-copy test fail, and so do `ScopedValueCoverageTest`'s Java row and its run of a
    `functions/scoped/` file (the poison error). With frozen copies keeping the original mortal captures,
    both `JavaCallbacksTest` freezing tests and `ScopedValueCoverageTest` fail. With undeclared classes mapped as
    opaque classes, `SandboxAuditTest.rejectsConversionsToInterfacesOfUndeclaredClasses` and
    `java/callbacks/erasedParameter` fail. Without the operation frame of a conversion, nothing fails: the enclosing
    call's frame releases an owned temporary as well (the release trace is the same), which
    `java/callbacks/temporaryValue` now shows with a capture of a module variable's list.
59. **Step 7: how `export` parses.** The exported flag is a component of `StructDeclaration`, `EnumDeclaration`,
    `Statement.ConstantDeclaration` and `Statement.VariableDeclaration` (always `false` in a block), not a wrapper
    item, so that every pass that reads a declaration keeps reading it as before. At the top level, an `export` before
    anything that cannot be exported (a statement, `let _`, another `export`) is E0108 at the `export` only, which is
    skipped: the item after it is parsed and checked as without it, so that only the `export` is reported. `export
    global` is reported once over both words and skipped as a whole, so that the declaration after it is parsed as a
    private one (`globalscope/publishing/exportGlobalNotYet`; step 10 gives it its meaning). In a block or a snippet,
    `export` stays E0108 with the new message, as before. The constant `ONLY_FUNCTIONS_EXPORTED` is renamed
    `ONLY_DECLARATIONS_EXPORTED` after its message.
60. **Step 7: E0305 names constants too, once per private type and declaration.** The kinds are `function`,
    `variable`, `constant`, `struct`, `enum`, `method` and `operator` (`constant` was missing from the list of
    "Diagnostic codes"). Each private type a declaration uses is reported once, at the declaration's name, in the order
    a breadth-first walk of its types finds them. A method or an operator is named with its type (`Report.first`,
    `Report.operator +`), and the type is the one to keep private (`... or keep 'Report' private`), since a member
    cannot be exported on its own. A private type is one the module declares without `export`; engine, built-in and
    erroneous types never are. Design 6.1 says so.
61. **Step 7: the module interface.** `internal.vm.ModuleInterface(moduleName, exports)` lists the module's exports in
    source order as a sealed `ModuleExport`: `FunctionExport(FunctionSymbol)` (its parameter and result types are the
    signature), `TypeExport(TypeSymbol, LayoutDescription)` (the symbol, which importers must share for the type to be
    the same in every module, with its fields or variants, methods and operators), `ConstantExport(name, type, value)`
    and `VariableExport(name, type, mutable)`. The checker records the exported symbols in `BoundModule.exports()`;
    `Compiler` builds the interface (`ModuleInterface.of`) into `CompilationResult.moduleInterface()` (`null` for a
    snippet and after errors); `VmRuntime.install` adds it to the VM's `DefinitionTable` (copy-on-write, like the
    definitions, so a snapshot keeps the interfaces it was taken with) as the last step of a successful installation,
    after the module is marked installed, so that a module has no interface while its initialiser runs and a failed
    installation never leaves one. Every installed module has an interface, even without exports, since step 8's
    E0301 asks whether a module is installed. A constant's value is left out (`null`) whenever it holds a function, of
    a function type or in a field of a struct constant, not only for function types: another module can fold neither.
    Design 6.5 says so. `VmDefinitions.toString()` is unchanged.
62. **Step 7: the parts broken on purpose.** Without the walk into `Option`, `CheckerTest`'s E0305 cases through
    `Option<List<Hit>>` and `Option<Hit>` and the scripts `privateTypeThroughOptionList` and `privateTypeInVariable`
    fail; with exported types counted as private, `CheckerTest` (the exports' order and the exported-types case) and
    `exportedStruct`, `exportedEnum` fail; without the members' check, the method and operator cases of `CheckerTest`
    and `privateTypeInMethod`, `privateTypeInOperator`. With the interface added before the initialiser runs,
    `GlobalDefinitionsTest.aModuleHasNoInterfaceWhileItsInitialiserRuns` and `aFailedInstallationLeavesNoInterface`
    fail; without the copy of the interfaces before a change, the snapshot tests of `GlobalDefinitionsTest`; with a
    constant's function kept as its value, `GlobalDefinitionsTest`'s interface test; with the flag dropped for `const`,
    `let` and `var`, `ParserTest`, `CheckerTest` and `GlobalDefinitionsTest`; without E0108 at the top level, `ParserTest`
    and the scripts `exportNonFunction`, `exportBeforeStatement` and `exportBeforeDiscard`.
63. **Step 8: an exported constant keeps its value, functions included (design 1.2 rule 5 and 6.5 updated).**
    `ModuleInterface` no longer drops the value of a constant that holds a function (amendment 61): `ConstantExport`
    keeps the full folded value, whose function parts are `FunctionConstant`s naming the exporting module. An importer
    folds the constant as it folds its own, and links each function part to the exporting installation's immortal
    value (`FunctionConstant` with the module, resolved through that installation's `ModuleLinks`), so a constant of a
    struct holding a function works across modules as in one. Step 9's interface fingerprint of a constant therefore
    covers its value, with each function part by its identity, not its type alone. A lambda's canonical text is
    computed as its own module names its types, so that the fingerprint, and the identity, is the same in every
    module that links its value; a type written without a module writes nothing for the absent qualifier, so that
    every existing fingerprint, the golden one of `FunctionIdentityTest` included, is unchanged.
64. **Step 8: how types are named (design 6.2 and 6.9 updated).** A type of another module is displayed with its
    module (`a.Point`), a type of the module being compiled with its plain name (`Point`): the compilation runs in a
    `ScopedValue` (`CompilingModule`), since the type symbols are shared between the modules that import them and
    cannot carry the importer's view. So the same-named private structs of design 6.9 report `expected 'a.Point',
    found 'Point'` in `b`, not `found 'b.Point'`: a module's own diagnostics name its own types as they are written.
    Column shapes are named outside any compilation, so that a shape built for `a.Damage` reads `a.Damage` in every
    module, `a` included (6.6 note (a)).
65. **Step 8: script call sites and slots (design 1.4 and 6.6; supersedes the last sentence of amendment 13).** Each
    installation has a `ModuleLinks` (`InstalledModule.links()`): its module variables' cells by name (a scalar's as
    `variable$scalar`), its immortal function values by `FunctionIdentity`, and its script call sites by method name.
    A call site is made the first time an importer's `ImportedFunction`, or an exported function taken as a value,
    needs it, at install, and pre-links its erased shape through `HostCallShapes.ensureScriptCallLinked` (a hidden
    linker class per shape, like the value-call shapes). An importer reaches it through an `invokedynamic` named
    `$script$<module>$<method>` with `Linkage.callSite`'s bootstrap. A foreign `FunctionConstant` or `LambdaConstant`
    resolves to the exporting installation's value, made and linked on first use, so a module and its importers share
    one slot per function: slots are shared between units of different modules (never with snippets). Only a
    module's own constants are linked and retired by it (`FunctionConstants.isOwn`), so a failed importer never
    retires the slots of the functions it took from others. The slot of an exported function targets its call site's
    `dynamicInvoker()`, so that M7 retargets one place.
66. **Step 8: refinement 4's interim rule.** `internal.vm.Installation` is an identity object made per successful
    installation; `ModuleInterface` carries it (`installedAs`), and `CompilationResult.imports()` lists the
    interfaces the module was compiled against: its imports, and the modules its linkage reaches without an import
    (a constant folded from another module's constant can name a third module's function). `install` throws
    `DefinitionsChangedException`, naming the module, when one of them is not installed or is another installation
    (`GlobalState.validateImports`). Step 9 replaces the identity comparison with the fingerprints of 6.5.
67. **Step 8: E0117 also covers an import in a block,** as it covers one in a snippet: a block's scope is never a
    module's top level. A misplaced import at the top level still binds its names; one in a block or a snippet is
    skipped. An import whose module is not installed (E0301), or of the module itself (E0304), binds an erroneous
    constant for each name it would bind, so that their uses report nothing more.
68. **Step 8: E0240's wording.** The reason is a parameter: `cannot assign to '%s' because %s`, with `it is
    read-only` for a read-only global and `it belongs to module 'a'` for another module's variable. Changing a
    collection that another module's variable holds (`a.items.add(3)`) is reported as an assignment to it
    (`cannot assign to 'a.items' because it belongs to module 'a'`), as for every change of a place.
69. **Step 8: `FunctionSymbol.DeclaredIn`.** A function symbol records the module that declares it and its owner type
    in one record (`DeclaredIn(module, owner)`), so that its constructor keeps at most seven parameters; a function
    of the engine or the global scope declares none. `CallGraph` and `LambdaBodies` skip the functions and lambdas of
    other modules, whose bodies are theirs.
70. **Step 8: checkers extended, not relaxed.** `RegisterDiscipline` recognises a script call (the `invokedynamic`
    named by `CompilerRuntime.isScriptCall`) as a call that may change the return registers, as it recognises a call
    through a value. `ModuleSizeCheck` counts a script call site's five pool entries per function of another module
    called (`ENTRIES_PER_SCRIPT_CALL_SITE`); an imported variable's read weighs as a module variable's.
71. **Step 8: the warm-up's cross-module paths.** `RuntimeWarmUp` installs a module that imports the warm-up's entries
    module (calls through script call sites, one returning a struct, a function taken as a value, an imported
    constant holding a function, imported variables), and the probe's path 17 does the same at the bottom of its
    recursion. The probe finds no class that only these paths initialise today: every call site and linker class is
    made at install, at the host's depth, so the path guards a future change rather than a present one.
72. **Step 8: the tests that change.** `FunctionValueBytecodeTest` expects `FunctionConstant` with its module and
    exported flag; `GlobalDefinitionsTest`'s interface test expects the values of constants holding functions
    (amendment 63); `LayoutTest` expects a module's types named with the module in shape descriptors (`test.Body`,
    amendment 64) and gains the case of a shape built in the declaring module and in an importer; `VmRuntimeTest`
    passes the compiled imports to `install`; `ModuleSizeCheckTest` gains the cross-module cases;
    `modulevariables/exportVar` gains a module that reads the exported variable, and
    `CheckerTest`, `ParserTest`, `SandboxAuditTest`, `OwnershipTest`, `CalleeCoverageTest` (the imported-variable
    row) and `WarmUpCoverageTest` (three paths, the probe's path 17) gain the cases of the plan. No test was removed.
73. **Step 8: the parts broken on purpose.** Each import diagnostic silenced in turn fails its script: E0304
    `importSelf`, E0301 `moduleNotInstalled`, E0215 `importPredeclaredName`, E0303 `importConflictBetweenImports` and
    `importConflictWithOwnName`, E0302 `notExported`, E0117 `importAfterOtherItems` (top level) and `importInBlock`,
    `importInSnippet`, E0240 across modules `changeFromOtherModule`, E0231 `moduleIsNotAValue`; the checks also fail
    `CheckerTest`'s cases. Without the release of a failed installation's cells, `failedModuleReleasesItsCells` and
    `ModulesTest.aFailedImporterLeavesTheListItGaveAwayWithOneHolder` fail. With `retire` also retiring the slots of
    another module's functions, nothing failed at first: `failedImporterKeepsImportedFunctions` was added and catches
    it. Without the identity check of refinement 4,
    `ModulesTest.anImporterInstallsOnlyAgainstTheInstallationItWasCompiledAgainst` fails. With another module's
    variable read as a stable source (no protection), nothing failed at first: `readWhileOwnerChanges` read only a
    scalar of the list before the call; it now passes the list as an argument, and fails, with
    `OwnershipTest`'s cross-module case and the mortal imported-variable rows of `CalleeCoverageTest`. Without a
    script call site's pool entries, `ModuleSizeCheckTest`'s cross-module constant-pool case fails. Skipping the
    warm-up's importer is not caught (amendment 71). Naming shapes as diagnostics do fails `LayoutTest`.
74. **Step 9: the classes.** `internal.compiler.InterfaceFingerprints` computes a module's fingerprints from its
    exported symbols; `internal.vm.DefinitionFingerprint(module, key, name, signature, types)` and
    `internal.vm.TypeFingerprint(name, parts)` hold them, and `DefinitionFingerprint.differenceFrom` names the first
    difference. `internal.compiler.BatchCompiler` orders and compiles a batch, through `BatchScope`, a `GlobalScope`
    that adds the interfaces compiled so far to the snapshot's. `CompilationResult.imports` is replaced by
    `linkedModules` (every other module the linkage reaches, including one reached only through a function a
    folded constant holds) and `interfaceUses`. `internal.vm.Installation` and `GlobalState.validateImports` are
    removed; `GlobalState.validateInterfaces` replaces them.
75. **Step 9: fingerprints are computed with the exporter's interface (design 6.5 updated).** They are computed once
    per compilation of the exporting module, each type's layout once, and held by its `ModuleInterface` (an
    unmodifiable map by key); an importer records copies of those it uses, and `install` compares them with the
    installed module's. Being plain text, they compare across VMs. Types are written by their module (`a.Damage`),
    a float by its bits, a string with its length, and a function in a value by its identity (amendment 63).
76. **Step 9: what a fingerprint holds (design 6.5 updated).** A variable's fingerprint holds whether it is `let` or
    `var` as well as its type, since an importer compiled against a `var` may assign it. A constant's holds its
    whole value, functions included (amendment 63), superseding the step's "its type alone". An exported type's
    holds `struct a.Damage` or `enum a.Outcome` and its layout, which records a struct's fields with their types and
    defaults, and a sum type's variants with their form (positional or named), fields and types. Its methods and
    operators are keyed by their method names and named `a.Damage.scaled`, `a.Money.operator +`. A nullable type's
    base is never a module's type, so the walk does not enter it.
77. **Step 9: which uses are recorded, and their order.** First the exports the importer names, in the order the
    binder first resolves them, then the methods and operators its linkage calls, in linkage order; each once.
    A variable the linkage reaches is always named. A function a folded constant holds needs no use of its own:
    the constant's fingerprint names it by identity and type, which the exporting module resolved against the
    same definitions; adding such uses caught nothing when broken, so they are left out. `install` first checks
    that each module of `linkedModules` is installed (`module 'c' is not installed`, naming `c`), then each use:
    gone (`'a.f' is no longer exported by module 'a'`), its signature (`'a.f' changed from '…' to '…' since the
    module was compiled`), then the reached layouts (`type 'a.Damage' changed since the module was compiled:
    'field amount: i32' became 'field amount: f32'`, or `it gained` / `it lost` a part), naming the definition or
    the type.
78. **Step 9: `compileAll`'s details (design 6.4 updated).** Imports are read by parsing each source's top-level
    `import` declarations. A self-import is not an edge of the batch: the source's own compilation reports E0304's
    first form, and the other sources still compile. After a cycle, the only diagnostics are the E0304s, on the
    sources whose imports are part of a cycle; the other sources report nothing. The cycle is named from its module
    earliest in the list, in import order: listed `b, a, c` with `a → b → c → a`, it reads `modules 'b', 'c' and
    'a' import each other: b imports c, c imports a, a imports b`. Diagnostics come per source in dependency order,
    each source's warnings included, and the exception's message names the sources with errors (`compilation of
    'a.script' and 'b.script' failed with 3 errors`).
79. **Step 9: the `load together` directive.** It comes before every section, every other setup directive and all
    code, at most once, in a file with at least two module sections. The setup steps of every module section run
    first, in file order, then the runner compiles the sections with `BatchCompiler` against the VM's scope, as
    `loadSection` compiles one, so that class checks and counts work as for a single section; it installs them in
    dependency order and runs `VmInvariants` after each.
80. **Step 9: the warm-up (the step said none).** `RuntimeWarmUp` compiles its entries module and its importer
    together, listed importer first, and the importer calls a method of an exported struct it reaches through an
    `Option`, so that the batch compiler, the fingerprints of a method and a layout and the install check run at
    warm-up, since a host function deep in a recursion may call `loadAll`. The probe's path 17 gap remains
    (amendment 71): installing deep in the recursion would define and initialise the module's class there, which
    the probe flags by design.
81. **Step 9: the tests that change.** `ModulesTest.anImporterInstallsOnlyAgainstTheInstallationItWasCompiledAgainst`
    is removed; `InterfaceFingerprintTest` covers its cases. `VmRuntimeTest` passes the linked modules and uses.
82. **Step 9: the parts broken on purpose.** Each one fails `InterfaceFingerprintTest` unless another test is named.
    Skipping the signature comparison: 13 cases. Skipping the layouts: 22. Not walking into fields: 2. Into an
    `Option`, a `Result`, a `List`, an `Array`, a `Map` or a function type: 3, 5, 4, 1, 1, 2. Writing defaults
    without their value: 16. Dropping the variant form: 3. Dropping a constant's value: 6. Dropping `let`/`var`:
    1. Dropping the named uses: 7. Dropping the linked methods and operators: 3. Skipping the installed-module
    check: 2. Skipping the gone-export check: 2. Walking into a nullable type's base caught nothing, since that base
    is never a module's type, so the walk does not enter it (amendment 76). Uses for linked variables and for
    functions folded constants hold caught nothing either, so they are left out (amendment 77). A type's signature
    that counts its methods failed only one test at first: the method-added case never named the type. Its
    importer now does, and the case fails. In `BatchCompiler`:
    - Picking the latest free source fails `ModuleBatchesTest` (3), `StandardTestHostTest` and
      `sectionsOutOfOrder`.
    - Ignoring imports fails the warm-up, whose batch lists the importer first, and so every test.
    - Compiling despite a cycle fails `ModuleBatchesTest` (2), both cycle scripts and `StandardTestHostTest`.
    - Reporting E0304 on the first source only fails `ModuleBatchesTest` (3), both cycle scripts and
      `StandardTestHostTest`.
    - Compiling the importers of a failed source fails `sourcesThatDoNotImportAFailingOneAreStillCompiled` and
      `importerOfFailingModule`.
    - Skipping either `IllegalArgumentException` fails `twoSourcesOfOneModuleOrAnInstalledModuleAreRejected`.
    `loadAll` going on after a trap fails `loadAllStopsAtTheFirstTrap`. The test host's batch going on after an
    expected install trap fails `StandardTestHostTest` and `installTrapEndsTheBatch`. A failed installation of a
    batch that does not retire its function fails `loadAllStopsAtTheFirstTrap`. One that does not release its cells
    passed at first: the list leaked was unreachable, so its count was invisible to `VmInvariants`. The failing
    module now hands its list to the first module, and the test fails.
83. **Step 10: the classes.** The step names where the work goes; these are the classes it takes.
    - **In `internal.semantics`:**
      - `PublishedNames` gives the publications of other modules to the outermost scope (`Scope.over`), lazily, by
        name.
      - `PublicationChecks` reports E0306.
      - `ModulePublications` is what a `BoundModule` publishes, replaces and uses.
    - **In `internal.vm`:**
      - `Publication` is one path a compiled module publishes, with the signature it replaces, if any.
      - `GlobalPublications` holds the reservations and checks permissions again at install. It also defines and
        retargets the paths.
      - `PublicationLinks` is what an installation links into them; `internal.runtime.InstalledPublications`
        implements it.
    - **`GlobalScope`** gains `replacementPermission`, `unorderedPublisher` and `otherPublisherInBatch`. They are
      abstract: as default methods beside `EMPTY` they were an Error Prone `ClassInitializationDeadlock`.
    - **`CompilationResult`** carries `publications` and `publicationUses`.
    - **`install`'s order:**
      1. the interfaces
      2. the dependencies
      3. the publications (`DefinitionsChangedException`: a path defined, reserved or made a namespace since, or a
         permission or signature changed)
      4. the publication uses
      5. linking
      6. the reservation
      7. the initialiser
      8. publishing, then the module's interface

      A failure after the reservation frees it.
84. **Step 10: no E0306 for a prefix.** A published path has one segment, so it has no prefix that could be a
    definition. E0306's prefix form is unreachable and left out (design 7.2 updated). A host definition under a
    module's path, such as `spawnWave.count`, is refused, since it would make the path a namespace.
85. **Step 10: the call of a published function.** `GlobalFunction` takes a `CallableSignature`, so that the request
    of a path call carries a `ScriptFunctionSignature`. Its `invokedynamic` is named
    `$script$global$<path>`. `RegisterDiscipline` therefore sees a script call, which a path call is: its target is
    a module's function, which may trap with script frames or re-enter. A path value's identity is
    `FunctionIdentity.globalPath(path)`, whose module is `global` (design 1.6).
86. **Step 10: the fingerprints of publications.** `ModuleInterface.publications` keys each one by its path. A
    function's text is `fn <path>(<types>) -> <type>`, the same whichever module owns the path; its owner is part of
    the fingerprint. A module records the publications it uses apart from its imports (`publicationUses`), and
    `install` compares them with the current owner's interface. So a path published since by another module, or no
    longer published, is refused, and so is a changed signature, a reached layout or a variable's type. A published
    variable is linked as the owner's `ImportedVariable`, by owner and name. That is safe because a variable is
    never replaced, and the fingerprint names the owner (design 7.2 updated).
87. **Step 10: batches.** A source sees a publication of another source of the batch only if it imports that source,
    directly or through other sources of the batch. Seeing it by compile order would make the result depend on the
    list's order, which E0310 exists to prevent.
    - E0310 is reported wherever the unknown name is used: a call, a value, a type, a construction, a read, an
      assignment, a pattern.
    - Two sources that publish one path are E0306 on each, naming the other (`batchPublishedTwice`).

    Design 6.4 is updated.
88. **Step 10: snippets and other VMs.** A snippet depends on each publication it uses as on a host definition (by
    the publication's fingerprint since amendment 117), so that the engine's snippet cache never hands one VM a
    snippet compiled against another VM's different publication
    (`GlobalPublishingTest.aSnippetDependsOnThePublicationsItUses`; design 6.8 updated).
    `GlobalState.callSiteOf` accepts any `ScriptFunctionSignature` for a `ScriptFunctionSignature` request. A module
    compiled in one VM and installed in another has struct types that differ by identity. Its fingerprints were
    compared at install, so the exact check refused an installation the fingerprints had validated. That was a bug
    of this step, which `InterfaceFingerprintTest` found.
89. **Step 10: which uses are recorded.** A name is looked up in the global scope only when nothing closer declares
    it. Checks can, however, look up a name before the module declares it. So the uses kept at the end are those
    whose name still resolves to the publication at the module's top level. Before that filter,
    `CheckerTest.aNameOfTheModuleHidesAPublication` failed: a module that declares `spawn` recorded a use of the
    published `spawn` it never used.
90. **Step 10: replacing a host function.** Each struct the function takes or returns must have, as its primary
    record, the record class the host function's handle names. Otherwise the call site's type would not match.
    Another record of the same struct is E0306 (`replacementWithAnotherRecord`). The replaced call site's target is
    the module function's host callable, adapted by `HostFunctions.prepare` as a host function's implementation is.
91. **Step 10: where things are.**
    - **Tests in another class.** The two Java callback tests of the step are in `JavaCallbacksTest`, not
      `GlobalPublishingTest`, because they read the converter's package-private cache:
      - the same proxy for a path converted twice, which follows the replacement
      - a proxy outliving the evicted snippet that gave it out
    - **Interim tests removed:** `globalscope/publishing/exportGlobalNotYet.script` and `ParserTest`'s case
      `export global fn f() { }`.
    - **Warm-up.** `RuntimeWarmUp`'s entries module publishes `spread` and replaces the host function `warmRoll`;
      its importer calls `spread` by its path and through its value, then calls `warmRoll`. The probe's library
      module and path 17 do the same with `probeRoll`.
92. **Step 10: the parts broken on purpose.**
    - **The host defining a module's path.** Allowing it fails `GlobalPublishingTest` (2).
    - **A module publishing over a host variable.** Allowing it at compile time fails `conflictWithHost` and
      `CheckerTest.aPublishedPathThatIsTakenIsE0306`.
    - **A permission given to another module.** Accepting it at compile time fails `replacementByAnotherModule`,
      whose install then refuses the module. Accepting it at install fails
      `aPermissionGivenToAnotherModuleSinceCompilationRefusesTheInstallation`.
    - **E0310 never reported.** This fails `ModuleBatchesTest` and `batchPublicationWithoutImport`.
    - **A function's publication fingerprint without its return type.** This fails
      `aPublishedFunctionWhoseSignatureChangedIsRefused`.
    - **A path value bound to the call site's current target.** Binding it there, not to the dynamic invoker, fails
      `replacedModuleFunction` and the proxy test of `JavaCallbacksTest`.
    - **A replacement that does not retarget the call site.** This fails 4 scripts, `GlobalPublishingTest` (2) and
      `JavaCallbacksTest`.
    - **No publication uses recorded.** This fails `InterfaceFingerprintTest` (5), the snippet dependency test and
      `CheckerTest`.
    - **The first form of the second break was too broad.** It skipped every host path, functions included, and so
      also allowed replacing a host function without permission. The install check then refused the warm-up, and
      every test failed.
93. **Step 11: an event takes at most 252 parameter slots, not 255.** One slot per scalar, and at least one per
    parameter, as for a host function. A host's raise is a host entry. `HostEntry.wrap`'s exception handler takes
    the throwable and the pin stack's depth before the arguments, and a method handle's call takes at most 255
    slots, the handle included. So a raise of 253 slots failed in `HostEntry.wrap` while a script's raise of it
    worked (`EventsTest.anEventTakesAtMost252ParameterSlots`; design 9.1 updated). The same limit applies to
    exported script functions that the host calls, which E0234 allows up to 255 slots: see the report of the step.
94. **Step 11: a `DeclaredHandler` linkage request.** Each declared handler is a request of its own, not an
    `EventSubscriber`. It resolves to the installation's immortal value of the handler, as a `FunctionConstant`
    does, and installation registers it once the initialiser returns. No code loads it, so a module's handlers
    never see the raises of its own initialiser (`ownHandlersAfterInitializer`). Its ordinal counts the module's
    handlers of the same event from 1, in source order: `on$tick$1`, `on$tick$2`. `EventSubscriber` is left to
    step 12, its only user (design 9.5 and 10.2 updated).
95. **Step 11: a script's raise is a host function call.** It binds to `BoundExpression.HostFunctionCall` with the
    path `events.<path>` and the event's raise signature, so the checks, sizing and ownership rules of host calls
    apply as they are (a call of any kind is an effect under R3). It is emitted through the `Event` linkage
    request. A struct argument is passed as its primary record, as to a host function. The call site of an event
    with record parameters is then the host-facing method `raise$i`, which reads the components before any
    handler runs. Size weights need no change: a raise is sized as a host function call, a handler as a function.
96. **Step 11: bridge-only runtime members.** `CompilerRuntime.eventBridgeMembers()` lists the registry's dispatch
    methods: `snapshot`, `size`, `activeValue`, `enter`, `trapped`, `leave`, `finish`. Only the event bridge unit
    may reference them. `SandboxAudit.eventBridgeViolations` audits that unit with them added, and its one rule for
    handlers is that each catches `ScriptTrap`. A module may not reference them (`SandboxAuditTest`, 4 cases).
97. **Step 11: smaller choices.**
    - `subscribe` is E0230, like any other member of an event, until step 12.
    - `return value;` in a handler is E0221, with the handler named `on <path>`.
    - A frame of an initialiser that a trap crosses is named `<module initialiser>`.
    - The test engines' first event is `entityHit(Creature, i32)`: the suite has no `Monster` fixture.
    - The warm-up paths are `event-handler`, `event-raise`, `event-record-raise`, `handler-trap`, `trap-listener`,
      `listener-throw` and `host-raise`. They are the probe's paths 18 to 20.
    - The interim tests `names/laterNamespace` and `names/laterNamespaceAsValue` are removed. `events/dispatch/`
      covers their cases: `unknownEvent` (E0307) and `eventAsValue` (E0231).
98. **Step 11: the parts broken on purpose.**
    - **Order by installation dropped.** This fails `handlersRunByModuleInInstallationOrderThenInDeclarationOrder`
      and `orderByModule`.
    - **Declaration order reversed.** This fails 8 `EventsTest` cases and 7 scripts.
    - **Handlers registered before the initialiser runs.** This fails `ownHandlersAfterInitializer` and
      `anEventsPathDoesNotConflictWithAGlobalOfTheSamePath`. With the removal of a failed installation's entries
      also dropped, `aModuleWhoseInstallationFailsRegistersNoHandler` fails too. In the order the step uses,
      that removal runs only if a JVM error hits after the registration, which no test can provoke.
    - **The policy without a listener.**
      - Keeping the last trap fails `withoutAListener...` and `withoutListener`.
      - Not adding the later traps as suppressed fails `withoutAListener...`.
      - Stopping at the first trap fails both.
      - A `finish` that throws nothing fails the warm-up, so every test fails.
    - **The listener not called.** The warm-up fails.
    - **No unwind before the listener (`abandon` removed).** At first, nothing failed:
      - `leave` unwinds after the handler anyway.
      - The counts are marked dirty only for a `call depth exceeded` trap. A handler's stack overflow is an
        `Error` that no dispatcher catches, so that trap reaches a dispatcher only from a nested host entry
        (already dirty) or a collection comparison (whose frames released their references).

      `theListenerRunsAfterTheTrappedHandlersPinsAreUndone` now fails: the listener calls a function that grows the
      list the handler's `for var` pinned.
    - **`leave` doing nothing.** Nothing fails. Declared handlers are immortal, so `enter` protects nothing, and
      after a trap `abandon` has unwound. Step 12's counted subscriptions are what make it observable.
    - **A dispatch reading the live registry instead of its snapshot.** This fails
      `aModuleInstalledDuringADispatchHandlesTheNextRaise`.
    - **The bridge catching `RuntimeException`.** The audit refuses the unit at the engine's build, which fails
      every engine with events and `SandboxAuditTest.acceptsTheGeneratedEventBridgeUnit`.
    - **No null checks in `vm.event`.** This fails `anEventInterfaceRefusesANullReferenceBeforeAnyHandlerRuns`.
    - **No argument checks in `vm.raise`.** This fails `aBoxedRaiseChecksItsArguments`.
    - **The host's raise wrapped with the exception mapping.** This fails `aRecordWhoseAccessorThrows...` and
      `aListenerThatThrows...`.
    - **A script's raise without the exception mapping.** The warm-up fails.
    - **Diagnostics not reported.**

      | Diagnostic                        | What fails                                                         |
      |-----------------------------------|--------------------------------------------------------------------|
      | E0118                             | `ParserTest` (3), `notAtTopLevel`, `snippetHandler`                |
      | E0307 for an access               | `unknownEvent`                                                     |
      | E0307 for a handler               | `CheckerTest` (1), `parameterMismatch`                             |
      | E0308                             | `brokenParameters`, `parameterMismatch`                            |
      | E0231 for an event or namespace   | `eventAsValue`                                                     |
      | E0231 for `raise`                 | `eventAsValue`                                                     |
      | E0230 for an event's member       | `eventMembers`, `subscribeNotYet`                                  |
      | E0237 for `Coroutine`             | `laterTypeName`                                                    |
    - **Handler frames unnamed.** This fails `ScriptStacksTest.aHandlersFrameNamesItsEvent` and 3 `EventsTest`
      cases.
99. **Step 12: `subscribe` borrows its handler.** F9 said the argument is moved if owned, retained if borrowed. The
    step always borrows it instead: the support method allocates the entry and the new array, then retains the
    handler (R1, which copies a scoped value), then publishes the array (R8). An owned argument, such as a new
    lambda's value, is released by the call's operation frame once the call returns (R4), as for a conversion to
    Java. The frame protects nothing, since the call runs no script code. This keeps R8's order inside one support
    method, whatever the argument's ownership, at the cost of a retain and a release for a new lambda. Design F9
    updated.
100. **Step 12: the member is `EventSubscriber.subscribe(FunctionValue)`.** Design 12 allowlisted
     `EventRegistry.subscribe(FunctionValue)`. The `EventSubscriber` linkage entry of amendment 94 is a support
     object of its own instead, holding the registry, the owner's name and its installation number, and its one
     public method is the allowlisted member; `EventRegistry.subscribe` is package-private. `Subscription.cancel()`
     is allowlisted as planned. `EventSubscriber` joins the operand classes. So that a subscriber knows its
     installation, `VmRuntime` takes the installation number before it resolves the linkage. A snippet's unit has
     no installation (`NO_INSTALLATION`, 0): a subscriber request from it is an `IllegalStateException`, which E0309
     prevents. Design 12 updated.
101. **Step 12: the order key and the cancelled mark.** An entry's order key is (installation, declared before
     subscribed, sequence): a declared handler's sequence is its declaration index, a subscription's the
     registry's count of subscriptions so far. An entry has no separate cancelled flag: its value, cleared when it
     is cancelled, is the mark, so `activeValue` returns `null` for a cancelled entry and the dispatch skips it.
     Cancelling a cancelled subscription returns at once. Design 9.6 updated.
102. **Step 12: what a failed installation cancels.** `VmEvents.cancelInstallation(installation, slots)` replaces
     step 11's removal of the installation's entries. `slots` is the identity set of the installation's function
     constants, lambda constants and lambda slots (`FunctionConstants.slotsOf`), taken before they are retired. It
     cancels every entry the installation owns and every entry whose value's slot is in `slots`, whoever owns it.
     It releases their values unless the counts are dirty, since the next recount then sets the counts without
     them, as `releaseCells` does.
103. **Step 12: smaller choices.**
     - `Subscription` is the semantic type `SubscriptionType.SUBSCRIPTION`: a reference scalar of class
       `support.Subscription`, not counted, never nullable. A pool slot of a sum type holding one keeps the type as
       it is, as a counted type does, since `Subscription?` does not exist.
     - The bound node is `SubscriptionCall(member, eventPath, operand)`. A cancel's operand is the handle, and its
       event path is empty.
     - `s.cancel` not called is E0207, any other member of a `Subscription` E0230, and arguments to `cancel` E0204.
       `events.e.subscribe` as a value is E0231, as `raise` is.
     - In a snippet, E0309 is reported after the argument is checked. So a lambda argument also reports E0294
       (`lambdaSubscribedInSnippet`).
     - The registries' active entries are roots named `events.<path>[<index>] (module <owner>)`.
     - The warm-up paths are `subscribe`, `cancel` and `dispatch-skips-cancelled`. They are the probe's path 21.
       `RuntimeWarmUp` also subscribes and cancels a declared handler's value directly.
     - The `vm.function` and `vm.call` refusals of a `Subscription` are tested in `HostCallsTest`, beside the
       function types', rather than in `VmTest`.
     - Interim tests: `events/subscriptions/subscribeNotYet` is deleted. The `CheckerTest` row pinning E0237 for
       `Subscription` now pins it for `Coroutine`, and a new row checks a `Subscription` local's type.
     - The script `laterTypeName` already pinned E0237 for `Coroutine` only, so it is unchanged.
     - A test checks that only `EventBridgeCompiler` calls `SandboxAudit.eventBridgeViolations`, by scanning the
       engine's classes (`onlyTheEventBridgeCompilerAuditsInTheEventBridgeMode`).
104. **Step 12: the parts broken on purpose.** Each was restored after its run.
     - **No retain on subscribe.** This fails 4 `EventsTest` cases, `keptBySubscription` and 2 more scripts, the
       registry rows of tables 1 and 5, and the warm-up.
     - **No release on cancel.** This fails 3 `EventsTest` cases, the table 1 registry row and
       `FunctionValueRandomTest`.
     - **`cancel` not clearing the value.** A second cancel then releases again, and a running dispatch calls the
       cancelled value. This fails `aSubscriptionHoldsItsValueUntilItIsCancelled`, `handlerCancelsAnother` and
       `nestedRaiseCancels`.
     - **The dispatch's protection removed (`enter`).** This fails `handlerCancelsItself`.
     - **`leave` doing nothing.** This fails 3 `EventsTest` cases, `handlerCancelsItself` and
       `keptBySubscription`.
     - **The dispatch reading the live array, not its snapshot.** This fails `handlerSubscribes` and
       `aModuleInstalledDuringADispatchHandlesTheNextRaise`.
     - **A failed installation cancelling nothing.** This fails
       `aFailedInstallationCancelsTheSubscriptionsOfItsFunctions`, `initializerSubscribesThenTraps` and
       `registeredByFailedModule`.
     - **Only the installation's own entries cancelled.** This fails the same `EventsTest` case and
       `registeredByFailedModule`.
     - **Entries wrapping a failed function cancelled too.** This fails `wrappedHandlerOfFailedModule`.
     - **The registries not roots of the recount.** This fails 2 `EventsTest` cases.
     - **No `checkcast` on a `Subscription` read from a cell.** This fails 3 `EventsTest` cases and 17 scripts.
     - **`vm.function` and `vm.call` accepting a `Subscription`.** This fails
       `aFunctionWhoseSignatureHoldsASubscriptionCannotBeCalledFromTheHost`.
     - **The size weight of a call, or the subscriber's linkage constant, dropped.** This fails
       `theEstimateCoversTheRealCodeAndConstantPoolOfSubscriptionsAndCancellations`, and for the weight also
       `theEstimateCoversTheRealCodeOfEveryFunctionOfTheScriptSuite`.
     - **Diagnostics not reported.**

       | Diagnostic                         | What fails                                                    |
       |------------------------------------|---------------------------------------------------------------|
       | E0309                              | `subscribeInSnippet`, `lambdaSubscribedInSnippet`             |
       | E0210 (the handler's type)         | `handlerTypeMustMatch`, and every subscription test           |
       | E0231 for `subscribe`              | `handlerTypeMustMatch`                                        |
       | E0207 and E0204 on `cancel`        | `subscriptionTypeRules`                                       |
       | E0279 for a `Subscription`         | `notReturnedToHost`                                           |
       | E0202 for a compound holding one   | `subscriptionsInCompoundsHaveNoEquality`                      |

     Two breaks made no test fail at first:
     - **Equality.** Dropping `Subscription` from `CollectionForms.hasEquality` failed nothing: a bare
       `Subscription` has no `==` by another rule. `subscriptionsInCompoundsHaveNoEquality` was added, and it fails.
     - **The size of the subscriber's linkage constant.** The lambdas' own constants hid it.
       `theEstimateCoversTheRealCodeAndConstantPoolOfSubscriptionsAndCancellations` now also subscribes one named
       function to 256 events, and it fails.

     One break still fails nothing: **no operation frame for `subscribe`**. The statement's frame releases the owned
     argument anyway, at the statement's end rather than at the call's return, and nothing in between can observe
     the count. The frame stays, for R4's timing.

     Cancelling twice without the early return releases nothing more, since the value is already cleared. So the
     soundness of a second cancel rests on clearing the value, which the third break removes.
105. **Step 13: parameter slot limits (design 1.1, 5.1, 6.1 and 11 updated).** The JVM allows 255 parameter slots in
     a method, the receiver or a method handle included. Private functions keep that limit (E0234 at 255). Four
     other places did not fit it, each found by a test at the limit:
     - **Exported functions.** The host calls them through `HostEntry`'s combinators. A function with a result
       needs four slots more than its parameters, and one without a result needs three. So an exported or published
       function of 252 to 255 slots compiled, but `vm.call` and `vm.function` failed with `bad parameter count`.
       The limit is now 251 for both kinds (`Limits.MAX_EXPORTED_PARAMETER_SLOTS`). Past it, `ExportChecks` reports
       E0234 with ` for an exported function` appended to the message.
     - **Methods and operators of exported types.** Importers call them through a call site's `dynamicInvoker`,
       which allows at most 253 slots. Past that, E0234 ends with ` for a method of an exported type`. Not
       reproduced at run time: the mechanism is the same as for an imported function.
     - **Function types.** A call through a value is `invokeExact(value, arguments...)`, so a function value of 254
       or 255 slots failed at its first call. `TypeContainment` now measures a function type's parameter slots, and
       past 253 a function type is E0258 (`... has too many parameter slots: 254, the limit is 253`). The check runs
       where a type is written, where a named function is taken as a value (`ExpressionBinder.bindFunctionValue`),
       and where a lambda is written. For lambdas this replaces `LambdaBinder`'s E0234, which had counted one leading
       slot and so allowed 254. Error types are skipped, since they have no layout.
     - **Java callbacks.** An interface whose method took 244 or more parameters made `Engine.build()` fail with an
       `InternalError` while it warmed up the adapter. One whose records needed more than 253 slots as a function
       value failed the same way. `CallbackInterfaces` now refuses both. The first is E0292, with the reason `its
       method takes 244 parameters, the limit is 243` (`MAXIMUM_PARAMETERS`, measured for `String` parameters,
       which need null checks). The second leaves the interface unmapped, and a function of its type is E0258.

     `vm.function` itself needs no other check: it refuses any signature the exported limit does not admit.
     `CompilerLimitsTest`'s widest bridge now takes 251 slots instead of 255. `ParameterSlotLimitsTest` calls
     functions at each limit from the host and from Java callbacks it generates with the ClassFile API, and checks
     the refusals one past each limit. Scripts cover each diagnostic at the limit and one past it:
     - `functions/exportedParameterSlotsAtLimit`, `functions/exportedTooManyParameterSlots` and
       `globalscope/publishing/publishedTooManyParameterSlots`;
     - `functions/privateParameterSlotsAtLimit` (255);
     - `functions/values/valueParameterSlotsAtLimit`, `functions/values/valueTooManyParameterSlots` and
       `functions/values/functionTypeTooManyParameterSlots`;
     - `functions/lambdas/lambdaTooManyParameterSlots`;
     - `modules/exports/methodParameterSlotsAtLimit` and `modules/exports/methodTooManyParameterSlots`.
106. **Step 13: the allocation proofs.** `AllocationProbe` runs six new workloads, each measured by
     `ThreadMXBean.getThreadAllocatedBytes`. A run is 100,000 calls after 200,000 warm-up calls, and the result is
     the minimum of three runs. The workloads use a `rules` module and a `probe` module that imports it:
     - `lambdas`: capturing lambdas passed as scoped values to a helper, capture-free lambdas, a named function, a
       direct lambda, a lambda called where it is written, and calls through a named value, a module variable and
       list elements;
     - `members`: `sortBy` and `sortByDescending`, `sort` and `sortDescending`, and `indexWhere`, `find` and `any`,
       each both inlined and called through a value; also `removeWhere`, with the removed elements added back;
     - `modules`: cross-module calls;
     - `subscriptions`: 1,000 host raises of an event with 10 handlers (6 capturing lambdas, 2 named functions and
       2 capture-free lambdas);
     - `stored`: a capturing lambda stored into a module variable at each call;
     - `storedInJava`: its Java baseline. `FunctionSlot.newValue` builds the same layout of captures (one `int`
       capture and one reference capture).

     Measured on this machine, with and without escape analysis (bytes for the whole workload; the probe's empty
     workload measures 16):

     | Workload        | `+DoEscapeAnalysis` | `-DoEscapeAnalysis` |
     |-----------------|---------------------|---------------------|
     | `lambdas`       | 16                  | 16                  |
     | `members`       | 16                  | 16                  |
     | `modules`       | 16                  | 16                  |
     | `events`        | 0                   | 0                   |
     | `subscriptions` | 0                   | 0                   |
     | `stored`        | 9,600,016           | 9,600,016           |
     | `storedInJava`  | 9,600,216           | 9,600,216           |

     A stored lambda allocates 96 bytes: its value and its capture arrays, the same as the baseline.
     `NoAllocationTest` asserts that every workload but the stored ones stays under 1 KiB. It asserts that
     `storedInJava` is at least 48 bytes per call, and that `stored` is within 1 KiB of `storedInJava`.
     `functionCodeAllocatesOnlyTheLambdasItStores` checks the bytecode of the probe module: it holds no `new`,
     `newarray` or `anewarray`, `newValue` is called only in `store` and `subscribeAll`, and `pushScoped` is called
     only in `lambdas`. Each claim was broken on purpose once, and each break was restored:
     - the arena allocating each scoped value, as in checking mode: `lambdas` 14,400,016 bytes;
     - the dispatch copying its snapshot at each raise: `events` 11,200,000 and `subscriptions` 5,600,000;
     - `removeWhere` allocating its marks at each call: `members` 4,800,016;
     - the cross-module call site wrapped in an allocating adapter: `modules` 7,995,920;
     - direct lambdas made allocating: `lambdas` 9,600,016;
     - a stored lambda creating one more array: `stored` 12,000,016, and `lambdas` 2,400,016 for the same reason.

     Each break failed the measured test.
107. **Step 13: the size estimates of boundary code (`CodeSizeEstimate` changed).** The plan asks for every kind of
     function code at N and 2N, with the borrow checker on and off. The table of steps 2 to 5 already did that.
     Steps 6 to 12 had only single-size tests with the borrow checker off. Two new tests close the gap:
     - `theEstimateOfEachKindOfBoundaryCodeIsCloseToItsRealCode` covers eight kinds: cross-module calls (one
       returning a struct), cross-module function values, imported variable reads, path calls, path values, raises,
       subscriptions of a capturing lambda, and subscriptions of a named function, each cancelled. It uses the
       1.5 criterion of M5.
     - `theEstimateOfEachKindOfConversionCoversItsRealCode` covers conversions of a named function and of capturing
       lambdas, one of them capturing a collection.

     Measuring them found two loose weights. An imported `i32` read was estimated 1.6 times its code: a cell read
     was weighed nine bytes, a `checkcast` included, but only cells of a reference type need one. An imported
     string read assigned to a module variable was 3.2 times its code: a whole module or global variable assignment
     fell through to the generic 16 bytes. Both are now exact:
     - `cellReadBytes(Type)` gives six bytes, plus `CHECKCAST_BYTES` when `VariableEmitter.castClassOf` names a
       class;
     - `ModuleVariableAssignment` and `GlobalVariableAssignment` weigh `CELL_WRITE_BYTES` plus their value.

     `theEstimateCoversTheRealCodeOfExactlyWeighedNodes` gains `cell = x + #;`, `ncell = t;` and `g.count = x;`.
     Each weight was broken on purpose (the read one byte short, each write one byte short, the `checkcast` left
     out), and each break failed that test.

     **Open finding:** conversions are 1.6 to 2.7 times their real code. A plain Java call is 2.2 times its code as
     well, so the cause is the generic weight of a Java call (`JAVA_CALL_ALLOWANCE`, M3). That weight covers the
     largest call with its handler. The conversion test asserts coverage only, and its doc comment says why. An
     exact Java call weight would need a weight per call shape, which is outside this step.
108. **Step 13: the coverage audit.** The audit compared four things with design 13 and the steps:
     - each directory of design 13 (all exist, from 6 to 23 files each);
     - each checked case of 3.3, 4.3, 6.9, 7.4 and 9.7, against the suite and the Java tests;
     - the five tables;
     - `WarmUpCoverageTest` against every step's warm-up paths: all 34 are listed, and the test checks their
       markers. Step 11's `raise` became `event-raise`, `event-record-raise` and `event-handler` (amendment 91).

     Gaps found and filled:
     - **3.3's case `fn outer(f: fn()) { inner(fn() => f()); }`**, where freezing `g` copies the scoped `f` it
       captures, had no test. `functions/scoped/frozenCaptureOfScoped` adds it, so `ScopedValueCoverageTest` also
       runs it with the checker off. Java calls the stored callback after a scoped call with more captures of each
       kind has reused the arena object, and it prints `f`'s own capture.
     - **Table 1** lacked two holders of 2.4: a capture and a hidden local. `FunctionHolderCoverageTest` adds "capture
       of a stored lambda" and "hidden local of a match" (a call's result as the scrutinee), across every position
       type and replacement form (1,444 cases in the class).

     Every M6 diagnostic has a script test. These are E0117, E0118, E0290 to E0294, E0301 to E0310 and W0008, and
     also the changed E0108, E0207, E0216, E0230, E0231, E0234, E0237, E0239, E0240, E0258, E0285 and E0289.
     `FUNCTION_UNAVAILABLE` is covered by `traps/functionUnavailable`, `modules/imports/valueOfFailedModule`,
     `events/subscriptions/wrappedHandlerOfFailedModule` and `ModulesTest`. Each public API member has a test:
     - `compileAll` and `loadAll` (`ModuleBatchesTest`);
     - `permitReplacement` and `definingModule` (`GlobalPublishingTest`);
     - `declareEvent`, `Vm.event`, `Vm.raise`, `setEventTrapListener`, `EventTrapListener` and `Subscription`
       (`EventsTest` and the `events/` scripts);
     - `ApiAccess.Factory.newScriptTrap` (`PinStackTest`, `CountErrorTest`, `ReturnRegistersTest`).

     Remaining, each recorded earlier:
     - E0283 is reported twice for a `Map<fn(), i32>` literal (amendment 31);
     - `Keeper`, `Brittle` and `BrittleCheck` in `CallbackFixtures` have no README rows, since no test engine
       declares them (amendment 49);
     - `CaptureCoverageTest`'s inlined form is weak by nature, since an inlined lambda is no value.
109. **Step 13: the events example.** `be.imgn.script.examples.events` is the host. Four monsters fight, and the host
     deals each blow with `combat.damage`, called through an `IntBinaryOperator`. It raises `entityHit` and
     `entityDied` through `EntityHit` and `EntityDied`, from `vm.event`, then advances `Timer`, which rings the
     scripts' `Alarm`s. The modules are loaded with `loadAll`, listed `loot, achievements, combat`, and the VM
     installs them as `combat, loot, achievements`:
     - `combat` exports the damage rules and the struct `Drop`;
     - `achievements` has declared handlers, and a subscription kept in an `Option<Subscription>` whose capturing
       lambda cancels itself;
     - `loot` passes the named function `decay`, which sets the next alarm itself, and a lambda capturing a drop to
       the timer. It removes expired drops with `removeWhere` and lists the others with `sortBy`.

     `EventsExampleTest` compares the story with `transcript.txt`. `script-examples/README.md` and
     `docs/design/06-testing.md` list the example.
110. **Step 14: the workloads design 15 leaves open.** Each is described in `benchmarks.md`; the choices are:
     - **`RemoveWhereBenchmark`.** The list cannot be refilled by `add` and still hold dead elements spread through
       it, so each element's `hp` is the round in which it dies, and the predicate is `fn(p) => p.hp <= now`, `now` a
       local the inlined lambda captures, rather than `p.hp <= 0`. Every element lives two rounds, so each call
       removes the older half (at the front), moves the 5,000 others and adds 5,000. The Java columns compact in one
       pass; the reported `removeIf` refills with new records.
     - **`SortBenchmark`.** `sortBy` sorts by `distance` (`f32`), then back by `id` (`i32`), so that each call sorts
       two unordered lists without copying any; the baseline makes the same two sorts. `sortInts` refills its
       `Array<i32>` from a second array with a `for` loop before `sort()`, and the baseline refills its `int[]` with
       the same loop. Both languages draw the numbers from one linear congruential generator.
     - **`EventBenchmark`.** The ten Java lambdas return values that the loop adds to a field; `dispatchMortal`
       (ten lambdas capturing an `i32`, on a second event) is reported against the same baseline.
     - **`ModuleBenchmark`.** The two modules are loaded with `loadAll`; the baseline is the same loop calling the
       same function declared in the calling module, as design 15 says, so both sides are script code.
     - **`LambdaBenchmark`.** `scoped`'s helper calls the lambda for each index of a 1,000-element `List<f32>` the
       lambda captures with an `f32`; the Java helper takes a lambda over a `float[]`. `create` also calls the
       stored lambda once, and the Java baseline its stored lambda, so that the Java field is read.
     - **`JavaCallbackBenchmark`.** The script passes a capture-free `fn(x) => x + 1` to a host method taking an
       `IntUnaryOperator`; each benchmark call is a Java loop of 1,000 calls.
111. **Step 14: how the runs were read.** "0 B/op" for a call of a millisecond or more is read as M5 read `nbody`:
     `gc.alloc.rate.norm` then shows JMH's own bookkeeping, about 7 KB per iteration, spread over few calls (the
     sorts: 12.6 and 4.6 B/op). A run with ten-second iterations divides it by ten (1.28 and 0.46 B/op), which shows
     that no call allocates. The noise rule's `-f 5` rerun also covered a pair whose reported third method was wide
     (`removeIf`), as M5 did for `addStructs`. A rerun slower than its record also ran, in the same session, on jars
     of M5's last commit (`650544d`) built in a scratch directory, so that the code is told apart from the machine.
     Results, for the implementation review: three thresholds missed (`removeWhere` 3.41, `sortInts` 1.94, `scoped`
     6.53), each with its cause; M5's four misses unchanged; `vm.evaluate` of a cached text about 2 ns slower than
     M5's jars in the same session, cause not found. No code or threshold was changed.
112. **Step 15: chapters beyond design 19's list.** The design chapters 05-09 (a module's paths refused to the host),
     05-10 (snippets and publications, E0294 and E0309, the `vm.evaluate` rerun), 05-11 (snapshots holding interfaces,
     the installation steps and their undoing) and 05-14 (the sorts, handler order and batch order) also described M6
     as a plan or not at all, and are updated, with their index tags. The compiler chapters 3.3 to 3.5 are left as they
     are: they say nothing false about M6, and the milestone design and this plan hold the lowering and emission of
     function values and events.
113. **Step 15: the fixtures of the Java tests.** `Keeper`, `Brittle` and `BrittleCheck` of `CallbackFixtures` are
     not declared by any test engine (`JavaCallbacksTest` declares them on engines of its own), so the suite README
     lists them in a table of their own after the fixture records, rather than among the classes every test engine
     declares.
114. **Step 15: what the documents found.**
     - `docs/DIAGNOSTICS.md`'s E0108 still said that `export global` is reported "until modules can publish into the
       global scope"; it now says which items cannot be exported (an `import`, an `on` handler, a statement).
     - E0283 is reported twice when a map literal has an expected map type with an invalid key type (`let m:
       Map<List<i32>, i32> = [[1]: 1];`, and `Map<fn(), i32>`): once at the type, once at the literal's first key.
       This is the checker's behaviour for every invalid key type, not only function types; `DIAGNOSTICS.md` now says
       so. Left for the implementation review.
     - The design chapters said `vm.function` and `vm.call` refuse a function over 251 parameter slots. They have no
       such check: E0234 refuses such an exported function at compile time (amendment 105), and the chapters say so.
     - The design chapter 05-08 follows `Vm.variable`'s Javadoc and code: a published variable reaches the host when
       its type is `i32`, `f32`, `bool`, `string` or a declared class, nullable or not; a published struct is
       refused until M9.
115. **Step 15: doc-comment fixes.** `Vm.function` and `Vm.call` had their Java examples collapsed onto one line
     with the fence (` ```java public interface ...`) and their `@since` tag joined to the end of the previous tag;
     both blocks are fenced again and the tags split, which `spotless:apply` keeps. `ReferenceCell`'s class comment
     now says that it also holds collections, function values and subscriptions.
116. **Implementation review 1: a function type held by a recursive type counts all its slots (design 1.1
     updated).** `TypeContainment` measured a function type's parameter slots while the component of recursive
     types holding it was being measured, and counted a type of that component met again as no slots. So
     `struct Big { ..., cb: Option<fn(Big, Big, Big) -> i32> }`, with `Big` of 102 values, compiled, and `vm.load`
     threw `IllegalArgumentException: bad parameter count 307` when it linked the call through `cb`. Once a
     recursive component is measured, `measureFunctionSlotsAgain` measures its types again with no component being
     measured, so that every type's size comes from the completed sizes, and takes only the parameter slots from that
     measure (a type met again would deepen it). A type past 253 slots is E0258 at its name, as a type holding a
     too wide function type already was; a type that holds it is erroneous silently. The other places amendment
     105 checks already used complete sizes: a written type, a named function taken as a value and a lambda are
     measured after the module's types are, and a callback interface's mapping and the parameter slots of exported
     functions (251) and of methods of exported types (253) count layouts, which are exact. Scripts, each case at
     the limit and one past it:
     - `functions/values/recursiveTypesParameterSlotsAtLimit` (calls through each value) and
       `functions/values/recursiveTypesTooManyParameterSlots`: a field of the type's own struct behind an `Option`,
       two mutually recursive structs (one by value, one through a function), a variant of the type's own enum, a
       `List`; one past the limit also behind a `Map`, a `Result` and a function type's parameter;
     - the review's two probes, past the limit: `functions/values/recursiveFieldCalledThroughValue` (306 slots) and
       `functions/values/recursiveFieldCalledOnePastTheLimit` (254);
     - `modules/exports/recursiveParameterSlotsAtLimit` and `modules/exports/recursiveTooManyParameterSlots`: an
       exported function and a method of an exported recursive type. These passed before the fix.

     The note that amendment 105 left on this gap, and its echo in design chapter 02, are removed.
117. **Implementation review 1: a snippet depends on a publication by its fingerprint (design 6.8 updated;
     supersedes the comparison of amendment 88).** A snippet's dependency on a module's publication compared
     signatures with `equals`, which compares a module's struct types by identity. So a snippet compiled in one VM
     was refused in another VM of the engine where the same module was installed, with `global 'make' changed from
     'fn() -> P' to 'fn() -> P'`, even for a real change. `Dependency` now carries, for such a dependency, the
     publication's `DefinitionFingerprint`, and `GlobalState.validate` and `EngineSnippetCache.isCurrent` compare
     it, through `PublicationUses.differenceFrom`, which `validatePublicationUses` uses too: the path must still be
     published, a non-function by the same module, with an equal signature text and equal layouts. A refusal names
     the first difference, as for a module (`type 'pairs.Pair' changed since the snippet was compiled: 'field a:
     i32' became 'field a: string'`); `DefinitionFingerprint.differenceFrom` takes how its message names the unit.
     Tests: `GlobalPublishingTest.aSnippetUsingAModuleTypeRunsInAnotherVmWithTheSameModule` (the review's
     `Snip2`, with a published variable and a construction too, and the engine's cache handing the second VM the
     first VM's compilation) and `aSnippetIsRefusedWhereALayoutItReachesChanged` (the review's `Snip`: a published
     struct's field, and a field of a type a published function returns). Broken on purpose: with the fingerprint
     comparison skipped for snippets, `aSnippetIsRefusedWhereALayoutItReachesChanged` fails (no refusal), and no
     other test of the suite does; with `isCurrent` accepting any publication, the same test fails with a
     `BootstrapMethodError` when the engine's cache gives the second VM the first VM's snippet.
118. **Implementation review 1: a stack overflow in a handler, and E0283 twice.** The reference (12.5) and design
     chapter 05-06 now say that `call depth exceeded` in a handler ends the dispatch and the raise without calling
     the listener or the later handlers, as design 9.5 says.
     `EventsTest.aStackOverflowInAHandlerEndsTheDispatchWithoutTheListener` checks it for a handler's own
     recursion, with later handlers in its module and in another.
     E0283 reported twice (amendment 31, step 15's note in `DIAGNOSTICS.md`) is left: the literal is bound with an
     erroneous expected type, and it reports what it infers whatever made that type erroneous. Other literals do
     the same (`let o: Unknown = [];` and `let p: Map<List<i32>, i32> = [:];` give E0262 after the type's error).
     Silencing E0283 alone under an erroneous expected type would also hide a real error (`let n: Unknown =
     [[1]: 1];`), and silencing every literal's inference errors there is a wider change than the review asked.
119. **Implementation review 2: a host interface may inherit its method from a non-public interface (design 5.1
     updated; design chapters 02 and 05-05).** `public interface Notice extends NoticeBase {}`, where the
     package-private `NoticeBase` declares the method, passed `declareClass`, and then `Engine.Builder.build()`
     threw `IllegalStateException` from the proxy warm-up, and `defineFunction(name, Notice.class, …)` refused it
     with `its method is not accessible`: both reached the method through reflection on the `Method`, whose access
     check is against its declaring interface. `HostInterfaces.handleOf` now finds the method with
     `MethodHandles.publicLookup().findVirtual` on the host interface itself, as Java code calling
     `notice.notice(…)` resolves it; the warm-up calls the proxy through it, inside a `Runnable` proxy as the
     entry's warm-up does, and `boundMethod` binds it. `AdapterUnits` names the host interface, not the method's
     declaring one, in its unit's loader name (`<adapter I>`), its messages and its `null` checks. `vm.function`,
     `vm.event`, snippet handles and the E0292 mapping only read the method's types, and already accepted such an
     interface. The sandbox does not widen: the handle is resolved through a public interface of an exported
     package, by the public lookup, which grants nothing any other code lacks; the generated adapter names no
     interface (`SandboxAudit` still audits it); and `NoticeBase` never becomes a script type, nor its members
     visible to scripts, since only declared classes are (language 10). Tests:
     `JavaCallbacksTest.anInterfaceInheritingItsMethodFromANonPublicOneConverts` (the engine builds; a named
     function and a lambda convert; the `null` check names `Notice`),
     `HostFunctionsTest.anInterfaceInheritingItsMethodFromANonPublicOneIsAHostInterface` (`defineFunction` on the
     builder and on the VM, and `vm.function`), and
     `EventsTest.anInterfaceInheritingItsMethodFromANonPublicOneRaisesAnEvent`, with the fixtures
     `CallbackFixtures.Notice` and `NoticeBase`, out of the reach of the runtime's packages.
120. **Implementation review 2: a fingerprint writes a variant as it is declared.** A sum type's layout wrote each
     variant with its Java form constant (`variant Hit POSITIONAL(0: i32)`), which reached the host in
     `DefinitionsChangedException`. It now writes `variant Hit(i32)`, `variant Hit { amount: i32 }` or
     `variant Miss`: the punctuation tells the forms apart, so layouts that differed still differ.
     `InterfaceFingerprintTest.aVariantChangeOfAnEnumReachedThroughAResultIsRefused` now checks the whole message
     for each change. Broken on purpose: with every variant written `Hit(i32)`, form and field names left out, its
     case changing `Hit(i32)` to `Hit { amount: i32 }` fails, the change no longer refused.
