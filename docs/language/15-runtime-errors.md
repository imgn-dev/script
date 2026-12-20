## 15. Runtime errors *(M0 for division, M1, M2; M3, M4, M5, M6, M7, M8, M9)*

A **trap** ends the current call from the host into the VM; the script cannot catch it. Traps:

| Trap                                    | Cause                                                          | Milestone |
|-----------------------------------------|----------------------------------------------------------------|-----------|
| `integer division by zero`              | `i32` or `i64` `/` or `%` by zero, and `math.mulDiv`, `math.mulDivRound` or `math.mulDivCeil` with a zero divisor (14.3) | M0, after M10 |
| `index out of bounds`                   | `substring` outside the string (M1); an array or list index outside `0..length`, `insert` outside `0..=length`, `removeAt` or `swapRemove` outside `0..length` (M5, 9.3) | M1, M5    |
| `java exception`                        | an exception thrown by a host function (M2; a `HostFunctionException` gives the trap its own message, below), or by a Java method or constructor and not mapped to a result (M3, 10.7), or by the canonical constructor or an accessor of a record that crosses to or from Java (M4, 10.9); an exception other than a trap thrown by the host's event trap listener during a raise from a script (M6, 12.5) | M2, M3, M4, M6 |
| `java returned null`                    | `null` returned by a host function for a `string` (M2), a Java class (M3) or a record (M4), or by a Java method, or read from a Java field, under a type declared non-null (M3, 10.6); a `null` record, or a `null` component of a record declared non-null, at any depth, read from Java (M4, 10.9), or in a record the host gives a global variable of a struct type (M4, 11.1) | M2, M3, M4 |
| `invalid argument`                      | a function of `random` called outside its domain (M2, 14.5); `Array.filled` or `List.filled` with a negative length (M5, 9.2); a coroutine waiting for its own handle (M10, 13.4); `math.pow` on an `i64` with a negative exponent (14.3) | M2, M5, M10, after M10 |
| `conversion out of range`               | `i32.toShort`, `i32.toByte` or `i32.toChar` of a value that does not fit (10.5); `i32(x)` of an `i64` outside the range of `i32`, and `i64(x)` of an `f32` that is NaN, infinite or outside the range of `i64` (6.8) | M3, after M10 |
| `key not found`                         | `map[key]` read, or updated with `op=` or through a field, for an absent key (9.3) | M5 |
| `collection modified during iteration`  | a change of the length of a collection a `for var` loop pins, or its replacement (9.6), or of a collection `removeWhere` or `sortBy` is calling its function for (M6, 9.3) | M5, M6 |
| `collection is borrowed`                | a change to a lent collection, or a `for var` loop over it (9.6) | M5 |
| `function unavailable`                  | a call of a function value of a module whose installation failed, from a script or from Java (M6, section 2); *(M7)* of a value the host's migration made unavailable, or loaded unavailable from a save; through a value Java holds, a host handle or a published path whose function a reload removed or changed (6.11, 10.11, 11.3) | M6, M7 |
| `collection too large`                  | a collection beyond the maximum length, `2147483639`, or a map beyond 2^29 entries (M5, 9.8); *(M8)* in a metered engine, a collection beyond the longest its VM's limits allow, the message giving the limit (`collection too large (limit 1000 elements)`, below) | M5, M8 |
| `execution budget exceeded`             | the call from the host took more steps than the execution budget of its VM (M8, below); the message gives the limit (`execution budget exceeded (limit 5000 steps)`) | M8        |
| `call depth exceeded`                   | in a metered engine, nesting deeper than the call depth of its VM, in units of 128 bytes of stack, the message giving the limit (`call depth exceeded (limit 4096 units)`, M8, below), *(M5)* including the equality or text form of data nested that deep; without metering, a call that overflowed the thread's stack | M1, M5, M8 |
| `vm size exceeded`                      | a change that would take the live data of the VM past its maximum size (M8, below); the message gives the limit (`vm size exceeded (limit 1000 bytes)`) | M8        |
| `allocation budget exceeded`            | the call from the host allocated more bytes than the allocation budget of its VM (M8, below); the message gives the limit (`allocation budget exceeded (limit 100000 bytes)`) | M8 |
| `string too large`                      | in a metered engine, a string longer than the longest its VM's limits allow, before it is built (M8, below); the message gives the limit (`string too large (limit 1000 units)`) | M8 |
| `module disabled`                       | a call of a function, method or operator of a module the host disabled (`vm.disableModule`, M8, below), from the host, another module, a snippet, a function value or a Java callback, or a `start` of one of its coroutine functions (M10, 13.5); it names the disabled module | M8 |
| `too many subscriptions`               | in a metered engine, a `subscribe` by a module that owns as many active subscriptions as its VM's `maxSubscriptions` allows (12.3); the message gives the limit (`too many subscriptions (limit 65536)`) | M8 |
| `too many coroutines`                  | in a metered engine, a `start` by a module that started as many live coroutines as its VM's `maxCoroutines` allows, whatever module declares the coroutine function (13.2); the message gives the limit (`too many coroutines (limit 65536)`) | M10 |
| `integer overflow`                      | an `i32` or `i64` `+`, `-`, `*`, unary `-` or `/`, or its compound assignment, whose exact result does not fit in its type (6.2), `math.abs(i32.min)` and `math.abs(i64.min)`, and an `i64` `math.pow` or `math.mulDiv` family result that does not fit (14.3); the wrapping forms of `math` never raise it | after M10 |

The host receives a trap as one exception type carrying the trap kind, a script stack trace (module, function,
position), the module at fault (that of the innermost script frame), and the Java cause if any. A frame's position is
a source location, as a diagnostic's: line, column and offsets of the expression its code was running. The innermost
frame's is the expression that trapped: the operator of `/`, `%` or an overflowing `+`, the indexing `list[i]`, the
call of a host function or a Java method; an outer frame's is the call the next frame runs; code no such expression
holds, such as the charge of a metered loop at its head, has the position of its statement. A trap raised by a host
function or a Java call (`java exception`, `java returned null`) has as its innermost frame the script call, and as
its cause the exception, if any, whatever the exception's own stack trace. When a host function or a Java method calls
back into the VM and that nested call traps, the trap passes through the Java code unchanged, unless that code
catches it, and ends the script call that called it too.

The message of a `java exception` trap names the exception, its class and its message (`java exception:
java.lang.IllegalStateException: no such monster`). A host function reports a problem of the script itself, such as a
name no monster has, by throwing a `HostFunctionException`: the trap's message is then the exception's message alone,
as it is for an exception of a type the host names for that (`Engine.Builder.plainTrapMessages`), from a host function
or a Java method alike, unless that message is empty; and it renders as a diagnostic at the script's line, followed by the script stack trace, innermost frame first:

```text
monsters/skeleton.script:12:12: no monster named 'skeletn'
    at summon (monsters/skeleton.script:12:12)
    at <module initialiser> (monsters/skeleton.script:20:9)
```

The trap's kind is `java exception` either way. The host may also take any trap as a diagnostic of the script, under
a code of its own, at the innermost frame's position and with its source line, in the source that position lies in:
an imported module's, when the fault lies in a function of it, which the trap's module at fault tells apart from the
module being loaded. A trap made from a stack overflow (`call depth exceeded`, below) knows its frames' lines but not
the bytecode they stand at: each frame's position is then the call on its line, or the calls of the line from the
first to the last when it has several, and a snippet's frame keeps its line alone, with no diagnostic.

Each frame names its module and its source in full: a frame of the module `monsters.skeleton`, loaded from
`monsters/skeleton.script`, reads `hit (monsters/skeleton.script:4:9)`, as a diagnostic gives the source
(`monsters/skeleton.script:4:9`), and the module at fault is `monsters.skeleton`, the name the host uses to disable it
or read its faults. Two scripts of the same file name in different folders never share a frame's name.

*(M6)* The module at fault follows the code, wherever a value travelled: a lambda's frame belongs to the module whose
source contains it, a handler's frame (`on entityHit`) to its module, and a trap in another module's function names that
module, as for a direct call. `function unavailable` is the exception: its innermost frame is the caller's line, but it
names the module of the function that is not available (the module whose installation failed, or the module of the
function a migration or a reload made unavailable). A handler trap reaches the host through the event trap listener, or
through the raise (12.5). Which module a trap came from is reported; *(M9)* how much time each module used is measured
by an engine built with timing (design 5.18.3), a trapping call included.

*(after M10)* A trap also names two script functions, each a kind, a module and a name as a frame gives it
(`trap.function()` and `trap.entryPoint()`, design 5.6). The **function at fault** is the innermost frame's: the
function, method, operator, lambda (`update.<lambda>`), handler (`on entityHit`), coroutine function, module
initialiser or snippet whose code trapped. The **entry point** is the definition the VM ran for the host when the trap
ended it: the exported function the host called or took as a Java interface, the handler or the subscribed function an
event dispatch ran, whether the host or a script raised the event, the coroutine a tick resumed, the initialiser of a
module being installed, the snippet or console line, or the function value Java called back. Where dispatches nest, the
innermost names it: a handler that traps in a raise from inside an exported function is the entry point, not that
function. Every trap of one definition has an equal entry point, so a host counts faults per entry point in a map
rather than per module. The two are the same for a trap in the entry point's own code; neither is known for a trap with
no script frame, nor after the trap went through Java serialization.

The kinds of traps in the table above are a stable list (`TrapKind`): a kind keeps its name and meaning in later
versions, and versions add kinds, so a host that switches on the kind keeps a default branch. The messages may be
reworded.

*(M2, M3)* JVM errors (`Error`) thrown by Java code are not traps: an `AssertionError` or an `OutOfMemoryError` from a
host function or a Java method, or an `ExceptionInInitializerError` from a class's static initialiser, reaches the
host as it is, without a script stack trace or a module at fault. The one exception is a stack overflow, the
`call depth exceeded` trap below.

**State after a trap.** Apart from the all-or-nothing installation of a module (section 2), a trap undoes nothing: what
the script wrote to its variables and to Java objects before the trap stays, and what a host function or a Java method
did before it threw is the host's. *(M5)* The changes made to collections stay too, those made through aliases and in
partial loops included, and no collection stays pinned or lent after a trap: the next call may change any of them.
*(M8)* Unless the host made the call inside a **transaction** (`vm.transaction`): a trap that leaves the transaction
undoes everything the calls inside it wrote to the VM's state, its module, global and host variables and what they
hold, its subscriptions, *(M10)* its coroutines and their clock (13.5), its random generator if its engine has one
(14.5), and the host arrays the host saves with it. What is not the VM's state stays as it is: Java objects, host
arrays the host does not save, what host functions did, and what was printed.

*(M5)* **Collections too large for the heap.** Without a cap on collection lengths (*(M8)* in an engine without
metering, or under a cap larger than the heap holds), a collection so large that the JVM cannot allocate it (`List.filled(2000000000, "x")` on a small heap) reaches the host as an `OutOfMemoryError`, not a trap.
The VM stays usable: its collections are consistent, and the next call puts its bookkeeping right first.

*(M8)* **Limits.** Whether scripts run under limits is the host's engine setting, not the script's: an engine built
with metering compiles every module and snippet with the checks limits need, and each of its VMs has limits per call
from the host, which an engine without metering cannot set. The **execution budget** counts **steps**: a step is about
256 bytes of straight-line compiled code, or one iteration of a small loop body. A function is charged its whole
weight when it is called, a heavy `if` or `match` arm when it runs, a `for` loop over a range or a collection that no
`break` or `return` can leave all its iterations as it starts (its bounds and its collection are fixed, 7 and 9), and
any other loop its iterations in chunks of 1, 2, 4 and so on up to 4,096, so an endless `while` loop traps within
4,096 iterations of running out, a `for` loop over too long a range traps before its first iteration, and a loop left
early is charged at most twice the iterations it ran. Work the runtime does in proportion to data is charged before it
starts, one step per 16 elements or UTF-16 units: creating a collection with a length, a copy, the elements `insert`
and the removals shift, a sort (its `n × ceil(log2 n)` comparisons and the reordering), the last pass of `removeWhere`,
string concatenation, interpolation, `substring`, `trim`, text forms, string comparisons, `startsWith`, `endsWith` and
parsing, the worst case of `contains` and `indexOf` on strings, the slots a map lookup probes and the string keys it
compares, and the copy of an event's handlers that `subscribe` and `cancel` make: so `text = text + text` in a loop
traps long before the string fills the memory, and no single call does unbounded work for free (9.8). The charges are
functions of the source and of the values the script computes, so the same call traps at the same place on every
machine. A trap raised as a function is entered, budget or depth, is
reported at the line of the call, as a stack overflow is; when the host itself called the function, at the line of its
first statement. **Call depth**, in a metered engine, counts the stack that script calls take, in units of 128 bytes:
each call adds the units of its frame and of the path it takes (through a function value, another module, Java or an
event dispatch), so a runaway recursion traps at the same depth on every machine (4,096 units by default, 1,365 levels
of a small function called directly), before the thread's stack ends, and the trap is an ordinary one: every cleanup
runs and the counts stay exact. The equality and text form of deeply nested data count their recursion the same way.
The default keeps a thread stack of 1 MB safe; a host whose threads have smaller stacks lowers it (the rule is in
`ResourceLimits`).

**VM size**, in a metered engine, bounds the live data of the VM: a change that would take it past the maximum the host
set traps before it is made, so the data never exceeds the maximum, not even within a call. The size is a model of
what the data takes, the same on every machine: each collection 64 bytes, 24 per column of its elements and a row per
element (1 byte per `bool` or tag, 4 per `i32` or `f32`, 8 per `i64` or reference, 21 more per map entry); each string
48 bytes and 2 per UTF-16 unit, once per variable, element or capture that holds it; each function value with captures
96 bytes and 8 per capture; *(M10)* each live coroutine 96 bytes and 4 or 8 per frame variable and result value (13.5);
each variable its width. A collection or a function value counts once however many places hold it, from its creation
until nothing holds it, so a call's temporaries count too while they live. Between calls the size depends on the state
alone; the host reads it with `vm.size()`. It is not the length of a save, and bounds none: a save writes the data
more compactly (each string once, Latin-1 text one byte a unit, references as small indices), but adds the names its
schema needs (modules, variables, types, functions) and the bytes the host's codecs write for Java objects, each of
which the size counts as a reference; only saving gives a save's length.

**Allocation budget**, in a metered engine, bounds the bytes a call from the host allocates, whether its data lives
on or not: each allocation is charged before it is made, by a model the same on every machine (a string 48 bytes and 2
per UTF-16 unit; a string built from parts, an interpolation or a text form, 128 and 6 per unit; a collection created
or copied its header, 128 bytes for its objects and three times the row of each element it may hold; four rows per element added, two per element
removed, eight per `clear`; a function value 96 bytes and 8 per capture; a sort, `sortBy` or `removeWhere` 240 and 48
per element for its scratch), so `text = text + text` or a list copied in a loop traps long before the memory fills.
The model prepays a collection's growth, so what a call allocates stays within what it was charged (9.8). A budget
of 0 lets a call charge nothing: each call from the host, and each module whose handlers or coroutines a raise or a
tick from the host runs, has the whole budget, so a frame held to 0 traps at its first string, collection growth or
stored lambda. The host reads what its VM was charged with `vm.allocatedBytes()`, a count that only grows and is the
same on every machine ([design 5.20](../design/05-20-allocation-and-preparation.md) lists what each construct
allocates on the JVM's heap). The
**longest collection** and the **longest string** cap lengths: a change that would make a collection longer, or a
string operation whose result would be longer, traps with `collection too large` or `string too large` before it builds
anything. Every limit's trap gives the limit in its message, in steps, bytes, elements or units, or as a
count for `too many subscriptions` and `too many coroutines`.

*(M8)* **Fault isolation.** The VM counts, for each installed module, the traps that name it: `vm.faultCount(module)`
returns how many left a call from the host (a callback's trap that Java code then caught included) or a handler of an
event, each trap counted once, however many nested calls it went through; a handler's `function unavailable` counts
against the module that subscribed the handler, whose code it ran instead. A budget trap (execution, allocation or VM
size) counts against the budget's owner, `trap.budgetOwner()`, when it ran out in another module's code, so a caller
that loops into a library is blamed, not the library; when it ran out, or the VM filled, in a handler, the handler's
module is blamed, which also covers a handler of an event raised from script code, whose raiser's budget it spends.
A data fault that a bad argument provokes inside a shared library
still counts against the library, whose code faulted, so a host should read the trap's script stack, where the
caller's frame is, before it disables a library. `module disabled`, a JVM error and a trap that names no installed
module are not counted. A reload keeps the counts of the modules it keeps; counts are not
saved. The host may **disable** a module, between calls or during one (from a host function or the event trap
listener): every call of its functions, methods and operators then traps with `module disabled` at the call, frames of
the module already running finish, and the dispatch of every event skips its handlers and the handlers of other
modules whose function is the module's (12.5). Its variables stay readable and writable, as data; snippets still run,
only their calls of its functions trap. `vm.enableModule` restores every way in; both are idempotent. A disabled
module cannot be reloaded until it is enabled, a save keeps its state without the flag, and a transaction's rollback
leaves modules disabled or enabled as they are.
A handler's trap is counted once as a fault, as above, costs its dispatch one of its module's 8 reported traps per
dispatch in every engine, and 8,192 steps and 2,048 bytes in a metered one (12.5); a module that spends its share of a host raise is counted once and skipped for the
rest of the raise.
*(M10)* A coroutine's trap in a tick is handled as a handler's (13.5): counted once as a fault of the module whose
code trapped, it costs the tick one of the reported traps of the coroutine's **starting** module, the module whose
code ran `start`, and the tick resumes none of that module's other coroutines after its eighth. In a metered engine,
the coroutines a module started spend its share of the tick, as handlers spend a share of a host raise: a module that
spends it is counted once and skipped for the rest of the tick.

**Call depth without metering.** In an engine without metering, and in a metered one whose thread stack is smaller
than its call depth assumes, `call depth exceeded` is raised when script code overflows the JVM's thread stack, so runaway recursion still reaches the host as a trap. The depth at which it
happens depends on the thread's stack size and on whether the JVM interpreted or compiled the frames, so it is not
the same on every machine; scripts that stay within the stack behave identically everywhere. The overflow can also
strike inside host code a script calls (the print sink, a host function, a Java method), leaving that code's state
half-updated. If it strikes in the static initialiser of a host class that Java code uses for the first time, the
JVM marks that class unusable for the rest of the process; the engine initialises the declared classes when it is
built for that reason, but the classes they use in turn cannot all be found. The trap's script stack trace comes
from the JVM's, which keeps at most 1024 frames by default, so the outermost frames of a deep recursion may be missing.
