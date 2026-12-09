# The script test suite

Each `.script` file here is a test: a small program whose comments state what must happen when it runs. The runner
(`ScriptSuiteTest`) compiles and runs every file against the standard test engine and compares the outcome with the
expectations. Adding a test means adding a file; nothing else needs to change.

## Layout

One directory per language area (`arithmetic/`, `comparison/`, `literals/`...), one behaviour per file. A file is
named for its behaviour in lower camel case, such as `integerDivisionByZero.script`: the name must be a valid module
name (an identifier that is not a keyword), because the file is loaded as a module of that name. Only `.script` files
and this README may live under this directory.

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
| `// snippet: TYPE`                         | starts a new snippet section, `TYPE` one of `i32`, `f32`, `bool`, `string`, `void` and `any` (see below) |
| `// setup: variable PATH: TYPE = VALUE`   | the host defines a global variable (`vm.defineVariable`) (see below)       |
| `// setup: readonly PATH: TYPE = VALUE`   | the host defines a read-only global variable (`vm.defineReadOnlyVariable`) |
| `// setup: constant PATH: TYPE = VALUE`   | the host defines a global constant (`vm.defineConstant`)                   |
| `// setup: function FIXTURE [as PATH]`    | the host defines a fixture host function (`vm.defineFunction`) under its name or `PATH` (see below) |
| `// setup: seed N`                        | the host seeds the VM's random generator (`vm.random().seed(N)`), `N` a decimal `long` |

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
block, or `any` for no stated type (`vm.evaluate`). The runner prints the text form of the result as one output line,
as `print` would, and nothing for a snippet without a value, so `// expect:` lines check results. Diagnostics and
traps are compared like a module's, at file lines; a trap's frame names the module `<snippet>`, and only its line is
checked. Each section is compiled afresh, bypassing the snippet caches (their keys hold the text only), so caching is
tested from Java (`SnippetsTest`, `SnippetCacheTest`), not here. A setup directive between two sections runs between
them, so a later snippet shows what its text means after a redefinition.

**Setup directives.** A setup directive stands alone on its line and defines a global, or seeds the VM's random
generator, for the sections run after it, through the VM's public API. `PATH` is a global name, dotted or not
(`gold`, `character.current.MOD`); `TYPE` is `i32`, `f32`, `bool` or `string`; `VALUE` is one literal of that type
written as in a script, with a `-` before a negative number and the language's escapes in a string (`"tab\there"`).
A definition the VM rejects fails the test with the VM's exception. A directive is performed just before the module
or snippet section that follows it runs, so it must come before the first line of code of its section, or between
sections; in a file without section lines, all setup directives come before the code. A directive inside a
section's code, or with no section after it, fails the test. Several directives before one section are performed in
file order; a directive between two sections runs after the first one has run, so a later section can see a
redefinition.

**Fixture functions.** `// setup: function FIXTURE` defines one of the standard test engine's host functions, under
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

Besides the expectations, every generated class is verified with `ClassFile.verify` and audited against the sandbox
allowlist (DESIGN.md 5.4); a class that fails either fails the test.

## Java tests

No test class may live in the package `be.imgn.script.internal.runtime.support`: Surefire opens the packages that
hold tests, which would hide a missing export of the runtime library to script class loaders.
