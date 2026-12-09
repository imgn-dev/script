## 6. Testing *(M0, grows every milestone)*

- **Script test suite** in `script/src/test/scripts/`, one directory per language area, run by `ScriptSuiteTest`, a
  JUnit `@TestFactory` that walks the tree and returns one `DynamicContainer` per directory and one `DynamicTest` per
  `.script` file, with the file's URI as its test source. Expectations are written in comments; the syntax is documented
  in `script/src/test/scripts/README.md`. Every test compiles with a standard test engine, verifies every generated
  class with `ClassFile.verify`, audits it against the sandbox allowlist and the engine's `JavaClasses` (5.4), runs it,
  and compares output, diagnostics and traps with the expectations. The standard test host (`StandardTestHost`)
  creates its engine and VM through the public API, and performs a file's setup directives (global definitions,
  fixture host functions, the generator's seed) through it; it compiles each module or snippet section through the
  internal compiler entry, with the file's name and lines, and installs it into the VM's own `VmRuntime`, bypassing
  the snippet caches. *(M3)* Every engine declares the fixture classes: one standard engine is built once per run and
  shared, and a file with `class` directives (declaration options, exception mappings) gets an engine of its own.
  `ScriptSuiteCoverageTest` guards the suite: it fails if a diagnostic code has no script test or is missing from
  `docs/DIAGNOSTICS.md`, or if a kind of trap has no script test.
- **Fixture classes (M3)** live in the test package `be.imgn.script.testsuite.fixtures` (heroes, counters, overloads,
  nullness, exceptions and the escape routes of `java/sandbox/`). Surefire opens and exports to the unnamed modules
  only the test packages whose tests it runs, and `declareClass` requires that export (5.3), so the package holds a
  test of its own, `FixtureClassesTest`, which keeps the POM free of module flags; a single-test run of the suite must
  include it (`-Dtest='ScriptSuiteTest,FixtureClassesTest'`). Public non-final fixture fields carry the test-only
  `ScriptField` annotation (1.2).
- **Java tests** for each compiler stage, the public API, the sandbox audit (hand-built escaping class files), class
  unloading (modules and snippets), background compilation (modules compiled on several threads give the same bytes),
  the snippet caches, and the module setup: `IsolatedLayerTest` defines `be.imgn.script` in a fresh module layer,
  because Surefire's own flags (`--add-reads be.imgn.script=ALL-UNNAMED`, opened test packages) would hide a missing
  read edge or export, and checks there that a host interface or a declared class in a package its module does not
  export is rejected, and that a script runs against a class of a generated module that exports its package. M3 adds
  tests of the class model (`JavaClassModelTest`, `NullnessTest`, `ForbiddenTypesTest`, `DeclaredClassesTest`, with
  classes from other loaders for the name collisions), of assignability and overload resolution as pure functions,
  of the restricted stack-map hierarchy against the JVM's verifier, and of the bytecode of Java calls, handlers and
  `if let`, of the size estimates against real classes, and of the warm-up's coverage of Java calls.
  Later milestones add the runtime properties scripts cannot express (allocation-free bytecode, serialization golden
  files and hostile inputs).
- **Examples and benchmarks** as described in 1.4.
