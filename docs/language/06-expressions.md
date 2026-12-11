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
expression, each prefix operator, each call, struct construction and member access, and each operator of a chain such as
`a + b + c` is a level; a call, construction or member access is a level around all that comes before it, so the
arguments of `vec3(a, b, c).x` are two levels deeper than the expression *(M4)*; an `else if` chain counts once however
long it is, and an interpolated expression is one level inside its string. Deeper code is a compile error (`E0105`); the
limit keeps a hostile script from exhausting the compiler.

*(M5)* The postfix `[]` indexes an array, a list or a map (9.3): `list[i]`, `grid[y][x]`, `scores["ada"]`. It binds like
a call, so `-list[0]` negates the element and `units[i].hp` reads a field of it.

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

### 6.3 Comparison and equality *(M0, string ordering M1, collections M5)*

`== != < <= > >=` compare two operands of the same type and return `bool`.

- `i32`: numeric order.
- `f32`: IEEE 754 comparison. NaN is unordered: every comparison with NaN is `false`, except `!=`, which is `true`;
  so `x == x` is `false` when `x` is NaN. `-0.0 == 0.0` is `true`.
- `bool`: only `==` and `!=`.
- `string`: `==` and `!=` compare by content (code unit by code unit). *(M1)* `< <= > >=` order lexicographically by
  UTF-16 code unit, as Java's `String.compareTo` does: a string comes before every longer string it is a prefix of, and
  `""` before every other string. This order is the same on every machine and does not depend on locale.
- *(M4)* Structs, sum types, `Option`, `Result` and the vector types: `==` and `!=` compare two values of one type
  field by field, in declaration order (a sum type compares the variants, then the fields of the variant both have),
  each field with its own type's `==`: a struct holding a NaN is not equal to itself, `0.0` equals `-0.0`, strings
  compare by content and Java references by identity. Every field is compared, without short-circuit. `()` is always
  equal to itself. `< <= > >=` apply only to a type that defines `<` (5.7).
- *(M5)* Arrays, lists and maps: `==` and `!=` compare two collections of one type, defined when the element types
  (keys and values for maps) have `==`. Arrays and lists compare their lengths, then their elements in order, each
  with its type's `==`, so a list holding NaN is not equal to itself. Maps are equal when they have the same keys, by
  the identity rule below, with equal values, in any order: two equal maps may print differently, since their text
  forms follow their insertion orders (6.10). A comparison stops at the first difference. A struct or sum type holding
  a collection compares it as a field. `< <= > >=` do not apply to collections.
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
**identity rule**: map keys (M5, 9.1), `match` literal patterns (8.2) and sorting (M6) treat all NaN values as one
value equal to itself, and distinguish `-0.0` from `0.0`; sorting will put `-0.0` before `0.0` and NaN after positive
infinity, the order of Java's `Float.compare`.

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
| `s.indexOf(t)` *(M4)*      | `Option<i32>` | the code-unit index of the first occurrence of `t` in `s`, or `None`; `Some(0)` for an empty `t` |

`length` is a property, the others are methods: calling `length`, or using a method without calling it, is a compile
error. Every member works on UTF-16 code units only, so its result is the same on every machine. `indexOf` gives an
`Option`, so that "not found" is a value rather than `-1`:

```
let at = match line.indexOf(":") {
    Some(index) => index,
    None => line.length,
};
```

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
assignable to the widest of them (4.4), which is then the type of the value: a `Hero` branch and an `Entity` branch give
an `Entity`, a `Hero` and a `Hero?` give a `Hero?`. *(M4)* The arms of a `match` used as a value follow the same rule
(8.1). The type comes from the branches alone, never from where the value goes (apart from the constructions of `Option`
and `Result`, which take the type expected of the whole, 5.6), and `null` is assignable only to a nullable type: so `if
ok { "a" } else { null }` is a compile error, even as the initialiser of a `string?`, since neither `string` nor `null`
is assignable to the other. Give one branch the nullable type (a `string?` variable, or a nullable result from Java). A
block without a trailing expression has no value, and using it as a value is a compile error. A `break` or `continue`
inside a block or `if` used as a value cannot leave it for a loop outside: `let x = { break; 1 };` is a compile error;
`return` can.

*(M4)* **`never`.** A block without a trailing value whose end cannot be reached (it returns, or loops forever; `break`
and `continue` only where the block is not used as a value) has the type `never`, and so has an `if` or a `match`
every branch or arm of which has that type. `never` is assignable to every type (4.4), and a branch of type `never` is
left out when the type of an `if` or `match` value is computed, so a branch that returns needs no value:

```
let amount = if enabled { 10 } else { return 0; };      // an i32
let value = match parsed {
    Some(n) => n,
    None => { return -1; }
};
```

A block with a trailing value keeps that value's type even when its end cannot be reached: in
`if x < 0 { return -1; 0 } else { x }`, the `0` is valid, and reported as unreachable code. `let v = { return 1; };`
gives `v` the type `never`; the statements after it are unreachable. A module variable cannot take the type `never`
from its initialiser (E0282). An operator, a compound assignment, a conversion, a member access, `print`, an
interpolation or a construction (of a struct, a variant, `Some`, `Ok` or `Err`) applied to a value of type `never`
never runs, so it is not checked: it evaluates its operands up to that value, which leaves as it does, and has the
type `never` itself, so that `Some({ return 1; })` holds nothing. `&&` and `||`, which may not evaluate their right
operand, take one of type `never` for a `bool`. The patterns of a `match` or an `if let` on a value of type `never`
are never tested, so they are not checked against it, and the names they bind have the type `never`.

A block, `if` or *(M4)* `match` that starts a statement is a statement, and needs no `;` (7). When it is the last item
of its enclosing block and no `;` follows it, it is that block's trailing expression: its value is the block's value
when the block is used as a value, and is discarded otherwise. So `let v = { let t = f(); if t > 0 { t } else { 0 } };`
gives `v` the value of the `if`.

### 6.7 Calls and member access

`function(arguments)`, `value.field`, `value.method(arguments)`, `Type.staticMember` (Java classes, M3),
`new Type(arguments)` (Java classes, M3), and `TypeName { field: value }` for struct and variant construction (M4).
Arguments are evaluated left to right, after the receiver, and every operand is evaluated before the operation; the
evaluation order of every expression is left to right.

*(M1, M2, M3)* The callable names are the module's functions, `print`, the conversions (6.8), the functions of `math`
(14.3) and `random` (14.5), and the host functions of the global scope (11.1); the members are those of strings (6.5)
and numbers (14.2), those of the namespaces `math`, `random` and the global scope's, and the visible members of the
declared Java classes (10.3). *(M4)* So are the fields and methods of structs (5.4), the methods of sum types (5.5), the
members of the vector types (14.4), and `i32.parse` and `f32.parse` (6.8). *(M5)* So are the members of arrays, lists
and maps (9.3), and `Array.filled` and `List.filled` (9.2). A struct is built with `Point { x: 1, y: 2 }`, a vector also
with `vec3(x, y, z)`, and a variant with `Outcome.Hit { ... }`, `Outcome.Heal(5)` or `Outcome.Miss` (5.5). *(M5)* Reads
of collections follow the same order: `ys[f()]`, `m.get(k())` and `c.contains(x)` read the collection first, then the
index, key or argument, so `ys[f()]` reads the value `ys` had before `f` ran, even when `f` changes it. Only the places
of assignments and changing methods are resolved after their value (9.5). A `.` directly after the digits of an integer
literal is read as a decimal point, so `1.isNaN()` is a malformed number literal: a member of an integer literal needs
parentheses, as in `(1).member`.

### 6.8 Conversions *(M1)*

Conversions are written as calls of the target type:

| Expression    | Meaning                                                                         |
|---------------|---------------------------------------------------------------------------------|
| `f32(i)`      | nearest `f32` to the `i32` value (round half to even)                           |
| `i32(f)`      | truncates toward zero; NaN gives 0; out-of-range values saturate to `i32.min`/`i32.max` |
| `string(x)`   | the text form of `x`, for every value that has one (6.10)                       |

These are the Java conversions `(float)`, `(int)` and the canonical text forms, so they are the same on every
machine. `math.round`, `math.floor` and `math.ceil` return `f32`; rounding to `i32` combines them with `i32(...)`.

Converting a value to its own type is allowed and does nothing. Every other conversion (`i32(true)`, `f32("1.5")`) is a
compile error. *(M4)* A number is read from text with a parse function, which gives `None` when the text is not a
number of the required form:

| Expression     | Result        | Meaning                                                                          |
|----------------|---------------|----------------------------------------------------------------------------------|
| `i32.parse(s)` | `Option<i32>` | `s` is an optional `-` and ASCII digits, nothing else (no `+`, no spaces), within the range of `i32`; leading zeros are allowed |
| `f32.parse(s)` | `Option<f32>` | `s` is an optional `-`, ASCII digits, optionally `.` and digits, optionally `e` or `E`, an optional sign and digits; or exactly `NaN`, `Infinity` or `-Infinity`. The value is the nearest `f32` (round half to even): too large a value gives an infinity, too small a value zero |

Both accept only ASCII digits, so their results do not depend on the machine's Unicode version. `f32.parse` reads
every text form of 6.10, so `f32.parse(string(x))` gives `x` back, bit for bit apart from the payload of a NaN.

```
if let Some(count) = i32.parse(input) {
    total += count;
}
```

### 6.9 String interpolation *(M1)*

`"hp: ${hp}/${maxHp}"` evaluates each embedded expression, converts it with the rules of `string(...)`, and
concatenates. Only the values that have a text form (6.10) can be interpolated: `i32`, `f32`, `bool` and `string`, and
*(M4)* the vector types and the structs and sum types that define `toString`, and *(M5)* the collections whose element
types have a text form. An expression without a value is a compile error, and so is an empty `${}`. A Java object and a
`string?` have no text form (6.10): test a `string?` with `if let` first (8.4). An embedded expression may be any
expression, strings and interpolations included, so `"${ if ok { "yes" } else { "no" } }"` is valid. The whole literal
lies on one line (3.3).

### 6.10 Text form of values *(M0; structs M4, collections M5)*

`print` and `string(...)` use one canonical text form:

- `i32`: decimal, with a leading `-` for negative values.
- `f32`: the shortest decimal that rounds to the value, as Java's `Float.toString` (JDK 19 and later) defines it:
  `1.0`, `0.1`, `1.0E10`, `-0.0`, `NaN`, `Infinity`, `-Infinity`.
- `bool`: `true` or `false`.
- `string`: the string itself.
- *(M4)* a struct or sum type that declares `fn toString(self) -> string` (5.4): the string its `toString` returns,
  called by `print`, `string(...)` and interpolation alike.
- *(M4)* `vec2`, `vec3`, `vec4` and `quat`: the type's name and its components in order, each in the form of an `f32`:
  `vec3(1.0, 0.1, 1.0E10)`, `quat(0.0, 0.0, 0.0, 1.0)`.

- *(M5)* an array or a list: its elements in order, each in its own text form, between `[` and `]` and separated by
  `, `: `[1, 2, 3]`, `[vec2(1.0, 2.0)]`, `[]`. A map: its entries in insertion order, each `key: value`: `["sword": 10,
  "shield": 5]`, `[:]`. A `string` element, key or value is written as a string literal would be: in double quotes,
  with the escapes `\\`, `\"`, `\$`, `\n`, `\r`, `\t` and `\0`, and `\u{X}` in upper-case hexadecimal for every other code
  point below U+0020 and for U+007F (`["a\tb", "\u{1B}"]`); a `string?` that is `null` is written `null`. A collection
  has a text form when every element type (keys and values for maps) has one, so a `List<Option<i32>>` has none.

*(M4)* Other structs and sum types, `Option`, `Result` and `()` have no text form: `print(Some(1))` is a compile
error. A struct or sum type holding a collection has a text form only through its own `toString`.
*(M3)* Java references have no text form, nullable or not, and neither has a `string?`: they cannot be printed,
interpolated or converted with `string(...)`. A Java object's `toString()` is not visible unless its class redeclares
it, and its result could depend on identity hash codes. A host that wants a text form exposes a method that returns a
`String`.

### 6.11 Lambdas *(M6)*

```
lambda = "fn" , "(" , [ lambda-parameters ] , ")" , [ "->" , type ] , ( "=>" , expression | block ) ;
```

`fn(x: i32) -> i32 { return x * 2; }`, or with an expression body, `fn(x: i32) => x * 2`. Parameter types may be omitted
when the expected function type gives them: `particles.removeWhere(fn(p) => p.life <= 0.0)`, which M6 brings with
sorting and searching (9.9): each of these collection operations will be compiled as a loop over the element layout,
with the lambda inlined, so it neither boxes elements nor allocates a closure. A lambda captures the variables it uses
**by value** at the moment it is created; it cannot assign to them. A lambda that does not outlive the expression that
creates it (an argument to a built-in collection operation, or to a function that
only calls it) does not allocate: the compiler inlines it or passes its captures as arguments ([design 5.12](../design/05-12-function-values-events-coroutines.md)).

### 6.12 Java objects *(M3)*

`new Type(arguments)` constructs a declared Java class. `value.method(...)` and `value.field` use its visible
instance members, `Type.method(...)` and `Type.FIELD` its static ones, enum constants included. A value of a nullable
type `T?` has no members until it is checked, with `if let` (8.4) or *(M4)* `match` (8.1). See section 10.

```
let counter = new Counter(1);
counter.increment();
print(counter.get());           // 2
print(Counter.LIMIT);           // a static field
let north = Direction.NORTH;    // an enum constant
```
