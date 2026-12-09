## 13. Coroutines *(M10)*

```
coroutine fn openingScene(hero: Npc) {
    say(hero, "Where am I?");
    wait 2.0;
    say(hero, "I should find the village.");
    wait until questFlags.villageFound;
}

let scene: Coroutine = start openingScene(currentHero);
```

A `coroutine fn` may suspend with `wait seconds;`, `wait until condition;` or `wait next;` (one host step). `start`
launches a coroutine and returns a `Coroutine` handle (to query or cancel it); the coroutine then runs when the host
advances the VM's coroutine scheduler. Suspended coroutines are part of the saved VM state. Only `coroutine fn` bodies
may contain `wait`, and a coroutine can call ordinary functions but not wait inside them. A suspended coroutine whose
code changed since it was saved or reloaded follows [design 5.12](../design/05-12-function-values-events-coroutines.md).
