# Embedding

## The engine

An [`Engine`](api:be.imgn.script.Engine) is the configuration scripts compile against: the constants and functions
every VM starts with, the Java classes and records scripts may use, the events, and the settings. A game builds one
when it starts and keeps it:

```java
static Engine engine() {
    return Engine.builder()
            .defineConstant("rules.maxStack", ScriptType.I32, 99)
            .defineFunction("xp.forLevel", IntUnaryOperator.class, level -> level * level * 100)
            .build();
}
```

An engine is immutable and thread-safe; `Engine.create()` is one with nothing defined. Building it checks every
declaration and initialises the declared classes, so a mistake in the configuration throws there, not in the middle
of a script. The builder's other options each have their page:

| Option | For |
|---|---|
| `declareClass`, `declareEnum`, `declareStruct`, `mapRecord`, `declareHostArray` | [Java classes](java-classes.md) |
| `exposedMembersOnly` | [Java classes](java-classes.md#showing-only-what-you-expose) |
| `lookup` | [Java classes](java-classes.md#classes-that-are-not-public) |
| `declareEvent` | [host events](host-events.md) |
| `mapEnum` | [reading content](content.md) |
| `declareCodec`, `saveHostArray` | [saving](saving.md) |
| `metering`, `limits` | [limits](limits.md) |
| `timing` | [tooling](tooling.md) |
| `builtInRandom` | [the standard library](standard-library.md#a-games-own-generator) |
| `moduleState`, `globalDeclarations`, `restrictImports` | [modules](modules.md#what-an-engine-forbids) |
| `restrictDeclaration` | [modules](modules.md#definitions-for-some-modules) |
| `snippetCacheCapacity` | [snippets](snippets.md) |

A function the engine defines is shared by every VM of the engine, possibly on several threads at once, so it holds no
state of its own: a function that needs one VM's state is defined on that VM.

Constants, functions, variables, events, host arrays, structs and mapped enums, on the engine or on a VM, take an
optional description as their last argument
(`defineConstant("rules.maxStack", ScriptType.I32, 99, "The most items of one kind a slot holds.")`), and a class
declaration has `description` and `describe`. `engine.definitions()` and `vm.definitions()` list them, for a
[reference for modders](tooling.md#a-reference-for-modders).

## A VM and its globals

A [`Vm`](api:be.imgn.script.Vm) holds the scripts' state: their modules, their variables, their coroutines. It is
created from the engine with the destination of the scripts' `print`, then given the globals of this game:

```java
ShopHost() {
    engine = engine();
    vm = engine.newVm(console::add);
    gold = vm.defineVariable("party.gold", ScriptType.I32, 30);
    hour = vm.defineReadOnlyVariable("world.hour", ScriptType.I32, 8);
    vm.defineFunction(
            "dice.roll", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
}
```

Each `print` calls the [`PrintSink`](api:be.imgn.script.PrintSink) once with the printed text, on the VM's thread: a
list here, the game's console or log in a game. A variable comes back as a
[`GlobalVariable`](api:be.imgn.script.GlobalVariable), the host's handle to read and set it without a lookup
(`gold.getInt()`, `hour.setInt(9)`; `getLong` and `setLong` for an `i64` declared with `ScriptType.I64`, none of them
boxing). Scripts see every global by its path, with no import:

```script fixture=Globals
print("${party.gold} gold at ${world.hour}:00"); // expect: 30 gold at 8:00
print("level 3 needs ${xp.forLevel(3)} xp, stacks of ${rules.maxStack}"); // expect: level 3 needs 900 xp, stacks of 99
party.gold -= 5;
print(party.gold); // expect: 25
```

A read-only variable is the host's to change, every frame if it likes; scripts cannot assign it:

```script invalid fixture=Globals
world.hour = 20; // expect error E0240: cannot assign to 'world.hour' because it is read-only
```

`dice.roll` draws from the VM's own random generator, [`vm.random()`](api:be.imgn.script.VmRandom), the one scripts use
with `random`: one deterministic sequence for the game and its scripts, saved with the VM; a game with generators of
its own builds its engine without this one ([a game's own generator](standard-library.md#a-games-own-generator)). A
host function's parameters
and result are `int`, `long`, `float`, `boolean`, `String`, a declared class or a record declared as a struct, and a
parameter may also be an array of those (`int[]`, `String[]`) or, in a host interface, a `List`, which receives a copy
of the script's collection ([reading content](content.md)). An exception it throws becomes a `java exception` trap at
the script's call, whose message names the exception; a
[`HostFunctionException`](api:be.imgn.script.HostFunctionException) reports a problem of the script, with its message
alone, as do the exception types the engine names with `plainTrapMessages` ([errors](errors.md#traps)). The host may define a path again: with the same type, handles and compiled code keep
working; with another type, only if no installed module uses it.

## Loading modules

A [`Source`](api:be.imgn.script.Source) is a name and a text. The module is named after the source's name, its path
under the game's scripts folder, a `.` for each folder: `shop.script` is the module `shop`, `monsters/skeleton.script`
the module `monsters.skeleton`. Both `/` and `\` separate folders, so a path written on Windows names the same module.
A name that gives no module name, such as an absolute path or a folder `my-monsters` that is no script name, is an
`IllegalArgumentException`; `Source.of(name, text).withModuleName("monsters.skeleton")` names the module itself, for
a script kept elsewhere. These two modules make a shop, whose prices are in a module of their own:

```script
export fn priceOf(item: string) -> i32 {
    return match item {
        "rope" => 8,
        "lantern" => 25,
        _ => 0,
    };
}
```

```script fixture=Shop
import prices;

var sold = 0;

export fn buy(item: string) -> bool {
    let price = prices.priceOf(item);
    if price == 0 || party.gold < price {
        return false;
    }
    party.gold -= price;
    sold += 1;
    print("${item} sold for ${price} gold, ${party.gold} left");
    return true;
}

coroutine fn cart() {
    print("The cart leaves at ${world.hour}:00");
    wait 2.0;
    print("The cart is back with ${dice.roll(6)} lanterns");
}

export fn sendCart() {
    start cart();
}

// The game calls buy("rope"), buy("lantern"), sendCart(), then advances the clock by one second three times:
// expect: rope sold for 8 gold, 22 left
// expect: The cart leaves at 8:00
// expect: The cart is back with 6 lanterns
```

`loadAll` compiles a batch and installs it in the order of its imports, then of the module names, whatever the order
of the list, so the game's event handlers always run in the same order:

```java
void load() {
    vm.loadAll(List.of(
            Source.of("shop.script", script("shop.script")), Source.of("prices.script", script("prices.script"))));
}
```

A game that keeps its scripts in a folder loads them all at once: `Source.allIn` reads every `.script` file under the
folder, at any depth, as UTF-8, names each after its path, and leaves out other files and symbolic links:

```java
void loadFolder(Path scripts) throws IOException {
    vm.loadAll(Source.allIn(scripts));
}
```

`vm.load(source)` does the same for one module, whose imports must be installed already. Loading compiles, runs the
top-level statements, then installs. A compile error anywhere in the batch throws a
[`CompilationException`](api:be.imgn.script.CompilationException) with every diagnostic, and installs nothing. A trap
in a module's top-level statements throws a [`ScriptTrap`](api:be.imgn.script.ScriptTrap): the modules installed
before it stay, that module and the ones after it are not installed, and can be loaded again once fixed. A module
stays installed for the life of the VM; a new version replaces it through a [reload](reloading.md).

## Calling scripts

The host calls an exported function in two ways. `vm.call` takes boxed arguments and returns a boxed result, for
occasional calls:

```java
boolean buy(String item) {
    var sold = (Boolean) vm.call("shop", "buy", item);
    return Objects.requireNonNull(sold);
}
```

`vm.function` returns an implementation of a functional interface whose method calls the function, unboxed: the form
for calls made every frame. A game takes the handle once and keeps it
([performance](performance.md#calls-from-the-game)); it stays valid for the life of the VM, across reloads:

```java
void sendCart() {
    Runnable sendCart = vm.function("shop", "sendCart", Runnable.class);
    sendCart.run();
}
```

The interface's method takes the function's types exactly: `int` for `i32`, `long` for `i64`, `float` for `f32`,
`boolean` for `bool`, `String` for `string`, the class for a declared Java class, the record for a struct, never boxed.
The JDK's interfaces fit where their types do (`Runnable`, `IntUnaryOperator`, `LongUnaryOperator`, `BooleanSupplier`),
and so does an interface of the game's that extends a generic one with the right types, such as `interface Naming
extends Supplier<String>`, whose `get` returns a `String`. `f32` needs an interface of the game's own, which is public
or opened by a lookup the engine has ([classes that are not public](java-classes.md#classes-that-are-not-public)). A
collection, an `Option` or an enum without fields crosses too, as a copy: a Java array or a `List`, an `Optional`, a
Java enum or the variant's name ([reading content](content.md)). A function whose signature holds a sum type with
fields, a `Result`, a function type or a struct declared by a script is for scripts only, and so is a `coroutine fn`,
which scripts start: the host gets an `IllegalArgumentException` naming the type, as it does for a private function or
a wrong argument, and for an interface that does not fit, saying what differs. `CompiledModule.functionMismatch` makes
the same check before the module is installed, and `exactFunctionMismatch` a stricter one, for a result that must
reach the game whole ([checking a mod's functions](content.md#checking-a-mods-functions)). A trap in the call throws a
`ScriptTrap` with the script's stack, the function whose code trapped and the entry point, here the function called;
what the script wrote before it stays, and the VM stays usable. The [errors](errors.md#traps) page lists the traps.

A handle is prepared as it is made: the JDK's one-time work for its first calls is done then, which takes a fraction
of a millisecond, so a game takes its handles while it loads. Once its modules are loaded and its handles taken, it
calls `vm.prepare()`, which links every instruction of the loaded modules and prepares `vm.advance`, snippet handles a
reload made stale, and the game's conversions and saves, so that the first frames run what the later ones run ([performance](performance.md#preparing)). A call
through a handle of numbers, strings and records allocates nothing on the JVM's heap; a struct it returns is a new
record ([performance](performance.md#no-allocation-per-step)).

## Advancing time

Coroutines wait for the game's clock, which moves only when the host calls `vm.advance` with the time elapsed, once
per frame:

```java
void frame(float dt) {
    try {
        vm.advance(dt);
    } catch (ScriptTrap trap) {
        // The coroutine that trapped has ended; the others went on.
        traps.add(trap);
    }
}
```

Each call is one tick: the coroutines ready to go on resume, once each, in the order they were started. A coroutine
that traps ends; the tick goes on with the others, and throws the first trap at its end, the later ones attached as
suppressed exceptions. A game that never calls `advance` never resumes a coroutine. The
[coroutines](coroutines.md) page shows the script side.

A game whose simulation runs in fixed steps, a lockstep multiplayer game or one that replays its inputs, builds its
engine with a tick rate instead, and runs one tick per step:

```java
Engine engine = Engine.builder().ticksPerSecond(60).build();
```

```java
void frame() {
    try {
        vm.advanceTick();
    } catch (ScriptTrap trap) {
        traps.add(trap);
    }
}
```

Its clock is the number of ticks run (`vm.ticks()`), a whole number, and every wait is a whole number of ticks:
scripts can wait for `30 ticks`, and a wait in seconds lasts the nearest number of ticks, `wait 0.5;` 30 of them. Two
VMs that ran the same ticks resume the same coroutines on the same ticks, on every machine. `vm.advanceTicks(n)` runs
`n` ticks at once, and stops after a tick in which a coroutine trapped. Such a VM refuses `advance(seconds)`, and its
saves restore only into a VM of an engine with the same tick rate.

## Threads

A VM is confined to one thread at a time, and does not check which: every call into it, the handles' included, comes
from the game's thread. An engine, though, compiles on any thread, against a snapshot of the VM's definitions, so that a
large module compiles without stalling frames:

```java
CompiledModule compileInBackground(Source source, Executor executor) {
    var definitions = vm.definitions();
    var compiling = CompletableFuture.supplyAsync(() -> engine.compile(source, definitions), executor);
    // ... the game goes on with its frames meanwhile ...
    var module = compiling.join();
    vm.install(module);
    return module;
}
```

`install` checks that the definitions the module uses are still those it compiled against, and throws a
[`DefinitionsChangedException`](api:be.imgn.script.DefinitionsChangedException) otherwise, so that the game compiles
again. `compileAll` and `compileSnippet` work the same way. A script function passed to Java as a callback enters
the VM when Java calls it, so a Java API that calls back on another thread needs one that hands the work to the
game's thread.

## The life of a VM

A VM lives as long as the game holds it; there is nothing to close. Dropping it lets its compiled classes be
collected, and a reload lets the classes of the replaced version go while the VM lives on. To load a saved game, the
host creates a new VM, defines its globals again, and restores the save into it ([saving](saving.md)). A failed
restore, or a failed reload's failed rollback, leaves a VM unusable: every call then throws an
`IllegalStateException`, and the game discards it.

The reference has the full rules: [Java integration](../../../../docs/language/10-java-integration.md) and
[scopes, snippets and modules](../../../../docs/language/11-scopes-snippets-and-modules.md).
