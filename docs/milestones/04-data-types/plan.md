# Milestone 4: Data types — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"). It has 31 steps. Each step is delegated to one
implementation agent, which reads that step and nothing else of this plan, works in the worktree
`.claude/worktrees/milestone-4` on the branch `milestone-4`, and ends with `./mvnw -B verify` and
`./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what now works (Conventional Commits,
subject only). Steps run one at a time, in order; each builds on the commits before it.

**What every agent reads before its step:** `docs/PROJECT_BRIEF.md` ("How a run works", "Code readability",
"Testing"), the root `CLAUDE.md`, the section "Conventions for every step" below, the design sections its step lists,
the indexes `docs/design/README.md` and `docs/language/README.md`, the chapters its step lists, and
`script/src/test/scripts/README.md`. The chapters of `docs/design/` and `docs/language/` are drafts of record for M4:
where they disagree with `design.md`, `design.md` wins (they are rewritten in steps 29 and 30).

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
- **Exhaustive switches.** Adding a case to a sealed type (`Type`, `BoundExpression`, `BoundStatement`,
  `BoundCondition`, `TopLevelItem`, `Expression`, `Statement`, `Pattern`, `TypeSyntax`, `LinkageRequest`, `Signature`,
  `ExpectedResult`) breaks every pattern switch over it at compile time; fix them all. The known sites:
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
  class is initialised and no `LambdaForm` spun after the warm-up.
- **Script tests:** one behaviour per file, a lower-camel-case name that is a valid module name, at least one
  expectation. A test of a valid program is a file that runs and prints. A new fixture class gets a row in the suite
  README (`ScriptSuiteCoverageTest` checks the fixture table); a new directive is documented there and tested in
  `TestScriptParserTest`.
- **Front-end steps.** Some steps bind constructs that only a later step lowers. In those steps no test compiles a
  valid program using them (the emitter would throw `notLowered`); the step says what it tests instead. A warning has
  no error to stop its file from running, so the warning files of such steps (W0004, W0005) also hold the line
  `let keepFromRunning: i32 = ""; // expect error E0210: expected a value of type 'i32', found 'string'`; step 13
  (step 14 for `f32` and `string` patterns) removes that line from each and makes the file run. Valid programs that a
  front-end step must still exercise (an exhaustive `match`, for instance) carry the same line.
- **Documents.** Each step updates `docs/DIAGNOSTICS.md` and the suite README for what it adds. The chapters of
  `docs/language/` and `docs/design/` are rewritten in steps 29 and 30, not per step; code comments and Javadoc are
  kept accurate in every step.
- **Generated code** of every suite file is verified (`ClassFile.verify`) and audited (`SandboxAudit`) by the runner;
  nothing is needed per step for that.

## Diagnostic codes

New codes:

| Code  | Constant                        | Template                                                                           | Step  |
|-------|---------------------------------|------------------------------------------------------------------------------------|-------|
| E0110 | `TYPE_NOT_AT_TOP_LEVEL`         | `types can only be declared at the top level of a module`                          | 2     |
| E0111 | `EXPECTED_PATTERN`              | `expected a pattern, found %s`                                                     | 9     |
| E0112 | `METHOD_WITHOUT_SELF`           | `a method must take 'self' as its first parameter`                                 | 6     |
| E0113 | `SELF_MISPLACED`                | `'self' can only be the first parameter of a method or a parameter of an operator` | 6     |
| E0114 | `TYPE_WITHOUT_MEMBERS`          | `'%s' needs at least one %s`                                                       | 2, 7  |
| E0257 | `TYPE_CONTAINS_ITSELF`          | `'%s' contains itself through %s; a struct or sum type cannot contain itself`      | 2     |
| E0258 | `TYPE_TOO_LARGE`                | `'%s' has too many %s: %d, the limit is %d`                                        | 2, 7  |
| E0259 | `TYPE_NESTED_TOO_DEEPLY`        | `'%s' nests types too deeply: %d levels, the limit is 32`                          | 2     |
| E0260 | `MISSING_FIELD_VALUE`           | `'%s' needs a value for '%s'`                                                      | 3     |
| E0261 | `FIELD_GIVEN_TWICE`             | `field '%s' is given twice`                                                        | 3     |
| E0262 | `TYPE_NOT_INFERRED`             | `the type of '%s' cannot be inferred here; store it in a typed variable first`     | 8     |
| E0263 | `FIELD_OF_JAVA_STRUCT_ASSIGNED` | `cannot assign to a field of '%s', a struct read from Java; assign the whole value` | 22   |
| E0264 | `OPERATOR_WITHOUT_OWN_TYPE`     | `operator '%s' of '%s' needs a parameter of type '%s'`                             | 18    |
| E0265 | `OPERATOR_PARAMETER_COUNT`      | `operator '%s' takes %s`                                                           | 18    |
| E0266 | `LESS_THAN_NOT_BOOL`            | `operator '<' must return 'bool'`                                                  | 18    |
| E0267 | `AMBIGUOUS_OPERATOR`            | `'%s' is ambiguous: both '%s' and '%s' define it`                                  | 18    |
| E0268 | `INVALID_TO_STRING`             | `'toString' must take only 'self' and return 'string'`                             | 6     |
| E0269 | `MATCH_NOT_EXHAUSTIVE`          | `this 'match' does not cover every value: missing case '%s'`                       | 11    |
| E0270 | `ALTERNATIVES_BIND_DIFFERENTLY` | `the alternatives of this pattern bind different names or types: %s`               | 9     |
| E0271 | `NAME_BOUND_TWICE`              | `'%s' is bound twice in this pattern`                                              | 9     |
| E0272 | `EMPTY_RANGE_PATTERN`           | `this range matches no value`                                                      | 9     |
| E0273 | `PATTERN_FIELD_COUNT`           | `'%s' has %d fields, but the pattern gives %d`                                     | 10    |
| E0274 | `PATTERN_FIELD_MISSING`         | `the pattern of '%s' does not mention '%s'; add it or '..'`                        | 10    |
| E0275 | `TYPE_PATTERN_NEVER_MATCHES`    | `a value of type '%s' is never a '%s'`                                             | 9     |
| E0276 | `MATCH_TOO_COMPLEX`             | `%s; split %s`                                                                     | 11    |
| E0277 | `TYPE_ARGUMENT_COUNT`           | `'%s' takes %s, found %d`                                                          | 2, 8  |
| E0278 | `WRONG_CONSTRUCTOR_FORM`        | `%s; write '%s'`                                                                   | 7, 10, 19 |
| E0279 | `NOT_RETURNABLE_TO_HOST`        | `a value of type '%s' cannot be returned to the host`                              | 5, 24 |
| E0280 | `EMPTY_TYPE_MISPLACED`          | `'()' can only be a type argument`                                                 | 2     |
| E0281 | `CONSTANT_CYCLE`                | `'%s' depends on itself through %s`                                                | 6     |
| W0004 | `UNREACHABLE_PATTERN`           | `unreachable pattern`                                                              | 11    |
| W0005 | `BINDING_LOOKS_LIKE_CONSTANT`   | `'%s' binds a new name here; %s`                                                   | 9     |
| W0006 | `UNREAD_RESULT`                 | `'%s' holds a Result that is never read; its error is ignored`                     | 17    |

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
| E0202        | template `operator '%s' cannot be applied to '%s' and '%s'%s`, the suffix `: field 'x' has no '=='` or empty | 3 |
| E0216        | template `cannot assign to '%s' because %s`; existing callers pass `it is ...` (their messages unchanged); fields: `'p' is a 'let' variable`, `'p' is a parameter`, `it is not a variable` | 3 |
| E0226        | template `the %s '%s' is not a constant expression`: `initialiser of constant` (unchanged messages) or `default of field` | 3 |
| E0209        | also a method needing more than 65,535 local slots                                           | 4     |
| E0205, E0208 | the type of no value is displayed `()` instead of `unit`                                     | 8     |
| E0237        | no longer for `Option`, `Result`, `Some`, `None`, `Ok`, `Err` (step 8), `vec2`, `vec3`, `vec4`, `quat` (step 19) | 8, 19 |
| E0211        | template `'%s' %s have different types: '%s' and '%s'` (`if` with `branches`, `match` with `arms`) | 9  |
| E0246        | narrowed to mapped-call scrutinees with patterns M3 does not support (step 10); retired (step 16) | 10, 16 |
| E0256        | template `'%s' holds no value here, so it cannot bind '%s'; write '%s(_)' or '%s()'`, every `()` position | 10 |
| E0247        | template `'if let' needs a pattern that can fail; this one matches every value of type '%s'`  | 11    |
| E0249        | retired                                                                                      | 15    |
| E0206        | also arm and branch values of statements, block values used as statements, constructions as statements | 17 |
| E0248        | template `the result of '%s' is discarded; it can fail with %s`, reported only for discarded calls | 17 |
| E0240        | also fields of read-only struct global variables                                             | 25    |

Reused without change: E0204, E0207 (`'m' is a function and must be called`), E0210 (M3's wording, the pattern's type
first), E0214, E0215, E0225, E0229, E0230, E0231 (`'Point' is a struct, not a value`, `'Outcome' is an enum, not a
value`, `'Money.dollars' is a method, not a value`), E0232, E0239, E0241, E0244, E0253.

## Trap kinds

No new `TrapKind` (design 10.3). A `match` has no failing path (step 13: complete sets have no default). Record
crossings (steps 22, 23) add sources to two existing kinds: `JAVA_EXCEPTION` (a record's constructor or accessor
throws) and `JAVA_RETURNED_NULL` (a `null` record, or a `null` non-null component, in a non-null position); step 22
updates their Javadoc and adds their script tests for records. Every trap kind keeps its script test
(`ScriptSuiteCoverageTest`).

## Where the plan refines the design

Each refinement is decided in the step named; steps 29 and 30 carry them into the chapters.

1. **Interim states** (steps 2, 3, 8–12): front-end steps bind constructs the back end lowers later. E0246, M3's "not
   supported until milestone 4", covers structural patterns until step 10 and mapped-call scrutinees until step 16.
   Warning files and valid programs of front-end steps carry an auxiliary error until step 13 or 14.
2. **Cells per scalar** (step 5): each scalar's cell is its own type's cell through the existing `Cells.newCell`:
   `I32Cell` for `i32` fields, tags and `int` pool slots, `BoolCell` for `bool` fields, `F32Cell`, `StringCell` for a
   non-null `string` field, `ReferenceCell` for every other reference slot (design 7.6 names `I32Cell` for every
   `int` scalar).
3. **Exported functions with struct types** are rejected by `vm.call` and `vm.function` from step 4 on; step 24 gives
   those with primary records a bridge.
4. **E0279 starts in step 5**, as soon as an exported function can return a struct to a snippet; step 24 lets structs
   with a primary record through.
5. **Decision trees are built by the checker** (step 12), so that usefulness and trees charge one budget object and
   every E0276 comes from one phase.
6. **Spilling before materialisation** (steps 15, 16): spilling first works on M3's `if let` over mapped calls and on
   loops, retiring E0249; materialisation then compiles every pattern over mapped calls, retiring E0246.
7. **Alternatives that cover everything** (step 11): for usefulness only, an alternative that binds no name and either
   has an irrefutable branch or lists the complete constructor set of its type with irrefutable sub-patterns is
   analysed as `_`. Without it, design 14's "100 fields of `true | false` stay within budget" cannot hold for the
   exhaustiveness query.
8. **Wordings the design leaves open**: E0257 and E0281 paths, E0216 for fields and `self`, E0231 for types and
   methods, E0270's detail, E0265 for `-` (the table above).
9. **Allocation measurement in a child JVM** (step 26), as `WarmUpCoverageTest` runs its probe: the module
   `be.imgn.script` does not read `jdk.management`, and the test configuration is not changed for it.
10. **Test host**: `Triangle` is declared only on request (step 11); snippet results of record types print as
    `Position(1.0, 2.0, 3.0)` (step 24).
11. **`Floats.identical`** is `Float.floatToIntBits` equality (step 14); **`f32.parse`** validates the ASCII grammar and
    then uses `Float.parseFloat`, which is correctly rounded (step 20).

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
  - `TypeOrigin`, a sealed interface: `ModuleOrigin(String moduleName)` and `BuiltInOrigin()`. (Step 21 adds
    `EngineOrigin`.)
  - `Type` gains `StructType(StructSymbol symbol)`, `SumType(SumTypeSymbol symbol)` and `OptionType(Type valueType)`.
    `displayName()`: the symbol's name; `Option<T>` as `Option<` + T's display name + `>`. The existing
    `ResultType(valueType, errorType)` becomes the script's `Result` type too (no new record). Equality is by record
    `equals`; symbols use identity equality (they are classes without `equals`), which is what type identity means
    (design 9).
- New package `internal.layout` (`@NullMarked`):
  - `ScalarKind { INT, FLOAT, REFERENCE }`.
  - `Scalar(String path, ScalarKind kind, ClassDesc jvmClass, Type type)`: `path` is the scalar's name relative to the
    value (`x`, `position$x`, `tag`, `int0`, `ref0`, `position$tag`); `type` is the script type of the scalar (`i32`,
    `bool`, `f32`, `string`, `string?`, a Java class type, or `i32` for a tag and for pool slots of `int` kind, `f32`
    for `float` pool slots, and for a reference pool slot the nullable form of its class's type, since unused slots hold
    `null`).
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
- `internal.runtime.ReturnRegistersTest` (new; grows in steps 5, 23, 24): accessors round-trip; `takeReference`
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
    syntax only; its binding needs step 8).
  - `StructDeclaration(String name, SourceSpan nameSpan, List<FieldDeclaration> fields, SourceSpan span)` and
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
- **Names.** `struct Point` and `fn Point()` in one module: E0214 on the second. A struct named `print` or `vec2`:
  E0215.
- **Interim.** Using a struct type as a value is E0231 (`'Point' is a struct, not a value`). A field default is parsed
  and bound in step 3; in this step defaults are parsed only.

**Diagnostics:** E0110, E0114 (`field` form), E0257, E0258 (`values` form), E0259, E0277, E0280; E0234 changed.

**Tests.**

- `ParserTest`: struct declarations, trailing commas, nested type arguments with each split token, `()`, E0110 in a
  block, in a function and in a snippet, E0114.
- `CheckerTest`: field types resolved; type names in scope before their declaration; a module type hiding a declared
  class.
- Scripts `structs/`: `declaredAndUnused.script` (a module declaring two structs referring to each other, then
  printing `ok`: runs), `emptyStruct` (E0114), `structInBlock` (E0110), `structInFunction` (E0110), `selfContaining`
  (E0257 with a one-step path), `cycleThroughTwoStructs` (E0257 once, on the first, two steps), `tooManyValues`
  (E0258: 128 `i32` fields), `exactlyLimitValues` (127 fields: declared and unused, runs), `nestedTooDeeply` (E0259:
  33 one-field structs), `duplicateTypeName` (E0214), `structNamedLikeFunction` (E0214), `structNamedLikeBuiltin`
  (E0215), `duplicateField` (E0214), `unknownFieldType` (E0229), `nullableStruct` (E0253), `typeArgumentOnStruct`
  (E0277), `localNamedLikeType` (E0214), `structAsValue` (E0231). `syntax/`: `unitTypeMisplaced` (E0280 on `let x:
  ()`), `unitReturnType` (E0280 on `-> ()`), `greaterSplitInType` (`let x: Option<Option<i32>>= 1;` reports only
  E0237 for `Option`, proving the split). `snippets/structInSnippet` (E0110).
- `functions/tooManyParameters.script` (13.3): the new E0234 message. New `functions/tooManyParameterSlots.script`:
  `struct Pair { a: i32, b: i32 }` and `fn wide` with 128 `Pair` parameters: `function 'wide' needs 256 parameter
  slots, the limit is 255`.

**Documents.** `docs/DIAGNOSTICS.md`: the seven new entries, E0234's message.

### Step 3 — Struct expressions (front end, about 1,300 lines)

**Goal.** Bind everything a script does with struct values: constructions, field reads, field places and their
assignment, equality, defaults, and struct-typed locals, parameters, returns and module variables. The back end comes
in steps 4 and 5, so this step tests diagnostics and the bound tree only.

**Design:** 1.2, 1.3, 1.4, 1.6, 1.8 (defaults that are scalar constants; struct constants are step 6), 11 (E0202,
E0216, E0226 changes). **Read:** `docs/language/05-declarations.md` (5.2, 5.4), `06-expressions.md` (6.3),
`07-statements.md`; `docs/design/03-03-binder-and-checker.md`.

**Classes.**

- `internal.syntax`: `ConstructionExpression(Expression path, List<FieldInitializer> initializers, SourceSpan span)`
  and `FieldInitializer(String name, SourceSpan nameSpan, @Nullable Expression value)` (shorthand when `null`).
  `ExpressionParser` parses `path {` as a construction in every expression except when `tokens.inCondition()` is
  true (the head-expression restriction already used by `parseCondition`), where `{` keeps opening the body.
  `(Point { x, y })` in a head expression parses through the parentheses, which reset the flag.
- `internal.semantics`:
  - `FieldSymbol` gains `@Nullable BoundExpression defaultValue` (folded scalar constant or `null` literal),
    resolved after all types, by `TypeDeclarationBinder`, with `ConstantBinder`'s folding.
  - `BoundExpression` gains the sealed group `Compound` with `StructConstruction(StructType type,
    List<BoundFieldValue> values, SourceSpan span)` (`BoundFieldValue(FieldSymbol field, BoundExpression value)`, in
    written order, the omitted fields' defaults appended in declaration order), `FieldRead(BoundExpression target,
    FieldSymbol field, SourceSpan span)` and `CompoundEquality(BoundExpression left, BoundExpression right, boolean
    negated, SourceSpan span)`.
  - `BoundStatement` gains `FieldStore(FieldPlace place, BoundExpression value, SourceSpan span)` with
    `FieldPlace(PlaceRoot root, List<FieldSymbol> path)` and the sealed `PlaceRoot`: `LocalRoot(LocalVariable)`,
    `ModuleVariableRoot(ModuleVariableSymbol)` (step 25 adds `GlobalVariableRoot`). A compound assignment `p.x += 1`
    is a `FieldStore` of `p.x + 1`, as M1 lowers compound assignments to locals.
  - `ExpressionBinder`: constructions (E0260 for the first missing field without default in declaration order, E0261
    for a field given twice, E0230 for an unknown field, E0210 for a wrong value type), field reads at any depth (E0230
    for an unknown field), `==`/`!=` on two values of one struct type (E0202 with the suffix `: field 'h' has no
    '=='`, naming the first field in declaration order whose type has no `==`, recursively for nested structs: the
    outer field is named), E0202 for any other operator on structs (step 18 adds user operators).
  - `AssignmentBinder`: a field is a place when its root is a `var` local or a module `var`. Otherwise E0216 names
    the whole place and the root: `cannot assign to 'p.x' because 'p' is a 'let' variable` (a `let` local or module
    `let`), `... because 'p' is a parameter`; a field of any other expression (a call result, a construction) gives
    `... because it is not a variable`. (`self` is a parameter: step 6.) E0216's template becomes `cannot assign to
    '%s' because %s`; existing callers pass `it is ` + their description, so their messages do not change.
  - E0226's template becomes `the %s '%s' is not a constant expression`; constants pass `initialiser of constant` and
    the constant's name, field defaults pass `default of field` and `Point.x`.
  - Defaults: a constant expression of M3 (scalars and strings) or `null` for a nullable field; a default that refers
    to a constant uses it as `ConstantBinder` does. A default of a struct type must wait for step 6: in this step it
    is E0226.
  - `ExpressionCompletion`, `BoundTreeWalker`, `Operands`, `MappedCalls` handle the new nodes.
  - Struct types are not printable (E0205) and not convertible (E0232) until step 6 adds `toString`.
- `internal.lowering.Lowerer` and the emitter: the new nodes throw `IllegalStateException("not lowered")`.

**Diagnostics:** E0260, E0261; E0202, E0216, E0226 changed.

**Tests.**

- `ParserTest`: constructions, shorthand, trailing comma, the head restriction (`if p == Point { x } {` parses `Point`
  as a name and the block as the body; with parentheses, a construction).
- `CheckerTest`: bound shapes of constructions (written order kept, defaults appended), nested field reads,
  `FieldStore` paths, equality.
- Scripts `structs/`: `missingField` (E0260), `fieldGivenTwice` (E0261), `unknownFieldInConstruction` (E0230),
  `unknownFieldRead` (E0230), `wrongFieldType` (E0210), `assignFieldOfLet` (E0216), `assignFieldOfParameter`
  (E0216), `assignFieldOfCallResult` (E0216), `equalityWithoutEq` (E0202 with the field suffix, a field of an opaque
  type), `addStructs` (E0202), `defaultNotConstant` (E0226), `nullDefaultOnNonNullable` (E0210), `printStruct`
  (E0205), `structToString` (E0232).

**Documents.** `docs/DIAGNOSTICS.md`: E0260, E0261, and the changed messages of E0202, E0216 and E0226 with an example
each.

### Step 4 — Struct values in locals and parameters (about 1,500 lines)

**Goal.** Compile struct values held in locals and passed as parameters: the scalar expansion in the lowering (design
7.5 rules 1–5), scalarised descriptors, `LocalVariableTable` and `MethodParameters` names. Struct-returning functions
and struct module variables are step 5; until then the lowering throws `IllegalStateException` for them, and no test
compiles one.

**Design:** 1.2–1.4, 7.1–7.3, 7.5 (rules 1–5; rule 7 is step 15), 7.11 (scalar weighting), 8.3 (exported functions
with struct types are not callable from the host). **Read:** `docs/design/03-04-lowering.md`, `03-05-emitter.md`,
`04-data-layout.md`.

**Classes.**

- `internal.lowering`:
  - `ScalarExpansion` (new), used by `Lowerer`: maps each compound `LocalVariable` to one scalar `LocalVariable` per
    scalar of its layout, named `name$path` (`p$x`, `hero$position$x`), with the original's `LocalKind` and span (so
    hidden locals stay hidden). It rewrites a compound expression into a list of scalar expressions, one per scalar in
    layout order: a local read into the scalar locals' reads; a construction into its initialisers (rule 3: when the
    written order differs from the layout order, each initialiser that is not pure is first stored into a hidden
    local, in written order, by a value block); a field read into the slice of the target's scalars (a target that is
    not an immutable local is first stored into hidden locals, rule 1).
  - Equality (rule 5): the pairwise comparisons, combined with the new `BoundBinaryOperator.BOOL_EAGER_AND` (emitted
    as `iand`, never produced by the binder), negated for `!=`; `f32` fields with `F32_EQUAL`, `string` with
    `STRING_EQUAL` or `NULLABLE_STRING_EQUAL`, references with `REFERENCE_EQUAL`.
  - Whole-value assignment and initialisation (rule 4): the lowered-only statement `ScalarAssignment(List<ScalarPlace>
    targets, List<BoundExpression> sources, SourceSpan span)`, with `ScalarPlace` a sealed interface of `LocalPlace(
    LocalVariable)` (and `CellPlace` in step 5).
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
- `internal.runtime.HostCalls` / `VmRuntime`: an exported function whose parameter or result types include a struct
  gets no host call site; `vm.function` and `vm.call` throw `IllegalArgumentException("function 'f' cannot be called
  from the host: its type 'Point' has no record")`; step 24 adds bridges. `ExportedFunction`
  keeps the script types, so the check reads them.

**Tests.**

- `internal.lowering.LowererTest`: expansion of a construction in and out of layout order (hidden locals only when
  needed), a nested field read of a temporary, equality, a whole-value assignment `p = Point { x: p.y, y: p.x }`.
- `internal.codegen.LocalVariableTableTest` (new): LVT entries `position$x`... with descriptors and scopes, no entry
  for hidden locals, `MethodParameters` names.
- `CompilerLimitsTest`: a function with struct locals beyond 65,535 slots is E0209.
- Public API test in `be.imgn.script` (the existing exported-function test class, `VmFunctionTest` or its
  equivalent): `vm.function` and `vm.call` of a function taking a struct throw `IllegalArgumentException`.
- Scripts `structs/`: `constructAndRead` (fields printed), `constructionOrder` (initialisers with side effects print in
  written order, out of layout order), `shorthandConstruction`, `defaultsApplied`, `nullDefault` (a `Hero?` field),
  `nestedFieldRead`, `fieldAssignment` (`var`, compound assignment, nested `hero.position.x += 1.0`),
  `copyOnAssignment` (changing a copy leaves the original), `copyOnArgument`, `swapFields` (`p = Point { x: p.y, y:
  p.x }`), `equalityIeee` (a NaN field: `p == p` is `false`), `equalityStrings` (content), `equalityReferences`
  (identity), `inequality`, `javaObjectInLetStruct` (`spawn.target.hp = 1` on a `let`), `structInLoop` (a struct `var`
  updated in a `while` loop).
- `functions/structParameters.script`: a function taking two structs and an `f32`.

**Documents.** `docs/DIAGNOSTICS.md`: E0209's new case. Suite README: the `structs/` directory row.

### Step 5 — Struct returns and struct module variables (about 1,400 lines)

**Goal.** Return structs through the return registers (design 7.4, lowering rule 6), store structs in module variables
as one cell per scalar (7.6), record the layouts in the compilation result, and reject struct snippet values (E0279).
Add the register-discipline check to the suite runner and the bytecode part of `NoAllocationTest`.

**Design:** 7.4, 7.5 (rule 6), 7.6, 7.1 (recorded layouts), 7.11, 8.3 (snippets: E0279), 10.4. **Read:**
`docs/design/04-data-layout.md`, `05-02-generated-code-and-vm-state.md`, `05-10-snippets.md`.

**Classes.**

- `internal.semantics`: E0279 in `SnippetBinder` when the snippet's value has a struct type (step 7 extends the
  check to sum types and step 8 to `Option` and `Result` by testing for any type whose layout is not one scalar; the
  test is written that way now: `Layouts` says whether a type is compound).
- `internal.lowering`:
  - Lowered-only nodes: the expression `RegisterRead(ScalarKind kind, int index, Type type)` (a reference read is
    emitted as `takeReference` and a `checkcast` to the type's class) and the statement `RegisterWrite(ScalarKind
    kind, int index, BoundExpression value)`, in a new sealed group `BoundExpression.Lowered` /
    `BoundStatement.Lowered` (with `ScalarAssignment`, which moves there).
  - Rule 6: `return e` of a compound type becomes `let $0..$n-1` = the scalars of `e` (hidden locals), the register
    writes of `$1..$n-1` (register `k` of a kind is the `k`-th scalar of that kind after the first scalar), then
    `return $0`. Every path writes every register.
  - A call of a compound-returning function becomes a value block `{ let $0 = call(...); let $1 = RegisterRead(...);
    ... }` whose scalars are `$0..$n-1`: **every** register of the result is read, whether or not the value is used (a
    call as an expression statement reads them too, so reference entries are cleared).
  - Compound module variables: one scalar `ModuleVariableSymbol` per scalar of the layout, named `name$path`
    (`player$position$x`), mutable as the variable; `ScalarPlace` gains `CellPlace(ModuleVariableSymbol)`. Reads are
    cell reads, stores cell stores, whole-value assignments `ScalarAssignment`s (cell, value pairs pushed in order,
    then stored in reverse). The initialiser method `$init$name` of a compound variable returns its value like a
    compound-returning function, and the module initialiser stores its scalars into the cells.
- `internal.codegen`: `MethodDescriptors` returns the first scalar's type; `ExpressionEmitter`/`StatementEmitter` emit
  `RegisterRead`/`RegisterWrite` with `RuntimeReferences`' registers constant (`ldc`), the index as a constant, and
  the accessor call; the snippet method `$snippet` never returns a compound (E0279). `ModuleSizeCheck` adds 16 bytes per
  register transfer, the registers' constant-pool entry once per unit, and one cell entry per scalar of a module
  variable.
- `internal.vm.Cells.newCell(Type)` already maps a scalar type to its cell (`I32Cell` for `i32`, `BoolCell` for
  `bool`, `F32Cell`, `StringCell` for non-null `string`, `ReferenceCell` otherwise): the scalar variables use it
  unchanged (refinement 2).
- `internal.layout.LayoutDescription(String typeName, List<FieldDescription> fields, List<VariantDescription>
  variants)`, `FieldDescription(String name, List<Integer> slots)`, `VariantDescription(String name, int tag,
  List<FieldDescription> fields)`; `CompilationResult.layouts()` lists one per struct and sum type of the module, in
  declaration order, and the module variables' recorded entries name each scalar cell.
- `internal.runtime.RuntimeWarmUp`: the module text gains a function returning a struct of an `i32`, an `f32` and a
  `string` field (all three register kinds), called and its result printed, and a struct module variable updated
  field by field; `ClassInitialisationProbe` calls both deep in its recursion.

**Tests.**

- `testsuite.RegisterDiscipline` (new test helper), called by `StandardTestHost` for every generated class after
  verification: in every method, the instructions between a static call and the register reads that consume it, and
  between the first register write and the following return, are only local loads and stores, constants (`iconst`,
  `bipush`, `sipush`, `ldc`), `checkcast` and register accessor calls; a violation fails the script test naming the
  method. `RegisterDisciplineTest` (new) feeds it a class file with a violation (an `invokestatic` between a call and a
  read).
- `internal.codegen.NoAllocationTest` (new; extended in steps 7, 8, 13, 16 and 19): compiles a module of struct code
  (locals, parameters, returns, module variables, equality) and checks that no generated method contains `new`,
  `newarray`, `anewarray`, `multianewarray` or a call of a `valueOf` method of a wrapper class.
- `ReturnRegistersTest`: a struct-returning function whose return expression calls a host function that calls back
  into the VM (an exported `i32` function that itself calls a struct-returning function) returns the right value;
  after a call of a function returning a struct with a `Hero` field, used and discarded, the reference registers are
  `null`; after a `call depth exceeded` trap in a recursion of struct-returning functions with reference fields, the
  reference registers are `null`.
- `LayoutTest`: the recorded `LayoutDescription`s.
- `ScriptStacksTest`: frames of a trap inside a struct-returning function.
- Scripts `structs/`: `returnStruct`, `returnStructAllKinds` (an `i32`, `f32`, `bool`, `string`, `string?` and `Hero`
  field), `returnDiscarded` (a call as a statement), `returnedFieldRead` (`make().x`), `nestedReturnCalls`
  (`combine(make(1), make(2))`, design 13.2), `recursiveReturn` (a recursive struct-returning function),
  `moduleVariable` (read, field writes, whole assignment), `moduleVariableInitialiser` (a struct-returning call as the
  initialiser), `moduleVariableUsedBeforeInit` (E0239 through a call, unchanged rule), `oneFieldStruct` (no registers).
  `snippets/structSnippetValue` (E0279 on a snippet calling an exported struct-returning function).

**Documents.** `docs/DIAGNOSTICS.md`: E0279. Suite README: `RegisterDiscipline` in the "Rules" section.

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
    `self` is E0112 on its name; `self` as a later parameter, or as a parameter of a top-level function, is E0113 on
    `self`. A method's `self` is a `PARAMETER` local of the owner's type. A method named like a field, or two methods
    with one name, is E0214. `toString` with another signature than `(self) -> string` is E0268 on its name.
  - `MemberResolver`: `value.m(...)` on a struct value finds the method (E0230 for an unknown member);
    `value.m` without a call is E0207 (`'m' is a function and must be called`); `Type.m` is E0231 (`'Money.dollars'
    is a method, not a value`). A method call binds as a `Call` of the method's symbol with the receiver as first
    argument.
  - `self.x = 1` is E0216 (`cannot assign to 'self.x' because 'self' is a parameter`).
  - `print`, `string(...)` and interpolation of a struct with `toString` call it (bound as a `Call`); without it they
    stay E0205 and E0232.
  - Constants: `ConstantFolder` folds constructions whose initialisers are constant, the defaults they omit, and
    field reads of constant structs into a `CompoundConstant(Type type, List<@Nullable Object> scalars)` (one value
    per scalar, layout order); `null` is a constant as a nullable field's initialiser. `FoldingBudget` charges one
    unit per scalar. A struct constant used in an expression is folded at each use (a `Literal` per scalar after
    expansion). `==` of two constant structs, methods and operators are not constant (E0226 in a constant).
  - `ConstantResolution` (new) replaces the order-based folding of constants and defaults: each constant and field
    default is folded on demand when first needed, with a set of declarations in progress. Reaching one in progress is
    E0281, reported once per cycle on the declaration of the cycle that comes first in the source, at its name: `'base'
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
  List<FunctionDeclaration> methods, SourceSpan span)` and `VariantDeclaration(String name, SourceSpan nameSpan,
  VariantForm form, List<FieldDeclaration> fields)` (positional fields carry only types). E0110 and E0114 (`variant`
  form) as for structs.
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
  - Equality (2.3): exists when every field of every variant has `==`, else E0202 with `: field 'Taunt.0' has no
    '=='`.
  - Constants: unit variants and variants of constant fields are constant expressions (`CompoundConstant`).
  - Methods and `toString` as for structs (step 6).
- `internal.lowering`: a variant construction writes every slot of the layout, the unused ones `0`, `0.0f` or `null`
  (7.1). Equality compares the tags, then a lowered-only `SwitchValue(BoundExpression selector, List<BoundExpression>
  cases, Type type)` on the left tag selects the variant's field comparisons (`true` for a unit variant), combined
  with `BOOL_EAGER_AND`. The emitter emits `SwitchValue` as a `tableswitch` whose last case is the default (no dead
  path).
- E0279 covers sum types (step 5's test is by layout). `NoAllocationTest` adds sum type code.

**Diagnostics:** E0278 (construction forms); E0114, E0257, E0258 extended.

**Tests.**

- `LayoutTest`: layouts of parsed enums match 7.1's table.
- `LowererTest`: unused slots written; `SwitchValue`.
- Scripts `enums/`: `unitVariant`, `namedVariant`, `positionalVariant`, `variantEquality` (same and different variants,
  fields compared), `variantInequality`, `sumTypeReturn` (all register kinds through pools), `sumTypeParameter`,
  `sumTypeModuleVariable`, `sumTypeConstant`, `sumTypeInStruct`, `enumMethod` (`fn isMiss(self) -> bool { return self
  == Outcome.Miss; }`), `enumToString`, `emptyEnum` (E0114), `enumInFunction` (E0110), `duplicateVariant` (E0214),
  `variantNamedSome` (E0215), `tooManyVariants` (E0258), `variantCycle` (E0257 through a positional field),
  `unknownVariant` (E0230), `enumAsValue` (E0231), `fieldAccessOnEnum` (E0230), `namedVariantCalled` (E0278),
  `unitVariantCalled` (E0278), `positionalVariantBraced` (E0278), `variantArgumentCount` (E0204), `equalityWithoutEq`
  (E0202 naming a variant field).

**Documents.** `docs/DIAGNOSTICS.md`: E0278, and the variant forms of E0114, E0257, E0258. Suite README: `enums/`.

### Step 8 — `Option`, `Result`, expected types, `()` and `never` (about 1,500 lines)

**Goal.** Make `Option<T>` and `Result<T, E>` ordinary sum types with `Some`, `None`, `Ok` and `Err` as expressions
typed by expected types (design 3.4), write the type `()` and its values, and add the `never` type. Matching a script
`Result` or `Option` comes with patterns (steps 9–13); in this step, `if let` over a `Result` that is not a mapped Java
call is E0246, the existing "not supported until milestone 4" code, which step 10 narrows and step 16 retires.

**Design:** 3.1, 3.2, 3.4, 3.5, 3.7, 1.7 (cycles through `Option`), 11 (E0262; E0205/E0208 spelling; E0237).
**Read:** `docs/language/04-types.md`, `05-declarations.md` (5.6), `06-expressions.md` (6.6),
`10-java-integration.md` (10.7); `docs/design/03-03-binder-and-checker.md`.

**Classes.**

- `PredeclaredNames`: `Option`, `Result`, `Some`, `None`, `Ok` and `Err` become available (no more E0237).
- `TypeResolver`: `Option<T>` and `Result<T, E>` with E0277 for a wrong count (`'Option' takes one type argument,
  found 2`; `'Result' takes two type arguments, found 1`; `'Option' takes one type argument, found 0` for a bare
  `Option`); `()` is allowed as a type argument (`BuiltinType.UNIT`), E0280 elsewhere.
- `BuiltinType.UNIT.displayName()` becomes `()`: E0205, E0208 and every message naming it change (13.3).
- `Type` gains `NeverType` (a singleton record, displayed `never`): `Assignability` makes it assignable to every type;
  `ExpressionCompletion` gives a block, `if` or `match` whose end is unreachable the type `never`; an `if` value's type
  ignores `never` branches (6.6's rules otherwise).
- Expected types: `ExpressionBinder.bind(Expression, @Nullable Type expected)` (the existing entry point keeps its
  signature and passes `null`). Expected types are passed in each position of 3.4: `let`/`var` with a written type,
  arguments of script calls, construction initialisers, `return`, assignment, Java and host-function arguments when
  every overload of that name and arity has the same script type at that position (`JavaCallArguments`), the other
  operand of `==`/`!=` when its own type needs no expected type, branches and trailing expressions, and the arguments
  of `Some`, `Ok`, `Err`. An `if` used as a value without an expected type takes the type of its first branch whose
  type needs none as the expected type of the others.
- Constructors: `Some(v)` without an expected type is `Option<type of v>`; `None`, `Ok(...)`, `Err(...)` without one
  are E0262 (`the type of 'None' cannot be inferred here; store it in a typed variable first`, with `Ok` and `Err`
  named likewise). `Ok()`, `Err()`, `Some()` are the `()` values; `Ok()` where `Result<i32, string>` is expected is
  E0210 (`expected a value of type 'i32', found '()'`). `Some(log("x"))` stays E0213. They bind as
  `VariantConstruction`s of `OptionType` and `ResultType` (tags from 7.1: `Some` 0, `None` 1, `Ok` 0, `Err` 1);
  their one field is the synthetic positional `FieldSymbol("0", T)` given by a new helper
  `BuiltinVariants.fieldsOf(Type, int tag)`, which the layout and pattern code use too. Operands of operators get no
  expected type, so `1 + None` is E0262.
- `==` on `()` is always `true`; `Option` and `Result` have `==` when their arguments do.
- `IfConditionBinder`: `if let` over an expression of `ResultType` that is not a mapped call, or over an `OptionType`,
  is E0246 on the pattern until step 10.
- E0257: `Option` and `Result` arguments are followed (`'next' (Option<Node>)`).
- `NoAllocationTest`: `Option` and `Result` construction, passing and returning.

**Diagnostics:** E0262; E0205, E0208 (spelling), E0237 (fewer names) changed.

**Tests.**

- `CheckerTest`: the `'unit'` message becomes `'()'` (13.3); expected types in each position; `never`.
- `AssignabilityTest`: `never`; invariance of `Option` and `Result`.
- Scripts `options/`: `someInferred`, `noneWithType`, `noneWithoutType` (E0262), `someOfSubclassExpected` (`let o:
  Option<Entity> = Some(hero);`), `branchesNotWidened` (E0210 for `if c { Some(hero) } else { Some(rock) }`),
  `branchesWithExpectedType`, `optionArgument`, `optionReturn`, `optionInStruct`, `optionCycle` (E0257,
  `Option<Node>`), `optionEquality` (`target == None`), `optionTypeArgumentCount` (E0277), `optionNotPrintable`
  (E0205). `results/`: `okErrWithType`, `okWithoutType` (E0262), `resultArgument`, `resultReturn` (`fn buy(...) ->
  Result<(), string>`), `resultEquality`, `resultTypeArgumentCount` (E0277), `nestedExpected` (`let r:
  Result<Option<i32>, string> = Ok(None);`), `noneAsArgument` (a script function taking `Option<i32>` given `None`),
  `noneAsOperand` (`1 + None`: E0262), `ifLetOnScriptResult` (E0246; step 10 deletes it, step 13 adds runnable `if
  let` scripts). Java parameters take `Option` only for nullable records, so the Java-argument rule is tested in step
  22. `unit/`:
  `okUnit`, `errUnit`, `someUnitInferred` (`Option<()>`), `okUnitWithoutType` (E0262), `okUnitAgainstI32` (E0210),
  `unitEquality` (`print(r == Ok());`), `voidCallAsArgument` (E0213), `unitTypeOfLet` (E0280), `unitSpelling`
  (`Result<(), RuleException>` in a message). `never/`: `ifBranchNever` (`let x = if c { 1 } else { return 0; };` in a
  function), `neverBlock`, `placeholderStillWarned` (W0002, 3.5). `syntax/greaterSplit*`: `>>`, `>=`, `>>=`, `>>>`,
  `>>>=` after type arguments, each one file that runs.
- Changed (13.3): `calls/callingAUnitValue`, `print/printUnitValue`, `names/laterVariant` (`print(None)` is E0262),
  `names/laterVariantCall` (`print(Some(1))` is E0205: `cannot print a value of type 'Option<i32>'`),
  `java/results/okErrAreNotExpressions` (`let made = Ok(1);` and `let failed = Err("no");` are E0262; header comment;
  its run part comes in step 13), `syntax/laterOperatorNotYetSupported` (comment only), step 2's
  `syntax/greaterSplitInType` (now runs).

**Documents.** `docs/DIAGNOSTICS.md`: E0262; E0205/E0208 examples with `()`; E0237's list of names. Suite README:
`options/`, `results/`, `unit/`, `never/`.

### Step 9 — Pattern syntax, `match`, and non-structural patterns (front end, about 1,500 lines)

**Goal.** Parse the whole pattern grammar and `match`, and bind `match` with every pattern that does not take a value
apart: `_`, names, literals, numeric constants, ranges, `null`, type patterns, Java enum constants and alternatives,
with guards and arm typing. Structural patterns (struct, variant, `Some`/`None`/`Ok`/`Err` in a `match`) are E0246
until step 10. Exhaustiveness is step 11 and compilation step 13, so this step's tests are diagnostics and checker
tests, and its W0005 files carry the auxiliary error of the conventions.

**Design:** 4.1, 4.2 (rows without structure; rules "Names and variants" for bindings, "Qualified paths" for Java
enums, "Literals and ranges", "Type patterns", "Alternatives", "Bindings", "Errors"), 4.3, 4.4 (typing; exhaustiveness
is step 11), 4.7 (as a typing matter), 7.7 (provable disjointness, for E0275). **Read:**
`docs/language/08-pattern-matching.md` (to be rewritten in step 29: design.md wins), `16-grammar-summary.md`,
`docs/design/03-01-pipeline-lexer-and-parser.md`, `03-03-binder-and-checker.md`.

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
  - `PatternParser` parses 4.1's grammar. `path {` always starts a struct pattern (also in `if let`). A string literal
    with `${...}` is E0111 on it; a token that cannot start a pattern is E0111 (`expected a pattern, found '+'`, with
    the token as M1 messages show tokens).
  - `MatchExpression(Expression scrutinee, List<MatchArm> arms, SourceSpan span)`, `MatchArm(Pattern pattern,
    @Nullable Expression guard, Expression body, SourceSpan span)`; `MatchStatement(MatchExpression match)` when
    `match` starts a statement (no `;`, as `if`). The scrutinee is parsed with `parseCondition` (head restriction); a
    guard is an ordinary expression ending at `=>`; a body starting with `{` is a block ending the arm, with an
    optional `,`; other bodies need `,` except after the last arm. `match` may start a head expression.
- `internal.semantics`:
  - `BoundPattern` (new, sealed): `Wildcard(boolean nonNull)`, `Binding(LocalVariable local, boolean nonNull)`,
    `IntLiteral`, `FloatLiteral`, `BoolLiteral`, `StringLiteral`, `IntRange(int low, int high)` (inclusive bounds,
    normalised), `FloatRange(float low, float high, boolean inclusive)`, `StringRange(String low, String high, boolean
    inclusive)`, `Null`, `TypeTest(DeclaredClass type, @Nullable LocalVariable binding)`, `NonNullString(@Nullable
    LocalVariable binding)` (`string s` and `string _` on a `string?`), `EnumConstant(DeclaredClass enumClass,
    String constant)`, `Alternatives(List<BoundPattern>)`, and `Invalid` (a pattern with an error: its arm is left
    out of the analysis). Step 10 adds `Struct` and `Variant`.
  - `PatternBinder` (new): binds a `Pattern` against an expected type, in a scope collecting the bindings. 4.3: at the
    top of a pattern (whole pattern or a top-level alternative) on a `T?`, `_` and names are `nonNull` and a name binds
    `T`; elsewhere they match everything and bind the position's type. Mismatches are E0210 with M3's wording (the
    pattern's type first). E0272 for an empty range (`5..5`, `5..=4`, a NaN bound, `"b".."a"` and `"a".."a"`). E0229
    for a type pattern naming no declared class; E0275 when the pattern's class and the expected class are provably
    disjoint (`TypeRelations.provablyDisjoint`, new, 7.7's definition); `string s` only on `string?` (E0210
    otherwise). Qualified paths name a constant of the expected Java enum (E0210 for another type, E0230 for an
    unknown constant); constants hidden by M3 narrowing are E0230. E0270 when alternatives bind different names or
    types, on the first alternative that differs from the first one, `%s` naming the first difference: `'x' is not
    bound in every alternative` or `'x' has type 'i32' in one alternative and 'string' in another`; E0271 for a name
    bound twice. W0005 for a binding named like a module or global constant (`it does not compare with the
    constant 'limit'`), a
    constant of the expected Java enum (`... the constant 'Direction.NORTH'`) or a type in scope (`to test the type,
    write 'Hero _'`). Structural patterns, and `Some`, `None`, `Ok`, `Err` in a `match`, are E0246 in this step.
  - `MatchBinder` (new): binds `match` as `BoundExpression.MatchValue(BoundExpression scrutinee, List<BoundArm> arms,
    Type type, SourceSpan span)` (group `ControlValue`) or `BoundStatement.MatchStatement(BoundExpression scrutinee,
    List<BoundArm> arms, SourceSpan span)`, with `BoundArm(BoundPattern pattern, @Nullable BoundExpression guard,
    BoundBlock body, List<LocalVariable> bindings, SourceSpan span)`. Bindings are `LET` locals, in scope in the guard
    and the body (W0001 when shadowing a parameter). A guard must be `bool` (E0210). The value's type follows 6.6 with
    `never` arms ignored; E0211's template becomes `'%s' %s have different types: '%s' and '%s'` (`'if' branches`,
    `'match' arms`). Arms of a statement may have any type.
  - `IfConditionBinder` keeps M3's forms; any other pattern stays E0246.
  - Walkers and switches gain the new nodes; `Lowerer` throws `IllegalStateException("not lowered")` for them.

**Diagnostics:** E0111, E0270, E0271, E0272, E0275, W0005; E0211 changed.

**Tests.**

- `ParserTest`: every pattern form, arm separators, block bodies (`x => { a } + 1` is not one expression), guards,
  `match` in a head expression, `match` as a statement.
- `CheckerTest`: bound patterns per row of 4.2, the top-of-pattern rule, bindings' scopes and types.
- Scripts `patterns/`: `expectedPattern` (E0111 on `+`), `interpolationInPattern` (E0111), the E0272 files
  `emptyRangeExclusive` (`5..5`), `emptyRangeInclusive` (`5..=4`), `nanRangeBound` and `emptyStringRange`,
  `literalOfWrongType` (E0210), `typePatternUnknown` (E0229), `typePatternNeverMatches` (E0275: `Villain` against
  `Entity`), `alternativesBindDifferently` (E0270), `alternativesBindDifferentTypes` (E0270), `nameBoundTwice` (E0271),
  `bindingLooksLikeConstant` (W0005), `bindingLooksLikeEnumConstant` (W0005), `bindingLooksLikeType` (W0005),
  `structuralPatternNotYet` (E0246), `guardNotBool` (E0210), `oneDiagnosticPerPattern` (a pattern with two errors
  reports the first only). `match/`: `armTypesDiffer` (E0211 with `'match' arms`), `unknownEnumConstant` (E0230).
- Changed (13.3): `lexical/keywordReserved` (`match speed;` is E0102 `expected '{'`), `java/iflet/ifLetSyntaxErrors`
  (E0102 at 4:10 and E0111 at 6:7, as 13.3 states), `java/iflet/unsupportedPatterns` (only `if let 5 {` changes: E0102
  `expected '='`; the other lines keep E0246 until step 10). The E0211 files `control/ifBranchesDiffer`,
  `java/nullability/ifValueOfStringAndNull` and `java/types/siblingClassesIfValue` keep their messages, now produced
  by the new template.

**Documents.** `docs/DIAGNOSTICS.md`: E0111, E0270, E0271, E0272, E0275, W0005; E0211's message. Suite README:
`patterns/`, `match/`.

### Step 10 — Structural patterns and the general `if let` (front end, about 1,200 lines)

**Goal.** Bind struct, variant and `Option`/`Result` patterns, and `if let` with any pattern. E0246 survives only for
mapped Java calls as scrutinees with a pattern M3 does not support, and for a `match` over a mapped call, until step
16 compiles them.

**Design:** 4.2 (structural rows; "Names and variants", "Fields"), 3.7 (patterns of `()`), 4.5 (binding; refutability
is step 11). **Read:** as step 9.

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
  - Struct and named-variant patterns: each field once (E0261), all fields or `..` (E0274 names the first missing one
    in declaration order), `x` alone is `x: x`, E0230 for an unknown field. Positional variants: one sub-pattern per
    field (E0273). A struct pattern on a sum type, or a positional pattern on a struct, is E0278 with the right form.
  - `()` positions: `Ok()` and `Ok(_)` match; a name is E0256 with the new template (`'Ok' holds no value here, so it
    cannot bind 'x'; write 'Ok(_)' or 'Ok()'`), for every variant whose field is `()`.
- `IfConditionBinder`: any pattern; the bound condition is `BoundCondition.PatternMatch(BoundExpression scrutinee,
  BoundPattern pattern, List<LocalVariable> bindings, SourceSpan span)`, except M3's four forms, which keep
  `NonNullMatch` and `ResultMatch` (they compile today) until step 16. A `match` whose scrutinee is a mapped Java call,
  and an `if let` over one with a pattern other than M3's forms, stay E0246.

**Diagnostics:** E0273, E0274; E0278 (pattern forms); E0256 changed; E0246 narrowed.

**Tests.**

- `CheckerTest`: bound structural patterns, wildcards for unmentioned fields, variant names resolved by expected type.
- Scripts `patterns/`: `fieldPatternGivenTwice` (E0261), `fieldPatternMissing` (E0274), `positionalFieldCount`
  (E0273), `variantWrittenBare` (E0278), `structPatternOnEnum` (E0278), `someOnNonOption` (E0210), `unknownVariant`
  (E0230), `unitPositionBound` (E0256 for `Some(x)` on `Option<()>`). `results/matchOnMappedCall` (E0246 until step
  16). `results/ifLetOnScriptResult` (step 8) is deleted; step 13 adds runnable files.
- Changed (13.3): `java/iflet/unsupportedPatterns` (rewritten as 13.3 says, header comment included: `"a"` and `null`
  are valid cases, the E0210 lines, `Point { .. }` E0229, `a | b` E0270 alone; it reports diagnostics only, so the valid
  cases need no back end), `java/results/okOfVoid` (E0256's new message).

**Documents.** `docs/DIAGNOSTICS.md`: E0273, E0274, E0278's pattern form, E0256's message, E0246's narrowed meaning.

### Step 11 — Usefulness: exhaustiveness, reachability and budgets (about 1,500 lines)

**Goal.** Run Maranget's usefulness algorithm on every `match` and `if let` (design 4.6): E0269 with a witness, W0004
for unreachable patterns, E0247's general refutability rule, and the per-match and per-module budgets (E0276).

**Design:** 4.4 (exhaustiveness), 4.5 (refutability), 4.6 completely, 8.4 (struct records in sealed hierarchies, as a
model case until step 21). **Read:** `docs/design/03-03-binder-and-checker.md`, `04-data-layout.md` (4.4); Maranget,
"Warnings for pattern matching" (2007), sections on usefulness and witnesses.

**Classes.** New package `internal.patterns` (`@NullMarked`):

- `PatternBudget`: `PER_MATCH = 1_000_000`, `PER_MODULE = 10_000_000`; `charge(long)`; one instance per module, with
  a per-match sub-budget opened by `startMatch()`. Exhausting a match's budget throws a private exception caught by
  `PatternAnalysis`; past the module's budget, every later match is skipped.
- `Constructor` (sealed): `Single()` (structs, `()`), `Tag(int tag)`, `BoolValue(boolean)`, `Interval(int low, int
  high)`, `Null()`, `NonNull()`, `EnumConstant(String name)`, `Cell(DeclaredClass cls)`, `FloatValue(float)`,
  `FloatInterval(...)`, `StringValue(String)`, `StringInterval(...)`.
- `ClassCells`: builds `K` and the cells of a class column (4.6 steps 1–3, sealed closure through
  `DeclaredClass` permitted subclasses that are declared; a struct record or an undeclared class stops the closure),
  and classifies a type pattern against a cell as covers, disjoint or may-match.
- `IntervalSplit`: the disjoint intervals of an `i32` column split at every literal and range bound.
- `PatternMatrix` (rows of pattern vectors) with specialisation, default matrices and lazy expansion of alternatives
  (an alternative is split into rows only when it reaches the head column), every built matrix charging rows ×
  columns to the budget.
- `Usefulness`: `isUseful(matrix, row)` and the witness search; 4.6's treatment of `_` and names at the top of a `T?`
  column as *non-null*. Refinement 7: an alternative that binds no name and either has an irrefutable branch or lists
  a complete constructor set of its type with irrefutable sub-patterns is treated as `_`, for usefulness only.
- `Witness`: prints a witness as a pattern: the variant with the relevant fields and `..` (`Outcome.Hit { critical:
  false, .. }`), `Outcome.Heal(_)`, `None`, `null`, `Direction.WEST`, the smallest uncovered `i32`, `Villain _` (a
  non-abstract sealed class as itself, a sealed type whose permitted struct record is uncovered as the sealed type),
  `_` for `f32` and `string`.
- `PatternAnalysis`: run by the `Checker` after binding, over the module's matches and `if let`s in source order:
  W0004 on each unreachable arm or top-level alternative (against the unguarded rows before it); E0269 on the `match`
  keyword with the witness when the true wildcard is useful (a `match` with no arms included); E0247 on an `if let`
  whose pattern cannot fail, that is, when the true wildcard is not useful after the pattern's row (`'if let' needs a
  pattern that can fail; this one matches every value of type 'Hero'`). Arms with `Invalid` patterns are left
  out; a `match` with one is not checked for exhaustiveness. E0276 on the scrutinee
  for a match past its budget (`this pattern match is too complex to check; split it`), its charge kept in the
  module's total; once for the module (`the pattern matches of this module are too complex to check in total; split
  them`) at the match that exceeds it, later ones neither checked nor compiled. A match that was not checked carries
  a flag in its bound node so that step 12 builds no tree for it.
- Test fixtures (`be.imgn.script.testsuite.fixtures`), each declared by the standard engine unless stated: `Shape`
  (sealed interface permitting `Circle`, `Square`, `Triangle`), `Circle`, `Square` (final classes with a `size()`),
  `Triangle` (final, **not** declared by default: `FixtureClasses` gains a list `ON_REQUEST`, included in `byName()`,
  that the `// setup: class Triangle` directive declares), `Token` (a non-abstract sealed class permitting `Coin`),
  `Coin` (final), `Marker` (a sealed interface permitting the final class `Flag` and the record `Pin(int x, int y)`,
  which step 21 declares as a struct), `Flag`. Each has a README row.

**Diagnostics:** E0269, E0276, W0004; E0247 changed.

**Tests.**

- `internal.patterns.UsefulnessTest` (new): matrices per type of 4.6 (intervals, class specialisation, sealed
  hierarchies abstract and not, open classes and interfaces, the worked example with `Entity`, `Hero` and `Named`
  modelled by test classes, a struct record in a sealed hierarchy), nullable at the top and inside, witnesses,
  missed-but-never-false warnings for `f32`, `string` and classes, a 100-field struct of `true | false` within budget,
  adversarial matrices past the match budget, and a module of many matches past the module budget.
- Scripts `match/` (diagnostics only; W0004 files carry the auxiliary error): `missingVariant` (E0269 with a named
  variant witness), `missingNestedField` (`Outcome.Hit { critical: false, .. }`), `missingInteger` (the smallest
  uncovered value), `missingBool`, `missingNull` (a `Hero?` scrutinee without a `null` arm), `missingEnumConstant`,
  `missingClassCell` (`Entity _`), `sealedRootCell` (`Token _`), `undeclaredPermitted` (the standard engine does not
  declare `Triangle`, so `Circle c, Square s` misses `Shape _`), `allPermittedDeclared` (`// setup: class Triangle`:
  three arms are exhaustive; carries the auxiliary error until step 13), `missingFloat` and `missingString` (`_`),
  `noArms` (E0269), `unreachableArm` (W0004), `unreachableAlternative` (W0004), `guardedRowNotCovering` (E0269
  despite a guarded catch-all),
  `matchTooComplex` (E0276: nested alternatives over many `bool` fields of a struct, past 1,000,000 units),
  `moduleTooComplex` (E0276 twice: matches that each fit but together pass 10,000,000, then the module message).
  `iflet/`: `irrefutableIfLet` (E0247 on a struct pattern of `..`), `ifLetTooComplex` (E0276).
- Changed (13.3): `java/results/bindingPatternOnResult` (E0210 becomes E0247 with `'Result<string,
  GameException>'`; header comment), `java/iflet/notNullable` (E0247's new message on each line, `if let nothing =
  null` included).

**Documents.** `docs/DIAGNOSTICS.md`: E0269, E0276, W0004, E0247's message. Suite README: the new fixtures and the
`ON_REQUEST` rule of `// setup: class`.

### Step 12 — Decision trees (about 1,200 lines)

**Goal.** Build each checked `match` and `if let`'s decision tree in the checker (refinement 5), charging the same
budget, and store it in the bound node. Nothing is emitted yet; `DecisionTreeTest` checks the trees.

**Design:** 7.7 (trees, tests per type, binary type tests, complete sets without default, guards as leaves), 4.6
(budget). **Read:** `docs/design/04-data-layout.md` (4.4); Maranget, "Compiling pattern matching to good decision
trees" (2008).

**Classes** (`internal.patterns`):

- `Occurrence(List<Integer> path)`: a position in the scrutinee (field indices from the scrutinee down), resolved to
  scalar indices of the scrutinee's layout by `Occurrences.scalars(Type, Occurrence)`; a class-tested occurrence also
  carries the tested class for the binding's `checkcast`.
- `DecisionTree` (sealed): `TagSwitch(Occurrence, List<Case> cases)` (one case per tag that has rows; the last case
  is the default), `IntSwitch(Occurrence, SortedMap<Integer, DecisionTree> cases, @Nullable DecisionTree
  otherwise)`, `IntRangeTest(Occurrence, int low, int high, DecisionTree inside, DecisionTree outside)`,
  `BoolTest(Occurrence, DecisionTree whenTrue, DecisionTree whenFalse)`, `FloatTest(Occurrence, FloatCheck check,
  DecisionTree yes, DecisionTree no)` (`FloatCheck`: `Equals(float)`, `Identical(float)` for `0.0` and `-0.0`,
  `IsNaN`, `InRange(low, high, inclusive)`), `StringSwitch(Occurrence, SequencedMap<String, DecisionTree> cases,
  DecisionTree otherwise)`, `StringRangeTest(...)`, `NullTest(Occurrence, DecisionTree whenNull, DecisionTree
  otherwise)`, `TypeTest(Occurrence, DeclaredClass type, DecisionTree yes, DecisionTree no)`, `EnumTest(Occurrence,
  DeclaredClass enumClass, String constant, DecisionTree yes, DecisionTree no)`, `Leaf(int arm, List<BindingSource>
  bindings)`, `GuardLeaf(int arm, List<BindingSource> bindings, DecisionTree otherwise)` and `Fail()` (only in an
  `if let`: the `else` path). `BindingSource(LocalVariable local, Occurrence occurrence, @Nullable DeclaredClass
  cast)`.
- `DecisionTreeBuilder`: Maranget 2008, choosing at each step the leftmost column whose first row has a constructor;
  type tests as binary nodes with 7.7's row rules; on a class column, once the earlier tests leave one uncovered cell,
  it is taken without a test; a complete set gets no default. Each node's matrix charges rows × columns to the
  match's budget (so duplicated tests count); past it, E0276 as in step 11.
- `MatchValue`, `MatchStatement` and `BoundCondition.PatternMatch` gain `@Nullable DecisionTree tree` (null when the
  match has an error, was not checked, or exceeded a budget: such a match is never compiled, since its module has
  errors).

**Tests.** `internal.patterns.DecisionTreeTest` (new): the 7.7 `Outcome` example's tree; `IntSwitch` versus
`IntRangeTest`; a type column with the worked example; a sealed interface without default; a guard leaf continuing
with the remaining rows; an `if let` with `Fail`; alternatives as rows to one arm; a tree past the budget (E0276).

**Documents.** Javadoc only (no new diagnostic).

### Step 13 — Match compilation (about 1,500 lines)

**Goal.** Compile `match` and `if let` from their decision trees, for every test except `f32` and `string` ones (step
14). All pattern and match scripts without `f32` or `string` patterns now run, and the auxiliary errors of steps 9 and
11 are removed from those files.

**Design:** 7.7, 4.4 (semantics: scrutinee once, arms in order, guards), 7.5 (match scrutinee and guard as
evaluation points: the scrutinee is stored before the tree), 10.4. **Read:** `docs/design/03-04-lowering.md`,
`03-05-emitter.md`, `04-data-layout.md` (4.4).

**Classes.**

- `internal.lowering.MatchLowering` (new): a `MatchValue`, `MatchStatement` or `PatternMatch` becomes the lowered-only
  node `LoweredMatch(List<LocalVariable> scrutinee, DecisionTree tree, List<BoundBlock> arms, List<@Nullable
  BoundExpression> guards, @Nullable BoundBlock otherwise, Type type, SourceSpan span)` (an expression in the
  `Lowered` group when it has a value, else a statement); the scrutinee's scalars are stored into hidden locals
  first, unless the scrutinee is a `let` local, a parameter or `self`, whose scalar locals are used directly. An
  `if let`'s `then` block is arm 0 and its `else` block `otherwise`.
- `internal.codegen.MatchEmitter` (new): emits a tree: `TagSwitch` as a `tableswitch` over the tags present, the last
  case as the default; `IntSwitch` as a `tableswitch` when javac's cost rule prefers it (`tableCost = 4 + (high - low
  + 1) + 3 * 3` against `lookupCost = 3 + 2 * n + 3 * n`, table when `tableCost <= lookupCost`), else a
  `lookupswitch`; `IntRangeTest` as comparisons at the bounds (the builder already orders them as a binary search);
  `BoolTest` as `ifeq`; `NullTest` as `ifnull`; `TypeTest` as `instanceof` + `ifeq`, the binding stored after a
  `checkcast`; `EnumTest` as `getstatic` + `if_acmpne`. Each leaf stores its bindings (the same locals on every path)
  and jumps to its arm's label; arm bodies are emitted once each, then jump to the end label; a `GuardLeaf` evaluates
  the guard and on `false` continues with `otherwise`. Float and string nodes throw `IllegalStateException("not
  supported until step 14")`; no test of this step has such a pattern, and step 14 replaces the throw.
- `ModuleSizeCheck`: counts tree nodes (a switch weighs 8 bytes plus 8 per case, a test 8 bytes, a leaf 4 plus 4 per
  binding).
- `internal.runtime.RuntimeWarmUp`: the module text gains a sum type `match` (`tableswitch`), an `i32` `match` with a
  `lookupswitch` and ranges, a type-pattern `match` and a Java enum `match`, an `if let` with a
  struct pattern; `ClassInitialisationProbe` runs each deep in its recursion. For the Java patterns, `WarmUpTarget`
  gains nested types that the warm-up engine declares as it declares `WarmUpTarget`: a sealed interface `Shape`
  permitting the final classes `Round` and `Flat`, a static `shape(int)` returning one or the other, and an enum
  `Mode { ON, OFF }` with a static `mode(int)`. The type match tests `Round r` then `Flat f` (an `instanceof`, then the
  last cell taken without a test).

**Tests.**

- `internal.codegen.MatchBytecodeTest` (new): `tableswitch` on tags; `lookupswitch` for sparse literals and
  `tableswitch` for dense ones; no `invokedynamic`; a complete `match` has no default path (no `athrow`, no
  unreachable code); arm bodies emitted once.
- `NoAllocationTest`: `match` code.
- `ScriptStacksTest`: a trap in an arm reports the arm's line.
- Scripts: every file of steps 9–11 that is valid without `f32`/`string` patterns loses its auxiliary error and its
  expectations become run expectations. New runnable files: `match/`: `matchValue`, `matchStatement`,
  `armOrder` (the first matching arm runs), `guardsInOrder` (side effects print in arm order, only for matched
  patterns), `guardFallsThrough`, `blockArmBody`, `armSeparators`, `matchInHeadExpression`, `neverArm` (`Err(_) => {
  return 0; }`, 3.5), `scrutineeOnce` (a scrutinee with a side effect runs once), `varScrutineeChangedInGuard`,
  `tokenWithRoot`, `nestedSumTypes`. `patterns/`: one file per row of 4.2 except `f32`, `string`: `wildcard`,
  `binding`, `bindingShadowsParameter` (W0001), `intLiteral`, `negativeLiteral`, `minI32Literal`,
  `numericConstantPattern` (`i32.max`), `intRange`, `intRangeInclusive`, `boolLiteral`, `nullPattern`,
  `typePattern`, `typePatternBinding`, `enumConstantPattern`, `structPattern`, `structPatternRest`,
  `fieldShorthand`, `qualifiedVariant`, `bareVariant`, `positionalVariant`, `someNone`, `okErr`, `okUnit` (`Ok()`),
  `alternatives`, `nestedAlternativesLazy` (a struct of `true | false` fields), `nullAtTop` (a name on `Hero?`
  matches only non-null), `nullInside` (`Some(h)` on `Option<Hero?>` binds `null`), `typeTestInside` (`Some(Hero
  h)`), `bindingCopiesStruct`. `iflet/`: `ifLetStruct`, `ifLetVariant`, `ifLetLiteral`, `ifLetElse`,
  `ifLetBindingsScope`, `ifLetOnScriptResult` (stored `Result` matched). `java/patterns/`: `typePatterns`,
  `workedExample` (4.6's example on `Entity`, `Hero`, `Named`), `sealedInterface`, `sealedWithUndeclared`,
  `nonAbstractSealedRoot`, `enumWithHiddenConstant`, `nullArm`. `java/results/okErrAreNotExpressions`: the run part of
  13.3 (a typed `Ok` stored and matched).

**Documents.** Suite README: `iflet/`, `java/patterns/`.

### Step 14 — `f32` and `string` patterns (about 900 lines)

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
- `MatchEmitter`: `Equals` as `fcmpl` + `ifne`; `Identical` (`0.0`, `-0.0`) as a `Floats.identical` call; `IsNaN` as
  `fload x; fload x; fcmpl; ifne` (true when NaN); `InRange` with `fcmpg` for lower bounds and `fcmpl` for upper
  bounds so that NaN fails both; `StringSwitch` with up to two cases as a `String.equals` chain, more as `hashCode` +
  `lookupswitch` then `String.equals` per bucket in case order; `StringRangeTest` with `compareTo` at each bound. A
  `string?` scrutinee is null-tested first by the tree (the builder already places the `NullTest`).

**Tests.**

- `MatchBytecodeTest`: the hash switch (`hashCode`, `lookupswitch`, `equals` per bucket) for three literals and an
  `equals` chain for two; `Floats.identical` only for zero literals.
- `CompilerRuntimeTest`, `RuntimeWarmUpTest`, `SandboxAuditTest`: the new members.
- Scripts `match/`: `nanMatchesNan`, `zeroDoesNotMatchNegativeZero`, `negativeZeroLiteral`, `floatRangeExcludesNan`,
  `floatRangeContainsNegativeZero`, `infinityPattern`, `nanFieldInStructPattern` (`vec2`-like struct with `f32.nan`
  field matches while `p == p` is false, 4.7), `stringLiterals` (three literals), `stringLiteralsTwo`, `stringRange`,
  `nullableStringLiteral` (`string?` with `null` and literals), `stringBindingOnNullable` (`string s`), `hashCollision`
  (`"Aa"` and `"BB"`, which share a hash code). Files of steps 9–11 with `f32` or `string` patterns lose their
  auxiliary error.

**Documents.** `docs/design` unchanged until step 30; Suite README unchanged.

### Step 15 — Spilling (about 1,300 lines)

**Goal.** Implement the spilling algorithm of design 7.5, so that every needy node runs on an empty operand stack, and
retire E0249 and the binder's empty-stack rule. M3's `if let` forms over mapped calls are the needy calls of this step
(step 16 adds `match` and every pattern), with loops in value blocks.

**Design:** 7.5 (needy and pure nodes, rule 7, the spilling algorithm and its emitter sites, the examples), 3.3
(E0249 retired). **Read:** `docs/design/03-04-lowering.md`, `03-05-emitter.md` (3.5, the loop caveat).

**Classes.**

- `internal.lowering.Spiller` (new), run by `Lowerer` last, over every function body, module initialiser and
  snippet: `lower(statement) -> List<BoundStatement>` and `spill(expression, top) -> Spilled(List<BoundStatement>
  statements, BoundExpression residual)` as 7.5 specifies, with `spillOperands` over the operands **in emission
  order**, including what the emitter pushes first at its six sites (`JavaEmitter.emitNew`, five-or-more-part
  interpolation in `ExpressionEmitter.emitStringArray`, `PrintEmitter`, random functions, `VariableEmitter`'s module and
  global stores, `JavaEmitter.emitFieldStore`). A receiver that is not pure is spilled like an operand. Needy nodes: a
  `JavaCall` or `JavaNew` with mapped exceptions, the `ResultMatch` condition holding one, and every loop.
  Evaluation points: later `if` conditions (the chain split of 7.5), the right operand of `&&`/`||` (rewritten as an
  `if` when it holds a needy node), branch and arm bodies, guards (the guard block `{ P_g; r_g }` stays at its leaf:
  it replaces the guard in `LoweredMatch.guards`), and loop conditions (a loop whose condition holds a needy node
  becomes `Loop` with `{ P_c; if !r_c { break; } body }`).
- `Purity` (step 4) is reused; hidden `let`s carry the original spans.
- `internal.semantics`: `BindingContext.withStackEmpty`/`stackEmpty` and the E0249 check are removed; E0249's constant
  is removed and moves to "Retired codes".
- `ModuleSizeCheck` weighs the lowered tree after spilling, as today.

**Tests.**

- `internal.lowering.SpillingTest` (new): compiles small modules through the internal compiler, (a) walks each lowered
  tree with a stack-depth walker asserting that every needy node is a `top` position (the whole initialiser of a
  hidden `let`, a statement value, a first condition, a scrutinee or a guard block's value), and (b) runs the module
  through the public API with fixture calls that print, checking order and counts: one case per emitter site, per
  evaluation point (a later `else if` condition, a loop condition with `continue`, a guard, the right operand of `&&`
  and of `||`, a branch value), pure operands left in place (no hidden local for a literal or a `let` read), and the
  design's five examples with `if let` in place of `match`.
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
  Every other E0249 file becomes a run (the agent lists them with `grep -rl E0249`).

**Documents.** `docs/DIAGNOSTICS.md`: E0249 moves to "Retired codes" (retired in milestone 4: spilling places the call
on an empty stack).

### Step 16 — Mapped calls as `Result` values in `match` and `if let` (about 1,100 lines)

**Goal.** Materialise a mapped Java call into a `Result`'s scalars without allocation (design 7.8), compile `match` and
every `if let` pattern over mapped calls with it, replace M3's special nodes and emission, and retire E0246.

**Design:** 7.8, 3.3 ("E0246 is retired"), 4.3 (M3's forms keep their meaning), 10.4. **Read:**
`docs/design/03-05-emitter.md`, `05-06-traps.md`, `docs/language/10-java-integration.md` (10.7).

**Classes.**

- `internal.lowering.ResultMaterialisation` (new): a mapped call in a `top` position whose value is used (here: a
  scrutinee) becomes the lowered-only statement `MaterialisedCall(BoundExpression call, List<LocalVariable> targets,
  SourceSpan span)` storing the `Result`'s scalars into hidden locals.
- `internal.codegen.JavaEmitter.emitMaterialised` (new): 7.8's sequence. Normal path: `checkReturned` on a non-null
  reference result, then stores of the value's slots, `0`/`0.0f`/`null` into the error's slots, tag `0`; handler:
  `ExceptionMapping.matches`, `checkcast` to the error class, store, zeros into the value's slots, tag `1`; else
  `JavaBoundary.trap` and `athrow`. A void method stores only the tag and the error slot. The mapped range covers the
  invoke instruction only.
- `internal.semantics`: `IfConditionBinder` binds M3's four forms as `PatternMatch` (a name on `T?` is a top-level
  non-null binding; `Ok(p)`/`Err(p)` are `Variant` patterns). `BoundCondition.NonNullMatch` and `ResultMatch` are
  removed, with `ControlFlowEmitter.emitResultArm` and `emitNonNullArm`; the spiller's needy node is the mapped call
  itself. E0246's constant is removed.
- Fixture `Quests` gains `lookup(string) -> string?` (`@Nullable`): `quest NAME` for a non-empty name, `null` for
  `nobody`, `RuleException` for `king`, `NotFoundException` for `""`, mapped like `find`. README row updated.
- `RuntimeWarmUp`: the module text matches `target.parse(text)` (an existing mapped call) with `Ok(n)` and `Err(e)`
  arms, run on both paths; `ClassInitialisationProbe` runs both deep.

**Tests.**

- `ResultBytecodeTest`: 7.8's listing for `if let` and `match` (stores on both paths, one join, the mapped range on the
  invoke only, no `new`).
- `BoundConditionTest`: updated for the removed nodes (its `ResultMatch` constructor cases are deleted with the node).
- `NoAllocationTest`: a mapped call matched on its `Ok` path.
- Scripts `java/results/`: `matchOnMappedCall` (step 10's E0246 file, now a run of both outcomes), `bothOutcomes`,
  `matchMappedConstructor` (`match new Quests(0) { ... }`), `voidMappedCall` (`match quests.launch(0) { Ok() => ...,
  Err(e) => ... }`), `okBindsNull` (`if let Ok(x) = quests.lookup("nobody")` binds `null`; `Ok(null)` in a `match`),
  `unmappedExceptionStillTraps`, `ifLetLiteralOnMappedCall` (`if let Ok("quest dragon") = ...`), `matchInGuard`
  (spilling: a `match` over a mapped call in a guard), `matchAsOperand` (7.5's first example).
- M3's `java/iflet` and `java/results` files run unchanged (4.3).

**Documents.** `docs/DIAGNOSTICS.md`: E0246 moves to "Retired codes". Suite README: the `Quests` row.

### Step 17 — `Result` values, the statement rule, E0248 and W0006 (about 1,200 lines)

**Goal.** Make mapped calls ordinary expressions of type `Result` in every position, narrow E0248 to discarding,
extend the statement rule to every discarded value, add W0006 and `let _`.

**Design:** 3.3 (all of it), 4.4 (arm values of statements), 13.3 (the `java/results` files). **Read:**
`docs/language/07-statements.md`, `10-java-integration.md` (10.7).

**Classes.**

- `internal.semantics`:
  - `MappedCalls`/`ExpressionBinder`: a mapped call is a value of type `Result<T, E>` anywhere (stored, passed,
    returned, compared, an operand). `ResultMaterialisation` (step 16) lowers it wherever the spiller leaves it at a
    `top` position, which is every position after spilling, since a mapped call is needy.
  - `StatementRule` (new), applied to an expression statement, the trailing expression of a block used as a
    statement, and the bodies of arms and branches of an `if` or `match` used as a statement: only a call (`new`
    included), a block, an `if` or a `match` is allowed, else E0206 (`expression result is unused`), constructions
    included. A call there whose type is a `Result` is E0248, template `the result of '%s' is discarded; it can fail
    with %s`: for a Java call the mapped exception classes' simple names in mapping order joined by `, ` with ` or `
    before the last (M3's form); for a script function, method or operator the error type in quotes (`'string'`). A
    call whose type only contains a `Result` is not reported.
  - `let _ = expression;` (the parser accepts `_` as the name of a `let`, not of a `var`): binds the expression and
    discards it, any value, no E0206 or E0248; bound as `BoundStatement.Discard(BoundExpression value, SourceSpan
    span)`, lowered as an expression statement whose registers are all read.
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
- Changed (13.3): `java/results/resultNotMatched` (as 13.3 states, with W0006, E0205, E0230, E0202, E0210 lines;
  header comment), `java/results/constructorResultNotMatched` (W0006 and a new discard `new Quests(1);` E0248; header
  comment), `java/results/resultNotMatchedNamesEveryException` (a discard statement with the new message).

**Documents.** `docs/DIAGNOSTICS.md`: W0006; E0206's extended positions; E0248's new message and meaning.

### Step 18 — Operator definitions (about 1,200 lines)

**Goal.** Operators on structs and sum types (design 5): declarations, checks, resolution, derived comparisons and
compound assignment.

**Design:** 5, 7.10. **Read:** `docs/language/05-declarations.md` (5.7), `06-expressions.md`.

**Classes.**

- `internal.syntax`: `OperatorDeclaration(TokenKind operator, SourceSpan operatorSpan, List<FunctionDeclaration
  .Parameter> parameters, @Nullable TypeSyntax returnType, Block body, SourceSpan span)` in struct and enum bodies,
  with the grammar of `docs/language/05-declarations.md` 5.7 (`operator +(self, other: Money) -> Money { ... }`).
- `internal.semantics`:
  - `TypeDeclarationBinder`: E0265 for a wrong count (`operator '+' takes two parameters`; `-` takes `one or two
    parameters`; the same for `*`, `/`, `%`, `<` as for `+`); E0264 when no parameter is `self` or of the declaring
    type (`operator '*' of 'Meters' needs a parameter of type 'Meters'`); E0266 when `<` does not return `bool`; E0214
    for two definitions of one operator with the same parameter types; E0113 for a second `self`. An operator is a
    `FunctionSymbol` with the owner, named `T$operator$name$k` (`add`, `subtract`, `multiply`, `divide`, `remainder`,
    `negate`, `less`; `k` its index among the type's operator definitions).
  - `OperatorResolver` (new): for `a op b` with a struct or sum type operand, the candidates are the definitions of
    `op` in each operand type's body whose parameter types equal the operand types (assignability only for Java class
    parameters); one is called, none is E0202, two is E0267 (`'a * b' is ambiguous: both 'Meters' and 'Ratio' define
    it`, the operator shown with the operands' source text). Unary `-` resolves in its operand's type. `a > b`, `a <=
    b`, `a >= b` derive from `<` (5), with both operands evaluated left to right into hidden locals before the call
    when swapped. `a op= b` is `a = a op b`, E0210 when the result type is not `a`'s.
- `ScriptStacks`: `T$operator$multiply$0` shows as `T.operator *`.
- `RuntimeWarmUp`: the module's struct gains a `+` operator used in the warm-up and deep in the probe.

**Diagnostics:** E0264, E0265, E0266, E0267.

**Tests.**

- `ParserTest`, `CheckerTest` (resolution), `ScriptStacksTest` (an operator frame).
- Scripts `operators/`: `binaryOperator`, `unaryMinus`, `operatorOnEnum`, `scalarOnLeft` (`2.0 * meters` with
  `operator *(factor: f32, self) -> Meters`: `self` may be either parameter of an operator), `derivedComparisons`
  (all four, operands evaluated left to right, printed), `compoundAssignment`,
  `compoundAssignmentWrongType` (E0210), `recursiveOperator`, `operatorTrap` (a division by zero in an operator: the
  frame `Money.operator /`), `wrongParameterCount` (E0265), `unaryWrongCount` (E0265 for `-` with three),
  `noOwnType` (E0264), `lessNotBool` (E0266), `ambiguousOperator` (E0267), `duplicateOperator` (E0214),
  `secondSelf` (E0113), `undefinedOperator` (E0202), `noneAsOperatorOperand` (E0262).

**Documents.** `docs/DIAGNOSTICS.md`: E0264–E0267. Suite README: `operators/`.

### Step 19 — Vectors and quaternions (about 1,500 lines)

**Goal.** The built-in structs `vec2`, `vec3`, `vec4` and `quat` with every operation of design 6, bit-exact,
expanded inline or through `VectorMath`.

**Design:** 6, 7.9, 10.1, 10.2, 10.4. **Read:** `docs/language/14-standard-library.md` (14.3, 14.4),
`docs/design/05-04-compiler-runtime-allowlist.md`, `05-14-determinism.md`.

**Classes.**

- `internal.semantics.BuiltinStructs` (new): the four `StructSymbol`s (`BuiltInOrigin`, `f32` fields `x`, `y`, `z`,
  `w` as applicable), each with `toString` behaviour built in. `PredeclaredNames`: the four names are available types.
  `vec3(x, y, z)` is a construction (a call form only for these four), `vec3 { ... }` too; constants as 1.8.
- `BoundExpression.Compound` gains `VectorOperation(VectorOperator operator, List<BoundExpression> operands, Type
  type, SourceSpan span)`, with `VectorOperator` one constant per row of 6.1 (`ADD`, `SUBTRACT`, `MULTIPLY`, `DIVIDE`,
  `SCALE`, `SCALE_LEFT`, `DIVIDE_SCALAR`, `NEGATE`, `DOT`, `CROSS`, `LENGTH_SQUARED`, `LENGTH`, `NORMALIZED`,
  `DISTANCE`, `LERP`, `FROM_AXIS_ANGLE`, `QUAT_MULTIPLY`, `CONJUGATE`, `ROTATE`, `SLERP`). `%`, `<` and `s / a` stay
  E0202; operators cannot be defined on these types (they have no body).
- `internal.lowering.VectorLowering` (new): every operation except `normalized` and `slerp` expands inline into `f32`
  scalar expressions following 6.2 **literally** (operation order and association as written there), using
  `DeterministicMath.sqrt`, `sin`, `cos` and `acos` calls as `math.*` already do. `normalized` and `slerp` call
  `VectorMath` with the registers first and read the registers after, like a script function.
- The text form (`vec3(1.0, 2.0, 3.0)`, `quat(...)`) lowers to an interpolation with 6.10's `f32` forms, so `print`,
  `string(...)` and interpolation work.
- `internal.runtime.support.VectorMath` (new, public final): `normalized2(ReturnRegisters, float, float)`,
  `normalized3(ReturnRegisters, float, float, float)`, `normalized4(ReturnRegisters, float, float, float, float)` (also
  used for `quat`), `slerp(ReturnRegisters, float qx, ..., float rw, float t)`, each returning the first component and
  writing the others to float registers 0.. in order. Runtime members in `CompilerRuntime`; `RuntimeWarmUp` calls each
  directly on both branches (zero and non-zero length; `d > 0.9995` and not, `d < 0.0` and not).
- `PatternBinder`: `vec2(0.0, y)` as a pattern is E0278 (`'vec2' is a struct; write 'vec2 { ... }'`); struct patterns
  on vectors work as for any struct.
- `RuntimeWarmUp` module text: vector arithmetic, `normalized`, `slerp`; probe deep paths.

**Diagnostics:** E0278 (struct form); E0237 changed (no longer for the vector names).

**Tests.**

- `internal.runtime.VectorMathTest` (new): the bits of every operation of 6.2 on fixed inputs including zero,
  infinite and NaN components, `slerp` on both branches, computed (a) by a test-local reference implementation written
  from 6.2's formulas with `StrictMath`-free `float` arithmetic and `DeterministicMath`, (b) by `VectorMath`, and (c) by
  scripts through the public API, all three equal by `Float.floatToRawIntBits`.
- `NoAllocationTest`: vector code.
- Scripts `vectors/`: one file per row of 6.1 with exact printed text forms (`add`, `subtract`, `componentMultiply`,
  `componentDivide`, `scale`, `scaleLeft`, `divideScalar`, `negate`, `negateQuat`, `dot`, `cross`, `lengthSquared`,
  `length`, `lengthOverflow`, `normalized`, `normalizedZero`, `normalizedQuat`, `distance`, `lerp`, `fromAxisAngle`,
  `quatMultiply`, `conjugate`, `rotate`, `slerp`, `slerpNearlyEqual`, `slerpNegativeDot`), `printVectors`, `fieldPlace`
  (`v.x += 1.0`), `vectorEquality` (IEEE), `vectorConstant`, `vectorPattern` (`vec2 { x: 0.0, .. }`),
  `vectorPositionalPattern` (E0278), `remainderUndefined` (E0202), `lessUndefined` (E0202), `scalarDividedByVector`
  (E0202), `vectorInStruct`.
- Changed (13.3): `names/laterTypeName` (`let v: vec2 = 1;` is E0210).

**Documents.** `docs/DIAGNOSTICS.md`: E0278's struct form, E0237's list. Suite README: `vectors/`.

### Step 20 — `indexOf` and `parse` (about 700 lines)

**Goal.** The two `Option`-returning operations of design 3.6.

**Design:** 3.6, 10.1, 10.2, 10.4. **Read:** `docs/language/06-expressions.md` (6.5, 6.8, 6.10).

**Classes.**

- `internal.runtime.support.Numbers` (new, public final): `parseI32(ReturnRegisters, String)` and
  `parseF32(ReturnRegisters, String)`, returning the tag (`0` for `Some`, `1` for `None`) and writing the value into
  int register 0 or float register 0 (zero for `None`). `parseI32`: an optional `-`, then one or more ASCII digits,
  nothing else, within `i32` range (accumulated negatively to accept `-2147483648`). `parseF32`: the ASCII grammar of
  3.6 validated by hand, the exact texts `NaN`, `Infinity`, `-Infinity`, then `Float.parseFloat` on the validated text
  (correctly rounded to nearest, ties to even).
- `CompilerRuntime`: `NUMBERS_PARSE_I32`, `NUMBERS_PARSE_F32` and `STRING_INDEX_OF`
  (`String.indexOf(Ljava/lang/String;)I`). `RuntimeWarmUp`: direct calls on the success and failure paths of each
  parser, and of `"".indexOf("")`; module text using each; probe deep paths.
- `MemberResolver`/`BuiltinTable`: `s.indexOf(t)` (both `string`) has type `Option<i32>`; `i32.parse(s)` and
  `f32.parse(s)` have types `Option<i32>` and `Option<f32>`. Lowering: `indexOf` stores the index into a hidden local
  `$i` and gives the scalars `tag = if $i < 0 { 1 } else { 0 }` and `value = if $i < 0 { 0 } else { $i }`; `parse`
  is a call returning the first scalar with register reads, like a script function.

**Tests.**

- `internal.runtime.NumbersTest` (new): both grammars (signs, empty, spaces, `+`, leading zeros, exponents, `.5` and
  `5.` rejected or accepted as 3.6's grammar says: digits are required on both sides of `.`), bounds
  (`2147483647`, `-2147483648`, one past each), non-ASCII digits (`"١٢"` rejected), round trips of every text form of
  6.10 for a set of floats including subnormals, `f32.max`, `f32.minPositive`, and halfway cases.
- Scripts `strings/`: `indexOfFound`, `indexOfMissing`, `indexOfEmpty` (`Some(0)`). `conversions/`: `parseI32`,
  `parseI32Invalid`, `parseI32Bounds`, `parseF32`, `parseF32Special` (`NaN`, `Infinity`), `parseF32RoundTrip`
  (`f32.parse(string(x))` for several `x`).
- Changed (13.3): `strings/unknownStringMember` (uses `s.lastIndexOf("b")`, still E0230), `conversions/stringToFloat`
  (comment points to `f32.parse`).

**Documents.** Suite README unchanged.

### Step 21 — Engine struct types: `declareStruct` and `mapRecord` (about 1,400 lines)

**Goal.** Let a host declare Java records as engine struct types and map records to existing structs (design 8.1),
with the build-time checks, the sandbox rules of 8.4, and the test fixtures and directives. Scripts use engine
struct types as structs (construction, fields, patterns); no value crosses the Java boundary until step 22.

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
  type, the first record mapped to it). `EngineDefinitions` holds engine struct types at one-segment paths, visible to
  every module and snippet; a module's type of the same name hides it. Nullability of components follows M3's rules
  (`Nullness`): a nullable `String` is `string?`, a nullable declared class `T?`, a nullable record `Option<S>`.
- `internal.runtime.JavaMemberAudit` and `SandboxAudit`: a struct record is a declared class at the class level (export
  check, binary-name collisions, loader visibility, `StackMapHierarchy`, initialisation at `build()`), but the audit
  accepts only its canonical constructor and its accessors as member references; `MemberResolver` gives scripts no
  member of it (`new Position(...)` and `Position p` patterns are E0229, since the record is not a class type in
  scripts). In `ClassCells` (step 11), a permitted struct record stops the sealed closure, and the witness is the sealed
  type. A local or parameter named like an engine struct type is E0214 (1.1), as for a module type.
- Test fixtures (`testsuite.fixtures`, README rows): `Position(float x, float y, float z)` and `AltPosition(float x,
  float y, float z)` mapped to `vec3` (in that order: `Position` is primary), `Rotation(float x, float y, float z,
  float w)` mapped to `quat`, `Stats(int hp, int mana)`, `Placement(String label, Position at, @Nullable Hero owner,
  @Nullable Position target)`, `Strict(int value)` (its compact constructor throws `IllegalArgumentException` for a
  negative value) and `Pin(int x, int y)` (permitted by `Marker`) declared as structs, all by the standard engine
  (`TestEngines`). `FixtureClasses` lists them in a new `STRUCTS` list (included in `byName()`).
- Test host: `// setup: struct RECORD [as NAME]` and `// setup: record RECORD as STRUCT` give the file an engine of
  its own with the standard declarations plus these (`SetupDirectiveParser`, `ClassDirective`-like handling, documented
  in the README, tested in `TestScriptParserTest`).

**Tests.**

- `be.imgn.script.RecordMappingTest` (new, public API): every check of 8.1 (one test each), the primary record of a
  built-in type and of a declared struct, a record declared twice.
- `SandboxAuditTest`: a class file referencing a struct record's other method (`toString`, a static method) is
  rejected.
- `UsefulnessTest`: the struct-record case runs on the real `Marker` hierarchy.
- Scripts `java/records/`: `engineStructConstruct` (`Stats { hp: 1, mana: 2 }`, fields printed), `engineStructNested`
  (`Placement` with `at` and `target: None`), `engineStructEquality`, `engineStructPattern`, `recordNotAClass` (E0229
  for `new Position(1.0, 2.0, 3.0)`), `recordTypePattern` (E0229), `structUnderOtherName` (`// setup: struct Stats as
  Points`), `moduleTypeHidesEngineStruct`, `mapRecordDirective` (`// setup: record AltPosition as vec3` in a file's
  engine). `java/patterns/structRecordInSealed` (`match m { Flag f => ... }` misses `Marker _`, E0269; with `_` it
  runs).

**Documents.** Suite README: the record fixtures, `STRUCTS`, the two directives.

### Step 22 — Records crossing at Java members (about 1,500 lines)

**Goal.** Pass structs to and from Java methods, constructors and fields of declared classes as records, in generated
code (design 8.2), with nullable records as `Option<S>`, E0263, and M3's traps.

**Design:** 8.2 (except host functions), 1.4 (E0263), 3.4 (Java arguments), 7.11 (record components), 10.3, 10.4.
**Read:** `docs/design/05-05-calls.md`, `05-06-traps.md`, `05-15-declared-java-classes.md`,
`docs/language/10-java-integration.md`.

**Classes.**

- `internal.semantics.JavaTypes`: a record type declared or mapped as a struct is that struct type in a non-null
  position and `Option<S>` in a nullable one, for parameters, results and fields. `OverloadResolver` compares a record
  parameter as its struct type, so two overloads taking two `vec3` records are E0244. At a Java argument or field
  write of an `Option<S>` kind, a plain `S` is accepted (the boundary conversion `S` to `Some(S)`).
- `AssignmentBinder`: a field place whose root is a Java call or Java field read of a struct type is E0263 (`cannot
  assign to a field of 'vec3', a struct read from Java; assign the whole value`); `entity.position = v` stays a Java
  field write.
- `internal.lowering.RecordLowering` (new): **to Java**, a lowered-only `RecordConstruction(StructRecord record,
  List<BoundExpression> components)` over immutable locals, nested records first into hidden locals, `None` as `null`
  and `Some(s)` as a record; **from Java**, the result (or field value) stored into a hidden local after M3's
  `checkReturned` when the position is non-null, then one lowered-only `RecordAccessor(LocalVariable record,
  RecordComponent component)` read per component, recursively, with `checkReturned` after each non-null `String`,
  declared-class and record component; a nullable record becomes `Option`'s tag (`1` and neutral slots for `null`).
- `internal.codegen.JavaEmitter`: emits both as Java calls with M3's unmapped handler (an exception traps with `java
  exception` at the script call's line). For a mapped call returning a record (7.8), the accessor calls come after
  the mapped range, each with its own unmapped handler.
- `ModuleSizeCheck`: 16 bytes per record component and per accessor, one exception-table entry per Java call, and
  the record members in the constant pool.
- Fixtures: `Probe` gains `position() -> Position` (`Position(1, 2, 3)`), `moveTo(Position)` (records the text
  `moved to (x, y, z)` in `received()`), `brokenPosition() -> Position` (returns `null` under a non-null type),
  `maybePosition(boolean) -> @Nullable Position`, `aim(@Nullable Position)`, `placement() -> Placement`,
  `brokenPlacement() -> Placement` (whose non-null `at` is `null`; the fixture method carries
  `@SuppressWarnings("NullAway")`, which test code allows), `place(Placement)`, `stats() -> Stats`, `keep(Strict)`
  (the script's `probe.keep(Strict { value: -1 })` runs the throwing constructor), `locate(Position)` and
  `locate(AltPosition)` (ambiguous), `turn(Rotation) -> Rotation`, and
  `moveToFloats(float, float, float)` (the primitive form, for the benchmark). `Settings` gains the fields `origin`
  (`Position`, initially `(0, 0, 0)`) and `waypoint` (`@Nullable Position`, initially `null`), with `@ScriptField`.
  README rows updated.
- `RuntimeWarmUp`: `WarmUpTarget` gains a nested record `Spot(float x, float y)`, declared as a struct by the warm-up
  engine, and methods `spot() -> Spot`, `move(Spot)` and `maybeSpot(boolean) -> @Nullable Spot`; the module text
  crosses it both ways and reads the nullable one as `Option`; probe deep paths.

**Diagnostics:** E0263.

**Tests.**

- `JavaCallBytecodeTest`: 8.2's listing (construction under handlers, `checkReturned`, accessors in order).
- `RecordMappingTest`: crossings through the public API, nested and nullable records.
- Scripts `java/records/`: `passRecord`, `returnRecord`, `nestedRecordReturned`, `nestedRecordPassed`,
  `nullableRecordResult` (`Some` and `None`), `nullableRecordArgument` (`None`, `Some(v)` and a plain `v`),
  `noneExpectedForJavaArgument` (`probe.aim(None)`: the expected type from the only overload, 3.4),
  `recordFieldRead`, `recordFieldWrite` (`settings.origin = v`), `fieldOfJavaStructAssigned` (E0263),
  `nullRecordTrap` (`java returned null`), `nullNestedRecordTrap` (`java returned null` from `brokenPlacement()`),
  `constructorThrows` (`java exception` from `Strict`), `ambiguousRecordOverload` (E0244), `quatRecord`,
  `mappedCallReturningRecord` (a `Result` of a record).

**Documents.** `docs/DIAGNOSTICS.md`: E0263. `TrapKind` Javadoc of `JAVA_EXCEPTION` and `JAVA_RETURNED_NULL` names
record crossings.

### Step 23 — Records in host functions (about 900 lines)

**Goal.** Host functions whose Java types use records (design 8.2, "Host functions"), on engine-level call sites
shared by every VM.

**Design:** 8.2 (host functions), 7.4 ("Nothing on the Java side" uses registers), 10.4. **Read:**
`docs/design/05-05-calls.md`, `05-09-redefinition.md`, `docs/language/11-scopes-snippets-and-modules.md` (11.1).

**Classes.**

- `internal.runtime.HostFunctions`/`HostTypes`: a parameter or result of a record declared or mapped as a struct is
  that struct type (non-null, M2's rule for host functions). The call-site type is the implementation's Java type with
  its records; generated code builds argument records before the `invokedynamic` and takes the result apart after it
  (step 22's lowering, reused).
- `HostCallAdapter`: its `null` check of results extends to records (`java returned null`).
- `HostCallShapes.ensureLinked`: records are erased to `Object` in the pre-linked shape.
- `internal.vm.Signature.FunctionSignature` records the Java record classes of the parameters and result, so a
  redefinition with another record class is another signature (5.9).
- Test host: `// setup: function` accepts the new fixtures: `spawnPoint() -> Position` (`Position(1, 2, 3)`),
  `offset(Position, f32) -> Position` (each component plus the `f32`), `nullPosition() -> Position` (returns `null`),
  `statsOf(i32) -> Stats` (`Stats(n, n * 2)`); README rows.
- `RuntimeWarmUp`: a host function returning `Spot` and one taking it, called from the module text and deep in the
  probe.

**Tests.**

- `HostFunctionsTest` (public API): an engine-level host function taking and returning a record, called by two VMs.
- `ReturnRegistersTest`: two VMs on two threads calling one engine-level host function that returns a record, many
  times, each getting its own values.
- `GlobalDefinitionsTest` (or the redefinition tests' class): redefining a host function with another record class is
  a different signature.
- Scripts `java/records/`: `hostFunctionReturnsRecord`, `hostFunctionTakesRecord`, `hostFunctionNullRecord` (trap),
  `hostFunctionStats`.

**Documents.** Suite README: the host-function fixture rows.

### Step 24 — Bridges and snippets returning records (about 1,500 lines)

**Goal.** Let the host call exported functions taking and returning structs through generated bridge methods, and get
records back from snippets (design 8.3, "Exported functions" and "Snippets").

**Design:** 8.3 (bridges, primary records, snippets, `ScriptType.of(R)`), 7.10 (`f$host`), 7.11 (bridges), 10.4, 12.
**Read:** `docs/design/02-public-api.md`, `05-05-calls.md`, `05-10-snippets.md`, `05-06-traps.md`.

**Classes.**

- `internal.codegen.BridgeEmitter` (new): for an exported function whose parameter and result types are M3 host types
  or struct types with a primary record, at least one a struct, a public static `f$host` in the module class taking and
  returning the primary records in place of the structs' scalars: it calls every accessor of every record argument
  (recursively, each a Java call with M3's handler, `checkReturned` on non-null reference components), then calls `f`,
  then reads every register of the result into locals, then constructs the result record. `ScriptStacks` shows a
  frame of `f$host` as `f`.
- `internal.compiler.ExportedFunction` gains the bridge's descriptor when there is one; `HostCalls.exportedCalls`
  targets `f$host` for bridged functions. `vm.function` rejects an interface method whose record types are not the
  primary records (`IllegalArgumentException` naming the parameter and the primary record). Exported functions with a
  sum type, `Option`, `Result`, a script-declared struct or a struct without a primary record keep step 4's rejection,
  whose message names the type: `function 'f' cannot be called from the host: its type 'Outcome' has no record`.
- Public API `ScriptType.of(Class)`: accepts a record declared or mapped as a struct (resolved at the engine, like a
  class token); typed snippets accept it; `defineConstant` rejects it (`IllegalArgumentException`).
- `internal.semantics.ExpectedResult` gains `Record(Type struct, Class<? extends Record> record)`; it is part of
  `SnippetKey` and of the snippet slot's method type. `SnippetBinder`: a typed snippet of a record type checks the
  value against the struct type (E0241); an untyped snippet whose value is a struct with a primary record returns that
  record; any other compound value is E0279.
- `SnippetClassEmitter`: `$snippet` of a record result reads the value's registers, then constructs the record.
- Test host: `// snippet: RECORD` (a record fixture's simple name) runs a typed snippet and prints the result as
  `Position(1.0, 2.0, 3.0)`: the simple name, then the components in order, each printed as the script prints a value
  of its type, nested records the same way, `null` as `null` (refinement 10). README and `TestScriptParserTest`.
- `RuntimeWarmUp`: an exported function taking and returning `Spot` called through `vm.function` and `vm.call`, and a
  `Spot`-typed snippet.

**Tests.**

- `RecordMappingTest`: bridges with the primary record; `vm.function` with another mapped record rejected; `vm.call`
  and `vm.function` errors for sum types, `Option`, `Result`, script-declared structs and unmapped structs; typed
  snippets: two records mapped to one struct requested from the same text are two cache entries returning two classes;
  `vm.evaluate` of a struct returns its primary record; a `null` record argument is M3's `NullPointerException` naming
  the argument.
- `ReturnRegistersTest`: a bridge whose record argument's accessor calls back into the VM (a test record whose
  explicit accessor calls an exported function) returns the right value.
- `SnippetsTest`: `ScriptType.of(Position)` snippet.
- `ScriptStacksTest`: a trap inside a bridged function shows `f`, not `f$host`.
- `CompilerLimitsTest`: a bridge's weight.
- Scripts `snippets/`: `recordSnippet` (`// snippet: Position`), `twoRecordsOneText` (two snippet sections, `Position`
  and `AltPosition`, same text), `sumTypeSnippet` (E0279), `scriptStructSnippet` (E0279: a snippet calling an
  exported function returning a script-declared struct; step 5's file, kept), `optionSnippet` (E0279).

**Documents.** `docs/DIAGNOSTICS.md`: E0279's extended meaning. Suite README: `// snippet: RECORD`.

### Step 25 — Struct global variables (about 1,500 lines)

**Goal.** Global variables of struct types with a record, stored in per-scalar cells and reached by the host through
a per-definition bridge unit (design 8.3, "Global variables of struct types").

**Design:** 8.3 (global variables), 7.6, 1.4 (E0240 on fields), 10.4, 12. **Read:** `docs/design/02-public-api.md`,
`05-02-generated-code-and-vm-state.md`, `05-09-redefinition.md`, `05-10-snippets.md` (unloading),
`05-11-threading-and-snapshots.md`.

**Classes.**

- Public API: `Vm.defineVariable(path, ScriptType.of(R), initial)` and `defineReadOnlyVariable` accept struct records;
  sum types, `Option`, `Result` and structs without a record stay `IllegalArgumentException`. `GlobalVariable.get()`
  returns a new `R`; `set(Object)` requires an `R` (`NullPointerException` for `null`, `IllegalArgumentException` for
  another class); typed accessors throw `IllegalStateException`; `type()` is `ScriptType.of(R)`. Javadoc states each.
- `internal.vm`: `GlobalEntry` gains, for a struct variable, its cells (one per scalar, `Cells.newCell` of each
  scalar's type, named `path$scalarPath`) and two proxies of the internal interfaces `StructGetter { Object get(); }`
  and `StructSetter { void set(Object value); }` (`MethodHandleProxies`, as `HostInterfaces` and `SnippetInterfaces`
  make theirs). `LinkageRequest.GlobalScalar(String path, VariableSignature signature, int scalar)` resolves to one
  cell.
- `internal.runtime.GlobalBridgeCompiler` (new): on the VM's thread, compiles a unit `script.$global` + a counter in
  its own `ScriptClassLoader`, audited by `SandboxAudit`, whose linkage table holds the cells, with `get$host()R`
  (reads every cell into locals, then constructs `R`, nested records first) and `set$host(R)V` (calls every accessor
  recursively with `checkReturned` on non-null reference components, into locals, then writes every cell).
  `defineVariable` sets the initial value through `set$host`; an exception from the record's code propagates unchanged
  and leaves no definition. Redefinition with the same signature (the `ScriptType`, naming the record class, and the
  read-only flag) keeps the definition, its cells, unit and handles, and sets the new value; another signature follows
  5.9's table. Retiring drops the entry's reference to the unit.
- `internal.semantics`: `PlaceRoot.GlobalVariableRoot`; a field of a read-only struct global is E0240 (`cannot assign
  to 'character.position.x' because it is read-only`). Reads and writes lower to the scalar cells.
- Test host: `// setup: variable NAME: RECORD = (v1, v2, ...)` and `// setup: readonly NAME: RECORD = (...)`, nested
  records as parenthesised lists; a fixture host function `resetSpawn()` that sets the global `world.spawn` to
  `Position(0, 0, 0)` through `vm.variable`'s handle while a script runs. README and `TestScriptParserTest`.
- `RuntimeWarmUp`: defines a struct global of `Spot`, calls `get` and `set` once, and the module reads and writes it.

**Diagnostics:** E0240 extended.

**Tests.**

- `be.imgn.script.GlobalStructVariableTest` (new): everything 14 lists for it (definition, `get`/`set`, refused typed
  accessors, wrong class, `null`, a throwing accessor or constructor leaving no cell written, redefinition with the
  same signature keeping handles, cells and unit, with another record retired or refused when a module depends on it,
  unloading of a retired definition's unit, rejection of sum types).
- `WarmUpCoverageTest`: first use of `get` and `set` deep in the probe spins no `LambdaForm`.
- Scripts `java/globals/`: `structGlobalRead`, `structGlobalFieldWrite`, `structGlobalWholeWrite`,
  `readOnlyStructGlobalField` (E0240), `readOnlyStructGlobalRead`, `nestedRecordGlobal` (`Placement`),
  `hostSetsDuringScript` (`resetSpawn()`).

**Documents.** `docs/DIAGNOSTICS.md`: E0240's struct case. Suite README: the variable directives with records.

### Step 26 — Allocation measurement and coverage audit (about 800 lines)

**Goal.** Measure allocation at run time (design 14, `NoAllocationTest`), check the size allowances against real
classes, and audit that design 13.2's directories, 14's Java tests and 10.4's warm-up list are complete.

**Design:** 14 (`NoAllocationTest`, `CompilerLimitsTest`), 13.2, 10.4, 7.11. **Read:** `docs/design/06-testing.md`.

**Classes and tests.**

- `NoAllocationTest` gains the measured part, run in a child JVM started as `WarmUpCoverageTest` starts its own
  (refinement 9): after warming up, 100,000 calls of an exported function doing vector arithmetic, struct returns, sum
  type matches, `Option` returns and a mapped call on its `Ok` path allocate less than 1 KiB in total on the calling
  thread, measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes`; 100,000 calls crossing one
  `Position` allocate 100,000 times the size of one `Position` (measured in the same JVM by allocating 100,000
  `Position`s) within 1 KiB.
- `CompilerLimitsTest`: 7.11's allowances (scalar weighting, register transfers, record components, decision trees,
  bridges) checked against the sizes of real generated classes, as M3 checks its own.
- `WarmUpCoverageTest`: an explicit list of 10.4's paths, each asserted to be in the warm-up module text and in the
  probe; a missing one is added now.
- A pass over 13.2's list: every directory exists with the files it names; any missing file is added (for instance
  `snippets/matchInSnippet`, `snippets/constructionInSnippet` with `vec3`, `snippets/okUnitInSnippet`).

**Documents.** Suite README checked against the tree.

### Step 27 — Example `turrets` (about 600 lines)

**Goal.** The example of design 15 with its transcript test.

**Design:** 15 (example). **Read:** the `guards` and `dialogue` examples in `script-examples`.

**Classes.** `script-examples/src/main/java/be/imgn/script/examples/turrets/`: a host `World` with drones (declared
classes `Drone`, and subclasses `Scout` and `Tank`), a host record `Vector3(float x, float y, float z)` mapped to
`vec3` and `Orientation` mapped to `quat`, the script (a resource, as the other examples keep theirs) keeping each
turret's AI state as `enum Ai { Idle, Tracking { target: Drone, since: f32 }, Cooling(f32) }`, turning with
`quat.slerp` toward a target's position, matching drones by type and state, and parsing a configuration line with
`i32.parse`; a `main` printing the transcript. `TurretsExampleTest` in the module's tests compares the transcript with
a golden file, as the other examples do.

**Documents.** The examples' README (or index) lists `turrets`.

### Step 28 — Benchmarks (about 1,200 lines)

**Goal.** The benchmarks of design 15 with their Java baselines, run under the noise rule, and recorded in
`docs/milestones/04-data-types/benchmarks.md`.

**Design:** 15 (benchmarks, thresholds, noise rule). **Read:** `docs/milestones/03-java-integration/benchmarks.md`,
`script-benchmarks/.../JavaCallBenchmark.java` and `Scripts.java`.

**Classes** (`script-benchmarks/src/main/java/be/imgn/script/benchmarks/`): `VectorBenchmark` (`loop`, `loopFloats`
as the reference, `callSmall`, `callLarge`), `WideStructBenchmark`, `ReturnBenchmark` (`references`),
`ModuleVariableBenchmark`, `MatchBenchmark` (`sum`, `strings`, `types`), `ResultBenchmark` (`ok`, `err`),
`RecordBoundaryBenchmark`, `BridgeBenchmark`, each with the Java baseline of the table in the same class (`Vec3`
records, `Optional`, sealed interfaces of records, `try`/`catch`), and `@CompilerControl(DONT_INLINE)` where the table
asks for a non-inlined baseline.

**Run.** `./mvnw -B -Pfast install`, then each benchmark with `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`. A threshold is
missed only when the lower bound of the script's 99.9% interval divided by the upper bound of the baseline's exceeds
it; when either interval is wider than 5% of its score, the pair is rerun with `-f 5` before judging. "0 B/op" means
`gc.alloc.rate.norm` below 0.5.

**Documents.** `benchmarks.md`: machine, JDK, command lines, a table per benchmark (score, error, allocation, ratio,
threshold, verdict). A missed threshold is recorded as such, with the numbers, for the implementation review (design
15); the step does not tune code to pass.

### Step 29 — Language reference (about 1,500 lines of documentation)

**Goal.** Bring `docs/language/` up to date with M4, as design 18 lists, including this plan's refinements.

**Design:** 18 (language part), and every section it cites. **Read:** each chapter named there.

**Documents.** `03-lexical-structure.md` 3.2; `04-types.md` 4.1, 4.2; `05-declarations.md` 5.1–5.7;
`06-expressions.md` 6.3, 6.5, 6.6, 6.8, 6.9, 6.10; `07-statements.md` 7; `08-pattern-matching.md` 8 (rewritten);
`10-java-integration.md` 10.7, 10.9; `11-scopes-snippets-and-modules.md` 11.1, 11.2; `14-standard-library.md` 14.2,
14.4 (the exact definitions of 6.2 and the `length()` note); `16-grammar-summary.md` 16, 16.1; the index
`docs/language/README.md` for changed titles and milestone tags. Every example in them is checked against the
implementation (run through a scratch script test, not committed).

### Step 30 — Design documents (about 1,000 lines of documentation)

**Goal.** Bring `docs/design/` up to date with M4, as design 18 lists, with this plan's refinements and every
amendment made during implementation.

**Design:** 18 (design part), 17 (the register rule for later milestones). **Read:** each chapter named there.

**Documents.** `02-public-api.md`; `03-03-binder-and-checker.md` (type declaration pass, expected types, usefulness,
budgets, trees built in the checker); `03-04-lowering.md` (7.5's rules and spilling); `03-05-emitter.md` (structs and
`Result`, the loop caveat lifted, bridges, size estimates); `04-data-layout.md` 4.1 (pools, registers, invariant, no
inlining, the rule for wrappers on return paths) and 4.4 (tests, binary type tests, disjointness);
`05-02-generated-code-and-vm-state.md` (registers and per-scalar cells as linkage entries, `BoolCell` for `bool`
scalars); `05-04-compiler-runtime-allowlist.md` (10.2's rows); `05-05-calls.md` (host functions with records,
bridges, primary records); `05-06-traps.md` (record crossings; host entries clear reference registers);
`05-09-redefinition.md`; `05-10-snippets.md`; `05-15-declared-java-classes.md`; the index `docs/design/README.md`.

### Step 31 — Final check (small)

**Goal.** Verify the milestone as a whole before the implementation review.

**Work.**

- `./mvnw -B verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean tree; the examples' transcripts.
- The traceability table below: each design section's step is done, and each refinement and amendment is in the
  documents of steps 29 and 30.
- Every new diagnostic has its entry and at least one script test; E0246 and E0249 are under "Retired codes"; no
  script still carries the auxiliary error of the front-end steps (`grep -r keepFromRunning`).
- A sweep for stale comments and Javadoc mentioning "until milestone 4", `unit`, `ResultMatch`, `NonNullMatch`,
  `stackEmpty`, E0246 or E0249 (`grep -rn`), fixed where found.
- Every `IllegalStateException("not lowered")` or "not supported until step" placeholder added by this plan is gone or
  unreachable by construction.
- `docs/MILESTONES.md` is left to the main session.

**Documents.** Fixes only.

## Risks

| Risk | Mitigation |
|------|------------|
| **A register read separated from its call** (a later change inserts code between a call and its reads, or between the writes and the return), silently corrupting values | Lowering emits the reads as the hidden `let`s right after the call (step 5); `RegisterDiscipline` checks every generated class of the script suite (step 5); `ReturnRegistersTest` covers re-entrancy, host callbacks, bridges and two threads (steps 5, 23, 24); design 17's rule is written into `04-data-layout.md` (step 30) |
| **Stack map frames** at joins of reference pools or tree paths merge to `Object` and fail verification | Pools are per JVM class (7.1); bindings use the same locals on every path (7.7); every suite class is verified (`ClassFile.verify`) by the runner |
| **Checkstyle complexity** from switches over sealed types with many new cases | New cases are grouped under sealed sub-interfaces (`Compound`, `Lowered`), each group handled by its own method (conventions) |
| **Exponential pattern analysis** stalls a compilation | One budget object for usefulness and trees, per match and per module (steps 11, 12); lazy alternatives and refinement 7; adversarial `UsefulnessTest` and `DecisionTreeTest` cases |
| **Front-end steps leave valid programs that the back end rejects** (steps 2, 3, 9–12) | Each such step says what it tests instead; no test compiles those programs; the emitter throws a clear `IllegalStateException`, never emits wrong code; step 31 checks that no placeholder remains |
| **The expected-type refactor** (step 8) touches every binder | One entry point with a nullable expected type, the old signature kept; `CheckerTest` per position; the whole suite runs in the step |
| **Spilling** changes evaluation order or counts | 7.5's algorithm is specified to the evaluation point; `SpillingTest` checks both the empty stack (by a walker) and the order and counts (by side effects) for each site and point |
| **Warm-up gaps**: `RuntimeWarmUpTest` fails as soon as an allowlisted member is not called directly, and `WarmUpCoverageTest` when a path spins a `LambdaForm` | Every step that adds a member or a host-facing path adds its warm-up in the same commit (conventions); step 26 audits 10.4's list |
| **Fixture classes not reachable** by the generated code (exports, `FixtureClassesTest` opening the package) | New fixtures go into the existing fixtures package and its lists; `FixtureClassesTest` and the README check run in each step |
| **Layouts not deterministic** (map iteration order) | `Layouts` and the recorded descriptions use declaration order and `LinkedHashMap`; `LayoutTest` compares two computations; background compilation tests already compare bytes |
| **`LambdaForm`s spun by struct globals' proxies** on first use | Fixed proxy shapes `()Object`, `(Object)V`, warmed up by `RuntimeWarmUp` (step 25), checked deep by `WarmUpCoverageTest` |
| **Benchmark thresholds missed** (registers' bounds checks and barriers) | The noise rule decides; a miss is recorded for the review, not tuned away (step 28); design 16 lists the alternatives (inlining, a record with trusted fields) |
| **Step size**: steps 8, 9, 13, 19, 22, 24, 25 are near the limit | Each is one theme; if an agent finds its step over the limit, it records an amendment splitting it at a boundary this plan names (front end and back end, or one sub-feature), each part green |
| **Spotless rewrapping** long Javadoc and string templates | Doc comment lines under 116 columns; `./mvnw spotless:apply` before `verify` |

## Dependency sketch

```
1 layouts, registers
└─ 2 struct declarations ─ 3 struct expressions ─ 4 locals, parameters ─ 5 returns, module variables
   └─ 6 methods, constants ─ 7 sum types ─ 8 Option, Result, expected types, (), never
      └─ 9 pattern syntax ─ 10 structural patterns ─ 11 usefulness ─ 12 trees ─ 13 match compilation ─ 14 f32, string
         └─ 15 spilling ─ 16 mapped calls materialised ─ 17 Result values, statement rule
            ├─ 18 operators
            ├─ 19 vectors ─ 20 indexOf, parse
            └─ 21 engine structs ─ 22 Java members ─ 23 host functions ─ 24 bridges, snippets ─ 25 struct globals
               └─ 26 allocation, coverage ─ 27 turrets ─ 28 benchmarks ─ 29 language ─ 30 design ─ 31 final check
```

Steps run in numeric order. Operators (18) and vectors (19) need only steps up to 8 and 13 (vector patterns), and
could move earlier; records (21–25) need vectors (19) for `Position`. Main ordering decisions: the back end of structs
(4, 5) comes before methods and sum types so that every later feature lands on running code; patterns are split into
front end (9–11), trees (12) and emission (13, 14) because each is large; spilling (15) comes before the
materialisation of mapped calls (16), so that E0249 is retired by the mechanism that replaces it and materialised
calls always start on an empty stack; host-facing record work (21–25) comes last among features because it builds on
every value form.

## Traceability

| Design section | Step |
|----------------|------|
| 1.1 Declaration | 2 (fields, types, names), 6 (methods) |
| 1.2 Construction | 3 (binding), 4 (compilation) |
| 1.3 Equality | 3, 4 |
| 1.4 Fields and mutation | 3, 4, 5 (module variables), 22 (E0263), 25 (globals, E0240) |
| 1.5 Methods, `toString` | 6 |
| 1.6 Strings and Java objects in structs | 4 |
| 1.7 Limits | 1 (constants), 2, 7 (variants), 8 (cycles through `Option`), 21 (records) |
| 1.8 Constant expressions | 3 (scalar defaults), 6 (struct constants, E0281), 7 (variants), 19 (vectors) |
| 2.1–2.3 Sum types | 7 |
| 3.1 `Option` and `T?` | 8, 10, 13 |
| 3.2 `Result` is a value | 8, 17 |
| 3.3 Mapped Java calls | 15 (E0249), 16 (E0246, materialisation), 17 (E0248, W0006, `let _`, E0206) |
| 3.4 Expected types | 8, 22 (Java arguments) |
| 3.5 Never | 8, 13 (`never` arms) |
| 3.6 Searching and parsing | 20 |
| 3.7 `()` | 2 (E0280), 8, 10 (E0256) |
| 4.1 Grammar | 9 |
| 4.2 Patterns and their types | 9, 10, 19 (`vec2(...)`), 21 (records not patterns) |
| 4.3 `null` in patterns | 9, 13 |
| 4.4 `match` | 9, 11, 13, 17 (statement arms) |
| 4.5 `if let` | 10, 11, 16 |
| 4.6 Exhaustiveness, cells, budget | 11, 12 (tree budget), 21 (struct records) |
| 4.7 NaN and zeros | 14 |
| 5 Operator definitions | 18 |
| 6.1–6.4 Vectors | 19, 22 (records mapped to vectors) |
| 7.1 Layouts | 1, 5 (recorded), 7 |
| 7.2 Locals and debugging | 4 |
| 7.3 Parameters | 4 |
| 7.4 Return registers | 1 (runtime), 5 (lowering, discipline), 23, 24 (tests) |
| 7.5 Lowering | 4 (rules 1–5), 5 (rule 6), 7 (rule 5 for sum types), 15 (rule 7, spilling) |
| 7.6 Module and global variables | 5, 25 |
| 7.7 Match compilation | 12, 13, 14 |
| 7.8 Mapped calls as values | 16, 17 |
| 7.9 Vectors | 19 |
| 7.10 Names and stack traces | 6, 18, 24 |
| 7.11 Size estimates | 4, 5, 13, 22, 24, 26 |
| 8.1 Declaring | 21 |
| 8.2 Crossing in generated code | 22, 23 |
| 8.3 Crossing at the host entry | 4 (rejection), 5 (E0279), 24 (bridges, snippets), 25 (globals) |
| 8.4 The sandbox | 21 |
| 9 VM, modules and snippets | 2 (module types), 21 (engine types), 24, 25 |
| 10.1 Support classes | 1, 14, 19, 20 |
| 10.2 Allowlist | 1, 14, 19, 20 |
| 10.3 Traps | 22 (Javadoc), every step's trap scripts |
| 10.4 Warm-up | 1, 5, 6, 13, 14, 16, 18, 19, 20, 22, 23, 24, 25, 26 (audit) |
| 11 Diagnostics | the table above; each step |
| 12 Public API | 21, 24, 25 |
| 13.1 Fixtures | 11, 16, 21, 22, 23, 24, 25 |
| 13.2 Directories | each step; 26 (audit) |
| 13.3 Changed scripts | 2, 8, 9, 10, 11, 13, 15, 16, 17, 19, 20 |
| 14 `LayoutTest` | 1, 5 |
| 14 `UsefulnessTest` | 11, 21 |
| 14 `SpillingTest` | 15 |
| 14 `MatchBytecodeTest` | 13, 14 |
| 14 `NoAllocationTest` | 5, 7, 8, 13, 16, 19 (bytecode), 26 (measured) |
| 14 `ReturnRegistersTest` | 1, 5, 23, 24 |
| 14 `VectorMathTest` | 19 |
| 14 `NumbersTest` | 20 |
| 14 `RecordMappingTest` | 21, 22, 24 |
| 14 `GlobalStructVariableTest` | 25 |
| 14 `SandboxAuditTest` | 1, 14, 21 |
| 14 `CompilerLimitsTest`, `ScriptStacksTest`, `LocalVariableTableTest` | 4, 5, 6, 18, 24, 26 |
| 15 Example | 27 |
| 15 Benchmarks, noise rule | 28 |
| 16 Alternatives | 30 (recorded in the design chapters where relevant) |
| 17 Later milestones | 30 (the register rule in `04-data-layout.md`) |
| 18 Documentation | 29, 30 |
| Final check | 31 |
