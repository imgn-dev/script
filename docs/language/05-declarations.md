## 5. Declarations

### 5.1 Variables *(local M1, module M2)*

```
variable-declaration = ( "let" | "var" ) , identifier , [ ":" , type ] , "=" , expression , ";" ;
```

`let` declares an immutable binding, `var` a mutable one. The type is written or inferred from the initialiser; an
initialiser is always required, so no variable is ever read before it has a value. A variable's type never changes.

```
let maxHealth = 100;          // i32
var speed: f32 = 2.5;
var name = "Ada";             // string
```

With a type annotation, the initialiser must be assignable to that type (4.4). The types that can be written are `i32`,
`i64`, `f32`, `bool`, `string`, the Java classes the engine declares, by their script names, and `T?` for a declared
class or `string` *(M3)*; *(M4)* the structs and sum types of the module and the engine's struct types (5.4, 5.5, 10.9),
`vec2`, `vec3`, `vec4` and `quat` (14.4), and `Option<T>` and `Result<T, E>` (5.6); *(M5)* `Array<T>`, `List<T>` and
`Map<K, V>` (9); *(M6)* function types and `Subscription` (4.1), and the exported types of imported modules, written
with their module (`combat.Damage`) or by the name `from` imports (11.3):

```
let leader: Entity = new Hero("Aria");     // a Hero is an Entity
var target: Monster? = null;
let spawn: Option<vec3> = None;
var enemies: List<Enemy> = [];
```

An initialiser that produces no value (a call of a function without a return type) is a compile error. Only a `var`
can be assigned (7).

*(M4)* `let _ = expression;` evaluates an expression and discards its value, whatever its type: it declares nothing.
It takes no type annotation (`let _: i32 = 1;` is a syntax error), only `let` takes `_`, and its expression must
produce a value. It is the way to ignore a `Result` on purpose (7):

```
let _ = quests.find("dragon");      // a mapped call: its error is dropped on purpose
```

A local variable is visible from the end of its declaration (so `let x = x + 1;` reads an outer `x`) to the end of the
enclosing block. A declaration may shadow a variable of an outer block, a parameter, a constant or a function, but not
a variable of the same block (compile error). Shadowing produces a warning when the shadowed variable is a parameter,
at any block depth of the function.

*(M2)* A top-level `let`/`var` declares a **module variable**. Its state lives in the VM and persists between calls
for the life of the VM:

```
var visits = 0;

export fn visit() -> i32 {
    visits += 1;
    return visits;
}
```

A module variable follows the rules of a local variable, except for its scope:

- It is visible in every function of the module, wherever it is declared, and in top-level code only after its
  declaration (section 2). So its own initialiser cannot read it: `var score = score + 1;` at the top level is a compile
  error, even when a global `score` exists (11.1), whereas a local declared that way reads an outer `score`.
- It shares the module's top-level names with functions and constants: one name, one definition. A local may shadow
  it.
- A `var` module variable can be assigned by any code of the module; a `let` one only by its declaration.
- The initialiser of a top-level variable runs once, as part of the module's initialiser (section 2), which the
  compiler checks never reaches a variable before its declaration has run.
- *(M5)* It may hold a collection, or a struct holding one; its value is the VM's state like any other, so a
  collection changed through it is changed in place and never copied while nothing else holds it (9.5).

*(M6)* Module variables are private to their module unless exported. `export let` and `export var` let the modules that
import it read the variable, as it is at each read, but only its own module assigns it or changes it in place: another
module that assigns it, calls a changing method on it, writes a field or element of it or iterates it with `for var`
gets a compile error (`cannot assign to 'combat.hits' because it belongs to module 'combat'`). `export global let` and
`export global var` also publish it into the global scope, where snippets and other modules read it by its name and the
host through `vm.variable` (11.1); the host reads an exported variable with `Vm.value` (10.13). An exported variable's
type uses no private type of the module (5.3).

```
export var hits = 0;            // other modules read 'combat.hits'
export global var waveNumber = 0;
```

*(after M10)* A top-level `let` that the module neither exports nor uses is dead code: it gets a warning at its name
(W0009, `'base' is neither exported nor used in this module`), as does such a constant (5.2). Any use in the module
counts, in top-level code, a function, a handler or a lambda, but not a use of a local of the same name; a `var` is
never reported, and nothing is reported in a module with errors. A variable kept only for the effect of its
initialiser is written `let _ = ...;`. An engine built with `moduleState(false)` forbids `var` module variables
altogether (section 2).

### 5.2 Constants *(M1)*

```
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , constant-expression , ";" ;
```

`const` declares a **compile-time constant**, at the top level or in a block. Its value is computed when the module is
compiled, and every use compiles to that value: a constant has no storage. The initialiser must be a **constant
expression**, or the declaration is a compile error: literals, interpolated strings whose parts are constant, constants
visible at that point (global constants the host defines included, 11.1), `i32.min`, `i32.max`, the `f32` constants
(14.2), `math.pi`, `math.tau`, parentheses, every prefix and binary operator applied to constant operands, and the
conversions `i32(...)`, `f32(...)` and `string(...)` of a constant. Variables (module or global) and calls (host
functions and `random` included) are not constant. *(M4)* Constant expressions also include:

- a construction of a struct or of a vector type (`Point { x: 1, y: 2 }`, `vec3(0.0, 1.0, 0.0)`) whose values are
  constant expressions, `null` included as the value of a nullable field;
- a variant of a sum type whose values are constant expressions, a unit variant, `None`, and `Some`, `Ok` and `Err` of
  a constant expression (`Ok()` included);
- a field of a constant struct (`origin.x`) whose type is a struct, `i32`, `i64`, `f32`, `bool` or `string`; a field of
  another type (`string?`, a Java class) is constant only as a value copied into a construction.
- *(M5)* the empty literals `[]` and `[:]`, of the type expected where they stand (`const none: Map<string, i32> =
  [:];`); a literal with elements and `filled` are not constant (`collection literals with elements are not
  constant`). An empty literal never allocates (9.2).
- *(M6)* a name that denotes a function of the module, of an imported module or published into the global scope
  (6.11), a lambda that captures nothing, and a field of a constant struct whose type is a function type. A lambda that
  captures is not constant, nor is a call or a variable of a function type. Each such value exists once per installed
  module, so a constant of function type costs nothing to use:

  ```
  fn square(x: i32) -> i32 { return x * x; }
  struct Rule { name: string, apply: fn(i32) -> i32 }

  const DOUBLE = fn(x: i32) => x * 2;
  const rule = Rule { name: "square", apply: square };
  print(rule.apply(DOUBLE(2)));       // 16
  ```

  An exported constant of function type is not copied into its importers' code: they use the exporting module's value.

Operators and methods applied to structs call functions, and `==` between two structs is not folded: neither is a
constant expression.

```
const maxHealth = 100;
const title: string = "Level ${maxHealth / 10}";
const origin = vec3(0.0, 0.0, 0.0);
const up: vec3 = vec3 { x: 0.0, y: 1.0, z: 0.0 };
const height = up.y;                        // 1.0
const none: Option<i32> = None;
```

A constant means exactly what its expression would mean at run time (integer arithmetic that traps on overflow, IEEE
`f32`, the text forms of 6.10). `&&` and `||` short-circuit: the right operand of `false && ...` is checked but not
evaluated, so `false && 1 / 0 == 0` is the constant `false`. An integer division or remainder by zero, or an overflow
(`i32.max + 1`, E0297), that is evaluated is a compile error, since a constant has no run time at which to trap.
Ordinary expressions are not folded: `print(1 / 0);` traps.

A top-level constant is visible in every function, and in top-level code only after its declaration (section 2), so
constants cannot depend on each other in a cycle; *(M4)* a constant may construct a struct and so use the defaults of
its fields, which may use any constant of the module (5.4), and a chain of constants and defaults that leads back to
where it started is a compile error (`'base' depends on itself through the default of 'Config.size'`); a constant in a
block follows the rules of local variables. A constant cannot be assigned. Folding is bounded, because compilation runs
inside the game: a folded string longer than 65535 bytes in modified UTF-8, the limit of a class-file constant, is a
compile error, and so is more than 1 MiB of string work (strings built and compared) by all the constant expressions of
one module.

*(M4)* A constant of a struct or sum type has no storage either: each use compiles to the constant values of its
fields. The global constants the host defines are scalar (`i32`, `i64`, `f32`, `bool` or `string`, 11.1).

Because the code that uses a constant folds its value, the value is part of the constant's signature ([design
5.9](../design/05-09-redefinition.md)): redefining a global constant with another value is a signature change, handled
like a change of type (11.1).

*(after M10)* A top-level constant that the module neither exports nor uses gets a warning at its name (W0009), as a
top-level `let` does (5.1); a use in another constant's initialiser or in a field's default counts.

### 5.3 Functions *(M1)*

```
function-declaration = [ export-modifier ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
export-modifier      = "export" , [ "global" ] ;                                            (M6)
```

Functions are declared at the top level only (`fn` inside a block is a compile error) and are visible throughout the
module. Parameters are immutable bindings. A function's parameters take at most 255 slots: one per parameter, or *(M4)*
for a parameter of a struct, sum type, `Option`, `Result` or vector type, one per value it holds (5.4). Functions may be
recursive and mutually recursive. Overloading by parameter types is not allowed within a module: one name, one function.
*(M6)* A function is also a value of its function type (4.1): `let f = square;` or `enemies.removeWhere(isDead)`
(6.11).

A call passes one argument per parameter, each assignable to the parameter's type (4.4; no implicit conversion). The
arguments are evaluated left to right, then the function runs.

A function with a return type `-> T` returns with `return expression;`, whose value must be assignable to `T`, and must
return on every path: the end of its body must be unreachable, or it is a compile error. Reachability follows Java's
rules: `return`, `break` and `continue` do not complete normally; a block does not if one of its statements does not; an
`if` with an `else` does not when none of its branches does; *(M4)* a `match` does not when none of its arms does (an
arm completes normally when its guard, if any, and its body do); a `while` whose condition is a constant expression with
the value `true` does not, unless a reachable `break` leaves it; every other statement does, `for` included, unless an
expression it always evaluates cannot complete normally. Such an expression is a block, an `if` or a `match` used as a
value that cannot complete (`let v = { return 1; 0 };`), or an expression that always evaluates one; the right operand
of `&&` and `||` does not count, since it may not run. The statements after it are unreachable code. A body that ends
with an expression without `;` does not return it: that is a compile error that says to use `return`. A function without
a return type returns with `return;` or by reaching the end of its body.

An **entry point** is an exported function the host calls, such as `export fn update(dt: f32)`. *(M2)* The host can call
any exported function of an installed module, and only those ([design 5.5](../design/05-05-calls.md)); a module's
functions become callable once its initialiser has returned (section 2). *(M4)* An exported function whose parameters or
result include a struct, sum type, `Option` or `Result` can be called by the host only when each struct has a primary
record (10.9), each sum type is an enum without fields, and no `Result` is among them; collections and `Option`s cross
as copies (10.13). Otherwise only scripts call it, as they do one whose parameters or result hold a struct holding a
collection (9.9), *(M6)* a function type or a `Subscription` (4.1).

*(M6)* **Exports.** Every kind of top-level declaration can be exported: functions, structs and sum types, constants
and module variables. An exported declaration is visible to the modules that import its module (11.3); `export global`
also publishes it into the global scope (11.1). Event handlers, imports and statements cannot be exported (`only
declarations of functions, types, constants and variables can be exported`).

| Exported                       | What importers can do                                                      |
|--------------------------------|----------------------------------------------------------------------------|
| `export fn f`                  | call it and take it as a value; the host calls it too                      |
| `export struct S`              | name it, construct it, read and write fields of its values, match it       |
| `export enum E`                | name it, construct and match its variants                                  |
| `export const c`               | use its value                                                              |
| `export let x`, `export var x` | read its current value; never assign it or change it in place (5.1)        |

A struct's or sum type's fields, variants, methods and operator definitions are exported with it, with no per-member
export. The parameters and result of an exported function, the fields of an exported struct and of an exported enum's
variants, the parameters and results of their methods and operators, and the type of an exported variable or constant
use no private type of the module, at any depth (inside `Option`, `Result`, a collection or a function type):
otherwise an importer could hold values of a type it cannot name. Each such private type is reported once per
declaration, at its name:

```
struct Hit { damage: i32 }
export fn apply() -> Option<List<Hit>> { return None; }
// error: exported function 'apply' uses 'Hit', which is private to this module; export 'Hit' or keep 'apply' private
```

For a method or an operator the message names its type (`exported method 'Report.first' uses 'Hit', ...; export 'Hit'
or keep 'Report' private`). The host calls exported and published functions through an entry that needs a few slots
of its own, so their parameters take at most 251 slots (`function 'wide' needs 252 parameter slots, the limit is 251
for an exported function`), and those of a method or operator of an exported type, which importers call, at most 253;
a private function keeps the limit of 255.

### 5.4 Structs *(M4)*

```
struct-declaration = "struct" , identifier , "{" , field , { "," , field } , [ "," ] ,
                     { method | operator-definition } , "}" ;
field              = identifier , ":" , type , [ "=" , constant-expression ] ;
method             = "fn" , identifier , "(" , "self" , { "," , parameter } , ")" , [ "->" , type ] , block ;
```

A struct is a value type with named fields. Its fields come first, separated by commas, with an optional trailing
comma; a struct has at least one field. Methods (below) and operator definitions (5.7) follow the fields:

```
struct Money {
    cents: i32,
    currency: string = "EUR",

    fn dollars(self) -> f32 {
        return f32(self.cents) / 100.0;
    }

    operator +(self, other: Money) -> Money {
        return Money { cents: self.cents + other.cents, currency: self.currency };
    }
}
```

A struct is declared at the top level of a module only: a `struct` in a block, a function or a snippet is a compile
error. It is visible in the whole module, before and after its declaration, like a function, and only in that module,
unless it is exported (5.3): *(M6)* `export struct` lets importing modules name it (`combat.Damage`), and `export global
struct` also publishes it (11.1).

**Field types.** A field may have any type that can be written except `()`: `i32`, `i64`, `f32`, `bool`, `string`,
`string?`, a declared Java class or its nullable form, another struct, a sum type, `Option`, `Result`, a vector type,
*(M5)* a collection (`items: List<Item> = []`, 9), or *(M6)* a function type or a `Subscription` (4.1). A field of a
reference type holds a reference, copied with the struct: the Java object or string itself is shared, as it is between
two variables. A collection field is a value, as the struct is (9.5), and so is a function value, which is immutable.
A field that is not nullable never holds `null`.

**Names.** A struct's name follows the rules of the module's top-level names (5.3): functions, constants, module
variables and types share one namespace, and a predeclared name (3.2) cannot name a type. No local, parameter or
pattern binding may be named like a type of the module or a struct type of the engine (10.9), so `Point` always names
the type. A type of the module named like a declared Java class or an engine struct type hides it in that module.
Fields, methods and operators share the struct's member namespace: a method cannot be named like a field.

**Construction.** `Money { cents: 250 }` builds a value. Every field without a default is given, none twice, and
no unknown field; the order is free. The values are evaluated **in the order they are written**, then the omitted
fields take their defaults. `Point { x, y }` is short for `Point { x: x, y: y }`. Each value must be assignable to
its field's type (4.4).

```
struct Triple { a: i32, b: i32, c: i32 }

fn noted(label: string, value: i32) -> i32 {
    print(label);
    return value;
}

let t = Triple { c: noted("c", 3), a: noted("a", 1), b: noted("b", 2) };   // prints c, a, b
```

In the condition of an `if` or a `while`, the range of a `for` and the scrutinee of a `match`, a construction needs
parentheses: `if (p == Point { x: 0, y: 0 }) { ... }` (16). `new Point(...)` is a compile error that says to write
`Point { ... }`.

**Defaults.** A field's default is a constant expression of the field's type (5.2), or `null` for a nullable field.
It may use every constant of the module, wherever it is declared, and the global constants. The field's type is the
default's expected type (5.6), so `target: Option<Hero> = None` is valid.

**Value semantics.** A struct value is its fields. Assignment, argument passing, returning and storing in a field
copy it; nothing can observe two places sharing one value. There is no `null` struct, and a struct type cannot be
nullable (`Point?` is a compile error): use `Option<Point>` (5.6). `==` and `!=` compare two values of one struct
field by field, each field with its own type's `==` (6.3); every struct has them, except *(M5)* one holding a
collection whose elements have no `==`.

**Fields and mutation.** `p.x` reads a field, at any depth (`body.position.x`), of any value, a call's result
included. A field is a place (7) when the struct is held in a `var` local, a module `var` or a global variable that
is not read-only (11.1), *(M5)* or in an element of a collection held so (`units[i].hp -= 1;`, 9.3), through any
depth of struct fields:

```
var hero = Hero { position: vec3(0.0, 0.0, 0.0), hp: 10 };
hero.position.x += 1.0;
hero.hp -= 1;
hero.position = vec3(2.0, 0.0, 0.0);
```

Assigning a field of a `let` variable, a parameter or `self` is a compile error (`cannot assign to 'p.x' because 'p'
is a 'let' variable`), and so is assigning a field of a struct constant or of a read-only global variable. A struct
read from a Java field is a copy of the record the field holds, so its fields are not places either (10.9). A Java
object held in a field is still a Java object: `spawn.target.health = 1;` writes the object's field even when `spawn`
is a `let`, since the struct itself does not change.

**Methods.** A method is a function declared in a struct's body whose first parameter is `self`, of the struct's
type. `self` is immutable, like every parameter: a method returns new values rather than changing the one it is
called on. A method is called on any value of the type, temporaries included: `wallet.dollars()`,
`(a + b).dollars()`. It cannot be called through its type (`Money.dollars(m)` is a compile error) nor used without
being called. A `fn` in a struct's body whose first parameter is not `self` is a compile error, and so is `self`
anywhere but as the first parameter of a method or a parameter of an operator definition. Methods may be recursive,
and may call each other and the module's functions, which may call them. In a trap's stack trace, a method's frame is
named with its type, `Money.dollars`.

**Text form.** A method `fn toString(self) -> string` gives the type a text form: `print`, `string(...)` and
interpolation call it (6.9, 6.10). A method named `toString` with any other signature is a compile error. A struct
without it has no text form.

```
struct Point {
    x: i32,
    y: i32,

    fn toString(self) -> string {
        return "(${self.x}, ${self.y})";
    }
}

print("at ${Point { x: 1, y: 2 }}");    // at (1, 2)
```

**Limits.** These hold for every struct and sum type, and for every `Option` and `Result` type, whether written or
formed by `Some(v)`:

- A type cannot contain itself, through any chain of fields, variants and type arguments, since its values would have
  infinite size: `struct Node { value: i32, next: Option<Node> }` is a compile error that names the path
  (`'Node' contains itself through 'next' (Option<Node>)`). *(M5)* A collection holds its elements in a storage of its
  own and may be empty, so a type may contain itself through one: `struct Node { value: i32, children: List<Node> }`
  is valid recursive data.
- A value holds at most **127 scalar values**: each `i32`, `i64`, `f32`, `bool` and reference field counts one, a field
  of a struct type counts the values of that struct, and a sum type counts one for its tag plus the values its variants
  need, variants sharing the slots of one kind. A `vec3` field counts three. *(M5)* A collection field counts one,
  whatever its contents.
- Types nest at most **32 levels** deep, counted through structs, sum types, `Option` and `Result`, and *(M5)* through
  collections, each one level; a type met again through a collection, as recursive data, counts no level there, so
  `Node` above is two levels deep.
- A function's parameters take at most 255 slots, one per value they hold, `self` included (5.3).

### 5.5 Sum types *(M4)*

```
enum-declaration = "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                   { method | operator-definition } , "}" ;
variant          = identifier , [ "{" , variant-field , { "," , variant-field } , [ "," ] , "}"
                                | "(" , type , { "," , type } , [ "," ] , ")" ] ;
variant-field    = identifier , ":" , type ;
```

An `enum` is a closed set of **variants**, each with its own fields: named (`Hit { damage: i32 }`), positional
(`Heal(i32)`), or none (`Miss`, a unit variant). A variant's braces or parentheses hold at least one field: `Hit { }`
and `Heal()` are syntax errors. Variant fields have no defaults. Methods and operator definitions follow the variants,
with or without a comma after the last one. A sum type is declared, named and limited as a struct is (5.4), with at
most **256 variants**.

```
enum Outcome {
    Hit { damage: i32, critical: bool },
    Heal(i32),
    Miss,

    fn isMiss(self) -> bool {
        return self == Outcome.Miss;
    }
}
```

Variant names are unique within their enum, and are not names of the module: they are reached through the enum
(`Outcome.Hit`), so two enums may have variants of the same name. `Some`, `None`, `Ok` and `Err` cannot name a
variant.

**Construction.** In an expression, a variant is written with its enum's name, in the form it is declared with:
`Outcome.Hit { damage: 12, critical: false }`, with the rules of a struct construction (5.4);
`Outcome.Heal(5)`, one argument per field, evaluated left to right; and `Outcome.Miss`, a value of its own. Another
form is a compile error that says which one to write (`variant 'Miss' has no fields; write 'Outcome.Miss'`).

**Semantics.** A sum type value is one variant with its fields, copied like a struct. `==` and `!=` compare the
variants, then the fields of the variant both have, as structs do; every sum type has them, with the structs'
exception. A sum type has no field access (`outcome.damage` is a compile error): patterns read a variant's fields
(8). Methods, operator definitions and `toString` work as for structs; a method usually `match`es `self`.

### 5.6 Option and Result *(M4)*

The built-in sum types:

```
enum Option<T> { Some(T), None }
enum Result<T, E> { Ok(T), Err(E) }
```

Their variants are predeclared and written unqualified: `Some(3)`, `None`, `Ok(value)`, `Err("not enough gold")`.
`Option` takes one type argument and `Result` two, of any type, Java classes and their nullable forms included:
`Option<Hero?>` is valid, and its `Some(null)` differs from `None`. These are the only generic types besides `Array`,
`List` and `Map` (M5); scripts cannot declare generic types or functions.

**`Option<T>` and `T?`.** They are two types. `T?` is the Java form: a nullable reference to a Java object or a
string, which is free at the boundary with Java, matched with `null` and with names and type patterns (8.2).
`Option<T>` is the script form, for any `T`, matched with `Some` and `None`. Neither converts to the other implicitly,
and neither's patterns apply to the other: write `T?` for values that come from Java and `Option<T>` for values that
scripts make. `match x { null => None, v => Some(v) }` converts one way. A Java record that may be `null` is the one
exception: scripts see it as an `Option` of its struct (10.9).

**`Result<T, E>`** is an ordinary value: a script function may take and return one, a variable or a struct field may
hold one, and a mapped Java call gives one (10.7). Its error is an expected failure, so a script must not drop it
unread: a call whose `Result` is discarded is a compile error, and a local holding a `Result` that is never read gets
a warning (7).

**Expected types.** `None`, `Ok(v)`, `Err(e)` and `Some(v)` take their type arguments from the type **expected**
where they stand. Without one, `Some(v)` is an `Option` of the type of `v` (`Some()` is an `Option<()>`), and `None`,
`Ok(v)`, `Err(e)` and `Some(null)` are compile errors: `the type of 'None' cannot be inferred here; store it in a
typed variable first`. A type is expected

- by the written type of a variable or constant, the type of a field for its value in a construction and for its
  default, the type of a parameter for an argument of a script function, method, host function or variant, the
  return type for `return`, and the type of the place for an assignment;
- by the type of a Java method's or constructor's parameter, for its argument, when every overload of that name with
  that number of arguments has the same script type at that position; otherwise the argument has no expected type,
  and the overload is chosen from the types the arguments have without one (10.4);
- by the other operand of `==` and `!=`, when its own type needs no expected type (`target == None`);
- for the branches of an `if` and the arms of a `match` used as a value: the type expected of the whole, or else the
  type of its first branch whose value needs no expected type and is not `never` (6.6);
- inside those positions: by a block for its trailing expression, and by `Some`, `Ok` and `Err` for their argument,
  so `let r: Result<Option<i32>, string> = Ok(None);` is valid.
- *(M5)* by a list or map literal for its elements, keys and values, by `filled` for its value, and by the methods of
  collections for their arguments and the place of an element or map value assigned: `list.add(None)` on a
  `List<Option<i32>>`, `map[key] = None` (9.2).

An expected type of the wrong kind counts as none: one that is not an `Option` for `Some` and `None`, one that is not
a `Result` for `Ok` and `Err`. So `let n: i32 = None;` cannot infer the type of `None`, and `let s: i32 = Some(1);`
is a type error (`expected a value of type 'i32', found 'Option<i32>'`). The operands of other operators
(arithmetic, comparisons, operator definitions) and the argument of `print` expect no type: `1 + None` is a compile
error.

```
let target: Option<Entity> = Some(hero);       // a Hero in an Option<Entity>
let missing: Option<i32> = None;
print(missing == None);                         // true
let r: Result<i32, string> = if ok { Ok(1) } else { Err("no") };
```

Expected types apply to these constructions and, *(M5)* to collection literals and `filled` (9.2), only; every
other expression keeps its own type. Since type arguments are invariant (4.2), `if c { Some(hero) } else {
Some(rock) }` without an expected type is a compile error: the first branch makes it an `Option<Hero>`, which
`Some(rock)` is not. With one, `let o: Option<Entity> = if c { Some(hero) } else { Some(rock) };` is valid.

**The empty type `()`.** A `Result` whose success carries nothing is a `Result<(), E>`:

```
fn buy(price: i32) -> Result<(), string> {
    if gold < price {
        return Err("cannot afford");
    }
    gold -= price;
    return Ok();
}
```

`()` is written only as a type argument (4.1). Its one value is written by leaving the argument out: `Ok()`, `Err()`,
`Some()`. Nothing else produces a `()` that can be used: `Some(log("x"))`, for a function `log` without a result, is
a compile error. `Ok()` where a `Result<i32, string>` is expected is a type error (`expected a value of type 'i32',
found '()'`). `()` is always equal to itself, so `r == Ok()` is valid for a `Result<(), string>`. A pattern matches
it with `Ok()` or `Ok(_)`; a name cannot bind it (8.2). A mapped Java method without a result gives a
`Result<(), E>` (10.7).

### 5.7 Operator definitions *(M4)*

```
operator-definition   = "operator" , overloadable-operator , "(" , operator-parameter ,
                        [ "," , operator-parameter ] , ")" , "->" , type , block ;
overloadable-operator = "+" | "-" | "*" | "/" | "%" | "<" ;
operator-parameter    = "self" | parameter ;
```

A struct or enum may define, in its body, the binary arithmetic operators `+ - * / %`, unary `-` (one parameter), and
`<`; any other operator is a syntax error. The return type is required. Built-in types (the vector types included)
and Java classes cannot get definitions.

- **Parameters.** Binary operators take two parameters, unary `-` one. One of them is `self` or has the declaring
  type; the other may have any type. `self` may stand in either position, so `operator *(self, scale: f32)` and
  `operator *(scale: f32, self)` are two definitions, for `meters * 2.0` and `2.0 * meters`. Two definitions of one
  operator with the same parameter types in one type are a compile error.
- **Results.** `<` returns `bool`; the others may return any type.
- **Resolution.** For `a op b` where either operand is a struct or a sum type, the candidates are the definitions of
  `op` in the operands' types whose parameter types are exactly the operands' types (for a parameter of a Java class,
  assignable to it, 4.4). One candidate is called; none is a compile error (`operator '*' cannot be applied to
  'Money' and 'Money'`); a candidate in each operand's type is ambiguous (`'m * r' is ambiguous: both 'Meters' and
  'Ratio' define it`). Unary `-` is looked for in its operand's type.
- **Derived comparisons.** Defining `<` also defines `>`, `<=` and `>=`: `a > b` is `b < a`, `a <= b` is `!(b < a)`
  and `a >= b` is `!(a < b)`, the operands being evaluated left to right first. These are the definitions for a total
  order; a type whose `<` is not one gets what the formulas give.
- **Equality.** `==` and `!=` are always field-wise (5.4, 6.3) and cannot be defined, nor can assignment, logic,
  indexing, member access and calls. No new operators can be invented.
- **Compound assignment.** `a op= b` is `a = a op b`, valid when the result has `a`'s type (otherwise
  `operator '+=' cannot be applied to 'Meters' and 'Ratio'`), on every place: a local, a field, a module or global
  variable, a Java field. The place is evaluated once.

```
struct Rank {
    value: i32,

    operator <(self, other: Rank) -> bool {
        return self.value < other.value;
    }
}

print(Rank { value: 1 } >= Rank { value: 2 });    // false: !(1 < 2)
```

An operator definition is a function: it may recurse and call functions, and a trap inside it shows in the stack
trace as `Money.operator +`. It is not a value, and an operation that calls one is still an operation, not a call:
`a + b;` as a statement is a compile error (7).

### 5.8 Event handlers and coroutines

*(M6)* An event handler, `on entityHit(target, damage) { ... }`, is declared at the top level of a module: see section
12.

*(M10)* A coroutine function, `coroutine fn intro(name: string) { ... }`, is declared at the top level of a module,
`export` included: see section 13. It is not a value, its result (`-> type`) is taken only by `wait f(args)`, and it
cannot be published with `export global`.
