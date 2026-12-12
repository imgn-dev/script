# Milestone 7: Serialization and hot reload — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N", its rules by their ids: FMT, V, B, K, X, HR, D, SP,
W, C). It has **13 steps**. Each step is delegated to one implementation agent with a fresh context, which reads the
standing brief it is given, the sections of this plan before "Steps", its own step and any amendment recorded under its
number, the design sections its step lists under **Design**, and the chapters and classes it lists under **Read** (each
directory of `docs/design/` and `docs/language/` has a `README.md` index), plus `script/src/test/scripts/README.md` when
it adds script tests. It works in the worktree `.claude/worktrees/milestone-7` on the branch `milestone-7`, and ends
with `./mvnw -B clean verify` and `./mvnw -B -Pfast javadoc:javadoc` green and **one commit** whose subject says what
now works (Conventional Commits, subject only, at most 50 characters, no body, no attribution lines); step 13 may make
two. Steps run one at a time, in order; each builds on the commits before it (`git log --oneline df77006..HEAD` lists
them). Where this plan and the standing brief differ (doc-comment width, commit range, step 13's two commits), this
plan is the authority. Each refinement in "Where the plan refines the design" overrides the design sections it names; a
step reads the design through them.

**A step that runs out of time** stops at a green, coherent point of its own list and commits it, reporting exactly
what remains. The orchestrator resumes **the same agent** for a second commit of the same step, recorded as an
amendment under that step. A step is never split into a new step number.

The chapters of `docs/design/` and `docs/language/` are drafts of record: where they disagree with `design.md`,
`design.md` wins, and step 13 rewrites them. A deviation from this plan found during implementation is recorded in a
section "Amendments during implementation" at the end of this file (the first amendment creates it), under the number
of the step it concerns, and the step's text is changed to say what was built; never made silently.

Review findings are cited by their ids (`R2-S4`, `R2-m9`, and round 1's `S6` to `S16`, `m17` to `m29`); each id
appears inline in `design.md` beside the rule it produced, so `grep -n "R2-S4" design.md` finds what to read.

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
  path: **`VmInvariants`** after every successful restore or reload, after every phase-1 failure (the VM unchanged) and
  after every rolled-back reload, but never on a VM marked unusable, where the test instead checks that every handle
  kind throws; **`BorrowChecks`** on the script suite; **`SandboxAudit`** and `ClassFile.verify` on every generated
  class, **`WarmUpCoverageTest`**, the systematic coverage tables of M5 and M6, and **`ScriptSuiteCoverageTest`** (every
  directory, fixture, diagnostic and trap kind documented and tested). A failure of any of them is a bug of the step,
  never a reason to exempt a file. If a check seems wrong, stop and record the question as an amendment.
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
  suite README for its directives and fixtures; the chapters are rewritten in step 13.

## Public API (complete; every step uses these names)

Package `be.imgn.script`, all `@since 0.1.0`:

| Type or member | Step | Notes |
|----------------|------|-------|
| `ValueCodec<T>`: `void write(T value, DataOutput output) throws IOException`, `T read(DataInput input) throws IOException` | 2 | public interface |
| `Engine.Builder declareCodec(String name, Class<T> type, ValueCodec<? super T> codec)` | 2 | K1: name an identifier, unique; one codec per class; forbidden classes rejected with `IllegalArgumentException` |
| `Engine.Builder saveHostArray(String name)` | 2 | K8: the host array must be declared (checked at `build()`) |
| `byte[] Vm.save()` | 2 | sections 3–5 |
| `final class SavedVm`: `static SavedVm parse(byte[] bytes)`, `int formatVersion()`, `List<String> moduleNames()` | 3 | immutable, thread-safe; keeps a copy of the bytes |
| `final class InvalidSaveException extends IllegalArgumentException`: `int offset()` | 3 | V13; thrown by `parse`, and by `restore` for the engine-dependent checks (refinement 4) |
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
| `HostVariableMissing(String path, String type, String reason)` | `host variable '%s' of type '%s' %s` (`is not defined`, `is now read-only`, `is now a constant`, `is now of a Java type`) |
| `HostVariableTypeChanged(String path, String savedType, String currentType)` | `host variable '%s' was of type '%s' and is now of type '%s'` |
| `TypeMissing(String type)` | `type '%s' is not in the current code` |
| `FieldMissing(String type, String field)` | `'%s' has no field '%s' in the current code` |
| `FieldAdded(String type, String field, String fieldType)` | `'%s' has a new field '%s' of type '%s' without a default` |
| `FieldTypeChanged(String type, String field, String savedType, String currentType)` | `field '%s.%s' was of type '%s' and is now of type '%s'` |
| `VariantMissing(String type, String variant)` | `'%s' has no variant '%s' in the current code` |
| `FunctionMissing(String function, String functionType, String reason, String path)` | `function '%s' of type '%s' %s, held at '%s'` (`is not in the current code`, `has another type`, `captures differ`; in a reload's report, path `<held by Java>`: `was retired by a reload: its layout changed`, `was retired by a reload: it is not in the current code`) |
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
| any use after a reload whose rollback failed (from step 10; before it, any reload that failed in phase 2 or 3, interim rules) | `IllegalStateException`: `this VM's reload failed; create a new VM` |
| broken between-calls invariant (SP2, a runtime bug) | `IllegalStateException`: `cannot save: <invariant>` |
| no codec (W1) | `IllegalStateException`: `cannot save: no codec for <binary class name> at '<path>'` |
| a codec throws during save (W1) | `IllegalStateException`: `cannot save: codec '<name>' failed at '<path>'`, cause the codec's exception |
| malformed bytes (V13) | `InvalidSaveException`: `invalid save at byte <offset> (<context>): <problem>`; context = section, then object index, type and field or element where known |
| file content the restoring engine refuses (a fieldless struct whose name is no componentless engine struct, V4) | `InvalidSaveException` from `restore`, phase 1, same message shape |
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
- **Identity mode** (refinement 9, step 8 only): Java table kind 2, an identity entry (a varint index into the
  round trip's identity table); a subscription object (kind 3) whose flag byte is 2 (active, kept by identity),
  followed by its event, owner and handler as usual and then a varint identity index. Bytes in this mode never leave
  the VM: a decoder given no identity table (`parse`, `restore`) rejects Java kind 2 and subscription flag 2 with
  `InvalidSaveException`.

## Order of the steps

The format and its hostile-input defence come first, so every later step runs on a reader that already refuses
malformed input; restore comes before the finer binding rules so that they are tested end to end; reload, the riskiest
part, comes after restore, in three steps (the core, then global definitions and unloading, then atomicity), so that
rollback is built on a reload that already works and finds every change in one place.

1. **State schema and deep layout fingerprints** (compiler side, and the schema on each installation).
2. **Writer and codecs** (`Vm.save`, the whole format written, codecs and host arrays on the write side).
3. **Decoder and hostile input** (`SavedVm.parse`, the file-only rules, the hostile-input harness).
4. **Matcher and evolution API** (conversion plans, the building sink into detached state, `Migration`).
5. **Restore** (phases, positions, registries, recount, the unusable VM; `SchemaEvolutionTest`; the oracle on restore).
6. **Function binding** (sibling assignment, substitution, function renames, the success report).
7. **Golden files, continuation, save directives and the suite round-trip check.**
8. **Reload core** (`compileReload`, checks, the round trip in identity mode, cells, call sites, slots, handlers,
   subscriptions).
9. **Reload of global definitions** (publications, the switch point, snippets, replaced host functions, bridges,
   unloading).
10. **Reload atomicity** (journal, rollback, SP3 for reload).
11. **Reload directives** (`// reload:`, `// expect reload error:`, `reload/`).
12. **Benchmarks and the example.**
13. **Documents and final check.**

## Diagnostics and traps

- **E0304** (step 8) gains its reload case: a replacement that imports, directly or not, an installed module outside
  the batch that imports the replaced module. Same template (`modules %s import each other: %s; move what both need
  into another module`), the chain naming the installed module; its `docs/DIAGNOSTICS.md` entry gains the case. Its
  test is a Java test (`HotReloadTest`), and a script under `reload/` from step 11.
- No new diagnostic code, no new trap kind. `function unavailable` is reached by more causes (B5, 11.2); its
  description stays `function unavailable` (refinement 2).

## Interim rules

Each rule names the step that ends it; that step changes or deletes the tests that pin it.

- **No restore before step 5.** Steps 2–4 test bytes (step 2), parsing (step 3) and decoding into detached state
  (step 4) through package-private entry points of `internal.save`; `Vm.restore` comes in step 5.
- **The hostile-input oracle** is parse-only in step 3 (`InvalidSaveException`, or `parse` succeeds), and covers only
  the cases `parse` can reject (refinement 4); step 5 adds the restore side of the oracle (16.5) and the cases only
  `restore` rejects.
- **Exact binding before step 6.** Steps 4–5 bind named functions by module and name (no rename), lambdas and handlers
  by equal fingerprint and whole function type with ranks (B2.1 only, without the enclosing-chain rules of R2-S4),
  path values by B3, unavailable values by B5, and **always apply B4's capture check** (equal capture name sets, else
  `FunctionMissing` `captures differ`; a type difference asked as `FieldTypeChanged` on the lambda), a soundness check
  that is never deferred. Anything else is `FunctionMissing` (`is not in the current code`). `LambdaSubstituted` is
  never produced, and `rename`, `rebind`, `unavailable`, `cancel` answers to `FunctionMissing` count as `fail` with the
  report's "not accepted" note. `FunctionBindingTest` (step 5) pins this; step 6 replaces it.
- **Reload failure before step 10.** In steps 8 and 9 a throwable in phase 2 or 3 of a reload marks the VM unusable, as
  a failed restore does (10.3), with its own message (`this VM's reload failed; create a new VM`);
  `HotReloadTest.aFailedReloadLeavesTheVmUnusableUntilRollbackExists` pins it; step 10 replaces it by the rollback
  tests.
- **Reload of global definitions before step 9.** In step 8, `installReload` refuses, with `DefinitionsChangedException`
  (`reloading a module that publishes, replaces a host function or holds a published struct variable comes later`), a
  batch whose replaced modules publish, replace a host function or hold a published struct variable, whose added modules
  publish, or that a snippet handle links to (`HotReloadTest.reloadOfGlobalDefinitionsIsRefusedForNow`); step 9 removes
  the refusal and the test.
- **The suite round-trip check** starts in step 7; reload sections are excluded from it until step 11 adds them.

## Where the plan refines the design

Each refinement is decided in the step named; step 13 carries them into the chapters.

1. **Thirteen steps.** Codecs and host arrays join the writer (step 2), the decoder (step 3) and the matcher (step 4)
   on each side; reload is three steps (8 core, 9 global definitions, 10 atomicity); the example joins the benchmarks
   (step 12).
2. **`function unavailable` keeps its description** (design 15 wanted the function and the reason in it; recorded in
   design 20.2). A trap's description is its kind's fixed text (`ScriptTrap`, `TrapKind`) and scripts pin it; adding
   detail is a public change to `ScriptTrap` no host asked for. The trap still names its module. So that a host can
   learn why a later call traps, the reload's success report lists every slot of a named function or lambda it
   retired as a `FunctionMissing` with path `<held by Java>` and reason `was retired by a reload: its layout
   changed`, or `was retired by a reload: it is not in the current code` when the new code has no function of its
   identity (a lambda whose body changed included; amendment 76); it is reported, not asked, since no other
   outcome exists (step 8).
3. **Packages and the boundary** (S6 of the plan review). Format, writer, decoder, sinks:
   `be.imgn.script.internal.save`; matcher, plans, binding: `be.imgn.script.internal.save.evolution`; restore and reload
   installation: `be.imgn.script.internal.runtime` (`StateRestorer`, `ReloadInstaller`, `ReloadSwitch`, `ReloadJournal`,
   proposals). `ModuleStateSchema` lives in `be.imgn.script.internal.vm` beside `ModuleInterface`, and `InstalledModule`
   holds it (step 1). The two packages meet `internal.runtime` through two public interfaces of `internal.save`,
   implemented in `internal.runtime`, so nothing package-private there becomes public:
   - `VmStateView` *(proposal, step 2)*: read-only, what the writer walks: modules in position order, each with its
     name, position, `ModuleStateSchema` and root cells; registries in event declaration order with their entries;
     the generator's state; writable host variables with their paths, types and cells; opted-in host arrays; an
     `isEmptyConstant` test; `keyText` for paths; the between-calls state (nesting, pin stack, arena, dirty counts).
   - `SlotProvider` *(proposal, step 4)*: what the building sink binds through: for a module name, its function table
     and a slot for an identity (one `ModuleLinks` per module, created in phase 1 and handed to the installation in
     phase 2), unavailable slots, the VM-wide empty constants, the declared events, codecs, enums and host variables
     of the restoring engine and VM.
4. **`parse` checks the file, `restore` checks the file against the engine and code** (S2 of the plan review).
   `SavedVm.parse(bytes)` has no engine: it does V1–V3, V4 without the engine-struct rule, V5, V7–V12 and V9 on the
   saved keys. `restore`'s phase 1 does the rest: V4's engine-struct rule (`InvalidSaveException`), V6's lookups, and
   every X and B mismatch (`StateMismatchException`). The hostile files of 16.5 are split accordingly in steps 3 and 5.
5. **Duplicate keys are checked with `MapStorage`'s own probing** (V9, S8 of the plan review). `MapStorage` gains a
   runtime-only builder that builds a map's index from key columns while charging every probe (1 plus the key units it
   compares) to a `ProbeBudget` *(proposal)* and reports a duplicate. `parse` runs it on the saved keys (and discards
   the index); the building sink runs it again on the converted keys and keeps the index, so no index of a loaded map
   is ever built uncharged, and both use exactly `MapStorage`'s hash and probe sequence.
6. **The two-argument `restore`** is `restore(save, modules, Migration.DEFAULT)`; there is no two-argument
   `installReload` (design 13.1); `reload(sources)` uses `DEFAULT`.
7. **The unusable flag** lives in `HostEntryState` (`failed`, checked in `enter`), plus explicit checks in `Vm`,
   `GlobalVariable`, `HostArray` and `VmRandom` (R2-m1).
8. **The `restoreState` benchmark** (design 17, S15) is `parse` + `restore` of the realistic save minus `parse` +
   `restore` of a save of the same modules with empty state (`restoreInstall`), both through the public API (a test
   hook that pre-installs modules is not reachable from the benchmarks module). Each VM is created with its host
   bindings in `@Setup(Level.Invocation)`; the gate compares the difference with the two scores' errors combined.
9. **Identity mode** (11.4, R2-S2; S7 of the plan review), step 8: the writer and the decoder take an identity table.
   Java objects go in it instead of through codecs; a subscription is written with its handler as usual **and** its
   identity index, and the decoder pairs the rebuilt handler with the original `Subscription` object, which phase 2
   updates. The encoding is in "Format constants"; `parse` and `restore` reject it.
10. **The suite round-trip check replaces design 16.6's second run** (decided after the plan review measured
    `ScriptSuiteTest` at 7 s of class time: a second run of every file would double it, against the build budget). At
    the end of each file's normal run, and between module sections where the runner already pauses and no snippet
    state is live, the runner saves, restores into a fresh VM with **the same `CompiledModule`s** and the same fixture
    instances, checks `VmInvariants`, saves again and asserts byte equality. It does not continue the file in the new
    VM. It still meets the brief: every file's end state is round-tripped and checked; continuing after a round trip is
    proved by `ContinuationTest` and by every file with `// setup: save and restore`, which continues in the restored
    VM. Its cost is measured in step 7 and its share set from that measurement.
11. **Hostile tests: every offset through `parse`, a sample through `restore`.** Truncation and mutation run every
    offset of every save of at most 2 KB through `parse`; of the inputs that parse, a seeded sample of 64 per save
    goes through `restore`. The fuzzer runs its 20,000 inputs through `parse` and a seeded sample of 500 of those that
    parse through `restore`. Every hand-written hostile file goes through both.
12. **One size limit**: golden saves and the saves the every-offset tests use are at most 2 KB each.
13. **Golden files** live in `script/src/test/resources/saves/v1/` (design 16.3) and are generated by an opt-in
    generator that **refuses to overwrite an existing `state.save`**. Design 16.3 says a golden file is never
    regenerated; the plan keeps that from the commit that creates it, and allows one exception while format 1 is
    unreleased: a deliberate change of format 1 before the milestone's final commit, recorded first as an amendment the
    orchestrator approves (the old file deleted by hand, then generated again). Before the commit of step 7, which
    creates them, they may be regenerated freely.
14. **Map key texts in paths** (W2) use `VmCounts.keyText`, truncated to 40 characters with `…`.

## Build-time budget

`./mvnw -B clean verify` takes about 80 seconds in the dev container today, `ScriptSuiteTest` about 7 s of it.
**Milestone 7 may add at most 20 seconds in total**; each costly test has its own share, measured by the step that adds
it from the full build's wall time and `script/target/surefire-reports/TEST-*.xml` (`time` of the class), and reported:

| Test | Step | Share | How it keeps within it |
|------|------|-------|------------------------|
| truncation and mutation (`SaveTruncationTest`, `SaveMutationTest`) | 3 (parse), 5 (restore sample) | 4 s | every offset through `parse` for saves ≤ 2 KB (three small saves and every golden); four byte changes per offset; 64 parsing inputs per save through `restore` (refinement 11) |
| fuzzing (`SaveFuzzTest`) | 3, 5 | 3 s | 20,000 inputs through `parse` from a fixed seed over 8 seed saves ≤ 2 KB; 300 through `restore` (amendment 40); `-Dsave.fuzz.count=N` for a manual run |
| hostile files (`HostileSaveTest`) | 3, 5 | 2 s | each case built once; the collision cases: 2^17 short keys (about 1 MB) and 2,048 keys with a common 1,000-unit prefix (about 2 MB), through `parse` and `restore`; each case's 2 s bound is the failure threshold for quadratic work, not its expected time (tens of milliseconds when linear); step 3 reports the class's time against the share |
| state schema agreement | 1 | 0.5 s | checked inside the existing suite run, beside `VmInvariants`, not a second walk |
| round trips, continuation, evolution, reload tests | 4–11 | 4.5 s | small modules; `ContinuationTest` saves at every `k` of 50 steps, the seeded generator 200 operations × 20 seeds |
| suite round-trip check (refinement 10) | 7 | measured; target 6 s | compiled modules reused; only installation, save and restore are added per file |

If a test exceeds its share, the step first samples (a seeded sample keeping the first and last 64 offsets and every
section boundary), then lowers counts, and records the measured times and the change as an amendment; it never removes
a kind of case. If the round-trip check exceeds 6 s, step 7 limits it to the end of each file, then records the share
it measured. If the milestone's total would exceed 20 s, the orchestrator decides before the next step.

## Golden files

- **Where:** `script/src/test/resources/saves/v1/<case>/` with `script.imgn` (modules in the suite's section format),
  `state.save` (≤ 2 KB) and `expected.txt` (the output of continuing).
- **The engine is fixed in `GoldenSaveTest`**: one declared class `Monster` with a codec `monster` (by id), one
  declared enum, one opted-in host array `particles` (`x: f32`, `alive: bool`), host variables `player.gold: i32` and
  `player.name: string`, and the standard print sink. Changing that engine changes the bytes and is a format-affecting
  change under the rule below.
- **Continuing:** each case's script exports `fn resume()`, which the test calls after restoring; its prints are the
  expected output.
- **How generated:** `GoldenSaveTest.generateTheGoldenFiles()`, enabled only by `-Dsaves.golden.output=<absolute path
  of saves/v1>` (`@EnabledIfSystemProperty`, as `MathGoldenTest`), writes the save and the expected output of every
  case that has no `state.save` yet, and fails for a case that has one. Its command is in the class's Javadoc.
- **Rule:** a step **never** regenerates a golden file to make a test pass. A failing golden test means the format or
  the state changed; a format change is a version change (FMT9: `saves/v2/`, old folder kept), except refinement 13's
  approved change of format 1 before the milestone ends.
- Golden scripts use literals and integer, string and collection operations only (R2-m8).

## Steps

Paths are relative to `script/src/main/java/be/imgn/script/` (main code), `script/src/test/java/be/imgn/script/`
(Java tests) and `script/src/test/scripts/` (script tests), unless they start with a module or `docs/`. Class names
marked *(proposal)* do not exist yet. Sizes count changed lines, tests included.

### Step 1 — State schema and deep layout fingerprints (about 2,600 lines)

**Goal.** Every compiled module carries the state schema the format and the matcher read: its variables, types with
field defaults, its full function table and deep layout fingerprints, all deterministic and checked against the
runtime; every installation holds its schema.

**Design:** 7.1, 7.3, 4.4 (what the schema must be able to say), 11.2 (what the deep fingerprints decide), R2-S4,
R2-S6; refinement 3. **Read:** `docs/design/05-02-generated-code-and-vm-state.md`, `05-08-modules-and-global-scope.md`,
`05-12-function-values-events-coroutines.md`; M6 design 1.6, 6.5 (`docs/milestones/06-modules-functions-events/
design.md`); classes `internal/compiler/CompilationResult`, `Compiler`, `InterfaceFingerprints`, `CanonicalSyntax`,
`internal/vm/TypeFingerprint`, `DefinitionFingerprint`, `ModuleInterface`, `internal/layout/Layouts`,
`LayoutDescription`, `Limits`, `internal/runtime/FunctionIdentity`, `ModuleLinks`, `InstalledModule`, `ModuleInstaller`,
`support/CaptureLayout`, `support/Storage`, `support/DeterministicRandom`, `CompiledModule`; the test
`testsuite/ScriptSuiteTest` (where `VmInvariants` runs).

**Classes** (as built; amendments 1 to 3).

- `internal.vm.ModuleStateSchema`, an immutable record computed by the compiler (`internal.compiler.StateSchemas`,
  with `FunctionTable` for the function table) and held by `CompilationResult.stateSchema()` (`null` for a snippet)
  and by `InstalledModule.schema()`: `variables()` in declaration order (`Variable`: name, script type, `let`/`var`,
  `hasInitializer` for a `$init$name` method, cell linkage names in layout order, deep fingerprint); `types()` in
  declaration order (`TypeLayout`: the type, its `LayoutDescription`, the **field defaults** of a struct as their
  folded `BoundExpression`s, deep fingerprint); the **function table**: `functions()` (`NamedFunction`: identity,
  function type, `exported`, `MethodRef` name and descriptor, deep fingerprint), the module initialiser first
  (`<module initialiser>`, `$initialize()V`), then named functions, methods and operators in source order;
  `lambdas()`, **every lambda literal**, inlined and direct ones included, in source order (`Lambda`: identity with
  its fingerprint, function type, logical captures in capture order, the physical capture layout as a
  `CaptureShape`, the value method `(FunctionValue, P...)R` or `null` for an inlined or direct lambda, deep
  fingerprint); `handlers()` (`Handler`: identity, event path, function type, **body fingerprint**
  (`CanonicalSyntax.handlerFingerprintOf`, computed as a lambda's is), method, deep fingerprint). Types are the
  checker's: two compilations compare by names and fingerprints, never by `equals`.
- **Deep layout fingerprints**: `internal.vm.DeepLayoutFingerprint`, one instance per compilation, which memoises
  each type's layout text and each type's fingerprint; `ofType(Type)` and `ofFunction(FunctionType, captures,
  CaptureShape)` return a `long`, the 64-bit SHA-256 prefix of a canonical text: the type (or the function type),
  for a function its captures by name with their types (sorted by name) and its **physical capture layout** (per
  kind the scalar names in array order, and the counted reference captures), then the layout of every struct and sum
  type of a module reached through fields, variants, `Option`, `Result`, collections and function types, each as
  `TypeFingerprint.of(symbol, field text)` writes it without defaults (`TypeFingerprint` now holds the per-type parts
  and `typeArgumentsOf`, which `InterfaceFingerprints` also uses, unchanged in output).
- `Storage.isEmptyConstant()`, set by `ColumnStorage.createEmpty` and `MapStorage.createEmpty`, which only an
  installation's empty storages (`VmRuntime`), and the warm-up, use; runtime only.
- `DeterministicRandom.state()` and `restoreState(long)`; runtime only.
- Test code: `internal.runtime.StateSchemaAgreement`, beside `VmInvariants`, which the suite runner calls after each
  module section it installs; test accessors `VmRuntime.module(String)`, `ModuleLinks.hasCell` and `cellCount`.

**Tests.**

- `internal.vm.ModuleStateSchemaTest`: schemas of modules with every kind of variable, type, default,
  method, operator, nested lambda (curried factory, a value lambda inside an inlined one, a direct lambda) and handler;
  equal for two compilations; ordinals as M6 1.6 counts them.
- The agreement check, in the suite run: each schema variable against its cells (kind and number, linkage names, in
  layout order), its initialiser method, each function-table entry with a method against the module class, each
  function constant, lambda constant, lambda slot (with its capture layout) and handler of the module's own linkage
  against the table, and unique identities (risk 4); and `StateSchemaAgreementTest` showing that it reports each kind
  of wrong schema.
- `DeepLayoutFingerprintTest`: equal for unchanged code; changed by a field reordered, retyped, added or
  removed at any depth (through `List<Damage>`, `Option`, a function type), by a variant added, by two reference
  captures swapped, by a counted flag; unchanged by a body edit, a default change (defaults are not layout), a method
  added.
- `DeterministicRandomTest`: `restoreState(state())` continues the sequence.
- `ColumnStorageTest`, `MapStorageTest`: only the empty storages are empty constants; `VmInvariants` checks that each
  installation's empty storage is one.
- `operators/lambdasInOverloadedOperators.script` (amendment 1).

**Deliberate break.** Compute the capture part from the sorted capture names instead of the physical order; report
which test fails (expected: the swapped-captures case).

**Done when** every compiled module and installation carries its schema and fingerprints, the agreement check passes
over the whole suite within its share, and nothing else changes behaviour.

### Step 2 — The writer and codecs (about 3,600 lines)

**Goal.** `vm.save()` writes the whole format of design 4, deterministically, with codecs, declared enums and
opted-in host arrays, and refuses what it cannot save with the path.

**Design:** 3, 4.1–4.11, 5, 8.1–8.4 (write side), 12 D1, 13.3 (save rows), SP1, SP2, SP3 (save), R2-S1, R2-m4;
refinement 3 (`VmStateView`), 14. **Read:** `docs/design/05-01-engine-and-vm.md`,
`05-02-generated-code-and-vm-state.md`, `05-15-declared-java-classes.md`, `05-17-host-arrays.md`,
`docs/language/09-collections.md` (9.9), `10-java-integration.md` (10.10); classes `Vm`, `Engine` (`Builder`),
`internal/runtime/VmRuntime`, `VmCounts` (`keyText`, `recount`), `HostEntryState`, `VmEvents`, `HostArrays`,
`InstalledModule`, `support/ColumnStorage`, `MapStorage`, `FunctionValue`, `FunctionSlot`, `Subscription`,
`EventRegistry`, `ColumnShape`, `internal/vm/GlobalState` (host variables), step 1's `ModuleStateSchema`.

**Classes.**

- `ValueCodec`, `Engine.Builder.declareCodec`, `Engine.Builder.saveHostArray` (K1, K8), `Vm.save()`.
- `internal.save.VmStateView` (refinement 3), implemented in `internal.runtime`.
- `internal.save.SaveFormat` (the constants above), `SaveOutput` *(proposal: little-endian growing buffer, varints,
  strings with back-references)*, `SaveWriter` *(proposal)*: the walk of 5.1 with work lists (post-order objects,
  pre-order types, first-meeting numbering, events in engine declaration order), FMT4 sequences with pruned variants
  and the one-byte fieldless struct, the Java table (K4 codec choice, K5 enums, K6 identity), the registry lists, the
  generator, host arrays by name, CRC32C. (Identity mode comes in step 8.)
- SP1 and SP3 for save: refused unless between calls; while save runs every VM method throws (a flag beside
  `HostEntryState`'s nesting). SP2: recount if dirty; assert empty pin stack and arena.
- W1 and W2 errors with paths.

**Tests.**

- `internal.save.SaveWriterTest`: exact bytes (hex) of a VM with no module, one `i32` variable, a string repeated
  (back-reference), a `-0.0` and a NaN (canonical), a struct, a three-variant enum where only one variant is selected
  (nothing written for the others), a fieldless engine struct (one 0 byte per value, as a field and as elements:
  amendment 9), a `List<i32>` shared by two variables (one object, two references), a map with removed and
  re-inserted keys (live entries in insertion order), a capturing lambda, a cancelled subscription shared by two
  handles, a declared enum constant, a codec value written once for two holders, and two events declared `b` then
  `a` met only in registry lists (numbered `b`, `a`: engine declaration order, R2-m4); as built also strings in both
  encodings, host variables with an opted-in host array, and an unavailable value of a failed installation.
- `SaveDeterminismTest`: saving twice gives the same bytes; two VMs built by the same script give the same bytes,
  also when objects, strings and Java objects are created in another order and a map has holes; every value kind of
  16.1 the writer meets saves alike from two VMs; 200 Java objects are numbered in walk order; the `x = [x, x]`
  40-times case (as `Node` lists, amendment 9) gives 41 objects; 31 nested two-variant enums in a `List` of 1,000
  elements save in linear time and size.
- `SaveRefusalTest`: W1 for a Java object without codec (message with path through a field, a variant field,
  an element, a map value with its key text, a capture, a subscription's handler), a codec that throws (cause
  kept), a Java proxy stored back; SP1 from a host function, a callback, a trap listener and a codec; SP3: a codec
  calling the VM; SP2: dirty counts recounted by save (the bytes equal those after an explicit recount), and a broken
  invariant (a pin left on the stack through a `RuntimeHooks` test hook) refused with its message.
- `CodecRegistrationTest`: K1's rejections (duplicate name, two codecs for a class, `String`, a record mapped as a
  struct, a forbidden type), K4's choice (class, superclass, interface breadth first), `saveHostArray` of an
  undeclared array.

**Deliberate break.** Number Java objects by iterating a `HashMap` instead of the walk order; report which test caught
it (expected: `SaveDeterminismTest` or `SaveWriterTest`).

**Done when** every value kind of 16.1 can be saved, the bytes are those of the design, and every refusal names its
path. **As built:** amendments 4 to 9.

### Step 3 — The decoder and hostile input (about 3,800 lines)

**Goal.** `SavedVm.parse` validates any byte array against every file-only rule, with bounded memory and time, and
nothing but `InvalidSaveException` escapes it; the decoder's sink contract is the one the building sink will use.

**Design:** 6 (V1–V14), 4 (every structure the decoder reads), 13.2 (`parse` off-thread), 14, 16.5, R2-S1, R2-S8,
R2-m3; refinements 4, 5, 11, 12. **Read:** `docs/design/05-14-determinism.md`, `06-testing.md`; classes of step 2
(`SaveFormat`, `SaveWriter`, `SaveOutput`), `support/MapStorage` (`emptyIndex`, `firstSlot`, `maximumEntries`, the
probe loop), `ColumnStorage` (`maximumLength`), `Limits`, `internal/runtime/SandboxAudit` (the scanning pattern).

**Classes** (as built: amendments 10 to 12).

- `SavedVm`, `InvalidSaveException` (public API).
- `internal.save.SaveInput`: bounds-checked reads, varints of at most 5 bytes into `long`, counts checked against the
  bytes left before any allocation, the file's one string table, offsets and a `DecodeContext` for messages.
- `internal.save.SaveDecoder`: one decoder over the sections, which checks every file-only rule itself and delivers
  checked data into a `SaveSink` (amendment 10), with its readers `SchemaReader`, `FunctionEntryReader`, `TypeTable`
  (V4, V5, FMT6), `SequenceReader` (FMT4, FMT5 with a frame stack), `ObjectReader` and `ObjectTable` (V7, V10, V11),
  `SavedKeys` (V9), `RootReader` and `HostArrayReader`. The sink's callbacks (amendment 11):
  - `schema(SavedSchema)` once, before anything else, with the type, function, event, codec and enum tables;
  - `modules(...)` and `hostVariables(...)` with the directory;
  - `codecValue(index, codec, block)` or `enumConstant(index, enumClass, name)` for each Java table entry, all before
    any object;
  - per sequence (`SequenceListener`): `beginSequence(typeIndex, count)`, `tagColumn(byte[])`,
    `beginVariant(variantIndex, selectedCount)`, bulk column reads `intColumn(int[])`, `floatColumn(float[])`,
    `boolColumn(boolean[])`, `stringColumn(String[])`, `referenceColumn(int[] references)`, `endSequence()`;
  - per object: `beginList`, `beginMap`, `beginFunction` or `beginSubscription`, the sequences of its content,
    `endObject(index)` (post-order: every referenced object has ended before);
  - `moduleVariable(module, variable)` and `hostVariable(index)`, each with its value's sequence,
    `registryList(eventIndex, objectIndices)`, `generator(long)`, `beginHostArray(name, length)` and `hostColumn`,
    `end()`.
- `DirectorySink`: the sink of `parse`, which keeps the module names and nothing else.
- The file-only rules (refinement 4): V1; V2 counts before allocation; V3 indices; V4 types (FMT6 each type once;
  the engine-struct rule is step 5's); V5 containment depth and cycles with a work list; V7 backward and referenced;
  V8 (no counters read); V9 with `MapStorage`'s budgeted index builder on the saved keys (refinement 5); V10
  registries; V11 references typed, captures only on lambdas, `f = 1` only for a function without captures, `f = 3`
  malformed; V12; identity-mode encodings rejected; and the rules of amendment 12.
- `MapStorage`'s runtime-only budgeted index builder (`loadingIndex`, `indexLoadedKeys`), `KeyEquality` and
  `ProbeBudget` (refinement 5).
- Test support: `SaveFileBuilder` writes arbitrary sections and recomputes the CRC, `SaveBytes` and `SaveParts` the
  pieces of hand-written hostile files; `RecordingSink` records every callback; `SaveSeeds` holds the saves of at
  most 2 KB the every-offset tests use; `ParseOracle` and `AllocationMeter` parse under the oracle.

**Tests** (as built: amendment 13).

- `SaveParseTest`: every save step 2's tests write parses; `formatVersion()`, `moduleNames()`; non-minimal
  varints and repeated strings are accepted (the reader does not police canonicity, 4.10); `parse` on another thread
  while the VM runs (13.2).
- `SaveDecoderTest`: the `RecordingSink`'s callbacks for a few saves, in order (schema first, Java table
  before objects, objects in post-order, bulk columns whole), so step 4 only adds a sink.
- `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest`, `HostileSaveTest`, under the parse-only
  oracle, with `ThreadMXBean` allocation at most 64 × input + a constant, and V13's "nothing else escapes" (no
  `OutOfMemoryError`, `ArrayIndexOutOfBoundsException`, `NullPointerException`, `ClassCastException`,
  `AssertionError`, `StackOverflowError`). **Rejected by `parse`** (this step): a length of 2^31; a count beyond the
  section; a length above `maximumLength()`, a map count above `maximumEntries()` (R2-m3); a forward and a self
  reference; an unreferenced object; 31 nested two-variant sums with a `List` of a million elements, in linear time
  and memory; a type twice; a reference whose type differs from its object's, a list where a map is expected, a
  function value of another function type; an active subscription missing from the lists, listed twice, under another
  event, cancelled but listed, with a handler of another type, an owner beyond the modules, lists out of order; a type
  containing itself without a collection; 33 levels of nesting; a `bool` of 2; a tag beyond the variants; a
  fieldless-struct byte of 1 (R2-S1); captures on a named function, `f = 1` for a lambda with captures, `f = 3`; a
  duplicate map key; colliding string keys, 2^17 short ones and 2,048 with a common 1,000-unit prefix (input at most
  a few megabytes), each within 2 s (R2-S8); a
  later format version; a coroutine object; identity-mode entries.
- `InvalidSaveExceptionTest`: offsets and contexts of a few cases, word for word.
- `SaveSandboxTest`: scans the class files of `internal.save` and `internal.save.evolution` and fails on
  any reference to `Class.forName`, `ClassLoader.loadClass`, `MethodHandles.Lookup.findClass` or reflection on a name
  read from input (section 14, "no class loaded"), in the manner of `SandboxAudit`.

**Deliberate break.** Remove V2's check for one kind (a map's entry count) and, separately, V11's kind check; report
which tests caught each. Done for every check of the decoder (amendment 14).

**Budget.** Measure the three costly classes against their shares and report the times.

**Cut point.** If the step runs long, commit after the file rules pass with `SaveParseTest`, `SaveDecoderTest`,
`HostileSaveTest` and `SaveTruncationTest` (green), and add `SaveMutationTest`, `SaveFuzzTest` and `SaveSandboxTest` in
the second commit.

**Done when** every case listed under "rejected by `parse`" fails cleanly with `InvalidSaveException`, within the
allocation bound and the time budget, and every valid save parses.

### Step 4 — The matcher and the evolution API (about 4,000 lines)

**Goal.** A parsed save decodes against compiled modules into detached state through conversion plans, asking a
`Migration` for every mismatch, with the outcomes of design 9.2 for everything but the finer function binding.

**Design:** 9 (X1–X11, 9.2–9.6), 8.1 (read side: K2's checks), 8.2 K4, K5 (load side), 7.2 (B1 by name, B2.1, B3,
B4, B5 only: interim rules), 4.3 FMT5, R2-S3, R2-S9, R2-m5, R2-m7, R2-m9 (converters); refinements 3 (`SlotProvider`),
5. **Read:** `docs/language/04-types.md`, `05-declarations.md` (defaults, 5.4, 5.5), `09-collections.md` (key types);
classes of steps 1–3 (`ModuleStateSchema`, `SaveDecoder`, `SaveSink`, `CheckingSink`, `RecordingSink`),
`internal/layout/Layouts`, `ColumnShape`, `support/ColumnStorage`, `MapStorage` (building storages from columns),
`FunctionValue`, `FunctionSlot`, `internal/runtime/ModuleLinks` (slots created on demand).

**Classes.**

- Public: `Mismatch` (17 records), `Migration`, `Resolution`, `StateMismatchException`.
- `internal.save.SlotProvider` (refinement 3), implemented in `internal.runtime` over one `ModuleLinks` per module.
- `internal.save.evolution.StateMatcher` *(proposal)*: matches saved modules, variables, host variables (only to a
  writable host variable of a script-value type; otherwise `HostVariableMissing` with the fixed reason, R2-S9), types
  (X1, X2, renames 9.4), events, codecs, enum constants, host arrays; asks each mismatch once per schema element (X6)
  in the matcher's order (9.6); collects all before failing.
- `ConversionPlan` *(proposal)*: per (saved type, current type) pair, memoised, built with a work list (X5); X3
  widening, X4 defaults and zero values (only `fail` for types without one, R2-m7), X7 map keys.
- `BuildingSink` *(proposal)*: builds every object detached from any VM through the plans (storages with their saved
  immortal flag and capacity = length; maps through `MapStorage`'s budgeted builder on the converted keys, refinement
  5; function values with derived immortality, 4.5; subscriptions with the cancelled-marker factory), runs codecs (K2's
  checks become `ValueRejected`; `CodecMissing`; `EnumConstantMissing`) and converters (an exception becomes
  `ValueRejected`, R2-m9), and binds functions by the interim rules, B4's capture check included.
- `DetachedState` *(proposal)*: the result: per module variable and host variable its value, the registry lists, the
  generator state, host array columns and the report; the slots stay with `RestoreSlots` (amendment 19).

**Tests.**

- `StateMatcherTest` *(proposal)*: each non-function row and column of 9.2, saved with one module version and decoded
  against another into detached state: default outcome (exact `StateMismatchException` message), each accepted
  resolution, a resolution the mismatch does not accept (fail, noted), an exception from the hook (propagates); renames
  of a module, variable, type (in every type mentioning it), field, variant; X3, X7; the four `HostVariableMissing`
  reasons.
- `ConversionPlanTest` *(proposal)*: a plan per pair, not per leaf; 31 nested two-variant sums with a million elements
  convert in linear time and memory (B1); field reorder, removal, addition with default and zero value.
- `CodecReadTest` *(proposal)*: leftover bytes, short read (`EOFException`), `null`, wrong class, a throwing codec: each
  `ValueRejected` at its path; a codec that is not idempotent breaks byte stability (documented, K2, R2-m5).
- `CaptureCheckTest` *(proposal)*: a saved lambda value whose captures omit one, add one, or change a type, with a
  fingerprint copied from the real lambda: `FunctionMissing` `captures differ`, or `FieldTypeChanged` on the lambda.

**Deliberate break.** Build plans per leaf by expanding a type's variants; report which test caught it (expected:
`ConversionPlanTest`'s nested case by time or memory).

**Cut point.** If the step runs long, commit after modules, variables, types, fields, variants, renames, X3, X7 and
B4 pass (`StateMatcherTest` for those rows, `ConversionPlanTest`, `CaptureCheckTest`; green), and add host variables,
events, codecs, enum constants and host arrays (`CodecReadTest`) in the second commit.

**Done when** every non-function case of 9.2 decodes as the design says into detached state, and B4 holds.

### Step 5 — Restore (about 3,800 lines)

**Goal.** `vm.restore(save, modules[, migration])` installs the modules without their initialisers, attaches the
decoded state, runs only new initialisers, and leaves a VM that continues exactly; every non-function evolution
outcome is shown through `restore`; a failed restore leaves the VM unusable.

**Design:** 10 (10.1–10.3), 2.2, 3.1, 9.2–9.4 (through restore), 12 (D2–D6), 13.1–13.3 (restore rows), 14,
SP1–SP3 (restore), 16.1, 16.3 (non-function cases), 16.5 (oracle), R2-m1, R2-m2, R2-m6; refinements 4, 6, 7, 11.
**Read:** `docs/design/05-01-engine-and-vm.md`, `05-08-modules-and-global-scope.md`, `05-11-threading-and-snapshots.md`,
`05-17-host-arrays.md`; classes `Vm`, `internal/runtime/VmRuntime` (`install`), `ModuleInstaller`, `InstalledModule`,
`HostEntry`, `HostEntryState`, `VmEvents`, `VmCounts`, `HostArrays`, `GlobalVariable`, `HostArray`, `VmRandom`,
`support/EventRegistry`, `Subscription`, `PinStack`, the test `internal/runtime/VmInvariants`, and step 4's
`DetachedState`, `SlotProvider`.

**Classes.**

- `Vm.restore` (both forms). `internal.runtime.StateRestorer` *(proposal)*: phase 1 (install checks collecting every
  difference, R2-m9; the engine-dependent file checks of refinement 4; match and build into detached state; slots
  unlinked), phase 2 (install without initialisers, link the state's slots, write cells, saved host variables, host
  arrays, generator, then recount: amendment 25), phase 3 (per module in list order: new initialisers through a host
  entry, then declared handlers and restored subscriptions at saved positions, registries built from the lists alone),
  phase 4 (commit, the module table in installation order: amendment 26). Positions renumbered; the
  `installations` counter set to the highest (R2-m2); subscription counters continue after the saved ones.
- `VmRuntime.install` (the installation sequence; `ModuleInstaller` only defines units): a mode without initialisers,
  and per-variable initialisers by name.
- One VM-wide immortal empty storage per shape descriptor, flagged `isEmptyConstant` (R2-m6).
- SP3 for restore: VM methods refused in phase 1; module and definition changes refused in phases 2–4.
- The unusable flag (refinement 7) with every handle kind checked.
- `VmInvariants` (test code) gains the checks restore makes possible: every active subscription is in its event's
  registry exactly once and every registry entry is active; every storage flagged `isEmptyConstant` is immortal and
  empty; positions and installation numbers agree with the registries' order.

**Tests.**

- `SaveRoundTripTest` *(proposal)*: design 16.1's table, every kind in every holder: save, restore into a new VM with
  the same modules, compare values and counts, `VmInvariants`, save again and compare bytes. Includes the generator's
  next 1,000 draws, host arrays opted in, not opted in and too short, a Java-typed host variable left as the host bound
  it, the empty constants of two installations, immortal storages, an unavailable value of a failed installation.
- `RestoreTest` *(proposal)*: phases (a new variable's initialiser runs, an old one's does not; a new module's whole
  initialiser runs; a handler of a later module reads its own new variable during an earlier module's initialiser,
  S9), positions and dispatch order across modules, a later `load` gets the next installation number (R2-m2), restore
  into a used VM refused, SP1 and SP3 refusals, one `SavedVm` restored into two VMs on their own threads (13.2), an
  initialiser trap makes the VM unusable and every kind of handle (`Vm`, `GlobalVariable`, `HostArray`, `VmRandom`,
  `vm.function` handle, `vm.event` raise proxy, snippet handle, a Java proxy obtained before restore) throws (R2-m1).
- `SchemaEvolutionTest` *(proposal)*: every non-function row and column of 9.2 through `vm.restore`: the default
  outcome with its exact message and each accepted resolution, observed in the running VM: `reset` of a changed
  variable runs its initialiser; a renamed variable's own initialiser does not run (9.4); a dropped module's
  subscriptions are cancelled and handles to them load as cancelled (X8); and design 16.3's named non-function cases:
  a saved host variable now read-only, a constant or Java-typed (R2-S9), a new enum-typed field without default
  (R2-m7), map key collisions after conversion (X7), codec failures, host arrays.
- `FunctionBindingTest` *(proposal)*: the interim exact binding (interim rules), B4 included.
- The hostile classes of step 3 extended (refinement 11; as built: amendment 35): a seeded sample of the inputs that
  parse goes through `restore` with a migration that fails on everything (`RestoreOracle`); on success `VmInvariants`
  and save–restore–save byte equality; allocation is bounded as in step 3 (64 × input + a constant) over the whole
  restore, the module installation counted in the constant (measured once per target by restoring a save of its
  modules). **Rejected by `restore`** (`HostileRestoreTest`, unless named): a fieldless struct whose name is no
  componentless engine struct (`InvalidSaveException`; R2-S1's 2^32−1 elements never parse); an unknown codec, enum or
  event (`SchemaEvolutionTest`); `java.lang.Runtime` as an opaque class name (never loaded); a saved host variable over
  a read-only one; lambda captures omitting, adding or retyping one with a copied fingerprint (R2-S3,
  `CaptureCheckTest`); step 3's two collision cases, which never parse, and colliding and many keys that do, through
  `restore`, each within 2 s (refinement 5); a function type of more slots than the limit; a host array without columns
  at the maximum length. Measure the shares again.

**Deliberate break.** Add registry entries from the subscription objects instead of the lists (or skip the recount);
report which test caught it (expected: `HostileSaveTest`'s unlisted-subscription case, `VmInvariants`).

**Cut point.** If the step runs long, commit after `SaveRoundTripTest`, `RestoreTest` and `FunctionBindingTest` pass
(green), and finish `SchemaEvolutionTest` and the hostile extension in the second commit.

**Done when** design 16.1's table passes, a restored VM continues exactly in `RestoreTest`, every non-function row of
9.2 passes through `restore`, the hostile oracle covers restore, and the step's budget shares hold.

### Step 6 — Function binding (about 3,000 lines)

**Goal.** Saved function values, subscriptions and handlers bind to the current code by design 7.2 in full: sibling
assignment by fingerprint, unique and ambiguous substitutions, function renames, and every resolution of
`FunctionMissing`, with the success report.

**Design:** 7.2 (B1–B7), 9.2 (function rows), 9.4, 9.5 (`rename`, `rebind`, `unavailable`, `cancel`, `accept`,
`DEFAULT`), 9.6 (success report), R2-S4, R2-S5, R2-m11. **Read:** M6 design 1.6, 2.1, 2.5; classes
`internal/runtime/FunctionIdentity`, `ModuleLinks`, `support/FunctionSlot`, `FunctionValue`, `CaptureLayout`, steps
4–5's `BuildingSink`, `StateMatcher`, `SlotProvider`, `StateRestorer`, `FunctionBindingTest`, `SchemaEvolutionTest`.

**Classes.**

- `internal.save.evolution.FunctionBinding` (built as `SiblingAssignment`, `SavedFunctions` and `NamedFunctions`
  around it, amendment 41): per bound enclosing function, outermost first, one assignment
  over the saved lambdas (referenced ones and every enclosing identity the schema lists) and all current lambda
  literals: exact by fingerprint and whole function type with ranks; substitution among unmatched lambdas of the same
  type and logical captures (unique when one candidate claimed by no other saved lambda; otherwise ambiguous, paired by
  source order); handlers by body fingerprint then order; a value binds only to a lambda with a slot, and the saved
  lambdas values hold pair first (amendment 42); B4 as in step 4. B1 asks `FunctionMissing` for enclosing named
  functions saved lambdas need; type renames rename methods and operators.
- Resolutions: `rename` (named functions, methods, operators; the lambdas inside follow), `rebind`, `unavailable`
  (unavailable slots, B5), `cancel` (subscriptions cancelled; other holders unavailable), `accept`.
- The success report of `restore` lists every resolution other than `fail`, accepted substitutions included.

**Tests.**

- `FunctionBindingTest` rewritten *(the interim cases replaced)*: insertion of a lambda before two of one type (each
  saved value binds to its own by fingerprint), equal fingerprints by rank, a body edited (unique substitution,
  reported, accepted by `DEFAULT`), two edited (ambiguous, refused by `DEFAULT`, accepted by a migration), two saved
  claiming one candidate (ambiguous, R2-m11), an `on` handler inserted before another, a curried factory and a value
  lambda inside an inlined lambda with identical code (R2-S4), a function renamed with closures inside (R2-S5), a type
  renamed with a method taken as a value, rebind, unavailable, cancel of a handler with subscriptions, path values, B7
  (never a function of another type).
- `SchemaEvolutionTest`: the function rows of 9.2 added, with `DEFAULT` and each resolution.

**Deliberate break.** Bind lambdas by ordinal first; then, separately, skip B4's name-set check; report which tests
caught each (expected: the insertion case; `CaptureCheckTest` and `HostileSaveTest`'s capture files; as run:
amendment 49).

**Done when** every binding case of 7.2 and every row of 9.2 pass through `restore`, and the interim rule is gone.

### Step 7 — Golden files, continuation, save directives and the suite round-trip check (about 3,000 lines)

**Goal.** The format is pinned by committed golden files, a restored VM is shown to continue exactly as an
uninterrupted one, script tests can save and restore with fixture objects in their state, and every file of
the suite has its end state round-tripped.

**Design:** 16.1–16.3, 16.6 (`// setup: save and restore`, `// setup: migration`, `// setup: no round trip`, the
opt-out categories, S14), 12, 4.11 (FMT9, m27); "Golden files" above; refinements 10, 12, 13. **Read:**
`docs/design/06-testing.md`; `script/src/test/scripts/README.md`; classes `testsuite/TestScriptParser`,
`SetupDirectiveParser`, `SetupStep`, `StandardTestHost`, `ScriptSuiteTest`, `ScriptSuiteCoverageTest`, `TestFixtures`,
`FixtureClasses`, `testsuite/fixtures/` (the fixture classes), `internal/runtime/MathGoldenTest` (the generator
pattern).

**Classes (test code and directives).**

- `GoldenSaveTest` *(proposal)* with its fixed engine and opt-in generator (refinement 13, "Golden files"); the cases
  under `saves/v1/`: every section, every object kind, every scalar kind, every type kind, a VM with no module.
- `ContinuationTest` *(proposal)*: scripts (an entity update loop, a quest with self-cancelling subscriptions, a
  dialogue state, collections changed in place, random draws) run `n` steps uninterrupted and with a save and restore
  after step `k` for every `k`; a seeded generator of operation sequences over a fixed module with saves chained at
  seeded points; outputs, counts and final bytes equal.
- **Fixture codecs** for the fixture classes scripts hold in VM state, resolving objects by id against the same
  fixture instances, registered on every test engine; README rows.
- Directives `// setup: save and restore` (the runner saves, creates a new VM, re-declares host bindings with the
  same fixture instances, restores with the modules loaded so far, checks byte equality and `VmInvariants`, and
  continues there) and `// setup: no round trip` with its required reason; the parser and runner support for `// setup:
  migration ANSWER` (design 16.6's answers plus `rename function m.f to g`) with its `TestScriptParserTest` cases
  only, since no restore in this step meets changed code (scripts using it come with `// reload:` in step 11);
  `TestScriptParserTest`, `StandardTestHostTest`; README rows. Directory `saves/` with scripts for round trips,
  sharing, subscriptions, the generator, host arrays and fixture objects (design 16.6).
- **The suite round-trip check** (refinement 10) in `ScriptSuiteTest`, with the opt-outs of design 16.6 (fixtures
  holding Java proxies or VM handles; failed installations whose retired values Java holds), each opted-out file with
  its reason.

**Tests.** The classes above, the directives' parser and runner tests, the `saves/` scripts, the check over the suite.

**Budget.** Measure the round-trip check (target 6 s, refinement 10) and the golden and continuation tests; report and
set the check's share from the measurement.

**Deliberate break.** Change one byte of the writer's output (a section order); report which test caught it (expected:
`GoldenSaveTest`), then revert; never regenerate. Separately, make restore skip the generator's state; report how many
files the round-trip check catches and how.

**Done when** the goldens are committed and pass all three checks, `ContinuationTest` passes, the directives are
documented and tested, and every suite file passes the round-trip check or is opted out with a design 16.6 reason.

### Step 8 — Reload core (about 4,200 lines)

**Goal.** `vm.reload(sources)` and `installReload` replace and add modules in a live VM: the state goes through the
in-memory round trip in identity mode, cells, slots, handlers and subscriptions follow design 11.2 by deep
fingerprints, every evolution outcome matches restore's, and a failure before the switch leaves the VM unchanged.

**Design:** 11.1–11.4, 11.2 (rows for variables, exported functions' script and host call sites, `f$host` of bridged
functions included, slots, handlers, subscriptions), 11.5 phases 1–4 (without the journal), 2.2, 13.2 (`compileReload`
off-thread), 15 (E0304), R2-S2 (except rollback), R2-S6, R2-m9, R2-m10; refinements 2, 9; interim rules. **Read:**
`docs/design/05-03-class-loading.md`, `05-05-calls.md`, `05-08-modules-and-global-scope.md`,
`05-11-threading-and-snapshots.md`; classes `Engine`, `Vm`, `internal/compiler/BatchCompiler`, `Compiler`,
`internal/vm/Dependency`, `internal/runtime/VmRuntime` (`install`, `exportedCall`), `HostCalls` (`exportedCalls`),
`ModuleInstaller`, `ModuleLinks`, `InstalledModule`, `support/FunctionSlot`, `EventRegistry`, `Subscription`; steps
2–6's writer, decoder, matcher, binder, `StateRestorer`, `SchemaEvolutionTest`.

**Classes.**

- `Engine.compileReload` (HR1: replacements compiled without the replaced modules' interfaces and publications;
  additions; E0304's installed-importer cycle; modules marked as reload-compiled; `install` and `installReload` refuse
  the other kind), `Vm.installReload`, `Vm.reload`.
- Identity mode (refinement 9) on both sides, writer and decoder, with the rejection tests of a decoder given no
  table.
- `internal.runtime.ReloadInstaller` *(proposal)*: phase 1 (HR3 and HR4 collecting every difference into one
  `DefinitionsChangedException`; HR5 through the round trip; new units defined, linkage resolved); phase 2 through **one
  switch object**, `ReloadSwitch` *(proposal)*, whose methods are the only way phase 2 changes the VM (retarget a script
  call site, a host call site (the per-installation `MutableCallSite` behind `vm.function` handles) or a slot, set a
  slot's identity, write a root cell, replace a registry array, set a subscription's handler, replace a module record,
  …), so step 10 adds journal entries in one place; phase 3 (per module in batch dependency order: new initialisers,
  then declared handlers; the handlers' registration, and from step 9 the publications that follow the initialiser, also
  go through `ReloadSwitch`); phase 4 (retire, release, recount). A throwable in phases 2–3 marks the VM unusable
  (interim rule). Batches touching global definitions are refused (interim rule).
- `FunctionSlot`: a settable identity for kept slots (runtime only).
- The success report lists slots retired by a layout change (refinement 2).
- `VmInvariants` after every reload also checks that no live slot or call site targets a method of a replaced unit
  (retired ones excepted) and that every kept slot's identity is in the current function tables.

**Tests.**

- `HotReloadTest` *(proposal)*: reloads with and without layout changes; importers outside the batch unchanged and
  changed (refused, the VM unchanged, every difference listed); a batch with importers; additions only; `vm.function`
  handles obtained before the reload, of kept, changed and removed functions (host call sites retargeted or trapping, a
  bridged `f$host` included); handlers replaced at their position; type safety (a Java-held callback capturing
  `List<Damage>` across a `Damage` layout change traps `function unavailable` and appears in the report; a
  struct-parameter function value; a substituted lambda whose two reference captures swapped, R2-S6); subscriptions (a
  handler of a module outside the batch cancelled through a VM-held handle and a Java-held frozen copy after a reload,
  R2-S2); identity (reload with a substitution, save, restore with the same code under a fail-everything migration: no
  mismatch, S8); order (S9); E0304's reload case; `compileReload` on another thread; SP1: `installReload` and `reload`
  during a call refused; SP3: a migration hook that calls the VM during phase 1 refused; the interim
  `aFailedReloadLeavesTheVmUnusableUntilRollbackExists` and `reloadOfGlobalDefinitionsIsRefusedForNow`.
- `SchemaEvolutionTest`: every row a reload can meet also through `installReload`, asserting the same outcomes as
  through `restore` (one mechanism). A reload cannot meet these rows, whose reload outcome is "not reachable": host
  variables, codecs and Java classes, enum constants, host arrays and events (a VM keeps its engine, and identity mode
  bypasses codecs), and a module removed or renamed (a reload only replaces and adds modules). The publication row
  comes in step 9.
- `IdentityModeTest` *(proposal)*: Java objects and subscriptions come back as the same objects; `parse` and `restore`
  reject identity-mode bytes.

**Deliberate break.** Keep slots whose type *names* match instead of deep fingerprints; report which test caught it
(expected: the `List<Damage>` callback case).

**Cut point.** If the step runs long, commit after `compileReload`, identity mode with `IdentityModeTest`, and
`HotReloadTest`'s core and type-safety cases pass (green), and add `SchemaEvolutionTest` through `installReload` and
additions in the second commit.

**Done when** the core success cases pass, every row a reload can meet gives the same outcome through restore and
reload, and identity mode never leaves the VM.

**As built** (amendments 63 to 81): the first commit stops at the cut point; the second adds `SchemaEvolutionTest`
through `installReload` (78) and the cases amendment 74 lists (79). Java-only-held slots bind by exact identity (66),
retire in phase 2 (67) and are all reported (76); `checkAfterReload` checks call-site targets, and slot identities and
what each slot calls (77).

### Step 9 — Reload of global definitions and unloading (about 2,400 lines)

**Goal.** Reload handles everything global: publications, the redefinition switch point and snippets, replaced
host functions, published struct variables; old units unload.

**Design:** 11.2 (rows for publications, replaced host functions, published struct variables), 11.3
HR3 (publications), HR4, 11.6, 5.3 of the design chapters (unloading), R2-S7 (phase-2 invalidation); interim rules.
**Read:** `docs/design/05-09-redefinition.md`, `05-10-snippets.md`, `05-16-struct-records.md`; classes
`internal/vm/GlobalState` (`redefinitionSwitchPoint`, `retire`), `GlobalEntry`, `PublicationUses`,
`internal/runtime/VmSnippetCache`, `VmRuntime` (`pathValues`), `GlobalVariable`; step 8's `ReloadInstaller`,
`ReloadSwitch`.

**Classes.**

- `ReloadInstaller` and `ReloadSwitch` extended: publications kept when signature and deep fingerprint are unchanged
  (definition record, cell or call site), otherwise retired with `GlobalVariable` handles refusing use; the switch point
  invalidated **in phase 2** when any publication changes (R2-S7); replaced host functions kept, and a reload that stops
  replacing one or changes its signature refused (`DefinitionsChangedException`); struct-global bridge units and
  `GlobalEntry` cells kept or rebuilt by deep fingerprint. The interim refusals of step 8 (replaced modules and
  additions that publish) are removed.
- Unloading: old units become unreachable after commit.

**Tests.**

- `HotReloadTest`: publications kept, changed and removed (snippet handles relink; `GlobalVariable` handles of retired
  publications refuse use); a snippet handle made before the reload; a replaced host function kept and dropped
  (refused); a published struct variable with and without a layout change; old units unload (a weak reference to the old
  loader is cleared after collection); the interim refusal test removed.
- `SchemaEvolutionTest`: the publication row through `installReload`.

**Deliberate break.** Invalidate the switch point only at commit; report which test caught it (expected: a snippet
handle made during phase 3 by a host function, in `HotReloadTest`).

**Done when** every success case of 16.4 passes and old units unload.

**As built** (amendments 82 to 92): the tests are in `GlobalReloadTest` and `internal.runtime.ReloadUnloadingTest`
rather than `HotReloadTest` (82); `ReloadPublications` decides in phase 1 what the reload does to each publication
(83 to 86); a restore installs a module that replaces a function another module of its list publishes (87); the event
rename for declared handlers stays a gap (88).

### Step 10 — Reload atomicity (about 3,000 lines)

**Goal.** A reload that fails after phase 1 leaves the VM as it was, except the documented effects of new
initialisers; host code cannot change modules or definitions during phases 2–4.

**Design:** 11.5 (journal table, rollback, documented exceptions), SP3, R2-S2 (rollback), R2-S7 (rollback), 23
(first risk). **Read:** `docs/design/05-02-generated-code-and-vm-state.md`; classes `internal/vm/GlobalState`,
`internal/runtime/VmRuntime` (`modulesByName`, `installations`, `pathValues`, `DependantRegistrar`),
`support/EventRegistry` (`subscriptions` counter, `cancelInstallation`), `Subscription` (`withdraw`); steps 8–9's
`ReloadInstaller`, `ReloadSwitch`.

**Classes.**

- `internal.runtime.ReloadJournal` *(proposal)*: every `ReloadSwitch` method records an entry before it changes
  anything, one entry kind per row of design 11.5's table (call-site, host call-site and slot targets; slot identities;
  root cells; registry arrays and counters; subscription handler values; `modulesByName` and `InstalledModule` records;
  the `installations` counter; definitions, publications, retirements and dependant registrations; `pathValues` and
  converters' caches; struct-global bridges and `GlobalEntry` cells; the generator; writable host variables; the switch
  point). Replay runs backwards. Phase 3 also changes holders no switch call names (new initialisers draw random
  numbers, write host variables and subscribe in any registry), so at the start of phase 2 the journal first records the
  VM-wide holders: every registry's entry array and counter, the generator, the writable host variables and the
  `installations` counter; the per-call entries cover the rest.
- Rollback: replay; withdraw only subscriptions created after the journaled counters; retire the new slots; release
  the new cells; invalidate the switch point again; rethrow.
- SP3 for reload phases 2–4. The interim unusable rule for reload is removed.
- Test code: `LinkageSnapshot` *(proposal)*: captures every holder of 11.5's table (definitions and interface
  fingerprints, `modulesByName`, the `installations` counter, registry arrays by identity and their counters, slot
  identities and targets, call-site and host call-site targets, `pathValues`, bridges and `GlobalEntry` cells, the
  switch point's validity, the generator, host variables), compared by identity and value.

**Tests.**

- `ReloadRollbackTest` *(proposal)*: for each phase-2 failure point (a `RuntimeHooks` test hook that throws at each
  `ReloadSwitch` call in turn) and for phase-3 failures (an initialiser trap): the `LinkageSnapshot` before the reload
  equals the one after the rollback; a save before and after gives the same bytes (initialisers without effects);
  `VmInvariants` hold; **the old code runs through every handle kind**: an exported call from another module, a
  `vm.function` handle, a Java proxy, a `GlobalVariable` of a publication, a snippet; a pre-existing subscription
  survives, also one whose handler was rebound to a new slot (S6, R2-S2); a snippet evaluated in phase 3, the reload
  fails, the handle works on the old definitions (R2-S7); one test per documented exception; each SP3 method called
  from a host function during phase 3 throws.
- `HotReloadTest`: the interim test replaced by `aFailedReloadLeavesTheVmAsItWas`.

**Deliberate break.** One per row group, each reverted after: (1) drop the registry counter's entry (expected: the
pre-existing subscription case); (2) skip the second switch-point invalidation (expected: the snippet case); (3) drop
the `pathValues` entry (expected: `LinkageSnapshot`); (4) drop the slot-identity entry (expected: `LinkageSnapshot`
or the identity case). Report which test caught each.

**Done when** a failure at every journal entry leaves the linkage snapshot and the state as they were, the old code
runs through every handle kind, and every documented exception has its test.

### Step 11 — Reload directives (about 1,600 lines)

**Goal.** Script tests can reload and expect reload errors, and the suite covers reload at script level.

**Design:** 16.6 (`// reload:`, `// expect reload error:`, `reload/`), 15 (E0304's script). **Read:**
`script/src/test/scripts/README.md`; classes `testsuite/TestScriptParser`, `SetupDirectiveParser`, `StandardTestHost`,
`ScriptSuiteTest`, `ScriptSuiteCoverageTest`; step 7's directives and round-trip check.

**Classes.** Directives `// reload: name` (consecutive reload sections form one batch, reloaded with `vm.reload`) and
`// expect reload error: message` (the runner checks a save before and after gives the same bytes); parser, runner,
README rows, `TestScriptParserTest`, `StandardTestHostTest`. The round-trip check runs after reload sections too (the
interim exclusion ends). Directory `reload/`: reloads, evolution through `// reload:` with `// setup: migration`,
rollback, E0304's reload case, every `Mismatch` description reachable from a script (about 40 scripts).

**Tests.** The directives' tests; the `reload/` scripts; the round-trip check over them.

**Done when** the directives are documented and tested and `reload/` covers each reload behaviour a script can show.

### Step 12 — Benchmarks and the example (about 1,800 lines)

**Goal.** Save, restore and reload are measured against hand-written Java baselines, and the save-and-resume example
runs.

**Design:** 17, 16.7, R2-m10; refinement 8. **Read:** `docs/milestones/06-modules-functions-events/benchmarks.md`
(the noise rule and the report's form); `script-benchmarks/src/main/java/be/imgn/script/benchmarks/` (`EventBenchmark`,
`ModuleBenchmark`, `Scripts`); `script-examples/src/main/java/be/imgn/script/examples/` (one existing example, e.g.
`events`) and `script-examples/README.md`.

**Classes.** `SaveBenchmark` (`save`, `restore` and `restoreInstall`, whose difference is `restoreState` as
refinement 8 computes it, allocation) with its Java baselines (`javaWrite`, `javaRead` over `JavaState`), the state in
`RealisticState`; `SaveSizes`, which logs the sizes of the saves and `bytesPerElement`; `ReloadBenchmark` (`reload`
time and allocation, `endToEnd`, and `reloadEmpty` and `setupOnly` reported); `InstallBenchmark`, run on the jars of
`main` too; reruns of the earlier benchmarks; `docs/milestones/07-serialization-hot-reload/benchmarks.md` with the
numbers, the thresholds of design 17 and any miss recorded for the implementation review (never tuned to pass). The
example `be.imgn.script.examples.saves` of design 16.7 with its test, and its row in `script-examples/README.md`
(amendments 109 to 113).

**Tests.** The example's test (uninterrupted run equals the saved, restored and continued run; the patched module;
the reload); the benchmarks' smoke tests if the module has them.

**Done when** the benchmarks run and their report is written, and the example and its test pass.

### Step 13 — Documents and final check (about 3,000 lines of documentation; may make two commits)

**Goal.** The language reference and the design chapters describe the code as built; the milestone is checked end to
end.

**Design:** 22, 20, 21; every amendment of this plan; refinements 1–14. **Read:** `docs/design/README.md`,
`docs/language/README.md`, the chapters named below, the Traceability table, "Amendments during implementation".

**Documents.**

- Language reference: 02 (what restore and reload run; `let` versus `const`), 06 (6.11: binding of saved function
  values, substitution, `function unavailable` after a reload), 09 (9.9; capacity not part of a value), 10 (10.10:
  opt-in, codecs, Java-typed host variables), 11 (reload of modules, positions), 12 (handlers on reload and restore),
  15 (`function unavailable` causes); the index. Every example in the changed chapters is checked by running it as a
  scratch script test (deleted after).
- Design: **`05-13-serialization-and-hot-reload.md` rewritten** to describe the code as built (format, decoder,
  matcher, binding, restore, reload, journal); `02-public-api.md` (the API table above); 05-01, 05-02, 05-03, 05-08,
  05-09, 05-12, 05-14, 05-15, 05-17, 06-testing as design 22 lists; the index.
- `docs/DIAGNOSTICS.md` checked whole (E0304's case); the suite README checked against the tree (every directive,
  directory and fixture); `script-examples/README.md`; the root `README.md` status line (milestone 7 done).
- **Code sweep:** no comment or Javadoc still speaks of M7 in the future tense (today `LayoutDescription`,
  `FunctionIdentity`, `ColumnShape`, `VmCounts` and `ModuleLinks` do); no interim rule or name is left
  (`FunctionBindingTest`'s interim cases, `aFailedReloadLeavesTheVmUnusableUntilRollbackExists`,
  `reloadOfGlobalDefinitionsIsRefusedForNow`, a restore-specific message reused for reload); the message `this VM's
  reload failed; create a new VM` stays, for a reload whose rollback failed (amendments 96, 114).
- `docs/MILESTONES.md` and CI are left to the main session.

**Final check.** `./mvnw -B clean verify` and javadoc green; every row of the Traceability table has its test; every
amendment carried into the documents; the build time against the budget, reported with the per-class times.

**Done when** the documents describe the code and the final check passes.

## Risks

- **Rollback of reload misses a holder** (a slot left retargeted, a registry entry withdrawn, a snippet handle on
  released cells). Mitigation: reload's success path (steps 8, 9) is built and tested before atomicity; every phase-2
  change and phase 3's registrations go through `ReloadSwitch`, so the journal has one place to hook, and the VM-wide
  holders phase 3 may change are journaled at the start of phase 2; `ReloadRollbackTest` fails at every switch
  call in turn and compares a `LinkageSnapshot` of every holder, and the old code is called through every handle kind;
  four deliberate breaks in step 10. Steps 8–10.
- **Hostile input finds an unchecked count, an untyped reference or a stray exception.** One decoder (6.3), built
  before any building code; every offset through `parse`, a seeded sample through `restore`, fuzzing with an allocation
  bound, the hand-written files of 16.5 split between `parse` and `restore`; B4 from step 4; deliberate breaks in steps
  3 and 6. Steps 3, 4, 5.
- **Binding surprises** (an edit rebinding a value to a neighbour). The sibling assignment in one class with the
  insertion, rank and ambiguity cases; `DEFAULT` refuses ambiguity; the success report. Step 6.
- **The state schema or deep fingerprints out of step with the runtime** (a stale layout running new code). The
  agreement check over the whole suite; the deep-fingerprint cases; the deliberate break of step 1;
  `HotReloadTest`'s type-safety cases. Steps 1, 8.
- **Restore and reload diverging** (two mechanisms where the brief asks for one). `SchemaEvolutionTest` runs every
  shared row through both and asserts equal outcomes. Steps 5, 6, 8.
- **Exponential or quadratic work** (nested sums, collisions). Plans per pair with work lists, `MapStorage`'s own
  budgeted index builder at parse and at restore, the 31-nested-sums and collision tests with time bounds. Steps 2–5.
- **Build time** beyond the budget. Shares per test, decided sampling (refinement 11), the round-trip check instead of a
  second run (refinement 10), measured by the adding step. Steps 1, 3, 5, 7.
- **Large steps** (8, 4, 3 and 5 are the largest). Each has a **Cut point** paragraph in its own text: a green
  stopping point, then a second commit by the same agent, recorded as an amendment.
- **Golden files regenerated by mistake.** The generator refuses to overwrite; the rule in `GoldenSaveTest`'s Javadoc.
  Steps 7–13.
- **Codecs not deterministic or idempotent** break D1 and D3 silently. Documented (K2); the fixture codecs are tested
  for byte equality by the round-trip check. Steps 2, 7.
- **Misnamed classes in this plan.** Names marked *(proposal)* may be replaced by a better or existing class, recorded
  as an amendment. Every step.

## Traceability

### Design sections

| Design section | Step | Main tests |
|----------------|------|------------|
| 1 Decisions | all | — |
| 2.1 C1, C2 | 5 | `RestoreTest` (modules from the host; bindings re-declared) |
| 2.2 Consequences | 5 (restore), 6 (unavailable values), 8 (reload) | `RestoreTest`, `SaveRoundTripTest`, `HotReloadTest` |
| 3.1 Inventory | 2 (written), 5 (restored) | `SaveWriterTest`, `SaveRoundTripTest` |
| 3.2 SP1 | 2 (save), 5 (restore), 8 (reload) | `SaveRefusalTest`, `RestoreTest`, `HotReloadTest` |
| 3.2 SP2 | 2 | `SaveRefusalTest` (dirty counts, broken invariant) |
| 3.2 SP3 | 2 (save), 5 (restore), 8 (reload phase 1), 10 (reload phases 2–4) | `SaveRefusalTest`, `RestoreTest`, `HotReloadTest`, `ReloadRollbackTest` |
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
| 6.1 V1–V12 | 3 (file rules), 5 (engine rules, restore oracle) | `HostileSaveTest`, `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest` |
| 6.2 V13, V14 | 3, 4 | `InvalidSaveExceptionTest`, `StateMatcherTest` |
| 6.3 one decoder | 3, 4, 8 | `SaveDecoderTest`, `IdentityModeTest` |
| 7.1, 7.3 schema, function table, deep fingerprints | 1 | `ModuleStateSchemaTest`, the agreement check, `DeepLayoutFingerprintTest` |
| 7.2 B1–B3, B5–B7 | 4–5 (interim), 6 | `FunctionBindingTest`, `SchemaEvolutionTest` |
| 7.2 B4 | 4 | `CaptureCheckTest`, `HostileSaveTest` (restore side) |
| 8.1 K1–K3, host responsibilities | 2, 4 | `CodecRegistrationTest`, `CodecReadTest` |
| 8.2 K4, K5 | 2, 4 | `CodecRegistrationTest`, `SaveRoundTripTest` |
| 8.3 K6, K7 | 2 | `SaveWriterTest`, `SaveRoundTripTest` |
| 8.4 K8 | 2, 5 | `CodecRegistrationTest`, `SaveRoundTripTest`, `SchemaEvolutionTest` |
| 9.1 X1–X5 | 4 | `StateMatcherTest`, `ConversionPlanTest` |
| 9.2 outcomes, X6–X8 | 4 (detached), 5 (non-function rows through restore), 6 (function rows), 8 (rows a reload can meet, through reload), 9 (publication row through reload) | `StateMatcherTest`, `SchemaEvolutionTest` |
| 9.3 modules and variables | 4, 5, 8 | `StateMatcherTest`, `SchemaEvolutionTest` |
| 9.4 renames | 4, 5 (non-function), 6 (functions), 8 | `StateMatcherTest`, `SchemaEvolutionTest`, `FunctionBindingTest` |
| 9.5 hook, X9–X11 | 4, 6 | `StateMatcherTest`, `FunctionBindingTest` |
| 9.6 reports | 4, 6, 8 (retired slots) | `StateMatcherTest`, `FunctionBindingTest`, `HotReloadTest` |
| 10.1–10.3 restore | 5 | `RestoreTest` |
| 11.1 HR1, HR2 | 8 | `HotReloadTest` |
| 11.2 model | 8 (cells, script and host call sites, slots, handlers, subscriptions), 9 (global definitions) | `HotReloadTest` |
| 11.3 HR3–HR5 | 8, 9 (publications) | `HotReloadTest`, `SchemaEvolutionTest` |
| 11.4 round trip | 8 | `HotReloadTest`, `IdentityModeTest` |
| 11.5 phases, journal, rollback | 8 (phases), 10 | `ReloadRollbackTest` |
| 11.6 relation to 5.9 | 9 | `HotReloadTest` (replaced host function refused) |
| 12 D2–D6 | 5, 7 | `SaveRoundTripTest`, `ContinuationTest` |
| 13.1 API, 13.3 exceptions | 2–6, 8 | every API test; messages word for word |
| 13.2 threads | 3, 5, 8 | `SaveParseTest`, `RestoreTest`, `HotReloadTest` |
| 14 sandbox | 3, 4, 5, 6 | `SaveSandboxTest`, `HostileSaveTest`, `CaptureCheckTest` |
| 15 diagnostics, traps | 8, 11 | `HotReloadTest`, `reload/` |
| 16.1 | 5 | `SaveRoundTripTest` |
| 16.2 | 7 | `ContinuationTest` |
| 16.3 | 5 (non-function), 6 (functions), 7 (goldens), 8, 9 (rows a reload can meet, through reload) | `SchemaEvolutionTest`, `GoldenSaveTest` |
| 16.4 | 8, 9, 10 | `HotReloadTest`, `ReloadRollbackTest` |
| 16.5 | 3 (parse), 5 (restore) | the four hostile classes |
| 16.6 | 7 (save directives, `// setup: migration` parsing, round-trip check), 11 (reload directives, `Mismatch` scripts) | `TestScriptParserTest`, `StandardTestHostTest`, `saves/`, `reload/` |
| 16.7 | 12 | the example's test |
| 17 | 12 | `benchmarks.md` |
| 19, 20, 21, 22 | 13 | documents |
| 23 risks | Risks above | — |
| 24 questions | decided; carried into the chapters by step 13 | — |

### Rule ids

| Rules | Step | Test |
|-------|------|------|
| C1, C2 | 5 | `RestoreTest` |
| SP1, SP2, SP3 | 2, 5, 8, 10 | `SaveRefusalTest`, `RestoreTest`, `HotReloadTest`, `ReloadRollbackTest` |
| FMT1, FMT2, FMT3 | 2, 3 | `SaveWriterTest`, `HostileSaveTest` |
| FMT4, FMT5 | 2, 3, 4 | `SaveWriterTest`, `ConversionPlanTest`, `HostileSaveTest` (31 nested sums) |
| FMT6 | 2, 3 | `SaveWriterTest`, `HostileSaveTest` (a type twice) |
| FMT7, FMT8 | 2, 3 | `SaveDeterminismTest`, `HostileSaveTest` (forward, self, typed references) |
| FMT9 | 3, 7 | `HostileSaveTest` (later version), `GoldenSaveTest` |
| D1 | 2 | `SaveDeterminismTest` |
| D2–D6 | 5, 7 | `SaveRoundTripTest`, `ContinuationTest` |
| W1, W2 | 2 | `SaveRefusalTest` |
| V1–V3, V5, V7, V8, V10–V12 | 3 (parse), 5 (restore oracle) | `HostileSaveTest`, `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest` |
| V4 | 3 (file part), 5 (engine-struct rule) | `HostileSaveTest` |
| V6 | 3 (no loading), 5 (lookups) | `SaveSandboxTest`, `HostileSaveTest` (unknown codec, `java.lang.Runtime`) |
| V9 | 3, 4, 5 | `HostileSaveTest` (duplicates, collisions at parse and restore), `StateMatcherTest` (X7) |
| V13, V14 | 3, 4 | `InvalidSaveExceptionTest`, `StateMatcherTest` |
| B1–B3, B5–B7 | 6 (4–5 interim) | `FunctionBindingTest`, `SchemaEvolutionTest` |
| B4 | 4 | `CaptureCheckTest`, `HostileSaveTest` |
| K1–K8 | 2, 4, 5 | `CodecRegistrationTest`, `CodecReadTest`, `SaveRoundTripTest` |
| X1–X11 | 4, 5, 6 | `StateMatcherTest`, `ConversionPlanTest`, `SchemaEvolutionTest`, `FunctionBindingTest` |
| HR1–HR5 | 8, 9 | `HotReloadTest` |
| R2-S1, R2-S8, R2-m3 | 2, 3, 5 | `SaveWriterTest`, `HostileSaveTest` |
| R2-S2 | 8, 10 | `HotReloadTest`, `ReloadRollbackTest` |
| R2-S3 | 4, 6 | `CaptureCheckTest`, `FunctionBindingTest`, `HostileSaveTest` |
| R2-S4, R2-S5, R2-m11 | 1, 6 | `ModuleStateSchemaTest`, `FunctionBindingTest` |
| R2-S6 | 1, 8 | `DeepLayoutFingerprintTest`, `HotReloadTest` |
| R2-S7 | 9, 10 | `HotReloadTest`, `ReloadRollbackTest` |
| R2-S9 | 4, 5 | `StateMatcherTest`, `SchemaEvolutionTest`, `HostileSaveTest` |
| R2-m1, R2-m2, R2-m6 | 5 | `RestoreTest`, `SaveRoundTripTest` |
| R2-m4 | 2 | `SaveWriterTest` (events met only in registry lists) |
| R2-m5 | 4 | `CodecReadTest` |
| R2-m7 | 4, 5 | `StateMatcherTest`, `SchemaEvolutionTest` |
| R2-m9 | 4, 5, 8 | `CodecReadTest`, `RestoreTest`, `HotReloadTest` |
| R2-m8 | 7 | `GoldenSaveTest` |
| R2-m10 | 12 | `ReloadBenchmark` |
| R2-m12 | 2, 3 | `HostileSaveTest` (kind 4 rejected) |

### The brief's "Serialization" section

| Sentence of the brief | Step | Test |
|-----------------------|------|------|
| A VM can be saved to and restored from a compact binary format of your own design. | 2, 3, 5 | `SaveRoundTripTest`, `SaveWriterTest`, `SaveSizes` (34 bytes per 34-byte element) |
| Do not use JSON or any other text format, and do not use `java.io.Serializable`. | 2 (the writer), 13 (documented) | `SaveWriterTest` (the bytes, section by section), `SaveSandboxTest` |
| What is saved: all VM state, module state, handlers, function values, the generator, suspended coroutines. | 2, 5; coroutines reserved (FMT9, M10) | `SaveRoundTripTest`, `ContinuationTest`, `HostileSaveTest` (coroutine count, kind 4) |
| Decide and document how code is handled. | 5 (C1), 13 (05-13) | `RestoreTest` |
| Java functions and bindings cannot be saved; the host re-declares them and the loader reconnects by name and type. | 4 (matching), 5 (restore) | `RestoreTest`, `StateMatcherTest`, `SchemaEvolutionTest` (host variable rows) |
| Values of declared Java classes need a host-supplied codec registered with the engine. | 2, 4, 7 (fixture codecs) | `CodecRegistrationTest`, `CodecReadTest` |
| Saving a value with no codec fails with an error naming the path, never silently drops it. | 2 (W1, W2) | `SaveRefusalTest` |
| Host-owned data columns stay the host's responsibility unless the host opts in. | 2, 5 (K8) | `CodecRegistrationTest`, `SaveRoundTripTest`, `SchemaEvolutionTest` (host arrays) |
| Schema evolution: added, removed, changed type; defaults, explicit errors or hooks. | 4, 5, 6 | `StateMatcherTest`, `SchemaEvolutionTest`, `FunctionBindingTest` |
| Hot reload is the same problem; one mechanism for both. | 8, 9 (`SchemaEvolutionTest`: every row a reload can meet, through restore and reload, same outcomes; the others not reachable by a reload) | `SchemaEvolutionTest`, `HotReloadTest`, `IdentityModeTest` |
| A magic number and a format version in the header, fixed endianness. | 2, 3 | `SaveWriterTest`, `HostileSaveTest` |
| No identity hash codes or hash iteration order; same state, identical bytes. | 2 (D1) | `SaveDeterminismTest`, `GoldenSaveTest` |
| Untrusted input: validate everything, bound every allocation by the remaining input, never instantiate a class named by the file, fail with a clear error. | 3, 5 | `HostileSaveTest`, `HostileRestoreTest`, `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest`, `SaveSandboxTest` |
| Determinism across the boundary. | 5, 7 | `ContinuationTest`, `SaveRoundTripTest` |
| Round-trip tests for every kind of value. | 5, 7 (round-trip check over the suite) | `SaveRoundTripTest`; the suite's round trip of every file |
| A test that continues after a round trip and compares with an uninterrupted run. | 7 | `ContinuationTest` |
| Committed golden files that pin the format for each version. | 7 | `GoldenSaveTest` |
| Schema-evolution cases. | 4, 5, 6, 8, 9 | `SchemaEvolutionTest`; `saves/evolution/`, `reload/evolution/` |
| Corrupted or truncated inputs that must fail cleanly. | 3, 5 | `SaveTruncationTest`, `SaveMutationTest`, `SaveFuzzTest`, `HostileSaveTest` |
| (Architecture) hot reload: old script classes unloadable; script state across a reload. | 8, 9, 10 | `ReloadUnloadingTest`, `HotReloadTest`, `ReloadRollbackTest` |

## Amendments during implementation

### Step 1

1. **Operator identities name their parameter types** (a bug of milestone 6, found by the agreement check). Two
   definitions of one operator on a type (unary and binary `-`, `T * f32` and `T * T`) had one identity,
   `T.operator -`, so the identities of the function table were not unique, and equal lambdas written in each overload
   had one identity too: installing such a module threw `IllegalStateException: the slot is linked already`. An
   operator's identity is now its qualified name followed by its parameter types as its own module names them,
   `Meters.operator -(Meters,Meters)` (`CanonicalSyntax.identityOf`); functions, methods and handlers are unchanged,
   and stack frames, which name methods, are unchanged. Test first: `operators/lambdasInOverloadedOperators.script`
   failed with that exception, then passed; `ModuleStateSchemaTest` pins the names. Design 7.1 and B1 updated: B1
   binds an operator by this name, so an operator whose parameter types change is `FunctionMissing`.
2. **The schema as built** (the proposals named): `ModuleStateSchema` has three lists for the function table
   (`functions()` with the module initialiser first, `lambdas()`, `handlers()`), keeps field defaults as their folded
   `BoundExpression`s (literals, compound constants, empty collections, function constants), and records each
   lambda's physical capture layout as a `CaptureShape`, which the agreement check compares with the slot's linkage;
   `DeepLayoutFingerprint` is the per-compilation calculator, its fingerprints plain `long`s, its function text the
   captures sorted by name plus the physical layout in array order (so the order of captures enters through the
   physical layout alone, which the deliberate break exercises). `Storage.isEmptyConstant()` is set by `createEmpty`,
   which only installations (and the warm-up) call, so the VM-wide empty constants of design 4.2 that restore creates
   with `createEmpty` carry it too. The compiler-side builders are `internal.compiler.StateSchemas` and `FunctionTable`.
3. **Existing tests changed on purpose.** `DeterministicRandomTest.theGoldenTableCoversEveryDrawingMethodForEachSeed`
   treated every public method but `seed` as a drawing method; it now excludes `state` and `restoreState` too, and
   still requires every drawing method in the golden table. `VmInvariants` now also requires each installation's empty
   storage to be an empty constant. `VmRuntimeTest.withLinkage` passes the schema through.

### Step 2

4. **The boundary as built** (refinement 3). `VmStateView` gives the writer the installed modules in position order
   (name, `ModuleStateSchema`, a lookup of the root cells by cell name), the schema of each module's last failed
   installation (for unavailable values, amendment 6), the writable host variables sorted by path (path, type, saved
   flag, cells), the registries in event declaration order (path, parameter types, the snapshot in dispatch order),
   the generator's state, the opted-in host arrays sorted by name (name, element type, columns, storage), `keyText`,
   the codecs and the script names of declared enum classes. The between-calls state is not in the view:
   `VmRuntime.save` checks it before it builds the view (SP1 through `HostEntryState.requireBetweenCalls`, SP2's empty
   pin stack and arena, then the recount if the counts are dirty), and sets the flag beside `HostEntryState`'s
   nesting while the writer runs. An empty constant is recognised by `Storage.isEmptyConstant()` on the storage itself.
   The engine's codecs and opted-in host arrays reach the runtime as a `SaveConfiguration` in `EngineState`. The
   writer is `SaveWriter` (two passes) over `SaveSchema`, `JavaTable`, `ObjectGraph` (post-order with an explicit
   stack), `SequenceWalker` (FMT4 and FMT5 with a work list), `ObjectContents`, the sinks `ReferenceCollector` (walk)
   and `ValueEncoder` (encode), and `SaveOutput`, whose sections share the file's one string table. Codecs run through
   a method handle that returns the exception they throw, so no Java code catches `Exception`
   (`CodecTable.GuardedWrite`). `internal.java.Supertypes` became public for K4.
5. **Encodings the design left open** (design 4.4 to 4.9 updated). A type entry is its kind byte, then: for a declared
   class its script name and a nullable byte, for an opaque class its binary name and a nullable byte; for a struct its
   qualified name, its field count and each field's name and type; for a sum type its qualified name, its variant count
   and per variant its name, its form byte (0 unit, 1 positional, 2 named) and, unless unit, its field count and per
   field its name (named form only) and type; for a function type its parameter count, the parameter types, a result
   byte and the result type if any; components of `Option`, `Result`, `Array`, `List` and `Map` in that order. A
   function entry is kind, module, name, enclosing index + 1 (0 for none), ordinal, fingerprint (8 bytes), type, then
   a lambda's captures (count, then name and type) or a handler's body fingerprint (8 bytes); named functions and the
   module initialiser have the fingerprint 0 that step 1 gives them. **Enclosing functions are numbered first**,
   outermost first, so an enclosing index is always smaller than the index of the function it encloses (step 3 can
   check it). The types a function's entry needs are numbered with it, which may come before its holder's type. An
   event entry is path, parameter count, parameter types. A module entry is name, variable count, and per variable its
   name, a byte 1 for `var`, and its type; a host variable entry is path, type, saved byte. A `Subscription` leaf is
   the object index itself (never null, no empty constant). A host array is name, length, column count, then per
   column its name, its kind as a type kind (0 `i32`, 1 `f32`, 2 `bool`) and its entries.
6. **Unavailable values** (m23). A function value whose slot a failed installation retired (`FunctionSlot.isRetired`,
   set by `retire`) is written as `(n << 2) | 2`; its function entry comes from the schema of that module's last
   failed installation, which `VmRuntime` keeps by module name. Open: a value retired by an earlier failed
   installation of the same module, when a later one failed too, is described by the later schema if that defines its
   identity, and refused with `cannot save: no installed module defines the function '<identity>' of module '<m>'`
   otherwise; one identity also cannot carry both an unavailable value and a live one of a module installed again
   under that name. Step 8, whose reloads retire slots too, decides how to keep every retired schema.
7. **SP3's reach.** Every public method of `Vm` and of `VmRandom`, the reads and writes of `GlobalVariable`, `bind`,
   `setLength` and `length` of `HostArray`, and every host entry (entry-point and callback proxies, snippet handles,
   event raise proxies, through `HostEntryState.enter`) throw while a save runs; the descriptive accessors of the
   handles (`name`, `type`, `isReadOnly`, `elementType`, `columns`) read no VM state and stay usable. `Vm.save` from
   a codec gives SP1's message, as the exception table says. The SP2 messages are `cannot save: the pin stack is not
   empty between calls: its depth is <n>` and `cannot save: the arena is not empty between calls: its top is <n>`.
8. **K1 and K8 as built.** `declareCodec` checks the name with the module-name rule (an identifier, not a keyword),
   refuses primitive types, `String`, boxed classes and forbidden types (`DeclarableClasses.whyNoCodec`) and a record
   the builder declares or maps as a struct, at the call and again at `build()` for a later struct declaration;
   `Object` and interfaces may have codecs. A second codec of one name or for one class is an
   `IllegalStateException`, as is opting a host array in twice; `saveHostArray` checks the path at the call and that
   the engine declares the array at `build()` (`IllegalArgumentException`). W2's map-key text is `VmCounts.keyText`'s,
   cut to 40 UTF-16 units and `…`; a saved host variable's path is `global <path>`; a subscription only its registry
   holds is `events.<path>[<i>]`, `i` counting the event's active subscriptions, and its handler `.handler`.
9. **Tests as built.** The fieldless-struct case writes the struct as a field and as list elements: a module variable
   of a fieldless engine struct (`var m = Marker {};`) does not compile (a lowering bug of an earlier milestone:
   `RegisterTransfers.returnOf` reads the first scalar of a value that has none and throws `NoSuchElementException`),
   which this step leaves alone and reports. The `x = [x, x]` case is `struct Node { kids: List<Node> }` with
   `x = [Node { kids: x }, Node { kids: x }]` 40 times, since the design's form does not type-check (M6 amendment 55).
   The 31 nested enums have both variants hold the next enum, so the type has 2^31 logical leaves, and the test checks
   that 1,000 more values add exactly 35,000 bytes (31 tags and an `i32` each). `SaveFixtures` (in `be.imgn.script`,
   where script class loaders reach host types) holds the fixtures. The deliberate break (Java objects renumbered by
   iterating a `HashMap` before the table is written) was caught by `SaveDeterminismTest`
   (`javaObjectsAreNumberedInWalkOrder`, `twoVmsBuiltByTheSameScriptGiveTheSameBytes`) and by `CodecRegistrationTest`
   (the order in which codecs run); `SaveWriterTest` has one Java object per save and did not catch it. The four
   classes add 50 tests and about 0.9 s of class time (`SaveWriterTest` 0.3 s, `SaveDeterminismTest` 0.5 s,
   `SaveRefusalTest` 0.1 s, `CodecRegistrationTest` under 0.1 s), outside the shares of the budget table; the full
   build stays at about 80 s.

### Step 3

10. **The decoder checks; sinks only receive** (design 6.3 updated). Every file-only rule runs in `SaveDecoder` and
    its readers, not in a `CheckingSink`, so what is valid never depends on the sink: `parse` decodes into
    `DirectorySink`, which keeps the module names, and the building sink of step 4 receives checked data only.
    `ObjectTable` keeps per object its kind, its type (its function for a function value, its event for a
    subscription), its owner, its offset and three flags (referenced, active, listed), and no outgoing references:
    each reference leaf is checked as it is read against the objects written before it (V7, V11), and V10 when the
    registry lists are read. There is no `mapKeys` callback: V9 runs inside the decoder on the saved keys (`SavedKeys`
    through `MapStorage.loadingIndex` and `indexLoadedKeys`, charged to a `ProbeBudget` of 64 units per input byte),
    and the building sink runs the same builder again on its converted keys (refinement 5). `SavedKeys` mixes each
    key's scalars into `MapStorage`'s hash `31 × h + s` in file order (the tags, then each variant's fields; `f32`
    through `Floats.keyBits`, strings through their hash) and compares keys scalar by scalar, charging 1 per scalar and
    the length of each pair of strings it compares; an entry whose variant no other entry selects is distinct without
    a comparison. The index is discarded, since the hash of a saved key is not the runtime hash of its converted key.
11. **The sink contract as built** (the step's text updated). `SaveSink extends SequenceListener`; it is typed per
    object kind instead of one `beginObject`: `beginList(index, type, immortal, length)` and `beginMap(index, type,
    immortal, count)` (the keys' sequence, then the values'), `beginFunction(index, function)` (one sequence of one
    value per capture, in the entry's capture order), `beginSubscription(index, active, event, owner)` (an active one's
    handler as a sequence of one value of the handler type, which the decoder derives as `fn(event parameters)` without
    a result and finds in the type table); then `endObject(index)`. The Java table arrives as
    `codecValue(index, codec, block)` and `enumConstant(index, enumClass, name)`, the roots as
    `moduleVariable(module, variable)` and `hostVariable(index)`, each followed by its value's sequence, the host arrays
    as `beginHostArray(name, length)` and one `hostColumn` per column. A sequence of no values is begun and ended
    without entering its type. Reference leaves arrive as FMT8 encodes them (a collection's object index + 1, 0 for
    the empty constant; a Java value's index + 1, 0 for null; a subscription's object index; a function value's
    `(n << 2) | f`). The schema arrives as `SavedSchema` of `SavedType` records (a sealed interface),
    `SavedFunctionEntry` and `SavedEvent`; the directory as `SavedModule` and `SavedHostVariable`.
12. **Rules `parse` adds to the design's** (design 6.1 updated): a cycle of structural types (`Option`, `Result`,
    `Array`, `List`, `Map`, function types) must pass through a named type, as no such type can be written; every
    entry of the Java table is referenced (as V7 for objects); a host variable carries a value exactly when its type
    is a script-value type; the names of each table (modules, variables of a module, host variables, events, codecs,
    enum classes, host arrays, columns of a host array, captures of a lambda) are unique, as are field and variant
    names within a type; a lambda has an enclosing function, of a smaller index (amendment 5), of its own module and
    not a global path, and only a lambda has one; an ordinal is at most `Integer.MAX_VALUE`; a sum type has at most
    256 variants (`Limits.MAX_VARIANTS`); a function type has at most 253 parameters, counted as parameters: slots
    depend on struct layouts, and a function type of more than 253 slots matches no function of the restoring code,
    which restore's matching reports; a `COROUTINES` section's count is 0 and an object of kind 4 is malformed (format
    1 saves none). V11's `f = 1` is accepted for every function without captures (named functions, handlers and
    lambdas without captures): the schema carries no other mark of an installation constant, and each of them has
    one. The containment depth of V5 is measured as the compiler measures it, a container being one level more than
    its deepest component, so a type the compiler accepts is never refused.
13. **Tests as built.** `SaveSeeds` holds eight saves of at most 2 KB (an empty VM, the determinism state, sums,
    keys of every key type, sharing, functions and subscriptions, host variables and arrays, Java values), on which
    `SaveTruncationTest` cuts every prefix, as written (the checksum fails) and with the checksum recomputed (the reader
    meets the cut, at every section boundary and inside every section), and `SaveMutationTest` changes every byte four
    ways, as written (every change is rejected) and with the checksum recomputed (each parses or is rejected; at least
    a third must be rejected, so that the test is not vacuous). `SaveFuzzTest` makes 20,000 inputs (`save.fuzz.count`)
    from a fixed seed, each up to 8 random changes (a random byte, an edge value, an insertion, a removal, a copy from
    elsewhere) with the checksum recomputed; a run of 1,000,000 found nothing. `ParseOracle` checks every parse of
    these classes and of `HostileSaveTest` and `InvalidSaveExceptionTest`: nothing but `InvalidSaveException`
    escapes, and `ThreadMXBean.getThreadAllocatedBytes` (`AllocationMeter`, reflective as in `AllocationProbe`)
    measures at most 64 × input + 64 KiB; a parse above the bound is measured once more, since the first run of a
    code path in a JVM links call sites and loads classes (up to about 300 KB, whatever the input). `HostileSaveTest`
    writes each case of the step by hand with `SaveParts` and `SaveFileBuilder`, plus counts of 2^32 − 1 with no bytes
    behind them, zero-width elements, struct keys colliding through the last two of 30 fields, overlong varints,
    forward and self references of types and functions, a type cycle without a collection, duplicate types of each
    kind, garbage behind a valid checksum, non-canonical varints, strings and NaNs (accepted), and a
    `java.lang.Runtime` opaque type (parsed, never loaded). `SaveSandboxTest` also
    forbids `Class.getMethod`, `getField` and their declared forms, `ClassLoader.defineClass`, every `Lookup.find*`,
    `Method.invoke` and any call of an enum's `valueOf(String)`, allows `CodecTable.guardedWrite`'s `findVirtual` by
    a constant name, and proves itself on a test class that calls `Class.forName` and `TimeUnit.valueOf`. The context
    of a message names an object's type before the part being read (`OBJECTS, object 0, Map<i32, i32>, keys`) and a
    root's after it (`ROOTS, module 'm', variable 'v1', bool`). `SaveDeterminismTest`'s builders became package-private
    and `SaveWriterTest.assertSections` also parses each save. In the full build the costly classes take 1.6 s for
    truncation and mutation together (share 4 s), 1.0 s for fuzzing (3 s) and 1.4 s for `HostileSaveTest` (2 s); the
    other new classes take 0.5 s together; the build stays at about 85 s.
14. **Deliberate breaks as run.** Every check of the decoder was disabled once (each `throw` of a rule made
    unreachable, or the rule's switch arm or bound changed), with the save package's tests run each time. The plan's
    two: without V2's bound on a map's entry count, `HostileSaveTest.aMapCountAboveTheMaximumEntriesIsRejected` fails
    (the count is still refused for the bytes it lacks, under another message, which is why the fuzzer cannot tell);
    without V11's kind check, `HostileSaveTest.aListWhereAMapIsExpectedIsRejected` fails. Of the other 86 breaks, nine
    were first caught by no test (the depth found through finished types, an unknown function kind, an ordinal above
    `Integer.MAX_VALUE`, a global path enclosing a lambda, a capture named twice, more than 256 variants, a
    subscription leaf naming a list, a host array named twice, a file ending before its first section), two only by
    the mutation and fuzz tests (a function leaf naming a list, a function index out of range), and one by none (the
    charge per scalar of a struct key compared): each got a hand-written case in `HostileSaveTest`, which then caught
    its break. Only removing the shortcut for a variant selected by one entry (`SavedKeys`) changes nothing a test
    sees: it saves comparisons and is no rule.

### Step 4

15. **Two passes over the save** (design 9.3, 10.1 phase 1 as built). `StateMatcher` decodes the save twice: first
    into `SkeletonSink`, which keeps the directory, the Java table's entries, each object's kind, type, flags and
    outgoing references, the roots, the registry lists and the variants saved values select (`SaveSkeleton`), but no
    scalar; then, once every question is answered and every plan built, into `BuildingSink`, which builds the values.
    Between them it walks the kept state twice from the kept roots (`ValueWalk`): walk A, from every kept root and every
    subscription of a kept module, decides what is asked (the types, functions and events kept values use); walk B
    leaves out the subscriptions of events that a `cancel` dropped, and decides what is built. An object, function or
    Java value no kept root reaches is neither asked about nor built, and its path is the first the writer's walk
    meets (a map's key texts are built from its saved scalars, cut at 40 characters with `…`).
16. **The matcher's order** (design 9.6 and the `Migration` Javadoc updated): modules, in saved order; module
    variables; host variables; the named types kept values use (walk A, through the variants they select), in schema
    order; the holders whose types changed (roots in saved order, then binding host variables); the fields and
    variants of the plans, in the order plans are first needed (the work list); the functions values refer to, in walk
    order; the events active subscriptions of kept modules use, in schema order; the host arrays, in saved order; then
    value-level mismatches as the second pass meets them: Java values, objects, roots. A `TypeMissing` that fails makes
    its holders' type changes unasked: the type's mismatch already fails them (`TypeMatcher.mentionsMissing`).
17. **X3 as built.** Widening applies to a holder's own type: a variable's, a field's, a capture's, through `Option`
    and `Result` components; a collection's element, key and value types must be the same, else the holder's type
    changed. A Java type widens to a declared supertype by class (`isAssignableFrom`): K2's class check of each value
    read is the per-value check.
18. **Host variables as built** (design 9.2 rows). A saved host variable (one whose value is saved) whose type changed
    accepts `reset`, which keeps the host's current value (no value in `DetachedState`), and `convert`. A binding one
    (a Java type, or a struct with Java-typed fields: no value saved) is checked by path and type only: a type change
    is a `HostVariableTypeChanged` asked after the roots' type changes, whose only answer besides `fail` is `reset`,
    which keeps the host's value. `HostVariableMissing`'s fourth reason, `is now of a Java type`, applies only to one
    whose value is saved.
19. **What step 4 leaves to step 5.** `DetachedState` holds no list of slots: `RestoreSlots` (the `SlotProvider` of
    a VM's runtime, `VmRuntime.restoreSlots()`) keeps the lambda slots it made, per identity, and the unavailable
    slots it made (`unavailableSlots()`), all unlinked, as are path values' slots; step 5 links them at installation.
    The objects built keep the counts of new objects for step 5's recount. Empty storages, one per descriptor, are
    cached per `RestoreSlots` rather than VM-wide.
20. **Codec reads and converters** (K2, R2-m9 as built). A codec's `read` and a converter run through
    `CodecTable.callGuarded`, a method handle that turns any exception into a value, so that main code catches no
    `Exception`; `SaveSandboxTest` allows its `findVirtual` of `Callable.call` (`CodecTable.guardedCall`), as it
    allows `guardedWrite`'s. K2's checks run in this order: an exception (an `EOFException` is "read past the end of
    its bytes"), bytes left unread, `null`, a value not an instance of the codec's class; the first that fails is the
    `ValueRejected`'s reason. `CodecMissing` and `EnumConstantMissing` are asked once per codec or constant (X6), and
    the replacement answers every value that needs it. A `replace` that is no scalar host value of the holder's type,
    and a `convert` between types that are not both scalar (X9), are refused (`not accepted: … is not possible: …`).
21. **Function binding as built** (interim rules). `rename`, `rebind`, `unavailable` and `cancel` answers to a
    `FunctionMissing` are refused as `no answer to it`, like any answer a mismatch does not accept. A capture whose
    type changed is asked as a `FieldTypeChanged` whose type is the lambda's display name (`m.make.<lambda>`), with
    `reset` (zero value) and `convert`.
22. **Tests as built.** `Evolution` saves a VM of an engine with modules given as `name: text` and decodes the bytes
    against other modules compiled for a new VM, through `StateMatcher.decode` and that VM's `RestoreSlots`.
    `StateMatcherTest` covers each non-function row of 9.2, its default (the exact message), each answer it accepts,
    answers it refuses (`reset` to a module, a rename to a taken or unknown name, `null`, `replace` of a non-scalar),
    a hook's exception, the renames, X3, X7, the four `HostVariableMissing` reasons, binding host variables, events,
    codecs, enum constants (a JDK enum declared under the saved name), host arrays and a named `FunctionMissing`
    whose `rename` is refused; and the order of five unresolved mismatches of four kinds. `ConversionPlanTest`
    converts a list of a million values of 31 nested sums, each of whose two variants holds the next (2^31 leaves),
    whose innermost variants gained a field, under a 30-second preemptive timeout; and the reorder, drop, default
    and zero value of every element's fields. `CodecReadTest` declares the codec `item` again with reads that fail each
    of K2's checks (the wrong class through a `Proxy`, as Java's types forbid it otherwise), a replacement, and a
    codec that is not idempotent, which nothing detects. `CaptureCheckTest` writes the fingerprint of the current
    lambda over the saved one's (and the checksum again): captures omitted, added or named otherwise fail as `captures
    differ`; a capture's type change is asked and converted. In the full build the four classes take 5.4 s (3.9 s
    for `ConversionPlanTest`, most of it saving and converting the million values; 1.5 s for the other three), above
    the 4.5 s that steps 4 to 11 share: the nested case alone is about 3 s, and the budget needs the orchestrator's
    decision (fewer values, or a larger share); the build stays at about 90 s.
23. **Deliberate breaks as run.** Each ask of the matcher was broken twice, with the four classes run each time: made
    silent (the mismatch neither asked nor reported, as if `fail` were a resolution) and made to accept no answer.
    Every break was caught: module, variable, host variable, type, field, added field, variant, type change, event,
    codec and enum constant, codec read, converter, X7, host array and function asks by the tests of their rows; the
    binding host variable's silent ask by `aBindingHostVariableIsCheckedByNameAndTypeOnly`. The semantic breaks: plans
    per leaf (memoisation off) exhausts the heap in `ConversionPlanTest`'s nested case and fails
    `aMissingFieldFailsByDefaultOncePerFieldAndMayBeDroppedOrRenamed` (asked once per plan); fields matched by
    position, defaults and zero values swapped for reset and added fields, X3 off, a converter's result ignored, a
    replacement ignored, K2's end-of-input, leftover and class checks, a wrong `HostVariableMissing` reason, and the
    report sorted instead of in the matcher's order were each caught. Of the capture checks, a capture named otherwise
    was caught by no test and got `aSavedValueWhoseCaptureIsNamedOtherwiseIsAFunctionMissing`; weakening the count
    check alone changes nothing, since the name check then refuses the same values.

### Step 5

24. **Cut point taken.** This commit holds `Vm.restore` (both forms), the four phases, `SaveRoundTripTest`,
    `RestoreTest` and `FunctionBindingTest`; `SchemaEvolutionTest`, the hostile extension of refinement 11 (with the
    function-type slot and maximum-length host array cases carried over from step 3, and the step-4 gaps: converted
    values of a variant rename) are left to a second commit of this step.
25. **The recount ends phase 2** (design 10.1 updated), not phase 4: the initialisers and handlers of phase 3 must
    run on exact counts. The restored subscriptions phase 3 has not listed yet count as roots until they are listed
    (`restored events.<path> (module <owner>)`). Phase 4 recounts only if phase 3 left the counts dirty.
26. **Restore as built.** `StateRestorer` (phases), `RestoredLinks` (slots linked after the installs: the values of
    the global paths the state holds, unavailable slots to a trapping target typed by `valueCallTypeOf`, and a check
    that the linkage linked every lambda slot, which `ModuleLinks.lambdaSlot` now shares between `RestoreSlots` and
    `FunctionConstants`), `VariableInitializers` (`$init$name` called through `HostEntry.wrap` and a `Supplier`
    proxy, its compound scalars read from the return registers), `RestoredCells`. Phase 1 checks the modules as a
    batch against an overlay of the definitions (`GlobalState.batchDifferences`, `BatchOverlay`, `BatchModule`):
    imports, interface uses, dependencies, publications and their uses, every difference in one
    `DefinitionsChangedException` whose messages are joined by lines. V4 is a predicate of the decoder
    (`SlotProvider.isFieldlessEngineStruct`), so its `InvalidSaveException` has an offset. A variable without a
    restored value and without an initialiser that completes is refused in phase 1 (`IllegalStateException`).
    Modules attach in list order (an importer links its imports' cells); at commit the module table is sorted by
    installation number, so that a later save writes the restored order as the saved order. The installation number
    is a component of `InstalledModule`. Empty storages of restored state are VM-wide, one per descriptor
    (`VmRuntime.loadedEmptyStorage`), not per `RestoreSlots` (amendment 19). Each registry counter continues after
    the highest restored sequence (`EventRegistry.continueAfter`), not the restored count.
27. **SP3 and the unusable flag as built.** `HostEntryState` holds both flags: `setDefinitionsLocked` during phases 2
    to 4 (checked by `Vm.load`, `loadAll`, `install`, the `define*` methods, `permitReplacement`, `HostArray.bind`
    and `setLength`), and `markFailed` when phases 2 to 4 throw; `requireUsable` checks it first, so every handle
    refuses with `this VM's restore failed; create a new VM`. The used-VM check reads the `installations` counter: a
    VM in which an installation ever began, failed ones included, is refused.
28. **Unavailable values in restores** (design B5 updated): the matcher binds no function that only unavailable
    references name, and asks nothing for it (it asked a `FunctionMissing`, so a VM with a failed installation could
    not be restored). `SlotProvider.unavailableValue` takes the saved descriptions of the function and its enclosing
    functions (captures whose types the code still has, `TypeMatcher.currentOf`), one slot per description; the VM
    keeps them (`VmStateView.restoredUnavailable`), and `FunctionDirectory` falls back on them, so that the restored
    VM saves the same bytes. A failed installation of the same module name afterwards keeps its own retired schema
    first.
29. **Bugs of earlier steps fixed**, each with a test that failed first: a cancelled subscription made
    `BuildingSink` index the event table with `-1` and announce a handler that is not in the file, which shifted every
    later value (`SaveRoundTripTest.aCancelledSubscriptionBeforeOtherValues`); `HolderMatching` indexed the module
    table with a host variable's owner (`hostVariablesTakeTheirSavedValues`, with more host variables than modules);
    the current code knew only the named types its modules mention, so a host variable of an engine struct no
    module names was a `TypeMissing` (`CurrentCode` now also takes the types of the VM's host variables at the saved
    paths).
30. **`ConversionPlanTest` shrunk** (build time): the nested case has 1,000 elements instead of a million (0.05 s
    instead of 3.7 s), and `eachPairOfTypesBuildsOnePlan` asserts the exact number of struct and sum-type plans built
    (`StateMatcher.plansBuilt`, for tests) over 12 nested sums held by two variables and a list: 12. With
    memoisation off (`memoised` never returning the known plan) it fails with 12,285, where the nested case runs out
    of heap.
31. **Deliberate breaks as run** (`RestoreTest`, `SaveRoundTripTest`, `FunctionBindingTest`, `HostileSaveTest`,
    `StateMatcherTest`, `VmInvariantsTest`): the recount skipped (`collections`, by `VmInvariants`); the restored
    subscriptions not listed (`subscriptions`, `positionsAndDispatchOrderFollowTheSavedModules`,
    `namedFunctionsAndLambdasBindToTheCurrentCode`); the subscription counter not continued (caught by nothing:
    `aNewSubscriptionComesAfterTheRestoredOnes` added); the unusable flag not set
    (`aTrapInAnInitialiserLeavesTheVmUnusable`); phase 1 not exclusive (`aCodecReadingTheSaveCannotUseTheVm`); the
    definitions not locked (`anInitialiserCannotChangeTheVmsDefinitions`); the installations counter or the table
    order not set (`positionsAndDispatchOrderFollowTheSavedModules`); the used-VM check off
    (`aVmInWhichAModuleWasEverInstalledIsRefused`); new initialisers skipped (four `RestoreTest` cases); module cells
    not written (fifteen cases); host variables not written (caught by nothing: `hostVariablesTakeTheirSavedValues`
    added); host arrays not written (`hostArraysOptedInAndNot`); the generator not restored
    (`theGeneratorContinues`); unavailable slots not linked or their descriptions not kept
    (`anUnavailableValueOfAFailedInstallation`); leftover path values not linked (caught by nothing:
    `valuesOfGlobalPaths` added); lambda slots not shared with the linkage (`functionValues`,
    `scalarsAndStringsInEveryHolder`, `namedFunctionsAndLambdasBindToTheCurrentCode`); V4 off
    (`aFieldlessStructTheEngineDoesNotDeclareIsInvalid`).
32. **`VmInvariants` as built.** Each registry entry is active, listed once, of its registry's event, carries its
    owner's installation number and comes in installation order; each active subscription a module variable, a
    storage or a capture holds is in a registry; the VM-wide empty storages of restored state are checked as the
    units' are. Subscription sequences within one installation are not checked (`Subscription.sequence` is not
    visible to the test's package).
33. **`FunctionBindingTest` as built.** Under the interim rules a lambda is known by its fingerprint, so a capture
    whose type changed is a `FieldTypeChanged` only behind a copied fingerprint, which `CaptureCheckTest` covers; the
    restore tests check binding to the current code, a removed function (only `fail` resolves it), B4's captures,
    and a lambda whose body changed.
34. **Second commit of step 5** (amendment 24's remainder): `SchemaEvolutionTest`, the hostile extension of refinement
    11 (`RestoreOracle`, `HostileRestoreTest`, and restore samples in `SaveMutationTest`, `SaveFuzzTest` and
    `HostileSaveTest`), `CaptureCheckTest`'s cases through `vm.restore`, the two carried-over checks, and the three bugs
    of amendment 37.
35. **The hostile extension as built.** `RestoreOracle` restores a save that parses into a new VM of a *target* (an
    engine, the host's declarations, and modules compiled once and reused for every VM, as refinement 10 does) with a
    migration that fails on everything: only `InvalidSaveException` and `StateMismatchException` may escape, a VM whose
    restore failed keeps its invariants, and a restored one passes `VmInvariants` and saves bytes that restore again,
    under the same migration, into a VM that saves them again. The allocation bound is 64 × input plus the target's
    constant: what restoring the target's own seed (or a save of its modules as their initialisers leave them)
    allocates, measured on the second run, plus `ParseOracle`'s constant; a restore above the bound is measured once
    more, as in `ParseOracle`. `SaveSeeds` keeps what made each seed (engine, host, module), so that its inputs restore
    with its own code. Of the inputs that parse, `SaveMutationTest` restores a seeded sample of 64 per seed and
    `SaveFuzzTest` 300 (`save.fuzz.restored`; amendment 40), each requiring both outcomes to occur. **Truncation** gives
    no input that parses (every prefix is rejected, which the test asserts), so it has no restore sample. Every file
    `HostileSaveTest` accepts is restored too, into a VM without modules or declarations. The cases only `restore`
    rejects are in a new class, `HostileRestoreTest`, and in the classes whose machinery they need: an unknown codec,
    enum constant or event in `SchemaEvolutionTest`, the captures of R2-S3 in `CaptureCheckTest`. A save holding
    `java.lang.Runtime` as an opaque type is a `TypeMissing` (the type is matched by name among the classes the engine's
    declarations reach). A run of 200,000 fuzzed inputs with 30,000 restores found nothing.
36. **The two carried-over checks** (amendment 12; tests in `HostileRestoreTest`, no code change needed). A function
    type of 253 parameters of a two-field struct (506 slots) can be the type of no holder of the restoring code, so
    every holder of its values has another type: its values are never bound, whether installation constants or
    unavailable values, and `reset` or `drop` restores. A saved host array without columns at
    `ColumnStorage.maximumLength()` is a `HostArrayMismatch` (bound to fewer elements than saved) before anything is
    built, within the allocation bound; within the bound length it sets the length and keeps the host's contents. An
    engine cannot declare a host array without columns (`declareHostArray` refuses a record without components).
37. **Bugs of step 4's matcher fixed**, each with a test of `SchemaEvolutionTest` that failed first:
    - The current code knew only the named types its modules and the host variables at the saved paths mention, so an
      engine struct no module names, held by a host variable whose type changed, was a `TypeMissing`
      (`aSavedHostVariableWhoseTypeChanged…`, `aBindingHostVariable…`). `SlotProvider.engineStructTypes()` adds the
      engine's structs to `CurrentCode` (design X1: engine structs match by script name).
    - A reset holder's saved value is not restored, yet the functions it held were matched, so a variable holding a
      function the code no longer has could not be reset (`aResetVariableDoesNotAskAboutWhatItsSavedValueHeld`): binding
      now walks from the roots whose values are restored (kept registry entries, and kept holders whose plans keep their
      values), after the holders' type changes are answered.
    - X8: an active subscription of a dropped module, held by a kept module's variable, was walked into, so its handler
      was matched (`FunctionMissing`) though it loads cancelled
      (`aMissingModuleFailsByDefaultAndMayBeDroppedWithItsSubscriptionsOrRenamed`): no walk enters it now.
38. **Open question for the orchestrator** (not changed): named types are asked before holders (9.6), so a holder whose
    saved type mentions a removed type cannot be reset: the `TypeMissing` accepts only `rename`, and when it fails the
    holder's type change is not asked (amendment 16). A host whose code dropped a struct must rename it to some current
    type of the same kind, or drop the variable. `HostileRestoreTest.anOpaqueTypeNamingARuntimeClassIsAMismatch` shows
    the case with an opaque type.
39. **Deliberate breaks as run** (`SchemaEvolutionTest`, `HostileRestoreTest`, `RestoreTest`, `SaveRoundTripTest`,
    `StateMatcherTest`, `CaptureCheckTest`), one per row of 9.2, each caught by the restore tests of its row (and by
    `StateMatcherTest` where it decodes the row): a variable rename ignored, a missing variable not asked, the
    initialisers of reset and new variables skipped (ten cases), a converter replaced by the identity, a missing host
    variable not asked, a read-only host variable taken as writable, the binding host variables' types not checked, a
    host variable rename ignored, field defaults ignored, a `FieldAdded` replacement ignored, a field rename ignored, a
    variant rename ignored, a type rename ignored, the dropped module's subscriptions walked into (only
    `aMissingModuleFails…`), a module rename ignored (first caught by `StateMatcherTest` alone: the restore case now
    checks the renamed module's variable), the functions of reset holders matched, the engine's structs left out of the
    current code, an event's `cancel` ignored, codec and enum replacements ignored, the host array length check off
    (also `HostileRestoreTest`'s maximum length), X7 collisions not detected, X3 off, a host array column's kind not
    checked, and saved host variables not written.
40. **Times** (class time in the full build, which takes about 85 s when the machine is quiet; the last run, at a load
    of 4 from other work, took 106 s with `ScriptSuiteTest` at 28 s instead of 7). With 500 restored fuzz inputs
    `SaveFuzzTest` took 3.0 s and 3.1 s (share 3 s), so it restores 300 (2.7 s under load); `SaveTruncationTest` and
    `SaveMutationTest` take 0.5 s and 2.9 s (share 4 s). The hostile classes took 2.5 s and 1.5 s (share 2 s):
    `HostileSaveTest` now restores the nested-sums case on 1,000 elements (its million still parse) and
    `HostileRestoreTest` restores 2^14 natural keys instead of 2^17, which brings them to 2.2 s and 0.4 s in the loaded
    run: above the share, for the orchestrator to decide. `SchemaEvolutionTest` takes 0.6 to 0.8 s and
    `CaptureCheckTest` 0.2 s of the 4.5 s that steps 4 to 11 share.

### Step 6

41. **Classes as built.** `FunctionBinding` resolves each saved function a restored value needs, enclosing chain
    first, outermost first, over the same walks as `StateMatcher` (no reset holder, no dropped module's
    subscription); `SiblingAssignment` is the assignment of B2, pure and computed once per bound enclosing function
    (or once per event and module for handlers); `SavedFunctions` indexes the saved entries (lambdas by enclosing
    entry, handlers by module and event) and names them; `NamedFunctions` is B1's lookup with type renames, and the
    refusals of `rename` and `rebind`. `CurrentCode` lists the lambda literals of each enclosing function and the
    handlers of each event, in source order.
42. **Exact pairing in two passes** (design B2 updated): the saved lambdas values hold pair first, each with a current
    one that has a slot; the enclosing identities no value holds pair second. In one pass, an inlined lambda that only
    encloses values could take the slotted twin a value needs
    (`FunctionBindingTest.aValueTakesItsTwinBeforeALambdaThatOnlyEnclosesValues`). A substitution's candidates have a
    slot too when values hold the saved lambda. Uniqueness counts the claims on each candidate; ambiguous pairs go to
    the first unclaimed candidate in source order, so two saved lambdas never share one.
43. **Handlers** (design B2 updated): declared handlers of one event in one module pair exactly by body fingerprint and
    type, then by order among the unmatched, which is reported as a `LambdaSubstituted` (unique when nothing else
    claims the candidate; `DEFAULT` accepts it). A handler, and a lambda no value holds, is never asked
    `FunctionMissing`: without a partner, the valued lambdas inside it are asked about themselves. No value denotes a
    handler or the module initialiser, so a value naming one (a forged save) is a `FunctionMissing` (`is not in the
    current code`).
44. **`LambdaSubstituted` texts** (design B2 and `Mismatch` Javadoc updated) name both sides with the ordinal of each
    lambda and handler part, `m.make.<lambda>#1` or `m.on tick#1`, since two lambdas of one function have the same
    frame name. `FunctionMissing` keeps the frame name without ordinals, as step 4 built it.
45. **Enclosing-only named functions** (design B1 and B6 updated): their type is compared by name without asking
    (`TypeMatcher.namesWithoutAsking`), so a type only their signature mentions is never a `TypeMissing`
    (`anEnclosingFunctionMentioningATypeNoValueHoldsBindsWithoutAskingAboutIt`). Their `FunctionMissing` accepts
    `rename` (the lambdas inside follow, R2-S5) and `rebind`, `unavailable` and `cancel`, which change nothing (the
    `rebind` target must exist, its type is not checked): the valued lambdas inside are asked about themselves.
    `rebind` never makes the lambdas inside follow. Because B1 now asks about an enclosing function whose signature
    changed, `CaptureCheckTest`'s omitted-capture and retyped-capture cases keep `make`'s signature and change only its
    body, and `StateMatcherTest`'s removed-function case pins a `rename` to a function of the saved type.
46. **Refusals.** `rename(name)`: `names the module initialiser`, `names no function of module '<m>'`, `names a function
    the save also has, or one another function is renamed to`, `names a function of another type`. `rebind(module,
    name)`: `names no module of the current code`, `names the module initialiser`, `names no function of module '<m>'`,
    `names a function of another type` (only for a function values hold). Each is the report's "not accepted" note.
47. **Type renames** (B1): a method or operator of a renamed type is looked up under the type's current name, through
    the saved type's resolved target; an operator matches by its name up to `(` and then by type, which also covers
    its renamed parameter types. **Gap:** an event rename is not followed for declared handlers: the handlers of a
    renamed event find no partner, so the valued lambdas inside them are asked `FunctionMissing`.
48. **Bugs of earlier steps fixed**, each with a test that failed first:
    - Design 7.3's on-demand slot was never linked: a restored value of a function the current code never takes as a
      value threw `the slot is not linked yet` when called
      (`FunctionBindingTest.aFunctionTheCurrentCodeNeverTakesAsAValueIsLinkedFromItsTable`). `RestoreSlots` records the
      constant values it made; `RestoredLinks.linkFromTables` links those the linkage left unlinked through
      `ModuleLinks.linkFromTable` (a named function by its call site if exported, else its method; a lambda by its
      value method).
    - `FunctionDirectory` described an unavailable value by the installed module's function of the same identity
      before the description the restore kept, so a function whose type changed and was made unavailable could not
      be saved (`cannot save: the function … is of type …, but its holder is of type …`;
      `HostileRestoreTest.aValueOfAHandlerOrOfTheModuleInitialiserIsAMissingFunction`,
      `SchemaEvolutionTest.aNamedFunctionWhoseTypeChangedIsMissingAndMayBeReboundOrMadeUnavailable`). A retired slot
      now takes its failed installation's schema, else the kept description, else the installed module's.
    A function value left without a binding while nothing is unresolved is now an `IllegalStateException` (a runtime
    bug), rather than a value of no function.
49. **Deliberate breaks as run** (the `internal.save` tests, `RestoreTest`, `SaveRoundTripTest`,
    `SchemaEvolutionTest`, `FunctionBindingTest`, `VmInvariantsTest`): lambdas bound by ordinal first (seven
    `FunctionBindingTest` cases including the insertion case, two `SchemaEvolutionTest` rows, the forged chain of
    `HostileRestoreTest`); B4's name-set check skipped (four `CaptureCheckTest` cases, `SaveFuzzTest` and
    `SaveMutationTest`; `HostileSaveTest`'s capture files only parse, and their restore into a VM without modules
    binds nothing, so they cannot catch it); captures' types not compared for a substitution
    (`aLambdaIsNeverSubstitutedByOneOfAnotherTypeOrOtherCaptures`, a `SchemaEvolutionTest` row); the slot preference
    reversed (caught by nothing: `aValueTakesItsTwinBeforeALambdaThatOnlyEnclosesValues` added); a value allowed to
    pair with a slotless lambda (`aValueNeverPairsWithAnIdenticalLambdaWithoutAValueForm`); uniqueness without claim
    counts (`twoSavedLambdasClaimingOneCandidateAreAmbiguous`); `rename` not binding (two `FunctionBindingTest` cases, a
    `SchemaEvolutionTest` row, `StateMatcherTest`); `rebind` binding nothing (two `FunctionBindingTest` cases, three
    `SchemaEvolutionTest` rows); `rebind`'s type check off (`noResolutionBindsAValueToAFunctionOfAnotherType`);
    `rename`'s type check off (the same and `aRemovedFunctionFails…`); the initialiser refused by neither
    (`noResolutionBinds…`); `unavailable` ignored (eight cases, the fuzz and mutation samples); `cancel` taken as
    `unavailable` (`cancelCancels…`, two `SchemaEvolutionTest` rows); `accept` refused (nine cases);
    `unavailable` on a substitution ignored (two cases); a valued initialiser or handler bound
    (`HostileRestoreTest.aValueOfAHandlerOrOfTheModuleInitialiser…`); `linkFromTables` skipped (three cases); cancelled
    handlers' subscriptions loaded active (three cases); the kept description after the installed one (two cases);
    types of enclosing-only functions compared by `isSame` (caught by nothing:
    `anEnclosingFunctionMentioningATypeNoValueHoldsBindsWithoutAskingAboutIt` added); type renames of methods and
    operators off, and operators matched by full name (`aTypeRenamedRenamesItsMethodsAndOperatorsWithTheLambdasInside`).
    The check that every value has a binding is caught by nothing when removed alone: it is a guard, which turned the
    `unavailable` break into errors instead of values of no function.
50. **Hostile saves.** Every other sampled restore of `SaveFuzzTest` and `SaveMutationTest` now runs under
    `RestoreOracle.FUNCTIONS_RESOLVED` (accept every substitution, make every missing function unavailable, fail the
    rest), so that a forged fingerprint, kind, enclosing chain or capture list reaches bound and unavailable values, not
    only a `StateMismatchException`; the seeds already hold lambdas, captures and handlers. `HostileRestoreTest` adds
    a value of a handler and of the module initialiser, and a forged chain naming a lambda of another function: it
    binds only to a lambda of that function of the same type and captures, as a reported substitution. A run of
    200,000 fuzzed inputs with 30,000 restores found nothing. **Type safety**, tried through each resolution: `rebind`
    and `rename` to functions of a wider and a narrower type, to an unknown function, module and the initialiser (all
    refused, `noResolutionBindsAValueToAFunctionOfAnotherType`); `accept` to a `FunctionMissing` (no answer); a
    substitution across function types or captures (never a candidate); a forged entry naming a lambda of another
    enclosing function, a handler or the initialiser (bound only to a function of the holder's type, or missing).
    The decoder already guarantees a function value's entry type is its holder's (V11).
51. **Times** (class time in the full build, 89 s in all, 8,195 tests and 13 example tests): `FunctionBindingTest`
    1.9 s (21 cases, each restored twice and saved again), `SchemaEvolutionTest` 0.9 s (five function rows added),
    `CaptureCheckTest` 0.2 s, `StateMatcherTest` 0.6 s. The hostile classes: `HostileRestoreTest` 0.3 s,
    `HostileSaveTest` 2.2 s (unchanged), `SaveFuzzTest` 1.9 s, `SaveMutationTest` 2.8 s.
52. **Fieldless engine structs in code** (step 7, extra item 1; a bug since milestone 4). `var m = Marker {};` with
    a struct without fields that only the engine can declare threw `NoSuchElementException` in
    `RegisterTransfers.returnOf`: a compound value of no scalars has no first scalar to return. Such a value is now
    returned as `void` (`MethodDescriptors.resultOf`), a call of a function returning one is a statement, and its
    discarded result emits nothing (`StatementEmitter.discardValue`). Script structs need a field, so only an engine
    struct can be fieldless: the fixture record `Blank` (declared as the struct `Blank`) and
    `structs/fieldlessEngineStruct.script` cover it as a local, a field, a collection element, a map value, a
    returned value, a function value's result and a lambda's.
53. **The unit type in saves** (format 1, before the goldens; a bug of step 2 found by the suite round trip): a value
    of `()`, the payload of `Option<()>` and `Result<(), E>`, made the writer fail (`SequenceWalker` read a scalar it
    does not have; `SaveSchema` had no type kind for it). Type kind **16** is the unit type: each value is one `0`
    byte, as a struct without fields is, which the reader checks (V12: `the byte of a value of () is 1: it must be
    0`); the matcher and the plans treat it as a leaf without scalars. `HostileSaveTest`'s unknown type kind is now
    17. Tests: `SaveRoundTripTest.unitPayloads`, `HostileSaveTest.aUnitByteOf1IsRejected`, the suite's files of
    unit payloads. Design 4.4 and V12 updated.
54. **A storage held as a list and as an array** (a bug of step 2 found by the suite round trip): `toList` and
    `toArray` share their receiver's storage (design 2.4), so one storage may be held as a `List<T>` and an
    `Array<T>`, and the reader refused the save, a reference's type being its object's (FMT8). The writer's walk now
    keys objects by identity and by whether a reference holds them as an array (`ObjectGraph.find`): such a storage
    is written as two objects, one of each type. It is copied on its first change either way, so the restored VM
    behaves the same; only its holder counts differ from the saved VM's. Tests:
    `SaveRoundTripTest.storageHeldAsListAndArray`, `collections/lists/tagOnlyElements.script`.
55. **A missing type may be gone** (amendment 38, decided): `TypeMissing` accepts `drop` besides `rename`. The type
    is then gone, and each kept holder whose saved type mentions it outside a named type (a variable, a host
    variable, a struct field, a variant's field, through `Option`, `Result`, elements and map keys) is asked about
    its own type change instead of being skipped (amendment 16 still skips them when the `TypeMissing` fails). Such a
    question accepts `reset` only: no value of a gone type is converted (`TypeMatcher.mentionsGone`), kept or bound;
    a holder left unresolved fails the restore. A saved lambda capturing a gone type binds to no current lambda and
    is asked `FunctionMissing`. `Mismatch.TypeMissing`, `Resolution.drop` and design 9.2's table updated. Tests:
    `SchemaEvolutionTest.aGoneTypeAsksEachHolderThatMentionsIt` (a variable, a field, a list's element, a map's key),
    `aValueOfAGoneTypeIsNeverConverted`, `aGoneTypeInAVariantsPayloadAsksAboutTheField`,
    `aLambdaCapturingAGoneTypeIsMissing`, and the opaque type of
    `HostileRestoreTest.anOpaqueTypeNamingARuntimeClassIsAMismatch`.
56. **The suite's save directives and round trip as built** (design 16.6 updated). `// setup: save and restore`
    performs again on the new VM every binding directive performed so far, with the objects the object directives
    made; host arrays are bound to the same Java arrays; `seed` is not performed again, the save holding the
    generator. The test engines declare a codec for each fixture class that is not an enum (`FixtureCodec`, by id
    against `FixtureObjects`, a `ScopedValue` bound during saves and restores, since test classes run concurrently
    on shared engines) and opt every `// setup: hostarray` into saves. The round trip runs at the end of each file
    only (refinement 10), with the modules compiled once. `// setup: no round trip: REFUSAL` names the refusal, the
    start of the message the save or the restore fails with, which the runner checks, so a stale or wrong opt-out
    fails the file. A file that loads its modules together cannot save and restore between them (`ScriptRules`).
    Three files opt out, none of design 16.6's categories (no file of the suite holds a Java proxy or a VM handle in
    script state, and the failed installations' retired values restore as unavailable): `opaqueInaccessibleClass` and
    `opaqueModuleVariable` hold an object of the inaccessible `Lair`, which no codec can name (W1); and
    `replacedModuleFunction`, whose module replaces a function another module publishes: the permission names a
    defined function, which the restoring VM has not before the restore installs the publisher, so the restore
    refuses the replacing module as a batch publishing a path twice (`DefinitionsChangedException`). That is a
    **gap** of restore (documented on `Vm.restore`): the host cannot express the permission before the restore. The
    host performs such a permission again only where it can. `// setup: migration` answers mismatches by the names
    of design 16.6, a lambda by the text of its `LambdaSubstituted` (`m.make.<lambda>#1`); since no restore of this
    step meets changed code, its runner support is tested through `SuiteMigration` in `StandardTestHostTest`.
57. **Types no saved value selects** (a bug of step 4 found by the suite round trip): a named type mentioned only
    by a variant no saved value selects (the error of an `Ok` holder, the payload of a `None`) has no resolved
    target, and the matcher took the holder's type for another (`variable 'latest' was of type 'Result<string,
    GameException>' and is now of type 'Result<string, GameException>'`). Such a type is now compared by its name and
    kind (`TypeMatcher.comparedTarget`). Test: `SaveRoundTripTest.typesNoSavedValueSelects`.
58. **Golden files as built.** Six cases: `noModule`, `values`, `collections`, `functions`, `events`, `java`, every
    save at most 672 bytes. The fixed engine adds to the plan's an event `tick: i32` (a subscription needs one), the
    host functional interface `Callback` and a `rune` codec for `Rune`, a class the engine does not declare, which
    scripts hold as an opaque value (`Monster.mark`); `Monster.runNow(Callback)` freezes a script function as Java
    receives it. The `resume` function is the last installed module's; `noModule` has none. A restore uses the
    modules the run compiled, as a game does: `compileAll` refuses a module using a path another module of its batch
    publishes without importing it (E0310). Methods and operators are not values in the language; the save names
    them as the enclosing functions of lambdas they make. Exact bytes the earlier steps did not pin (extra item 3):
    an opaque Java value (`java`: `Rune` by its codec, type kind 6), methods and operators (`functions`: the lambdas
    of `Money.scaler` and `Money.-`), a frozen copy (`functions`: `kept[0]`, stored by the function `runNow` froze),
    a published path's value and an unavailable value of a failed installation (`functions`).
59. **`ContinuationTest` as built.** One module (entity updates, quests whose subscriptions cancel themselves, a
    dialogue state, collections changed in place, random draws), compiled once. The uninterrupted run saves after
    each of its 50 steps; each save is restored into a new VM that runs the steps left. The seeded generator runs
    200 operations × 20 seeds, a chained save and restore before an operation with probability 1/20. Both compare
    output, the counted objects with their holders (`VmInvariants.counts`, new) and the final bytes.
60. **Gaps left.** An event rename is still not followed for declared handlers (amendment 47): events are matched
    after functions are bound, and only those active subscriptions use, so closing it means asking `EventMissing`
    for the events of handlers that enclose saved lambdas before the binding, a change of the matcher's order
    (amendment 16), left to the orchestrator. The replacement permission of amendment 56.
61. **Deliberate breaks as run.** The generator and host-array sections written in swapped order: caught by
    `GoldenSaveTest` (the first and third checks), and also by every round trip, the reader refusing the order. The
    restore skipping the generator's state: 14 suite files by the end round trip's byte check (`seededSequence`,
    `generatorContinues`, the `random/` files, ...), both `ContinuationTest` cases, two `GoldenSaveTest` checks and
    `SaveRoundTripTest.theGeneratorContinues`. The restored copy performing no binding directive again: 201 suite
    files and `StandardTestHostTest.aSaveAndRestoreContinuesInTheRestoredVm`. A stale opt-out not reported:
    `aStaleNoRoundTripDirectiveIsAProblem`. Migration answers ignored: `migrationAnswersResolveTheMismatchesTheyName`.
    The round trip's byte check removed alone: caught by nothing while the implementation is right; it is what
    caught the generator break. `drop` not marking a type gone: three `SchemaEvolutionTest` rows and
    `HostileRestoreTest`; a gone type's holder converted: `aValueOfAGoneTypeIsNeverConverted`. A storage held as a
    list and an array written once: `storageHeldAsListAndArray`, `tagOnlyElements.script`, `sharingSurvives.script`
    and `GoldenSaveTest`. The other fixes were tests that failed first.
62. **Times.** Full build 88 to 93 s in two runs (8,228 tests and 13 example tests), 89 s before the step: the
    end-of-file round trip adds about 1.5 s to `ScriptSuiteTest` run alone (7.0 s without, 8.4 to 8.8 s with, 1,790
    files), within its 6 s target. Run alone: `ContinuationTest` 0.6 s, `GoldenSaveTest` about 0.6 s. In the full
    build, where classes run concurrently, class times are inflated and noisy: `ScriptSuiteTest` 20 to 26 s,
    `ContinuationTest` 6 s, `GoldenSaveTest` 1.4 to 1.8 s; measured that way, `ContinuationTest` alone exceeds what
    is left of the 4.5 s share of steps 4 to 11, though the build's wall time did not grow measurably.

### Step 8

63. **Classes as built.** `Engine.compileReload` over `BatchCompiler.compileReload`, which compiles against a
    `ReloadScope` (the snapshot without the replaced modules' interfaces and definitions) and reports E0304 for a
    replacement whose imports lead to an installed module outside the batch that imports it; `ModuleInterface` gained
    `imports` (the modules it imports) for that walk. `CompiledModule` carries a reload flag; `Vm.install` and
    `Vm.installReload` refuse the other kind with the exception table's messages. `Vm.installReload` and both
    `Vm.reload` run `internal.runtime.ReloadInstaller`, whose phase 2 and handler registration go through
    `ReloadSwitch` only. Identity mode: `IdentityTable`, `SaveWriter.write(view, identities)`,
    `SaveDecoder.decode(..., identities)`, the sink callbacks `identityValue` and `subscriptionIdentity`,
    `StateMatcher.decodeReload` and `DetachedState.keptSubscriptions`. `RestoreSlots` serves the round trip too: the
    kept modules bind through their installed links (a value of theirs made then is linked at once from the function
    table) and an existing path value is reused. `InstalledModule` keeps its `CompilationResult` (HR3 reads the
    importers' interface uses, the round trip their schemas). Runtime-only members: `FunctionSlot.rebind` (a settable
    identity) and `unavailableTarget`, `Subscription.replaceHandler` and `cancelUncounted`,
    `EventRegistry.removeDeclaredHandlers`, `GlobalState.replaceModuleInterface`.
64. **Retired descriptions are kept per slot** (design B5 updated; settles the open point of amendment 6 and replaces
    amendment 28's "first description kept wins"). `VmRuntime` keeps a weak map from each retired slot to its
    description chain (its function, then its enclosing functions, innermost first), recorded wherever a slot retires:
    a failed installation (from its schema, `SavedFunction.chainIn`), a reload (from the old schema), and a restore or
    reload binding a value as unavailable (the decoded chain). `SaveSchema` numbers function entries by chain and
    stores each entry's enclosing entry, so several descriptions of one identity coexist in a save; golden bytes are
    unchanged, chains and identities being one to one in every earlier case. This removes the per-module "last failed
    installation's schema" and the per-identity unavailable descriptions. The bug was reproduced first:
    `SaveRoundTripTest.unavailableValuesOfTwoFailedInstallationsOfOneModule` failed with `cannot save: the function
    'seven' is of type fn() -> bool, but its holder is of type fn() -> i32`; `HotReloadTest.
    valuesRetiredByTwoReloadsKeepTheirOwnDescriptions` covers two reloads.
65. **Units are defined in phase 1**, as design 11.5 says: the batch's linkage is resolved with the batch's own links
    (`VmRuntime.defineReloaded`), into which the kept cells and script call sites are seeded first; the records enter
    the VM's table in phase 2. A failure in phase 1, the definition included, leaves the VM unchanged.
66. **Slots only Java holds bind by exact identity** (design 11.2 updated). The round trip rebuilds every value the
    state holds, so the old slots that live on are held by Java (callbacks, `vm.function` proxies) or by importers'
    linkage. Each is kept, retargeted and given its identity again, when the new code has a function of the same
    identity with an equal deep layout fingerprint, an equal type and, for a lambda, the same capture layout;
    otherwise it is retired. The matcher's binding (substitution, renames, rebinds) applies to the state's values
    only: a Java-held lambda whose body changed, which is a new identity, is retired where the state's values of it
    are substituted. Conservative and sound; routing these slots through the binding needs their identities in the
    round trip's function table, left to the orchestrator. Declared handlers' slots are always retired.
67. **Retirement happens in phase 2**, with the retargeting, not in phase 4: phase 3's initialisers must not run an
    old unit's code. The success report appends, after the matcher's mismatches, one `FunctionMissing` (`was retired by
    a reload: its layout changed`, path `<held by Java>`) per old slot whose function still exists with another layout;
    the reload cannot tell whether Java holds a value of it.
68. **Writable host variables take the round trip's values** (design 11.4 updated), so that the storages they share
    with module variables stay shared; the generator and host arrays are not touched.
69. **Subscriptions.** The building sink pairs each subscription kept by identity with its rebuilt handler, or with
    none when it loads cancelled; phase 2 sets the handler, or cancels it without releasing (the recount follows).
    Registry arrays are not replaced, subscriptions never leaving them: only the replaced modules' declared handlers
    are removed, and the new ones registered in phase 3 under the kept installation number, so at the module's
    position. An addition takes the number after the VM's last.
70. **`VmInvariants.checkAfterReload`.** Besides `check` and `StateSchemaAgreement` for every module, it reveals the
    target of every script and host call site with the current module class's lookup and requires that class as the
    declaring class (a trap, not a direct handle, passes). Slot targets are wrapped (`dropArguments`), so for slots
    only the identity is checked against the current schema: weaker than the step's text for slots.
71. **The interim refusal** applies when a replaced module's old or new version, or an addition, has any
    publication. Snippets link modules only through global paths, so it covers a batch a snippet handle links to.
72. **Identity-mode Java entries** are two bytes (kind and index): the decoder's minimum per Java entry is 2 with an
    identity table and 3 without (found by `IdentityModeTest`). Bytes in identity mode never leave the VM; `parse` and
    a decoder without a table reject them.
73. **Deliberate breaks as run.** Lambda slots kept when type names match, the deep fingerprint ignored (the step's
    break): `javaHeldFunctionsRunTheNewCodeOrTrapWhenTheirLayoutChanged` (the `List<Damage>` callback runs instead
    of trapping). For named functions the same break is not observable: Java can hold a named function only through
    a host interface, which cannot name a module's struct, and importers that name one are refused by HR3. Kept host
    call sites not retargeted: `hostHandlesFollowKeptFunctionsAndTrapForChangedAndRemovedOnes` and, through
    `checkAfterReload`, eight other tests. Kept script call sites not retargeted:
    `anImporterOutsideTheBatchFollowsAReplacementWhoseInterfaceIsUnchanged`. Cells not kept: the same test. Retired
    call sites not trapped: `hostHandlesFollowKeptFunctionsAndTrapForChangedAndRemovedOnes`. Kept slots not rebound,
    and retired slots not retired: `javaHeldFunctionsRunTheNewCodeOrTrapWhenTheirLayoutChanged`. Kept subscriptions'
    handlers not set: `aSubscriptionHandleStillCancelsItsSubscriptionAfterAReload`. Old declared handlers not
    removed: `handlersOfAReplacedModuleKeepItsPosition`.
74. **Left behind the cut point, and gaps.** Not done: `SchemaEvolutionTest` rows through `installReload`; the
    bridged `f$host` host call site (the test engine maps no struct to a primary record); a Java-held frozen copy of a
    subscription after a reload (a module-held handle outside the batch is covered); the struct-parameter function
    value case. A Java-held lambda retired because its body changed is not in the report: only a changed layout is.
    The step-9 gaps stay as they were: an event rename is still not followed for declared handlers, and
    `replacedModuleFunction` cannot be restored; the reload core makes neither trivial.
75. **Times.** Full build 94 s (8,253 tests, 3 skipped as before, and 13 example tests), within the 100 s budget; in
    it `HotReloadTest` (21 cases) 0.46 s and `IdentityModeTest` 0.03 s; alone, `HotReloadTest` about 1.0 s.
76. **The report lists every retired slot of a named function or lambda** (refinement 2 and design 11.2 updated;
    second commit of the step). Besides those retired because their function changed its layout, the report lists,
    with reason `was retired by a reload: it is not in the current code` and path `<held by Java>`, each old slot
    whose identity the new code lacks: a lambda whose body changed (amendment 66), and a named function removed,
    renamed or rebound by the migration, whose Java-held values trap just the same. Declared handlers' slots, which
    no value denotes, are not listed. Two bugs of the first commit's entries were reproduced first and fixed: they
    named the function without its module (`scale`, against the matcher's `m.scale`) and its type with unqualified
    names (`fn(Damage) -> i32`, against `fn(m.Damage) -> i32`);
    `HotReloadTest.functionValuesTakingAStructWhoseLayoutChangedRunTheNewCode` and the reload route of
    `SchemaEvolutionTest.aNamedFunctionWhoseTypeChangedIsMissingAndMayBeReboundOrMadeUnavailable` failed. The rule
    `HotReloadTest.aSubstitutedLambdaWhoseCapturesSwappedBindsThemByName` pinned (the substitution alone) changed on
    purpose: it now pins the substitution and the retired old slot.
77. **Slots name what they call** (supersedes amendment 70's limit). `FunctionSlot` keeps its **callee** beside its
    target (runtime only, for the checks of tests): the module method or script call site the target calls with the
    function value dropped, or the target itself. `internal.runtime.SlotTarget` builds both from the callee, so they
    always agree; `ModuleLinks.targetOf` and `tableTarget` return one, and `FunctionSlot.link(target, callee)` and
    `rebind(identity, target, callee)` take both. `VmInvariants.slotsOf(vm)` records the slots of every
    installation before a reload, those Java may still hold, and `checkAfterReload(vm, slots)` checks each live slot
    among them, the current installations' and those of the values the roots reach: its identity is in its
    module's current schema, and it calls a method of the current module class (revealed with that class's
    lookup, which cracks no other class's handle) or a script call site of the current installation. Old call sites
    are adopted or trapped, so a slot through one is sound. The one-argument `checkAfterReload(vm)` checks no slot
    from before (phase-1 failures, whose VM is unchanged).
78. **`SchemaEvolutionTest` runs each row a reload can meet on two routes** (`Route.RESTORE`, `Route.RELOAD`;
    parameterised rows): the old modules are loaded into a live VM and the current ones reloaded under the same
    migration, with the same default outcome and resolutions as a restore. After each successful reload:
    `checkAfterReload(vm, slots)`, then save, restore with the same code under a fail-everything migration (no
    mismatch), save again with equal bytes. An unresolved mismatch fails in phase 1, so the reload route asserts the
    VM **unchanged and usable** (save bytes equal, `checkAfterReload`, `evaluate`), as design 11.5 says of phase 1;
    a VM is unusable only after a failure in phase 2 or 3, which
    `aResetVariableWhoseInitialiserTrapsLeavesTheVmUnusableUntilRollbackExists` pins (a reset variable's
    initialiser traps in phase 3; every kind of handle then refuses) and step 10 replaces with a rollback test, as
    it does `aFailedReloadLeavesTheVmUnusableUntilRollbackExists`. New rows on both routes: an added module,
    every unresolved mismatch a reload can meet at once, answers that would change a value's type (a converter's
    wrong result, renames to a variable or field of another type, a type renamed to one whose field changed type,
    `rename`, `rebind` and `accept` of a missing function to one of another type: all unresolved), and a lambda
    whose captured struct changed layout (its capture converted). Restore only, since a reload keeps the engine,
    passes Java objects by identity and only replaces and adds modules: host variables (saved and binding), a gone
    Java class (`aValueOfAGoneTypeIsNeverConverted`), modules missing or renamed, events, codecs, enum constants and
    host arrays. The publication row comes in step 9.
79. **The cases amendment 74 left**, in `HotReloadTest`: the bridged `f$host` host call site (the test engine maps
    `CallbackFixtures.Spot` to `vec3`, so `fn(vec3, i32) -> vec3` is bridged: kept and retargeted when its signature
    is unchanged, trapping when it changed); a Java-held frozen copy of a lambda capturing a subscription handle, of
    a kept module and of a replaced module whose lambda is unchanged, cancelling after the reload a subscription
    whose handler is a function of a module outside the batch; function values taking a struct whose layout
    changed, of a named function and a lambda, held by the state (rebuilt, run the new layout, old slots retired
    and reported; Java cannot hold such a value, its host interface being unable to name a module struct); an
    importer outside the batch holding a replaced function as a value in its linkage (the slot kept, running the
    new code); and a Java-held lambda whose body changed (amendment 76).
80. **Deliberate breaks and attacks** (second commit of step 8), each break run once on `HotReloadTest`,
    `SchemaEvolutionTest` and `IdentityModeTest`, then undone. Cells kept despite a changed layout fingerprint: the
    reload route of five `SchemaEvolutionTest` rows (a variable or field whose type changed, a reset variable, a
    widened string, a throwing converter). Host call sites not retargeted: 16 `HotReloadTest` cases, the `f$host`
    one among them, and the reload route of the added-module row. Slots of a gone or changed function kept, not
    retired: 9 `HotReloadTest` cases and the reload route of 8 rows, most through `checkAfterReload`'s slot check
    (`calls MethodHandle(...), no method of its module's current class`, `has no function in its module`). Kept
    slots not rebound: `checkAfterReload` itself, in three `HotReloadTest` cases. Slots retired for a gone function
    left out of the report: 2 `HotReloadTest` cases and the reload route of 5 rows. Slots kept by name and type
    alone, the layout ignored: `javaHeldFunctionsRunTheNewCodeOrTrapWhenTheirLayoutChanged` only; a slot taking a
    struct whose layout changed is still retired by the target's type check, and a lambda's captures by their own
    layout check. Writable host variables not written in phase 2: nothing fails, and nothing can, so design 11.4 is
    corrected: a host variable of a script-value type holds scalars and strings, no counted object, so the round
    trip's values equal its current ones; `writableHostVariablesKeepWhatTheScriptWroteAcrossAReload` pins the
    values (a computed string, a record-mapped struct) across a reload. Attacks on type safety, all refused as
    unresolved mismatches with the restore's messages: a converter returning another type, a rename to a variable or
    field of another type, a type renamed to one whose field changed type, and `rename`, `rebind` or `accept` of a
    missing function to one of another type. Function values whose parameter struct changed layout are rebuilt to
    the new code or retired; a lambda capturing such a struct reads the converted capture; swapped captures bind by
    name; no slot kept by a reload calls a replaced class (`checkAfterReload`).
81. **Times** (second commit of step 8). Full build 93 s (8,292 tests, 3 skipped as before, and 13 example tests;
    one run under load took 101 s), within the 100 s budget. Test classes run concurrently, so their times overlap:
    in the build `SchemaEvolutionTest` (71 cases, each reload-capable row on two routes) 2.5 s against 1.3 s, and
    `HotReloadTest` (27 cases) 1.0 s against 0.5 s; `IdentityModeTest` 0.04 s.

### Step 9

82. **Classes and tests as built.** `internal.runtime.ReloadPublications` decides, in phase 1, what the reload does
    to every publication and replacement of the batch, old and new (83 to 86), and is the VM's view of the
    definitions as they will be while the reload runs (`VmRuntime.beginReload`, `endReload`): the batch's linkage
    and the round trip's path values bind to it. `GlobalState.reloadDifferences` runs HR4 over a `ReloadScope`
    (moved to `internal.vm` and made public), which now strips the replaced modules' records from a definition's
    chain: `DefinitionRecord` keeps the record a replacement took over (`previous`, `first()`), so a function a
    replaced module replaced shows its definer's record, and the replacement permission continues to that module.
    `GlobalEntry` records what retired it (`retiredBy`), so a `GlobalVariable` handle says `was retired by a
    reload`. The cases are in a new `GlobalReloadTest` and `internal.runtime.ReloadUnloadingTest`, not
    `HotReloadTest`: its save check compiles the current code with one `compileAll`, which cannot compile a module
    that replaces a function another module of the list publishes, nor a replaced module that imports an addition
    (the addition comes after it); `GlobalReloadTest` compiles module by module in a scratch VM given the host's
    permissions, a module waiting for its imports. The interim refusal and its test are gone.
83. **A publication is kept** when the replaced module's new version publishes the path again with an equal interface
    fingerprint (`ModuleInterface.publication`), the same method type, and for a variable the same layout
    fingerprint and cell names (the cells step 8 keeps). Its record keeps its identity, owner and place, so snippets
    linked against it stay valid (`areCurrent`), and takes the new version's signature in phase 2
    (`ReloadSwitch.refreshPublication`): code compiled after the reload meets the new interface's types there
    (`aKeptPublicationHasTheNewVersionsTypes`). A kept function a module of the batch owns has its call site
    retargeted to the new unit (a script function's script call site, a replaced host function's bridge).
84. **Any other publication is retired**, changed, removed, or moved to another module (a path whose publisher
    changes is a new definition): in phase 2 its entry retires, its call site traps `function unavailable`, the
    VM's value of its path is retired (its description kept for later saves) and forgotten, and the redefinition
    switch point is invalidated once (R2-S7). An installed module outside the batch that uses it, a dependant or a
    module compiled against its fingerprint, refuses the reload (`module 'u' uses 'twice', whose layout changed in
    the reload`, `which the reload removes`, `which the reload moves to module 'n'`). The new definition of a path
    the batch adds or changes gets its entry in phase 1, once its module's unit is defined, and the batch's units
    link to it; phase 3 defines it after the module's initialiser and handlers, as an installation does, together
    with the module's first replacements. Dependant registration therefore moves to phase 3, before the module's
    initialiser; phase 2 only unregisters the replaced versions. The new interfaces still join the definitions at
    commit (phase 4).
85. **Replaced functions, of the host or of a module.** A function a replaced module replaced must be replaced again
    by its new version, or the reload is refused (`module 'dice' replaces 'roll' ('fn(i32) -> i32'), and its new
    version does not replace it`); a new version replacing it with another signature does not compile (E0306), so
    no separate signature check exists. A reload that changes or removes a function another module replaced is
    refused (`module 'mod2' replaces 'spawnWave', which the reload changes`), even when the replacing module is in
    the batch: such a batch would retire the definition under a live replacement.
86. **A published struct variable** is a module variable with no bridge unit (only a host struct variable has one):
    its cells are kept or rebuilt by step 8's variable rule, and its publication follows 83 and 84. Design 11.2's
    row is corrected.
87. **Gap: restore of a cross-module replacement.** The save records which replacement is in force without a format
    change: its module order (saved positions) and the modules' code (each `Publication.replaced`). In a restore, a
    module the save lists replaces what its code replaces without the restoring VM's permission, which the saved VM
    gave (`batchDifferences(modules, savedModules)`; `VmRuntime.restore` takes the save's module names); a module
    new to the save needs it. Phase 1 checks a replacement against the definitions once the modules before it in
    the list are installed, a path an earlier module publishes included. Phase 2 publishes each module's new paths
    as it attaches it, then makes the replacements in installation order (`VmRuntime.replaceRestored`), so that of
    two replacers the later in the saved order is in force, whatever the list's order. Tests:
    `RestoreTest.theReplacementInForceIsRestored` (two replacers in swapped list order; save, restore, call, save
    the same bytes) and `aModuleNewToTheSaveNeedsPermissionToReplace`; `replacedModuleFunction.script` lost its
    `no round trip` line, and `Vm.restore` its sentence on the limit. Design 2.2 and 10.1 updated.
88. **Gap: event rename for declared handlers, deferred.** Binding a declared handler's saved identity under a
    renamed event needs events matched before functions bound, which reverses amendment 16's matcher order: the ask
    order `Migration`'s Javadoc documents (public API), `StateMatcher`'s, design 9.6, and the expected sequence of
    `SchemaEvolutionTest.everyUnresolvedMismatchIsReportedTogetherInTheMatchersOrder` all change together, and the
    handler identities (`on$event$n` ordinals) need rewriting under the new path. Not attempted in this step, so as
    to keep it to one coherent change; nothing of it is started.
89. **`VmInvariants.checkAfterReload`** also checks every definition a module owns: its owner is installed and
    publishes or replaces it, it is live, a non-compound variable's cell is its owner's cell, and the VM's value of
    its path is linked and live.
90. **Unloading** (`ReloadUnloadingTest`): with snippet handles, a `GlobalVariable` handle, `vm.function` handles of
    a kept and a removed function, a replaced host function, path values held by another module, and a retired
    publication, the replaced version's class loader is collected while the VM lives (bounded waits).
91. **Deliberate breaks and attacks**, each break run once on `GlobalReloadTest`, `ReloadUnloadingTest`,
    `SchemaEvolutionTest`, `HotReloadTest`, `RestoreTest` and `GlobalPublishingTest` (the restore breaks also on
    the suite), then undone. The switch point invalidated only at commit:
    `snippetHandlesCalledDuringTheReloadLinkToTheNewDefinitions` (a handle made before the reload, called by a
    host function from a batch module's initialiser in phase 3, traps `function unavailable`). Kept publications
    not retargeted:
    `aReplacedHostFunctionIsKept` and `ReloadUnloadingTest` (the old loader stays reachable through the host
    bridge). Kept records not refreshed: nothing failed; `aKeptPublicationHasTheNewVersionsTypes` added, which then
    fails (a module compiled after the reload against the path's old types does not compile). No check of modules
    outside the batch:
    `aModuleOutsideTheBatchThatUsesARetiredPublicationRefusesTheReload`. The replacement continuity check without
    its signature comparison: nothing failed, and nothing can (E0306, HR4), so the comparison was removed. The VM's
    old path value reused for a changed path: nothing failed; `aSavedValueOfARetiredPathBindsToTheNewDefinition`
    added (a module that took the value through the path before importing the publisher), which then fails with a
    `WrongMethodTypeException`, as does the save of `aModuleOutsideTheBatch…`. No staged entries in linkage:
    `anAdditionPublishes`, `aModuleOutsideTheBatch…`. Restore without attestation: `theReplacementInForceIsRestored`
    and the suite file `replacedModuleFunction.script`; replacements in list order instead of saved order:
    `theReplacementInForceIsRestored`. Attacks: a reload changing a publication's type, removing it, or moving it
    to another module, with importers, path values and dependants outside the batch (refused, every difference
    listed, VM unchanged), and with them in the batch (succeeds; values reset or rebound); snippets made before and
    during the reload, and cached `vm.evaluate` text (recompiled; a removed path is a `CompilationException`);
    `GlobalVariable` handles of kept and retired publications; a replacing module dropping or retyping its
    replacement (refused, E0306); the definer of a replaced function changing or removing it (refused); an
    addition replacing a host function; unloading as in 90.
92. **Times.** Full build 93.5 s (8,311 tests, 3 skipped as before, and 13 example tests), within the 100 s budget.
    In the build `GlobalReloadTest` (14 cases) 0.3 s, `ReloadUnloadingTest` 0.4 s, `SchemaEvolutionTest` (73) 2.0 s,
    `RestoreTest` (16) 1.2 s; the classes run concurrently.

### Step 10

93. **The interfaces join in phase 3** (bug found). A host function an initialiser calls in phase 3 that compiled a
    snippet naming a publication the reload adds threw a `NullPointerException` from `PublishedNames` (the snippet's
    use needs the owner's interface fingerprint, and the new interface joined only at commit); a changed publication
    gave the old fingerprint. Each module's new interface now joins the definitions in phase 3, with its new paths, as
    an installation's does (`ReloadSwitch.replaceInterface`, `addInterface`); phase 4 only recounts. With the
    rollback, nothing needs the interfaces last. Amendment 84's last sentence and design 11.5's phase 4 no longer
    hold; design 11.5 updated.
94. **The journal as built** (`internal.runtime.ReloadJournal`). At the start of phase 2 it records the VM-wide holders:
    the definitions whole (`GlobalState.mark`: the copy-on-write table, as `DefinitionTable.save` shares it, the
    entries map and each entry's record, bridge, retirement and dependants; this covers publications, retirements,
    dependant registrations, interfaces, permissions and bridges), the VM's path values, every registry's array and
    counter, the generator and the writable host variables. Each other `ReloadSwitch` change records an entry first:
    call-site targets (script and host call sites, kept publications' call sites), slot states (identity, target,
    callee, retirement), retired descriptions, cells, subscription handlers, module records and the installation
    counter. The installation counter and the module table are per-call entries rather than VM-wide, as SP3 keeps
    phase 3's code from installing. `markRestoredInstalled`, the recount of phase 2 and the interface changes now go
    through `ReloadSwitch` (`markInstalled`, `recount`, `replaceInterface`, `addInterface`), so every change of phases
    2 and 3 reaches the test hook `RuntimeHooks.RELOAD_SWITCH` after it is made. Converters' caches hold nothing the
    reload changes: the round trip's converters are phase 1's, built for it.
95. **What the rollback does as built.** Entries undone backwards, then the definitions, path values, registries
    (their arrays as recorded, which withdraws the subscriptions made since: only the new code's holders, dropped with
    it, reach those; the subscriptions of before that were cancelled meanwhile left out), generator and host
    variables put back; then what the reload created traps: the new units' slots are retired, and their script and
    host call sites that are not the kept ones trap `function unavailable`. The call sites of the entries the batch
    made are left alone: only snippet links reach them, and the switch point guards those. An entry the reload
    defined is retired by `a reload`, so its `GlobalVariable` handles refuse use and a snippet naming its path fails
    to compile; the redefinition switch point is always invalidated (a new one, a `SwitchPoint` cannot be
    revalidated); "release the new cells" is the recount from the old roots. A subscription's handler is put back
    unless it was cancelled meanwhile through a handle (documented exception).
96. **Errors and a failed rollback.** Checkstyle forbids catching `Throwable`, so phases 2 and 3 run in a `try` whose
    `finally` rolls back unless they completed: any throwable, an `Error` included, rolls back and propagates. A
    host function's exception reaches the reload as the trap `java exception`, a `StackOverflowError` as the trap
    `call depth exceeded` (M5), an `OutOfMemoryError` unchanged. If the rollback itself throws, the VM is marked
    unusable with the message `this VM's reload failed; create a new VM` and the rollback's throwable propagates
    instead of the first. That message therefore stays after step 10 (step 13's list of interim names should not
    remove it). The interim rule's test is replaced by `HotReloadTest.aFailedReloadLeavesTheVmAsItWas`, and
    `SchemaEvolutionTest`'s reset-variable trap test by `aResetVariableWhoseInitialiserTrapsRollsTheReloadBack`.
97. **Documented exceptions as built**, one test each in `ReloadRollbackTest`: what the new initialisers printed, the
    host functions they called and what they gave Java stay (`whatTheNewInitialisersDidOutsideTheVmStays`; host
    variables they wrote are VM state and are put back); a subscription of before cancelled through its handle in
    phase 3 stays cancelled; and, added to design 11.5's list, the elements they wrote into a host array stay, since a
    host array is the host's storage (`elementsWrittenIntoAHostArrayStay`).
98. **Tests as built.** `LinkageSnapshot` (test code, `internal.runtime`) captures by name every holder of design
    11.5's table, compared by identity or value: definitions (record identity, permission, each entry's record,
    retirement, bridge, dependants, cells, call site and target), interfaces, the installation counter, each module's
    record, script and host call sites and targets and cells and values, every slot the roots reach (identity,
    retirement, target, callee, and the description kept of a retired one), path values, registries (array identity,
    counter, each handler), the switch point's validity, the generator and host variables. One kind of holder may be
    new after a failed reload: a script call site, or a function value's slot, that phase 1 memoised in an installed
    module outside the batch when a batch unit linked it (a module of the batch importing `user` links
    `user.listen`); it calls that module's own code, and `VmInvariants.checkAfterReload` checks it.
    `ReloadRollbackTest` runs one scenario (a replaced module with a kept and a retired publication, a new published
    variable, a struct whose layout changes, a subscription and a declared handler, a removed function, lambdas held
    by Java; a module outside the batch linking it; an addition that replaces a host function, publishes, subscribes
    directly and through the outside module, raises, draws, writes host variables, a Java-typed one the round trip
    leaves alone included) and fails it at each of the 49 changes of its switch, by an initialiser trap in the
    replaced module and in the addition, by a host function's exception, `OutOfMemoryError` and `StackOverflowError`,
    by an `OutOfMemoryError` in the second handler registration, by an `Error` in the switch, and by a converter that
    throws (phase 1); after each: the linkage snapshot, the save bytes, the counts and `checkAfterReload` with the
    slots of before are as before, every handle (exported call from the outside module, `vm.function` handles of a
    kept and a removed function, snippet handles, one taking a path value, cached `vm.evaluate` text,
    `GlobalVariable` handles, Java-held functions, frozen copies among them) gives what it gave on a VM never
    reloaded, and the same reload then gives the save of a VM on which it never failed. Leak attacks: what a host
    function took in phase 3 (a snippet handle of a changed publication, which then runs the old code; a snippet of
    the new path, which then fails to compile; a `GlobalVariable` of the new path, refused; a `vm.function` handle of
    a kept function, the old code; one of a function only the new version has, trapping) and what the new code gave
    Java (a lambda, and a frozen copy capturing a list of new-layout structs, trapping) or subscribed through a module
    outside the batch (withdrawn). A rollback that fails leaves the VM unusable for every kind of handle. Each SP3
    method called from a host function in phase 3 throws, in both initialisers, and the reload succeeds.

99. **Deliberate breaks**, each run once on `ReloadRollbackTest`, `HotReloadTest`, `SchemaEvolutionTest`,
    `GlobalReloadTest`, `ReloadUnloadingTest` and `IdentityModeTest`, then undone. Entries not recorded: call-site
    targets (the exhaustive test, every phase-3 failure, `aFailedReloadLeavesTheVmAsItWas`,
    `aResetVariableWhoseInitialiserTrapsRollsTheReloadBack`); slot states, the plan's break 4 (the exhaustive test,
    the phase-3 failures, the leak test, the cancelled-subscription test); retired descriptions (nothing failed;
    `LinkageSnapshot` now compares the description kept of each retired slot, and the exhaustive test and the
    phase-3 failures then fail); cells (the exhaustive test, the phase-3 failures, the leak test); subscription
    handlers (the same, and the cancelled-subscription test); module records (the exhaustive test, the phase-3
    failures, `elementsWrittenIntoAHostArrayStay`, both replaced interim tests); the installation counter (the
    exhaustive test, the phase-3 failures). A handler put back although a handle cancelled it meanwhile: the
    cancelled-subscription test. VM-wide holders not put back: the definitions (the exhaustive test, the phase-3
    failures, the leak test); path values, the plan's break 3 (the exhaustive test, the phase-3 failures); the
    registries (the same, the cancelled-subscription test and the leak test); the registry counter, the plan's break
    1 (the exhaustive test and the failed registration, through the snapshot's counter, not the pre-existing
    subscription case the plan expected); the generator (the exhaustive test, the failed registration); the host
    variables (nothing failed: phase 2 writes every saved host variable, which records it; a Java-typed writable host
    variable, which the round trip leaves alone and the addition assigns, was added to the scenario, and the
    exhaustive test and the failed registration then fail). Not making the new slots and call sites trap, together or
    each: the leak test. The second switch-point invalidation, the plan's break 2: the leak test (the snippet case).
    Two breaks found code no test can observe, which was removed: cancelling the withdrawn subscriptions (only the
    new code's holders, dropped with it, reach them) and making the call sites of the entries the batch made trap
    (only snippet links reach them, behind the switch point). One is a gap: skipping the final recount fails
    nothing, since the round trip makes every counted object of the new state new, so phase 3 cannot change the
    counts of what the old roots reach; the recount stays as the design's "release the new cells".
100. **Times.** Full build 108.5 s and 121 s (8,323 tests, 3 skipped as before, and 13 example tests), on a machine
    then shared with other builds (load average 3 to 12): the same build of step 9's commit, run in between from an
    exported copy, took 137 s and failed `HostileSaveTest`'s linear-time check under that load, so the budget could
    not be confirmed in this step; the classes of this step add about 2 s of one thread to a parallel run.
    `ReloadRollbackTest` (12 cases, 49 fault points of the switch and 8 other failures) takes 1.5 to 1.6 s alone,
    of which 0.45 s is the exhaustive test and about 0.8 s the class's setup (compiling the scenario and the control
    reload); 2.1 to 2.7 s in the loaded full builds. `SchemaEvolutionTest` (73 cases, 2.2 to 3.5 s) is the M7 class
    that could be made cheaper without losing a case: after each restore or reload, `checkRestoresAgain` compiles the
    same sources again (`compileAll`) for a second VM; compiling them once per case and reusing the modules where
    the host definitions are the same would save one compilation per case (not measured).

### Step 11

101. **Restores of changed code get directives too** (design 16.6 updated). The step names reload directives only,
     but seven kinds of `Mismatch` (`ModuleMissing`, `HostVariableMissing`, `HostVariableTypeChanged`,
     `EventMissing`, `CodecMissing`, `EnumConstantMissing`, `HostArrayMismatch`) never occur on a reload, which keeps
     the modules it does not name, the host's variables and the engine; the others also occur on a restore. So the
     suite gets a second route: `// restore: name` sections, consecutive ones forming a batch, which the host runs by
     saving the running VM, making a new VM of the restore engine, binding it again (a setup directive before the
     batch that defines a path replaces that path's earlier binding: a changed host variable) and restoring into it
     with the batch's texts; `// restore: name removed` leaves a module out; `// expect restore error: message` as
     `// expect reload error:`, the file going on in the VM it saved. `// setup: restore engine EDIT`, before all
     sections, changes the restore engine: a class's options, an event removed or redeclared, a codec removed, a host
     array removed, unsaved, or redeclared with other elements. A batch directive needs its colon (`// reload:`,
     `// restore:`), so prose that starts with those words stays a comment; one existing comment was reworded. A batch
     that expects an error but never runs fails the test.
102. **The migration answers cover every resolution** (design 16.6 updated). `// setup: migration` grew from ten
     answers to thirty, one per mismatch kind and resolution it accepts, with `convert … by CONVERTER` (`double`,
     `float`, `int`, `text`, `failing`) and `replace … with VALUE` (`null`, a setup literal, a fixture enum
     constant); unknown converters and values fail when the file is read. A function's or a value path's target may
     hold spaces (`m.<module initialiser>.<lambda>`, `m.on named.<lambda>`). `MigrationAnswerParser` and
     `AnswerValues` hold the vocabulary apart from `SetupDirectiveParser`.
103. **`ScriptSuiteCoverageTest` requires a script per mismatch kind per route and per resolution kind.** It derives
     each kind's description pattern from the record by reflection (a sentinel per `String` component, both values of
     a `boolean`), requires every `// expect: migration:` line in a batch to match exactly one kind, and requires each
     permitted subclass of `Mismatch` on the restore route and, unless it is one of 101's seven, on the reload route;
     and every `Answer.Kind` among the suite's migration answers, `fail` through an expected unresolved failure. A
     kind added later fails the build until a script shows it. Deliberate breaks: the two `// expect: migration: no
     codec …` lines of `saves/evolution/codecMissing.script` removed (`CodecMissing on restore` reported missing);
     both `accept` answers turned into `unavailable` (`ACCEPT` reported missing).
104. **Scripts as built** (41): `reload/` (added module, importer outside the batch, rollback of a trapping new
     variable's initialiser, handlers keeping their place, a retired lambda held by Java, a cycle with a replaced
     module (E0304), save and restore after a reload, a replaced function running the new code, and the known limit
     below), `reload/evolution/` (11: the ten kinds a reload meets, the ambiguous lambda apart), `saves/evolution/`
     (21: all seventeen kinds, every `HostArrayMismatch` and `ValueRejected` reason a script can reach, the event
     rename limit). Known limits pinned, not fixed: a declared handler's lambdas are asked `FunctionMissing` when its
     event is renamed (88); and one batch cannot hold both a function's publisher and its replacer, as one `loadAll`
     cannot (E0306 on both, the permission naming only the replacer), so no reload changes a replaced function's
     signature (`reload/definerAndReplacerKeepTheSignature.script`). A replaced module runs only its new variables'
     initialisers (design phase 3), so the rollback script traps in a new variable. No bug in main code was found.
105. **Deliberate breaks of the directives**, each run once on the suite and the runner's tests: reload sections
     skipped by the host (20 reload scripts and 3 `StandardTestHostTest` cases fail); expected reload errors not
     attached to their batch (12 scripts, `OutcomeComparisonTest`, `StandardTestHostTest`, 2 `TestScriptParserTest`
     cases); `removed` ignored (`moduleMissing.script`, `StandardTestHostTest`, 2 parser cases); `// restore:` read as
     `// reload:` (21 scripts and 6 runner cases); a reload batch's setup performed after it, so its answers apply to
     the next batch (11 scripts, `StandardTestHostTest`); restore engine edits ignored (7 scripts, 3 runner cases).
106. **Work counters replace the wall-clock bounds of this milestone's tests.** `RuntimeHooks.SAVE_WORK` is reached
     for each sequence `SequenceReader` begins, each frame `SequenceWalker` walks and each key `MapIndexer` hashes (one
     static `null` test in production); the test `WorkMeter` counts them on its thread, bounds them by 2 units per
     byte plus 1,024 (the suite's worst is 0.5 per byte), and throws past the bound, so an exponential walk stops at
     once. It replaces the 2-second bounds of `HostileSaveTest.assertRejected`, `assertAccepted` and the million
     nested sums, of `HostileRestoreTest.restored`, and the 20-second bound of
     `SaveDeterminismTest.deeplyNestedSumTypesSaveInLinearWorkAndSize`, which also asserts equal increments of work;
     a class or method `@Timeout(60)` only guards against a hang. Breaks, each failing the new assertion: the reader
     entering empty variants and empty sequences (exponential) fails the million nested sums, `assertAccepted` and
     `assertRejected` (shown on a thousand-element list rejected for trailing bytes, an error found after the whole
     read); `MapIndexer` hashing every kept key again for each entry (quadratic) fails `HostileRestoreTest`; the
     writer pushing unselected variants (exponential) fails `SaveDeterminismTest`. The older milestones' `nanoTime`
     uses, deadline waits for unloading, are left as they are: `GlobalStructVariableTest` (line 433) and
     `SnippetUnloadingTest` (line 83).
107. **Build time.** `SchemaEvolutionTest`'s restore route compiles its current code once per case and restores both
     VMs with it (the reload route still compiles once for the second VM, since the reloaded VM has the modules
     installed). `HotReloadTest`, `GlobalReloadTest` and `RestoreTest` compile different code for the save and the
     restore, or modules a reload changed, and `ReloadRollbackTest` compiles once in its static initialiser; its
     scenarios' cost is their snippets, compiled per VM. Times in 108.
108. **Times.** Full build 156 s and 172 s (8,378 tests, 3 skipped as before, and 13 example tests; 1,831 suite
     files), on a machine shared with other builds (load average 5 to 7); step 10's commit, built from an exported
     copy between them, took 246 s at a load of 10 to 14, so the 100 s budget could not be confirmed. Measure: the sum
     of the surefire classes' `time`, which the load dominates (284.5 s, 356.7 s here, 390.1 s for step 10's commit),
     so the classes this step changes (the suite and its runner's tests, `SchemaEvolutionTest`, `HostileSaveTest`,
     `HostileRestoreTest`, `SaveDeterminismTest`) were also timed alone, alternately on both trees: 27.5 s and 25.4 s
     for step 10's commit, 24.0 s and 23.3 s here; `SchemaEvolutionTest` 3.7 s and 3.2 s against 2.7 s and 2.8 s.

### Step 12

109. **Benchmarks as built** (design 17 updated). The realistic state is `RealisticState` (ten modules of twenty
     variables; three importers of `rules`; collections filled by exported functions, so that the same modules
     installed hold an empty state) and its Java baseline `JavaState`. `SaveBenchmark` measures `save`, `restore`
     and `restoreInstall` (`parse` and `restore` of the realistic save and of the empty one into a new VM made in
     `@Setup(Level.Invocation)`, modules compiled once against a new VM's definitions, since `compileAll` refuses a
     VM where they are installed) and the baselines `javaWrite` and `javaRead`; `restoreState` is the difference of
     `restore` and `restoreInstall`, as refinement 8 says. `bytesPerElement` is no JMH score, which cannot carry a
     size, and the benchmarks module has no tests: `SaveSizes` logs it with `System.Logger`, beside the sizes of the
     saves and the numbers of objects and Java objects, read from the counts that begin the `OBJECTS` and `JAVA`
     sections. `ReloadBenchmark` adds to `reload` and `endToEnd` `reloadEmpty` (the state-independent part) and
     `setupOnly` (the allocation of the shared setup, which `-prof gc` counts with the invocation). `InstallBenchmark`
     uses only milestone 6's API, so that it ran on `main`'s jars too (exported with `git archive`, built with
     `-Pfast`, nothing installed), with the other classes whose paths milestone 7 touches. No smoke tests were
     added, as the module has none.
110. **The writer, made faster from a profile** (a performance change, no bug: the bytes are unchanged, which
     `GoldenSaveTest` and `SaveDeterminismTest` pin). JFR put 24% of `save` in hashing function descriptions (a
     `List<SavedFunction>` looked up four times per function value) and 11% in copying byte arrays. `SaveSchema`
     caches each slot's function index (every slot but a global path's, whose chain depends on its holder's type)
     and each type object's index, both by identity in front of the maps by value; `SaveWriter` encodes the sections
     first and copies them once into a file of their total size (`SaveOutput.Section`, `sizeOfSections`, `reserve`),
     and computes the checksum from the buffer (`updateChecksum`) instead of a copy. `save` went from 660.7 ± 38.8 to
     420.0 ± 16.9 µs and from 2,403,717 to 1,703,035 B per save (ratio to the Java writer 3.66, then 2.15; 2.37 in
     the final `-f 5` run).
111. **Thresholds missed, reported and not fixed** (`benchmarks.md`): `save` 2.37 against ≤ 2.0; `restoreState` 8.73
     against ≤ 3.0; save allocation 1,705,480 B against 326,086 B. Their causes, from profiles, are the design's
     passes (two walks per save; three decodes per restore: `parse`, the matcher's skeleton and its build) and the
     per-object walk state; changing them changes design 5 and 6.3, left to the implementation review. Of the earlier
     paths, the host entry (+0.19 ns, +5.4%) and a cached snippet handle (+0.65 ns, +13.9%) are slower than on
     `main`, the checks of refinement 7 and R2-m1 on their paths; a cold snippet in a warm VM was 15 to 24 µs
     slower in two pairs of runs and 3 µs in a third, not attributed. All other reruns are unchanged within the
     noise.
112. **The example as built** (design 16.7). `be.imgn.script.examples.saves`: a party (`party.script`: a
     `List<Hero>`, a `Map<string, i32>` inventory, a `List<Monster>` of slain monsters) and quests (`quests.script`:
     hunts as subscriptions whose handlers capture, a declared handler). The design's "random loot through a host dice
     function" is the host function `dice.roll` drawing from `vm.random()`; `Monster` is a declared class with a
     codec by id that versions its bytes. The host plays six turns uninterrupted; three, saves, restores into a new
     VM and plays three more, printing that both games save to the same bytes; restores the sixth turn's save with
     `party-patched.script` (`Hero` gains `xp: i32 = 0`, `inventory` renamed `backpack` by a `Migration` answering the
     `VariableMissing`); then reloads the quests with a declared handler that pays a bounty, and the next kill runs
     it and completes a hunt subscribed before. `SavesExampleTest` (4 tests) checks the transcript, a save after
     every turn restored and continued against the uninterrupted game (printed output and save bytes equal), the
     patched module (refused by `Migration.DEFAULT`, the inventory under its new name) and the reload (state equal
     before and after, the new handler run, the old hunt completed). The patch renames no event and the reload
     batch holds one module, so neither gap of amendments 60 and 88 is met. The field `xp` needs no `Migration`: an
     added field takes its default (design 9.1, X4), so the only mismatch the patch raises is the renamed variable.
113. **Times, and a design line corrected** (design 17 updated). Full build 92.0 s (8,378 tests, 3 skipped as before,
     and 17 example tests; 1,831 suite files), load average 1.56 when it started, nothing else running: within the
     100 s ceiling. Design 17 expected the earlier benchmarks unchanged because "M7 changes no generated code or hot
     runtime path"; the host entry is such a path, and the checks of refinement 7 and R2-m1 on it are measurable
     (amendment 111). The design's line now says so.

### Step 13

114. **The failed-rollback message stays.** Step 13's list of interim names included `this VM's reload failed;
     create a new VM`; since step 10 it is the message of a reload whose rollback failed (amendment 96), so it stays,
     and the step's text says so. No interim test name, refusal or rule is left in main or test code; four test
     comments that cited plan steps (`HotReloadTest`, `VmInvariants`, `ScriptSuiteCoverageTest`, `ParseOracle`) cite
     the design instead.
115. **Articles in rejection reasons** (a wording bug of step 4). `ValueRejected` reasons put `a` before every name:
     `the converter returned a value that is not a f32`. `TypeMatcher.withArticle` now chooses `an` before a vowel
     and before `f` and a digit (`an i32`, `an f32`, `an Item`), `a` otherwise (`a u8`, `a string`, `a bool`), and
     the three reasons that name a type or class use it: a converter's wrong result (`BuildingSink.convert`), a Java
     value of another class (`checkedJava`) and a codec's result of another class (`JavaValues`). Test first:
     `StateMatcherTest.theRejectionOfAConverterNamesTheCurrentTypeWithItsArticle` (`an i32`, `a string`, `a bool`)
     failed with `not a i32`; `TypeNameArticleTest` pins the rule. The four places that pinned `not a f32` (two
     `valueRejected.script` files, `StateMatcherTest`, `SchemaEvolutionTest`) changed on purpose to `not an f32`.
     The reasons of class names keep their text where it was right (`a be.imgn…Counter is not a be.imgn…Lever`).
116. **The write of the writable host variables in a reload's phase 2 is removed** (design 11.4 updated). A
     deliberate break (the write skipped) failed only `ReloadRollbackTest.aFailureAfterAnyChangeOfTheSwitch…`, by
     its count of the switch's changes (49, then 48), which pins the scenario's coverage, not a behaviour: every
     other test of the reload classes and the suite passed. Nothing can observe it: a host variable of a
     script-value type holds scalars and strings, no counted object, so the round trip's values equal its current
     ones (amendment 80); a Java-typed one is a binding, which the round trip leaves alone. The journal still records
     the writable host variables at the start of phase 2, for phase 3's writes, which the exhaustive test and the
     failed registration test check (amendment 99). The switch makes 48 changes in that scenario now. One
     difference a host could see: a host variable holding a NaN of a non-canonical payload kept it across a reload
     only now; scripts cannot tell NaNs apart (design 5.14).
117. **The rollback's recount stays, and no test can observe it.** Removing it (`ReloadJournal.rollBack`) fails
     nothing, as amendment 99 found. A test was written to observe it: a lambda Java took before the reload, of a
     slot the reload keeps, called in phase 3 from a host function, storing the list it captured into a module
     variable, then a fault injected at the switch's last change, which leaves no count dirty. It passed without
     the recount too, and the reason is general: the round trip rebuilds every mortal object the roots reach, the
     switch's recount reaches only the new graph and immortal objects, and phase 3's code reaches no mortal object
     of the old state, since what Java holds is a frozen copy whose counted captures are frozen too (immortal), and
     `vm.function` handles, snippets and `GlobalVariable` handles reach the new cells. So the old state's counts
     are exact when the journal is undone. The test was not kept; the recount is the design's "release the new
     cells" (11.5), which a comment in `rollBack` explains, and it keeps the counts exact whatever a later change
     lets phase 3's code reach.
118. **Javadoc of known limits** (the public API). `Vm.save`: capacities and removed map entries are not state, and
     equal bytes are a property of the writer; `SavedVm`: `parse` accepts what the writer would not write;
     `Vm.installReload`: a function value Java holds follows its function by exact identity only (amendment 66),
     the rollback withdraws (does not cancel) the subscriptions the new code made and does not take back what it
     gave Java, and one batch cannot hold a function's publisher and its replacer (amendment 104); the class
     comment of `Vm` names reload and its rollback; `Migration`: it serves reloads too, and an event rename is not
     followed by declared handlers (amendments 47, 88). The compact constructors and `description()` methods of the
     seventeen `Mismatch` records and `Resolution.toString()` gained Javadoc with `@since`, as the earlier public
     records have. The comments that spoke of M7 in the future tense (`LayoutDescription`, `FunctionIdentity`,
     `ColumnShape`, `VmCounts`, `ModuleLinks`) describe the code as it is.
119. **Design 5.13 as built.** The chapter is rewritten from this design and its amendments, as seventeen subsections
     (5.13.1 code handling to 5.13.17 later milestones), keeping the rule ids (C, SP, FMT, D, W, V, B, K, X, HR) the
     code's comments cite, with the exact encodings of every section, the identity entries of a reload's round trip
     (refinement 9), the 17 `Mismatch` records with what each accepts and its description, the reports'
     messages, the journal and the rollback's documented exceptions. Three subsections have no section of this
     design: 5.13.14 lists the known limits, 5.13.15 the benchmarks' three missed thresholds and the regressions of
     the paths that existed before as open decisions for the owner, as 5.12 and 4.2 list earlier misses, and 5.13.16
     keeps design 24's two questions marked, with the decision taken. The index lists the subsections.
120. **Language chapters beyond design 22's list.** Chapter 10 gains a section 10.12, Java values in saves (codecs,
     enums, identity, host variables as values or bindings), rather than growing 10.10, which is about host arrays
     and gains only the opt-in; 9.9's line on saving moves into 9.8 as a Saves bullet beside the capacity note,
     since 9.9 lists what comes later; 14.5's generator and 15's text on the module a `function unavailable` trap
     names say what M7 changed. Every example the changed chapters gained (02's two versions of a module, 6.11's
     substituted lambda, 11.3's refused reload) ran as a scratch suite file, deleted after; 11.3's message is
     `combat.Damage` only when the importer uses the type itself (an importer that calls a function returning it is
     named for the function).
121. **The public Javadoc of `function unavailable`.** `TrapKind.FUNCTION_UNAVAILABLE` and `ScriptTrap` named only a
     failed installation as the cause and its module; they now list the values a migration made unavailable or a
     save held so, and the values, handles and paths a reload retired, and name the module of the function.
122. **Design chapters beyond design 22's list** spoke of M7 in the future tense: 01 (the saves example), 03-05 (the
     `$init$` methods), 04 (the recount), 05-05 (call sites a reload retargets). 05-01 also qualifies "an installed
     module's interface never changes" (a reload that changes what an importer uses must reload the importer with
     it), and 05-09 says the save format writes host variables by path, not in definition order.
123. **`docs/DIAGNOSTICS.md`'s E0306** gains the reload case the suite pins (`definerAndReplacerKeepTheSignature`):
     a new version that changes the signature of a function one module published and another replaced is E0306,
     since one batch cannot hold both. E0304 already had its reload case. Every code the compiler can emit is on
     the page; the four codes the page has beyond them (E0006, E0224, E0246, E0249) are retired codes it documents
     as such.
124. **The suite README's round trip.** "Opted out today" listed a file whose module replaces a published function;
     since amendment 87 only the two `Lair` files opt out, and the README says so. The paragraph no longer cites the
     plan.
125. **The brief's table names its tests.** The traceability table of the brief's "Serialization" section gained a
     Test column, so that every sentence maps to the tests that check it, as the tables of design sections and rule
     ids do; every class the three tables name exists.

### Implementation review round 1

126. **Texts are built for mismatches only, and bounded.** A path is computed when a mismatch is built, never ahead
     (`FunctionBinding` kept the holder, `ValueWalk.path`), in one bounded text: one through more than 16 objects
     names its root, `…`, then how the 16 objects nearest its value hold it (`ValueWalk.PATH_LEVELS`), and any path,
     function display or composed type text is cut at 200 characters (`BoundedText.MESSAGE_LENGTH`), a type name at
     80 as before but copying only what fits (`SavedTypeNames`). A variant's path step keeps the variant and field
     names apart (`PathStep`), joined only in a path. A `Mismatch` record keeps its components whole (the strings
     are the save's, shared), and `description()` shows each cut at 200 characters (`MismatchTexts`). A failure keeps
     the first 1,000 unresolved mismatches for `unresolved()` (`MigrationLog.KEPT_UNRESOLVED`), counts them all in
     its message, which lists ten as before. Before, a path was rebuilt level by level for every function value
     (quadratic in object depth, for legitimate state, on every restore and every reload), a variant step was
     concatenated per object, a type name copied whole per mismatch, and a lambda's display spanned its whole chain.
127. **A lambda nests in at most 256 lambdas (V4).** The reader carries each function's depth of enclosing lambdas,
     one more than its enclosing function's, and refuses a chain deeper than `Limits.MAX_SOURCE_NESTING`, which the
     parser's nesting limit (`E0105`) now reads: each lambda takes a nesting level, so no script writes a deeper
     chain, and a save one made is never refused (`LinearWorkTest.aChainOfLambdasAScriptWritesRestores` compiles a
     chain, saves and restores it, and checks that a chain of 256 lambdas is `E0105`). Binding walks each chain once
     (`FunctionBinding.bind` stops at the first link met), and a function's identity is built once per entry
     (`SavedFunctions`).
128. **Work linear in the save, counted.** The reader gives equal strings one object (`SaveInput`'s canonical map),
     so the duplicate checks of every table compare names by identity (`IndexSort.firstRepeatedName`, pairwise up to
     eight names, else an identity map), and the type table sorts its structural types only, by component indices,
     its named types and Java classes checked by identity. Lookups by name are memoised per saved entry or name
     object: the current name of each saved type and its saved name (`TypeMatcher`, `HolderMatching`), whether a type
     mentions a missing or gone type, a method's renamed module and name (`NamedFunctions`), each codec and enum class
     the engine has (`JavaValues`, keyed by index), the saved names a rename is checked against (lazy sets in
     `HolderMatching`, `StateMatcher`, `ConversionPlans`, `NamedFunctions`), and the unavailable value of each
     function and type. A restore lists the subscriptions of each registry at once (`EventRegistry.attachAll`, a
     merge), where each attach copied the registry. `RuntimeHooks.SAVE_WORK` now carries units
     (`RuntimeHooks.reach(String, long)`, `SaveWork.charge`): a loop the save controls charges its steps, a text its
     characters, a sort its entries (not its `log n` factor). `WorkMeter` grants 8 units a byte (each character is
     read by three decodes in a restore), and `LinearWorkTest` checks that the counted work and the allocation of
     each shape of the review grow at most 4.5 times when the save grows four times. `InvalidSaveException` and the
     work of `parse` are otherwise unchanged; the save format and what the writer writes are unchanged.
129. **A `null` replacement of a Java value is checked (X3).** `JavaValues` records which entries a host replaced,
     and the building sink refuses such an entry's `null` at a position whose type is not nullable, as it refuses a
     value of another class: a `ValueRejected` whose own replacement must fit (`Fillers.hostScalar`). Converter
     results, a new field's replacement and a rejected value's replacement were checked already; a codec's `null` is
     a `ValueRejected` already (K2). Test first: `SchemaEvolutionTest`'s
     `aNullReplacementOfAJavaValueIsRefusedWhereTheTypeIsNotNullable`, for a missing codec, a codec that throws and
     a missing enum constant, restored before with `null` in a non-null `Item`.
130. **A renamed module's types are renamed with it** (a bug of step 6). `TypeMatcher` copied the module renames when
     it was made, before the modules were matched, so a module renamed by the migration kept its types under the old
     name: each was a `TypeMissing`. It reads the matcher's map now. Test first:
     `SchemaEvolutionTest.aRenamedModulesTypesAreItsTypesUnderTheNewName` failed with `type 'old.P' is not in the
     current code`.
131. **A failed first phase leaves the links of the modules outside the batch as they were.** The round trip binds
     their values through their installed links (refinement 9), which could have created slots a failed match does
     not take back; it does not: the linkage of an installed module made every slot of its functions and lambdas,
     so the round trip finds them. `ReloadRollbackTest.aFailedMatchLeavesTheLinksOfAModuleOutsideTheBatchAsTheyWere`
     checks the linkage, the slots and the save after such a failure.

### Implementation review round 2

132. **A saved type's current form is built once, and bounded** (B1). `TypeMatcher.currentOf` built the current type of
     a saved type recursively, without memo, so that a type whose levels refer to the level below twice (`Result<T, T>`)
     unfolded into a tree of `2^k` nodes: a 200-byte save took exponential time and memory, and an `OutOfMemoryError`
     escaped `restore`. Each saved type's current form is now memoised; its size is counted first, in a work list over
     the saved type table, each shared component once per use, with sums capped; a form larger than
     `TypeMatcher.DESCRIBED_NODES` (1,024) and the current code's widest type (`CurrentCode.widestType()`) is not built,
     so the type matches nothing (a function of such a type is `FunctionMissing`, `has another type`). The other walks
     that unfolded a type DAG are bounded too: the comparison of a saved type with a current one (`TypeMatcher.isSame`,
     which `FunctionBinding.sameType` now always uses) walks pairs against the current type, bounded by its size and
     charged; `FunctionBinding` memoises each function's chain of enclosing functions, which each unavailable value
     rebuilt; and the writer's `SaveSchema.indexOfChain` keyed its table by suffix lists of the chain, hashed
     recursively, quadratic or worse in the depth of a value's lambda chain: it keys each link by its enclosing entry
     and its function, one lookup per link, charged. Test first:
     `LinearWorkTest.typesThatShareTheirComponentsCostLinearWork`, whose saves share their components through a
     `Result`, an `Option` of a `Result`, a struct of two fields of one type, a map's key and value, and a function
     type's parameter and result, named by a value, by a function's type and by a capture, failed with `the bytes
     allocated at 4 times the size, 508456 at the size: expecting 13541536688 to be less than or equal to 2353588`; its
     saves join `theTestedSavesAreValid`.
133. **A map key's text costs what it shows** (B2). `ValueWalk.keyText` looked for an entry's key scalars column by
     column, so each mismatch under a map whose key type has many columns cost all of them: quadratic in the save.
     `KeyIndex`, built once per map on its first key text (`SaveSkeleton.keyIndex()`), records per entry the columns
     that hold it and its position in each, in work linear in the key cells, charged; a key text then reads only the
     scalars it shows, up to its cap. Test first: `LinearWorkTest.manyMismatchesUnderAMapOfWideKeysCostLinearWork`
     failed with `the work at 4 times the size, 154060 at the size: expecting 2191804 to be less than or equal to
     693334`.
134. **A rejected converted value writes nothing** (B3). When a converter's result was rejected and the rejection stayed
     unresolved, `BuildingSink.convert` wrote `null` into the column, which an `i32`, `f32` or `bool` column of a
     collection cannot take: a `ClassCastException` escaped `restore` and `reload`. `rejected` now returns the
     replacement boxed in an array of one element, or `null` for an unresolved mismatch, and `convert` then writes
     nothing: the restore or the reload fails with the `StateMismatchException` naming the value. Test first:
     `SchemaEvolutionTest.aRejectedConvertedValueInsideACollectionFailsNamingIt`, on both routes, for a list, an array,
     a map's key and value, a struct inside an element and an `Option`'s payload, each with an `i32`, `f32` and `bool`
     field and a converter that throws or returns a value of another class, failed with `Expecting actual throwable to
     be an instance of StateMismatchException but was ClassCastException: class [I cannot be cast to class
     [Ljava.lang.Object;`.
135. **A read before an initialiser fails the restore or the reload** (B4). Phase 3 runs the initialisers of the
     variables new to the state with the restored state live, so a function value or a subscription it holds could read
     a new variable before its initialiser ran, which E0239 cannot see: the variable held `null` whatever its type, and
     a non-null variable kept it after the restore or the reload, or an internal `NullPointerException` escaped. No zero
     value is made up. `UninitialisedReads` runs each initialiser of phase 3 and turns a `NullPointerException` raised
     in script code or in the runtime's support code, as it is or as the cause of a `java exception` trap, into an
     `IllegalStateException`: `the initialiser of 'm.n2' raised a NullPointerException: an initialiser read a variable
     before its initialiser ran; not initialised yet: 'm.n2', 'm.fresh', 'm.word'`, the list cut at the text cap. Once
     every initialiser ran, and only if one ran, `UninitialisedReads.check` walks the whole state with the writer's
     first pass (`SaveWriter.firstNull`, an identity table so that no codec runs, Java-typed host variables included),
     linear and charged, and throws `'m.kept' holds null, which its type does not allow: an initialiser read a variable
     before its initialiser ran` (the path cut at the cap). The writer's null failure is an `UnexpectedNullException`,
     an `IllegalStateException` whose message is unchanged. A restore then fails as after any failure of phase 3, the VM
     unusable; a reload rolls back: the check runs inside the journal's scope, before the recount, and the journal
     restores what phase 3 wrote into any module's cells, since phase 2 journals the cells of every module (the round
     trip writes them all), while storages phase 3 changed in place are the round trip's, which the rollback drops. Not
     closed: a `null` a script passes to a host function whose Java code then fails stays that function's `ScriptTrap`;
     a `null` inside a value handed to Java in phase 3 is outside the state the walk sees; and a value code computed
     from a `null` without dereferencing it is not a `null`. Test first: `UninitialisedReadTest`, on both routes: a null
     copied into the state, dereferenced through a function value and through a raise, a sum-typed variable and a
     Java-typed one; a reload's failure leaves the save's bytes and the state equal, another module's variable, list and
     object changes in phase 3 included. Before the fix: `Expecting code to raise a throwable`, `but was:
     java.lang.NullPointerException: Cannot invoke ...ColumnStorage.length() because <local0> is null`, and `but was:
     be.imgn.script.ScriptTrap: java exception`.
136. **The meter's coverage, audited** (B5). Every loop and recursion of `internal.save`, `internal.save.evolution` and
     of the restore and reload code of `internal.runtime` (every `for`, `while`, `forEach`, stream and copy of a
     collection) whose trip count the save or the state controls is now charged (directly, or through the count that
     read the table it walks), bounded by a constant, or bounded by the current code's size or the engine's definitions
     (a factor of the current code where it multiplies a charged count). The loops newly charged or rewritten are named
     in the last column; 542 loops in all, 259 charged, 40 bounded by a constant, 243 by the current code. The writer is
     charged now too, since a reload's round trip saves: the leaves, tags and structs without fields it walks, each new
     string's units, the registries' entries, the objects, the subscriptions and the host arrays' columns, and a map's
     entries, removed ones included. `SaveInput.readLength` no longer charges a length: the elements are charged where
     they are read. Three selections by variant scanned every tag once per variant (`SequenceWalker.pushVariants`,
     `SavedKeys.beginVariant`, `SequenceFrames.beginVariant`, tags times variants): each frame now buckets its entries
     by variant in one stable pass. `RestoreOracle` counts the restore under test and its check's restore again, as
     before, but neither the saves its check makes, each bounded apart (amendment 142), nor the run it repeats only to
     measure allocation (`WorkMeter.unmetered`); with the writer charged,
     `HostileRestoreTest.mapsOfCollidingAndOfManyKeysRestoreWithinTheBudget` went past its bound (`the work of the save
     went past 4680 units`) only through those. The budget stays 8 units a byte.

| Package | File | Loops | Charged | Constant | Current code | What changed, or why |
|---------|------|------:|--------:|---------:|-------------:|----------------------|
| `save` | `BoundedText` | 1 | 0 | 1 | 0 |  |
| `save` | `CaptureScalars` | 4 | 0 | 0 | 4 |  |
| `save` | `CellScalars` | 1 | 0 | 0 | 1 |  |
| `save` | `CodecTable` | 3 | 0 | 0 | 3 |  |
| `save` | `DecodeContext` | 1 | 0 | 1 | 0 |  |
| `save` | `DirectorySink` | 1 | 1 | 0 | 0 |  |
| `save` | `FunctionDirectory` | 5 | 0 | 1 | 4 |  |
| `save` | `FunctionEntryReader` | 1 | 1 | 0 | 0 |  |
| `save` | `HostArrayReader` | 5 | 5 | 0 | 0 | new charge: each column's elements |
| `save` | `IndexSort` | 5 | 5 | 0 | 0 | the sort's entries |
| `save` | `JavaTable` | 1 | 1 | 0 | 0 | new charge: entries written |
| `save` | `LeafPath` | 2 | 0 | 2 | 0 | a path's steps, at most the nesting limit |
| `save` | `ObjectContents` | 3 | 1 | 0 | 2 | new charge: a map's entries, removed ones included |
| `save` | `ObjectGraph` | 2 | 2 | 0 | 0 |  |
| `save` | `ObjectReader` | 2 | 2 | 0 | 0 |  |
| `save` | `ObjectTable` | 2 | 2 | 0 | 0 |  |
| `save` | `ReferenceCollector` | 4 | 4 | 0 | 0 |  |
| `save` | `RootReader` | 5 | 5 | 0 | 0 |  |
| `save` | `SaveConfiguration` | 2 | 0 | 0 | 2 |  |
| `save` | `SaveDecoder` | 4 | 4 | 0 | 0 |  |
| `save` | `SaveDirectory` | 1 | 1 | 0 | 0 |  |
| `save` | `SaveInput` | 4 | 1 | 3 | 0 | counts; a string's units |
| `save` | `SaveOutput` | 10 | 5 | 5 | 0 | new charge: a new string's units; the rest fixed widths and the 7 sections |
| `save` | `SaveRoot` | 1 | 1 | 0 | 0 |  |
| `save` | `SaveSchema` | 21 | 2 | 0 | 19 | new charge: a value's function chain, one lookup per link (was suffix lists) |
| `save` | `SaveWriter` | 19 | 6 | 1 | 12 | new charges: registry entries, objects, subscriptions, host columns |
| `save` | `SavedEvent` | 1 | 1 | 0 | 0 |  |
| `save` | `SavedFunction` | 5 | 1 | 1 | 3 |  |
| `save` | `SavedFunctionEntry` | 1 | 1 | 0 | 0 |  |
| `save` | `SavedKeys` | 17 | 15 | 2 | 0 | variants selected in one pass per tag column (was a scan per variant); tags ≥ 128 fixed |
| `save` | `SavedModule` | 1 | 1 | 0 | 0 |  |
| `save` | `SavedSchema` | 5 | 5 | 0 | 0 |  |
| `save` | `SavedType` | 4 | 4 | 0 | 0 |  |
| `save` | `SavedTypeNames` | 3 | 0 | 3 | 0 | cut at the text cap |
| `save` | `SchemaReader` | 10 | 10 | 0 | 0 |  |
| `save` | `SequenceReader` | 9 | 8 | 1 | 0 | new charges: leaves, tags, bytes of structs without fields |
| `save` | `SequenceWalker` | 12 | 3 | 0 | 9 | new charges: leaves, tags; variants selected in one pass (was a scan per variant) |
| `save` | `SlotProvider` | 1 | 0 | 0 | 1 |  |
| `save` | `StorageScalars` | 1 | 0 | 0 | 1 |  |
| `save` | `TypeTable` | 23 | 22 | 1 | 0 | new charge: the checks' passes over types and components |
| `save` | `ValueEncoder` | 8 | 8 | 0 | 0 |  |
| `save` | `VmStateView` | 4 | 1 | 0 | 3 |  |
| `save.evolution` | `BuildingSink` | 20 | 12 | 0 | 8 | per value read; fillers and scalars of a current type |
| `save.evolution` | `ConversionPlan` | 1 | 0 | 1 | 0 |  |
| `save.evolution` | `ConversionPlans` | 13 | 5 | 2 | 6 | memoised per pair; variants at most 256 |
| `save.evolution` | `CurrentCode` | 23 | 0 | 0 | 23 | the current code's types, functions, lambdas, handlers |
| `save.evolution` | `Decisions` | 2 | 2 | 0 | 0 |  |
| `save.evolution` | `DetachedState` | 9 | 9 | 0 | 0 |  |
| `save.evolution` | `Fillers` | 4 | 0 | 0 | 4 |  |
| `save.evolution` | `FunctionBinding` | 20 | 16 | 0 | 4 | new: enclosing chains memoised and charged; type equality bounded by the current type |
| `save.evolution` | `HolderMatching` | 6 | 6 | 0 | 0 |  |
| `save.evolution` | `HostArrayMatching` | 4 | 3 | 0 | 1 |  |
| `save.evolution` | `JavaValues` | 2 | 0 | 0 | 2 |  |
| `save.evolution` | `KeyIndex` | 5 | 5 | 0 | 0 | new: built once per map |
| `save.evolution` | `MapIndexer` | 5 | 5 | 0 | 0 |  |
| `save.evolution` | `MigrationLog` | 2 | 2 | 0 | 0 |  |
| `save.evolution` | `NamedFunctions` | 3 | 2 | 0 | 1 |  |
| `save.evolution` | `PathStep` | 2 | 0 | 2 | 0 |  |
| `save.evolution` | `References` | 4 | 4 | 0 | 0 |  |
| `save.evolution` | `SavedFunctions` | 9 | 6 | 3 | 0 | identity chains memoised; texts cut at the cap |
| `save.evolution` | `SavedTypes` | 1 | 1 | 0 | 0 |  |
| `save.evolution` | `ScalarTarget` | 2 | 0 | 0 | 2 |  |
| `save.evolution` | `SequenceFrames` | 6 | 3 | 3 | 0 | variants selected in one pass per tag column (was a scan per variant) |
| `save.evolution` | `SiblingAssignment` | 8 | 0 | 0 | 8 | saved siblings times current siblings |
| `save.evolution` | `SkeletonSink` | 2 | 2 | 0 | 0 |  |
| `save.evolution` | `StateMatcher` | 19 | 16 | 0 | 3 | passes over counted tables; event parameters of a current event |
| `save.evolution` | `TypeMatcher` | 15 | 13 | 1 | 1 | new: current forms memoised and bounded (132); isSame charged |
| `save.evolution` | `ValueWalk` | 5 | 2 | 3 | 0 | new: key texts through KeyIndex; paths cut at the cap |
| `runtime` | `StateRestorer` | 26 | 5 | 0 | 21 | new charge: each module's listing scans the restored subscriptions |
| `runtime` | `ReloadInstaller` | 54 | 4 | 0 | 50 | the batch, its schemas and call sites; one pass over the round trip's values |
| `runtime` | `ReloadJournal` | 8 | 2 | 0 | 6 | one entry per change of the switch |
| `runtime` | `ReloadSwitch` | 2 | 1 | 0 | 1 | new charge: each replaced module's removal scans each registry |
| `runtime` | `RestoreSlots` | 7 | 1 | 1 | 5 |  |
| `runtime` | `RestoredCells` | 1 | 0 | 0 | 1 |  |
| `runtime` | `RestoredLinks` | 6 | 3 | 0 | 3 |  |
| `runtime` | `VariableInitializers` | 2 | 0 | 0 | 2 |  |
| `runtime` | `UninitialisedReads` | 3 | 0 | 2 | 1 | new; its walk is the writer's first pass, charged |
| `runtime` | `VmSaveView` | 6 | 0 | 0 | 6 |  |
| `runtime` | `ReloadPublications` | 20 | 0 | 0 | 20 | publications of the batch and of the installed modules |
| | **Total** | **542** | **259** | **40** | **243** | |

137. **An initialiser's raise reaches what is listed so far, which differs between restore and reload** (S1). A restore
     lists a module's restored subscriptions, and registers its declared handlers, once its initialisers ran, module by
     module, so that no handler runs before its module's new variables are initialised; a reload's subscriptions never
     left their registries (R2-S2), so its initialiser's raise reaches every kept subscription, the reloaded module's
     own included, with its new handler. Kept as it is and documented: listing a reload's subscriptions late would take
     them out of their registries in phase 2 and break R2-S2, and listing a restore's early would run a module's
     handlers before its variables exist. Design 5.13.9 and 5.13.10, `Vm.restore` and `Vm.installReload` say it;
     `RestoreTest.aRaiseInANewInitialiserReachesOnlyTheSubscriptionsListedSoFar` and
     `HotReloadTest.aRaiseInANewInitialiserReachesEveryKeptSubscription` pin it.
138. **What a throwing migration does is documented** (M1). What `Migration.resolve` throws, and an `Error` a converter
     throws, propagates as it is from phase 1, before anything changed: a restore's VM stays usable, a reload's VM
     unchanged; an exception a converter throws rejects its value instead (`ValueRejected`). The `@throws` of
     `Vm.restore`, `Vm.reload` and `Vm.installReload` say it.
     `SchemaEvolutionTest.whatAMigrationThrowsPropagatesAndLeavesTheVmUnchanged`, on both routes, pins it; it passed on
     the code as it was.
139. **Leftovers of round 1.** A name an `InvalidSaveException` quotes (`DecodeContext`, `FunctionEntryReader`,
     `ObjectReader`, `SaveDecoder`, `SchemaReader`, `HostArrayReader`) is cut at the text cap (`BoundedText.quoted`);
     test first: `HostileSaveTest.aLongRepeatedNameIsCutInTheMessage` quoted a name of 100,000 characters.
     `StateMismatchException` descriptions were cut already (`MismatchTexts.shown`).
     `LinearWorkTest.namesAreToldApartWithoutComparingTheirCharacters` makes a return to sorting names with `compareTo`
     fail: proven once by that temporary edit of the check, reverted, which failed with `TimeoutException: ... timed out
     after 10 seconds`.
140. **A layout change that reaches a module outside the batch only through a function-typed field is refused.**
     `HotReloadTest.aLayoutChangeReachingAnImporterOnlyThroughAFunctionTypedFieldIsRefused`: module `b` holds an `a.H {
     f: fn(P) -> i32 }`; a reload of `a` that changes `P` throws `module 'b' uses 'a.holder', whose layout changed in
     the reload`, the VM unchanged. Found while writing it, and fixed after the milestone (amendment 143): a struct
     field whose type held an imported struct inside a generic or a function type (`List<a.P>`, `fn(a.P) -> i32`, `fn()
     -> a.P`) failed code generation where the struct was built or the field used; a field of type `a.P` worked. The
     direct form, `HotReloadTest.aLayoutChangeReachingAnImporterOnlyThroughItsOwnFunctionTypedFieldIsRefused` (`b` holds
     its own `H { f: fn(a.P) -> i32 }`), is refused with `module 'b' uses 'a.P', whose layout changed in the reload`.
141. **Keys of a variant numbered 128 or more** (a bug the audit found). `SavedKeys` selected a variant's entries by
     comparing a signed tag byte with the variant's number, so that a variant numbered 128 or more selected no entries
     and two keys of it with equal payloads were not found to repeat: a map with a repeated key was accepted. Tags are
     read unsigned now, in the one pass that buckets them. Test first:
     `HostileSaveTest.keysOfAVariantAbove127CompareThroughTheirPayloads` failed with `the save is accepted; it must be
     rejected`.
142. **The oracle's saves are bounded apart.** Amendment 136 took the two saves of `RestoreOracle.checkRestored` out of
     the restore's budget by running them unmetered, which left the save of a VM restored from a hostile save bounded
     nowhere. `WorkMeter.measureSave` now counts each of them apart from the enclosing meter, which no longer pays for
     them, and fails if one took more than `UNITS_PER_BYTE` units a byte of the save it wrote and `CONSTANT_UNITS`
     besides; the enclosing meter's bound stops a walk that does not end. Without an enclosing meter (`SaveFuzzTest`,
     `SaveMutationTest`), the save is measured alone. The run `RestoreOracle` repeats only to measure allocation stays
     unmetered. Over the 862 saves `HostileRestoreTest`, `HostileSaveTest`, `SaveFuzzTest` and `SaveMutationTest`
     make through the oracle, the most a save took is 1.43 units a byte (218,278 units for 152,806 bytes: the map of
     16,384 natural keys); no bound changed.

### After the milestone

143. **A type of another module inside a field's collection or function type** (a compiler bug older than this
     milestone, found by amendment 140). `TypeContainment` measured the types a module's types contain in the order its
     walk finished them, and the walk, which follows values held by value only, reached another module's struct or sum
     type only as a field's own type or inside an `Option` or a `Result`; one held only through a collection or a
     function type (`List<a.P>`, `Array<a.P>`, `Map<i32, a.P>`, `fn(a.P) -> i32`, `fn() -> a.P`, nested ones) was never
     measured, so its size was missing, which reads as "contains an erroneous type": the struct or sum type holding it
     became erroneous without a diagnostic, its name the error type, and code generation failed where it was built or
     used (`code generation reached an erroneous expression at SourceSpan[...]`, `no JVM type for <error>`, `no decision
     tree for the pattern match at SourceSpan[...]`). The same missing size let the types code forms past the limits:
     `Option<a.Wide>` of a 127-value struct, and a function type whose parameters are another module's structs, fitted
     silently (an `ArrayIndexOutOfBoundsException: Index 126 out of bounds for length 126` escaped the compiler for the
     first), in a module and in a snippet naming a published type. Now the walk goes on through the collections and
     function types of every type it finished, to every type no walk reached (`walkHeldTypes`), before the measures; and
     a type of another module that only code names, met once the module's types are checked, is walked and measured
     then (`measureUnreached`), outside any enclosing collection or function type, so that a type of recursive data met
     first inside a function type counts all its values. Type resolution itself was right: every position resolves a
     qualified name the same way (`TypeResolver.resolveQualified`), and the struct field and variant payload were the
     only positions that failed. Test first: `ImportedTypePositionsTest`, over 10 positions (a struct's field, a
     variant's payload, a module `var` and `let`, a local, a parameter, a result, a lambda's parameter and result, a
     method's parameter) × 25 type shapes (the struct, the sum type and a struct of recursive data, alone and inside
     `List`, `Array`, `Map` key and value, `Option`, `Result` value and error, function parameter and result, and
     nested combinations) × 2 namings (`a.P`, and `P` imported by name), builds a value in each and reads it back: 56 of
     the 440 cases before the recursive struct was added failed, every one a struct field or a variant payload. Script
     tests: `modules/imports/importedStructInsideFieldTypes`, `importedTypeInOptionTooLarge`,
     `importedTypeInFunctionTooManyParameterSlots`, `importedTypeInFieldFunctionTooManyParameterSlots`,
     `importedRecursiveTypeInFunctionTooManyParameterSlots` (fails if the enclosing nesting is kept in
     `measureUnreached`), and `globalscope/publishing/publishedTypeInSnippetOptionTooLarge`. Events are not a position:
     their parameters are host types. Amendment 140's direct form is
     `HotReloadTest.aLayoutChangeReachingAnImporterOnlyThroughItsOwnFunctionTypedFieldIsRefused`.

144. **A use before an initialiser fails where it happens** (B4, after amendment 135). Amendment 135 caught a read of a
     variable whose initialiser had not run only through its `null`: dereferenced in script code, or left in the state.
     Probes over every storage, every way phase 3 reaches a variable and every use of the value found that almost every
     such use went unnoticed: every scalar variable (`i32`, `f32`, `bool`, `string`, a tag-only enum, a struct of
     scalars, `vec3`), whose cells start at `0`, `0.0`, `false` and `""`, and every reference used without being
     dereferenced: compared, matched, wrapped in `Some`, passed to a host function or to Java, or copied into a variable
     of a nullable type, an `Option` or a struct field; an assignment too; and the host's read through `vm.variable`.
     At a first installation the same use is impossible: E0239 refuses top-level code that uses (reads or assigns) a
     variable before its declaration, through calls and function values included, and E0225 a lambda that does (probed:
     `let f = show;`, `Keeper.runNow(show)`, `events.tick.subscribe(show)`, a variable's own initialiser and an
     assignment through `w()` all give E0239; a raise reaches no handler of the module, which registers once the
     initialiser returned; a snippet or `vm.variable` finds no path, which is published only then). A restore and a
     reload now keep that rule at run time, on both routes and for every storage, and `UninitialisedReads`' two checks
     become a second line behind it:
     - **At the read.** Generated code reaches a cell only through a linkage constant its class resolves once, through
       `ScriptClassLoader.linkageEntry`, at its first use of the cell. Phase 3 binds `PendingVariables`, the cells of
       the variables whose initialisers have not run (all of a module's for a whole initialiser), in a `ScopedValue`
       around its loop; `linkageEntry` asks it, and a pending cell is refused with an `IllegalStateException` the JVM
       wraps in a `BootstrapMethodError`, which no script code catches. A variable leaves the registry once
       `VariableInitializers` wrote it or, for a whole initialiser, once the module's own initialiser body
       (`$initialize`, `$initialize$partN`; `ScriptStacks.isInitializerBody`, the innermost script frame found with a
       `StackWalker`, only for a pending cell) resolves it: top-level code may use no variable before its declaration,
       so only the declaration's store can. The store of a scalar declaration now pushes the value before the cell
       (`invokestatic $init$x; ldc; swap; set`), so that a variable's own initialiser, which runs before the store,
       cannot resolve it first; a compound declaration already stored its scalars into locals first.
     - **At the host's handle.** `Vm.variable` refuses a published variable whose initialiser has not run
       (`VmRuntime.requireInitialised`): a restore publishes paths in phase 2, an installation only once the
       initialiser returned. `GlobalVariable`'s reads are unchanged.
     - **The failure**, as amendment 135 decided: `the initialiser of 'm.n2' used 'm.fresh' before its initialiser
       ran` (`the initialiser of module 'n' ...` for a whole initialiser), thrown by `UninitialisedReads.run` once the
       initialiser ended, whether it returned or threw, so that Java code catching the refusal cannot hide it; the
       throwable the initialiser ended with is its cause. A reload rolls back in full, discarding the classes whose
       constant failed to resolve; a restore leaves the VM unusable.
     - **No cost outside phase 3.** Reads and assignments compile as they did; the check runs once per class and cell,
       when the constant resolves, and `ScopedValue.isBound` is false outside phase 3. The declaration store gains a
       `swap` (10 bytes against `CodeSizeEstimate`'s 16 per node). Benchmarks, before → after, an operation (2 forks
       × 8 iterations of 1 s; the restore and the reload again with 3 forks, paired, their noise being ±10%):
       `ModuleVariableBenchmark.script` 1250.6 ± 7.3 → 1253.0 ± 6.9 ns, `StateAccessBenchmark.scriptModuleVariable`
       937.9 ± 4.5 → 946.2 ± 10.2 ns (`javaField` 936.9 ± 9.6 → 942.0 ± 13.4 ns in the same runs),
       `scriptGlobalVariable` 969.2 ± 18.2 → 944.5 ± 11.0 ns, `SaveBenchmark.save` 406.6 ± 10.3 → 414.5 ± 11.7 µs,
       `SaveBenchmark.restore` 2173.5 ± 124.7 → 2063.4 ± 130.8 µs, `ReloadBenchmark.reload` 1978.6 ± 179.6 → 2066.9 ±
       359.2 µs: no change beyond the noise.

     The probes, `UninitialisedReadTest.aUseOfANewVariableBeforeItsInitialiserFailsAtTheUse`, use a new variable `fresh`
     of each storage without dereferencing it (`{v} * 2`, `i32({v})`, `if {v} { 1 } else { 2 }`, `{v}.length`, `{v} ==
     null`, a `match` on the tag, a field, `{v}.y`, `match {v} { Some(n) => n, ... }`, `match Some({v})`), on both
     routes; the older tests cover dereferencing. Before (restore / reload), every storage alike unless noted; after,
     every case fails at the use with the message above:

     | Route of the use, and what the code does with the value                        | Before                     |
     |--------------------------------------------------------------------------------|----------------------------|
     | a stored function value `n2`'s initialiser calls computes from it              | unnoticed / unnoticed      |
     | the same, from `fresh`'s own initialiser                                       | unnoticed / unnoticed      |
     | a kept subscription an initialiser's raise reaches computes from it            | not reached / unnoticed    |
     | Java (`Keeper.runNow`) calls the stored function value back                    | unnoticed / unnoticed      |
     | the function passes what it computed to a host function                        | unnoticed / unnoticed      |
     | the function copies it into a kept variable                                    | unnoticed / unnoticed; `List`, `fn`, Java: second line (null walk) |
     | the function assigns it                                                        | unnoticed / unnoticed      |
     | an importer's function reads the exported variable                             | unnoticed / unnoticed      |
     | a new module's whole initialiser reaches its later variable through another module | unnoticed / unnoticed  |
     | the same, from that variable's own initialiser                                 | unnoticed / unnoticed      |
     | a host function reads the published variable through `vm.variable`            | unnoticed / no path yet (trap), as at an installation |
     | a host function runs a snippet reading the published variable                 | internal `NullPointerException` (left open) / no path yet (trap) |
     | a stored function dereferences it (`.length`), copies a sum or a Java value     | second line / second line  |
     | a variable a resolution reset (`VariableTypeChanged`), read through a function | unnoticed / unnoticed      |

     The two "no path yet" cells and "not reached" stay as they are: they are the first installation's behaviour. Tests
     first: the table above (262 cases: 228 unnoticed before, 6 caught by the second line, 28 that behave as at an
     installation), `aResetVariableUsedBeforeItsInitialiserFails`,
     `aSplitModuleInitialiserDeclaresItsVariablesInItsParts` (a declaration in `$initialize$part2`), and the uses once
     the initialiser ran, which must succeed and see the value, for every storage on both routes and both kinds of
     initialiser (`aUseOfANewVariableOnceItsInitialiserRanSucceeds`, `usesAfterTheInitialisersRanSucceed`); the five
     tests of amendment 135 now expect the new message. Without the value-first store, the 16 scalar cases of a
     variable's own whole-module initialiser go unnoticed; without the parts in `isInitializerBody`, the split test
     fails. Left open, and closed by amendment 145: a snippet a host function compiles during a restore's phase 3 cannot
     name any publication of a restored module, since the interfaces join the definitions only in phase 4 (5.13.9), so
     it fails with a `java exception` trap caused by an internal `NullPointerException` (`PublishedNames.symbolNamed`),
     not with this failure. Options: add each module's interface with its paths in phase 2, as a reload does with its
     paths in phase 3 (two lines in `VmRuntime.attachRestored` and `commitRestore`, and 5.13.9 phase 4's text), after
     which the registry refuses the snippet's read as any other; or define a restore's paths only once each module's
     initialisers ran, as a reload does (larger: phase 2 links function values to the paths).

145. **Snippets in a restore's phase 3, and no class resolving a waiting cell before it** (after amendment 144). A
     snippet a host function compiled during a restore's phase 3 could not name a publication of a restored module:
     phase 2 defined the paths, but the interfaces joined the definitions only in phase 4, and the compilation failed
     on the missing one (`ScriptTrap: java exception`, caused by `NullPointerException: m` in
     `PublishedNames.symbolNamed`). `VmRuntime.attachRestored` now adds each module's interface with its paths, as a
     reload adds it in phase 3 (5.13.10), and `commitRestore` no longer does; a restore that fails leaves the VM
     unusable, so nothing is undone. A snippet compiled in phase 3 is new code: its read of a waiting variable fails at
     the use as any other (`the initialiser of 'm.n2' used 'm.fresh' before its initialiser ran`), and its read of an
     initialised one sees the value. On a reload the same snippet finds no path for a waiting variable, as at an
     installation, which publishes it once its initialiser returned. Test first: the table's ten snippet cases on the
     restore route, excluded until now, and `aSnippetDuringPhaseThreeReadsAnInitialisedPublication` on both routes;
     before, all eleven on the restore route failed with the trap above.

     The check of amendment 144 sees a use when a class resolves the cell's constant, so it relies on no class having
     resolved a waiting cell before phase 3 binds the registry. That holds on both routes:
     - **Every installation defines its classes in a new loader** (`ModuleInstaller.defineUnit`), install, restore and
       reload alike; generated classes have no static initialiser, and phase 2 runs no script or host code. So the
       classes of a restore, or of a reload's batch, have resolved nothing when phase 3 starts, whether or not the
       module's source changed. A second `restore` into a VM whose first one failed in phase 1 (a migration answered
       `fail`) defines its classes again: nothing was installed. A module dropped by a restore and added back under
       the same name, by a reload or by a later restore, is new: new loader, whole initialiser.
     - **Only the batch's classes reach a variable a reload initialises.** A variable is waiting if it is new to the
       state or reset, and `reset` answers only `VariableTypeChanged`: the variable's type changed, if only through a
       type of another module it holds. Either way its module's interface changed, so every importer that uses it is
       in the batch (HR3; a module outside it is refused with `DefinitionsChangedException`). A reload kept the old
       cells of a variable whose name and deep layout fingerprint did not change (11.2), and a changed type changes
       that fingerprint; `ReloadInstaller.seedCells` now also skips every variable phase 3 initialises, so that this
       no longer rests on the fingerprint: such a variable always gets new cells, which the old version's classes and
       the importers outside the batch never held. (No test reaches the skip: it would need a changed type with the
       same fingerprint.)
     - **Code the state holds runs as new code.** A function value or a lambda the state holds is bound to the batch's
       new version of its function (5.13.10), or retired; old classes never run again, and no call runs during a
       reload.
     - **Published variables.** While a replaced module's initialisers run, its publications are withdrawn: a snippet
       compiled before the reload, whose class resolved the old cell, compiles again at its next call and does not
       find the path (`E0201: unknown name 'level'`), and a host's handle on it is retired (`the definition of global
       variable 'level' was retired by a reload`). Neither reads the new variable, nor any cell, before its
       initialiser. On a restore the VM is new: no snippet or handle predates it.
     - **A cross-module replacement** changes which function a path calls, not where a variable is stored: the cell
       is reached through the replacing module's own classes, which the first point covers.

     Tests, on both routes where both apply, each use failing at the use:
     `aResetVariableOfAnUnchangedModuleUsedBeforeItsInitialiserFails` (module `m` unchanged, its `var w: a.W` reset
     because `a.W` went from a struct to an enum; a reload of `a` alone is refused),
     `aKeptLambdaUsingAVariableBeforeItsInitialiserFails` (a held lambda whose body did not change, reading a reset
     variable; one whose body changed, reading a new one),
     `aSnippetOrAHandleTakenBeforeAReloadDoesNotReadAVariableItsModuleResets`,
     `aSecondRestoreAfterAFailedMigrationFailsAUseAtTheUse` and `aModuleDroppedAndAddedBackFailsAUseAtTheUse`. They
     passed before this amendment's code change, as the argument says they must, except the snippet cases above.
