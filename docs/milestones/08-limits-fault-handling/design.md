# Milestone 8: Limits and fault handling — design

Milestone 8 makes untrusted scripts unable to freeze, exhaust or corrupt the game, and gives the host the hooks to
act on misbehaving modules. It delivers what the brief lists for it: an **execution budget** (section 4), a counted
**call depth** (5), an **allocation budget** with caps on collections and strings (6), a **VM size** cap (7), traps
that name the limit hit (8), the guarantee that the VM stays consistent after any of them (9), opt-in
**transactional calls** (10), **per-module fault counts** and **enable and disable** (11), the budget rules of
**event dispatch** (12), and **adversarial tests** for each (16). The limits need code on hot paths, so they exist in
engines the host builds with **metering**; the default engine runs today's code (3.1).

It cites the language reference as "language *n*", the design as "design *n*" and earlier milestones' designs as
"M*k* *n*". Design 5.6 and 5.7 are the plan of record for this topic; section 19 lists the departures from them and
from the brief. Rule ids: **MS** the metering switch, **MT** the meter, **EB** execution budget, **CD** call depth,
**AL** allocation, **VS** VM size, **TR** trap reporting, **TX** transactions, **FI** fault isolation, **ED** event
dispatch.

**Scope.** Not in M8: time per module and per entry point, inspection (M9), coroutines (M10), a wall-clock watchdog
(not deterministic), host-defined charges for host functions. **The riskiest parts** are the cost of the checks on
hot paths (4.4), the completeness of the VM size's accounting (7), and the rollback of transactions (10); each has an
oracle that runs over the whole script suite (16).

**Measured before promising.** Every number a decision rests on comes from spikes run for this design on real
generated code, with an emitter patched for each candidate (17.1 gives the method and how to re-run them).

## 1. Decisions in brief

| Question | Decision | Section |
|----------|----------|---------|
| Who pays for metering? | Only engines built with `metering(true)`; the default engine emits exactly today's code and refuses every limit | 3.1 |
| Where do the counters live? | One `Meter` per VM of a metered engine, linked as a dynamic constant | 3.2 |
| How are limits configured? | One record `ResourceLimits`; an engine default and a per-VM value, set before a call to apply to it | 3.2 |
| Who grants a budget? | Each outermost call; a host raise grants one per module whose functions its handlers run, and the trap listener one per call. Every grant is bounded by something the host controls | 3.2 |
| Unit of the execution budget | The **step**: about 256 bytes of straight-line code, one loop iteration of a small body, or 16 scalars of runtime work | 4.1 |
| Where is it checked? | At the entry of functions that are recursive or reachable indirectly; other functions' weights fold into their callers'. A branch heavier than 4 steps is charged where it starts. Loops are charged in **chunks of doubling size** (1 to 4,096 iterations) | 4.1 |
| Cost | Unmetered: none (the same class files as milestone 7). Metered, even with every limit off: helper calls, range loops, vector code within 10%; about 2 ns per call of a recursive, exported or indirectly called function; up to ×1.6 on some collection loops, investigated in plan step 2 | 3.1, 4.4 |
| Call depth | Metered: units of 128 bytes of interpreted stack, weights per frame and per call path, measured; 4,096 units by default. Unmetered: today's `StackOverflowError` fallback | 5, MS5 |
| Allocation | Bytes, charged before allocating, as functions of lengths; a capacity policy that keeps the heap within a constant factor of what was charged | 6 |
| VM size | The live script data, **accounted where it changes**, checked before every increase, and compared with a walk of the state by an invariant the tests check | 7 |
| Trap reporting | Five new kinds; the module is the running code's, as for every trap; `limit()` and `budgetOwner()` | 8 |
| Transactional calls | `vm.transaction(action)` between calls: the transaction holds what every root references, so copy-on-write keeps the old state intact; rollback writes the roots back. No code on any other path | 10 |
| Fault counts, disable | `faultCount`, `disableModule`, `enableModule`, `isModuleEnabled`; disabling retargets the module's slots and call sites | 11 |
| Event dispatch | A host raise gives each module a share of its own, keyed by the module of the handler's function; handler traps are charged, and each share allows 8 per module before skipping that module's handlers; at most 64 traps are kept. One raise is bounded by the modules and limits the host sets (end of 12); a script raise uses its call's share | 12 |

## 2. What this milestone reuses

Every feature extends one that exists; the only new runtime class on hot paths is the meter (MT1).

| Existing mechanism | Extended for |
|--------------------|--------------|
| The trap path: `ScriptTrap`, `Traps`, `ScriptStacks` | every limit trap; `limit()` and `budgetOwner()` (8) |
| `HostEntry` / `HostEntryState`, which records the pin stack's depth and unwinds it on abandon | resetting the meter at the outermost entry, recording and restoring the depth, counting faults once (3, 5, 11) |
| The dispatcher's `EventRegistry.enter`, `trapped` and `leave`, which record and unwind the pin stack per handler | recording and restoring the meter's depth per handler, shares per module, the trap allowance and the kept-trap cap (12) |
| Dynamic-constant linkage (`Linkage.entry`, design 5.2) | the meter as one more linkage entry |
| Per-installation `ColumnShape`s (design 4.2), per-installation `FunctionSlot`s | the path from a storage or a function value to its VM's meter (AL6) |
| `CodeSizeEstimate` (E0209's estimate) | step weights (EB3) |
| The release walk (`Counted.releaseContents`) and `VmCounts.recount` | keeping the VM size, and computing it from the state (7) |
| Exact holder counts and copy-on-write (design 4.3) | transactional undo: a transaction is one more holder of what the roots reference (TX4) |
| The save walk's roots, `ReloadJournal`'s VM-wide holders and `markFailed` | the transaction's roots and failure (TX4, TX8) |
| `setDefinitionsLocked` (M7 SP3) | refusing loads and definitions in a transaction (TX2) |
| Retiring slots and call sites to a trapping target (`FunctionSlot.unavailableTarget`, design 5.12) | disabling a module, reversibly (FI3) |
| `RuntimeHooks`' error injection (test only) | the sweep's injected limit traps (16.2) |
| `VmInvariants`, the suite's round trip, `ReloadRollbackTest`'s save-equality oracle | the oracles of 16 |

**Deliberately not added:** per-module budgets outside event dispatch (M9 measures consumption, 15); a fault
listener; saving fault counts or disabled flags (FI2, FI5); nested transactions; a scope API (MT5); a switch per
limit (MS1); a wall-clock interrupt (not deterministic).

## 3. Metering and the meter

### 3.1 Metering is an engine setting

- **MS1. One switch, fixed when the engine is built.** `Engine.Builder.metering(boolean)`, off by default. It decides
  how the engine compiles every script (modules, snippets, reloads, bridges) and which runtime code paths run; a VM
  inherits it from its engine, so every module of a VM has the same mode, and no class file depends on a VM. One
  switch rather than one per limit: every limit that needs code on hot paths shares the same machinery (the meter,
  metered entries, chunked loops, accounted operations), and the measurements (4.4, 17.1) show no limit whose cost
  alone would justify a mode of its own.
- **MS2. Unmetered (the default): exactly today's code.** The emitter emits no `enter`, `leave`, chunk or meter code,
  and the generated code calls the runtime entry points it calls today: the suite's class files are
  **byte-identical** to milestone 7's, except the engine's event bridge, whose last call, `finish`, becomes an
  instance call of the registry in both modes so that the runtime knows where a dispatch ends (ED2). Two checks keep
  it: the compiler-runtime allowlist of an unmetered compile has no `Meter` member, so `SandboxAudit` rejects any
  unmetered class that references the meter; and `ScriptSuiteTest` compares the SHA-256 of every class the unmetered
  suite compiles with a committed digest, taken from milestone 7's code before any change (plan step 1). The runtime's
  metered paths are separate entry points for per-element operations, and one null test of a field that is `null` in
  an unmetered VM elsewhere (MT6). An unmetered engine
  accepts only `ResourceLimits.NONE` and **refuses** any other limit: `Engine.Builder.build()` and `Vm.setLimits` with
  one throw `IllegalStateException` ("resource limits need an engine built with metering(true)"), never ignore
  it.
- **MS3. Metered: the checks** of sections 4 to 7, with `ResourceLimits.DEFAULT`'s call depth on.
- **MS4. Why off by default.** The brief's first property is "low per-call overhead", and it says that limits "are
  off or generous by default for trusted code". The measured cost of metering with every limit off is not "off": about
  2 ns per call of a recursive, exported or indirectly called function, up to ×1.6 on some collection loops, ×2.2 on
  a `while` loop reading a list (4.4). A game that runs its own scripts should not pay it; a host that runs untrusted
  mods asks for it with one line, which the Javadoc of `Engine.Builder` and of `ResourceLimits` says, with this
  section's guarantees. The brief also asks to "design the checks to be cheap enough to leave on"; they are not, by
  4.4's numbers, which is why they can be left out: a departure (19) and the owner's question 22.2.
- **MS5. What each mode guarantees.**

  | Guarantee | Unmetered | Metered |
  |-----------|-----------|---------|
  | Execution budget, allocation budget, VM size, caps | not available (refused, MS2); the caps are the JVM's maxima, as today | sections 4, 6, 7 |
  | Runaway recursion | ends in `call depth exceeded`: today's fallback catches the `StackOverflowError` where the VM was entered, and the next entry recounts (design 5.6). The VM stays consistent, but the error is raised by the JVM, so a host function or Java method that a deep script called can receive it mid-frame | ends in the counted trap, before the stack runs out (5), an ordinary trap with exact counts; the fallback remains for stacks smaller than the limit assumes (CD6) |
  | Transactions, fault counts, enable and disable, trap reporting | yes (10, 11) | yes |
  | Event dispatch | a handler's trap lets the others run, within 8 traps per module per dispatch; at most 64 traps kept (ED4) | and a share per module for a host raise, handler traps charged (ED1, ED4) |
  | `Vm.size()` | computed on demand by a walk of the state (VS5) | the accounted counter |

  So an unmetered engine does **not** meet the brief's "a counted limit on nesting, so that runaway recursion ends in
  a trap and never in a JVM `StackOverflowError`": the fallback ends the script's call in a `call depth exceeded`
  trap and keeps the VM usable, but the trap comes from a `StackOverflowError`, which host code called from the
  deepest frames can receive mid-frame. Only a metered engine meets that line; question 22.2 asks the owner to
  confirm this reading of "off by default".
- **MS6. Saves do not depend on the mode.** Nothing of the meter is saved: budgets are per call, the VM size is a
  function of the state (VS1) that a restore computes by its walk, capacities and the mortality of function values are
  not state (M7 D4, VS3), and fault counts and disabled flags are not saved (FI2, FI5). A save of either mode restores
  into a VM of either mode; a metered VM that a restore leaves over its `maxVmSize` traps at its first growth (VS4).
  `GoldenSaveTest` and `RestoreTest`, which run in both modes (16), check that the golden saves are the same bytes in
  both and restore in either.
- **MS7. Unmetered speed.** Byte-identical classes are the guarantee; the benchmarks confirm that the runtime's null
  tests (MT6) cost nothing measurable (17.2).

### 3.2 The meter

- **MT1. One meter per VM** of a metered engine. `internal.runtime.support.Meter`, a class with private fields and
  small public methods (not final: the sweep's test meter extends it, plan amendment 2.6), is created with the VM and linked by every unit that meters anything as a dynamic constant
  (a new `LinkageRequest` kind, resolved at installation like `VmServices`, design 5.2). Its fields: `steps` (`long`),
  the steps left in this call (EB4); `allocation` (`long`), the bytes left in this call;
  `size` and `maxVmSize` (`long`), the VM's size and cap (7); `depth` and `depthLimit` (`int`), in units (5); the two
  caps (AL7). It is a class of its own rather than the plan of record's `VmServices`, which only units that print
  link, so that its hot methods stay tiny and auditable. It is VM state reached through linkage, never static (brief:
  "State must live in the VM").
- **MT2. Calls and shares.** A **share** is what a budget is granted to: the steps and bytes left. A **call** is an
  outermost host entry, or a transaction (10); it has one share, except a host raise, which gives a share to each module
  whose handlers it runs, and the listener's calls, which share one of their own (ED6). When a share begins, the meter's
  budgets are set from the limits in force; when a call begins, its depth is set to 0. Nested entries (a host function
  or a Java callback calling back into the VM, an initialiser run by a host function during a call, a raise from host
  code nested in a call) **share** the current share and record the depth beside the pin stack's depth they already
  record, restoring both on abandon. So re-entering through Java cannot multiply a budget.
- **MT3. Every budget grant is bounded by the host.** A fresh share is granted only where the host decides, never
  per something a script can multiply:

  | Grant | How many | Bounded by |
  |-------|----------|------------|
  | an outermost host entry: `vm.call`, a function handle, a snippet handle, `vm.evaluate` | one per entry | the host's calls |
  | a Java callback that Java calls outside any call | one per Java call; a script can give Java any number of callbacks, but only host code calls them | the host's calls |
  | a host raise (`vm.raise`, a handle of `vm.event`) outside any call, or made directly by a transaction's action | **one per module whose functions its handlers run** (ED1), however many handlers, subscriptions or subscribing modules there are | the installed modules, which the host installs |
  | the trap listener's calls into the VM during one outermost call | one, shared by all of them (ED6) | the host's calls |
  | a module's installation (its initialiser), and each module a reload or a restore initialises (variables a migration adds), when run from outside any call | one per module installed, reloaded or restored | the modules the host installs, reloads or restores |
  | a transaction | one, whatever the action calls, except the host raises it makes directly (row 3) | the host's calls |
  | a nested entry, a script raise, a raise from host code nested in a call, an initialiser run during a call, a snippet run by a script | none: they use the current share | — |

  How many handlers, subscriptions, callbacks or snippets a script creates changes nothing. Section 12 ends with the
  bound on one host raise.
- **MT4. Configuration.** One immutable record:

  ```java
  public record ResourceLimits(long executionBudget, long allocationBudget, int callDepth,
                               int maxCollectionLength, int maxStringLength, int maxSubscriptions,
                               long maxVmSize) { ... }
  ```

  | Component | Unit | `NONE` | `DEFAULT` | Meaning |
  |-----------|------|--------|-----------|---------|
  | `executionBudget` | steps (4) | unlimited | unlimited | steps one call may take |
  | `allocationBudget` | bytes (6) | unlimited | unlimited | bytes one call may allocate |
  | `callDepth` | units of 128 bytes of stack (5) | unlimited | 4,096 | nesting of script frames |
  | `maxCollectionLength` | elements | 2,147,483,639 (M5's) | the same | length of one array, list or map |
  | `maxStringLength` | UTF-16 units | 2,147,483,639 | the same | length of a string a script creates |
  | `maxSubscriptions` | subscriptions | unlimited | 65,536 | active subscriptions one module owns, all events together (AL7) |
  | `maxVmSize` | bytes (7) | unlimited | unlimited | the VM's live script data, at every moment |

  An unmetered engine's limits are `NONE`, the only value it accepts (MS2); a metered engine's default to `DEFAULT`,
  whose call depth is on because it is what keeps recursion from reaching a `StackOverflowError` (CD1). Each component
  must be positive; unlimited is `UNLIMITED` (`Integer.MAX_VALUE` for `callDepth`). The Javadoc gives an example for
  untrusted mods (`metering(true)` and
  `DEFAULT.withExecutionBudget(5_000_000).withAllocationBudget(16 << 20).withMaxVmSize(64 << 20)`) and the cost of a
  step and a byte in 17's numbers.
- **MT5. Per VM and per call.** `Engine.Builder.limits` sets every new VM's limits; `Vm.setLimits` replaces them
  from the next call, so a host that wants other limits for one call (a mod's update, an untrusted module's load)
  sets them before it and back after. No scope API: limits per call need none. `maxSubscriptions`, a cap on state
  rather than on a call, applies at once (AL7).
- **MT6. Where the metered code is.** Generated code of a metered engine charges through the meter's own methods
  (`enter`, `leave`, `charge`, `chunk`) and through metered runtime methods where the work is in the runtime. Two
  ways keep the unmetered path today's, chosen by measurement (17.1: one null test in the per-element operations
  cost 5% on `List.scriptSwapRemove`, 44.6 to 46.8 µs, the same in two runs of each; that is at the edge of the noise,
  but consistent, and above MS7's bound for one benchmark):
  - **twin entry points** for the operations generated code calls once per element (reserving, publishing, inserting
    and removing a slot or a map entry, the cell and column string stores of VS2, the string helpers that take the
    meter): the metered emitter calls the metered twin, which charges, accounts, then does what today's does;
  - **one null test** of a final field of an object the code already loads (AL6), `null` in an unmetered VM, in the
    operations that allocate or run out of line (creation, copy, growth, shrink, `clear`, the release walk, `subscribe`
    and `cancel`, `FunctionSlot.newValue`), where the branch is lost next to the allocation.

  | Feature | Side | Unmetered cost |
  |---------|------|----------------|
  | step checks, chunked loops, call-graph folding and branch charges (4) | metered | none: not emitted |
  | counted call depth (5) | metered | none; the fallback as today |
  | allocation charges and the capacity policy (6) | metered | a null test per allocating operation; twins per element |
  | VM-size accounting, mortality of values with captures (7) | metered | a null test per allocating operation, per released object and per registry change; twins per element and per string store |
  | caps on one collection and one string (AL7) | metered | none: today's checks against the JVM's maxima |
  | a map index whose layout is a function of its keys (EB5) | metered | none: today's tombstones |
  | transactions (10) | both | none (TX6) |
  | fault counts, enable and disable (11) | both | none: counting on the trap path, disabling by retargeting |
  | skipping disabled modules in dispatch (ED3) | both | per handler in `activeValue`: the owner's index, the slot's (through the value and slot, or the path's holder after a type test), two loads of a per-VM array |
  | shares per module of a host raise, the listener's share, handler trap charges, depth restored per handler (ED1, ED2, ED5 to ED7) | metered | none: in the metered runtime paths of the dispatcher |
  | the trap allowance per module, the cap on kept traps (ED4) | both | none: on the trap path (the dispatch records of ED2 are kept in a metered VM only) |
  | `limit()`, `budgetOwner()` (8) | both | none: trap path only |

## 4. Execution budget

Sections 4 to 7 describe a metered engine (MS1). An unmetered engine emits and runs none of it.

### 4.1 The unit, and what is charged

- **EB1. The step.** A step is about 256 bytes of straight-line script bytecode, or one loop iteration of a small
  body, or 16 scalars or UTF-16 units of runtime work. Charges:

  | Where | Charge |
  |-------|--------|
  | entry of a **metered** function (EB3) | its entry weight |
  | head of a **heavy branch** (EB3) | the branch's weight |
  | a range or collection loop that cannot leave early, before it starts | its iterations × the loop's body weight (EB2) |
  | each **chunk** of any other loop (`while`, range or collection loops with an early exit, the loops of generated helpers, the probe loops of runtime helpers) | the chunk's iterations × the loop's body weight (EB2) |
  | runtime work on the script's behalf | one step per 16 scalars or UTF-16 units, rounded up, at least one per operation (4.3) |

  The budget bounds work, not time: with 4.4's numbers a million steps is 0.3 to 1 ms of tight-loop code on this
  machine, and an estimate of some tens of ms for the heaviest straight-line code.
- **EB2. Loops are charged up front when they cannot leave early, in chunks of doubling size otherwise.** A range
  or collection loop whose body cannot leave it early (no `break` or `return` out of it, which covers `?`) charges all
  its iterations times its body weight, in `long`, once, right before it starts: its count is exact, since a range's
  bounds are fixed (language 7) and a `for` loop copies or pins its collection (language 9), and a map loop counts its
  live entries. A trap in such a loop's body may have been charged for the rest of the loop; the trap ends the call,
  except where the call goes on with the share spent: in a **dispatch** (the share of the handlers after it), in a
  **nested entry whose trap host code catches** (a Java callback inside a call, MT2), and in a **transaction's action
  that catches a raise's trap** (10). Every other loop charges, before the iteration that needs it, a chunk
  of 1 iteration, then 2, 4 and so on up to 4,096; each charge is the chunk's iterations times the body weight,
  computed in `long`. A `while` loop counts the chunk's iterations in a local, decremented once its condition has
  passed, and charges the next chunk when the local runs out: a decrement and a branch on a local per iteration, and
  nothing for a loop whose condition fails at once. Range and collection loops with an early exit, and the loops of
  the generated helpers, count down the same way (plan amendment 1.2: no strip-mining; plan step 2 measured the up-front
  charge, amendment 2.2). A chunked loop over a map counts the live entries it visits, after skipping removed ones, so
  that removed entries waiting for compaction are never charged (they are at most three per live entry, AL1). So:
  - **proportional:** a loop is charged its iterations times its body's weight, up to its last chunk, or exactly when
    charged up front;
  - **an early exit is not overcharged** beyond its last chunk: at most `2 × executed` iterations, and at most
    `executed + 4,096`. A search that returns at element 3 of a million-element list is charged 3 iterations, not a
    million; a `while` loop that does not run is charged nothing;
  - **a runaway loop traps** once its chunks exceed the budget, and never later than 4,096 iterations after; a range
    or collection loop charged up front traps before its first iteration;
  - **nothing per iteration touches the meter**, and nothing needs undoing on exit: no write-back, no handler; a loop
    charged up front pays nothing per iteration at all. A `while` loop reading collections, dividing or calling math
    pays the same local decrement as any other.
- **EB3. Weights, metered functions and heavy branches.** The compiler folds the static call graph of each module:
  - **Metered** functions check at entry: those on a cycle of the module's call graph (the generated helpers of
    recursive types are not: they recurse through their own loops, which charge per element, plan amendment 1.7),
    those reachable other than by a direct call from the module's code (exported and published functions, methods and
    operators of exported types, handlers, lambdas, any function whose value is taken, operator definitions the
    runtime calls, initialiser parts, snippets; not bridges, plan amendment 1.6), and those whose entry weight exceeds
    256 steps.
  - **Unmetered** functions have no check: each direct call of one adds its entry weight to the charge point that
    covers the call site, and its depth to the caller's (CD2).
  - **Charge points and regions.** The charge points are a function's entry, each loop body, and the head of each
    **heavy branch**, in a loop body as elsewhere: code that some run of its region skips (an `if` statement's arm or
    `else` block, a `match` arm) whose weight exceeds **4 steps**. A charge point covers the code from it to the next
    charge points, its **region**, and charges the region's weight: `S / 256` rounded up (`S`: `CodeSizeEstimate`'s
    estimate of the region's whole code, every light branch included), one more for a function's entry, plus the entry
    weights of the unmetered functions it calls (plan amendment 1.16). Sums saturate at 2^20.
  - **The bound.** A region holds only light branches (4 steps or less), and its charge counts all of them: a call is
    charged at least the weight of the path it runs, and at most that weight **plus 4 steps per light branch it
    skips** in the regions it enters, and the rest of a region it leaves early by a `return`, `break` or `continue`
    (a call that traps may have been charged for the rest of a region it did not reach; the trap ends it). A `match`
    over a hundred kinds whose arms each call a 200-step helper is charged about 200 per call, not 20,000: each arm is
    heavy and charges its own weight when taken. A heavy branch's charge runs only when it is taken, which costs a
    meter update where at least 4 steps of work follow (the cost of the threshold is measured in plan step 2, 4.4).

  Weights are compile-time functions of the lowered tree, the same on every machine. Variant (b) of 4.4 measured the
  entry rule; heavy branches add charges only where at least 4 steps of work follow.
- **EB4. Exactness.** The counter is a `long` (plan amendment 2.1): each charge subtracts, and traps when it goes
  negative, so a call traps exactly when its total charge exceeds its budget; an unlimited budget, `Long.MAX_VALUE`
  steps, lasts longer than any call can run. The slow path only throws: a slow path that returned into the loop that
  charged (step 1's refill from a reserve) kept C2 from optimising the loop once warm-up traps had made it warm,
  which cost up to ×7 on collection loops (17.2). After a budget trap the counter stays negative, so every later
  charge of the share traps too.
- **EB5. Deterministic.** Every charge is a function of the source (weights) and of the values the script computes
  (bounds, lengths, keys, the branches taken, holder counts, which are a function of the state, design 4.3), never of
  the JIT, the machine, capacities, timing or the history that led to a state: the same calls trap at the same
  instruction on every machine, interpreted or compiled, and after a save and a restore (M7 D2). Maps need one rule for
  it, since their probe loops are charged per probe (4.3) and the length of a probe depends on the index's layout:
  - a metered map's index has `2 × cap(length)` slots (AL1's growth sequence), rebuilt from the live entries in entry
    order when `cap(length)` changes, so its size is a function of the length, not of the capacity;
  - a removal deletes the key's slot by backward shift (Knuth's Algorithm R, *The Art of Computer Programming* vol. 3,
    6.4) instead of leaving a tombstone, which leaves the index as if the key had never been inserted;
  - so the index is always the one inserting the live keys in entry order into an empty index of that size builds,
    which is exactly what a restore builds (M7 V9): every probe sequence, and every probe charge, is the same before
    and after a save and a restore. `MapLayoutTest` checks the claim on random sequences of insertions and removals
    against a fresh build, and `DeterminismTest`'s restore leg runs maps with removals (16.3).

  The rebuild when `cap(length)` changes is charged `3 × cap(length) / 16` steps (the index's slots and the hashes it
  reads), so a script that adds and removes one entry across a power of two pays for the rebuilds it causes. An
  unmetered map keeps tombstones and today's index size (MT6).

### 4.2 Generated code

A metered function begins with (before the cleanup handler's pool is initialised, so that a trap there has nothing to
release):

```
ldc            meter                      // the VM's Meter, a dynamic constant (MT1)
ldc            <entry weight>             // an int constant: any weight up to the 2^20 saturation
ldc            <depth weight>             // CD2
invokevirtual  Meter.enter(II)V           // steps -= w; if < 0 slow path; depth += d; if > limit trap
```

and before every `xreturn` (before the register writes of a compound return, so that RegisterDiscipline's rule is
unchanged) `Meter.leave(I)V`, which subtracts the depth and cannot throw. Exceptional exits run no `leave`: the host
entry, or the dispatcher, that catches the throwable restores the depth it recorded (CD4). The constants use `ldc` (or
`iconst`/`bipush`/`sipush` when they fit), so no weight is truncated. A heavy branch begins with
`ldc meter; ldc <weight>; invokevirtual Meter.charge(I)V`.

A range or collection loop that cannot leave early (EB2, plan amendment 2.2), once its variable and end or its length
are set, pushes its iterations as a `long` (`end - start`, plus one for `..=`; the list's length; the map's live
length) and calls `ldc meter; <iterations>; ldc <weight>; invokevirtual Meter.chargeIterations(JI)V`, which charges
their product, nothing when it is not positive; the loop itself is emitted as `main` emits it. Every other loop (plan
amendment 1.2) keeps `left` and `chunk` in two `int` locals, both 0 before it starts; after its
condition, `iinc left -1; iload left; ifge body`, and when `left` runs out,
`ldc meter; iload chunk; ldc <weight>; invokevirtual Meter.chunk(II)I; dup; istore chunk; iconst_1; isub; istore left`
charges the next chunk, its iterations times the weight in `long`, and returns its iterations. Every loop's charge
carries the line of its keyword, so a trap on a chunk or an up-front charge names the loop.

The meter's methods are a few bytecodes, inlined by C2, and are added to the compiler-runtime allowlist (design 5.4).
Metering code makes a method larger: in a metered engine, `CodeSizeEstimate` counts it, so a method within a few
percent of E0209's 64 KiB can be refused by a metered engine only (20).

### 4.3 Runtime work and everything else a hostile script can make run

Every place where a script can make the runtime work in proportion to data is charged before the work starts (so a
trap leaves nothing half-done, section 9), or bounded by a constant or by something already charged.
`RuntimeChargeAuditTest` (16.3) checks this table against every member of `CompilerRuntime`, not against a
hand-written list.

| Work | Treatment |
|------|-----------|
| straight-line code, deep nesting, huge literals, a `match` | bounded per method by E0209 (64 KiB) and charged through weights (EB3); decision trees bounded by `PatternBudget` |
| loops of every form, recursion, function values, callbacks, handlers | chunks (EB2), metered entries (EB3), depth (5) |
| creation with a length: `List.filled`, `Array.filled`, literals, `Map` literals | `n × width / 16` steps, before allocating |
| string `+`, interpolation, `substring`, `trim`, text forms, `string(...)` | `length / 16` of the result, before building it |
| string `==`, ordering, `startsWith`, `endsWith`, `i32.parse`, `f32.parse` | `length / 16` of the shorter or parsed string; `==` and ordering on strings go through `Strings` helpers |
| `contains`, `indexOf` on strings | `(n - m + 1) × m / 16`, the worst case of the JDK's search, before searching |
| map lookup, insertion, removal | a lookup counts its probes and charges `probes / 16` as it ends, once there are 16 (its constant part is the calling code's; step 6 amendment 4), plus `length / 16` per string key compared; a removal the rest of its cluster; a rebuild `3 × cap / 16`; deterministic by EB5's index rule |
| a map index rebuilt when `cap(length)` changes (EB5) | `3 × cap(length) / 16`, before rebuilding |
| a copy (detach, retain of a pinned storage, freezing for Java) | `length × width / 16`, before allocating |
| `add`, `insert`, map insertion, removals, `clear` | a constant per operation, amortised growth and shrinking included (AL1); shifting `moved × width / 16`; the scan of a removed element's strings for the VM size (VS2) is prepaid by the `add` that created it |
| `removeWhere`, `sortBy`, `sort` | the first pass a collection loop; the finishing work `n × width / 16` and `n × ceil(log2 n)`, before it starts |
| equality and text forms of deep data | helper entries metered when recursive (EB3), element loops chunked |
| `subscribe`, `cancel` | `entries / 16` (the copy-on-write array), before copying |
| a script raise | `entries / 16` for the dispatch's scan, before the first handler (ED8) |
| a handler's trap in a dispatch (building it, filtering its stack, counting, reporting, keeping it) | 8,192 steps and 2,048 bytes against the current share, before it is reported (ED4); at most 8 per module per share, then that module's handlers are skipped |
| the release walk of data a call drops | not charged: each object is released once, and its creation or copy was charged; the walk of one release is bounded by the VM size (7) |
| `print` | the text's creation; the sink is the host's |
| math functions | a constant, in the caller's weight |
| the save walk, restore, reload, a transaction's start, commit and rollback | not script work, not charged: the host's calls, linear in the state or in the roots (M7, TX7) |
| compilation, of modules and of snippets | the host's call, bounded by the compile-time limits (14) |

### 4.4 Cost, measured on generated code

The spike (17.1) patched the emitter of a copy of this worktree for each candidate and ran the existing JMH
benchmarks plus a few shapes of its own, all budgets unlimited (an unlimited budget runs the same code as a limited
one: the slow path is out of line and rare in both). Candidates: **(0)** today's code; **(a)** `enter`/`leave` at
every function; **(b)** EB3's rule (metered: exported, handlers, lambdas, recursive; the spike approximated cycles by
self-recursion and did not fold weights); **(c)** (b) with the depth passed as a hidden parameter to recursive
functions; **(b, box)** (b) with the meter read through a non-final field rather than as a constant. Loops: chunked
range and collection loops in (a), (b) and (c); `while` loops with a per-iteration `Meter.step` or with EB2's local
counter. ns/op, two forks of three 1-second iterations after three of warm-up; the ± are JMH's 99.9% intervals, over
5% only where noted.

| Benchmark (what it stresses) | (0) | (a) | (b) | (b) ratio |
|------------------------------|-----|-----|-----|-----------|
| `SpikeLimits.scriptFib`: `fib(20)`, 21,891 recursive calls | 17,883 | 50,903 | 51,135 | 2.86 |
| `Module.scriptCrossModuleCall`: 10,000 calls of another module's exported function | 3,367 | 23,953 ± 47% | 24,175 ± 50% | 7.2 |
| `Module.scriptLocalCall`: the same calls of a module-private function | 3,337 | 23,331 ± 46% | 3,421 | 1.03 |
| `SpikeLimits.scriptHelperLoop`: range loop calling a helper calling a helper | 385 | 4,414 | 424 | 1.10 |
| `Vector.scriptCallSmall`: small vector functions called in a loop | 919 | 3,802 | 990 | 1.08 |
| `Vector.scriptCallLarge`, `Vector.scriptLoop`, `StructArray.scriptNbody`, `Spring.script` | 42,756; 2,250; 3,454,171; 7,576 | 0.94 to 1.02 of (0) | 0.94 to 1.01 of (0) | 0.94 to 1.01 |
| `FunctionValue.scriptCallMonomorphic`: calls through a function value | 37,949 | 43,948 | 44,573 ± 11% | 1.17 |
| `Lambda.scriptCreate` | 12.1 | 13.8 | 14.2 ± 14% | 1.17 |
| `Event.scriptDispatch`: a host raise to ten handlers | 47.6 | 53.1 | 50.8 | 1.07 |
| `CallOverhead.script`: one host call of an exported function | 3.81 | 4.29 | 4.24 | 1.11 |
| `SpikeLimits.scriptRangeSum`: range loop over a list of 1,000 | 305 | 320 | 319 | 1.04 |
| `SpikeLimits.scriptSearch`: range loop returning at element 3 | 5.70 | 7.77 | 7.79 | +2.1 ns |
| `StructArray.scriptSum`, `scriptScale`: collection loops over 10,000 | 9,287; 546 | 9,330; 578 | 9,292; 568 | 1.00; 1.04 |
| `StructArray.scriptUpdate`: `for var` over 10,000 particles | 3,485 | 5,434 | 5,489 | 1.58 |
| `StructArray.scriptIndexed` | 521 | 751 | 755 | 1.45 |
| `StructArray.scriptSmallLoops`: 1,000 loops over 4 elements | 7,212 | 11,938 ± 38% | 11,844 ± 40% | 1.64 |
| `SpikeLimits.scriptWhileLocals`: `while` over locals, 1,000 iterations, per-iteration step / local counter | 958 | 2,089 | 2,121 / **981** | 2.21 / **1.02** |
| `SpikeLimits.scriptWhileSum`: `while` reading a list, per-iteration step / local counter | 305 | 2,055 | 2,063 / **664** | 6.76 / **2.18** |

Variant (c) changed nothing measurable (`fib` 48,493 ± 34%, every other row within the noise of (b)), nor did
reading the meter through a non-final field (`fib` 51,023 for (b) against 61,944 ± 71% boxed in a second session,
cross-module calls 24,149 against 27,439, `scriptUpdate` 5,488 against 5,416). Starting chunks at 4,096 instead of 16
changed nothing either (`scriptUpdate` 5,425 against 5,421, `scriptIndexed` 703 against 781: within the noise or
better).

What the numbers say, and what this design takes from them:

- **Checks at every function (a) are not acceptable**: ×11.5 on a loop calling helpers, ×4.1 on small vector
  functions, ×7 on module-private calls. **(b) removes that cost** where code calls non-recursive module-private
  functions, the common case of helpers: 1.03 to 1.10. EB3 adopts it.
- **The cost left is on calls that need a check**: about 1.5 to 2.1 ns per call of a recursive, exported or indirectly
  called function (`fib` ×2.86, a loop of cross-module calls ×7.2, function values ×1.17, host entries +0.4 ns). It
  is the read-modify-write of the meter's counters on the call's critical path: neither passing the depth as a
  parameter (c) nor reading the meter through a non-constant field changed it, so the step update alone accounts for
  most of it, and no variant short of removing the step check from those functions avoids it, while the brief
  requires a check at function entry where recursion can happen. Exported functions keep their check because a
  reload can replace them without recompiling their callers, so a caller cannot fold their weight. This is the cost
  that makes metering an engine setting (MS4): a host that runs untrusted mods pays about 2 ns per such call; a game
  that runs its own scripts builds an unmetered engine and pays nothing.
- **Loops: no per-iteration meter update.** A per-iteration `Meter.step` costs ×2.2 to ×6.8; the local counter costs
  ×1.02 on a loop over locals and ×2.18 on a loop reading a list (0.35 ns per iteration). Chunked range loops cost 0
  to 4%. **Chunked collection loops cost up to ×1.6 on three of the five `StructArray` shapes**; neither the chunk
  size nor the meter's path is the cause.
- **Investigation items of plan step 2**, each with a target and a failing bound (17.2): the cause of the ×1.6 on
  chunked collection loops, in the emitted shape (the inner loop's induction variable and exit, against C2's
  range-check elimination and vectorisation; `-XX:+PrintCompilation` and the disassembly), target 1.10 on
  `StructArray.scriptUpdate`, `scriptIndexed` and `scriptSmallLoops`; the `while` loop reading a list, target 1.5;
  the first chunk of 1 (EB2) against the measured 16; and the heavy-branch threshold of EB3 on `Match.script*` and the
  vector benchmarks, raised from 4 if a charge in a taken branch costs more than 5%. Plan step 2 settled them (plan amendments 2.1
  to 2.5, `benchmarks.md`): the slow path only throws, range and collection loops that cannot leave early are charged
  up front, the first chunk stays 1, and the heavy-branch threshold is in EB3.

### 4.5 Every way into script code

- **Host functions and Java code** cost their caller's steps; what the host's code does is the host's (20).
- **Java callbacks and nested entries** are host entries: inside a call they share its meter (MT2) and add their depth
  (CD2), so host → script → host → script nests to any depth within `callDepth`, on one budget; outside a call they
  begin one (MT3).
- **Event dispatch** (12). **Snippets**: a snippet handle and `vm.evaluate` are host entries; `$snippet` is metered
  (EB3).
- **Module initialisers** run as host entries under the VM's limits, one call per module (MT3): a host loads
  untrusted modules after `setLimits`. An initialiser that traps fails the installation, as today. **Restore and
  reload initialisers** (variables a migration adds, M7) likewise: a reload whose initialiser traps is rolled back like
  any failed reload; a restore's fails the restore as any failure past its first phase does (M7 10.3).
- **Warm-up** (design 5.6). A metered engine's `RuntimeWarmUp` gains probes, each with its `// warm-up:` marker, for
  every slow path and trap class of this section and of 5 to 7 (steps at an entry, at a heavy branch and in each loop
  form, depth, allocation, both caps, the VM size); the probes of transactions and of a call into a disabled module run
  in both modes. So none is first initialised deep in a recursion, and an unmetered engine loads no metered code;
  `WarmUpCoverageTest` checks it in both modes. `Meter` has no static initialiser.
- **Sandbox allowlist** (design 5.4): `Meter`'s charging methods are added; `SandboxAuditTest` checks that generated
  code calls no other `Meter` member.

## 5. Call depth

### 5.1 What exists, and what was measured

Today the only bound is the fallback of design 5.6: a `StackOverflowError` in script code becomes `call depth
exceeded` where the VM entered script code, with dirty counts, recounted at the next entry. The brief asks for "a
counted limit on nesting, so that runaway recursion ends in a trap and never in a JVM `StackOverflowError`", and a
`StackOverflowError` inside host code called from a deep script can corrupt the host's state. This section's counted
limit is that; it exists in metered engines, and an unmetered engine keeps the fallback alone (MS5).

The spike measured real generated code (`DepthProbe`, 17.1): how many levels of each recursion fit a thread stack,
interpreted (`-Xint`), the worst case, since a first deep recursion runs interpreted even with the JIT on (its frames
are on the stack before anything is compiled) and a deoptimisation rebuilds compiled frames as interpreted ones. The
marginal cost per level is the difference between a 1,024 KB and a 512 KB stack:

| Recursion, one level is | 512 KB | 1,024 KB | Bytes per level |
|-------------------------|--------|----------|-----------------|
| a direct call of a small function | 3,722 | 8,404 | 112 |
| a direct call of a function with 30 locals | 1,184 | 2,674 | 352 |
| a lambda called through a function value | 1,042 | 2,353 | 400 |
| a named function called through a function value (its slot) | 815 | 1,839 | 512 |
| another module's exported function (its call site) calling back through a function value | 466 | 1,051 | 896 |
| a lambda that Java calls back (host function, Java code, host entry, function value) | 245 | 554 | 1,697 |
| a handler raising its own event (dispatcher, function value) | 394 | 891 | 1,055 |

About 100 KB of the stack goes before the first script frame on this machine (the JVM's guard zones and the probe's
frames). The default thread stack (`ThreadStackSize`) is 2,040 KB here (aarch64 Linux), and 1 MB on x64 Linux and
Windows. Every figure is from aarch64; CI runs on x64, so `CallDepthStackTest` measures the same rows on the platform
it runs on (16.3), and plan step 5 records the x64 figures. Compiled frames are several times smaller, but their depth
varies from run to run (6,566 to 10,460 levels where the interpreter gives 3,735), so they are not a model.

### 5.2 Rules

- **CD1. Unit, rule and default.** Depth is counted in **units of 128 bytes** of interpreted stack. A thread with a
  stack of `T` bytes is safe with a limit of at most `(T − 128 KB) / 128 / 1.25` units: 128 KB for the frames below
  the first script frame and the trap path, and a quarter of margin on top of CD2's weights. A metered engine's default
  (`ResourceLimits.DEFAULT`) is **4,096 units**, within the rule for the 1 MB default stack of x64 (5,734 units). That
  is 1,365 levels of a small function called directly (3 units), 682 through a function value (6), 227 through a Java
  callback (18), the frame estimate counting the temporaries every frame has (plan step 5, amendment 5).
  Today the same 1 MB stack reaches about 8,000 levels of a small function before the fallback, so code that recursed
  deeper traps in a metered engine with the default: the price of "never a `StackOverflowError`" without knowing the
  thread's stack (question 22.2). An unmetered engine keeps today's behaviour (MS5). The Javadoc of
  `ResourceLimits.callDepth` gives the rule and this table, and tells a host whose threads have smaller stacks to lower
  the limit by the rule (2,457 units for 512 KB) and one that recurses deeply to raise it with its threads' stack size.
- **CD2. Weights.** The depth a call adds is charged by the nearest metered frame (EB3): a metered function's depth
  weight is its own frame plus the deepest chain of unmetered functions it can call, each frame
  `ceil((8 × (L + S) + 160) / 128)` units, where `L` and `S` are its maximum locals and stack, estimated generously
  from the lowered method (`FrameSizeEstimate`; the metering audit checks the estimate against the class file). The
  adapter frames of each call path are added where the path is known:

  | Path | Added | Where |
  |------|-------|-------|
  | a call through a function value, a slot or a call site (another module's function, a published path) | 3 units | the callee's weight, if the callee can be reached that way (EB3) |
  | a host entry (a Java callback, a host function calling back, a nested `vm.function` handle) | 12 units | `HostEntryState.enter` |
  | an event dispatch | 10 units | the dispatcher, once per raise |

  With them, every row of 5.1 is charged at least 25% more than it uses; `CallDepthStackTest` (16.3) measures each
  path, with frames of 1 and of 60 locals, and checks the margin on the platform it runs on. Its figures (aarch64,
  interpreted), bytes per level and the charge's ratio to them, 1 local then 60: direct 112 (3.43) and 592 (1.51);
  lambda 400 (2.24) and 880 (1.46); named value 528 (1.45) and 993 (1.29); export 896 (1.72) and 1,358 (1.50);
  Java callback 1,664 (1.40) and 2,131 (1.33); a handler raising its own event 1,183 (1.74) and 1,664 (1.54); a
  handler whose host function raises its event from Java (host function, `vm.raise`, host entry, dispatcher) 2,689
  (1.36) and 3,178 (1.30).
  The dispatcher's weight is set by the last row, which crosses the most frames: 6 units would charge the two event
  rows only 1.24 and 1.13 times their bytes, so it is 10 (plan step 5, amendment 4), which charges them 1.74 and
  1.54, then 1.36 and 1.30 times.
- **CD3. Equality, text-form and search helpers**, lambdas, handlers and bridges are functions like any other: they
  are metered or folded by EB3.
- **CD4. Restored, never leaked.** `leave` runs on every normal return of a metered function. On a throwable, nothing
  runs in the frames it crosses: whatever catches it restores the depth it recorded, the host entry beside the pin
  stack's depth (MT2), and the dispatcher per handler (ED7), so a handler that traps deep leaves the depth where the
  dispatch found it.
- **CD5. Checked before the frame does anything.** `enter` is the method's first instruction, so a counted depth trap
  leaves the trapping frame with nothing to release: it is an **ordinary trap**, every frame it crosses runs its
  cleanup handler, and counts stay exact. `HostEntryState.isOrdinaryTrap` tells it from the fallback by its cause.
- **CD6. The fallback stays** for threads whose stacks are smaller than the limit assumes, and for host code deeper
  than a host entry's 12 units between two entries; it becomes `call depth exceeded` with dirty counts, as today.

## 6. Allocation and memory

### 6.1 What the runtime allocates, and the capacity policy

Every allocation script code causes goes through `internal/runtime/support` or through the boundary code of design
5.5 and 10 (records, boxes, adapters). Today two policies let the heap exceed the data by an unbounded factor:
`clear()` and removals keep the capacity, and `copy()` and detaches allocate the source's capacity, not its length. A
metered VM's storages follow another policy, deterministically; an unmetered VM keeps today's, which has no memory
limit to protect (MT6):

- **AL1. Capacity follows length.** Let `cap(n)` be the smallest step of the growth sequence (8, 16, 32, ..., the
  maximum length) that is at least `n`:
  - creation with a length (`filled`, literals) allocates `length`, as today, and every copy (detach, retain of a
    pinned storage, freezing) allocates `cap(length)`, not the source's capacity;
  - growth doubles, as today;
  - a removal that leaves `length ≤ capacity / 4` reallocates to `capacity / 2` (a map compacts its entries then, so
    it keeps at most three removed entries per live one, or 8), and `clear()` replaces the columns with the shape's
    empty ones (capacity 0), unless the columns take at most 256 bytes (`capacity × row ≤ 256`), which they keep, so
    that small scratch lists refilled every frame do not regrow;
  - the scratch a storage keeps for its sorts and `removeWhere` (sort keys, marks) is sized `cap(length)` instead of
    the capacity and dropped with the columns it was made for; the shape's shared order arrays (`ColumnShape`) are
    kept between sorts only up to 4,096 entries, so that one large sort does not leave its scratch alive for the
    installation's lifetime.

  So a storage's columns take at most `max(256, (4 × length + 8) × row)` bytes, whatever its history, and its kept
  scratch at most `3 × (16 + 8 × cap(length))`. Capacities stay out of the state (M7 D4): two VMs with the same state
  may hold different capacities, and no charge depends on them (EB5). Measured (17.1): within the noise on `List`,
  `Sort`, `RemoveWhere` and `CopyOnWrite`; a copy followed by an `add` gets faster (579 to 262 ns for 1,000 elements:
  the copy no longer copies spare capacity then grows); a list over 256 bytes cleared and refilled every frame regrows
  (34 to 352 ns for 100 `i32`s). Keeping small capacities is the deterministic part of "keep what is recently used"
  that the bound allows: a larger capacity kept across a `clear` is heap the VM size cannot count, since capacities
  are not state, and many cleared lists would then hold unbounded dead capacity.

### 6.2 Charges against what is allocated

- **AL2. The unit** is the byte. Every allocation point charges, **before** it allocates (section 9), an amount
  that is a function of observable lengths only (M7 D4), and at least what it allocates, amortised as below:

  | Allocation point (class) | Allocated (JDK 25, compressed or not) | Charged |
  |--------------------------|---------------------------------------|---------|
  | storage header (`ColumnStorage`/`MapStorage`, `Columns`, one array per column) | ≤ 64 + 24 per column | `H = 64 + 24 × columns`, at creation and copy |
  | creation with length `n`, a copy of length `n` (`Columns.allocate`) | `cap(n) × row` | `H + 3 × cap(n) × row` (the 2 × prepays the first resize) |
  | growth (`grow`, map `grow` with hashes, removed flags and index) | `2 × capacity × row` per resize | `4 × row` per element added (`add`, `insert`, `put`, `addAll` per element) |
  | shrink (AL1), map compaction, a map index rebuilt when `cap(length)` changes (EB5) | `capacity / 2 × row` | `2 × row` per element removed (`removeAt`, `swapRemove`, `removeLast`, map `remove`, each element `removeWhere` drops) |
  | `clear()` | 0 (the empty columns are the shape's) | `8 × row`, which prepays the first growth after it |
  | `row` | per element: 1 per tag or `bool` column, 4 per `i32`/`f32` column, 8 per reference column; a map entry adds 4 (hash) + 1 (removed flag) + 16 (index slots: an `int` table of 2 to 4 times the capacity) | — |
  | a string of `n` UTF-16 units made by `substring`, `trim`, `concat`, `Strings` | ≤ 40 + 2n (`String` and its array) | `48 + 2n` |
  | a string built through a builder (interpolation, `TextForms`, `string(...)` of a collection) | ≤ 40 + 2n final + 4n builder growth | `48 + 6n` |
  | a function value (`FunctionSlot.newValue`, heap copy of a scoped value) | ≤ 48 + 3 × 16 + 8 per capture slot | `96 + 8 × capture slots` |
  | a subscription (`subscribe`), `cancel` | the subscription (≤ 48) and the registry's copy-on-write array (16 + 8 × entries) | `48 + 8 × (entries + 1)` |
  | sort and `removeWhere` scratch (keys, marks; `ColumnShape` order arrays), sized `cap(length)` (AL1) | ≤ 16 + 8 × cap(length) per array, at most 3 arrays | `240 + 48 × length` per `sort`, `sortBy` or `removeWhere` |
  | freezing for Java (per object, M6) | the copy | as a copy |

- **AL3. The bound.** By the policy of AL1, a resize to capacity `c` follows at least `c / 4` adds or removals since
  the storage's previous resize or creation, which prepaid it (`4 × row` per add covers a doubling from `c` to `2c`
  after `c / 2` adds; `2 × row` per removal covers a halving after `c / 4` removals; the creation's `2 × cap(n) ×
  row` covers a resize with none, and `clear`'s `8 × row` the growth from 0 to 8). So, over any sequence of calls,
  what the runtime allocates for script data is at most what was charged, plus the capacity of the storages alive
  when the sequence began, which the VM size bounds (section 7). Within one call, a resize of a storage created
  earlier may allocate up to twice its capacity at once: a burst bounded by the VM size, never an accumulation.
- **AL4. Not charged, bounded otherwise.** Each has a fixed allowance per event, which `AllocationBoundTest` uses
  (AL5):

  | Event | Allocates | Allowance |
  |-------|-----------|-----------|
  | the pin stack and the arena of scoped lambdas (M6 F11) growing to a new high-water mark | at most a constant per counted frame, so bounded by the call depth (5) times the largest frame's pins and captures | the growth, measured by the arena and the pin stack themselves |
  | a call of a Java method or constructor, a host function (records built for the call, boxes of a `MethodHandle` call, adapter arguments, design 5.5) | at most a constant per call and shape, computed from the adapter's shape | the adapter's computed bound |
  | a call of a math function (`StrictMath`'s 32 bytes, M1) | 32 bytes | 32 bytes |
  | a trap that ends a call (its stack trace, its message) | about 1.3 KB, once per call | 2,048 bytes; a handler's trap in a dispatch is charged instead (ED4) |
  | the stack of dispatch records (ED2) and their per-module tables growing to a new high-water mark | at most a constant per nesting level and per installed module, so bounded by the call depth (5) times the modules | the growth, measured by the stack itself |
  | Java objects a host function or a Java constructor creates | the host's | not measured: the test's host functions allocate nothing |

- **AL5. Checked by measurement, not only by argument.** `AllocationBoundTest` runs every suite file twice in two
  fresh VMs of one metered engine, and measures only the second run, so that linkage, call-site spinning and class
  initialisation are not counted. Per call, it compares the thread's allocated bytes
  (`com.sun.management.ThreadMXBean.getCurrentThreadAllocatedBytes`) with what was charged: allocated ≤ charged + the
  sum of AL4's allowances for the events of that call, which the meter counts per kind in test mode + the capacity
  alive at the call's start. The allowances are fixed by AL4 before the run, never fitted to it, so a new allocation
  point that forgets to charge fails the test even when it allocates a few bytes per step.
- **AL6. Reaching the meter.** Runtime code reaches the meter through a final field of an object it already loads,
  `null` in an unmetered VM (MT6): a storage through its `ColumnShape` (one field per shape, which each VM creates per
  installation, design 4.2, none per storage); a function value through its `FunctionSlot` (also per installation);
  a registry through itself (one per VM and event). Generated code reaches it as the `meter` linkage entry and passes
  it to `Strings` and `TextForms`, whose metered entry points take it as an argument, and to the cell setters of VS2.

### 6.3 Caps on one collection, one string and one module's subscriptions

- **AL7.** `maxCollectionLength` is checked where M5 checks the JVM's maximum today (creation with a length, growth,
  joins); maps keep their own maximum of 2^29 entries. `maxStringLength` is checked by `Strings` and `TextForms` where
  they compute a result's length, in `long`, before building it. Both apply to what scripts create; a string or a host
  array Java gives is the host's (a collection never crosses to Java, design 5.10). `maxSubscriptions` bounds the active
  subscriptions one module owns (language 12.3: the module whose code calls `subscribe`), all events together,
  **at every moment**: it bounds what a raise scans (ED8) and the subscriptions a module can make another module's
  exported function run for (ED1), so nothing may leave a module above it.
  - **One place keeps the count.** A per-VM table of counts by module index (ED1) has two methods, `activated` and
    `deactivated`, called only where a **subscribed** entry (`isSubscribed()`; declared handlers never count) becomes
    active or stops being active. Every write of a `Subscription`'s `value`, and every place an entry enters or leaves
    a registry, as the code has them:

    | Where | What happens to `value` | Count |
    |-------|-------------------------|-------|
    | `EventRegistry.subscribe` (the constructor, then `hold`) | a new active entry | +1, after the cap check, before any change |
    | `EventRegistry.loadedSubscription` (restore phase 1, detached) | a new active entry, not listed | none: phase 1 changes nothing |
    | the restore's switch (phase 2, `StateRestorer.attach`) | none | +1 per loaded active entry, before phase 3 runs any initialiser |
    | `EventRegistry.attach`, `attachAll` (restore phase 3) | none: the entry is listed | none: counted in phase 2 |
    | `Subscription.cancel` (a handle, from script or host; a pending loaded entry too) | handler → `null` | -1 if it was active |
    | `Subscription.withdraw` (`EventRegistry.cancelInstallation`: a failed installation's entries, and other modules' entries holding its slots) | handler → `null` | -1 for a subscribed entry that was active |
    | `Subscription.cancelUncounted` (`ReloadSwitch.setHandler` with no handler: a reload cancelling a subscription, a removed module's included) | handler → `null` | -1 if it was active |
    | `Subscription.replaceHandler` (`ReloadSwitch.setHandler`) | handler → handler | none |
    | `Subscription.reinstateHandler` (a reload's rollback, `ReloadJournal.SubscriptionHandler.undo`; a transaction's rollback) | `null` → handler, or handler → handler | +1 only from `null` |
    | a reload's rollback, `ReloadJournal.reinstateRegistries` | entries made since the journal began leave the array | made a counted write: before `EventRegistry.reinstate`, each entry of the current array that the recorded one lacks is withdrawn with `withdraw(false)` (its holders are the rollback's recount's): -1 each; a handle Java kept then cancels nothing |
    | a transaction's rollback (TX4 item 2) | the action's new entries leave the array | the same: `withdraw(true)` before `EventRegistry.reinstate`, -1 each |
    | `EventRegistry.reinstate` itself | recorded entries cancelled meanwhile stay out | none: their `cancel` counted them |
    | `EventRegistry.register`, `removeDeclaredHandlers`; a declared entry's `withdraw` | declared handlers | never |
    | `Subscription.cancelledMarker` | a cancelled entry without event or owner | never |

    A failed restore (phases 2 to 4) leaves the VM unusable, so its counts need no undo. `subscribe` traps with `too
    many subscriptions` before any change; `cancel` frees one. Nothing recounts: `VmInvariants` checks that each
    count equals the module's active subscribed entries in the registries and, in a metered VM, is at most the cap,
    and the existing tests run it after every rolled-back reload (`ReloadRollbackTest`, `HotReloadTest`) and every
    failed installation (`VmTest`, the suite's `// expect install trap:` files). A subscription carries its owner's
    index, which a reload keeps (renames included), so a reload neither resets nor splits a module's count.
  - **The cap is a cap on state**, not a per-call budget: `subscribe` reads it from the VM's limits as they are now,
    so a `Vm.setLimits` made during a call applies to it at once. `setLimits` refuses a `maxSubscriptions` below a
    module's count (`IllegalArgumentException`: `module 'm' owns 70000 subscriptions, more than maxSubscriptions
    65536`), and is refused while the VM may roll back, during a transaction's action, a reload or a restore (TX2,
    M7 SP3), so that no rollback reinstates subscriptions above a cap lowered meanwhile.
  - **A restore** into a metered VM whose `maxSubscriptions` is finite counts each module's active saved
    subscriptions in phase 1, after the migration's resolutions (a dropped module's or a cancelled event's
    subscriptions do not count). A module over the cap fails the restore with `IllegalStateException` (`the save's
    module 'm' owns 70000 subscriptions, more than maxSubscriptions 65536`) before anything changes, the VM unchanged
    and usable, as a phase-1 failure leaves it (M7 10.1). A host that wants the save restores it into a VM whose
    limits admit it (`setLimits` before `restore`). No mismatch record and no resolution: the only answer, cancelling
    some of a module's subscriptions, would have to choose among its events by an order no script chose, while the
    host's real choice, the cap, it already makes.

  An unmetered VM keeps today's checks against the JVM's maxima, and no subscription cap.

## 7. VM size

Metered engines only (MS1): an unmetered VM keeps no counter, and its `Vm.size()` computes the same value on demand
with the walk of VS5.

### 7.1 Definition

- **VS1. The VM's size** is the bytes of its **live script data**, in the model of AL2 without its prepayments: `H +
  length × row` per storage, `48 + 2n` per string, `96 + 8 × slots` per function value, 56 per active subscription
  (the subscription and its slot in the registry's array), the cells' widths:
  - each **mortal counted object** (storage, function value) once, from its creation until its holders reach 0,
    whoever holds it: cells, other objects, registries, and the locals and temporaries of running calls;
  - each **string** once per reference to it held by the state: a cell, a column, a capture, a host or global
    variable (strings are not counted objects, so per reference is the only count a store can keep; it is also what
    bounds the heap: two references to equal strings may be two copies);
  - each **immortal object that holds data** (a frozen copy for Java, M6 F8) once per reference to it held by the
    state, as a string is, by its deep size, computed once, the first time it is needed (VS3; step 5 amendment 2,
    step 6 amendment 1);
  - each installation's cells and constants, which are fixed per installation.

  Between calls the size is a function of the state: two VMs with the same state have the same size, whatever led
  to it. It bounds the save (a save writes each object once and each string content once, and no encoding exceeds the
  model, design 5.13.3), so a mod cannot grow the save file without bound (brief). With AL1 it bounds the live heap of
  the state: a storage's columns and kept scratch take at most `max(256, (4 × length + 8) × row) + 3 × (16 + 8 ×
  cap(length))` bytes for `H + length × row` of size, about 5 times the size for a list of ten-scalar structs and at
  most about 52 for a sorted list of `bool`. A running call holds more (string locals and temporaries, the arena, the
  pin stack), bounded by its allocation budget and by depth (AL4).

### 7.2 Accounting

- **VS2. Every place that stores data, with its add and its subtract.** The meter's `size` changes where the data
  changes, in runtime code reached through AL6's field or, for stores generated code makes inline today, through a
  metered call. The table is the list VS5's invariant holds the accounting to; a place that is not in it is a bug the
  oracle finds.

  | Place | Added | Subtracted |
  |-------|-------|------------|
  | an installation's cells (`I32Cell`, `F32Cell`, `BoolCell`, `StringCell`, `ReferenceCell`) and constants | their widths, as the installation registers it (`VmRuntime.install`), taken back if it fails; constants (empty storages, capture-free values) count 0 and the walk skips them (step 4 amendment 6) | when a reload removes the module: by the walk (VS5) |
  | `StringCell` (a non-null `string` variable or field) | the new string's `48 + 2n`, by `Meter.setString(cell, value)`, which metered code calls instead of the inline `set` | the old string's, in the same call |
  | `ReferenceCell` whose value may count in the size (any type but a subscription handle's: a string, or a collection or function value that may be a frozen copy a Java callback kept or a restore loaded) | what the new value's reference counts (`Meter.referenceBytes`: a string's size, a frozen copy's deep size), by `Meter.setReference(cell, value, meter)`, which metered code calls when the cell's type may hold either (step 6 amendment 1) | the old value's, in the same call |
  | `ReferenceCell` holding a mortal counted object (collection, function value) | nothing: the object counts from its creation to its release, wherever it is held | — |
  | `ReferenceCell` holding a `Subscription` handle, a Java object or an opaque value | nothing beyond the cell's width: a handle's subscription counts while it is active (below), a Java object is the host's | — |
  | a column of strings, or of a type that can hold a string (`string?`, sum payloads), in a list, an array or a map (keys and values) | the new string's size, by `ColumnStorage.storeReference` or `MapStorage.storeReference` (the column, the index, the value and the storage) at every store generated code makes into a published element; the strings generated code writes into a new slot (`add`, `insert`, `put`, a literal) are counted with the slot, by the metered twin that publishes it, and those `filled` copies by `fill` (step 4 amendments 2, 4) | the old string's, in the same call; for an element removed (`removeAt`, `swapRemove`, `removeLast`, map `remove`, `removeWhere`, `clear`), by the metered removal, which reads the element's strings before neutralising them |
  | a storage's own size (`H + length × row`) | at creation and copy, and `row` per element added; a runtime operation that copies elements (a copy, `addAll`, a join, `filled` with a string) adds the strings it copies | `row` per element removed, and the rest when its holders reach 0, in the release walk (`Counted.releaseContents`), with the strings its columns hold |
  | a function value (`96 + 8 × slots`, plus its string captures) | at `FunctionSlot.newValue` and at a heap copy of a scoped value (with the strings it copies); each string capture by the metered twin of the capture store, `FunctionValue.initReferenceMetered` (step 4 amendment 3) | in the release walk, with its string captures; every value with captures is mortal in a metered VM (VS3) |
  | a frozen copy (immortal, holding data) | its deep size per reference the state holds, as a string's size: by the stores above into a cell, a column or a capture (`Meter.referenceBytes`), with a storage's or a function value's own bytes when it is created or copied (`sizeBytes`), and per reference `fill` copies; protections and locals count nothing (step 6 amendment 1) | its deep size, when the store replaces it, the removal drops it, or the release walk subtracts its holder's bytes |
  | an installation constant (a capture-free value, an empty storage) | nothing per reference: counted with the installation's constants | — |
  | a subscription | 56 at `subscribe`, from the registry's meter, before anything is allocated, and taken back if the handler's heap copy traps; declared handlers count 0, as installation constants (step 5 amendment 3) | 56 at `cancel`, and at the rollback of a transaction that created it (TX4); a failed installation's, when its retirement cancels them |
  | a host variable or a global variable written by the host (`GlobalVariable` and host variable setters) | the difference of the writable host variables' bytes before and after the write (`VmRuntime.hostVariableBytes`; step 4 amendment 8) | in the same difference |
  | opted-in host arrays, the generator | nothing: their size is fixed and the host's | — |
  | locals, temporaries, return registers, the pin stack, the arena (scoped values and their captures) | nothing: not state; a mortal counted object they hold counts as above | — |
  | a failed installation, a reload (committed or rolled back), a restore, a recount after dirty counts | the size is recomputed by the walk (VS5) after it, since these replace or drop whole sets of cells outside any accounted path | — |
  | a transaction's rollback | the counter is set back to the value recorded at the start (TX4) | — |

  A value comes into the state only through these stores, wherever it was made (a string a host function returns, the
  frozen captures of a callback Java kept and calls later): it is counted when it is stored, by the same code.
- **VS3. Mortality and immortal objects.** A value that is never freed would be added and never subtracted, so a
  metered VM keeps immortal only what is fixed or frozen:
  - `FunctionSlot.holdersOfNewValue` returns 1 for every value with captures in a metered VM (today, a value without
    counted captures is immortal, F3), so its captures are subtracted when it dies. Mortality is not state: a save
    writes the same bytes, and a restore makes values of its own VM's mortality. The cost is a counter update per
    retain and release of such values in metered engines, and a frozen copy when one is passed to Java;
  - capture-free values and empty storages are installation constants, counted with the installation;
  - frozen copies count per reference by deep size (VS2); they never change, so their deep size is computed once;
  - a storage saturated by retains (R7) needs 2^31 − 1 references, at least 16 GiB of reference columns in the size,
    so in a metered VM it can only happen with a `maxVmSize` over 16 GiB; it then stays counted once and is never
    subtracted, which overcounts and is the only case VS5's invariant allows (the counter may exceed the walk only by
    saturated storages, which no test can reach).
- **VS4. Checked where it grows.** Every increase is checked before the change: if `size + increase > maxVmSize`,
  the operation traps with `vm size exceeded` and changes nothing (section 9). So the VM's live data never exceeds
  the cap, not even within a call; the trap point is exact, deterministic, and survives a save and a restore, since
  between calls the size is a function of the state (VS1, M7 D2). A call whose temporaries would cross the cap traps,
  even if the call would end below it: the cap is on live data at every moment, which is what bounds the heap.
- **VS5. The walk, and the invariant that catches a missed place.** The recount's walk (`VmCounts`), which starts from
  `VmRoots` (TX4), accumulates the size in the same pass, adding VS1's model for everything it reaches: each mortal
  counted object once, each string per reference, each frozen copy per reference, the installations' fixed parts, the
  active subscriptions. It is how a restore, a reload, a failed installation and a recount set the size, and how an
  unmetered VM answers `Vm.size()`. **`VmInvariants.check` gains "the counter equals the walk"** for metered VMs,
  between calls (no call holds a temporary then). The tests check it at chosen points: after every call and every
  section of the suite's files run metered (16.2), after every injected trap of the sweep, after every transaction's
  commit and rollback, after every reload, restore and failed installation, and in `VmSizeOracleTest`, whose files
  exercise every row of VS2 (`string?` variables, sum-type string payloads, strings in map keys and values, lambdas
  capturing strings and scalars created in a loop, frozen captures stored by a callback, subscriptions created and
  cancelled, failed installations).
- **VS6. Why accounted, not measured.** A measurement with the save's writer at the end of a call, under a trigger,
  cannot tell garbage from state: either it misses growth between measurements (the cap only reports, and the state
  keeps growing) or it re-measures in proportion to every byte charged, garbage included (2 ns per byte of state at
  M7's save speed, so a garbage-heavy mod near the cap slows every module). Accounting costs nothing on reads, a field
  update on the operations that already allocate or free, and a call per string store; it needs no trigger, no slack,
  no saved counter and no attribution history. Its weak point is completeness, which VS2's table and VS5's invariant
  address.
- **VS7. The cost** is measured by the reruns of `ListBenchmark`, `MapBenchmark` (string keys), `CopyOnWriteBenchmark`,
  `LambdaBenchmark` and `RecordBoundaryBenchmark` (17.2); string stores are the only inline paths that change.

## 8. Trap reporting

- **TR1. New kinds.** `TrapKind` gains, with their descriptions (language 15): `EXECUTION_BUDGET_EXCEEDED`
  (`execution budget exceeded`), `ALLOCATION_BUDGET_EXCEEDED` (`allocation budget exceeded`), `STRING_TOO_LARGE`
  (`string too large`), `VM_SIZE_EXCEEDED` (`vm size exceeded`), `TOO_MANY_SUBSCRIPTIONS` (`too many subscriptions`) and
  `MODULE_DISABLED` (`module disabled`). `CALL_DEPTH_EXCEEDED` and `COLLECTION_TOO_LARGE` keep theirs. The message
  appends the configured value (`execution budget exceeded (limit 5000000 steps)`).
- **TR2. The module is the running code's.** Every limit trap names, in `moduleName()`, the module of the script frame
  it is reported in, as every other trap does (language 15, M6: "follows the code"): the innermost script frame when the
  limit was hit, except for a trap that `enter` raises, which is reported in its caller's frame (TR4). Every limit is
  checked at a point of the running code (a charge, an `enter`, a growth), so there is always such a frame, and no
  attribution depends on history. A budget is spent by the whole call, so the reported frame may be an innocent library
  a greedy caller called: **`ScriptTrap.budgetOwner()`** (`Optional<String>`) reports, for execution-budget,
  allocation-budget and VM-size traps, the
  module the share was granted to (MT2): the module of the function the outermost host entry called or the module of the
  handler's function for a host raise (ED1), when it differs from `moduleName()`; it is empty otherwise, for the
  listener's share (ED6, the host's), and for every other trap. Fault counts follow the module of the handler the trap
  left, then `budgetOwner()`, then `moduleName()` (FI1), so a caller looping into a library is counted, not the library.
  `budgetOwner()` names who was granted the budget, not always who spent it: any module that subscribes to an event M
  raises spends M's share (ED5), so for a trap leaving a script raise or an initialiser, `budgetOwner()` may name an
  innocent raiser, and `moduleName()` names the module that was running when the budget ran out. A host policy reads
  both, and, for a handler's trap, `subscriber()` (TR5).
- **TR3. `ScriptTrap.limit()`** (`OptionalLong`) returns the configured value of the limit hit; empty for traps no
  limit raised (data traps, the `StackOverflowError` fallback).
- **TR4. Line of an entry trap.** `enter` is the callee's first instruction, so its frame's line would be the
  function's header. A trap that `enter` raises (steps or depth) omits that frame when a script frame lies below it,
  so it is reported at the call, where today's fallback reports it and where the existing expectations put it
  (`traps/runawayRecursion.script`, `functions/lambdas/recursionDepth.script` line 4,
  `functions/values/recursionThroughValue.script`, `events/dispatch/recursiveRaise.script` at the `raise`,
  `collections/text/deepData.script`, `collections/equality/deepRecursiveData.script`; the plan checks the six), and
  `moduleName()` is that frame's. With no script frame below (a host entry calling the function), the callee's frame
  stays, at the line of its first statement, which the entry marks (plan amendment 1.9). `ScriptStacks` knows such
  traps by a `Meter.enter` frame above the first script frame, which also covers a stack overflow in `enter`.
- **TR5. What a handler's trap carries.** `ScriptTrap.subscriber()` (`Optional<String>`) names, for a trap a handler
  threw in a dispatch, the module that owns the subscription (language 12.3), which may differ from the module of the
  handler's function (ED1); it is empty for every other trap. `ScriptTrap.omittedTraps()` (`int`), on the trap a
  dispatch throws at its end, counts the handler traps of that dispatch that were reported but not kept as suppressed
  exceptions beyond the first 63 (ED4); 0 otherwise.

## 9. State after a trap

A trap ends the call; the brief asks that the VM stay valid and usable, with the writes made before it kept. Every
place where a limit can trap, and why nothing is half-done (an unmetered engine charges nothing, so of these only the
traps it has today remain):

| Place | How it stays consistent |
|-------|------------------------|
| `enter` (steps, depth) | the method's first instruction: the frame holds nothing yet; an ordinary trap, so every frame it crosses runs its cleanup handler and counts stay exact (CD5) |
| a heavy branch's charge, a chunk charge of a loop | before the branch's or the chunk's first instruction, and before a collection loop pins its collection |
| a runtime operation (storage, map index rebuild, string, registry, copy, sort) | every charge (steps, allocation, size, caps) comes first, before any write (AL2, VS4) |
| an operation that runs script code midway (`removeWhere`, `sortBy`, equality of data with function values, map operations calling operator definitions) | as for any trap of that code today (M5, M6): marks and scratch reset, the collection left as the language defines |
| a store of a multi-scalar value into a place | the value is computed before the place is resolved and written (language 7); no charge sits between the writes of one store, which the metering audit checks |
| a string store into a cell or a column | `Meter.setString`, `setReference` and the `storeReference` of `ColumnStorage` and `MapStorage` check before the write (VS2); a store of several scalars that may hold strings, into cells or into the columns of one element, checks the change of the whole store once, with `Meter.change`, before its first write (step 5 amendment 1) |
| `subscribe`, `cancel` | charged before the array copy; the registry array is swapped in one write |
| a handler that traps during a dispatch | charged before it is reported (ED4); the dispatcher unwinds the pin stack and restores the meter's depth it recorded before the handler (ED7); its share goes on, or the module's remaining handlers are skipped (ED1, ED4) |
| the pin stack, loans, return registers, the meter's depth | the host entry unwinds to its recorded depth (existing `abandon`), and restores the meter's depth it recorded (CD4) |
| a module initialiser | the installation fails, as for any trap; the size is recomputed (VS2) |
| a transaction | rolled back (10) |
| `StackOverflowError` (fallback) or `OutOfMemoryError` | counts marked dirty and recounted at the next outermost entry (existing); the recount recomputes the VM size (VS5) |

16.2's sweep injects a trap at every charge site the suite reaches and checks every row.

## 10. Transactional calls

### 10.1 Semantics

- **TX1. API.** `vm.transaction(Runnable action)` runs `action`, whose calls into the VM (entry points, snippets,
  raises, handles) form one call (MT2) under the VM's limits. If the action returns, the transaction **commits**:
  every write stays. If any throwable leaves it (a trap, the host's own exception, an `Error`), the transaction
  **rolls back** the VM's state to what it was when the transaction began, then rethrows. The brief's "a call or
  snippet" is the one-call case, `vm.transaction(() -> f.call(x))`; a host that wants other limits for it sets them
  first (`setLimits`). Transactions exist in both modes; in an unmetered VM the action has no limits.
- **TX2. Top level only.** `transaction` during a call, another transaction, a save, a restore or a reload throws
  `IllegalStateException` (the check of `save`, M7 SP1). Inside the action, `load`, `install`, `reload`, `restore`,
  `save`, `setLimits` (AL7) and definitions throw `IllegalStateException`: definitions are locked as in a restore's
  later phases (`setDefinitionsLocked`, M7 SP3), and a save of a half-done transaction would save a state that may
  never exist.
- **TX3. What is undone:** everything the save writes, which is the VM's state: module, global and writable host
  variables and everything reachable from them, the event registries and their subscriptions, the generator, and the
  contents of the **host arrays the host opted into saving** (M7: they are VM state). Those arrays are restored whole,
  so a write the host itself made to one inside the action (from a host function, or from the action between calls)
  is undone too: they are the VM's state, whoever wrote them. **Not undone**, because they are not the VM's state: the
  elements of host arrays not opted into saving, fields and objects of Java, what host functions did otherwise,
  printed output, budgets spent, fault counts, and a disable or enable done meanwhile. The brief says "its writes are
  undone"; the plan of record (design 5.6) excluded "writes made by Java code"; scripts' writes to Java fields and to
  unsaved host arrays are a departure (19) and question 22.1. A host that needs its own effects undone catches the
  rethrown throwable and undoes them itself: the rollback has happened when `transaction` throws, so no new mechanism
  is needed.

### 10.2 Mechanism: the transaction holds every root

- **TX4. Roots.** One enumeration, `VmRoots`, lists the roots of the VM's state for the save walk, the recount, the
  size's walk (VS5) and transactions, so that they cannot disagree (where they are separate lists today, the plan
  merges them): every module cell, every global variable cell, every writable host variable cell, every registry and
  each of its subscriptions, the generator, and the opted-in host arrays.
- **Start.** The transaction records each root's value: each cell's value, each registry's entries and counters, each
  subscription's one mutable field (`value`, which `cancel` clears; its `registry` is final), the generator's
  state, a copy of each opted-in host array, and, in a metered VM, the VM size. It then **retains** every counted
  object a root references directly: each cell's storage or function value, each subscription's function value.
  Cost: O(roots) plus the host arrays' copy (265 ns for 200 cells; 10.3 µs per 200 KB of host arrays, 17.1), the
  host's call: not charged to any budget (4.3), so it cannot trap.
- **Rollback**, in this order:
  1. Write each recorded cell back, releasing what the cell holds now (the transaction's retain becomes the cell's).
  2. For each registry, **release the function value of every subscription in its current entries that is not in the
     recorded ones** (subscriptions the action created and did not cancel), and clear their `value` as `cancel` does
     (`withdraw(true)`, a counted write, AL7), so that a handle a frozen callback kept cancels nothing later; reinstate
     the recorded handlers (`Subscription.reinstateHandler`), then the recorded entries and counters
     (`EventRegistry.reinstate`, as a reload's rollback does: a function value that `cancel` released during the action
     gets the transaction's retain back with its subscription). Clearing and reinstating `value` keep the modules'
     subscription counts (AL7), so an action that subscribed up to the cap and was rolled back leaves each count as it
     was.
  3. Restore the generator and the host arrays' contents; release the retains of the roots not written back.
  4. Objects only the action created have lost their holders, including those its subscriptions held (step 2), and are
     freed by the release walk.
  5. Counts are exact after an ordinary trap (CD5) or a host exception thrown between calls; only a throwable that
     crossed script frames without their cleanup (a `StackOverflowError`, an `OutOfMemoryError`) leaves them dirty,
     and then the rollback recounts (`VmCounts.recount`), which also recomputes the size. Otherwise a metered VM's size
     is set back to the recorded value: the state is the one at the start, and the size is a function of the state.

  So a rollback is O(roots) plus what the action created, not whole-VM work.
- **Commit.** Releases the retains: an object the action replaced is freed as usual. O(roots).
- **TX5. Why it is sound.** Let G be the objects reachable from the roots when the transaction starts. Claim: no
  object of G is changed in place during the transaction, so writing the roots back restores the state.
  1. Every counted object is changed in place only by copy-on-write code, which changes it in place only when the
     reference it was reached through is its only holder (design 4.3); otherwise it copies it first.
  2. Each object of G directly referenced by a root has at least two holders: the root and the transaction, whose
     retain lasts until the end. So it is never freed, and no reference a script reaches it through is its only
     holder: it is never changed in place.
  3. Each other object X of G has a holder P in G (its parent on a path from a root). By induction on the path's
     length, P is never changed in place nor freed, so P's reference to X lasts and X is never freed. A script
     reaching X through any other reference finds two holders; to change X through P's reference it must change P
     first, which copies P, and the copy is a second holder of X. So X is never changed in place either.
  4. The objects of the state that are not counted objects are the roots' own fields (recorded), subscriptions
     (recorded fields, and those the action created released and cleared), the generator (recorded) and host arrays
     (copied). Immortal objects never change.
  5. Counts made dirty by a throwable that skipped cleanup handlers are only ever too high (R8), which makes
     copy-on-write copy more, never less.
  6. After the rollback, every holder of an object of the state is a reference in the state: the action's
     subscriptions, the only holders the roots' write-back does not drop, are released in step 2. So the counts are the
     ones the state implies, and copies, charges and the size depend on the state alone again (design 4.3, EB5).

  Hence G is intact, and the rollback's writes restore every root, so the state is the one at the start, with its
  counts.
- **TX6. Zero cost when unused.** No generated code and no runtime path tests whether a transaction is running: its
  retains are ordinary holder counts, which copy-on-write tests already. The new code runs only in `transaction`
  itself and in the refusals of TX2, which test one flag of `HostEntryState`, on API calls that are not hot. The
  reruns of `CopyOnWriteBenchmark`, `ListBenchmark` and `MapBenchmark` confirm it (17.2).
- **TX7. Cost when used:** the start's O(roots) and host-array copies (O(host data) when the host opted arrays into
  saving: `TransactionBenchmark` measures it with a 200 KB host array, 17.2); one copy of each held collection the
  action changes (a plain call would change it in place): 10.3 µs and 200 KB for a 5,000-element list of a ten-scalar
  struct (17.1). In a metered VM the action's copies are charged (AL2), and what the action replaced stays alive until
  the commit, so stays in the VM size: a transactional call may trap on a budget or on the VM-size cap where the same
  plain call would not, never the reverse.
- **TX8. Interactions.** A handler's trap inside a transaction goes to the listener as usual and rolls back nothing
  unless the listener rethrows or the raise's trap leaves the action (12). A host raise made directly by the action
  grants a share per module (ED1, ED5), so a greedy module's exhaustion skips its own handlers and is a handler trap of
  that raise: it rolls back the host's tick only if the host lets it leave the action. Everything else the action calls
  shares the transaction's one share. A module disabled or enabled inside stays so after a rollback (host policy), and
  dispatch follows it, since it reads each module's state per handler (ED3). Traps of a rolled-back transaction are
  counted. If the rollback itself throws,
  the VM is marked unusable (`markFailed`, as a failed reload rollback is, M7 10.3).
- **TX9. Tests.** `TransactionTest` runs: a handler that stores its capture in a module variable while the script
  cancels the subscription, changes the variable and traps; a lambda capturing a pre-transaction collection subscribed
  inside the action, then a rollback, then an in-place change of that collection, which must not copy (its count is back
  to the state's); a module disabled and one enabled inside a rolled-back action, then a raise; an opted-in host array
  written by the host inside the action. And, without a rollback: an action that raises an event twice, where one module
  exhausts its share in the first raise, the other modules' handlers run in both and get fresh shares in the second, and
  the action, catching the raise's trap, commits; the same action letting it leave rolls back. After each rollback it
  checks the save bytes against those before the transaction, `VmInvariants.check` (counts equal to a recount, the size
  equal to the walk, subscription counts equal to the active entries). The sweep (16.2) does the same for every suite
  file and every injected trap.
- **TX10. Not added:** nested transactions and savepoints; undo of Java fields and unsaved host arrays (TX3).

## 11. Fault isolation

### 11.1 Fault counts

- **FI1. What counts.** Each `ScriptTrap` is counted **once**: a budget or VM-size trap that left a handler against
  the module of the handler's allowance (ED4; the innermost handler, for nested dispatches), else against
  `budgetOwner()` if present (TR2), else against `moduleName()`; when it first leaves script
  control: when it leaves a host entry at any nesting (a callback's trap that host code then catches still counts), or
  when the dispatcher's per-trap method receives a handler's trap (M6, ED4). A flag on the trap prevents counting it
  again at an outer entry or dispatcher. A budget trap of a script raise's handler is not a handler trap: the
  dispatcher rethrows it at once (ED5), and it is counted once, where it leaves the call. Handlers a dispatch skips
  (ED1, ED3, ED4) are not counted: their module was counted for the trap that made the dispatch skip them, or the host
  disabled it. Not counted:
  `MODULE_DISABLED` (the consequence of the host's decision), a trap that names no module, a JVM `Error` other than
  the `StackOverflowError` that becomes a trap (it is not a trap; the VM's response, dirty counts, is unchanged), and
  an exception of a record accessor or constructor in an adapter (M6 8).
- **FI2.** `vm.faultCount(String module)` returns the count, a `long`, since the VM was created. A reload keeps the
  counts of the modules it keeps; a module removed and added again starts at 0. A trap of a module whose installation
  then fails (its initialiser's, or one its initialiser caused in another module) is counted against the module it
  names if that module is installed; a module that does not exist has no count, and its trap reaches the host as the
  load's failure. An unknown module throws `IllegalArgumentException`. Counts are not saved (M7 19): they are a
  session's diagnostics. No reset and no listener (2).

### 11.2 Enable and disable

- **FI3. Mechanism.** `vm.disableModule(String)` cuts every way into the module's code with the targets that retire a
  failed installation's functions (design 5.12, M6 2.5), and records the targets it replaced: **every slot and call
  site through which code outside the module reaches the module's code** (design 5.8):
  - its **function slots**: every named function and lambda it defines, so every function value of it held anywhere
    (a Java callback, another module's cell, a subscription) calls a target that throws `module disabled`;
  - its **call sites**: those of its exported and published functions, and of the methods and operators of its
    exported types, which script calls, snippets and the host's `vm.function` handles and `vm.call` go through
    (`ModuleLinks`' call sites, and `HostCalls`' host call sites, which a reload retargets too);
  - the slots of the **operator definitions the runtime calls** for map keys and sorting, so that another module's
    map with keys of a type of the disabled module traps at the lookup;
  - the **dispatcher** skips its handlers (ED3).

  No wrapper tests a flag: the retargeted targets do the work and cost nothing while no module is disabled; the
  dispatcher reads each handler's disabled flags (ED3). `enableModule` restores the recorded targets. Both are
  idempotent and allowed between calls and during a call (from a listener or a host function); frames of the module
  already running finish. Retargeting deoptimises the callers, as a reload does; it is not a hot path.
  `isModuleEnabled` reads the module's state. Unknown modules throw `IllegalArgumentException`.
  `FaultIsolationTest` checks each kind of way in.
- **FI4. What a disabled module means:**

  | Use | While disabled |
  |-----|----------------|
  | a call of its function, method or operator from the host, another module, a snippet, a function value, a Java callback or the runtime | traps `module disabled` at the call, naming the disabled module |
  | its handlers, and handlers of other modules whose function is its (ED3) | skipped |
  | its variables | readable and writable by the host and by other modules through published paths: data is not code |
  | snippets in its scope | run (they are not its code); their calls of its functions trap |
  | save | saves its state; the flag is not saved |
  | restore | a restore goes into a VM where no module was ever installed (M7), so every module is enabled; the host sets that VM's limits before restoring |
  | reload of the module | refused with `IllegalStateException` ("enable the module before reloading it"), so the reload's retargeting needs no second set of recorded targets; reloading other modules keeps it disabled |
  | a transaction's rollback | does not re-enable it (TX8) |

- **FI5. Policy, not state.** Disabling is not a fault, not saved, and not part of the VM's determinism.

## 12. Event dispatch

The dispatch (M6 9.5) loops over a snapshot of the registry's entries, calling each handler between
`EventRegistry.activeValue`, `enter`, `trapped` (when it throws a trap) and `leave`, all runtime methods the bridge
already calls; with a listener set, a handler's trap goes to the listener and the dispatch goes on, and without one
the first trap is thrown when every handler ran (language 12.5). The entries are in dispatch order, by the
subscribing module's installation first (`Subscription.precedes`). Every rule below lives in those runtime methods;
where the rule needs the meter, a metered VM's methods do more. The bridge changes in one call, in both modes: its
last, `EventRegistry.finish(first)`, is static today, so nothing tells the runtime where a dispatch ends; it becomes
`registry.finish(first)`, an instance call (ED2). `activeValue` stays static and reaches per-VM state through the
entry's registry.

Two facts shape it. A dispatch is the only place where a trap does not end the call, and a trap is not cheap: building
it, filtering its stack, counting it, calling the listener and keeping it cost about 2 µs and 1.3 KB (measured on
today's dispatch, 17.1). And one module can own as many subscriptions as the VM size allows. So the dispatch is
bounded by construction, not only by charging: what one raise does that no budget covers is a constant per module.

- **ED1. A host raise gives each module one share** (metered engines). Every handler's function belongs to a module: a
  declared handler to its module, a subscribed value to the module of its function slot; a snippet can neither create
  a function value (E0294) nor subscribe (E0309). **Module indices** are dense and per VM, one per module, not per
  name: a module gets a fresh index when it is installed (a restore's modules at the start of phase 1, so that the
  slots and loaded subscriptions phase 1 builds carry them; the index table is bookkeeping, not state, and a refused
  restore leaves indices nothing holds), keeps it through reloads (renames included; a name a rename frees, or a
  removed module's, gets a fresh index if a module takes it later), and **no index is ever reused**. The reserved
  index `NONE` means "no module's code runs here":
  - a `FunctionSlot`'s index is its identity's module's, written where its identity is written (its constructor,
    `rebind`, and `reinstate`, which restores it with the identity and `retired`), and `NONE` once `retire` or
    `linkUnavailable` makes it trap (a failed installation's slots, a reload's retired slots, the slots a restore
    links unavailable, the new code of a rolled-back reload);
  - a global path's index lives in a holder, one per path, owned by its `GlobalEntry`, written where the entry's
    record (which names the publisher) is written (its constructor, `replaceRecord`), `NONE` when `retire` retires
    the entry, and restored by `GlobalEntry.reinstate`; the path's slot gets a reference to the holder in
    `VmRuntime.linkPathValue` (its three callers have the entry), since a restore builds path slots unlinked in phase
    1, before any entry exists;
  - a `Subscription` carries its owner's index (the owner is installed while the entry is active).

  A handler runs on the share, and takes the allowance, of its slot's index, or of its owner's when that is `NONE` (a
  retired slot's `function unavailable` trap, an unpublished path's call): the code that runs pays, and a module whose
  function was removed, or a module installed later under a name used before, is never charged for a handler that runs
  none of its code. So the dispatcher reads indices, never names. A raise from the host that begins a call, or that a
  transaction's action makes directly (ED5), runs each handler on the share of **the module of its function**: the code
  that runs is the code that pays, is blamed (`budgetOwner()`, TR2) and can be disabled (FI3 retargets that module's
  slots, ED3 skips its handlers). Each module's share is set afresh when the raise first reaches one of its handlers,
  and kept for this raise across the owners' runs, since a module's lambdas can be subscribed by several modules: a
  per-VM table indexed by module, cleared lazily by the raise's serial number, so raising allocates nothing. When a
  share is exhausted (execution or allocation budget, a handler's trap charge included, ED4), the dispatcher reports
  that trap once and skips every later handler on that share in this raise, without calling, reporting or counting them.
  So a greedy module cannot stop the others (brief), and subscribing a million handlers, or subscribing through K
  libraries, buys it no second share. Keying by the subscriber instead would pool every handler a library subscribes on
  its callers' behalf into the library's share, so that one caller's lambda would exhaust the share of the library and
  of its other callers and gain a budget of its own; keying by the pair of subscriber and function module would give a
  module one share per library it subscribes through (18). The cost of keying by the function: a module that subscribes
  another module's exported function makes that function run on its module's share (20); `ScriptTrap.subscriber()` names
  the subscriber of a handler's trap, so a host policy sees both. - **ED2. Who grants per-module shares.** In a metered
  VM, the dispatcher's runtime methods keep a per-VM stack of dispatch records, one per running dispatch, reused like
  the pin stack (it grows only at a new nesting high-water mark, bounded by depth): the shares in use, the traps kept
  and omitted. The host raise's `HostEntry` sets a per-VM flag, "grant shares"; the dispatch's first runtime call,
  `snapshot`, pushes its record and reads and clears the flag into it (the host entry clears it on exit too, for an
  event without handlers); its last, `finish`, pops it. Every runtime method of the dispatch that lets a throwable out
  of it pops the record first, and each record holds the nesting of host entries its dispatch began in, so that a host
  entry a throwable leaves pops the records of the dispatches begun inside it (host entries record nothing) and the top
  record is always the running dispatch's. A dispatch that did not find the flag set uses the current share (ED5): every
  script raise, a raise made by host code nested in a call (a host function, a callback, the listener), and every
  dispatch nested in a handler. So a handler that raises another event in a loop spends its own module's one share,
  whichever handlers run. `snapshot` charges the dispatch's 10 units of depth (CD2) before it pushes the record, so a
  depth trap there leaves no record; the record holds the depth after that charge, which `trapped` restores (ED7), and
  `finish` gives the 10 units back as it pops.
- **ED3. Disabled code is never called.** A per-VM array of disabled flags by module index is written only by
  `disableModule` and `enableModule` (a fresh index starts enabled, and a reload of a disabled module is refused). For
  each entry, `activeValue` reads the flag of the owner's index and, unless the slot's index is `NONE`, of the slot's,
  and skips the entry if either is set, without calling, reporting or counting it. So a module disabled before or during
  a dispatch (by the listener, or by a host function) loses its handlers from that moment, in every running and later
  dispatch: the state is read where it is used, with no copy of the entries to rebuild and no dispatch-time flag. The
  cost per entry, in both modes: the owner's index (a field of the entry), the slot's index (`value` → slot → index, or
  → holder → index for a path slot, after a type test), and two loads from the array. A `module disabled` trap thrown
  from inside a handler (an enabled handler calling a disabled module) is an ordinary handler trap: reported, not
  counted (FI1), and charged like any handler trap (ED4).
- **ED4. Handler traps are charged, and a dispatch allows 8 per module.** In every dispatch, both modes:
  - In a metered VM, `trapped` charges each handler trap **8,192 steps and 2,048 bytes** against the current share,
    before reporting it, kept or not: at 0.3 to 1 ns a step (EB1), 2.5 to 8 µs, at least the 2 to 3 µs measured to
    build, count and report one (17.1), and more than the 1.3 KB one keeps as a suppressed exception. 4.3 and AL4 list
    it.
  - **A trap is charged and counted toward an allowance once.** `trapped` records on the trap the VM whose dispatch
    first reported it ("reported by a dispatch of this VM"), in both modes, and charges the trap and counts it toward
    the allowance only if no dispatch of this VM reported it before, so a trap host code carries from another VM into
    a handler here is charged here once. FI1's "counted" flag is a different one: a trap can be counted as a
    fault where it leaves a nested host entry before any dispatch reports it, and a `module disabled` trap or a trap
    naming no module is never counted. A trap a dispatch already reported that reaches another dispatcher (through a
    raising handler or host code) is that handler's trap there, reported and kept, but neither charged nor counted
    toward the allowance again. Every route by which a trap object reaches a dispatcher, checked row by row by
    `TrapRoutesTest` in both modes:

    | Route to `trapped` | Charged (metered) | Toward an allowance | As a fault (FI1) |
    |--------------------|-------------------|---------------------|------------------|
    | a handler's own trap | once, here | once, the handler's module | once, here |
    | through a Java callback the handler gave Java, which rethrows it | once, here | once, here | once, where the callback's host entry abandoned |
    | through a host function that called back into the VM | once, here | once, here | once, at the nested entry |
    | a nested script raise without a listener, its first trap leaving through the raising handler | once, in the inner dispatch | once, inner; not outer | once, inner |
    | a nested host raise (host code in a handler raises), its first trap rethrown through that host code | once, inner | once, inner; not outer | once, inner |
    | `module disabled`, a handler calling a disabled module | once, here | once, here | never |
    | a trap naming no module | once, here | once, the handler's module | never |
    | a trap of another VM that host code rethrows into a handler | once, here (no dispatch of this VM reported it) | once, here | by FI1's flag, which the trap carries from the other VM: a host-mediated known limit |
    | a trap the listener lets out (it stops the dispatch, language 12.5) | only by an outer dispatcher, and only if no dispatch reported it | likewise | once, where it first left script control |
    | a budget trap of the share (ED5) | never: it is the exhaustion | the module's handlers end, as at its eighth trap | once, where it leaves |
    | a transaction's rollback | unreachable: a transaction starts only between calls (TX2), so its action's raise rethrows to the host | — | counted where it left (TX8) |

    The allowance is the one of the module whose share the handler runs on (ED1), whatever module the trap names.
  - Each dispatch has an **allowance of 8 handler traps per module**: the traps of handlers whose function is module
    X's are counted per module in the dispatch's record (ED2), a table indexed by module and cleared lazily by the
    dispatch's serial number. After X's eighth, the dispatch skips X's remaining handlers, without calling, reporting
    or counting them. Eight because a handler's trap is a bug: independent bugs in a few handlers of a module leave its
    other handlers running, while a module whose handlers trap eight times in one dispatch is failing as a whole, and
    the work and memory one more trap would cost are then refused, not only charged. A module's exhaustion (ED1) and
    a module disabled during the dispatch (ED3) end its handlers in this dispatch at once, as its eighth trap does. The
    allowance applies in unmetered engines too, where it is the only bound: their handlers are trusted in their own
    work, not in what their traps make the dispatcher build and keep.
  - Without a listener, the dispatch keeps the first trap and at most **63 later traps** as its suppressed
    exceptions; it counts the others in `ScriptTrap.omittedTraps()` of the first trap, which the host receives with it.
  - So "a trap in one handler must not prevent the remaining handlers from running" (brief) holds per module: the
    other modules' handlers always run, and a module's own remaining handlers run until its allowance or its share is
    spent. Language 12.5 changes accordingly (14, 19).
- **ED5. A script raise uses the current share.** A raise from a script, from host code nested in a call, or nested in a
  handler, is part of the share that raised it: its handlers spend that share, since a fresh one would let a script
  multiply its budget by raising in a loop. When a handler exhausts the share's execution or allocation budget (its own
  work, or the charge of a handler trap), the dispatcher **rethrows the budget trap at once**: it is not a handler trap,
  it does not go to the listener, and the later handlers do not run (each would trap at its `enter` on the exhausted
  budget and be counted against an innocent module). Before rethrowing it, the dispatcher adds the dispatch's first trap
  so far (with its suppressed traps) as a suppressed exception of the budget trap, so that no trap is silent (language
  12.5), within ED4's cap. The budget trap is counted once, where it leaves (FI1); a host raise's dispatcher that
  receives it from a handler of module X treats it as X's exhaustion (ED1). Every other trap of a handler is a handler
  trap: the later handlers run, within ED4's allowance, each from the depth and with the share the trapped one left
  (ED7). A host raise made directly by a transaction's action grants per-module shares as outside a transaction (ED2): a
  module's exhaustion is a handler trap of that raise, which rolls the transaction back only if it leaves the action
  (without a listener, the raise throws its first trap at its end, which the host may catch inside the action to keep
  the tick).
- **ED6. The listener has its own share.** The listener is host code; its calls into the VM are nested entries, which
  would otherwise spend the share of the module whose trap it is reporting, so that after an exhaustion its first call
  would trap and be counted against the callee (an innocent logging module), and a listener letting that trap through
  would stop the dispatch for every later module. Instead, the first listener call of an outermost call grants one
  share, shared by every listener call of that call; the dispatcher saves the current share before each listener call
  and restores it after. A trap of the listener's own VM calls is counted against the module it names, as for any
  nested entry; a listener that throws stops the dispatch, as the host asks (language 12.5).
- **ED7. Depth and pin stack per handler.** In a metered VM, the dispatch's record (ED2) holds the meter's depth at
  the dispatch's start, the pin stack's depth is recorded by `EventRegistry.enter` as today, and `trapped` restores
  both, for every dispatch: a handler that traps 50 frames deep leaves the
  depth where the dispatch found it, and the dispatch goes on from there. The dispatch's own depth (10 units, CD2) is
  charged once per raise; each handler's call is a metered entry of the bridge (EB3). So a trapped handler leaves the
  depth and its share exactly as an untrapped one would have, plus the trap's charge.
- **ED8. The scan.** A dispatch visits every entry of its registry's snapshot, including those it skips. A script raise
  charges `entries / 16` steps for it, before the first handler (4.3), so skipped entries cost their share. A host
  raise's own scan is the host's call, not charged: O(entries), at most `maxSubscriptions` per module (AL7, which holds
  at every moment, restores included) plus the declared handlers, a few nanoseconds per skipped entry.

**The bound on one host raise**, metered, with `M` installed modules, the limits `B` (`executionBudget`), `A`
(`allocationBudget`) and `S` (`maxSubscriptions`), and `H` declared handlers of the event (fixed by the installed
code), one host raise does at most:

- script work of `(M + 1) × B` steps and `(M + 1) × A` bytes: one share per module whose functions run, and the
  listener's, never more however many handlers or subscriptions there are (ED1, ED6);
- `(M + 1) × (B / 8,192 + 1)` handler traps built and **first reported** (charged and counted toward an allowance):
  at most `B / 8,192` charged ones per share (8,192 steps and 2,048 bytes each, ED4) and one uncharged budget trap per
  share; in each dispatch, at most 8 first reports per module. A trap a nested dispatch already reported is reported
  again by each enclosing dispatch it crosses, at O(1) each and building nothing: without a listener such re-reports
  are kept up to the 64 or counted in `omittedTraps()`, and with one they are at most the first reports times the
  nesting depth;
- at most 64 traps kept by each dispatch, their bytes within the charged bytes plus one uncharged exhaustion trap per
  share, `(M + 1) × (A + 2,048)` bytes held when the raise ends;
- an uncharged scan of at most `M × S + H` entries of its registry (ED8), nested dispatches' scans being
  charged.

Every term is the host's: the modules it installs and the limits it sets. The bound relies on four invariants, each
checked: every trap reaching a dispatcher is charged and counted toward an allowance at most once (ED4's flag,
`TrapRoutesTest`); each module's subscription count equals its active subscriptions and never exceeds `S`, restored
state and rollbacks included (AL7, `VmInvariants`); shares and allowances are keyed by module indices that are never
reused, each slot's index being its identity's module's or `NONE` once retired, and each path holder's its publisher's
or `NONE` (ED1, `VmInvariants`); and the dispatch stack is empty between calls (ED2, `VmInvariants`). With the example
limits for untrusted mods (MT4: `B` = 5,000,000, `A` = 16 MiB, the default `S` = 65,536) and 20 modules, a raise runs at
most 105 M steps (30 to 105 ms of tight-loop code, EB1), builds at most 12,831 traps (about 30 ms) and scans at most 1.3
M entries (a few ms), against seconds and gigabytes for one module with a million trapping handlers today. In an
unmetered engine, handlers' own work is unbounded (trusted code, MS5); what their traps make the dispatcher do is at
most `8 × M` first reports and 64 kept traps per dispatch, plus the O(1) re-reports above.

## 13. Public API

All in `be.imgn.script`; nothing else in the public API changes.

```java
public record ResourceLimits(long executionBudget, long allocationBudget, int callDepth,
                             int maxCollectionLength, int maxStringLength, int maxSubscriptions,
                             long maxVmSize) {
    public static final long UNLIMITED = Long.MAX_VALUE;
    public static final ResourceLimits NONE;                          // MT4: an unmetered engine's only value
    public static final ResourceLimits DEFAULT;                       // MT4: a metered engine's default
    public ResourceLimits withExecutionBudget(long steps);           // one wither per component
    ...
}

Engine.Builder metering(boolean metering);                            // MS1; default false
Engine.Builder limits(ResourceLimits limits);                         // every new VM's limits; MT4, MS2
boolean Engine.metering();

// Vm
ResourceLimits limits();
void setLimits(ResourceLimits limits);                                // from the next call (MT5); the cap at once (AL7)
void transaction(Runnable action);                                    // 10
long size();                                                          // the VM size, VS1
long faultCount(String module);                                       // 11.1
void disableModule(String module);                                    // 11.2
void enableModule(String module);
boolean isModuleEnabled(String module);

// ScriptTrap
OptionalLong limit();                                                 // TR3
Optional<String> budgetOwner();                                       // TR2
Optional<String> subscriber();                                        // TR5
int omittedTraps();                                                   // TR5, ED4

// TrapKind: EXECUTION_BUDGET_EXCEEDED, ALLOCATION_BUDGET_EXCEEDED, STRING_TOO_LARGE, VM_SIZE_EXCEEDED,
// TOO_MANY_SUBSCRIPTIONS, MODULE_DISABLED
```

All `Vm` methods run on the VM's thread. `null` arguments throw `NullPointerException`, a non-positive component
`IllegalArgumentException`, a limit other than `NONE` on an unmetered engine `IllegalStateException` (MS2);
`setLimits` refuses a cap below a module's count, and is refused during a transaction's action, a reload or a restore,
and `restore` refuses a save whose module owns more subscriptions than the cap (AL7).
`transaction` rethrows the action's throwable unchanged after rolling back. Design 2 (public API) gets a section.

## 14. Changes to the language reference and diagnostics

- **Language 15 (runtime errors).** The trap table gains `module disabled`, and the rows announced for M8 lose their
  "(M8)" marks; a subsection "Limits" states that the limits exist in engines the host builds with metering (MS1),
  then the step, the chunked charge of loops (EB2), call depth in units (CD1), the VM size as live data checked where
  it grows (VS4), the line of an entry trap (TR4), and that trap points are deterministic (EB5).
- **Language 9 (collections)** states the capacity policy only as far as it is observable: not at all (capacities
  are not state); 9 and 6.5 (strings) state that the caps are the host's and default to the JVM's maximum.
- **Language 12 (events)** states that a host raise gives each module whose functions its handlers run one budget
  (ED1); that a handler exhausting a script raise's budget ends the raising call (ED5); and, in 12.5, that a module's
  remaining handlers in a dispatch are skipped after its eighth trap there, its exhaustion, or its disabling (ED4), and
  that without a listener the first trap carries at most 63 later ones and counts the rest (`omittedTraps()`), so
  "every handler ran" becomes "every handler of a module that did not fail as a whole ran". 12.3 states the cap on
  a module's subscriptions (AL7) and that a restore refuses a save with a module over it.
- **Design 5.13** (M7's chapter) states the restore's subscription check in phase 1 and the counts its switch adds
  (AL7), and its exception table (5.13.12) gains the row "a metered restore whose module owns more subscriptions than
  `maxSubscriptions` → `IllegalStateException`, the VM unchanged and usable"; `Vm.restore`'s `@throws
  IllegalStateException` says which of its cases leave the VM usable (phase 1's refusals) and which do not.
- **Compile time.** Compilation is the host's call, not a script's: its work is already bounded by the existing
  compile-time limits (E0105 nesting, E0259 type nesting, E0209 method size, `PatternBudget` for decision trees) and
  by the source's length. Snippets compiled from mod data (dialogue conditions) on the VM's thread are bounded the same
  way and by nothing else; a host that compiles untrusted snippets bounds their source length (known limit, 20).
- **Diagnostics.** No new compile-time error: weights are computed, saturating (EB3). E0209's estimate counts the
  metering code in a metered engine (4.2); `diagnostics.md` says so in E0209's entry.
- **Design chapters**, updated during implementation: 5.6 (traps, transactions as built), 5.7 (rewritten from this
  design), 5.12 (dispatch per module, disabled modules in dispatch), 4.2 and 4.3 (capacity policy, the metered map
  index, mortality in metered VMs), 2 (API), 6 (testing: the sweep, the audits, the invariants).

## 15. Interactions with milestones 9 and 10

- **M9, timing and inspection.** "Budget consumed per module and per entry point" is the meter's counters read at the
  VM-owned boundaries (design 5.8: call sites, slots, dispatcher, host entries), the difference attributed to the
  module running: M9 reads `stepsUsed()` (the share's budget less the counter) where it reads the clock. M8 adds no per-module
  accounting outside dispatch, so that M9 has nothing to reconcile. Inspection lists each module's fault count and
  enabled flag, and the VM's limits and size; disable and enable are natural change notifications. An unmetered
  engine has no step counter: M9 decides whether consumption per module needs a metered engine or a counter of its
  own. Snippets in a module's scope that call its private functions fold those functions' weights (EB3); a reload
  that changes them invalidates the snippets' compiled code, as it already does for their links (M7).
- **M10, coroutines.** A suspended coroutine's frames are VM state: their counted objects and strings are in the VM
  size like any (VS2), and copying frames to the heap at a suspension is an allocation point (AL2). A resume from the
  host is a host entry and begins a call; a resume from a script is part of its call; the resumed frames are counted
  from the resumer's depth (CD4), restored when the coroutine suspends or traps. **A suspension ends the chunk of
  every loop it leaves, and a resume starts a fresh one at 1** (EB2): chunk counters are not part of a coroutine's
  saved frame, so saves stay independent of the mode (MS6) and charges stay a function of the state (EB5). A
  transaction lists suspended coroutines among its roots through `VmRoots` (TX4), as the save does, so M10 adds them
  in one place for both. Resuming a coroutine of a disabled module traps `module disabled`.

## 16. Tests

**Both modes without doubling the build.** The suite runs unmetered, as today, so every existing expectation keeps
checking today's code; a file that needs metering says so (`// setup: metered`, implied by `// setup: limits`),
which the `limits/` directory and the limit tests do. The metered side is covered by:
- the sweep (16.2), whose first run of every suite file is in a metered engine without limits and checks the file's
  own expectations (output, traps, errors) and `VmInvariants` after every section: the whole suite runs metered once;
- the Java test classes whose subject behaves differently when metered, which take the mode as a parameter
  (`@ParameterizedClass` over `Metering.UNMETERED` and `Metering.METERED`, the latter with `ResourceLimits.DEFAULT`),
  through one test fixture that builds their engines: `HotReloadTest`, `ReloadRollbackTest`, `GlobalReloadTest`,
  `RestoreTest`, `SaveRoundTripTest`, `GoldenSaveTest`, `SchemaEvolutionTest`, `EventsTest`, `HostCallsTest`,
  `FunctionBindingTest`, `HostArrayTest`, `SnippetsTest`, `BackgroundCompilationTest`, `ConcurrentVmsTest` and
  `VmTest` (reload, restore, callbacks, dispatch, background installation and threading are what metering changes;
  `GoldenSaveTest` also checks that saves are the same bytes in both modes, MS6). Plan step 2 measures the time they
  add and reports it;
- the limit tests of 16.3, which run metered.

`SandboxAudit` rejects an unmetered class that references `Meter`, and `ScriptSuiteTest` checks the digest of every
unmetered class against milestone 7's, the event bridge excepted (MS2).

### 16.1 Script test directives

New directives in `script/src/test/scripts/README.md`, performed in order as the existing setup directives are:

| Directive | Meaning |
|-----------|---------|
| `// setup: metered` | the file runs in a metered engine (MS1) |
| `// setup: limits NAME=VALUE ...` | the host sets the VM's limits, components named as in `ResourceLimits` (`executionBudget=1000 callDepth=40`), the others unlimited, as in `NONE` (plan amendment 1.11); implies `metered`; `// setup: limits none` sets `NONE`; each applies from its position; the sweep performs it too (16.2) |
| `// expect trap: execution budget exceeded` | existing; for a limit trap the test also checks `limit()` |
| `// expect trap owner: NAME` | the trap's `budgetOwner()` is `NAME` (TR2) |
| `// setup: transactional` | every later snippet section runs in its own `vm.transaction` (modules cannot be loaded in one, TX2); when one traps, the VM must save the same bytes as before it and pass `VmInvariants` |
| `// setup: disable NAME`, `// setup: enable NAME` | before the next section |
| `// expect faults: NAME=N ...` | the fault counts at the end of the file |

### 16.2 The consistency sweep: a trap at every charge site

`LimitSweepTest`, a Java test over the suite in a metered engine, is the systematic check of section 9. It injects
limit traps through a test meter, a subclass of `Meter` that `RuntimeHooks` gives every VM created while the sweep is
installed on the thread (plan amendment 2.6), in the style of `RuntimeHooks`' error injection: **"trap with
limit L at the n-th charge of L"**, where a charge of the execution budget is any step charge, of the allocation
budget any byte charge, of call depth any `enter` or host entry that adds depth, and of the VM size any increase. The
injected trap comes from the real check (its condition is forced), so it unwinds exactly as a real one would. It
needs no cumulative amounts, so it works the same for depth and VM size, which go down as well as up.

1. **First run.** Each suite file that compiles runs once with `NONE` applied before it runs, then its own `// setup:
   limits` directives performed in order (the injection legs keep them too, so a site past the file's own trap is
   reported as not reached), checking its own expectations and
   `VmInvariants` (the size equal to the walk, VS5) after every section. The test meter tells the sweep of each charge
   of each limit before making it; the test records, for each
   **distinct charge site** (a class-file offset: an `enter`, a heavy branch, a loop chunk, a runtime method's call
   site, found with `StackWalker` and named without the hidden class's suffix; a host entry's depth has a fixed
   key), the ordinals of its first and last charge. Only this run walks the stack; the reruns count ordinals.
2. **Injected traps.** For each limit L, each distinct site and each of its first and last charges (so a repeated
   site is tested at its first execution and at a later one), it reruns the file in a fresh VM with the hook at that
   ordinal, and checks: a trap of limit L raised at that site; `VmInvariants.check`, exact counts (no recount needed)
   and the size equal to the walk; a save round trip (save, restore into a fresh VM, save again: same bytes); a
   host call into each module's first exported function without parameters runs with limits off and returns or traps
   with anything but a limit (`VmInvariants.probeFunctions`; a snippet cannot name modules). A rerun ignores a
   needless round-trip opt-out, since a trap injected early can leave an end state that round-trips. Files that expect a trap or a handler trap are included:
   the injected trap comes first, or the file's own trap does and the ordinal is reported as not reached. Dispatches
   that go on after a handler's trap (`events/`, `traps/`) are where ED4 and ED7 are checked.
3. **Transactional.** TX2 refuses loads inside a transaction, and most suite files do their work in module
   initialisers, so this leg installs a file's modules outside any transaction, then runs each later section (snippet
   sections, and the calls and raises they make) once more inside its own `vm.transaction` (a transaction's copies
   charge more, TX7, so it has its own sites and ordinals), and for each site of that run injects a trap at its first
   and last charge, and once more with the action throwing a host exception after the section ran. A file whose work
   is all in its initialisers has no transactional leg; `TransactionTest`'s seeded run covers rollback over every kind
   of state instead (plan refinement 6). After each rollback it checks that the VM
   saves exactly the bytes it saved before the transaction, `VmInvariants.check` (exact counts, the size equal to the
   walk, subscription counts equal to the active entries, TX4) and that the counts equal a recount's.

**Size.** The number of reruns is the number of distinct charge sites the suite executes, times two ordinals, times
four limits, times two (plain and transactional): bounded by the suite's code size, not by what it runs. The suite has
1,837 files and about 19,500 lines; counting a site per function (1,850 `fn`), loop (571) and a few runtime
operations per file, that is an estimate of 10,000 to 20,000 sites, so 160,000 to 320,000 reruns. A rerun installs a
VM and runs a small file: M7's `InstallBenchmark` installs ten modules in 921 µs, so a one-module file takes on the
order of 100 µs to 1 ms, which puts the sweep at 20 s to 6 min of CPU, parallel over the files on the test machine's
10 cores. Plan step 2 measured it (`benchmarks.md`): the budget and depth legs inject at 6,081 ordinals over the
whole suite, which, extrapolated to four limits and two legs, exceeds the 40 s the build gives the class. The default
build therefore reruns every site of the files under `limits/`, `transactions/`, `faults/`, `events/` and `traps/`, and
every eighth site of the others, chosen by limit, class, method and offset; `-Dlimits.sweep=full` reruns every site,
before each review round.

### 16.3 Java tests and oracles

- `MeterTest`: exactness over `Integer.MAX_VALUE` (EB4), chunk and up-front charges and their overcharge bound (EB2), heavy branches and
  their bound (EB3), depth restored on every exit.
- `ResourceLimitsTest`: validation, withers, defaults; `MeteringSwitchTest`: every limit refused by an unmetered
  engine, at `build()` and at `setLimits` (MS2).
- `MeteringAuditTest`: on every generated method of the suite, a metered method begins with `enter` and has `leave`
  before every return; every loop's back-edge is dominated by its chunk logic; every heavy branch begins with its
  charge; the weights recomputed from the class files cover the real code sizes and `max_locals + max_stack` (EB3,
  CD2); and an unmetered method is not on a cycle and not reachable indirectly. The event bridge's loop over a
  dispatch's entries is the one loop without chunk logic: its handlers' calls are metered entries and its scan is
  ED8's.
- `RuntimeChargeAuditTest`: every member of `CompilerRuntime` whose work or allocation depends on a length or on
  data (it reads one in a loop, or allocates an array of non-constant size, checked from its class file) is in the
  table of 4.3 and charges before it works; a new member that does neither fails the test.
- `AllocationBoundTest` (AL5) and `VmSizeOracleTest` (VS5).
- `MapLayoutTest`: random sequences of insertions and removals on a metered map, the index compared after each with
  the index a fresh build of the live keys in entry order makes (EB5).
- `DeterminismTest`: the steps, bytes and trap point of each suite file are the same in two runs, in a child JVM with
  `-Xint`, and when the file is saved, restored and continued between sections (M7 D2), maps with removals included.
- `TransactionTest` (TX9).
- `FaultIsolationTest`: counted once through nested entries and the dispatcher, not for `module disabled`; every row
  of FI4 and every way in of FI3; a handler skipped by its owner and by its function's module; a `module disabled` trap
  from inside a handler reported and charged; a host raise where one module exhausts its share (its other handlers
  skipped, one fault, the other modules' handlers run); a module that subscribes, through two library modules, lambdas
  of its own that loop, the libraries' own handlers running (ED1); a module whose ninth handler would trap (eight
  reported, the rest skipped, the other modules' handlers run) and a module disabled by the listener mid-dispatch (its
  later handlers neither called nor reported), in both modes (ED4, ED3); 100 trapping handlers of 20 modules without
  a listener (the first trap, 63 suppressed, `omittedTraps()` 36); a script raise in a loop inside a host raise's
  handler, trapping on that handler's module's one share, and a host raise made by a host function inside a handler,
  sharing it (ED2); a listener whose calls into a logging module run after a module's exhaustion without trapping,
  and a listener that loops in script code, exhausting its own share (ED6); a script raise whose handlers trap before
  one exhausts the share: the budget trap leaves with the earlier traps as its suppressed exception (ED5).
- `SubscriptionCapTest`: `subscribe` past `maxSubscriptions`, then after a `cancel`, after a reload of a module at the
  cap, after a rolled-back action that subscribed to the cap; `setLimits` below a module's count, and inside an
  action; a restore over the cap refused, the VM usable; a save at exactly the cap whose migration adds an initialiser
  that subscribes (its trap `too many subscriptions`); a restore under a higher cap followed by one host raise within
  12's bound; a rolled-back reload whose new initialiser subscribed through a library module, the library's count
  back to what it was; a failed installation with declared handlers and subscriptions, no count left behind (AL7).
- `ModuleIndexTest`: a removed function's handler, a name installed again after a restore dropped it, a rename then a
  new module under the old name, a refused restore then an installation, and a global path's publisher changing:
  each handler runs on the share ED1 names, and no index is given twice.
- `TrapRoutesTest`: each row of ED4's table, in both modes.
- `CallDepthStackTest`, in child JVMs with `-Xint`, on the platform the build runs on (x64 in CI, aarch64 here):
  first it measures each path of 5.1 at 512 KB and 1 MB, as `DepthProbe` does, and checks that CD2 charges each at
  least 1.25 times its measured bytes per level, and that the stack below the first script frame is under 128 KB.
  Then, on a 1 MB stack with the default limit, and on a 512 KB stack with CD1's rule (2,457 units), it recurses
  through every call path of CD2's table (direct, function value, named function value, another module's exported
  function, Java callback, host raise and script raise), with frames of 1 and of 60 locals, each ending in the counted
  trap, never the fallback. A failure names the path and the platform's measured bytes per level.
- Existing: `WarmUpCoverageTest` and `SandboxAuditTest` extended (4.5, MS2); `GoldenSaveTest` and `RestoreTest` in
  both modes (MS6); `ReloadRollbackTest`'s save-equality oracle.

### 16.4 Adversarial scripts

A suite directory `limits/`, one behaviour per file, with its limits set by `// setup: limits` and the trap expected
on its line. At least: an infinite `while`, with and without calls and collection reads; an infinite range loop
(`0..i32.max` nested); an early-exit search over a large list under a budget its work fits (charged at most twice its
work, EB2); a `match` over many kinds with heavy arms under a budget the taken arms fit (EB3); unbounded recursion,
mutual recursion across modules, through a function value, through a handler raising its own event, through a Java
callback, the budget not multiplied by re-entry; exponential recursion without loops; `List.filled` and
`Array.filled` of huge lengths in a loop under a step budget only; string doubling; list doubling; map growth with
colliding string keys; a map whose length crosses a power of two back and forth (EB5); `contains` with a crafted
needle; `sort` of a large list; copy storms; copies of a cleared large list and substrings kept in a list under an
allocation budget and a VM-size cap, each ending in the trap with the JVM heap within AL3's bound; growth over many
calls, each trapping at the cap (the size never exceeds it); a `string?` variable grown every call, and a lambda
capturing a string created every call, under a VM-size cap alone (VS2, VS3); a callback kept by Java that stores its
capture when called later; `subscribe` and `cancel` storms, ending at `maxSubscriptions` (AL7);
**`subscribeStorm.script`**: a module whose initialiser subscribes 65,536 handlers (`DEFAULT`'s cap) that each loop,
then host raises under a 5,000,000-step budget (`// setup: limits` applies after installation), each ending with one
fault for that module while the other modules' handlers run (ED1); **`trapStorm.script`**: the same with 65,536
handlers that each trap at once, with and without a listener, under the same budget: eight traps
reported per raise, the rest skipped, the raise within a few milliseconds and the heap within AL3's bound (ED4);
deep equality and text forms; an initialiser and a snippet that loop; a reload whose
initialiser loops (rolled back); a greedy handler of a host raise while the others run; a greedy handler of a script
raise (one fault, ED5). A Java test saves a VM whose module holds a million subscriptions under `NONE`; a restore into
a metered VM under `DEFAULT` is refused, and one into a VM whose `maxSubscriptions` is a million succeeds
(`attachAll` is linear), after which one host raise stays within section 12's bound with that `S`.

## 17. Benchmarks

### 17.1 The spikes behind this design

All under `/tmp/claude-1000/s/842572619934/scratchpad/m8-design/` (throwaway, not in the repository; plan step 2
commits `LimitsBenchmark` with the same shapes). Temurin 25 with default flags, on the machine of M2 to M7's
benchmarks (Linux container, aarch64, 10 cores, on an Apple silicon Mac), load average 0.9 to 1.5 during the runs.

- **Generated code** (4.4, 6): `spike.patch`, a `diff -ruN` against this worktree at the design's base. To re-run:
  `cp -r` the worktree to `spike-tree/`, `patch -p1 < ../spike.patch` inside it, `./mvnw -B -o -q -Pfast package`,
  then `runbench.sh` (variants 0, a, b, c and the local counter: `bench-all.txt`), `runbench2.sh` (controls, the
  boxed meter, chunk sizes, the capacity policy and per-element accounting: `bench-r2.txt`) and `runbench3.sh` (the
  null test of MT6: `bench-r3.txt`). The patch is crude on purpose: system properties select the variant
  (`m8.variant`, `m8.local`, `m8.box`, `m8.firstChunk`, `m8.cap`, `m8.acct`, `m8.nulltest`, `m8.metered`), and it
  breaks the suite's register-discipline oracle and the fallback's trap lines, which the real implementation does not.
- **Why a field update in a loop cost ×7** (`jmh/src4/spike4/Why.java`, hand-written, 1,000 iterations, ns/op):
  plain 295; a read-modify-write and test of a field of a constant meter 2,131 (the same with the slow path out of
  line, or subtracting then testing: 2,193 and 2,169); reading it only 294; writing it only 296; the same
  read-modify-write through a non-constant reference 689 ± 43%; of a static field 320. So it is neither the slow
  path's shape nor the write itself, but the loop-carried read-modify-write through memory; generated code (4.4) shows
  the same on calls, and EB2 keeps it out of loops.
- **Stack depth** (5.1): `depth/DepthProbe.java`, run with `java -Xint` on the spike's jars; `depth/results.txt`.
- **Transactions** (`jmh/snapshot.log`): record 200 cells, 20 of them collections, retain and release them: 265 ± 5
  ns, 0 B/op; copy ten `int[5,000]` columns: 10.3 ± 0.9 µs, 200 KB/op.
- **Capacity policy** (6.1, `bench-r2.txt`, ns/op, today's policy against AL1's): `CopyOnWrite.script` 13.8 against
  18.5 ± 82% (14.2 ± 5% in the run with accounting); `List.scriptAddStructs` 44,451 against 44,738;
  `List.scriptSwapRemove` 42,615 against 43,110; `RemoveWhere.scriptInlined` 64,941 against 65,346;
  `Sort.scriptSortBy` 1,885,807 against 1,828,273; `Sort.scriptSortInts` 676,842 against 656,592; a copy of a
  1,000-element list then one `add` (`scriptDetachAdd`) 579 against 262 (the copy no longer copies the capacity then
  grows); `clear` then 100 `add`s of an `i32` list (`scriptClearRefill`) 34 against 352, the regrowth AL1 costs a
  list refilled every frame.
- **Per-element accounting** (VS2, AL2: two counters updated per `add` through the meter): with AL1,
  `List.scriptAddStructs` 44,738 against 50,320 (0.56 ns per `add`), `List.scriptSwapRemove` 43,110 against 46,043.
- **One entry point with a null test** (MT6, `bench-r3.txt`): the per-element operations of `ColumnStorage`
  (`appendSlot`, `removeAt`, `swapRemove`, `removeLast`) and `MapStorage.appendEntry` test a final field of the shape
  that is `null` in an unmetered VM, against today's code, two runs of each, alternated, ns/op: `List.scriptSwapRemove`
  44,819 ± 2,515 and 44,354 ± 3,396 today, 46,946 ± 1,082 and 46,713 ± 1,881 with the null test (+5%), 48,227 ± 3,768
  with the meter set and accounting; `List.scriptAddStructs` 56,624 and 48,803 today against 56,087 and 54,548 (± up to
  26%: no conclusion); `Map.scriptInsert` 9,625 and 7,994 against 8,999 and 9,699 (± up to 20%); the lookups, which the
  test does not touch, varied by up to 7% between runs. So twins for per-element operations, and the null test only next
  to an allocation (MT6).

### 17.2 What the milestone measures

`script-benchmarks` gains `LimitsBenchmark` (the spike's shapes, `fib`, cross-module calls, both `while` shapes, the
search, a `match` with heavy arms, a clear-and-refill) and `TransactionBenchmark`, measured with M7's command and
noise rule (every pair wider than 5% reruns with `-f 5`), against `main`'s jars (milestone 7) in the same session, in
each mode. `RealisticState` gains an opted-in host array of 200 KB, so that every transaction benchmark pays its copy.
Every threshold below fails the milestone when it is exceeded after the rerun; a "target" is what plan step 2 aims
for, recorded with the ratio reached.

**Unmetered** (the default engine): the guarantee is byte-identical classes (MS2); the benchmarks check the runtime's
null tests (MT6): the geometric mean of every existing benchmark's ratio to milestone 7 **≤ 1.02**, and no single
benchmark above 1.05.

**Metered**, with every limit unlimited (a limited budget runs the same code), against milestone 7:

| Benchmark | Threshold | Basis |
|-----------|-----------|-------|
| `Module.scriptLocalCall`, `SpikeLimits`-style helper loops, `Vector.scriptCallSmall`, `Match.script*` | ≤ 1.10 of `main` | spike 1.03 to 1.10; heavy branches only where 4 steps follow |
| `Vector.scriptCallLarge`, `Vector.scriptLoop`, `Spring`, `StructArray.scriptNbody`, `scriptSum`, `scriptScale`, range loops | ≤ 1.05 | spike 0.94 to 1.04 |
| `StructArray.scriptUpdate`, `scriptIndexed`, `scriptSmallLoops` | ≤ 1.65; target 1.10 (4.4) | spike 1.45 to 1.64 |
| `while` over locals; `while` reading a list | ≤ 1.05; ≤ 2.3, target 1.5 | spike 1.02; 2.18 |
| `fib`, cross-module calls in a loop, `FunctionValue`, `CallOverhead`, `Event` | ≤ 2.5 ns per metered call executed (the benchmark's calls counted) | spike 1.5 to 2.1 ns |
| `Lambda` | ≤ 1.30 | spike 1.17; values with captures mortal (VS3) |
| `List`, `Map` (string keys included), `Sort`, `RemoveWhere`, `CopyOnWrite`, `WideStruct` | ≤ 1.20 of `main` | spike: 0.56 ns per `add` (`scriptAddStructs` 1.13), capacity policy within noise; string-key accounting measured first in plan step 4 |
| clear-and-refill | ≤ 12 × `main` | spike × 10.4 (34 against 352 ns) |
| `TransactionBenchmark.empty`, on the realistic state, both modes | ≤ 25 µs; ≤ 2 µs without the host array | spike 0.27 µs for 200 cells plus 10.3 µs per 200 KB |
| `TransactionBenchmark.oneListChanged` (5,000 entities) | ≤ 2 × `empty` + 21 µs | spike 10.3 µs per copy |
| `TransactionBenchmark.rollback`: one cell written, then a trap; clean counts | ≤ 2 × `empty` | TX4: O(roots) |

Allocation: 0 B/op on every path that allocated nothing before, in both modes (`-prof gc`), except transactions,
whose host-array copy is their cost.

**Steady-state regression of a metered engine, stated** (measured by plan step 2, `benchmarks.md`). Calls of
module-private non-recursive functions, range and collection loops that cannot leave early (charged up front) and the
vector and struct-array loops that vectorise pay at most 5%; `while` loops over locals about 14%. Every call of a
recursive, exported or indirectly called function pays up to 2.4 ns (`fib` ×2.7, a loop of cross-module calls ×1.11);
a `while` loop reading a list ×1.43; `add` 0.56 ns; a list over 256 bytes cleared and refilled every frame regrows.
An unmetered engine pays none of it in its classes (MS2); its host entries test the meter for `null`, at most 0.3 ns
per entry (`JavaCallback` ×1.05).

## 18. Alternatives rejected

| Alternative | Why not |
|-------------|---------|
| Counters in `VmServices` (plan of record) | only printing units link it; a class of its own keeps the hot methods tiny and auditable (MT1) |
| Counters in static fields | state must live in the VM (brief) |
| Checks always compiled in, one mode | even folded, they cost about 2 ns per recursive, exported or indirect call and up to ×1.6 on some loops with every limit off, against "low per-call overhead" (MS4); question 22.2 |
| A switch per limit | every limit that needs hot-path code shares the meter and the metered code, and no limit's cost alone justifies its own mode (MS1); more modes would multiply the shapes to test |
| Metering by default | trusted games would pay MS4's costs for limits they leave off; the brief makes limits "off or generous by default for trusted code" |
| One runtime entry point per operation with a null test of the meter | measured: +5% on a removal-heavy loop when the test is in a per-element operation (17.1); kept only next to allocations (MT6) |
| Twin entry points for every runtime operation | doubles the runtime's surface, allowlist and warm-up probes where a null test next to an allocation costs nothing measurable (MT6) |
| Checks at every function entry (variant a) | measured ×2.8 to ×11.5 on call-heavy shapes (4.4) |
| Folding every branch into the entry weight | charges a call for branches it does not take, a hundredfold for a `match` over heavy arms (EB3) |
| A charge at the head of every branch | a meter update in branches whose work is too small to hide it; EB3 charges only branches over 4 steps |
| A per-iteration check on loops | ×6.8 on a `while` reading a list (4.4), and it loses vectorisation |
| A charge of the whole length at loop entry (plan of record) | overcharges an early exit without bound |
| A local step counter in call-free `while` loops, written back on exit | needs an allowlist of loop shapes, a write-back on every exit, a catch-all handler and a refund audit; the chunked iteration counter (EB2) gets the same speed with none of them |
| Depth as a hidden parameter of recursive methods (variant c) | measured: no gain (`fib` 48,493 ± 34% against 51,135), since the step update costs most; and it changes the calling convention of slots, function values and bridges (4.4) |
| Depth from the `StackOverflowError` alone | forbidden by the brief for metered engines; corrupts host code caught mid-frame |
| Depth counted per frame, unweighted | a frame of 300 locals would count as one of 3; weights keep the bound a bound on bytes (CD2) |
| VM size measured by the save's writer, under a trigger | either misses growth between measurements or re-measures in proportion to garbage; needs slack, a saved counter and attribution history (VS6) |
| VM size as the save's length | strings deduplicated by content let the heap grow while the save does not |
| Allocation in JVM bytes (`ThreadMXBean`) | not deterministic (AL2); kept as a test oracle (AL5) |
| Map probes charged as a constant | a crafted key set makes every probe sequence as long as the map, uncharged; EB5 keeps probes charged and makes their length a function of the keys |
| Excluding maps from determinism after a restore | the brief's determinism would not hold for any map that grew or had a removal; EB5's index rule costs a rebuild when the length crosses a power of two |
| Transactions by a logging variant of compiled code (design 5.6) | doubles the code shapes; the holds need no code (TX6) |
| Transactions by journaling every store | a check on every store, against "cost nothing when not used" |
| Transactions by a save and restore round trip | about 1.7 ms on the realistic state (M7's reload) |
| Disabling by a check at every function entry or host entry | a load and branch per call, where slots and call sites can be retargeted for nothing (FI3) |
| A budget per handler of a host raise | multiplied by subscribing in a loop: a million handlers with fresh budgets freeze a raise (ED1) |
| A configured budget per handler (`handlerBudget`) | ED1's budget per module meets the brief with no configuration |
| A share per subscribing module (the owner) | a library that subscribes on its callers' behalf pools them: one caller's greedy lambda exhausts the library's share and skips its other callers' handlers, and the blamed library is not the code that ran (ED1) |
| A share per pair of subscriber and function module | bounded only by budget × modules², with a scratch table per dispatch; a module gains one share per library it subscribes through (ED1) |
| Handler traps charged, every remaining handler still run | the charge alone bounds a host raise's traps by budget × modules / 8,192, which an unmetered engine does not have; the allowance bounds them by construction in both modes (ED4) |
| Every suppressed trap kept | 1.3 KB each: a million trapping handlers keep 1.3 GB until the raise ends (ED4) |
| The listener on the share of the module whose trap it reports | after an exhaustion, its first call into the VM traps and blames the callee (ED6) |
| A fault listener; per-module budgets outside dispatch | the counts and the event trap listener suffice; consumption per module is M9's (15) |

## 19. Departures from the plan of record and from the brief

| Promise | Where | Now | Why |
|---------|-------|-----|-----|
| "Design the checks to be cheap enough to leave on" | brief | the checks cost about 2 ns per recursive, exported or indirect call and up to ×1.6 on some loops (4.4); they are compiled in only by engines built with metering, off by default | MS4, question 22.2 |
| call depth "a counted limit ... never a JVM `StackOverflowError`" | brief | met by metered engines; the default, unmetered engine keeps today's fallback | MS5, question 22.2 |
| an engine switch, compiled in or out | design 5.7 | kept: one switch, `metering`, off by default; an unmetered engine refuses limits instead of ignoring them | MS1, MS2 |
| counters in the runtime services object | design 5.7 | a `Meter` linkage entry | MT1 |
| range and collection loops charged once at entry | design 5.7 (M5) | charged per chunk of doubling size | EB2: an early exit must not be overcharged |
| probe loops "charge likewise" | design 5.7 (M5) | the probes counted and charged as the lookup ends (step 6 amendment 4), over an index whose layout is a function of the keys in metered VMs | EB2, EB5 |
| a map's index sized from its capacity, removals leaving tombstones | design 4.2, M5 4.4 | unchanged in unmetered VMs; in metered VMs sized from the length, removals by backward shift | EB5 |
| a value without counted captures is immortal | design F3 (M6) | unchanged in unmetered VMs; in metered VMs every value with captures is mortal | VS3 |
| default depth "a few hundred frames" | design 5.7 | in a metered engine, 4,096 units of 128 bytes: 1,365 small frames called directly, fewer through function values or Java; unmetered, today's fallback | CD1, MS5, measured |
| `clear` keeps the capacity; copies keep the source's capacity | design 4.3, M5 | capacity follows length in metered VMs; unchanged in unmetered ones | AL1 |
| map index growth and compaction, sort scratch, the pin stack and the arena are allocation points | design 5.7, M6 | growth and scratch charged as functions of length (AL2); the pin stack and the arena bounded by depth, not charged | AL4 |
| `StrictMath`'s 32 bytes counted or avoided | design 5.7 | bounded per call of a math function | AL4 |
| "the VM's size counts the arena" | M6 | it does not | the arena is not state; bounded by depth (AL4) |
| VM size may be checked in a restore's phase 1 | M7 19 | a restore computes it by its walk; a VM restored over its cap traps at the first growth | VS4, VS5 |
| transactional calls by a logging variant; "writes made by Java code" not undone | design 5.6 | holds on copy-on-write; script writes to Java fields and to host arrays not opted into saving are not undone either; the host's own writes to opted-in arrays are | TX3, question 22.1 |
| fault attribution for a subscription with another module's function | M6 9.3 (open) | faults follow the code; a handler is skipped when its owner or its function's module is disabled | ED3 |
| a handler's trap lets the later handlers run | M6, language 12.5 | except a budget trap of a script raise, which ends the call; in every engine, metered or not, a module's remaining handlers in a dispatch are skipped after its eighth trap, its exhaustion or its disabling there; without a listener, at most 63 later traps are kept, the rest counted | ED1, ED4, ED5: one module could otherwise make a raise cost seconds or gigabytes |
| "A trap in one handler must not prevent the remaining handlers from running, unless the host asks for that" | brief | met per module: other modules' handlers always run; a module's own remaining handlers run until it fails as a whole (8 traps, its share, or its disabling) | ED4 |
| a module owns any number of subscriptions | language 12.3 | at most `maxSubscriptions` (65,536 by default) in a metered VM | AL7 |
| a restore admits any number of subscriptions per module | M7 5.13.9 | a metered VM with a finite cap refuses a save whose module owns more | AL7, the bound of 12 |
| JVM `Error`s revisited for fault counts | M6 | not counted | FI1 |
| a trap's line is the innermost frame's | language 15 | an entry trap is reported at the call (TR4), the line today's fallback reports | TR4 |
| `AllocationBoundTest` runs every suite file with per-kind event counts | AL5 | eight adversarial shapes, one fixed allowance per call | the shapes reach every allocation point of AL2 at scale; per-kind counts in the meter would cost a field per event kind (section 23) |

## 20. Known limits

- Host code is not metered: a host function or a Java method runs as long as it likes (the brief's limits are on
  scripts).
- Steps bound work, not time (EB1): an early exit is charged up to twice its iterations (EB2), and a call up to 4
  steps more than its path per conditional it executes (EB3).
- A range or collection loop charged up front (EB2) has paid for all its iterations when its body traps earlier. The
  trap ends the call, except in a dispatch, in a nested entry whose trap host code catches, and in a transaction's
  action that catches a raise's trap: there the code after it runs on a share spent for iterations that never ran.
- An unmetered engine (the default) has no budget, no allocation limit, no VM-size cap and no counted depth: runaway
  recursion ends in today's fallback, whose `StackOverflowError` can strike host code called from deep frames (MS5).
  Hosts that run untrusted code build a metered engine.
- A metered engine's methods are larger: a method within a few percent of E0209's 64 KiB can be refused by a metered
  engine and accepted by an unmetered one (4.2).
- A `StackOverflowError` remains possible on threads whose stacks are smaller than CD1's rule assumes, or with host
  code deeper than a host entry's units between two entries (CD6); it becomes `call depth exceeded` and a recount, as
  today.
- Transient heap within a call: a resize may allocate twice a live storage's capacity at once (AL3), and the JVM's
  garbage is the collector's; an `OutOfMemoryError` stays possible when the heap is smaller than the budgets allow, and
  is reported raw, as today. The live heap of the state is within a constant factor of the size, up to about 52 for a
  sorted list of `bool` (VS1).
- A map whose length crosses a power of two back and forth rebuilds its index each time (EB5); the script pays for it.
- `subscribe` in a loop is quadratic: each subscription copies its registry's copy-on-write array, so `n` subscriptions
  to one event charge and allocate in `n²`, bounded by `maxSubscriptions` (AL2, AL7).
- The VM size's model leaves out a storage's objects (128 bytes, which the allocation budget charges), so the live
  heap of many small collections is up to about 2.5 times their size (section 23).
- The trap listener's calls into the VM have one share per outermost call (ED6): a listener that logs every trap
  through script code spends it on the first traps and traps on the later ones.
- A host raise charges the code that runs: a module that subscribes another module's exported function makes that
  function run on its module's share, and if that function calls back into the subscriber's functions, they spend the
  library's share and can exhaust it for the library's other handlers in that raise (ED1). The trap's `moduleName()`
  names the running callback, which the host can disable; `budgetOwner()` names the library, `subscriber()` the
  subscriber.
- A subscriber to an event a module raises from script code spends that module's share; ED5 cannot give it its own,
  and `budgetOwner()` then names the raiser (TR2).
- A module whose handlers trap eight times in one dispatch, or that a dispatch finds exhausted or disabled, misses
  its remaining handlers of that dispatch, its correct ones included (ED4).
- A trap that host code carries from one VM to another and back is charged, and counted toward the allowance, again
  in the first VM: the reported mark keeps the last VM only (ED4, section 23).
- A host raise's own scan of its registry's entries is not charged; it visits at most `maxSubscriptions` entries per
  module and the declared handlers (ED8).
- A storage saturated by retains needs a `maxVmSize` over 16 GiB and is then overcounted (VS3).
- Transactions do not undo Java fields, host arrays the host did not opt into saving, output or host functions'
  effects other than writes to opted-in host arrays (TX3, question 22.1).
- A disabled module's frames already running finish (FI3).
- Snippets compiled from mod data are bounded only by the compile-time limits and their source length (14).

## 21. Order of work

A cut the plan can refine, each step a whole feature with its tests. The plan refines it into ten steps (plan.md,
"Order of the steps"); "plan step *n*" elsewhere in this design uses the plan's numbering.

1. The metering switch (MS1, MS2: refusals, the allowlist rule, the class digest against milestone 7, the
   parameterised Java test classes of 16); `Meter`, `ResourceLimits`, `setLimits`, host-entry depth recording;
   the call-graph folding, heavy branches, metered entries and chunked loops of every form; the metering audit,
   warm-up and allowlist; `EXECUTION_BUDGET_EXCEEDED`, `limit()`, `budgetOwner()`, TR4's line; `LimitsBenchmark`
   (17.2); the investigation items of 4.4; and the sweep's hook and first measurement (16.2).
2. Call depth: frame weights per call path, counted traps as ordinary traps, the default and CD1's rule,
   `CallDepthStackTest` with the x64 figures from CI.
3. Runtime work, allocation and capacity: the capacity policy (AL1), the charges of 4.3 and AL2, both caps, the
   metered map index (EB5, `MapLayoutTest`), `RuntimeChargeAuditTest`, `AllocationBoundTest`.
4. VM size: every row of VS2, mortality (VS3), the walk and the invariant (VS5), `Vm.size()`, `VmSizeOracleTest`.
5. Event dispatch (shares per module, the listener's share, trap charges and the allowance, the kept-trap cap,
   depth per handler, the per-handler disabled flags, the subscription cap, ED1 to ED8, TR5)
   with fault counts
   and enable/disable.
6. Transactions: `VmRoots` shared with the save, the recount and the walk; holds, rollback, the opted-in host arrays.
7. The sweep in full, the adversarial directory, the determinism tests, the directives.
8. Language reference, design chapters, benchmarks.

## 22. Questions for the owner

Each is decided as recommended until the owner says otherwise. The owner delegated both; the plan applies the
recommendations as decisions.

1. **What a transaction does not undo.** The brief says a transactional call's "writes are undone". Script writes to
   host arrays the host opted into saving are undone (they are VM state, M7). Script writes to other host arrays and
   to fields of Java objects are not: the VM does not own that storage, undoing it would need a copy of every bound
   array at every transaction start, or a store barrier on every Java field write (the hot path the brief wants
   free), and the host can undo its own data after `transaction` rethrows, the rollback of the VM's state being
   complete by then. **Recommendation, applied:** documented as a departure (19); the host opts arrays into saving to
   have them undone.
2. **The metering switch.** The brief asks for checks "cheap enough to leave on" and for limits "off or generous by
   default for trusted code", with "low per-call overhead" first among the properties. The checks are not cheap
   enough to leave on (4.4): about 2 ns per call of a recursive, exported or indirectly called function, up to ×1.6
   on some collection loops and ×2.2 on a `while` loop reading a list, with every limit off. The choice:
   - **one always-metered mode**: every limit available in every engine, one code shape, no runtime null tests (MT6),
     no two-mode test matrix (16), no refusals; every game pays 4.4's costs;
   - **a switch, off by default** (this design): trusted games pay nothing, and hosts of untrusted mods opt in with one
     line. The cost: two code shapes in the emitter, metered paths behind null tests in the runtime, the
     parameterised Java tests, and an unmetered default without counted depth, so the default engine does not meet
     the brief's "never a JVM `StackOverflowError`" (MS5). A depth-only mode would cost nearly as much as full
     metering, since the 2 ns per call is a read-modify-write of a meter field at the entry of recursive, exported and
     indirectly called functions whichever counter it updates (4.4, variant c).

   **Recommendation, applied:** the switch, off by default, reading call depth as one of the limits the brief lets be
   "off for trusted code"; the Javadoc tells hosts of untrusted mods to build a metered engine.

## 23. As built

The implementation follows this design except where `plan.md`'s amendments say otherwise; this section lists the
departures that change a rule above ("A*n*.*m*" is amendment *m* of plan step *n*). The rules above are left as
designed.

- **Loops** (EB2): one mechanism for every loop, a chunk countdown in two locals and `Meter.chunk(II)I`, with no
  strip-mining (A1.2); range and collection loops that cannot leave early are charged up front (A2.2), so the
  allowlist holds `enter`, `leave`, `charge`, `chunk` and `chargeIterations`. The counter is a `long` whose slow path
  only throws (A2.1). The first chunk stays 1 and the heavy-branch threshold 4 steps (A2.3, A2.4).
- **Regions are weighed whole** (EB3): a region's weight is the estimate of all its code, light branches included
  (A1.16); the right side of `&&` and `||` and the arms of an `if` value are never heavy (A1.5).
- **What is not metered:** global bridges, adapters, the event bridge and declaration initialisers (A1.6, A1.8);
  generated helpers charge per iteration, not at entry (A1.7), and charge their own depth (A5.7).
- **Call depth** (CD1): a small frame weighs 3 units and an event dispatch 10, not 6 (A5.4, A5.5); the trap's unit is
  "units" (A5.6).
- **Entry points** (MT6): metered runtime entry points are twins with the `Metered` suffix that take the meter last,
  picked by a metered compile; lowering is the same in both modes (A4.1, A6.3). Host entries split per mode, and only
  metered VMs keep dispatch records, except an unmetered dispatch that traps (A6.2, A9.13).
- **Charges** (4.3, AL2): string comparisons, `trim` and `quoted`, sorts by their longest key, copies by length,
  metered removals by the rest of their cluster (A6.5 to A6.9); built strings cost `128 + 6n` (A7.2); a storage's
  creation or copy also charges its objects, 128 bytes beyond `H`, which `AllocationBoundTest` measured
  (`Meter.STORAGE_OBJECT_BYTES`; the VM size leaves them out). Numbers' text forms check the string cap after
  building (A7.3), `trim` is not checked against it (A7.4), and the collection cap applies only below the JVM's
  maximum (A7.5).
- **AL5** is measured on eight adversarial shapes (list growth, clear and refill, copies of a cleared list, map
  growth, strings, lambdas with captures, small collections, subscriptions) with a fixed allowance of 4,096 bytes per
  call, not on every suite file with per-kind event counts: the meter counts no events (A7.1). Each shape allocates
  0.45 to 0.91 of what it is charged.
- **VM size** (VS2 to VS5): restores, reloads and failed installations set the size by the walk between calls (A4.5);
  host variables are accounted by difference (A4.8); frozen copies count per reference, as strings do (A6.1);
  subscriptions count 56 bytes (A5.3).
- **Transactions** (TX1 to TX6): a transaction is one more level of host entry (A3.1); one lock with its reason
  (A3.2); `VmRoots` replaces four lists of roots (A3.3); a retain that would copy is an error (A3.5).
- **Fault isolation** (FI1 to FI3): only an installed module can be disabled (A8.3); there are no operator slots to
  retarget (A8.4); `function unavailable` through a retired slot counts against the subscriber (A8.5); a budget or
  VM-size trap counts against the module of the innermost handler it left, else against `budgetOwner()`, not against
  `moduleName()` as FI1 first said (implementation review 1, finding 1), so neither a caller looping into a library
  nor a subscriber spending a script raiser's share (ED5) gets the other module counted; a data fault that a caller
  provokes in a library still counts against the library.
- **Event dispatch** (ED1 to ED8): the subscription cap lives in a per-VM `SubscriptionCounts` (A9.1); ED5's rethrow
  suppresses the charged trap too (A9.3); the reported mark keeps the last VM only, so a trap that goes from VM A to B
  and back to A is charged twice in A (A9.6); an unmetered dispatch keeps no record until it traps, and records the
  handler it calls by index (A9.12, A9.13).
