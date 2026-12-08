# Diagnostics

Every compile error and warning the compiler reports. Codes are stable: a code is never reused for another problem.
Messages are meant for people and may be reworded. Errors are `E` followed by four digits, warnings `W`: `E00xx` for
lexical errors, `E01xx` for syntax errors, `E02xx` for semantic errors. Each code has at least one test in the script
test suite (`script/src/test/scripts/`), and `ScriptSuiteCoverageTest` checks that this page and the suite list every
code.

A diagnostic is shown as `source:line:column: error CODE: message`.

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

### E0006

`string interpolation is not supported yet; write '\${' for a literal '${'`: an unescaped `${` in a string literal.
Interpolation arrives in milestone 1; until then the error keeps the meaning of such strings from changing silently.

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

`string literal is too long: 70000 bytes, the limit is 65535`: a class file stores a string constant in at most 65535
bytes of modified UTF-8 (one byte for most ASCII characters, two or three for others). Tested from Java
(`CompilerLimitsTest`), since its script would be over 64 KiB.

## Syntax errors

### E0101

`expected an expression, found ')'`: an operand is missing, or a construct of a later milestone was used.

```
print(1 + );
```

### E0102

`expected ';', found identifier 'print'`: a required token is missing. The error is placed just after the previous
token, on the line where the missing token was due.

### E0103

`comparison operators cannot be chained; use '&&' to combine comparisons`: `a < b < c` or `a == b != c`.

### E0104

`integer literal '2147483648' is out of range for 'i32'`: 2147483648 is only valid directly after a `-`
(`-2147483648`).

### E0105

`expression is nested too deeply; the limit is 256 levels`: parentheses, prefix operators, calls and chains of binary
operators (each operator of `1 + 1 + 1` counts as a level) nested more than 256 deep. The limit keeps a hostile script
from overflowing the compiler's stack.

## Semantic errors

### E0201

`unknown name 'x'`: a name that is not defined.

### E0202

`operator '+' cannot be applied to 'i32' and 'f32'`: a binary operator used on operand types it does not accept.
There are no implicit conversions.

### E0203

`operator '!' cannot be applied to 'i32'`: a prefix operator used on an operand type it does not accept.

### E0204

`'print' expects 1 argument but got 2`.

### E0205

`cannot print a value of type 'unit'`: `print` takes an `i32`, `f32`, `bool` or `string`.

### E0206

`expression result is unused`: an expression statement that is not a call, such as `1 + 2;`.

### E0207

`'print' is a built-in function and must be called`: `print` used as a value.

### E0208

`a value of type 'i32' cannot be called`: a call of something that is not a function.

### E0209

`module is too large to compile: this statement generates too much code`: a statement whose code cannot fit in one
JVM method (64 KiB), or a module with too many distinct constants for one class file. Large modules are otherwise
split across several methods. Tested from Java (`CompilerLimitsTest`), since its script would be megabytes.
