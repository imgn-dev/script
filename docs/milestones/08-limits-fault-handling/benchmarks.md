# Milestone 8 benchmarks

## Baseline: milestone 7's code

Measured on 2026-12-14, before any code change of step 1, with JMH 1.37 (`script-benchmarks`) and `-prof gc`: time
per call (`AverageTime`), three forks, each with five warm-up and five measured iterations of one second, as in
milestone 7. The jars hold milestone 7's code (`716f37d`) plus the new `EventBenchmark.scriptDispatchMany`, built with
`-Pfast` and run on the class path:

```
java -cp script-0.1.0-SNAPSHOT.jar:script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main '^be.imgn.script.benchmarks.EventBenchmark\.scriptDispatch' \
    -f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc -rf json -rff <file>
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1.
Machine: the Linux container of milestones 2 to 7 (aarch64, 10 cores, 7.7 GB), JDK Temurin 25.0.5.1+2 LTS, default
flags (G1); load average (one minute) 0.6 to 1.2 during the run.

`scriptDispatchMany` is a host raise to 1,000 handlers with empty bodies, subscribed in a loop, so that the
dispatcher's per-handler cost is not hidden behind handler bodies (plan step 1). Every later `Event` threshold applies
to it as well as to the ten-handler rows.

| Benchmark | `main` (milestone 7) | Allocation |
|-----------|---------------------:|-----------:|
| `EventBenchmark.scriptDispatch` | 47.95 ± 1.63 ns/op | ≈ 0 B/op |
| `EventBenchmark.scriptDispatchMany` | 4,570.0 ± 129.8 ns/op | 0.03 B/op |

Step 2 measures the code of step 1 in both modes against these rows.

## Step 2: the metered engine against milestone 7

### Method

Measured on 2026-12-14 with the command above, `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`, on two sets of jars built with
`-Pfast` and run on the class path:

- **`main`**: milestone 7's code (`baf3b6d`, the base of this milestone's branch) with step 2's benchmark sources, in
  which `Scripts.builder()` returns `Engine.builder()`, since `main` has no metering;
- **step 2**: this step's code. A metered run adds `-jvmArgsAppend -Dscript.metered=true`, which makes
  `Scripts.builder()` build a metered engine with every limit off (`ResourceLimits.NONE`): a limited budget runs the
  same code.

The groups ran one after the other, `main` then step 2 for each group, nothing else running: `LimitsBenchmark`;
`Module`, `FunctionValue`, `CallOverhead` and `Lambda`; `Vector`, `Match` and `Spring`; `StructArray`; `Event`; then
the unmetered rows; then the variants of items 3 and 4. Load average (one minute) 1.2 to 1.7 during the runs (2.8 at
the very start of the first group, just after a build). Every pair with an interval wider than 5% of its score ran
again with `-f 5`, alternated (`main`, step 2, then step 2, `main` where two runs were needed), and the tables give the
`-f 5` run. Machine and JDK as above.

**Reading the tables.** Times in ns per call of the benchmark method, with JMH's 99.9% interval. The **ratio** is step
2's score over `main`'s; the **noise-rule ratio** is the lower bound of step 2's interval over the upper bound of
`main`'s, as in milestone 7: a threshold is missed only when the noise-rule ratio misses it. A cost **per metered
call** is the difference of the scores divided by the metered calls one benchmark call executes. Allocation is
`gc.alloc.rate.norm`; "none" is below 0.5 B/op, and every row below allocated none in both builds.

### Metered against `main`

| Benchmark | `main` | step 2 | Ratio | Noise-rule ratio | Threshold |
|-----------|-------:|-------:|------:|-----------------:|-----------|
| `CallOverheadBenchmark.script` | 3.79 ± 0.07 | 6.19 ± 0.16 | 1.632 | 1.56 | per call |
| `EventBenchmark.scriptDispatchMany` | 4570 ± 166.0 | 4933 ± 118.7 | 1.080 | 1.02 | per call |
| `EventBenchmark.scriptDispatchMortal` | 52.01 ± 0.87 | 57.66 ± 0.42 | 1.109 | 1.08 | per call |
| `EventBenchmark.scriptDispatch` | 48.25 ± 1.11 | 54.51 ± 1.33 | 1.130 | 1.08 | per call |
| `FunctionValueBenchmark.scriptCallMegamorphic` | 56337 ± 1264 | 61649 ± 969.9 | 1.094 | 1.05 | per call |
| `FunctionValueBenchmark.scriptCallMonomorphic` | 39234 ± 964.3 | 47308 ± 657.6 | 1.206 | 1.16 | per call |
| `LambdaBenchmark.scriptCreate` (`-f 5`) | 14.40 ± 0.47 | 17.75 ± 0.82 | 1.233 | 1.14 | ≤ 1.30 |
| `LambdaBenchmark.scriptScoped` | 5691 ± 142.1 | 5986 ± 97.42 | 1.052 | 1.01 | ≤ 1.30 |
| `LimitsBenchmark.scriptClearRefill` | 36.17 ± 0.83 | 37.30 ± 0.83 | 1.031 | 0.99 | ≤ 12 × main |
| `LimitsBenchmark.scriptFib` | 19179 ± 316.0 | 51654 ± 1308 | 2.693 | 2.58 | per call |
| `LimitsBenchmark.scriptHeavyArms` | 2398 ± 21.44 | 2433 ± 46.15 | 1.015 | 0.99 | ≤ 1.10 (a `match`) |
| `LimitsBenchmark.scriptHelperLoop` | 390.8 ± 5.33 | 395.0 ± 5.47 | 1.011 | 0.98 | ≤ 1.10 |
| `LimitsBenchmark.scriptRangeSum` | 319.0 ± 4.73 | 311.8 ± 6.25 | 0.977 | 0.94 | ≤ 1.05 (range loop) |
| `LimitsBenchmark.scriptSearch` | 5.82 ± 0.09 | 10.41 ± 0.18 | 1.789 | 1.73 | none (item 3) |
| `LimitsBenchmark.scriptWhileLocals` | 968.5 ± 23.23 | 1103 ± 32.19 | 1.139 | 1.08 | ≤ 1.05 |
| `LimitsBenchmark.scriptWhileSum` | 322.2 ± 8.15 | 460.6 ± 16.65 | 1.429 | 1.34 | ≤ 2.3, target 1.5 |
| `MatchBenchmark.scriptStrings` | 2541 ± 90.75 | 2809 ± 57.28 | 1.106 | 1.05 | ≤ 1.10 |
| `MatchBenchmark.scriptSum` | 1921 ± 27.91 | 1919 ± 59.12 | 0.999 | 0.95 | ≤ 1.10 |
| `MatchBenchmark.scriptTypes` | 1369 ± 29.83 | 1348 ± 33.00 | 0.985 | 0.94 | ≤ 1.10 |
| `ModuleBenchmark.scriptCrossModuleCall` | 3377 ± 53.33 | 3751 ± 87.98 | 1.111 | 1.07 | ≤ 1.10; per call |
| `ModuleBenchmark.scriptLocalCall` | 3338 ± 27.21 | 3408 ± 39.90 | 1.021 | 1.00 | ≤ 1.10 |
| `SpringBenchmark.script` (`-f 5`) | 8.63 ± 0.60 | 7.20 ± 0.48 | 0.835 | 0.73 | ≤ 1.05 |
| `StructArrayBenchmark.scriptHostUpdate` | 3741 ± 106.9 | 3606 ± 119.6 | 0.964 | 0.91 | none |
| `StructArrayBenchmark.scriptIndexed` | 551.0 ± 11.57 | 538.6 ± 8.61 | 0.978 | 0.94 | ≤ 1.65, target 1.10 |
| `StructArrayBenchmark.scriptNbody` | 3672543 ± 47552 | 3601326 ± 43762 | 0.981 | 0.96 | ≤ 1.05 |
| `StructArrayBenchmark.scriptScale` | 551.9 ± 6.44 | 543.7 ± 7.90 | 0.985 | 0.96 | ≤ 1.05 |
| `StructArrayBenchmark.scriptSmallLoops` | 7637 ± 105.8 | 7934 ± 96.95 | 1.039 | 1.01 | ≤ 1.65, target 1.10 |
| `StructArrayBenchmark.scriptSum` | 9592 ± 195.7 | 9432 ± 176.1 | 0.983 | 0.95 | ≤ 1.05 |
| `StructArrayBenchmark.scriptUpdate` | 3637 ± 60.35 | 3456 ± 23.36 | 0.950 | 0.93 | ≤ 1.65, target 1.10 |
| `VectorBenchmark.scriptCallLarge` | 44198 ± 368.4 | 42940 ± 635.8 | 0.972 | 0.95 | ≤ 1.05 |
| `VectorBenchmark.scriptCallSmall` (`-f 5`) | 929.2 ± 12.01 | 930.2 ± 13.79 | 1.001 | 0.97 | ≤ 1.10 |
| `VectorBenchmark.scriptLoopFloats` | 2250 ± 57.93 | 2291 ± 27.93 | 1.018 | 0.98 | ≤ 1.10 |
| `VectorBenchmark.scriptLoop` | 2303 ± 69.03 | 2324 ± 24.13 | 1.009 | 0.97 | ≤ 1.05 |

The per-call rows (threshold ≤ 2.5 ns per metered call executed):

| Benchmark | Metered calls per call | Cost per metered call |
|-----------|-----------------------:|----------------------:|
| `LimitsBenchmark.scriptFib` | 21,891 | 1.48 ns |
| `CallOverheadBenchmark.script` (the host entry's grant included) | 1 | 2.40 ns |
| `FunctionValueBenchmark.scriptCallMegamorphic` | 10,000 | 0.53 ns |
| `FunctionValueBenchmark.scriptCallMonomorphic` | 10,000 | 0.81 ns |
| `ModuleBenchmark.scriptCrossModuleCall` | 10,000 | 0.04 ns |
| `EventBenchmark.scriptDispatch` | 10 | 0.63 ns |
| `EventBenchmark.scriptDispatchMortal` | 10 | 0.56 ns |
| `EventBenchmark.scriptDispatchMany` | 1,000 | 0.36 ns |

### Unmetered against `main`

| Benchmark | `main` | step 2 | Ratio | Noise-rule ratio |
|-----------|-------:|-------:|------:|-----------------:|
| `CallOverheadBenchmark.script` | 3.93 ± 0.10 | 3.87 ± 0.11 | 0.986 | 0.94 |
| `EventBenchmark.scriptDispatchMany` (`-f 5`, first pair) | 4637 ± 127.5 | 4539 ± 130.7 | 0.979 | 0.93 |
| `EventBenchmark.scriptDispatchMany` (`-f 5`, second pair) | 4509 ± 121.7 | 4441 ± 98.43 | 0.985 | 0.94 |
| `EventBenchmark.scriptDispatchMortal` | 52.55 ± 1.60 | 52.55 ± 1.47 | 1.000 | 0.94 |
| `EventBenchmark.scriptDispatch` | 47.32 ± 0.39 | 46.42 ± 0.33 | 0.981 | 0.97 |
| `HostFunctionBenchmark.scriptEngineHandle` | 941.0 ± 14.78 | 940.4 ± 11.38 | 0.999 | 0.97 |
| `HostFunctionBenchmark.scriptVmHandle` | 959.0 ± 22.39 | 962.2 ± 19.13 | 1.003 | 0.96 |
| `HostFunctionBenchmark.scriptVmLambda` | 951.0 ± 20.21 | 952.4 ± 17.53 | 1.001 | 0.96 |
| `JavaCallbackBenchmark.scriptCall` (`-f 5`, first pair) | 5981 ± 110.1 | 6282 ± 130.9 | 1.050 | 1.01 |
| `JavaCallbackBenchmark.scriptCall` (`-f 5`, second pair) | 5913 ± 42.54 | 6242 ± 86.17 | 1.056 | 1.03 |
| `JavaCallbackBenchmark.scriptCall` | 5904 ± 57.12 | 6190 ± 74.93 | 1.048 | 1.03 |

### Verdicts

Every threshold of step 2 holds, by the noise-rule ratio, except one:

- **`while` over locals: missed**, 1.08 against ≤ 1.05 (ratio 1.14, 1,103 against 969 ns): the countdown costs a
  decrement and a branch on a local per iteration, which a loop of so little work cannot hide (item 2).
- Held: `Module` (1.07 and 1.00), helper loops (0.98), `Vector` (0.95 to 0.98), `Match` (0.94 to 1.05) and heavy arms
  (0.99) ≤ 1.10; `Vector.scriptCallLarge` (0.95), `Vector.scriptLoop` (0.97), `Spring` (0.73), `scriptNbody`,
  `scriptSum`, `scriptScale` (0.95 to 0.96) and the range sum (0.94) ≤ 1.05; `scriptUpdate`, `scriptIndexed`,
  `scriptSmallLoops` 0.93, 0.94 and 1.01, within the target of 1.10; the `while` loop reading a list 1.34, within its
  bound of 2.3 and its target of 1.5; `Lambda` 1.14 and 1.01 ≤ 1.30; every metered call at most 2.40 ns ≤ 2.5 ns
  (`CallOverhead`'s one call, which includes the host entry's grant; 1.48 ns for `fib`); clear-and-refill 0.99, far
  within 12 × `main`; no allocation on any row.
- Unmetered: `CallOverhead` (0.94), `Event` (0.93 to 0.97) and `HostFunction` (0.96 to 0.97) ≤ 1.05.
  `JavaCallback` holds by the noise rule (1.01 to 1.03 over three pairs) but its plain ratio is 1.05 in each (1.048,
  1.050, 1.056; and 1.028 and 1.061 in two more alternated `-f 5` pairs without `-prof gc`): about 0.3 ns per host
  entry. Generated classes are byte-identical to `main`'s (the digest of 6), so it is the host entry's runtime: an
  unmetered entry tests the meter for `null` in `enter` and `exit`, and binds one more argument (the budget's owner).
  Moving the metered part of `enter` into a method of its own, to keep `enter` small for inlining, changed nothing
  (6,423 and 6,408 ns against 6,343 and 6,465), so that is not it; it was not traced further. `CallOverhead`, whose
  one call per benchmark call is a host entry too, does not show it.
- `LimitsBenchmark.scriptSearch`, an early exit at the fourth iteration with no threshold of its own, is 1.79: 4.6 ns
  more per call, the entry's charge and grant (2.4 ns, as `CallOverhead`) and three chunk charges.

### What step 1's code cost, and why

The first measurements of step 1's code, one fork of three iterations each (`-f 1 -wi 3 -i 3`), so indicative only,
in ns per call against `main`'s 318 (`while` reading a list), 311 (range sum), 550 (`scriptIndexed`), 3,926
(`scriptUpdate`) and 5.8 (search):

| Build | `while` reading a list | range sum | `scriptIndexed` | `scriptUpdate` | search |
|-------|-----------------------:|----------:|----------------:|---------------:|-------:|
| step 1: `int` counter, slow path refilling from a `long` reserve, every loop chunked | 1,677 | 1,830 | 18,148 | 13,523 | 9 |
| a `long` counter, slow path still returning | 1,800 | 1,957 | 18,185 | 12,192 | 16 |
| a `long` counter, slow path that only throws, every loop chunked | 442 | 443 | 3,948 | 12,897 | 10 |
| the same, range and collection loops without an early exit charged up front (step 2) | 449 | 302 | 568 | 3,605 | 10 |

Two causes:

- **A slow path that returns stays in the loop** (`-XX:+PrintInlining` shows it compiled as a call). The warm-up and the
  suite's trap files make the meter's slow path run, so C2 does not prune it as an uncommon trap; compiled as a call
  that returns into the loop, it keeps C2 from unrolling and vectorising the loop around it. Any returning code there
  does it: a sweep hook behind a test of a field that is always `null` cost the same (`while` reading a list 1,643
  against 443, search 15.8 against 10.2, in one A/B pair). A slow path that only throws is pruned and the loop keeps its
  shape: amendment 2.1.
- **A chunk countdown in a counted loop over a collection** keeps C2 from eliminating its range checks and vectorising
  (`scriptIndexed` ×7, `scriptUpdate` ×3.3 even with the throwing slow path): item 1's fallback, the up-front charge,
  removes it (amendment 2.2).

### Investigation items

1. **Chunked collection loops.** With chunks, `scriptUpdate`, `scriptIndexed` and `scriptSmallLoops` stayed far
   above 1.10 (table above), so the fallback applies: a range or collection loop whose body cannot leave it early is
   charged once, before it starts, and emitted as `main` emits it. All three are now within 1.01 (noise rule),
   meeting the target of 1.10.
2. **`while` reading a list.** With the throw-only slow path, 1.34 (noise rule; ratio 1.43): within the bound of 2.3
   and the target of 1.5; the counter keeps step 1's shape (decrement after the test, branch on the local). **`while`
   over locals** misses its threshold of 1.05 at 1.08 (ratio 1.14): it is recorded as missed, since the plan allows
   no other fallback for a `while` loop, whose iterations are not known when it starts.
3. **The first chunk, 1 against 16** (metered, alternated):

   | Run | first chunk 1 | first chunk 16 | Ratio 16 / 1 | Intervals |
   |-----|--------------:|---------------:|-------------:|-----------|
   | `LimitsBenchmark.scriptSearch`, `-f 3` | 10.24 ± 0.26 | 9.45 ± 0.64 | 0.923 | overlap |
   | `StructArrayBenchmark.scriptSmallLoops`, `-f 3` | 7,815 ± 209 | 7,788 ± 96 | 0.996 | overlap |
   | `LimitsBenchmark.scriptSearch`, `-f 5`, pair a (1 then 16) | 10.18 ± 0.16 | 9.19 ± 0.44 | 0.903 | apart |
   | `LimitsBenchmark.scriptSearch`, `-f 5`, pair b (16 then 1) | 10.24 ± 0.15 | 9.84 ± 0.20 | 0.961 | apart |
   | `LimitsBenchmark.scriptSearch`, `-f 5`, pair c (1 then 16) | 10.71 ± 0.11 | 12.90 ± 4.33 | 1.205 | overlap |
   | `LimitsBenchmark.scriptSearch`, `-f 5`, pair d (16 then 1) | 10.75 ± 0.15 | 9.89 ± 0.12 | 0.920 | apart |

   The forks of the first chunk of 16 are bimodal: per fork, 8.5 to 10.3 ns, and one fork of pair c at 24.2 ns,
   against 10.0 to 11.1 ns for the first chunk of 1, which also drifted by 5% over the session (10.2 in pairs a and
   b, 10.7 in c and d). `scriptSmallLoops` does not move. The search improves by more than 5% with intervals apart in
   two of the four alternated pairs (a, d), by 3.9% in one (b), and not at all in one (c), so the condition, more than
   5% with intervals apart, does not hold across the runs: **the first chunk stays 1**, and EB2's early-exit bound, the
   language reference and `earlyExitSearch` are unchanged. The difference at stake is under 1 ns per call of a
   search that runs four iterations.

4. **The heavy-branch threshold** (metered, one build per threshold; in brackets the noise-rule ratio to the
   build where no branch is heavy, `HEAVY_BRANCH_STEPS` set to 2^20):

   | Benchmark | none | 4 | 8 | 16 |
   |-----------|-----:|--:|--:|---:|
   | `LimitsBenchmark.scriptHeavyArms` | 2377 ± 25 | 2369 ± 14 (0.98) | 2372 ± 22 (0.98) | 2438 ± 39 (1.00) |
   | `MatchBenchmark.scriptStrings` | 2741 ± 51 | 2748 ± 39 (0.97) | 2736 ± 66 (0.96) | 2842 ± 154 (0.96) |
   | `MatchBenchmark.scriptSum` | 1919 ± 45 | 1894 ± 23 (0.95) | 1962 ± 93 (0.95) | 1928 ± 45 (0.96) |
   | `MatchBenchmark.scriptTypes` | 1323 ± 29 | 1311 ± 14 (0.96) | 1304 ± 11 (0.96) | 1336 ± 36 (0.96) |
   | `VectorBenchmark.scriptCallLarge` | 44188 ± 2314 | 44445 ± 2257 (0.91) | 43285 ± 861 (0.91) | 42575 ± 390 (0.91) |
   | `VectorBenchmark.scriptCallSmall` | 925 ± 12 | 926 ± 16 (0.97) | 938 ± 20 (0.98) | 934 ± 22 (0.97) |
   | `VectorBenchmark.scriptLoop` | 2234 ± 49 | 2240 ± 39 (0.96) | 2208 ± 15 (0.96) | 2277 ± 49 (0.98) |
   | `VectorBenchmark.scriptLoopFloats` | 2298 ± 80 | 2326 ± 54 (0.96) | 2319 ± 22 (0.97) | 2306 ± 37 (0.95) |

   Every threshold is within 1.05 of none on every benchmark, so the smallest, 4, stays. The pairs of
   `scriptCallLarge` wider than 5% were not rerun: their plain ratios are 1.006 at most, so no rerun could change the
   outcome. EB3's bound, `MeteringPlanTest` and design 20 are unchanged.
5. **The sweep's run time.** `LimitSweepTest` alone (with `FixtureClassesTest`, which it needs), `-Pfast`, two
   alternated runs of each mode, load average 1.1 to 2.9 (the sweep's own JIT and GC threads raise it): **every site**
   (`-Dlimits.sweep=full`, 6,081 injections over the 1,861 files) 35.4 and 34.9 s; **sampled** 22.4 and 17.0 s. The
   first run alone, every file once with its audits, took 10.6 s when measured alone earlier in this step. So the budget
   and depth legs cost about 24 s in full; extrapolated to four limits and two legs (each leg its own first run), about
   21 + 4 × 24 ≈ 120 s, above the 40 s of the build's budget for the class, so refinement 8's sampling applies: the
   default build reruns every site of the files under `limits/`, `transactions/`, `faults/`, `events/` and `traps/`, and
   every eighth site of the others, by limit, class, method and offset; `-Dlimits.sweep=full` runs them all before each
   review round. Sampled, the legs cost 6 to 12 s now; extrapolated the same way, 47 to 69 s with four limits and two
   legs, so the steps that add the other limits and the transactional leg measure again and widen the sampling of the
   other files.
6. **The fifteen classes in both modes.** Measured from the test reports of one run of the fifteen classes (`-Pfast`,
   load 0.8 to 1.4), summing the time of each test method per mode: 3.0 s unmetered (what the classes cost before),
   2.3 s metered, so the metered mode adds 2.3 s of test time (the classes run concurrently: 12 s of wall time for the
   whole Maven run, its start included). Far below the 30 s of refinement 12, which does not apply: every test of the
   fifteen classes ### The deliberate break

In a copy of the tree, `ControlFlowEmitter` emitted the chunk countdown of its loops (`while` loops and range loops
charged in chunks) after the loop's body instead of before it, so that each iteration's stores ran before it was
charged. It was caught by:

- `ScriptSuiteTest`: 11 files of `limits/budget` failed, each on the line or the output of its trap (the trap came an
  iteration later);
- `LimitSweepTest`'s first run: the same files, and `MeteringAudit` on `ifLetInLoop` (a loop whose jump back skips the
  charge).

The injection legs found nothing the first run had not: an injected trap comes from the meter's own check wherever
the charge sits, and moving a charge after a store did not leave a half-done operation that a round trip or the
invariants see, since each store of the suite's loop bodies is complete in itself. The worktree was never changed.

## Step 3: transactions

### Method

Measured on 2026-12-14 with the command of the baseline, `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`, on the jars of this
step built with `-Pfast`, unmetered, then metered (`-jvmArgsAppend -Dscript.metered=true`, every limit off). `main`
has no transactions, so there is no pair: the thresholds compare rows of this step. Load average (one minute) 5.0 at
the start, just after a build, then 1.4 to 2.3. The VM holds `RealisticState` (ten modules of twenty variables,
5,000 entities, three maps of 1,000 entries, 200 capturing function values, 100 subscriptions, 20 Java objects) with
the opted-in host array `terrain` of 51,200 `i32`s (200 KB), and, in the rows `WithoutHostArray`, without it (plan
amendment 3.10).

### Results

Times in µs per transaction, with JMH's 99.9% interval; allocation is `gc.alloc.rate.norm`.

| Benchmark | Unmetered | Metered | Allocation | Threshold |
|-----------|----------:|--------:|-----------:|-----------|
| `empty` | 8.89 ± 0.13 | 9.10 ± 0.36 | 212,016 B | ≤ 25 µs |
| `emptyWithoutHostArray` | 1.67 ± 0.12 | 1.54 ± 0.07 | 6,960 B | ≤ 2 µs |
| `oneListChanged` | 22.35 ± 0.54 | 21.98 ± 0.38 | 490,936 B | ≤ 2 × `empty` + 21 µs (38.8; 39.2) |
| `oneListChangedWithoutHostArray` | 14.49 ± 0.14 | 14.53 ± 0.25 | 285,880 B | ≤ 2 × its `empty` + 21 µs (24.3; 24.1) |
| `rollback` | 15.21 ± 0.24 | 15.23 ± 0.21 | 213,392 B | ≤ 2 × `empty` (17.8; 18.2) |
| `rollbackWithoutHostArray` | 2.30 ± 0.06 | 2.33 ± 0.05 | 8,336 B | ≤ 2 × its `empty` (3.35; 3.09) |

### Verdicts

Every threshold holds, in both modes, by the plain ratio. A transaction without host arrays costs 1.5 to 1.7 µs on
the realistic state: a record and a retain of 200 cells and 100 handlers, and their releases. The 200 KB host array
adds 7.2 to 7.6 µs and 205 KB, its copy at the start (design TX7 estimated 10.3 µs per 200 KB). Changing one entity
copies the 5,000-entity list once, about 13 µs and 279 KB; a plain call changes it in place. A rollback writing one
cell costs 0.6 to 0.8 µs more than a commit without the host array, and about 6.2 µs more with it, the array's
contents written back. The metered rows match the unmetered ones: the transaction's work is the host's, not charged.

Two earlier versions missed thresholds and were changed (plan amendments 3.3 and 3.10): records built per cell, with
the cell's name, and each registry's entries copied into lists, put `emptyWithoutHostArray` at 8.95 µs (31 KB); the
actions called `world` through `vm.call` by name, which resolves method handles on every call and put
`rollbackWithoutHostArray` at 4.27 µs.

## Step 4: the VM size

### Method

Measured on 2026-12-14 with the command of the baseline, `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`, on two sets of jars
built with `-Pfast` and run on the class path: **before**, step 3's code (`7b576a8`, this step's base), and **step 4**,
this step's code. Each group ran four times in a row, alternating builds within each mode: before then step 4
unmetered, before then step 4 metered (`-jvmArgsAppend -Dscript.metered=true`, every limit off). Load average (one
minute) 1.0 to 2.0 during the runs (3.8 at the very start, just after a build). Machine and JDK as above.

The thresholds of design 17.2 compare with milestone 7's `main`. Step 3's unmetered classes are byte-identical to
`main`'s (the digest), and step 2 found its runtime within the unmetered rule, so **before, unmetered** stands for
`main` here: the column "against `main`" is step 4 metered over before unmetered, and the column "step 4's own cost"
compares each mode with itself. Ratios are given with the noise-rule ratio in parentheses (the lower bound of the
numerator's interval over the upper bound of the denominator's). Times in ns per call (µs for the save rows, as JMH
reports them in the benchmark's unit); allocation is `gc.alloc.rate.norm` in B/op, before and step 4, unmetered then
metered.

### Results

| Benchmark | Before, unmetered | Step 4, unmetered | Ratio | Before, metered | Step 4, metered | Ratio | Against `main` | Threshold |
|-----------|------------------:|------------------:|------:|----------------:|----------------:|------:|---------------:|-----------|
| `CopyOnWrite.script` | 21.54 ± 1.28 | 19.77 ± 1.52 | 0.918 (0.800) | 19.75 ± 0.40 | 21.72 ± 0.17 | 1.100 (1.070) | 1.008 (0.944) | ≤ 1.20 |
| `Lambda.scriptCreate` | 13.59 ± 0.69 | 14.09 ± 1.17 | 1.037 (0.905) | 16.72 ± 0.46 | 29.52 ± 0.81 | 1.765 (1.671) | 2.172 (2.010) | ≤ 1.30: **missed** |
| `Lambda.scriptScoped` | 5671.86 ± 82.01 | 5644.72 ± 190.04 | 0.995 (0.948) | 5916.46 ± 59.38 | 5917.97 ± 91.06 | 1.000 (0.975) | 1.043 (1.013) | ≤ 1.30 |
| `List.scriptAddStructs` | 45085.23 ± 1028.24 | 44925.12 ± 662.96 | 0.996 (0.960) | 43207.50 ± 587.97 | 53605.53 ± 1955.10 | 1.241 (1.179) | 1.189 (1.120) | ≤ 1.20 |
| `List.scriptSwapRemove` | 43236.28 ± 474.58 | 43211.21 ± 202.14 | 0.999 (0.984) | 45958.45 ± 745.18 | 52371.12 ± 681.42 | 1.140 (1.107) | 1.211 (1.183) | ≤ 1.20 (noise rule) |
| `Map.scriptInsert` | 8018.90 ± 364.92 | 7827.99 ± 96.52 | 0.976 (0.922) | 8232.84 ± 133.65 | 8896.85 ± 189.54 | 1.081 (1.041) | 1.109 (1.039) | ≤ 1.20 |
| `Map.scriptLookupInt` | 1417.17 ± 12.74 | 1417.33 ± 8.51 | 1.000 (0.985) | 1996.69 ± 155.96 | 1993.45 ± 172.70 | 0.998 (0.846) | 1.407 (1.273) | ≤ 1.20: **missed** (before already) |
| `Map.scriptLookupString` | 9553.71 ± 57.37 | 9709.69 ± 181.18 | 1.016 (0.991) | 11163.16 ± 270.14 | 10983.78 ± 298.22 | 0.984 (0.935) | 1.150 (1.112) | ≤ 1.20 |
| `Map.scriptLookupStruct` | 3061.95 ± 12.98 | 3060.50 ± 15.27 | 1.000 (0.990) | 3716.83 ± 20.78 | 3717.20 ± 30.36 | 1.000 (0.986) | 1.214 (1.199) | ≤ 1.20 (noise rule) |
| `RecordBoundary.scriptFloats` | 33.62 ± 0.69 | 31.78 ± 0.21 | 0.945 (0.920) | 35.46 ± 0.77 | 34.74 ± 0.74 | 0.980 (0.938) | 1.033 (0.991) | ≤ 1.20 |
| `RecordBoundary.scriptRecord` | 7944.28 ± 1031.37 | 7297.91 ± 403.51 | 0.919 (0.768) | 7788.35 ± 133.41 | 7858.74 ± 331.29 | 1.009 (0.950) | 0.989 (0.839) | ≤ 1.20 |
| `Save.restore` | 2282.62 ± 341.02 | 2377.67 ± 566.66 | 1.042 (0.690) | 2416.95 ± 346.70 | 2490.90 ± 348.47 | 1.031 (0.775) | 1.091 (0.817) | none |
| `Save.restoreInstall` | 994.75 ± 194.88 | 877.55 ± 153.20 | 0.882 (0.609) | 999.20 ± 185.17 | 1042.07 ± 153.47 | 1.043 (0.750) | 1.048 (0.747) | none |
| `Save.save` | 410.46 ± 8.29 | 415.37 ± 16.18 | 1.012 (0.953) | 453.92 ± 43.33 | 437.87 ± 35.98 | 0.965 (0.808) | 1.067 (0.960) | none |
| `StructArray.scriptHostUpdate` | 3421.11 ± 49.91 | 3451.04 ± 52.95 | 1.009 (0.979) | 3427.99 ± 37.28 | 3509.97 ± 56.62 | 1.024 (0.997) | 1.026 (0.995) | none |
| `StructArray.scriptIndexed` | 524.63 ± 9.23 | 525.95 ± 5.41 | 1.003 (0.975) | 527.46 ± 8.93 | 537.93 ± 13.26 | 1.020 (0.978) | 1.025 (0.983) | ≤ 1.65 |
| `StructArray.scriptNbody` | 3462631.02 ± 54004.41 | 3447013.89 ± 10900.00 | 0.995 (0.977) | 3442766.34 ± 11260.06 | 3453894.54 ± 38060.35 | 1.003 (0.989) | 0.997 (0.971) | ≤ 1.05 |
| `StructArray.scriptScale` | 531.27 ± 10.95 | 539.08 ± 8.70 | 1.015 (0.978) | 540.89 ± 8.84 | 538.77 ± 10.19 | 0.996 (0.962) | 1.014 (0.975) | ≤ 1.05 |
| `StructArray.scriptSmallLoops` | 7352.81 ± 311.45 | 7175.51 ± 66.52 | 0.976 (0.928) | 7951.75 ± 88.53 | 7763.87 ± 73.97 | 0.976 (0.956) | 1.056 (1.003) | ≤ 1.65 |
| `StructArray.scriptSum` | 9306.32 ± 89.91 | 9255.00 ± 26.44 | 0.994 (0.982) | 9345.80 ± 95.19 | 9266.13 ± 23.94 | 0.991 (0.979) | 0.996 (0.984) | ≤ 1.05 |
| `StructArray.scriptUpdate` | 3483.69 ± 65.97 | 3443.37 ± 38.68 | 0.988 (0.959) | 3447.18 ± 53.66 | 3476.29 ± 23.69 | 1.008 (0.986) | 0.998 (0.973) | ≤ 1.65 |
| `WideStruct.script` | 4197.25 ± 34.15 | 4171.43 ± 70.75 | 0.994 (0.969) | 4198.10 ± 56.27 | 4047.98 ± 43.88 | 0.964 (0.941) | 0.964 (0.946) | ≤ 1.20 |

Allocation per call is the same in the four runs for every row (`Lambda.scriptCreate` 72 B, `List.scriptAddStructs`
395,480 B, `Map.scriptInsert` 44,792 B, `RecordBoundary.scriptRecord` 24,000 B, `StructArray.scriptNbody` 24 B, the
others none), but for `Save.restore` and `Save.restoreInstall`, which allocate 3% and 7% more metered (3.05 MB against
2.97 MB, 644 KB against 602 KB): the walk that sets the size after the restore.

### Verdicts

**Unmetered.** The geometric mean of step 4 over before is 0.986 over the 22 rows, the largest 1.042
(`Save.restore`, whose intervals are ±15 to ±24%): within the unmetered rule (≤ 1.02, none above 1.05). The null
tests on the allocating paths cost nothing measurable; the per-element paths are unchanged, as the digest shows.

**Metered, step 4's own cost.** Adding to a list costs about 1 ns per element (`List.scriptAddStructs` ×1.24, 10,000
adds; `List.scriptSwapRemove` ×1.14), the twins' `grow` and `shrink` through the shape's meter; `Map.scriptInsert`
×1.08, `CopyOnWrite.script` ×1.10 (its copy's size); lookups, struct arrays, wide structs, record boundaries and
saves are unchanged. **`Lambda.scriptCreate` misses its threshold**: ×1.77 over before and ×2.17 over `main` (noise
rule 2.01), against ≤ 1.30. The cause is VS3, not the accounting: a variant with the mortality but without the
grow and shrink of function values measured 24.1 and 25.9 ns against 26.4 and 27.7 ns for step 4 (`-f 2`,
alternated), against 16.7 ns before. A value capturing two `i32`s was immortal before; it is now mortal, so each
call counts its holders where an immortal value skipped them, and its store releases the former value through the
release walk. The design's spike measured ×1.17 for this. Keeping such values immortal would leave their bytes
in the size forever (VS3's reason), so this is recorded as missed for a design decision.
**`Map.scriptLookupInt` misses** ≤ 1.20 too (×1.41 over `main`, noise rule 1.27), but before measured the same
(1,997 ± 156 against 1,993 ± 173 ns): the metered probe loop of the lookup helper (step 1), not step 4. Every other
row is within its threshold, `List.scriptSwapRemove` (×1.21, noise rule 1.18) and `Map.scriptLookupStruct` (×1.21,
noise rule 1.20) by the noise rule.

## Step 5: call depth

### Method

Measured on 2026-12-14 and 2026-12-15 with the command of the baseline, `-f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc`, on
jars built with `-Pfast` and run on the class path: **before**, step 4's code (`e7adc4b`, this step's base), and **step
5**, this step's code. The unmetered group (`Event.scriptDispatch*`, `Limits.scriptFib`, `Module.scriptCrossModuleCall`,
`FunctionValue.scriptCall*`) ran four times, alternating builds (before, step 5, step 5, before); the metered group
once per build (`-jvmArgsAppend -Dscript.metered=true`, every limit off). `FunctionValue.scriptCallMegamorphic` ran
again with `-f 5`, alternated, against two variants (below). Load average (one minute) 0.4 to 2.0. Machine and JDK as
above. No row allocates.

### Results

Unmetered, ns per call, the two runs of each build:

| Benchmark | Before | Step 5 | Ratio | Threshold |
|-----------|-------:|-------:|------:|-----------|
| `Event.scriptDispatch` | 46.47 ± 0.19, 47.46 ± 1.62 | 49.55 ± 1.04, 49.46 ± 0.80 | 1.054; 1.032 over the baseline's 47.95 | ≤ 1.05 over the baseline |
| `Event.scriptDispatchMany` | 4,617 ± 149, 4,453 ± 65 | 4,392 ± 75, 4,391 ± 143 | 0.968; 0.961 over the baseline's 4,570 | ≤ 1.05 over the baseline |
| `Event.scriptDispatchMortal` | 51.93 ± 0.89, 51.58 ± 0.38 | 54.16 ± 0.98, 55.90 ± 2.65 | 1.064 | none |
| `FunctionValue.scriptCallMegamorphic` | 53,760 ± 568, 53,916 ± 304 | 60,348 ± 520, 60,378 ± 376 | 1.121 | unmetered rule: **missed** (below) |
| `FunctionValue.scriptCallMonomorphic` | 38,003 ± 154, 38,514 ± 599 | 38,351 ± 686, 38,013 ± 144 | 0.999 | unmetered rule |
| `Limits.scriptFib` | 17,909 ± 99, 17,951 ± 204 | 17,913 ± 147, 18,297 ± 503 | 1.010 | unmetered rule |
| `Module.scriptCrossModuleCall` | 3,320 ± 22, 3,313 ± 11 | 3,327 ± 39, 3,334 ± 39 | 1.004 | unmetered rule |

Metered, ns per call, and the cost per metered call against the unmetered before (which stands for `main`, as in step
4):

| Benchmark | Before, metered | Step 5, metered | Metered calls per call | Per metered call | Threshold |
|-----------|----------------:|----------------:|-----------------------:|-----------------:|-----------|
| `Limits.scriptFib` | 50,138 ± 237 | 50,493 ± 697 | 21,891 | 1.49 ns | ≤ 2.5 ns |
| `Module.scriptCrossModuleCall` | 3,782 ± 90 | 3,681 ± 93 | 10,000 | 0.04 ns | ≤ 2.5 ns |
| `FunctionValue.scriptCallMegamorphic` | 61,659 ± 1,433 | 66,221 ± 1,697 | 10,000 | 1.24 ns | ≤ 2.5 ns |
| `FunctionValue.scriptCallMonomorphic` | 47,419 ± 1,285 | 47,408 ± 1,645 | 10,000 | 0.92 ns | ≤ 2.5 ns |
| `Event.scriptDispatch` | 52.66 ± 0.63 | 59.33 ± 1.41 | 10 | 1.24 ns | ≤ 2.5 ns |
| `Event.scriptDispatchMany` | 4,896 ± 110 | 5,038 ± 156 | 1,000 | 0.50 ns | ≤ 2.5 ns |
| `Event.scriptDispatchMortal` | 91.36 ± 0.55 | 98.05 ± 2.18 | 10 | 4.63 ns | ≤ 2.5 ns: **missed** (3.96 before, step 4's mortal values) |

### Verdicts

**Event, unmetered.** The dispatch's record (the push in `snapshot`, the pop in the instance `finish`) costs about 2
ns per raise: `scriptDispatch` ×1.05 over before and ×1.03 over the baseline, within ≤ 1.05; `scriptDispatchMany`
0.96, the per-handler path untouched.

**Metered.** The weights change only constants: `fib`, cross-module calls and function values are unchanged against
before metered, at most 1.49 ns per metered call. A metered raise costs about 6.7 ns more than before (its 10 units
charged and given back, the record's depth): 0.67 ns per handler call of `scriptDispatch`, 1.24 ns in all. The mortal
dispatch's 4.63 ns per handler call is step 4's (3.96 before this step: the mortal values of VS3, as
`Lambda.scriptCreate`), with this step's 0.67 ns on top.

**`FunctionValue.scriptCallMegamorphic`, unmetered: missed**, ×1.12 in the group (60.3 µs against 53.8), ×1.06
over the alternated repeat runs (step 5: six runs, 57.9 to 61.5, mean 59.2; before: five, 54.1 to 56.7, mean 55.7). The generated classes are byte-identical (the digest),
so the cost is in the runtime classes this step changed. Not layout: step 4's code with one unused `long` field in
`Counted` measured 55.3 and 55.0 µs against 55.4. Partly the frozen accounting on the immortal paths of retain and
release (amendment 2): the same code with those helpers emptied and the field removed measured 56.2 and 58.1 µs
against 59.0 and 59.4, about 2 µs; reading the meter only for a frozen copy (`Counted.sizeMeter`) is in this step's
code. The other half, about 2 µs or 0.2 ns per call, was not found; the monomorphic row, which runs the same paths
through one value, is unchanged (0.999). Recorded as missed for the review.

## Step 6: runtime work and deterministic maps

### Method

Measured on 2026-12-15 with the command of the baseline on jars built with `-Pfast` and run on the class path:
**`main`**, as in step 2 (`baf3b6d` with step 2's benchmark sources); **before**, step 5's code (`c363f57`, this step's
base); **step 6**, this step's code. Runs used `-f 3` (or `-f 4` to `-f 6` where named) with 3 to 5 warm-up and
measurement iterations of 1 s; the pairs that decide a threshold ran alternated in both orders. A metered run adds
`-jvmArgsAppend -Dscript.metered=true`, every limit off. Times in ns per call with JMH's 99.9% interval; the ratio and
the noise rule as in step 2. Load average (one minute) below 2. Machine and JDK as above.

### Step 5's unmetered regression (item 1)

The regression, and one more that checking the other unmetered rows found, had two causes, both moved to the
metered side:

- **the frozen accounting on the retain and release paths** (step 5 amendments 2 and 14), which every immortal value
  went through: frozen copies now count per reference held, by the stores that count strings (plan, step 6 amendment
  1), and `Counted`'s paths are milestone 7's again;
- **the host entry**, which tested the meter and recorded the dispatch stack's depth on every entry: checking the other
  unmetered rows after the first fix showed `JavaCallback.scriptCall` at 1.15 (7,133 ± 35 against 6,185 ± 143) and
  `Event.scriptDispatch` at 1.10 (51.83 ± 0.69 against 47.15 ± 0.97). Host entries are now split per mode and dispatch
  records are kept in a metered VM only (amendment 2).

Unmetered, against `main`, on this step's final code:

| Benchmark | `main` | Step 6 | Ratio | Threshold |
|-----------|-------:|-------:|------:|-----------|
| `FunctionValue.scriptCallMegamorphic` (`-f 5`, step 6 first) | 55,880 ± 1,212 | 55,376 ± 1,605 | 0.991 | ≤ 1.02 |
| `FunctionValue.scriptCallMegamorphic` (`-f 5`, `main` first) | 56,018 ± 1,393 | 57,982 ± 3,096 | 1.035 (noise rule 0.97) | ≤ 1.02 |
| `FunctionValue.scriptCallMonomorphic` | 39,587 ± 1,236 | 40,241 ± 1,016 | 1.017 (0.98) | unmetered rule |
| `JavaCallback.scriptCall` | 6,193 ± 120 | 6,120 ± 316 | 0.988 | unmetered rule |
| `Event.scriptDispatch` | 48.32 ± 1.35 | 47.44 ± 0.43 | 0.982 | ≤ 1.05 over the baseline |
| `Event.scriptDispatchMany` | 4,582 ± 264 | 4,567 ± 235 | 0.997 | ≤ 1.05 over the baseline |
| `Event.scriptDispatchMortal` | 52.89 ± 1.36 | 52.66 ± 0.90 | 0.996 | none |
| `Lambda.scriptCreate` | 12.36 ± 0.16 | 13.30 ± 0.94 | 1.077 (noise rule 0.99) | unmetered rule |
| `Lambda.scriptScoped` | 5,719 ± 193 | 5,751 ± 192 | 1.006 | unmetered rule |

The megamorphic mean over the two alternated pairs is 56,679 against 55,949, 1.013; with the frozen accounting alone
removed, two earlier alternated pairs measured 0.982 and 1.011. `Lambda.scriptCreate` measured 1.03 in an alternated
`-f 5` pair (14.66 ± 0.51 against 14.27 ± 0.63, noise rule 0.97); `main`'s own runs spread from 12.4 to 14.3 ns.
Generated unmetered classes are byte-identical to `main`'s (the digest).

### Metered `Event.scriptDispatchMortal` (item 2)

Metered, `scriptDispatch` measured 59.28 (before: 57.96) and `scriptDispatchMortal` 97.91 (before: 95.09): about 4.6
ns per handler call, 3.4 ns of it the protection of a mortal handler value (its push on the pin stack, its holder count
and its release at the unwind; F9 and VS3), which a mortal value needs. Nothing avoidable was found: it stays missed.

### The map lookup's charge (item 3)

The probe loop of `$find$n` no longer counts its probes with the loop countdown. Two forms were measured before the
one kept (`Map.scriptLookupInt`, metered, against `main` unmetered at 1,452.9 ± 70.3):

| Form | Metered | Ratio |
|------|--------:|------:|
| before (the loop countdown) | 1,869 ± 83 (`-f 8`) | 1.29 |
| `MapStorage.chargeProbes(start, slot)`, `1 + probes / 16`, before each return | 1,609 ± 7 in one run; 1,613 to 3,737 per fork in the next two (`-f 6`) | 1.11 to 2.6 |
| an inline `Meter.charge(1 + probes / 16)` | 2,580 ± 604 (`-f 6`: 2.1 µs in some forks, 3.5 in the others) | 1.78 |
| a local count, and `Meter.charge(probes / 16)` only from 16 probes (kept) | 1,512 ± 4 (`-f 6`, every fork 1,504 to 1,518) | 1.04 |

The larger forms kept the helper from inlining in some forks. The kept form charges nothing for a lookup of fewer than
16 probes: its constant part is in the calling code's weight or loop iterations (plan, step 6 amendment 4).

### Results

Metered step 6 against `main` unmetered (the threshold's ratio), and step 6 unmetered against `main`:

| Benchmark | `main` | Step 6, metered | Ratio | Step 6, unmetered | Ratio | Threshold |
|-----------|-------:|----------------:|------:|------------------:|------:|-----------|
| `Map.scriptInsert` (`-f 5`) | 7,918 ± 206 | 9,435 ± 518 | 1.192 (noise rule 1.11) | 7,966 ± 277 | 1.007 | ≤ 1.20 |
| `Map.scriptLookupInt` | 1,452.9 ± 70.3 | 1,520.7 ± 13.8 | 1.047 | 1,420.6 ± 31.9 | 0.978 | ≤ 1.20 |
| `Map.scriptLookupString` | 9,731 ± 219 | 11,428 ± 115 | 1.174 (1.14) | 9,659 ± 152 | 0.993 | ≤ 1.20 |
| `Map.scriptLookupStruct` | 3,112 ± 49 | 3,292 ± 47 | 1.058 | 3,110 ± 103 | 0.999 | ≤ 1.20 |
| `Sort.scriptSortBy` | 1,798,321 ± 11,794 | 1,868,459 ± 19,273 | 1.039 | 1,873,132 ± 45,439; 1,820,886 ± 11,669 | 1.041; 1.013 | ≤ 1.20 |
| `Sort.scriptSortInts` | 673,380 ± 20,977 | 680,289 ± 12,007 | 1.010 | 668,346 ± 12,627 | 0.993 | ≤ 1.20 |
| `RemoveWhere.scriptInlined` | 64,454 ± 820 | 70,413 ± 3,062 | 1.092 | 65,134 ± 690 (`-f 4`) | 1.011 | ≤ 1.20 |
| `List.scriptAddStructs` | 45,541 ± 1,209 | 50,927 ± 820 | 1.118 | 45,721 ± 550 | 1.004 | ≤ 1.20 |
| `List.scriptSwapRemove` | 42,741 ± 333 | 51,120 ± 2,245 | 1.196 (noise rule 1.14) | 43,404 ± 480 | 1.016 | ≤ 1.20 |

### Verdicts

**Metered: held**, every row ≤ 1.20. `Map.scriptLookupInt`, which missed at 1.41 since step 4, is 1.05. The list rows
are step 4's (before: `scriptAddStructs` 52,966 ± 2,005, `scriptSwapRemove` 52,165 ± 1,089), and so is
`RemoveWhere` (69,913 ± 1,963 before). `Map.scriptInsert` is the closest: 1.19, against 1.11 at step 4 and 9,135 ± 809
before (1.15). One change took it from 10.3 µs, as this step first measured it, to 9.4: `Storage.sizeBytes`
counts the rows of its entries at once and walks only the reference columns, rather than each entry's row and columns
(the release of each map the benchmark builds takes its size). The probe charge is not the rest: with it removed the
row measured 10,057 ± 225 against 10,287 ± 258. The remaining 0.3 µs over before was not traced further; the
allocation per call is unchanged (44.8 KB).

**Unmetered: unchanged.** `RemoveWhere.scriptInlined` measured 1.12 (72,153 ± 5,763) with the finishing pass's charge
tested in `removeMarked` itself; the charge moved into a twin (`removeMarkedMetered`), it is 1.01. Every other row is
within the unmetered rule. Generated unmetered classes are byte-identical to `main`'s.

## Steps 8 and 9: fault isolation and dispatch under limits

One short check, not a campaign (step 10 measures): unmetered `EventBenchmark.scriptDispatch` and
`scriptDispatchMany`, one fork, three warm-up and three measured iterations of one second, the jars of step 9 built with
`-Pfast`, the same machine with a load average of 2 to 4.4 (0.6 to 1.2 for the baseline).

| Code | `scriptDispatch` | `scriptDispatchMany` |
|------|-----------------:|---------------------:|
| baseline (milestone 7) | 47.95 ± 1.63 ns/op | 4,570.0 ± 129.8 ns/op |
| step 9 as committed (`73fbc02`) | 77.81 ± 20.98 ns/op (1.62) | 7,048.0 ± 534.9 ns/op (1.54) |
| step 9, the handler recorded by index | 69.20 ± 3.42 ns/op (1.44) | 6,108.9 ± 892.0 ns/op (1.34) |

The one cheaper form tried: `activeValue` records the handler as an `int` index into the record's snapshot instead of
two reference stores (an entry and its value) per handler. Both rows stay above the bound of 1.05; the load during the
runs makes the size of the regression uncertain, and step 10's measurement decides it. Per handler, the dispatch now
reads the record, stores the index and tests one field (`needsAttention`), in both modes since step 8.

**The fix: no bookkeeping on the unmetered path where nothing goes wrong** (plan amendment 13). An unmetered dispatch
pushes its record at its first trap only, `enter` and `leave` are milestone 7's again, and `activeValue` reads the
entry's live value, `null` only while a module is disabled or blocked (or always in a metered VM, which takes the
full check). One `int` store per handler stays, the index of the entry called, since the bridge gives the trap path
neither the entry nor its value. Two alternated runs of each, two forks, three warm-up and five measured iterations of
one second, load average 1.3 to 1.5; milestone 7's code (`f3b959d`, step 7) measured in the same session for
reference:

| Code | `scriptDispatch` | `scriptDispatchMany` |
|------|-----------------:|---------------------:|
| baseline (milestone 7) | 47.95 ± 1.63 ns/op | 4,570.0 ± 129.8 ns/op |
| before (`33430b3`), runs 1 and 2 | 65.47 ± 1.09, 64.76 ± 0.50 ns/op (1.36) | 5,754 ± 136, 5,787 ± 172 ns/op (1.26) |
| after, runs 1 and 2 | 49.79 ± 0.39, 49.93 ± 0.84 ns/op (1.04) | 4,821 ± 108, 4,812 ± 73 ns/op (1.05) |
| step 7 (`f3b959d`), same session | 46.86 ± 0.59 ns/op | 4,396.7 ± 96.9 ns/op |

Over the baseline's figures both are within 1.05 (1.040 and 1.054, rounded); over step 7 measured the same session
they are 1.06 and 1.10. What remains is the index store: with it removed (no trap attribution, so not a correct
build), the same session measured 47.3 and 4,520 to 4,545 ns/op, step 7's figures. The store's cost also depends on
the layout of `Subscription`: with `live` declared next to `registry`, which the fast path both reads, the
`scriptDispatchMany` runs stay at 4,800 to 4,900 ns/op; other layouts measured 5,000 to 5,500.

## Step 10: the milestone's record

### Method

Measured on 2026-12-15 with the command of the baseline, `-f 2 -wi 3 -i 5 -w 1s -r 1s -prof gc`, on three sets of
jars run in one session: **milestone 7** (the baseline's jars: `716f37d` with `EventBenchmark.scriptDispatchMany`),
and this step's code (built with `-Pfast`) **unmetered** and **metered** (`-jvmArgsAppend -Dscript.metered=true`,
every limit off). The rows are every benchmark that runs script code: the `java*` reference rows, `Reload.setupOnly`
and the cold snippet rows are left out. They ran in three groups of 24 to 27 rows (`Bridge` to `Limits`, `Limits` to
`Snippet`, `Sort` to `WideStruct`), milestone 7, unmetered then metered for each group, each command under ten
minutes; load average (one minute) 1.1 to 1.7. The five unmetered rows above 1.05 ran again, milestone 7 then
unmetered, and the table gives the rerun. Rows that milestone 7's jars do not have (`Limits`, `Transaction`) compare
metered with unmetered only, whose classes are milestone 7's (MS2).

Times per call of the benchmark method, with JMH's 99.9% interval; allocation in B/op, unmetered / metered ("none"
below 0.5 in both).

| Benchmark | Unit | Milestone 7 | Unmetered | Metered | Unmetered / M7 | Metered / M7 | Metered / unmetered | Allocation |
|-----------|------|------------:|----------:|--------:|---------------:|-------------:|--------------------:|-----------:|
| `Bridge.scriptFloats` | ns | 4.056 ± 0.025 | 4.074 ± 0.026 | 6.903 ± 0.049 | 1.005 | 1.702 | 1.694 | none |
| `Bridge.scriptRecords` | ns | 6.148 ± 0.179 | 6.097 ± 0.054 | 9.646 ± 0.062 | 0.992 | 1.569 | 1.582 | 24 / 24 |
| `CallOverhead.script` | ns | 3.723 ± 0.038 | 3.863 ± 0.087 | 6.460 ± 0.084 | 1.038 | 1.735 | 1.672 | none |
| `CopyOnWrite.script` | ns | 18.46 ± 7.916 | 13.45 ± 0.043 | 21.51 ± 0.270 | 0.729 | 1.166 | 1.599 | none |
| `Event.scriptDispatch` | ns | 46.93 ± 1.117 | 49.60 ± 0.345 | 136.1 ± 1.589 | 1.057 | 2.900 | 2.744 | none |
| `Event.scriptDispatchMany` | ns | 4393 ± 111.3 | 4838 ± 25.15 | 13865 ± 178.3 | 1.101 | 3.156 | 2.866 | none |
| `Event.scriptDispatchMortal` | ns | 51.56 ± 0.273 | 55.07 ± 0.331 | 191.9 ± 32.05 | 1.068 | 3.723 | 3.486 | none |
| `FunctionValue.scriptCallMegamorphic` | ns | 54427 ± 826.7 | 54543 ± 1007 | 61259 ± 784.2 | 1.002 | 1.126 | 1.123 | none |
| `FunctionValue.scriptCallMonomorphic` | ns | 38317 ± 1094 | 37950 ± 149.6 | 46173 ± 270.2 | 0.990 | 1.205 | 1.217 | none |
| `HostFunction.scriptEngineHandle` | ns | 976.7 ± 40.78 | 933.5 ± 4.551 | 936.9 ± 3.392 | 0.956 | 0.959 | 1.004 | none |
| `HostFunction.scriptVmHandle` | ns | 975.9 ± 15.71 | 936.3 ± 6.449 | 936.0 ± 3.604 | 0.959 | 0.959 | 1.000 | none |
| `HostFunction.scriptVmLambda` | ns | 936.8 ± 6.596 | 935.1 ± 4.247 | 934.8 ± 3.209 | 0.998 | 0.998 | 1.000 | none |
| `Install.install` | µs | 920.6 ± 80.14 | 864.1 ± 43.80 | 931.5 ± 69.31 | 0.939 | 1.012 | 1.078 | 204070 / 212564 |
| `JavaCall.scriptGetterAndSetter` | ns | 937.9 ± 2.087 | 938.7 ± 7.510 | 939.1 ± 6.269 | 1.001 | 1.001 | 1.000 | none |
| `JavaCall.scriptMappedCall` | ns | 939.5 ± 8.685 | 936.7 ± 15.76 | 935.6 ± 1.484 | 0.997 | 0.996 | 0.999 | none |
| `JavaCall.scriptStaticMethod` | ns | 940.2 ± 14.88 | 933.0 ± 1.667 | 934.8 ± 2.659 | 0.992 | 0.994 | 1.002 | none |
| `JavaCallback.scriptCall` | ns | 5937 ± 39.13 | 5918 ± 132.0 | 8338 ± 30.32 | 0.997 | 1.404 | 1.409 | none |
| `Lambda.scriptCreate` | ns | 12.08 ± 0.121 | 12.51 ± 0.422 | 28.23 ± 0.172 | 1.036 | 2.337 | 2.257 | 80 / 80 |
| `Lambda.scriptScoped` | ns | 5545 ± 48.06 | 5508 ± 79.60 | 5693 ± 61.59 | 0.993 | 1.027 | 1.034 | none |
| `Limits.scriptClearRefill` | ns | — | 33.99 ± 0.207 | 472.6 ± 1.845 | — | — | 13.902 | 0 / 1672 |
| `Limits.scriptFib` | ns | — | 17905 ± 94.86 | 52819 ± 764.8 | — | — | 2.950 | none |
| `Limits.scriptHeavyArms` | ns | — | 2395 ± 65.58 | 2435 ± 7.065 | — | — | 1.016 | none |
| `Limits.scriptHelperLoop` | ns | — | 384.7 ± 1.946 | 392.9 ± 9.065 | — | — | 1.021 | none |
| `Limits.scriptRangeSum` | ns | — | 305.3 ± 2.290 | 303.6 ± 8.659 | — | — | 0.994 | none |
| `Limits.scriptSearch` | ns | — | 5.799 ± 0.247 | 10.38 ± 0.194 | — | — | 1.790 | none |
| `Limits.scriptWhileLocals` | ns | — | 938.9 ± 13.54 | 1078 ± 3.941 | — | — | 1.148 | none |
| `Limits.scriptWhileSum` | ns | — | 304.6 ± 2.357 | 448.6 ± 4.557 | — | — | 1.473 | none |
| `List.scriptAddStructs` | ns | 44685 ± 564.9 | 44738 ± 510.6 | 56107 ± 818.1 | 1.001 | 1.256 | 1.254 | 395488 / 395312 |
| `List.scriptSwapRemove` | ns | 42662 ± 594.5 | 42536 ± 340.5 | 55712 ± 562.0 | 0.997 | 1.306 | 1.310 | none |
| `Map.scriptInsert` | ns | 7736 ± 68.69 | 7899 ± 263.2 | 9393 ± 85.85 | 1.021 | 1.214 | 1.189 | 44800 / 44584 |
| `Map.scriptLookupInt` | ns | 1403 ± 21.33 | 1409 ± 35.74 | 1681 ± 39.82 | 1.004 | 1.198 | 1.194 | none |
| `Map.scriptLookupString` | ns | 9442 ± 77.43 | 9555 ± 100.3 | 11346 ± 201.9 | 1.012 | 1.202 | 1.187 | none |
| `Map.scriptLookupStruct` | ns | 3052 ± 18.86 | 3051 ± 8.743 | 3277 ± 18.80 | 1.000 | 1.074 | 1.074 | none |
| `Match.scriptStrings` | ns | 2609 ± 101.5 | 2612 ± 83.66 | 3498 ± 50.93 | 1.001 | 1.341 | 1.339 | none |
| `Match.scriptSum` | ns | 1878 ± 4.237 | 1948 ± 65.09 | 1899 ± 33.90 | 1.037 | 1.011 | 0.975 | none |
| `Match.scriptTypes` | ns | 1301 ± 8.970 | 1300 ± 6.751 | 1328 ± 34.39 | 0.999 | 1.021 | 1.022 | none |
| `Module.scriptCrossModuleCall` | ns | 3308 ± 8.677 | 3324 ± 57.95 | 3648 ± 56.16 | 1.005 | 1.103 | 1.097 | none |
| `Module.scriptLocalCall` | ns | 3308 ± 26.37 | 3310 ± 22.04 | 3313 ± 12.85 | 1.001 | 1.001 | 1.001 | none |
| `ModuleVariable.script` | ns | 1251 ± 7.603 | 1257 ± 29.50 | 1253 ± 6.358 | 1.005 | 1.002 | 0.997 | none |
| `RecordBoundary.scriptFloats` | ns | 31.87 ± 0.736 | 32.22 ± 1.191 | 34.41 ± 0.091 | 1.011 | 1.080 | 1.068 | none |
| `RecordBoundary.scriptRecord` | ns | 7896 ± 648.5 | 7713 ± 112.4 | 7701 ± 125.3 | 0.977 | 0.975 | 0.998 | 24000 / 24000 |
| `Reload.endToEnd` | µs | 2251 ± 208.0 | 2228 ± 212.7 | 2441 ± 291.1 | 0.990 | 1.084 | 1.096 | 6623040 / 6927825 |
| `Reload.reload` | µs | 1859 ± 231.8 | 1846 ± 326.2 | 1891 ± 129.9 | 0.993 | 1.017 | 1.024 | 6244270 / 6477077 |
| `Reload.reloadEmpty` | µs | 385.4 ± 39.17 | 357.4 ± 50.23 | 356.9 ± 39.21 | 0.927 | 0.926 | 0.998 | 1214016 / 1289664 |
| `RemoveWhere.scriptInlined` | ns | 64479 ± 1370 | 64340 ± 1579 | 77427 ± 1027 | 0.998 | 1.201 | 1.203 | 0 / 1 |
| `Result.scriptErr` | ns | 593813 ± 24121 | 569151 ± 6763 | 576877 ± 10158 | 0.958 | 0.971 | 1.014 | 728004 / 728004 |
| `Result.scriptOk` | ns | 944.5 ± 19.48 | 934.8 ± 4.705 | 937.9 ± 5.695 | 0.990 | 0.993 | 1.003 | none |
| `Return.scriptReferences` | ns | 2816 ± 56.62 | 2822 ± 85.31 | 2775 ± 9.410 | 1.002 | 0.985 | 0.983 | none |
| `Save.restore` | µs | 2034 ± 115.5 | 2058 ± 118.9 | 2210 ± 147.9 | 1.011 | 1.086 | 1.074 | 2984513 / 3067931 |
| `Save.restoreInstall` | µs | 719.7 ± 25.30 | 747.7 ± 33.74 | 783.7 ± 14.73 | 1.039 | 1.089 | 1.048 | 610980 / 649492 |
| `Save.save` | µs | 400.4 ± 6.316 | 406.5 ± 9.417 | 400.6 ± 4.827 | 1.015 | 1.000 | 0.985 | 1713307 / 1713107 |
| `Snippet.cachedEvaluate` | ns | 27.58 ± 1.665 | 28.80 ± 0.350 | 31.72 ± 1.213 | 1.044 | 1.150 | 1.101 | 24 / 24 |
| `Snippet.cachedHandle` | ns | 5.292 ± 0.040 | 5.314 ± 0.053 | 8.519 ± 0.041 | 1.004 | 1.610 | 1.603 | none |
| `Sort.scriptSortBy` | ns | 1801533 ± 27235 | 1795823 ± 23272 | 1858436 ± 42896 | 0.997 | 1.032 | 1.035 | 12 / 160077 |
| `Sort.scriptSortInts` | ns | 654561 ± 4688 | 671179 ± 16947 | 695294 ± 15041 | 1.025 | 1.062 | 1.036 | 5 / 80037 |
| `Spring.script` | µs | 7.565 ± 0.127 | 7.492 ± 0.053 | 7.270 ± 0.627 | 0.990 | 0.961 | 0.970 | 16000 / 16000 |
| `StateAccess.scriptGlobalVariable` | ns | 937.5 ± 7.490 | 936.3 ± 6.261 | 940.3 ± 9.184 | 0.999 | 1.003 | 1.004 | none |
| `StateAccess.scriptLocal` | ns | 932.5 ± 1.455 | 934.1 ± 4.427 | 940.5 ± 15.72 | 1.002 | 1.009 | 1.007 | none |
| `StateAccess.scriptModuleVariable` | ns | 938.2 ± 5.859 | 935.7 ± 3.480 | 943.4 ± 20.63 | 0.997 | 1.006 | 1.008 | none |
| `StructArray.scriptHostUpdate` | ns | 3474 ± 50.33 | 3417 ± 98.94 | 3422 ± 94.17 | 0.984 | 0.985 | 1.001 | none |
| `StructArray.scriptIndexed` | ns | 585.0 ± 160.0 | 528.4 ± 37.36 | 519.7 ± 2.521 | 0.903 | 0.888 | 0.983 | none |
| `StructArray.scriptNbody` | ns | 3694166 ± 322667 | 3590330 ± 12852 | 3437081 ± 46740 | 0.972 | 0.930 | 0.957 | 25 / 24 |
| `StructArray.scriptScale` | ns | 553.6 ± 21.09 | 533.0 ± 17.06 | 539.8 ± 14.91 | 0.963 | 0.975 | 1.013 | none |
| `StructArray.scriptSmallLoops` | ns | 7405 ± 126.7 | 6944 ± 187.4 | 7914 ± 183.2 | 0.938 | 1.069 | 1.140 | none |
| `StructArray.scriptSum` | ns | 9308 ± 186.6 | 9240 ± 30.92 | 9259 ± 61.49 | 0.993 | 0.995 | 1.002 | none |
| `StructArray.scriptUpdate` | ns | 3420 ± 40.58 | 3434 ± 43.67 | 3731 ± 508.9 | 1.004 | 1.091 | 1.086 | none |
| `Transaction.empty` | µs | — | 8.894 ± 0.237 | 8.896 ± 0.322 | — | — | 1.000 | 212024 / 212024 |
| `Transaction.emptyWithoutHostArray` | µs | — | 1.543 ± 0.042 | 1.538 ± 0.029 | — | — | 0.997 | 6968 / 6968 |
| `Transaction.oneListChanged` | µs | — | 21.95 ± 0.466 | 22.38 ± 0.853 | — | — | 1.020 | 490952 / 490952 |
| `Transaction.oneListChangedWithoutHostArray` | µs | — | 14.30 ± 0.242 | 14.59 ± 0.653 | — | — | 1.020 | 285896 / 285896 |
| `Transaction.rollback` | µs | — | 15.23 ± 0.263 | 15.87 ± 0.992 | — | — | 1.042 | 213400 / 213400 |
| `Transaction.rollbackWithoutHostArray` | µs | — | 2.439 ± 0.055 | 2.500 ± 0.192 | — | — | 1.025 | 8344 / 8344 |
| `Vector.scriptCallLarge` | ns | 42376 ± 300.0 | 42242 ± 245.2 | 42394 ± 379.4 | 0.997 | 1.000 | 1.004 | none |
| `Vector.scriptCallSmall` | ns | 910.6 ± 3.709 | 909.2 ± 1.703 | 915.1 ± 4.802 | 0.999 | 1.005 | 1.006 | none |
| `Vector.scriptLoop` | ns | 2166 ± 9.805 | 2170 ± 15.07 | 2208 ± 6.578 | 1.001 | 1.019 | 1.018 | none |
| `Vector.scriptLoopFloats` | ns | 2205 ± 6.118 | 2205 ± 10.32 | 2270 ± 26.28 | 1.000 | 1.029 | 1.029 | none |
| `WideStruct.script` | ns | 4018 ± 33.41 | 4042 ± 88.32 | 4063 ± 23.42 | 1.006 | 1.011 | 1.005 | none |

### Unmetered against milestone 7

Over the 63 rows both have, the geometric mean of the ratios is **0.993** (1.002 before the reruns), within 1.02.
Three rows stay above 1.05 after the rerun, all of them event dispatch: `Event.scriptDispatch` 1.057 (noise-rule
1.03), `scriptDispatchMortal` 1.068 (1.06), `scriptDispatchMany` 1.101 (1.07): the per-handler work an unmetered
dispatch kept after step 9's fix (the index store and the read of the entry's live value, plan amendment 13), 2.7 ns
per raise to ten handlers, 0.45 ns per handler of `scriptDispatchMany`. `CallOverhead.script` (1.058, then 1.038) and `CopyOnWrite.script` (1.229 with a
30% interval, then 0.729 with milestone 7's interval at 43%) were noise.

Allocation is unchanged on every row that allocated nothing, and grows by 8 bytes per counted object where objects
are made: `Lambda.scriptCreate` 72 to 80 B/op, `Install` and `Reload.reloadEmpty` 4% more. `Counted` gained
`frozenBytes`, a `long`, for the VM size's frozen copies (step 5), in both modes.

### Metered against milestone 7, by the thresholds of design 17.2

| Threshold | Rows | Result |
|-----------|------|--------|
| ≤ 1.10 | `Module.scriptLocalCall` 1.001, `Limits.scriptHelperLoop` 1.021 and `scriptHeavyArms` 1.016 (over unmetered), `Vector.scriptCallSmall` 1.005, `scriptLoopFloats` 1.029, `Match.scriptSum` 1.011, `scriptTypes` 1.021, `Match.scriptStrings` **1.341** (noise rule 1.27) | `Match.scriptStrings` missed |
| ≤ 1.05 | `Vector.scriptCallLarge` 1.000, `scriptLoop` 1.019, `Spring` 0.961, `StructArray.scriptNbody` 0.930, `scriptSum` 0.995, `scriptScale` 0.975, `Limits.scriptRangeSum` 0.994, `Limits.scriptWhileLocals` **1.148** (1.13, over unmetered) | `scriptWhileLocals` missed |
| ≤ 1.65, target 1.10 | `StructArray.scriptUpdate` 1.091 (noise rule 1.00), `scriptIndexed` 0.888, `scriptSmallLoops` 1.069 | met, target met |
| `while` reading a list ≤ 2.3, target 1.5 | `Limits.scriptWhileSum` 1.473 (over unmetered) | met, target met |
| ≤ 2.5 ns per metered call | `Limits.scriptFib` 1.59 ns (21,891 calls, over unmetered), `Module.scriptCrossModuleCall` 0.03 ns (ratio 1.103, noise rule 1.08), `FunctionValue.scriptCallMonomorphic` 0.79 ns, `scriptCallMegamorphic` 0.68 ns, `CallOverhead.script` **2.69 ns**, `Event.scriptDispatch` **8.96 ns**, `scriptDispatchMortal` **14.0 ns**, `scriptDispatchMany` **9.45 ns** per handler | `CallOverhead` and `Event` missed |
| ≤ 1.30 | `Lambda.scriptScoped` 1.027, `Lambda.scriptCreate` **2.337** | `scriptCreate` missed (step 4, VS3) |
| ≤ 1.20 | `Map.scriptInsert` 1.214 (noise rule 1.19), `scriptLookupInt` 1.198, `scriptLookupString` 1.202 (1.17), `scriptLookupStruct` 1.074, `Sort.scriptSortBy` 1.032, `scriptSortInts` 1.062, `RemoveWhere.scriptInlined` 1.201 (1.16), `WideStruct` 1.011, `List.scriptAddStructs` **1.256** (1.22), `scriptSwapRemove` **1.306** (1.27), `CopyOnWrite.script` **1.585** (1.55) | three missed |
| clear-and-refill ≤ 12 × | `Limits.scriptClearRefill` **13.90** (over unmetered) | missed |
| transactions | `empty` 8.90 µs (≤ 25), without the host array 1.54 µs (≤ 2); `oneListChanged` 22.4 µs (≤ 2 × 8.90 + 21); `rollback` 15.9 µs (≤ 17.8), without the host array 2.50 µs (≤ 3.08); metered within 1.05 of unmetered | met |
| allocation: none where none before | every row but `Sort`: `scriptSortBy` 160,077 and `scriptSortInts` 80,037 B/op metered | `Sort` missed |

Rows without a threshold, metered over milestone 7: `Bridge` 1.57 to 1.70, `JavaCallback.scriptCall` 1.40,
`Snippet.cachedHandle` 1.61 (3.2 ns per call, a host entry's grant, as `CallOverhead`), `Snippet.cachedEvaluate`
1.15, `Record.scriptFloats` 1.08, `Reload` and `Save` 0.93 to 1.09, `Install` 1.01; the others within 1.03. Over the 63
rows with a milestone 7 figure, the metered geometric mean is 1.163.

**The cost of the limit checks.** A metered engine with every limit off runs the same code as one with limits (a
limit is a value the same checks compare with), so the metered column is the cost of resource-limit checks: over the
77 rows, metered over unmetered has a geometric mean of 1.205, from 0.96 (`StructArray.scriptNbody`) to 13.9
(`Limits.scriptClearRefill`, the capacity policy rather than a check).

## Missed thresholds

| Step | Benchmark | Ratio | Threshold | Cause |
|------|-----------|------:|-----------|-------|
| 2 | `Limits.scriptWhileLocals`, metered | 1.08 (noise rule) | ≤ 1.05 | the loop countdown (step 2) |
| 4 | `Lambda.scriptCreate`, metered | 2.17 over `main` (noise rule 2.01) | ≤ 1.30 | VS3's mortal function values, a design decision |
| 4 | `Map.scriptLookupInt`, metered | 1.41 over `main` (noise rule 1.27) | ≤ 1.20 | the metered probe loop of the lookup helper (step 1); **resolved** in step 6, 1.05 |
| 5 | `FunctionValue.scriptCallMegamorphic`, unmetered | 1.06 to 1.12 | unmetered rule | the frozen accounting on the retain and release paths (step 5); **resolved** in step 6, 0.99 and 1.04, mean 1.01 |
| 5 | `Event.scriptDispatchMortal`, metered | 4.63 ns per metered call | ≤ 2.5 ns | step 4's mortal values (3.96 ns), plus the dispatch's 0.67 ns; nothing avoidable found in step 6 |
| 9 | `Event.scriptDispatch`, `scriptDispatchMany`, unmetered | 1.04, 1.05 over the baseline (1.06, 1.10 over step 7 measured alongside) | ≤ 1.05 | **resolved** in step 9's fix (plan amendment 13): no record until a trap; one `int` store per handler stays, the trap path's only way to the entry |
| 10 | `Event.scriptDispatch`, `scriptDispatchMortal`, `scriptDispatchMany`, unmetered | 1.057, 1.068, 1.101 over milestone 7 after a rerun | ≤ 1.05 | the per-handler index store left by step 9's fix |
| 10 | `Event.scriptDispatch*`, metered | 9.0 to 14.0 ns per handler (0.36 to 0.63 in step 2) | ≤ 2.5 ns | likely step 9's per-module shares and dispatch records (ED1, ED2); not investigated |
| 10 | `CallOverhead.script`, metered | 2.69 ns per call | ≤ 2.5 ns | the host entry's grant (2.40 ns in step 2) |
| 10 | `Match.scriptStrings`, metered | 1.341 (noise rule 1.27) | ≤ 1.10 | string comparisons charge their length (step 6 amendment 7) |
| 10 | `Limits.scriptWhileLocals`, metered | 1.148 over unmetered (1.13) | ≤ 1.05 | the loop countdown, as in step 2 |
| 10 | `Lambda.scriptCreate`, metered | 2.337 | ≤ 1.30 | VS3's mortal function values, as in step 4 |
| 10 | `List.scriptAddStructs`, `scriptSwapRemove`, `CopyOnWrite.script`, metered | 1.256, 1.306, 1.585 (1.22, 1.27, 1.55) | ≤ 1.20 | likely the size accounting and allocation charges of steps 4 and 7; not investigated |
| 10 | `Limits.scriptClearRefill`, metered | 13.90 over unmetered | ≤ 12 | the capacity policy (AL1) plus the charges of steps 4 and 7 |
| 10 | `Sort.scriptSortBy`, `scriptSortInts`, metered | 160,077 and 80,037 B/op | none | AL1 keeps a shape's sort scratch only up to 4,096 entries; these sort 10,000 |
