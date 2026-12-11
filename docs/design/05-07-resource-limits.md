### 5.7 Resource limits *(M8)*

Counters live in the VM's runtime services object (a constant in generated code). The execution budget is decremented at
function entry and at loop back-edges and trapped at zero; call depth is incremented at entry and decremented at exit,
with a default limit low enough (decided and measured in M8, in the order of a few hundred frames) to stay well inside a
default thread stack, and `StackOverflowError` mapped to the same trap as a fallback (5.6). Allocation is charged at the
runtime library's allocation points, which are the **only** places script code creates strings or collection storage:
`Strings` (concatenation, interpolation, `substring`, `trim`), `TextForms` (the text forms of numbers, `bool` and
collections that `print`, `string(...)` and interpolation use), and, since M5, the storage classes: literals and
`filled`, growth, detaches and retains of pinned storages, map index growth and compaction, and the pin stack's arrays
(4.3). Collection text forms allocate in their generated helper only the `String[]` of their elements' texts. String
concatenation and interpolation go through these helpers (`Strings.concat`, `Strings.interpolate`), which check the
result length against the cap before allocating, never through `String.concat` or `StringConcatFactory` emitted
directly. The math library is not allocation-free: `StrictMath.sin`, behind `math.sin`, allocates 32 bytes per call for
its argument reduction (measured by M1's benchmarks), so M8 must count or avoid such allocations in `DeterministicMath`.
The VM-size cap applies to the size of the state the VM holds, not to what was ever allocated: each cell and each
collection's storage keeps the accounted size of its current content, and a write that replaces a value subtracts the
old size and adds the new one, so the VM's total follows its live state. Each storage reachable from the VM's roots is
counted once, never per holder, and counts are exact and a function of the VM's state (4.3), so a loaded VM is charged
as an uninterrupted one. An engine setting decides whether the instrumentation is compiled in at all; values are set per
VM and per call. M8 measures the cost with the benchmark.

*(M5)* Collections bring three more limits for M8. A configurable cap on any one collection's length, raised as
`collection too large`, which M5 raises only for the maximum length of a JVM array and for maps above 2^29 entries
(4.2); before M8, a collection so large that its allocation fails (`List.filled(2_000_000_000, s)` on a small heap)
reaches the host as a raw `OutOfMemoryError`, with storages consistent and the counts marked dirty (5.6). Loops: a
collection loop is bounded by its length, so it charges its iteration count to the execution budget in one step at its
entry, and a call-free body keeps no back-edge check, so the loop shape of 3.5 survives; the probe and element loops of
the generated helpers charge likewise. Call depth: the helpers of equality and text forms recurse as deep as the data
(3.5), so M8's counted depth counts each helper entry as a function entry, and deep data then traps at the same depth
on every machine, well before the stack ends, so the cleanup handlers always run and counts stay exact.
