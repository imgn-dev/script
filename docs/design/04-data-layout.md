## 4. Data layout *(M4, M5)*

### 4.1 Scalarisation of structs and sum types *(M4)*

A value of a struct, a sum type, `Option` or `Result` is never an object in generated code: it is a run of
**scalars**, JVM values held in locals, passed as parameters, returned through the return registers and stored in
cells. The lowering (3.4) takes every such value apart; after it, the tree holds only scalar values, and the emitter
never sees a compound type.

**Layouts** (`internal.layout`). Every type has a `Layout`: its scalars in order, each a `Scalar` with a path (its
name relative to the value, parts joined with `$`), a JVM kind (`ScalarKind`: `int`, `float` or a reference), a JVM
class and a script type. `Layouts` computes them once per type, one instance per compilation (the lowering of a
module or snippet and its `MethodDescriptors` each hold one):

- `i32` is one `int`; `bool` one `int` whose JVM class is `boolean`, as a `bool` parameter is passed; `f32` one
  `float`; `string` and `string?` one `String`; a Java class type `T` or `T?` one reference of `T`'s JVM class (the
  boundary class of an opaque type, 5.15). `()` and `never` have no scalar: no value of `never` is ever made.
- A struct is its fields' layouts concatenated in declaration order, nested structs flattened, each scalar's path
  prefixed with its field's name (`position$x`).
- A sum type, an `Option` (`Some(T) | None`, tag 0 is `Some`) and a `Result` (`Ok(T) | Err(E)`, tag 0 is `Ok`) are an
  `int` **tag**, the variant's index in declaration order, then the **union** of their variants' layouts over per-kind
  **pools**: the `int` pool, the `float` pool, then one pool per reference class, in the order the classes first
  appear in the variants. The *n*-th scalar of a kind (or class) of a variant takes slot *n* of that pool, and a pool
  has as many slots as the variant that uses most. Reference slots are shared only between scalars of the same JVM
  class, so every slot is typed exactly: reads need no `checkcast` and stack map frames never merge two classes into
  `Object`. Pool slots are named `int0`, `float0`, ... and `ref0`, ..., the reference slots numbered across all
  reference pools in layout order; an `int` pool slot has the script type `i32`, a `float` one `f32`, and a reference
  one the nullable form of the type that first used its class.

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
variant's name and tag) for M7 and M9, which rebuild values by field and variant name, never by slot alone. The
recorded layout is logical: per field and per variant with each scalar's kind, so M5 may store columns differently
without breaking it.

**Locals and parameters.** A compound local is one JVM local per scalar, named `name$path` (`p$x`, `hero$position$x`,
`outcome$tag`, `outcome$int0`); the `LocalVariableTable` has one entry per scalar with its descriptor and the local's
scope, so a debugger shows the scalars, and hidden locals have none. A compound parameter is passed as its scalars in
layout order: `fn move(p: vec2, speed: f32)` is `move(FFF)`, and the `MethodParameters` attribute names each slot as
the table does. A function's parameters are limited to 255 slots by their scalars (E0234).

**Returning a compound value: return registers.** The JVM has no multiple returns. A function returning a value of
*n* > 1 scalars returns the **first scalar** as its JVM result (a sum type's tag) and writes the other *n* − 1 into
the VM's **return registers** just before returning; the caller reads them right after the call. `ReturnRegisters`
is a final class of the runtime support package, one instance per VM, reached through a linkage entry of its own
(5.2), with three arrays of 126 entries (`int[]`, `float[]`, `Object[]`: at most 127 scalars, the first returned) and
accessors the JIT inlines: `setInt(II)V`, `getInt(I)I`, `setFloat(IF)V`, `getFloat(I)F`, `setReference(ILObject;)V`
and `takeReference(I)Object`, which also clears the entry, so that no host object stays reachable through it.
Register *k* of a kind holds the *k*-th scalar of that kind after the first scalar; a reference read is followed by
a `checkcast` to the slot's class. Generated code never touches the arrays: the index is a constant operand of an
accessor call (`RegisterEmitter`). Script functions, methods, operators, the initialiser functions `$init$name` of
compound module variables, the support methods that return compound values (`VectorMath.normalized2/3/4`,
`Numbers.parseI32` and `parseF32`, which take the registers as their first argument) and M6's function values use
them. Nothing on the Java side does: Java methods and host functions return records, which generated code takes apart
itself, and the host reaches compound results only through generated bridges (5.16). So no adapter shared by several
VMs, such as an engine host function's `ConstantCallSite`, ever touches a register.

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

**Traps between a write and a read.** No instruction there can throw, except the JVM's own errors: until M8, a
`StackOverflowError` is the call-depth mechanism (5.6), and it can strike inside an accessor call, after some
`setReference` calls and before the caller's `takeReference` calls. So every host entry clears the reference
registers (`ReturnRegisters.clearReferences()`, runtime code never called from generated code and not on the
allowlist) whenever a throwable leaves it, and after any trap no host object is reachable through the registers.

**A rule for later milestones.** The invariant holds only while nothing runs on a script-to-script return path. No
method-handle combinator, instrumentation or call-site wrapper (M6's cross-module `MutableCallSite`s, M8's metering,
M9's per-module timing and breakpoints) may run code that can reach host or script code after a compound-returning
target returns and before the caller's register reads. Such work wraps the call from the caller's side, around the
call and its register reads together, or runs before the call. M6's cross-module call sites target the methods
themselves, never wrapped; M8 emits its metering inline in the caller; M10 returns a compound result of a call that
may suspend through the coroutine's frame object, since other code runs before the caller resumes.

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
### 4.2 Structure-of-arrays storage *(M5)*

An `Array<S>` or `List<S>` of a struct `S` is a runtime collection object with one primitive array per scalar leaf
(columns), a length and, for lists, a capacity; nested structs flatten into their parent's columns; reference fields
get an `Object[]` column. A sum type in a collection is a tag column (`int[]`, or `byte[]` when there are at most 256
variants) plus the union columns. Element *i* is the *i*-th entry of each column. Generated code reads the columns
into locals once per loop and iterates with a plain `for (int i = 0; i < length; i++)` so that the JIT removes bounds
checks and can vectorise simple bodies. Operations that need the element layout (`removeWhere`, struct map keys and
values, sorting) are generated by the compiler for each layout rather than written once in Java over boxed elements,
and their function arguments are inlined (5.12).

Collections of non-struct types (`List<string>`, `List<Enemy>`) are plain arrays of their JVM type (`int[]`,
`float[]`, `Object[]`): the struct lowering is applied only where it pays.

**Value semantics of collections** ([language 9.4](../language/09-collections.md)) are implemented by copy-on-write with a **share count** on each
collection. Storing a collection into a second place (a variable, a field, another collection, a lambda capture)
increments the count. Passing it as an argument does not, except when the argument is read from a place the callee could
reach and modify (a module variable or global, or a field or element of one): then the count is raised for the duration
of the call, so that a modification through that place during the call copies first and the parameter keeps its value. A
mutating operation through a place whose collection has a share count above one first copies the storage, gives the
place the copy (count one) and decrements the original's count. Copying storage that holds collections (a list of lists)
raises the share count of each inner collection, so that inner collections are copied lazily too. Storing a collection
that a `for var` loop is iterating (iteration count above zero, 4.3) copies it eagerly, because the loop writes to the
columns it loaded before iterating. The JVM has no destructors, so a count is never decremented when a place dies: a
collection may be copied once unnecessarily, never incorrectly, and a collection held and mutated in one place (a module
variable updated every frame) is never copied. The count check is one field read per mutating operation; `for var` loops
check once before iterating.

**Host-owned arrays:** the engine builder accepts a host-supplied column provider for a struct type (the host's
arrays plus a length supplier), bound to a global name. Scripts read and write elements in place through the binding,
which cannot be assigned; copying it into a script variable copies the elements into a script-owned array eagerly.
Host-owned arrays are not saved unless the host opts in (M7).

**Off-heap storage** through the foreign memory API is not used; primitive arrays vectorise better and are simpler. M5
measures the update loop and revisits only if the numbers call for it.

### 4.3 Element access and staleness *(M5)*

There are no element handles that outlive a statement: `list[i]` is re-evaluated at every use and `for var` aliases
the current element only inside the loop body, during which the list's length cannot change. When the list is named
directly in the body, a length-changing call is a compile error. Otherwise, the loop increments an **iteration count**
on the list before the first iteration and decrements it after the last (also when leaving by `break` or `return`),
and every length-changing operation traps (`collection modified during iteration`) if the count is non-zero, before
changing anything. A trap ends the whole call, so a count left non-zero by a trap is reset by the VM when the call
unwinds (the VM keeps the lists whose count it raised in the current call). This makes stale handles impossible by
construction rather than by generation checks.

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
