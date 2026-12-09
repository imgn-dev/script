# Milestone 3 benchmarks

Measured on 2026-12-09 with JMH 1.37 (`script-benchmarks`), with `-prof gc`, and the settings in the annotations, as
for M2: time per call (`AverageTime`), three forks, each with five warm-up and five measured iterations of one second.
The run takes about three minutes. As in M2, the benchmarks run on the class path of the built jars:

```
./mvnw -B -pl script-benchmarks -am package -DskipTests
java -cp script/target/script-0.1.0-SNAPSHOT.jar:script-benchmarks/target/script-benchmarks-0.1.0-SNAPSHOT.jar:$JMH \
    org.openjdk.jmh.Main JavaCallBenchmark -prof gc
```

where `$JMH` lists the jars of `jmh-core` 1.37, `jopt-simple` 5.0.4, `commons-math3` 3.6.1 and `jspecify` 1.0.1 from
the local repository.

Machine: a Linux container (aarch64, 10 cores, 7.7 GB) on an Apple silicon Mac. JDK: Temurin 25.0.5.1+2 LTS, default
flags (G1). The figures compare code paths on one machine; they are not absolute targets.

## Java calls

`JavaCallBenchmark` runs loops of 1000 steps in which a script calls members of Java classes declared on the engine,
each against the same loop in Java:

- **instance getter and setter**: `cell.set(cell.get() * 31 + i)` on a declared class `Cell` passed in by the host;
- **static method**: `total = Mixer.mix(total, i)`, where `mix` returns `total * 31 + i`;
- **mapped call, normal path**: `if let Ok(next) = Mixer.checkedMix(total, i) { total = next; }`, where `checkedMix`
  computes the same as `mix` and its `MixException` (never thrown here) is mapped to a result; the Java version
  catches the exception with `try`/`catch`.

The number of steps is an instance field that is not `final`: a `final` one initialised with a constant is a constant
variable, which javac folds into the Java loops, while the script receives it as an argument.

| Benchmark                              | Time (ns/op)    | Allocated |
|----------------------------------------|-----------------|-----------|
| script, instance getter and setter     | 945.0 ± 8.4     | none      |
| Java, instance getter and setter       | 936.4 ± 3.4     | none      |
| script, static method                  | 937.9 ± 7.1     | none      |
| Java, static method                    | 938.2 ± 9.6     | none      |
| script, mapped call (normal path)      | 942.9 ± 10.4    | none      |
| Java, `try`/`catch` (normal path)      | 942.7 ± 8.5     | none      |

"None" is the 0.006–0.007 B/op that the GC profiler reports for every benchmark, Java included: JMH's own
bookkeeping spread over the iterations, with no collection during the run.

The script and Java are the same within the error in all three pairs. The widest gap, 8.6 ns per loop of 1000 steps
for the getter and setter (under 1%, the script slower), is inside the two error intervals, which overlap; the run
before `steps` lost its `final`, when javac folded the step count into the Java loops, had that pair 0.7 ns apart and
the static method pair 7.8 ns apart, the Java loop faster. All six are at the time of M2's state and host-function
loops: about 0.94 ns per step, the latency of the dependent multiply-add chain. A declared member is called with the
same instruction Java uses (`invokevirtual`, `invokestatic`), so the JIT inlines it into the script loop as it does
into Java's; for the getter and setter it then keeps the cell's field in a register across the loop, as it does for
the Java version. Calls allocate nothing: no boxing, no argument arrays. The exception handler that every Java call
carries (a trap for unmapped exceptions, the `Err` path for mapped ones) costs nothing on the normal path, as a
`try`/`catch` costs Java nothing until something is thrown. The cost of a thrown mapped exception (creating the
exception and its stack trace, then `ExceptionMapping.matches`) is the host's exception and is not measured.
