# To do

Features asked for by the owner and not yet built. Remove an entry when it is done. Letters and numbers are those of
the owner's request of 2026-12-17.

## A. `i64` (must)

1. `i64`: 64-bit two's complement, a Java `long`, unboxed everywhere.
2. Literals: decimal with `_` separators, and a way to write an `i64` literal.
3. Operators `+ - * / %`, unary `-`, comparisons, `==`, compound assignments; division and remainder by zero trap.
4. Text form: `print`, interpolation, `toString`, and parsing from a string to an `Option` or `Result`.
5. Explicit conversions: `i32` to `i64` exact; `i64` to `i32` trapping with `conversion out of range`; `i64` to `f32`
   rounding; `f32` to `i64` truncating, trapping on NaN, infinity and out of range.
6. Overflow of `+ - *` (and negation) traps, identically on every machine.
7. `math` for `i64`: `abs`, `min`, `max`, `clamp`, `sign`; `mulDiv(a, b, c)` with a 128-bit intermediate, trapping
   when `c` is 0 or the result does not fit, truncating toward zero; `mulDivRound` (half up) and `mulDivCeil`;
   `pow(base, exponent)` for a non-negative `i32` exponent, trapping on overflow.
8. Usable in: constants (`const`, `defineConstant` on the engine and the VM), `let`, `var`, module and global
   variables (`GlobalVariable.getLong` and `setLong`); struct and enum fields, `Option` and `Result` payloads, `Array`,
   `List` and `Map` elements, map keys; host function parameters and results, exported function signatures
   (`vm.function`, `vm.call`), event parameters, snippet results; host arrays with `long[]` columns; records mapped as
   structs with `long` components; declared classes' `long` fields and methods as `i64`; saves, restores and reloads,
   with a migration from an `i32` variable to `i64`; `ScriptType.I64`.
9. No allocation for `i64` arithmetic, locals, fields and calls across the host boundary.

Not needed: `f64`, `i128`, unsigned types, bitwise operators on `i64`.

## B. Randomness (must)

1. An engine option that removes the built-in `random` namespace: `random.range(...)` is then a compile error with a
   code of its own.
2. With it off, `vm.save()` writes no generator state and `restore` expects none.
3. With it off, `vm.random()` throws.
4. Calls on a declared generator class stay direct and unboxed: `int`, `long` and `float` results, no allocation.
5. While the built-in generator stays for other hosts: `i64` draws (`random.range` for `i64`, a bounded draw) and
   their `VmRandom` equivalents.

## C. Modules and script files (must)

1. Module names that survive directories: the folder hierarchy as the module hierarchy (`monsters/skeleton.script` and
   `items/skeleton.script` must not collide), with script discovery in a folder.
2. Imports that follow the hierarchy: `import monsters.skeleton` or equivalent.
3. A stable installation order for a whole folder: dependency order, then path order among independent modules.
4. Diagnostics and stack traces that show the full path.

## D. Getting content out of scripts (must)

1. Read an exported `const` or `let` from the host by module and name: `i32`, `i64`, `f32`, `bool`, `string`, and
   structs with a record.
2. Collections at the boundary: `List<T>` and `Array<T>` of primitives and of record structs, as arguments of host
   functions and results of exported functions, as Java arrays or unmodifiable lists. Allocation is acceptable.
3. `Option<T>` as a nullable or `Optional` value; enums without payload as a Java enum or their name.
4. Enumerate what a module exports: names, kinds and types (`vm.inspect()` gives most of it).
5. The source location of an exported declaration: file, line and column.
6. A host function failing with a message that reads as a diagnostic at the script's call line: message and script
   position easy to extract (today: `getCause()` and the innermost frame, without a column).

## E. Time (should)

1. A clock in whole steps: `vm.advanceTick()` or `advance(long ticks)`, with `wait` able to count ticks.

## F. Allocation and performance (must)

1. A complete documented list of what allocates: entry-point calls, event raises, handler dispatch, coroutine resume,
   collection growth, string operations, struct crossings.
2. Bytes a call allocated, readable from the host in a metered VM, so a test can assert zero.
3. Warm-up control: prepare an entry point, event or snippet ahead of time, so its first use generates no class.
4. The cost of metering stated per construct, kept current.

## G. What scripts can reach (must)

1. A deny-by-default mode for declared classes, as an engine-wide switch.
2. Enumerate everything the engine offers scripts: host functions with signatures, constants, events with parameter
   types, declared classes with their visible members, structs.
3. A description string on host definitions (`defineFunction`, `declareEvent`, `declareClass`, `defineConstant`),
   returned by that enumeration.

## H. Errors and faults (should)

1. The exported function or handler at fault as a field of the trap.
2. The list of diagnostic codes shipped with the jar.

## I. Saves (should)

1. A compatibility promise across library versions: an older save restores, or fails with a distinct exception.
2. Saving a subset: choose which modules' state is saved.

## J. Delivery (must before the game's release)

1. A release on Maven Central.
2. The language reference shipped as an artifact, versioned with the code.
3. A statement that the library builds and runs without preview features on JDK 25.
