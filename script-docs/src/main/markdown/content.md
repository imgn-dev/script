# Reading content declared in scripts

Scripts are a good place for a game's content: a table of monsters, spawn rates, loot. Modders write it in the
language they already use for behaviour, the compiler checks its types, and a reload changes it while the game runs.
The game's engine, though, is Java: it wants a `MonsterDef` record, an `int[]`, a list. This page shows how the game
reads what scripts declare, finds every value of a kind, and reports a bad value at its declaration.

## Declaring the content

The game declares the record its engine uses as a struct, so scripts build it as they build their own, and maps its
Java enum to the enum the script declares:

```java
static Engine engine() {
    return Engine.builder()
            .declareStruct(MonsterDef.class)
            .mapEnum(Element.class, "monsters.undead.Element")
            .build();
}
```

The modders' file `monsters/undead.script` then declares monsters as constants, and the rest as module variables:

```script fixture=Crypt
export enum Element { FIRE, ICE }

export const SKELETON: MonsterDef = MonsterDef { name: "skeleton", health: 30, damage: 4 };
export const GHOUL: MonsterDef = MonsterDef { name: "ghoul", health: 0, damage: 6 };
export let spawnRates: Array<i32> = [5, 2];
export let weakTo: List<Element> = [Element.FIRE];
const SECRET_BOSS: MonsterDef = MonsterDef { name: "lich", health: 300, damage: 40 }; // expect warning W0009: 'SECRET_BOSS' is neither exported nor used in this module
```

The game reads what a module **exports**, and nothing else: `SECRET_BOSS` is the module's own business. A module's
exports are its interface, to the game as to the other modules, so the modders may rename or remove what they keep
private without breaking the game. Since the module's own code does not use `SECRET_BOSS` either, the compiler warns
that it is dead (W0009); the module still loads.

`mapEnum` names the enum by its module and its own name. The two must agree: each variant names a constant of the Java
enum, each constant a variant, and no variant has fields; otherwise the script does not compile:

```script invalid fixture=Crypt
// module: monsters.undead
export enum Element { FIRE, ICE, POISON } // expect error E0298: enum 'Element' does not match the Java enum be.imgn.script.docs.examples.content.Element that the engine maps to it: Element has no constant POISON
```

## Reading values

[`vm.value`](api:be.imgn.script.Vm) reads an exported constant or variable of an installed module, as the class the
game asks for:

```java
int[] spawnRates = vm.value("monsters.undead", "spawnRates", int[].class);
var weakTo = vm.value("monsters.undead", "weakTo");
```

`spawnRates` is a new `int[]` of `5` and `2`; `weakTo`, read without a class, is in its default form, an unmodifiable
list holding `Element.FIRE`. Every value is a copy: a script that changes `spawnRates` later changes nothing the game
holds, and the game reads again to see the change, after a reload or a restore too. The forms:

| Script type | Java |
|---|---|
| `i32`, `i64`, `f32`, `bool`, `string` | `Integer`, `Long`, `Float`, `Boolean`, `String` |
| a struct the engine declares | its record, such as `MonsterDef` |
| `List<T>`, `Array<T>` | an unmodifiable `List`, or a Java array: `int[]`, `String[]`, `MonsterDef[]`, `int[][]`... |
| `Map<K, V>` | an unmodifiable `SequencedMap`, in the map's order |
| `Option<T>` | an `Optional`, `OptionalInt`, `OptionalLong`, or the value itself with `null` for `None` |
| an enum without fields | the Java enum mapped to it, or the variant's name as a `String` |

The same forms cross when the game calls an exported function with `vm.call` or `vm.function`, which may take and
return collections, `Option`s and enums, and when a script passes a collection to a host function that takes a Java
array or, in a host interface, a `List`. A sum type with fields, a `Result`, a function value and a struct a script
declares do not cross: the game gets an `IllegalArgumentException` that says why.

## Finding every monster

The game does not need to know the constants' names. [`vm.exports`](api:be.imgn.script.Vm) lists what a module
exports, each an [`Export`](api:be.imgn.script.Export) with its name, its kind, its type as a
[`TypeInfo`](api:be.imgn.script.TypeInfo) and the location of its declaration. A struct's type lists the records that
stand for it, so the game picks out every `MonsterDef`, checks it, and keeps the good ones:

```java
void read(Vm vm, Source source) {
    var module = source.moduleName();
    for (var export : vm.exports(module)) {
        if (export.kind() == Inspection.Kind.CONSTANT
                && export.type() instanceof TypeInfo.Struct struct
                && struct.records().contains(MonsterDef.class)) {
            var monster = Objects.requireNonNull(vm.value(module, export.name(), MonsterDef.class));
            if (monster.health() > 0) {
                monsters.put(monster.name(), monster);
            } else {
                problems.add(Diagnostic.error(
                        export.location(), "MONSTER01", "'" + monster.name() + "' needs some health", source));
            }
        }
    }
}
```

`CompiledModule.exports()` lists the same before the module is installed, for a game that checks a mod before it
loads it.

## Reporting a bad value

[`Diagnostic.error`](api:be.imgn.script.Diagnostic) makes the game's own error at a location in a script, under a
code the game chooses. Its `render()` shows it as the compiler shows its errors, so the modder sees the line at fault:

```text
error[MONSTER01]: 'ghoul' needs some health
 --> monsters/undead.script:4:14
  |
4 | export const GHOUL: MonsterDef = MonsterDef { name: "ghoul", health: 0, damage: 6 };
  |              ^^^^^
```

A host function that a script calls with a bad argument reports it the same way, from the script's side. It throws a
[`HostFunctionException`](api:be.imgn.script.HostFunctionException), whose message becomes the trap's whole message:

```java
void spawn(String name) {
    if (!monsters.containsKey(name)) {
        throw new HostFunctionException("no monster named '" + name + "'");
    }
    spawned.add(name);
}
```

```script trap fixture=Crypt
fn wave() {
    monsters.spawn("skeleton");
    monsters.spawn("skeletn"); // expect trap: no monster named 'skeletn'
}
wave();
```

`ScriptTrap.render()` gives the trap as a diagnostic at the script's line, then the script's stack; `location()` gives
the line alone, for an editor to jump to:

```text
crypt.script:3: no monster named 'skeletn'
    at wave (crypt.script:3)
    at <module initialiser> (crypt.script:5)
```

Any other exception a host function throws traps too, its message naming the exception, as
`java exception: java.lang.IllegalStateException: ...`: the form for a bug of the game rather than of the script.
