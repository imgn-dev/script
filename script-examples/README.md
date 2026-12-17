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

## The turrets example

Two turrets defend a base against a wave of drones. A script aims and fires them, and keeps everything it knows in
value types: structs, a sum type, vectors and quaternions, which live in locals, parameters, returns and module
variables and never allocate.

- [`TurretsExample`](src/main/java/be/imgn/script/examples/turrets/TurretsExample.java) is the host. Its engine:
  - **maps its own records** to the built-in types:
    [`Vector3`](src/main/java/be/imgn/script/examples/turrets/Vector3.java) to `vec3` and
    [`Orientation`](src/main/java/be/imgn/script/examples/turrets/Orientation.java) to `quat`
    (`Engine.Builder.mapRecord`). A Java method returning a `Vector3` gives the script a `vec3`, and a `quat` passed to
    a Java method taking an `Orientation` arrives as one: the record is built at the crossing, and the script never
    sees the record class;
  - **declares a record as a struct**, [`Tally`](src/main/java/be/imgn/script/examples/turrets/Tally.java)
    (`declareStruct`), and the VM defines the **global variable** `score` of that type. The script adds to its fields
    (`score.shots += 1`), which writes one cell each, and the host reads the whole value as a `Tally` record at the
    end;
  - **declares its classes**: [`World`](src/main/java/be/imgn/script/examples/turrets/World.java), the battlefield,
    which the VM defines as the read-only global `world`, and the drones: the sealed abstract class
    [`Drone`](src/main/java/be/imgn/script/examples/turrets/Drone.java) and its subclasses `Scout` and `Tank`. Members
    that only the host may use are not public.

  It calls the script's exported functions through its own interfaces from `vm.function`: `configure` for each line of
  the configuration, `tick` once per tick, and `aimPoint`, which takes and returns a `Vector3`. A function whose
  signature has a struct is called through a bridge that takes the record apart into the struct's values and builds
  the result's record.
- [`turrets.script`](src/main/resources/turrets/turrets.script) is the turrets' logic:
  - each turret is a `Turret` struct in a module variable, with its mount (`vec3`), its facing (`quat`) and its state,
    the sum type `enum Ai { Idle, Tracking { target: Drone, since: f32 }, Cooling(f32) }`. `tick` computes each
    turret's next state as a new value and stores it back;
  - `think` is one `match` over the state, with guards, and with a type pattern inside a variant
    (`Ai.Tracking { target: Tank tank, since }`): a turret holds its aim on a tank before firing. Other `match`es
    choose by the drone's type (`Scout _`, `Tank _`), and need no catch-all, since `Drone` is sealed;
  - a turret turns with `quat.slerp` toward the heading of its target, read from the drone's `Vector3` position, and
    fires when its forward vector, `facing.rotate(...)`, is close enough to the target's direction (`dot`);
  - the struct `Threat` defines the operator `<`, which also gives `>`, `<=` and `>=`: the turret keeps
    its current choice while `current >= threat`;
  - `configure` reads lines such as `damage = 3` with `indexOf`, `substring` and `i32.parse`, whose `Option` result
    the script must match: `cooldown = soon` is reported and ignored.

`TurretsExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/turrets/transcript.txt). The vector and quaternion
operations give the same bits on every machine, so the transcript does too. The test also checks that a `match` on a
drone must cover both subclasses, and that a script cannot name a mapped record.

## The particles example

Fireworks burst over a courtyard: sparks fly, fall, bounce and land, leaving embers that fade. The host keeps the
sparks as an engine written for speed does, one array per field, and a script moves them in place in those arrays,
while it keeps its own data in lists and a map, which are values.

- [`ParticlesExample`](src/main/java/be/imgn/script/examples/particles/ParticlesExample.java) is the host. It owns
  the sparks as **columns**: `float[]` positions and velocities and a `boolean[]` of whether each spark flies. Its
  engine declares the records [`Vector`](src/main/java/be/imgn/script/examples/particles/Vector.java) and
  [`Spark`](src/main/java/be/imgn/script/examples/particles/Spark.java) as structs, then **declares a host array**
  of `Spark` named `particles` (`Engine.Builder.declareHostArray`); its VM **binds** the host's arrays to it, one per
  scalar of `Spark` in component order (`vm.hostArray("particles").bind(...)`). Scripts then read and write the
  sparks in the host's own arrays: no spark is copied, no object is made per spark, and the host prints the
  positions straight from its arrays.
  - It defines the **host function** `emitter.spawn`, through the
    [`Emitter`](src/main/java/be/imgn/script/examples/particles/Emitter.java) interface. No collection crosses
    between scripts and Java, so a script hands a spark over as its scalars; the host writes them into a dead
    spark's entry or after the last one, and raises the length scripts see with `HostArray.setLength`. A host array
    cannot change while a script loop iterates it or a script has borrowed it: `setLength` and `bind` would throw,
    so the script calls `emitter.spawn` outside any loop over `particles`.
  - It calls the script's exported functions through its own interfaces: `burst` before some frames, `frame` once per
    frame, `glowing` and `report`.
- [`fireworks.script`](src/main/resources/particles/fireworks.script) is the show's logic:
  - `fly` moves the sparks with `for var spark in particles`, whose alias `spark` writes each field of the element in
    the host's columns (`spark.position.y += spark.velocity.y * seconds;`): a fast spark that hits the ground
    bounces, a slow one lands and leaves an `Ember` in a script list;
  - `burst` queues the sparks of a burst in a `List<Spark>` of the script's own, which `merge` hands to the host one
    by one, then clears;
  - `fade` cools the embers with `for var`, then removes the cold ones with a backward index loop and `swapRemove`,
    which moves the last ember into the place it empties: going backward, the loop never skips the moved one;
  - a `Map<string, i32>` counts the sparks spawned, lost, bounced and landed and the embers burnt out, updated in
    place with `counters["bounced"] += 1`; `report` prints it as `["spawned": 13, ...]`, in insertion order.

`ParticlesExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/particles/transcript.txt), and checks that a script
cannot assign the host array itself.

## The events example

Four monsters fight in a dungeon. The host deals the blows and announces what happens as **events**; three script
modules follow the fight, each on its own, and share their rules through imports.

- [`EventsExample`](src/main/java/be/imgn/script/examples/events/EventsExample.java) is the host. Its engine
  **declares the events** `entityHit(Monster, i32)` and `entityDied(Monster)`
  (`Engine.Builder.declareEvent`), after the classes they carry:
  [`Monster`](src/main/java/be/imgn/script/examples/events/Monster.java), whose damage only the host deals, the
  host's clock [`Timer`](src/main/java/be/imgn/script/examples/events/Timer.java), which the VM defines as the
  read-only global `timer`, and the interface [`Alarm`](src/main/java/be/imgn/script/examples/events/Alarm.java), so
  that a script function converts to it.
  - It **loads the modules together** with `vm.loadAll`, listed as `loot`, `achievements`, `combat`: the VM installs
    each module after the ones it imports, and otherwise in the order of their names, so `combat` comes first, then
    `achievements` and `loot`, whatever the order of the list.
  - Each turn, it computes a blow's damage with the exported `combat.damage`, called through an
    `IntBinaryOperator` from `vm.function`, then **raises the events** through
    [`EntityHit`](src/main/java/be/imgn/script/examples/events/EntityHit.java) and
    [`EntityDied`](src/main/java/be/imgn/script/examples/events/EntityDied.java), implementations that `vm.event`
    returns, and advances its clock, which rings the alarms that are due.
- [`combat.script`](src/main/resources/events/combat.script) **exports** the damage rules (`damage`, `isCritical`,
  the constant `CRITICAL_ROLL`) and the struct `Drop`, which the other modules import.
- [`achievements.script`](src/main/resources/events/achievements.script) imports `combat` and handles both events
  with **declared handlers** (`on entityHit(monster: Monster, damage: i32) { ... }`). It also **subscribes** a
  lambda that captures the name of the monster it hunts (`events.entityDied.subscribe(fn(monster) { ... })`) and
  keeps the `Subscription` in a module variable of type `Option<Subscription>`; when that monster dies, the lambda
  cancels its own subscription, and later deaths no longer reach it.
- [`loot.script`](src/main/resources/events/loot.script) imports `combat` and adds a `combat.Drop` for each monster
  that dies. It **passes callbacks to the host's timer**: a named function, `decay`, that sets the next alarm itself
  each turn, and, for each drop, a lambda that captures the drop; the host keeps a frozen copy of each, with the
  values it captured. `decay` removes the expired drops with `removeWhere`, and `report` lists the others with
  `sortBy`, cheapest first.

The VM runs the handlers of an event in the order the modules were installed, and each module's handlers in their
order, so `achievements` reacts to a death before `loot`, its declared handler before the subscribed lambda.

`EventsExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/events/transcript.txt).

## The saves example

A party of two heroes fights a monster each turn, loots what it slays, and follows hunts for the guild. The host
saves the scripts' state between turns and restores it into a new VM, as a game saves and loads; then it restores
the save into the next version of the game, and changes a module while the game runs.

- [`SavesExample`](src/main/java/be/imgn/script/examples/saves/SavesExample.java) is the host. Its engine declares
  the class [`Monster`](src/main/java/be/imgn/script/examples/saves/Monster.java) with a **codec**
  (`Engine.Builder.declareCodec`): [`MonsterCodec`](src/main/java/be/imgn/script/examples/saves/MonsterCodec.java)
  writes a monster by its id, after a version byte of its own, and finds it again in the host's bestiary. The engine
  also declares the event `monsterSlain(Monster)`, and each VM defines the host function `dice.roll`, which draws
  from the VM's random generator. The host plays the same game four ways:
  1. six turns without interruption;
  2. three turns, then **`vm.save()`**; a new VM, on which the host defines `dice.roll` again, since host functions
     are not state, **restores** the save with `vm.restore(SavedVm.parse(bytes), modules)` and plays the three other
     turns. The dice roll as they would have, since the save keeps the generator's state, and both games end in the
     same state: they save to the same bytes;
  3. the save of the sixth turn restored with a **patched module**,
     [`party-patched.script`](src/main/resources/saves/party-patched.script): its struct `Hero` has a new field
     `xp`, which takes its default, and its variable `inventory` is now `backpack`. The restore asks a **`Migration`**
     about each mismatch: it answers the `Mismatch.VariableMissing` of `inventory` with `Resolution.rename("backpack")`,
     and the host prints the mismatches the restore resolved. The default migration would refuse the save;
  4. a **hot reload** of the quests with `vm.reload`: the new version,
     [`quests-reloaded.script`](src/main/resources/saves/quests-reloaded.script), pays a bounty in its declared
     handler. The module's variables keep their values and its subscriptions stay, so the next kill runs the new
     handler and completes a hunt subscribed before the reload.
- [`party.script`](src/main/resources/saves/party.script) keeps the heroes in a `List<Hero>`, the inventory in a
  `Map<string, i32>` and the slain monsters, Java objects, in a `List<Monster>`; `fight` raises `monsterSlain`.
- [`quests.script`](src/main/resources/saves/quests.script) keeps each hunt as a `Subscription` to `monsterSlain`
  whose handler captures the kind of monster it hunts and its reward, and notes every kill in a declared handler.

A restore installs the modules without running their top-level statements: each variable takes its saved value, and
the subscriptions come back from the save, not from the initialiser that made them.

`SavesExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/saves/transcript.txt). It also saves the game after each
turn, restores it and plays on, and checks that every such game prints and saves exactly what the uninterrupted game
does; that the patched module takes the saved inventory under its new name, which the default migration refuses; and
that the reload keeps the state and runs the new handler.

## The mods example

A game runs mods written by its players. A mod may be broken or hostile, so the game runs them under resource
limits: no mod can freeze the game or exhaust its memory, and a mod that keeps failing is turned off.

- [`ModsExample`](src/main/java/be/imgn/script/examples/mods/ModsExample.java) is the host. It builds a **metered
  engine** (`Engine.Builder.metering(true)`), whose scripts are compiled with the checks that limits need, and gives
  it the **limits** of each call (`ResourceLimits`): an execution budget, an allocation budget and a maximum size of
  the VM. A call that passes one ends in a `ScriptTrap` naming it, and the VM stays usable.
- It loads the game's own module, [`game.script`](src/main/resources/mods/game.script), and three mods that handle
  the event `tick`: [`bounty.script`](src/main/resources/mods/bounty.script) pays 10 gold per tick;
  [`forever.script`](src/main/resources/mods/forever.script) loops forever; and
  [`hoarder.script`](src/main/resources/mods/hoarder.script) keeps every coin it makes in a list that grows without
  bound.
- Each tick, the host **raises** `tick`. A raise from the host gives each module's handlers a **share** of the
  budgets of their own, so `forever` traps with `execution budget exceeded` and `hoarder` with `allocation budget
  exceeded`, while `bounty` is paid. The **event trap listener** reports each trap.
- The VM **counts the faults** of each module (`vm.faultCount`). After three, the host **disables** the mod
  (`vm.disableModule`): its handlers are skipped from then on.
- Last, the game buys more items than its shop sells in a **transactional call** (`vm.transaction`): the call traps
  after it has paid for the shop's three items, and the transaction puts the treasury and the inventory back as they
  were.

`ModsExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/mods/transcript.txt).

## The cutscene example

At dusk, the elder of a village welcomes the party in a cutscene, asks them to hunt the wolves that raid the flock,
and pays them once three wolves are slain. The scene is written as **coroutines**: script code that waits for time to
pass, for the player's answer and for the hunt, and that the game saves in the middle of a line of dialogue.

- [`CutsceneExample`](src/main/java/be/imgn/script/examples/cutscene/CutsceneExample.java) is the host. It defines
  the global variables `dialogue.choice`, which the game's UI writes when the player picks an answer, and
  `party.gold`, starts the scene with the exported function `begin`, then **advances** the VM by half a second per
  tick (`vm.advance(0.5f)`): each tick resumes the coroutines that are ready. At fixed ticks the player picks an
  answer and slays wolves (the exported `slayWolf`).
- [`village.script`](src/main/resources/cutscene/village.script) is the scene:
  - `say` prints a line and holds it on screen with `wait seconds;`, and `cutscene` waits for each of its lines with
    `wait say(...)`, which starts the line and resumes once it ended;
  - `choose` prints a question and its answers, then waits until the player picked one (`wait until
    dialogue.choice > 0 && ...`), and returns it; `wolfHunt` takes the answer with `let answer = wait choose(...)`;
  - `wolfHunt` then waits until `wolvesSlain`, a module variable that `slayWolf` increments, reaches three, and pays
    the party.
- The host plays the scene twice: without interruption, then **saved** after the fourth tick, while the elder
  speaks, and **restored** into a new VM that plays the ticks left. Before saving, it prints what `vm.inspect()`
  shows of the suspended coroutines: each one's function, what it waits for and the line of its `wait`. The save
  holds every coroutine where it waits, with its locals, so the restored scene goes on as the uninterrupted one, and
  both end saving the same bytes.

`CutsceneExampleTest` runs the example and compares the story with
[`transcript.txt`](src/test/resources/be/imgn/script/examples/cutscene/transcript.txt). It also saves the scene after
each tick, restores it and plays on, and checks that every such scene prints and saves exactly what the uninterrupted
one does.

## Running an example

From the repository's root:

```
./mvnw -pl script-examples -am package -DskipTests
java -cp script/target/classes:script-examples/target/classes be.imgn.script.examples.dialogue.DialogueExample 1
```

The argument is the seed of the VM's random generator (42 without one): with the seed 1, Brom fails the persuasion
check and the elder pays no bonus.

The guards, turrets, particles, events, saves, mods and cutscene examples need JSpecify at run time (see the guards
example), here from the local Maven repository:

```
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.guards.GuardsExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.turrets.TurretsExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.particles.ParticlesExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.events.EventsExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.saves.SavesExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.mods.ModsExample
java -cp script/target/classes:script-examples/target/classes:$HOME/.m2/repository/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar \
    be.imgn.script.examples.cutscene.CutsceneExample
```
