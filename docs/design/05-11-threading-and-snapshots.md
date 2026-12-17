### 5.11 Threading, snapshots and installation *(M2, M4, M5, M6)*

A VM is confined to one thread at a time, and does not check which. The engine is thread-safe: `Engine.compile` and
`Engine.compileSnippet` run on any thread, and *(M6)* `Engine.compileAll`, concurrently with each other and with the
VMs, against a **definitions snapshot** (`VmDefinitions`, from `vm.definitions()`). The compiler is stateless apart from
each compilation's own objects; the engine's snippet cache is the one shared mutable structure, and it synchronises.

**Snapshots.** The VM's `DefinitionTable` maps each path to its immutable record, in definition order (5.9), and counts
the definitions under each namespace. It is an insertion-ordered map that the VM copies on the first change after a
snapshot was taken (copy-on-write); a snapshot is a view of the current maps. So a snapshot is taken in constant time,
holds only immutable records (safe to hand to another thread), and pins no cell or host implementation however long
it is kept. A VM's table starts by sharing the engine's maps, never copying its records. Only `vm.definitions()` takes
a snapshot: `vm.load` and the snippet methods of `Vm` compile on the VM's thread, synchronously, against the live
definitions, which cannot change during a compilation since the compiler calls no host code. A snapshot of another
engine's VM is rejected (`IllegalArgumentException`): the engine's own definitions are not recorded as dependencies,
so they would be folded or linked into code meant for another engine.

*(M4)* Engine struct types are immutable inputs of every snapshot: the engine's `StructRecords` belongs to its
`JavaClasses` (5.16), which every snapshot reaches through the global scope, so a compilation on any thread sees the
same struct symbols, layouts and primary records; layouts are computed per compilation from declaration order, so the
same source gives the same bytes. A struct global's definition record carries its record class in its signature, and
its cells and bridge unit, like every cell, stay with the VM. Each VM has its own return registers (4.1), used only on
its thread: compiled code reaches them through a linkage entry resolved at installation, so a unit installed into two
VMs uses each VM's registers.
*(M5)* Collections change nothing in background compilation: shapes and helpers are computed per compilation from
declaration order, so the same source gives the same bytes, and host arrays are engine definitions, the same in every
snapshot. Storages, the pin stack and host arrays' bindings are VM state, used only on the VM's thread. Every
`HostArray` method runs on that thread too, between calls or from a host function a script calls (5.17), and the
host's arrays are read and written by scripts in place: a host that binds the same arrays in two VMs used on two
threads makes its own data race.
*(M6)* A snapshot also holds the interfaces of the installed modules, with their fingerprints (5.8), the publications
and their owners, and the replacement permissions, all immutable records, so a module importing another compiles on
any thread. Function values, slots, the arena, converters, proxies and event registries are VM state, used only on
the VM's thread; adapter units and the event bridge unit are the engine's, generated under its lock or when it is
built.
*(after M10)* A batch compiled on any thread (`compileAll`, `compileReload`) is ordered by its imports and module
names alone (5.8), so the same sources against the same snapshot give the same modules in the same order with the same
class bytes, whatever the order of the list or of the folder listing `Source.allIn` sorted; `ModuleFoldersTest` checks
the classes, the handlers' order and the saved bytes over shuffled lists. `Source.allIn` reads the files on the calling
thread, before any VM is involved.


**Installation.** `vm.install(compiledModule)` validates before changing anything: the module was compiled by this VM's
engine (`IllegalArgumentException`), no module of its name is installed or installing (`IllegalStateException`), and
every dependency's path has a current definition with the same signature; otherwise a `DefinitionsChangedException` (an
`IllegalStateException`) names the first changed definition, in dependency order (`global 'gold' changed from 'i32' to
'f32' since the module was compiled`), so that the host compiles again against a new snapshot. Definitions added since
the snapshot do not matter, since no dependency is negative (5.1). *(M6)* It also checks the interface fingerprints of
what the module uses of other modules and of the publications it uses, and that the paths it publishes are still free or
permitted to it (5.8), each failure a `DefinitionsChangedException`. Snippets compiled off-thread are validated the same
way by `vm.snippet(compiledSnippet, ...)`. Then installation (`VmRuntime`):

1. creates the module's cells, resolves its linkage list, defines its class in a new unit loader, and creates the call
   sites of its exported functions; this runs no script or host code and changes no VM state, so if it fails (a JVM
   error such as a `StackOverflowError` when `vm.load` is called from a host function deep in a recursion), nothing
   needs undoing;
2. **reserves** the module's name: the module is *installing*, and the name counts as taken;
3. **registers** the module as a dependant of each definition it depends on, so that an incompatible redefinition of
   one of them is rejected from now on (5.9), and *(M6)* reserves the paths it publishes (5.8);
4. runs its initialiser through a host entry (5.6);
5. *(M6)* registers its declared handlers in their events' registries, in declaration order (5.12);
6. marks the module *installed*: its functions are now callable from the host; *(M6)* then publishes its global
   definitions, and last adds its interface to the definitions, so that importers compile against it only once it is
   installed and a failed installation never leaves its interface behind.

Steps 2 to 6 run under a `try`/`finally` that undoes the reservation and the registrations on every abnormal exit
from them, a trap or any other throwable, so the *installing* state never outlives the call. *(M6)* The undoing also
cancels the installation's subscriptions and every registry entry whose value's slot is its own, retires its function
slots, releases the counted references its cells hold (left to the next recount when the counts are dirty) and frees
its reserved paths, in that order, the slots before the name, so that no installation of the same name exists while
a value of this one still reaches its code (5.2). The installation's number, which owns the subscriptions its code
makes, is taken before its linkage is resolved. The reservation and
the registration matter because the initialiser may call host functions, which may load modules or define globals: a
nested load of the same name is rejected, and so is a nested incompatible redefinition of a global the module uses.
