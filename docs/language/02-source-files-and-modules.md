## 2. Source files and modules *(M0, M1; module variables M2, modules M6)*

A script source is UTF-8 text. By convention script files use the extension `.script`. Each source is compiled as one
**module**; the host gives the module its name when it loads the source (the file name has no meaning to the
language). A module body is a sequence of declarations and statements:

```
module-body = { declaration | statement } ;
```

Top-level statements form the module's **initialiser**. It runs once, in source order, when the module is first
installed into a VM, interleaved with the initialisers of top-level variables. Declarations (functions, types) are
visible throughout the module regardless of order. Top-level variables and constants are visible in every function,
and in top-level code (top-level statements and the initialisers of top-level variables and constants) only after
their declaration: using one earlier is a compile error (`'limit' is used before its declaration`).

*(M1, M2)* A module body holds functions (5.3), constants (5.2), module variables (5.1), *(M4)* structs and sum types
(5.4, 5.5), and statements:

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

*(M2)* Installation is all or nothing. If the initialiser traps, the module is not installed: its variables are
dropped, its functions were never callable, and the host can load it again, with fresh variables. What the
initialiser did to state outside the module, such as assigning a global variable (11.1) or calling a host function,
is not undone.

The initialiser runs **only on first installation**. When a module is hot-reloaded (M7) or its state is restored from
a save (M7), top-level statements do not run again; only the initialisers of module variables that did not exist
before are evaluated, each on its own ([design 5.13](../design/05-13-serialization-and-hot-reload.md)). Effects that must happen on every load belong in an exported
function the host calls.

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

A call on a path that never runs (inside `if false { ... }`) still counts. When functions become values (M6), taking
a function as a value counts as calling it. Imported modules are always fully initialised first (11.3), so only the
module's own variables matter.
