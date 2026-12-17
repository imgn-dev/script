### 5.13 Serialization and hot reload *(M7, M8, M9, M10)*

A VM's state outlives the VM and its code. `vm.save()` writes it in a binary format of the project's own,
deterministic, compact, versioned and safe to read from an untrusted source; `vm.restore` puts it into a new VM with
the modules the host compiled for it, matching the saved state to the current code through a host migration hook;
and `vm.reload` replaces modules of a live VM by new versions, carrying the state across through the same decoder and
matcher a restore uses. Objects of declared Java classes are saved through codecs the host registers on the engine.

This chapter describes the code as built. The rules carry the ids that milestone 7's design gave them (FMT format, D
determinism, SP save points, W writing, V validation, B binding, K codecs, X evolution, HR hot reload), which the
code's comments cite; the milestone's [design](../milestones/07-serialization-hot-reload/design.md),
[plan](../milestones/07-serialization-hot-reload/plan.md) and
[benchmarks](../milestones/07-serialization-hot-reload/benchmarks.md) give the reasons and the measurements.

| Question                  | Answer                                                                                     | Section  |
|---------------------------|--------------------------------------------------------------------------------------------|----------|
| How is code handled?      | Not saved. The host installs the current modules; the state is matched to them by name and type | 5.13.1 |
| What is saved?            | Observable script state only: cells, writable host variables of script-value types, storages, function values, subscriptions, the generator, opted-in host arrays | 5.13.2 |
| When can a VM be saved?   | Between calls only: no host entry of the VM running                                        | 5.13.2   |
| Format                    | Little-endian, sections in a fixed order, a self-describing schema with each type once, counted objects in post-order with typed backward references, values as recursive column sequences, a CRC32C trailer | 5.13.3 |
| Same state, same bytes    | A property of the writer; the reader validates what safety needs, not canonicity          | 5.13.3   |
| Hostile input             | Every count bounded by the bytes left before it allocates; allocation follows the data, never the type; references type-checked; no class named by the file is loaded; no recursion on data | 5.13.5 |
| Function values           | Bound by identity; the lambdas of one function bound as one assignment, by fingerprint first; unique substitutions accepted by default and reported | 5.13.6 |
| Java values               | A codec per class, registered on the engine by name, writing to `DataOutput`; each object written once | 5.13.7 |
| Schema evolution          | One matcher for restore and reload: additions take defaults, everything else asks the host's `Migration` | 5.13.8 |
| Restore                   | Into a fresh VM; mismatches reported before anything changes; a failure after that leaves the VM unusable | 5.13.9 |
| Hot reload                | An in-memory round trip of the script state through the format; kept objects decided by deep layout fingerprints; atomic, with a journal and a rollback | 5.13.10 |

#### 5.13.1 Code handling

- **C1. A save holds no code**: no source, no class bytes, no compiled artefact. `Vm.restore(save, modules,
  migration)` takes the modules the host compiled for the restoring VM (with `Engine.compileAll`, as for a fresh
  load), and binds the saved state to them through the matcher of 5.13.8.
- **C2. The host declares again everything that is not script state**: host functions, constants, read-only
  variables, host variables of Java types, replacement permissions, the event trap listener, the print sink and the
  arrays bound to host arrays.

A game is patched after saves exist, and the patched code must run on the old state; saved sources would bring old
code back to life and let a shared save inject code into the game (5.13.13). So:

- **Hot reload** is the same operation on a live VM, through the same decoder and matcher (5.13.10).
- **Snippets** are code: nothing of them is saved; a restored VM compiles them again on first use (5.10).
- **Modules whose installation failed** are not part of the VM. A function value of such a module that VM state
  still holds (its slot retired, 5.12) is saved as an **unavailable value**, which traps with `function unavailable`
  after a restore, even when a module of that name is installed later.
- **Installation order.** A restore installs the module list it takes in the list's order, a dependency order as
  `compileAll` returns it. Saved modules keep their saved **positions** (which order event handlers, 5.12); a module
  not in the save comes after every saved one, in list order (5.13.9), which `compileAll` fixes by imports and module
  names, not by the order of its own list.
- **Publications and replacements** (`export global`, `permitReplacement`) come from the current code and the host's
  permissions, as for any installation; ownership of global paths comes with the modules (5.8). A module the save
  lists replaces what its code replaces without the restoring VM's permission, which the saved VM gave and which the
  host cannot give again for a path a module of the list publishes; a module new to the save needs it. A published
  variable is a module variable, saved with its module.
- **Module initialisers do not run again** on restore or reload. Only the initialisers of variables that are new to
  the state, or that a resolution resets, run (`$init$name`, 3.5), in declaration order; a module new to the state
  runs its whole initialiser ([language 2](../language/02-source-files-and-modules.md)). `let` and `var` module
  variables are state; `const` declarations are code, and show the current code's values.

#### 5.13.2 What is saved, and when

| VM state                                               | In the save                                                   |
|--------------------------------------------------------|---------------------------------------------------------------|
| installed modules (names, positions) and their variables, published ones included | each cell's value, by declared type |
| writable host variables of **script-value types** (`i32`, `i64`, `f32`, `bool`, `string`, their nullable forms, record-mapped structs without Java-typed fields) | path, type, value |
| writable host variables of declared Java types, or of structs with Java-typed fields | path and type only: **bindings**; the host's current value stays, name and type are checked |
| host read-only variables, constants, host functions, permissions, trap listener, print sink | no: host bindings and configuration, declared again by the host (C2) |
| engine definitions, declared classes, events, structs  | no: engine configuration; events and types appear in the schema by name |
| storages, function values and subscriptions reachable from the roots | each once: identities and captures for function values, subscriptions in dispatch order |
| declared handlers                                      | no: code, registered from the current code ([language 12](../language/12-events.md)) |
| the random generator; opted-in host arrays             | yes, the generator if the engine has it (5.14); other host arrays are the host's |
| Java objects in VM state                               | through codecs (5.13.7)                                       |
| the counters of counted objects                        | no: recomputed by the recount; a storage's immortal flag is saved, a function value's derived |
| storage capacities, removed map entries                | no: not observable (D4)                                       |
| installation numbers, subscription sequence numbers    | no: renumbered from positions and order (D3)                  |
| snippet caches, units, call sites, slots; pin stack, arena, registers | no: code and linkage, rebuilt by installation; empty between calls (SP2) |
| Java proxies of function values, frozen copies only Java holds | no: Java state; frozen copies VM state holds are saved  |

- **SP1.** `vm.save()` runs only **between calls**: when no host entry of the VM is running and no save, restore or
  reload is in progress. Otherwise it throws `IllegalStateException` (`a VM can be saved only between calls into
  it`): from a host function, a Java callback, a trap listener or a codec. A host that wants to save when a script asks
  records the request and saves after the call returns. Restore and reload run under the same condition (`a VM can be
  restored or reloaded only between calls into it`).
- **SP2.** Between calls the pin stack and the arena are empty, no loan exists, and the reference registers hold
  nothing reachable; save asserts the first two (`cannot save: the pin stack is not empty between calls: its depth is
  <n>`, `cannot save: the arena is not empty between calls: its top is <n>`), which only a runtime bug breaks. If the
  counts are dirty (4.3), save recounts first, as the next host entry would.
- **SP3.** While a save runs, and while a restore or reload matches the state to the code (phase 1), every method of
  `Vm` and `VmRandom`, the reads and writes of `GlobalVariable`, `bind`, `setLength` and `length` of `HostArray`, and
  every host entry (entry points, callbacks, snippet handles, raise proxies) throw `IllegalStateException` (`the VM
  cannot be used while it is saved, restored or reloaded`): codecs and the migration hook run then. The descriptive
  accessors of handles (`name`, `type`, `isReadOnly`, `elementType`, `columns`) read no VM state and stay usable. In
  the later phases the new initialisers run as ordinary host entries, so host functions they call may call, raise and
  read, but every method that changes modules, definitions or permissions (`load`, `loadAll`, `install`,
  `installReload`, `reload`, `restore`, the `define*` methods, `permitReplacement`, `HostArray.bind`, `setLength`)
  throws `IllegalStateException` (`the VM's modules and definitions cannot change during a restore or reload`), so
  that a reload's journal covers every change.

A running script's locals and pins live in JVM frames that cannot be captured, so saves are taken between calls;
coroutines (M10) are the language's way to suspend in the middle of logic, and their frames are VM data, saved in
`COROUTINES` (5.13.3).

**Saving chosen modules (after M10).** `vm.save(Set<String> moduleNames)` saves the state of the installed modules
named, each name checked (`IllegalArgumentException` for one not installed), with everything else a save holds: host
variables, host arrays, the generator, the clock. `SaveScope` decides what of the other modules is left out, by rules
that leave nothing to chance:

- **SM1. Their state is left out.** `MODULES` and `ROOTS` list the saved modules only, in position order; a registry
  list keeps the active subscriptions the saved modules own, in dispatch order; `COROUTINES` starts with the live
  coroutines the saved modules started, whatever module's coroutine function they run. A subscription or a live
  coroutine of a module left out that nothing saved holds is not written.
- **SM2. Their code is saved as code.** A function value of a function, lambda or handler of a module left out is its
  identity, as any function value (5.13.6), and a value of one of its types is written with the type's name: neither
  needs the module's state, so neither is dropped.
- **SM3. Their state held by saved state refuses the save.** A variable, element, field or capture of the saved state
  that holds an active subscription a module left out owns, or a live coroutine one started, and a saved coroutine
  that waits for such a coroutine, fail the save with an `IllegalStateException` naming the path (`cannot save:
  'game.held[0]' holds a subscription of module 'tools', whose state the save leaves out`) or the waiting coroutine. A
  cancelled subscription and an ended coroutine carry no owner or starting module in the file, so they are saved.
- **SM4. A module left out restores as a new module.** The file is an ordinary save, of the current format, of a VM
  whose state is the saved modules': the reader's rules are unchanged, and nothing in the file says modules were left
  out. A restore treats a module of its list that the save does not hold as new (5.13.9): it runs its top-level
  statements, comes after the saved modules in the dispatch order, and is the module the saved function values,
  types and coroutine functions of its name bind to, the matcher resolving a module the save does not list to the
  current module of that name.
- **SM5. Same bytes.** A save of the same modules of the same state gives the same bytes (D1), and a VM restored from
  it saves the same bytes of the same modules (`GoldenSaveTest`'s `subset` case, `SubsetSaveTest`).

#### 5.13.3 The binary format

```
file     = magic , version , section* , crc
magic    = 89 53 43 52 0D 0A 1A 0A          (8 bytes: 0x89 "SCR" CR LF SUB LF)
version  = u32                              (3; a reader reads 1 and 2 too)
section  = kind:u8 , length:varint , content[length]
crc      = u32                              (CRC32C of every byte before it)
```

- **FMT1.** Fixed-width numbers are **little-endian**: an `i32` or `u32` 4 bytes, an `i64` or a `u64` (fingerprints, the
  generator's state) 8 bytes, a byte 1. Counts, lengths, indices and references are unsigned LEB128 **varints** of at
  most 5 bytes, holding a value below 2^32; the writer uses the shortest form.
- **FMT2.** The magic's first byte is not ASCII and it holds CR LF, SUB and LF, so a text transfer that rewrites line
  ends, or a file mistaken for text, is detected at once.
- **FMT3.** The nine sections come in the order of the table, each exactly once; the trailer is the last 4 bytes.
  The CRC detects accidental damage with a clear message before any structural decoding; it is no protection against
  an edited file, which 5.13.5 handles.

| Kind | Section       | Content                                                                          |
|------|---------------|----------------------------------------------------------------------------------|
| 1    | `SCHEMA`      | types, functions, events, codec names and enum classes the data uses             |
| 2    | `MODULES`     | the installed modules in position order, each with its variables                 |
| 3    | `HOST`        | the writable host variables, sorted by path                                      |
| 4    | `JAVA`        | the Java object table: each object's codec and bytes, or enum constant           |
| 5    | `OBJECTS`     | counted objects and subscriptions, in post-order                                 |
| 6    | `ROOTS`       | module variable values, host variable values, registry lists                     |
| 7    | `GENERATOR`   | the random generator's state, empty if the engine has no built-in generator       |
| 8    | `HOST_ARRAYS` | the opted-in host arrays' contents                                               |
| 9    | `COROUTINES`  | the scheduler's clock, tick and (version 3) ticks per second, then the coroutine entries (version 2) |

**Leaves** (one value of a scalar type):

| Value                 | Encoding                                                                              |
|-----------------------|---------------------------------------------------------------------------------------|
| `i32`                 | 4 bytes                                                                               |
| `i64`                 | 8 bytes (version 3)                                                                   |
| `f32`                 | 4 bytes of `Float.floatToIntBits`: every NaN is `0x7FC00000` (5.14); `-0.0` kept      |
| `bool`, tag           | 1 byte: 0 or 1; the variant's index in the **saved** type                             |
| `string`              | a header varint `H`: if `H & 1` is 1, a new string of `H >>> 2` UTF-16 units follows, Latin-1 bytes if `H & 2` is 0, UTF-16LE units if it is 2; if `H & 1` is 0 and `H` is not 0, the string is the `(H / 2 - 1)`-th new string of the file |
| `string?`             | the same, `H = 0` standing for `null`; 0 is malformed in a non-null position          |
| Java value            | a varint: its index in the Java table + 1; 0 for `null`, where the type is nullable  |
| collection            | a varint: 0 for the empty constant of its type, `n` for object `n - 1`               |
| function value        | a varint `(n << 2) \| f`: `f` = 0 object `n`; 1 the installation constant of function `n` of the schema, only for a function without captures; 2 an unavailable value of function `n`; 3 is malformed |
| `Subscription`        | a varint: object `n` itself (never null; there is no empty constant)                  |
| `()` and a struct without fields | 1 byte, 0                                                                  |
| `Coroutine`           | a varint: the index of an entry of `COROUTINES` (never null; version 2)              |

Strings are written exactly, unpaired surrogates included, Latin-1 when every unit is at most `0xFF`, UTF-16LE
otherwise. Every string of the file, names of the schema included, is written once, at its first occurrence in file
order; later ones are back-references. The format does not compress; compression is the host's choice.

- **Empty constants.** Every installation's immortal empty storage carries a flag (`Storage.isEmptyConstant`), so the
  writer recognises the constant of any installation, an older one included, and writes 0. A restore uses one
  VM-wide immortal empty storage per shape descriptor, made on demand and flagged the same way, so a restored VM
  writes it as 0 again (D3): like an installation's, it is immortal and empty, and every change detaches it.
- **Unavailable values** are not objects: their captures can never be read, so they are written as a reference to
  their function alone, and load as a value of an unavailable slot (B5) without captures.

**FMT4. Values as recursive column sequences.** A **sequence** of `n` values of a type `T` (the elements of a
storage; or one value, `n = 1`) is written:

- for a leaf type: `n` leaves, contiguous;
- for a struct: for each field in field order, the sequence of the `n` values' fields; a struct without fields (an
  engine struct of a record without components) and `()` write one `0` byte per value, so that every value costs a
  byte;
- for a sum type, `Option` or `Result`: the **tag column** of `n` bytes, then, for each variant in variant order that
  at least one of the `n` values selects, the sequence of the `m` values that select it, in their order, as a struct
  of that variant's fields (a positional variant's fields named `0`, `1`, ...); a variant no value selects writes
  nothing.

The encoding is logical, by field and variant, never by physical pool slot, which lets the matcher move a field to
another slot; and columnar: an `f32` column of 10,000 entries is one 40,000-byte copy. Unused variant slots are never
written (4.1 makes them neutral).

**FMT5. No flat leaf lists.** Neither the writer nor the reader materialises the list of a type's leaves: a sum type
nested `k` deep has up to 2^k logical leaves (31 nested two-variant enums are legal code), while a sequence descends
only into variants some value selects. Both traverse sequences with an explicit work list of (type, count, selection)
entries; the work is linear in the bytes written or read, the selection arrays at most `n` per level and at most
`Limits.MAX_NESTING` levels deep, so allocation follows the data, never the type. Conversion plans are built per
(saved type, current type) pair, never per leaf (5.13.8).

**The `SCHEMA` section** is the writer's schema: everything the data's encoding refers to, each entry referred to by
its index. It holds five tables, each a count then its entries: types, functions, events, codec names (strings) and
enum classes (script names, strings); in version 2, it ends with the number of `COROUTINES` entries, so that `OBJECTS`
and `ROOTS` can refer to coroutines before they are read.

- **Types.** An entry is its kind byte, then:

  | Kind | Type                | Then                                                                         |
  |------|---------------------|------------------------------------------------------------------------------|
  | 0–4  | `i32`, `f32`, `bool`, `string`, `string?` | nothing                                               |
  | 5    | a declared Java class | its script name, a nullable byte                                           |
  | 6    | an opaque Java class | its binary name (a name, never loaded: V6), a nullable byte                 |
  | 7    | a struct            | its qualified name (`combat.Damage`, `vec3`, an engine struct's name), its field count, and per field its name and type index |
  | 8    | a sum type          | its qualified name, its variant count, and per variant its name, its form byte (0 unit, 1 positional, 2 named) and, unless unit, its field count and per field its name (named form only) and type index |
  | 9–13 | `Option`, `Result`, `Array`, `List`, `Map` | the type indices of their components, in that order |
  | 14   | a function type     | its parameter count, the parameters' type indices, a result byte, and the result's type index if it has one |
  | 15   | `Subscription`      | nothing                                                                      |
  | 16   | `()`                | nothing                                                                      |
  | 17   | `Coroutine`         | nothing (version 2)                                                          |
  | 18   | `i64`               | nothing (version 3)                                                          |

  Types refer to each other by index, so recursive types through collections (`Node { children: List<Node> }`) are
  expressible. **FMT6. Each type once**: a named type once per qualified name, a structural type once per kind and
  component indices, so two indices are equal exactly when the types are, and the reference checks compare indices.
  The writer numbers types in **pre-order**: a type gets its index when first needed, before its components.
- **Functions.** Each identity the data refers to (5.12): its kind byte (0 a named function, method or operator, the
  module initialiser included as `<module initialiser>`; 1 a declared handler; 2 a lambda; 3 a value taken through a
  global path), its module, its name as a stack frame names it, the index of its enclosing function + 1 (0 for none),
  its ordinal, its fingerprint (8 bytes; 0 for a named function), its function type's index, then a lambda's
  **logical captures** (a count, then each capture's name and type index, in capture order) or a handler's **body
  fingerprint** (8 bytes). Kind 4 (version 2) is a **coroutine function**: enclosing 0, ordinal 0, its body
  fingerprint (M10 design 6.2) in the fingerprint's place, then its **frame variables** (a count, then each one's
  name, type index and role byte: 0 plain, 1 the index of a suspending list or array loop, 2 the entry index of a
  suspending map loop, each of the last two followed by the index of the variable it holds) and its **states** (a
  count `n`, then for each state 1..n its form byte: 0 `wait next` or `wait until`, 1 `wait seconds`, 2 `wait
  handle`, 3 `wait f(args)` followed by the callee's function index, a kind-4 entry, 4 (version 3) `wait n ticks`;
  then the count and increasing
  indices of the frame variables live there). State 0, a coroutine a `reset` restarted, is implicit: the parameters
  live, form 0. An enclosing function is numbered before the functions it encloses, outermost first, so an
  enclosing index is always smaller. Every enclosing function is an entry, so binding sees the whole chain from a
  lambda to its named function. Entries are numbered per description, so several descriptions of one identity (an
  unavailable value retired by one installation, a live value of another) keep their own.
- **Events**: each event a subscription refers to: its path, its parameter count and the parameters' type indices.

Functions, codecs and enum classes are numbered when the walk first needs them; events in the engine's declaration
order.

**The `MODULES` section** lists the installed modules in position order: a count, then per module its name, its
variable count, and per variable in declaration order its name, a byte (1 for `var`, 0 for `let`) and its type index.
A module's name is its whole dotted name (`monsters.skeleton`), written as any string: the reader requires only that
the names be distinct (V4), each bounded by the bytes left (V2), and derives no class, file or path from one, so
an odd name (empty, `../x`, `a..b`, thousands of characters) is a module no current code has, a `ModuleMissing`
(`HostileRestoreTest`).
**The `HOST` section** lists the writable host variables sorted by path (UTF-16 order, not definition order: D1): a
count, then per variable its path, its type index and a byte, 1 if its value is saved (a script-value type), 0 for a
binding.
**The `JAVA` section** lists each distinct Java object (by identity, K6) the data refers to, in the order the walk first
meets them: a count, then per entry a kind byte, and for a **codec** value (kind 0) the codec's index, the length of its
bytes and the bytes; for an **enum constant** of a declared enum class without a codec (kind 1) the class's index and
the constant's name; kind 2 is malformed in a file (5.13.10). The table comes before the objects, so codecs run before
any VM object exists, and a codec's bytes cannot refer to other entries (K3).

**The `OBJECTS` section** holds a count, then each object: a kind byte and its content.

| Kind | Object          | Content                                                                             |
|------|-----------------|-------------------------------------------------------------------------------------|
| 0    | list or array   | its type index, its immortal flag (a byte), its length, its elements as a sequence  |
| 1    | map             | its type index, its immortal flag, its entry count, the keys as a sequence, the values as a sequence, in insertion order |
| 2    | function value  | its function's index, its captures as one value of their logical layout (each capture in capture order) |
| 3    | subscription    | a flag byte: 1 active, then its event's index, its owner's module index (its position in `MODULES`, from 0) and its handler as one value of the event's handler type `fn(parameters)`; 0 cancelled, with nothing more; 2 is malformed in a file (5.13.10) |
| 4    | none            | malformed: a coroutine is an entry of `COROUTINES`, not an object                   |

- **FMT7. Once, in post-order.** Every storage, function value with captures and subscription reachable from the
  roots is written once, and every reference to it is its index. Objects come in **post-order** of the walk: an
  object's references all point to objects written before it, so the reader builds each object from objects that
  exist, in one pass, without recursion, and a reference to the object itself or to a later one is malformed: no
  file can describe a cycle. Sharing costs nothing: `var x = [0]; for i in 0..40 { x = [x, x]; }` saves 41 objects.
- **FMT8. References typed.** A reference leaf's static type index equals the referenced object's type index; the
  object's kind agrees with that type's kind (list or array 0, map 1, function type 2, `Subscription` 3); a function
  value's schema function has the leaf's function type, whether the reference is an object, a constant or an
  unavailable value.
- A storage held both as a `List<T>` and an `Array<T>` (`toList` and `toArray` share their receiver's storage) is
  written as two objects, one of each type; it is copied on its first change either way, so the restored VM behaves
  the same, only its holder counts differ.
- **Installation constants** (named functions, capture-free lambdas, global paths' values) are not objects: a
  reference names their function, and the reader gives the installation's own value, so they stay shared with the
  code that uses them. Immortal run-time values and frozen copies VM state holds are objects.
- **A function value's immortality** is not in the file: it is derived from the current capture layout, mortal when
  it has a counted capture and immortal otherwise (5.12). A value VM state holds immortal although it has counted
  captures (a saturated value or a frozen copy) loads mortal, with its exact holders from the recount: values are
  immutable and never detached, so the flag changes nothing a script observes. Storages keep their saved flag, which
  decides copies (4.3).
- **Subscriptions** are objects, so that every handle shares one: an active one is referenced by its registry list
  and by any handle; a **cancelled** one exists only if a handle refers to it, and loads cancelled, so `cancel`
  through any handle stays a no-op. A handler's captures can hold handles to earlier subscriptions only, so the
  graph, handles included, is acyclic.
- **Maps** save their live entries in insertion order; removed entries and capacities are not saved (D4).

**The `ROOTS` section** holds, in this order: for each module in position order, the values of its variables in
declaration order, each a sequence of one value of its declared type; the values of the host variables marked saved,
in `HOST` order; then the **registry lists**: a count, then, for each event with active subscriptions, in increasing
schema index of the event, the event's index, the number of its active subscriptions and their object indices in
dispatch order (by owner position, then in subscription order), declared handlers excluded.

**The `GENERATOR` section** holds the PCG32 state, 8 bytes (5.14), or, from version 3, nothing when the saving VM's
engine was built without the built-in generator (`builtInRandom(false)`): an empty section is the save's record that
there is no generator; in a file of version 1 or 2 it is malformed (FMT9). **The `HOST_ARRAYS` section** holds a
count, then, for each host array the engine opted in, sorted by name: its name, its length, its column count, then each
column's name (`position.x`), its kind as a type kind (0 `i32`, 1 `f32`, 2 `bool`, from version 3 18 `i64`) and its
`length` entries.

**The `COROUTINES` section** holds the scheduler's clock (8 bytes, a `double`) and tick (8 bytes), then, from version 3,
the engine's ticks per second (a varint, 0 for a clock in seconds, the clock then being 0 when it is not), then each
entry, as many as `SCHEMA` counts (none in version 1, whose files read as a VM without coroutines, clock and tick 0;
a file of version 1 or 2 holds a clock in seconds): a status byte, and

| Status | Entry                                       | Content                                                    |
|--------|---------------------------------------------|------------------------------------------------------------|
| 0      | finished                                    | nothing                                                    |
| 1      | suspended                                   | its function's index, its starting module's index (its position in `MODULES`), its state index, its suspension tick (8 bytes), its wait byte (0 next; 1 seconds, on a clock in seconds, then the deadline, 8 bytes; 2 join, then the awaited entry's index and an owned byte; 3, version 3, a tick, on a clock in ticks, then the tick deadline, 8 bytes, `Long.MAX_VALUE` for a wait that never ends), then the values of its state's live set as one value of their types, in variable order |
| 2      | an owned child that finished, its result not taken | its function's index, its result as one value of the result type |
| 3      | cancelled or trapped                        | nothing                                                    |

Live coroutines come first, in start order, then the ended ones in the order the walk first meets them, through
handles, joins and owners. Waiters are not written: each coroutine's waiters are the entries that join it, in entry
order, which is their start order in the VM too. A join to a finished entry is a **satisfied join**, which the first
tick its waiter is not held resumes; a join to a status-3 entry is a waiter the next tick cancels. A suspending map
loop's entry index is written as the entry's ordinal among the live ones, since removed entries are not saved. A save
runs between calls, so no coroutine is running and none has a pending cancellation: the four statuses are all a save
meets.

- **D1. Same state, same bytes.** The writer's order is fixed by the VM's state and by the file's own content:
  modules by position, variables by declaration, host variables and host arrays by name, registry lists by event
  schema index, subscriptions by dispatch order, elements by index, map entries by insertion order, objects, Java
  objects, strings and functions by the walk's first meeting, events by engine declaration order, types in pre-order.
  Identity hash maps serve only to recognise an object already met; nothing iterates a hash structure. No identity
  hash code, capacity, installation number or sequence number is written. Byte stability depends on codecs being
  deterministic (K2).
- **The reader validates; it does not police canonicity.** It checks everything safety needs (5.13.5), and accepts a
  file whose order or encodings differ from the writer's (a longer varint, a string written twice, a non-canonical
  NaN). Equal bytes for equal states is a guarantee of the writer only, tested on its output and on the golden files.
- **FMT9. Versions.** The version is the format's, not the project's: it changes whenever the bytes written for some
  state change, or a state is written that an earlier version could not hold, whatever the reason. Each version is
  exactly the format of one point of the project: version 1 that of milestone 7, version 2 that of milestone 10, which
  added coroutines, and version 3 the current one, which added the clock in ticks (the rate in `COROUTINES`, wait 3,
  form 4, so that the saves of a clock in seconds changed too, by one byte), the type kind 18, `i64`, with its 8-byte
  leaf and host array columns, and the empty `GENERATOR` section of an engine without the built-in generator. `i64`
  and the engine without the generator came after milestone 10 without a version of their own; since no version of the
  library was released in between, they are counted in version 3, and a file of version 1 or 2 that holds one is
  malformed, rather than version 2 meaning two formats. A version 1 file loads as a VM without coroutines, and a
  version 1 or 2 file as a VM whose clock counts seconds. A save of chosen modules (SM4) is no new version.
- **FMT10. Compatibility promise.** A release of the library reads every format version an earlier release wrote, and
  restores its saves as that release would have, up to the mismatches the host's code changes make (5.13.8): an older
  save restores, or fails with an exception that says why. A save of a version the library does not read, written by a
  later release, or numbered below 1, fails with `UnsupportedSaveVersionException`, an `InvalidSaveException` that
  carries the save's version and the versions the library reads (`oldestReadable()` 1, `newestReadable()` 3), so a
  game tells its player to update rather than that the file is damaged. Every version keeps a folder of golden files
  that each release restores and goes on from (`GoldenSaveTest`: `v1`, `v2`, `v3`); a golden file is never
  regenerated, and a release that could not read one would break this promise.
- **Fingerprints are part of the format.** A lambda's fingerprint (5.12) is frozen with format 1 and a coroutine
  function's body fingerprint with format 2, both pinned by the golden files: changing one would change every saved
  identity of its kind, so it is a compatibility event, handled as a version change.
- **Coroutines (M10).** Frames can be cyclic (a coroutine's locals may hold its own handle through a module variable),
  so they cannot be post-order objects: they are entries of `COROUTINES`, referenced by index as registry lists
  reference subscriptions, and `SCHEMA` gives their count first, so that any value may refer to any entry.

#### 5.13.4 Writing

`vm.save()` (on the VM's thread, SP1) makes two passes over the state, both with explicit work lists. *(M8)* The
roots come from `VmRoots`, the one enumeration of the VM's roots, which the recount (4.3), the save, a reload's
journal and transactions (5.6) all read: each installed module's cells, derived from its state schema, the host
variables' cells, the event registries with their entries, the restored subscriptions not listed yet, the generator
and the host arrays (those opted into saving for the save).

1. **Walk.** From the roots in the order of `ROOTS`, each value is visited as a sequence with its static type (a
   cell's declared type, an element's from its storage's type, a capture's from its lambda's logical captures). A
   reference to a counted object or subscription not met before is pushed and walked, its own references in the order
   its encoding lists them; it gets its index when its walk completes (post-order). A Java object gets its table index
   when first met. A reference to an object whose walk is in progress would be a cycle, which no VM can make: save
   throws `IllegalStateException` naming the path, as a runtime bug. Static types come from the modules' state
   schemas (5.13.6) and the storages' types, never from `ColumnShape`, whose display names are for tools.
2. **Encode.** The sections are encoded in order, codecs running on the VM's thread in table order, then copied once
   into a file of their total size; the checksum is computed over that buffer. `save` returns a new array.

Nothing in the VM changes, except the recount of SP2 when the counts were dirty.

- **W1.** A Java object whose class has no codec (K4) and which is no constant of a declared enum class: save throws
  `IllegalStateException` (`cannot save: no codec for com.example.Monster at 'combat.target'`), never dropping it. A
  codec that throws: `IllegalStateException` (`cannot save: codec 'monster' failed at 'combat.target'`), its cause
  the codec's exception.
- **W2. Paths** name a value from its root: `combat.target` (a module variable), `global player.gold` (a host
  variable), then `.field`, `.Variant.field` (`.Some.0` for a positional field), `[3]` (an element), `["key"]` (a map
  value, the key's text form, cut to 40 UTF-16 units and `…`), `.<capture>`, and `events.entityHit[2].handler` for the
  handler of the third active subscription of an event that only its registry holds. A path through shared data names
  the first path the walk took. A path is built only for a mismatch, and is bounded: one through more than 16 objects
  names its root, `…`, then how the 16 objects nearest its value hold it, and a path longer than 200 characters is cut
  there, ending with `…`.

#### 5.13.5 Reading untrusted input

`SavedVm.parse(byte[])` checks every rule that needs the file alone, on any thread, without an engine; `Vm.restore`
then checks the rest against the restoring engine and code, decoding the file again. Both run one decoder.

- **V1. Framing.** The magic, a known version (FMT9), the CRC, the sections in order with lengths that fit the file
  exactly; each section's content is decoded within its bounds and ends exactly at its end.
- **V2. Every count before its allocation.** Each count read is checked against the bytes left in its section
  before anything is allocated for it: `n` entries of a fixed-width column need `n × width` bytes; a string of `n`
  units `n` or `2n`; anything else at least one byte per entry. Sequences allocate only for variants that values
  select (FMT5). So every array, string and collection a load allocates is bounded by the input that remains, and the
  memory a load allocates is linear in the file's size, with a factor set by the current code's widest type (a
  sum-typed element costs one tag byte and allocates every pool column of its current layout) and, for `restore`, by
  its mismatches, whose texts are bounded (5.13.8). Varints are decoded
  into a `long` and checked against 32 bits, and `n × width` is computed in `long`; a length above
  `ColumnStorage.maximumLength()` or an entry count above `MapStorage.maximumEntries()` is malformed before any
  allocation. A codec's block is at most the bytes left.
- **V3. Every index in range.** Type, function, event, codec, enum class, module, object, string and Java table
  indices refer to existing entries; tags to saved variants.
- **V4. Types well formed.** Each type appears once (FMT6); a component's index refers to a type of a kind its
  position allows; a map's key type is a key type ([language 9.1](../language/09-collections.md)); nullable forms
  only where the language has them; a sum type has at most 256 variants; a function type at most 253 parameters (the
  slots they take, which depend on struct layouts, are bounded when restore matches the type to code); the names of
  each table (modules, variables of a module, host variables, events, codecs, enum classes, host arrays, columns of a
  host array, captures of a lambda) are unique, as are field and variant names within a type: the reader gives equal
  strings one object, so names are compared by identity, in time linear in the table however long they are; a lambda
  has an enclosing function of a smaller index, of its own module and not a global path, only a lambda has one, and a
  lambda is nested in at most 256 lambdas (`Limits.MAX_SOURCE_NESTING`), the deepest nesting the parser accepts
  (`E0105`, each lambda one level), so no save a script made exceeds it; an ordinal is at most `Integer.MAX_VALUE`.
  A struct without fields is accepted only if its name is an engine struct whose record has no components in the
  restoring engine, which `restore` checks (`InvalidSaveException`).
- **V5. No unbounded recursion on data.** Containment within a type (fields, variants, `Option`, `Result`) is at
  most `Limits.MAX_NESTING` (32) levels, measured as the compiler measures it, and contains no cycle; a cycle must pass
  through a collection or a function type, and a cycle of collection and function types alone must pass through a
  named type. The schema is checked with an explicit work list; sequences, objects, conversion plans, binding and the
  recount use work lists too: no recursion follows the data.
- **V6. No class named by the file is loaded.** The file names declared classes by their script names, opaque types
  by binary names, codecs by their names and events by their paths; each is looked up in the restoring engine's
  tables, never through `Class.forName` or any loader. Codecs build objects (5.13.7); the reader only checks that each
  is an instance of the class its position expects. An opaque type whose name the engine's declarations do not reach
  is a `TypeMissing`.
- **V7. Only backward references.** An object refers only to objects written before it (FMT7); a root, to any object.
  Every object and every entry of the Java table must be referenced.
- **V8. Counts are derived, never trusted.** No counter is in the file. A restored VM's `holders`, `pins` and `lends`
  come from the recount over its roots once the state is attached; storages keep their immortal flag, function
  values derive it; host arrays keep their permanent pin.
- **V9. Duplicate keys.** A map's index is rebuilt from its keys, and a duplicate key is malformed. The rebuild uses
  `MapStorage`'s own hash and probe sequence, and its probes are charged to a **probe budget** of 64 units per byte
  of input, each probe costing 1 plus the key units it compares (string units, or scalars of a struct key), so keys
  chosen to collide (the specified `String.hashCode` makes this easy) exhaust it, and the load fails with
  `InvalidSaveException` instead of running for minutes. `parse` runs it on the saved keys and discards the index;
  `restore` runs it again on the converted keys and keeps the index. A map built from natural keys stays far below
  the budget; a save of a map a hostile mod filled with colliding keys does not load, the price of a bounded load.
- **V10. Subscriptions and registries.** Every active subscription object is listed exactly once in the registry
  lists, in the list of its own event; every listed object is an active subscription; its handler's function type is
  the event's handler type; its owner index names a saved module; each list is in dispatch order (owner positions
  non-decreasing); each event appears at most once, in increasing schema index. Registries are rebuilt from these
  lists alone.
- **V11. References typed.** FMT8's three checks, for every reference leaf, in objects and roots. Only lambdas
  declare captures; a constant reference (`f = 1`) names a function without captures; `f = 3` is malformed. Captures
  are checked against the current code by B4.
- **V12.** A tag is below its saved type's variant count; a `bool` byte is 0 or 1; a non-null position holds no
  `null`; a host variable carries a value exactly when its type is a script-value type; the byte of a struct without
  fields, and of `()`, is 0.
- **V12b. Coroutines** (version 2; M10 design 6.3). A coroutine function's frame description is never trusted on its
  own: `parse` proves it well formed against the function type it names, by rules that need no code (the first `p`
  frame variables are the parameters, of the type's parameter types and role 0, unique by name, and in every live
  set; a role is 0 to 2; a loop index is an `i32` whose held variable is another, plain one, a list or an array for
  role 1, a map for role 2, live wherever the index is; a form is 0 to 3, or 4 from version 3; a form-3 callee is a kind-4 entry; a live set
  is increasing); `restore` then requires it to equal the current function's, entry by entry, whenever the
  fingerprints are equal (`has the current fingerprint but another frame`, an `InvalidSaveException`). The entries:
  the clock is finite and not negative; the tick is in [0, 2⁶²); the ticks per second fit an `i32`, and the clock is 0
  when they are not; a status is 0 to 3; a suspension tick is at most the saved tick; a wait for seconds only on a
  clock in seconds, a wait for a tick only on a clock in ticks; a deadline is not NaN and not negative (`+∞` is
  accepted); a tick deadline is after the suspension tick; a function is a kind-4 entry; the
  starting module names a saved module; the state is 0 to the state count; the live set's values are read under
  their types, and each loop index is in `0..length` of its held collection; a result entry's function has a result;
  the wait suits the state's form (form 0 and state 0 wait 0; form 1 wait 0, 1 or 3; form 4 wait 0 or 3; form 2 a join
  it does not own;
  form 3 an owned join to a suspended or result entry of the callee, to a finished one when the callee returns `()`,
  or to a cancelled one); a join names another entry, and its owned byte is 0 or 1; an entry has at most one owner,
  a result entry exactly one; join cycles are accepted, being states the VM reaches. The entries' shells are made
  lazily, from an array of `null`s as long as the count, which the bytes left bound. A metered restore refuses a
  module that started more live coroutines than `maxCoroutines` (`IllegalStateException`, before anything changed),
  as it refuses one over `maxSubscriptions`.

**Errors.** **V13.** Malformed input throws `InvalidSaveException`, an `IllegalArgumentException`, whose `offset()` is
the byte where decoding found the problem, with the message `invalid save at byte <offset> (<context>): <problem>`, the
context naming the section, then the object, its type and the part being read (`invalid save at byte 1234 (OBJECTS,
object 17, List<combat.Damage>, field 'amount'): 900000 entries need 3600000 bytes, 120 are left`). Other messages:
`invalid save at byte 0: not a save of imgn script`, `this save was written in format <n>; this library reads formats 1
to 3` (an `UnsupportedSaveVersionException`, FMT10), `invalid save at byte <offset of the trailer>: the checksum does not
match; the file is damaged`. Nothing else
escapes a load of malformed bytes: no `OutOfMemoryError`, `ArrayIndexOutOfBoundsException`, `NullPointerException`,
`ClassCastException`, `AssertionError` or `StackOverflowError`. **V14.** A well-formed file that does not match the code
throws `StateMismatchException` (5.13.8), never `InvalidSaveException`; a codec's failure is a mismatch
(`ValueRejected`), since the bytes were well formed.

**One decoder.** `SaveDecoder` checks every file rule itself (V1 to V5, V7 to V12b) and delivers only checked data to
a **sink**. For V7, V10 and V11 it keeps each object's kind, type (its function, or its event) and owner, and checks
each reference leaf as it reads it against the objects written before; for V9 it indexes each map's saved keys with
the budgeted builder. `parse` decodes into a sink that keeps the module names; a restore decodes twice, first into a
sink that keeps the skeleton of the state (the directory, the Java table, each object's kind, type and outgoing
references, the roots, the registry lists and the variants saved values select, but no scalar), then, once every
question is answered and every plan built, into the sink that builds the values. A reload's round trip uses the same
decoder on bytes the writer produced. Whatever the sink, one code path decides what is valid.

#### 5.13.6 Function identity and binding

Every function a value can denote has an identity (5.12): a named function its module and name (an operator's name
followed by its parameter types, `Money.operator -(Money,Money)`); a declared handler its module, `on` and the
event's path, and its ordinal; a lambda its module, its enclosing function's identity, its ordinal among the lambdas
written directly in that body (every lambda literal counts, inlined ones included) and its **fingerprint**, the first
64 bits of a SHA-256 of its parameter types, its captures' names and types and its body's canonical syntax tree; a
value taken through a global path `global` and the path. Values reach code only through slots, which the VM owns, so
restore and reload retarget them, and old units unload once nothing targets them.

**The state schema.** Each compiled module carries a `ModuleStateSchema`, computed by the compiler on any thread,
part of the compiled module and of no interface fingerprint:

- the module's variables in declaration order: name, type, `let` or `var`, whether it has an `$init$` method, and its
  cells' linkage names (`player$position$x`);
- the layouts of its types (4.1's `LayoutDescription`), with each field's default as a folded constant (a literal, a
  compound constant, an empty collection, a function constant);
- its **function table**: every named function, method and operator, the module initialiser first (identity, type,
  method name and descriptor); every lambda literal (identity, fingerprint, type, logical captures, its physical
  capture layout, and, with a value form, its method); its declared handlers (identity, event, **body fingerprint**,
  computed as a lambda's is);
- its **coroutine functions**, each with its body fingerprint, frame variables (names, types, roles, held variables)
  and states (forms, callees, live sets), the description a save writes (5.13.3);
- a **deep layout fingerprint** of each function's signature and captures and of each variable's type: the hash of its
  types with the layout of every struct and sum type they reach, through fields, variants, `Option`, `Result`,
  collections and function types, as the interface fingerprints of 5.8 compute for exports. Its capture part covers the
  physical capture layout: per kind (`int[]`, `float[]`, `long[]`, `Object[]`), the ordered capture names, their types'
  deep layouts and the counted flags, so a reordering of captures changes it.

A slot for a restored value of a function the current code never takes as a value is made on demand from the table
(`ModuleLinks` finds the method by name and descriptor, the `FunctionValue` parameter dropped, as 5.12 does), so no
generated code changes. A test walks every installed module of the script suite and checks each schema variable
against its cells, each lambda's capture layout against its slot's linkage.

**Binding rules.** A saved value, or a live one carried through a reload, is **bound** to a slot of the current code
by its identity:

- **B1. Named functions** bind by module (after renames) and name; the current function's type must equal the saved
  one by name. Otherwise `FunctionMissing`, asked also of a named function no value refers to when saved lambdas
  inside it need it as their enclosing function; its type is then compared by name without asking about the types it
  mentions, since it only encloses saved lambdas, which are asked about themselves. Renaming a type renames its
  methods' and operators' identities (`T.m` becomes `U.m`, `T.operator -(T,T)` becomes `U.operator -(U,U)`); an
  operator whose parameter types changed is `FunctionMissing`. No value denotes the module initialiser or a declared
  handler, so a value naming one (a forged file) is `FunctionMissing` (`is not in the current code`).
- **B2. Lambdas and handlers, as one assignment per enclosing function.** An ordinal shifts whenever a lambda literal
  is inserted before it, so ordinals never decide alone. For each bound enclosing function `E`, outermost first (a
  named function or the module initialiser binds by B1; lambdas inside lambdas follow their enclosing lambda), the
  saved lambdas of `E` (those values refer to, and every enclosing identity the schema lists) and all current lambda
  literals of `E` are matched together:
  1. **Exact**: equal fingerprints and equal whole function types (the fingerprint does not include the result type).
     Several of one fingerprint pair by rank in source order. The saved lambdas that values refer to pair first, each
     with a current one that has a slot; the enclosing identities no value refers to pair second, with what is left,
     so that one of them never takes the twin a value needs.
  2. **Substitution**: among the current lambdas no saved one matched exactly, those with the same function type and
     the same logical captures (names and types), with a slot if values refer to the saved lambda. A saved lambda with
     exactly one such candidate, which no other saved lambda claims, is a **unique** substitution; otherwise the saved
     and current lambdas of that signature left unmatched pair in relative source order, an **ambiguous**
     substitution. Two saved lambdas never bind to one current lambda.
  3. Anything left is `FunctionMissing`.

  A value binds only to a matched lambda that has a slot (a value form); an inlined or direct lambda matters only as
  the enclosing function of the lambdas inside it. Declared handlers of one event in one module, as the roots of the
  lambdas inside them, are matched the same way: exactly by body fingerprint and type, then by order among the
  unmatched, a substitution too. Every substitution is a `LambdaSubstituted` mismatch, which `Migration.DEFAULT`
  accepts when unique and refuses when ambiguous, naming both sides with the ordinal of each lambda and handler among
  its siblings (`combat.make.<lambda>#2`, `combat.on hit#1`). A handler, and a lambda no value refers to, is never
  asked `FunctionMissing`: without a partner, the saved lambdas inside it are asked about themselves.
- **B3. Path values** (identity `global` and a path) bind to the VM's value of the path if a module publishes, or
  replaced, a function at the path with the saved function type; otherwise `FunctionMissing`.
- **B4. Captures.** Binding requires the saved and current logical captures to be equal as sets of names, whatever
  the fingerprint says (a file can copy a fingerprint); otherwise `FunctionMissing` with the reason `captures differ`.
  A capture whose type differs converts by X1 to X5, asked as a `FieldTypeChanged` whose type is the lambda's frame
  name (`m.make.<lambda>`) and whose field is the capture.
- **B5. Unavailable values** stay unavailable: they bind to an **unavailable slot** of their identity and type, whose
  target traps with `function unavailable` naming their module. The matcher binds none of them and asks nothing about
  them. The VM keeps, per retired slot, the description of its function (identity, type, captures whose types the
  code still has, enclosing functions), whatever retired it (a failed installation, a reload, a restore or reload
  binding a value as unavailable), for as long as a value of the slot lives, and a later save writes it again for the
  slot's values, even where the current code defines a function of the same identity with another type.
- **B6. Resolutions** of `FunctionMissing`: `rename(name)` for a named function, method or operator, which the lambdas
  inside it follow; `rebind(module, function)` to a named function of the same type (captures dropped), which the
  lambdas inside it do not follow; `unavailable()` (B5); `cancel()` (the subscriptions whose handler it is are
  cancelled, other holders get B5); or `fail()`, the default. Neither `rename` nor `rebind` may name the module
  initialiser, and `rename` may not name a function the save also has, or one another function is renamed to. For an
  enclosing named function no value refers to, `rebind`, `unavailable` and `cancel` resolve the mismatch and change
  nothing: the lambdas inside it are asked about themselves. Refusals, each the report's "not accepted" note:
  `rename`: `names the module initialiser`, `names no function of module '<m>'`, `names a function the save also
  has, or one another function is renamed to`, `names a function of another type`; `rebind`: `names no module of the
  current code`, `names the module initialiser`, `names no function of module '<m>'`, `names a function of another
  type`.
- **B7. No widening.** A value binds only to a function the current code defines, of exactly its holder's type.
- **B8. Coroutine functions** (M10 design 6.2, 6.4) bind by module (after renames) and name, as named functions do,
  and only with an equal body fingerprint and an equal frame description (V12b): their entries then resume through
  the current function's resume slot, retargeted by a reload as any slot is. Otherwise the matcher asks
  `CoroutineChanged` once per function (5.13.8); a frame is never bound to a function whose states or frame
  variables could mean something else.
A function value left without a binding while nothing is unresolved is a runtime bug (`IllegalStateException`).

#### 5.13.7 Codecs for Java values

```java
public interface ValueCodec<T> {                                          // be.imgn.script
    void write(T value, DataOutput output) throws IOException;
    T read(DataInput input) throws IOException;
}
public <T> Builder declareCodec(String name, Class<T> type, ValueCodec<? super T> codec)    // Engine.Builder
public Builder saveHostArray(String name)                                                  // Engine.Builder
```

- **K1.** A codec is registered on the engine under a **name** (an identifier, unique among the engine's codecs) for
  a class `T`: any class but a forbidden type (5.15), `String`, a boxed or primitive class, or a record declared or
  mapped as a struct, which are struct values; at most one codec per class. The name, not the class, goes into the
  file, so a host can rename a class and keep its saves, and the reader never loads a class named by the file (V6).
- **K2.** `write` receives a non-null object and writes into a `DataOutput`, which is big-endian and specified, with
  canonical NaNs in `writeFloat` and `writeDouble`; `read` reads a `DataInput` bounded by the bytes `write` wrote,
  must consume all of them and must return a non-null instance of `T`. A codec must be **deterministic** (the same
  object in the same host state writes the same bytes: D1 depends on it) and **idempotent** (`write(read(bytes))`
  gives `bytes` back: D3 and the golden files depend on it). Reading past the block throws `EOFException`; leftover
  bytes, a `null`, an object that is not an instance of the position's class, or any exception becomes a
  `ValueRejected` mismatch with the value's path (5.13.8). Codecs run on the VM's thread and may not call the VM
  (SP3).
- **K3.** Codecs write only primitives, strings and bytes: no references to other VM values or table entries. A host
  whose objects refer to each other writes identifiers (an entity's id) and resolves them in `read` against its own
  restored world.
- **Host responsibilities.** A codec **versions its own bytes** (a leading version number is the usual way), so that
  changing an encoding keeps reading old saves; the engine keeps no aliases. A codec's allocations are the host's
  responsibility: the block's length bounds what `read` reads, not what it allocates, so V2's guarantee stops at the
  codec. Codecs run in phase 1 of a restore; their side effects on the host survive a restore that fails later.
- **K4. Choosing the codec.** For an object of class `C`, save uses the codec of `C`, else of the nearest superclass
  of `C` that has one, else of the first interface that has one, found breadth first in the order of 5.15's nearest
  declared supertype. The choice is deterministic. On load, the codec the table names reads the object, and the
  reader checks that the result is an instance of the position's Java class (`Monster` for a cell of type
  `Monster?`).
- **K5. Enums without codecs.** A constant of a **declared enum class** with no codec is saved as its class's script
  name and its constant's name, and loaded from the declared class's own constants (`getEnumConstants()` of the
  engine's class, never a class named by the file). A missing constant is `EnumConstantMissing`.
- **K6. Identity.** Each distinct object (by `==`) is written once in the table and referred to by index, so two
  holders of one `Monster` hold one object after a load; two equal but distinct objects stay distinct.
- **K7. Where Java values occur.** `null` is written by the VM, never given to a codec. Opaque values follow K4 as
  declared ones do. Captures, and frozen copies VM state holds (5.12), are VM data: their Java objects are saved at
  their paths (`ui.onClick.<capture target>`). A Java proxy of a script function stored back into VM state has no
  codec, and saving fails with its path (W1).
- **K8. Host arrays.** A host array's contents are the host's and are not saved unless the engine opts the array in with
  `saveHostArray(name)` (the name of a declared host array): save then writes its length and each column by name.
  Restore requires the VM's host array to be **bound** to arrays long enough for the saved length, which the host binds
  before `restore`; it copies the columns in (phase 2) and sets the length. A saved `int[]` column fills a current
  `long[]` column of its name, widened (X3); a column of the save that the current element type lacks or whose kind
  otherwise changed, a saved array the engine no longer declares or opts in, and arrays too short are
  `HostArrayMismatch`; a current column the save lacks keeps the contents the host bound. A restore that fails after
  phase 2 leaves the host's arrays overwritten; the host discards them with the VM.

#### 5.13.8 Schema evolution

One matcher (`internal.save.evolution.StateMatcher`) decides how state written against one version of the code
becomes state of another: for a restore, the file's schema against the restoring modules and the host's definitions;
for a reload, the schema the round trip writes against the new code (5.13.10). Everything below applies to both,
except the rows about host variables, Java classes, codecs, enum constants, events, host arrays and removed or renamed
modules, which only a restore meets: a reload keeps the VM's engine and host definitions and only replaces and adds
modules.

**Matching types.**

- **X1. By name.** Structs and sum types match by qualified name (after renames); built-in vectors and `quat` by name;
  engine structs by script name; declared Java classes by script name; opaque types by binary name. `Option`,
  `Result`, collections and function types match structurally; function types need equal parameter and result types
  by name, with no conversion.
- **X2. Fields and variants by name.** A struct's fields match by name, whatever their order; a sum type's variants by
  name, whatever their tags; a variant's fields by name, positional fields being named `0`, `1`, ...; a change of
  variant form matches by these names.
- **X3. Widening without a hook**: `string` to `string?`, `i32` to `i64`, a Java type `T` to `T?`, and a Java type to a
  declared supertype when every saved object is an instance of it (checked per value: `ValueRejected` otherwise). `i32`
  widens to `i64` wherever a single value lies (a variable, a field, a variant's field, an `Option` or `Result`
  payload), but not as the element, key or value type of a collection: a collection is restored column by column into
  storage of its current type, so `List<i32>` to `List<i64>` is a type change that asks the host. Nothing else converts
  implicitly: `i64` to `i32` and `i32` to `f32` lose information and ask the host.
- **X4. Defaults and zero values.** An added field takes its declared default (a folded constant of the state
  schema); without one, the type's **zero value**: `0`, `0.0`, `false`, `""`, `null` for a nullable type, `None`, the
  empty constant of a collection, a struct of its fields' defaults or zero values. Types without one (a sum type other
  than `Option`, `Result`, a non-null Java type, a function type, `Subscription`) ask the host (`FieldAdded`), which
  may `replace` only with a scalar host value (X9): a new field of a sum, function or `Subscription` type accepts only
  `fail` and needs a default in code, and so does `reset` of a changed field of such a type. Variant fields have no
  defaults ([language 5.5](../language/05-declarations.md)), so they take zero values.
- **X5. Plans per pair.** The conversion from a saved type to a current type is a **plan** built once per (saved type,
  current type) pair and memoised: a struct plan lists, per current field, the saved field it takes or its default; a
  sum plan maps saved tags to current variants. Plans are built with a work list; their number is bounded by the
  product of the two schemas' sizes, never by leaves (FMT5).

**Outcomes.** The default outcome of each case, and the resolutions the hook may choose instead (the first named is
the default):

| Element                 | Added                              | Removed                              | Type changed                          | Renamed                                |
|-------------------------|------------------------------------|--------------------------------------|---------------------------------------|----------------------------------------|
| module variable         | its initialiser runs               | `VariableMissing`: fail; drop, rename | `VariableTypeChanged`: fail; reset (its initialiser runs), convert | removed and added, unless renamed on `VariableMissing` |
| host variable (saved)   | the host's value stays             | `HostVariableMissing` (also when the current one is read-only, a constant or Java-typed): fail; drop, rename | `HostVariableTypeChanged`: fail; reset (keep the host's value), convert | as removed |
| host variable (binding) | the host's value stays             | `HostVariableMissing`: fail; drop, rename | `HostVariableTypeChanged`: fail; reset | as removed |
| struct or variant field | default or zero value (X4); else `FieldAdded`: fail; replace | `FieldMissing`: fail; drop, rename | `FieldTypeChanged`: fail; reset (default or zero), convert | as removed |
| variant                 | nothing (no saved value uses it)   | `VariantMissing` if a saved value uses it: fail; rename | its fields, by the field rows | as removed |
| struct or sum type      | nothing                            | `TypeMissing` if saved data uses it: fail; rename, drop (each holder whose saved type mentions it is then asked its own type change, which accepts only reset) | a change of kind (struct to sum) is its holders' type change | as removed |
| named function, method, operator | nothing                   | `FunctionMissing` per saved identity, enclosing ones included: fail; rename, rebind, unavailable, cancel | the same (B1) | rename |
| lambda                  | nothing                            | B2: exact, substitution (`LambdaSubstituted`: accept if unique, else fail; unavailable), else `FunctionMissing` | the same | the same |
| declared handler        | registered from the code           | gone with the code                   | the code's                            | the code's                             |
| module                  | installed, its initialiser runs    | `ModuleMissing`: fail; drop, rename   | —                                     | rename on `ModuleMissing`              |
| event                   | nothing                            | `EventMissing` if active subscriptions use it: fail; cancel, rename | its parameter types differ: `EventMissing` | rename |
| publication             | from the code                      | from the code; a reload checks importers (HR3) | from the code; importers checked | from the code |
| Java class or codec     | —                                  | `CodecMissing`: fail; replace        | a value of another class: `ValueRejected` | codecs go by name (K1) |
| enum constant           | —                                  | `EnumConstantMissing`: fail; replace | —                                     | as removed                             |
| host array (opt-in)     | the host's contents stay           | `HostArrayMismatch`: fail; drop      | a column's kind: `HostArrayMismatch`, but `i32` to `i64` widens | columns match by name                  |

- **X6.** A mismatch is asked **once per schema element** (one `FieldMissing` for `combat.Damage.crit`, however many
  values hold it); value-level mismatches (`ValueRejected`; `FunctionMissing` once per identity; `CodecMissing` and
  `EnumConstantMissing` once per codec or constant, naming the first path) are asked as they are met.
- **X7.** A conversion that makes two keys of one map equal (a key struct lost a field) is `ValueRejected` at the
  map's path: fail, or drop the later entry in insertion order.
- **X8.** Values that a resolution drops (a dropped variable's list, a dropped module's subscriptions) are not
  attached; what they referred to is collected. A dropped module's subscriptions are cancelled, and handles to them
  load cancelled. Cancelled subscriptions carry no event or owner, so they never raise `EventMissing` or
  `ModuleMissing`.

**Modules, variables and renames.** Saved modules match current ones by name (after renames); variables by name
within their module. A variable that changed `let` to `var` or back keeps its value (importers are checked by
fingerprints, HR3); a variable that became a constant is removed. A `let` whose initialiser changed keeps its saved
value, as every variable does ([language 2](../language/02-source-files-and-modules.md)): tunables belong in `const`
declarations, which are code. Renames are resolutions: the hook answers `rename("health")` to
`VariableMissing(combat, hp, i32)`, the saved `hp` binds to the current `health`, and `health`'s initialiser does not
run. A rename that targets something the save also has, or two saved elements renamed to one, fails the match.
A module is its name alone: a script moved to another folder (`monsters/skeleton.script` to
`undead/skeleton.script`) is the saved module `monsters.skeleton` missing and a new module `undead.skeleton`, and the
host keeps its state with `rename("undead.skeleton")` on the `ModuleMissing`, or drops it.
Renaming a type renames it in every type that mentions it and in function types, so values flow through, and renames
its methods' and operators' identities; renaming a function renames the enclosing identity of every lambda inside it
(B6); renaming a module renames its types (`old.Damage` becomes `new.Damage`) and its functions' identities.

**The migration hook.**

```java
@FunctionalInterface
public interface Migration {                                   // be.imgn.script
    Migration DEFAULT = mismatch -> mismatch instanceof Mismatch.LambdaSubstituted substituted && substituted.unique()
            ? Resolution.accept() : Resolution.fail();
    Resolution resolve(Mismatch mismatch);
}
```

`Mismatch` is a sealed interface of 17 records, each with a `description()`, the text a failure reports; `Resolution`
is an immutable class of static factories: `fail()`, `accept()`, `drop()`, `reset()`, `rename(String)`,
`replace(@Nullable Object)`, `convert(Function<@Nullable Object, @Nullable Object>)`, `rebind(String, String)`,
`unavailable()` and `cancel()`. The Javadoc of each record lists its components, the reasons it carries and the
resolutions it accepts:

| Record                    | Asked when                                                       | Accepts (besides `fail`)            | Description                                                    |
|---------------------------|------------------------------------------------------------------|-------------------------------------|----------------------------------------------------------------|
| `ModuleMissing`           | a saved module is not in the list                                | drop, rename                        | `module 'm' is not in the current code`                         |
| `VariableMissing`         | a saved variable is not in its module                            | drop, rename                        | `module 'm': variable 'v' of type 'T' is not in the current code` |
| `VariableTypeChanged`     | a variable's type differs and does not widen (X3)                | reset, convert                      | `module 'm': variable 'v' was of type 'S' and is now of type 'T'` |
| `HostVariableMissing`     | a saved host variable has no writable counterpart of its kind    | drop, rename                        | `host variable 'p' of type 'T' <reason>`                       |
| `HostVariableTypeChanged` | a host variable's type differs                                   | reset, convert (saved values only)  | `host variable 'p' was of type 'S' and is now of type 'T'`      |
| `TypeMissing`             | a named type saved data uses is gone                             | rename, drop                        | `type 'T' is not in the current code`                           |
| `VariantMissing`          | a variant a saved value selects is gone                          | rename                              | `'T' has no variant 'V' in the current code`                    |
| `FieldMissing`            | a saved field is gone (a variant's field: type `m.T.V`)          | drop, rename                        | `'T' has no field 'f' in the current code`                      |
| `FieldAdded`              | a new field has no default and no zero value                     | replace                             | `'T' has a new field 'f' of type 'F' without a default`         |
| `FieldTypeChanged`        | a field's or a capture's type differs and does not widen         | reset, convert                      | `field 'T.f' was of type 'S' and is now of type 'C'`            |
| `FunctionMissing`         | a function a value or an enclosing chain needs does not bind     | rename, rebind, unavailable, cancel | `function 'f' of type 'T' <reason>, held at '<path>'`           |
| `LambdaSubstituted`       | a lambda binds by substitution (B2)                              | accept, unavailable                 | `lambda 'S' is bound to the edited lambda 'C'`, then ` (ambiguous)` if not unique |
| `EventMissing`            | an event with active saved subscriptions is gone or changed      | cancel, rename                      | `event 'e' <reason>`                                            |
| `CodecMissing`            | the table names a codec the engine lacks                         | replace                             | `no codec named 'c' for the value at '<path>'`                  |
| `EnumConstantMissing`     | a saved constant is not in the declared enum                     | replace                             | `enum 'E' has no constant 'C' (value at '<path>')`              |
| `ValueRejected`           | a codec, converter or widening check rejected a value; two keys became equal (X7) | replace; drop (map keys) | `the value at '<path>' was rejected: <reason>`               |
| `HostArrayMismatch`       | an opted-in host array cannot be restored                        | drop                                | `host array 'a': <reason>`                                      |
| `CoroutineChanged`        | a coroutine function saved coroutines run does not bind (B8)     | cancel; reset (`was edited` only)   | `coroutine 'm.f' <reason>`                                    |

- **X9. Host values.** `replace` and `convert` work on **scalar host values** only, as `vm.call` boxes them (design 2):
  `Integer`, `Long`, `Float`, `Boolean`, `String`, an object of a Java type, `null` for a nullable type. Structs,
  record-mapped ones included, sum types and collections are not accepted: the host rebuilds compound state with
  `reset`, or with an exported function it calls after the restore. A converter runs once per value; it receives the
  saved value as a host value and must return one of the current type (`the converter returned a value that is not an
  f32`).
- **X10.** The hook runs on the VM's thread, in phase 1, before anything in the VM changes; it may not call the VM
  (SP3). An answer the mismatch does not accept counts as `fail`, and the message says so on its line (`(not accepted:
  rename("hp") is no answer to it)`, `(not accepted: rebind("combat", "heal") names a function of another type)`). An
  exception from the hook propagates unchanged and the VM is left as it was; an exception from a converter is a
  `ValueRejected` at the value's path, as a codec's is (K2).
- **X11.** `Mismatch` is sealed so that hosts can switch on it. `CoroutineChanged` (M10 design 6.4) is asked once per
  coroutine function, whatever the number of its coroutines, with the reason `is not in the current code`, `has other
  parameter types`, `has other parameter names`, `has another result type` or `was edited`. `cancel` makes its
  coroutines load cancelled; `reset`, accepted for `was edited` only, restarts its suspended ones at state 0 with their
  saved parameters, waiting for the next tick. Every answer is known before any applies; then the cascades run once,
  in entry order, skipping entries already ended: a cancelled coroutine cancels its waiters and its owned child, a
  reset one abandons its wait, cancelling an owned child it was joining. The coroutines a dropped module started load
  cancelled with the same cascade, as its subscriptions do (X8); those of a renamed one follow the rename.

**Reports.** When any mismatch resolves to `fail`, the operation throws `StateMismatchException` (an
`IllegalStateException`) after the whole match, so the host sees every problem at once: `unresolved()` lists the
mismatches in the matcher's order (modules by position, coroutine functions in entry order, then module variables,
host variables, named types, holders whose types changed, fields and variants, functions, events, host arrays, then
values as the decoder meets them: Java values, objects, roots), and the message is `the save does not match the
current code (<n> unresolved):` followed by one line per mismatch, at most ten, `  - ` and its description, then `
... and <k> more`. The report is bounded whatever the save: `unresolved()` lists the first 1,000 mismatches (`<n>`
counts them all), and a description cuts each name, type, path and reason it shows at 200 characters, ending with
`…`; the records keep them whole. A type name in a mismatch is cut at 80 characters and a function's display at
200. On success, `restore`, `installReload` and `reload` return the list of every mismatch resolved otherwise than
by `fail`, accepted substitutions included, in the same order, so a host using `DEFAULT` sees what was substituted;
a reload's list ends with the retired slots of 5.13.10.

#### 5.13.9 Restore

```java
SavedVm save = SavedVm.parse(bytes);                                  // any thread: validates the file (5.13.5)
Vm vm = engine.newVm(printSink);
vm.defineFunction("roll", ...); vm.defineVariable("player.gold", ScriptType.I32, 0); ...    // host bindings (C2)
vm.hostArray("particles").bind(count, xs, ys, alive);                // if opted in (K8)
List<Mismatch> report = vm.restore(save, engine.compileAll(sources, vm.definitions()), migration);
```

`restore(save, modules)` is `restore(save, modules, Migration.DEFAULT)`. Restore requires a VM in which no module was
ever installed (`IllegalStateException`: `restore needs a VM in which no module was ever installed`), on its thread,
between calls (SP1). `SavedVm.moduleNames()` lets a host see which modules (mods) a save needs before it compiles
anything, `SavedVm.holdsGenerator()` whether it holds generator state, and `SavedVm.ticksPerSecond()` its clock. A
save restores only into a VM whose engine agrees on the built-in generator (5.14): before anything else, a save with
generator state restored into a VM of an engine without the generator, or one without generator state into a VM of an
engine with it, is an `InvalidSaveException` at the `GENERATOR` section's offset, naming the cause, the VM unchanged
and usable. Neither is guessed: dropping the state would change what the scripts draw next, and seeding a generator
the save never had would start a sequence the saved VM never drew from. Likewise for the clock (5.12): a save whose
clock is in seconds, or counts other ticks per second than the engine's, is an `InvalidSaveException` at the offset
of the `COROUTINES` clock, naming both clocks; no deadline is converted, since a count of ticks or seconds means
another time on another clock and no rounding would resume the coroutines as the saved VM would have. A restore runs in four phases (`internal.runtime.RestoreInstaller`):

1. **Prepare**, which changes nothing in the VM: run the install checks of each module against the VM (5.11),
   collecting every difference into one `DefinitionsChangedException`; once they pass, match the save's schema to the
   modules and the host's definitions (5.13.8), asking the hook; build every object of the save detached from the VM,
   through the conversion plans, running codecs and converters; obtain, unlinked, the function slots the values bind
   to. Failures throw `StateMismatchException` or `DefinitionsChangedException`, and the VM is unchanged and usable. A
   module the save lists may replace a function without the VM's permission; its replacement is checked against the
   definitions as they will be once the modules before it in the list are installed. What the migration's `resolve`
   throws, and an `Error` a converter throws, propagates as it is, the VM unchanged and usable; an exception a
   converter throws rejects its value instead (`ValueRejected`). *(M8)* In a metered VM, once the save is decoded, a module that
   owns more active subscriptions in it than `maxSubscriptions` refuses the restore (`IllegalStateException`: `the
   save's module 'm' owns N subscriptions, more than maxSubscriptions C`), the VM unchanged and usable; *(M10)* so does
   a module that started more live coroutines in it than `maxCoroutines` (`the save's module 'm' started N live
   coroutines, more than maxCoroutines C`).
2. **Switch**: install the modules in list order **without running their initialisers**: define units, link, create
   cells, register dependants, reserve and publish their new paths, each module's interface joining the definitions with
   them, so that a snippet compiled in phase 3 finds the fingerprint of every publication it uses (plan amendment 145);
   then make the modules' replacements in installation order, so that of two modules that replaced one function, the one
   later in the saved order is in force, as in the saved VM; write the restored values into the cells, the saved host
   variables and the host arrays; restore the generator, if the engine has one; then recount (V8), the restored
   subscriptions phase 3 registers counted as roots, so that every script of phase 3 runs on exact counts. No script or host code runs. *(M8)* The
   loaded active subscriptions are added to their owners' subscription counts here, so that an initialiser of phase 3
   that subscribes meets the cap as the saved VM would have. *(M10)* The scheduler takes the restored coroutines here,
   before the recount, which counts their frames as roots: its clock and tick, the live coroutines in their saved
   order with their sequence numbers given again from 0, each waiter joining the waiters of the coroutine it awaits,
   and the per-module counts of the coroutines each module started. A coroutine the matcher reset waits in state 0
   for the next tick; one it cancelled is ended, with the cascade it caused.
3. **Initialise**, module by module in list order: run the module's new variables' initialisers in declaration order, or
   a new module's whole initialiser, through a host entry; then add the module's declared handlers and its restored
   subscriptions to the registries at their saved positions. So a handler never runs before its own module's new
   variables are initialised, as at a fresh installation (5.11), and an event an initialiser raises reaches only what is
   listed so far: the declared handlers and restored subscriptions of the modules before it, and the subscriptions its
   own initialisers made, never its own restored subscriptions or those of a later module. A reload differs (5.13.10):
   its subscriptions never leave their registries. Once every initialiser ran, the state is checked for nulls; a use of
   a variable whose initialiser has not run fails at the use (**Reads before an initialiser**, below).
4. **Commit**: the modules count as installed, and the VM's module table lists them in installation order, the saved
   order of a later save.

**Positions and order.** Saved modules take their saved positions, renumbered from 1 in saved order; new modules come
after them, in list order. Installation numbers are these positions, so after a restore they need not follow
installation order, and the VM's installation counter is set to the highest of them, so a later `load` takes the next
number. Nothing relies on that order: the cancellation of a failed installation goes by its number, dependants and
attribution by module name. Registries order entries by these positions (5.12), so a restored VM raises events to its
handlers in the order the saved VM did. Subscriptions get sequence numbers in their saved order, and each registry's
counter continues after them (D3). A module a save of chosen modules left out is a new module here (SM4): it comes
after the saved ones, so its handlers and subscriptions run after theirs where they ran before them in the saved VM.

**Failure.** Restore has **no rollback**: it targets a fresh VM, and a host whose restore failed discards it. A
throwable in phase 2, 3 or 4 (a trap of an initialiser, a JVM error) marks the VM **unusable** and is rethrown. One
flag, checked in `HostEntryState.enter` (which every Java proxy, `vm.function` handle, `vm.event` raise proxy and
snippet handle passes) and explicitly in `Vm`, `GlobalVariable`, `HostArray` and `VmRandom`, makes every later call
throw `IllegalStateException` (`this VM's restore failed; create a new VM`), including handles the host obtained
before `restore`. What initialisers did through host functions, raised events and Java, what codecs did, and what
phase 2 wrote into the host's arrays stay with the host.

**Reads before an initialiser.** Phase 3 runs initialisers with the restored state live: a function value or a
subscription the state holds, or Java code a script handed one to, may run code that uses (reads or assigns) a variable
new to the state, or one a resolution reset, before its initialiser ran, which the checker's analysis of the
initialisers' calls (E0239) cannot see, since the state is not code. At an installation the same use is a compile error
(E0239, E0225), and a handler or a publication takes effect only once the initialiser returned, so no use of a variable
before its initialiser can run; until it runs, its cells hold the JVM's defaults (`0`, `0.0`, `false`, `""`, `null`),
which no code may see. A restore and a reload keep that rule at run time: the use fails where it happens, whatever the
variable's storage and whatever the code would do with the value (plan amendment 144):

- **At the read.** Generated code reaches a cell only through a linkage constant of its class, which the JVM resolves at
  the class's first use of the cell by asking the unit's class loader (5.2). Phase 3 binds, on the VM's thread, a
  registry of the cells whose initialisers have not run (`internal.runtime.PendingVariables`, a `ScopedValue`), which
  the loader asks at each resolution: a pending cell is refused with an `IllegalStateException`, which the JVM wraps in
  a `BootstrapMethodError` that no script code catches. A variable leaves the registry once `VariableInitializers` wrote
  its value or, when a new module's whole initialiser runs, once that initialiser's own body (`$initialize` or one of
  its parts, the innermost script frame) resolves the cell: only the declaration's store can do it first, since
  top-level code may use no variable before its declaration, and the store loads the cell after the call of the
  variable's initialiser. A failed resolution is permanent, but a failed reload discards its classes and a failed
  restore its VM. No class resolved a waiting cell before phase 3 (plan amendment 145): every installation defines its
  classes in a new loader, without a static initialiser, and phase 2 runs no code; a reload gives every variable it
  initialises new cells, never those of the version it replaces, which that version's classes and the importers outside
  the batch hold; and while a replaced module's initialisers run, its publications are withdrawn, so a snippet compiled
  before compiles again and does not find them, and a host's handle on one is retired. A snippet compiled in phase 3 is
  new code too.
- **At the host's handle.** `Vm.variable`, from a host function phase 3 calls, refuses a handle on a published variable
  whose initialiser has not run, which an installation would not have published yet. A reload defines the paths of a
  module only once its initialisers ran, as an installation does; a restore defines them in phase 2.
- **The failure.** Once an initialiser ends, whether it returned or threw, a refused use fails the restore or the
  reload, so that a boundary that catches the refusal, such as Java code, cannot hide it: `the initialiser of 'm.n2'
  used 'm.fresh' before its initialiser ran` (`the initialiser of module 'n'` for a new module's whole initialiser), the
  throwable the initialiser ended with its cause. It ends a restore as any failure after phase 1 does, the VM unusable,
  and a reload with its rollback (5.13.10).
- **No cost outside phase 3.** The check runs only when a constant resolves, once per class and cell, and finds no
  registry outside phase 3. Reads and assignments compile to plain cell accesses, with no check; only the store of a
  scalar variable's declaration pushes the value before the cell, one `swap` more in the module initialiser.

Behind it, two checks remain as a second line (`internal.runtime.UninitialisedReads`), which no use the registry sees
reaches:

- a `NullPointerException` raised in script code, or in the runtime's code a script called, reaching the initialiser as
  it is or as the cause of a `java exception` trap: `the initialiser of 'm.n' raised a NullPointerException: an
  initialiser read a variable before its initialiser ran; not initialised yet: 'm.n', 'm.later'`, the exception its
  cause, the names those of the module's variables whose initialisers had not run, the list cut at the text cap (W2);
- a null left in the state where its type allows none, which a walk of the whole state finds once every initialiser ran:
  the save's first pass with its typed paths, linear in the state and charged to the meter, run only if an initialiser
  ran: `'m.kept[0]' holds null, which its type does not allow: an initialiser read a variable before its initialiser
  ran`.

#### 5.13.10 Hot reload

```java
public List<CompiledModule> compileReload(List<Source> sources, VmDefinitions definitions)   // Engine, any thread
public List<Mismatch> installReload(List<CompiledModule> modules, Migration migration)       // Vm, its thread
public List<Mismatch> reload(List<Source> sources)                                           // Vm: both, DEFAULT
public List<Mismatch> reload(List<Source> sources, Migration migration)                      // Vm: both
```

- **HR1. Compiling a reload.** `compileReload` is `compileAll` (5.8) except that a source whose module is installed in
  the snapshot is a **replacement**: the batch is compiled against the snapshot **without** the interfaces and
  publications of the replaced modules, plus the batch's own interfaces in dependency order, then module name order as
  for `compileAll`. A source of a module not installed is an **addition**; a script moved to another folder is one, its
  old module staying installed (5.8). A replacement that imports, directly or not, an installed module outside the batch
  that imports the replaced module is a cycle, E0304. The compiled modules are marked as compiled for a reload:
  `install` refuses them and `installReload` refuses others (`IllegalArgumentException`).
- **HR2.** `installReload` replaces the batch's modules and adds its additions in one atomic step, between calls
  (SP1).

**The model.** A reload gives a module a **new version of its installation**: it keeps the module's position, name
and installation number, keeps every VM-owned object whose meaning did not change, and replaces its code. "Did not
change" is decided by the **deep layout fingerprints** of 5.13.6, never by type names: a struct parameter or a
captured `List<Damage>` whose layout changed changes the scalarised method type or the columns the code reads, while
its name stays.

| Object of the old installation                          | After the reload                                                         |
|---------------------------------------------------------|--------------------------------------------------------------------------|
| a variable's cells, same name and deep fingerprint      | kept (importers and snippets stay linked); the value is the round trip's |
| a variable whose deep fingerprint changed, removed or new | new cells or none; importers must be in the batch (HR3); new ones initialised in phase 3 |
| an exported function's script and host call sites, same deep fingerprint of the signature | kept, retargeted to the new method (and to its host bridge, 5.5) |
| an exported function removed, or with another deep fingerprint | its call sites retargeted to a `function unavailable` trap (`vm.function` handles then trap); importers must be in the batch |
| a slot that state the round trip rebuilds holds, whose identity binds (B1–B6) to a function with the same deep fingerprint of signature and captures | kept and retargeted; it **takes the identity** of the function it binds to, so a later save writes the current identity; its Java proxies and frozen copies run the new code |
| a slot only Java holds (a proxy or frozen copy given to Java) | bound by its **exact** identity: kept and retargeted if the new code has a function of that identity with the same deep fingerprint, otherwise retired |
| any other slot (no binding, a changed fingerprint, a lambda whose body changed, a function the migration renamed or rebound) | retired with `function unavailable`; the values the round trip rebuilt get slots of their new binding |
| declared handlers                                       | the old ones leave the registries; the new code's are added at the module's position in phase 3 |
| subscriptions, in every registry, and their handles     | kept **by identity** through the round trip, as Java objects are: phase 2 sets each one's handler to its rebuilt value; registry entries and handles, Java-held frozen copies included, stay the same objects |
| a publication, same signature and deep fingerprint, same publisher, same method type or variable layout | its definition record kept with the new version's signature, its cell or call site kept, retargeted in phase 2 if a module of the batch owns it: snippets, `GlobalVariable` handles and path values stay valid |
| a publication changed, removed or moved to another module | retired (`GlobalVariable` handles refuse use, its call site and path value trap `function unavailable`) and the redefinition switch point invalidated in phase 2, so snippet handles relink (5.10); an installed module outside the batch that uses it refuses the reload (HR3); the new definition, if any, is defined in phase 3 after its module's initialiser |
| a replaced function (`permitReplacement`), of the host or of a module | kept replaced, retargeted in phase 2 if a module of the batch owns it; a reload whose new version stops replacing it is refused (`DefinitionsChangedException`); one replacing it with another signature does not compile (E0306); a reload that changes or removes a function another module replaced is refused |
| a published struct variable                             | a module variable: its cells kept if its deep fingerprint is unchanged, otherwise new ones; it has no bridge unit, only a host struct variable has one (5.8) |

The report of a reload lists, after the resolved mismatches, a `FunctionMissing` with the path `<held by Java>` for
every retired slot of a named function or lambda, whose reason is `was retired by a reload: its layout changed` or
`was retired by a reload: it is not in the current code`. No migration is asked about these.

**Checks**, before anything changes:

- **HR3.** Every installed module **outside** the batch that imports or links a replaced module, or uses one of its
  publications, has its recorded interface fingerprints (5.8) compared with the new versions' interfaces; every
  difference, with HR4's, goes into one `DefinitionsChangedException`, each naming the importer and the definition
  (`module 'ui' uses 'combat.Damage', whose layout changed in the reload; reload 'ui' with it`; `..., which the
  reload removes; reload 'ui' with it`). So no compiled code ever sees a definition change type, as 5.9 requires.
- **HR4.** The batch's modules pass the install checks of 5.11 against the VM as it will be: their host dependencies
  current, their publications free, permitted, or their own. A reload cannot change or remove a function another
  module replaced (`module 'b' replaces 'a.f', which the reload removes; a reload cannot change or remove a function
  a module replaced`), and a new version must keep every replacement its old version made (`module 'b' replaces 'f'
  ('fn() -> i32'), and its new version does not replace it; a reload keeps every replacement, since the replaced
  function's definer no longer provides it`).
- **HR5.** The state is matched to the new versions by 5.13.8, through the round trip below.

**One path: the in-memory round trip.** Every reload carries the VM's script state through the format: the writer
encodes every root, with Java objects and active subscriptions passed **by identity** through an identity table the
round trip keeps (a Java table entry of kind 2 holds the object's index in that table instead of a codec's bytes; a
subscription of flag 2 holds an active one's content, then its index in that table, and keeps that object, whose handler
phase 2 sets), and the decoder builds the new graph against the new code through the matcher. A decoder given no
identity table, as `parse` and `restore` are, rejects both, so no file can hold them. Every counted object is rebuilt,
sharing preserved (storage identity is not observable); counts come from the recount. The writable host variables keep
their values, which the round trip's would equal, since a script-value type holds no counted object; the generator and
host arrays are not touched. The cost, a save and a restore of the state on every reload, holding the old graph, the
bytes and the new graph at once (about twice the state's memory), is measured (5.13.15); M9 left a code-only path
out (5.13.17).

**Atomicity.** `installReload` runs in four phases (`internal.runtime.ReloadInstaller`):

1. **Prepare**, which changes nothing: HR1 to HR5, the round trip into detached objects, the new units defined and
   their linkage resolved with the kept objects and new ones. Any failure throws (`StateMismatchException`,
   `DefinitionsChangedException`) and the VM is unchanged; what the migration's `resolve` throws, and an `Error` a
   converter throws, propagates as it is, the VM unchanged.
2. **Switch**, every change recorded in the **journal** (`internal.runtime.ReloadJournal`): write every module's cells
   from the round trip, set each kept subscription's handler, *(M10)* give the scheduler the coroutines of the round
   trip, as a restore does (5.13.9), so that those of a function whose fingerprint the reload keeps resume on its new
   class, retarget kept call sites and slots, retire the slots that did not bind (before any new initialiser can call
   them) and the publications the reload changes or removes, invalidate the redefinition switch point if any
   publication changes, so that snippet handles made in phase 3 link to the new definitions; then recount. No script or
   host code runs.
3. **Initialise**, module by module in batch dependency order, replaced and added alike: the module registers as a
   dependant of what it uses; its new variables' initialisers run in declaration order, or an addition's whole
   initialiser, through a host entry; then its declared handlers join the registries at its position (subscriptions
   never left them); then its new paths are defined and its first replacements made, as an installation makes them once
   its initialiser returned (5.12), and its new interface joins the definitions with them, so that a snippet compiled
   from then on finds the fingerprint of every publication it uses. An event an initialiser raises reaches every kept
   subscription, its own module's included, with its new handler, and the declared handlers of the modules outside the
   batch and of the batch's modules before it, never the declared handlers of its own module or of a later one of the
   batch: unlike a restore's (5.13.9), whose subscriptions are listed module by module. Once every initialiser ran, the
   state is checked for nulls, as after a restore's phase 3; a use of a variable whose initialiser has not run fails at
   the use, as in a restore (5.13.9, **Reads before an initialiser**); either fails the reload, which is rolled back.
4. **Commit**: drop the journal, the scheduler's included; the old units, and the frames the round trip replaced,
   become unreachable once nothing targets them (5.3).

The journal records, before phase 2 changes it, every mutable holder the switch touches, and at the start of phase 2
the VM-wide holders phase 3's code may change:

| Holder                                                          | Journal entry                                          |
|-----------------------------------------------------------------|--------------------------------------------------------|
| the target of each kept script call site, host call site and slot | the old target                                       |
| the identity of each kept slot                                  | the old identity                                       |
| every root cell of every module                                 | the old reference or scalar                            |
| each event registry: its entry array and its subscription counter | the old array and counter                            |
| each subscription's handler value                               | the old value                                          |
| the redefinition switch point                                   | invalidated again on rollback                          |
| the module table and each replaced module's record              | the old record; additions removed                      |
| the installation counter (additions)                            | the old value                                          |
| the definitions: interfaces, publications, retirements, dependant registrations | the old maps (copy-on-write, 5.11)     |
| the VM's path values, converters' caches                        | the old entries                                        |
| struct-global bridge units and the cells of published struct variables | the old ones                                    |
| the generator's state and the writable host variables' values  | the old values                                         |
| *(M10)* the scheduler: its list, clock, tick, counts and each coroutine phases 2 and 3 change | the scheduler journal (M10 design 7.4): the list copied on its first change, each frame before its first change |

**Rollback.** A throwable in phase 2 or 3, an `Error` included, replays the journal backwards, restoring each
subscription's handler; then it withdraws only the subscriptions created after the journaled counters (never one that
existed before, whatever its handler's slot), retires the slots the new code created, releases the new state (a
recount from the old roots), invalidates the switch point again so that snippet handles made in phase 3 relink to the
old definitions, and rethrows. What the reload created and the host may hold traps: the new units' slots, call sites
and host call sites trap `function unavailable`, and an entry it defined is retired, so its `GlobalVariable` handles
refuse use and a snippet naming its path no longer compiles. The VM then runs the old code on the old state, with
these **documented exceptions**, which rollback does not undo:

- what the new initialisers, and handlers their raises ran, did outside the VM's state: printed output, effects of
  host functions, objects given to Java and changes to Java objects;
- a subscription that existed before the reload and that they cancelled through its handle;
- the elements they wrote into host arrays, which are the host's storage.

Their in-place changes to storages reachable from kept cells are undone: the round trip built new storages, which the
rollback drops. So are their writes to any module's variables, inside the batch or outside it: phase 2 journals the
cells of every module, since the round trip writes them all. Only if the rollback itself throws is the VM left
**unusable**, as after a failed restore, with its own message (`this VM's reload failed; create a new VM`); that
throwable propagates instead of the first.

**Relation to redefinition (5.9).** `installReload` replaces module-owned definitions with their dependants. For
**host** definitions 5.9's rule stays: a host that changes the signature of one that modules use saves, creates a new
VM with the new definition, and restores.

#### 5.13.11 Determinism across the boundary

A VM saved, restored with the same code and continued behaves exactly as if it had not been saved:

- **D2. Same inputs.** Restored: every cell, host variable and element, bit for bit (NaN payloads, which no script can
  observe, excepted, 5.14); map insertion order; the generator's state; the clock, in seconds or in ticks, and each
  coroutine's deadline on it; the order of handlers; which holders share
  each storage and function value, so the same changes copy (V8); storages' immortal flags; the identity of Java
  objects among themselves (K6); subscriptions and every handle's sharing of them.
- **D3. Renumbering.** Installation numbers and subscription sequence numbers are VM-internal: only their order is
  observable, and a restore renumbers them in order. Save writes none of them, so saving the restored VM gives the same
  bytes as the original save.
- **D4. Capacities and removed map entries are not observable.** No member exposes a capacity, and none of the
  operations whose behaviour could depend on one does: growth (`add`, `insert`, a map insertion) allocates when the
  storage is full, so *when* it allocates depends on the capacity, *what* it does does not; `swapRemove`, `removeAt`,
  `removeLast`, `clear` and `removeWhere` depend on the length and the elements only; `collection too large` traps on
  the length, or for a map when it holds the maximum number of live entries (a full map with removed entries compacts
  first); map iteration follows the insertion order of the live entries, which compaction keeps; removal marks, sort
  scratch and the map index are internal. So a restored storage has a capacity equal to its length and a restored map
  no removed entries, which keeps V2. Only *when* allocation happens differs, which only M8's budgets could show: M8
  charges them in terms of observable sizes, not capacities (5.13.16).
- **D5. Pending state.** Between calls there is none (SP2): no pin, loan, scoped value, register content or pending
  notification. Snippet caches are rebuilt deterministically.
- **D6. What is not covered**: host state (codecs reconstruct what the host chooses; Java-typed host variables are the
  host's), and restores whose code differs from the saved VM's.

#### 5.13.12 Public API and exceptions

| Type or member                                                              | Role                                         |
|-----------------------------------------------------------------------------|----------------------------------------------|
| `Engine.Builder.declareCodec(String, Class<T>, ValueCodec<? super T>)`      | registers a codec (K1)                       |
| `Engine.Builder.saveHostArray(String)`                                      | opts a declared host array into saves (K8)   |
| `Engine.compileReload(List<Source>, VmDefinitions)`                         | compiles replacements and additions (HR1)    |
| `Vm.save()` → `byte[]`                                                      | saves (5.13.2 to 5.13.4)                     |
| `Vm.save(Set<String>)` → `byte[]`                                         | saves the state of chosen modules (SM1 to SM5) |
| `Vm.restore(SavedVm, List<CompiledModule>)`, `restore(..., Migration)` → `List<Mismatch>` | restores into a fresh VM (5.13.9) |
| `Vm.installReload(List<CompiledModule>, Migration)`, `Vm.reload(List<Source>)`, `reload(..., Migration)` → `List<Mismatch>` | reloads; `reload` compiles first (5.13.10) |
| `SavedVm` (`parse(byte[])`, `formatVersion()`, `moduleNames()`, `holdsGenerator()`, `ticksPerSecond()`) | a validated save; immutable, thread-safe |
| `ValueCodec<T>`; `Migration`, `Mismatch` (sealed, 17 records), `Resolution` | 5.13.7, 5.13.8                               |
| `InvalidSaveException` (an `IllegalArgumentException`); `StateMismatchException` (an `IllegalStateException`) | malformed input (5.13.5); unresolved mismatches (5.13.8) |
| `UnsupportedSaveVersionException` (an `InvalidSaveException`: `version()`, `oldestReadable()`, `newestReadable()`, `isNewer()`) | a format version the library does not read (FMT10) |

No `ScriptType` is added: the host never handles compound script values (X9). **Threads**, as 5.11 sets them:
`SavedVm.parse` and `Engine.compileReload` run on any thread, concurrently with the VM; `save`, `restore`,
`installReload` and `reload` run on the VM's thread, between calls (SP1); codecs and the migration hook run on the
VM's thread inside those calls and may not call the VM (SP3). A `SavedVm` may be restored into several VMs, on their
threads.

| Situation                                                        | Exception                                              |
|------------------------------------------------------------------|--------------------------------------------------------|
| save, restore or reload during a call, or from a codec or hook; a change of modules or definitions in phases 2 to 4 | `IllegalStateException` (SP1, SP3) |
| save meets a Java object without a codec, or a codec throws      | `IllegalStateException` with the path (W1)             |
| malformed bytes                                                  | `InvalidSaveException` with the offset (5.13.5)        |
| a format version the library does not read                       | `UnsupportedSaveVersionException` (FMT10)             |
| a save of chosen modules names one not installed                 | `IllegalArgumentException`                             |
| a save of chosen modules whose state holds a subscription or live coroutine of a module left out | `IllegalStateException` with the path (SM3) |
| a save whose generator state the engine disagrees with (5.13.9)  | `InvalidSaveException` at the `GENERATOR` section       |
| a save whose clock the engine disagrees with (5.13.9)            | `InvalidSaveException` at the `COROUTINES` clock        |
| restore into a VM where a module was installed; any use of a VM whose restore failed after phase 1 | `IllegalStateException` |
| any use of a VM whose reload's rollback failed                  | `IllegalStateException`                                |
| unresolved mismatches                                            | `StateMismatchException` listing them                  |
| an importer outside a reload batch, a host dependency, a publication or a replaced function | `DefinitionsChangedException` (HR3, HR4) |
| a reload-compiled module given to `install`, or the reverse      | `IllegalArgumentException` (HR1)                       |
| an initialiser traps during restore or reload                    | the `ScriptTrap`, after the rollback or with the VM unusable |
| an initialiser uses a variable whose initialiser has not run, or leaves a `null` in the state where its type allows none | `IllegalStateException` naming the variable and the initialiser, or the path (5.13.9), after the rollback or with the VM unusable |
| the migration's `resolve` throws, or a converter throws an `Error` | that throwable as it is, the VM unchanged            |
| a call through an unavailable or retired function                | the `function unavailable` trap                        |
| a metered restore whose module owns more subscriptions than `maxSubscriptions` | `IllegalStateException`, in phase 1: the VM unchanged and usable (M8, AL7) |

No diagnostic or trap is new: E0304 also covers a cycle through an installed importer of a replaced module (HR1), and
`function unavailable` also covers a value bound or loaded unavailable and a slot or call site a reload retired
([language 15](../language/15-runtime-errors.md)).

#### 5.13.13 Sandbox

- **No code from files.** A save holds no code (C1); loading defines no class from its content and generates no
  bytecode. Generated code does not reach the writer, decoder, matcher or journal, which are not on the allowlist
  (5.4).
- **No widening.** A loaded function value binds only to a function the current code defines, of exactly its
  holder's type (B7); every reference has the type its position expects (V11); a subscription binds only to an event
  the engine declares, with the event's handler type (V10); a saved host variable only to a current writable host
  variable of a script-value type, never a read-only one or a constant; a host array only to one the engine declares
  and opts in; a Java value only to an instance of the position's class built by a codec the host registered, or a
  constant of a declared enum (K4, K5). No path, module or class named in a file gives access to anything the code
  could not already reach.
- **No reflection on file content.** Names from the file are looked up in the engine's tables (V6); enum constants
  come from `getEnumConstants()` of a declared class.
- **Bounded cost.** The time and allocation of `parse`, `restore` and a reload's round trip are linear in the input
  (V2), with factors set by the current code (its widest type, its names looked up), but for: the rebuilding of map
  indices, whose probes V9's budget bounds; the sort of the structural types for FMT6, `n log n` comparisons of their
  components; and the hashing of each new string once, in a `HashMap`, whose tree bins bound the comparisons of
  strings chosen to collide. A name, a type's name, a function's display or a path is built only for a mismatch, and
  cut at a fixed length (W2, 5.13.8), a name lookup is memoised by saved entry, and the walks of lambda chains are
  bounded (V4). A saved type's current form is built once, memoised, and only up to the larger of 1,024 nodes and the
  current code's widest type: a save whose types share their components, a few bytes standing for a tree of `2^k`
  nodes, costs its bytes, whether a value, a function's type or a capture names the type. A map key's text in a path
  is read from an index of the map's keys made once per map. Tests count this work: every loop the save or the saved
  state controls reaches `RuntimeHooks.SAVE_WORK`, the writer's too, a character copied or compared a unit; every
  other loop of the save packages and of restore and reload is bounded by a constant or by the current code (the
  table of plan amendment 136); and `LinearWorkTest` checks that the work grows at most about four times when a
  hostile or legitimate save of each shape grows four times.

#### 5.13.14 Known limits

- **An event renamed by the migration is not followed by declared handlers.** `rename` on an `EventMissing` moves the
  saved subscriptions to the new event; declared handlers are code and register on the events the current code names.
  A lambda inside a saved handler of the old event is then asked as a `FunctionMissing`, since its enclosing handler no
  longer exists.
- **One reload batch cannot hold both the module that publishes a function and the module that replaces it**: both
  publish the path, which is E0306, as in a `loadAll` batch. So no reload changes the signature of a replaced
  function: each of the two modules reloads alone, keeping it.
- **A failed restore leaves the VM unusable; a failed reload is rolled back** (5.13.9, 5.13.10), except for the
  documented exceptions of 5.13.10; only a failed rollback leaves the VM unusable.
- **Java-held lambdas whose body changed are retired, not substituted**: substitution needs the state's values, which
  the round trip rebuilds; a slot only Java holds binds by its exact identity.
- **Equal bytes are a property of the writer.** The reader accepts non-canonical encodings (5.13.3).
- **Capacities and removed map entries are not state** (D4); **Java-typed host variables are bindings**, not saved
  (5.13.2).
- **`ValueRejected` reasons that need a faulty codec** (leftover bytes, a `null`, an object of another class) cannot
  be reached from scripts: scripts cannot register codecs. Tests reach them with fixture codecs.
- A map whose keys were chosen to collide may exceed V9's probe budget and not load.

#### 5.13.15 Performance

Measured by the milestone 7 benchmarks ([benchmarks](../milestones/07-serialization-hot-reload/benchmarks.md)) on a
realistic state of ten modules (5,000 structs of ten scalars in a list, three maps of 1,000 entries, 200 capturing
function values, 100 subscriptions, 20 Java objects with a codec), whose save is 199,172 bytes, against a hand-written
Java writer and reader of the same data:

- **Size.** A list of structs costs exactly its scalars in a save: 34.0002 bytes per element of 34 bytes of scalars
  (threshold 1.02 met).
- **Save** takes 2.37 times the Java writer (threshold 2.0, **missed**), and allocates 1,705,480 bytes, 5.2 times the
  allowance of 1.5 times its output plus 64 bytes per object (**missed**).
- **Restore of the state** (a restore's time less a restore of the same modules with an empty state) takes 8.73 times
  the Java reader (threshold 3.0, **missed**); the installation of ten modules takes 754 µs, 75 µs per module.
- **Reload** of one module of that VM takes 1.86 ms and allocates 3.8 MB, about a save plus a restore of the state, as
  the round trip implies; compiling and reloading, 2.45 ms.
- **Paths that existed before.** The checks for a failed or busy VM make the host entry 0.19 ns (5.4%) and a cached
  snippet handle 0.65 ns (13.9%) slower, both beyond the noise; a cold snippet in a warm VM measured 15 to 24 µs
  slower in two pairs of runs and not in a third, which is not explained.

The three missed thresholds and the regressions are open decisions for the owner: to accept them, to have the save
and restore paths optimised (the benchmarks name where their time goes), or to set other thresholds. Nothing on the
paths scripts run between saves changed except those entry checks.

*(M9)* The entry checks read one field (milestone 9 design 9, P3): a cached handle takes 4.95 ns (5.28 in M8), the
host entry 3.84 ns, unchanged within the noise. Save, restore and reload measure as in M8 (save 401 µs, restore
2.04 ms, reload 1.75 ms; milestone 9 benchmarks), and the three missed thresholds stay open.

#### 5.13.16 Questions for the owner

Both were decided as recommended, and stay open to the owner's overruling:

1. **Capacities and allocation budgets.** Saving capacities faithfully would let a tiny hostile file demand a huge
   allocation, against the bound on input. *Decided:* capacities and removed map entries are not state (D4), and M8
   charges its budgets by observable sizes.
2. **"Java functions and bindings cannot be saved."** *Decided:* writable host variables of script-value types are
   saved by path and type; those of declared Java types are bindings, the host's value kept and only name and type
   checked (5.13.2). There is no per-variable opt-in.

#### 5.13.17 Later milestones

- **M8.** Restore and reload are not calls: no budget is charged for building the state. M8's allocation budgets and
  VM size cap must be functions of observable sizes, not capacities (D4); M8 may check the VM size cap in phase 1 of a
  restore. A save, restore or reload is never inside a transactional call (SP1). If M8 saves fault counters, it adds
  a section and a format version.
- **M9.** The **code-only reload path** (keep every object when no live layout changes, decided statically with the
  deep fingerprints) was left out by M9's performance pass (milestone 9 design 9): 1.9 ms per reload is imperceptible
  at editing pace, and keeping objects means retargeting function slots in place, where M7's blockers were. Inspection
  reads the state schema (5.18.1). Watches follow their variable by path, not cell, since a reload may give a variable
  new cells (5.18.2). Module-scope snippets link private cells and functions, which the switch point does not cover:
  they are dropped from the VM's cache when the installation they link ends (5.18.4).
- **M10.** Coroutine frames are entries of `COROUTINES`, referenced by index, in format version 2 (FMT9, V12b); a
  coroutine function whose body fingerprint or frame changed is a `CoroutineChanged`, answered with cancel or reset
  (X11); frames are roots of the walk and of the recount, and a reload's rollback covers the scheduler through its
  journal (5.13.10). Migrating a suspended frame to edited code was left out: a state index of old code has no meaning
  in new code.
- **Not planned:** unloading a module; making `loadAll` all or nothing (a batch of additions through `installReload`
  is atomic); rollback of a failed restore; saving snippets, host bindings or Java proxies; compression; streaming
  saves larger than memory; saving inside a call.
