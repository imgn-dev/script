| module method `module, method, descriptor` (M9) | the `MutableCallSite` the module's current installation keeps for that method, exported or private, created on first use over a private lookup in its class, which disabling the module retargets (5.18.4) | calls of a module's functions, methods and operators from a console line in its scope |
; *(M9)* reads and writes of a console line, private variables included, in its module's scope (5.18.4)### 5.2 How generated code reaches VM state *(M0, M2, M3, M4, M5, M6, M7, M9)*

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
| host function `path: signature`         | the function's call site: the VM's `MutableCallSite`, or the engine's `ConstantCallSite` (5.5); *(M6)* for a path a module published, the VM's call site whose target is that module's script call site, so that a replacement retargets it (5.8) | calls |
| exception mapping `class, member, descriptor` (M3) | the engine's `ExceptionMapping` for that member, shared by its VMs (immutable) | calls with mapped exceptions (3.5) |
| pin stack (M5)                          | the VM's `PinStack` (4.3)                                 | loops and protections |
| collection shape `descriptor` (M5)      | a `ColumnShape` built for this installation (4.2)        | literals and `filled` |
| empty collection `descriptor` (M5)      | this installation's immortal empty storage of that shape (4.3) | `[]` and `[:]` |
| host array `name: signature` (M5)       | the VM's storage of that engine host array (5.17)         | element access, loops |
| script call site `module, method, descriptor` (M6) | the `MutableCallSite` of an exported function, method or operator of that module's current installation, whose target is the method itself (5.5) | calls of another module's functions |
| imported variable `module, name: type` (M6) | the cell of that variable in that module's current installation, or of a published variable's owner (5.8); one per scalar of a compound variable; *(M9)* also a console line's private variables in its module's scope (5.18.4) | reads; *(M9)* writes of a console line |
| module method `module, method, descriptor` (M9) | the `MutableCallSite` the module's current installation keeps for that method, exported or private, created on first use over a private lookup in its class, which disabling the module retargets (5.18.4) | calls of a module's functions, methods and operators from a console line in its scope |
| function constant `module, function` (M6) | the immortal value of a named function, one per function per installation of its module (5.12) | a named function used as a value |
| published function value `path: signature` (M6) | the VM's immortal value of the path, whose target is the dynamic invoker of the path's call site (5.8) | a published function used as a value |
| lambda constant `identity` (M6)         | the immortal value of a lambda that captures nothing, one per installation | a lambda without captures |
| function slot `identity, captures` (M6) | the slot of a capturing lambda, one per installation, from which its values are created (5.12) | a capturing lambda |
| declared handler `identity, event` (M6) | the immortal value of an `on` handler, which installation registers once the initialiser returns (5.12) | never loaded by code |
| event `path: signature` (M6)            | the VM's call site of the event, whose target dispatches to its handlers (5.12) | `events.e.raise(...)` |
| event subscriber `path` (M6)            | the VM's registry of the event with this installation as owner of what it subscribes (5.12) | `events.e.subscribe(f)` |
| Java adapter `interface` (M6)           | the VM's converter of function values to that declared functional interface (5.12) | a function passed to Java |

An exception-mapping entry is keyed by the declared class the member is **seen through** (the receiver's class; the
declaring class for statics and constructors), since the mappings of a member seen through a class add up those of
the classes declaring it (5.15), and by the member's name and erased descriptor. Its constant is named
`Class$member` after that class's script name (`new` for constructors), with `$n`, the overload's index in
descriptor order, only when the overloads of that name differ in their mappings.

The return registers are an entry of their own rather than part of the services object, so a unit that prints needs no
registers and the reverse. A compound module variable is one scalar module variable per scalar of its layout, named
`name$path` (`player$position$x`), each linked by its own entry; a struct global is one cell per scalar too, and a unit
links only the cells of the scalars it reads or writes. *(M6)* A unit links what it uses of another module by the
module's name, resolved against that module's current installation, which the interface fingerprints checked before
resolution (5.8); so the bytes name no installation, and a module compiled against one installation links to another
with the same interface. *(M8)* A metered unit also links the VM's `Meter` as a linkage entry (5.7). *(M5)* A unit lists each shape and empty
storage it uses once, by its shape descriptor (4.2), so the same source gives the same bytes; `VmRuntime` builds one
`ColumnShape` per descriptor per installation, which the installation's empty storages share. Structurally equal shapes
are interchangeable, and storages never compare shapes. A host array's entry is the VM's storage itself, which is never
replaced, so it needs no cell, and a module's loops read the host's current arrays and length at each start.

Generated code loads a linkage object with an `ldc` of a **dynamic constant** whose bootstrap, `Linkage.entry(Lookup,
String, Class, int)` in the runtime support library, returns entry *n* of the linkage table of the calling class's
loader, typed as the cell's class. The JIT treats a resolved dynamic constant as a true constant, so reading a module
variable compiles to a field load from a constant object: no indirection through the VM, no boxing. Host function calls
are `invokedynamic` instructions whose bootstrap, `Linkage.callSite(Lookup, String, MethodType, int)`, returns the entry
itself, a call site of the call's exact type. This is the same mechanism as `MethodHandles.classDataAt` for hidden
classes, applied to ordinary classes (see 5.3 for why they are not hidden). Because entries are resolved at install, the
class bytes themselves contain no VM-specific index, so one compiled unit can be installed into several VMs (5.1).
*(M7)* The JVM resolves a class's constant once, at its first use; during phase 3 of a restore or a reload, the loader
refuses the cell of a variable whose initialiser has not run ([5.13.9](05-13-serialization-and-hot-reload.md)), at no
cost to resolved constants.

**Cells.** Each variable is stored in a **cell**, a small final class of the runtime support package with one private
field of the variable's JVM type and `get()` and `set(...)` methods, which the JIT inlines (public mutable fields would
break the parent's Checkstyle rules): `I32Cell`, `F32Cell`, `BoolCell` and `StringCell` (typed `String`, so a read needs
no `checkcast` and `Object` stays out of the allowlisted descriptors). Variables of Java class, nullable and opaque
types, `string?` included, use a `ReferenceCell` (M3) holding an `Object` (`get()Object`, `set(Object)V`), whose reads
are followed by a `checkcast` to the variable's class (none for `Object`); *(M5)* a collection scalar of a module
variable is one too, read with a `checkcast` to its storage class, and *(M6)* so are a function scalar and a
`Subscription`, with a `checkcast` to `FunctionValue` or `Subscription`. *(M4)* Each
scalar of a compound variable has the cell of its scalar's type: `I32Cell` for an `i32` field, a tag and an `int` pool
slot, `BoolCell` for a `bool` field, `F32Cell` for an `f32` field and a `float` pool slot, `StringCell` for a non-null
`string` field, and `ReferenceCell` for every other reference slot, those of sum types included, since they hold `null`
when unused. Writing is a single field store, watched or not: watches compare values at the end of each outermost host
operation instead (5.18.2). Cell types are fixed per variable type, so a cell can be handed to a new class version
on hot reload and to snippets compiled later: **the cell is the identity of a variable's storage in the VM**,
independent of the code that uses it. A module's cells belong to one installation in one VM: a module installed in two
VMs has two sets of cells. A redefinition of a global variable with another type is rejected while an installed module
uses it, because its classes hold the old cell (5.9). Cells of `i32`, `f32`, `bool` and `string` start with a neutral
value (`0`, `0.0`, `false`, `""`); a `ReferenceCell` starts `null`. No script can observe a cell before its initialiser
ran, by two rules: the compile-time initialisation check ([language 2](../language/02-source-files-and-modules.md)), and
**all-or-nothing installation** (5.11): a module's functions become reachable (`vm.function`, `vm.call`, imports and
its declared handlers) only when its installation, initialiser included, completes. If the initialiser traps, the
module is not installed: its cells are released, and the VM is as before except for effects on other state made
through global variables, host functions, raised events and *(M6)* function values the initialiser gave away, which a
trap never undoes. *(M6)* Those values can outlive the installation in a Java proxy, another module's cell or an
event's subscriptions; the installation's slots are then **retired**, so that each later call through such a value
traps with `function unavailable` naming the module (5.6), its subscriptions are cancelled, and the paths it reserved
are freed (5.8, 5.12; M10 adds the coroutines it started).

*(M7)* **Cells across a reload.** A reload (5.13.10) keeps the cells of every variable whose name and deep layout
fingerprint are unchanged, so importers, snippets and `GlobalVariable` handles stay linked to them; a variable whose
layout changed gets new cells, and the modules that read it must be reloaded with it. Every module's cells take the
values of the in-memory round trip in the reload's switch phase, after the **journal** recorded their old values; a
rollback writes those back, so the old code runs on the old state. A restore writes the saved values into new cells
before any initialiser runs, so the only initialisers that run are those of variables new to the state or reset by
the migration (3.5).

**Counted objects and the arena** *(M6)*. A function value is VM data like a storage: an instance of the final support
class `FunctionValue`, counted (4.3), holding its slot and its captures in arrays of its own; the slot, `FunctionSlot`,
one per function identity per installation, holds the target method handle and the layout of the captures. Neither
refers to a generated class but through the slot's target, so stored values never keep a unit's classes reachable once
its slots are retired (5.3). A value **scoped** to one call (F11) is an object of the VM's **arena**, a pool of reusable
`FunctionValue`s kept with the pin stack: `PinStack.pushScoped(slot)` takes the next one, whose captures generated code
then writes, and the `unwindTo` that ends the call pops it, so a scoped lambda allocates nothing once the arena has
grown to its deepest use. Engines built with the borrow checker create each VM's arena in a checking mode that takes a
fresh object per push and poisons it at its pop, so that any use after the pop fails at once (6).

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
