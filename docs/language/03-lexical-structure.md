## 3. Lexical structure *(M0; additions M1+)*

### 3.1 Whitespace and comments

A line ends at a line feed, at a carriage return followed by a line feed, or at a lone carriage return; line numbers in
diagnostics and stack traces count lines this way. Spaces, tabs, carriage returns and line feeds separate tokens and
are otherwise ignored. Line comments start with `//`
and run to the end of the line. Block comments are `/* ... */` and do not nest. An unterminated block comment is a
compile error.

### 3.2 Identifiers and keywords

```
identifier = letter , { letter | digit | "_" } | "_" , ( letter | digit | "_" ) , { letter | digit | "_" } ;
letter     = "A".."Z" | "a".."z" ;
digit      = "0".."9" ;
```

Identifiers are ASCII and case-sensitive. A lone `_` is not an identifier: it is the wildcard pattern. Reserved
keywords (`module` is reserved, though no construct uses it):

```
as break const continue coroutine else enum export false fn for from global if import in let match module
new null on operator return self start struct true var wait while
```

A keyword is never a name, so a Java member named like one (`start`, `wait`, `match`, `module`...) cannot be named
from a script: `hero.wait()` is a syntax error. A host exposes such a member under another name, through a method of
its own.

The built-in type names `i32`, `i64`, `f32`, `bool`, `string`, `vec2`, `vec3`, `vec4`, `quat`, `Option`, `Result`,
`Array`, `List`, `Map`, `Subscription` and `Coroutine`, the built-in function `print`, the namespaces `math`, `random`
and `events`, and the variants `Some`, `None`, `Ok` and `Err` are not keywords but **predeclared names**: no function,
constant, variable, parameter, pattern binding, type or variant may be declared with one of them. *(M5)* `Array`, `List`
and `Map` name the collection types (9). *(M6)* `Subscription` names the handle of a subscription and `events` the
namespace of events (12). *(M10)* `Coroutine` names the handle of a coroutine (13.4). *(after M10)* `random` stays
predeclared on an engine without the built-in generator, where using it is an error (14.5).

*(M10)* **Contextual words.** A few words mean something only where they stand, and are names everywhere else: `next`
after `wait`, followed by `;` (`wait next;`, 13.3). A local named `next` is waited on as `wait (next);`.

### 3.3 Literals

```
integer-literal = decimal-digits | "0x" , hex-digits | "0b" , binary-digits ;
i64-literal     = decimal-digits , "i64" ;
float-literal   = decimal-digits , "." , decimal-digits , [ exponent ]
                | decimal-digits , exponent ;
exponent        = ( "e" | "E" ) , [ "+" | "-" ] , decimal-digits ;
decimal-digits  = digit , { digit | "_" } ;
bool-literal    = "true" | "false" ;
string-literal  = '"' , { string-character | escape | interpolation } , '"' ;
```

- An **integer literal** has type `i32`. Its value must fit in 32 bits: decimal literals must be at most
  `2147483647`, except that `-2147483648` is accepted as the negation of a literal; hexadecimal and binary literals may
  use all 32 bits (`0xFFFFFFFF` is `-1`, and negating it gives `1`; `0x80000000` is `i32.min`, so `-0x80000000`
  overflows, E0297). A literal out of range is a compile error. Underscores separate digits: they may not start or end
  a digit group or follow each other (`1__0`, `1_`, `0x_FF` are malformed). Leading zeros are allowed and do not mean
  octal (`007` is `7`). The prefixes are lower case (`0X1F` is malformed).
- An **`i64` literal** is a decimal integer literal followed directly by the suffix `i64`, and has type `i64`:
  `5_000_000_000i64`, `0i64`. Its value must be at most `9223372036854775807` (`i64.max`), except that
  `-9223372036854775808i64` is accepted as the negation of a literal (`i64.min`); a literal out of range is a compile
  error (E0012). The suffix follows decimal digits only: `0x10i64` and `1.5i64` are malformed, and so is a suffix
  followed by more letters or digits (`5i64x`). Without the suffix, an integer literal is an `i32` wherever it stands:
  `let big: i64 = 5;` is a type error, written `5i64` or `i64(5)`.
- A number immediately followed by a letter, a digit of another base or `_` is malformed (`1abc`, `0b102`, `1e`,
  `1e+`). A `.` after digits starts a fraction only when a digit follows; `1..5` is an integer followed by `..`, and
  `1.` alone is malformed.
- A **float literal** has type `f32`. It needs a digit on each side of the decimal point (`1.0`, not `1.` or `.5`). Its
  value is the decimal value rounded to the nearest `f32` (round half to even); a literal that rounds to infinity is a
  compile error, while one that rounds to a subnormal value or to zero is allowed. Rounding a literal is not a
  conversion: the literal denotes the nearest `f32`.
- **Negative literals.** A prefix `-` whose operand is directly an integer literal (not parenthesised; whitespace
  between them is allowed) forms one negative literal, so `-2147483648` and `- 2147483648` are `i32.min`, while
  `-(2147483648)` and `x - 2147483648` are errors (the literal alone is out of range). The same holds for an `i64`
  literal: `-9223372036854775808i64` is `i64.min`.
- A **string literal** is delimited by double quotes and may not contain a raw line break; an unterminated string
  ends at the end of its line. A `\u{X}` escape is invalid when it has no digits or more than 6, names a surrogate
  (`\u{D800}`) or a value above `10FFFF`, or lacks its closing brace. Escapes: `\n`, `\r`, `\t`,
  `\\`, `\"`, `\$`, `\0`, and `\u{X}` with 1 to 6 hexadecimal digits naming a Unicode scalar value. Any other escape
  is a compile error. *(M1)* `${expression}` interpolates the value of an expression (see 6.9); `\$` writes a literal
  `$`, and a `$` not followed by `{` is an ordinary character. A string literal lies on one line, its interpolations
  included: a line that ends inside `${...}` is a compile error.

### 3.4 Operators and punctuation

```
+  -  *  /  %  &  |  ^  ~  <<  >>  >>>  !  &&  ||
== != <  <= >  >=  =  += -= *= /= %= &= |= ^= <<= >>= >>>=
(  )  {  }  [  ]  ,  .  ..  ..=  :  ;  ->  =>  ?
```
