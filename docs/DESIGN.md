# Design

The architecture of imgn script: how the project is built, how the compiler is structured, how compiled code runs
against a VM, and the strategies chosen for the hard problems of the brief. The language itself is specified in
[LANGUAGE.md](LANGUAGE.md); requirements are in [PROJECT_BRIEF.md](PROJECT_BRIEF.md).

**Status of this document.** Milestone 0 drafts the whole architecture. Sections are tagged with the milestone that
implements them, for example *(M2)*. A section tagged with a milestone that is not complete is a plan of record: the
implementing milestone may refine it, and its design document says what changed and why. Each milestone's own design,
plan and reviews are in `docs/milestones/`.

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
docs/                        brief, language reference, design, milestone records
.github/workflows/           ci.yml (push to main, pull requests), release.yml (manual)
```

### 1.2 Maven

`be.imgn.script:parent` inherits `be.imgn.parent:parent` at its latest release (`2026-12-01` at the time of writing) and
lists the modules; `be.imgn.script:script` inherits `be.imgn.script:parent`. The project follows the other imgn projects
(json, ecs, inject): the Maven Wrapper (`./mvnw`, generated from the parent's managed wrapper plugin), the Apache
License 2.0 in `LICENSE` with copyright "The IMGN developers", no licence header in source files, `///` Markdown
documentation comments, a CI workflow on Java 25 with actions pinned by commit SHA (it runs `./mvnw -B verify
javadoc:javadoc`: json runs the javadoc lint in its documentation workflow, which this project does not have yet), and a
manual release workflow publishing to Maven Central with organisation-level secrets.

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

The benchmark module exists since M1. Its JMH benchmarks (`SpringBenchmark`, a hot script function against the same
code in Java, and `CallOverheadBenchmark`, a call from Java into a script) run on the class path, in the unnamed
module, and call exported script functions through the public `Vm.function` (M2). `JavaCallBenchmark` (M3) compares
script loops calling an instance getter and setter, a static method and a method with a mapped exception of a
declared class (5.15) with the same loops in Java. JMH's version is not managed by the parent and is set in the
benchmark POM. `ci.yml` builds the module as part of `verify`; each milestone records its figures in its
`benchmarks.md`.

The examples module exists since M2. It holds the brief's `examples/` directory: game scripts as resources and a
minimal Java host per example, which runs on the class path and uses only the public API. Its first example,
`be.imgn.script.examples.dialogue`, is a dialogue tree whose lines carry condition snippets, evaluated against a VM in
which the host defined read-only globals for the current character and a `roll` function drawing from the VM's
generator, and a quest module the host calls. A test runs each example with a fixed seed and compares its output with
a committed transcript, so the examples cannot rot; the module's `README.md` explains what each one shows. The second,
`be.imgn.script.examples.guards` (M3), is a piece of AI logic: a script steers the guards of a host `World` through
declared classes, calling their methods and reading their constants every tick, testing a `@Nullable` result with
`if let`, and handling the mapped exception of a host parser. The other examples of the brief come with their
features: entities and events (M5, M6), save and resume (M7).

## 2. Public API *(M0 subset, M2, M3; shape for all milestones)*

The embedding API is small and lives in the exported package `be.imgn.script`. Everything else is in
`be.imgn.script.internal.*`, which `module-info.java` does not export. Planned shape:

| Type                 | Role                                                                                  | Milestone |
|----------------------|---------------------------------------------------------------------------------------|-----------|
| `Engine`             | Immutable configuration: settings, global constants and host functions, the compiled-snippet cache, the declared Java classes. Compiles off the VM's thread. Thread-safe. | M0 (minimal), M2, M3 |
| `Engine.Builder`     | Defines constants and host functions, sets the snippet cache capacity (M2); declares Java classes (M3); record mappings, codecs, events, limits (M4+) | M2, M3, M4+ |
| `ClassDeclaration`   | The configuration of one declared Java class: script name, exposed and hidden members, nullness, exceptions mapped to results | M3 |
| `Vm`                 | Mutable state container, confined to one thread at a time: modules, global definitions, snippets, random generator | M0 (minimal), M2 |
| `Source`             | A named piece of script text                                                           | M0        |
| `CompiledModule`, `CompiledSnippet` | The result of compiling a module or a snippet, on any thread; installed into a VM on its thread | M2 |
| `VmDefinitions`      | An immutable snapshot of a VM's definitions, compiled against off the VM's thread      | M2        |
| `DefinitionsChangedException` | Thrown by an installation whose definitions changed since its snapshot        | M2        |
| `ScriptType`         | The script types as the host names them (`I32`, `F32`, `BOOL`, `STRING`, `VOID`; `of(Class)` and `nullable()` for Java class and nullable types; factories for later types) | M2, M3, M4+ |
| `GlobalVariable`     | The host's handle on a global variable: unboxed reads and writes without a lookup      | M2, M3    |
| `VmRandom`           | The host's face of the VM's random generator                                           | M2        |
| `Diagnostic`, `SourceLocation` | A compile error or warning with source position                           | M0        |
| `CompilationException` | Thrown when compilation reports errors; carries all diagnostics                      | M0        |
| `ScriptTrap`, `TrapKind`, `ScriptStackFrame` | The single exception type for runtime faults (trap kind, script stack, module, cause) | M0 (minimal), M2, M3 |
| `PrintSink`          | Host-provided destination of `print`                                                   | M0        |
| `VmSnapshot` / save and load API | The binary format                                                          | M7        |
| inspection, timing, watch, tooling API | Debug views, change notifications, editor support                    | M9        |

Milestone 0 provides: `Engine.create()`, `Vm` created by `engine.newVm(PrintSink)`, `vm.load(Source)` (compile,
install and run the module initialiser), `Source.of(name, text)`, `Diagnostic`, `CompilationException`, `ScriptTrap`
and `PrintSink`.

Milestone 2 adds (milestone 2 design 1.2):

- `Engine.builder()`, whose `defineConstant`, `defineFunction` and `snippetCacheCapacity` configure every VM of the
  engine (5.1);
- compilation on any thread against a snapshot, `engine.compile(source, vm.definitions())` and
  `engine.compileSnippet(...)`, and installation on the VM's thread, `vm.install(compiledModule)` and
  `vm.snippet(compiledSnippet, interface)`; `vm.load` stays the convenience that does both, and returns the
  `CompiledModule`, whose `warnings()` the host can show (5.11);
- global definitions (5.9): `vm.defineVariable`, `defineReadOnlyVariable`, `defineConstant`, `defineFunction` and
  `variable`;
- calls into scripts (5.5): `vm.function(module, function, interface)`, typed and unboxed, and `vm.call(module,
  function, arguments...)`, boxed;
- snippets (5.10): `vm.snippet(text, interface)`, a typed handle, and `vm.evaluate(text)`, with no stated type;
- `vm.random()`, the VM's generator (5.14).

Milestone 3 adds (milestone 3 design 1.1, 1.3, 12):

- `Engine.Builder.declareClass(Class)` and `declareClass(Class, Consumer<ClassDeclaration>)`, and `ClassDeclaration`
  (`name`, `expose` and `hide` by name or by `java.lang.reflect.Member`, `nullMarked`, `nullable`, `nonNull`,
  `mapException` by name or by `Member`, `allowErasedParameters`), valid only during the configuration call (5.15);
- `ScriptType.of(Class)`, `nullable()` and `isNullable()`, tokens with value equality: a token belongs
  to no engine, and its `name()` is the class's Java name (`com.example.Monster?`); a token of a class the engine does
  not declare is an `IllegalArgumentException` where it is used;
- Java class types, their nullable forms and `string?` for global variables, and Java class types for host functions,
  host interfaces and snippet results (below); `GlobalVariable.get()` is `@Nullable`;
- `TrapKind.CONVERSION_OUT_OF_RANGE`.

Every method checks its arguments before it changes anything: `NullPointerException` for `null`,
`IllegalArgumentException` for an invalid name, type or value, `IllegalStateException` for a conflict with the VM's
state (a module name in use, a redefinition the rules of 5.9 reject).

**Script types and host interfaces.** Where Java types meet script types (the method types of host functions and of
host interfaces), the mapping is exact: `int` is `i32`, `float` `f32`, `boolean` `bool`, `String` `string`, a class
the engine declares its class type (M3), `void` no value; boxed classes and every other type are rejected. A Java
method type carries no nullness, so these types are all non-null (a `null` result traps, 5.5, and a `null` argument
is rejected, 5.6). Values passed as `Object` (`vm.call`, `vm.defineVariable`, `GlobalVariable.set`) are boxed
(`Integer`, `Float`, `Boolean`, `String`) or, for a Java class type, the object itself, and are checked against the
type before anything changes (`HostTypes.requireValue`): of the exact boxed class, or an instance of the declared
class, and `null` only for a nullable type (`NullPointerException` otherwise, naming the parameter), so that no
`null` or object of the wrong class reaches script code as a raw `NullPointerException` or `ClassCastException`.
`vm.function`, `vm.snippet` and
`defineFunction(path, interface, implementation)` take a **host functional interface**: a public, non-sealed interface
with exactly one abstract method in the sense of JLS 9.8 (abstract methods matching a public method of `Object` do not
count), in a package its module exports to everyone (any package on the class path). The engine finds the method with
`Class.getMethods()`, reaches it with `MethodHandles.publicLookup()`, and builds instances with
`MethodHandleProxies.asInterfaceInstance`, which need exactly those access conditions. A generic interface's erased
types do not map (`Supplier<String>` returns `Object`), so an `f32` or `string` result needs an interface of the
host's own; the JDK's primitive interfaces (`IntBinaryOperator`, `BooleanSupplier`, `Runnable`) fit where their types
do.

## 3. Compiler pipeline

```
Source ─► Lexer ─► tokens ─► Parser ─► syntax tree ─► Binder/Checker ─► bound tree
       ─► Lowering ─► lowered tree ─► Emitter (Class-File API) ─► class bytes ─► Installer (VM)
```

Each stage is a separate package with its own unit tests, consumes the previous stage's output, and reports problems
to a shared `DiagnosticBag` instead of throwing.

| Stage           | Package                                  | Output                                                    |
|-----------------|------------------------------------------|-----------------------------------------------------------|
| Lexer           | `internal.syntax`                        | a list of `Token` (kind, text, span), ending with `END_OF_FILE` |
| Parser          | `internal.syntax`                        | `SyntaxTree`: sealed-interface records with source spans  |
| Binder/Checker  | `internal.semantics`                     | `BoundTree`: resolved symbols, every expression typed     |
| Lowering        | `internal.lowering` (from M1)            | a simpler bound tree (see 3.4)                            |
| Emitter         | `internal.codegen`                       | class files as `byte[]`                                   |
| Installer       | `internal.runtime`                       | classes defined in a unit class loader and linked in a VM |

### 3.1 Lexer *(M0)*

Hand-written, single pass over the `String`, producing tokens with a `SourceSpan` (start offset, end offset; line and
column are computed from a line-start table on demand). Invalid characters, unterminated strings and comments, and
malformed or out-of-range literals become diagnostics plus an error token, and lexing continues.

### 3.2 Parser *(M0)*

Hand-written recursive descent with precedence climbing for binary operators. The syntax tree is a set of records
implementing sealed interfaces (`Expression`, `Statement`, `Declaration`, later `Pattern` and `TypeSyntax`), each with
a `SourceSpan`. On a syntax error the parser reports one diagnostic for the statement and resynchronises after the
next `;` at the same brace depth, before the `}` that closes the enclosing block, or before a line that starts with
a statement or declaration keyword (M1), so several syntax errors are reported per run. A missing `}` is reported at
the end of the file, or where a line starts with a top-level `fn` or `export`; a broken function header skips to its
body or to the next declaration, and the function stays declared, so its calls report nothing more (M1). A missing `;`
before a token on a new line is reported and parsing resumes at that token. No syntax error is reported in a statement
that contains a token the lexer already rejected. After an unterminated string, which the lexer ends at the end of
its line, parsing resumes on the next line. The syntax tree is the one the editor API exposes (M9), so it keeps every
node's exact span.

### 3.3 Binder and checker *(M0, grows every milestone)*

Resolves names against scopes (local, module, imports, global, built-ins), computes and checks every expression's
type, and produces a bound tree whose nodes carry their `Type` and resolved `Symbol`. Types are a sealed interface,
`internal.semantics.Type` (the public `ScriptType` is the host's token for one, section 2), implemented by the enum
`BuiltinType` (`i32`, `f32`, `bool`, `string`, the unit type and the error type), by the M3 types below, and later by
struct, enum, vector, list, map and function types. An expression whose type cannot be computed gets the error type,
which is compatible with everything and suppresses follow-on diagnostics, so one mistake yields one error.

*(M2)* The checker binds a module in a fixed order: it declares the functions, folds the top-level constants, declares
every module variable, binds the top-level statements and variable declarations in source order (fixing each
variable's type at its declaration), then binds the function bodies. Names resolve through the local scopes, the
module's top-level names, then the VM's global scope (a `GlobalScope` view of a definition table, 5.11); namespace
paths are resolved segment by segment (`GlobalPathResolver`). Every global definition a unit resolves is a
**dependency**, kept with the signature it had, ordered by the source position of its first use; definitions of the
engine are not recorded, since they cannot change. After binding, `InitialisationOrder` computes for each function the
module variables it uses, directly or through its callees (Tarjan's strongly connected components over the module's
call graph, linear in functions and calls), and reports each top-level call that reaches a variable not yet declared
(LANGUAGE.md 2). A snippet is bound as a block under the global scope, with no module scope, and its result checked
against the expected type (5.10).

*(M3)* The types of Java integration (milestone 3 design 3.1):

| Type                              | Meaning                                                              |
|-----------------------------------|----------------------------------------------------------------------|
| `JavaClassType(DeclaredClass)`    | a non-null reference to a declared class                             |
| `NullableType(Type)`              | `T?`, only of a Java class type, an opaque type or `string`          |
| `OpaqueType(Class)`               | a value of an undeclared Java type (5.15), distinct by its class     |
| `JavaPrimitiveType(kind)`         | a Java `long`, `double`, `short`, `byte` or `char`, never stored     |
| `ResultType(T, E)`                | the type of a call of a member with mapped exceptions                |
| `NullType.NULL`                   | the type of the literal `null` before it meets an expected type     |

Every check that M2 made by type equality (initialisers with a written type, arguments, assigned and returned values,
snippet results) goes through `BindingContext.requireType`, which uses `Assignability.isAssignable` (LANGUAGE.md 4.4);
the `if` value takes `Assignability.widerOf` of its branches, folded left to right. Type names resolve among the
built-in types, then as a class definition of the global scope (a `ClassSignature` at a one-segment path, 5.15);
locals never hide a type. Member access on a Java value or class name goes through `JavaMemberBinder`, before M1's
value members; calls with several visible candidates go through `OverloadResolver`, a pure function from the
candidates and the argument types to a sealed `Resolution` (`Resolved`, `NoneApplicable`, `Ambiguous`), which applies
JLS 15.12.2 restricted to assignability and the lossless widenings (LANGUAGE.md 10.4), over candidates in the class
model's sorted order, so the choice and its diagnostics never depend on reflection order. A Java primitive value is
kept only where LANGUAGE.md 10.5 allows it (`bindJavaValue`); elsewhere it is E0245.

`if let` conditions (LANGUAGE.md 8.4) are bound by `IfConditionBinder`, the condition and then the arm's block in a
scope of its own holding the binding, into a `BoundCondition`: `BooleanCondition`, `NonNullMatch` or `ResultMatch`,
each evaluating its head first and once. A `Result` is valid only as the scrutinee of an `if let`, and an `if let`
over a `Result` only where the operand stack is empty, which `BindingContext` tracks with a flag (milestone 3 design
6.3): set for a function body, the top level and a snippet; kept by the statements of a block, the branches and
conditions of `if` and `while`, the body and bounds of a `for`, the value of an expression statement, the whole
initialiser of a local, the value of a `return` and of a plain assignment to a local; cleared by every other operand.
A mapped exception's handler resumes with an empty stack, so the flag is what keeps the two paths' stack heights
equal at their join until M4 spills pending operands (3.5).

### 3.4 Lowering *(M1, central from M4)*

Rewrites the bound tree into a form the emitter can translate one node at a time: loops into one loop form, compound
assignment into plain assignment, struct and sum-type values into their scalar components (4.1), `match` into decision
trees (4.4), closures into runtime capture storage (M6, 5.12), and coroutine bodies into state machines (M10).

M1's stage is `internal.lowering.Lowerer`, between the checker and the emitter. It rewrites:

- `while c body` into a loop node with an optional condition, a body and a step, without a condition when `c` is a
  constant expression with the value `true` (so the emitter emits no test and binds no unreachable exit label);
- `for i in a..b` into a block that stores `a` in the loop variable and `b` in a hidden local (evaluated once, left to
  right) and a loop with the condition `i < end` and the step `i = i + 1`; `for i in a..=b` into a guard `i <= end`
  tested once and a loop without condition whose step leaves when `i == end` before incrementing, so `i32.max` is
  never exceeded. The synthesised code carries the `for` header's span and line;
- `x op= e` into `x = x op e`, keeping the operator's span so that a trap reports its line; *(M3)* for a Java field,
  `r.f op= e` into a block that stores the receiver `r` in a hidden local and assigns `receiver.f = receiver.f op e`,
  so the receiver is evaluated once, and `Type.f op= e` into a read and a write of the static field;
- an interpolation into the text form of each non-string part (`TextForms.of`) joined by `Strings.interpolate`,
  dropping empty pieces (a single remaining part is just its text);
- a conversion to the value's own type into its operand;
- statements after one that cannot complete normally, and the trailing value of a block whose end is unreachable,
  into nothing (the checker has reported and checked them).

The lowered tree uses the bound tree's record types (a lowered module is a `BoundModule` containing only the lowered
subset), so later milestones add rules without a second tree hierarchy; the emitter rejects a node lowering removes
with an internal error. Short-circuit `&&` and `||` and `if` expressions stay as nodes that the emitter translates
directly into branches: they are already one-node-at-a-time translations. The emitter also uses each bound
statement's "completes normally" flag, computed by the checker, to emit no `goto` after a branch that cannot complete
and to bind no label past the last instruction. Lowering also leaves no code after an expression that cannot complete
normally (a value block or `if` value that always returns, or an operation that evaluates one): such an expression
becomes a block of the operands evaluated up to it, and its statement keeps only that block. The emitter thus never
emits dead code. The Class-File API is set to keep dead code, so it rejects any it is given when it computes the stack
maps, and the emitter reports that as an internal error: patching it instead would replace it with an `athrow` whose
stack map names `Throwable`, a type the allowlist (5.4) does not have, and turn a compiler bug into a sandbox rejection.

### 3.5 Emitter *(M0, functions and locals M1, Java calls M3)*

Translates the lowered tree with `java.lang.classfile`. The emitter is organised by script construct
(`emitBinaryArithmetic`, `emitPrintCall`, `emitStringConcatenation`...), each method commenting the operand stack where
it is not obvious. Stack map frames are generated by the Class-File API. Every class gets a `SourceFile` attribute
(the source name), a `LineNumberTable`, and a `LocalVariableTable` with script variable names, so stack traces and
Java debuggers show script lines and variables. Line entries mark each statement, each call, each trapping operator,
each condition of `if` and `while`, each loop step and each `return`. Every script local, parameter and `for` loop
variable has a `LocalVariableTable` entry with its script name, its JVM descriptor (`Z` for a `bool`, as javac emits)
and the code range of its scope; locals the lowering introduces (the end bound of a `for`) are not listed. A local's
scope-end label is always bound, even after code that cannot complete, since the Class-File API rejects an entry with
an unbound label. Slots are allocated in stack order and reused after their block ends; every M1 value takes one
slot.

Mapping of the script types to the JVM:

| Script type          | JVM representation                                                    |
|----------------------|-----------------------------------------------------------------------|
| `i32`                | `int`                                                                 |
| `f32`                | `float`                                                               |
| `bool`               | `boolean` (`int` 0/1 on the stack)                                    |
| `string`             | `java.lang.String` (never `null`)                                     |
| struct, sum type     | one JVM value per scalar component (4.1), never an object            |
| `Array<T>`, `List<T>`, `Map<K,V>` | runtime library classes (M5); struct elements as columns (4.2) |
| function value       | a VM-owned runtime object (`FunctionValue`), never a generated class (5.12) |
| declared Java class  | that class (M3)                                                       |
| `T?`                 | the JVM class of `T`; `string?` is a `String` that may be `null` (M3) |
| opaque type          | its Java class, or the nearest accessible class it is seen as (M3)    |
| Java `long`, `double`, `short`, `byte`, `char` | only on the operand stack, never in a local or a field (M3) |
| `Result<T, E>`       | never a value: the decision of an `if let` (M3; M4's sum type)        |

Each module compiles to one class; its top-level functions become `static` methods, its initialiser a static method
`$initialize`. Generated classes are never instantiated and have no static state (5.2). A function's method is named
after the function, has the JVM types of its parameters and its return type (`void` for unit), is `public` if the
function is exported and `private` otherwise, and has a `MethodParameters` attribute with the parameter names. A call
within the module is an `invokestatic` of that method (5.5).

*(M2)* Each module variable's initialiser compiles to a private static method `$init$name` returning its value, which
the initialiser calls and stores into the variable's cell at the declaration's place in source order, so that M7's
restore can run the initialisers of new variables alone (5.13); an initialiser that cannot complete normally is
emitted inline instead, since no store could follow it. Script stack traces show the `$initialize` and `$init$`
methods as `<module initialiser>`. A read of a module or global variable is an `ldc` of the cell's dynamic constant
and an `invokevirtual` of its `get`, a write the same with `set` (5.2); a call of a host function is an
`invokedynamic` (5.5); a call of `random` loads the generator's constant and calls its method. Dynamic constants and
call sites are named after the script name with `.` replaced by `$` (`character$current$MOD`), which class-file
names allow and script identifiers never contain. A snippet compiles to a class `script.$snippet` with one public
static method `$snippet` returning its result (5.10).

**Loops under pending operands.** HotSpot cannot compile a loop on-stack (OSR) while values sit on the operand stack
beneath it, so a long loop inside a value block with a pending operand (`1 + { while ... { } 2 }`) runs interpreted
until its method is compiled as a whole (about ten times slower for a loop in code that runs once). Hot functions are
compiled whole and are not affected; module initialisers and, from M2, cold snippets are. Writing the loop as a
statement before the expression avoids it; the operand spilling planned with `match` (M4) removes the cause.

**Java calls and fields (M3).** A construction is `new`, `dup`, the arguments, `invokespecial <init>`; a method call
`invokevirtual`, `invokeinterface` or `invokestatic` (with the interface flag when its owner is an interface); a field
access `getfield`, `getstatic`, `putfield` or `putstatic`, emitted by `JavaEmitter`. Every member reference names as
its owner **the declared class that declares the member**, the nearest one on the receiver's static type's
declared supertypes when several do (an override, a hidden field), with that class's exact name and erased
descriptor: never an undeclared class, never a boundary type (5.4). Naming the declaring class rather than the
receiver's type keeps field resolution from finding a field of an undeclared class in between, and makes the audit
exact. After a result whose descriptor names another class than its script type (an undeclared class seen as a
declared supertype, or an inaccessible class seen as an accessible one, 5.15), a `checkcast` to the script type's
class follows, so the verifier never loads the undeclared class to check an assignment and no stack map frame names a
class scripts cannot access. After a result or field read declared non-null, `dup` and
`JavaBoundary.checkReturned(Object)V` trap with `java returned null` if it is `null`; constructors need none. Each
method and constructor call is covered by an exception-table entry whose range is exactly the invoke instruction,
catching `java/lang/Exception`, with its handler emitted out of line after the normal path, which jumps over it:
`invokestatic JavaBoundary.trap(Exception)Exception`, `athrow` (5.6). The cast and the null check come before the
jump, and the handler follows its call with no line entry in between, so a trap in it reports the call's line, the
line of the method's name (or of `new`), so that a chain split over lines traps at the right one. Field instructions
are not covered: they cannot throw an `Exception` (the receiver is non-null by typing). The Java primitive
conversions are `i2l`, `i2d`, `f2d` and the JVM's widenings (`CodeBuilder.conversion`), `l2i` for `i32.wrapLong`,
`d2f` for `f32.fromDouble`, nothing for the `short`, `byte` and `char` result forms, and calls of `JavaConversions`
(`fromLong(J)I`, `toShort(I)S`, `toByte(I)B`, `toChar(I)C`) for the checked ones; a discarded `long` or `double` is
popped with `pop2`. Variables of Java class, nullable and opaque types are references: one slot,
`aload`/`astore`, `LocalVariableTable` descriptors naming their class; module and global variables of these types use a
`ReferenceCell` (5.2).

**`if let` (M3).** An arm over a nullable value stores the scrutinee in a hidden local, tests it with `ifnull` to the
next arm, and stores it in the binding, whose `LocalVariableTable` scope is the arm's block. An arm over a `Result`
compiles the call with its normal path storing the `Ok` binding (or popping the value) and jumping to the arm or past
it, and its handler testing the mapping: `dup`, `ldc` of the member's `ExceptionMapping` (5.2), `swap`,
`invokevirtual ExceptionMapping.matches(Exception)Z`, `ifeq` to the trapping sequence; then it converts the exception
to the error type (`checkcast` to a declared class, or `JavaBoundary.messageOf(Exception)String`, whose own
exception-table entry leads to the same trapping sequence, since it runs the host's `getMessage()`), stores it in the
`Err` binding or pops it, and jumps the other way. The `Result` never exists as a value: this is the decision tree
M4's `match` produces for a call in scrutinee position. A handler starts with an empty operand stack, which is why the
checker allows an `if let` over a `Result` only where nothing is pending (3.3).

**Class hierarchy for stack maps.** Generating stack map frames needs the superclass chain of every reference type
that meets at a branch merge. Given the real hierarchy, the Class-File API would record the nearest common ancestor,
which may be an undeclared class (`Hero` and `Villain` both extending an undeclared `BaseObject`), which the audit
rejects and the unit loader cannot resolve. So the emitter passes it a `ClassHierarchyResolver` that describes a
**restricted hierarchy** (`StackMapHierarchy`, built once per engine and returned by
`JavaClasses.classHierarchyResolver()`): the compiler-runtime operand classes, `Exception` and `Throwable` (handler
frames and `athrow`), the declared classes and the boundary types, each with its nearest superclass among them, else
`Object`, and interfaces as interfaces, which the API merges to `Object`. Every class a frame can name is then
declared, a boundary type or a runtime class, and a real supertype of the values it describes, so the JVM's
verifier, which uses the real hierarchy, accepts it. The resolver is built from `Class` objects and never falls back
to looking classes up, so a host class from another class loader (a mod loader) never needs to be found as a
resource, and an unknown class fails at compilation rather than at class load. It serves both building and
`ClassFile.verify` in tests (`StackMapHierarchyTest`). An engine without classes shares `JavaClasses.EMPTY`, whose
resolver describes the runtime classes only.

**JVM limits.** A method has at most 255 parameter slots and 64 KiB of code, and a class at most 65535 constant-pool
entries. The compiler reports a diagnostic, never a JVM error, when a script function's scalarised parameters exceed
the slot limit; it splits large module initialisers into one method per statement group and large decision trees into
helper methods, so that ordinary scripts never reach the code-size limit. Milestones 0 to 2 implement the parts that
apply to them in `ModuleSizeCheck`, which runs on the lowered tree. It estimates code generously, as 16 bytes per node
(more than any node emits: the largest, a string ordering, emits eleven, which `ModuleSizeCheckTest` checks against
real classes). Initialisers are split into methods of at most about 32,000 estimated bytes and 1,000 statements; each
function is estimated separately, and a statement or function too large for one method is error `E0209`, naming the
function. The constant-pool estimate (budget 60,000 entries) counts, besides a fixed allowance, each initialiser part,
each function's name, descriptor and method reference, the name and descriptor of each `LocalVariableTable` entry
(which `MethodParameters` shares) and each string constant; a module beyond it, which also covers a module with more
functions than a class can hold, is `E0209`, as is a module whose distinct string constants (literals and folded
constants) exceed 8 MiB of modified UTF-8. Since M2 the estimate also counts each module variable's `$init$` method,
each linkage constant (a dynamic constant, its name-and-type and its bootstrap specifier) and five entries per distinct
host function called; a snippet's method is estimated like a function, and a snippet too large is `E0209` at its
start. Since M3 a Java call or construction is estimated at 16 bytes more than other nodes (its invoke, cast, null
check, jump and handler emit at most 19), each `if let` arm at 20 more, and each arm over a `Result` at 24 more again
(its mapping test, conversion, store and jump emit at most 21), all checked against real classes by
`ModuleSizeCheckTest`; the constant-pool estimate counts five entries per distinct Java member referenced, two per
distinct class cast to, owning a member or held by a value, parameter or local (stack map frames name it), and two
per superclass of such a class in the restricted hierarchy of milestone 3 design 8.1 (a frame where two paths meet
names their nearest common one), the binding of each `if let` as a local, and each exception-mapping constant as a
linkage constant. A function with more than 255 parameters is `E0234` (every type a variable or parameter can have
takes one slot). A string literal or folded
constant over the 65535-byte constant limit is error `E0010`; and a safety net turns any limit the Class-File API still
rejects into `E0209`. Code is limited to 256 levels of nesting (`E0105`, LANGUAGE.md 6.1), which also bounds the
recursion of every compiler stage; `CompilerStackTest` compiles the deepest accepted programs on a 512 KiB thread
stack.

### 3.6 Diagnostics *(M0, rendering M1, source order M2)*

`Diagnostic` records severity, a stable code (`E` + number for errors, `W` + number for warnings), the message, the
`SourceSpan` with source name, line and column (1-based; columns count UTF-16 code units), and the text of the source
line where it starts (without its line terminator), so that a diagnostic is a small, self-contained value a host can
log or send to an editor. Warnings never fail a compilation; they reach the host through `CompiledModule.warnings()`
and `CompiledSnippet.warnings()` (M2). Every list of diagnostics the API returns, those of `CompilationException`
included, is in **source order**: by start offset, then in the order they were reported (`DiagnosticOrder`), so a
host shows them as an editor would, whatever order the stages report them in. A snippet's diagnostics have the source
name `<snippet>` and lines and columns within its text. `toString()` gives the one-line form `name:line:column: error
E0202: message`, which `CompilationException`'s message uses. `Diagnostic.render()` produces the human form with a
source snippet and a caret line:

```
error[E0202]: operator '+' cannot be applied to 'i32' and 'f32'
  --> combat.script:12:17
   |
12 |     let total = base + bonus;
   |                 ^^^^^^^^^^^^
```

The gutter is as wide as the line number. The carets mark the span on its first line, one per code point, at least
one (a missing `;` has an empty span). The caret line is padded with one space per code point before the column and
copies the source line's tabs, so the carets line up in a terminal, except after characters a terminal shows double
width (CJK, emoji). A source line longer than 120 code units is shown as a window around the column, with `...`
marking the cut ends, so rendering a minified one-line script stays readable and proportional to the window.

**Bounded memory.** A hostile script must not make diagnostics exhaust memory. `SourceText` creates each line's text
at most once, and every diagnostic on that line shares it, so the line texts are never larger than the source.
`DiagnosticBag` records at most 100 errors and, separately, at most 100 warnings, in report order: the 101st error
reported is replaced by one final error `E0236` (`too many errors; stopping after 100`) and the 101st warning by one
final warning `W0003`, each at the span of the diagnostic it replaces, and later ones are ignored. So the cap never
turns a valid module with many warnings into a failure. Since the stages report in their own order and the API sorts
diagnostics by position (M2), the ones kept are not always the first in the source, and `E0236` and `W0003` appear
where their spans sort. The stages keep running (their work is bounded by the source size), but nothing more is
stored. The bag stores each report's code, span and arguments and formats the message only when the diagnostics are
read, so no JDK formatting class is first initialised deep in the compiler's recursion.

Diagnostic codes and messages are listed in `docs/DIAGNOSTICS.md` from M0 on; every diagnostic has at least one script
test, except `E0209`, which is tested from Java (its scripts would be megabytes).

## 4. Data layout *(M4, M5)*

### 4.1 Scalarisation of structs and sum types *(M4)*

A struct value is never an object in generated code. The lowering step flattens every struct-typed local, parameter
and module variable into one scalar per primitive (or reference) leaf field, recursively for nested structs: a local
`position: vec3` is three `float` locals. Field access becomes a scalar access; assignment of a struct copies its
scalars; `==` compares them pairwise.

A sum type value is scalarised as an `int` **tag** plus the union of its variants' fields. Fields of different variants
share slots when their JVM kinds match (each variant's fields are laid out in order over a pool of `int`, `float` and
reference slots, so `Hit { damage: i32 }` and `Heal(i32)` share one `int` slot). Slots a variant does not use hold
zero or `null`. `Option<T>` is a tag plus `T`'s scalars.

**Parameters:** a struct parameter is passed as its scalars (a method `fn move(p: vec2)` has descriptor `(FF)...`).

**Returning a struct** (the JVM has no multiple returns). Chosen strategy: **return registers in the VM**. A function
returning a struct of *n* scalars writes the scalars after the first into per-VM scratch arrays (`int[]`, `float[]`,
`Object[]`, reached as a constant through the linkage table, see 5.2) and returns the first scalar; the caller reads the
rest right after the call. The cost is a few array stores and loads, no allocation, and it works for recursion and calls
through function values. Small, non-recursive struct-returning functions in the same module are inlined by the lowering
step instead. Alternatives considered: caller-allocated destination objects (allocation or object pooling, and pools are
another state to save); returning an allocated record (simple, but allocates on the hot path the brief cares about);
relying on escape analysis (forbidden by the brief).

**Boundary with Java:** a struct mapped to a Java record (M4) is built at the call into Java and taken apart on return;
that is the only place a struct allocates, and the host can avoid it by exposing methods with primitive parameters.

### 4.2 Structure-of-arrays storage *(M5)*

An `Array<S>` or `List<S>` of a struct `S` is a runtime collection object with one primitive array per scalar leaf
(columns), a length and, for lists, a capacity; nested structs flatten into their parent's columns; reference fields
get an `Object[]` column. A sum type in a collection is a tag column (`int[]`, or `byte[]` when there are at most 256
variants) plus the union columns. Element *i* is the *i*-th entry of each column. Generated code reads the columns
into locals once per loop and iterates with a plain `for (int i = 0; i < length; i++)` so that the JIT removes bounds
checks and can vectorise simple bodies. Operations that need the element layout (`removeWhere`, struct map keys and
values, sorting) are generated by the compiler for each layout rather than written once in Java over boxed elements,
and their function arguments are inlined (5.12).

Collections of non-struct types (`List<string>`, `List<Enemy>`) are plain arrays of their JVM type (`int[]`,
`float[]`, `Object[]`): the struct lowering is applied only where it pays.

**Value semantics of collections** (LANGUAGE.md 9.4) are implemented by copy-on-write with a **share count** on each
collection. Storing a collection into a second place (a variable, a field, another collection, a lambda capture)
increments the count. Passing it as an argument does not, except when the argument is read from a place the callee could
reach and modify (a module variable or global, or a field or element of one): then the count is raised for the duration
of the call, so that a modification through that place during the call copies first and the parameter keeps its value. A
mutating operation through a place whose collection has a share count above one first copies the storage, gives the
place the copy (count one) and decrements the original's count. Copying storage that holds collections (a list of lists)
raises the share count of each inner collection, so that inner collections are copied lazily too. Storing a collection
that a `for var` loop is iterating (iteration count above zero, 4.3) copies it eagerly, because the loop writes to the
columns it loaded before iterating. The JVM has no destructors, so a count is never decremented when a place dies: a
collection may be copied once unnecessarily, never incorrectly, and a collection held and mutated in one place (a module
variable updated every frame) is never copied. The count check is one field read per mutating operation; `for var` loops
check once before iterating.

**Host-owned arrays:** the engine builder accepts a host-supplied column provider for a struct type (the host's
arrays plus a length supplier), bound to a global name. Scripts read and write elements in place through the binding,
which cannot be assigned; copying it into a script variable copies the elements into a script-owned array eagerly.
Host-owned arrays are not saved unless the host opts in (M7).

**Off-heap storage** through the foreign memory API is not used; primitive arrays vectorise better and are simpler. M5
measures the update loop and revisits only if the numbers call for it.

### 4.3 Element access and staleness *(M5)*

There are no element handles that outlive a statement: `list[i]` is re-evaluated at every use and `for var` aliases
the current element only inside the loop body, during which the list's length cannot change. When the list is named
directly in the body, a length-changing call is a compile error. Otherwise, the loop increments an **iteration count**
on the list before the first iteration and decrements it after the last (also when leaving by `break` or `return`),
and every length-changing operation traps (`collection modified during iteration`) if the count is non-zero, before
changing anything. A trap ends the whole call, so a count left non-zero by a trap is reset by the VM when the call
unwinds (the VM keeps the lists whose count it raised in the current call). This makes stale handles impossible by
construction rather than by generation checks.

### 4.4 Match compilation *(M4)*

Patterns compile to decision trees (Maranget-style column selection over the pattern matrix): `tableswitch` or
`lookupswitch` on sum-type tags, `i32` literals and dense `i32` ranges; comparison chains for sparse ranges and `f32`;
`String.equals` after a `hashCode` `lookupswitch` for string literals (the same scheme as `javac`, and `String.hashCode`
is specified, so it is deterministic); `instanceof` and `checkcast` for Java type patterns (only declared classes);
`ifnull`/`ifnonnull` for `null` patterns. No allocation, no `invokedynamic` and no `SwitchBootstraps` on the hot path.
Exhaustiveness and reachability use the same matrix ("usefulness" algorithm), which also produces the example of a
missing case for the diagnostic.

## 5. Runtime model

### 5.1 Engine and VM *(M0 minimal, M2, M3)*

**Engine** (immutable, thread-safe, shared by many VMs): settings (the snippet cache capacity), the **engine-level
definitions** (constants and host functions every VM of the engine starts with and cannot redefine, M2), the cache
of compiled snippets (5.10), and the declared Java classes with their visible members, the immutable `JavaClasses`
table computed when the engine is built (M3, 5.15); later record mappings, codecs, event declarations and limits
defaults. The engine compiles on any thread (5.11). The internal `EngineState` holds what it shares with its VMs.

There is no engine cache of compiled modules: a `CompiledModule` is itself independent of any VM, and the host can
install it into every VM of the engine. The snippet cache is keyed by the text and the expected result type; each
entry records its **dependencies**, and is valid for a VM only if they still hold in that VM's definitions (5.10). A
dependency is *positive*: a name resolved to a definition with a given signature (kind, type, and for constants the
value). M6 adds *negative* dependencies (a name that was looked up in a scope and not found there, such as "`x` is not
defined in module `combat` nor in its imports", which is why it resolved to the global `x`), so that a new definition
that would shadow an old one invalidates the code that resolved past it. M2 needs none: a name that resolves to a
global was looked up first in the unit's local scopes and its own module, which never change for the life of the
compiled code, and a global hides nothing. Generated bytes never contain VM-specific indices: a unit refers to VM
state through a symbolic linkage list (for example "cell of global `gold`, `i32`"), which each VM resolves to its own
objects when it installs the unit (5.2). So the same bytes are valid for every VM whose definitions have the same
signatures.

**VM** (mutable, one thread at a time, not checked): the state of everything scripts can see that outlives a call —
module variables, the global definitions, installed modules and their linkage, the cache of installed snippets, the
random generator and the print sink (M2); later struct lists and collections, registered event handlers, stored
function values, suspended coroutines, limits and fault counters. Several VMs can use one engine; each VM defines its
own classes from a compiled unit's bytes, since a unit's linkage table binds its classes to one VM's state (5.2). The
public `Vm` is a checking facade: it validates the host's arguments and documents the API, and the internal
`VmRuntime` (with `GlobalState` and `VmSnippets`) holds the state and applies the rules.

### 5.2 How generated code reaches VM state *(M0, M2, M3)*

State lives in VM-owned objects, never in static fields or instances of generated classes. Each compiled unit (a
module version or a snippet) carries a **symbolic linkage list**: what it needs from the VM, by name and type.
Installing the unit resolves that list against the VM into the unit's **linkage table** of VM-owned objects, held by
the unit's class loader (5.3). Entries are numbered in the order of their first use in the unit's code, so the same
source gives the same bytes. The kinds (`internal.compiler.LinkageRequest`):

| Linkage entry                           | Resolved at installation to                              | Used by              |
|-----------------------------------------|----------------------------------------------------------|----------------------|
| VM services                             | the VM's `VmServices` (only if the unit prints)          | `print`              |
| random generator                        | the VM's `DeterministicRandom` (5.14)                    | `random.*`           |
| module variable `name: type`            | a new cell, created for this installation of the module  | reads and writes     |
| global variable `path: signature`       | the VM's cell for that global                            | reads and writes     |
| host function `path: signature`         | the function's call site: the VM's `MutableCallSite`, or the engine's `ConstantCallSite` (5.5) | calls |
| exception mapping `class, member, descriptor` (M3) | the engine's `ExceptionMapping` for that member, shared by its VMs (immutable) | `if let` over a `Result` (3.5) |

An exception-mapping entry is keyed by the declared class the member is **seen through** (the receiver's class; the
declaring class for statics and constructors), since the mappings of a member seen through a class add up those of
the classes declaring it (5.15), and by the member's name and erased descriptor. Its constant is named
`Class$member` after that class's script name (`new` for constructors), with `$n`, the overload's index in
descriptor order, only when the overloads of that name differ in their mappings.

Later milestones add call sites for cross-module calls and other units' cells (M6), and the return registers and
limit counters of the services object (M4, M8).

Generated code loads a linkage object with an `ldc` of a **dynamic constant** whose bootstrap,
`Linkage.entry(Lookup, String, Class, int)` in the runtime support library, returns entry *n* of the linkage table of
the calling class's loader, typed as the cell's class. The JIT treats a resolved dynamic constant as a true constant,
so reading a module variable compiles to a field load from a constant object: no indirection through the VM, no
boxing. Host function calls are `invokedynamic` instructions whose bootstrap, `Linkage.callSite(Lookup, String,
MethodType, int)`, returns the entry itself, a call site of the call's exact type. This is the same mechanism as
`MethodHandles.classDataAt` for hidden classes, applied to ordinary classes (see 5.3 for why they are not hidden).
Because entries are resolved at install, the class bytes themselves contain no VM-specific index, so one compiled unit
can be installed into several VMs (5.1).

**Cells.** Each variable is stored in a **cell**, a small final class of the runtime support package with one private
field of the variable's JVM type and `get()` and `set(...)` methods, which the JIT inlines (public mutable fields would
break the parent's Checkstyle rules): `I32Cell`, `F32Cell`, `BoolCell` and `StringCell` (typed `String`, so a read needs
no `checkcast` and `Object` stays out of the allowlisted descriptors). Variables of Java class, nullable and opaque
types, `string?` included, use a `ReferenceCell` (M3) holding an `Object` (`get()Object`, `set(Object)V`), whose reads
are followed by a `checkcast` to the variable's class (none for `Object`); M5 and M6 will use it for collections and
function values. Writing is a single field store; for watched values (M9), it may go through a call site that can
be switched to a notifying setter. Cell types are fixed per variable type, so a cell can be handed to a new class
version on hot reload (M7) and to snippets compiled later: **the cell is the identity of a variable's storage in the
VM**, independent of the code that uses it. A module's cells belong to one installation in one VM: a module installed
in two VMs has two sets of cells. A redefinition of a global variable with another type is rejected while an installed
module uses it, because its classes hold the old cell (5.9). Cells of `i32`, `f32`, `bool` and `string` start with a
neutral value (`0`, `0.0`, `false`, `""`); a `ReferenceCell` starts `null`. No script can observe a cell before
its initialiser ran, by two rules: the compile-time initialisation check (LANGUAGE.md 2), and **all-or-nothing
installation** (5.11): a module's functions become reachable (`vm.function`, `vm.call`, later call sites and function
values) only when its installation, initialiser included, completes. If the initialiser traps, the module is not
installed: its cells and registrations (later subscriptions and coroutines it started) are dropped, and the VM is as
before except for effects on other state made through global variables and host functions, which a trap never undoes.

### 5.3 Class definition, loading and unloading *(M0, M2, M3)*

Each compiled unit installed into a VM gets its own **unit class loader** (`ScriptClassLoader`), which defines the
unit's classes as ordinary classes in the package `script` (a module `combat` compiles to `script.combat`) and holds the
unit's linkage table. The loader is named after the unit (`script:combat`), and stack trace elements carry that name,
which is how script frames are recognised. A snippet's class is `script.$snippet` in a loader named `script:<snippet>`,
and the linker unit of a host-function shape (5.5) `script.$linker` in `script:<linker>`; neither name is an
identifier, so no module can have it. A snippet's class is initialised when it is installed, not at its first call,
which a host function may make deep in a recursion (5.6).

- **Why not hidden classes.** Hidden classes (`Lookup.defineHiddenClass`) would give per-class unloading and class
  data for free, but the JVM leaves their frames out of exception stack traces unless a diagnostic flag is set
  (verified on JDK 25: a hidden class's frame only appears with `-XX:+ShowHiddenFrames`). Stack traces that point at
  script lines are a requirement, and a debugger should see script frames, so script code is defined in ordinary
  classes.
- **Unloading.** A unit's classes are reachable only through its loader and the VM's references to them (the call
  sites of a module's exported functions, the VM's snippet cache and the slots of snippet handles). When a module is
  reloaded (M7) or a snippet is evicted from the VM's cache and no handle targets it any more, the VM drops those
  references and the loader, its classes and its linkage table are collected; so are those of every unit of a VM the
  host drops. A loader per unit costs about as much metaspace bookkeeping as a non-strong hidden class, which also
  gets its own class loader data in HotSpot.
- **Visibility and the sandbox.** A unit loader has no parent delegation. Its `loadClass` resolves only: the unit's own
  classes, the fixed compiler-runtime list (5.4), the classes declared on the engine, and the **boundary types** of the
  engine (5.4), each returned as the existing `Class` object, by exact name. Any other name throws
  `ClassNotFoundException`. So even a compiler bug cannot make script code link against an undeclared class: the
  compile-time rule (no reference is ever emitted) is backed by a link-time rule. Units never reference each other's
  classes; cross-unit calls go through call sites (5.5). The map of these classes is computed once per engine
  (`JavaClasses.reachableClasses()`, M3) and shared, immutable, by every loader of the engine. Since a loader resolves
  by name, it can see only one class of each name: `Engine.Builder.build()` rejects (`IllegalStateException`) two
  declared or boundary classes, or one of them and a runtime class, that have the same binary name but are different
  `Class` objects (two mods' `util.Handle` from two class loaders).
- **JPMS.** Unit classes live in their loader's unnamed module, which reads every module. When it creates a loader, the
  module `be.imgn.script` adds a qualified export of its runtime support package
  (`be.imgn.script.internal.runtime.support`) to that unnamed module, so generated code can call the runtime while the
  package stays unexported to everyone else, and adds a read edge to it so the VM can look up the unit's methods.
  Generated code can access a declared class only if its package is exported to the unit's unnamed module, so
  `declareClass` (M3) checks `module.isExported(packageName, probe)`, where `probe` is the unnamed module of a tiny
  class loader of its own (`ProbeModule`): the package must be exported unconditionally, or to all unnamed modules
  (`--add-exports` or `--add-opens ...=ALL-UNNAMED`); otherwise the class is rejected with a message saying so. On the
  class path every package is exported. M2's host-interface check stays stricter (exported to everyone), since host
  interfaces are reached through `MethodHandles.publicLookup()`. A boundary type must be accessible in the same sense
  (public, its package exported to the probe), or it is replaced by an accessible supertype (5.15). The warm-up's own
  engine declares a class of the runtime support package itself, which only an internal entry
  (`declareRuntimeSupportClass`) accepts (5.6).

Alternatives considered: hidden classes (above); one loader per engine holding every unit's classes (no unloading of
individual units); defining classes in `be.imgn.script`'s own loader (cannot see host classes from another loader,
such as a mod loader, and offers no link-time filter).

### 5.4 The compiler-runtime allowlist *(M0, grows; enforced from M0)*

Generated code may reference, besides declared classes and their visible members, only the entries of a **member-level
allowlist** held in `internal.runtime.CompilerRuntime`, the single source of truth used by the emitter, the unit class
loader and the constant-pool test. Allowing whole JDK classes would be unsafe: `java.lang.Object` alone has
`getClass()`, and a class-level check would let a reference to it pass. So the list has two parts:

**Types** that may appear as a class entry or inside a descriptor (field, method, method type, bootstrap):

| Type                                            | Why                                                          |
|-------------------------------------------------|--------------------------------------------------------------|
| `java.lang.Object`                              | superclass of every generated class                          |
| `java.lang.String`                              | the `string` type                                            |
| `java.lang.invoke.MethodHandles$Lookup`, `java.lang.Class`, `java.lang.invoke.MethodType`, `java.lang.invoke.CallSite` | in bootstrap method descriptors only (dynamic constants, `invokedynamic`) |
| `java.lang.invoke.MethodHandle`                 | function value calls (M6)                                    |
| `java.lang.Exception`                           | the catch type of every exception handler at the Java boundary, and the operand of its handler (M3) |
| the runtime support types                       | `be.imgn.script.internal.runtime.support`                    |
| arrays of any of these, and of primitives       | collection columns (M5)                                      |

`java.lang.Throwable` is **verifier-only** (M3): the unit loader resolves it, since the verifier loads it to check a
handler's catch type and the operand of `athrow`, but it is not an operand type, so the audit rejects it in class
entries and descriptors. `StackOverflowError` is not on the list: only the host entry's combinator catches it (5.6),
never generated code.

**Boundary types (M3).** A declared class's visible members may mention Java types that are not declared (the brief
asks for those to appear as their nearest declared supertype or as opaque values). The engine computes the set of
these *boundary types* from the signatures of all visible members (5.15): the undeclared classes they mention, after
the accessibility mapping, with the element types of arrays, never `String`. A boundary type may appear in class
entries (`checkcast` to pass an opaque value back, stack map frames of locals holding it) and in descriptors, those of
references to visible members and the class's own (a function or module-variable initialiser of an opaque type, a
local's `LocalVariableTable` entry), but **never as the owner of a member reference**: scripts can store and pass
boundary values but never reach their members, and a class entry alone grants nothing, since loading a class does not
initialise it. A member whose signature mentions a forbidden type (`Class`, `ClassLoader`, `java.lang.reflect.*`,
`java.lang.invoke.*`, `Module`..., 5.15) is never visible, so these types are never boundary types. The emitter adds a
`checkcast` to the script type's class after a result whose descriptor names another class (3.5), so the verifier
never has to load an undeclared class to check an assignment.

The brief says that only declared classes can appear in generated bytecode. This project reads it as: only declared
classes can be **reached**, through member references, `new` and the exception handlers' catch types. A boundary type
in a class entry or a descriptor is not a way in: it never owns a member reference, never is the operand of `new`,
and a class entry or a descriptor does not initialise its class. Keeping boundary types out of the bytecode
altogether would mean erasing every opaque value to `Object` and casting it back at each Java call, which costs a
`checkcast` per use and gives the verifier less to check, for no gain in what scripts can reach.

**Members** that may be the target of a field, method or method-handle reference, each listed with owner, name and
descriptor:

| Member                                          | Why                                                          | Milestone |
|-------------------------------------------------|--------------------------------------------------------------|-----------|
| `String.equals(Object)Z`, `String.length()I`, `String.hashCode()I` | string comparison, `length`, string `match` | M0, M1, M4 |
| `String.compareTo(String)I`                     | string ordering (`< <= > >=`)                                | M1        |
| `String.startsWith(String)Z`, `String.endsWith(String)Z` | string methods that allocate nothing                | M1        |
| `Strings.substring`, `Strings.contains`, `Strings.trim`, `Strings.interpolate` (two, three and four `String` parameters, and `String[]`) | string methods and interpolation; those that create strings are M8's allocation points (5.7); `contains` wraps `String.contains`, whose `CharSequence` parameter would otherwise widen the type list | M1 |
| `DeterministicMath`: every form of the `math` functions (`CompilerRuntime.MATH_FUNCTIONS`) and `isFinite(F)Z` | the math library (LANGUAGE.md 14.3); `x.isFinite()` through a helper rather than `Float.isFinite`, to keep JDK classes off the list (`x.isNaN()` is `x != x`, no call) | M1 |
| `I32Cell`, `F32Cell`, `BoolCell`, `StringCell`: `get` and `set` of the value's type (`I32Cell.get()I`, `I32Cell.set(I)V`...) | module and global variables (5.2) | M2 |
| `DeterministicRandom.nextI32(I)I`, `nextF32()F`, `rangeI32(II)I`, `rangeF32(FF)F` | `random` (LANGUAGE.md 14.5) | M2 |
| `Linkage.callSite(Lookup, String, MethodType, int)CallSite` (bootstrap only) | host function calls (5.5) | M2 |
| `Strings.equalsNullable(String, String)Z`       | `==` on `string?` (LANGUAGE.md 6.3)                          | M3        |
| `ReferenceCell.get()Object`, `set(Object)V`     | module and global variables of Java class, nullable and opaque types (5.2) | M3 |
| `JavaBoundary.trap(Exception)Exception`         | the handler of every Java call (5.6)                         | M3        |
| `JavaBoundary.checkReturned(Object)V`           | results and field reads declared non-null (3.5)              | M3        |
| `JavaBoundary.messageOf(Exception)String`       | the `string` error of a mapped exception (3.5)               | M3        |
| `ExceptionMapping.matches(Exception)Z`          | the handler of a call with mapped exceptions (3.5)           | M3        |
| `JavaConversions.fromLong(J)I`, `toShort(I)S`, `toByte(I)B`, `toChar(I)C` | the checked conversions of LANGUAGE.md 10.5 | M3 |
| `MethodHandle.invokeExact` (any descriptor)     | calling a function value's VM-owned target (signature-polymorphic) | M6  |
| `Object.<init>()V`                              | constructors of generated adapter classes (5.5), added by the milestone that first generates them | M6+ |
| each public method of the runtime support library that generated code calls (`Linkage.entry`, `VmServices.print`, `IntegerArithmetic.divide`, `TextForms.of`, `Strings.concat`, …) | the language's own semantics | M0+ |

In milestone 0 the list holds exactly what M0's code uses: the types `Object`, `String`, `MethodHandles$Lookup` and
`Class` (bootstrap descriptors only) and the support classes `Linkage`, `VmServices`, `TextForms`, `IntegerArithmetic`
and `Strings`; the members `Linkage.entry` (bootstrap only), `VmServices.print`, the three `TextForms.of`,
`IntegerArithmetic.divide` and `remainder`, `Strings.concat` and `String.equals`. Milestone 1 adds the support class
`DeterministicMath` and the members of the M1 rows above. Milestone 2 adds the bootstrap-only types `MethodType` and
`CallSite`, the support classes `I32Cell`, `F32Cell`, `BoolCell`, `StringCell` and `DeterministicRandom` (all in
`be.imgn.script.internal.runtime.support`), and the members of the M2 rows above. Milestone 3 adds the type
`Exception`, the verifier-only `Throwable`, the support classes `ReferenceCell`, `JavaBoundary`, `JavaConversions` and
`ExceptionMapping` (the type of the exception-mapping linkage constants, 5.2), and the members of the M3 rows above;
it generates no adapter class, so `Object.<init>` is not listed. The other rows are added by the milestones that need
them.
Every addition to the list is a reviewed change to `CompilerRuntime` and to this table. Scripts can never obtain a
`Class`, `Lookup` or `MethodHandle`, and can never name any class of this list unless the host also declared it.

**Enforcement test:** the script test runner audits every class it compiles (`SandboxAudit.violations(classBytes,
JavaClasses)`, against the engine the class was compiled for), walking its constant pool, bootstrap methods, own
declarations and code with the Class-File API: every class entry must be the class itself, a declared class, a
boundary type or a listed type (or an array of one); every field, method and interface-method reference must be a
listed member or a visible member of a declared class; every descriptor (in name-and-type, method-type, method-handle
and dynamic-constant entries, and in bootstrap methods and their arguments) may mention only the class itself,
declared classes, boundary types, listed types and primitives; `Lookup`, `Class`, `MethodType` and `CallSite` may
appear only in bootstrap method descriptors. A generated class must have `Object` as its superclass and implement no
interface, and may declare no field, static initialiser or native method: it inherits nothing and holds no state. So a
field reference whose owner is the class itself, or a reference to an own method that the class does not declare, is
rejected, since either could only resolve to an inherited member.

*(M3)* For the declared classes, `JavaMemberAudit` holds the visible members by owner, name, descriptor and kind of
reference (`Methodref`, `InterfaceMethodref`, `Fieldref`), and checks that a member reference names a declared class
that **declares** that visible member, with its exact name and descriptor, invoked the right way: `invokestatic` for
a static method (with the interface flag when its owner is an interface), `invokeinterface` for an instance method of
an interface, `invokevirtual` for one of a class, `invokespecial` only for a constructor (checked by owner and
descriptor: the verifier already ties it to an object of that class created by `new`), `get`/`put` of the right
staticness, and `putfield`/`putstatic` only for a writable field. `new` may only name a declared class with a visible
constructor, so no script code can trigger a boundary type's static initialiser, and every exception-table entry
must catch `java/lang/Exception`, the only type generated code catches. The audit also rejects the instructions the
compiler never emits and that could reach state outside the class: `monitorenter` and `monitorexit` (a script could
otherwise hold the lock of a host object), every array load and the array stores of primitives, `arraylength`,
`newarray`, `multianewarray`, and `anewarray` of another type than `String` (the interpolation array). It cannot tell
an `aastore` into the `String` array the class created from one into a host-owned reference array the script holds
as an opaque value without a data-flow analysis, so `aastore` stays allowed.

The audit checks each handler's catch type, not what the handler does: a hand-built class could catch a `ScriptTrap`
thrown by a nested call and go on, which compiled code never does (its handlers rethrow a trap, and a trap type cannot
be mapped). **Milestone 8** closes this gap together with its budget and limit traps (5.7), which must not be
swallowed either: it checks the shape of every handler (each one rethrows a trap it catches), and the data flow of
`aastore` with it. Until then, the gap matters only for hand-built class files, which the engine never loads: it
loads only the classes its own compiler emits.

The audit concerns the code scripts compile to, not what the Java code they call throws: an `Error` a Java method
throws is not converted to a trap and reaches the host as it is (5.6). Milestone 8 revisits this with its fault hooks.

A generated adapter implementing a host functional interface (5.5) will require that interface to be declared on the
engine, so it is checked like any declared class. The adversarial scripts of `java/sandbox/` (M3) try to escape
through every hole of milestone 3 design 9.3 and expect a compile error each, and `SandboxAuditTest` rejects
hand-built class files with each kind of forbidden reference. The unit class loader's filter (5.3) is a second,
class-level line of defence.

### 5.5 Calls *(M1, M2, M3, M6)*

- Within a module: `invokestatic` of the module class's own methods (direct, inlinable).
- Across modules (M6): `invokedynamic` linked to a `MutableCallSite` owned by the VM for that function, like the call
  sites of exported functions below. Hot reload retargets the call site; until then the JIT inlines through it as a
  constant.
- Calls of function values (M6): see 5.12.
- Calls of declared Java methods and constructors (M3): the JVM instruction Java code would use (`invokevirtual`,
  `invokeinterface`, `invokestatic`, `new` and `invokespecial`), on the member of the declaring declared class
  (3.5), so the JIT inlines Java code into scripts as into Java; no reflection, method handle or boxing.

**Host functions (M2).** Each host function has a call site whose type is its script signature in JVM types: a
`MutableCallSite` owned by the VM for a function the VM defines, a `ConstantCallSite` owned by the engine and shared
by its VMs for one the engine defines. A script call compiles to an `invokedynamic` of that type, named after the
function's path, whose bootstrap `Linkage.callSite` returns the linkage entry, the call site itself; several call
instructions of a unit share it. The JIT inlines through a `MutableCallSite` as through a constant until it is
retargeted, and through a `ConstantCallSite` always. A redefinition with the same signature retargets the VM's call
site (`setTarget`), so running and future calls of every unit use the new implementation from their next call. The
call site's target is the implementation adapted to the script semantics by `HostCallAdapter`: an exception becomes a
trap (5.6) through `MethodHandles.catchException`, and a `null` returned for a `String` or a declared class (M3) traps
through a check folded over the result (`filterReturnValue` of `foldArguments(identity, check)`, which adds no
downcast, so its forms depend only on the erased
shape). Arguments and results are never boxed. The implementation is a `MethodHandle`, or an instance of
a host functional interface (section 2) whose method's handle, from `MethodHandles.publicLookup()`, is bound to the
instance.

**Shape pre-linking.** The first execution of an `invokedynamic` whose call site has a method type of a new erased
**shape** (`(ILjava/lang/Object;)I`, say) makes the JDK spin and initialise hidden `LambdaForm` classes at the depth
where it runs, which a script may reach deep in a recursion (5.6). So when a host function is defined, on a VM or an
engine builder, at the host's depth, `HostCallShapes` links its shape once per process: it generates a tiny **linker
unit**, `script.$linker`, whose two methods execute `invokedynamic` instructions of that shape through the same
bootstrap and the same adapters as a script call, one method against `MutableCallSite`s and one against
`ConstantCallSite`s (HotSpot links the two kinds with different forms), each with one target that returns normally and
one that throws. The JDK caches the forms by shape, so script code that links the shape later spins nothing. A
process-wide set records the shapes linked; there are as many as distinct erased host-function signatures, a small
number. The linker is verified and audited like any unit in tests. A shape whose types include declared classes (M3) is
linked by its erased form, with `Object` in their place, so the linker never names a host class and needs no engine
loader; `WarmUpCoverageTest` checks that a host function of a declared class, first called deep in a recursion after
one of the same erased shape was defined, initialises no class.

**Calls from the host into scripts (M2).** Only the exported functions of installed modules can be called. At
installation each exported function gets a VM-owned `MutableCallSite` targeting its method, which M7 retargets on
reload, so the host never names a module class and old classes can unload. `vm.function(module, function,
FunctionalInterface.class)` returns an implementation of a host functional interface whose method calls the function
with primitives unboxed: `MethodHandleProxies.asInterfaceInstance` over the call site's dynamic invoker wrapped as a
host entry (5.6), with its result dropped if the interface's method returns `void`; otherwise the interface's method
type must equal the function's. `vm.call(module, function, arguments...)` is the boxing convenience: it binds the
arguments to the invoker, adapted with `asSpreader` and `asType`, and calls it through a `Supplier` proxy built per
call; repeated calls should use `vm.function`. A call through a proxy costs about 3.1 ns, against 0.6 ns for a direct
Java call (milestone 2 benchmarks). The first call of a proxy of a new method type may spin `LambdaForm`s at its
depth; the `Vm.function` Javadoc tells hosts not to create or first call one deep in a script's recursion.

*(M3)* Nullness is not in a JVM type, so the compiler returns each exported function's parameter names and script
types (`CompilationResult.exportedFunctions()`), and the VM keeps them with its call site. `vm.call` checks each
boxed argument against its type (section 2), and the entry point of `vm.function` filters each `string` or class
parameter of a non-null type with a null check (`filterArguments`), which throws a `NullPointerException` naming the
argument, the function and the module before script code runs; the JVM already guarantees the class of a non-null
argument, since the proxy's method takes the declared class.

Generated adapter classes, one per (interface, function type) in their own unit loader, would save the proxy's few
nanoseconds; they need the host's interface to be a declared class of the engine (5.4), and M9's
performance pass decides on them with numbers. A function value passed to a Java functional interface (M6) would use
the same kind of adapter.

### 5.6 Traps *(M0 minimal, M1, M2, M3, M8)*

A trap is a `ScriptTrap` (a `RuntimeException`) with a `TrapKind`, a message, the module at fault, a script stack trace
and an optional Java cause. Generated code raises traps through the runtime support library, whose helpers throw
them. The script stack trace is computed from the Java stack trace by keeping the frames whose class loader name marks
a unit loader (5.3) and mapping them to module, function and line through the `SourceFile` and `LineNumberTable`
attributes; a snippet's frames name `<snippet>` as module and function, and a module's `$initialize` and `$init$`
methods `<module initialiser>`. Integer division and remainder compile to calls of small runtime helpers
(`IntegerArithmetic.divide(int, int)`) that test for zero and trap before dividing; the JIT inlines them, the trap is
precise, and the JVM's own `ArithmeticException` never occurs. `Strings.substring` checks its bounds the same way and
traps with `index out of bounds` (M1), and `DeterministicRandom` its arguments, trapping with `invalid argument` (M2).

**Host entries (M2).** Every way the host enters script code goes through one **host entry** wrapper
(`HostEntry.wrap`): a module initialiser, a typed entry point (`Vm.function`), a boxed call (`Vm.call`), a snippet
handle and `Vm.evaluate`. It is built from `MethodHandles` combinators (`catchException`), so no Java code catches the
error it handles, and it is where M8 will reset per-call bookkeeping (budgets, iteration counts). A `ScriptTrap` passes
through it unchanged. A host function that calls back into the VM makes a nested entry; nested entries share nothing
in M2.

**Call-depth fallback (M1).** Until M8 counts call depth (5.7), a `StackOverflowError` raised by script code is caught
by the host entry, after the stack has unwound, and becomes a `call depth exceeded` trap (`CallDepth.trap`) whose
cause is the error. The trap copies its cause's Java stack trace, so its script stack trace is the overflow's; the JVM
keeps at most 1024 frames of it by default, so the outermost frames of a deep recursion may be missing. The fallback
has two weaknesses that M8's counted limit removes: the depth at which recursion traps depends on the thread's stack
size and on whether frames are interpreted or compiled, so it differs between machines; and the overflow can strike
inside host code a script calls (the `PrintSink`, a host function), leaving host state half-updated. M8's limit must
therefore be on by default and leave enough stack for host code.

**Host functions (M2).** A host function's call site target (5.5) is wrapped by `HostCallAdapter`: a
`java.lang.Exception` it throws becomes a `java exception` trap whose cause is the exception, and a `null` it returns
for a `String` or a declared class (M3) a `java returned null` trap, raised right after the call, so no `null` reaches
script code. A `ScriptTrap` it throws (a nested entry that trapped) passes through unchanged. JVM errors are not
caught. These traps are created in the handler, while the script frames that called the host function are still on the
stack, and take **their own** stack trace, so the innermost script frame is the calling line and the module at fault
the caller's. The exception's own stack trace is not used: it can be empty (HotSpot throws preallocated exceptions
without a trace in hot code, `OmitStackTraceInFastThrow`, and exceptions can disable their trace) or belong elsewhere
(an exception created on another thread and rethrown). M3's Java calls produce the same traps (below). Only
`call depth exceeded` takes its cause's trace, because it is created at the host entry after the stack has unwound.

**Runtime warm-up (M1, M2, M3).** A `StackOverflowError` thrown while the JVM runs a class's static initialiser
marks that class as failed for the rest of the process. A hostile script could recurse to near the end of the
stack and then make the first call that initialises a class (a trap class, or the JDK's float formatting behind
`Float.toString`). So the runtime support classes have no static initialisers (a test reads their class files to
check it), and `RuntimeWarmUp` runs once per process, from the static initialiser of a holder class `WarmUp` that
the first `VmRuntime` triggers, before any script runs: it calls every support method generated code can reach on
every path (each `TextForms.of`, each `Strings` method on Latin-1 and UTF-16 strings, the `String` members of the
allowlist, each `DeterministicMath` function, the trapping paths of the division helpers and `substring`, `print`
through a `VmServices`, and the accessors of each cell class), and creates a trap of each kind, so that every class
behind them, the JDK's included, is initialised and linked; `sin`, `cos` and `tan` also run on a large angle, whose
reduction needs classes of its own. It then compiles a tiny module and installs it through a `VmRuntime` of its own,
as a VM installs any module; the module prints, calls a function, reads and writes a module variable of each type, and
traps, which links what only generated code reaches: the dynamic constants of the VM's services and of the cells (5.2),
whose bootstrap links method handles, the variables' initialiser methods, and script stack traces with frames. Since
M2 the module also reads and writes a global variable, draws from `random` and calls host functions (one that throws,
one that returns `null`, one redefined while the module runs); the warm-up then calls an exported function through a
typed entry point and a boxed call, and calls a snippet handle of each result shape and evaluates a snippet of each,
before and after redefinitions invalidate the snippets' switch point, so that both relink paths run. What the warm-up
cannot cover is done at the host's depth: a host function of a new call shape is pre-linked when it is defined (5.5),
and a snippet's class is initialised when it is installed, not at a handle's first call. What remains is documented on
`Vm` as the host's choice: compiling deep in a recursion (loading a module, evaluating a text no cache holds, a handle
relinking after a definition it used was retired), and the first call of a `vm.function` proxy of a new method type.
`RuntimeWarmUpTest` checks that every support method of the allowlist is called; `WarmUpCoverageTest` logs class
initialisation in a child JVM and checks that, after the warm-up, calling every support method with extreme arguments
(NaN, infinities, subnormals, huge angles, empty and UTF-16 strings, out-of-range indexes) and running an installed
module that prints, calls functions, traps and overflows the stack initialises no class; nor does running, deep in
a recursion, global variables, host functions of the warm-up's shapes and of new ones (VM and engine level, normal
and trapping), host functions that call back into the module and call snippet handles of each result shape across an
invalidation, and evaluations. A test in an interpreted-only child JVM finds the edge of the stack with calls that
skip the helpers, then calls a script function that traps and calls every helper (with a module variable and a host
function) from just above the edge downward, one depth at a time, so that the first call to reach the helpers runs them
at the edge; it then checks that the VM and a new VM still run every helper and trap normally.

*(M3)* Declared classes are initialised when the engine is built (5.15), on the host's thread. The warm-up's runtime
comes from a VM of an internal engine that declares `WarmUpTarget` and its nested exception `Refusal`, a small
class of the runtime support package (declared through the internal `declareRuntimeSupportClass`, which skips the
export check for that package only; the public `declareClass` rejects it), with mappings of a `string` error and of a
declared error. A module of Java calls constructs it, calls its instance and static methods, reads its
`static final` field, takes an `Ok` and an `Err` of each kind of mapping, and uses a `ReferenceCell` variable; its
exported functions, called with boxed calls, trap through an unmapped exception, an exception a mapped call does not
match, and a `null` result. The support methods of M3 run on every path (each `JavaConversions` method in and out of
range, `checkReturned`, `trap` with a trap and an exception, `messageOf` with and without a message, `matches`). The
module writes no field, since main code has no public non-final field (1.2); field instructions call no support code,
and `WarmUpCoverageTest` shows that construction, method calls, instance and static field reads, writes and compound
assignments, `if let` over a nullable `ReferenceCell` variable, each conversion form, both kinds of mapping and the
trapping paths (an unmapped exception, a `null` result, a conversion out of range, an exception a mapping does not
match), first run deep in a recursion, initialise no class. The Java module takes the first `newVm` of a process from
about 113 ms to 135 ms, and saves about 5 ms on the host's first module with Java calls (milestone 3 plan, amendment
59).

**Java boundary (M3).** Each call of a Java method or constructor is covered by its own exception-table entry emitted
in the generated code, catching `java.lang.Exception` (3.5); the catch is never written in Java (1.3). The handler of
an unmapped call is `JavaBoundary.trap(Exception)`, which returns the exception itself when it is a `ScriptTrap` (a
nested entry that trapped passes through unchanged) and otherwise a new `java exception` trap whose cause is the
exception, which the handler throws. The trap is created in the handler, inside the script method, while the script
frames are on the stack, so its script stack trace is taken there, like a host function's (above), and its innermost
frame is the line of the call. The handler of a mapped call (only as the scrutinee of an `if let`) first asks the
member's `ExceptionMapping` (a linkage constant, 5.2) whether the exception is mapped, `matches` testing
`isInstance` against the mapped classes, which may be undeclared, so generated code never names them; a mapped
exception becomes the `Err` arm, any other goes to the same trapping sequence. `ExceptionMapping` holds the classes
in an array, so `matches` uses no iterator class. A trap type can never be mapped: `mapException` rejects
`ScriptTrap` and its supertypes (`RuntimeException`, `Exception`), so `matches` is false for a trap and it passes
through. A value returned from Java, or read from a Java field, under a non-null declaration is checked right after
the instruction by `JavaBoundary.checkReturned`, so a `null` never travels into script code. Field instructions have
no handler: they cannot throw an `Exception`.

JVM errors (`Error`) are not caught: generated code catches only `Exception`, and `StackOverflowError` becomes
`call depth exceeded` only at the host entry, after the stack has unwound (above). So an `AssertionError` or
`OutOfMemoryError` a host method throws, or an `ExceptionInInitializerError` or `NoClassDefFoundError` from a host
class, reaches the host as it is, without a script stack or module attribution, and M8's fault counts will not see it.
Catching `Throwable` would turn errors the VM may not survive into script traps; trapping the errors that are not
`VirtualMachineError` or `LinkageError` would attribute more failures to modules, but some (an `AssertionError` of a
broken host invariant) are not the script's fault either, so M8 revisits it with its fault hooks. **Until M8**, a
hostile script can also recurse to near the end of the stack and then call a Java method whose code makes the first
use of a host class that is not declared (a helper of a declared class): a `StackOverflowError` in its static
initialiser breaks that class for the rest of the process. Declared classes are initialised when the engine is built
for that reason (5.15), but their dependencies cannot all be found; M8's counted depth, which keeps a margin for host
code, removes the problem.

**Nested entries (M2, M3, M6).** Java code called by a script may call back into the VM (a host function, M2, a method
of a declared class, M3, or a script function passed as a Java functional interface, M6). A `ScriptTrap` that crosses
a Java call on its way out is rethrown unchanged by the boundary handler, never wrapped as a `java exception` trap, so
it keeps its kind and module. A trap ends every script frame up to the Java code that called into the VM; if that Java
code does not catch it (it is a `RuntimeException`), it continues through the enclosing script call, which ends too, up
to the outermost host call. From M8, nested entries share the VM's execution budget, call depth count and transaction;
per-call bookkeeping is reset when the outermost entry unwinds. A Java exception mapped to `Result<T, E>` has as `E`
the first declared class on the superclass chain of the mapped type that is a supertype of every type mapped for that
member, or else `string` (its message, or its class's simple name when it has none, from `JavaBoundary.messageOf`,
whose own handler traps if the host's `getMessage()` throws).

**State after a trap.** The VM stays consistent: every runtime structure finishes or undoes its own operation before
a trap can be thrown, and per-call bookkeeping (iteration counts, 4.3; call depth) is reset when the call unwinds.

**Transactional calls (M8)** must cost nothing when not used. Plan of record: a unit is compiled in a second, *logging*
variant on first transactional use, in which every write to a cell or collection records the old value in the VM's undo
log; a transactional call enters through the logging variants of the functions it reaches (they call each other's
logging variants), and ordinary calls never execute a logging write. Writes made by Java code (to Java objects or
host-owned arrays) are not undone. A `SwitchPoint` guard is rejected: starting a transaction would invalidate it and
deoptimise every unit, and it cannot be reset. M8 measures the variant approach against a plain VM-field branch and
records the numbers.

### 5.7 Resource limits *(M8)*

Counters live in the VM's runtime services object (a constant in generated code). The execution budget is decremented at
function entry and at loop back-edges and trapped at zero; call depth is incremented at entry and decremented at exit,
with a default limit low enough (decided and measured in M8, in the order of a few hundred frames) to stay well inside a
default thread stack, and `StackOverflowError` mapped to the same trap as a fallback (5.6). Allocation is charged at the
runtime library's allocation points, which are the **only** places script code creates strings or collection storage:
`Strings` (concatenation, interpolation, `substring`, `trim`) and `TextForms` (the text forms of numbers and `bool`
that `print`, `string(...)` and interpolation use). String concatenation and interpolation go through these helpers
(`Strings.concat`, `Strings.interpolate`), which check the result length against the cap before allocating, never
through `String.concat` or `StringConcatFactory` emitted directly. The math library is not allocation-free:
`StrictMath.sin`, behind `math.sin`, allocates 32 bytes per call for its argument reduction (measured by M1's
benchmarks), so M8 must count or avoid such allocations in `DeterministicMath`. The VM-size cap applies to the size
of the state the VM holds, not to what was ever allocated: each
cell and each collection's storage keeps the accounted size of its current content, and a write that replaces a value
subtracts the old size and adds the new one, so the VM's total follows its live state. Shared copy-on-write storage is
counted once per holder, so the total may overestimate, never underestimate, the size of a save. An engine setting
decides whether the instrumentation is compiled in at all; values are set per VM and per call. M8 measures the cost with
the benchmark.

### 5.8 Modules, global scope, attribution *(M2, M6)*

Each module has its own namespace and its own cells. The VM's global scope (LANGUAGE.md 11.1) holds, in M2, the
definitions the host makes, on the VM or on its engine, under dotted paths whose proper prefixes are namespaces;
`GlobalPaths` checks a path's syntax and `DefinitionTable` the conflicts between definitions and namespaces. Name lookup
goes through local scopes, the module's top-level names, then the global scope, so a module's own name hides a global
silently. M6 adds imports, resolved at compile time against a definitions snapshot of the VM (5.11), between the module
and the global scope (an import cycle is a load error); and modules publishing into the global scope with `export
global`: such definitions carry their defining module, which the VM uses for attribution (inspection, trap reporting,
timing, fault counts), and replacing one owned by another module requires a host permission.

### 5.9 Incremental definition and redefinition *(M2)*

The host defines global variables, read-only variables, constants and host functions on a VM, and constants and host
functions on an engine builder, at any time, even from a host function while scripts run. Every global definition is
an immutable **definition record** (`DefinitionRecord`): its path, its **signature** (the sealed `Signature`, which is
also its kind: a variable's type and read-only flag, a constant's type and value, a function's parameter and return
types) and an **identity** token, a plain object new for each definition. The VM-side state of a VM's definition (its
cell or call site, the modules that depend on it, whether it is retired) is a `GlobalEntry`, used only on the VM's
thread; a `GlobalVariable` handle wraps it.

Compiled code records the signatures of the definitions it depends on (3.3). Installing a module registers it as a
**dependant** of each of them, before its initialiser runs (5.11). Defining a path that is already defined:

| Situation                                                    | Outcome                                                        |
|--------------------------------------------------------------|----------------------------------------------------------------|
| the existing definition is the engine's                      | `IllegalStateException`                                        |
| same signature: a variable                                   | the definition and its cell are kept; the value is set to the new initial value; handles stay valid |
| same signature: a constant (same value)                      | nothing changes                                                |
| same signature: a function                                   | its call site is retargeted to the new implementation; running and future calls of every unit use it from the next call |
| another signature, and an installed or installing module depends on it | `IllegalStateException` naming the modules; nothing changes |
| another signature, no module depends on it                  | the old definition is **retired** (its `GlobalVariable` handles refuse every use, snippets that used it are relinked, 5.10) and the new one takes the path |
| the path conflicts with a namespace                          | `IllegalStateException`                                        |

So installed module code never sees a definition change type, and a compatible redefinition invalidates nothing. An
`f32` constant's value compares by `Float.floatToIntBits` (`Float.equals`), so every NaN is one value and `-0.0`
differs from `0.0`. Snippets never block a redefinition; they are compiled again at their next use instead.

The VM keeps its global definitions in **definition order**: a new path is added at the end, a compatible
redefinition keeps the definition's place, and a retiring redefinition removes the old definition and adds the new one
at the end. That is the order snapshots, inspection (M9) and the save format (M7, 5.13) see; no hash order is visible.

Replacing a definition together with its dependants, recompiled and installed in the same step, is hot reload with
state to carry over; M7 adds it on the same mechanism. Until then, a host that must change a signature that modules
use creates a new VM.

### 5.10 Snippets *(M2)*

A snippet (LANGUAGE.md 11.2) is compiled in the global scope against the VM's definitions, with an expected result
(`ExpectedResult`: a type, the unit type for `void`, or any), into a unit of its own: a class `script.$snippet` with
one public static method `$snippet` returning the result's JVM type, defined in its own unit loader `script:<snippet>`
and initialised when it is installed (5.3). Snippets in a module's scope, seeing its private names, need access to
another unit's cells and private functions, which M6 builds for imports; the console path of M9 adds them.

**Caches.** Two caches, both keyed by the snippet's text and expected result (`SnippetKey`), both evicting the least
recently used entry beyond the engine's `snippetCacheCapacity` (default 1024):

- **Engine: compiled snippets** (`EngineSnippetCache`, thread-safe, shared by every VM of the engine and by
  `Engine.compileSnippet`). An entry holds only what compilation produced: class bytes, linkage list, dependencies
  with their signatures, warnings. A lookup for a VM returns a variant whose dependency signatures all equal that VM's
  current ones; since different VMs may give a name different types, a key keeps up to four variants, the oldest
  replaced first.
- **VM: installed snippets** (`VmSnippetCache`, per VM): the installed unit, its method handle, and the definition
  record of each of its dependencies (constants and the VM's other definitions alike) when it was installed. An entry
  is valid only while each of those records is still the current definition of its path: validity is decided by
  **identity**, not signature, since a variable redefined from `i32` to `f32` and back has a new cell that a snippet
  linked to the old one must not use.

`vm.snippet(text, ...)` and `vm.evaluate(text)` look in the VM cache, then in the engine cache (installing the
bytes), and compile only when both miss; a snippet that fails to compile is not cached, so its errors are reported
each time. An installed snippet keeps the boxed host entry `evaluate` calls once it has built it, so evaluating a
cached text is a lookup and one interface call.

**Handles.** A handle from `vm.snippet` is a proxy over a host entry (5.6) around a **snippet slot** (`SnippetSlot`):
a `MutableCallSite` whose target is the installed snippet's method guarded by the VM's **redefinition switch point**.
The VM holds one `SwitchPoint`; every retiring redefinition (5.9) invalidates it and replaces it with a new one, and
nothing else does. While it is valid, a call goes straight to the method: the JIT treats a valid switch point as a
constant. After an invalidation, the next call takes the fallback, which **relinks** the slot: to the same method under
the new switch point if none of the snippet's definitions was retired, otherwise to a current version of the snippet
from the VM cache, the engine cache or a new compilation. A compilation that fails throws the `CompilationException`
from the call and leaves the slot as it was, so the next call tries again. So a handle stays usable for the life of
the VM, and **a call of a handle may compile**; a host that calls handles deep in a recursion precompiles with
`engine.compileSnippet` after changing definitions, so that relinking only installs. A `SwitchPoint` was rejected for
transactions (5.6) because a transaction would invalidate it at every use; retiring redefinitions are rare host
events, so deoptimising snippet code then costs nothing that matters, and the common path pays nothing.

**Unloading.** An installed snippet is reachable only from the VM cache and the slots of the handles that target it,
and slots relink away from invalidated snippets. When the VM cache evicts it and no handle targets it, its loader,
class and linkage table are collected: evaluating thousands of distinct one-off conditions keeps at most
`snippetCacheCapacity` snippet classes alive, plus those the host still holds handles to.

**Cold cost.** Milestone 2 measured a new dialogue condition at about 80 µs (median) to compile, define and run once
the JIT has compiled the compiler, and about 1 ms for the first one in a fresh JVM; a cached handle costs 0.7 ns more
than the same condition in Java (milestone 2 benchmarks). M9 decides from these numbers whether a direct evaluator is
needed (brief).

### 5.11 Threading, snapshots and installation *(M2)*

A VM is confined to one thread at a time, and does not check which. The engine is thread-safe: `Engine.compile` and
`Engine.compileSnippet` run on any thread, concurrently with each other and with the VMs, against a **definitions
snapshot** (`VmDefinitions`, from `vm.definitions()`). The compiler is stateless apart from each compilation's own
objects; the engine's snippet cache is the one shared mutable structure, and it synchronises.

**Snapshots.** The VM's `DefinitionTable` maps each path to its immutable record, in definition order (5.9), and counts
the definitions under each namespace. It is an insertion-ordered map that the VM copies on the first change after a
snapshot was taken (copy-on-write); a snapshot is a view of the current maps. So a snapshot is taken in constant time,
holds only immutable records (safe to hand to another thread), and pins no cell or host implementation however long
it is kept. A VM's table starts by sharing the engine's maps, never copying its records. Only `vm.definitions()` takes
a snapshot: `vm.load` and the snippet methods of `Vm` compile on the VM's thread, synchronously, against the live
definitions, which cannot change during a compilation since the compiler calls no host code. A snapshot of another
engine's VM is rejected (`IllegalArgumentException`): the engine's own definitions are not recorded as dependencies,
so they would be folded or linked into code meant for another engine.

**Installation.** `vm.install(compiledModule)` validates before changing anything: the module was compiled by this
VM's engine (`IllegalArgumentException`), no module of its name is installed or installing (`IllegalStateException`),
and every dependency's path has a current definition with the same signature; otherwise a
`DefinitionsChangedException` (an `IllegalStateException`) names the first changed definition, in dependency order
(`global 'gold' changed from 'i32' to 'f32' since the module was compiled`), so that the host compiles again against
a new snapshot. Definitions added since the snapshot do not matter, since no dependency is negative (5.1). Snippets
compiled off-thread are validated the same way by `vm.snippet(compiledSnippet, ...)`. Then installation (`VmRuntime`):

1. creates the module's cells, resolves its linkage list, defines its class in a new unit loader, and creates the call
   sites of its exported functions; this runs no script or host code and changes no VM state, so if it fails (a JVM
   error such as a `StackOverflowError` when `vm.load` is called from a host function deep in a recursion), nothing
   needs undoing;
2. **reserves** the module's name: the module is *installing*, and the name counts as taken;
3. **registers** the module as a dependant of each definition it depends on, so that an incompatible redefinition of
   one of them is rejected from now on (5.9);
4. runs its initialiser through a host entry (5.6);
5. marks the module *installed*: its functions are now callable from the host.

Steps 2 to 5 run under a `try`/`finally` that undoes the reservation and the registrations on every abnormal exit
from them, a trap or any other throwable, so the *installing* state never outlives the call. The reservation and
the registration matter because the initialiser may call host functions, which may load modules or define globals: a
nested load of the same name is rejected, and so is a nested incompatible redefinition of a global the module uses.

### 5.12 Function values, events, coroutines *(M6, M10)*

**Function values are VM data, not generated objects.** A function value is an instance of the runtime library's
final class `FunctionValue`, holding a reference to a VM-owned **function slot** and its captured values in
runtime-owned storage (an `int[]`, a `float[]` and an `Object[]`, each present only if needed). The function slot,
one per function identity in the VM, holds the current target: a `MethodHandle` of exact type `(FunctionValue,
parameter scalars...) result` that reads the captures and calls the compiled body. A call compiles to: load the
slot's target from the value, then `MethodHandle.invokeExact` with the exact scalarised descriptor, so primitives are
never boxed. Hot reload replaces slot targets; no function value refers to a generated class, so old units unload.
A function value that never escapes the expression that creates it is not created at all: the lowering step inlines
it or passes its captures as extra arguments (no allocation). Passing a function value to a Java functional interface
(M6) uses an adapter holding the `FunctionValue`: a proxy, or a generated class once those exist (5.5).

**Identity.** A named function's identity is its module and name. An anonymous function's identity is its module, the
path of enclosing functions (named functions and, for a lambda inside a lambda, the enclosing lambdas' identities), its
ordinal among the lambdas of that function, and a structural fingerprint: its parameter types, the names and types of
its captures, and a hash of its body's syntax tree. When a saved or reloaded function value is bound to the current
code: an exact identity match binds; otherwise, if exactly one lambda in the same enclosing function has the same
parameter and capture signature, it binds to that one and the VM reports the substitution to the host; otherwise binding
fails with an error naming the function, unless a host migration hook supplies a replacement or removes the value. A
named function whose signature changed fails the same way.

**Events.** Declared handlers (`on`) are code, registered at install and replaced on reload or restore; dynamic
subscriptions are `Subscription` values holding a function value, stored in per-event lists ordered by registration.

**Coroutines (M10).** Coroutines are lowered to state machines: a coroutine's locals live in a VM-owned frame object
(runtime storage for its scalars), a resume method switches on the state index, and `wait` saves the state and
returns, which makes a suspended coroutine ordinary saveable VM data. A suspended coroutine records the body
fingerprint of its `coroutine fn`; if the current code's fingerprint differs on reload or restore, resuming it is
refused with an error unless a host hook decides (cancel, restart, or migrate).

### 5.13 Serialization and hot reload *(M7)*

**Code is not saved.** The host installs the current modules into a fresh VM with `vm.restore(save, modules)` (or
reloads a module in a live VM), and the saved state is matched against them by name and type with the same
schema-evolution rules hot reload uses. Restoring or reloading never runs a module's top-level statements again
(LANGUAGE.md 2): each module variable's initialiser is compiled as its own method, and only the initialisers of
variables that are new (absent from the save, or added by the reload) run. Removals and type changes are errors unless
a host migration hook handles them; function values and coroutines bind as in 5.12. Declared event handlers come from
the current code; dynamic subscriptions, stored function values, the random generator and suspended coroutines come
from the save. A restored VM therefore continues exactly like one that was never saved.

**Format.** Little-endian, a magic number and a format version; VM-level tables in a fixed order (modules in
installation order, each module's variables in declaration order, global bindings in definition order, then
subscriptions, coroutines and the random generator); collections in their language order (insertion order for maps);
each distinct Java object written once and referred to by index, so that identity (`==`) between Java references
survives a save and load (the index is assigned in write order, never from identity hash codes); no Java class names
(codecs are registered by name on the engine), every length bounded by the remaining input. Golden files pin each format
version.

### 5.14 Determinism

- `f32` arithmetic is Java `float` arithmetic, which is strict IEEE 754 since Java 17.
- Math functions use `StrictMath` (fdlibm), computed in `double` and rounded to `float`; their precision is pinned by
  a test against a high-precision `BigDecimal` reference and by a golden table of exact result bits.
- Text forms use `Integer.toString` and `Float.toString`, both specified exactly.
- String operations work on UTF-16 code units only (ordering is `String.compareTo`). There is no case mapping: the
  JDK's case mappings follow the Unicode version of the running Java release, which changes between releases
  (LANGUAGE.md 6.5).
- NaN bits are never observable: comparisons treat every NaN alike, the text form is `NaN`, and no operation converts
  a float to its bits. Different arithmetic paths may produce NaNs with different bits on different JVMs, so the save
  format (M7) must write every NaN in one canonical form for saves to be byte-identical across machines.
- No hash-ordered iteration is visible to scripts: maps iterate in insertion order; string hashing uses the specified
  `String.hashCode`.
- The VM's random generator (M2) is a small, specified algorithm implemented in the runtime library
  (`DeterministicRandom`), whose state is part of the saved VM (M7). `java.util.Random` and the `java.util.random`
  algorithms are not used: their bounded methods are not specified to stay the same across releases, and their state
  cannot be read or restored. The generator is **PCG32** (PCG-XSH-RR with a 64-bit state):
  - state: a 64-bit integer; increment `INC = 1442695040888963407` (PCG's default stream);
  - **next**: `old = state; state = old * 6364136223846793005 + INC` (mod 2⁶⁴); the output is
    `rotateRight((int) (((old >>> 18) ^ old) >>> 27), (int) (old >>> 59))`;
  - **seed(s)**: `state = 0; next(); state += s; next();` (the reference `pcg32_srandom_r` on `INC`'s stream); a new
    VM is seeded with `0`;
  - **bounded(b)** for an unsigned bound `b` in `1..2³²−1` (Lemire's method): `m = unsigned(next()) * b` (64-bit); if
    `low32(m) < b`, let `t = (2³² − b) mod b` and, while `low32(m) < t`, draw again; the result is `high32(m)`;
  - `nextI32(bound) = bounded(bound)`; `nextF32() = (next() >>> 8) * 2⁻²⁴`; `rangeI32(min, max)` is `next()` when the
    range covers all 2³² values, else `min + bounded(max − min + 1)`; `rangeF32(min, max)` is
    `min(min + (max - min) * nextF32(), max)` in `float` arithmetic.

  Scripts draw through `random` (LANGUAGE.md 14.5), which traps with `invalid argument` outside each function's
  domain, and the host through `VmRandom`, which throws `IllegalArgumentException` instead; both use the same object,
  a linkage entry of the units that use `random` (5.2). `DeterministicRandomTest` checks the outputs against a
  transcription of the C reference (itself checked against PCG's published demo output) and pins each method's
  results in a golden table.
- Nothing observable depends on identity hash codes, wall-clock time or thread scheduling.

### 5.15 Declared Java classes *(M3)*

The host makes a Java class usable by scripts with `Engine.Builder.declareClass` (section 2). A declared class is an
**engine-level definition** of the kind *class* at a one-segment path of the global scope, its script name (the
simple name unless `name` sets another), so it conflicts with the builder's constants, functions and namespaces as any
engine definition does (`IllegalStateException`), a VM cannot define at its path, and it is never a dependency of
compiled code (5.1). The definition is recorded by `declareClass` itself, so the order of definitions is the order of
the builder's calls. A class name is a type, follows `new`, and is the receiver of the class's static members; as a
value receiver it follows the ordinary lookup, so a local of that name hides the static members (LANGUAGE.md 10.1).

**Declaration checks.** `declareClass` throws `IllegalArgumentException`, saying why, unless the class:

- is a public class, interface, enum or record, top level or nested in public classes (a non-static inner class's
  constructors take the outer instance first, as in reflection);
- is not an array, a primitive, `void`, `String`, a boxed primitive class, `Object` (which would make `wait`,
  `notify` and the identity `hashCode` and `toString` members of every class) or a forbidden type (below);
- is in a package exported to the unit loaders' unnamed modules (5.3), unless it is the warm-up's own class;
- has a script name that is an identifier, not a keyword, not a predeclared name (`java.util.List` must be renamed)
  and not the name of another declared class, and is not declared twice.

The `ClassDeclaration` is valid only during the configuration call (`IllegalStateException` afterwards). Members are
named by their Java name, `"new"` naming the constructors; a name covers every overload, and a field and methods of
that name. `expose` narrows the class to the members named (calls add up), `hide` removes members and wins over
`expose`; the `Member` forms name one field, method or constructor exactly, a method together with its overrides.
Naming a member the class does not have as a public member, a `Member` of another class, an option with no element,
a `nullable` or `nonNull` name that is not a public method or field (constructor results are never `null`), or a name
both nullable and non-null is an `IllegalArgumentException`, so a typo cannot silently expose or keep a member.

**The class model.** The visible members depend on the whole set of declared classes, so `build()` computes them, with
all reflection, into the immutable `JavaClasses` table (`internal.java`), shared by the engine's VMs and read by the
compiler on any thread; compilation never calls into host classes. A member is **visible** on a declared class `C`
when:

1. it is public, not synthetic and not a bridge method;
2. it is declared by a declared class: `C` itself, or a declared supertype `D` on which it is visible by `D`'s own
   declaration (a member only an undeclared class declares, `Object` included, is not visible, even if `C` inherits
   it; so are the public methods inherited from a package-private superclass, whose visibility bridges are
   synthetic);
3. its erased signature mentions no forbidden type;
4. `C`'s declaration does not hide it, and names it if it uses `expose`;
5. no parameter, and for a writable field not its type, is an unsafe erased type (below), unless both `C`'s
   declaration and that of the class declaring it allow erased parameters (this decides what `C`'s own type
   shows; see "Unsafe erased types").

A method overridden along the declared classes is one member (same name and erased parameter types); its result is
the most specific one, from the nearest declaring class on a tie (`C`, its superclass chain, then its interfaces).
Static members are visible only on the class that declares them, and constructors only on concrete classes. A field
is visible through `C` only if it is the one Java finds from `C` (JVMS 5.4.3.2): a field of that name that `C` or a
nearer class declares, of any access, visible or not, shadows it, as `c.x` names it in Java. A `Member` given to
`hide`, `expose` or `mapException` names a method and its overrides in `C`, parameter types compared after
substituting the type arguments `C` gives the supertype (`Handler.handle(Object)` names `handle(Hero)` through a
class implementing `Handler<Hero>`, even when `C` inherits `handle(Hero)` from a class that is not generic); a bridge
javac added names the methods it calls. An exposed or mapped `Member` that scripts cannot see through `C` fails
`build()`; a hidden one does not, since hiding a member that is invisible anyway does no harm.
`hide` and `expose` narrow what scripts can name through that class's type; they are not a boundary on the object: a
member `C` hides but a declared supertype exposes is reachable through a value of the supertype, and dispatch runs
`C`'s implementation, as in Java. Members and overloads are kept sorted by name and descriptor (the result type last),
so the choice of a member, and every diagnostic, is the same whatever order reflection returns them in. Subtyping
between declared classes is `isAssignableFrom`: the Java hierarchy restricted to declared classes, interfaces
included.

**Forbidden types.** A member whose erased signature mentions one of these, or an array of one, is never visible, and
declaring one is rejected: `Class`, `ClassLoader` and its subclasses, `Module`, `ModuleLayer`, `Package`,
`StackWalker` and its nested types, and every type of `java.lang.reflect`, `java.lang.invoke`, `java.lang.constant`
and `java.lang.runtime`, the types that lead to reflection, class loading or method handles. So `getClass()` is never
visible. Everything else is the host's choice: declaring `System` exposes `System.exit`, as the host asked.

**Unsafe erased types.** Generic members are seen after erasure, which is sound for results but not for inputs:
`List.add(E)` erases to `add(Object)`, through which a script could put a `string` into the host's `List<Monster>`,
for the host to fail later outside the trap model. A parameter's generic type is unsafe when it mentions a type
variable of the member's class or of an enclosing class; when it is or contains a parameterized type with a type
argument other than an unbounded `?` (reflection cannot tell `? extends Object` from `?`), or a generic array of one;
when it is a type variable of the method that also appears in another parameter or in the result; or when it
mentions a type variable whose bounds, followed transitively through other type variables, are unsafe by these rules
(`<T extends List<Monster>>`, or the recursive `<T extends Comparable<T>>`; `<T extends Number>` stays safe). A
method or constructor with an unsafe parameter is not visible, and a field of an unsafe type is read-only. Results are
never unsafe. `allowErasedParameters()` opts a class in, for every value scripts see as that class: a script can widen
an instance of a declared subclass to it (`let box: Box = stringBox;`) and use the erased members there, so the host
accepts heap pollution for the whole hierarchy. Rule 5 only decides what the subclass's own type shows.

**Undeclared and inaccessible types.** A visible member may mention a class that is not declared. As a result or field
type, it is seen as its **nearest declared supertype**: the first declared class on its superclass chain, else the
first declared interface found breadth first, starting with the interfaces the class and then each of its
superclasses name (nearest class first, each in declaration order), then their superinterfaces; failing that, it is
**opaque** (`OpaqueType`), with no members (LANGUAGE.md 10.2). Arrays are always opaque. As a parameter type, it
accepts every script value whose Java class is assignable to it, so a field is read with the result mapping and
written with the parameter mapping. The engine's **boundary types** (5.4) are the undeclared classes so mentioned,
the element types of arrays, never `String`. A boundary type must be **accessible** to the unit loaders: public, its
package exported to the probe module (5.3), for an array its element type; otherwise generated code naming it would
fail with an `IllegalAccessError`. An inaccessible result type is seen as its nearest declared supertype, or else as
the nearest accessible class on its superclass chain (opaque), ending at `Object`; it is not a boundary type, though
it stays in the member's descriptor, after which the emitter casts (3.5). A member with a parameter of an inaccessible
type is not visible, and a field of one is read-only.

**Nullness.** Each reference type of a visible member is non-null or nullable: a declaration override
(`nullable`, `nonNull`) of the result or field type wins, that of the class the member is seen through winning over
that of the class declaring it; else a JSpecify type-use annotation, `@Nullable` or `@NonNull`; else the null-marked
scope: non-null inside `@NullMarked` (on the member, the class, an enclosing class, the package or the module, the
nearest of `@NullMarked` and `@NullUnmarked` winning) or when the declaring class's declaration says `nullMarked()`,
nullable otherwise. An unannotated type variable in null-marked code is nullable as a result or field type and
non-null as a parameter; enum constants are non-null. Annotations are recognised by their type's name, so a JSpecify
loaded by another loader (a mod's) is recognised too, and read through `getAnnotated...` at `build()`, which sees an
annotation only if its class can be loaded from the declared class's loader: without JSpecify at run time every type
counts as unannotated, and `nullMarked()` and the overrides state nullness. A non-null result or field read is checked
(3.5); values going into Java need no check, since only nullable parameters accept `null`.

**Exception mappings.** `mapException(name, type)` maps the exception type and its subclasses for every overload of
that name (`"new"` for constructors), `mapException(Member, type)` for one; mappings add up. `declareClass` rejects a
mapping of `ScriptTrap` or one of its supertypes (`RuntimeException`, `Exception`), since a trap must always pass
through a Java call unchanged, and a mapping by name when an overload returns a Java `long`, `double`, `short`, `byte`
or `char` (whose value can be neither bound nor converted inside a `Result`; the host maps the other overloads by
`Member`). `build()` rejects (`IllegalStateException`) a mapping that names no visible method or constructor. The
mappings of a member seen through `C` are the union of `C`'s and those of the classes declaring it. Each mapped member
has an `ExceptionMappingInfo` (the mapped classes and the error type, LANGUAGE.md 10.7), from which the runtime builds
the `ExceptionMapping` its linkage constant holds (5.2).

**Initialisation and collisions.** `build()` initialises every declared class (`Class.forName(name, true, loader)`) on
the host's thread and at its depth, so that a hostile script cannot make the first use of one near the end of the
stack, where a `StackOverflowError` in its static initialiser would break it for the rest of the process (5.6); a
failing initialiser makes `build()` throw the JVM's error. Boundary types are not initialised: scripts can neither
construct them nor reach their static members, so only host code triggers their initialisation. `build()` also throws
`IllegalStateException` when two classes that scripts can reach, declared or boundary, or one of them and a runtime
class, have the same binary name but are different `Class` objects (5.3).

**Host definitions.** Once declared, a class can type the host's global variables (`T`, `T?`), host functions, host
interfaces and snippet results (section 2), on a builder only after the class's own `declareClass`. Constants stay
`i32`, `f32`, `bool` and `string`, since a constant is folded into the bytes.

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
