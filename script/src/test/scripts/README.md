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
`for var` loops and what they pin, `loans/` for pinned collections passed to calls, `equality/` and `text/`;
`java/hostarrays/` for host arrays...), one behaviour per file. A file is named for its behaviour in lower camel
case, such as `integerDivisionByZero.script`: the name must be a valid module name (an identifier that is not a
keyword), because the file is loaded as a module of that name.
Only `.script` files and this README may live under this directory.

## Directives

Directives are line comments. A comment is a directive when, after `//` and optional spaces, it starts with the word
`expect`, `setup`, `module` or `snippet` followed by a space or a colon. A directive that does not parse fails the
test, so a typo cannot silently drop an expectation. Ordinary comments must therefore not start with those words.

| Comment                                    | Meaning                                                                    |
|--------------------------------------------|----------------------------------------------------------------------------|
| `// expect: text`                          | the program prints the line `text` (everything after `expect: `, trailing whitespace removed; `// expect:` alone is an empty line) |
| `// expect escaped: a\tb`                  | the same, with the text written using the language's string escapes (`\t`, `\r`, `\\`, `\u{20}`...) |
| `// expect error E0202: message`           | compilation reports this error, with exactly this message, starting on the comment's line |
| `// expect error E0002 at 3:14: message`   | the same, at an explicit line and column (for errors where no trailing comment is possible) |
| `// expect warning W0001: message`         | the same for a warning, optionally with `at line:column`                   |
| `// expect trap: integer division by zero` | the program traps with this description, and the innermost script frame is on the comment's line |
| `// module: name`                          | starts a new module section (see below)                                    |
| `// snippet: TYPE`                         | starts a new snippet section, `TYPE` one of `i32`, `f32`, `bool`, `string`, `void` and `any`, or a fixture record (see below) |
| `// setup: variable PATH: TYPE = VALUE`   | the host defines a global variable (`vm.defineVariable`) (see below)       |
| `// setup: readonly PATH: TYPE = VALUE`   | the host defines a read-only global variable (`vm.defineReadOnlyVariable`) |
| `// setup: object PATH = CLASS(ARGS)`     | the host defines a global variable holding a new object of a fixture class (see below); `// setup: readonly object ...` a read-only one |
| `// setup: constant PATH: TYPE = VALUE`   | the host defines a global constant (`vm.defineConstant`)                   |
| `// setup: function FIXTURE [as PATH]`    | the host defines a fixture host function (`vm.defineFunction`) under its name or `PATH` (see below) |
| `// setup: seed N`                        | the host seeds the VM's random generator (`vm.random().seed(N)`), `N` a decimal `long` |
| `// setup: hostarray PATH: TYPE = [...]` | the file's engine declares a host array, which the host binds to new arrays holding the elements (see below) |
| `// setup: class CLASS OPTIONS`           | the file's engine declares the fixture class with these options (see below) |
| `// setup: struct RECORD [as NAME]`       | the file's engine declares the fixture record as a struct, under its simple name or `NAME` (see below) |
| `// setup: record RECORD as STRUCT`       | the file's engine maps the fixture record to the struct `STRUCT` (see below) |

**Output.** Each call of `print` may print several lines: the printed text is split at every `\n`, empty lines
included. `print("a\n")` prints `a` and an empty line. The expected lines are compared, in file order, with all the
lines the file's modules and snippets print, and the result lines of its snippet sections.

**Directive detection.** The first `//` of a line starts its comment, so a line such as
`print("http://x"); // expect: http://x` holds no directive: its comment is `x"); // expect: http://x`. The test then
fails on the unexpected output rather than passing silently, but put such an expectation on a line of its own.

**Module sections.** A file is one module named after the file, unless it contains `// module: name` lines (alone on
their line), each starting a module of that name. Text before the first section is a module named after the file if
it holds anything besides blank lines and comments. Modules load into one VM in file order; line numbers in
diagnostics and traps are those of the file, and the source name is the file's path relative to this directory.

**Snippet sections.** A `// snippet: TYPE` line (alone on its line) starts a snippet section instead: its text,
up to the next section line, is evaluated as a snippet in the VM, after the sections before it, as `vm.snippet` or
`vm.evaluate` would. `TYPE` is the result it must produce: `i32`, `f32`, `bool` or `string`, `void` for a statement
block, `any` for no stated type (`vm.evaluate`), or the simple name of a fixture record (see "Fixture records") for a
value of its struct, returned as that record (`ScriptType.of(Position.class)`). The runner prints the text form of the
result as one output line, as `print` would, and nothing for a snippet without a value, so `// expect:` lines check
results. A record, which a typed snippet of a record or an `any` snippet whose value is a struct with a primary record
returns, prints as its simple name and its components in order, each as a script prints a value of its type, a
nested record the same way: `Position(1.0, 2.0, 3.0)`. A snippet whose result is any other Java object, or a record
with a component of a class type (`Placement.owner`), which `print` rejects, fails the test. Diagnostics and traps
are compared like a module's, at file lines; a trap's frame names the module `<snippet>`, and only its line is
checked. Each section is compiled afresh, bypassing the snippet caches (their keys hold the text only), so caching is
tested from Java (`SnippetsTest`, `SnippetCacheTest`), not here. A setup directive between two sections runs between
them, so a later snippet shows what its text means after a redefinition.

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

**Fixture functions.** `// setup: function FIXTURE` defines one of the test host's fixture functions, under
its own name or, with `as PATH`, under `PATH` (`// setup: function add as dice.add`). An unknown fixture fails the
test. The fixtures are:

| Fixture                      | Behaviour                                         |
|------------------------------|---------------------------------------------------|
| `add(i32, i32) -> i32`       | the sum of its arguments                          |
| `half(f32) -> f32`           | its argument divided by 2                         |
| `isEven(i32) -> bool`        | whether its argument is even                      |
| `greet(string) -> string`    | `Hello, ` followed by its argument and `!`        |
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
| `callingBack() -> Failing`  | a `Failing` whose `callBack(module, function)` calls that exported function of the VM, without arguments |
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

**Fixture classes.** Every test engine declares these classes of the package `be.imgn.script.testsuite.fixtures`,
under their simple names, except those marked as declared only on request, which an engine declares only when a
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
| `Counter`                    | a mutable `int` field `value`, `Counter(int start)`, `increment()`, `add(int)`, `plus(int) -> Counter` (chaining), `get()`, `asLong() -> long`, a static factory `startingAt(int)` (throws above `LIMIT`) and a constant `LIMIT` (1000) |
| `Probe`                      | `Probe()`, `receive(string)`, `receiveBoth(string, string)` (records `first+second`), `receiveAny(Object)` and `received() -> string`: what it received, in order, separated by `, `; records: `position() -> vec3` (`(1, 2, 3)`), `brokenPosition() -> vec3` (returns `null` though non-null), `maybePosition(bool) -> Option<vec3>` (`(4, 5, 6)`, or `null` for `false`), `placement() -> Placement` (`tower` at `(1, 2, 3)`, owned by a `Hero` `Aria`, heading to `(0, 1, 0)`), `brokenPlacement() -> Placement` (whose non-null `at` is `null`), `rotation() -> quat` (`(0, 0, 0.6, 0.8)`), `stats() -> Stats` (`(10, 5)`), `findPosition(string) -> vec3` (`(1, 2, 3)`; `NotFoundException` for `""`), `faulty() -> Faulty` (whose accessor throws); records to Java: `moveTo(vec3)` (records `moved to (x, y, z)`), `aim(Option<vec3>)` (records `aimed at (x, y, z)` or `aimed at nothing`), `aimWith(Option<vec3>, int)` and `aimWith(Option<vec3>, string)` (two overloads with the same script type first; record `aimed at ... with ` and the second argument), `mark(Option<vec3>)` and `mark(int)` (two overloads that differ in script type; record `marked (x, y, z)`, `marked nothing` or `marked number n`), `place(Placement)` (records `placed label at (x, y, z), owned by name, heading to (x, y, z)`, `nobody` and `nowhere` for `null`), `keep(Strict)` (records `kept value`), `locate(Position)` and `locate(AltPosition)` (two overloads of `vec3`, ambiguous) and `turn(quat) -> quat` (the conjugate) |
| `Failing`                    | `Failing()`, `Failing(string reason)` (throws), `failUnchecked()`, `failChecked() -> int` (throws `IOException`), `failDeep(int depth)` (throws an exception without a stack trace), `callBack(string module, string function)` (calls that function of the VM for an object from `callingBack()`, fails otherwise) |
| `Direction`                  | an enum, *unmarked*: `NORTH`, `EAST`, `SOUTH`, `WEST`, `degrees()`, `opposite()` |
| `Lever`                      | an enum: `UP`, `DOWN`, and two constants scripts cannot write, `on` (a keyword) and `HELD$DOWN`, which the static `held()` returns |
| `Nullness`                   | a generic class `Nullness<T extends Entity>`: `holding(string) -> Nullness`, `broken()` (whose non-null `leader` is null), `held()` (type variable result, nullable), fields `companion` (nullable) and `leader`, `maybeHero(bool)`, `maybeName(bool)`, `describe(Hero?)`, `name(Hero)`, `brokenHero()` (returns null though non-null) |
| `Unannotated`                | *unmarked*: `Unannotated(string label)`, `label()`, `hero()`, `describe(Hero)` |
| `Overloads`                  | overloaded members, each returning the Java signature that ran, such as `pick(Hero)` (`made()` for the constructor): constructors `Overloads()`, `(int)`, `(String)`, `(Entity)` and `(Named)`; `arity()`, `arity(int)`, `arity(int, int)`; `number(int)`, `number(float)`; `pick(Object)`, `pick(Entity)`, `pick(Hero)`; `show(String)`, `show(Entity)`; `meet(Named)`, `meet(Entity)`; `greet(Named)`, `greet(Tagged)`; `pair(Entity, Hero)`, `pair(Hero, Entity)`; `maybe(String?)`, `maybe(Hero)`; `either(String?)`, `either(Hero?)`; `describe(Hero?)`, `describe(Entity)`; `wide(long)`, `wide(double)`; `real(float)`, `real(double)`; statics `of(int)`, `of(String)`, `of(Entity)`, `of(Hero)` (`?` marks a `@Nullable` parameter) |
| `Escapes`                    | a generic container `Escapes<E extends Entity>` with the members of the sandbox tests (milestone 3 design 9.3): `Escapes()`, `add(E)` (invisible: unsafe generic) and a field `item` of type `E` (read-only), `last() -> E`, `heroes() -> List<Hero>` (opaque) and static `size(List<?>)`, static `healthKey()` (an opaque `Key<Integer>`) and `set(Key<T>, T)` (invisible), `lastValue()`, `heroArray()` (an opaque `Hero[]`) and static `count(Hero[])`, `type()` (a `Class` as an opaque `Object`), `anything()` (a text as an opaque `Object`), static `load(String)` (a class by name, an opaque `Object`), `loader()` (invisible: a forbidden type), `hidden()`, `exposed()`, `subclassInstance()` (of the undeclared subclass `EscapesSubclass`, seen as `Escapes`, which overrides `hidden()`), fields `special` (an `EscapesSubclass?`, read as `Escapes?`), `disguise` (of the undeclared `Disguise extends Named`, read as `Named?`) and `sidekick` (of an inaccessible class, read-only), `names()` (a `List<String>`, opaque), statics `heroCount(List<Hero>)` and `boundedCount(L extends List<Hero>)` (invisible: unsafe generics), `countAll(Hero...)` (varargs), `inspect(Object)` (`object`) and `inspect(Class)` (invisible), `disguised()` (a `Disguise` named `Mask`, seen as `Named`) and `unmask(Disguise)`; it inherits `hatch()` from its undeclared superclass `EscapeHatch` and `route()` from its undeclared interface `EscapeRoute`, neither visible |
| `Settings`                   | fields that scripts assign: `Settings()`, a static `volume` (5), `favourite` (an `Entity` named `rock`), `title` (`untitled`), a nullable `motto` (`null`), `origin` (a `vec3` record `Position`, `(0, 0, 0)`), a nullable `waypoint` (an `Option<vec3>`, `null`), a `final` `version` (1), and `summary() -> string`, what Java sees: `title (motto), favourite: Class name`, `no motto` for `null`. Every file shares `volume`: set it before reading it |
| `JavaNumbers`                | the Java primitives that are not script types: `JavaNumbers()`, fields `total` (`long`), `ratio` (`double`), `small` (`short`), `tiny` (`byte`), `letter` (`char`, `'A'`) and `scale` (`float`), `fields() -> string` (their values, the `char` as its number), `totalPlus(long) -> long`; statics `sum(long, long) -> long`, `quotient(double, double) -> double`, `echoShort`, `echoByte`, `echoChar` (return their argument), `showLong`, `showDouble`, `showFloat`, `showInt`, `showShort`, `showByte`, `showChar` (return the type and the value Java received, such as `long 5`, the `char` as its number) and a static `long` field `ticks`. Every file shares `ticks`: set it before reading it |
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
| `Particle`                   | `Particle(Position position, Position velocity, boolean alive)`, declared as the struct `Particle` with fields `position: vec3`, `velocity: vec3` and `alive: bool`: the element type of host arrays (columns `position.x`, `position.y`, `position.z`, `velocity.x`, `velocity.y`, `velocity.z`, `alive`) |

**Struct directives.** `// setup: struct RECORD [as NAME]` and `// setup: record RECORD as STRUCT` give the file an
engine of its own, in which the fixture record `RECORD` is declared as a struct of its simple name or `NAME`
(`declareStruct`), or mapped to the existing struct `STRUCT` (`mapRecord`), instead of its standard declaration:
the engine declares the other records first, in the standard order, then those the directives name, in file order.
So `// setup: record Position as vec3` makes `AltPosition` the primary record of `vec3`. Struct directives come
before every section, every other setup directive and all code, at most one per record; a declaration the engine
rejects fails the test.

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
