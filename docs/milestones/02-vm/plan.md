# Milestone 2: The VM — implementation plan

Based on the approved [design](design.md) (section numbers below refer to it). Package names are relative to
`be.imgn.script`. Every new package, main and test, gets a `package-info.java` with `@NullMarked`.

Each step is a vertical slice through every stage it touches, ends with `./mvnw -B verify` and
`./mvnw -B -Pfast javadoc:javadoc` green, and is one commit on the branch `milestone-2` with a message saying what now
works. The script suite stays complete at every step: a diagnostic code or trap kind is added to its enum,
`docs/DIAGNOSTICS.md` (codes) and a script test in the same step, so `ScriptSuiteCoverageTest` passes after each one.
Existing tests whose meaning changes are updated in the step that changes them, never to make a failure go away: each
change follows from the design. Every support method generated code can call is added to `RuntimeWarmUp` in the step
that adds it to `CompilerRuntime` (`RuntimeWarmUpTest` enforces it).

## Diagnostic codes and messages

| Code  | Message template | Design | Step |
|-------|------------------|--------|------|
| E0224 | retired: moved to "Retired codes" in DIAGNOSTICS.md, removed from `DiagnosticCode` | 2.1 | 2 |
| E0216 | unchanged template; new use for `let` module variables (`a 'let' variable`) | 2.1 | 2 |
| E0225 | unchanged template; new use for module variables | 2.1 | 2 |
| E0230 | unchanged template `'%s' has no member '%s'`; the receiver is a namespace path for namespaces | 3.1 | 3 |
| E0231 | unchanged template `'%s' is %s, not a value`; `a namespace` for global namespaces | 3.1 | 3 |
| E0237 | no longer reported for `random` (step 6) | 8.1 | 6 |
| E0239 | `'%s' is used before its initialiser runs (through the call of '%s')` | 2.2 | 2 |
| E0240 | `cannot assign to '%s' because it is read-only` | 3.2 | 3 |
| E0241 | `the snippet must produce a value of type '%s' but produces '%s'` | 6.1 | 7 |
| E0242 | `the snippet must produce a value of type '%s' but produces no value` | 6.1 | 7 |

## Trap kinds

Appended to `TrapKind`, in this order, each with Javadoc and `@since 0.1.0`:

| Kind                 | Description            | Step |
|----------------------|------------------------|------|
| `JAVA_EXCEPTION`     | `java exception`       | 4    |
| `JAVA_RETURNED_NULL` | `java returned null`   | 4    |
| `INVALID_ARGUMENT`   | `invalid argument`     | 6    |

## Step 1. Engine, VM and compiled modules (API skeleton)

Renames and API scaffolding that later steps fill in; no language change.

- **Rename** `internal.semantics.ScriptType` to `internal.semantics.Type` (every use, main, test and benchmarks), in a
  commit of its own before the rest of the step, so the diff of the step stays readable (design 1.2). Two commits are
  allowed for this step.
- **`ScriptType`** (public, new): a final class with private constructor, constants `I32`, `F32`, `BOOL`, `STRING`,
  `VOID`, `name()` (`i32`, ..., `void` for `VOID`), `toString()` = `name()`, value equality (identity suffices for M2:
  only the constants exist; document that later factories return equal instances for equal types). Internal mapping
  helpers live in a new internal class `internal.runtime.HostTypes`: `ScriptType` ↔ `internal.semantics.Type`,
  `ScriptType` ↔ JVM `Class` (`int.class`...), and `Class` → `ScriptType` (rejecting boxed classes and every other
  class with `IllegalArgumentException` naming the class). Since `ScriptType` constructors are private, the mapping
  uses the constants only.
- **`Engine.builder()`** and `Engine.Builder` with `snippetCacheCapacity(int)` (positive, default 1024) and `build()`.
  `Engine.create()` is `builder().build()`. The engine keeps the capacity; nothing uses it until step 7.
- **`CompiledModule`** (public, new): final class wrapping an internal `CompilationResult` and its engine;
  `moduleName()`, `sourceName()`, `warnings()` (sorted, unmodifiable). Package-private constructor; internal code
  reaches it through `ApiAccess` (extend the factory, as for `ScriptTrap`).
- **`VmDefinitions`** (public, new): final class, opaque; holds the engine and (from step 3) the definition table.
  `toString()` shows the number of definitions.
- **`DefinitionsChangedException`** (public, new): extends `IllegalStateException`, `definitionName()`, package-private
  constructor reached through `ApiAccess`, `serialVersionUID`.
- **Sorted diagnostics** (design 11.2): `CompilationResult` keeps report order internally; a new
  `internal.compiler.DiagnosticOrder.sorted(List<Diagnostic>)` sorts by start offset, stable. `CompilationException`
  and `CompiledModule.warnings()` use it.
- **`Engine.compile(Source, VmDefinitions)`**: checks the snapshot's engine (`IllegalArgumentException` for a foreign
  one), derives and validates the module name as `Vm.load` does, compiles, throws `CompilationException` (sorted) on
  errors, returns a `CompiledModule`.
- **`Vm`**: `load(Source)` now returns the `CompiledModule`; new `definitions()` and `install(CompiledModule)`.
  `install` checks the engine (`IllegalArgumentException`) and the name (`IllegalStateException`, installed or
  installing), then installs. `Vm` keeps a reference to its `Engine`.
- **`VmRuntime`** is restructured around the installation sequence of design 2.5 (create the unit, reserve, register
  (empty until step 3), run the initialiser through the host entry, mark installed; `try`/`finally` undoing the
  reservation). The module table maps names to an internal `InstalledModule` record (name, loader, state
  `INSTALLING`/`INSTALLED`).
- **Host entry** (design 5.3): a new internal class `internal.runtime.HostEntry` with
  `static MethodHandle wrap(MethodHandle target)` (the `catchException(StackOverflowError)` combinator now in
  `VmRuntime.exportedFunction`) and `static void runInitializer(...)` (moved from `ModuleInstaller`). Both existing
  call sites use it.

**Tests.** `EngineTest` (new): builder defaults and argument checks; `compile` against a foreign snapshot;
`CompiledModule` installable into a second VM of the same engine, rejected by another engine's VM. `VmTest`: `load`
returns warnings in source order (a module with two warnings reported out of order by the stages, for example W0001 in a
function and W0002 earlier at top level); `install` of an already installed name; diagnostics of a
`CompilationException` sorted. `ScriptTypeTest`: names and the `Class` mapping, boxed classes rejected. A test that a
`StackOverflowError` raised while the unit is defined (simulated with an internal hook taking a failing class definer,
not by recursing) leaves the name free.

## Step 2. Module variables

### Syntax

- `Parser`: a top-level `let`/`var` is parsed as a `Statement.VariableDeclaration` at the top level (the M1 check that
  reported E0224 moves out of the parser if it lives there; find where E0224 is reported and remove it). `export`
  before `let`/`var` stays E0108.

### Semantics

- New symbol `ModuleVariableSymbol(name, type, mutable, declarationSpan)` added to `Symbol`'s `permits`.
- `Checker`: top-level variable declarations are declared in the module scope in source order *while* binding
  top-level items (functions see all of them: declare every module variable's symbol before binding function bodies,
  with its type resolved from the annotation or, if there is none, from binding the initialiser in top-level order;
  since initialisers can only refer to earlier top-level names, bind top-level items in order as M1 does, but declare
  each variable symbol up front with a *pending* type that the initialiser fixes, and bind function bodies after all
  top-level items). The plan of record: (1) declare functions; (2) declare and fold top-level constants; (3) bind
  top-level statements and variable initialisers in source order, declaring each variable after its initialiser;
  (4) bind function bodies. This changes M1's interleaved order of functions and top-level statements: diagnostics are
  sorted at the API (step 1), and the script suite compares them as a multiset, so no expectation changes. Record the
  reordering as plan amendment if an implementer finds a problem.
- A use in top-level code before the declaration is E0225 (same check as constants: `context.currentFunction() == null`
  and the use's start before the declaration's end).
- Assignment: `AssignmentBinder` accepts a `var` module variable; a `let` one is E0216 `a 'let' variable`.
- Bound tree: `BoundExpression.ModuleVariableRead(ModuleVariableSymbol, span)`; `BoundStatement.ModuleVariableStore`
  (the declaration's initialisation and assignments) with the symbol, value and span; compound assignment to a module
  variable lowers like a local's.
- **Initialisation check** (design 2.2): new class `semantics.InitialisationOrder` run after binding. It builds, from
  the bound functions, the direct-use set of module variables and the callees of each function (a small
  `BoundTreeVisitor`-style walk; reuse `codegen.BoundTreeWalker` only if it lives in a shared package, otherwise write a
  semantics-side walker), computes transitive sets with memoised depth-first search (Tarjan's strongly connected
  components, or iterate to a fixpoint: a module has at most a few thousand functions, a fixpoint over sets is fine;
  choose the simpler and document its cost), then walks top-level items in order reporting E0239 at each call whose
  callee's set contains a variable not yet declared (the variable declared by the current declaration counts as not
  yet declared in its own initialiser). One report per (call, variable), variables in declaration order.
- `BoundModule` gains `variables` (the module variable symbols in declaration order) and the variable initialisers'
  bound expressions, or keeps them as statements: the lowering needs each initialiser separately (`$init$name`).
  Choose a representation in which lowering can emit `$init$name` and the store at the declaration's place.

### Runtime support

- New support classes `I32Cell`, `F32Cell`, `BoolCell`, `StringCell` in `internal.runtime.support`: final, one private
  field, `get()`/`set(...)`, no static initialiser, `StringCell` starts with `""`. Added to `CompilerRuntime` (types and
  the eight members) and `RuntimeWarmUp`.
- **Linkage list**: new internal `internal.compiler.LinkageRequest` (sealed: `Services`, `ModuleVariable(name, Type)`;
  later steps add kinds) and a `Linkage list` in `CompilationResult` (ordered; index = position). The emitter assigns
  indices in order of first use through a new `codegen.LinkageTable` builder; `RuntimeReferences.loadVmServices` uses
  it (services keep index 0 if the unit uses `print`; otherwise no services entry is needed: decide, and keep bytes
  deterministic). At install, `VmRuntime` resolves each request to an object (services; a new cell per module
  variable) and hands the list to `ScriptClassLoader` as today.

### Lowering and code generation

- Lowering keeps module variable reads and stores as nodes; compound assignment to a module variable becomes read,
  operation, store.
- `ModuleClassEmitter`: one `private static` method `$init$<name>` per module variable returning the initialiser's
  value (no parameters); the initialiser part calls it and stores into the cell at the declaration's place.
  `ScriptStacks` maps `$init$...` frames to `<module initialiser>` (the method-name check becomes "starts with `$init`",
  which covers `$initialize` and its parts: check that no other generated name starts with `$init`).
- Reads: `ldc` of a `DynamicConstantDesc` named after the variable, bootstrap `Linkage.entry`, type the cell class,
  index from the linkage table, then `invokevirtual <Cell>.get`. Writes: `ldc`, value, `invokevirtual <Cell>.set`. Add
  a `LineNumberTable` entry as for local stores.
- `ModuleSizeCheck`: count each `$init$` method (its estimated code and pool entries: name, descriptor, method ref) and
  each linkage constant (a dynamic constant, its name-and-type and its bootstrap specifier).

### Tests

Scripts in `modulevariables/` (one behaviour per file): read and write from functions; `let` immutable (E0216);
inference and annotations; state persists across calls (a function called twice increments a counter); used before
declaration in top-level code (E0225); used before initialiser through a call (E0239), through a chain of calls,
through mutual recursion, in its own initialiser, and a call on a path that never runs (still E0239); a module variable
shadowed by a local; same name as a function (E0214); a trap in an initialiser of a variable shows
`<module initialiser>` at the right line; `export var` (E0108); compound assignment; string variable starting as the
initialiser's value. `variables/topLevelLetIsModuleVariable` replaces the E0224 tests (move E0224 to Retired codes).
Update the suite README (remove the note on top-level variables). Java: `EmitterTest` (a read is `ldc` + `invokevirtual`,
`$init$` methods exist and are private, `LocalVariableTable` unaffected); `CheckerTest` for `InitialisationOrder`
(fixpoint on a cycle); `VmTest`: a trap in an initialiser leaves no module and a second load succeeds with fresh
cells; the class verifies and passes the audit; `ModuleSizeCheckTest` with many module variables.

## Step 3. Global variables, constants and namespaces

### Runtime: definitions

- New internal package `internal.vm` (or classes in `internal.runtime`; prefer a new package for the VM's definition
  management): `DefinitionRecord` (record: path, kind enum `VARIABLE`/`READ_ONLY_VARIABLE`/`CONSTANT`/`FUNCTION`,
  `Signature`, identity token `Object`), `Signature` (sealed: `VariableSignature(Type, readOnly)`,
  `ConstantSignature(Type, ConstantValue)`, `FunctionSignature(List<Type>, Type)`; equality by value, `f32` constants
  by `Float.floatToIntBits`), `DefinitionTable` (insertion-ordered, copy-on-write after a snapshot: `snapshot()`
  returns an immutable view and marks the table shared; the next change copies; namespace checks on insert),
  `GlobalState` (VM thread only: per path the cell, the call site (step 4), the dependants (module names), the handles).
- `Vm.defineVariable`, `defineReadOnlyVariable`, `defineConstant`, `variable`: argument checks (path syntax with a
  `GlobalPaths.validate` helper: segments identifiers, not keywords, not `_`, first segment not predeclared; type
  token valid for variables (not `VOID`); value of the exact boxed class; string constants at most 65535 modified UTF-8
  bytes, reusing `syntax.ModifiedUtf8`), then the redefinition table of design 4.1 (step 4 adds functions and engine
  definitions). An incompatible redefinition retires the old record (handles fail, `GlobalState` entry replaced, the
  VM's switch point is invalidated from step 7: leave a single method `retire(record)` that step 7 extends).
- **`GlobalVariable`** (public): wraps the VM-side state (cell, record); checks retirement on every call
  (`IllegalStateException` naming the path), type on typed accessors (`IllegalStateException`), value class on `set`
  (`IllegalArgumentException`).
- `VmDefinitions` holds the definition table snapshot; `Vm.definitions()` takes it.

### Semantics

- The checker receives a `GlobalScope` view (an interface over the definition table: `lookup(path)` → record or
  `null`, `isNamespace(path)`), passed through `Compiler.compile(source, moduleName, globalScope)` and the
  `BindingContext`.
- Name lookup order (design 3.1): local scopes, module scope, then the global scope, then predeclared names. A name that
  is a global namespace binds to a namespace placeholder that only member access accepts; `MemberResolver` extends a
  namespace path segment by segment (a new small class `GlobalPathResolver` keeps `MemberResolver` within the
  complexity limits). Errors: E0231 (`a namespace`) when a namespace is used as a value, E0230 with the namespace path
  for an unknown member, E0201 for an unknown first segment.
- Global variables bind to `GlobalVariableRead(record, span)` / `GlobalVariableStore(record, value, span)`; constants
  fold to literals (and are constant expressions, usable in `const`); a read-only global as an assignment target is
  E0240 with the path.
- **Places**: `Parser` accepts `name { "." name } assignment-operator expression ;` (design 3.2); a dotted place that
  resolves to anything but a global variable is E0107 (only a variable can be assigned) or E0240/E0216 as fits.
- **Dependencies**: the binding context records each resolved global record (positive dependency, first use order) in
  a `Dependencies` list carried by `CompilationResult` (path + signature).

### Linkage and code

- `LinkageRequest.GlobalVariable(path, VariableSignature)`; resolution at install looks up the VM's cell for the path.
- Install (`VmRuntime`): validation of design 7.3 point 3 (`DefinitionsChangedException` naming the first changed
  dependency in dependency order, with the message of 7.3), registration as dependant before the initialiser (removed
  in the `finally` on failure).
- Redefinition with dependants: `IllegalStateException` naming the modules (installed or installing).

### Test suite

- `TestScriptParser`: `setup` directives `variable`, `readonly`, `constant` (design 12.1), parsed into a new
  `TestScript.SetupStep` in section order; a literal parser for `VALUE` reusing the lexer (lex the value as script
  text, accept exactly one literal token, optionally a `-` before a number). Malformed directives are test errors.
- `StandardTestHost` performs setup steps in order before the following section (through the public `Vm` API, so the
  host uses the code a game uses; the runtime it installs into is the `Vm`'s).
- Scripts in `globals/`: read a variable; assign it from a module and read it from another; read-only assignment (E0240);
  a constant in arithmetic and in a `const` initialiser; a namespaced variable (`character.current.MOD`); a namespace
  used as a value (E0231); unknown member of a namespace (E0230); module name hides a global; dotted assignment;
  compatible redefinition between two modules (a variable's value reset by redefining with the same type, observed by
  the second module).

### Java tests

`GlobalDefinitionsTest`: each row of design 4.1 for variables and constants (functions in step 4); namespace conflicts
both ways; path validation; handles (typed accessors, wrong type, retirement); definition order after compatible and
incompatible redefinitions; snapshot copy-on-write (a snapshot unchanged after later definitions); install validation:
a module compiled against a snapshot installs after unrelated definitions, fails with `DefinitionsChangedException`
after its dependency changed type, and the exception names the first changed dependency; a redefinition rejected while
a module depends on it, and (with a host function from step 4, so this test is added in step 4) a redefinition from
inside an initialiser rejected.

## Step 4. Host functions and engine-level definitions

- `Vm.defineFunction(path, MethodHandle)` and `(path, Class<F>, F)`; `Engine.Builder.defineConstant`,
  `defineFunction` (both forms). Host interface rules (design 1.2) in a new internal `HostInterfaces` class: public,
  not sealed, an interface, exactly one abstract method per JLS 9.8 (ignore abstract methods matching a public `Object`
  method by name and parameter types), package exported unconditionally (`Module.isExported(packageName)`; any package
  of an unnamed module); method handle via `MethodHandles.publicLookup().unreflect(method)` bound to the instance; types
  mapped exactly with `HostTypes`.
- **Call sites**: `GlobalState` keeps one `MutableCallSite` per VM host function (type = script signature in JVM types);
  engine-level functions get a `ConstantCallSite` shared by every VM of the engine. Target = `HostCallAdapter.adapt(
  implementation, signature)`: `catchException(target, Exception.class, handler)` where the handler is a static method
  `HostCallAdapter.toTrap(Exception)` returning a `ScriptTrap` (a `ScriptTrap` itself returned unchanged, otherwise a new
  `JAVA_EXCEPTION` trap created with its own stack trace and the exception as cause), followed by
  `throwException`; for a `String` result, `filterReturnValue` with `HostCallAdapter.requireNonNullResult(String)`
  that throws a `JAVA_RETURNED_NULL` trap. `HostCallAdapter` is in `internal.runtime` (not support: generated code
  never names it).
- **`ScriptTrap`**: a third package-private constructor `ScriptTrap(TrapKind kind, Throwable cause, boolean
  ownStackTrace)`; `ApiAccess.Factory.newScriptTrapAtCaller(kind, cause)` uses it. The existing `(kind, cause)` keeps
  M1's behaviour for `CALL_DEPTH_EXCEEDED`.
- **Bootstrap**: `Linkage.callSite(Lookup, String, MethodType, int)` returns the linkage entry cast to `CallSite`
  (checking its type equals the requested one, `IllegalStateException` otherwise). Allowlist: the member (bootstrap only)
  and `CallSite`/`MethodType` in bootstrap descriptors. `LinkageRequest.GlobalFunction(path, FunctionSignature)`.
- **Semantics**: a call of a name or path resolving to a global function binds to `HostFunctionCall(record, arguments,
  span)` with the usual arity (E0204) and argument type (E0210) checks; a host function used as a value is E0207;
  a unit host function used as a value is E0213. Dependency recorded (VM-level only; engine-level records are marked
  so the checker skips them).
- **Code**: `invokedynamic` with name = the path (with `.` replaced by `$`, since `.` is not allowed in an
  unqualified name in the class file... check: `invokedynamic` names are unqualified names, which may not contain `.`,
  `;`, `[`, `/`; use the last segment or a sanitised form) and the signature's descriptor. Line entry at the call.
- **Shape pre-linking** (design 10.2): `HostCallShapes.ensureLinked(MethodType erased)`: a process-wide concurrent set;
  on a new shape, generate a linker unit with the Class-File API (class `script.$linker`, one static method that loads
  its parameters' default values and executes the `invokedynamic` of that shape against linkage entry 0, a throwaway
  `MutableCallSite` whose target is an adapted no-op of the same type), define it in a `ScriptClassLoader` named
  `script:<linker>`, and call the method once. Called by `defineFunction` (VM and builder) before the definition is
  added. The linker class is verified and audited in a test.
- **Redefinition** of functions per design 4.1 (same signature retargets with `setTarget`; engine-level ones are not
  redefinable); defining a VM-level path equal to an engine-level path is `IllegalStateException`; a VM starts with the
  engine's definitions in its table (marked engine-level, never copied out of the engine's own immutable list).
- **Test suite**: `setup: function FIXTURE [as PATH]` with the fixtures of design 12.1 in a `TestFixtures` class.
  Scripts in `hostfunctions/` (each fixture called; namespaced path; arity and type errors; a unit function used as a
  value; `log` used as a statement), and in `traps/` (`javaException`: `fail()`, the trap line is the call's;
  `javaReturnedNull`: `nullString()`).
- **Java tests**: `HostFunctionsTest`: both forms; rejected types (`long`, `Object`, boxed); host interfaces (package
  private, sealed, two abstract methods, `equals` redeclared accepted, generic `Supplier<String>` rejected); same-signature
  redefinition retargets (a module installed before sees the new implementation); incompatible redefinition with and
  without dependants; a redefinition from inside an initialiser rejected (from step 3); a nested load of the same module
  name from an initialiser rejected; a `JAVA_EXCEPTION` trap's script stack is the calling line even when the exception
  has no stack trace (`new RuntimeException("x", null, false, false)`); a `ScriptTrap` thrown by a host function passes
  through; engine-level definitions shared by two VMs and not redefinable; builder duplicates rejected; the linker unit
  verifies and passes the audit.

## Step 5. Host calls into scripts

- `Vm.function(moduleName, functionName, Class<F>)`: module installed (not installing), function exported (the module
  class's public static method of that name), interface per `HostInterfaces`, exact parameter types, return type equal
  or `void` (then `MethodHandles.dropReturn`); proxy over `HostEntry.wrap(exportedCallSite.dynamicInvoker())` adapted
  with `asType`. Exported functions get a `MutableCallSite` each at installation (design 5.1), stored in
  `InstalledModule`.
- `Vm.call(moduleName, functionName, Object...)`: exact boxed classes, arity; invokes through the same call site with
  `invokeWithArguments`; returns boxed or `null`.
- Remove `VmRuntime.exportedFunction`; migrate `ExportedFunctionTest` to the public API (rename `HostCallsTest`), the
  benchmark's `Scripts` helper to `vm.function`, and any other user.
- **Tests**: signature mismatch messages; `void` discarding a result; non-exported and unknown functions; a module still
  installing is not callable from a host function in its initialiser; stack overflow in a call becomes the trap;
  `call` boxing and errors.

## Step 6. The random generator

- `internal.runtime.support.DeterministicRandom`: PCG32 exactly as design 8.2, methods `seed(long)`, `nextI32(int)`,
  `nextF32()`, `rangeI32(int, int)`, `rangeF32(float, float)`, trapping with `INVALID_ARGUMENT` through `Traps`; no
  static initialiser; named constants for the multiplier and increment.
- **`VmRandom`** (public): the four methods plus `seed`, checking arguments and throwing `IllegalArgumentException`
  before delegating (so the host never gets a trap).
- `Vm.random()`; a new VM's generator is seeded with `0` (`seed(0)`, not a zero state).
- Semantics: `random` becomes available in `PredeclaredNames`; `BuiltinTable` gains the namespace `random` with the
  forms of design 8.1 (`range` with an `i32` and an `f32` form, E0238 on mismatch); calls compile to `ldc` of the
  generator's linkage entry (`LinkageRequest.Random`) and `invokevirtual`. Allowlist and warm-up (every path: rejection
  loop, traps, full-range `rangeI32`).
- Test suite: `setup: seed N`. Scripts in `random/`: deterministic sequences after a seed (values pinned), each trap,
  `range` forms, the default seed, `rollDie` fixture and script calls interleaving on one sequence; `names/` updated
  (`random` no longer E0237; its member list in E0230).
- Java: `DeterministicRandomTest` against reference outputs of `pcg32_srandom_r`/`pcg32_random_r` computed by an
  independent implementation in the test (straight transcription of the C reference, with `INC`'s stream); the
  rejection path of `bounded` exercised (a bound near 2³¹ with a seed known to redraw, found by search in the test);
  golden table of each method's first results for seeds 0, 1, 42 committed as a test resource.

## Step 7. Snippets

- **Syntax**: `Parser.parseSnippet(sourceText, tokens, diagnostics)` parses block contents up to the end of file into a
  `SnippetSyntax` (statements and optional trailing expression, same rules as a block body).
- **Semantics**: `Checker.checkSnippet(snippetSyntax, expectedResult, globalScope, diagnostics)` where expected is
  `Type` or "any"; binds as a block in a fresh scope under the global scope (no module scope; `currentFunction` null so
  `return` is E0219); checks the result per design 6.1 (E0241, E0242; the void case like a statement block).
- **Code**: `SnippetClassEmitter` (or a mode of `ModuleClassEmitter`): class `script.$snippet`, method
  `public static <type> $snippet()`, source file `<snippet>` (internal entry may pass another source name for tests);
  `ScriptStacks`: loader `script:<snippet>` frames give module `<snippet>` and method `$snippet` gives function
  `<snippet>`.
- **Compiler entry**: `Compiler.compileSnippet(source, expected, globalScope)` → `CompilationResult` (with linkage list
  and dependencies).
- **API**: `CompiledSnippet` (public); `Engine.compileSnippet` (two overloads; foreign snapshot rejected; stores in the
  engine cache); `Vm.snippet(String, Class<F>)`, `Vm.snippet(CompiledSnippet, Class<F>)`, `Vm.evaluate(String)`.
  Interface: no parameters, return type mapped exactly (`void` allowed).
- **Caches** (design 6.5): `internal.vm.EngineSnippetCache` (synchronised `LinkedHashMap` in access order; key record
  (text, expected); value: up to four variants, each with bytes, linkage list, dependencies with signatures, warnings);
  `internal.vm.VmSnippetCache` (per VM, access order; value: `InstalledSnippet` with loader, method handle, the
  definition records it linked against (identities)). Capacity from the engine builder.
- **Slots** (design 6.4): `SnippetSlot` with a `MutableCallSite` of type `()R`; target =
  `switchPoint.guardWithTest(installed, relink)` where `relink` is `foldArguments(exactInvoker(type),
  bound(slot::relinkTarget))`; `relinkTarget()` revalidates by identity, else looks up/compiles/installs, retargets,
  returns the new target. The VM's `SwitchPoint` is replaced in `retire(record)` (step 3's hook) after
  `SwitchPoint.invalidateAll`.
- **Test suite**: `// snippet: TYPE` sections (design 12.2) in `TestScriptParser`/`TestScript`; the host compiles them
  through `Compiler.compileSnippet` with the file's name and padding, installs through the internal runtime (no caches),
  invokes, prints the text form of the result. Scripts in `snippets/`: each result type, `any` with and without a
  value, statements and locals, assignment to a global, a call of a host function, `random` in a snippet, the
  dialogue condition of the brief, each error (E0241, E0242, `fn`, `return`), a trap in a snippet (module
  `<snippet>`: the runner's trap expectation checks the line only), and meaning after a redefinition (design 12.2's
  example).
- **Java tests** (`SnippetsTest`, `SnippetCacheTest`, `SnippetUnloadingTest`): design 13's snippet and unloading
  bullets. Unloading: `WeakReference` to a snippet loader (exposed for tests through a package-private accessor of the
  installed snippet), `System.gc()` in a bounded loop (up to about 5 seconds), as M0's unloading test does.

## Step 8. Warm-up coverage and module setup

- `RuntimeWarmUp`'s warm-up module (design 10.2): module variable, global variable read and write, host functions of the
  warm-up's own shapes (normal, throwing, returning `null`, retargeted), `random` on every path, a snippet handle called,
  invalidated and called again. The warm-up runs in `VmRuntime`'s static initialiser as today, with its own throwaway
  VM state.
- `WarmUpCoverageTest`/`ClassInitialisationProbe`: run these paths in the child JVM after the warm-up, plus a host
  function of a shape the warm-up does not use, defined before the script runs; assert no class initialised.
- `OverflowProbe`: extend its helper set with a host function call and a module variable access.
- `IsolatedLayerTest`: a module using globals, a host function, `random` and a snippet; host interfaces in a named
  test module that exports their package; an interface in a non-exported package rejected with the documented message.

## Step 9. Examples

- New Maven module `script-examples` (artifact `be.imgn.script:script-examples`), never published like the benchmarks
  (`maven.deploy.skip`, `maven.install.skip`, `gpg.skip`, excluded from the Central bundle in the parent's
  `central-publishing-maven-plugin` configuration, as `script-benchmarks` is), `errorprone.systemout.severity` `OFF`
  in this module only (DESIGN.md 1.2), added to the parent's modules.
- `be.imgn.script.examples.dialogue`: `DialogueExample` with `main` and a `run(PrintStream, long seed)` used by the test;
  a quest module and a dialogue tree (a Java record list or a small script-defined table loaded from resources
  `dialogue/*.script`), conditions as snippet handles (`BooleanSupplier`), `roll` defined with `vm.random()`,
  read-only globals for the current character; `README.md` in the module.
- `DialogueExampleTest`: runs with a fixed seed and compares the output with a committed expected file.

## Step 10. Benchmarks

`script-benchmarks`: `SnippetBenchmark` (cold in a warmed VM: a new text per invocation, `@BenchmarkMode(SingleShotTime)`
with many iterations; cold in a fresh JVM: `SingleShotTime`, one measurement per fork, several forks; cached handle;
`evaluate` of a cached text), `StateAccessBenchmark` (module variable loop, global variable loop, locals, Java field),
`HostFunctionBenchmark` (script calling a host function in a loop vs Java), `CallOverheadBenchmark` on `vm.function`.
Record results in `docs/milestones/02-vm/benchmarks.md` as M1 did (machine, JDK, command, time and allocation).

## Step 11. Documents and final check

- LANGUAGE.md, DESIGN.md per design 17; DIAGNOSTICS.md complete; README (status, the new API in the example);
  `script/src/test/scripts/README.md` (setup directives, snippet sections, fixtures).
- Javadoc of every new public type and method with `@since 0.1.0` and `@throws`.
- `./mvnw -B verify` and `./mvnw -B -Pfast javadoc:javadoc` from a clean checkout.

## Risks

- **Checker restructuring (step 2)** changes the order in which top-level code and functions are bound; reachability
  and the unreachable-code warnings of top-level code depend on that order. Mitigation: the M1 suite must stay green
  unchanged; the step reports any expectation it had to touch, with the reason.
- **Class-file names**: `invokedynamic` and dynamic-constant names must be unqualified names (no `.`); paths are
  sanitised (step 4) and tests cover dotted paths.
- **JPMS and proxies**: `MethodHandleProxies` with interfaces in named modules; covered by `IsolatedLayerTest` (step 8),
  but step 5 should already try a named-module interface in a unit test if feasible.
- **LambdaForm spinning** (design 10.2): if the linker unit does not remove all class initialisation at script depth,
  the coverage test shows it; the fallback is to document the residual and show that a `StackOverflowError` while
  linking yields a clean trap (record an amendment).
- **Unloading tests** depend on the GC; bounded waits, and assertions on "at most N live" rather than exact counts.
- **Checkstyle limits** (method length 60, complexity 12, 4 returns) in the binder and the VM classes: split by concern
  (`GlobalPathResolver`, `HostCallAdapter`, `HostInterfaces`, `InitialisationOrder`).
- **Spotless** splits `///` lines longer than about 116 columns: keep doc lines short.

## Amendments from the plan review, round 1

These amendments take precedence over the step text above.

1. **Names of linkage constants and call sites** (step 3, applies from step 2). Class-file member names may not contain
   `.`, `;`, `[`, `/`, `<` or `>` (`DynamicConstantDesc.ofNamed` and `DynamicCallSiteDesc.of` reject them). Every
   dynamic constant and `invokedynamic` takes as its name the script name with `.` replaced by `$`: a module variable
   `score` is `score`, a global `character.current.MOD` is `character$current$MOD`, a host function `dice.roll` is
   `dice$roll`, the services `services`, the generator `random`. Script identifiers never contain `$`, so the names stay
   readable and valid. Step 3 adds an `EmitterTest` case with a dotted global; step 4 one with a dotted function. The
   step-4 text "use the last segment or a sanitised form" is replaced by this rule.
2. **Module variables are declared up front** (step 2). The plan of record: (1) declare functions; (2) declare and fold
   top-level constants; (3) declare every module variable symbol, its type unresolved; (4) bind top-level statements and
   variable declarations in source order, fixing each variable's type when its declaration is bound (from the
   annotation or the initialiser; an erroneous initialiser gives the error type); (5) bind function bodies. A use in
   top-level code before the declaration finds the symbol and reports E0225; functions see every variable with its
   fixed type. Step 3 adds `globals/moduleVariableHidesGlobalBeforeDeclaration`: a forward use of a module variable named
   like a global is E0225, not the global.
3. **No `invokeWithArguments`** (steps 4, 5, 7). It throws `Throwable`, which the parent's `IllegalCatch` and
   `IllegalThrows` forbid handling. Every invocation from Java goes through a JDK interface proxy, as
   `ModuleInstaller` does: `Vm.call` adapts the call site's invoker with `asSpreader(Object[].class, arity)` and
   `asType(methodType(Object.class, Object[].class))` and calls it through a `Function<Object[], Object>` proxy (a unit
   result becomes `null` through `asType`); the linker unit's method is called through a `Runnable`; `Vm.evaluate` calls
   the installed snippet through a `Supplier<Object>` proxy of its handle adapted to `()Object`.
4. **Shape pre-linking covers both call-site kinds** (step 4, step 8). HotSpot links a `ConstantCallSite` and a
   `MutableCallSite` with different `LambdaForm`s. The linker unit has two methods per shape, one against a
   `MutableCallSite`, one against a `ConstantCallSite`, each run once; and it runs each against a target that returns
   normally and one that throws (the resulting `ScriptTrap` is caught by type in the linker's Java caller), so the
   adapters' exception path is linked too. The normal target of a `String`-returning shape returns `""`, never `null`.
   Step 8's coverage test adds an engine-level function of a shape the warm-up does not use.
5. **Access from tests to a `Vm`'s runtime** (steps 3, 7). `ApiAccess.Factory` gains `runtimeOf(Vm)`, returning the
   `VmRuntime`, which exposes the internal entry points the standard test host needs: installing a
   `CompilationResult` compiled with a section's name and padded text, the live global scope for `Compiler.compile`,
   and (step 7) installing and invoking a compiled snippet without the caches. `StandardTestHost` creates an `Engine`
   and a `Vm` through the public API, performs setup steps through the public API, and loads sections through
   `runtimeOf(vm)`.
6. **Only script functions are callable** (step 5). `Vm.function` and `Vm.call` reject a function name that is not an
   identifier (a `$`-prefixed generated name such as `$initialize` or `$init$score` among them) with
   `IllegalArgumentException`, before looking anything up; tests for both methods.
7. **Where the warm-up runs** (step 8, applies from step 2). The warm-up moves out of `VmRuntime`'s static initialiser
   into a holder class `internal.runtime.WarmUp` whose static initialiser runs `RuntimeWarmUp.run()`; `VmRuntime`'s
   constructor calls `WarmUp.ensureDone()` (an empty static method whose call triggers the holder's initialisation).
   The warm-up then builds an ordinary engine-less `VmRuntime` and installs its warm-up module through it: the nested
   `VmRuntime` constructor's `ensureDone()` returns at once, since the JVM lets the thread that is initialising a class
   use it. `CALL_DEPTH_TRAP` and the other statics of `VmRuntime` are then initialised before any warm-up code runs.
   `RuntimeWarmUp`'s Javadoc is updated (it no longer forbids installing through `VmRuntime`). Each step adds its new
   paths to the warm-up module as it adds them; step 8 adds the coverage tests.
8. **Concurrent compilation test** (step 3). `BackgroundCompilationTest`: eight threads compile the same set of modules
   (with globals) against one snapshot, while the VM thread defines unrelated globals; every result's class bytes equal
   those of a single-threaded compilation. Step 7 adds the same for `compileSnippet` with the shared engine cache.
9. **Non-trap failure in an initialiser** (step 4). A module depending on a global calls a host function that throws an
   `Error` (a test-only subclass); after the call fails, the module name is free and an incompatible redefinition of the
   global is accepted.
10. **`rollDie`** (steps 4, 6): the fixture is added in step 6 with the generator.
11. **Trap kind order**: `JAVA_EXCEPTION`, `JAVA_RETURNED_NULL`, `INVALID_ARGUMENT`, in the order of the steps; design
    1.2's list is updated to this order.
12. **E0230** keeps `'%s' has no member '%s'`; for a namespace the first argument is its path (`'character' has no
    member 'level'`). Design 3.1's quoted message is updated to match.
13. **`Linkage.callSite`'s messages** build strings with `String.concat`, never `+`: support classes may not contain
    `invokedynamic` (`RuntimeWarmUpTest`).
14. **Step 2 corrections.** The parser already accepts a top-level `let`/`var`; E0224 is reported in
    `StatementBinder.bindVariableDeclaration`, which step 2 changes, and `CheckerTest`'s E0224 case changes with it.
    Linkage indices: entries are numbered in order of first use in the unit's code, and the services entry exists only
    if the unit uses `print`.
15. **Engine definitions in a VM's table** (step 4). The engine's definition records are immutable and shared; each VM's
    table starts with entries pointing to them (marked engine-level), and copy-on-write copies only the map.
16. **Documents** (steps 9, 11). DESIGN.md 1.1's layout shows `script-examples/`, not `examples/`. The examples module
    excludes itself from the Central bundle in its own POM's `pluginManagement`, as `script-benchmarks` does.
17. **Missing tests** (steps 3, 7). Step 3: `vm.variable` of a namespace, a constant, a function (step 4) and an
    unknown path. Step 7: `vm.snippet(CompiledSnippet, ...)` with an interface whose return type differs from the
    compiled result type, and with an untyped compiled snippet, are rejected.

## Amendments from the plan review, round 2

18. **Snippet validity covers every dependency** (step 7). An installed snippet records the definition records of all
    its dependencies, constants and engine-excluded VM definitions alike, not only those in its linkage list; relinking
    checks each is still current. `SnippetsTest`: a handle using a VM constant returns the new result after the constant
    is redefined with another value.
19. **Where the VM's definition machinery lives** (steps 3, 4, 7, 8). `Vm` is a checking facade: argument checks and
    documentation only. The definition table, `GlobalState`, the redefinition rules, host function call sites, snippet
    slots, the switch point and the VM snippet cache live in `VmRuntime` and `internal.vm`. A `VmRuntime` is always
    created with an internal `EngineState` (the engine's definition records and its snippet cache, plus the cache
    capacity); `Engine` holds one. The warm-up (amendment 7) creates its own `EngineState` with no definitions and a
    small cache, so it runs the same code paths as a VM of a real engine.
20. **The sorted-warnings test** (step 1) uses a case M1 reports out of order: a lexer error after a checker error, or
    W0002 reported before an earlier W0001 (`fn f(x: i32) { let x = { while true {} 1 }; }`-style); the implementer
    confirms the case is out of report order before relying on it.
21. **Spans of E0241 and E0242** (step 7). E0241 is reported at the trailing expression. E0242 is reported at an empty
    span at the end of the snippet's text (after trailing whitespace is skipped backwards, so at the end of the last
    token). Test scripts give E0242 with `at line:column`. DIAGNOSTICS.md states both.
22. **Diagnostic caps in report order** (step 2). The caps keep the first 100 errors and warnings *in report order*;
    since stages report in their own order and the API sorts, the kept ones need not be the first in source order, and
    E0236 and W0003 appear where their spans sort. DIAGNOSTICS.md and DESIGN.md 3.6 say "in report order".
23. **Assignment to dotted places** (step 3), all reported by the binder:

    | Place resolves to              | Diagnostic                                   |
    |--------------------------------|----------------------------------------------|
    | a writable global variable     | (accepted)                                   |
    | a read-only global variable    | E0240                                        |
    | a global constant              | E0216 `a constant`                           |
    | a global function              | E0216 `a function`                           |
    | a namespace (global or `math`) | E0231 `a namespace`                          |
    | a member of a built-in (`math.pi`, `i32.max`) | E0216 `a constant`            |
    | an unknown name or member      | E0201 or E0230                               |

    The parser's E0107 stays for places that are not paths (`f() = 1`).
24. **Shape pre-linking wording** (amendment 4). The `ConstantCallSite` method has two `invokedynamic` instructions on
    two linkage entries (one constant call site whose target returns normally, one whose target throws); the
    `MutableCallSite` method likewise.
25. **Snippet invoker shapes** (step 8). The warm-up calls one snippet handle of each result shape (`()I`, `()F`, `()Z`,
    `()Ljava/lang/String;`, `()V`) and an `evaluate`. Proxies of `vm.function` for new shapes can still spin
    `LambdaForm`s at the depth of their first call: documented on `Vm.function` with the nested-entry advice of design
    3.3.
26. **Snippet size** (step 7). `ModuleSizeCheck` estimates a snippet's method like a function and reports E0209
    (`the snippet generates too much code`) at the snippet's start; a `CompilerLimitsTest` case.
27. **Setup directives in a file without module sections** (step 3). A `// setup:` line is allowed only before the
    first section's first line of code, or between sections; one inside a module's or snippet's code is a test error.
    For a file without `// module:` lines, setup lines must precede all code. The README says so.
28. **`IsolatedLayerTest` host interfaces** (step 8). Acceptance paths use JDK interfaces exported by `java.base`
    (`IntBinaryOperator`, `BooleanSupplier`, `Runnable`) and the `MethodHandle` form of `defineFunction`; only the
    rejection of an interface in a non-exported package defines a generated module at test time (Class-File API and a
    `ModuleFinder` over a temporary directory).

## Amendments during implementation

29. **`CompiledModule` has no `ApiAccess` factory method** (step 1). `Engine` creates compiled modules and `Vm` unwraps
    them, both in `be.imgn.script`, so internal code never needs to reach `CompiledModule`'s package-private members:
    `VmRuntime` installs the `CompilationResult` that `Vm` hands it. `ApiAccess.Factory` gains
    `newDefinitionsChangedException` and `runtimeOf(Vm)` (amendment 5) in step 1. A later step that needs internal access
    to a compiled module or snippet adds the method then.
30. **Module variables as implemented** (step 2).
    - `BoundTreeWalker` moves from `codegen` to `semantics` (public), so that `InitialisationOrder` (through a new
      `CallGraph`) and `ModuleSizeCheck` share one walker rather than two.
    - Module variable stores are a statement family of their own, `BoundStatement.ModuleVariableStore`
      (`ModuleVariableDeclaration`, `ModuleVariableAssignment`, `ModuleVariableCompoundAssignment`), mirroring the
      locals' `Store`; declarations stay top-level statements, so `BoundModule` gains no `variables` list: the emitter
      finds each declaration among the module's statements and emits its `$init$<name>` method.
    - A declaration whose initialiser cannot complete normally (`var x = { while true { } 1 };`) lowers, like a
      local's, to its initialiser inline in the module initialiser, and that variable gets no `$init$` method:
      nothing can follow the call, and a store after it would be dead code.
    - The transitive uses of each function are computed with Tarjan's strongly connected components over an explicit
      stack (time linear in functions and calls, plus one set union per call), not with a fixpoint, which is quadratic
      on long call chains.
    - `ScriptStacks` recognises initialiser methods by two explicit prefixes, `$initialize` and `$init$`, rather than
      by their common prefix `$init`.
    - `ClassInitialisationProbe`'s module (step 8) already reads and writes a module variable of each type, to check
      this step's warm-up.
    - Top-level constants are folded before module variables are declared (amendment 2). So that a constant's
      initialiser naming a module variable, declared before or after it, reports E0226 rather than E0201 (unknown
      name), the checker collects the names of the top-level variable declarations before folding the constants; a
      use of one of those names while folding is silent and makes the constant's binder report E0226.
31. **Global variables, constants and namespaces as implemented** (step 3).
    - `DefinitionRecord` has no kind enum: the sealed `Signature` is the kind (`VariableSignature` with its `readOnly`
      flag, `ConstantSignature`; step 4 adds `FunctionSignature`), so a kind and a signature can never disagree.
    - `ConstantSignature` holds the boxed value (`Integer`, `Float`, `Boolean` or `String`) rather than a
      `ConstantValue` type: `Float.equals` compares `floatToIntBits`, which is exactly the rule of design 3.4.
    - `GlobalScope` lives in `internal.vm`, next to the definition table it views, with `definitions()` (definition
      order) besides `lookup` and `isNamespace`, and a `GlobalScope.EMPTY` for tests; `semantics` depends on
      `internal.vm` for it. Per-definition state is a `GlobalEntry` (record, cell, dependants, retired flag); handles
      are not listed per path: a `GlobalVariable` wraps the entry, and retiring the entry retires every handle on it.
      `Cells` (cell creation and boxed access) moves from `VmRuntime` to `internal.vm`, and `PredeclaredNames` becomes
      public for `GlobalPaths`.
    - The bound tree holds the path and the `VariableSignature`, not the record: `GlobalVariableRead(path, signature,
      span)`, and a statement family `GlobalVariableStore` (`GlobalVariableAssignment`,
      `GlobalVariableCompoundAssignment`) mirroring the module variables' (amendment 30). `ModuleVariableEmitter`
      becomes `VariableEmitter`, emitting both kinds through one `RuntimeReferences.loadCell`.
    - Dependencies are ordered by the source position of their first use, not by the order the checker resolves them:
      the checker folds top-level constants first and binds function bodies last, so its order is not source order
      (design 4.2 assumed it was). The binding context keeps each path's earliest use and sorts on request.
    - Assignment to a member of a value, a case amendment 23 does not list, is reported by the binder: E0107 for a
      member that exists (`title.length = 2`), E0230 for one that does not. A function of a built-in namespace
      (`math.sqrt = 1.0`) is E0216 `a function`. The parser's E0107 covers every place that is not a path, including
      parenthesised ones (`(a).b = 1`).
    - `GlobalVariable.name()`, `type()`, `isReadOnly()` and `toString()` keep describing a retired handle's definition;
      every read or write of the value throws `IllegalStateException` (design 3.5's "every use" is read as every use of
      the value). `vm.variable` validates the path first, so an invalid one is `IllegalArgumentException` with the
      reason.
    - Test suite: setup steps are a top-level sealed `SetupStep` (`DefineVariable` with a `readOnly` flag,
      `DefineConstant`) parsed by a new `SetupDirectiveParser`, and each `ModuleSection` carries the steps performed
      before it, rather than a `TestScript.SetupStep` list. A step the VM rejects fails the test with a
      `TestScriptException` naming the directive's line and the VM's message. `TestScriptParserTest`'s
      `setupDirectivesDoNotExistYet` is replaced by tests of the directives and of their placement (amendment 27).
    - `RuntimeWarmUp`'s module also reads and writes a global variable (`game.level`), defined on the warm-up's own
      runtime, so that the first `ldc` of a global's cell runs during the warm-up.
32. **Host functions as implemented** (step 4).
    - The bound tree holds the path and the `FunctionSignature`, not the record, as for global variables (amendment
      31): `HostFunctionCall(path, signature, arguments, span)`, an `Invocation` whose type is the return type.
    - `HostCallAdapter.adapt` takes only the implementation: the signature is its method type. `HostFunctions`
      (internal) maps a method type to a `FunctionSignature` and prepares an implementation (shape pre-linking, then
      the adapter); a package-private `DefinitionChecks` in `be.imgn.script` holds the argument checks that `Vm` and
      `Engine.Builder` share, `checkValueDefinition` moving there from `Vm`.
    - `FunctionSignature(parameterTypes, returnType)` describes itself as `fn(i32, i32) -> i32`, or `fn(string)` for a
      unit result, in redefinition messages and `DefinitionsChangedException`.
    - Shape pre-linking: the set is keyed by the erased type, but the linker is generated with the function's own type
      (`String` is the only reference type, so the two are one-to-one). The linker unit has the two methods of
      amendment 24, `$linkMutable` (linkage entries 0 and 1) and `$linkConstant` (entries 2 and 3), defined through a
      `ModuleInstaller.defineUnit` overload that takes the unit's name. `ensureLinked` first calls
      `WarmUp.ensureDone()`: an engine builder can define a function before any VM exists, and the linker is generated
      code, which runs only after the warm-up.
33. **Engine definitions as implemented** (step 4).
    - `EngineDefinitions` (internal.vm) holds the engine's definition table snapshot and its `ConstantCallSite`s;
      `EngineState` gains it (its `EngineState(int)` constructor, with no definitions, stays for the warm-up and tests).
      Each engine snapshots its builder's definitions when built: a later definition on the builder changes only the
      engines built after it.
    - A VM's `DefinitionTable` starts by sharing the maps of the engine's snapshot and copies the maps, not the
      records, before its first change (amendment 15). `GlobalState` creates no `GlobalEntry` for an engine
      definition: a call site lookup falls through to the engine's, and the engine's records carry an `engineLevel`
      flag that the checker reads to record no dependency.
    - A builder's conflicts are `IllegalStateException`, like a VM's: a path defined twice (`'p' is already defined by
      this engine builder`), and a path that is a namespace or extends a definition. A VM defining an engine's path gets
      `IllegalStateException` (`cannot define 'p': the engine defines it, and a VM cannot redefine the engine's
      definitions`); a VM path that conflicts with an engine's namespace or definition gets the usual namespace message.
    - `vm.variable` of a path the VM does not define as a variable names what it is instead: a namespace, not defined,
      a constant or a function.
34. **Step 4 test suite and warm-up** (step 4).
    - `TestFixtures` defines `add`, `isEven` and `fail` through JDK functional interfaces and the others through
      method handles, so the suite runs both forms of `defineFunction`; `log` prints through the test host's output.
      Unknown fixtures fail the test at parse time.
    - `RuntimeWarmUp` defines four host functions on its own runtime: a normal one, one that throws, one that returns
      `null` for a `string`, and one bound to the runtime that redefines the first with the same signature while the
      module calling it runs, so the next call goes through a retargeted call site. Two extra one-line modules raise
      the `java exception` and `java returned null` traps.
    - `ModuleSizeCheck` counts five constant-pool entries per distinct host function called (the `invokedynamic`
      entry, its name-and-type, its name, its descriptor and the integer of its linkage index);
      `ModuleSizeCheckTest` checks the estimate on 256 functions of distinct types.
35. **Host calls as implemented** (step 5).
    - Installation creates the exported functions' call sites with `HostCalls.exportedCallSites`, which reads them from
      the module class: every public method other than the initialiser's (`$initialize` and its parts) is an exported
      function. Each gets a `MutableCallSite` targeting the method's `publicLookup().unreflect` handle, kept by name in
      `InstalledModule.exportedFunctions`; `CompilationResult` carries no list of exports. The call sites are created
      before the name is reserved, with the unit, so a failure leaves nothing to undo. `RuntimeWarmUp`'s module gains an
      exported function, so that this path runs during the warm-up.
    - `Vm.call` binds the arguments to the adapted invoker (`asSpreader(Object[].class, arity)`,
      `asType(methodType(Object.class, Object[].class))`, then `bindTo(arguments)`) and calls it through a
      `Supplier<?>` proxy rather than a `Function<Object[], Object>` (amendment 3): a proxy of the raw `Function` class
      becomes a `Function<Object[], Object>` only through an unchecked conversion, which `-Xlint:all -Werror` rejects.
      The proxy is built per call; `vm.function` is the form for repeated calls.
    - `vm.function` adapts nothing beyond `MethodHandles.dropReturn` for a `void` method: the interface's method type
      must equal the function's, and `asInterfaceInstance` performs the (identity) `asType` itself.
    - A function name follows the rule of module names (`ModuleNames.isValid`: an identifier, not a keyword, not
      `_`); otherwise `IllegalArgumentException` (`'$initialize' is not the name of a script function: it must be an
      identifier and not a keyword`), before any lookup (amendment 6). The lookup's messages: `no module named 'm' is
      installed`; `module 'm' is being installed: its functions can be called once its top-level statements have
      run`; `module 'm' has no exported function 'f'` (a private function and a missing one are not told apart). A
      signature mismatch shows both: `cannot call function 'shown' of module 'game', fn(f32) -> f32, through
      java.util.function.IntUnaryOperator: its method applyAsInt is (int)int, and it must be (float)float or
      (float)void`. `vm.call`'s arity message also shows the script signature; its argument types are checked with
      `HostTypes.requireValueOf`, and a `null` element is a `NullPointerException` naming the argument.
    - `module-info.java` requires JSpecify `static transitive`: `Vm.call`'s `@Nullable Object` result is the first
      JSpecify annotation in an exported signature, and `-Xlint:exports` requires the annotation's module to be read
      by every module that reads `be.imgn.script`. It stays optional at run time.
    - `ExportedFunctionTest` becomes `be.imgn.script.HostCallsTest` on the public API. Its expectations that named the
      removed internal lookup change with it: `module 'game' has no exported function 'hidden'` no longer ends with
      `of type ()void` (the public API takes no type at lookup; a wrong type is a signature mismatch), and
      `$initialize` gets the function-name message of amendment 6 instead of `the module initialiser is not a
      function`. `OverflowProbe`, `ClassInitialisationProbe`, `HostFunctionsTest` and the benchmarks' `Scripts` use
      `vm.function`; the benchmarks now use only the public API. DESIGN.md 1.4 and 5.6, which named
      `VmRuntime.exportedFunction`, name the public methods.
36. **The random generator as implemented** (step 6).
    - `DeterministicRandom(long seed)` seeds itself through `seed`; `VmRuntime` creates one per VM with the seed `0`
      and exposes it as `random()`, which resolves `LinkageRequest.Random` and backs the VM's single `VmRandom`. The
      `f32` form of `range` clamps with `Math.min(value, max)`, as design 8.1 states it.
    - The functions of `random` are a new `BuiltinFunction.Compilation`, `GeneratorMethod(member)`: the emitter loads
      the generator's linkage constant (named `random`) before the arguments and calls the listed instance method.
      They are built by `BuiltinTable.randomFunctions`, not by `formsByName`, whose script names are the helpers'
      names (`range` calls `rangeI32` or `rangeF32`). `ModuleSizeCheck` counts the generator's linkage constant
      within its fixed entries, as it does the services'.
    - `DeterministicRandomTest` lives in `internal.runtime` (no test may live in the support package), so it reads the
      raw outputs through the full range of `rangeI32`, which is one output as it is, rather than through a widened
      `next()`. Its transcription of the C reference takes the stream as a parameter and is itself checked against the
      published output of PCG's `pcg32-demo` (`pcg32_srandom_r(&rng, 42u, 54u)`). The golden table,
      `random-golden.txt`, lists eight results of each call from a fresh generator for the seeds 0, 1 and 42, and is
      regenerated with the system property `random.golden.output`, as `MathGoldenTest`'s is.
    - The warm-up seeds a generator of its own with `RuntimeWarmUp.RANDOM_SEED` and draws `REDRAWING_DRAWS` times
      over 2³¹ + 1 values, where about half the draws redraw; `DeterministicRandomTest` checks that some of them do.
      The warm-up module draws with each function of `random`; the `invalid argument` trap is created by the direct
      calls, since a trap under script frames is already built by the module's division by zero.
      `ClassInitialisationProbe` already runs the generator's methods with extreme arguments and a module that draws
      and traps with `invalid argument`, to check this step's warm-up (step 8 adds the rest).
    - Test suite: `// setup: seed N` takes a decimal `long` with an optional `-` (`vm.random().seed(N)`); the fixture
      `rollDie(sides)` is `vm.random().rangeI32(1, sides)` through an `IntUnaryOperator`. `names/laterNamespace`
      now uses `events` for both of its cases, since `random.nextI32(6)` compiles. DIAGNOSTICS.md: `random` leaves
      E0237's list, E0230 lists the functions of `random`, E0238 names `random.range`. LANGUAGE.md 14.5 and DESIGN.md
      5.4 and 5.14 are updated in step 11 (design 17).
37. **Snippets as implemented** (step 7).
    - Syntax: `Parser.parseStatementWithRecovery` takes the token that ends the enclosing block (`}` in a block, the
      end of file in a snippet, none at the top level of a module) instead of a boolean, so a snippet's statements
      parse exactly as a block's. `SnippetSyntax(source, body)` holds a `Block` whose span runs from the first token's
      start to the last token's end (empty at offset 0 without tokens): E0242 is reported at its end and E0209 at its
      start.
    - Semantics: the expected result is a sealed `ExpectedResult` (`Exactly(type)`, the unit type for `void`, or
      `ANY`), which with the text forms the cache key `internal.vm.SnippetKey`. `SnippetBinder` binds the snippet as a
      block under the empty module scope. A typed snippet whose trailing expression has no value (a call of `print`)
      also gets E0242. With no stated type, a trailing `if` without `else` is bound as a statement (it has no value),
      and a trailing expression of the unit type becomes the snippet's last statement, so the result is "no value".
    - Code: `BoundSnippet` is lowered by a `Lowerer.lower` overload; `ModuleSizeCheck.check(BoundSnippet)` also
      reports too much constant text or too many constants at the snippet's start. `SnippetClassEmitter` shares the
      Class-File API call and its dead-code check with `ModuleClassEmitter` (`ModuleClassEmitter.build`).
      `Compiler.compileSnippet` returns a `CompilationResult` whose unit name is `<snippet>`
      (`ScriptStacks.SNIPPET_NAME`, next to `SNIPPET_METHOD_NAME`), which names the unit's loader `script:<snippet>`.
    - Engine side: `EngineState` becomes a final class holding the `EngineSnippetCache` (`internal.vm`, which now
      imports `CompilationResult`). Storing a variant replaces one with equal dependencies, then the oldest beyond
      four. `internal.runtime.SnippetCompiler` is the one path from a key to a compiled snippet (engine cache, else
      compile and store unless it failed), used by `Engine.compileSnippet` and by a VM's cache misses.
    - VM side: `VmSnippets` (owned by `VmRuntime`) holds the `VmSnippetCache` of `InstalledSnippet`s (compilation
      result, loader, method handle, dependency records) and creates `SnippetSlot`s; `SnippetInterfaces.resultTypeOf`
      checks a handle's interface. The switch point lives in `GlobalState`, replaced in `retire`; `GlobalState` also
      gives a validated unit's `currentRecords` and checks them by identity (`areCurrent`). `validate` takes the unit's
      kind, so `DefinitionsChangedException` says `since the snippet was compiled` for a snippet.
      `vm.snippet(CompiledSnippet, ...)` validates, then reuses a valid installation of the same key from the VM's
      cache, or installs and caches the compiled snippet. `ApiAccess.Factory` gains `newCompilationException`, for
      compile errors raised on the VM's thread (handle relinks, `evaluate`).
    - Public API: `CompiledSnippet` has `text()`, `resultType()` (an `Optional<ScriptType>`, empty with no stated
      type), `warnings()` and `toString()`.
    - Test suite: sections are a sealed `TestScript.Section` (`ModuleSection`, `SnippetSection`). The runner prints a
      result with `TextForms` for `f32` and `toString` otherwise, as one line, through `VmSnippets.run`, which
      installs without the caches. `TestScriptParserTest`'s two `extracting(TestScript.ModuleSection::moduleName)`
      cast the section, since `sections()` is now a list of `Section`s. A setup directive inside a section's code
      names the snippet by its directive's line.
    - The warm-up gains no snippet path in this step: step 8 adds the snippet handles and `evaluate` (amendment 25).
38. **Warm-up coverage and module setup as implemented** (step 8).
    - `RuntimeWarmUp` gains the snippet paths of amendment 25 on its own runtime: a handle of each result shape
      (`IntSupplier`, `BooleanSupplier`, `Runnable`, and two public nested interfaces of its own for `f32` and
      `string`) and two evaluations of a snippet of each shape, called before and after a redefinition of a constant
      no snippet uses (the switch point is invalidated and each handle relinks to the same snippet), and after a
      redefinition of the constant every snippet uses (each handle compiles its snippet again). The warm-up's engine
      state has a snippet cache capacity of 4, below the number of snippets, so that both caches hit and evict.
    - Beyond design 10.2's list, the warm-up installs a module that does not trap and calls its exported function
      through a typed entry point (`IntUnaryOperator`) and a boxed call, the paths a host function takes when it
      calls back into the VM deep in a recursion (design 5.3's nested entries). With the warm-up of step 7, the
      probe's nested entries, invalidation and first handle calls at depth initialised a `StringConcat` class, two
      `BoundMethodHandle` species, the `invokeExact` forms of `()I` and `()F`, and a lambda of `DefinitionTable`.
    - **A snippet's class is initialised when it is installed** (`Class.forName(name, true, loader)` in
      `VmSnippets`), not at its first call: the coverage test showed `script.$snippet` initialised at the first call
      of each handle, which a host function may make deep in a recursion. No warm-up can cover a class generated
      per snippet. Installing at depth (a handle relinking after a retired dependency, `evaluate` of a text no cache
      holds) still defines and initialises the class there; it also compiles there, which `Vm.snippet` documents.
    - `ClassInitialisationProbe` adds an exported `deep(depth, path)` that recurses 256 levels before each path:
      a global variable; host functions of the warm-up's shapes, normal, retargeted while the module runs, throwing
      and returning `null`; a VM-level function of shape `(FFLjava/lang/String;Z)Ljava/lang/String;` and an
      engine-level one of shape `(Ljava/lang/String;FFZ)F`, each also trapping; a host function calling back through a
      typed entry point and `vm.call`; and a host function calling a handle of each result shape (their first calls),
      redefining an unrelated constant, calling them again, and evaluating each cached snippet. With shape
      pre-linking disabled, the test fails (a `linkToCallSite` form, a `DirectMethodHandle` form and a
      `linkToTargetMethod` form spun at depth). The probe exits with a failure if a path did not end as expected
      (results, trap kinds, printed lines), so the check cannot pass by skipping a path.
    - No class is initialised at depth after the warm-up, so no residual is recorded and no residual trap test is
      needed. The residuals by design remain: compiling at depth, and the first call of a `vm.function` proxy of a
      shape no warm-up used (amendment 25), both documented on `Vm`.
    - `OverflowProbe`'s helpers increment and print a module variable `counter`, declared by each module that runs
      them, and call a VM host function `helper.twice`, defined on both VMs; its modules compile against the VM's
      scope.
    - `IsolatedLayerTest` per amendment 28: a module using a global variable, host functions defined with a
      `MethodHandle` and with `IntBinaryOperator`, `random`, a typed entry point, snippet handles
      (`BooleanSupplier`, `Runnable`) and `evaluate`; the generated module `isolated.hosts` exports no package and
      holds `isolated.hosts.internal.Hidden`, which `vm.snippet` rejects with the message of `HostInterfaces`.
    - DESIGN.md's runtime warm-up paragraph describes the M2 additions and the coverage and overflow tests' new paths.
39. **Examples as implemented** (step 9).
    - The module runs on the class path with only the public API, like the benchmarks, and so sets
      `detectOfflineLinks` to `false` for javadoc as they do. It configures no exec plugin: its `README.md` runs the
      example with `java -cp` after `package`.
    - The dialogue tree is a list of `DialogueLine` records (condition handle, text, action, replies) built in Java;
      the first line of a list whose condition holds is said, its action runs, and its replies follow. Every
      condition is compiled into a `BooleanSupplier` handle when the tree is built. Actions are the quest module's
      exported functions through `vm.function` (`Runnable`, and `IntConsumer` for `payBounty(bonusPercent: i32)`).
    - Snippets see only the global scope (design 6.1), so the quest module publishes its stage in a global variable
      the host defines for it (`wolfHunt.stage`) besides keeping its progress in module variables; a module cannot
      define globals of its own until M6.
    - `roll` takes dice notation (`NdS`) and prints each roll, so the transcript shows why a check succeeded.
      `DialogueExampleTest` compares the story for the seed 42 with `transcript-seed-42.txt` (regenerated by running
      `main` without arguments), checks that the seed 1 fails the persuasion check, and that a seed replays the same
      story.
40. **Benchmarks as implemented** (step 10).
    - `CallOverheadBenchmark` already used `vm.function` (amendment 35); it, and `SpringBenchmark`, move from one fork
      to three, like the new benchmarks: one JVM's JIT compiles the same code measurably differently from the next
      (`SpringBenchmark.script` ranged from 6.98 to 8.49 µs across three forks).
    - Beyond the step's list, Java baselines for the comparisons: `SnippetBenchmark.javaCondition` (the condition in
      Java through the same host function), `StateAccessBenchmark.javaLocal`, and `HostFunctionBenchmark` calls the
      host function in three forms (VM method handle, VM lambda, engine method handle).
    - `SnippetBenchmark` takes its state as parameters and is no state of its own, so that no state of another
      benchmark compiles a snippet in the fresh JVM's fork. The cold warm-VM benchmark warms up for 15,000 single
      shots: the JIT settles on the compiler's code only after about ten thousand compilations.
    - The fresh JVM's cold snippet has no allocation figure: the GC profiler's single-shot result is dominated by
      JMH's own first iteration (15.6 MB for a trivial benchmark).
    - M1's `exec:exec` command fails at the reactor's parent POM (no executable), so the benchmarks were run with
      `java -cp` on the built jars; `benchmarks.md` records the command, and the POM's comment points to it.
    - `vm.evaluate` of a cached text cost 879 ns and 1,259 B per call, against 3.8 ns for a handle: each call wrapped
      the installed method for the host entry, adapted it to a boxed result and created a new proxy. Fixed in this
      step, after the step's review: `InstalledSnippet` becomes a final class (same accessors) that builds that
      `Supplier` entry at its first evaluation and keeps it, so a cached `evaluate` is a cache lookup plus one
      interface call (23.1 ns, no allocation). The entry calls its own installation only, and the VM's cache returns
      only installations whose definitions are current, so a stale snippet is never evaluated through a kept entry;
      `SnippetCacheTest` checks the reuse, a fresh entry after a redefinition (a constant's value, a variable's type),
      and traps and no-value results through a kept entry. `vm.call` keeps building its adapter and proxy per call,
      since its arguments are bound per call; `benchmarks.md` notes it as the same pattern, unmeasured.
41. **Documents as written** (step 11).
    - LANGUAGE.md puts the global scope and snippets in section 11, as subsections 11.1 (the global scope) and 11.2
      (snippets) before 11.3 (modules and imports, M6), rather than in a new top-level section: sections 12 to 16 keep
      their numbers, which code comments, DIAGNOSTICS.md and the milestone documents cite (14.3, 14.5, 15, 16, 16.1).
      16.1 becomes "Implemented subset", for milestones 0 to 2.
    - DESIGN.md 5.11 becomes "Threading, snapshots and installation" and holds design 2.5's installation sequence and
      design 7's snapshots and validation; 5.9 holds the redefinition table of design 4.1, 5.10 the snippet caches,
      slots and unloading, 5.14 the PCG32 algorithm of design 8.2. Section 2 lists the M2 API and the host-interface
      rules. 3.3 names the internal types as built (`Type`, `BuiltinType`) instead of the M0 draft's classes, and
      describes the checker's M2 binding order and dependencies.
    - The VM's snippet cache, `VmSnippetCache`, lives in `internal.runtime` beside `VmSnippets`, not in `internal.vm`
      as amendment 19 lists; DESIGN.md names the classes without their packages.
    - Doc comments only: `Engine.compileSnippet`'s duplicated line, and `HostEntry`, `GlobalVariable` and `ScriptTrap`
      descriptions brought up to date (host entries of snippets, retirement by a function, snippet frames).

## Amendments from the implementation review

42. **The installation's undo covers steps 2 to 5** (design 2.5). The design undoes the reservation and the
    registrations "on every abnormal exit from step 4", but steps 2 and 3 can fail too, with a `StackOverflowError`
    when `vm.load` is called from a host function deep in a recursion, which would leave the module *installing*
    forever and its partial registrations blocking incompatible redefinitions. Reserving the name and registering the
    dependants now run inside the `try`, so the `finally` undoes them on any abnormal exit from steps 2 to 5, as the
    design's round-2 resolution intended. The name check stays before the `try`, so a taken name never removes the
    other module's entry; removing the dependants tolerates a registration that stopped partway. `VmRuntime` takes a
    package-private `DependantRegistrar`, beside `UnitDefiner`, so that `VmRuntimeTest` makes the registrations fail
    after the first dependency and checks that the name is free and both globals can be redefined incompatibly.
    DESIGN.md 5.11 says "on every abnormal exit from them".

43. **Two minor review findings.** `export let` and `export var` report E0108 and then parse the declaration as if
    `export` were absent, so the variable stays declared and its uses report no spurious E0201;
    `exportNonFunction.script` and `exportVar.script` use the variable, and `ParserTest` expects the declaration
    kept. The Javadoc of `engine.compileSnippet(text, definitions)` says plainly that no method installs or runs
    its result, which only fills the engine's cache for a later `vm.evaluate(text)`; `vm.evaluate`,
    `vm.snippet(CompiledSnippet, Class)` and `CompiledSnippet` say the same.
