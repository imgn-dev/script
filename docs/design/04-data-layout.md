## 4. Data layout *(M4, M5, M6, M8, M9, M10)*

### 4.1 Scalarisation of structs and sum types *(M4)*

A value of a struct, a sum type, `Option` or `Result` is never an object in generated code: it is a run of
**scalars**, JVM values held in locals, passed as parameters, returned through the return registers and stored in
cells. The lowering (3.4) takes every such value apart; after it, the tree holds only scalar values, and the emitter
never sees a compound type.

**Layouts** (`internal.layout`). Every type has a `Layout`: its scalars in order, each a `Scalar` with a path (its name
relative to the value, parts joined with `$`), a JVM kind (`ScalarKind`: `int`, `float`, `long` or a reference), a JVM
class and a script type. `Layouts` computes them once per type, one instance per compilation (the lowering of a module
or snippet and its `MethodDescriptors` each hold one):

- `i32` is one `int`; `i64` one `long`, which takes two JVM local slots; `bool` one `int` whose JVM class is `boolean`,
  as a `bool` parameter is passed; `f32` one `float`; `string` and `string?` one `String`; a Java class type `T` or `T?`
  one reference of `T`'s JVM class (the boundary class of an opaque type, 5.15). `()` and `never` have no scalar: no
  value of `never` is ever made.
- A struct is its fields' layouts concatenated in declaration order, nested structs flattened, each scalar's path
  prefixed with its field's name (`position$x`).
- A sum type, an `Option` (`Some(T) | None`, tag 0 is `Some`) and a `Result` (`Ok(T) | Err(E)`, tag 0 is `Ok`) are an
  `int` **tag**, the variant's index in declaration order, then the **union** of their variants' layouts over per-kind
  **pools**: the `int` pool, the `float` pool, the `long` pool, then one pool per reference class, in the order the
  classes first appear in the variants. The *n*-th scalar of a kind (or class) of a variant takes slot *n* of that pool,
  and a pool has as many slots as the variant that uses most. Reference slots are shared only between scalars of the
  same JVM class, so every slot is typed exactly: reads need no `checkcast` and stack map frames never merge two classes
  into `Object`. Pool slots are named `int0`, `float0`, `long0`, ... and `ref0`, ..., the reference slots numbered
  across all reference pools in layout order; an `int` pool slot has the script type `i32`, a `float` one `f32`, a
  `long` one `i64`, and a reference one the nullable form of the type that first used its class.

```
enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss, Taunt(Monster) }
    tag   int0     int1      ref0: Monster?
Hit     0     damage   critical  null
Heal    1     amount   0         null
Miss    2     0        0         null
Taunt   3     0        0         monster
```

**Every slot is written by every construction**: a variant writes `0`, `0.0` or `null` into the slots it does not
use. A value is always fully defined, which M5's columns and M7's saves rely on, and no dead reference keeps a host
object alive. Layouts follow declaration order only, so the same source gives the same layouts and bytes. The
compilation result records the layout of each type a module declares (`LayoutDescription`: each field's slots, each
variant's name and tag) for M7 and M9, which rebuild values by field and variant name, never by slot alone. The recorded
layout is logical: per field and per variant with each scalar's kind, so the columns of collections (4.2) store values
differently without breaking it.

**Locals and parameters.** A compound local is one JVM local per scalar, named `name$path` (`p$x`, `hero$position$x`,
`outcome$tag`, `outcome$int0`); the `LocalVariableTable` has one entry per scalar with its descriptor and the local's
scope, so a debugger shows the scalars, and hidden locals have none. A compound parameter is passed as its scalars in
layout order: `fn move(p: vec2, speed: f32)` is `move(FFF)`, and the `MethodParameters` attribute names each slot as
the table does. A function's parameters are limited to 255 slots by their scalars (E0234).

**Returning a compound value: return registers.** The JVM has no multiple returns. A function returning a value of *n* >
1 scalars returns the **first scalar** as its JVM result (a sum type's tag) and writes the other *n* − 1 into the VM's
**return registers** just before returning; the caller reads them right after the call. `ReturnRegisters` is a final
class of the runtime support package, one instance per VM, reached through a linkage entry of its own (5.2), with four
arrays of 126 entries (`int[]`, `float[]`, `long[]`, `Object[]`: at most 127 scalars, the first returned) and accessors
the JIT inlines: `setInt(II)V`, `getInt(I)I`, `setFloat(IF)V`, `getFloat(I)F`, `setLong(IJ)V`, `getLong(I)J`,
`setReference(ILObject;)V` and `takeReference(I)Object`, which also clears the entry, so that no host object stays
reachable through it. Register *k* of a kind holds the *k*-th scalar of that kind after the first scalar; a reference
read is followed by a `checkcast` to the slot's class. Generated code never touches the arrays: the index is a constant
operand of an accessor call (`RegisterEmitter`). Script functions, methods, operators, the initialiser functions
`$init$name` of compound module variables, the support methods that return compound values
(`VectorMath.normalized2/3/4`, `Numbers.parseI32`, `parseI64` and `parseF32`, which take the registers as their first
argument) and M6's function values use them. Nothing on the Java side does: Java methods and host functions return
records, which generated code takes apart itself, and the host reaches compound results through generated bridges (5.16)
or, for the types no record stands for, through the converted calls of 5.19, whose method handles read the registers on
the calling VM's thread, once the call returns. So no adapter shared by several VMs, such as an engine host function's
`ConstantCallSite`, ever touches a register.

```
fn mid(a: vec2, b: vec2) -> vec2 { return (a + b) * 0.5; }

static float mid(float a$x, float a$y, float b$x, float b$y)
    fload a$x; fload b$x; fadd; ldc 0.5f; fmul; fstore $0
    fload a$y; fload b$y; fadd; ldc 0.5f; fmul; fstore $1
    ldc #registers; iconst_0; fload $1; invokevirtual ReturnRegisters.setFloat(IF)V
    fload $0; freturn

let m = mid(p, q);
    fload p$x; fload p$y; fload q$x; fload q$y; invokestatic mid(FFFF)F; fstore m$x
    ldc #registers; iconst_0; invokevirtual ReturnRegisters.getFloat(I)F; fstore m$y
```

**The invariant**: *between a register write and the reads that consume it, no other code runs.* A function evaluates
its whole return value into locals before writing any register (lowering rule 6, 3.4), then writes them, with only
local loads and constants as operands, and returns; the caller stores the result and reads **every register of the
result** into hidden locals as the instructions right after the call, whatever it uses (the JIT drops `int` and
`float` reads whose values are dead, and reference reads clear their entries). No Java call (constructor, accessor,
method, host function) sits between a write and its reads, in a function or in a bridge. So nested calls, host
functions calling back into the VM and recursion cannot overwrite registers in flight, and since a VM is confined to
one thread (5.11) and has its own registers, neither can another VM. The test suite checks the discipline on every
class it compiles (`RegisterDiscipline`, 6).

**Traps between a write and a read.** No instruction there can throw, except the JVM's own errors: in an unmetered engine, a
`StackOverflowError` is the call-depth mechanism (5.6), and it can strike inside an accessor call, after some
`setReference` calls and before the caller's `takeReference` calls. So every host entry clears the reference
registers (`ReturnRegisters.clearReferences()`, runtime code never called from generated code and not on the
allowlist) whenever a throwable leaves it, and after any trap no host object is reachable through the registers.

**A rule for later milestones.** The invariant holds only while nothing runs on a script-to-script return path. No
method-handle combinator, instrumentation or call-site wrapper (M6's cross-module `MutableCallSite`s, M8's metering,
M9's per-module timing and breakpoints) may run code that can reach host or script code after a compound-returning
target returns and before the caller's register reads. Such work wraps the call from the caller's side, around the
call and its register reads together, or runs before the call. M6's cross-module call sites target the methods
themselves, never wrapped; M8 emits its metering inline in the caller; M9 times only at host entries, around the
whole entry with its exit, and before event handlers (5.18.3); M10 returns a compound result of a call that may suspend
through the coroutine's frame object, since other code runs before the caller resumes.

**Costs.** Per extra scalar on each side: an `ldc`, a constant, an accessor call that the JIT inlines, and a store or
load with an array bounds check; the array stores are heap writes the JIT cannot remove, and a reference register
costs a GC write barrier on `setReference` and on the clearing store of `takeReference`. No allocation.

**No inlining by the compiler.** The lowering does not inline small compound-returning functions: the JIT already
inlines small static methods (once it has, the register transfers of a small function cost nothing measurable,
milestone 4 benchmarks), and inlining in the compiler would remove frames from trap stack traces and break line
attribution. A later milestone may add it, with frame metadata, if numbers call for it. Alternatives considered for
returns: caller-allocated destination objects (allocation or pooling, and pools are more state to save); returning an
allocated record (allocates on the hot path the brief cares about); relying on escape analysis (forbidden by the
brief).

**Boundary with Java.** A struct crosses into Java as an instance of a record declared or mapped as that struct,
built at the crossing, and comes back by its accessors (5.16): that is the only place a struct allocates, one record
per struct and nested struct per crossing, and the host avoids it by exposing methods with primitive parameters.

### 4.2 Structure-of-arrays storage *(M5, M6, M8, M9)*

A collection value ([language 9](../language/09-collections.md)) is one reference scalar (4.1): a **storage**, an
instance of a fixed runtime support class that is VM data. Arrays, lists and host arrays (5.17) are `ColumnStorage`s,
maps `MapStorage`s.

**Columns.** A storage has one column per scalar of the element layout (4.1), in layout order: nested structs
flattened, a sum type as its tag and its pools. Each column has the kind its scalar needs:

| Scalar                                                                                        | Column      |
|-----------------------------------------------------------------------------------------------|-------------|
| a tag, of the element type or of a nested sum-type field                                      | `byte[]`    |
| a `bool` field                                                                                | `boolean[]` |
| any other `int` scalar (`i32`, an `int` pool slot, even one holding a variant's `bool`)       | `int[]`     |
| a `float` scalar                                                                              | `float[]`   |
| a `long` scalar (`i64`, a `long` pool slot)                                                   | `long[]`    |
| a reference scalar (a `string`, `string?`, Java class or opaque value, a collection, *(M6)* a function value or a `Subscription`) | `Object[]`  |

A tag is at most 255 (256 variants, 4.1) and is stored as a `byte`; reading it masks the sign. A `bool` field takes
one byte, and a host's `boolean[]` binds directly (5.17). Reference columns are read with a `checkcast` to the
scalar's class: M4's per-class pools stay, so a column holds one class and the cast always succeeds. A collection of
one scalar is one column (`List<string>` one `Object[]`, `List<f32>` one `float[]`): the struct rules apply only where
there are several scalars, and an element type whose only scalar is a tag (a sum type of unit variants) has one
`byte[]`. Element *i* is entry *i* of every column. Entries beyond the length and the slots a variant does not use hold
neutral values (`0`, `0.0f`, `false`, `null`), so every element is fully defined, which equality, hashing and M7's
saves rely on, and no removed element keeps a host object reachable.

**Storage classes**, in `be.imgn.script.internal.runtime.support`:

- **`ColumnShape`**: immutable, the description of a storage's columns, built from a **shape descriptor**
  `<codes>/<logical layout>/<display name>`. The codes are one per column in layout order: `T` tag, `Z` `bool`, `I`
  `int`, `F` `float`, `R` reference, `C` a reference column of `ColumnStorage`s, `M` one of `MapStorage`s and *(M6)* `V`
  one of `FunctionValue`s (the **counted** columns, which tell a copy what to retain and a release what to walk; a
  `Subscription` column is `R`, since a handle is not counted). The logical layout is empty for a
  scalar element, each field with its column numbers for a struct (`{hp:0;position:1,2,3}`), and each variant with its
  tag and fields for a sum type, an `Option` or a `Result` (`[Some#0{0:1}|None#1{}]`); with the display name, it is
  for M7 and M9. A map's descriptor writes the key's codes, a `:`, the value's codes, then the key's logical layout, a
  `=` and the value's (`I:R/=/i32, string`). `internal.layout.ColumnLayout.of` and `ofMap` compute the columns from
  the element type and its layouts, since a flattened struct's scalar names cannot tell a nested sum type's tag from a
  field named `tag`. Generated code passes a shape to `create`, never reads it.
- **`Storage`**: the abstract sealed base of the two final classes. It holds the shape, the counters `holders`, `pins`
  and `lends` (4.3), the `immortal` flag, a `version` that only the test-only borrow checker writes and reads (6),
  and a `next` link used only by the release work list, so that one chain through both classes releases nested data
  without recursion; and the release, copy and recount work both classes share. Generated code names only the two
  final classes.
- **`ColumnStorage`**: arrays, lists and host arrays. A length, a capacity, and the columns (`Columns`: one array per
  kind of `int[]`, `float[]`, `long[]`, `boolean[]`, `byte[]` and `Object[]` columns, the column of kind *k* and number
  *n*, the *n*-th of that kind in layout order, at index *n* of its kind's array).
- **`MapStorage`**: maps (below): the same columns for its entries, the key's then the value's, plus its index.

Every storage method generated code calls is small enough for the JIT to inline, except those that allocate and the
release of a storage whose last holder lets go, which are kept out of line. The other public methods (the host
array's binding, the recount's) are runtime code that the allowlist (5.4) keeps out of generated code.

**Growth and removal.** A list's capacity grows only when an `add` or `insert` finds it full: to 8 when smaller,
otherwise to twice the capacity, at most the **maximum length**, `Integer.MAX_VALUE - 8`, the largest array the JVM
allocates. An operation that would exceed it traps with `collection too large`, and so does `filled` with a length
above it, before allocating; a negative length is `invalid argument`. Literals and `filled` allocate exactly their
length, a detach keeps the capacity (4.3), and host arrays never grow. `add(v)` and `insert(i, v)` publish the new
element last: `reserveSlot` traps if the storage is pinned or lent and grows it if full, changing nothing a reader
sees; generated code writes the element's columns at entry `length`, beyond the length; then `appendSlot` raises the
length, or `insertSlot(i)` moves entries `i` and later up by one, the new entry into `i`, and raises it. `insert`
checks its index (`checkInsertIndex`) after `reserveSlot` and before writing anything, so a trap leaves no unpublished
entry holding a moved collection. `removeAt(i)` and `swapRemove(i)` check `i` in generated code (`checkIndex`) before
reading the element, then call the runtime method, which checks the pins and loans: on a pinned list, an index out of
range traps with `index out of bounds`, and either trap comes before any change. `removeAt` shifts each column,
`swapRemove` moves the last entry into `i` and neutralises it in one pass, each writing every typed column directly;
`removeLast` neutralises the last entry. `clear()` sets the length to 0, then releases the collections of the old
entries and neutralises the reference columns (primitive entries beyond the length are never read). None shrinks the
capacity. The element a removal returns is owned: its collections move to the result rather than being released.

*(M8)* **Capacity in a metered VM** follows the length instead (milestone 8 design AL1), so that the bytes a storage
allocates stay within what its allocation budget charged: creation allocates the length, a copy `cap(length)` (8 at
least, the next power of two), growth doubles, a removal that leaves the length at a quarter of the capacity or less
halves it (above 8; a map compacts its live entries into the new columns), and `clear()` replaces columns of more than
256 bytes with the shape's shared empty ones and drops the marks and key scratch. A shape keeps its sort arrays only
up to 4,096 entries. Capacity stays unobservable: it decides when an allocation happens, never a result.

**Maps.** A `MapStorage` keeps its entries **in insertion order** in its columns, as a list does, with three more
arrays: `hashes` (each entry's key hash), `removed` (a `boolean` per entry) and `index`, an open-addressing table of
entry numbers (`-1` for an empty slot) whose size is a power of two at least twice the entry capacity. The largest
index has 2^30 slots, so a map holds at most 2^29 entries: an insertion beyond traps with `collection too large`
before any array is allocated.

- **Hash.** On the key's scalars in layout order, `h = 31 * h + s` from `h = 0`, where `s` is an `int` scalar or tag,
  `1` or `0` for a `bool`, `Floats.keyBits` for an `f32` (`Float.floatToIntBits`: one bit pattern for every NaN,
  distinct ones for `0.0` and `-0.0`), `String.hashCode()` for a `string` and `Strings.hashNullable` (0 for `null`)
  for a `string?`, all specified by the JLS and the JDK. The table spreads it (`h ^ (h >>> 16)`, in `firstSlot`) and
  probes linearly (`nextSlot`, since generated code may not use `arraylength`). Unused variant slots are neutral, so
  equal sum-type keys hash equally. The hash only decides where a lookup looks, never what it finds or the order of
  anything; keys chosen to collide (`String.hashCode` is not keyed) make lookups linear in the map's size, which costs
  time, never correctness (5.14).
- **Key equality** is the identity rule per scalar ([language 6.3](../language/06-expressions.md)): `int` and tag
  equality, `Floats.identical` for `f32`, `Strings.equalsNullable` for `string` and `string?`. Key types are those of
  [language 9.1](../language/09-collections.md) (`internal.semantics.MapKeys`); no opaque Java value is a key, so no
  identity hash code is ever involved.
- **Lookup** (the generated helper `$find$n`, 3.5) probes from `firstSlot(h)` until an empty slot (absent, `-1`) or an
  entry not removed whose key scalars are equal. For a key with a `string` or `string?` scalar it compares the entry's
  hash first, which spares comparing texts for an entry of another key; for any other key it compares the scalars at
  once, since equal scalars have equal hashes. It fetches a key column only for an entry it compares. `checkFound`
  turns `-1` into the `key not found` trap where a key must be present (`m[k]` read, `op=` or a field write).
- **Insertion** of a new key (`$slot$n`) calls `reserveEntry(h)`, which traps if the map is pinned or lent, compacts
  or grows it if full, and records the hash of the entry after the last, which no probe reaches yet; the helper writes
  the key's columns and returns `-1 - entry`; the caller writes the value's columns, then `appendEntry` publishes the
  entry, writing its index slot and raising the counts, last. Replacing the value of a present key writes its value
  columns in place and keeps its position. Generated code only reads `index`, `hashes` and `removed`: every write to
  them is runtime code, and the audit enforces it (5.4).
- **Removal** (`removeEntry`) marks the entry removed, writes neutral values into its columns and decrements the
  length; its value's collections move to `remove`'s result; its index slot stays, as a tombstone the probe skips.
  Re-inserting the key appends a new entry at the end. `removeEntry(-1)`, the removal of an absent key, still checks
  pins and loans: `remove` on a pinned or lent map traps whether or not the key is present.
- **Growth and compaction.** When `reserveEntry` finds the entries full, it compacts them if at least half are removed,
  or if any is and the capacity is the maximum (moving the live ones down in order and rebuilding the index from
  `hashes`), and otherwise doubles the capacity and rebuilds the index. Neither runs while the map is pinned, since
  insertion traps first.
- **Iteration** walks entries 0 to `entryCount()`, skipping removed ones: insertion order, the same on every machine.
  `length()` counts the live entries. `clear()` releases and neutralises the entries, empties the index and sets both
  counts to 0.
- *(M8)* **The metered index** (milestone 8 design EB5). In a metered VM the index depends on the live keys alone, so
  that what a lookup probes, and is charged, does not depend on the map's capacity or history: it has `2 × cap(length)`
  slots, `cap(n)` being the smallest of 8, 16, 32... at least `n`, and holds the live entries as inserting them in
  entry order into an empty index places them, each cluster ordered by first slot and then by entry number (Robin
  Hood hashing with linear probing): an insertion (`insertInOrder`) passes the entries no nearer their first slot
  than it would be, takes the slot of the first nearer one or the empty slot ending the cluster, and moves the later
  entries of the cluster one slot on, touching the slots the lookup before it probed. `appendEntryMetered` and
  `removeEntryMetered` rebuild it in entry order whenever the length changes `cap(length)`, charging `3 × cap / 16`
  steps first; otherwise a removal empties its slot and moves each later entry back one slot until an empty slot or
  an entry at its first slot (`deleteSlot`), so it leaves no tombstone, after charging the entries it moves. Every
  build of the index from the entries (`indexEntriesInOrder`: a rebuild, a compaction, a copy, a restore) takes time
  linear in its slots and entries whatever the keys, so that it stays within its charge: it counts the live entries
  of each first slot in the new index, finds how many entries the clusters reaching the last slot wrap into the first
  ones (laid out from slot 0 without wrapping, the entries end that many slots past the last; since the index keeps
  an empty slot, that layout joins the true one), lists the entries grouped by first slot in entry order in a
  scratch at least as long as the length (the map's old index, which the new one replaces; a new array for a copy,
  whose creation charge covers it), and lays them out from the slot after the wrapped ones, each
  at its first slot or right after the one before: the layout inserting them one by one builds, without walking a
  cluster once per entry, which keys chosen to collide make quadratic in the length. The order is why a removal stops
  at an entry at its first slot: in a first-come layout (Knuth's algorithm R) a later entry may still belong before
  the hole, so each removal scans to the cluster's end, and
  sequential `i32` keys, whose hashes are consecutive, fill one long cluster of entries at their first slots, which
  would make removing them oldest first quadratic in the length. Keys chosen to collide make one cluster whose
  oldest key's removal moves every later one, which it is charged for. Growth keeps the index, compaction and
  `clear` rebuild it at `cap(length)`, a copy sizes it by its own length, and a restore builds it from the loaded
  entries the same way. `$find$n` counts its probes in a local and charges them once it leaves the loop, `probes /
  16` steps when there are at least 16 (the constant part is charged with the calling code), and each string key it
  compares. An unmetered map keeps the layout above, whose index grows with the capacity and keeps tombstones.
  `MapLayoutTest` compares the index with a fresh build after every change of random sequences, and checks that
  removing every key costs work linear in their number, oldest, newest or scattered first, and that the builds of
  the index of colliding keys (rebuilds at a power of two back and forth, copies, compactions) stay within a fixed
  number of units of work per unit their steps charge, counted at the `RuntimeHooks.MAP_INDEX_WORK` hook.

**Why fixed runtime classes, not classes generated per layout.** A generated class with one field per column would
save one array load per column at a loop's start and none inside the loop. It would need fields, which the audit
forbids in generated classes (5.4) for good reasons; and storage is VM data that outlives code: a storage made by a
unit must survive that unit's unloading, a hot reload (M7) and a snippet's eviction, so a class per layout would pin
its loader or need an engine-wide loader that never unloads. Fixed classes keep the allowlist small and auditable.
Only what depends on the layout and loops over elements is generated per collection type and unit: equality, text
forms and key probing (3.5); copying, growth, shifting, neutralising, releasing and the index maintenance depend on the
shape alone and are written once. **Other alternatives** rejected: one `int[]` per tag and per `bool` (four times the
memory, and a host's `boolean[]` could not bind); maps on `java.util.HashMap` (boxing, hash order, identity hash codes
for Java keys); hash-ordered maps (iteration order and saves would depend on hash functions and capacities); off-heap
storage through the foreign memory API (primitive arrays vectorise better and are simpler, and M5's benchmarks give
no reason to revisit it).

### 4.3 Value semantics, pins and loans *(M5, M6, M8, M10)*

Collections are values ([language 9.5](../language/09-collections.md)): assigning one, storing it in a field, an
element or a map value, returning it or binding it in a pattern gives an independent value. The implementation shares
storages and copies one only when a shared storage is about to change (**copy-on-write**), with **exact reference
counts**, so that a collection held in one place and changed there is never copied, and which changes copy depends
only on the VM's state, never on its history: two VMs in the same state make the same copies, which M7's saves and
M8's allocation budgets rely on.

**Where a collection is held.** In a local, a hidden local or a parameter: one JVM local of the storage class; in a
returned value: the JVM result or a reference return register (4.1); in a module variable: a `ReferenceCell` (5.2),
one per collection scalar; in a struct field: the field's scalar; in a variant's field: a reference pool slot, `null`
in other variants; in another collection: an entry of its `Object[]` column; a host array: the VM's own reference
(5.17). No `ScriptType` names a collection, and a collection crosses to Java only as a copy, a fresh array or an
unmodifiable list (5.19); the host passes one to an exported function as a new storage of one count, which the call
releases. A storage holds no reference to generated classes, so collections never keep a unit from unloading.

**Counters.** Each storage has three `int` counters: **holders**, the exact number of counted references to it;
**pins**, the number of running `for var` loops whose path passes through it, plus one permanent pin of a host array;
and **lends**, the number of running loans. **Counted references** hold one count each: a module variable's cell (per
collection scalar), an entry of a collection column of a storage (an element, a map value, or a collection field
nested in one), a **counted local** (a named local, a pattern binding, the variable of a live loop during an
iteration, a hidden local holding an owned value), a counting protection on the pin stack (below), and the VM's
reference to each host array's storage. *(M6)* Function values are counted objects too (5.12), held by the same kinds
of references, and two more kinds hold one count: a counted capture of a function value, and an active subscription's
reference to its function value. *(M10)* A suspended coroutine's frame holds one count per counted reference in its
slots: a counted local or parameter, the collection a suspending loop holds and the variables of its iteration, moved
into the frame by the suspension's spill and back into the resume method's locals by the reload (which clears the
slot); the start method retains each counted parameter as it writes it, and a coroutine that ends while suspended, by a
cancel, releases what its frame holds.

**Owned and borrowed values.** The lowering (3.4) classifies each collection scalar of each value an expression
produces. **Owned** values carry one count and are held by a counted local from their production until they are moved or
released: a literal; a `filled`, `toList` or `toArray` result; a call's result; an element a removal took out; a
construction of a struct, a variant, `Some`, `Ok` or `Err`; the value of a block, `if`, `match` or `if let`; an element
or a map value read as a whole value, and a field of one; a read through an owned value or through a storage protected
only for that read, whose collections the read retains before its source is released. **Borrowed** values carry no
count: the other reads of a local, a parameter, `self`, a module or global variable, a host array, a field of one of
these, or an alias. A borrowed reference is live from its read to its last use; the **coverage rule** says that *if any
code between those points can release, overwrite or change in place the source it was read from, the reference is
protected or retained at its read*. Section 3.4 applies the rule construct by construct.

**Operations.** All are static runtime methods that accept `null` (an unused sum-type slot) and do nothing for it.

- **Retain and move.** A value stored into a counted reference is **moved** if owned (its source slot set to `null` in
  the same step) and **retained** if borrowed: `retain` increments `holders`, or, if the storage is pinned, returns a
  copy, so that a pinned storage never has a second holder. A store retains every borrowed collection of its value and
  arguments before it resolves its place, so a value holding a storage of the path makes that storage shared and
  resolution copies it: no storage is ever reachable from itself.
- **Overwrite.** Overwriting a counted reference checks the old value (`requireReplaceable`: `collection is borrowed`
  if lent, `collection modified during iteration` if pinned), stores the new value, then releases the old one.
- **Protection.** A borrowed operand is protected from its read to the end of its operation when later code of the
  operation could change its source: read from a `let` local, a parameter, `self` or an owned hidden local, never;
  from a `var` local, when later code of the operation changes that local (an assignment, a changing method, an
  element or field write or a `for var` rooted at it); from any other place, when later code has an **effect**: a call
  of any kind, an interpolation, a compound `==`, a text form whose elements have a script `toString`, or a store, a
  changing method or a `for var` on a place that is not one of the function's locals or is rooted at an alias.
  Arithmetic, conversions, constructions, literals and reads change nothing such a source reaches. Protecting
  (`PinStack.protect`) increments `holders`, or `lends` if the storage is pinned (a **loan**), and is undone when the
  operation ends.
- **Consume and release.** An owned value used without being stored is released when its use ends (a read through it
  right after the read, an argument after the call's register reads, a loop's collection at the loop's exits, a
  scrutinee once an arm is chosen). A named local or binding is released right after the last statement of its
  declaring block that mentions it, a loop or an `if` counting as one statement, or at the exit that leaves its block
  first: `let es = enemies; for e in es { ... } enemies.add(x);` copies nothing. A storage whose `holders` falls to 0
  releases its collection entries through the work list.
- **Immortal storages.** Immortality is a flag, never inferred from `holders`: each installation's empty storages
  (below) are created with it, and a retain that would bring `holders` to `Integer.MAX_VALUE` sets it. An immortal
  storage keeps `holders` at `Integer.MAX_VALUE`, so every change detaches it; retains, releases and protections
  change nothing, and the recount leaves it as it is.
- **Order of effects.** Every runtime method and emitted sequence is ordered so that a JVM `Error` at any call or
  allocation inside it leaves storages consistent and counts too high, never too low: it allocates before changing
  anything; it retains or copies before it stores; it stores into the holder before releasing what the holder held; it
  writes a new element's or entry's columns before the call that publishes it; it pushes a pin-stack entry before
  incrementing the counter the entry undoes, with no call or allocation between; and it pops an entry before undoing
  it. The test hooks of `RuntimeHooks` inject `Error`s at these points (6).

**Invariant.** For every mortal storage, `holders` equals the number of its counted references; every borrowed
reference is covered by a count, a pin or a loan that outlives its last use; and no storage is reachable from itself.
So `holders` at most 1 at a change means that the place being changed is the only reference.

**Copy-on-write.** Resolving a place for a change (an element store, a changing method, the start of a `for var`)
walks its path from the root, after every index, key, value and argument is evaluated ([language
9.5](../language/09-collections.md)). For each collection on it, it reads the storage from its holder; if
`isShared()` (`holders > 1 || lends > 0`, one inlined test), `detach()` traps with `collection is borrowed` when it is
lent, and otherwise returns a copy, which the code stores into the holder before it releases the original; then it
goes on into the element. A host array is never shared (its VM reference is its only holder, and it is always pinned),
so its resolution calls `checkNotLent` instead. The copy is shallow: each collection entry is retained, so nested
collections are copied one level at a time as each level is changed, and keeps the original's capacity, so an `add`
after it does not grow again. The **empty storage** of `[]` and `[:]` is immortal: one per shape per installed unit, a
linkage entry (5.2), so the first change of an empty literal's value detaches it like any shared storage. `toList` and
`toArray` share their storage (a retain): only the static type says which operations apply.

**Pins and loans** ([language 9.6](../language/09-collections.md)). A `for var` loop first reads its collection along
its path without resolving it, and ends there if it is empty, so that a `for var` over a shared empty storage neither
detaches nor pins it. Otherwise it resolves the whole path, making each collection on it unique, then **pins** each
root first (`PinStack.pin`, which traps with `collection is borrowed` if the storage is lent). While pinned, a storage
cannot change its length or be replaced: the changing runtime methods and the replacement check trap with
`collection modified during iteration`; element writes go into the same storage. A retain of a pinned storage copies
it, and a protection of a pinned storage lends it, so `holders` stays 1 and no detach can move a place away from the
storage the alias writes. While lent (`lends > 0`), any change to the storage traps with `collection is borrowed` at
its resolution's detach, at the replacement check (tested before the pins) and at `pin`; a host's `bind` and
`setLength` throw (5.17). A loop without `var` in the body of a `for var` loop of the same function compares its
storage (`if_acmpeq`) with the storages those loops pinned: if it is one of them, the loop is **live** and takes
nothing, its variable retained per iteration; a collection read as an element through literal or local indices
(`grid[k]`) is read in place for this test and retained only when the loop is not live, and any other element read is
retained first, which copies a pinned storage. A loop without `var` that is not live takes nothing when its
collection is an immutable local or an owned value, and otherwise protects it when the protection rule says so.

**The pin stack** (`PinStack`, one per VM, a linkage entry) holds every pin, loan and counting protection of the
running calls, as a storage and the kind of counter its push incremented, so that a trap can undo them: `depth()` is
read into a hidden `int` local before a loop or an operation that will push entries; `pin` and `protect` push
(growing the arrays first, incrementing the counter last); `unwindTo(depth)`, at every end of that loop or operation
and before every `break`, `continue` or `return` that leaves it, pops entries down to the recorded depth, undoing each
after popping it (a counting protection undone is a release). A storage cannot become pinned while a counting
protection holds it (it has a second holder, so the `for var` detaches it first), nor lose its last pin while a loan
holds it, so each entry undoes exactly what it did; exits by depth are idempotent. Between calls from the host the
stack is empty, and the only pins are host arrays' own.

**Why no alias write reaches a lent storage.** Alias writes are column stores that check nothing, so the guarantee is
structural. A loan made for a call lasts while the frames holding aliases are suspended in the call, and a `for var`
started during the loan traps. A loan made for a loop is never taken by a loop that is live, and any other loop without
`var` lexically inside a `for var` iterates a storage not on that `for var`'s path (the identity test), so the enclosing
alias writes elsewhere. A loan made for an operand can meet an alias write only in a later operand of the same operation
(a guard after its `match`'s scrutinee included), which E0289 rejects at compile time for every collection on the
alias's whole path, through the places of the enclosing `for var` loops it is rooted at. So stale handles are impossible
by construction: an alias exists only while its storage cannot be reallocated, shifted, detached or changed by anyone
who borrowed it, and every other access names its element afresh; and no function's result depends on what its callers'
loops do.

**Traps and errors.** A trap keeps the invariant: the cleanup handler of each frame releases its counted locals (3.5),
and the host entry unwinds the pin stack (5.6). A JVM `Error` that is not a trap crosses frames without their cleanup,
which by the order of effects leaves counts too high and storages consistent; so does `call depth exceeded`, which the
host entry makes from a `StackOverflowError`, or the handler around a call of an equality helper does, at the
comparison's line (`Overflows.trap`, 3.5). In both cases the host entry marks the VM's counts **dirty**, and the next
outermost host entry first **recounts** (`internal.runtime.VmCounts`): a walk from the roots (`VmRoots`: installed
modules' cells, host arrays' storages and, since M10, the counted slots of suspended coroutines and the results
their finished owned children hold) with an explicit work list sets every reachable mortal storage's `holders`
to the number of references found, `lends` to 0 and `pins` to 0 (1 for a host array), leaves immortal storages
as they are, and neutralises the entries beyond each storage's length (an element written but not published). It
costs nothing until an `Error` happens; in between, extra `holders` cost copies, never a wrong result, and `pins`
and `lends` stay exact.
*(M7)* A restore and a reload derive every count with the same recount (5.13.5, V8).

**What allocates.** Element reads and writes, `length`, `get`, `contains`, map lookups and updates of present keys,
iteration of every form over an unshared or pinned storage, counting, protections and loans never allocate.
Allocation happens only in runtime methods, each an allocation point for M8 (5.7):

| Allocation point                           | Allocates                                                       |
|--------------------------------------------|-----------------------------------------------------------------|
| a non-empty literal, `filled`              | a storage and its columns at exactly the length                 |
| growth (`add`, `insert`, map insertion)    | columns of the next capacity                                    |
| a detach, a retain of a pinned storage     | a storage and its columns                                       |
| map index growth and compaction            | the index, hash and removal arrays                              |
| a text form                                | the strings and a `String[]` of the element texts               |
| the VM's pin stack                         | its arrays, doubled when a depth is first reached               |
| *(M6)* the first `removeWhere`, `sortBy`   | the storage's marks or key scratch, grown with its capacity     |
| *(M6)* a sort of a longer list             | the shape's permutation and merge scratch, grown to the length  |

*(M8)* In a metered VM, each of these is charged to the allocation budget before it allocates, by a function of the
length that prepays the capacity policy above (`Meter`'s byte rows); only the pin stack is bounded by the call depth
instead.

**Function values** *(M6)* are counted objects (5.12): `FunctionValue` and `Storage` share the abstract sealed base
`Counted` (`holders`, the borrow checker's `version`, the release chain's `next`), and every rule of this section
applies to a function scalar as to a collection scalar, through one sealed semantic type, `CountedType`, implemented
by the collection types and the function types, so that the lowering has one test of "counted". A function value
never changes, so it is never detached, pinned or lent: copy-on-write, pins and loans do not apply, and a protection of
one always counts. A value without counted captures is immortal (*(M8)* in a metered VM, only a value without any
capture, so that the strings and scalars it captures leave the VM size when it dies); a value with some is mortal, and
releasing its last holder releases its captures through the same work list as a storage's entries, so that nested data
never recurses; since values are immutable and a value is created before it can be stored, no counted object reaches
itself. A **scoped** value, an object of the VM's arena on the pin stack, is borrowed for one script call and never
counted; a retain copies it to the heap. Capturing a collection is a store (a count, or a copy if pinned), and a lambda
body is other code for the live-loop rule, so a loop in it over a pinned collection takes a loan. The recount's roots
add the active subscriptions of the VM's events, and it descends into the counted captures of function values.

**The operations that take a function** *(M6)* ([language 9.3](../language/09-collections.md)) are members of
`List` and `Array` lowered per element layout as collection loops over hoisted columns; a lambda literal passed to one
is inlined into the loop's body, with no frame of its own, and any other function is called through its value at each
element. The searches (`indexWhere`, `find`, `any`) are loops without `var`: the collection is an operand, protected
or lent when the function could change its source, and each element is borrowed. `removeWhere` and `sortBy` resolve
the list's whole path as a `for var` does, check it (`checkUnpinned`, before any script code runs), and pin it for a
first pass that writes, for every index, `removeWhere`'s **mark** (`markForRemoval`, set or cleared, so that no mark of
an abandoned pass survives) or `sortBy`'s **key** (`setIntKey`, `setFloatKey`, `setLongKey`, `setReferenceKey`), each
counted scalar of the element retained for its call; then the pins are undone and runtime code that runs no script code
finishes: `removeMarked` moves the kept elements down in order and releases the removed ones, and `sortByKeys` sorts.
So a predicate never sees a half-compacted list, a key function that writes elements changes them but not their
keys, and a trap in the function removes or moves nothing. The marks (a `boolean` per element, so that pass 1 writes
each with one store rather than a read, change and write of a shared word) and the key arrays are kept by the
storage, allocated at its first such call with its capacity and grown with it, never copied by a detach; so
steady-state calls allocate nothing. `removeMarked` compacts from the first marked element, column by column
(`Columns.compactUnmarked`), one tight loop per column: a primitive column copies its kept entries down, a reference
column exchanges them with the removed ones, so that the removed elements' counted objects stay reachable until
their release. `sort()` and `sortDescending()` check their place and sort the element column,
running no script code. *(M9)* Of an `i32` column, they sort it in place with `Arrays.sort(int[], 0, length)`, then
reverse it for the descending order: equal `i32`s cannot be told apart, so the result is the stable sort's on every
JDK. The JDK's sort may allocate a merge buffer for input made of a few long sorted runs, outside any budget; a
metered sort charges the steps, work and scratch the merge sort would, so its budgets do not depend on the JDK. Every
other sort is the same stable, bottom-up merge sort of a permutation (`KeySort`), written in the runtime rather than
taken from `Arrays.sort` so that every JDK gives the same order, with `f32` keys in `Float.compare`'s order and `i64`
keys by value; each column is then permuted in place, and a `string` key array is cleared after. Its permutation and
merge scratch arrays are kept by the storage's `ColumnShape`, which each VM resolves per installation: sound because a
VM is single-threaded and a sort never re-enters another on the same shape. **Speed**, measured against plain Java
(milestone 6 benchmarks): `sortBy` of structs is faster than `ArrayList.sort` of records (0.64), since it moves no
objects; `removeWhere` with an inlined predicate, refill included, takes 1.83 times a hand-written compaction of Java
columns (milestone 10 benchmarks, after the milestone; threshold 2.0 met, 1.25 of M6 missed), the gap in the
loop per column and the refill's `add` calls; marks of one bit each, read, changed and written per element, and a
compaction visiting every column at each element would cost 3.5.
`sort()` of an `Array<i32>` takes 0.99 times `Arrays.sort` (milestone 9 benchmarks; threshold 1.10).

**Later milestones.** Every milestone keeps the register rule (4.1), adding nothing between a call and its register
reads, releases and pin-stack exits included, and keeps the invariant: whatever it adds that holds a collection is a
counted reference or covered by one. **M7** saves storages once each (5.13), **M8** meters them (5.7). **M9** reads
storages through their shapes with explicit work lists, and detects changes of a watched collection after each call by
comparing it with an uncounted mirror of its contents, so unwatched collections pay nothing and watching changes no
count, copy or charge. **M10** keeps a suspended coroutine's locals in its frame object, whose counted slots are counted
references, and the frames of the suspended coroutines are roots of the recount and of the walk of the VM size (a
string or a frozen copy in a slot counted in the frame's fixed bytes, not by itself); since pins, loans and protections
never outlive a call from the host, a `for var` loop whose body can suspend is a compile error, and a loop without
`var` whose body can suspend holds its collection in a frame slot with a retain (so it always iterates a snapshot),
which the borrow checker asserts at each suspension by checking that the pin stack is back to its depth at the start
of the run. The arguments of `wait f(args)` are held the same way, by the frame of the child it starts. A transaction
journals each frame before its first change (milestone 10 design 7.4): its copy holds what the frame holds, as a
transaction's record holds a cell's collection, so a resume that changes a collection of its frame in place copies it
first; a rollback releases what the frame holds then and writes the copy back, and when the counts are dirty, drops
without releasing and lets the recount that follows set every count.

**Alternatives considered.** Copying on every store (the lowering stores operands into hidden locals in many places,
so reading a struct that holds a list into a local would copy the list). Counts that may be too high, never
decremented on traps or for elements of dropped storages (counts would depend on the VM's history, so a loaded VM
would copy where an uninterrupted one does not, which M8's budgets would turn into different behaviour). Counts
released at scope ends only (a local read each frame and still in scope at the change would copy every frame).
Cleanup by the pin stack alone (a push per collection local), or by a catch-all handler (generated code would catch
`StackOverflowError` and run cleanup at the stack's limit). Live collections, seen live by every callee of a `for var`
(whether a parameter keeps its value would depend on its callers' loops). Eager copies of pinned collections passed or
iterated (an allocation per call in the loops games run each frame). Lending pinned collections held in temporaries
(every temporary would become a borrowed value). Swift's exclusivity rule (it forbids the n-body loop and
`nearest(enemies)` in `for var e in enemies`; loans are exclusivity restricted to writes). Generation-checked handles
(a column and a check per access, for handles that value semantics makes unnecessary).

### 4.4 Match compilation *(M4)*

`match` and `if let` compile to a **decision tree** (`internal.patterns.DecisionTree`), which the checker builds by
Maranget's algorithm ("Compiling pattern matching to good decision trees", 2008) over the same pattern matrix as the
exhaustiveness check, within the same budget (3.7). The lowering turns each `match` and `if let` into a
`LoweredMatch` over its tree (3.4), and `MatchEmitter` emits it; no tree is built or changed after the checker. The
scrutinee is evaluated once, before the tree, into hidden scalar locals, except the scalars that read a `let` local,
a parameter, `self` or a hidden local, which nothing can change while the tree runs and which are read directly (a
guard could otherwise change a `var` scrutinee through a block). An inner node tests the value at an `Occurrence` of
the scrutinee, a path of steps into struct fields and variant fields (a variant's field lies in pool slots that depend
on its tag, so its step names the tag), which `Occurrences.scalars` resolves to the scrutinee's scalar locals.

| Column type          | Tree node                 | Code                                                                    |
|----------------------|---------------------------|-------------------------------------------------------------------------|
| sum type tag         | `TagSwitch`               | `tableswitch` over the tags present                                     |
| `i32` literals only  | `IntSwitch`               | `tableswitch` or `lookupswitch`, chosen by javac's cost rule            |
| `i32` with a range   | `IntRangeTest`s           | a binary search over the column's disjoint intervals, comparing at the bounds it leaves open |
| `bool`               | `BoolTest`                | `ifeq`                                                                  |
| `f32` literal        | `FloatTest` `Equals`      | `fcmpl` + `ifne`                                                        |
| `f32` `0.0`, `-0.0`  | `FloatTest` `Identical`   | `Floats.identical(FF)Z` (`Float.floatToIntBits` equality)               |
| `f32.nan`            | `FloatTest` `IsNaN`       | `fcmpl` of the value with itself, `ifeq` to the *no* path               |
| `f32` range          | `FloatTest` `InRange`     | `fcmpl` + `iflt` at the lower bound, `fcmpg` + `ifgt` (`ifge` when exclusive) at the upper, so NaN fails both |
| `string` literals    | `StringSwitch`            | up to two: `String.equals` on each, the literal as receiver; more: a `lookupswitch` on `String.hashCode` over the distinct hash codes, then `equals` per literal of the bucket |
| `string` range       | `StringRangeTest`         | `String.compareTo` at each bound                                        |
| `null`               | `NullTest`                | `ifnonnull`                                                             |
| Java class           | `TypeTest`                | `instanceof`; the binding's `checkcast` at the leaf                     |
| Java enum constant   | `EnumTest`s, in row order | `getstatic` of the constant + `if_acmpne`                               |

A struct, `()` and the type of `null` need no test: their one constructor is taken apart. A column of `f32` patterns,
of string ranges or of type patterns, which overlap, is a chain of **binary tests** of the first row's pattern
(`ValueSets`): on the *yes* path, rows whose pattern contains the tested one lose their test and rows disjoint from it
are dropped; on the *no* path, rows whose pattern the tested one contains are dropped; all others keep their own test.
Each relation is answered only when it surely holds, so a row is never dropped wrongly. Two declared Java types are
**provably disjoint** (`TypeRelations.provablyDisjoint`) when both are classes, not interfaces, and neither is a
subclass of the other, or when one is a final class (an enum or a record included) that does not implement the other,
an interface; interfaces are otherwise never disjoint. On a column of a Java class, the cells of 3.7 that the tests
on a path leave possible (`ClauseMatrix.CellState`) settle a type pattern without a test when it covers all of them,
so the last cell is taken untested, and drop it when it is disjoint from all of them (`Hero _` after `Hero h`). An
opaque column gets plain binary type tests.

A test over a **complete set** (every tag of a sum type, `bool`, every constant of a fully visible enum, the cells of
a class column) has no default path: its last case is taken without a test. A declared class is loaded once per
engine, so no enum constant or permitted subclass can appear at run time that the compiler did not see, and the JVM
enforces `permits`. So no path of the code is dead, none can fail, and there is no `MatchException`, no
`invokedynamic` and no `SwitchBootstraps`. A `Fail` leaf appears only in an `if let`'s tree, as its `else` path.

**Arms and guards.** Arm bodies are emitted **once each**, at a label; each leaf stores its arm's bindings, the same
locals on every path to the arm (so stack map frames agree), and jumps there. Alternatives are separate rows leading to
the same arm. A guard runs at most once per match, with the first matching alternative's bindings: a `GuardLeaf`
evaluates it and on `false` goes on with the rows after the arm's. The guard's code is emitted once: when several
leaves reach it, each stores its index in a hidden `i32` local and jumps to it, and a `tableswitch` on that index after
it leads each to its own remaining tree, so a guard is never duplicated per path. A `match` used as a value assigns its
arms' values to result locals (3.4). What no path of the tree reaches (an arm after one that covers it, the rows after a
guard that cannot complete normally) is left out by the lowering, so no dead code is emitted.

```
match o { Hit { damage, critical: true } => A, Hit { .. } => B, Heal(n) => C, Miss | Taunt(_) => D }

    iload o$tag
    tableswitch 0: Lhit, 1: Lheal, 2: Ld, default: Ld        // tag 3 (Taunt), the last case, is the default
Lhit:  iload o$int1; ifeq Lb; iload o$int0; istore damage; goto La
Lheal: iload o$int0; istore n; goto Lc
La: ...A...  goto Lend      Lb: ...B...  goto Lend      Lc: ...C...  goto Lend      Ld: ...D...
Lend:
```

A tree may be as deep as its scrutinee has positions, far deeper than recursion over it allows; the builder, the
lowering, the size check and `MatchEmitter` walk trees with their own stacks.
