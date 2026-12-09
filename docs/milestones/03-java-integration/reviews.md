# Milestone 3: reviews

## Design review, round 1

Reviewer: fresh-context agent, given the brief, the design, DESIGN.md, LANGUAGE.md, the milestone-2 design and the
code. It checked claims with throwaway programs on JDK 25: the Class-File API's stack map generation for siblings of
an undeclared common superclass (the frame names the undeclared class), `Module.isExported(pn, unnamedModule)` with
`--add-exports ...=ALL-UNNAMED` (true) against `MethodHandles.publicLookup()` on such a package (refused). Verdict:
2 blockers, 9 should fix, 6 minor. All findings are addressed in design.md.

| #   | Finding | Resolution |
|-----|---------|------------|
| B1  | Stack map frames computed with the real hierarchy name undeclared common ancestors, which the audit and the unit loader reject. | 8.1: the resolver presents the hierarchy restricted to declared and boundary types (superclass = nearest such, else `Object`); `StackMapHierarchyTest`. |
| B2  | The `Result` position rule allowed a statement nested in an operand, whose handler path reaches the join with a different stack height. | 6.3: an "operand stack empty" flag tracked by the checker, set at function bodies, top level and snippets, inherited or cleared per position (listed); tests for each clearing position. |
| S3  | Aligning M2's host-interface check to the probe-module rule breaks `publicLookup()`. | 1.2: the host-interface check stays as in M2; only declared classes use the probe rule. |
| S4  | A boundary type may be inaccessible (package-private, unexported), giving an `IllegalAccessError` at link time. | 2.4 "Accessibility": inaccessible result types are seen as the nearest declared or accessible supertype; members with inaccessible parameter types are invisible. |
| S5  | Boundary types could collide by binary name across loaders. | 1.2: `build()` rejects collisions among declared, boundary and runtime classes. |
| S6  | Host values (`null`, wrong class) could reach script code under a non-null type. | 1.3 "Values from the host are checked": definitions, `set` and `vm.call` check; `vm.function` proxies null-filter reference arguments; M2's `null` `String` gap fixed test-first. |
| S7  | Erased class type variables let scripts insert wrong values into host generics. | 2.1 rule 5 "Unsafe erased types": such parameters hide the member, such fields are read-only, unless `allowErasedParameters()`; adversarial test. |
| S8  | Type variables in null-marked code have parametric nullness. | 5.1: unannotated type-variable results and fields nullable, parameters non-null. |
| S9  | Enum constants would be nullable. | 5.1: enum constants always non-null. |
| S10 | Declaring `Object` exposes `wait`/`notify` and identity hash codes. | 1.2: `Object` cannot be declared; 2.1 notes `wait`/`notify` stay invisible. |
| S11 | Most-specific rule did not follow JLS 4.10.1. | 4.2: specificity is Java's over Java parameter types (`isAssignableFrom`, JLS primitive order); applicability alone is lossless; the `int → float` difference documented. |
| 12  | One call cannot give both value and error. | 6.3 "Both outcomes of one call": not anticipated (M4's `match`); documented, hosts advised. Deferred to M4. |
| 13  | `hide` on a subclass is not a boundary on the object. | 2.1 "What `hide` and `expose` mean": narrows naming through that type; documented on `ClassDeclaration`. |
| 14  | Supertype walk order contradicted its claim. | 2.4: superclass chain first, then interfaces breadth first. |
| 15  | Audit lacked instruction-level checks. | 9.2: `new` only of declared classes with visible constructors, `put*` only on writable fields, catch types only `Exception`. |
| 16  | A script could make a declared class's initialiser fail by stack overflow. | 1.2 "Initialisation": `build()` initialises declared classes. |
| 17  | `WarmUpTarget` fails the export check. | 10: an internal entry skips the check for the support package only; the public API still rejects it (tested). |

## Design review, round 2

Reviewer: a new fresh-context agent, given the same documents plus the round-1 record. It confirmed on JDK 25 that
`getAnnotatedParameterTypes()` of an inner-class constructor includes the outer instance, that `getFields()` returns
both a hiding and a hidden field, that the existing audit rejects `ldc` of class, method-handle and method-type
constants, and that the codes E0243 to E0256 are free. Round-1 resolutions hold except B2 and S7, which held only in
part (S1, S2 below). Verdict: **0 blockers**, 5 should fix, 10 minor. **The design phase passes.** All findings are
addressed in design.md.

| #  | Finding | Resolution |
|----|---------|------------|
| S1 | Compound assignment to a local keeps `x` on the stack while the `if let` runs. | 6.3: the value of any compound assignment clears the flag; tested. |
| S2 | Parameterized parameters (`List<Monster>`, `Key<T>` with `T`) still let scripts corrupt host data. | 2.1 "Unsafe erased types": parameterized types with non-wildcard arguments and method type variables used elsewhere in the signature are unsafe too; adversarial scripts. |
| S3 | Field writes were checked against the read mapping. | 2.4: fields read with the result mapping, written with the parameter mapping; adversarial script. |
| S4 | Mapped methods returning `long`, `double`, `short`, `byte`, `char` were unusable. | 6.2: such mappings are rejected by `mapException`; hosts map a wrapper. |
| S5 | Identity `==` on opaque and value-based objects, and on `string` against `Object`, is not deterministic. | 3.3: identity only between declared class types; `== null` on every `T?`; adversarial script. |
| 1  | The resolver must also describe `String`, `Exception`, `Throwable`, the support classes. | 8.1: listed. |
| 2  | Owner when several declared classes declare the member. | 7.1: the nearest declaring declared class on the receiver's chain. |
| 3  | DESIGN.md 5.4 still lists `StackOverflowError` as a catch type. | 18: removed when DESIGN.md is updated. |
| 4  | `Ok(x)` on a `void` method. | 6.2: only `Ok(_)`; E0256. |
| 5  | Per-overload mapping and exposure. | 1.1, 6.2: `mapException(Member, Class)`, `expose(Member...)`. |
| 6  | `@NullMarked` on methods and constructors. | 5.1: included in the scope. |
| 7  | `E` ambiguous with interfaces. | 6.2: superclass chain only. |
| 8  | `Error`s from host methods reach the host raw. | 6.1: documented; M8 revisits with its fault hooks. |
| 9  | Undocumented: stack overflow in an undeclared host class's initialiser; package-private superclass methods invisible. | 6.1 "Until M8"; 2.1 Javadoc note. |
| 10 | `string?` printing; opaque-supertype assignability in 3.2. | 3.3: no reference type prints; 3.2: listed. |

## Plan review, round 1

Reviewer: fresh-context agent, given the brief, the plan, the design and its reviews, the project documents, the root
`CLAUDE.md` and the code. Verdict: 1 blocker, 7 should fix, 10 minor. All findings are addressed in plan.md,
section "Amendments from the plan review, round 1" (numbers below).

| #  | Finding | Resolution |
|----|---------|------------|
| B1 | `RuntimeWarmUpTest` fails in every step that adds a support member while the warm-up waits for step 8. | Amendment 1: each step warms up its own members. |
| S1 | Static plumbing (loader map, `classFileApi()`, host-call shapes) and an open choice of how the compiler reaches the class table. | Amendment 2: `GlobalScope.javaClasses()`, per-engine `classFileApi` and loader map, erased shapes. |
| S2 | Steps 1–3 too large for one agent. | Amendment 3: 1a/1b, 2a/2b, 3a/3b/3c. |
| S3 | Nullness fixtures unassigned. | Amendment 4. |
| S4 | Adversarial cases missing. | Amendment 8. |
| S5 | `ClassSignature` in exhaustive switches before member access exists. | Amendment 5: E0231/E0216/E0230 until step 3a. |
| S6 | Snippets typed by classes unplanned. | Amendment 6. |
| S7 | Mapping visibility only known at `build()`. | Amendment 7. |
| 1–10 | Size estimates of mapped calls; linkage names; `<init>` audit; `Exception` on the loader list; E0240 for read-only fields; `map` before step 6; E0245 test in 3a; small choices and tests; test host restructuring and Surefire opens; step 1a extras. | Amendments 9, 10, 12, 11, 13, 14, 16, 17, 15, 18. |

## Plan review, round 2

Reviewer: a new fresh-context agent, given the same documents plus the round-1 record. Round-1 resolutions hold,
four with gaps (below). Verdict: **0 blockers**, 4 should fix, 7 minor. **The plan phase passes.** All findings are
addressed in plan.md, section "Amendments from the plan review, round 2".

| #   | Finding | Resolution |
|-----|---------|------------|
| S-1 | No `DeclaredClass` exists before `build()`, yet 1a and engine host functions need one. | Amendment 19: a value record created by `declareClass`; 1b attaches members. |
| S-2 | Step 2a cannot run class-typed code; step-2 tests unassigned. | Amendment 20: 2a's tests listed; the rest in 2b/2c. |
| S-3 | E0210 versus E0238 for Java arguments. | Amendment 21: one candidate reports per argument, several E0238/E0244; 3a's interim rule. |
| S-4 | Erased shape pre-linking may miss `asType` forms of class types. | Amendment 22: coverage test in 2b; exact-type linking if it fails. |
| m-1 | 2b and 3a still large. | Amendment 24: 2b split into 2b and 2c. |
| m-2 – m-7 | Wording of amendment 2; size estimates with the nodes; `SnippetBinder` step; runner text form; diagnostics table; suite gaps; open choices and the JSpecify-visibility risk. | Amendments 23, 25, 26, 27, 28, 29, 30. |

## Implementation review, round 1

Three fresh-context reviewers, each given the brief, the design, the plan with its amendments and the code, with one
focus each: (A) sandbox, class model, runtime and host API; (B) compiler; (C) brief conformance, test suite,
documents, example and benchmark. The orchestrator's `./mvnw -B clean verify` was green before the review.
Verdict: **0 blockers**, 5 should fix, 24 minor. Resolutions are recorded in plan.md, amendment 62.

| #    | Finding | Resolution |
|------|---------|------------|
| A-S1 | `hide`/`expose`/`mapException` by `Member` of a generic supertype's method selects nothing. | Fixed: the bridge's target is named; a `Member` selecting nothing fails `build()`. |
| A-S2 | The "both declarations must allow erased parameters" rule is bypassed by widening the value. | Behaviour kept; Javadoc, amendment 36, documents and the test state what holds: the opt-in covers every value seen as that class. |
| B-S1 | Constant-pool estimate misses classes named only by stack map frames. | Fixed: every reference type of an expression, parameter or local is counted. |
| C-S1 | E0231 and E0216 for class names and E0237 for `Ok`/`Err` expressions lack script tests. | Script files added. |
| C-S2 | No script shows a hidden member still reachable through a declared supertype. | Script files added. |
| A-m  | Anonymous-class value gives the wrong exception; audit accepts monitor instructions; runtime library classes declarable on the class path; an invisible field does not hide an inherited one; initialisation identity; override tie-break order; Javadoc of `nullMarked()` and generated record/enum members; test of non-public members. | Fixed or documented, each with a test. |
| A-m5 | The audit does not check handler bodies (amendment 58). | Deferred to milestone 8 (budget and limit traps), recorded in DESIGN.md 5.4 and the tracker. |
| B-m  | Uninitialised object across branches untested; bare `null` in an untyped snippet; duplication; `ResultMatch` head unchecked. | Test added; E0254; helpers shared; constructor check. |
| C-m  | Benchmark baseline folded a constant; field-read test could not catch caching; LANGUAGE.md 10.5 on field reads as statements; stale comment; boundary types as an interpretation of the brief; `Error`s not trapped; history wording; test-class names of design 14; `nullable`/`nonnull` directive options; tracker counts. | Fixed, documented, or listed in the run report (the interpretation and `Error`s). |

## Implementation review, round 2

Reviewer: a new fresh-context agent, given the round-1 record and the fix commits. The round-1 resolutions hold,
except that `Member` matching was incomplete (1 and 2 below). Verdict: **0 blockers**, 1 should fix, 4 minor.
**The implementation review passes.** All five findings are fixed and recorded in plan.md, amendment 62.

| # | Finding | Resolution |
|---|---------|------------|
| 1 | Should fix: a bridge method obtained from the class itself (`getMethod("handle", Object.class)`) fails `build()` when named by `hide`, `expose` or `mapException`. | A named bridge resolves to the method it forwards to. |
| 2 | An override inherited from a non-generic declared class is not matched to the generic interface method. | Type arguments are taken from the class being declared. |
| 3 | `build()` fails for a defensive `hide` of a member that exists but is already invisible. | `hide` of an existing member is accepted; `expose` and `mapException` of an invisible member still fail. |
| 4 | The constant-pool estimate misses least upper bounds named only by merge frames. | The restricted superclass chain of each counted class is counted. |
| 5 | E0254 for an untyped `null` snippet speaks of a variable. | Snippet-specific wording. |
