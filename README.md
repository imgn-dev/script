# imgn script

A statically and strongly typed scripting language for games written in Java. Game developers and modders write
gameplay logic in scripts; the host game compiles them at run time to JVM bytecode (with the JDK's Class-File API) and
runs them against a persistent, serializable VM.

**Status:** under construction, milestone by milestone; milestones 1 (the core language), 2 (the VM: module variables,
global definitions, host functions, snippets, the random generator), 3 (Java integration: declared classes, nullable
types, `if let`, Java exceptions as traps or results), 4 (data types: structs, sum types, `Option` and `Result`, pattern
matching, vectors, records at the Java boundary), 5 (collections: arrays, lists and maps stored as columns, value
semantics with copy-on-write, `for var`, host arrays), 6 (modules with imports and exports, the global scope, function
values and lambdas, events, Java callbacks) and 7 (saves and restores of a VM's state in a binary format, codecs for
Java objects, schema evolution with a host migration hook, hot reload of modules) are implemented. See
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

The [examples](script-examples) show complete hosts: one with global definitions and snippets, one whose scripts call
declared Java classes.

## Documents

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
