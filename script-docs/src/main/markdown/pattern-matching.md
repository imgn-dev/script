# Pattern matching

## match

`match` compares a value against patterns, in order, and runs the first arm whose pattern fits. It replaces `switch`,
`instanceof` chains and most nested `if`s:

```script
fn reaction(standing: i32) -> string {
    return match standing {
        i32.min..=-50 => "attacks on sight",
        -49..=-1 => "refuses to trade",
        0 => "ignores you",
        1..=49 | 50 => "trades",
        _ => "offers a discount",
    };
}

print(reaction(-80)); // expect: attacks on sight
print(reaction(0)); // expect: ignores you
print(reaction(50)); // expect: trades
print(reaction(90)); // expect: offers a discount
```

A pattern is a literal (`0`, `"north"`, `true`), a range (`1..=49`, `0.0..1.0`, `"a".."n"`), alternatives joined by
`|`, `_` for anything, or a name, which matches anything and binds the value. Arms are separated by commas; an arm whose
body is a block needs none. Used as a value, every arm gives the same type; used as a statement, its arms are
statements.

## Taking values apart

Patterns follow the shape of structs, sum types, `Option` and `Result`, at any depth, and bind the parts they name.
A struct pattern lists the fields it tests and ends with `..` for the others; a field written alone binds its value
to its own name:

```script
struct Spell { name: string, cost: i32 }

enum Action {
    Move { x: i32, y: i32 },
    Cast(Spell),
    Wait,
}

fn describe(action: Action, mana: i32) -> string {
    return match action {
        Move { x: 0, y: 0 } | Wait => "stays put",
        Move { x, y } => "moves to ${x},${y}",
        Cast(Spell { name, cost }) if cost > mana => "cannot afford ${name}",
        Cast(Spell { name, .. }) => "casts ${name}",
    };
}

print(describe(Action.Move { x: 3, y: 1 }, 10)); // expect: moves to 3,1
print(describe(Action.Wait, 10)); // expect: stays put
print(describe(Action.Cast(Spell { name: "Frost", cost: 12 }), 10)); // expect: cannot afford Frost
print(describe(Action.Cast(Spell { name: "Spark", cost: 2 }), 10)); // expect: casts Spark
```

The variants of the matched type are named without their enum, `Move { ... }` rather than `Action.Move { ... }`
(both work). An arm may add a **guard**, `if condition`, which uses the names its pattern binds; the arm is chosen only
when the guard is `true`. Bound names are new constants, holding copies.

A single name is always a new binding, never a comparison with a variable or a constant of the same name: compare
those in a guard, `n if n == limit`. The compiler warns when a binding hides a constant.

## Every case covered

A `match` must cover every value its scrutinee can have, whether it is used as a value or as a statement. Adding a
variant to an enum therefore turns every `match` that forgot it into a compile error, which names a missing case:

```script invalid
enum Weather { Clear, Rain, Storm { strength: i32 } }

fn visibility(weather: Weather) -> i32 {
    return match weather { // expect error E0269: this 'match' does not cover every value: missing case 'Weather.Storm { .. }'
        Clear => 100,
        Rain => 60,
    };
}
```

A guarded arm does not count towards coverage, since its guard may be false. An `i32` is covered by ranges that reach
from `i32.min` to `i32.max`, a `bool` by `true` and `false`; an `i64`, an `f32` or a `string` needs a `_` or a name in
the end. An arm that can never be chosen, because the arms before it take all its values, gets warning W0004,
`unreachable pattern`.

## if let

`if let` tests one pattern, for the cases where a `match` would have a single interesting arm:

```script
enum Loot { Gold(i32), Item(string), Nothing }

fn pickUp(loot: Loot) {
    if let Gold(amount) = loot {
        print("+${amount} gold");
    } else if let Item(name) = loot {
        print("found ${name}");
    } else {
        print("the chest is empty");
    }
}

pickUp(Loot.Gold(15)); // expect: +15 gold
pickUp(Loot.Item("Amber key")); // expect: found Amber key
pickUp(Loot.Nothing); // expect: the chest is empty
```

The names it binds exist in its block only. Its pattern must be able to fail: `if let p = point` would always match,
and is a compile error. There is no `while let`.

## Values from Java

A value that comes from Java may be `null`, and has a type written `T?`, such as `Monster?` or `string?`. A script uses
it only after a pattern has tested it: `null` matches the missing value, and a name at the top of a pattern matches
every other one, binding it without the `?`:

```script
fn greet(title: string?) -> string {
    return match title {
        null => "Welcome, stranger.",
        name => "Welcome, ${name}.",
    };
}

print(greet(null)); // expect: Welcome, stranger.
print(greet("Captain")); // expect: Welcome, Captain.
```

A type pattern, `Dragon dragon`, tests a Java object's class, as `instanceof` does. Type patterns and nullable values
are in the [Java integration](../../../../docs/language/10-java-integration.md) chapter of the reference, since they
need classes the host declares ([Java classes](java-classes.md)).

## What patterns cannot do

There are no list or map patterns: a collection is matched only by a name or `_`, and its contents are read with its
[members](collections.md). Named constants other than the numeric ones (`i32.max`, `f32.nan`...) are not patterns, and
neither are interpolated strings.

The reference has every pattern and the full rules of coverage:
[pattern matching](../../../../docs/language/08-pattern-matching.md).
