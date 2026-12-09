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
- Java references *(M3)*: `==` and `!=` compare identity, as Java's `==` does, and only between two declared class
  types (`T` or `T?`) of which one is assignable to the other. They are not defined on opaque values, nor between a
  `string` and any other reference: the identity of strings and of value-based Java classes (boxed numbers,
  `List.of`, `java.time`) depends on JVM caches and interning, which would break determinism. `x == null` and
  `x != null`, in either order, are allowed for every nullable value, opaque ones included, and for nothing else.
  No other operator applies to references (10.2).
- `string?` *(M3)*: `==` and `!=` compare by content, and `null` is equal only to `null`; a `string` and a `string?`
  can be compared. The ordering operators do not apply to `string?`.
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

An `if` used as a value must have an `else` branch, and all its branches must have the same type, or *(M3)* types
assignable to the widest of them (4.4), which is then the type of the value: a `Hero` branch and an `Entity` branch
give an `Entity`, a `Hero` and a `Hero?` give a `Hero?`. The type comes from the branches alone, never from where the
value goes, and `null` is assignable only to a nullable type: so `if ok { "a" } else { null }` is a compile error, even
as the initialiser of a `string?`, since neither `string` nor `null` is assignable to the other. Give one branch the
nullable type (a `string?` variable, or a nullable result from Java). A block without a trailing expression has no
value, and using it as a value is a compile error. A `break` or `continue` inside a block or
`if` used as a value cannot leave it for a loop outside: `let x = { break; 1 };` is a compile error; `return` can.
A branch that returns still needs a value of the branch's type until a type for values that never exist arrives (M4):
`if x < 0 { return -1; 0 } else { x }`, where the placeholder `0` is reported as unreachable code.

A block or `if` that starts a statement is a statement, and needs no `;` (7). When it is the last item of its
enclosing block and no `;` follows it, it is that block's trailing expression: its value is the block's value when the
block is used as a value, and is discarded otherwise. So `let v = { let t = f(); if t > 0 { t } else { 0 } };` gives
`v` the value of the `if`.

### 6.7 Calls and member access

`function(arguments)`, `value.field`, `value.method(arguments)`, `Type.staticMember` (Java classes, M3),
`new Type(arguments)` (Java classes, M3), and `TypeName { field: value }` for struct and variant construction (M4).
Arguments are evaluated left to right, after the receiver, and every operand is evaluated before the operation; the
evaluation order of every expression is left to right.

*(M1, M2, M3)* The callable names are the module's functions, `print`, the conversions (6.8), the functions of `math`
(14.3) and `random` (14.5), and the host functions of the global scope (11.1); the members are those of strings (6.5)
and numbers (14.2), those of the namespaces `math`, `random` and the global scope's, and the visible members of the
declared Java classes (10.3). A `.` directly after the digits of an integer literal is read as a decimal point, so
`1.isNaN()` is a malformed number literal: a member of an integer literal needs parentheses, as in `(1).member`.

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
`${}`. A Java object and a `string?` have no text form (6.10): test a `string?` with `if let` first (8.4). An embedded
expression may be any expression, strings and interpolations included, so `"${ if ok { "yes" } else { "no" } }"` is
valid. The whole literal lies on one line (3.3).

### 6.10 Text form of values *(M0)*

`print` and `string(...)` use one canonical text form:

- `i32`: decimal, with a leading `-` for negative values.
- `f32`: the shortest decimal that rounds to the value, as Java's `Float.toString` (JDK 19 and later) defines it:
  `1.0`, `0.1`, `1.0E10`, `-0.0`, `NaN`, `Infinity`, `-Infinity`.
- `bool`: `true` or `false`.
- `string`: the string itself.

*(M3)* Java references have no text form, nullable or not, and neither has a `string?`: they cannot be printed,
interpolated or converted with `string(...)`. A Java object's `toString()` is not visible unless its class redeclares
it, and its result could depend on identity hash codes. A host that wants a text form exposes a method that returns a
`String`.

### 6.11 Lambdas *(M6)*

```
lambda = "fn" , "(" , [ lambda-parameters ] , ")" , [ "->" , type ] , ( "=>" , expression | block ) ;
```

`fn(x: i32) -> i32 { return x * 2; }`, or with an expression body, `fn(x: i32) => x * 2`. Parameter types may be
omitted when the expected function type gives them: `particles.removeWhere(fn(p) => p.life <= 0.0)`. A lambda
captures the variables it uses **by value** at the moment it is created; it cannot assign to them. A lambda that does
not outlive the expression that creates it (an argument to a built-in collection operation, or to a function that
only calls it) does not allocate: the compiler inlines it or passes its captures as arguments ([design 5.12](../design/05-12-function-values-events-coroutines.md)).

### 6.12 Java objects *(M3)*

`new Type(arguments)` constructs a declared Java class. `value.method(...)` and `value.field` use its visible
instance members, `Type.method(...)` and `Type.FIELD` its static ones, enum constants included. A value of a nullable
type `T?` has no members until it is checked, with `if let` (8.4; `match` comes in M4). See section 10.

```
let counter = new Counter(1);
counter.increment();
print(counter.get());           // 2
print(Counter.LIMIT);           // a static field
let north = Direction.NORTH;    // an enum constant
```
