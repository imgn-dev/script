# Milestone 6: Modules, functions as values, events — design

Milestone 6 lets scripts be split into modules that share selected definitions, gives functions the status of values,
and connects scripts to the host's events. It delivers what the brief lists for it:

1. **module isolation with imports and exports**: `export` on every kind of top-level declaration, `import` and
   `from ... import`, load order, cycles, and what a module can never see (section 6);
2. **the global scope rules**: modules publishing definitions into the global scope with `export global`, conflicts,
   and the host's permission to replace a definition (section 7);
3. **per-module attribution**: which module defined a name, which module a trap came from, which module owns each
   handler (section 8);
4. **function values and anonymous functions**: function types, lambdas capturing by value, named functions as
   values, calls through function values, and the operations of lists and arrays that take a function (sections 1 to
   4);
5. **event registration and dispatch**: events declared by the host on the engine, handlers declared with `on` or
   subscribed at run time, dispatch from the host and from scripts, ordering, changes during dispatch and traps in
   handlers (section 9);
6. **script functions as Java functional interfaces**: a function value passed wherever a declared functional
   interface is expected (section 5).

The language reference drafts most of the syntax (`docs/language/`: 6.11 lambdas, 11.3 modules, 12 events, 16 the
grammar) and the design drafts the runtime (`docs/design/`: 5.5 calls, 5.8 modules and the global scope, 5.12 function
values and events). This document decides what they leave open, and section 18 lists where it departs from them and how
it honours each promise earlier documents make to milestone 6. It cites milestone 5's design as "M5 *n*", milestone 4's
as "M4 *n*", the language reference as "language *n*" and the design as "design *n*".

**Scope.** Not in M6: saving function values, subscriptions and module state, hot reload, and unloading or replacing a
module (M7; M6 computes the stable identities M7 binds by, 1.6); fault counts and disabling a module (M8); time spent
per module, inspection and change notifications (M9, section 8 says why); coroutines (M10). Section 17 lists what each
later milestone takes over. **The riskiest part is section 3**, the ownership of function values: a closure that
captures a collection is a new kind of counted holder, and a scoped value (F11) is a borrowed object that a missed
retain would let outlive its arena entry. Milestone 5 needed three design rounds because its counting
rules were unsound; section 3 therefore states its rules as amendments of M5's numbered rules, applies them construct by
construct in one table, argues acyclicity explicitly, and lists the adversarial cases, and the plan extends
`VmInvariants` and the borrow checker before any rule is implemented (14).

## 1. Function types and lambdas

### 1.1 Function types

```
type = ... | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
```

`fn(i32, i32) -> bool` is the type of functions taking two `i32` and returning a `bool`; `fn(Enemy)` returns nothing;
`fn()` takes and returns nothing. The parameter types are those a function parameter may have, and the result those a
function may return; `->` binds to the right, so `fn(i32) -> fn(i32) -> i32` returns a function.

- **Equivalence.** Function types are structural (`docs/language/04-types.md` 4.2): two are equal when their parameter
  types are equal in order and their results are equal (or both absent). They are **invariant**: a `fn(Hero)` is not a
  `fn(Entity)` and the reverse, even though a `Hero` is an `Entity`, as for type arguments (language 4.2). A lambda
  literal takes its types from the type expected where it stands (1.2), which covers the cases where variance would
  help.
- **Where they can be used.** Anywhere a type can be written: locals, parameters, results, struct and variant fields,
  `Option` and `Result` payloads, collection elements and map values, module variables, exported and published
  variables. Not: map keys (E0283, they have no `==`), a nullable form (`fn()?` is E0253; use `Option<fn()>`), a
  snippet's result (E0279), a global variable the host defines (no `ScriptType` names a function type), or the
  signature of an exported function the host calls (`vm.function` and `vm.call` throw `IllegalArgumentException`, as
  for collections).
- **No `==`, no text form.** Function values have no `==` (E0202) and no text form (E0205, E0232), and neither have
  structs, sum types and collections holding them (`docs/language/06-expressions.md` 6.3 already says so). In
  patterns, a function value is matched only by a binding or `_`.
- **Recursion.** A function type is a reference: a struct may hold a function returning that struct without being
  E0257, and E0259 counts a function type as one level, as for collections.
- **Size.** A function value is called through its handle with `invokeExact(value, arguments...)`, so a function type
  takes at most 253 parameter slots, one per value of its parameters (a struct takes one per field at any depth):
  E0258 (`... has too many parameter slots: 254, the limit is 253`) where a type is written, a named function is taken
  as a value or a lambda is written (plan amendment 105). A struct or sum type whose fields hold such a function
  type is E0258 at its name, the parameters of a type of its own recursive group counting all their values once
  the group's sizes are known: `Option<fn(Node, Node)>` in a field of a `Node` of 127 values (plan amendment 116).
- **Values.** A function value is immutable. Copying it shares it, and nothing can observe the sharing, so function
  values follow the value semantics of the language without copy-on-write.

### 1.2 Lambdas

```
lambda           = "fn" , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" ,
                   [ "->" , type ] , ( "=>" , expression | block ) ;
lambda-parameter = identifier , [ ":" , type ] ;
```

```
let double = fn(x: i32) => x * 2;                     // fn(i32) -> i32
let isDead: fn(Enemy) -> bool = fn(e) => e.hp <= 0;   // parameter type from the expected type
let report = fn(name: string, hp: i32) {
    print("${name}: ${hp}");
};                                                     // fn(string, i32)
enemies.removeWhere(fn(e) => e.hp <= 0);
```

Typing rules:

1. **Parameter types** are written, or taken from the **expected function type**: the type expected where the lambda
   stands, in the positions M4 and M5 already define (a variable with a written type, an argument of a script function,
   method or operator, of a member of 4.1, of `subscribe` (9.3), of a Java parameter whose type is a functional
   interface (5.1), a returned value, a field's value, an element of a collection literal with an expected type, an
   assigned value). A written type must equal the expected one (E0210). A lambda without written types and without an
   expected type is E0290 (`the parameter types of this lambda cannot be inferred; write them, as in 'fn(x: i32) =>
   ...'`); a parameter count that differs from the expected type's is E0291 (`this lambda takes 1 parameter, but
   'fn(i32, i32) -> bool' takes 2`).
2. **Result.** With `-> R`, an expression body must be assignable to `R` and a block body returns `R` on every path
   (E0222, naming the lambda as `lambda`). Without `-> R`, the result is the expected function type's when there is
   one; otherwise an expression body's type, or no result when the expression has none (a call of a function without
   a result: `fn(e) => log(e)`), and a block body has no result.
3. **Body.** A block body is a function body: `return` returns from the lambda, and `break` and `continue` cannot leave
   it (E0217); `wait` is not allowed (it is not a `coroutine fn`, M10). An expression body extends as far to the right
   as possible, like the body of a `match` arm: `fn(x: i32) => x == 1 || x == 2` is one lambda; to call a lambda at
   once, parenthesise it: `(fn(x: i32) => x * 2)(3)`.
4. **Position.** A lambda is a primary expression and may appear wherever an expression may, under the restrictions
   of head expressions (language 16: a block body in the head of `if`, `while`, `for` or `match` needs parentheses or an
   argument list around it). At the start of a statement, `fn name(` stays E0106 (`functions can only be declared at
   the top level of a module`), while `fn(` starts a lambda; a statement made of a lambda alone is E0206.
5. **Constants of function type.** A lambda that captures nothing is a constant expression, and so is a name that
   denotes a named function (of the module, of an imported module, or a published path) or another constant of
   function type; so is a construction, a variant or a field of a constant whose function-typed parts are such
   expressions. Each of these values is immortal (F3), so a constant of function type has no storage, like every
   constant: each use compiles to the value's linkage constant (`FunctionConstant`, or `GlobalFunctionValue` for a
   published path). Anything else of a function type is E0226, as for any constant: a lambda that captures (in a
   constant declared in a block), a call, a variable. An exported or published constant of function type is not folded
   into other modules, which cannot name a private function or another installation's lambda: they link the exporting
   installation's value (`FunctionConstant` with the module, 6.6), and its interface fingerprint covers its value, each
   function part by its identity (6.5, plan amendment 63).

### 1.3 Captures

A lambda **captures** the locals its body mentions that are declared outside it: local variables (`let` and `var`),
parameters, `self`, loop variables, pattern bindings, `for var` aliases, and the parameters and captures of enclosing
lambdas. It captures **by value**: when the lambda expression is evaluated, the current value of each captured local
is copied into the function value. Nothing done to the local afterwards reaches the function, and the function cannot
change the local:

```
var count = 3;
let show = fn() => print(count);    // warning W0008 (below)
count = 4;
show();                              // 3
```

- Captured names are immutable in the body: assigning one, calling a changing method on one or iterating one with
  `for var` is E0216 (`cannot assign to 'count' because it is captured by value`).
- A captured alias is a copy of its element at that moment; the function never writes through it.
- **Module variables, imported modules' exported variables, global variables and host arrays are not captured.** A
  lambda reads and writes them as they are when it runs, as a named function of the module does: they are the VM's
  state, not values of the scope that created the lambda. Constants are folded.
- **Loop variables** are fresh in each iteration, so `for i in 0..3 { actions.add(fn() => print(i)); }` captures 0, 1
  and 2.
- **Warning W0008** (`'count' is captured by value here and changed afterwards; the lambda keeps the value it had when
  it was created`) when a captured `var` local is changed (an assignment, compound assignment, changing method, element
  or field write rooted at it, or a `for var` over it: the "changes" of M5 R3) at a point that can run after the
  lambda is created: lexically after it in the local's scope, or anywhere in a loop that encloses both and lies in the
  local's scope. Java's alternative (only effectively final locals can be captured) rejects code whose meaning is
  clear; the warning flags the case that can surprise.
- **Collections** are captured as any value: the function holds the collection as it was, sharing its storage until
  one side changes it (copy-on-write, M5 2.4). An allocating or direct lambda that captures a collection a `for var`
  loop pins copies it, as every store of a pinned collection does (M5 3.1 rule 5); a scoped lambda (2.2) holds it for
  the call, uncounted or lent, and E0289 keeps the call's later operands from writing it through the loop's alias (F11
  rule 3); an inlined lambda reads it in place. Section 3 gives the counting rules.

### 1.4 Named functions as values

The functions a module declares are values of their type: `let f = square;`, `enemies.removeWhere(isDead)`,
`handlers.add(onDeath)`. So are the exported functions of imported modules (`combat.applyDamage`, or the name imported
with `from`) and the functions modules publish into the global scope (7.2). A named function's value captures nothing.

Which function a value runs depends on the name it was taken through. Through a module's own name, an import or a `from`
import, the value is the **module's function**: it runs that function's code for as long as the installation exists.
Through a **global path** (a function a module published, 7.2), the value is the **path's**: it runs whatever the path
names when it is called, so it follows a replacement (7.3) exactly as a call by the path does, and `spawnWave(3)` and
`f(3)` never disagree. A module that publishes a function and takes it as a value by its own name gets its own function.

Not values, still E0207 (`'dice.roll' is a function and must be called; to use it as a value, wrap it in a lambda`):
methods and operator definitions of structs and sum types, host functions, the built-in functions (`print`, `math.*`,
`random.*`, the conversions, `i32.parse`, `f32.parse`) and methods of Java classes. These have several forms or the Java
boundary's semantics; the lambda that wraps one costs nothing when it is inlined or captures nothing (2.2), so a second,
implicit way to make the same value would only add rules.

**Initialisation check.** E0239 (`docs/language/02-source-files-and-modules.md` 2) follows a call graph in which a
function *uses* the module variables its body uses and those its callees use. M6 adds two edges, since nothing bounds
when a function value runs: a function uses every module variable used by the bodies of the lambdas written in it, at
any depth, and by every named function of the module it takes as a value. Top-level code is such a body too. So taking
`f` as a value in top-level code counts as calling it, as that chapter promised, and

```
fn make() -> fn() -> List<i32> { return fn() => items; }
let f = make();          // error E0239: 'items' is used before its initialiser runs (through the call of 'make')
var items: List<i32> = [1];
```

is rejected, where `make`'s own body reads nothing. Calls through values have no static callee; these edges are what
keeps them from reaching an uninitialised cell.

### 1.5 Calls through function values

Any expression of a function type can be called: `f(x)`, `handlers[i](x)`, `self.onDone()`, `make()(x)`. A field of a
function type is called with the member syntax, which is unambiguous because the fields and methods of a struct share
one namespace (E0214). The callee is evaluated first, then the arguments left to right, each assignable to its
parameter type (language 4.4), then the call is made. A call of a function without a result is a statement only. A call
through a function value is a call that runs script code, for every rule that asks (M5 R3, W0007, E0289).

### 1.6 Identity

Every function a value can denote has an **identity**, which M6 computes and records with the function's slot (2.1)
and which M7 uses to bind saved values to the current code (design 5.12):

| Function           | Identity                                                                          |
|--------------------|-----------------------------------------------------------------------------------|
| a named function   | its module and name                                                               |
| a declared handler | its module, `on`, the event's path, its ordinal among the module's handlers of it |
| a lambda           | its module, its enclosing function's identity, its ordinal, and its fingerprint   |

A lambda's **enclosing function** is the named function, method (`T.m`), operator, handler, module initialiser (`<module
initialiser>`) or lambda whose body contains it directly; its **ordinal** counts every lambda literal written directly
in that body, in source order, whether it becomes a value, a scoped value, a direct lambda or inlined code (2.2), so
that a change in how the compiler treats one never shifts another's identity; its **fingerprint** is its parameter
types, the names and types of its captures, and a hash of its body's syntax tree: the first 64 bits of the SHA-256 of
the canonical text below, in UTF-8, which a golden test pins. A function value taken through a global path (1.4) has the
identity `global` and the path. The fingerprint is computed from a canonical text of the syntax tree (node kinds, names,
literals and types, not positions or comments), so the same source gives the same identity in every compilation, which a
Java test checks. M6 uses identities to key function slots and to name frames; it never compares fingerprints.

## 2. Function values at run time

### 2.1 Representation

A function value is an instance of the runtime library's final class **`FunctionValue`** (as design 5.12 planned):

- its **function slot**, a VM-owned `FunctionSlot`, one per function identity per installation of its module;
- the header of a counted object (holders, the immortal flag, the borrow checker's version and the release chain,
  section 3), shared with the storages, and its **state**: mortal, immortal (F3) or scoped (F11), which `holders`
  encodes;
- its **captures**: an `int[]` (for `i32`, `bool`, tags and `int` pool slots), a `float[]` and an `Object[]` (strings,
  Java references, collections, function values, subscriptions, reference pool slots), each allocated only when
  non-empty;
- for an installation constant (F3), a one-entry cache of its Java proxy (5.2).

A **function slot** holds the function's identity, its **capture layout** (the scalar kind, name and position of each
capture, and which reference captures are counted) and its current **target**: a `MethodHandle` of exactly the type
`(FunctionValue, P...)R`, where `P...` and `R` are the scalarised parameters and first result scalar of the function
type (M4 4.1). For a lambda, the target is the lambda's method in its module class, `update$lambda$n`, which has that
type: its prologue copies each capture into a local slot through `FunctionValue`'s accessors (`intCapture(I)I`,
`floatCapture(I)F`, `referenceCapture(I)Object` followed by a `checkcast`), so the body is ordinary code, and the
`LocalVariableTable` names the captures as the source does. For a named function, the target is its method with the
`FunctionValue` parameter dropped (`MethodHandles.dropArguments`), or, for an exported function, the dynamic invoker of
its cross-module call site (6.6), so that M7 retargets one place. A **path slot**, one per published global path per VM,
targets the dynamic invoker of the path's global call site (7.2), so the values taken through the path follow every
retargeting of that call site (1.4, 7.3).

No class is generated per lambda, and no `invokedynamic` of `LambdaMetafactory`: that would define a hidden class per
lambda, give each function value a class that M7 could not rebind to new code, and keep old units loaded through every
value. A function value refers to generated code only through its slot's target, which the VM owns and M7 retargets.
The JVM type of a function type, in descriptors, cells (a `ReferenceCell`, as design 5.2 planned), registers and
columns, is `FunctionValue`.

### 2.2 Creation and allocation

The brief asks that function values that never leave the scope that created them not allocate. Each form:

| Form                                       | At run time                                               | Allocates |
|--------------------------------------------|-----------------------------------------------------------|-----------|
| a named function used as a value           | its installation's immortal value, a linkage constant     | nothing   |
| a lambda that captures nothing             | the installation's immortal value of that lambda          | nothing   |
| a lambda literal passed to a member of 4.1 | inlined into the member's loop: no value exists (4.2)     | nothing   |
| a **direct lambda** (below)                | no value: an `invokestatic` of its method, captures first | nothing   |
| a lambda literal passed to a script call   | a **scoped value** from the VM's arena (below, F11)       | nothing   |
| any other lambda that captures             | a `FunctionValue`, one array per non-empty capture kind   | yes (M8)  |

A **direct lambda** is one bound to a `let` local whose every mention is the callee of a call, or one called where it is
written (`(fn(x: i32) => x + k)(3)`); its method takes its captures as leading parameters. A `let` local's mentions
count as callee positions only in its own function, outside every lambda body except an inlined one (4.2): a mention
inside another direct, scoped or allocating lambda's body is not one, since that body is another method, which does not
have the hidden capture locals. One mention that is not a callee position (stored, passed, returned, captured, or
called from another lambda's body) makes the lambda allocate; one never mentioned leaves it direct. These rules hold for
a lambda that captures nothing too, which is then a method call rather than a call through its constant. A direct lambda
evaluates its captures of locals at the `let` into hidden locals (counted ones owned, released at the local's last
mention, M5 R5), so it sees the values of that moment, as a function value would; a capture of a parameter or of a
capture of the enclosing lambda, which nothing in the body changes, is passed as it is at each call (a scoped parameter
so captured stays borrowed, F11 rule 6). When its captures and parameters need more than 255 parameter slots, it
allocates instead.

A **scoped value** is the value of a lambda literal that captures and is written directly as an argument of a **script
call**: a call of a function of the module, of an imported or published function, of a method or operator of a struct
or sum type, through a function value, or of a direct lambda (`let g = fn(h: fn()) => h(); g(fn() => print(k));`), as
in `forEachInRange(pos, r, fn(e) => hit(e, damage))`. It is not taken from the
heap but from the VM's **arena**, a stack of reusable `FunctionValue` objects, and goes back to it when the call ends;
its captures are operands of the call, as extra arguments would be. A callee that only calls it, passes it on to
further calls or to a member of 4.1 keeps it scoped; a callee that keeps it (stores, returns, captures it in an
allocating lambda, subscribes it or hands it to Java) copies it to the heap at that point, as R1 copies a pinned
storage. So the brief's "function values that never leave the scope that created them" never allocate, without
compiling the callee once per lambda. A callee that stores its scoped parameter several times (`for i in 0..n {
list.add(f); }`) makes one heap copy per store, each retaining the captures, where an allocating lambda would have cost
one allocation; M6 does not memoise the copy, which would need a counted arena reference released at the pop. F11
gives the rules. A lambda literal that is an argument of anything else (a
host function or a Java method, which convert it, 5.2; `subscribe`; a collection member that stores it, such as `add`;
a construction; a collection literal) is not scoped. A lambda written in a snippet is never scoped (6.8).

A heap lambda's value is **immortal** (3, F3) when its capture layout holds no counted scalar, and **mortal**, with one
holder, otherwise; the compiler decides it from the capture types. A scoped value is neither: it has no holder (F11).

### 2.3 Calls

```
let r = f(3);       // f: fn(i32) -> i32, a module variable

    ...read 'f' into $f, protected when the call could change 'f' (3, F6)...
    aload $f; invokevirtual FunctionValue.target()MethodHandle      // MethodHandle
    aload $f; iconst_3                                               // MethodHandle, FunctionValue, int
    invokevirtual MethodHandle.invokeExact(FunctionValue, I)I        // int
    istore r
    ...undo the protection...
```

- **Cost.** Two field loads and an invocation through a method handle that is not a constant, which HotSpot does not
  inline into the caller: a few nanoseconds more than a direct call (15 measures it). A named function called by its
  name stays an `invokestatic` within its module and a cross-module call site across modules; only calls through
  values pay this.
- **Compound results** come back through the return registers (M4 4.1). A slot's target is never wrapped by code that
  writes return registers, allocates script values or runs script code after the target returns (the register rule of
  `docs/design/04-data-layout.md` 4.1, stated as what the wrapper must not do, so that M9 may wrap slots and call sites
  with a clock read, section 8): in M6 it is the method itself, `dropArguments` of it, or a call site's invoker, whose
  target is the method itself or a host function's adapter.
- **Call depth.** One JVM frame per call, plus the method handle's hidden frames, which stack traces leave out. Until
  M8, runaway recursion through function values ends in `call depth exceeded` like any recursion; M8 counts a lambda's
  entry as a function's.
- **Traps.** A call raises what its body raises, and `function unavailable` for a value of a module whose installation
  failed (2.5).
- **Stack traces.** A lambda's frame names its defining module and its function as its enclosing function followed by
  `.<lambda>`: `update.<lambda>`, `update.<lambda>.<lambda>`, `<module initialiser>.<lambda>`, `Money.dollars.<lambda>`,
  `on entityHit.<lambda>`; a handler's frame names `on entityHit` (9.2). The lines are the lambda's. `ScriptStacks`
  maps the method names (`update$lambda$2`, `on$entityHit$1`).
- **Pre-linking.** The first `invokeExact` of a method type of a new erased shape makes the JDK spin and initialise
  `LambdaForm` classes at the depth where it runs, which a script can reach deep in a recursion, as for host functions
  (design 5.5). So when a unit is installed, at the host's depth, the VM pre-links the erased shape of each
  function-value call the unit makes, through the linker unit of design 5.5 (a third method kind beside the
  `MutableCallSite` and `ConstantCallSite` ones), once per shape per process. `WarmUpCoverageTest` covers a call of a
  new shape first made deep in a recursion.

### 2.4 Where function values are held

| Where                                    | As                                                              |
|------------------------------------------|-----------------------------------------------------------------|
| a local, a hidden local, a parameter     | one JVM local of type `FunctionValue`                           |
| a returned value                         | the JVM result or a reference return register                   |
| a module variable, exported or published | a `ReferenceCell` per function scalar                           |
| a struct field, a variant field          | the field's scalar; a reference pool slot of a variant          |
| an element, a map value                  | an entry of an `Object[]` column the shape marks as **counted** |
| a capture of another function value      | an entry of its `Object[]` captures                             |
| a scoped value (F11)                     | an object of the VM's arena, borrowed for one call              |
| a subscription                           | the entry of the event's registry (9.6)                         |
| Java                                     | never itself: a frozen copy behind a proxy (5.2)                |

The counted columns are M5 4.1's collection columns, which now hold storages or function values.

A storage can now reference a function value, and through its slot's target a generated class: a module's class stays
loaded while a value of one of its functions is reachable. Since M6 never unloads a module, this changes nothing yet;
M7 retargets slots on reload, after which old classes become unreachable (17).

### 2.5 Function values of a module whose installation fails

When a module's initialiser traps, a function value it created may have escaped: stored, through an exported function
of an installed module, into that module's variables, or held by Java through a proxy (5.2). The language says the
failed module's functions were never callable (`docs/language/02-source-files-and-modules.md` 2), so the installer,
before it frees the module's name:

1. **retires each function slot of the installation**: its target becomes a handle of the same type that traps with
   `function unavailable` (`TrapKind.FUNCTION_UNAVAILABLE`, new), raised inside the target, so the trap's innermost
   frame is the line of the call through the value. A trap otherwise takes its module from that frame, which is the
   caller's; this one is created with the failed installation's module explicitly, so that it is attributed to that
   module (8), through Java proxies too;
2. **releases the installation's cells**, each counted reference they hold (M5 16 asked for this once collections cross
   modules: a list the initialiser passed to another module is otherwise counted twice forever);
3. **cancels and releases the installation's subscriptions** (9.3), and also **every registry entry whose function
   value's slot belongs to the installation**, whoever owns the entry: a module that subscribes what it is given
   (`b.register(fn(m, d) => ...)` called by the failing initialiser) would otherwise run a handler that traps with
   `function unavailable` at every raise, forever, and neither the host nor that module holds a way to cancel it. Its
   declared handlers were never registered;
4. frees the global paths it reserved (7.2).

A function value of the failed installation held elsewhere (a cell, a column, a capture, a frozen copy behind a proxy)
stays, and traps when called: it is an ordinary value whose function no longer exists, the case M7's binding rules
generalise. This includes a registry entry whose own value is another module's and only **wraps** one of the failed
installation (`b` subscribing `fn(m, d) => f(m, d)` around the `f` it was given): its slot is `b`'s, so it stays, traps
with `function unavailable` at every raise and is reported to the listener (or, with none, thrown after the other
handlers ran, 9.5). Walking captures to cancel it would cancel entries `b` deliberately owns; M8's per-module fault
hooks are the remedy.

The VM is then as it was before the installation, except for what the initialiser did to other state, as before.

## 3. Ownership of function values

Milestone 5's rules (M5 2.3 to 2.6, 3.1 to 3.4 and 5.4) stay as they are for collections. Function values join them
as a second kind of **counted object**. The rules below, F1 to F11, are amendments of M5's: wherever M5 says
"collection scalar", read "counted scalar", and wherever it says "storage" about counts, read "counted object"; rules
about places, pins and loans keep concerning storages only (F2).

- **F1. Counted scalars.** A *counted scalar* is a reference scalar of a collection type or of a function type. Every
  rule of M5 2.3, 2.6 and 5.4 that names a collection scalar applies to every counted scalar: classification as owned or
  borrowed, R1 to R8, the cleanup handler's pool, the coverage rule. In M5 2.3's list of counted references, item 6
  becomes a counted capture of a function value (M10 adds coroutine frames), and an item 7 joins it: an active
  subscription's reference to its function value (9.6). Owned values gain: a lambda's value (F4), the result of a call
  through a function value (any call's result is owned), and a `find` result (4.2). Borrowed values gain: a capture read
  in the lambda's body, and a scoped value (F11).
- **F2. Function values are immutable.** No code changes a function value after its creation, and no place is rooted
  in one (captures are not places). So a function value is never resolved, detached, pinned or lent: R1's retain of
  a heap function value increments `holders` and never copies (a scoped one is copied, F11); R3's protection of one
  always counts (or does nothing, for an immortal or scoped one); the replacement check
  (M5 5.4 rule 3) skips function scalars; a storage's copy retains its function entries as it retains its collection
  entries (R6).
- **F3. Immortal function values.** A heap function value whose capture layout holds no counted scalar is created
  **immortal** (R7's flag). There are two kinds, which M7 saves differently (17): **installation constants**, the values
  of the named functions, capture-free lambdas and published paths of each installation, created when it is installed
  (as an installation's empty storages are, M5 2.4) and denoted by their identity; and **immortal run-time values**,
  created by evaluating a lambda that captures only uncounted scalars (`fn() => print(i)`), and the frozen copies of F8,
  which carry data. Retaining, releasing or protecting an immortal value changes nothing; a protection of one pushes no
  pin-stack entry. The recount never changes an immortal value's holders. A retain that would bring a mortal value's
  `holders` to the immortal value returns a heap copy instead (F11 rule 5's copy), which nothing can tell apart, since
  values are immutable. A protection cannot return a copy: one that would saturate makes the value immortal, as R7
  makes a storage (plan amendment 1). Such a value may hold mortal captures, so the recount descends into the captures
  of immortal values as into those of mortal ones.
- **F4. Creation is a construction** (M5 2.6, "Constructions and literals"). The captured values are the operands of
  the lambda expression, in the order of the capture layout (the order of their first mention in the body). Each
  counted capture read from a borrowed source is **retained at its read** (R1: a count, or a copy of a pinned storage),
  an owned one is held in a counted hidden local; then the function value is allocated; then each counted capture is
  moved into it (R1's move sets the hidden local to `null`). The result is owned, with one holder. A trap before the
  allocation (M8's budget) releases the owned captures through the cleanup handler; a JVM `Error` leaves counts too
  high and marks them dirty (R8), as for a literal.
- **F5. Release.** When a mortal function value's `holders` falls to 0, it releases its counted captures through R6's
  work list, which now chains storages and function values alike, so a chain of any depth is released without
  recursion or allocation.
- **F6. Calls.** In `f(arguments)`, `f` is the first operand of the call (M5 2.6, "Calls"): read from a place the call
  could change (a module, global or exported variable, a field, element or map value of a place, an alias, or a `var`
  local that a later argument changes), it is **protected** (F2: counting) until the call's register reads end; owned
  (`make()(x)`), it is held in a counted hidden local and released after them (R4); read from a `let` local, a
  parameter, `self` or a capture, it needs nothing, a local at its last mention being released after the call (R5).
  Inside the call the value is uncounted, like `self`: the caller's holder or protection covers it for the whole call.
  Its captures are **borrowed bindings** of the body, immutable and covered by the value: reading one never touches a
  counter; storing or returning one retains it (R1). Calls through function values and event raises (9.4) are effects
  under R3, as every call is; a Java call, which can now run script code through a callback (5.3), is already one ("a
  call of any kind").
- **F7. Acyclicity holds** (argued below): no counted object is reachable from itself, function values included.
- **F8. Function values that cross to Java are frozen** (5.2): Java holds an immortal copy that shares no mortal object
  with the VM and nothing with the arena, so nothing Java keeps is a counted reference and no count depends on the
  garbage collector. Freezing copies each mortal or scoped counted object it reaches through the value's captures once,
  through an identity-memoised work list, so its cost is linear in the distinct objects reached, however much they
  share.
- **F9. Subscriptions and dispatch.** `subscribe` stores its argument into the event's registry entry, a counted
  reference. The call borrows it: the registry retains it (R1, which copies a scoped value) after its entry and new
  array are allocated, then publishes the array (R8), and an owned argument, such as a new lambda's value, is released
  by the call's operation frame once the call returns (R4), as for a conversion to Java (plan amendment 99). `cancel`
  unpublishes the entry, marks it cancelled, releases its value (R8's order: publish, then release), and clears the
  entry's reference to it, so that handles of a cancelled subscription keep nothing alive. The dispatcher
  **protects** each handler's value from before its call to after it (a counting protection on the pin stack, nothing
  for an immortal value), so a handler that cancels its own subscription, or another that is running further up the
  stack, never releases a value whose code is running.
- **F10. Failed installations** release their cells, cancel their subscriptions and every registry entry whose value's
  slot is theirs, and retire their slots (2.5).
- **F11. Scoped function values** (2.2). The rules that make a value from the arena safe:
  1. *Which.* A lambda literal that captures at least one value, is written directly as an argument of a script call
     (2.2), and is not in a snippet, is scoped. Inlining (4.2) and direct lambdas (2.2) take precedence; a capture-free
     lambda is an installation constant (F3).
  2. *The arena.* The VM's arena is a stack of reusable `FunctionValue` objects kept with the pin stack. Creating a
     scoped value, in this order (R8): first grows whatever must grow (the arena, past its deepest use; the next
     object; its capture arrays, past their largest use), so that an `OutOfMemoryError` changes nothing; then pushes a
     pin-stack entry of a new kind, `SCOPED`, which records the object's arena index; then takes that object, with no
     allocation in between, and sets its slot and its scoped state. Popping the entry sets the arena's top from the
     recorded index, so the two cannot drift apart. The entry is popped by the `unwindTo` that ends the call's
     operation, after the call's register reads, where M5 releases the call's owned operands (R4), or by the
     `unwindTo` of an enclosing operation, a `return` (M5 2.6), the dispatcher or a host entry after a trap. Popping
     clears the object's reference captures, so the arena keeps nothing alive.
  3. *Captures are operands of the call.* Each capture is read where the lambda stands, as an extra argument at that
     position would be (M5 2.6, "Calls"): a borrowed one is protected by R3 when a later operand of the call can change
     its source (counting, or a loan of a pinned storage, M5 3.1 rule 5); an alias's element is copied into counted
     hidden locals (owned, released after the call, R4), as for an inlined lambda (3.2). The captures are written into
     the arena object uncounted. They are locals, parameters, bindings and `self` of the creating function, which no
     callee can reach; the creating function changes them before the call returns only through the call's later
     operands, which R3 covers for changes rooted at the capture, and **E0289** covers for writes through a `for var`
     alias: the captures of a scoped lambda are operand reads for E0289, so a capture whose value holds a collection on
     the path of an enclosing `for var` (the whole path, M5 2.6) makes a later operand of the same call that writes
     through that loop's alias E0289. So each capture is covered, and unchanged, from the push to the pop.
  4. *Classification.* A scoped value is **borrowed**, never owned: it has no holder, is never moved and never
     released. It is covered by its arena entry from the push to the pop, and the callee, everything the callee calls,
     and every use of the value happen within the call, between the two.
  5. *A retain copies it.* R1's retain of a scoped value **copies it to the heap**: a new `FunctionValue` of the same
     slot with the same scalar captures, each counted capture retained (R1: a count, a copy of a pinned storage, or,
     recursively, a heap copy of a scoped value a scoped lambda captured under rule 3), mortal with one holder or
     immortal by F3: F4's creation from borrowed captures. This is R1's rule for a pinned storage applied to function
     values. A protection of a scoped value does nothing. A release of one cannot happen (rule 4) and fails an
     assertion, with or without the borrow checker (plan amendment 2).
  6. *Every retain site.* A reference outlives the call only if it is written into a location that outlives the call.
     These are all the locations that can hold a function value (2.4), with the operation that writes each:
     - a counted local, named or hidden (a declaration, an assignment, a block, `if` or `match` result, a binding, a
       loop variable): R1, so a copy;
     - a returned value or a return register: M5 2.6's return rule retains a borrowed value, so a copy;
     - a module, published or global variable's cell: R1, so a copy;
     - a field of a struct, a variant, `Some`, `Ok` or `Err`: the construction retains at the read (M5 2.6), so a copy;
     - an element or a map value (a store, `add`, `insert`, `set`, a literal, `filled`): R1, so a copy;
     - a capture of an allocating lambda: F4 retains, so a copy; of a direct lambda: each call passes it
       borrowed, no copy, since the call is made by the callee and ends before the pop; of a scoped lambda:
       rule 3, no copy, since the new arena entry is pushed above this one and popped first; of an inlined lambda: read
       in place, no copy;
     - a registry entry: F9, so a copy;
     - Java: freezing (5.2) copies a scoped value whatever its layout, including the scoped values reached through its
       captures, and never caches a proxy in it;
     - an argument of a further script call, a member of 4.1 or the callee position: a borrowed operand, no copy, still
       the same entry, valid for the inner call, which ends before the outer one.

     M5 2.6 routes every write of a counted scalar into a location through R1, a construction, a return or F9, and a
     scoped value is borrowed, so no path moves it without a retain. Function values have no `==` (E0202) and no text
     form (E0205), so nothing else observes the arena object. A local of the callee is counted, so `let g = f;` in a
     callee copies once; calling the parameter directly does not. A callee that stores its scoped parameter `n` times
     makes `n` copies (2.2). M10's coroutine frames will be one more location, written by a retain (17).
  7. *Traps, `Error`s and re-entrancy.* An arena entry holds no counted reference, so neither a trap nor an `Error`
     leaves a count to repair, and the unwinds that pop the pin stack pop it. A nested host entry (a Java callback
     during a script call, 5.3) pushes above the outer call's entries and leaves the pin stack at its entry depth when
     it returns or traps, so the outer entries are untouched, even when Java catches the trap and returns to the
     script. The recount runs with the pin stack unwound to 0, so the arena is empty: it is not a root set, since it
     holds no counted reference, and rule 8's invariant guarantees that no root reaches an arena object.
  8. *Checks.* `VmInvariants`, after each host entry: the arena's top equals the number of `SCOPED` entries on the pin
     stack, both 0 at pin depth 0; and no function value reachable from the roots it walks (cells, columns, captures,
     registries, and the frozen values behind the proxies cached in installation constants) is scoped. Frozen copies
     behind other proxies are recorded nowhere; the tests of 3.3 cover them. The borrow checker (test mode): the arena
     never reuses an object (each push takes a fresh one); a popped object gets a **popped state** and is
     **poisoned**: its slot becomes a poison slot whose target throws an `AssertionError` naming the lambda and where
     it was popped, and its capture accessors throw the same; `retain`, `toJava` and `protect` of a function value test
     the popped state first and throw the same error, since they read the slot and capture arrays directly or would do
     nothing; so any use after the pop (a call, a capture read, a retain, a freeze, a protection) fails loudly; and each
     borrowed reference to a scoped value recorded at its read is checked at its last use to name an entry still on the
     arena. Because the checker never reuses an object, the cases of 3.3 that concern scoped values and table 5 of 13
     run twice, with the checker on and with it off (real reuse), and their outputs are compared.
  9. *Cost.* A scoped value's `holders` holds a reserved negative value. A function value's retain, protection and
     release take a `null` test and one unsigned comparison of `holders` against the mortal range on the common, mortal
     path; immortal and scoped values take the slow path, which tells them apart with a second test. (A storage's
     retain keeps M5's tests: `null`, `pins`, the immortal flag, saturation.) The arena costs a push and a pop per
     scoped argument: about what M5's protection of an argument costs.

**The recount** (M5 2.3) gains the active subscriptions as roots, beside the cells of installed modules and the host
arrays' storages, and descends into the counted captures of mortal function values as into the counted columns of
storages. `VmInvariants` checks that each reachable mortal function value's `holders` equals the counted references
found, each immortal one has `Integer.MAX_VALUE`, none is scoped (F11), and no counted object, function values
included, is reachable from itself. The **borrow checker** (M5 13) records and checks borrowed function-value
references as it does storages (still held at their last use); a function value's version never advances, since it
never changes. It also records, when a function value is created, the version of each storage it captures, and checks
it at every read of that capture: captures are immutable, so an advance means a missed retain or protection.

### 3.1 Why no counted object reaches itself

M5 2.3 shows that storages are acyclic because an edge between storages is made only by a store, which retains its
value before resolving its place. Function values add two kinds of edges:

- **Out of a function value**, edges are made only when it is created, to objects that exist before it (F4), and never
  afterwards (F2). So a function value cannot reach itself through its own captures.
- **Into a function value**, an edge is made only by a store (into a cell, a column, a capture of a newer function
  value, or a registry entry). A store into a column or a cell retains its value before it resolves its place (M5 2.6,
  "Changes of places"); the counted objects reachable from the value now include those reachable through the captures
  of function values in it. If the place's path contains a storage reachable from the value, that storage has a second
  holder through the value (a capture is a counted reference), so resolution copies it and every storage after it on
  the path, and the store goes into a fresh storage that the value cannot reach. A capture of a newer function value
  points from a new object. A registry entry is reachable from a value only through a `Subscription` handle (the
  handle is the entry, 9.6), which is not a counted reference: the recount and M7's cycle check do not follow handle
  edges, and an entry is in any case created after its function value.
- **Scoped values** (F11) are in no heap object: every write of one into a location copies it (F11 rule 6), so they
  take part in no edge, and the copy is a new object, created as F4 creates one.

So, inside a function, `var log: List<fn() -> i32> = []; log.add(fn() => log.length);` captures the empty list (two
holders: the local `log` and the capture), the `add` detaches `log`, and the stored function sees an empty list:
`log[0]()` is 0, and no storage contains itself. M7's loader still rejects a save whose back-references make a counted
object reach itself.

### 3.2 How each construct meets the coverage rule

The constructs of M6 that read, hold, move or store a counted scalar, in the format of M5 2.6:

| Construct                        | Rule                                                                            |
|----------------------------------|---------------------------------------------------------------------------------|
| allocating lambda expression     | a construction (F4): borrowed captures retained at their read; owned result     |
| inlined lambda (4.2)             | captures read in place; an alias's element copied before the loop, owned        |
| direct lambda (2.2)              | captures in owned hidden locals, released by R5; a scoped one held borrowed     |
| scoped lambda (2.2, F11)         | captures are operands of the call, for R3 and E0289; the value is borrowed      |
| a capture read in a body         | borrowed from the value, which the call covers (F6)                             |
| named or capture-free value      | an immortal linkage constant (F3)                                               |
| call through a function value    | the callee is the first operand (F6); arguments as any call (M5 2.6)            |
| store of a function value        | R1: moved if owned, else retained (copied if scoped); R2 releases the old value |
| function values in collections   | counted columns: a copy retains them, a storage's release releases them (R6)    |
| returning a capture or parameter | into a counted hidden local, owned, as any returned value (M5 2.6)              |
| members of 4.1                   | 4.2's table                                                                     |
| conversion to Java (5.2)         | an operand of the Java call; freezing changes no count (F8)                     |
| `subscribe`, `cancel` (9.3)      | F9                                                                              |
| raising an event (9.4)           | a call that runs script code (R3); its arguments hold no counted scalar (9.1)   |
| dispatch (9.5)                   | each handler's value protected for its call (F9)                                |
| another module's variable read   | a read from a place under R3, as in the owning module                           |
| failed installation              | cells, subscriptions and entries holding its values released (F10)              |

Captures of an inlined lambda need no protection: no code of the enclosing function runs between the lambda and its last
use except its own body, which cannot change a captured local (E0216). An alias is the exception, since a callee may
write the element of a pinned storage through another place. A store never runs the replacement check for a function
value (F2). A pinned storage captured by an allocating or direct lambda is copied by the retain (M5 3.1 rule 5); a
scoped lambda holds it uncounted, or lent when R3 protects it, with E0289 guarding the call's later operands (F11 rule
3); an inlined lambda reads it in place.

### 3.3 Checked cases

Each case has a script test (13), run under `VmInvariants` and the borrow checker; the cases about scoped values also
run with the checker off, so that the arena really reuses its objects, and both outputs are compared (F11 rule 8):

- `var xs = [1]; let f = fn() => xs.length; xs.add(2); print(f());` (with `xs` a local): prints 1; `xs` is copied once
  by the `add`, since the capture holds the old storage.
- A module variable `handler: fn()` holding a lambda that captures a list and whose body first assigns `handler` a new
  lambda and then prints the captured list's length: `handler()` prints the length, since the callee is protected (F6)
  and keeps its captures alive; afterwards the old value is released and the recount agrees.
- A subscription whose handler cancels itself and then reads its captured list: reads it whole (F9).
- `log.add(fn() => log.length)` on a local: the stored function returns 0 (the capture holds the old storage, and
  `log` is detached); on a module variable, which is not captured, it returns 1 (read live). No storage reaches itself
  in either (3.1).
- A lambda capturing a struct that holds a list pinned by the enclosing `for var`: the capture copies the list (F4,
  rule 5); the loop's later writes do not show in the function.
- A lambda capturing a `for var` alias: a copy; a callee writing the element through the module variable afterwards
  does not change what the function sees.
- `for var e in enemies { apply(fn() => enemies.add(spawn())); }` where `apply` calls its argument and `enemies` is a
  module variable: `collection modified during iteration` at the `add`, inside the lambda's frame.
- `for var e in enemies { visit(enemies, logger); }` where `logger` is a function value whose body writes
  `enemies[0].hp` through the module variable: `enemies` is lent to `visit`, and the write traps with `collection is
  borrowed`, whatever reached the writing code.
- A function value stored in a list element and called as `fns[i](x)` while its body clears `fns`: the callee is
  protected, and runs to its end with its captures.
- A function value captured by another, both released when the outer one's last holder goes: counts exact.
- `let f = fn(x: i32) => x + k;` called twice, with `k` a `var` local changed between the `let` and the calls: both
  calls see the old `k` (a direct lambda captures at the `let`).
- A function value of a module whose initialiser trapped, stored into another module's variable: calling it traps with
  `function unavailable`; the failed module's list, passed to the other module before the trap, has exactly one holder.
- A trap inside a call through a function value, inside a lambda inside a lambda: the cleanup handlers release every
  frame's counted locals; the outer host entry's `VmInvariants` check passes.
- Recursion through a function value deeper than the stack: `call depth exceeded`, counts marked dirty and recounted.

Scoped values (F11), each also with the borrow checker's poisoning on:

- `forEachInRange(pos, r, fn(e) => hit(e, bonus[e.kind]))` with `bonus` a local list, where the helper only calls its
  argument: nothing allocated in the steady state; `bonus`'s holders are the same before and after the call.
- Helpers that keep their argument: one stores it into a module variable, one returns it, one returns it inside
  `Some`, one adds it to a list, one captures it in a lambda it stores, one subscribes it, one passes it to
  `Callbacks.store` for Java to call later, one passes it on to a second helper that stores it. Each kept value is a
  heap copy: called after the helper returns, and after another scoped call, of a different lambda with more captures
  of each kind, has reused the arena object, it still prints its own captured values, and the counts are exact.
- `fn outer(f: fn()) { inner(fn() => f()); }` with `fn inner(g: fn()) { Callbacks.store(g); }`: freezing `g` also
  copies the scoped `f` it captures; Java calls the stored callback after the arena object has been reused, and it
  runs `f`'s lambda with `f`'s captures.
- `for var x in xs { apply(fn() => print(xs[0].hp), { x.hp = 99; 0 }); }` with `xs` a local list: E0289 on the second
  argument (the scoped lambda's capture of `xs` is an operand read); likewise with a struct local `team` captured while
  the loop iterates `team.members`.
- A helper with a direct lambda `let h = fn() => f();` over its scoped parameter `f`, called twice: nothing allocated.
- A scoped lambda capturing a `var` local list, with a later argument of the same call assigning that local: the
  capture is protected, and the lambda sees the old list.
- A scoped lambda capturing a `for var` alias, passed to a helper that writes the element through the module variable
  before calling it: the lambda sees the element as it was at the call.
- A scoped value passed through three levels of calls and called at the deepest, which recurses and passes a new scoped
  lambda capturing the first one: the arena holds both; both are popped in order.
- A trap inside a scoped lambda's body: after the host entry, the arena and the pin stack are empty; the next scoped
  call works. The same through the dispatcher, where the next handler's scoped calls work.
- A scoped lambda passed to a helper that calls a Java method that calls a script callback, which passes its own scoped
  lambda and traps; Java catches the trap and returns to the helper, which calls the first lambda again: it works.
- A Java test that pops an arena entry and then calls the value, reads a capture, retains it and freezes it: each fails
  with the poison `AssertionError` under the borrow checker.

## 4. Operations that take a function

### 4.1 Members

The members milestone 5 deferred (M5 7; `docs/language/09-collections.md` 9.9), on `Array<T>` and `List<T>` (`c`)
and on `List<T>` only (`list`):

| Member                    | Result        | Meaning                                                               |
|---------------------------|---------------|-----------------------------------------------------------------------|
| `list.removeWhere(f)`     | `i32`         | removes the elements for which `f` is true; returns how many          |
| `c.sort()`                | —             | sorts elements of type `i32`, `f32` or `string` in ascending order    |
| `c.sortDescending()`      | —             | the same, in descending order                                         |
| `c.sortBy(key)`           | —             | sorts stably by `key: fn(T) -> K` (`K`: `i32`, `f32`, `string`)       |
| `c.sortByDescending(key)` | —             | the same, descending, stably (equal keys keep their order)            |
| `c.indexWhere(f)`         | `Option<i32>` | the index of the first element for which `f` is true                  |
| `c.find(f)`               | `Option<T>`   | the first element for which `f` is true                               |
| `c.any(f)`                | `bool`        | whether `f` is true for some element; `false` for an empty collection |

- **Orders.** `i32` by value; `f32` by the identity rule's total order (`docs/language/06-expressions.md` 6.3): `-0.0`
  before `0.0`, every NaN one value after positive infinity (Java's `Float.compare`); `string` by `compareTo` (UTF-16
  code units). Other element or key types are E0293 (`'List<vec3>' cannot be sorted: 'sort' needs elements of type
  i32, f32 or string; use 'sortBy'`, `a sort key must be of type i32, f32 or string, found 'vec3'`). `string?` is not
  ordered (6.3).
- **Key functions.** `sortBy`'s expected type is `fn(T) -> K` with `K` unknown: a lambda takes its parameter type from
  `T` and its result type from its body, and E0293 then checks that result.
- **Places.** `removeWhere` and the sorts change their collection: they need a place (E0284, E0216 on a `let`, a
  parameter or a capture), not a host array (E0286: `'particles' is a host array: its elements can be changed, but not
  the array itself`), and follow the static conflict rules of M5 3.1 rule 7: in the body of a `for var` loop over the
  same place, `removeWhere` is E0285 (`cannot change the length of`) and a sort E0285 with the new verb `reorder`
  (`cannot reorder 'enemies' while a 'for var' loop iterates it`); in the body of a snapshot loop over it, either is
  W0007.
- **Not members:** `removeWhere` on arrays (fixed length, E0230), these members on maps, comparators returning an
  order, and `sort()` of structs through their `<`: a key function covers the uses (sort by distance, by name), never
  runs script code during the sort itself, and cannot be inconsistent; two stable sorts make a two-key order.

### 4.2 How they run

**Searching** (`indexWhere`, `find`, `any`) is a loop without `var` over the collection, as an operation (M5 2.6,
"Loops"): the collection is an operand protected by R3 when `f` can run script code that could change its source (a
counting protection, or a loan if it is pinned, M5 3.1 rule 5). It is never live under rule 4, even when written in the
body of a `for var` over the same collection: rule 4 is about `for` statements of that body, and the member's function
is other code. Each element is passed to `f` as a value borrowed from the covered storage. `find`'s result is a read
through a protected source, so it is owned (retained at the read, M5 2.3). The search stops at the first match.

**`removeWhere`** runs in two passes, so that `f` never sees a half-compacted list (M5 16's constraint):

1. `f` is evaluated (an operand: protected under F6 when read from a place the predicate could change).
2. The list's **whole path** is resolved, as a `for var`'s is (M5 2.4: each storage on it detached if shared;
   `collection is borrowed` if any storage on it is lent), and the list is checked as by every member that changes the
   length: `collection modified during iteration` if it is pinned, before anything changes.
3. **Every collection on the path is pinned**, root first, exactly as a `for var` pins its path (M5 3.1 rule 2, 3.2's
   `pin` per storage), so that no code `f` runs can release or replace the list through a holder on the path
   (`squads[0].members.removeWhere(fn(m) => { squads.clear(); false })` traps at `clear`, M5 3.1 rule 3).
4. **Pass 1**, a collection loop over the hoisted columns: for each index in order, the element is passed to `f`
   (each counted scalar of the element retained into an owned hidden local before the call and released after it,
   since a callee may overwrite the element of a pinned list), and the index's **mark** is written with `f`'s result,
   set or cleared: every index in `[0, length)` is written, so no mark of an earlier, abandoned `removeWhere` survives.
5. The pins are undone (`unwindTo` the depth recorded before step 3).
6. **Pass 2**, runtime code that runs no script code: `removeMarked()` moves the kept elements down in order, releases
   the counted entries of the removed ones (R6), makes the freed entries neutral and returns their number.

The **marks** are a bit set kept with the storage, allocated at the storage's first `removeWhere` with its capacity,
grown with it, never copied by a detach and never saved: steady-state `removeWhere` allocates nothing. Two
`removeWhere` calls cannot share one storage's marks, since the first pins it and the second traps at step 2. A trap or
an `Error` in pass 1 leaves stale marks, which the next `removeWhere` overwrites before pass 2 reads any of them.

**`sortBy`** and `sortByDescending` run steps 1 to 3 (the whole path resolved, checked and pinned), then a pass 1 that
computes `key` of each element in index order
into the storage's **key scratch** (an `int[]`, `float[]` or `Object[]` kept like the marks), undo the pin, and sort:
a stable merge sort of a permutation by the keys, in VM-owned scratch arrays grown to the largest length sorted (an
allocation point when they grow), then every column permuted in place by following its cycles; a string key scratch is
cleared after. Keys are computed once per element before any element moves: a key function that writes elements
changes the elements, not their keys. **`sort()`** and `sortDescending()` resolve the place and check it as step 2,
then sort the element column in runtime code, with no pass 1 and no pin, since no script code runs. They use the same
stable merge sort as `sortBy`, written in the runtime library and never the JDK's `Arrays.sort`, so the result is the
same bits on every JDK, including NaN payloads a declared Java method could observe.

**Inlining.** A lambda literal passed directly to one of these members is inlined into pass 1's loop (or the search
loop): its parameter is bound to the element at each iteration (its counted scalars retained for the iteration in
`removeWhere` and `sortBy`, borrowed in a search), its captures are read as 3.2 says, and its body is the loop's body.
The inlined body is other code for M5 3.1 rule 4 (a loop in it over a collection that an enclosing `for var` pins takes
a loan) and cannot write an alias (captures are copies). Any other function is called through its value at each
element. An inlined body follows these rules:

1. **`return e`** in a block body ends that element's call: `e` is stored into the member's per-element result local
   (the predicate's `bool`, the key), the pin stack is unwound (`unwindTo`) to the depth recorded at the body's entry,
   the counted locals the body opened are released (M5 2.6's `return` rule applied at the body's boundary instead of
   the function's), and the loop continues with the next element. `break` and `continue` cannot leave the body
   (E0217), as for any lambda.
2. **Frames.** An inlined body has no frame of its own: a trap in it shows the enclosing function's frame at the
   lambda's line.
3. **Static checks.** For M5 3.1 rule 7, the inlined body is other code, as for rule 4: a change of the collection an
   enclosing `for var` iterates is not E0285 or W0007 there; the run-time checks (`collection modified during
   iteration`, `collection is borrowed`) cover it. E0289 applies to the operands of each operation inside the body as
   anywhere.

| What                       | `indexWhere`, `find`, `any`          | `removeWhere`, `sortBy`, `sortByDescending` |
|----------------------------|--------------------------------------|---------------------------------------------|
| the collection             | an operand, never resolved           | a place: resolved, checked, then pinned     |
| during `f`                 | protected, or lent if pinned         | pinned                                      |
| each element passed to `f` | borrowed                             | counted scalars retained per call           |
| `f` writes an element      | copied first; old value searched (a) | kept, seen by later calls                   |
| `f` changes the length     | copied first, as a write (a)         | `collection modified during iteration`      |
| `f` stores the collection  | shared, or copied if lent            | copied                                      |
| `f` passes the collection  | protected, or lent if lent           | lent                                        |
| a trap in `f`              | ends the call; nothing changed       | ends the call; nothing removed or moved (b) |

(a) When the collection is lent, because an enclosing `for var` pins it, the write traps with `collection is
borrowed`. (b) The trap comes before pass 2; the writes `f` made to elements are kept. `sort` and `sortDescending`
resolve and check their place and run no script code.

### 4.3 Checked cases

- `enemies.removeWhere(fn(e) => e.hp <= 0)` over structs, sum types, nested lists and function values as elements;
  none, some, all removed; order kept; counted entries of removed elements released.
- A predicate that reads the list through its module variable (`fn(e) => enemies.length > 3 && e.dead`): sees the full
  length at every call.
- A predicate that writes `enemies[0].hp` through the module variable: the write stays, a later call sees it, and the
  element is removed or kept by its own predicate result.
- A predicate that adds to the list, or assigns it: `collection modified during iteration` at that line; the list is
  unchanged by `removeWhere`; the next statement's `add` works (nothing left pinned).
- A predicate that traps on the third element: nothing removed; `VmInvariants` holds. Then a `removeWhere` whose
  predicate is always `false`: removes nothing (no stale mark survives).
- `squads[0].members.removeWhere(fn(m) => { squads.clear(); false })` and `... { squads = []; false }` with `squads` a
  module variable: `collection modified during iteration` at the change of `squads`; the same with `sortBy`.
- An inlined block body that `return`s from inside a `for var` over another list, for some elements: the result is
  used, the inner loop's pin is undone, and the next element is tested.
- `removeWhere` on a list shared with a `let` local: the local keeps every element (a detach).
- `removeWhere` inside a `for var` over the same list: E0285; reached through a call: trap at step 2.
- A predicate that calls `removeWhere` on the same list (through the module variable): trap; on another list: works,
  each with its own marks.
- `sortBy` with `f32` keys holding NaN, `-0.0` and `0.0`, and equal keys (stability), ascending and descending; with a
  key function that traps (no element moved) and one that sorts another list.
- `sort()` on `Array<i32>`, `List<f32>` and `List<string>`; E0293 on `List<vec3>`; E0286 on a host array; E0284 on a
  call's result.
- `find` over a list pinned by an enclosing `for var` (a loan): a predicate writing the list traps with `collection is
  borrowed`.
- A search whose predicate is a function value held in a module variable that the predicate reassigns: the value is
  protected and finishes.
- 100,000 frames of `removeWhere` and `sortBy` on a list at steady capacity allocate nothing (a Java test, 13).

## 5. Function values and Java

### 5.1 Where a function crosses

A function crosses to Java where a value of a declared Java class `I` is expected and `I` is a **host functional
interface**: an argument of a Java method or constructor, an argument of a host function whose parameter type is `I`,
and the value assigned to a Java field of type `I`. `I` must be a public, non-sealed interface with exactly one abstract
method (JLS 9.8: methods matching a public method of `Object` do not count), in a package its module exports to every
module, the test `vm.function` already applies (`docs/design/02-public-api.md` 2), since the proxy is made by
`MethodHandleProxies` through `MethodHandles.publicLookup()`. The method may be inherited from an interface that is not
public: the engine reaches it through `I` itself, as Java code calling it would (plan amendment 119). The method's types
must map **exactly** to the function's: `int` to `i32`, `float` to `f32`, `boolean` to `bool`, `String` to `string`, a
declared class to itself, a record declared or mapped as a struct to that struct (language 10.9; any of its records, not
only the primary one, since the adapter reads and builds the interface's own record), and `void` to no result. Otherwise
the argument is E0292 (`a function of type 'fn(i32) -> i32' cannot be passed as 'LongUnaryOperator': its method takes
'long'`, `... its method returns 'long'`, `... as 'Handler': it is not a functional interface the host can implement`).
An interface whose method takes more than 243 parameters is not mapped either: E0292 with that reason. One whose
parameters need more than 253 slots is not mapped, and a function of its type is E0258 (1.1; plan amendment 105). E0292
concerns declared interfaces only: a function where another declared class is expected, or whose type is not the mapped
type of an interface that maps, is E0210, naming the mapped type.

A generic interface is seen after erasure, under M3's rules for type arguments (language 10.2): the method of
`Predicate<Monster>` is `test(Object)`, which maps only to a function of a parameter of the type the host declares
`Object` as, if it does; otherwise it is E0292 (`... its method takes 'Object', which the engine does not declare`). A
host offers callbacks through interfaces of its own, with exact types, as it offers host functions.

A lambda literal where `I` is expected takes its parameter types from the method (1.2). A value of function type is
accepted when its type is exactly the mapped type. In overload resolution (language 10.4), a candidate accepts a
function argument when its parameter is such an interface of the argument's mapped type. A lambda literal without
written parameter types takes them from the parameter that every candidate of the call's arity has at its position
(M3's shared parameter types), mapped; when the candidates' parameters differ there, it is E0290.

### 5.2 The conversion

Generated code converts with `JavaAdapter.toJava(FunctionValue)Object` on an **adapter** linkage entry (10.3), then a
`checkcast` to `I`. `toJava`:

1. **freezes** the value (F8). An installation constant or an immortal run-time value is used as it is. A mortal or
   scoped value is copied, with every mortal **or scoped** counted object reachable from its captures copied into a new
   immortal object: storages flagged immortal (R7) and function values flagged immortal, so the copy shares nothing
   mortal with the VM and nothing with the arena (a scoped value can capture another scoped value without a copy, F11
   rule 6). The copy is **identity-memoised**: a work list visits each reachable mortal or scoped object once and maps
   it to its one copy, so shared data stays shared in the copy and the cost is linear in the
   distinct objects reached (a list holding each of 40 lists twice freezes 41 storages, not 81). The copy
   is invisible to scripts, since captures are immutable; it is an allocation point for M8, charged per object copied.
   A body running from the proxy that stores a captured collection into VM state stores an immortal storage, which the
   first change detaches (R7), as for an empty literal.
2. builds the **proxy**: `MethodHandleProxies.asInterfaceInstance(I, entry)`, where `entry` is a host entry (design
   5.6) around null checks of the non-null reference parameters (a `NullPointerException` to the Java caller naming the
   parameter, as `vm.function` throws) around an **adapter method** bound to the frozen value. Adapter methods live in
   the engine's **adapter units**, one method per pair of function type and interface: it takes the interface method's
   exact JVM parameters, reads the components of record arguments into scalars, calls through the value, and builds
   the result record. An exception thrown by a record's accessor or constructor there reaches the Java caller
   unchanged, as `defineVariable`'s accessor exceptions reach the host: no script code has run, or all of it has.
   Such an exception carries no module, even when the result record's constructor rejects what the script returned,
   and it does not count as a fault of any module for M8 (8).
   Adapters are generated when a module or snippet that converts to a new pair is installed or linked, at the host's
   depth, under the engine's lock, in a new small unit of the engine's loader; the engine keeps them as long as it
   lives, and their number is bounded by the distinct pairs in compiled code. So a proxy references the engine's
   adapter unit, its VM, and the function's own class through the frozen value's slot, and never the unit that
   converted it: a snippet that passes a published function to Java does not stay loaded through the proxy, and M7 can
   unload a module that converted another module's function.
3. **caches** the proxy in an installation constant, for one interface: converting the same named function, the same
   capture-free lambda or the same published path to the same interface again returns the same object, so a host API
   that removes a listener by identity works with named functions. The cache references only the proxy, the VM and the
   engine's adapter unit.

So passing a capture-free function to Java allocates once, and passing a capturing one allocates a proxy, a method
handle and the frozen copy each time, as a record crossing allocates (the brief's one boundary that allocates).

**Warm-up.** On JDK 25, the first `asInterfaceInstance` for an interface defines a hidden class in a new dynamic module.
`Engine.Builder.build()` therefore creates, for every declared class that is a host functional interface, one proxy
over a handle of the interface's method type that throws, which defines that class at the host's depth, and calls it
once, which initialises the class and links its call of the handle. The first call through a proxy also spins the
`LambdaForm`s of the converter's chain of handles (the null checks, the host entry, the adapter bound to its registers
and to the value), which the JDK shares by basic type; so `build()` also calls that chain once returning and once
throwing, around a stand-in for the adapter of the same basic types (`String` in place of each class), in a host entry
of its own. It pre-links the erased shape of the adapter's call through the value (2.3), and an adapter unit's class is
initialised when it is generated. No conversion and no first call through a proxy made deep in a recursion
initialises a class.

### 5.3 Lifetime, leaks and threads

- **Lifetime.** A proxy holds its VM (through the frozen value's slot and the host entry), the engine's adapter unit
  and the function's class, never the converting unit (5.2). They stay reachable while Java keeps the proxy; a host
  that drops a VM drops its proxies with it.
- **Calls** enter the VM as a host entry: on the VM's thread only, never concurrently with another call into the VM,
  like every VM API; a call made by Java code that a script called is a nested entry
  ([design 5.6](../../design/05-06-traps.md)). The VM does not check the thread, as it does not elsewhere. A Java API
  that calls its callback on another thread (an executor, a UI toolkit) must be given a function that hands the work
  back to the game thread through the host's own means. Callbacks are the likeliest way into a VM from another thread,
  so the Javadoc of `Vm` and of `Engine.Builder.declareClass` (for functional interfaces) warns
  in the words `vm.function` uses.
- **State.** The captures are the frozen ones; module and global variables are read as they are at the call.
- **After a failed installation** the call traps with `function unavailable` (2.5); after M7's reload it runs the
  function's current code or follows M7's binding rule (17).
- **Leaks.** Java sees only an object implementing `I`. `FunctionValue`, slots and storages never reach Java (the
  proxy's target is a bound method handle that only the host's code could unwrap), and scripts never see the proxy's
  class. A Java object that implements a functional interface and comes back from Java is a Java object (M3): scripts
  call its method; it is not converted into a function value (not planned).

`vm.function` (M2) is unchanged; it refuses an exported function whose signature holds a function type.

## 6. Modules

### 6.1 Exports

```
export-modifier = "export" , [ "global" ] ;
top-level-item  = [ export-modifier ] , ( function-declaration | struct-declaration | enum-declaration
                                        | variable-declaration | constant-declaration )
                | event-handler | statement ;
```

A module's top-level names are private unless marked `export`. Every kind of declaration can be exported:

| Declaration                    | What importers can do                                                     |
|--------------------------------|---------------------------------------------------------------------------|
| `export fn f`                  | call it, take it as a value (1.4); the host calls it too (M2)             |
| `export struct S`              | name it, construct it, read and write fields of its values, match it      |
| `export enum E`                | name it, construct and match its variants                                 |
| `export const c`               | use its value, folded into their code (one of function type: linked, 1.2) |
| `export let x`, `export var x` | read its current value; never assign it or change it in place (E0240)     |

Importers call the methods and operators of exported types as the owning module does.

- **Types export their members.** A struct's fields, methods and operator definitions, and a sum type's variants,
  methods and operators, are exported with the type; there is no per-member export, since a value whose fields cannot
  be read could not be matched or copied field by field. A struct field default is part of the type.
- **Exported signatures use exported types.** The parameters and result of an exported function, the fields of an
  exported struct, the fields of an exported enum's variants, the parameters and results of their methods and operators,
  and the type of an exported variable or constant must not name a private type of the module, at any depth (inside
  `Option`, `Result`, a collection, a function type): E0305 (`exported function 'apply' uses 'Hit', which is private
  to this module; export 'Hit' or keep 'apply' private`), once per private type and declaration, at the declaration's
  name; for a method or an operator, the type to keep private is its own (`exported method 'Report.first' uses 'Hit',
  ...; export 'Hit' or keep 'Report' private`). Otherwise an importer could hold values of a type it cannot name.
- **Exported signatures fit the host's calls.** The host calls an exported or published function through `vm.call`
  and `vm.function`, whose entry needs up to four slots more than the function: an exported function takes at most 251
  parameter slots, and a method or an operator of an exported type, which importers call through a call site, at most
  253; past them, E0234 (`... the limit is 251 for an exported function`). A private function keeps the JVM's 255
  (plan amendment 105).
- **Exported variables are read-only outside their module**: assigning one, calling a changing method on one, writing
  a field or element rooted at one, or iterating one with `for var` from another module is E0240 (`cannot assign to
  'combat.lastHit' because it belongs to module 'combat'`). Importers read the value as it is now, each time, as they
  read a global variable; reading one from another module is a read from a place (M5 R3) of that module.
- `export` before `on`, `import` or a statement stays E0108, with the message `only declarations of functions, types,
  constants and variables can be exported`.

### 6.2 Imports

```
import-declaration = "import" , identifier , [ "as" , identifier ] , ";"
                   | "from" , identifier , "import" , identifier , { "," , identifier } , ";" ;
named-type         = identifier , [ "." , identifier ] , [ type-arguments ] ;
```

```
import combat;
import inventory as inv;
from combat import applyDamage, Damage;

fn onTick() {
    let d = Damage { amount: 3, source: "trap" };
    applyDamage(d);
    combat.log("tick");                // a qualified name
    let slot: inv.Slot = inv.first();  // a qualified type
}
```

- `import m;` binds the name `m` in the module to module `m`; `import m as n;` binds `n` instead. `from m import a, b;`
  binds `a` and `b` to `m`'s exports of those names, which may be functions, types, constants or variables.
- A module name is the module's source name, a single identifier (`docs/language/02-source-files-and-modules.md` 2);
  there are no dotted module paths, since a source name has no hierarchy to mirror.
- Every import comes before the module's other items: an import after a declaration or a statement is E0117 (`imports
  must come before every other item of a module`), and so is an import in a snippet, whose scope is the global scope.
- Through `m.`, a module's exports are members: `combat.applyDamage(d)`, `combat.Damage { ... }`,
  `combat.Outcome.Hit { damage: 1 }`, `combat.lastHit`, and in types `combat.Damage` (a type path of two segments).
  A module name is not a value (E0231, `'combat' is a module, not a value`).
- **Unknown names.** Importing or reaching a name a module does not export, because it does not exist or is private, is
  E0302 (`module 'combat' exports no 'roll'`): one message for both, so that a module's private names cannot be probed.
- Types of other modules are named in diagnostics with their module: `combat.Damage`; a module's own types keep
  their plain names (plan amendment 64). A struct of one module and a struct of the same name in another are
  different types.

### 6.3 Name lookup and conflicts

A name is looked up in the local scopes, then among the module's own top-level names, then among its **imported
names** (the names bound by `import` and `from ... import`), then in the global scope. So:

- An imported name hides a global name of the same name silently, as a module's own name does, since globals may be
  defined after the module was written.
- An imported name that is also one of the module's own top-level names, or that two imports bind (`import combat;`
  and `from ui import combat;`, or `from a import x; from b import x;`), is E0303 (`'x' is imported from module 'b'
  and already defined in this module by the import from module 'a'`). Importing the same name twice from the same module
  is E0303 too. An import cannot bind a predeclared name (E0215: `import combat as math;`).
- Locals may still hide imported names, as they hide the module's own names.

### 6.4 Resolution, load order and cycles

**An import names an installed module.** A module is compiled against a snapshot of the VM's definitions
(`Vm.definitions()`), which M6 extends with the **interfaces** of the installed modules: each exported definition with
its signature, layout or value. An import of a module that is not installed in the snapshot is E0301 (`no module named
'combat' is installed`). So when modules are loaded one at a time, every module's imports are installed before it, and
no cycle can form: the load order is the order the host loads them in, and it is a dependency order by construction.

**Several modules at once.** For mods and games that ship sources together and do not want to sort them:

```java
public List<CompiledModule> compileAll(List<Source> sources, VmDefinitions definitions)   // Engine
public List<CompiledModule> loadAll(List<Source> sources)                                 // Vm
```

`compileAll` reads every source's imports, orders the sources so that each comes after the sources it imports (among
sources free to come next, the earliest in the list first), and compiles them in that order, each against the snapshot
plus the interfaces of the sources compiled before it, **publications included**: a global path a source publishes
(7.2) is in the snapshot of the sources that import it, directly or through other sources of the batch (plan amendment
87). A source that uses a path another source of the batch publishes, without importing it so, would compile or fail
depending on list order; it is E0310 (`'spawnWave' is published by module 'waves' of this batch; import 'waves' to
use it`), for every use of the name: a call, a value, a type, a construction, a read or an assignment; importing
orders it. Two sources of the batch that publish the same path are E0306 on each of them, each naming the other
(`'spawnWave' is already defined in the global scope by module 'mod2'; ...`). It returns the compiled
modules in that order.

- A **cycle** among the sources is E0304 on each import that is part of it, naming the cycle from its module earliest
  in the list, in import order (`modules 'a', 'b' and 'c' import each other: a imports b, b imports c, c imports a`).
  Nothing is compiled, and these are the only diagnostics: a cycle has no load order, and the language has no forward
  declarations across modules that could break it. The fix is to move what both need into a third module, which the
  message says. A module that imports itself is E0304 too (`module 'a' imports itself`), reported by its own
  compilation as outside a batch: it is not a cycle of the batch, and the other sources still compile (plan
  amendment 78).
- If any source has compile errors, `compileAll` returns nothing and throws one `CompilationException` carrying the
  diagnostics of every source, in dependency order. To find them, the sources that do not import a failing one,
  directly or not, are still compiled; those that do are not, since the interface they import may be wrong.
- Two sources of the same module name, or a source whose module is installed in the snapshot, are an
  `IllegalArgumentException` before anything is compiled.

`loadAll` is `compileAll` against `definitions()` followed by `install` of each module in that order, stopping at the
first one whose initialiser traps: the modules before it stay installed, it and the ones after it are not, and the trap
is thrown. Installing a batch all or nothing would need uninstalling the modules installed before the trap, which M7's
unloading makes possible; until then the host knows exactly which modules are installed (`loadAll` documents it, and
the trap names its module). Compiled modules can also be installed one by one with `install`, in the returned order.

### 6.5 Installation checks

A compiled module records, for each export of another module it uses, the definition it was compiled against, as it
records the global definitions it uses (design 5.8). An importer's code depends on the **layout** of every type that
crosses, at any depth, whether or not it names that type: `a.apply(a.make())` passes a `Damage` scalarised without ever
naming `Damage`. So each recorded definition carries an **interface fingerprint** over the transitive closure of the
types it mentions:

- a function, method or operator the importer uses: its parameter and result types. Every method and operator of a
  type that the importer calls is recorded as a definition of its own, so the importer depends on the signature of
  each member it calls, and on no other;
- a variable: its type, and whether it is `let` or `var`, since an importer may assign a `var`; a constant: its type
  and value (a function part of the value, of a function type or in a struct's field, by its identity, 1.2, plan
  amendment 63);
- a struct or sum type: its **layout** only: a struct's fields in order, with their types and their defaults (which
  importers fold into their constructions); a sum type's variants in order, with their form (positional or named),
  fields and types. Adding a method to a type, or changing one the importer does not call, changes nothing the
  importer depends on, which matters most to M7's reload, where adding a helper method is the commonest edit;
- and, recursively, the layout of every struct and sum type that any of these types mentions, through fields,
  variants, `Option`, `Result`, collections and function types, of any module, each by its module and name. The
  fingerprints are computed when the exporting module is compiled, each type's layout once, and held by its interface;
  an importer records copies of those it uses (plan amendments 75, 77).

The same fingerprint covers what a module uses of the global scope that modules published (7.2), beside the host
definitions design 5.8 already checks: a publication's fingerprint is keyed and written by its path, so that a
function's is the same whichever module owns the path, and the owner is part of what is compared (plan amendment 86).
`install` checks, before it links anything, that each module the importer uses
is installed in this VM and that every recorded fingerprint, the types reached included, equals the installed one.
Otherwise it throws `DefinitionsChangedException` naming the first difference (the definition, or the type and the
field, variant or default), in the order the module first uses them, and installs nothing. So a change of layout never
reaches linking, where a mutable call site of another type would throw a raw `WrongMethodTypeException`, and never
passes silently, as a reordering of two `i32` fields with the same JVM type would. This matters because a compiled
module can be installed in another VM of the same engine, where a module of the same name may differ, or after the
modules of its `compileAll` batch were replaced by others loaded one by one.

**Reload.** M6 never replaces or removes a module: a module name stays taken until the VM is dropped
(`IllegalStateException`, as before). Replacing a module, and what happens to the modules that import it, is M7's hot
reload, which rechecks these fingerprints (17).

### 6.6 Cross-module linkage

Generated code reaches another module only through linkage entries resolved at install (design 5.2), never by naming
its class: an importing module's class does not reference the exporting module's class, so the exporting class can be
replaced by M7 without recompiling its importers.

| Use                                              | Linkage                                                            |
|--------------------------------------------------|--------------------------------------------------------------------|
| a call of an exported function, method, operator | `invokedynamic` to its **script call site** (below)                |
| a named function as a value                      | its immortal value (F3); its slot targets the call site            |
| a read of an exported variable                   | the owner's cell, through an `ImportedVariable` entry              |
| an exported type                                 | nothing: values are scalars; column shapes are structural (a)      |
| an exported constant                             | folded at compile time; of function type, `FunctionConstant` (1.2) |

(a) Shapes compare by their column codes, as in M5 4.1, but the logical layout and display name a shape records (M5
16, for M7's per-type migration and M9's inspection) name the declaring module's type: a shape built for `a.Damage`
in any module records `a.Damage`.

A **script call site** is a VM-owned `MutableCallSite` per exported function, method and operator per installation,
of the scalarised type (M4 4.1), reached through `Linkage.callSite` and targeting the method itself, never wrapped (the
return-register rule). It is a second call site beside the host's (design 5.5), which takes records.

New linkage request kinds: `ImportedFunction` (module, name, script signature) and `ImportedVariable` (module, name,
type); `ModuleVariable` keeps naming the module's own cells. A cross-module call costs the same as a call to a host
function defined on the VM: one `invokedynamic` of a mutable call site, which HotSpot inlines through.

### 6.7 Isolation

What a module can never see or touch of another, and how each is enforced:

- **Private names**: never bound by an import (E0302), never linked, and the importing class has no reference to the
  exporting class, so no constant pool can reach them; the sandbox audit checks that a module's constant pool references
  no other module's class (12).
- **Private state**: only exported variables' cells are linked into other modules, and only for reading; everything
  else in another module is reachable only by calling its exported functions.
- **Values**: a module's private struct values can cross only as values of an exported type, which E0305 guarantees. A
  function value of another module runs that module's code with that module's state, as calling its exported function
  would; a module that hands out a function value of a private function chooses to.
- **Names**: two modules may declare the same names; a module sees another's names only through its imports, and the
  global scope only what modules publish there (section 7).

Isolation is enforced by the compiler and the linkage, not by class loaders: each unit already has its own loader
(design 5.3), and generated code is audited, so a module cannot name what it was not given.

### 6.8 Snippets

Snippets keep their scope: their own locals, then the global scope (`docs/language/11-scopes-snippets-and-modules.md`
11.2). They see what modules publish there (section 7) and no module's exports; evaluating a snippet in a module's scope
is M9's debug console, and M6's linkage kinds are the ones M9 extends to a module's private names. In a snippet:

- named functions published into the global scope are values; `events.x.raise(...)` works;
- a snippet depends on each publication it uses as on a host definition (5.8), but by the publication's fingerprint
  (6.5), so that the engine's snippet cache never gives a VM a snippet compiled against a different publication, and a
  snippet compiled in another VM where the same module is installed runs (plan amendments 88, 117);
- `events.x.subscribe(...)` is E0309 (`'subscribe' can only be called in a module's code`): a subscription is owned by a
  module (9.3), and a snippet has none;
- a lambda must be inlined (4.2) or direct (2.2): any other lambda in a snippet is E0294 (`a lambda written in a
  snippet must be called or passed to a collection member where it is written`), since a function value would keep the
  snippet's class, which the snippet cache evicts, alive, and has no stable identity for M7 to save.

### 6.9 Checked cases

- `a` exports `fn`, `struct`, `enum`, `const`, `let` and `var`; `b` imports `a` both ways and uses each.
- `b` assigns `a.score`, adds to `a.items`, writes `a.items[0].hp` and iterates `a.items` with `for var`: E0240 each.
- `b` reads `a.items` while calling `a.addItem()` in the same expression: the read is protected (R3), its value is the
  one before the call.
- `a` exports `fn hit() -> Hit` with `Hit` private: E0305; through `Option<List<Hit>>`: E0305.
- `b` imports `a.secret` (private) and `a.missing`: the same E0302 message.
- `import a; from c import a;`: E0303; `from a import x;` with a module function `x`: E0303.
- `import missing;`: E0301; `import self;` in `self`: E0304.
- `compileAll` of `a ↔ b`: E0304 on both imports, nothing compiled; of `a → b → c` listed `c, a, b`: order `c, b, a`.
- `loadAll` where the second module's initialiser traps: the first installed, the second and third not; loading the
  second again works.
- A module compiled against VM 1 where `a` exports `fn f(x: i32)`, installed in VM 2 where `a` exports `fn f(x: f32)`:
  `DefinitionsChangedException`.
- `b` uses only `a.apply(a.make())`, never naming `a.Damage`, compiled against `a` and installed where `a.Damage` has
  its two `i32` fields swapped, a field retyped to `f32`, a changed default, or (for an enum reached only through
  `make`'s result) a variant added: `DefinitionsChangedException` naming `a.Damage` each time, never a
  `WrongMethodTypeException`. Reached also by `compileAll([a, b])`, `load(a')` in another VM, `install(b)` there.
- `a.Damage` gains a method, or changes one `b` does not call: `b` installs. A method `b` calls changes its signature:
  `DefinitionsChangedException` naming that method.
- `compileAll([ui, waves])` where `ui` uses the published `spawnWave` without importing `waves`: E0310; with the
  import, `waves` is compiled first and `ui` compiles.
- Same-named private structs in `a` and `b` passed across: E0210 (in `b`: `expected 'a.Point', found 'Point'`).
- Two modules each with a private `var count`: independent.
- `b` calls `a.f`, which traps: the trap names `a`, its stack shows `b`'s frame below `a`'s.

## 7. The global scope

### 7.1 Rules

The global scope keeps the rules of `docs/language/11-scopes-snippets-and-modules.md` 11.1: one per VM, paths and
namespaces, engine definitions shared and fixed, VM definitions made and redefined by the host. M6 adds modules as a
third kind of definer, under one ownership rule: **every global path has one owner** (the engine, the host, or a
module), and only its owner defines, redefines or assigns it, unless the host lets a module take over a function (7.3).

### 7.2 Publishing

`export global` on a declaration exports it (6.1) and also **publishes** it into the global scope at the one-segment
path of its name:

```
export global fn spawnWave(size: i32) { ... }
export global const MAX_WAVE = 12;
export global var waveNumber = 0;
export global struct Wave { size: i32, delay: f32 }
```

| Published        | Other modules and snippets                        | The host                                 |
|------------------|---------------------------------------------------|------------------------------------------|
| a function       | call it, take it as the path's value (1.4)        | calls it as an exported function (M2)    |
| a constant       | use its value, folded                             | —                                        |
| a variable       | read it; never assign or change it (E0240)        | reads it through `vm.variable(path)` (a) |
| a struct or enum | name, construct and match it, as an imported type | —                                        |

(a) When its type is one a host variable can have (`i32`, `f32`, `bool`, `string`, `string?`, a declared class,
nullable or not); `set` throws `IllegalStateException`. Other types are refused with `IllegalArgumentException` until
M9's inspection. E0240's message names the owner: `cannot assign to 'waveNumber' because it belongs to module 'waves'`.

- **When.** The paths are checked when the module is compiled (E0306 below) and reserved when its installation starts:
  a module installed between the compilation and the installation that defined one of them makes `install` throw
  `DefinitionsChangedException`. The definitions become visible to later snapshots when the initialiser returns, with
  the module's exports; a failed installation frees them (2.5). The module's own code reaches them as its own names,
  directly.
- **Conflicts.** A published path that is defined (by the engine, the host or a module) or is a namespace is E0306
  (`'spawnWave' is already defined in the global scope by module 'waves'; a module cannot replace another's definition
  unless the host permits it`, `... by the host`, `... is a namespace`); a published path has one segment, so no
  prefix of it can be a definition (plan amendment 84). A host definition (`defineVariable`, `defineFunction` and
  their kinds) of a path a module published, or that a module being installed publishes, throws
  `IllegalStateException`, and so does one that would make it a namespace.
- **Signatures.** A published function's global definition carries its script signature, struct, sum type, collection
  and function types included, as a new `ScriptFunctionSignature` (beside the host's `FunctionSignature`, which only
  takes host types). Other modules call it through the `GlobalFunction` linkage of design 5.8, whose call site targets
  the module's script call site (6.6), as a script call (plan amendment 85). Its fingerprint (6.5) covers the types
  it mentions.
- **Variables.** Another module, or a snippet, reads a published variable through an `ImportedVariable` linkage entry
  on the owner's cell, resolved by the owner and the name, as an import of it would be: the path is the name, and the
  owner of a variable never changes, which the publication's fingerprint checks (6.5; plan amendment 86).
- **Values.** A function taken as a value through the path is the installation constant of the VM's path slot (2.1),
  whose target is the global call site's dynamic invoker: it runs what the path names at each call. A new linkage
  request, `GlobalFunctionValue`, resolves it.

### 7.3 Replacement

A module replaces a function another definer owns only with the host's permission:

```java
public void permitReplacement(String path, String moduleName)   // Vm
```

- The path must name a function defined in this VM by the host or published by a module, not an engine definition,
  which every VM shares (`IllegalArgumentException`). The permission names the one module that may replace it. It stays
  until that module's installation succeeds, or until `permitReplacement` gives it to another module; while it waits,
  the host may still redefine the path, as long as it stays a function. A permitted module that never publishes the
  path changes nothing.
- Permissions are part of the definitions snapshot (`Vm.definitions()`), since E0306 is decided at compile time, and
  `install` checks the permission again (`DefinitionsChangedException` if it was given to another module since).
- A module so permitted publishes `export global fn` at that path without E0306. Its function must have the same script
  signature as the definition it replaces, and, for a host function, take and return only host types (`i32`, `f32`,
  `bool`, `string`, declared classes, structs with a primary record; E0306, `'roll' can be replaced only by a function
  of type 'fn(i32) -> i32'`).
- When the initialiser returns, the global definition's call site is retargeted and the module becomes the path's
  owner. A module's published path is retargeted to the new module's script call site. A host function's call site,
  whose type takes records and whose wrapper maps exceptions (`HostCallAdapter`), is retargeted to the module
  function's host bridge (`f$host`, design 5.5), which has exactly that type, inside the same wrapper (a `ScriptTrap`
  passes through it unchanged). Modules compiled against the old definition keep working, since the signature is the
  same, and the values taken through the path follow (1.4). The previous owner's code calls its own function directly
  by name, so a replaced module function keeps running for its own module; host code calling the host function
  directly is unaffected.
- Once a module owns the path, the host can never define it again in this VM (`IllegalStateException`), until M7 can
  unload the module. A path the host defined stays a host function's path for 1.4: it is not a value, even after a
  module replaced it, since its call site has the host's record-taking type.
- `Vm.definingModule(path)` (8) reports the new owner.

Only functions can be replaced: replacing a variable or a type would change state or layouts other modules compiled
against, which only M7's reload can rebind.

### 7.4 Checked cases

- `waves` publishes `spawnWave`; `ui` stores `let f = spawnWave;` and `handlers.add(spawnWave)`; the host permits
  `mod2`, which replaces it: `spawnWave(3)`, `f(3)` and `handlers[0](3)` all run `mod2`'s function; inside `waves`,
  `spawnWave(3)` still runs its own.
- A host function `roll(i32) -> i32` replaced by a module function taking and returning `i32`, and one taking a
  record-mapped struct: scripts compiled before and after call the module's function; a trap in it reaches the caller
  as a trap of the module.
- A replacement with another signature: E0306; without permission: E0306; permission given to `mod3` between `mod2`'s
  compilation and its installation: `DefinitionsChangedException`.
- The host redefining a replaced path: `IllegalStateException`.
- A published variable read by another module and by the host; assigned by another module: E0240; `set` by the host:
  `IllegalStateException`.

## 8. Attribution

The brief asks that the host can attribute "everything to a module: which module defined a name, which module a
runtime error came from, and how much time each module used". M6 gives the first two:

- **Definitions.** `Vm.definingModule(String path) -> Optional<String>` names the module that published a global
  path, and is empty for the host's and the engine's definitions and for namespaces. A compiled module's exports are
  its own (`CompiledModule.moduleName()`).
- **Traps.** A trap's module (`ScriptTrap.moduleName()`) stays the module of its innermost script frame. M6 fixes which
  module each new kind of frame belongs to: a lambda's frame to the module whose source contains it, wherever the value
  travelled; a handler's frame (`on entityHit`) to its module; a function value of a failed installation to the module
  whose installation failed (`function unavailable`); an adapter method has no script frame, and an exception of a
  record accessor or constructor in it carries no module and is no module's fault (5.2); a raise has no frame of its
  own. So a module that calls another module's function value with bad data is not at fault for a
  trap inside it, and the reverse: as for direct calls.
- **Handlers.** Each registry entry records its owner (9.3); a trap in a handler reaches the host's listener with the
  trap, whose module is the handler code's module.
- **Time** per module is M9's timing, which the brief also lists under M9 ("time and budget consumed per module and per
  entry point, cheap enough to leave on in development builds"): measuring it needs a clock read at each boundary
  between modules, which only pays for itself together with M8's budgets and M9's inspection. M6 makes the boundaries
  explicit so that M9 can add the hooks without changing code generation's shape: every cross-module transfer of control
  goes through a script call site (6.6), a function slot (2.1), the dispatcher (9.5) or a host entry, each a VM-owned
  method handle M9 can wrap in development builds.

## 9. Events

### 9.1 Declaring events

Events are declared by the host on the engine:

```java
Engine.builder()
        .declareClass(Monster.class)
        .declareEvent("entityHit", ScriptType.of(Monster.class), ScriptType.I32)
        .declareEvent("player.enteredArea", ScriptType.STRING)
        .build();
```

```java
public Builder declareEvent(String path, ScriptType... parameterTypes)   // Engine.Builder
```

- The path follows the rules of global paths, in a separate namespace reached through `events`: `events.entityHit`,
  `events.player.enteredArea`. A path is an event or a namespace of events, never both.
- The parameter types are those of a host function's parameters: `i32`, `f32`, `bool`, `string`, declared classes, and
  the types of records declared or mapped as structs, all non-null, in at most 252 parameter slots, one per scalar and
  at least one per parameter: a host's raise is a host entry, whose exception handler takes the throwable and the pin
  stack's depth before the arguments, and a method handle's call takes at most 255 slots, the handle included (plan
  amendment 93). An event has no result: it notifies, it does not ask.
- Events are engine definitions, shared by every VM of the engine and fixed: a compiled module that handles or raises
  an event needs its parameter types at compile time, and per-VM events would add redefinition rules no host asked for.
  Scripts do not declare events: a module that wants to notify others exports a function, or a list of function values.

An event has several parameters rather than one payload struct (the milestone-0 draft): handlers receive the values
directly (`on entityHit(target, damage)`), the host raises it from primitives without building a record, and a host
that wants a payload declares one struct parameter.

### 9.2 Declared handlers

```
event-handler = "on" , path , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" , block ;
```

```
on entityHit(target, damage: i32) {
    if damage > 10 { print("ouch"); }
}
```

- At the top level of a module only (E0118, `event handlers can only be declared at the top level of a module`; in a
  snippet too). A module may declare several handlers for one event.
- Parameter types are optional; a written one must equal the event's (E0210). An unknown event is E0307 (`no event
  named 'entityHit' is declared`); a different parameter count is E0308 (`event 'entityHit' has 2 parameters, but this
  handler takes 1`).
- The body is a function body without a result (`return;` allowed), with its parameters as immutable bindings. Its frame
  is named `on entityHit` (`on player.enteredArea`). A handler is not a value and has no name to call it by.
- A declared handler is registered when its module's initialiser returns, in declaration order; it is never removed
  in M6 (M7 replaces declared handlers on reload, `docs/language/12-events.md`).
- For the initialisation check (E0239), a handler's body is not top-level code: it runs after the initialiser.

### 9.3 Subscriptions

```
var logging: Subscription = events.entityHit.subscribe(fn(target, damage) => log(damage));
logging.cancel();
```

- `events.e.subscribe(f) -> Subscription` takes a function of exactly the event's function type (`fn(Monster, i32)`),
  a lambda taking its parameter types from it; the subscription is active from its return. It is a call that runs no
  script code. It is an allocation point (9.6).
- `s.cancel()` deactivates the subscription; cancelling an inactive one does nothing. A `Subscription` has no other
  member.
- **`Subscription`** is a handle, like a Java reference: copies refer to the same subscription, and cancelling through
  one cancels it for all. It has no `==` and no text form, cannot be a map key, cannot be returned to the host (E0279),
  and can be held anywhere else a value can (variables, fields, elements). It is not counted: the registry, not the
  handle, holds the subscription.
- **Owner.** A subscription is owned by the module whose code contains the `subscribe` call, wherever the function
  comes from; a subscription made from the initialiser of a module whose installation then fails is cancelled (2.5).
  `subscribe` in a snippet is E0309 (6.8).
- `events.e` alone is not a value (E0231, `'events.entityHit' is an event, not a value`), and its members are
  `subscribe` and `raise` only (E0230).

### 9.4 Raising

**From scripts**, `events.e.raise(arguments)` is a statement: the arguments are evaluated left to right, then the event
is dispatched (9.5), then the statement completes. It is allowed anywhere, in snippets and handlers included. It is a
call that runs script code (R3, W0007, E0289).

**From the host**:

```java
public <F> F event(String path, Class<F> functionalInterface)          // Vm
public void raise(String path, @Nullable Object... arguments)          // Vm
```

`vm.event` returns an implementation of a host functional interface (as `vm.function` requires) whose method raises
the event: its parameters must be exactly the event's Java types (`int`, `float`, `boolean`, `String`, the declared
class, the record class) and its result `void` (`IllegalArgumentException` otherwise). Calling it allocates nothing
when the event has no record parameters, and raises a `NullPointerException` naming the parameter for a `null`
reference. `vm.raise` takes boxed arguments, as `vm.call` does, for tools and tests. Both are host entries (design 5.6):
on the VM's thread, nested when Java code a script called raises an event. For an event with record parameters, the
host-facing method reads the records' components before any handler runs; an exception thrown by an accessor reaches
the host unchanged, as `defineVariable`'s does, and no handler runs.

### 9.5 Dispatch

| Question                       | Rule                                                                           |
|--------------------------------|--------------------------------------------------------------------------------|
| which handlers run             | the registry's active entries when dispatch begins, less those cancelled since |
| in what order                  | by module, then declared handlers, then subscriptions (below)                  |
| a handler subscribes           | the new handler first runs for the next raise, a nested one included           |
| a handler cancels              | the cancelled handler runs no more, in this dispatch and every enclosing one   |
| a handler raises an event      | a nested dispatch, with its own snapshot, runs to its end inside the handler   |
| a handler traps                | its call ends; the others run, unless the host's listener stops the dispatch   |
| a handler raises a JVM `Error` | the dispatch and the host's call end, as anywhere else (design 5.6)            |

**Order.** Modules come in the order their installations began; within a module, its declared handlers in
declaration order, then its subscriptions in subscription order. Re-entrant dispatch is bounded by the call depth; a
stack overflow is an `Error`: a handler that overflows, by raising its own event or by any other recursion, ends the
dispatch and leaves the raise as `call depth exceeded`, without the listener or the later handlers being called. A failed installation cancels every entry whose value's slot is its own, whoever owns
the entry (2.5), so no handler of a function that never existed stays registered. An entry whose own value only wraps
a function of the failed installation stays, and traps at each raise, reported by the policy below (2.5).

**Traps in handlers.** The brief requires that a trap in one handler not stop the others unless the host asks:

```java
public void setEventTrapListener(@Nullable EventTrapListener listener)   // Vm

@FunctionalInterface
public interface EventTrapListener {
    void handlerTrapped(String eventPath, ScriptTrap trap);
}
```

- With a listener, each handler trap is passed to it once the handler's frames are unwound. Returning continues the
  dispatch with the next handler. Throwing stops it: the exception leaves the raise, a `ScriptTrap` as it is, and any
  other exception, from a raise in a script, as a `java exception` trap at the raise's line (as a host function's
  exception would), or, from a host raise, unchanged.
- Without a listener (the default), the remaining handlers run, then the first trap is thrown, with the later ones
  added as suppressed exceptions: no trap is silent, and every handler ran.

**What the dispatcher does**, per event per VM, for each entry of the snapshot (an array read once):

1. skip the entry if it is cancelled;
2. record the pin stack's depth; protect the entry's function value (F9);
3. call the value's target with `invokeExact`, the event's arguments as scalars;
4. on a `ScriptTrap`: `unwindTo` the recorded depth, clear the reference return registers (as a host entry does), and
   apply the trap policy above;
5. `unwindTo` the recorded depth, which undoes the protection on the normal path and, being idempotent (M5 3.2), does
   nothing after step 4: the trap path never releases twice.

The dispatcher is generated: the engine's **event bridge unit**, a class compiled once per engine with one dispatch
method per event of the scalarised parameter types (a loop with a handler for `ScriptTrap` only, the per-trap work in
runtime methods), and one host-facing method per event with record parameters that reads their components. It is
audited like the global bridges it sits beside (design 5.8). Scripts raise through an `Event` linkage entry, an
`invokedynamic` to a per-VM constant call site bound to the event's registry and wrapped with the exception mapping of
host functions; a script passes a struct argument as its primary record, as to a host function, so that the call site
of an event with record parameters is its host-facing method (plan amendment 95). Each declared handler is reached
through a `DeclaredHandler` linkage entry, the installation's immortal value of the handler, as a `FunctionConstant`
is, which installation registers with the owner installation once the initialiser returns; each subscription through
an `EventSubscriber` linkage entry, per installation, which records the owner (plan amendment 94).

### 9.6 Registries

Each VM has one registry per declared event, created with the VM: a field holding an array of entries in dispatch order,
replaced, never changed, by each subscription, cancellation and installation (copy-on-write). An entry is the
`Subscription` object itself: its function value (a counted reference, F1, item 7), its owner installation, and its
order key (the module's installation sequence, declared before subscribed, and a sequence number). After `cancel`
releases the value, the entry's reference to it is cleared (F9), which marks it cancelled, so a handle kept in VM
state holds no function value and no capture (plan amendment 101). So:

- raising allocates nothing: the dispatcher reads the array and loops;
- `subscribe` allocates the entry and a new array, `cancel` a new array, both O(handlers); games subscribe rarely and
  raise often;
- the registry's active entries are roots of the recount (3), and the VM's invariants check that each active entry's
  value is held.

### 9.7 Checked cases

- Two modules with declared handlers and subscriptions for one event, installed `b`, `a`: `b`'s run first, declared
  before subscribed.
- A handler that cancels a later handler, an earlier one, itself, and one of another event; a handler that subscribes
  a new handler; each in a nested raise of the same event, checking that the outer dispatch skips what the inner one
  cancelled.
- A handler that traps, with no listener (all ran, first trap thrown, second suppressed), a listener that returns, and
  a listener that rethrows (the remaining handlers did not run).
- A handler trapping while it pins a list (`for var`) and holds a protected value: after the dispatch, `VmInvariants`
  holds and the list can be changed.
- A raise from a script inside a `for var` over a module variable a handler writes: `collection modified during
  iteration` or `collection is borrowed` in the handler, reported by the policy.
- `vm.event` with an interface of the wrong types; a `null` argument; a call from a script's Java callback (nested).
- A handler raising its own event recursively until `call depth exceeded`.
- Subscribing in a snippet (E0309), `on` in a function (E0118), unknown event (E0307), wrong count (E0308), a written
  parameter type that differs (E0210).
- A module whose initialiser subscribes and then traps: the subscription never runs.
- Module `a`'s initialiser calls `b.register(fn(m, d) => ...)`, where the installed `b` subscribes what it is given,
  and then traps: `b`'s entry is cancelled with `a`'s installation, and later raises run `b`'s other handlers without
  `function unavailable`.
- An event with a record parameter whose accessor throws, raised through `vm.event`: the exception reaches the host
  unchanged and no handler ran.
- `a`'s initialiser calls `b.register(f)`, where `b` subscribes `fn(m, d) => f(m, d)`, and traps: `b`'s entry stays;
  each later raise traps in it with `function unavailable`, reported to a listener, or thrown after the other handlers
  ran when there is none.
- 1,000 raises of a 10-handler event from Java allocate nothing (13).

## 10. Public API and runtime

### 10.1 Public API

Every addition is `@since 0.1.0`, the version not yet released.

| Type                | Member                                                             | Section |
|---------------------|--------------------------------------------------------------------|---------|
| `Engine.Builder`    | `declareEvent(String path, ScriptType... parameterTypes)`          | 9.1     |
| `Engine`            | `compileAll(List<Source>, VmDefinitions)` → `List<CompiledModule>` | 6.4     |
| `Vm`                | `loadAll(List<Source>)` → `List<CompiledModule>`                   | 6.4     |
| `Vm`                | `permitReplacement(String path, String moduleName)`                | 7.3     |
| `Vm`                | `definingModule(String path)` → `Optional<String>`                 | 8       |
| `Vm`                | `<F> F event(String path, Class<F> functionalInterface)`           | 9.4     |
| `Vm`                | `raise(String path, Object... arguments)`                          | 9.4     |
| `Vm`                | `setEventTrapListener(EventTrapListener listener)`                 | 9.5     |
| `EventTrapListener` | new: `void handlerTrapped(String eventPath, ScriptTrap trap)`      | 9.5     |
| `TrapKind`          | `FUNCTION_UNAVAILABLE` (`function unavailable`)                    | 2.5     |

Changed behaviour: `Vm.variable(path)` also returns published variables, whose `set` throws `IllegalStateException`;
`defineVariable`, `defineFunction` and their kinds throw `IllegalStateException` on a path a module owns (7.2);
`function` and `call` throw `IllegalArgumentException` for a function whose signature holds a function type or a
`Subscription` (1.1).

No `ScriptType` names a function type, a `Subscription` or another module's type: the host never holds a function
value (it holds proxies, 5.2) and reads module state only through published variables of host types, until M9.

### 10.2 Support classes

In `be.imgn.script.internal.runtime` and its `support` package, which generated code references (12):

- `Counted`, a new sealed abstract class holding `holders`, the borrow checker's version and `next` (M5 2.3),
  permitting `Storage` and `FunctionValue`; `Storage` keeps its immortal flag, pins and loans; `FunctionValue` encodes
  its state (mortal, immortal, scoped, and popped under the checker) in `holders` (F11 rule 9).
- `FunctionValue` (2.1), `FunctionSlot` (2.1), `JavaAdapter` (5.2).
- `EventRegistry` (9.6) and `Subscription`, its entry and the scripts' handle (9.3).
- `ColumnStorage` gains the removal marks, the key scratch and the sorts (4.2).
- `PinStack.protect(FunctionValue)`, and the arena of scoped values with its `SCOPED` entries and
  `PinStack.pushScoped(FunctionSlot)` (F11); `VmCounts`, `VmInvariants` and `BorrowChecks` cover counted objects and
  the arena (3, F11).
- The engine's adapter units (5.2) and event bridge unit (9.5), generated, beside the global bridges.

### 10.3 Linkage entries and signatures

| New linkage request   | Resolves at install to                                                                     |
|-----------------------|--------------------------------------------------------------------------------------------|
| `FunctionConstant`    | an installation's immortal value of a named function or of a constant naming one (F3)      |
| `LambdaConstant`      | an installation's immortal value of a capture-free lambda, by its identity (F3)            |
| `FunctionSlotEntry`   | the installation's slot of an allocating or scoped lambda, to create its values            |
| `GlobalFunctionValue` | the installation constant of a published path's slot (7.2)                                 |
| `ImportedFunction`    | another module's script call site (6.6)                                                    |
| `ImportedVariable`    | another module's cell (6.6)                                                                |
| `JavaAdapter`         | the VM's converter over the engine's adapter for one function type and interface (5.2)     |
| `Event`               | the VM's event call site (9.5)                                                             |
| `DeclaredHandler`     | an installation's immortal value of a declared handler, which it registers (9.5)           |
| `EventSubscriber`     | the event's registry, with the owner installation (9.5)                                    |

New signatures in the snapshot: `ScriptFunctionSignature` (7.2), `ModuleInterface` (an installed module's exports and
their fingerprints over the types they reach, 6.5), the replacement permissions (7.3), and `EventSignature`, on the
engine (9.1).

## 11. Diagnostics and traps

Codes continue the numbering of `docs/DIAGNOSTICS.md`. The semantic range E0290–E0299 has ten free codes, too few for
M6; the header gains a fourth range, **`E03xx` for errors about modules, the global scope and events**, which later
milestones' module-level errors (M7's reload refusals that are compile errors, if any) continue.

New codes, each with its section and an example message:

- **E0117** (6.2): `imports must come before every other item of a module`.
- **E0118** (9.2): `event handlers can only be declared at the top level of a module`.
- **E0290** (1.2, 5.1): `the parameter types of this lambda cannot be inferred; write them, as in 'fn(x: i32) => ...'`.
- **E0291** (1.2): `this lambda takes 1 parameter, but 'fn(i32, i32) -> bool' takes 2`.
- **E0292** (5.1): `a function of type 'fn(i32) -> i32' cannot be passed as 'LongUnaryOperator': its method takes
  'long'`.
- **E0293** (4.1): `'List<vec3>' cannot be sorted: 'sort' needs elements of type i32, f32 or string; use 'sortBy'`.
- **E0294** (6.8): `a lambda written in a snippet must be called or passed to a collection member where it is written`.
- **E0301** (6.4): `no module named 'combat' is installed`.
- **E0302** (6.2): `module 'combat' exports no 'roll'`.
- **E0303** (6.3): `'x' is imported from module 'b' and already defined in this module by the import from module 'a'`.
- **E0304** (6.4): `modules 'a' and 'b' import each other: a imports b, b imports a; move what both need into another
  module`.
- **E0305** (6.1): `exported function 'apply' uses 'Hit', which is private to this module; export 'Hit' or keep 'apply'
  private`.
- **E0306** (7.2, 7.3): `'spawnWave' is already defined in the global scope by module 'waves'; a module cannot replace
  another's definition unless the host permits it`.
- **E0307** (9.2): `no event named 'entityHit' is declared`.
- **E0308** (9.2): `event 'entityHit' has 2 parameters, but this handler takes 1`.
- **E0309** (9.3): `'subscribe' can only be called in a module's code`.
- **E0310** (6.4): `'spawnWave' is published by module 'waves' of this batch; import 'waves' to use it`.
- **W0008** (1.3): `'count' is captured by value here and changed afterwards; the lambda keeps the value it had when it
  was created`.

Codes whose use or message changes:

- **E0108**: `only declarations of functions, types, constants and variables can be exported`.
- **E0207**: no longer for a module's functions, imported ones or published ones; for the others it adds the hint to
  wrap the function in a lambda (1.4).
- **E0216**: also `cannot assign to 'count' because it is captured by value` (1.3).
- **E0230**: no longer for `sort`, `sortBy`, `indexWhere`, `find`, `any`, nor `removeWhere` on a list; still for
  `removeWhere` on an array and for these members on maps.
- **E0234**: also for an exported or published function past 251 parameter slots, and a method or an operator of an
  exported type past 253 (6.1; plan amendment 105).
- **E0231**: also `'combat' is a module, not a value`, `'events.entityHit' is an event, not a value`.
- **E0237**: no longer for `events` and `Subscription`; `Coroutine` remains (M10).
- **E0239**: its call graph gains the lambdas written in a function and the functions it takes as values (1.4).
- **E0240**: also `cannot assign to 'combat.lastHit' because it belongs to module 'combat'` (6.1, 7.2).
- **E0285**: gains the verb `reorder` (4.1).
- **E0258**: also for a function type past 253 parameter slots (1.1; plan amendment 105).
- Reused as they are: E0202 and E0205 (no `==` or text form of function values and subscriptions), E0210 (types of
  lambda parameters and handlers, struct types of different modules), E0215 (an import binding a predeclared name),
  E0206 (a lambda alone as a statement), E0217 (`break` in a lambda), E0222 (a block-bodied lambda's result), E0226 (a
  constant of function type, 1.2 rule 5), E0253, E0279, E0283, E0284, E0286, E0289 (also for a scoped lambda's captures,
  F11 rule 3).

**Traps.** One new kind, `FUNCTION_UNAVAILABLE` (`function unavailable`), raised by a call through a function value of
an installation that failed, including from Java through a proxy (2.5, 5.3). The members of section 4 reuse `collection
modified during iteration` and `collection is borrowed`; event handlers raise what their bodies raise.

## 12. Sandbox

**Allowlist** (`docs/design/05-04-compiler-runtime-allowlist.md`), each member with the section that needs it:

- types `FunctionValue`, `FunctionSlot`, `JavaAdapter`, `EventRegistry`, `EventSubscriber`, `Subscription`;
- `FunctionSlot.newValue()`, `FunctionValue.target()`, `.intCapture(I)`, `.floatCapture(I)`, `.referenceCapture(I)`,
  `.initInt(II)`, `.initFloat(IF)`, `.initReference(ILObject;)` (2.1, F4); generated code never touches the capture
  arrays, so `ArrayProvenance` is unchanged;
- `PinStack.pushScoped(FunctionSlot)` (F11), whose entries the existing `unwindTo` pops;
- the `FunctionValue` overloads of the retain, release and protect members and of `BorrowChecks` (3);
- `MethodHandle.invokeExact`, already listed for M6, now admitted only with a descriptor whose first parameter is
  `FunctionValue`, the one way generated code obtains a method handle (`FunctionValue.target()`);
- `ColumnStorage.markForRemoval(IZ)` (the index and whether it is removed: pass 1 writes every index's mark, set or
  cleared, 4.2), `.removeMarked()`, `.setIntKey(II)`, `.setFloatKey(IF)`, `.setReferenceKey(ILObject;)`,
  `.sortByKeys(Z)`, `.sortElements(Z)` (4.2), and `.checkUnpinned()` (4.2 step 2: the check of a resolved list before
  pass 1);
- `JavaAdapter.toJava(FunctionValue)` (5.2); the `checkcast` to the interface names a declared class;
- `EventSubscriber.subscribe(FunctionValue)`, on the installation's subscriber of the event (plan amendment 100), and
  `Subscription.cancel()` (9.3), and for the event bridge unit only, the dispatcher's runtime methods (9.5);
- the `Object.<init>` row for adapter classes stays unused (adapter units hold static methods only, 5.2) and is
  removed.

**Audit** (`SandboxAudit`): a module's class references no other module's class, and no snippet's (6.7); the engine's
adapter units and event bridge unit are audited like the global bridges, and reference only declared classes, records
and the runtime members above; the event bridge unit's one exception handler catches `ScriptTrap`, beside the rule
that every other handler catches `Exception` (or `StackOverflowError` for the overflow handler); the adversarial
scripts of 13 run under it.

## 13. Testing

**Script tests**, one behaviour per file, in new directories `functions/values`, `functions/lambdas`,
`functions/captures`, `collections/searching`, `collections/removeWhere`, `collections/sorting`, `modules/exports`,
`modules/imports`, `modules/loadOrder`, `globalscope/publishing`, `globalscope/replacement`, `events/handlers`,
`events/subscriptions`, `events/dispatch`, `java/callbacks`, covering every construct and code of sections 1 to 11, the
checked cases of 3.3, 4.3, 6.9 and 9.7, and every row of the tables of 3.2, 4.2 and 9.5.

- **Fixtures.** The test engine declares the events `entityHit(Monster, i32)`, `tick(f32)`, `named(string)` and
  `moved(Position)` (a record), the functional interfaces `IntCheck` (`boolean test(int)`), `Callback` (`void run()`),
  `PositionVisitor` (`void visit(Position)`) and `Producer` (`String get()`), and a class `Callbacks` whose static
  methods call a callback at once and call it once per element of a Java array, and whose instances (a file's
  `// setup: object`) store a callback and call it on request: a static store would be shared by test files that run
  concurrently and keep their VMs alive.
- **Directives.** `// setup: load together` loads the file's `// module:` sections with `loadAll` instead of one by
  one; `// setup: event traps continue` and `// setup: event traps stop` install a listener that returns or rethrows,
  and print each trap it receives; `// setup: permit replacement <path> by <module>`.
- **Existing scripts that change**: `functions/functionUsedAsValue.script` (now a value; becomes a test of 1.4),
  `functions/exportNonFunction.script` (E0108 moves to an exported statement), `modulevariables/exportVar.script`,
  `names/laterNamespace.script` and `names/laterNamespaceAsValue.script` (`events` is supported; `Coroutine` stays),
  `collections/lists/sortIsNotAMember.script` (removed; E0293 tests replace it),
  `collections/lists/removeWhereIsNotAMember.script` (on arrays only), and the E0207 tests whose message gains the hint.
- **Existing Java tests that change**: `HostCallsTest` (a private `Point` and `Outcome`) and `RecordMappingTest` (a
  private `Outcome` and `Local`) export functions over private types, which E0305 rejects; their types become
  exported.

**Java tests:**

- API: `compileAll` ordering and cycles, `loadAll` stopping at a trap, `install` fingerprint checks across VMs,
  `permitReplacement` and its refusals, `definingModule`, `vm.variable` on published variables, `vm.event` and
  `vm.raise` with their refusals, listeners, `vm.function` refusing function types.
- Identity: compiling the same source twice gives the same identities; changing a lambda's body changes only its
  fingerprint; inserting a lambda before another changes the latter's ordinal, and changing whether a lambda is
  inlined, direct or scoped does not; a golden test pins the fingerprint of a fixed source (SHA-256 of the canonical
  text, 1.6).
- Java callbacks: the same named function converted twice gives the same proxy; a capturing one gives a frozen copy
  unaffected by later changes; a capture of the shared lists of 5.2 freezes 41 storages; a proxy of a failed
  installation traps; a proxy called while a script runs is nested; a snippet that passes a published function to Java
  becomes unreachable once the snippet cache evicts it (a `WeakReference` on its loader), while the proxy still works.
- **Allocation** (as M4 and M5): inlined, direct and scoped lambdas (a capturing lambda passed every frame to a helper
  that calls it), named and capture-free values, calls through values, `removeWhere`, `sortBy` and the searches at
  steady capacity, a cross-module call, and a host raise of a 10-handler event allocate nothing; a capturing lambda
  that is stored allocates exactly its value and arrays.
- **Ownership**: the whole suite already runs under `VmInvariants` after each host entry and with `BorrowChecks`
  enabled (M5 13), which M6 extends with the arena's poisoning and popped-state checks (F11 rule 8) and the
  capture-version check (3); the scoped-value cases of 3.3 and table 5 also run with the checker off (real reuse),
  their outputs compared with the checked run; a randomised test builds lambdas capturing nested collections, stores
  them in collections, module variables and subscriptions, calls and cancels them, and checks the invariants and the
  recount after each step.
- **Systematic tables**, required, each generated over every combination, run with `VmInvariants`, `BorrowChecks` and
  class verification, as M5's `AliasWriteCoverageTest` and `CompoundReplacementCoverageTest` are:
  1. function scalars in every holder of 2.4 (locals and hidden locals of each kind, struct and variant fields, pool
     slots, `Option` and `Result` payloads, elements, map values, cells, captures, registry entries) × every
     replacement form of `CompoundReplacementCoverageTest` (a variant without the function, `None`, a call's result,
     `if` and `match` values);
  2. the callee position of F6 × every place kind (`let` and `var` locals, a parameter, a field of `self`, a module
     variable, an imported variable, an element, a map value, an `Option` binding, an alias, a scoped parameter) ×
     every effect that can release or replace it (a later argument, the callee's own body, a nested raise, a callback
     from Java);
  3. capture sources (1.3's list, live-loop variables and pinned paths included) × the changes made after the capture
     × the lambda's form (allocating, direct, scoped, inlined);
  4. the actions of the 4.2 table × receiver forms (a local, a module variable, a path through elements, a field of an
     alias, a lent collection, one pinned by an outer loop) × an inlined or a non-inlined function, for
     `removeWhere`, `sortBy` and each search;
  5. a scoped value × every retain site of F11 rule 6, each checked to produce a heap copy that outlives a reuse of
     the arena object by a different lambda with more captures of each kind, run with the checker on and off and the
     outputs compared (F11 rule 8).
  Table 3 has a row for a scoped lambda capturing a collection on the path of an enclosing `for var`, with a later
  operand writing through the loop's alias: E0289.
- **Initialisation check**: the `make` script of 1.4 is E0239; the same through a named function taken as a value.
- Sandbox: adversarial scripts converting a lambda to `java.util.function.Function` (E0292: `Object` is not declared),
  to an interface of an undeclared class, and using a function value to reach another module's private function
  (only through what that module handed out); the audit of every generated class of the suite.
- `WarmUpCoverageTest`: a first call through a function value of a new shape, a first raise, a first conversion to an
  interface and a first proxy call, each made deep in a recursion.

**Example.** `be.imgn.script.examples.events`: a host whose monsters raise `entityHit` and `entityDied`, a `combat`
module exporting damage rules, `achievements` and `loot` modules importing it, handling the events with declared
handlers and subscriptions, `loot` sorting drops with `sortBy` and removing expired ones with `removeWhere`, and a
host-side timer to which a script passes a callback; a transcript test as for the other examples.

## 14. Plan and cost

Fourteen large steps, each a whole feature from the parser to the emitter with its tests:

1. **Counted objects** (riskiest first): `Counted`, `FunctionValue` and `FunctionSlot` without lambdas yet; R1–R8 and
   the release walk over both kinds; `VmCounts`, `VmInvariants` and `BorrowChecks` extended; unit tests driving them
   from Java.
2. **Function types and named function values**: types, structural equality, calls through values, immortal values,
   slots per installation, pre-linking, E0207's change, function values in every holder of 2.4.
3. **Lambdas**: syntax, inference (E0290, E0291), captures by value (E0216, W0008), allocating creation under F4,
   identities and frame names.
4. **Non-allocating forms and searches**: direct lambdas, scoped values and the arena (F11, with its poisoning),
   inlining into members (its rules, 4.2), the searches `indexWhere`, `find` and `any`, which use it without pinning,
   E0294 in snippets, the allocation tests, table 3 of 13 and the rows of table 5 it can reach (steps 6 and 11 add
   the Java and registry rows).
5. **Members that pin**: `removeWhere` and the sorts, with marks and key scratch (E0293, E0285's verb), their checked
   cases and table 4 of 13.
6. **Java callbacks**: E0292, overload resolution with functions, the engine's adapter units, memoised freezing,
   proxies and their cache, their warm-up, table 5's Java rows.
7. **Exports**: every declaration kind, E0305, E0240's module form, E0108's message, interfaces in the snapshot.
8. **Imports**: syntax and lookup (E0117, E0301–E0303), qualified types, script call sites and imported variables,
   install checks.
9. **Batches**: `compileAll`, `loadAll`, cycles (E0304), publications within a batch (E0310), the `load together`
   directive.
10. **Global publishing**: `export global`, E0306, path values, `permitReplacement` and its retargeting,
    `definingModule`, published variables for the host.
11. **Events**: `declareEvent`, `on` (E0118, E0307, E0308), `subscribe` and `cancel` (E0309), raises, the event bridge
    unit, listeners, `vm.event` and `vm.raise`, table 5's registry rows.
12. **Failed installations and attribution**: retiring slots (`function unavailable`), releasing cells, cancelling
    subscriptions and the entries holding the installation's values, frames and modules of lambdas and handlers.
13. **Sandbox, warm-up and the example**: the allowlist and audit changes, `WarmUpCoverageTest`, the events example, the
    language reference and design chapters (19).
14. **Benchmarks** (15).

Steps 1 to 5 are the function-value half, 7 to 10 the module half and 11 the events: if the milestone must shrink, the
module half's batches (step 9) and replacement (part of step 10) are the parts a host can most easily do without
(loading in order by hand; no replacement), but both are named by the brief and stay in scope. What M6 does not do at
all, and why, is listed in 16 and 17.

**Cuts** (not in M6, by decision): events declared by scripts; `removeWhere` on maps; comparators; host functions,
built-ins, methods and Java methods as values; time per module (M9); negative dependencies (18); unloading, replacing
and reloading modules (M7); specialising callees for lambdas; `sort()` of structs; dotted module names.

## 15. Benchmarks

Recorded in `docs/milestones/06-modules-functions-events/benchmarks.md` under M4's noise rule (M4 15; M5 14), each
against what a game developer would write in plain Java 25, sizes 10,000 unless stated:

- `FunctionValueBenchmark.callMegamorphic`: a loop calling four different function values `fn(i32) -> i32` from a
  `List` in turn, against an `IntUnaryOperator[]` of four lambdas: **≤ 1.5×**, 0 B/op. `callMonomorphic`, one value
  against one Java lambda, which C2 inlines, is reported only.
- `RemoveWhereBenchmark.inlined`: `list.removeWhere(fn(p) => p.hp <= 0)` removing half of 10,000 3-field structs, then
  refilling, against the same compaction over Java columns: **≤ 1.25×**, 0 B/op at steady capacity. `ArrayList.removeIf`
  over records is reported.
- `SortBenchmark.sortBy`: `sortBy(fn(p) => p.distance)` over 10,000 3-field structs, against `ArrayList.sort(
  Comparator.comparingDouble(...))` over records: **≤ 1.5×**, 0 B/op at steady capacity. `SortBenchmark.sortInts`:
  `sort()` of an `Array<i32>`, against `Arrays.sort(int[])`: **≤ 1.10×**, 0 B/op.
- `EventBenchmark.dispatch`: the host raises an event with two `i32` parameters through `vm.event`, handled by ten
  capture-free subscriptions that each add to a module variable, against a Java loop over a `List<IntBinaryOperator>`
  of ten lambdas: **≤ 2.0×**, 0 B/op. The same with ten capturing (mortal) handlers is reported.
- `ModuleBenchmark.crossModuleCall`: a loop calling a small exported function of an imported module, against the same
  function in the calling module: **≤ 1.10×**, 0 B/op.
- `LambdaBenchmark.scoped`: a frame function passing a lambda that captures a local list and an `f32` to a helper that
  calls it on 1,000 elements, against the same helper in Java taking a capturing lambda that escape analysis removes:
  **≤ 1.25×**, 0 B/op.
- `LambdaBenchmark.create`: creating a stored lambda capturing two `i32` per call; B/op reported (one value and one
  `int[]`).
- `JavaCallbackBenchmark.call`: a Java loop calling a script callback through its proxy, against a Java lambda:
  reported only, since each call is a host entry.

**Risks.** A call through a function value is an `invokeExact` of a method handle that is not a constant, which HotSpot
does not inline: against Java's megamorphic interface call, the 1.5× of `callMegamorphic` is at risk, and an inline
cache keyed on the slot (M9's development-build option, or a later milestone's) is the remedy, not part of M6. The
event benchmark adds a host entry, which M5 measured 0.4 to 0.7 ns slower than M4, to ten such calls, so its 2.0× is
at risk too. Milestone 5 missed four of its thresholds; a missed threshold is a finding for the implementation review,
which decides between a fix and a documented exception.

## 16. Alternatives considered

- **Capturing by reference**, as JavaScript does, or only effectively final locals, as Java does. The brief asks for
  capture by value; by reference would make a closure share a frame with its creator, which saving (M7) and value
  semantics cannot express. Java's rule rejects clear code (a loop's accumulator read by a lambda created after it);
  W0008 flags the one surprising case instead.
- **Uncounted function values** (left to the garbage collector). Copy-on-write is sound only if every holder of a
  storage is counted (M5 2.3): a lambda holding a list uncounted would let the list's other holder change it in place,
  and the lambda would see the change, breaking capture by value. Copying captured collections at capture instead costs
  a copy per lambda creation; M6 uses that only where counts cannot follow, at the Java boundary (5.2).
- **One class per lambda** (`LambdaMetafactory`, or generated classes): a hidden class per lambda, a value whose class
  M7 cannot rebind, and old units kept loaded by every value. Slots give one retargetable indirection per function.
- **Specialising callees** so that a lambda passed to a function that only calls it does not allocate (the milestone-0
  draft): compiles a function once per call site, with code-size and compile-time costs. Scoped values (F11) give the
  same result with one compiled callee: the value lives on the arena, and only a callee that keeps it pays a copy.
- **Allocating every lambda passed to a script function**: simplest, but it puts garbage into the commonest per-frame
  helper shape (`forEachInRange(pos, r, fn(e) => ...)`), against the brief's "avoid allocating for function values
  that never leave the scope that created them".
- **Arena entries as roots of the recount**: they hold no counted reference (F11 rule 3), the recount runs with the
  arena empty, and an invariant (rule 8) checks that no root reaches one; counting them would make captures borrowed
  from the caller's locals look like extra holders.
- **Comparators** (`sort(fn(a, b) -> i32)`, M5 7's plan): a comparator runs script code while elements move, can be
  inconsistent (the sort's result is then undefined, or it must detect it and trap), and is called O(n log n) times; a
  key function is called n times, before anything moves, and cannot be inconsistent. Multi-key orders take two stable
  sorts.
- **`removeWhere` compacting as it goes**: the predicate would see a half-compacted list through the module variable,
  which M5 16 rules out. Lending the list without pinning it was rejected too: an unpinned lent storage stored
  elsewhere is shared, not copied, and the later compaction would trap with `collection is borrowed` on a list nobody
  else changes.
- **Cyclic imports** with interfaces compiled first and initialisers run in some order: an initialiser could then
  read a variable of a module whose initialiser has not run, which E0239 can check within a module but not across
  modules installed separately. Acyclic imports keep "installed means initialised".
- **Imports resolving to modules not yet installed** (negative dependencies, design 5.1's plan): a module compiled
  against an absent module would need its import re-resolved at install; restricting imports to installed modules and
  offering `compileAll` for batches gives the same convenience with one rule.
- **Script-declared events**: a module that declares an event becomes a dependency of every handler module, which
  exported functions and lists of function values already express; host-declared events are the brief's case.
- **One payload struct per event** (the milestone-0 draft): costs the host a record per raise, and handlers a field
  read per value; a struct parameter remains possible.
- **A dispatcher built from method-handle combinators** (`countedLoop` and `catchException`): equivalent at run time,
  but hard to read and to debug, and the default trap policy needs a loop-carried first trap; generated bytecode in the
  event bridge unit says the same in a loop the audit checks.
- **Handler traps swallowed by default**, or stopping the dispatch by default: the first hides faults, the second
  breaks the brief's rule; continuing then throwing keeps both.
- **Generated adapter classes** for Java callbacks (the allowlist's `Object.<init>` row): a class per interface per unit
  to audit, against `MethodHandleProxies`, which the JDK already makes efficient and which `vm.function` uses.
- **Adapter methods in the converting unit**: the proxy would keep that unit loaded, and the proxy cache in an
  installation constant would keep it loaded for the life of the exporting installation: a snippet's class could never
  be evicted, and M7 could not unload a module that converted another's function. Engine-owned adapter units pin only
  the engine (5.2).
- **Plain deep copies when freezing**: exponential in shared data (a 40-level doubling list is 2^41 storages);
  identity-memoised freezing is linear (5.2).
- **Values taken through a global path running the module's function**: `spawnWave(3)` and `f(3)` would disagree after
  a replacement; path slots make them agree (1.4).
- **Sharing mortal captures with Java**: Java could then hold the last reference to a storage whose count says it has
  none, or keep counts up forever; freezing makes Java's copies immortal and independent of the VM's counts.
- **Replacing variables and types** in the global scope: other modules' code depends on their layouts and state;
  that is M7's reload, not a permission.
- **Dotted module names** (`ai.patrol`): source names have no hierarchy, and a dotted name would collide with member
  access on imports (`ai.patrol.next` is a module path or a member?).

## 17. Interaction with later milestones

**M7, serialization and hot reload.**

- Function values save as their slot's identity (1.6) and their captures; binding follows design 5.12's rule (exact
  identity, else a unique lambda of the same enclosing function, parameter and capture signature, reported, else an
  error or the host's hook). **Installation constants** (F3: named functions, capture-free lambdas, published paths) are
  saved as their identity alone and recreated with the installation, so references to them stay shared. **Immortal
  run-time values** (F3: lambdas capturing only uncounted scalars, and frozen storages a proxy's body stored into VM
  state) carry data: they are saved like mortal values, their immortal flag included, as M5 16 saves saturated
  storages. Values of path slots bind to the path's current owner. No scoped value is ever reachable from saved state
  (F11 rule 8).
- A `Subscription` handle is saved as a reference to its registry entry, by the event's path and the entry's order
  key; a cancelled entry still referenced by handles is saved as a cancelled marker that all those handles share, so
  `cancel` through any of them stays a no-op after a load.
- Hot reload retargets slots, script call sites and the event bridge's entries; old units become unreachable once no
  value's slot targets them, since values reach code only through slots (2.1), and proxies follow their slot. Reload
  rechecks the interface fingerprints of 6.5 for every module that imports the reloaded one, and gives
  `DefinitionsChangedException`'s rule a reload-time form. Replacing a module whose exports changed incompatibly while
  importers are installed is M7's decision.
- Registries save their subscriptions (owner, order key, value); declared handlers are code, replaced on reload in
  declaration order (`docs/language/12-events.md`). Saving rejects counted objects that reach themselves (3.1).
- Unloading lets `loadAll` become all or nothing.
- Global ownership (7.1) is saved with the modules; host permissions are not: the host grants them again.

**M8, limits and fault handling.** Allocation points: allocating lambdas, the heap copy of a scoped value, the arena's
growth, `subscribe`, `cancel`, freezing for Java (per object copied), growing marks and sort scratch (2.2, 4.2, 5.2,
9.6, F11). The VM's size counts the arena, which keeps its high-water objects and their largest capture arrays for
the VM's life: one deep recursion of scoped calls leaves that many `FunctionValue`s. Call depth counts lambda, handler
and adapter frames. A transactional call
must undo function-value stores (counted references, as collections) and registry changes (an array swap to journal).
Per-module fault hooks hang off the boundaries of 8: the event dispatcher's per-trap method is where handler faults
are counted, and disabling a module skips its registry entries and retargets its script call sites and slots to a
trap, as a failed installation retires them (2.5). A subscription owned by one module with another module's function
(9.3) is attributed by its function's code for faults and by its owner for disabling, which M8 decides.

**M9, tooling.** Time per module hooks into the boundaries of 8. Inspection lists modules, their exports and
publications, each event's handlers with owners, and function values by identity. Snippets in a module's scope extend
6.6's linkage to private names. Change notifications cover publishing, replacement and subscriptions. An inline cache
for calls through function values is a candidate if 15's risk materialises.

**M10, coroutines.** A lambda cannot `wait`; handlers and callbacks can `start` coroutines. A coroutine frame holding
counted locals becomes a third kind of `Counted`, under F-rules of the same shape; storing a function value into a
frame slot is a retain, so a scoped value is copied (F11 rule 6), and a call that can suspend cannot take a scoped
argument, since its arena entry would outlive the suspension: such a lambda allocates. `Coroutine` stays E0237.

## 18. Promises honoured and departures

Promises earlier documents make to M6, and how this design keeps each:

| Promise                                                                   | Made in       | Kept by  |
|---------------------------------------------------------------------------|---------------|----------|
| taking a function as a value counts as calling it for E0239               | language 2    | 1.4      |
| a function value is counted, with holders and the release walk            | M5 16         | F1, F5   |
| `removeWhere` compacts after the predicate has run on every element       | M5 16         | 4.2      |
| dispatch records and unwinds the pin stack's depth per handler            | M5 16         | 9.5      |
| the recount's roots grow                                                  | M5 16         | 3        |
| a module whose initialiser traps releases its cells                       | M5 16         | 2.5      |
| capturing a collection is a store                                         | M5 16         | F4       |
| a lambda body is other code for rule 4                                    | M5 16         | 4.2      |
| function types become element types                                       | M5 16         | 2.4      |
| `FunctionValue`, slots, capture arrays, `invokeExact`                     | design 5.12   | 2.1      |
| no function value refers to a generated class                             | design 5.12   | 2.1      |
| a function value that never escapes is not created or not allocated       | design 5.12   | 2.2, F11 |
| exported variables and types                                              | language 5    | 6.1      |
| module variables published into the global scope                          | language 11.1 | 7.2      |
| handlers by module; added ones run from the next event; removed ones stop | language 12   | 9.5      |

Design 5.12's "passes its captures as extra arguments" and the draft 6.11's "a function that only calls it" are kept
by scoped values, whose captures are operands of the call (F11 rule 3), without compiling a callee per lambda.

Departures from the milestone-0 drafts:

- **Sorting takes key functions**, not comparators (M5 7; 16).
- **No negative dependencies** (design 5.1): imports resolve only to installed modules (16).
- **Module names are single identifiers** (draft 11.3's `module-path`).
- **Events have parameters, not one payload struct, and are named by paths** (`entityHit`, draft 12's `EntityHit`).
- **Time per module** is M9's (8), although the brief lists attribution of time with M6's attribution.

**For the owner, to be flagged in the milestone report:** per-module timing ("how much time each module used") is
delivered in milestone 9, with M9's timing, not in milestone 6; M6 provides the boundaries M9 hooks into (8). This
changes the milestone cut, which is the owner's decision.
- **Built-in and host functions are not values** (E0207 keeps its meaning for them).

## 19. Changes to the language reference and the design

**Language reference:** 02 (modules: imports, batches, failed installations); 04 (function types, `Subscription`);
05 (5.1, 5.3, 5.4, 5.5 exports; 5.8 points to 12); 06 (6.11 lambdas, captures, calls through values, and a performance
note on what allocates, including a callee that stores a scoped parameter several times; 6.3 unchanged);
09 (9.3 the new members, 9.9 trimmed); 10 (a section on functions as Java callbacks); 11 (11.1 publishing and
replacement, 11.3 modules); 12 (events, including a wrapped function of a failed installation that keeps trapping,
2.5); 16 (grammar: function types, lambdas, imports, `export global`, handlers, type
paths).

**Design:** 02 (public API); 04 (function-type scalars); 05-01 (no negative dependencies); 05-02 (linkage kinds,
counted objects, the arena); 05-03 (the engine's adapter units); 05-04 (allowlist); 05-05 (script call sites, calls
through values, pre-linking, proxy warm-up); 05-06 (`function unavailable`, handler traps); 05-08 (interface
fingerprints, ownership of global paths, path values, replacement); 05-12 (slots, scoped values, freezing, dispatch).

**Other:** `docs/DIAGNOSTICS.md` (the E03xx range and the codes of 11), the script suite's `README.md` (directives of
13), the examples' index.
