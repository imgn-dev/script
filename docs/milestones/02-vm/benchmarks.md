# Milestone 2 benchmarks

Measured on 2026-12-09 with JMH 1.37 (`script-benchmarks`), with `-prof gc`, and the settings in the annotations:

- time per call (`AverageTime`): three forks, each with five warm-up and five measured iterations of one second
  (`SpringBenchmark` and `CallOverheadBenchmark` move from M1's one fork to three);
- `SnippetBenchmark.coldInWarmVm` (`SingleShotTime`): three forks, each with 15,000 warm-up and 10,000 measured single
  calls;
- `SnippetBenchmark.coldInFreshJvm` (`SingleShotTime`): thirty forks, each with one measured call and no warm-up.

The whole run takes about ten minutes. M1's `exec:exec` command fails in this reactor (the exec plugin runs on the
parent POM first, which has no executable), so the benchmarks run on the class path of the built jars:

```
./mvnw -B -pl script-benchmarks -am package -DskipTests
java -cp script/target/script-0.1.0-SNAPSHOT.jar:script-benchmarks/target/script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main -prof gc
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1 from
the local repository.

Machine: a Linux container (aarch64, 10 cores, 7.7 GB) on an Apple silicon Mac. JDK: Temurin 25.0.5.1+2 LTS, default
flags (G1). The figures compare code paths on one machine; they are not absolute targets.

## Snippets

`SnippetBenchmark` evaluates a dialogue condition, `dice.roll(20) + character.current.MOD >= 12`, against a VM where
`character.current.MOD` is a read-only global and `dice.roll` a host function (an `IntUnaryOperator`) drawing from the
VM's generator. The Java version calls the same `IntUnaryOperator` and reads an `int` field.

| Benchmark                                                         | Time                | Allocated (B/op) |
|-------------------------------------------------------------------|---------------------|------------------|
| cold, warmed-up VM: a new text per call, `vm.snippet` + one call  | 94.4 ± 7.3 µs       | 57,990           |
| cold, fresh JVM: the first snippet after the first VM is created  | 986 ± 101 µs        | not measurable   |
| cached handle (`BooleanSupplier`)                                 | 3.766 ± 0.018 ns    | none             |
| the condition in Java                                             | 3.047 ± 0.018 ns    | none             |
| `vm.evaluate` of a cached text                                    | 23.1 ± 0.2 ns       | none             |

Distribution of the single shots (µs):

| Benchmark       | min  | p50  | p90   | p99   | p99.9 | max    |
|-----------------|------|------|-------|-------|-------|--------|
| cold, warm VM   | 43.7 | 80.8 | 105.9 | 210.4 | 3,810 | 29,983 |
| cold, fresh JVM | 785  | 969  | 1,226 | 1,435 | —     | 1,435  |

**Cold snippets.** Compiling, defining and running a new condition costs about 80 µs (median) once the JIT has
compiled the compiler, and about 1 ms for the first one in a fresh JVM. The fresh-JVM figure starts after the first VM
exists, so the runtime's warm-up (which compiles its own modules and snippets in the interpreter) is not counted; the
JIT has compiled almost none of the compiler by then. Between the two, the JIT takes a long time to settle: in the warm
VM's warm-up phase, the mean was about 360 µs over the first thousand snippets, 185 µs over the second, 140 µs over the
fifth, and it reaches 80–90 µs only after about ten thousand, hence the long warm-up. Both caches are full after the
first 1,024 texts (the default capacity), so every measured call also evicts the oldest snippet; the tail beyond p99 is
garbage collection (64 collections, 351 ms in total over the 30,000 measured calls), which includes unloading the
evicted snippets' classes.

Allocation: about 52 KB per cold snippet in a warm VM (the 57,990 B/op include about 6,550 B/op that JMH itself
allocates per single-shot iteration, measured on a trivial benchmark in the same mode). For the fresh JVM, the GC
profiler reports 15.5 MB for the one call, but a trivial benchmark measured the same way reports 15.6 MB: JMH's first
iteration dominates, and the snippet's own allocation cannot be read from it.

For M9's decision (brief, "measure the cost of a cold snippet"): a dialogue screen with ten new conditions costs about
1 ms of compilation in a warmed-up game, and a few milliseconds early in a session, before the JIT has compiled the
compiler (the very first snippet costs about 1 ms, the first thousand about 360 µs each). A host can move that off the
game loop with `Engine.compileSnippet` on another thread. Whether that is "too slow for realistic dialogue and quest
use" is M9's call; these are its numbers.

**Cached handles** cost about 0.7 ns more than the Java code, the cost of entering through the handle's proxy: the
host function and the global's cell are inlined, and the redefinition switch point costs nothing.

**`vm.evaluate` of a cached text** is a cache lookup plus one interface call: 23.1 ± 0.2 ns, with no allocation (a
rerun after the fix below, with the same settings, which measured the cached handle at 3.781 ± 0.037 ns). The
difference with a handle, not profiled further, is the lookup (a map access on the text and expected type, then the
check of the snippet's definitions by identity) and the boxed result; a `bool` result boxes to a shared `Boolean`, so
nothing is allocated. Before the fix, each call wrapped the installed method for the host entry, adapted it to a boxed
result and created a new `MethodHandleProxies` proxy: 879 ± 43 ns and 1,259 B per call. The installed snippet now
builds that entry at its first evaluation and keeps it (plan amendment 40). `vm.call` still builds an adapter and a
proxy per call the same way, since its arguments are bound per call (plan amendment 35); it is not benchmarked.

## State access

`StateAccessBenchmark` runs a loop of 1000 steps that reads and writes one `i32` per step,
`counter = counter * 31 + i`, kept in a module variable, a global variable (defined by the host) or a local of a script
function, against the same loop in Java on a field and on a local.

| Benchmark                | Time (ns/op)    | Allocated |
|--------------------------|-----------------|-----------|
| script, module variable  | 939.7 ± 9.7     | none      |
| script, global variable  | 941.9 ± 8.5     | none      |
| script, local            | 936.1 ± 6.3     | none      |
| Java, field              | 934.5 ± 8.1     | none      |
| Java, local              | 933.2 ± 4.7     | none      |

All five are the same within the error: about 0.93 ns per step, which is the latency of the dependent multiply-add
chain alone (consistent with one fused multiply-add of about three cycles per step). A load and a store of the variable
at each step would put a store-to-load forwarding on that chain and show up here, so the JIT keeps a module or global
variable in a register across the loop, as it does for the Java field: the cell indirection (a linkage constant, then
the cell's field) leaves nothing in a hot loop. What this does not measure is an access the JIT cannot hoist, such as a
read between calls it cannot see through; that costs the loads of the cell, and a later benchmark can isolate it.

## Host functions

`HostFunctionBenchmark` runs a loop of 1000 steps calling a host function `mix(total, i) = total * 31 + i`, a static
Java method, at each step: defined on the VM with a method handle (a `MutableCallSite`) and with a lambda
(`IntBinaryOperator`), and defined on the engine with a method handle (a `ConstantCallSite`), against Java calling the
same static method.

| Benchmark                          | Time (ns/op)    | Allocated |
|------------------------------------|-----------------|-----------|
| script, VM function, method handle | 934.7 ± 5.3     | none      |
| script, VM function, lambda        | 934.9 ± 4.2     | none      |
| script, engine function            | 933.7 ± 3.0     | none      |
| Java                               | 936.9 ± 8.7     | none      |

The same chain-bound time as the state loops: every form of host function is inlined into the script loop, so a small
host function costs a script what it costs Java. The VM's mutable call site and the lambda's bound interface add
nothing in steady state; a redefinition (which retargets the call site and deoptimises its callers) is not measured.

## Call overhead

`CallOverheadBenchmark` calls `add(a, b) -> a + b`, now through the public `vm.function`.

| Benchmark                                                  | Time (ns/op)   | M1 (ns/op)    | Allocated |
|------------------------------------------------------------|----------------|---------------|-----------|
| script function, through `vm.function`                     | 3.142 ± 0.015  | 3.182 ± 0.045 | none      |
| Java static method, through the same kind of proxy         | 3.143 ± 0.025  | 3.216 ± 0.204 | none      |
| Java static method, called directly                        | 0.557 ± 0.036  | 0.628 ± 0.015 | none      |

Unchanged from M1: the public entry point costs what M1's internal one did, which is the cost of any method-handle
proxy.

## Script against Java

`SpringBenchmark` is M1's (a damped spring over 500 steps).

| Benchmark | Time (µs/op)   | M1 (µs/op)    | Allocated (B/op) |
|-----------|----------------|---------------|------------------|
| script    | 7.626 ± 0.787  | 6.992 ± 0.146 | 16,000           |
| Java      | 8.894 ± 0.141  | 9.003 ± 0.600 | 16,000           |

The function uses no feature added in M2. The script's wider error is fork to fork: its three forks averaged 6.98,
7.31 and 8.49 µs, each steady within itself, so the JIT compiled the same code differently from one JVM to the next.
M1's single fork measured the first of those. This is why the benchmarks now use three forks.
