package be.imgn.script;

/// The limits a VM enforces on each call into it, so that an untrusted script cannot freeze the game. Limits
/// exist only in an engine built with metering ([Engine.Builder#metering(boolean)]): the default engine runs
/// its scripts without the checks they need, and accepts only [#NONE]. A host that runs untrusted mods builds a
/// metered engine, and sets limits on it or on each VM:
///
/// ```java
/// var engine = Engine.builder()
///         .metering(true)
///         .limits(ResourceLimits.DEFAULT
///                 .withExecutionBudget(5_000_000)
///                 .withAllocationBudget(16 << 20)
///                 .withMaxVmSize(64 << 20))
///         .build();
/// ```
///
/// **What a metered engine guarantees.** A call (a host's call of a function, a handle, a snippet, an event
/// raise, a module's installation) that exceeds a limit ends in a [ScriptTrap] naming it, the VM consistent and
/// usable, as after any trap. Re-entering the VM from Java during a call (a callback, a host function calling
/// back) shares the call's budget, so that no script can multiply it.
///
/// **What it costs.** Metered code checks the budget at the entry of the functions that are recursive or called
/// indirectly, at the head of large branches and once per chunk of loop iterations: about 2 ns per call of such
/// a function, and a few percent on loops, even with every limit off.
///
/// **Call depth.** Depth is counted in units of 128 bytes of interpreted thread stack: each call adds its frame's
/// units, and the adapter frames of the path it takes (a function value, another module's function, an entry from
/// Java, an event dispatch), so that a recursion traps before the stack runs out, whatever path it takes. A thread
/// whose stack is `T` bytes is safe with a call depth of at most `(T − 128 KB) / 128 / 1.25` units: 128 KB for
/// the frames below the first script frame, and a quarter of margin. The default, 4,096 units, fits the 1 MB stack
/// of x64 Linux and Windows (5,734 units by the rule). A host whose threads run scripts on smaller stacks lowers it
/// by the rule (2,457 units for 512 KB); one whose scripts recurse deeply raises it, and its threads' stack size
/// with it. What one level of a recursion takes, for a function with one local:
///
/// | One level of a recursion through | Units | Levels under the default |
/// |---------------------------------|-------|--------------------------|
/// | a direct call | 3 | 1,365 |
/// | a direct call of a function with 60 locals | 7 | 585 |
/// | a lambda called through a function value | 7 | 585 |
/// | a named function called through a function value | 6 | 682 |
/// | another module's function, calling back through a function value | 12 | 341 |
/// | a Java method calling the function back | 18 | 227 |
/// | a handler raising its own event | 16 | 256 |
/// | a handler whose host function raises its event | 28 | 146 |
///
/// Each component must be positive, but the allocation budget, which may be 0; [#UNLIMITED] (or [Integer#MAX_VALUE]
/// for an `int` component) means no limit.
///
/// @param executionBudget the steps one call may take: a step is about 256 bytes of straight-line script
///     code, or one iteration of a small loop body; a million steps is about 0.3 to 1 ms of tight script code
/// @param callDepth the nesting of script calls, in units of 128 bytes of interpreted stack (see Call depth above):
///     a metered function counts its own frame, those of the functions it calls directly that need no check of
///     their own, and the path it was called through; an entry from Java counts 12 units and an event dispatch 10;
///     a recursion deeper than this traps with [TrapKind#CALL_DEPTH_EXCEEDED] before the thread's stack runs out
/// @param allocationBudget the bytes one call may allocate for script data (strings, collections, function values,
///     subscriptions), in a model that charges each allocation before it is made, at least what it allocates: a
///     call that would pass it traps with [TrapKind#ALLOCATION_BUDGET_EXCEEDED]. Each share has the whole budget:
///     a call from the host, and in a raise or a tick from the host each module whose handlers or coroutines
///     run. 0 makes every charge trap: a call, a handler or a coroutine that charges any byte traps before it
///     allocates, which asserts that a frame allocates no script data ([Vm#allocatedBytes()] counts the bytes
///     instead)
/// @param maxCollectionLength the most elements one array, list or map a script creates may hold: an operation
///     that would pass it traps with [TrapKind#COLLECTION_TOO_LARGE] before it changes anything
/// @param maxStringLength the most UTF-16 units of one string a script creates: an operation that would build a
///     longer one traps with [TrapKind#STRING_TOO_LARGE] before it builds it
/// @param maxSubscriptions the most active subscriptions one module owns, all events together (the module whose
///     code calls `subscribe`): a `subscribe` that would pass it traps with [TrapKind#TOO_MANY_SUBSCRIPTIONS]
///     before it changes anything, so that what one event raise scans stays bounded; [Integer#MAX_VALUE] for no
///     limit
/// @param maxCoroutines the most live coroutines one module has started (the module whose code runs `start`,
///     whatever module declares the coroutine function): a `start` that would pass it traps with
///     [TrapKind#TOO_MANY_COROUTINES] before it creates the coroutine, so that what one tick resumes stays
///     bounded; [Integer#MAX_VALUE] for no limit
/// @param maxVmSize the bytes of live script data the VM may hold at any moment ([Vm#size()]), in a model of
///     what the data takes: a write that would pass it traps with [TrapKind#VM_SIZE_EXCEEDED] and changes
///     nothing, so that a script grows neither the VM nor its save without bound. The model counts a handle,
///     a `Coroutine` or a `Subscription`, as the 8 bytes of the place that holds it, whatever it refers to: a
///     handle of an ended coroutine weighs 24 bytes of heap, 3 times what the size counts for it (a cancelled
///     subscription about 8 times), so the heap a script holds through handles is bounded by a constant factor
///     of this size, not by the size itself
/// @since 0.1.0
public record ResourceLimits(
        long executionBudget,
        long allocationBudget,
        int callDepth,
        int maxCollectionLength,
        int maxStringLength,
        int maxSubscriptions,
        int maxCoroutines,
        long maxVmSize) {

    /// The value of a `long` component that sets no limit.
    ///
    /// @since 0.1.0
    public static final long UNLIMITED = Long.MAX_VALUE;

    /// The longest array, list, map or string a script may create unless a limit says less: the largest array the
    /// JVM allocates. A map holds at most 2^29 entries whatever its limit.
    private static final int LONGEST = Integer.MAX_VALUE - 8;

    /// The subscriptions one module may own unless a limit says otherwise.
    private static final int DEFAULT_SUBSCRIPTIONS = 65_536;

    /// The live coroutines one module may have started unless a limit says otherwise.
    private static final int DEFAULT_COROUTINES = 65_536;

    /// No limit at all: the only limits an engine without metering accepts.
    ///
    /// @since 0.1.0
    public static final ResourceLimits NONE = new ResourceLimits(
            UNLIMITED, UNLIMITED, Integer.MAX_VALUE, LONGEST, LONGEST, Integer.MAX_VALUE, Integer.MAX_VALUE, UNLIMITED);

    /// The limits of a VM of a metered engine unless the host sets others: an unlimited execution budget, a call
    /// depth of 4,096 units, which keeps a recursion from overflowing a thread stack of 1 MB, an unlimited
    /// allocation budget and VM size, the longest collections and strings (2,147,483,639 elements and units),
    /// 65,536 subscriptions and 65,536 live coroutines per module.
    ///
    /// @since 0.1.0
    public static final ResourceLimits DEFAULT = new ResourceLimits(
            UNLIMITED, UNLIMITED, 4096, LONGEST, LONGEST, DEFAULT_SUBSCRIPTIONS, DEFAULT_COROUTINES, UNLIMITED);

    /// Creates limits.
    ///
    /// @throws IllegalArgumentException if a component is not positive, or the allocation budget is negative
    /// @since 0.1.0
    public ResourceLimits {
        if (executionBudget <= 0) {
            throw new IllegalArgumentException("executionBudget must be positive: " + executionBudget);
        }
        if (allocationBudget < 0) {
            throw new IllegalArgumentException("allocationBudget must not be negative: " + allocationBudget);
        }
        if (callDepth <= 0) {
            throw new IllegalArgumentException("callDepth must be positive: " + callDepth);
        }
        if (maxCollectionLength <= 0) {
            throw new IllegalArgumentException("maxCollectionLength must be positive: " + maxCollectionLength);
        }
        if (maxStringLength <= 0) {
            throw new IllegalArgumentException("maxStringLength must be positive: " + maxStringLength);
        }
        if (maxSubscriptions <= 0) {
            throw new IllegalArgumentException("maxSubscriptions must be positive: " + maxSubscriptions);
        }
        if (maxCoroutines <= 0) {
            throw new IllegalArgumentException("maxCoroutines must be positive: " + maxCoroutines);
        }
        if (maxVmSize <= 0) {
            throw new IllegalArgumentException("maxVmSize must be positive: " + maxVmSize);
        }
    }

    /// Returns these limits with the execution budget `steps`.
    ///
    /// @param steps the steps one call may take, or [#UNLIMITED]
    /// @return the new limits
    /// @throws IllegalArgumentException if `steps` is not positive
    /// @since 0.1.0
    public ResourceLimits withExecutionBudget(long steps) {
        return new ResourceLimits(
                steps,
                allocationBudget,
                callDepth,
                maxCollectionLength,
                maxStringLength,
                maxSubscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the allocation budget `bytes`.
    ///
    /// @param bytes the bytes one call may allocate, 0 for none, or [#UNLIMITED]
    /// @return the new limits
    /// @throws IllegalArgumentException if `bytes` is negative
    /// @since 0.1.0
    public ResourceLimits withAllocationBudget(long bytes) {
        return new ResourceLimits(
                executionBudget,
                bytes,
                callDepth,
                maxCollectionLength,
                maxStringLength,
                maxSubscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the call depth `units`.
    ///
    /// @param units the nesting of script calls allowed, in units of 128 bytes of interpreted stack, or
    ///     [Integer#MAX_VALUE] for no limit
    /// @return the new limits
    /// @throws IllegalArgumentException if `units` is not positive
    /// @since 0.1.0
    public ResourceLimits withCallDepth(int units) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                units,
                maxCollectionLength,
                maxStringLength,
                maxSubscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the longest collection `elements`.
    ///
    /// @param elements the most elements of one array, list or map a script creates, at most
    ///     2,147,483,639 in effect
    /// @return the new limits
    /// @throws IllegalArgumentException if `elements` is not positive
    /// @since 0.1.0
    public ResourceLimits withMaxCollectionLength(int elements) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                callDepth,
                elements,
                maxStringLength,
                maxSubscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the longest string `units`.
    ///
    /// @param units the most UTF-16 units of one string a script creates, at most 2,147,483,639 in effect
    /// @return the new limits
    /// @throws IllegalArgumentException if `units` is not positive
    /// @since 0.1.0
    public ResourceLimits withMaxStringLength(int units) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                callDepth,
                maxCollectionLength,
                units,
                maxSubscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the VM size `bytes`.
    ///
    /// @param bytes the bytes of live script data the VM may hold, or [#UNLIMITED]
    /// @return the new limits
    /// @throws IllegalArgumentException if `bytes` is not positive
    /// @since 0.1.0
    public ResourceLimits withMaxVmSize(long bytes) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                callDepth,
                maxCollectionLength,
                maxStringLength,
                maxSubscriptions,
                maxCoroutines,
                bytes);
    }

    /// Returns these limits with the most subscriptions one module may own `subscriptions`.
    ///
    /// @param subscriptions the most active subscriptions one module owns, or [Integer#MAX_VALUE] for no limit
    /// @return the new limits
    /// @throws IllegalArgumentException if `subscriptions` is not positive
    /// @since 0.1.0
    public ResourceLimits withMaxSubscriptions(int subscriptions) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                callDepth,
                maxCollectionLength,
                maxStringLength,
                subscriptions,
                maxCoroutines,
                maxVmSize);
    }

    /// Returns these limits with the most live coroutines one module may have started `coroutines`.
    ///
    /// @param coroutines the most live coroutines one module has started, or [Integer#MAX_VALUE] for no limit
    /// @return the new limits
    /// @throws IllegalArgumentException if `coroutines` is not positive
    /// @since 0.1.0
    public ResourceLimits withMaxCoroutines(int coroutines) {
        return new ResourceLimits(
                executionBudget,
                allocationBudget,
                callDepth,
                maxCollectionLength,
                maxStringLength,
                maxSubscriptions,
                coroutines,
                maxVmSize);
    }
}
