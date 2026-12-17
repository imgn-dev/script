# Events

## Handling an event

An event is something that happens in the game, such as an enemy killed or an area entered, that any number of
scripts may react to. The game [declares its events](host-events.md), with the types of their parameters, and raises
them; a script handles one with an `on` declaration at the top level of a module:

```script fixture=Hunt
var experience = 0;

on player.enteredArea(area) {
    print("Entering ${area}");
}

on enemyKilled(kind, xp) {
    experience += xp;
    print("${kind} slain, ${experience} xp");
}

// The game raises player.enteredArea, then enemyKilled three times:
// expect: Entering the hills
// expect: wolf slain, 12 xp
// expect: wolf slain, 24 xp
// expect: bear slain, 64 xp
```

On this page, the game declares `enemyKilled(string, i32)`, `player.enteredArea(string)` and `questCompleted(string)`.
A handler's parameters take the event's types, which may also be written (`on enemyKilled(kind: string, xp: i32)`).
The compiler checks the name and the parameters against the declaration:

```script invalid fixture=GameEvents
on enemyKilled(kind) { // expect error E0308: event 'enemyKilled' has 2 parameters, but this handler takes 1
    print(kind);
}

on enemyDied(kind, xp) { // expect error E0307: no event named 'enemyDied' is declared
    print(kind);
}
```

A module may have several handlers for one event, and many modules may handle it: each runs, module by module in the
order the modules were installed, and in a module in the order they are written. A handler has no name and returns
nothing; an event notifies, it does not ask for an answer.

A module's handlers start to listen once its top-level statements have run, so they never see an event raised by
those statements.

## Raising an event

A script raises an event with `events.name.raise(arguments)`. The handlers run at once, in the raise, and the statement
after it runs once they have all returned. Scripts cannot declare events of their own: a module that wants to tell
others about something raises one of the game's events, or calls functions they gave it.

## Subscriptions

A handler declared with `on` listens for the life of the module. To listen for a while, as a quest does while it is
active, a script **subscribes** a function and keeps the `Subscription` it gets, whose `cancel()` ends it:

```script fixture=Hunt
var wolvesLeft = 2;
var tracking: Option<Subscription> = None;

fn onKill(kind: string, xp: i32) {
    if kind != "wolf" {
        return;
    }
    wolvesLeft -= 1;
    print("A wolf falls, ${wolvesLeft} left");
    if wolvesLeft == 0 {
        if let Some(subscription) = tracking {
            subscription.cancel();
        }
        events.questCompleted.raise("Wolf hunt");
    }
}

on questCompleted(quest) {
    print("Quest completed: ${quest}");
}

tracking = Some(events.enemyKilled.subscribe(onKill));

// expect: A wolf falls, 1 left
// expect: A wolf falls, 0 left
// expect: Quest completed: Wolf hunt
```

The bear killed after the wolves reaches no handler of this module: the subscription was cancelled. The function
subscribed may be a named function or a lambda, whose parameter types then come from the event
(`events.enemyKilled.subscribe(fn(kind, xp) => print(kind))`). A subscription stays active until it is cancelled, even
when nothing holds its `Subscription` any more. Subscriptions are state, like module variables: they are saved with
the game and survive a reload of their module, running its new code.

## When a handler traps

A trap in a handler ends that handler only: the other handlers of the event still run. Then the trap reaches whoever
raised the event, the game or the script, unless the game chose to [collect handler traps
itself](host-events.md#when-a-handler-traps):

```script trap fixture=GameEvents
on questCompleted(quest) {
    let rewards = ["Wolf hunt": 50];
    print("${quest} pays ${rewards[quest]} gold"); // expect trap: key not found
}

on questCompleted(quest) {
    print("${quest} is done"); // expect: Lost ring is done
}

// module: quests
events.questCompleted.raise("Lost ring");
```

A handler that raises its own event runs again, nested, and endless nesting ends with a trap, `call depth exceeded`.

The reference has the full rules, the order of handlers in every case included:
[events](../../../../docs/language/12-events.md).
