## 13. Coroutines *(M10)*

```
coroutine fn openingScene(name: string) {
    print("Where am I?");
    wait 2.0;
    print("${name} should find the village.");
    wait next;
    print("Off we go.");
}

let scene: Coroutine = start openingScene("Oksana");
```

A coroutine is a function that can **suspend** in the middle of its body and go on later, when the host advances the
VM's clock: dialogue, cutscenes and quests written as straight-line code instead of state machines.

### 13.1 Coroutine functions

`coroutine fn name(parameters) { body }` declares a coroutine function at the top level of a module; `export coroutine
fn` exports it, and another module that imports it starts it as `start module.name(...)`. Its parameters and its
result (`-> type`) follow the rules of a function's (5.3): `return value;` finishes it with a result, which only a
`wait f(args)` takes (13.4). A coroutine function is **not a value**: naming it anywhere but right after `start`
or `wait`, calling it like a function, or publishing it with `export global`, is an error (E0311). A body that never
suspends is legal: it runs to its end inside `start`. *(after M10)* An engine built with `moduleState(false)` forbids
coroutine functions, whose suspended frames are state the VM keeps: each is a compile error at `coroutine` (E0317,
section 2).

### 13.2 Starting

`start f(args)` evaluates the arguments left to right, creates the coroutine and **runs its body at once**, in the
caller's call, until its first suspension or its end; then it yields the coroutine's **handle**, a value of type
`Coroutine`. `start` is an expression, allowed wherever an expression is (in a function, a handler, a lambda, a module
initialiser), and it may stand as a statement on its own (`start intro();`). The call after `start` must call a
coroutine function (E0312).

### 13.3 Suspending

| Form | Type rule | Resumes |
|------|-----------|---------|
| `wait seconds;` | `seconds: f32` | at the first tick whose clock has reached the deadline, the clock at the suspension plus `seconds`; on a clock in ticks, after `seconds` rounded to ticks (13.5); `0.0`, a negative number and NaN are `wait next` |
| `wait count ticks;`, `wait 1 tick;` | `count: i32` or `i64` | on a clock in ticks only (13.5), at the tick `count` ticks after the one it suspends in; `0` and a negative count are `wait next` |
| `wait next;` | — | at the next tick |
| `wait until condition;` | `condition: bool` | tests `condition` at once, and goes on when it holds; otherwise at each tick until it holds: the loop `while !condition { wait next; }` |
| `wait handle;` | `handle: Coroutine` | when that coroutine ends, at once if it has ended (13.4) |
| `wait f(args);` | `f` a coroutine function | starts `f` as `start` does, then waits for it as `wait handle;` |
| `let x = wait f(args);`, `var x = wait f(args);`, `x = wait f(args);` | `x` of `f`'s result type | as `wait f(args);`, then gives `x` the result of `f` |

`wait` takes an `f32`, a `Coroutine` or a call of a coroutine function, and, followed by `ticks` or `tick`, an `i32` or
an `i64` count (another type is E0312). An infinite number of seconds never resumes: only a cancel ends the wait. An
integer is not converted, even a literal (`wait 2;` is E0312, which tells to write `2.0`, or `2 ticks` on a clock in
ticks). `wait n ticks;` on an engine whose clock counts seconds is E0315: a tick has no fixed length there. `next`,
`until`, `ticks` and `tick` are contextual words: `wait next;` is the tick form when `next` is followed by `;`, so a
local named `next` is waited on as `wait (next);`, `wait until` is the condition form unless `until` is followed by
`;`, and `ticks` or `tick` right after the operand of `wait` makes it a count, so `wait ticks ticks;` waits for the
local `ticks`, counted in ticks.

A `wait` is a **statement of a coroutine body**: it may stand in the body's blocks at any depth, in the branches of an
`if`, an `if let` and a `match` statement, and in the body of a `while` and of a `for` loop without `var`. It is not
allowed (E0313) outside a coroutine body (`'wait' is only allowed in a coroutine fn`), inside an expression (`'wait'
cannot be part of an expression`), in a lambda, even one written in a coroutine (`'wait' is not allowed in a lambda`),
in a snippet, in a module's scope or not (`'wait' is not allowed in a snippet`), and in the body of a `for var` loop,
at any depth (`'wait' is not allowed in a 'for var' loop: its alias cannot outlive the suspension`).

The locals and parameters in scope at a `wait` keep their values across it, whatever their type: scalars, strings,
vectors, structs, sum types, `Option`, `Result`, collections, function values and handles. A coroutine **owns** what
it keeps: a collection or function value passed to it or held by its locals is its own, as if it had been copied, so
a change that other code makes to the original while the coroutine waits does not reach it, and a change the
coroutine makes copies first if the value is shared (9.4).

**Loops across suspensions.** A range `for` goes on with its next value after a resume. A `for` loop over an array, a
list or a map whose body may suspend iterates the collection as it was when the loop began: other code may change
the collection, or the variable it was read from, while the loop waits, and the loop neither sees the change nor
traps (9.6). Its element and key variables own what they hold for their iteration. `break`, `continue` and `return`
work after a suspension as anywhere else.

The result of `wait f(args)` can only initialise a `let` or `var` local, or be assigned to a `var` local: any other
place (`items[0] = wait load();`) and a compound assignment (`total += wait count();`) are E0313 (`the result of
'wait' can only be assigned to a local variable`), since the place would be evaluated before the suspension. A result
of type `()` cannot initialise a local (E0213); `wait f(args);` discards any result.

### 13.4 The handle

`Coroutine` is the type of a handle. A handle can be kept in variables, fields, collections, captures, parameters and
results, as a `Subscription` can; every copy refers to the same coroutine. It has no `==` and does not cross to Java.

- `c.done: bool` is `true` once the coroutine has **ended**: it finished (its body returned), it was cancelled, or it
  trapped.
- `c.cancel()` ends it if it has not ended, and does nothing otherwise. A suspended coroutine ends at once and never
  resumes. A running one, which cancels itself through a handle it was given, ends at its next `wait` or `return`.

**Joins.** `wait c;` waits for the coroutine `c` to end. When it **finishes**, its waiters go on in the order they
were started, in the tick or the call that finished it; when it ends otherwise, cancelled or trapped, its waiters are
cancelled with it, as a caller ends with a callee that faulted. A coroutine waiting for its own handle traps `invalid
argument`. Two coroutines waiting for each other wait until one of them is cancelled.

`wait f(args)` starts a **child** that its waiter **owns**: cancelling the waiter cancels the child too, and the
child's result waits for its waiter, which takes it once. A child that never suspends has finished when `start`
returns, and its waiter goes on at once, without suspending. A coroutine started by `start` drops its result: no one
can take it.

### 13.5 Time

The VM has a **clock**, in seconds from 0, which only the host moves: `vm.advance(seconds)` adds `seconds` to the clock
and runs one **tick**, which resumes once each coroutine that is ready, in the order the coroutines were started.
An engine built with `Engine.builder().ticksPerSecond(n)` has a **clock in ticks** instead: the count of ticks run,
from 0, which the host moves with `vm.advanceTick()` and `vm.advanceTicks(count)`, one tick at a time, each tick
being `1/n` of a second of the game's time; `vm.advance(seconds)` is refused there. A
coroutine started or resumed during a tick that then waits for seconds, the next tick or a condition waits for the
next tick, so the tick itself resumes each coroutine at most once. Joins are the exception: the waiters of a coroutine
that ends during the tick are resumed in that tick, so a coroutine that joins coroutines ending in the same tick runs
once more for each: at most `1 + j` times, `j` the joins it completes in that tick.

A trap in a coroutine ends that coroutine only, and cancels its waiters. In a tick, it is handled as the trap of an
event handler (12.5): counted as a fault of the module whose code trapped, the tick goes on with the others, and
`advance` throws the first trap at the end of the tick, the others attached to it. *(after M10)* Each names the
coroutine function as its `entryPoint()` (15), whatever function its code trapped in. When the coroutines a module started
trap 8 times in one tick, that module's other coroutines wait for the next tick. A trap in the first run of a
coroutine, inside `start`, reaches the caller as a call's trap does.

The coroutines of a disabled module, whether it defines their function or started them, are not resumed until it is
enabled again, and starting one traps `module disabled`. The host can cancel every coroutine of a module with
`vm.cancelCoroutines(module)`. A module whose installation fails cancels the coroutines it started.

**Determinism.** Each clock gives these guarantees, on every machine and every JVM:

- A clock in seconds is a `double`, and a deadline is the clock at the suspension plus the `f32` seconds, computed in
  `double`: two VMs advanced by the same sequence of seconds, bit for bit, resume the same coroutines at the same
  ticks. The sequence must match exactly: two VMs advanced by `0.1` ten times and by `1.0` once have different clocks.
- A clock in ticks is a `long`, and a deadline is a tick, computed when the coroutine suspends: `wait n ticks;` ends at
  the tick `n` after the one it suspends in (`wait 1 tick;` at the next one), so it resumes in the `n`-th tick the
  host runs after it. A wait of `seconds` lasts the whole number of ticks nearest to `seconds × n`, computed exactly
  from the value of the `f32`, a half rounded up, and at least 1: at 60 ticks per second, `wait 0.5;` is `wait 30
  ticks;`, `wait 0.1;` is `wait 6 ticks;` (the `f32` nearest to `0.1` is slightly above it, and is not rounded up to
  7), and `wait 0.001;` is `wait 1 tick;`. A wait of `+∞` seconds, or of more ticks than a `long` holds after the
  current tick, never ends. Two VMs that ran the same number of ticks resume the same coroutines at the same ticks,
  whether the host ran them one by one or in one `advanceTicks`.

A transaction (15) undoes the coroutines its action started, resumed, cancelled or ended, with the clock: a
coroutine that a rolled-back tick resumed is back where it was suspended, the collections of its variables as they
were.

**Limits.** In a metered engine (15), each resume runs on a budget, and counts its call depth, as a call from the host
does: a resume inside `start`, or inside the end of a coroutine it waits for, is part of the call that runs it; a tick
gives each module a share of the budget, as an event raised by the host does (12.5), which every coroutine the module
**started** spends, whichever module declares its function, so a module that starts another's coroutines spends its
own share. A module whose share is spent has its other coroutines wait for the next tick, which gives fresh shares. A
coroutine's frame counts in the VM size while it lives: 96 bytes, and 4 or 8 bytes per variable kept across a
suspension and per value of its result; the values of a result a child holds for its waiter count until the waiter
takes them. An ended coroutine counts only as its handles do, 8 bytes each: a handle keeps none of
its frame once the coroutine ended, only 24 bytes of memory, so the memory that handles hold is bounded by about 3
times the VM size. A module can have at most `maxCoroutines` live coroutines it started; a `start`
past it traps `too many coroutines`, before anything changes, as does a `start` whose frame does not fit the allocation
budget or the VM size. A `start` allocates the frame and its arrays (184 bytes for a few locals); a suspension,
a resume and a tick allocate nothing.

### 13.6 Saves and changed code

A save holds the VM's coroutines with the rest of its state: the clock, each suspended coroutine where it waits, with
the variables it keeps across the suspension and its deadline, in seconds or in ticks, and the coroutines that ended but
that a handle or a waiting caller still names. A restored VM goes on tick for tick as the saved one would have: the
same coroutines resume at the same ticks, in the same order ([design 5.13](../design/05-13-serialization-and-hot-reload.md)).
A save restores only into a VM of an engine with the same clock, in seconds or of the same ticks per second: a deadline
is never converted from one clock to another, and any other restore fails (`InvalidSaveException`). A save written
before clocks in ticks existed holds a clock in seconds.

*(after M10)* A save of chosen modules (`vm.save(Set)`) holds the live coroutines those modules started, whichever
module's coroutine function they run, and the ended ones its state names; the live coroutines a module left out started
are not saved, and that module's initialiser, which runs again on the restore, starts its own anew. A save whose state
holds a live coroutine a module left out started, through a handle or a coroutine waiting for it, is refused.

A restore, or a reload, into code where a coroutine function is unchanged lets its coroutines go on, the functions they
call running their current code. A coroutine function whose body changed, or that the new code lacks, or whose
parameters or result changed, is a mismatch the host answers once for all its coroutines: cancel them, or, for a body
that changed only, **reset** them, which restarts each at the next tick from the beginning of the new body with the
arguments it was started with. Cancelled or reset, a coroutine stops waiting, and what waited for it is cancelled or
restarted as if the coroutine had ended so. A coroutine never resumes in the middle of code other than the code that
suspended it.

```
coroutine fn patrol(name: string) {
    while true {
        print("${name} walks to the gate");
        wait 2.0;
    }
}
```

A new version that changes the waiting time to `3.0` edits `patrol`: answered with reset, each patrol starts over at the
next tick, printing its walk again, then waits 3 seconds.
