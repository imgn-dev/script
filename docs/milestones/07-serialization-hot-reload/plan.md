# Milestone 7: Serialization and hot reload — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N", its rules by their ids: FMT, V, B, K, X, HR, D, SP,
W, C). It has **12 steps**. Each step is delegated to one implementation agent with a fresh context, which reads the
standing brief it is given, the sections of this plan before "Steps", its own step and any amendment recorded under its
number, the design sections its step lists under **Design**, and the chapters and classes it lists under **Read** (each
directory of `docs/design/` and `docs/language/` has a `README.md` index), plus `script/src/test/scripts/README.md` when
it adds script tests. It works in the worktree `.claude/worktrees/milestone-7` on the branch `milestone-7`, and ends
with `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what
now works (Conventional Commits, subject only, at most 50 characters, no body, no attribution lines); step 12 may make
two. Steps run one at a time, in order; each builds on the commits before it (`git log --oneline 8768b8e..HEAD` lists
them).

**A step that runs out of time** stops at a green, coherent point of its own list and commits it, reporting exactly
what remains. The orchestrator resumes **the same agent** for a second commit of the same step, recorded as an
amendment under that step. A step is never split into a new step number.

The chapters of `docs/design/` and `docs/language/` are drafts of record: where they disagree with `design.md`,
`design.md` wins, and step 12 rewrites them. A deviation from this plan found during implementation is recorded in a
section "Amendments during implementation" at the end of this file (the first amendment creates it), under the number
of the step it concerns, and the step's text is changed to say what was built; never made silently.

## Conventions for every step

- **Git.** Work only in the worktree, on `milestone-7`. Never push, never touch `main`, never change the git identity,
  never use `git stash`, never `./mvnw install` (it overwrites the shared local repository's snapshot). One commit per
  step, after the full build passes; no `wip` commits, no amend, no rebase. In any `rm`, write literal absolute paths.
- **Tests first.** Write the tests of a behaviour before the code that makes them pass; for a bug in existing code,
  first a test that reproduces it, then the fix, and say so in the report. Every new behaviour has a Java test or a
  script test.
- **Builds.** While working: `./mvnw -o -q -Pfast compile` for main code, `./mvnw -o -q -pl script test
  -Dtest=<classes>` for the tests touched (add `ScriptSuiteTest,FixtureClassesTest` for the script suite). Once, before
  the commit: `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc`. Report failures verbatim; never commit a
  red build. The step that adds a costly test measures it ("Build-time budget").
- **No weakened checks.** No `@SuppressWarnings` in main code; in test code only `@SuppressWarnings("NullAway")` on a
  local variable or a method. No Checkstyle, Error Prone or NullAway exclusion, no `@Disabled`, no skipped, loosened or
  deleted test, no test edited only to make it pass. The checkers stay on everywhere they run today and on every new
  path: **`VmInvariants`** after every restore and reload (success and failure), **`BorrowChecks`** on the script
  suite, **`SandboxAudit`** and `ClassFile.verify` on every generated class, **`WarmUpCoverageTest`**, the systematic
  coverage tables of M5 and M6, and **`ScriptSuiteCoverageTest`** (every directive, fixture, diagnostic and trap kind
  documented and tested). A failure of any of them is a bug of the step, never a reason to exempt a file. If a check
  seems wrong, stop and record the question as an amendment.
- **Existing tests changed on purpose** only where the rule they pin changes, in the step that changes it, named under
  the step; the changed test pins the new rule as strictly.
- **Readability** (brief, "Code readability"): descriptive names, small methods named for what they produce, no dense
  expressions or nested ternaries, named constants (the format constants below live in one class, `SaveFormat`),
  comments that say why. Comments, Javadoc and documents describe the code as it is now, never its history or a plan
  step; a step that changes behaviour sweeps the text that describes the old one.
- **Static analysis** (enforced by the build): NullAway with JSpecify; Error Prone; Checkstyle (120 columns, methods ≤
  60 lines, cyclomatic complexity ≤ 12 with each `case` counted, at most 4 `return`s, at most 7 parameters, no
  trailing comments, no catching `Exception`, `RuntimeException`, `Throwable` or `Error`); Spotless (palantir; run
  `./mvnw -B spotless:apply` if it fails). The decoder's many checks are grouped into small methods per section and per
  kind, never one long switch.
- **Doc comments** are `///` Markdown, lines of **at most 112 columns**. New public API gets Javadoc with `@since
  0.1.0` and checks its arguments first (`NullPointerException`, `IllegalArgumentException`, `IllegalStateException`).
- **No recursion on data, no hash order.** The writer, the decoder, the matcher, conversion plans, binding and the
  recount use explicit work lists (V5); compiler-side walks of types may recurse over the type tree, which `Limits`
  bounds. Nothing iterates a `HashMap` or `HashSet` where the order reaches bytes, reports or messages: use
  `LinkedHashMap`, sorted lists or index arrays. Identity hash maps only answer "met before?".
- **Runtime support rules.** M7 adds no generated code and no allowlisted member (design 14); its runtime code lives
  outside `internal.runtime.support` unless it extends an existing support class (`Storage`, `FunctionSlot`,
  `Subscription`, `EventRegistry`, `DeterministicRandom`), whose new members are runtime-only (not allowlisted), with no
  static initialiser, lambdas or string `+` in that package. An unavoidable allowlisted member is an amendment and is
  called by `RuntimeWarmUp` in the same commit.
- **Concurrency of tests.** Test classes run concurrently: no static mutable state in fixtures or codecs, runtime test
  hooks through `RuntimeHooks` (keyed by thread).
- **Script tests:** one behaviour per file, lower-camel-case names, under `saves/` and `reload/` (design 16.6); new
  directives documented in the suite README and tested in `TestScriptParserTest` in the step that adds them.
- **Documents.** Each step updates the Javadoc of the API it adds, `docs/DIAGNOSTICS.md` for what it changes and the
  suite README for its directives and fixtures; the chapters are rewritten in step 12.

## Public API (complete; every step uses these names)

Package `be.imgn.script`, all `@since 0.1.0`:

| Type or member | Step | Notes |
|----------------|------|-------|
| `ValueCodec<T>`: `void write(T value, DataOutput output) throws IOException`, `T read(DataInput input) throws IOException` | 2 | public interface |
| `Engine.Builder declareCodec(String name, Class<T> type, ValueCodec<? super T> codec)` | 2 | K1: name an identifier, unique; one codec per class; forbidden classes rejected with `IllegalArgumentException` |
| `Engine.Builder saveHostArray(String name)` | 2 | K8: the host array must be declared (checked at `build()`) |
| `byte[] Vm.save()` | 2 | sections 3–5 |
| `final class SavedVm`: `static SavedVm parse(byte[] bytes)`, `int formatVersion()`, `List<String> moduleNames()` | 3 | immutable, thread-safe; keeps a copy of the bytes |
| `final class InvalidSaveException extends IllegalArgumentException`: `int offset()` | 3 | V13 |
| `sealed interface Mismatch` with `String description()` and 17 records (below) | 4 | X11 |
| `final class StateMismatchException extends IllegalStateException`: `List<Mismatch> unresolved()` | 4 | 9.6 |
| `interface Migration`: `Resolution resolve(Mismatch mismatch)`, `Migration DEFAULT` | 4 | `@FunctionalInterface` |
| `final class Resolution`: `fail()`, `accept()`, `drop()`, `reset()`, `rename(String)`, `replace(@Nullable Object)`, `convert(Function<@Nullable Object, @Nullable Object>)`, `rebind(String module, String function)`, `unavailable()`, `cancel()` | 4 | immutable; `accept`, `rebind`, `unavailable`, `cancel` and `rename` of functions take effect in step 6 |
| `List<Mismatch> Vm.restore(SavedVm save, List<CompiledModule> modules)`, `restore(SavedVm, List<CompiledModule>, Migration)` | 5 | the two-argument form uses `Migration.DEFAULT` |
| `List<CompiledModule> Engine.compileReload(List<Source> sources, VmDefinitions definitions)` | 8 | HR1 |
| `List<Mismatch> Vm.installReload(List<CompiledModule> modules, Migration migration)` | 8 | HR2 |
| `List<Mismatch> Vm.reload(List<Source> sources)`, `reload(List<Source>, Migration)` | 8 | compile + install |

The 17 records of `Mismatch`, with the description each returns (the `%s` are the record's components, quoted with
`'`):

| Record | Description |
|--------|-------------|
| `ModuleMissing(String module)` | `module '%s' is not in the current code` |
| `VariableMissing(String module, String variable, String type)` | `module '%s': variable '%s' of type '%s' is not in the current code` |
| `VariableTypeChanged(String module, String variable, String savedType, String currentType)` | `module '%s': variable '%s' was of type '%s' and is now of type '%s'` |
| `HostVariableMissing(String path, String type, String reason)` | `host variable '%s' of type '%s' %s` (`is not defined`, `is now read-only`, `is now a constant`) |
| `HostVariableTypeChanged(String path, String savedType, String currentType)` | `host variable '%s' was of type '%s' and is now of type '%s'` |
| `TypeMissing(String type)` | `type '%s' is not in the current code` |
| `FieldMissing(String type, String field)` | `'%s' has no field '%s' in the current code` |
| `FieldAdded(String type, String field, String fieldType)` | `'%s' has a new field '%s' of type '%s' without a default` |
| `FieldTypeChanged(String type, String field, String savedType, String currentType)` | `field '%s.%s' was of type '%s' and is now of type '%s'` |
| `VariantMissing(String type, String variant)` | `'%s' has no variant '%s' in the current code` |
| `FunctionMissing(String function, String functionType, String reason, String path)` | `function '%s' of type '%s' %s, held at '%s'` (`is not in the current code`, `has another type`, `captures differ`) |
| `LambdaSubstituted(String saved, String current, boolean unique)` | `lambda '%s' is bound to the edited lambda '%s'` (+ ` (ambiguous)` when not unique) |
| `EventMissing(String path, String reason)` | `event '%s' %s` (`is not declared`, `has other parameter types`) |
| `CodecMissing(String codec, String path)` | `no codec named '%s' for the value at '%s'` |
| `EnumConstantMissing(String enumClass, String constant, String path)` | `enum '%s' has no constant '%s' (value at '%s')` |
| `ValueRejected(String path, String reason, @Nullable Object value)` | `the value at '%s' was rejected: %s` |
| `HostArrayMismatch(String hostArray, String reason)` | `host array '%s': %s` |

`Migration.DEFAULT` accepts a `LambdaSubstituted` whose `unique()` is true and fails everything else.

## Exceptions and messages

| Situation | Exception and message |
|-----------|-----------------------|
| `save` during a call, from a codec or hook (SP1, SP3) | `IllegalStateException`: `a VM can be saved only between calls into it` |
| `restore`, `installReload`, `reload` during a call (SP1) | `IllegalStateException`: `a VM can be restored or reloaded only between calls into it` |
| any VM method while save or phase 1 runs (SP3) | `IllegalStateException`: `the VM cannot be used while it is saved, restored or reloaded` |
| a change of modules or definitions in phases 2–4 (SP3) | `IllegalStateException`: `the VM's modules and definitions cannot change during a restore or reload` |
| `restore` into a VM where a module was installed | `IllegalStateException`: `restore needs a VM in which no module was ever installed` |
| any use after a failed restore (10.3) | `IllegalStateException`: `this VM's restore failed; create a new VM` |
| broken between-calls invariant (SP2, a runtime bug) | `IllegalStateException`: `cannot save: <invariant>` |
| no codec (W1) | `IllegalStateException`: `cannot save: no codec for <binary class name> at '<path>'` |
| a codec throws during save (W1) | `IllegalStateException`: `cannot save: codec '<name>' failed at '<path>'`, cause the codec's exception |
| malformed bytes (V13) | `InvalidSaveException`: `invalid save at byte <offset> (<context>): <problem>`; context = section, then object index, type and field or element where known |
| not a save | `InvalidSaveException`: `invalid save at byte 0: not a save of imgn script` |
| later version (FMT9) | `InvalidSaveException`: `this save was written in format <n>; this engine reads formats up to 1` |
| wrong CRC | `InvalidSaveException`: `invalid save at byte <offset of the trailer>: the checksum does not match; the file is damaged` |
| unresolved mismatches (9.6) | `StateMismatchException`: `the save does not match the current code (<n> unresolved):` then one line `  - <description>` per mismatch, at most ten, then `  ... and <k> more` |
| reload: importer outside the batch, host dependency, publication, replaced host function (HR3, HR4) | `DefinitionsChangedException`, every difference, one per line, as design 11.3's example |
| reload-compiled module given to `install`, or the reverse (HR1) | `IllegalArgumentException`: `module '<m>' was compiled for a reload; install it with installReload` / `module '<m>' was not compiled for a reload; compile it with compileReload` |

## Format constants (class `internal.save.SaveFormat`, step 2)

- Magic `89 53 43 52 0D 0A 1A 0A`; version `1` (u32 LE); trailer CRC32C (`java.util.zip.CRC32C`) of every byte before
  it; varints unsigned LEB128, at most 5 bytes, decoded into a `long` and checked against 32 bits (R2-m3).
- Section kinds: 1 `SCHEMA`, 2 `MODULES`, 3 `HOST`, 4 `JAVA`, 5 `OBJECTS`, 6 `ROOTS`, 7 `GENERATOR`, 8
  `HOST_ARRAYS`, 9 `COROUTINES` (count 0 in version 1).
- Type kinds (schema): 0 `i32`, 1 `f32`, 2 `bool`, 3 `string`, 4 `string?`, 5 declared Java class (script name,
  nullable byte), 6 opaque class (binary name, nullable byte), 7 struct, 8 sum type, 9 `Option`, 10 `Result`, 11
  `Array`, 12 `List`, 13 `Map`, 14 function type, 15 `Subscription`. Variant forms: 0 unit, 1 positional, 2 named.
- Function identity kinds: 0 named function, method or operator (`FunctionIdentity.Kind.FUNCTION`, the module
  initialiser included as `<module initialiser>`), 1 handler, 2 lambda, 3 global path.
- Object kinds: 0 list or array, 1 map, 2 function value, 3 subscription, 4 reserved. Java table kinds: 0 codec value,
  1 enum constant. Function reference flags (4.2): 0 object, 1 installation constant, 2 unavailable, 3 malformed.
- Limits: `Limits.MAX_NESTING` (32) for containment depth; probe budget 64 units per input byte (V9, R2-S8); lengths ≤
  `ColumnStorage.maximumLength()`, map entries ≤ `MapStorage.maximumEntries()`; string length ≤ bytes left; a codec
  block ≤ bytes left; fingerprints are 8 bytes LE.

## Order of the steps

The format and its hostile-input defence come first, so every later step runs on a reader that already refuses
malformed input; restore comes before the finer binding rules so that they are tested end to end; reload, the riskiest
part, comes after restore, in two steps (the success path, then atomicity), so that rollback is built on a reload that
already works.

1. **State schema and deep layout fingerprints** (compiler side; the data every later step reads).
2. **Writer and codecs** (`Vm.save`, the whole format written, codecs and host arrays on the write side).
3. **Decoder and hostile input** (`SavedVm.parse`, V1–V14 on the parse side, the hostile-input harness).
4. **Matcher and evolution API** (conversion plans, the building sink into detached state, `Migration`).
5. **Restore** (phases, positions, registries, recount, the unusable VM; the hostile oracle extended to restore).
6. **Function binding** (sibling assignment, substitution, captures, function renames, the success report).
7. **Golden files, continuation and save directives** (the format pinned; `// setup: save and restore`).
8. **Reload** (`compileReload`, checks, the round trip, kept objects; failure leaves the VM unusable until step 9).
9. **Reload atomicity** (journal, rollback, SP3 for reload, the switch point).
10. **Reload directives and the suite-wide round-trip pass.**
11. **Benchmarks and the example.**
12. **Documents and final check.**

## Diagnostics and traps

- **E0304** (step 8) gains its reload case: a replacement that imports, directly or not, an installed module outside
  the batch that imports the replaced module. Same template (`modules %s import each other: %s; move what both need
  into another module`), the chain naming the installed module; its `docs/DIAGNOSTICS.md` entry gains the case. Its
  test is a Java test (`HotReloadTest`), and a script under `reload/` from step 10.
- No new diagnostic code, no new trap kind. `function unavailable` is reached by more causes (B5, 11.2); its
  description stays `function unavailable` (refinement 2).

## Interim rules

Each rule names the step that ends it; that step changes or deletes the tests that pin it.

- **No restore before step 5.** Steps 2–4 test bytes (step 2), parsing (step 3) and decoding into detached state
  (step 4) through package-private entry points of `internal.save`; `Vm.restore` comes in step 5.
- **The hostile-input oracle** is parse-only in step 3 (`InvalidSaveException`, or `parse` succeeds); step 5 extends
  every case to restore with a migration that fails on everything (16.5), and the save–restore–save byte check.
- **Exact binding only before step 6.** Steps 4–5 bind named functions by module and name (no rename), lambdas and
  handlers by equal fingerprint and whole function type with ranks (B2.1 only, without the enclosing-chain rules of
  R2-S4), path values by B3, unavailable values by B5; anything else is `FunctionMissing` (`is not in the current
  code`). `LambdaSubstituted` is never produced, and `rename`, `rebind`, `unavailable`, `cancel` answers to
  `FunctionMissing` count as `fail` with the report's "not accepted" note. `FunctionBindingTest` (step 5) pins this;
  step 6 replaces it.
- **Reload failure before step 9.** In step 8 a throwable in phase 2 or 3 of a reload marks the VM unusable, exactly as
  a failed restore (10.3); `HotReloadTest.aFailedReloadLeavesTheVmUnusableUntilRollbackExists` pins it; step 9
  replaces it by the rollback tests.
- **The round-trip pass** starts in step 10; before, only files with `// setup: save and restore` (step 7) round-trip.

## Where the plan refines the design

Each refinement is decided in the step named; step 12 carries them into the chapters.

1. **Twelve steps.** The reviewer's thirteen-step cut is kept but codecs and host arrays join the writer (step 2), the
   decoder (step 3) and the matcher (step 4) on each side, since a writer that cannot write a declared enum or an
   opted-in host array would leave half of each section untested; the example moves to step 11 with the benchmarks.
2. **`function unavailable` keeps its description** (design 15 wanted the function and the reason in it). A trap's
   description is its kind's fixed text today (`ScriptTrap`, `TrapKind`) and scripts pin it; adding detail is a public
   change to `ScriptTrap` no host asked for. The trap still names the module it is attributed to; the reason appears
   in the success report (unavailable bindings) and in `HotReloadTest`.
3. **Packages.** Format, writer, decoder, sinks: `be.imgn.script.internal.save`; matcher, plans, binding:
   `be.imgn.script.internal.save.evolution`; restore and reload installation: `be.imgn.script.internal.runtime`
   (`StateRestorer`, `ReloadInstaller`, `ReloadJournal`, proposals). `ModuleStateSchema` lives in
   `be.imgn.script.internal.vm` beside `ModuleInterface`.
4. **Duplicate keys are checked twice** (V9): `parse` checks the saved keys of every map with a key index charged
   against the probe budget (`MapKeyCheck`, proposal, in `internal.save`), and the building sink checks again after
   conversion, where X7 may make keys equal (`ValueRejected`), charging the same budget; `MapStorage`'s own index is
   then built from keys known distinct.
5. **The two-argument `restore`** is `restore(save, modules, Migration.DEFAULT)`; there is no two-argument
   `installReload` (design 13.1); `reload(sources)` uses `DEFAULT`.
6. **The unusable flag** lives in `HostEntryState` (`failed`, checked in `enter`), plus explicit checks in `Vm`,
   `GlobalVariable`, `HostArray` and `VmRandom` (R2-m1).
7. **The `restoreState` benchmark** (design 17, S15) is measured as `restore` of the realistic save minus `restore` of
   a save of the same modules with empty state (`restoreInstall`), both through the public API: a test hook that
   pre-installs modules is not reachable from the benchmarks module.
8. **The reload round trip's Java objects and subscriptions by identity** (11.4, R2-S2): the writer and the decoder
   take an *identity table* argument; save uses codecs, the reload round trip passes the table, where the writer puts
   each Java object and `Subscription` and the decoder takes them back by index. The bytes of a reload round trip are
   never exposed.
9. **Map key texts in paths** (W2) use `VmCounts.keyText`, truncated to 40 characters with `…`.
10. **Golden files** live in `script/src/test/resources/saves/v1/` (design 16.3), one folder per case: `script.imgn`,
    `state.save`, `expected.txt`; generated by `GoldenSaveTest.generateTheGoldenFiles`, which runs only when the
    system property `saves.golden.output` names the `saves/v1` directory, as `MathGoldenTest` does.

## Build-time budget

`./mvnw -B clean verify` takes about 80 seconds in the dev container today. **Milestone 7 may add at most 20 seconds
in total**; each costly test has its own share, measured by the step that adds it from the full build's wall time and
`script/target/surefire-reports/TEST-*.xml` (`time` of the class), and reported:

| Test | Step | Share | How it keeps within it |
|------|------|-------|------------------------|
| truncation and mutation (`SaveTruncationTest`, `SaveMutationTest`) | 3 (parse), 5 (restore) | 4 s | every offset only for saves of at most 2 KB (three small saves and every golden, goldens kept ≤ 4 KB each); four byte changes per offset; CRC recomputed in one pass of the suite, not per variant |
| fuzzing (`SaveFuzzTest`) | 3, 5 | 3 s | 20,000 inputs from a fixed seed over 8 seed saves ≤ 8 KB; `-Dsave.fuzz.count=N` raises the count for a manual run |
| hostile files (`HostileSaveTest`) | 3, 5 | 2 s | each case built once; the collision cases 2^17 keys with a 2 s time bound each |
| round trips, continuation, evolution, reload tests | 4–9 | 5 s | small modules; `ContinuationTest` saves at every `k` of 50 steps, the seeded generator 200 operations × 20 seeds |
| suite-wide round-trip pass | 10 | 6 s | save and restore after each section only for files with state (others once at the end); see step 10 |

If a test exceeds its share, the step first samples (every offset becomes a seeded sample of 1 in k offsets, keeping
the first and last 64 and every section boundary), then lowers counts, and records the measured times and the change as
an amendment; it never removes a kind of case. If the milestone's total would exceed 20 s, the orchestrator decides
before the next step.

## Golden files

- **Where:** `script/src/test/resources/saves/v1/<case>/` with `script.imgn` (a module or modules in the suite's
  section format), `state.save`, `expected.txt` (the output of continuing).
- **How generated:** `GoldenSaveTest.generateTheGoldenFiles()`, enabled only by `-Dsaves.golden.output=<absolute path
  of saves/v1>` (`@EnabledIfSystemProperty`), runs each case's script and writes its save and expected output. It is
  run once, in step 7, and its command is written in the class's Javadoc.
- **Rule:** a step **never** regenerates a golden file to make a test pass. A failing golden test means the format or
  the state changed: if the format changed on purpose, that is a version change (FMT9: `saves/v2/`, old folder kept);
  before the milestone's final commit, a deliberate change of format 1 is first recorded as an amendment stating which
  bytes change and why, approved by the orchestrator, and only then regenerated, in the same commit.
- Golden scripts use literals and integer, string and collection operations only (R2-m8).

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. Class names
marked *(proposal)* do not exist yet. Sizes count changed lines, tests included.

### Step 1 — State schema and deep layout fingerprints (about 2,600 lines)

**Goal.** Every compiled module carries the state schema the format and the matcher read: its variables, types with
field defaults, its full function table and deep layout fingerprints, all deterministic and checked against the
runtime.

**Design:** 7.1, 7.3, 4.4 (what the schema must be able to say), 11.2 (what the deep fingerprints decide), R2-S4,
R2-S6. **Read:** `docs/design/05-02-generated-code-and-vm-state.md`, `05-08-modules-and-global-scope.md`,
`05-12-function-values-events-coroutines.md`; M6 design 1.6, 6.5 (`docs/milestones/06-modules-functions-events/
design.md`); classes `internal/compiler/CompilationResult`, `Compiler`, `InterfaceFingerprints`, `CanonicalSyntax`,
`internal/vm/TypeFingerprint`, `DefinitionFingerprint`, `ModuleInterface`, `internal/layout/Layouts`,
`LayoutDescription`, `Limits`, `internal/runtime/FunctionIdentity`, `ModuleLinks`, `InstalledModule`,
`support/CaptureLayout`, `support/Storage`, `support/DeterministicRandom`, `CompiledModule`.

**Classes.**

- `internal.vm.ModuleStateSchema` *(proposal)*, immutable, built by the compiler and held by `CompilationResult`:
  variables in declaration order (name, script type, `let`/`var`, has `$init$`, cell linkage names); the module's
  struct and sum layouts with **field defaults** as constant values; the **function table** (named functions, methods,
  operators with identity, function type, method name and descriptor; **every lambda literal**, inlined and direct
  ones included, with identity, fingerprint, function type, logical captures and, with a value form, its method;
  declared handlers with identity, event and **body fingerprint**, computed as a lambda's is).
- **Deep layout fingerprints** *(class `DeepLayoutFingerprint`, proposal, in `internal.vm`)*: per function (parameters,
  result, and the **physical capture layout**: per kind the ordered names, their types' deep layouts, the counted
  flags) and per variable type, over every struct and sum type reached through fields, variants, `Option`, `Result`,
  collections and function types; reuse `TypeFingerprint`'s per-type parts. 64-bit SHA-256 prefix, computed once per
  type per module.
- `Storage.isEmptyConstant()` and the flag set on every installation's immortal empty storages (`VmRuntime`); runtime
  only.
- `DeterministicRandom.state()` and `restoreState(long)`; runtime only.

**Tests.**

- `internal.vm.ModuleStateSchemaTest` *(proposal)*: schemas of modules with every kind of variable, type, default,
  method, operator, nested lambda (curried factory, a value lambda inside an inlined one, a direct lambda) and handler;
  equal for two compilations; ordinals as M6 1.6 counts them.
- `ModuleStateSchemaAgreementTest` *(proposal)*: walks every installed module of every script-suite file (through the
  runner's hook) and checks each schema variable against its cells (kind and number of cells, linkage names) and each
  function-table entry with a value form against the method the module class defines (risk 4).
- `DeepLayoutFingerprintTest` *(proposal)*: equal for unchanged code; changed by a field reordered, retyped, added or
  removed at any depth (through `List<Damage>`, `Option`, a function type), by a variant added, by two reference
  captures swapped, by a counted flag; unchanged by a body edit, a default change (defaults are not layout), a method
  added.
- `DeterministicRandomTest`: `restoreState(state())` continues the sequence.

**Deliberate break.** Compute the capture part from the sorted capture names instead of the physical order; report
which test fails (expected: the swapped-captures case).

**Done when** every compiled module carries its schema and fingerprints, both tests above pass over the whole suite,
and nothing else changes behaviour.

### Step 2 — The writer and codecs (about 3,600 lines)

**Goal.** `vm.save()` writes the whole format of design 4, deterministically, with codecs, declared enums and
opted-in host arrays, and refuses what it cannot save with the path.

**Design:** 3, 4.1–4.11, 5, 8.1–8.4 (write side), 12 D1, 13.3 (save rows), SP1, SP2, SP3 (save). **Read:**
`docs/design/05-01-engine-and-vm.md`, `05-02-generated-code-and-vm-state.md`, `05-15-declared-java-classes.md`,
`05-17-host-arrays.md`, `docs/language/09-collections.md` (9.9), `10-java-integration.md` (10.10); classes `Vm`,
`Engine` (`Builder`), `internal/runtime/VmRuntime`, `VmCounts` (`keyText`, `recount`), `HostEntryState`, `VmEvents`,
`HostArrays`, `support/ColumnStorage`, `MapStorage`, `FunctionValue`, `FunctionSlot`, `Subscription`,
`EventRegistry`, `ColumnShape`, `internal/vm/GlobalState` (host variables), step 1's `ModuleStateSchema`.

**Classes.**

- `ValueCodec`, `Engine.Builder.declareCodec`, `Engine.Builder.saveHostArray` (K1, K8), `Vm.save()`.
- `internal.save.SaveFormat` (the constants above), `SaveOutput` *(proposal: little-endian growing buffer, varints,
  strings with back-references)*, `SaveWriter` *(proposal)*: the walk of 5.1 with work lists (post-order objects,
  pre-order types, first-meeting numbering, events in engine declaration order), FMT4 sequences with pruned variants
  and the one-byte fieldless struct, the Java table (K4 codec choice, K5 enums, K6 identity), the registry lists,
  generator, host arrays by name, CRC32C; and the identity-table mode of refinement 8 (used from step 8).
- SP1 and SP3 for save: refused unless between calls; while save runs every VM method throws (a flag beside
  `HostEntryState`'s nesting). SP2: recount if dirty; assert empty pin stack and arena.
- W1 and W2 errors with paths.

**Tests.**

- `internal.save.SaveWriterTest` *(proposal)*: exact bytes (hex) of a VM with no module, one `i32` variable, a string
  repeated (back-reference), a `-0.0` and a NaN (canonical), a struct, a three-variant enum where only one variant is
  selected (nothing written for the others), a fieldless engine struct (one 0 byte per value), a `List<i32>` shared by
  two variables (one object, two references), a map with removed and re-inserted keys (live entries in insertion
  order), a capturing lambda, a cancelled subscription shared by two handles, a declared enum constant, a codec value
  written once for two holders.
- `SaveDeterminismTest` *(proposal)*: saving twice gives the same bytes; two VMs built by the same script give the same
  bytes; the `x = [x, x]` 40-times case gives 41 objects; 31 nested two-variant enums in a `List` of 1,000 elements
  save in linear time and size.
- `SaveRefusalTest` *(proposal)*: W1 for a Java object without codec (message with path through a field, a variant
  field, an element, a map value with its key text, a capture, a subscription's handler), a codec that throws (cause
  kept), a Java proxy stored back; SP1 from a host function, a callback, a trap listener and a codec; SP3: a codec
  calling the VM.
- `CodecRegistrationTest` *(proposal)*: K1's rejections (duplicate name, two codecs for a class, `String`, a record
  mapped as a struct, a forbidden type), K4's choice (class, superclass, interface breadth first), `saveHostArray` of
  an undeclared array.

**Deliberate break.** Number Java objects by iterating a `HashMap` instead of the walk order; report which test caught
it (expected: `SaveDeterminismTest` or `SaveWriterTest`).

**Done when** every value kind of 16.1 can be saved, the bytes are those of the design, and every refusal names its
path.

### Step 3 — The decoder and hostile input (about 3,800 lines)

**Goal.** `SavedVm.parse` validates any byte array completely, with bounded memory and time, and nothing but
`InvalidSaveException` escapes it.

**Design:** 6 (V1–V14), 4 (every structure the decoder reads), 14, 16.5, R2-S1, R2-S3, R2-S8, R2-m3. **Read:**
`docs/design/05-14-determinism.md`, `06-testing.md`; classes of step 2 (`SaveFormat`, `SaveWriter`, `SaveOutput`),
`support/MapStorage` (`emptyIndex`, `firstSlot`, `maximumEntries`), `ColumnStorage` (`maximumLength`), `Limits`,
`Engine` (declared classes, events, struct records: what the checking sink may look up).

**Classes.**

- `SavedVm`, `InvalidSaveException` (public API).
- `internal.save.SaveInput` *(proposal)*: bounds-checked reads, varints into `long`, offsets for messages.
- `internal.save.SaveDecoder` *(proposal)*: one decoder over the sections, writing into a `SaveSink` *(proposal,
  interface)*; `CheckingSink`: keeps the schema, the module directory, each object's kind, type and outgoing references
  (V7, V10, V11) and nothing else. V2 counts before allocation; V3 indices; V4 types (FMT6 each type once, no fieldless
  struct unless an engine struct of that name has no components); V5 containment depth and cycles with a work list;
  V6 lookups only; V7 backward and referenced; V9 duplicates with `MapKeyCheck` and the probe budget (each probe 1 plus
  the key units compared); V10 registries; V11 references typed, captures only on lambdas, `f = 1` only for functions
  with a constant, `f = 3` malformed; V12.
- Test support: `SaveFileBuilder` *(proposal, test code)*: writes arbitrary sections and recomputes the CRC, for
  hand-written hostile files.

**Tests.**

- `SaveParseTest` *(proposal)*: every save step 2's tests write parses; `formatVersion()`, `moduleNames()`; non-minimal
  varints and repeated strings are accepted (the reader does not police canonicity, 4.10).
- `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest`, `HostileSaveTest` *(proposals)*, under the parse-only oracle
  (interim rules), with `ThreadMXBean` allocation at most 64 × input + a constant: the cases of 16.5 (each hand-written
  hostile file listed there, R2-S1's zero-field struct with 2^32−1 elements, R2-S3's capture cases, R2-S8's colliding
  keys with a 1,000-unit common prefix, R2-m3's limits) and V13's "nothing else escapes" (no `OutOfMemoryError`,
  `ArrayIndexOutOfBoundsException`, `NullPointerException`, `ClassCastException`, `AssertionError`,
  `StackOverflowError`).
- `InvalidSaveExceptionTest`: offsets and contexts of a few cases, word for word.

**Deliberate break.** Remove V2's check for one kind (a map's entry count) and, separately, V11's kind check; report
which tests caught each (expected: `HostileSaveTest` and the fuzzer).

**Budget.** Measure the three costly classes against their shares and report the times.

**Done when** every hostile case fails cleanly with `InvalidSaveException`, within the allocation bound and the time
budget, and every valid save parses.

### Step 4 — The matcher and the evolution API (about 4,000 lines)

**Goal.** A parsed save decodes against compiled modules into detached state through conversion plans, asking a
`Migration` for every mismatch, with the outcomes of design 9.2 for everything but function binding.

**Design:** 9 (X1–X11, 9.2–9.6), 8.1 (read side: K2's checks), 8.2 K4, K5 (load side), 7.2 (B1 by name, B2.1, B3,
B5 only: interim rules), 4.3 FMT5, R2-m5, R2-m7, R2-m9 (converters). **Read:** `docs/language/04-types.md`,
`05-declarations.md` (defaults, 5.4, 5.5), `09-collections.md` (key types); classes of steps 1–3 (`ModuleStateSchema`,
`SaveDecoder`, `SaveSink`, `CheckingSink`), `internal/layout/Layouts`, `ColumnShape`, `support/ColumnStorage`,
`MapStorage` (building storages from columns), `FunctionValue`, `FunctionSlot`, `ModuleLinks` (slots created on
demand).

**Classes.**

- Public: `Mismatch` (17 records), `Migration`, `Resolution`, `StateMismatchException`.
- `internal.save.evolution.StateMatcher` *(proposal)*: matches saved modules, variables, host variables (writable,
  script-value type, R2-S9), types (X1, X2, renames 9.4), events, codecs, enum constants, host arrays; asks each
  mismatch once per schema element (X6) in the matcher's order (9.6); collects all before failing.
- `ConversionPlan` *(proposal)*: per (saved type, current type) pair, memoised, built with a work list (X5); X3
  widening, X4 defaults and zero values (only `fail` for types without one, R2-m7), X7 map keys.
- `BuildingSink` *(proposal)*: builds every object detached from any VM through the plans (storages with their saved
  immortal flag and capacity = length; function values with derived immortality, 4.5; subscriptions with the
  cancelled-marker factory), runs codecs (K2's checks become `ValueRejected`; `CodecMissing`; `EnumConstantMissing`)
  and converters (an exception becomes `ValueRejected`, R2-m9), and binds functions by the interim rules.
- `DetachedState` *(proposal)*: the result: per module variable and host variable its value, the registry lists, the
  generator state, host array columns, and the report.

**Tests.**

- `StateMatcherTest` *(proposal)*: each row and column of 9.2 that does not involve function binding, saved with one
  module version and decoded against another into detached state: default outcome (exact `StateMismatchException`
  message), each accepted resolution, a resolution the mismatch does not accept (fail, noted), an exception from the
  hook (propagates); renames of a module, variable, type (in every type mentioning it), field, variant; X3 and X7.
- `ConversionPlanTest` *(proposal)*: a plan per pair, not per leaf; 31 nested two-variant sums with a million elements
  convert in linear time and memory (B1); field reorder, removal, addition with default and zero value.
- `CodecReadTest` *(proposal)*: leftover bytes, short read (`EOFException`), `null`, wrong class, a throwing codec: each
  `ValueRejected` at its path; a codec that is not idempotent breaks byte stability (documented, K2).

**Deliberate break.** Build plans per leaf by expanding a type's variants; report which test caught it (expected:
`ConversionPlanTest`'s nested case by time or memory).

**Done when** every non-function case of 9.2 decodes as the design says into detached state.

### Step 5 — Restore (about 3,600 lines)

**Goal.** `vm.restore(save, modules[, migration])` installs the modules without their initialisers, attaches the
decoded state, runs only new initialisers, and leaves a VM that continues exactly; a failed restore leaves the VM
unusable.

**Design:** 10 (10.1–10.3), 2.2, 3.1, 12 (D2–D6), 13.1–13.3 (restore rows), 14, SP1–SP3 (restore), 16.1, 16.5
(oracle), R2-m1, R2-m2, R2-m6. **Read:** `docs/design/05-01-engine-and-vm.md`, `05-08-modules-and-global-scope.md`,
`05-11-threading-and-snapshots.md`, `05-17-host-arrays.md`; classes `Vm`, `internal/runtime/ModuleInstaller`,
`VmRuntime`, `InstalledModule`, `HostEntry`, `HostEntryState`, `VmEvents`, `VmCounts`, `HostArrays`, `GlobalVariable`,
`HostArray`, `VmRandom`, `support/EventRegistry`, `Subscription`, `PinStack`, the test `internal/runtime/VmInvariants`,
and step 4's `DetachedState`.

**Classes.**

- `Vm.restore` (both forms). `internal.runtime.StateRestorer` *(proposal)*: phase 1 (install checks collecting every
  difference, R2-m9; match and build into detached state; slots unlinked), phase 2 (install without initialisers, write
  cells, saved host variables, host arrays, generator), phase 3 (per module in list order: new initialisers through a
  host entry, then declared handlers and restored subscriptions at saved positions, registries built from the lists
  alone), phase 4 (recount, commit). Positions renumbered; the `installations` counter set to the highest (R2-m2);
  subscription counters continue after the saved ones.
- `ModuleInstaller`: an install mode without initialisers, and per-variable initialisers by name.
- One VM-wide immortal empty storage per shape descriptor, flagged `isEmptyConstant` (R2-m6).
- SP3 for restore: VM methods refused in phase 1; module and definition changes refused in phases 2–4.
- The unusable flag (refinement 6) with every handle kind checked.
- `VmInvariants` (test code) gains the checks restore makes possible: every active subscription is in its event's
  registry exactly once and every registry entry is active; every storage flagged `isEmptyConstant` is immortal and
  empty; positions and installation numbers agree with the registries' order. They run after every restore and
  reload of every test, and on the whole script suite.

**Tests.**

- `SaveRoundTripTest` *(proposal)*: design 16.1's table, every kind in every holder: save, restore into a new VM with
  the same modules, compare values and counts, `VmInvariants`, save again and compare bytes. Includes the generator's
  next 1,000 draws, host arrays opted in, not opted in and too short, a Java-typed host variable left as the host bound
  it, the empty constants of two installations, immortal storages, an unavailable value of a failed installation.
- `RestoreTest` *(proposal)*: phases (a new variable's initialiser runs, an old one's does not; a new module's whole
  initialiser runs; a handler of a later module reads its own new variable during an earlier module's initialiser,
  S9), positions and dispatch order across modules, a later `load` gets the next installation number (R2-m2), restore
  into a used VM refused, SP1 and SP3 refusals, an initialiser trap makes the VM unusable and every kind of handle
  (`Vm`, `GlobalVariable`, `HostArray`, `VmRandom`, `vm.function` handle, `vm.event` raise proxy, snippet handle, a Java
  proxy obtained before restore) throws (R2-m1).
- `FunctionBindingTest` *(proposal)*: the interim exact binding (interim rules).
- The hostile classes of step 3 extended to the full oracle of 16.5 (restore with a fail-everything migration; on
  success `VmInvariants` and save–restore–save byte equality); measure them again.

**Deliberate break.** Add registry entries from the subscription objects instead of the lists (or skip the recount);
report which test caught it (expected: `HostileSaveTest`'s unlisted-subscription case, `VmInvariants`).

**Done when** design 16.1's table passes, a restored VM continues exactly in `RestoreTest`, the hostile oracle covers
restore, and the step's budget share holds.

### Step 6 — Function binding (about 3,000 lines)

**Goal.** Saved function values, subscriptions and handlers bind to the current code by design 7.2 in full: sibling
assignment by fingerprint, unique and ambiguous substitutions, capture checks, function renames, and every resolution
of `FunctionMissing`, with the success report.

**Design:** 7.2 (B1–B7), 9.2 (function rows), 9.4, 9.5 (`rename`, `rebind`, `unavailable`, `cancel`, `accept`,
`DEFAULT`), 9.6 (success report), R2-S3, R2-S4, R2-S5, R2-m11. **Read:** M6 design 1.6, 2.1, 2.5; classes
`internal/runtime/FunctionIdentity`, `ModuleLinks`, `support/FunctionSlot`, `FunctionValue`, `CaptureLayout`, steps
4–5's `BuildingSink`, `StateMatcher`, `StateRestorer`, `FunctionBindingTest`.

**Classes.**

- `internal.save.evolution.FunctionBinder` *(proposal)*: per bound enclosing function, outermost first, one assignment
  over the saved lambdas (referenced ones and every enclosing identity the schema lists) and all current lambda
  literals: exact by fingerprint and whole function type with ranks; substitution among unmatched lambdas of the same
  type and logical captures (unique when one candidate claimed by no other saved lambda; otherwise ambiguous, paired by
  source order); handlers by body fingerprint then order; a value binds only to a lambda with a slot. B4's capture
  check (equal name sets, else `FunctionMissing` `captures differ`; a type difference converts, asked as
  `FieldTypeChanged` on the lambda). B1 asks `FunctionMissing` for enclosing named functions saved lambdas need; type
  renames rename methods and operators.
- Resolutions: `rename` (named functions, methods, operators; the lambdas inside follow), `rebind`, `unavailable`
  (unavailable slots, B5), `cancel` (subscriptions cancelled; other holders unavailable), `accept`.
- The success report of `restore` lists every resolution other than `fail`, accepted substitutions included.

**Tests.**

- `FunctionBindingTest` rewritten *(the interim test replaced)*: insertion of a lambda before two of one type (each
  saved value binds to its own by fingerprint), equal fingerprints by rank, a body edited (unique substitution,
  reported, accepted by `DEFAULT`), two edited (ambiguous, refused by `DEFAULT`, accepted by a migration), two saved
  claiming one candidate (ambiguous, R2-m11), an `on` handler inserted before another, a curried factory and a value
  lambda inside an inlined lambda with identical code (R2-S4), captures differing in names and in a type (R2-S3), a
  function renamed with closures inside (R2-S5), a type renamed with a method taken as a value, rebind, unavailable,
  cancel of a handler with subscriptions, path values, `B7` (never a function of another type).
- `SchemaEvolutionTest` *(proposal)*: the function rows of 9.2 through restore, with `DEFAULT` and each resolution.

**Deliberate break.** Bind lambdas by ordinal first; then, separately, skip B4's name-set check; report which tests
caught each (expected: the insertion case; the capture case and `HostileSaveTest`'s capture files).

**Done when** every binding case of 7.2 and the function rows of 9.2 behave as the design says, and the interim rule
is gone.

### Step 7 — Golden files, continuation and save directives (about 2,600 lines)

**Goal.** The format is pinned by committed golden files, a restored VM is shown to continue exactly as an
uninterrupted one, and script tests can save, restore and migrate.

**Design:** 16.1–16.3, 16.6 (`// setup: save and restore`, `// setup: migration`), 12, 4.11 (FMT9, m27), "Golden
files" above. **Read:** `docs/design/06-testing.md`; `script/src/test/scripts/README.md`; classes
`testsuite/TestScriptParser`, `SetupDirectiveParser`, `SetupStep`, `StandardTestHost`, `ScriptSuiteTest`,
`ScriptSuiteCoverageTest`, `TestFixtures`, `internal/runtime/MathGoldenTest` (the generator pattern).

**Classes (test code and directives).**

- `GoldenSaveTest` *(proposal)* with its opt-in generator; the cases under `saves/v1/`: every section, every object
  kind, every scalar kind, every type kind, a VM with no module; each save ≤ 4 KB.
- `ContinuationTest` *(proposal)*: scripts (an entity update loop, a quest with self-cancelling subscriptions, a
  dialogue state, collections changed in place, random draws) run `n` steps uninterrupted and with a save and restore
  after step `k` for every `k`; a seeded generator of operation sequences over a fixed module with saves chained at
  seeded points; outputs, counts and final bytes equal.
- Directives `// setup: save and restore` and `// setup: migration ANSWER` (the answers of design 16.6, plus `rename
  function m.f to g`), with the fixture re-binding rule of 16.6 (same fixture instances); `TestScriptParserTest`,
  `StandardTestHostTest`; README rows. Directory `saves/` with scripts for round trips, sharing, subscriptions, the
  generator, host arrays and every `Mismatch` description reachable from a script.

**Tests.** The classes above; `saves/` scripts (about 40).

**Deliberate break.** Change one byte of the writer's output (a section order); report which test caught it
(expected: `GoldenSaveTest`). Then revert; never regenerate.

**Done when** the goldens are committed and pass all three checks, `ContinuationTest` passes, and the directives are
documented and tested.

### Step 8 — Reload (about 3,800 lines)

**Goal.** `vm.reload(sources)` and `installReload` replace and add modules in a live VM: the state goes through the
in-memory round trip, kept objects follow design 11.2 by deep fingerprints, subscriptions pass by identity, and a
failure before the switch leaves the VM unchanged.

**Design:** 11.1–11.4, 11.5 phases 1–4 (without the journal), 11.6, 2.2, 15 (E0304), R2-S2 (except rollback), R2-S6,
R2-m9, R2-m10; interim rules. **Read:** `docs/design/05-03-class-loading.md`, `05-05-calls.md`,
`05-08-modules-and-global-scope.md`, `05-09-redefinition.md`, `05-10-snippets.md`, `05-11-threading-and-snapshots.md`;
classes `Engine`, `Vm`, `internal/compiler/BatchCompiler`, `Compiler`, `internal/vm/GlobalState`, `GlobalEntry`,
`Dependency`, `PublicationUses`, `internal/runtime/ModuleInstaller`, `ModuleLinks`, `VmRuntime`, `VmSnippetCache`,
`support/FunctionSlot`, `EventRegistry`, `Subscription`; steps 2–6's writer (identity table), decoder, matcher,
binder, `StateRestorer`.

**Classes.**

- `Engine.compileReload` (HR1: replacements compiled without the replaced modules' interfaces and publications;
  additions; E0304's installed-importer cycle; modules marked as reload-compiled; `install` and `installReload` refuse
  the other kind), `Vm.installReload`, `Vm.reload`.
- `internal.runtime.ReloadInstaller` *(proposal)*: phase 1 (HR3 and HR4 collecting every difference into one
  `DefinitionsChangedException`; HR5 through the round trip with the identity table, refinement 8; new units defined,
  linkage resolved), phase 2 (switch: kept cells, call sites, slots retargeted by 11.2's table, each kept slot taking
  its bound identity; changed slots and call sites retired; subscriptions' handlers set to their rebuilt values;
  publications), phase 3 (per module in batch dependency order: new initialisers, then declared handlers), phase 4
  (retire, release, recount). A throwable in phases 2–3 marks the VM unusable (interim rule).
- `FunctionSlot`: a settable identity for kept slots (runtime only).
- `VmInvariants` after every reload also checks that no live slot or call site targets a method of a replaced unit
  (retired ones excepted) and that every kept slot's identity is in the current function tables.

**Tests.**

- `HotReloadTest` *(proposal)*: design 16.4's success cases (with and without layout changes; importers outside the
  batch unchanged and changed, refused with the VM unchanged and every difference listed; a batch with importers;
  additions only; publications kept, changed, removed with snippet relinking; a replaced host function kept and
  dropped; `vm.function` handles; handlers replaced at their position); type safety (a Java-held callback capturing
  `List<Damage>` across a `Damage` layout change traps `function unavailable`; a struct-parameter function value; a
  substituted lambda whose two reference captures swapped, R2-S6); subscriptions (a handler of a module outside the
  batch cancelled through a VM-held handle and a Java-held frozen copy after a reload, R2-S2); identity (reload with a
  substitution, save, restore with the same code under a fail-everything migration: no mismatch, S8); order (S9);
  E0304's reload case; old units unload (weak reference cleared); and the interim
  `aFailedReloadLeavesTheVmUnusableUntilRollbackExists`.
- `SchemaEvolutionTest`: every case it has, run through `installReload` too, with the same outcomes (one mechanism).

**Deliberate break.** Keep slots whose type *names* match instead of deep fingerprints; report which test caught it
(expected: the `List<Damage>` callback case).

**Done when** every success case of 16.4 passes, every evolution case gives the same outcome through restore and
reload, and old units unload.

### Step 9 — Reload atomicity (about 2,800 lines)

**Goal.** A reload that fails after phase 1 leaves the VM as it was, except the documented effects of new
initialisers; host code cannot change modules or definitions during phases 2–4.

**Design:** 11.5 (journal table, rollback, documented exceptions), SP3, R2-S2 (rollback), R2-S7, 23 (first risk).
**Read:** `docs/design/05-02-generated-code-and-vm-state.md`, `05-10-snippets.md`; classes `internal/vm/GlobalState`
(`redefinitionSwitchPoint`, `retire`), `VmSnippetCache`, `internal/runtime/VmRuntime` (`modulesByName`,
`installations`, `pathValues`), `support/EventRegistry` (`subscriptions` counter, `cancelInstallation`), `Subscription`
(`withdraw`); step 8's `ReloadInstaller`.

**Classes.**

- `internal.runtime.ReloadJournal` *(proposal)*: one entry kind per row of design 11.5's table (call-site, host
  call-site and slot targets; slot identities; root cells; registry arrays and counters; subscription handler values;
  `modulesByName` and `InstalledModule` records; the `installations` counter; definitions, publications, retirements
  and dependant registrations; `pathValues` and converters' caches; struct-global bridges and `GlobalEntry` cells; the
  generator; writable host variables; the switch point). Each entry restores itself; replay runs backwards.
- Rollback: replay; withdraw only subscriptions created after the journaled counters; retire the new slots; release
  the new cells; invalidate the switch point again; rethrow. The switch point is invalidated in phase 2 when a
  publication changes (R2-S7).
- SP3 for reload phases 2–4. The interim unusable rule for reload is removed.

**Tests.**

- `ReloadRollbackTest` *(proposal)*: for each phase-2 and phase-3 failure point (a test hook through `RuntimeHooks`
  that throws at each journal entry in turn, and an initialiser trap), with initialisers without effects: a save before
  and after gives the same bytes, `VmInvariants` hold, the old code runs; a pre-existing subscription survives, also
  one whose handler was rebound to a new slot (S6, R2-S2); a snippet evaluated in phase 3, the reload fails, the
  handle works on the old definitions (R2-S7); one test per documented exception; each SP3 method called from a host
  function during phase 3 throws.
- `HotReloadTest`: the interim test replaced by `aFailedReloadLeavesTheVmAsItWas`.

**Deliberate break.** Drop the registry counter's journal row; then, separately, skip the second switch-point
invalidation; report which tests caught each (expected: the pre-existing subscription case; the snippet case).

**Done when** a failure at every journal entry leaves the VM as it was and every documented exception has its test.

### Step 10 — Reload directives and the round-trip pass (about 2,400 lines)

**Goal.** Script tests can reload, expect reload errors, and every file of the suite is also run with save and
restore at its section boundaries.

**Design:** 16.6 (`// reload:`, `// expect reload error:`, `// setup: no round trip`, the round-trip pass, opt-out
categories, `reload/`), S14. **Read:** `script/src/test/scripts/README.md`; classes `testsuite/TestScriptParser`,
`SetupDirectiveParser`, `StandardTestHost`, `ScriptSuiteTest`, `ScriptSuiteCoverageTest`, `TestFixtures`,
`fixtures/` (the fixture classes and their codecs), step 7's directives.

**Classes.**

- Directives `// reload: name` (consecutive reload sections form one batch, reloaded with `vm.reload`) and `// expect
  reload error: message` (the runner checks a save before and after gives the same bytes), and `// setup: no round
  trip` with its required reason comment. Parser, runner, README rows, `TestScriptParserTest`, `StandardTestHostTest`.
- Fixture codecs (by id against the same fixture instances) for the fixture classes held in VM state.
- The **round-trip pass** in `ScriptSuiteTest`: a second run of every file with save and restore after each module
  and snippet section and at the end, re-declaring host bindings with the same fixture instances; same outputs and
  traps, equal final bytes. Opt-outs only for design 16.6's categories, each file with its reason.
- Directory `reload/`: reloads, evolution through `// reload:`, rollback, E0304's reload case, every `Mismatch`
  description reachable from a script.

**Tests.** The directives' parser and runner tests; `reload/` scripts (about 40); the pass itself.

**Budget.** Measure the pass (target share 6 s). If over, first save and restore only at the end for files without
module state, then at the end only for all files (design 16.6's fallback), recording the measurement and the change as
an amendment.

**Deliberate break.** Make the pass give the new VM fresh fixture instances; report how many files fail and how
(expected: fixture state lost, or codec lookups by id failing).

**Done when** every file passes both runs or is opted out with a design 16.6 reason, and the budget holds.

### Step 11 — Benchmarks and the example (about 1,800 lines)

**Goal.** Save, restore and reload are measured against hand-written Java baselines, and the save-and-resume example
runs.

**Design:** 17, 16.7, refinement 7. **Read:** `docs/milestones/06-modules-functions-events/benchmarks.md` (the noise
rule and the report's form); `script-benchmarks/src/main/java/be/imgn/script/benchmarks/` (`EventBenchmark`,
`ModuleBenchmark`, `Scripts`); `script-examples/src/main/java/be/imgn/script/examples/` (one existing example, e.g.
`events`).

**Classes.** `SaveBenchmark` (`save`, `restoreState` as refinement 7 computes it, `restoreInstall`,
`bytesPerElement`, allocation) with its Java baselines; `ReloadBenchmark` (`reload` time and allocation, `endToEnd`);
reruns of the earlier benchmarks; `docs/milestones/07-serialization-hot-reload/benchmarks.md` with the numbers, the
thresholds of design 17 and any miss recorded for the implementation review (never tuned to pass). The example
`be.imgn.script.examples.saves` of design 16.7 with its test.

**Tests.** The example's test (uninterrupted run equals the saved, restored and continued run; the patched module;
the reload); the benchmarks' smoke tests if the module has them.

**Done when** the benchmarks run and their report is written, and the example and its test pass.

### Step 12 — Documents and final check (about 3,000 lines of documentation; may make two commits)

**Goal.** The language reference and the design chapters describe the code as built; the milestone is checked end to
end.

**Design:** 22, 20, 21; every amendment of this plan. **Read:** `docs/design/README.md`, `docs/language/README.md`,
the chapters named below, the Traceability table, "Amendments during implementation".

**Documents.**

- Language reference: 02 (what restore and reload run; `let` versus `const`), 06 (6.11: binding of saved function
  values, substitution, `function unavailable` after a reload), 09 (9.9; capacity not part of a value), 10 (10.10:
  opt-in, codecs, Java-typed host variables), 11 (reload of modules, positions), 12 (handlers on reload and restore),
  15 (`function unavailable` causes); the index.
- Design: **`05-13-serialization-and-hot-reload.md` rewritten** to describe the code as built (format, decoder,
  matcher, binding, restore, reload, journal); `02-public-api.md` (the API table above); 05-01, 05-02, 05-03, 05-08,
  05-09, 05-12, 05-14, 05-15, 05-17, 06-testing as design 22 lists; the index.
- `docs/DIAGNOSTICS.md` (E0304's case, if step 8 did not finish it), the suite README (checked complete), the root
  `README.md` status line (milestone 7 done).

**Final check.** `./mvnw -B clean verify` and javadoc green; every row of the Traceability table has its test; every
amendment carried into the documents; the build time against the budget, reported with the per-class times.

**Done when** the documents describe the code and the final check passes.

## Risks

- **Rollback of reload misses a holder** (a slot left retargeted, a registry entry withdrawn, a snippet handle on
  released cells). Mitigation: reload's success path (step 8) is built and tested before atomicity; the journal is
  one class with one entry kind per row of design 11.5's table; `ReloadRollbackTest` fails at every journal entry in
  turn; the deliberate breaks of step 9. Steps 8, 9.
- **Hostile input finds an unchecked count, an untyped reference or a stray exception.** One decoder (6.3), built
  before any building code; truncation and mutation at every offset, fuzzing with an allocation bound, the hand-written
  files of 16.5 and both review rounds; the oracle extended to restore in step 5; deliberate breaks in step 3. Steps 3,
  5.
- **Binding surprises** (an edit rebinding a value to a neighbour). The sibling assignment in one class with the
  insertion, rank and ambiguity cases; `DEFAULT` refuses ambiguity; the success report. Step 6.
- **The state schema or deep fingerprints out of step with the runtime** (a stale layout running new code).
  `ModuleStateSchemaAgreementTest` over the whole suite; the deep-fingerprint cases; the deliberate break of step 1;
  `HotReloadTest`'s type-safety cases. Steps 1, 8.
- **Exponential or quadratic work** (nested sums, collisions). Plans per pair with work lists, the probe budget
  charged per compared unit, the 31-nested-sums and collision tests with time bounds. Steps 2–5.
- **Build time** beyond the budget. Shares per test, measured by the adding step, sampling before any reduction of
  kinds. Steps 3, 5, 7, 10.
- **Large steps** (4, 8 and 3 are the largest). Each has a green cut point: step 4 can stop after types and variables
  (host variables, codecs and host arrays second); step 8 after replacements without publications; step 3 after the
  parse-only rules with the hostile harness. A second commit by the same agent, recorded as an amendment.
- **Golden files regenerated by mistake.** The rule above, in `GoldenSaveTest`'s Javadoc; the generator is opt-in.
  Steps 7–12.
- **Codecs not deterministic or idempotent** break D1 and D3 silently. Documented (K2); the fixtures' codecs are tested
  for byte equality by the round-trip pass. Steps 2, 10.
- **Misnamed classes in this plan.** Names marked *(proposal)* may be replaced by a better or existing class, recorded
  as an amendment. Every step.

## Traceability

### Design sections

| Design section | Step | Main tests |
|----------------|------|------------|
| 1 Decisions | all | — |
| 2.1 C1, C2 | 5 | `RestoreTest` (modules from the host; bindings re-declared) |
| 2.2 Consequences | 5 (restore), 8 (reload), 6 (unavailable values) | `RestoreTest`, `HotReloadTest`, `SaveRoundTripTest` |
| 3.1 Inventory | 2 (written), 5 (restored) | `SaveWriterTest`, `SaveRoundTripTest` |
| 3.2 SP1 | 2 (save), 5 (restore), 8 (reload) | `SaveRefusalTest`, `RestoreTest`, `HotReloadTest` |
| 3.2 SP2 | 2 | `SaveRefusalTest` |
| 3.2 SP3 | 2 (save), 5 (restore), 9 (reload) | `SaveRefusalTest`, `RestoreTest`, `ReloadRollbackTest` |
| 4.1 FMT1–FMT3 | 2, 3 | `SaveWriterTest`, `SaveParseTest`, `HostileSaveTest` |
| 4.2 primitive encodings, empty constants, unavailable values | 2, 3, 5 | `SaveWriterTest`, `SaveRoundTripTest` |
| 4.3 FMT4, FMT5 | 2 (write), 3 (read), 4 (plans) | `SaveWriterTest`, `SaveDeterminismTest`, `ConversionPlanTest`, `HostileSaveTest` |
| 4.4 schema, FMT6, order | 1 (data), 2, 3 | `ModuleStateSchemaTest`, `SaveWriterTest`, `HostileSaveTest` |
| 4.5 object kinds, derived immortality | 2, 4 | `SaveWriterTest`, `SaveRoundTripTest` |
| 4.6 FMT7, FMT8 | 2, 3 | `SaveDeterminismTest`, `HostileSaveTest` |
| 4.7 roots, registry lists | 2, 3, 5 | `SaveWriterTest`, `HostileSaveTest`, `RestoreTest` |
| 4.8 Java table | 2, 3, 4 | `SaveWriterTest`, `CodecReadTest` |
| 4.9 generator, host arrays | 1, 2, 5 | `DeterministicRandomTest`, `SaveRoundTripTest` |
| 4.10 D1, canonical writer | 2, 3 | `SaveDeterminismTest`, `SaveParseTest` |
| 4.11 FMT9, fingerprints frozen, coroutine room | 2, 3, 7 | `HostileSaveTest` (version, kind 4), `GoldenSaveTest` |
| 5.1 walk | 2 | `SaveWriterTest`, `SaveDeterminismTest` |
| 5.2 W1, W2 | 2 | `SaveRefusalTest` |
| 6.1 V1–V12 | 3 (parse), 4–5 (build) | `HostileSaveTest`, `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest` |
| 6.2 V13, V14 | 3, 4 | `InvalidSaveExceptionTest`, `StateMatcherTest` |
| 6.3 one decoder | 3, 4, 8 | `SaveParseTest`, `HotReloadTest` |
| 7.1, 7.3 schema, function table, deep fingerprints | 1 | `ModuleStateSchemaTest`, `ModuleStateSchemaAgreementTest`, `DeepLayoutFingerprintTest` |
| 7.2 B1–B7 | 4–5 (interim), 6 | `FunctionBindingTest`, `SchemaEvolutionTest` |
| 8.1 K1–K3, host responsibilities | 2, 4 | `CodecRegistrationTest`, `CodecReadTest` |
| 8.2 K4, K5 | 2, 4 | `CodecRegistrationTest`, `SaveRoundTripTest` |
| 8.3 K6, K7 | 2 | `SaveWriterTest`, `SaveRoundTripTest` |
| 8.4 K8 | 2, 5 | `CodecRegistrationTest`, `SaveRoundTripTest` |
| 9.1 X1–X5 | 4 | `StateMatcherTest`, `ConversionPlanTest` |
| 9.2 outcomes, X6–X8 | 4, 6 (functions), 8 (through reload) | `StateMatcherTest`, `SchemaEvolutionTest` |
| 9.3, 9.4 modules, variables, renames | 4, 6 | `StateMatcherTest`, `FunctionBindingTest` |
| 9.5 hook, X9–X11 | 4, 6 | `StateMatcherTest`, `FunctionBindingTest` |
| 9.6 reports | 4, 6 | `StateMatcherTest`, `FunctionBindingTest` |
| 10.1–10.3 restore | 5 | `RestoreTest` |
| 11.1 HR1, HR2 | 8 | `HotReloadTest` |
| 11.2 model | 8 | `HotReloadTest` |
| 11.3 HR3–HR5 | 8 | `HotReloadTest`, `SchemaEvolutionTest` |
| 11.4 round trip | 8 | `HotReloadTest` |
| 11.5 phases, journal, rollback | 8 (phases), 9 | `ReloadRollbackTest` |
| 11.6 relation to 5.9 | 8 | `HotReloadTest` (replaced host function refused) |
| 12 D2–D6 | 5, 7 | `SaveRoundTripTest`, `ContinuationTest` |
| 13 public API, threads, exceptions | 2–6, 8 | every API test; messages word for word |
| 14 sandbox | 3, 5, 6 | `HostileSaveTest` (no class loaded, typed references, read-only host variables) |
| 15 diagnostics, traps | 8, 10 | `HotReloadTest`, `reload/` |
| 16.1 | 5 | `SaveRoundTripTest` |
| 16.2 | 7 | `ContinuationTest` |
| 16.3 | 6, 7 | `GoldenSaveTest`, `SchemaEvolutionTest` |
| 16.4 | 8, 9 | `HotReloadTest`, `ReloadRollbackTest` |
| 16.5 | 3, 5 | the four hostile classes |
| 16.6 | 7, 10 | `TestScriptParserTest`, `StandardTestHostTest`, `saves/`, `reload/`, the pass |
| 16.7 | 11 | the example's test |
| 17 | 11 | `benchmarks.md` |
| 19, 20, 21, 22 | 12 | documents |
| 23 risks | Risks above | — |
| 24 questions | decided; carried into the chapters by step 12 | — |

### Rule ids

| Rules | Step | Test |
|-------|------|------|
| C1, C2 | 5 | `RestoreTest` |
| SP1, SP2, SP3 | 2, 5, 8, 9 | `SaveRefusalTest`, `RestoreTest`, `ReloadRollbackTest` |
| FMT1, FMT2, FMT3 | 2, 3 | `SaveWriterTest`, `HostileSaveTest` |
| FMT4, FMT5 | 2, 3, 4 | `SaveWriterTest`, `ConversionPlanTest`, `HostileSaveTest` (31 nested sums) |
| FMT6 | 2, 3 | `SaveWriterTest`, `HostileSaveTest` (a type twice) |
| FMT7, FMT8 | 2, 3 | `SaveDeterminismTest`, `HostileSaveTest` (forward, self, typed references) |
| FMT9 | 3, 7 | `HostileSaveTest` (later version), `GoldenSaveTest` |
| D1 | 2 | `SaveDeterminismTest` |
| D2–D6 | 5, 7 | `SaveRoundTripTest`, `ContinuationTest` |
| W1, W2 | 2 | `SaveRefusalTest` |
| V1–V8, V10–V12 | 3 (parse), 5 (restore oracle) | `HostileSaveTest`, `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest` |
| V9 | 3, 4 | `HostileSaveTest` (duplicates, collisions with prefix), `StateMatcherTest` (X7) |
| V13, V14 | 3, 4 | `InvalidSaveExceptionTest`, `StateMatcherTest` |
| B1–B7 | 6 (4–5 interim) | `FunctionBindingTest`, `SchemaEvolutionTest` |
| K1–K8 | 2, 4, 5 | `CodecRegistrationTest`, `CodecReadTest`, `SaveRoundTripTest` |
| X1–X11 | 4, 6 | `StateMatcherTest`, `ConversionPlanTest`, `FunctionBindingTest` |
| HR1–HR5 | 8 | `HotReloadTest` |
| R2-S1, R2-S3, R2-S8, R2-m3 | 2, 3 | `SaveWriterTest`, `HostileSaveTest` |
| R2-S2 | 8, 9 | `HotReloadTest`, `ReloadRollbackTest` |
| R2-S4, R2-S5, R2-m11 | 1, 6 | `ModuleStateSchemaTest`, `FunctionBindingTest` |
| R2-S6 | 1, 8 | `DeepLayoutFingerprintTest`, `HotReloadTest` |
| R2-S7 | 9 | `ReloadRollbackTest` |
| R2-S9 | 4 | `StateMatcherTest`, `HostileSaveTest` |
| R2-m1, R2-m2, R2-m6 | 5 | `RestoreTest`, `SaveRoundTripTest` |
| R2-m4 | 2 | `SaveWriterTest` |
| R2-m5 | 4 | `CodecReadTest` |
| R2-m7, R2-m9 | 4, 5, 8 | `StateMatcherTest`, `RestoreTest`, `HotReloadTest` |
| R2-m8 | 7 | `GoldenSaveTest` |
| R2-m10 | 11 | `ReloadBenchmark` |
| R2-m12 | 2, 3 | `HostileSaveTest` (kind 4 rejected) |

### The brief's "Serialization" section

| Sentence of the brief | Step |
|-----------------------|------|
| A VM can be saved to and restored from a compact binary format of your own design. | 2, 3, 5 |
| Do not use JSON or any other text format, and do not use `java.io.Serializable`. | 2 (the writer), 12 (documented) |
| What is saved: all VM state, module state, handlers, function values, the generator, suspended coroutines. | 2, 5; coroutines reserved (FMT9, M10) |
| Decide and document how code is handled. | 5 (C1), 12 (05-13) |
| Java functions and bindings cannot be saved; the host re-declares them and the loader reconnects by name and type. | 4 (matching), 5 (restore) |
| Values of declared Java classes need a host-supplied codec registered with the engine. | 2, 4 |
| Saving a value with no codec fails with an error naming the path, never silently drops it. | 2 (W1, W2) |
| Host-owned data columns stay the host's responsibility unless the host opts in. | 2, 5 (K8) |
| Schema evolution: added, removed, changed type; defaults, explicit errors or hooks. | 4, 6 |
| Hot reload is the same problem; one mechanism for both. | 8 (`SchemaEvolutionTest` through both) |
| A magic number and a format version in the header, fixed endianness. | 2, 3 |
| No identity hash codes or hash iteration order; same state, identical bytes. | 2 (D1) |
| Untrusted input: validate everything, bound every allocation by the remaining input, never instantiate a class named by the file, fail with a clear error. | 3, 5 |
| Determinism across the boundary. | 5, 7 |
| Round-trip tests for every kind of value. | 5 |
| A test that continues after a round trip and compares with an uninterrupted run. | 7 |
| Committed golden files that pin the format for each version. | 7 |
| Schema-evolution cases. | 4, 6, 8 |
| Corrupted or truncated inputs that must fail cleanly. | 3, 5 |
| (Architecture) hot reload: old script classes unloadable; script state across a reload. | 8, 9 |
