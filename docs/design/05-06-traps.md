### 5.6 Traps *(M0 minimal, M1, M2, M3, M4, M5, M6, M8, M9, M10)*

A trap is a `ScriptTrap` (a `RuntimeException`) with a `TrapKind`, a message, the module at fault, a script stack trace
and an optional Java cause. Generated code raises traps through the runtime support library, whose helpers throw them.
The script stack trace is computed from the Java stack by keeping the frames whose class loader name marks a unit
loader (5.3) and mapping them to module, function and line through the `SourceFile` and `LineNumberTable` attributes,
and to a position (below); a
snippet's frames name `<snippet>` as module and function, and a module's `$initialize` and `$init$` methods `<module
initialiser>`. *(M4)* A type's method `T$m` shows as `T.m`, an operator definition `T$operator$multiply$k` as
`T.operator *`, and a host bridge `f$host` as `f`, left out when the frame it called is `f` itself (5.16). *(M6)* A
lambda's method (`update$lambda$2`) shows as its enclosing function followed by `.<lambda>` (`update.<lambda>`, `<module
initialiser>.<lambda>`, `on entityHit.<lambda>`), and a declared handler's (`on$entityHit$1`) as `on entityHit`; both
belong to the module whose source contains them, wherever the value travelled. The frames of the engine's adapter and
event bridge units are not script frames (5.3). Integer division and remainder compile to calls of small runtime helpers
(`IntegerArithmetic.divide(int, int)`) that test for zero and overflow and trap before dividing; the JIT inlines them,
the trap is precise, and the JVM's own `ArithmeticException` never reaches a script. The `i32` `+`, `-`, `*` and unary
`-` call `IntegerArithmetic.add` and the others, which use the JDK's exact arithmetic (`Math.addExact`), a JIT
intrinsic that costs an overflow check on the common path, and turn its `ArithmeticException` into `integer overflow`;
the emitter marks the operator's line before the call, so the trap names it. `Strings.substring` checks its bounds the same way and
traps with `index out of bounds` (M1), and `DeterministicRandom` its arguments, trapping with `invalid argument` (M2).

**Host entries (M2).** Every way the host enters script code goes through one **host entry** wrapper (`HostEntry.wrap`):
a module initialiser, a typed entry point (`Vm.function`), a boxed call (`Vm.call`), a snippet handle and `Vm.evaluate`;
*(M6)* a call of a script function through a Java callback, made by the VM's converter of the interface around the
adapter unit's method, and a host raise of an event (`Vm.event`, `Vm.raise`).
It is built from `MethodHandles` combinators (`catchException`), so no Java code catches the error it handles, and it is
where per-call bookkeeping is reset: the pin stack (M5, below), and M8's budgets. A `ScriptTrap` passes through it
unchanged. A host function that calls back into the VM makes a nested entry; nested entries share nothing in M2. *(M4)*
Whatever throwable leaves a host entry, the entry first clears the reference registers of its VM
(`ReturnRegisters.clearReferences()`), since a stack overflow can strike between a function's register writes and its
caller's reads (4.1); after any trap, no host object is reachable through the registers.

**Call depth (M1, M8).** A metered engine counts call depth (5.7): a recursion traps `call depth exceeded` at a
function's entry before the stack runs out, an ordinary trap whose cleanup runs and whose counts stay exact. In an
unmetered engine, and in a metered one whose thread stack is smaller than its limit assumes, the **fallback** remains:
a `StackOverflowError` raised by script code is caught by the host entry, after the stack has unwound, and becomes a `call depth exceeded` trap (`CallDepth.trap`) whose
cause is the error. The trap copies its cause's Java stack trace, so its script stack trace is the overflow's; the JVM
keeps at most 1024 frames of it by default, so the outermost frames of a deep recursion may be missing. The fallback
has two weaknesses that the counted limit removes: the depth at which recursion traps depends on the thread's stack
size and on whether frames are interpreted or compiled, so it differs between machines; and the overflow can strike
inside host code a script calls (the `PrintSink`, a host function), leaving host state half-updated. So a metered
engine's limit is on by default and leaves 128 KB of stack, and a quarter of margin, for host code and the JVM.

**Host functions (M2).** A host function's call site target (5.5) is wrapped by `HostCallAdapter`: a
`java.lang.Exception` it throws becomes a `java exception` trap whose cause is the exception, and a `null` it returns
for a `String`, a declared class (M3) or a record (M4) a `java returned null` trap, raised right after the call, so no
`null` reaches script code. A `ScriptTrap` it throws (a nested entry that trapped) passes through, the same trap, given
the frames of the script code that called the host function if it lacks them (*Resolution*, below). JVM errors are not
caught. These traps are created in the handler, while the script frames that called the host function are still
on the stack, and take **their own** stack trace, so the innermost script frame is the calling line and the module at
fault the caller's. The exception's own stack trace is not used: it can be empty (HotSpot throws preallocated exceptions
without a trace in hot code, `OmitStackTraceInFastThrow`, and exceptions can disable their trace) or belong elsewhere
(an exception created on another thread and rethrown). M3's Java calls produce the same traps (below). Only `call depth
exceeded` takes its cause's trace, because it is created at the host entry after the stack has unwound.

The message of a `java exception` trap names its cause: `java exception: ` followed by the exception's `toString()`, its
class and message, so that a log line of the trap says what failed. A `HostFunctionException`, the host's way to report
a problem of the script (5.19), gives its message alone, and so does an exception of a type the host named with
`Engine.Builder.plainTrapMessages`, or of a subclass of one, unless its message is `null` or blank: a host whose code
must not depend on the library reports with its own exceptions, or the JDK's. The trap's kind is `JAVA_EXCEPTION` in
every case, and its cause the exception. One rule, in `ScriptTrap`, builds every such message: the trap is created
where the exception is caught, while the script frame of the call is the innermost on the stack, and that frame's class
loader, the loader of a unit of one VM, holds the types its engine named; so host functions, Java methods and
constructors, record crossings and event raises follow it alike, whatever entry ran the script (a call, a function
value through `Vm.function`, an event handler, a coroutine's resumption).

**Positions (after M10).** Each script frame has a position, a `SourceLocation` as a diagnostic has: the span of what
its code was running, in its unit's source. For the innermost frame it is the expression that trapped (the operator of
a division, an indexing, the call of a host function or of a Java method), for an outer frame the call the next frame
runs, and for code that no such expression holds (a metered loop's charge at its head) the statement around it.
`ScriptTrap.location()` is the innermost frame's; `render()` writes `source:line:column: message` followed by one line
per script frame, `f (source:line:column)`; and `diagnostic(code)` is the trap as an error under the host's code, with
the trap's message, at that position, and the text of its line, which the trap took from the unit's source, so that a
host never has to find the source a position lies in. The location names that source, and `moduleName()` the module,
which tells a fault inside an imported module apart from the module being installed; the outer frames name the
installing module's call. `diagnostic` is empty for a trap without a script frame (a deserialized trap, or one raised
where no script code runs) and for one whose innermost frame has no known source (below).

*Encoding.* The emitter records each statement and each expression that can trap (a call, checked integer arithmetic
and negation, string concatenation, a conversion, an indexing, a runtime call or a collection helper, a Java field
read, a record crossing, a new storage) in its method's `CharacterRangeTable` attribute, the one `javac -Xjcov`
writes and the JVM ignores: one entry per expression, covering its code, operands included, with the source offsets
of its span as its character positions (not `javac`'s packed lines and columns) and the flags `FLAG_STATEMENT` for a
statement, `FLAG_INVOKE` for a call, 0 for another operation. An operator's span is its token and a Java method call's
starts at the method's name, so a position starts on the line the `LineNumberTable` gives its code. No instruction is
added: the code, its line numbers and the hot paths are unchanged, and a class file grows by 14 bytes per entry (the
suite's unmetered class digests, 6, were rewritten once for it). The table is per method, its count a `u2`; each entry
holds an instruction no other entry of its kind holds, in at most 65,535 bytes of code, so the count fits. A unit's
`ScriptClassLoader` holds its source and its classes (`UnitPositions`), the classes already kept by the compiled
module.

*Resolution.* A trap created where its fault happened, every trap but the stack overflow fallback, takes its script
frames by walking the stack with `StackWalker` rather than from its Java stack trace's elements, which carry no
bytecode index: each frame gives its class, whose loader is the unit's, and its bytecode index. The walk ends at the
first frame of code that is not the VM's: the VM's are the units' frames, those of the runtime support library that
generated code calls (5.4), and those of the trap's creation (`ScriptStacks.isInVm`); the first other frame is the
host's code that called into the VM, or the library's entry into it. So a walk reads the frames of the script code
running and none of the host's, whatever the depth of the host's stack; it reads at most 1024 frames, the JVM's default
depth of a stack trace, so a trap's frames are at most those its Java stack trace shows. Nothing is resolved while the
trap is created: each frame keeps its unit's loader name, its class's and method's names, its line and bytecode index
and its unit's positions, not its class, so a trap pins no unit; the function at fault and its module are read from the
frames when asked, and the positions resolved the first time the trap's stack is read; a method's entries are read from
its class bytes then, once, and kept. A frame's position is the innermost entry that holds its index. Code that does not
trap pays nothing.

*Nested entries.* A walk that ends at the host's code misses the script frames under it when a host function or a Java
method called back into the VM, a nested host entry, and its call trapped. The trap passes back through that call's
handler, `HostCallAdapter.toTrap` or `JavaBoundary.trap`, while the script frames that made the call are on the stack:
there it walks again, from the handler down to the next host code, and appends those frames to its own, if it left a
host entry since its frames were last taken. The handler that abandons a host entry (`HostEntryState.abandonEntry`)
notes that, when the entry's caller is not the VM's code: `StackWalker.getCallerClass()`, which skips the hidden frames
of the entry's method handles, gives it at the cost of a short walk. An entry that script code calls with no Java frame
of its own in between, such as a host function that is another VM's function from `Vm.function`, is not noted, since
the trap's walk passed it. A script's own raise of an event never leaves an entry, its handler's frames being on the
same stack; a whole-stack trace, the fallback's, takes nothing. The frames are then those a walk of the whole stack
would give, in every case the suite covers (`LightTrapsTest`): each part of the stack is walked once. The meter entry
rule (a fault in the meter's entry check of a function is reported at the call, milestone 8 design TR4) applies to the
trap's own walk; the frames a nested entry adds are always those of calls.

*Light traps.* The Java stack trace that `Throwable.fillInStackTrace` records costs about 20 bytes and a little time
per Java frame, the host's frames included, so a deep host stack pays for it on each trap. An engine built with
`Engine.Builder.lightTraps(true)` creates its traps without one (`writableStackTrace` false): `getStackTrace()` is
empty, and every other accessor gives what an ordinary trap gives, the script frames, the positions, the diagnostic and
the rendering coming from the walk. The trap of a stack overflow keeps the overflow's stack trace, its script frames'
source (above). The default keeps the Java stack trace, which `ScriptTrap` documents and a host's logs may rely on.

*Cost on the host's thread.* A call through `Vm.function` that traps, on Java 25 after warm-up, from a host stack 80
and 180 recursive calls deep (141 and 241 Java frames), measured with the thread's allocated bytes
and `System.nanoTime` (`TrapCostTest` asserts the light bounds):

| trap | before | after | after, light traps |
|---|---|---|---|
| integer division by zero | 162 µs, 100 KB / 234 µs, 156 KB | 6.3 µs, 5.4 KB / 8.5 µs, 7.5 KB | 2.1 µs, 2.0 KB / 2.4 µs, 2.0 KB |
| execution budget of 10,000 | 152 µs, 101 KB / 234 µs, 157 KB | 9.6 µs, 5.8 KB / 12.2 µs, 7.8 KB | 6.0 µs, 2.3 KB / 6.4 µs, 2.3 KB |

Each cell is the 80-deep call, then the 180-deep one; the budget's time includes running its 10,000 steps. Before, a
walk read every frame of the stack, the host's included, and made each one's stack trace element, which cost most of the
bytes; the Java stack trace cost the rest. A light trap's bytes are the walk's own (`StackWalker`'s buffers, about a
kilobyte), the frames kept and the trap.

The `call depth exceeded` trap of the fallback is created at the host entry after the stack unwound, from the error's
stack trace elements: the host entry finds a frame's unit through its VM (the module installed or being installed of
the loader's name, `HostEntryState.units()`), and the frame, which has no bytecode index, its position by its line:
the calls among the entries of its method that start on that line, from the first to the last, which is the call for an
outer frame on a line of one call, and `fib(n - 1) + fib(n - 2)` for a line of two; else every entry on the line; else
the line. A walked frame whose index lies in no entry, a function's prologue, is resolved by its line too. The frame of
a unit the VM does not find by name, a snippet's (every snippet's loader has one name) or another VM's, keeps its line
alone, with column 1 and offsets 0, and its trap has no diagnostic.

*Alternative rejected.* Line numbers that index a per-class table of positions would resolve the fallback's frames as
exactly as the others with no `StackWalker`, but a raw Java stack trace would then show indexes for script frames:
`ScriptTrap` promises hosts a Java stack trace whose script frames have source names and lines, the brief asks for
stack traces that point at script lines, and a debugger sets breakpoints and steps by those lines (5.3). A stack trace
element also names no class loader object, so every frame, not only the fallback's, would need a registry from loader
names to tables. The lines stay, and the positions live in the attribute the JVM ignores.

**The function at fault and the entry point (after M10).** A trap names two `ScriptFunction` records, each a kind
(`FUNCTION`, `LAMBDA`, `HANDLER`, `COROUTINE`, `INITIALIZER`, `SNIPPET`), a module and the name a frame gives it.
`function()` is the innermost script frame's, found from the frames when asked: `ScriptStacks` reads the
kind from the method's name (the lambda infix, the initialiser's and the snippet's methods, the `on$` prefix of a
handler, a coroutine's `$$resume`). `entryPoint()` is the definition the VM ran for the host, noted on the trap by the
innermost boundary it leaves, the first note winning: the catch of an event dispatch names the handler's slot's
`FunctionIdentity` (a declared handler, or the function or lambda subscribed), the catch of a tick the coroutine's
resume slot, and the handler that abandons a host entry (`HostEntryState.abandonEntry`) the function its `EntryPoint`
carries: the exported function called, the module initialiser, the snippet or console line. A host raise and a tick
carry none, their dispatch having named the handler or the coroutine, and a callback none: its trap falls back to the
outermost script frame's function, the function value's own. That fallback serves any trap no boundary noted. The notes
cost nothing on the path that does not trap: they are made in catch blocks and in the host entry's exception handler,
and the generated classes are unchanged. Both functions are transient, absent after Java serialization, as the frames
are. A trace the JVM cut at its depth (`MaxJavaStackTraceDepth`, 1024 frames by default) has lost its outer frames, so
its fallback is the outermost frame kept; a host entry, a dispatch or a tick still names the right one.

`TrapKind` is a stable list: a constant keeps its name and meaning, and is never removed while a script can cause it;
later versions add constants. The diagnostic codes are the other stable list (`Diagnostic.codes()`, 3.6).

**Runtime warm-up (M1, M2, M3).** A `StackOverflowError` thrown while the JVM runs a class's static initialiser
marks that class as failed for the rest of the process. A hostile script could recurse to near the end of the
stack and then make the first call that initialises a class (a trap class, or the JDK's float formatting behind
`Float.toString`). So the runtime support classes have no static initialisers (a test reads their class files to
check it), and `RuntimeWarmUp` runs once per process, from the static initialiser of a holder class `WarmUp` that
the first `VmRuntime` triggers, before any script runs: it calls every support method generated code can reach on
every path (each `TextForms.of`, each `Strings` method on Latin-1 and UTF-16 strings, the `String` members of the
allowlist, each `DeterministicMath` function, the trapping paths of the division helpers and `substring`, `print`
through a `VmServices`, and the accessors of each cell class), and creates a trap of each kind, so that every class
behind them, the JDK's included, is initialised and linked; `sin`, `cos` and `tan` also run on a large angle, whose
reduction needs classes of its own. It then compiles a tiny module and installs it through a `VmRuntime` of its own,
as a VM installs any module; the module prints, calls a function, reads and writes a module variable of each type, and
traps, which links what only generated code reaches: the dynamic constants of the VM's services and of the cells (5.2),
whose bootstrap links method handles, the variables' initialiser methods, and script stack traces with frames. Since
M2 the module also reads and writes a global variable, draws from `random` and calls host functions (one that throws,
one that returns `null`, one redefined while the module runs); the warm-up then calls an exported function through a
typed entry point and a boxed call, and calls a snippet handle of each result shape and evaluates a snippet of each,
before and after redefinitions invalidate the snippets' switch point, so that both relink paths run. What the warm-up
cannot cover is done at the host's depth: a host function of a new call shape is pre-linked when it is defined (5.5),
and a snippet's class is initialised when it is installed, not at a handle's first call. What remains is documented on
`Vm` as the host's choice: compiling deep in a recursion (loading a module, evaluating a text no cache holds, a handle
relinking after a definition it used was retired), and making a handle (`vm.function`, `vm.event`, `vm.snippet`), which
prepares it (5.20.4); `Vm.prepare()` relinks stale snippet handles at the host's depth.
`RuntimeWarmUpTest` checks that every support method of the allowlist is called; `WarmUpCoverageTest` logs class
initialisation in a child JVM and checks that, after the warm-up, calling every support method with extreme arguments
(NaN, infinities, subnormals, huge angles, empty and UTF-16 strings, out-of-range indexes) and running an installed
module that prints, calls functions, traps and overflows the stack initialises no class; nor does running, deep in
a recursion, global variables, host functions of the warm-up's shapes and of new ones (VM and engine level, normal
and trapping), host functions that call back into the module and call snippet handles of each result shape across an
invalidation, and evaluations. A test in an interpreted-only child JVM finds the edge of the stack with calls that
skip the helpers, then calls a script function that traps and calls every helper (with a module variable and a host
function) from just above the edge downward, one depth at a time, so that the first call to reach the helpers runs them
at the edge; it then checks that the VM and a new VM still run every helper and trap normally.

*(M3)* Declared classes are initialised when the engine is built (5.15), on the host's thread. The warm-up's runtime
comes from a VM of an internal engine that declares `WarmUpTarget` and its nested exception `Refusal`, a small
class of the runtime support package (declared through the internal `declareRuntimeSupportClass`, which skips the
export check for that package only; the public `declareClass` rejects it), with mappings of a `string` error and of a
declared error. A module of Java calls constructs it, calls its instance and static methods, reads its
`static final` field, takes an `Ok` and an `Err` of each kind of mapping, and uses a `ReferenceCell` variable; its
exported functions, called with boxed calls, trap through an unmapped exception, an exception a mapped call does not
match, and a `null` result. The support methods of M3 run on every path (each `JavaConversions` method in and out of
range, `checkReturned`, `trap` with a trap and an exception, `messageOf` with and without a message, `matches`). The
module writes no field, since main code has no public non-final field (1.2); field instructions call no support code,
and `WarmUpCoverageTest` shows that construction, method calls, instance and static field reads, writes and compound
assignments, `if let` over a nullable `ReferenceCell` variable, each conversion form, both kinds of mapping and the
trapping paths (an unmapped exception, a `null` result, a conversion out of range, an exception a mapping does not
match), first run deep in a recursion, initialise no class. The Java module takes the first `newVm` of a process from
about 113 ms to 135 ms, and saves about 5 ms on the host's first module with Java calls (milestone 3 plan, amendment
59).

*(M4)* The warm-up's modules add what data types reach: a compound-returning function and method using every
kind of register, an operator definition, `match`es over a sum type (`tableswitch`), `i32` literals (`lookupswitch`)
and ranges, more than two `string` literals (the hash switch), `f32` literals (the identity rule and NaN), Java type
patterns and enum constants, a mapped call materialised as a `Result` on both paths, each `VectorMath` method on both
branches and `slerp` on its paths, `i32.parse` and `f32.parse` on every path of their grammars and `indexOf` on both
string coders, a struct module variable, and record crossings in both directions (a Java method, a nullable result as
an `Option`, a Java field, VM-level host functions taking and returning a record) through a small record `Spot` nested
in `WarmUpTarget`, which the internal `declareRuntimeSupportStruct` declares as a struct. The warm-up then calls an
exported function through its bridge with `vm.function` and `vm.call`, a snippet handle returning a record, and the
host-side `get` and `set` of a struct global whose field and whole value its module also writes, so that the two
fixed-shape proxies of struct globals are linked (5.16). Each of these paths is marked by a comment `// warm-up:
<path>` in the warm-up's module texts or beside the host's call, and again in `WarmUpCoverageTest`'s probe, which runs
it deep in a recursion; the test fails if a listed path lacks its marker in either. The warm-up declares the nullness
of `WarmUpTarget`'s members by declaration options rather than JSpecify annotations, since a host may run the library
without JSpecify, which it requires statically only; `WarmUpCoverageTest` also runs the warm-up in a child JVM on the
build's classes alone, without JSpecify.
*(M5)* **Collections.** The traps of collection code ([language 15](../language/15-runtime-errors.md)) are raised inside
runtime methods called from the script line of the operation, so the script stack trace shows that line, as for
`substring`'s: `index out of bounds` (`checkIndex`, `checkInsertIndex`), `key not found` (`checkFound`), `collection
modified during iteration` (a length change or a replacement of a pinned storage), `collection is borrowed` (a change of
a lent storage, or a `for var` over one), `collection too large` (a length above `Integer.MAX_VALUE - 8`, a map above
2^29 entries; *(M8)* in a metered engine, also above `maxCollectionLength`), `invalid argument` (`filled` with a negative length), and `call depth
exceeded` for equality and text forms of data nested deeper than the stack, whose helpers recurse (3.5). Every runtime
method checks before it changes anything, so a trap leaves every storage consistent.

Counts stay exact through a trap in two parts. Each method with counted locals has a **cleanup handler** (3.5) that
releases them and rethrows, so a trap releases every counted reference of the frames it ends. Pins, loans and
protections are the **host entry**'s: each host entry records the pin stack's depth on entry (a `foldArguments` step
reading `PinStack.depth()`) and, in the handler that already clears the reference registers when a throwable leaves,
unwinds the stack to that depth, so that a trap in a nested entry (a host function calling back into the VM from inside
a loop, catching the trap) undoes only its own entries and the outer loop goes on pinned. When the throwable is not a
`ScriptTrap`, or is the `call depth exceeded` trap made from a `StackOverflowError`, frames ended without their
cleanup, so the entry also marks the VM's counts **dirty**; the outermost host entry, when the counts are dirty,
recounts them (4.3) before it runs anything. Knowing the outermost entry costs a nesting depth that every entry
increments and decrements in a `tryFinally` cleanup, the only cost on the normal path, where balanced loops and
operations leave the stack's depth as they found it. Module initialisers, snippets, exported-function call sites and
bridges all go through a host entry, so every way into script code is covered.

The warm-up's modules add a list, an array and a map of `i32`, of `string`, of a struct with a `bool`, a sum type and a
nested collection, and keyed by a struct; every member on each; a `for var`, a live inner loop and a snapshot loop
over each, a protected argument, a loan, a detach, a store of a pinned storage, the release of nested data, and the
text form and `==` of each; a host array bound, iterated, written, copied, and refused rebinding under a pin and under
a loan; a trap inside a `for var` loop, so that the cleanup handler and the host entry's unwinding run; and a recount,
reached through the host function `warm.overflow`, which throws a `StackOverflowError`. It also installs a module of
256 linkage constants, so that the JDK customises the bootstrap handle of `Linkage.entry`, which it does after 127
invocations, during the warm-up rather than at a later unit's first constant (`resolveLinkageConstants`). The map and
host-array paths of `ClassInitialisationProbe` run in functions of their own, since the probe's `deep` function would
otherwise be too large to compile (E0209).

*(M6)* The warm-up's engine declares the JDK's `Runnable` and `IntUnaryOperator`, which scripts pass functions to
`WarmUpTarget` as, and the events `warm.hit` and `warm.spotted`; its modules add: function values held, passed, called
and released, lambdas of every allocation form (direct, scoped, inlined into `removeWhere`, `sortBy` and the searches,
and allocating), and a scoped lambda, a lambda and a `removeWhere` predicate that trap, so that the cleanup handlers and
the arena's unwinding run; a function passed to Java and called back, kept by the host past a failed installation, then
called and trapping with `function unavailable`; two modules compiled as a batch, the importer listed first, one calling
the other's functions through script call sites and through a function value, reading its variables and a method of its
type, publishing a function and replacing a host function with the host's permission; declared handlers of both events,
raised from a script, through an interface and boxed, the second and third handlers of `warm.hit` trapping so that the
dispatch takes its trap path twice, and a subscription cancelled during the dispatch that skips it; and each member of
the event bridge, called directly on a registry.


**Java boundary (M3).** Each call of a Java method or constructor is covered by its own exception-table entry emitted in
the generated code, catching `java.lang.Exception` (3.5); the catch is never written in Java (1.3). The handler of an
unmapped call is `JavaBoundary.trap(Exception)`, which returns the exception itself when it is a `ScriptTrap` (a nested
entry that trapped passes through, given the frames of the script code that made the call, *Nested entries* above) and
otherwise a new `java exception` trap whose cause is the exception,
which the handler throws. The trap is created in the handler, inside the script method, while the script frames are on
the stack, so its script stack trace is taken there, like a host function's (above), and its innermost frame is the line
of the call. The handler of a mapped call first asks the member's `ExceptionMapping` (a linkage constant, 5.2) whether
the exception is mapped, `matches` testing `isInstance` against the mapped classes, which may be undeclared, so
generated code never names them; a mapped exception becomes the `Err` of the call's `Result` (3.5), any other goes to
the same trapping sequence. `ExceptionMapping` holds the classes in an array, so `matches` uses no iterator class. A
trap type can never be mapped: `mapException` rejects `ScriptTrap` and its supertypes (`RuntimeException`, `Exception`),
so `matches` is false for a trap and it passes through. A value returned from Java, or read from a Java field, under a
non-null declaration is checked right after the instruction by `JavaBoundary.checkReturned`, so a `null` never travels
into script code. Field instructions have no handler: they cannot throw an `Exception`.

*(M4)* **Record crossings** (5.16) are Java calls: each record constructor and accessor that generated code calls
has its own exception-table entry and M3's handler, so an exception of a record's code is a `java exception` trap on
the line of the script's call (or, in a bridge `f$host`, of the function's declaration), and an accessor's exception
after a mapped call traps rather than becoming an `Err`. A `null` record in a non-null position, at any depth, is a
`java returned null` trap, checked by `checkReturned` before the next accessor runs. A struct global's bridge unit has
no handler: an exception of a record's code there reaches the host unchanged, and its one trap is `java returned
null`, raised by `set$host` for a `null` non-null component before any cell is written. A `match` cannot fail and
adds no trap kind: a tree has no default path (4.4).

JVM errors (`Error`) are not caught: generated code catches only `Exception` (and, around an equality helper,
`StackOverflowError`), and `StackOverflowError` becomes `call depth exceeded` only at the host entry, after the stack
has unwound (above), or *(M5)* around a call of a collection type's equality helper, whose handler only makes the trap
at the comparison's line and throws it (`Overflows.trap`, 5.4). So an `AssertionError` or `OutOfMemoryError` a host
method throws, or an `ExceptionInInitializerError` or `NoClassDefFoundError` from a host class, reaches the host as it
is, without a script stack or module attribution, and *(M8)* fault counts do not count it (milestone 8 design FI1). Catching `Throwable` would turn
errors the VM may not survive into script traps; trapping the errors that are not `VirtualMachineError` or
`LinkageError` would attribute more failures to modules, but some (an `AssertionError` of a broken host invariant) are
not the script's fault either, so errors stay uncounted. **In an unmetered engine**, a hostile script can
also recurse to near the end of the stack and then call a Java method whose code makes the first use of a host class that is not
declared (a helper of a declared class): a `StackOverflowError` in its static initialiser breaks that class for the rest
of the process. Declared classes are initialised when the engine is built for that reason (5.15), but their dependencies
cannot all be found; a metered engine's counted depth, which keeps a margin for host code, removes the problem.

**Nested entries (M2, M3, M6).** Java code called by a script may call back into the VM (a host function, M2, a method
of a declared class, M3, or a script function passed as a Java functional interface, M6). A `ScriptTrap` that crosses
a Java call on its way out is rethrown unchanged by the boundary handler, never wrapped as a `java exception` trap, so
it keeps its kind and module. A trap ends every script frame up to the Java code that called into the VM; if that Java
code does not catch it (it is a `RuntimeException`), it continues through the enclosing script call, which ends too, up
to the outermost host call. *(M8)* Nested entries share the VM's execution budget, call depth count and transaction;
per-call bookkeeping is reset when the outermost entry unwinds. A Java exception mapped to `Result<T, E>` has as `E`
the first declared class on the superclass chain of the mapped type that is a supertype of every type mapped for that
member, or else `string` (its message, or its class's simple name when it has none, from `JavaBoundary.messageOf`,
whose own handler traps if the host's `getMessage()` throws).

**Attribution** *(M6)*. A trap's module (`ScriptTrap.moduleName()`) is that of its innermost script frame, so a module
that passes bad data to another module's function, through an import or a function value, is not at fault for a trap
inside it, and the reverse. A raise has no frame of its own. A record accessor or constructor that throws inside an
adapter unit is no module's fault: the Java caller gets the exception unchanged. A call through a function value of a
module whose installation failed traps with `function unavailable` (`TrapKind.FUNCTION_UNAVAILABLE`): the retired
slot's target (5.2) throws a trap that names that module explicitly (`Traps.functionUnavailable(module)`), since it
has no frame of that module. Per-module **time** is measured by timing (5.18.3, M9).

**Traps in event handlers** *(M6)*. The dispatcher (5.12) calls each handler as an inner call that may trap without
ending the raise: it records the pin stack's depth before the handler, and on a `ScriptTrap` unwinds to it and clears
the reference return registers, as a host entry does, then applies the VM's policy. With an `EventTrapListener`, the
trap is passed to it once the handler's frames are unwound: returning continues with the next handler, throwing stops
the dispatch, a `ScriptTrap` leaving as it is and any other exception as a `java exception` trap at the raise's line in
a script, or unchanged to a host that raised. Without a listener, every handler runs, then the first trap is thrown
with the later ones suppressed. A JVM `Error` in a handler ends the dispatch and the host's call, as anywhere else,
without the listener or the later handlers: a stack overflow among them, which reaches the host as `call depth
exceeded`. In a metered engine, a handler's counted depth trap is an ordinary trap, after which the dispatch restores
the depth it recorded and goes on (milestone 8 design ED7).

**Traps in coroutines** *(M10)*. A tick (5.12) handles a coroutine's trap as the dispatcher handles a handler's without
a listener: the resume's frames are unwound to the pin depth it began at, the trap is counted once as a fault of the
module it names, and, unless a dispatch of the VM reported it already, it costs the tick one of the reported traps of
the coroutine's starting module and, in a metered engine, the trap's steps and bytes; the tick goes on with the other
coroutines and throws the first trap at its end, the later ones suppressed. The trap ends its coroutine, which cancels
the coroutine's waiters. A trap in a coroutine's first run, inside `start`, leaves the `start` as a call's trap does. A
JVM `Error` leaving a resume, a `start` or the tick ends the resumed coroutine as trapped in a `finally`, and the tick
restores its own state before the error goes on, so no coroutine stays running.

**State after a trap.** The VM stays consistent: every runtime structure finishes or undoes its own operation before a
trap can be thrown, and per-call bookkeeping (the pin stack, 4.3; M8's call depth) is reset when the call unwinds, and
counts are exact, or marked dirty and recounted before the next call (M5, above).

*(M8)* **Transactional calls.** `vm.transaction(action)` runs the action's calls into the VM as one call: if the action
returns, every write stays; if anything is thrown out of it, the VM's state goes back to what it was when the transaction
began, and the throwable is rethrown. No logging variant exists: the transaction relies on copy-on-write (4.3). It
records every root of the state (`VmRoots`, 5.13: module cells, host variable cells, each registry's entries and its
subscriptions' handlers, the generator, a copy of each opted-in host array) and **retains** each counted object a root
references directly, so that every object reachable when it began has a second holder and is copied, never changed in
place, by the action's writes. A rollback writes the roots back, withdraws the subscriptions the action made, reinstates
the ones it cancelled, and releases the retains (or recounts, when a throwable that skipped cleanup left the counts
dirty); a commit releases the retains. What is not the VM's state is not undone: Java objects and fields, host arrays
not opted into saving, what host functions did, printed output, budgets spent. A transaction is one more level of host
entry, so the action's calls are nested entries sharing one share of the budget, and `HostEntryState` refuses meanwhile
whatever would change modules, definitions or limits, a save, and another transaction. Nothing on the call path tests
whether a transaction runs: the cost is the transaction's own, O(roots) plus the host arrays' copy, and one copy per
collection the action changes. A rollback that throws leaves the VM unusable.

*(M8)* **Fault counts and disabled modules.** `ScriptTrap` carries a transient flag, set the first time the trap is
counted: where it leaves a host entry at any nesting (`HostEntryState`), or where the dispatcher receives it from a
handler. `ModuleFaults` counts it, by module index, against the installed module it names, unless it is `module
disabled` or names none; so a reload keeps the counts. `vm.disableModule` retargets every way into the module's code
to a target that throws `module disabled` (built as the `function unavailable` targets are): its function slots, its
`ModuleLinks` call sites, its `HostCalls` host call sites and the call sites of the paths it publishes, recording the
targets it replaced, then sets the module's flag in the `DispatchStack`; `enableModule` puts back each recorded
target still replaced by the trap target, so a later retargeting wins. A unit linked while the module is disabled (an
importer installed or reloaded, a console line) may make call sites and slots in its links that did not exist:
`ModuleFaults.disableNewTargets` retargets and records them once the unit is linked. No wrapper tests a flag on the
call path. The runtime calls no operator of a script type (sorting and map keys use built-in orders only), so no
operator slot needs a target of its own. A disabled module cannot be reloaded, and only an installed module can be
disabled.


