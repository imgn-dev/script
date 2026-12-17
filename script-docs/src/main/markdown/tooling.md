# Tooling

The engine gives a game's development build what an editor, a console, a watch panel and a profiler need. The
examples on this page work on one module, `hero`:

```script
struct Position {
    x: f32,
    y: f32,
}

var gold = 0;
var position = Position { x: 0.0, y: 0.0 };

coroutine fn rest(seconds: f32) {
    wait seconds;
    print("The hero wakes up");
}

export fn loot(amount: i32) {
    gold += amount;
}

export fn walk(dx: f32) {
    position.x += dx;
}

export fn sleep() {
    start rest(8.0);
}
```

## Diagnostics

A [`Diagnostic`](api:be.imgn.script.Diagnostic) has a code, a severity, a message and a location. Its `toString` is
one line, for a log or a problems panel:

```text
hero.script:15:13: error E0202: operator '*' cannot be applied to 'i32' and 'f32'
```

and `render()` the form a terminal or an in-game console shows, the source line marked:

```text
error[E0202]: operator '*' cannot be applied to 'i32' and 'f32'
  --> hero.script:15:13
   |
15 |     gold += amount * 1.5;
   |             ^^^^^^^^^^^^
```

A [`CompilationException`](api:be.imgn.script.CompilationException) carries every diagnostic of the batch, warnings
included; the [errors](errors.md) page shows what scripters see. A game reports its own problems in scripts the same
way: `Diagnostic.error` makes an error at a location, such as the declaration an export points to, under a code of the
game's, and renders it with the source line ([reading content](content.md#reporting-a-bad-value)).

## An editor

`engine.analyze` reads a source as an editor holds it, broken or not, against the definitions of a running VM, and
returns a [`SourceAnalysis`](api:be.imgn.script.SourceAnalysis): its tokens, for highlighting; its syntax tree; its
diagnostics; and the symbols under a position, for hovers, go-to-definition and completion. It does not install
anything, and runs on any thread:

```java
/// Analyses the text of an open editor against the definitions of the running VM.
SourceAnalysis analyze(String name, String text) {
    return engine.analyze(Source.of(name, text), vm.definitions());
}

/// Returns the problems panel's lines: one per diagnostic.
static List<String> problems(SourceAnalysis analysis) {
    return analysis.diagnostics().stream().map(Diagnostic::toString).toList();
}

/// Returns what a hover over the name at `line` and `column` shows.
static String hover(SourceAnalysis analysis, int line, int column) {
    return analysis.symbolAt(line, column)
            .map(symbol -> symbol.kind() + " " + symbol.name() + ": " + symbol.type())
            .orElse("");
}

/// Returns the names a completion list offers at `line` and `column`.
static List<String> complete(SourceAnalysis analysis, int line, int column) {
    return analysis.completionsAt(line, column).stream()
            .map(SymbolInfo::name)
            .toList();
}
```

On `hero`, a hover over `gold` at line 15 shows `MODULE_VARIABLE gold: i32`, and its
[`SymbolInfo`](api:be.imgn.script.SymbolInfo)'s `definition()` is line 6. Lines and columns start at 1, columns
count UTF-16 code units, as most editors do. After `position.`, completion offers the fields `x` and `y`. Elsewhere it
offers every name visible there, locals first, not filtered by what the scripter started to type: the editor filters.
A source that ends at the `.` does not parse as a member access, so an editor completing `position.` analyses the
text with a placeholder name after the dot, and asks at its end. On an engine without the built-in generator
([a game's own generator](standard-library.md#a-games-own-generator)), completion does not offer `random`, a hover
over it shows nothing, and the diagnostics hold E0314 where a script uses it.

## A console

`vm.console(module, line)` runs a line in the scope of an installed module, private names included, and returns the
type of the result and its text as a developer wants to see it, structs and collections included:

```java
String console(String module, String line) {
    try {
        var result = vm.console(module, line);
        return result.text() + " : " + result.type();
    } catch (CompilationException e) {
        return e.diagnostics().stream().map(Diagnostic::render).collect(Collectors.joining());
    } catch (ScriptTrap trap) {
        return "trap: " + trap.getMessage();
    }
}
```

`gold += 5; gold` shows `17 : i32`, `position` shows `Position { x: 0.0, y: 0.0 } : Position`, `gold / 0` the trap.
A trap in the line's own code counts against no module: a typo in the console does not bring a mod closer to being
disabled. `vm.console(line)` runs in the global scope. Each distinct line is compiled once and cached, as a
[snippet](snippets.md) is.

## Watches and inspection

`vm.watch(module, path, listener)` calls `listener` after each call into the VM that changed a variable, or a field
inside it; `vm.watch(globalPath, listener)` does the same for a global variable. A value changed and changed back in
one call has not changed, and nothing is compared during a call:

```java
Watch watch(String module, String path) {
    return vm.watch(module, path, () -> changes.add(path + " = " + console(module, path)));
}
```

Watching `position.x` while the hero walks 1.5, loots, and walks 2 records `position.x = 1.5 : f32` and
`position.x = 3.5 : f32`, and nothing for the loot. A [`Watch`](api:be.imgn.script.Watch) stops at `cancel()`. A
watch follows its variable by name across a reload. One watch that did not change costs about 17 ns per call into
the VM ([milestone 9 benchmarks](../../../../docs/milestones/09-tooling-performance/benchmarks.md)).

`vm.inspect()` describes the whole VM at once, as an [`Inspection`](api:be.imgn.script.Inspection): each module with
its source's name, its variables and their values, whether it is enabled and its fault count; the global
definitions; the event handlers in dispatch order; the live coroutines. It runs no script code and can be called
during a call, from a host function, but allocates all of it: it is for a debug overlay, not for every frame.

```java
List<String> coroutines() {
    return vm.inspect().coroutines().stream().map(Object::toString).toList();
}
```

After `sleep`, it lists `hero.rest from hero: waiting 8.0 s at hero.script:10`.

## A profiler

An engine built with `timing(true)` measures, in each VM, the time each module took and how often it was entered,
and in a metered engine, the steps and bytes of [budgets](limits.md) it spent:

```java
List<String> profile() {
    var report = vm.moduleTimings().stream()
            .map(timing ->
                    timing.name() + ": " + timing.calls() + " calls, " + timing.nanoseconds() / 1_000 + " µs")
            .toList();
    vm.resetTimings();
    return report;
}
```

A module is charged for everything its code calls, other modules' functions and host functions included, so the
figures answer "which mod slows the frame". `vm.entryPointTimings()` answers "which call from the game": each
exported function, event and initialiser called from Java. Timing reads the clock twice per call from the game, and
once per event handler: about 45 ns more per call, and 380 ns more for a raise to ten handlers on the milestone 9
benchmarks. That is cheap enough for a development build; a release build leaves it off and pays nothing.

## A Java debugger

A module compiles to an ordinary class, `script.<module>` (`script.monsters.skeleton` for `monsters/skeleton.script`),
with its source's name, a line number per statement and the script's names for parameters and locals. A Java
debugger stops in it as in Java code. With `jdb`, start the game with the debug agent and attach:

```text
java -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:5005 -jar game.jar
jdb -attach 5005
> exclude java.*,javax.*,jdk.*,sun.*,be.imgn.script.*
> stop at script.hero:15
> cont
> locals
> next
```

The exclusions make `step` into another module's function skip the engine's and the JDK's frames. An IDE attaches the
same way, and shows the source when it finds the file at the class's package path followed by the source's name under
a source root (`script/hero.script`, `script/monsters/monsters/skeleton.script`). A breakpoint after a `wait` stops
when the coroutine resumes. Module variables are not locals, so the debugger does not show them by name; `vm.inspect()` and the console do. Struct locals show as one variable per field (`position$x`). Evaluating
script code from the debugger is not supported.

The design records the details: [the editor API](../../../../docs/design/03-08-editor-api.md), [tooling](../../../../docs/design/05-18-tooling.md)
and [debugging](../../../../docs/design/05-03-class-loading.md).
