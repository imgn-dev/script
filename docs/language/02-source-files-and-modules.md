## 2. Source files and modules *(M0, M1; module variables M2, modules M6, restore and reload M7)*

A script source is UTF-8 text. By convention script files use the extension `.script`. Each source is compiled as one
**module**, whose name the host gives when it loads the source. A module's name is one or more **segments** separated
by `.`, each an identifier that is neither a keyword nor `_`: `combat`, `monsters.skeleton`. It is the name other
modules import it by (11.3), and the name the host and the VM use for it everywhere: calls, traps, saves, reloads.

The folder hierarchy of the scripts is the module hierarchy: by default a source's module is named after the source's
path, each folder a segment and the file name without its `.script` extension the last one, so the script
`monsters/skeleton.script` is the module `monsters.skeleton`, and `items/skeleton.script` another module,
`items.skeleton`. Both `/` and `\` separate segments, so a path names the same module on every platform. A path whose
segment is not an identifier, or is a keyword (`my-monsters/skeleton.script`), names no module, and neither does an
empty or absolute path, nor one with an empty, `.` or `..` segment (`./skeleton.script`): the host must then give the
module's name itself, as it does for sources named by absolute paths, URLs or database keys
([design 2](../design/02-public-api.md)). Folders are only names: a module of a folder sees no other module of it
without an import, and a folder is not itself a module unless a script of its name sits beside it (`monsters.script`
is the module `monsters`). A module body is a sequence of imports, then declarations and statements:

```
module-body = { import-declaration } , { top-level-item } ;
```

Top-level statements form the module's **initialiser**. It runs once, in source order, when the module is first
installed into a VM, interleaved with the initialisers of top-level variables. Declarations (functions, types) are
visible throughout the module regardless of order. Top-level variables and constants are visible in every function,
and in top-level code (top-level statements and the initialisers of top-level variables and constants) only after
their declaration: using one earlier is a compile error (`'limit' is used before its declaration`).

*(M1, M2)* A module body holds functions (5.3), constants (5.2), module variables (5.1), *(M4)* structs and sum types
(5.4, 5.5), *(M6)* imports (11.3) and event handlers (12), and statements:

```
const rounds = 3;
var total = 0;

fn square(x: i32) -> i32 {
    return x * x;
}

for i in 0..rounds {
    total += square(i);
}
print(total);
```

*(M6)* A module's top-level names are private to it unless a declaration is marked `export`, which lets other modules
import it (11.3), or `export global`, which also publishes it into the global scope (11.1). Imports come before every
other item.

*(after M10)* **What an engine forbids.** An engine may forbid modules three things, each a compile error found in
the module's source alone, so on every path that compiles it ([design 2](../design/02-public-api.md)):

- module state, on an engine built with `moduleState(false)`: a top-level `var` is E0316, reported at `var`, and a
  `coroutine fn` E0317, at `coroutine` (13), exported or published or not, so that a module keeps no value that
  changes between calls and the host holds the whole state. A top-level `let` or `const`, and a `var` in a function,
  a block or a `for var` loop, are no module state;
- `global` declarations, on an engine built with `globalDeclarations(false)`: every `export global` is E0318, at
  `global`, so modules share what they define through exports and imports only (11.1);
- imports outside an import rule, on an engine built with `restrictImports` (11.3): E0319, at the imported module's
  name, and no other diagnostic for that import, even if no module of that name is installed.

An engine may also limit a definition of its own to the modules under given prefixes, with `restrictDeclaration`
(11.3): to any other module the definition does not exist.

*(M2)* Installation is all or nothing. If the initialiser traps, the module is not installed: its variables are
dropped, its functions were never callable, and the host can load it again, with fresh variables. What the
initialiser did to state outside the module, such as assigning a global variable (11.1) or calling a host function,
is not undone. *(M6)* What the initialiser gave away of the module does not survive it either:

- a function value of the module held elsewhere (stored into another module's variable, captured by another value,
  or held by Java as a callback, 10.11) stays a value, but calling it traps with `function unavailable` (15), at the
  line of the call;
- the collections and function values the module's variables held are released, so another module that was given one
  keeps its own copy and nothing else;
- the subscriptions the module made (12) are cancelled, and so is every subscription of another module whose handler
  is a function value of the failed module; a subscription whose handler is a lambda of another module that calls such
  a value stays, and traps with `function unavailable` at each raise;
- the global paths the module would have published (11.1) are free again, and its declared handlers were never
  registered.

The initialiser runs **only on first installation**. *(M7)* When the host restores a module's state from a save, or
hot-reloads a new version of an installed module, the top-level statements do not run again: each `let` and `var`
module variable keeps its saved or current value, even if its initialiser changed, and only the initialisers of the
variables that are new, or that the host's migration resets, run, each on its own, in declaration order. A module that
is new to the VM runs its whole initialiser, and so does, on a restore, a module whose state the save does not hold:
*(after M10)* the host may save the state of chosen modules only (`vm.save(Set)`), and a module it left out restores as
a module new to the save. Module variables are **state**; `const` declarations are **code**: after a
restore or a reload, a constant has the value the current code gives it. So a value meant to be tuned between versions
belongs in a `const`, and effects that must happen on every load belong in an exported function the host calls after
it ([design 5.13](../design/05-13-serialization-and-hot-reload.md)):

```
const RATE: i32 = 2;
let base: i32 = 10;
var count: i32 = 0;
print("loaded");
export fn tick() -> i32 {
    count += 1;
    return base + count * RATE;
}
```

After two calls of `tick()`, the host reloads this version:

```
const RATE: i32 = 3;
let base: i32 = 20;
var count: i32 = 0;
var bonus: i32 = 5;
print("loaded");
export fn tick() -> i32 {
    count += 1;
    return base + bonus + count * RATE;
}
```

The reload prints nothing: `base` stays 10 and `count` 2, `bonus` is new and initialised to 5, and `RATE` is now 3, so
the next `tick()` returns 10 + 5 + 3 × 3 = 24. A restore of a save of version 1 into version 2 does the same.

*(M10)* A restore or a reload keeps the module's suspended coroutines (13) too, since their frames are state: those of
a coroutine function the new version leaves as it was go on where they stopped, now calling the new version's code; the
host decides, once per edited coroutine function, whether its coroutines are cancelled or restarted with the arguments
they were started with (13.6).

*(M6)* **Loading order.** A module can import only modules already installed in its VM (11.3), so a host that loads
modules one at a time loads each after the modules it imports. A host that loads several sources at once uses
`vm.loadAll`, which orders them so that each comes after the ones it imports and installs them in that order,
stopping at the first initialiser that traps: the modules before it stay installed, and it and the ones after it are
not ([design 2](../design/02-public-api.md)). Imports form no cycle: a cycle in such a batch is a compile error (11.3).

**No read before initialisation** *(M2)*. A module variable may be used by a function declared anywhere, but the
initialiser must not reach a variable before its declaration has run. The compiler checks this conservatively over the
module's call graph: a top-level statement or variable initialiser that calls a function of the same module counts as
using (reading or assigning) every module variable that function uses, directly or through the functions it calls.
If one of those variables is declared later in the module, or is the one whose initialiser makes the call, the call
is a compile error:

```
fn total() -> i32 {
    return score * 2;
}

print(total());   // error: 'score' is used before its initialiser runs (through the call of 'total')
var score = 1;
```

A call on a path that never runs (inside `if false { ... }`) still counts. *(M6)* Since a function value may run at any
time, a function also uses every module variable used by the lambdas written in it, at any depth, and by every
function of the module it takes as a value (6.11); top-level code is such a body too, so taking a function as a value
there counts as calling it:

```
fn make() -> fn() -> List<i32> {
    return fn() => items;
}

let f = make();   // error: 'items' is used before its initialiser runs (through the call of 'make')
var items: List<i32> = [1];
```

Event handlers run after the initialiser has returned (12), so their bodies are not top-level code. Imported modules
are always fully initialised first (11.3), so only the module's own variables matter.

*(M7)* On a restore or a reload, only the initialisers of new or reset variables run (above), and the state the save
brought may hold function values and subscriptions of the module that run while they do: an initialiser that calls such
a value, or raises an event one of them handles, can reach a new variable before its initialiser ran. The compiler
cannot see that call, since it comes from the state, not the code, so the rule above holds at run time: any use of such
a variable before its initialiser ran, a read or an assignment, of any type, whatever the code does with the value, and
whether the call comes through a function value, an event, a Java callback or another module, fails the host's restore
or reload, with an error naming the variable used and the initialiser that was running, for example `the initialiser of
'game.wave' used 'game.bonus' before its initialiser ran`. No code ever sees the variable without its value. A failed
reload leaves the VM as it was; a failed restore leaves it unusable ([design
5.13.9](../design/05-13-serialization-and-hot-reload.md)). An event an initialiser raises reaches, on a restore, only
the subscriptions and handlers listed so far: those of the modules before it and the subscriptions its own initialisers
made; on a reload, every subscription the reload kept, and the declared handlers of the modules outside the reload and
of those it reloaded before.
