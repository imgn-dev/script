# imgn script

A statically and strongly typed scripting language for games written in Java. Game developers and modders write
gameplay logic in scripts; the host game compiles them at run time to JVM bytecode (with the JDK's Class-File API) and
runs them against a persistent, serializable VM.

**Status:** under construction, milestone by milestone; milestones 1 (the core language), 2 (the VM: module variables,
global definitions, host functions, snippets, the random generator), 3 (Java integration: declared classes, nullable
types, `if let`, Java exceptions as traps or results), 4 (data types: structs, sum types, `Option` and `Result`, pattern
matching, vectors, records at the Java boundary), 5 (collections: arrays, lists and maps stored as columns, value
semantics with copy-on-write, `for var`, host arrays), 6 (modules with imports and exports, the global scope, function
values and lambdas, events, Java callbacks), 7 (saves and restores of a VM's state in a binary format, codecs for
Java objects, schema evolution with a host migration hook, hot reload of modules), 8 (resource limits: execution and
allocation budgets, caps on a VM's state, transactions, fault isolation of modules), 9 (tooling: inspection, change
notifications, timing, a console, an editor API, debugging with a Java debugger) and 10 (coroutines: functions that
suspend with `wait` and resume as the host advances the VM, saved and reloaded with it) are implemented. See
[docs/MILESTONES.md](docs/MILESTONES.md) for where the project stands. Not released yet.

## Embedding

```java
var engine = Engine.create();
var vm = engine.newVm(System.out::println);

// Global definitions every module and snippet of the VM sees.
var gold = vm.defineVariable("party.gold", ScriptType.I32, 100);
vm.defineReadOnlyVariable("character.current.MOD", ScriptType.I32, 2);
vm.defineFunction("roll", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));

// A module: its variables live in the VM, and the host calls its exported functions.
vm.load(Source.of("shop.script", """
        var sales = 0;
        export fn buy(price: i32) {
            party.gold -= price;
            sales += 1;
            print("sold ${sales}, ${party.gold} gold left");
        }
        """));
vm.function("shop", "buy", IntConsumer.class).accept(30); // prints: sold 1, 70 gold left

// A snippet: a condition compiled once, evaluated whenever the dialogue needs it.
BooleanSupplier persuaded = vm.snippet("roll(20) + character.current.MOD >= 12", BooleanSupplier.class);
System.out.println(persuaded.getAsBoolean()); // true: a new VM's generator, seeded with 0, rolls 19
System.out.println(gold.getInt()); // 70
```

Coroutines write logic that spans frames, such as cutscenes and quests, as straight-line code. The host advances the
VM once per frame, and the VM saves them with the rest of its state:

```java
vm.load(Source.of("intro.script", """
        coroutine fn opening(name: string) {
            print("Where am I?");
            wait 2.0;
            print("${name} should find the village.");
            wait next;
            print("Off we go.");
        }

        export fn begin() {
            start opening("Oksana");
        }
        """));
vm.function("intro", "begin", Runnable.class).run(); // prints: Where am I?
vm.advance(1.0f); // one second of game time
System.out.println(vm.inspect().coroutines().getFirst().state()); // waiting 1.0 s
byte[] save = vm.save(); // the suspended coroutine is saved with the VM
vm.advance(1.0f); // prints: Oksana should find the village.
vm.advance(1.0f); // prints: Off we go.
```

A game that runs in fixed steps builds its engine with `Engine.builder().ticksPerSecond(60)`: its clock counts whole
ticks, advanced by `vm.advanceTick()`, scripts may `wait 30 ticks;`, and every coroutine resumes on the same tick on
every machine.

Every release of the library reads the saves earlier releases wrote; a save a later release wrote fails with an
`UnsupportedSaveVersionException`, which tells the two apart from a damaged file. A game may also save the state of
chosen modules only, `vm.save(Set.of("campaign"))`, so that mods it leaves out start afresh at every load.

A game with many scripts loads a folder at once, `vm.loadAll(Source.allIn(Path.of("scripts")))`: each script is the
module named after its path (`monsters/skeleton.script` is `monsters.skeleton`, imported with `import
monsters.skeleton;`), and the batch installs in an order its imports and names fix, whatever the file system's.

Content declared in scripts reaches the game's Java code as copies: `vm.value("monsters", "SKELETON", MonsterDef.class)`
reads an exported constant as a record, `vm.value("monsters", "spawnRates", int[].class)` a list as an array,
`vm.values("monsters", "pack", MonsterDef.class)` a list as a `List<MonsterDef>`, and `vm.exports("monsters")` lists
every export with its type and the location of its declaration, where `Diagnostic.error` reports the game's own
validation errors. `CompiledModule.functionMismatch` checks an exported function against the game's interface before
the module is installed.

What scripts can reach is the game's to decide and to document: an engine built with `exposedMembersOnly(true)` shows
scripts only the members of the game's classes that their declarations expose, and `engine.definitions()` lists every
function, constant, event, class member and struct scripts reach, with its script types and the description the game
gave it, from which a game generates the reference for its modders.

A frame of scripts that works on numbers, structs, events and the collections it keeps allocates nothing on the JVM's
heap, so the garbage collector never sees it. Handles are prepared as they are made, and `vm.prepare()` does the rest
of the first calls' one-time work while the game loads; a metered VM counts what its scripts allocate,
`vm.allocatedBytes()`, and an allocation budget of 0 traps at the first byte. The
[performance](script-docs/src/main/markdown/performance.md#no-allocation-per-step) page shows how a test checks it.

The [examples](script-examples) show complete hosts: global definitions and snippets, declared Java classes, data
types, collections, events, saves, mods and a cutscene written as coroutines.

## Documents

The guide, in [script-docs/src/main/markdown](script-docs/src/main/markdown/index.md), is published with each release
at [imgn.dev/script](https://imgn.dev/script/), with the language reference at
[imgn.dev/script/reference](https://imgn.dev/script/reference/). API documentation:
[snapshot](https://imgn.dev/script/api/snapshot/), or [every published version](https://imgn.dev/script/api/).

- [Language reference](docs/language/README.md): the language as designed, with the milestone that implements each part.
- [Design](docs/design/README.md): the architecture of the compiler, the runtime and the VM.
- [Diagnostics](docs/DIAGNOSTICS.md): every compile error and warning.
- [Project brief](docs/PROJECT_BRIEF.md): the requirements and the milestone process.

## Building

Java 25 and the Maven Wrapper:

```
./mvnw verify javadoc:javadoc
```

The script test suite lives in [script/src/test/scripts](script/src/test/scripts); each test is a script whose
comments state what it must print, which errors it must report or where it must trap.

## License

[Apache License 2.0](LICENSE).
