### 5.7 Resource limits *(M8, M10, after M10)*

**Metering is an engine setting.** `Engine.Builder.metering(true)` builds an engine whose modules, snippets and
reloads are compiled with the meter's charges (3.5); the default engine is unmetered, emits exactly the code it
emitted before metering existed, accepts no limit but `ResourceLimits.NONE` (`IllegalStateException` at `build()` and
at `Vm.setLimits`), and ends a runaway recursion by the `StackOverflowError` fallback (5.6). A metered engine's VMs
start with `ResourceLimits.DEFAULT` (a call depth of 4,096 units, no execution budget) or the builder's `limits`;
`Vm.setLimits` replaces them from the next call from the host.

**The meter.** Each VM of a metered engine has one `Meter` (`internal.runtime.support`), linked into its units as a
linkage entry and never static. It holds the steps left in the running call, a `long` counter, so that every budget is
exact, and the depth of the call's script frames. The outermost host entry grants a **share**, the budget and call depth
in force, to the module of the function it calls or the module it installs (none for a snippet or a Java callback), and
nested entries share it; each host entry records the meter's depth beside the pin stack's and restores it however it
ends. **The execution budget** counts **steps**, about 256 bytes of straight-line code or one iteration of a small loop
body: a metered function charges its entry weight (which includes the functions folded into it), a heavy branch its
weight, a range or collection loop that cannot leave early all its iterations before it starts, and any other loop its
iterations in chunks of 1, 2, 4, up to 4,096 iterations, so an early exit is charged at most twice what it ran. A loop
of a coroutine whose body can suspend (M10) is always charged in chunks, since its iterations run in several calls,
each with its own budget: a resume restarts the counters of its enclosing loops at the start of a chunk, so each call
is charged at most twice what it ran there. A call whose charges exceed its budget traps `execution budget exceeded`,
with `ScriptTrap.limit()` and `budgetOwner()`; a trap at a function's entry is reported at the call. **Runtime work**
(milestone 8 design 4.3) is charged before it is done, `max(1, ceil(units / 16))` steps (`Meter.chargeWork`): a string
operation its length (the result's for a concatenation,
a substring or an interpolation, the operand's for `trim` and a text form, the shorter for a compare, the worst case for
`contains` and `indexOf`), a creation or a copy `length × columns`, a shift the elements it moves, a sort `n ×
ceil(log2 n)` comparisons weighted by its longest string key, `removeWhere`'s finishing pass, `subscribe` and `cancel`
the registry's entries, and a map lookup `probes / 16` once it has probed 16 slots, as it ends. A metered map's index
has `2 × cap(length)` slots, is rebuilt in entry order (charged `3 × cap / 16`) when `cap(length)` changes, keeps each
cluster ordered by first slot and entry number, and deletes a removed key's slot by backward shift, charged the entries
it moves, so its probes, and their charges, depend only on its live keys, and a removal moves only the entries after it
that lie past their first slot (4.2, 5.14); every build of a metered map's index from its entries (a rebuild, a
compaction, a copy, the layout a restore publishes) takes time linear in its slots and entries whatever the keys, so
keys chosen to collide cannot make it outrun its charge, even when the length crosses a power of two back and forth
(4.2). The charges are in the metered entry points a metered compile calls (the `Metered` suffix, the meter last),
never in the unmetered ones. **Call depth** (milestone 8 design 5) counts **units** of 128 bytes of interpreted stack:
each metered entry adds its depth weight, `ceil((8 × (L + S) + 160) / 128)` units for its own frame
(`FrameSizeEstimate`, from the
lowered code: its parameters, locals, temporaries and deepest operand stack) and for each frame of the deepest chain of
folded calls below it, plus 3 units if it can be reached through a function value, a slot or a call site
(`MeteringPlan`); each host entry adds 12 (`HostEntryState.enterMetered`), each event dispatch and each tick 10
(`EventRegistry.snapshot`). Passing the limit traps `call depth exceeded` before the JVM stack ends, an ordinary trap
reported at the call. The default, 4,096 units, keeps a 1 MB stack safe by the rule `(T − 128 KB) / 128 / 1.25`, which
`ResourceLimits` documents; `CallDepthStackTest` measures every path in child JVMs and checks each is charged at least
1.25 times its stack. The `StackOverflowError` fallback stays for unmetered engines and for stacks smaller than the
limit assumes. **The VM size** (milestone 8 design 7) is the bytes of the VM's live script data in a fixed model: a
storage `64 + 24 × columns`, plus a row per element (1 per `bool` or tag, 4 per `i32` or `f32`, 8 per `i64` or
reference, 21 more per map entry), a string `48 + 2n` per reference to it, a function value with captures `96 + 8 ×
captures` plus its string captures, a cell its width. The meter keeps it, and every increase is checked against
`ResourceLimits.maxVmSize` before the change (`vm size exceeded`). The meter reaches the runtime through the
`ColumnShape` and `FunctionSlot` of each installation (`null` unmetered): creation, copy, `fill`, `clear` and the
release walk test it; the operations generated code calls that charge or count (`create`, `appendSlot`, `insertSlot`,
`removeAt`, `swapRemove`, `removeLast`, `removeMarked`, map `appendEntry` and `removeEntry`, a capture's
`initReference`, the string operations) have metered twins that a metered compile calls instead
(`CompilerRuntime.meteredTwin`), so unmetered code stays byte-identical; a metered store of a value that may be a string
goes through `Meter.setString` or `setReference` for a cell, `ColumnStorage.storeReference` or
`MapStorage.storeReference` for a published element. Every value with captures is mortal in a metered VM, so that its
captures leave the size with it. `VmCounts`' walk from `VmRoots` computes the same size: an unmetered `Vm.size()`
returns it, a recount, a restore, a reload and a failed installation between calls set the meter by it, a rollback sets
the size recorded at the transaction's start, and `VmInvariants` checks that the meter equals it. A frozen copy counts
its deep size once per reference to it, as a string does, and an active subscription 56 bytes. The **allocation budget**
(milestone 8 design 6) is charged by `Meter.allocate` before each allocation, at the same twins and runtime methods, in
the byte rows of `Meter`'s model; `Meter.checkCollectionLength` and `checkStringLength` compare lengths in `long` with
`ResourceLimits.maxCollectionLength` and `maxStringLength` before anything is built; a metered VM's storages follow the
capacity policy of 4.2, which keeps what they allocate within what was charged. A metered map's addition or removal
that moves the length across a power of two also charges the new index it allocates, `16 + 8 × cap(length)` bytes,
before anything changes, a function of the length alone; the build lists the entries in the old index, so only a
copy, whose creation charge covers it, allocates a scratch for it; and the rows each addition and removal charges prepay the compactions and shrinks, whose
triggers depend on the capacity and so cannot be charged where they happen without depending on history. A creation or a copy of a storage also
charges its objects (the storage, its `Columns` and its arrays of columns), 128 bytes beyond the model's header
(`Meter.STORAGE_OBJECT_BYTES`), which the VM size leaves out. Allocation is charged at the runtime library's allocation
points, which are the **only** places script code creates strings, collection storage, function values and
subscriptions: `Strings` (concatenation, interpolation, `substring`, `trim`), `TextForms` (the text forms of numbers,
`bool` and collections that `print`, `string(...)` and interpolation use; a collection's helper allocates only the
`String[]` of its elements' texts, which `TextForms` charges), the storage classes (literals and `filled`, growth,
detaches and retains of pinned storages, map index growth and compaction, sort and `removeWhere` scratch),
`FunctionSlot.newValueMetered` and the event registry. String concatenation and interpolation go through these
helpers, which check the result's length against the cap before allocating, never through `String.concat` or
`StringConcatFactory` emitted directly. What is not charged is bounded otherwise (milestone 8 design AL4): the pin
stack and the arena of scoped lambdas by the call depth, a math function's 32 bytes of `StrictMath` per call, a trap
once per call. `AllocationBoundTest` measures, over adversarial shapes of script code, that a warmed call allocates
at most what it was charged plus a fixed allowance per call. The VM-size cap applies to the size of the state the VM
holds, not to what was ever allocated, so the VM's total follows its live state; counts are exact and a function of
the VM's state (4.3), so a loaded VM is charged as an uninterrupted one.

*(after M10)* **The count of what was charged.** The meter keeps the bytes charged since the VM was made, through
every share (`chargedBefore`, `shareStartBytes`, updated as `startShare` and `resumeShare` switch the counter), and
`Vm.allocatedBytes()` returns it: increasing, deterministic, a trapped call's charges and each reported handler
trap's 2,048 bytes included; a timed engine's module timings split it. An allocation budget of 0 is accepted, the
other limits stay positive: each share has the whole budget, so 0 makes any charge trap, the way to hold a frame to
no script allocation. The text forms of numbers that a conversion, an interpolation or `print` makes go through their
metered entry points in a metered compile, like every other string. 5.20 lists what each construct allocates on the
heap, charged or not.

*(M5)* Collections bring three of these limits: the cap on any one collection's length, raised as `collection too
large`, which an unmetered engine raises only for the maximum length of a JVM array and for maps above 2^29 entries
(4.2), so that there a collection so large that its allocation fails (`List.filled(2_000_000_000, s)` on a small heap)
reaches the host as a raw `OutOfMemoryError`, with storages consistent and the counts marked dirty (5.6); the charges
of loops, above; and the depth of the helpers of equality and text forms, which recurse as deep as the data (3.5): a
metered helper charges its frame at its entry (`HelperUnit.enterDepth`) and gives it back before each return, so deep
data traps at the same depth on every machine, well before the stack ends, the cleanup handlers always run and counts
stay exact.

*(M8)* **Event dispatch** (milestone 8 design ED1 to ED8). A host raise that is the outermost call, or one a
transaction's action makes directly, grants shares: `HostEntryState.enterRaise` sets the grant flag that the dispatch's
`DispatchStack.push` consumes, and the dispatch then sets the call's budget aside and runs each module's handlers on a
whole budget of its own, fresh per raise and kept in `DispatchStack`'s per-module tables, which `activeValue` switches
between, keyed by the module of the handler's function, or by the subscriber once that function is retired. Any other
dispatch runs on the raising call's budget, charged `entries / 16` steps for its scan before the first handler. Each
handler trap is charged 8,192 steps and 2,048 bytes (`Meter.TRAP_STEPS`, `TRAP_BYTES`) and counts toward the module's
allowance of 8, once per VM: `ScriptTrap`'s reported mark names the last VM whose dispatch reported it. A module whose
share is spent, or which used up its allowance, is blocked for the rest of the dispatch; a budget trap in a dispatch
that grants no shares leaves at once, the earlier traps suppressed. The listener runs on a share of its own per
outermost call (`VmEvents.reportToListener`). **The subscription cap** (AL7): `SubscriptionCounts` keeps, per VM and
by module index, the active subscriptions each module owns, changed only where a subscribed entry becomes active or
stops being active (`subscribe`, `cancel`, `withdraw`, `cancelUncounted`, `reinstateHandler`, a restore's loaded
subscriptions, and `EventRegistry.reinstate`, which withdraws the entries made since the recorded count), and
`subscribe` checks it against `ResourceLimits.maxSubscriptions` before any change, in a metered VM only.
**The coroutine cap** (M10): the scheduler keeps a second `SubscriptionCounts`, of the live coroutines each module
started, the module whose code ran `start` (recorded in the frame), changed at a start and at a coroutine's end;
`start` checks it against `ResourceLimits.maxCoroutines` before any change, in a metered VM only, and so does
`setLimits`. A start also charges its frame, `Meter.FRAME_BYTES` and 4 or 8 bytes per frame slot, to the call's
allocation budget and to the VM size, which the coroutine's end gives back. The suspended frames are roots of the
recount and of the VM size's walk: what a frame's counted slots reference is counted as any counted reference's,
except a string or a frozen copy, which the frame's fixed bytes already count.
**Ticks** (M10, milestone 10 design 7.1). A tick is a dispatch whose handlers are the ready coroutines: `advance` is a
host entry that, when it is the outermost call or one a transaction's action makes directly, sets the grant flag as a
host raise does (`HostEntry.wrapTick`), and the tick's record (`DispatchStack.pushTick`) then sets the call's budget
aside and runs each coroutine on the share of its **starting module** (`DispatchStack.startCoroutine`), whichever
module's function it runs, so a module that starts another's exported coroutines spends its own share. Its trap
allowance is keyed the same way; a module whose share is spent, or whose coroutines used up the allowance, is held for
the rest of the tick. A tick nested in a script call runs on the call's budget, and a budget trap ends it at once. The
tick adds the dispatch's 10 depth units, each resume counts from the tick's depth, and the depth is restored at each
suspension and trap (CD4). The tick's own work, the sort of an end's live waiters (`k × ceil(log2 k)` steps) and the
charge of a coroutine's trap, is charged on the share of the coroutine whose end or trap it serves.
