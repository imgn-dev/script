# Collections

## Lists, arrays and maps

Three collection types hold many values of one type: `List<T>`, which grows and shrinks; `Array<T>`, whose length is
fixed when it is made; and `Map<K, V>`, which maps keys to values and remembers the order they were added in. Literals
are written with brackets:

```script
var party = ["Oksana", "Dmytro"];
party.add("Iryna");

var prices = ["sword": 40, "shield": 25];
prices["potion"] = 5;
prices["sword"] -= 10;

let slots: Array<i32> = [0, 0, 0, 0];
let empty: List<string> = [];

print(party); // expect: ["Oksana", "Dmytro", "Iryna"]
print(prices); // expect: ["sword": 30, "shield": 25, "potion": 5]
print("${party.length} heroes, ${slots.length} slots, ${empty.length} letters"); // expect: 3 heroes, 4 slots, 0 letters
```

A list literal is a `List`, or an `Array` where one is expected; `[]` and `[:]` need a written type, since they say
nothing of their elements. Elements may be of any type, structs and other collections included
(`Map<string, List<Item>>`). Map keys are numbers, strings, `bool`s and structs or sum types made of those.

There is no set type: a `Map<string, bool>` or a list with `any` does the job.

## Reading and changing

`list[i]` and `map[key]` read an element; they trap when the index is out of range or the key is absent. `get`
returns an `Option` instead, for when absence is expected:

```script
var bag = ["arrows": 12, "torches": 2];

if let Some(count) = bag.get("rope") {
    print("rope: ${count}");
} else {
    print("no rope"); // expect: no rope
}
print(bag.contains("arrows")); // expect: true

var queue = ["Ihor", "Marta", "Nazar"];
let first = queue.removeAt(0);
print("${first}, then ${queue}"); // expect: Ihor, then ["Marta", "Nazar"]
if let Some(last) = queue.removeLast() {
    print(last); // expect: Nazar
}
```

Lists have `add`, `insert`, `removeAt`, `swapRemove` (which fills the hole with the last element, without shifting),
`removeLast` and `clear`; maps have `remove` and `clear`, and `map[key] = value` adds or replaces. An array has no
member that changes its length.

## Loops

`for` walks a list or an array in order, with or without the index, and a map in insertion order, with its key and
value:

```script
let loot = ["coin", "ring", "coin"];
for i, item in loot {
    print("${i}: ${item}"); // expect: 0: coin
    // expect: 1: ring
    // expect: 2: coin
}

let stock = ["bread": 3, "cheese": 0];
for name, count in stock {
    print("${name} x${count}"); // expect: bread x3
    // expect: cheese x0
}
```

The variable of a `for` loop is a copy of the element. To change elements where they are, write `for var`: its
variable is the element itself, so writing it writes the list:

```script
struct Enemy { name: string, hp: i32 }

var enemies = [Enemy { name: "wolf", hp: 8 }, Enemy { name: "bandit", hp: 3 }];
for var enemy in enemies {
    enemy.hp -= 4;
}
print("${enemies[0].hp} ${enemies[1].hp}"); // expect: 4 -1
```

While a `for var` loop runs, its collection cannot grow, shrink or be replaced: inside its body, that is a compile
error, and through a function the body calls, a trap. That rule is what makes a reference to an element impossible to
keep after it moved:

```script invalid
var wave = [3, 5];
for var hp in wave {
    wave.add(hp); // expect error E0285: cannot change the length of 'wave' while a 'for var' loop iterates it
}
```

## Searching, removing and sorting

A few members take a function, written as a lambda whose parameter types come from the elements (see
[functions and lambdas](functions-and-lambdas.md)):

```script
struct Unit { name: string, hp: i32, distance: f32 }

var units = [
    Unit { name: "Archer", hp: 6, distance: 12.0 },
    Unit { name: "Knight", hp: 0, distance: 3.5 },
    Unit { name: "Scout", hp: 4, distance: 20.0 },
];

let fallen = units.removeWhere(fn(u) => u.hp <= 0);
print(fallen); // expect: 1

units.sortBy(fn(u) => u.distance);
print(units[0].name); // expect: Archer

if let Some(weak) = units.find(fn(u) => u.hp < 5) {
    print("${weak.name} needs healing"); // expect: Scout needs healing
}
print(units.any(fn(u) => u.distance > 15.0)); // expect: true
if let Some(i) = units.indexWhere(fn(u) => u.name == "Scout") {
    print(i); // expect: 1
}
```

`sort()` and `sortDescending()` sort `i32`, `i64`, `f32` and `string` elements; `sortBy` and `sortByDescending` sort
anything by such a key. Sorts are stable, so a two-key order is two sorts, the second key first. There are no
comparators.

The members that take a function are `removeWhere`, the four sorts, `find`, `indexWhere` and `any`, and that is all:
there is no `map`, `filter`, `reduce` or stream pipeline. A loop that builds a new list does their work. A lambda
passed to one of these members is compiled into its loop, so it allocates nothing.

## Collections are values

A collection is a value, like a struct: assigning it, passing it or storing it gives an independent copy, and `==`
compares the elements:

```script
var defaults = ["sword", "bread"];
var kit = defaults;
kit.add("map");
print("${defaults.length} ${kit.length}"); // expect: 2 3
print(defaults == ["sword", "bread"]); // expect: true
```

The copy is lazy: both share their storage until one of them changes it, which copies it first. A collection held in
one place and changed there is never copied, and reading never copies. In practice, change a module variable or a
field where it lives (`inventory.add(item)`), rather than through a function that takes a list and returns a changed
one, which copies the list at each call.

A `for` loop without `var` iterates the collection as it was when the loop began. Changing the collection in its body
is allowed, but the loop does not see the change, so the compiler warns:

```script
var log = [1, 2];
for entry in log {
    log.add(entry * 10); // expect warning W0007: the loop iterates the value 'log' had when it began, and its body changes 'log': write 'for var' to change elements in place
}
print(log); // expect: [1, 2, 10, 20]
```

To remove elements while walking a list by index, walk it backwards, or use `removeWhere`.

The reference has every member, the cost of each operation and the exact rules of `for var` and copies:
[collections](../../../../docs/language/09-collections.md).
