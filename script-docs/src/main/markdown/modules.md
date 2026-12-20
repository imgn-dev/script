# Modules

## One file, one module

Each script the game loads is a **module**, named after its file when the game [loads it](embedding.md#loading-modules):
`combat.script` is the module `combat`. A module holds functions, types, constants, variables, and statements at the
top level, which run once, when the module is installed. Everything is private to the module unless marked `export`:

```script
// module: combat
export const CRITICAL_ROLL = 18;

export struct Blow { damage: i32, critical: bool }

export var blowsStruck = 0;

export fn strike(roll: i32, armor: i32) -> Blow {
    blowsStruck += 1;
    let critical = roll >= CRITICAL_ROLL;
    let damage = math.max(roll - armor, 1);
    return Blow { damage: if critical { damage * 2 } else { damage }, critical };
}

// module: arena
import combat;
from combat import strike, Blow;

fn report(blow: Blow) -> string {
    return if blow.critical { "critical: ${blow.damage}" } else { "${blow.damage}" };
}

print(report(strike(12, 4))); // expect: 8
print(report(combat.strike(combat.CRITICAL_ROLL, 3))); // expect: critical: 30
print("${combat.blowsStruck} blows"); // expect: 2 blows
```

`import combat;` makes the module's exports members of the name `combat`; `import combat as c;` picks another name;
`from combat import strike, Blow;` binds the exports named, unqualified. Imports come first in a module. An exported
struct or enum comes with its fields, variants and methods.

An exported variable is read-only to the importers: only its module assigns it or changes it in place, so the state of
a module stays under its control. Private names cannot be reached at all:

```script invalid
// module: combat
export var blowsStruck = 0;
var lastRoll = 0;

// module: cheats
import combat;

fn reset() {
    combat.blowsStruck = 0; // expect error E0240: cannot assign to 'combat.blowsStruck' because it belongs to module 'combat'
    print(combat.lastRoll); // expect error E0302: module 'combat' exports no 'lastRoll'
}
```

An exported function may not mention a private type of its module in its parameters or result, since an importer
could not name it. Two modules may declare the same names: each `Blow` is its own type.

## Folders

Scripts kept in folders are modules named after their path, a `.` for each `/`: `monsters/skeleton.script` is the
module `monsters.skeleton`, and `items/skeleton.script` the module `items.skeleton`, another module with names of its
own. An import names the whole module and binds its last part, `skeleton`; `as` picks another name when two imports
would bind the same one:

```script
// module: monsters.skeleton
export struct Skeleton { hp: i32 }

export fn spawn() -> Skeleton { return Skeleton { hp: 12 }; }

// module: items.skeleton
export fn open(lock: string) -> string { return "the ${lock} opens"; }

// module: dungeon.crypt
import monsters.skeleton;
import items.skeleton as key;
from monsters.skeleton import Skeleton;

let guard: Skeleton = skeleton.spawn();
print("a skeleton of ${guard.hp} hp"); // expect: a skeleton of 12 hp
print(key.open("crypt door")); // expect: the crypt door opens
```

A folder is only part of a name: `monsters` is no module unless a `monsters.script` sits beside the folder, and a
module of the folder sees the others only through imports. Each part of the path must be a name a script could
declare, so a folder `my-monsters` holds no module: the game rejects it when it loads the folder, naming the file.

## Load order

A module can import only modules already installed, so the game loads a module after those it imports; a host that
loads several at once, such as a whole folder, has them sorted for it: each after the modules it imports, and
otherwise in the order of their names, part by part (`a.b` before `a.c`, both before `ab`). That order never depends
on how the game listed the files, so event handlers run in the same order on every machine. Modules cannot import
each other in a cycle: what both need goes into a third module. A module that fails to compile is not installed, and
neither is one whose top-level statements trap: the game can fix it and load it again.

## Module state

A module's variables are its state, kept in the VM between calls for as long as the VM lives, and [saved](saving.md)
with it. A quest, a shop or a combat log keeps its progress in module variables, which its exported functions read and
change.

When the game [**reloads**](reloading.md) a module, to apply an edit while it runs, the module keeps its state and gets
new code:

```script fixture=Reloading
const GREETING = "Welcome";
var visits = 0;
print("The tavern opens."); // expect: The tavern opens.

export fn visit() {
    visits += 1;
    print("${GREETING}, visitor ${visits}");
}

// The game calls visit twice, then reloads the new version below and calls it again:
// expect: Welcome, visitor 1
// expect: Welcome, visitor 2
// expect: Good evening, visitor 3; 4 rooms free
```

The new version:

```script
const GREETING = "Good evening";
var visits = 0;
var rooms = 4;
print("The tavern opens."); // expect: The tavern opens.

export fn visit() {
    visits += 1;
    print("${GREETING}, visitor ${visits}; ${rooms} rooms free");
}
```

After the reload, `visits` is still 2: a variable keeps its value even though its initialiser says 0. `rooms` is new,
so its initialiser runs. `GREETING` is a constant, which is code, not state, so it takes its new value. And the
top-level `print` does not run again, since the module was installed already. Restoring a saved game into a newer
version of a script works the same way.

So a value meant to be tuned between versions belongs in a `const`, and an effect that must happen at every load
belongs in an exported function the game calls after loading. A reload that would break the state, such as a
variable whose type changed, is refused unless the game says how to convert it, and a module with compile errors
leaves the old version running.

## The global scope

Besides modules, every script sees the **global scope**: the variables, constants and functions the game
[defines](embedding.md#a-vm-and-its-globals) for scripts (`party.gold`, `dice.roll(...)`), at dotted paths. A module can
also publish into it with `export global`, so that every other module and every snippet of the game, such as a dialogue
condition, can use the name without an import:

```script
// module: waves
export global var waveNumber = 1;

export global fn nextWave() {
    waveNumber += 1;
}

// module: spawner
nextWave();
print("wave ${waveNumber}"); // expect: wave 2
```

A published name has one owner, the module that published it, and another module cannot publish the same path.
A module's own names and its imports hide a global of the same name.

## What an engine forbids

A game that keeps the whole state of the world itself, or that wants every dependency between modules written down,
can forbid modules what it does not want them to do, with three settings of the engine:

```java
static Engine strictEngine() {
    return Engine.builder()
            .moduleState(false)
            .globalDeclarations(false)
            .restrictImports("generation", "generation", "balance")
            .build();
}
```

- `moduleState(false)` forbids module state: a top-level `var` and a `coroutine fn` do not compile, so every call of a
  module's function depends only on its arguments and on what the game gives it. A `let`, a `const`, and a `var`
  inside a function or a block are fine.
- `globalDeclarations(false)` refuses `export global`: modules share what they define only by `export` and imports.
  What the game defines in the global scope stays available.
- `restrictImports(prefix, importable...)` says which modules the modules of a prefix may import. Here the modules of
  `generation`, the module `generation` and every module whose name starts with `generation.`, may import only
  modules of `generation` and of `balance`, so world generation never depends on gameplay code. A module follows the
  rule of the longest prefix that covers it, and a module no rule covers imports freely.

Each is a compile error, whichever way the game compiles the module:

```script invalid fixture=StrictModules
// module: combat
export fn damage() -> i32 { return 4; }

// module: generation.caves
import combat; // expect error E0319: module 'generation.caves' may not import 'combat': this engine lets the modules of 'generation' import only the modules of 'generation' and 'balance'
var depth = 0; // expect error E0316: 'depth' is a module variable, which this engine forbids: keep the state in the host, or declare it with 'let' or 'const'
```

## Definitions for some modules

A definition of the engine can be limited to the modules under given prefixes, as imports are, so that one engine
compiles every module once and still keeps a class or a function of the world generator out of gameplay code:

```java
static Engine generationEngine() {
    return Engine.builder()
            .defineConstant("world.seed", ScriptType.I32, 1234)
            .restrictDeclaration("world", "generation")
            .build();
}
```

`restrictDeclaration(path, prefixes...)` takes the path of a declared class or enum, a struct, a host function, a
constant or a host array, or a namespace of them, as `world` here. To a module outside the prefixes, nothing is
defined there:

```script invalid fixture=GenerationDefinitions
// module: generation.caves
export fn depth() -> i32 { return world.seed % 10; }

// module: combat
export fn hit() -> i32 { return world.seed; } // expect error E0201: unknown name 'world'
```

The rule hides the name, not the type: a value of a hidden class that reaches a module through another module's
export keeps its members there. A snippet the game evaluates outside any module sees every definition.

The reference has the full rules: [source files and modules](../../../../docs/language/02-source-files-and-modules.md)
and [scopes, snippets and modules](../../../../docs/language/11-scopes-snippets-and-modules.md).
