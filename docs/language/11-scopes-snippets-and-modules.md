## 11. Scopes, snippets and modules *(M2; modules and publishing M6; reload M7; console and timing M9)*

### 11.1 The global scope *(M2; timing M9)*

Each VM has one **global scope**: the definitions the host makes from Java, which every module and snippet of the VM
sees. There are four kinds, *(M5)* host arrays, and *(M6)* the definitions modules publish (below):

| Definition            | Defined with                                  | Scripts can                                      |
|-----------------------|-----------------------------------------------|--------------------------------------------------|
| variable              | `vm.defineVariable`                           | read and assign it                               |
| read-only variable    | `vm.defineReadOnlyVariable`                   | read it (the host sets it, every frame if it likes) |
| constant              | `vm.defineConstant`, `Engine.Builder`         | use its value, as a `const` of their own         |
| host function         | `vm.defineFunction`, `Engine.Builder`         | call it                                          |
| *(M5)* host array     | `Engine.Builder.declareHostArray`             | read and write its elements, not assign it (9.7) |

Definitions made on the engine are shared by every VM of the engine, and a VM cannot redefine them. *(M3)* The Java
classes the engine declares (10.1) are engine definitions too, each at the one-segment path of its script name, *(M4)*
and so are its struct types (10.9): no other definition can take that path or extend it (`Monster.x`).

The types of constants are `i32`, `i64`, `f32`, `bool` and `string`. Variables may also have a declared Java class type,
its nullable form, or `string?` *(M3)*, or *(M4)* the type of a record declared or mapped as a struct (10.9), which
scripts see as that struct; a variable of a nullable type may hold `null`, the others never do. *(M5)* No global
variable has a collection type: the host shares bulk data through host arrays (10.10), and module variables published
into the global scope are not host variables (below). The parameter and return types of host functions are `i32`, `i64`,
`f32`, `bool`, `string`, *(M3)* declared Java classes and *(M4)* records declared or mapped as structs, all non-null: a
Java method type says nothing about `null`, so a host function never takes or returns a nullable value, and its records
are plain structs, never `Option`s. A host function may also take a collection of those types: an `Array<T>`, declared
as a Java array (`int[]`, `String[]`, `MonsterDef[]`, `int[][]`), or a `List<T>`, declared as a `java.util.List` by
the method of a host interface; it receives a copy of the script's collection for each call (10.13), and never returns
a collection.

**Paths and namespaces.** A definition's name is a **path**: one or more identifiers separated by `.`, such as `gold`,
`character.current.MOD` or `dice.roll`. No segment may be a keyword or `_`, and the first may not be a predeclared name
(3.2), so `math.foo` cannot extend the built-in namespace. Every proper prefix of a defined path (`character`,
`character.current`) is a **namespace**: a name that has members but no value. A path is either a definition or a
namespace, never both. Scripts reach a definition through member access, segment by segment:

```
if character.current.MOD > 2 {
    questFlags.villageFound = true;
}
```

A namespace used as a value or assigned is a compile error (`'character' is a namespace, not a value`), and so is an
unknown member, named with the namespace's path (`'character.current' has no member 'level'`); a first segment that
names nothing is an unknown name. Namespaces cannot be passed or stored.

**Name lookup.** A name is looked up in the local scopes, from the innermost out, then among the module's own top-level
names (functions, types, constants, module variables), then *(M6)* among its imported names (11.3), then in the global
scope. So a local, a module's own top-level name or an imported name hides a global of the same name, silently, since
globals may be defined after the module was written; a module variable hides it even in top-level code before its declaration,
where using the name is an error (section 2). Predeclared names (3.2) cannot be defined anywhere, so no definition
hides them. A snippet (11.2) has no module scope: it sees its own locals, then the global scope.

**Variables.** A global variable is read and assigned like a module variable, with its path as the place
(`character.current.gold += 5;`). Assigning a read-only one is a compile error (`cannot assign to
'character.current.level' because it is read-only`). A global variable's value is VM state: every module and snippet
sees the same variable, and a value one assigns is what the next one reads.

*(M4)* **Variables of struct types.** The host defines one with the type of a record declared or mapped as a struct
(`vm.defineVariable("world.spawn", ScriptType.of(Position.class), new Position(1, 2, 3))`), and reads and writes it
as a record of that class. Scripts see its struct: they read it whole or field by field, and assign it whole or, when
it is not read-only, field by field at any depth. The fields of a read-only one are read-only too (`cannot assign to
'world.spawn.x' because it is read-only`).

```
world.spawn.y = 7.5;                    // world.spawn: vec3, through the record Position
world.spawn += vec3(1.0, 0.0, 0.0);
let copy = world.spawn;
```

*(M5)* **Host arrays.** A host array declared on the engine (10.10) is an `Array<T>` of every VM of the engine, at its
path, which no VM can define again. Scripts read and write its elements in place (`particles[i].alive = false;`, `for
var p in particles { ... }`), with the host's own writes seen as they happen, but cannot assign it, and an `Array`
has no method that changes its length (9.7).

**Constants.** Each use of a global constant compiles to its value, as for a script's `const`, so it may appear in a
constant expression (5.2) and costs nothing at run time. An `f32` constant is compared by its bits (every NaN is one
value, and `-0.0` differs from `0.0`) when the host redefines it.

**Host functions.** A host function is called like a script function: one argument assignable to the parameter's type
per parameter (4.4), evaluated left to right, and a function without a return type is used as a statement. It is not a
value (`let f = dice.roll;` is a compile error; wrap it in a lambda, 6.11), and a call of it is not a constant
expression. *(M6)* A parameter whose type is a declared functional interface takes a script function (10.11). A host
function may call back into the VM, for example to call a script function; a trap in that nested call passes through the
host function unchanged. An exception it throws traps with `java exception` at the line of the script call, the trap's
message naming the exception, or, for a `HostFunctionException`, the host's way to report a problem of the script, or an
exception of a type the host names for that (15), being its message alone; and a `null` it returns for a `string` or a Java class traps with `java returned null` there, so no
`null` reaches script code (section 15). *(M4)* A struct argument goes to the host function as a new record, and a
record it returns is read into a struct, as for a Java method (10.9); a `null` record it returns traps with `java
returned null`, and an exception thrown by a record's constructor or accessor traps with `java exception`, at the line
of the call.

**Redefinition.** The host may define a path again while scripts run. With the same kind and signature (a variable's
type and read-only flag, a constant's type and value, a function's parameter and return types; *(M4)* for a struct
type, the record class that the host uses for it is part of the type), the definition is
kept: a variable gets the new value, and a function's calls, from code installed before or after, go to the new
implementation from the next call. Any other redefinition is rejected while an installed module uses the path, so
installed code never sees a definition change type. When no module uses it, the old definition is retired and the
new one replaces it; snippets that used it are compiled again at their next evaluation (11.2).

*(M6)* **Publishing.** A module publishes a declaration into the global scope with `export global`, at the
one-segment path of its name. It is exported too (11.3):

```
export global fn spawnWave(size: i32) { ... }
export global const MAX_WAVE = 12;
export global var waveNumber = 0;
export global struct Wave { size: i32, delay: f32 }
```

| Published        | Other modules and snippets                         | The host                                   |
|------------------|----------------------------------------------------|--------------------------------------------|
| a function       | call it, take it as a value (6.11)                 | calls it as an exported function           |
| a constant       | use its value                                      | —                                          |
| a variable       | read it; never assign it or change it in place     | reads it with `vm.variable(path)` (a)      |
| a struct or enum | name, construct and match it, as an imported type  | —                                          |

(a) When its type is one a host variable can have (`i32`, `i64`, `f32`, `bool`, `string` and the declared classes,
nullable or not); setting it throws `IllegalStateException`, and `vm.variable` refuses other types.

*(after M10)* An engine built with `globalDeclarations(false)` refuses every `export global`, whatever it declares: it
is a compile error at `global` (`'spawnWave' cannot be published: this engine refuses 'global' declarations; export it
and import its module instead`), so the module publishes nothing, and modules share what they define through exports
and imports only (11.3). The engine's and the host's definitions stay in the global scope.

**Owners.** Every global path has one **owner**: the engine, the host, or the module that published it, and only its
owner defines, redefines or assigns it. Another module assigning a published variable is a compile error (`cannot
assign to 'waveNumber' because it belongs to module 'waves'`), and so is publishing a path that is already defined or
is a namespace (`'spawnWave' is already defined in the global scope by module 'waves'; a module cannot replace
another's definition unless the host permits it`, `... by the host`, `... by the engine`, `'character' is a namespace
in the global scope`). The host cannot define a path a module owns, or one that would make it a namespace
(`IllegalStateException`). `vm.definingModule(path)` names the module that owns a path, and is empty for the host's
and the engine's definitions. *(M9)* An engine built with timing measures the time, steps and bytes each module
and each entry point used (design 5.18.3): the module whose code was entered last is charged, including what it calls.

A module's publications become visible when its initialiser returns, to modules and snippets compiled after that,
which use them without importing the module; the module's own code uses them as its own names. A module whose
installation fails publishes nothing (section 2). Among sources loaded together with `vm.loadAll` (11.3), a source
sees another's publications only if it imports that source, directly or through others of the batch, so that the
result never depends on the order of the list (`'spawnWave' is published by module 'waves' of this batch; import
'waves' to use it`).

**Replacement.** A module replaces a function another definer owns only with the host's permission,
`vm.permitReplacement(path, moduleName)`, given before the module is compiled, for a function the host defined in this
VM or a module published (never an engine definition). The permitted module publishes `export global fn` at that path;
its function has the same type as the one it replaces (`'roll' can be replaced only by a function of type 'fn(i32) ->
i32'`), and, for a host function, takes and returns only types a host function can (`i32`, `i64`, `f32`, `bool`,
`string`, declared classes and structs with a primary record). When its initialiser returns, the module owns the path,
and every call through it, from code compiled before or after, and every value taken through it (6.11) runs the new
function. The previous owner's own code still calls its function by name. Only functions can be replaced: other modules'
code depends on the types and state of variables and types. A path the host defined is not a value, even after a module
replaced it. The host can never define a path again once a module owns it.

### 11.2 Snippets *(M2, console M9)*

A **snippet** is a piece of script text the host evaluates against a VM, such as a dialogue condition or a line typed
into a console. Its text is the contents of a block: statements, then an optional trailing expression.

```
snippet = { statement } , [ expression ] ;
```

```
roll("1d20") + character.current.MOD >= 12
```

A snippet is compiled in the global scope (11.1): it sees the global definitions, the predeclared names (`print`,
`math`, `random`...) and its own locals, but no module's top-level names (*(M9)* unless it is compiled in a module's
scope, below). Its `let`, `var` and `const` declare locals of the snippet, which end with it. Every rule of a block
applies unchanged: `fn` is a compile error, and so are *(M4)* `struct` and `enum` (a snippet uses the engine's struct
types and the vector types), `return` (a snippet is not a function) and `break` or `continue` outside a loop.

As in a block, every statement of a snippet ends with `;`, the last one included; only the trailing expression goes
without. An assignment is a statement, not an expression, so a console line that only adds gold needs its `;`:

```
gold += 100;    // a snippet without a value
gold += 100     // error: expected ';', found end of file
```

**Result.** The host states the type of result it expects:

- a type: `i32`, `i64`, `f32`, `bool` or `string`, *(M3)* a declared Java class or the nullable form of one or of
  `string`, or *(M4)* a record declared or mapped as a struct (10.9), whose struct the snippet produces and which the
  host receives as a new instance of that record class. The snippet must end with a trailing expression of a type
  assignable to it (4.4), which gives its result. Another type is a compile error at the trailing expression (`the
  snippet must produce a value of type 'bool' but produces 'i32'`), and a snippet without a trailing expression, or
  whose trailing expression has no value (a call of `print`), is one at the end of its text (`... but produces no
  value`).
- no value (`void`): the snippet is a block used as a statement, so its trailing expression must be a call, a block,
  an `if` or *(M4)* a `match`, and its value is discarded (6.6, 7).
- no stated type: a trailing expression with a value gives the result, whatever its type; otherwise, and for a trailing
  `if` without `else`, the snippet has no value. A value that is `null` alone has no type to give, and is E0254, as for
  a variable without a type. *(M4)* A struct with a primary record (10.9) is returned as a new instance of that record;
  any other struct or sum type, an `Option` or a `Result` is a compile error at the trailing expression (`a value of
  type 'Option<i32>' cannot be returned to the host`). *(M5)* So is a collection, or a value holding one. A console
  evaluates `gold += 100; gold` this way.

*(M5)* A snippet uses collections as a function body does: literals, locals, members, loops, host arrays, whose
elements it may write. Only its result cannot be one.

*(M6)* A snippet sees what modules publish into the global scope (11.1), and no module's exports: `import` in a
snippet is a compile error (`imports must come before every other item of a module`). In a snippet:

- the functions modules publish are values, and `events.x.raise(...)` raises an event (12);
- `events.x.subscribe(...)` is a compile error (`'subscribe' can only be called in a module's code`), since a
  subscription is owned by a module, and `on` is too (`event handlers can only be declared at the top level of a
  module`);
- a lambda must be called where it is written, bound to a `let` that is only called, or passed to a collection member
  (6.11): any other lambda is a compile error (`a lambda written in a snippet must be called or passed to a collection
  member where it is written`), since a function value would keep the snippet's code alive after the engine's snippet
  cache drops it, and would have no stable identity to save.

A snippet compiled against a module's publications is compiled again when it is evaluated on a VM whose publications
of those paths differ, in their signatures or in the layouts of the types they reach, as for a host definition; one
compiled on another VM where the same module is installed runs as it is.

A snippet is evaluated as often as the host likes; it is compiled against the VM's definitions as they are when it is
first evaluated. After the host retires a definition it uses (11.1), its next evaluation compiles it again, so a
snippet always means what its text means against the current definitions, and fails to compile once a name it uses is
gone or changed type. Diagnostics of a snippet give lines and columns within its text. In a trap's stack trace, the
frame of a snippet names `<snippet>` as its module and function.

**Console** *(M9)*. A console shows a snippet's value whatever its type: the host's console call takes a snippet with
no stated type, and returns the static type of its trailing expression with the value's inspection text (`List<i32>`
and `[1, 2, 3]`), or `()` for both when it has no value. Collections, structs, sum values, `Option`s and `Result`s are
shown, not refused; `null` alone is still E0254. A large value's text is shortened as inspection shortens it:
at most 100 entries of a collection, 1,000 entries in all and 10,000 characters, past which it ends with `…`.

**A module's scope** *(M9)*. A snippet may be compiled in the scope of an installed module, for a console or a typed
evaluation. It then sees what a function body of the module sees (11.3): the module's private and exported names, its
imports, then the global scope. It may read and assign the module's `var` variables (assigning a `let` is E0216, as in
the module), call its private functions, methods and operators, construct and match its types and use its functions as
values. Every other rule of a snippet holds: it declares no function or type, cannot subscribe, and its lambdas are
called where they are written or passed to a collection member. It runs as the module's code, under the module's
limits, and its traps in the module's functions are the module's faults. A trap in its own code is no module's
fault, except a budget trap, which counts against the module whose budget it spent: a mistake typed in a console
does not bring the module closer to being disabled. In a disabled module, it runs and reaches the
module's variables, and every call of the module's functions, methods and operators traps `module disabled` (15).

```
// in the scope of the module `combat`
hits += 1;
damage(Enemy { hp: 3 }) + enemies.length
```


### 11.3 Modules and imports *(M6, M7, M9; module paths after M10)*

```
import-declaration = "import" , module-path , [ "as" , identifier ] , ";"
                   | "from" , module-path , "import" , identifier , { "," , identifier } , ";" ;
module-path        = identifier , { "." , identifier } ;
named-type         = identifier , [ "." , identifier ] , [ type-arguments ] ;
```

A module's top-level names are private unless exported (5.3). Its exports are its interface, to the other modules as to
the host, which reads its exported constants and variables, calls its exported functions and lists its exports with
their locations (10.13). Another module reaches what a module exports by importing it, by its whole name (section 2),
segments and all:

```
import combat;
import inventory as inv;
import monsters.skeleton;
from combat import applyDamage, Damage;
from monsters.skeleton import Skeleton;

fn onTick() {
    let d = Damage { amount: 3, source: "trap" };
    applyDamage(d);
    combat.log("tick");                // a qualified name
    let slot: inv.Slot = inv.first();  // a qualified type
    let s: Skeleton = skeleton.spawn(); // the module monsters.skeleton, through its last segment
}
```

- `import m;` binds the last segment of the module's name to the module: `import combat;` binds `combat`, and `import
  monsters.skeleton;` binds `skeleton` to the module `monsters.skeleton`. `import m as n;` binds `n` instead. `from m
  import a, b;` binds `a` and `b` to `m`'s exports of those names: functions, types, constants or variables.
- Through the name an import binds, a module's exports are members: `combat.applyDamage(d)`, `combat.Damage { ... }`,
  `combat.Outcome.Hit { damage: 1 }`, `combat.lastHit`, `skeleton.spawn()`, and in types `combat.Damage` and
  `skeleton.Skeleton`. A module is not a value (`'combat' is a module, not a value`).
- The module path of an import is a module's whole name (section 2), never a part of it: a folder is no module, so
  `from monsters import skeleton;` imports the module `monsters` (`no module named 'monsters' is installed` if there is
  none), not the module `monsters.skeleton`. A module's name appears in code only in imports: without one,
  `monsters.skeleton.spawn()` is an unknown name `monsters`, as `combat.log("tick")` is an unknown name `combat`.
- Every import comes before the module's other items: an import after a declaration or a statement, in a block or in a
  snippet is a compile error (`imports must come before every other item of a module`).
- Importing or reaching a name a module does not export, because it does not exist or is private, is one compile
  error for both (`module 'combat' exports no 'roll'`), so a module's private names cannot be probed.
- An imported name that is also one of the module's own top-level names, or that two imports bind (`import combat;`
  and `from ui import combat;`, or `import monsters.skeleton;` and `import items.skeleton;`), is a compile error (`'x'
  is imported from module 'b' and already defined in this module by the import from module 'a'`), and so is importing
  the same name twice: `import items.skeleton as key;` binds another name. An import cannot bind a predeclared name
  (3.2). Locals may hide imported names, as they hide the module's own names, and an imported name hides a global name
  of the same name (11.1).

*(after M10)* **Import rules.** An engine may restrict what modules import, by prefixes of module names
(`Engine.Builder.restrictImports(modulePrefix, importablePrefixes...)`): the modules a prefix covers may import only
the modules that one of its importable prefixes covers. A prefix is a module name, whole segments, written with or
without a final `.`: `generation` covers the module `generation` and every module whose name continues it with `.`
(`generation.zones.cave`), never `generations`. A module follows the rule of the longest prefix that covers it, and
only that one, so a rule for `generation.debug` replaces the rule of `generation` for its modules; a module that no
rule covers imports freely, and a rule does not let its own modules import each other unless it lists its prefix. An
import outside the rule is a compile error at the imported module's name, whatever its form (`module
'generation.zones' may not import 'combat': this engine lets the modules of 'generation' import only the modules of
'generation' and 'balance'`), on every path that compiles a module: a load, a batch, a reload, an editor's analysis.
It is the only diagnostic of a refused import: one of a module that is not installed is not also reported as such.

*(after M10)* **Declaration rules.** An engine may limit a global definition of its own, and every definition under it
if it is a namespace, to the modules under given prefixes (`Engine.Builder.restrictDeclaration(path,
modulePrefixes...)`), the prefixes covering modules as an import rule's do. To any other module, nothing is defined
at the path: a use of it is an unknown name (`unknown name 'world'`) or type (`unknown type 'WorldRandom'`), on
every path that compiles the module, and an editor neither completes nor resolves it there. The module may declare a
name of its own that the rule hides from it, but not publish one with `export global` (E0306). A rule hides a name,
not a type: a value of a hidden class or struct that reaches the module through a function it sees or another
module's export keeps its type and its members, but the module cannot write the type's name. A snippet outside any
module sees every definition; a snippet in a module's scope sees what that module sees. Events, in their own
namespace (12), are not limited.

**What importers can do** with each kind of export is in 5.3's table. Exported variables are read-only to importers:
they read the value as it is at each read, and only the owning module assigns it or changes it in place (5.1).
Importers call the methods and operators of exported types as the owning module does. A function value of another
module runs that module's code with that module's state, as a call of its exported function would. A trap in another
module's function names that module, and its stack shows the caller's frame below the callee's.

**Isolation.** A module sees another's names only through its imports, and the global scope only what modules publish
there (11.1). Two modules may declare the same names: each has its own private variables, and a struct of one module
is a different type from a struct of the same name in another (4.2). A module's private functions, variables and types
are unreachable from other modules, except through what that module hands out: a value of a private function it
returns, or the values of its exported functions and variables.

**Installed modules only.** An import names a module installed in the VM the module is compiled against (`no module
named 'combat' is installed`); a module that imports itself is a compile error (`module 'a' imports itself`). So when
modules are loaded one at a time, each module's imports are installed and initialised before it, and the load order is
the host's. A module compiled against one VM can be installed in another of the same engine, or after the modules it
imports were replaced by others: installing it checks that every export it uses, and every type that crosses between
them at any depth, is the same as when it was compiled, and otherwise installs nothing and throws
`DefinitionsChangedException` naming the first difference (`type 'a.Damage' changed since the module was compiled:
'field amount: i32' became 'field amount: f32'`). A type's methods that the importer does not call may change freely.
A module stays installed for the life of the VM: it is never removed.

*(M7)* **Reloading modules.** A host replaces installed modules by new versions of their sources, with new modules if it
wants, in one atomic step (`vm.reload(sources)`; [design 5.13.10](../design/05-13-serialization-and-hot-reload.md)).
Each reloaded module keeps its name and its position among the VM's modules, which orders event handlers (12.5); its
variables keep their values (2); and the next calls run the new code, whether they come through other modules' imports,
snippets, the host's handles or function values (6.11). A module outside the reload that uses a definition the reload
changes (a function's signature, a variable's type or `let` or `var`, the layout of a type it reaches) refuses the
reload, unless it is reloaded with it (`module 'ui' uses 'combat.Damage', whose layout changed in the reload; reload
'ui' with it`), so no compiled code ever sees a definition change under it. A new version that imports, directly or not,
an installed module outside the reload that imports the module being replaced is a compile error, since the two would
import each other (E0304). If a reload fails (a compile error, a refusal, a mismatch between the state and the new code
that the host does not resolve, or a trap in an initialiser it runs), the VM goes on running the old code on its old
state; only what the new initialisers did outside it, through host functions, events and Java, stays. A restore installs
the modules of a save in their saved order, and modules new to the save after them. A module is known by its name
alone, so a script moved to another folder is another module: a reload installs it beside the old one, and a restore
of a save made before the move finds the old module missing, which the host resolves by giving its state to the new
name or dropping it ([design 5.13.9](../design/05-13-serialization-and-hot-reload.md)). *(M9)* In an engine built
with timing, a reloaded module keeps its figures (11.1).

**Loading together.** A host that ships sources together loads them with `vm.loadAll` (or compiles them with
`engine.compileAll` and installs the result in order), typically every script of a folder (`Source.allIn`), and
compiles each against the ones before it. Imports form no cycle: sources that import each other are a compile error on
each import of the cycle (`modules 'a' and 'b' import each other: a imports b, b imports a; move what both need into
another module`), named from its module whose name sorts first, and nothing is compiled. If a source has compile
errors, none of the batch is installed, and the diagnostics of every source are reported together, but for the
sources that import a failing one, which are not compiled.
`loadAll` installs the modules in that order and stops at the first initialiser that traps (section 2).

The **installation order** of a batch is fixed by the modules' names and imports, never by the order of the list:
each module comes after the modules of the batch it imports, and the next module is always, among those whose imports
of the batch are all placed, the one whose name sorts first. Names sort segment by segment from the first, each
segment by the UTF-16 code units of its text (digits before capital letters, capital letters before `_`, `_` before
small letters), and a name before every longer name it is a prefix of: `a` before `a.b`, `a.b` before `a.c`, and `a.b`
before `ab`, since its first segment `a` sorts before `ab`. So `monsters`, `monsters.goblin`, `monsters.skeleton` and
`monstersAll` load in that order, unless an import says otherwise: if `a` imports `z`, the order of `a`, `m` and `z` is
`m`, `z`, `a`, `m` being free first. Since event handlers run in installation order (12.5), the same scripts give the
same handlers in the same order, and so the same simulation, on every machine and however the host lists them. A
reload orders its batch the same way, and its new modules come after the installed ones in that order.
