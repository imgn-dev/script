# Milestone 4: Data types — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"). It has 39 steps. Each step is delegated to one
implementation agent, which reads that step and nothing else of this plan, works in the worktree
`.claude/worktrees/milestone-4` on the branch `milestone-4`, and ends with `./mvnw -B verify` and
`./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what now works (Conventional Commits,
subject only). Steps run one at a time, in order; each builds on the commits before it.

**What every agent reads before its step:** `docs/PROJECT_BRIEF.md` ("How a run works", "Code readability",
"Testing"), the root `CLAUDE.md`, the section "Conventions for every step" below, the design sections its step lists,
the indexes `docs/design/README.md` and `docs/language/README.md`, the chapters its step lists, and
`script/src/test/scripts/README.md`. The chapters of `docs/design/` and `docs/language/` are drafts of record for M4:
where they disagree with `design.md`, `design.md` wins (they are rewritten in steps 37 and 38).

A deviation from this plan found during implementation is recorded in a section "Amendments during implementation" at
the end of this file (the first such amendment creates it), never made silently. A bug found in earlier code is first
reproduced by a test.

## Conventions for every step

- **Readability** (brief, "Code readability"): descriptive names, no dense expressions or nested ternaries, small
  methods named for what they produce in script terms, named constants instead of magic numbers, comments that say
  why. Emitters comment the operand stack (`// Stack: cell, value.`) wherever it is not obvious.
- **The parent's static analysis**, which the build enforces and which may not be weakened:
  - NullAway: every package is `@NullMarked` (`package-info.java`); nullable values are `@Nullable` (JSpecify).
  - Error Prone, among others `ReferenceEquality` (compare `ScriptType`, `Type` and records with `equals`),
    `ImmutableEnumChecker` (no mutable or non-immutable state in enum constants), `ArrayRecordComponent` (no array
    components in records), `TypeParameterUnusedInFormals`.
  - Checkstyle: lines of at most 120 columns; methods of at most 60 lines; cyclomatic complexity at most 12, where
    **each `case` of a switch counts** (so new cases of a sealed type are grouped under a sealed sub-interface, as
    `BoundExpression.Literal`, `Operation`, `Invocation` and `ControlValue` are, and each group gets its own method);
    at most 4 `return`s (2 in a `void` method); at most 7 parameters; **no trailing comments** (a comment, the
    operand-stack comments included, stands on its own line); no catching or throwing `Exception`,
    `RuntimeException`, `Throwable` or `Error`; `FinalClass`, `HideUtilityClassConstructor`, `DeclarationOrder`,
    `InnerTypeLast`, `VisibilityModifier` (public non-final fields only in test fixtures, with `@ScriptField`).
  - Spotless (Palantir Java Format): run `./mvnw -B spotless:apply` before `verify` if formatting fails.
- **Doc comments** are `///` Markdown comments (JEP 467), lines kept under about 116 columns so that Spotless does not
  split them. Public API types and methods get Javadoc with `@since 0.1.0`, and every public method checks its
  arguments first (`NullPointerException`, `IllegalArgumentException`, `IllegalStateException`), as M2 and M3 do.
- **No `@SuppressWarnings`** in main code. In test code only `@SuppressWarnings("NullAway")` on a local variable or a
  method.
- **Recursion:** every stage that walks a tree recursively uses plain loops, not streams, in the recursion (each
  stream adds stack frames per nesting level, which the nesting limit's stack budget cannot afford; see `Lowerer`'s
  class comment).
- **Pipeline and interim rules.** The order of passes and the rules that change meaning from step to step are in
  the sections "Pipeline" and "Interim rules" below; an agent reads both, whatever its step.
- **Exhaustive switches.** Adding a case to a sealed type (`Type`, `BoundExpression`, `BoundStatement`,
  `BoundCondition`, `TopLevelItem`, `Expression`, `Statement`, `Pattern`, `TypeSyntax`, `LinkageRequest`, `Signature`,
  `ExpectedResult`, `JavaValueType`) breaks every pattern switch over it at compile time; fix them all. The known sites:
  - over the bound tree: `BoundTreeWalker`, `ExpressionCompletion`, `Operands`, `ConstantFolder`, `MappedCalls`,
    `Lowerer` and `Completion`, `ExpressionEmitter`, `StatementEmitter`, `ControlFlowEmitter`, `VariableEmitter`,
    `JavaEmitter`, `ModuleSizeCheck`, and the walker of `LoweringInvariantTest`;
  - over `Type`: `JvmTypes`, `Assignability`, `HostTypes`, `Signature`, `Cells`, `JavaTypes`, `OverloadResolver`;
  - over syntax: `Parser`, `ExpressionParser`, `PatternParser`, the binders, and the test helper `SyntaxPrinter`.
  A node that lowering removes is rejected by the emitter with `IllegalStateException` (the existing `notLowered`).
- **Diagnostics.** A new code gets its `DiagnosticCode` constant (name and template as listed in this plan), an entry
  `### Exxxx` in `docs/DIAGNOSTICS.md` (message, explanation, a short example) and at least one script test, all in
  the commit that adds it: `ScriptSuiteCoverageTest` enforces this. A retired code moves to the page's "Retired
  codes" section and its constant is removed. Templates are formatted with `Locale.ROOT`.
- **Support members.** A runtime method that generated code calls lives in a public final class of
  `be.imgn.script.internal.runtime.support` (no static initialiser, no lambdas, no string `+`, no `invokedynamic`:
  `RuntimeWarmUpTest` checks), is a `CompilerRuntime.RuntimeMember` listed in `MEMBERS`, its class an operand class
  (`CompilerRuntimeTest`), and is called **directly by `RuntimeWarmUp` in the same commit** on every path (normal and
  each branch): `RuntimeWarmUpTest` scans the invoke instructions of `RuntimeWarmUp.class` itself, so the calls must be
  in that class. No test class may live in the `support` package.
- **Warm-up paths.** A step that adds a generated-code path between scripts and the host adds it to `RuntimeWarmUp`'s
  module text and to `ClassInitialisationProbe` (run deep in its recursion), so that `WarmUpCoverageTest` proves no
  class is initialised and no `LambdaForm` spun after the warm-up. Step 34 marks each path with a `// warm-up: <path>`
  comment that `WarmUpCoverageTest` checks.
- **Script tests:** one behaviour per file, a lower-camel-case name that is a valid module name, at least one
  expectation. A test of a valid program is a file that runs and prints. A new fixture class gets a row in the suite
  README (`ScriptSuiteCoverageTest` checks the fixture table); a new directive is documented there and tested in
  `TestScriptParserTest`.
- **Front-end steps.** Some steps bind constructs that only a later step lowers. In those steps no test compiles a
  valid program using them (the emitter would throw `notLowered`); the step says what it tests instead. A warning has
  no error to stop its file from running, so the warning files of such steps (W0004, W0005) also hold the line
  `let keepFromRunning: i32 = ""; // expect error E0210: expected a value of type 'i32', found 'string'`; step 16
  (step 17 for Java type and enum patterns, step 18 for `f32` and `string` patterns) removes that line from each and
  makes the file run. Valid programs that a
  front-end step must still exercise (an exhaustive `match`, for instance) carry the same line.
- **Documents.** Each step updates `docs/DIAGNOSTICS.md` and the suite README for what it adds. The chapters of
  `docs/language/` and `docs/design/` are rewritten in steps 37 and 38, not per step; code comments and Javadoc are
  kept accurate in every step.
- **Generated code** of every suite file is verified (`ClassFile.verify`) and audited (`SandboxAudit`) by the runner;
  nothing is needed per step for that.


## Pipeline

Every step works within this order of passes; steps 13–21 rely on it:

```
parse → bind (Checker passes; TypeDeclarationBinder first) → pattern analysis → decision trees
      → lowering: scalar expansion (with match lowering and materialisation of mapped calls) → spilling
      → size check → emission
```

- **Binding** builds the bound tree (immutable records), as today.
- **Pattern analysis** (step 13) and **decision trees** (step 15) run in the checker after binding, **even when the
  module has other errors** (the auxiliary-error files rely on it), over every `match` and `if let` of the module and
  its snippets in **source-offset order**, collected with `BoundTreeWalker`. Their results go into an identity-keyed
  side table, `PatternResults` (an `IdentityHashMap` from the bound `match` or `if let` node to a
  `PatternResult(boolean checked)`, to which step 15 adds `@Nullable DecisionTree tree`), carried by `BoundModule`
  and `BoundSnippet` to the lowering. Bound nodes are never rebuilt for it.
- **Lowering** runs only on modules without errors. `ScalarExpansion` takes compound values apart (design 7.5 rules
  1–7); `MatchLowering` (step 16) turns each `match` and `if let` into a `LoweredMatch` from its tree; a mapped Java
  call whose value is used is lowered (step 20) to the statement `MaterialisedCall` inside a value block. All three
  run in one walk, since they nest.
- **Spilling** (step 19) runs last over the lowered tree. Its needy nodes: loops, mapped calls inside M3's
  `ResultMatch` conditions (until step 20 removes that node), and `MaterialisedCall` statements (from step 20), which
  it moves out of value blocks to their evaluation point.
- **Size check and emission** see only scalar nodes and the lowered-only nodes.

## Diagnostic codes

New codes:

| Code  | Constant                        | Template                                                                           | Step       |
|-------|---------------------------------|------------------------------------------------------------------------------------|------------|
| E0110 | `TYPE_NOT_AT_TOP_LEVEL`         | `types can only be declared at the top level of a module`                          | 2          |
| E0111 | `EXPECTED_PATTERN`              | `expected a pattern, found %s`                                                     | 10         |
| E0112 | `METHOD_WITHOUT_SELF`           | `a method must take 'self' as its first parameter`                                 | 6          |
| E0113 | `SELF_MISPLACED`                | `'self' can only be the first parameter of a method or a parameter of an operator` | 6          |
| E0114 | `TYPE_WITHOUT_MEMBERS`          | `'%s' needs at least one %s`                                                       | 2, 7       |
| E0257 | `TYPE_CONTAINS_ITSELF`          | `'%s' contains itself through %s; a struct or sum type cannot contain itself`      | 2, 7, 8    |
| E0258 | `TYPE_TOO_LARGE`                | `'%s' has too many %s: %d, the limit is %d`                                        | 2, 7       |
| E0259 | `TYPE_NESTED_TOO_DEEPLY`        | `'%s' nests types too deeply: %d levels, the limit is 32`                          | 2          |
| E0260 | `MISSING_FIELD_VALUE`           | `'%s' needs a value for '%s'`                                                      | 3          |
| E0261 | `FIELD_GIVEN_TWICE`             | `field '%s' is given twice`                                                        | 3          |
| E0262 | `TYPE_NOT_INFERRED`             | `the type of '%s' cannot be inferred here; store it in a typed variable first`     | 8          |
| E0263 | `FIELD_OF_JAVA_STRUCT_ASSIGNED` | `cannot assign to a field of '%s', a struct read from Java; assign the whole value` | 28        |
| E0264 | `OPERATOR_WITHOUT_OWN_TYPE`     | `operator '%s' of '%s' needs a parameter of type '%s'`                             | 22         |
| E0265 | `OPERATOR_PARAMETER_COUNT`      | `operator '%s' takes %s`                                                           | 22         |
| E0266 | `LESS_THAN_NOT_BOOL`            | `operator '<' must return 'bool'`                                                  | 22         |
| E0267 | `AMBIGUOUS_OPERATOR`            | `'%s' is ambiguous: both '%s' and '%s' define it`                                  | 22         |
| E0268 | `INVALID_TO_STRING`             | `'toString' must take only 'self' and return 'string'`                             | 6          |
| E0269 | `MATCH_NOT_EXHAUSTIVE`          | `this 'match' does not cover every value: missing case '%s'`                       | 13         |
| E0270 | `ALTERNATIVES_BIND_DIFFERENTLY` | `the alternatives of this pattern bind different names or types: %s`               | 11         |
| E0271 | `NAME_BOUND_TWICE`              | `'%s' is bound twice in this pattern`                                              | 12         |
| E0272 | `EMPTY_RANGE_PATTERN`           | `this range matches no value`                                                      | 11         |
| E0273 | `PATTERN_FIELD_COUNT`           | `'%s' has %d fields, but the pattern gives %d`                                     | 12         |
| E0274 | `PATTERN_FIELD_MISSING`         | `the pattern of '%s' does not mention '%s'; add it or '..'`                        | 12         |
| E0275 | `TYPE_PATTERN_NEVER_MATCHES`    | `a value of type '%s' is never a '%s'`                                             | 11         |
| E0276 | `MATCH_TOO_COMPLEX`             | `%s; split %s`                                                                     | 13, 15     |
| E0277 | `TYPE_ARGUMENT_COUNT`           | `'%s' takes %s, found %d`                                                          | 2, 8       |
| E0278 | `WRONG_CONSTRUCTOR_FORM`        | `%s; write '%s'`                                                                   | 7, 12, 23  |
| E0279 | `NOT_RETURNABLE_TO_HOST`        | `a value of type '%s' cannot be returned to the host`                              | 8, 31      |
| E0280 | `EMPTY_TYPE_MISPLACED`          | `'()' can only be a type argument`                                                 | 2          |
| E0281 | `CONSTANT_CYCLE`                | `'%s' depends on itself through %s`                                                | 6          |
| W0004 | `UNREACHABLE_PATTERN`           | `unreachable pattern`                                                              | 13, 14     |
| W0005 | `BINDING_LOOKS_LIKE_CONSTANT`   | `'%s' binds a new name here; %s`                                                   | 11         |
| W0006 | `UNREAD_RESULT`                 | `'%s' holds a Result that is never read; its error is ignored`                     | 21         |

The `%s` parts of the codes with several messages, exactly:

- E0114: `field` (step 2) or `variant` (step 7).
- E0258: `values` with the limit 127 (step 2), or `variants` with 256 (step 7).
- E0276: `this pattern match is too complex to check` with `it`, or `the pattern matches of this module are too
  complex to check in total` with `them`.
- E0277: `one type argument`, `two type arguments` or `no type arguments`.
- E0278: `variant 'Hit' has named fields`, `variant 'Heal' has positional fields` or `variant 'Miss' has no fields`,
  with the form to write (`Outcome.Hit { ... }`, `Outcome.Heal(...)`, `Outcome.Miss`, the path as the script wrote it);
  or `'vec2' is a struct` with `vec2 { ... }`.
- E0265: `two parameters` (`+`, `*`, `/`, `%`, `<`) or `one or two parameters` (`-`).
- E0270: `'x' is not bound in every alternative` or `'x' has type 'i32' in one alternative and 'string' in another`.
- W0005: `it does not compare with the constant 'Direction.NORTH'` (or a module or global constant's name), or `to
  test the type, write 'Hero _'`.
- E0257 paths: steps joined by `, then `, a struct field as `'next' (Node)`, a variant field as `'Hit.target' (Node)`,
  a positional one as `'Heal.0' (Node)`, through `Option`/`Result` as `'next' (Option<Node>)`.
- E0281 paths: steps joined by `, then `, a constant as `'b'`, a default as `the default of 'S.f'`.

Changed codes, each in the step that changes it, with the scripts that pin it:

| Code         | Change                                                                                       | Step  |
|--------------|----------------------------------------------------------------------------------------------|-------|
| E0234        | template `function '%s' needs %d parameter slots, the limit is 255`, counted after scalarisation | 2  |
| E0216        | template `cannot assign to '%s' because %s`; existing callers pass `it is ...` (their messages unchanged); fields: `'p' is a 'let' variable`, `'p' is a parameter`, `it is not a variable` | 3 |
| E0226        | template `the %s '%s' is not a constant expression`: `initialiser of constant` (unchanged messages) or `default of field` | 3 |
| E0209        | also a method needing more than 65,535 local slots                                           | 4     |
| E0205, E0208 | the type of no value is displayed `()` instead of `unit`                                     | 8     |
| E0237        | no longer for `Option`, `Result`, `Some`, `None`, `Ok`, `Err` (step 8), `vec2`, `vec3`, `vec4`, `quat` (step 23) | 8, 23 |
| E0211        | template `'%s' %s have different types: '%s' and '%s'` (`if` with `branches`, `match` with `arms`) | 11 |
| E0256        | template `'%s' holds no value here, so it cannot bind '%s'; write '%s(_)' or '%s()'`, every `()` position | 12 |
| E0240        | also fields of read-only struct global variables                                             | 33    |
| E0246, E0247, E0248, E0249, E0206, E0262, E0279 | change meaning across steps: see "Interim rules" below          |       |

Reused without change: E0204, E0207 (`'m' is a function and must be called`), E0210 (M3's wording, the pattern's type
first), E0214, E0215, E0225, E0229, E0230, E0231 (`'Point' is a struct, not a value`, `'Outcome' is an enum, not a
value`, `'Money.dollars' is a method, not a value`), E0232, E0239, E0241, E0244, E0251 (`'Point' cannot be
constructed: it is a struct; write 'Point { ... }'`), E0253.

## Interim rules

Rules whose meaning changes from step to step. Each step's text follows this table; the files named assert the rule
in force, and the step that changes the rule changes them.

**M3's `if let` forms**, defined by meaning, not syntax: (a) a name or `_` over a scrutinee whose type is neither a
`Result` nor an `Option` (bound as `NonNullMatch`); (b) `Ok(p)` or `Err(p)`, `p` a name or `_`, over a mapped Java call
(bound as `ResultMatch`). A name or `_` over a mapped call is neither: M3 reports E0210 for it. `Ok(p)`/`Err(p)` over a
`Result` that is not a mapped call is not form (b).

| Rule  | Steps  | Rule in force                                                                              | Files that assert it |
|-------|--------|--------------------------------------------------------------------------------------------|----------------------|
| E0246 | 1–9    | M3: `PatternParser` reports every pattern but a name, `_` and `Ok`/`Err` of a name or `_`; from step 8, the binder also reports any `if let` over a `Result` that is not a mapped call, or over an `Option` | `java/iflet/unsupportedPatterns`, `ParserTest` (unsupported patterns), `results/ifLetOnScriptResult` (step 8) |
| E0246 | 10     | the parser accepts every pattern; the binder reports E0246 on every `match` arm pattern and on every `if let` pattern that is not an M3 form, nor one of M3's E0210 cases (a name or `_` over a mapped call; `Ok(p)` or `Err(p)` over a scrutinee whose type is not `Result`), which keep E0210; the `match` scrutinee is bound with `bindScrutinee`, so a mapped call there is not E0248 | `java/iflet/unsupportedPatterns`, `match/matchNotYetBound`, `CheckerTest` (the moved `ParserTest` cases), `results/ifLetOnScriptResult`; unchanged E0210: `java/iflet/variantPatternWithoutResult`, `java/results/mappingOfOneOverloadNotResult`, `java/results/bindingPatternOnResult` |
| E0246 | 11     | non-structural patterns bind in `match`; structural patterns (struct, variant, `Some`, `None`, `Ok`, `Err`) in `match`, every arm of a `match` whose scrutinee is a mapped Java call (as in step 10), and every pattern that is not an M3 form in `if let` (M3's E0210 cases as in step 10), are E0246 | `patterns/structuralPatternNotYet`, `java/iflet/unsupportedPatterns`, `results/ifLetOnScriptResult`; `java/results/matchOnMappedCall` (unchanged); unchanged E0210: `java/iflet/variantPatternWithoutResult`, `java/results/mappingOfOneOverloadNotResult`, `java/results/bindingPatternOnResult` |
| E0246 | 12–19  | only a `match` whose scrutinee is a mapped Java call, and an `if let` over a mapped call whose pattern is neither form (b) nor a name or `_` (that one keeps M3's E0210 until step 13) | `java/results/matchOnMappedCall`, `java/results/ifLetPatternOnMappedCall` |
| E0246 | 20–    | retired                                                                                     | "Retired codes" |
| E0247 | 1–12   | M3's rule and message, for form (a) only; other patterns get no refutability check; a name or `_` over a mapped call keeps M3's E0210 | `java/iflet/notNullable`, `java/results/bindingPatternOnResult` (E0210) |
| E0247 | 13–    | the general rule and the template `'if let' needs a pattern that can fail; this one matches every value of type '%s'` for every `if let` (`NonNullMatch`, `ResultMatch` and `PatternMatch`), a name or `_` over a mapped call included | `java/iflet/notNullable`, `java/results/bindingPatternOnResult`, `iflet/irrefutableIfLet` |
| E0248 | 1–7    | M3: any value of type `Result` outside an `if let` scrutinee                                 | `java/results/resultNotMatched`, `constructorResultNotMatched`, `resultNotMatchedNamesEveryException` |
| E0248 | 8–19   | only mapped Java calls outside an `if let` scrutinee and, from step 10, a `match` scrutinee (bound with `bindScrutinee`, which E0246 then reports until step 20); checked with `MappedCalls.isMappedCall` before `memberOf`; script `Result` values are values | the same files; `results/resultPassedOn` (step 9) runs |
| E0248 | 20     | as above; a `match` over a mapped call now compiles                                     | the same files; `java/results/matchOnMappedCall` runs |
| E0248 | 21–    | discarded calls only, template `the result of '%s' is discarded; it can fail with %s`                                                           | the 13.3 files, `results/discarded*` |
| E0249 | 1–18   | M3: an `if let` over a mapped call where the operand stack may not be empty; `match` is a `ControlExpression`, so its arms and guards are such positions when the `match` is | `java/results/nestedResultIfLet`, `match/ifLetInMatchArmOperand` (step 11) |
| E0249 | 19–    | retired                                                                                     | "Retired codes"; those files run |
| E0206 | 1–20   | M3: an expression statement must be a call, `new`, block or `if`; a `match` statement's arms may have any value | the existing E0206 files |
| E0206 | 21–    | extended to discarded trailing expressions, arm and branch values of statements, constructions | `results/nonCallArmValue`, `constructionAsStatement`, `variantAsStatement`, `structAsStatement` |
| E0262 | 8      | always for `None`, `Ok` and `Err` (no expected types yet)                                    | `options/noneWithoutType`, `results/okWithoutType`, `names/laterVariant`, `java/results/okErrAreNotExpressions` |
| E0262 | 9–     | only without an expected type                                                                | the same files                       |
| E0279 | 8–30   | every snippet value of a compound type                                                        | `snippets/optionSnippetValue`        |
| E0279 | 31–    | structs with a primary record pass and return the record                                      | `snippets/optionSnippetValue`, `snippets/vectorWithoutRecordSnippet`, `snippets/recordSnippet` (runs) |
| Records to Java | 26     | members whose signature has a struct record are left out of the class model | `JavaClassModelTest` |
| Records to Java | 27     | results and field reads cross; members with a record parameter are left out of overload sets (E0230 when no other candidate), writes to Java fields of record types are E0216 | `java/records/recordToJavaNotYet` |
| Records to Java | 28–    | arguments and field writes cross | `java/records/passRecord`, `recordFieldWrite` (`recordToJavaNotYet` deleted) |

## Trap kinds

No new `TrapKind` (design 10.3). A `match` has no failing path (step 16: complete sets have no default). Record
crossings (steps 27–29) add sources to two existing kinds: `JAVA_EXCEPTION` (a record's constructor or accessor
throws) and `JAVA_RETURNED_NULL` (a `null` record, or a `null` non-null component, in a non-null position); step 27
updates their Javadoc and adds the `java returned null` record tests, step 28 the constructor's `java exception` test.
Every trap kind keeps its script test (`ScriptSuiteCoverageTest`).

## Where the plan refines the design

Each refinement is decided in the step named; steps 37 and 38 carry them into the chapters.

1. **Interim states** (steps 2, 3, 8–15): front-end steps bind constructs the back end lowers later; the rules of
   "Interim rules" apply. Warning files and valid programs of front-end steps carry an auxiliary error until the step
   that compiles them (16, 17 or 18).
2. **Cells per scalar** (step 5): each scalar's cell is its own type's cell through the existing `Cells.newCell`:
   `I32Cell` for `i32` fields, tags and `int` pool slots, `BoolCell` for `bool` fields, `F32Cell`, `StringCell` for a
   non-null `string` field, `ReferenceCell` for every other reference slot (design 7.6 names `I32Cell` for every
   `int` scalar).
3. **Exported functions with compound types** are rejected by `vm.call` and `vm.function` from step 4 on (by layout,
   so sum types and `Option`/`Result` too); step 30 gives those with primary records a bridge.
4. **E0279 starts in step 8**, the first step where a snippet can produce a compound value (`Some(1)`; snippets cannot
   call exported functions nor name module types); step 31 lets structs with a primary record through.
5. **Decision trees are built by the checker** (step 15), so that usefulness and trees charge one budget object and
   every E0276 comes from one phase.
6. **Spilling before materialisation** (steps 19, 20): spilling first works on M3's `if let` over mapped calls and on
   loops, retiring E0249; materialisation then compiles every pattern over mapped calls, retiring E0246.
7. **Alternatives that cover everything** (step 13): for usefulness only, an alternative that binds no name and either
   has an irrefutable branch or lists the complete constructor set of its type with irrefutable sub-patterns is
   analysed as the **true** wildcard (`null | Hero _` on a `Hero?` column included, so no false missing `null`).
   W0004 still checks each top-level alternative on its own (`true | false | true` warns on the third). Without the
   collapse, design 14's "100 fields of `true | false` stay within budget" cannot hold for the exhaustiveness query.
8. **Wordings the design leaves open**: E0257 and E0281 paths, E0216 for fields and `self`, E0231 for types and
   methods, E0251 for `new` on a struct, E0270's detail, E0265 for `-` (the tables above).
9. **Allocation measurement in a child JVM** (step 34), as `WarmUpCoverageTest` runs its probe, with
   `-XX:-DoEscapeAnalysis`: the module `be.imgn.script` does not read `jdk.management`, the test configuration is not
   changed for it, and the measurement must not depend on escape analysis.
10. **Test host**: `Triangle` is declared only on request (step 14); snippet results of record types print as
    `Position(1.0, 2.0, 3.0)` (step 31); the standard engine declares struct records through a `STRUCTS` list separate
    from `DECLARED` (step 26).
11. **`Floats.identical`** is `Float.floatToIntBits` equality (step 18); **`f32.parse`** validates the ASCII grammar and
    then uses `Float.parseFloat`, which is correctly rounded (step 25).
12. **Compound values of `if`, blocks and `match`** (design 7.5 rule 7, added during the plan review): result locals
    assigned at the end of each completing branch (steps 5, 7, 16).
13. **Engine struct types are definitions with a new `Signature.StructSignature`** (step 26), like declared classes;
    `VariableSignature` gains the record class of a struct global (step 32).
14. **Struct global redefinition** (step 32): the new initial value is written through the new definition's
    `set$host` into its new cells before the old entry is retired, so a failing `set$host` leaves the old definition
    in place.

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. "Internal"
packages are under `be.imgn.script.internal`. Sizes count changed lines, tests included.


### Step 1 — Layouts and return registers (about 1,200 lines)

**Goal.** Lay the foundation every later step uses, without any language change: the type model of structs and sum
types, the layout of every type as scalars (design 7.1), and the VM's return registers (7.4) with their linkage entry,
allowlist entries, warm-up and the host entry's clearing of reference registers. Nothing in a script can name these
types yet; `LayoutTest` builds them from Java.

**Design:** 1.7 (the limits, as constants only), 7.1, 7.2 (the naming of scalar paths), 7.4, 10.1, 10.2 (first row),
10.4 (the registers part), 16 (registers as their own linkage entry). **Read:** `docs/design/04-data-layout.md`,
`05-02-generated-code-and-vm-state.md`, `05-04-compiler-runtime-allowlist.md`, `05-06-traps.md`.

**Classes.**

- `internal.semantics`:
  - `FieldSymbol(String name, Type type, SourceSpan span)` (a record; defaults come in step 3).
  - `StructSymbol`: a final class with `name()`, `origin()`, `span()`, and `fields()`, set once by
    `defineFields(List<FieldSymbol>)` (`IllegalStateException` on a second call), so that the type pass of step 2 can
    create every symbol before resolving field types that refer to each other. `field(String)` returns the field or
    `null`.
  - `VariantSymbol(String name, int tag, VariantForm form, List<FieldSymbol> fields, SourceSpan span)` with the enum
    `VariantForm { NAMED, POSITIONAL, UNIT }`; positional fields are named `0`, `1`, ... in `FieldSymbol`.
  - `SumTypeSymbol`: as `StructSymbol`, with `variants()` set once by `defineVariants(List<VariantSymbol>)` and
    `variant(String)`.
  - `TypeOrigin`, a sealed interface: `ModuleOrigin(String moduleName)` and `BuiltInOrigin()`. (Step 26 adds
    `EngineOrigin`.)
  - `Type` gains `StructType(StructSymbol symbol)`, `SumType(SumTypeSymbol symbol)` and `OptionType(Type valueType)`.
    `displayName()`: the symbol's name; `Option<T>` as `Option<` + T's display name + `>`. The existing
    `ResultType(valueType, errorType)` becomes the script's `Result` type too (no new record). Equality is by record
    `equals`; symbols use identity equality (they are classes without `equals`), which is what type identity means
    (design 9).
- New package `internal.layout` (`@NullMarked`):
  - `ScalarKind { INT, FLOAT, REFERENCE }`.
  - `Scalar(String path, ScalarKind kind, ClassDesc jvmClass, Type type)`: `path` is the scalar's name relative to the
    value (`x`, `position$x`, `tag`, `int0`, `ref0`, `position$tag`); pool slots are named `int0`, ..., `float0`, ...
    and `ref0`, ..., the reference slots numbered across all reference pools in layout order; `jvmClass` is `int` for
    an `i32`, a tag and an `int` pool slot, but `boolean` for a `bool` (kind `INT`), so that a `bool` parameter keeps
    M3's `Z` descriptor (amendment 1); `type` is the script type of the scalar (`i32`, `bool`, `f32`, `string`,
    `string?`, a Java class type, or `i32` for a tag and for pool slots of `int` kind, `f32` for `float` pool slots, and
    for a reference pool slot the nullable form of its class's type, since unused slots hold `null`).
  - `VariantLayout(String name, int tag, List<Integer> slots)`: for each scalar of the variant's own fields, in their
    order, the index of its slot in the sum type's layout.
  - `Layout(Type type, List<Scalar> scalars, List<VariantLayout> variants)`: `variants` is empty except for sum types,
    `Option` and `Result`. `scalarCount()`, `kindCount(ScalarKind)`.
  - `Layouts`: one instance per compilation, a cache from `Type` to `Layout`, `layoutOf(Type)`. Scalar types have a
    one-scalar layout with the path `""`; `BuiltinType.UNIT` has none. Computed recursively by 7.1's rules, with slot
    order tag, `int` pool, `float` pool, reference pools in order of first appearance of their JVM class. `Option<T>`
    has variants `Some` (tag 0) and `None` (tag 1); `Result<T, E>` `Ok` (0) and `Err` (1). It assumes a valid type
    (no cycle; step 2 checks).
  - `Limits` constants: `MAX_SCALARS = 127`, `MAX_VARIANTS = 256`, `MAX_NESTING = 32`, `REGISTER_COUNT = 126`.
- `internal.runtime.support.ReturnRegisters`, public final: three private arrays of `REGISTER_COUNT` entries,
  initialised in the constructor; `setInt(int, int)`, `getInt(int)`, `setFloat(int, float)`, `getFloat(int)`,
  `setReference(int, Object)`, `takeReference(int)` (returns the entry and stores `null` in it), and
  `clearReferences()` (`Arrays.fill` with `null`; not a runtime member). `@Nullable Object` for the reference value.
- `internal.compiler.LinkageRequest` gains `record ReturnRegisters()`; `VmRuntime` creates one
  `support.ReturnRegisters` per VM next to `services` and `random`, exposes it as `registers()`, and resolves the
  request to it. `codegen.RuntimeReferences` gains the constant-loading method for it, like the services' one.
- `internal.runtime.CompilerRuntime`: `RuntimeMember` constants for the six accessors (not `clearReferences`), in
  `MEMBERS`; `ReturnRegisters` in the operand classes and loadable classes.
- `internal.runtime.HostEntry.wrap(MethodHandle target, ReturnRegisters registers)` replaces `wrap(target)`: inside,
  the `StackOverflowError` handler as today; outside it, `MethodHandles.catchException(inner, Throwable.class,
  handler)`, where the handler first calls `registers.clearReferences()` (a bound handle, dropped to take the
  `Throwable`, folded in with `foldArguments`) and then rethrows with `MethodHandles.throwException`. No Java code
  catches `Throwable`. Every caller of `wrap` (`HostCalls`, `InstalledSnippet`, `VmSnippets`, `runInitializer`)
  passes its VM's registers; `runInitializer` gains the parameter.
- `internal.runtime.RuntimeWarmUp`: a method `warmUpRegisters()` that creates a `ReturnRegisters` and calls each of
  the six accessors directly (and `clearReferences`), so that `RuntimeWarmUpTest` finds the invokes in this class.
  The warm-up's existing trapping paths (a trap, an unchecked exception, a call-depth overflow through a host entry)
  already run the new `Throwable` handler, so its `LambdaForm`s are spun during the warm-up; `WarmUpCoverageTest` must
  stay green unchanged, and a failure there means a path is missing, not that the test needs changing.

**Switches.** The three new `Type` cases break the switches over `Type` (conventions); in each, a case that cannot
happen yet throws `IllegalStateException("not lowered: " + type)` in codegen and returns the natural answer in
semantics (`Assignability`: equal types only; `HostTypes`: not a host type).

**Tests.**

- `internal.layout.LayoutTest` (new): scalar types; a struct flattening a nested struct (paths `position$x`); the 7.1
  `Outcome` example (slots and `VariantLayout.slots` exactly as the table); two reference classes in one sum type
  (separate pools), two variants sharing a `Hero` slot, a `Hero` and a `string` not sharing; `Option<i32>`,
  `Option<Hero>`, `Result<string, string>` (tag and one `String` slot), `Result<(), string>` (tag and a `String`),
  `Option<()>` (tag only); nesting of a sum type in a struct (`hero$o$tag` paths); determinism (two `Layouts` give
  equal layouts).
- `internal.runtime.ReturnRegistersTest` (new; grows in steps 5, 29 and 30): accessors round-trip; `takeReference`
  clears; `clearReferences` clears all; a host entry clears the references when its target throws a trap, an
  unchecked exception or a `StackOverflowError` (targets built from test method handles).
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `SandboxAuditTest`: the new members are listed and warmed up; a class
  file calling `ReturnRegisters.clearReferences` from generated code is rejected (a new adversarial case).
- `VmRuntimeTest`: the linkage request resolves to the VM's own instance, distinct between two VMs.

**Documents.** `docs/DIAGNOSTICS.md` unchanged (no code). No script test.

### Step 2 — Struct declarations and type syntax (about 1,400 lines)

**Goal.** Parse `struct` declarations (fields and defaults; methods come in step 6) and the full type syntax (type
arguments, `()`, `>`-splitting), and run a **type declaration pass** in the checker that creates struct symbols,
resolves field types and checks names, cycles and limits. A module may declare structs and use their names in types;
no expression can build a struct yet. A struct-typed parameter or local is bound but not compilable until step 4, so
this step's tests are diagnostics, checker tests and modules that declare structs without using them.

**Design:** 1.1 (without methods), 1.7, 7.1 (scalar counts), 9 (types belong to their module). **Read:**
`docs/language/03-lexical-structure.md`, `05-declarations.md` (5.4), `16-grammar-summary.md`;
`docs/design/03-01-pipeline-lexer-and-parser.md`, `03-03-binder-and-checker.md`.

**Classes.**

- `internal.syntax`:
  - `TypeSyntax` becomes a sealed interface: `Named(String name, List<TypeSyntax> arguments, boolean nullable,
    SourceSpan span)` and `Empty(SourceSpan span)` (`()`). Every existing use switches over it; `SyntaxPrinter` prints
    `Option<i32>`, `()` and `T?`.
  - `TokenStream.splitGreater()`: when the current token is `>>`, `>>>`, `>=`, `>>=` or `>>>=`, replaces it by `>`
    and the rest (`>`, `>>`, `=`, `>=`, `>>=`) with adjusted spans, and returns the `>`. The type parser calls it to
    close a type argument list, so `Option<Option<i32>>` and `let x: Option<i32>= None;` parse (the second is
    syntax only; its binding needs step 9).
  - `StructDeclaration(String name, SourceSpan nameSpan, List<FieldDeclaration> fields, boolean broken, SourceSpan
    span)` (`broken` after a syntax error in its body, amendment 2) and
    `FieldDeclaration(String name, SourceSpan nameSpan, TypeSyntax type, @Nullable Expression defaultValue)`; a new
    `TopLevelItem` case. Fields are separated by `,` with an optional trailing comma.
  - `Parser`: `struct` at the top level parses a declaration; `struct` anywhere else (a block, a function body, a
    snippet) is E0110 on the keyword, and the declaration is skipped with `skipBracedDeclaration` as E0106 does for
    functions (`parseMisplacedDeclaration`). `export struct` stays E0108. A struct without fields is E0114 on its name.
- `internal.semantics`:
  - `TypeDeclarationBinder` (new), run by `Checker` as its first pass, before functions are declared: creates a
    `StructSymbol` per declaration (E0214 for a duplicate top-level name, E0215 for a predeclared one, E0214 for a
    duplicate field), registers it in the module scope's namespace of top-level names (shared with functions,
    variables and constants), resolves every field type (step 2 types: scalars, `string?`, declared Java classes and
    their nullable forms, other structs of the module; E0229 for an unknown name, E0253 for `S?` of a struct), then
    checks cycles, limits and nesting in declaration order.
  - `TypeContainment` (new, amendment 2): the cycle walk and the limit measures, without recursion and without
    `Layouts`; an erroneous struct resolves to the error type afterwards.
  - `TypeResolver` (new, extracted from where type syntax is resolved today): resolves a `TypeSyntax` for fields,
    parameters, returns, `let` types and module variables. `Named` with arguments on any type is E0277 (`'Point' takes
    no type arguments, found 1`; `Option` and `Result` stay E0237 until step 8); `Empty` anywhere is E0280 (step 8
    allows it as a type argument). A module type hides an engine definition of the same name.
  - A local or parameter named like a type of the module is E0214 (`'Point' is already defined in this scope`).
  - E0234 counts parameter slots with `Layouts` (a struct parameter counts its scalars) and uses the new template.
- `internal.diagnostics.DiagnosticCode`: E0110, E0114, E0257, E0258, E0259, E0277, E0280; E0234's template.

**Behaviours.**

- **Cycles (E0257).** A depth-first walk over field types from each struct in declaration order; on reaching a struct
  on the current path, E0257 is reported on the name of the struct that comes first in the source among those of the
  cycle, once per cycle (a set of reported cycles, keyed by their member set). The path lists each step from that
  struct back to itself, joined by `, then `: a struct field as `'next' (Node)`. Step 7 adds `'Variant.field' (Type)`
  and `'Variant' (Type)` for positional fields (`'Heal.0'`); step 8 adds `Option`/`Result` arguments
  (`'next' (Option<Node>)`). Every struct of a reported cycle is marked erroneous: no layout, no further diagnostics.
- **Limits (E0258, E0259).** For each acyclic type in declaration order: nesting depth (a scalar is 0, a struct 1 +
  the deepest field) above 32 is E0259 with the depth; otherwise more than 127 scalars is E0258 (`'Wide' has too many
  values: 128, the limit is 127`). Depth is checked first so that `Layouts` never recurses past 32.
- **Names.** `struct Point` and `fn Point()` in one module: E0214 on the function, which is declared after the types
  (amendment 2). A struct named `print` or `vec2`:
  E0215.
- **Interim.** Using a struct type as a value is E0231 (`'Point' is a struct, not a value`). A field default is parsed
  and bound in step 3; in this step defaults are parsed only.

**Diagnostics:** E0110, E0114 (`field` form), E0257, E0258 (`values` form), E0259, E0277, E0280; E0234 changed.

**Tests.**

- `ParserTest`: struct declarations, trailing commas, nested type arguments with each split token, `()`, E0110 in a
  block, in a function and in a snippet, E0114.
- `CheckerTest`: field types resolved; type names in scope before their declaration; a module type hiding a declared
  class.
- Scripts `structs/`: `declaredAndUnused.script` (a module declaring two structs, the first with a field of the second,
  declared after it, then printing `ok`: runs), `emptyStruct` (E0114), `structInBlock` (E0110), `structInFunction`
  (E0110), `selfContaining` (E0257 with a one-step path), `cycleThroughTwoStructs` (E0257 once, on the first, two
  steps), `tooManyValues` (E0258: 128 `i32` fields), `exactlyLimitValues` (127 fields: declared and unused, runs),
  `nestedTooDeeply` (E0259: 33 one-field structs), `duplicateTypeName` (E0214), `structNamedLikeFunction` (E0214),
  `structNamedLikeBuiltin` (E0215), `duplicateField` (E0214), `unknownFieldType` (E0229), `nullableStruct` (E0253),
  `typeArgumentOnStruct` (E0277), `localNamedLikeType` (E0214), `structAsValue` (E0231). `syntax/`: `unitTypeMisplaced`
  (E0280 on `let x: ()`), `unitReturnType` (E0280 on `-> ()`), `greaterSplitInType` (`let x: Option<Option<i32>>= 1;`
  reports one E0237, on the outer `Option`, proving the split: a name reported as E0237 has its type arguments parsed
  but not resolved). `snippets/structInSnippet` (E0110).
- `functions/tooManyParameters.script` (13.3): the new E0234 message. New `functions/tooManyParameterSlots.script`:
  `struct Pair { a: i32, b: i32 }` and `fn wide` with 128 `Pair` parameters: `function 'wide' needs 256 parameter
  slots, the limit is 255`.

**Documents.** `docs/DIAGNOSTICS.md`: the seven new entries, E0234's message.

### Step 3 — Struct expressions (front end, about 1,300 lines)

**Goal.** Bind everything a script does with struct values: constructions, field reads, field places and their
assignment, equality, defaults, and struct-typed locals, parameters, returns and module variables. The back end comes
in steps 4 and 5, so this step tests diagnostics and the bound tree only.

**Design:** 1.2, 1.3, 1.4, 1.6, 1.8 (defaults that are scalar constants; struct constants are step 6), 11 (E0216,
E0226 changes). **Read:** `docs/language/05-declarations.md` (5.2, 5.4), `06-expressions.md` (6.3),
`07-statements.md`; `docs/design/03-03-binder-and-checker.md`.

**Classes.**

- `internal.syntax`: `ConstructionExpression(Expression path, List<FieldInitializer> initializers, SourceSpan span)`
  and `FieldInitializer(String name, SourceSpan nameSpan, @Nullable Expression value)` (shorthand when `null`).
  `ExpressionParser` parses `path {` as a construction in every expression except when `tokens.inCondition()` is
  true (the head-expression restriction already used by `parseCondition`), where `{` keeps opening the body.
  `(Point { x, y })` in a head expression parses through the parentheses, which reset the flag. Only a path (a
  name, or names separated by `.`) starts a construction; a construction is a postfix level of nesting, and after an
  error inside it the parser skips to its `}` (amendment 3).
- `internal.semantics`:
  - `FieldSymbol` becomes a final class (compared by identity) and gains `hasDefault()`, `defaultBound()` and
    `@Nullable BoundExpression.Literal defaultValue()` (folded scalar constant or `null` literal), resolved after all
    types, by `TypeDeclarationBinder.bindDefaults`, with `ConstantBinder`'s folding (amendment 3).
  - `BoundExpression` gains the sealed group `Compound` with `StructConstruction(StructType type,
    List<BoundFieldValue> values, SourceSpan span)` (`BoundFieldValue(FieldSymbol field, BoundExpression value)`, in
    written order, the omitted fields' defaults appended in declaration order), `FieldRead(BoundExpression target,
    FieldSymbol field, SourceSpan span)` and `CompoundEquality(BoundExpression left, BoundExpression right, boolean
    negated, SourceSpan span)`.
  - `BoundStatement` gains `FieldStore(FieldPlace place, BoundExpression value, SourceSpan span)` with
    `FieldPlace(PlaceRoot root, List<FieldSymbol> path)` and the sealed `FieldPlace.PlaceRoot`:
    `LocalRoot(LocalVariable)`, `ModuleVariableRoot(ModuleVariableSymbol)` (step 33 adds `GlobalVariableRoot`). A
    compound assignment `p.x += 1` is a `FieldStore` of `p.x + 1`, as M1 lowers compound assignments to locals.
  - `StructBinder` (new, used by `ExpressionBinder` and `MemberResolver`): constructions (E0260 for the first missing
    field without default in declaration order, on the path, and not after an unknown field; E0261 for a field given
    twice, E0230 for an unknown field, E0210 for a wrong value type; a path that names a type but not a struct is
    E0251, an unknown one E0229: amendment 3), field reads at any depth (E0230 for an unknown field), `==`/`!=` on
    two values of one struct type (every field type has `==`, since opaque types are never field types: design 1.3),
    E0202 for any other operator on structs (step 22 adds user operators).
    Calling a field, `p.x()`, is E0208; `MemberResolver.resolveFieldTarget` returns a sealed `FieldTarget` (a Java
    field or a struct field with its bound receiver).
  - `AssignmentBinder`: a field is a place when its root is a `var` local or a module `var`. Otherwise E0216 names
    the whole place and the root: `cannot assign to 'p.x' because 'p' is a 'let' variable` (a `let` local or module
    `let`), `... because 'p' is a parameter`; a field of any other value gives `... because it is not a variable`
    (no path reaches one in this step; a call result or a construction is not a path, so the parser reports E0107:
    amendment 3). (`self` is a parameter: step 6.) E0216's template becomes `cannot assign to '%s' because %s`;
    existing callers pass `it is ` + their description (`BindingContext.reportNotAssignable`), so their messages do
    not change.
  - E0226's template becomes `the %s '%s' is not a constant expression`; constants pass `initialiser of constant` and
    the constant's name, field defaults pass `default of field` and `Point.x`.
  - Defaults: a constant expression of M3 (scalars and strings) or `null` for a nullable field; a default that refers
    to a constant uses it as `ConstantBinder` does. Defaults are bound by a pass that `Checker` runs right after
    `bindTopLevelConstants`, so every top-level constant is already declared and folded (step 6 replaces this order
    with on-demand folding), inside the constant-folding window, so that naming a module variable is E0226 and a
    constant declared later is no E0225. A default of a struct type must wait for step 6: in this step it is E0226;
    such defaults are bound after all others (amendment 3). A `FieldStore` into a module variable is a use of it for
    `InitialisationOrder` (`CallGraph`).
  - `new Point(...)` on a struct of the module is E0251 (`'Point' cannot be constructed: it is a struct; write 'Point {
    ... }'`), the existing code and template.
  - `ExpressionCompletion`, `BoundTreeWalker`, `Operands`, `MappedCalls` handle the new nodes.
  - Struct types are not printable (E0205) and not convertible (E0232) until step 6 adds `toString`.
- `internal.lowering.Lowerer` and the emitter: the new nodes throw `IllegalStateException("not lowered")`.

**Diagnostics:** E0260, E0261; E0216, E0226 changed.

**Tests.**

- `ParserTest`: constructions, shorthand, trailing comma, the head restriction (`if p == Point { x } {` parses `Point`
  as a name and the block as the body; with parentheses, a construction).
- `CheckerTest`: bound shapes of constructions (written order kept, defaults appended), nested field reads,
  `FieldStore` paths, equality.
- Scripts `structs/`: `missingField` (E0260), `fieldGivenTwice` (E0261), `unknownFieldInConstruction` (E0230),
  `unknownFieldRead` (E0230), `wrongFieldType` (E0210), `assignFieldOfLet` (E0216), `assignFieldOfParameter` (E0216),
  `assignFieldOfCallResult` (E0107, amendment 3), `addStructs` (E0202), `defaultNotConstant` (E0226),
  `nullDefaultOnNonNullable` (E0210), `printStruct` (E0205), `structToString` (E0232), `newOnStruct` (E0251); also
  `defaultUsesLaterConstant` (runs), `defaultNamesModuleVariable` (E0226), `constructJavaClass` (E0251),
  `callField` (E0208), `fieldOfLetInLoop` (E0216).

**Documents.** `docs/DIAGNOSTICS.md`: E0260, E0261, and the changed messages of E0216 and E0226 with an example each.

### Step 4 — Struct values in locals and parameters (about 1,500 lines)

**Goal.** Compile struct values held in locals and passed as parameters: the scalar expansion in the lowering (design
7.5 rules 1–5), scalarised descriptors, `LocalVariableTable` and `MethodParameters` names. Struct-returning functions
and struct module variables are step 5; until then the lowering throws `IllegalStateException` for them, and no test
compiles one.

**Design:** 1.2–1.4, 7.1–7.3, 7.5 (rules 1–5; rules 6 and 7 are step 5, rule 8, spilling, is step 19), 7.11 (scalar
weighting), 8.3 (exported functions with struct types are not callable from the host). **Read:**
`docs/design/03-04-lowering.md`, `03-05-emitter.md`, `04-data-layout.md`.

**Classes.**

- `internal.lowering`:
  - `ScalarExpansion` (new), used by `Lowerer`: maps each compound `LocalVariable` to one scalar `LocalVariable` per
    scalar of its layout, named `name$path` (`p$x`, `hero$position$x`), with the original's `LocalKind` and span (so
    hidden locals stay hidden). It rewrites a compound expression into a list of scalar expressions, one per scalar in
    layout order: a local read into the scalar locals' reads; a construction into its initialisers (rule 3: when the
    written order differs from the layout order, each initialiser that is not pure is first stored into a hidden
    local, in written order, by a value block); a field read into the slice of the target's scalars (when a scalar of
    the target outside the slice has an effect, every scalar that is not pure is first stored into hidden locals,
    rule 1; amendment 4).
  - Equality (rule 5): the pairwise comparisons, combined with the new `BoundBinaryOperator.BOOL_EAGER_AND` (emitted
    as `iand`, never produced by the binder), negated for `!=`; `f32` fields with `F32_EQUAL`, `string` with
    `STRING_EQUAL` or `NULLABLE_STRING_EQUAL`, references with `REFERENCE_EQUAL`.
  - Whole-value assignment (rule 4): the lowered-only statement `ScalarAssignment(List<ScalarPlace> targets,
    List<BoundExpression> sources, SourceSpan span)`, with `ScalarPlace` a sealed interface of `LocalPlace(
    LocalVariable)` (and `CellPlace` in step 5). A `let` or `var` declaration becomes one `VariableDeclaration` per
    scalar, since no initialiser can read the locals it declares (amendment 4).
  - Field stores: a `FieldStore` on a local root becomes a scalar `Store` per scalar of the field's slice, through a
    `ScalarAssignment` when the field is itself a struct.
  - Arguments of a call with struct parameters: each struct argument is expanded to its scalars after rule 1, and the
    call keeps its `Call` node with the flattened argument list.
  - Purity (7.5) is a method `Purity.isPure(BoundExpression)` in this package: a literal, a folded constant, a read of
    a `LET`, `PARAMETER` or `HIDDEN` local, and the linkage constants of the emitter.
- `internal.codegen`:
  - `MethodDescriptors` (new): the scalarised `MethodTypeDesc` of a `FunctionSymbol` (parameters' scalars in order);
    replaces `JvmTypes.methodTypeOf(FunctionSymbol)` at every use. In this step a function's return type is a scalar,
    `void`, or a struct (rejected with `IllegalStateException` until step 5).
  - `LocalSlots`: a scalar local takes its own slot as today; the expansion has already made each scalar a local.
  - `FunctionEmitter`: `MethodParameters` names each slot with the scalar locals' names; the `LocalVariableTable` has
    one entry per non-hidden scalar local (already the case once locals are scalar).
  - `ModuleSizeCheck`: weighs a `ScalarAssignment` by its sources; method locals above 65,535 slots are E0209
    (`module is too large to compile: function 'f' needs more than 65535 local slots`).
- `internal.runtime.HostCalls` / `VmRuntime`: an exported function whose parameter or result types include a
  **compound type** (a struct, sum type, `Option` or `Result`: any type `Layouts` treats as compound, so steps 7 and 8
  need no further change) gets no host call site; `vm.function` and `vm.call` throw
  `IllegalArgumentException("function 'f' cannot be called from the host: its type 'Point' has no record")`, naming
  the first such type in parameter order, then the result; step 30 adds bridges. `ExportedFunction` keeps the script
  types, so the check reads them.

**Tests.**

- `internal.lowering.LowererTest`: expansion of a construction in and out of layout order (hidden locals only when
  needed), a nested field read of a temporary, equality, a whole-value assignment `p = Point { x: p.y, y: p.x }`.
- `internal.codegen.LocalVariableTableTest` (new): LVT entries `position$x`... with descriptors and scopes, no entry
  for hidden locals, `MethodParameters` names.
- `CompilerLimitsTest`: a function with struct locals beyond 65,535 slots is E0209.
- `be.imgn.script.HostCallsTest`: `vm.function` and `vm.call` of a function taking a struct throw
  `IllegalArgumentException` with the message above (steps 7 and 8 add a sum type and an `Option` case).
- Scripts `structs/`: `constructAndRead` (fields printed), `constructionOrder` (initialisers with side effects print in
  written order, out of layout order), `shorthandConstruction`, `defaultsApplied`, `nullDefault` (a `Hero?` field),
  `nestedFieldRead`, `fieldAssignment` (`var`, compound assignment, nested `hero.position.x += 1.0`),
  `copyOnAssignment` (changing a copy leaves the original), `copyOnArgument`, `swapFields` (`p = Point { x: p.y, y:
  p.x }`), `equalityIeee` (a NaN field: `p == p` is `false`), `equalityStrings` (content), `equalityReferences`
  (identity), `inequality`, `javaObjectInLetStruct` (`spawn.target.hp = 1` on a `let`), `structInLoop` (a struct `var`
  updated in a `while` loop).
- `functions/structParameters.script`: a function taking two structs and an `f32`.

**Documents.** `docs/DIAGNOSTICS.md`: E0209's new case. Suite README: `structs/` named in its "Layout" section, which
has no directory table (amendment 4).

### Step 5 — Struct returns and struct module variables (about 1,500 lines)

**Goal.** Return structs through the return registers (design 7.4, lowering rule 6), store structs in module variables
as one cell per scalar (7.6), give `if` and block values of compound types their result locals (7.5 rule 7),
and record the layouts in the compilation result. Add the register-discipline check to the suite runner and the
bytecode part of `NoAllocationTest`.

**Design:** 7.4, 7.5 (rules 6 and 7), 7.6, 7.1 (recorded layouts), 7.11, 10.4. **Read:**
`docs/design/04-data-layout.md`, `05-02-generated-code-and-vm-state.md`.

**Classes.**

- `internal.lowering`:
  - Lowered-only nodes: the expression `RegisterRead(ScalarKind kind, int index, Type type, SourceSpan span)` (a
    reference read is emitted as `takeReference` and a `checkcast` to the type's class) and the statement
    `RegisterWrite(ScalarKind kind, int index, BoundExpression value, SourceSpan span)` (amendment 5), in a new
    sealed group `BoundExpression.Lowered` / `BoundStatement.Lowered` (with `ScalarAssignment`, which moves there).
  - Rule 6: `return e` of a compound type becomes `let $0..$n-1` = the scalars of `e` (hidden locals, only for the
    scalars that are neither literals nor local reads, and only when `e` has more than one scalar: amendment 5), the
    register writes of `$1..$n-1` (register `k` of a kind is the `k`-th scalar of that kind after the first
    scalar), then `return $0`. Every path writes every register.
  - A call of a compound-returning function becomes a value block `{ let $0 = call(...); let $1 = RegisterRead(...);
    ... }` whose scalars are `$0..$n-1`: **every** register of the result is read, whether or not the value is used (a
    call as an expression statement reads them too, so reference entries are cleared).
  - Compound module variables: one scalar `ModuleVariableSymbol` per scalar of the layout, named `name$path`
    (`player$position$x`), mutable as the variable; `ScalarPlace` gains `CellPlace(ModuleVariableSymbol)`. Reads are
    cell reads, stores cell stores, whole-value assignments `ScalarAssignment`s (cell, value pairs pushed in order,
    then stored in reverse). The initialiser method `$init$name` of a compound variable returns its value like a
    compound-returning function (a synthetic function the lowering appends to the module's functions), and the module
    initialiser stores its scalars into the cells (amendment 5).
  - Compound values of `if` and blocks (design 7.5 rule 7, added by the plan review): a block or `if` used as a value of
    a compound type (struct, sum type, `Option`, `Result`) declares its **result locals** (hidden scalar locals, one per
    scalar, initialised to `0`, `0.0f` or `null`), ends each branch that completes normally with a `ScalarAssignment` of
    its value into them (none for a branch whose `BoundBlock.completesNormally()` is false, such as M1's placeholder `{
    return q; q }`), becomes a statement, and is replaced by the value block `{ let $r… = neutral; if c { …; $r = a }
    else { …; $r = b }; $r }`. A block's trailing compound expression is assigned the same way when the block holds
    statements; otherwise it is expanded directly. `MatchLowering` (step 16) applies the same rule to `match`. Spilling
    (step 19) treats these value blocks like any other: each assignment stays in its branch's evaluation point. With
    rule 6, `return if c { a } else { b }` stores the result locals, then writes the registers from them. When no branch
    completes normally (`let p = if c { return a; a } else { return b; b }`), the node gets no result locals and is
    lowered to its statement form (`Completion.asStatement`), as M1 does for a value that cannot complete, so no dead
    read of the result locals follows it (the `Completion` invariant).
- `internal.codegen`: `MethodDescriptors` returns the first scalar's type; `ExpressionEmitter`/`StatementEmitter` emit
  `RegisterRead`/`RegisterWrite` with `RuntimeReferences`' registers constant (`ldc`), the index as a constant, and
  the accessor call. `ModuleSizeCheck` adds 16 bytes per
  register transfer, the registers' constant-pool entry once per unit, and one cell entry per scalar of a module
  variable.
- `internal.vm.Cells.newCell(Type)` already maps a scalar type to its cell (`I32Cell` for `i32`, `BoolCell` for
  `bool`, `F32Cell`, `StringCell` for non-null `string`, `ReferenceCell` otherwise): the scalar variables use it
  unchanged (refinement 2).
- `internal.layout.LayoutDescription(String typeName, List<FieldDescription> fields, List<VariantDescription>
  variants)`, `FieldDescription(String name, List<Integer> slots)`, `VariantDescription(String name, int tag,
  List<FieldDescription> fields)`; `CompilationResult.layouts()` lists one per struct and sum type of the module, in
  declaration order, and the module variables' recorded entries name each scalar cell.
- `internal.runtime.RuntimeWarmUp`: the module text gains a function returning a struct of an `i32`, an `f32`, a
  `string` and a `bool` field (all three register kinds), called and its result printed, and a struct module
  variable updated field by field; `ClassInitialisationProbe` calls both deep in its recursion.

**Tests.**

- `testsuite.RegisterDiscipline` (new test helper), called by `StandardTestHost` for every generated class after
  verification. A callee is **compound-returning** when it is a method of the same class whose body calls a register
  write accessor, or one of the support methods that write registers (`VectorMath`, `Numbers`, listed in the helper
  as their steps add them). In every method: (a) each `invokestatic` of a compound-returning callee is followed by the
  store of its result and then by the reads of **all** its registers, with only local loads and stores, constants
  (`iconst`, `bipush`, `sipush`, `ldc`), `checkcast` and read accessors in between; (b) every read accessor is reached
  only that way; (c) in a method that writes registers, only local loads, constants and write accessors lie between
  the first write and the following return. The number of reads a callee needs is its number of distinct register
  writes. A violation fails the script test naming the method. `RegisterDisciplineTest` (new) feeds it class files
  with each violation (an `invokestatic` between a call and a read, a missing read, a call between a write and the
  return).
- `internal.codegen.NoAllocationTest` (new; extended in steps 7, 8, 16, 20, 23 and 24): compiles a module of struct code
  (locals, parameters, returns, module variables, equality) and checks that no generated method contains `new`,
  `newarray`, `anewarray`, `multianewarray` or a call of a `valueOf` method of a wrapper class.
- `ReturnRegistersTest`: a struct-returning function whose return expression calls a host function that calls back
  into the VM (an exported `i32` function that itself calls a struct-returning function) returns the right value;
  after a call of a function returning a struct with a field of a declared class (`ProbeGadget`, amendment 5), used
  and discarded, the reference registers are `null`; after a `call depth exceeded` trap in a recursion of
  struct-returning functions with reference fields, the reference registers are `null`.
- `LayoutTest`: the recorded `LayoutDescription`s.
- `LowererTest`: the result locals of a compound `if` (one assignment per completing branch, none in a placeholder
  branch `{ return q; q }`); an `if` none of whose branches completes, lowered to its statement form; the register
  writes of rule 6.
- `LoweringInvariantTest`: the second case above, as a new source of its parameter list.
- `ScriptStacksTest`: frames of a trap inside a struct-returning function, from a module a VM runs.
- Scripts `structs/`: `returnStruct`, `returnStructAllKinds` (an `i32`, `f32`, `bool`, `string`, `string?` and `Hero`
  field), `returnDiscarded` (a call as a statement), `returnedFieldRead` (`make().x`), `nestedReturnCalls`
  (`combine(make(1), make(2))`, design 13.2), `recursiveReturn` (a recursive struct-returning function),
  `moduleVariable` (read, field writes, whole assignment), `moduleVariableInitialiser` (a struct-returning call as the
  initialiser), `moduleVariableUsedBeforeInit` (E0239 through a call, unchanged rule), `oneFieldStruct` (no registers),
  `ifValue` (`let p = if c { Point { x: 1, y: 2 } } else { q };`), `ifValueWithReturn` (`else { return q; q }`, M1's
  placeholder, with W0002 on `q`: no assignment in that branch, the other branch's value used), `blockValue` (`let p = {
  let a = 1; Point { x: a, y: a } };`), `elseIfValue` (three branches), `returnIfValue` (`return if c { a } else { b
  };`), `ifValueOfCall` (branches calling struct-returning functions).

**Documents.** Suite README: `RegisterDiscipline` in the "Rules" section.

### Step 6 — Methods, `toString` and struct constants (about 1,500 lines)

**Goal.** Methods and `toString` on structs (design 1.5), constant structs and struct defaults with on-demand folding
and cycle detection (1.8, E0281).

**Design:** 1.5, 1.8, 7.10, 11. **Read:** `docs/language/05-declarations.md` (5.2, 5.4), `06-expressions.md` (6.9,
6.10); `docs/design/03-03-binder-and-checker.md`, `05-06-traps.md` (stack traces).

**Classes.**

- `internal.syntax`: a struct body parses methods after its fields (`StructDeclaration.methods`, a list of
  `FunctionDeclaration`). A parameter list accepts the keyword `self` as a parameter without a type:
  `FunctionDeclaration.Parameter` gets a `@Nullable TypeSyntax type`, null only for `self`, and `isSelf()`.
- `internal.semantics`:
  - `TypeSymbol`, a sealed interface permitting `StructSymbol` and `SumTypeSymbol`, with `name()`, `origin()`,
    `methods()` and `method(String)`. `FunctionSymbol` gains `@Nullable TypeSymbol owner`.
  - `TypeDeclarationBinder` declares methods after field types: a `fn` in a type body whose first parameter is not
    `self` is E0112 on its name (only E0113 when a later parameter is `self`: amendment 6); `self` as a later
    parameter, or as a parameter of a top-level function, is E0113 on `self`. A method's `self` is a `PARAMETER` local of the owner's type. A method named like a field, or two methods
    with one name, is E0214. `toString` with another signature than `(self) -> string` is E0268 on its name.
  - `MemberResolver`: `value.m(...)` on a struct value finds the method (E0230 for an unknown member);
    `value.m` without a call is E0207 (`'m' is a function and must be called`); `Type.m` is E0231 (`'Money.dollars'
    is a method, not a value`). A method call binds as a `Call` of the method's symbol with the receiver as first
    argument.
  - `self.x = 1` is E0216 (`cannot assign to 'self.x' because 'self' is a parameter`).
  - `print`, `string(...)` and interpolation of a struct with `toString` call it (bound as a `Call`); without it they
    stay E0205 and E0232.
  - Constants: `ConstantFolder` folds constructions whose initialisers are constant, the defaults they omit, and
    field reads of constant structs into a `CompoundConstant(Type type, List<@Nullable Object> scalars, SourceSpan
    span)` (one value per scalar, layout order; a bound node of the group `Compound`: amendment 6); `null` is a
    constant as a nullable field's initialiser. `FoldingBudget` charges one unit per scalar. A struct constant used
    in an expression is folded at each use (a `Literal` per scalar after expansion). `==` of two constant structs,
    methods and operators are not constant (E0226 in a constant).
  - `ConstantResolution` (new) replaces the order-based folding of constants and defaults: each constant and field
    default is folded on demand when first needed, with a set of declarations in progress. Reaching one in progress is
    E0281, reported once per cycle on the member of the cycle resolved first (the constants in source order, then the
    defaults in declaration order: amendment 6), at its name: `'base'
    depends on itself through the default of 'Config.size'`; longer paths list each further step joined by `, then `,
    a constant as `'b'` and a default as `the default of 'S.f'` (`'a' depends on itself through the default of 'S.f',
    then 'b'`). Every declaration of the cycle then folds to an error value and reports nothing more. E0225 keeps its
    meaning for constants used before their declaration in M1's sense; field defaults may use any constant of the
    module, before or after.
- `internal.codegen`: a method is the static method `T$m` of the module class; `ScriptStacks` shows a frame of
  `T$m` as `T.m`.
- `internal.runtime.RuntimeWarmUp`: the module's struct gains a method returning a struct, called in the warm-up and
  deep in `ClassInitialisationProbe`.

**Diagnostics:** E0112, E0113, E0268, E0281.

**Tests.**

- `ParserTest`: methods in a struct body, `self`.
- `ConstantFolderTest`: compound constants, defaults through constants, the budget charged per scalar.
- `CheckerTest`: method symbols and owners; `ConstantResolution` order independence.
- `ScriptStacksTest`: a trap in a method shows `Money.dollars`.
- Scripts `structs/`: `method`, `methodOnTemporary` (`(make()).length()`), `recursiveMethod`, `methodsCallEachOther`,
  `methodCallsFunction`, `methodWithoutSelf` (E0112), `selfInFunction` (E0113), `selfNotFirst` (E0113),
  `methodThroughType` (E0231), `methodNotCalled` (E0207), `methodNamedLikeField` (E0214), `assignSelfField` (E0216),
  `toString` (print, `string(...)`, interpolation), `invalidToString` (E0268), `constantStruct` (`const origin =
  Point { x: 0, y: 0 };` printed field by field), `constantFieldRead` (`origin.x` in a constant), `structDefault`
  (`position: Point = Point { x: 0, y: 0 }`), `defaultUsesLaterConstant`, `nullInConstantConstruction` (`const lonely
  = Spawn { target: null };`), `constantCycleThroughDefault` (E0281, the design's `Config` example), `longConstantCycle`
  (E0281 with a two-step path), `constantEqualityNotFolded` (`const same = a == b;` is E0226), `trapInMethod` (a
  division by zero in a method: the trap's frame).

**Documents.** `docs/DIAGNOSTICS.md`: E0112, E0113, E0268, E0281.

### Step 7 — Sum types (about 1,500 lines)

**Goal.** `enum` declarations with unit, named and positional variants, variant constructions, equality, methods and
`toString`, as locals, parameters, returns, module variables and constants, compiled with the tag-and-pools layout.

**Design:** 2, 1.7 (variant limit, cycles through variants), 1.8 (variant constants), 7.1, 7.5 (rule 5 for sum types).
**Read:** `docs/language/05-declarations.md` (5.5), `docs/design/04-data-layout.md`.

**Classes.**

- `internal.syntax`: `EnumDeclaration(String name, SourceSpan nameSpan, List<VariantDeclaration> variants,
  List<FunctionDeclaration> methods, boolean broken, SourceSpan span)` (amendment 7) and `VariantDeclaration(String
  name, SourceSpan nameSpan, VariantForm form, List<FieldDeclaration> fields)` (positional fields carry only types).
  E0110 and E0114 (`variant` form) as for structs.
- `internal.semantics`:
  - `TypeDeclarationBinder` creates `SumTypeSymbol`s: E0214 for a duplicate variant or field, E0215 for a variant
    named `Some`, `None`, `Ok` or `Err`, E0258 for more than 256 variants (`'Big' has too many variants: 257, the
    limit is 256`) and for more than 127 scalars, E0257 through variant fields (`'Variant.field' (Type)`, and
    `'Variant.0' (Type)` for positional ones), E0259.
  - Constructions: `Outcome.Hit { damage: 12, critical: false }` (1.2's rules, no defaults), `Outcome.Heal(5)` (E0204
    for the argument count), `Outcome.Miss`, bound as `VariantConstruction(Type type, int tag, List<BoundFieldValue>
    values, SourceSpan span)` in the `Compound` group (values in written order, as for structs). A variant in
    another form is E0278: `variant 'Hit' has named fields; write 'Outcome.Hit { ... }'`, `variant 'Heal' has
    positional fields; write 'Outcome.Heal(...)'`, `variant 'Miss' has no fields; write 'Outcome.Miss'`. An unknown
    variant is E0230; the enum as a value is E0231 (`'Outcome' is an enum, not a value`); `o.damage` is E0230.
  - Equality (2.3): every sum type has `==`, since every field type has it.
  - Constants: unit variants and variants of constant fields are constant expressions (`CompoundConstant`).
  - Methods and `toString` as for structs (step 6).
- `internal.lowering`: a variant construction writes every slot of the layout, the unused ones `0`, `0.0f` or `null`
  (7.1). Equality compares the tags, then a lowered-only `SwitchValue(BoundExpression selector, List<BoundExpression>
  cases, Type type, SourceSpan span)` (amendment 7) on the left tag selects the variant's field comparisons (`true`
  for a unit variant), combined with `BOOL_EAGER_AND`. The emitter emits `SwitchValue` as a `tableswitch` whose last
  case is the default (no dead path).
- `NoAllocationTest` adds sum type code. `HostCallsTest`: an exported function taking a sum type is rejected (step 4's
  check by layout). Sum type values of `if`, blocks and functions use step 5's result locals and registers.

**Diagnostics:** E0278 (construction forms); E0114, E0257, E0258 extended.

**Tests.**

- `LayoutTest`: layouts of parsed enums match 7.1's table.
- `LowererTest`: unused slots written; `SwitchValue`.
- Scripts `enums/`: `unitVariant`, `namedVariant`, `positionalVariant`, `variantEquality` (same and different variants,
  fields compared), `variantInequality`, `sumTypeReturn` (all register kinds through pools), `sumTypeParameter`,
  `variantIfValue` (an `if` choosing between two variants), `sumTypeModuleVariable`, `sumTypeConstant`,
  `sumTypeInStruct`, `enumMethod` (`fn isMiss(self) -> bool { return self == Outcome.Miss; }`), `enumToString`,
  `emptyEnum` (E0114), `enumInFunction` (E0110), `duplicateVariant` (E0214), `variantNamedSome` (E0215),
  `tooManyVariants` (E0258), `variantCycle` (E0257 through a positional field), `unknownVariant` (E0230), `enumAsValue`
  (E0231), `fieldAccessOnEnum` (E0230), `namedVariantCalled` (E0278), `unitVariantCalled` (E0278),
  `positionalVariantBraced` (E0278), `variantArgumentCount` (E0204).

**Documents.** `docs/DIAGNOSTICS.md`: E0278, and the variant forms of E0114, E0257, E0258. Suite README: `enums/`.

### Step 8 — `Option` and `Result` types, `Some`, `()` and `never` (about 1,300 lines)

**Goal.** Make `Option<T>` and `Result<T, E>` ordinary sum types, with `Some` as an expression, write the type `()`
and its values, and add the `never` type. `None`, `Ok` and `Err` are always E0262 in this step: step 9 gives them
expected types. Script `Result` values become values (E0248 narrowed to mapped calls), and E0279 starts, since `Some(1)`
is the first compound value a snippet can produce. Matching a script `Result` or `Option` comes with patterns (steps
10–17); in this step, `if let` over either is E0246 ("Interim rules").

**Design:** 3.1, 3.2, 3.5, 3.7, 1.7 (cycles through `Option`), 8.3 (snippets: E0279), 11 (E0262; E0205/E0208
spelling; E0237). **Read:** `docs/language/04-types.md`, `05-declarations.md` (5.6), `06-expressions.md` (6.6),
`10-java-integration.md` (10.7), `11-scopes-snippets-and-modules.md` (11.2); `docs/design/03-03-binder-and-checker.md`,
`05-10-snippets.md`.

**Classes.**

- `PredeclaredNames`: `Option`, `Result`, `Some`, `None`, `Ok` and `Err` become available (no more E0237).
- `TypeResolver`: `Option<T>` and `Result<T, E>` with E0277 for a wrong count (`'Option' takes one type argument,
  found 2`; `'Result' takes two type arguments, found 1`; `'Option' takes one type argument, found 0` for a bare
  `Option`); `()` is allowed as a type argument (`BuiltinType.UNIT`), E0280 elsewhere. `ResultType`, today only the
  type of mapped calls, becomes the general `Result<T, E>`; a mapped call keeps its type `Result<T, E>` with `E` the
  mapped exception type.
- `BuiltinType.UNIT.displayName()` becomes `()`: E0205, E0208 and every message naming it change (13.3).
- `Type` gains `NeverType` (an enum with the one constant `NEVER`, like `NullType`, displayed `never`; amendment 8):
  `Assignability` makes it assignable to every type; in `ExpressionBinder.valueType`, a block **without a trailing
  value** whose `completesNormally()` is false has the type `never` (not `()`), and in `commonType` an `if` (from
  step 11 a `match`) whose branches are all `never` is `never`; otherwise `never` branches are ignored when
  computing the common type (6.6's rules for the rest). A block with a trailing value keeps that value's type even
  when its end is unreachable, so M1's placeholders (`{ return 1; 2 }`, still W0002) and every case of
  `LoweringInvariantTest` keep their types and their meaning (design 3.5). Rule 7 (step 5) already assigns nothing in
  a branch that does not complete; `LoweringInvariantTest` gains a case of a compound `if` with a `never` branch.
- Constructors: `Some(v)` is `Option<type of v>`; `None`, `Ok(...)` and `Err(...)` are E0262 in every position (`the
  type of 'None' cannot be inferred here; store it in a typed variable first`, with `Ok` and `Err` named likewise).
  `Some()` is `Option<()>`. `Some(log("x"))` stays E0213. `Some` binds as a `VariantConstruction` of `OptionType`
  (tags from 7.1: `Some` 0, `None` 1, `Ok` 0, `Err` 1); its one field is the synthetic positional `FieldSymbol("0",
  T)` given by a new helper `BuiltinVariants.fieldsOf(Type, int tag)`, which the layout and pattern code use too.
  `Some(null)` is E0262, `Some(1, 2)` E0204, and a built-in variant in the wrong form E0278 (`Some`, `Ok` or `Err`
  without parentheses, `None(...)`; amendment 8).
- `==` on `()` is always `true`; `Option` and `Result` have `==` when their arguments do.
- `ExpressionBinder.rejectUnmatchedResult` reports E0248 only for a mapped Java call, tested with a new
  `MappedCalls.isMappedCall(BoundExpression)` before `memberOf` (which would throw on any other expression of type
  `Result`). A script `Result` value can be stored, passed and returned.
- `IfConditionBinder.bindLet`: the `ResultMatch` branch is taken only when the scrutinee is a mapped call; `if let`
  over any other `Result`, or over an `Option`, is E0246 on the pattern.
- `SnippetBinder`: E0279 (`a value of type 'Option<i32>' cannot be returned to the host`) when the snippet's value has
  a compound type, tested with `Layouts` (any type whose layout is not one scalar), so structs and sum types are
  covered too; the snippet method `$snippet` therefore never returns a compound.
- E0257: `Option` and `Result` arguments are followed (`'next' (Option<Node>)`).
- `HostCallsTest`: an exported function taking an `Option<i32>` is rejected (step 4's check by layout).
- `NoAllocationTest`: `Option` and `Result` construction, passing and returning.

**Diagnostics:** E0262, E0279; E0205, E0208 (spelling), E0237 (fewer names), E0248 (mapped calls only) changed.

**Tests.**

- `CheckerTest`: the `'unit'` message becomes `'()'` (13.3); `never`; a script `Result` parameter passed on (no
  E0248).
- `AssignabilityTest`: `never`; invariance of `Option` and `Result`.
- Scripts `options/`: `someInferred`, `noneWithoutType` (E0262), `optionArgument` (a `Some` passed to a script
  function), `optionReturn`, `optionInStruct`, `optionCycle` (E0257, `Option<Node>`), `optionEquality` (`Some(1) ==
  Some(2)`), `optionTypeArgumentCount` (E0277), `optionNotPrintable` (E0205), `optionIfValue` (an `if` choosing
  between two `Some` values, design 7.5 rule 7). `results/`: `okWithoutType` (E0262), `resultTypeArgumentCount`
  (E0277), `ifLetOnScriptResult` (E0246;
  step 12 deletes it, step 16 adds runnable `if let` scripts). `unit/`: `someUnitInferred` (`Option<()>`),
  `okUnitWithoutType` (E0262), `voidCallAsArgument` (E0213), `unitTypeOfLet` (E0280), `unitSpelling` (`Result<(),
  RuleException>` in a message). `never/`: `ifBranchNever` (`let x = if c { 1 } else { return 0; };` in a function),
  `neverBlock`, `neverBranchOfStructIf` (a compound `if` whose other branch returns), `placeholderStillWarned` (W0002,
  3.5). `syntax/greaterSplit*`: `>>`, `>=`, `>>=`, `>>>`, `>>>=` after type arguments, each one file that runs.
  `snippets/optionSnippetValue` (`// snippet: any`, `Some(1)`: E0279).
- Changed (13.3): `calls/callingAUnitValue`, `print/printUnitValue`, `names/laterVariant` (`print(None)` is E0262),
  `names/laterVariantCall` (`print(Some(1))` is E0205: `cannot print a value of type 'Option<i32>'`),
  `java/results/okErrAreNotExpressions` (`let made = Ok(1);` and `let failed = Err("no");` are E0262; header comment;
  its run part comes in step 16), `syntax/laterOperatorNotYetSupported` (comment only), step 2's
  `syntax/greaterSplitInType` (its initialiser becomes `Some(Some(1))`, and the file runs and prints through `==`). The
  E0248 files `java/results/resultNotMatched`, `constructorResultNotMatched` and `resultNotMatchedNamesEveryException`
  keep their messages.

**Documents.** `docs/DIAGNOSTICS.md`: E0262, E0279; E0205/E0208 examples with `()`; E0237's list of names; E0248's
narrowed meaning. Suite README: `options/`, `results/`, `unit/`, `never/`.

### Step 9 — Expected types: `None`, `Ok` and `Err` (about 1,000 lines)

**Goal.** Pass expected types through the binder (design 3.4), so that `None`, `Ok(...)` and `Err(...)` are typed by
their position; E0262 remains only where no type is expected.

**Design:** 3.4, 3.7 (`Ok()`, `Err()`), 11 (E0262). **Read:** `docs/language/04-types.md`, `06-expressions.md`;
`docs/design/03-03-binder-and-checker.md`.

**Classes.**

- `ExpressionBinder.bind(Expression, @Nullable Type expected)` (the existing entry point keeps its signature and
  passes `null`). Expected types are passed in each position of 3.4: `let`/`var` and `const` with a written type,
  fields' defaults, arguments of script functions, methods, variants and host functions, construction initialisers,
  `return`, assignment (the place is resolved before the value), the other operand of `==`/`!=` when its own type
  needs no expected type (the right operand is bound first when only the left one needs it), branches and trailing
  expressions, and the arguments of `Some`, `Ok`, `Err`. Java arguments get theirs in step 28 (amendment 9). An `if`
  used as a value without an expected type binds its conditions, then its first branch whose type needs none
  (`VariantBinder.needsExpectedType`, a walk of the syntax) and is neither `never` nor erroneous, whose type is the
  expected type of the others.
- `None`, `Ok(...)` and `Err(...)` with an expected `Option` or `Result` bind as `VariantConstruction`s; without one
  they stay E0262. `Ok()` and `Err()` are the `()` values; `Ok()` where `Result<i32, string>` is expected is E0210
  (`expected a value of type 'i32', found '()'`). Operands of operators get no expected type, so `1 + None` is
  E0262. An expected type that is not an `Option` (for `None`) or a `Result` (for `Ok`, `Err`) counts as none
  (E0262); the error type gives an erroneous construction silently. `Some(v)` with an expected `Option<T>` has that
  type, `v` expected to be a `T`.
- **Limits of formed types** (amendment 9, design 1.7): `TypeResolver` measures every `Option` and `Result` type it
  forms once the module's types are checked (`TypeContainment.fitsLimits`; snippets from the start), reporting E0258
  or E0259 on the type syntax under the displayed name (`'Option<Big>' has too many values: 128, the limit is 127`),
  the type then being the error type; `Some(v)` without an expected type measures the `Option` it forms likewise, on
  the construction. Field types of declared types are covered by their type's own check.

**Diagnostics:** E0262 narrowed; E0258 and E0259 also on `Option` and `Result` types formed in code.

**Tests.**

- `CheckerTest`: expected types in each position; an `Option<Wide>` at the scalar limit (a payload of 126
  scalars fits, 127 is E0258), written and inferred.
- Scripts `options/`: `noneWithType`, `someOfSubclassExpected` (`let o: Option<Entity> = Some(hero);`),
  `branchesNotWidened` (E0210 for `if c { Some(hero) } else { Some(rock) }`), `branchesWithExpectedType`,
  `noneEquality` (`target == None`). `results/`: `okErrWithType`, `resultArgument`, `resultReturn` (`fn buy(...) ->
  Result<(), string>`), `resultEquality`, `nestedExpected` (`let r: Result<Option<i32>, string> = Ok(None);`),
  `noneAsArgument` (a script function taking `Option<i32>` given `None`), `noneAsOperand` (`1 + None`: E0262).
  `resultPassedOn` (a script function forwarding its `Result` parameter, called with `Ok(1)`: runs).
  `unit/`: `okUnit`, `errUnit`, `okUnitAgainstI32` (E0210), `unitEquality` (`print(r == Ok());`).
  `snippets/okUnitInSnippet` (a snippet `let r: Result<(), string> = Ok(); r == Ok()` with `// snippet: bool`). Java
  parameters take `Option` only for nullable records, so the Java-argument rule is tested in step 28.
- `names/laterVariant` and `java/results/okErrAreNotExpressions` keep E0262: their uses have no expected type.
- Limits (amendment 9): `options/optionTypeTooLarge` (written, E0258), `options/someTooLarge` (inferred, E0258),
  `results/resultTypeTooLarge` (`Result<Wide, Wide>`, E0258), `results/resultTypeNestedTooDeeply` (E0259).

**Documents.** `docs/DIAGNOSTICS.md`: E0262's examples (with and without an expected type); E0258
and E0259 for `Option` and `Result` types formed in code. Design 1.7 and 3.4 refined (amendment 9).

### Step 10 — Pattern syntax and `match` parsing (about 1,000 lines)

**Goal.** Parse the whole pattern grammar and `match`. E0246 moves from the parser to the binder, which reports it on
every `match` arm pattern (`match` is bound in step 11) and on every `if let` pattern that is not an M3 form ("Interim
rules"). This step's script tests are syntax diagnostics; valid programs are covered by `ParserTest`.

**Design:** 4.1, 4.2 (the syntax column). **Read:** `docs/language/08-pattern-matching.md` (to be rewritten in step 37:
design.md wins), `16-grammar-summary.md`, `docs/design/03-01-pipeline-lexer-and-parser.md`.

**Classes.**

- `internal.syntax`:
  - `Pattern` gains `LiteralPattern(Object value, SourceSpan span)` (an `Integer`, `Float`, `Boolean` or `String`;
    negative numbers and `-2147483648` included), `NumericConstantPattern(String typeName, String constantName, boolean
    negated, SourceSpan span)` (`i32.max`, `-f32.infinity`), `RangePattern(Pattern low, Pattern high, boolean
    inclusive, SourceSpan span)` (bounds are literal or numeric-constant patterns), `NullPattern`, `TypePattern(
    TypeSyntax.Named type, @Nullable String binding, SourceSpan span)` (`null` binding for `Type _`), `PathPattern(
    List<String> path, SourceSpan span)` (two or more segments: `Direction.NORTH`, `Outcome.Miss`), `StructPattern(
    List<String> path, List<FieldPattern> fields, boolean rest, SourceSpan span)` with `FieldPattern(String name,
    SourceSpan nameSpan, @Nullable Pattern pattern)`, and `AlternativePattern(List<Pattern> alternatives, SourceSpan
    span)`. M3's `VariantPattern` becomes `VariantPattern(List<String> path, List<Pattern> arguments, SourceSpan
    span)`: any path and any number of arguments, `Ok()` included.
  - `PatternParser` parses 4.1's grammar and no longer reports E0246 (its two reports, at lines 135 and 149 today,
    go). `path {` always starts a struct pattern (also in `if let`). A string literal with `${...}` is E0111 on it; a
    token that cannot start a pattern is E0111 (`expected a pattern, found '+'`, with the token as M1 messages show
    tokens).
  - `MatchExpression(Expression scrutinee, List<MatchArm> arms, SourceSpan span)`, a new member of the sealed
    `Expression.ControlExpression` family (with `BlockExpression` and `IfExpression`), so that M3's stack tracking
    (E0249) reaches its arms and guards; `MatchArm(Pattern pattern, @Nullable Expression guard, Expression body,
    SourceSpan span)`; `MatchStatement(MatchExpression match)` when `match` starts a statement (no `;`, as `if`). The
    scrutinee is parsed with `parseCondition` (head restriction); a guard is an ordinary expression ending at `=>`; a
    body starting with `{` is a block ending the arm, with an optional `,`; other bodies need `,` except after the
    last arm. `match` may start a head expression.
- `internal.semantics`:
  - `IfConditionBinder.bindLet` reports E0246 on any pattern that is not an M3 form, before binding the scrutinee's
    pattern (the scrutinee is still bound, so its own errors are reported), except M3's E0210 cases, which keep
    M3's E0210: a name or `_` over a mapped call, and `Ok(p)` or `Err(p)` over a scrutinee whose type is not
    `Result` (so `java/iflet/variantPatternWithoutResult` and `java/results/mappingOfOneOverloadNotResult`, which
    design 13.3 lists as unchanged, do not change).
  - `ExpressionBinder` and `StatementBinder` bind the scrutinee of a `match` with `bindScrutinee` (as `if let` does,
    so a mapped call there is not E0248) and report E0246 on each arm's pattern;
    the `match` binds to an `ErrorExpression` (or no statement). Walkers and switches gain the new syntax nodes.

**Diagnostics:** E0111; E0246 moved to the binder.

**Tests.**

- `ParserTest`: every pattern form, arm separators, block bodies (`x => { a } + 1` is not one expression), guards,
  `match` in a head expression, `match` as a statement. Its E0246 cases (about line 363 today) become parse-success
  cases; `CheckerTest` gains the E0246 cases they asserted.
- Scripts `patterns/`: `expectedPattern` (E0111 on `+`), `interpolationInPattern` (E0111). `match/matchNotYetBound`
  (E0246 on each arm pattern; step 11 deletes it).
- Changed (13.3): `lexical/keywordReserved` (`match speed;` is E0102 `expected '{'`), `java/iflet/ifLetSyntaxErrors`
  (E0102 at 4:10 and E0111 at 6:7, as 13.3 states), `java/iflet/unsupportedPatterns` (only `if let 5 {` changes: E0102
  `expected '='`; the other lines keep E0246, now from the binder, until step 12).
- `java/results/matchOnMappedCall` (E0246 on each arm, no E0248 for the mapped scrutinee; amendment 10).
- Recovery, error messages and binding details beyond this text: amendment 10.

**Documents.** `docs/DIAGNOSTICS.md`: E0111; E0246 now reported by the binder. Suite README: `patterns/`, `match/`.

### Step 11 — Pattern binding: `match` and non-structural patterns (front end, about 1,300 lines)

**Goal.** Bind `match` with every pattern that does not take a value apart: `_`, names, literals, numeric constants,
ranges, `null`, type patterns, Java enum constants and alternatives, with guards and arm typing. Structural patterns
in a `match`, and every pattern but M3's forms in `if let`, stay E0246 until step 12. Exhaustiveness is step 13 and
compilation step 16, so this step's tests are diagnostics and checker tests, and its W0005 files carry the auxiliary
error of the conventions. General patterns get no refutability check before step 13 (E0247 keeps M3's rule).

**Design:** 4.2 (rows without structure; rules "Names and variants" for bindings, "Qualified paths" for Java enums,
"Literals and ranges", "Type patterns", "Alternatives", "Bindings", "Errors"), 4.3, 4.4 (typing; exhaustiveness is
step 13), 4.7 (as a typing matter), 7.7 (provable disjointness, for E0275). **Read:**
`docs/language/08-pattern-matching.md`, `docs/design/03-03-binder-and-checker.md`.

**Classes.**

- `internal.semantics`:
  - `BoundPattern` (new, sealed): `Wildcard(boolean nonNull)`, `Binding(LocalVariable local, boolean nonNull)`,
    `IntLiteral`, `FloatLiteral`, `BoolLiteral`, `StringLiteral`, `IntRange(int low, int high)` (inclusive bounds,
    normalised), `FloatRange(float low, float high, boolean inclusive)`, `StringRange(String low, String high, boolean
    inclusive)`, `Null`, `TypeTest(DeclaredClass type, @Nullable LocalVariable binding)`, `NonNullString(@Nullable
    LocalVariable binding)` (`string s` and `string _` on a `string?`), `EnumConstant(DeclaredClass enumClass,
    String constant)`, `Alternatives(List<BoundPattern>)`, and `Invalid` (a pattern with an error: its arm is left
    out of the analysis). Step 12 adds `Struct` and `Variant`.
  - `PatternBinder` (new): binds a `Pattern` against an expected type, in a scope collecting the bindings. 4.3: at the
    top of a pattern (whole pattern or a top-level alternative) on a `T?`, `_` and names are `nonNull` and a name binds
    `T`; elsewhere they match everything and bind the position's type. Mismatches are E0210 with M3's wording (the
    pattern's type first). E0272 for an empty range (`5..5`, `5..=4`, a NaN bound, `"b".."a"` and `"a".."a"`). E0229 for
    a type pattern naming no declared class; E0275 when the pattern's class and the expected class are provably disjoint
    (`TypeRelations.provablyDisjoint`, new, 7.7's definition); a type pattern on a value whose type is not a Java class
    type (`Hero hero` on a `string?`) is E0210 with M3's wording, as design 13.3 requires; `string s` only on `string?`
    (E0210 otherwise). Qualified paths name a constant of the expected Java enum (E0210 for another type, E0230 for an
    unknown constant); constants hidden by M3 narrowing are E0230. E0270 when alternatives bind different names or
    types, on the first alternative that differs from the first one, `%s` naming the first difference: `'x' is not bound
    in every alternative` or `'x' has type 'i32' in one alternative and 'string' in another` (E0271, a name bound
    twice, needs a structural pattern and comes with them in step 12). W0005 for a binding named like a module or
    global constant (`it does not compare with the constant 'limit'`), a constant of the expected Java enum (`... the
    constant 'Direction.NORTH'`) or a declared Java class (`to test the type, write 'Hero _'`; a struct, sum type or
    built-in type name is already E0214 or E0215 as a binding). Struct patterns, variant patterns, and `Some`, `None`, `Ok`, `Err` in a `match`, are E0246 in this
    step.
  - `MatchBinder` (new): binds `match` as `BoundExpression.MatchValue(BoundExpression scrutinee, List<BoundArm> arms,
    Type type, SourceSpan span)` (group `ControlValue`) or `BoundStatement.MatchStatement(BoundExpression scrutinee,
    List<BoundArm> arms, SourceSpan span)`, with `BoundArm(BoundPattern pattern, @Nullable BoundExpression guard,
    BoundBlock body, List<LocalVariable> bindings, SourceSpan span)`. Bindings are `LET` locals, in scope in the guard
    and the body (W0001 when shadowing a parameter). A guard must be `bool` (E0210). The value's type follows 6.6 with
    `never` arms ignored, and is `never` when every arm is (step 8's `commonType`); E0211's template becomes `'%s' %s
    have different types: '%s' and '%s'` (`'if' branches`, `'match' arms`). Arms of a statement may have any type. The
    arms and guards of a `match` whose own position has a non-empty operand stack are such positions too (M3's
    `stackEmpty` flag, through `ControlExpression`), so an `if let` over a mapped call there stays E0249 until step 19.
  - `IfConditionBinder` keeps M3's forms and M3's E0210 cases (step 10); any other pattern stays E0246.
  - Walkers and switches gain the new nodes; `Lowerer` throws `IllegalStateException("not lowered")` for them.

**Diagnostics:** E0270, E0272, E0275, W0005; E0211 changed; E0246 narrowed (amendment 11).

**Tests.**

- `PatternBinderTest` (amendment 11): bound patterns per row of 4.2, the top-of-pattern rule, bindings' scopes and
  types.
- Scripts `patterns/`: the E0272 files `emptyRangeExclusive` (`5..5`), `emptyRangeInclusive` (`5..=4`),
  `nanRangeBound` and `emptyStringRange`, `literalOfWrongType` (E0210), `typePatternUnknown` (E0229),
  `typePatternNeverMatches` (E0275: `Villain` against `Entity`), `alternativesBindDifferently` (E0270),
  `alternativesBindDifferentTypes` (E0270), `bindingLooksLikeConstant` (W0005),
  `bindingLooksLikeEnumConstant` (W0005), `bindingLooksLikeType` (W0005), `structuralPatternNotYet` (E0246; step 12
  deletes it), `guardNotBool` (E0210), `oneDiagnosticPerPattern` (a pattern with two errors reports the first only).
  `match/`: `armTypesDiffer` (E0211 with `'match' arms`), `unknownEnumConstant` (E0230), `hiddenEnumConstant` (E0230,
  amendment 11), `ifLetInMatchArmOperand` (`1 + match x { _ => if let Ok(n) = Quests.parse(s) { n } else { 0 }
  }`: E0249). `match/matchNotYetBound` (step 10) is deleted.
- Changed (13.3): the E0211 files `control/ifBranchesDiffer`, `java/nullability/ifValueOfStringAndNull` and
  `java/types/siblingClassesIfValue` keep their messages, now produced by the new template.

**Documents.** `docs/DIAGNOSTICS.md`: E0270, E0272, E0275, W0005; E0211's message; E0246's narrowed meaning.

### Step 12 — Structural patterns and the general `if let` (front end, about 1,100 lines)

**Goal.** Bind struct, variant and `Option`/`Result` patterns, and `if let` with any pattern. E0246 survives only for
a `match` over a mapped Java call and for an `if let` over one with a pattern that is not an M3 form, until step 20
compiles them ("Interim rules"). General patterns still get no refutability check until step 13.

**Design:** 4.2 (structural rows; "Names and variants", "Fields"), 3.7 (patterns of `()`), 4.5 (binding; refutability
is step 13). **Read:** as step 11.

**Classes.**

- `BoundPattern` gains `Struct(StructType type, List<BoundFieldPattern> fields)` (every field, the unmentioned ones
  as non-null-agnostic wildcards; `BoundFieldPattern(FieldSymbol field, BoundPattern pattern)`) and
  `Variant(Type type, int tag, List<BoundPattern> fields)` (sum types, `Option`, `Result`; fields in declaration
  order, wildcards for unmentioned ones).
- `PatternBinder`:
  - A single identifier naming a variant of the expected sum type is a variant pattern; a unit variant matches it, a
    variant with fields written bare is E0278 (`variant 'Hit' has named fields; write 'Hit { ... }'`, the path as
    written). `Some`, `None`, `Ok`, `Err` are never bindings: on a type that is not `Option`/`Result` they are E0210.
  - Qualified paths and bare variant names of the expected sum type; E0230 for an unknown variant.
  - The paths of structural patterns are resolved by `PatternPaths`, with the wordings of amendment 12 for the paths
    that name no struct or variant of the expected type.
  - Struct and named-variant patterns: each field once (E0261), all fields or `..` (E0274 names the first missing one
    in declaration order), `x` alone is `x: x`, E0230 for an unknown field. Positional variants: one sub-pattern per
    field (E0273). A struct pattern on a sum type, or a positional pattern on a struct, is E0278 with the right form.
  - `()` positions: `Ok()` and `Ok(_)` match; a name is E0256 with the new template (`'Ok' holds no value here, so it
    cannot bind 'x'; write 'Ok(_)' or 'Ok()'`), for every variant whose field is `()`.
  - E0271 for a name bound twice in one pattern (`Point { x, y: x }`), moved from step 11 (amendment 11): the check
    belongs in `PatternBinder.bindVariable`, where a name already in `bound` is reported; with its `DiagnosticCode`
    constant, its `docs/DIAGNOSTICS.md` entry and the script `patterns/nameBoundTwice`.
- `IfConditionBinder`: any pattern; the bound condition is `BoundCondition.PatternMatch(BoundExpression scrutinee,
  BoundPattern pattern, List<LocalVariable> bindings, SourceSpan span)`, except M3's forms, chosen by meaning ("Interim
  rules"): form (a), a name or `_` over a scrutinee that is neither a `Result` nor an `Option`, keeps `NonNullMatch`;
  form (b), `Ok(p)` or `Err(p)` with `p` a name or `_` over a mapped Java call (`MappedCalls.isMappedCall`), keeps
  `ResultMatch`; both compile today, until step 20. `if let Ok(x) = r` over a `Result` that is not a mapped call is a
  `PatternMatch`, never `ResultMatch`. A name or `_` over a mapped call keeps M3's E0210 until step 13. A `match` whose
  scrutinee is a mapped call, and an `if let` over one whose pattern is neither form (b) nor a name or `_`, stay E0246.

**Diagnostics:** E0271 (from step 11), E0273, E0274; E0278 (pattern forms); E0256 changed; E0246 narrowed.

**Tests.**

- `PatternBinderTest` (amendment 12): bound structural patterns, wildcards for unmentioned fields, variant names
  resolved by expected type, and each structural error.
- Scripts `patterns/`: `fieldPatternGivenTwice` (E0261), `nameBoundTwice` (E0271), `fieldPatternMissing` (E0274),
  `positionalFieldCount` (E0273), `variantWrittenBare` (E0278), `structPatternOnEnum` (E0278),
  `positionalPatternOnStruct` (E0278), `someOnNonOption`
  (E0210), `unknownVariant` (E0230), `unitPositionBound` (E0256 for `Some(x)` on `Option<()>`). `java/results/matchOnMappedCall` (E0246 until step
  20), `java/results/ifLetPatternOnMappedCall` (`if let Ok(5) = Quests.parse("5")`: E0246 until step 20).
  `results/ifLetOnScriptResult` (step 8) and `patterns/structuralPatternNotYet` (step 11) are deleted; step 16 adds
  runnable files. `CheckerTest`: `if let Ok(x) = r` over a stored `Result` binds a `PatternMatch`; over a mapped call,
  a `ResultMatch`.
- Changed (13.3): `java/iflet/unsupportedPatterns` (rewritten as 13.3 says, header comment included: `"a"` and `null`
  are valid cases, the E0210 lines, `Point { .. }` E0229, `a | b` E0270 alone; it reports diagnostics only, so the valid
  cases need no back end), `java/results/okOfVoid` (E0256's new message).

**Documents.** `docs/DIAGNOSTICS.md`: E0271, E0273, E0274, E0278's pattern form, E0256's message, E0246's narrowed
meaning.


### Step 13 — Usefulness: exhaustiveness, reachability and budgets (about 1,400 lines)

**Goal.** Run Maranget's usefulness algorithm on every `match` and `if let` (design 4.6) for every column type but
Java classes, which step 14 adds: E0269 with a witness, W0004 for unreachable patterns, E0247's general refutability
rule ("Interim rules"), and the per-match and per-module budgets (E0276). Results go into the `PatternResults` side
table of the pipeline section.

**Design:** 4.4 (exhaustiveness), 4.5 (refutability), 4.6 (all but the class cells of steps 1–3). **Read:**
`docs/design/03-03-binder-and-checker.md`, `04-data-layout.md` (4.4); Maranget, "Warnings for pattern matching"
(2007), sections on usefulness and witnesses.

**Classes.** New package `internal.patterns` (`@NullMarked`):

- `PatternBudget`: `PER_MATCH = 1_600_000`, `PER_MODULE = 20_000_000` (amendment 40); `charge(long)`; one instance
  per module, with a per-match sub-budget opened by `startMatch()`. Exhausting a match's budget throws a private
  exception caught by `PatternAnalysis`; past the module's budget, every later match is skipped.
- `Constructor` (sealed): `Single()` (structs, `()`), `Tag(int tag)`, `BoolValue(boolean)`, `Interval(int low, int
  high)`, `Null()`, `NonNull()`, `EnumConstant(String name)`, `FloatValue(float)`, `FloatInterval(...)`,
  `StringValue(String)`, `StringInterval(...)`, and `ClassTest(DeclaredClass)` for Java class columns until step 14
  replaces it with `Cell(DeclaredClass cls)` (amendment 13).
- `IntervalSplit`: the disjoint intervals of an `i32` column split at every literal and range bound.
- `PatternMatrix` (rows of pattern vectors) with specialisation, default matrices and lazy expansion of alternatives
  (an alternative is split into rows only when it reaches the head column), every built matrix charging rows ×
  columns to the budget.
- `Usefulness`: `isUseful(matrix, row)` and the witness search; 4.6's treatment of `_` and names at the top of a `T?`
  column as *non-null*. Refinement 7: an alternative that binds no name and either has an irrefutable branch or lists
  the complete constructor set of its type with irrefutable sub-patterns is treated as the **true** wildcard (not the
  non-null one), for usefulness only, so `null | _` on a `T?` column covers it. W0004 is not affected: each top-level
  alternative is still checked on its own against the rows above it and the alternatives before it.
- `Witness`: prints a witness as a pattern: the variant with the relevant fields and `..` (`Outcome.Hit { critical:
  false, .. }`), `Outcome.Heal(_)`, `None`, `null`, `Direction.WEST`, the smallest uncovered `i32`, `_` for `f32` and
  `string`.
- `PatternResults` and `PatternResult(boolean checked)` (step 15 adds the tree, amendment 13): an identity-keyed
  table from a bound `MatchValue`, `MatchStatement`, `PatternMatch`, `NonNullMatch` or `ResultMatch` to its result,
  carried by `BoundModule` and `BoundSnippet` (new component, `patterns`; the lowering reads it).
- `PatternAnalysis`: run by the `Checker` after binding, **also when the module has other errors**, over the module's
  matches and `if let`s in source-offset order (collected with `BoundTreeWalker`): W0004 on each unreachable arm or
  top-level alternative (against the unguarded rows before it); E0269 on the `match` keyword with the witness when the
  true wildcard is useful (a `match` with no arms included); E0247 on an `if let` whose pattern cannot fail, that is,
  when the true wildcard is not useful after the pattern's row (`'if let' needs a pattern that can fail; this one
  matches every value of type 'Hero'`), for `NonNullMatch` and `ResultMatch` conditions as well as `PatternMatch` (their
  patterns are analysed as a non-null binding, `Ok(_)` or `Err(_)`). `IfConditionBinder` no longer reports E0247 itself,
  and a name or `_` over a mapped call is no longer E0210: it binds as a `PatternMatch` that the analysis reports as
  E0247. Arms with `Invalid` patterns are left out; a `match` with one is not checked for exhaustiveness. E0276 on the
  scrutinee for a match past its budget (`this pattern match is too complex to check; split it`), its charge kept in the
  module's total; once for the module (`the pattern matches of this module are too complex to check in total; split
  them`) at the match that exceeds it, later ones neither checked nor compiled. A match that was not checked is recorded
  with `checked` false.

**Diagnostics:** E0269, E0276, W0004; E0247 changed.

**Tests.**

- `internal.patterns.UsefulnessTest` (new): matrices per type of 4.6 but classes (intervals, tags, `bool`, Java
  enums, `Option`/`Result`), nullable at the top and inside, witnesses, missed-but-never-false warnings for `f32` and
  `string`, a 100-field struct of `true | false` within budget, `true | false | true` (W0004 on the third
  alternative), adversarial matrices past the match budget, and a module of many matches past the module budget.
- `CheckerTest`: `PatternResults` in source-offset order; an analysis run on a module that also has a type error.
- Scripts `match/` (diagnostics only; W0004 files carry the auxiliary error): `missingVariant` (E0269 with a named
  variant witness), `missingNestedField` (`Outcome.Hit { critical: false, .. }`), `missingInteger` (the smallest
  uncovered value), `missingBool`, `missingNull` (a `Hero?` scrutinee without a `null` arm), `missingEnumConstant`,
  `missingFloat` and `missingString` (`_`), `noArms` (E0269), `unreachableArm` (W0004), `unreachableAlternative`
  (W0004), `guardedRowNotCovering` (E0269 despite a guarded catch-all), `matchTooComplex` (E0276: nested alternatives
  over many `bool` fields of a struct, past 1,600,000 units), `moduleTooComplex` (E0276 twice: matches that each fit
  but together pass 20,000,000, then the module message). `iflet/`: `irrefutableIfLet` (E0247 on a struct pattern of
  `..`), `ifLetTooComplex` (E0276).
- Changed (13.3): `java/results/bindingPatternOnResult` (E0210 becomes E0247 with `'Result<string,
  GameException>'`; header comment), `java/iflet/notNullable` (E0247's new message on each line, `if let nothing =
  null` included).

**Documents.** `docs/DIAGNOSTICS.md`: E0269, E0276, W0004, E0247's message.

### Step 14 — Java class cells and test fixtures (about 900 lines)

**Goal.** Complete the usefulness algorithm with the class cells of design 4.6 (steps 1–3): type patterns over Java
class columns, sealed hierarchies, and the witnesses that name classes; add the test fixtures for them.

**Design:** 4.6 (class cells), 8.4 (struct records in sealed hierarchies, as a model case until step 26). **Read:**
`docs/design/03-03-binder-and-checker.md`, `05-15-declared-java-classes.md`.

**Classes.**

- `internal.patterns`:
  - `Constructor.Cell(DeclaredClass cls)`, replacing step 13's interim `Constructor.ClassTest` (amendment 13); a
    type pattern that is not a wildcard heads its row as `Cell` of its class, which covers the cells of subtypes
    (amendment 14).
  - `ClassCells`: builds `K` and the cells of a class column (4.6 steps 1–3, sealed closure through the permitted
    subclasses that the engine's `ClassLookup` declares; a struct record or an undeclared class stops the closure),
    and classifies a type pattern against a cell as covers, disjoint or may-match.
  - `Usefulness` and `PatternMatrix` specialise class columns by cell; refinement 7 applies on them (`null | Hero _`
    on a `Hero?` column is the true wildcard, and so are type patterns that cover every cell, through
    `Columns.coverEveryValue`).
  - `Witness`: `Villain _` (a non-abstract sealed class as itself, a sealed type whose permitted struct record is
    uncovered as the sealed type).
- Test fixtures (`be.imgn.script.testsuite.fixtures`), each declared by the standard engine unless stated: `Shape`
  (sealed interface permitting `Circle`, `Square`, `Triangle`), `Circle`, `Square` (final classes with a `size()`),
  `Triangle` (final, **not** declared by default: `FixtureClasses` gains a list `ON_REQUEST`, included in `byName()`,
  that the `// setup: class Triangle` directive declares), `Token` (a non-abstract sealed class permitting `Coin`),
  `Coin` (final), `Marker` (a sealed interface permitting the final class `Flag` and the record `Pin(int x, int y)`,
  declared as a class in `DECLARED` until step 26 moves it to `STRUCTS`), `Flag`. Each has a README row.

**Tests.**

- `UsefulnessTest`: class specialisation, sealed hierarchies abstract and not, open classes and interfaces, the
  worked example with `Entity`, `Hero` and `Named` modelled by test classes, a struct record in a sealed hierarchy,
  `null | Hero _` on a `Hero?` column (exhaustive, no missing `null`), missed-but-never-false warnings for classes.
- Scripts `match/` (diagnostics only, as step 13): `missingClassCell` (`Entity _`), `sealedRootCell` (`Token _`),
  `undeclaredPermitted` (the standard engine does not declare `Triangle`, so `Circle c, Square s` misses `Shape _`),
  `allPermittedDeclared` (`// setup: class Triangle`: three arms are exhaustive; carries the auxiliary error until
  step 17), `nullOrTypeCovers` (`null | Hero _` alone is exhaustive on a `Hero?`; carries the auxiliary error until
  step 17).

**Documents.** Suite README: the new fixtures and the `ON_REQUEST` rule of `// setup: class`.

### Step 15 — Decision trees (about 1,200 lines)

**Goal.** Build each checked `match` and `if let`'s decision tree in the checker (refinement 5), charging the same
budget, and record it in `PatternResults` (pipeline section); bound nodes are not rebuilt. Nothing is emitted yet;
`DecisionTreeTest` checks the trees.

**Design:** 7.7 (trees, tests per type, binary type tests, complete sets without default, guards as leaves), 4.6
(budget). **Read:** `docs/design/04-data-layout.md` (4.4); Maranget, "Compiling pattern matching to good decision
trees" (2008).

**Classes** (`internal.patterns`):

- `Occurrence(List<Step> path)`: a position in the scrutinee, the steps from the scrutinee down, each a
  `StructField(index)` or a `VariantField(tag, index)` (a variant's fields lie in slots that depend on its tag;
  amendment 15), resolved to scalar indices of the scrutinee's layout by `Occurrences.scalars(Layouts, Type,
  Occurrence)`; the class a type test established for a binding's `checkcast` is in its `BindingSource`.
- `DecisionTree` (sealed): `TagSwitch(Occurrence, List<Case> cases, @Nullable DecisionTree
  otherwise)` (`Case(int tag, DecisionTree tree)`, one per tag present in the column, in tag order; `otherwise`, the
  default matrix's tree, is `null` when every tag has a case, the last case then being the default),
  `IntSwitch(Occurrence, SortedMap<Integer, DecisionTree> cases, DecisionTree otherwise)` (a column of literals
  only), `IntRangeTest(Occurrence, int low, int high, DecisionTree inside, DecisionTree outside)` (a binary search
  over the column's disjoint intervals, each test bounded above only: `low` is `i32.min`),
  `BoolTest(Occurrence, DecisionTree whenTrue, DecisionTree whenFalse)`, `FloatTest(Occurrence, FloatCheck check,
  DecisionTree yes, DecisionTree no)` (`FloatCheck`: `Equals(float)`, `Identical(float)` for `0.0` and `-0.0`,
  `IsNaN`, `InRange(low, high, inclusive)`), `StringSwitch(Occurrence, SequencedMap<String, DecisionTree> cases,
  DecisionTree otherwise)`, `StringRangeTest(Occurrence, String low, String high, boolean inclusive, DecisionTree inside, DecisionTree
  outside)`, `NullTest(Occurrence, DecisionTree whenNull, DecisionTree
  otherwise)`, `TypeTest(Occurrence, DeclaredClass type, DecisionTree yes, DecisionTree no)`, `EnumTest(Occurrence,
  DeclaredClass enumClass, String constant, DecisionTree yes, DecisionTree no)`, `Leaf(int arm, List<BindingSource>
  bindings)`, `GuardLeaf(int arm, List<BindingSource> bindings, DecisionTree otherwise)` and `Fail()` (only in an
  `if let`: the `else` path). `BindingSource(LocalVariable local, Occurrence occurrence, @Nullable DeclaredClass
  cast)`.
- `DecisionTreeBuilder`: Maranget 2008, choosing at each step the leftmost column whose first row has a constructor;
  type tests as binary nodes with 7.7's row rules; on a class column, once the earlier tests leave one uncovered cell,
  it is taken without a test (amendment 15: a type pattern that covers every cell the path leaves is settled, one
  disjoint from all of them dropped, without a test); a complete set gets no default; `f32` patterns and string
  ranges are binary tests too, and string literals a `StringSwitch` whose `otherwise` keeps the ranges' rows.
  Over its own `ClauseMatrix`, with an explicit stack of pending nodes. Each node's matrix charges rows × columns to the
  match's budget (so duplicated tests count); past it, E0276 as in step 13.
- `PatternAnalysis` builds the tree of each checked match right after its usefulness check, with the same
  per-match budget, and stores it in its `PatternResult`, which gains the component `@Nullable DecisionTree tree`.
  The tree stays `null` when the match has an error, was not checked, or exceeded a budget: such a match is never
  compiled, since its module has errors. M3's `NonNullMatch` and `ResultMatch` get no tree: they keep their M3
  lowering until step 20.

**Tests.** `internal.patterns.DecisionTreeTest` (new): the 7.7 `Outcome` example's tree; `IntSwitch` versus
`IntRangeTest`; a type column with the worked example; a sealed interface without default; a guard leaf continuing
with the remaining rows; an `if let` with `Fail`; alternatives as rows to one arm; a tree past the budget (E0276).

**Documents.** Javadoc only (no new diagnostic).


### Step 16 — Match compilation: script types and `if let` (about 1,400 lines)

**Goal.** Compile `match` and `if let` from their decision trees for tags, `i32`, `bool`, `null` and structs, with
compound `match` values through result locals (design 7.5 rule 7). All pattern and match scripts without Java type,
Java enum, `f32` or `string` patterns now run, and the auxiliary errors of steps 10–13 are removed from those files.

**Design:** 7.7, 7.5 (rule 7; match scrutinee and guard as evaluation points: the scrutinee is stored before the
tree), 4.4 (semantics: scrutinee once, arms in order, guards), 10.4. **Read:** `docs/design/03-04-lowering.md`,
`03-05-emitter.md`, `04-data-layout.md` (4.4).

**Classes.**

- `internal.lowering.MatchLowering` (new), called by `ScalarExpansion`'s walk with the `PatternResults` of the
  module: a `MatchValue`, `MatchStatement` or `PatternMatch` becomes the lowered-only statement `LoweredMatch(
  Type scrutineeType, List<LocalVariable> scrutinee, DecisionTree tree, List<MatchArm> arms, @Nullable BoundBlock
  otherwise, boolean completesNormally, SourceSpan span)` (amendment 16), which leaves out the bodies and guards no
  path reaches. The scrutinee's scalars are stored into hidden locals first, except those that read a `let` local, a
  parameter, `self` or a hidden local, which are used directly (amendment 16). An `if let`'s
  `then` block is arm 0 and its `else` block `otherwise`; in an `else if` chain whose middle condition is an `if
  let`, that condition's `otherwise` is the rest of the chain, lowered as an `if` (or a further `LoweredMatch`) in its
  own block. A `match` used as a value follows design 7.5 rule 7: a value of one scalar's type is the value of each
  arm's block, stored into one result local; a compound value gets one result local per scalar; either way each arm
  that completes normally ends with the assignment into the result locals, an arm of type `never` gets none, and the
  whole becomes the value block `{ let $r… = neutral; LoweredMatch; $r }`. The same result locals are written on
  every path, so the stack map frames agree at the end label. An arm that cannot complete normally (`never`, or a
  placeholder) gets no assignment; when no arm completes, the `match` gets no result locals and is lowered to its
  statement form (`Completion.asStatement`), as rule 7 says for `if`.
- `if` values with an `if let` condition: an `IfValue` any of whose conditions is a `PatternMatch` is lowered like a
  `match` value, with result locals even for a single scalar's type, the `else if` chain after the `if let` included
  in its `otherwise`. (M3's `NonNullMatch` and `ResultMatch` conditions keep their M3 lowering until step 20.)
- Scrutinees and guards that cannot complete normally: a scrutinee that cannot complete (`match ({ return 1; x }) {
  ... }`, `if let t = ({ return 1; s })`) replaces the whole `LoweredMatch`, and for an `if let` the rest of its
  `else if` chain, by the scrutinee's statement form, as `Completion.conditionAsElse` does for M1 conditions. A guard
  that cannot complete: each leaf of its arm becomes the guard's statement form (no test, no `otherwise` from that
  leaf), and the arm's body is not emitted, since only its leaves reach it.
- A `match` **statement** arm whose value is a compound non-call (`Outcome.Hit => Outcome.Miss`, allowed until step
  21's statement rule): its trailing value is lowered as one discarded expression statement per scalar, each of
  which is pure or a call (whose registers are read), so nothing is left on the stack.
- `Completion` and `LoweringInvariantTest`'s walker learn `LoweredMatch`: an arm of type `never` (a `return`, a
  `break`, a trap) must end in a statement that does not complete, and is never followed by a result assignment.
- `internal.codegen.MatchEmitter` (new): emits a tree: `TagSwitch` as a `tableswitch` over the tags present, its
  `otherwise` as the default, or the last case when it has none (a tree may be thousands of nodes deep, amendment 15,
  so the emitter walks it with its own stack); `IntSwitch` as a `tableswitch` when javac's cost rule prefers it
  (`tableCost = 4 + (high - low + 1) + 3 * 3` against `lookupCost = 3 + 2 * n + 3 * n`, table when `tableCost <=
  lookupCost`), else a `lookupswitch`; `IntRangeTest` as comparisons at the bounds (the builder already orders
  them as a binary search); `BoolTest` as `ifeq`; `NullTest` as `ifnull`. Each leaf stores its bindings (the same
  locals on every path) and jumps to its arm's label; arm bodies are emitted once each, then jump to the end label;
  a `GuardLeaf` evaluates the guard and on `false` continues with `otherwise`; each guard is emitted once, the
  leaves that share it dispatching back by index (amendment 16). `TypeTest`, `EnumTest`, float and string nodes
  throw `IllegalStateException` (step 17, and step 18 for float and string); no test of this step has such a
  pattern.
- Lowered completion (amendment 16): the lowering judges completion from what it keeps (`Completion.endsNormally`,
  `LoopJumps`), since left-out arms may hold the only `break` or the only way to the end.
- `ModuleSizeCheck`: counts tree nodes with the weights of amendment 16.
- `internal.runtime.RuntimeWarmUp`: the module text gains a sum type `match` (`tableswitch`), an `i32` `match` with a
  `lookupswitch` and ranges, a compound `match` value, and an `if let` with a struct pattern;
  `ClassInitialisationProbe` runs each deep in its recursion.

**Tests.**

- `internal.codegen.MatchBytecodeTest` (new): `tableswitch` on tags; `lookupswitch` for sparse literals and
  `tableswitch` for dense ones; no `invokedynamic`; a complete `match` has no default path (no `athrow`, no
  unreachable code); arm bodies emitted once.
- `LowererTest`: a compound `match` value (result locals, no assignment in a `never` arm); an `if let` in the middle
  of an `else if` chain. An `if let` value (result locals for an `i32`); a `match` none of whose arms completes.
- `LoweringInvariantTest`: new sources for a `match` and an `if let` value whose scrutinee, guard or arms cannot
  complete (`match ({ return 1; x }) { _ => 2 }`, `match x { _ if { return 1; true } => 2, _ => 3 }`).
- `NoAllocationTest`: `match` code, compound `match` values included.
- `ScriptStacksTest`: a trap in an arm reports the arm's line.
- Scripts: every file of steps 10–13 that is valid without Java type, Java enum, `f32` or `string` patterns loses its
  auxiliary error and its expectations become run expectations. New runnable files: `match/`: `matchValue`,
  `matchStatement`, `armOrder` (the first matching arm runs), `guardsInOrder` (side effects print in arm order, only for
  matched patterns), `guardFallsThrough`, `blockArmBody`, `armSeparators`, `matchInHeadExpression`, `neverArm` (`Err(_)
  => { return 0; }`, 3.5), `scrutineeOnce` (a scrutinee with a side effect runs once), `varScrutineeChangedInGuard`,
  `nestedSumTypes`. `enums/matchProducesVariant` (`let next = match ai { ... }` producing a variant),
  `structs/matchProducesStruct`, `options/ifValueReturned` (`return if c { Some(1) } else { None };`). `patterns/`: one
  file per row of 4.2 except Java types, Java enums, `f32` and `string`: `wildcard`, `binding`,
  `bindingShadowsParameter` (W0001), `intLiteral`, `negativeLiteral`, `minI32Literal`, `numericConstantPattern`
  (`i32.max`), `intRange`, `intRangeInclusive`, `boolLiteral`, `nullPattern`, `structPattern`, `structPatternRest`,
  `fieldShorthand`, `qualifiedVariant`, `bareVariant`, `positionalVariant`, `someNone`, `okErr`, `okUnit` (`Ok()`),
  `alternatives`, `nestedAlternativesLazy` (a struct of `true | false` fields), `nullAtTop` (a name on `Hero?` matches
  only non-null), `nullInside` (`Some(h)` on `Option<Hero?>` binds `null`), `bindingCopiesStruct`. `iflet/`:
  `ifLetStruct`, `ifLetVariant`, `ifLetLiteral`, `ifLetElse`, `ifLetBindingsScope`, `ifLetInElseIfChain`,
  `ifLetOnScriptResult` (stored `Result` matched). `iflet/ifLetValue` (`let v = if let Some(x) = o { x } else { 0 };`),
  `iflet/ifLetValueInElseIfChain`. `match/matchStatementVariantArm` (an arm value `Outcome.Miss` in a `match`
  statement). `match/neverScrutinee` (`match ({ return 1; x }) { ... }` in a function: W0002 where M1 reports it; runs
  and returns 1). `snippets/matchInSnippet` (a snippet whose value is a `match` over an `i32` global). `java/results/
  okErrAreNotExpressions`: the run part of 13.3 (a typed `Ok` stored and matched).

**Documents.** Suite README: `iflet/`.

### Step 17 — Match compilation: Java types and enums (about 800 lines)

**Goal.** Compile type tests and Java enum tests, with their warm-up paths, and run the `java/patterns/` scripts.

**Design:** 7.7 (type and enum rows), 4.6 (the worked example), 10.4. **Read:** `docs/design/03-05-emitter.md`,
`05-15-declared-java-classes.md`.

**Classes.**

- `MatchEmitter`: `TypeTest` as `instanceof` + `ifeq`, the binding stored after a `checkcast`; on a class column, once
  the earlier tests leave one uncovered cell, it is taken without a test (the tree already says so); `EnumTest` as
  `getstatic` + `if_acmpne`.
- `internal.runtime.RuntimeWarmUp`: the module text gains a type-pattern `match` and a Java enum `match`;
  `ClassInitialisationProbe` runs each deep in its recursion. `WarmUpTarget` gains nested types that the warm-up
  engine declares as it declares `WarmUpTarget` (through `ApiAccess`'s `declareRuntimeSupportClass`): a sealed
  interface `Shape` permitting the final classes `Round` and `Flat`, a static `shape(int)` returning one or the
  other, and an enum `Mode { ON, OFF }` with a static `mode(int)`. The type match tests `Round r` then `Flat f` (an
  `instanceof`, then the last cell taken without a test).

**Tests.**

- `MatchBytecodeTest`: `instanceof` and `checkcast` for a type pattern; the last cell without a test; `getstatic`
  for an enum constant.
- `RuntimeWarmUpTest`, `WarmUpCoverageTest`: the new types and paths.
- Scripts: the files of steps 11–14 with Java type or enum patterns lose their auxiliary error (`allPermittedDeclared`,
  `nullOrTypeCovers` included). `patterns/`: `typePattern`, `typePatternBinding`, `enumConstantPattern`,
  `typeTestInside` (`Some(Hero h)`). `match/tokenWithRoot`. `java/patterns/`: `typePatterns`, `workedExample` (4.6's
  example on `Entity`, `Hero`, `Named`), `sealedInterface`, `sealedWithUndeclared`, `nonAbstractSealedRoot`,
  `enumWithHiddenConstant`, `nullArm`.

**Documents.** Suite README: `java/patterns/`.

### Step 18 — `f32` and `string` patterns (about 900 lines)

**Goal.** Compile `f32` and `string` tests with the identity rule, NaN and zeros (design 4.7), the string hash switch
and string ranges, adding the support member `Floats.identical` and the allowlist entry for `String.hashCode`.

**Design:** 7.7 (the `f32` and `string` rows), 4.7, 10.1, 10.2, 10.4. **Read:**
`docs/design/05-04-compiler-runtime-allowlist.md`, `docs/language/06-expressions.md` (6.3).

**Classes.**

- `internal.runtime.support.Floats` (new, public final, private constructor): `identical(float, float)`, which is
  `Float.floatToIntBits(a) == Float.floatToIntBits(b)` (every NaN identical to every NaN, `0.0` not identical to
  `-0.0`: the identity rule of `docs/language/06-expressions.md` 6.3).
- `CompilerRuntime`: `FLOATS_IDENTICAL` and `STRING_HASH_CODE` (`String.hashCode()I`) runtime members.
- `RuntimeWarmUp`: direct calls of `Floats.identical` on the equal, unequal and NaN paths and of `"".hashCode()`; the
  module text gains an `f32` match with `0.0`, `-0.0`, `f32.nan` and a range, and a `string` match with three
  literals (hash switch) and a range; `ClassInitialisationProbe` runs both deep.
- `MatchEmitter`, through the new `ValueTestEmitter` (amendment 18): `Equals` as `fcmpl` + `ifne`; `Identical`
  (`0.0`, `-0.0`) as a `Floats.identical` call; `IsNaN` as `fload x; fload x; fcmpl; ifeq no` (the value not equal
  to itself); `InRange` comparing the value with each bound, `fcmpl` + `iflt` at the lower bound and `fcmpg` + `ifgt`
  (`ifge` when exclusive) at the upper bound, so that NaN fails both; `StringSwitch` with up to two cases as a
  `String.equals` chain, more as `hashCode` + `lookupswitch` then `String.equals` per bucket in case order;
  `StringRangeTest` with `compareTo` at each bound. A `string?` scrutinee is null-tested first by the tree (the
  builder already places the `NullTest`).
- `ModuleSizeCheck`: the code of string switches and string range tests, and the pool entries and string bytes of
  `f32` and `string` patterns (amendment 18).

**Tests.**

- `MatchBytecodeTest`: the hash switch (`hashCode`, `lookupswitch`, `equals` per bucket) for three literals and an
  `equals` chain for two; `Floats.identical` only for zero literals.
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `SandboxAuditTest`: the new members.
- Scripts `match/`: `nanMatchesNan`, `zeroDoesNotMatchNegativeZero`, `negativeZeroLiteral`, `floatRangeExcludesNan`,
  `floatRangeContainsNegativeZero`, `infinityPattern`, `nanFieldInStructPattern` (`vec2`-like struct with `f32.nan`
  field matches while `p == p` is false, 4.7), `stringLiterals` (three literals), `stringLiteralsTwo`, `stringRange`,
  `nullableStringLiteral` (`string?` with `null` and literals), `stringBindingOnNullable` (`string s`), `hashCollision`
  (`"Aa"` and `"BB"`, which share a hash code). Files of steps 10–13 with `f32` or `string` patterns lose their
  auxiliary error.

**Documents.** `docs/design` unchanged until step 38; Suite README unchanged.

### Step 19 — Spilling (about 1,300 lines)

**Goal.** Implement the spilling algorithm of design 7.5, so that every needy node runs on an empty operand stack, and
retire E0249 and the binder's empty-stack rule. M3's `if let` forms over mapped calls are the needy calls of this step
(step 20 adds `match` and every pattern), with loops in value blocks.

**Design:** 7.5 (needy and pure nodes, rule 8, the spilling algorithm and its emitter sites, the examples), 3.3
(E0249 retired). **Read:** `docs/design/03-04-lowering.md`, `03-05-emitter.md` (3.5, the loop caveat).

**Classes.**

- `internal.lowering.Spiller` (new), run by `Lowerer` last, over every function body, module initialiser and
  snippet: `lower(statement) -> List<BoundStatement>` and `spill(expression, top) -> Spilled(List<BoundStatement>
  statements, BoundExpression residual)` as 7.5 specifies, with `spillOperands` over the operands **in emission
  order**, including what the emitter pushes first at its six sites (`JavaEmitter.emitNew`, five-or-more-part
  interpolation in `ExpressionEmitter.emitStringArray`, `PrintEmitter`, random functions, `VariableEmitter`'s module and
  global stores, `JavaEmitter.emitFieldStore`). A receiver that is not pure is spilled like an operand. A module
  variable's *declaration* is not one of them: its initialiser runs in its own method, on an empty stack, and what it
  spills stays in it as a value block (amendment 19). Needy nodes: a `JavaCall` or `JavaNew` with mapped exceptions,
  the `ResultMatch` condition holding one, and every loop. Evaluation points: later `if` conditions (the chain split
  of 7.5, made only when the later condition spills statements), the right operand of `&&`/`||` (rewritten as an
  `if` when it holds a needy node), branch and arm bodies, guards (the guard block `{ P_g; r_g }` stays at its leaf:
  it replaces the guard in `LoweredMatch.guards`), and loop conditions (a loop whose condition holds a needy node
  becomes `Loop` with `{ P_c; if !r_c { break; } body }`).
- `Purity` (step 4) is reused; hidden `let`s carry the original spans. The value blocks of design 7.5 rule 7 (result
  locals, steps 5 and 16) are spilled like any other: a branch's result assignment is the last statement of that
  branch's evaluation point, and the control node inside the value block is a statement on an empty stack.
- `internal.semantics`: `BindingContext.withStackEmpty`/`stackEmpty` and the E0249 check are removed; E0249's constant
  is removed and moves to "Retired codes".
- `ModuleSizeCheck` weighs the lowered tree after spilling, as today.

**Tests.**

- `internal.lowering.SpillingTest` (new): compiles small modules through the internal compiler, (a) walks each lowered
  tree with a stack-depth walker asserting that every needy node is a `top` position (the whole initialiser of a hidden
  `let`, a statement value, a first condition, a scrutinee or a guard block's value), and (b) runs the module through
  the public API with fixture calls that print, checking order and counts: one case per emitter site, per evaluation
  point (a later `else if` condition, a loop condition with `continue`, a guard, the right operand of `&&` and of `||`,
  a branch value), pure operands left in place (no hidden local for a literal or a `let` read), and the design's five
  examples with `if let` in place of `match`. A compound `if` value whose branch holds an `if let` over a mapped call,
  as an argument (result locals and spilling together).
- `LoweringInvariantTest`: its walker learns the new lowered nodes and checks that no `ResultMatch` sits under a
  pending operand.
- `ResultBytecodeTest`: the handler of a nested `if let` starts with an empty stack.
- Scripts `java/results/` (each a run with printed side effects): `spillUnderNew` (`new Counter(if let Ok(n) =
  Quests.parse("3") { n } else { 0 })`), `spillAfterEarlierArgument` (`probe.receiveBoth(first(), if let Ok(q) =
  quests.find("dragon") { q } else { "none" })`, where `first()` prints before the call runs),
  `spillInFivePartInterpolation`, `spillInFieldStore` (`settings.title = if let Ok(q) = ... `), `spillInElseIf`,
  `spillInLoopCondition` (with `continue`), `spillInRightOperandOfAnd`, `spillInRightOperandOfOr`, `spillInBranchValue`,
  `spillReceiver` (a receiver that is a call). `loops/loopInValueBlockOperand` (`print(1 + { var i = 0; while i < 3 {
  i += 1; } i })`).
- Changed (13.3): `java/results/nestedResultIfLet` (every position runs and prints its value; header comment),
  `java/results/allowedPositions` and `allowedPositionsInLoops` (header comments no longer speak of an empty stack).
  Every other E0249 file becomes a run, `match/ifLetInMatchArmOperand` (step 11) included (the agent lists them with
  `grep -rl E0249`).

**Documents.** `docs/DIAGNOSTICS.md`: E0249 moves to "Retired codes" (retired in milestone 4: spilling places the call
on an empty stack).

### Step 20 — Mapped calls as `Result` values in `match` and `if let` (about 1,100 lines)

**Goal.** Materialise a mapped Java call into a `Result`'s scalars without allocation (design 7.8), compile `match` and
every `if let` pattern over mapped calls with it (the E0246 files `java/results/matchOnMappedCall` and
`java/results/ifLetPatternOnMappedCall` now run), replace M3's special nodes and emission, and retire E0246.

**Design:** 7.8, 3.3 ("E0246 is retired"), 4.3 (M3's forms keep their meaning), 10.4. **Read:**
`docs/design/03-05-emitter.md`, `05-06-traps.md`, `docs/language/10-java-integration.md` (10.7).

**Classes.**

- `internal.lowering.ResultMaterialisation` (new), part of the lowering walk (pipeline section): a mapped call whose
  value is used (a scrutinee, here) is lowered to the value block `{ MaterialisedCall(call, $r…); $r }`, where the
  lowered-only statement `MaterialisedCall(BoundExpression call, List<LocalVariable> targets, boolean errorRead,
  SourceSpan span)` stores the `Result`'s scalars into the hidden locals `$r…`; the error only when the decision tree
  tests or binds it (amendment 20). The Spiller (step 19) treats a `MaterialisedCall` as its needy
  node and moves it out of value blocks to its evaluation point, so it always runs on an empty stack.
- `internal.codegen.JavaEmitter.emitMaterialised` (new): 7.8's sequence. Normal path: `checkReturned` on a non-null
  reference result, then stores of the value's slots, `0`/`0.0f`/`null` into the error's slots, tag `0`; handler:
  `ExceptionMapping.matches`, `checkcast` to the error class, store, zeros into the value's slots, tag `1`; else
  `JavaBoundary.trap` and `athrow`. A void method stores only the tag and the error slot. The mapped range covers the
  invoke instruction only.
- `internal.semantics`: `IfConditionBinder` binds M3's four forms as `PatternMatch` (a name on `T?` is a top-level
  non-null binding; `Ok(p)`/`Err(p)` are `Variant` patterns). `BoundCondition.NonNullMatch` and `ResultMatch` are
  removed, with `ControlFlowEmitter.emitResultArm` and `emitNonNullArm`; the spiller's needy node is the
  `MaterialisedCall`. `MatchBinder` accepts a mapped call as a scrutinee (E0248 does not apply there: "Interim
  rules"), and `IfConditionBinder` any pattern over one. `PatternAnalysis` drops its `NonNullMatch` and `ResultMatch`
  cases. E0246's constant is removed.
- Fixture `Quests` gains `lookup(string) -> string?` (`@Nullable`): `quest NAME` for a non-empty name, `null` for
  `nobody`, `RuleException` for `king`, `NotFoundException` for `""`, mapped like `find`. README row updated.
- `RuntimeWarmUp`: the module text matches `target.parse(text)` (an existing mapped call) with `Ok(n)` and `Err(e)`
  arms, run on both paths; `ClassInitialisationProbe` runs both deep.

**Tests.**

- `ResultBytecodeTest`: 7.8's listing for `if let` and `match` (stores on both paths, one join, the mapped range on the
  invoke only, no `new`).
- `BoundConditionTest`: deleted with the removed nodes (it only tested `ResultMatch`'s constructor); `LowererTest` tests
  the `MaterialisedCall` (amendment 20).
- `EmitterTest` (the `if let` chains around line 164) and `ModuleSizeCheckTest`: M3's `if let` forms are now
  `PatternMatch`es lowered as in step 16 (an `if let` value with a result local), so the bytecode shapes and weights
  they assert may change; each changed expectation is checked against design 7.7 and 7.11, not copied from the new
  output. `LoweringInvariantTest`: its `if let t = ({ return 1; s })` cases now go through step 16's rule for
  scrutinees that cannot complete, and must still pass unchanged.
- `NoAllocationTest`: a mapped call matched on its `Ok` path.
- Scripts `java/results/`: `matchOnMappedCall` (step 12's E0246 file, now a run of both outcomes), `bothOutcomes`,
  `matchMappedConstructor` (`match new Quests(0) { ... }`), `voidMappedCall` (`match quests.launch(0) { Ok() => ...,
  Err(e) => ... }`), `okBindsNull` (`if let Ok(x) = quests.lookup("nobody")` binds `null`; `Ok(null)` in a `match`),
  `unmappedExceptionStillTraps`, `ifLetPatternOnMappedCall` (step 12's E0246 file, now a run), `matchInGuard`
  (spilling: a `match` over a mapped call in a guard), `matchAsOperand` (7.5's first example).
- M3's `java/iflet` and `java/results` files run unchanged (4.3).

**Documents.** `docs/DIAGNOSTICS.md`: E0246 moves to "Retired codes". Suite README: the `Quests` row.

### Step 21 — `Result` values, the statement rule, E0248 and W0006 (about 1,200 lines)

**Goal.** Make mapped calls ordinary expressions of type `Result` in every position, narrow E0248 to discarding,
extend the statement rule to every discarded value, add W0006 and `let _`.

**Design:** 3.3 (all of it), 4.4 (arm values of statements), 13.3 (the `java/results` files). **Read:**
`docs/language/07-statements.md`, `10-java-integration.md` (10.7).

**Classes.**

- `internal.semantics`:
  - `MappedCalls`/`ExpressionBinder`: a mapped call is a value of type `Result<T, E>` anywhere (stored, passed,
    returned, compared, an operand). `ResultMaterialisation` (step 20) lowers it in every position to its value block,
    and the Spiller moves each `MaterialisedCall` to its evaluation point (pipeline section).
  - `StatementRule` (new), applied to an expression statement, the trailing expression of a block used as a
    statement, and the bodies of arms and branches of an `if` or `match` used as a statement: only a call (`new`
    included), a block, an `if` or a `match` is allowed, else E0206 (`expression result is unused`), constructions
    included. A call there whose type is a `Result` is E0248, template `the result of '%s' is discarded; it can fail
    with %s`: for a Java call the mapped exception classes' simple names in mapping order joined by `, ` with ` or `
    before the last (M3's form); for a script function, method or operator the error type in quotes (`'string'`). A
    call whose type only contains a `Result` is not reported.
    At the end of the body of a function that returns a value, a discarded `Result` is deferred like an unused value
    (amendment 21). The constant of E0248 becomes `RESULT_DISCARDED`.
    Before changing the rule, the agent lists the suite files whose `if` or block statements end in a value that is
    not a call, a block or an `if` (M3 accepted those), and adapts each one as a 13.3 change in this commit, or
    records an amendment if the rule would reject a program the design means to accept.
  - `let _ = expression;` (the parser accepts `_` as the name of a `let`, not of a `var`, without a type annotation,
    as the syntax node `Statement.DiscardStatement`): binds the expression and discards it, any value, no E0206 or
    E0248; bound as `BoundStatement.Discard(BoundExpression value, SourceSpan span)`, which shares the family
    `BoundStatement.Discarding` with `ExpressionStatement` (amendment 21), lowered as an expression statement whose
    registers are all read; a mapped call there goes through `ResultMaterialisation` (its `MaterialisedCall` with the
    scalars dropped), so a mapped exception is discarded with the rest, never a trap.
  - `UnreadResultWarning` (new, a pass like `UnreachableWarning`): a `let` or `var` local of a `Result` type that no
    expression reads (assignments are not reads; a read in unreachable code is) is W0006 on its name.
- `docs`-visible messages: E0248's new template.

**Diagnostics:** W0006; E0206 and E0248 changed.

**Tests.**

- `CheckerTest`: the statement rule per position; W0006 rules.
- Scripts `results/`: `discardedJavaCall` (E0248), `discardedScriptCall` (E0248 with `'string'`),
  `discardedInTrailingExpression` (E0248), `discardedInMatchArm` (E0248), `discardedInIfBranch` (E0248),
  `nonCallArmValue` (E0206 on both arms of `match c { true => 1 + 2, false => 0 }`), `constructionAsStatement`
  (E0206: `Some(q.find(x));`), `variantAsStatement` (E0206), `structAsStatement` (E0206), `callContainingResult`
  (a call returning a struct with a `Result` field as a statement: no diagnostic, runs), `unreadResult` (W0006),
  `assignedButUnread` (W0006), `readInUnreachableCode` (no W0006), `letUnderscore` (`let _ = quests.find("king");`
  runs), `storeAndMatchLater`, `passMappedResult` (to a script function taking a `Result`), `returnMappedResult`,
  `compareMappedResult` (`quests.find("dragon") == Ok("the dragon's lair")`).
- Changed (13.3): `java/results/resultNotMatched` (as 13.3 states, with W0006 on a local moved into a function,
  E0205, E0230, E0202, E0210 lines; header comment), `java/results/constructorResultNotMatched` (W0006 on a local moved
  into a function and a new discard `new Quests(1);` E0248; header comment),
  `java/results/resultNotMatchedNamesEveryException` (a discard statement with the new message).

**Documents.** `docs/DIAGNOSTICS.md`: W0006; E0206's extended positions; E0248's new message and meaning.

### Step 22 — Operator definitions (about 1,200 lines)

**Goal.** Operators on structs and sum types (design 5): declarations, checks, resolution, derived comparisons and
compound assignment.

**Design:** 5, 7.10. **Read:** `docs/language/05-declarations.md` (5.7), `06-expressions.md`.

**Classes.**

- `internal.syntax`: `OperatorDeclaration(TokenKind operator, SourceSpan operatorSpan, List<FunctionDeclaration
  .Parameter> parameters, @Nullable TypeSyntax returnType, Block body, boolean broken, SourceSpan span)` in struct and
  enum bodies (amendment 22), with the grammar of `docs/language/05-declarations.md` 5.7 (`operator +(self, other:
  Money) -> Money { ... }`).
- `internal.semantics`:
  - `TypeDeclarationBinder`: E0265 for a wrong count (`operator '+' takes two parameters`; `-` takes `one or two
    parameters`; the same for `*`, `/`, `%`, `<` as for `+`); E0264 when no parameter is `self` or of the declaring
    type (`operator '*' of 'Meters' needs a parameter of type 'Meters'`); E0266 when `<` does not return `bool`; E0214
    for two definitions of one operator with the same parameter types; E0113 for a second `self`. An operator is a
    `FunctionSymbol` with the owner, named `T$operator$name$k` (`add`, `subtract`, `multiply`, `divide`, `remainder`,
    `negate`, `less`; `k` its index among the type's operator definitions).
  - `OperatorResolver` (new): for `a op b` with a struct or sum type operand (amendment 22: malformed definitions), the
    candidates are the definitions of `op` in each operand type's body whose parameter types equal the operand types
    (assignability only for Java class parameters); one is called, none is E0202, two is E0267 (`'a * b' is ambiguous:
    both 'Meters' and 'Ratio' define it`, the operator shown with the operands' source text). Unary `-` resolves in its
    operand's type. `a > b`, `a <= b`, `a >= b` derive from `<` (5), with both operands evaluated left to right (the
    lowering below). `a op= b` is design 5's compound assignment (below).
  - `BoundExpression.Invocation` gains `OperatorCall(FunctionSymbol operator, BoundExpression left, BoundExpression
    right, boolean swapped, boolean negated, Type type, SourceSpan span)` and `UnaryOperatorCall(FunctionSymbol
    operator, BoundExpression operand, Type type, SourceSpan span)`, created by `OperatorResolver`. `left` and `right`
    stay in source order; `swapped` says that the call takes them as `(right, left)` (`a > b` is `b < a`), `negated`
    that the result is negated (`a >= b` is `!(a < b)`).
  - Compound assignment (design 5): `AssignmentBinder.bindCompound` first tries `OperatorTable.resolveBinary` as today;
    when the place's or the value's type is a struct or sum type, it resolves through `OperatorResolver` instead, and
    the result type must equal the place's type (otherwise E0202 on the operator, as `bindCompound` reports today:
    design 5). The four existing compound nodes carry a `BoundBinaryOperator` and stay for scalar operators. For a user
    operator the bound form is a `BoundStatement.BlockStatement` of a block that (1) stores the receiver the place is
    reached through, when there is one, into a hidden `let` local, then (2) assigns the place, rewritten to go through
    that local, the value `OperatorCall(operator, read of the place, v, false, false, type, span)`: the receiver is
    evaluated once, then the place is read, then `v` is evaluated, as for scalar compound assignment. A place of a type
    with user operators is a local, a field of one or a module variable (Java fields and globals hold records, whose
    structs have no operators), so step (1) is empty there, and the bound form is then the plain assignment, without a
    block (amendment 22); a field of a Java object whose class a struct's operator takes already builds the block. Step
    23 reuses the form with a `VectorOperation`, and steps 28 and 33 reach the Java-field and global places of records.
- `internal.lowering`: an `OperatorCall` becomes a `Call` of the operator; when `swapped`, both operands are first
  stored into hidden locals in source order (a value block), so that they are evaluated left to right, then the call
  takes them swapped (only the impure scalars are stored, with `ScalarOperands`); when `negated`, the call is wrapped
  in `!`. Compound operands are expanded as for any call. An operation calling an operator definition is not a call
  for the statement rule (E0206 as a statement, amendment 22).
- `ScriptStacks`: `T$operator$multiply$0` shows as `T.operator *`.
- `RuntimeWarmUp`: the module's struct gains a `+` operator used in the warm-up and deep in the probe.

**Diagnostics:** E0264, E0265, E0266, E0267.

**Tests.**

- `ParserTest`, `CheckerTest` (resolution), `ScriptStacksTest` (an operator frame).
- Scripts `operators/`: `binaryOperator`, `unaryMinus`, `operatorOnEnum`, `scalarOnLeft` (`2.0 * meters` with `operator
  *(factor: f32, self) -> Meters`: `self` may be either parameter of an operator), `derivedComparisons` (all four,
  operands evaluated left to right, printed), `compoundAssignment` (on a local, a field `p.cost += m`, and a module
  variable; the right operand is a call that prints, once), `compoundAssignmentWrongType` (E0202 on `*=` when the result
  is not the place's type), `recursiveOperator`, `operatorTrap` (a division by zero in an operator: the frame
  `Money.operator /`), `wrongParameterCount` (E0265), `unaryWrongCount` (E0265 for `-` with three), `noOwnType` (E0264),
  `lessNotBool` (E0266), `ambiguousOperator` (E0267), `duplicateOperator` (E0214), `secondSelf` (E0113),
  `undefinedOperator` (E0202), `noneAsOperatorOperand` (E0262).

**Documents.** `docs/DIAGNOSTICS.md`: E0264–E0267. Suite README: `operators/`.


### Step 23 — Vectors: types, construction, component-wise operations, text form, patterns (about 1,100 lines)

**Goal.** The built-in structs `vec2`, `vec3`, `vec4` and `quat`, their constructions, the component-wise operations
of design 6.1 expanded inline, their text form and patterns. The geometric operations (`dot` to `slerp`) are step 24.

**Design:** 6 (6.1's component-wise rows, 6.2 for those rows), 7.9, 10.4. **Read:**
`docs/language/14-standard-library.md` (14.3, 14.4), `docs/design/05-14-determinism.md`.

**Classes.**

- `internal.semantics.BuiltinStructs` (new): the four `StructSymbol`s (`BuiltInOrigin`, `f32` fields `x`, `y`, `z`,
  `w` as applicable), each with `toString` behaviour built in. `PredeclaredNames`: the four names are available types.
  `vec3(x, y, z)` is a construction (a call form only for these four), `vec3 { ... }` too; constants as 1.8.
- `BoundExpression.Compound` gains `VectorOperation(VectorOperator operator, List<BoundExpression> operands, Type
  type, SourceSpan span)`, with `VectorOperator` one constant per row of 6.1 (`ADD`, `SUBTRACT`, `MULTIPLY`, `DIVIDE`,
  `SCALE`, `SCALE_LEFT`, `DIVIDE_SCALAR`, `NEGATE`, `DOT`, `CROSS`, `LENGTH_SQUARED`, `LENGTH`, `NORMALIZED`,
  `DISTANCE`, `LERP`, `FROM_AXIS_ANGLE`, `QUAT_MULTIPLY`, `CONJUGATE`, `ROTATE`, `SLERP`, and `TEXT_FORM` for the
  text form, amendment 23); this step binds the operators (`ADD` to `NEGATE`, resolved by `VectorOperators`), and
  the method names of step 24 stay E0230 until then, as `q * r` stays E0202. `%`, `<` and `s / a` stay
  E0202; operators cannot be defined on these types (they have no body).
- `internal.lowering.VectorLowering` (new): each component-wise operation expands inline into `f32` scalar
  expressions following 6.2 **literally** (operation order and association as written there).
- The text form (`vec3(1.0, 2.0, 3.0)`, `quat(...)`) lowers to an interpolation with 6.10's `f32` forms, so `print`,
  `string(...)` and interpolation work.
- `PatternBinder`: `vec2(0.0, y)` as a pattern is E0278 (`'vec2' is a struct; write 'vec2 { ... }'`); struct patterns
  on vectors work as for any struct.
- Compound assignment on vectors (design 6.1): `+=`, `-=`, `*=`, `/=` with a vector or `f32` right operand, wherever
  6.1's operator gives the place's type, bound as step 22's form (amendment 22: a plain assignment) with a
  `VectorOperation` in place of the `OperatorCall`, on a local, a field of one, and a module variable (Java fields: step 28; globals: step 33).
- `RuntimeWarmUp` module text: vector construction and arithmetic, printed; probe deep paths.

**Diagnostics:** E0278 (struct form); E0237 changed (no longer for the vector names).

**Tests.**

- `LowererTest`: the inline expansion of `+` and `scale` in 6.2's order.
- `NoAllocationTest`: vector code.
- Scripts `vectors/`: `add`, `subtract`, `componentMultiply`, `componentDivide`, `scale`, `scaleLeft`, `divideScalar`,
  `negate`, `negateQuat`, `printVectors` (exact text forms), `fieldPlace` (`v.x += 1.0`), `compoundAssignment`
  (`position += velocity` on a local, `body.position *= 2.0` on a field, `-=` and `/=` on a module variable),
  `compoundAssignmentWrongType` (`s *= v` with `s` an `f32`: E0202), `vectorEquality` (IEEE), `vectorConstant`,
  `vectorPattern` (`vec2 { x: 0.0, .. }`), `vectorPositionalPattern` (E0278), `remainderUndefined` (E0202),
  `lessUndefined` (E0202), `scalarDividedByVector` (E0202), `vectorInStruct`. `snippets/constructionInSnippet` (a
  snippet `vec3(1.0, 2.0, 3.0).x` with `// snippet: f32`).
- Changed (13.3): `names/laterTypeName` (`let v: vec2 = 1;` is E0210).

**Documents.** `docs/DIAGNOSTICS.md`: E0278's struct form, E0237's list. Suite README: `vectors/`.

### Step 24 — Vector methods and `VectorMath` (about 1,100 lines)

**Goal.** The geometric operations of design 6.1, `dot` to `slerp`, bit-exact: inline where 6.2 allows, through the
support class `VectorMath` for `normalized`; `slerp` lowered from its definition (amendment 24).

**Design:** 6.1, 6.2, 7.9, 10.1, 10.2, 10.4. **Read:** `docs/language/14-standard-library.md` (14.4),
`docs/design/05-04-compiler-runtime-allowlist.md`, `05-14-determinism.md`.

**Classes.**

- `MemberResolver`: the methods of 6.1 on the four types bind as `VectorOperation`s (`DOT` to `SLERP`). `q * r` on
  two `quat` binds as `QUAT_MULTIPLY` in `VectorOperators.resolveBinary` (and so in compound assignment).
  `quat.fromAxisAngle(axis, angle)` is a call on the type name `quat`: `MemberResolver` binds it, the one static
  member of a vector type, as `FROM_AXIS_ANGLE` (not E0231, which other members named through a type still give).
- `VectorLowering`: every operation except `normalized` and `slerp` expands inline into `f32` scalar expressions
  following 6.2 literally, using `DeterministicMath.sqrt`, `sin`, `cos` and `acos` calls as `math.*` already do.
  `normalized` calls `VectorMath` with the registers first and reads the registers after, like a script function
  (a `BuiltinFunction.CompoundHelper`). `slerp` is lowered from 6.2's definition by `SlerpLowering`: `if` values
  for the sign flip and the choice of path, `normalized` of the `lerp` on the linear path (amendment 24).
- `internal.runtime.support.VectorMath` (new, public final): `normalized2(ReturnRegisters, float, float)`,
  `normalized3(ReturnRegisters, float, float, float)`, `normalized4(ReturnRegisters, float, float, float, float)` (also
  used for `quat`), each returning the first component and writing the others to float registers 0.. in order (no
  `slerp`: amendment 24). Runtime members in `CompilerRuntime`; `RuntimeWarmUp` calls each directly on both branches
  (zero and non-zero length), and its module text runs `slerp` on its four paths (`d > 0.9995` and not, `d < 0.0` and
  not).
- `testsuite.RegisterDiscipline`: `VectorMath`'s methods are listed as compound-returning support methods (step 5).
- `RuntimeWarmUp` module text: `normalized`, `slerp`, `dot`, `cross`; probe deep paths.

**Tests.**

- `internal.runtime.VectorMathTest` (new):
  - **Golden bits:** for every operation of 6.2, expected results as `Float.floatToRawIntBits` constants written in
    the test, computed once by a separate transcription of 6.2's formulas (`float` arithmetic cast at each step,
    `StrictMath` for `sqrt`, `sin`, `cos`, `acos` as `DeterministicMath` does) and pasted in, never by running
    `VectorMath`, on inputs chosen so that any other association and a fused
    multiply-add give different bits (for a three-term sum, components such as `1e8f`, `1.0f`, `-1e8f`, where `(p + q)
    + r` and `p + (q + r)` differ; for products, inputs where `Math.fma` differs from the rounded product and sum),
    plus zero, infinite and NaN components and `slerp` on both branches. `VectorMath` (for `normalized`) and scripts
    through the public API must give exactly those bits; a NaN only needs to be a NaN.
  - **Bytecode scan:** `VectorMath.class`, read with the Class-File API, calls only methods of `DeterministicMath` and
    `ReturnRegisters` (no `Math`, no `StrictMath`, no `fma`).
- `NoAllocationTest`: the methods.
- `RegisterDisciplineTest`: a `VectorMath` call followed by its register reads passes; an instruction between them
  fails.
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `SandboxAuditTest`: the new members.
- Scripts `vectors/`: one file per method row of 6.1 with exact printed results: `dot`, `cross`, `lengthSquared`,
  `length`, `lengthOverflow`, `normalized`, `normalizedZero`, `normalizedQuat`, `distance`, `lerp`, `fromAxisAngle`,
  `quatMultiply`, `conjugate`, `rotate`, `slerp`, `slerpNearlyEqual`, `slerpNegativeDot`, `associationOrder` (the
  `1e8` inputs of the golden test, printed bit for bit).

**Documents.** Suite README: the `vectors/` row covers the methods.

### Step 25 — `indexOf` and `parse` (about 700 lines)

**Goal.** The two `Option`-returning operations of design 3.6.

**Design:** 3.6, 10.1, 10.2, 10.4. **Read:** `docs/language/06-expressions.md` (6.5, 6.8, 6.10).

**Classes.**

- `internal.runtime.support.Numbers` (new, public final): `parseI32(ReturnRegisters, String)` and
  `parseF32(ReturnRegisters, String)`, returning the tag (`0` for `Some`, `1` for `None`) and writing the value into
  int register 0 or float register 0 (zero for `None`). `parseI32`: an optional `-`, then one or more ASCII digits,
  nothing else, within `i32` range (the magnitude accumulated in a `long` capped at 2³², so that `-2147483648` is
  accepted and nothing overflows). `parseF32`: the ASCII grammar of 3.6 validated by hand, the exact texts `NaN`,
  `Infinity`, `-Infinity`, then `Float.parseFloat` on the validated text (correctly rounded to nearest, ties to
  even).
- `CompilerRuntime`: `NUMBERS_PARSE_I32`, `NUMBERS_PARSE_F32` and `STRING_INDEX_OF`
  (`String.indexOf(Ljava/lang/String;)I`). `RuntimeWarmUp`: direct calls on the success and failure paths of each
  parser, and of `"".indexOf("")`; module text using each; probe deep paths.
- `MemberResolver`/`BuiltinTable`: `s.indexOf(t)` (both `string`) has type `Option<i32>`; `i32.parse(s)` and
  `f32.parse(s)` have types `Option<i32>` and `Option<f32>`. Lowering (`OptionCallLowering`): `indexOf` stores the
  index into a hidden local `$i` and gives the scalars `tag = if $i < 0 { 1 } else { 0 }` and
  `value = if $i < 0 { 0 } else { $i }`; `parse` is a call returning the first scalar with register reads, like a
  script function.

**Tests.**

- `internal.runtime.NumbersTest` (new): both grammars (signs, empty, spaces, `+`, leading zeros, exponents, `.5` and
  `5.` rejected or accepted as 3.6's grammar says: digits are required on both sides of `.`), bounds
  (`2147483647`, `-2147483648`, one past each), non-ASCII digits (`"١٢"` rejected), round trips of every text form of
  6.10 for a set of floats including subnormals, `f32.max`, `f32.minPositive`, and halfway cases.
- Scripts `strings/`: `indexOfFound`, `indexOfMissing`, `indexOfEmpty` (`"abc".indexOf("")` is `Some(0)`, printed
  through a `match`, since `Option` has no text form). `conversions/`: `parseI32`, `parseI32Invalid`, `parseI32Bounds`,
  `parseF32`, `parseF32Special` (`NaN`, `Infinity`), `parseF32RoundTrip` (`f32.parse(string(x))` for several `x`).
- Changed (13.3): `strings/unknownStringMember` (uses `s.lastIndexOf("b")`, still E0230), `conversions/stringToFloat`
  (comment points to `f32.parse`).

**Documents.** Suite README unchanged.

### Step 26 — Engine struct types: `declareStruct` and `mapRecord` (about 1,500 lines)

**Goal.** Let a host declare Java records as engine struct types and map records to existing structs (design 8.1),
with the build-time checks, the sandbox rules of 8.4, and the test fixtures and directives. Scripts use engine
struct types as structs (construction, fields, patterns); no value crosses the Java boundary until step 27.

**Design:** 8.1, 8.4, 9 (engine struct types), 12, 13.1. **Read:** `docs/design/02-public-api.md`,
`05-15-declared-java-classes.md`, `05-04-compiler-runtime-allowlist.md`, `docs/language/10-java-integration.md`.

**Classes.**

- Public API `be.imgn.script.Engine.Builder`: `declareStruct(Class<? extends Record>)`, `declareStruct(Class<? extends
  Record>, String)` and `mapRecord(Class<? extends Record>, String structName)`, with Javadoc (`@since 0.1.0`; the
  primary-record rule of 8.3 on `mapRecord`), argument checks (`NullPointerException`; `IllegalArgumentException` for
  an invalid script name), and the checks of 8.1 at `build()`, each an `IllegalArgumentException` naming the record and
  the reason: M3's `declareClass` checks, a record class, no type parameters, component types (`int`, `float`,
  `boolean`, `String`, a declared class or Java enum, a record declared or mapped as a struct), no containment cycle,
  at most 127 scalars, at most 32 levels, declared once (as a class, a struct or a mapping), and for `mapRecord` a
  target struct that exists (a built-in vector type, `quat`, or a `declareStruct` struct) whose fields match the
  components exactly in name, order and type.
- `internal.semantics`: `TypeOrigin.EngineOrigin()`; `internal.java.StructRecord(Class<? extends Record> record,
  StructSymbol struct, List<RecordComponent> components)` and an engine-level `StructRecords` table: the struct of each
  record, and each struct's records in builder call order, the first being the **primary record** (for a built-in
  type, the first record mapped to it). 
  `EngineDefinitions` holds engine struct types at one-segment paths, visible to every module and snippet, as a new
  case `Signature.StructSignature(StructSymbol struct)` of the sealed `Signature`, defined like `ClassSignature` for
  declared classes (`EngineDefinitions` line 81 today); `GlobalState`'s switch over `Signature` (line 97 today) gains
  the case, described as `a struct`. A module's type of the same name hides it. The `StructSymbol`s of engine structs
  get their fields before `build()` returns and are reached only through the engine's final fields, so compilations
  on other threads see them complete (safe publication; "Risks"). Nullability of components follows M3's rules
  (`Nullness`): a nullable `String` is `string?`, a nullable declared class `T?`, a nullable record `Option<S>`.
- `internal.java`: `JavaValueType` gains `StructRecord(StructRecord record, boolean nullable)` (its `javaClass()` is
  the record class). `ValueTypes` takes the engine's struct records (a `Map<Class<?>, StructRecord>`) besides its
  declared classes, and `of` checks them **before** declared classes and M3's seen-as-declared and opaque rules, so a
  struct record is never `Declared`, `SeenAsDeclared` (`Pin` is not seen as a `Marker`) or `Opaque` (design 8.2). In
  this step `JavaTypes` and the class model leave out every member (method, constructor, field) whose signature
  contains a `StructRecord`: scripts see no such member until step 27.
- `internal.runtime.JavaMemberAudit` and `SandboxAudit`: a struct record is a declared class at the class level (export
  check, binary-name collisions, loader visibility, `StackMapHierarchy`, initialisation at `build()`), but the audit
  accepts only its canonical constructor and its accessors as member references; `MemberResolver` gives scripts no
  member of it (`new Position(...)` and `Position p` patterns are E0229, since the record is not a class type in
  scripts). `new Stats(...)` on an engine struct is E0251 (`'Stats' cannot be constructed: it is a struct; write 'Stats
  { ... }'`), as for a module struct (step 3). In `ClassCells` (step 14), a permitted struct record stops the sealed
  closure, and the witness is the sealed type. A local or parameter named like an engine struct type is E0214 (1.1), as
  for a module type.
- Test fixtures (`testsuite.fixtures`, README rows): `Position(float x, float y, float z)` and `AltPosition(float x,
  float y, float z)` mapped to `vec3` (in that order: `Position` is primary), `Rotation(float x, float y, float z, float
  w)` mapped to `quat`, `Stats(int hp, int mana)`, `Placement(String label, Position at, @Nullable Hero owner, @Nullable
  Position target)`, `Strict(int value)` (its compact constructor throws `IllegalArgumentException` for a negative
  value) and `Pin(int x, int y)` (permitted by `Marker`) declared as structs, all by the standard engine. `Pin`,
  declared as a class in `DECLARED` since step 14, moves to `STRUCTS`. `FixtureClasses.byName()` stays the README and
  lookup index of every fixture. `TestEngines` declares the classes of `DECLARED` with `declareClass`, then the entries
  of a new list `STRUCTS` (each a record, a kind, struct or mapping, and a script name or target struct) with
  `declareStruct` or `mapRecord`, in that list's fixed order, `Position` before `AltPosition`; no record is declared as
  a class.
- Test host: `// setup: struct RECORD [as NAME]` and `// setup: record RECORD as STRUCT` give the file an engine of
  its own whose declaration of that record **replaces** its standard one, at the end of the mapping order (so
  `// setup: record Position as vec3` makes `AltPosition` the primary record of `vec3`), as class directives replace
  class declarations (`SetupDirectiveParser`, `ClassDirective`-like handling, documented
  in the README, tested in `TestScriptParserTest`).

**Tests.**

- `be.imgn.script.RecordMappingTest` (new, public API): every check of 8.1 (one test each), the primary record of a
  built-in type and of a declared struct, a record declared twice. Its records are public records nested in the test
  class, in the test's own package (Surefire opens only test packages, as for `ProbeGadget`), not fixtures.
- `TestScriptParserTest` and a test of `TestEngines`: the two directives; `// setup: record Position as vec3` makes
  `AltPosition` the primary record of `vec3` (read from the engine's `StructRecords`).
- `SandboxAuditTest`: a class file referencing a struct record's other method (`toString`, a static method) is
  rejected.
- `UsefulnessTest`: the struct-record case runs on the real `Marker` hierarchy.
- `JavaClassModelTest`: a method returning `Position` and one taking `Pin` are classified as `StructRecord` (not
  `SeenAsDeclared(Marker)`), and left out of the class's members in this step.
- `BackgroundCompilationTest`: a module using an engine struct compiled on a background thread gives the same bytes
  as on the calling thread.
- Scripts `java/records/`: `engineStructConstruct` (`Stats { hp: 1, mana: 2 }`, fields printed), `engineStructNested`
  (`Placement` with `at` and `target: None`), `engineStructEquality`, `engineStructPattern`, `recordNotAClass` (E0229
  for `new Position(1.0, 2.0, 3.0)`), `newOnEngineStruct` (E0251 for `new Stats(1, 2)`), `recordTypePattern` (E0229),
  `structUnderOtherName` (`// setup: struct Stats as Points`), `moduleTypeHidesEngineStruct`, `mapRecordDirective` (`//
  setup: record Position as vec3`: the file runs `vec3` code under that engine). `java/patterns/structRecordInSealed`
  (`match m { Flag f => ... }` misses `Marker _`, E0269) and `structRecordInSealedWithCatchAll` (with `_` it
  runs; amendment 26).

**Documents.** Suite README: the record fixtures, `STRUCTS`, the two directives.


### Step 27 — Records from Java: results and field reads (about 1,100 lines)

**Goal.** Read records returned by Java methods and read from Java fields of declared classes as struct values, in
generated code (design 8.2, Java to script), with nullable records as `Option<S>` and M3's traps.

**Design:** 8.2 (Java to script; not host functions), 7.11 (record components), 10.3, 10.4. **Read:**
`docs/design/05-05-calls.md`, `05-06-traps.md`, `05-15-declared-java-classes.md`,
`docs/language/10-java-integration.md`.

**Classes.**

- `internal.semantics.JavaTypes`: a record type declared or mapped as a struct is that struct type in a non-null
  position and `Option<S>` in a nullable one, for results and field reads (the `StructRecord` value type of step 26).
  Interim rule until step 28: a method or constructor with a `StructRecord` parameter is left out of its overload set
  (a call that has no other candidate is M3's E0230 for an unknown member), and a write to a Java field of a record
  type is E0216 (`cannot assign to 'Settings.origin' because it holds a record, which scripts cannot write to Java
  yet`; template of step 3). Step 28 removes both and changes the test below (amendment 27).
- `internal.lowering.RecordLowering` (new), **from Java**: the result (or field value) stored into a hidden local
  after M3's `checkReturned` when the position is non-null, then one lowered-only `RecordAccessor(LocalVariable
  record, RecordComponent component, Type type, SourceSpan span)` read per component, recursively, with `checkReturned` after each non-null
  `String`, declared-class and record component; a nullable record becomes `Option`'s tag (`1` and neutral slots for
  `null`).
- `internal.codegen.JavaEmitter`: emits accessor reads as Java calls with M3's unmapped handler (an exception traps
  with `java exception` at the script call's line). For a mapped call returning a record (7.8), the accessor calls
  come after the mapped range, under the test of the `Ok` tag, each with its own unmapped handler (amendment 27).
- `ModuleSizeCheck`: an accessor weighs as a Java call; the accessors are member references and the records classes
  in the constant pool (amendment 27).
- Fixtures: `Probe` gains `position() -> Position` (`Position(1, 2, 3)`), `brokenPosition() -> Position` (returns
  `null` under a non-null type), `maybePosition(boolean) -> @Nullable Position`, `placement() -> Placement`,
  `brokenPlacement() -> Placement` (whose non-null `at` is `null`; the fixture method carries
  `@SuppressWarnings("NullAway")`, which test code allows), `stats() -> Stats`, `findPosition(String) -> Position`
  (`Position(1, 2, 3)`, or `NotFoundException` for `""`; files map it with `// setup: class Probe map findPosition:
  NotFoundException`), `faulty() -> Faulty`, `rotation() -> Rotation` (mapped to `quat`) and `moveTo(Position)`
  (for `recordToJavaNotYet`). New record fixture `Faulty(int value)`, declared as a struct in
  `STRUCTS`, whose explicit accessor `value()` throws `IllegalStateException`. `Settings` gains the fields `origin`
  (`Position`, initially `(0, 0, 0)`) and `waypoint` (`@Nullable Position`, initially `null`), with `@ScriptField`.
  README rows updated.
- `RuntimeWarmUp`: `WarmUpTarget` gains a nested record `Spot(float x, float y)`, declared as a struct by the warm-up
  engine through a new internal entry `declareRuntimeSupportStruct` (in `ApiAccess.Factory`, `ApiFactory` and
  `Engine.Builder`, next to `declareRuntimeSupportClass`, since `internal.runtime.support` is not exported), and
  methods `spot() -> Spot` and `maybeSpot(boolean) -> @Nullable Spot` (`spot()` or `null`); the module text reads both, the nullable one
  as `Option` on both paths. `ClassInitialisationProbe` uses the public API, so it cannot use `Spot`: a public record
  `ProbeSpot(float x, float y)` next to `ProbeGadget` (test package `internal.runtime`), declared as a struct by the
  probe's engine, and `ProbeGadget` methods `spot() -> ProbeSpot` and `maybeSpot(boolean) -> @Nullable ProbeSpot`
  carry the same paths deep in the probe's recursion; steps 28–33 extend `ProbeSpot`'s uses the same way.

**Tests.**

- `JavaCallBytecodeTest`: 8.2's listing for a result (`checkReturned`, accessors in order, each under a handler),
  on the records of a new test fixture `internal.codegen.RecordFixtures`.
- `ModuleSizeCheckTest`: the estimate covers the real code and the constant pool of records read from Java.
- `JavaClassModelTest`: methods returning a record and fields of a record type are in the class model.
- `RecordMappingTest`: results through the public API, nested and nullable records.
- Scripts `java/records/`: `returnRecord`, `nestedRecordReturned`, `nullableRecordResult` (`Some` and `None`, printed
  through a `match`), `recordFieldRead`, `nullableRecordField` (`settings.waypoint` is `None`), `nullRecordTrap`
  (`java returned null`), `nullNestedRecordTrap` (`java returned null` from `brokenPlacement()`), `quatRecordResult`,
  `mappedCallReturningRecord` (`match probe.findPosition(name)` with `Ok(p)` and `Err(e)` arms, both run),
  `accessorThrows` (`probe.faulty()`: `java exception` at the call's line), `recordToJavaNotYet` (the interim rule:
  `probe.moveTo(p)` is E0230 and `settings.origin = p` is E0216; step 28 deletes it).

**Documents.** `TrapKind` Javadoc of `JAVA_RETURNED_NULL` and `JAVA_EXCEPTION` (accessors) names record crossings.

### Step 28 — Records to Java: arguments and field writes (about 1,000 lines)

**Goal.** Pass struct values to Java methods, constructors and fields of declared classes as records (design 8.2,
script to Java), with `Option<S>` for nullable records, E0263, E0244 for overloads that differ only by records, and
the constructor's trap.

**Design:** 8.2 (script to Java; not host functions), 1.4 (E0263), 3.4 (Java arguments), 7.11, 10.3, 10.4.
**Read:** as step 27.

**Classes.**

- `JavaMemberBinder` and `JavaCallArguments` (moved from step 9, amendment 9): a Java argument is expected to be of
  its parameter's script type when every candidate of that name and arity has the same one at that position (3.4);
  the candidates are found before the arguments are bound (`new`, static and instance calls).
- `JavaTypes`: record parameters as for results (step 27); step 27's interim rule goes: members with record parameters
  join their overload sets, and Java fields of record types are writable. `OverloadResolver` compares a record parameter
  as its struct type, so two overloads taking two `vec3` records are E0244. At a Java argument or field write of an
  `Option<S>` kind, a plain `S` is accepted (the boundary conversion `S` to `Some(S)`).
- `AssignmentBinder`: a field place whose root is a Java field read of a struct type is E0263 (`cannot assign to a
  field of 'vec3', a struct read from Java; assign the whole value`); `entity.position = v` stays a Java field write.
  An assignment's target is a path, so no Java call can be such a root (amendment 28).
- `RecordLowering`, **to Java**: a lowered-only `RecordConstruction(Class<?> recordClass, List<BoundExpression>
  components, SourceSpan span)` over literals and reads of locals (amendment 28), nested records first into hidden locals, `None` as `null` and `Some(s)` as a
  record. `JavaEmitter` emits it as a constructor call with M3's unmapped handler (`java exception` at the script
  call's line). `ModuleSizeCheck`: a construction weighs as a Java call, and each component, a node of its own, 16
  bytes.
- Compound assignment on a Java field of a vector type (step 23's form): the receiver is stored in a hidden local
  first, so it is evaluated once (already so since step 22, amendment 22).

- Fixtures: `Probe` gains `moveTo(Position)` (records the text `moved to (x, y, z)` in `received()`),
  `aim(@Nullable Position)`, `place(Placement)`, `keep(Strict)` (the script's `probe.keep(Strict { value: -1 })` runs
  the throwing constructor), `locate(Position)` and `locate(AltPosition)` (ambiguous), `turn(Rotation) -> Rotation`.
  README rows updated.
- `RuntimeWarmUp`: `WarmUpTarget` gains `move(Spot)` and `aim(@Nullable Spot)`; the module text passes a `Spot`, a
  `None` and a `Some`; probe deep paths. (`ProbeGadget.move(ProbeSpot)` and `aim(@Nullable ProbeSpot)`).

**Diagnostics:** E0263.

**Tests.**

- `JavaCallBytecodeTest`: 8.2's listing for an argument (construction under a handler).
- `RecordMappingTest`: arguments through the public API, nested and nullable records.
- Scripts `java/records/`: `passRecord`, `nestedRecordPassed`, `nullableRecordArgument` (`None`, `Some(v)` and a
  plain `v`), `noneExpectedForJavaArgument` (`probe.aim(None)`: the expected type from the only overload, 3.4),
  `recordFieldWrite` (`settings.origin = v`), `fieldOfJavaStructAssigned` (E0263), `constructorThrows` (`java
  exception` from `Strict`), `ambiguousRecordOverload` (E0244), `quatRecord` (`probe.turn(r)`).
  `vectors/compoundAssignmentOnJavaField` (`current.origin += v`, and `current.origin += moveOn()`, where
  `moveOn()` assigns another `Settings` to the module variable `current`: the first object's field is written,
  amendment 28). `java/records/recordToJavaNotYet` (step 27) is deleted: `passRecord` and
  `recordFieldWrite` cover its two lines.

**Documents.** `docs/DIAGNOSTICS.md`: E0263. `TrapKind` Javadoc of `JAVA_EXCEPTION` names record crossings.

### Step 29 — Records in host functions (about 900 lines)

**Goal.** Host functions whose Java types use records (design 8.2, "Host functions"), on engine-level call sites
shared by every VM.

**Design:** 8.2 (host functions), 7.4 ("Nothing on the Java side" uses registers), 10.4. **Read:**
`docs/design/05-05-calls.md`, `05-09-redefinition.md`, `docs/language/11-scopes-snippets-and-modules.md` (11.1).

**Classes.**

- `internal.runtime.HostFunctions`/`HostTypes`: a parameter or result of a record declared or mapped as a struct is
  that struct type (non-null, M2's rule for host functions). The call-site type is the implementation's Java type with
  its records; generated code builds argument records before the `invokedynamic` and takes the result apart after it
  (step 27's lowering, reused). An engine builder checks the types when the function is defined (records declared or
  mapped before it) and computes the signature at each `build()`, against that engine's struct types (amendment 29).
- `HostCallAdapter`: its `null` check of results extends to records (`java returned null`).
- `internal.vm.Signature.FunctionSignature` records the implementation's JVM type, which names the record classes of
  the parameters and result, so a redefinition with another record class is another signature (5.9).
- Test host: `// setup: function` accepts the new fixtures: `spawnPoint() -> Position` (`Position(1, 2, 3)`),
  `offset(Position, f32) -> Position` (each component plus the `f32`), `nullPosition() -> Position` (returns `null`),
  `statsOf(i32) -> Stats` (`Stats(n, n * 2)`); README rows.
- `RuntimeWarmUp`: a host function returning `Spot` and one taking it, called from the module text and deep in the
  probe.

**Tests.**

- `HostFunctionsTest` (public API): an engine-level host function taking and returning a record, called by two VMs.
- `HostCallShapesTest`: `ensureLinked` erases a record to `Object` in the
  pre-linked shape (it already calls `type.erase()`; no code change is expected).
- `ReturnRegistersTest`: two VMs on two threads calling one engine-level host function that returns a record, many
  times, each getting its own values.
- `GlobalDefinitionsTest`: redefining a host function with another record class is
  a different signature.
- Scripts `java/records/`: `hostFunctionReturnsRecord`, `hostFunctionTakesRecord`, `hostFunctionNullRecord` (trap),
  `hostFunctionStats`.

**Documents.** Suite README: the host-function fixture rows.


### Step 30 — Bridges for `vm.call` and `vm.function` (about 1,100 lines)

**Goal.** Let the host call exported functions taking and returning structs through generated bridge methods
(design 8.3, "Exported functions").

**Design:** 8.3 (bridges, primary records), 7.10 (`f$host`), 7.11 (bridges), 10.4, 12. **Read:**
`docs/design/02-public-api.md`, `05-05-calls.md`, `05-06-traps.md`.

**Classes.**

- `internal.lowering.BridgeLowering` (new, amendment 30): for an exported function whose parameter and result types
  are M3 host types or struct types with a primary record, at least one a struct (`internal.lowering.HostBridges`), a
  public static `f$host` in the module class taking and returning the primary records in place of the structs'
  scalars, built by `Lowerer.lower(module, structRecords)` as a lowered function after the module's functions and
  emitted by `FunctionEmitter` like any other: it calls every accessor of every record argument (recursively, each a
  Java call with M3's handler, `checkReturned` on non-null reference components; `RecordLowering.fromRecord`), then
  calls `f`, then reads every register of the result into locals (`RegisterTransfers.callResult`), then constructs the
  result record (`RecordLowering.recordOf`). `ScriptStacks` drops the `f$host` frame when the frame it called is `f`
  (the trap is raised inside `f`, whose own frame already shows `f`), and shows it as `f` otherwise, when the trap is
  raised in the bridge itself, by an accessor or the record's constructor, at the function's declaration line (every
  node of the bridge is at the function's name).
- `ModuleSizeCheck`: weighs each `f$host` as the lowered function it is (7.11: its accessor calls and construction as
  Java calls, its register reads as transfers, its method and members in the constant pool).
- `internal.compiler.ExportedFunction` gains `typeWithoutRecord`, the first compound type of the signature that is not
  a struct with a primary record (`HostBridges.typeWithoutRecord`), and `bridged()`/`methodName()`;
  `HostCalls.exportedCalls` targets `f$host` for bridged functions, so the call site's type is the bridge's JVM type,
  which names the primary records. `vm.function` rejects an interface method whose record types are not the primary
  records (`IllegalArgumentException` naming the parameter or the result and the primary record: `parameter 1 ('v') of
  type 'vec3' must be its primary record com.example.Position, not com.example.Other`). Exported functions with a sum
  type, `Option`, `Result`, a script-declared struct or a struct without a primary record keep step 4's rejection,
  whose message names the first such type: `function 'f' cannot be called from the host: its type 'Outcome' has no
  record`.
- `internal.runtime.HostTypes.requireValue` gains an overload taking the expected record class from its caller,
  `requireValue(Type type, @Nullable Class<? extends Record> record, @Nullable Object value, String parameter, String
  what)`, since it is static and has no engine to find a primary record: for a struct type, an instance of exactly
  `record` passes; any other object, another record mapped to the same struct included, is `IllegalArgumentException`
  naming the argument and the expected record class; `null` is `NullPointerException` naming the argument, as for M3's
  non-null types. `HostCalls` passes, for each struct parameter, the primary record from the call site's type, the
  bridge's JVM type; step 32 passes a global's own record. `HostCalls.withNullChecks` adds struct parameters to the
  parameters it checks for `null` (besides `STRING` and `JavaClassType`).
- `RuntimeWarmUp`: an exported function taking and returning `Spot`, called through `vm.call` and through
  `vm.function` with a public interface nested in `RuntimeWarmUp` (like `FloatSnippet`) whose one method is exactly
  `Spot apply(Spot)`, since `HostCalls.typedEntryPoint` requires exact parameter types. The interface's package is
  not exported, so it is not a host interface: the warm-up goes through `VmRuntime.function(module, function,
  interface, method)`, package-private, which skips that one check (amendment 30).

**Tests.**

- `RecordMappingTest`: bridges with the primary record; `vm.function` with another mapped record rejected; `vm.call`
  with another mapped record (`IllegalArgumentException`) and with `null` (`NullPointerException` naming the
  argument); `vm.call` and `vm.function` errors for sum types, `Option`, `Result`, script-declared structs and
  unmapped structs.
- `HostCallsTest`: a `vm.function` of a bridged function, the `null` record argument through `withNullChecks`.
- `ReturnRegistersTest`: a bridge whose record argument's accessor calls back into the VM (a test record whose
  explicit accessor calls an exported function) returns the right value.
- `ScriptStacksTest`: a trap inside a bridged function shows one `f` frame, no `f$host` frame; an accessor that throws
  inside `f$host` reports the function's declaration line.
- `CompilerLimitsTest`: a bridge's weight.
- `RuntimeWarmUpTest`, `WarmUpCoverageTest`: the bridge paths.

**Documents.** Javadoc of `Vm.call` and `Vm.function`: records of struct types.

### Step 31 — Snippets returning records (about 900 lines)

**Goal.** Get records back from typed and untyped snippets (design 8.3, "Snippets"), so that E0279 remains only for
compound values without a primary record.

**Design:** 8.3 (snippets, `ScriptType.of(R)`), 10.4, 12. **Read:** `docs/design/02-public-api.md`,
`05-10-snippets.md`.

**Classes.**

- Public API `ScriptType.of(Class)`: accepts a record declared or mapped as a struct (resolved at the engine, like a
  class token); `ScriptType.of` itself is unchanged. A token belongs to no engine, so its nullable form is rejected
  where the engine resolves it: `HostTypes.toType(ScriptType, JavaClasses)` throws `IllegalArgumentException` naming
  the record for a nullable token whose class is a struct record (it would mean `Option<S>`, which the host cannot
  receive), which covers `vm.snippet`, `Engine.compileSnippet` and `defineVariable`. `defineConstant` rejects a
  record type (`IllegalArgumentException`).
  `Engine.compileSnippet(text, ScriptType.of(R), definitions)` and `Vm.snippet(text, F)` with a functional interface
  returning `R` are accepted.
- `internal.semantics.ExpectedResult` gains `AsRecord(Type struct, Class<? extends Record> record)`, which
  `Vm.snippet` derives from an interface method returning a record; it is part of `SnippetKey` and of the snippet
  slot's method type. `SnippetBinder`: a typed snippet of a record type checks the value against the struct type
  (E0241); an untyped snippet whose value is a struct with a primary record returns that record; any other compound
  value is E0279 (now only `Option`, `Result`, sum types and structs without a primary record).
- Lowering (`Lowerer.lower` of a snippet, `BoundSnippet.resultRecord`): `$snippet` of a record result reads the
  value's registers, then constructs the record (amendment 31).
- Test host: `// snippet: RECORD` (a record fixture's simple name) runs a typed snippet and prints the result as
  `Position(1.0, 2.0, 3.0)`: the simple name, then the components in order, each printed as the script prints a value
  of its type, nested records the same way (refinement 10). Only records whose components are scalars, strings or
  records are printed this way; a record with a class-typed component (`Placement.owner`) fails the test with a
  message saying so. The `any` rule of the README is extended: an untyped snippet whose result is a record prints it
  in the same form (any other Java object still fails the test). README and `TestScriptParserTest`.
- `RuntimeWarmUp`: a `Spot`-typed snippet and an untyped snippet returning a `Spot`.

**Tests.**

- `RecordMappingTest`: typed snippets: two records mapped to one struct requested from the same text are two cache
  entries returning two classes; `vm.evaluate` of a struct returns its primary record; `compileSnippet` with
  `ScriptType.of(Position).nullable()` throws `IllegalArgumentException`; `Engine.compileSnippet` with
  `ScriptType.of(Position)` compiles.
- `SnippetsTest`: a `ScriptType.of(Position)` snippet; `vm.snippet` with an interface returning `Position`.
- Scripts `snippets/`: `recordSnippet` (`// snippet: Position`), `untypedRecordSnippet` (`// snippet: any`, a
  `vec3` value printed as `Position(...)`), `twoRecordsOneText` (two snippet sections, `Position` and `AltPosition`,
  same text), `vectorWithoutRecordSnippet` (E0279: a `vec2` value, which no fixture record maps),
  `primaryRecordAfterDirective` (`// setup: record Position as vec3` and `// snippet: any`: the value prints as
  `AltPosition(...)`). `snippets/optionSnippetValue` (step 8) keeps E0279.

**Documents.** `docs/DIAGNOSTICS.md`: E0279's narrowed meaning. Suite README: `// snippet: RECORD` and the `any` rule.

### Step 32 — Struct global variables: VM and host side (about 1,200 lines)

**Goal.** Global variables of struct types with a record, stored in per-scalar cells and reached by the host through
a per-definition bridge unit (design 8.3, "Global variables of struct types"): definition, `get` and `set`,
redefinition and unloading. Scripts read and write them in step 33.

**Design:** 8.3 (global variables), 7.6, 10.4, 12. **Read:** `docs/design/02-public-api.md`,
`05-02-generated-code-and-vm-state.md`, `05-09-redefinition.md`, `05-10-snippets.md` (unloading),
`05-11-threading-and-snapshots.md`.

**Classes.**

- Public API: `Vm.defineVariable(path, ScriptType.of(R), initial)` and `defineReadOnlyVariable` accept struct records;
  sum types, `Option`, `Result` and structs without a record stay `IllegalArgumentException`. `GlobalVariable.get()`
  returns a new `R`; `set(Object)` requires an instance of the variable's own record class, checked with step 30's
  `HostTypes.requireValue` overload given `VariableSignature.record()` (`NullPointerException` for `null`,
  `IllegalArgumentException` for any other class, another record of the same struct included); `DefinitionChecks` checks
  the initial value the same way; typed accessors throw `IllegalStateException`; `type()` is `ScriptType.of(R)`. Javadoc
  states each.
- `internal.vm.VariableSignature(Type type, boolean readOnly, @Nullable Class<? extends Record> record)`: the record
  class of a struct global (`null` otherwise), shown by `describe()` (`vec3 (record com.example.Position)`,
  `read-only vec3 (record com.example.Position)`), so that `Position` and `AltPosition` globals have different
  signatures and `GlobalVariable.toString()` names the record.
- `internal.vm`: `GlobalEntry` gains, for a struct variable, its cells (one per scalar, `Cells.newCell` of each
  scalar's type, named `path$scalarPath`) and a `StructBridge(StructGetter getter, StructSetter setter)` record, with
  the interfaces `StructGetter { Object get(); }` and `StructSetter { void set(Object value); }` in the vm package.
  Scripts cannot use a struct global before step 33 (which adds its linkage and module dependencies): no test of this
  step has a script naming one, and the lowering throws `IllegalStateException("not lowered")` for it.
- `internal.runtime.GlobalBridgeCompiler` (new): on the VM's thread, compiles a unit `script.$global` + a counter in
  its own `ScriptClassLoader`, audited by `SandboxAudit`, whose linkage table holds the cells, generated by
  `internal.codegen.GlobalBridgeEmitter` with the Class-File API (amendment 32), with `get$host()R`
  (reads every cell into locals, then constructs `R`, nested records first) and `set$host(R)V` (calls every accessor
  recursively with `checkReturned` on non-null reference components, into locals, then writes every cell). It
  returns the two proxies (`MethodHandleProxies`, as `HostInterfaces` and `SnippetInterfaces` make theirs) as a
  `StructBridge`. `VmRuntime` passes it, as a `StructBridgeCompiler` of the vm package, to
  `GlobalState.defineStructVariable`, which calls it in phase 2 below and therefore never sees the runtime package.
- Definition and redefinition. A redefinition with the same signature (type, record class, read-only flag) keeps the
  definition, its cells, unit and handles, and sets the new value through `set$host`. Any other definition runs in this
  order (`GlobalState.define` today retires the old entry before building the new one; for struct globals it is split
  into checks, build and install): (1) the checks: the value's class (above), then, for a redefinition with another
  signature, 5.9's compatibility and dependants check (step 33 adds struct-global dependants), so the host sees that
  refusal before any record code runs; (2) build: create the new cells, compile the bridge unit, run `set$host` with the
  value into the new cells; an exception from the record's code propagates unchanged, nothing is installed, and the old
  definition, if any, stays (refinement 14); (3) install the new entry and retire the old one, whose reference to its
  unit is dropped.
- `RuntimeWarmUp`: defines a struct global of `Spot` and calls `get` and `set` once. `ClassInitialisationProbe`
  defines a struct global `probe.spot` of `ProbeSpot` and calls `get` and `set` deep in its recursion.

**Tests.**

- `be.imgn.script.GlobalStructVariableTest` (new): everything 14 lists for it (definition, `get`/`set`, refused typed
  accessors, wrong class, `null`, a throwing accessor or constructor leaving no cell written, redefinition with the same
  signature keeping handles, cells and unit, with another record retired (no module depends on it here), unloading of a
  retired definition's unit, rejection of sum types), plus a redefinition with another record whose `set$host` throws:
  the old definition stays, with its value; a global of the test's second record mapped to `vec3` accepts that record
  and rejects the first. The refusal when a module depends on the global is step 33's. Its records are public records
  nested in the test.
- `internal.vm.SignatureTest` (new): `describe()` with a record; two record classes
  give two signatures.
- `WarmUpCoverageTest`: first use of `get` and `set` deep in the probe spins no `LambdaForm`.

**Documents.** Javadoc of `Vm.defineVariable`, `GlobalVariable`.

### Step 33 — Struct global variables: script side (about 800 lines)

**Goal.** Scripts read and write struct globals through their per-scalar cells, with E0240 for fields of read-only
ones, and the test directives for them.

**Design:** 8.3 (global variables), 7.6, 1.4 (E0240 on fields), 10.4. **Read:** as step 32.

**Classes.**

- `internal.semantics`: `PlaceRoot.GlobalVariableRoot`; a field of a read-only struct global is E0240 (`cannot assign
  to 'character.position.x' because it is read-only`). Reads and writes lower to the scalar cells (`ScalarPlace`
  gains the global cells). Compound assignment on a struct global (step 23's form) needs no hidden receiver. The
  lowered forms are a `GlobalScalar(path, signature, index, scalarPath, type)`, its read
  `BoundExpression.GlobalScalarRead` (a `Lowered` node) and its place `ScalarPlace.GlobalCellPlace`, made by
  `internal.lowering.GlobalVariableScalars` (amendment 33).
- `internal.vm`: a module that reads a struct global depends on its **path** once, as for any global (redefinition
  checks that dependency against the signature, step 32's phase 1); linkage is per scalar:
  `LinkageRequest.GlobalScalar(String path, VariableSignature signature, int scalar)` resolves to one cell of the
  entry. A record's accessor that defines the same path while `defineVariable` writes the value makes that
  definition fail (amendment 33).
- Test host: `// setup: variable NAME: RECORD = (v1, v2, ...)` and `// setup: readonly NAME: RECORD = (...)`. Each
  component is written as for its type: a number, `true` or `false`, a quoted string, `null` for a nullable
  component, `Hero("Aria")` for a class-typed component (as in `// setup: object`), a nested record as a parenthesised
  list, and a nullable nested record as `null` or `(…)`. A record type takes only this tuple form (not the "TYPE is a
  fixture class" form), and a nullable record type (`Position?`) is rejected by the directive parser. A fixture host
  function `resetSpawn()` sets the global `world.spawn` to `Position(0, 0, 0)` through `vm.variable`'s handle while a
  script runs. README and `TestScriptParserTest` (each component form, `Position?` rejected).
- `RuntimeWarmUp`: the module reads and writes the `Spot` global; `ClassInitialisationProbe`'s module reads and writes
  `probe.spot` deep in its recursion.

**Diagnostics:** E0240 extended.

**Tests.**

- `GlobalStructVariableTest`: a redefinition with another record is refused while a module that reads the global is
  installed, and the old definition keeps its value; `VmRuntimeTest`: a `GlobalScalar` request resolves to its cell.
- Scripts `java/globals/`: `structGlobalRead`, `structGlobalFieldWrite`, `structGlobalWholeWrite`,
  `structGlobalCompoundAssignment` (`world.spawn += vec3(1.0, 0.0, 0.0)`), `readOnlyStructGlobalField` (E0240),
  `readOnlyStructGlobalRead`, `nestedRecordGlobal` (`Placement` with `Hero("Aria")` as `owner` and `null` as `target`),
  `nestedRecordGlobalWithTarget` (`target` as `(1.0, 2.0, 3.0)`), `hostSetsDuringScript` (`resetSpawn()`).

**Documents.** `docs/DIAGNOSTICS.md`: E0240's struct case. Suite README: the variable directives with records.

### Step 34 — Allocation measurement and coverage audit (about 800 lines)

**Goal.** Measure allocation at run time (design 14, `NoAllocationTest`), check the size allowances against real
classes, and audit that design 13.2's directories, 14's Java tests and 10.4's warm-up list are complete.

**Design:** 14 (`NoAllocationTest`, `CompilerLimitsTest`), 13.2, 10.4, 7.11. **Read:** `docs/design/06-testing.md`.

**Classes and tests.**

- `NoAllocationTest` gains the measured part, run by `AllocationProbe` in a child JVM whose class path holds only the
  build's classes, once with `-XX:-DoEscapeAnalysis`, so that the result does not depend on escape analysis
  (refinement 9), and once with `-XX:+DoEscapeAnalysis`, as hosts run. After 200,000 warm-up
  calls, 100,000 calls of an exported function doing vector arithmetic, struct returns, sum type matches, `Option`
  returns and a mapped call on its `Ok` path allocate less than 1 KiB in total on the calling thread, measured with
  `com.sun.management.ThreadMXBean.getThreadAllocatedBytes`; the measured figure is the minimum of three runs.
- The crossing measurement uses a dedicated sink, a declared test class `AllocationSink` with a static method
  `keep(Position)` that stores its argument in a static field (so the record escapes) and does nothing else (not
  `Probe.moveTo`, which also builds a `String`): 100,000 script calls of `AllocationSink.keep` allocate 100,000 times
  the size of one `Position` within 1 KiB, the size being measured in the same JVM by a Java loop passing 100,000 new
  `Position`s to the same sink (minimum of three runs, after the same warm-up).
- `CompilerLimitsTest`: 7.11's allowances (scalar weighting, register transfers, record components, decision trees,
  bridges) checked against the sizes of real generated classes, as M3 checks its own.
- `WarmUpCoverageTest`: each of 10.4's paths is marked in `RuntimeWarmUp`'s module text and in
  `ClassInitialisationProbe` by a comment `// warm-up: <path>`, the paths of 10.4 named `struct-return`,
  `struct-method`, `operator`, `match-tag`, `match-int`, `match-string`, `match-float`, `match-java-type`,
  `match-java-enum`, `mapped-call-result`, `vector-math`, `parse`, `index-of`, `struct-module-variable`,
  `record-from-java`, `record-to-java`, `nullable-record`, `record-host-function`, `bridge-function`, `bridge-call`,
  `record-snippet` and `struct-global`; the test reads both sources' texts and asserts that every listed path has its
  marker in each, so a missing path fails it. The steps that added the paths did not write markers; this step adds them
  all, and any missing path with them.
- A pass over 13.2's list: every directory exists with the files it names; any missing file is added
  (`snippets/matchInSnippet`, `constructionInSnippet` and `okUnitInSnippet` belong to steps 16, 23 and 9, so a missing
  one is an earlier step's gap, fixed here and recorded as an amendment).

**Documents.** Suite README checked against the tree.

### Step 35 — Example `turrets` (about 600 lines)

**Goal.** The example of design 15 with its transcript test.

**Design:** 15 (example). **Read:** the `guards` and `dialogue` examples in `script-examples`.

**Classes.** `script-examples/src/main/java/be/imgn/script/examples/turrets/`: a host `World` with drones (declared
classes `Drone`, and subclasses `Scout` and `Tank`), a host record `Vector3(float x, float y, float z)` mapped to
`vec3` and `Orientation` mapped to `quat`, the script (a resource, as the other examples keep theirs) keeping each
turret's AI state as `enum Ai { Idle, Tracking { target: Drone, since: f32 }, Cooling(f32) }`, turning with
`quat.slerp` toward a target's position, matching drones by type and state, and parsing a configuration line with
`i32.parse`; a `main` printing the transcript, which also calls an exported function taking and returning a `Vector3`
through `vm.function` (a bridge, step 30). `TurretsExampleTest` in the module's tests compares the transcript with
a golden file, as the other examples do.

**Documents.** `script-examples/README.md` lists `turrets`.

### Step 36 — Benchmarks (about 1,200 lines)

**Goal.** The benchmarks of design 15 with their Java baselines, run under the noise rule, and recorded in
`docs/milestones/04-data-types/benchmarks.md`.

**Design:** 15 (benchmarks, thresholds, noise rule). **Read:** `docs/milestones/03-java-integration/benchmarks.md`,
`script-benchmarks/.../JavaCallBenchmark.java` and `Scripts.java`.

**Classes** (`script-benchmarks/src/main/java/be/imgn/script/benchmarks/`): `VectorBenchmark` (`loop`, `loopFloats` as
the reference, `callSmall`, `callLarge`), `WideStructBenchmark`, `ReturnBenchmark` (`references`),
`ModuleVariableBenchmark`, `MatchBenchmark` (`sum`, `strings`, `types`; `types` matches a sealed interface `BenchShape`
in `script-benchmarks`, permitting the final classes `BenchCircle`, `BenchSquare` and `BenchTriangle`, all three
declared by the benchmark's engine), `ResultBenchmark` (`ok`, `err`), `RecordBoundaryBenchmark`, `BridgeBenchmark`
(`records`, and `floats`: a `vm.function` call of the exported function taking three `f32`s, the reference of its
threshold), each with the Java baseline of the table in the same class (`Vec3` records, `Optional`, sealed interfaces of
records, `try`/`catch`), and `@CompilerControl(DONT_INLINE)` where the table asks for a non-inlined baseline. The record
benchmarks use a host class of their own in `script-benchmarks`, `BoundaryHost` (declared by the benchmark's engine,
with records of its own mapped to `vec3`), whose methods make each record escape by storing it in a static field (a
static sink, as step 34's `AllocationSink`), so that escape analysis cannot hide the allocation the thresholds expect;
the test fixtures of `script` are not visible to `script-benchmarks`.

**Run.** `./mvnw -B -pl script-benchmarks -am package -DskipTests`, then each benchmark on the class path of
the built jars, as M2 and M3 do (amendment 36), with `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`. A threshold is missed only
when the lower bound of the script's 99.9% interval divided by the upper bound of the baseline's exceeds it; when
either interval is wider than 5% of its score, the pair is rerun with `-f 5` before judging. A threshold on a sum of
baselines compares the script's lower bound with the sum of the baselines' upper bounds. "0 B/op" means
`gc.alloc.rate.norm` below 0.5.

**Documents.** `benchmarks.md`: machine, JDK, command lines, a table per benchmark (score, error, allocation, ratio,
threshold, verdict). A missed threshold is recorded as such, with the numbers, for the implementation review (design
15); the step does not tune code to pass.

### Step 37 — Language reference (about 1,500 lines of documentation)

**Goal.** Bring `docs/language/` up to date with M4, as design 18 lists, including this plan's refinements.

**Design:** 18 (language part), and every section it cites. **Read:** each chapter named there.

**Documents.** `03-lexical-structure.md` 3.2; `04-types.md` 4.1, 4.2; `05-declarations.md` 5.1–5.7;
`06-expressions.md` 6.3, 6.5, 6.6, 6.8, 6.9, 6.10; `07-statements.md` 7; `08-pattern-matching.md` 8 (rewritten);
`10-java-integration.md` 10.7, 10.9; `11-scopes-snippets-and-modules.md` 11.1, 11.2; `14-standard-library.md` 14.2,
14.4 (the exact definitions of 6.2 and the `length()` note); `15-runtime-errors.md` 15 (the `java exception` and
`java returned null` rows gain record crossings); `16-grammar-summary.md` 16, 16.1; the index
`docs/language/README.md` for changed titles and milestone tags. Every example in them is checked against the
implementation (run through a scratch script test, not committed).

### Step 38 — Design documents (about 1,000 lines of documentation)

**Goal.** Bring `docs/design/` up to date with M4, as design 18 lists, with this plan's refinements and every
amendment made during implementation.

**Design:** 18 (design part), 17 (the register rule for later milestones). **Read:** each chapter named there.

**Documents.** `02-public-api.md`; `03-01-pipeline-lexer-and-parser.md` (`>` splitting in types, the pattern grammar,
constructions and head expressions, the pass order of the plan's pipeline section); `03-03-binder-and-checker.md` (type
declaration pass, expected types, usefulness, budgets, trees built in the checker); `03-04-lowering.md` (7.5's rules and
spilling); `03-05-emitter.md` (structs and `Result`, the loop caveat lifted, bridges, size estimates);
`04-data-layout.md` 4.1 (pools, registers, invariant, no inlining, the rule for wrappers on return paths) and 4.4
(tests, binary type tests, disjointness); `05-02-generated-code-and-vm-state.md` (registers and per-scalar cells as
linkage entries, `BoolCell` for `bool` scalars); `05-03-class-loading.md` (struct records at the class level, one loader
per struct-global bridge unit); `05-04-compiler-runtime-allowlist.md` (10.2's rows); `05-05-calls.md` (host functions
with records, bridges, primary records); `05-06-traps.md` (record crossings; host entries clear reference registers);
`05-09-redefinition.md` (refinement 14); `05-10-snippets.md`; `05-11-threading-and-snapshots.md` (engine struct types as
snapshot inputs, registers per VM); `05-14-determinism.md` (bit-exact vector and `quat` operations);
`05-15-declared-java-classes.md`; `06-testing.md` (`RegisterDiscipline`, the child-JVM allocation measurement, the new
directives, the warm-up markers); the index `docs/design/README.md`.

### Step 39 — Final check (small)

**Goal.** Verify the milestone as a whole before the implementation review.

**Work.**

- `./mvnw -B verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean tree; the examples' transcripts.
- The traceability table below: each design section's step is done, and each refinement and amendment is in the
  documents of steps 37 and 38.
- Every new diagnostic has its entry and at least one script test; E0246 and E0249 are under "Retired codes"; no
  script still carries the auxiliary error of the front-end steps (`grep -r keepFromRunning`).
- A sweep for stale comments and Javadoc mentioning "until milestone 4", `unit`, `ResultMatch`, `NonNullMatch`,
  `stackEmpty`, E0246 or E0249 (`grep -rn`), fixed where found.
- Every `IllegalStateException("not lowered")` or "not supported until step" placeholder added by this plan is gone or
  unreachable by construction.
- The root `README.md`: its "**Status:**" line says what M4 adds (structs, sum types, `Option` and `Result`,
  pattern matching, vectors, records at the Java boundary), in the style of the line as it stands.
- `docs/MILESTONES.md` is left to the main session.

**Documents.** Fixes, and the root `README.md` status line.


## Risks

| Risk | Mitigation |
|------|------------|
| **A register read separated from its call** (a later change inserts code between a call and its reads, or between the writes and the return), silently corrupting values | Lowering emits the reads as the hidden `let`s right after the call (step 5); `RegisterDiscipline` checks every generated class of the script suite, with compound-returning callees identified by their register writes (step 5); `ReturnRegistersTest` covers re-entrancy, host callbacks, bridges and two threads (steps 5, 29, 30); design 17's rule is written into `04-data-layout.md` (step 38) |
| **Stack map frames** at joins of reference pools or tree paths merge to `Object` and fail verification | Pools are per JVM class (7.1); bindings use the same locals on every path (7.7); every suite class is verified (`ClassFile.verify`) by the runner |
| **Checkstyle complexity** from switches over sealed types with many new cases | New cases are grouped under sealed sub-interfaces (`Compound`, `Lowered`), each group handled by its own method (conventions) |
| **Exponential pattern analysis** stalls a compilation | One budget object for usefulness and trees, per match and per module (steps 13, 15); lazy alternatives and refinement 7; adversarial `UsefulnessTest` and `DecisionTreeTest` cases |
| **Front-end steps leave valid programs that the back end rejects** (steps 2, 3, 10–15) | Each such step says what it tests instead; no test compiles those programs; the emitter throws a clear `IllegalStateException`, never emits wrong code; step 39 checks that no placeholder remains |
| **The expected-type refactor** (step 9) touches every binder | One entry point with a nullable expected type, the old signature kept; `CheckerTest` per position; the whole suite runs in the step |
| **Spilling** changes evaluation order or counts | 7.5's algorithm is specified to the evaluation point; `SpillingTest` checks both the empty stack (by a walker) and the order and counts (by side effects) for each site and point |
| **Warm-up gaps**: `RuntimeWarmUpTest` fails as soon as an allowlisted member is not called directly, and `WarmUpCoverageTest` when a path spins a `LambdaForm` | Every step that adds a member or a host-facing path adds its warm-up in the same commit (conventions); step 34 audits 10.4's list |
| **Fixture classes not reachable** by the generated code (exports, `FixtureClassesTest` opening the package) | New fixtures go into the existing fixtures package and its lists; `FixtureClassesTest` and the README check run in each step |
| **Layouts not deterministic** (map iteration order) | `Layouts` and the recorded descriptions use declaration order and `LinkedHashMap`; `LayoutTest` compares two computations; background compilation tests already compare bytes |
| **`LambdaForm`s spun by struct globals' proxies** on first use | Fixed proxy shapes `()Object`, `(Object)V`, warmed up by `RuntimeWarmUp` (step 32), checked deep by `WarmUpCoverageTest` |
| **Benchmark thresholds missed** (registers' bounds checks and barriers) | The noise rule decides; a miss is recorded for the review, not tuned away (step 36); design 16 lists the alternatives (inlining, a record with trusted fields) |
| **Step size**: steps 4, 5, 6, 7, 13, 16, 26 and 32 are near the limit | Each is one theme; the plan review already split the largest steps. If an agent finds its step over the limit, it records an amendment splitting it at a boundary of its own text (front end and back end, or one sub-feature), each part green |
| **Unsafe publication of engine struct types**: an engine `StructSymbol` gets its fields after construction (set once, not final) and is read by compilations on other threads | Its fields are defined before `build()` returns, and it is reached only through the engine's final fields, so the freeze of `build()` publishes it (step 26); background compilation tests run engine structs on other threads |
| **Interim rules drift**: a step changes a rule that a later step's files assume (E0246, E0247, E0248, E0249, E0206, E0262, E0279) | One table, "Interim rules", gives the rule and its files per step; each step's text follows it, and the step that changes a rule changes its files |
| **Spotless rewrapping** long Javadoc and string templates | Doc comment lines under 116 columns; `./mvnw spotless:apply` before `verify` |

## Dependency sketch

```
1 layouts, registers
└─ 2 struct declarations ─ 3 struct expressions ─ 4 locals, parameters ─ 5 returns, globals of modules, if values
   └─ 6 methods, constants ─ 7 sum types ─ 8 Option, Result, Some, (), never ─ 9 expected types
      └─ 10 pattern syntax ─ 11 pattern binding ─ 12 structural patterns ─ 13 usefulness ─ 14 class cells
         └─ 15 trees ─ 16 match compilation ─ 17 Java type and enum tests ─ 18 f32, string
            └─ 19 spilling ─ 20 mapped calls materialised ─ 21 Result values, statement rule
               ├─ 22 operators
               ├─ 23 vectors ─ 24 vector methods ─ 25 indexOf, parse
               └─ 26 engine structs ─ 27 records from Java ─ 28 records to Java ─ 29 host functions
                  └─ 30 bridges ─ 31 record snippets ─ 32 struct globals, VM side ─ 33 struct globals, scripts
                     └─ 34 allocation, coverage ─ 35 turrets ─ 36 benchmarks ─ 37 language ─ 38 design ─ 39 final
```

Steps run in numeric order. Operators (22) and vectors (23, 24) need only steps up to 9 and 16 (vector patterns), and
could move earlier; records (26–33) need vectors (23) for `Position`. Main ordering decisions: the back end of structs
(4, 5) comes before methods and sum types so that every later feature lands on running code, and compound `if` and
block values (design 7.5 rule 7) come with returns (5), before any later step needs them; `Some` and the type `()`
(8) come before expected types (9), which `None`, `Ok` and `Err` need; patterns are split into syntax (10), binding
(11, 12), usefulness (13, 14), trees (15) and emission (16–18) because each is large; spilling (19) comes before the
materialisation of mapped calls (20), so that E0249 is retired by the mechanism that replaces it and materialised
calls always start on an empty stack; host-facing record work (26–33) comes last among features because it builds on
every value form.

## Traceability

| Design section | Step |
|----------------|------|
| 1.1 Declaration | 2 (fields, types, names), 6 (methods) |
| 1.2 Construction | 3 (binding, E0251 for `new`), 4 (compilation) |
| 1.3 Equality | 3, 4 |
| 1.4 Fields and mutation | 3, 4, 5 (module variables), 28 (E0263), 33 (globals, E0240) |
| 1.5 Methods, `toString` | 6 |
| 1.6 Strings and Java objects in structs | 4 |
| 1.7 Limits | 1 (constants), 2, 7 (variants), 8 (cycles through `Option`), 26 (records) |
| 1.8 Constant expressions | 3 (scalar defaults), 6 (struct constants, E0281), 7 (variants), 23 (vectors) |
| 2.1–2.3 Sum types | 7 |
| 3.1 `Option` and `T?` | 8, 11, 13 |
| 3.2 `Result` is a value | 8 (E0248 narrowed), 21 |
| 3.3 Mapped Java calls | 19 (E0249), 20 (E0246, materialisation), 21 (E0248, W0006, `let _`, E0206) |
| 3.4 Expected types | 9, 28 (Java arguments) |
| 3.5 Never | 8, 16 (`never` arms) |
| 3.6 Searching and parsing | 25 |
| 3.7 `()` | 2 (E0280), 8, 9 (`Ok()`, `Err()`), 12 (E0256) |
| 4.1 Grammar | 10 |
| 4.2 Patterns and their types | 10, 11, 12, 23 (`vec2(...)`), 26 (records not patterns) |
| 4.3 `null` in patterns | 11, 13 |
| 4.4 `match` | 10, 11, 13, 16, 21 (statement arms) |
| 4.5 `if let` | 12, 13, 16 |
| 4.6 Exhaustiveness, cells, budget | 13, 14 (class cells), 15 (tree budget), 26 (struct records) |
| 4.7 NaN and zeros | 18 |
| 5 Operator definitions | 22 |
| 6.1–6.4 Vectors | 23, 24, 27, 28 (records mapped to vectors) |
| 7.1 Layouts | 1, 5 (recorded), 7 |
| 7.2 Locals and debugging | 4 |
| 7.3 Parameters | 4 |
| 7.4 Return registers | 1 (runtime), 5 (lowering, discipline), 29, 30 (tests) |
| 7.5 Lowering | 4 (rules 1–5), 5 (rules 6 and 7), 7 (rule 5 for sum types), 16 (rule 7 for `match`), 19 (rule 8, spilling), 20 (materialised calls) |
| 7.6 Module and global variables | 5, 32, 33 |
| 7.7 Match compilation | 15, 16, 17, 18 |
| 7.8 Mapped calls as values | 20, 21 |
| 7.9 Vectors | 23, 24 |
| 7.10 Names and stack traces | 6, 22, 30 |
| 7.11 Size estimates | 4, 5, 16, 27, 28, 30, 34 |
| 8.1 Declaring | 26 |
| 8.2 Crossing in generated code | 27, 28, 29 |
| 8.3 Crossing at the host entry | 4 (rejection), 8 (E0279), 30 (bridges), 31 (snippets), 32, 33 (globals) |
| 8.4 The sandbox | 26 |
| 9 VM, modules and snippets | 2 (module types), 26 (engine types), 30, 31, 32 |
| 10.1 Support classes | 1, 18, 24, 25 |
| 10.2 Allowlist | 1, 18, 24, 25 |
| 10.3 Traps | 27, 28 (Javadoc), every step's trap scripts |
| 10.4 Warm-up | 1, 5, 6, 16, 17, 18, 20, 22, 23, 24, 25, 27, 28, 29, 30, 31, 32, 33, 34 (markers, audit) |
| 11 Diagnostics | the tables above; each step |
| 12 Public API | 26, 30, 31, 32 |
| 13.1 Fixtures | 14, 20, 26, 27, 28, 29, 33 |
| 13.2 Directories | each step; 34 (audit) |
| 13.3 Changed scripts | 2, 8, 9, 10, 11, 12, 13, 16, 19, 20, 21, 23, 25 |
| 14 `LayoutTest` | 1, 5 |
| 14 `UsefulnessTest` | 13, 14, 26 |
| 14 `SpillingTest` | 19 |
| 14 `MatchBytecodeTest` | 16, 17, 18 |
| 14 `NoAllocationTest` | 5, 7, 8, 16, 20, 23, 24 (bytecode), 34 (measured) |
| 14 `ReturnRegistersTest` | 1, 5, 29, 30 |
| 14 `VectorMathTest` | 24 |
| 14 `NumbersTest` | 25 |
| 14 `RecordMappingTest` | 26, 27, 28, 30, 31 |
| 14 `GlobalStructVariableTest` | 32 |
| 14 `SandboxAuditTest` | 1, 18, 24, 26 |
| 14 `CompilerLimitsTest`, `ScriptStacksTest`, `LocalVariableTableTest` | 4, 5, 6, 16, 22, 30, 34 |
| 15 Example | 35 |
| 15 Benchmarks, noise rule | 36 |
| 16 Alternatives | 38 (recorded in the design chapters where relevant) |
| 17 Later milestones | 38 (the register rule in `04-data-layout.md`) |
| 18 Documentation | 37, 38, 39 (root `README.md`) |
| Final check | 39 |

## Amendments during implementation

1. **Scalar details (step 1).** A `bool` scalar of a struct field (or of a scalar `bool` value) has `jvmClass`
   `boolean` and kind `INT`, as a `bool` parameter is passed today; `int` pool slots of a sum type are `int` with type
   `i32`, whatever the variants store in them. Pool slots are named `int0`, ..., `float0`, ..., and `ref0`, ...; the
   reference slots are numbered across all reference pools in layout order, not per class. A reference pool slot's type
   is the nullable form of the type that first used its class. In codegen, `JvmTypes` rejects `ResultType` with the
   same `not lowered` error as the three new types, since a `Result` is now a script value that lowering takes apart.
2. **Struct declarations (step 2).**
   - `StructDeclaration` has a `broken` flag: a declaration with a syntax error in its body is kept, with the fields
     parsed before the error, so that its name stays declared. `export struct` at the top level is E0108 and the
     struct is kept. `struct` joins the keywords where error recovery stops, and a block missing its `}` ends before a
     `struct` in the first column, as before a `fn`. `TokenStream.splitGreater()` returns the current token after the
     split; the parser then expects `>`.
   - **Erroneous structs.** A struct that is broken, has no field, has a field whose type has an error, lies on a
     reported cycle, exceeds a limit, or contains an erroneous struct is erroneous: after the type pass its name
     resolves to the error type in `TypeResolver` (so its uses as a type report nothing more), while it stays a
     `StructSymbol` of the module scope (E0231 as a value, E0214 for a local of its name). Only valid structs ever
     get a layout.
   - **Limits without `Layouts`.** `TypeContainment` measures each struct's depth and scalar count in the depth-first
     walk's finish order, with explicit stacks and no recursion, and never asks `Layouts`: a valid-depth type can have
     exponentially many scalars (32 levels of two-field structs, declared outermost first), which `Layouts` would
     build before E0258 could be reported. Steps 7 and 8 extend `TypeContainment.containedStruct` (the edges of the
     walk) and `measure` (sizes of sum types, `Option` and `Result`).
   - **Cycles.** The walk is a coloured depth-first search from each struct in declaration order; each back edge is a
     cycle, reported once per member set. A struct of a cyclic group that lies on no reported cycle is erroneous
     silently, since it contains an erroneous struct.
   - **Name clashes.** Types are declared before functions, constants and module variables, so a function, constant
     or module variable named like a type gets E0214 whatever the source order (as a constant named like a function
     already does).
   - E0234's constant is `TOO_MANY_PARAMETER_SLOTS`; a parameter whose type has an error counts one slot. The
     compilation's `Layouts` instance is `BindingContext.layouts()`. E0259's template takes the limit as an argument
     (`Limits.MAX_NESTING`); the message is unchanged.
3. **Struct expressions (step 3).**
   - **Assignments to a field of a value that is not a variable.** The parser keeps only paths as assignment
     targets (E0107 for any other, since milestone 2), so `origin().x = 1` and `Point { x: 1 }.x = 2` are E0107 and
     `structs/assignFieldOfCallResult` asserts E0107. The binder's `... because it is not a variable` remains for a
     path whose root is a value but not a variable; no such root exists until struct constants (step 6), struct
     records read from Java (steps 27–28) and struct globals (step 33).
   - **`FieldSymbol`** is a final class compared by identity, no longer a record: its default is resolved after the
     symbol exists. `hasDefault()` says whether one is written, `defaultBound()` whether it has been bound, and
     `defaultValue()` is the folded `Literal` (a `NullLiteral` for `null`), or `null` without a default, before
     binding and after an error. A construction meeting a field with an erroneous default is erroneous silently.
   - **Default order.** Defaults are bound after the top-level constants and before `endFoldingConstants`, so that a
     module variable named in a default is E0226 and a constant declared later is no E0225
     (`BindingContext.inFieldDefault`). Defaults of struct-typed fields (E0226 in this step) are bound after all
     others, so that a construction in one sees every scalar default. A construction bound before the defaults, which
     only a top-level constant's initialiser can hold, gets an `ErrorExpression` for each default not bound yet:
     constructions never fold in this step, so the constant is E0226 and nothing reads the placeholder.
   - **Construction paths.** A construction whose path is a name of a type that is not a struct is E0251: `'i32'
     cannot be constructed: it is not a struct`, or `'Hero' cannot be constructed: it is a Java class; write 'new
     Hero(...)'` for a declared class; an unknown name or a dotted path (until step 7's variants) is E0229. Its
     initialisers are still bound. E0260 is reported on the path, and not at all when an unknown field was given (a
     misspelt field is one mistake). Calling a struct's field, `p.x()`, is E0208 (`a value of type 'i32' cannot be
     called`), as for a property.
   - **Parsing.** A construction counts as one postfix level of nesting, like a call; after a syntax error inside
     it, the parser skips to its `}` (not past a `;`), so that statement recovery does not take that `}` for the end
     of an enclosing block.
   - **Classes.** `StructBinder` binds constructions, field reads and struct equality;
     `MemberResolver.resolveFieldTarget` returns a sealed `FieldTarget` (`JavaField` or `StructField` with the bound
     receiver), from which `AssignmentBinder` finds the root by unwinding `FieldRead`s. `PlaceRoot` is nested in
     `FieldPlace`. A `FieldStore` into a module variable counts as a use of it in `CallGraph`, so
     `InitialisationOrder` reports a call that stores into a field before the variable's initialiser runs (E0239).
4. **Struct values in locals and parameters (step 4).**
   - **Hidden locals only when needed.** A field read of a value that is not a local stores its target's scalars in
     hidden locals only when a scalar outside the field has an effect; otherwise it is the field's slice of the
     target's scalars, so `hero.position.x` on a `var` reads `hero$position$x` directly. A construction stores its
     initialisers that are not pure only when those, in written order, would not keep their order once arranged in
     layout order. An equality stores the scalars that are not pure only when one of its scalars has an effect.
     Besides `Purity.isPure`, `Purity.hasNoEffect` (a literal or a read of any local) says which scalars may be left
     out or reordered without being stored.
   - **Declarations.** `let p = value;` becomes the value's prelude and one `VariableDeclaration` per scalar local
     (a local's own scalars cannot be read by its initialiser); only assignments and field stores of compound values
     use `ScalarAssignment`. The prelude's hidden locals are declared in the enclosing block.
   - **Classes.** `internal.lowering`: `Expansion` (a prelude of statements, the scalars in layout order, and whether
     it completes normally) and `ScalarOperands`, which gathers the scalars of an operation's operands left to right
     and, before an operand with a prelude, stores the scalars gathered so far that are not pure. An operand that
     cannot complete normally ends the expansion, as M1's operand sequence does. `Lowerer` is now an instance, one
     per module or snippet, with its own `Layouts`; `ModuleClassEmitter` and `SnippetClassEmitter` give a
     `MethodDescriptors` (with its own `Layouts`) to every method through `ClassContext` and `EmissionContext`.
   - **Host calls.** `HostCalls.ExportedCall` is a sealed interface of `Callable` (with its call site) and
     `NotCallable` (with the first compound type); `VmRuntime.exportedCall` returns the `Callable` or throws, after
     the checks for an unknown module, a module being installed and an unknown function.
   - **E0209 for locals.** A function's or snippet's slots are counted as the sum over every local it declares
     (parameters, declarations, `if let` scrutinees and bindings), as if no slot were reused: this overestimates
     only for a method whose code is too large anyway, since each local is stored by an instruction of at least one
     byte. The check runs before the code-size check, so its message wins. A snippet gets `module is too large to
     compile: the snippet needs more than 65535 local slots`.
   - **Not lowered yet** (`IllegalStateException`): besides a call of a function returning a compound value and
     `MethodDescriptors` for such a function, a compound `return`, a field store into a module variable, and a block
     or `if` whose value is compound (rule 7, step 5).
5. **Struct returns and struct module variables (step 5).**
   - **Lowered-only nodes** carry a `SourceSpan` like every bound node: `RegisterRead(kind, index, type, span)` and
     `RegisterWrite(kind, index, value, span)`. Both sealed groups `Lowered` live in `BoundExpression` and
     `BoundStatement`; `Operands.of(BoundStatement.Lowered)` lists their operands for the walkers.
   - **Rule 6 without needless locals**, as amendment 4 does for the other rules: a compound `return` stores in
     hidden locals only the scalars that are neither literals nor local reads (`Purity.isLocalReadOrLiteral`), and
     only when the value has more than one scalar; the register writes then hold only local loads and constants, as
     `RegisterDiscipline` rule (c) requires. A call of a compound-returning function stores its result and every
     register in hidden locals named `returned`.
   - **Compound module variables.** The cells are scalar `ModuleVariableSymbol`s (`ModuleVariableSymbol.scalar`),
     linked by one `LinkageRequest.ModuleVariable` each. An initialiser that can complete normally becomes a
     synthetic function `$init$name` (no parameters, the variable's type, body `{ return init; }`) that the lowering
     appends to the module's functions; the module initialiser assigns the call's scalars to the cells with a
     `ScalarAssignment` of `CellPlace`s. An initialiser that cannot complete normally is lowered as a discarded value.
     `ModuleSizeCheck` names such a function "this statement" in its size diagnostics, as for the module initialiser.
   - **Top-level statements stay whole.** The lowering of a top-level statement that expands into several
     statements is wrapped in a `BlockStatement`, so that `ModuleSizeCheck.splitIntoMethods` never puts a call and
     the reads of its registers in different methods.
   - **Effects.** `Purity.hasNoEffect` also counts a module variable read (a cell load), so a field read of a module
     variable reads only the field's cells.
   - **Declared types.** `BoundModule` gains `types`, the valid structs in declaration order
     (`TypeDeclarationBinder.declaredTypes()`), from which `Compiler` records `CompilationResult.layouts()` through
     `LayoutDescription.of(Type, Layouts)` (sum types join in step 7). `Compiler.generate` takes the facts of a unit
     as one record (`UnitFacts`), to stay within seven parameters.
   - **Classes.** `internal.lowering`: `RegisterTransfers` (rule 6 and the reads after a call), `ResultLocals`
     (rule 7), `ModuleVariableScalars` (the scalar cells of each compound module variable, their places and reads).
     `internal.codegen`: `RegisterEmitter` (register reads and writes); `VariableEmitter.loadCell` and
     `storeInLoadedCell` for the cells of a `ScalarAssignment`.
   - **Tests.** `ReturnRegistersTest` uses the declared class `ProbeGadget` rather than `Hero`: the fixtures'
     package is not exported to the script class loaders outside the suite. `ScriptStacksTest` runs a module in a
     VM to get the frames of the trap; the initialiser of a struct module variable shows as the module initialiser.
     `RegisterDiscipline` lists no support callee yet. `RuntimeWarmUp`'s struct also has a `bool` field.
6. **Methods, `toString` and struct constants (step 6).**
   - **Parsing.** `self` in an expression parses as a name, which only a method's parameter declares. A `fn` in the
     first column of a line is not a method: it ends a struct missing its `}`, as it ends a block. A struct whose body
     is nested too deeply is kept, broken, with its methods abandoned (`StructDeclaration.abandoned()`).
   - **Method declarations.** `TypeDeclarationBinder.declareMethods(FunctionBinder, Map)` creates each method's
     symbol with `FunctionBinder.declareMethod` and records it for the Checker, which binds the bodies of functions
     and methods in source order, a struct's methods at the struct's place: `BoundModule.functions` holds both.
     A method whose first parameter is not `self` is E0112 only when no later parameter is `self`; otherwise only
     E0113 (one mistake, one diagnostic). Either way, and for a broken header, its signature is unknown, so its
     calls report nothing. A method named like a field or an earlier method (E0214) is left out of the type, its
     body still bound. The `self` of an erroneous struct's methods has the error type. `TypeSymbol` also has
     `span()`; `FunctionSymbol.qualifiedName()` is `Money.dollars` for a method, used by E0234, E0239 and the size
     diagnostics; `FunctionEmitter.methodNameOf` gives `Money$dollars`.
   - **Calls through the type.** `Money.dollars(m)` is E0231 like `Money.dollars`, its arguments still bound.
   - **Invalid `toString`.** After E0268, `print`, `string(...)` and interpolation of the struct report nothing more.
   - **Constant values.** `CompoundConstant(Type type, List<@Nullable Object> scalars, SourceSpan span)` is a bound
     node of the group `BoundExpression.Compound`; `ConstantSymbol.value()` and `FieldSymbol.defaultValue()` (now a
     `BoundExpression`) hold it, each use getting its own span (`ConstantFolder.expressionOf`). `ConstantFolder`
     takes the compilation's `Layouts`. A field read of a constant struct used as a value on its own folds only to a
     struct or to a non-null `i32`, `f32`, `bool` or `string`; a field of another type (`string?`, a Java class) is
     constant only copied into a construction. The budget is charged the scalar count of each construction folded
     and of each field read; a use of a constant copies nothing and is not charged.
   - **Cycles.** `ConstantResolution` resolves the constants in source order, then the defaults in declaration order,
     and reports a cycle on its member resolved first (so on its first constant in source order, or its first
     default when it has none), which gives the design's example its message whatever the source order. A cycle
     meeting a member of a cycle already reported is erroneous silently. A default that needs itself (`struct S { f:
     i32 = S {}.f }`) names itself as its path. A constant reached from a default is bound as top-level code, where
     E0225 applies; a module variable named by a declaration bound inside another is that declaration's E0226.
   - **Assigning a field of a struct constant** is E0216 `cannot assign to 'origin.x' because it is not a variable`
     (`structs/assignConstantField`).
   - **Tests.** `CheckerTest`'s interim cases `aStructTypedDefaultIsNotConstant` and
     `aConstructionInAConstantIsNotConstant` assert the folding instead. `structs/defaultUsesLaterConstant` also uses
     a later struct constant. Field names avoid the keywords `from`, `start` and `end`.
7. **Sum types (step 7).**
   - **Syntax.** `StructDeclaration` and `EnumDeclaration` implement the sealed `TypeDeclaration` (`name`,
     `nameSpan`, `methods`, `broken`), which `TopLevelItem` permits. `EnumDeclaration` has a `broken` flag like
     structs: a sum type with a syntax error is kept with the variants before the error, the rest of its body
     skipped (a syntax error inside a variant's brackets skips past their closing bracket first). `VariantForm`
     lives in `internal.syntax`, which declares the forms. A variant's brackets hold at least one field, with an
     optional trailing comma (`Hit { }` and `Heal()` are syntax errors); positional fields are named `0`, `1`... with
     their type's span as name span. Methods follow the variants, with or without a comma after the last one.
   - **Symbols.** `TypeSymbol` is a sealed `Symbol` (`StructSymbol`, `SumTypeSymbol`) with `description()` (`a
     struct`, `an enum`, used by E0231 and E0216), `type()` and `TypeSymbol.of(Type)`; sum types are in the module's
     scope like structs. A variant that is E0214 (duplicate) or E0215 (predeclared name) is left out of the type,
     its tags numbering the variants kept; a sum type left without variants (E0114) is erroneous. A method named
     like a variant is E0214, as one named like a field. `TypeContainment` labels its steps `Variant.field` and
     `Variant.0`, and sizes a sum type by kind and by JVM class of its reference slots, as the layout does; the size
     diagnostics are reported in the order depth (E0259), variants, then values (E0258).
   - **Constructions.** `VariantBinder` binds the three forms (`Outcome.Hit { ... }` through `StructBinder`'s field
     rules, `Outcome.Heal(...)`, `Outcome.Miss`). The construction's name in E0204, E0260 and E0230 for an unknown
     field is `Outcome.Hit` (`'Shape.Rectangle' expects 2 arguments but got 1`); E0230 for an unknown variant names the
     sum type (`'Outcome' has no member 'West'`). A variant of an erroneous sum type reports nothing. A method called
     through the sum type is E0207, as for structs. `VariantConstruction.fieldIndexOf(FieldSymbol)` and
     `Layouts.fieldSlots(Type, int tag, int fieldIndex)` place a field's scalars in the layout.
   - **Equality.** `ScalarPairs` builds the comparisons for structs and sum types. A sum type none of whose variants
     has fields compares only its tags; a sum type with one variant compares its tag and that variant's slots with
     no switch. `SwitchValue` therefore needs at least two cases, and carries a span for diagnostics like every bound
     node; `Operands.of(Lowered)` gives its operands to the walkers. `ModuleSizeCheck` estimates its `tableswitch`.
   - **Parser recovery test** cases are in `ParserTest` (`enumsHaveTheExpectedShape`,
     `aVariantWithASyntaxErrorKeepsTheEnumBrokenWithTheVariantsBeforeIt`).
8. **`Option` and `Result` types, `Some`, `()` and `never` (step 8).**
   - **`never`.** `NeverType` is an enum with the one constant `NEVER`, as `NullType` is. A `let` without a written
     type whose initialiser has type `never` gets that type; the lowering drops it, as it drops every statement after
     one that cannot complete. `Layouts` gives `never` an empty layout, like `()`, so that a value that is never made
     (`Some({ return 1; })`, the result locals of a block of type `never` assigned to a struct) needs no scalars;
     `JvmTypes` maps it to `void`, since such a value leaves nothing on the stack; `Cells` has no cell for it. An
     untyped snippet whose value has type `never` runs it as its last statement, as for a value of type `()`.
     `commonType` needs no change: `widerOf` already ignores a `never` branch, since `never` is assignable to the
     other branch's type.
   - **Built-in variants.** `VariantBinder` binds them (`isBuiltinVariant`, `bindBuiltinCall`, `reportBuiltinName`),
     reached from `ExpressionBinder` when no script or global declaration has the name. `Some(null)` is E0262 (`the
     type of 'Some' cannot be inferred here; ...`): `null` gives no type. `Some(1, 2)` is E0204. A built-in variant in
     the wrong form is E0278, as a declared one: `variant 'Some' has positional fields; write 'Some(...)'` (likewise
     `Ok`, `Err`) and `variant 'None' has no fields; write 'None'`; the arguments of `None(...)`, `Ok(...)` and
     `Err(...)` are still bound. `Some()` is a `VariantConstruction` without values, its field of type `()` having
     no scalars. A call of a conversion (`f32(...)`) is bound without the extra frame of the other predeclared calls,
     which `CompilerStackTest`'s deepest nesting of conversions cannot afford.
   - **`BuiltinVariants`** serves every sum type, declared or built in: `variantCount`, `nameOf` and `fieldsOf`
     (from which `Layouts.variantsOf` builds every sum layout). Its fields of `Some`, `Ok` and `Err` are made anew on
     each call, so `VariantConstruction.fieldIndexOf` finds a field by name, unique in a variant.
   - **E0246 on script values.** `if let` over an `Option`, or over a `Result` that is not a mapped call, is E0246 on
     the pattern whatever the pattern (a name and `_` included), and its binding gets the error type.
   - **E0279** is reported by `SnippetBinder` on the value of an untyped snippet (typed snippets cannot expect a
     compound type yet), where E0254 for `null` is also checked.
   - **Containment.** `TypeContainment` gives a member one edge per struct or sum type its type contains through
     `Option` and `Result` arguments, left to right; it measures `Option` and `Result` as sum types of their variants
     (`Some(T) | None`, `Ok(T) | Err(E)`), recursively over the type arguments of one member, which the parser's
     nesting limit bounds; a scalar type has depth 0, so an `Option` is one level of nesting.
   - **Tests beyond the step's list:** `options/optionConstant`, `optionModuleVariable`, `builtinVariantForms`,
     `someOfNull`, `someArgumentCount`, `optionNestedTooDeeply` (E0259), `optionTooManyValues` (E0258),
     `results/resultCycle`; `syntax/greaterSplitShift`, `greaterSplitGreaterEqual`, `greaterSplitTripleShift` and
     `greaterSplitTripleShiftAssign` are the `>>`, `>=`, `>>>` and `>>>=` files (`greaterSplitInType` is `>>=`).
9. **Expected types (step 9).**
   - **Java arguments** get their expected types in step 28, not here: until then no Java parameter has an `Option`
     or `Result` type (nullable records come in step 28), so the rule could change nothing nor be tested, and it
     needs the candidates found before the arguments are bound, which `JavaMemberBinder` does not do today.
     Host-function arguments get theirs here, from the function's signature.
   - **Positions beyond 3.4's list:** `const` with a written type, fields' defaults, arguments of variants and of
     methods. An expected type that is not an `Option` (for `Some`, `None`) or a `Result` (for `Ok`, `Err`) counts as
     none: `let n: i32 = None;` is E0262; the error type as expected type gives an erroneous construction silently.
   - **Binding order.** An `if` used as a value binds all its conditions first, then, without an expected type, its
     first branch whose value needs none (`VariantBinder.needsExpectedType`, a walk of the syntax with an explicit
     stack) and whose type is neither `never` nor erroneous, then the others with that type; `==` and `!=` bind the
     right operand first when only the left one needs an expected type; an assignment resolves its place before its
     value. Diagnostics are sorted by position, so the order shows nowhere else. The binder adds no stack frame per
     level of nesting: `bind(Expression)` does not delegate to the new overload, the operands of binary operations
     are bound in `bindBinary` itself, and an arm of an `if` value is bound through
     `IfConditionBinder.bindValueBlock` rather than a `Function`.
   - **Limits of formed types** (orchestrator decision, design 1.7): E0258 and E0259 were checked only on declared
     types, so an `Option<Big>` or `Result<Big, Big>` of a 127-scalar `Big`, or 33 levels of nesting through an
     `Option` around a declared type, passed unreported. `TypeDeclarationBinder` hands its `TypeContainment`, once
     checked, to `TypeResolver.checkLimitsWith`, which from then on measures every `Option` and `Result` it forms
     (`TypeContainment.fitsLimits`) and reports on the type syntax under the displayed name, the type then being the
     error type; field types of declared types are not measured again, their type's own check covering them.
     `SnippetBinder` measures from the start with an empty containment. `Some(v)` without an expected type measures
     the `Option` it forms and reports on the construction; an expected type was measured where it was written.
10. **Pattern syntax and `match` parsing (step 10).**
    - **Syntax.** `Pattern` groups `LiteralPattern`, `NumericConstantPattern`, `RangePattern` and `NullPattern` under
      the sealed `Pattern.ValuePattern`. A name followed by a name, `_` or `<` starts a type pattern (`Hero h`,
      `Hero _`, `Option<i32> o`; no `?`). `i32` or `f32`, `.` and a name that no `.`, `(` or `{` follows is a
      numeric constant, whatever the name (the binder checks it). A `-` not followed by a number or a numeric
      constant is E0102 `expected a number`. Struct and positional patterns accept a trailing comma, as
      constructions and calls do. A single name is always a `BindingPattern` (the binder decides whether it names
      a unit variant). E0111 is reported just after the previous token (`if let = x` at the end of `let`, design
      13.3); for a string with interpolations it is `expected a pattern, found interpolated string`, on the whole
      string. Inside a struct pattern, E0102 lists the tokens due: `expected ':', ',' or '}'` after a field name,
      `',' or '}'` after a field's pattern, `an identifier, '..' or '}'` at a field's start; a missing arm
      separator is `expected ',' or '}'`.
    - **Recovery.** After a syntax error inside a struct pattern, the parser skips past its `}` by matching braces
      (past `;`), so that `if let text { print(1); }` gives one error and its `}` closes nothing else; an `if let`
      whose pattern is broken and not followed by `=` leaves the rest to the statement's recovery rather than
      parsing a scrutinee. After a syntax error in its arms, a `match` skips past its own `}` the same way. `match`
      joins the keywords where statement recovery stops at the start of a line.
    - **Binding.** An `if let` with a pattern that is not one of milestone 3's binds nothing (its block is bound
      without bindings). A `match` binds only its scrutinee (with `bindScrutinee`), not its guards nor arm bodies,
      so that names its patterns would bind report nothing; `ExpressionBinder.bindMatch` serves the value and the
      statement (an `ExpressionStatement` of the erroneous `match`).
    - **Tests.** `java/results/matchOnMappedCall` exists from this step (E0246 on each arm of a `match` over a
      mapped call, no E0248); step 12 rewrites it. `ParserTest`'s tests of keywords that have no feature yet use
      `start` instead of `match`.
11. **Pattern binding: `match` and non-structural patterns (step 11).**
    - **E0271 moves to step 12.** In this step a top-level pattern binds at most one name per alternative (a name or
      a type pattern; alternatives each bind their own), so no script can bind a name twice before structural
      patterns exist, and the suite needs a script for each code. Step 12 adds the code, its check in
      `PatternBinder.bindVariable`, its entry and `patterns/nameBoundTwice`.
    - **Bound nodes.** Every `BoundPattern` carries its `SourceSpan` (step 13 reports W0004 on patterns); the
      literals, ranges and `Null` form the sealed group `BoundPattern.Value`. `BoundStatement.If` and
      `MatchStatement` form the sealed group `BoundStatement.Branching`, so that the statement switches stay within
      the complexity limit. `MatchStatement` also has `completesNormally`, like `If`:
      `ExpressionCompletion.matchCompletesNormally` (the scrutinee completes, then some arm whose guard, if any, and
      body complete; a `match` without arms does not complete). A `match` value without arms has type `never`.
    - **Statement arms.** In a `match` statement, an arm body written as a block is a statement block (the statement
      rule of its trailing expression applies, as for `if`); a body written as an expression is bound as a value of
      any type (interim E0206 rule). A trailing `match` of a block bound as a statement is a `MatchStatement`, like a
      trailing `if`.
    - **Shared branch binding.** `ExpressionBinder.bindBranches(ValueBranches, Type)` binds the branches of an `if`
      value and the arms of a `match` value (`ValueBranches`: count, `needsExpectedType`, `bind`); arms bind their
      pattern and guard first, in a scope of their own, then each body in a new scope declaring the same variables.
      `commonType(branches, keyword, parts)` reports E0211 with `'if'`/`branches` or `'match'`/`arms`
      (`DiagnosticCode.BRANCH_TYPES_DIFFER`, renamed from `IF_BRANCH_TYPES_DIFFER`).
    - **Mapped calls.** A `match` over a mapped call still reports E0246 on every arm and binds nothing else, as in
      step 10, so `java/results/matchOnMappedCall` is unchanged until step 12 (the interim table says so).
    - **Errors.** One error per pattern: binding stops at the first one, and the arm's pattern is `Invalid`. The names
      such a pattern would bind (names, type-pattern bindings, field shorthands; not predeclared names, types of the
      module nor `Some`/`None`/`Ok`/`Err`) are declared with the error type, so that their uses report nothing. A
      scrutinee of the error type accepts every pattern silently (a path pattern is then `Invalid` without a
      report). Bindings are checked with `checkDeclarable` (E0214, E0215, W0001) when first bound; a later
      alternative binds the first one's variable when the name and type match, so every alternative stores into the
      same locals.
    - **Wordings left open.** A range whose bounds have different types, or `bool` bounds, is E0202 `operator '..'
      cannot be applied to 'i32' and 'f32'` (`'..='` for inclusive ranges), on the range, before its check against
      the matched type. A `null` pattern on a non-nullable value is E0210 with `'T?'`; `string s` on anything but a
      `string?` is E0210 with `'string?'`. E0275 names the matched type without `?`. An unknown numeric constant is
      E0230 (`'i32' has no member 'maximum'`) on the whole constant. A path pattern whose type part names no type is
      E0229 on the pattern; one naming another type than the matched Java enum is E0210 with that name; an unknown or
      hidden constant, or a static field that is no enum constant (read through `Field.isEnumConstant`, which does not
      initialise the class), is E0230 on the pattern. A type pattern naming anything but a declared class or `string`
      (a struct, `i32`, a name with type arguments) is E0229 with the name.
    - **W0005** flags, among types, only declared Java classes: a binding named like a struct, sum type or built-in
      type is already E0214 or E0215, and a binding that cannot be declared gets no warning. It is not repeated for
      the same name in later alternatives.
    - **Disjointness.** `TypeRelations.provablyDisjoint(Class, Class)` works on Java classes, so that an opaque
      matched type is checked by its class too; an enum or record counts as final.
    - **Tests.** The bound-pattern tests are in `PatternBinderTest` rather than `CheckerTest` (whose step-10 `match`
      test is removed), with an enum fixture `TypeFixtures.Compass`; `match/hiddenEnumConstant` covers a constant
      hidden by the class declaration.
12. **Structural patterns and the general `if let` (step 12).**
    - **Bound nodes.** `BoundPattern.Struct` and `Variant` form the sealed group `BoundPattern.Structural`;
      `BoundFieldPattern` is a public record of its own. `Ok()`, `Err()` and `Some()` on a field of type `()` bind
      as a `Variant` whose one field pattern is a wildcard. `BoundCondition.PatternMatch` carries its `span` (the
      `if let`'s condition); `Lowerer.lowerCondition` (used by `ResultLocals` too) and `ControlFlowEmitter` reject
      it with `not lowered` until step 16.
    - **Paths** (`PatternPaths`). A single name is, in order: a built-in variant (E0210 `'Option'` or `'Result'` on
      another type); a variant of the expected sum type; a struct (E0210 if the value is not of it); an unknown
      variant of the expected sum type (E0230 `'Outcome' has no member 'Point'`). Otherwise a sum type's name is
      E0210 with that name, a name in braces or one that names any other type is E0229 (`Point { .. }` with no such
      struct, as type patterns do), and a name in parentheses that names nothing is E0210 with that name
      (`expected a value of type 'Hit', found 'string?'`, design 13.3's `Hit(a, b)`). A longer path whose type part
      is no sum type is E0229 with the type part. Every report is on the whole pattern; a struct or sum type with an
      error, or a value of the error type, reports nothing.
    - **Wordings.** E0273, E0274 and E0230 for an unknown field name the path as written (`'Heal' has 1 fields, but
      the pattern gives 2`, `the pattern of 'Point' does not mention 'y'; ...`); E0274 is on the whole pattern,
      E0230 and E0261 on the field's name. `Some()`, `Ok()` and `Err()` on a field that is not `()` are E0210
      (`expected a value of type 'i32', found '()'`), as their constructions are; `Heal()` on a declared variant is
      E0273. E0256 also covers a name inside alternatives directly in a `()` field (`Ok(x | y)`). The constant
      `OK_OF_VOID` is renamed `NO_VALUE_TO_BIND`.
    - **`if let`.** Form (a) excludes a name of a built-in variant and a name of a variant of the scrutinee's sum
      type, which are variant patterns; form (b) excludes a built-in variant's name as its inner pattern. The
      pattern of a `PatternMatch` is bound in a scope of its own, so that its bindings are checked against the
      scope of the arm's block (E0214, W0001), and declared there without a second check. An `if let` over a mapped
      call whose pattern is E0246 is a `PatternMatch` with an `Invalid` pattern, the names it would bind having the
      error type. E0210 for `Ok(p)` or `Err(p)` on a value that is no `Result` is now reported on the pattern rather
      than on the scrutinee (the files that pin it check lines only).
    - **Tests.** The structural binding tests are in `PatternBinderTest`; the `if let` forms by meaning are in
      `CheckerTest` (`anIfLetKeepsMilestoneThreesFormsByMeaning`), which also replaces the two E0246 tests of
      step 10 by the errors the patterns now get. `patterns/positionalPatternOnStruct` covers E0278's struct form.
      `CompilerStackTest` gets no `match` case: no `match` compiles before step 16, which should add one (binding a
      nested structural pattern costs two frames per level: `bindAt` and the struct or positional method).
13. **Usefulness: exhaustiveness, reachability and budgets (step 13).**
    - **`PatternResult(boolean checked)`.** `DecisionTree` does not exist before step 15, so the record has no
      `tree` component yet; step 15 adds `@Nullable DecisionTree tree`. `checked` is true only when the analysis ran
      in full: the scrutinee is not of the error type, no arm (or `if let` pattern) is `Invalid`, and the budgets
      held. `PatternResults.nodes()` lists the nodes in analysis order (source order), for tests. The component of
      `BoundModule` and `BoundSnippet` is `patterns`; `Lowerer` carries it over unchanged.
    - **Java class columns until step 14.** A type pattern naming the column's class or a supertype of it (by
      `Class.isAssignableFrom`) is a wildcard, so `Hero h` on a `Hero`, or `null | Hero _` on a `Hero?`, covers
      everything. Any other type pattern is the interim constructor `Constructor.ClassTest(DeclaredClass)`, compared
      by class like an `f32` literal: a class column is never complete (witness `_`), and a type pattern is
      unreachable only after the same type pattern or a wildcard. Missed warnings and a required `_` for sealed
      hierarchies are possible, never a false W0004. Step 14 replaces `ClassTest` with `Cell`.
    - **Classes beyond the step's list** (`internal.patterns`): `Columns` (the constructors per column type: argument
      types, complete sets, the missing constructor of a witness; the visible constants of an enum through the public
      functional interface `EnumConstants`, given by `BindingContext.visibleEnumConstants`, which now also holds
      `isVisibleEnumConstant`, moved from `PatternBinder`); `Head` (a pattern at the head of a column: `Wildcard`,
      `Alternatives` or `Constructed(constructor, arguments)`) and `PatternHeads`, which reads bound patterns as heads
      (4.3's non-null reading, `string s` and type patterns of a supertype as wildcards) and finds, once per match by
      a walk bounded by the nesting of types, the alternatives that refinement 7 reads as the true wildcard. Entry
      point: `PatternAnalysis.analyse(roots, EnumConstants, DiagnosticBag)`, called by `BindingContext.analysePatterns`
      from `Checker.check` (the top-level statements, then each function body as a `BlockStatement`, sorted by offset)
      and `SnippetBinder.bind`.
    - **No recursion per column.** Maranget's recursion goes one level deeper per column consumed, and a matrix can
      have far more columns than the type nesting limit allows levels, so `Usefulness` keeps an explicit stack of
      frames (alternatives, specialisations, default matrix), each rebuilding its witness from its child's
      (`UsefulnessTest` searches a row of 5,000 columns on a 128 KiB stack). Only `PatternHeads` and `Witness`
      recurse, once per level of a type.
    - **Charges.** Besides every matrix built, the analysis charges the one-column matrices it starts from (one unit
      per row) and each specialised row of the row under test (its width). An arm's alternatives in the matrix of
      earlier rows stay one row, expanded lazily. A match's diagnostics are held until its analysis completes, so a
      match past its budget reports only E0276; when one charge passes both budgets, the module's message is reported.
      Measured costs: a struct of `n` fields of `Option<bool>`, each `Some(true) | Some(false) | None`, costs 354,249
      units at `n = 10` and passes 1,000,000 at `n = 11`; one more field after them, left to `..`, makes `n = 10` cost
      708,539 (usefulness alone; amendment 15 gives the costs with decision trees, which `match/moduleTooComplex`
      relies on).
    - **Reports.** E0247 is reported on the scrutinee, as in M3. W0004 is reported on the whole pattern when every
      top-level alternative of an arm is unreachable, else on each unreachable alternative; `if let` patterns get the
      same check of their top-level alternatives. E0269 is on the `match` keyword. Witnesses: `_` when the head
      column has no constructor; a missing non-null value as a type pattern of the column's type (`Entity _`, `string
      _`; `_` for an opaque type), its argument's pattern otherwise (`Some(null)`, `Compass.NORTH`); a fully covered
      set of visible enum constants of an enum with hidden constants as `_`; a struct or named variant with the
      fields whose witness is not `_` and `..` when some are (`Point { x: -2147483648, .. }`, `Wrapper { inner: None
      }`).
    - **Binding changes.** `if let name = value` on a value that cannot be `null` stays a `NonNullMatch`, its binding
      of the value's type (the error type for the literal `null`), and the analysis reports E0247. A name or `_` over
      a mapped call binds as a `PatternMatch` through `PatternBinder` (a binding of the `Result` type); an `if let`
      over a mapped call that is E0249 is now a `PatternMatch` with an `Invalid` pattern, like the E0246 one, so that
      the analysis leaves it out.
    - **Tests.** `PatternBinderTest`'s binding tests ignore W0004 and E0269 (`bindingDiagnostics()`): their arms
      are written for binding, not coverage. `match/hiddenConstantNeedsWildcard` (a `match` on an enum with a hidden
      constant needs `_`) is added beyond the step's list.
14. **Java class cells and test fixtures (step 14).**
    - **Type patterns as cells.** A type pattern that is not a wildcard heads its row as `Constructor.Cell` of the
      class it names; `Cell.covers` is the subtype test, so specialising the matrix of earlier rows by a cell keeps
      exactly the rows that cover it and the wildcards. The row under test, when its head is a type pattern, is
      specialised by the cells `ClassCells.Cells.matchedBy` gives (covers or may match) and kept in each
      (`SpecialisingFrame` keeps every row in every cell). A wildcard row on a class column specialises by every
      cell (`Columns.completeSet`); with no type pattern in the column it goes on with the default matrix, as
      before, so a witness there stays `_` (or `..` in a struct).
    - **Lookup.** `PatternAnalysis.analyse` takes the engine's `ClassLookup` (`BindingContext` gives
      `javaClasses()`), through which `ClassCells` finds the declared permitted subclasses; they are sorted by script
      name, since `Class.getPermittedSubclasses` gives them in no specified order. Step 26 must make sure the lookup
      gives no struct record (design 8.4), or have `ClassCells` skip them, so that a struct record stops the
      closure. `TypeRelations` and `provablyDisjoint` are public, for `ClassCells`.
    - **Opaque columns.** A type pattern on an opaque type's column goes on with the default matrix
      (`Columns.cellsMatchedBy` returns `null`): its one cell only a wildcard covers, so such a pattern covers
      nothing and a wildcard is needed (witness `_`).
    - **Refinement 7** reads alternatives of type patterns that cover every cell (`Circle _ | Square _ | Triangle
      _` on a fully declared `Shape`) as the true wildcard: `PatternHeads` asks `Columns.coverEveryValue` rather
      than whether a complete set exists, since on a class column the cells always form one.
    - **Precision.** A type pattern that no cell admits (`Named n` on a `Shape` none of whose final classes
      implements `Named`) is reported unreachable only after another arm: against no earlier row the algorithm
      answers "useful" at once. A missed warning, never a false one.
    - **Fixtures.** `Shape` has no members; `Circle`, `Square` and `Triangle` take `(int size)`; `Token(int
      value)`, `Coin(int value)`, `Flag(String label)`, `Pin(int x, int y)`; `Pin` gets a README row too, since it
      is in `DECLARED`. A `// setup: class` directive of a fixture declared only on request may have no option
      (`ClassDirectiveParser`); `TestEngines` skips such a fixture unless a directive names it.
    - **Tests beyond the step's list.** `ClassCellsTest` (`K`, the closure and the relations) and the test
      hierarchy `CellFixtures` (the worked example, `Shape`, `Token`, a nested sealed `Vehicle`, `Marker` with an
      undeclared record `Pin`) in `internal.patterns`; `TestScriptParserTest` and `StandardTestHostTest` for the
      on-request rule.
15. **Decision trees (step 15).**
    - **Occurrences.** A variant's fields lie in pool slots that depend on its tag, so an `Occurrence` is a list of
      steps, `StructField(index)` and `VariantField(tag, index)`, not of field indices; a non-null value is at its
      nullable value's occurrence. `Occurrences.scalars(Layouts, Type, Occurrence)` takes the compilation's
      `Layouts`. The class a type test established is the `cast` of the `BindingSource`, not part of the
      occurrence.
    - **Shapes.** `TagSwitch` has cases (`Case(tag, tree)`) for the tags present only, in tag order, and an
      `otherwise` (the default matrix's tree) that is `null` when every tag has a case, the last case then being
      the default: the 7.7 example's `Miss | Taunt(_)` lists every tag. `IntSwitch` (a column of literals only)
      always has an `otherwise`. A column with an `i32` range is a binary search of `IntRangeTest`s over its
      disjoint intervals, each bounded above only (`low` is `i32.min`). `FloatCheck` nests `Equals`, `Identical`
      (`0.0`, `-0.0`), `IsNaN` and `InRange`. A string column with literals is a `StringSwitch` over them in row
      order, a range that contains a literal joining its case; its `otherwise` keeps the rows of ranges, which
      `StringRangeTest`s then test. `f32` patterns and string ranges are binary tests of the first row's pattern,
      with 7.7's row rules read as containment and disjointness (`ValueSets`): a row is dropped only when the
      test surely rules it out.
    - **Class columns.** The cells of a class column are computed when it is first tested, and each path keeps
      those it leaves possible (`ClauseMatrix.CellState`). A type pattern that covers every remaining cell is
      settled without a test, and one disjoint from all of them dropped without one: this takes the last cell
      untested (7.7), and drops `Hero _` after `Hero h` without testing it again. Opaque columns get plain binary
      type tests.
    - **Guards.** A `GuardLeaf`'s `otherwise` holds the rows after the arm's, without the arm's other
      alternatives: an arm's guard runs at most once (design 4.4), with the first matching alternative's bindings.
    - **Results.** `PatternResult(boolean checked, @Nullable DecisionTree tree)`: no tree for a `match` with E0269,
      an `if let` with E0247, M3's `NonNullMatch` and `ResultMatch`, and matches not checked or past a budget. Arms
      are numbered by their index in the `match`; an `if let`'s `then` block is arm 0.
    - **No recursion per node.** The builder keeps an explicit stack of pending nodes, each assembled from the trees
      of its children (`DecisionTreeTest` builds 5,000 `bool` columns tested in turn on a 128 KiB stack); only the
      binary search over `i32` intervals recurses, once per halving. Trees can be that deep, and a record's
      `equals`, `hashCode` and `toString` recurse over them; the lowering and the emitter must walk trees with their
      own stack.
    - **Budget.** Tree building charges every matrix it builds, so a match costs more. Measured costs (usefulness
      and tree) of a struct of `n` fields of `Option<bool>`, each `Some(true) | Some(false) | None`: 619,936 units
      at `n = 10` and 1,859,958 at `n = 11`; with one more field left to `..`, 1,210,419 at `n = 10`, past the match
      budget. `match/moduleTooComplex` now matches a struct `Ten` of exactly 10 such fields: after the over-budget
      match, 14 matches fit and the 15th passes the module's budget.
    - **Classes beyond the step's list.** `ClauseMatrix` (rows with their arm, guard flag and bindings; any column
      can be tested, and is replaced in place by its argument columns), `ValueSets`, and `Columns.classCells()`, so
      that the trees share the sealed closures of the usefulness check. `DecisionTreeTest` also checks
      `Occurrences.scalars`.
16. **Match compilation: script types and `if let` (step 16).**
    - **`LoweredMatch`'s shape.** `LoweredMatch(Type scrutineeType, List<LocalVariable> scrutinee, DecisionTree tree,
      List<MatchArm> arms, @Nullable BoundBlock otherwise, boolean completesNormally, SourceSpan span)`, where
      `MatchArm(List<ArmBinding> bindings, @Nullable BoundExpression guard, @Nullable BoundBlock body)` and
      `ArmBinding(LocalVariable variable, List<LocalVariable> scalars)`: the emitter needs the scrutinee's type for
      `Occurrences.scalars`, and the scalar locals of each binding to store them. `DecisionTree.children()` lets the
      lowering, the emitter and the size check walk a tree with their own stack.
    - **Lowered completion.** The checker's completion counts every arm, but a lowered `match` leaves out what no
      path of its tree reaches: the bodies of arms no leaf takes (an arm after one that covers it, W0004) and
      everything after a guard that cannot complete normally, and `otherwise` when no path fails. So
      `match x { _ if { return 1; true } => 2, _ => 3 }` cannot complete normally once lowered, while the bound
      tree says it can. The Class-File API rejects dead code, so the lowering now judges completion from the lowered
      result wherever it builds a block: statements after one that cannot complete are dropped
      (`Completion.endsNormally`), `if` and block values, result-local branches (`ResultLocals.lowerBranch`) and
      `while true` loops (whose `break` may sit in a left-out arm: `LoopJumps.breaksOut`) take their completion
      from their lowered parts, and the emitter emits a loop's step only when a `continue` survives the lowering
      (`LoopJumps.continues`). Scripts `match/guardThatReturns`, `breakOnlyInUnreachableArm` and
      `continueOnlyInUnreachableArm` cover it.
    - **Scrutinee.** Each scalar of the scrutinee is read directly when it is a read of a `let` local, a parameter
      (`self` included) or a hidden local, which nothing assigns while the tree runs (`Purity.isPure`); any other
      scalar, a `var`'s included, is stored into a hidden local first. A compound scrutinee may so mix both.
    - **Guards once.** A guard is emitted once per arm, at the first leaf that reaches it. When several leaves reach
      it (alternatives, or rows split by earlier tests), each stores its index in a hidden `i32` local and jumps to
      the guard, which is followed on `false` by a `tableswitch` on that index to the `otherwise` of each leaf. This
      keeps guard code from being duplicated per path, which a deep tree could multiply.
    - **Result locals** for a scalar value: one local, none for `()` and for a value that cannot complete normally.
    - **Unsupported tests.** `TypeTest`, `EnumTest`, float and string nodes throw `IllegalStateException("no code
      for this test yet: ...")`.
    - **Size check.** `ModuleSizeCheck` counts a lowered `match` with bounds measured from the emitter's code: a
      test 24 bytes, a switch 24 plus 4 per tag of its range (tags) or 24 per case (`i32`), a leaf 16 plus 12 per
      binding scalar (a guarded leaf 4 more), and 32 per arm and for the failed path; its locals are the binding
      scalars and one index per guarded arm; range bounds count as pool constants.
    - **Tests beyond the step's list.** `CompilerStackTest` gains nested `match` values and nested `match`
      statements; the auxiliary error is removed from `match/unreachableAlternative`, `match/unreachableArm`,
      `patterns/bindingLooksLikeConstant` and `patterns/bindingLooksLikeType` (a name, not a type test), and kept in
      `match/allPermittedDeclared`, `match/nullOrTypeCovers` and `patterns/bindingLooksLikeEnumConstant` until step
      17.
17. **Match compilation: Java types and enums (step 17).**
    - **Size check.** A type test and an enum test count as any other test (24 bytes); `ModuleSizeCheck` counts the
      class a type test names as a referenced class, and the static field an enum test reads as a Java member, in
      the constant pool.
    - **Probe.** `ClassInitialisationProbe` declares its own nested types of `ProbeGadget`: a sealed interface
      `Figure` (not `Shape`, which its module declares as a sum type) permitting `Round` and `Flat`, and an enum
      `Mode`, matched deep in path 6. `RuntimeWarmUpTest` checks that `WarmUpTarget`'s factories give each
      permitted class and each constant, so that the warm-up's matches take every path.
    - **Tests beyond the step's list.** `ModuleSizeCheckTest` covers the code and the constant pool of type and
      enum tests; `match/nullOrTypeCovers` also runs a hero.
18. **Match compilation: `f32` and `string` patterns (step 18).**
    - **`ValueTestEmitter`** (new, `internal.codegen`) emits the `f32` and `string` tests for `MatchEmitter`, each on
      the value's local slot, so that `MatchEmitter` keeps only the tree's structure. A range compares the value
      with each bound, value first: `fcmpl` + `iflt` at the lower bound and `fcmpg` + `ifgt` (or `ifge` when the
      range is exclusive) at the upper bound, which ranks NaN outside on both sides. A NaN test is `fcmpl` of the
      value with itself, jumping to the *no* path on `ifeq`. An `equals` test loads the literal first, as the
      receiver. A hash switch's `lookupswitch` keys are the distinct hash codes in ascending order; each bucket
      tests its literals in case order, then jumps to the switch's `otherwise`, which the code falls through to.
    - **Size check.** A string switch counts 24 bytes plus 28 per literal, a string range test 28 bytes; the other
      `f32` tests count as any test (24 bytes). In the constant pool, the literals and bounds of `f32` and `string`
      tests are constants, and `Floats.identical`, `String.equals`, `String.hashCode` and `String.compareTo` count 6
      entries each when a test calls them. The literals and bounds of `string` patterns count toward the 8 MiB of
      string constants (`CompilerLimitsTest`).
    - **Auxiliary errors.** No file of steps 10–13 with an `f32` or `string` pattern still had one: they all report
      errors of their own.
    - **Language reference.** `docs/language/08-pattern-matching.md` 8.3 says infinities cannot be written as
      patterns; they can, as the numeric constants `f32.infinity` and `-f32.infinity` (`match/infinityPattern`).
      An `f32` `match` still needs a wildcard or a binding. Step 37 corrects the sentence.
    - **Tests beyond the step's list.** `ModuleSizeCheckTest` covers the code and the constant pool of `f32` and
      `string` tests; `SandboxAuditTest` rejects `Float.floatToIntBits` and accepts the new members;
      `MatchBytecodeTest` also checks `compareTo` at range bounds and that other `f32` literals call nothing.
19. **Spilling (step 19).**
    - **Classes.** `internal.lowering`: `Spiller` (static, no state: `lowerBlock`, `lowerStatements` and `spill`),
      which `Lowerer` runs last over each function body (the synthetic `$init$` functions of compound module
      variables included), each top-level statement (whose statements are kept together in a block, as in
      amendment 5) and a snippet's body; `NeedyNodes` (a mapped Java call or construction, the head of a
      `ResultMatch` included, and every loop; `contains` walks a tree with `BoundTreeWalker`); `EmissionOperands`
      (the operands of a lowered operation in emission order, and the operation rebuilt around new ones; a switch
      lists only its selector, its cases having no effect). Nodes without a needy node are returned unchanged.
    - **A module variable's initialiser is `top`.** `ModuleClassEmitter` evaluates the initialiser of a
      `ModuleVariableDeclaration` in its own method `$init$name`, on an empty stack, which the module initialiser
      calls after loading the cell; so what the initialiser spills stays in it, as a value block `{ P; r }` (like a
      guard block), and the declaration stays one statement, which `ModuleClassEmitter` finds at the top level. Only
      an *assignment* to a module or global variable has the cell under its value. A store in a static Java field is
      `top` too; one in an instance field has its receiver under its value.
    - **Chain split only when needed.** A later condition of an `if` chain is split off only when spilling it
      gives statements: an `else if let Ok(x) = call(...)` whose call holds no needy operand stays in the chain,
      its call already running on an empty stack (the earlier conditions were consumed by their jumps).
    - **Hidden locals of two slots.** An operand held in a hidden local may be a Java `long` or `double` (a Java
      call's result passed directly to a Java parameter); `LocalSlots` now gives such a local two slots, as
      `ModuleSizeCheck` already counted them. A residual of type `()` pushes nothing: it becomes a statement, and its
      place an empty value block.
    - **Names.** Every hidden local of the spilling is named `spilled` (`Spiller.SPILLED`) and carries the span of
      the expression it holds; the loop test `if !r { break; }` has the span of the condition.
    - **Tests beyond the step's list.** `StackDepthWalker` (test helper of `internal.lowering`) walks a lowered
      module as the emitter evaluates it and reports every needy node where something may be pending; `SpillingTest`
      and `LoweringInvariantTest` use it (the latter on all its cases, and on new cases of mapped calls and loops in
      operands). `SpillingTest`'s fixture `SpillProbe` (script name `Spy`) lives in the test's own package: the
      suite's fixtures package is not exported to script class loaders outside the suite. `CompilerStackTest` gains
      value blocks holding loops nested as operands, which the spilling flattens. `LowererTest`'s
      `anAndWhoseRightOperandCannotCompleteBecomesTheIfItStandsFor` now finds the `if` in the hidden local that holds
      it, since it holds a loop and is an argument of `print`. `java/results/spillInFieldStore` assigns through a
      `var` receiver that the value reassigns (a call cannot be assigned through, E0107), showing that the receiver
      is read first; `java/construction/newArgumentWithControlFlow`'s header no longer says an `if let` over a
      mapped call cannot be an argument.
20. **Mapped calls as `Result` values (step 20).**
    - **The mapping on the call.** `BoundExpression.JavaCall` and `JavaNew` carry the linkage constant of their
      member's exception mapping (`MappingConstant`, `null` when it maps none), which `JavaMemberBinder` sets and the
      lowering keeps, so that `MaterialisedCall.mapping()` and the emitter find it on the call itself.
    - **The value block is an `Expansion`.** `ResultMaterialisation` returns the materialisation as the prelude of an
      `Expansion` whose scalars are the reads of the hidden locals `result$…`, the form `ScalarExpansion` gives every
      compound value; `MatchLowering` reads those locals directly as the scrutinee's. `MaterialisedCall` checks that
      its call is a mapped Java call of a `Result` type; `Spiller` spills its call as `top`.
    - **An unread error is not converted.** `MaterialisedCall` has a component `errorRead`: when the decision tree
      neither tests nor binds anything inside `Err` (nor binds the whole `Result`), the handler pops the exception and
      stores `null` in the error's slot. Design 7.8 converted the error on every failed call, which would read a
      `string` error's message under `if let Ok(_)` and break `java/results/unreadableMessageTraps` (an M3 file that
      13.3 keeps unchanged): its `Ok(_)` arm drops a message whose `getMessage` throws. Design 7.8 now says so;
      `DecisionTree` gains the sealed sub-interface `Test` (every inner node, with its `occurrence()`), which
      `ResultMaterialisation.readsError` walks. New tests: `ResultBytecodeTest.anUnreadStringErrorIsNotConverted`,
      `LowererTest.aMaterialisedCallStoresItsErrorOnlyWhenAPatternReadsIt` and the script
      `java/results/unreadErrorIsNotConverted`.
    - **Size estimate.** `ModuleSizeCheck` drops M3's `if let` allowances (`IF_LET_ALLOWANCE` and the arm and binding
      counts): an `if let` is now a lowered match, plus a `MaterialisedCall`, whose targets it counts as declared
      slots and whose mapping constant, `ExceptionMapping` class and error class it counts in the constant pool. Both
      nodes are weighed by bounds of what they emit, measured on real classes, without the `BYTES_PER_NODE` of
      other nodes. A `MaterialisedCall` is `MAPPED_HANDLER_ALLOWANCE` (24: the mapping test, 11 bytes, the
      conversion or the `pop` and `aconst_null` of an unread error, 3, and the handler's `goto`, 3) plus
      `MATERIALISED_SCALAR_BYTES` (12: a push and a store on each path, 10 at most with `wide`) per target; its call
      keeps the Java call's weight, whose allowance covers the normal path's `goto` and the trap. A lowered match is
      its tree and its jumps: `TREE_ARM_BYTES` 8 per arm and failed path (a `goto_w`, 5), `TREE_LEAF_BYTES` 8 per
      leaf and `Fail` (a `goto_w`), `GUARD_LEAF_BYTES` 16 per guarded leaf (13), and `SHARED_GUARD_BYTES` 24 (the
      continuation's load and `tableswitch`, 20 besides its entries) only for an arm whose guard several leaves
      share, which the old 32 per arm charged every arm. Measured on `if let Ok(box) = lookup.find(1) { }` (71
      bytes): the materialisation emits 27 bytes besides the call (weighed 60), the call and its operands 16
      (weighed 64), the tree and its jumps 28 (weighed 72), and its empty block nothing (weighed 16); the `if let`
      is estimated at 212 bytes, against 308 with the first weights of this step and 124 in M3, whose `if let`
      emitted 31 bytes. A line `if let Ok(box) = lookup.find(i) { total += box.size; }
      else if let Err(m) = lookup.parse("x") { total += m.length; }` emits 164 bytes (79 in M3) and is estimated at
      568 (392 in M3), so one function holds about 56 such lines (81 in M3).
      `CompilerLimitsTest.mappedHandlersCountInTheSizeOfTheCode` (50 such lines, 100 `if let`s, in one function) and
      `ModuleSizeCheckTest.theEstimateCoversTheConstantPoolOfIfLetOverResults` (120 in one function) keep their M3
      sizes and pin that M3's tested functions still compile.
      `ModuleSizeCheckTest.theEstimateCoversTheRealCodeOfMatchOverResults` compares the estimate with the emitted
      code of `match`es over mapped calls (both outcomes bound, an unread error, a declared error, a method without
      a result, a constructor, a guard, and a guard several leaves share).
    - **Changed expectations.** `EmitterTest.ifLetChainsVerifyAndFreeTheirSlotsAfterTheChain` (renamed): a lowered
      match declares an arm's bindings for its whole tree, `otherwise` included, so an `else if let` arm's binding
      takes the next slot and both are freed after the chain; a `let` scrutinee is read without a hidden local. Its
      slots are now `0, 1, 2, 3, 2, 1`. `SpillingTest`: an `if let` value is the read of its result local once its
      statements are spilled, so it needs no `spilled` local (0 instead of 3, and 2 instead of 4). `DecisionTreeTest`:
      M3's `if let` forms get a tree. `CheckerTest`: M3's forms are `PatternMatch`es (a name on `T?` a non-null
      `Binding`, `Ok(p)` a `Variant`), and the source-order test lists `PatternMatch` for them.
    - **Removed.** `BoundCondition.binding()` with the two nodes; `PatternBinder.erroneousBindings` becomes private, its
      only other caller gone with E0246. `BoundConditionTest` only tested `ResultMatch`'s constructor and is deleted.
    - **Java `long` results.** A mapped member returning a Java primitive without a script type cannot occur: the
      engine rejects its mapping when the class is declared, so a materialised `Result` always has a layout.
21. **`Result` values, the statement rule, E0248 and W0006 (step 21).**
    - **The statement rule.** `StatementRule.check` returns the breach of a discarded value (E0206 or E0248) as a
      `StatementRule.Violation`, which `StatementBinder.bindExpressionStatement` reports, or defers at the end of the
      body of a function that returns a value, as it deferred unused values: when the end can be reached, the
      function gets the one error E0223 (`use 'return'`), so `fn f() -> Result<i32, string> { load() }` is E0223
      alone, not E0248 and E0222; when it cannot, the deferred E0248 is reported. `FunctionBody.unusedAtEnd` holds
      violations instead of spans. M3 already applied the rule to the trailing expressions of statement blocks
      (the bodies of `if` statements included), so the only position it newly covers is a `match` statement's arm
      body written without braces, now bound with `bindExpressionStatement`; a non-call arm at the end of a function
      returning a value is therefore E0223, like an `if`'s branch. The suite files listed before the change: no `if`
      or block statement ended in a non-call value (M3 rejected those), and the one file whose `match` statement arm
      was a value, `match/matchStatementVariantArm` (step 16), now discards a call in that arm instead of
      `Outcome.Miss`, which `results/variantAsStatement` reports.
    - **E0248's constant** is `RESULT_DISCARDED`. `MappedCalls.exceptionNames` joins with `, ` and ` or ` before the
      last. `ExpressionBinder.bindScrutinee` and the mapped-call exceptions of `MatchBinder` and `IfConditionBinder`
      are gone: a scrutinee is bound with `bindValue`, which accepts a `Result`.
    - **`let _`.** The syntax node is `Statement.DiscardStatement(Expression value, SourceSpan span)`; `let _: T = e`
      and `var _` keep the parser's E0102, and an expression without a value (`let _ = print(1)`) is E0213 as for any
      `let`. `BoundStatement.ExpressionStatement` and `Discard` form the family `BoundStatement.Discarding` (with
      `value()` and its completion), which keeps the walkers' and the `Lowerer`'s switches within the complexity
      limit; `StatementBinder` and `SyntaxPrinter` dispatch both syntax nodes to one helper for the same reason.
      The emitter, the spiller and the test walkers reject `Discard` as not lowered. A compound `Discard` of a
      mapped call is materialised with `errorRead` false; any other compound value is expanded and discarded.
    - **W0006 on module variables.** W0006 covers locals only (design 3.3): a top-level `let` declares a module
      variable. Design 13.3 placed the stores of `java/results/resultNotMatched` and `constructorResultNotMatched` at
      the top level; each store now stands in a function, and design 13.3 says so. `UnreadResultWarning.check`
      runs over the roots of the pattern analysis, of modules and snippets, before it.
    - **Changed expectations.** `CheckerTest.builtInVariantsTakeTheirTypeFromEveryPositionThatExpectsOne` passes its
      two `Result` locals to a function, so that they are read; `builtInVariantsWithoutAnExpectedTypeCannotBeInferred`
      expects W0006 on its unread `let g: Result<i32, string> = Ok();`.
      `GuardsExampleTest.aScriptMustHandleTheMappedException` (module `script-examples`): passing
      `Route.parse(...)` to a Java method now reports E0210 (a `Result` is not a `Route`), and a new discard
      statement `Route.parse("2-8");` reports E0248.
    - **Tests beyond the step's list.** `ParserTest` (`let _`),
      `LowererTest.aStoredResultKeepsItsErrorAndADiscardedOneDropsIt`,
      `ModuleSizeCheckTest.theEstimateCoversTheRealCodeOfMappedCallsAsValues` (stored and compared, `let _`, passed,
      an operand) and `theEstimateCoversTheRealCodeOfAReturnedMappedCall`.
22. **Operator definitions (step 22).**
    - **Syntax.** `OperatorDeclaration` also has `broken` (a header with a syntax error keeps the definition, its body
      still parsed, as for a function) and `abandoned()`, and `asFunction(name)` gives the `FunctionDeclaration` it is
      declared and bound as. Its `operatorSpan` covers `operator +`. The grammar's `-> type` is required: a missing
      one is E0102 (`expected '->', found '{'`) and leaves the definition broken; an operator that cannot be defined
      is E0102 `expected '+', '-', '*', '/', '%' or '<', found '=='`, and the definition is dropped, its body still
      parsed. `StructDeclaration`, `EnumDeclaration` and `TypeDeclaration` have `operators()` beside `methods()`;
      `TypeDeclarationBinder.functionsOf` gives a type's methods and operators in source order, which the Checker
      binds at the type's place.
    - **Symbols.** `OverloadableOperator` (semantics) names the operators (`add` ... `less`) and gives
      `functionName(k)` (`operator$add$0`), `calledBy(BinaryOperator)` (`>`, `<=`, `>=` call `less`) and
      `displayNameOf` (`operator +`), which `FunctionSymbol.displayName()`/`qualifiedName()` (`Money.operator +`) and
      `ScriptStacks` use. A type holds `OperatorDefinition(OverloadableOperator, FunctionSymbol)`s
      (`TypeSymbol.operators()`, `defineOperators`). `OperatorDefinitions` declares them through
      `FunctionBinder.declareOperator` (self in any position, once) and reports E0265, E0264, E0266 (on the return
      type) and E0214 (`'operator +' is already defined in this scope`, on `operator +`). A **malformed** definition
      (those errors, a type with an error in its signature, a broken header) stays among the type's definitions with
      an unknown signature; an operation that finds no candidate but meets a malformed definition of its operator in
      an operand's type reports nothing more. E0222 (`function 'operator +' must return ...`) names an operator so.
    - **Resolution** (`OperatorResolver`) runs whenever either operand's type is a struct or sum type (a Java class
      or scalar may be the other operand). E0267 quotes the operands' source text joined by the operator with single
      spaces (`'m * r'`), read through `BindingContext.sourceText` (`DiagnosticBag.textOf`). An undefined unary `-`
      on a struct keeps M3's E0203.
    - **Statement rule.** An operation that calls an operator definition is written as an operation, not a call, so
      as a discarded value it is E0206 like `1 + 2;` (`operators/operationAsStatement`).
    - **Compound assignment** resolves through `OperatorResolver` when the place's or the value's type is a struct or
      sum type; the result must equal the place's read type and be assignable to the place. The bound form is the
      plain assignment of the `OperatorCall` (no block) for a local, a struct field, a module or global variable and
      a static Java field; the block with a hidden receiver (`LocalKind.HIDDEN`, named `receiver`) is built for an
      instance Java field, already reachable: a Java-class field with a struct's operator that takes that class
      (`operators/compoundAssignmentOfJavaField`).
    - **Calls.** `CallGraph.calledFunction` counts operator calls as calls, for `InitialisationOrder` (E0239).
    - **Lowering.** A non-swapped `OperatorCall` becomes `Call(operator, [left, right])`, lowered or expanded as any
      call (`ScalarExpansion.callOf`); a swapped one gathers the scalars of `left`, then `right`, with
      `ScalarOperands`, stores the impure ones in hidden locals, and passes them swapped; a negated one is wrapped in
      `!`. A `UnaryOperatorCall` becomes a `Call`. No operator node reaches the spiller or the emitter.
    - **Bug fixed.** A second `self` (in a method or an operator) was reported E0113 and again E0214 as a duplicate
      parameter; it is now only E0113 (`structs/selfTwiceInMethod`).
    - **Tests beyond the step's list.** `ParserTest` (shapes, spans, an undefinable operator, a missing `->`, a broken
      header), `CheckerTest` (definitions as functions, resolution, compound assignment), `LoweringInvariantTest`
      (operands that cannot complete, swapped and negated), scripts `operators/compoundAssignmentOfJavaField`,
      `operators/operationAsStatement`, `structs/selfTwiceInMethod`.
23. **Vectors: types, construction, component-wise operations, text form, patterns (step 23).**
    - **Symbols.** `BuiltinStructs` holds the four `StructSymbol`s as constants (built-in origin, empty spans, no
      methods, no operator definitions), so one `vec3` is the same type in every module and snippet. They are
      declared in the root scope of every `BindingContext` (a script cannot declare those names: E0215), so every
      path that finds a module's struct by name (constructions, struct patterns, E0231 for `let v = vec2;`) finds
      them; `TypeResolver` resolves the names as built-in types. `TypeContainment.measureType` measures a built-in
      struct from its fields, so that an `Option` nest around a vector formed in code still gets E0259
      (`vectors/vectorNestedTooDeeply`).
    - **Construction.** `vec3(x, y, z)` is bound by `StructBinder.bindCallConstruction` as a `StructConstruction`,
      its arguments checked as a function's: E0204 (`'vec2' expects 2 arguments but got 1`) and E0210
      (`vectors/constructionArguments`).
    - **Operations.** `VectorOperators` resolves the operators (`StructBinder.bindOperation` asks it after `==`
      and before the operator definitions; `bindUnary` for `-`). `VectorOperator` has a constant `TEXT_FORM` beyond
      6.1's rows: `StructBinder.textFormOf` gives a built-in struct's value the `VectorOperation(TEXT_FORM, [v],
      string)`, which `VectorLowering` turns into the joined texts of its components (`Lowerer.joinedTexts`, shared
      with interpolation), so the operand is evaluated once. `q * r` stays E0202 until step 24.
    - **Compound assignment** is bound as amendment 22 binds it for operator definitions: a plain assignment of the
      `VectorOperation` on the place's read. `AssignmentTarget.definedOperatorStore` became `operationStore`, which
      takes the operation to apply to the place's read, for both kinds.
    - **Lowering.** `VectorLowering` gathers the operands' scalars left to right with `ScalarOperands`; an operation
      that reorders or repeats them (all but `-`) first stores those that are not pure in hidden locals when one of
      them has an effect, as equality does (`vectors/operandEffects`). Components follow 6.2: `ac + bc`, `ac * s`,
      `s * ac`, `ac / s`, `-ac`.
    - **Tests beyond the step's list.** Scripts `vectors/operandEffects`, `constructionArguments`,
      `vectorNestedTooDeeply`; `LowererTest` (an operand with an effect stored, the text form),
      `LoweringInvariantTest` (operands and text forms that cannot complete). `names/laterTypeName` keeps an E0237
      line with `List`.
24. **Vector methods and `VectorMath` (step 24).**
    - **`slerp` is lowered, not a support method.** The build allows a method at most seven parameters (Checkstyle
      `ParameterNumber`), and `slerp(ReturnRegisters, qx, qy, qz, qw, rx, ry, rz, rw, t)` would take ten.
      `SlerpLowering` lowers 6.2's definition instead, in its order: the dot product is stored, `if` values flip the
      sign of `r` and `d`, and an `if` value chooses the linear path (`normalized()` of the `lerp`, which calls
      `normalized4`) or the spherical one (a block of `let`s calling `DeterministicMath.acos` and `sin`). `VectorMath`
      has only `normalized2`, `normalized3` and `normalized4`; design 7.9, 10.1, 10.2 and 10.4 say so.
    - **Lowering classes.** `F32Operations` builds `f32` scalar expressions (one rounding each) and hidden `let`s;
      `VectorFormulas` writes 6.2's formulas with it, each sum associated to the left; `VectorLowering` dispatches to
      both, and to a `normalized` call. A support method that returns a compound value is a new
      `BuiltinFunction.CompoundHelper`: the emitter pushes the registers before its arguments, and the lowering reads
      the registers right after the call (`RegisterTransfers.callResult`), as for a script call.
    - **Members and diagnostics.** `quat` has `normalized`, `conjugate`, `rotate(vec3)` and `slerp(quat, f32)`; the
      vectors have `dot`, `lengthSquared`, `length`, `normalized`, `distance` and `lerp`, and `vec3` also `cross`. A
      method named without a call (`v.length`, `quat.fromAxisAngle`) is E0207, as for a struct's own methods; any
      other member named through a vector type stays E0231, and a method a type does not have (`vec2.cross`) is E0230.
    - **Golden NaNs.** The bits of a NaN are not fixed by the Java specification, so `VectorMathTest` only requires a
      NaN where one is expected, as `MathGoldenTest` does.
    - **Emitter.** `ExpressionEmitter.emitBuiltinCall` is split (`emitOperandsOf`, `emitInline`) to stay within the
      complexity limit; no behaviour changes.
    - **Tests beyond the step's list.** Scripts `vectors/crossOnVec2`, `lengthWithoutCall`, `fromAxisAngleNotCalled`,
      `quatScaleUndefined`, `methodArguments`, `methodOperandEffects`; `LowererTest` (the order of `dot`, the
      `normalized` call and its register reads), `LoweringInvariantTest` (method operands that cannot complete),
      `NoAllocationTest.vectorMathAllocatesNothing`.
25. **`indexOf` and `parse` (step 25).**
    - **Binding.** `parse` is a namespace function of `i32` and of `f32` in `BuiltinTable`, beside their conversion
      forms: a `BuiltinCall` whose function is a `CompoundHelper` of `Numbers` and whose result type is the
      `Option`. `indexOf` is a string member compiled as a `Helper` of `String.indexOf`, whose result type is
      `Option<i32>`. Neither needs a change in `MemberResolver`.
    - **Lowering.** A `BuiltinCall` whose value is compound reaches `ScalarExpansion.expandOperation`, which hands
      it to `OptionCallLowering`: the operands are gathered left to right, then the call is rebuilt with the type
      of the first scalar (`i32`), a `CompoundHelper` call read with `RegisterTransfers.callResult`, a `Helper`
      call stored in a hidden local whose sign gives the tag and the value as the step says.
    - **`parseI32`** accumulates the magnitude in a `long` capped at 2³² instead of negatively in an `int`: the
      same results, with fewer branches and returns (Checkstyle allows four).
    - **Warm-up.** `RuntimeWarmUp.run()` reached the 60-line limit: its loop over strings moved to
      `warmUpStrings`, which also calls `String.indexOf` on both string coders, found and missing, and
      `"".indexOf("")`. `warmUpNumbers` parses a list of texts that takes each path of both grammars, and of
      `Float.parseFloat` (overflow, underflow, subnormals, a halfway case and a long text past it). The probe parses
      its strings and the text forms of its extreme values after the warm-up, and path 1 matches the `Option`s of
      `indexOf` and `parse` on both paths.
    - **Tests beyond the step's list.** `LowererTest` (the `parse` call and its register read; `indexOf`'s stored
      index and sign tests), `CompilerRuntimeTest.theParsersAndIndexOfAreListed`; `RegisterDiscipline` lists the
      two parsers as support callees (`int` and `float` register 0).
26. **Engine struct types: `declareStruct` and `mapRecord` (step 26).**
    - **When each check runs.** `declareStruct` checks its arguments and the script name at the call, as
      `declareClass` does: an invalid name, or the name of a declared class or of another struct, is an
      `IllegalArgumentException`; a constant or function at that path, or under it, an `IllegalStateException`
      (`EngineDefinitions.Builder.declareStruct` reserves the path, and `add` rejects a definition at it or under
      it). `declareClass` rejects a struct's name too. `mapRecord` checks only its arguments. Every check of
      design 8.1 on the records themselves runs at `build()` (`StructRecordsBuilder`), in this order: M3's class
      checks, a record class, no type parameters, not declared as a class nor declared or mapped twice; the
      mapping targets; the component types; containment cycles; depth, then scalars (`Layouts`); last, the
      mappings' fields.
    - **Where the table lives.** `StructRecords` is held by `JavaClasses` (`structRecords()`), so that it travels
      with every snapshot (`GlobalScope.javaClasses()`); `JavaClasses.of(declarations, structDeclarations)` builds
      it before the class models, with `ValueTypes`. A builder can build several engines, so each `build()` makes
      new `StructSymbol`s, and `EngineDefinitions.Builder.build(JavaClasses)` adds their `StructSignature`
      definitions to a copy of the builder's table. The records of `declareStruct` come first in each struct's
      list, so a record mapped to a declared struct before its `declareStruct` call is not its primary record.
    - **Scope.** `BindingContext` declares the engine structs in a scope around the module's scope (`isAtTopLevel`
      compares with the module scope), so every lookup that finds a module's struct finds them, and a local,
      parameter, function, constant or module variable of that name is E0214. A type of the module is declared
      with the new `checkTypeDeclarable`, which only looks in the module scope, so it hides the engine struct;
      `TypeResolver` looks up a module type before the engine's `ClassSignature` or `StructSignature`.
      `TypeContainment.measureType` measures an engine struct from its fields, as a built-in one.
    - **Nullness.** `Nullness.isComponentNullable`: a JSpecify annotation on the component's type, else the
      null-marked scope of its accessor (no `ClassDeclaration` options apply).
    - **Class model.** `JavaTypes` maps `JavaValueType.StructRecord` to the struct, or `Option` of it when
      nullable; `ClassModelBuilder` leaves out the constructors, methods and fields that mention one (so exposing
      one by `Member` fails as for any member scripts cannot see). `ClassCells` needed no change: `JavaClasses`
      never gives a struct record as a declared class.
    - **Audit.** `JavaMemberAudit` accepts `new` of a struct record, `invokespecial` of its canonical constructor
      and `invokevirtual` of its accessors, nothing else of it.
    - **Test harness.** The list `STRUCTS` of `FixtureClasses` holds `StructDirective`s (line 0), the record that
      `// setup: struct` and `// setup: record` directives produce (`StructDirectiveParser`); `TestScript` carries
      them as `structDirectives`, and `TestEngines.forDirectives(classDirectives, structDirectives)` declares the
      classes of `FixtureClasses.classes()`, then the standard records not replaced, then the directives' records.
      `byName()` also indexes the records; class directives, `// setup: object` and setup types find classes only.
      The public-API test `RecordMappingTest` is a public class (with an explicit constructor, which the compiler's
      lint requires in an exported package), so that the records nested in it pass the export check.
    - **Tests beyond the step's list.** Scripts `java/records/localNamedLikeEngineStruct`,
      `simpleNameOfRenamedStruct`, `java/patterns/structRecordInSealedWithCatchAll` (the running half of
      `structRecordInSealed`); `FixtureClassesTest` (`Strict`, `Placement`); `SandboxAuditTest` accepts the
      canonical constructor and accessors (`GadgetRecord`).
27. **Records from Java (step 27).**
    - **Held types, no wrapper node.** A `JavaCall` or `JavaFieldRead` of a struct type stays in the lowered tree
      only as the initialiser of a hidden local whose type is the record object's: `OpaqueType(record)`, or its
      `NullableType` in a nullable position (`JavaTypes.heldType`, `recordObjectType`, `heldCallType`;
      `JavaCall.heldValueType()`, `JavaFieldRead.heldType()`). `JavaEmitter` adapts the result to that held type,
      and `ModuleSizeCheck` takes cast classes from it.
    - **`RecordAccessor`** is `(LocalVariable record, RecordComponent component, Type type, SourceSpan span)`: the
      script type of the component, and the line of the script's call (its `nameSpan`) or field read, which an
      accessor's trap reports. It has no operands.
    - **Mapped call returning a record.** `ResultMaterialisation` materialises a held `Result<record object, E>`
      (`MaterialisedCall.heldType()`); `RecordLowering.expandMaterialised` then reads the components into the result
      locals of the real `Result<S, E>` under `if tag == OK`, and copies the error in the `else` branch, placing
      slots by `Layouts.fieldSlots`. The accessor calls therefore come after the join of the mapped range, not on
      its normal path.
    - **E0216 message.** The interim message names no step: `cannot assign to 'Settings.origin' because it holds a
      record, which scripts cannot write to Java yet`; the field is named `Type.field`, as for a `final` field.
    - **Size check.** An accessor weighs as a Java call: its node and `JAVA_CALL_ALLOWANCE` cover its at most 21
      bytes. No separate exception-table count: one entry per Java call, and a method's code budget keeps the table
      far below its 65535 entries. Each accessor is a member reference in the constant pool, its record a class.
    - **Fixtures.** `Probe` also gains `rotation()` (for `quatRecordResult`) and `moveTo(Position)`, so that
      `recordToJavaNotYet` shows a method left out of its overload set. The codegen tests use a new test fixture
      `internal.codegen.RecordFixtures` (`Survey`, `Mark`, `Plot`) rather than `MemberFixtures`: a record's package
      must be exported to script class loaders, and Surefire opens only the packages of the tests it runs.
      `WarmUpTarget.maybeSpot(true)` returns `spot()`, as Checkstyle forbids other magic numbers in main code.
    - **Probe.** The record reads of path 6 are in a helper function `spots`, since `deep` passed the size limit of
      one function with them inline.
    - **Builder.** `Engine.Builder.declareRuntimeSupportStruct` shares a private `defineStruct` with
      `declareStruct`; `StructDeclaration` gains an `ExportCheck` component (a three-argument constructor keeps
      `EVERY_CLASS`), which `StructRecordsBuilder` passes to `DeclarableClasses.requireDeclarable`.
    - **Tests beyond the step's list.** `RecordMappingTest.recordsFromJavaAreStructValues` also reads a nullable
      static field; `JavaCallBytecodeTest` covers nested and nullable records, and checks code reading records in
      every position against the verifier and the audit.
28. **Records to Java (step 28).**
    - **`RecordConstruction`** is `(Class<?> recordClass, List<BoundExpression> components, SourceSpan span)`: the
      record class is all the emitter needs (the canonical constructor's descriptor comes from its components), and
      a nested record's class comes from its component, with no `StructRecord` at hand. `span` is the line a
      constructor's trap reports: the called method's name, the `new` expression, or the field store.
    - **Lowering.** `ScalarExpansion.expandRecordArguments` gathers a Java call's receiver and arguments with
      `ScalarOperands`; each argument of a record type is `RecordLowering.toRecord`: the struct's scalars, stored in
      hidden locals unless all are literals or reads of locals, then the nested records into hidden locals, then the
      construction, which stands at the argument's place (8.2's listing: `aload hero; new Position; dup; fload ...`).
      An `Option` is built into a hidden local, `null` unless an `if` on the tag builds `Some`'s record; a tag that is
      a literal (`None`, `Some(v)`, the boundary conversion) decides without the `if`. `Lowerer.lowerJavaValue` gives
      the statements to run first and the lowered call, so that `RecordLowering.expand` (a call returning a record)
      and `ResultMaterialisation` (a mapped call taking a record) put them before the hidden local or the
      `MaterialisedCall`. A store in a Java field of a record type is lowered the same way
      (`ScalarExpansion.lowerRecordFieldStore`). Members without record parameters keep their M3 lowering.
    - **Expected types of Java arguments.** `JavaMemberBinder` finds the candidates first (constructors of the
      resolved type, static methods, or the instance methods of the receiver's model) and binds each argument with
      `JavaCallArguments.expectedTypes`; `MemberResolver` lets `JavaMemberBinder.bindInstanceCall` bind the arguments
      of an instance call, after the receiver. `ExpressionBinder.bindJavaValue` takes the expected type.
    - **Boundary conversion and overloads.** `JavaValueChecks.requireAccepted` wraps a struct going to an `Option` of
      it in a `Some` `VariantConstruction`; `OverloadResolver.isApplicable` accepts that conversion too, and
      `isSubtype` compares two record parameters by their struct (records of one struct are subtypes of each other,
      a record and any other type never), so overloads that differ only by records of one struct are E0244.
    - **E0263 only through Java field reads.** An assignment's target is a path (`a.b.c`): `probe.counted().origin
      += v` is a syntax error (E0107), so no Java call can be the root of a field place. `Probe.counted()` is not
      added; `vectors/compoundAssignmentOnJavaField` shows the receiver evaluated once with a module variable that
      the value's evaluation reassigns. `fieldOfJavaStructAssigned` covers `=` and `+=` on `settings.origin.x`.
      `design.md` section 1.4 says so.
    - **Compound assignment on a Java field** needed no change: since step 22 (amendment 22), `operationStore`
      builds the block with the hidden receiver for an instance Java field.
    - **Size check.** A `RecordConstruction` weighs as a Java call (`new`, `dup`, `invokespecial`, the jump over the
      handler and the handler: 14 bytes); its components are nodes of their own, 16 bytes each. Each record whose
      constructor is called is a member reference of the constant pool, and its class a class.
    - **Fixtures.** `RecordFixtures.Survey` gains `Survey(Mark)`, `Survey.at(Mark)`, `moveTo(Mark)`,
      `aim(@Nullable Mark)`, `survey(Plot)` and `settle(Mark)` (mapped); `WarmUpTarget` also gains `kept()`, which
      the module reads, so that the field `move` and `aim` write is read; `ProbeGadget.move` and `aim` return a
      component, which the probe's helper function `passedSpots` adds up.
    - **Tests beyond the step's list.** `JavaCallBytecodeTest` (nested and nullable records built first, and code
      building records in every position, constructors, static and mapped calls, field writes and a compound
      assignment, verified and audited), `ModuleSizeCheckTest` (code and constant pool of records to Java),
      `JavaClassModelTest` (members taking records are in the model).
    - **Bug fixed.** `DeclarationRules.hasInaccessibleParameter` left out every member with a parameter of a type
      the export probe cannot reach, declared or not, though its comment speaks of undeclared types; so
      `WarmUpTarget.move(Spot)`, whose runtime-support record is declared through the internal entry that skips the
      export check, was invisible (E0230 in the warm-up module). A declared class or struct record now counts as
      reachable; the public `declareClass`, `declareStruct` and `mapRecord` already require their classes exported.
29. **Records in host functions (step 29).**
    - **`FunctionSignature(parameterTypes, returnType, methodType)`**: the signature keeps the implementation's JVM
      type, which names the record classes; it is the call site's type and the `invokedynamic` descriptor
      (`JvmTypes.methodTypeOf`). Two-argument constructor for types without structs (it derives the JVM type, as
      before). `describe()` shows a struct with its record class, `fn() -> vec3 (com.example.Position)`, so that the
      message of a rejected redefinition with another record class shows the difference.
    - **Engine builder.** `declareStruct` makes new `StructSymbol`s at each `build()` (amendment 26), so an engine's
      host function cannot have its signature when the builder defines it. `Engine.Builder.defineFunction` checks the
      types at the call (`HostFunctions.requireScriptTypes`: built-in types, classes declared so far, records
      declared or mapped so far, the same `IllegalArgumentException` as before), and
      `EngineDefinitions.Builder.defineFunction(path, Function<JavaClasses, FunctionSignature>, target)` keeps a
      placeholder signature in the builder's table (so that the path conflicts as any definition does); `build`
      makes a new table in definition order with each function's signature computed from the engine's
      `JavaClasses`. Every engine-level host function goes this way, with or without records; the old
      `defineFunction(path, FunctionSignature, target)` of the engine builder is gone. VM-level functions are mapped
      at once against the engine's `JavaClasses` (`HostFunctions.signatureOf(path, type, JavaClasses)`).
    - **Message.** The type rule of host functions now names records: `only int, float, boolean, String, the
      classes declared on the engine, the records declared or mapped as structs and, as a return type, void map to
      script types` (`HostFunctions`); `HostTypes.MAPPED_TYPES`, used by snippet interfaces, is unchanged until
      step 31.
    - **Lowering.** `ScalarExpansion.expandHostRecordArguments` builds each struct argument into a record of the
      class the JVM type names (`RecordLowering.toRecord` now takes the record class), the construction's trap on the
      call's line; `RecordLowering.expand` takes a struct-returning `HostFunctionCall` apart as a Java call's result
      (held type `OpaqueType(record)`, never nullable: the adapter traps on `null`). `Lowerer.lowerJavaValue` accepts
      host function calls.
    - **`HostCallShapes.isLinked(shape)`**, package-private, lets `HostCallShapesTest` assert the erased shape.
    - **Fixtures and warm-up.** The README lists the four fixtures by script types (`spawnPoint() -> vec3`).
      `RuntimeWarmUp` defines `warm.spot() -> Spot` and `warm.spotSum(Spot) -> f32` (VM-level, which pre-links the
      same erased shapes for both call-site kinds); `ClassInitialisationProbe` defines the engine-level
      `shared.spot` and `shared.spotSum` through host interfaces after `declareStruct(ProbeSpot)`, called by the
      helper `sharedSpots` in path 6 (`PATH_6_OUTPUT` also checks `passedSpots`' value).
    - **Tests beyond the step's list.** `HostFunctionsTest.aBuildersHostFunctionUsesOnlyTheRecordsDeclaredBeforeIt`
      (also two engines from one builder).
30. **Bridges for `vm.call` and `vm.function` (step 30).**
    - **Lowered, not emitted by hand.** The step named an `internal.codegen.BridgeEmitter`; the bridge is instead a
      lowered function that `internal.lowering.BridgeLowering` builds from the nodes records already use
      (`RecordLowering.fromRecord` and `recordOf`, now package-private, `ScalarOperands`,
      `RegisterTransfers.callResult`), with a `FunctionSymbol` named `f$host` whose parameter and result types are
      `OpaqueType(record)` for structs, so that `MethodDescriptors` gives its JVM type. `FunctionEmitter` emits it,
      the Java-call handlers, line numbers and verification come for free, `ModuleSizeCheck` weighs it as a
      function with no code of its own, and `RegisterDiscipline` and `LoweringInvariantTest` see it as any lowered
      function. `Lowerer.lower` takes the engine's `StructRecords` (the compiler and the four lowering test helpers
      pass their scope's), since only the engine knows the primary records. Every node of a bridge is at the
      function's name, the line its trap reports.
    - **What `ExportedFunction` carries.** Not a bridge descriptor but `typeWithoutRecord`, the first compound type
      that is not a struct with a primary record (`HostBridges.typeWithoutRecord`, so the message of a function
      taking `vec3` and `Outcome` names `Outcome`); `bridged()` and `methodName()` follow from it. `HostCalls` reads
      the record class of each struct parameter from the call site's type, which is the bridge's JVM type.
    - **Messages.** A record other than the primary one in a host interface: `cannot call function 'sum' of module
      'game', fn(vec3 (com.example.Position)) -> f32, through com.example.OtherSum: parameter 1 ('v') of type 'vec3'
      must be its primary record com.example.Position, not com.example.OtherPosition` (`the result of type 'vec3'
      ...` for a result). A wrong record through `vm.call`: `argument 1 of function 'sum' must be an instance of
      com.example.Position for type 'vec3', not an com.example.OtherPosition`.
    - **Stack frames.** `ScriptStacks.scriptFrames` drops an `f$host` frame when the frame just inside it in the Java
      stack trace is `f` of the same class (`HOST_BRIDGE_SUFFIX`); otherwise it shows it as `f`.
    - **Warm-up interface.** `HostInterfaces.functionalMethod` rejects an interface whose package is not exported,
      as `RuntimeWarmUp`'s is: `VmRuntime.function(module, function, interface, method)`, package-private, makes
      the entry point without that check; the public `function` checks, then calls it. The tests of the package
      `internal.runtime` (`ScriptStacksTest`, `ReturnRegistersTest`) use it for their interfaces too.
      `ClassInitialisationProbe` exports `flipped(ProbeSpot) -> ProbeSpot`, which `host.reenter` calls through a
      typed entry point (`SpotFlip`, created before `Start`) and `vm.call`, deep in path 1.
    - **Fixtures.** `internal.runtime.ThrowingSpot` (an accessor that throws, for `ScriptStacksTest`) and
      `CallingBackSpot` (an accessor that runs a hook, for `ReturnRegistersTest`).
    - **Bug fixed.** Since step 29, `HostCalls.describe` built a two-argument `FunctionSignature`, which throws
      `IllegalStateException` for `string?` and `Hero?`: an arity error of `vm.call`, or a mismatch of `vm.function`,
      on an exported function with a nullable parameter threw it instead of its `IllegalArgumentException`
      (`HostCallsTest.aMessageShowsNullableTypes`). `describe` now builds the signature with the call site's type.
    - **Tests beyond the step's list.** `RecordMappingTest` also calls a function without a value through its bridge
      and checks the arity message's signature; `CompilerLimitsTest` compiles, verifies and runs the bridge of a
      function of 255 parameter slots (15 records of 16 values and 15 `i32`s).
31. **Snippets returning records (step 31).**
    - **`ExpectedResult.AsRecord`, not `Record`.** Error Prone's `AvoidCommonTypeNames` rejects a nested type named
      `Record` (it clashes with `java.lang.Record`); the case is `AsRecord(Type struct, Class<? extends Record>
      record)`. `HostTypes.expectedResultOf(ScriptType, JavaClasses)` makes it for a struct record's token, and
      `ExpectedResult.of` for every other type; `Vm.snippet` and `Engine.compileSnippet` call it.
    - **Lowered, not emitted by hand.** As for bridges (amendment 30), `SnippetClassEmitter` is unchanged: the
      bound snippet carries `resultRecord` (the requested record, or the primary record of an untyped struct
      value, set by `SnippetBinder`), and `Lowerer.lower` builds the record with `RecordLowering.toRecord` (through
      `ScalarExpansion.records()`): the value's scalars, impure ones stored in hidden locals first, then the
      construction, the block's value; the lowered snippet's result type is `OpaqueType(record)`, which gives
      `$snippet` its JVM type. A constructor's trap reports the line of the snippet's value.
    - **Token resolution.** `HostTypes.toType(ScriptType, JavaClasses)` (no longer `ClassLookup`: every caller has
      the engine's table) maps a struct record's token to its struct and rejects its nullable form: `the type
      'com.example.Position?' cannot be used: the record com.example.Position stands for the struct 'vec3', and its
      nullable form would be an Option, which the host cannot receive`. `SnippetInterfaces.resultTypeOf` takes
      `JavaClasses` and accepts struct records; `HostTypes.MAPPED_TYPES` names the records.
    - **Struct globals until step 32.** Since the token now resolves to a struct type, `DefinitionChecks
      .checkVariable` rejects a non-null struct record type with `variable 'spawn' cannot be of type
      'com.example.Position': global variables of struct types are not supported yet` (step 32 replaces this).
      `defineConstant` already rejected every class token.
    - **Test host.** `TestScript.SnippetSection` holds either a built-in `expected` or a fixture `record`, and
      `expectedOn(JavaClasses)` resolves the record on the file's engine; a `// snippet:` name that is neither a
      result type nor `FixtureClasses.structRecord` fails the parse.
    - **Warm-up.** `RuntimeWarmUp` adds `SPOT_SNIPPET` (`Spot { x: f32(warm.bonus), y: 0.5 }`) as a typed handle
      (`SpotSnippet`, through `VmSnippets.handle`, which needs no exported package) and to the evaluated texts;
      `ClassInitialisationProbe` does the same with `ProbeSpot` (`SpotSnippet`), deep in path 1.
    - **Tests beyond the step's list.** Scripts `snippets/engineStructSnippet`, `recordFromHostFunctionSnippet`,
      `recordSnippetTypeMismatch` (E0241), `recordConstructorTrapSnippet`; `SnippetCacheTest` (the two records'
      keys and installed method types), `StandardTestHostTest` (a record printed, `Placement` rejected),
      `RecordMappingTest` (nested and nullable records from a typed snippet, `vm.evaluate` of a `Placement` and
      E0279 for `vec2`, a record the engine does not know, `defineConstant` and `defineVariable` of a record type).
32. **Struct global variables: VM and host side (step 32).**
    - **Emitted, not lowered.** The bridge unit's class is generated directly with the Class-File API by
      `internal.codegen.GlobalBridgeEmitter`, which `internal.runtime.GlobalBridgeCompiler` calls; amendment 30's
      lowered bridges do not fit here: the record nodes of the lowering always get M3's handler, which turns a
      record's exception into a `java exception` trap, whereas a struct global's bridge lets it reach the host
      unchanged (design 8.3, 10.3); and the unit has no source, no line numbers and a linkage list known before its
      code (the cells, in layout order: `RuntimeReferences.loadLinkageEntry(code, index, ...)`). The emitter reuses
      `VariableEmitter.cellClassOf` and `castClassOf` and `JavaEmitter.canonicalConstructorDescriptor`. Each linkage
      constant is named `path$scalarPath` with `.` replaced by `$` (`world$spawn$x`). The compiler audits every unit
      with `SandboxAudit` when it compiles it (an `IllegalStateException` on a violation), and defines it in a loader
      named `script:<global PATH>`.
    - **Nullable nested records.** `get$host` builds `null` for an `Option` whose tag is `None`; `set$host` writes
      the tag of `None` and neutral values (`0`, `0.0`, `null`) into the other slots for a `null` component.
    - **One trap.** `set$host` checks each non-null reference component, nested records included, with
      `JavaBoundary.checkReturned`, so a `null` there is a `java returned null` trap that reaches the host (before
      any cell is written); design 8.3 and 10.3 now say so instead of "cannot trap".
    - **Phases in `GlobalState`.** `VmRuntime` passes its `GlobalBridgeCompiler`, a `StructBridgeCompiler` (vm
      package), to `GlobalState.defineStructVariable(path, VariableSignature, value, bridges)`, rather than a ready
      `StructBridge`, so that the three phases stay in one method: checks (engine definitions, dependants of the
      old entry, and `DefinitionTable.requireDefinable`, split out of `add`, so a path that is a namespace is
      refused before any record code runs), build (cells from `Layouts` and `Cells.newCell`, bridge, `set$host`),
      install. `VmRuntime.defineVariable(path, VariableSignature, value)` routes every host variable definition;
      `DefinitionChecks.checkVariable` returns the `VariableSignature` (the record is the token's own class).
    - **Entry.** `GlobalEntry` has `scalarCells()` and `structBridge()`; retiring sets the bridge to `null` (the
      only reference to the unit); `cell()` of a struct variable throws `IllegalStateException`.
    - **Signature text.** `VariableSignature.describe()` names the record by its binary name, as
      `FunctionSignature` does: `vec3 (record com.example.Position)`. Its compact constructor requires a record
      class exactly for a struct type; a two-argument constructor serves the other types.
    - **Warm-up.** `RuntimeWarmUp` defines `warm.place` of `Spot`; `ClassInitialisationProbe` defines `probe.spot`
      before `Start` and reads, writes and reads it again in `host.reenter`, deep in path 1.
    - **Tests beyond the step's list.** `GlobalStructVariableTest` also covers `bool`, `string` and `string?`
      components (`Flags`), nested and nullable records and a nullable class (`Placement`), a `null` non-null
      component (`java returned null`, no cell written), a failed first definition (nothing defined) and a failed
      same-signature redefinition (value kept). It observes the unit through a record whose accessor notes its
      caller's class loader (`StackWalker`). `SignatureTest` checks the record-class rule of the constructor.
33. **Struct global variables: script side (step 33).**
    - **Lowered forms.** One scalar of a struct global is a `semantics.GlobalScalar(path, signature, index,
      scalarPath, type)`; lowering reads it with the `Lowered` node `BoundExpression.GlobalScalarRead` and stores into
      it through `ScalarPlace.GlobalCellPlace`, so a store of one scalar field (`world.spawn.x = 1.0`) is a
      `ScalarAssignment` of one target. `lowering.GlobalVariableScalars` makes them from `Layouts`, as
      `ModuleVariableScalars` does for module variables. `ScalarExpansion` takes a `GlobalVariableRead` apart and
      lowers a `GlobalVariableAssignment` of a struct type with `assignWhole`; the root of a field place is
      `FieldPlace.PlaceRoot.GlobalVariableRoot(path, signature)`. `Purity.hasNoEffect` counts a `GlobalScalarRead`,
      so a field read of a struct global reads only the field's cells. The emitter loads each cell through the
      linkage constant `VariableEmitter.constantNameOf(path, scalarPath)` (`world$spawn$x`), which the bridge unit's
      emitter now shares; `ModuleSizeCheck` counts each such constant and each global cell a `ScalarAssignment` writes.
    - **E0240 on fields.** `AssignmentBinder.resolveStructField` reports a field of a read-only struct global, at any
      depth, with the whole path (`cannot assign to 'placement.at.z' because it is read-only`).
    - **Linkage.** `GlobalState.scalarCellOf(path, signature, scalar)` resolves `LinkageRequest.GlobalScalar`. The
      dependency on the path is the one `BindingContext.resolveGlobal` already records for every global; nothing new
      was needed for it.
    - **Record code that defines the path itself.** An accessor run by `set$host` is host code and may call
      `defineVariable` for the same path. Before this step, a first definition then failed in `table.add` with
      "already defined" after the inner definition was installed, and a redefinition retired the inner definition's
      table record and entry without marking the entry retired. Decided from 5.9's rule (the host sees a clear
      exception and no half-installed definition): once the value is written, `GlobalState.defineStructVariable`
      requires the path to still have the entry it had before (`null` for none), not retired, and runs the checks
      again (dependants, `requireDefinable`); otherwise it throws `IllegalStateException` (`cannot define 'spawn': the
      code of its record changed its definition while the initial value was being written`) and installs nothing,
      so the definition the record's code made stays whole. The same applies to a same-signature redefinition whose
      record's code replaced the definition. The Javadoc of `Vm.defineVariable` and `defineReadOnlyVariable` and
      design 8.3 say so.
    - **Test host.** `RecordValueParser` reads the tuple form and builds the record when the file is read (the
      fixture records are immutable values; a class-typed component's object is made then too). `null` is accepted
      only for a component annotated `@Nullable`. A record type is a fixture record's simple name; `Position?` and a
      `constant` of a record type are rejected. `SetupDirectiveParser.tokens`, `valueOf` and `argumentValue` became
      package-private for it.
    - **Warm-up.** `RuntimeWarmUp` defines `warm.place` before installing its modules, and `JAVA_MODULE` writes a
      field of it, then the whole value, and reads it; the host-side `get`/`set` stay at the end. In
      `ClassInitialisationProbe`, path 1 writes a field of `probe.spot` and the whole value, then prints the sum of its
      coordinates (`4.0`, added to `PATH_1_OUTPUT`), after `host.reenter`.
    - **Tests beyond the step's list.** `GlobalStructVariableTest`: the three record-code redefinition cases (first
      definition, another signature, same signature); `VmRuntimeTest.aGlobalScalarEntryResolvesToItsCell` also checks
      that a module links only the cells it reads. `TestScriptParserTest.recordSetupDirectivesFailLoudly`. The scripts
      also cover a declared struct global (`stats: Stats`), a struct global read in a snippet, and a redefinition
      with the same signature between two modules (`readOnlyStructGlobalRead`).
34. **Allocation measurement and coverage audit (step 34).**
    - **Measurement.** `AllocationProbe` (test package `internal.codegen`) is the child JVM's main class;
      `NoAllocationTest.warmedUpCodeAllocatesOnlyTheRecordsItPassesToJava` starts it twice, with
      `-XX:-DoEscapeAnalysis` and with `-XX:+DoEscapeAnalysis` (the default hosts run), on a class path of the
      build's own classes only (`target/classes` and `target/test-classes`, as `CompilerStackTest` does), and reads
      its figures from a file named by its argument (Error Prone's `SystemOut` forbids printing). The tests' module
      does not read `java.management` at compile time either, so the probe finds the `ThreadMXBean` reflectively and
      calls `getThreadAllocatedBytes(long)` through a method-handle proxy, which boxes nothing. The mapped call is a
      static `Gauge.level(String)` nested in the probe; `AllocationSink` lives beside the probe (no suite file uses
      it). The warm-up is 200,000 calls each of `step`, of `keepAll(1)` and of the Java loop with a count of 1; the
      crossing is measured as one call of `keepAll(100000)`, whose script loop calls the sink 100,000 times, against
      the Java loop of 100,000. Measured with Temurin 25: 0 bytes for `step`, 2,400,000 bytes (24 per record) for
      both the crossing and the Java loop, with and without escape analysis.
    - **Bug: the warm-up needed JSpecify at run time.** `RuntimeWarmUp` declared `WarmUpTarget` with `nullMarked()`
      and relied on `@Nullable` for `maybeSpot`, `kept` and the parameter of `aim`. JSpecify is a static
      dependency: without it on the class path the annotations are dropped, the warm-up's module failed to compile,
      and the first VM of the process failed with `ExceptionInInitializerError`. `WarmUpCoverageTest` gains
      `theWarmUpRunsWithoutJSpecify` (`BareClassPathProbe`, on the build's classes only). The engine now declares
      `nullable("maybeSpot", "kept")`, and `WarmUpTarget.aim` is replaced by the static
      `WarmUpTarget.Sight.aimed(@Nullable Spot) -> @Nullable Spot`, declared without options (a parameter's nullness
      has no option of the declaration), so that its parameter and result are nullable with or without the
      annotations.
    - **Markers.** Script paths are marked by script comments in the module texts, the host-side ones
      (`bridge-function`, `bridge-call`, `record-snippet`) by Java comments beside the host's call. The test finds the
      sources through a new Surefire property, `script.source.root` (`script/src`).
    - **Size allowances.** The estimate is three to six times the real code of struct copies, struct-returning
      calls, record crossings and decision trees (16 bytes per node, by design). `CompilerLimitsTest` therefore
      checks, per kind, that a function of nearly as many repetitions as the check allows verifies and has more than
      a sixteenth of the code limit, and that one whose real code would be twice the limit gets E0209 rather than a
      class-file failure. `ModuleSizeCheckTest` gains the per-statement cases M4 lacked: struct copies and
      comparisons, struct-returning calls, sum type constructions and tag matches, `i32` matches with a guard, an
      `if let` on an `Option` of a struct, vector operations, a struct return's body, and the constant pool of
      struct and sum type module variables.
    - **Design 13.2 audit.** Every directory and the three snippet files exist. Files added for the items no file
      covered: `options/expectedTypeFromOverloads`, `noExpectedTypeFromDifferingOverloads`,
      `overloadChosenByOptionType`, `expectedTypeFromScriptMethod`, `expectedTypeInMatchArms`;
      `results/nonCallIfBranchValue`; `never/neverFirstBranch`, `neverInElseIfChain`, `allBranchesNever`,
      `breakContinueBranches`; `patterns/enumConstantOnNullable`, `typePatternOnOpaqueType`,
      `bindingLooksLikeStructName`; `match/stringRangeOnNullable`, `missingNoneWitness`, `missingErrWitness`,
      `missingStructFieldWitness`, `missingNonNullWitness`; `java/globals/hostGetsStructGlobal`;
      `java/results/guardCallRunsPerTry`. New fixtures: `Probe.aimWith` (two overloads with the same script type in
      first position), `Probe.mark` (two overloads that differ there) and the host function `spawnText`, which reads
      `world.spawn` through `GlobalVariable.get`. Left to Java tests, since the suite has no directive for them:
      host functions with records on an engine shared by two VMs (`HostFunctionsTest`) and the bridges of exported
      functions through `vm.function` and `vm.call` (`RecordMappingTest`); no fixture has a record-taking Java
      constructor.
    - **Design corrected.** Design 4.2 said W0005 flags a pattern binding named like a struct, a sum type or a
      built-in type. A binding is a local, so such a name is E0214 (a module type or engine struct, 1.1) or E0215 (a
      built-in type), as `DIAGNOSTICS.md` says; only declared Java classes warn. Design 3.5 now says that `break` and
      `continue` make a block `never` only where the block is not used as a value (elsewhere they are E0218).
    - **One error for a rejected jump (follow-up).** A `break` or `continue` rejected by E0218 inside an `if` or
      `match` used as a value left a branch of type `()`, so E0211 followed (`'()' and 'i32'`), and a rejected
      `break` left its loop without a way out, so the code after it was W0002. `ExpressionBinder.valueType` now gives
      a value block without a trailing value that holds a rejected statement (an expression statement of an error)
      the error type, which an `if` or `match` does not compare; `StatementBinder.bindJump` still notes a rejected
      `break` as a reachable break of its loop. The same holds for a `return` rejected by E0219 (outside a function).
      Tests: `CheckerTest.aRejectedJumpInAValueIsReportedOnce`, `never/rejectedJumpInValue`.
    - **A Java constructor taking records (follow-up).** New fixture `Beacon(Placement, @Nullable Position)` with
      `description()`, declared by every engine (its README row added); `java/records/recordsToConstructor` passes a
      struct nesting a `vec3` and an `Option<vec3>` field, and `Some` and `None` for the nullable record parameter,
      to `new`. It worked without a change.
35. **Example `turrets` (step 35).**
    - **Beyond the step's list,** as suggested in review, so that the example shows every host-facing form of M4:
      `Tally` is declared with `declareStruct`, the VM defines the struct global `score: Tally`, which the script
      updates field by field (`score.shots += 1`) and the host reads as a record at the end; the script's `Threat`
      struct defines `<` and compares with the derived `>=`. Drones fly toward the base and crash into it if not shot
      down (`World.moveDrones`, host only); `World.mount(name)` gives each turret's mount as a `Vector3`, which the
      host also passes to the bridged `aimPoint(vec3) -> vec3`. `World.turn(name, quat)` takes each turret's facing
      as an `Orientation`, whose heading the host prints. `TurretsExampleTest` also checks that a `match` on a `Drone`
      without the `Tank` arm is E0269 and that `new Vector3(...)` is E0229.
36. **Benchmarks (step 36).**
    - **Method names.** Each benchmark class holds the script and its Java baseline as `scriptX` and `javaX`, as the
      earlier benchmarks do: `VectorBenchmark.scriptLoop`/`javaLoop` (`loop`), `scriptLoopFloats`/`javaLoopFloats`
      (the references on `f32` and `float` locals, both measured), `scriptCallSmall`/`javaCallSmall`,
      `scriptCallLarge`/`javaCallLarge`; `WideStructBenchmark.script`/`java`; `ReturnBenchmark.scriptReferences`/
      `javaReferences`; `ModuleVariableBenchmark.script`, `javaRecordFields` and `javaFloatFields`;
      `MatchBenchmark.scriptSum`, `scriptStrings`, `scriptTypes` and their `java` forms; `ResultBenchmark.scriptOk`,
      `scriptErr` and their `java` forms; `RecordBoundaryBenchmark.scriptRecord`, `scriptFloats`, `javaRecord` and
      `javaFloats` (the script and Java each call both overloads); `BridgeBenchmark.scriptRecords`, `scriptFloats` and
      `java`.
    - **Host classes.** One top-level record, `Vec3`, serves as the Java baselines' vector and as the record that
      `RecordBoundaryBenchmark` and `BridgeBenchmark` map to `vec3` (its primary record there); `BoundaryHost` is
      top-level and keeps records and `float`s in static fields. `BenchShape` and its three classes, the words and
      shapes the `match` loops read (`BenchWords`, `BenchShapes`, whose `at` results are annotated `@NonNull`, since
      the benchmarks' package is not null-marked), `Hero` and the mapped-exception class are nested in their
      benchmark classes, as `JavaCallBenchmark`'s are.
    - **Run.** The benchmarks run on the class path of the jars that `./mvnw -B -pl script-benchmarks -am package
      -DskipTests` builds, as for M2 and M3, rather than after `install`, which would replace the snapshot in the
      shared local repository.
37. **Design documents (step 38).**
    - **Two new subsections** instead of design 18's "no new chapter": pattern analysis (usefulness, budgets, decision
      trees, class cells) and the record boundary (declaration and mapping, crossings, bridges, struct global
      variables) are each too large for an existing file, so they are 3.7 (`03-07-pattern-analysis.md`) and 5.16
      (`05-16-struct-records.md`), each with an index entry; no existing section number changes. 3.5 also states the
      weights of `ModuleSizeCheck`, and 1.4 lists M2's and M4's benchmark classes and the `turrets` example. Design 18
      lists the new files.
    - **`ModuleVariableBenchmark` is a documented exception.** It misses design 15's threshold (1.36 against 1.10 on
      `static float` fields). The cause is module-variable storage, one cell per scalar with all cells sharing one
      field, not the data types: a `vec3` module variable costs exactly three `f32` module variables, and Java on six
      one-`float` cell objects costs the same as the script. Design 15 states this benchmark's threshold against Java
      on cell objects and records the gap to `static` fields as a known cost; `benchmarks.md` has an "Exceptions"
      section, and design 5.2 describes the cost with its numbers.
38. **Final check (step 39).**
    - **A JMH baseline for `ModuleVariableBenchmark`'s exception.** Amendment 37 stated the benchmark's threshold
      against Java on one-`float` cell objects from a probe outside JMH. `ModuleVariableBenchmark.javaFloatCells`
      now measures it: six instances of a nested final class `FloatCell` (one non-final `float` field, `get` and
      `set`) held in `static final` fields, as the generated code holds its six `F32Cell`s as dynamic constants,
      updated in the generated code's order (the three sums, then the stores, the last component first). The four
      methods ran together with three forks of five warm-up and five measured iterations of one second: script
      1286.2 ± 14.4 ns, cells 1290.5 ± 26.8 ns, `static float` fields 915.8 ± 12.8 ns, `static Vec3` fields
      3849.0 ± 148.6 ns. Under the noise rule the script is at 0.97 of the cells (met) and 1.37 of the `float`
      fields; the JMH figure agrees with the probe. `benchmarks.md`, design 15 and design 5.2 give these figures.
    - **Stale comments.** `PatternResult.tree` and `PatternAnalysis.checkIfLet` described M3's `if let` forms as
      having no decision tree; since amendment 20 every `if let` condition is a `BoundCondition.PatternMatch`, so
      the check that returned no tree for other conditions was dead and is removed. The retired E0246 entry of
      `DIAGNOSTICS.md` described the rule of steps 12–19 rather than M3's; it now gives M3's rule, and the retired
      E0249 entry lists the positions M3 rejected more fully.
    - **Placeholders.** No script carries an auxiliary error, no TODO or FIXME was added, and no "not supported
      until" path remains. The remaining `IllegalStateException("not lowered: ...")` throws guard the pipeline's
      order and are unreachable from a valid program by construction: `JvmTypes` (compound types, which lowering
      always takes apart), `ExpressionEmitter` (`MatchValue`, which `MatchLowering` always replaces), `Lowerer`
      (`FieldStore`, handled by `ScalarExpansion.handles`; `Lowered` nodes, which only lowering creates; a
      `PatternMatch` condition, lowered with its `if` by `MatchLowering`), `Spiller` (the forms the `Lowerer` has
      already rewritten: `FieldStore`, `Discard`, compound stores, `match` and `for` statements), `Completion`
      (only a block or an `if` can fail to complete), `ScalarExpansion.expandOperation`, `OptionCallLowering` and
      `VectorLowering` (defaults of switches whose callers pass only compound-valued operations, `Option`-valued
      built-ins and the operators of the matching result kind).
    - **Documents brought in line with earlier amendments.** `DIAGNOSTICS.md`: E0229 lists the types M4 adds and
      its pattern and `new` cases (amendments 11, 12, 26); E0226 and language 5.2 say which fields of a struct
      constant fold on their own (amendment 6); E0209 gives the snippet's local-slot message (amendment 4); E0202
      and language 8.2 give the message of a range whose bounds differ in type (amendment 11); E0105 and language
      6.1 count a struct construction as a level (amendment 3); E0214 covers engine struct names (amendment 26).
      Design 5.9 gives the signature texts of a rejected redefinition (amendments 29, 32).
39. **Implementation review, round 1.** The fixes of the review's findings (`reviews.md`), where they go past what a
    finding stated:
    - **Size check (B-1).** The estimate moves from `ModuleSizeCheck` into `CodeSizeEstimate`, an upper bound of the
      bytes a statement or function emits with short jumps and with long ones: the statements that store a value, and
      the operands of the operations whose code is known exactly (arithmetic, unary operators, conversions, calls,
      block values), are weighed by what they emit (a local 4 bytes, a constant 3 or 1, an operator 3, a cell read 9
      and write 6, a register read 12 and write 9, a call 5); `match` trees by their tests, switches (a
      `tableswitch` 20 + 4 per value of its range, a `lookupswitch` 20 + 8 per case, a string switch 24 + 28 per
      case), range bounds (10), jumps (3), guards (16) and bindings (11); everything else keeps its generic weight
      (16 per node and its allowances), whose slack covers its children. A function fits when its short-jump estimate
      fits 32,767 bytes or its long-jump estimate (forward jumps widened: 8/3 of the bytes of jumps and the nodes
      around them) fits 65,535; the parts of a module initialiser are split by the short-jump estimate. The
      balanced-tree tests of `CompilerLimitsTest` grow from 14 to 15 levels to stay past the limits; their assertions
      are unchanged. New tests: `ModuleSizeCheckTest` weighs each exactly weighed node against its real code, and a
      large function's long-jump estimate against its real code; `CompilerLimitsTest` compiles and runs 500 `vec3`
      updates in one function and matches of 450 integer literals and 400 disjoint ranges.
    - **Record components (C-1).** `Lexer.isIdentifier` is shared with `StructRecordsBuilder`, which rejects a
      component that is not an identifier or is a keyword. `GlobalStructVariableTest.Flags` renames its component `on`
      (a keyword) to `enabled`. The `$` collision test generates its record with the Class-File API, since Checkstyle
      forbids `$` in record component names. No path without records can collide: script identifiers are ASCII
      letters, digits and `_`, and global paths are checked as identifiers.
    - **A broken `return` (A-1).** The parser keeps a `return` whose value has a syntax error, with an erroneous
      value, as it keeps a broken declaration.
    - **Constructions in heads (A-2).** A new code, E0115: a `{` after a path in a head position, followed by
      `name:` or `name,`, is reported once and parsed as a construction to its `}`, so the statement is kept and read
      as meant. `Name { x }` and `Name { }` stay a name and a body, which they may be.
    - **`never` operands (A-3).** `NeverOperands` binds an operator, conversion, member access, method call,
      `print` or interpolation on a value of type `never` as the evaluation of its operands up to that value (a block
      value discarding the operands before it), so no back-end stage sees an operation on `never`; `&&` and `||` take
      a right operand of type `never` for a `bool`; an assignment to a variable of type `never` checks only its value;
      `StatementRule` accepts a discarded `never`. A module variable could take the type `never` from an initialiser
      that loops forever (`var g = { while true {} };`), and a function reading it crashed the emitter (no cell class
      for `never`): it is now E0282, a new code.
    - **Pattern budget (A-4).** A default matrix of the usefulness check charges its rows, not its rows times its
      columns: it shares the tails of its rows and builds no cell. A dispatch on 55 `bool` fields spends 237,217
      units (it spent 1,392,987); `match/matchTooComplex` still spends 1,859,958 and is rejected.
    - **Wordings (A-5, A-6, C-3).** E0273's count takes a singular; a pattern of `Some`, `None`, `Ok` or `Err` on
      another type names `Option<_>` or `Result<_, _>`; an exported function whose signature has a sum type, an
      `Option` or a `Result` "cannot cross to the host", while a struct without a primary record still "has no
      record".
    - **Documents.** The compiler's stack requirement (512 KiB for the deepest accepted programs) is stated in the
      `Engine` class documentation and `Vm.load`; `ModuleVariableBenchmark`'s threshold is again against `static
      float` fields, missed and recorded as an exception.
40. **Implementation review, round 2.** The fixes of the review's findings (`reviews.md`), where they go past what a
    finding stated or change the design:
    - **`never` constructions and scrutinees (A-1, A-2, A-3).** A struct, vector or variant construction (`Some`,
      `Ok`, `Err` included) one of whose values has the type `never` is that value, as an operator on it is: no
      `Option<never>` or struct holding `never` exists. A compound assignment of a `never` value stores nothing, as
      a plain one; a `never` scrutinee is not analysed and its patterns bind against nothing, and lowering keeps only
      the scrutinee's evaluation.
    - **Pattern budget (A-4).** The unit is a row scanned or a cell built: specialising a matrix charges its rows
      plus the cells of the rows it keeps, a default matrix its rows, and a clause matrix the same, so a matrix with no
      column (nested alternatives of literals) still pays for the rows it scans. Charging honestly roughly doubles
      what the budget tests spent (the ten-field `Option<bool>` struct of `match/moduleTooComplex` spends about
      1,240,000 units with its tree), so the budgets become 1,600,000 per match and 20,000,000 per module, the
      smallest round figures under which every existing budget test keeps its input and its outcome. The reviewer's
      inputs are rejected in under 400 ms. A `match` of literal arms now stops at about 850 arms (800 pass, 900 get
      E0276), where it stopped at about 1,400; the 450-literal and 400-range matches of `CompilerLimitsTest` still
      compile. Partitioning rows by literal would make a literal switch linear and lift that ceiling.
    - **Statement scopes (B-1).** Lowering and spilling keep the statements one statement becomes, when they declare
      a hidden local, in a block of their own (`StatementScopes`), so the next statement reuses their slots; a
      variable the statement declares for later statements is declared before that block with the zero of its type
      and assigned in it. The last statement of a list, and a statement that lowering wrote itself to declare a hidden
      local (a `slerp` weight), stay as they are. `LocalSlotReuseTest` pins `max_locals` (314 for 100 updates, 1,508
      before). A block statement weighs nothing. Since 500 `vec3` updates are now about 23 KiB,
      `ModuleSizeCheckTest`'s long-jump case declares 300 locals first, so that its accesses are `wide` as the
      estimate assumes, and makes 400 updates; `LowererTest` and `JavaCallBytecodeTest` look into the scope.
    - **Estimate (B-2, B-3, B-7).** Shared operands are counted once per place the emitter emits them. Comparisons
      (11 bytes, counted with the code that holds jumps) and the eager `&` of a compound equality (3) are weighed
      exactly under exact parents: struct equality drops from 500 to 217 estimated bytes per statement (123 real).
      Interpolation, `slerp` and `if` values keep generic weights, one and a half to three times their real code,
      which `docs/design/03-05-emitter.md` states as the ceiling. `ModuleSizeCheckTest` adds comparisons, struct and
      vector equality, and matches with nearly empty arms, so that bindings, switches, ranges and shared guards are
      measured nearly alone.
    - **Nesting (C-1).** A postfix operator is a level around everything before it, the code inside earlier
      operators included: the arguments of `vec3(…).x` are two levels deeper than the expression. Nested vector
      constructors and struct constructions read through a field then compile on a 512 KiB stack at the deepest
      depth accepted, which halves for those shapes (127 levels of `Box { value: … }.value`, where 250 were
      accepted). The documented requirement stays 512 KiB.
    - **Host boundary (C-2, C-3, C-7).** Script stacks leave out the frames of a struct global's bridge unit, so a
      trap from `set` or `defineVariable` has no frame and no module at fault. `GlobalVariable.set` throws
      `IllegalStateException` when the record's accessors retired the definition. An enum constant whose name is
      not an identifier or is a keyword counts as hidden to the pattern analysis, as a narrowed one does: a `match`
      on its enum needs `_` and never asks for it; the fixture `Lever` has two such constants.
