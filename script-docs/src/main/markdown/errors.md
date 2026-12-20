# Errors and limits

## Compile errors

A script is checked in full when the game loads it, and every mistake found is reported, not only the first:

```script invalid
fn price(item: string) -> i32 {
    return item.length * 10;
}

let total: i32 = price("rope") + 2.5; // expect error E0202: operator '+' cannot be applied to 'i32' and 'f32'
print(totl); // expect error E0201: unknown name 'totl'
```

Each diagnostic has a code, a place (the source, the line and the column) and a message. On one line, as a log shows
it:

```text
shop.script:5:18: error E0202: operator '+' cannot be applied to 'i32' and 'f32'
shop.script:6:7: error E0201: unknown name 'totl'
```

And with the source line, as a console or an [editor](tooling.md#an-editor) shows it:

```text
error[E0201]: unknown name 'totl'
 --> shop.script:6:7
  |
6 | print(totl);
  |       ^^^^
```

The source is named as the game loaded it, folders included: an error in `monsters/skeleton.script` reads
`monsters/skeleton.script:4:9`, and a trap's frames name the same file and the module `monsters.skeleton`, so two
scripts of the same file name in different folders are never confused.

The code is what to look up: the [diagnostics](../../../../docs/DIAGNOSTICS.md) page explains each one, with an
example, and codes never change meaning. The message may be reworded between versions. Codes are grouped by stage:
`E00xx` for characters and literals, `E01xx` for syntax, `E02xx` for types and names, `E03xx` for modules, the global
scope, events and coroutines. A tool that shows or filters them gets the same list from the library, each code with
its severity and a short title such as `unknown name`: `codes()` of
[`Diagnostic`](api:be.imgn.script.Diagnostic).

A module with a compile error is not loaded at all: none of its code runs, and a reload with an error leaves the old
version running. One mistake usually gives one diagnostic: an expression whose type cannot be computed is not reported
again by every expression that uses it.

## Warnings

A warning points at code that compiles but is probably not what was meant. The module loads anyway:

```script
fn heal(hp: i32, amount: i32) -> i32 {
    let hp = hp + amount; // expect warning W0001: 'hp' shadows a parameter
    return math.min(hp, 100);
    print("healed"); // expect warning W0002: unreachable code
}

let report = heal(90, 20);
print(report); // expect: 100
```

The warnings are W0001 (a local hides a parameter), W0002 (unreachable code), W0004 (a `match` arm that can never be
chosen), W0005 (a pattern name that looks like a constant), W0006 (a `Result` that is never read), W0007 (a loop whose
body changes the collection it iterates), W0008 (a lambda that keeps an old value of a local) and W0009 (a module's
`let` or `const` that it neither exports nor uses). W0003 says that more than 100 warnings were found.

## Traps

Some faults can only happen while the script runs: an `i32` division by zero, an index out of range, a missing map
key. Each is a **trap**: it ends the call the game made into the script, and the game [receives
it](embedding.md#calling-scripts) with the script's stack, module, function and position for each frame:

```script trap
fn share(gold: i32, heroes: List<string>) -> i32 {
    return gold / heroes.length; // expect trap: integer division by zero
}

print(share(90, ["Oksana", "Dmytro", "Iryna"])); // expect: 30
print(share(90, []));
```

A script cannot catch a trap: there is no `try`. What the script changed before the trap stays changed, and the VM
stays usable: the next call from the game runs normally. The game decides what a trap means, such as logging it and
going on, or disabling the faulty mod.

Besides its stack, a [`ScriptTrap`](api:be.imgn.script.ScriptTrap) names two functions: `function()`, the one whose
code trapped, and `entryPoint()`, the one the game ran: the exported function it called, the event handler, the
coroutine, or the module's initialiser while it loads. Each is a
[`ScriptFunction`](api:be.imgn.script.ScriptFunction), a kind, a module and a name, equal for every trap of the same
definition, so a game can count faults per entry point:

```java
void report(ScriptTrap trap) {
    trap.entryPoint().ifPresent(entry -> faults.merge(entry, 1, Integer::sum));
    log.add(trap.entryPoint().map(Object::toString).orElse("?") + " failed in "
            + trap.function().map(ScriptFunction::name).orElse("?") + ": " + trap.getMessage());
}
```

A call of `shop.reward` that traps in its helper `share` logs `shop.reward failed in share: integer division by zero`.
The kinds of traps, like the diagnostic codes, are a stable list: a kind keeps its meaning, and later versions may add
kinds.

Each frame of the stack has a position, as a diagnostic has: the line, the column and the span of what its code was
running. The innermost frame's, `location()`, is the expression that trapped, here the `/` of `share`; the others are
the calls that led there. A game that loads mods can report a trap as it reports their compile errors: `diagnostic`
gives the trap as a [`Diagnostic`](api:be.imgn.script.Diagnostic) under a code of the game's, at that position, in the
source it lies in:

```java
void reportLoad(ScriptTrap trap) {
    log.add(trap.diagnostic("MOD01").map(Diagnostic::render).orElseGet(trap::render));
}
```

```text
error[MOD01]: integer division by zero
 --> shop.script:2:17
  |
2 |     return gold / heroes.length;
  |                 ^
```

That source may be another module's than the one being loaded, when the trap lies in a function the mod imports:
`moduleName()` names the module whose code trapped, and the outer frames the mod's call. A trap without a script
frame has no diagnostic, nor has a runaway recursion's whose source the VM cannot find, such as a snippet's.

A trap costs the game's thread a few microseconds: the script's frames are read from the stack down to the game's call,
not further. Its Java stack trace, which a `ScriptTrap` records as any exception does, costs more the deeper the game's
own stack is. A game that reads only the script's stack, such as one that runs many mods each frame, builds its engine
with light traps:

```java
var engine = Engine.builder().lightTraps(true).build();
```

Their `getStackTrace()` is empty, so a logger prints the message alone; the stack, the functions, the positions and the
diagnostic are the same.

A host function that rejects what a script passed it, such as a monster name the game does not know, throws a
[`HostFunctionException`](api:be.imgn.script.HostFunctionException): the trap's message is then the game's own, shown
at the script's call by `ScriptTrap.render()`:

```text
crypt.script:3:5: no monster named 'skeletn'
    at wave (crypt.script:3:5)
```

Any other Java exception traps with `java exception`, the message naming the exception. A game whose code must not
depend on the library names, on its engine builder, the exceptions that it throws for the script's author:
`plainTrapMessages(IllegalArgumentException.class)` gives the traps of those, and of their subclasses, their message
alone too, from a host function or from a method of a declared class. The
[reading content](content.md#reporting-a-bad-value) page shows both sides.

Failures that a script should handle are values instead: a lookup that may find nothing returns an `Option`
(`list.get(i)`, `map.get(key)`, `i32.parse(text)`), and an operation that may fail returns a `Result`, which the
compiler does not let the caller ignore. The traps a script meets most are these:

| Trap | Cause | Instead |
|---|---|---|
| `integer division by zero` | `/` or `%` of an integer by zero | test the divisor |
| `integer overflow` | `+`, `-`, `*` or unary `-` of integers whose result does not fit, `i32.max + 1` | a wider type, `i64`, or a wrapping form, `math.wrappingAdd`, where going round is meant |
| `index out of bounds` | `list[i]`, `substring` outside the range | `list.get(i)` |
| `key not found` | `map[key]` for an absent key | `map.get(key)`, `map.contains(key)` |
| `collection modified during iteration` | a collection grows or shrinks in its `for var` | change it after the loop |
| `collection is borrowed` | a collection changes while a call or a loop reads it | change it before or after |
| `invalid argument` | `random.nextI32(0)`, `List.filled(-1, x)`... | check the argument |
| `call depth exceeded` | a recursion that does not end | a loop, or a base case |

Every trap is listed in the reference, in [runtime errors](../../../../docs/language/15-runtime-errors.md).

## Limits

A game that runs scripts it does not trust, such as mods, can run them under [**limits**](limits.md): steps of execution
per call, bytes allocated per call, the size of the VM's data, the depth of calls, the length of collections and
strings, the number of subscriptions and of coroutines per module. The game sets them; a script sees them only when it
passes one, as a trap whose message gives the limit:

```script trap fixture=Metered
var visitors: List<string> = [];

for i in 0..2000 {
    visitors.add("pilgrim ${i}"); // expect trap: collection too large (limit 1000 elements)
}
```

An endless loop in a mod traps with `execution budget exceeded` instead of freezing the game, here past 100,000
steps, at the loop's head, where its iterations are charged:

```script trap fixture=Metered
var turns = 0;
while turns >= 0 { // expect trap: execution budget exceeded (limit 100000 steps)
    turns += 1;
}
```

The charges are the same on every machine, so a call that passes a limit traps at the same place everywhere. A
module whose code keeps trapping can be [disabled by the game](limits.md#deciding-what-a-mod-deserves): calling its
functions then traps with `module disabled`, and its event handlers and coroutines stop.

Without limits, nothing is counted and nothing costs extra; a runaway recursion still ends with `call depth
exceeded`.

The reference has the details: [runtime errors](../../../../docs/language/15-runtime-errors.md) and the
[diagnostics](../../../../docs/DIAGNOSTICS.md).
