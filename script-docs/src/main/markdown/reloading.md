# Reloading

## A new version in a running game

While the game runs, a developer edits a script and saves it; the game reloads it, and the next frame runs the new
code on the old state. The game watches its script files, and on a change:

```java
void fileChanged(String name, String text) {
    try {
        var report = vm.reload(List.of(Source.of(name, text)), RESTART_EDITED);
        report.forEach(mismatch -> log.add("reloaded: " + mismatch.description()));
    } catch (CompilationException e) {
        e.diagnostics().forEach(diagnostic -> log.add(diagnostic.toString()));
    } catch (StateMismatchException e) {
        log.add(e.getMessage());
    } catch (ScriptTrap trap) {
        log.add("rolled back: " + trap.getMessage());
    }
}
```

`vm.reload` takes the new sources of installed modules, and of new ones if the edit added any, and replaces them in one
step. `name` is the file's path under the scripts folder, as when the game loaded it, so `monsters/skeleton.script`
reloads the module `monsters.skeleton`. A file moved to another folder is a new module, beside the old one, which stays
installed: a module is known by its name. A reload that fails in any way, a compile error, a mismatch the game does
not resolve, a trap in a new initialiser, leaves the old version running on its old state: a typo never takes the
game down.

## What the state becomes

A reloaded module keeps its state and its place among the modules. Its variables keep their values, and only the new
ones run their initialisers; constants take their new values; top-level statements do not run again. The
[modules](modules.md#module-state) page shows it on a tavern. Everything that pointed at the old code now runs the new:
calls from other modules, the game's handles from `vm.function`, snippets, function values Java holds, the
subscriptions, and the module's `on` handlers, which keep their place in the order of handlers.

The state goes through the same matching as a [restore](saving.md#restoring-into-newer-scripts), with a
[`Migration`](api:be.imgn.script.Migration) for what changed shape, and the same answers: a variable whose type changed
is converted or reset, a renamed one is renamed. A reload asks about the same mismatches as a restore of the same state
with the new code would.

## Coroutines across a reload

A coroutine waits in the middle of its function's body. If the reload leaves the function as it was, the coroutine
goes on where it waits. If its body changed, it cannot: its saved position means nothing in the new code. The game
then either cancels it, or restarts it from the top of the new body with its original arguments. This game restarts
them:

```java
static final Migration RESTART_EDITED =
        mismatch -> mismatch instanceof Mismatch.CoroutineChanged ? Resolution.reset() : Resolution.fail();
```

Here a guard patrols and a bell rings, and the developer rewrites the patrol's line:

```script fixture=NightWatch
var rounds = 0;

coroutine fn patrol(guard: string) {
    while true {
        rounds += 1;
        print("${guard} walks round ${rounds}");
        wait 1.0;
    }
}

coroutine fn bell() {
    while true {
        wait 2.0;
        print("The bell rings");
    }
}

export fn begin() {
    start patrol("Ostap");
    start bell();
}

// The game calls begin, advances the clock by one second, reloads the new version below, and advances twice more:
// expect: Ostap walks round 1
// expect: Ostap walks round 2
// expect: Ostap guards the gate, round 3
// expect: The bell rings
// expect: Ostap guards the gate, round 4
```

The new version:

```script
var rounds = 0;

coroutine fn patrol(guard: string) {
    while true {
        rounds += 1;
        print("${guard} guards the gate, round ${rounds}");
        wait 1.0;
    }
}

coroutine fn bell() {
    while true {
        wait 2.0;
        print("The bell rings");
    }
}

export fn begin() {
    start patrol("Ostap");
    start bell();
}
```

The patrol restarted at the next tick, still Ostap's, and `rounds`, module state, went on from 2. The bell's function
did not change, so it rang at two seconds as planned. `reload` returned one resolved mismatch,
`coroutine 'main.patrol' was edited`. With the default migration, the reload would have refused, and the old patrol
would have walked on.

## Failures and rollback

A reload checks everything before it changes anything: the new sources compile, no module outside the batch uses a
definition the batch changes (such a module is reloaded with it), every mismatch is resolved. Only then does it switch,
and run the initialisers of the new variables. If one of them traps, the reload is **rolled back**: modules, variables,
subscriptions, coroutines, the random generator and the game's handles are as they were, the old code running. What
the new initialisers did outside the VM stays done: what they printed, what the host functions they called did.

The same rollback is offered to the game's own calls. `vm.transaction` runs host code whose calls into the VM form one
call: if it throws, the VM's state is put back as it was before it:

```java
boolean tryOut(Runnable action) {
    try {
        vm.transaction(action);
        return true;
    } catch (ScriptTrap trap) {
        log.add("undone: " + trap.getMessage());
        return false;
    }
}
```

A transaction costs a record of each variable and subscription at its start, and a copy of each collection the action
changes, where a plain call would change it in place: it suits a risky operation, such as a mod's command, not every
frame. Java objects the action changed are not undone. Reloads, saves and restores cannot run inside one.

## Disabling a module

A module that misbehaves, such as a mod whose handler keeps trapping, can be switched off without unloading it.
`vm.disableModule(name)` skips its event handlers, pauses its coroutines, and makes every call of its functions trap
with `module disabled`; its variables keep their values and are saved. `vm.enableModule(name)` turns it back on:

```script trap fixture=Quarantine
// module: stall
var days = 0;

on market.opened(day) {
    print("The stall opens on ${day}");
}

coroutine fn crier() {
    while true {
        wait 1.0;
        days += 1;
        print("The crier calls, day ${days}");
    }
}

export fn begin() {
    start crier();
}

export fn haggle() -> i32 {
    return days * 2;
}

// module: town
import stall;

export fn bargain() -> i32 {
    return stall.haggle(); // expect trap: module disabled
}

// The game begins; the market opens on Monday, Tuesday and Wednesday, a second passing after each;
// the stall is disabled on Tuesday, then again before the town bargains:
// expect: The stall opens on Monday
// expect: The crier calls, day 1
// expect: The stall opens on Wednesday
// expect: The crier calls, day 2
```

On Tuesday nothing of the stall ran, and its crier skipped a day: a disabled module's coroutines wait, their deadlines
passing. A disabled module cannot be reloaded: the game enables it first, in the same frame as the reload of its fix.
`vm.cancelCoroutines(name)` ends a module's coroutines instead, for good. The [limits](limits.md) page shows how a game
decides that a module misbehaves.

## Reloading off the game's thread

`vm.reload` compiles on the VM's thread. A game that would rather not pause compiles the batch on another thread with
`engine.compileReload(sources, vm.definitions())`, and installs it with `vm.installReload(modules, migration)` on the
VM's thread. A reload of one module of a realistic game state takes about 2.3 ms in all, as much as a save and a
restore of the state ([milestone 10 benchmarks](../../../../docs/milestones/10-coroutines/benchmarks.md)): fine at
editing pace, not something to do every frame.

The reference has the full rules: [scopes, snippets and modules](../../../../docs/language/11-scopes-snippets-and-modules.md)
and [coroutines](../../../../docs/language/13-coroutines.md).
