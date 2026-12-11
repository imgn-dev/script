# Milestone 6 benchmarks

Measured on 2026-12-11 with JMH 1.37 (`script-benchmarks`), with `-prof gc`: time per call (`AverageTime`), three
forks, each with five warm-up and five measured iterations of one second, as design 15 asks under M4's noise rule. The
seven benchmark classes of design 15 take about thirteen minutes, the reruns of the earlier classes about twenty. As in
M2 to M5, the benchmarks run on the class path of the built jars:

```
./mvnw -B -pl script-benchmarks -am package -DskipTests
java -cp script/target/script-0.1.0-SNAPSHOT.jar:script-benchmarks/target/script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main \
    '^be.imgn.script.benchmarks.(FunctionValue|RemoveWhere|Sort|Event|Module|Lambda|JavaCallback)Benchmark\.' \
    -f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc -rf json -rff <file>
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1 from
the local repository. The reruns use the same command with `(CallOverhead|Bridge|StructArray|List|Map|CopyOnWrite)`,
and `SnippetBenchmark` runs with its own annotations and `-prof gc`, as M2 and M5 ran it. Every pair with an interval
wider than 5% of its score ran again with `-f 5`, and its tables give that run: `callMegamorphic` (16.7%: one fork of
three at 70.8 µs, the others at 53.9 and 55.8), `sortBy` (its Java baseline, 5.7%), the `removeWhere` trio (its
reported `removeIf`, 9.0%), and among the reruns `update`, `smallLoops`, the `addStructs` trio, `lookupString` and
`CallOverheadBenchmark`.

Machine: a Linux container (aarch64, 10 cores, 7.7 GB) on an Apple silicon Mac, the same as for M2 to M5, with nothing
else running during the measurements; not a quiet benchmark machine. JDK: Temurin 25.0.5.1+2 LTS, default flags (G1).
The figures compare code paths on one machine; they are not absolute targets.

**Reading the tables.** Times are per call of the benchmark method; the error is JMH's 99.9% interval. Allocation is
`gc.alloc.rate.norm` per call; "none" means below 0.5 B/op. The **ratio** is the noise rule's: the lower bound of the
script's interval divided by the upper bound of the baseline's, so a threshold is missed only when it is missed with
the intervals taken in the script's favour.

## Summary

| Benchmark                                | Script (ns/op)        | Baseline (ns/op)        | Ratio | Threshold      | Script allocation | Verdict    |
|------------------------------------------|-----------------------|-------------------------|-------|----------------|-------------------|------------|
| `FunctionValueBenchmark.callMegamorphic` | 54,256.5 ± 711.7      | 37,924.9 ± 493.8        | 1.39  | ≤ 1.50, 0 B/op | none              | met        |
| `FunctionValueBenchmark.callMonomorphic` | 38,188.5 ± 281.7      | 3,313.4 ± 30.6          | 11.34 | reported       | none              | —          |
| `RemoveWhereBenchmark.inlined`           | 64,059.4 ± 484.1      | 18,358.1 ± 294.6        | 3.41  | ≤ 1.25, 0 B/op | none              | **missed** |
| `SortBenchmark.sortBy`                   | 1,810,467 ± 11,740    | 2,555,135 ± 254,675     | 0.64  | ≤ 1.50, 0 B/op | none (see Sorts)  | met        |
| `SortBenchmark.sortInts`                 | 657,768.9 ± 4,537.8   | 332,224.8 ± 3,726.6     | 1.94  | ≤ 1.10, 0 B/op | none (see Sorts)  | **missed** |
| `EventBenchmark.dispatch`                | 47.872 ± 0.976        | 49.000 ± 1.114          | 0.94  | ≤ 2.00, 0 B/op | none              | met        |
| `EventBenchmark.dispatchMortal`          | 51.916 ± 0.666        | 49.000 ± 1.114          | 1.02  | reported       | none              | —          |
| `ModuleBenchmark.crossModuleCall`        | 3,322.8 ± 29.4        | 3,317.1 ± 28.4          | 0.98  | ≤ 1.10, 0 B/op | none              | met        |
| `LambdaBenchmark.scoped`                 | 5,496.6 ± 72.1        | 828.4 ± 2.3             | 6.53  | ≤ 1.25, 0 B/op | none              | **missed** |
| `LambdaBenchmark.create`                 | 12.099 ± 0.425        | 2.625 ± 0.123           | 4.25  | B/op reported  | 72 B (Java 24 B)  | —          |
| `JavaCallbackBenchmark.call`             | 5,758.5 ± 97.1        | 313.8 ± 4.9             | 17.77 | reported       | none              | —          |

Four of seven thresholds are met. Events dispatch as fast as Java's loop over ten lambdas, a cross-module call costs
what a call in the module costs, and `sortBy` beats `ArrayList.sort` of records. A call through one of four function
values costs 5.4 ns against Java's 3.8 ns megamorphic interface call, within the 1.5× of design 15. Three time
thresholds are missed: `removeWhere`, `sort()` of an `Array<i32>`, and the scoped lambda. None of them allocates: every
allocation threshold is met. The misses are findings for the implementation review; their causes are under Missed
thresholds. The reruns of M2, M4 and M5 match their recorded numbers, but for `vm.evaluate` of a cached text, 3 ns
slower (see Reruns).

## Missed thresholds

**`RemoveWhereBenchmark.inlined`** (ratio 3.41 against ≤ 1.25): 64.1 ± 0.5 µs against 18.4 ± 0.3 µs for a round
that removes 5,000 of 10,000 elements and adds 5,000; no allocation at steady capacity. JFR's execution samples (one
fork) put the time in the removal, not in the refill: `Columns.swapEntries` 15, `ColumnStorage.markForRemoval` 10,
`removeMarked` 5, against 9 for the generated function (the inlined predicate and the 5,000 `add`s) and 2 for
`appendSlot` and the columns. Design 4.2 runs `removeWhere` in two passes: the predicate's pass calls
`markForRemoval(index, removed)` for every element, a call that checks the marks' size and writes one bit, then
`removeMarked` compacts. The compaction moves each kept element with `swapEntries`, which walks the column arrays of
each of the five kinds of the shape and swaps, two reads and two writes per column, where the Java baseline copies
three fields of three known arrays in one pass. The swap is what keeps the removed elements' counted objects
reachable until their release (R8); for a struct without counted fields a copy would do. As for M5's `swapRemove`, a
compaction specialised per shape, or a copy instead of a swap for the uncounted columns, would close most of the gap;
both change design 4.2's runtime split, left to the review.

**`SortBenchmark.sortInts`** (ratio 1.94 against ≤ 1.10): 657.8 ± 4.5 µs against 332.2 ± 3.7 µs for refilling and
sorting 10,000 `i32`s. `sort()` is design 4.2's stable merge sort: `KeySort` computes the order in the shape's scratch
arrays, comparing through the keys' column with `Integer.compare`, then `Columns.permuteInts` permutes the column into
it (JFR: `KeySort.merge` 22 samples, `Integer.compare` 16, `permuteInts` 2). Java's `Arrays.sort(int[])` is a
dual-pivot quicksort in place. For `i32` elements stability cannot be observed (equal elements are equal), so sorting
the column itself with `Arrays.sort` would give the same result; whether `sort()` of a single `i32` or `f32` column
should do so (`f32` would need the total order of 6.3, which `Arrays.sort(float[])` also uses) is for the review.
`sortBy`, which sorts structs by a key, is faster than Java (0.64), since it moves no objects.

**`LambdaBenchmark.scoped`** (ratio 6.53 against ≤ 1.25): 5,496.6 ± 72.1 ns against 828.4 ± 2.3 ns for 1,000 calls
of a capturing lambda. The scoped value itself costs nothing measurable: no allocation, one arena entry per frame.
The cost is the call: each `weight(i)` is an `invokeExact` of the value's target, a method handle that is not a
constant, so HotSpot does not inline it (design 15's risk). JFR's samples are in the handle's invokers
(`invokeExact_MT` 9, `invokeStatic` 3, `checkCustomized` 3, `checkExactType` 1) and in the reads of the captures and
the list (`checkIndex` 3, `Columns.floating` 2, `floatArray` and `referenceArray` 1 each). The same cost shows in
`callMonomorphic`: 3.8 ns per call through one value, against 0.33 ns for a Java lambda that C2 inlines; the scoped
lambda adds about 1.7 ns of capture and element reads. Java's baseline inlines the helper and the lambda, and escape
analysis removes the lambda's allocation (none measured). Design 15 names the remedy, an inline cache keyed on the
slot, which is not part of M6.

## Function values

`FunctionValueBenchmark`, 10,000 calls per benchmark call. `callMegamorphic` reads `operations[i % 4]`, a module
variable's `List<fn(i32) -> i32>` of four capture-free lambdas, and calls it; the baseline does the same with an
`IntUnaryOperator[]` of four lambdas. `callMonomorphic` calls one value held by a module variable, against one lambda
held by a non-final field.

| Benchmark                                  | Time (ns/op)        | Ratio | Threshold      | Verdict |
|--------------------------------------------|---------------------|-------|----------------|---------|
| script `callMegamorphic` (`-f 5`)          | 54,256.5 ± 711.7    | 1.39  | ≤ 1.50, 0 B/op | met     |
| Java `IntUnaryOperator[]` (`-f 5`)         | 37,924.9 ± 493.8    |       |                |         |
| script `callMonomorphic`                   | 38,188.5 ± 281.7    | 11.34 | reported       | —       |
| Java lambda                                | 3,313.4 ± 30.6      |       |                |         |

Allocation: none for all four. The three-fork run measured `callMegamorphic` at 60,171.5 ± 10,055.6 ns (one fork at
70.8 µs) against 37,400.2 ± 658.7 ns, a ratio of 1.32; the five-fork run above has no outlier. A call through a value
is 5.4 ns in the megamorphic loop and 3.8 ns in the monomorphic one: both are the uninlined `invokeExact` (see the
scoped lambda), whereas Java's megamorphic interface call is 3.8 ns and its monomorphic one is inlined.

## Removal

`RemoveWhereBenchmark`: a list of 10,000 `Unit { hp: i32, x: f32, y: f32 }` whose `hp` is the round in which each
element dies. Each call starts a round, removes the elements with `units.removeWhere(fn(p) => p.hp <= now)` (`now`
a local the inlined lambda captures), then adds elements that die two rounds later until the list holds 10,000
again. Every element lives two rounds, so each call removes the older half, at the front, moves the 5,000 survivors
to the front and adds 5,000, at a steady capacity. The baseline does the same on a hand-written structure of arrays
(`int[]`, two `float[]`, compacted in one pass); `ArrayList.removeIf` over records, refilled with new records, is
reported.

| Benchmark (`-f 5`)               | Time (ns/op)        | Allocated (B/op) | Ratio | Threshold      | Verdict |
|----------------------------------|---------------------|------------------|-------|----------------|---------|
| script `removeWhere`, inlined    | 64,059.4 ± 484.1    | none             | 3.41  | ≤ 1.25, 0 B/op | missed  |
| Java columns                     | 18,358.1 ± 294.6    | none             |       |                |         |
| reported: `ArrayList.removeIf`   | 113,154.5 ± 8,100.4 | 121,289          | 0.53  |                |         |

The script's 0.45 B/op is JMH's per-iteration bookkeeping spread over the calls (about 7 KB per iteration, as in every
benchmark of this page), below 0.5. The three-fork run: 63,741.3 ± 645.3 against 18,154.8 ± 210.2 ns (3.44). The cause
of the miss is under Missed thresholds. `removeIf` over records is slower than the script and allocates the 5,000
new records of the refill.

## Sorts

`SortBenchmark`, 10,000 elements, drawn from the same linear congruential generator in both languages. `sortBy`
sorts a list of `Target { id: i32, distance: f32, angle: f32 }` with `sortBy(fn(t) => t.distance)`, then back into
the order of the ids with `sortBy(fn(t) => t.id)`, so that each call sorts two unordered lists, one by an `f32` key
and one by an `i32` key; the baseline sorts an `ArrayList` of records with `Comparator.comparingDouble` and
`Comparator.comparingInt`. `sortInts` copies 10,000 numbers into an `Array<i32>` (a `for` loop over the array) and
calls `sort()`; the baseline copies them into an `int[]` with the same loop and calls `Arrays.sort`.

| Benchmark                       | Time (ns/op)           | Allocated (B/op) | Ratio | Threshold      | Verdict |
|---------------------------------|------------------------|------------------|-------|----------------|---------|
| script `sortBy` (`-f 5`)        | 1,810,467.4 ± 11,740.1 | none (12.6)      | 0.64  | ≤ 1.50, 0 B/op | met     |
| Java `ArrayList.sort` (`-f 5`)  | 2,555,135.2 ± 254,675.3| 120,482          |       |                |         |
| script `sortInts`               | 657,768.9 ± 4,537.8    | none (4.6)       | 1.94  | ≤ 1.10, 0 B/op | missed  |
| Java `Arrays.sort`              | 332,224.8 ± 3,726.6    | none (2.3)       |       |                |         |

**Allocation.** `gc.alloc.rate.norm` reports 12.6 and 4.6 B/op for the script and 2.3 for `Arrays.sort`: the same
7 KB per one-second iteration, JMH's bookkeeping, spread over 550, 1,520 and 3,010 calls. A run with iterations of ten
seconds (one fork) reports 1.28 and 0.46 B/op, a tenth, so no call allocates; step 13's `AllocationProbe` measures
`sortBy` and `sort` at 0 bytes per call as well. `ArrayList.sort` allocates TimSort's merge buffers at each sort.

The Java baseline of `sortBy` is noisy (5.7% with three forks, 10.0% with five: its forks range from 2.14 to 2.89 ms,
by where the collector runs); the script is faster in every fork. The three-fork run: 1,811,663.4 ± 19,744.2 against
2,744,229.2 ± 155,839.5 ns (0.62). `sortBy` writes each key once into a scratch column and permutes the struct's
columns, so it compares `float`s and `int`s and moves no object; `Comparator.comparingDouble` boxes nothing, but
TimSort moves references and calls the key accessor through the comparator at each comparison.

## Events

`EventBenchmark`: one raise from the host, through the `Raise` implementation `vm.event` returns, of `hit(i32, i32)`,
handled by ten capture-free lambdas the module's initialiser subscribed, each adding to or subtracting from the module
variable `total`; `dispatchMortal` raises `struck(i32, i32)`, whose ten lambdas each capture an `i32`. The baseline
calls ten different lambdas of a `List<IntBinaryOperator>` in an indexed loop and adds their results to a field.

| Benchmark                      | Time (ns/op)    | Ratio | Threshold      | Verdict |
|--------------------------------|-----------------|-------|----------------|---------|
| script `dispatch`              | 47.872 ± 0.976  | 0.94  | ≤ 2.00, 0 B/op | met     |
| script `dispatchMortal`        | 51.916 ± 0.666  | 1.02  | reported       | —       |
| Java `List<IntBinaryOperator>` | 49.000 ± 1.114  |       |                |         |

Allocation: none for all three. The raise is a host entry (about 3.5 ns, `CallOverheadBenchmark`) and ten calls
through function values, about 4.4 ns each, which is what Java's megamorphic call to ten lambdas costs. Mortal handlers
cost 4 ns more per raise, 0.4 ns per handler: the reads of their captures and one more operation in their bodies;
the dispatch protects each entry for both kinds.

## Modules

`ModuleBenchmark`: the modules `game` and `rules`, loaded together with `loadAll`; `game` imports `rules`. Each call
runs 10,000 calls of `rules.damage(i, 1)`, an exported function of two `i32`s, through the exporting installation's
script call site; the baseline calls the same function declared in `game`.

| Benchmark                  | Time (ns/op)    | Ratio | Threshold      | Verdict |
|----------------------------|-----------------|-------|----------------|---------|
| script `crossModuleCall`   | 3,322.8 ± 29.4  | 0.98  | ≤ 1.10, 0 B/op | met     |
| script, same module        | 3,317.1 ± 28.4  |       |                |         |

Allocation: none for both. 0.33 ns per loop step: as the equal times show, C2 inlines the call through the script
call site as it inlines the call in the module.

## Lambdas

`LambdaBenchmark`. `scoped`: the frame function `scoped(scale)` makes a local list (`let values = weights`, 1,000
`f32`s) and a local `f32`, and passes `fn(i) => values[i] * factor` to the helper `sumOver(count, weight)`, which
calls it for each index; the baseline is the same helper in Java taking a capturing lambda over a `float[]`. `create`:
each call stores `fn() => first + second`, capturing two `i32`s, into a module variable and calls it; the baseline
stores a Java lambda capturing two `int`s into a field and calls it.

| Benchmark           | Time (ns/op)     | Allocated (B/op) | Ratio | Threshold      | Verdict |
|---------------------|------------------|------------------|-------|----------------|---------|
| script `scoped`     | 5,496.6 ± 72.1   | none             | 6.53  | ≤ 1.25, 0 B/op | missed  |
| Java helper         | 828.4 ± 2.3      | none             |       |                |         |
| script `create`     | 12.099 ± 0.425   | 72               | 4.25  | B/op reported  | —       |
| Java lambda         | 2.625 ± 0.123    | 24               |       |                |         |

A stored lambda allocates 72 bytes, its value and one `int[]` of two captures, as design 2.2 says and as step 13's
`AllocationProbe` measures (its stored lambda, with one `i32` and one list captured, takes 96 bytes: two capture
arrays). The Java lambda is one object of 24 bytes holding its two `int`s. The script's 12.1 ns include the host entry
of `vm.function` (about 3.5 ns) and the release of the value the store replaces.

## Java callbacks

`JavaCallbackBenchmark`: the module passes `fn(x) => x + 1` to the host method `callbacks.keep(IntUnaryOperator)`,
which keeps the proxy the engine made; each benchmark call is a Java loop of 1,000 calls of it, against a Java lambda
held by a non-final field.

| Benchmark        | Time (ns/op)     | Per call (ns) | Allocated (B/op) |
|------------------|------------------|---------------|------------------|
| script callback  | 5,758.5 ± 97.1   | 5.76          | none             |
| Java lambda      | 313.8 ± 4.9      | 0.31          | none             |

Reported only, as design 15 says: each call through the proxy is a host entry, 5.8 ns, against 3.6 ns for an
exported function through `vm.function` (`CallOverheadBenchmark`), whose implementation is a proxy too. The
2.2 ns more are the adapter between the interface and the function value, which calls the value's target through
`invokeExact`; not profiled further. C2 inlines the Java lambda.

## Reruns

Each rerun ran on this milestone's jars with the same settings as its last recorded run; where a rerun looked slower
than its record, the same benchmarks also ran on jars built from M5's last commit (`650544d`, extracted and built in
a scratch directory with `-Pfast`, nothing installed) in the same session, to separate the code from the machine's
state. M6 changes no host entry and no collection path but through `Counted` (design F11 rule 9: an immortal retain
costs one test more); no rerun loop retains or releases a function value.

**Host entry, snippets and bridges** (`CallOverheadBenchmark` and `SnippetBenchmark`, last recorded in M2 and rerun
in M5; `BridgeBenchmark`, M4 and M5):

| Benchmark                                   | M6 (ns/op)       | M5 recorded     | Earlier record      | M6 allocation |
|---------------------------------------------|------------------|-----------------|---------------------|---------------|
| call: script, through `vm.function` (`-f 5`)| 3.560 ± 0.030    | 3.641 ± 0.102   | 3.142 ± 0.015 (M2)  | none          |
| call: Java static method, through a proxy   | 3.184 ± 0.046    | 3.234 ± 0.075   | 3.143 ± 0.025 (M2)  | none          |
| call: Java static method, direct            | 0.579 ± 0.028    | 0.550 ± 0.007   | 0.557 ± 0.036 (M2)  | none          |
| bridge: `vec3` through `f$host`             | 5.947 ± 0.121    | 5.935 ± 0.080   | 5.431 ± 0.100 (M4)  | 24 B          |
| bridge: three `f32`, one `f32`              | 3.965 ± 0.074    | 3.919 ± 0.064   | 3.589 ± 0.024 (M4)  | none          |
| bridge: Java, direct on `Vec3`              | 2.211 ± 0.073    | 2.167 ± 0.071   | 2.229 ± 0.071 (M4)  | 24 B          |
| snippet: cached handle                      | 4.514 ± 0.043    | 4.519 ± 0.038   | 3.766 ± 0.018 (M2)  | none          |
| snippet: the condition in Java              | 3.059 ± 0.045    | 3.046 ± 0.025   | 3.047 ± 0.018 (M2)  | none          |
| snippet: `vm.evaluate` of a cached text     | 29.21 ± 1.28     | 26.13 ± 0.30    | 23.1 ± 0.2 (M2)     | 24 B          |
| snippet: cold, warm VM (µs)                 | 105.0 ± 8.5      | 101.5 ± 7.1     | 94.4 ± 7.3 (M2)     | 73,473 B      |
| snippet: cold, fresh JVM (µs)               | 1,011 ± 140      | 1,028 ± 110     | 986 ± 101 (M2)      | not measurable |

The host entry, the bridges and a cached snippet handle cost what they cost in M5: M6 does not change the entry.
The cold snippet's intervals overlap M5's; it allocates 6.8 KB more (73,473 against 66,670 B/op), the compiler's larger
front end (lambdas, imports, events).

**`vm.evaluate` of a cached text is slower**: 29.21 ± 1.28 ns against M5's recorded 26.13 ± 0.30. In the same session,
M5's jars measured 27.19 ± 1.18 ns (forks at 25.75, 27.91 and 27.91 ns, allocating 0, 0 and 24 B) and M6's 30.07 ±
0.51 (forks at 30.47, 30.02 and 29.71, each 24 B). So about 2 ns of the 3 is in the code, not the machine. The code
of the path is unchanged since M5 (`VmSnippets`, `VmSnippetCache`, `SnippetKey`, `GlobalState.areCurrent` and the
cached handle's entry, whose time did not move); what changed is the JIT's treatment of it: no M6 fork removes the
cache key's allocation (`SnippetKey`, 24 B, M5's finding), where two of M5's three did, and the fork of M5 that
allocates is still 2 ns faster than M6's. The likeliest cause is inlining around the larger classes the path reaches
(`DefinitionTable` and `DefinitionRecord` gained the interfaces, publications and owners of M6); it was not profiled
further.

**Structures of arrays, lists, maps, copy on write** (M5's classes; M5's thresholds and verdicts):

| Benchmark                                | M6 script (ns/op)   | M6 Java (ns/op)     | M6 ratio | M5 script (ns/op) | M5 ratio | Threshold |
|------------------------------------------|---------------------|---------------------|----------|-------------------|----------|-----------|
| update (`-f 5`)                          | 3,688.3 ± 359.8     | 3,454.0 ± 101.6     | 0.94     | 3,606.3 ± 127.6   | 0.97     | ≤ 1.10    |
| hostUpdate                               | 3,471.3 ± 71.4      | 3,351.1 ± 37.8      | 1.00     | 3,499.7 ± 65.7    | 1.00     | ≤ 1.10    |
| sum                                      | 9,297.0 ± 90.3      | 9,385.1 ± 135.8     | 0.97     | 9,333.4 ± 105.0   | 0.99     | ≤ 1.10    |
| scale                                    | 526.7 ± 5.6         | 517.5 ± 6.6         | 0.99     | 526.3 ± 4.3       | 1.00     | ≤ 1.10    |
| nbody (ms/op)                            | 3.457 ± 0.048       | 3.448 ± 0.049       | 0.97     | 3.460 ± 0.036     | 0.98     | ≤ 1.25    |
| indexed                                  | 524.2 ± 12.9        | 518.2 ± 8.3         | 0.97     | 525.0 ± 7.7       | 1.00     | ≤ 1.50    |
| smallLoops (`-f 5`)                      | 7,077.8 ± 97.8      | 3,340.0 ± 296.1     | 1.92     | 6,906.4 ± 244.0   | 2.08     | ≤ 1.50    |
| addStructs (`-f 5`)                      | 44,729.7 ± 682.8    | 30,515.5 ± 1,460.4  | 1.38     | 44,877.9 ± 645.1  | 1.39     | ≤ 1.25    |
| swapRemove                               | 42,452.0 ± 307.7    | 23,039.9 ± 607.9    | 1.78     | 42,908.9 ± 623.1  | 1.85     | ≤ 1.25    |
| lookupInt                                | 1,421.8 ± 25.1      | 2,803.8 ± 98.7      | 0.48     | 1,429.9 ± 31.1    | 0.23     | ≤ 1.25    |
| lookupString (`-f 5`)                    | 9,544.1 ± 100.8     | 8,568.8 ± 290.4     | 1.07     | 9,534.0 ± 128.8   | 1.12     | ≤ 1.25    |
| lookupStruct                             | 3,060.1 ± 36.2      | 3,537.9 ± 49.6      | 0.84     | 3,043.1 ± 6.2     | 1.21     | ≤ 1.25    |
| insert                                   | 7,840.0 ± 171.6     | 14,738.7 ± 705.0    | 0.50     | 7,801.9 ± 119.7   | 0.53     | ≤ 1.25    |
| `CopyOnWriteBenchmark`                   | 17.485 ± 0.261      | 8.061 ± 0.100       | 2.11     | 18.467 ± 0.283    | 2.21     | ≤ 1.25    |

Every script figure is within the noise of M5's: the collections' retains, releases and protections now go through
`Counted`, and no loop of these benchmarks shows it. The allocations are M5's (none, but `addStructs` 395,480 B against
393,776 B for the Java columns, `insert` 44,792 B, `nbody`'s bookkeeping). The four thresholds M5 missed are missed
again with the same figures (`smallLoops` 1.92, `addStructs` 1.38, `swapRemove` 1.78, `CopyOnWriteBenchmark` 2.11);
the same-session runs on M5's jars measured `smallLoops` at 6,984.2 ± 246.2 against 3,260.7 ± 116.2 ns (2.00) and
`addStructs` at 44,664.5 ± 413.4 against 30,318.5 ± 1,133.5 ns (1.41), the same as M6's.

The ratios that moved moved with their Java baselines, not with the script: `lookupInt`'s `HashMap<Integer, Integer>`
ran at 2,803.8 ns against M5's 5,878.4, and `lookupStruct`'s `HashMap<Cell, Integer>` at 3,537.9 ns against 2,458.9,
now allocating 24,000 B/op, its `Cell` records no longer removed by escape analysis in these forks. The reported
`ArrayList` of `addStructs` stays noisy (46,243.4 ± 11,143.8 ns with five forks, 24%).
