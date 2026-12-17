### 5.17 Host arrays *(M5, M7)*

A **host array** lets scripts work in place on data the host keeps in its own primitive arrays, one array per scalar
of the element type, with no copy on either side ([language 10](../language/10-java-integration.md),
[11.1](../language/11-scopes-snippets-and-modules.md)). To scripts it is an `Array<T>` global whose elements are places
and whose length the host sets.

```java
Engine engine = Engine.builder()
        .declareStruct(Vector.class)
        .declareStruct(Particle.class)            // Particle(Vector position, Vector velocity, boolean alive)
        .declareHostArray("particles", ScriptType.of(Particle.class))
        .build();
Vm vm = engine.newVm(printSink);
HostArray particles = vm.hostArray("particles");
particles.columns();                              // position.x float[], position.y float[], ..., alive boolean[]
particles.bind(count, xs, ys, vxs, vys, alive);   // the host's arrays, in column order
particles.setLength(count + 1);                   // after the host filled one more entry of every array
```

**Declaring.** `Engine.Builder.declareHostArray(name, elementType)` declares an engine definition at the path `name`,
checked as every engine definition is (`GlobalPaths.validate`, unique, a VM cannot define it again: 5.9). The element
type is `I32`, `I64`, `F32`, `BOOL` or `ScriptType.of(R)` for a record `R` declared or mapped as a struct (5.16);
anything else is refused at once (`HostArrays.checkDeclaredType`). A record's components are checked at `build()`, when
the struct table exists (`HostArrays.signatureOf`, a pending signature of `EngineDefinitions` as a host function's is):
at any depth, each is `int`, `long`, `float`, `boolean` or a struct of the same kind with at least one field; a
`String`, a class, an `Option` (a nullable record component) or a struct without fields is refused with an
`IllegalArgumentException` naming the component's path. A record component's nullness is decided as for every record
(5.16), so outside a null-marked scope a component of a record type is nullable, and refused, unless it carries
`@NonNull` (the benchmarks' `Swarming` does, 1.4). The refusal is what keeps host data valid without checks: every value
of an `int[]`, `long[]`, `float[]` or `boolean[]` entry is a valid `i32`, `i64`, `f32` (NaN included) or `bool`, while a
tag or a pool slot would need a check at every read of every array. The definition's signature is
`Signature.HostArraySignature(name, element type, record class)`; it is never redefined or retired, so compiled code
depends on it as on any engine definition.

**Columns.** `HostArray.columns()` lists `HostColumn(name, arrayClass)` records in the order of the element type's
column layout (4.2): the scalar paths with `.` for `$` (`position.x`, `alive`), or `value` for a scalar element type;
the classes are `int[].class`, `long[].class` (4.2), `float[].class` and `boolean[].class`. The storage's shape
descriptor (`HostArrays.layoutOf`) is the layout's, so a host array's storage is an ordinary `ColumnStorage` to
generated code, the audit's provenance analysis (5.4) and every helper.

**Binding.** Each VM creates, at its creation, one `HostArrayBinding` per declared host array (`HostArrayBindings`,
runtime code, not on the allowlist), with a storage of length 0 and empty columns
(`ColumnStorage.createHostArray`): held once by the VM and pinned once for good. `HostArray.bind(length, arrays...)`
checks, before it changes anything, with an `IllegalArgumentException` naming the column: one array per column, none
`null`, each of exactly the column's class, none given twice, none bound to another host array of the same VM, and
`0 <= length <=` every array's length; `setLength` checks the last against the bound arrays. Both throw
`IllegalStateException` while a script loop pins the storage beyond its permanent pin or a loan holds it, which can
happen only from a host function a script calls. Then `ColumnStorage.bindHost` makes the host's arrays the columns
(`Columns.wrap`, no copy) and the length both the length and the capacity: a host array has no capacity of its own,
so a copy has exactly its length. `HostArray.bind` clones its varargs array, so the host cannot swap a column after
the checks.

**In scripts.** The name binds to `BoundExpression.HostArrayRead`, whose type is `Array<T>`; a place rooted at it has
the root `FieldPlace.PlaceRoot.HostArrayRoot`. Assigning it, with `=` or a compound assignment, is E0286. Since the
storage is always pinned (4.3), the ordinary rules give every behaviour of the design: storing it anywhere copies it,
passing it lends it, a loop without `var` whose body has effects lends it, and a `for var` pins it once more.
The VM's holder is the only one a pinned storage ever has, so a place through a host array never detaches: its
resolution calls `ColumnStorage.checkNotLent` (on the allowlist) where other roots call `isShared` and `detach`, and
traps with `collection is borrowed` during a loan, as the detach would. The host's writes are not script changes:
they advance no borrow-check version, and every reader sees each entry as the host left it when it reads it.

**Linkage.** A unit reads a host array through the linkage request `LinkageRequest.HostArray(name, signature)`,
which `VmRuntime` resolves to the VM's storage itself: a storage is never replaced, only its columns and length, so
a module's loops read the host's current arrays and length at each loop start, and two VMs of one engine link the
same compiled unit to their own storages. A module installed from a definitions snapshot compiled on another thread
links the same way.

**Counts.** The VM's recount and the test oracle (`VmCounts`, `VmInvariants`) take each host array's storage as a
root (`VmCounts.Root` with one permanent pin), so it counts one holder and one pin after every host call, and the
pins of a loop over it add to that one in the middle of a call.

**Threading.** Every `HostArray` method runs on the VM's thread, as every `Vm` method does. The arrays stay the
host's: it reads and writes them whenever it runs on that thread, between calls or from a host function, whose
writes the script then sees. A host that binds the same arrays in two VMs on two threads makes its own data race. A
host array holds no generated class, so it never keeps a unit from unloading.

**Saves (M7).** A host array's contents are the host's and are not saved, unless the engine opts it in with
`Engine.Builder.saveHostArray(name)` (5.13.7, K8). A save then writes the array's length and each column by name
(`position.x`), with its kind and its `length` entries, a `long[]` column as `TYPE_I64`. A restore needs the restoring
VM's host array bound to arrays at least as long as the saved length, which the host binds before `restore`; phase 2
copies the saved columns into them and sets the length. A saved `int[]` column restores into a current `long[]` column
of the same name, each value widened, as a saved `i32` widens to an `i64` everywhere else (5.13); any other saved column
whose kind changed, a saved column the current element type lacks, a saved array the engine no longer declares or opts
in, and arrays too short are a `HostArrayMismatch`, which the migration may `drop`; a current column the save lacks
keeps what the host bound. A restore that fails after phase 2 leaves the host's arrays overwritten. A reload does not
touch host arrays. While a save, restore or reload matches state to code, `bind`, `setLength` and `length` throw
`IllegalStateException`, and while a restore or reload runs initialisers, `bind` and `setLength` do.
