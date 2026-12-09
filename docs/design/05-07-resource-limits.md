### 5.7 Resource limits *(M8)*

Counters live in the VM's runtime services object (a constant in generated code). The execution budget is decremented at
function entry and at loop back-edges and trapped at zero; call depth is incremented at entry and decremented at exit,
with a default limit low enough (decided and measured in M8, in the order of a few hundred frames) to stay well inside a
default thread stack, and `StackOverflowError` mapped to the same trap as a fallback (5.6). Allocation is charged at the
runtime library's allocation points, which are the **only** places script code creates strings or collection storage:
`Strings` (concatenation, interpolation, `substring`, `trim`) and `TextForms` (the text forms of numbers and `bool`
that `print`, `string(...)` and interpolation use). String concatenation and interpolation go through these helpers
(`Strings.concat`, `Strings.interpolate`), which check the result length against the cap before allocating, never
through `String.concat` or `StringConcatFactory` emitted directly. The math library is not allocation-free:
`StrictMath.sin`, behind `math.sin`, allocates 32 bytes per call for its argument reduction (measured by M1's
benchmarks), so M8 must count or avoid such allocations in `DeterministicMath`. The VM-size cap applies to the size
of the state the VM holds, not to what was ever allocated: each
cell and each collection's storage keeps the accounted size of its current content, and a write that replaces a value
subtracts the old size and adds the new one, so the VM's total follows its live state. Shared copy-on-write storage is
counted once per holder, so the total may overestimate, never underestimate, the size of a save. An engine setting
decides whether the instrumentation is compiled in at all; values are set per VM and per call. M8 measures the cost with
the benchmark.
