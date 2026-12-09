# The imgn script language

This is the language reference: lexical structure, grammar, types and typing rules, and the runtime semantics a
script can observe. The architecture behind it is in [DESIGN.md](DESIGN.md).

**Status of this document.** Milestone 0 drafts the whole language so that every later milestone refines one coherent
design. Each section is tagged with the milestone that implements it, for example *(M4)*. A section tagged with a
milestone that is not complete yet is a draft: the milestone that implements it may refine it, and records every
change in its design document. Sections tagged *(M0)*, *(M1)* or *(M2)* describe what works today.

## 1. Overview

imgn script is a small, statically and strongly typed language for game logic, embedded in a Java host. It reads like
a C-family language with Rust- or Swift-style declarations:

```
struct Particle {
    position: vec2,
    velocity: vec2,
    life: f32,
}

var particles: List<Particle> = [];

export fn update(dt: f32) {
    for var particle in particles {
        particle.position += particle.velocity * dt;
        particle.life -= dt;
    }
    particles.removeWhere(fn(particle) => particle.life <= 0.0);
}
```

Design principles:

- **Every type is known at compile time.** No dynamic type, no implicit conversion that loses information, no null
  outside Java values. Type errors are compile errors.
- **Values, not objects.** Structs, sum types and vectors are values without identity: assignment copies, equality
  compares fields. The compiler keeps them in JVM locals and primitive columns, so game arithmetic does not allocate.
- **Faults are not exceptions.** Expected failures are `Option` and `Result` values handled with `match`; faults such as
  division by zero are traps that end the call from the host. There is no `try`/`catch`.
- **The host decides what scripts can reach.** Scripts see only the Java classes the host declares on the engine.

## 2. Source files and modules *(M0, M1; module variables M2, modules M6)*

A script source is UTF-8 text. By convention script files use the extension `.script`. Each source is compiled as one
**module**; the host gives the module its name when it loads the source (the file name has no meaning to the
language). A module body is a sequence of declarations and statements:

```
module-body = { declaration | statement } ;
```

Top-level statements form the module's **initialiser**. It runs once, in source order, when the module is first
installed into a VM, interleaved with the initialisers of top-level variables. Declarations (functions, types) are
visible throughout the module regardless of order. Top-level variables and constants are visible in every function,
and in top-level code (top-level statements and the initialisers of top-level variables and constants) only after
their declaration: using one earlier is a compile error (`'limit' is used before its declaration`).

*(M1, M2)* A module body holds functions (5.3), constants (5.2), module variables (5.1) and statements:

```
const rounds = 3;
var total = 0;

fn square(x: i32) -> i32 {
    return x * x;
}

for i in 0..rounds {
    total += square(i);
}
print(total);
```

*(M2)* Installation is all or nothing. If the initialiser traps, the module is not installed: its variables are
dropped, its functions were never callable, and the host can load it again, with fresh variables. What the
initialiser did to state outside the module, such as assigning a global variable (11.1) or calling a host function,
is not undone.

The initialiser runs **only on first installation**. When a module is hot-reloaded (M7) or its state is restored from
a save (M7), top-level statements do not run again; only the initialisers of module variables that did not exist
before are evaluated, each on its own (DESIGN.md 5.13). Effects that must happen on every load belong in an exported
function the host calls.

**No read before initialisation** *(M2)*. A module variable may be used by a function declared anywhere, but the
initialiser must not reach a variable before its declaration has run. The compiler checks this conservatively over the
module's call graph: a top-level statement or variable initialiser that calls a function of the same module counts as
using (reading or assigning) every module variable that function uses, directly or through the functions it calls.
If one of those variables is declared later in the module, or is the one whose initialiser makes the call, the call
is a compile error:

```
fn total() -> i32 {
    return score * 2;
}

print(total());   // error: 'score' is used before its initialiser runs (through the call of 'total')
var score = 1;
```

A call on a path that never runs (inside `if false { ... }`) still counts. When functions become values (M6), taking
a function as a value counts as calling it. Imported modules are always fully initialised first (11.3), so only the
module's own variables matter.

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
keywords (all reserved now, even those whose feature comes later):

```
as break const continue coroutine else enum export false fn for from global if import in let match module
new null on operator return self start struct true var wait while
```

The built-in type names `i32`, `f32`, `bool`, `string`,
`vec2`, `vec3`, `vec4`, `quat`, `Option`, `Result`, `Array`, `List`, `Map`, `Subscription` and `Coroutine`, the
built-in function `print`, the namespaces `math`, `random` and `events`, and the variants `Some`, `None`, `Ok` and
`Err` are not keywords but **predeclared names**: no function, constant, variable or parameter may be declared with one
of them. Every one is reserved now, also those whose feature comes in a later milestone; using one of those before its
milestone is a compile error saying it is not supported yet.

### 3.3 Literals

```
integer-literal = decimal-digits | "0x" , hex-digits | "0b" , binary-digits ;
float-literal   = decimal-digits , "." , decimal-digits , [ exponent ]
                | decimal-digits , exponent ;
exponent        = ( "e" | "E" ) , [ "+" | "-" ] , decimal-digits ;
decimal-digits  = digit , { digit | "_" } ;
bool-literal    = "true" | "false" ;
string-literal  = '"' , { string-character | escape | interpolation } , '"' ;
```

- An **integer literal** has type `i32`. Its value must fit in 32 bits: decimal literals must be at most
  `2147483647`, except that `-2147483648` is accepted as the negation of a literal; hexadecimal and binary literals may
  use all 32 bits (`0xFFFFFFFF` is `-1`, and negating it gives `1`). A literal out of range is a compile error.
  Underscores separate digits: they may not start or end a digit group or follow each other (`1__0`, `1_`, `0x_FF` are
  malformed). Leading zeros are allowed and do not mean octal (`007` is `7`). The prefixes are lower case (`0X1F` is
  malformed).
- A number immediately followed by a letter, a digit of another base or `_` is malformed (`1abc`, `0b102`, `1e`,
  `1e+`). A `.` after digits starts a fraction only when a digit follows; `1..5` is an integer followed by `..`, and
  `1.` alone is malformed.
- A **float literal** has type `f32`. It needs a digit on each side of the decimal point (`1.0`, not `1.` or `.5`). Its
  value is the decimal value rounded to the nearest `f32` (round half to even); a literal that rounds to infinity is a
  compile error, while one that rounds to a subnormal value or to zero is allowed. Rounding a literal is not a
  conversion: the literal denotes the nearest `f32`.
- **Negative literals.** A prefix `-` whose operand is directly an integer literal (not parenthesised; whitespace
  between them is allowed) forms one negative literal, so `-2147483648` and `- 2147483648` are `i32.min`, while
  `-(2147483648)` and `x - 2147483648` are errors (the literal alone is out of range).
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

## 4. Types

### 4.1 Overview

| Type                          | Values                                         | Milestone |
|-------------------------------|------------------------------------------------|-----------|
| `i32`                         | 32-bit two's complement integers               | M0        |
| `f32`                         | IEEE 754 binary32 numbers                      | M0        |
| `bool`                        | `true`, `false`                                | M0        |
| `string`                      | immutable sequences of UTF-16 code units       | M0        |
| `struct` types                | value records of named fields                  | M4        |
| `enum` types                  | closed sum types (tagged unions)               | M4        |
| `Option<T>`, `Result<T, E>`   | built-in sum types                             | M4        |
| `vec2`, `vec3`, `vec4`, `quat` | built-in `f32` vector and quaternion structs  | M4        |
| `Array<T>`                    | fixed-length sequences (struct arrays)         | M5        |
| `List<T>`                     | growable sequences                             | M5        |
| `Map<K, V>`                   | insertion-ordered maps                         | M5        |
| `fn(A, B) -> R`               | function values                                | M6        |
| `Subscription`, `Coroutine`   | handles to event subscriptions and coroutines  | M6, M10   |
| declared Java classes         | references to host objects                     | M3        |
| `T?` for a Java class `T`, and `string?` | a value from Java that may be `null` | M3        |

`T?` arises only from Java: a nullable Java reference, or a nullable Java `String`. Script values are never null.

There is no `void` type that can be written: a function that returns nothing omits `->`. Internally such a function
returns the *unit* type, which has no values a script can store.

### 4.2 Type equivalence

Built-in types are equal by name and type arguments. Struct and enum types are **nominal**: two declarations with the
same fields are different types. Function types are structural. A declared Java class type is equal only to itself;
subtyping between Java classes follows the Java class hierarchy restricted to declared classes (see 10).

### 4.3 No implicit conversions

No value changes type implicitly, with these exceptions, none of which can lose information:

- a value of a declared Java class converts to a declared supertype of that class (M3);
- `T` converts to `T?` for Java class types (M3);
- at a call to a Java method, `i32` converts to Java `long` and `double`, and `f32` to Java `double` (M3).

Every other conversion is written explicitly (see 6.8).

## 5. Declarations

### 5.1 Variables *(local M1, module M2)*

```
variable-declaration = ( "let" | "var" ) , identifier , [ ":" , type ] , "=" , expression , ";" ;
```

`let` declares an immutable binding, `var` a mutable one. The type is written or inferred from the initialiser; an
initialiser is always required, so no variable is ever read before it has a value. A variable's type never changes.

```
let maxHealth = 100;          // i32
var speed: f32 = 2.5;
var name = "Ada";             // string
```

With a type annotation, the initialiser must have exactly that type; until M3 the types that can be written are `i32`,
`f32`, `bool` and `string`. An initialiser that produces no value (a call of a function without a return type) is a
compile error. Only a `var` can be assigned (7).

A local variable is visible from the end of its declaration (so `let x = x + 1;` reads an outer `x`) to the end of the
enclosing block. A declaration may shadow a variable of an outer block, a parameter, a constant or a function, but not
a variable of the same block (compile error). Shadowing produces a warning when the shadowed variable is a parameter,
at any block depth of the function.

*(M2)* A top-level `let`/`var` declares a **module variable**. Its state lives in the VM and persists between calls
for the life of the VM:

```
var visits = 0;

export fn visit() -> i32 {
    visits += 1;
    return visits;
}
```

A module variable follows the rules of a local variable, except for its scope:

- It is visible in every function of the module, wherever it is declared, and in top-level code only after its
  declaration (section 2). So its own initialiser cannot read it: `var score = score + 1;` at the top level is a compile
  error, even when a global `score` exists (11.1), whereas a local declared that way reads an outer `score`.
- It shares the module's top-level names with functions and constants: one name, one definition. A local may shadow
  it.
- A `var` module variable can be assigned by any code of the module; a `let` one only by its declaration.
- The initialiser of a top-level variable runs once, as part of the module's initialiser (section 2), which the
  compiler checks never reaches a variable before its declaration has run.

Module variables are private to their module: `export var` is a compile error until M6, which adds exported variables,
read-only to importers (11.3).

### 5.2 Constants *(M1)*

```
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , constant-expression , ";" ;
```

`const` declares a **compile-time constant**, at the top level or in a block. Its value is computed when the module is
compiled, and every use compiles to that value: a constant has no storage. The initialiser must be a **constant
expression**, or the declaration is a compile error: literals, interpolated strings whose parts are constant,
constants visible at that point (global constants the host defines included, 11.1), `i32.min`, `i32.max`, the `f32` constants (14.2), `math.pi`, `math.tau`, parentheses,
every prefix and binary operator applied to constant operands, and the conversions `i32(...)`, `f32(...)` and
`string(...)` of a constant. Variables (module or global) and calls (host functions and `random` included) are not
constant. Later milestones may add forms.

```
const maxHealth = 100;
const title: string = "Level ${maxHealth / 10}";
```

A constant means exactly what its expression would mean at run time (wrapping `i32`, IEEE `f32`, the text forms of
6.10). `&&` and `||` short-circuit: the right operand of `false && ...` is checked but not evaluated, so
`false && 1 / 0 == 0` is the constant `false`. An `i32` division or remainder by zero that is evaluated is a compile
error, since a constant has no run time at which to trap. Ordinary expressions are not folded: `print(1 / 0);` traps.

A top-level constant is visible in every function, and in top-level code only after its declaration (section 2), so
constants cannot depend on each other in a cycle; a constant in a block follows the rules of local variables. A
constant cannot be assigned. Folding is bounded, because compilation runs inside the game: a folded string longer than
65535 bytes in modified UTF-8, the limit of a class-file constant, is a compile error, and so is more than 1 MiB of
string work (strings built and compared) by all the constant expressions of one module.

Because the code that uses a constant folds its value, the value is part of the constant's signature (DESIGN.md 5.9):
redefining a global constant with another value is a signature change, handled like a change of type (11.1).

### 5.3 Functions *(M1)*

```
function-declaration = [ "export" ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
```

Functions are declared at the top level only (`fn` inside a block is a compile error) and are visible throughout the
module. Parameters are immutable bindings; a function has at most 255 parameters. Functions may be recursive and
mutually recursive. Overloading by parameter types is not allowed within a module: one name, one function. A function
is not a value: it can only be called (function values are M6).

A call passes one argument per parameter, each of exactly the parameter's type (no implicit conversion). The arguments
are evaluated left to right, then the function runs.

A function with a return type `-> T` returns with `return expression;`, whose value must be a `T`, and must return on
every path: the end of its body must be unreachable, or it is a compile error. Reachability follows Java's rules:
`return`, `break` and `continue` do not complete normally; a block does not if one of its statements does not; an `if`
with an `else` does not when none of its branches does; a `while` whose condition is a constant expression with the
value `true` does not, unless a reachable `break` leaves it; every other statement does, `for` included, unless an
expression it always evaluates cannot complete normally. Such an expression is a block or an `if` used as a value
that cannot complete (`let v = { return 1; 0 };`), or an expression that always evaluates one; the right operand of
`&&` and `||` does not count, since it may not run. The statements after it are unreachable code. A body that ends
with an expression without `;` does not return it: that is a compile error that says to use `return`. A function
without a return type returns with `return;` or by reaching the end of its body.

An **entry point** is an exported function the host calls, such as `export fn update(dt: f32)`. *(M2)* The host can
call any exported function of an installed module, and only those (DESIGN.md 5.5); a module's functions become
callable once its initialiser has returned (section 2). `export` before anything but `fn` is a compile error until
the milestones that export variables (M6) and types (M4).

### 5.4 Structs *(M4)*

```
struct-declaration = [ "export" ] , "struct" , identifier , "{" , struct-member , { struct-member } , "}" ;
struct-member      = field , "," | method | operator-definition ;
field              = identifier , ":" , type , [ "=" , constant-expression ] ;
```

A struct is a value type with named fields. Fields may have constant default values. Methods and operators are
declared in the struct body:

```
struct Money {
    cents: i32,

    fn dollars(self) -> f32 {
        return f32(self.cents) / 100.0;
    }

    operator +(self, other: Money) -> Money {
        return Money { cents: self.cents + other.cents };
    }
}
```

- **Construction:** `Money { cents: 250 }`. Every field without a default must be given; order is free.
- **Value semantics:** assignment and argument passing copy. `==` and `!=` compare field by field, each field with its
  own type's `==` (see 6.3); they are defined for a struct only if every field type has `==`. There is no reference
  equality and no null struct.
- **Field update:** a field of a `var` struct can be assigned: `money.cents += 5;`.
- **Methods** take `self` by value and cannot modify it; they return new values. Methods are called with
  `value.method(arguments)`.
- A struct cannot contain itself, directly or through other structs or sum types (it would have infinite size); use a
  `List` for recursive data.

### 5.5 Sum types *(M4)*

```
enum-declaration = [ "export" ] , "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                   { method | operator-definition } , "}" ;
variant          = identifier , [ "{" , fields , "}" | "(" , types , ")" ] ;
```

An `enum` is a closed set of variants, each with its own fields: named (`Hit { damage: i32 }`), positional
(`Heal(i32)`), or none (`Miss`). Sum types are values with the same semantics as structs.

```
enum AttackOutcome {
    Hit { damage: i32, critical: bool },
    Heal(i32),
    Miss,
}

let outcome = AttackOutcome.Hit { damage: 12, critical: false };
```

Variants are written qualified by the enum name in expressions. In patterns whose scrutinee has a known enum type,
the variant name may be written unqualified.

### 5.6 Option and Result *(M4)*

The built-in sum types:

```
enum Option<T> { Some(T), None }
enum Result<T, E> { Ok(T), Err(E) }
```

Their variants are predeclared unqualified: `Some(3)`, `None`, `Ok(value)`, `Err("not enough gold")`. `None` needs an
expected type to infer `T`. These are the only generic types besides `Array`, `List` and `Map`; scripts cannot declare
their own generic types or functions.

### 5.7 Operator definitions *(M4)*

```
operator-definition = "operator" , overloadable-operator , "(" , operator-parameters , ")" , "->" , type , block ;
overloadable-operator = "+" | "-" | "*" | "/" | "%" | "<" ;
operator-parameters = operator-parameter , [ "," , operator-parameter ] ;
operator-parameter  = "self" | parameter ;
method              = "fn" , identifier , "(" , "self" , { "," , parameter } , ")" , [ "->" , type ] , block ;
```

`self` may stand in either position of an operator, so `operator *(self, scale: f32)` and
`operator *(scale: f32, self)` are both valid.

A struct or enum may define the binary arithmetic operators `+ - * / %`, unary `-` (one parameter), and `<`. Defining
`<` also defines `>`, `<=` and `>=` in terms of it. `==` and `!=` are always field-wise and cannot be redefined.
Assignment, logic, indexing, member access and calls cannot be overloaded, and no new operators can be invented.
At least one parameter must be of the declaring type; the other may be any type, which allows `vector * scale` and
`scale * vector` as two definitions. Compound assignment `a += b` is defined whenever `a + b` is and has type `a`.

### 5.8 Event handlers and coroutines

See sections 12 and 13.

## 6. Expressions

### 6.1 Precedence

From lowest to highest; binary operators of the same level associate to the left:

| Level | Operators                          | Notes                              |
|-------|------------------------------------|------------------------------------|
| 1     | `\|\|`                             | short-circuit                      |
| 2     | `&&`                               | short-circuit                      |
| 3     | `==` `!=`                          | not chainable                      |
| 4     | `<` `<=` `>` `>=`                  | not chainable                      |
| 5     | `..` `..=`                         | ranges, only in `for` and patterns |
| 6     | `\|`                               | bitwise or                         |
| 7     | `^`                                | bitwise xor                        |
| 8     | `&`                                | bitwise and                        |
| 9     | `<<` `>>` `>>>`                    | shifts                             |
| 10    | `+` `-`                            |                                    |
| 11    | `*` `/` `%`                        |                                    |
| 12    | unary `-` `!` `~`                  | prefix                             |
| 13    | `.` `()` `[]`                      | postfix                            |

Code may nest at most 256 levels deep: each block, each `if`, `while` and `for`, each parenthesised or argument
expression, each prefix operator, each call and member access, and each operator of a chain such as `a + b + c` is a
level; an `else if` chain counts once however long it is, and an interpolated expression is one level inside its
string. Deeper code is a compile error (`E0105`); the limit keeps a hostile script from exhausting the compiler.

Comparison operators do not chain: `a < b < c` is a compile error, as is `a == b == c`; neither do ranges (`0..1..2`).
Bitwise operators bind tighter than comparisons, unlike C, so `flags & mask == 0` means `(flags & mask) == 0`.

### 6.2 Arithmetic *(M0)*

`+ - * / %` take two operands of the same numeric type and return that type. Unary `-` negates.

**`i32`:** two's complement, wrapping on overflow in every operation, including `-i32.min` and `i32.min / -1` (both
`i32.min`). `/` truncates toward zero; `%` has the sign of the dividend. Division or remainder by zero **traps**
with `integer division by zero`.

**`f32`:** IEEE 754 binary32 with round-to-nearest-even, no fused multiply-add, and no extended precision, so every
operation is bit-identical on every machine. Division by zero gives an infinity or NaN and does not trap. `%` is the
truncating remainder (the sign of the dividend, like C `fmodf`).

The bitwise operators `& | ^ ~` and the shifts `<< >> >>>` take `i32` *(M1)*. Shift counts are masked to their low 5
bits, so `1 << 33` is `2`. `>>` is arithmetic, `>>>` logical.

### 6.3 Comparison and equality *(M0, string ordering M1)*

`== != < <= > >=` compare two operands of the same type and return `bool`.

- `i32`: numeric order.
- `f32`: IEEE 754 comparison. NaN is unordered: every comparison with NaN is `false`, except `!=`, which is `true`;
  so `x == x` is `false` when `x` is NaN. `-0.0 == 0.0` is `true`.
- `bool`: only `==` and `!=`.
- `string`: `==` and `!=` compare by content (code unit by code unit). *(M1)* `< <= > >=` order lexicographically by
  UTF-16 code unit, as Java's `String.compareTo` does: a string comes before every longer string it is a prefix of, and
  `""` before every other string. This order is the same on every machine and does not depend on locale.
- Structs and sum types: `==` and `!=` field-wise (M4); `<` and the others only if the type defines `<`.
- Arrays, lists and maps (M5): `==` and `!=` element by element (maps: same keys with equal values, in any order),
  defined when the element types have `==`.
- Java references (M3): `==` and `!=` compare identity, as Java's `==` does; `x == null` is allowed only for `T?`.
- Function values, subscriptions and coroutine handles have no `==`; neither do structs, sum types or collections
  that contain them.

For the places where a total order or an equivalence relation is needed, NaN is handled differently, as the
**identity rule**: map keys (M5), `match` literal patterns (8.2) and sorting (M5) treat all NaN values as one value
equal to itself, and distinguish `-0.0` from `0.0`; sorting puts `-0.0` before `0.0` and NaN after positive infinity.
This is the order of Java's `Float.compare`.

### 6.4 Logic *(M0)*

`&&` and `||` take `bool` operands and short-circuit. `!` negates a `bool`. There is no truthiness: `if count` is a
type error.

### 6.5 Strings *(M0, members M1)*

`+` concatenates two strings. It is not defined between a string and any other type: write an explicit conversion or
use interpolation. *(M1)* Strings have these members:

| Member                     | Result   | Meaning                                                                    |
|----------------------------|----------|----------------------------------------------------------------------------|
| `s.length`                 | `i32`    | number of UTF-16 code units                                                |
| `s.substring(start, end)`  | `string` | code units `start` (inclusive) to `end` (exclusive); traps with `index out of bounds` unless `0 <= start <= end <= s.length` |
| `s.contains(t)`            | `bool`   | whether `t` occurs in `s`                                                  |
| `s.startsWith(t)`, `s.endsWith(t)` | `bool` | whether `s` starts or ends with `t`                                |
| `s.trim()`                 | `string` | `s` without its leading and trailing characters at or below U+0020         |

`length` is a property, the others are methods: calling `length`, or using a method without calling it, is a compile
error. Every member works on UTF-16 code units only, so its result is the same on every machine. Searching for a
position (`indexOf`) comes with `Option` (M4), so that "not found" is a value rather than `-1`.

**No case mapping.** The language has no `toUpperCase` or `toLowerCase`: the JDK's case mappings follow the Unicode
version of the running Java release, which changes between releases, so they could differ between two players'
machines, and an ASCII-only mapping would be wrong for most languages. A host that needs case mapping can expose its
own Java method (M3).

### 6.6 Blocks as expressions *(M1)*

A block `{ statements ; expression }` whose last element is an expression without a semicolon has the value of that
expression. Blocks appear as values in `if` expressions and `match` arms:

```
let larger = if a > b { a } else { b };
```

An `if` used as a value must have an `else` branch, and all its branches must have the same type. A block without a
trailing expression has no value, and using it as a value is a compile error. A `break` or `continue` inside a block or
`if` used as a value cannot leave it for a loop outside: `let x = { break; 1 };` is a compile error; `return` can.
A branch that returns still needs a value of the branch's type until a type for values that never exist arrives (M4):
`if x < 0 { return -1; 0 } else { x }`, where the placeholder `0` is reported as unreachable code.

A block or `if` that starts a statement is a statement, and needs no `;` (7). When it is the last item of its
enclosing block and no `;` follows it, it is that block's trailing expression: its value is the block's value when the
block is used as a value, and is discarded otherwise. So `let v = { let t = f(); if t > 0 { t } else { 0 } };` gives
`v` the value of the `if`.

### 6.7 Calls and member access

`function(arguments)`, `value.field`, `value.method(arguments)`, `Type.staticMember` (Java classes, M3), and
`TypeName { field: value }` for struct and variant construction (M4). Arguments are evaluated left to right, and every
operand is evaluated before the operation; the evaluation order of every expression is left to right.

*(M1, M2)* The callable names are the module's functions, `print`, the conversions (6.8), the functions of `math`
(14.3) and `random` (14.5), and the host functions of the global scope (11.1); the members are those of strings (6.5)
and numbers (14.2), and those of the namespaces `math`, `random` and the global scope's. A `.` directly after the digits of an integer
literal is read as a decimal point, so `1.isNaN()` is a malformed number literal: a member of an integer literal needs
parentheses, as in `(1).member`.

### 6.8 Conversions *(M1)*

Conversions are written as calls of the target type:

| Expression    | Meaning                                                                         |
|---------------|---------------------------------------------------------------------------------|
| `f32(i)`      | nearest `f32` to the `i32` value (round half to even)                           |
| `i32(f)`      | truncates toward zero; NaN gives 0; out-of-range values saturate to `i32.min`/`i32.max` |
| `string(x)`   | the text form of an `i32`, `f32` or `bool` (see 6.10)                           |

These are the Java conversions `(float)`, `(int)` and the canonical text forms, so they are the same on every
machine. `math.round`, `math.floor` and `math.ceil` return `f32`; rounding to `i32` combines them with `i32(...)`.

Converting a value to its own type is allowed and does nothing. Every other conversion (`i32(true)`, `f32("1.5")`) is a
compile error: parsing a number from text arrives with `Option` (M4).

### 6.9 String interpolation *(M1)*

`"hp: ${hp}/${maxHp}"` evaluates each embedded expression, converts it with the rules of `string(...)`, and
concatenates. Only `i32`, `f32`, `bool` and `string` can be interpolated, plus types that define a
`fn toString(self) -> string` method (M4); an expression without a value is a compile error, and so is an empty
`${}`. An embedded expression may be any expression, strings and interpolations included, so
`"${ if ok { "yes" } else { "no" } }"` is valid. The whole literal lies on one line (3.3).

### 6.10 Text form of values *(M0)*

`print` and `string(...)` use one canonical text form:

- `i32`: decimal, with a leading `-` for negative values.
- `f32`: the shortest decimal that rounds to the value, as Java's `Float.toString` (JDK 19 and later) defines it:
  `1.0`, `0.1`, `1.0E10`, `-0.0`, `NaN`, `Infinity`, `-Infinity`.
- `bool`: `true` or `false`.
- `string`: the string itself.

### 6.11 Lambdas *(M6)*

```
lambda = "fn" , "(" , [ lambda-parameters ] , ")" , [ "->" , type ] , ( "=>" , expression | block ) ;
```

`fn(x: i32) -> i32 { return x * 2; }`, or with an expression body, `fn(x: i32) => x * 2`. Parameter types may be
omitted when the expected function type gives them: `particles.removeWhere(fn(p) => p.life <= 0.0)`. A lambda
captures the variables it uses **by value** at the moment it is created; it cannot assign to them. A lambda that does
not outlive the expression that creates it (an argument to a built-in collection operation, or to a function that
only calls it) does not allocate: the compiler inlines it or passes its captures as arguments (DESIGN.md 5.12).

### 6.12 Java objects *(M3)*

`new Type(arguments)` constructs a declared Java class. `value.method(...)`, `value.field`, `Type.method(...)` and
`Type.FIELD` access its visible members. A value of a nullable type `T?` must be checked before use, with `match`
(`null` pattern) or `if let`. See section 10.

## 7. Statements *(M1, unless noted)*

```
statement = variable-declaration | constant-declaration | expression-statement | assignment | if-statement
          | while-statement | for-statement | "break" , ";" | "continue" , ";" | return-statement | block ;
block     = "{" , { statement } , [ expression ] , "}" ;
```

- **Expression statement** *(M0)*: an expression followed by `;`. Only calls, blocks, `if`, `match` (M4) and `start`
  (M10) may be used as statements; `1 + 2;` is a compile error ("expression result is unused"). The value of a call
  used as a statement is discarded. A block or `if` that starts a statement needs no `;`, and is the trailing
  expression of its enclosing block when it ends it (6.6). The trailing expression of a block used as a statement
  (including the bodies of `if`, loops and functions) follows the same rule as an expression statement, so
  `if ready { print("go") }` needs no `;`.
- **Assignment**: `place = expression;` and compound forms `place op= expression;` for every operator of 3.4
  (`+= -= *= /= %= &= |= ^= <<= >>= >>>=`). A place is a `var` variable, a global variable, a field of a place (M4),
  an element `list[index]` (M5), or a writable Java field (M3). *(M2)* It is a `var` local or module variable, or a
  global variable that is not read-only, named by its path (`questFlags.villageFound = true;`, 11.1). Assigning to a
  `let` variable, a parameter, a `for` loop variable, a constant (a script's, a global one, or a built-in one such as
  `math.pi`), a function, a namespace or a member of a value (`title.length`) is a compile error, and so is
  assigning a read-only global variable. The value must have the place's type. `x op= e` is defined when `x op e` is, has the type of `x` and evaluates `x` once. Assignment is a statement,
  not an expression, so `a = b = c;` is a compile error.
- **if**: `if condition { ... } else if condition { ... } else { ... }`. No parentheses are needed around the
  condition; braces are always required. The condition is a `bool`. Since a `{` after the condition opens the body, a
  block in the condition needs parentheses: `if ({ ... }) { ... }`. As a statement, `else` is optional; as a value, see
  6.6. `if let pattern = expression { ... } else { ... }` matches a refutable pattern (M4).
- **while**: `while condition { ... }`, with a `bool` condition. The rule for blocks in the condition applies here and
  to the range of a `for` too.
- **for**: `for index in start..end { ... }` (exclusive end) and `start..=end` (inclusive end) over `i32`; the bounds
  are evaluated once, left to right, before the first iteration, and an empty range runs no iteration. The loop
  variable is immutable and fresh in each iteration; an inclusive range ending at `i32.max` ends normally. A range is
  allowed only there (and in patterns, M4), parenthesised or not. `for element in collection { ... }` iterates a list in
  order, or a map in insertion order with `for key, value in map` (M5). `for var element in list` iterates by
  reference so the body can update the element in place (M5, see 9.5).
- **break** and **continue** apply to the innermost loop and are compile errors outside a loop. `continue` in a `for`
  loop goes on with the next value of the range. Neither may leave a block or `if` used as a value (6.6).
- **return**: `return expression;` or `return;`, only inside a function (5.3); top-level code and snippets (11.2)
  cannot `return`.
- **Unreachable code**: a statement after one that cannot complete normally (5.3), or a block's final value after it,
  gets a warning (`unreachable code`, once per block). It is still checked for errors, but never runs.

## 8. Pattern matching *(M4)*

### 8.1 The match expression

```
match-expression = "match" , expression , "{" , arm , { "," , arm } , [ "," ] , "}" ;
arm              = pattern , [ "if" , expression ] , "=>" , ( expression | block ) ;
```

`match` evaluates its scrutinee once, then the arms in order; the first arm whose pattern matches and whose guard is
`true` is chosen, and its value is the value of the `match`. All arms must have the same type when the `match` is used
as a value.

```
let message = match outcome {
    Hit { damage, critical: true } => "critical hit for ${damage}",
    Hit { damage, .. } if damage > 50 => "massive hit",
    Hit { .. } => "hit",
    Heal(amount) => "healed ${amount}",
    Miss => "missed",
};
```

### 8.2 Patterns

| Pattern                          | Matches                                                                    |
|----------------------------------|----------------------------------------------------------------------------|
| `_`                              | anything, binds nothing                                                    |
| `name`                           | anything, binds it to an immutable variable `name`                         |
| `42`, `-1`, `true`, `"north"`    | a literal (`==`; for `f32` the identity rule of 6.3)                       |
| `f32.nan`                        | any NaN                                                                    |
| `1..10`, `1..=10`, `0.0..1.0`, `"a"..="m"` | a range of `i32`, `f32` or `string`, tested with the IEEE comparisons of 6.3: `f32` ranges never match NaN, and `0.0..1.0` contains `-0.0` |
| `Direction.NORTH`                | a constant of a declared Java enum (M3/M4)                                 |
| `Point { x, y: 0.0 }`            | a struct, destructuring fields; `..` ignores the remaining fields          |
| `Hit { damage, .. }`, `Heal(n)`, `Miss` | a variant of a sum type, destructuring its fields                   |
| `Some(pattern)`, `None`, `Ok(p)`, `Err(p)` | the built-in sum types                                           |
| `Monster monster`                | a declared Java class (type test and binding in one step) (M3/M4)          |
| `null`                           | a `null` Java reference (only for nullable types `T?`)                     |
| `pattern \| pattern`             | either alternative; both must bind the same names with the same types      |

Patterns nest: `Some(Hit { damage: 1..=10, .. })`. A binding pattern in a nullable position narrows `T?` to `T`.

### 8.3 Exhaustiveness and reachability

A `match` must be exhaustive: for every value of the scrutinee type some arm matches. Guarded arms do not count toward
exhaustiveness. A non-exhaustive `match` is a compile error that names an example of an uncovered value (for example
`missing case: Hit { critical: false, .. }`). `bool`, sum types, `Option`, `Result`, nullable types, declared Java enums
and declared sealed Java hierarchies can be covered exhaustively by listing their cases; `i32`, `f32` and `string` need
a wildcard or binding arm, except that `i32` ranges covering `i32.min..=i32.max` are exhaustive (`f32` always needs a
wildcard or binding arm, since infinities cannot be written as patterns). A declared sealed Java hierarchy is exhaustive
only over its declared permitted subclasses: if any permitted subclass is not declared on the engine, it cannot be
named, and the `match` needs a wildcard or a pattern on the sealed supertype. An arm that can never be chosen because
earlier unguarded arms cover everything it matches is a compile **warning** (`unreachable pattern`).

## 9. Collections *(M5)*

### 9.1 Arrays

`Array<T>` is a fixed-length sequence: its length is set when it is created and never changes. It is the language's
**struct array**: an `Array` of a struct or sum type is stored as columns (DESIGN.md 4.2). Creation:
`Array.filled(length, value)` and literals `Array.of(a, b, c)`. Operations: `array.length`, `array[index]` (read and
write; traps with `index out of bounds` outside `0..length`), `array.get(index)` returning `Option<T>`, iteration with
`for`.

### 9.2 Lists

`List<T>` is a growable sequence, also stored as columns when `T` is a struct or sum type. Literals: `[1, 2, 3]`, and
`[]` when the type is known from context. Operations: `list.length`, `list[index]` (as for arrays), `list.add(v)`,
`list.insert(index, v)`, `list.removeAt(index)`, `list.removeWhere(predicate)`, `list.clear()`, `list.get(index)`,
iteration with `for`. Collection operations that take a function (`removeWhere`, and later sorting and searching) are
compiled for the element layout, with the lambda inlined, so they neither box elements nor allocate a closure.

### 9.3 Maps

`Map<K, V>` maps keys to values and iterates in insertion order. Keys can be `i32`, `f32` (identity rule of 6.3),
`bool`, `string`, and structs or sum types built only from those. Literals: `["sword": 10, "shield": 5]`, and `[:]` for
an empty map. `map.get(key)` returns `Option<V>`; `map[key] = value` inserts or replaces; `map.remove(key)` returns
`Option<V>`; `map.contains(key)`, `map.length`.

### 9.4 Value semantics

Arrays, lists and maps are **values**, like structs: assigning one to another variable, storing it in a field or
another collection, or capturing it in a lambda gives an independent copy; changing the copy never changes the
original. Passing one as an argument does not copy, because parameters are immutable. The implementation shares the
storage and copies only when a shared collection is about to be modified (copy-on-write, DESIGN.md 4.2), so a
collection held in one place and modified in place is never copied.

### 9.5 Element access and stale handles

A collection of structs is stored as columns, so there is no object to hold a reference to. The language therefore has
**no element references that outlive a statement**, with one exception: the loop variable of `for var element in
collection` is an alias of the current element for the body of the loop, and writes to its fields go straight to the
columns. While such a loop runs, a list cannot change its length: `add`, `insert`, `remove...` and `clear` on the
iterated list are compile errors when the list is named directly in the body, and trap (`collection modified during
iteration`) at the modifying call when reached indirectly, before anything is changed. Elsewhere, elements are
addressed by index (`list[i].hp -= 1`); an index is just an `i32`, which never "goes stale": it may only be out of
bounds, which traps.

### 9.6 Host-owned arrays

A host can expose its own primitive arrays as an `Array` of a struct, bound to a global name (DESIGN.md 4.2). Scripts
read and write its elements in place with the usual syntax; the host controls its length, and the binding itself cannot
be assigned. Copying it into a script variable (`let snapshot = hostParticles;`) produces an ordinary script-owned
array.

## 10. Java integration *(M3)*

- Only classes the host declared on the engine are visible, under the name the host chose (by default the simple
  class name). Scripts cannot write a fully qualified Java name; there is no syntax for it.
- Visible members: the public constructors, methods and fields the host exposed (all public members by default).
  Members inherited from undeclared supertypes, and every member that leads to reflection, class loading or method
  handles (`getClass`, `Class`, `ClassLoader`, `java.lang.invoke`, `java.lang.reflect`), are never visible.
- **Type mapping:** Java `int`, `float`, `boolean` and `String` are `i32`, `f32`, `bool` and `string`. A Java `long`
  or `double` parameter accepts `i32`/`f32` implicitly (no information lost). The other cases use conversion forms
  that are valid only in one position, since `long`, `double`, `short`, `byte` and `char` are not script types:
  - *result forms*, whose argument must be directly a call of a Java method or a read of a Java field of that type:
    `i32.fromLong(entity.getId())` (traps if the value does not fit), `i32.wrapLong(...)` (keeps the low 32 bits),
    `f32.fromDouble(...)` (rounds to nearest), `i32.fromShort(...)`, `i32.fromByte(...)`, `i32.fromChar(...)`;
  - *argument forms*, valid only directly as an argument of a Java call: `i32.toShort(x)`, `i32.toByte(x)`,
    `i32.toChar(x)` (each traps if the value does not fit).
- **Generics and arrays.** Java generics are seen after erasure: a type variable or a generic type whose class is not
  declared appears as its nearest declared bound, or as opaque. Java arrays are never script types: a Java array
  parameter or result is opaque (stored and passed back, never indexed). Hosts expose data through methods or
  host-owned arrays (9.6).
- A Java type that is not declared appears as its nearest declared supertype, or as an **opaque** value that can be
  stored and passed back to Java but has no members.
- **Overloads** are resolved at compile time by the Java rules, restricted to the visible members and the conversions
  above; an ambiguous call is a compile error.
- **Nullability:** a type from Java is non-null if it is annotated `@NonNull` or lies in a `@NullMarked` scope
  (JSpecify), and nullable (`T?`) otherwise. The engine reads these annotations by name from the declared classes when
  the host declares them, so JSpecify need not be present at run time; without annotations every Java reference type is
  nullable. A host can override the nullness of a member when declaring it. Strings from Java follow the same rule: a
  nullable `String` is `string?`. A value declared non-null that is nonetheless `null` when it comes back from Java
  traps at that point (`java returned null`), never later inside script code.
- **Records:** a struct mapped to a Java record converts at the call boundary in both directions (DESIGN.md 4.1).
- **Exceptions:** an exception (a `java.lang.Exception`) thrown by a Java method traps, unless the host mapped that
  exception type to a result for that method, in which case the script sees the method as returning `Result<T, E>`.
  JVM errors are not caught, except `StackOverflowError`, which becomes the `call depth exceeded` trap.

## 11. Scopes, snippets and modules *(M2; modules M6)*

### 11.1 The global scope *(M2)*

Each VM has one **global scope**: the definitions the host makes from Java, which every module and snippet of the VM
sees. There are four kinds:

| Definition            | Defined with                                  | Scripts can                                      |
|-----------------------|-----------------------------------------------|--------------------------------------------------|
| variable              | `vm.defineVariable`                           | read and assign it                               |
| read-only variable    | `vm.defineReadOnlyVariable`                   | read it (the host sets it, every frame if it likes) |
| constant              | `vm.defineConstant`, `Engine.Builder`         | use its value, as a `const` of their own         |
| host function         | `vm.defineFunction`, `Engine.Builder`         | call it                                          |

Definitions made on the engine are shared by every VM of the engine, and a VM cannot redefine them. The types of
variables and constants, and the parameter and return types of host functions, are `i32`, `f32`, `bool` and `string`
(M3 adds declared Java classes).

**Paths and namespaces.** A definition's name is a **path**: one or more identifiers separated by `.`, such as `gold`,
`character.current.MOD` or `dice.roll`. No segment may be a keyword or `_`, and the first may not be a predeclared name
(3.2), so `math.foo` cannot extend the built-in namespace. Every proper prefix of a defined path (`character`,
`character.current`) is a **namespace**: a name that has members but no value. A path is either a definition or a
namespace, never both. Scripts reach a definition through member access, segment by segment:

```
if character.current.MOD > 2 {
    questFlags.villageFound = true;
}
```

A namespace used as a value or assigned is a compile error (`'character' is a namespace, not a value`), and so is an
unknown member, named with the namespace's path (`'character.current' has no member 'level'`); a first segment that
names nothing is an unknown name. Namespaces cannot be passed or stored.

**Name lookup.** A name is looked up in the local scopes, from the innermost out, then among the module's own top-level
names (functions, constants, module variables), then in the global scope. Imports (M6) will come between the module and
the global scope. So a local or a module's own top-level name hides a global of the same name, silently, since globals
may be defined after the module was written; a module variable hides it even in top-level code before its declaration,
where using the name is an error (section 2). Predeclared names (3.2) cannot be defined anywhere, so no definition
hides them. A snippet (11.2) has no module scope: it sees its own locals, then the global scope.

**Variables.** A global variable is read and assigned like a module variable, with its path as the place
(`character.current.gold += 5;`). Assigning a read-only one is a compile error (`cannot assign to
'character.current.level' because it is read-only`). A global variable's value is VM state: every module and snippet
sees the same variable, and a value one assigns is what the next one reads.

**Constants.** Each use of a global constant compiles to its value, as for a script's `const`, so it may appear in a
constant expression (5.2) and costs nothing at run time. An `f32` constant is compared by its bits (every NaN is one
value, and `-0.0` differs from `0.0`) when the host redefines it.

**Host functions.** A host function is called like a script function: one argument of exactly the parameter's type per
parameter, evaluated left to right, and a function without a return type is used as a statement. It is not a value
(`let f = dice.roll;` is a compile error), and a call of it is not a constant expression. A host function may call
back into the VM, for example to call a script function; a trap in that nested call passes through the host function
unchanged. An exception it throws traps with `java exception` at the line of the script call, and a `null` it returns
for a `string` traps with `java returned null` there, so no `null` reaches script code (section 15).

**Redefinition.** The host may define a path again while scripts run. With the same kind and signature (a variable's
type and read-only flag, a constant's type and value, a function's parameter and return types), the definition is
kept: a variable gets the new value, and a function's calls, from code installed before or after, go to the new
implementation from the next call. Any other redefinition is rejected while an installed module uses the path, so
installed code never sees a definition change type. When no module uses it, the old definition is retired and the
new one replaces it; snippets that used it are compiled again at their next evaluation (11.2).

### 11.2 Snippets *(M2)*

A **snippet** is a piece of script text the host evaluates against a VM, such as a dialogue condition or a line typed
into a console. Its text is the contents of a block: statements, then an optional trailing expression.

```
snippet = { statement } , [ expression ] ;
```

```
roll("1d20") + character.current.MOD >= 12
```

A snippet is compiled in the global scope (11.1): it sees the global definitions, the predeclared names (`print`,
`math`, `random`...) and its own locals, but no module's top-level names (a snippet in a module's scope comes with the
console, M9). Its `let`, `var` and `const` declare locals of the snippet, which end with it. Every rule of a block
applies unchanged: `fn` is a compile error, and so are `return` (a snippet is not a function) and `break` or `continue`
outside a loop.

As in a block, every statement of a snippet ends with `;`, the last one included; only the trailing expression goes
without. An assignment is a statement, not an expression, so a console line that only adds gold needs its `;`:

```
gold += 100;    // a snippet without a value
gold += 100     // error: expected ';', found end of file
```

**Result.** The host states the type of result it expects:

- `i32`, `f32`, `bool` or `string`: the snippet must end with a trailing expression of exactly that type, which gives
  its result. Another type is a compile error at the trailing expression (`the snippet must produce a value of type
  'bool' but produces 'i32'`), and a snippet without a trailing expression, or whose trailing expression has no value
  (a call of `print`), is one at the end of its text (`... but produces no value`).
- no value (`void`): the snippet is a block used as a statement, so its trailing expression must be a call, a block or
  an `if`, and its value is discarded (6.6, 7).
- no stated type: a trailing expression with a value gives the result, whatever its type; otherwise, and for a trailing
  `if` without `else`, the snippet has no value. A console evaluates `gold += 100; gold` this way.

A snippet is evaluated as often as the host likes; it is compiled against the VM's definitions as they are when it is
first evaluated. After the host retires a definition it uses (11.1), its next evaluation compiles it again, so a
snippet always means what its text means against the current definitions, and fails to compile once a name it uses is
gone or changed type. Diagnostics of a snippet give lines and columns within its text. In a trap's stack trace, the
frame of a snippet names `<snippet>` as its module and function.

### 11.3 Modules and imports *(M6)*

```
import-declaration = "import" , module-path , [ "as" , identifier ] , ";"
                   | "from" , module-path , "import" , identifier , { "," , identifier } , ";" ;
module-path        = identifier , { "." , identifier } ;
export-modifier    = "export" , [ "global" ] ;
```

- A module's top-level names are private unless marked `export`. `import combat;` makes `combat.applyDamage(...)`
  available; `from combat import applyDamage, Damage;` imports names directly.
- Exported module variables are read-only to importers: only the owning module assigns them.
- Modules can publish names into the global scope with `export global` (which also exports them). A module cannot
  replace a global name defined by someone else unless the host allows it. Name lookup order inside a module: local
  scopes, then the module's own top-level names, then imported names, then the global scope.
- Imports must form an acyclic graph; a cycle is a load error naming the cycle. Modules are loaded in dependency order.

## 12. Events *(M6)*

The host declares event types on the engine, each with a payload type: a struct the host declares through the engine
builder, or a struct mapped to a Java record. A module handles events with a declaration or dynamically:

```
on EntityHit(hit) {
    if hit.damage > 10 { print("ouch"); }
}

var logging: Subscription = events.EntityHit.subscribe(fn(hit) => log(hit.damage));
logging.cancel();
```

- An `on` declaration is part of the module's code, not of its state: it is registered when the module is installed,
  and on hot reload or restore the module's declared handlers are replaced by those of the current code, in
  declaration order.
- `subscribe` returns a `Subscription`, a VM value that can be stored and is saved with the VM; the subscribed function
  value is saved with it (DESIGN.md 5.12).
- Handlers run in registration order, grouped by module load order; a handler added during dispatch first runs for
  the next event, and a handler removed during dispatch does not run again, including for the current event if it has
  not run yet. A trap in one handler does not stop the others unless the host asks for that.

## 13. Coroutines *(M10)*

```
coroutine fn openingScene(hero: Npc) {
    say(hero, "Where am I?");
    wait 2.0;
    say(hero, "I should find the village.");
    wait until questFlags.villageFound;
}

let scene: Coroutine = start openingScene(currentHero);
```

A `coroutine fn` may suspend with `wait seconds;`, `wait until condition;` or `wait next;` (one host step). `start`
launches a coroutine and returns a `Coroutine` handle (to query or cancel it); the coroutine then runs when the host
advances the VM's coroutine scheduler. Suspended coroutines are part of the saved VM state. Only `coroutine fn` bodies
may contain `wait`, and a coroutine can call ordinary functions but not wait inside them. A suspended coroutine whose
code changed since it was saved or reloaded follows DESIGN.md 5.12.

## 14. Standard library

### 14.1 Printing *(M0)*

`print(value)` writes the text form of an `i32`, `f32`, `bool` or `string` value (6.10) to the VM's print sink, which
the host provides, as one call of the sink. The text may itself contain line breaks (`print("a\nb")`). From M4 `print`
also accepts any type with a `toString` method.

### 14.2 Numbers *(M1)*

| Name                   | Value                                                                       |
|------------------------|-----------------------------------------------------------------------------|
| `i32.min`, `i32.max`   | −2147483648, 2147483647                                                     |
| `f32.nan`              | NaN                                                                         |
| `f32.infinity`         | positive infinity (`-f32.infinity` is negative infinity)                   |
| `f32.max`              | the largest finite value, `3.4028235E38`                                    |
| `f32.min`              | the most negative finite value, `-3.4028235E38`                             |
| `f32.minPositive`      | the smallest positive normal value, `1.1754944E-38`                         |
| `f32.epsilon`          | the difference between 1.0 and the next larger `f32`, 2⁻²³ (`1.1920929E-7`) |

These are constants, not functions: `i32.max()` is a compile error. On an `f32` value, `x.isNaN()` returns whether `x`
is NaN, and `x.isFinite()` whether it is neither infinite nor NaN.

No operation exposes the sign or payload bits of a NaN: comparisons treat every NaN alike, `string(...)` gives `NaN`,
and there is no bit-level conversion.

### 14.3 Deterministic math *(M1)*

The `math` namespace, called as `math.sqrt(x)`. `math` is not a value, and its functions are not function values
(M6). Every function returns the same bits on every machine:

| Function                        | Types                          | Definition and guaranteed precision                                    |
|---------------------------------|--------------------------------|------------------------------------------------------------------------|
| `abs(x)`                        | `i32`, `f32`                   | `i32`: `abs(i32.min)` is `i32.min` (wraps); `f32`: clears the sign bit. Exact |
| `min(a, b)`, `max(a, b)`        | `i32`, `f32`                   | `f32`: NaN if either is NaN; `-0.0 < 0.0`. Exact                        |
| `clamp(x, low, high)`           | `i32`, `f32`                   | `max(low, min(x, high))`, so `low` wins if `low > high`. Exact          |
| `sign(x)`                       | `i32`, `f32`                   | −1, 0, 1 (`f32`: keeps the sign of zero, NaN gives NaN). Exact          |
| `floor`, `ceil`, `trunc`        | `f32`                          | exact                                                                   |
| `round(x)`                      | `f32`                          | to the nearest integer, halves away from zero, `-0.3` gives `-0.0`. Exact |
| `sqrt(x)`                       | `f32`                          | correctly rounded                                                       |
| `pow`, `exp`, `log`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `atan2(y, x)`, `hypot(x, y)` | `f32` | faithfully rounded: less than 1 ulp from the exact result whenever that result is finite in `f32`; a result beyond `f32.max` gives infinity (`math.exp(89.0)`) |
| `lerp(a, b, t)`                 | `f32`                          | exactly `a + (b - a) * t` in `f32` arithmetic (three roundings); `lerp(a, b, 1.0)` need not equal `b` |
| `pi`, `tau`                     | `f32` constants                | the `f32` nearest to π and 2π                                           |

The form of a function defined on both types is chosen by the argument types; mixing `i32` and `f32` arguments is a
compile error (no implicit conversion). The basis is `StrictMath` (fdlibm, whose results the Java specification fixes
bit for bit) evaluated in double precision and rounded once to `f32`.

### 14.4 Vectors and quaternions *(M4)*

`vec2`, `vec3`, `vec4` are built-in structs of `f32` fields `x`, `y`, `z`, `w`. Construction `vec3(1.0, 2.0, 3.0)`;
component-wise `+ - * /`, scaling by `f32` on either side, unary `-`, `dot`, `cross` (`vec3`), `length`,
`lengthSquared`, `normalized`, `distance`, `lerp`.

**Quaternions are included, matrices are not.** `quat` (fields `x`, `y`, `z`, `w`) is a built-in struct with
construction from an axis and angle, multiplication, `conjugate`, `normalized`, rotation of a `vec3`, and `slerp`:
rotating and turning things toward targets is everyday gameplay logic, and a quaternion is four `f32` that scalarise
as cheaply as a `vec4`. Matrices are left out: composing transforms is the host engine's work, a `mat4` would be
sixteen scalars in every local, parameter and column, and a host that wants matrix operations in scripts can expose
them as Java methods on its own matrix class.

### 14.5 Randomness *(M2)*

The `random` namespace draws from the VM's deterministic generator:

| Function                 | Result | Meaning                                                                          |
|--------------------------|--------|----------------------------------------------------------------------------------|
| `random.nextI32(bound)`  | `i32`  | uniform in `0..bound` (`bound` excluded); traps with `invalid argument` if `bound <= 0` |
| `random.nextF32()`       | `f32`  | uniform in `[0, 1)`, a multiple of 2⁻²⁴                                          |
| `random.range(min, max)` | `i32`  | uniform in `min..=max` (both included: `random.range(1, 6)` rolls a die); traps with `invalid argument` if `min > max` |
| `random.range(min, max)` | `f32`  | `min + (max - min) * random.nextF32()` in `f32` arithmetic, but at most `max`, so in `[min, max]`; traps with `invalid argument` unless `min <= max` and `max - min` is finite (so if either is NaN) |

The form of `range` is chosen by the argument types, as for `math`; mixing `i32` and `f32` is a compile error. `random`
is not a value, and its functions are not function values (M6).

The generator is **PCG32** (PCG-XSH-RR with a 64-bit state, on PCG's default stream), with Lemire's method for the
bounded draws (DESIGN.md 5.14): its results are a function of its seed and of the draws made, in order, the same on
every machine and every Java release. Each VM has one generator, which scripts and the host share: a host function
such as a dice roller draws from the same sequence. A new VM's generator is seeded with `0`; only the host seeds it
(`vm.random().seed(...)`), so a script cannot. Its state is part of the saved VM state (M7).

## 15. Runtime errors *(M0 for division, M1, M2; M3, M5, M8)*

A **trap** ends the current call from the host into the VM; the script cannot catch it. Traps:

| Trap                                    | Cause                                                          | Milestone |
|-----------------------------------------|----------------------------------------------------------------|-----------|
| `integer division by zero`              | `i32` `/` or `%` by zero                                       | M0        |
| `index out of bounds`                   | `substring` outside the string (M1); array or list index outside `0..length` (M5) | M1, M5    |
| `java exception`                        | an exception thrown by a host function (M2) or a Java method not mapped to a result (M3) | M2, M3 |
| `java returned null`                    | `null` returned by a host function for a `string` (M2), or a Java value declared non-null that was `null` (M3) | M2, M3 |
| `invalid argument`                      | a function of `random` called outside its domain (14.5)        | M2        |
| `collection modified during iteration`  | length change of a list iterated with `for var` (9.5)          | M5        |
| `conversion out of range`               | checked conversions such as `i32.fromLong`                     | M3        |
| `execution budget exceeded`             | the call ran too long                                          | M8        |
| `call depth exceeded`                   | nesting deeper than the limit (M8); until then, a call that overflowed the thread's stack | M1, M8 |
| `allocation budget exceeded`, `collection too large`, `string too large`, `vm size exceeded` | resource limits | M8 |

The host receives a trap as one exception type carrying the trap kind, a script stack trace (module, function, line),
the module at fault (that of the innermost script frame), and the Java cause if any. A trap raised by a host function
(`java exception`, `java returned null`) has as its innermost frame the script call of the function, and as its cause
the exception, if any. When a host function calls back into the VM and that nested call traps, the trap passes through
the host function unchanged, unless the host function catches it, and ends the script call that called it too.

**Call depth before M8.** Until M8 counts call depth, `call depth exceeded` is raised when script code overflows the
JVM's thread stack, so runaway recursion still reaches the host as a trap. The depth at which it happens depends on
the thread's stack size and on whether the JVM interpreted or compiled the frames, so it is not the same on every
machine; scripts that stay within the stack behave identically everywhere. The overflow can also strike inside host
code a script calls (the print sink, a host function), leaving that code's state half-updated. The trap's script stack
trace comes from the JVM's, which keeps at most 1024 frames by default, so the outermost frames of a deep recursion may
be missing.

## 16. Grammar summary

Draft grammar for the whole language (ISO EBNF). Milestones refine it; the parser is hand-written recursive descent
with precedence climbing for binary operators.

```
module-body        = { import-declaration } , { top-level-item } ;
snippet            = { statement } , [ expression ] ;
top-level-item     = function-declaration | struct-declaration | enum-declaration | variable-declaration
                   | constant-declaration | handler-declaration | coroutine-declaration | statement ;
handler-declaration   = "on" , identifier , "(" , identifier , ")" , block ;
coroutine-declaration = [ export-modifier ] , "coroutine" , "fn" , identifier , "(" , [ parameters ] , ")" , block ;
(function, struct, enum and variable declarations may start with an export-modifier at top level)

type               = named-type , [ "?" ]
                   | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
named-type         = identifier , [ "<" , type , { "," , type } , ">" ] ;
path               = identifier , { "." , identifier } ;

statement          = variable-declaration | constant-declaration | assignment | expression-statement | if-statement
                   | while-statement | for-statement | break-statement | continue-statement
                   | return-statement | wait-statement | block ;
assignment         = place , assignment-operator , expression , ";" ;
place              = identifier , { "." , identifier | "[" , expression , "]" } ;
assignment-operator = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
expression-statement = expression , ";" ;
if-statement       = "if" , condition , block , [ "else" , ( if-statement | block ) ] ;
condition          = head-expression | "let" , pattern , "=" , head-expression ;
while-statement    = "while" , head-expression , block ;
for-statement      = "for" , [ "var" ] , identifier , [ "," , identifier ] , "in" , head-expression , block ;
wait-statement     = "wait" , ( expression | "until" , expression | "next" ) , ";" ;

expression         = or-expression ;
head-expression    = expression ;                (with the construction restriction below)
or-expression      = and-expression , { "||" , and-expression } ;
and-expression     = equality , { "&&" , equality } ;
equality           = comparison , [ ( "==" | "!=" ) , comparison ] ;
comparison         = range , [ ( "<" | "<=" | ">" | ">=" ) , range ] ;
range              = bit-or , [ ( ".." | "..=" ) , bit-or ] ;
bit-or             = bit-xor , { "|" , bit-xor } ;
bit-xor            = bit-and , { "^" , bit-and } ;
bit-and            = shift , { "&" , shift } ;
shift              = additive , { ( "<<" | ">>" | ">>>" ) , additive } ;
additive           = multiplicative , { ( "+" | "-" ) , multiplicative } ;
multiplicative     = unary , { ( "*" | "/" | "%" ) , unary } ;
unary              = ( "-" | "!" | "~" ) , unary | postfix ;
postfix            = primary , { "." , identifier | "(" , [ arguments ] , ")" | "[" , expression , "]" } ;
primary            = literal | identifier | "(" , expression , ")" | block | if-expression
                   | match-expression | lambda | list-literal | map-literal | construction
                   | "new" , named-type , "(" , [ arguments ] , ")" | "start" , postfix ;
if-expression      = "if" , condition , block , "else" , ( if-expression | block ) ;
construction       = path , "{" , [ field-initialiser , { "," , field-initialiser } , [ "," ] ] , "}" ;
field-initialiser  = identifier , ":" , expression | identifier ;      (shorthand: field = variable of that name)
list-literal       = "[" , [ expression , { "," , expression } , [ "," ] ] , "]" ;
map-literal        = "[" , ":" , "]" | "[" , expression , ":" , expression ,
                     { "," , expression , ":" , expression } , [ "," ] , "]" ;
arguments          = expression , { "," , expression } , [ "," ] ;

pattern            = alternative-pattern ;
alternative-pattern = single-pattern , { "|" , single-pattern } ;
single-pattern     = "_" | identifier | literal-pattern | range-pattern | "null"
                   | path                                               (enum variant, Java enum constant, `None`)
                   | path , "(" , pattern , { "," , pattern } , ")"      (positional variant)
                   | path , "{" , [ field-pattern , { "," , field-pattern } ] , [ "," , ".." | ".." ] , "}"
                   | named-type , identifier ;                          (Java type pattern)
field-pattern      = identifier , [ ":" , pattern ] ;
literal-pattern    = [ "-" ] , ( integer-literal | float-literal ) | bool-literal | string-literal | "f32" , "." , "nan" ;
range-pattern      = literal-pattern , ( ".." | "..=" ) , literal-pattern ;
match-expression   = "match" , head-expression , "{" , arm , { "," , arm } , [ "," ] , "}" ;
arm                = pattern , [ "if" , expression ] , "=>" , ( expression | block ) ;
```

`wait until` and `wait next` use contextual words (`until`, `next` are not reserved). **Construction restriction:** in
a `head-expression` (the condition of `if` and `while`, the collection of `for`, the scrutinee of `match`), a
construction `Name { ... }` is not allowed anywhere outside parentheses, brackets or a call's argument list, so that
`while i < n { ... }` and `if flag { ... }` are unambiguous; write `if (point == Point { x: 0.0, y: 0.0 }) { ... }`.
For the same reason a block is not allowed in a `head-expression` outside parentheses, a call's argument list, an
interpolation or another block: write `if ({ ... }) { ... }`.

### 16.1 Implemented subset

Milestones 0 to 2 implement this subset:

```
module-body          = { top-level-item } ;
snippet              = { statement } , [ expression ] ;
top-level-item       = function-declaration | statement ;      (a top-level let or var declares a module variable)
function-declaration = [ "export" ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
type                 = identifier ;                            (i32, f32, bool or string)

statement            = constant-declaration | variable-declaration | assignment | if-statement
                     | while-statement | for-statement | "break" , ";" | "continue" , ";"
                     | "return" , [ expression ] , ";" | block | expression , ";" ;
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , expression , ";" ;
variable-declaration = ( "let" | "var" ) , identifier , [ ":" , type ] , "=" , expression , ";" ;
assignment           = path , assignment-operator , expression , ";" ;
path                 = identifier , { "." , identifier } ;
assignment-operator  = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
if-statement         = "if" , head-expression , block , [ "else" , ( if-statement | block ) ] ;
while-statement      = "while" , head-expression , block ;
for-statement        = "for" , identifier , "in" , head-expression , block ;     (its head-expression is a range)
block                = "{" , { statement } , [ expression ] , "}" ;

expression           = or-expression ;
head-expression      = expression ;                (no block outside parentheses, arguments, interpolations, blocks)
or-expression        = and-expression , { "||" , and-expression } ;
and-expression       = equality , { "&&" , equality } ;
equality             = comparison , [ ( "==" | "!=" ) , comparison ] ;
comparison           = range , [ ( "<" | "<=" | ">" | ">=" ) , range ] ;
range                = bit-or , [ ( ".." | "..=" ) , bit-or ] ;              (only as the range of a for)
bit-or               = bit-xor , { "|" , bit-xor } ;
bit-xor              = bit-and , { "^" , bit-and } ;
bit-and              = shift , { "&" , shift } ;
shift                = additive , { ( "<<" | ">>" | ">>>" ) , additive } ;
additive             = multiplicative , { ( "+" | "-" ) , multiplicative } ;
multiplicative       = unary , { ( "*" | "/" | "%" ) , unary } ;
unary                = ( "-" | "!" | "~" ) , unary | postfix ;
postfix              = primary , { "." , identifier | "(" , [ arguments ] , ")" } ;
primary              = integer-literal | float-literal | bool-literal | string-literal
                     | identifier | "(" , expression , ")" | block | if-expression ;
if-expression        = "if" , head-expression , block , "else" , ( if-expression | block ) ;
arguments            = expression , { "," , expression } , [ "," ] ;
```

A statement that starts with `{` or `if` is a block or `if` statement, never the start of an expression statement;
when it ends its enclosing block without a `;`, it is that block's trailing expression (6.6), as is an expression
before the closing `}` without a `;`. `fn` inside a block or a snippet and `export` before anything but `fn` are
errors. A string literal may contain interpolations (3.3). Comments, all literal forms, every operator of 6.1 except
`[]`, and the statements of section 7 work as described above, with the restrictions stated there for M1 and M2.
