# Coroutines

## A cutscene in straight-line code

A cutscene, a patrol or a quest's dialogue happens over many frames. A coroutine writes it as one function that
**waits**: `wait 2.0;` suspends it, and the game's clock resumes it two seconds later, at the line after the `wait`.
No state machine, no callback:

```script fixture=Clock
coroutine fn say(speaker: string, line: string, seconds: f32) {
    print("[${time}] ${speaker}: ${line}");
    wait seconds;
}

coroutine fn welcome(name: string) {
    wait say("Elder", "Welcome, ${name}.", 2.0);
    wait say("Elder", "Wolves raid our flock every night.", 3.0);
    print("[${time}] The camera returns to ${name}.");
}

start welcome("Oksana");

// expect: [0.0] Elder: Welcome, Oksana.
// expect: [2.0] Elder: Wolves raid our flock every night.
// expect: [5.0] The camera returns to Oksana.
```

On this page, the game [advances the clock](embedding.md#advancing-time) by one second at a time and keeps the global
`time` set to it. A coroutine function is declared with `coroutine fn`, at the top level of a module, and may be
exported. `start f(args)` runs it at once, up to its first `wait`, and returns; the game's clock moves it on from there.
`wait say(...)` starts another coroutine and waits until it has finished, so coroutines compose like function calls.

## The forms of wait

| Statement | Goes on |
|---|---|
| `wait 2.0;` | once the clock has advanced by 2 seconds (an `f32`: `wait 2;` does not compile) |
| `wait 30 ticks;`, `wait 1 tick;` | once 30 ticks, or 1, have run, on a [clock in ticks](#counting-ticks) |
| `wait next;` | at the next tick of the clock |
| `wait until condition;` | as soon as the condition holds, testing it at once and then at each tick |
| `wait handle;` | when the coroutine of that handle has ended |
| `wait f(args);`, `let x = wait f(args);` | when the coroutine started by the call has finished, taking its result |

A coroutine function may return a value, which only `wait f(args)` takes:

```script fixture=Clock
coroutine fn brew(herb: string, seconds: f32) -> string {
    wait seconds;
    return "potion of ${herb}";
}

coroutine fn alchemist() {
    let first = wait brew("sage", 2.0);
    print("[${time}] ${first} ready");
    var count = 1;
    wait until time >= 6.0;
    count += 1;
    print("[${time}] shop opens with ${count} potions");
}

start alchemist();

// expect: [2.0] potion of sage ready
// expect: [6.0] shop opens with 2 potions
```

Local variables and parameters keep their values across a `wait`, whatever their type, collections included. A
collection a coroutine holds is its own: changes other code makes to the original while it waits do not reach it.

## Counting ticks

A game that runs its simulation in fixed steps can give its engine a clock that [counts
ticks](embedding.md#advancing-time) instead of seconds: 60 per second on this example, which runs one tick at a time
and keeps the global `frame` set to the number run. A coroutine there waits a number of ticks, and a wait in seconds
lasts the nearest whole number of ticks, `wait 0.5;` 30 of them:

```script fixture=Frames
coroutine fn torch() {
    print("[${frame}] The torch is lit.");
    wait 0.5;
    print("[${frame}] It flickers.");
    wait 1 tick;
    print("[${frame}] It flares.");
    wait 45 ticks;
    print("[${frame}] It goes out.");
}

start torch();

// expect: [0] The torch is lit.
// expect: [30] It flickers.
// expect: [31] It flares.
// expect: [76] It goes out.
```

Every wait ends on a known tick, the same on every machine and after a save, which suits lockstep multiplayer and
replays. A `ticks` wait compiles only on such an engine; on an engine whose clock counts seconds, it is an error:

```script invalid
coroutine fn torch() {
    wait 45 ticks; // expect error E0315: 'wait ... ticks' needs an engine whose clock counts ticks; this engine's clock counts seconds, so wait for seconds instead
}
```

## Handles and cancelling

`start` returns a handle, of type `Coroutine`. Its `done` tells whether the coroutine has ended, and `cancel()` ends it
at its current `wait`, for good:

```script fixture=Clock
var alarm = false;

coroutine fn patrol(guard: string) {
    while true {
        print("[${time}] ${guard} walks the wall");
        wait 3.0;
    }
}

coroutine fn thief() {
    wait 4.0;
    print("[${time}] A thief climbs the wall!");
    alarm = true;
}

coroutine fn captain(rounds: Coroutine) {
    wait until alarm;
    rounds.cancel();
    print("[${time}] The captain calls the guard back: ${rounds.done}");
}

let rounds = start patrol("Ostap");
start thief();
start captain(rounds);

// expect: [0.0] Ostap walks the wall
// expect: [3.0] Ostap walks the wall
// expect: [4.0] A thief climbs the wall!
// expect: [4.0] The captain calls the guard back: true
```

At each tick, the coroutines ready to go on run in the order they were started, each at most once. Cancelling a
coroutine also cancels the coroutines waiting for it with `wait handle` and the ones it waits for with `wait f(args)`.
A handle can be stored anywhere a value can, in a variable, a struct or a list; copies refer to the same coroutine.

## Where wait is allowed

`wait` is a statement of a `coroutine fn` body: in its blocks, `if`s, `match` arms, `while` loops and `for` loops at
any depth. It is not allowed in an ordinary function, a lambda, an event handler or top-level code, which run to their
end in one go, nor inside a `for var` loop, whose element could move while the coroutine waits:

```script invalid
fn openGate() {
    print("The gate creaks.");
    wait 1.0; // expect error E0313: 'wait' is only allowed in a coroutine fn
}
```

A handler or an ordinary function that needs to wait starts a coroutine instead: `start` is allowed anywhere.

## Traps, saves and reloads

A trap in a coroutine ends that coroutine, and the ones waiting for it; the other coroutines of the tick still run, and
the game is told of the trap at the end of the tick:

```script trap fixture=Clock
var guards = 0;

coroutine fn shareRations(rations: i32) {
    wait 1.0;
    print("${rations / guards} rations each"); // expect trap: integer division by zero
}

coroutine fn sing() {
    wait 1.0;
    print("[${time}] The bard sings on."); // expect: [1.0] The bard sings on.
}

start shareRations(12);
start sing();
```

Coroutines are state, like module variables: a [saved game](saving.md) holds each one where it waits, with its
variables, and a restored game resumes them at the same ticks. When a [reload](reloading.md#coroutines-across-a-reload)
or a restore brings a new version of a coroutine function whose body changed, the coroutines running the old one cannot
go on in the middle of new code: the game either cancels them or restarts them from the top of the new body, with their
original arguments. Unchanged coroutine functions go on where they stopped.

The reference has the full rules: [coroutines](../../../../docs/language/13-coroutines.md).
