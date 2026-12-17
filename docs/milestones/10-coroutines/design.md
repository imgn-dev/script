# Milestone 10: Coroutines — design

**Scope** (brief, milestone 10): the state-machine transformation, waiting and resuming under host control, and
suspended coroutines in saved state. Requirements are the brief's sections "Coroutines", "Serialization" (every
suspended coroutine is saved; determinism across the boundary; one mechanism for schema evolution and hot reload;
validated, bounded input), "Runtime errors and resource limits" and "Tooling and observability". The plan of record is
language 13 and 5.8, design 5.12 (last paragraph), 5.13.3 (`COROUTINES`, FMT9), 5.13.17, and the M10 notes of the
milestone 5 to 9 designs; section 13 lists what this design changes in it and why.

The milestone is lean on purpose: a coroutine is built from what exists. Its frame is laid out and saved like a
lambda's captures (`CaptureLayout`, `CaptureScalars`); its function is an ordinary function identity whose slot is
rebound and retargeted by M7's binding; the tick is a dispatch of M8 whose handlers are the ready coroutines; the
handle is an identity reference like `Subscription`; time per module, inspection and watches are M9's. **No generated
code of a function without `start` or `wait` changes**, so the committed digests of unmetered classes stay as they are.

## 1. Decisions in brief

| #   | Decision | Section |
|-----|----------|---------|
| C1  | `coroutine fn name(params) [-> T] { ... }`, top level of a module, exportable; not a value. | 2.1 |
| C2  | `start f(args)` is an expression of type `Coroutine`; it runs `f` **at once**, up to its first suspension or its end. | 2.2 |
| C3  | Five suspension forms: `wait seconds;`, `wait next;`, `wait until condition;`, `wait handle;`, `wait f(args);` (and `let x = wait f(args);`, `x = wait f(args);`). | 2.3 |
| C4  | `wait` is a statement of a coroutine body only, never inside an expression, a lambda, a `for var` body or any other function; each wrong place has a diagnostic. | 2.4 |
| C5  | `Coroutine` is an identity handle (like `Subscription`): stored, passed, captured, held in collections; no `==`; members `done` and `cancel()`. Results flow only through `wait f(args)`. | 2.5 |
| C6  | Time is the VM's: the host calls `vm.advance(seconds)` once per frame; one **tick** resumes every ready coroutine once, in start order. No wall clock. | 3 |
| C7  | A coroutine that ends without finishing (cancelled, trapped) cancels its waiters; a waiter cancelled cancels the child it started with `wait f(args)`; an ended frame keeps nothing but an owned child's untaken result. | 3.3 |
| C8  | The transformation **spills and reloads**: between suspensions locals live in JVM slots as today; a `wait` moves the in-scope frame variables into the frame and returns; the resume method's `tableswitch` reloads them and jumps back in. | 4 |
| C9  | Frame variables are **logical** variables (named and the hidden ones of enclosing statements), laid out and saved like a lambda's logical captures, so the reader validates them with M7's sequence reader. | 4.2, 6 |
| C10 | Save format version 2: `COROUTINES` holds the frames, referenced by index; a coroutine function's schema entry carries its body fingerprint, its frame variables and each state's live set. | 6 |
| C11 | Changed code: a suspended coroutine whose function is gone or whose fingerprint differs is a new `Mismatch.CoroutineChanged`, accepting `cancel` and `reset` (restart with its saved arguments). | 6.4 |
| C12 | Limits: each resume is accounted as a handler of a dispatch (M8 shares, fault counts, M9 time); `maxCoroutines` caps the live coroutines a module starts; shares are the starting module's; frames count in the VM size. | 7 |
| C13 | A transaction journals each frame before its first change and drops coroutines started inside it on rollback. | 7.4 |

## 2. Language

### 2.1 Declaring

```
coroutine fn openingScene(hero: Npc) {
    say(hero, "Where am I?");
    wait 2.0;
    let answer = wait ask(hero, "Help me?", ["Yes", "No"]);
    match answer {
        0 => { say(hero, "Thank you."); wait until questFlags.villageFound; }
        _ => say(hero, "Then go."),
    }
}

coroutine fn ask(hero: Npc, line: string, choices: List<string>) -> i32 {
    showChoices(hero, line, choices);       // a host function
    wait until dialogue.choice >= 0;        // a host variable the UI sets
    return dialogue.choice;
}
```

`coroutine-declaration = [ "export" ] , "coroutine" , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ]
, block ;` at the top level of a module. Parameters and result follow 5.3 (structs, sum types, collections, function
types, Java types; the result may be any type a function returns). A coroutine function is not a value: naming it
other than in `start f(...)` or `wait f(...)` is a compile error (E0311 `'ask' is a coroutine: start it with 'start
ask(...)' or wait for it with 'wait ask(...)'`), and so is calling it plainly. It can be exported and imported like a
function (6.3, cross-module starts link like cross-module calls); it cannot be published into the global scope
(`publish` of a coroutine is E0311 too), which keeps snippets and host bindings free of them. A body that never
suspends is legal (it runs to its end inside `start`).

### 2.2 Starting

`start f(args)` evaluates the arguments left to right, creates the coroutine and **runs its body at once**, in the
caller's call, until its first suspension or its end; then it yields the handle. `start` is an expression of type
`Coroutine`, allowed wherever an expression is, in any function, handler, lambda, operator definition, module
initialiser, snippet or console line, and it satisfies the statement rule (`start intro();`), as a call does. Running
at once is what dialogue and cutscene code expects (the first line appears in the frame the scene was started), and it
makes `wait f(args)` behave exactly like a call when `f` does not suspend.

### 2.3 Suspending

| Form | Type rule | Resumes |
|------|-----------|---------|
| `wait seconds;` | `seconds: f32` | at the first tick whose clock reaches the deadline (`clock + seconds`, in `double`); `0.0`, a negative value and NaN are `wait next`; `+∞` never resumes (only a cancel ends it) |
| `wait next;` | — | at the next tick |
| `wait until condition;` | `condition: bool` | tested at once: no suspension if `true`; otherwise tested again at each tick, resuming when `true` |
| `wait handle;` | `handle: Coroutine` | when that coroutine ends (at once if it has ended); cancelled with it if it ends without finishing (3.3); a coroutine waiting for its own handle traps `invalid argument` (`a coroutine cannot wait for itself`) |
| `wait f(args);` | `f` a coroutine function | starts `f` as `start` does and waits for it as above; the child is **owned** by the waiter |
| `let x = wait f(args);`, `var x = ...`, `x = wait f(args);` | `f`'s result type | as above, then delivers `f`'s result; `x` in the assignment form is a `var` local |

A cycle of joins (A waits for B, B for A) is legal and waits until one of them is cancelled; nothing detects it, and
the save accepts it (6.3). The assignment form takes only a `var` local: any other place (`xs[i].f = wait f();`), and
a compound assignment (`x += wait f();`), is E0313 (`the result of 'wait' can only be assigned to a local variable`),
since the place's indices would be evaluated before a suspension. `wait 2;` is E0312 with the hint `write 2.0`: the
language has no implicit conversion, not even of literals (4.3).

`next` and `until` are contextual words after `wait` (3.2 keeps its list): `wait next;` is the tick form when `next`
is followed by `;`, so a local named `next` is waited on as `wait (next);`. `wait until c;` is lowered to `while !c {
wait next; }`, so it needs no machinery of its own and its condition can read the coroutine's locals.
A `wait` of the result form whose `f` returns `()`, and a `wait f(args);` statement discarding a non-unit result, are
legal (the result is released). `wait` on an expression of another type is E0312 (`cannot wait on a value of type
'i32'; wait takes seconds (f32), a Coroutine, or a coroutine call`).

### 2.4 Where suspension is allowed

A `wait` is a **statement of a coroutine body**: it may appear in the body's blocks, at any depth, inside `if` and
`else` branches, `while` and `for` bodies, the arms of a `match` or `if let` used as a statement, and nested blocks
used as statements. Everywhere else it is a compile error, each with its own message under E0313:

| Place | Message |
|-------|---------|
| an ordinary function, operator definition, handler, module initialiser | `'wait' is only allowed in a coroutine fn` |
| a lambda (even inside a coroutine) | `'wait' is not allowed in a lambda` |
| a snippet or console line | `'wait' is not allowed in a snippet` |
| inside an expression: a block, `if` or `match` used as a value, an operand, an argument, a condition | `'wait' cannot be part of an expression` |
| the body of a `for var` loop | `'wait' is not allowed in a 'for var' loop: its alias cannot outlive the suspension` |

The last two rules are what make the transformation simple and safe (4.4): at every suspension the operand stack is
empty, no pin, loan or protection of the coroutine's call is on the pin stack, and no alias exists. A `for` loop
without `var` may suspend: it iterates the value the collection had when it began (language 9.4 already says so),
held by the coroutine (4.4). `break`, `continue` and `return` work across suspensions as usual.

### 2.5 The handle

`Coroutine` (predeclared since M0, E0237 until now) is the handle type. It has no type parameter: results flow only
through `wait f(args)`, whose child no one else can see, so a result is delivered exactly once (4.6). A handle can be
held in variables, fields, collections, captures, parameters and results like a `Subscription`; it has no `==`
(language 6.3 already says so), no text form beyond `<coroutine quests.ask>` (6.10), and no `ScriptType` (it does not
cross to Java). Members:

- `c.done: bool`: `true` once the coroutine has ended: finished, cancelled or trapped.
- `c.cancel()`: ends it if it has not ended (a no-op otherwise); a suspended coroutine's frame variables are released
  at once. A **running** coroutine (itself, through a handle it was given, or one further down the JVM stack, such as
  a child a tick is resuming while a handler it raised cancels its owner) is never released under its own feet:
  cancelling it, directly or by a cascade, only sets its cancellation flag, and it ends at its next suspension or
  return, which the resume method's suspension and the runtime test.

`done` is a property read, `cancel()` a call (it satisfies the statement rule). Both work in any code.

## 3. Host control and scheduling

### 3.1 Java API

```java
// Vm
/// Advances the VM's clock by `seconds` and runs one tick: every ready coroutine is resumed once, in start order.
/// After every ready coroutine ran, throws the first trap a coroutine ended with, the later ones suppressed
/// ([Throwable#getSuppressed()]), as a host raise without a listener does.
/// @throws IllegalArgumentException if `seconds` is negative or not finite
/// @throws IllegalStateException during a tick, or while a save, restore or reload holds the VM
public void advance(float seconds);

/// Cancels every coroutine `module` started or whose function it defines, and returns how many it cancelled.
public int cancelCoroutines(String module);

// Inspection: a fourth component, `List<Coroutine> coroutines`, in start order
public record Coroutine(String function, String module, String state, String location) {}
// function "quests.ask", state "waiting 1.25 s" | "waiting for the next tick" | "waiting until a condition"
// | "waiting for quests.ask", location "quests.script:12" (the line of its wait)

// Mismatch: a new record (6.4)
record CoroutineChanged(String coroutine, String reason) implements Mismatch {}

// ResourceLimits: a new component and its wither (7.2)
int maxCoroutines;  public ResourceLimits withMaxCoroutines(int coroutines);

// TrapKind: TOO_MANY_COROUTINES("too many coroutines")
```

Hosts start coroutines through script code: an exported function that starts them, an event handler, or a console
line in the module's scope (`vm.console("quests", "start intro(hero)")`): a global snippet sees no module's exports
and coroutine functions cannot be published (2.1), so it cannot name one. `vm.function` and `vm.call` refuse a coroutine function with an
`IllegalArgumentException` (`function 'ask' is a coroutine: start it from script code`). "Resume by event" is
script-side: a handler sets a flag that `wait until` reads, or starts a coroutine; "resume by condition" is `wait
until` over host variables the host writes. Nothing else is needed for dialogue (the UI writes `dialogue.choice`),
cutscenes (time) and quests (flags and events). The price is polling: each tick, each `wait until` resumes, reloads
and spills its live set and spends budget on its condition (about a call's cost per waiting coroutine); an event raised
in the middle of a frame is seen at the next tick, never in the raise.

### 3.2 The clock and the tick

The scheduler (`internal.runtime.support.Scheduler`, one per VM, a linkage entry like the `PinStack`) holds the
**clock** (a `double` of seconds, from 0), the **tick** number (a `long`), and the live coroutines in **start order**
(an array list; a start appends). `advance(seconds)` is one host entry (timed, metered, followed by delivery of watch
notifications, as every host entry): it adds `seconds` to the clock (`double` arithmetic is exact the same on every
JVM, 5.14), increments the tick, then walks the entries that were live when the tick began, by index, resuming each
that is **ready**:

- `wait next` and `wait until` (its loop's `wait next`): suspended at an earlier tick;
- `wait seconds`: suspended at an earlier tick and `deadline <= clock`, the deadline `clock + seconds` computed at the
  suspension in `double`;
- joins (`wait handle`, `wait f(args)`): resumed by their awaited coroutine's end (3.3), not by the tick, except a
  **satisfied join**: one whose awaited coroutine finished while the waiter's module was disabled, which the first
  tick after the module is enabled resumes.

The **tick** resumes each coroutine at most once, since every suspension records its tick and the walk resumes only
those suspended at an earlier one: a coroutine started or resumed during a tick waits for the next tick whatever it
waits on. An end's cascade may resume a waiter again in the same tick, once per coroutine it waits for and that ends
(each resume follows a suspension on a new join), so a coroutine runs at most `1 + j` times in a tick, `j` the joins it
completes in that tick, all within the tick's budget. A coroutine is **held** while its function's module or its
starting module (7.2) is disabled, or blocked in this tick (its share spent, 7.1): ticks skip it and it keeps waiting
(deadlines pass; it resumes at the first tick it is no longer held). At the end of the tick the list is compacted in
place, dropping ended coroutines, so it stays in start order. All of this is state (clock, tick, order, each frame's
wait), saved (6), so a restored VM continues tick for tick like one never saved.

`advance` during a tick (a host function calling it back) throws `IllegalStateException`; inside a transaction's action
it is allowed and rolled back with it (7.4).

### 3.3 Ends, joins and cancellation

A coroutine **ends** in one of three ways: it **finishes** (its body returns), it is **cancelled**, or it **traps**.
When it ends, its frame variables are released, its slot of the per-module count is freed (7.2), and its **waiters**
(in their start order, 6.1) are handled at once, before the scheduler goes on: if it finished, each waiter is
resumed (a joined child's result is then delivered, 4.6), or marked a satisfied join if it is held (3.2), so a
blocked module's waiter is not resumed only to trap on its spent share; otherwise each waiter is cancelled, like a
caller whose callee faulted. A waiter cancelled cancels the child it **owns** (the one its pending `wait f(args)`
started). An end skips waiters that have ended already. Both cascades use an explicit work list, never recursion, so a
chain of thousands of joins cannot overflow the stack. Waiters resumed by an end run in that end's call (the tick's,
or the call that cancelled), each accounted to its own module (7.1).

- **Waiters.** A join appends the waiter. A cancelled waiter is marked, and the awaited frame purges marked waiters
  when its list doubles since the last purge; an end first drops its marked waiters, then sorts the live ones by start
  sequence (stable, `k log k` for `k` live waiters) and charges only that sort as work. Purging and dropping are
  uncharged, so the charges depend only on live waiters, which the save keeps: a restored VM charges the same. The purge so the list holds at most twice the live waiters,
  each a live coroutine that `maxCoroutines` and the VM size already count: no mod can grow it by cancelling.
- **An ended frame keeps nothing** but its function, its status and, only for an owned child that finished with a
  non-unit result its owner has not taken yet, that result (status 2 in the save). Every end, however it ends and
  however a throwable leaves the scheduler afterwards, clears its waiters, awaited and child references and its slot
  arrays by construction: the end takes its live waiters and its owned child from the frame first, swaps its slot
  arrays for empty ones the scheduler shares, and only then releases what the frame held; the waiters and the child
  it took go to the scheduler's work lists, never back to the frame. A non-owned coroutine's result is released when
  it finishes, since no one can take it, and an owned child whose owner ended no longer keeps it. A held result's
  scalars stay in the VM size until the owner takes or releases them (7.2). The handle drops the ended frame, keeping it
  only while it holds a result its owner can take (4.1), so a handle to an ended coroutine is a constant object of 24
  bytes of heap with compressed references: the VM size does not count it apart, the 8 bytes of each place that holds
  a handle standing for it (14).
- **Errors.** A JVM `Error` that leaves a resume, a `start` or a tick's walk (out of memory, or a stack overflow the
  host entry turns into `call depth exceeded`) still ends the frame as trapped: the scheduler marks it in a `finally`
  and restores the tick's state (the walk's position, the compaction, its dispatch record), so no frame stays
  "running"; its JVM locals' counts are lost, which the host entry's dirty flag and the recount already handle (design
  4.3, "Traps and errors"). An `Error` that leaves a tick drops its list of finished
  coroutines: their waiters keep satisfied joins, which the next tick resumes. One that leaves a cascade keeps the
  list of coroutines to cancel, which the repair below runs. A waiter that an `Error` in the middle of an end keeps
  from either list still joins a frame that ended, which the next tick resumes, as a satisfied join, if it finished,
  and otherwise treats as cancelled (it is a waiter whose callee faulted), the save keeping the distinction (status 3,
  6.1); an owned child kept from the list the same way runs on unowned, its result dropped when it finishes.
  **An end that began is completed.** It is the scheduler's pending end from its start, before its first hook point;
  its first step marks the coroutine ended; taking its waiters and child, releasing its frame and freeing its count
  and VM size (once, while it is the scheduler's pending end) follow, each skipped by a second run once done. A
  throwable inside the steps runs them once more before it goes on; if that fails too, the end stays pending. The
  recount that follows a non-ordinary throwable at the next outermost host entry first **repairs** the coroutines: it
  completes a pending end, ends as trapped a coroutine whose start a throwable left neither ended nor listed (a stack
  of first runs records the starts that run: a start leaves it when it returns, or when a throwable leaves it and its
  coroutine ended or its end is pending, so an ordinary trap of a first run leaves nothing there) and a listed
  coroutine found running, each taken off the stack only once its end returned, the stack emptied only once every one
  is ended, runs the cancellations left queued, then rebuilds the per-module counts from the live coroutines
  (O(live)), before the walk rebuilds holders and the VM size. A throwable inside the repair leaves its remaining work
  for the repair at the next host entry. So between calls no coroutine runs, no end is pending, the stack of first
  runs is empty, and every join references its coroutine (`VmInvariants`). A throwable that cuts short the undoing of
  a failed installation leaves the VM unusable, as a failed rollback does. Nothing else the scheduler keeps drifts:
  the next sequence number only grows (gaps are harmless, a restore renumbers), the tick's queue, the flags and the
  dispatch record are reset in `finally` blocks, the repair runs the cancellation list, and a journal's marks are
  numbered per journal.

A trap inside a coroutine ends that coroutine only: in a tick it is reported as a handler's trap is (fault count of the
trapping code's module, M8's trap policy and blocking, the first trap thrown by `advance` at the end); inside `start`
(the coroutine's first run) it propagates to the caller as a trap of a call does, the coroutine having ended.

## 4. The transformation

### 4.1 Two methods per coroutine function

A coroutine function `f(p1, p2) -> T` of module `m` compiles to two static methods of the module's class:

- **`f$start`**, the **start method**, `(CoroutineStarter, P...) CoroutineHandle`, `P...` the parameters' scalarised
  types, public when `f` is exported (plan amendment 1). It is what script code calls for `start f(...)` and `wait
  f(...)`: directly in its own module, and through the script call site of an exported function from another module
  (M6), so imports and cross-module call sites treat it unchanged. It has **no slot** of its own (plan amendment 2):
  no function value of it is ever made (C1). Its first argument is the `CoroutineStarter` of the module whose code
  runs `start` (a linkage entry carrying the scheduler and that module's index, 7.2). Its body:
  `starter.create(resumeSlot)` (the resume slot a linkage entry; it allocates the frame, charges it, checks the
  module's cap), writes the parameters into the frame, **retaining** each counted one (a scoped function value or a
  pinned storage copied, as any store does: R1, F11 rule 5), and calls `starter.start(frame)`, which runs the resume
  method once and, if it suspended, appends the frame to the list and only then gives it its **start sequence
  number**, so list order and sequence order are equal by construction (a coroutine started by another before that
  one first suspends is numbered before it); it returns the frame's **handle**, which the script keeps.
- **`f$$resume`**, the **resume method**, `(CoroutineFrame) int`, the state machine: it returns `SUSPENDED` or
  `FINISHED`. Its slot is the **resume slot**, identity `m.f` of schema kind 4 (6.1), the identity saved frames name
  and M9 times. Its `SlotTarget` is built by the named-method factory, which wraps a method that does not take the
  function value: the target is `(FunctionValue, CoroutineFrame) int`, the shape every slot has, so `retire` (built
  from `target().type()`) and binding need no new case. The resume method is never exported or called through a call
  site; `ReloadSwitch` retargets the resume slot like any slot of the module, and the scheduler calls
  `slot.target().invokeExact((FunctionValue) null, frame)`.

An exported coroutine function gets **no host bridge** (`HostBridges.isBridged` returns `false` for it): its start
method returns a `CoroutineHandle`, which has no `ScriptType`, and hosts do not start coroutines directly (3.1).

`CoroutineFrame` (`internal.runtime.support`, allowlisted methods only) holds: its slot; an `int[]`, a `float[]` and an
`Object[]` of frame variables, laid out by a `CaptureLayout` (each allocated only when non-empty, as a function value's
captures); the **state index**; the wait (kind, deadline or awaited frame, suspension tick, owned child); the status
(running, suspended, finished, cancelled, trapped), the cancellation flag; the **starting module**'s index (the
module of the code that ran `start`, 7.2); the waiters (an array, usually empty); the
result scalars (three small arrays laid out by the result type's layout, allocated only for a non-unit result); and its
start sequence number (given when it joins the list, 4.1). It is the coroutine's **run state**, which the resume method works on directly; the script's `Coroutine` handle is a
separate object, a `CoroutineHandle` (`internal.runtime.support`, allowlisted methods only), which the frame makes
with itself and keeps in step: the resume slot, which names the function for inspection and saves, how the coroutine
ended, and the frame. Neither is a `Counted` object: a handle is an identity reference with no count, and a frame
can reach itself (its local holds its own handle), which counting forbids (4.3, "no counted object reaches itself").
Its frame variables are counted references while it is suspended (4.3). At its end the handle drops the frame,
unless it holds a result its owner can take, and then drops it once the owner took or released the result; a
rollback that undoes the end gives it back (7.4). So an ended handle is 24 bytes of heap, two references and an
`int`, which the 8 bytes of each place that holds it stand for in the VM size (3.3, 14). A restore rebuilds a
coroutine the save names no function of (statuses 0 and 3, 6.1) as a handle alone, without a frame.

### 4.2 Frame variables

The **frame variables** of a coroutine function are the logical variables that are **live** at some `wait`: its
parameters (always, so that state 0 and `reset` find them), the `let` and `var` locals, loop variables and pattern
bindings of enclosing blocks, and the hidden variables of enclosing statements that live across their bodies: a range
`for`'s end, a suspending collection `for`'s held collection and index (4.4), and the capture snapshots of a direct
lambda (`LambdaLowering.releasesOfDirect`) whose call spans a `wait`. A variable is live at a `wait` when it is in
scope there and, for a counted one, R5 has not released it before it (`LastMentions`: its last mention in its block
is at or after the statement holding the `wait`, a loop counting as one statement). **Parameters are the exception**:
in a coroutine, R5 never releases them before the body's end, so they are in every live set, which `reset` (6.4)
needs; they are released at the end like any owned local. Both facts are syntactic, so
the live sets are fixed at compile time and fingerprinted (6.2); a released counted local, whose JVM slot is `null`,
is never spilled. Each has a name (a hidden one
`$end#2`, with the ordinal of its loop) and a script type, before scalarisation, so a struct local is one frame
variable whose scalars are `position$x`, `position$y` in the `CaptureLayout`, named exactly as a lambda's captures are.
That is what makes a frame saveable with M7's machinery (6).

`CoroutineFrames` (new, `internal.lowering`), driven by the `Lowerer` while it lowers a coroutine body, keeps a stack of
the frame variables declared by the statement blocks around the current statement, and gives each `wait` a **state
index** (1, 2, ... in source order) and a snapshot of that stack: its **live set**. The lowered `wait` is a new node
`BoundStatement.Suspend(stateIndex, liveSet, wait)`. The frame layout is the union of all live sets, each variable one
slot range for the whole function (no slot sharing: simpler, and frames are small). Scalar expansion gives each frame
variable's scalars (`ScalarExpansion.scalarsOf`), so the emitter finds every scalar's JVM local and frame slot.

### 4.3 Emitted code

```
static int f$$resume(CoroutineFrame frame) {
    <pool slots initialised to null, as today>
    switch (frame.state()) {               // tableswitch 0..n, a bad state: impossible (6.3 validates)
        case 0: reload parameters; goto BODY;
        case k: reload live set k; reset chunk counters; goto RESUME_k;
    }
  BODY:
    ... body, compiled as an ordinary function body ...
    // wait k (the forms of 2.3 emit their condition test or child start first):
    frame.suspend(k, waitKind, operand);    // records the wait; checks the cancellation flag
    spill live set k into the frame (counted scalars moved: the JVM local is not released);
    return SUSPENDED;
  RESUME_k:
    ... (the rest of the body) ...
    // return e: store e's scalars into the frame's result; release as today; return FINISHED
}
```

- **Ownership.** Every counted frame variable **owns** its count, so that a move is always sound: parameters, which
  a function borrows, are retained by the start method (4.1) and reloaded into owned pool locals of the resume method,
  which the cleanup handler releases like any owned local and the body's end releases (never earlier, 4.2); a
  suspending loop copies **every** scalar of its element (and key) into the element variable, not only those the body
  reads as `CollectionLoops.lowerBody` does today, since a spill writes every scalar of a live variable, and retains
  its counted ones per iteration (as a live loop's are, design 4.3), released at the iteration's end; pattern bindings
  already retain what they bind. While the coroutine runs, its JVM locals own their counts, exactly as in a function; at a `wait` the
  live counted scalars are **moved** into the frame (no retain, no release), and a reload moves them back and nulls the
  frame's slots. So a suspended frame's slots are counted references (a new kind, beside cells and captures, 4.3 of the
  design), and a running frame holds none. The cleanup handler of a trap is today's: it releases the JVM locals; the
  frame then ends (3.3) and releases what it holds (nothing but its result arrays). Cancelling a suspended frame
  releases its slots and held result through the release chain function values use: a new package-private helper,
  `Counted.releaseAll(Object[] held)`, starts that chain from an array of references with `Counted.dropHeld`, so
  nested data never recurses (`releaseContents` takes a `Counted`, which a frame is not).
- **Stack maps.** `RESUME_k` is reached only from its `case`, which has loaded exactly the live set; the pool slots are
  initialised before the switch, as the cleanup handler's range requires. The Class-File API computes the frames; the
  live set covers every variable in scope and not yet released, and a released counted local's pool slot is reset to
  `null` by the prologue as R5 left it, so no read after `RESUME_k` meets an unset slot. Variables only in scope
  between suspensions keep their JVM slots and cost nothing.
- **Liveness** (4.2): a non-counted variable in scope is saved even if never read again; this keeps live sets
  syntactic and matches what a debugger shows.
- **Checks.** In builds with the borrow checker (`CompilerSettings.borrowChecks`), each suspension asserts that the
  pin stack's depth equals its depth at the resume method's entry (design 4.3: nothing of the call is pinned or lent).
- **Chunk counters** (M8 EB2) are not frame variables: each `case` resets the counters of its enclosing metered loops
  to 1, so saves stay independent of metering (M8 MS6).
- **Lines and names.** The switch carries the line of the declaration; each reload block the line of its `wait`. The
  `LocalVariableTable` is unchanged: every variable keeps its JVM slot and range, reloaded on resume, so a debugger shows
  the coroutine's locals by name after a resume as before it: at a breakpoint after a `wait`, the JDI probe of
  `DebuggerTest` lists the parameters and locals (`hero`, `greeting`, `line`) and not the frame object. Stepping
  over a `wait` leaves the method, as a return does; this is documented in 5.3's Debugging section.
- **Code size.** A suspension costs about 6 bytes per live scalar twice (spill and reload) plus 20; `CodeSizeEstimate`
  counts it, and a resume method over the JVM's limit is reported by the existing module size check (E0209, `ModuleSizeCheck`).
- **Handles.** Generated code works on the frame, which the resume method receives and the start method creates;
  it meets a handle only as a value: what `starter.start(frame)` returns, what `c.done` and `c.cancel()` read, and
  what `frame.join(k, handle, owned)` takes. So the separate handle adds no indirection to a resume, a spill or a
  reload, only one 24-byte object per `start` (14).
- **Calls.** Calls inside a coroutine are ordinary calls; struct results come back through the return registers as
  today, since nothing runs between a call and its register reads (4.1's rule): a `wait` is never inside a call.

### 4.4 Collections, pins, loans and loops across a suspension

Pins, loans and protections never outlive a call from the host (design 4.3), and a resumed coroutine runs in another
call. So, decided from the syntax at compile time:

- `for var` with a `wait` in its body: E0313 (2.4).
- A `for` loop without `var` over a collection whose body contains a `wait` (a **suspending loop**) takes no pin-stack
  entry: it holds the collection in an owned hidden variable, a frame variable, with a **retain** (a copy if pinned), so
  that no change by anyone reaches it (a change through another holder detaches its own copy): it iterates a snapshot,
  as 9.4 promises. Its index is a frame variable too; its header reads the length and the element from the held storage
  at each iteration, never from hoisted columns, so nothing else needs to survive a suspension. A hostile save cannot
  make it read out of bounds: the header compares the index with the held storage's length, and the reader checks
  `0 <= index <= length` (6.3). Its element variable copies every scalar and is retained per iteration (4.3,
  Ownership). A map loop holds its map by a retain too, never a copy (a copy would cost a metered VM an allocation a
  restored run, whose maps have no removed entries, would not pay), and iterates entries by entry index, which counts
  removed entries while the save writes only live ones (`ObjectContents.liveEntries`): so the **writer translates** the
  loop's entry index into its ordinal among the live entries (the live entries before it, charged as save work), which
  is the same entry's index in the restored map. The frame variable carries its role in the schema (6.1).
- A `wait` is never inside an operation, so no protection or loan is live at a suspension; `wait f(args)` evaluates its
  arguments into the child before suspending (each a store: retained, a scoped function value copied, as M6 F11 rule 6
  says), so it needs no protection either.
- M5's stale-handle rules are untouched: an alias never spans a suspension; an element is named afresh after one.

### 4.5 What each form emits

`wait seconds` evaluates its operand, then `frame.suspendFor(k, seconds)`. `wait next` is `frame.suspendNext(k)`.
`wait until c` is lowered before emission into a loop of `wait next` (2.3). `wait h` emits `if (!frame.join(k, h))`
around the suspension: `join` traps `invalid argument` when `h` is this frame, and returns `true` when `h` has ended
(finished: continue; otherwise it flags this frame cancelled and the emitted code returns `SUSPENDED`, after which
the scheduler ends the flagged frame as cancelled, plan amendment 26). `wait f(args)` calls the start
method, then the same `join` with the ownership flag. The cancellation path (a flag found set at a suspension or after
a join) releases the JVM locals as a return does and returns `FINISHED`; the runtime sees the flag and ends the frame as
cancelled.

### 4.6 Results

`return e` in a coroutine stores `e`'s scalars into the frame's result arrays (counted ones moved) and returns
`FINISHED`. `let x = wait f(args)` reads them from the child frame after the join (`CoroutineFrame.takeResultInt(i)`
and its siblings, by the result type's scalar order, which the function's type fixes, so importers agree across
modules): the counted ones are moved out, so the result is delivered exactly once, and the child, owned and now
unreferenced, is garbage. A finished owned child whose waiter's module is disabled keeps its result (status 2 in the
save) until the waiter, a satisfied join (3.2), resumes after the module is enabled and takes it, or is cancelled,
which releases it; a `reset` of the waiter (6.4) releases it too.

## 5. Interaction with the type checker and lowering

- **Binder.** `coroutine fn` declarations bind as functions with a `coroutine` flag on `FunctionSymbol`; `start`,
  `wait` and the handle members are new bound nodes (`BoundExpression.Start`, `BoundStatement.Wait` with its form,
  `Coroutine` handle members as `SubscriptionType`'s are). The statement-position and coroutine-body rules (2.4) are
  checked by the binder, which knows the enclosing function kind and whether it is in an expression, a lambda or a `for
  var`. `CallGraph` treats a start as a call (for recursion and metering weights).
- **Type.** `CoroutineType` is a new `Type` singleton beside `SubscriptionType`: not counted, saved as type kind 17.
- **Diagnostics.** E0311 (coroutine used as a value or called plainly, or published), E0312 (wrong `wait` operand),
  E0313 (wrong place, six messages, the assignment form included), E0237 no longer for `Coroutine`. The checker's unreachable-code rules see `wait`
  as a statement that completes.
- **Lowering.** A coroutine body is lowered like a function body; `CoroutineFrames` tracks the frame variables;
  suspending loops take their held form (4.4); `wait until` becomes a loop; `Spiller` is unchanged (no `wait` is ever
  in an operand position).

## 6. Saved state

### 6.1 Format version 2

Version 2 changes only what coroutines need; the reader reads version 1 files unchanged (with no coroutines, clock 0
and tick 0), and both versions have committed golden files (`v1/` stays; `v2/` adds the coroutine files).

- **Types:** kind 17, `Coroutine`, nothing more.
- **Leaf:** a `Coroutine` value is a varint: the index of an entry of `COROUTINES` (never null).
- **Functions:** a coroutine function's entry has the new function kind 4: its module, name, enclosing 0, ordinal 0,
  its **body fingerprint** (8 bytes), its function type's index (parameters and result), then its **frame variables**
  as a lambda's logical captures are written (a count, each a name and a type index) followed, per variable, by a
  **role** byte (0 plain; 1 the index of a suspending list or array loop, then the index of its held variable; 2 the
  entry index of a suspending map loop, then its held variable's index), then its **states**: a count `n` and, for
  each state 1..n, its **form** byte (0 `wait next` or `wait until`, 1 `wait seconds`, 2 `wait handle`, 3 `wait f(args)`
  then the callee's function index, an entry of kind 4) and the count and indices of the frame variables of its live
  set, increasing. State 0 (a coroutine that `reset` restarted, waiting for the next tick) is implicit: its live set
  is the parameters and its form is 0.
- **`SCHEMA`** ends, in version 2, with the number of `COROUTINES` entries, so that `OBJECTS` and `ROOTS` can refer
  to frames before they are read (frames can be cyclic, 5.13.3). The count is bounded by the remaining input (each
  entry takes at least one byte); the reader keeps an array of that many `null`s (8 bytes per input byte at most) and
  creates each shell on its first reference.
- **`COROUTINES`:** the clock (8 bytes, `double`), the tick (8 bytes), then each entry: a status byte, and

  | Status | Entry | Content |
  |--------|-------|---------|
  | 0 | finished | nothing (a handle to a coroutine that finished) |
  | 1 | suspended | its function's index, its starting module's index (its position in `MODULES`), its state index, its suspension tick (8 bytes), its wait byte (0 next, 1 seconds then the deadline as 8 bytes, 2 join then the awaited entry's index and an owned byte), then its live set as one value of their types, in variable order |
  | 2 | an owned child that finished, its result not yet taken | its function's index, its result as one value of the result type |
  | 3 | cancelled or trapped | nothing |

  A join to a finished entry (status 0, or 2 for its owner) is a **satisfied join** (3.2); a join to a status-3 entry
  is a waiter the next tick cancels (3.3, Errors). A map loop's entry index is written as its live ordinal (4.4).

  Live coroutines come first, in start order (which is their entry order, so the order needs no number), then the
  ended and finished ones in the order the walk first meets them. The waiters of each coroutine are not written: they
  are derived from the join waits. So that the derived order is the VM's, the order among the waiters of one
  coroutine is **defined** as their start order, in the VM as in the file: an end sorts its waiters by sequence
  number (3.3).

Statuses 0 to 3 are every status a save can see: a save runs only between calls (SP1), so no frame is running and no
cancellation flag is set. Statuses 0 and 3 replace the plan of record's object kind 4, which stays malformed. Unused frame variables of a state (not in
its live set) are never written, so a `string` variable out of scope (`null` in the frame) is no problem.

### 6.2 The body fingerprint

A coroutine function's fingerprint is, like a lambda's identity (`CanonicalSyntax`), the first 64 bits of the SHA-256
of a canonical text: its canonical syntax (no comments or layout), its frame variables (names, type texts, roles and
held variables), and its states' forms and live sets, with each form-3 state's **callee by qualified name and result
type text**, so that changing only an import (`use quests.ask` to `use dialog.ask`) changes it. It changes whenever a
saved state index or frame slot could mean something else, and not for an edit of another function or of formatting.
A struct type used by a frame variable that changes its fields keeps the type text: the value is converted by M7's
schema evolution, as a module variable's is. The fingerprint is a hint for matching, never a proof (6.3).

### 6.3 Reading untrusted frames

**The principle.** The file's **description** of a coroutine function (its frame variables with roles and held
variables, its state count, and each state's form, callee and live set) is never trusted on its own. Either it is
**proved equal** to the current function's description, entry by entry, and then the current one is used; or, when
it is not (the function is gone or differs, and the matcher asks 6.4's question), it is **proved well-formed against
the function type** it names, by rules that need no code: the first `p` frame variables are the parameters, with the
type's parameter types and role 0, and are in every live set; a role is 0 to 2; a loop index (role 1 or 2) is an
`i32` whose held variable has role 0, is a list or an array (role 1) or a map (role 2), and is in every live set that
holds the index; a form is 0 to 3; a form-3 callee is a kind-4 entry. A fingerprint equal to the current one with a
description that is not equal is malformed (`InvalidSaveException`), not a mismatch. Only then are entries read
against the description in force:

- the clock is finite and not negative; the tick is in [0, 2⁶²); a suspension tick is at most the saved tick; a
  deadline is not NaN and not negative (`+∞` is accepted); the starting module's index names a saved module;
- the state index is 0 to the state count; the live set's values are read with the sequence reader under their types
  (tags, nulls, references, collection kinds, FMT8); each loop index is in `0..length` of its held collection; a
  finished entry's result has the function's result type;
- the wait matches the state's form: form 0 (and state 0) only wait 0; form 1 wait 0 or 1; form 2 a non-owned join;
  form 3 an owned join to an entry of the callee, suspended (status 1), finished with its result (status 2), finished
  without one when the callee returns `()` (status 0), or status 3;
- a join names an entry other than itself; the owned flag is 0 or 1; an entry has at most one owner, a status-2 entry
  exactly one; join cycles are accepted;
- each starting module owns at most `maxCoroutines` live entries, which a metered restore checks against the VM's
  limits before anything changes (`IllegalStateException`, as for `maxSubscriptions`), since `parse` has no VM.

Every state the VM can reach passes, so no script makes its own saves unloadable; allocation is bounded by the
remaining input (5.13.5). A map loop's ordinal is checked against the saved map: if evolution then drops colliding
entries (X7), it can exceed the new length, which is safe because the loop's header ends on `index >= length`.

### 6.4 Changed code: restore and hot reload

Restore and reload share the matcher (M7), so they share this rule. Right after modules, before variables, the
matcher looks at each coroutine function that saved suspended or finished entries use:

- it exists with the same fingerprint and an equal description (6.3): its entries are bound to the current resume
  slot and load as saved;
- otherwise the migration is asked **once per function** about `Mismatch.CoroutineChanged(coroutine, reason)`,
  `coroutine` being the function (`quests.ask`) and `reason` `is not in the current code`, `was edited`, `has other
  parameter types`, `has other parameter names` or `has another result type`, and the answer applies to every entry of that function. It accepts:
  - `Resolution.cancel()`: its entries load cancelled;
  - `Resolution.reset()`: its suspended entries **restart**: they load at state 0 with their saved parameters, waiting
    for the next tick; accepted only when the current function exists with the same parameter names and types (`has
    other parameter types`, `has other parameter names` and `has another result type` accept only `cancel`);
  - `Resolution.fail()`, the default (`Migration.DEFAULT` is unchanged), so that no coroutine silently does something
    else than the code that suspended it.

Only when every answer is known are they applied, and then the **cascades run once**, at load, over the entries in
entry order, skipping entries already ended: a cancelled entry cancels its waiters (and they their owned children); a
reset entry abandons its pending wait, cancelling an owned child it was joining (its result released) and dropping a
non-owned join from the awaited entry's waiters. A finished owned child (status 2) whose function changed is
cancelled with its owner's wait, as a reset or cancelled owner's would be. So the outcome does not depend on the
order of the questions, and 1,000 coroutines of one edited function make one question.

**Starting modules.** As X8 does for subscriptions, the coroutines a **dropped** module started (`ModuleMissing`
answered `drop`) load cancelled, with the same load-time cascade, whatever their function; those a **renamed** module
started follow the rename and count against the current module of that name.

Saved parameters for `reset` are always present: parameters are in every live set (4.2) and cannot be assigned. A
reload in memory makes the same decisions, since it is the same round trip; its **rollback** (a phase 2 or 3 failure,
M7) covers the scheduler through the scheduler journal of 7.4, opened with `ReloadJournal`'s VM-wide holders, so
frames rebuilt by the switch and coroutines started by phase-3 initialisers are undone with the rest. A reload that
keeps a coroutine function's fingerprint keeps its suspended coroutines running on the new class, whose slot it
retargets. A failed installation (an initialiser trap) cancels the coroutines whose functions are of its retired
slots, which the plan of record left open (design 5.2).

## 7. Limits, faults and transactions

### 7.1 Budgets, depth and time per resume

A tick is a dispatch (M8, 5.12): it keeps a record on the `DispatchStack`, its "handlers" are the ready coroutines,
and each resume is accounted as a handler call: the trap policy (fault counted once, against the trapping code's
module; allowance of reported traps; blocking a module whose share is spent), in a metered VM a share of the budget
per module keyed by the coroutine's **starting module** (a handler's share is keyed by its function's module, 5.12, but
a coroutine is the starter's work, as a subscription counts against its subscriber), and the dispatch's depth units. So a mod that starts thousands of another module's exported
coroutines spends its own share, not the exporter's. A blocked module's remaining coroutines are held for this tick
(3.2). A resume from `start` or from an end's cascade inside a script call is part of that call (budget and depth), as
M8 planned. The resumed frame's depth counts from the resumer's (CD4) and is restored when it suspends or traps; a
suspension ends the chunk of every loop it leaves and a resume starts a fresh one (EB2, 4.3). Time (M9): a tick is a
host entry with the entry point `tick`; each resume is attributed to the coroutine function's module (the code that
runs, like a handler's), inclusive of what it calls.

### 7.2 Allocation and VM size

`start` is an allocation point (M8 AL2): the frame and its arrays are charged to the allocation budget and added to the
VM size (`Meter.FRAME_BYTES`, a new constant, plus `Meter.CAPTURE_BYTES` per frame slot and result scalar, as a
function value's captures), released when it ends. Strings and frozen copies its slots hold count as a function
value's captures do. A new limit, **`maxCoroutines`**, caps the live coroutines one module **started** (the module of
the code running `start`, as `maxSubscriptions` counts the subscribing module: `ResourceLimits` Javadoc; for a
snippet in a module's scope, that module), default as
`maxSubscriptions`, unlimited (`Integer.MAX_VALUE`) in an unmetered VM, checked by `start` before it allocates: `start`
traps `too many coroutines` (new `TrapKind`). The starting module is recorded in the frame and saved (6.1). Counts are
kept by a second instance of M8's per-module table (`SubscriptionCounts`), changed only where a coroutine starts or
ends, so no rollback or reload needs a recount. A mod cannot grow the state without bound by starting coroutines, its
own or another's: each costs its own cap's share and VM size. The VM size gives a frame's bytes back when it ends, but
those of its result's scalars while an owned child holds the result for its owner: they leave when the owner takes the
result or releases it, at its own end.

### 7.3 Disabled and retired modules

A coroutine whose function's module or starting module is disabled is held (3.2): not resumed by ticks; starting a
coroutine of a disabled module's function traps `module disabled`, as calling its functions does; enabling lets the
next tick resume them. Cancelling is always allowed. `cancelCoroutines(module)` cancels every coroutine the module
started or whose function it defines: the host's way to drop a misbehaving mod's coroutines.

### 7.4 Transactions

A transactional call that starts, resumes or cancels coroutines rolls back completely. One mechanism, the
**scheduler journal**, serves a transaction and a reload's rollback (6.4); it is active only while one of them is open,
and each scheduler and frame method that changes state tests one field for it, so other calls pay one test of a
`boolean`. The journal object is made at the first change while it is open (plan amendment 50): a transaction that
touches no coroutine keeps only the clock, the tick and the next sequence number, in the scheduler's fields.

- **What is journalled, before its first change while the journal is open:** the scheduler's clock and tick, its
  list (the array and its length, copied once, so in-place compaction by an `advance` inside the action is undone),
  the per-module counts, and each frame that predates the journal (its arrays copied, its counted slots and held
  result retained, its fields: status, state, wait, waiters, cancellation flag, owned child). **Every** method that
  changes a frame journals it first: `start`, **the resume itself** (the scheduler journals a frame before invoking
  its resume method, since the body changes collections in place before it suspends again, and the journal's retain
  makes those changes copy first, TX5), the `suspend*` methods, `join` (which changes the awaited frame's waiters),
  `takeResult*`, `cancel`, ends and cascades.
- **Rollback**, in the order `Transaction` uses for cells (release what is held now, then write back): it cancels the
  coroutines started inside the action without cascading (their waiters are journalled frames, restored below) and
  releases their frames; for each journalled frame, releases what the frame holds now, then writes the journalled
  contents back (the journal's retains becoming the frame's); then puts back the list, clock, tick and counts, and
  forgets the work an `Error` inside the action left for the repair (a pending end, the stack of first runs, the
  cancellations queued): the journal opened without any, and the coroutines that work concerned are as they were
  before it began, so the recount that follows the rollback of a dirty transaction finds nothing to repair. An
  `Error` that cuts the rollback short leaves the VM unusable (TX8).
- **Commit** releases the journal's retains.

`VmRoots` gains the scheduler (its live frames and the ended frames with a held result reachable from them), so the
recount, the save, the reload journal and the transaction read one enumeration (TX4).

## 8. Tooling

- **Inspection** (M9): `Inspection.coroutines()`, in start order, with function, module, state and location (3.1);
  values of frame variables are not listed (a debug view can watch module state instead), which keeps the snapshot
  cheap. `Kind` gains nothing: coroutine functions are listed as `FUNCTION` definitions with type `coroutine fn(Npc) ->
  i32`.
- **Timing**: 7.1. **Watches**: `advance` is a host entry, so changes made by resumed coroutines are delivered after
  it returns, like any call's.
- **Console**: `vm.console("quests", "start intro(hero)")` starts one, `quests` being its starting module (7.2); a global
  console line cannot name a coroutine function (3.1) (the result's text is `<coroutine quests.intro>`);
  `wait` in a console line is E0313.
- **Editor API**: the generic syntax tree shows the new nodes unchanged; the binder records `coroutine fn` and `start`
  name sites so `symbolAt` and completion work; `start`, `wait`, `next`, `until` are tokens of their categories.
- **Debugger**: 4.3; `DebuggerTest` (M9, JDI) gains a step through a resumed coroutine.

## 9. Cost

- **Code that uses no coroutine** emits exactly today's bytecode: the unmetered digests (`unmetered.sha256`) of every
  existing suite file are unchanged, which step 1 asserts; `Vm`'s host entries gain no work.
- **A coroutine that does not suspend:** one frame (an object and up to three arrays sized by the frame layout), the
  parameters written and reloaded, one `invokeExact` of the resume method. That is the price of `start`.
- **Suspend and resume** allocate nothing: the spill writes into the frame's preallocated arrays; a tick's walk reads
  the list by index and compacts it in place; the waiters array grows only when a second waiter joins.
- **The allocation test** asserts that a tick resuming 1,000 suspended coroutines that each `wait next` allocates
  nothing, and that a start allocates exactly the frame and its arrays.
- **The benchmark** (last step) measures: start and finish without suspension; a tick of 1,000 coroutines each
  resuming and suspending (per resume, against a hand-written Java state machine); save and load of 1,000 suspended
  frames; and the existing rows, which must not move beyond noise.

## 10. Alternatives considered

- **Frame-resident locals** (every local spanning a suspension always read and written in the frame): no spill or
  reload code, but array accesses in loop bodies, every local-access site of the emitter changed, and no debugger names.
- **Scalar-level frame layout** (save each JVM local as its own scalar): simpler bookkeeping, but tags and variant pool
  slots could not be validated on load, so a hostile save could resume with an impossible tag.
- **Deferred start** (the plan of record: run at the next tick): one frame of delay for every scene, and `wait f()`
  would cost a tick even when `f` never suspends.
- **`Coroutine<T>` with `result()`**: results would outlive their waiter, needing counted handles, which cycles forbid.
- **Counted frames** (milestone 6's note): a frame can reach itself through its own handle, which breaks the counting
  invariant; frames are owned by the scheduler and their status instead.
- **`wait` on an event with its arguments**: a subscription per waiting coroutine and argument binding into frames; a
  handler that sets a flag or starts a coroutine covers it with no new machinery.
- **A `migrate` resolution** mapping old states to new ones: hosts cannot know state indices; `reset` and `cancel` are
  what a game can act on.
- **Virtual threads or continuations**: their stacks cannot be saved (brief).
- **An absolute `f32` clock**: loses precision after hours of play; a `double` clock costs 8 bytes in the save.
- **A coroutine trap listener**: `advance` throws like a host raise without listener; hosts that want each trap catch
  it and read the suppressed traps, with no new type.

## 11. Interaction with earlier milestones

- **M0–M1.** Keywords `coroutine`, `start`, `wait` were reserved; `next` and `until` stay contextual. Line numbers and
  local variable names: 4.3.
- **M2.** Snippets cannot wait; they can `start`. The snippet cache needs nothing new (a start links like a call).
  Background compilation and installation are unchanged; installation of a module whose coroutines run starts none.
- **M3.** Java calls inside coroutines are unchanged; Java values in frame variables are saved through codecs (M7), and
  a frame holding one without a codec fails the save naming the path `coroutine quests.ask#3.hero`.
- **M4.** Structs and sum types in frame variables are scalarised as locals; the register rule is kept (4.3, Calls).
- **M5.** 4.4. The recount descends into suspended frames' counted slots (roots via `VmRoots`).
- **M6.** Coroutine functions are not values (C1); lambdas cannot wait but can start; handlers can start; a handle
  captured by a lambda is a plain reference capture. Cross-module starts use M6 call sites.
- **M7.** 6. Function identity is reused (kind 4 in the schema); hot reload and restore share 6.4.
- **M8.** 7. The allowlist (5.4) gains `CoroutineFrame`'s and `Scheduler`'s generated-code methods: `create`, `start`,
  `state`, the `suspend*` and `join` methods, the frame slot accessors and stores, `takeResult*`, `isDone`, `cancel`.
- **M9.** 8.

## 12. Riskiest areas

1. **The resume method's shape** (4.2, 4.3): live sets (scope and R5 releases), ownership of every counted frame
   variable (parameters, loop elements), the spill and reload of every scalar, stack maps at `RESUME_k` inside nested
   loops and `match` arms, the cleanup handler's range across the switch, and metering's chunk counters. A missed
   variable is a verify error or a stale value, a wrong ownership a wrong count. The tests: `ClassFile.verify` on every
   generated class; a comparison of coroutine files with their `wait next`-free versions; and, after every tick and
   cancel of the coroutine suite, a recount compared with the running counts and the VM size (`VmInvariants`), with the
   borrow checker's pin-depth assertion at each suspension.
2. **Saved frames** (6): every VM-reachable state accepted, every hostile one rejected (state indices, live sets
   against the current code, owners, caps, clock), map loops' indices, the fingerprint's stability; golden files of
   version 2, hostile-input tests, "every reachable state round-trips" tests, and save–load–continue over ticks.
3. **Ends, cascades and transactions** (3.3, 7.4): cancellation through joins and ownership, satisfied joins,
   self-cancellation, traps and `Error`s during `start` and a tick, waiters' purge and order, and the scheduler
   journal of transactions and reload rollbacks, with counts exact through all of them.

## 13. Changes to the plan of record

- `start` runs the coroutine at once (C2), instead of at the next scheduler advance: see 10.
- `wait handle;` and `wait f(args)` with results are added; the plan had no way to obtain a result.
- Frames are not `Counted` (milestone 6 design 17 said a third kind of `Counted`): 4.1.
- The `COROUTINES` section holds entries for ended handles too, and `SCHEMA` gains their count; object kind 4 stays
  malformed (5.13.3 planned it for frames).
- The changed-code outcome is `Mismatch.CoroutineChanged` with `cancel` and `reset`; `migrate` is dropped (10).
- Language 13's "a coroutine can call ordinary functions but not wait inside them" stands; it may also wait for other
  coroutine functions, each a coroutine of its own (frames do not stack).
- Milestone 8 design 15 ("resuming a coroutine of a disabled module traps `module disabled`"): such a coroutine is
  held, skipped by ticks, and resumes after enabling (3.2, 7.3); only starting one traps.
- Milestone 9 design 11 (entry point `coroutine combat`, a new inspection `Kind`): the entry point is `tick` with each
  resume attributed to its module (7.1), and coroutines are a list of their own, not a `Kind` (8).
- Milestone 6 design 17 ("a call that can suspend cannot take a scoped argument; such a lambda allocates"): the start
  method retains its arguments, which copies a scoped function value to the heap (4.1), so the argument is allowed
  and the copy is the allocation M6 predicted.

## 14. Known limits

- **A handle to an ended coroutine weighs three times what the VM size counts.** The VM size counts a handle as the
  8 bytes of the place that holds it, whatever it refers to. An ended coroutine a handle keeps alive weighed about
  138.5 bytes of heap in the second implementation review, about 17 times those 8 bytes; since the handle became a
  separate object that drops the frame at the end (4.1; plan, "After the milestone", note 4), it weighs 24 bytes,
  measured as the review did: 200,000 coroutines ending inside their `start`, their handles kept in a script list,
  against the same list holding one handle 200,000 times, take 24.0 bytes per handle more (128.0 before the change,
  the list's own 5.2 bytes per element left out). That is 3 times the 8 bytes counted, between a handle in a
  one-element list (2.3 times) and a cancelled subscription (8.3 times), so the VM size's charge of a handle stays as
  it is: charging the handle's own bytes would need a count per handle, which an identity reference copied freely
  does not have, for a factor that no longer stands out among the handles. The cost is one more object per `start`,
  24 bytes of allocation (`CoroutineBenchmark.startWithoutSuspending` and `startSuspendResume` 184 to 208 bytes per
  operation), the frames themselves unchanged in size.
