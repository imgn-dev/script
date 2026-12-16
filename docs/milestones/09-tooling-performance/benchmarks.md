# Milestone 9 benchmarks

## Method

Measured on 2026-12-16, in one session, with JMH 1.37 (`script-benchmarks`) and the method of milestone 8 step 10:
`-f 2 -wi 3 -i 5 -w 1s -r 1s -prof gc`, on two sets of jars built with `-Pfast` and run on the class path:

```
java -cp script-0.1.0-SNAPSHOT.jar:script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main '<rows>' -f 2 -wi 3 -i 5 -w 1s -r 1s -prof gc -rf json -rff <file>
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1.

- **Milestone 8**: `c36439d`, extracted with `git archive` into a scratch directory, with its own benchmark sources.
- **Milestone 9**: this step's code, with the rows plan step 5 adds.

The rows are every benchmark that runs script code, as milestone 8 step 10 chose them (no `java*` row, no
`Reload.setupOnly`, the cold snippet rows apart), in five groups, milestone 8 then milestone 9 for each group. The six
rows above 1.05 ran again once, milestone 8 then milestone 9, and the tables give the rerun. Then, on the milestone 9
jars unless stated: the Java baselines of `Sort`, `RemoveWhere` and `Snippet`; `Sort` and `RemoveWhere` metered
(`-jvmArgsAppend -Dscript.metered=true`) on both sets; the cold snippet rows with their own annotations
(`coldInWarmVm` on both sets), and the fresh-JVM rows over 20 fresh forks (`-f 20`). Machine: the Linux container of
milestones 2 to 8 (aarch64, 10 cores, 7.7 GB), JDK Temurin 25.0.5.1+2 LTS, default flags (G1); load average (one
minute) 1.0 to 2.0 during the groups, up to 2.5 during the cold rows.

Times per call of the benchmark method, with JMH's 99.9% interval; allocation in B/op (`gc.alloc.rate.norm`), "none"
below 0.5.

## Rows that changed or are new

| Benchmark | Unit | Milestone 8 | Milestone 9 | M9 / M8 | Allocation M8 / M9 | Threshold | Result |
|-----------|------|------------:|------------:|--------:|-------------------:|-----------|--------|
| `Sort.scriptSortInts` (P1) | µs | 666.4 ± 7.8 | 328.9 ± 4.5 | 0.494 | 4.7 / 2.3 | ≤ 1.10 of Java (332.5 ± 4.5, 2.3 B/op), 0 B/op | **0.989**, met; 2.3 B/op is JMH's own, as `javaSortInts`' |
| `Sort.scriptSortInts`, metered | µs | 705.9 ± 32.7 | 332.4 ± 7.9 | 0.471 | 80,037 / 2.3 | — | the scratch charge kept, no order array allocated |
| `Sort.scriptSortBy` (unchanged path) | µs | 1,788 ± 11 | 1,814 ± 39 | 1.015 | 12 / 13 | — | — |
| `RemoveWhere.scriptInlined` (P2 reverted) | µs | 64.26 ± 0.79 | 63.55 ± 0.34 | 0.989 | none | ≤ 2.0 of Java (`javaColumns` 18.12 ± 0.24) | **3.51, missed** (1.25 of milestone 6 missed too) |
| `RemoveWhere.scriptInlined`, metered | µs | 76.62 ± 0.77 | 77.49 ± 0.81 | 1.011 | 0.5 / 0.5 | — | — |
| `Snippet.cachedHandle` (P3) | ns | 5.276 ± 0.035 | 4.945 ± 0.051 | 0.937 | none | ≤ 4.9 ns | met by the noise rule only (lower bound 4.894) |
| `Snippet.cachedEvaluate` (P4) | ns | 28.50 ± 0.24 | 26.15 ± 1.84 | 0.918 | 24 / none | 0 B/op | met |
| `CallOverhead.script` (P3) | ns | 3.931 ± 0.018 | 3.837 ± 0.108 | 0.976 | none | untimed rule | met |
| `CallOverhead.scriptTimed` | ns | — | 49.28 ± 0.30 | — | none | ≤ 3.931 + 60 | met |
| `Event.scriptDispatch` | ns | 50.21 ± 0.94 | 49.58 ± 0.92 | 0.987 | none | untimed rule | met |
| `Event.scriptDispatchTimed` | ns | — | 426.4 ± 3.1 | — | none | — | reported |
| `Watch.noneWatched` | ns | — | 3.682 ± 0.015 | — | none | — | reported |
| `Watch.unchangedOne` | ns | — | 21.10 ± 0.06 | — | none | — | reported |
| `Watch.unchangedTen` | ns | — | 201.2 ± 4.5 | — | none | ≤ 3.837 + 100, 0 B/op | **missed**; 0 B/op met |
| `Watch.unchangedList` (1,000 `f32`) | ns | — | 2,507 ± 560 | — | none | 0 B/op | met |
| `Tooling.inspect` | µs | — | 112.6 ± 2.9 | — | — / 440,105 | — | reported |
| `Tooling.consoleLine` | ns | — | 59 ± 2 | — | — / 320 | — | reported |
| `Tooling.analyze` | µs | — | 290.7 ± 42.3 | — | — / 610,010 | — | reported |
| `CopyOnWrite.script` (rerun) | ns | 13.54 ± 0.12 | 18.76 ± 0.43 | **1.386** | none | untimed rule | **missed**; per fork, M8 is 13.5, 20.4 or 23.4 ns (below) |
| `Transaction.emptyWithoutHostArray` (rerun) | µs | 1.530 ± 0.016 | 1.764 ± 0.014 | **1.153** | 6,968 / 6,968 | untimed rule | missed, then fixed: 1.536 ± 0.018 (below) |

P2 was measured before the campaign, with the same settings: `RemoveWhere.scriptInlined` took 64.37 ± 0.85 µs on
milestone 8 and 64.73 ± 0.99 µs with the compaction copying primitive columns, no gain, so it was reverted (plan
amendment 25). P3 gave 0.33 ns on the cached handle and nothing measurable on `CallOverhead.script`; neither is back
to milestone 6's 4.65 and 3.56 ns, as design 9 expected.

**The untimed, unwatched rows.** Over the 77 rows both sets have, the geometric mean of milestone 9 over milestone 8
is **0.987** (0.996 without `Sort.scriptSortInts`), within 1.02. Two rows stay above 1.05 after the rerun, by the
noise rule too (1.34 and 1.13): `CopyOnWrite.script` and `Transaction.emptyWithoutHostArray`, above. Both were as slow
on step 4's jars (`f96ff24`, measured alongside: 18.54 ± 1.34 ns and 1.661 ± 0.182 µs), so steps 1 to 4 slowed them,
not this step. The other four rerun rows came back within 1.03 (`Bridge.scriptRecords` 0.997,
`JavaCallback.scriptCall` 1.020, `Return.scriptReferences` 1.004, `StructArray.scriptIndexed` 0.986).

**The two slower rows, located afterwards.** Each commit of the milestone, built apart and run with the campaign's
settings (per-fork means; the commit before step 1, `a93d63a`, gives milestone 8's numbers):

| Commit | `Transaction.emptyWithoutHostArray` (µs) | `CopyOnWrite.script` (ns) |
|--------|------------------------------------------|---------------------------|
| milestone 8 (`c36439d`) | 1.51, 1.52 | 13.5 (4 forks), 20.4, 23.4 of 6; 23.4, 23.4 in another run |
| before step 1 (`a93d63a`) | 1.51, 1.52 | 13.5 (3 forks), 19.8, 23.4, 23.4 of 6 |
| step 1 (`45d8352`) | 1.82, 1.79, 1.82, 1.78 | 16.0, 16.0, 16.0, 16.0 |
| step 2 (`7b37f1b`) | 1.79, 1.83, 1.58, 1.56 | 19.1, 17.8, 18.1, 17.7 |
| step 4 (`f96ff24`) | 1.66 ± 0.18 | 18.5 ± 1.3 |
| step 5 (`2396470`) | 1.76 (every fork) | 18.4 to 19.4 (every fork) |
| with the fix below | 1.51, 1.52, 1.53, 1.55 | 18.8, 18.7, 19.1, 19.1 |

- **`Transaction.emptyWithoutHostArray`: found and fixed.** Step 1 made a transaction a batch operation (design 3.2),
  ended by a `try` with resources whose resource was a lambda behind the `Batch` interface. With it, C2 compiled the
  transaction's commit loop slower: a JFR profile puts 68 samples on it against 17, at 1.81 against 1.57 µs. Without
  the batch, the row takes 1.57 µs. The batch's end is now a final class, `HostEntryState.Batch`, called
  directly, with the same delivery and the same suppression of a listener's exception: 1.536 ± 0.018 µs (1.004 of
  milestone 8). The other transaction rows measure as in milestone 8 (`empty` 8.96, `oneListChanged` 21.67,
  `rollback` 15.37 µs). `CallOverhead` and the dispatch rows are unchanged by the fix (0.99 to 1.01).
- **`CopyOnWrite.script`: located, not fixed.** The row is multimodal in milestone 8 already (13.5, 20.4 or 23.4 ns
  for each fork, set by the JIT once per fork), and milestone 9's code lands at 18.5 ns in every fork; the mean over
  six forks is 16.3 ns for milestone 8 and 18.7 ns for milestone 9. No code on its path is the cause. The frame
  function's bytecode is unchanged since milestone 8 (no module digest changed). Removing the watch delivery from the
  host entry's exit gives 18.5 ns, and restoring milestone 8's `()V` exit gives 18.4, 18.2, 14.1 and 18.3. Within one
  JVM, the same compiled frame and callees measure 13.5 ns while the JMH loop runs as on-stack-replaced code, then
  18.5 ns once only that loop is recompiled; no other method recompiles. JFR puts the extra time on the loop head of
  `PinStack.unwindTo`, whose code has not changed since milestone 8. So the difference is in how the JIT's code is
  laid out, not in what it executes. Telling which layout effect would need `perf` (not in this container).

**Compile time.** The editor recorder's null check at each resolved name (step 4) shows in no row beyond the noise:
`Snippet.coldInWarmVm` 105.2 ± 7.1 against 112.9 ± 8.1 µs (median 94.5 against 97.7 µs; noise rule 0.93),
`Install.install` 1.012, `Reload.endToEnd` 0.966.

## Cold snippets (design 8)

Single shots: `coldInWarmVm` and `coldInstallOnly` 15,000 warm-up and 10,000 measured shots in each of three forks,
a new text each; the fresh-JVM rows one shot in each of 20 forks.

| Benchmark | Mean | Median | 90th percentile | Limit | Result |
|-----------|-----:|-------:|----------------:|------:|--------|
| `coldInstallOnly`: install and first call of a snippet compiled before, warm VM | 76.2 ± 6.2 µs | 64.4 µs | 90.5 µs | ≤ 100 µs | met |
| `coldInWarmVm`: compile, install and first call, warm VM | 112.9 ± 8.1 µs | 97.7 µs | 123.9 µs | ≤ 500 µs | met |
| `coldInFreshJvm`: the first snippet of a fresh JVM | 1,149 ± 407 µs | 1,049 µs | 1,253 µs | ≤ 5 ms | met |
| `coldInstallOnlyFreshJvm`: its installation and first call only | 754 ± 116 µs | 774 µs | 952 µs | — | reported |

No limit is breached: the decision of design 8 (no direct evaluator) stands. A snippet compiled off-thread leaves
about two thirds of a cold snippet's cost on the VM's thread, the installation (class definition, linkage) and the
first call; in a fresh JVM, where the JIT has optimised nothing yet, that part is 0.75 ms of the first snippet's 1.15.

## The claims

- **An untimed engine pays nothing.** `CallOverhead.script` 0.976 and `Event.scriptDispatch` 0.987 of milestone 8, and
  every dispatch row within 0.97 to 1.00. Timing on costs 45.4 ns per host call (49.28 against 3.84 ns) and 377 ns per
  raise to ten handlers (426.4 against 49.6 ns), about 34 ns per handler: a clock read and a charge to the module's
  account at each switch.
- **Unwatched state pays no measurable cost.** A call in a VM where nothing is watched takes 3.68 ns
  (`Watch.noneWatched`), `CallOverhead.script` 3.84 against milestone 8's 3.93. An unchanged watched `i32` adds
  17.4 ns per outermost call (`unchangedOne`), ten add 197.5 ns, about 20 ns each, and a list of 1,000 `f32` 2.5 µs;
  none allocates. Of the two rows that got slower in steps 1 to 4, neither uses a watch: the transaction's cost is
  fixed, and `CopyOnWrite.script` is a code-layout effect, above.

## Missed thresholds

| Benchmark | Measured | Threshold | Cause |
|-----------|---------:|-----------|-------|
| `RemoveWhere.scriptInlined` | 3.51 of Java | ≤ 2.0 (≤ 1.25 in milestone 6) | P2 gave nothing (amendment 25): the compaction is not where the time goes; the per-element `markForRemoval` call and the refill remain, not investigated |
| `Watch.unchangedTen` | 201.2 ns | ≤ `CallOverhead.script` + 100 ns (103.8) | about 20 ns per watched `i32`, likely the per-watch work of a delivery (the generic value walker and the capture's comparison); not investigated, not one of the four fixes |
| `CopyOnWrite.script` | 1.386 (noise rule 1.34) | untimed rows: none above 1.05 | located, not fixed: the JIT lays out milestone 9's compiled code at 18.5 ns in every fork, where milestone 8 measures 13.5, 20.4 or 23.4 ns by fork; no code on the path changed (above) |
| `Transaction.emptyWithoutHostArray` | 1.153 (noise rule 1.13), then 1.004 | untimed rows: none above 1.05 | fixed: the batch end, a lambda behind an interface (step 1), made C2 compile the commit loop slower; now a final class (above) |
| `Snippet.cachedHandle` | 4.945 ± 0.051 ns | ≤ 4.9 ns | met by the noise rule only; the host entry's other checks (dirty counts, nesting, the watch test) remain |
