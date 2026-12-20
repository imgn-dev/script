# Java classes

## Declaring classes

Scripts use the game's own Java classes once the engine declares them. These are the declarations this page uses:

```java
static Engine declare() {
    return Engine.builder()
            .declareClass(Entity.class)
            .declareClass(Monster.class)
            .declareClass(Dragon.class)
            .declareClass(Element.class)
            .declareClass(Spellbook.class, book -> book.mapException("element", UnknownSpellException.class))
            .declareClass(World.class)
            .declareStruct(Stats.class)
            .mapRecord(Position.class, "vec3")
            .declareStruct(Torch.class)
            .declareHostArray("torches", ScriptType.of(Torch.class))
            .build();
}
```

A declared class is a type of the scripts, named by its simple name: they construct it with `new`, call its methods,
read and assign its public fields, and use its static members and enum constants. The VM of this page also has a
read-only global `world`, a `World` the game defined with
`vm.defineReadOnlyVariable("world", ScriptType.of(World.class), world)`:

```script fixture=Bestiary
let wolf = world.spawn(new Monster("wolf", 20));
let zmiy = new Dragon("Zmiy");
world.spawn(zmiy);
wolf.hit(zmiy.breath() / 4);
print("${wolf.name()} has ${wolf.health()} health"); // expect: wolf has 10 health
print("${world.monsterCount()} monsters"); // expect: 2 monsters
```

The calls compile to the JVM instructions Java code would use: no reflection and no boxing. An object is shared, not
copied, so the game sees the wolf's health change. A result has the type of its Java signature: `world.spawn(zmiy)`
returns a `Monster`, even for a dragon. The class must be public, in a package its module exports (every package of the
class path is), and the builder checks it, unless the game opens it with a lookup ([classes that are not
public](#classes-that-are-not-public)). [`ClassDeclaration`](api:be.imgn.script.ClassDeclaration), the configuration of
`declareClass`, renames a class for scripts (`name("Bag")`), narrows it to some members (`expose`) or hides some
(`hide`), and states nullness.

## Types across the boundary

`int`, `long`, `float`, `boolean` and `String` are `i32`, `i64`, `f32`, `bool` and `string`; a declared class is itself,
and a value of it is also a value of each declared superclass and interface. Java `double`, `short`, `byte` and `char`
are no script types: a script converts them where it gets them, with `f32.fromDouble(...)` and its siblings, and an
`i32` goes into a `double` parameter as it is. An `i32` does not go into a `long` parameter: convert it with `i64(x)`.

```script fixture=Bestiary
let spells = Spellbook.size();
print("${spells} spells at ${f32.fromDouble(Spellbook.castCost())} mana each"); // expect: 3 spells at 0.25 mana each
```

```script invalid fixture=Bestiary
let cost = Spellbook.castCost(); // expect error E0245: a Java 'double' is not a script type; convert it with 'f32.fromDouble'
```

**Nullness.** A reference that Java may return as `null` is a `T?` to scripts, which have no members until a test
gives a `T`. JSpecify annotations decide it: this page's package is `@NullMarked`, so its types are non-null except
where they say `@Nullable`, as `leader` does:

```java
public @Nullable Monster leader() {
    return leader;
}
```

```script fixture=Bestiary
let wolf = new Monster("wolf", 20);
wolf.follow(new Monster("alpha", 40));
if let leader = wolf.leader() {
    print("${wolf.name()} follows ${leader.name()}"); // expect: wolf follows alpha
}
```

```script invalid fixture=Bestiary
let wolf = new Monster("wolf", 20);
print(wolf.leader().name()); // expect error E0243: 'Monster?' may be null; check it with 'if let' before using its members
wolf.follow(null); // expect error E0210: expected a value of type 'Monster', found 'null'
```

Without annotations, every Java reference type is nullable, the safe reading of an unannotated API; `nullMarked()` on
the declaration makes a class's own members non-null. A non-null result is checked when it comes back: a `null` there
traps with `java returned null` at the call, so it never travels into script code.

**Records.** `declareStruct(Stats.class)` makes a record a struct of every module, built and read as scripts build
theirs; `mapRecord(Position.class, "vec3")` makes the game's own vector record a `vec3`. A record crosses by copy: from
Java, its components are read; to Java, a new record is built, the one allocation of the boundary.

```script fixture=Bestiary
let stats = world.heroStats();
world.setHeroStats(Stats { hp: stats.hp + 5, mana: stats.mana });
print(world.heroStats().hp); // expect: 35
world.moveHero(vec3(1.0, 2.0, 3.0));
print(world.heroPosition().y); // expect: 2.0
```

**Collections.** A script's `List`, `Array` and `Map` stay in the VM: a Java collection is not one, and a Java method
of a declared class that returns a `List<Monster>` returns an opaque value, which scripts can hold and pass back to
Java but not use. A game gives scripts its data through methods (`world.monster(i)`), or through a host array. The
other way, the game receives copies of the scripts' collections: as values it reads, results of exported functions and
arguments of its host functions ([reading content](content.md)).

```script invalid fixture=Bestiary
print(world.monsters().size()); // expect error E0230: '<opaque java.util.List>' has no member 'size'
```

## Exceptions

A Java exception thrown into a script traps with `java exception`, its cause the exception and its message naming it
(`java exception: java.lang.IllegalStateException: no mana`), unless the engine names its type for its message alone
([errors](errors.md#traps)). A failure the script should handle is mapped to a result instead: with `mapException("element", UnknownSpellException.class)`, a call of
`Spellbook.element` returns a `Result`, whose error is the exception's message:

```script fixture=Bestiary
for spell in ["frost", "teleport"] {
    match Spellbook.element(spell) {
        Ok(Element.ICE) => print("${spell}: ice"),
        Ok(_) => print("${spell}: another element"),
        Err(problem) => print(problem),
    }
}
// expect: frost: ice
// expect: no spell named teleport
```

## Type patterns

A `match` tests a Java object's class as `instanceof` does, with a type pattern, which binds the object as that
class:

```script fixture=Bestiary
fn describe(entity: Entity) -> string {
    return match entity {
        Dragon dragon => "${dragon.name()} breathes for ${dragon.breath()}",
        Monster monster => "${monster.name()} has ${monster.health()} health",
        _ => entity.name(),
    };
}

print(describe(new Dragon("Zmiy"))); // expect: Zmiy breathes for 40
print(describe(new Monster("wolf", 20))); // expect: wolf has 20 health
```

`Entity` is an interface the game may implement with other classes, so the `match` needs its last arm. A type pattern
never matches `null`; on a `Monster?`, `null` is an arm of its own.

## Host arrays

A host array is an `Array` whose elements live in the game's own primitive arrays, one per component of the element:
scripts and the game work on the same data, in place, with no object per element. An element is an `i32`, `i64`, `f32`,
`bool` or a record of those, whose columns are `int[]`, `long[]`, `float[]` and `boolean[]` arrays. The engine declares
it; each VM binds the game's arrays to it:

```java
var torches = vm.hostArray("torches");
// torches.columns(): fuel, a float[], then lit, a boolean[]
torches.bind(3, fuel, lit);
```

```script fixture=Torches
export fn burn(dt: f32) {
    for var torch in torches {
        torch.fuel = math.max(torch.fuel - dt, 0.0);
        if torch.fuel == 0.0 {
            torch.lit = false;
        }
    }
}

export fn report() {
    var burning = 0;
    for torch in torches {
        if torch.lit {
            burning += 1;
        }
    }
    print("${burning} of ${torches.length} torches burn"); // expect: 1 of 3 torches burn
}
```

The game's `lit` array now says `true, false, false`, and its fourth torch, beyond the bound length, was not touched.
A script cannot assign `torches` itself, and its contents are not saved with the VM unless the engine opts it in.

## Showing only what you expose

A declaration that names no member shows scripts every public member of the class, and a new public method of the game
becomes part of the modding API without anyone deciding it. A game that wants the opposite builds its engine to deny by
default: then every class shows only the members its declaration exposes.

```java
static Engine declare() {
    return Engine.builder()
            .exposedMembersOnly(true)
            .declareClass(Entity.class, entity -> entity.expose("name"))
            .declareClass(Monster.class, monster -> monster.expose("new", "name", "hit"))
            .declareEnum(Element.class)
            .build();
}
```

A name exposes every overload of it, and a field of that name; `"new"` exposes the constructors, and a reflected
`Method`, `Field` or `Constructor` one exact overload. A member a class inherits from a declared supertype needs both
declarations to expose it: `name` above is exposed by `Entity` and by `Monster`. An enum's constants are exposed by
name, like fields; `declareEnum` declares an enum with every constant exposed, and its other members only if its
configuration exposes them. Everything else is a member the class does not have, with the same error as a hidden one:

```script invalid fixture=GuardedBestiary
let wolf = new Monster("wolf", 20);
let weakness = Element.STORM;
wolf.hit(5);
let name = wolf.name();
let health = wolf.health(); // expect error E0230: 'Monster' has no member 'health'
```

A class whose declaration exposes nothing is still a type: scripts can name it, hold its objects and pass them back to
the game. Records declared or mapped as structs are not classes: their fields are always visible.

## Classes that are not public

A class made for scripts need not be part of the game's public API. Give the builder a lookup of a class that can
access it, `MethodHandles.lookup()` called in that class, and the builder accepts the classes, enums, records and
interfaces that lookup can reach: package-private ones, nested private ones, those of a package the game's module does
not export.

```java
static Engine declare() {
    return Engine.builder()
            .lookup(MethodHandles.lookup())
            .declareClass(Lair.class)
            .declareStruct(Loot.class)
            .build();
}
```

Scripts use them as they use any other, and see the same members: the public ones, and a record's components.

```script fixture=Hideout
let lair = new Lair("cave");
let loot = lair.plunder();
print("${lair.name()} holds ${loot.gold} gold and a ${loot.item}"); // expect: cave holds 30 gold and a silver ring
```

`lookup` may be called several times, once per package, and the lookup must be the full one `MethodHandles.lookup()`
returns. A class must come after a lookup that reaches it; a record is checked when the engine is built. Host functions
and the interfaces of `vm.function`, `vm.event` and `vm.snippet` accept the opened types too. Scripts reach these types
through method handles the engine finds when it is built, in constant call sites the JIT compiles as direct calls;
public classes keep their plain JVM instructions. Without a lookup that reaches it, a class that is not public is
refused, and the message says so.

## What scripts cannot reach

Scripts reach Java only through what the engine declares: no class can be named by its Java name, and there is no
reflection, class loading or I/O unless a declared class offers it. Declaring `System` would give scripts
`System.exit`: what a declared class exposes is the game's choice, so declare the classes made for scripts, not the
game's internals. Within a declared class:

- members declared only by undeclared classes are not visible, `Object`'s `toString` and `hashCode` included;
- a member whose signature mentions reflection, class loading or method handles (`Class`, `ClassLoader`, the types of
  `java.lang.reflect` and `java.lang.invoke`) is never visible, and those classes cannot be declared;
- a method whose parameter is an erased type variable, such as `add(E)` of a `List<E>`, is hidden, since a script
  could put a value of the wrong type through it, unless the declaration allows it (`allowErasedParameters()`);
- `hide` hides a member through that class's type only: a declared superclass that exposes it still reaches it.

A record declared as a struct is a struct to scripts, not a class, built with braces:

```script invalid fixture=Bestiary
let stats = new Stats(30, 10); // expect error E0251: 'Stats' cannot be constructed: it is a struct; write 'Stats { ... }'
```

The reference has the full rules: [Java integration](../../../../docs/language/10-java-integration.md).
