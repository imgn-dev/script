### 5.20 Allocation and preparation *(after M10)*

A game calls its scripts every frame, and a frame that allocates feeds the garbage collector, whose pauses a player
sees. This section is what each construct allocates on the JVM's heap, how a host counts what its scripts allocate and
measures what the JVM allocates, and how it moves the one-time work of the first calls (linking, class generation) out
of its frames with `Vm.prepare()`. The rules behind the table are in 4.1 (scalarisation), 4.2 and 4.3 (storages and
what allocates), 5.5 (calls), 5.12 (function values, events, coroutines) and 5.16 (records).

#### 5.20.1 What allocates

The table gives, for each construct, whether running it allocates on the heap, how much, and whether it does so at
each run or once. *Every run* is the steady state of a game's frames, after the first run; *once* is the first run of
an instruction, a VM or a process, which preparation (5.20.4) moves out of the frames where it can. A "no" is a claim
the tests hold: each is asserted by a measurement of warmed-up code in a JVM of its own (`NoAllocationTest`'s
`AllocationProbe` row named in the last column, the fewest bytes of three runs of 100,000 calls under 1 KiB), and
the struct, sum type, `Option`, match and collection rows also by the bytecode of their code, which holds no
allocating instruction (`NoAllocationTest`). A "yes" gives the size or what it is proportional to.

| Construct | Allocates | How much | When | Test row |
|---|---|---|---|---|
| **Calls from the host** | | | | |
| an entry point (`Vm.function`) of `i32`, `f32`, `bool` | no | | every call | `step`, `collections` |
| an entry point of `i64` | no | | every call | `i64Boundary` |
| an entry point passing or returning a `string` | no: a string crosses as its reference | | every call | `texts` |
| an entry point taking a struct as its record | no: the components are read | | every call | `recordEvents` |
| an entry point returning a struct | yes | one record per struct result (16 B and its components) | every call | `crossing` |
| an entry point that converts (a collection, `Option`, enum, map, 5.19) | yes | the Java collections or arrays and the VM's storages, linear in the elements; the first conversion of a shape adds about 250 B for the VM's shape cache | every call; the shape once per VM | `PreparationTest` |
| `vm.call`, `vm.value`, `vm.raise` | yes | boxes, an argument array and an adapter | every call | |
| **Events** | | | | |
| a raise from the host (`Vm.event`), primitive parameters | no | | every raise | `events`, `subscriptions` |
| a raise from the host of an event of a struct | no: the host builds the record, the handlers read it | | every raise | `recordEvents` |
| a raise from a script, primitive parameters | no | | every raise | `events` |
| a raise from a script of an event of a struct | yes | one record per struct argument | every raise | |
| the dispatch to each handler, declared or subscribed | no | | every handler | `events`, `subscriptions` |
| `subscribe`, `cancel` | yes | the entry and a new array of the registry's entries | each | |
| a handler's trap, the trap listener | yes | the `ScriptTrap`: its message and its script stack trace, linear in the frames | each trap | |
| **Coroutines** | | | | |
| `start` | yes | the frame and its slot arrays: 184 B for a few locals | each start | M10 benchmarks |
| a suspension, a resume, `advance`, `advanceTick` | no | | every tick | `ticks` |
| **Collections** (4.2, 4.3) | | | | |
| a literal, `filled` | yes | a storage and its columns at the length | each | |
| growth (`add`, `insert`, a new map key) | yes | the columns of the next capacity, doubled | at each doubling | |
| a write to a shared value (copy on write), a retain of a pinned storage | yes | a storage and its columns | each detach | |
| reads, writes, `length`, `get`, `contains`, iteration, `for var`, a map lookup or an update of a present key, `swapRemove` | no | | every run | `collections` |
| `removeWhere`, `sortBy`, sorts | yes, once | the marks, key scratch and permutation, grown with the capacity | at the first use of a capacity | `members` |
| **Strings** | | | | |
| `==`, `!=`, ordering, `match`, `length`, `contains`, `startsWith`, `endsWith`, `indexOf` | no | | every run | `texts` |
| `+` | yes | the result: a `String` and its bytes | each | |
| interpolation | yes | the result; for three or four parts, one intermediate string per extra part; for five or more, an array of the parts and a builder | each | |
| a text form, `string(x)`, `print` | yes | the string; a collection's also an array of its element texts | each | |
| `substring`, `trim` | yes | the result (`trim` of a string with nothing to trim returns it) | each | |
| **Structs, enums, `Option`, `Result`** | | | | |
| in locals, parameters, results, fields, collections, `match` | no: scalars (4.1) | | every run | `step`, bytecode tests |
| **Function values** | | | | |
| a named function or a capture-free lambda as a value | no: an immortal constant | | every run | `lambdas` |
| a capturing lambda passed to a call | no: a scoped value on the VM's arena | | every run | `lambdas` |
| a capturing lambda stored (a variable, a collection, a subscription) | yes | the value and its capture arrays: 112 B for an `i32` and a list | each | `stored` |
| a call of a function value, a member that takes a function | no | | every call | `lambdas`, `members` |
| **Java** | | | | |
| a struct passed to Java | yes | one record per crossing | each | `crossing` |
| a struct returned by Java | no beyond what Java allocates | | every call | `fromJava` |
| a declared method or field of primitives, `i64`, strings or references; a host function | no | | every call | `i64Boundary`, `step` |
| a host array's elements | no | | every run | `collections`, `i64Boundary` |
| **Variables** | | | | |
| module and global variables in script code | no | | every run | `step`, `hostVariables` |
| `GlobalVariable.getInt`, `setInt`, `getLong`, `setLong`, `getFloat`, `setFloat`, `getBoolean`, `setBoolean` | no | | every call | `hostVariables`, `i64Boundary` |
| `GlobalVariable.get`, `set`; `vm.value` | yes | a box, a record per struct | every call | |
| **Snippets** (5.10) | | | | |
| a call of a snippet handle | no | | every call | `i64Boundary` |
| `vm.evaluate` of a cached text | no | | every call | M9 benchmarks |
| a new snippet, or a handle's call after a redefinition retired a definition it uses | yes | its compilation and installation, classes included | once per text and redefinition | |
| **Host features** | | | | |
| a watched value that did not change | no | | every call | `watchedInt`, `watchedList` |
| a timed engine's call | no | | every call | `timed` |
| a timed engine's call in a VM whose timing is off | no, as in an untimed engine | | every call | `scriptTimingOff` |
| a metered engine's call | no | | every call | `metered` |
| a save, a restore, a reload, an inspection | yes | linear in the state | each | |
| **First runs** | | | | |
| a dynamic constant, a call instruction or a class constant of generated code, before `Vm.prepare()` | yes, no class | about 16 B for a constant, 100 to 1,600 B for a call; up to 250 KB for the first call of a type opened through a lookup | once per instruction | `PreparationTest` |
| the same, after `Vm.prepare()` (or for a snippet, its handle) linked them | no | | | `PreparationTest` |

The rows that allocate at every run follow from what is allocated: a string, a collection's storage, a function value
that outlives its call, a record that crosses to Java, a coroutine's frame, a trap. A frame that keeps to the "no"
rows allocates nothing once it ran once, and a test of the game can assert it (5.20.3).

#### 5.20.2 Counting what scripts allocate

A metered VM charges every allocation point of 4.2 to its allocation budget before it allocates (5.7). The meter keeps
the bytes charged since the VM was made, through every share: the counter left in the running share and two more
`long`s, the bytes charged in the shares run before it (`chargedBefore`) and the counter's value when the share began
(`shareStartBytes`), which `startShare` and `resumeShare` update as they switch the counter, so that the sum is
exact whichever share runs. `Vm.allocatedBytes()` returns `chargedBefore + shareStartBytes - bytes`: an increasing
count, deterministic, the same on every machine, which counts what a call charged whether it returned or trapped, and
the 2,048 bytes of each reported handler trap. It is the budget's model, not the heap's: a record returned to the host,
a trap's exception or the JVM's linking is not charged. In a timed engine the module timings split it per module; it
throws on an unmetered VM, which counts nothing.

An **allocation budget of 0** is accepted: each share has the whole budget (a call from the host, and in a raise or a
tick from the host each module whose handlers or coroutines run), so 0 makes any charge trap `allocation budget
exceeded (limit 0 bytes)`, and a module whose frame must allocate nothing runs under it. The other components must
stay positive: a zero call depth or execution budget would trap every call.

Text forms of numbers (`string(x)`, interpolation, `print`) are charged in a metered VM like every other string: the
emitter calls their metered entry points there.

#### 5.20.3 Measuring the heap

The JVM counts the bytes each thread allocates: `com.sun.management.ThreadMXBean.getCurrentThreadAllocatedBytes()`
(or `getThreadAllocatedBytes(id)`), which HotSpot keeps per thread, cheaply. A host test measures a frame by warming it
up (the JIT compiles it; escape analysis may then remove allocations the interpreter makes), then taking the fewest
bytes of a few runs of many frames: a frame of "no" rows measures 0. The guide's performance page shows such a test,
and `PerformanceExamplesTest` runs it. `NoAllocationTest` measures its rows the same way in a child JVM, whose class
path reads `jdk.management` (the tests' module does not).

#### 5.20.4 Preparation

The first calls through a host's handle do one-time work in the JDK: the first `invokeExact` of a method type links an
invoker, and at the 128th call of a method handle invoked from a non-constant reference the JDK **customizes** it,
compiling a lambda form of its own into a hidden class or two (`java.lang.invoke.MethodHandle.CUSTOMIZE_THRESHOLD`,
127). Without preparation, a handle's first call and its 128th generate classes during the game's frames.

**Handles are prepared as they are made.** `Vm.function` (typed and converting), `Vm.event` and `Vm.snippet` return a
`PreparedProxy`: a `MethodHandleProxies` proxy over the dynamic invoker of a call site of its own, whose target is the
handle. Preparing points the call site at an empty handle of the same type (zero, `false` or `null`, no host entry,
no script code, no metering or timing), calls the proxy 128 times through core reflection, whose own handle for the
interface's method the JDK customizes once per method, then points the call site back. The proxy's handle is then
linked and customized, and the real first call generates no class. Making a handle takes about 0.2 ms and generates a
class or two; a host takes its handles once. An interface of a package not exported to this module cannot be called
reflectively and stays unprepared.

**Module classes are initialised when they are loaded.** A module class has no static initialiser, so initialising it
runs nothing; the handles on its methods are then made without the initialisation barrier a handle on a static method
of an uninitialised class carries, which its first call would replace by allocating.

**`Vm.prepare()`** does the rest, idempotently:

- the ticks' entry (`advance`, `advanceTick`) and the scheduler's resumer, prepared as handles are;
- the snippet handles a redefinition or a reload made stale: each relinks now, from a cache or compiling again; one that
  no longer compiles is left to throw at its next call (`VmSnippets` keeps its slots weakly);
- every instruction of every installed module's classes, linked without running it (below);
- once per process, `HostWarmUp`: the host's paths no script reaches, which `RuntimeWarmUp` leaves out: conversions of
  lists of each scalar kind, nested lists, `Option`s, enums and maps both ways, through `vm.call` and `vm.value`; a
  save, its parsing and a restore; and the guard of a snippet handle (`SwitchPoint.guardWithTest`) of each erased
  result type, called past the 30 calls after which the JDK replaces its counting form by a compiled one. Making a
  converting entry point runs it too.

`PreparationTest` checks, in a JVM of its own, that after `Vm.prepare()` the first call of each kind (an entry point of
primitives, of a record and a converting one, raises with and without a record, a snippet handle, a tick, a function
that links calls and a module variable, and functions whose first call takes a branch no earlier call took, to a
method of a type opened through a lookup and to `math.mulDivRound`) loads no class and allocates no more than its
second call, but the first conversion of a collection's shape, which fills a cache of at most 1 KiB; that the next
1,000 calls load at most a few classes and the 1,000 after them none; and, as a control, that an unprepared proxy's
first call does load classes. `PrepareLinkingTest` checks that `prepare()` runs no script code and no host function,
and that the calls after it return and trap as before, with the same script frames.

**Every instruction is linked ahead.** The JVM links each `invokedynamic` instruction, each dynamic constant, each
`invokeExact` call site and each class and string constant of a class at its first execution, allocating in the heap
(a call site's linkage, the loader's lookup of a class name, an interned string); none of it can be triggered from
outside the class. So the emitter makes every instruction of a generated class reachable without running script code
(`LinkSites`):

- each `invokedynamic` stands alone in a private static method of its own, `$site$n`, shared by the instructions of
  the same call site (bootstrap, name, type and static arguments), which the code calls with `invokestatic` (the JIT
  inlines it); a frame of such a method is no script frame (`ScriptStacks`);
- a public static method `$link` (split in parts `$link$1`… past 60,000 bytes) loads every dynamic constant of the
  class's pool, calls an empty handle of the type of each `invokeExact` the class makes (a dynamic constant of
  `Linkage.emptyHandle`), and calls each `$site$n` with default arguments.

`ScriptClassLoader.link()` runs each class's `$link` once per unit, while every call site the unit links to, a
linkage entry's mutable call site or one of the unit's own, targets an empty handle of its type: the dry calls reach
no host function, no script function and no meter, and the targets are restored however `$link` ends. A host
function, a Java member reached through a lookup, and any call whose linkage entry is not a mutable call site of the
right type link to a mutable call site of the unit's own (`LinkageProvider.ownCallSite`) for that reason; the JIT
binds a mutable call site's target as it binds a constant one's. The loader also resolves each class constant through
`Class.forName` with the unit's loader, and interns each string constant, parsing the class's pool. `Vm.prepare()`
links every installed module; a snippet's unit is linked when a handle is made for it and when `prepare()` relinks it;
the engine's shared units (the event bridge, the adapters) and a global variable's bridge are linked when they are
defined, before any VM can run their code. `$link` and `$site$n` are exempt from metering (`MeteringAudit`): they
charge what the instructions they stand for charged, nothing. The extra methods cost a module class about three pool
entries per call site and `$link`'s code; a call from the host and a host function call cost what they cost before
(`HostFunctionBenchmark` 933 ns both ways, `CallOverheadBenchmark.script` 3.8 ns).

An `invokeExact` on a constant handle would avoid the call sites but not the cost: the JDK customizes a handle invoked
through an exact invoker at its 128th interpreted call, spinning a class per host function during the frames; a call
site's `invokedynamic` is never customized.

**What preparation does not cover.**

- **Customization of what the handles call.** The function behind an entry point, each event handler, a snippet's
  method, a coroutine's resume method and a Java callback's target are invoked through call sites of their own, so the
  JDK customizes each at its own 128th call: one to three classes, once per function, during the frames. No dry call
  can reach them without running them. `-Djava.lang.invoke.MethodHandle.CUSTOMIZE_THRESHOLD=-1` turns customization
  off; it is an internal property of the JDK, not a supported option, and it makes a call from the host about ten times
  slower (3.8 ns to 36 ns), so the engine does not recommend it.
- **The JIT.** Code runs interpreted until the JIT compiles it, as the JVM sees fit; preparation compiles nothing.
- **Later changes.** A module loaded or reloaded after `prepare()`, a handle taken after it, a snippet compiled after
  it: each needs its own preparation (handles prepare themselves; call `prepare()` again for the rest, which links
  the modules installed since).
- **`vm.call`, `vm.value`, `vm.evaluate` of a new text, the console.** They build what they call at each call or
  compile on first use; they are for loading and tools.
