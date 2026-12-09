# Script examples

Small game hosts that show how a Java game embeds imgn script. This module is not published: it is documentation
that the build runs, so that it keeps working as the library changes.

## The dialogue example

The party of a role-playing game takes on a quest from a village elder: hunt the wolves that raid the flock, then
claim the bounty. What the elder says depends on conditions written in script, such as the persuasion check

```
roll("1d20") + character.current.MOD >= 12
```

- [`DialogueExample`](src/main/java/be/imgn/script/examples/dialogue/DialogueExample.java) is the host. It creates
  an engine and a VM, seeds the VM's random generator, and defines the **global definitions** that every script and
  snippet sees:
  - the current character as **read-only variables**, `character.current.name` and `character.current.MOD`: scripts
    read them, and the host sets them through their `GlobalVariable` handles whenever another character acts;
  - `party.gold` and `wolfHunt.stage`, **variables** that scripts may assign;
  - the **host function** `roll`, implemented in Java through the
    [`Roll`](src/main/java/be/imgn/script/examples/dialogue/Roll.java) interface. It draws from `vm.random()`, the
    generator scripts use, so every roll is part of one deterministic sequence: the same seed tells the same story on
    every machine.
- [`quest.script`](src/main/resources/dialogue/quest.script) is a **module** loaded from the resources. Its module
  variables keep the quest's progress in the VM between calls, and its exported functions are the quest's actions,
  which the host calls through Java interfaces from `vm.function` (`Runnable`, `IntConsumer`).
- The elder's **dialogue tree** is a list of `DialogueLine`s whose conditions are **snippets**. Each is compiled
  once, when the tree is built, into a `BooleanSupplier` handle with `vm.snippet`, and evaluated each time the line
  is reached. A condition is type-checked against the VM's definitions: a typo or a condition that is not a `bool`
  is a compile error when the dialogue loads.

Snippets see the global scope, not a module's private variables, so the quest publishes what the conditions test in
the global variable `wolfHunt.stage`.

`DialogueExampleTest` runs the example with the seed 42 and compares the story with
[`transcript-seed-42.txt`](src/test/resources/be/imgn/script/examples/dialogue/transcript-seed-42.txt).

## The guards example

Guards watch the wall of a keep at night while a thief sneaks along it to the treasury. A script steers the guards,
and it works directly on the game's own Java objects: it calls their methods, reads their constants and constructs
new ones, and the compiled code makes these calls as Java code would, with no reflection or boxing.

- [`GuardsExample`](src/main/java/be/imgn/script/examples/guards/GuardsExample.java) is the host. It **declares its
  classes** on the engine with `Engine.Builder.declareClass`, which makes them script types, each with what scripts
  may use of it:
  - [`Guard`](src/main/java/be/imgn/script/examples/guards/Guard.java), with every public member except `teleport`,
    which the declaration **hides** (`hide("teleport")`): guards in the game walk. Its constants `SIGHT_RANGE` and
    `HEARING_RANGE` are static fields that scripts read as `Guard.SIGHT_RANGE`;
  - [`World`](src/main/java/be/imgn/script/examples/guards/World.java), narrowed to the members it **exposes**
    (`expose(...)`): scripts may look at the wall and catch the thief, while adding guards, moving the thief, making
    noises and ending a tick stay the host's. A script that calls a hidden or unexposed member does not compile;
  - [`Route`](src/main/java/be/imgn/script/examples/guards/Route.java), whose static parser throws a checked
    `RouteFormatException` on bad orders. The declaration **maps** it
    (`mapException("parse", RouteFormatException.class)`), so a script gets it as an `Err` holding its message
    instead of a trap, and the compiler makes the script handle it;
  - [`Noise`](src/main/java/be/imgn/script/examples/guards/Noise.java), a record, and
    [`Alert`](src/main/java/be/imgn/script/examples/guards/Alert.java), an enum whose constants scripts read as
    static fields (`Alert.ALARMED`) and compare with `==`.

  It defines the wall as the read-only global variable `world`, typed by a declared class
  (`ScriptType.of(World.class)`), and calls the script's exported functions through `Runnable`s: `readOrders` once,
  then `tick` once per tick, while it moves the thief along its plan.
- [`guards.script`](src/main/resources/guards/guards.script) is the guards' logic. Each tick, a guard chases the thief
  if it sees it, goes where it heard a noise, or walks its patrol. It shows the two ways a Java call can fail
  without trapping:
  - `World.noiseNear` is annotated `@Nullable`, so scripts see its result as a `Noise?` and must check it with
    `if let noise = world.noiseNear(...)` before using it. The other members are in a `@NullMarked` package, so their
    results are non-null and need no check;
  - `Route.parse` has a mapped exception, so its result is matched with `if let Ok(route) = ...` and
    `if let Err(problem) = ...`. Cole's orders are not a route: the script reports the message and makes him hold his
    post with a `new Route(...)`.

The example's classes are on the class path, in the unnamed module, which exports all its packages: script class
loaders can reach them, as `declareClass` requires. A host in a named module exports the package of its declared
classes (`exports com.example.game;` in its `module-info.java`). Scripts read the JSpecify annotations through
reflection, so the `jspecify` jar must be on the class path at run time; without it, every reference type is nullable
and the script does not compile.

`GuardsExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/guards/transcript.txt), and checks that a script cannot
call a hidden or unexposed member, nor ignore the mapped exception.

## Running an example

From the repository's root:

```
./mvnw -pl script-examples -am package -DskipTests
java -cp script/target/classes:script-examples/target/classes be.imgn.script.examples.dialogue.DialogueExample 1
```

The argument is the seed of the VM's random generator (42 without one): with the seed 1, Brom fails the persuasion
check and the elder pays no bonus.

The guards example needs JSpecify at run time (see above), here from the local Maven repository:

```
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.guards.GuardsExample
```
