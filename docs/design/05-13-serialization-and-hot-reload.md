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
