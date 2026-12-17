# Functions and lambdas

## Functions as values

A function is a value of a function type, written `fn(parameter types) -> result`. A named function can be stored,
passed and called through a variable, and so can a **lambda**, a function written where it is used:

```script
fn poisoned(hp: i32) -> i32 {
    return hp - 2;
}

fn applyTurns(hp: i32, turns: i32, effect: fn(i32) -> i32) -> i32 {
    var current = hp;
    for _ in 0..turns {
        current = effect(current);
    }
    return current;
}

let regenerating = fn(hp: i32) => hp + 3;

print(applyTurns(20, 3, poisoned)); // expect: 14
print(applyTurns(20, 3, regenerating)); // expect: 29
print(applyTurns(20, 2, fn(hp) => hp * 2)); // expect: 80
```

A lambda is `fn(parameters) => expression`, or `fn(parameters) { statements }` for a body of several statements, which
returns with `return`. Where a function type is expected, as for the last argument above, its parameter types may be
left out; elsewhere they are written: `let regenerating = fn(hp: i32) => hp + 3;`. A function without a result has a
type without `->`, as `fn(string)`, and `fn()` takes nothing.

Function types fit wherever a type does: a struct field, a list element, a map value. A table of abilities is a map
of names to functions:

```script
struct Fighter { name: string, hp: i32 }

let abilities: Map<string, fn(Fighter) -> Fighter> = [
    "heal": fn(f) => Fighter { name: f.name, hp: f.hp + 5 },
    "rage": fn(f) => Fighter { name: "${f.name} (raging)", hp: f.hp - 1 },
];

var hero = Fighter { name: "Vira", hp: 10 };
for _, ability in abilities {
    hero = ability(hero);
}
print("${hero.name}: ${hero.hp}"); // expect: Vira (raging): 14
```

Function values have no `==` and no text form. Methods of structs, the built-in functions (`print`, `math.sqrt`...)
and the functions the host defines are not values: wrap one in a lambda, `fn(x: f32) => math.sqrt(x)`, which costs
nothing when it captures nothing.

## Captures

A lambda may use the local variables around it. It **captures** them by value: it keeps a copy of each, made when the
lambda is created, so a later change of the variable does not reach the lambda, and the lambda cannot change the
variable. The compiler warns when the code looks like it expects otherwise:

```script
fn countdown() {
    var seconds = 3;
    let announce = fn() => print("${seconds} seconds left"); // expect warning W0008: 'seconds' is captured by value here and changed afterwards; the lambda keeps the value it had when it was created
    seconds = 1;
    announce(); // expect: 3 seconds left
}

countdown();
```

Assigning a captured local inside the lambda is a compile error:

```script invalid
fn counter() -> fn() -> i32 {
    var count = 0;
    return fn() {
        count += 1; // expect error E0216: cannot assign to 'count' because it is captured by value
        return count;
    };
}
```

State that must live on between calls belongs to a module variable, which lambdas read and write as it is when they
run, as functions do:

```script
var kills = 0;

let onKill = fn(name: string) {
    kills += 1;
    print("${name} defeated, ${kills} so far");
};
onKill("wolf"); // expect: wolf defeated, 1 so far
onKill("bear"); // expect: bear defeated, 2 so far
```

A loop variable is new at each turn, so lambdas made in a loop each keep their own value.

## Generics

Scripts cannot declare generic functions or types. The generic types are the built-in ones: `Option`, `Result`, and
the [collections](collections.md). A helper that must work over several element types is written once per type, or
takes a function that does the type-specific part.

## Cost

A named function, and a lambda that captures nothing, is one value made once. A lambda passed straight to a collection
member such as `removeWhere` is compiled into its loop, and one passed straight to a script function and only called
there is lent to the call: neither allocates. A capturing lambda kept anywhere else, in a variable or a list, is
allocated where it is created. A call through a function value costs a few nanoseconds more than a call by name.

The reference has the full rules:
[lambdas and function values](../../../../docs/language/06-expressions.md#611-lambdas-and-function-values-m6-m7)
and [function types](../../../../docs/language/04-types.md#41-overview).
