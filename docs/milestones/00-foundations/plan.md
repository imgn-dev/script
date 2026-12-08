# Milestone 0: Foundations — implementation plan

Based on the approved [design](design.md). Each step ends with `./mvnw verify` green (and, from step 5, `./mvnw
javadoc:javadoc` without warnings, since the javadoc lint otherwise only runs at release) and one commit whose message
says what now works. Package names are relative to `be.imgn.script`. Every package, main and test, gets a
`package-info.java` with `@NullMarked`.

## Step 1. Build skeleton

Files: `pom.xml`, `script/pom.xml`, `script/src/main/java/module-info.java`, `be/imgn/script/package-info.java`,
`be/imgn/script/PrintSink.java` (the first API type: javac rejects an exported package that holds only
`package-info`), `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `LICENSE`, `.gitignore`, `README.md`,
`.github/workflows/ci.yml`, `.github/workflows/release.yml`.

- Root POM as design 1: parent `be.imgn.parent:parent:2026-12-01`, `be.imgn.script:parent:0.1.0-SNAPSHOT`, `url`,
  `scm`, `child.*.inherit.append.path="false"` attributes as json, `project.build.outputTimestamp`, module `script`.
- `script/pom.xml`: `jspecify` (compile), `junit-jupiter`, `assertj-core` (test). No version anywhere: all managed.
- Maven Wrapper: there is no `mvn` in the container, so it is generated with json's `./mvnw` running the
  parent-managed `wrapper:wrapper` in this project (json's wrapper settings are the parent's).
- `ci.yml` and `release.yml` from json, with the action SHAs json pins. `ci.yml` adds a `./mvnw -B javadoc:javadoc`
  step after `verify`, because this project has no documentation workflow that would otherwise run the javadoc lint on
  every push (json's `docs.yml`). `release.yml` deploys `parent` and `script`; no `docs` job.

## Step 2. Source text, diagnostics, lexer

Packages `internal.syntax`, `internal.diagnostics`, and the public `Diagnostic` (+ `Severity`) and `SourceLocation`.

| Class | Responsibility |
|-------|----------------|
| `SourceText` | the source name and text; a line-start table; converts an offset to a 1-based line and column (UTF-16 units) |
| `SourceSpan` (record) | start and end offsets into a `SourceText`; `location()` gives the public `SourceLocation` |
| `DiagnosticCode` (enum) | every code with severity and message template, for example `UNKNOWN_NAME("E0201", "unknown name '%s'")`; only immutable fields (Error Prone's `ImmutableEnumChecker` is an error under `-Werror`) |
| `DiagnosticBag` | collects `Diagnostic`s in report order; `hasErrors()` |
| `TokenKind` (enum) | literals, `IDENTIFIER`, `UNDERSCORE` (a lone `_`, reserved for the wildcard), every reserved keyword of LANGUAGE.md 3.2, every operator and punctuation of 3.4, `END_OF_FILE`, `BAD_TOKEN` |
| `Token` (record) | kind, span, text, and the decoded value of a literal (`@Nullable Object`: integer literals carry a `Long`, the magnitude for decimal literals and the 32-bit two's complement value for hexadecimal and binary ones; float literals a `Float`; strings the decoded `String`); a token whose literal was invalid has kind `BAD_TOKEN` |
| `Lexer` | one pass producing `List<Token>`; small methods per token family (`scanNumber`, `scanString`, `scanEscape`, `scanOperator`, `skipTrivia`) to respect the 60-line, complexity-12 and return-count limits |

Lexical rules beyond LANGUAGE.md 3:

- `digits "."` followed by a digit starts a fraction; followed by another `.` it is an integer then `..` (so `0..5`
  stays valid for M1 ranges); followed by anything else it is a malformed number (E0007, `1.`).
- A number followed directly by letters (`1e`, `1e+`, `0x_FF`, `0X1F`, `1abc`) is consumed as one malformed number
  literal (E0007). Leading zeros (`007`) are allowed and decimal.
- An unexpected character consumes the whole code point; the message shows it quoted when it is printable and as
  `U+XXXX` otherwise (control, format, whitespace other than the four allowed, unpaired surrogates).
- An unterminated string ends at the line break (not included) or end of file, so the next line lexes normally.

| Code | Message |
|------|---------|
| E0001 | `unexpected character %s` (`'#'` or `U+0007`) |
| E0002 | `unterminated string literal` |
| E0003 | `unterminated block comment` |
| E0004 | `invalid escape sequence '\%s'` |
| E0005 | `invalid unicode escape '%s'` (`\u{}`, more than 6 digits, a surrogate such as `\u{D800}`, above `\u{10FFFF}`, missing `}`) |
| E0006 | `string interpolation is not supported yet; write '\${' for a literal '${'` |
| E0007 | `malformed number literal '%s'` |
| E0008 | `integer literal '%s' is too large` (decimal above 2147483648, hexadecimal or binary above 32 bits) |
| E0009 | `float literal '%s' is out of range` (rounds to infinity; rounding to zero or a subnormal is allowed) |

Float literals are decoded with `Float.parseFloat` on the text without underscores (correctly rounded,
round-half-even), then checked for infinity.

Tests (`LexerTest`, `SourceTextTest`): every token kind with its span (including `UNDERSCORE` and `0..5` as three
tokens); literal decoding (hexadecimal and binary full 32 bits, underscores, `16777217.0` → `1.6777216E7`, subnormal
and underflowing literals); each diagnostic with its span, including every malformed-number and unicode-escape form
above; lexing continues after an error; line/column computation including CRLF and a last line without a newline.

## Step 3. Syntax tree and parser

Package `internal.syntax`.

- `Expression` (sealed): `IntegerLiteral`, `FloatLiteral`, `BooleanLiteral`, `StringLiteral`, `NameExpression`,
  `ParenthesizedExpression`, `UnaryExpression`, `BinaryExpression`, `CallExpression`, `ErrorExpression`. `Statement`
  (sealed): `ExpressionStatement`. `ModuleSyntax` (the statement list and the `SourceText`). `UnaryOperator` and
  `BinaryOperator` enums with their token kinds and precedence levels (LANGUAGE.md 6.1). Every record has a
  `SourceSpan`; `UnaryExpression` and `BinaryExpression` also keep the **operator token's span**, so that code
  generation can attribute a trap to the operator's line.
- `Parser`: recursive descent, `parseBinary(minimumPrecedence)` precedence climbing. The comparison level and the
  equality level each parse at most one operator and report chaining within a level (`1 < 2 < 3`, `a == b != c`);
  mixing levels is ordinary precedence (`1 < 2 == true` is valid; `a == b < c` is `a == (b < c)`). A prefix `-`
  directly applied to an integer literal folds into a negative `IntegerLiteral` (the only place `2147483648` is
  accepted).

**Cascade rules** (one mistake, one diagnostic; the suite compares diagnostics exactly):

- A `BAD_TOKEN` (any lexical error) becomes an `ErrorExpression` where an expression is expected, without a new
  diagnostic, and the parser reports nothing more for the statement that contains it: it skips to the end of the
  statement.
- On a syntax error, the parser reports once and skips to after the next `;` (or to end of file).
- "Expected X" diagnostics (E0102) are placed at the end of the previous token (a zero-width span), so a missing `;`
  is reported on the line of the statement it ends.

| Code | Message |
|------|---------|
| E0101 | `expected an expression, found %s` |
| E0102 | `expected '%s', found %s` |
| E0103 | `comparison operators cannot be chained; use '&&' to combine comparisons` |
| E0104 | `integer literal '2147483648' is out of range for 'i32'` (when not directly negated) |

The found token is described as: `'+'` for operators, punctuation and keywords, `integer literal`, `float literal`,
`string literal`, `identifier 'name'`, `end of file`.

Tests (`ParserTest`): precedence and associativity table-driven (printing the tree in a parenthesised form);
mixed comparison levels; unary nesting; spans including operator spans; negative-literal cases (`-2147483648`,
`- 2147483648`, `-(2147483648)`, `x - 2147483648`); chaining errors; each cascade rule; recovery with several errors in
one source; `print(1,)` accepted (trailing comma, LANGUAGE.md 16) and a bare `;` rejected (E0101).

## Step 4. Types, bound tree, checker

Package `internal.semantics`.

- `ScriptType` (sealed): `PrimitiveType` (`I32`, `F32`, `BOOL`), `StringType`, `UnitType` (displayed `unit`),
  `ErrorType`, each with its script name for messages.
- Bound tree: `BoundExpression` (sealed, each with `type()` and its syntax span): `BoundLiteral`, `BoundUnary`
  (`BoundUnaryOperator`: `I32_NEGATE`, `F32_NEGATE`, `BOOL_NOT`), `BoundBinary` (`BoundBinaryOperator`: `I32_ADD` …
  `F32_REMAINDER`, `STRING_CONCAT`, `I32_LESS` … `F32_NOT_EQUAL`, `BOOL_EQUAL`, `BOOL_NOT_EQUAL`, `STRING_EQUAL`,
  `STRING_NOT_EQUAL`, `BOOL_AND`, `BOOL_OR`; keeps the operator span), `BoundPrint`, `BoundError`. `BoundStatement`
  (sealed): `BoundExpressionStatement`. `BoundModule` (module name, source name, statements).
- `OperatorTable`: maps (syntax operator, operand types) to the bound operator and result type (LANGUAGE.md 6.2–6.4,
  design 2), so the checker has no operator `switch`.
- `Checker`: binds statements and expressions. Cascade rules: an operand of `ErrorType` suppresses operator errors;
  E0206 is not reported for an expression whose type is `ErrorType`; `print` used without a call reports E0207 only
  (also as a statement, `print;`).

| Code | Message |
|------|---------|
| E0201 | `unknown name '%s'` |
| E0202 | `operator '%s' cannot be applied to '%s' and '%s'` |
| E0203 | `operator '%s' cannot be applied to '%s'` |
| E0204 | `'print' expects 1 argument but got %d` |
| E0205 | `cannot print a value of type '%s'` |
| E0206 | `expression result is unused` |
| E0207 | `'print' is a built-in function and must be called` |
| E0208 | `a value of type '%s' cannot be called` |

Tests (`CheckerTest`): the operator table for every type pair (valid and invalid, unit operands such as
`print(1) == print(2)`); each diagnostic; each cascade rule (`print(unknown + 1);` and `unknown + 1;` give one error;
`print;` gives E0207 only; `(print)(1)` is a valid call through parentheses).

## Step 5a. Public API types, runtime support, unit loader, sandbox audit

**Public API** (`be.imgn.script`): `Source`, `Diagnostic` (+ `Severity`; `toString()` gives
`name:line:column: error E0202: message`), `SourceLocation`, `CompilationException` (message: `compilation of '<source
name>' failed with <n> error(s)` followed by one `Diagnostic.toString()` per line), `ScriptTrap`, `TrapKind`,
`ScriptStackFrame`. Exceptions have `private final transient` fields and a `serialVersionUID`. Public members check
arguments with `requireNonNull` and document `@throws`.

**Constructing public exceptions from internal code.** `ScriptTrap` and `CompilationException` have package-private
constructors, so hosts cannot create them and they add no constructor to the API. Internal code creates them through
`internal.ApiAccess`, an interface with `newScriptTrap(...)` and `newCompilationException(...)`, whose single
implementation is a package-private class of `be.imgn.script` registered by `Engine`'s static initialiser (the pattern
of the JDK's shared secrets; `Engine` is always initialised before any compilation or trap can happen). A
`ScriptTrap` computes its script stack trace eagerly in its constructor into a `final` field (Checkstyle's
`MutableException`).

**Runtime support** (`internal.runtime.support`, called by generated code): `Linkage.entry(Lookup, String, Class,
int)`; `VmServices.print(String)` (one call of the sink per `print`); `TextForms.of(int)`, `of(float)`, `of(boolean)`;
`IntegerArithmetic.divide(int, int)`, `remainder(int, int)`; `Strings.concat(String, String)`; `Traps`
(package-private, used by the helpers).

**Allowlist** (`internal.runtime.CompilerRuntime`), exactly what M0's code uses:

- types: `Object`, `String`, `MethodHandles$Lookup` and `Class` (bootstrap descriptors only), `VmServices`,
  `Linkage`, `TextForms`, `IntegerArithmetic`, `Strings`;
- members: `Linkage.entry`, `VmServices.print`, `TextForms.of` × 3, `IntegerArithmetic.divide`, `remainder`,
  `Strings.concat`, `String.equals`;
- references to the class's own members are allowed (M1 needs them), with their descriptors checked like any other;
- the `Class` objects the unit loader may return, and the `ClassHierarchyResolver` built from them.

**Runtime** (`internal.runtime`): `ScriptClassLoader` (name `script:<module>`, linkage table, filtered `loadClass`,
`define`); `SandboxAudit` (walks a class file's constant pool and bootstrap methods and returns the violations);
`ScriptStacks` (builds `ScriptStackFrame`s from a `StackTraceElement[]`).

Tests:
- `SandboxAuditTest`, with hand-built class files (Class-File API). Rejected: `Object.getClass()`, `Class.forName`, a
  `Lookup` method, `System.out`, unlisted members of listed owners (`String.intern()`, `String.valueOf(Object)`,
  `VmServices.<init>`), an interface-method reference, `ldc` of a method handle or method type mentioning `Class` or
  `Lookup`, `invokedynamic` with an unlisted bootstrap (`StringConcatFactory`, `LambdaMetafactory`), a dynamic constant
  with an unlisted bootstrap, `checkcast [Ljava/lang/Class;`, `Lookup` in a non-bootstrap descriptor, the class's own
  method with a forbidden type in its descriptor. Accepted: a dynamic constant using `Linkage.entry`, each listed
  member on its own, the class's own members with allowed descriptors.
- `ScriptClassLoaderTest`: refuses `java.lang.System`, `java.lang.reflect.Method` and a class of another unit loader;
  resolves the listed classes; has the expected name.
- `ScriptStacksTest`: frames from a synthetic stack trace (module name, source name, `<module initialiser>`, line).

## Step 5b. Code generation, compiler, installation, `Engine` and `Vm`

**Code generation** (`internal.codegen`): `ModuleClassEmitter` (class shell, version pinned to Java 25 class files,
`SourceFile`, `$initialize`, no fields, no constructor), `StatementEmitter`, `ExpressionEmitter` (dispatches by bound
node family to `LiteralEmitter`, `ArithmeticEmitter`, `ComparisonEmitter`, `LogicEmitter`, `PrintEmitter`),
`RuntimeReferences` (the `ClassDesc`s and descriptors of the runtime members, taken from `CompilerRuntime`). Each
emitter method is named for the script construct; operand-stack comments sit on their own lines (Checkstyle's
`TrailingComment`). Comparisons follow design 4.1. **Line numbers:** a `LineNumberTable` entry at each statement, and,
for `/` and `%` on `i32`, an entry for the operator's line right before the helper call (after both operands are
evaluated), followed by an entry restoring the enclosing line if code of an outer expression follows, so a trap is
attributed to the line of the operator that trapped.

**Compiler** (`internal.compiler`): `Compiler.compile(Source, moduleName)` → `CompilationResult` (diagnostics, and
when there is no error, the `GeneratedClass` list of name and bytes).

**VM runtime** (`internal.runtime`): `VmRuntime` holds a VM's `VmServices` (with its sink), its loaded module names and
a `ModuleInstaller` (creates the unit loader, adds the export and read edge, defines the class, runs `$initialize`
through `MethodHandleProxies`). `Vm` delegates to its `VmRuntime`; the test runner creates a `VmRuntime` directly, so
it installs through exactly the same code without widening the public API.

**Public API:** `Engine.create()`, `Engine.newVm(PrintSink)`, `Vm.load(Source)` (module name rule and duplicate-name
rule of design 3).

Tests:
- `EmitterTest`: the class has `SourceFile`, no fields or methods besides `$initialize`, the Java 25 version, a
  `LineNumberTable` entry for each statement, and the operator line for a division continued on another line and for
  nested divisions on two lines; it verifies with `ClassFile.verify` (with `CompilerRuntime`'s resolver).
- `EngineTest` / `VmTest`: printing through the sink; two VMs from one engine load the same source and each prints only
  to its own sink; `CompilationException` with all diagnostics and its message; `ScriptTrap` kind, message, module
  name, source name and frame line; argument checks; module names (`scripts/combat.script` → `combat`; `2fast`,
  `match`, `a-b` rejected); loading the same module name twice; the module's loader is named `script:<module>`; the
  module class is unloaded after its VM is dropped (weak reference to the loader, `System.gc()` in a bounded loop of 50
  rounds, with an explanatory failure message).

## Step 6. Script test runner, the suite, documents

**Runner** (test sources, package `be.imgn.script.testsuite`):

| Class | Responsibility |
|-------|----------------|
| `ScriptSuiteTest` | the `@TestFactory` (the class name ends in `Test` so that Surefire's default includes run it): walks `src/test/scripts`, one `DynamicContainer` per directory (directory URI), one `DynamicTest` per `*.script` file (file URI), sorted by name |
| `ScriptSuiteCoverageTest` | guards the suite itself: every expected directory exists and has files; the set of codes in `expect error` directives equals `DiagnosticCode`'s codes and the codes listed in `docs/DIAGNOSTICS.md`; every `TrapKind` appears in an `expect trap` |
| `TestScript` (record), `TestScriptParser` | reads a file (UTF-8, CRLF → LF), checks the file-name rule, splits module sections (names must be identifiers, not keywords, unique), parses directives; malformed directives and missing expectations become a `TestScriptException` reported as the test's failure |
| `ExpectedOutput`, `ExpectedDiagnostic`, `ExpectedTrap` (records) | the parsed expectations |
| `StandardTestHost` | an engine and a `VmRuntime` with a capturing sink (splits at every `\n` with `split("\n", -1)`, keeping empty lines); compiles each section with `Compiler`, audits and verifies every class, installs through the `VmRuntime`; returns an `Outcome` (output lines, diagnostics, trap) |
| `OutcomeComparison` | compares outcome and expectations, producing the readable mismatch list of design 5.4 |

Test code is subject to Checkstyle too (complexity 12, return counts, no broad catches, no trailing comments), so the
parser and comparison are split into small methods.

Runner unit tests (`TestScriptParserTest`, `OutcomeComparisonTest`): every directive form (`expect`, `expect escaped`,
`expect error` with and without `at`, `expect warning` with and without `at`, `expect trap`, `module`); malformed
directives; comments that are not directives (`// expected value`, `// modules are`); no expectations; `expect trap` in
a file expecting errors; two `expect trap`; `expect:` after `expect trap`; `expect:` after an expected error; any
`setup:`; a preamble of only comments is not a module; invalid and duplicate section names; file-name rule; multiset
comparison; the warning path (M0 has no warning, so only here); line splitting (`"a\n"`, `""`).

**Suite** (`script/src/test/scripts/`; one behaviour per file; the expected code is noted where the name leaves doubt):

- `literals/`: `integerDecimal`, `integerHexadecimal`, `integerBinary`, `integerUnderscores`, `integerLeadingZeros`,
  `integerHexadecimalAllBits`, `integerMaximum`, `integerMinimum`, `integerMinimumWithSpace`, `integerEquality`,
  `floatDecimal`, `floatExponent`, `floatRounding`, `floatUnderscores`, `floatSubnormal`, `floatUnderflowsToZero`,
  `booleanLiterals`, `stringPlain`, `stringEmpty`, `stringEscapes`, `stringNewlineEscape`, `stringTrailingNewline`,
  `stringControlEscapes` (`expect escaped`), `stringUnicodeEscape`, `stringDollarEscape`.
- `lexical/`: `lineComment`, `blockComment`, `blockCommentAcrossLines`, `blockCommentsDoNotNest` (E0101 on the
  leftover `*/`), `unexpectedCharacter` (E0001), `unexpectedControlCharacter` (E0001, `U+0007`), `unterminatedString`
  (E0002), `stringWithLineBreak` (E0002), `unterminatedBlockComment` (E0003), `invalidEscape` (E0004),
  `unicodeEscapeEmpty`, `unicodeEscapeTooLong`, `unicodeEscapeSurrogate`, `unicodeEscapeTooLarge` (E0005),
  `interpolationNotSupported` (E0006), `numberTrailingDot`, `numberExponentWithoutDigits`, `hexadecimalWithoutDigits`,
  `hexadecimalUnderscoreFirst`, `hexadecimalUpperCasePrefix`, `doubleUnderscore`, `trailingUnderscore` (E0007),
  `numberLeadingDot` (E0101: `.5` is `.` then `5`), `integerTooLarge`, `hexadecimalTooLarge`, `binaryTooLarge` (E0008),
  `floatOutOfRange` (E0009), `integerMinimumParenthesised`, `subtractingLargeLiteral` (E0104), `keywordReserved`
  (E0101 on `let`), `underscoreIsNotAName` (E0101), `laterOperatorNotYetSupported` (E0101 on `&`).
- `arithmetic/`: `integerAddition`, `integerSubtraction`, `integerMultiplication`, `integerDivisionTruncates`,
  `integerRemainderSign`, `integerAdditionWraps`, `integerMultiplicationWraps`, `integerNegateMinimum`,
  `integerMinimumDividedByMinusOne`, `integerMinimumRemainderMinusOne`, `integerDivisionByZero`,
  `integerRemainderByZero` (traps), `floatArithmetic`, `floatDivisionByZero`, `floatZeroDividedByZero`,
  `floatRemainder`, `floatNegativeZero`, `floatOverflowToInfinity`, `floatRoundsToNearest`, `precedence`,
  `parentheses`, `unaryMinus`, `mixedOperandTypes` (E0202), `negateBoolean` (E0203), `stringSubtraction` (E0202).
- `comparison/`: `integerOrdering`, `floatOrdering`, `nanOrdering`, `nanEquality`, `negativeZeroEquality`,
  `booleanEquality`, `stringEquality`, `comparisonThenEquality` (`1 < 2 == true`), `equalityOfComparison`
  (`a == b < c`), `chainedComparison`, `chainedEquality` (E0103), `stringOrderingNotSupported`,
  `mismatchedEquality`, `unitEquality` (E0202).
- `logic/`: `andOperator`, `orOperator`, `notOperator`, `andShortCircuits` and `orShortCircuits` (the right operand
  divides by zero and is never evaluated, so the file prints and does not trap), `logicOnIntegers` (E0202),
  `notOnInteger` (E0203).
- `strings/`: `concatenation`, `concatenationWithEmpty`, `concatenationWithInteger` (E0202).
- `print/`: `printEachType`, `printFloatForms`, `printWithTrailingComma`, `printThroughParentheses`,
  `printWithoutArguments`, `printWithTwoArguments` (E0204), `printUnitValue` (E0205), `unusedExpression` (E0206),
  `printNotCalled`, `printStatementWithoutCall` (E0207), `callingAnInteger` (E0208), `unknownName` (E0201),
  `missingExpression` (E0101 for `print(1 + );`), `missingExpressionAtEndOfFile` (E0101 at end of file),
  `emptyStatement` (E0101), `missingSemicolon`, `missingClosingParenthesis` (E0102).
- `diagnostics/`: `multipleErrorsInOneRun`, `recoveryAfterSyntaxError`, `noCascadeFromUnknownName`,
  `noCascadeFromLexicalError`, `noCascadeFromUnterminatedString`.
- `modules/`: `sectionsRunInOrder`, `errorInSecondModuleStopsLoading`, `trapInFirstModuleStopsLoading`,
  `lineNumbersInSections`.
- `traps/`: `trapStopsTheModule`, `trapReportsItsLine`, `divisionOnContinuationLine`, `nestedDivisionsOnTwoLines`.

**Documents:** `script/src/test/scripts/README.md` (comment syntax, file naming, layout); `docs/DIAGNOSTICS.md` (every
code and message with an example); `README.md` with status; LANGUAGE.md and DESIGN.md marked for what M0 implements;
`docs/MILESTONES.md`.

**Final check:** `./mvnw clean verify` and `./mvnw javadoc:javadoc` from a fresh clone of the branch. CI cannot run from
here (nothing can be pushed from the container); the report says so.

## Risks

| Risk | Mitigation |
|------|------------|
| Checkstyle limits (60 lines, complexity 12, return counts 4 and 2 for `void`, magic numbers, trailing comments), also in test code | small methods by token family and construct; table-driven operator resolution; named constants; comments on their own lines |
| Error Prone warnings are errors under `-Werror` (`ImmutableEnumChecker`, `InvalidLink` in `///` comments...) | immutable enum fields only; valid `[...]` links; fix, never disable |
| NullAway with records holding optional data (`Token` value) | `@Nullable` components with typed accessors that check and throw `IllegalStateException` |
| Spotless splitting long `///` lines without `///` | keep `///` lines well under 120 columns; re-check after `spotless:apply` |
| javadoc lint only at release | `./mvnw javadoc:javadoc` in steps 5 and 6 and in CI |
| Surefire includes only `*Test`-style class names | runner class `ScriptSuiteTest`; `ScriptSuiteCoverageTest` fails if the suite is empty or incomplete; step 6 checks the Surefire test count |
| JPMS under Surefire: tests patched into the module, `addExports` to a loader's unnamed module | the reviewer confirmed test-only packages work on the module path; the spike proved the runtime part |
| Unloading test flakiness | bounded `System.gc()` loop; asserts the weak reference cleared, with an explanation on failure |
| `ClassFile.verify` and stack maps need class hierarchy information | `CompilerRuntime`'s resolver passed through `ClassFile.of(ClassHierarchyResolverOption.of(...))` for build and verify |
| `release.yml` adaptation untested until a release | keep json's structure; the owner triggers releases |

## Amendments from the plan review, round 2

These complete the steps above; where they differ, they win.

1. **JPMS proof outside Surefire's patching** (step 5b). Surefire runs tests with `--add-reads
   be.imgn.script=ALL-UNNAMED` and opens test packages, which would hide a missing read edge or export in
   `ModuleInstaller`. `IsolatedLayerTest` defines `be.imgn.script` from `target/classes` in a fresh `ModuleLayer` (no
   patching, no extra flags), and runs a script through the public API there (printing and a trap), calling the API
   reflectively from the test. No test class may live in `internal.runtime.support` (stated in the test README), so that
   package is never opened to tests.
2. **Enums hold no `ScriptType`** (step 4). Error Prone's `ImmutableEnumChecker` rejects enum fields of non-`@Immutable`
   types, and the annotation's artifact is not allowed. Operator signatures are records in a map held by the final
   class `OperatorTable`; enums carry only enum, primitive or `String` fields (a `java.lang.classfile.Opcode` is an
   enum).
3. **Documents updated in the step that introduces each rule:** LANGUAGE.md 3.3 (underscores only between digits,
   leading zeros, `1.` versus `0..5`, a number followed by letters, an unterminated string ends at the line break,
   underflow allowed, unicode escape errors); DESIGN.md 3.2 (M0 resynchronises at `;`, with the cascade rules; later
   milestones add `}` and declaration keywords); M0 design 4 package table (the `internal` package with `ApiAccess`,
   `VmRuntime`, `SandboxAudit`, `ScriptStacks`); design 1 and DESIGN.md 1.2 (CI runs `verify` then `javadoc:javadoc`).
4. **All-or-nothing installation** (step 5b). `VmRuntime` records a module name only after `$initialize` returns.
   `VmTest`: a module that traps, then a module with the same name loads; a module that fails to compile, then a
   module with the same name loads.
5. **Cascade rule, general form** (steps 3–4): no diagnostic is reported about a subject of `ErrorType` (operators,
   E0205, E0206, E0208), and a bad token silences the rest of its statement's parser diagnostics, wherever it appears.
   Tests: `print(unknown);`, `unknown(1);`, `print(1 #);` each give exactly one error.
6. **`laterOperatorNotYetSupported`** contains `print(1 & 2);` and expects E0102 (`expected ')', found '&'`).
7. **More edge cases in the suite:** `stringEqualityOfComputedString` (`"ab" == "a" + "b"`), `nanOrderingEachOperator`
   (NaN on either side of each of `< <= > >=`), `negativeHexadecimalLiterals` (`-0x80000000`, `-0xFFFFFFFF`, with their
   values defined: a hexadecimal literal denotes its 32-bit value and negation applies to that value),
   `integerSubtractionWraps`, `floatRemainderByZero`, `booleanOrdering` (E0202), `evaluationOrderLeftToRight` (two
   operands that would trap on different lines: the left one traps), `andBindsTighterThanOr`. `VmTest`: `print("a\nb")`
   is one sink call.
8. **Suite layout:** diagnostics that are not about printing move out of `print/`: `names/unknownName`, and
   `syntax/missingSemicolon`, `syntax/missingClosingParenthesis`, `syntax/emptyStatement`, `syntax/missingExpression`,
   `syntax/missingExpressionAtEndOfFile`, `syntax/laterOperatorNotYetSupported`.
9. **Discovery:** the suite root is resolved from the `script.suite.root` system property set by the POM's Surefire
   configuration (`${project.basedir}/src/test/scripts`), and `docs/DIAGNOSTICS.md` from `script.docs.root`; a missing
   root fails with a clear message. Any file other than `*.script` and `README.md` under the root fails the suite. The
   coverage test counts `expect warning` codes too, and asserts the root holds at least one file per directory instead
   of a hard-coded directory list.
10. **Javadoc from step 1:** every step runs `./mvnw verify javadoc:javadoc` (javadoc after `verify`, which compiles
    `module-info`). Internal packages are not linted by javadoc, so links there are kept valid by review.
11. **`ApiAccess`:** a final holder class `internal.ApiAccess` with a static setter and getter; the getter forces
    `Engine`'s initialisation with `MethodHandles.lookup().ensureInitialized(Engine.class)` (allowed, since both are in
    the same module) before reading.
12. **Checkstyle complexity:** operator scanning is driven by a longest-match table built from `TokenKind` texts; the
    token description and comparison emission use per-kind data (a text, an opcode) instead of large `switch`es.
13. **Risks added:** `-Xlint:all` includes `missing-explicit-ctor`, `this-escape` and `dangling-doc-comments` (never use
    `///` for ordinary comments); dependency analysis does not ignore `org.opentest4j`, so tests use AssertJ and
    `AssertionError` only. Test code is subject to cyclomatic complexity, return counts, `IllegalCatch` and
    `TrailingComment`.
14. **Locale:** message templates are formatted with `String.format(Locale.ROOT, ...)`.
15. **Missing `;` recovery:** when the expected `;` is missing and the next token starts a new line, the parser reports
    E0102 and resumes at that token, so the next statement is still checked (test `syntax/missingSemicolonRecovers`).
16. **Small items:** `@since 0.1.0` on every public type and member; the tracker is updated at the start of
    implementation and of the implementation review; the generated class is `ACC_PUBLIC | ACC_FINAL` and `EmitterTest`
    asserts it.

## Amendments from the implementation review, round 1

The implementation differs from the steps above in these points, each made to address a review finding
(`reviews.md`, "Implementation review, round 1"):

1. **Line numbers** (step 5b): instead of restoring the enclosing line after a trapping operator, the emitter marks the
   line before every call and every trapping operation. A trap reports its operator's line, and a call (`print`) the
   line it is written on, which covers what the restoration was for.
2. **Limits** (steps 3 and 5b): the parser limits expressions to 256 levels of nesting (E0105); the lexer rejects
   string literals over the 65535-byte constant limit (E0010); `ModuleSizeCheck` splits the initialiser into parts and
   reports statements or modules too large for a class file (E0209), with a safety net in `Compiler`. E0010 and E0209
   are tested from Java (`CompilerLimitsTest`) because their scripts would be tens of kilobytes or more;
   `ScriptSuiteCoverageTest` lists them as the only exceptions to "every code has a script test".
3. **Recovery** (step 3): after an unterminated string the parser resumes on the next line.
4. **Negative literals** (step 3): `-` is folded into an integer literal only when no `(` follows the literal.
5. **Line terminators** (step 2): a lone carriage return ends a line, in `SourceText`, line comments and strings alike.
6. **Sandbox audit** (step 5a): also rejects `ldc` of a class, references to own methods the class does not declare,
   listed members invoked with the wrong opcode, fields, static initialisers and native methods.
