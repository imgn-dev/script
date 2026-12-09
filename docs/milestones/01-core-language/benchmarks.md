# Milestone 1 benchmarks

Measured on 2026-12-09 with JMH 1.37 (`script-benchmarks`), one fork, five warm-up and five measured iterations of one
second, with `-prof gc`:

```
./mvnw -pl script-benchmarks -am package exec:exec -DskipTests -Djmh.args="-prof gc"
```

Machine: a Linux container (aarch64, 10 cores) on an Apple silicon Mac. JDK: Temurin 25.0.5.1+2 LTS, default flags.
The figures compare code paths on one machine; they are not absolute targets.

## Script against Java

`SpringBenchmark` simulates a damped spring driven by a sine force over 500 steps, using `math.sin`, `math.sqrt` and
`math.abs`. The Java version is the same code with the same `f32` arithmetic and the same `StrictMath` calls that
`DeterministicMath` makes.

| Benchmark       | Time (µs/op)   | Allocated (B/op) |
|-----------------|----------------|------------------|
| script          | 6.992 ± 0.146  | 16,000           |
| Java            | 9.003 ± 0.600  | 16,000           |

The compiled script is at least as fast as the Java code; the difference between the two is the JIT's, not the
language's (both run the same operations). Both allocate 32 bytes per step: `StrictMath.sin` (fdlibm) allocates a
two-element `double[]` for its argument reduction, which escape analysis does not remove here. M8's allocation budget
must count or avoid it: noted for that milestone.

## Call overhead

`CallOverheadBenchmark` calls `add(a, b) -> a + b`.

| Benchmark                                         | Time (ns/op)  | Allocated |
|---------------------------------------------------|---------------|-----------|
| script function, through `exportedFunction` and a `MethodHandleProxies` proxy | 3.182 ± 0.045 | none |
| Java static method, through the same kind of proxy | 3.216 ± 0.204 | none |
| Java static method, called directly                | 0.628 ± 0.015 | none |

A call from Java into a script costs what a call through any method-handle proxy costs: the adapter that turns a
`StackOverflowError` into the `call depth exceeded` trap adds nothing measurable. The remaining difference with a
direct call is the proxy's, which M3's host API is free to avoid.

## Compiler stack

The deepest accepted programs, and the smallest thread stack each compiles on (design 8.4, plan amendment 29;
`StackDepthProbe` in a child JVM, measured after step 8):

| Program (nesting `n` times)                          | Deepest `n` | Stack needed (KiB) | Rejected at `n + 1` (KiB) |
|------------------------------------------------------|-------------|--------------------|---------------------------|
| constant initialiser of nested additions `(1 + 1)`   | 254         | 323                | 260                       |
| nested conversions `f32(...)`                        | 254         | 315                | 244                       |
| value blocks `{ ... }`                               | 253         | 291                | 276                       |
| constant of nested negations `-`                     | 256         | 276                | 189                       |
| nested interpolations `"${...}"`, statement or `const` | 254       | 276                | 276                       |
| parentheses                                          | 254         | 268                | 260                       |
| `if` values                                          | 126         | 228                | 213                       |

The plan's budget is 384 KiB, and `CompilerStackTest` compiles the deepest program of each kind on a 512 KiB thread.
