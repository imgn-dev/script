## 12. Events *(M6; restore and reload M7; limits and fault isolation M8)*

An **event** is something the host or a script announces, such as a hit or a tick, that any number of handlers react
to. The host declares events on the engine; modules handle them with declared handlers or with subscriptions made at
run time; the host and scripts raise them.

### 12.1 Declaring events

Events are declared by the host, on the engine, with a path and parameter types:

```java
Engine.builder()
        .declareClass(Creature.class)
        .declareEvent("entityHit", ScriptType.of(Creature.class), ScriptType.I32)
        .declareEvent("player.enteredArea", ScriptType.STRING)
        .build();
```

The path follows the rules of global paths (11.1) in a separate namespace, reached in scripts through `events`:
`events.entityHit`, `events.player.enteredArea`. A path is an event or a namespace of events, never both. The parameter
types are those of a host function's parameters: `i32`, `i64`, `f32`, `bool`, `string`, declared classes and records
declared or mapped as structs, all non-null, in at most 252 parameter slots (one per value, two for an `i64`, at least
one per parameter). An event has no result: it notifies, it does not ask. Events are shared by every VM of the engine
and fixed; scripts do not declare events (a module that wants to notify others exports a function, or a list of function
values).

*(after M10)* A host can give an event a description, which the engine lists with its path and parameter types
(`declareEvent("player.enteredArea", List.of(ScriptType.STRING), "Raised when a player enters an area.")`,
[design 5.15](../design/05-15-declared-java-classes.md)); it is documentation only, and changes nothing a script sees.

### 12.2 Declared handlers

```
event-handler = "on" , path , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" , block ;
```

```
on entityHit(target, damage: i32) {
    if damage > 10 { print("ouch"); }
}
```

- A handler is declared at the top level of a module only, not in a function or a snippet (`event handlers can only
  be declared at the top level of a module`). A module may declare several handlers for one event, and a handler is
  never exported.
- Its parameters take the event's types; a written type must be the event's. An unknown event is a compile error (`no
  event named 'entityHit' is declared`), and so is another parameter count (`event 'entityHit' has 2 parameters, but
  this handler takes 1`).
- The body is a function body without a result (`return;` is allowed), and its parameters are immutable bindings of
  the raise's arguments: a struct argument is the handler's own copy, a Java object the same object. A handler is not a
  value and has no name to call it by. In a stack trace its frame is named `on entityHit` (`on player.enteredArea`), and
  a lambda in it `on entityHit.<lambda>`.
- A module's declared handlers are registered when its initialiser returns, in declaration order, so they never see the
  raises of the module's own initialiser; a module whose installation fails registers none. They are part of the
  module's code, not of its state, and a save does not hold them. *(M7)* A restore registers the current code's handlers
  of each module, in declaration order, once its new variables are initialised; a hot reload removes a reloaded module's
  handlers and registers those of its new version the same way, at the module's place in the dispatch order.
  Subscriptions (12.3) are state: a restore brings back the saved ones, active or cancelled, in their saved order, with
  their handlers bound to the current code (6.11), and a reload keeps every subscription and every handle to it, its
  handler running the new code. *(after M10)* A save of chosen modules holds the subscriptions those modules own only;
  a module left out subscribes again when its initialiser runs on the restore, and a save whose state holds an active
  subscription of a module left out, in a variable, an element or a capture, is refused.

### 12.3 Subscriptions

```
var logging: Subscription = events.entityHit.subscribe(fn(target, damage) => log(damage));
logging.cancel();
```

- `events.e.subscribe(f)` takes a function of exactly the event's function type (`fn(Creature, i32)`), and a lambda
  takes its parameter types from it. It returns a `Subscription` (4.1), and the subscription is active from its return.
  It runs no script code. It is a call allowed only in a module's code, never in a snippet (`'subscribe' can only be
  called in a module's code`).
- `s.cancel()` ends the subscription; cancelling one that has ended does nothing. A `Subscription` is a handle: its
  copies refer to the same subscription, and cancelling through one cancels it for all. Dropping every copy does not
  cancel it: the event, not the handle, holds the handler.
- A subscription is owned by the module whose code calls `subscribe`, wherever the function comes from. A subscription
  that a module's initialiser made is cancelled if that installation then fails, and so is any subscription whose
  handler is a function value of the failed module (section 2).
- The subscription holds its function value, captures included, until it is cancelled: subscribing a lambda that
  captures a list keeps the list as it was.
- `events.e` alone is not a value (`'events.entityHit' is an event, not a value`), nor is `events.e.subscribe`; an
  event's only members are `subscribe` and `raise`.
- *(M8)* In a metered VM, a module owns at most `maxSubscriptions` active subscriptions, 65,536 by default, all
  events together; declared handlers do not count. The `subscribe` past the cap traps `too many subscriptions (limit
  N)`, before anything changes; a cancel frees one. The count is state: a reload keeps it, a rolled-back reload,
  action or installation gives back what it took, and a metered restore refuses a save in which a module owns more
  than the cap, the VM unchanged and usable. `vm.setLimits` refuses a cap below a module's count.

### 12.4 Raising

From a script, `events.e.raise(arguments)` is a statement: the arguments are evaluated left to right, each of its
parameter's type, then the event is dispatched, then the statement completes. It is allowed anywhere, in snippets and
handlers included. It runs script code, so it follows the rules of calls: it may change a collection a `for var` loop
pins, which then traps (9.6).

The host raises an event through an implementation of a functional interface whose method's types are the event's
(`vm.event("entityHit", EntityHit.class).hit(orc, 3)`), which allocates nothing beyond what the handlers allocate,
record parameters included, since the host builds the records; or with boxed arguments
(`vm.raise("entityHit", orc, 3)`). Both are calls into the VM, on its thread; a raise from Java code a script called
is a nested call ([design 2](../design/02-public-api.md)).

*(M8)* In a metered VM, a host raise that is the outermost call, or one a transaction's action makes directly, gives
each module whose handlers it runs a **share** of its own, a whole execution and allocation budget, which the
module's handlers of that raise spend together, whatever they call or raise inside. A module that spends its share is
stopped: its later handlers of that raise are skipped, one fault is counted for it, and the other modules' handlers run
on their own shares. A script raise, and a host raise nested in a call, runs its handlers on the budget of the call
that raises, and is charged one step per 16 handlers it scans, skipped ones included.

### 12.5 Dispatch

| Question                       | Rule                                                                              |
|--------------------------------|-----------------------------------------------------------------------------------|
| which handlers run             | the active handlers when the dispatch begins, less those cancelled since          |
| in what order                  | by module, in the order the modules were installed; in a module, its declared    |
|                                | handlers in declaration order, then its subscriptions in subscription order      |
| a handler subscribes           | the new handler first runs for the next raise, a nested one included              |
| a handler cancels              | the cancelled handler runs no more, in this dispatch and every enclosing one      |
| a handler raises an event      | a nested dispatch, which runs to its end inside the handler                       |
| a handler traps                | its call ends, and the other handlers run, unless the host's listener stops them  |
| a module's ninth trap          | *(M8)* never happens, in every engine: after a module's eighth reported trap in   |
|                                | one dispatch, its later handlers of that dispatch are skipped                     |
| a handler overflows the stack  | `call depth exceeded` ends the dispatch and leaves the raise, without calling the |
|                                | listener or the later handlers; *(M8)* in a metered engine, the counted depth     |
|                                | traps first, an ordinary handler trap                                             |
| a module is disabled           | *(M8)* its handlers, and other modules' handlers whose function is its, are       |
|                                | skipped, from the next handler on, even in a dispatch already running             |

Modules loaded together install in an order their names and imports fix, whatever the order the host lists them in
(11.3): each after the modules it imports, the one whose name sorts first among those free to come next. So the same
scripts run their handlers in the same order on every machine, folder listing and save, and a game that loads a
folder of scripts replays the same way. Modules loaded one at a time install in the order of the host's calls.

*(M7)* A reloaded module keeps its place in that order, and a restored VM orders its modules as the saved VM did,
modules new to the save after them, so it runs handlers in the order the saved VM would have.

A handler that raises its own event recurses, until `call depth exceeded`. A module installed during a dispatch
handles the next raise.

**Traps in handlers.** A trap in one handler does not stop the others unless the host asks. The host sets a
**listener** on the VM (`vm.setEventTrapListener`), which receives each handler trap, with the event's path, once the
handler's frames are unwound: returning goes on with the next handler, and throwing stops the dispatch, the exception
leaving the raise (from a script's raise, an exception other than a trap becomes a `java exception` trap at the raise's
line). Without a listener, every handler runs, then the first trap leaves the raise, with the later ones attached to it
as suppressed exceptions: no trap is silent, and every handler ran. A trap leaves nothing pinned or lent (15).
`call depth exceeded` in a handler is not such a trap: a stack overflow ends the whole dispatch, and the raise, without
reaching the listener, as it ends any call (15). *(M8)* In a metered engine, the counted call depth traps before the
stack ends, and that trap is an ordinary handler trap.

*(M8)* Each trap a dispatch reports costs the current budget 8,192 steps and 2,048 bytes, once per VM, and counts
toward its module's allowance of 8 per dispatch. A raise without a listener keeps the first trap and 63 later ones as
suppressed exceptions, and counts the rest in the first trap's `omittedTraps()`; `subscriber()` names the module
whose subscription or declared handler threw it. *(after M10)* Each handler trap names the handler as its
`entryPoint()` (15): the declared handler (`on entityHit`, one for all of a module's handlers of the event) or the
function or lambda subscribed, whether the host or a script raised the event. In a script raise, a handler that spends the call's budget leaves the
raise at once with its budget trap, the dispatch's earlier traps attached as suppressed exceptions, as any budget trap
leaves a call. The listener's own calls into the VM run on a share of their own.

*(M10)* A tick of `vm.advance` or `vm.advanceTick` is a dispatch too, whose handlers are the coroutines it resumes (13.5):
their traps are counted and kept as a listener-less raise keeps its handlers', against the allowance of the module that
started each coroutine, and the event trap listener does not receive them.

A subscription whose handler is a lambda of a module that calls a function value of a failed installation stays
active, since the lambda is its own module's: it traps with `function unavailable` at each raise, reported as above
(section 2). Its owner cancels it.
