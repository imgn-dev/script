package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import org.jspecify.annotations.Nullable;

/// The meter of a VM of a metered engine (milestone 8 design MT1): the steps left in the running call's budget,
/// the bytes left in its allocation budget, the depth of its script calls, which the code of a metered engine
/// charges, the longest collection and string a script may create, and the VM's size. Generated code
/// loads it as a linkage entry and calls its five charging methods and its two cell stores only, which the
/// compiler-runtime allowlist of a metered compile holds:
///
/// - [#enter(int, int)], the first instruction of a metered function: its entry weight in steps and its depth
///   weight in units of depth;
/// - [#leave(int)], before each return of a metered function: its depth weight back;
/// - [#charge(int)], at the head of a heavy branch: its weight;
/// - [#chunk(int, int)], before each chunk of loop iterations: the chunk's iterations times the body's weight;
/// - [#chargeIterations(long, int)], before a range or collection loop that cannot leave early: all its
///   iterations times the body's weight;
/// - [#setString(StringCell, String, Meter)] and [#setReference(ReferenceCell, Object, Meter)], the stores into a
///   variable that may hold a string.
///
/// **Exactness** (EB4). The steps left are a `long` counter, which each charge decrements; when it goes negative,
/// the charge traps, so that a call traps exactly when its charges exceed its budget. An unlimited budget,
/// [Long#MAX_VALUE] steps, lasts longer than any call can run. After a budget trap, the counter stays negative,
/// so that every later charge of the call traps again.
///
/// **The slow paths leave the loop.** Past its fast field, a charging method only throws, so that the JIT keeps the
/// slow path out of the loop that charges, even when traps have made it warm: a call that returned into the loop
/// would stop the JIT from optimising it.
///
/// **Shares** (MT2). The host entries of the VM grant a share at each outermost entry ([#grant(String)]): the
/// budget of the limits in force, the depth at zero; a nested entry shares it, adding its own frames
/// ([#enterHost()]), and restores the depth it found when it ends ([#restoreDepth(int)]). Limits set between
/// calls ([#setLimits(long, int, long)]) apply from the next share, the maximum size at once.
///
/// **The VM's size** (design 7). The bytes of the VM's live script data, in the model of design VS1, whose
/// constants are here: the runtime and the metered stores grow it before each write that adds data, trapping
/// before the write if it would pass the maximum ([#grow(long)]), and shrink it where data goes; a walk of the
/// state sets it after a recount, a restore or a reload ([#resetSize(long)]).
///
/// **The sweep** (design 16.2, plan refinement 4) extends the meter in test code, overriding its charging methods
/// to inject traps; it is created through [RuntimeHooks#newMeter()]. Generated code loads the meter as a constant, so
/// the JIT compiles the calls of a production VM against this class alone.
///
/// No static initialiser, no lambda, no string concatenation, as everywhere in this package.
public class Meter {

    // The model of the VM's size (design VS1, AL2), which the accounting and the walk share (plan refinement 14).

    /// The bytes of a storage besides its columns: `H` is this plus [#COLUMN_BYTES] per column.
    public static final int STORAGE_BYTES = 64;

    /// The bytes of a storage per column, besides the column's elements.
    public static final int COLUMN_BYTES = 24;

    /// The bytes a creation or a copy of a storage allocates beyond `H` (design AL2): the storage object, its
    /// `Columns` and an array of columns per kind of column, with compressed references. The allocation budget
    /// charges them; the VM size leaves them out of its model.
    public static final int STORAGE_OBJECT_BYTES = 128;

    /// The bytes of a tag in a row or a cell.
    public static final int TAG_BYTES = 1;

    /// The bytes of a `bool` in a row or a cell.
    public static final int BOOL_BYTES = 1;

    /// The bytes of an `i32` in a row or a cell.
    public static final int INT_BYTES = 4;

    /// The bytes of an `f32` in a row or a cell.
    public static final int FLOAT_BYTES = 4;

    /// The bytes of an `i64` in a row or a cell.
    public static final int LONG_BYTES = 8;

    /// The bytes of a reference in a row or a cell; a string it holds counts besides ([#stringBytes(Object)]).
    public static final int REFERENCE_BYTES = 8;

    /// The bytes a map's entry adds to its row: its hash (4), its removed flag (1) and its index slots (16).
    public static final int MAP_ENTRY_BYTES = 4 + 1 + 16;

    /// The bytes of a string besides its UTF-16 units.
    public static final int STRING_BYTES = 48;

    /// The bytes of a string per UTF-16 unit.
    public static final int BYTES_PER_UNIT = 2;

    /// The bytes of a function value besides its captures.
    public static final int FUNCTION_VALUE_BYTES = 96;

    /// The bytes of a function value per capture; a string it captures counts besides.
    public static final int CAPTURE_BYTES = 8;

    /// The bytes charged against the allocation budget for a string built through a builder, besides
    /// [#BUILT_BYTES_PER_UNIT] per UTF-16 unit (design AL2): the builder, its array, inflated once to UTF-16 at
    /// most, and the result.
    public static final int BUILT_STRING_BYTES = 128;

    /// The bytes charged against the allocation budget per UTF-16 unit of a string built through a builder.
    public static final int BUILT_BYTES_PER_UNIT = 6;

    /// The rows a creation or a copy charges per row of `cap(length)` it allocates: the allocation, and twice as
    /// much more, which prepays the first resize (design AL2, AL3).
    public static final int ROWS_PER_CREATED_ROW = 3;

    /// The rows each element added charges: a doubling from `c` to `2c` after `c / 2` additions (design AL3).
    public static final int ROWS_PER_ADDITION = 4;

    /// The rows each element removed charges: a halving after `c / 4` removals (design AL3).
    public static final int ROWS_PER_REMOVAL = 2;

    /// The rows a `clear()` charges, which prepay the first growth after it (design AL2).
    public static final int ROWS_PER_CLEAR = 8;

    /// The bytes of columns a metered storage keeps across a `clear()` (design AL1).
    public static final int KEPT_COLUMN_BYTES = 256;

    /// The bytes a `sort`, a `sortBy` or a `removeWhere` charges for its scratch, besides
    /// [#SCRATCH_BYTES_PER_ELEMENT] per element (design AL2).
    public static final int SCRATCH_BYTES = 240;

    /// The bytes a `sort`, a `sortBy` or a `removeWhere` charges per element for its scratch.
    public static final int SCRATCH_BYTES_PER_ELEMENT = 48;

    /// The bytes a subscription or a cancellation charges against the allocation budget, besides
    /// [#REFERENCE_BYTES] per entry of the registry's new array (design AL2).
    public static final int SUBSCRIPTION_ALLOCATION_BYTES = 48;

    /// The bytes of an array besides its elements, which an allocation charge counts for an array of references
    /// at [#REFERENCE_BYTES] per element.
    public static final int ARRAY_BYTES = 16;

    /// The bytes of an active subscription: the subscription and its slot in its registry's array.
    public static final int SUBSCRIPTION_BYTES = 56;

    /// The bytes of a live coroutine besides its frame slots (milestone 10 design 7.2): the frame and the headers
    /// of its arrays of slots, which a `start` charges to the allocation budget and adds to the VM's size, and its
    /// end takes back; each slot adds [#INT_BYTES], [#FLOAT_BYTES], [#LONG_BYTES] or [#REFERENCE_BYTES].
    public static final int FRAME_BYTES = 96;

    /// The depth, in units of 128 bytes of interpreted stack, that an event dispatch adds: the dispatcher's frames
    /// and its call through a value, measured from a host raise, whose dispatch crosses the most (design CD2).
    public static final int DISPATCH_DEPTH = 10;

    /// The steps a handler's trap is charged, against the share it ran on (milestone 8 design ED4).
    public static final int TRAP_STEPS = 8192;

    /// The bytes a handler's trap is charged, against the share it ran on (ED4).
    public static final int TRAP_BYTES = 2048;

    /// The scalars or UTF-16 units of runtime work one step pays for (design EB1).
    public static final int UNITS_PER_STEP = 16;

    /// The iterations of a loop's first chunk; each later chunk doubles, up to [#LARGEST_CHUNK] (design EB2).
    private static final int FIRST_CHUNK = 1;

    /// The iterations of the largest chunk of a loop.
    private static final int LARGEST_CHUNK = 4096;

    /// The depth, in units of 128 bytes of interpreted stack, that a host entry adds: its own frames between two
    /// script frames, a Java callback's or a host function's and the VM's entry (design CD2).
    private static final int HOST_ENTRY_DEPTH = 12;

    /// The bytes the share may still allocate; negative only after an allocation budget trap.
    private long bytes;

    /// The bytes charged to the allocation budget in the shares the meter ran before the running one: with the
    /// running share's, [#shareStartBytes] less [#bytes], the VM's total, which [#chargedBytes()] returns.
    private long chargedBefore;

    /// The bytes the running share had left when the meter began or resumed it.
    private long shareStartBytes;

    /// The allocation budget of the running share, which a trap names.
    private long shareAllocationBudget = Long.MAX_VALUE;

    /// The allocation budget the next share gets.
    private long allocationBudget = Long.MAX_VALUE;

    /// The most elements of one collection a script creates (design AL7), which a trap names.
    private int maxCollectionLength = Integer.MAX_VALUE;

    /// The length [#checkCollectionLength(long)] checks against: [#maxCollectionLength] if it is below the largest
    /// length, or no limit, the JVM's maximum then raising today's trap, without a limit (plan, trap kinds).
    private long collectionCap = Long.MAX_VALUE;

    /// The most UTF-16 units of one string a script creates (design AL7).
    private int maxStringLength = Integer.MAX_VALUE;

    /// The steps left in the share; negative only after a budget trap.
    private long steps;

    /// The depth of the running call's script frames, in units of 128 bytes of interpreted stack (design CD1).
    private int depth;

    /// The call depth of the running share.
    private int depthLimit = Integer.MAX_VALUE;

    /// The execution budget of the running share, which a trap names.
    private long shareBudget = Long.MAX_VALUE;

    /// The module the running share was granted to, `null` for none.
    private @Nullable String owner;

    /// The number of calls granted so far, which tells the shares of one call from another's (design ED6).
    private long calls;

    /// The execution budget the next share gets.
    private long executionBudget = Long.MAX_VALUE;

    /// The call depth the next share gets.
    private int callDepth = Integer.MAX_VALUE;

    /// The VM's size: the bytes of its live script data (design VS1).
    private long size;

    /// The VM's maximum size, which a trap names.
    private long maxVmSize = Long.MAX_VALUE;

    /// The size [#grow(long)] checks against: [#maxVmSize], or no limit while it is suspended.
    private long sizeCap = Long.MAX_VALUE;

    /// Whether the maximum size is suspended ([#suspendSizeCap()]).
    private boolean sizeCapSuspended;

    /// Creates the meter of a VM whose limits are all off until [#setLimits(long, int, long)].
    public Meter() {
        grant(null);
    }

    /// Charges the entry of a metered function: `weight` steps, then `depthWeight` units of depth (design 4.2,
    /// CD2).
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded` or `call depth exceeded`, reported at the
    ///     call (TR4)
    public void enter(int weight, int depthWeight) {
        var left = steps - weight;
        steps = left;
        if (left < 0) {
            throw budgetExceeded();
        }
        var nested = depth + depthWeight;
        depth = nested;
        if (nested > depthLimit) {
            throw Traps.callDepthLimitExceeded(depthLimit);
        }
    }

    /// Gives back the depth of a metered function that returns.
    public void leave(int depthWeight) {
        depth -= depthWeight;
    }

    /// Charges `weight` steps: the weight of a heavy branch.
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded`
    public void charge(int weight) {
        var left = steps - weight;
        steps = left;
        if (left < 0) {
            throw budgetExceeded();
        }
    }

    /// Charges the next chunk of a loop whose body weighs `weight` steps, after a chunk of `previous` iterations,
    /// 0 before the first, and returns its iterations: [#FIRST_CHUNK], then twice the previous one, up to
    /// [#LARGEST_CHUNK]. The charge is computed in `long`, so that no product overflows.
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded`
    public int chunk(int previous, int weight) {
        var iterations = previous == 0 ? FIRST_CHUNK : Math.min(previous * 2, LARGEST_CHUNK);
        var left = steps - (long) iterations * weight;
        steps = left;
        if (left < 0) {
            throw budgetExceeded();
        }
        return iterations;
    }

    /// Charges, before its first iteration, a loop that runs `iterations` times, each of `weight` steps, and cannot
    /// leave early (design EB2): their product, computed in `long`; nothing when `iterations` is not positive.
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded`
    public void chargeIterations(long iterations, int weight) {
        if (iterations > 0) {
            var left = steps - iterations * weight;
            steps = left;
            if (left < 0) {
                throw budgetExceeded();
            }
        }
    }

    /// Charges, before it starts, runtime work on `units` scalars or UTF-16 units (design EB1, 4.3): one step per
    /// [#UNITS_PER_STEP], rounded up, and at least one, through [#chargeIterations(long, int)].
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded`
    public final void chargeWork(long units) {
        chargeIterations(units <= UNITS_PER_STEP ? 1 : (units + UNITS_PER_STEP - 1) / UNITS_PER_STEP, 1);
    }

    /// Returns the trap of a charge that left the counter negative, which the charge throws itself, so that the JIT
    /// sees the slow path leave the method.
    private ScriptTrap budgetExceeded() {
        return Traps.executionBudgetExceeded(shareBudget, owner);
    }

    /// Sets the limits of the next share, `executionBudget` steps and `callDepth` units of depth, and the VM's
    /// maximum size, `maxVmSize` bytes, which applies at once: each positive.
    public void setLimits(long executionBudget, int callDepth, long maxVmSize) {
        this.executionBudget = executionBudget;
        this.callDepth = callDepth;
        this.maxVmSize = maxVmSize;
        if (!sizeCapSuspended) {
            sizeCap = maxVmSize;
        }
    }

    /// Sets the allocation budget of the next share, `allocationBudget` bytes, and the longest collection and string
    /// a script creates, which apply at once (design AL7): each positive.
    public void setAllocationLimits(long allocationBudget, int maxCollectionLength, int maxStringLength) {
        this.allocationBudget = allocationBudget;
        this.maxCollectionLength = maxCollectionLength;
        this.collectionCap = maxCollectionLength < ColumnStorage.MAXIMUM_LENGTH ? maxCollectionLength : Long.MAX_VALUE;
        this.maxStringLength = maxStringLength;
    }

    /// Charges `amount` bytes, before the allocation they pay for (design AL2), against the share's allocation
    /// budget. Past its test, it only throws, as the step charges do.
    ///
    /// @throws be.imgn.script.ScriptTrap `allocation budget exceeded`
    public void allocate(long amount) {
        var left = bytes - amount;
        bytes = left;
        if (left < 0) {
            throw Traps.allocationBudgetExceeded(shareAllocationBudget, owner);
        }
    }

    /// Returns the bytes left in the running share's allocation budget; for tests.
    public long bytesLeft() {
        return bytes;
    }

    /// Checks that a collection a script creates may hold `length` elements, computed in `long` (design AL7).
    ///
    /// @throws be.imgn.script.ScriptTrap `collection too large`, if it is longer than the limits allow
    public void checkCollectionLength(long length) {
        if (length > collectionCap) {
            throw Traps.collectionLimitExceeded(maxCollectionLength);
        }
    }

    /// Checks that a string a script creates may have `length` UTF-16 units, computed in `long` (design AL7).
    ///
    /// @throws be.imgn.script.ScriptTrap `string too large`, if it is longer than the limits allow
    public void checkStringLength(long length) {
        if (length > maxStringLength) {
            throw Traps.stringTooLarge(maxStringLength);
        }
    }

    /// Charges a string of `units` UTF-16 units that the runtime is about to create in one allocation, after `work`
    /// units of runtime work (design 4.3, AL2, AL7): checks its length against the limit, charges the work, then
    /// [#stringAllocation(long)] bytes.
    ///
    /// @throws be.imgn.script.ScriptTrap `string too large`, `execution budget exceeded` or `allocation budget
    ///     exceeded`
    public final void chargeString(long units, long work) {
        checkStringLength(units);
        chargeWork(work);
        allocate(stringAllocation(units));
    }

    /// Charges a string of `units` UTF-16 units that the runtime is about to build through a builder, as
    /// [#chargeString(long, long)] does, with [#builtStringAllocation(long)] bytes.
    ///
    /// @throws be.imgn.script.ScriptTrap `string too large`, `execution budget exceeded` or `allocation budget
    ///     exceeded`
    public final void chargeBuiltString(long units, long work) {
        checkStringLength(units);
        chargeWork(work);
        allocate(builtStringAllocation(units));
    }

    /// Returns the bytes charged for a string of `units` UTF-16 units made in one allocation (design AL2): what it
    /// counts in the VM's size, [#STRING_BYTES] and [#BYTES_PER_UNIT] per unit.
    public static long stringAllocation(long units) {
        return STRING_BYTES + BYTES_PER_UNIT * units;
    }

    /// Returns the bytes charged for a string of `units` UTF-16 units built through a builder (design AL2).
    public static long builtStringAllocation(long units) {
        return BUILT_STRING_BYTES + BUILT_BYTES_PER_UNIT * units;
    }

    /// Returns the bytes charged for a subscription or a cancellation in a registry of `entries` entries (design
    /// AL2): the subscription and the registry's new array.
    public static long subscriptionAllocation(long entries) {
        return SUBSCRIPTION_ALLOCATION_BYTES + REFERENCE_BYTES * (entries + 1);
    }

    /// Returns the bytes charged for an array of `length` references (design AL2).
    public static long referenceArrayAllocation(long length) {
        return ARRAY_BYTES + REFERENCE_BYTES * length;
    }

    /// Begins a share granted to `grantee`, `null` for none, at an outermost host entry (design MT2): the budget
    /// and the call depth of the limits in force, the depth at zero.
    public void grant(@Nullable String grantee) {
        startShare(grantee);
        depth = 0;
        depthLimit = callDepth;
        calls++;
    }

    /// Begins a share granted to `grantee`, `null` for none, within the running call: the budgets of the limits in
    /// force, the depth unchanged (design ED1, ED6).
    public void startShare(@Nullable String grantee) {
        owner = grantee;
        shareBudget = executionBudget;
        shareAllocationBudget = allocationBudget;
        switchBytes(allocationBudget);
        steps = executionBudget;
    }

    /// Resumes a share of the running call that has `steps` steps and `bytes` bytes left, granted to `grantee`,
    /// `null` for none: one a dispatch or the listener set aside (design ED1, ED6).
    public void resumeShare(long steps, long bytes, @Nullable String grantee) {
        this.steps = steps;
        switchBytes(bytes);
        owner = grantee;
    }

    /// Makes `left` the bytes the running share may still allocate, after adding what the share the meter leaves
    /// was charged since it began or resumed to the VM's total.
    private void switchBytes(long left) {
        chargedBefore += shareStartBytes - bytes;
        shareStartBytes = left;
        bytes = left;
    }

    /// Returns the bytes charged to the allocation budget in this meter's VM since it was created, every call and
    /// share together, the charge of an allocation that trapped included: a counter that only grows, which a host
    /// samples before and after a call (`Vm.allocatedBytes()`). The charges are those of the model of design AL2,
    /// a function of what the scripts did and never of the heap.
    public long chargedBytes() {
        return chargedBefore + (shareStartBytes - bytes);
    }

    /// Returns the module the running share was granted to, `null` for none.
    public @Nullable String shareOwner() {
        return owner;
    }

    /// Returns the number of calls granted so far: a new value for each outermost host entry and transaction.
    public long call() {
        return calls;
    }

    /// Charges a handler's trap, [#TRAP_STEPS] steps and [#TRAP_BYTES] bytes, against the running share without
    /// throwing (design ED4), and returns whether the share is exhausted.
    public boolean chargeTrapQuietly() {
        steps -= TRAP_STEPS;
        bytes -= TRAP_BYTES;
        return exhausted();
    }

    /// Charges a handler's trap as [#chargeTrapQuietly()] does, and throws the budget trap of an exhausted share.
    ///
    /// @throws be.imgn.script.ScriptTrap `execution budget exceeded` or `allocation budget exceeded`
    public void chargeTrap() {
        charge(TRAP_STEPS);
        allocate(TRAP_BYTES);
    }

    /// Returns whether the running share has spent its steps or its bytes: a budget trap was raised in it.
    public boolean exhausted() {
        return steps < 0 || bytes < 0;
    }

    /// Adds a host entry's frames to the depth, and returns the depth it found, which the entry restores when it
    /// ends ([#restoreDepth(int)]). Nothing changes if it traps.
    ///
    /// @throws be.imgn.script.ScriptTrap `call depth exceeded`, if the entry would pass the call depth
    public int enterHost() {
        var found = depth;
        if (found > depthLimit - HOST_ENTRY_DEPTH) {
            throw Traps.callDepthLimitExceeded(depthLimit);
        }
        depth = found + HOST_ENTRY_DEPTH;
        return found;
    }

    /// Sets the depth back to `recorded`, the depth a host entry found: what an entry does however it ends (CD4).
    public void restoreDepth(int recorded) {
        depth = recorded;
    }

    /// Returns the depth of the running call's script frames; for tests.
    public int depth() {
        return depth;
    }

    /// Returns the steps left in the running share; for tests.
    public long stepsLeft() {
        return steps;
    }

    /// Adds `bytes`, positive, to the VM's size, before the write that stores them (design VS4): traps, changing
    /// nothing, if the size would pass the maximum. Past its test, it only throws, as the charges do.
    ///
    /// @throws be.imgn.script.ScriptTrap `vm size exceeded`
    public void grow(long bytes) {
        var grown = size + bytes;
        if (grown > sizeCap) {
            throw Traps.vmSizeExceeded(maxVmSize, owner);
        }
        size = grown;
    }

    /// Takes `bytes` from the VM's size: data the state no longer holds.
    public void shrink(long bytes) {
        size -= bytes;
    }

    /// Changes the VM's size from `before` bytes to `after`, for a write that replaces data of `before` bytes by
    /// data of `after`: grows it, and traps before the write, if `after` is the larger.
    ///
    /// @throws be.imgn.script.ScriptTrap `vm size exceeded`
    public void replace(long before, long after) {
        change(after - before);
    }

    /// Changes the VM's size by `bytes`, the change of a write, or of the writes of one store, that adds or drops
    /// data: grows it, and traps before the write, if `bytes` is positive (design VS4). A store of several scalars
    /// sums their changes and checks them once, before its first write, so that it happens whole or not at all
    /// (design 9).
    ///
    /// @throws be.imgn.script.ScriptTrap `vm size exceeded`
    public void change(long bytes) {
        if (bytes > 0) {
            grow(bytes);
        } else {
            size += bytes;
        }
    }

    /// Changes the VM's size by `bytes`, positive or negative, without a check: a change the host makes (an
    /// installation's cells, a host variable it writes), which a script's next growth is checked against.
    public void adjust(long bytes) {
        size += bytes;
    }

    /// Returns the VM's size: the bytes of its live script data, in the model of design VS1.
    public long size() {
        return size;
    }

    /// Sets the VM's size to `walked`, the size the walk of its state found (design VS5), and ends a suspension of
    /// its maximum ([#suspendSizeCap()]): what a recount, a restore and a reload do.
    public void resetSize(long walked) {
        size = walked;
        sizeCapSuspended = false;
        sizeCap = maxVmSize;
    }

    /// Suspends the VM's maximum size until [#resetSize(long)]: the phase of a restore or a reload that builds the
    /// objects of a save, whose size the walk sets once they are attached, so that a save over the maximum is
    /// restored and traps at its first growth instead (design VS4, MS6).
    public void suspendSizeCap() {
        sizeCapSuspended = true;
        sizeCap = Long.MAX_VALUE;
    }

    /// Returns whether the VM's maximum size is suspended ([#suspendSizeCap()]).
    public boolean sizeCapSuspended() {
        return sizeCapSuspended;
    }

    /// Returns the size of `value` if it is a string: [#STRING_BYTES] and [#BYTES_PER_UNIT] per UTF-16 unit; 0
    /// for anything else (design VS1).
    public static long stringBytes(@Nullable Object value) {
        return value instanceof String text ? STRING_BYTES + (long) BYTES_PER_UNIT * text.length() : 0;
    }

    /// Returns what one reference to `value` held by the state counts in the VM's size (design VS1): a string's
    /// [#stringBytes(Object)], a frozen copy's deep size; 0 for anything else, since a mortal counted object
    /// counts its own bytes once, wherever it is held, and an installation constant counts with its installation.
    public static long referenceBytes(@Nullable Object value) {
        if (value instanceof Counted counted) {
            return counted.frozenBytes();
        }
        return stringBytes(value);
    }

    /// Stores `value` in `cell`, a `string` variable's, in a VM metered by `meter`: the metered twin of
    /// [StringCell#set(String)], which generated code calls with the meter last (design VS2).
    ///
    /// @throws be.imgn.script.ScriptTrap `vm size exceeded`, before the store
    public static void setString(StringCell cell, String value, Meter meter) {
        meter.replace(stringBytes(cell.get()), stringBytes(value));
        cell.set(value);
    }

    /// Stores `value` in `cell`, a variable's whose value may count in the VM's size ([#referenceBytes(Object)]:
    /// a string, a frozen copy), in a VM metered by `meter`: the metered twin of [ReferenceCell#set(Object)]
    /// (design VS2).
    ///
    /// @throws be.imgn.script.ScriptTrap `vm size exceeded`, before the store
    public static void setReference(ReferenceCell cell, @Nullable Object value, Meter meter) {
        meter.replace(referenceBytes(cell.get()), referenceBytes(value));
        cell.set(value);
    }

    /// Returns the bytes of the data `cell`, a cell of a module or host variable, holds: its width, and what its
    /// reference counts (design VS1).
    public static long cellBytes(Object cell) {
        if (cell instanceof StringCell text) {
            return REFERENCE_BYTES + stringBytes(text.get());
        }
        if (cell instanceof ReferenceCell reference) {
            return REFERENCE_BYTES + referenceBytes(reference.get());
        }
        return cellWidth(cell);
    }

    /// Returns the width of `cell`, a cell of a module or host variable, without the string it may hold.
    public static int cellWidth(Object cell) {
        if (cell instanceof StringCell || cell instanceof ReferenceCell) {
            return REFERENCE_BYTES;
        }
        if (cell instanceof I64Cell) {
            return LONG_BYTES;
        }
        return cell instanceof BoolCell ? BOOL_BYTES : INT_BYTES;
    }
}
