### 5.14 Determinism

- `f32` arithmetic is Java `float` arithmetic, which is strict IEEE 754 since Java 17.
- Math functions use `StrictMath` (fdlibm), computed in `double` and rounded to `float`; their precision is pinned by
  a test against a high-precision `BigDecimal` reference and by a golden table of exact result bits.
- *(M4)* The operations of the built-in vectors and `quat` ([language 14.4](../language/14-standard-library.md))
  are defined as sequences of `f32` operations, each with one rounding, sums associated to the left, and calls of the
  deterministic math (`sqrt`, `sin`, `cos`, `acos`). The lowering writes each definition literally as scalar `f32`
  operations in that order (`VectorFormulas`, `SlerpLowering`), and `VectorMath`'s `normalized` methods do the same
  in Java. The JVM never contracts a multiply and an add into a fused one, so the results have the same bits on every
  JVM. `VectorMathTest` pins them against bits computed outside the project from the definitions, on inputs chosen so
  that another association of a sum, or a fused multiply-add, gives other bits. Text forms of vectors join the `f32`
  forms of their components (`vec3(1.0, 2.0, 3.0)`).
- `i32` and `i64` arithmetic, conversions and `math` functions are integer operations on Java `int` and `long`, which
  the JVM specifies exactly; whether one traps is decided from the exact result (`Math.addExact`, `subtractExact`,
  `multiplyExact` and `negateExact` for `i32`, `Math.multiplyHigh` for an `i64` `*`, the full 128-bit product of
  `Math.unsignedMultiplyHigh` for `mulDiv`, `mulDivRound` and `mulDivCeil`), which the Java specification defines
  whatever instructions the JIT chooses, so the decision is the same on every JVM. The wrapping forms of `math` are the
  JVM's own instructions, two's complement by specification. The runtime's own wrapping (hash codes, the random
  generator, the compiler's loop counters, the order of map iteration and what a save holds) is Java's plain `int` and
  `long` arithmetic, so it gives the same bits everywhere and never traps. `i64(x)` of an `f32` compares with `2^63` as
  an exact `f32` before converting, and `f32(x)` of an `i64` is Java's `(float)`, round half to even. The compiler
  folds constants with the same predicates (an `i32` result computed in `long` and checked against the range of
  `i32`), so a folded result, or E0297, is the run time's.
- *(M4)* `i32.parse`, `f32.parse` and `i64.parse` accept an ASCII grammar checked by the runtime library (`Numbers`);
  `f32.parse` then uses `Float.parseFloat`, which is correctly rounded, so a text gives the same `f32` everywhere. A
  `match` on `string` literals switches on `String.hashCode`, which is specified.
- Text forms use `Integer.toString`, `Long.toString` and `Float.toString`, all specified exactly.
- String operations work on UTF-16 code units only (ordering is `String.compareTo`). There is no case mapping: the
  JDK's case mappings follow the Unicode version of the running Java release, which changes between releases
  ([language 6.5](../language/06-expressions.md)).
- NaN bits are never observable: comparisons treat every NaN alike, the text form is `NaN`, and no operation converts
  a float to its bits. Different arithmetic paths may produce NaNs with different bits on different JVMs, so the save
  format writes every NaN in one canonical form, `0x7FC00000`, and saves are byte-identical across machines
  (5.13.3), *(after M10)* saves of chosen modules included: the modules saved keep their positions' order whatever order
  the host names them in (5.13.2, SM5).
- No hash-ordered iteration is visible to scripts: maps iterate in insertion order; string hashing uses the specified
  `String.hashCode`. *(M5)* A map key's hash (4.2) is computed from specified functions only and decides where a lookup
  looks, never what it finds or the order of anything; keys chosen to collide cost time, never a different result, and
  M8's budgets charge the probe loops. Which changes of a collection copy its storage depends only on the VM's state,
  since reference counts are exact (4.3), so two VMs in the same state make the same copies. *(M6)* Sorts use the
  runtime's own stable merge sort (`KeySort`), never the JDK's `Arrays.sort`, with `f32` in `Float.compare`'s order, so
  the result is the same on every JDK; event handlers run in installation and subscription order, and `compileAll`
  orders a batch by its imports, then by the order of its list.
- The VM's random generator (M2) is a small, specified algorithm implemented in the runtime library
  (`DeterministicRandom`), whose state is part of the saved VM (*(M7)* the `GENERATOR` section, 5.13.3).
  `java.util.Random` and the `java.util.random` algorithms are not used: their bounded methods are not specified to stay
  the same across releases, and their state cannot be read or restored. The generator is **PCG32** (PCG-XSH-RR with a
  64-bit state):
  - state: a 64-bit integer; increment `INC = 1442695040888963407` (PCG's default stream);
  - **next**: `old = state; state = old * 6364136223846793005 + INC` (mod 2⁶⁴); the output is
    `rotateRight((int) (((old >>> 18) ^ old) >>> 27), (int) (old >>> 59))`;
  - **seed(s)**: `state = 0; next(); state += s; next();` (the reference `pcg32_srandom_r` on `INC`'s stream); a new
    VM is seeded with `0`;
  - **bounded(b)** for an unsigned bound `b` in `1..2³²−1` (Lemire's method): `m = unsigned(next()) * b` (64-bit); if
    `low32(m) < b`, let `t = (2³² − b) mod b` and, while `low32(m) < t`, draw again; the result is `high32(m)`;
  - `nextI32(bound) = bounded(bound)`; `nextF32() = (next() >>> 8) * 2⁻²⁴`; `rangeI32(min, max)` is `next()` when the
    range covers all 2³² values, else `min + bounded(max − min + 1)`; `rangeF32(min, max)` is
    `min(min + (max - min) * nextF32(), max)` in `float` arithmetic;
  - **next64** is two outputs, the first the high half: `(unsigned(next()) << 32) | unsigned(next())`;
    **bounded64(b)** for an unsigned bound `b` in `1..2⁶⁴−1` is Lemire's method over 64 bits: `x = next64()`,
    `m = x * b` as a 128-bit product; if `low64(m) < b` (unsigned), let `t = (2⁶⁴ − b) mod b` and, while
    `low64(m) < t`, draw `x` again; the result is `high64(m)` (`Math.unsignedMultiplyHigh`);
  - `nextI64(bound) = bounded64(bound)`; `rangeI64(min, max)` is `next64()` when the range covers all 2⁶⁴ values, else
    `min + bounded64(max − min + 1)` with the count unsigned;
  - **steps**: `nextF32` and `rangeF32` take one output; `nextI32` and `rangeI32` one per attempt; `nextI64` and
    `rangeI64` two per attempt; a full-range `rangeI32` or `rangeI64` exactly one attempt. A bounded draw retries
    with probability `t / 2³²` (`t / 2⁶⁴`), at most 1/2 and below `b / 2³²` (`b / 2⁶⁴`), so small bounds almost
    never do.

  Scripts draw through `random` ([language 14.5](../language/14-standard-library.md)), which traps with `invalid argument` outside each function's
  domain, and the host through `VmRandom`, which throws `IllegalArgumentException` instead; both use the same object,
  a linkage entry of the units that use `random` (5.2). `DeterministicRandomTest` checks the outputs against a
  transcription of the C reference (itself checked against PCG's published demo output) and pins each method's
  results in a golden table.
- **An engine without the built-in generator.** A host with randomness of its own (a generator per entity or per
  system, a stream it shares with its engine code) builds its engine with `Engine.Builder.builtInRandom(false)`. The
  checker then reports every use of `random` as E0314 ([language 14.5](../language/14-standard-library.md)), which
  `BindingContext` decides from `GlobalScope.builtInRandom()`, so no unit links the generator and the editor API
  neither completes nor resolves the name; `random` stays predeclared, so a script means the same on every engine.
  `Vm.random()` throws `IllegalStateException`. Each VM still holds its `DeterministicRandom` object, never drawn
  from, so that transactions and reloads, which snapshot it, need no special case. A save holds an empty `GENERATOR`
  section, which format 3 brought (5.13.3, FMT9), and a restore refuses a save whose generator state the engine
  disagrees with (5.13.9).
  Determinism is then the host's: the scripts reach its generators only through what it passes them (objects of a
  declared class, host functions, host variables), and **the host saves and restores its generators' state itself**,
  beside `vm.save()`, as it does any Java object a codec does not cover: through a codec of the generator's class when
  scripts hold the generator in their state, else in the host's own save. A transaction does not roll a host generator
  back either, so a host that draws inside `vm.transaction` and needs the draws undone saves and restores its
  generator around the transaction, as for any other Java state (5.6).
- Nothing observable depends on identity hash codes, wall-clock time or thread scheduling.
- *(M10)* **The coroutine clock** ([language 13.5](../language/13-coroutines.md)). Only the host moves it, and a tick
  resumes the ready coroutines in start order, so which coroutines resume, in which tick and in which order is a
  function of the VM's state and the sequence of host calls. A clock in seconds is a `double`; a deadline is the
  clock plus the wait's `f32` seconds widened to `double`, one rounding, and a coroutine is ready when the clock
  has reached it, so two VMs advanced by the same sequence of `seconds`, bit for bit, agree; sequences that add up
  to the same time in another way may not. A clock in ticks (`Engine.Builder.ticksPerSecond(n)`, 5.12) is a `long`
  count, and every deadline is a tick computed in integers when the coroutine suspends: `wait k ticks` adds `k`,
  and a wait of `s` seconds adds the whole number nearest to the exact product `s × n`, a half rounded up, at least
  1 (`TickClock.ticksOf`, which works on the bits of the `f32` and never on a rounded `float` or `double`
  product), every sum saturating at `Long.MAX_VALUE`, the tick that never comes. Rounding to the nearest tick
  rather than up is chosen because most decimal seconds are not exact in `f32`: `0.1f` is slightly above `0.1`,
  and rounding up would make `wait 0.1;` last 7 ticks at 60 per second instead of 6. Two VMs that ran the same
  number of ticks agree, whether the host ran them one by one or with `advanceTicks`; `TickClockTest` checks the
  rounding against an exact `BigDecimal` reference, and `TickClockVmTest` two VMs ticked alike and a restored one.
- *(M7)* **Across a save** (5.13.11). The writer's order is fixed by the VM's state and the file's own content, never
  by an identity hash or a hash iteration, so the same state saves to the same bytes (D1), given deterministic codecs.
  A VM saved, restored with the same code and continued behaves exactly as if it had not been saved (D2): every cell,
  host variable and element is restored bit for bit, NaN payloads excepted; so are map insertion order, the
  generator's state, the order of handlers, which holders share each storage and function value (so the same changes
  copy), storages' immortal flags, the identity of Java objects among themselves, and subscriptions with every
  handle's sharing of them. Installation and subscription sequence numbers are renumbered in order, and are not saved
  (D3). Capacities and removed map entries are not saved and nothing observable depends on them (D4); only when a
  restored collection next allocates differs. Between calls nothing is pending (D5). Host state, Java-typed host
  variables and restores into changed code are outside this guarantee (D6).
- *(M8)* **Charges.** A metered VM's charges, steps and units of call depth, are a function of the code and of the VM's
  state, never of the JIT, a capacity or the history that led to the state, so a budget or a depth limit traps at the
  same point on every JVM and after a save and restore or a reload. Runtime work charges by lengths, never capacities
  (5.7). A metered map's index is the one inserting its live keys in entry order into an empty index of `2 ×
  cap(length)` slots builds, each cluster ordered by first slot and then by entry number (Robin Hood hashing), which
  makes the layout a function of the keys and their order alone: an insertion that changes `cap(length)` rebuilds it,
  a removal deletes its key's slot by backward shift instead of leaving a tombstone, and a restore rebuilds it, so a
  lookup probes the same slots, and is charged the same, whatever insertions and removals came before (4.2). An
  unmetered map keeps its capacity-sized index with tombstones: nothing observable depends on it. `MapLayoutTest`
  compares the index after each operation with a fresh build; `DeterminismTest` compares every charge of the suite's
  limit files and a file per directory in-process, in an interpreted child JVM (`-Xint`), with a save and restore before each snippet and with a
  reload before the snippets.
