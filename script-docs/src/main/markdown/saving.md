# Saving

## A save is the scripts' state

`vm.save()` returns the scripts' whole state as bytes, between two calls into the VM: the values of every module's
variables and everything they reach, the coroutines where they wait, the event subscriptions, the random generator,
the clock. This camp's state is a list of structs, a list of strings, a Java object, a counter and a marching column:

```script fixture=Camp
struct Recruit { name: string, level: i32 }

var recruits: List<Recruit> = [];
var bag: List<string> = ["rope"];
var captain: Captain? = null;
var day = 1;

export fn recruit(name: string) {
    recruits.add(Recruit { name, level: 1 });
    if captain == null {
        captain = Captain.named(name);
    }
}

coroutine fn march() {
    print("Day ${day}: the column marches");
    wait 10.0;
    day += 1;
    print("Day ${day}: the column reaches the ford");
}

export fn setOut() {
    start march();
}

// The game recruits Oksana and Dmytro, sets out, and lets four seconds pass:
// expect: Day 1: the column marches
```

Code is not saved: the save names the modules and the types and identities of their functions, so that the state can
be matched to the code it is restored with. Nor are the game's own definitions: its constants, its functions, its
read-only variables and its variables of Java types. A writable host variable of a script type (`party.gold`) is
saved with its value. The same state always saves to the same bytes.

## Restoring

A save goes into a **new** VM. The game gives that VM what is not script state, as it did when it started the game,
compiles the modules against it, and restores:

```java
Vm loadGame(byte[] bytes, String campScript, Migration migration) {
    var vm = engine.newVm(console::accept);
    var modules = engine.compileAll(List.of(Source.of("camp.script", campScript)), vm.definitions());
    var resolved = vm.restore(SavedVm.parse(bytes), modules, migration);
    resolved.forEach(mismatch -> console.accept("migrated: " + mismatch.description()));
    return vm;
}
```

The restored VM goes on exactly where the saved one stopped: six seconds later, the column reaches the ford. The
modules' top-level statements do not run again, and `let` and `var` keep their saved values, not their initialisers'.
Anything that must happen at every load, such as telling the game's UI about the quest, belongs in an exported
function the game calls after `restore`. A [`Vm`](api:be.imgn.script.Vm) is restored once, before any module is
loaded into it; parsing and compiling may happen on another thread.

## Java objects in a save

The `Captain` the camp holds is a Java object: the save writes it through a **codec** the engine registers for its
class, under a name that, not the class's, goes into the file:

```java
static Engine engine() {
    return Engine.builder()
            .declareClass(Captain.class)
            .declareCodec("captain", Captain.class, new CaptainCodec())
            .build();
}
```

```java
@Override
public void write(Captain captain, DataOutput output) throws IOException {
    output.writeByte(VERSION);
    output.writeUTF(captain.name());
}

@Override
public Captain read(DataInput input) throws IOException {
    var version = input.readByte();
    if (version != VERSION) {
        throw new IOException("unknown captain version " + version);
    }
    return Captain.named(input.readUTF());
}
```

A codec writes primitives and strings, never other objects of the save: a game whose objects refer to each other
writes identifiers and looks them up when it reads, here in its roster, so the restored captain is the game's own
object. It starts with a version of its own bytes, so that it can change them and still read old saves. Each object is
written once, however many places hold it. A constant of a declared enum needs no codec: it is saved by name. An object
of a class without a codec makes `save` throw an `IllegalStateException` that names where it is held:
`cannot save: no codec for ...Captain at 'camp.captain'`.

## Restoring into newer scripts

A game ships new versions of its scripts; players keep their saves. The restore matches the saved state to the new
code, and every difference it cannot settle alone is a [`Mismatch`](api:be.imgn.script.Mismatch). This second version
of the camp renames `bag`, adds a struct field and a variable, and changes the march:

```script fixture=NewCamp
struct Recruit { name: string, level: i32, morale: i32 = 5 }

var recruits: List<Recruit> = [];
var backpack: List<string> = [];
var captain: Captain? = null;
var day = 1;
var weather = "rain";

export fn recruit(name: string) {
    recruits.add(Recruit { name, level: 1 });
}

coroutine fn march() {
    print("Day ${day}: the column marches in the ${weather}");
    wait 10.0;
    day += 1;
    print("Day ${day}: the column reaches the ford");
}

export fn setOut() {
    start march();
}

export fn report() {
    let leader = if let c = captain { c.name() } else { "nobody" };
    print("recruits: ${recruits.length}, leader: ${leader}, morale: ${recruits[0].morale}, items: ${backpack.length}");
}

// In a new game, the game recruits Iryna, sets out, and asks for a report:
// expect: Day 1: the column marches in the rain
// expect: recruits: 1, leader: nobody, morale: 5, items: 0
```

The new field takes its default, and the new variable runs its initialiser: neither is a mismatch. But `bag` is gone,
and the marching coroutine runs a function whose body changed: a frame saved in the middle of old code has no place in
new code. With the default [`Migration`](api:be.imgn.script.Migration), the restore refuses, changing nothing, and its
[`StateMismatchException`](api:be.imgn.script.StateMismatchException) lists both:

```text
the save does not match the current code (2 unresolved):
  - coroutine 'camp.march' was edited
  - module 'camp': variable 'bag' of type 'List<string>' is not in the current code
```

The game answers each kind of mismatch with a [`Resolution`](api:be.imgn.script.Resolution):

```java
static final Migration CAMP_V2 = mismatch -> switch (mismatch) {
    case Mismatch.VariableMissing missing when missing.variable().equals("bag") -> Resolution.rename("backpack");
    case Mismatch.CoroutineChanged _ -> Resolution.reset();
    default -> Resolution.fail();
};
```

The bag's contents go to `backpack`, whose initialiser then does not run, and the march **restarts** from the top of its
new body, with its saved arguments, at the next tick; `cancel()` would end it instead. A coroutine whose function did
not change goes on where it waits. The report of the restored camp reads `recruits: 2, leader: Oksana, morale: 5, items:
1`. An `i32` that became an `i64` widens without a mismatch, in a saved host array's column too. Other mismatches take
`drop`, `convert` (an `i32` that became an `f32`, or an `i64` that became an `i32`, which the converter receives as a
`Long`), `replace` or `rebind`; each record of `Mismatch` lists the answers it accepts, and anything else fails.
`restore` returns the mismatches resolved, for the game's log.

A module is known by its name, which comes from its file's path: a script moved to another folder is another module.
Restoring a save made before `camp.script` moved to `army/camp.script` meets a `ModuleMissing` for `camp`, which
`Resolution.rename("army.camp")` answers, the state going to the new module, or `drop()`, which leaves it behind.

## Saving some modules

A game may keep some modules' state out of its saves: a mod's that rebuilds itself at every load, or a tool's.
`vm.save(Set.of(...))` saves the state of the modules named, with the game's variables, the generator and the clock:

```java
byte[] saveCampOnly(Vm vm) {
    return vm.save(Set.of("camp"));
}
```

A module left out loads as a new module when the save is restored with it: its top-level statements run again, from
its initial state, and its handlers run after the saved modules'. What the saved modules hold of it is code, and is
saved: a function value of one of its functions calls that function in the restored VM. What is its state cannot be
saved without it: a saved variable that holds a subscription it made, or a coroutine it started, makes the save throw
an `IllegalStateException` naming that variable. The subscriptions and coroutines it keeps to itself are left out.

## Damaged and hostile saves

[`SavedVm.parse`](api:be.imgn.script.SavedVm) checks the whole file before anything uses it: its checksum, every
count, index and type. A save edited by hand, truncated or crafted by a hostile mod either parses or throws an
[`InvalidSaveException`](api:be.imgn.script.InvalidSaveException) naming the byte
(`invalid save at byte 251: the checksum does not match; the file is damaged`), in time and memory bounded by its
size; parsing loads no class the file names and runs no code. A restore that fails on a mismatch, or on modules that
do not match the VM's definitions, leaves the new VM as it was. One that fails later, when an initialiser of a new
variable traps, leaves it unusable: the game discards it and keeps the old one.

The file starts with a format version, which [`formatVersion()`](api:be.imgn.script.SavedVm) returns. The library
promises that every release reads the saves every earlier release wrote: an older save restores, with the
[mismatches](#restoring-into-newer-scripts) the game's changed scripts make, or fails with an exception that says why.
The saves of every format stay in its tests. A save this release cannot read, written by a later one, throws an
[`UnsupportedSaveVersionException`](api:be.imgn.script.UnsupportedSaveVersionException), an `InvalidSaveException`
that carries the save's version and the versions this release reads, so the game can ask the player to update rather
than call the file damaged:

```java
Optional<Vm> tryLoad(byte[] bytes, String campScript) {
    try {
        return Optional.of(loadGame(bytes, campScript, Migration.DEFAULT));
    } catch (UnsupportedSaveVersionException unsupported) {
        console.accept(
                unsupported.isNewer()
                        ? "This save was made by a newer version of the game: please update."
                        : "This save is too old for this version of the game.");
        return Optional.empty();
    }
}
```

## The game's own generators

A save holds the built-in random generator. On an engine built with `builtInRandom(false)`
([a game's own generator](standard-library.md#a-games-own-generator)), it holds none: the generators are the game's,
and the game saves their state itself, beside the VM's bytes, or through a [codec](#java-objects-in-a-save) of their
class when scripts keep one in their state. A save restores only into a VM whose engine agrees:
[`holdsGenerator()`](api:be.imgn.script.SavedVm) says whether a save holds generator state, and restoring a save
with one into an engine without the generator, or the reverse, is an `InvalidSaveException` that says which.

## The clock

A save holds the coroutines' clock and the tick each waiting coroutine resumes on. A clock that [counts
ticks](embedding.md#advancing-time) is saved as a number of ticks, so a restored game resumes every coroutine on the
same tick as the saved one would have. A save restores only into a VM whose engine has the same clock, in seconds or of
the same ticks per second, which [`ticksPerSecond()`](api:be.imgn.script.SavedVm) tells: a wait of 30 ticks would be
another time at another rate, so any other restore is an `InvalidSaveException`. A game that changes its tick rate
starts new games with it.

## Size and cost

A save takes about the bytes of its scalars: a list of 5,000 structs of ten numbers and flags costs 34 bytes an
element, and each distinct string is written once. The benchmarks' realistic state (ten modules, those 5,000 entities,
three maps of 1,000 entries, 200 function values, 100 subscriptions, 20 Java objects) saves to 199 KB
([milestone 7 benchmarks](../../../../docs/milestones/07-serialization-hot-reload/benchmarks.md)). Saving it takes
about 0.41 ms, and parsing and restoring it into a new VM about 2.1 ms, 0.75 ms of which installs its ten modules; 2,000
suspended coroutines save in 1.1 ms and restore in 3.1 ms
([milestone 10 benchmarks](../../../../docs/milestones/10-coroutines/benchmarks.md)). The save is built in memory, and
its length is known only by saving: `vm.size()`, which a metered engine caps with `maxVmSize` ([limits](limits.md)),
measures the scripts' live data, not the save, which is often smaller for the same data but adds the names of what it
refers to and the bytes the game's codecs write.

The reference has the full rules: [Java values in saves](../../../../docs/language/10-java-integration.md) and the
[design of saves](../../../../docs/design/05-13-serialization-and-hot-reload.md).
