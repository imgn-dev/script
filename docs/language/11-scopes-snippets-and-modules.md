## 11. Scopes, snippets and modules *(M2; modules M6)*

### 11.1 The global scope *(M2)*

Each VM has one **global scope**: the definitions the host makes from Java, which every module and snippet of the VM
sees. There are four kinds, and *(M5)* host arrays:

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

The types of constants are `i32`, `f32`, `bool` and `string`. Variables may also have a declared Java class type, its
nullable form, or `string?` *(M3)*, or *(M4)* the type of a record declared or mapped as a struct (10.9), which scripts
see as that struct; a variable of a nullable type may hold `null`, the others never do. *(M5)* No global variable has a
collection type: the host shares bulk data through host arrays (10.10), and module variables published into the global
scope come with M6. The parameter and return types of host functions are `i32`, `f32`, `bool`, `string`, *(M3)* declared
Java classes and *(M4)* records declared or mapped as structs, all non-null: a Java method type says nothing about
`null`, so a host function never takes or returns a nullable value, and its records are plain structs, never `Option`s.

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
names (functions, constants, module variables), then in the global scope. Imports (M6) will come between the module and
the global scope. So a local or a module's own top-level name hides a global of the same name, silently, since globals
may be defined after the module was written; a module variable hides it even in top-level code before its declaration,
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
per parameter (4.4), evaluated left to right, and a function without a return type is used as a statement. It is not
a value (`let f = dice.roll;` is a compile error), and a call of it is not a constant expression. A host function may
call back into the VM, for example to call a script function; a trap in that nested call passes through the host
function unchanged. An exception it throws traps with `java exception` at the line of the script call, and a `null`
it returns for a `string` or a Java class traps with `java returned null` there, so no `null` reaches script code
(section 15). *(M4)* A struct argument goes to the host function as a new record, and a record it returns
is read into a struct, as for a Java method (10.9); a `null` record it returns traps with `java returned null`, and
an exception thrown by a record's constructor or accessor traps with `java exception`, at the line of the call.

**Redefinition.** The host may define a path again while scripts run. With the same kind and signature (a variable's
type and read-only flag, a constant's type and value, a function's parameter and return types; *(M4)* for a struct
type, the record class that the host uses for it is part of the type), the definition is
kept: a variable gets the new value, and a function's calls, from code installed before or after, go to the new
implementation from the next call. Any other redefinition is rejected while an installed module uses the path, so
installed code never sees a definition change type. When no module uses it, the old definition is retired and the
new one replaces it; snippets that used it are compiled again at their next evaluation (11.2).

### 11.2 Snippets *(M2)*

A **snippet** is a piece of script text the host evaluates against a VM, such as a dialogue condition or a line typed
into a console. Its text is the contents of a block: statements, then an optional trailing expression.

```
snippet = { statement } , [ expression ] ;
```

```
roll("1d20") + character.current.MOD >= 12
```

A snippet is compiled in the global scope (11.1): it sees the global definitions, the predeclared names (`print`,
`math`, `random`...) and its own locals, but no module's top-level names (a snippet in a module's scope comes with the
console, M9). Its `let`, `var` and `const` declare locals of the snippet, which end with it. Every rule of a block
applies unchanged: `fn` is a compile error, and so are *(M4)* `struct` and `enum` (a snippet uses the engine's struct
types and the vector types), `return` (a snippet is not a function) and `break` or `continue` outside a loop.

As in a block, every statement of a snippet ends with `;`, the last one included; only the trailing expression goes
without. An assignment is a statement, not an expression, so a console line that only adds gold needs its `;`:

```
gold += 100;    // a snippet without a value
gold += 100     // error: expected ';', found end of file
```

**Result.** The host states the type of result it expects:

- a type: `i32`, `f32`, `bool` or `string`, *(M3)* a declared Java class or the nullable form of one or of `string`, or
  *(M4)* a record declared or mapped as a struct (10.9), whose struct the snippet produces and which the host receives
  as a new instance of that record class. The snippet must end with a trailing expression of a type assignable to it
  (4.4), which gives its result. Another type is a compile error at the trailing expression (`the snippet must produce a
  value of type 'bool' but produces 'i32'`), and a snippet without a trailing expression, or whose trailing expression
  has no value (a call of `print`), is one at the end of its text (`... but produces no value`).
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

A snippet is evaluated as often as the host likes; it is compiled against the VM's definitions as they are when it is
first evaluated. After the host retires a definition it uses (11.1), its next evaluation compiles it again, so a
snippet always means what its text means against the current definitions, and fails to compile once a name it uses is
gone or changed type. Diagnostics of a snippet give lines and columns within its text. In a trap's stack trace, the
frame of a snippet names `<snippet>` as its module and function.

### 11.3 Modules and imports *(M6)*

```
import-declaration = "import" , module-path , [ "as" , identifier ] , ";"
                   | "from" , module-path , "import" , identifier , { "," , identifier } , ";" ;
module-path        = identifier , { "." , identifier } ;
export-modifier    = "export" , [ "global" ] ;
```

- A module's top-level names are private unless marked `export`. `import combat;` makes `combat.applyDamage(...)`
  available; `from combat import applyDamage, Damage;` imports names directly.
- Exported module variables are read-only to importers: only the owning module assigns them.
- Modules can publish names into the global scope with `export global` (which also exports them). A module cannot
  replace a global name defined by someone else unless the host allows it. Name lookup order inside a module: local
  scopes, then the module's own top-level names, then imported names, then the global scope.
- Imports must form an acyclic graph; a cycle is a load error naming the cycle. Modules are loaded in dependency order.
