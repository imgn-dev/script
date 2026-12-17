# To do

Features asked for by the owner and not yet built. Remove an entry when it is done. Letters and numbers are those of
the owner's request of 2026-12-17.

## D. Getting content out of scripts (must)

6. The column of a trap's script position: `ScriptTrap.location()` gives the line of the innermost script frame only.
   A side table from bytecode offsets to columns would leave the classes and the hot paths unchanged, but a
   `StackTraceElement` carries no bytecode offset, and the traps built from a cause's trace (`java exception`, `call
   depth exceeded`) cannot be walked with `StackWalker` for one (design 5.6). It needs another way to find the offset
   of a frame, such as recording it in the trap where the generated code throws, which costs bytecode.

## F. Allocation and performance (must)

1. A complete documented list of what allocates: entry-point calls, event raises, handler dispatch, coroutine resume,
   collection growth, string operations, struct crossings.
2. Bytes a call allocated, readable from the host in a metered VM, so a test can assert zero.
3. Warm-up control: prepare an entry point, event or snippet ahead of time, so its first use generates no class.
4. The cost of metering stated per construct, kept current.

## I. Saves (should)

1. A compatibility promise across library versions: an older save restores, or fails with a distinct exception.
2. Saving a subset: choose which modules' state is saved.

## J. Delivery (must before the game's release)

1. A release on Maven Central.
2. The language reference shipped as an artifact, versioned with the code.
3. A statement that the library builds and runs without preview features on JDK 25.
