# Host events

## Declaring events

The engine declares the game's events, each with a path and the types of its parameters; scripts cannot declare
their own. This page's game has two:

```java
static Engine engine() {
    return Engine.builder()
            .declareClass(Hit.class)
            .declareEvent("combat.hit", ScriptType.of(Hit.class))
            .declareEvent("quest.completed", ScriptType.STRING, ScriptType.I32)
            .build();
}
```

A parameter is an `i32`, `i64`, `f32`, `bool`, `string`, a declared class or a record declared as a struct, never
nullable. Events have a namespace of their own, which scripts reach as `events.combat.hit`, so an event's path never
conflicts with a global of the same name. The [events](events.md) page shows how scripts handle, raise and subscribe to
them.

## Raising an event

The game raises an event through an interface of its own, whose one method takes the event's Java types and returns
`void`:

```java
public interface HitEvent {

    /// Raises the event.
    void raise(Hit hit);
}
```

`vm.event` implements it once, with the Java types of the parameters: `int` for `i32`, `long` for `i64`, `float` for
`f32`, and so on. Each call then runs the handlers and returns once all of them have:

```java
Combat(Vm vm) {
    this.vm = vm;
    hitEvent = vm.event("combat.hit", HitEvent.class);
}
```

An event has no result: handlers notify, they do not answer. When the game wants the scripts' say, as armour softening
a blow, it passes an object they act on, and reads it once the raise returns:

```java
int strike(String target, int damage) {
    var hit = new Hit(target, damage);
    hitEvent.raise(hit);
    return hit.damage();
}
```

`vm.raise` takes boxed arguments instead (an `Integer` for an `i32`, a `Long` for an `i64`), for tools and tests, or for
events raised now and then:

```java
void complete(String quest, int reward) {
    vm.raise("quest.completed", quest, reward);
}
```

A typed raise allocates nothing when the event takes no record; a record argument is read before any handler runs.
A raise is a call into the VM: on the VM's thread, like every other.

## The order of handlers

Handlers run module by module, in the order the modules were installed, and in a module in the order they are written;
subscriptions run in the order they were made, after the declared handlers of their module. Here the game strikes
Oksana for 12, then completes the wolf hunt:

```script fixture=Battle
// module: armor
on combat.hit(hit) {
    hit.reduce(3);
}

// module: shield
on combat.hit(hit) {
    if hit.target() == "Oksana" {
        hit.reduce(hit.damage() / 2);
    }
}

on combat.hit(hit) {
    print("${hit.target()} takes ${hit.damage()}"); // expect: Oksana takes 5
}

on quest.completed(quest, reward) {
    print("${quest}: ${reward} gold"); // expect: Wolf hunt: 50 gold
}
```

The armour takes 3 off, then the shield halves what is left. A reload keeps a module's place, so its handlers keep
theirs. A script's own `events.quest.completed.raise(...)` runs the same handlers, at once, in the middle of the
script; so does a host function that raises an event while a script runs.

## When a handler traps

A trap ends its handler, not the raise. By default the other handlers still run, then the raise throws the first trap,
with the later ones as suppressed exceptions; [`ScriptTrap.subscriber()`](api:be.imgn.script.ScriptTrap) names the
module whose handler it was:

```script trap fixture=Battle
// module: armor
on combat.hit(hit) {
    hit.reduce(100 / (hit.damage() - 12)); // expect trap: integer division by zero
}

// module: log
on combat.hit(hit) {
    print("${hit.target()} takes ${hit.damage()}"); // expect: Oksana takes 12
}
```

What the handlers did before the trap stays done, as for every trap, and the `quest.completed` raise after it never
happened, since the trap left the game's `strike`. A game that would rather go on decides itself, with an
[`EventTrapListener`](api:be.imgn.script.EventTrapListener), called once per handler that traps; returning goes on with
the next handler, throwing stops the raise. This one logs each trap, and disables a module at its third fault:

```java
void forgiveTraps() {
    vm.setEventTrapListener((event, trap) -> {
        faults.add(event + ": " + trap.getMessage());
        if (vm.faultCount(trap.moduleName()) >= 3) {
            vm.disableModule(trap.moduleName());
        }
    });
}
```

```script fixture=Forgiving
// module: bounty
let bonus = ["Wolf hunt": 5];

on quest.completed(quest, reward) {
    print("${quest} pays ${reward + bonus[quest]}");
}

// module: journal
on quest.completed(quest, reward) {
    print("Journal: ${quest}");
}

// The game completes five quests; the bounty traps from the second on, and is disabled at its third fault:
// expect: Wolf hunt pays 15
// expect: Journal: Wolf hunt
// expect: Journal: Lost ring
// expect: Journal: Old mill
// expect: Journal: Bandit camp
// expect: Journal: Dark tower
```

[`vm.faultCount`](api:be.imgn.script.Vm) counts the traps of a module since the VM was created. A disabled module's
handlers are skipped, its coroutines wait, and every call of its functions traps with `module disabled`, while its
variables keep their values and are saved; `enableModule` turns it back on, and must come before a reload of the fixed module, which a disabled module refuses.

A handler that raises its own event runs again, nested, and endless nesting ends with `call depth exceeded`. Handlers
and subscriptions are state: a save holds the subscriptions, and a restore lists them again in their order.

The reference has the full rules: [events](../../../../docs/language/12-events.md).
