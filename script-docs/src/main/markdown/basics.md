# Basics

## Values and types

Four types cover most of a script: `i32`, a 32-bit integer; `f32`, a 32-bit float; `bool`; and `string`. A literal
with a decimal point is an `f32`, one without is an `i32`, and a variable takes the type of its initialiser unless
one is written:

```script
let gold = 120;
let speed = 2.5;
let innkeeper: string = "Bohdana";
var doorOpen = false;

print(gold / 7); // expect: 17
print(speed * 2.0); // expect: 5.0
print(innkeeper); // expect: Bohdana
doorOpen = true;
print(doorOpen); // expect: true
```

Nothing converts on its own, not even an `i32` to an `f32`. Mixing them is a compile error, and the fix is a
conversion written as a call of the target type:

```script invalid
let gold = 120;
let price = 9.5;
let left = gold - price; // expect error E0202: operator '-' cannot be applied to 'i32' and 'f32'
```

```script
let gold = 120;
let price = 9.5;
print(f32(gold) - price); // expect: 110.5
print(i32(price)); // expect: 9
print("Price: " + string(price)); // expect: Price: 9.5
```

`i32(...)` truncates toward zero. Arithmetic is the same on every machine, bit for bit: `/` truncates, and an `f32`
division by zero gives an infinity. An integer result too large for its type, or an integer division by zero, is a
trap, a fault that ends the call ([errors](errors.md#traps)), rather than a number that silently went round and would
be wrong the same way on every machine:

```script trap
let arrows = 30;
var archers = 0;
print(arrows / 4); // expect: 7
print(arrows / archers); // expect trap: integer division by zero
```

Where going round is what you want, as in a hash, say so with `math.wrappingAdd`, `wrappingSub`, `wrappingMul` and
`wrappingNeg`, which never trap and cost what the operator costs:

```script
var hash = 17;
for code in [3, 1, 4] {
    hash = math.wrappingAdd(math.wrappingMul(hash, 31), code);
}
print(hash); // expect: 509365
print(math.wrappingAdd(i32.max, 1)); // expect: -2147483648
```

When 32 bits are too few, for money in cents, scores or tick counts, `i64` is a 64-bit integer, written with the
suffix `i64`. It never mixes with `i32` either, and its arithmetic traps on overflow too:

```script trap
let gold = 3_000_000_000i64;
let earned = 120;
print(gold * 2i64); // expect: 6000000000
print(gold + i64(earned)); // expect: 3000000120
print(i32(gold / 1000i64)); // expect: 3000000
var top = i64.max;
print(top + 1i64); // expect trap: integer overflow
```

`i32(...)` of an `i64` that does not fit is a trap too (`conversion out of range`), so no amount is ever cut short.

Float literals need a digit on each side of the point: `1.0`, never `1.` or `.5`. There is no truthiness: a
condition is a `bool`, so `if count { ... }` does not compile; write `if count > 0`.

## Variables and constants

`let` binds a value once, `var` declares a variable that can be assigned, and `const` names a value the compiler
computes, which costs nothing at run time and may be used in other constants:

```script invalid
const maxHealth = 100;
const title = "Guard (${maxHealth} hp)";

let name = "Orest";
name = "Taras"; // expect error E0216: cannot assign to 'name' because it is a 'let' variable
```

A variable always has a value: its initialiser is required, and the compiler makes sure no code reads it before it
runs. A block, `{ ... }`, starts a new scope; a name declared in it ends with it.

Variables declared at the top level of a script are module variables: they keep their values between calls, for the
life of the VM, and survive a reload of the script. [Modules](modules.md#module-state) has the rules.

## Functions

```script
fn damage(attack: i32, armor: i32) -> i32 {
    let dealt = attack - armor;
    if dealt < 1 {
        return 1;
    }
    return dealt;
}

fn announce(name: string) {
    print("${name} enters the arena");
}

announce("Mykola"); // expect: Mykola enters the arena
print(damage(12, 4)); // expect: 8
print(damage(3, 9)); // expect: 1
```

Parameters always have a written type, and the result follows `->`; a function without a result has none. Functions
are declared at the top level of a script only, in any order, and may call each other recursively. There is no
overloading: one name, one function.

A function with a result returns it with `return` on every path. A body that ends with an expression does not
return it, unlike Rust:

```script invalid
fn half(x: i32) -> i32 {
    x / 2 // expect error E0223: use 'return' to return a value from a function
}
```

Functions can also be values, passed to other functions or kept in variables: see
[functions and lambdas](functions-and-lambdas.md).

## Strings

`${...}` interpolates any expression into a string literal, and `+` joins two strings; it does not join a string and a
number, which interpolation does:

```script
let hero = "Lesia";
let hp = 7;
let maxHp = 10;
print("${hero}: ${hp}/${maxHp} hp, ${hp * 100 / maxHp}%"); // expect: Lesia: 7/10 hp, 70%
print("${hero} is " + (if hp < maxHp / 2 { "badly hurt" } else { "standing" })); // expect: Lesia is standing

let line = "  Thank you, traveller.  ".trim();
print(line.length); // expect: 21
print(line.substring(0, 9)); // expect: Thank you
print(line.startsWith("Thank")); // expect: true
```

Strings are immutable. `length` and the indices of `substring` count UTF-16 code units, as in Java. There is no
`toUpperCase` or `toLowerCase`: their results depend on the Java release, so they would differ between two players'
machines. Escapes include `\n`, `\t`, `\"`, `\\`, `\$` and `\u{1F600}`.

## Control flow

`if` needs no parentheses and always takes braces. It is also an expression, as the interpolation above shows, and so
is a block whose last line has no `;`:

```script
let roll = 17;
let verdict = if roll >= 20 { "critical" } else if roll >= 10 { "hit" } else { "miss" };
print(verdict); // expect: hit

var torches = 0;
while torches < 3 {
    torches += 1;
}
for floor in 1..=3 {
    if floor == 2 {
        continue;
    }
    print("floor ${floor}, ${torches} torches"); // expect: floor 1, 3 torches
    // expect: floor 3, 3 torches
}
```

`for i in a..b` counts from `a` up to `b` excluded, `a..=b` includes `b`; the loop variable is a new constant at
each turn. `break` and `continue` work as in Java, on the innermost loop. `for` also walks
[collections](collections.md#loops), and [`match`](pattern-matching.md) chooses between many cases.

## Absent values

A value that may be missing is an `Option`: `Some(value)` or `None`. Functions that can fail to find something return
one, as `i32.parse` does with text that is not a number, and `if let` takes the value out:

```script
fn bet(input: string) -> i32 {
    if let Some(amount) = i32.parse(input) {
        return amount;
    }
    return 0;
}

print(bet("25")); // expect: 25
print(bet("lots")); // expect: 0
```

There is no `null` in script values: an `i32` always holds an `i32`. `null` exists only for values that come from
[Java](java-classes.md), written `T?` (a `Monster?`, a `string?`), which a script tests with `if let` or `match` before
using them.

## What the compiler checks

Every module is checked in full when the game loads it, before any of it runs: the types of every expression, every
call's arguments, every return path, every name. All the errors are reported together, each with a code, a line and a
column, and a module with errors is not installed. [Errors](errors.md) explains how to read them.

The [reference](../../../../docs/language/README.md) has the full rules: [types](../../../../docs/language/04-types.md),
[declarations](../../../../docs/language/05-declarations.md), [expressions](../../../../docs/language/06-expressions.md)
and [statements](../../../../docs/language/07-statements.md).
