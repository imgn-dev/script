## 8. Pattern matching *(M4; the `if let` subset M3)*

A **pattern** describes the shape of a value: it tests the value and binds parts of it to names. Patterns are used by
`match` (8.1) and `if let` (8.4).

### 8.1 The match expression

```
match-expression = "match" , head-expression , "{" , [ arm , { arm-separator , arm } , [ "," ] ] , "}" ;
arm              = pattern , [ "if" , expression ] , "=>" , ( block | expression ) ;
arm-separator    = "," | (nothing, after an arm whose body is a block) ;
```

`match` evaluates its scrutinee once, then tries the arms in order: the first arm whose pattern matches and whose
**guard** (the expression after `if`), if any, is `true` runs. Guards run in arm order, only for arms whose pattern
matched, so they may have side effects; each runs at most once. The names a pattern binds are visible in its guard
and its body.

```
enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss }

fn describe(outcome: Outcome) -> string {
    return match outcome {
        Hit { damage, critical: true } => "critical hit for ${damage}",
        Hit { damage, .. } if damage > 50 => "massive hit",
        Hit { .. } => "hit",
        Heal(amount) => "healed ${amount}",
        Miss => "missed",
    };
}
```

- An arm body that starts with `{` is a block, and ends the arm: `x => { a } + 1` is not one expression. An arm whose
  body is a block needs no `,` after it; any other arm needs one, except the last, which may have one.
- A guard is an ordinary expression, ending at `=>`.
- The scrutinee is a head expression: a construction or a block in it needs parentheses (16). A `match` may itself
  stand anywhere an expression may: an operand, an argument, a condition (`if match x { ... } { ... }`).
- **As a value**, a `match` has the type of its arms, under the rules of an `if` used as a value (6.6): arms of
  different types are a compile error (`'match' arms have different types: 'string' and 'i32'`) unless one is
  assignable to the widest, an arm of type `never` is left out, and the type expected of the whole is expected of each
  arm (5.6).
- **As a statement**, a `match` needs no `;`, the values of its arms are discarded, and the arms may have any types;
  each arm body follows the statement rule (7): a call, a block, an `if` or a `match`.

```
match count {
    0 => print("none"),
    1 => { print("one"); }
    _ => print("many"),
}
```

A `match` must cover every value of its scrutinee, whether it is used as a value or not (8.3).

### 8.2 Patterns

```
pattern          = single-pattern , { "|" , single-pattern } ;
single-pattern   = "_" | identifier | "null" | literal-pattern | range-pattern
                 | path                                            (a variant, or a constant of a Java enum)
                 | path , "(" , [ pattern , { "," , pattern } , [ "," ] ] , ")"
                 | path , "{" , [ field-patterns ] , "}"
                 | identifier , ( identifier | "_" ) ;             (a type pattern)
field-patterns   = ".." | field-pattern , [ "," , [ field-patterns ] ] ;
field-pattern    = identifier , [ ":" , pattern ] ;
literal-pattern  = [ "-" ] , ( integer-literal | i64-literal | float-literal | numeric-constant ) | bool-literal
                 | string-literal ;
numeric-constant = ( "i32" | "i64" | "f32" ) , "." , identifier ;
range-pattern    = literal-pattern , ( ".." | "..=" ) , literal-pattern ;
```

A pattern is checked against the type of the value it matches, from the scrutinee down; a pattern that does not fit
its value's type is a type error (`expected a value of type 'i32', found 'string?'`).

| Pattern                                   | Matches a value of type              | Matches                                     |
|-------------------------------------------|--------------------------------------|---------------------------------------------|
| `_`                                       | any                                  | anything, binds nothing (but see `null` below) |
| `name`                                    | any                                  | as `_`, and binds the value to `name`       |
| `42`, `-1`, `i32.max`                     | `i32`                                | that value                                  |
| `5i64`, `-1i64`, `i64.max`               | `i64`                                | that value                                  |
| `1.5`, `-0.0`, `f32.nan`, `-f32.infinity` | `f32`                                | that value, by the identity rule (below)    |
| `true`, `false`                           | `bool`                               | that value                                  |
| `"north"`                                 | `string`, `string?`                  | a string of that content                    |
| `1..10`, `1..=10`, `0.0..1.0`, `"a"..="m"` | `i32`, `i64`, `f32`, `string`, `string?` | `a <= x < b`, or `a <= x <= b` for `..=`, with the comparisons of 6.3 |
| `null`                                    | `T?`                                 | `null`                                      |
| `Hero hero`, `Hero _`                     | a Java class, `T?` of one, an opaque type | a non-null instance of the declared class `Hero`, bound as a `Hero` |
| `string s`, `string _`                    | `string?`                            | a non-null string, bound as a `string`      |
| `Direction.NORTH`                         | a declared Java enum, or `T?` of one | that constant                               |
| `Point { x, y: 0.0, .. }`                 | the struct                           | a value whose listed fields match           |
| `Outcome.Hit { .. }`, `Hit { .. }`, `Heal(n)`, `Miss` | the sum type             | that variant, whose fields match            |
| `Some(p)`, `None`, `Ok(p)`, `Err(p)`, `Ok()` | `Option<T>`, `Result<T, E>`       | that variant, whose value matches           |
| `p \| q`                                  | any                                  | a value that `p` or `q` matches             |

Patterns nest: `Some(Hit { damage: 1..=10, .. })`.

- **Names and variants.** A single name that names a variant of the matched sum type is a variant pattern, never a
  binding: a unit variant (`Miss`, `None`) matches that variant, and a variant with fields written alone (`Hit`,
  `Some`) is a compile error that shows the form to write. `Some`, `None`, `Ok` and `Err` are never bindings: on a
  value that is not an `Option` or a `Result` they are a type error. Any other single name is a binding, even when a
  constant or a Java class has that name: a warning says so (`'limit' binds a new name here; it does not compare with
  the constant 'limit'`, `'Hero' binds a new name here; to test the type, write 'Hero _'`). Compare with a constant in
  a guard: `n if n == limit`.
- **Paths.** A dotted path names a variant of the matched sum type (`Outcome.Hit`) or a constant of the matched Java
  enum (`Direction.NORTH`); another type is a type error, an unknown member a compile error.
- **Fields.** A struct pattern or a pattern of a variant with named fields lists each field at most once, and either
  all of them or ends with `..`, which matches the others whatever their values (`the pattern of 'Point' does not
  mention 'x'; add it or '..'`). A field written alone, `x`, is short for `x: x`. A pattern of a variant with
  positional fields gives one pattern per field. A struct, the vector types included, has only the named form:
  `vec2(0.0, y)` as a pattern is a compile error (`'vec2' is a struct; write 'vec2 { ... }'`), although `vec2(0.0,
  1.0)` builds one. Patterns of the struct form and the variant forms accept a trailing comma.
- **Literals.** The literals of 3.3 (`-2147483648` included) and the numeric constants `i32.min`, `i32.max`, `i64.min`,
  `i64.max`, `f32.nan`, `f32.infinity`, `f32.max`, `f32.min`, `f32.minPositive` and `f32.epsilon` (14.2), negated or
  not, are patterns. A string literal pattern cannot contain `${...}`. Other named constants, of the script or of the
  host, are not patterns. A negated pattern whose value does not exist is a compile error: `-i32.min`, `-0x80000000` and `-i64.min`
  would overflow (E0297).
- **Ranges.** Both bounds have the same type, `i32`, `i64`, `f32` or `string` (otherwise `operator '..' cannot be
  applied to 'i32' and 'f32'`), and the range must contain a value: `5..5`, `5..=4`, `"b".."a"` and a range with a NaN
  bound are compile errors (`this range matches no value`).
- **Type patterns** name a declared Java class or interface, or `string` on a `string?`; the type is written without
  `?` and without type arguments. They never match `null`. A type pattern whose class can have no instance in common
  with the matched type is a compile error (`a value of type 'Entity' is never a 'Villain'`): both are classes and
  neither extends the other, or one is a final class that does not implement the other, an interface. A type pattern
  of the matched type itself or of one of its supertypes matches every non-null value. A record that the engine
  declares or maps as a struct is not a class to scripts (10.9), so no type pattern names it.
- **Alternatives** bind the same names with the same types in every alternative, since the guard and body use them
  whichever matched; a name is bound at most once in a pattern.
- **Bindings** are immutable locals, visible in the guard and the body. A binding of a struct or sum type, *(M5)* or of a
  collection, holds a copy.
  A binding may shadow an outer local or a parameter (a warning for a parameter, as for any local), but cannot be named
  like a type of the module. A value of type `()` cannot be bound: `Ok()` or `Ok(_)` matches it, and `Ok(x)` is a
  compile error there (`'Ok' holds no value here, so it cannot bind 'x'; write 'Ok(_)' or 'Ok()'`).
- *(M5)* **Collections** are matched only by `_` and a name: there are no list or map patterns. Any other pattern on a
  collection is a type error (`expected a value of type 'i32', found 'List<i32>'`), and `[` cannot start a pattern
  (`expected a pattern, found '['`). A struct or variant pattern binds a collection field by name (`Squad { members,
  .. }`).
- **Errors.** A pattern with an error is reported once, at its first erroneous part, and its arm is left out of the
  checks of 8.3, so one mistake gives one diagnostic.

**NaN and zeros.** Literal patterns follow the identity rule of 6.3: `f32.nan` matches every NaN, and `0.0` does not
match `-0.0`. Ranges use the IEEE comparisons: no range matches NaN, and `0.0..1.0` contains `-0.0`. A struct's `==`
compares its `f32` fields with IEEE comparisons, so the two differ:

```
struct Vector { x: f32, y: f32 }

fn describe(v: Vector) -> string {
    return match v {
        Vector { x: f32.nan, .. } => "x is not a number",
        Vector { y: 0.0, .. } => "on the x axis",
        _ => "elsewhere",
    };
}

let p = Vector { x: f32.nan, y: 1.0 };
print(describe(p));                                // x is not a number
print(p == p);                                     // false
print(describe(Vector { x: 2.0, y: -0.0 }));       // elsewhere
```

**`null` in patterns.** One rule: **the scrutinee is tested for `null`; what it contains is not.**

- At the **top** of a pattern (the whole pattern of an arm or of an `if let`, or one of its top-level alternatives),
  on a scrutinee of a nullable type `T?`, `_` and a name match only a value that is not `null`, and a name binds it as
  a `T`. A `match` over a `T?` therefore needs a `null` arm, and `null | _` covers every value.
- **Everywhere else** (inside `Some`, `Ok`, `Err`, a variant or a struct), `_` and a name match every value of their
  position, `null` included, and a name binds it with the position's own type, `T?`.
- To test for a non-null value inside a pattern, write a type pattern (`Some(Hero h)`, `Spawn { target: Monster m,
  .. }`, `Ok(string s)`); to test for `null`, write `null`.

```
fn describe(hero: Hero?) -> string {
    return match hero {
        found => found.name(),             // not null: 'found' is a Hero
        null => "nobody",
    };
}

fn describeHeld(value: Option<Hero?>) -> string {
    return match value {
        Some(Hero hero) => "hero ${hero.name()}",
        Some(null) => "a null hero",
        None => "no hero",
    };
}
```

So `Spawn { target: _, .. }` matches every `Spawn`, as `Spawn { .. }` does.

### 8.3 Exhaustiveness and reachability

A `match` must be **exhaustive**: for every value of the scrutinee's type, some arm without a guard matches. A guarded
arm does not count, since its guard may be `false`. A `match` that misses a value is a compile error naming one, as a
pattern: `this 'match' does not cover every value: missing case 'Outcome.Hit { critical: false, .. }'`. The missing
case is a variant with the fields that matter and `..` for the others, `None`, `null`, a constant of a Java enum, the
smallest `i32` no arm covers, a class written as a type pattern (`Entity _`), or `_` when any further value would do.
A `match` without arms covers nothing.

What covers every value of a type:

| Type                                   | Covered by                                                              |
|----------------------------------------|-------------------------------------------------------------------------|
| any                                    | `_` or a name (on a `T?`, only below the top of the pattern)            |
| `bool`                                 | `true` and `false`                                                      |
| a struct, a vector type, `()`          | one pattern of the struct whose fields cover their own types            |
| a sum type, `Option`, `Result`         | every variant, each with fields that cover their types                  |
| `T?`                                   | `null`, and patterns that cover the non-null values of `T`              |
| `i32`                                  | literals and ranges that together cover `i32.min..=i32.max`             |
| a declared Java enum                   | every constant, when all are visible (the host may hide some, 10.1) and written as names (a constant named with a keyword or a `$` cannot be) |
| a declared Java class or interface     | the type patterns of the classes below, or one of the type itself or a supertype |
| an opaque type, `i64`, `f32`, `string` | only `_` or a name: no list of literals or ranges covers them           |
| *(M5)* `Array`, `List`, `Map`          | only `_` or a name, the only patterns of a collection                   |

So `f32.infinity` and `-f32.infinity` are patterns, but a `match` on an `f32` still needs a wildcard or a name. The
same holds for `i64`: its literals and ranges are tested, but its `2^64` values are not checked for coverage, so
`i64.min..=i64.max` alone does not make a `match` exhaustive.

**Java classes.** On a declared class or interface `D`, the values are split into **cases**, one per class of this
set: `D` itself, every subtype of `D` that a type pattern of the column names, and, repeatedly, the permitted
subclasses of each sealed class or interface of the set when the engine declares all of them. The case of a class
holds its instances that are not instances of a more specific class of the set. A sealed interface or abstract class
whose permitted subclasses are all in the set has no case of its own; an open class or interface keeps one, for the
instances of subclasses the engine does not know, and so does a sealed class that is not abstract, for its own
instances. The `match` must cover every case:

```
fn size(shape: Shape) -> i32 {           // sealed interface Shape permits Circle, Square, Triangle
    return match shape {
        Circle circle => circle.size(),
        Square _ | Triangle _ => 0,
    };
}

fn kind(entity: Entity) -> i32 {         // Entity is an open class; Hero is a final subclass
    return match entity {
        Hero h => 1,
        Named n => 2,                    // an interface: some unknown entity may implement it
        Entity _ => 3,                   // without this arm: missing case 'Entity _'
    };
}
```

A type pattern of an interface that a case's class does not implement, but some unknown subclass might, may match
that case without covering it, so it never makes a `match` exhaustive. A record that a sealed type permits and that the
engine declares or maps as a struct counts as a subclass the engine does not declare: the sealed type keeps its own
case, and the missing case is written with the sealed type (`Marker _`). On an opaque type, only `_` or a name covers
every value.

**Reachability.** An arm, or one alternative of an arm, that can never be chosen because the unguarded arms before it,
or the alternatives before it in its arm, match every value it matches, is a warning (`unreachable pattern`). Integer
patterns are compared exactly. An `f32` or `string` pattern is found unreachable only after the same literal or range,
or after a pattern that matches everything: a literal inside an earlier range is not reported. A type pattern is found
unreachable only when every case it could match is covered by earlier arms. A warning can therefore be missed, but is
never given wrongly; and a `match` accepted as exhaustive covers every value.

**Budget.** Checking exhaustiveness can take time that grows exponentially with the patterns, and compilation runs
inside the game, so it is bounded. Alternatives nested inside a pattern (`Flags { a: true | false, .. }`) are expanded
only where the check needs them, so a struct of a hundred fields of `true | false` costs little. Each `match` and `if
let` may spend 1,600,000 units, one per pattern of each table of patterns the check builds and one per row it scans
to build it, so a `match` of about 850 `i32` literal arms is the largest that fits; past that it is a compile error
(`this pattern match is too complex to check; split it`), reported on its scrutinee, and the match is not compiled.
The matches of a module share 20,000,000 units: past them the error is reported once more (`the pattern matches of
this module are too complex to check in total; split them`), and the module's later matches are not checked.

### 8.4 `if let` *(M3 subset; M4)*

```
if-let-condition = "let" , pattern , "=" , head-expression ;
```

`if let pattern = scrutinee { ... } else { ... }` evaluates the scrutinee once, and runs its block if the pattern
matches, its `else` (if any) otherwise. It is the condition of an `if` statement or of an `if` used as a value, and of
any arm of an `else if` chain. A name the pattern binds is an immutable local, visible in that arm's block only (not in
its `else`, the next arm or after the `if`). As a value, an `if let` needs an `else`, and its branches follow the rules
of 6.6.

Every pattern of 8.2 may be used, under the rules of 8.2 (the `null` rule included) and the budget of 8.3:

```
if let hero = world.findHero(name) {        // findHero returns Hero?: 'hero' is a Hero
    hero.wave();
} else {
    print("nobody");
}
if let Point { x: 0, y } = p {
    print("on the y axis at ${y}");
}
let shown = if let Ok(n) = Numbers.parse(text) { n } else { 0 };
```

The pattern must be able to fail: `'if let' needs a pattern that can fail; this one matches every value of type
'Hero'`. A name or `_` alone can fail only on a nullable value; on any other value, a `Result` included,
it matches everything, and so does a struct pattern whose fields all match everything, such as
`Point { .. }`. On the literal `null`, whose one value every name matches, `if let nothing = null` is that error too.
Use the value directly, or a `let`, instead.

There is no narrowing after `x != null`: `if let` (or `match`) is the way to use a nullable value. There is no
`while let`.
