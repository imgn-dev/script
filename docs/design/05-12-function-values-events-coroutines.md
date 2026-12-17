### 5.12 Function values, events, coroutines *(M6, M7, M8, M10, after M10)*

**Function values are VM data, not generated objects** *(M6)*. A function value is an instance of the runtime library's
final class `FunctionValue`: its **function slot** (`FunctionSlot`, VM-owned, one per function identity per installation
of its module), its counted header and state (4.3), and its captures in an `int[]` (for `i32`, `bool`, tags and `int`
pool slots), a `float[]`, a `long[]` (for `i64` and `long` pool slots) and an `Object[]` (strings, Java references,
collections, function values, subscriptions, reference pool slots), each allocated only when non-empty. The slot holds
the function's identity, the layout of its values' captures (the kind and position of each, and which are counted) and
its **target**, a `MethodHandle` of exactly the type `(FunctionValue, P...)R`, scalarised (4.1). A lambda's target is
its method in its module class (`update$lambda$2`), whose prologue copies each capture into a local through the capture
accessors, so the body is ordinary code and the `LocalVariableTable` names the captures as the source does; a named
function's is its method with the `FunctionValue` parameter dropped, or, for an exported function, the dynamic invoker
of its script call site (5.5); a published path's is the dynamic invoker of the path's call site (5.8). A call loads the
slot's target from the value, then `invokeExact`s it with the value and the scalarised arguments, so primitives are
never boxed. No class is generated per lambda and no `LambdaMetafactory` is used: a function value refers to generated
code only through its slot's target, which the VM owns, so a reload retargets slots and old units unload (5.13.10). The
JVM type of a function type, in descriptors, cells, registers and columns, is `FunctionValue`.

**Creation and allocation** *(M6)*. The brief asks that function values that never leave the scope that created them
not allocate ([language 6.11](../language/06-expressions.md)):

| Form                                         | At run time                                               | Allocates |
|----------------------------------------------|-----------------------------------------------------------|-----------|
| a named function used as a value             | its installation's immortal value, a linkage constant     | nothing   |
| a lambda that captures nothing               | the installation's immortal value of that lambda          | nothing   |
| a lambda literal passed to `removeWhere`, `sortBy` or a search | inlined into the member's loop: no value exists (4.3) | nothing |
| a **direct lambda**, a `let` local only ever called | no value: an `invokestatic` of its method, captures first | nothing |
| a lambda literal passed to a script call     | a **scoped value** from the VM's arena                    | nothing   |
| any other lambda that captures               | a `FunctionValue`, one array per non-empty capture kind   | yes       |

A **scoped value** (F11) is the value of a capturing lambda literal written directly as an argument of a call of a
script function, method or operator, or of a call through a function value: an object of the VM's arena (5.2), whose
captures are operands of the call, borrowed for the call and returned to the arena when it ends. A callee that only
calls it or passes it on keeps it scoped; one that keeps it (stores, returns, captures it in an allocating lambda,
subscribes it, hands it to Java) **retains** it, which copies it to the heap at that point, as a retain copies a
pinned storage; a callee that stores it several times makes one copy per store. So the brief's case never allocates,
without compiling the callee once per lambda. A lambda written in a snippet, or passed to a host function, a Java
method, `subscribe`, a collection member that stores it, a construction or a literal, is not scoped. A heap value is
immortal when its capture layout holds no counted scalar, and mortal otherwise. *(M8)* In a metered VM, every value with
captures is mortal (5.7). Under the borrow checker, the arena takes a fresh object per push and gives a popped one a
**poison slot**, whose target throws an `AssertionError` naming the function and the line of the pop, so a scoped value
used after its call fails at once (6).

**Speed** *(M6)*. A call through a value is an `invokeExact` of a method handle that is not a constant, which HotSpot
does not inline: 3.8 ns through one value against 0.33 ns for a Java lambda that C2 inlines, and 5.4 ns through one of
four values against 3.8 ns for Java's megamorphic interface call (milestone 6 benchmarks). So a helper called 1,000
times with a scoped lambda takes 6.5 times what Java takes, where Java inlines the helper and the lambda and removes
the lambda's allocation by escape analysis; the scoped value itself costs nothing measurable. This misses its
threshold (1.25); the remedy, an inline cache keyed on the slot, is not implemented. A named function called by its
name, and a lambda inlined into `removeWhere`, `sortBy` or a search, pay none of this.

**Identity** *(M6)*. Every function a value can denote has an identity, which keys its slot and names its frames: a
named function's is its module and name (an operator's name followed by its parameter types, `Money.operator
+(Money,Money)`, since a type may define one operator several times); a declared handler's its module, `on`, the event's
path and its ordinal among the module's handlers of it; a lambda's its module, its enclosing function's identity, its
ordinal among the lambda literals written directly in that body (whatever form each takes, so that a change in how the
compiler treats one never shifts another's) and its **fingerprint**, the first 64 bits of the SHA-256 of a canonical
text of its parameter types, its captures' names and types, and its body's syntax tree (node kinds, names, literals and
types; not positions or comments), so the same source gives the same identity in every compilation. A value taken
through a global path has the identity `global` and the path. *(M7)* A saved or reloaded function value **binds** to the
current code by its identity (5.13.6, rules B1 to B7): a named function by module and name, with the same type; the
lambdas of one enclosing function, and the declared handlers of one event in one module, as one assignment: first
exactly, by fingerprint and whole function type, then by **substitution** among the remaining lambdas of the same
function type and logical captures, unique when exactly one candidate remains and no other saved lambda claims it,
ambiguous otherwise; captures must match by name, a capture whose type changed converting as a field does; a value of a
retired slot stays unavailable. Each substitution is reported to the host's `Migration` as a `LambdaSubstituted`, which
`Migration.DEFAULT` accepts when unique and refuses when ambiguous; a function left without a binding is a
`FunctionMissing`, which fails unless the migration renames, rebinds, cancels it or makes it unavailable. A value binds
only to a function the current code defines, of exactly its holder's type. In a reload, a slot only Java holds binds by
its exact identity: a Java-held lambda whose body changed is retired, not substituted.

**Functions as Java callbacks** *(M6)* ([language 10.11](../language/10-java-integration.md)). A function crosses to
Java where a declared class `I` is expected and `I` is a host functional interface whose method's types map exactly to
the function's type, a `long` being an `i64` (E0292 otherwise, with its reason; at most 243 parameter slots, two per
`long`). Generated code converts it with `JavaAdapter.toJava(FunctionValue)` on the VM's converter of `I`, a linkage
entry, then a `checkcast` to `I`:

1. it **freezes** the value: an immortal value is used as it is; a mortal or scoped one is copied, with every mortal
   or scoped counted object reachable from its captures copied into a new immortal object, through a work list that
   copies each object once, so shared data stays shared and the cost is linear in the distinct objects reached
   (`Freezing`). The copy shares nothing mortal with the VM and nothing with the arena, and is invisible to scripts,
   since captures are immutable; a body run from Java that stores a captured collection into VM state stores an
   immortal storage, which its first change detaches;
2. it builds the **proxy**: `MethodHandleProxies.asInterfaceInstance(I, entry)`, where `entry` is a host entry (5.6)
   around null checks of the non-null reference parameters around the **adapter method** of the engine's adapter unit
   for `I` (5.3), bound to the VM's return registers and to the frozen value. The adapter reads the components of record
   arguments, calls through the value, and builds a result record; an exception of a record's accessor or constructor
   reaches the Java caller unchanged and is no module's fault;
3. for the installation's immortal value of a named function, a capture-free lambda or a published path, it **caches**
   the proxy in the slot, for one interface, so passing the same function to the same interface again returns the same
   object, and a host API that removes a listener by identity works.

So passing a capture-free function allocates once, and a capturing one a proxy, a method handle and the frozen copy
each time, as a record crossing allocates. A proxy holds its VM, the engine's adapter unit and the function's class
through the slot, never the converting unit. A call through it is a host entry: on the VM's thread only, never
concurrently with another call into the VM, which the Javadoc of `Vm` and `Engine.Builder.declareClass` warn about,
since callbacks are the likeliest way into a VM from another thread. A Java object implementing a functional
interface that comes back from Java stays a Java object; it is not converted into a function value.

**Events** *(M6)* ([language 12](../language/12-events.md)). The engine declares each event with a path and the
parameter types of a host function (`Engine.Builder.declareEvent`), `i64` included, in at most 252 slots (two per
`i64`). Each VM has one **registry** per event, created with the VM: a field holding an array of entries in dispatch
order, replaced, never changed, by each subscription, cancellation and installation. An entry is the `Subscription`
object itself: its function value (a counted reference), its owner installation, and its order key (the owner's
installation sequence, declared handlers before subscriptions, then a sequence number). A **declared handler** (`on`) is
the installation's immortal value of its method (`on$entityHit$1`), which installation registers, in declaration order,
once the initialiser returns. A **subscription** is made through the event's subscriber for the unit's installation, a
linkage entry (`EventSubscriber.subscribe`), which retains the function and records the subscribing module as owner;
`cancel` releases it and clears the entry's reference, which marks it cancelled, so a handle kept in VM state holds no
function value and no capture. A `Subscription` scalar is not counted: the registry, not the handle, holds the function.
So raising allocates nothing; `subscribe` allocates the entry and a new array, `cancel` a new array, both linear in the
handlers, since games subscribe rarely and raise often; and the registries' active entries are roots of the recount
(4.3). A failed installation cancels its subscriptions and every entry whose value's slot is its own, whoever owns it;
an entry whose value only wraps such a function stays, and traps with `function unavailable` at each raise. *(M7)* A
save writes each registry's active subscriptions in dispatch order, declared handlers excluded, since they are code; a
restore rebuilds the registries from the save and the current code's handlers, with the saved order keys (5.13.9); a
reload keeps every subscription object, sets its handler to the handler's rebuilt value, and replaces the reloaded
modules' declared handlers by the new code's at the modules' positions (5.13.10). *(after M10)* A save of chosen
modules writes the subscriptions they own only, and the live coroutines they started, by the owner and starting module
each records; a function value of another module is written as its identity, since that is code (5.13.2, SM1 to SM4).

**Dispatch** *(M6)*. The engine's **event bridge unit** (5.3), generated when the engine is built, has one dispatch
method per event, of its scalarised parameter types, and one host-facing method per event with record parameters, which
reads their components before any handler runs. A dispatch reads the registry's array once, a snapshot, and for each
entry: skips it if cancelled; records the pin stack's depth and protects the entry's function value; calls the value's
target with `invokeExact`; on a `ScriptTrap`, unwinds the pin stack to the recorded depth, clears the reference return
registers and applies the VM's trap policy (5.6); then unwinds to the depth, which undoes the protection and, being
idempotent, does nothing after a trap. The loop has a handler for `ScriptTrap` only, and the per-trap work is in the
registry's runtime methods, which only this unit may call (5.4). The order is the modules' in the order their
installations began, then each module's declared handlers in declaration order, then its subscriptions in subscription
order. A handler subscribed during a dispatch first runs at the next raise, a nested one included; one cancelled runs no
more, in this dispatch and every enclosing one; a raise from a handler is a nested dispatch with its own snapshot.
*(M8)* A dispatch keeps a record on the VM's `DispatchStack` when it needs one: from `snapshot` in a metered VM, from
its first handler trap in an unmetered one, so that an unmetered dispatch in which nothing goes wrong keeps none. In a
metered VM `snapshot` charges the dispatch's 10 units of call depth (a depth trap there leaves no record) and pushes the
depth after that charge, with the nesting of host entries it began in; `trapped` restores the meter's depth to it
before the trap policy runs, so a handler that traps deep leaves the depth where the dispatch found it, and pops it if
the policy throws; the dispatch ends with the instance call `registry.finish(first)`, which pops the record, gives the
10 units back and throws the first trap kept. Another throwable leaves without `finish`, and the host entry it reaches
pops the records of the dispatches begun inside it. *(M8)* `activeValue` reads each entry's live value, which is its
value while the VM is unmetered and the registry's attention count is 0, `null` otherwise, and notes the entry's index
in its registry, one `int` per handler: the bridge gives `trapped` neither the entry nor its value, so the trap path
finds the entry by that index in the array the dispatch loops over (kept, with the values of entries removed meanwhile,
when a handler replaces it), and a dispatch that begins while another of the same registry calls a handler saves that
one's index on the stack. The attention count is the number of disabled modules plus the registry's running records
that blocked a module; when it is not 0, or always in a metered VM, `activeValue` looks further: it skips an entry
whose subscribing module or whose function's module is disabled, by the module's flag in the `DispatchStack`'s table,
and, in any dispatch, the entries of a module blocked in it (its share spent, or its allowance of 8 reported traps
used); a change of the count sets the entries' live values, so a module disabled during a dispatch loses its remaining
handlers. In a metered VM a dispatch that grants shares (a host raise that is the outermost call, or one a
transaction's action makes directly: the grant flag of `HostEntryState.enterRaise`) runs each module's handlers on a
share of their own, keyed by the module of the handler's function, or by the subscriber once it is retired:
`activeValue` switches to it, keeping what is left of the share it leaves, and the record's end resumes the call's
budget. `trapped` counts the fault,
then charges the trap 8,192 steps and 2,048 bytes and one of the module's allowance if no dispatch of this VM reported
it yet, blocking the module when its share is spent or its allowance used; in a dispatch without shares, a budget trap
whose budget is spent leaves at once with the earlier traps suppressed. Without a listener the record keeps the first
trap and 63 suppressed ones, and `finish` adds the count of the others to the first's `omittedTraps()`; the listener
runs on a share of its own.
**Module indices.** Each installation of a module takes a fresh index, dense and never given twice (a reload keeps
its modules' indices, a restore gives each module it builds a fresh one); `ModuleIndex.NONE`, 0, is no module's. A
`FunctionSlot` carries its identity's module index, `NONE` once retired or made unavailable, and a slot of a
published path reads its publisher's through the path's `ModuleIndex` holder, which the `GlobalEntry` rewrites at each
replacement and a rolled-back reload restores; each subscription carries its owner's index. The dispatcher counts a
handler's trap once (milestone 8 design FI1), against the module it names, or, for `function unavailable` through a
slot whose index is `NONE`, against the subscriber. Scripts raise through an event linkage entry: an `invokedynamic` of a per-VM
call site bound to the event's registry and wrapped with the exception mapping of host functions, whose target, for an
event with record parameters, is its host-facing method, since a script passes a struct argument as its primary record.
The host raises through `Vm.event`, an implementation of its interface over the dispatcher wrapped as a host entry, or
the boxed `Vm.raise`. *(after M10)* The implementation is a prepared proxy (5.20.4); a module installed later only
replaces the registry's array, so the raiser stays prepared. The dispatcher calls each handler's target with
`invokeExact` on a reference it reads, so the JDK customizes each handler's target at its 128th raise, once; the
scheduler's resumer calls a resume method the same way, and is a prepared proxy that `Vm.prepare()` prepares with the
ticks' entry.

**Coroutines (M10).** Coroutines are lowered to state machines: a coroutine's locals live in a VM-owned frame object
(runtime storage for its scalars), a resume method switches on the state index, and `wait` saves the state and
returns, which makes a suspended coroutine ordinary saveable VM data. A suspended coroutine records the body
fingerprint of its `coroutine fn`; if the current code's fingerprint differs on reload or restore, resuming it is
refused with an error unless a host hook decides (cancel, restart, or migrate).

*(M10)* **The transformation.** A coroutine function `f` compiles to two static methods of its module class.
The **start method** `f$start(CoroutineStarter, P...)CoroutineHandle`, public when `f` is exported, is what `start
f(args)` calls, through a cross-module call site like a function's when `f` is another module's: it creates the
coroutine from `f`'s **resume slot** (a `FunctionSlot` of identity kind `COROUTINE`, whose layout is the frame's,
linked like a named function's), stores the parameters into the frame (`CoroutineFrame`, the coroutine's run state) and runs it to its first
suspension through `CoroutineStarter.start`, which returns its handle (`CoroutineHandle`, the `Coroutine` value); the starter, a linkage entry of the module whose code runs `start` (or the module of a
console line), is how the scheduler knows which module started it (7.2). The **resume method**
`f$$resume(CoroutineFrame)int`, private, is the state machine: a `tableswitch` on the frame's state jumps to the
body after the parameters are reloaded (state 0), or to the reload block of a suspension, which reloads the frame
variables live there into their locals, restarts the chunk counters of the loops around it, and jumps back to the
code after the suspension. A `wait` spills the live frame variables into the frame (`int`, `float`, `long` and reference
slots, by type kind), records what it waits for (`suspendNext`, `suspendFor`, and `suspendTicks` for `wait n ticks`,
whose count the code widens to a `long`) and returns `SUSPENDED`; the end of the body and each `return` return
`FINISHED`. The reload blocks follow the body inside the range of its cleanup
handler, so each local keeps one slot and one `LocalVariableTable` entry, and a debugger sees the coroutine's locals
by name across resumes. The handle holds the resume slot, how the coroutine ended and the frame, which it drops at
the end unless the frame holds a result its owner can take, and then once the owner took or released it: an ended
handle is 24 bytes, whatever the frame was (milestone 10 design 4.1, 14). The scheduler (`internal.runtime.support.Scheduler`, one per VM) holds the clock, the tick number, the
engine's ticks per second and the live coroutines in start order; it calls resume methods through a `MethodHandles.exactInvoker` proxy, so no Java
code of the engine catches what a resume lets out, and it ends a coroutine whose resume let a throwable out as
trapped. While a transaction is open, it keeps a journal (`SchedulerJournal`, milestone 10 design 7.4) that every
change of its list, its counts and its frames records first, and which a rollback writes back, made at the first
such change so that a transaction without coroutine activity allocates none; a reload keeps one too, from its switch
on (5.13).

*(M10)* **Joins, results and ends.** `wait h;` and `wait f(args)` emit `frame.join(state, h, owned)` before
the spill: it traps `invalid argument` when `h` is the frame itself, returns `true` when `h` has finished, so the code
goes on without suspending, and otherwise records the join, appends the frame to `h`'s waiters and returns `false`,
after which the code spills and returns `SUSPENDED`. A join to a coroutine that ended without finishing, or by a frame
cancelled while it ran, flags the frame, which the scheduler ends as cancelled at once. `wait f(args)` calls the start
method with the module's **owning starter**, the second `CoroutineStarter` linkage entry of a module, whose frames keep
their result when they finish; a `start`'s frame drops it, since no one can take it. `return e` in a coroutine stores
the result through `finishInt`, `finishFloat` or `finishReference`, the first scalar the argument and the others read
from the return registers, as a callee returns a compound value; the statement after the join takes it with
`takeResultInt`, `takeResultFloat` or `takeResultReference`, which return the first scalar and write the others into
the registers, as a call returns them, or ends the join with `endJoin` for a result without scalars. The result scalars
are part of the frame's bytes, and those of a result a finished child holds stay in the VM size until its owner takes
or releases it. An end first takes from the frame its live waiters and its owned child, then drops its slot arrays and
only then releases what it held, so an ended frame references no waiter, child, joined coroutine or slot array however
a throwable leaves the scheduler, and its handle no longer references it. The waiters of a coroutine that finished during a tick go to the tick's work list,
resumed in start order (the sort charged `k ceil(log2 k)` steps for `k` live waiters); those of one that finished
outside a tick keep satisfied joins; those of one that ended otherwise, and the owned child, which no longer keeps its
result, go to the cancellation work list: both cascades are work lists. A throwable that leaves the tick drops its
list, whose waiters keep satisfied joins for the next tick; one that leaves the cancellations keeps their list, which
the repair at the next outermost host entry runs, after it completed a pending end and ended as trapped the
coroutines a throwable left running or in their start, neither ended nor listed (milestone 10 design 3.3); a
rollback forgets that work, its coroutines being as they were before it began. A waiter whose module is held keeps
a satisfied join, which the first tick that no longer holds it resumes.

*(After M10)* **The clock in ticks.** On an engine built with `ticksPerSecond(n)`, the scheduler's clock in seconds
stays 0 and its tick number is the clock: `advanceTick()` runs the same host entry as `advance` without adding
seconds, and `advanceTicks(count)` runs it `count` times, each a host entry with its own shares, ending after the
first tick that threw. A frame's wait is then a tick deadline (`WAIT_TICK`, a `long`): `suspendTicks(state, count)`
sets it to the suspension tick plus `count`, saturating at `Long.MAX_VALUE`, the tick that never comes, and makes a
count of at most 0 a `wait next`; `suspendFor(state, seconds)` converts the seconds first, with `TickClock.ticksOf`,
integer arithmetic on the bits of the `f32` that gives the nearest whole tick, a half rounded up, at least 1 (5.14). A
frame is ready in a tick after the one it suspended in whose number has reached its deadline. The binder knows the
engine's clock from the definitions (`GlobalScope.ticksPerSecond()`), so `wait n ticks` on a clock in seconds is
E0315 at compile time, and no code that runs checks the clock.

**A tick is a dispatch** (milestone 10 design 7.1): it pushes a tick record on the `DispatchStack` and handles a
coroutine's trap as the dispatcher handles a handler's without a listener: unwound to the resume's pin depth, counted
as a fault, charged in a metered VM, counted toward the allowance of the coroutine's **starting module**, which is
blocked for the rest of the tick at its eighth (its coroutines are held), and kept as a suppressed exception of the
tick's first trap, which `advance` throws at the end of the tick. A budget trap that spent the call's budget ends the
tick at once. A coroutine whose function's module or starting module is disabled is held; `start` of a disabled
module's coroutine traps `module disabled` through the start method's slot, as a call does. A failed installation
cancels the coroutines its module started and those of the functions it retired, and `Vm.cancelCoroutines(module)`
cancels those a module started or whose function it defines.
