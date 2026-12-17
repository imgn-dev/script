## 1. Project and build *(M0)*

### 1.1 Repository layout

```
pom.xml                      be.imgn.script:parent (packaging pom)
script/                      be.imgn.script:script, JPMS module be.imgn.script
  src/main/java/             the compiler, the runtime and the public API
  src/test/java/             JUnit tests, including the script test runner
  src/test/scripts/          the script test suite (one directory per language area)
script-benchmarks/           be.imgn.script:script-benchmarks, JMH benchmarks, never published (see 1.4)
script-examples/             be.imgn.script:script-examples, game scripts and a Java host, never published (see 1.4)
script-docs/                 be.imgn.script:script-docs, the user guide and the site generator, never published: the
                             guide and docs/language/ (with docs/DIAGNOSTICS.md) as the site imgn.dev/script
docs/                        brief, language reference, design, milestone records
scripts/                     javadoc.sh (the API documentation), docs-site.sh (the gh-pages site)
.github/workflows/           ci.yml (push to main, pull requests), release.yml (manual), docs.yml (the site)
```

### 1.2 Maven

`be.imgn.script:parent` inherits `be.imgn.parent:parent` at its latest release (`2026-12-01` at the time of writing) and
lists the modules; `be.imgn.script:script` inherits `be.imgn.script:parent`. The project follows the other imgn projects
(json, ecs, inject): the Maven Wrapper (`./mvnw`, generated from the parent's managed wrapper plugin), the Apache
License 2.0 in `LICENSE` with copyright "The IMGN developers", no licence header in source files, `///` Markdown
documentation comments, a CI workflow on Java 25 with actions pinned by commit SHA (it runs `./mvnw -B verify
javadoc:javadoc`: json runs the javadoc lint in its documentation workflow, as this project's `docs.yml` does when it
builds the API documentation), a manual release workflow publishing to Maven Central with organisation-level secrets,
and the documentation workflow, which publishes the API documentation, the guide and the reference to GitHub Pages.

**What the parent provides and this project relies on:** Java release 25; Error Prone with NullAway at `ERROR` for
packages under `be.imgn` (so this whole project), with JSpecify annotations (`org.jspecify:jspecify`, version managed
by the parent); `-Xlint:all -Werror`; Checkstyle (ruleset in the parent's `config` jar: 120-column lines, methods of at
most 60 lines, cyclomatic complexity at most 12, at most 4 returns, no catching of `Exception`/`RuntimeException`/
`Throwable`, named constants instead of magic numbers in main code); Spotless with palantir-java-format, applied in the
`validate` phase; dependency analysis that fails on unused or undeclared dependencies; the enforcer rules; the
`fast` and `release` profiles; JUnit 6 and AssertJ versions.

**Overrides of the parent:** one, approved by the owner in M3 (milestone 3 plan, amendment 34). The parent's Checkstyle
`VisibilityModifier` rule applies to test sources too and rejects public non-final fields, which the script suite's
field-access fixtures need, since generated code reaches Java fields directly. `script/pom.xml` sets the parent's
knob for it, `checkstyle.visibility.ignoredAnnotations`, to the test-only annotation
`be.imgn.script.testsuite.ScriptField`, which marks the fields generated script code reaches; every public non-final
fixture field carries it, and no suppression is used. Main code has no such field (the warm-up's `WarmUpTarget` and
the guards example expose `static final` fields only). Otherwise the parent's settings stand: its Java release (25) is
the brief's. `errorprone.systemout.severity` stays `ERROR` in `script`: the language prints through a host-provided
sink, never through `System.out`. The examples host (M2) is a command-line program and sets it to `OFF` in its own
module only, as the parent's documentation intends; that is the parent's intended use of the property, not an
override of a setting.

**Dependencies of `script`:** `org.jspecify:jspecify` (compile scope, `requires static` in the module descriptor, so it
is not needed at run time; the brief allows the nullness annotations artifact), and JUnit Jupiter and AssertJ in test
scope. Nothing else. A host that wants the engine to read the JSpecify annotations of its declared classes (M3, 5.15)
needs JSpecify at run time, in the class loader of those classes: reflection sees an annotation only if its class can
be loaded there.

### 1.3 Consequences of the parent's static analysis for compiler code

- **Cyclomatic complexity 12 and 60-line methods.** A `switch` over every AST node kind exceeds the limit. Stages
  therefore dispatch in two levels (a `switch` over a few sealed sub-hierarchies, such as literals, operators,
  declarations, each delegating to a small method) or through methods on the node records. This also serves the
  readability requirement.
- **No catching of broad exception types in Java code.** Where the runtime must turn an exception from Java into a
  trap, the catch is never written in Java: it is a method-handle combinator (`MethodHandles.catchException`) around a
  host function's implementation and around each host entry (M2, 5.6), and an exception-table entry emitted in the
  generated bytecode around a call of a declared Java method (M3). Invocations from Java go through interface proxies
  (`MethodHandleProxies`), never `MethodHandle.invokeWithArguments`, which declares `Throwable`.
- **NullAway.** Every package has `@NullMarked` in its `package-info.java`; nullable values are annotated `@Nullable`.
  The AST uses `Optional`-free nullable record components only where a syntax element is genuinely optional.

### 1.4 Benchmarks and examples

The brief's "two Maven artifacts" is read as the two *published* artifacts, as in the other imgn projects (json has
`json-benchmarks`, inject has `inject-examples`). The benchmarks (JMH, which is a third-party library) and the examples
host are separate Maven modules, `script-benchmarks` and `script-examples`, that are never published: they set
`maven.deploy.skip`, `maven.install.skip` and `gpg.skip`, as json's benchmark module does, and leave their jar out of
the Central bundle (`excludeArtifacts` of the `central-publishing-maven-plugin`), so that the release workflow, which
deploys the whole reactor, publishes only `parent` and `script`. Each was added when it first had content: the
benchmarks in M1, the examples in M2 (when a VM with state exists). JMH never becomes a dependency of `script`.

The benchmark module exists since M1. Its JMH benchmarks (`SpringBenchmark`, a hot script function against the same code
in Java, and `CallOverheadBenchmark`, a call from Java into a script) run on the class path, in the unnamed module, and
call exported script functions through the public `Vm.function` (M2). `JavaCallBenchmark` (M3) compares script loops
calling an instance getter and setter, a static method and a method with a mapped exception of a declared class (5.15)
with the same loops in Java. M2's `HostFunctionBenchmark`, `StateAccessBenchmark` and `SnippetBenchmark` measure host
function calls, module and global variable access, and snippets. M4 adds, each against what a game developer would write
in plain Java (records, `Optional`, sealed interfaces with pattern `switch`, `try`/`catch`): `VectorBenchmark` (vector
arithmetic in a loop, and small and large functions returning a `vec3`), `WideStructBenchmark` (a 24-scalar struct
copied and returned), `ReturnBenchmark` (returns through reference registers), `ModuleVariableBenchmark` (a `vec3`
module variable updated in a loop), `MatchBenchmark` (`match` over a sum type, `string` literals and Java type
patterns), `ResultBenchmark` (a mapped call as a `Result`, on both paths), `RecordBoundaryBenchmark` (a record passed to
Java) and `BridgeBenchmark` (an exported function called through its bridge), with the record `Vec3` and the host class
`BoundaryHost` they share. M5 adds, against plain Java over primitive arrays, `ArrayList`s and `HashMap`s:
`StructArrayBenchmark` (`for var` updates of a script-owned array and of a host array of the record `Swarming`, whose
components carry JSpecify's `@NonNull` since the benchmarks' package is not null-marked; a snapshot sum, a vectorised
scale, the n-body loop, an indexed loop, and many small `for var` loops), `ListBenchmark` (`add` of structs and
`swapRemove`), `MapBenchmark` (lookups by `i32`, `string` and struct keys, and insertion) and `CopyOnWriteBenchmark` (a
module-variable list read, passed and changed every frame without a copy). M6 adds `FunctionValueBenchmark` (calls
through four function values in turn, and through one, against Java lambdas), `RemoveWhereBenchmark` (`removeWhere`
with an inlined lambda against a hand-written compaction of Java columns and `ArrayList.removeIf`), `SortBenchmark`
(`sortBy` against `ArrayList.sort` with a comparator, and `sort()` of an `Array<i32>` against `Arrays.sort`),
`EventBenchmark` (a host raise through `vm.event` to ten subscribed handlers against a Java loop over ten lambdas),
`ModuleBenchmark` (a call of an imported module's function against the same function in the calling module),
`LambdaBenchmark` (a capturing lambda passed as a scoped value to a helper, and a stored lambda's creation) and
`JavaCallbackBenchmark` (Java calling a script callback through its proxy). M10 adds `CoroutineBenchmark` (a start, a
suspension and its resume, a tick of 2,000 coroutines against hand-written Java state machines, and the save and
restore of a VM holding them). JMH's version is not managed by the parent
and is set in the benchmark POM. `ci.yml` builds the module as part of `verify`; each milestone records its figures in
its `benchmarks.md`.

The examples module exists since M2. It holds the brief's `examples/` directory: game scripts as resources and a minimal
Java host per example, which runs on the class path and uses only the public API. Its first example,
`be.imgn.script.examples.dialogue`, is a dialogue tree whose lines carry condition snippets, evaluated against a VM in
which the host defined read-only globals for the current character and a `roll` function drawing from the VM's
generator, and a quest module the host calls. A test runs each example with a fixed seed and compares its output with a
committed transcript, so the examples cannot rot; the module's `README.md` explains what each one shows. The second,
`be.imgn.script.examples.guards` (M3), is a piece of AI logic: a script steers the guards of a host `World` through
declared classes, calling their methods and reading their constants every tick, testing a `@Nullable` result with `if
let`, and handling the mapped exception of a host parser. The third, `be.imgn.script.examples.turrets` (M4), shows data
types: turrets that defend a base against drones keep their state in structs, a sum type, vectors and quaternions, match
drones by type and state, parse their configuration with `i32.parse`, and exchange values with the host through its own
records, mapped to `vec3` and `quat`, a record declared as a struct for a struct global variable, and a bridged exported
function. The fourth, `be.imgn.script.examples.particles` (M5), shows collections: the host owns the columns of its
sparks (`float[]` positions and velocities, a `boolean[]` alive flag) and exposes them as the host array `particles` of
the record `Spark`; the script integrates them each frame with `for var`, queues bursts in a `List` of structs that it
merges into the host's columns through a host function, keeps a `Map<string, i32>` of counters, and removes cold embers
from a second list with a backward index loop and `swapRemove`. The fifth, `be.imgn.script.examples.events` (M6), shows
modules, function values and events: three modules loaded together with `loadAll` (`combat` exporting the damage rules
and a struct, `achievements` and `loot` importing it), declared handlers and subscriptions of the host's events
`entityHit` and `entityDied`, which the host raises through `vm.event`, a subscription that cancels itself, `loot`
sorting drops with `sortBy` and removing expired ones with `removeWhere`, and script functions passed to the host as
callbacks (a damage rule as an `IntBinaryOperator`, alarms of a host timer). *(M7)* The saves example, the brief's last,
saves a party's game between turns and restores it into a new VM, restores a save into a patched module through a
`Migration`, and reloads a module while the game runs. *(M10)* The cutscene example,
`be.imgn.script.examples.cutscene`, plays a timed cutscene and a quest as coroutines that wait for seconds, for one
another and for the player's dialogue choice, the host advancing the VM each tick and saving it mid-scene.
