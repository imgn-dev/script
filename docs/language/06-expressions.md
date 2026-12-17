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

**`i32` and `i64`:** 32-bit and 64-bit two's complement, under one rule: when the exact result of `+`, `-`, `*`, unary
`-` or `/` does not fit in the type, the operation **traps** with `integer overflow`. That covers `i32.max + 1`,
`-i32.min`, `i32.min / -1`, and their `i64` counterparts; `i32.min % -1` and `i64.min % -1i64` are `0`, which fits.
The compound assignments (`+=`, `-=`, `*=`, `/=`, 7) follow the rule of their operator. `/` truncates toward zero;
`%` has the sign of the dividend. Division or remainder by zero **traps** with `integer division by zero`. The result,
and whether it traps, is the same on every machine. Overflow is not silent because a silent wrap keeps a
deterministic simulation reproducible but wrong: a counter that goes round to a large negative value replays
identically on every machine, and the bug it hides replays with it.

Where going round is what is wanted, as in a hash or a linear congruential generator, the wrapping forms of `math`
say so (14.3): `math.wrappingAdd(a, b)`, `wrappingSub`, `wrappingMul` and `wrappingNeg(a)`, each for `i32` and for
`i64`, give the low 32 or 64 bits of the exact result and never trap, so `math.wrappingAdd(i32.max, 1)` is `i32.min`
and `math.wrappingNeg(i32.min)` is `i32.min`. They cost what the operator costs. `i32.wrap(x)` keeps the low 32 bits
of an `i64` (6.8).

An `i64` never mixes with another number: `total + 1` with an `i64` `total` is a compile error (E0295) that names the
conversion to write, here `total + i64(1)` or `total + 1i64`.

**`f32`:** IEEE 754 binary32 with round-to-nearest-even, no fused multiply-add, and no extended precision, so every
operation is bit-identical on every machine. Division by zero gives an infinity or NaN and does not trap. `%` is the
truncating remainder (the sign of the dividend, like C `fmodf`).

The bitwise operators `& | ^ ~` and the shifts `<< >> >>>` take `i32` *(M1)*, and not `i64` (E0296). Shift counts are
masked to their low 5 bits, so `1 << 33` is `2`. `>>` is arithmetic, `>>>` logical. A shift never traps: `<<` discards
the bits shifted out of the top, so `1 << 31` is `i32.min` and `0x40000000 << 2` is `0`.

### 6.3 Comparison and equality *(M0, string ordering M1, collections M5)*

`== != < <= > >=` compare two operands of the same type and return `bool`.

- `i32`, `i64`: numeric order.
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
**identity rule**: map keys (M5, 9.1), `match` literal patterns (8.2) and *(M6)* sorting (9.3) treat all NaN values as
one value equal to itself, and distinguish `-0.0` from `0.0`; sorting puts `-0.0` before `0.0` and NaN after positive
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

*(M8)* **Longest string.** In a metered engine, a VM's limits can cap the length of the strings scripts make (15): a
concatenation, an interpolation, `substring`, a conversion or a text form whose result would be longer traps with
`string too large` before it builds the string, so nothing changes. Strings the host gives are not checked.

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
and maps (9.3), and `Array.filled` and `List.filled` (9.2). *(M6)* So are the exports of imported modules (11.3), the
functions modules publish into the global scope (11.1), and any expression of a function type (6.11): `f(x)`,
`handlers[i](x)`, `self.onDone()`, `make()(x)`. A struct is built with `Point { x: 1, y: 2 }`, a vector also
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
| `f32(i)`      | nearest `f32` to the `i32` or `i64` value (round half to even)                  |
| `i32(f)`      | truncates toward zero; NaN gives 0; out-of-range values saturate to `i32.min`/`i32.max` |
| `i64(i)`      | the `i32` value, exactly                                                        |
| `i32(l)`      | the `i64` value when it fits in `i32`; otherwise **traps** with `conversion out of range` |
| `i32.wrap(l)` | the low 32 bits of the `i64` value, as Java's `(int)`; never traps (*(M3)* the conversion of a Java `long`, 10.5) |
| `i64(f)`      | truncates the `f32` toward zero; NaN, an infinity or a value out of the range of `i64` **traps** with `conversion out of range` |
| `string(x)`   | the text form of `x`, for every value that has one (6.10)                       |

These are the Java conversions `(float)`, `(int)`, `(long)` and the canonical text forms, with the traps added for `i64`
(`i32.wrap` is `(int)` without them), so they are the same on every machine. Converting from `f32` saturates to `i32`
but traps for `i64`: a value too large for an `i64` is almost always a mistake, and saturating would hide it in a 64-bit
counter. A conversion whose operand is a constant is folded: when it would trap, it is a compile error (E0297).
`math.round`, `math.floor` and `math.ceil` return `f32`; rounding to `i32` combines them with `i32(...)`.

Converting a value to its own type is allowed and does nothing. Every other conversion (`i32(true)`, `f32("1.5")`) is a
compile error. *(M4)* A number is read from text with a parse function, which gives `None` when the text is not a
number of the required form:

| Expression     | Result        | Meaning                                                                          |
|----------------|---------------|----------------------------------------------------------------------------------|
| `i32.parse(s)` | `Option<i32>` | `s` is an optional `-` and ASCII digits, nothing else (no `+`, no spaces), within the range of `i32`; leading zeros are allowed |
| `i64.parse(s)` | `Option<i64>` | the same grammar as `i32.parse`, within the range of `i64` |
| `f32.parse(s)` | `Option<f32>` | `s` is an optional `-`, ASCII digits, optionally `.` and digits, optionally `e` or `E`, an optional sign and digits; or exactly `NaN`, `Infinity` or `-Infinity`. The value is the nearest `f32` (round half to even): too large a value gives an infinity, too small a value zero |

They accept only ASCII digits, so their results do not depend on the machine's Unicode version. `f32.parse` reads
every text form of 6.10, so `f32.parse(string(x))` gives `x` back, bit for bit apart from the payload of a NaN.

```
if let Some(count) = i32.parse(input) {
    total += count;
}
```

### 6.9 String interpolation *(M1)*

`"hp: ${hp}/${maxHp}"` evaluates each embedded expression, converts it with the rules of `string(...)`, and
concatenates. Only the values that have a text form (6.10) can be interpolated: `i32`, `i64`, `f32`, `bool` and
`string`, and *(M4)* the vector types and the structs and sum types that define `toString`, and *(M5)* the collections
whose element types have a text form. An expression without a value is a compile error, and so is an empty `${}`. A Java
object and a `string?` have no text form (6.10): test a `string?` with `if let` first (8.4). An embedded expression may
be any expression, strings and interpolations included, so `"${ if ok { "yes" } else { "no" } }"` is valid. The whole
literal lies on one line (3.3).

### 6.10 Text form of values *(M0; structs M4, collections M5)*

`print` and `string(...)` use one canonical text form:

- `i32`, `i64`: decimal, with a leading `-` for negative values. An `i64` has no suffix in its text form: `5000000000`.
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
error. A struct or sum type holding a collection has a text form only through its own `toString`. *(M6)* Function values
and subscriptions, *(M10)* and coroutine handles, have no text form, and neither has a collection holding one; debug
tools show them as inspection text instead.
*(M3)* Java references have no text form, nullable or not, and neither has a `string?`: they cannot be printed,
interpolated or converted with `string(...)`. A Java object's `toString()` is not visible unless its class redeclares
it, and its result could depend on identity hash codes. A host that wants a text form exposes a method that returns a
`String`.

### 6.11 Lambdas and function values *(M6, M7)*

```
lambda           = "fn" , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" ,
                   [ "->" , type ] , ( "=>" , expression | block ) ;
lambda-parameter = identifier , [ ":" , type ] ;
```

A **lambda** is an anonymous function, a value of a function type (4.1):

```
let double = fn(x: i32) => x * 2;                     // fn(i32) -> i32
let isBig: fn(i32) -> bool = fn(x) => x > 10;         // the parameter type from the expected type
let report = fn(name: string, hp: i32) {
    print("${name}: ${hp}");
};                                                     // fn(string, i32)
enemies.removeWhere(fn(e) => e.hp <= 0);
```

**Parameter types** are written, or taken from the **expected function type**: the type expected where the lambda
stands, in the positions of 5.6 and 9.2 (a variable with a written type, an argument of a script function, method or
operator, of a collection member (9.3), of `subscribe` (12) or of a Java parameter whose type is a functional interface
(10.11), a returned value, a field's value, an element of a collection literal with an expected type, an assigned
value), and the right operand of an operator the left operand's type defines with a function parameter. A written type
must equal the expected one. A lambda without written types and without an expected type is a compile error (`the
parameter types of this lambda cannot be inferred; write them, as in 'fn(x: i32) => ...'`), and so is one whose
parameter count differs from the expected type's (`this lambda takes 1 parameter, but 'fn(i32, i32) -> bool' takes
2`).

**Result.** With `-> R`, an expression body must be assignable to `R`, and a block body must return an `R` on every
path (5.3). Without it, the result is the expected function type's when there is one; otherwise an expression body's
type, or none when the expression has no value (`fn(e: Enemy) => log(e)`), and a block body has none.

**Body.** A block body is a function body: `return` returns from the lambda, and `break` and `continue` cannot leave
it. An expression body extends as far to the right as it can, like a `match` arm's: `fn(x: i32) => x == 1 || x == 2` is
one lambda, and `fn(x: i32) => fn(y: i32) => x + y` returns a lambda. To call a lambda where it is written,
parenthesise it: `(fn(x: i32) => x * 3)(3)`. A lambda is a primary expression, so it follows the head-expression rule
of 16 (a block body in the head of `if`, `while`, `for` or `match` needs parentheses or an argument list around it). A
statement that starts with `fn(` is an expression statement, and a lambda alone is unused (`expression result is
unused`); `fn name(` in a block is still a function declaration, which only the top level allows.

**Captures.** A lambda **captures** the locals its body names that are declared outside it: local variables,
parameters, `self`, loop variables, pattern bindings, `for var` variables, and the parameters and captures of the
lambdas around it. It captures **by value**: when the lambda expression is evaluated, the current value of each
captured local is copied into the function value. What is done to the local afterwards does not reach the function,
and the function cannot change the local:

```
fn example() {
    var count = 3;
    let show = fn() => print(count);    // warning: 'count' is captured by value here and changed afterwards; ...
    count = 4;
    show();                              // 3
}
```

- A captured name is immutable in the body: assigning it, calling a changing method on it or iterating it with `for
  var` is a compile error (`cannot assign to 'count' because it is captured by value`). A captured `for var` variable
  is a copy of its element at that moment.
- Module variables, the exported variables of imported modules, global variables and host arrays are not captured: a
  lambda reads and writes them as they are when it runs, as a function of the module does. Constants are folded.
- Loop variables are fresh in each iteration, so `for i in 0..3 { actions.add(fn() => print(i)); }` captures 0, 1 and
  2.
- **Warning W0008** marks a captured `var` local changed where the change can run after the lambda is created:
  lexically after it, or anywhere in a loop that encloses both and lies in the local's scope. A change is an
  assignment, a changing method, a write of a field or element of it, or a `for var` over it.
- A captured collection is a value like any other: the lambda holds it as it was, sharing its storage until one side
  changes it (9.5).

**Named functions as values.** The functions a module declares are values of their type: `let f = square;`,
`enemies.removeWhere(isDead)`, `handlers.add(onDeath)`. So are the exported functions of imported modules
(`combat.applyDamage`, or the name `from` imports) and the functions modules publish into the global scope (11.1).
Taken through a module's own name or an import, the value runs that module's function. Taken through a global path,
it runs whatever the path names when it is called, so after the host lets another module replace the function
(11.1), `spawnWave(3)` and a value `f` taken as `let f = spawnWave;` both run the replacement. Methods and operators
of structs and sum types, host functions, the built-in functions (`print`, `math.*`, `random.*`, the conversions,
`i32.parse`, `f32.parse`) and the methods of Java classes are not values (`'dice.roll' is a function and must be
called; to use it as a value, wrap it in a lambda`); a lambda that wraps one costs nothing when it captures nothing.

**Calls through function values.** Any expression of a function type can be called: `f(x)`, `handlers[i](x)`,
`self.onDone()` for a field of a function type, `make()(x)`. The callee is evaluated first, then the arguments left to
right, each assignable to its parameter's type (4.4), then the call is made. The call of a function value without a
result is a statement only. A call through a value can run any script code, so every rule about calls applies to it, as
to the call of a function by name (9.6).

**Frames and identity.** A trap inside a lambda shows a frame named after the function the lambda is written in,
followed by `.<lambda>`, at the lambda's line: `update.<lambda>`, `update.<lambda>.<lambda>`, `<module
initialiser>.<lambda>`, `Money.dollars.<lambda>`, `on entityHit.<lambda>`. Every function value has a stable
**identity**: a named function's module and name; a lambda's module, its enclosing function, its position among the
lambdas written in that function, and a fingerprint of its parameter types, captures and body
([design 5.12](../design/05-12-function-values-events-coroutines.md)).

*(M7)* **Function values across a save or a reload.** A function value saved with the VM, or held by module state
across a hot reload (2), is **bound** to the current code by its identity
([design 5.13.6](../design/05-13-serialization-and-hot-reload.md)):

- a named function binds to the function of the same module and name, if its type is the same;
- a lambda whose fingerprint is unchanged binds to that lambda, even if other lambdas were added or removed around it;
- a lambda whose body changed binds to the lambda of the same enclosing function with the same function type and the
  same captures (names and types), when exactly one such lambda is left: the value runs the edited lambda, and the
  host is told of the **substitution**; with several candidates, the host's migration decides, and by default the
  restore or reload fails;
- a value whose function is gone, or whose captures changed, fails the restore or reload unless the host's migration
  renames or rebinds its function, cancels the subscriptions it handles, or makes it unavailable.

For example, a module that keeps a lambda in a variable,

```
let scale = fn(x: i32) => x * 2;
export fn apply(x: i32) -> i32 {
    return scale(x);
}
```

reloaded with `x * 3` in the lambda, keeps `scale` (module variables are state, 2), and the value it holds now runs the
edited lambda: `apply(5)` returns 15. A value made **unavailable** (by the migration, by the failed installation of its
module, or by a reload, for a value only Java holds whose function changed or is gone, 10.11) stays a value, and calling
it traps with `function unavailable` (15).

**Snippets.** A lambda written in a snippet must be called where it is written, bound to a `let` that is only called,
or passed to a collection member (9.3); any other is a compile error (`a lambda written in a snippet must be called
or passed to a collection member where it is written`), since a snippet's code is not kept for the life of the values
it would make (11.2).

**What allocates.** A function value that never leaves the code that creates it is not allocated:

| Form                                                      | At run time                                  | Allocates |
|-----------------------------------------------------------|----------------------------------------------|-----------|
| a named function, a lambda that captures nothing          | one value per installed module, made once    | no        |
| a lambda passed directly to a collection member (9.3)     | inlined into the member's loop: no value     | no        |
| a lambda called where it is written, or bound to a `let`  | a method call, its captures as arguments     | no        |
| that is only called                                       |                                              |           |
| a capturing lambda passed directly to a script function   | a value lent to the call, reused afterwards  | no        |
| any other lambda that captures                            | a new value                                  | yes       |

A lambda passed to a script function stays unallocated while the callee only calls it or passes it on to further
calls; a callee that keeps it (stores it, returns it, captures it in a lambda that allocates, subscribes it or gives it
to Java) copies it at that point, so a callee that stores it in a loop (`for i in 0..n { list.add(f); }`) makes one
copy per store, where a lambda allocated by the caller would have cost one. A lambda passed to a host function or a
Java method is converted (10.11).

**Speed.** A call through a function value is a call the JVM does not inline into its caller: the milestone 6
benchmarks measure 4 to 5 ns per call, about a Java interface call with several targets, against a fraction of a
nanosecond for a Java lambda the JVM inlines. So a helper that calls a lambda for each of 1,000 list elements took 6.5
times as long as the same Java code ([benchmarks](../milestones/06-modules-functions-events/benchmarks.md)). A lambda
passed directly to a collection member is inlined into its loop and pays no such call; a function called by its name
is an ordinary call.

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
