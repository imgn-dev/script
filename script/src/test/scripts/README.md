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
`expect`, `setup` or `module` followed by a space or a colon. A directive that does not parse fails the test, so a
typo cannot silently drop an expectation. Ordinary comments must therefore not start with those words.

| Comment                                    | Meaning                                                                    |
|--------------------------------------------|----------------------------------------------------------------------------|
| `// expect: text`                          | the program prints the line `text` (everything after `expect: `, trailing whitespace removed; `// expect:` alone is an empty line) |
| `// expect escaped: a\tb`                  | the same, with the text written using the language's string escapes (`\t`, `\r`, `\\`, `\u{20}`...) |
| `// expect error E0202: message`           | compilation reports this error, with exactly this message, starting on the comment's line |
| `// expect error E0002 at 3:14: message`   | the same, at an explicit line and column (for errors where no trailing comment is possible) |
| `// expect warning W0001: message`         | the same for a warning, optionally with `at line:column`                   |
| `// expect trap: integer division by zero` | the program traps with this description, and the innermost script frame is on the comment's line |
| `// module: name`                          | starts a new module section (see below)                                    |
| `// setup: ...`                            | a host setup step; no setup directive exists yet, so any `setup:` fails the test |

**Output.** Each call of `print` may print several lines: the printed text is split at every `\n`, empty lines
included. `print("a\n")` prints `a` and an empty line. The expected lines are compared, in file order, with all the
lines the file's modules print.

**Directive detection.** The first `//` of a line starts its comment, so a line such as
`print("http://x"); // expect: http://x` holds no directive: its comment is `x"); // expect: http://x`. The test then
fails on the unexpected output rather than passing silently, but put such an expectation on a line of its own.

**Module sections.** A file is one module named after the file, unless it contains `// module: name` lines (alone on
their line), each starting a module of that name. Text before the first section is a module named after the file if
it holds anything besides blank lines and comments. Modules load into one VM in file order; line numbers in
diagnostics and traps are those of the file, and the source name is the file's path relative to this directory.

**Local variables at the top level.** Module variables arrive in milestone 2, so a top-level `let` or `var` is an
error until then. A test that needs variables outside a function declares them inside a top-level block
(`{ ... }`), as `numbers/isNaNOnInteger.script` does.

## Rules

- A file must have at least one expectation.
- Diagnostics are compared as a multiset (code, message, line, and column when given): every expected diagnostic must
  occur as often as expected, and no other error or warning may occur.
- If errors are expected, the modules before the first failing one load and run normally, and `expect:` lines are
  allowed only before the first expected error. Nothing after the failing module runs, and `expect trap` is not
  allowed.
- Otherwise every module compiles with exactly the expected warnings, the printed lines must equal the `expect:`
  lines, and a trap must occur exactly when an `expect trap` is present. At most one `expect trap` per file, with no
  `expect:` after it.
- Directives are found line by line: `//` inside a string literal followed by a directive word would be read as a
  directive. Do not write that.

One diagnostic is tested from Java instead of scripts, because its scripts would be megabytes: `E0209` (a module too
large for a class file), in `CompilerLimitsTest`.

Besides the expectations, every generated class is verified with `ClassFile.verify` and audited against the sandbox
allowlist (DESIGN.md 5.4); a class that fails either fails the test.

## Java tests

No test class may live in the package `be.imgn.script.internal.runtime.support`: Surefire opens the packages that
hold tests, which would hide a missing export of the runtime library to script class loaders.
