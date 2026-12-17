# Limits

## A metered engine

A mod is code the game did not write. A loop that never ends, a list that grows forever or a recursion without a base
case must not freeze the game or exhaust its memory. A game that runs such scripts builds a **metered** engine and sets
its limits:

```java
static Engine engine() {
    return Engine.builder()
            .metering(true)
            .limits(ResourceLimits.DEFAULT
                    .withExecutionBudget(200_000)
                    .withAllocationBudget(1 << 20)
                    .withMaxCollectionLength(10_000)
                    .withMaxStringLength(10_000)
                    .withMaxVmSize(4 << 20)
                    .withMaxCoroutines(16))
            .declareEvent("turn.ended", ScriptType.I32)
            .build();
}
```

Metering is decided when the engine is built, since it compiles the checks into every script; the limits themselves
are values, which each VM can change with `vm.setLimits`. An engine without metering accepts no limit, and runs its
scripts at full speed.

| [`ResourceLimits`](api:be.imgn.script.ResourceLimits) | Bounds | Trap |
|---|---|---|
| `executionBudget` | the steps of one call: a step is about 256 bytes of straight-line code, or one iteration of a small loop | `execution budget exceeded` |
| `allocationBudget` | the bytes one call allocates for strings, collections, function values and subscriptions | `allocation budget exceeded` |
| `callDepth` | the nesting of calls, in units of 128 bytes of stack; 4,096 by default, which fits a 1 MB thread stack | `call depth exceeded` |
| `maxCollectionLength`, `maxStringLength` | one list, array, map or string | `collection too large`, `string too large` |
| `maxVmSize` | the VM's live script data, at any moment ([`vm.size()`](api:be.imgn.script.Vm)) | `vm size exceeded` |
| `maxSubscriptions`, `maxCoroutines` | the live subscriptions and coroutines one module owns | `too many subscriptions`, `too many coroutines` |

The budgets are per call: each call from the game, each snippet, each raise starts afresh. A million steps is about
0.3 to 1 ms of tight script code. The charges are the same on every machine, so a script passes a limit at the same
place everywhere, which keeps replays and networked games in step.

An allocation budget of 0 lets a call allocate nothing: any string, collection growth or stored lambda traps, which
holds a frame to no allocation. Whatever the budget, `vm.allocatedBytes()` counts the bytes a metered VM charged
since it was made, a count that only grows and is the same on every machine, so a test can check that a frame charged
nothing ([performance](performance.md#no-allocation-per-step)).

## What a script sees

Passing a limit is a trap, whose message gives the limit. Here one mod loops forever when a turn ends:

```script trap fixture=Mods
// module: greedy
on turn.ended(turn) {
    var count = 0;
    while count >= 0 { // expect trap: execution budget exceeded (limit 200000 steps)
        count += 1;
    }
}

// module: fair
on turn.ended(turn) {
    print("Turn ${turn} ends"); // expect: Turn 1 ends
}
```

A raise from the game gives each module's handlers a whole budget of their own, so the greedy mod spent its share
and the fair one still ran. A collection, a string or the VM's size traps **before** the operation that would pass
the limit, so the data stays as it was:

```script trap fixture=Metered
var hoard: List<string> = [];

for i in 0..20000 {
    hoard.add("coin"); // expect trap: collection too large (limit 10000 elements)
}
```

```script trap fixture=Metered
coroutine fn haunt() {
    wait next;
}

for i in 0..17 {
    start haunt(); // expect trap: too many coroutines (limit 16)
}
```

A script cannot catch the trap, nor tell beforehand how much budget is left. As after every trap, what it changed
before stays changed, and the VM stays usable: the next call runs normally.

## Deciding what a mod deserves

The game receives each trap as a [`ScriptTrap`](api:be.imgn.script.ScriptTrap): its `kind()`, its `limit()`, the
module at fault, and for a budget, `budgetOwner()`, the module whose call spent it, when that is not the module whose
code was running, such as a library the greedy mod called. `vm.faultCount(module)` counts each module's traps. This
game disables a module at once when it passes a limit, or at its third trap:

```java
private void judge(ScriptTrap trap) {
    var module = trap.budgetOwner().orElse(trap.moduleName());
    log.add(module + ": " + trap.getMessage());
    if (LIMITS.contains(trap.kind()) || vm.faultCount(module) >= 3) {
        vm.disableModule(module);
        log.add(module + " disabled");
    }
}
```

It judges the traps of event handlers, as the listener of [host events](host-events.md#when-a-handler-traps), and
those of the game's own calls the same way:

```script fixture=Judged
// module: greedy
on turn.ended(turn) {
    var count = 0;
    while count >= 0 {
        count += 1;
    }
}

// module: fair
on turn.ended(turn) {
    print("Turn ${turn} ends");
}

// The game ends three turns; the greedy mod is disabled in the first:
// expect: Turn 1 ends
// expect: Turn 2 ends
// expect: Turn 3 ends
```

A disabled module keeps its state and stays installed; its handlers and coroutines stop, and calls of its functions
trap with `module disabled` ([reloading](reloading.md#disabling-a-module)). Within one raise, a module's handlers stop
after its eighth trap even without a listener, so a mod subscribed a thousand times cannot flood the game with traps.

## Limits for one call

`vm.setLimits` applies from the next call. A game that wants other limits for one call, such as a mod's
installation, sets them before it and back after:

```java
void install(Source mod) {
    var limits = vm.limits();
    vm.setLimits(limits.withExecutionBudget(50_000));
    try {
        vm.load(mod);
    } finally {
        vm.setLimits(limits);
    }
}
```

A mod whose top-level statements pass the budget is not installed. Calls back into the VM from Java during a call,
from a host function or a callback, share the call's budget, so that no script multiplies it. A restore refuses a save
whose modules own more subscriptions or coroutines than the limits allow, before it changes anything.

## What limits cost

Metered code checks the budget at the entry of functions that are recursive or called indirectly, at the head of large
branches, and once per chunk of loop iterations; collections and strings charge their allocations. On the
[milestone 8 benchmarks](../../../../docs/milestones/08-limits-fault-handling/benchmarks.md), metered code took 1.2
times as long as unmetered code across 77 benchmarks (geometric mean), from no measurable cost on loops over vectors
and host arrays to 1.5 times on a `while` that reads a list. The checks cost the same with every limit off, so the cost
is the metering, not the values: a game that runs only its own scripts builds an engine without it.

What metering adds to each construct:

| Construct | Metered cost | Unmetered, metered | Benchmark |
|---|---|---|---|
| a call from the game | +3.0 ns | 3.8 ns, 6.8 ns | `CallOverheadBenchmark.script` |
| a call of a recursive function | +1.7 ns per call | 21.2 µs, 59.2 µs for 21,891 calls | `LimitsBenchmark.scriptFib` |
| a loop iteration | +0.14 ns per iteration | 934 ns, 1,074 ns for 1,000 | `LimitsBenchmark.scriptWhileLocals` |
| an allocation: a capturing lambda stored and called | +16.5 ns | 13.1 ns, 29.5 ns, a call from the game included | `LambdaBenchmark.scriptCreate` |
| `add` of a struct to a local list, growth included | +1.0 ns per `add` | 45.8 µs, 56.1 µs for 10,000 | `ListBenchmark.scriptAddStructs` |
| `add` to a module variable's list | +4.4 ns per `add` | 34 ns, 470 ns for `clear` and 100 adds | `LimitsBenchmark.scriptClearRefill` |
| a map insertion | +7.3 ns per insertion | 7.7 µs, 15.0 µs for 1,000 | `MapBenchmark.scriptInsert` |
| event dispatch | +11.3 ns per handler | 5.1 µs, 16.4 µs for 1,000 empty handlers | `EventBenchmark.scriptDispatchMany` |
| a coroutine resume | +3.9 ns per resume | 26.4 µs, 34.3 µs for 2,000 | `CoroutineBenchmark.tick` |

Measured on 2026-12-17 with the project's JMH benchmarks (JMH 1.37; one fork, five warm-up and five measured
iterations of one second), unmetered then metered (`-Dscript.metered=true`), on the machine of the milestone benchmarks
(aarch64, 10 cores, JDK 25): one run each, so a difference of a few percent is noise.

The reference lists every trap: [runtime errors](../../../../docs/language/15-runtime-errors.md).
