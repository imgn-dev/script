# Milestone 0: reviews

## Design review, round 1

Reviewer: fresh-context agent, given the brief, the milestone design, LANGUAGE.md, DESIGN.md, CLAUDE.md and the
tracker. Verdict: 2 blockers, 15 should fix, 12 minor. The reviewer confirmed empirically that hidden-class frames are
missing from stack traces and that a qualified export to a unit loader's unnamed module works and still unloads.

### Blockers

| #  | Finding | Resolution |
|----|---------|------------|
| B1 | Function values designed as instances of generated capture classes: state in generated-class instances, old loaders kept alive by stored closures, no unboxed call path across loaders. | DESIGN 5.12 rewritten: a function value is a runtime-library `FunctionValue` holding a VM-owned function slot and captures in runtime storage; calls use `MethodHandle.invokeExact` with the exact scalarised descriptor; reload retargets slots; non-escaping lambdas are never created. Host adapters live in their own unit loader and call through VM call sites (5.5). Type table in 3.5 updated. |
| B2 | Compiler-runtime list was class-level, so `Object.getClass`, `Class.forName` or `Lookup` methods would pass the sandbox test; list incomplete (`CallSite`, catch types, `MethodHandle`). | DESIGN 5.4 rewritten as a member-level allowlist (types allowed in descriptors, members allowed as references, each with owner/name/descriptor); the check covers class entries, member references and all descriptors including bootstrap entries; declared classes checked against exposed members (M3). M0 design lists its exact initial members and adds a Java test with hand-built escaping class files. |

### Should fix

| #   | Finding | Resolution |
|-----|---------|------------|
| S1  | Restore and reload would re-run initialisers. | LANGUAGE 2 and DESIGN 5.13: top-level statements run only on first install; per-variable initialiser methods; only new variables are initialised; `on` handlers are code, rebound on reload/restore. |
| S2  | Strings created outside runtime allocation points (`String.concat`, `StringConcatFactory`). | All string creation goes through runtime helpers (`Strings.concat` from M0, an interpolation helper in M1) that check caps before allocating (DESIGN 5.7, M0 design 4.1). |
| S3  | Stack-map generation needs a class hierarchy resolver for host classes. | DESIGN 3.5: resolver built from declared and runtime `Class` objects, for build and verify; M0 design 4.1 and 5.3. |
| S4  | Off-thread compile had no view of VM definitions. | DESIGN 5.11: immutable definitions snapshot taken on the VM thread, passed to `engine.compile`, re-validated at install. |
| S5  | Cache keys unsound across VMs. | DESIGN 5.1/5.2/5.10: keys include resolved dependency signatures; units carry a symbolic linkage list resolved per VM at install, so bytes are VM-independent. |
| S6  | Module variables could be read before initialisation through functions. | LANGUAGE 2: conservative compile-time check over the module call graph (calls and function values taken in the initialiser); cells start with neutral non-null values (DESIGN 5.2). |
| S7  | Copy-on-write underspecified. | DESIGN 4.2: share count incremented on stores and captures, not on argument passing; copy on mutation through a shared place; never incorrect, at most one unnecessary copy. LANGUAGE 9.4: arrays, lists and maps are values. Host-owned arrays are a non-assignable binding (LANGUAGE 9.6). |
| S8  | `for var` mutation check too late. | DESIGN 4.3: iteration count on the list; length-changing operations trap before changing anything; counts reset when a call unwinds. |
| S9  | No array type despite "arrays of structs". | LANGUAGE 9.1: `Array<T>`, fixed-length, the struct array; lists are the growable sequence. |
| S10 | Grammar gaps (construction restriction, patterns, places, `self`, `export global`, Java enum constants, undeclared sealed subclasses). | LANGUAGE 16 rewritten with `head-expression` restriction, `pattern`, `place`, `if-expression`, `method`, `field-initialiser`, `path`, operator `self` in either position, `export-modifier`; LANGUAGE 8.2/8.3 add Java enum constant patterns and the undeclared-permitted-subclass rule. |
| S11 | `SwitchPoint` for transactions causes deoptimisation storms. | DESIGN 5.6: plan of record is logging variants compiled on first transactional use; M8 measures against a VM-field branch. |
| S12 | Positional lambda and coroutine identity rebinds silently. | DESIGN 5.12: identity includes a structural fingerprint; defined binding rules (exact, unique signature match with host notification, else error or host hook); coroutines refuse to resume on fingerprint mismatch unless a host hook decides. |
| S13 | Folded constants not tracked by redefinition. | LANGUAGE 5.2 and DESIGN 5.9: a constant's value is part of its signature; dependants invalidated or recompiled. |
| S14 | Test syntax cannot express multi-module tests or embedded newlines. | M0 design 5.2: `// module: name` sections (implemented in M0), output split at `\n`, `expect escaped:` for control characters. |
| S15 | Null from Java, catching `Throwable`, stack overflow. | LANGUAGE 10 and DESIGN 5.6/5.7: non-null Java results are null-checked at the call (`java returned null` trap); only `Exception` is caught, per Java call; `StackOverflowError` maps to the call-depth trap as a fallback; conservative default depth. |

### Minor

| #  | Finding | Resolution |
|----|---------|------------|
| 1  | Postfix `?` undefined; `string?` vs "Java class `T`". | `?` removed from the operator table; LANGUAGE 4.1 defines `T?` for Java classes and `string?`, both arising only from Java. |
| 2  | Diagnostic code mismatch (E0301 vs E0202). | DESIGN 3.6 example uses E0202. |
| 3  | CI trigger inconsistency. | DESIGN 1.1: push to `main` and pull requests, as json. |
| 4  | Runner matching details (multiset, word boundary, CRLF, trailing whitespace, error line). | M0 design 5.2 specifies all of them. |
| 5  | `${` in M0 strings. | Unescaped `${` is a compile error until M1 (LANGUAGE 3.3, M0 diagnostics). |
| 6  | `-2147483648` rule. | LANGUAGE 3.3: negative-literal rule with examples. |
| 7  | Module name vs source name; no module in stack frames. | M0 design 3: module name derived from the source name; `ScriptStackFrame` and `ScriptTrap` carry the module name. |
| 8  | `==` undefined for some types. | LANGUAGE 6.3 and 5.4: collections element-wise, Java references by identity, function values and handles have none. |
| 9  | Order used by `f32` range patterns. | LANGUAGE 8.2: IEEE comparisons; `-0.0` is in `0.0..1.0`; NaN never matches. |
| 10 | JVM limits. | DESIGN 3.5: diagnostics for parameter slots; initialisers and decision trees split into methods. |
| 11 | Java primitive conversions on non-script types. | LANGUAGE 10: result-only and argument-only conversion forms. |
| 12 | Unspecified types/mechanisms (subscription, coroutine handle, event payloads, VM-size accounting, generics, arrays, per-layout collection ops). | LANGUAGE 4.1/12/13 add `Subscription` and `Coroutine`, event payload declaration; DESIGN 5.7 VM-size running total; LANGUAGE 10 generics and Java arrays; DESIGN 4.2 and LANGUAGE 9.2 per-layout collection operations with inlined lambdas. |

## Design review, round 2

Reviewer: a new fresh-context agent, given the same documents plus this record (to know what was raised, verifying
resolutions against the documents). It confirmed both round-1 blockers resolved, and checked empirically that the
verifier loads an undeclared Java return type through the unit loader, and that `-Xlint:all -Werror` rejects a `List`
field in an exception class. Verdict: **0 blockers**, 6 should fix, 9 minor. **The design phase passes.** All findings
were addressed before moving on:

### Should fix

| # | Finding | Resolution |
|---|---------|------------|
| 1 | Descriptor and loader rules made opaque values and nearest-supertype views impossible. | DESIGN 5.4 "Boundary types": types from exposed members' signatures may appear in class entries and in descriptors of exposed-member references, never as member owners; members mentioning reflection types are never exposed; `checkcast` to the nearest declared supertype after such calls. DESIGN 5.3: the unit loader also resolves boundary types. |
| 2 | Copy-on-write broke value semantics (arguments from reachable places, nested collections, stores during `for var`). | DESIGN 4.2: share count raised for the duration of a call when the argument comes from a place the callee can reach; copying storage raises inner collections' counts; storing a collection under `for var` iteration copies eagerly. |
| 3 | Caches missed new shadowing definitions. | DESIGN 5.1: two-step cache lookup; positive and negative dependencies validated against the definitions snapshot. |
| 4 | VM-size cap was a monotonic total. | DESIGN 5.7: per-cell and per-collection accounted sizes, replaced on overwrite; total follows live state (may overestimate). |
| 5 | Nested host → script → Java → script calls undefined. | DESIGN 5.6 "Nested entries": traps cross Java boundaries unchanged; unwinding rule; shared budget, depth and transaction; `E` of mapped exceptions is the declared class or `string`. |
| 6 | Initialisation guarantee overstated. | DESIGN 5.2: all-or-nothing installation (a trapping initialiser leaves the module uninstalled, registrations removed); neutral values for primitive and string cells, `null` for other reference cells, unobservable by the two rules. |
| 7 | Runner rules contradictory for files with errors. | M0 design 5.2: `expect:` allowed before the first expected error, only `expect trap` forbidden. |

### Minor

| # | Finding | Resolution |
|---|---------|------------|
| 1 | Stale text (capture records, class data). | DESIGN 3.4 and 4.1 updated. |
| 2 | Broken cross-references. | LANGUAGE 5.3, 7 and 9.6 fixed. |
| 3 | Loader name, generic types list, constant redefinition wording. | Loader `script:<module name>` everywhere; `Array` listed; LANGUAGE 5.2 aligned with DESIGN 5.9 (a signature change). |
| 4 | `f32` exhaustiveness through ranges impossible. | LANGUAGE 8.3: `f32` always needs a wildcard or binding arm. |
| 5 | File names as module names. | M0 design 5.2: lower-camel-case file names enforced by the runner; source name is the path relative to the suite root; keywords rejected as module names. |
| 6 | Negative-literal range check needs parser context. | M0 design 2.1: the lexer bounds literals at 2147483648, the parser reports the out-of-range case. |
| 7 | Allowlist gaps (arrays, `Object.<init>`, bootstrap-only types, adapter interfaces). | DESIGN 5.4 updated for each. |
| 8 | Exception classes under `-Xlint:all -Werror`. | M0 design 3: `private final transient` fields and `serialVersionUID`. |
| 9 | Smaller points: JSpecify at run time, `start` statements, benchmark/example module names, save table order and Java identity, transactions and Java writes, nested lambda identity, quaternions and matrices. | LANGUAGE 10 (annotations read by name), 7 (`start` statement), 14.4 (quaternions included, matrices not, with reasons); DESIGN 1.4 (`script-benchmarks`, `script-examples`, skip properties, reading of "two artifacts"), 5.13 (table order, Java objects written once by index), 5.6 (Java writes not undone), 5.12 (nested lambda identity). |

## Plan review, round 1

Reviewer: fresh-context agent, given the brief, the approved design, LANGUAGE.md, DESIGN.md and the plan. It checked
by experiment (throwaway projects inheriting the parent) that Surefire ignores a `@TestFactory` in a class not named
like a test, that Error Prone warnings fail the build, that javac rejects an exported package with only
`package-info`, and that test-only packages work on the module path. Verdict: 1 blocker, 12 should fix, 13 minor.

| # | Finding | Resolution (plan.md unless noted) |
|---|---------|-----------------------------------|
| B1 | `ScriptTestSuite` would never be run by Surefire. | Runner class `ScriptSuiteTest`; `ScriptSuiteCoverageTest` guards the suite; design 5.1 and DESIGN 6 renamed. |
| S1 | No cascade rules, so lexical tests would see extra errors. | Step 3 and 4 cascade rules (error tokens, statement skipping, E0206/E0207), each tested. |
| S2 | Trap lines for operators on continuation lines. | Operator spans in syntax and bound tree; line entries around `i32` `/` and `%`; `EmitterTest` and two trap scripts. |
| S3 | Runner had no way into the installation path. | Internal `VmRuntime` used by `Vm` and by the runner. |
| S4 | `ScriptTrap` construction undecided. | Package-private constructors reached through `internal.ApiAccess` registered by `Engine`; eager stack trace. |
| S5 | Allowlist wording contradicted the design. | Exact M0 types and members listed; `Traps` package-private. |
| S6 | Sandbox test exercised only class-level escapes. | Member, descriptor, bootstrap, condy and own-member cases added, with positive cases. |
| S7 | No E0101 test; no coverage check. | E0101 files; codes noted per file; `ScriptSuiteCoverageTest` checks codes against `DiagnosticCode` and `docs/DIAGNOSTICS.md`, and trap kinds. |
| S8 | Runner rules untested; line splitting undefined. | Runner unit tests for every rule; `split("\n", -1)`; design 5.2 states the empty-line cases. |
| S9 | `1.` vs `0..5`; no `_` token. | Lexer rules for `.` after digits; `UNDERSCORE` token; tests. |
| S10 | Risk table missed Error Prone, `TrailingComment`, void return count, test-code Checkstyle. | Risks updated; emitter comments on their own lines. |
| S11 | Javadoc lint only at release. | `./mvnw javadoc:javadoc` in steps 5–6 and a CI step. |
| S12 | Nothing proves state is per VM. | Two-VM test in step 5b. |
| Minor 1 | Step 1 conditional on empty package. | Step 1 adds `PrintSink`. |
| Minor 2 | Step 5 too large. | Split into 5a and 5b. |
| Minor 3 | `Diagnostic.toString()`, exception message. | Specified in step 5a and tested. |
| Minor 4 | Position of "expected" errors. | End of previous token. |
| Minor 5 | Message details (`found %s`, unit name, E0001 forms). | Specified in steps 2–4. |
| Minor 6 | Edge-case tests. | Added to the suite list (malformed numbers, float edges, `i32.min % -1`, mixed levels, nesting comments, trailing comma, bare `;`, unit operands, unicode escapes, later operators, short-circuit via division, module and frame cases, class shape, loader name, cross-unit refusal). |
| Minor 7 | Names differ from design. | Design 4 aligned (`ModuleClassEmitter`, `RuntimeReferences`). |
| Minor 8 | `Long` marker hack. | Integer literals always carry a `Long` value; invalid literals become `BAD_TOKEN`. |
| Minor 9 | Class-file version. | Pinned to Java 25 class files. |
| Minor 10 | `package-info` everywhere. | Stated at the top of the plan. |
| Minor 11 | No `mvn` for the wrapper. | Generated with json's `./mvnw`. |
| Minor 12 | Final clean check and CI. | Final check from a fresh clone; CI not runnable from here, reported. |
| Minor 13 | Duplicate module names. | `IllegalStateException` in `Vm.load`; duplicate sections are a test error (design 3, 5.2). |

## Plan review, round 2

Reviewer: a new fresh-context agent, given the same documents plus this record. It confirmed the round-1 blocker
resolved and checked by experiment that Surefire adds `--add-reads be.imgn.script=ALL-UNNAMED` and opens test
packages, that `ImmutableEnumChecker` rejects enums holding a `ScriptType`, and that `javadoc:javadoc` needs a compiled
`module-info`. Verdict: **0 blockers**, 4 should fix, 12 minor. **The plan phase passes.** All findings are addressed in
plan.md, section "Amendments from the plan review, round 2":

| # | Finding | Amendment |
|---|---------|-----------|
| S1 | Surefire's flags hide JPMS mistakes in the installer. | 1: `IsolatedLayerTest` in a fresh `ModuleLayer`; no tests in the support package. |
| S2 | Enums holding `ScriptType` fail Error Prone. | 2: operator signatures as records in `OperatorTable`. |
| S3 | Document updates for new normative rules not planned. | 3: listed per document. |
| S4 | All-or-nothing installation not planned. | 4: name recorded after `$initialize`; two `VmTest` cases. |
| Minor 1 | Cascade rules incomplete. | 5: general rule, three tests. |
| Minor 2 | Wrong expected code for `&`. | 6: E0102. |
| Minor 3 | Edge-case gaps. | 7: eight more script tests and one `VmTest` case. |
| Minor 4 | Diagnostics under `print/`. | 8: `names/` and `syntax/`. |
| Minor 5 | Discovery robustness. | 9: system properties, unknown files fail, warnings counted, no hard-coded list. |
| Minor 6 | Javadoc timing. | 10: `verify javadoc:javadoc` from step 1. |
| Minor 7 | `ApiAccess` holder and initialisation. | 11. |
| Minor 8 | Cyclomatic complexity of operator switches. | 12: table-driven. |
| Minor 9 | Risk table accuracy. | 13. |
| Minor 10 | Locale in formatting. | 14. |
| Minor 11 | Missing `;` swallows a statement. | 15. |
| Minor 12 | `@since`, tracker updates, public class. | 16. |

## Implementation review, round 1

Reviewer: fresh-context agent, given the brief, the milestone records, the documents and the code. It built the branch
from a clean clone (`./mvnw -B verify javadoc:javadoc`: 336 tests passing, no warnings, nothing suppressed besides one
documented test-only `NullAway` suppression) and probed claims with throwaway harnesses. Verdict: **0 blockers**, 6
should fix, 10 minor. **The implementation review passes.** All findings were addressed (commits after `c6ea950`); the
build then ran 367 tests, 163 of them script files.

### Should fix

| # | Finding | Resolution |
|---|---------|------------|
| S1 | Hostile or large scripts (deep nesting, long operator chains, 20,000 statements, a 70 KB string literal) crashed the compiler with `StackOverflowError` or `IllegalArgumentException`. | Expression depth limit of 256 levels (E0105, counting nesting, prefix operators and operator chains); string literals over 65535 bytes of modified UTF-8 rejected (E0010); initialiser split into parts by `ModuleSizeCheck`, with E0209 for statements or modules that cannot fit and a safety net in `Compiler`. `CompilerLimitsTest` covers each case with generated sources, including 20,000 statements running in order; two script tests cover E0105. |
| S2 | The sandbox audit let through `ldc` of a class, references to inherited `Object` methods through the class's own name, and listed members invoked with the wrong opcode. | All three rejected, plus fields, `<clinit>` and native methods; `SandboxAuditTest` has a case for each. |
| S3 | An unterminated string hid the errors of the next line. | The parser resumes on the next line after an unterminated string (the lexer marks such tokens); `diagnostics/unterminatedStringDoesNotHideNextLine.script` and a `ParserTest` case. |
| S4 | The planned line-number restoration was missing and the plan was not updated. | Lines are now marked before every call as well as every trapping operation; `EmitterTest` checks the `print` call's line; plan amended. |
| S5 | `-1(2)` folded the minus into the literal before the call. | No folding when `(` follows the literal; `calls/callingANegativeLiteral.script` and a `ParserTest` case. |
| S6 | Line terminators differed between `SourceText`, comments and strings. | A lone `\r` ends a line everywhere (LANGUAGE.md 3.1); `SourceTextTest` case. |

### Minor

| # | Finding | Resolution |
|---|---------|------------|
| 1 | Unused `newCompilationException` factory method. | Removed. |
| 2 | Documents disagreeing with the code (module name source, grammar of calls). | design.md and LANGUAGE.md 16.1 fixed. |
| 3 | Exception lists `null` after Java deserialization. | Accessors return an empty list then; documented. |
| 4 | `moduleName()` returns `""` without a script frame, undocumented. | Documented. |
| 5 | Edge cases without script tests. | Added: unicode escape boundaries, float maximum and just out of range, hexadecimal leading zeros, 32-bit binary, bare `2147483648`, non-ASCII letter, empty block comment, comment at end of file, `!` versus `==`. CRLF and lone CR handling stay in Java tests (the runner reads files by line). |
| 6 | Call tests under `print/`. | Moved to `calls/`. |
| 7 | `IsolatedLayerTest` did not check the stack trace. | It now checks the module name and script stack trace in the fresh layer. |
| 8 | Directive detection with `//` inside a string. | Documented in the suite README. |
| 9 | Owner conventions (`Optional` parameter, doc comment and document line lengths, bare precedence number). | Fixed; documents reflowed to 120 columns; `LOWEST_PRECEDENCE`. |
| 10 | No comparison test for a trap on the wrong line or with the wrong description. | Two `OutcomeComparisonTest` cases. |
