# Milestone 10 benchmarks

## Method

Measured on 2026-12-17, in one session, with JMH 1.37 (`script-benchmarks`) and the method of milestone 9:
`-f 2 -wi 3 -i 5 -w 1s -r 1s -prof gc`, on two sets of jars built with `-Pfast` and run on the class path:

```
java -cp script-0.1.0-SNAPSHOT.jar:script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main '<rows>' -f 2 -wi 3 -i 5 -w 1s -r 1s -prof gc -rf json -rff <file>
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1.

- **Milestone 9**: `4e9e271`, extracted with `git archive` into a scratch directory, with its own benchmark sources.
- **Milestone 10**: step 6's code, with `CoroutineBenchmark`; the transaction rows and `CopyOnWrite.script` again after
  the scheduler's journal became lazy (below).

The existing rows are those coroutines could have moved (host calls, event raises, `CopyOnWrite`, transactions, save
and restore, installation and reload, a cold snippet), in four groups, milestone 9 then milestone 10 for each group;
`Snippet.coldInWarmVm` with its own annotations (15,000 warm-up and 10,000 measured shots in each of three forks). The
two rows whose forks disagreed ran again once, milestone 9 then milestone 10, and the table gives the rerun. Then the
new rows, on the milestone 10 jars. Machine: the Linux container of milestones 2 to 9 (aarch64, 10 cores, 7.7 GB),
JDK Temurin 25.0.5.1+2 LTS, default flags (G1); load average (one minute) 1.0 to 2.6.

Times per call of the benchmark method, with JMH's 99.9% interval; allocation in B/op (`gc.alloc.rate.norm`), "none"
below 0.5. The noise rule is milestone 9's: milestone 10's lower bound over milestone 9's upper bound.

## New rows

`CoroutineBenchmark`, through the entry points a host uses. The tick and the saves hold 2,000 coroutines (design 9
says 1,000; plan step 6 "a few thousand"), each looping on `wait next;`; the saved ones hold two parameters (an `i32`
and a `string`) and an `i32` local each.

| Benchmark | Measured | Allocation (B/op) | Threshold (design 9) | Result |
|-----------|---------:|------------------:|----------------------|--------|
| `startWithoutSuspending`: an exported function starting a coroutine that returns without suspending | 28.63 ± 0.57 ns | 184 | a start allocates the frame and its arrays | met: 184 B is the frame (128 B) and its three slot arrays (24 + 16 + 16 B) |
| `plainCall`: the same body in a plain function | 3.668 ± 0.067 ns | none | — | the price of `start`: 25.0 ns and the frame |
| `startSuspendResume`: a start, one `wait next;`, the tick that resumes it, and its end | 57.49 ± 1.40 ns | 184 | suspend and resume allocate nothing | met: the frame only |
| `emptyTick`: a tick without coroutines | 10.02 ± 0.10 ns | none | — | reported |
| `tick`: a tick resuming 2,000 coroutines, each suspending again | 26,774 ± 714 ns | 0.2 | a tick allocates nothing | met (0.2 B/op is JMH's own, at 26.8 µs per op) |
| `javaTick`: the same over 2,000 hand-written Java state machines | 778.3 ± 14.9 ns | none | — | the tick is **34.4 times** the Java loop: 13.4 ns per resume against 0.39 ns; no threshold |
| `save`: a VM holding 2,000 suspended coroutines | 1,121 ± 17 µs | 3,963,769 | — | reported: 0.56 µs and 1,982 B per coroutine |
| `restore`: its parse and restore into a new VM | 3,122 ± 314 µs | 10,888,728 | — | reported: 1.56 µs and 5,444 B per coroutine |

## Existing rows against milestone 9

| Benchmark | Unit | Milestone 9 | Milestone 10 | M10 / M9 | Allocation M9 / M10 | Result |
|-----------|------|------------:|-------------:|---------:|--------------------:|--------|
| `CallOverhead.script` | ns | 3.715 ± 0.038 | 3.773 ± 0.141 | 1.016 | none | within noise |
| `CallOverhead.scriptTimed` | ns | 49.63 ± 0.68 | 49.61 ± 0.30 | 1.000 | none | — |
| `HostFunction.scriptVmHandle` | ns | 938.9 ± 14.5 | 939.4 ± 9.0 | 1.001 | none | within noise |
| `HostFunction.scriptVmLambda` | ns | 934.2 ± 4.2 | 931.8 ± 1.4 | 0.997 | none | — |
| `Event.scriptDispatch` | ns | 49.38 ± 0.21 | 49.36 ± 0.49 | 0.999 | none | — |
| `Event.scriptDispatchTimed` | ns | 426.1 ± 4.1 | 432.4 ± 5.6 | 1.015 | none | within noise |
| `Event.scriptDispatchMany` | ns | 4,870 ± 39 | 4,846 ± 46 | 0.995 | none | — |
| `CopyOnWrite.script` (lazy journal) | ns | 18.85 ± 0.42 | 20.72 ± 1.82 | 1.099 | none | within noise (rule 0.981), forks 21.86 and 19.58; before: 18.71 ± 0.22 against 19.65 ± 0.29 (1.050, rule 1.023), first run 18.48 against 21.14 |
| `Transaction.empty` (lazy journal) | µs | 8.968 ± 0.424 | 9.264 ± 0.274 | 1.033 | 212,024 / 212,024 | within noise; before: 9.631 against 9.231 (0.958), 212,168 B |
| `Transaction.emptyWithoutHostArray` (lazy journal) | µs | 1.516 ± 0.024 | 1.558 ± 0.022 | 1.028 | 6,968 / 6,968 | within noise (rule 0.997); before: 1.546 ± 0.047 against 1.803 ± 0.026 (**1.166**, rule 1.115), 7,112 B |
| `Transaction.oneListChanged` (lazy journal) | µs | 21.83 ± 0.29 | 21.83 ± 0.36 | 1.000 | 490,952 / 490,952 | before: 22.10 against 22.39 (1.013), 491,096 B |
| `Transaction.oneListChangedWithoutHostArray` (lazy journal) | µs | 14.42 ± 0.30 | 14.31 ± 0.14 | 0.992 | 285,896 / 285,896 | before: 14.51 against 14.69 (1.012), 286,040 B |
| `Transaction.rollback` (lazy journal, rerun) | µs | 15.03 ± 0.19 | 15.29 ± 0.15 | 1.017 | 213,400 / 213,400 | within noise (rule 0.995); first run 15.18 ± 0.16 against 15.65 ± 0.20 (1.031, rule 1.008); before: 15.40 against 15.41 (1.001), 213,544 B |
| `Transaction.rollbackWithoutHostArray` (lazy journal, rerun) | µs | 2.364 ± 0.095 | 2.390 ± 0.089 | 1.011 | 8,344 / 8,344 | within noise; first run 2.416 against 2.528 (1.046, rule 1.000); before: 2.410 against 2.414 (1.002), 8,488 B |
| `Save.save` | µs | 400.4 ± 6.5 | 405.9 ± 11.7 | 1.014 | 1,713,219 / 1,719,747 | within noise |
| `Save.restore` | µs | 2,059 ± 80 | 2,127 ± 127 | 1.033 | 2,981,260 / 2,989,576 | within noise |
| `Save.restoreInstall` | µs | 738.1 ± 8.7 | 755.0 ± 38.9 | 1.023 | 611,827 / 615,452 | within noise |
| `Install.install` | µs | 853.9 ± 44.3 | 855.9 ± 21.4 | 1.002 | 203,634 / 205,308 | within noise |
| `Reload.endToEnd` | µs | 2,371 ± 339 | 2,294 ± 307 | 0.967 | 6,607,555 / 6,630,019 | — |
| `Snippet.coldInWarmVm` | µs | 118.4 ± 11.9 | 110.3 ± 7.7 | 0.931 | 73,691 / 73,987 | — |

Code that uses no coroutine emits the same bytecode as milestone 9 (the unchanged `unmetered.sha256` digests), so
the call and dispatch rows stay within 1.02. What changed is runtime work around the generated code:

- **Every transaction opened the scheduler's journal** (design 7.4), a `SchedulerJournal` and its three lists,
  144 B whether or not the VM held a coroutine: the +144 B of every `Transaction` row, which made the cheapest,
  `emptyWithoutHostArray`, 1.166 of milestone 9. The scheduler now makes the journal at its first change inside the
  transaction (plan amendment 50), and a tick that resumes and drops no coroutine records nothing: the rows allocate what
  milestone 9's do, and take 0.99 to 1.03 of its time, all within noise. These rows and `CopyOnWrite.script` ran
  again after the change, milestone 9 then milestone 10, and the two rollback rows once more, since their first run
  read 1.031 and 1.046.
- **Saves, restores, installations and reloads** carry the coroutine sections of format version 2 and the
  scheduler's state: 1.7 to 22.5 KB more per operation, within noise in time.

## Missed thresholds

| Benchmark | Measured | Threshold | Cause |
|-----------|---------:|-----------|-------|
| `Transaction.emptyWithoutHostArray` | 1.166 of milestone 9 (noise rule 1.115), then 1.028 (rule 0.997) | existing rows do not move beyond noise (design 9) | fixed: the journal every transaction allocated, now made at the scheduler's first change (above) |
| `CopyOnWrite.script` | 1.050 of milestone 9 (noise rule 1.023), then 1.099 within noise (rule 0.981) | the same | not investigated; the row moves by fork (21.86 and 19.58 ns in the last run, 13.5 to 23.4 ns since milestone 8), and nothing on its path uses the scheduler |

The other rows slower than milestone 9, all within noise: `CallOverhead.script` 1.016, `Event.scriptDispatchTimed`
1.015, `Transaction.empty` 1.033, `rollback` 1.017, `rollbackWithoutHostArray` 1.011,
`HostFunction.scriptVmHandle` 1.001, `Install.install` 1.002, `Save.save` 1.014,
`Save.restore` 1.033 and `Save.restoreInstall` 1.023.

Design 9 sets no bound on a resume against the Java state machine: at 13.4 ns per resume, a tick of 2,000 coroutines
costs 27 µs, 0.16% of a 60 Hz frame.

## After the milestone

`removeWhere` (plan, after the milestone, note 6), measured on 2026-12-17 with the method above: before, the jars
of `3ab5462`; after, the change, both sets built with `-Pfast`, one run each, the rows in one invocation per set.
Load average 1.2 to 1.7.

| Benchmark | Unit | Before | After | After / before | Allocation before / after |
|-----------|------|-------:|------:|---------------:|--------------------------:|
| `RemoveWhere.scriptInlined` | µs | 64.42 ± 1.06 | 33.20 ± 0.09 | 0.515 | none / none |
| `RemoveWhere.javaColumns` (Java) | µs | 18.21 ± 0.14 | 18.11 ± 0.26 | 0.995 | none / none |
| `RemoveWhere.scriptInlined` / `javaColumns` | | 3.54 | **1.83** | | |
| `Sort.scriptSortInts` | µs | 330.5 ± 8.8 | 330.7 ± 4.1 | 1.001 | 2.3 / 2.3 |
| `Sort.scriptSortBy` | µs | 1,815 ± 27 | 1,805 ± 26 | 0.994 | 13 / 13 |
| `List.scriptSwapRemove` | µs | 42.94 ± 0.27 | 42.93 ± 0.25 | 1.000 | none / none |
| `List.scriptAddStructs` | µs | 44.84 ± 0.34 | 44.74 ± 1.10 | 0.998 | 395,488 / 395,488 |
| `StructArray.scriptSmallLoops` | µs | 6.721 ± 0.182 | 7.095 ± 0.037 | 1.056 | none / none |
| `Lambda.scriptScoped` | µs | 5.409 ± 0.021 | 5.444 ± 0.050 | 1.006 | none / none |

`removeWhere` meets its threshold of 2.0 times Java (1.25 of milestone 6 stays missed). Diagnosis, from JFR
execution samples of `scriptInlined` on the before jars: the predicate was already inlined into pass 1 (a lambda
literal argument, milestone 6 design 4.2), and no time went to function values, pins or loans; a quarter of the time
went to `markForRemoval`'s read, change and write of the `long` word holding the element's mark bit, which each next
element's mark waited for, and 44% to `removeMarked`, whose `swapEntries` visited the five column kinds at each kept
element; the refill's `add` calls took the remaining fifth. The marks are now a `boolean` per element, written with
one store, and the compaction runs one tight loop per column from the first marked element, copying in primitive
columns and exchanging in reference columns (pass 1 fell from about 22 to 2 µs, the compaction from about 28 to 14
µs). The runtime methods keep their signatures, so the generated code, the unmetered digests and the metered charges
are unchanged. `StructArray.scriptSmallLoops`, which calls neither, read 1.056; run again, before then after, it
read 7.064 ± 0.438 and 6.952 ± 0.215 µs, within noise.
