### 5.10 Snippets *(M2, M4, M5, M6, M9, after M10)*

A snippet ([language 11.2](../language/11-scopes-snippets-and-modules.md)) is compiled in the global scope against the
VM's definitions, with an expected result (`ExpectedResult`: a type, `()` for `void`, any, or a struct record), into a
unit of its own: a class `script.$snippet` with one public static method `$snippet` returning the result's JVM type,
defined in its own unit loader `script:<snippet>` and initialised when it is installed (5.3). *(M9)* A snippet may also
be compiled in an installed module's scope, seeing its private names, for the console (5.18.4): it reaches the
module's cells and private methods through the linkage kinds of imports and `ModuleMethod` (5.2), never through the
module's class. *(M6)* A snippet sees what modules publish into the global scope and no module's exports: published
functions are callable and are values, published variables readable, and `events.e.raise(...)` works. It depends on
each publication it uses as on a host definition, but by the publication's fingerprint (its signature's text and the
layouts it reaches, 5.8), so the engine's cache never gives a VM a snippet compiled against a different publication,
and gives it one compiled in another VM with the same module. A snippet owns no subscription (E0309 for `subscribe`),
and a lambda written in one must be inlined or direct (E0294), since a function value would keep alive the snippet's
class, which the cache evicts, and would have no stable identity.

*(M4)* A typed snippet whose expected type is the token of a record declared or mapped as a struct returns an instance
of that record: its expected result is `ExpectedResult.AsRecord(struct, record)`, so the record class is part of the
`SnippetKey` and of the snippet method's type, and two records of one struct are two cache entries returning two
classes. An untyped snippet (`vm.evaluate`) whose value is a struct with a primary record returns that record, the
binder recording it as the snippet's result record; a snippet whose value is any other compound value is E0279. The
lowering builds the record from the value's scalars as the block's value, so `$snippet` returns it, and a
constructor's trap reports the line of the snippet's value (5.16). *(M9)* The snippet's value gets a line number of its
own, as a statement does, so a debugger stops at it by its line (5.3). Snippets cannot declare types (E0110): they
use built-in and engine struct types.

*(M5)* Snippets use collections freely, under the rules of functions (4.3): literals, locals, members, loops, and the
engine's host arrays, which they see as every module does (`vm.snippet("particles.length > 0", ...)`) and whose
elements they may write. A snippet's value never holds a collection, since none crosses to the host: E0279 (`a value
of type 'List<i32>' cannot be returned to the host`), for a collection and for a compound value holding one alike. A
host array is an engine definition, so it is never a dependency of a snippet and never retires one.

**Caches.** Two caches, both keyed by the snippet's text and expected result (`SnippetKey`), both evicting the least
recently used entry beyond the engine's `snippetCacheCapacity` (default 1024). *(M9)* The key also names the module
of a snippet compiled in a module's scope; such a snippet is in the VM cache only, valid while the installation it was
compiled against is the module's, and purged as soon as that installation ends (5.18.4). A console line's expected
result, `ExpectedResult.CONSOLE`, keeps a value of any type in a hidden variable instead of returning it, and is a
key of its own:

- **Engine: compiled snippets** (`EngineSnippetCache`, thread-safe, shared by every VM of the engine and by
  `Engine.compileSnippet`). An entry holds only what compilation produced: class bytes, linkage list, dependencies
  with their signatures, warnings. A lookup for a VM returns a variant whose dependency signatures all equal that VM's
  current ones; since different VMs may give a name different types, a key keeps up to four variants, the oldest
  replaced first.
- **VM: installed snippets** (`VmSnippetCache`, per VM): the installed unit, its method handle, and the definition
  record of each of its dependencies (constants and the VM's other definitions alike) when it was installed. An entry
  is valid only while each of those records is still the current definition of its path: validity is decided by
  **identity**, not signature, since a variable redefined from `i32` to `f32` and back has a new cell that a snippet
  linked to the old one must not use.

`vm.snippet(text, ...)` and `vm.evaluate(text)` look in the VM cache, then in the engine cache (installing the
bytes), and compile only when both miss; a snippet that fails to compile is not cached, so its errors are reported
each time. An installed snippet keeps the boxed host entry `evaluate` calls once it has built it, so evaluating a
cached text is a lookup and one interface call. *(M9)* The VM cache keys an untyped snippet outside any module by its
text alone and every other snippet by its `SnippetKey`, in its one map: `evaluate` finds a cached text without
building a key, and both kinds share one capacity and one least-recently-used order.

**Handles.** A handle from `vm.snippet` is a proxy over a host entry (5.6) around a **snippet slot** (`SnippetSlot`):
a `MutableCallSite` whose target is the installed snippet's method guarded by the VM's **redefinition switch point**.
The VM holds one `SwitchPoint`; every retiring redefinition (5.9) invalidates it and replaces it with a new one, and
nothing else does. While it is valid, a call goes straight to the method: the JIT treats a valid switch point as a
constant. After an invalidation, the next call takes the fallback, which **relinks** the slot: to the same method under
the new switch point if none of the snippet's definitions was retired, otherwise to a current version of the snippet
from the VM cache, the engine cache or a new compilation. A compilation that fails throws the `CompilationException`
from the call and leaves the slot as it was, so the next call tries again. So a handle stays usable for the life of
the VM, and **a call of a handle may compile**; a host that calls handles deep in a recursion precompiles with
`engine.compileSnippet` after changing definitions, so that relinking only installs. *(after M10)* The proxy is
prepared as it is made (5.20.4), and `Vm.prepare()` relinks now every live slot whose switch point was invalidated
(the VM keeps its slots weakly): to the same method, a cached snippet or a new compilation, leaving one that no longer
compiles to throw at its next call; `HostWarmUp` calls a guard of each erased result type past the 30 calls after
which the JDK replaces its counting form, so that a handle's 31st call generates nothing either. A `SwitchPoint` was
rejected for
transactions (5.6) because a transaction would invalidate it at every use; retiring redefinitions are rare host
events, so deoptimising snippet code then costs nothing that matters, and the common path pays nothing.

**Unloading.** An installed snippet is reachable only from the VM cache and the slots of the handles that target it,
and slots relink away from invalidated snippets. When the VM cache evicts it and no handle targets it, its loader,
class and linkage table are collected: evaluating thousands of distinct one-off conditions keeps at most
`snippetCacheCapacity` snippet classes alive, plus those the host still holds handles to. The bridge units of struct
global variables unload the same way once their definition is retired (5.3).

**Cold cost.** Milestone 2 measured a new dialogue condition at about 80 µs (median) to compile, define and run once
the JIT has compiled the compiler, and about 1 ms for the first one in a fresh JVM; a cached handle costs 0.7 ns more
than the same condition in Java (milestone 2 benchmarks). *(M6)* `vm.evaluate` of a cached text measures about 2 ns
slower than in M5 (29.2 against 26.1 ns; about 2 ns of the difference remain when both are measured in one session),
although its code path is unchanged: the JIT no longer removes the cache key's 24-byte allocation in any fork, which
points to inlining around the larger classes the path reaches; a cached handle costs what it did (milestone 6
benchmarks). *(M9)* The limits of milestone 9 design 8 hold, so there is no direct evaluator: a snippet compiled
before installs and runs once in 76 µs in a warm VM (median 64 µs; limit 100 µs), a cold snippet takes 113 µs there
(median 98 µs; limit 500 µs), and the first snippet of a fresh JVM 1.15 ms (median 1.05 ms; limit 5 ms), of which
its installation and first call 0.75 ms. A cached `vm.evaluate` takes 26 ns and allocates nothing, a cached handle
4.9 ns (milestone 9 benchmarks).
