### 5.13 Serialization and hot reload *(M7)*

**Code is not saved.** The host installs the current modules into a fresh VM with `vm.restore(save, modules)` (or
reloads a module in a live VM), and the saved state is matched against them by name and type with the same
schema-evolution rules hot reload uses. Restoring or reloading never runs a module's top-level statements again
([language 2](../language/02-source-files-and-modules.md)): each module variable's initialiser is compiled as its own method, and only the initialisers of
variables that are new (absent from the save, or added by the reload) run. Removals and type changes are errors unless
a host migration hook handles them; function values and coroutines bind as in 5.12. Declared event handlers come from
the current code; dynamic subscriptions, stored function values, the random generator and suspended coroutines come
from the save. A restored VM therefore continues exactly like one that was never saved.

**Format.** Little-endian, a magic number and a format version; VM-level tables in a fixed order (modules in
installation order, each module's variables in declaration order, global bindings in definition order, then
subscriptions, coroutines and the random generator); collections in their language order (insertion order for maps);
each distinct Java object written once and referred to by index, so that identity (`==`) between Java references
survives a save and load (the index is assigned in write order, never from identity hash codes); no Java class names
(codecs are registered by name on the engine), every length bounded by the remaining input. Golden files pin each format
version.

**Collections** (plan of record from M5). A storage is enumerable from its shape (4.2): its length and capacity, then
each element's scalars by the logical layout (field and variant names), in index order; a map's live entries in
insertion order. A save writes **each storage once**, in a deterministic first-visit order (cells in declaration
order, then storages depth-first by an explicit work list), and later references as back-references, so sharing costs
nothing in the save (`var x = [0]; for i in 0..40 { x = [x, x]; }` saves 41 storages). It is taken between calls, when
no local, protection or loan exists. A load creates each storage with its capacity, `pins` 0 except a host array's
permanent pin, `lends` 0, and `holders` computed by the recount of 4.3 (`VmCounts`), so a loaded VM has the counts of
the saved one and makes the same copies; an installation's empty storage is saved as such and loaded as the loading
installation's empty storage of that shape, and an immortal storage keeps its flag. The loader rejects a save whose
back-references make a storage reach itself, which no VM can produce and a hostile file could. Schema evolution of an
element layout is the matching by name applied per column: an added field's column is filled with the field's default
for every element; storages survive hot reload as VM data and are rebuilt only when their element layout changes.
Host arrays are the host's unless it opts in: M7 adds the opt-in, saving the bound columns' contents by name.
