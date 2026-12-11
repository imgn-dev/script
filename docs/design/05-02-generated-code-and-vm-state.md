### 5.2 How generated code reaches VM state *(M0, M2, M3, M4, M5)*

State lives in VM-owned objects, never in static fields or instances of generated classes. Each compiled unit (a
module version or a snippet) carries a **symbolic linkage list**: what it needs from the VM, by name and type.
Installing the unit resolves that list against the VM into the unit's **linkage table** of VM-owned objects, held by
the unit's class loader (5.3). Entries are numbered in the order of their first use in the unit's code, so the same
source gives the same bytes. The kinds (`internal.compiler.LinkageRequest`):

| Linkage entry                           | Resolved at installation to                              | Used by              |
|-----------------------------------------|----------------------------------------------------------|----------------------|
| VM services                             | the VM's `VmServices` (only if the unit prints)          | `print`              |
| random generator                        | the VM's `DeterministicRandom` (5.14)                    | `random.*`           |
| return registers (M4)                   | the VM's `ReturnRegisters` (only if the unit transfers a scalar through them, 4.1) | compound returns |
| module variable `name: type`            | a new cell, created for this installation of the module; one per scalar of a compound variable (M4) | reads and writes |
| global variable `path: signature`       | the VM's cell for that global                            | reads and writes     |
| global scalar `path: signature, index` (M4) | the VM's cell of one scalar of a struct global (5.16) | reads and writes     |
| host function `path: signature`         | the function's call site: the VM's `MutableCallSite`, or the engine's `ConstantCallSite` (5.5) | calls |
| exception mapping `class, member, descriptor` (M3) | the engine's `ExceptionMapping` for that member, shared by its VMs (immutable) | calls with mapped exceptions (3.5) |
| pin stack (M5)                          | the VM's `PinStack` (4.3)                                 | loops and protections |
| collection shape `descriptor` (M5)      | a `ColumnShape` built for this installation (4.2)        | literals and `filled` |
| empty collection `descriptor` (M5)      | this installation's immortal empty storage of that shape (4.3) | `[]` and `[:]` |
| host array `name: signature` (M5)       | the VM's storage of that engine host array (5.17)         | element access, loops |

An exception-mapping entry is keyed by the declared class the member is **seen through** (the receiver's class; the
declaring class for statics and constructors), since the mappings of a member seen through a class add up those of
the classes declaring it (5.15), and by the member's name and erased descriptor. Its constant is named
`Class$member` after that class's script name (`new` for constructors), with `$n`, the overload's index in
descriptor order, only when the overloads of that name differ in their mappings.

The return registers are an entry of their own rather than part of the services object, so a unit that prints needs no
registers and the reverse. A compound module variable is one scalar module variable per scalar of its layout, named
`name$path` (`player$position$x`), each linked by its own entry; a struct global is one cell per scalar too, and a unit
links only the cells of the scalars it reads or writes. Later milestones add call sites for cross-module calls and other
units' cells (M6), and the limit counters of the services object (M8). *(M5)* A unit lists each shape and empty storage
it uses once, by its shape descriptor (4.2), so the same source gives the same bytes; `VmRuntime` builds one
`ColumnShape` per descriptor per installation, which the installation's empty storages share. Structurally equal shapes
are interchangeable, and storages never compare shapes. A host array's entry is the VM's storage itself, which is never
replaced, so it needs no cell, and a module's loops read the host's current arrays and length at each start.

Generated code loads a linkage object with an `ldc` of a **dynamic constant** whose bootstrap,
`Linkage.entry(Lookup, String, Class, int)` in the runtime support library, returns entry *n* of the linkage table of
the calling class's loader, typed as the cell's class. The JIT treats a resolved dynamic constant as a true constant,
so reading a module variable compiles to a field load from a constant object: no indirection through the VM, no
boxing. Host function calls are `invokedynamic` instructions whose bootstrap, `Linkage.callSite(Lookup, String,
MethodType, int)`, returns the entry itself, a call site of the call's exact type. This is the same mechanism as
`MethodHandles.classDataAt` for hidden classes, applied to ordinary classes (see 5.3 for why they are not hidden).
Because entries are resolved at install, the class bytes themselves contain no VM-specific index, so one compiled unit
can be installed into several VMs (5.1).

**Cells.** Each variable is stored in a **cell**, a small final class of the runtime support package with one private
field of the variable's JVM type and `get()` and `set(...)` methods, which the JIT inlines (public mutable fields would
break the parent's Checkstyle rules): `I32Cell`, `F32Cell`, `BoolCell` and `StringCell` (typed `String`, so a read needs
no `checkcast` and `Object` stays out of the allowlisted descriptors). Variables of Java class, nullable and opaque
types, `string?` included, use a `ReferenceCell` (M3) holding an `Object` (`get()Object`, `set(Object)V`), whose reads
are followed by a `checkcast` to the variable's class (none for `Object`); *(M5)* a collection scalar of a module
variable is one too, read with a `checkcast` to its storage class, and M6 will use it for function values. *(M4)* Each
scalar of a compound variable has the cell of its scalar's type: `I32Cell` for an `i32` field, a tag and an `int` pool
slot, `BoolCell` for a `bool` field, `F32Cell` for an `f32` field and a `float` pool slot, `StringCell` for a non-null
`string` field, and `ReferenceCell` for every other reference slot, those of sum types included, since they hold `null`
when unused. Writing is a single field store; for watched values (M9), it may go through a call site that can be
switched to a notifying setter. Cell types are fixed per variable type, so a cell can be handed to a new class version
on hot reload (M7) and to snippets compiled later: **the cell is the identity of a variable's storage in the VM**,
independent of the code that uses it. A module's cells belong to one installation in one VM: a module installed in two
VMs has two sets of cells. A redefinition of a global variable with another type is rejected while an installed module
uses it, because its classes hold the old cell (5.9). Cells of `i32`, `f32`, `bool` and `string` start with a neutral
value (`0`, `0.0`, `false`, `""`); a `ReferenceCell` starts `null`. No script can observe a cell before its initialiser
ran, by two rules: the compile-time initialisation check ([language 2](../language/02-source-files-and-modules.md)), and
**all-or-nothing installation** (5.11): a module's functions become reachable (`vm.function`, `vm.call`, later call
sites and function values) only when its installation, initialiser included, completes. If the initialiser traps, the
module is not installed: its cells and registrations (later subscriptions and coroutines it started) are dropped, and
the VM is as before except for effects on other state made through global variables and host functions, which a trap
never undoes.

**Cost of cells with several variables (M4).** All cells of one class share one field, so when a loop updates several
module variables, C2 cannot prove that a store into one cell leaves another's value unchanged: at every step it stores
each value and loads it again from memory, where Java's distinct `static` fields stay in registers. One variable alone
is not affected, since C2 keeps its cell's field in a register across the loop (M2's `StateAccessBenchmark`). Measured
by `ModuleVariableBenchmark` (milestone 4 benchmarks): `position += velocity` for 1000 steps on two `vec3` module
variables, six `F32Cell`s, takes 1286.2 ± 14.4 ns against 915.8 ± 12.8 ns on six `static float` fields in Java, a ratio
of 1.37 under the noise rule; the same loop on six `f32` module variables takes the same time, and so does Java on six
objects of a one-`float` cell class held in `static final` fields, as the generated code holds its cells: 1290.5 ± 26.8
ns in the same JMH run, a ratio of 0.97. It allocates nothing, and runs 3.0 times as fast as Java on two `static Vec3`
fields, which allocate a record per step. This is a known cost of module-variable storage, not of structs: the
benchmark misses its threshold of 1.10 against the `static float` fields, which milestone 4's implementation review
recorded as a documented exception.