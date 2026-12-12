# Milestone 7 benchmarks

Measured on 2026-12-12 with JMH 1.37 (`script-benchmarks`), with `-prof gc`: time per call (`AverageTime`), three
forks, each with five warm-up and five measured iterations of one second, as design 17 asks under M4's noise rule. As
in M2 to M6, the benchmarks run on the class path of the built jars:

```
./mvnw -B -pl script-benchmarks -am package -DskipTests
java -cp script/target/script-0.1.0-SNAPSHOT.jar:script-benchmarks/target/script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main '^be.imgn.script.benchmarks.(Save|Reload)Benchmark\.' \
    -f 3 -wi 5 -i 5 -w 1s -r 1s -prof gc -rf json -rff <file>
java -cp <the same> be.imgn.script.benchmarks.SaveSizes
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1 from
the local repository. `SaveSizes` logs the sizes of the saves, which no JMH score carries. The reruns of the earlier
classes use the same command; `SnippetBenchmark`'s cold benchmarks run with their own annotations, as M2, M5 and M6 ran
them. Every pair with an interval wider than 5% of its score ran again with `-f 5`, and its tables give that run.

To tell what milestone 7 changed in the paths that existed before, the classes that reach them ran on the jars of
`main` too (`df77006`, milestone 6's last commit), extracted with `git archive` into a scratch directory and built with
`-Pfast`, nothing installed, in the same session and alternately with this milestone's jars. `InstallBenchmark`, new,
uses only milestone 6's API, so that it runs on both.

Machine: a Linux container (aarch64, 10 cores, 7.7 GB) on an Apple silicon Mac, the same as for M2 to M6; not a quiet
benchmark machine, and shared at times with another session's builds: the load average (one minute) was read every 15
seconds during each run, and each table gives its range. A JMH run alone keeps it near 1.2. JDK: Temurin 25.0.5.1+2
LTS, default flags (G1). The figures compare code paths on one machine; they are not absolute targets.

**Reading the tables.** Times are per call of the benchmark method; the error is JMH's 99.9% interval. Allocation is
`gc.alloc.rate.norm` per call; "none" means below 0.5 B/op. The **ratio** is the noise rule's: the lower bound of the
script's interval divided by the upper bound of the baseline's, so a threshold is missed only when it is missed with
the intervals taken in the script's favour. A difference of two scores (`restoreState`) takes the sum of their errors
(plan refinement 8).

## Summary

| Benchmark                                | Script                     | Baseline                | Ratio | Threshold                       | Verdict    |
|------------------------------------------|----------------------------|-------------------------|-------|---------------------------------|------------|
| `SaveBenchmark.save` (`-f 5`)            | 415.5 ± 11.5 µs            | 167.0 ± 3.9 µs          | 2.37  | ≤ 2.0 × the Java writer         | **missed** |
| `SaveBenchmark.restoreState` (`-f 5`)    | 1,255.9 ± 155.8 µs         | 122.6 ± 3.5 µs          | 8.73  | ≤ 3.0 × the Java reader         | **missed** |
| `SaveBenchmark.restoreInstall` (`-f 5`)  | 754.4 ± 38.7 µs            |                         |       | reported (75 µs per module)     | —          |
| `bytesPerElement` (`SaveSizes`)          | 34.0002 B                  | 34 B of scalars         | 1.00  | ≤ 1.02                          | met        |
| save allocation                          | 1,705,480 B                | 326,086 B allowed       | 5.23  | ≤ 1.5 × output + 64 B per object | **missed** |
| restore allocation (the state's part)    | 2,228,082 B                | save of 199,172 B       | 11.2  | reported                        | —          |
| `ReloadBenchmark.reload` (`-f 5`)        | 1,858.3 ± 119.8 µs, 3.80 MB |                        |       | reported                        | —          |
| `ReloadBenchmark.endToEnd` (`-f 5`)      | 2,450.6 ± 394.8 µs, 4.18 MB |                        |       | reported                        | —          |
| earlier benchmarks                       | see Reruns and the comparison with `main` |          |       | unchanged within the noise      | **missed**: the cached snippet handle (+13.9%), the host entry (+5.4%), a cold snippet (+14 to +22%) |

One threshold of four is met: the entity list costs exactly its scalars in a save. `save` is 2.37 times the Java
writer after this step's fix (3.66 before), `restoreState` 8.73 times the Java reader, and a save allocates 5.2
times what design 17 allows. A reload of one module in the realistic VM takes 1.86 ms and allocates 3.8 MB, about
a save plus a restore of the state, as design 11.4 expects. Of the paths that existed before, the host entry is
0.19 ns slower and a cached snippet handle 0.65 ns slower, the checks milestone 7 adds for a failed or busy VM;
a cold snippet in a warm VM looked 15 to 24 µs slower in two pairs of runs, not in a third; everything else is
unchanged within the noise. The misses are findings for the implementation review; their causes are under Missed
thresholds and Regressions.

## The realistic state

`RealisticState` (design 17): ten modules of twenty variables each. `world` holds 5,000 entities in a
`List<Entity>`, a struct of ten scalars (three `i32`, five `f32`, two `bool`); `economy` three `Map<string, i32>` of
1,000 entries, with the same keys (`item0` to `item999`); `quests` 200 capturing function values in a
`List<fn(i32) -> i32>` and 100 subscriptions to the event `tick`, whose handlers capture an `i32`, kept in a
`List<Subscription>`; `inventory` 20 Java objects (`Token`) in a `List<Token>`, saved by a codec as an `int`. The rest
are `i32` variables. Three modules import `rules`, which the reload benchmark edits. The modules' initialisers leave
every collection empty and exported functions fill them, so that a VM where the modules are only installed holds the
same modules with an empty state.

`JavaState`, the baseline, holds the same data in plain Java: a list of records, three `LinkedHashMap`s, the function
values as records implementing `IntUnaryOperator` (a lambda cannot be written by hand), the subscriptions' handlers as
records, the tokens and an `int[]` of the other variables. It writes them into a `ByteBuffer` that grows by doubling
(strings as UTF-8, each map key written in full), and reads them back with a check of every count and length against
the bytes left, and of every `boolean`, as the VM's decoder checks its own.

| Save (`SaveSizes`)                              | Bytes   |
|-------------------------------------------------|---------|
| realistic state                                 | 199,172 |
| the same modules with an empty state            | 1,824   |
| the realistic state without the entities        | 29,171  |
| the same data written by hand (`JavaState`)     | 216,758 |

The save holds 407 objects (lists, maps, function values, subscriptions) and 20 Java objects, the counts that begin
its `OBJECTS` and `JAVA` sections. The script's save is smaller than the hand-written bytes because it writes each
distinct string once: the 3,000 keys of the maps are 1,000 strings and 2,000 back-references.

## Save and restore

`SaveBenchmark`. **save**: `vm.save()` of the populated VM, against `JavaState.write()`. **restore**: `SavedVm.parse`
and `vm.restore` of its save, with modules compiled once, into a new VM made before each invocation (not measured);
**restoreInstall**: the same of the save of the same modules with an empty state, which installs the ten modules
without their initialisers; **restoreState** = restore − restoreInstall, the cost of the state (plan refinement 8),
against `JavaState.read`. The first run had `restore`, `javaRead` and the reload benchmarks wider than 5%, the final
run of `save` too: the tables give their `-f 5` runs.

| Benchmark                           | Time (µs/op)         | Allocated (B/op) | Ratio | Threshold                        | Verdict    |
|-------------------------------------|----------------------|------------------|-------|----------------------------------|------------|
| script `save` (`-f 5`)              | 415.5 ± 11.5         | 1,705,480        | 2.37  | ≤ 2.0 × the Java writer          | **missed** |
| Java writer (`-f 5`)                | 167.0 ± 3.9          | 747,761          |       |                                  |            |
| script `restore` (`-f 5`)           | 2,010.3 ± 117.0      | 2,823,506        |       |                                  |            |
| script `restoreInstall` (`-f 5`)    | 754.4 ± 38.7         | 595,424          |       | reported                         | —          |
| script `restoreState`               | 1,255.9 ± 155.8      | 2,228,082        | 8.73  | ≤ 3.0 × the Java reader          | **missed** |
| Java reader (`-f 5`)                | 122.6 ± 3.5          | 559,657          |       |                                  |            |

Load average 1.2 to 2.2 during these runs.

| Measure                                   | Value                                         | Threshold                                   | Verdict    |
|-------------------------------------------|-----------------------------------------------|---------------------------------------------|------------|
| `bytesPerElement` (`SaveSizes`)           | 34.0002 B per entity, 34 B of scalars: 1.0000 | ≤ 1.02 × the scalars' bytes                 | met        |
| save allocation                           | 1,705,480 B                                   | ≤ 1.5 × 199,172 + 64 × 427 = 326,086 B      | **missed** (5.2×) |
| restore allocation, the state's part      | 2,228,082 B, 11.2 × the save's 199,172 B      | reported against the state's size           | —          |

The entity list costs exactly its scalars: 170,001 bytes for 5,000 entities of 34 bytes, the one byte more being the
length's varint. **Throughput.** `save` writes 479 MB/s (199,172 bytes in 415.5 µs), 1.03 million objects and Java
objects per second, with 5,000 entities and 3,000 map entries; the Java writer 1,298 MB/s. `restore` reads 99 MB/s
whole (212,000 objects per second), and its state part 159 MB/s (340,000 objects per second); the Java reader 1,768
MB/s. **Size per object.** Beside the entities, 34 bytes each, the 406 other objects and the 20 Java objects take
27,347 bytes: the maps' 3,000 entries (1,000 strings of 5 to 7 bytes, 2,000 back-references and 3,000 `i32`s) are most
of it. **Fixed cost.** `restoreInstall` installs ten modules in 754 µs, 75 µs per module, its 1,824-byte save parsed
and matched included; its allocation includes the new VM of the setup, as `restore`'s does, which the difference
cancels. `InstallBenchmark` installs the same ten modules, running their initialisers, in 921 µs (Reruns).

### Fixed during this step

A JFR profile of `save` (one fork, 462 samples) put 24% of its time in hashing: for each function value, the writer
looked its function's index up by its description, a list of records whose hash walks the function's identity, its
type and its captures, and did so from four places (the walk, the object, the captures and the encoding); 11% more in
growing and copying byte arrays (the file copied every section into a buffer grown by doubling, and copied itself once
more to compute the checksum). `SaveSchema` now caches each slot's function index and each type object's index by
identity, and `SaveWriter` encodes the sections first and copies them once into a file of their total size, the
checksum read from the buffer itself. The bytes are unchanged (`GoldenSaveTest`, `SaveDeterminismTest`):

| `save` (3 forks)                      | Time (µs/op)    | Allocated (B/op) | Java writer (µs/op) | Ratio |
|---------------------------------------|-----------------|------------------|---------------------|-------|
| before                                | 660.7 ± 38.8    | 2,403,717        | 166.9 ± 3.2         | 3.66  |
| function index cached, sections copied once | 440.3 ± 17.8 | 1,724,704       | 165.1 ± 2.5         | 2.52  |
| type index cached too                 | 420.0 ± 16.9    | 1,703,035        | 178.9 ± 9.1         | 2.15  |

Load average 1.0 to 1.7 during these runs. The last row's Java writer is its noisiest run; the final run above, `-f 5`,
gives 2.37.

### Missed thresholds

**`save`** (2.37 against ≤ 2.0) and **its allocation** (1,705,480 B against 326,086 B). After the fix, the profile
(710 samples) spreads the time over the design's two passes, each walking every value: the walk that collects and
numbers the objects (`ObjectGraph`, `ReferenceCollector`, 25%) and the encoding (`ValueEncoder`, `SequenceWalker`,
72%, the objects section alone 62%), whose column walks go through `ScalarSource` per scalar where the Java writer
reads record fields. The allocation is mostly the sections' buffers, which grow by doubling from 256 bytes (the
objects section reaches 262,144 bytes after ten copies), the final array, the strings' table (a `HashMap` entry
and a boxed index per distinct string: 1,000 here), the per-object walk state (`CaptureScalars`, `SequenceWalker`
frames and deques, `LeafPath`s) and the identity maps of the walk. A walk without per-object allocation, and a
buffer sized from the first pass, are design work, left to the review.

**`restoreState`** (8.73 against ≤ 3.0). A JFR profile of `restore` (354 samples) shows the save decoded three
times, as design 6.3 and plan refinement 4 lay it out: `SavedVm.parse` checks the whole file (20% of `restore`), then
`restore`'s matcher decodes it once to a skeleton of the schema, modules and roots (23%) and once more to build the
state against the current code (55%), through `SequenceReader`, the conversion plans' `ScalarTarget`s and the building
sink; the maps' keys are hashed twice, by `parse`'s duplicate check and by the build (`MapStorage.indexLoadedKey`,
`SavedKeys`). The Java reader reads once, into records. Its allocation, 11.2 times the save, is the skeleton, the
detached state, the storages built and the keys' columns. Decoding once for both checks and build, or building from
`parse`'s result, changes design 6.3; left to the review.

## Reload

`ReloadBenchmark`. Each invocation gets a new VM into which the realistic save is restored before it (not measured).
**reload**: `vm.installReload` of the edited `rules`, whose two functions' bodies changed, compiled before;
**reloadEmpty**: the same in a VM of the same modules with an empty state; **endToEnd**: `vm.reload` of its source,
compiling it; **setupOnly**: the setup alone, whose allocation, subtracted, leaves theirs. Reported, without a
threshold: the numbers a code-only reload (M9) is judged against (R2-m10).

| Benchmark (`-f 5`)    | Time (µs/op)       | Allocated (B/op), setup subtracted |
|-----------------------|--------------------|------------------------------------|
| `reload`              | 1,858.3 ± 119.8    | 3,803,335                          |
| `reloadEmpty`         | 370.2 ± 29.3       | about 614,700                      |
| `endToEnd`            | 2,450.6 ± 394.8    | 4,177,758                          |
| `setupOnly`           | 1.0 ± 0.8          | 2,221,865 (the setup's)            |

Load average 1.2 to 2.2. `endToEnd` stays 16% wide with five forks: its compilation varies. `reloadEmpty`'s setup
restores the empty save, whose cost `restoreInstall` measures (595,424 B, the new VM included), hence "about". A reload
of one module in a VM of realistic size takes 1.86 ms, of which 0.37 ms do not depend on the state: the rest, about
1.49 ms, is the round trip of design 11.4, a save (415 µs) and a restore of the state (1,256 µs) without `parse`'s
separate check: the reload decodes its round trip twice, where a restore decodes three times. Compiling the edited
module adds about 0.6 ms.

## Paths that existed before, against `main`

The classes whose paths milestone 7 touches ran on `main`'s jars (exported with `git archive`, `InstallBenchmark`
and the realistic state copied in, built with `-Pfast`) and on this milestone's, one after the other in the same
session, three forks: `main` at load average 0.4 to 1.5, milestone 7 at 1.0 to 1.6. The pairs that differed ran again
with `-f 5`, milestone 7 first (load 1.1 to 1.3 for both). The cold snippets ran with their own annotations (single
shots), twice each. Milestone 7 adds to the host entry the check of plan refinement 7 (`HostEntryState.enter`
refuses a VM whose restore failed, or that a save, a restore or a reload is using) and the same check to
`VmRandom`, `Vm.random()` and the other handles (R2-m1); each installation keeps a state schema; the generated code of
these paths is unchanged.

| Benchmark                                        | `main`                   | Milestone 7              | Change         | Allocation, `main`; M7 |
|--------------------------------------------------|--------------------------|--------------------------|----------------|------------------------|
| call: script through `vm.function` (`-f 5`)      | 3.560 ± 0.037 ns         | 3.753 ± 0.081 ns         | **+5.4%**      | none                   |
| call: script through `vm.function` (three forks) | 3.731 ± 0.233 ns         | 3.856 ± 0.112 ns         | +3.4%          | none                   |
| call: Java method through a proxy                | 3.151 ± 0.049 ns         | 3.282 ± 0.132 ns         | +4.2%, within the noise | none          |
| `FunctionValueBenchmark` megamorphic             | 54,380.3 ± 766.5 ns      | 53,886.7 ± 474.3 ns      | −0.9%          | none                   |
| `FunctionValueBenchmark` monomorphic             | 39,024.7 ± 592.0 ns      | 39,121.9 ± 1,102.2 ns    | +0.2%          | none                   |
| event `dispatch`                                 | 48.810 ± 0.712 ns        | 47.164 ± 1.061 ns        | −3.4%          | none                   |
| event `dispatchMortal`                           | 53.248 ± 0.671 ns        | 53.134 ± 0.986 ns        | −0.2%          | none                   |
| lambda `create`                                  | 12.815 ± 0.765 ns        | 13.079 ± 0.547 ns        | +2.1%, within the noise | 72 B; 72 B    |
| lambda `scoped`                                  | 5,608.9 ± 81.0 ns        | 5,695.9 ± 188.9 ns       | +1.6%, within the noise | none          |
| `crossModuleCall`                                | 3,350.1 ± 47.0 ns        | 3,316.8 ± 22.4 ns        | −1.0%          | none                   |
| `localCall`                                      | 3,422.5 ± 93.6 ns        | 3,331.2 ± 47.7 ns        | −2.7%          | none                   |
| snippet: cached handle (`-f 5`)                  | 4.649 ± 0.074 ns         | 5.297 ± 0.017 ns         | **+13.9%**     | none                   |
| snippet: cached handle (three forks)             | 4.615 ± 0.083 ns         | 5.375 ± 0.106 ns         | +16.5%         | none                   |
| snippet: `vm.evaluate` of a cached text (`-f 5`) | 29.343 ± 1.166 ns        | 30.496 ± 0.879 ns        | +3.9%, within the noise | 24 B; 24 B    |
| snippet: the condition in Java (`-f 5`)          | 3.044 ± 0.017 ns         | 3.030 ± 0.034 ns         | −0.5%          | none                   |
| `InstallBenchmark.install`                       | 921.5 ± 71.4 µs          | 920.8 ± 60.5 µs          | −0.1%          | 194,609 B; 196,579 B   |
| snippet: cold, warm VM (first pair)              | 106.6 ± 8.7 µs           | 121.3 ± 10.4 µs          | **+13.8%**     | about 73,500 B on both |
| snippet: cold, warm VM (second pair)             | 107.6 ± 9.1 µs           | 131.6 ± 11.6 µs          | **+22.3%**     | about 73,500 B on both |
| snippet: cold, fresh JVM                         | 1,076.7 ± 129.6 µs       | 1,016.3 ± 109.5 µs       | within the noise | 74.6 MB; 76.7 MB     |

### Regressions

- **Cached snippet handle, +0.65 ns.** Its call is a host entry, and the condition's host function `dice.roll` draws
  from `VmRandom.rangeI32`; milestone 7 checks the VM's state in both. Both runs agree, `javaCondition` beside it does
  not move, and `-XX:+PrintInlining` shows the same inlining on both jars (`HostEntryState.enter`, `requireUsable` and
  `VmRandom.rangeI32` inlined into the compiled entry): the cost is the checks themselves, two more fields read and
  tested on the entry and two on the draw. Both are design rules (10.3, R2-m1), so no cheap fix belongs in this
  step; folding the flags into one field, read once per entry, is a remedy for the review.
- **Host entry, +0.19 ns.** The five-fork pair says +5.4%, but `main`'s own three-fork run measured 3.731 ± 0.233 ns,
  which holds milestone 7's figure: a regression at the edge of the noise, with the same cause as above.
- **Cold snippet in a warm VM, +15 to 24 µs.** Both pairs put milestone 7 above `main` beyond the intervals, the first
  at a higher load (1.9 to 2.6 against 1.1 to 1.9), the second at a lower one. A third pair, one fork each under JFR,
  measured 119.0 ± 13.0 µs on `main` against 122.1 ± 15.1 µs, and its 37 and 31 samples showed the same methods on
  both. On a snippet's compile path milestone 7 changes only `Compiler`, which passes no state schema for a snippet.
  Not attributed; recorded for the review.

Calls through function slots, events, lambdas, cross-module calls and installation cost what they cost on `main`; the
state schema an installation keeps adds 1,970 bytes (1%) and no measurable time.

## Reruns

The classes milestone 6 measured or reran, on this milestone's jars, against the figures milestone 6 recorded (its
`benchmarks.md`); the pairs wider than 5% ran again with `-f 5`, and the table gives that run. Load average 1.1
to 1.8 (three forks), 1.1 to 1.6 (five forks). Thresholds and verdicts are those of their milestones. The figures
of `FunctionValueBenchmark`, `EventBenchmark`, `ModuleBenchmark`, `LambdaBenchmark`, `CallOverheadBenchmark` and
`SnippetBenchmark` are in the comparison with `main` above.

| Benchmark                              | M7 script (ns/op)      | M7 Java (ns/op)        | M7 ratio | M6 script (ns/op)   | M6 ratio | Threshold |
|----------------------------------------|------------------------|------------------------|----------|---------------------|----------|-----------|
| `removeWhere`, inlined (`-f 5`)        | 64,558.8 ± 622.0       | 18,626.3 ± 358.6       | 3.37     | 64,059.4 ± 484.1    | 3.41     | ≤ 1.25    |
| `sortBy` (`-f 5`)                      | 1,816,845.8 ± 24,425.9 | 2,770,144.1 ± 114,113.6 | 0.62    | 1,810,467.4 ± 11,740.1 | 0.64  | ≤ 1.50    |
| `sortInts`                             | 664,180.0 ± 12,859.4   | 333,324.9 ± 5,163.3    | 1.92     | 657,768.9 ± 4,537.8 | 1.94     | ≤ 1.10    |
| Java callback (per 1,000 calls)        | 5,870.3 ± 104.0        | 312.9 ± 4.7            | —        | 5,758.5 ± 97.1      | —        | reported  |
| bridge: `vec3` through `f$host` (`-f 5`) | 6.416 ± 0.248        | 2.408 ± 0.225          | —        | 5.947 ± 0.121       | —        | reported  |
| bridge: three `f32`, one `f32` (`-f 5`) | 4.051 ± 0.031         |                        | —        | 3.965 ± 0.074       | —        | reported  |
| update                                 | 3,418.6 ± 42.9         | 3,452.3 ± 68.9         | 0.96     | 3,688.3 ± 359.8     | 0.94     | ≤ 1.10    |
| hostUpdate                             | 3,482.9 ± 145.2        | 3,430.2 ± 148.0        | 0.93     | 3,471.3 ± 71.4      | 1.00     | ≤ 1.10    |
| sum                                    | 9,320.1 ± 115.7        | 9,251.4 ± 31.5         | 0.99     | 9,297.0 ± 90.3      | 0.97     | ≤ 1.10    |
| scale                                  | 538.8 ± 4.1            | 517.1 ± 3.9            | 1.03     | 526.7 ± 5.6         | 0.99     | ≤ 1.10    |
| nbody (ms/op)                          | 3.494 ± 0.069          | 3.473 ± 0.053          | 0.97     | 3.457 ± 0.048       | 0.97     | ≤ 1.25    |
| indexed                                | 533.0 ± 10.5           | 517.3 ± 3.5            | 1.00     | 524.2 ± 12.9        | 0.97     | ≤ 1.50    |
| smallLoops (`-f 5`)                    | 7,253.6 ± 130.5        | 3,208.0 ± 71.4         | 2.17     | 7,077.8 ± 97.8      | 1.92     | ≤ 1.50    |
| addStructs (`-f 5`)                    | 46,247.8 ± 1,668.3     | 30,126.8 ± 556.3       | 1.45     | 44,729.7 ± 682.8    | 1.38     | ≤ 1.25    |
| swapRemove                             | 43,346.6 ± 802.7       | 22,332.8 ± 731.1       | 1.84     | 42,452.0 ± 307.7    | 1.78     | ≤ 1.25    |
| lookupInt (`-f 5`)                     | 1,439.7 ± 15.3         | 3,368.8 ± 971.9        | 0.33     | 1,421.8 ± 25.1      | 0.48     | ≤ 1.25    |
| lookupString                           | 9,589.8 ± 127.3        | 8,419.3 ± 358.4        | 1.08     | 9,544.1 ± 100.8     | 1.07     | ≤ 1.25    |
| lookupStruct (`-f 5`)                  | 3,135.7 ± 60.9         | 2,957.0 ± 450.4        | 0.90     | 3,060.1 ± 36.2      | 0.84     | ≤ 1.25    |
| insert (`-f 5`)                        | 8,043.7 ± 255.8        | 14,638.9 ± 463.0       | 0.52     | 7,840.0 ± 171.6     | 0.50     | ≤ 1.25    |
| `CopyOnWriteBenchmark` (`-f 5`)        | 15.482 ± 2.972         | 8.276 ± 0.256          | 1.47     | 17.485 ± 0.261      | 2.11     | ≤ 1.25    |

Allocations are milestone 6's: none, but the bridges' 24 B, `addStructs` 395,480 B (393,776 B for the Java columns),
`insert` 44,792 B, `sortBy`'s and `sortInts`' JMH bookkeeping (12.7 and 4.6 B/op). Milestone 7 changes none of these
paths but the host entry (the bridge and the Java callback are host entries): the script figures are within 1 to 3%
of milestone 6's, as the same session's `main` was for the classes run on both; the thresholds met and missed are the
same. `CopyOnWriteBenchmark`'s interval stays 19% wide with five forks (three gave 18.5 ± 4.0 ns). The
`vec3` bridge is 0.47 ns (7.9%) slower than milestone 6's record and the three-`f32` bridge 0.09 ns (2.2%), both host
entries; `smallLoops` and `addStructs` are 2.5% and 3.4% slower with five forks (0.4% and 1.1% with three), and their
ratios moved mostly with the Java side. Of these, only the bridges cross a path milestone 7 changed.

## Full build

`./mvnw -B clean verify`: 92.0 s wall clock (the `script` module 78 s, its 8,378 tests and the suite's 1,831 files
included; the examples' 17 tests 6 s), load average 1.56 when it started, rising to 5.3 under the build's own
parallel tests, nothing else running. Ceiling 100 s (milestone 7 design 17; about 80 s before milestone 7): **met**.
An earlier run on the same tree, started at load 0.91, built the `script` module in 81 s before a Checkstyle error in
the benchmarks stopped it.

## Misses

1. `SaveBenchmark.save`: 2.37 × the Java writer against ≤ 2.0 (3.66 before this step's fix).
2. Save allocation: 1,705,480 B against ≤ 326,086 B.
3. `SaveBenchmark.restoreState`: 8.73 × the Java reader against ≤ 3.0.
4. Earlier paths "unchanged within the noise": the cached snippet handle (+13.9%, `main` against milestone 7), the
   host entry (+5.4%, at the edge of the noise) and the cold snippet in a warm VM (+14% and +22% in two pairs, 3% in a
   third).

The thresholds that milestone 6 and earlier missed (`removeWhere`, `sortInts`, `smallLoops`, `addStructs`,
`swapRemove`, `CopyOnWriteBenchmark`) are still missed, by the same margins within the noise.
