# Milestone 7: Serialization and hot reload — design

Milestone 7 makes a VM's state outlive the VM and its code. It delivers what the brief lists for it: **the binary
format**, deterministic, compact, versioned and safe on hostile input (sections 3 to 6); **codecs** for objects of
declared Java classes in VM state (8); **stable function identity**, binding saved function values, subscriptions and
handlers to the current code (7); **schema evolution** with a host migration hook (9); **hot reload** of modules in a
live VM through the decoder and matcher a restore uses (11); **golden files and hostile-input tests** (16).

It cites milestone 6's design as "M6 *n*", milestone 5's as "M5 *n*", the language reference as "language *n*" and
the design as "design *n*". Design 5.13, the milestone-0 draft of this topic, is refined here; section 20 lists where
this design departs from it and from the promises earlier milestones made to milestone 7. Review findings are cited
by their ids in `reviews.md`: B1 to B5, S6 to S16 and m17 to m29 from round 1; R2-S1 to R2-S9 and R2-m1 to R2-m12
from round 2.

**Scope.** Not in M7: suspended coroutines (M10; the format reserves their room, 4.11); allocation budgets, the VM
size cap and transactional calls (M8); inspection, change notifications and a faster reload path (M9). **The riskiest
parts** are the rollback of a failed reload (11.5), where the failure paths outnumber the success path, and hostile
input (section 6), where one unchecked count is an out-of-memory crash of the game. Section 23 lists the risks.

## 1. Decisions in brief

| Question                         | Decision                                                                    | Section |
|----------------------------------|-----------------------------------------------------------------------------|---------|
| How is code handled?             | Not saved. The host installs the current modules; the state is matched to them by name and type | 2 |
| What is saved?                   | Observable script state only: cells, writable host variables of script-value types, storages, function values, subscriptions, the generator, opted-in host arrays | 3 |
| When can a VM be saved?          | Between calls only: no host entry of the VM running                         | 3.2     |
| Format shape                     | Little-endian, sections in a fixed order, a self-describing schema with each type once, counted objects in post-order with typed backward references, values as recursive column sequences, CRC32C trailer | 4 |
| Canonical bytes                  | The writer is canonical and deterministic; the reader validates what safety needs, not canonicity | 4.10, 6 |
| Hostile input                    | Every count bounded by the bytes left before it allocates; allocation follows the data, never the type; references type-checked; no class named by the file is loaded; no recursion on data | 6 |
| Function values                  | Bound by identity; the lambdas of one function bound as one assignment, by fingerprint first; unique substitutions accepted by default and reported | 7 |
| Java values                      | A codec per class, registered on the engine, writing to `DataOutput`; each object written once | 8 |
| Schema evolution                 | One matcher for restore and reload: additions take defaults, everything else asks the host's `Migration` | 9 |
| Hot reload                       | `vm.reload(sources)`: one path, an in-memory round trip of the script state through the format, atomic with a journal | 11 |
| Kept slots and call sites        | Only when a deep layout fingerprint of their parameters, results and captures is unchanged; others are retired | 11.2 |
| Restore failures                 | Mismatches reported before anything changes; after the switch, a failed restore leaves the VM unusable | 10.3 |
| Reload failures                  | The VM is as it was, except the documented effects of new initialisers     | 11.5    |

**Owner decisions after design review round 1.** Blockers B1 to B5 adopted as the reviewer proposed (4.3, 4.6, V11,
7.2, 11.2). The four cuts of S16: no rollback for restore (10.3), one reload path (11.4; the code-only path is M9's,
19), no reader-side canonical enforcement (4.10, 16.5), one continuation test (16.2). Host variables of declared Java
types are bindings, not saved (3.1, question 24.2). Capacities and removed map entries are not state (D4, question
24.1).

## 2. Code handling

### 2.1 Choice: the host installs the modules; the state is matched to them

The brief allows either saving sources and recompiling them on load, or having the host reload modules and matching
the saved state against them. M7 chooses the second, as design 5.13 drafted:

- **C1.** A save holds no code: no source, no class bytes, no compiled artefact. `Vm.restore(save, modules,
  migration)` takes the modules the host compiled for the restoring VM (with `Engine.compileAll`, as for a fresh load)
  and binds the saved state to them through the matcher of section 9.
- **C2.** The host re-declares everything that is not script state: host functions, constants, read-only variables,
  host variables of Java types (3.1), replacement permissions, the event trap listener, the print sink and the host
  arrays' bindings.

Why: a game is **patched** after saves exist, and the patched code must run on the old state (schema evolution);
saved sources would resurrect old code and let a shared save inject code into the game (section 14).

### 2.2 Consequences

- **Hot reload** is the same operation on a live VM, through the same decoder and matcher (section 11).
- **Snippets** are code: nothing about them is saved; a restored VM compiles them again on first use (design 5.10).
- **Modules whose installation failed** are not part of the VM. Function values of their retired slots (M6 2.5) that
  VM state still holds are saved as **unavailable** values (4.2), which trap with `function unavailable` after a load,
  even when a module of that name is installed later.
- **Installation order.** The module list a restore takes is installed in its order, a dependency order as
  `compileAll` returns it. Saved modules keep their saved **positions** (which order event handlers, M6 9.5); a module
  not in the save comes after every saved one, in list order (10.2).
- **Publications and replacements** (`export global`, `permitReplacement`) come from the current code and the host's
  permissions, as for any installation; ownership of global paths comes with the modules (M6 17). A module the save
  lists replaces what its code replaces without the restoring VM's permission, which the saved VM gave and which the
  host cannot give again for a path a module of the list publishes (10.1); a module new to the save needs it. A
  published variable is a module variable, saved with its module.
- **Module initialisers do not run again** on restore or reload; only the initialisers of variables that are new to
  the state (`$init$name`, design 3.5) run, in declaration order (language 2). New modules run their whole initialiser.

## 3. What is saved, and when

### 3.1 Inventory

| VM state (design 5.1)                                  | In the save                                                   |
|--------------------------------------------------------|---------------------------------------------------------------|
| installed modules (names, positions) and their variables, published ones included | yes: each cell's value, by declared type (4.4, 4.7) |
| writable host variables of **script-value types** (`i32`, `f32`, `bool`, `string`, their nullable forms, record-mapped structs without Java-typed fields) | yes: path, type, value (4.7) |
| writable host variables of declared Java types, or of structs with Java-typed fields | path and type only: **bindings**; the host's current value stays, name and type are checked (S12) |
| host read-only variables, constants, host functions, permissions, trap listener, print sink | no: host bindings and configuration, re-declared by the host (C2) |
| engine definitions, declared classes, events, structs  | no: engine configuration; events and types appear in the schema by name |
| storages, function values and subscriptions reachable from roots | yes, each once: identities and captures for function values, subscriptions in dispatch order (4.6, 4.7, 7) |
| declared handlers                                      | no: code; registered from the current code (language 12)     |
| the random generator; opted-in host arrays             | yes (4.9); other host arrays are the host's                   |
| Java objects in VM state                               | yes, through codecs (section 8)                               |
| the counters of counted objects                        | no: recomputed by the recount (V8); a storage's immortal flag is saved, a function value's derived (4.5) |
| storage capacities, removed map entries                | no: not observable (D4)                                       |
| installation numbers, subscription sequence numbers    | no: renumbered from positions and order (D3)                  |
| snippet caches, units, call sites, slots; pin stack, arena, registers | no: code and linkage rebuilt by installation; empty between calls (SP2) |
| Java proxies of function values, frozen copies only Java holds | no: Java state; frozen copies VM state holds are saved (8.3) |

### 3.2 Save points

- **SP1.** `vm.save()` runs only **between calls**: when no host entry of the VM is running (`HostEntryState`'s
  nesting is 0) and no restore or reload is in progress. Otherwise it throws `IllegalStateException` (`a VM can be
  saved only between calls into it`), so from a host function, a Java callback, a trap listener or a codec. A host
  that wants to save when a script asks records the request and saves after the call returns.
- **SP2.** Between calls the pin stack and the arena are empty (M5 3.2, M6 F11), no loan exists, and the reference
  registers hold nothing reachable; save asserts the first two and fails with `IllegalStateException` naming the
  broken invariant, which only a runtime bug causes. If the counts are dirty (M5 R8), save recounts first, as the next
  host entry would.
- **SP3.** Restore and reload run under the same condition. While save runs, and in phase 1 of restore and reload
  (10.1, 11.5), every method of the VM throws `IllegalStateException`: codecs and the migration hook run then. In the
  later phases (2 to 4 of restore, 2 and 3 of reload), the new initialisers run as ordinary host entries, so host
  functions they call may call, raise and read, but every method that changes modules, definitions or permissions
  (`load`, `loadAll`, `install`, `installReload`, `reload`, `restore`, `define*`, `permitReplacement`, `HostArray.bind`,
  `setLength`) throws `IllegalStateException` (`the VM's modules and definitions cannot change during a restore or
  reload`), so the journal of 11.5 covers every change (S10).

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
  **varints** of at most 5 bytes for 32 bits; the writer uses the shortest form.
- **FMT2.** The magic's first byte is not ASCII and it holds CR LF, SUB and LF, so a text transfer that rewrites line
  ends or a file mistaken for text is detected at once (the PNG convention).
- **FMT3.** Sections come in the order of the table below, each exactly once; the trailer is the last 4 bytes. The
  CRC detects accidental corruption with a clear message before structural decoding; it is no protection against an
  edited file, which section 6 handles.

| Kind | Section       | Content                                                                          |
|------|---------------|----------------------------------------------------------------------------------|
| 1    | `SCHEMA`      | types, function identities, events, codecs and enum classes that the data uses (4.4) |
| 2    | `MODULES`     | module names in position order, each with its variables' names, `let`/`var` and types (4.4) |
| 3    | `HOST`        | host variables: path, type and whether a value is saved, sorted by path (4.4)    |
| 4    | `JAVA`        | the Java object table: each object's codec and bytes, or enum constant (4.8)     |
| 5    | `OBJECTS`     | counted objects and subscriptions, in post-order (4.6)                           |
| 6    | `ROOTS`       | module variable values, host variable values, registries (4.7)                   |
| 7    | `GENERATOR`   | the random generator's state (4.9)                                               |
| 8    | `HOST_ARRAYS` | opted-in host arrays' contents (4.9)                                             |
| 9    | `COROUTINES`  | reserved: a count of 0 in version 1 (4.11)                                       |

### 4.2 Primitive encodings

| Value                 | Encoding                                                                              |
|-----------------------|---------------------------------------------------------------------------------------|
| `i32`, `bool`, tag    | 4 bytes; 1 byte, 0 or 1; 1 byte, the variant's index in the **saved** type          |
| `f32`                 | 4 bytes of `Float.floatToIntBits`: every NaN is `0x7FC00000` (design 5.14); `-0.0` kept |
| `string`              | a header varint `H`: `H & 1 = 1` a new string of `H >>> 2` UTF-16 units, Latin-1 bytes if bit 1 is 0, UTF-16LE if 1; `H & 1 = 0` a back-reference to string `H / 2 - 1` of the file |
| `string?`, nullable Java value | the same with `H = 0` for `null`; `0` is rejected in a non-null position     |
| Java value            | a varint: the index + 1 in the Java table (0 for `null` where nullable)               |
| collection            | a varint: 0 for the empty constant of the type (m19), `n` for object `n - 1`          |
| function value        | a varint `(n << 2) | f`: `f` = 0 object `n`; 1 the installation constant of function `n`, only for a function that has one; 2 an unavailable value of function `n` (m23); 3 malformed |
| `Subscription`        | a varint: object `n` itself (never null; there is no empty constant)                  |

Strings are written exactly, unpaired surrogates included, in the JDK's compact-string choice: Latin-1 when every unit
is at most `0xFF`, UTF-16LE otherwise. Each distinct string is written once per file, at its first occurrence in file
order; later ones are back-references. Compression is the host's choice; the format does not compress.

- **Empty constants** (m19). Every installation's immortal empty storage carries a flag (`Storage.isEmptyConstant`),
  so the writer recognises the constant of any installation, an older one included, and writes 0. The loader uses one
  **VM-wide** immortal empty storage per shape descriptor, created on demand and carrying the same flag, so a restored
  VM writes it as 0 again (D3): like an installation's, it is immortal and empty, every change detaches it, and nothing
  can tell them apart.
- **Unavailable values** (m23) are not objects: their captures can never be read, so they are written as a reference to
  their function alone, and load as a value of an unavailable slot (B5) without captures.

### 4.3 Values as recursive column sequences

**FMT4.** A **sequence** of `n` values of a type `T` (the elements of a storage, or one value, `n = 1`) is written:

- a scalar type (`i32`, `f32`, `bool`, `string`, a Java value, a collection, a function value, a `Subscription`): `n`
  entries of 4.2, contiguous;
- a struct: for each field in field order, the sequence of the `n` values' fields; a struct **without fields** (an
  engine struct of a record without components) writes one `0` byte per value, so every value costs a byte (V2);
- a sum type, `Option` or `Result`: the **tag column** of `n` bytes, then for each variant in variant order **that at
  least one of the `n` values selects**, the sequence of the `m` values that select it (in their order), as a struct
  of that variant's fields; a variant no value selects writes nothing.

So the encoding is **logical** (by field and variant, never by physical pool slot, which is what lets the matcher move
a field to another slot) and columnar (an `f32` column of 10,000 entries is one 40,000-byte copy). Unused variant slots
are never written (M4 7.1 makes them neutral).

**FMT5. No flat leaf lists (B1).** Neither side materialises the list of a type's leaves: a sum type nested `k` deep
has up to `2^k` logical leaves (31 nested two-variant enums are legal code), while a sequence only descends into
variants that some value selects. Writer and reader traverse sequences with an explicit **work list** of (type, count,
selection) entries; the work is linear in the bytes written or read, the selection arrays at most `n` per level and at
most `Limits.MAX_NESTING` levels deep, so allocation follows the data, never the type. Conversion plans are built per
**(saved type, current type) pair**, memoised, never per leaf (9.1).

### 4.4 The schema, the module directory and the host variables

The `SCHEMA` section is the writer's schema: everything the data's encoding refers to, each entry referred to by its
index.

- **Types**: `i32`, `f32`, `bool`, `string`, `string?`; a Java type by the declared class's script name and
  nullability, an opaque one by its boundary class's binary name (a name, never loaded: V6); a **struct** by its
  qualified name (`combat.Damage`, `vec3`, an engine struct's name) with its fields (name, type); a **sum type** by
  qualified name with its variants (name, form, fields); `Option`, `Result`, `Array`, `List`, `Map` of type indices;
  a **function type** (parameter and result types); `Subscription`. Types refer to each other by index, so recursive
  types through collections (`Node { children: List<Node> }`) are expressible.
- **FMT6. Each type once (B2).** Every type, named or structural, appears once: a named type once per qualified name, a
  structural type once per kind and component indices. So two indices are equal exactly when the types are, and the
  reference checks of 4.6 compare indices.
- **Order** (S13). The writer numbers types in **pre-order**: a type gets its index when first needed, before its
  components, which follow in field, variant and parameter order. Functions, codecs and enum classes are numbered when
  the walk (5.1) first needs them; events in the engine's declaration order.
- **Functions**: each identity the data refers to (M6 1.6): kind, module, name, enclosing identity's index, ordinal,
  fingerprint, function type, and, for a lambda only, its **logical captures** (name and type in capture order); for a
  declared handler, its body fingerprint (7.3). Every enclosing identity is itself an entry, so the binding of 7.2 sees
  the whole chain from a lambda to its named function.
- **Events** each subscription refers to (path and parameter types); **codec names** and **enum classes** (script
  names) the Java table uses.
- **Entries** (step 2, plan amendment 5). A type is its kind byte (4.4's order: 0 `i32`, 1 `f32`, 2 `bool`, 3 `string`,
  4 `string?`, 5 a declared class, 6 an opaque class, 7 a struct, 8 a sum type, 9 `Option`, 10 `Result`, 11 `Array`, 12
  `List`, 13 `Map`, 14 a function type, 15 `Subscription`, 16 the unit type `()`, plan amendment 53), then: a class's
  name and a nullable byte; a struct's qualified name, field count, and each field's name and type; a sum type's
  qualified name, variant count, and per variant its name, its form byte (0 unit, 1 positional, 2 named) and, unless
  unit, its field count and each field's name (named form only) and type; a function type's parameter count, parameter
  types, a result byte and the result type if any; the components of the generic types. A function is its kind byte (0
  named, 1 handler, 2 lambda, 3 published path), module, name, enclosing index + 1 (0 for none), ordinal, fingerprint (8
  bytes), type, then a lambda's captures (count, then name and type) or a handler's body fingerprint (8 bytes). **An
  enclosing function is numbered before the functions it encloses**, outermost first, so an enclosing index is always
  smaller; the types a function's entry needs are numbered with it. An event is its path, parameter count and parameter
  types.

The `MODULES` section lists the installed modules in position order, each with its variables in declaration order
(name, a byte 1 for `var` and 0 for `let`, type index). The `HOST` section lists the writable host variables sorted by
path (UTF-16 order, not definition order: D1), each with its type and a flag: value saved (script-value types) or
binding (3.1).

### 4.5 Kinds of counted objects

`OBJECTS` holds a count, then each object: a kind byte, then its content.

| Kind | Object          | Content                                                                             |
|------|-----------------|-------------------------------------------------------------------------------------|
| 0    | list or array   | type index, immortal flag (byte), length, elements as a sequence (FMT4)            |
| 1    | map             | type index, immortal flag, entry count, keys as a sequence, values as a sequence, in insertion order |
| 2    | function value  | function index, captures as one value of their logical layout                       |
| 3    | subscription    | active flag; if active: event index, owner module index, the handler (a function value leaf); a cancelled one has nothing more (m22) |
| 4    | reserved        | rejected in version 1; M10 decides its use (4.11)                                    |

A function value's immortality is not in the file (m18): it is **derived** from the current capture layout, mortal
when it has a counted capture and immortal otherwise (M6 F3). A value that VM state holds immortal although it has
counted captures (a saturated value or a frozen copy) loads mortal, with its exact holders from the recount: values
are immutable and never detached, so the flag changes nothing a script observes (it only stops counting at
`Integer.MAX_VALUE` holders). Storages keep their saved flag, which decides copies (M5 R7).

### 4.6 Objects in post-order, references typed

- **FMT7. Once, in post-order.** Every storage, function value with captures and subscription reachable from the roots
  is written **once**, and every reference to it is its index. Objects are written in **post-order** of the writer's
  walk (5.1): an object's references all point to objects written **before** it. So the loader builds each object from
  objects that exist, in one pass, without recursion, and a reference to the object itself or to a later one is
  malformed (V7): no file can describe a cycle, the check M5 16 and M6 17 asked for, by construction.
- **FMT8. References typed (B2).** A reference leaf's static type index equals the referenced object's type index; the
  object's kind agrees with that type's kind (list or array 0, map 1, function type 2, `Subscription` 3); a function
  value's schema function has the leaf's function type, whether the reference is an object, a constant or an
  unavailable value. The reader checks all three (V11).
- Sharing costs nothing: `var x = [0]; for i in 0..40 { x = [x, x]; }` saves 41 objects (M5 16).
- **Installation constants** (M6 F3: named functions, capture-free lambdas, published paths' values) are not objects:
  a reference names their function (4.2), and the loader gives the installation's own value, so they stay shared with
  the code that uses them. Immortal run-time values and frozen copies VM state holds are objects (M6 17).
- **Subscriptions** are objects so that every handle shares one: an active one is referenced by its registry list
  (4.7) and by any handle; a **cancelled** one exists only if a handle refers to it (M6 17's cancelled marker; the
  loader makes it with a cancelled-marker factory), so `cancel` through any handle stays a no-op after a load. A
  handler's captures may hold handles to earlier subscriptions only (captures are taken when the lambda is created),
  so the graph, handles included, is acyclic.
- **Maps** save their live entries in insertion order. Removed entries and capacities are not saved (D4).

### 4.7 Roots

`ROOTS` holds, in this order: for each module in position order, the values of its variables in declaration order,
each a sequence of one value of its declared type (FMT4); the values of the host variables marked saved, in `HOST`
order; then the **registry lists**: a count, then for each event with active subscriptions, in increasing schema index
of the event (S13), the event's index and its active subscriptions (object indices) in dispatch order (M6 9.5),
declared handlers excluded: by owner position, then in subscription order.

### 4.8 The Java object table

`JAVA` lists each distinct Java object (by identity, K6) the data refers to, in the order the writer's walk first
meets them: a kind byte, then for a **codec** value the codec's index and a length-prefixed block of the codec's
bytes, and for an **enum constant** of a declared enum class the class's index and the constant's name (K5). The
table comes before `OBJECTS`, so codecs run before any VM object exists, and a codec's bytes cannot refer to other
table entries (K3).

### 4.9 The generator and host arrays

`GENERATOR` holds the PCG32 state as 8 bytes (design 5.14; `DeterministicRandom` gains `state()` and
`restoreState(long)`, runtime code outside the allowlist). `HOST_ARRAYS` holds, for each host array the engine opted
in (K8), **sorted by name** (S13): its name, its length, its column count, then each column by name (`position.x`) with
its kind (the type kind of its scalars: 0, 1 or 2) and its `length` entries.

### 4.10 Canonical writer

- **D1. Same state, same bytes.** The writer's order is fixed by the VM's state and by the file's own content: modules
  by position, variables by declaration, host variables and host arrays by name, registry lists by event schema index,
  subscriptions by dispatch order, elements by index, map entries by insertion order, objects, Java objects, strings
  and functions by the walk's first meeting, events by engine declaration order, types in pre-order (4.4). Identity
  hash maps serve only to recognise an object already met; nothing iterates a hash structure. No identity hash code,
  capacity, installation number or sequence number is written.
- **The reader validates, it does not police canonicity** (S16c). It checks everything safety needs (section 6), and
  accepts a file whose order or encodings differ from the writer's (a longer varint, a repeated string). Byte stability
  is a property of the writer, tested on its output and on the golden files (16.3, 16.5).

### 4.11 Versions and reserved room

- **FMT9.** The version is the format's, not the project's. It changes whenever the bytes written for some state
  change, whatever the reason. A reader reads every version up to its own and rejects a later one (`this save was
  written in format 2; this engine reads formats up to 1`). The committed golden files of every version stay and keep
  loading (16.3).
- **Fingerprints are part of the format** (m27). M6's lambda fingerprint (its canonical text and hash) is frozen with
  format 1 and pinned by the golden files: changing it would change every saved lambda identity, so it is a
  compatibility event, handled like a version change (a reader keeps computing old fingerprints for old files, or the
  change is recorded as a departure that old saves bind by substitution only).
- **Coroutines (M10).** The `COROUTINES` section and object kind 4 are reserved: version 1 writes the section with a
  count of 0 and rejects anything else. Frames can be cyclic (a coroutine's locals may hold its own handle through a
  module variable), so they cannot be post-order objects: M10 writes them as entries of `COROUTINES`, referenced by
  index as registry lists reference subscriptions, in **version 2**, whose reader reads version 1 files unchanged
  (R2-m12).

## 5. Writing

### 5.1 The walk

`vm.save()` (on the VM's thread, SP1) runs two passes over the state, both with explicit work lists:

1. **Walk.** From the roots in the order of 4.7, each value is visited as a sequence with its static type (a cell's
   declared type, an element's from its storage's type, a capture's from its lambda's logical captures). A reference to
   a counted object or subscription not met before is pushed and walked, its own references in the order its encoding
   lists them; it gets its index when its walk completes (post-order). A Java object gets its table index when first
   met. A reference to an object whose walk is in progress is a cycle, which no VM can make (M6 3.1): save throws
   `IllegalStateException` naming the path, as a runtime bug. Static types come from the modules' state schemas (7.3)
   and the storages' types, never from `ColumnShape`, whose display names are for tools.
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
  the third subscription of an event. A path through shared data names the first path the walk took. A path is built
  only for a mismatch: one through more than 16 objects names its root, `…`, then the 16 objects nearest its value,
  and a path is cut at 200 characters (plan amendment 126).

## 6. Reading untrusted input

`SavedVm.parse(byte[])` checks the whole file; `Vm.restore` then decodes it. Both are one decoder (6.3).

### 6.1 Validation rules

- **V1. Framing.** The magic, a known version (FMT9), the CRC, sections in order with lengths that fit the file
  exactly; each section's content is decoded within its bounds, and ends exactly at its end.
- **V2. Every count before its allocation.** Each count read is checked against the bytes left in its section
  *before* anything is allocated for it: `n` entries of a fixed-width column need `n × width` bytes; a string of `n`
  units `n` or `2n`; anything else at least one byte per entry. Sequences allocate only for variants that values select
  (FMT5). So every array, string and collection the loader allocates is bounded by the input that remains, and the
  total memory a load allocates is **linear in the file's size, with a factor set by the current code's widest type**
  (m25): a sum-typed element costs one tag byte and allocates every pool column of its current layout; a restore's
  mismatches add their texts, each bounded (plan amendment 126). Since
  capacities are not saved (D4), nothing is allocated beyond the data written. Varints are decoded as unsigned 32-bit
  values into a `long`, and `n × width` is computed in `long`; a length above `ColumnStorage.maximumLength()` or an
  entry count above `MapStorage.maximumEntries()` is malformed before any allocation (R2-m3).
- **V3. Every index in range.** Type, function, event, codec, module, object, string and Java-table indices refer to
  existing entries; tags to saved variants.
- **V4. Types are well formed.** Each type appears once (FMT6); a component's index refers to a type of a kind that
  position allows; variant and field names are unique within their type; a map's key type is a key type (language
  9.1); nullable forms only where the language has them; a function type has at most 253 parameters (`parse` counts
  parameters; slots, which depend on struct layouts, are bounded when restore matches the type against code); a sum
  type has at most 256 variants; the names of a table (modules, variables, host variables, events, codecs, enum
  classes, host arrays, columns, captures) are unique; a lambda has an enclosing function of an earlier index and of
  its own module, and only a lambda has one (plan amendment 12), nested in at most 256 lambdas, the parser's limit
  (plan amendment 127); a struct without fields only if its name is an engine struct whose record has no components
  in the restoring engine (R2-S1).
- **V5. No unbounded recursion on data.** Containment within a type (fields, variants, `Option`, `Result`) is at most
  `Limits.MAX_NESTING` = 32 levels and contains no cycle (a cycle must pass through a collection or function type, and
  a cycle of collection and function types alone must pass through a named type: plan amendment 12), checked when
  the schema is read with an explicit work list. Sequences (FMT5), objects (FMT7), conversion plans (9.1) and the
  recount use work lists: no recursion follows data.
- **V6. No class named by the file is loaded.** The file names declared classes by their script names, opaque types
  by binary names, codecs by their names and events by their paths; each is looked up in the restoring engine's
  tables, never through `Class.forName` or any loader. Codecs build objects (section 8); the loader only checks that
  each is an instance of the class the position expects.
- **V7. Only backward references.** An object refers only to objects written before it (FMT7); a root, to any object.
  Every object, and every entry of the Java table, must be referenced (an unreferenced one is dead weight an attacker
  could use to inflate allocation).
- **V8. Counts are derived, never trusted.** No counter is in the file. A restored VM's `holders`, `pins` and `lends`
  come from the recount (`VmCounts.recount`, M5 R8) over its roots once the state is attached; storages keep their
  immortal flag, function values derive it (4.5); host arrays keep their permanent pin.
- **V9. Duplicates.** Maps rebuild their index from the keys, and a duplicate key is malformed. The rebuild's probes are
  charged against a **probe budget** of 64 per byte of input (S11), each probe costing 1 plus the key units it compares
  (string units, or bytes of a struct key), so long keys sharing a prefix pay for their comparisons: keys chosen to
  collide (the specified `String.hashCode` makes this easy) exhaust it, and the load fails with `InvalidSaveException`
  (`map with pathological key collisions`) instead of running for minutes. A map a game built from natural keys stays
  far below it (the rebuilt index has a load factor of at most 0.5, like the live one); a save of a map a hostile mod
  filled with colliding keys does not load, the price of a bounded load.
- **V10. Subscriptions and registries (B3).** Every kind-3 object with the active flag is listed exactly once in the
  registry lists, in the list of its own event; every listed object is active; its handler's function type is the
  event's handler type; its owner index names a saved module; each list is in dispatch order (owner positions
  non-decreasing); each event appears at most once, in increasing schema index. Registries are built from these lists
  alone.
- **V11. References typed (B2).** FMT8's three checks, for every reference leaf, in objects and roots. Only lambdas
  declare captures; a constant reference (`f = 1`) names only a function that has an installation constant, which
  is every function without captures; `f = 3` is malformed (R2-S3). Captures are checked against the binding by B4.
- **V12.** A tag is below its saved type's variant count; a `bool` byte is 0 or 1; a non-null position holds no
  `null` (0); a host variable carries a value exactly when its type is a script-value type (a binding one carries
  none); the byte of a struct without fields, and of a value of `()`, is 0.

### 6.2 Errors

- **V13.** Malformed input throws `InvalidSaveException` (an `IllegalArgumentException`), with `offset()` the byte
  where decoding found the problem, and a message `invalid save at byte 1234 (OBJECTS, object 17, List<combat.Damage>,
  field 'amount'): 900000 entries need 3600000 bytes, 120 are left`. Nothing else escapes a load of malformed bytes:
  no `OutOfMemoryError`, `ArrayIndexOutOfBoundsException`, `NullPointerException`, `ClassCastException`,
  `AssertionError` or `StackOverflowError` (16.5 tests it).
- **V14.** A well-formed file that does not match the code throws `StateMismatchException` (9.6), never
  `InvalidSaveException`; codec failures are mismatches (`ValueRejected`, 9.5), since the bytes were well formed.

### 6.3 One decoder

The decoder checks every file-only rule itself (V1 to V5, V7 to V12; plan refinement 4) and delivers only checked
data into a **sink**. For V7, V10 and V11 it keeps each object's kind, type (or function, or event) and owner, and
checks each reference leaf as it reads it, against the objects written before; for V9 it indexes the saved keys of each
map with `MapStorage`'s budgeted probing and discards the index. `SavedVm.parse` decodes into a sink that keeps the
module names and nothing else; `restore` decodes into a sink that builds objects through the conversion plans of
section 9, and indexes the converted keys again with the same budgeted builder. A reload's in-memory round trip
(11.4) uses the same decoder on bytes the writer produced. Whatever the sink, one code path decides what is valid
(plan amendment 10).

## 7. Function identity and binding

### 7.1 What M7 relies on from M6

M6 1.6 gives every function a value can denote an identity: a named function (function, method `T.m`, operator
`T.operator +(T,T)`, whose parameter types tell a type's definitions of one operator apart: plan amendment 1) its
module and name; a declared handler its module, event and ordinal; a lambda its module, enclosing identity, ordinal
among the lambdas written directly in that body (every lambda literal counts, inlined ones included), and
**fingerprint** (a SHA-256 prefix of its parameter types, its captures' names and types and its body's canonical
syntax tree); a path value `global` and the path. Slots key on identities (M6 2.1); values reach code only through
slots, which the VM owns, so M7 retargets them; old units unload once no slot targets them.

### 7.2 Binding rules

A saved or live function value is **bound** to a slot of the current code by its identity:

- **B1. Named functions.** By module (after renames, 9.4) and name; the current function's type must equal the saved
  one (by name, 9.1). Otherwise `FunctionMissing` (9.5), asked also for a named function no value refers to when saved
  lambdas inside it need it as their enclosing function (R2-S5). Renaming a type renames its methods' and operators'
  identities (`T.m` becomes `U.m`, `T.operator -(T,T)` becomes `U.operator -(U,U)`, the parameter types renamed
  too); an operator whose parameter types changed is `FunctionMissing`. No value denotes the module initialiser or a
  declared handler, so a value naming one (a forged file) is `FunctionMissing` (`is not in the current code`). The type
  of a named function no value refers to is compared by name without asking about the types it mentions: it only
  encloses saved lambdas, which are asked about themselves.
- **B2. Lambdas and handlers, as one assignment per enclosing function (B4).** An ordinal shifts whenever a lambda
  literal is inserted before it, so ordinals never decide alone. For each bound enclosing function `E` (outermost first:
  a named function or the module initialiser binds by B1; lambdas inside lambdas follow their enclosing lambda's
  binding), the saved lambdas of `E` (those values refer to, and every **enclosing identity** the schema lists, whether
  or not a value refers to it, R2-S4) and **all** current lambda literals of `E` (inlined and direct ones included, as
  M6 1.6 counts them) are matched together:
  1. **Exact**: a saved lambda and a current one with equal fingerprints and equal whole function types (the
     fingerprint does not include the result type). Several of equal fingerprint pair by rank in source order: the
     first saved with the first current. Ranks count only the saved lambdas the file lists, so they may differ from
     the saved VM's; equal fingerprints mean identical code, so the pairing is harmless (R2-m11). The saved lambdas
     values refer to pair first, each with a current one that has a slot; the enclosing identities no value refers to
     pair second, with what is left, so that one of them never takes the twin a value needs.
  2. **Substitution**: among the current lambdas no saved one matched exactly, those with the same function type and the
     same logical captures (names and types), with a slot if a value refers to the saved lambda. A saved lambda with
     exactly one such candidate, claimed by no other saved lambda, is a **unique** substitution; otherwise the saved
     and current lambdas of that signature left unmatched pair by relative source order, an **ambiguous** substitution
     (R2-m11). Two saved lambdas never bind to one current lambda.
  3. Anything left is `FunctionMissing`.

  A **value** binds only to a matched lambda that has a slot (a value form); an inlined or direct lambda matters only
  as the enclosing function of the lambdas inside it. Declared handlers of one event in one module, as roots of
  lambdas inside them, are matched the same way: exact by their body fingerprint (7.3), then by relative order among
  the unmatched, so that a handler matched by order is a substitution too. Every substitution is a `LambdaSubstituted`
  mismatch (9.5) that `Migration.DEFAULT` accepts when unique and refuses when ambiguous; `restore` and the reload
  return every accepted one in their report (13.1). It names both sides as a stack frame does, with the ordinal of
  each lambda and handler among its siblings (`combat.make.<lambda>#2`, `combat.on hit#1`), since an edited lambda's
  name alone does not say which one it is. A handler, and a lambda no value refers to, is never asked
  `FunctionMissing`: with no partner, the saved lambdas inside it are asked about themselves.
- **B3. Path values** (identity `global`, path) bind to the VM's path value if a module publishes, or replaced, a
  function at the path with the saved function type; otherwise `FunctionMissing`.
- **B4. Captures (R2-S3).** Only lambdas have captures (V11). Binding requires the saved and current logical captures to
  be **equal as sets of names**, whatever the fingerprint says (a file can copy a fingerprint); otherwise
  `FunctionMissing` with reason `captures differ`. A capture whose type differs converts by 9.1, asked as a
  `FieldTypeChanged` whose type is the lambda's identity and whose field is the capture.
- **B5. Unavailable values** stay unavailable: they bind to an **unavailable slot** of their identity and type, whose
  target traps with `function unavailable` naming their module (M6 2.5). The matcher binds none of them and asks
  nothing for them; the VM keeps the saved description of each (its identity, type, captures whose types it still has,
  and its enclosing functions), which a later save writes again for the slot's values, even where the current code
  defines a function of the same identity and another type. The VM keeps one description per retired slot, whatever
  retired it (a failed installation, a reload, a restore or reload binding a value as unavailable), for as long as a
  value of the slot lives; a save numbers its function entries by description, so several slots of one identity,
  retired by several installations or reloads, keep their own.
- **B6. Resolutions** of `FunctionMissing` (9.5): `rename(name)` for a named function, method or operator, which the
  lambdas inside it follow (R2-S5); `rebind(module, function)` to a named function of the same type (captures dropped),
  which the lambdas inside it do not follow; `unavailable()` (B5); `cancel()` (subscriptions whose handler it is are
  cancelled; other holders get B5); or `fail()`, the default. Neither `rename` nor `rebind` may name the module
  initialiser, and `rename` may not name a function the save also has, or one another function is renamed to (9.4).
  For an enclosing named function no value refers to, `rebind`, `unavailable` and `cancel` resolve the mismatch and
  change nothing: the lambdas inside it are asked about themselves.
- **B7. No widening.** A value binds only to a function the current code defines, of exactly the holder's type
  (section 14).

### 7.3 What M7 adds to the compiled module

A `CompilationResult` gains a **state schema** (`ModuleStateSchema`, computed by the compiler on any thread, part of
the compiled module and of no interface fingerprint):

- the module's variables in declaration order: name, script type, `let` or `var`, whether it has an `$init$` method,
  and its cells' linkage names (`player$position$x`);
- the layouts of its types (M4 7.1's `LayoutDescription`), **with each field's default** as a constant value;
- its **function table**: every named function, method and operator (identity, function type, method name and
  descriptor); every lambda literal (identity, fingerprint, function type, logical captures, and, with a value form,
  its method); and its declared handlers (identity, event, **body fingerprint**, computed as a lambda's is);
- a **deep layout fingerprint** of each function's signature and captures and of each variable's type: the hash of
  its types with the layout of every struct and sum type they reach, through fields, variants, `Option`, `Result`,
  collections and function types, as M6 6.5's interface fingerprints already compute for exports (B5, 11.2). Its
  capture part covers the **physical capture layout** (R2-S6): per kind (`int[]`, `float[]`, `Object[]`), the ordered
  capture names, their types' deep layouts and the counted flags, so a reordering of captures changes it.

A slot for a saved value of a function the current code never takes as a value is created on demand from the table:
`ModuleLinks` finds the method by name and descriptor (with the `FunctionValue` parameter dropped, as M6 2.1 does), so
no generated code changes.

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
  in the same host state writes the same bytes (D1 depends on it), and idempotent: `write(read(bytes))` gives `bytes`
  back (D3 and the golden files depend on it, R2-m5). Reading past the block throws `EOFException`;
  leftover bytes, a `null`, an object of another class or any exception becomes a `ValueRejected` mismatch with the
  value's path (9.5). Codecs run on the VM's thread and may not call the VM (SP3).
- **K3.** Codecs may write only primitives, strings and bytes: no references to other VM values or table entries.
  A host whose objects refer to each other writes identifiers (an entity's id) and resolves them in `read` against its
  own restored world, which is the usual game design: the host's objects are the host's.
- **Host responsibilities** (m20). A codec **versions its own bytes** (a leading version number is the usual way), so
  changing an encoding keeps reading old saves; the engine keeps no aliases. A codec's allocations are the host's
  responsibility: the block's length bounds what `read` reads, not what it allocates, so V2's guarantee stops at the
  codec. Codecs run in phase 1 of a restore (10.1); their side effects on the host survive a restore that fails later.

### 8.2 Choosing the codec of a value

- **K4.** For an object of class `C`, save uses the codec of `C`, else of the nearest superclass of `C` that has one,
  else of the first interface with one, found breadth first in the order of design 5.15's nearest declared supertype.
  The choice is deterministic. On load, the codec named in the table reads the object; the loader checks that the
  result is an instance of the position's Java class (`Monster` for a cell of type `Monster?`).
- **K5. Enums without codecs.** A constant of a **declared enum class** with no codec is saved as its class's script
  name and its constant's name, and loaded with the declared class's own constants (`Class.getEnumConstants()` of the
  engine's class, never a class named by the file). A missing constant is `EnumConstantMissing` (9.5).

### 8.3 Identity, null and where Java values occur

- **K6.** Each distinct object (by `==`) is written once in the table and referred to by index, so two holders of one
  `Monster` hold one object after a load. Two equal but distinct objects stay distinct.
- **K7.** `null` is written by the VM (4.2), never given to a codec. Opaque values (design 5.15) follow K4 like
  declared ones. Captures, and frozen copies VM state holds (M6 5.2), are VM data: their Java objects are saved at their
  paths (`ui.onClick.<capture target>`). A Java proxy of a script function stored back into VM state has no codec, and
  saving fails with its path (W1).

### 8.4 Host arrays

```java
public Builder saveHostArray(String name)                                 // Engine.Builder
```

- **K8.** By default a host array's contents are the host's and are not saved (brief; language 10.10). `saveHostArray`
  opts a declared host array in: save writes its length and each column by name (4.9). Restore requires the VM's host
  array to be **bound** to arrays long enough for the saved length, which the host binds before `restore`; it copies the
  columns in (phase 2) and sets the length. A column of the save that the current element type lacks, a saved array the
  engine no longer declares or opts in, and arrays too short are `HostArrayMismatch` (9.5); a current column the save
  lacks keeps the contents the host bound. A restore that fails after phase 2 leaves the host's arrays overwritten
  (m21); the host discards them with the VM (10.3).

## 9. Schema evolution

One matcher decides how state written against one version of the code becomes state of another, for a restore (the
file's schema against the restoring modules) and for a reload (the schema the round trip of 11.4 writes, against the
new code). Everything below applies to both, except the rows about host variables, codecs and host arrays, which only a
restore meets.

### 9.1 Matching types

- **X1. By name.** Structs and sum types match by qualified name (after renames, 9.4); built-in vectors and `quat` by
  name; engine structs by script name; declared Java classes by script name; opaque types by binary name. `Option`,
  `Result`, collections and function types match structurally; function types need equal parameter and result types
  by name, with no conversion.
- **X2. Fields by name, variants by name** (M4 17's promise): a struct's fields match by name, whatever their order; a
  sum type's variants by name, whatever their tags; a variant's fields by name, positional fields being named `0`,
  `1`, ...; a change of variant form matches by these names.
- **X3. Widening without a hook**: `string` to `string?`, a Java type `T` to `T?`, and a Java type to a declared
  supertype when every saved object is an instance of it (checked per value: `ValueRejected` otherwise). Nothing else
  converts implicitly: `i32` to `f32` loses information (brief) and asks the host.
- **X4. Zero values.** An added field takes its declared default (a constant, 7.3); without one, the type's **zero
  value**: `0`, `0.0`, `false`, `""`, `null` for a nullable type, `None`, the empty constant, a struct of its fields'
  defaults or zero values; types without one (a sum type other than `Option`, `Result`, a non-null Java type, a
  function type, `Subscription`) ask the host (`FieldAdded`), which may `replace` only with a scalar host value (X9): a
  new field of a sum, function or `Subscription` type accepts only `fail` and needs a default in code, and so does
  `reset` of a changed field of such a type (R2-m7). Variant fields have no defaults (language 5.5), so they take zero
  values.
- **X5. Plans per pair.** The conversion from a saved type to a current type is a **plan** built once per (saved type,
  current type) pair and memoised: a struct plan lists, per current field, the saved field it takes or its default; a
  sum plan maps saved tags to current variants. Plans are built with a work list; their number is bounded by the
  product of the two schemas' sizes, never by leaves (FMT5).

### 9.2 Outcomes

The default outcome of each case, and what the migration hook may choose instead (9.5):

| Element                | Added                              | Removed                              | Type changed                          | Renamed                                |
|------------------------|------------------------------------|--------------------------------------|---------------------------------------|----------------------------------------|
| module variable        | its initialiser runs (2.2)         | `VariableMissing`: fail; drop, rename | `VariableTypeChanged`: fail; reset (its initialiser runs), convert | removed + added, unless renamed on `VariableMissing` |
| host variable (saved)  | the host's value stays             | `HostVariableMissing` (also when the current one is read-only, a constant or Java-typed: R2-S9): fail; drop, rename | `HostVariableTypeChanged`: fail; reset (keep the host's value), convert | as removed, rename |
| host variable (binding) | the host's value stays            | `HostVariableMissing`: fail; drop, rename | `HostVariableTypeChanged`: fail; reset | as removed, rename |
| struct or variant field | default or zero value (X4); else `FieldAdded`: fail; replace | `FieldMissing`: fail; drop, rename | `FieldTypeChanged`: fail; reset (default or zero), convert | as removed, rename |
| variant                | nothing (no saved value uses it)   | `VariantMissing` if a saved value uses it: fail; rename | its fields, by the field rows | as removed, rename |
| struct or sum type     | nothing                            | `TypeMissing` if saved data uses it: fail; rename, drop (the type is gone: each holder whose saved type mentions it asks its own type change, reset only; plan amendment 55) | a kind change (struct to sum) is its holders' type change | as removed, rename |
| named function, method | nothing                            | `FunctionMissing` per saved identity, enclosing ones included: fail; rename, rebind, unavailable, cancel | the same (B1) | rename (R2-S5) |
| lambda                 | nothing                            | B2: exact, substitution (`LambdaSubstituted`: accept if unique, else fail; unavailable), else `FunctionMissing` | the same | the same |
| declared handler       | registered from the code           | gone with the code                   | the code's                            | the code's                             |
| module                 | installed, its initialiser runs    | `ModuleMissing`: fail; drop, rename   | —                                     | rename on `ModuleMissing`              |
| event                  | nothing                            | `EventMissing` if active subscriptions use it: fail; cancel, rename | its parameter types differ: `EventMissing` | rename |
| publication            | from the code (2.2)                | from the code; a reload checks importers (11.3) | from the code; importers checked | from the code |
| Java class or codec    | —                                  | `CodecMissing`: fail; replace        | a value of another class: `ValueRejected` | codecs go by name (K1) |
| enum constant          | —                                  | `EnumConstantMissing`: fail; replace | —                                     | as removed                             |
| host array (opt-in)    | the host's contents stay           | `HostArrayMismatch`: fail; drop      | a column's kind: `HostArrayMismatch`  | column names match by name             |

- **X6.** A mismatch is asked **once per schema element** (one `FieldMissing` for `combat.Damage.crit`, however many
  values hold it); value-level mismatches (`ValueRejected`, `FunctionMissing` once per identity, `CodecMissing` and
  `EnumConstantMissing` once per codec or constant, naming the first path) are asked as they are met.
- **X7.** A conversion that makes two keys of one map equal (a key struct lost a field) is `ValueRejected` at the
  map's path: fail, or drop the later entry in insertion order.
- **X8.** Values that a resolution drops (a dropped variable's list, a dropped module's subscriptions) are not attached;
  what they referred to is collected. A dropped module's subscriptions are cancelled; handles to them load as
  cancelled. Cancelled subscriptions carry no event or owner, so they never raise `EventMissing` or `ModuleMissing`
  (m22).

### 9.3 Matching modules and variables

Saved modules match current ones by name (after renames). Variables match by name within their module; a variable
that changed `let` to `var` or back keeps its value (importers are checked by fingerprints, 11.3). A variable that
became a constant is removed. A `let` whose initialiser changed keeps its saved value, as language 2 says of every
variable: tunables belong in `const` declarations, which are code (13.2).

### 9.4 Renames

Renames are resolutions (9.5): the hook answers `rename("health")` to `VariableMissing(combat, hp)`, then the saved
`hp` binds to the current `health`, whose own initialiser does not run. A rename that targets something the save also
has, or two saved elements renamed to one, fails the match. Renaming a type renames it in every type that mentions it
and in function types, so values flow through, and its methods' and operators' identities. Renaming a function renames
the enclosing identity of every lambda inside it (B6). Renaming a module renames its types (`old.Damage` becomes
`new.Damage`) and its functions' identities.

### 9.5 The migration hook

```java
@FunctionalInterface
public interface Migration {                                  // be.imgn.script
    Migration DEFAULT = mismatch -> mismatch instanceof Mismatch.LambdaSubstituted substituted && substituted.unique()
            ? Resolution.accept() : Resolution.fail();
    Resolution resolve(Mismatch mismatch);
}

public sealed interface Mismatch {                            // each record documents the resolutions it accepts
    String description();                                     // the message a failure reports
    record ModuleMissing(String module) implements Mismatch {}       // "..." below: implements Mismatch
    record VariableMissing(String module, String variable, String type) ... {}
    record VariableTypeChanged(String module, String variable, String savedType, String currentType) ... {}
    record HostVariableMissing(String path, String type, String reason) ... {}   // "not defined", "now read-only"
    record HostVariableTypeChanged(String path, String savedType, String currentType) ... {}
    record TypeMissing(String type) ... {}    record VariantMissing(String type, String variant) ... {}
    record FieldMissing(String type, String field) ... {}              // a variant field: type "combat.Shape.Circle"
    record FieldAdded(String type, String field, String fieldType) ... {}
    record FieldTypeChanged(String type, String field, String savedType, String currentType) ... {}
    record FunctionMissing(String function, String functionType, String reason, String path) ... {}
    record LambdaSubstituted(String saved, String current, boolean unique) ... {}
    record EventMissing(String path, String reason) ... {}    record CodecMissing(String codec, String path) ... {}
    record EnumConstantMissing(String enumClass, String constant, String path) ... {}
    record ValueRejected(String path, String reason, @Nullable Object value) ... {}
    record HostArrayMismatch(String hostArray, String reason) ... {}
}

public final class Resolution {             // static factories; instances are immutable
    fail();                                  // the default: the mismatch is reported
    accept();                                // LambdaSubstituted
    drop();                                  // a missing module, variable, host variable, field, host array; map entry
    reset();                                 // a changed variable (initialiser), field (default or zero), host variable
    rename(String currentName);              // a missing module, variable, host variable, type, field, variant, event,
                                             // named function, method or operator (B6)
    replace(@Nullable Object value);         // FieldAdded, CodecMissing, EnumConstantMissing, ValueRejected
    convert(Function<@Nullable Object, @Nullable Object> converter);  // a changed type
    rebind(String module, String function);  // FunctionMissing
    unavailable();                           // FunctionMissing, LambdaSubstituted
    cancel();                                // FunctionMissing (its subscriptions), EventMissing
}
```

- **X9. Host values.** `replace` and `convert` work on **scalar host values** only, as `vm.call` boxes them (design
  2): `Integer`, `Float`, `Boolean`, `String`, an object of a Java type, `null` for a nullable type. Structs,
  record-mapped ones included, sum types and collections are not accepted (m24): the host rebuilds compound state with
  `reset`, or with an exported function it calls after the restore. A converter runs once per value.
- **X10.** The hook runs on the VM's thread, in phase 1, before anything in the VM changes (10.1, 11.5); it may not
  call the VM (SP3). An answer the mismatch does not accept counts as `fail` and says so in the report. An exception
  from the hook propagates unchanged and the VM is left as it was; an exception from a `convert` converter is a
  `ValueRejected` at the value's path, as a codec's is (K2, R2-m9).
- **X11.** `Mismatch` is sealed so that hosts can switch on it; M10 adds a record for suspended coroutines whose body
  changed (design 5.12: cancel, restart or migrate), which a host's exhaustive switch then has to handle.

### 9.6 Failure report and success report

When any mismatch resolves to `fail`, the operation throws `StateMismatchException` (an `IllegalStateException`) after
the whole match, so the host sees every problem at once: `unresolved()` lists the mismatches in the matcher's order
(modules by position, then module variables, host variables, named types, holders whose types changed, fields
and variants, functions, events, host arrays, then values as the decoder meets them: Java values, objects, roots), and
the message the first ten (`module 'combat': variable 'hp' of type 'i32' is not in the current code`);
`unresolved()` keeps the first 1,000, and a description cuts its components at 200 characters (plan amendment
126). On success,
`restore`, `installReload` and `reload` return the list of every mismatch resolved otherwise than by `fail`, accepted
substitutions included, in the same order, so a host using `DEFAULT` sees what was substituted.

## 10. Restore

### 10.1 Procedure

```java
SavedVm save = SavedVm.parse(bytes);                                  // any thread: validates everything (section 6)
Vm vm = engine.newVm(printSink);
vm.defineFunction("roll", ...); vm.defineVariable("player.gold", ScriptType.I32, 0); ...   // host bindings (C2)
vm.hostArray("particles").bind(count, xs, ys, alive);                // if opted in (K8)
List<Mismatch> report = vm.restore(save, engine.compileAll(sources, vm.definitions()), migration);
```

`restore` requires a VM in which no module was ever installed (`IllegalStateException` otherwise), on its thread,
between calls (SP1). It runs in four phases:
1. **Prepare** (changes nothing in the VM): run the install checks of each module against the VM (design 5.11),
   collecting every difference into one `DefinitionsChangedException` (R2-m9); once they pass, match the save's schema
   to the modules and the host's definitions (section 9), asking the hook; build every object of the save detached from
   the VM, through the conversion plans, running codecs and converters; obtain, unlinked, the function slots the values
   bind to (7.3). Every mismatch is collected and reported together (9.6); failures throw `StateMismatchException` or
   `DefinitionsChangedException`, and the VM is unchanged and usable.
   A module the save lists may replace a function without the VM's permission (the saved VM gave it); its
   replacement is checked against the definitions as they will be once the modules before it in the list are
   installed, a function a module before it publishes included.
2. **Switch**: install the modules in list order **without running their initialisers**: define units, link, create
   cells, register dependants, reserve and publish their new paths, each module's interface joining the definitions with
   them, so that a snippet compiled in phase 3 finds the fingerprint of every publication it uses (plan amendment 145);
   then make the modules' replacements in installation order, so that of two modules that replaced one function, the one
   later in the saved order is in force, as in the saved VM (the save records no ownership: positions and the modules'
   code say it); write the restored values into the cells, the saved host variables and the host arrays; restore the
   generator; then recount (V8), the restored subscriptions that phase 3 lists counted as roots, so that every script of
   phase 3 runs on exact counts. No script or host code runs, and no registry entry is added yet.
3. **Initialise**, module by module in list order (a dependency order, S9): run the module's new variables'
   initialisers in declaration order, or a new module's whole initialiser, through a host entry; then add the module's
   declared handlers and its restored subscriptions to the registries at their saved positions (10.2). So a handler
   never runs before its own module's new variables are initialised, as at a fresh installation (design 5.11 step 5),
   and an event an initialiser raises reaches only what is listed so far, unlike a reload's (11.5; plan amendment
   137). Once every initialiser ran, a walk of the whole state refuses a `null` where its type allows none (10.3).
4. **Commit**: the modules count as installed, and the VM's module table lists them in installation order, the saved
   order of a later save.

### 10.2 Positions and order

Saved modules take their saved positions, renumbered from 1 in saved order; new modules come after them, in list
order; installation numbers are these positions, so after a restore they no longer follow installation order (m28),
and the `installations` counter is set to the highest of them, so a later `load` takes the next number (R2-m2).
Nothing relies on that order: M6's cancellation of a failed installation goes by its number, dependants and attribution
by module name. Registries order entries by these positions (M6 9.5), so a restored VM raises events to its handlers in
the order the saved VM did. Subscriptions get sequence numbers in their saved order, and each registry's counter
continues after them (D3).

### 10.3 Failure

Restore has **no rollback** (S16a): it targets a fresh VM, and a host that fails to restore discards it. A throwable
in phase 2, 3 or 4 (a trap of an initialiser, a JVM error) marks the VM **unusable** and is rethrown. One flag, checked
in `HostEntryState.enter` (which every Java proxy, `vm.function` handle, `vm.event` raise proxy and snippet handle
passes) and explicitly in `Vm`, `GlobalVariable`, `HostArray` and `VmRandom`, makes every later call throw
`IllegalStateException` (`this VM's restore failed; create a new VM`), including handles the host obtained before
`restore` (R2-m1). What initialisers did through host
functions, raised events and Java, what codecs did (8.1) and what phase 2 wrote into the host's arrays (K8) stays with
the host.

**Reads before an initialiser** (plan amendments 135, 144). Code the restored state holds may use a variable new to the
state before its initialiser ran. The use fails where it happens, whatever the variable's storage: the class loader
refuses the variable's cell while phase 3 runs its initialisers, and the restore fails with an `IllegalStateException`
naming the variable used and the initialiser running (5.13.9). Behind that, a `NullPointerException` that `null` raises
in script code during phase 3, and a `null` that phase 3 leaves in the state where its type allows none, found by a walk
of the whole state once every initialiser ran (the save's first pass, charged to the meter), fail the restore with an
`IllegalStateException` naming the variable or the path and saying that an initialiser read a variable before its
initialiser ran; the VM is then unusable, as after any failure of phases 2 to 4. A reload fails the same way and is
rolled back (11.5).

## 11. Hot reload

### 11.1 API

```java
public List<CompiledModule> compileReload(List<Source> sources, VmDefinitions definitions)   // Engine, any thread
public List<Mismatch> installReload(List<CompiledModule> modules, Migration migration)       // Vm, its thread
public List<Mismatch> reload(List<Source> sources[, Migration migration])                     // Vm: compile + install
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

A reload gives a module a **new version of its installation**: it keeps the module's position, name and installation
number, keeps every VM-owned object whose meaning did not change, and replaces its code. "Did not change" is decided
by the **deep layout fingerprints** of 7.3 (B5), never by type names: a struct parameter or a captured `List<Damage>`
whose layout changed changes the scalarised method type or the columns the code reads, while its name stays.

| Object of the old installation                          | After the reload                                                         |
|---------------------------------------------------------|--------------------------------------------------------------------------|
| a variable's cells, same name and deep fingerprint      | kept (importers and snippets stay linked); the value is the round trip's (11.4) |
| a variable whose deep fingerprint changed, removed or new | new cells or none; importers must be in the batch (11.3); new ones initialised in phase 3 |
| an exported function's script and host call sites, same deep fingerprint of the signature | kept, retargeted to the new method (and `f$host`, M4 17) |
| an exported function removed, or with another deep fingerprint | its call sites retargeted to a `function unavailable` trap (host handles from `vm.function` then trap); importers must be in the batch |
| a function slot whose identity binds (7.2) to a function with the same deep fingerprint of signature and captures | kept and retargeted; it **takes the identity** of the function it binds to (S8), so a later save writes the current identity; its Java proxies and frozen copies run the new code |
| a slot bound by `rebind` or `unavailable`, same deep fingerprint | kept, retargeted to the rebound function or to the unavailable trap, so Java-held values follow without a walk |
| any other slot (no binding, or a changed fingerprint)   | retired with `function unavailable`: Java-held values trap instead of reading stale columns |
| declared handlers                                       | the old ones leave the registries; the new code's are added at the module's position in phase 3 |
| subscriptions, in every registry, and their handles     | kept **by identity** through the round trip, as Java objects are (R2-S2): phase 2 sets each one's handler to its rebuilt value; registry entries and handles, Java-held frozen copies included, stay the same objects |
| a publication, same signature and deep fingerprint, same publisher, same method type or variable layout | its definition record (identity, owner, place) kept with the new version's signature, its cell or call site kept, retargeted in phase 2 if a module of the batch owns it: snippets, `GlobalVariable` handles and path values stay valid |
| a publication changed, removed or moved to another module | retired (`GlobalVariable` handles refuse use, its call site and path value trap `function unavailable`) and the redefinition switch point invalidated **in phase 2** (R2-S7), so snippet handles relink (design 5.10); an installed module outside the batch that uses it refuses the reload (11.3); the new definition, if any, is defined in phase 3 after its module's initialiser |
| a replaced function (`permitReplacement`), of the host or of a module | kept replaced, retargeted in phase 2 if a module of the batch owns it; a reload whose new version stops replacing it is refused, since the replaced function is gone (`DefinitionsChangedException`); one replacing it with another signature does not compile (E0306); a reload that changes or removes a function another module replaced is refused |
| a published struct variable                             | a module variable: its cells kept if its deep fingerprint is unchanged, otherwise new ones (the variable row); it has no bridge unit, only a host struct variable has one (M4 17) |

A slot that only Java holds after the round trip, the state's values being rebuilt, binds by its exact identity
(plan amendment 66): a lambda whose body changed, or a function renamed or rebound by the migration, is retired; the
report lists every retired slot of a named function or lambda, because its function's layout changed or because the
new code has no function of its identity (plan refinement 2, amendment 76).

### 11.3 Checks

Before anything changes (phase 1 of 11.5):
- **HR3.** Every installed module **outside** the batch that imports or links a replaced module, or uses one of its
  publications, has its recorded interface fingerprints (M6 6.5) compared with the new versions' interfaces; every
  difference, with HR4's, goes into one `DefinitionsChangedException` (R2-m9), each naming the importer and the
  definition (`module 'ui' uses 'combat.Damage', whose layout changed in the reload; reload 'ui' with it`). So no
  compiled code ever sees a definition change type, as design 5.9 requires.
- **HR4.** The batch's modules pass the install checks of design 5.11 against the VM as it will be (their host
  dependencies current, their publications free, permitted, or their own).
- **HR5.** The state is matched to the new versions by section 9, through the round trip of 11.4.

### 11.4 One path: the in-memory round trip

Every reload carries the VM's script state through the format (S16b): the writer of section 5 encodes every root,
with Java objects passed **by identity** instead of through codecs, and the decoder of 6.3 builds the new graph against
the new code through the matcher. Subscriptions pass by identity too (11.2). Every counted object is rebuilt, sharing
preserved (storage identity is not observable); counts come from the recount; the writable host variables keep their
values, which the round trip's would equal (a script-value type holds no counted object: plan amendments 80, 116), and
the generator and host arrays are not touched. The cost, a save and a restore of the state on every reload, holding
the old graph, the bytes and the new graph at once (about twice the state's memory), is reported in time and
allocation (17, R2-m10); a **code-only** path is left to M9's performance pass (19).

### 11.5 Atomicity

`installReload` runs in four phases:

1. **Prepare** (changes nothing): HR1 to HR5, the round trip into detached objects, the new units defined and their
   linkage resolved with the kept objects of 11.2 and new ones; a converter's exception is a `ValueRejected` (X10). Any
   failure throws (`StateMismatchException`,
   `DefinitionsChangedException`) and the VM is unchanged.
2. **Switch**, every change recorded in the **journal** below; the redefinition switch point is invalidated here if any
   publication changes, so snippet handles made in phase 3 link to the new definitions (R2-S7). No script or host code
   runs. The slots that did not bind are retired here, before any new initialiser can call them; so are the
   publications the reload changes or removes, and the replaced versions leave the dependants of what they used.
3. **Initialise**, module by module in batch dependency order, replaced and added alike (S9): the module registers as
   a dependant of what it uses; its new variables' initialisers run in declaration order, or an addition's whole
   initialiser, through a host entry; then its declared handlers join the registries at its position (subscriptions
   never left them, R2-S2); then its new paths are defined and its first replacements made, as an installation makes
   them once its initialiser returned (M6 7.2), and its new interface joins the definitions with them, so that a snippet
   compiled from then on finds the fingerprint of every publication it uses (plan amendment 93). The units of the
   batch link those paths in phase 1, to entries made then and defined here. An event an initialiser raises reaches
   every kept subscription with its new handler, unlike a restore's (10.1; plan amendment 137). Once every
   initialiser ran, the state is walked for nulls, as after a restore (10.3); a `null` fails the reload, which is
   rolled back, the journal restoring every module's cells phase 3 wrote.
4. **Commit**: drop the journal; recount if needed; the old units become unreachable.

**The journal** (S7) records, before phase 2 changes it, every mutable holder the switch touches:

| Holder                                                          | Journal entry                                          |
|-----------------------------------------------------------------|--------------------------------------------------------|
| the target of each kept script call site, host call site and slot | the old target                                       |
| the identity of each kept slot (S8)                             | the old identity                                       |
| every root cell of every module (the round trip's new values)   | the old reference or scalar                            |
| each event registry: its entry array and its subscription counter (S6) | the old array and counter                       |
| each subscription's handler value (R2-S2)                         | the old value                                          |
| the redefinition switch point (R2-S7)                              | invalidated again on rollback                          |
| `modulesByName` and each replaced module's `InstalledModule` record | the old record; additions removed                  |
| the `installations` counter (additions)                         | the old value                                          |
| the definitions table: interfaces, publications, retirements, dependant registrations (`DependantRegistrar`) | the old maps (copy-on-write, design 5.11) |
| `VmRuntime.pathValues`, converters' caches                      | the old entries                                        |
| struct-global bridge units and `GlobalEntry` cells of published struct variables | the old ones                          |
| the generator's state, and the writable host variables' values (S7) | the old values                                     |

**Rollback.** A throwable in phase 2 or 3, an `Error` included, replays the journal backwards, restoring each
subscription's handler; then it withdraws only the subscriptions created after the journaled counters (never one that
existed before, whatever its handler's slot, S6, R2-S2), retires the slots the new code created, releases the new cells,
invalidates the switch point again so that snippet handles made in phase 3 relink to the old definitions (R2-S7), and
rethrows. The journal records at the start of phase 2 the holders phase 3's code may change as well as the switch:
the definitions (copy-on-write makes the table, the entries and each entry's record, bridge, retirement and dependants
cheap to keep whole), the VM's path values, every registry's array and counter, the generator and the writable host
variables; the switch records an entry before each of its other changes (plan amendment 94). What the reload created
and the host may hold traps: the new units' slots, call sites and host call sites trap `function unavailable`, and an
entry it defined is retired, so its `GlobalVariable` handles refuse use and a snippet naming its path no longer
compiles. Releasing the new cells is the recount from the old roots. The VM then runs the old code on the old state,
with these **documented exceptions**: effects of the new initialisers through host functions, raised events and Java;
their in-place changes to storages reachable from kept cells are journaled with the cells (the round trip built new
storages, which the rollback drops), but their `cancel()` of subscriptions that existed before through handles is not
undone, nor anything a handler run by their raises did outside the VM's state, nor the elements they wrote into host
arrays, which are the host's storage. Only if the rollback itself throws is the VM left unusable, as after a failed
restore (10.3), with its own message (`this VM's reload failed; create a new VM`); its throwable propagates instead of
the first. M8's transactional calls could later make phase 3 fully undoable.


### 11.6 Relation to redefinition (design 5.9)

Design 5.9 calls "replacing a definition together with its dependants" hot reload. M7 does it for module-owned
definitions, which `installReload` replaces with their dependants. For **host** definitions 5.9's rule stays: a host
that changes the signature of one that modules use saves, creates a new VM with the new definition, and restores.

## 12. Determinism across the boundary

A VM saved, restored with the same code and continued behaves exactly as if it had not been saved (brief):

- **D2. Same inputs.** Restored: every cell, host variable and element, bit for bit (NaN payloads, which no script
  can observe, excepted, design 5.14); map insertion order; the generator's state; the order of handlers (10.2); which
  holders share each storage and function value, so the same changes copy (M5 2.3's invariant, V8); storages' immortal
  flags; the identity of Java objects among themselves (K6); subscriptions and every handle's sharing of them.
- **D3. Renumbering.** Installation numbers and subscription sequence numbers are VM-internal: only their order is
  observable, and a restore renumbers them in order. Save writes none of them, so saving the restored VM gives the
  same bytes as the original save (16.2).
- **D4. Capacities and removed map entries are not observable.** No member exposes a capacity. The operations whose
  behaviour could depend on one, checked against `ColumnStorage` and `MapStorage`:
  - **growth** (`add`, `insert`, map insertion) allocates when the storage is full: *when* it allocates depends on the
    capacity, *what* it does not;
  - **`swapRemove`, `removeAt`, `removeLast`, `clear`, `removeWhere`** depend on the length and the elements only;
  - **`collection too large`**: a list traps when its length would exceed the maximum, whatever its capacity; a map's
    `grow` traps only when its capacity is the maximum and no entry is removed (`worthCompacting` compacts first when
    any is), that is when it holds the maximum number of **live** entries, which a restored map with the same entries
    also does;
  - **map iteration order**: iteration walks the entries in position order, skipping removed ones; compaction moves
    live entries down in their order; a removed key inserted again is appended. So the order is the insertion order of
    the live entries, which is all the format saves; the removed entries' positions decide nothing a script sees;
  - **removal marks, sort scratch, the map index**: internal, sized from capacity, never observable.

  So a restored storage has a capacity equal to its length and a restored map no removed entries, which keeps V2
  (every allocation bounded by the input). Only *when* allocation happens differs, which only M8's budgets would show:
  M8 must charge them in terms of observable sizes, not capacities (question 24.1, 19).
- **D5. Pending state.** Between calls there is none (SP2): no pin, loan, scoped value, register content or pending
  notification (M9 delivers notifications when the call returns). Snippet caches are rebuilt deterministically.
- **D6. What is not covered**: host state (codecs reconstruct what the host chooses; Java-typed host variables are the
  host's), and restores whose code differs from the saved VM's.

## 13. Public API

### 13.1 Additions

| Type or member                                                              | Role                                         |
|-----------------------------------------------------------------------------|----------------------------------------------|
| `Engine.Builder.declareCodec(String, Class<T>, ValueCodec<? super T>)`      | registers a codec (8.1)                      |
| `Engine.Builder.saveHostArray(String)`                                      | opts a declared host array into saves (K8)   |
| `Engine.compileReload(List<Source>, VmDefinitions)`                         | compiles replacements and additions (HR1)    |
| `Vm.save()` → `byte[]`                                                      | saves (sections 3 to 5)                      |
| `Vm.restore(SavedVm, List<CompiledModule>)`, `restore(..., Migration)` → `List<Mismatch>` | restores into a fresh VM (section 10) |
| `Vm.installReload(List<CompiledModule>, Migration)`, `Vm.reload(List<Source>[, Migration])` → `List<Mismatch>` | reloads; `reload` compiles first (section 11) |
| `SavedVm` (`parse(byte[])`, `formatVersion()`, `moduleNames()`)             | a validated save; immutable, thread-safe     |
| `ValueCodec<T>`; `Migration`, `Mismatch` (sealed, 17 records), `Resolution` | 8.1; 9.5                                     |
| `InvalidSaveException` (an `IllegalArgumentException`); `StateMismatchException` (an `IllegalStateException`) | malformed input (V13); unresolved mismatches (9.6) |

The returned lists are the success reports of 9.6. `moduleNames()` lets a host see which modules (mods) a save needs
before it compiles anything. No `ScriptType` is added: the host never handles compound script values (X9).

### 13.2 Thread rules and documentation for hosts

Consistent with design 5.11: `SavedVm.parse` and `Engine.compileReload` run on any thread, concurrently with the VM;
`save`, `restore`, `installReload` and `reload` run on the VM's thread, between calls (SP1); codecs and the migration
hook run on the VM's thread inside those calls and may not call the VM (SP3). A `SavedVm` may be restored into several
VMs, on their threads. `Vm`'s Javadoc states that `let` and `var` module variables are state (their initialisers do
not run again), `const` declarations are code (a reload shows their new value), effects that must happen on every load
belong in an exported function the host calls (language 2), and Java-typed host variables are never restored.

### 13.3 Exceptions

| Situation                                                        | Exception                                              |
|------------------------------------------------------------------|--------------------------------------------------------|
| save, restore or reload during a call, or from a codec or hook; a change of modules or definitions in phases 2 to 4 | `IllegalStateException` (SP1, SP3) |
| save meets a Java object without a codec, or a codec throws      | `IllegalStateException` with the path (W1)             |
| malformed bytes                                                  | `InvalidSaveException` with the offset (V13)           |
| restore into a VM where a module was installed; any use of a VM whose restore failed after phase 1 | `IllegalStateException` (10.1, 10.3) |
| any use of a VM whose reload's rollback failed                  | `IllegalStateException` (11.5)                         |
| unresolved mismatches                                            | `StateMismatchException` listing them (9.6)            |
| an importer outside a reload batch, a host dependency, a publication or a replaced host function | `DefinitionsChangedException` (HR3, HR4) |
| a reload-compiled module given to `install`, or the reverse      | `IllegalArgumentException` (HR1)                       |
| an initialiser traps during restore or reload                    | the `ScriptTrap`, after the rollback (11.5) or with the VM unusable (10.3) |
| an initialiser reads a variable before its initialiser ran       | `IllegalStateException` naming the variable or the path, after the rollback or with the VM unusable (10.3) |
| the migration's `resolve` throws, or a converter throws an `Error` | that throwable as it is, the VM unchanged (plan amendment 138) |
| a call through an unavailable or retired function                | the `function unavailable` trap (B5, 11.2)             |

## 14. Sandbox

- **No code from files.** A save holds no code (C1); loading defines no class from its content and generates no
  bytecode. Generated code does not change in M7, so the allowlist (design 5.4) and the constant-pool audit stay as
  they are; the new runtime code (writer, decoder, matcher, journal) is not on the allowlist, and no generated code
  reaches it.
- **No widening.** A loaded function value binds only to a function the current code defines, of exactly its holder's
  type (B7); every reference has the type its position expects (V11); a subscription binds only to an event the engine
  declares, with the event's handler type (V10); a saved host variable only to a current writable host variable of a
  script-value type, never a read-only one or a constant (R2-S9); a host array only to one the engine declares and opts
  in; a Java value only to an instance of the position's class built by a codec the host registered, or a constant of a
  declared enum (K4, K5). No path, module or class named in a file gives access to anything the code could not already
  reach.
- **No reflection on file content.** Names from the file are looked up in the engine's tables (V6); enum constants come
  from `getEnumConstants()` of a declared class.
- **Bounded cost.** Allocation and time linear in the input (V2), but for the rebuilding of map indices, whose probes
  are bounded by V9's budget (S11), the sort of the structural types (`n log n`) and the hashing of each new string;
  texts are built only for mismatches and bounded (plan amendments 126 to 128). A saved type's current form is built
  once, and only up to the larger of 1,024 nodes and the current code's widest type, so that types sharing their
  components cost their bytes, not their trees (plan amendment 132); every loop of the save packages and of restore
  and reload is charged, bounded by a constant or by the current code (plan amendment 136).

## 15. Diagnostics, traps and exception kinds

No new diagnostic or trap. E0304 also covers a cycle through an installed importer of a replaced module (HR1).
`function unavailable` also reports a value bound `unavailable` or loaded unavailable and a slot or call site a reload
retired, naming why (`function unavailable: 'combat.update.<lambda>' was removed by a reload`). Exceptions: 13.3; every
`Mismatch` message is listed in the Javadoc and tested word for word (16.3).

## 16. Testing

### 16.1 Round trips of every kind of value

Each row is checked in every **holder**: a module variable, a host variable (script-value types only), a struct field,
a variant field, an element of a list, of an array, a map key (key types) and value, a capture of a function value,
and, for function values, a subscription. A round trip saves, restores into a new VM with the same modules, compares
every value and the counts, checks `VmInvariants`, saves again and compares bytes.

| Kind                                   | Cases                                                                         |
|----------------------------------------|-------------------------------------------------------------------------------|
| `i32`, `bool`                          | `0`, `-1`, `MIN_VALUE`, `MAX_VALUE`; `true`, `false`                          |
| `f32`                                  | `0.0`, `-0.0`, infinities, the smallest subnormal, NaNs of several bit patterns (one canonical in the file) |
| `string`, `string?`                    | empty, ASCII, Latin-1, beyond Latin-1, unpaired surrogates, repeated (back-references), `null` |
| Java values                            | a codec value, the same object twice, two equal objects, a subclass through a base codec, a declared enum constant, an opaque value, `null`, no codec (W1); a Java-typed host variable left as the host bound it |
| structs                                | nested, a vector, `quat`, an engine struct, a struct global (record)          |
| sum types                              | unit, positional and named variants, nested sum types, 31 nested two-variant enums (B1), `Option`, `Result` |
| collections                            | the empty constant of two installations, a mortal empty list, shared storages (holders 2 after the load), nested sharing (`x = [x, x]` 40 times: 41 objects), immortal storages, a map with removed entries and keys inserted again (insertion order kept), struct and sum-type elements and keys |
| function values                        | a named function, a method, an operator, a capture-free lambda, a mortal capturing lambda, an immortal run-time value, a frozen copy stored by a Java callback, a published path's value, an unavailable value of a failed installation |
| subscriptions                          | active ones of several owners, the order across modules, a cancelled one shared by two handles, a handle captured by another handler |
| the generator, host arrays             | the next 1,000 draws equal after draws; opted in (contents restored), not opted in (untouched), too short (mismatch) |

### 16.2 Continuing after a round trip

`ContinuationTest` (S16d) runs scripts (an entity update loop, a quest with self-cancelling subscriptions, a dialogue
state, collections changed in place, random draws) `n` steps uninterrupted, and again with a save and restore after
step `k`, for every `k`; and a seeded generator of operation sequences over a fixed module (lists, maps, sharing,
closures, subscriptions, cancels, raises, draws), with saves at seeded points chained several times. Outputs, counts
and the final save's bytes must equal the uninterrupted run's. Saving twice gives the same bytes (D1); saving the
restored VM gives the original save (D3).

### 16.3 Golden files and schema evolution

`script/src/test/resources/saves/v1/` holds, per case, a script, the committed `.save` produced by running it, and the
expected output of continuing it. `GoldenSaveTest` checks that running the script saves exactly the golden bytes, that
restoring the golden and continuing prints the expected output, and that saving right after the restore gives the golden
bytes again. Golden scripts build their state from literals and integer, string and collection operations only, so their
state depends on no math or compiler choice (R2-m8). **Rule:** a golden file is never regenerated. If a change makes the
first check fail, the format changed: the version increases (FMT9), the new version gets its own golden folder, and the
old folder stays, with the second check still required. The cases cover every section, object kind and scalar kind, plus
a VM with no module.

`SchemaEvolutionTest`: for each row and column of 9.2, a save made with one version of a module and restored with
another, with the default migration (the exact `StateMismatchException` message) and with each accepted resolution; the
same cases through `installReload`, which must give the same outcomes (one mechanism). Renames of every kind, a dropped
module with subscriptions, lambda binding (B4: a lambda inserted before two of one type, the saved values bind by
fingerprint; a body edited, unique substitution reported; two edited, ambiguous, refused by `DEFAULT`; an `on` handler
inserted before another; a curried factory and a value lambda inside an inlined lambda, restored with the same code,
R2-S4; captures differing in names or types, R2-S3), a function renamed with closures inside it (R2-S5), a saved host
variable now read-only (R2-S9), a new enum-typed field without default (R2-m7), a rebind, map key collisions, codec
failures, host arrays.

### 16.4 Reload

`HotReloadTest`: reloads with and without layout changes; importers outside the batch with unchanged and changed
fingerprints (refused, VM unchanged); a batch with importers; additions only (an atomic `loadAll`); publications kept,
changed and removed (snippet relinking); a replaced host function kept and dropped (refused); `vm.function` handles of
kept and removed functions; declared handlers replaced at their position. Type safety (B5): a Java-held callback
capturing a `List<Damage>` across a `Damage` layout change (it traps with `function unavailable`), a struct-parameter
function value across a layout change, a Java-held substituted lambda whose two reference captures swapped places
(R2-S6). Subscriptions (R2-S2): a handler of a module outside the batch cancelled through a handle in VM state, and
through a Java-held frozen copy, after a reload. Identity (S8): reload with a substituted lambda, save, restore with the
same code under a migration that fails on everything: no mismatch. Order (S9): an initialiser raising an event whose
handler, in a later module, reads its own new variable. Rollback: for initialisers without effects on existing state, a
save before and after the failed reload gives the same bytes and the old code runs; a module owning a subscription
before a reload whose initialiser traps keeps it (S6), and so does one whose handler was rebound to a new slot (R2-S2);
a host function evaluates a snippet in phase 3, the reload fails, and the snippet handle works on the old definitions
(R2-S7); one test shows each documented exception of 11.5 (S7); each method SP3 forbids, called from a host function
during phase 3, throws (S10); after a failed restore, one call of each kind of handle throws (R2-m1). Old units unload
(a weak reference to the old loader is cleared after collection).

### 16.5 Corrupted, truncated and hostile input

Every case runs with a migration that **fails on everything** (m26). The **oracle**: an `InvalidSaveException` or a
`StateMismatchException`; or the restore succeeds, `VmInvariants` hold, and save, restore, save gives two equal byte
arrays (S16c). No other throwable, and allocation, measured with `ThreadMXBean.getThreadAllocatedBytes`, at most 64
times the input's size plus a constant, for test modules whose widest type keeps that factor meaningful (m25).

- **Truncation** of each golden file and of small saves at **every** offset.
- **Mutation** at every offset of small saves (each byte XORed with `0x01`, `0x80`, `0xFF`, and set to `0x00`), as is
  (the CRC catches it) and with the CRC recomputed (structural validation).
- **Fuzzing** with a fixed seed (`SaveFuzzTest`): random multi-byte mutations, insertions, deletions, splices of two
  saves, inflated varints and length fields, with the CRC recomputed; 20,000 inputs in the build, more under a profile.
- **Hand-written hostile files**: a length of 2^31; a count beyond the section; a forward and a self reference; an
  unreferenced object; a schema of 31 nested two-variant sums with a `List` of a million elements of the first variant
  (B1: loads in linear time and memory); a type twice in the schema; a reference whose type differs from its object's, a
  list object where a map is expected, a function value of another function type (B2); an active subscription missing
  from the lists, listed twice, under another event, cancelled but listed, with a handler of another type, an owner
  beyond the modules, lists out of order (B3); a type containing itself without a collection; 33 levels of nesting; a
  non-canonical NaN; a `bool` of 2; a tag beyond the variants; a duplicate map key; 2^17 colliding string keys, short
  and with a common 1,000-unit prefix (V9, R2-S8, with a time bound); a zero-field `combat.Damage` holding 2^32-1
  elements, and a fieldless struct byte of 1 (R2-S1); a lambda whose captures omit one, add one or change a type, a
  named function with captures, `f = 1` for a lambda with captures, `f = 3` (R2-S3); a saved host variable over a
  read-only one (R2-S9); a length above the maximum length, a map count above the maximum entries (R2-m3); a class name
  in an opaque type that names `java.lang.Runtime` (never loaded); an unknown codec; a later format version; a coroutine
  object.

### 16.6 Script suite

New directives (the suite's README documents them):

| Directive                                   | Meaning                                                                       |
|---------------------------------------------|-------------------------------------------------------------------------------|
| `// setup: save and restore`                | between sections: the runner saves, creates a new VM, performs again the setup directives that declare host bindings **with the same fixture instances** (S14), restores with the modules loaded so far, checks that saving the new VM gives the same bytes and that `VmInvariants` holds, and continues there |
| `// reload: name`                           | starts a section holding a new version of the installed module `name`, or a new module; consecutive reload sections form one batch, reloaded with `vm.reload` |
| `// expect reload error: message`           | the reload of the comment's section fails with this message (its first line); the runner checks that a save before and after gives the same bytes |
| `// restore: name` (plan amendment 101)     | starts a section holding the version of the module `name` a restore of changed code compiles, or a new module; consecutive restore sections form one batch: the runner saves, makes a new VM of the restore engine, binds it again and restores the save into it with the batch's texts; `// restore: name removed` leaves the module out |
| `// expect restore error: message` (101)    | the restore of the comment's batch fails with this message (its first line); the file goes on in the VM it saved |
| `// setup: restore engine EDIT` (101)       | the engine of the file's restore batches declares a class with other options, drops or redeclares an event, drops a codec, or drops, unsaves or redeclares a host array, so that a script reaches the mismatches only a changed engine causes |
| `// setup: migration ANSWER`                | the runner's migration answers a mismatch with any resolution the mismatch accepts (plan amendment 102): `drop`, `rename … to`, `reset`, `convert … by CONVERTER`, `replace … with VALUE`, `rebind`, `unavailable`, `accept` and `cancel` of each kind, such as `drop variable m.x`, `convert field m.T.f by float`, `replace codec C with null`, `drop host array a`; every mismatch it sees, and every entry of the success report, is printed as `migration: DESCRIPTION` |
| `// setup: no round trip: REFUSAL`          | excludes the file from the round-trip check: `REFUSAL` is the start of the message the save or the restore fails with, which the runner checks, and a comment says why (plan amendment 56) |

**Round-trip pass.** The runner runs every file a second time with a save and restore after each module and snippet
section and at the end, and requires the same outputs and traps and equal bytes for the final saves of both runs. The
new VM gets the **same** fixture instances, as a game re-binds its own objects, so host state continues across the
round trip; fixture codecs resolve objects by id against those instances (S14). **Opt-out categories:** files whose
fixtures hold Java proxies of script functions or VM handles (`GlobalVariable`, `HostArray`, snippet handles), and
files testing failed installations whose retired values Java holds. The plan's first step measures the pass's cost; if
it doubles the suite's time beyond what the build tolerates, the pass keeps only the end-of-file round trip (risk 23).

New directories: `saves/` (round trips, sharing, subscriptions, the generator, host arrays), with `saves/evolution/`
(restores of changed code through `// restore:`, every `Mismatch` kind), and `reload/` (reloads, evolution through
`// reload:`, rollback, every `Mismatch` kind a reload meets). `ScriptSuiteCoverageTest` requires a script showing
each kind of mismatch on each route it occurs on and one giving each kind of resolution (plan amendment 103).

### 16.7 Example

`be.imgn.script.examples.saves` (the brief's "save-and-resume round trip"): a small adventure (inventory map, quest
subscriptions, a party list, random loot through a host dice function, a `Monster` declared class with a codec by id),
played for some turns, saved, restored into a new VM, continued, and compared with an uninterrupted run; then restored
with a patched module (a field added, a variable renamed through a migration); then a hot reload of a quest's handler.

## 17. Benchmarks

A **realistic state** (`SaveBenchmark`): 5,000 entities in a `List` of a 10-scalar struct, three `Map<string, i32>` of
1,000 entries, 200 capturing function values, 100 subscriptions, 20 codec objects, ten modules of twenty variables.
Java baselines hold the same data in plain Java and serialise it by hand with a `ByteBuffer`, reading it back with
length checks. Measured under M6's noise rule (three forks, 5 + 5 iterations, `-prof gc`).

| Benchmark                          | Measures                                           | Threshold                                     |
|------------------------------------|----------------------------------------------------|-----------------------------------------------|
| `SaveBenchmark.save`               | `vm.save()` of the state                           | ≤ 2.0 × the Java writer                       |
| `SaveBenchmark.restoreState`       | the state part of `parse` + `restore`: decode, validate, build, recount: `restore` minus `restoreInstall`, as plan refinement 8 computes it (S15) | ≤ 3.0 × the Java reader |
| `SaveBenchmark.restoreInstall`     | installing the ten modules without initialisers    | reported, with the fixed cost per module      |
| `SaveBenchmark.bytesPerElement`    | bytes of the entity list per element, logged by `SaveSizes` (plan amendment 109) | ≤ 1.02 × its scalars' bytes                   |
| `SaveBenchmark` allocation         | save; restore                                      | save ≤ 1.5 × the output's size + 64 B per object; restore reported against the state's size |
| `ReloadBenchmark.reload`           | `installReload` of one edited module with three importers, the realistic state in the VM (compilation excluded) | reported, time and allocation, no threshold: about a save plus a restore of the state (11.4), the numbers M9's code-only path is judged against (R2-m10) |
| `ReloadBenchmark.endToEnd`         | `vm.reload` including compilation                  | reported                                      |
| earlier benchmarks                 | rerun                                              | unchanged within the noise (M7 changes no generated code; the host entry gains the checks of 10.3 and R2-m1, plan amendment 113) |

As built (plan amendment 109), the state is `RealisticState` and its Java baseline `JavaState`; `ReloadBenchmark` also
reports `reloadEmpty` (the same reload with an empty state) and `setupOnly` (the allocation of its setup), and
`InstallBenchmark`, which uses only milestone 6's API, measures `vm.install` of the ten modules on both milestones.

## 18. Alternatives considered

- **Code** (2): saving sources and recompiling them, even as a fallback for modules the host lacks, runs code from the
  file and resurrects old code; saving class bytes also ties a save to a compiler version.
- **Format** (4): a pre-order stream with inline objects (design 5.13's draft) needs a work list to build parents
  after children and a separate cycle check, where post-order makes acyclicity structural; flat leaf lists (the first
  draft) are exponential in nested sum types (B1); row-major elements and varints for every number lose bulk column
  copies; physical pool slots tie the file to M4's slot assignment; big-endian does not match the machines games run
  on; a text format and `java.io.Serializable` are forbidden by the brief.
- **Capacities** (D4, question 24.1): saved, a hostile file claims a 2^31 capacity for an empty list, which no
  input-size bound allows; a logical capacity kept beside smaller arrays costs a field and slow-path logic in every
  storage for an effect only budgets can show.
- **Reader-side canonical enforcement** (the first draft): a second statement of the writer's order that could
  disagree with it; the writer's determinism is tested instead (S16c). **Duplicate keys checked with `KeySort`**
  instead of a probe budget: a second pass through every map at load, where the budget reuses the index the map needs
  anyway (S11).
- **Binding** (7): positional identity, or ordinal first, rewires every later lambda to its neighbour of the same type
  when one is inserted (B4); fingerprint only breaks every saved value of an edited lambda; names written in scripts
  (`fn@retry(...)`) are a language change no host asked for.
- **Codecs** (8): their own writer and reader types are two more public types where the JDK's `DataOutput` and
  `DataInput` suffice; references between table entries need two-phase construction for cycles, where K3's
  identifiers are what games use; class names in the file would be loaded (V6) and break on renames; codec aliases
  are unnecessary when codecs version their own bytes.
- **Evolution** (9): migrations in the script language need typing of old types, and the brief asks for host hooks;
  renames declared up front are a second API; implicit `i32` to `f32` conversion is lossy (`convert` makes it one
  line); errors for added fields without defaults would break every save on `armor: i32`.
- **Host variables of Java types** saved through a per-variable opt-in: more API for objects the host owns (S12).
- **Reload** (11): as save and restore into a new VM, it loses the host's proxies and handles; a code-only path besides
  the round trip (the first draft) is a second decision procedure with its own type-safety risk (B5), deferred to M9;
  rebuilding only objects of changed types still needs the whole walk to find holders. **Rollback for restore** (the
  first draft): a fresh VM can be discarded (S16a).

## 19. Interaction with later milestones and non-goals

- **M8.** Restore and reload are not calls: no budget is charged for building the state. M8's allocation budgets and
  VM size cap must be functions of observable sizes, not capacities (D4): M5 16 told M8 to charge "the bytes of the
  arrays they allocate, detaches included", which a restored VM, whose capacities equal its lengths, would be charged
  differently for (m17). M8 may check the VM size cap in restore's phase 1. Transactional calls journal writes; a save,
  restore or reload is never inside one (SP1). If M8 saves fault counters, it adds a section and a format version.
- **M9.** The **code-only reload path** (keep every object when no live layout changes, decided statically over the
  variables of every module and the captures and parameters of every live slot, with the deep fingerprints of 7.3) is
  an optimisation for M9's performance pass, judged against `ReloadBenchmark`. Inspection reads the state schema of
  7.3. Watches are keyed by path, not cell, since a reload may give a variable new cells. **Module-scope snippets**
  (M9's console) link private cells and functions: a reload must invalidate them, since the switch point covers only
  publications (m29).
- **M10.** Coroutine frames, which can be cyclic, are entries of `COROUTINES` referenced by index, in format version 2
  (4.11, R2-m12); a coroutine whose body fingerprint changed is a new `Mismatch` record with cancel,
  restart or migrate (design 5.12); frames are roots of the walk and of the recount.
- **Non-goals of M7:** unloading a module (`Vm.unload`); making `loadAll` all or nothing (a batch of additions through
  `installReload` is atomic, and `loadAll`'s documented behaviour stays); rollback of a failed restore; saving
  snippets, host bindings, Java proxies; compression; streaming saves larger than memory; saving inside a call.

## 20. Promises honoured and departures

### 20.1 Promises earlier milestones made to M7

| Promise                                                                         | Made in           | Kept by        |
|---------------------------------------------------------------------------------|-------------------|----------------|
| NaN in one canonical form; the generator's state saved                          | M1 14, M2, design 5.14 | 4.2, 4.9  |
| only new variables' `$init$` run on restore and reload                          | M2, language 2, design 3.5 | 2.2, 10.1, 11.5 |
| exported-function call sites retargeted, both call sites of a bridged function, a struct global's bridge regenerated when its layout changes; module classes replaced | M2 17, M4 17, design 5.5 | 11.2 |
| global definitions saved in definition order; definitions replaced with their dependants | M2, design 5.9 | departure; 11.6, partly (20.2) |
| Java objects through codecs registered on the engine by class                   | M3 17             | section 8      |
| struct and sum values matched by field and variant name; unused slots neutral   | M4 7.1, 17, R-m7; M5 | X2, FMT4     |
| storages written once with back-references in a deterministic order; holders from the recount, pins 0 but host arrays', lends 0 | M5 16, R8 | FMT7, V8 |
| the empty storage saved as such; saturated storages keep their flag; an added field's column filled with its default | M5 16, S1 | 4.2, 4.5, X4 |
| a save whose references make a counted object reach itself is rejected          | M5 16, m7; M6 3.1, 17 | V7, 5.1    |
| storages survive hot reload, rebuilt only when their layout changes; capacity saved and charged by M8 | M5 16 | departures (20.2) |
| host arrays saved only on opt-in, columns by name                               | M5 16, language 9.9, 10.10 | K8   |
| runtime walks use explicit work lists                                           | M5 review S7      | V5, 5.1        |
| function values saved as identity and captures; constants by identity; immortal run-time values with their flag; no scoped value reachable | M6 17, F3, F11 | 4.2, 4.6; departure for the flag (4.5); SP2 |
| path values bound to the path's current owner; a cancelled subscription shared by handles saved once | M6 17, S7 | B3, 4.6 |
| slots, call sites and declared handlers retargeted or replaced on reload; old units unload | M6 17, design 5.3, 5.12 | 11.2 |
| importers' fingerprints rechecked on reload (`DefinitionsChangedException`)    | M6 6.5, 17        | HR3            |
| registries save subscriptions with owner and order; declared handlers are code  | M6 17, 9.2        | 4.7, 10.2, 11.2 |
| global ownership comes with the modules; permissions are re-granted, or attested by the save for its modules | M6 17 | 2.2, 10.1 |
| binding: exact, else a unique lambda of the same enclosing function and signature, reported | design 5.12 | B2 (refined, 20.2) |
| `loadAll` can become all or nothing                                             | M6 6.4, 17        | not taken (19) |
| the save-and-resume example; fixtures and directives for the script suite      | M2, M0 6, design 1.4 | 16.7, 16.6  |

### 20.2 Departures

- **Not saved:** read-only host variables, constants, functions and Java-typed host variables (3.1); saved host
  variables are written by path, not in definition order (D1); capacities and removed map entries (D4), against M5 16's
  "its length and capacity", and M5 16's promise to M8 holds only if M8 charges observable sizes (m17, 19); function
  values' immortal flag, derived on load (4.5).
- **Format and reload:** post-order objects instead of design 5.13's first-visit order (FMT7); every reload rebuilds
  every object through the round trip (11.4); host definitions with dependants change through save, new VM and
  restore, not in place (11.6); a failed restore leaves the VM unusable (10.3).
- **Binding** (B2) assigns sibling lambdas together, by fingerprint first, with the whole function type, and accepts
  only unique substitutions by default, refining design 5.12's per-value rule.
- **Trap text** (plan review round 1, m1): `function unavailable` keeps its fixed description, without the function
  and reason section 15 puts in it; a reload's report lists instead every slot of a named function or lambda it
  retired, because its layout changed or because the new code lacks its identity (plan amendment 76).
- **Tests** (plan review round 1, S4; the plan's refinements 10 and 11): the suite round-trip check saves, restores and
  saves again at the end of each file instead of running the file a second time (16.6), measured in the step that
  builds it; hostile inputs run every offset through `parse` and a seeded sample through `restore` (16.5).
- **Rows a reload cannot meet** (plan review round 2, S1): besides host variables, codecs and host arrays (9), Java
  classes, enum constants, events and a module removed or renamed, since a reload keeps the VM's engine and only
  replaces and adds modules.

## 21. Traceability to the brief

| Brief requirement ("The VM", "Serialization" and related)                             | Sections          |
|----------------------------------------------------------------------------------------|-------------------|
| a compact binary format of our own design; no JSON, text or `java.io.Serializable`; magic, version, fixed endianness | 4, 5, 6, 10, 18; 4.1, FMT1, FMT9 |
| all VM state: module state, handlers, function values, the generator; coroutines       | 3.1, 4.6, 4.7, 4.9; 4.11 (M10) |
| code handled: sources recompiled, or modules reloaded and state matched; decided       | 2                 |
| Java functions and bindings not saved, re-declared, reconnected by name and type; host-owned columns only on opt-in | C2, 3.1, 9.2, 10.1, K8 |
| values of declared Java classes need an engine codec; failure names the path          | 8, W1, W2         |
| schema evolution for variables, fields, variants, functions; defaults, errors or hooks | 9                 |
| hot reload on the same mechanism; old classes unloadable; script state across reload  | 11 (HR5, 11.4), 11.2, 16.4 |
| no identity hash codes or hash iteration order; same state, same bytes; determinism across the boundary | D1, 12, 16.2 |
| untrusted input: validate everything, bound allocations, no class named by the file instantiated, clear errors | 6, 14 |
| stable function identity across recompilation and save and load, anonymous functions included; outcome when gone | 7 |
| tests (round trips, continuation, golden files, evolution, corrupted and truncated), script directives, the example | 16 |
| VM save and load in the benchmark, time and allocation                                 | 17                |
| the threading split (compile off-thread, install on-thread); sandbox                   | 13.2, HR1; 14     |

## 22. Changes to the language reference and the design

**Language reference:** 02 (what restore and reload run; `let` versus `const`); 06 (6.11: binding of saved function
values, substitution, `function unavailable` after a reload); 09 (9.9: saving done, capacity not part of a value, 9.5's
"same capacity" as an implementation note); 10 (10.10: opt-in, codecs, Java-typed host variables as bindings); 11
(reload of modules, positions); 12 (handlers on reload and restore); 15 (`function unavailable` causes). **Design:** 02
(API of 13); 05-01 (codecs, state schema); 05-02 (cells across reload, the journal); 05-03 (unloading); 05-08 (reload
and interface checks); 05-09 (11.6); 05-12 (B1 to B7); **05-13 rewritten** from this design; 05-14 (D1 to D6); 05-15
(codecs, enums); 05-17 (opt-in); 06-testing (goldens, fuzzing, round-trip pass); README. **Other:** the script suite's
README (16.6), `docs/DIAGNOSTICS.md` (E0304), the examples' index.

## 23. Risks

| Risk                                                                                  | Mitigation                                                                |
|---------------------------------------------------------------------------------------|---------------------------------------------------------------------------|
| **Rollback of reload** misses a holder (a slot left retargeted, a registry entry withdrawn) | the journal table of 11.5 is the checklist; tests compare a save before and after every failed reload, and one test per documented exception (16.4) |
| **Hostile input** finds an unchecked count, an untyped reference or an exception other than `InvalidSaveException` | one decoder (6.3); V2, V10, V11; every-offset truncation and mutation; fuzzing with an allocation bound; hand-written cases (16.5) |
| **Binding surprises developers** (an ambiguous edit)                                  | sibling assignment by fingerprint (B2); ambiguous substitutions refused by default; the success report lists every accepted one |
| **State schema or deep fingerprints out of step with the runtime layout**             | computed from the same `Layouts` and linkage names as the code; a test walks every installed module and checks each schema variable against its cells |
| **Reload latency** (every reload is a round trip); **round-trip pass cost** over 1,800 script files | reported (17), the code-only path is M9's; measured in the plan's first step, with the end-of-file round trip as fallback |
| **Codecs** not deterministic or idempotent break D1 and D3; **golden files** regenerated by mistake | documented (K2), fixtures' codecs tested for byte equality; the rule of 16.3 in the test's Javadoc |

## 24. Questions for the owner

The work goes on with the recommended choice in each case.

1. **Capacities and allocation budgets.** Saving capacities faithfully lets a tiny hostile file demand a huge
   allocation, against the brief's input bound. Recommended (kept after review): capacities and removed map entries are
   not state (D4: nothing a script observes depends on them), and M8 charges budgets by observable sizes (20.2).
2. **"Java functions and bindings cannot be saved."** *Decided, the owner may overrule:* writable host variables of
   script-value types are saved by path and type; those of declared Java types are bindings, the host's value kept and
   only name and type checked (3.1). No per-variable opt-in in this milestone.
