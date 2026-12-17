# Performance

Scripts compile to JVM bytecode, and the JIT compiles that bytecode as it compiles the game's own: script code that
does what Java code does runs about as fast. The costs to plan for are at the edges: calls between the game and its
scripts, compiling, saving and reloading. All figures here come from the project's JMH benchmarks, on one machine
(aarch64, 10 cores, JDK 25), as recorded with each milestone; they compare code paths, and are not promises.

## Calls from the game

A handle from `vm.function` is an instance of a Java interface; the game takes it once, after loading, and calls it
every frame:

```java
Swarm(Vm vm) {
    vm.load(Source.of("swarm.script", script("swarm.script")));
    vm.call("swarm", "spawn", 100);
    update = vm.function("swarm", "update", Update.class);
    vm.prepare();
}

/// Runs the scripts of one frame.
void frame(float dt) {
    update.update(dt);
}
```

where `Update` is a public interface whose method is `void update(float dt)`, and `swarm.script`:

```script
struct Bee {
    x: f32,
    speed: f32,
}

var bees: List<Bee> = [];

export fn spawn(count: i32) {
    for i in 0..count {
        bees.add(Bee { x: 0.0, speed: 1.0 + f32(i) });
    }
}

export fn update(dt: f32) {
    for i in 0..bees.length {
        bees[i].x += bees[i].speed * dt;
    }
}

export fn farthest() -> f32 {
    var best = 0.0;
    for bee in bees {
        best = math.max(best, bee.x);
    }
    return best;
}
```

`vm.prepare()` does ahead of time what the first calls would do in the JDK (see [below](#preparing)). A call through
such a handle costs about 3.8 ns, what a call through any Java interface proxy costs, and passes its
arguments and result unboxed: an `i64` as a `long`, like an `i32` as an `int`, so a typed call, raise or snippet
allocates nothing for its numbers. `vm.call` boxes them, and builds an adapter at each call: it is for set-up and tools,
not for every frame. A cached snippet handle costs about 5 ns, and `vm.evaluate` of a text seen before about 26 ns.

| Operation | Time | Source |
|---|---|---|
| a call through a `vm.function` handle | 3.8 ns | [M9](../../../../docs/milestones/09-tooling-performance/benchmarks.md) |
| a raise to ten script handlers | 50 ns | M9 |
| a cached snippet handle; `vm.evaluate` of a cached text | 4.9 ns; 26 ns | M9 |
| a new snippet: compile, install, first call, in a warm VM | 113 µs on average | M9 |
| the first snippet in a fresh JVM | 1.1 ms | M9 |
| a call of a script function value from Java (a Java lambda: 0.3 ns) | about 6 ns | [M6](../../../../docs/milestones/06-modules-functions-events/benchmarks.md) |
| `vm.inspect()`; `engine.analyze` of a source | 113 µs; 291 µs | M9 |
| a save of a game state of ten modules; its restore, 0.75 ms of which installs the modules | 0.4 ms; 2.1 ms | [M10](../../../../docs/milestones/10-coroutines/benchmarks.md) |
| a reload of one module, compile included | 2.3 ms | M10 |

The game state of the last two rows is the benchmarks' realistic one: 5,000 entities and 3,000 map entries, 200 KB
once saved ([M7](../../../../docs/milestones/07-serialization-hot-reload/benchmarks.md)).

## No allocation per step

A frame whose scripts work on numbers, structs, enums, collections they keep and events allocates nothing on the
JVM's heap once it has run once, so the garbage collector never sees the scripts. What allocates is what makes
something new: a string, a collection created, grown or copied, a lambda kept for later, a coroutine started, a
record handed to Java. The `update` of `swarm.script` above allocates nothing.

| Allocates nothing | Allocates |
|---|---|
| a call through a `vm.function` handle of numbers, `i64` included, strings, or structs passed as records | a struct returned to the game or passed to Java: one record per struct |
| a raise through a `vm.event` handle, with or without records, and each handler it runs | `vm.call`, `vm.value`, `vm.raise`, and handles that convert collections, `Option`s or enums |
| `vm.advance` and `advanceTick`: resuming and suspending coroutines | `start` of a coroutine: its frame, 184 bytes for a few locals |
| struct, enum, `Option` and `Result` values, `match` | a string made by `+`, interpolation, `string(...)` or `print` |
| reading, writing and looping over lists, maps and host arrays; map lookups | a collection created, grown past its capacity, or copied because it is shared |
| comparing strings, `match` on strings, `contains`, `startsWith`, `indexOf` | a lambda that captures variables and is stored or subscribed |
| calling a lambda, passing one to `sortBy` or `find` | `subscribe` and `cancel` |
| calls of Java methods with numbers, strings and objects; host functions | a trap: its exception |
| `GlobalVariable.getInt`, `setFloat` and the other typed accessors | `GlobalVariable.get` and `set`, which box |
| snippet handles; timing, metering and unchanged watches | a new snippet: its compilation |

The [design](../../../../docs/design/05-20-allocation-and-preparation.md#5201-what-allocates) has the full table, with
how much each row allocates; each "nothing" is checked by the project's tests.

### Preparing

The first calls through a handle do one-time work inside the JDK: linking the call, and at the 128th call compiling
code of its own for the handle, which generates classes. Handles from `vm.function`, `vm.event` and `vm.snippet` do it
as they are made, without running anything, so take them once, while the game loads. `vm.prepare()` does the rest: it
prepares `vm.advance` and the resumes of coroutines, relinks snippet handles that a redefinition or a reload made
stale, and runs once per process the game's conversions, saves and restores. Call it after loading, and again after a
reload.

Three things stay with the frames, and none allocates more than once:

- **The first run of each instruction** of script code that calls the game, another module or a snippet's constants
  links it: a few hundred bytes, once, and no class. Run a frame while loading to have the first played frame like the
  others.
- **The 128th call** of each script function called from the game, of each event handler, of each coroutine and of
  each lambda Java calls makes the JDK compile code for it: a class or two, once per function.
- **The JIT** compiles the game's code and the scripts' as it sees fit.

### Checking it in a test

The JVM counts the bytes each thread allocates. A test warms the frame up, so that the JIT compiles it, then keeps the
fewest bytes over a few runs:

```java
var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
// Warm-up: the JIT compiles the frame's code.
for (var frame = 0; frame < 20_000; frame++) {
    swarm.frame(0.016f);
}
var fewest = Long.MAX_VALUE;
for (var run = 0; run < 3; run++) {
    var before = threads.getCurrentThreadAllocatedBytes();
    for (var frame = 0; frame < 1_000; frame++) {
        swarm.frame(0.016f);
    }
    fewest = Math.min(fewest, threads.getCurrentThreadAllocatedBytes() - before);
}
```

where `ThreadMXBean` is `com.sun.management.ThreadMXBean`. For the swarm, `fewest` is 0. The count is per thread, so
other threads of the test, and the garbage collector, do not disturb it.

A metered engine also counts what its scripts allocate in the model of its allocation budget, the same on every
machine: `vm.allocatedBytes()` grows by what each call charged, and a frame that charged nothing leaves it as it was.
A budget of 0 bytes ([limits](limits.md)) makes any charge trap, which a modder's test can use to keep a frame clean.

## Script code against Java code

On the benchmarks that pit a script against the same algorithm in Java, most scripts take 0.5 to 1.4 times Java's
time ([M4](../../../../docs/milestones/04-data-types/benchmarks.md),
[M5](../../../../docs/milestones/05-collections/benchmarks.md), M6):

- **At Java's speed or faster:** `f32` arithmetic, vectors and structs, which are scalars on the stack and never
  allocate; loops over lists of structs and over host arrays (an n-body simulation of 1,000 bodies: 0.98 of Java);
  `match`; calls between modules; dispatch of events; sorting a list by a key (0.64 of `ArrayList.sort` of records);
  sorting numbers (0.99 of `Arrays.sort`).
- **Slower:** `removeWhere` (3.5 times a hand-written compaction), removing from the middle of a list of structs, and
  calling a script lambda from Java (about 6 ns a call, against 0.3 ns for a Java lambda the JIT inlines).

A list of structs stores each field in its own array, so it holds no object per element and the GC never sees it:
a list of 10,000 entities costs no more garbage to update than a Java `float[]`. A map costs about 45 bytes per
entry, where a Java `HashMap<Integer, Integer>` allocates a node and two boxes.

## What costs more

- **Overflow checks** on integer `+`, `-` and `*` cost little on their own (a call through a handle stays at 3.8 ns),
  but keep the JIT from unrolling and vectorising a loop of arithmetic as it would without them: a loop summing a list
  of 1,000 `i32` takes 1.3 times as long, `fib(20)` 1.17 times, and a loop of 1,000 calls of small arithmetic helpers
  3 times. The wrapping forms (`math.wrappingAdd` and the others) cost what Java's operators cost, for a hash or a
  generator that is meant to go round.
- **Metering** makes scripts about 1.2 times slower on average, and adds about 3 ns per call from the game; see
  [limits](limits.md#what-limits-cost). A game that runs only its own scripts leaves it off.
- **Timing** adds about 45 ns per call from the game and 34 ns per event handler: on in development builds, off in
  release ones ([tooling](tooling.md#a-profiler)).
- **Watches** cost about 20 ns per watched value per call from the game, nothing when there are none.
- **Transactions** cost about 1.5 µs, 9 µs with a saved host array, plus a copy of each collection they change
  ([M8](../../../../docs/milestones/08-limits-fault-handling/benchmarks.md)).
- **Snippets** compile on first use: precompile the ones a game knows in advance, off the game's thread
  ([snippets](snippets.md)).
- **Java objects** cross into scripts as references, at the cost of a Java call, and a Java `int`, `long` or `float` as
  itself, with no allocation; records the engine maps as structs are copied field by field at each crossing, which costs
  one allocation when they come back to Java.

## Measuring a game

The game's own profiler sees script code as Java methods of classes named `script.<module>`, with the script's line
numbers. An engine built with `timing(true)` reports the time and calls of each module and entry point, and a
metered one the steps and bytes they spent ([tooling](tooling.md#a-profiler)). The project's JMH benchmarks are in the
module `script-benchmarks`; each milestone's `benchmarks.md` gives the command it ran them with.
