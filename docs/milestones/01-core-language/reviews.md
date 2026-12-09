# Milestone 1: reviews

## Design review, round 1

Reviewer: fresh-context agent, given the brief, LANGUAGE.md, DESIGN.md, DIAGNOSTICS.md, the milestone-0 records and the
milestone-1 design, with read access to the code. It checked claims with throwaway programs on JDK 25 (stack-height
mismatch at a loop exit, a dead `goto` past the end of the code, `Float.toString(Float.MIN_NORMAL)`). Verdict: 1
blocker, 6 should fix, 11 minor. All findings are addressed in design.md.

### Blocker

| #  | Finding | Resolution |
|----|---------|------------|
| B1 | Unbounded constant folding: a doubling chain of string constants exhausts the host's memory at compile time, and a folded string over 65535 bytes cannot be emitted. | 3.2 "Bounded folding": the result length is computed before folding a concatenation or interpolation; over 65535 bytes is E0010 (message generalised) and the constant gets the error type. `CompilerLimitsTest` case (12). |

### Should fix

| #  | Finding | Resolution |
|----|---------|------------|
| S1 | An `if` at the end of a value block could not give the block its value. | 5.1: Rust's rule (a block or `if` statement that ends a block without `;` is its trailing expression); 5.2 cross-reference; script test (12). |
| S2 | A "never" type alone cannot lift the break-in-value restriction; M10's `wait` meets the same stack problem. | 5.4 and 14: lifting needs operand spilling as well; M10 must spill or forbid `wait` in value blocks. |
| S3 | Case mapping depends on the JDK's Unicode version, against the brief's determinism. | 6.4: case mapping removed from the language (hosts may expose their own Java method in M3); LANGUAGE.md 6.5 to be updated; alternatives recorded in 13. |
| S4 | A copy of the source line per diagnostic lets a hostile script exhaust memory. | 8.1 "Bounded memory": one shared `String` per line from `SourceText`; at most 100 diagnostics, then a final "too many diagnostics" error. |
| S5 | Reachability rules imprecise; dead `goto` after returning branches fails in the Class-File API. | 4: rules tightened (reachable `break`, constant expressions, `for` and `false` loops, unreachable statements still checked); 9.3: statements carry "completes normally" and the emitter omits dead jumps and labels; the exact function is a test. |
| S6 | Whether a top-level `let` is a constant depended on its initialiser's shape, and would silently change as constant expressions grow. | 3.2: new keyword `const`; top-level `let`/`var` are always module variables (M2); the constant-expression set may grow without changing any declaration's meaning. |

### Minor

| #   | Finding | Resolution |
|-----|---------|------------|
| 1   | `StackOverflowError` reaching the host breaks the one-trap model. | 4 and 10: caught where the VM enters script code, trap `CALL_DEPTH_EXCEEDED`; testable in scripts. |
| 2   | Interpolation allocates more than stated; `string(x)` allocates outside `Strings`. | 6.5: fixed-arity `interpolate` overloads (2 to 4 parts); `TextForms` named as an M8 allocation point. |
| 3   | Wrong text for `f32.minPositive`. | 6.3: `1.1754944E-38`. |
| 4   | `lerp` rounds three times. | 7: three roundings; `lerp(a, b, 1.0)` need not be `b`. |
| 5   | Precision premise (`atan2` 2 ulps) and circular test reference. | 7: faithfully rounded, with the corrected argument; `BigDecimal` reference of at least 40 digits. |
| 6   | `bool` locals should have descriptor `Z` in the `LocalVariableTable`. | 3.1. |
| 7   | Folding of `&&`/`||` must short-circuit. | 3.2. |
| 8   | Size check per function; pool entries of functions. | 4: per-function estimate; pool counts names, descriptors, `LocalVariableTable` and `MethodParameters` entries. |
| 9   | How the coverage test treats a retired code. | 6.5: removed from `DiagnosticCode`, listed under "Retired codes", exempt from script tests, never both retired and active. |
| 10  | Caret alignment by UTF-16 units. | 8.1: padded by code point; double-width characters documented. |
| 11  | Edge cases: top-level `let` with an erroneous initialiser; parenthesised range. | The first is moot with `const` (an erroneous `const` gets the error type, 3.2; a top-level `let` is always the module-variable error); 5.3: a parenthesised range is allowed. |

## Design review, round 2

Reviewer: a new fresh-context agent, given the same documents plus the round-1 record, verifying the resolutions
against the design. It checked by experiment on JDK 25 that the Class-File API rejects an unreached `while true` exit,
that a `StackOverflowError` in a static initialiser poisons the class for the process while one during dynamic-constant
resolution does not, that a loop above a pending operand is never OSR-compiled, and that the JDK's `FdLibm$Exp` and
`FdLibm$Atan` have static initialisers. Verdict: **1 blocker**, 3 should fix, 8 minor. Round-1 resolutions held except
B1, S4, S5 and minor 1, 8 (partly; the gaps are the findings below). All findings are addressed in design.md, but the
blocker was found in the second round, so under the brief's rule the phase stops here for the owner's decision.

### Blocker

| #  | Finding | Resolution |
|----|---------|------------|
| B1 | Folding was bounded per constant, not in total: thousands of 64 KiB constants exhaust the heap and make a class file of gigabytes. | 3.2: a total budget of 1 MiB of folded string bytes per compilation, charged before each string is built, with a new error; `ModuleSizeCheck` caps the class's string-constant bytes at 8 MiB (E0209); both in `CompilerLimitsTest` (12). |

### Should fix

| #  | Finding | Resolution |
|----|---------|------------|
| S1 | `while true` with no reachable `break` crashed code generation (unfolded condition branching to an unbound exit). | 9.3: such loops are lowered without a condition; no exit label unless a `break` targets the loop; the function is a test. |
| S2 | Warnings counted toward the diagnostic cap, and the cap added an error. | 8.1: errors and warnings capped separately at 100; a final warning for warnings; tested from Java and listed with E0010 and E0209 in the coverage test. |
| S3 | A `StackOverflowError` during a class's first initialisation poisons the class for the process (reachable deep in a recursion: `TrapKind`, support classes, `FdLibm`); `exportedFunction` returned a bare handle. | 4: support classes without static initialisers; every reachable class, and each math function once, initialised eagerly in `VmRuntime`'s static initialiser; a fresh-JVM child-process test; `exportedFunction` wraps the handle with `catchException`; the error is the trap's cause; the 1024-frame stack-trace cut documented; recursive calls on one line in tests. |

### Minor

| # | Finding | Resolution |
|---|---------|------------|
| 1 | Loops under a pending operand cannot be OSR-compiled (about 10 times slower in run-once code). | 5.4: documented, with the workaround; removed by M4's operand spilling. |
| 2 | `else if` chains counted as nesting; interpolation levels unspecified. | 8.4: chains are flat lists of arms; an interpolated expression is one level. |
| 3 | The nesting limit not proven on a small stack. | 8.4: the deepest accepted program compiled on a 256 KiB stack in `CompilerLimitsTest`. |
| 4 | A Rust-style body produced three errors. | 4: only "use 'return'" is reported. |
| 5 | Very long lines rendered whole. | 8.1: a 120-unit window around the column, with `...`. |
| 6 | The new cap codes had no script test. | 8.1: listed as tested from Java in the coverage test. |
| 7 | The extended predeclared-name list was an unrecorded refinement. | 2: recorded as a refinement of LANGUAGE.md 3.2. |
| 8 | `round` wording below 2⁻³⁰; NaN bits; where the benchmark's spring state lives. | 7 reworded; 6.3 "NaN bits are never observable" and an M7 note in 14; 11: one spring over many time steps, state in locals. |

## Design review, round 3 (requested by the owner)

The owner asked for a third round after the round-2 blocker (2026-12-08). Reviewer: a new fresh-context agent, given
the same documents and the record of rounds 1 and 2. It measured on JDK 25 the folding work a hostile source can cause
(52 GB allocated for a 10 MB source despite the live-memory bound), which classes a stack overflow can poison (only
initialisers needing deep stack; `Float.toString` initialises `FloatToDecimal` lazily), the innermost line at a stack
overflow (interpreted versus compiled), and that the Class-File API's dead-code patching handles expression-level dead
code. Verdict: **0 blockers**, 3 should fix, 11 minor. It confirmed the round-2 blocker resolved for live memory and
class size, the remaining gap being folding work (S1–S3 below). **The design phase passes.** All findings are addressed
in design.md.

### Should fix

| # | Finding | Resolution |
|---|---------|------------|
| S1 | The budget charged only final constant strings, not intermediate strings, strings under non-string constants, or comparisons: unbounded garbage. | 3.2: a 1 MiB folding budget charged before every string built and every string comparison folded, in any constant expression; new test cases (12). |
| S2 | Constants could be refolded at every use (2⁶⁴ steps for a doubling chain of `i32` constants). | 3.2: each constant folded once, value stored with its symbol; top-level constants folded in order before function bodies; linear-time test. |
| S3 | Folding a `while` condition for reachability had no rule for faults or the budget. | 3.2 "Conditions": a condition is constant only if folding succeeds within the budget without a fault; otherwise compiled as written, no diagnostic; charged to the budget; test. |

### Minor

| #  | Finding | Resolution |
|----|---------|------------|
| 1  | The stack-overflow fallback is machine-dependent and can strike host code. | 4: both weaknesses documented; 14: M8's counted limit on by default with headroom for host code. |
| 2  | Warm-up must call helpers on every path, not just initialise classes. | 4: every support method on every path, one trap of each kind; no `invokedynamic` in support classes. |
| 3  | The innermost line at an overflow depends on interpretation versus compilation. | 4: recursive test functions written on one line. |
| 4  | The "use 'return'" rule would reject an `if` whose branches both return. | 4: applies only when the end of the body is reachable. |
| 5  | The cap and budget codes can be script-tested. | 8.1: script tests for both caps (spans defined) and the budget; Java tests kept. |
| 6  | Precision bound false on overflow; reference needs a long π. | 7: bound for finite results, infinity on overflow; π to about 90 digits. |
| 7  | The break restriction is broader than needed. | 5.4: kept for simplicity, with the example and the reason. |
| 8  | E0010 per interpolation piece. | 6.5. |
| 9  | Synthetic lowered nodes and expression-level dead code. | 9.3: synthetic nodes carry completion and target; `PATCH_DEAD_CODE` relied on, tested. |
| 10 | Constants in M4 patterns. | 14: M4 must compare against the constant, not bind. |
| 11 | Rejected inputs on the small stack. | 8.4: inputs far beyond the limit also compiled on the 256 KiB stack. |

## Plan review, round 1

Reviewer: fresh-context agent, given the brief, the documents, the milestone-0 records and code, the parent POM's
static analysis, the approved design and the plan. It measured the M0 parser's stack use (about seven frames per
parenthesis level; 164 levels on a 256 KiB stack, 256 levels need about 384 KiB), compiled probes under the parent's
Error Prone setup (`ImmutableEnumChecker` rejects `List`, sealed-interface and record fields in enums), and checked the
Class-File API's handling of unbound local-variable labels. Verdict: 1 blocker, 9 should fix, 19 minor. All findings are
addressed in plan.md, section "Amendments from the plan review, round 1" (numbers below), and in the codes table.

| # | Finding | Resolution |
|---|---------|------------|
| B1 | The 256 KiB-stack test cannot pass: the parser alone needs about 384 KiB for 256 levels. | Amendment 1; design 8.4 amended to a 512 KiB stack (half the JVM default) with the measurement; parser frames per level reduced; a probe measures every stage. |
| S1 | `keywordReserved` breaks in step 2; top-level `let` undefined until step 5. | Amendment 2: E0224 in step 2; the test rewritten with `match`. |
| S2 | M0 tests changing per step incomplete. | Amendment 3: complete list; E0010 leaves the Java-only list once script-tested. |
| S3 | A `BuiltinFunction` enum fails `ImmutableEnumChecker`. | Amendment 4: records in a final `BuiltinTable`. |
| S4 | The child-process probe was contradictory and unimplementable (division before recursion, module path, `System.out`). | Amendment 5. |
| S5 | Unbound scope labels crash the Class-File API. | Amendment 6: scope-end labels always bound; test. |
| S6 | Member access not counted toward nesting. | Amendment 7; design 8.4. |
| S7 | Benchmark module claims and setup wrong (release, `@NullMarked`, processor path, NullAway). | Amendment 8, following json. |
| S8 | Top-level recovery unplanned; per-statement error flag. | Amendment 9 with tests. |
| S9 | No diagnostic for reserved names of later milestones. | E0237 and amendment 10 with one script per kind. |
| Minor 1–19 | E0204 pluralisation; timing assertion; disabled generator test; head-expression flag; test gaps; E0224 cascades; E0235 after exhaustion; one-part interpolation; range chaining; `1.isNaN()`; warm-up coverage; overload mismatch; document drift; line entries for lowered `for`; carets; `ScriptTrap` Javadoc; ill-typed dead-code example; symbol identity; size check placement. | Amendments 11–28 (E0109 and E0238 added to the table; design 9.3 example fixed). |

## Plan review, round 2

Reviewer: fresh-context agent, same inputs plus the round-1 record. It reproduced a JVM-wide failure (a stack overflow
during the first `String.format` leaves the CLDR locale provider unusable for that JVM), measured 384 KiB cold for 255
levels with the M0 parser, and showed that a 12-case pattern `switch` exceeds Checkstyle's complexity limit. Verdict:
0 blockers, 7 should fix, 13 minor. The plan phase passes; all findings are addressed in plan.md, section "Amendments
from the plan review, round 2" (numbers below), with design 5.2 and 8.4 amended.

| # | Finding | Resolution |
|---|---------|------------|
| S1 | Stack overflows during compilation can break `String.format` JVM-wide; the probe would poison the test JVM. | Amendment 29: child JVM per case, 384 KiB headroom, deferred message formatting, warm-up at normal depth; design 8.4. |
| S2 | E0109 has no script test. | Amendment 30. |
| S3 | `names/laterNamespace` scheduled before member access. | Amendment 31. |
| S4 | 5,000-arm `else if` chain cannot compile under `ModuleSizeCheck`. | Amendment 32. |
| S5 | Folding not extended to the operators of steps 6 and 8. | Amendment 33. |
| S6 | Broken declarations cascade into E0201. | Amendment 34. |
| S7 | "expected 'IDENTIFIER'" messages. | Amendment 35. |
| Minor 1–13 | E0210 vs E0238 in step 8; `switch` complexity; W0001 scope; `1.isNaN` lexing; condition rule undocumented; missing M0 test updates; E0105 cascades; probe depth search; generator output; unit-value rule; E0206 deferral; stale step text; small test gaps. | Amendments 36–48 (stale text fixed in place). |

Round-1 resolutions were checked by the reviewer: B1, S1, S3–S7 hold; S2 missed one test (amendment 41); S8 and S9
held partly (amendments 34 and 31).

## Implementation review, round 1

Reviewers: two fresh-context agents, each on its own clone of the branch, with the brief, design.md, plan.md and the
project documents. One reviewed the language as a user sees it (behaviour against the design, the script suite's
coverage, LANGUAGE.md and DESIGN.md); the other the compiler and runtime code (correctness, sandbox, readability, test
quality). Together they ran about 180 probe programs. Verdict: 2 blockers, 4 should fix, 10 minor. Both blockers are
fixed, so a second round reviews the result.

| # | Finding | Resolution |
|---|---------|------------|
| B1 | A declaration whose initialiser cannot complete (`let v = { return 1; 2 };`) makes a class the JVM rejects with `ClassFormatError`; the dead code the Class-File API patches also names `Throwable`, outside the allowlist. | Plan amendment 21: statements built on an expression that cannot complete do not complete (`ExpressionCompletion`), and lowering leaves no dead code (`lowering.Completion`); design 4 and 9.3, LANGUAGE.md 5.3, DESIGN.md 3.4 updated; five scripts. |
| B2 | The warm-up skips the large-angle path of `sin`/`cos`/`tan`; a script overflowing the stack there breaks `StrictMath` for the whole JVM. | Plan amendment 22: the warm-up runs them on `2^30`; `WarmUpCoverageTest` checks in a child JVM that no support method, called with extreme arguments, initialises a class after the warm-up (it failed on the two `FdLibm` classes before the fix). |
| S1 | Warnings never reach the host. | Deferred by milestone 0's design to M2's `CompiledModule`; DESIGN.md 3.6 now says so. |
| S2 | No script for expression-level dead code. | Covered by B1's scripts. |
| S3 | E0218 for `continue` and E0215 for functions, constants and parameters have no script. | `loops/continueFromValueBlock`, `names/builtInNameRedefinedAtEveryKind`. |
| S4 | `OverflowProbe` runs only M0 helpers and never reaches the edge of the stack. | It runs the M1 helpers and searches the deepest depth reaching them, then every depth around it. Being timing-dependent, it did not catch B2 alone; `WarmUpCoverageTest` is the deterministic check. |
| Minor | `RuntimeWarmUpTest` only proves each helper is called once. | Its name says so; `RuntimeWarmUp`'s Javadoc now points to `WarmUpCoverageTest` for paths. |
| Minor | Misplaced Javadoc in `CompilerRuntime`; a stream in `Lowerer.lowerBlock` despite its class comment. | Fixed. |
| Minor | No error script for a block condition without parentheses; no trailing-comma script for functions. | `syntax/blockConditionNeedsParentheses`, `functions/trailingCommas`. |
| Minor | Amendment 35's wording of E0102 differs from the messages. | Amendment 35 now states the implemented wording. |
| Minor | Diagnostics are not in source order. | Deferred: the order follows the stages; sorting belongs with M2's `CompiledModule`. |
| Minor | Follow-on diagnostics after a first error (E0213 then E0222; E0218 then W0002; E0011 then E0102). | Deferred: each is a second diagnostic of the same mistake, not a wrong acceptance. |
| Minor | The 16-bytes-per-node estimate rejects some code that would fit. | Accepted in amendment 4; recorded. |
| Minor | Unbounded string growth in a loop can exhaust the heap. | Milestone 8 (resource limits), as the brief orders. |

## Implementation review, round 2

Reviewers: two fresh-context agents on clones of the revised branch, same split and inputs as round 1 plus its record.
They ran about 95 and 60 probe programs; every accepted program verified, passed the sandbox audit and loaded.
Verdict: 0 blockers, 3 should fix, 7 minor. The implementation review passes. The fixes were made by an
implementation agent (plan amendment 23), then checked here (`./mvnw verify`, 969 tests).

Round-1 resolutions: B1 holds (values that cannot complete in about 25 positions, at top level and nested; E0222 and
W0002 sensible everywhere); B2 holds, and `WarmUpCoverageTest` fails on exactly the two `FdLibm` classes without the
fix; S1, S2, S3 and the minor fixes hold; S4 held only in part (S-B2 below).

| # | Finding | Resolution |
|---|---------|------------|
| S-A1 | Several amendment-21 cases (an `if` whose first or later condition cannot complete, the left operand of `&&`/`\|\|`, nested value blocks, top-level code) have no script. | `functions/conditionThatCannotComplete`, `leftOperandThatCannotComplete`, `nestedValueThatCannotComplete`, `control/topLevelValueThatCannotComplete`; the "every position" script renamed to `valueThatCannotCompleteInManyPositions`. |
| S-B1 | The first script `print` resolves the services' dynamic constant (`Linkage.entry`) deep in a recursion: method handles and `LambdaForm` classes are first initialised there. | Amendment 23: the warm-up runs a small generated module that prints, calls and traps; `ClassInitialisationProbe` runs generated code between its markers too (it failed before the fix on four `LambdaForm` classes, `Linkage` and `ScriptStackFrame`). |
| S-B2 | `OverflowProbe` runs the helpers shallowly first, so it can never find a warm-up gap; round 1's record called it timing-dependent, which was wrong. | It finds the edge without the helpers, then descends to it with them, interpreted (`-Xint`) so the edge stays put. It still does not catch the large-angle gap (an earlier helper overflows first); `WarmUpCoverageTest` is the check for warm-up gaps, the overflow test checks recovery. |
| Minor | A branch that returns needs a placeholder value, which always warns; LANGUAGE.md 7 describes W0002 too narrowly; design 4 contradicted amendment 21. | LANGUAGE.md 6.6 and 7, design 4 corrected. |
| Minor | Dead code would surface as a misleading sandbox rejection. | `KEEP_DEAD_CODE`: the Class-File API rejects dead code, reported as an internal error (`EmitterTest`). |
| Minor | No direct test of the lowering invariant. | `LoweringInvariantTest` (32 programs). |
| Minor | `Completion.sequence` accepted misuse silently. | Precondition documented and checked. |
| Minor | More follow-on diagnostics after one mistake. | Deferred, as in round 1. |
