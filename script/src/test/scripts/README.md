# The script test suite

Each `.script` file here is a test: a small program whose comments state what must happen when it runs. The runner
(`ScriptSuiteTest`) compiles and runs every file against the standard test engine and compares the outcome with the
expectations. Adding a test means adding a file; nothing else needs to change.

The test engines declare the fixture classes of the test package `be.imgn.script.testsuite.fixtures`, whose test
`FixtureClassesTest` makes Surefire open that package to script class loaders. So to run the suite alone, run that
test with it: `./mvnw test -pl script -Dtest='ScriptSuiteTest,FixtureClassesTest'`.

## Layout

One directory per language area (`arithmetic/`, `comparison/`, `literals/`, `structs/` for struct declarations and
values, `operators/` for the operators structs and sum types define, `enums/` for sum types, `options/` for `Option`
values, `results/` for script `Result` values (`java/results/` for mapped Java calls), `unit/` for the empty type
`()`, `never/` for code whose end cannot be reached, `patterns/` for the patterns of `match` and `if let`
(`java/patterns/` for type patterns and Java enum constants), `match/` for `match` itself, `iflet/` for `if let` on
script values (`java/iflet/` for Java values), `vectors/` for `vec2`, `vec3`, `vec4` and `quat`, their operators and
their methods from `dot` to `slerp`, `collections/` for arrays, lists and maps, one directory per subject: `types/`,
`literals/`, `arrays/`, `lists/`, `maps/`, `values/` for value semantics and holder counts, `iteration/`, `aliases/` for
`for var` loops and what they pin, `loans/` for pinned collections passed to calls, `equality/`, `text/`, `searching/`
for `indexWhere`, `find` and `any`, `removeWhere/`, and `sorting/` for `sort` and `sortBy` and their descending forms;
`functions/` for functions, with `values/` for function types and functions used as values, `lambdas/` for lambdas,
their forms, types and frames, `captures/` for what lambdas capture and how the captures are counted, and `scoped/` for
lambdas passed to script calls as scoped values, which `ScopedValueCoverageTest` also runs with the borrow checker
off; `java/callbacks/` for script functions passed to Java; `java/hostarrays/` for host arrays; `java/exposedonly/` for
engines that show only exposed members; `modules/` for files
of several modules, with `exports/` for what a module exports, the rule that an export uses no private type, and
what its importers may do with each export, `imports/` for the forms of `import`, the names they bind, and calls,
values, reads and traps across modules, `loadOrder/` for modules loaded together: their order, cycles, and the
errors and traps of a batch, and `folders/` for modules in folders: dotted names, the imports of nested modules, the
order of their batches, and the host, reloads and restores naming them, and `rules/` for what an engine forbids
modules: module state, `global` declarations and imports outside a rule; `globalscope/publishing/` for what modules
publish into the global scope (`export global`), its use by other modules, snippets and the host, and the conflicts of a published path, and
`globalscope/replacement/` for a module replacing a function the host permits it to; `events/` for events, with
`handlers/` for declared handlers: their form, parameters, place and body, `dispatch/` for raises and the order
handlers run in, nested and recursive raises included, `traps/` for handler traps under each policy of the host's
listener and what a trap leaves pinned or borrowed, and the allowance of 8 reported traps per module and dispatch, and
`subscriptions/` for subscriptions: the `Subscription` type and
its rules, `subscribe` and `cancel`, their order among declared handlers, the changes a handler makes during a
dispatch, and the subscriptions of a failed installation), `saves/` for saves and restores in the middle of a
file (`// setup: save and restore`): values of every kind, sharing, subscriptions, the generator, host arrays,
fixture objects and coroutines, and saves of chosen modules (`// setup: save modules ... and restore`), one behaviour
per file, and `evolution/` for restores of changed code (`// restore:`):
one file per kind of mismatch, its report when unresolved and the effect of each answer; `reload/` for reloads of
modules in the running VM (`// reload:`): batches, additions, rollback, handlers, retired functions, cycles and
coroutines, with `evolution/` for one file per kind of mismatch a reload meets;
`limits/` for the resource limits of a metered
engine, one directory per limit: `budget/` for the execution budget, its charges at entries, heavy branches and every
kind of loop, the line its traps are reported at, and the charges of runtime work: string operations, searches,
creations, copies, shifts, sorts, `removeWhere`, subscriptions and the metered map index (colliding keys, rebuilds,
removals inside a cluster), each with data large enough that only its charge stops it, and a coroutine's budget per
resume and the tick's share of each starting module;
`size/` for the VM size: what each place that holds data adds
and takes back, growth over many calls, and the trap's point; `depth/` for the call depth: recursion through every
call path, the counted twins of the `StackOverflowError` fallback's files at the same lines, and the depth a call
gives back; `events/` for event dispatch under limits: the subscription cap and what frees or keeps a
subscription, a script raise's scan and budget trap, and storms of trapping handlers (a host raise's per-module
shares, which no suite file can make, are `FaultIsolationTest`'s), and the cap of coroutines per starting module; `allocation/` for the allocation budget and the caps:
the byte charges of growth, strings, creations,
copies, maps and sort scratch, a cleared list's copies, kept substrings against the VM size, and the longest collection
and string, checked before anything is built; `transactions/` for transactional calls
(`// setup: transactional`): what a rollback restores, through every kind of holder, coroutines started, resumed
and cancelled included, what a commit keeps, and what a
rollback does not undo; `faults/` for fault counts and disabled modules (`// setup: disable`, `// expect faults:`): every
way into a disabled module's code, its skipped handlers, its readable data, and which traps count, once, against
which module, coroutines held by a disabled module and the traps of a tick; `inspection/` for the inspection text of each kind of value (`// inspect:`), one text form per file,
and the definitions a module and the global scope list, the live coroutines (`// inspect: <coroutines>`); `watches/` for change notifications (`// setup: watch`):
changes in functions, handlers, snippets and initialisers, field paths, unchanged values, a trap, a transaction's
rollback, a reload and a tick's coroutines; `console/` for snippets in a module's scope (`// snippet in MODULE: TYPE`): private reads,
writes, calls and types, imports and globals, the snippet's diagnostics, a trap, a value after a loop that never
ends, a disabled module and a coroutine started from the console; `coroutines/` for coroutines (`// advance:`): starts, waits (`wait until` too), the frame variables a
wait keeps, of every kind, waits in loops, arms and nested blocks, handles, `done` and `cancel`, joins (`wait handle;`,
`wait f(args)`) and the results they take, the cascades of an end, traps in ticks and starts, and the clock in ticks
(`// setup: engine ticks per second N`): `wait n ticks;`, waits in seconds rounded to ticks, and waits of no ticks or
that never end.
A file is named for its behaviour in lower camel case, such as `integerDivisionByZero.script`: the name must be a valid module name (an identifier that is not a keyword), because
the file is loaded as a module of that name.
Only `.script` files and this README may live under this directory.

## Directives

Directives are line comments. A comment is a directive when, after `//` and optional spaces, it starts with the word
`expect`, `setup`, `module` or `snippet` followed by a space or a colon, or with `reload`, `restore`, `inspect` or
`advance` followed by a colon. A directive that does not parse fails the test, so a typo cannot silently drop an
expectation. Ordinary comments must therefore not start with those words, nor with `reload:`, `restore:`, `inspect:`
or `advance:`.

| Comment                                    | Meaning                                                                    |
|--------------------------------------------|----------------------------------------------------------------------------|
| `// expect: text`                          | the program prints the line `text` (everything after `expect: `, trailing whitespace removed; `// expect:` alone is an empty line) |
| `// expect escaped: a\tb`                  | the same, with the text written using the language's string escapes (`\t`, `\r`, `\\`, `\u{20}`...) |
| `// expect error E0202: message`           | compilation reports this error, with exactly this message, starting on the comment's line |
| `// expect error E0002 at 3:14: message`   | the same, at an explicit line and column (for errors where no trailing comment is possible) |
| `// expect warning W0001: message`         | the same for a warning, optionally with `at line:column`                   |
| `// expect trap: integer division by zero` | the program traps with this description, and the innermost script frame is on the comment's line |
| `// expect install trap: ...`             | the installation of the comment's module section traps with this description, the innermost script frame on the comment's line; the file goes on (see below) |
| `// expect trap owner: NAME`              | the expected trap's `budgetOwner()` is the module `NAME`, the module its call's budget was granted to (see below) |
| `// expect trap function: KIND MODULE NAME` | the expected trap's `function()`, the innermost script function, has this kind, module and name (see below) |
| `// expect trap entry: KIND MODULE NAME`  | the expected trap's `entryPoint()` has this kind, module and name (see below) |
| `// module: name`                          | starts a new module section (see below)                                    |
| `// setup: load together`                  | the file's module sections load as one batch, in dependency order (see below) |
| `// snippet: TYPE`                         | starts a new snippet section, `TYPE` one of `i32`, `i64`, `f32`, `bool`, `string`, `void` and `any`, or a fixture record (see below) |
| `// snippet in MODULE: TYPE`               | starts a snippet section evaluated in the scope of the installed module `MODULE` (see below) |
| `// setup: variable PATH: TYPE = VALUE`   | the host defines a global variable (`vm.defineVariable`) (see below)       |
| `// setup: readonly PATH: TYPE = VALUE`   | the host defines a read-only global variable (`vm.defineReadOnlyVariable`) |
| `// setup: object PATH = CLASS(ARGS)`     | the host defines a global variable holding a new object of a fixture class (see below); `// setup: readonly object ...` a read-only one |
| `// setup: constant PATH: TYPE = VALUE`   | the host defines a global constant (`vm.defineConstant`)                   |
| `// setup: function FIXTURE [as PATH]`    | the host defines a fixture host function (`vm.defineFunction`) under its name or `PATH` (see below) |
| `// setup: seed N`                        | the host seeds the VM's random generator (`vm.random().seed(N)`), `N` a decimal `long` |
| `// setup: permit replacement PATH by MODULE` | the host permits the module `MODULE` to replace the function at `PATH` (`vm.permitReplacement`) (see below) |
| `// setup: event traps continue` or `stop` | the host sets a listener of event handler traps that prints each and returns, or rethrows it (see below) |
| `// setup: disable NAME` or `enable NAME` | the host disables or enables the module `NAME` (`vm.disableModule`, `vm.enableModule`); a restore enables every module, so a round trip binds neither again |
| `// expect faults: NAME=N ...`         | at the end of the file, each module named has the fault count `N` (`vm.faultCount`); at most one per file |
| `// setup: metered`                       | the file runs on a metered engine (see below) |
| `// setup: engine EDIT`                   | the file runs on an engine of its own, which differs from the standard one by `EDIT` (see below) |
| `// setup: limits NAME=VALUE ...` or `none` | the host sets the VM's limits, the components named and the others unlimited (see below) |
| `// setup: transactional`                 | each snippet section runs in a transaction of its own (`vm.transaction`); a trap rolls it back (see below) |
| `// setup: hostarray PATH: TYPE = [...]` | the file's engine declares a host array, which the host binds to new arrays holding the elements (see below) |
| `// setup: class CLASS OPTIONS`           | the file's engine declares the fixture class with these options (see below) |
| `// setup: struct RECORD [as NAME]`       | the file's engine declares the fixture record as a struct, under its simple name or `NAME` (see below) |
| `// setup: record RECORD as STRUCT`       | the file's engine maps the fixture record to the struct `STRUCT` (see below) |
| `// setup: save and restore`             | the host saves the VM, restores the save into a new VM with the same bindings and fixture objects, checks it, and goes on there (see below) |
| `// setup: save modules A, B and restore` | the same with a save of the state of the modules named only (`vm.save(Set)`) (see below) |
| `// setup: migration ANSWER`             | the restores of the file answer a mismatch with `ANSWER` (see below)        |
| `// setup: no round trip: REFUSAL`       | the round trip of the file's end state fails with `REFUSAL`, which the host checks (see below) |
| `// reload: name`                        | starts a section holding the new version of the module `name`, or a module to add; consecutive ones form a batch the host reloads in the running VM (`vm.reload`) (see below) |
| `// restore: name`                       | the same for a batch the host restores into a new VM from a save of the running one, with the modules' texts as the batch changes them (see below) |
| `// restore: name removed`               | a section without code: the batch's restore leaves the module `name` out (see below) |
| `// expect reload error: message`        | inside a reload batch: the reload fails with this message, the VM saving the same bytes before and after (see below) |
| `// expect restore error: message`       | inside a restore batch: the restore fails with this message, and the file goes on in the VM it saved (see below) |
| `// setup: restore engine EDIT`          | the engine of the file's restore batches differs from the file's by `EDIT` (see below) |
| `// inspect: NAME`                       | after its section, the host prints `NAME: TYPE = TEXT`, the definition `NAME` as `vm.inspect()` gives it (see below) |
| `// inspect: <coroutines>`               | after its section, the host prints each live coroutine as `vm.inspect()` gives it (see below) |
| `// setup: watch PATH [in MODULE]`       | the host watches the global `PATH`, or the variable `PATH` of `MODULE` (`vm.watch`), and prints `changed PATH` each time the watch fires (see below) |
| `// advance: SECONDS [xN]`               | after its section, the host advances the VM by `SECONDS` (`vm.advance`), `N` times (default 1) (see below) |
| `// advance: COUNT ticks [xN]`           | after its section, the host runs `COUNT` ticks (`vm.advanceTicks`), `N` times (default 1), on a clock in ticks |
| `// expect coroutines: N`                 | at the end of the file, `N` coroutines live: running or suspended; at most one per file |

**Output.** Each call of `print` may print several lines: the printed text is split at every `\n`, empty lines
included. `print("a\n")` prints `a` and an empty line. The expected lines are compared, in file order, with all the
lines the file's modules and snippets print, and the result lines of its snippet sections.

**Directive detection.** The first `//` of a line starts its comment, so a line such as
`print("http://x"); // expect: http://x` holds no directive: its comment is `x"); // expect: http://x`. The test then
fails on the unexpected output rather than passing silently, but put such an expectation on a line of its own.

**Module sections.** A file is one module named after the file, unless it contains `// module: name` lines (alone on
their line), each starting a module of that name. A name may be dotted, as the module of a script in a folder is
(`// module: monsters.skeleton`, the script `monsters/skeleton.script`), and so may every module a directive names:
`// snippet in MODULE: TYPE`, `// reload: MODULE`, `// restore: MODULE`, `// setup: disable MODULE`, `// setup: watch
PATH in MODULE`, `// setup: permit replacement PATH by MODULE`, `// expect faults: MODULE=N`, `// inspect:
MODULE.NAME` and the migration answers on modules. Text before the first section is a module named after the file if
it holds anything besides blank lines and comments. Modules load into one VM in file order; line numbers in
diagnostics and traps are those of the file, and the source name is the file's path relative to this directory, each
section's module being named by its directive, not after that path.

**Failed installations.** `// expect install trap: DESCRIPTION` expects the installation of the module section it is
in to trap with that description, the innermost script frame on the comment's line (milestone 6 design 2.5): the
module's name is freed and the slots of its functions retired, and the runner checks the VM's counts, then goes on
with the next section, which may use what the failed module gave Java. At most one per module section; not in a
snippet section, nor in the comment-only text before the first section. A file with install traps expects no error,
and an `expect trap` comes after its last install trap.

**Loading together.** `// setup: load together`, before every section, every other setup directive and all code,
loads the file's module sections as one batch, as `vm.loadAll` does (milestone 6 design 6.4): at the first module
section, after the setup steps of every module section in file order, the runner compiles all of them together, each
after the modules it imports and otherwise in the order of their names (language 11.3), whatever their order in the
file, then installs them in that order; later module sections are not loaded again. So modules print in that order,
which the `expect:` lines follow; snippet sections run where they stand. Errors of the batch are compared like any
file's; a cycle reports E0304 on each of its imports, and nothing is compiled. An install trap ends the batch: the
trapping module and the modules after it in that order are not installed, and the runner goes on with the next snippet section only. A file that loads together has at least two module sections.

**Snippet sections.** A `// snippet: TYPE` line (alone on its line) starts a snippet section instead: its text, up to
the next section line, is evaluated as a snippet in the VM, after the sections before it, as `vm.snippet` or
`vm.evaluate` would. `TYPE` is the result it must produce: `i32`, `i64`, `f32`, `bool` or `string`, `void` for a
statement block, `any` for no stated type (`vm.evaluate`), or the simple name of a fixture record (see "Fixture
records") for a value of its struct, returned as that record (`ScriptType.of(Position.class)`). The runner prints the
text form of the result as one output line, as `print` would, and nothing for a snippet without a value, so `// expect:`
lines check results. A record, which a typed snippet of a record or an `any` snippet whose value is a struct with a
primary record returns, prints as its simple name and its components in order, each as a script prints a value of its
type, a nested record the same way: `Position(1.0, 2.0, 3.0)`. A snippet whose result is any other Java object, or a
record with a component of a class type (`Placement.owner`), which `print` rejects, fails the test. Diagnostics and
traps are compared like a module's, at file lines; a trap's frame names the module `<snippet>`, and only its line is
checked. Each section is compiled afresh, bypassing the snippet caches (their keys hold the text only), so caching is
tested from Java (`SnippetsTest`, `SnippetCacheTest`), not here. A setup directive between two sections runs between
them, so a later snippet shows what its text means after a redefinition. A `// snippet in MODULE: TYPE` line starts a
section compiled in the scope of the installed module `MODULE`, as `vm.evaluateInModule` and the console compile a line:
it sees the module's private names, and runs as the module's code (budget, faults); `MODULE` is a module a section
before it installed.

**Setup directives.** A setup directive stands alone on its line and defines a global, or seeds the VM's random
generator, for the sections run after it, through the VM's public API. `PATH` is a global name, dotted or not
(`gold`, `character.current.MOD`); `TYPE` is `i32`, `f32`, `bool`, `string` or the name of a fixture class (see
below), followed by `?` for a nullable `string` or class type (`Hero?`); `VALUE` is one literal of that type written
as in a script, with a `-` before a negative number and the language's escapes in a string (`"tab\there"`), or `null`
for a nullable type. A variable of a class type is either nullable and starts as `null`, or holds an object: `//
setup: object PATH = CLASS(ARGS)` defines a variable of the fixture class `CLASS` holding a new object, made with
the public constructor that takes the arguments `ARGS`, literals of `i32`, `f32`, `bool` and `string` separated by
commas (`// setup: object hero = Hero("Aria")`, `// setup: object probe = Probe()`), and `// setup: readonly object
PATH = CLASS(ARGS)` a read-only one. Constants are of type `i32`, `f32`, `bool` or `string` only. A variable may also be
of the type of a fixture record (see "Fixture records"), named by its simple name, never nullable (`Position?` is
rejected), and its value is then a parenthesised list of the record's components in order, each written as for its
type: a number, `true` or `false`, a quoted string, `null` for a component annotated `@Nullable`, `Hero("Aria")` for
a component of a fixture class (as in `// setup: object`), and a nested record as a parenthesised list, or `null`
when it is nullable: `// setup: variable placement: Placement = ("gate", (1.0, 2.0, 3.0), Hero("Aria"), null)`. The
record is built when the file is read; the host defines the variable with `ScriptType.of(RECORD)`. A definition the VM
rejects fails the test with the VM's exception. A directive is performed just before the module
or snippet section that follows it runs, so it must come before the first line of code of its section, or between
sections; in a file without section lines, all setup directives come before the code. A directive inside a
section's code, or with no section after it, fails the test. Several directives before one section are performed in
file order; a directive between two sections runs after the first one has run, so a later section can see a
redefinition.

**Host arrays.** `// setup: hostarray PATH: TYPE = [v1, v2, ...]` gives the file an engine of its own, which
declares the host array `PATH` of `TYPE` (`Engine.Builder.declareHostArray`, milestone 5 design 6): `i32`, `f32` or
`bool`, with literal elements (`// setup: hostarray scores: i32 = [1, 2, 3]`), or a fixture record of a struct, with
elements written as a variable's value (`// setup: hostarray particles: Particle = [((0.0, 0.0, 0.0), (1.0, 0.0,
0.0), true)]`); `[]` is empty. The engine declares the host array of every such directive of the file, after the
structs; the directive itself is performed as the other setup directives are, binding the host array to new arrays,
one per column, holding the elements (`vm.hostArray(PATH).bind`), its length their number. The fixture functions
`hostArrays.*` change those arrays while scripts run.

**Save and restore.** `// setup: save and restore`, a setup directive performed as the others are (above), has the
host save the VM (`vm.save()`), create a new VM of the file's engine, perform again on it every setup directive
performed so far that declares a host binding (variables, objects, functions, host arrays, replacement permissions,
event trap listeners; not `seed`, whose generator the save holds), restore the save into it with the modules
installed so far, compiled once (`vm.restore`), then check the new VM: `VmInvariants`, and that saving it gives the
bytes it was restored from. The file goes on in the new VM. The new VM gets the **same** fixture objects as the first
(milestone 7 design S14): an object directive binds the object it made for the first VM, and host arrays are bound to
the same Java arrays, so host state continues across the restore. A file that loads its modules together cannot save
and restore between them. A restore or a check that fails fails the test with the directive's line.
`// setup: save modules A, B and restore` does the same with a save of the state of the modules named only
(`vm.save(Set)`), restored with every module installed so far, the others restoring as modules new to the save; the
check is then that the restored VM saves the same bytes of the same modules.

**Migration answers.** `// setup: migration ANSWER` adds an answer to the migration of the file's restores and reloads
(milestone 7 design 16.6), as a setup directive performed as the others are: each mismatch takes the answer of the
first such directive performed so far that names it, else `Migration.DEFAULT`'s. `ANSWER` is one of:

| Answer                                   | Mismatch                       | Resolution                    |
|------------------------------------------|--------------------------------|-------------------------------|
| `drop module m`, `rename module m to n`  | `ModuleMissing`                | `drop`, `rename`              |
| `drop variable m.x`, `rename variable m.x to y` | `VariableMissing`     | `drop`, `rename`              |
| `reset variable m.x`, `convert variable m.x by CONVERTER` | `VariableTypeChanged` | `reset`, `convert`    |
| `drop host variable p`, `rename host variable p to q` | `HostVariableMissing` | `drop`, `rename`          |
| `reset host variable p`, `convert host variable p by CONVERTER` | `HostVariableTypeChanged` | `reset`, `convert` |
| `drop type m.T`, `rename type m.T to U`  | `TypeMissing`                  | `drop`, `rename`              |
| `drop field m.T.f`, `rename field m.T.f to g` | `FieldMissing`          | `drop`, `rename`              |
| `replace field m.T.f with VALUE`         | `FieldAdded`                   | `replace`                     |
| `reset field m.T.f`, `convert field m.T.f by CONVERTER` | `FieldTypeChanged` | `reset`, `convert`         |
| `rename variant m.T.V to W`              | `VariantMissing`               | `rename`                      |
| `rename function m.f to g`, `rebind m.f to g`, `unavailable m.f`, `cancel function m.f` | `FunctionMissing` | `rename`, `rebind`, `unavailable`, `cancel` |
| `accept m.f.<lambda>#1`, `unavailable m.f.<lambda>#1` | `LambdaSubstituted` | `accept`, `unavailable`      |
| `cancel event e`, `rename event e to f`  | `EventMissing`                 | `cancel`, `rename`            |
| `replace codec C with VALUE`             | `CodecMissing`                 | `replace`                     |
| `replace enum E.K with VALUE`            | `EnumConstantMissing`          | `replace`                     |
| `drop value PATH`, `replace value PATH with VALUE` | `ValueRejected`    | `drop`, `replace`             |
| `drop host array a`                      | `HostArrayMismatch`            | `drop`                        |
| `cancel coroutine m.f`, `reset coroutine m.f` | `CoroutineChanged`      | `cancel`, `reset`             |

A target is named as the mismatch names it: `rename type m.T to U` (`U` in the module of `m.T`, or `n.U`), `rebind m.f
to g` (`g` in the module of `m.f`, or `n.g`), a lambda or handler with its ordinal (`m.make.<lambda>#1`, `m.on
tick#1`). A target is one word, but the name of a function (`m.<module initialiser>.<lambda>`, `m.on named.<lambda>`)
and the path of a value, which may hold spaces; the answer is split at its last `to`, `by` or `with`. `CONVERTER` is
`double` (doubles an `i32` or an `f32`), `float` or `int` (converts a number), `text` (the text of any value) or
`failing` (throws, so that the value is rejected). `VALUE` is `null`, a literal of the setup directives, or a constant
of a fixture enum (`Direction.EAST`). An answer with an unknown converter or value fails the test when the file is
read. Each mismatch left unresolved and each entry of a restore's or a reload's report is printed as `migration:
DESCRIPTION`, so `expect:` lines check them; `ScriptSuiteCoverageTest` requires a script showing each kind of
mismatch on each route it occurs on, and one giving each kind of resolution.

**Reloads and restores of changed code.** `// reload: name` and `// restore: name` start batch sections (milestone 7
design 16.6): each holds the new version of the module `name`, or a module the batch adds, and the consecutive ones of
one route form a batch, which runs when the file reaches it. The setup directives before a batch's first section are
performed before the batch (migration answers among them); none may stand between its sections, a module appears once
in a batch, and a file that loads its modules together has no batches.

- A **reload** batch compiles its modules against the VM's definitions (`Engine.compileReload`, so a cycle with a
  replaced module is E0304) and reloads them in the running VM with the file's migration (`installReload`). Compile
  errors are expected as in any section, and end the file. After the batch the VM keeps its invariants and every
  module's state agrees with its schema; a reload that fails must leave the VM saving the same bytes as before, and
  the file goes on in it.
- A **restore** batch saves the running VM, makes a new VM of the restore engine, binds it as the file's setup
  directives bound the first (a setup directive before the batch that defines a path replaces its earlier binding:
  that is how a host variable changes), compiles every module with the batch's texts, a `// restore: name removed`
  section leaving its module out, and restores the save with the file's migration. On success the file goes on in
  the new VM; on failure, in the VM it saved, unchanged.
- `// expect reload error: message` or `// expect restore error: message` inside a batch's section expects the
  batch to fail with exactly that message (an unresolved migration's is its first line: `the save does not match the
  current code (2 unresolved):`); a batch that fails without one fails the test, and so does one that expects a
  failure but succeeds or never runs. A batch expects at most one error.

**Restore engine.** `// setup: restore engine EDIT`, before every section, every other setup directive and all code,
changes the engine of the file's restore batches, so that a restore meets what only a changed engine causes (a reload
keeps the engine). The file needs a restore batch. `EDIT` is one of `class CLASS OPTIONS` (as `// setup: class`,
replacing the file's directive for that fixture), `without event PATH`, `event PATH: TYPE, ...` (`i32`, `f32`,
`bool`, `string` or a fixture class), `without codec NAME`, `without hostarray PATH`, `unsaved hostarray PATH`
(declared but not saved) and `hostarray PATH: TYPE = [...]` (declared with this element type instead of the file's,
and bound to these elements rather than to the running VM's arrays), `with random` and `without random` (with or
without the built-in random generator, whatever the file's engine has), `ticks per second N` and `seconds` (a clock
of `N` ticks per second, or a clock in seconds, whatever the file's engine has).

**Engine options.** `// setup: engine EDIT`, before every section, every other setup directive and all code, runs the
file on an engine of its own, built as the standard one but for `EDIT`, which a file may repeat with different edits.
`EDIT` is `without random`: an engine without the built-in random generator (`Engine.Builder.builtInRandom(false)`),
on which every use of `random` is E0314, and whose saves hold no generator state; or `exposed members only`: an
engine on which scripts see only the members of fixture classes that the file's class directives expose
(`Engine.Builder.exposedMembersOnly(true)`), every other fixture class being a type without members; or `ticks per
second N`: an engine whose clock counts `N` ticks per second (`Engine.Builder.ticksPerSecond(N)`), which the file
advances with `// advance: COUNT ticks`; or `no module state`: an engine on which a top-level `var` is E0316 and a
`coroutine fn` E0317 (`Engine.Builder.moduleState(false)`); or `no global declarations`: an engine on which every
`export global` is E0318 (`Engine.Builder.globalDeclarations(false)`); or `restrict imports PREFIX to A, B`: an engine
with an import rule (`Engine.Builder.restrictImports(PREFIX, A, B)`), one or more importable prefixes separated by
`, `, on which an import outside it is E0319. The file's restore batches use the same options, unless a
`// setup: restore engine` edit of the random generator or of the clock says otherwise. Any other edit fails the test.

**Round trip of every file.** After the last section, the host saves the file's end state, restores it into a new VM as
`// setup: save and restore` does, and checks the new VM, without running anything in it. A failure fails the test,
unless the file starts with `// setup: no round trip: REFUSAL`, before every section, every other setup directive and
all code: `REFUSAL` is the start of the message of the save's or the restore's exception, and a round trip that fails
otherwise, or does not fail, fails the test, so no file stays out silently. A comment above the directive says why the
file cannot round-trip. Opted out today: the two files whose state holds an object of the inaccessible fixture class
`Lair`, which has no codec (`cannot save: no codec for ...`).

**Fixture codecs.** Every test engine declares a codec for each fixture class that is not an enum, named after the
class's simple name (`FixtureCodec`), so that scripts may keep their objects in VM state: it writes an object as its
id among the Java objects the file's VMs saved so far, and reads the id back as the same object (milestone 7 design
S14). Enum constants save by name, without a codec. The host arrays of `// setup: hostarray` are opted into saves
(`saveHostArray`), so their columns are saved and restored too.

**Fixture functions.** `// setup: function FIXTURE` defines one of the test host's fixture functions, under
its own name or, with `as PATH`, under `PATH` (`// setup: function add as dice.add`). An unknown fixture fails the
test. The fixtures are:

| Fixture                      | Behaviour                                         |
|------------------------------|---------------------------------------------------|
| `add(i32, i32) -> i32`       | the sum of its arguments                          |
| `half(f32) -> f32`           | its argument divided by 2                         |
| `isEven(i32) -> bool`        | whether its argument is even                      |
| `greet(string) -> string`    | `Hello, ` followed by its argument and `!`        |
| `requireMonster(string)`     | nothing for `skeleton`; for another name, throws a `HostFunctionException`, `no monster named 'NAME'`, which is the trap's message |
| `sumAll(Array<i32>) -> i32`  | the sum of the elements of its argument, received as an `int[]` copy |
| `joinAll(Array<string>) -> string` | the elements of its argument, received as a `String[]` copy, joined with `,` |
| `log(string)`                | prints `log: ` followed by its argument           |
| `rollDie(i32) -> i32`        | a roll of a die with that many sides, from the VM's generator: `random.range(1, sides)` |
| `fail()`                     | throws an `IllegalStateException` (a `java exception` trap) |
| `nullString() -> string`     | returns `null` (a `java returned null` trap)      |
| `newCounter(i32) -> Counter` | a new `Counter` holding its argument              |
| `counterValue(Counter) -> i32` | the counter's value                             |
| `incremented(Counter) -> Counter` | adds one to the counter and returns the same counter |
| `describe(Entity) -> string` | the simple name of the object's Java class, a space and its name: `Hero Aria` |
| `nameOf(Named) -> string`    | the name                                          |
| `nullHero() -> Hero`         | returns `null` (a `java returned null` trap)      |
| `probeReceive(Probe, string)` | gives the text to the probe                      |
| `probeReceived(Probe) -> string` | what the probe received, in order, separated by `, ` |
| `callTwice(Callback)`        | runs the callback, a function the script passes as the host functional interface `Callback`, twice |
| `callingBack() -> Failing`  | a `Failing` whose `callBack(module, function)` calls that exported function of the VM, without arguments |
| `advance(f32)`               | advances the VM by that many seconds (`vm.advance`), as the host does between frames, from inside the call: a nested host entry, so its tick shares the call's budget, and inside a transaction's action it is rolled back with it |
| `spawnPoint() -> vec3`       | the record `Position(1, 2, 3)`                    |
| `offset(vec3, f32) -> vec3`  | the record `Position` of each component of its first argument, received as a `Position`, plus the second |
| `nullPosition() -> vec3`     | returns `null` for a `Position` (a `java returned null` trap) |
| `statsOf(i32) -> Stats`      | the record `Stats(n, n * 2)`                      |
| `hostArrays.setLength(i32)`  | sets the length of each host array the file binds (`HostArray.setLength`); the host's `IllegalStateException` during a loop or a loan is a `java exception` trap |
| `hostArrays.rebind()`        | binds each host array the file binds to copies of its arrays, keeping its length (`HostArray.bind`); refused as `setLength` is |
| `hostArrays.setX(i32, f32)`  | writes the `f32` at the index of the first `f32` column of each host array the file binds, as the host writes its own arrays |
| `resetSpawn()`               | sets the global variable `world.spawn` to `Position(0, 0, 0)` through `vm.variable`'s handle, while the script runs |
| `spawnText() -> string`      | the text form of the record the global variable `world.spawn` holds, read through `vm.variable`'s handle while the script runs, as `Record.toString` gives it: `Position[x=1.0, y=2.0, z=3.0]` |
| `check()`                    | runs `VmInvariants`' mid-call checks from inside the script calling it: each counted object's holders at least what the VM's roots and the pin stack's protections hold, a storage's pins and loans as the pin stack says, the arena's top as many as the pin stack's scoped entries, no reachable function value scoped or popped, and no counted object reaching itself; the scripts that change collections define it as `invariants.check` and call it between statements |

**Replacement permissions.** `// setup: permit replacement PATH by MODULE` has the host permit the module `MODULE`
to replace the function at `PATH` (`vm.permitReplacement`) when it runs, as the other global directives do
(above), so that a module section after it may publish a function of the same type at that path (`export global
fn`), which replaces it. A malformed directive fails the test, and so does a refused permission.

**Metering and limits.** `// setup: metered`, before every section and all code, runs the file on a metered engine
(milestone 8 design MS1): the metered standard engine, or a metered engine of its own when the file has class
directives. `// setup: limits NAME=VALUE ...` sets the VM's limits (`vm.setLimits`) when it runs, as the other global
directives do, from the next call from the host: the components named take their values, positive decimals that fit the
component (`executionBudget=10000 callDepth=64 maxVmSize=4096`, and `allocationBudget`, `maxCollectionLength`,
`maxStringLength`, `maxSubscriptions` and `maxCoroutines`), or 0 for `allocationBudget`, which makes every charge trap,
and the others are unlimited, as in `ResourceLimits.NONE`; `// setup: limits none` sets `NONE`. A file with a limits
directive runs metered. The host sets `NONE` on every VM of a metered file before it runs, so a metered file without
limits behaves as an unmetered one. An unknown component, a value that is not positive (but a zero allocation budget)
or does not fit, or a second metered directive fails the test. The classes of metered files are checked by
`MeteringAudit`, not by the digest of the unmetered suite's classes, and `LimitSweepTest` runs every file metered once
more, its own limits included. `DeterminismTest` checks that the charges of the files under `limits/` and of the first
file of each directory (every file with `-Dlimits.sweep=full`) are the same in an interpreted child JVM, after a save
and restore before each snippet, and after a reload of the modules before the snippets. `// expect trap owner: NAME`,
in a file that expects a trap, checks that the trap's `budgetOwner()` is
`NAME`: the module of the function the outermost host entry called, or the module whose initialiser it ran, when that
differs from the module the trap is reported in (milestone 8 design TR2); a trap whose owner is empty fails it. At most
one per file. `// expect trap function: KIND MODULE NAME` and `// expect trap entry: KIND MODULE NAME`, in a file that
expects a trap, check the `ScriptFunction` the trap's `function()` and `entryPoint()` return: `KIND` its kind in lower
case (`function`, `lambda`, `handler`, `coroutine`, `initializer`, `snippet`), `MODULE` its module, and `NAME`, the
rest of the line, its name, as in `// expect trap entry: handler combat on tick`; a trap that names none fails it. At
most one of each per file.

**Transactions.** `// setup: transactional`, before every section, every other setup directive and all code,
runs each snippet section of the file in a transaction of its own (`vm.transaction`, milestone 8 design 10),
its setup directives outside it: module sections are loaded outside any transaction, since a transaction refuses
loads. When a snippet section traps, the transaction rolls the VM's state back, and the runner checks that the VM
then saves the bytes it saved before the section (Java objects and subscriptions by identity, as a reload's round
trip does), that its scheduler of coroutines is as it was (its clock, tick, counts and every coroutine's frame,
which the bytes cannot show: a frame slot out of its live set), and keeps its invariants. Since nothing runs
after an expected trap, the work is in exported functions that snippet sections call, and the output of a file
whose trap ends it comes first, as `expect:` lines before the module sections. A second transactional directive
fails the test. `LimitSweepTest`'s transactional leg runs every file with snippet sections this way too.

**Event traps.** `// setup: event traps continue` has the host set a listener of the traps of event handlers
(`vm.setEventTrapListener`, milestone 6 design 9.5) when it runs, as the other global directives do (above), which
prints each trap as the line `event PATH: DESCRIPTION (module MODULE, line LINE)`, the event's path, the trap's
description and its innermost script frame's module and line, then returns, so that the dispatch goes on with the
next handler; `// setup: event traps stop` sets one that prints the same line, then rethrows the trap, which stops
the dispatch and leaves the raise. Without either, the VM's default applies: every handler runs, then the first trap
leaves the raise. Since a trap's line is a handler's, a file that expects one and output printed after that line
runs puts its `expect:` lines first, before the module sections.

**Fixture classes.** Every test engine declares these classes of the package `be.imgn.script.testsuite.fixtures`
(and the interfaces of `be.imgn.script.CallbackFixtures` and two JDK interfaces, as their rows say), under their
simple names, except those marked as declared only on request, which an engine declares only when a
`// setup: class` directive names them. They are small and deterministic. Scripts reach their objects through
`// setup: object`, host functions and `new`, and use their members. A class marked *unmarked* is outside the
package's `@NullMarked` scope (it carries `@NullUnmarked`), so the reference types of its members are nullable; in
the others they are non-null unless annotated `@Nullable`.

| Class                        | What it is                                                                 |
|------------------------------|----------------------------------------------------------------------------|
| `Named`                      | an interface: `name() -> string`, a default `greeting()` (`I am NAME`) and a static `called(string) -> Named` |
| `Entity`                     | a class, `Entity(string name)`, `name()`, `tag()`, a field `health` (10), `hit(int)`, `copy() -> Entity` (overridden by `Hero`), `asBase() -> BaseObject` (opaque), `sidekick()` (of an inaccessible subclass, seen as `Entity`), statics `named(string)`, `kindOf(BaseObject)` and `tagOf(Tagged)`; its superclass `BaseObject` (with `kind()`) and that class's interface `Tagged` (`tag()`) are **not** declared |
| `Hero`                       | `Hero(string name) extends Entity implements Named`, `copy() -> Hero` (a covariant override) |
| `Villain`                    | `Villain(string name) extends BaseObject implements Named`: its only common superclass with `Entity` and `Hero` is undeclared; `lair()` returns an inaccessible class, seen as an opaque `Object` |
| `Counter`                    | a mutable `int` field `value`, `Counter(int start)`, `increment()`, `add(int)`, `plus(int) -> Counter` (chaining), `get()`, `asLong() -> i64`, a static factory `startingAt(int)` (throws above `LIMIT`) and a constant `LIMIT` (1000) |
| `Probe`                      | `Probe()`, `receive(string)`, `receiveBoth(string, string)` (records `first+second`), `receiveAny(Object)` and `received() -> string`: what it received, in order, separated by `, `; records: `position() -> vec3` (`(1, 2, 3)`), `brokenPosition() -> vec3` (returns `null` though non-null), `maybePosition(bool) -> Option<vec3>` (`(4, 5, 6)`, or `null` for `false`), `placement() -> Placement` (`tower` at `(1, 2, 3)`, owned by a `Hero` `Aria`, heading to `(0, 1, 0)`), `brokenPlacement() -> Placement` (whose non-null `at` is `null`), `rotation() -> quat` (`(0, 0, 0.6, 0.8)`), `stats() -> Stats` (`(10, 5)`), `findPosition(string) -> vec3` (`(1, 2, 3)`; `NotFoundException` for `""`), `faulty() -> Faulty` (whose accessor throws); records to Java: `moveTo(vec3)` (records `moved to (x, y, z)`), `aim(Option<vec3>)` (records `aimed at (x, y, z)` or `aimed at nothing`), `aimWith(Option<vec3>, int)` and `aimWith(Option<vec3>, string)` (two overloads with the same script type first; record `aimed at ... with ` and the second argument), `mark(Option<vec3>)` and `mark(int)` (two overloads that differ in script type; record `marked (x, y, z)`, `marked nothing` or `marked number n`), `place(Placement)` (records `placed label at (x, y, z), owned by name, heading to (x, y, z)`, `nobody` and `nowhere` for `null`), `keep(Strict)` (records `kept value`), `locate(Position)` and `locate(AltPosition)` (two overloads of `vec3`, ambiguous) and `turn(quat) -> quat` (the conjugate) |
| `Failing`                    | `Failing()`, `Failing(string reason)` (throws), `failUnchecked()`, `failChecked() -> int` (throws `IOException`), `failDeep(int depth)` (throws an exception without a stack trace), `callBack(string module, string function)` (calls that function of the VM for an object from `callingBack()`, fails otherwise) |
| `Direction`                  | an enum, *unmarked*: `NORTH`, `EAST`, `SOUTH`, `WEST`, `degrees()`, `opposite()` |
| `Lever`                      | an enum: `UP`, `DOWN`, and two constants scripts cannot write, `on` (a keyword) and `HELD$DOWN`, which the static `held()` returns |
| `Nullness`                   | a generic class `Nullness<T extends Entity>`: `holding(string) -> Nullness`, `broken()` (whose non-null `leader` is null), `held()` (type variable result, nullable), fields `companion` (nullable) and `leader`, `maybeHero(bool)`, `maybeName(bool)`, `describe(Hero?)`, `name(Hero)`, `brokenHero()` (returns null though non-null) |
| `Unannotated`                | *unmarked*: `Unannotated(string label)`, `label()`, `hero()`, `describe(Hero)` |
| `Overloads`                  | overloaded members, each returning the Java signature that ran, such as `pick(Hero)` (`made()` for the constructor): constructors `Overloads()`, `(int)`, `(String)`, `(Entity)` and `(Named)`; `arity()`, `arity(int)`, `arity(int, int)`; `number(int)`, `number(float)`; `pick(Object)`, `pick(Entity)`, `pick(Hero)`; `show(String)`, `show(Entity)`; `meet(Named)`, `meet(Entity)`; `greet(Named)`, `greet(Tagged)`; `pair(Entity, Hero)`, `pair(Hero, Entity)`; `maybe(String?)`, `maybe(Hero)`; `either(String?)`, `either(Hero?)`; `describe(Hero?)`, `describe(Entity)`; `wide(long)`, `wide(double)`; `real(float)`, `real(double)`; statics `of(int)`, `of(String)`, `of(Entity)`, `of(Hero)` (`?` marks a `@Nullable` parameter) |
| `Escapes`                    | a generic container `Escapes<E extends Entity>` with the members of the sandbox tests (milestone 3 design 9.3): `Escapes()`, `add(E)` (invisible: unsafe generic) and a field `item` of type `E` (read-only), `last() -> E`, `heroes() -> List<Hero>` (opaque) and static `size(List<?>)`, static `healthKey()` (an opaque `Key<Integer>`) and `set(Key<T>, T)` (invisible), `lastValue()`, `heroArray()` (an opaque `Hero[]`) and static `count(Hero[])`, `type()` (a `Class` as an opaque `Object`), `anything()` (a text as an opaque `Object`), static `load(String)` (a class by name, an opaque `Object`), `loader()` (invisible: a forbidden type), `hidden()`, `exposed()`, `subclassInstance()` (of the undeclared subclass `EscapesSubclass`, seen as `Escapes`, which overrides `hidden()`), fields `special` (an `EscapesSubclass?`, read as `Escapes?`), `disguise` (of the undeclared `Disguise extends Named`, read as `Named?`) and `sidekick` (of an inaccessible class, read-only), `names()` (a `List<String>`, opaque), statics `heroCount(List<Hero>)` and `boundedCount(L extends List<Hero>)` (invisible: unsafe generics), `countAll(Hero...)` (varargs), `inspect(Object)` (`object`) and `inspect(Class)` (invisible), `disguised()` (a `Disguise` named `Mask`, seen as `Named`) and `unmask(Disguise)`; it inherits `hatch()` from its undeclared superclass `EscapeHatch` and `route()` from its undeclared interface `EscapeRoute`, neither visible |
| `Settings`                   | fields that scripts assign: `Settings()`, a static `volume` (5), `favourite` (an `Entity` named `rock`), `title` (`untitled`), a nullable `motto` (`null`), `origin` (a `vec3` record `Position`, `(0, 0, 0)`), a nullable `waypoint` (an `Option<vec3>`, `null`), a `final` `version` (1), and `summary() -> string`, what Java sees: `title (motto), favourite: Class name`, `no motto` for `null`. Every file shares `volume`: set it before reading it |
| `JavaNumbers`                | the Java primitives that are not script types, and `long`, which is `i64`: `JavaNumbers()`, fields `total` (`long`), `ratio` (`double`), `small` (`short`), `tiny` (`byte`), `letter` (`char`, `'A'`) and `scale` (`float`), `fields() -> string` (their values, the `char` as its number), `totalPlus(long) -> long`; statics `sum(long, long) -> long`, `quotient(double, double) -> double`, `echoShort`, `echoByte`, `echoChar` (return their argument), `showLong`, `showDouble`, `showFloat`, `showInt`, `showShort`, `showByte`, `showChar` (return the type and the value Java received, such as `long 5`, the `char` as its number) and a static `long` field `ticks`. Every file shares `ticks`: set it before reading it |
| `GameException`              | a declared exception class (milestone 3 design 6.2), `GameException(string message, int code)`, `code()`, `reason()` (the message); its undeclared subclasses `NotFoundException` (code 404) and `RuleException` (code 400) are mapped by `map` options, as are the undeclared `BadInputException` (with a message), `QuietException` (without one) and `GarbledException` (whose `getMessage()` throws) |
| `Quests`                     | members that throw, for `map` options: `Quests(int level)` (`RuleException` unless positive), `level()`, static `parse(string) -> int` (`QuietException` for `""`, `BadInputException` `not a number: TEXT`), `find(string) -> string` (`the dragon's lair` for `dragon`, `RuleException` for `king`, `NotFoundException` `no quest named NAME` otherwise), `lookup(string) -> string?` (`quest NAME`, `null` for `nobody`; `RuleException` for `king`, `NotFoundException` for `""`), `hero(string) -> Hero` (`NotFoundException` for `""`), `launch(int)` (`RuleException` `cannot launch at N` below 0, `QuietException` at 0, the unmapped `IllegalStateException` above 100), `launched() -> string` (the steps launched, separated by `, `), `pick(int) -> string` and `pick(string) -> string` (`quest X`; `BadInputException` for a negative index or `""`), `riddle(string) -> string` (`riddle NAME`; `GarbledException` for `""`) |
| `Strongbox`                  | an abstract class with a public constructor, `locked() -> Strongbox` (holding `gold`), `contents()`; its package-private superclass `StrongboxBase` has a public `combination()` and a static `CODE`, neither visible |
| `Shape`                      | a sealed interface permitting the final classes `Circle`, `Square` and `Triangle`, without members of its own; the standard engine does not declare `Triangle`, so a `match` over a `Shape` needs a catch-all unless the file declares it |
| `Circle`                     | a final `Shape`: `Circle(int size)`, `size()` |
| `Square`                     | a final `Shape`: `Square(int size)`, `size()` |
| `Token`                      | a sealed class that is not abstract, permitting `Coin`: `Token(int value)`, `value()`; a token may be a plain `Token` |
| `Coin`                       | a final `Token`: `Coin(int value)` |
| `Marker`                     | a sealed interface permitting the final class `Flag` and the record `Pin`, without members of its own |
| `Flag`                       | a final `Marker`: `Flag(string label)`, `label()` |
| `Beacon`                     | a constructor taking records: `Beacon(Placement placement, Option<vec3> signal)`, `description() -> string` (`beacon for LABEL at (x, y, z), heading to (x, y, z)`, `nowhere` for `None`, `, signalling (x, y, z)`, `nothing` for `None`) |
| `Creature`                   | a class whose fields scripts assign a function to: `Creature(string name)`, `name()`, a field `hp` (10), a nullable field `onDeath` (a `Callback`), `die()` (sets `hp` to 0 and runs `onDeath`, if any) |
| `Callbacks`                  | statics taking host functional interfaces: `runNow(Callback)`, `check(IntCheck, int) -> bool`, `visitAll(PositionVisitor)` (visits `(1, 2, 3)` then `(4, 5, 6)`), `shifted(PositionShift, int) -> vec3` (shifts `(1, 2, 3)`), `runCatching(Callback) -> bool` (whether the callback ran without a trap; it catches a `ScriptTrap` as a host does), `choose(IntCheck)` and `choose(Callback)` (return `int check` and `callback`); `applyLong(LongUnaryOperator, long) -> i64`; `refuseDouble(DoubleUnaryOperator)`, `refuseTwoMethods(TwoMethods)` and `refusePredicate(Predicate<Creature>)`, which no script function converts to (E0292; `refusePredicate` visible only with `allowerased`); `Callbacks()`, `store(Callback)`, `runStored()` (runs the stored callback, if any) and `produce(Producer) -> string` |
| `IntCheck`                   | a host functional interface of `be.imgn.script.CallbackFixtures`, `boolean test(int)`: maps to `fn(i32) -> bool` |
| `Callback`                   | the same, `void run()`: maps to `fn()` |
| `PositionVisitor`            | the same, `void visit(Spot)`: maps to `fn(vec3)` |
| `PositionShift`              | the same, `Spot shift(Spot, int)`: maps to `fn(vec3, i32) -> vec3` |
| `Producer`                   | the same, `String get()`: maps to `fn() -> string` |
| `TwoMethods`                 | an interface of `CallbackFixtures` with two abstract methods, which maps to no function type |
| `LongUnaryOperator`          | the JDK's `java.util.function.LongUnaryOperator`, whose method maps to `fn(i64) -> i64` |
| `DoubleUnaryOperator`        | the JDK's `java.util.function.DoubleUnaryOperator`, whose method takes a `double`, which maps to no script type |
| `Predicate`                  | the JDK's `java.util.function.Predicate`, generic: seen after erasure, its method takes an undeclared `Object` |
| `Triangle`                   | a final `Shape`: `Triangle(int size)`, `size()`; declared **only on request**, by `// setup: class Triangle` |

**Class directives.** `// setup: class CLASS [as NAME] [expose m, ...] [hide m, ...] [nullable m, ...]
[nonnull m, ...] [nullmarked] [allowerased] [map m: E, ...]` gives the file an engine of its own, which declares the
fixture class `CLASS` with these options (`ClassDeclaration`'s `name`, `expose`, `hide`, `nullable`, `nonNull`,
`nullMarked`, `allowErasedParameters` and `mapException`) and every other fixture class as the standard engine does.
Words are separated by one space and list items by a comma and a space; each option appears at most once, and at
least one appears, except for a fixture declared only on request: `// setup: class Triangle` alone declares it with
default options. Class directives come before every section, every other setup directive and all code, at most one
per class. A class renamed with `as` goes by its new name in scripts and in the file's other directives. A
declaration the engine rejects (an unknown member name, a name taken) fails the test.
`map member: ExceptionFixture, ...` maps one of the exception fixtures (`GameException`, `NotFoundException`,
`RuleException`, `BadInputException`, `QuietException`, `GarbledException`) to results, for every method of a name
(`new` for the constructors), or for one method or constructor named with the simple names of its parameter types,
separated by a comma only: `map pick(String): BadInputException`. Files without class, struct, record or hostarray
directives share one standard engine, built once per test run.

**Fixture records.** Every test engine also declares or maps these records of the fixture package as structs
(milestone 4 design 8.1), after the classes, in this order (`STRUCTS` in `FixtureClasses`); no record is declared as
a class, so scripts cannot name a record, call `new` on it or test for it in a pattern, only use its struct.

| Record                       | What it is                                                                 |
|------------------------------|----------------------------------------------------------------------------|
| `Position`                   | `Position(float x, float y, float z)`, mapped to `vec3`, first: the primary record of `vec3` |
| `AltPosition`                | `AltPosition(float x, float y, float z)`, mapped to `vec3` after `Position` |
| `Rotation`                   | `Rotation(float x, float y, float z, float w)`, mapped to `quat`           |
| `Stats`                      | `Stats(int hp, int mana)`, declared as the struct `Stats`                  |
| `Placement`                  | `Placement(String label, Position at, @Nullable Hero owner, @Nullable Position target)`, declared as the struct `Placement` with fields `label: string`, `at: vec3`, `owner: Hero?` and `target: Option<vec3>` |
| `Strict`                     | `Strict(int value)`, declared as the struct `Strict`; its compact constructor throws an `IllegalArgumentException` for a negative value |
| `Pin`                        | `Pin(int x, int y)`, a record implementing `Marker`, declared as the struct `Pin`: to scripts no class, so a `match` over a `Marker` needs a catch-all |
| `Faulty`                     | `Faulty(int value)`, declared as the struct `Faulty`; its accessor `value()` throws an `IllegalStateException` |
| `Spot`                       | `CallbackFixtures.Spot(float x, float y, float z)`, mapped to `vec3` after `AltPosition`: the record of the interfaces `PositionVisitor` and `PositionShift`, which live in the package `be.imgn.script` (a host functional interface must be in a package exported to every module), so cannot name `Position` |
| `Particle`                   | `Particle(Position position, Position velocity, boolean alive)`, declared as the struct `Particle` with fields `position: vec3`, `velocity: vec3` and `alive: bool`: the element type of host arrays (columns `position.x`, `position.y`, `position.z`, `velocity.x`, `velocity.y`, `velocity.z`, `alive`) |
| `Blank`                      | `Blank()`, a record without components, declared as the struct `Blank`: a struct without fields, which only the engine can declare (a script struct needs at least one field) |

**Fixtures of the Java tests.** `CallbackFixtures` also holds fixtures that no test engine declares, so scripts of
the suite never see them: `JavaCallbacksTest` declares them on engines of its own, to check from Java what a
conversion gives.

| Fixture                      | What it is                                                                 |
|------------------------------|----------------------------------------------------------------------------|
| `Keeper`                     | a class that keeps, in order, the functions scripts give it: `keep(Callback)`, `keepCheck(IntCheck)`, `keepBrittleCheck(BrittleCheck)`, the static `runNow(Callback)`, `runFirst()` (runs the first kept, a `Callback`) and `at(int)` (the proxy kept at that index) |
| `Brittle`                    | `Brittle(int value)`, a record whose accessor `value()` throws an `IllegalStateException` for a negative value, declared as the struct `Brittle`: the exception reaches the Java caller of an adapter unchanged |
| `BrittleCheck`               | a host functional interface, `boolean test(Brittle)`: maps to `fn(Brittle) -> bool` |

**Events.** Every test engine also declares these events (milestone 6 design 9.1), after the records
(`declareEvents` in `TestEngines`):

| Event                        | Parameters                                        |
|------------------------------|---------------------------------------------------|
| `entityHit`                  | `Creature`, `i32`                                 |
| `tick`                       | `f32`                                             |
| `named`                      | `string`                                          |
| `moved`                      | `Position`, which scripts see as `vec3`           |

**Struct directives.** `// setup: struct RECORD [as NAME]` and `// setup: record RECORD as STRUCT` give the file an
engine of its own, in which the fixture record `RECORD` is declared as a struct of its simple name or `NAME`
(`declareStruct`), or mapped to the existing struct `STRUCT` (`mapRecord`), instead of its standard declaration:
the engine declares the other records first, in the standard order, then those the directives name, in file order.
So `// setup: record Position as vec3` makes `AltPosition` the primary record of `vec3`. Struct directives come
before every section, every other setup directive and all code, at most one per record; a declaration the engine
rejects fails the test.

**Inspection.** `// inspect: NAME`, alone on its line inside a module or snippet section, has the host inspect the VM
(`vm.inspect()`) once the section has run and print `NAME: TYPE = TEXT` among the file's output, `TYPE` and `TEXT`
being the definition's type and inspection text (`= TEXT` left out for a definition without a value). `NAME` is looked
up among the definitions of a module section's module, then among the globals, then as `MODULE.NAME`; a name the
inspection lacks fails the test. Several directives of one section print in file order, after the section's own
output and its result line. `// inspect: <coroutines>` prints the VM's live coroutines instead (milestone 10 design
8), one line each in start order, `coroutine FUNCTION from MODULE: STATE at LOCATION` (without `from MODULE` for a
coroutine no installed module started), or `coroutines: none`.

**Advancing time.** `// advance: SECONDS [xN]`, alone on its line inside a module or snippet section, has the host
advance the VM by `SECONDS`, a decimal number, `N` times (default 1) once the section has run, before its inspections
(`vm.advance`, milestone 10 design 3.2): each call runs one tick, which resumes the coroutines that are ready. On an
engine whose clock counts ticks, `// advance: COUNT ticks [xN]` (or `1 tick`) has the host run `COUNT` ticks, `N`
times (`vm.advanceTicks`). Several
directives of one section run in file order. What the ticks print is compared with the `// expect:` lines in file
order, as a section's output is; a trap of a tick is expected with `// expect trap:` on the line of the coroutine's
code, and ends the file, as a section's trap does: the tick has run every other coroutine by then, so what they
print is expected before it. With several traps, the expected one is the tick's first, which `advance` throws. The runner checks the VM's invariants after each advance
(`VmInvariants`). `// expect coroutines: N`, at most once per file, checks that `N` coroutines live at the end of the
file: running or suspended, those that finished, were cancelled or trapped not counted. The round trip of the file's
end state saves and restores its coroutines too.

**Watches.** `// setup: watch PATH`, a setup directive performed as the others are (above), has the host watch a
global variable or a struct field of one (`vm.watch(PATH, listener)`), and `// setup: watch PATH in MODULE` a variable
of the installed module `MODULE`, private ones included (`vm.watch(MODULE, PATH, listener)`). Each time the watch
fires, the listener prints `changed PATH` among the file's output, at the end of the outermost host operation that
changed the value: a module's installation, a snippet section, a transaction. A path that does not resolve fails the
test. Installations of separate module sections each deliver; a batch of modules delivering once is checked in Java
(`WatchTest`). Watches are not saved, so when the host goes on in a restored VM (`// setup: save and restore`,
`// restore:`) it watches the same paths there again, as a host would.

## Rules

- A file must have at least one expectation.
- Diagnostics are compared as a multiset (code, message, line, and column when given): every expected diagnostic must
  occur as often as expected, and no other error or warning may occur.
- If errors are expected, the sections before the first failing one load and run normally, and `expect:` lines are
  allowed only before the first expected error. Nothing after the failing section runs, and `expect trap` is not
  allowed.
- Otherwise every section compiles with exactly the expected warnings, the printed lines must equal the `expect:`
  lines, and a trap must occur exactly when an `expect trap` is present. At most one `expect trap` per file, with no
  `expect:` after it.
- Directives are found line by line: `//` inside a string literal followed by a directive word would be read as a
  directive. Do not write that.

One diagnostic is tested from Java instead of scripts, because its scripts would be megabytes: `E0209` (a module or
snippet too large for a class file), in `CompilerLimitsTest`.

Besides the expectations, every generated class is verified with `ClassFile.verify`, audited against the sandbox
allowlist ([design 5.4](../../../../docs/design/05-04-compiler-runtime-allowlist.md)), and checked by
`RegisterDiscipline` for the discipline of the return registers (milestone 4 design 7.4): every call of a method that
writes registers is followed by the store of its result and the reads of all its registers, with only local loads
and stores, constants, `checkcast` and read accessors in between; no register is read anywhere else; and only local
loads, constants and write accessors lie between a register write and the return. A class that fails any of these
fails the test.

Every file also runs with the borrow checker on, and after each module's installation and each snippet's run, traps
included, `VmInvariants` recounts the VM's counted objects (storages and function values) from its roots and checks
their counters, the empty pin stack and arena, the empty storages, that no function value it reaches is scoped or
popped, and that no counted object reaches itself (milestone 5 design 13, milestone 6 design 3). Under the borrow
checker the arena never reuses an object and poisons each popped one, so a use of a scoped value after its call
returned fails with the line where it was popped. An ordinary trap leaves the counts exact, so a file whose trap
other than `call depth exceeded` left them dirty fails too. A failure of any of these is a bug of the implementation,
never of the file: fix the compiler or the runtime, not the expectations.

## Java tests

No test class may live in the package `be.imgn.script.internal.runtime.support`: Surefire opens the packages that
hold tests, which would hide a missing export of the runtime library to script class loaders.
