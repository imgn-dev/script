# Structs and sum types

## Structs

A struct groups named fields into one value. A field may have a default, a constant the construction uses when the
field is left out:

```script
struct Item {
    name: string,
    weight: f32,
    value: i32 = 0,
}

let rope = Item { name: "rope", weight: 1.5 };
let name = "lantern";
let lantern = Item { name, weight: 0.8, value: 12 };

print("${rope.name}: ${rope.value} gold"); // expect: rope: 0 gold
print("${lantern.name}: ${lantern.value} gold"); // expect: lantern: 12 gold
```

A construction names every field without a default, in any order; `Item { name, ... }` is short for
`Item { name: name, ... }`. Structs are declared at the top level of a script, and may be used before their
declaration. A struct is built with braces, never with `new`, which is for [Java classes](java-classes.md).

## Values, not objects

A struct is a value, like an `i32`: assigning it, passing it or storing it copies it, and `==` compares its fields.
There is no reference to share and no `null` struct, so nothing changes a struct behind your back:

```script
struct Purse { gold: i32, gems: i32 }

var mine = Purse { gold: 10, gems: 1 };
var yours = mine;
yours.gold += 90;

print("${mine.gold} ${yours.gold}"); // expect: 10 100
print(mine == Purse { gold: 10, gems: 1 }); // expect: true
```

A field can be assigned when the struct is held in a `var`, at any depth (`hero.position.x += 1.0;`). The fields of a
`let`, of a parameter and of `self` cannot, since the change would only reach a copy:

```script invalid
struct Purse { gold: i32, gems: i32 }

fn reward(purse: Purse) {
    purse.gold += 50; // expect error E0216: cannot assign to 'purse.gold' because 'purse' is a parameter
}
```

A function that changes a struct returns the new value, and the caller stores it: `purse = withGold(purse, 50);`.
Copies cost nothing on the heap: the compiler keeps a struct's fields in JVM locals, and in plain arrays inside
[collections](collections.md), so game arithmetic over structs does not allocate.

A value that may be missing is an `Option<Item>`, never an `Item?`, since a struct is never `null`.

## Methods and operators

Methods are declared in the struct's body, after its fields, with `self` as their first parameter. A method named
`toString` gives the type a text form, which `print` and interpolation use:

```script
struct Coins {
    copper: i32,

    fn silver(self) -> i32 {
        return self.copper / 100;
    }

    fn toString(self) -> string {
        return "${self.silver()}s ${self.copper % 100}c";
    }

    operator +(self, other: Coins) -> Coins {
        return Coins { copper: self.copper + other.copper };
    }

    operator <(self, other: Coins) -> bool {
        return self.copper < other.copper;
    }
}

var wallet = Coins { copper: 250 };
wallet += Coins { copper: 75 };
print(wallet); // expect: 3s 25c
print(wallet >= Coins { copper: 300 }); // expect: true
```

`self` is immutable: a method computes a value from it, it does not change it. A struct without `toString` has no
text form, and printing it is a compile error. Operators can be defined for `+ - * / %`, unary `-` and `<`; defining
`<` gives `>`, `<=` and `>=` too, and `op=` follows from `op`. `==` and `!=` are always field by field and cannot be
redefined.

## Sum types

An `enum` is a closed set of variants, each with fields of its own or none. It is the type for a value that is one of
several things: an attack's outcome, a dialogue's next step, an order given to a unit.

```script
enum Outcome {
    Hit { damage: i32, critical: bool },
    Heal(i32),
    Miss,

    fn describe(self) -> string {
        return match self {
            Hit { damage, critical: true } => "critical hit for ${damage}",
            Hit { damage, .. } => "hit for ${damage}",
            Heal(amount) => "healed ${amount}",
            Miss => "missed",
        };
    }
}

let blows = [Outcome.Hit { damage: 12, critical: true }, Outcome.Heal(5), Outcome.Miss];
for blow in blows {
    print(blow.describe()); // expect: critical hit for 12
    // expect: healed 5
    // expect: missed
}
```

A variant is written with its enum's name: `Outcome.Heal(5)`, `Outcome.Miss`. A sum type has no field access, since
the fields depend on the variant: `outcome.damage` is a compile error, and [`match`](pattern-matching.md) reads them.
Like structs, sum types are values, compared with `==`, and may have methods, operators and `toString`.

## Option and Result

Two sum types are built in. `Option<T>` is `Some(value)` or `None`; `Result<T, E>` is `Ok(value)` or `Err(error)`, for
an operation that can fail in an expected way. Their variants are written without a prefix, and take their type from
where they stand:

```script
struct Shop { stock: i32, price: i32 }

fn buy(shop: Shop, gold: i32) -> Result<Shop, string> {
    if shop.stock == 0 {
        return Err("sold out");
    }
    if gold < shop.price {
        return Err("not enough gold");
    }
    return Ok(Shop { stock: shop.stock - 1, price: shop.price });
}

var forge = Shop { stock: 1, price: 30 };
match buy(forge, 50) {
    Ok(after) => { forge = after; print("bought, ${forge.stock} left"); }
    Err(reason) => print(reason),
}
// expect: bought, 0 left
match buy(forge, 50) {
    Ok(after) => { forge = after; }
    Err(reason) => print(reason), // expect: sold out
}
```

An error is meant to be handled, so a call whose `Result` is thrown away is a compile error. `let _ = buy(forge, 50);`
drops it on purpose.

```script invalid
fn save(slot: i32) -> Result<(), string> {
    if slot < 0 {
        return Err("no such slot");
    }
    return Ok();
}

save(1); // expect error E0248: the result of 'save' is discarded; it can fail with 'string'
```

`Result<(), string>` is the result of an operation that returns nothing when it succeeds: `()` is the empty type,
written only as a type argument, and its value is written by leaving the argument out, `Ok()`.

## What there is not

No classes and no inheritance: a struct has no identity and no subtypes, and an interface-like set of cases is a sum
type. No generic types or functions of your own: `Option`, `Result` and the [collections](collections.md) are the only
generic types. A struct cannot contain itself (`next: Option<Node>` in `Node`), except through a collection
(`children: List<Node>`). A struct holds at most 127 scalar values, its nested structs counted.

The reference has the full rules: [structs](../../../../docs/language/05-declarations.md#54-structs-m4),
[sum types](../../../../docs/language/05-declarations.md#55-sum-types-m4),
[Option and Result](../../../../docs/language/05-declarations.md#56-option-and-result-m4) and
[operator definitions](../../../../docs/language/05-declarations.md#57-operator-definitions-m4).
