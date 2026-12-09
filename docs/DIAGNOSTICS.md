# Diagnostics

Every compile error and warning the compiler reports. Codes are stable: a code is never reused for another problem.
Messages are meant for people and may be reworded. Errors are `E` followed by four digits, warnings `W`: `E00xx` for
lexical errors, `E01xx` for syntax errors, `E02xx` for semantic errors. Each code has at least one test in the script
test suite (`script/src/test/scripts/`), and `ScriptSuiteCoverageTest` checks that this page and the suite list every
code.

A diagnostic is shown on one line as `source:line:column: error CODE: message` (`Diagnostic.toString()`), or in a
terminal with the source line and carets under the problem (`Diagnostic.render()`, DESIGN.md 3.6). The diagnostics of a
snippet have the source name `<snippet>`, and lines and columns within its text. Every list of diagnostics the API
returns is in source order.

## Lexical errors

### E0001

`unexpected character '#'`: a character that cannot start any token. Invisible characters are shown by code point,
such as `U+0007`.

```
print(1 # 2);
```

### E0002

`unterminated string literal`: a string literal without its closing quote on the same line. The string ends at the
end of the line, so the next line is read normally.

```
print("never closed);
```

### E0003

`unterminated block comment`: a `/*` without a matching `*/`. Block comments do not nest.

### E0004

`invalid escape sequence '\q'`: a backslash followed by a character that is not an escape (LANGUAGE.md 3.3).

### E0005

`invalid unicode escape '\u{D800}'`: a `\u{...}` escape without digits, with more than six, naming a surrogate or a
value above `10FFFF`, or missing its braces.

### E0007

`malformed number literal '1.'`: a number with a stray point (`1.`), an exponent without digits (`1e`, `1e+`), a
prefix without digits (`0x`), misplaced underscores (`1__0`, `1_`, `0x_FF`), an upper-case prefix (`0X1F`), or letters
glued to it (`1abc`, `0b102`).

### E0008

`integer literal '2147483649' is too large`: a decimal literal above 2147483648, or a hexadecimal or binary literal
with more than 32 bits.

### E0009

`float literal '1e39' is out of range`: a float literal that rounds to infinity.

### E0010

`string is too long for a constant: 70000 bytes, the limit is 65535`: a class file stores a string constant in at most
65535 bytes of modified UTF-8 (one byte for most ASCII characters, two or three for others). This applies to a string
literal, to each piece of text of an interpolated string, and to the value of a `const` built by concatenation or
interpolation, where it is reported at the initialiser and the constant gets no value.

### E0011

`unterminated string interpolation; close it with '}' on the same line`: a line ends inside a `${...}` of a string.
A string, its interpolations included, lies on one line; the rest of the line is skipped.

## Syntax errors

### E0101

`expected an expression, found ')'`: an operand is missing, or a construct of a later milestone was used.

```
print(1 + );
```

### E0102

`expected ';', found identifier 'print'`: a required token is missing. The error is placed just after the previous
token, on the line where the missing token was due. Tokens without fixed text are named in words: `expected an
identifier, found '='`.

### E0103

`comparison operators cannot be chained; use '&&' to combine comparisons`: `a < b < c` or `a == b != c`.

### E0104

`integer literal '2147483648' is out of range for 'i32'`: 2147483648 is only valid directly after a `-`
(`-2147483648`).

### E0105

`code is nested too deeply; the limit is 256 levels`: blocks, `if`, `while` and `for` statements, parentheses, prefix
operators, calls, member accesses, string interpolations and chains of binary operators (each operator of `1 + 1 + 1`
counts as a level) nested more than 256 deep. An `else if` chain counts as one level however long it is. The limit
keeps a hostile script from overflowing the compiler's stack; the rest of the top-level statement is skipped, so the
error is reported once.

### E0106

`functions can only be declared at the top level of a module`: `fn` inside a block, or in a snippet. The declaration
is skipped.

### E0107

`only a variable can be assigned`: the target of `=` or of a compound assignment is not a place: a name, or names
separated by `.` (a global variable such as `character.current.gold`). The checker reports it too for a member of a
value, such as a string's `length`.

```
f() = 2;
```

### E0108

`only functions can be exported`: `export` before anything but `fn`.

### E0109

`ranges cannot be chained`: `0..1..2`. A range has one start and one end.

## Semantic errors

### E0201

`unknown name 'x'`: a name defined nowhere: not a local, a top-level name of the module, a global definition of
the VM nor a predeclared name. For a path such as `characters.current.MOD`, the first name is reported.

### E0202

`operator '+' cannot be applied to 'i32' and 'f32'`: a binary operator used on operand types it does not accept.
There are no implicit conversions.

### E0203

`operator '!' cannot be applied to 'i32'`: a prefix operator used on an operand type it does not accept.

### E0204

`'add' expects 2 arguments but got 1`: a call passes one argument per parameter, for `print` (one argument) as
for the module's functions and the host functions of the global scope.

### E0205

`cannot print a value of type 'unit'`: `print` takes an `i32`, `f32`, `bool` or `string`.

### E0206

`expression result is unused`: an expression statement that is not a call, a block or an `if`, such as `1 + 2;`, or
such a trailing expression in a snippet that must produce no value.

### E0207

`'tick' is a function and must be called`: a function used as a value: a module's, a host function (named by its
path, `'dice.roll' is a function and must be called`), or a built-in one such as `print`. Function values come
in a later milestone.

### E0208

`a value of type 'i32' cannot be called`: a call of something that is not a function.

### E0209

`module is too large to compile: this statement generates too much code`: a statement or a function whose code
cannot fit in one JVM method (64 KiB; the reason then names the function), a module with too many distinct constants
for one class file, or one whose distinct string constants take more than 8 MiB. Large modules are otherwise split
across several methods. A snippet compiles to one method, estimated like a function's: one too large for it gets
`module is too large to compile: the snippet generates too much code` at its start. Tested from Java
(`CompilerLimitsTest`), since its script would be megabytes.

### E0210

`expected a value of type 'f32', found 'i32'`: a value of the wrong type where one type is required: an
initialiser with a type annotation, an assigned value, a condition (`bool`). There are no implicit conversions.

```
let speed: f32 = 2;
```

### E0211

`'if' branches have different types: 'i32' and 'string'`: the branches of an `if` used as a value must all have the
same type.

### E0212

`'if' used as a value needs an 'else' branch`: without one, the `if` would have no value when no condition holds.

### E0213

`this expression produces no value`: a value is needed, but the expression is a call of a function without a return
type, or a block without a trailing expression.

```
let x = print("hi");
```

### E0214

`'x' is already defined in this scope`: a name declared twice in the same block, or by two top-level declarations of a
module (functions, constants and module variables share one namespace). An inner block may shadow it.

### E0215

`'math' is a built-in name and cannot be redefined`: the predeclared names (built-in types, functions, namespaces
and variants, including those of later milestones) cannot be declared by a script.

### E0216

`cannot assign to 'x' because it is a 'let' variable`: only `var` variables and global variables that are not
read-only can be assigned. The message says what the name is: a `let` variable, a parameter, a loop variable, a
constant (a script's, a global one, or a built-in one such as `math.pi`) or a function.

### E0217

`'break' can only be used inside a loop`: `break` or `continue` outside any `while` or `for`.

### E0218

`'break' cannot leave a block that is used as a value`: `break` or `continue` inside a block or `if` used as a value,
targeting a loop outside it: `let v = { break; 1 };`. The value being computed would be abandoned half-way. A loop
written inside the block may use them.

### E0219

`'return' can only be used inside a function`: `return` in top-level code or in a snippet, which are not functions.

### E0220

`function 'score' returns a value of type 'i32', so 'return' needs one`: `return;` in a function with a return type.

### E0221

`function 'show' does not return a value, so 'return' cannot have one`: `return value;` in a function without a
return type.

### E0222

`function 'score' must return a value of type 'i32' on every path`: the end of the body of a function with a
return type can be reached. Reachability follows Java's rules: an `if` without `else` may skip its block, a `for`
loop may run no iteration, and only a `while true` loop without a reachable `break` never ends.

### E0223

`use 'return' to return a value from a function`: the body of a function with a return type ends with an expression
without `;`, which does not return it. Write `return x * 2;`.

### E0225

`'limit' is used before its declaration`: top-level code (top-level statements and the initialisers of top-level
constants and module variables) may use a top-level constant or module variable only after its declaration, so a
module variable's initialiser cannot read the variable itself. Functions may use every top-level constant and module
variable, wherever it is declared; a call from top-level code is checked by E0239.

### E0226

`the initialiser of constant 'limit' is not a constant expression`: a `const` is initialised with literals, other
constants, and operators applied to them; not with variables or calls.

### E0227

`a range can only be used in a 'for' loop`: `..` and `..=` make the range of a `for` loop and nothing else; a range
is not a value.

```
let r = 0..10;
```

### E0228

`cannot iterate over a value of type 'string'`: in this milestone a `for` loop iterates an `i32` range only.

### E0229

`unknown type 'float'`: a type annotation names no type. The types that can be written are `i32`, `f32`, `bool` and
`string`.

### E0230

`'f32' has no member 'length'`: the type, the namespace, or the type of the value before the `.` has no member of
that name. For a global namespace, the message names its path: `'character.current' has no member 'level'`. The
members of milestone 1 are `i32.min`, `i32.max`, the constants of `f32` (`f32.nan`, `f32.infinity`, `f32.max`,
`f32.min`, `f32.minPositive`, `f32.epsilon`), `isNaN()` and `isFinite()` on `f32` values, `length` and the string
methods (`substring`, `contains`, `startsWith`, `endsWith`, `trim`) on `string` values, and the functions and
constants of `math` (LANGUAGE.md 14.3). Milestone 2 adds the functions of `random`: `nextI32`, `nextF32` and
`range` (LANGUAGE.md 14.5); scripts cannot seed the generator, so `random.seed(1)` is this error.

### E0231

`'i32' is a type, not a value`: a type or a namespace used where a value is expected, or assigned. A global namespace
is named by its path: `'character.current' is a namespace, not a value`.

### E0232

`cannot convert 'bool' to 'i32'`: `i32(...)` and `f32(...)` convert between numbers, and `string(...)` converts an
`i32`, `f32` or `bool` to its text form; converting a value to its own type does nothing. No other conversion exists:
parsing a number from text arrives with `Option`.

### E0233

`division by zero in a constant expression`: a `const` initialiser divides an `i32` by zero, which has no value; at
run time, the same division would trap. The right operand of `false && ...` or `true || ...` is not evaluated, so it
may divide by zero.

### E0234

`function 'wide' has too many parameters: 256, the limit is 255`: the JVM's limit on a method's parameters.

### E0235

`constant expressions are too large in total; the limit is 1048576 bytes`: folding constants may build and compare at
most 1 MiB of strings in one compilation, so that a script cannot make the compiler use unbounded memory or time. The
error is reported once, at the constant whose folding exceeded the budget; that constant and later ones that need
string work get no value, without further errors.

### E0236

`too many errors; stopping after 100`: the script has more than 100 errors. The compiler keeps the first 100 in report
order, reports this error at the place of the 101st, and drops the rest, so a broken or hostile script cannot make the
error list grow without bound. The stages report in their own order (the lexer, the parser, then the checker's passes)
and the list is sorted by position afterwards, so the errors kept are not always the first ones in the source, and
this error appears where its place sorts. Fix the errors shown and compile again.

### E0237

`'vec2' is a built-in name that is not supported yet`: a predeclared name whose feature comes in a later milestone
(`vec2`, `Option`, `Some`, `None`, `events`...).

### E0238

`no form of 'math.min' accepts ('i32', 'f32')`: a function with an `i32` and an `f32` form (`math.abs`, `min`, `max`,
`clamp`, `sign`, `random.range`) was called with arguments that match neither. Arguments are never converted
implicitly: write `math.min(f32(n), 2.0)`.

### E0239

`'score' is used before its initialiser runs (through the call of 'total')`: top-level code calls a function that
uses (reads or assigns) a module variable, directly or through the functions it calls, before the variable's
declaration has run. A variable's own initialiser runs before its declaration. The check is conservative: a call on a
path that never runs still counts. Declare the variable before the call. Each call is reported once per variable, in
declaration order.

### E0240

`cannot assign to 'character.current.level' because it is read-only`: the host defined this global variable as
read-only (`Vm.defineReadOnlyVariable`), so scripts can read it but not assign it; the host sets it.

```
character.current.level += 1;
```

### E0241

`the snippet must produce a value of type 'bool' but produces 'i32'`: the host asked for a snippet of a type
(`Vm.snippet` with an interface returning `boolean`, or `Engine.compileSnippet` with `ScriptType.BOOL`), and the
snippet's trailing expression has another type. There are no implicit conversions. Reported at the trailing
expression.

```
roll("1d20") + character.current.MOD
```

### E0242

`the snippet must produce a value of type 'bool' but produces no value`: the host asked for a snippet of a type, and
the snippet has no trailing expression, or one without a value, such as a call of `print`. Reported at an empty span
at the end of the snippet's last token (after its last `;`, for example), since nothing is missing anywhere else.

```
let roll = roll("1d20");
```

## Warnings

A module with warnings but no errors compiles and runs.

### W0001

`'x' shadows a parameter`: a local, at any depth of a function's blocks, with the name of one of the function's
parameters. The parameter is hidden until the end of the local's block.

### W0002

`unreachable code`: a statement or a block's final expression after one that never completes normally, such as
`break`, `continue` or `while true { }` without a `break`. It is reported once per block, on the first unreachable
statement. Unreachable code is still checked, but no code is generated for it.

### W0003

`too many warnings; stopping after 100`: the script has more than 100 warnings. The compiler keeps the first 100 in
report order, as for E0236, reports this warning at the place of the 101st, and drops the rest.

## Retired codes

Codes that are no longer reported. They are never reused for another error.

### E0006

`string interpolation is not supported yet`: reported for `${` in a string literal until milestone 1 brought string
interpolation.

### E0224

`module variables are not supported yet; use 'const' for a constant, or declare 'x' inside a block or function`:
reported for a top-level `let` or `var` until milestone 2 brought module variables.
