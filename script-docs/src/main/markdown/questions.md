# Questions

## Why a language of its own, rather than Java for scripts?

Because a game asks things of its scripts that Java does not offer:

- **A sandbox by construction.** A mod reaches only what the game declares; Java code reaches every class on the
  class path.
- **Bounded resources.** A metered engine stops a runaway loop or a growing list in the middle of a call, and the game
  goes on ([limits](limits.md)).
- **State that is saved and reloaded whole.** Every variable of every module, every subscription and every coroutine
  in the middle of its `wait` is saved in one call, and a reload swaps the code under live state
  ([saving](saving.md), [reloading](reloading.md)).
- **Determinism.** Three numeric types, `i32`, `i64` and `f32`, with arithmetic and math functions defined to the bit, a
  specified random generator, and no visible hash order: the same inputs give the same game on every machine.
- **Speed.** Static types let scripts compile to bytecode on primitives, without boxing; structs are scalars, and
  lists of structs store each field in an array, so a frame's scripts make no garbage
  ([performance](performance.md)).

The language stays small enough for modders who are not Java developers: the [first chapters](basics.md) of this
guide are its whole tour.

## What does a game need to run it?

Java 25, on a desktop or server JVM that can define classes at run time: scripts become classes, which the engine
defines and the JVM unloads once a reload or the VM no longer needs them. The engine has no runtime dependency; its
JSpecify nullness annotations are needed only to compile against it. The [home page](index.md) gives the Maven
coordinates and the module declaration.

## Can a mod reach a Java class the game did not declare?

No. A script names only the Java classes declared on the engine, and of those, only the members the declaration
exposes ([Java classes](java-classes.md)). It has no reflection, no I/O, no threads and no clock but the game's:

```script invalid
let now = java.lang.System.currentTimeMillis(); // expect error E0201: unknown name 'java'
```

What a mod can do beyond its own data is what the game's host functions, events and declared classes do. A game
that declares a class with a method that writes files gives every script that power.

## Can a mod freeze or crash the game?

Not in a metered engine with limits: a loop that never ends, a recursion without end, a list or a string that grows
without bound, too many subscriptions or coroutines, all trap, and the game decides what the mod deserves
([limits](limits.md)). A trap is an exception for the game, never a crash, metered engine or not: the VM stays
usable. Without metering, scripts run at full speed, a runaway recursion ends when the thread's stack overflows (as a
trap), and a loop that never ends never ends: metering is for scripts the game does not trust.

## Is a game the same on every machine?

Yes, for what the scripts compute: the same scripts, run from the same state with the same inputs, give the same
results to the bit on every JVM, which replays and lockstep networking need. Inputs include the seed of the VM's
random generator, the seconds given to `vm.advance`, the events raised and what host functions return:

```java
/// Starts a VM whose random generator starts from `seed`.
static Vm start(Engine engine, List<Source> scripts, long seed) {
    var vm = engine.newVm(line -> {});
    vm.random().seed(seed);
    vm.loadAll(scripts);
    return vm;
}
```

Two VMs started with the same seed roll the same dice, and a save holds the generator's state, so a restored game
rolls what the saved one would have, with this module:

```script
export fn roll() -> i32 {
    return random.range(1, 6);
}
```

Java code the game declares is outside this promise: a host function that reads the clock, or iterates a `HashSet`,
brings its own nondeterminism.

Being the same everywhere is not enough to be right, so integer arithmetic that overflows traps instead of going round:
a counter that silently went negative would replay its bug identically on every machine. Where going round is meant,
as in a hash, `math.wrappingAdd` and its siblings say so ([basics](basics.md)).

## Can several threads use the scripts?

The engine is immutable and thread-safe: it compiles on any thread, and makes any number of VMs. A VM is confined to
one thread at a time, and does not check it ([embedding](embedding.md#threads)). VMs share nothing: a server runs one
per room, or per player, from modules it compiles once and installs in each:

```java
/// Starts `count` rooms.
static List<Vm> open(Engine engine, List<Source> scripts, int count) {
    var rooms = new ArrayList<Vm>();
    for (var room = 0; room < count; room++) {
        rooms.add(engine.newVm(line -> {}));
    }
    var compiled = engine.compileAll(scripts, rooms.getFirst().definitions());
    for (var vm : rooms) {
        compiled.forEach(vm::install);
    }
    return rooms;
}
```

Each VM defines its own classes from the compiled modules, so each holds its own state, seeded and saved apart.

## Can a game ship compiled scripts?

No: a game ships the sources, and compiles them when it loads. A [`CompiledModule`](api:be.imgn.script.CompiledModule)
lives in memory, for the engine that compiled it. Compiling is fast enough for loading screens, and runs off the
game's thread ([embedding](embedding.md#threads)); a save holds state, not code, so it is restored against the
sources the game ships.

## When a script fails, what does the game see?

A [`ScriptTrap`](api:be.imgn.script.ScriptTrap): its kind, the module at fault, and the script's own stack, each frame
with its source and line; in the Java stack trace, script frames show as classes `script.<module>` with the script's
line numbers, unless the engine makes [light traps](errors.md#traps), which have none. Compile errors are
[`Diagnostic`](api:be.imgn.script.Diagnostic)s with file, line, column and the source line
([tooling](tooling.md#diagnostics)); the [errors](errors.md) page shows what scripters see.

## Where are the rules?

The [language reference](../../../../docs/language/README.md) specifies the language chapter by chapter, and
[the design](../../../../docs/design/README.md) how the engine implements it. This guide shows; they decide.
