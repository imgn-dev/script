# Milestone 5 benchmarks

Measured on 2026-12-11 with JMH 1.37 (`script-benchmarks`), with `-prof gc`: time per call (`AverageTime`), three
forks, each with five warm-up and five measured iterations of one second, as design 14 asks under M4's noise rule. The
four benchmark classes of design 14 take about nineteen minutes, one class at a time. As in M2 to M4, the benchmarks run
on the class path of the built jars:

```
./mvnw -B -pl script-benchmarks -am package -DskipTests
java -cp script/target/script-0.1.0-SNAPSHOT.jar:script-benchmarks/target/script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main '<class>' -f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc
```

for each `<class>` of `StructArrayBenchmark`, `ListBenchmark`, `MapBenchmark` and `CopyOnWriteBenchmark`, where `$JMH`
lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1 from the local
repository. No pair of the final run had an interval wider than 5% of its score (the widest: `smallLoops`, 3.5%), so
the noise rule sent none to a rerun with `-f 5`; the `addStructs` trio ran again with `-f 5` anyway, since its reported
`ArrayList` interval was 6.9% wide (see Lists).

Machine: a Linux container (aarch64, 10 cores, 7.7 GB) on an Apple silicon Mac, the same as for M2 to M4, with nothing
else running during the measurements; not a quiet benchmark machine. JDK: Temurin 25.0.5.1+2 LTS, default flags (G1).
The figures compare code paths on one machine; they are not absolute targets.

**Reading the tables.** Times are per call of the benchmark method; the error is JMH's 99.9% interval. Allocation is
`gc.alloc.rate.norm` per call; "none" means below 0.5 B/op. The **ratio** is the noise rule's: the lower bound of the
script's interval divided by the upper bound of the baseline's, so a threshold is missed only when it is missed with
the intervals taken in the script's favour.

## Summary

| Benchmark                          | Ratio | Threshold                 | Script allocation        | Verdict |
|------------------------------------|-------|---------------------------|--------------------------|---------|
| `StructArrayBenchmark.update`      | 0.97  | ≤ 1.10, 0 B/op            | none                     | met     |
| `StructArrayBenchmark.hostUpdate`  | 1.00  | ≤ 1.10, 0 B/op            | none                     | met     |
| `StructArrayBenchmark.sum`         | 0.99  | ≤ 1.10, 0 B/op            | none                     | met     |
| `StructArrayBenchmark.scale`       | 1.00  | ≤ 1.10, 0 B/op            | none                     | met     |
| `StructArrayBenchmark.nbody`       | 0.98  | ≤ 1.25, 0 B/op            | none (see N-body)        | met     |
| `StructArrayBenchmark.indexed`     | 1.00  | ≤ 1.50, 0 B/op            | none                     | met     |
| `StructArrayBenchmark.smallLoops`  | 2.08  | ≤ 1.50, 0 B/op            | none                     | **missed** |
| `ListBenchmark.addStructs`         | 1.39  | ≤ 1.25, ≤ 1.1 × B/op      | 1.004 × the baseline's   | **missed** (time) |
| `ListBenchmark.swapRemove`         | 1.85  | ≤ 1.25, 0 B/op            | none                     | **missed** |
| `MapBenchmark.lookupInt`           | 0.23  | ≤ 1.25, 0 B/op            | none                     | met     |
| `MapBenchmark.lookupString`        | 1.12  | ≤ 1.25, 0 B/op            | none                     | met     |
| `MapBenchmark.lookupStruct`        | 1.21  | ≤ 1.25, 0 B/op            | none                     | met     |
| `MapBenchmark.insert`              | 0.53  | ≤ 1.25; B/op reported     | 44,792 B (Java 86,496 B) | met     |
| `CopyOnWriteBenchmark`             | 2.21  | ≤ 1.25, 0 B/op            | none                     | **missed** (time) |

Ten of fourteen thresholds are met. The loops over script-owned and host-owned structures of arrays run at the speed of
the same loops over `float[]` in Java, `scale` included (C2 vectorises both), and 3.9 times as fast as Java over an
array of mutable objects. Maps beat `HashMap` on `i32` keys, where Java boxes, and on insertion, and stay within the
threshold on `string` and struct keys. Four time thresholds are missed: `smallLoops`, `addStructs`, `swapRemove` and
`CopyOnWriteBenchmark`. None of them allocates or copies: every allocation threshold is met. The misses are findings
for the implementation review; their causes and what was tried are under Missed thresholds.

Three changes made during this step (plan amendments 74 to 76) moved figures before the final run: R3 no longer
protects a borrowed operand whose later operands only compute (`lookupStruct`: 10.9 µs to 3.3 µs in a one-fork probe),
`$find$n` compares the hash only for keys with a `string` (`lookupStruct` 3.32 to 3.04 µs, `lookupInt` 1.61 to
1.43 µs, between the first and the final full run), and a removal of one entry writes each column directly
(`swapRemove` 51.4 to 42.9 µs).

## Missed thresholds

**`smallLoops`** (ratio 2.08 against ≤ 1.50): 6.91 ± 0.24 µs against 3.15 ± 0.04 µs for 1,000 loops over four
`f32`s. Each inner `for var` pins its list (design 3.2): a push on the VM's pin stack before the loop and an unwind
after it, which costs about 3.4 ns per loop here, that is 3.4 µs of the 3.75 µs gap; the four-element loop body itself
costs what Java's does. What was tried, in scratch JMH emulations of the generated loop (one fork, indicative): the
pin counters alone cost nothing measurable (3.14 µs, as without a pin); a minimal stack that only stores and clears one
reference costs about 2.2 ns per loop under G1 and 1.4 ns under the Parallel collector, so G1's post-write barrier on
the reference store is about 1 ns of it; the rest is the entry's kind, the switch on it when unwinding and the
runtime hooks (`RuntimeHooks.reach`). Under the Parallel collector the benchmark itself measures 5.54 ± 0.15 µs
against 2.82 ± 0.14 µs (ratio 1.86). The emulation with only the reference store measures 5.4 µs under G1, still above
1.50 × 3.15 = 4.7 µs. The pin-stack entry is what the design requires for a pinned loop (3.2): it is what a trap
unwinds and what `VmInvariants` checks, so no optimisation removes it, and this step tried none that would. The inner
loop iterates its list in place: no copy, no allocation. The cause is the per-loop cost of pinning, which only a loop
of a handful of elements shows; a review could decide between a cheaper pin-stack entry (a design change) and a
documented exception.

**`addStructs`** (ratio 1.39 against ≤ 1.25; 1.45 with five forks): 44.9 ± 0.6 µs against 30.5 ± 1.2 µs for 10,000
`add`s of a three-`f32` struct; allocation 395,464 B against 393,776 B (1.004 ×, met). JFR's execution samples put the
time in the checks every `add` makes before it writes (the storage's pin check `requireUnpinned` and its sharing check,
design 2.3 and 4.3) and in reloading the columns after each `add` that may have grown them, more than in growth
(samples: column fetches 130, sharing check 77, pin check 45, against `copyEach` 69 and allocation 48). The Java
baseline writes three `float[]` behind one length check. Every check is one the design requires of a changing method on
a value-semantics storage (R8 and the counters of 2.3), so none was removed; the miss is the cost of a generic `add`
call per element against hand-specialised columns.

**`swapRemove`** (ratio 1.85 against ≤ 1.25): 42.9 ± 0.6 µs against 22.5 ± 0.3 µs for removing every other of 10,000
elements backwards and refilling; no allocation at steady capacity. Before this step's change, half of the time was
`System.arraycopy` and `Arrays.fill` of one entry through `Object`-typed column arrays; amendment 76 replaced them with
typed assignments and one pass that moves the last entry and neutralises it (51.4 µs to 42.9 µs; 39 µs in a scratch
emulation of the final form). What remains is the runtime's genericity: `ColumnStorage.swapRemove` walks the column
arrays of each kind of its shape, where the Java baseline assigns three fields of three known `float[]`. A removal
specialised per shape in generated code would close most of the gap; it is a design change (design 4.3 puts removal
in the runtime), left to the review.

**`CopyOnWriteBenchmark`** (ratio 2.21 against ≤ 1.25): 18.47 ± 0.28 ns against 8.02 ± 0.21 ns; the script allocates
nothing and the Java baseline 16 B (the boxed `Float` it adds). The benchmark shows what design 14 wants it to show: no
frame copies the list of 10,000 `f32`s (a copy would cost microseconds and 40 KB). The time misses because the
benchmark is a single host call: the script is entered through `vm.function`, whose host entry costs about 3.6 ns
(`CallOverheadBenchmark`, below), and the Java baseline is a direct call. A scratch emulation broke the script's
frame down as: the host entry about 3.5 ns, the `let` of the list about 1 ns more, the call `ends(items)` with the
protection R3 requires of a module variable passed to a function and its unwind about 4.7 ns, and the `add` and
`swapRemove` with their checks about 5.9 ns. The baseline is the one design 14 names and stays a direct call; the miss
is recorded with these numbers rather than met by measuring Java through a proxy.

Before measuring, the step checked the conservative choices the plan lists. Retains (amendment 16): none of the
missed loops retains anything per element. Guards protecting their scrutinee (amendment 25): no benchmark matches on a
borrowed storage in its loop. The copy of an inner loop over an element path with a non-literal, non-local index:
no benchmark loop has one (`smallLoops` iterates its `for var` binding, no copy, as its allocation shows). `$find$n`
fetching key columns on a hash match: the columns are fetched once per lookup in the common case; the hash comparison
itself was the avoidable cost, removed for keys without a `string` (amendment 75).

## Structures of arrays

`StructArrayBenchmark`, 10,000 elements unless stated. The script's collections are module variables; the Java
baselines run the same loops over `float[]` (and `int[]`) fields filled with the same values.

| Benchmark                                   | Script (ns/op)          | Java (ns/op)            | Ratio | Threshold | Verdict |
|---------------------------------------------|-------------------------|-------------------------|-------|-----------|---------|
| update, `Array<Particle>` / six `float[]`   | 3,606.3 ± 127.6         | 3,479.2 ± 101.4         | 0.97  | ≤ 1.10    | met     |
| hostUpdate, host array / six `float[]`      | 3,499.7 ± 65.7          | 3,369.6 ± 73.7          | 1.00  | ≤ 1.10    | met     |
| sum of one field of a 7-field struct        | 9,333.4 ± 105.0         | 9,260.4 ± 45.2          | 0.99  | ≤ 1.10    | met     |
| scale, `x *= 2.0` over `Array<f32>`         | 526.3 ± 4.3             | 516.7 ± 5.1             | 1.00  | ≤ 1.10    | met     |
| nbody, 1,000 bodies (ms/op)                 | 3.460 ± 0.036           | 3.455 ± 0.034           | 0.98  | ≤ 1.25    | met     |
| indexed, `units[i].hp -= 1`                 | 525.0 ± 7.7             | 517.2 ± 2.4             | 1.00  | ≤ 1.50    | met     |
| smallLoops, 1,000 × four `f32`              | 6,906.4 ± 244.0         | 3,154.5 ± 43.1          | 2.08  | ≤ 1.50    | missed  |
| reported: update over `MovingParticle[]`    | —                       | 14,189.2 ± 187.8        | —     | —         | —       |

Allocation: none for every script and Java method but `nbody` (below). `hostUpdate` loops over a host array declared
on the engine (`declareHostArray("swarm", ...)`) of a record `Swarming(Vec3 position, Vec3 velocity)`, bound in the VM
to six `float[]`; it costs what the loop over a script-owned `Array` costs. `scale` at 0.05 ns per element shows that
C2 vectorises the script's loop as it does Java's. The object-per-entity version, Java's natural one, is 3.9 times as
slow as the script.

**N-body.** Both methods report 23.9–24.0 B/op: JMH's per-iteration bookkeeping spread over few calls of 3.5 ms (about
290 per iteration against hundreds of thousands for the other benchmarks). A `ThreadMXBean` probe of 200 calls after
warm-up measures 0 B for the script and for Java.

## Lists

`ListBenchmark`. `addStructs`: 10,000 `add`s of `Spark { x, y, heat }` into a new `List` from `[]`; the baseline is a
hand-written growable structure of arrays (three `float[]`, grown with `Arrays.copyOf` to twice their size, at least
8). `swapRemove`: on a module-variable list of 10,000 sparks, a backward index loop removing every other element with
`swapRemove`, then `add`s back to 10,000; the baseline does the same on the Java columns.

| Benchmark                                  | Time (ns/op)       | Allocated (B/op) | Ratio | Threshold        | Verdict |
|--------------------------------------------|--------------------|------------------|-------|------------------|---------|
| script `addStructs`                        | 44,877.9 ± 645.1   | 395,464          | 1.39  | ≤ 1.25, ≤ 1.1 × B/op | missed (time) |
| Java columns                               | 30,491.8 ± 1,227.1 | 393,776          |       |                  |         |
| reported: `ArrayList` of records           | 33,412.9 ± 2,304.2 | 408,968          |       |                  |         |
| script `swapRemove`                        | 42,908.9 ± 623.1   | none             | 1.85  | ≤ 1.25, 0 B/op   | missed  |
| Java columns                               | 22,537.6 ± 275.3   | none             |       |                  |         |

The `addStructs` trio with five forks: script 45,435.3 ± 715.0, Java columns 30,042.3 ± 890.6, `ArrayList`
33,393.8 ± 2,635.0 ns (ratio 1.45); the reported `ArrayList`'s interval stays wide (7.9%), its forks differing in
where the collector runs. The script's allocation is its columns' growth, as the baseline's.

## Maps

`MapBenchmark`, 1,000 entries. The lookups match `map.get(k)` (`Some(value) => value, None => 0`) for each of the
1,000 keys and sum the values; the `string` keys of the lookup are other instances than the map's, in both languages,
and the struct key is built in the loop (`Cell { x: i % 40, y: i / 40 }`; a new record in Java). `insert` builds a
`Map<i32, f32>` from `[:]`, against a `LinkedHashMap<Integer, Float>`, which keeps insertion order as the script's map
does.

| Benchmark                                  | Script (ns/op)    | Java (ns/op)       | Script B/op | Java B/op | Ratio | Verdict |
|--------------------------------------------|-------------------|--------------------|-------------|-----------|-------|---------|
| lookupInt, `HashMap<Integer, Integer>`     | 1,429.9 ± 31.1    | 5,878.4 ± 111.8    | none        | 13,952    | 0.23  | met     |
| lookupString, `HashMap<String, Integer>`   | 9,534.0 ± 128.8   | 8,295.4 ± 122.2    | none        | none      | 1.12  | met     |
| lookupStruct, `HashMap<Cell, Integer>`     | 3,043.1 ± 6.2     | 2,458.9 ± 47.9     | none        | none      | 1.21  | met     |
| insert, `LinkedHashMap<Integer, Float>`    | 7,801.9 ± 119.7   | 14,239.7 ± 237.7   | 44,792      | 86,496    | 0.53  | met     |

Java's `lookupInt` allocates the `Integer` keys above 127 (872 × 16 B); its `HashMap` lookups also chase a node per
entry, where the script's probe reads `int` columns. `lookupString` compares the cached `String` hash first, then the
text (`Strings.equalsNullable`), as `HashMap` does; the 12% it costs more, within the threshold, was not profiled
further. `lookupStruct` is close to its threshold: the run before amendment 75 measured 3,320.3 ± 26.0 against 2,534.4 ±
62.0 (1.27, missed); without the hash comparison for keys of scalars, 1.21. The script's `insert` allocates its columns
and index (about 45 B per entry) where Java allocates a node, a boxed key and a boxed value per entry.

## Copy on write

`CopyOnWriteBenchmark`: one call through `vm.function` of `frame()`, which reads the module-variable list `items`
(10,000 `f32`s) into `let snapshot` whose last mention (`snapshot.length`) comes first, passes `items` to
`ends(values)` (its first plus its last element), then `items.add(1.0)` and `items.swapRemove(0)`; the baseline is the
same on an `ArrayList<Float>` field, called directly.

| Benchmark | Time (ns/op)   | Allocated (B/op) | Ratio | Threshold      | Verdict |
|-----------|----------------|------------------|-------|----------------|---------|
| script    | 18.467 ± 0.283 | none             | 2.21  | ≤ 1.25, 0 B/op | missed (time) |
| Java      | 8.015 ± 0.214  | 16               |       |                |         |

No copy: a copy of the list would show as about 40 KB per call. The time is under Missed thresholds.

## Reruns: host entry, snippets and bridges

`CallOverheadBenchmark` and `SnippetBenchmark` were last recorded in M2, `BridgeBenchmark` in M4. M5 changes every host
entry (design 8.6, refinement 12): on entry it reads the nesting counter and the dirty-counts flag (recounting when
the outermost entry finds the counts dirty), increments the counter and records the pin stack's depth; on exit it
decrements the counter, through a `tryFinally`; a throwable additionally unwinds the pin stack to the recorded depth.
To separate that from the machine's state, each rerun ran twice in the same session, once on this milestone's jars
and once on jars built from the pre-milestone commit (`59fa794`, extracted and built in a scratch directory with
`-Pfast`, nothing installed), with the same settings: `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc` for `CallOverheadBenchmark`
and `BridgeBenchmark`, and `SnippetBenchmark`'s own annotations with `-prof gc`, as M2 ran it (the plan's settings
would override its single-shot modes).

| Benchmark                                   | M5 (ns/op)      | M4 jars, same session | Recorded (M2 or M4) | M5 allocation |
|---------------------------------------------|-----------------|-----------------------|---------------------|---------------|
| call: script, through `vm.function`         | 3.641 ± 0.102   | 3.190 ± 0.046         | 3.142 ± 0.015 (M2)  | none          |
| call: Java static method, through a proxy   | 3.234 ± 0.075   | 3.247 ± 0.039         | 3.143 ± 0.025 (M2)  | none          |
| call: Java static method, direct            | 0.550 ± 0.007   | 0.594 ± 0.066         | 0.557 ± 0.036 (M2)  | none          |
| bridge: `vec3` through `f$host`             | 5.935 ± 0.080   | 5.358 ± 0.114         | 5.431 ± 0.100 (M4)  | 24 B          |
| bridge: three `f32`, one `f32`              | 3.919 ± 0.064   | 3.548 ± 0.058         | 3.589 ± 0.024 (M4)  | none          |
| bridge: Java, direct on `Vec3`              | 2.167 ± 0.071   | 2.216 ± 0.128         | 2.229 ± 0.071 (M4)  | 24 B          |
| snippet: cached handle                      | 4.519 ± 0.038   | 3.824 ± 0.077         | 3.766 ± 0.018 (M2)  | none          |
| snippet: the condition in Java              | 3.046 ± 0.025   | 3.158 ± 0.085         | 3.047 ± 0.018 (M2)  | none          |
| snippet: `vm.evaluate` of a cached text     | 26.13 ± 0.30    | 25.60 ± 0.36          | 23.1 ± 0.2 (M2)     | 24 B          |
| snippet: cold, warm VM (µs)                 | 101.5 ± 7.1     | 99.0 ± 9.5            | 94.4 ± 7.3 (M2)     | 66,670 B      |
| snippet: cold, fresh JVM (µs)               | 1,028 ± 110     | 1,117 ± 116           | 986 ± 101 (M2)      | not measurable |

**Host entries are slower.** Every call that enters script code from the host costs 0.4 to 0.7 ns more than in M4:
`vm.function` 3.64 against 3.19 ns (+0.45 ns, +14%), the bridge 5.94 against 5.36 ns and 3.92 against 3.55 ns
(+0.4 to 0.6 ns), a cached snippet handle 4.52 against 3.82 ns (+0.7 ns, +18%). The Java references measured in the
same JVMs did not move (the proxy 3.23 against 3.25 ns), so the difference is the entry. The cause is the bookkeeping
refinement 12 adds on the normal path: two reads and a write of the entry state and a read of the pin stack's depth on
the way in, a write on the way out, and the extra handler structure around the target. A scratch variant that left the
normal return through a filter instead of `tryFinally`, the exit staying in the throwable handler, measured 3.55 ±
0.04 ns for the call and no change for the bridge or the snippet handle, inside the noise of the current form; it was
not kept. The counter and the depth are what design 8.6 needs to recount dirty counts and to unwind a nested entry's
pins, so the cost stays, and it is recorded here for the review. The bridge's allocation is unchanged (its result
record).

**Snippets.** Cold snippets cost what they cost in M4 and M2 (the intervals overlap); a cold snippet in a warm VM
allocates about 5.6 KB more than with M4's jars (66,670 against 61,050 B/op, JMH's single-shot overhead included),
the compiler's larger front end and lowering. `vm.evaluate` of a cached text allocates 24 B per call: the cache key
(`SnippetKey`, JFR's allocation samples), where M2 measured none. Whether C2 removes it is decided per
JVM: with M4's jars one fork in three removed it (0 B/op in that fork, 24 B/op in the others), with M5's none did; the
evaluation path itself did not change in this milestone beyond the host entry it calls. Distribution of the single
shots, M5 (µs):

| Benchmark       | min  | p50     | p90     | p99   | p99.9 | max    |
|-----------------|------|---------|---------|-------|-------|--------|
| cold, warm VM   | 54.1 | 90.2    | 107.8   | 170.9 | 3,532 | 36,377 |
| cold, fresh JVM | 736  | 1,017   | 1,221   | 1,488 | —     | 1,488  |

and with M4's jars in the same session: warm VM 55.1, 84.3, 102.2, 167.3, 3,195, 41,460; fresh JVM 776, 1,145,
1,348, 1,519, —, 1,519.
