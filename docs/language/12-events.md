## 12. Events *(M6)*

The host declares event types on the engine, each with a payload type: a struct the host declares through the engine
builder, or a struct mapped to a Java record. A module handles events with a declaration or dynamically:

```
on EntityHit(hit) {
    if hit.damage > 10 { print("ouch"); }
}

var logging: Subscription = events.EntityHit.subscribe(fn(hit) => log(hit.damage));
logging.cancel();
```

- An `on` declaration is part of the module's code, not of its state: it is registered when the module is installed,
  and on hot reload or restore the module's declared handlers are replaced by those of the current code, in
  declaration order.
- `subscribe` returns a `Subscription`, a VM value that can be stored and is saved with the VM; the subscribed function
  value is saved with it ([design 5.12](../design/05-12-function-values-events-coroutines.md)).
- Handlers run in registration order, grouped by module load order; a handler added during dispatch first runs for
  the next event, and a handler removed during dispatch does not run again, including for the current event if it has
  not run yet. A trap in one handler does not stop the others unless the host asks for that.
