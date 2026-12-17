# Snippets

## Conditions in the game's data

A dialogue line that shows only when the party is rich enough, a quest step that waits for a flag, a damage formula
in a spreadsheet: these are expressions the game keeps in its data and asks the VM to evaluate. Each is a
**snippet**, compiled once into a handle the game calls as often as it likes:

```java
void addLine(String text, String condition) {
    try {
        lines.add(new Line(text, vm.snippet(condition, BooleanSupplier.class)));
    } catch (CompilationException e) {
        problems.addAll(e.diagnostics());
    }
}
```

```java
List<String> available() {
    var available = new ArrayList<String>();
    for (var line : lines) {
        if (line.condition().getAsBoolean()) {
            available.add(line.text());
        }
    }
    return available;
}
```

The interface's return type states the snippet's: `BooleanSupplier` for a `bool`, `IntSupplier` for an `i32`,
`LongSupplier` for an `i64`, an interface of the game's own for an `f32`, a `String`, a declared class or a record, and
`Runnable` for a snippet that only does something. A snippet with a mistake, or one whose value has another type, throws
a [`CompilationException`](api:be.imgn.script.CompilationException) when the handle is made, its diagnostics placed by
line and column within the snippet's text: a game checks its data when it loads it, not when the line is about to show.
A trap in a call throws a `ScriptTrap` whose frame names `<snippet>`.

## What a snippet sees

A snippet sees the **global scope**: what the engine and the VM define (`party.gold`, `roll`), the standard
library, and what modules publish with `export global`, but no module's private names. Here a module keeps the state
of the wolf hunt and of the elder's visits, and publishes what the dialogue needs:

```script fixture=Elder
export global var wolvesLeft = 3;

var talks: Map<string, i32> = [:];

export global fn visits(who: string) -> i32 {
    return match talks.get(who) {
        Some(count) => count,
        None => 0,
    };
}

export fn talkTo(who: string) {
    talks[who] = visits(who) + 1;
}

talkTo("elder");
talkTo("elder");

// The game then builds the elder's dialogue, with these conditions, and shows the lines that hold:
//   "true", "wolvesLeft > 0", "party.gold >= 50",
//   "roll(20) + character.current.MOD >= 12", "visits(\"elder\") > 1"
// expect: Welcome, traveller.
// expect: The wolves took three sheep.
// expect: You look trustworthy.
// expect: Back so soon?
```

The party has 30 gold, so the third line stays hidden; `roll(20)` rolled 19, plus 2. A snippet is the contents of
a block: statements, each ending with `;`, then an optional trailing expression that gives its value
(`let fee = 10 * visits("elder"); party.gold >= fee`). It declares locals, not functions or types; it cannot
`import`, subscribe to an event, or keep a lambda beyond the call. A snippet that needs a module's private names runs
in that module's scope, with `vm.evaluateInModule(module, text)`, as a console does ([tooling](tooling.md)).

## Untyped evaluation

`vm.evaluate(text)` runs a snippet whose type the game does not state, and returns its value boxed, `null` for none:
`vm.evaluate("party.gold += 100; party.gold")` adds 100 gold and returns `130` as an `Integer` (an `i64` as a `Long`).
It suits a console or a one-off check; a value `evaluate` cannot return, such as an `Option` or a `List`, is a compile
error. The game reads such values from what a module exports instead ([reading content](content.md)).

## Caching and cost

Compiling a snippet is a compilation like a module's: it generates and loads a class. The VM keeps the snippets it
installed, and the engine the ones it compiled, by text and type, the least recently used dropped past
`Engine.Builder.snippetCacheCapacity` (1,024 by default): a game that evaluates the same text twice compiles it once,
on every VM of the engine. A dialogue condition costs, on the [milestone 9 benchmarks](performance.md):

| | Time |
|---|---|
| a new text, compiled, installed and called once, in a warmed-up game | about 0.1 ms |
| the first snippet after the JVM started | about 1.1 ms |
| a call of a handle | about 5 ns |
| `vm.evaluate` of a cached text | about 26 ns |

So the handle is what a game keeps; making the handle is what costs. A game with many conditions compiles them while
it loads, or on another thread, against a snapshot of the definitions, and installs the result on the VM's thread:

```java
BooleanSupplier precompile(Engine engine, String condition, Executor executor) {
    var definitions = vm.definitions();
    var compiling = CompletableFuture.supplyAsync(
            () -> engine.compileSnippet(condition, ScriptType.BOOL, definitions), executor);
    CompiledSnippet snippet = compiling.join();
    return vm.snippet(snippet, BooleanSupplier.class);
}
```

A handle stays valid for the life of the VM. When the game redefines a global the snippet uses with another type, or a
reload changes what a module publishes, the handle's next call compiles the snippet again: that call costs a
compilation, and throws a `CompilationException` if the text no longer compiles.

## Replacing a function

A module may take over a function the game defined, such as a mod that loads the dice, but only with the game's
permission, given before the module is compiled:

```java
void allowLoadedDice() {
    vm.permitReplacement("roll", "loadedDice");
}
```

The module then publishes a function of the same signature at that path:

```script fixture=LoadedDice
export global fn roll(sides: i32) -> i32 {
    return sides;
}

print("the module rolls ${roll(6)}"); // expect: the module rolls 6
// The game then evaluates a snippet that rolls a d20:
// expect: a snippet rolls 20
```

From its installation on, every call of `roll`, by modules compiled before or after, by snippets and by the
game's own handles, runs the module's function, and the module owns the path: the game can no longer define it. Without
the permission, publishing at a path the game defined is a compile error.

The reference has the full rules: [scopes, snippets and modules](../../../../docs/language/11-scopes-snippets-and-modules.md).
