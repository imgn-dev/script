# Milestone 7: Serialization and hot reload — design

Milestone 7 makes a VM's state outlive the VM and its code. It delivers what the brief lists for it:

1. **the binary format**: a VM saved to bytes and restored into a new VM, deterministic, compact, versioned and safe
   on hostile input (sections 3 to 6);
2. **codecs for Java values**: host-supplied encoders of the objects of declared Java classes held in VM state
   (section 8);
3. **stable function identity**: saved function values, subscriptions and handlers bound to the current code by the
   identities milestone 6 computes (section 7);
4. **schema evolution**: a defined outcome for every addition, removal, type change and rename between the state and
   the code, with a host migration hook (section 9);
5. **hot reload on the same mechanism**: replacing modules in a live VM, matching the state already in memory with
   the matcher a restore uses (section 11);
6. **golden files and hostile-input tests** (section 16).

It cites milestone 6's design as "M6 *n*", milestone 5's as "M5 *n*", the language reference as "language *n*" and
the design as "design *n*". Design 5.13, the milestone-0 draft of this topic, is refined here; section 20 lists where
this design departs from it and from the promises earlier milestones made to milestone 7.

**Scope.** Not in M7: suspended coroutines (M10; the format reserves their room, 4.11); allocation budgets, the VM
size cap and transactional calls (M8, which M7's atomic reload does not need, 11.5); inspection and change
notifications (M9). **The riskiest parts** are the atomicity of reload and restore (11.5), where the failure paths
outnumber the success path, and hostile input (section 6), where one unchecked count is an out-of-memory crash of the
game. Section 23 lists the risks.

## 1. Decisions in brief

| Question                         | Decision                                                                    | Section |
|----------------------------------|-----------------------------------------------------------------------------|---------|
| How is code handled?             | Not saved. The host installs the current modules; the state is matched to them by name and type | 2 |
| What is saved?                   | Observable script state only: cells, writable host variables, storages, function values, subscriptions, the generator, opted-in host arrays | 3 |
| When can a VM be saved?          | Between calls only: no host entry of the VM running                         | 3.2     |
| Format shape                     | Little-endian, sections in a fixed order, a self-describing schema, counted objects in post-order with backward references only, values in columns, CRC32C trailer | 4 |
| Canonical bytes                  | One encoding per state; the loader rejects every other encoding             | 4.10    |
| Hostile input                    | Every count bounded by the bytes left before it allocates; no class named by the file is loaded; no recursion on data | 6 |
| Function values                  | Bound by identity; a changed lambda body binds to its unique counterpart; else the host decides | 7 |
| Java values                      | A codec per class, registered on the engine, writing to `DataOutput`; each object written once | 8 |
| Schema evolution                 | One matcher for restore and reload: additions take defaults, everything else asks the host's `Migration` | 9 |
| Hot reload                       | `vm.reload(sources)`: atomic, code-only when no live type changed, otherwise a full in-memory round trip through the format | 11 |
| Restore and reload failures      | Leave the VM as it was, except effects of new initialisers outside the VM's script state | 10, 11.5 |

## 2. Code handling

### 2.1 Choice: the host installs the modules; the state is matched to them

The brief allows either saving sources and recompiling them on load, or having the host reload modules and matching
the saved state against them. M7 chooses the second, as design 5.13 drafted:

- **C1.** A save holds no code: no source, no class bytes, no compiled artefact. `Vm.restore(save, modules,
  migration)` takes the modules the host compiled for the restoring VM (with `Engine.compileAll`, as for a fresh load)
  and binds the saved state to them through the matcher of section 9.
- **C2.** The host re-declares everything that is not script state: host functions, constants, read-only variables,
  replacement permissions, the event trap listener, the print sink and the host arrays' bindings (3.1).

Why: a game is **patched** after saves exist, and the patched code must run on the old state, which is the schema
evolution the brief asks for; saved sources would resurrect the old code. A save carrying code would also let a shared
save file inject script code into the game, which widens what a file can do (section 14). And a save stays small.

### 2.2 Consequences

- **Hot reload** is the same operation on a live VM: the old installation's state is matched to the new code by the
  same matcher (section 11).
- **Snippets** are code: nothing about them is saved. A restored VM compiles them again on first use; the engine's
  snippet cache may hand it the bytes another VM compiled (design 5.10). Handles from `vm.snippet` belong to the VM that
  made them.
- **Modules whose installation failed** are not part of the VM, so they are not saved. Function values of their
  retired slots (M6 2.5) that VM state still holds are saved as **unavailable** values (4.6), which load as values that
  trap with `function unavailable`, even when a module of that name is installed later.
- **Installation order and batches.** The module list a restore takes is installed in its order, which must be a
  dependency order, as `compileAll` returns it. The saved modules keep their saved **positions** (the order their
  installations began, which orders event handlers, M6 9.5); a module not in the save comes after every saved one,
  in list order (10.2).
- **Publications and replacements** (`export global`, `permitReplacement`) come from the current code, as for any
  installation: a restored module publishes what its current source publishes, and replaces a host function only if
  the host defined it and permitted the replacement again. A published variable is a module variable, saved with its
  module. Ownership of global paths is therefore derived, not saved (M6 17 said "saved with the modules": it comes
  with them).
- **Module initialisers do not run again** on restore or reload; only the initialisers of variables that are new to
  the state (`$init$name`, design 3.5) run, in declaration order (language 2). New modules run their whole
  initialiser.

### 2.3 Alternatives considered

- **Saving sources and recompiling** (rejected above). A hybrid, saving sources as a fallback for modules the host no
  longer has, would still run code from the file.
- **Saving class bytes**: the same objection, and bytes tie a save to a compiler version.

## 3. What is saved, and when

### 3.1 Inventory

| VM state (design 5.1)                                  | In the save                                                   |
|--------------------------------------------------------|---------------------------------------------------------------|
| installed modules: names and positions                 | yes (4.4)                                                     |
| module variables, published ones included              | yes: each cell's value, by declared type (4.7)                |
| host variables defined with `defineVariable`           | yes: path, type, value (4.7)                                  |
| host read-only variables, constants, host functions    | no: host bindings, re-declared by the host (C2; question 24.2) |
| engine definitions, declared classes, events, structs  | no: engine configuration; events and types appear in the schema by name |
| storages reachable from roots                          | yes, each once (4.6)                                          |
| function values reachable from roots                   | yes: identity and captures (4.6, section 7)                   |
| subscriptions and their handles                        | yes, in dispatch order (4.6, 4.7)                             |
| declared handlers                                      | no: code; registered from the current code (language 12)     |
| the random generator                                   | yes: its 64-bit state (4.9)                                   |
| host arrays                                            | only those the engine opts in (4.9)                           |
| Java objects in VM state                               | yes, through codecs (section 8)                               |
| the counters of counted objects                        | no: recomputed by the recount (V9); the immortal flag is saved |
| storage capacities, removed map entries                | no: not observable (D4)                                       |
| installation numbers, subscription sequence numbers    | no: renumbered from positions and order (D3)                  |
| snippet caches, compiled units, call sites, slots      | no: code and linkage, rebuilt by installation                 |
| pin stack, arena, return registers                     | no: empty or meaningless between calls (SP2)                  |
| Java proxies of function values, frozen copies only Java holds | no: Java state; frozen copies VM state holds are saved (8.5) |
| replacement permissions, trap listener, print sink     | no: host configuration                                        |

### 3.2 Save points

- **SP1.** `vm.save()` runs only **between calls**: when no host entry of the VM is running (`HostEntryState`'s
  nesting is 0) and no installation, restore or reload is in progress. Otherwise it throws `IllegalStateException`
  (`a VM can be saved only between calls into it`). So it is refused from a host function a script calls, from a
  Java callback, from an event trap listener and from a codec. A host that wants to save when a script asks records the
  request and saves after the call returns.
- **SP2.** Between calls the pin stack and the arena are empty (M5 3.2, M6 F11), no loan exists, and the reference
  registers hold nothing reachable; save asserts the first two and fails with `IllegalStateException` naming the
  broken invariant, which only a runtime bug causes. If the counts are dirty (M5 R8), save recounts first, as the next
  host entry would.
- **SP3.** Restore and reload run under the same condition, and while any of save, restore or reload runs, every
  method of the VM called from host code (a codec, the migration hook) throws `IllegalStateException`; the new-variable
  initialisers of 10 and 11 are ordinary host entries.

Why between calls only: a running script's locals and pins live in JVM frames that cannot be captured; coroutines
(M10) are the language's way to suspend in the middle of logic, and their frames are VM data.

## 4. The binary format

### 4.1 Layout

```
file     = magic , version , section* , crc
magic    = 89 53 43 52 0D 0A 1A 0A          (8 bytes: 0x89 "SCR" CR LF SUB LF)
version  = u32                              (1 for M7)
section  = kind:u8 , length:varint , content[length]
crc      = u32                              (CRC32C of every byte before it)
```

- **FMT1.** Fixed-width numbers are **little-endian**. Counts, lengths, indices and references are unsigned LEB128
  **varints** of at most 5 bytes for 32 bits, in their shortest form.
- **FMT2.** The magic's first byte is not ASCII and it holds CR LF, SUB and LF, so a text transfer that rewrites line
  ends or a file mistaken for text is detected at once (the PNG convention).
- **FMT3.** Sections come in the order of the table below, each exactly once; the trailer is the last 4 bytes. The
  CRC detects accidental corruption with a clear message before structural decoding; it is no protection against an
  edited file, which section 6 handles.

| Kind | Section       | Content                                                                          |
|------|---------------|----------------------------------------------------------------------------------|
| 1    | `SCHEMA`      | types, function identities, events, codecs and enum classes that the data uses (4.4) |
| 2    | `MODULES`     | module names in position order, each with its variables' names, `let`/`var` and types (4.4) |
| 3    | `HOST`        | writable host variables: path and type, sorted by path (4.4)                     |
| 4    | `JAVA`        | the Java object table: each object's codec and bytes, or enum constant (4.8)     |
| 5    | `OBJECTS`     | counted objects and subscriptions, in post-order (4.6)                           |
| 6    | `ROOTS`       | module variable values, host variable values, registries (4.7)                   |
| 7    | `GENERATOR`   | the random generator's state (4.9)                                               |
| 8    | `HOST_ARRAYS` | opted-in host arrays' contents (4.9)                                             |
| 9    | `COROUTINES`  | reserved: a count of 0 in version 1 (4.11)                                       |

### 4.2 Primitive encodings

| Value                 | Encoding                                                                              |
|-----------------------|---------------------------------------------------------------------------------------|
| `i32`                 | 4 bytes                                                                               |
| `f32`                 | 4 bytes of `Float.floatToIntBits`: every NaN is `0x7FC00000` (design 5.14); `-0.0` kept |
| `bool`                | 1 byte, 0 or 1                                                                        |
| tag                   | 1 byte, the variant's index in the **saved** type                                     |
| `string`              | a header varint `H`: `H & 1 = 1` a new string of `H >>> 2` UTF-16 units, Latin-1 bytes if bit 1 is 0, UTF-16LE if 1; `H & 1 = 0` a back-reference to string `H / 2 - 1` of the file |
| `string?`, nullable Java value | the same with `H = 0` for `null`; `0` is rejected in a non-null position     |
| Java value            | a varint: the index + 1 in the Java table (0 for `null` where nullable)               |
| collection            | a varint: 0 for the installation's empty storage of the type, `n` for object `n - 1` |
| function value        | a varint `(n << 2) | f`: `f` = 0 object `n`; 1 the installation constant of function `n` of the schema; 2 the same, unavailable |
| `Subscription`        | a varint: object `n`                                                                  |

Strings are written exactly, unpaired surrogates included, in the JDK's compact-string choice: Latin-1 when every unit
is at most `0xFF`, UTF-16LE otherwise, which is canonical and needs no transcoding check. Each distinct string is
written once per file, at its first occurrence in file order; later ones are back-references. Text compression is the
host's choice (the bytes compress well: names repeat, columns are homogeneous); the format does not compress.

### 4.3 Values as columns

The data of one type is a list of **leaves**, computed from the saved schema, depth first: a scalar type is one leaf;
a struct is its fields' leaves in field order; a sum type, `Option` or `Result` is its **tag leaf**, then each
variant's fields' leaves in variant order, each **conditional** on its tag (and on every enclosing tag); a collection,
a function value, a `Subscription`, a Java value and a string are single reference leaves.

- **FMT4.** A sequence of `n` values of a type (the elements of a storage, or one value, `n = 1`) is written leaf by
  leaf, each leaf over the `n` values in order, a conditional leaf only for the values whose tags select it. So
  columns are contiguous, unused variant slots are never written (M4 7.1 makes them neutral; the format leaves them
  out), and the encoding is **logical**: by field and variant, never by physical pool slot, which is what lets the
  matcher of section 9 move a field to another slot.
- Leaves of fixed width are bulk-copied (`i32` and `f32` columns are 4 bytes per entry), so a column of 10,000
  `f32`s is one 40,000-byte copy on both sides.

### 4.4 The schema, the module directory and the host variables

The `SCHEMA` section is the writer's schema: everything the data's encoding refers to, in first-use order of the
writer's walk (5.1), each entry referred to by its index.

- **Types**: `i32`, `f32`, `bool`, `string`, `string?`; a Java type by the declared class's script name and
  nullability, an opaque one by its boundary class's binary name (a name, never loaded: V6); a **struct** by its
  qualified name (`combat.Damage`, `vec3`, an engine struct's name) with its fields (name, type); a **sum type** by
  qualified name with its variants (name, form, fields); `Option`, `Result`, `Array`, `List`, `Map` of type indices;
  a **function type** (parameter and result types); `Subscription`. Types refer to each other by index, so recursive
  types through collections (`Node { children: List<Node> }`) are expressible; containment without a collection is
  bounded by the language's limits (V5).
- **Functions**: each identity the data refers to (M6 1.6): kind, module, name, enclosing identity's index, ordinal,
  fingerprint, function type, and, for a lambda, its **logical captures** (name and type in capture order).
- **Events** each subscription refers to (path and parameter types); **codec names** and **enum classes** (script
  names) the Java table uses.

The `MODULES` section lists the installed modules in position order, each with its variables in declaration order
(name, `let` or `var`, type index). The `HOST` section lists the writable host variables sorted by path (UTF-16 order,
not definition order: D2).

### 4.5 Kinds of counted objects

`OBJECTS` holds a count, then each object: a kind byte, then its content.

| Kind | Object          | Content                                                                             |
|------|-----------------|-------------------------------------------------------------------------------------|
| 0    | list or array   | type index, immortal flag (byte), length, elements as columns (FMT4)               |
| 1    | map             | type index, immortal flag, entry count, keys as columns, values as columns, in insertion order |
| 2    | function value  | function index, flags (immortal, unavailable), captures as one value of their logical layout |
| 3    | subscription    | event index, owner module index, active flag, the handler (a function value leaf) if active |
| 4    | reserved        | a coroutine frame (M10); rejected in version 1                                      |

### 4.6 Objects in post-order

- **FMT5.** Every storage, function value with captures and subscription reachable from the roots is written
  **once**, and every reference to it is its index. Objects are written in **post-order** of the writer's walk (5.1):
  an object's references all point to objects written **before** it. So the loader builds each object from objects
  that exist, in one pass, without recursion, and a reference to the object itself or to a later one is malformed
  (V7): no file can describe a cycle, the check M5 16 and M6 17 asked for, by construction.
- Sharing costs nothing: `var x = [0]; for i in 0..40 { x = [x, x]; }` saves 41 objects (M5 16).
- **Installation constants** (M6 F3: named functions, capture-free lambdas, published paths' values) are not objects:
  a reference names their function (4.2), and the loader gives the installation's own value, so they stay shared with
  the code that uses them. **Immortal run-time values** and frozen copies VM state holds are objects with the immortal
  flag (M6 17). A function value whose slot was retired (a failed installation, or a migration's `unavailable`) carries
  the unavailable flag.
- **Subscriptions** are objects so that every handle shares one: an active one is referenced by its registry (4.7)
  and by any handle; a **cancelled** one exists only if a handle refers to it, and has no handler (M6 17's cancelled
  marker), so `cancel` through any handle stays a no-op after a load. A subscription refers to its handler, and a
  handler's captures may hold handles to earlier subscriptions: since captures are values taken when the lambda is
  created, the graph of objects, handles included, is acyclic in every VM, and the post-order applies to it as is.
- **Maps** save their live entries in insertion order. Removed entries and capacities are not saved (D4).

### 4.7 Roots

`ROOTS` holds, in this order: for each module in position order, the values of its variables in declaration order,
each as one value of its declared type (FMT4); the values of the host variables in `HOST` order; then for each event
of the schema, the list of its **active subscriptions** (object indices) in dispatch order (M6 9.5), declared handlers
excluded. A list is ordered by its owners' positions; within one owner, by subscription order.

### 4.8 The Java object table

`JAVA` lists each distinct Java object (by identity, 8.4) the data refers to, in the order the writer's walk first
meets them: a kind byte, then for a **codec** value the codec's index and a length-prefixed block of the codec's
bytes, and for an **enum constant** of a declared enum class the class's index and the constant's name (K5). The
table comes before `OBJECTS`, so codecs run before any VM object exists, and a codec's bytes cannot refer to other
table entries (K3).

### 4.9 The generator and host arrays

`GENERATOR` holds the PCG32 state as 8 bytes (design 5.14; `DeterministicRandom` gains `state()` and
`restoreState(long)`, runtime code outside the allowlist). `HOST_ARRAYS` holds, for each host array the engine opted
in (8.6) in declaration order: its name, its length, then each column by name (`position.x`) with its kind and its
`length` entries.

### 4.10 Canonical order and canonical encoding

- **D1. Same state, same bytes.** The writer's order is fixed by the VM's state alone: modules by position, variables
  by declaration, host variables by path, events by engine declaration order, subscriptions by dispatch order,
  elements by index, map entries by insertion order, objects, Java objects, strings, schema types and functions by the
  walk's first meeting. Identity hash maps serve only to recognise an object already met; nothing iterates a hash
  structure. No identity hash code, capacity, installation number or sequence number is written.
- **FMT6. One encoding per state.** The loader rejects every other encoding of a state: a varint not in its shortest
  form, a string in UTF-16 that Latin-1 could hold, a string that repeats an earlier one instead of referring to it,
  a NaN other than `0x7FC00000`, a `bool` other than 0 or 1, a schema entry or Java object no data refers to, an
  object no reference reaches, objects or Java objects not in the walk's order (the loader replays the walk on what it
  built, V8), host variables out of path order. So a file that loads and is saved again, by the same engine with the
  same code and deterministic codecs, gives the same bytes: the strongest oracle of the tests (16.5).

### 4.11 Versions and reserved room

- **FMT7.** The version is the format's, not the project's. It changes whenever the bytes written for some state
  change, whatever the reason. A reader reads every version up to its own and rejects a later one (`this save was
  written in format 2; this engine reads formats up to 1`). The committed golden files of every version stay and keep
  loading (16.3).
- **Coroutines (M10).** The `COROUTINES` section and object kind 4 are reserved: version 1 writes the section with a
  count of 0 and rejects anything else. M10 writes coroutine frames (counted objects holding a frame's locals, M6 17)
  as objects of kind 4 and the suspended coroutines in that section, as **version 2**, whose reader reads version 1
  files unchanged (they have no coroutine).

## 5. Writing

### 5.1 The walk

`vm.save()` (on the VM's thread, SP1) runs two passes over the state, both with explicit work lists:

1. **Walk.** From the roots in the order of 4.7, each value is visited leaf by leaf with its static type (a cell's
   declared type, an element's from its storage's type, a capture's from its lambda's logical captures). A reference to
   a counted object or subscription not met before is pushed and walked, its own references in the order its encoding
   lists them; it gets its index when its walk completes (post-order). A Java object gets its table index when first
   met. Schema types, functions, events and codecs get theirs when first needed. A reference to an object whose walk
   is in progress is a cycle, which no VM can make (M6 3.1): save throws `IllegalStateException` naming the path, as a
   runtime bug. Static types come from the module's state schema (7.3) and the storages' types, never from
   `ColumnShape`, whose display names are for tools.
2. **Encode.** The sections are written in order into one growing buffer; codecs run here, on the VM's thread, in
   table order. `save` returns a new `byte[]`.

Nothing in the VM changes, except the recount of SP2 when the counts were dirty.

### 5.2 Failures

- **W1.** A Java object whose class has no codec (K4) and is not an enum constant of a declared enum: save throws
  `IllegalStateException` (`cannot save: no codec for com.example.Monster at 'combat.target'`), never dropping it
  (brief). A codec that throws: `IllegalStateException` with the same path, the codec's exception as its cause.
- **W2.** Paths name the value from its root: `combat.target` (module variable), `global player.gold` (host
  variable), then `.field`, `.Variant.field` (`.Some.0` for a positional field), `[3]` (element), `[key]` (map value,
  the key's text form as `VmCounts.keyText` writes it), `.<capture target>`, and `events.entityHit[2].handler` for
  the third subscription of an event. A path through shared data names the first path the walk took.

## 6. Reading untrusted input

`SavedVm.parse(byte[])` checks the whole file; `Vm.restore` then decodes it. Both are one decoder (6.3).

### 6.1 Validation rules

- **V1. Framing.** The magic, a known version (FMT7), the CRC, sections in order with lengths that fit the file
  exactly; each section's content is decoded within its bounds, and ends exactly at its end.
- **V2. Every count before its allocation.** Each count read is checked against the bytes left in its section
  *before* anything is allocated for it: `n` elements of a fixed-width leaf need `n × width` bytes; a string of `n`
  units `n` or `2n`; anything else at least one byte per entry. So every array, string and collection the loader
  allocates is bounded by the input that remains, and the total memory a load allocates is linear in the file's size
  (a test bounds the factor, 16.5). Since capacities are not saved (D4), nothing is allocated beyond the data written.
- **V3. Every index in range.** Type, function, event, codec, module, object, string and Java-table indices refer to
  existing entries; tags to saved variants; a tag column selects the conditional leaves that follow it.
- **V4. Types are well formed.** A field's type is its declared kind (a struct field cannot have a function type
  where the schema says a struct, and so on); variant and field names are unique within their type; a map's key type
  is a key type (language 9.1); nullable forms only where the language has them.
- **V5. No unbounded recursion on data.** Containment within a type is bounded by the language's limits (at most
  `Limits.MAX_NESTING` = 32 levels and `MAX_SCALARS` = 127 scalars per value), checked when the schema is read, so leaf
  lists are computed with bounded depth; a type containing itself without a collection is rejected. Objects are built
  in one pass in order (FMT5), the replay of V8 and the recount use work lists: no recursion follows data.
- **V6. No class named by the file is loaded.** The file names declared classes by their script names, opaque types
  by binary names, codecs by their names and events by their paths; each is looked up in the restoring engine's
  tables, never through `Class.forName` or any loader. Codecs build objects (section 8); the loader only checks that
  each is an instance of the class the position expects.
- **V7. Only backward references.** An object refers only to objects written before it (FMT5); a root, to any object.
- **V8. Canonical encoding** (FMT6), checked as each item is read, and for the order of objects and Java objects by
  replaying the walk on the decoded graph, in linear time.
- **V9. Invariants are re-established, not trusted.** No counter is in the file. A restored VM's `holders`, `pins`
  and `lends` come from the recount (`VmCounts.recount`, M5 R8) over its roots once the state is attached; immortal
  objects keep the flag the file gives; host arrays keep their permanent pin. Maps rebuild their index from the keys
  (a duplicate key is malformed). The tests check `VmInvariants` after every restore and reload (16).

### 6.2 Errors

- **V10.** Malformed input throws `InvalidSaveException` (an `IllegalArgumentException`), with `offset()` the byte
  where decoding found the problem, and a message `invalid save at byte 1234 (OBJECTS, object 17, List<combat.Damage>,
  leaf 'amount'): 900000 entries need 3600000 bytes, 120 are left`. Nothing else escapes a load of malformed bytes:
  no `OutOfMemoryError`, `ArrayIndexOutOfBoundsException`, `NullPointerException`, `ClassCastException` or
  `StackOverflowError` (16.5 tests it on every truncation and mutation of small files and by fuzzing).
- **V11.** A well-formed file that does not match the code throws `StateMismatchException` (9.6), never
  `InvalidSaveException`; codec failures are mismatches (`ValueRejected`, 9.5), since the bytes were well formed.

### 6.3 One decoder

The decoder reads a section into a **sink**: `SavedVm.parse` decodes into a sink that only checks (V1 to V8, with
the schema and the module directory kept in the `SavedVm`); `restore` decodes into a sink that builds objects through
the conversion plans of section 9. A reload's in-memory round trip (11.4) uses the same decoder on bytes the writer
produced. One code path decides what is valid, so the parse and the restore cannot disagree.

## 7. Function identity and binding

### 7.1 What M7 relies on from M6

M6 1.6 gives every function a value can denote an identity: a named function (function, method `T.m`, operator
`T.operator +`) its module and name; a declared handler its module, event and ordinal; a lambda its module,
enclosing identity, ordinal among the lambdas written directly in that body, and **fingerprint** (a SHA-256 prefix
of its parameter types, its captures' names and types and its body's canonical syntax tree); a path value `global`
and the path. Slots key on identities (M6 2.1); values reach code only through slots, which the VM owns, so M7
retargets them; old units unload once no slot targets them.

### 7.2 Binding rules

A saved or live function value is **bound** to a slot of the current code by its identity:

- **B1. Named functions.** By module (after renames, 9.4) and name; the current function's type must equal the saved
  one, types compared by name (9.1). Otherwise `FunctionMissing` (9.5).
- **B2. Lambdas, from the outside in.** The lambda's **root** (the named function, handler or module initialiser at
  the end of its enclosing chain) binds exactly, by B1 or by event and ordinal. Then each level binds among the
  lambdas written directly in the bound enclosing function that have a **value form** (they become values, scoped
  values or constants in the current compilation; inlined and direct lambdas have no slot): first an **exact** match
  (ordinal and fingerprint); else the **candidates**, those with the same function type and the same logical captures
  (names and types): exactly one candidate, or exactly one candidate with the saved ordinal, is a **substitution**,
  which the matcher reports to the host as `LambdaSubstituted` (accepted unless the host refuses it); anything else is
  `FunctionMissing`. Design 5.12 drafted the unique-candidate rule; the ordinal tie-break and the result type are
  added (20.2): the result type because type safety needs the whole function type, the tie-break because a function
  with two lambdas of one signature is common (two `fn(e) => ...` filters) and editing one is the commonest edit.
- **B3. Path values** (identity `global`, path) bind to the VM's path value if a module publishes, or replaced, a
  function at the path with the saved function type; otherwise `FunctionMissing`.
- **B4. Captures.** A bound value's captures are matched to the slot's logical captures by name; each converts by
  the type rules of 9.1 (an exact match has the same names and type names; a captured `Damage` whose layout changed
  converts field by field).
- **B5. Unavailable values** stay unavailable: they bind to an **unavailable slot** of their identity and type, whose
  target traps with `function unavailable` naming their module (M6 2.5).
- **B6. Resolutions** of `FunctionMissing` (9.5): `rebind(module, function)` to a named function of the same type
  (captures dropped), `unavailable()` (B5), `cancel()` (subscriptions whose handler it is are cancelled; other holders
  get B5), or `fail()`, the default.
- **B7. No widening.** A value binds only to a function the current code defines, of exactly the holder's type
  (section 14).

### 7.3 What M7 adds to the compiled module

A `CompilationResult` gains a **state schema** (`ModuleStateSchema`, computed by the compiler on any thread, part of
the compiled module and of no interface fingerprint):

- the module's variables in declaration order: name, script type, `let` or `var`, whether it has an `$init$` method,
  and its cells' linkage names (`player$position$x`);
- the layouts of its types (M4 7.1's `LayoutDescription`), **with each field's default** as a constant value;
- its **function table**: every named function, method and operator (identity, function type, method name and
  descriptor) and every lambda with a value form (identity, function type, logical captures, method), and its
  declared handlers (identity, event).

A slot for a saved value of a function the current code never takes as a value is created on demand from the table:
`ModuleLinks` finds the method by name and descriptor (with the `FunctionValue` parameter dropped, as M6 2.1 does), so
no generated code changes.

### 7.4 Alternatives considered

- **Positional identity only** (module, enclosing, ordinal): editing a body would silently rebind a value to a
  different lambda of another type; rejected, the type check alone is too weak.
- **Fingerprint only**: every edit of a lambda's body would break its saved values; the substitution rule keeps the
  common edit working, reported.
- **Names written in scripts** (`fn@retry(...)`): a language change no host asked for; the host's `rebind` covers
  renames of named functions.

## 8. Codecs for Java values

### 8.1 API

```java
public interface ValueCodec<T> {                                         // be.imgn.script
    void write(T value, DataOutput output) throws IOException;
    T read(DataInput input) throws IOException;
}
public <T> Builder declareCodec(String name, Class<T> type, ValueCodec<? super T> codec)   // Engine.Builder
```

- **K1.** A codec is registered on the engine under a **name** (an identifier, unique) for a class `T` (any class but
  a forbidden type, design 5.15, `String`, a boxed or primitive class, or a record declared or mapped as a struct,
  which are struct values; at most one codec per class). The name, not the class, goes into the file, so a host can
  rename a class and keep its saves, and the loader never loads a class named by the file (V6).
- **K2.** `write` receives a non-null object and writes into a `DataOutput`, which is big-endian and specified, with
  canonical NaNs in `writeFloat` and `writeDouble`; `read` reads a `DataInput` bounded by the bytes `write` wrote,
  must consume all of them, and must return a non-null instance of `T`. A codec must be deterministic: the same object
  in the same host state writes the same bytes (D1 depends on it). Reading past the block throws `EOFException`;
  leftover bytes, a `null`, an object of another class or any exception becomes a `ValueRejected` mismatch with the
  value's path (9.5). Codecs run on the VM's thread and may not call the VM (SP3).
- **K3.** Codecs may write only primitives, strings and bytes: no references to other VM values or table entries.
  A host whose objects refer to each other writes identifiers (an entity's id) and resolves them in `read` against
  its own restored world, which is the usual game design: the host's objects are the host's.

### 8.2 Choosing the codec of a value

- **K4.** For an object of class `C`, save uses the codec of `C`, else of the nearest superclass of `C` that has one,
  else of the first interface with one, found breadth first in the order of design 5.15's nearest declared supertype
  (the interfaces of `C` and of each superclass in declaration order, then their superinterfaces). The order is that of
  the class hierarchy, so the choice is deterministic. On load, the codec named in the table reads the object; the
  loader checks that the result is an instance of the position's Java class (`Monster` for a cell of type `Monster?`).
- **K5. Enums without codecs.** A constant of a **declared enum class** with no codec is saved as its class's script
  name and its constant's name, and loaded with the declared class's own constants (`Class.getEnumConstants()` of the
  engine's class, never a class named by the file). A missing constant is `EnumConstantMissing` (9.5).

### 8.3 Opaque values and proxies

Opaque values (an undeclared class seen as opaque, design 5.15) follow K4 like declared ones: the host registers a
codec for their class or base type. A Java proxy of a script function (M6 5.2) stored back into VM state as a Java
value is a Java object like any other: the engine has no codec for it, and saving fails with its path (W1), since it
wraps a function of one VM.

### 8.4 Identity, sharing and null

- **K6.** Each distinct object (by `==`) is written once in the table and referred to by index, so two holders of one
  `Monster` hold one object after a load. Two equal but distinct objects stay distinct.
- **K7.** `null` is written by the VM (4.2), never given to a codec; a nullable position may hold it.

### 8.5 Java objects in captures and frozen copies

Captures and frozen copies are VM data like any other: a Java object captured by a lambda whose value VM state holds,
or held by a frozen storage a Java callback stored into VM state (M6 5.2), is saved through its codec at its path
(`ui.onClick.<capture target>`). A frozen copy that only Java holds is not VM state and is not saved.

### 8.6 Host arrays

```java
public Builder saveHostArray(String name)                                 // Engine.Builder
```

- **K8.** By default a host array's contents are the host's and are not saved (brief; language 10.10). `saveHostArray`
  opts a declared host array in: save writes its length and each column by name (4.9). Restore requires the VM's host
  array to be **bound** to arrays long enough for the saved length, which the host binds before `restore`; it copies the
  columns in and sets the length. A column of the save that the current element type lacks, a saved array the engine no
  longer declares or opts in, and arrays too short are `HostArrayMismatch` (9.5); a current column the save lacks keeps
  the contents the host bound.

### 8.7 Alternatives considered

- **Codecs with their own writer and reader types**: two more public types; `DataOutput` and `DataInput` are the
  JDK's, specified, endian-fixed and enough for primitives, strings and bytes.
- **Nested references from codecs to other table entries**: a reference graph between host objects needs a two-phase
  construction for cycles; K3's identifiers are simpler and what games use.
- **Codecs by Java class name in the file**: a class name from the file would be loaded (V6), and renaming a class
  would break every save.

## 9. Schema evolution

One matcher decides how state written against one version of the code becomes state of another, for a restore (the
file's schema against the restoring modules) and for a reload (the old installations' state schemas against the new
ones). Everything below applies to both, except the rows about host variables, codecs and host arrays, which only a
restore meets.

### 9.1 Matching types

- **X1. By name.** Structs and sum types match by qualified name (after renames, 9.4); built-in vectors and `quat` by
  name; engine structs by script name; declared Java classes by script name; opaque types by binary name. `Option`,
  `Result`, collections and function types match structurally, element by element; function types need equal
  parameter and result types by name, with no conversion.
- **X2. Fields by name, variants by name** (M4 17's promise): a struct's fields match by name, whatever their order; a
  sum type's variants by name, whatever their tags; a variant's fields by name, positional fields being named `0`,
  `1`, ...; a change of variant form matches by these names.
- **X3. Widening without a hook**: `string` to `string?`, a Java type `T` to `T?`, and a Java type to a declared
  supertype when every saved object is an instance of it (checked per value: `ValueRejected` otherwise). Nothing else
  converts implicitly: `i32` to `f32` loses information (brief) and asks the host.
- **X4. Zero values.** An added field takes its declared default (a constant, 7.3); without one, the type's **zero
  value**: `0`, `0.0`, `false`, `""`, `null` for a nullable type, `None`, the installation's empty collection, a struct
  of its fields' defaults or zero values; types without one (a sum type other than `Option`, `Result`, a non-null Java
  type, a function type, `Subscription`) ask the host (`FieldAdded`). Variant fields have no defaults (language 5.5),
  so they take zero values.

### 9.2 Outcomes

The default outcome of each case, and what the migration hook may choose instead (9.5):

| Element                | Added                              | Removed                              | Type changed                          | Renamed                                |
|------------------------|------------------------------------|--------------------------------------|---------------------------------------|----------------------------------------|
| module variable        | its initialiser runs (2.2)         | `VariableMissing`: fail; drop, rename | `VariableTypeChanged`: fail; reset (its initialiser runs), convert | removed + added, unless renamed on `VariableMissing` |
| host variable          | the host's value stays             | `HostVariableMissing`: fail; drop, rename | `HostVariableTypeChanged`: fail; reset (keep the host's value), convert | as removed, rename |
| struct or variant field | default or zero value (X4); else `FieldAdded`: fail; replace | `FieldMissing`: fail; drop, rename   | `FieldTypeChanged`: fail; reset (default or zero), convert | as removed, rename |
| variant                | nothing (no saved value uses it)   | `VariantMissing` if a saved value uses it: fail; rename | its fields, by the field rows | as removed, rename |
| struct or sum type     | nothing                            | `TypeMissing` if saved data uses it: fail; rename | a kind change (struct to sum) is its holders' type change | as removed, rename |
| named function, method | nothing                            | `FunctionMissing` per saved value's identity: fail; rebind, unavailable, cancel | the same (B1) | rebind |
| lambda                 | nothing                            | B2: exact, substitution (`LambdaSubstituted`: accept; fail, unavailable), else `FunctionMissing` | the same | the same |
| declared handler       | registered from the code           | gone with the code                   | the code's                            | the code's                             |
| module                 | installed, its initialiser runs    | `ModuleMissing`: fail; drop, rename   | —                                     | rename on `ModuleMissing`              |
| event                  | nothing                            | `EventMissing` if subscriptions use it: fail; cancel, rename | its parameter types differ: `EventMissing` | rename |
| publication            | from the code (2.2)                | from the code; a reload checks importers (11.3) | from the code; importers checked | from the code |
| Java class or codec    | —                                  | `CodecMissing`: fail; replace        | a value of another class: `ValueRejected` | codecs go by name (K1) |
| enum constant          | —                                  | `EnumConstantMissing`: fail; replace | —                                     | as removed                             |
| host array (opt-in)    | the host's contents stay           | `HostArrayMismatch`: fail; drop      | a column's kind: `HostArrayMismatch`  | column names match by name             |

- **X5.** A mismatch is asked **once per schema element** (one `FieldMissing` for `combat.Damage.crit`, however many
  values hold it); value-level mismatches (`ValueRejected`, `FunctionMissing` once per identity, `CodecMissing` and
  `EnumConstantMissing` once per codec or constant, naming the first path) are asked as they are met.
- **X6.** A conversion that makes two keys of one map equal (a key struct lost a field) is `ValueRejected` at the
  map's path: fail, or drop the later entry in insertion order.
- **X7.** Values that a resolution drops (a dropped variable's list, a dropped module's subscriptions) are not attached;
  what they referred to is collected. A dropped module's subscriptions are cancelled; handles to them load as
  cancelled.

### 9.3 Matching modules and variables

Saved modules match current ones by name (after renames). Variables match by name within their module; a variable
that changed `let` to `var` or back keeps its value (state is state; importers are checked by fingerprints, 11.3). A
variable that became a constant is removed. A `let` whose initialiser changed keeps its saved value, as language 2
says of every variable: tunables belong in `const` declarations, which are code (13.4 documents it for hosts).

### 9.4 Renames

Renames are resolutions (9.5): the hook answers `rename("health")` to `VariableMissing(combat, hp)`, then the saved
`hp` binds to the current `health`, whose own initialiser does not run. A rename that targets something the save also
has, or two saved elements renamed to one, fails the match. Renaming a type renames it in every type that mentions it
and in function types, so values flow through. Renaming a module renames its types (`old.Damage` becomes
`new.Damage`) and its functions' identities.

### 9.5 The migration hook

```java
@FunctionalInterface
public interface Migration {                                  // be.imgn.script
    Migration DEFAULT = mismatch -> mismatch instanceof Mismatch.LambdaSubstituted
            ? Resolution.accept() : Resolution.fail();
    Resolution resolve(Mismatch mismatch);
}

public sealed interface Mismatch {                            // each record documents the resolutions it accepts
    String description();                                     // the message a failure reports
    record ModuleMissing(String module) implements Mismatch {}
    record VariableMissing(String module, String variable, String type) implements Mismatch {}
    record VariableTypeChanged(String module, String variable, String savedType, String currentType) ... {}
    record HostVariableMissing(String path, String type) ... {}
    record HostVariableTypeChanged(String path, String savedType, String currentType) ... {}
    record TypeMissing(String type) ... {}
    record FieldMissing(String type, String field) ... {}              // a variant field: type "combat.Shape.Circle"
    record FieldAdded(String type, String field, String fieldType) ... {}
    record FieldTypeChanged(String type, String field, String savedType, String currentType) ... {}
    record VariantMissing(String type, String variant) ... {}
    record FunctionMissing(String function, String functionType, String reason, String path) ... {}
    record LambdaSubstituted(String saved, String current) ... {}
    record EventMissing(String path, String reason) ... {}
    record CodecMissing(String codec, String path) ... {}
    record EnumConstantMissing(String enumClass, String constant, String path) ... {}
    record ValueRejected(String path, String reason, @Nullable Object value) ... {}
    record HostArrayMismatch(String hostArray, String reason) ... {}
}

public final class Resolution {                               // factories; instances are immutable
    public static Resolution fail();          // the default: the mismatch is reported
    public static Resolution accept();        // LambdaSubstituted
    public static Resolution drop();          // a missing module, variable, host variable, field, host array; a rejected map entry
    public static Resolution reset();         // a changed variable (its initialiser) or field (default or zero); a host variable keeps the host's value
    public static Resolution rename(String currentName);    // a missing module, variable, host variable, type, field, variant, event
    public static Resolution replace(@Nullable Object value);  // FieldAdded, CodecMissing, EnumConstantMissing, ValueRejected
    public static Resolution convert(Function<@Nullable Object, @Nullable Object> converter);  // a changed type
    public static Resolution rebind(String module, String function);   // FunctionMissing
    public static Resolution unavailable();   // FunctionMissing, LambdaSubstituted
    public static Resolution cancel();        // FunctionMissing (its subscriptions), EventMissing
}
```

- **X8. Host values.** `replace` and `convert` work on host values only, as `vm.call` boxes them (design 2): `Integer`,
  `Float`, `Boolean`, `String`, an object of a Java type, `null` for a nullable type. They apply where the type is one
  a host variable can have; elsewhere (a struct, a sum type, a collection) the answer is not accepted, and so is a value
  of the wrong class. The host's way to rebuild compound state is `reset`, or an exported function it calls after the
  restore. A converter runs once per value.
- **X9.** The hook runs on the VM's thread, during preparation, before anything in the VM changes (10.1); it may not
  call the VM (SP3). An answer the mismatch does not accept counts as `fail` and says so in the report. An exception
  from the hook propagates unchanged and the VM is left as it was.
- **X10.** `Mismatch` is sealed so that hosts can switch on it; M10 adds a record for suspended coroutines whose
  body changed (design 5.12: cancel, restart or migrate), which a host's exhaustive switch then has to handle.

### 9.6 Failure report

When any mismatch resolves to `fail`, the operation throws `StateMismatchException` (an `IllegalStateException`) after
the whole match, so that the host sees every problem at once, as with compile errors: `unresolved()` lists the
mismatches in the matcher's order (modules by position, then variables, types, functions, events, Java values), and
the message lists the first ten descriptions (`module 'combat': variable 'hp' of type 'i32' is not in the current
code`). The VM is as it was.

### 9.7 Alternatives considered

- **Migrations written in the script language** (a `migrate` block per module): more expressive for compound values,
  but a language feature with its own typing of old types, and the brief asks for host hooks. Hosts can still run an
  exported function after a restore.
- **Renames declared up front** (a builder of rename rules): renames in answers need no second API and are asked only
  when something is actually missing.
- **Implicit numeric conversions** (`i32` to `f32` on load): the language forbids implicit lossy conversion; `convert`
  makes it one line for the host.
- **Errors for added fields without defaults**: would make adding `armor: i32` break every save; zero values are the
  language's neutral values (design 5.2).

## 10. Restore

### 10.1 Procedure

```java
SavedVm save = SavedVm.parse(bytes);                                  // any thread: validates everything (section 6)
Vm vm = engine.newVm(printSink);
vm.defineFunction("roll", ...); vm.defineVariable("player.gold", ScriptType.I32, 0); ...   // host bindings (C2)
vm.hostArray("particles").bind(count, xs, ys, alive);                // if opted in (K8)
vm.restore(save, engine.compileAll(sources, vm.definitions()), migration);
```

`restore` requires a VM in which no module was ever installed (`IllegalStateException` otherwise), on its thread,
between calls (SP1). It runs in four phases:

1. **Prepare** (changes nothing in the VM): run the install checks of each module against the VM (design 5.11),
   match the save's schema to the modules (section 9), asking the hook; build every object of the save detached
   from the VM, through the conversion plans, running codecs and converters; obtain, unlinked, the function slots the
   values bind to (7.3). Failures throw `StateMismatchException` or the install check's
   `DefinitionsChangedException`, and the VM is unchanged.
2. **Install**: install the modules in list order **without running their initialisers** (a new module, not in the
   save, is installed without it too, for now): define units, link, create cells, register dependants, reserve and
   publish paths, retarget replaced paths; write the restored values into the cells, the host variables, the
   registries (declared handlers of each module first, from its code, then its restored subscriptions) and the host
   arrays; restore the generator. Every write of state the VM had before is recorded in a **journal** (the old value
   of each host variable, the generator's state, the host arrays' lengths). No script or host code runs.
3. **Initialise**: in list order, run each restored module's new variables' initialisers in declaration order, and
   each new module's whole initialiser, its declared handlers registered when it returns (design 5.11), each through
   a host entry.
4. **Commit**: recount (V9); the modules count as installed, their interfaces join the definitions.

### 10.2 Positions and order

Saved modules take their saved positions, renumbered from 1 in saved order; new modules come after them, in list
order. Registries order entries by these positions (M6 9.5), so a restored VM raises events to its handlers in the
order the saved VM did, whatever order the host's list installs them in. Subscriptions get sequence numbers in their
saved order (D3).

### 10.3 Failure

A throwable in phase 2 or 3 (a trap of an initialiser, a JVM error) **rolls back**: every module the restore installed
is uninstalled as a failed installation is (M6 2.5: slots retired, subscriptions cancelled, cells released, paths
freed), the journal is replayed backwards, and the throwable is rethrown. The VM is then as it was before `restore`,
except for what initialisers did through host functions, raised events and Java callbacks (the rule of design 5.2 for
failed installations); the host may try again on the same VM.

## 11. Hot reload

### 11.1 API

```java
public List<CompiledModule> compileReload(List<Source> sources, VmDefinitions definitions)   // Engine, any thread
public void installReload(List<CompiledModule> modules, Migration migration)                // Vm, its thread
public void reload(List<Source> sources)                                                    // Vm: compileReload + installReload
public void reload(List<Source> sources, Migration migration)
```

- **HR1. Compiling a reload.** `compileReload` is `compileAll` (M6 6.4) except that a source whose module is
  installed in the snapshot is a **replacement**: the batch is compiled against the snapshot **without** the
  interfaces and publications of the replaced modules, plus the batch's own interfaces in dependency order. A source of
  a module not installed is an **addition**. A replacement that imports, directly or not, an installed module outside
  the batch that imports the replaced module is a cycle, E0304 (`modules 'a' and 'b' import each other: a imports b, b
  imports a`). The compiled modules are marked as compiled for a reload; `install` refuses them and `installReload`
  refuses others (`IllegalArgumentException`).
- **HR2.** `installReload` replaces the batch's modules, and adds its additions, in one atomic step (11.5), between
  calls (SP1).

### 11.2 The model

A reload gives a module a **new version of its installation**: it keeps the module's position, its name, its
installation number and every VM-owned object whose meaning did not change, and replaces its code. Old units become
unreachable and unload (design 5.3) once nothing targets them.

| Object of the old installation                          | After the reload                                                         |
|---------------------------------------------------------|--------------------------------------------------------------------------|
| a variable's cells, same type and layout                | kept, with their values: importers and snippets stay linked              |
| a variable whose type changed (9.2)                     | new cells, value converted; importers must be in the batch (11.3)        |
| a removed variable                                      | cells released; importers must be in the batch                           |
| a new variable                                          | new cells, initialiser run (phase 3)                                     |
| an exported function's script call site and host call site, same signature | kept, retargeted to the new method (and `f$host`, M4 17)        |
| an exported function removed or with a new signature    | its call sites retargeted to a `function unavailable` trap (host handles from `vm.function` then trap); importers must be in the batch |
| a function slot whose identity binds (B1 to B3) with the same function type and the same capture layout and capture types | kept, retargeted: every value of it, Java proxies and frozen copies included, runs the new code |
| any other slot                                          | retired with `function unavailable` (Java-held values then trap); values in VM state are rebound (7.2) |
| declared handlers                                       | the old ones leave the registries, the new code's are registered at the module's position, in declaration order |
| subscriptions it owns                                   | kept, in their order, their handlers bound by 7.2                        |
| a publication, same signature                           | its definition record, cell or call site kept: snippets stay valid      |
| a publication changed or removed                        | retired (`GlobalVariable` handles refuse use) and the redefinition switch point invalidated, so snippets relink (design 5.10); importers checked (11.3) |
| a replaced host function (`permitReplacement`)          | kept replaced with the same signature; a reload that stops replacing it or changes its signature is refused, since the host's implementation is gone (`DefinitionsChangedException`) |
| a published struct variable                             | its cells and bridge unit kept if its layout is unchanged; otherwise new ones (M4 17) |

### 11.3 Checks

Before anything changes (phase 1 of 11.5):

- **HR3.** Every installed module **outside** the batch that imports or links a replaced module, or uses one of its
  publications, has its recorded interface fingerprints (M6 6.5) compared with the new versions' interfaces; the first
  difference throws `DefinitionsChangedException` naming the importer and the definition (`module 'ui' uses
  'combat.Damage', whose layout changed in the reload; reload 'ui' with it`). So no compiled code ever sees a
  definition change type, as design 5.9 requires; changing an interface means reloading its users with it.
- **HR4.** The batch's modules pass the install checks of design 5.11 against the VM as it will be (their host
  dependencies current, their publications free, permitted, or their own).
- **HR5.** The state of the replaced modules is matched to the new versions by section 9, the old state schema playing
  the save's part. Function values anywhere in VM state whose slots belong to a replaced module are bound by 7.2.

### 11.4 Code-only and migrating reloads

- **HR6. Code-only.** When the match changes no live data (no variable changes type, no type that live data holds
  changes layout, no bound value changes its capture layout), no object is rebuilt: the reload swaps code, cells for
  added and removed variables, slots and registries. Its cost is proportional to the batch's code, not to the state.
  This is the common case: editing function bodies, adding functions, variables or methods.
- **HR7. Migrating.** Otherwise the whole script state of the VM goes through an **in-memory round trip**: the writer
  of section 5 encodes every root, with Java objects passed by identity instead of through codecs (no codec is needed
  for a reload, and host objects keep their identity), and the decoder of 6.3 builds the new graph against the new
  code through the matcher's plans. Every counted object is rebuilt, sharing preserved; storage identity is not
  observable (no reference equality on collections), and counts come from the recount. Its cost is that of a save and a
  restore, which a developer pays for changing a layout.

### 11.5 Atomicity

`installReload` runs the phases of 10.1 on a live VM:

1. **Prepare** (changes nothing): HR1 to HR5; for a migrating reload, the round trip into detached objects; define the
   new units and resolve their linkage, with the kept objects of 11.2 and new ones. Any failure throws
   (`StateMismatchException`, `DefinitionsChangedException`) and the VM is unchanged.
2. **Switch**, recorded in the journal: retarget the kept call sites and slots, attach the new cells and, when
   migrating, every root's new value; swap the registries' arrays; install additions without their initialisers;
   update the definitions (interfaces, publications, retirements). No script or host code runs.
3. **Initialise**: the new variables' initialisers of the replaced modules, in batch order then declaration order, and
   the additions' initialisers, each through a host entry. They run against the new code and the new state.
4. **Commit**: drop the journal; retire the old slots that did not bind, release removed cells; recount when
   migrating; invalidate the switch point if a publication changed; the old units become unreachable.

A throwable in phase 2 or 3 replays the journal backwards (targets, roots, registries and definitions get their old
values), retires the slots the new code created and cancels the subscriptions it made (M6 2.5), and rethrows. The VM
then runs the old code on the old state, except for effects of the new initialisers through host functions, events and
Java, and for their writes into kept cells, which design 5.2's rule for failed installations already accepts. M8's
transactional calls, once they exist, could make phase 3 fully undoable; M7 does not need them.

### 11.6 What old code and old values do

- Running old code: none, since a reload happens between calls (SP3).
- A function value of the old code in VM state runs the new code (its slot was kept and retargeted, or it was rebound),
  or is `unavailable`, or the reload failed (B6). A Java proxy follows its slot: new code, or `function unavailable`
  when its slot was retired (a callback whose lambda changed signature must be fetched again).
- Event handlers: the new declared handlers from the next raise; subscriptions keep their place.

### 11.7 Relation to redefinition (design 5.9)

Design 5.9 rejects redefining a host definition with another signature while installed modules depend on it, and
said "replacing a definition together with its dependants ... is hot reload". M7 implements that for module-owned
definitions (module variables, exported functions, types, publications), which `installReload` replaces with their
dependants. For **host** definitions, the rule of 5.9 stays: a host that changes the signature of a host definition
that modules use saves the VM, creates a new VM with the new definition, and restores, the type change handled by
`HostVariableTypeChanged` or by recompiled modules (20.2 records the departure).

### 11.8 Alternatives considered

- **Reload as save and restore into a new VM**: loses Java proxies, snippet handles and `GlobalVariable` handles the
  host holds, and costs the whole state for every edit.
- **Rebuilding only the objects whose types changed**: a value whose type is unchanged can capture or contain one
  whose type changed (a `fn()` value of another module capturing a `List<Damage>`); finding them all is the walk of
  HR7, which then might as well rebuild, and a partial rebuild would have to fix up shared objects. Layout changes are
  rare edits.
- **Refusing type changes in reload**: the brief asks for one mechanism with saves; migrating reloads give it.
- **Reloading one module at a time only**: an interface change needs its importers reloaded with it (HR3).

## 12. Determinism across the boundary

A VM saved, restored with the same code and continued behaves exactly as if it had not been saved (brief):

- **D2. Same inputs.** Restored: every cell, host variable and element, bit for bit (NaN payloads, which no script
  can observe, excepted, design 5.14); map insertion order; the generator's state; the order of handlers (10.2); which
  holders share each storage and function value, so the same changes copy (M5 2.3's invariant, V9); immortal flags;
  the identity of Java objects among themselves (K6); subscriptions and every handle's sharing of them.
- **D3. Renumbering.** Installation numbers and subscription sequence numbers are VM-internal: only their order is
  observable, and a restore renumbers them in order. Save writes none of them, so saving the restored VM gives the
  same bytes as the original save (16.2).
- **D4. Capacities and removed entries are not observable** to scripts (no member exposes them; they decide when a
  storage grows, which only allocation shows). They are not saved: a restored storage has a capacity equal to its
  length, a restored map no removed entries. This keeps V2 (every allocation bounded by the input). M8 must therefore
  charge its budgets in terms that do not depend on capacities: the observable sizes of the data (question 24.1).
- **D5. Pending state.** Between calls there is none (SP2): no pin, loan, scoped value, register content or pending
  notification (M9 delivers notifications when the call returns). Snippet caches are rebuilt deterministically.
- **D6. What is not covered**: host state (codecs reconstruct what the host chooses; a host object that refers to VM
  callbacks through Java proxies must re-fetch them), and restores whose code differs from the saved VM's.

## 13. Public API

### 13.1 Additions

| Type or member                                                              | Role                                         |
|-----------------------------------------------------------------------------|----------------------------------------------|
| `Engine.Builder.declareCodec(String, Class<T>, ValueCodec<? super T>)`      | registers a codec (8.1)                      |
| `Engine.Builder.saveHostArray(String)`                                      | opts a declared host array into saves (K8)   |
| `Engine.compileReload(List<Source>, VmDefinitions)`                         | compiles replacements and additions (HR1)    |
| `Vm.save()` → `byte[]`                                                      | saves (sections 3 to 5)                      |
| `Vm.restore(SavedVm, List<CompiledModule>)`, `restore(..., Migration)`      | restores into a fresh VM (section 10)        |
| `Vm.installReload(List<CompiledModule>, Migration)`                        | reloads (section 11)                         |
| `Vm.reload(List<Source>)`, `reload(List<Source>, Migration)`                | compiles and reloads                         |
| `SavedVm` (`parse(byte[])`, `formatVersion()`, `moduleNames()`)             | a validated save; immutable, thread-safe     |
| `ValueCodec<T>`                                                             | 8.1                                          |
| `Migration`, `Mismatch` (sealed, 17 records), `Resolution`                  | 9.5                                          |
| `InvalidSaveException` (an `IllegalArgumentException`)                      | malformed input (V10)                        |
| `StateMismatchException` (an `IllegalStateException`)                       | unresolved mismatches (9.6)                  |

`moduleNames()` lets a host see which modules (mods) a save needs before it compiles anything. No `ScriptType` is
added: the host never handles compound script values (X8).

### 13.2 Thread rules

Consistent with design 5.11: `SavedVm.parse` and `Engine.compileReload` run on any thread, concurrently with the VM;
`save`, `restore`, `installReload` and `reload` run on the VM's thread, between calls (SP1); codecs and the migration
hook run on the VM's thread inside those calls and may not call the VM (SP3). A `SavedVm` may be restored into several
VMs, on their threads.

### 13.3 Exceptions

| Situation                                                        | Exception                                              |
|------------------------------------------------------------------|--------------------------------------------------------|
| save, restore or reload during a call, or from a codec or hook   | `IllegalStateException`                                |
| save meets a Java object without a codec, or a codec throws      | `IllegalStateException` with the path (W1)             |
| malformed bytes                                                  | `InvalidSaveException` with the offset (V10)           |
| restore into a VM where a module was installed                   | `IllegalStateException`                                |
| unresolved mismatches                                            | `StateMismatchException` listing them (9.6)            |
| an importer outside a reload batch, a host dependency, a publication or a replaced host function | `DefinitionsChangedException` (HR3, HR4) |
| a reload-compiled module given to `install`, or the reverse      | `IllegalArgumentException` (HR1)                       |
| an initialiser traps during restore or reload                    | the `ScriptTrap`, after the rollback (10.3, 11.5)      |
| a call through an unavailable or retired function                | the `function unavailable` trap (B5, 11.2)             |

### 13.4 Documentation for hosts

`Vm`'s Javadoc and the design state that `let` and `var` module variables are state (their initialisers do not run
again), `const` declarations are code (a reload shows their new value), and module initialisers' effects that must
happen on every load belong in an exported function the host calls (language 2).

## 14. Sandbox

- **No code from files.** A save holds no code (C1); loading defines no class from its content and generates no
  bytecode. Generated code does not change in M7, so the allowlist (design 5.4) and the constant-pool audit stay as
  they are; the new runtime code (writer, decoder, matcher, journal) is not on the allowlist, and no generated code
  reaches it.
- **No widening.** A loaded function value binds only to a function the current code defines, of exactly its holder's
  type (B7); a subscription only to an event the engine declares, with the event's type; a host array only to one the
  engine declares and opts in; a Java value only to an instance of the position's class built by a codec the host
  registered, or a constant of a declared enum (K4, K5). No path, module or class named in a file gives access to
  anything the code could not already reach.
- **No reflection on file content.** Names from the file are looked up in the engine's tables (V6); enum constants come
  from `getEnumConstants()` of a declared class.
- **Bounded cost.** Allocation linear in the input (V2), time linear in the input (every pass is a linear walk; map
  rebuilding is linear in expectation, and keys chosen to collide cost time, never memory or a wrong result, as at run
  time, design 5.14).

## 15. Diagnostics, traps and exception kinds

- **Compile diagnostics:** none new. E0304 also covers a cycle through an installed importer of a replaced module
  (HR1); its message names the installed module.
- **Traps:** none new. `function unavailable` (`TrapKind.FUNCTION_UNAVAILABLE`, M6) also reports a value bound
  `unavailable` by a migration or loaded unavailable, and a slot or call site a reload retired; its description names
  the function and why: `function unavailable: 'combat.update.<lambda>' was removed by a reload`.
- **Exceptions:** 13.3. The messages of every `Mismatch` are listed with their records in the Javadoc and tested
  word for word (16.3).

## 16. Testing

### 16.1 Round trips of every kind of value

Each row is checked in every **holder**: a module variable, a host variable (host types only), a struct field, a
variant field, an element of a list, of an array, a map key (key types) and value, a capture of a function value, and,
for function values, a subscription. A round trip saves, restores into a new VM with the same modules, compares every
value and the counts, saves again and compares bytes.

| Kind                                   | Cases                                                                         |
|----------------------------------------|-------------------------------------------------------------------------------|
| `i32`                                  | `0`, `-1`, `MIN_VALUE`, `MAX_VALUE`                                           |
| `f32`                                  | `0.0`, `-0.0`, infinities, the smallest subnormal, NaNs of several bit patterns (one canonical in the file) |
| `bool`                                 | both                                                                          |
| `string`, `string?`                    | empty, ASCII, Latin-1, beyond Latin-1, unpaired surrogates, repeated (back-references), `null` |
| Java values                            | a codec value, the same object twice, two equal objects, a subclass through a base codec, a declared enum constant, an opaque value, `null`, no codec (W1) |
| structs                                | nested, a vector, `quat`, an engine struct, a struct global (record)          |
| sum types                              | unit, positional and named variants, nested sum types, `Option`, `Result`    |
| collections                            | the empty constant, a mortal empty list, shared storages (two holders, holders 2 after the load), nested sharing (`x = [x, x]` 40 times: 41 objects), immortal (saturated) storages, a map with removed entries (insertion order kept), struct and sum-type elements and keys |
| function values                        | a named function, a method, an operator, a capture-free lambda, a mortal capturing lambda, an immortal run-time value, a frozen copy stored by a Java callback, a published path's value, an unavailable value of a failed installation |
| subscriptions                          | active ones of several owners, the order across modules, a cancelled one shared by two handles, a handle captured by another handler |
| the generator                          | state after draws; the next 1,000 draws equal                                 |
| host arrays                            | opted in (contents restored), not opted in (untouched), too short (mismatch) |

### 16.2 Continuing after a round trip

- `ContinuationTest`: a set of scripts (an entity update loop, a quest with subscriptions that cancel themselves, a
  dialogue state, collections changed in place, random draws) runs `n` steps uninterrupted, and again with a save and
  restore after step `k`, for every `k`; the outputs, the final save's bytes and the counts must be equal.
- `RandomContinuationTest`: a seeded generator of operation sequences over a fixed module (lists, maps, sharing,
  closures, subscriptions, cancels, raises, draws), with saves at seeded points, chained several times
  (save, restore, continue, save, ...); outputs and final bytes compared with the uninterrupted run. Fixed seeds in the
  build; a longer run under a profile.
- Save twice, same bytes (D1); save of the restored VM equals the original save (D3).

### 16.3 Golden files

`script/src/test/resources/saves/v1/` holds, per case, a script, the committed `.save` produced by running it, and the
expected output of continuing it. `GoldenSaveTest` checks that running the script saves exactly the golden bytes, and
that restoring the golden and continuing prints the expected output. **Rule:** a golden file is never regenerated. If
a change makes the first check fail, the format changed: the version increases (FMT7), the new version gets its own
golden folder, and the old folder stays, with the second check (old files load) still required. The cases cover every
section, every object kind and every leaf kind, plus a VM with no module.

Schema evolution (`SchemaEvolutionTest`, Java): for each row and column of 9.2, a save made with one version of a
module and restored with another, with the default migration (the exact `StateMismatchException` message) and with
each accepted resolution (the resulting values); the same cases through `installReload`, which must give the same
outcomes (one mechanism). Renames of every kind, a dropped module with subscriptions, lambda substitution (unique,
tie-break by ordinal, ambiguous), a rebind, map key collisions, codec failures, host arrays.

### 16.4 Reload

`HotReloadTest`: code-only and migrating reloads; importers outside the batch with unchanged and changed fingerprints
(refused, VM unchanged); a batch with importers; additions only (atomic `loadAll`); publications kept, changed,
removed (snippet relinking); a replaced host function kept and dropped (refused); Java proxies of kept and retired
slots; `vm.function` handles of kept and removed functions; declared handlers replaced at their position; a new
variable's initialiser that traps (rollback: a save before and after the failed reload gives the same bytes, and the
old code runs); old units unloaded (a weak reference to the old loader is cleared after collection).

### 16.5 Corrupted, truncated and hostile input

- **Truncation** of each golden file and of small saves at **every** offset: `InvalidSaveException`, with an offset at
  most the length.
- **Mutation** at every offset of small saves (each byte XORed with `0x01`, `0x80`, `0xFF`, and set to `0x00`), twice:
  as is (the CRC catches it) and with the CRC recomputed (structural validation). Each outcome is an
  `InvalidSaveException`, a `StateMismatchException`, or a successful restore whose save equals the mutated input
  (FMT6).
- **Fuzzing** with a fixed seed (`SaveFuzzTest`): random multi-byte mutations, insertions, deletions, splices of two
  saves, inflated varints and length fields, with the CRC recomputed, 20,000 inputs in the build, more under a profile.
  The same oracle, plus: no other throwable; allocation measured with `ThreadMXBean.getThreadAllocatedBytes` at most
  64 times the input's size plus a constant; time per input bounded.
- **Hand-written hostile files**: a length of 2^31; a count beyond the section; a forward and a self reference; an
  unreferenced object; a type containing itself without a collection; 33 levels of nesting; non-shortest varints; a
  UTF-16 string Latin-1 could hold; a duplicate string; a non-canonical NaN; a `bool` of 2; a tag beyond the variants;
  a duplicate map key; a class name in an opaque type that names `java.lang.Runtime` (never loaded); an unknown codec;
  a later format version; a coroutine object.

### 16.6 Script suite

New directives (the suite's README documents them):

| Directive                                   | Meaning                                                                       |
|---------------------------------------------|-------------------------------------------------------------------------------|
| `// setup: save and restore`                | between sections: the runner saves, creates a new VM, performs again the setup directives that define host bindings, restores with the modules loaded so far, checks that saving the new VM gives the same bytes and that `VmInvariants` holds, and continues there |
| `// reload: name`                           | starts a section holding a new version of the installed module `name`, or a new module; consecutive reload sections form one batch, reloaded with `vm.reload` |
| `// expect reload error: message`           | the reload (or restore) of the comment's section fails with this message (its first line); the runner checks that a save before and after gives the same bytes |
| `// setup: migration ANSWER`                | the runner's migration answers a mismatch: `drop variable m.x`, `rename variable m.x to y`, `reset variable m.x`, `rename type m.T to U`, `rename field m.T.f to g`, `rename variant m.T.V to W`, `rebind m.f to g`, `unavailable m.f`, `cancel event e`; every mismatch it sees is printed as `migration: DESCRIPTION`, so `// expect:` lines check substitutions and answers |
| `// setup: no round trip`                   | excludes the file from the round-trip pass (below), with a comment saying why |

**Round-trip pass.** The runner runs every file of the suite a second time with a save and restore after each module
and snippet section and at the end, and requires the same outputs, the same traps and equal bytes for the final saves
of both runs. So every feature the suite covers is covered across a save. The standard test engine registers codecs
for its fixture classes; files whose fixtures hold Java callbacks or VM handles opt out. If the pass doubles the
suite's time beyond what the build tolerates, the plan restricts it to the end-of-file round trip (risk 23).

New directories: `saves/` (round trips, sharing, subscriptions, the generator, host arrays) and `reload/` (code-only
and migrating reloads, evolution through `// reload:`, rollback, every `Mismatch` message reachable from a script).

### 16.7 Example

`be.imgn.script.examples.saves` (the brief's "save-and-resume round trip"): a small adventure (inventory map, quest
subscriptions, a party list, random loot through a host dice function, a `Monster` declared class with a codec by id),
played for some turns, saved, restored into a new VM, continued, and compared with an uninterrupted run; then restored
with a patched module (a field added, a variable renamed through a migration); then a hot reload of a quest's handler.

## 17. Benchmarks

A **realistic state** (`SaveBenchmark`): 5,000 entities in a `List` of a struct of 10 scalars, three `Map<string,
i32>` of 1,000 entries, 200 function values with captures, 100 subscriptions, 20 Java objects with a codec, ten modules
of twenty variables. Java baselines hold the same data in plain Java (primitive arrays for the entities, `HashMap`s,
records) and serialise it by hand with a `ByteBuffer` (save) and back with validation of lengths (load). Measured
under the noise rule of M6's benchmarks (three forks, five warm-up and five measured iterations, `-prof gc`, the
ratio taken in the script's favour).

| Benchmark                          | Measures                                           | Threshold                                     |
|------------------------------------|----------------------------------------------------|-----------------------------------------------|
| `SaveBenchmark.save`               | `vm.save()` of the state                           | ≤ 2.0 × the Java writer                       |
| `SaveBenchmark.restore`            | `SavedVm.parse` + `restore` (modules precompiled)  | ≤ 3.0 × the Java reader (reported: the part spent installing modules) |
| `SaveBenchmark.bytesPerElement`    | bytes of the entity list per element               | ≤ 1.02 × its scalars' bytes                   |
| `SaveBenchmark` allocation         | save; restore                                      | save ≤ 1.5 × the output's size + 64 B per object; restore reported against the state's size |
| `ReloadBenchmark.codeOnly`         | `installReload` of one edited module with three importers (compilation excluded) | ≤ 1 ms                                         |
| `ReloadBenchmark.migrating`        | the same with one changed struct layout            | ≤ 1.5 × save + restore of the state            |
| `ReloadBenchmark.endToEnd`         | `vm.reload` including compilation                  | reported                                      |
| earlier benchmarks                 | rerun                                              | unchanged within the noise (M7 changes no generated code or hot runtime path) |

## 18. Alternatives considered

Besides those of 2.3, 7.4, 8.7, 9.7 and 11.8:

- **A pre-order stream with inline objects** (design 5.13's draft: depth-first, back-references): the loader would need
  a work list to build parents after children and a separate cycle check; post-order makes every reference backward
  and acyclicity structural.
- **Row-major element encoding**: per element, all its fields; slower to write and read than column copies, and
  compresses worse.
- **Physical pool slots in the file**: ties the format to the slot assignment of M4, which a field added to another
  variant changes; logical leaves (FMT4) match by name.
- **Varints for every number**: smaller for small integers, but no bulk copies; columns of `i32` stay fixed width.
- **Saving capacities**: a hostile file could claim a 2^31 capacity for an empty list, which no input-size bound can
  allow (D4, question 24.1).
- **Big-endian** (`DataOutput`'s order): little-endian matches the machines games run on and `ByteBuffer` views; the
  choice is fixed either way (codecs' blocks are big-endian inside, being the host's bytes).
- **A text format, `java.io.Serializable`**: forbidden by the brief.
- **Lazy decoding of value sections** (`SavedVm.parse` checking only the header): a malformed file would fail in the
  middle of a restore; full validation first is simpler to reason about, and the restore phases still never fail on
  malformed bytes.

## 19. Interaction with later milestones and non-goals

- **M8.** Restore and reload are not calls: no budget is charged for building the state. M8's allocation budgets and
  VM size cap must be functions of observable sizes, not capacities (D4); M8 may check the VM size cap on restore
  (a save larger than the restoring VM's cap is refused, a check M7's phase 1 leaves room for). Transactional calls
  journal writes; a save, restore or reload is never inside one (SP1). Fault counters are M8's: if M8 saves them, it
  adds a section and a format version (FMT7). The rollback of 11.5 shares M6's retirement machinery, which M8's module
  disabling also uses.
- **M9.** Inspection reads the state schema of 7.3 and the type descriptions of the matcher. A migrating reload gives
  variables new cells, so watches (change notifications) are keyed by path, not by cell; M9 decides whether a restore
  or reload notifies every watch. Per-module timing is unaffected.
- **M10.** Coroutine frames are counted objects of kind 4 in `OBJECTS` and suspended coroutines go into `COROUTINES`,
  in format version 2 (4.11); a coroutine whose `coroutine fn` body fingerprint changed is a new `Mismatch` record
  with cancel, restart or migrate (design 5.12); frames are roots of the walk and of the recount.
- **Non-goals of M7:** unloading a module (`Vm.unload`); making `loadAll` all or nothing (M6 17 noted that unloading
  would allow it; a batch of additions through `installReload` is atomic, and `loadAll`'s documented behaviour stays);
  saving snippets, host bindings, Java proxies; compression; streaming saves larger than memory; saving inside a call.

## 20. Promises honoured and departures

### 20.1 Promises earlier milestones made to M7

| Promise                                                                         | Made in           | Kept by        |
|---------------------------------------------------------------------------------|-------------------|----------------|
| NaN written in one canonical form                                               | M1 14, design 5.14 | 4.2           |
| only new variables' `$init$` run on restore and reload                          | M2, language 2, design 3.5 | 2.2, 10.1, 11.5 |
| exported-function call sites retargeted, module classes replaced on reload      | M2 17, design 5.5 | 11.2           |
| the generator's state is saved                                                  | M2, language 14.5, design 5.14 | 4.9   |
| global definitions saved in definition order                                    | M2, design 5.9    | departure (20.2) |
| replacing a definition together with its dependants                             | M2, design 5.9    | 11.7, partly (20.2) |
| Java objects through codecs registered on the engine by class                   | M3 17             | section 8      |
| struct and sum values matched by field and variant name, not slot or tag        | M4 7.1, 17; M4 review R-m7 | X2, FMT4 |
| unused slots are neutral                                                        | M4 7.1, M5        | FMT4 (not written) |
| both call sites of a bridged function retargeted; a struct global's bridge regenerated when its layout changes | M4 17 | 11.2 |
| storages enumerable from their shape; written once with back-references in a deterministic order | M5 16 | FMT5 (post-order) |
| holders from the recount, pins 0 but host arrays', lends 0                      | M5 16, R8         | V9             |
| the installation's empty storage saved as such                                  | M5 16             | 4.2            |
| saturated (immortal) storages keep their flag                                   | M5 16, review S1  | 4.5            |
| a save whose references make a storage reach itself is rejected                 | M5 16, review m7  | V7             |
| an added field's column filled with its default                                 | M5 16             | X4             |
| storages survive hot reload, rebuilt only when their element layout changes     | M5 16             | HR6, HR7 (departure: a migrating reload rebuilds all) |
| host arrays saved only on opt-in, columns by name                               | M5 16, language 9.9, 10.10 | K8   |
| runtime walks use explicit work lists                                           | M5 review S7      | V5, 5.1        |
| capacity saved                                                                  | M5 16             | departure (D4) |
| function values saved as identity and captures; installation constants by identity | M6 17          | 4.2, 4.6       |
| immortal run-time values saved with their flag; no scoped value reachable       | M6 17, F3, F11    | 4.6, SP2       |
| path values bound to the path's current owner                                   | M6 17, review S7  | B3             |
| a cancelled subscription shared by handles saved as one marker                  | M6 17             | 4.6            |
| slots, script call sites and declared handlers retargeted or replaced on reload; old units unload | M6 17, design 5.3, 5.12 | 11.2 |
| importers' interface fingerprints rechecked, with a reload-time `DefinitionsChangedException` | M6 6.5, 17 | HR3 |
| registries save subscriptions with owner and order                              | M6 17             | 4.7, 10.2      |
| declared handlers are code, replaced in declaration order                       | M6 9.2, language 12 | 11.2         |
| counted objects reaching themselves rejected                                    | M6 3.1, 17        | V7, 5.1        |
| global ownership comes with the modules; permissions are re-granted             | M6 17             | 2.2            |
| binding: exact, else a unique lambda of the same enclosing function and signature, reported, else error or hook | design 5.12 | B2 (extended) |
| `loadAll` can become all or nothing                                             | M6 6.4, 17        | not taken (19) |
| the save-and-resume example                                                     | M2, design 1.4    | 16.7           |
| fixtures and directives for save and load in the script suite                   | M0 6              | 16.6           |

### 20.2 Departures

- **Host bindings and definition order.** Read-only host variables, constants and functions are not saved; writable
  host variables are saved by path, sorted, not in definition order (D1, question 24.2): a host that defines its
  globals in another order still gets identical bytes.
- **Capacities and removed map entries** are not saved (D4), against M5 16's "its length and capacity".
- **Post-order objects** instead of design 5.13's first-visit order (FMT5).
- **A migrating reload rebuilds every object**, not only storages whose layout changed (11.8).
- **Host definitions with dependants** change through save, new VM and restore, not in place (11.7).
- **Binding** adds the result type and the ordinal tie-break to design 5.12's rule (B2).
- **Restore failures roll back** instead of leaving a half-restored VM, which design 5.13 did not say.

## 21. Traceability to the brief

| Brief requirement ("The VM", "Serialization" and related)                             | Sections          |
|----------------------------------------------------------------------------------------|-------------------|
| saved to and restored from a compact binary format of our own design                   | 4, 5, 6, 10       |
| no JSON or text format, no `java.io.Serializable`                                      | 4, 18             |
| all VM state: module state, handlers, function values, the generator; coroutines       | 3.1, 4.6, 4.7, 4.9; 4.11 (M10) |
| code handled: sources recompiled, or modules reloaded and state matched; decided       | 2                 |
| Java functions and bindings not saved; re-declared; reconnected by name and type      | C2, 3.1, 9.2, 10.1 |
| values of declared Java classes need an engine codec; failure names the path          | 8, W1, W2         |
| host-owned data columns the host's unless it opts in                                   | K8                |
| schema evolution for variables, fields, variants, functions; defaults, errors or hooks | 9                 |
| hot reload of a module on the same mechanism                                           | 11 (HR5, HR7)     |
| magic number, format version, fixed endianness                                         | 4.1, FMT1, FMT7   |
| no identity hash codes or hash iteration order; same state, same bytes                | D1, FMT6          |
| untrusted input: validate everything, bound allocations, no class named by the file instantiated, clear errors | 6, 14 |
| determinism across the boundary                                                        | 12, 16.2          |
| tests: round trips, continuation, golden files, evolution, corrupted and truncated    | 16                |
| stable function identity across recompilation and save and load, anonymous functions included; outcome when gone | 7 |
| hot reload: old classes unloadable; script state across reload                       | 11.2, 11.6, 16.4  |
| VM save and load in the benchmark, time and allocation                                 | 17                |
| a save-and-resume example                                                              | 16.7              |
| script tests with directives for save and load                                         | 16.6              |
| the threading split (compile off-thread, install on-thread)                            | 13.2, HR1         |
| sandbox: nothing reaches undeclared classes                                            | 14                |

## 22. Changes to the language reference and the design

**Language reference:** 02 (what restore and reload run; `let` versus `const` for tunables); 06 (6.11: binding of
saved function values, substitution, `function unavailable` after a reload); 09 (9.9 trimmed: saving is done; capacity
not part of a value); 10 (10.10 opt-in; codecs, a short section on Java values in saves); 11 (11.1, 11.3: reload of
modules, positions); 12 (handlers on reload and restore); 15 (the `function unavailable` causes).

**Design:** 02 (public API of 13); 05-01 (codecs on the engine, the state schema); 05-02 (cells kept across reload,
the journal); 05-03 (unloading on reload); 05-08 (reload and interface checks, publications on reload); 05-09 (11.7);
05-12 (binding rules B1 to B7); **05-13 rewritten** from this design; 05-14 (D1 to D5); 05-15 (codecs, enums); 05-17
(opt-in); 06-testing (golden files, fuzzing, the round-trip pass); README index.

**Other:** the script suite's README (16.6), `docs/DIAGNOSTICS.md` (E0304's new case), the examples' index.

## 23. Risks

| Risk                                                                                  | Mitigation                                                                |
|---------------------------------------------------------------------------------------|---------------------------------------------------------------------------|
| **Rollback of restore and reload** misses an object (a slot left retargeted, a cell attached) | one journal type for every switch; tests compare a save before and after every failed reload and restore (16.4, `expect reload error`); fault injection with `RuntimeHooks` at each phase-2 step |
| **Hostile input** finds an unchecked count or an exception other than `InvalidSaveException` | one decoder (6.3); every-offset truncation and mutation; fuzzing with an allocation bound; hand-written cases (16.5) |
| **Canonical-encoding checks** reject a file the writer produced (writer and checker disagree) | the replay of V8 uses the writer's walk; every golden and every round trip re-saves and compares |
| **Binding heuristics surprise developers** (a substitution to the wrong lambda of one signature) | substitutions reported through the hook (`LambdaSubstituted`), printed by the runner; tie-break only within one enclosing function and type |
| **State schema out of step with the runtime layout** (cells named differently from the schema) | the schema is computed from the same `Layouts` and linkage names; a test walks every installed module and checks each schema variable against its cells |
| **Round-trip pass cost** over 1,800 script files                                      | measured in the plan's first step; fall back to the end-of-file round trip |
| **Migrating reload latency** for large states                                         | only on layout changes; measured (17)                                     |
| **Codecs that are not deterministic** break D1 silently                               | documented (K2); the round-trip tests of the fixtures' codecs compare bytes |
| **Golden files** regenerated by mistake                                               | the rule of 16.3 in the test's Javadoc; goldens read-only in review       |

## 24. Questions for the owner

The work goes on with the recommended choice in each case.

1. **Capacities and allocation budgets.** The brief asks both that every allocation of a load be bounded by the input
   and that a restored VM behave exactly like one never saved. A list emptied after growing keeps its capacity; saving
   that capacity faithfully lets a tiny hostile file demand a huge allocation. Recommended: capacities and removed map
   entries are not state (D4), and M8 charges budgets by observable sizes, so that the two requirements hold together.
   The alternative (saving a logical capacity and growing physically on demand) adds a field and slow-path logic to
   every storage for an effect only budgets can show.
2. **"Java functions and bindings cannot be saved."** "Bindings" could mean every host-defined global, or only
   functions and the values the host binds for scripts to read. Recommended: writable host variables, which scripts
   change, are saved state (restored over the value the host defines, by path and type); read-only variables and
   constants are bindings the host re-declares.
