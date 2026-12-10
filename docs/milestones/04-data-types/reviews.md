# Milestone 4: reviews

## Design review, round 1

Reviewers: two fresh-context agents, given the brief, the design, the language reference, the design documents, the
milestone-3 documents and the code. Reviewer R covered representation, code generation, the runtime and the host API;
reviewer L the language. Each finding was checked against the code before it was accepted (`EngineDefinitions` and
`HostCallShapes` for R-B1, `JavaEmitter.emitNew` and `ExpressionEmitter.emitStringArray` for R-S1,
`IfConditionBinder.bindResultMatch` and `JavaTypes.callType` for L-B1, the listed test scripts for L-S10). Verdict:
**3 blockers**, 16 should fix, 21 minor. All findings are addressed in design.md, except the two rejected below.

| #     | Finding | Resolution |
|-------|---------|------------|
| R-B1  | An engine-level host function returning a struct sits behind one `ConstantCallSite` shared by every VM, so writing the calling VM's registers from its adapter races across threads. | 8.2: host functions (and Java members) never use the registers: their call-site type is the Java type with its records, generated code builds argument records before the `invokedynamic` and takes the result record apart after it, as for a Java method. No VM state is involved, so the shared call site is correct; pre-linking erases records as M3 erases declared classes. 7.4 states that nothing on the Java side touches the registers. |
| L-B1  | 4.3 made `Ok(x)` match only non-null values, silently changing M3's `if let Ok(x)` on a nullable mapped result. | 4.3: one rule, "the scrutinee is tested for `null`; what it contains is not": `_` and names at the top of a pattern on a `T?` match non-null only; inside `Ok`, `Err`, `Some`, variants and structs they match `null` too and bind `T?`. Both M3 forms keep their meaning; 13.3 states no M3 script changes its result; a fixture and test cover `Ok(x)` on `null`. |
| L-B2  | Exhaustiveness over a non-abstract sealed class ignored its own instances, so a plain `Shape` failed a `checkcast`. | 4.6: a non-abstract sealed class contributes its own instances as a constructor (witness `Shape _`); only interfaces and abstract classes expand to their permitted subclasses; 7.7's no-default rule uses this complete set; fixture `Token` and tests. |
| R-S1  | Spilling missed the values the emitter pushes before operands (`new`/`dup`, string arrays), reversed receiver order, and called cell loads pure. | 7.5: the spilling algorithm over the bound tree (`spill`, `spillOperands`), the definition of pure (only the cell object, never a value), the list of emitter sites that push before their operands, and a correctness sketch for empty stacks and left-to-right order; `SpillingTest`. |
| R-S2  | Module, global and Java field places are not pure across a call, and a scalar call operand could run once per component. | 7.5 rule 1: struct operands that are not immutable locals, and scalar operands that are not pure, are stored into hidden locals left to right before component-wise expansion. |
| R-S3  | Host code (accessors, constructors) could run between register writes and reads in boundary adapters, or between two cell writes of a global. | 7.4 states the invariant (no code between a write and its reads); 8.3 replaces host-side adapters by generated bridges that call accessors first and read registers before constructing; struct-typed globals are not in M4 (8.3). `ReturnRegistersTest` covers a re-entrant accessor. |
| R-S4  | Boundary rules for sum types, `Option`/`Result` and untyped snippets were undefined. | 8.3: exported functions with sum types, `Option`, `Result`, script structs or unmapped structs are callable from scripts only (`IllegalArgumentException` at `vm.function`/`vm.call`); untyped snippets return the primary record, other struct or sum type values are E0279. |
| R-S5  | Method-handle record adapters would spin `LambdaForm`s on first use, possibly deep in a recursion. | 8.2, 8.3, 10.4: no record adapter is a method-handle combinator any more (generated code and bridges over M2/M3 entries with erased shapes); `WarmUpCoverageTest` extends to host functions with records, bridges and struct snippets first called deep in a recursion. |
| R-S6  | The benchmarks could not detect reference-register, `Result`, type-pattern costs, and had no thresholds. | 15: a table of benchmarks with Java baselines and numeric thresholds, adding reference registers, mapped-call `Result` on both paths, and type patterns against `instanceof`. |
| L-S1  | 3.2 and 3.4 disagreed on how `Some` is typed. | 3.4: `Some` takes the expected type when there is one, its argument's type otherwise. |
| L-S2  | `==` operands gave no expected type (`target == None` failed with a misleading hint). | 3.4: each operand of `==`/`!=` is an expected-type position for the other; E0262 reworded. |
| L-S3  | Struct, vector, `Option` and sum type defaults and constants were impossible. | 1.8: constant expressions extend to constructions, vector constructors, variants, `None`/`Some`/`Ok`/`Err` of constants and fields of constant structs, folded per scalar. |
| L-S4  | Usefulness was undefined for overlapping class patterns, and the user's `_` was conflated with the algorithm's wildcard. | 4.6: specialisation by a class (supertypes as wildcards, overlapping kept, provably disjoint dropped), the complete set of a sealed hierarchy, and the exhaustiveness query with a true wildcard. |
| L-S5  | Misspelled or field-carrying variants and Java enum constants silently became bindings. | 4.2: an identifier naming any variant of the expected type is never a binding (E0278 for the wrong form); `Some`/`None`/`Ok`/`Err` are never bindings; W0005 extends to constants of the expected Java enum. |
| L-S6  | E0248 caught only expression statements. | 3.3: E0248 wherever a `Result` is discarded (statement arms and branches, discarded block values). |
| L-S7  | The complexity budget was per `match` and unweighted. | 4.6: steps weighted by matrix size, 1,000,000 per `match` and 10,000,000 per module, shared with decision trees. |
| L-S8  | An annotated `@Nullable` record became a non-null struct that trapped on `null`. | 8.2: a record in a position that may be `null` is `Option<S>`; a plain `S` is accepted going to Java; `null` in a non-null position traps. One rule for members, fields and record components (with R-m6). |
| L-S9  | `Result<unit, E>` had no spelling. | 3.7: `()` as a type argument, its value written `Ok()`; the brief's "cannot afford" example is shown. |
| L-S10 | The list of changing test scripts was incomplete or inaccurate. | 13.3: rewritten after reading each script, with the exact outcome per line group, the comment-only changes, and the scripts checked unchanged. E0210 keeps M3's wording, so two listed files do not change. |
| R-m1  | Binary operators on a 128-scalar type exceed 255 slots; method-handle invokers allow 253. | 1.7: 127 scalars per type (126 registers per kind); bridges take records, so host-side arity is unchanged; 17 notes M6's 253-slot limit for function values. |
| R-m2  | Stale reference registers after a dropped result or a trap. | 7.4: by construction no instruction lies between a write and its reads; discarded results and bridges take their references. |
| R-m3  | Accessors of a record result inside a mapped call's range would turn their exceptions into `Err`. | 7.8: the mapped range is the invoke only; accessor calls follow `Le` with their own trapping handlers. |
| R-m4  | The audit does not constrain register indexes. | **Rejected.** Registers belong to one VM and hold only that VM's script values, so a wrong index grants no capability across the sandbox; every generated class comes from the compiler, which emits only constant indexes below the limit (tested by `ReturnRegistersTest` and the bytecode tests). |
| R-m5  | 8 bytes per register transfer underestimates. | 7.11: 16 bytes. |
| R-m6  | Null records at the host entry and `@Nullable` components were inconsistent. | 8.2, 8.3: `NullPointerException` naming the argument at the entry (M3); nullable components are `Option<S>` fields; non-null `String` and class components get `checkReturned`. |
| R-m7  | Cells as identity fail for sum types across a reload. | 7.1, 7.6, 17: layouts (variant names per tag, slot per field) recorded in the compilation result; M7 matches by names. |
| R-m8  | A coroutine callee that suspends cannot return a struct through registers. | 17: such results go through the frame object. |
| R-m9  | `ReturnRegisters` as a record; `dot` notation; "provably disjoint" undefined. | `dot` written per size and disjointness defined (6.2, 7.7). The record is **rejected**: Error Prone's `ArrayRecordComponent` flags array components, which the build may not suppress; 15 measures the bounds checks (16). |
| L-m1–m12 | Numeric constants in patterns; `>`-token splitting; `Option<T?>` and nullable fields under 4.3; arm and guard grammar; names of types, locals and Java fields through `let` structs; diagnostic wording; variant limit; `quat` text form and `length()`; language 5.3; struct map keys; test gaps. | 4.2 (built-in numeric constants), 1.1 (split `>>`, `>=`, `>>=`, `>>>`, `>>>=`), 3.1 and 4.3 (same rule), 4.1, 1.1 and 1.4, 11 (E0234, E0277, E0270, E0112/E0113 reworded; E0110 keeps E0106's wording for consistency), 1.7 (256 variants), 6.1, 18 (5.3), 17 (identity-rule keys in M5), 13.2. |

## Design review, round 2

Reviewers: two new fresh-context agents, given the same documents plus the round-1 record; reviewer L2 covered the
language, reviewer R2 representation, the runtime and the host API. The null rule of 4.3 holds: no M3 script in
`java/iflet`, `java/results` or the nullability scripts changes its run-time result. Round-1 resolutions hold, some in
part (L-S3, L-S4, L-S7, L-S9, L-S10, R-S1, R-S6, R-m2), completed by the findings below. Each finding was checked
against the code before it was accepted (`BoundStatement.If` and `Loop` for R2-S1, `SnippetKey` and
`ExpectedResult.Exactly` for R2-S2, `GlobalVariable` and design 5.9 for R2-S4, `HostCallAdapter` for R2-m7, the listed
test scripts for L2-S4 and L2-S6). Verdict: **0 blockers**, 11 should fix, 16 minor. **The design phase passes.** All
findings are addressed in design.md; none is rejected.

| #      | Finding | Resolution |
|--------|---------|------------|
| L2-S1  | Specialising by a class was underdefined and did not terminate on open classes. | 4.6: a class column is split into cells (the named subtypes of `D` closed under sealed expansion, each minus its named proper subtypes; empty cells of fully covered sealed abstract types dropped); a type pattern covers, is disjoint from or may match a cell; may-match rows never count as covering (sound exhaustiveness, no false W0004). Worked example with an open class and an interface; sealed interface, concrete sealed class, nullable and opaque columns stated. |
| L2-S2  | Alternatives were expanded into rows before anything was charged (2^100 rows). | 4.6: nested alternatives expand lazily when they reach the head column, and every expansion is charged; the decision-tree builder charges the same way. |
| L2-S3  | Constants could cycle through field defaults; `null` was not allowed in constant constructions. | 1.8: defaults may use any top-level constant; constants and defaults are folded on demand and a cycle is the new E0281, once per cycle; `null` is a constant initialiser of a nullable field in a constant construction. |
| L2-S4  | `()` left cases open, and diagnostics spelled the type `unit`. | 3.7 decides each case: `Ok()` against `Result<i32, _>` is E0210, `Some()` alone is `Option<()>`, `()` has `==`, a void call stays E0213 as an argument, names in `()` positions are a generalised E0256. Diagnostics spell `()`; 13.3 lists `callingAUnitValue`, `printUnitValue`, `okOfVoid` and `CheckerTest`. |
| L2-S5  | E0248 and `match` statements: arm values, constructions as statements, non-call wording. | 3.3, 4.4: chapter 7's statement rule applies to every discarded value, arm and branch bodies included, so non-calls (constructions too) are E0206; E0248 is then always a call of type `Result`, named as such; values merely containing a `Result` are not reported. |
| L2-S6  | The list of changing scripts was still incomplete. | 13.3: adds `unknownStringMember` (now `lastIndexOf`), `ifLetSyntaxErrors` (exact new errors and positions), `okOfVoid`, the `()` spelling files, the header comments, W0006 on stores; an erroneous pattern gets no W0004 (4.2), so `a \| b` stays one error. 1.2 states the pattern-side `path {` case. |
| R2-S1  | Spilling ignored conditionally evaluated positions. | 7.5: evaluation points (later `if` conditions, the right operand of `&&`/`\|\|`, branch and arm bodies, guards, loop conditions), each with its own statement list; split `else if` chains, loops rewritten as `loop { P; if !c break; body }`, guard blocks kept at their leaf; value blocks never cross an evaluation point; the proof sketch covers "same evaluations"; examples and `SpillingTest` cases per point. |
| R2-S2  | The snippet cache collided on two records mapped to one struct. | 8.3: `ExpectedResult` gains a `Record(struct, record class)` case, so the record class is in the `SnippetKey` and the slot's method type; tested with one text and two records. |
| R2-S3  | Benchmark baselines copied the register convention and had no noise rule. | 15: baselines are idiomatic Java 25 (records scalarised by the JIT, `Optional`, sealed interfaces with pattern `switch`); rows added for non-inlined calls, a 24-scalar struct, struct module variables and the `f$host` bridge; a noise rule (3 forks, 99.9% intervals taken in the script's favour, rerun with 5 forks when wide; 0 B/op below 0.5). |
| R2-S4  | Struct-typed host globals were cut with no plan. | Built in M4 (orchestrator decision), 8.3: per-scalar cells in the VM, a per-definition bridge unit with `get$host` (read all cells, then construct) and `set$host` (all accessors, then write), `GlobalVariable.get`/`set`, read-only variables, redefinition by `ScriptType` (record class) and read-only flag, unloading on retirement, fixed-shape proxies pre-linked by warm-up; `GlobalStructVariableTest`, `java/globals/`. |
| R2-S5  | The register invariant was not a constraint on later milestones. | 7.4 and 17: no combinator, instrumentation or call-site wrapper may run code after a struct-returning target returns and before the caller's reads; stated for M6, M8 and M9, and in `docs/design/04-data-layout.md` 4.1 (18). |
| L2-m1–m9 | Opaque field types; E0275 admissibility; bare class names binding; vector positional patterns; expected types for Java overloads, operators and branches, E0262 hint; budget details for later matches and `if let`; patterns on `T?`; test gaps; unread `Result` locals. | 1.1, 1.6, 4.6 (opaque types are never field types; class-column row); 4.2 (E0275 if and only if provably disjoint; W0005 for type names; `vec2(0.0, y)` is E0278); 3.4 (one overload set rule for Java arguments, no expected type for operators, branch invariance stated, E0262 reworded); 4.6 (one E0276 per match plus one per module, applies to `if let`, unit defined); 3.1; 13.2; 3.3 and 11 (W0006, the next free warning code, with script tests). |
| R2-m6–m12 | Stale references after `StackOverflowError`; nested null records; M6 fit of bridges; primary-record order; bridges in size estimates; struct records in sealed hierarchies; logical layouts for M5. | 7.4 (callers read every register; host entries call `ReturnRegisters.clearReferences()`); 8.2 (`checkReturned` on nested records, `HostCallAdapter` extended to records); 8.3 and 17 (host and script call sites); 8.3 and 12 (`mapRecord` Javadoc, design 5.5); 7.11; 8.4 and 4.6 (counted as not declared); 17 (layouts recorded per field). |

## Plan review, round 1

Reviewers: two fresh-context agents, given the brief, design.md, plan.md at `da06c9b` and the code; reviewer A covered
the global sections and steps 1–17, reviewer B steps 18–31 (numbers of that version). Both checked the plan against
the code. Verdict: **2 blockers**, 22 should fix (A: 9, B: 13), 17 minor (A: 7, B: 10). Each finding was checked
against the code before it was resolved (`ExpressionBinder.rejectUnmatchedResult` and `MappedCalls.memberOf` for A-S1,
`IfConditionBinder.bindLet` for A-S2, `PatternParser` and `ParserTest` for A-S3, `Signature` and `GlobalState` for
B-S2 and B-S4, `ApiAccess` and `WarmUpTarget` for B-S3, `HostTypes.requireValue` and `HostCalls.withNullChecks` for
B-S6, the suite README's `any` rule for B-S7). All findings are addressed in plan.md, the blocker A-B2 also in
design.md (7.5 rule 7); none is rejected. The plan was renumbered: the splits make 39 steps (31 before); the
numbers below are those of the new plan.

| #    | Finding | Resolution |
|------|---------|------------|
| A-B1 | E0279 could not have a script test where it was introduced: a snippet cannot call an exported function nor name a module type. | E0279 moves to step 8, where `Some(1)` is the first compound snippet value (`snippets/optionSnippetValue`); refinement 4 and "Interim rules" say so. |
| A-B2 | No lowering rule for `if`, block or `match` values of compound types. | Design 7.5 gains rule 7 (spilling becomes rule 8): hidden result locals declared with neutral values before the node, a whole-value assignment at the end of each branch or arm that completes normally, none in a `never` one, the node made a statement inside a value block; spilling treats that value block like any other, so each assignment stays in its branch's evaluation point. Plan: step 5 (`if` and blocks, with `structs/ifValue`, `blockValue` and others), step 16 (`match`, `LoweredMatch`, with `enums/matchProducesVariant` and `options/ifValueReturned`), and tests in steps 7 and 8. |
| A-S1 | E0248 was not narrowed when script `Result` values appeared. | Step 8: `rejectUnmatchedResult` reports only mapped calls, through `MappedCalls.isMappedCall` before `memberOf`; step 21 narrows to discards. "Interim rules" row. |
| A-S2 | `bindingPatternOnResult` contradicted itself; M3's forms were defined by syntax; `NonNullMatch` was outside the analysis. | M3's forms defined by meaning in "Interim rules"; a name or `_` over a mapped call keeps E0210 until step 13, then is a `PatternMatch` reported as E0247; `Ok(x)` over a stored `Result` is never `ResultMatch`; step 13's E0247 covers `NonNullMatch` and `ResultMatch`. |
| A-S3 | `structuralPatternNotYet` was never removed; E0246's move to the binder was unstated. | Step 10 moves E0246 from `PatternParser` to the binder and moves `ParserTest`'s cases to `CheckerTest`; step 12 deletes `structuralPatternNotYet`. |
| A-S4 | Where analysis results and trees are stored, and in which order, was unspecified. | Pipeline section and step 13: an identity-keyed `PatternResults` side table in `BoundModule` and `BoundSnippet`, matches visited in source-offset order with `BoundTreeWalker`; step 15 adds the trees to it. |
| A-S5 | Refinement 7 needed `null \| Hero _` to collapse to the true wildcard and per-alternative W0004. | Refinement 7 and step 13 state both; `UsefulnessTest` cases in steps 13 (`true \| false \| true`) and 14 (`null \| Hero _`); script `match/nullOrTypeCovers`. |
| A-S6 | The lowering pipeline order was inconsistent around materialisation. | New "Pipeline" section with the order binding, pattern analysis, trees, lowering (scalar expansion, match lowering, materialisation), spilling, emission; steps 19–21 follow it: materialisation produces `MaterialisedCall` in a value block, and the Spiller moves it out. |
| A-S7 | Steps 8, 9, 11 and 13 (old numbers) were too large. | Split into steps 8 and 9 (types, `Some`, `()`, `never`; then expected types for `None`, `Ok`, `Err`, which keeps the expected-type refactor in one step), 10 and 11 (syntax; binding), 13 and 14 (usefulness; class cells and fixtures), 16 and 17 (script types and `if let`; Java types and enums). |
| A-S8 | The host-call rejection covered only structs. | Step 4 tests by layout (any compound type) and names `HostCallsTest`; steps 7 and 8 add sum type and `Option` cases. |
| A-S9 | E0247's interim rule for general patterns was unspecified. | "Interim rules": M3's rule applies to form (a) only until step 12; general patterns get no refutability check before step 13. |
| A-M1 | Field defaults had no binding order relative to constants. | Step 3: defaults are bound right after `bindTopLevelConstants`; step 6 replaces this with on-demand folding. |
| A-M2 | `match` must carry the stack flag (E0249) to arms and guards. | Step 10: `MatchExpression` is a `ControlExpression`; step 11 adds `match/ifLetInMatchArmOperand` (E0249), which runs from step 19. |
| A-M3 | `never` arms in `Completion` and the invariant test; `if let` inside an `else if` chain. | Step 8 (`LoweringInvariantTest` with a `never` branch), step 16 (`Completion` and the walker learn `LoweredMatch`; the rest of the chain is the `otherwise`, `iflet/ifLetInElseIfChain`). |
| A-M4 | Pattern analysis must run on modules with other errors. | Pipeline section and step 13 state it; `CheckerTest` case. |
| A-M5 | The wider E0206 rule could change valid M3 scripts. | Step 21: the agent first lists the suite files concerned and adapts them, or records an amendment. |
| A-M6 | The new `clearReferences` handler and the warm-up. | Step 1: the existing trapping warm-up paths exercise it; `WarmUpCoverageTest` stays green unchanged. |
| A-M7 | `RegisterDiscipline` could not tell compound-returning calls. | Step 5: a callee is compound-returning when its body in the same class writes registers, or it is a listed support method (`VectorMath` in step 24); the number of reads expected is its number of distinct writes. |
| B-S1 | Test engines would declare records as classes, and record directives would declare them twice. | Step 26: `byName()` stays the index; `TestEngines` declares `DECLARED` with `declareClass` and a `STRUCTS` list (record, kind, name or target) in fixed order, `Position` before `AltPosition`; a directive replaces that record's standard declaration, last in the mapping order; a test shows `AltPosition` becoming primary. |
| B-S2 | The engine struct definition kind was not chosen. | Step 26: a new `Signature.StructSignature(StructSymbol)` in `EngineDefinitions`, like `ClassSignature`; `GlobalState`'s switch gains it. |
| B-S3 | The warm-up's `Spot` record could not be declared through the public API; `vm.function` needs an exact interface. | Step 27: internal `declareRuntimeSupportStruct` beside `declareRuntimeSupportClass`; step 30: a public interface `Spot apply(Spot)` nested in `RuntimeWarmUp`. |
| B-S4 | The variable signature had no record class; dependencies, redefinition failure and the bridge's path into the vm package were open. | Step 32: `VariableSignature` gains the record class, shown by `describe()`; a module depends on the path once, linkage is per scalar (`GlobalScalar`); a redefinition writes the new cells through `set$host` before retiring the old entry, so the old one stays on failure (refinement 14); `VmRuntime` passes a vm-package `StructBridge` from `GlobalBridgeCompiler` to `GlobalState`. |
| B-S5 | The struct variable directive grammar was underspecified. | Step 33: each component form (numbers, booleans, strings, `null`, `Hero("Aria")`, nested `(…)`, nullable nested `null` or `(…)`); a record type takes only the tuple form; `Position?` is rejected. |
| B-S6 | Bridges missed `requireValue`, `withNullChecks`, the size check and the trap line. | Step 30: a struct case in `HostTypes.requireValue`, record parameters in `withNullChecks`, `ModuleSizeCheck` weighs `f$host`, an accessor trap inside `f$host` reports the function's declaration line. |
| B-S7 | Untyped record snippets were untested and blocked by the test host. | Step 31: the README's `any` rule prints records; `snippets/untypedRecordSnippet`; record printing limited to records without class-typed components, the runner failing otherwise. |
| B-S8 | No bound node for operator calls. | Step 22: `OperatorCall(operator, left, right, swapped, negated, type, span)` and `UnaryOperatorCall` in `Invocation`, created by the binder; the lowering stores both operands in source order when swapped, then calls, then negates. |
| B-S9 | The bit-exactness tests could not catch a reordering or a fused multiply-add. | Step 24: golden `floatToRawIntBits` constants on inputs that separate the associations and `Math.fma`, and a bytecode scan of `VectorMath` (only `DeterministicMath` and `ReturnRegisters`). |
| B-S10 | Old steps 19, 22, 24 and 25 were over one session. | Split as proposed: 23 and 24 (vectors; methods and `VectorMath`), 27 and 28 (records from Java; to Java), 30 and 31 (bridges; snippets), 32 and 33 (struct globals: VM and host; script side). |
| B-S11 | The allocation measurement was not sound. | Step 34: a dedicated escaping sink (`AllocationSink.keep`), used by the reference loop too; child JVM with `-XX:-DoEscapeAnalysis` (refinement 9); 200,000 warm-up calls; minimum of three runs; `Probe.moveTo` not used. |
| B-S12 | Benchmarks would let escape analysis remove the records; a method and the sum rule were missing; `Probe.moveToFloats` was out of reach. | Step 36: a host class `BoundaryHost` in `script-benchmarks` whose methods make records escape; `BridgeBenchmark.floats`; a sum of baselines uses the sum of the upper bounds; `moveToFloats` dropped. |
| B-S13 | Chapters made stale by M4 were missing, and the root `README.md` had no owner. | Design 18 and steps 37–38 add `15-runtime-errors.md`, `03-01-pipeline-lexer-and-parser.md`, `05-03-class-loading.md`, `06-testing.md`, `05-14-determinism.md`, `05-11-threading-and-snapshots.md`; step 39 updates the root `README.md` status line. |
| B-m1–m10 | Ambiguous test and file names; assignment of the 13.2 snippet files; `HostCallShapes` erasure; one name for the struct snippet file; printing `Option`; checkable warm-up coverage; `ScriptType.of(R).nullable()` and `compileSnippet`; `new` on a struct; safe publication; public-API test records; the example's coverage. | `GlobalDefinitionsTest` and `script-examples/README.md` named (steps 29, 35); `matchInSnippet` (16), `constructionInSnippet` (23), `okUnitInSnippet` (9); the erasure is a `HostCallShapesTest` assertion (29); the struct snippet file is gone (A-B1), the E0279 files are `optionSnippetValue` and `vectorWithoutRecordSnippet`; `indexOfEmpty` prints through a `match` (25); `// warm-up: <path>` markers checked by `WarmUpCoverageTest` (34); `nullable()` rejected, `compileSnippet` and `vm.snippet` accepted (31); `new` on a module or engine struct is E0251 (3, 26), `new Position(...)` stays E0229; a safe-publication risk row (26); public records nested in the test's package (26, 32); `turrets` calls a bridged function taking a `Vector3` (35). |

## Plan review, round 2

Reviewers: two new fresh-context agents, given the same documents plus the round-1 record and plan.md after round 1;
reviewer C covered the global sections and steps 1–21, reviewer D steps 22–39. Round-1 resolutions hold, except
A-B2 (rule 7, completed by C-S1, C-S3–C-S6), A-S2 (C-S2), B-m7 (D-S4) and the primary-record case of B-S6 (D-S3).
Each finding was checked against the code before it was resolved (`ExpressionBinder.valueType` and `commonType` and
`LoweringInvariantTest` for C-S1, C-S3 and C-S4, `IfConditionBinder.bindLet` and the two listed suite files for C-S2,
`Completion.asStatement` and `conditionAsElse` for C-S4 and C-S6, `rejectUnmatchedResult` and `bindScrutinee` for
C-S7, `AssignmentBinder.bindCompound` for D-S1, `JavaValueType` and `ValueTypes` for D-S2, `HostTypes.requireValue`
and its callers for D-S3, `ProbeGadget` for D-M1, `DeterministicMath` for D-M4). Verdict: **0 blockers**, 13 should
fix (C: 8, D: 5), 16 minor (C: 7, D: 9). All findings are addressed in plan.md, and design.md where the design was
concerned (3.5, 1.3, 2.3, 5, 6.1, 7.5 rule 7, 8.2, 8.3, 11); none is rejected. **The plan phase passes.**

| #    | Finding | Resolution |
|------|---------|------------|
| C-S1 | `never` typing as written would break M1's placeholders. | Design 3.5 and step 8: only a block without a trailing value whose end is unreachable is `never`; an `if` or `match` is `never` when every branch is; a block with a trailing value keeps its type; the change is in `valueType` and `commonType`. |
| C-S2 | E0246 would replace E0210 in two files 13.3 keeps unchanged. | Steps 10–11 and "Interim rules": `Ok(p)`/`Err(p)` over a non-`Result` scrutinee, and a name or `_` over a mapped call, keep M3's E0210; the two files are listed as unchanged. |
| C-S3 | `structs/ifValueWithReturn` could not compile in step 5. | Step 5 writes the returning branch as M1's placeholder (`else { return q; q }`, W0002) and decides "no assignment" by `completesNormally()`. |
| C-S4 | Rule 7 left a dead read when no branch completes. | Design 7.5 rule 7 and steps 5 and 16: the node then gets no result locals and is lowered to its statement form. |
| C-S5 | The lowering of an `if let` used as a value was unstated. | Design rule 7 and step 16: such an `if` is lowered like a `match` value, with result locals even for one scalar, the rest of the chain included; step 20 names `EmitterTest` and `ModuleSizeCheckTest` as tests whose shapes may change. |
| C-S6 | Scrutinees and guards that cannot complete were unhandled. | Step 16: a scrutinee that cannot complete replaces the match (and the rest of its chain) by its statement form, as `conditionAsElse` does; a guard that cannot complete becomes its statement form at each leaf of its arm, whose body is not emitted; `LoweringInvariantTest` cases. |
| C-S7 | E0248 versus E0246 on a `match` over a mapped call; two paths for one file. | Step 10 binds the scrutinee with `bindScrutinee`; the E0248 rows say so; the file is `java/results/matchOnMappedCall` everywhere. |
| C-S8 | The `equalityWithoutEq` files could not be written: every field type has `==`. | E0202's field suffix and both files dropped; design 1.3 and 2.3 say every struct and sum type has `==`; design 11 lists E0202 for undefined operators only. |
| C-M1 | `let _ =` of a mapped call must be materialised. | Step 21: `Discard` goes through `ResultMaterialisation`. |
| C-M2 | `results/resultPassedOn` could not run in step 8. | Moved to step 9, called with `Ok(1)`; the interim row follows. |
| C-M3 | Two structs containing each other form a cycle. | Step 2: the first refers to the second, declared after it. |
| C-M4 | `greaterSplitInType` in steps 2 and 8. | Step 2: one E0237, on the outer `Option` (arguments not resolved); step 8 changes the initialiser to `Some(Some(1))`. |
| C-M5 | A type pattern on a non-class type was unspecified. | Step 11: E0210 with M3's wording, as 13.3 requires. |
| C-M6 | A compound non-call arm value in a `match` statement before step 21. | Step 16: lowered as one discarded expression per scalar; `match/matchStatementVariantArm`. |
| C-M7 | The A-B2 resolution above named the wrong steps for its tests. | Corrected in the round-1 table. |
| D-S1 | Compound assignment on user operators and vectors had no bound form, no single receiver evaluation and no tests. | Design 5 and 6.1; step 22: a block statement storing the receiver once, then the place assigned an `OperatorCall` of its own read; E0202 when the result type differs (as M3 reports, design 5 corrected from E0210); step 23 for vectors on locals, fields and module variables, step 28 on Java fields (`vectors/compoundAssignmentOnJavaField`), step 33 on globals (`structGlobalCompoundAssignment`). |
| D-S2 | No Java-side classification of struct records. | Design 8.2; step 26: `JavaValueType.StructRecord`, built by `ValueTypes` before M3's rules, and members using it hidden; step 27: results and field reads mapped, members with record parameters left out of overload sets and record field writes E0216 until step 28 (`recordToJavaNotYet`, an "Interim rules" row), which step 28 deletes. |
| D-S3 | `requireValue` cannot find a primary record, and would reject `AltPosition` globals. | Step 30: an overload taking the expected record class from the caller (the bridge descriptor for `vm.call`); step 32: `set` and the initial value checked against `VariableSignature.record()`. |
| D-S4 | `ScriptType.of(R).nullable()` cannot be rejected by a token that belongs to no engine. | Design 8.3 and step 31: rejected in `HostTypes.toType(ScriptType, ClassLookup)`, so by typed snippets, `compileSnippet` and `defineVariable`; tested through `compileSnippet`. |
| D-S5 | Step 32's dependants test needed scripts reading struct globals. | The dependants refusal and the `GlobalScalar` linkage move to step 33; step 32 states that no script uses a struct global before then. |
| D-M1 | The probe cannot use `WarmUpTarget.Spot`. | Step 27: a public `ProbeSpot` record next to `ProbeGadget`, declared by the probe's engine; steps 28–33 extend its uses; step 32 defines `probe.spot`. |
| D-M2 | The order of a struct global's redefinition. | Step 32: checks (value class, then 5.9's compatibility and dependants), build (cells, bridge, `set$host`), install and retire. |
| D-M3 | No accessor-exception test; `mappedCallReturningRecord` had no fixture. | Step 27: `Faulty` record with a throwing accessor (`accessorThrows`), `Probe.findPosition` mapped to `NotFoundException`. |
| D-M4 | Golden bits "by hand" for `sin` and `acos`. | Step 24: computed once by a separate transcription of 6.2 (`float` casts per step, `StrictMath`), pasted in, never by running `VectorMath`. |
| D-M5 | Where `quat.fromAxisAngle` binds. | Step 24: `MemberResolver`, the one static member of a vector type; not E0231. |
| D-M6 | A leftover choice of sink; unnamed classes for `MatchBenchmark.types`. | Step 36: a static sink; `BenchShape` with `BenchCircle`, `BenchSquare`, `BenchTriangle`. |
| D-M7 | Step 26's size and the promised background-compilation test. | Steps 5 and 26 added to the step-size risk row; step 26 adds a `BackgroundCompilationTest` case. |
| D-M8 | A duplicate `f` frame from the bridge. | Step 30: the `f$host` frame is dropped unless the trap is raised in the bridge itself. |
| D-M9 | Marker names, a step list, `Pin` before step 26. | Step 34 lists the 22 marker names; step 5's `NoAllocationTest` list includes 24; step 14 declares `Pin` as a class in `DECLARED` until step 26 moves it to `STRUCTS`. |

## Implementation review, round 1

Three reviewers: A on the front end (parser, checker, pattern analysis), B on the back end (lowering, emitter,
runtime), C on the Java boundary, the public API, the example and the benchmarks. Each finding was reproduced before
it was fixed, with a failing test first for every bug. Verdict: **0 blockers**, 4 should fix (A: 1, B: 1, C: 2), 12
minor (A: 5, B: 2, C: 5), plus three notes in passing. All are addressed; none is rejected. The details of the fixes
are amendment 39 of `plan.md`.

**Decision on `ModuleVariableBenchmark` (C-2).** The benchmark misses its threshold of 1.10 against Java on `static
float` fields (1.37). It is a documented exception, not a fix: the cost comes from the cell storage of module
variables introduced in milestone 2, where every scalar is a cell and C2 stores and reloads each component after each
store, and a `vec3` module variable costs exactly three `f32` module variables. The threshold in design 15 stays as
approved; the cell-object baseline (0.97) is kept as evidence of the cause, not as a threshold.

| #   | Finding | Resolution |
|-----|---------|------------|
| A-1 | A syntax error in a `return` also gave E0222 (missing return). | The parser keeps the `return` with an erroneous value, so its path still ends there (`ParserTest`, `CheckerTest`, `syntax/brokenReturnValue`). |
| A-2 | A construction in a head position gave several errors, some wrong. | New E0115, reported once when `{` after a path is followed by `name:` or `name,`; the construction is parsed to its `}` as if in parentheses (`ParserTest`, `syntax/constructionInHead`, DIAGNOSTICS.md, language 16). |
| A-3 | A `never` operand gave errors in operators, conversions, member access, `print`, interpolation and assignments. | Silent like the error type; bound as the evaluation of the operands up to the `never` one, `&&`/`||` excepted (`never/neverOperandSilent`, `never/neverOperandEvaluated`). Found while fixing it: a module variable typed `never` by its initialiser crashed the emitter when a function read it; now E0282 (`never/neverModuleVariable`). Design 3.5, language 6.6. |
| A-4 | The pattern budget rejected a 55-field flag dispatch. | A default matrix of the usefulness check charges its rows only, as it builds no cell: 237,217 units instead of 1,392,987; the budget tests reject as before (`UsefulnessTest`). Design 4.6, `docs/design` 3.7. |
| A-5 | E0273 said "has 1 fields". | Singular for one field; `patterns/positionalFieldCount` and `PatternBinderTest` updated. |
| A-6 | E0210 on a pattern named a bare `'Option'`. | Names `Option<_>` or `Result<_, _>`; five script files, `PatternBinderTest` and DIAGNOSTICS.md updated. |
| B-1 | The size check rejected ordinary vector and struct code far below the JVM limit (80 `vec3` updates, about 4 KB of real code). | `CodeSizeEstimate` weighs stores, exact operands and match trees by what they emit, with a short-jump and a long-jump bound (amendment 39): 500 `vec3` updates (33,536 real bytes) and matches of 450 literals and 400 ranges compile and run; `ModuleSizeCheckTest` checks every exact weight against real code. Design 7.11, `docs/design` 3.5. |
| B-2 | A stray line break in the `RegisterTransfers.registerIndices` comment. | Reflowed, with the same break in `VariableEmitter.loadCell`. |
| B-3 | A broken reflow in the `SandboxAudit` class comment. | Reflowed. |
| C-1 | A record component named with `$` could share another field's cell. | `build()` rejects a component that is not an identifier or is a keyword (`RecordMappingTest`, with the `$` collision). No other path can collide. Design 8.1, `docs/design` 5.16, language 10.9, `declareStruct` and `mapRecord` Javadoc. |
| C-2 | `ModuleVariableBenchmark`'s threshold had been moved to cell objects. | Design 15's row restored; benchmarks.md records the miss (1.37) as a documented exception, the decision above. |
| C-3 | Host calls said an `Option` "has no record". | A sum type, `Option` or `Result` "cannot cross to the host"; a struct still "has no record" (`HostCallsTest`, `RecordMappingTest`). |
| C-4 | A throwing record accessor in `vm.call` traps at the function's line. | Documented in `vm.call` and `vm.function`; pinned by a `RecordMappingTest` case. |
| C-5 | The `turrets` example hid rough edges. | A cast of `score.get()`, the nearest turret instead of float equality, the header corrected; the transcript is unchanged. |
| C-6 | `build()`'s initialisation order; stray blank lines. | Javadoc states classes first, then records; blank lines removed. |
| C-7 | No multi-thread test with records. | `ConcurrentVmsTest` crosses records on eight threads through a host function, `vm.function` and `vm.call`. |

**In passing.**
- The pattern analysis's code-size note (A) is B-1.
- A `StackOverflowError` from `ExpressionBinder` on a 256 KiB stack (B): the documented guarantee is 512 KiB, now stated
  in the `Engine` class documentation and `Vm.load` as well as the design documents. *Corrected in round 2 (C-1):*
  `CompilerStackTest` held it only for the shapes of milestones 1 to 3; nested vector constructors and struct
  constructions read through a field needed up to 768 KiB, until a member access counted as a level around them.
- `<module initialiser>` twice in a trace (C): two frames, the variable's initialiser method at the expression's line
  and the module initialiser at the declaration's, pinned since milestone 2 (`VmTest`); they show the same line only
  when the declaration fits on one. Left as is.

## Implementation review, round 2

The same three reviewers (A front end, B back end, C Java boundary, public API, example, benchmarks) checked the
round-1 fixes, which they found fixed but for the stack requirement (C-1), and probed further. Each finding was
reproduced before it was fixed, with a failing test first for every bug. Verdict: **0 blockers**, 4 should fix (A: 2,
B: 1, C: 1), 15 minor (A: 3, B: 6, C: 6), plus two notes in passing. All are addressed; none is rejected. The details
of the fixes, and the design changes they make (the pattern budget's unit and figures, statement scopes, how postfix
operators count as nesting), are amendment 40 of `plan.md`.

| #   | Reviewer | Class | Finding | Resolution |
|-----|----------|-------|---------|------------|
| A-1 | A | should fix | `Some({ return 1; })` gave an `Option<never>` whose binding crashed the emitter. | A construction (struct, vector, variant, `Some`, `Ok`, `Err`) with a `never` value is that value; a module variable of it is E0282 (`never/neverConstruction*`). |
| A-2 | A | minor | A compound assignment of a `never` value was E0202. | It is stored as a plain assignment would be, nothing computed (`never/neverOperandSilent`, `neverOperandEvaluated`). |
| A-3 | A | minor | A `never` scrutinee reported pattern errors. | Its patterns bind against nothing and it is not analysed; lowering keeps only its evaluation (`never/neverScrutinee`). |
| A-4 | A | should fix | Specialisations with no column cost nothing, so nested alternatives ran quadratically without E0276. | The unit is a row scanned or a cell built; budgets 1,600,000 and 20,000,000 keep every budget test's input and outcome; the probes get E0276 in under 400 ms (`UsefulnessTest`, `DecisionTreeTest`). |
| A-5 | A | minor | Two budget paragraphs were not reflowed. | Reflowed with their new text. |
| B-1 | B | should fix | A function's hidden locals were never freed: slots grew 6 per vector update, doubling code. | `StatementScopes` scopes each statement's hidden locals; `LocalSlotReuseTest` pins `max_locals` (314, was 1,508); the 8,000-byte JIT cutoff is in `docs/design/03-05-emitter.md`. |
| B-2 | B | minor | The weigher skipped a shared operand that the emitter emits again. | Operands are counted per time weighed (`CodeSizeEstimateTest`). |
| B-3 | B | minor | Common code was rejected at 15–25% of the method limit. | Comparisons and the eager `&` are weighed exactly, measured in `ModuleSizeCheckTest` (struct equality 217 estimated against 123 real, was 500); the remaining ceiling (interpolation, `slerp`, `if` values) is stated in `docs/design/03-05-emitter.md`. |
| B-4 | B | minor | The guard-leaf weight and two comments disagreed with the jump convention. | The document says 16 plus 4 per guarded leaf; the comments count jumps short. |
| B-5 | B | minor | Broken reflows in `CodeSizeEstimate`, `ModuleSizeCheck` and the emitter document. | Reflowed. |
| B-6 | B | minor | The `never` positions of A-2 and A-3. | As A-2 and A-3. |
| B-7 | B | minor | `ModuleSizeCheckTest` could not catch small underweights of tree parts. | Five matches with nearly empty arms pin the binding, switch, range and guard weights. |
| C-1 | C | should fix | Nested vector constructors and struct constructions read through a field overflowed a 512 KiB stack. | A postfix operator is a level around all before it (`vec3(…).x` nests its arguments two deep); `CompilerStackTest` has the reviewer's shapes; the requirement stays 512 KiB; the round-1 note is corrected. |
| C-2 | C | minor | A trap from a struct global's bridge had a frame at line -1 in a pseudo-module. | Script stacks leave bridge units out: no frame, module `""` (`GlobalStructVariableTest`), documented. |
| C-3 | C | minor | `GlobalVariable.set` lost the write silently when an accessor retired the definition. | It throws `IllegalStateException` (`GlobalStructVariableTest`). |
| C-4 | C | minor | The primary-record rule was documented too broadly. | Only `vm.call`, `vm.function` and untyped `evaluate` use it, in `mapRecord`, `docs/design` 5.16 and language 10. |
| C-5 | C | minor | A stray line break in the `Vm.function` Javadoc. | Reflowed. |
| C-6 | C | minor | `benchmarks.md:51` too long; design 15's row described another baseline. | Reflowed; the row describes two `vec3` module variables against six `static float` fields, threshold unchanged. |
| C-7 | C | minor | Enum constants scripts cannot write were offered as `match` witnesses. | Such a constant counts as hidden, as a narrowed one: the `match` needs `_` (`match/unwritableConstant*`, fixture `Lever`). |

**In passing.**
- A record component named `_` passes the component check, which `GlobalPaths` rejects (C). Only a synthetic class
  file can have one, since javac rejects it. Left as is.
- The `Sight.aimPoint` Javadoc of the `turrets` example still named the turret on `mount` (C): corrected.
