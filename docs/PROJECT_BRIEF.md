# Task: design and implement a game scripting language that compiles to JVM bytecode

You are building a new scripting language, its compiler, and its runtime from scratch. The language is meant to be embedded in games written in Java: game developers and modders write gameplay logic in scripts, and the host game compiles and runs them at runtime.

The project is too large for one run. It is cut into the milestones listed at the end of this document, and **each run of this prompt delivers exactly one milestone**, following the process in the next section. Everything between here and the milestone list describes the whole project, so that each milestone is designed with the later ones in view.

## How a run works

### Finding your place

The user drives this project with one short instruction per run, such as "next milestone, please". That is all the instruction you should need: it means "work out where the project stands and carry the next milestone through all four phases". Do not ask which milestone is meant, do not ask for this document again, and do not ask for confirmation before starting.

To make that work across separate sessions, the project carries its own instructions:

- This document is committed to the repository as `docs/PROJECT_BRIEF.md` during milestone 0, unchanged. It remains the authority for every later run. Change it only when the user asks for a change to the requirements, and record such changes in its Git history, not by silently editing.
- A `CLAUDE.md` at the repository root, also created in milestone 0, tells any agent opening the repository what the project is and what to do when asked for the next milestone: read `docs/PROJECT_BRIEF.md` in full, then follow "How a run works". Keep it short; it points to the brief and does not duplicate it.
- `docs/MILESTONES.md` is the status tracker. For each milestone it records the status (not started, in progress, complete) and, while in progress, the current phase and review round. Update it at every phase change, and commit it, so that an interrupted run can be resumed from the repository alone.

At the start of a run, read `docs/PROJECT_BRIEF.md` (unless this document was given to you directly in this session), `docs/MILESTONES.md`, the indexes `docs/design/README.md` and `docs/language/README.md` and then the chapters the work touches, and the folder of the most recent milestone under `docs/milestones/`. Then:

- If a milestone is in progress, "next milestone" means finishing it: resume at the recorded phase, after checking that the repository really is in the state the tracker claims (the build passes, the documents exist).
- Otherwise start the first milestone not marked complete.
- If the user named a specific milestone, work on that one, and say so if it skips an incomplete earlier one.
- If the repository is empty, this is the first run: begin with milestone 0.
- If every milestone is complete, say so and stop.

Open your first message with one line stating which milestone and phase you are starting from, then get on with it.

Do one milestone, then stop and report. Do not start the next one.

### The four phases of a milestone

Each milestone has a folder `docs/milestones/<number>-<short-name>/` holding its design, plan, and review records.

1. **Design.** Write `design.md`: what this milestone adds to the language and runtime, the semantics, the public API, the alternatives considered, and how it interacts with past and future milestones. Then have it reviewed, for at most two rounds.
2. **Implementation plan.** Based on the approved design, write `plan.md`: the ordered steps, the classes and packages touched, the tests to be written (Java tests and script test files), and the risks. Then have it reviewed, for at most two rounds.
3. **Implementation.** Implement according to the plan. If the plan turns out to be wrong, update `plan.md` (and `design.md` if the design changes) rather than quietly diverging.
4. **Implementation review.** Have the implementation reviewed against `design.md` and `plan.md`, for at most two rounds.

### How reviews work

A review is done by a separate reviewer agent with fresh context that did not write the thing under review. Give it this prompt, the relevant project documents, and the artifact to review, but not your own reasoning, so that it judges the work and not your account of it. Ask it to classify each finding as a **blocker** (the milestone cannot be accepted with this), **should fix**, or **minor**, and to look specifically for conflicts with this document.

One round is: the reviewer reports, you address the findings, and you record both in `reviews.md` in the milestone folder. A second round reviews the revised artifact. A phase passes when a round ends with no blockers. **If blockers remain after the second round of any phase, stop and ask the user**: list the remaining blockers, what you tried, and the options you see. Do not start a third round and do not proceed to the next phase with open blockers.

### Deciding versus asking

Within a milestone, make reasonable decisions yourself and record them in the design; do not stop for every choice. Ask the user when a review gate fails as described above, when a requirement in this document is impossible or contradicts another, or when you believe the milestone cut itself should change. Do not reorder, merge, or drop milestones on your own.

### Finishing a milestone

A milestone is complete when `mvn verify` passes from a clean checkout, the CI workflow passes, the script test suite covers everything the milestone added, the language reference in `docs/language/` and the design in `docs/design/` are up to date (a new chapter gets its own file and an entry in its directory's `README.md` index), and `docs/MILESTONES.md` records the status. End with the report described at the end of this document.

## Fixed constraints

- Java 25, built with Maven. Use no preview features unless you have a strong reason, and document it if you do. The target is a desktop or server JVM that can define classes at run time.
- Two Maven artifacts: `be.imgn.script:parent` (the parent POM, packaging `pom`) and `be.imgn.script:script` (the language implementation, a child module). Base package and JPMS module name: `be.imgn.script`.
- `be.imgn.script:parent` itself inherits from the organisation-wide parent POM `be.imgn.parent:parent` (groupId `be.imgn.parent`, artifactId `parent`). Use its latest released version, and read that POM before writing yours so you inherit its plugin and dependency management instead of redeclaring or contradicting it. If it conflicts with a constraint in this document (for example the Java release), override only what is needed and note it in the design, `docs/design/`. If you cannot resolve it, do not invent a version or silently drop the inheritance: ask the user.
- Bytecode generation must use the JDK's Class-File API (`java.lang.classfile`). Do not use ASM, ByteBuddy, or any other bytecode library, and do not generate Java source and call javac.
- The language is statically and strongly typed. Every variable has a single type fixed at compile time, either written or inferred from its initialiser; there is no dynamic type, no implicit conversion that loses information, and no untyped escape hatch. Type errors are compile errors.
- The numeric types are `i32` (32-bit signed integer) and `f32` (32-bit IEEE floating point). There are no other numeric types in the language.
- The language has pattern matching, as specified under "Language design". It is a required feature.
- No third-party runtime dependencies. Tests use JUnit 6 with AssertJ for assertions (test scope); take their versions from the parent POM if it manages them.
- Respect the NullAway configuration inherited from `be.imgn.parent:parent`. Read how the parent sets it up (which annotations it expects, which packages are checked, whether warnings fail the build) and write the code to pass it as configured: annotate nullability properly rather than disabling the check, weakening its settings, or scattering suppressions. If the parent's setup requires a nullness annotations artifact, that one dependency is an allowed exception to the no-runtime-dependencies rule. Where a suppression is truly unavoidable, keep it as narrow as possible and explain it in a comment.
- The project lives in the Git repository `github.com/imgn-dev/script`. Work in a Git repository with that as the `origin` remote, use it for the `url` and `scm` entries in the parent POM, and commit in small steps with messages that say what now works. Push only if you already have working credentials for that remote; if you do not, leave the commits local and say so in your report. Do not create, rename, or reconfigure the remote repository itself.
- Licence: Apache License 2.0. Continuous integration: GitHub Actions. For both, and for project conventions in general (licence headers, workflow layout, code style, release setup), follow what the other imgn projects do. You have access to them: read two or three before setting this project up, and match them instead of inventing your own conventions.

## What "for games" means here

These properties matter more than language features, and should drive your design choices:

- **Low per-call overhead and low allocation.** Scripts run every frame, so garbage means frame hitches. Numbers should compile to JVM primitives without boxing on hot paths; static typing is what makes this possible, so use the type information fully.
- **Hot reload.** A developer edits a script while the game runs, and the host recompiles and swaps it. Old script classes must be unloadable, so think carefully about how classes are defined (hidden classes via `MethodHandles.Lookup.defineHiddenClass`, or a class loader per script unit) and what happens to script state across a reload.
- **Sandboxing.** Scripts may come from untrusted modders. A script must only be able to reach the Java classes the host explicitly lists when it declares the engine: no other Java class access, no reflection, no I/O. The section "Java integration" defines this precisely.
- **Bounded resource use.** A script must not be able to freeze or exhaust the game. See "Runtime errors and resource limits".
- **Good errors.** Compile errors carry file, line, column, and a source snippet, and the compiler reports several errors per run rather than stopping at the first. Runtime failures produce stack traces that point at script lines, so emit `SourceFile` and `LineNumberTable` attributes (and local variable names where practical).
- **Determinism.** The same script with the same inputs produces the same result on every machine, which matters for replays and networked games. See "Numbers" for what this requires of arithmetic.

## The VM: persistent, extensible, serializable state

This is central to the project. Scripts do not run in isolation: they run against a VM, a long-lived object that holds the state of the scripted world and that the host keeps extending while the game runs.

"VM" here means the runtime state container and evaluation context. It is not a bytecode interpreter: script code is compiled to JVM bytecode with the Class-File API.

### What the VM holds and how it grows

The VM owns everything scripts can see that outlives a single call: global variables, module state, script-defined types and functions, registered event handlers, struct arrays, collections, and the state of VM-provided services such as the random number generator. Its contents are extended incrementally through calls on its Java API, at any time:

- loading a script module, which adds that module's types, functions, and variables;
- defining or binding values, functions, and namespaces from Java, including objects of the declared Java classes;
- evaluating a snippet against the current contents.

Evaluating small expressions on demand is a primary use, not a side feature. For example, a dialogue line in the game might carry a condition that the host evaluates when the line is reached, along the lines of this illustrative snippet (the syntax is yours to design):

    roll("1d20") + character.current.MOD >= 12

Here `roll` is a function someone added to the VM, `character.current` is a path into VM state, and the result is a typed boolean handed back to Java. Make this kind of call cheap and convenient:

- A snippet is type-checked against the VM's contents at the moment it is compiled, with the same strong typing and the same diagnostics as a full script. The host can state the result type it expects and gets a compile error if the snippet does not produce it.
- Compiled snippets are cached (the same condition is evaluated many times), and the cache is invalidated correctly when a definition the snippet depends on changes. Snippet classes must be unloadable so that thousands of one-off expressions do not leak.
- Define the rules for incremental extension precisely: what happens when a name is defined twice, whether a definition can be replaced by one of a different type, and what that does to already-compiled code that used it. Prefer rejecting incompatible redefinition over anything that could break type safety.
- Measure the cost of a cold snippet: defining a class for an expression that runs once, in code the JIT has not optimised yet. If the benchmark shows this is too slow for realistic dialogue and quest use, you may add a simple direct evaluator for cold snippets that are promoted to compiled code after repeated use. Its semantics must be identical to the compiled path and proven so by running the same script tests through both. Do this only if the measurement calls for it, and record the numbers either way.

State must live in the VM, not in static fields or instances of generated classes. Generated code reaches it through the VM (for example via typed slots it is handed, or class data attached when the class is defined). Design that access path to be fast, since every global read goes through it, and to keep primitives unboxed.

Anything that affects results and is not an argument belongs to the VM too. In particular, randomness comes from a VM-owned deterministic generator that host functions such as a dice roller can use, so that outcomes are reproducible and survive save and load.

Separate immutable configuration from mutable state: the engine declaration (declared Java classes, settings, compile caches) on one side, VM instances on the other, with several VMs able to share one engine.

### Scopes: isolated modules and one global scope

- Each script is a module with its own namespace and its own private state. A module sees another module's definitions only through explicit exports and imports. Two modules (for instance two mods) can use the same names without colliding and cannot read or modify each other's private state.
- The VM also has one global scope. Host bindings live there, modules can publish selected definitions into it, and it is where snippets are evaluated by default. The dialogue example above runs in the global scope.
- Define load order and dependency rules between modules, what happens on cyclic imports, and what a module may do to the global scope (adding is normal; replacing someone else's definition should not be possible without the host allowing it).
- The host can attribute everything to a module: which module defined a name, which module a runtime error came from, and how much time each module used.

### Threading

A VM is confined to one thread at a time and is not thread-safe; the host calls it from its game thread. Compilation is the exception: parsing, checking, and bytecode generation for a script or snippet can run on a background thread so that loading does not stall a frame. Only the final step, installing the compiled result into the VM, happens on the VM's thread, at a point the host chooses. Design the API around that split (compile to a result object off-thread, install it on-thread) and make an install fail cleanly if the VM's definitions changed incompatibly in between.

### Serialization

A VM can be saved to and restored from a compact binary format of your own design. Do not use JSON or any other text format, and do not use Java's built-in object serialization (`java.io.Serializable`), which is fragile and unsafe on untrusted input.

- **What is saved:** all VM state as listed above, including module state, registered event handlers and stored function values, the random generator's state, and every suspended coroutine. Decide and document how code is handled: either the VM saves the sources of loaded modules and recompiles on load, or the host reloads modules and the saved state is then matched against them. Java functions and bindings cannot be saved; the host re-declares them and the loader reconnects by name and type.
- **Java objects in VM state:** values of declared Java classes need a host-supplied codec registered with the engine. Saving a VM that holds a value with no codec fails with an error naming the path to that value, never silently drops it. Host-owned data columns stay the host's responsibility unless the host opts in.
- **Schema evolution:** games are patched after saves exist. Define what happens on load when a variable, field, variant, or function has been added, removed, or changed type since the save was written (defaults for additions, explicit errors or host-provided migration hooks for the rest). Hot reload of a module is the same problem with the state already in memory, so use one mechanism for both.
- **Format quality:** a magic number and a format version in the header, fixed endianness, no dependence on JVM identity hash codes or iteration order of hash-based collections, so that saving the same state twice produces identical bytes.
- **Untrusted input:** save files get shared and edited. Loading must validate everything, bound every allocation by the remaining input size, never instantiate a class named by the file, and fail with a clear error on malformed data.
- **Determinism across the boundary:** a VM that is saved, loaded, and then continued must behave exactly like one that was never saved.

Test this specifically: round-trip tests for every kind of value, a test that continues execution after a round trip and compares against an uninterrupted run, committed golden files that pin the format for each version, schema-evolution cases, and corrupted or truncated inputs that must fail cleanly.

### Change notifications

The host can watch a value or path in the VM and be told when it changes, which is how a user interface stays in sync with scripted state. Notifications are collected while script code runs and delivered to the host after the current call into the VM returns, not in the middle of a script. Unwatched state must pay no measurable cost for this feature.

## Java integration: native, but only for classes declared on the engine

Scripts integrate with Java natively: a script can construct objects, call instance and static methods, and read and write fields of Java classes with ordinary script syntax, with Java types mapped into the script's static type system (overload resolution, primitives without boxing, nullability taken from the Java side's annotations where present). There are no wrapper objects and no reflective calls at run time; such uses compile to direct `invoke*` and field instructions.

The restriction is on which classes. When the host declares an engine, it provides the set of Java classes scripts may use. That set is the entire Java surface of the language:

- **Only declared classes can appear in generated bytecode.** Script code can never compile into a reference to a Java class outside the set. Naming or otherwise reaching an undeclared class is a compile error, not a runtime check.
- **Nothing leaks through signatures.** If a declared class has a method whose return or parameter type is not declared, the script sees that value as its nearest declared supertype or interface, or as an opaque value that can be stored and passed back to Java but has no accessible members. Members inherited from undeclared supertypes are not visible. `Object.getClass()` and anything else that leads to reflection, class loaders, or method handles is never visible, even if a declared class inherits it.
- **Declaring a class exposes its public members by default.** Also give the host a way to narrow that to selected members, since a class is often safe except for one or two methods.
- **The compiler's own runtime support is separate.** Generated code will inevitably reference a few JDK classes for the language's own semantics (strings, string concatenation bootstraps, the language's small runtime library). Keep that list fixed, minimal, and documented, and never let scripts name those classes unless the host also declared them.
- **Enforce it with a test, not only by construction.** After compiling each test script, walk the constant pool of every generated class with the Class-File API and assert that each class, field, and method reference belongs either to a declared class or to the documented compiler-runtime list. Include adversarial scripts that try to get out (through return types, inherited members, generics, arrays, string-based lookups).

Declared classes must be visible and accessible to the generated classes, so account for class loader visibility and JPMS readability and exports when choosing how script classes are defined.

### Type mapping at the boundary

- Java `int` maps to `i32`, `float` to `f32`, `boolean` and `String` to their script counterparts. Java signatures that use `long`, `double`, `short`, `byte`, or `char` need a defined treatment: conversions that cannot lose information may be implicit at the call, every other conversion is explicit in the script, and none of these types becomes a script type.
- **Value structs and Java records.** The host can map a script struct to a Java record class with matching components. Passing a struct to a Java method then builds the record, and a record returned from Java becomes a struct. This boundary crossing is the one place where using a struct allocates; document it, keep it out of the script-to-script paths, and let hosts avoid it by also offering methods that take the components as primitives. The built-in vector types (see "Operators and vector math") can be mapped to the host's own vector classes the same way.
- **Script functions as Java callbacks.** A script function value can be passed where a declared Java functional interface is expected, so that Java can call back into script code. See "Functions as values and event handlers".

This engine declaration is the host binding API. Design it as a first-class part of the project: declaring classes, optionally narrowing their members, mapping records, registering codecs, exposing host-owned data columns, and providing constants and global functions.

## Data layout: value structs and structure-of-arrays

This is a core design decision, not an optimisation to add later, because it determines the semantics of user-defined data types.

Java 25 has no value types, so compiling a script struct to an ordinary class would cost one heap object per instance and turn every collection into an array of pointers. Avoid that as follows:

- **Structs are values without identity.** Assignment copies, equality is field-wise, and there is no reference equality and no null struct. Everything below depends on this.
- **Struct locals are scalarised.** A local of struct type becomes one JVM local slot per field. Do not rely on the JIT's escape analysis to remove allocations; emit bytecode that never allocates in the first place.
- **Collections of structs are stored as structure-of-arrays.** An array of a struct with fields `x`, `y`, `hp` is lowered to one primitive array per field, and an element is addressed by an `int` index. Nested structs flatten into their parent's columns. Fields that are not primitives (strings, host objects) get an object column.
- **Iteration compiles to plain indexed loops** over those arrays, written so the JIT can eliminate bounds checks and auto-vectorise the simple cases.
- **The host can own the columns.** The binding API should let a game expose its own primitive arrays (for example the component storage of an entity-component system) as a script-visible struct array, so scripts work on game data in place with no copying.

Known difficulties to resolve and document:

- The JVM has no multiple return values, so returning a struct from a function needs a strategy (inlining, caller-provided destination slots, or a documented fallback that allocates).
- A handle to an element can go stale when elements are removed or reordered. Decide what the language allows: for instance, element access only inside iteration, or generation-checked handles.
- Do not apply this lowering where it does not pay. A list of strings or host objects is just an object array.

Off-heap storage through the foreign memory API is an alternative layout. Primitive arrays are the default because they are simpler and vectorise better; only go off-heap if a measurement justifies it.

## Language design

Design the language yourself. Keep it small, familiar to someone who knows a C-family language, and quick to learn. It needs: `i32`, `f32`, booleans, strings, typed local and global variables, arithmetic and logic, `if`/`while`/`for`, functions, value structs and arrays of them, sum types and pattern matching, operators on structs, function values, lists and maps, modules, and native use of the Java classes declared on the engine. A module should also be able to expose entry points the host calls, such as `update(dt)`.

`docs/language/` is the language reference, with grammar and typing rules: one file per chapter, indexed by its `README.md`. Milestone 0 drafts it for the whole language so that later milestones refine a coherent design instead of bolting features on.

### Numbers

- Integer arithmetic traps on overflow, identically everywhere; explicit wrapping functions give two's complement results where wrapping is wanted. Integer division or remainder by zero is a runtime trap (see "Runtime errors and resource limits").
- `f32` follows IEEE 754 single precision, including infinities and NaN; division by zero does not trap. Define equality and ordering on NaN explicitly, including inside `match` and as map keys.
- Conversions between `i32` and `f32` are explicit in both directions, since either can lose information.
- Mathematical functions (trigonometry, powers, square roots, and so on) must return bit-identical results on every machine. Build them on `StrictMath` or on your own implementations, never on methods whose results the JVM is allowed to vary by platform, and state the precision each function guarantees.

### Pattern matching

Provide a `match` construct usable as an expression, with at least:

- literal and range patterns on numbers, booleans, and strings;
- destructuring patterns on value structs, nestable, binding fields to typed variables;
- type patterns on the declared Java classes (testing and binding in one step, respecting the rule that only declared classes can be named), including null handling that is explicit rather than a hidden runtime failure;
- guards (`pattern if condition`), a wildcard, and alternatives (`a | b`);
- compile-time exhaustiveness checking: a `match` that does not cover every case is a compile error, and an unreachable arm is at least a warning.

Pattern matching is only as useful as the types it works over, so give the language closed sum types (tagged unions: a fixed set of variants, each with its own fields) and make them the main target of `match`. They follow the same value semantics as structs. Where the Java side exposes a sealed hierarchy or an enum among the declared classes, exhaustiveness should work over those too.

Compile matches to efficient branching: `tableswitch`/`lookupswitch` on tags and integers, decision trees for nested patterns, no allocation and no reflective or bootstrap-heavy dispatch on hot paths. Sum types interact with the data layout rules: decide and document how a variant value is scalarised in locals and stored in structure-of-arrays form (for instance a tag column plus the union of the variants' field columns).

### Operators and vector math

Game code is full of vector arithmetic, and it should read naturally: `position + velocity * dt`.

- Structs can define the arithmetic and comparison operators as ordinary functions. Keep the set of overloadable operators closed and conventional; do not allow inventing new operators or overloading assignment, logic, or member access.
- Provide built-in `f32` vector types (at least 2, 3, and 4 components) with the usual operations: component-wise arithmetic, scaling, dot and cross product, length, normalisation, distance, linear interpolation. Decide whether quaternions and matrices belong in the first version and say why.
- These are ordinary value structs under the data layout rules: scalarised in locals, stored as columns in arrays, and never allocated by an arithmetic expression. Verify that with the allocation tests.

### Functions as values and event handlers

- Functions are first-class: they can be stored in variables, passed as arguments, and returned, with function types in the static type system. Anonymous functions can capture surrounding variables; capture by value, which fits the language's value semantics and keeps saved state simple. Avoid allocating for function values that never leave the scope that created them.
- Scripts can register handlers for events the host defines (for example "entity hit" or "player entered area"), and the host raises events into the VM. Design registration, removal, ordering between handlers of several modules, and what a handler may do to the handler list while an event is being dispatched.
- A function value can be passed to Java wherever a declared functional interface is expected.
- Registered handlers and function values stored in VM state are part of the saved state. That requires a stable identity for each function that survives recompilation and a save and load cycle, including for anonymous functions, plus a defined outcome when a saved function no longer exists in the reloaded code.

### Coroutines

Coroutine-style scripting (`wait 2 seconds`, then continue) is very valuable for dialogue, cutscenes, and quests. It is the last milestone, but design the core so that it is not ruled out. Because the VM must be serializable, a suspended coroutine has to be saveable, which rules out parking on virtual threads (their stacks cannot be captured); plan for a state-machine transformation whose saved locals live in VM state.

## Runtime errors and resource limits

### Error model

The language has no exceptions. It distinguishes two kinds of failure:

- **Expected failures are values.** Provide built-in option and result sum types, handled with `match`, so that "not found" or "cannot afford" is ordinary typed data and exhaustiveness checking forces scripts to deal with it. Null does not exist in the language outside the explicit handling of Java values.
- **Faults are traps.** A trap is a failure the script cannot handle: an array index out of bounds, integer division by zero, an exceeded budget or limit, or an exception thrown by a Java method. A trap immediately ends the current call from the host into the VM and reaches the host as one exception type that carries the script stack trace (module, function, line), the module at fault, and the Java cause if there is one. Scripts cannot catch traps.

Further rules:

- **Java exceptions.** An exception thrown by a declared Java method becomes a trap by default. The host can instead declare, per method, that specific exception types are mapped to a result value, so that expected Java failures can be handled in the script.
- **State after a trap.** The VM stays valid and usable: every structure is internally consistent and later calls work. Writes the script made before the trap remain, by default; there is no automatic rollback. In addition, offer an opt-in transactional call, where the host asks for a call or snippet to be all-or-nothing and its writes are undone if it traps. This must cost nothing when not used.
- **Fault isolation.** Because every trap names its module, the host can apply its own policy, such as disabling a mod that keeps failing. Provide the hooks for that (per-module fault counts, enable and disable); the policy is the host's.
- **Event dispatch.** A trap in one handler must not prevent the remaining handlers from running, unless the host asks for that.

### Resource limits

All limits are configured by the host, per VM and per call, are off or generous by default for trusted code, and produce a trap naming the limit that was hit:

- **Execution budget:** checks at loop back-edges and function entry that stop a script that runs too long.
- **Call depth:** a counted limit on nesting, so that runaway recursion ends in a trap and never in a JVM `StackOverflowError`.
- **Allocation:** a budget on what a script can allocate (collection growth, strings, struct arrays), enforced at the language's own allocation points, with caps on the size of any single collection or string.
- **VM size:** a cap on total VM state, so a mod cannot grow the save file without bound.

Design the checks to be cheap enough to leave on, measure their cost in the benchmark, and include adversarial test scripts for each limit.

## Architecture expectations

Use a conventional pipeline: lexer, parser, AST (sealed interfaces and records work well), name resolution and type checking, a lowering step that performs the struct scalarisation and structure-of-arrays transformation, then code generation. Keep stages separate and independently testable. The public embedding API should be small: roughly "declare an engine with its Java classes, create a VM, load modules and define bindings into it, evaluate snippets and call functions against it, save and restore it". Keep internals unexported from the module.

The Class-File API generates stack map frames for you. Rely on that rather than computing them by hand, and run generated classes through `ClassFile.verify` in tests so malformed bytecode is caught at build time instead of at class load.

## Tooling and observability

A scripting engine is only usable if people can see what their scripts are doing. Provide, as part of the public API:

- **Inspection:** enumerate the VM's contents (modules, definitions with their types, current values) so the host can build a debug view or console.
- **Timing:** time and budget consumed per module and per entry point, cheap enough to leave on in development builds.
- **A compiler API for editors:** tokens, the syntax tree with source positions, diagnostics, and the resolved type and definition of the symbol at a given position, so that syntax highlighting, error squiggles, completion, and go-to-definition can be built on it later. A language server itself is out of scope; the API it would need is in scope.
- **A debug console path:** snippet evaluation in the global scope or in a chosen module's scope, intended for a developer console, subject to the same typing and limits.
- **Debugger friendliness:** since scripts compile to classes with line numbers and local variable names, a standard Java debugger should be able to step through script code. Confirm that it works and document how.

## Code readability

The Java code must be easy to read for a developer who did not write it and is not a compiler specialist. Compiler code drifts toward terseness very easily, so treat this as a requirement on the same level as correctness:

- Use descriptive names for variables, parameters, fields, methods, and classes: `expectedType`, `loopExitLabel`, `fieldColumnIndex`, not `t`, `l2`, `idx2`. No single-letter or abbreviated names, except a plain loop counter in a short loop and abbreviations every Java developer knows (`id`, `min`, `max`).
- No cryptic code: no dense chained expressions, nested ternaries, clever bit tricks, or magic numbers. Split complicated expressions into named intermediate values, and give constants names. Where a non-obvious technique is truly needed for performance, isolate it in a small, well-named method with a comment saying what it does and why.
- Bytecode generation deserves particular care, since a sequence of emitted instructions says little by itself. Group emissions into methods named for what they produce in script terms, and comment what is on the operand stack wherever it is not obvious.
- Keep methods short and focused, and name each compiler stage and data structure for what it does.
- Comments explain why, and anything a reader could not work out from the code; public API types and methods get Javadoc.

This applies to test code as well, and to the names used in the language's own diagnostics and documentation.

## Testing

### The script test suite

The main body of tests is written in the language itself: a tree of script files, each a small program that states its own expected outcome in comments, in the manner of the test suite Robert Nystrom built for "Crafting Interpreters".

- Each test file is a script whose comments declare what must happen: the expected output line by line next to the statement that prints it, or the expected compile error with its line, or the expected runtime trap. For example, a line that prints a value carries a trailing comment giving the exact expected output, and a line with a deliberate type error carries a comment giving the expected diagnostic. Design the exact comment syntax and document it in the suite's README.
- A runner discovers every file under the test tree, compiles and runs it against a standard test engine, compares actual output, diagnostics, and traps with the expectations, and reports each file as its own test with a readable difference on failure. Build this on JUnit's dynamic tests: a `@TestFactory` method walks the tree at run time and returns one `DynamicContainer` per directory and one `DynamicTest` per script file, named after the file and carrying the file as its test source URI so that IDEs and build reports link straight to the script. Adding a test must mean adding a script file and nothing else: no Java class, method, or list to update, and no generated source. A test with no expectations is an error, so empty tests cannot pass by accident.
- The language needs a way to print for this purpose; route it through a host-provided sink so tests capture it and games can redirect it.
- Organise the tree by feature (one directory per language area), with small focused files: one behaviour per file, named for the behaviour. Cover every construct, every diagnostic the compiler can emit, every kind of trap, and the edge cases (overflow, NaN, empty collections, shadowing, and so on).
- The suite must be complete for the language as it stands at the end of each milestone: a feature without script tests is not done. The implementation review checks this.
- Where a feature needs host involvement (declared Java classes, snippets against VM state, save and load), give the standard test engine fixture classes and let test files request setup steps through directives in comments, so that as much as possible stays expressible as script files.
- If the cold-snippet evaluator is built, the same files run through both execution paths.

### Java-side tests

Use JUnit 6 and AssertJ for what script files cannot express: the embedding API, threading and installation, the constant-pool sandbox check, serialization golden files and corrupted inputs, schema evolution, inspection of generated classes to confirm that struct and vector code contains no object allocation, and unit tests of individual compiler stages.

### Examples and benchmarks

Keep an `examples/` directory with realistic game scripts (an update loop over a few thousand entities, event handlers, a small piece of AI or quest logic, a dialogue tree whose lines carry condition snippets evaluated against the VM, and a save-and-resume round trip) plus a minimal Java host that loads and runs them.

Maintain a benchmark covering: a hot script function against the equivalent hand-written Java; the entity update loop against a Java version that uses one object per entity; vector arithmetic; snippet evaluation (first compile, then cached calls); the overhead of resource-limit checks; and VM save and load for a realistically sized state. Report time and allocation, so the performance claims are measured rather than assumed. Extend it as milestones add features.

## Milestones

One run delivers one milestone, in this order. Each builds on a working, tested, documented result of the previous one.

0. **Foundations.** Project skeleton following the imgn conventions (Maven modules, parent, NullAway, licence, CI). This document committed as `docs/PROJECT_BRIEF.md`, the root `CLAUDE.md`, and `docs/MILESTONES.md` listing all milestones. A draft of the language reference (`docs/language/`) and the design (`docs/design/`), each with one file per chapter and a `README.md` index, covering the whole language and architecture described here, at the level needed to keep later milestones consistent. The script test runner and its comment syntax. A minimal end-to-end path (an expression with `i32`, `f32`, booleans, and strings is parsed, checked, compiled with the Class-File API, verified, run, and printed) proving the pipeline and the test suite.
1. **Core language.** Typed variables with inference, control flow, functions, the numeric rules, the deterministic math library, compile diagnostics with positions and snippets, multiple errors per run, line numbers and local variable names in generated classes.
2. **The VM.** Engine and VM split, persistent global state held in the VM, incremental definitions and their redefinition rules, snippet evaluation with expected result types, the snippet cache and its invalidation, unloadable classes, background compilation with on-thread installation, the VM-owned random generator.
3. **Java integration.** Declaring classes on the engine, member narrowing, native calls and field access, the leak rules, the constant-pool enforcement test, type mapping for the other Java primitives, the trap model for runtime errors including Java exceptions and their optional mapping to results.
4. **Data types.** Value structs with scalarised locals, sum types, option and result, pattern matching with exhaustiveness, operator definitions, the built-in vector types, record mapping at the Java boundary.
5. **Collections and data layout.** Struct arrays in structure-of-arrays form, host-owned columns, sum types in columns, lists, maps, the stale-handle rules.
6. **Modules, functions as values, events.** Module isolation with imports and exports, the global scope rules, per-module attribution, function values and anonymous functions, event registration and dispatch, script functions as Java functional interfaces.
7. **Serialization and hot reload.** The binary format, codecs for Java values, stable function identity, schema evolution, hot reload on the same mechanism, golden files and hostile-input tests.
8. **Limits and fault handling.** Execution budget, call depth, allocation and VM size limits, transactional calls, per-module fault hooks, adversarial tests.
9. **Tooling and performance.** Inspection, timing, change notifications, the compiler API for editors, the console path, debugger confirmation, the cold-snippet measurement and its consequence, a performance pass driven by the benchmark.
10. **Coroutines.** State-machine transformation, waiting and resuming under host control, suspended coroutines in saved state.

## Report at the end of a run

When the milestone is finished, or when you stop to ask the user, report:

- the milestone and its status, and what now works that did not before;
- the decisions made in the design, in a few lines each, with pointers to the documents;
- the outcome of each review phase: rounds used, blockers found and how they were resolved, and "should fix" findings you deferred;
- test status (`mvn verify`, CI, number of script test files added), benchmark numbers that changed, and whether the commits were pushed;
- anything implemented but not verified by a test, anything fragile, and anything the next milestone should know.

Say plainly where something is missing.
