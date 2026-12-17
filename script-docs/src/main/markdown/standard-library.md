# Standard library

The built-in library is small and the same on every machine: every function returns the same bits everywhere, so two
players, or a game and its replay, compute the same results. What a game needs beyond it, the game gives scripts as
functions and classes of its own ([Java classes](java-classes.md)).

## Numbers

```script
let hp = 130;
print(math.clamp(hp, 0, 100)); // expect: 100
print(math.max(3, 8)); // expect: 8
print(math.abs(-2.5)); // expect: 2.5
print(math.sqrt(2.0)); // expect: 1.4142135
print(math.lerp(0.0, 10.0, 0.25)); // expect: 2.5
print(i32(math.round(2.5))); // expect: 3
print(math.floor(-1.5)); // expect: -2.0
print(i32.max); // expect: 2147483647
print(f32.parse("0.75") == Some(0.75)); // expect: true
```

`math` has `abs`, `min`, `max`, `clamp` and `sign` for `i32`, `i64` and `f32`, the wrapping forms `wrappingAdd`,
`wrappingSub`, `wrappingMul` and `wrappingNeg` for `i32` and `i64`, and for `f32` `floor`, `ceil`, `trunc`, `round`,
`sqrt`, `pow`, `exp`, `log`, `lerp`, the trigonometric functions (`sin`, `cos`, `tan`, `asin`, `acos`, `atan`,
`atan2`), `hypot`, and the constants `pi` and `tau`. `math.abs(i32.min)` traps, as `-i32.min` does, and the wrapping
forms never trap ([basics](basics.md)). `math.round`, `floor` and `ceil` return an `f32`: `i32(...)` turns the
result into an integer. Angles are in radians. Arguments are all of one type, never mixed:

```script invalid
let level = 3;
let scale = math.max(level, 1.5); // expect error E0238: no form of 'math.max' accepts ('i32', 'f32')
```

For `i64`, `math.pow(base, exponent)` takes an `i32` exponent, and `math.mulDiv(a, b, c)` computes `a * b / c` from
the exact 128-bit product, so a price times a large quantity never overflows on the way; it truncates, `mulDivRound`
rounds to the nearest (halves up) and `mulDivCeil` rounds up. All of them trap when the result does not fit:

```script
let unitPrice = 1_999i64;
print(math.mulDiv(unitPrice, 3_000_000_000i64, 1_000i64)); // expect: 5997000000
print(math.mulDivRound(5i64, 1i64, 2i64)); // expect: 3
print(math.mulDivCeil(7i64, 1i64, 2i64)); // expect: 4
print(math.pow(10i64, 12)); // expect: 1000000000000
```

`i32.min`, `i32.max`, `i64.min`, `i64.max`, `f32.infinity`, `f32.nan`, `f32.epsilon` and the other limits are
constants, and `x.isNaN()` and `x.isFinite()` test an `f32`. `i32.parse(text)`, `i64.parse(text)` and `f32.parse(text)`
read a number from text, and return `None` when it is not one.

## Vectors and rotations

`vec2`, `vec3` and `vec4` are built-in structs of `f32` fields, with the arithmetic a game needs; `quat` is a rotation:

```script
var position = vec2(1.0, 1.0);
let velocity = vec2(0.5, -1.0);
position += velocity * 2.0;
print(position); // expect: vec2(2.0, -1.0)
print(position.length()); // expect: 2.236068
print(vec2(3.0, 4.0).distance(vec2(0.0, 0.0))); // expect: 5.0

let toTarget = vec3(10.0, 0.0, 0.0) - vec3(4.0, 0.0, 0.0);
print(toTarget.normalized()); // expect: vec3(1.0, 0.0, 0.0)

let quarterTurn = quat.fromAxisAngle(vec3(0.0, 1.0, 0.0), math.pi / 2.0);
let facing = quarterTurn.rotate(vec3(0.0, 0.0, 1.0));
print(facing.x > 0.99); // expect: true
```

Vectors add, subtract, multiply and divide component by component, and by an `f32`. Their methods are `dot`, `cross`
(for `vec3`), `length`, `lengthSquared`, `normalized`, `distance` and `lerp`; a `quat` also has `conjugate`, `rotate`
and `slerp`, and `q * r` composes two rotations. Vectors are values like any struct: `position.x += 1.0;` changes a
field of a `var`, and `==` compares the components. There are no matrices: composing transforms is the game engine's
work.

## Randomness

```script
let roll = random.range(1, 20);
print(roll >= 1 && roll <= 20); // expect: true
let chance = random.nextF32();
print(chance >= 0.0 && chance < 1.0); // expect: true
let pick = ["sword", "shield", "bow"];
print(pick[random.nextI32(pick.length)].length > 0); // expect: true
let ticket = random.range(1i64, 10_000_000_000i64);
print(ticket >= 1i64 && ticket <= 10_000_000_000i64); // expect: true
print(random.nextI64(5_000_000_000i64) < 5_000_000_000i64); // expect: true
```

`random.range(min, max)` includes both bounds, for `i32`, `i64` and `f32`; `random.nextI32(bound)` and
`random.nextI64(bound)` give `0` up to `bound` excluded, and `random.nextF32()` a number from `0.0` up to `1.0`
excluded. The generator is deterministic: each VM has one, seeded by the game and [saved](saving.md) with it, so a
restored game draws the numbers the saved one would have, and the game and its scripts share the sequence. A script
cannot seed it.

### A game's own generator

A game whose engine code already has generators, one per system or per entity, can leave the built-in one out and pass
its own to scripts, here as a declared class:

```java
static Engine diceEngine() {
    return Engine.builder().builtInRandom(false).declareClass(Dice.class).build();
}

static void giveDice(Vm vm, long seed) {
    vm.defineReadOnlyVariable("dice", ScriptType.of(Dice.class), new Dice(new SplittableRandom(seed)));
}
```

```script fixture=OwnDice
let roll = dice.roll(20);
print(roll >= 1 && roll <= 20); // expect: true
```

On such an engine `random` is an error, so no script draws from a sequence the game does not control:

```script invalid fixture=OwnDice
let roll = random.range(1, 20); // expect error E0314: 'random' is not available: this engine has no built-in random generator; the host must pass a generator to scripts
```

`vm.random()` throws, and a save holds no generator: the game saves its generators' state itself, beside the VM's
save ([saving](saving.md#the-games-own-generators)).

## Text

`print` writes a value's text form to wherever the game sends it: a console, a log, a test. Numbers, `bool`s, strings,
vectors and collections have a text form, and so do structs and sum types that define `toString`
([structs](structs-and-sum-types.md#methods-and-operators)); `string(x)` and `${x}` give the same text. Strings have
`length`, `substring`, `contains`, `startsWith`, `endsWith`, `indexOf` and `trim`, shown in [basics](basics.md#strings).

An `f32` prints in its shortest exact form, the one Java's `Float.toString` gives: `0.1`, `2.0`, `1.0E10`.

## Where the rest is

- The members of lists, arrays and maps, `removeWhere` and the sorts included: [collections](collections.md).
- Events, `events.name.raise(...)` and `subscribe`: [events](events.md).
- Everything else a script calls is the game's: its global functions and variables, and the members of the [Java
  classes](java-classes.md) it declares, which its own documentation lists.

The reference lists every function with its exact definition and precision:
[standard library](../../../../docs/language/14-standard-library.md).
