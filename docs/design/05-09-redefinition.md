### 5.9 Incremental definition and redefinition *(M2, M4, M6, M7)*

The host defines global variables, read-only variables, constants and host functions on a VM, and constants and host
functions on an engine builder, at any time, even from a host function while scripts run. Every global definition is
an immutable **definition record** (`DefinitionRecord`): its path, its **signature** (the sealed `Signature`, which is
also its kind: a variable's type and read-only flag, a constant's type and value, a function's parameter and return
types) and an **identity** token, a plain object new for each definition. The VM-side state of a VM's definition (its
cell or call site, the modules that depend on it, whether it is retired) is a `GlobalEntry`, used only on the VM's
thread; a `GlobalVariable` handle wraps it.

Compiled code records the signatures of the definitions it depends on (3.3). Installing a module registers it as a
**dependant** of each of them, before its initialiser runs (5.11). Defining a path that is already defined:

| Situation                                                    | Outcome                                                        |
|--------------------------------------------------------------|----------------------------------------------------------------|
| the existing definition is the engine's                      | `IllegalStateException`                                        |
| same signature: a variable                                   | the definition and its cell are kept; the value is set to the new initial value; handles stay valid |
| same signature: a constant (same value)                      | nothing changes                                                |
| same signature: a function                                   | its call site is retargeted to the new implementation; running and future calls of every unit use it from the next call |
| another signature, and an installed or installing module depends on it | `IllegalStateException` naming the modules; nothing changes |
| another signature, no module depends on it                  | the old definition is **retired** (its `GlobalVariable` handles refuse every use, snippets that used it are relinked, 5.10) and the new one takes the path |
| the path conflicts with a namespace                          | `IllegalStateException`                                        |
| *(M6)* a module published the path, replaced it, or is installing and publishes it, or the definition would make it a namespace | `IllegalStateException`: a module owns it (5.8) |

So installed module code never sees a definition change type, and a compatible redefinition invalidates nothing. An
`f32` constant's value compares by `Float.floatToIntBits` (`Float.equals`), so every NaN is one value and `-0.0`
differs from `0.0`. Snippets never block a redefinition; they are compiled again at their next use instead.

*(M4)* A host function's signature includes its implementation's JVM type, which names the record class through which
each struct crosses, and a struct global variable's signature its record class (`VariableSignature(type, readOnly,
record)`), so redefining either with another record mapped to the same struct is another signature and follows the
table. The messages of a rejected redefinition show the record classes, as `fn() -> vec3 (com.example.Position)` for a
function and `vec3 (record com.example.Position)` for a variable. A struct global (5.16) is defined in three phases, so
that a failure leaves the old definition as it was: the checks (the engine's definitions, the old definition's
dependants, the path), then the new cells, the new bridge unit and the initial value written through its `set$host`,
where an exception of the record's code propagates unchanged, and last the installation of the new entry and the
retirement of the old one. A redefinition with the same signature keeps the definition, its cells, its bridge unit and
its handles, and sets the new value through `set$host`. A record's accessors are host code and may themselves define
the same path while `set$host` writes the value: once the value is written, the path must still have the definition it
had (none for a first definition), not retired, and the checks are run again; otherwise the definition throws
`IllegalStateException` and installs nothing, so the definition the record's code made stays whole. Engine struct types
are engine definitions (`StructSignature`), never redefined.

The VM keeps its global definitions in **definition order**: a new path is added at the end, a compatible redefinition
keeps the definition's place, and a retiring redefinition removes the old definition and adds the new one at the end.
That is the order snapshots and inspection (5.18.1) see; no hash order is visible. The save format writes host variables
sorted by path instead (5.13.3), so that a save does not depend on the order the host defined them in.

*(M7)* Replacing a definition together with its dependants, recompiled and installed in the same step, is hot reload
with state carried over (5.13.10), for module-owned definitions: `installReload` replaces modules with the importers
that use what changed, atomically. For **host** definitions this rule stays: a host that must change the signature of
one that modules use saves the VM, creates a new VM with the new definition, and restores the save into it.
