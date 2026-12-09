## 8. Pattern matching *(M4; the `if let` subset M3)*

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
| `Direction.NORTH`                | a constant of a declared Java enum                                         |
| `Point { x, y: 0.0 }`            | a struct, destructuring fields; `..` ignores the remaining fields          |
| `Hit { damage, .. }`, `Heal(n)`, `Miss` | a variant of a sum type, destructuring its fields                   |
| `Some(pattern)`, `None`, `Ok(p)`, `Err(p)` | the built-in sum types                                           |
| `Monster monster`                | a declared Java class (type test and binding in one step)                  |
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

### 8.4 `if let` *(M3 subset; M4)*

```
if-let-condition = "let" , pattern , "=" , head-expression ;
```

`if let pattern = scrutinee { ... } else { ... }` evaluates the scrutinee once, and runs its block if the pattern
matches, its `else` (if any) otherwise. It is the condition of an `if` statement or an `if` used as a value, and of
any arm of an `else if` chain. A name the pattern binds is an immutable local, visible in that arm's block only (not
in its `else`, the next arm or after the `if`). As a value, an `if let` needs an `else`, and its branches follow the
rules of 6.6.

Milestone 3 implements four patterns, with the meaning M4 keeps:

| Pattern  | Scrutinee      | Matches                                       | Binds                           |
|----------|----------------|-----------------------------------------------|---------------------------------|
| `name`   | `T?`           | a value that is not `null`                    | `name`, of type `T`             |
| `_`      | `T?`           | a value that is not `null`                    | nothing                         |
| `Ok(p)`  | `Result<T, E>` | the Java call returned (10.7)                 | `p`, a name or `_`, of type `T` |
| `Err(p)` | `Result<T, E>` | the Java call threw a mapped exception (10.7) | `p`, a name or `_`, of type `E` |

```
if let hero = world.findHero(name) {        // findHero returns Hero?
    hero.wave();
} else {
    print("nobody");
}
let shown = if let title = settings.motto { title } else { "no motto" };
```

A name or `_` needs a nullable scrutinee: on a value that can never be `null` the `if let` would always match, which
is a compile error. `Ok` and `Err` need a `Result`, and a name or `_` does not apply to one. Every other pattern of
8.2 (literals, ranges, `null`, paths, structs, alternatives, type patterns, several sub-patterns) is a compile error
saying it is not supported until milestone 4, and so are `Some` and `None` and a sub-pattern of `Ok` or `Err` other
than a name or `_`. There is no narrowing after `x != null`: `if let` is the way to use a nullable value.
