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

## Running an example

From the repository's root:

```
./mvnw -pl script-examples -am package -DskipTests
java -cp script/target/classes:script-examples/target/classes be.imgn.script.examples.dialogue.DialogueExample 1
```

The argument is the seed of the VM's random generator (42 without one): with the seed 1, Brom fails the persuasion
check and the elder pays no bonus.
