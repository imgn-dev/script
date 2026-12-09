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

With a type annotation, the initialiser must be assignable to that type (4.4). The types that can be written are
`i32`, `f32`, `bool`, `string`, the Java classes the engine declares, by their script names, and `T?` for a declared
class or `string` *(M3)*:

```
let leader: Entity = new Hero("Aria");     // a Hero is an Entity
var target: Monster? = null;
```

An initialiser that produces no value (a call of a function without a return type) is a compile error. Only a `var`
can be assigned (7).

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

Module variables are private to their module: `export var` is a compile error until M6, which adds exported variables,
read-only to importers (11.3).

### 5.2 Constants *(M1)*

```
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , constant-expression , ";" ;
```

`const` declares a **compile-time constant**, at the top level or in a block. Its value is computed when the module is
compiled, and every use compiles to that value: a constant has no storage. The initialiser must be a **constant
expression**, or the declaration is a compile error: literals, interpolated strings whose parts are constant,
constants visible at that point (global constants the host defines included, 11.1), `i32.min`, `i32.max`, the `f32` constants (14.2), `math.pi`, `math.tau`, parentheses,
every prefix and binary operator applied to constant operands, and the conversions `i32(...)`, `f32(...)` and
`string(...)` of a constant. Variables (module or global) and calls (host functions and `random` included) are not
constant. Later milestones may add forms.

```
const maxHealth = 100;
const title: string = "Level ${maxHealth / 10}";
```

A constant means exactly what its expression would mean at run time (wrapping `i32`, IEEE `f32`, the text forms of
6.10). `&&` and `||` short-circuit: the right operand of `false && ...` is checked but not evaluated, so
`false && 1 / 0 == 0` is the constant `false`. An `i32` division or remainder by zero that is evaluated is a compile
error, since a constant has no run time at which to trap. Ordinary expressions are not folded: `print(1 / 0);` traps.

A top-level constant is visible in every function, and in top-level code only after its declaration (section 2), so
constants cannot depend on each other in a cycle; a constant in a block follows the rules of local variables. A
constant cannot be assigned. Folding is bounded, because compilation runs inside the game: a folded string longer than
65535 bytes in modified UTF-8, the limit of a class-file constant, is a compile error, and so is more than 1 MiB of
string work (strings built and compared) by all the constant expressions of one module.

Because the code that uses a constant folds its value, the value is part of the constant's signature ([design 5.9](../design/05-09-redefinition.md)):
redefining a global constant with another value is a signature change, handled like a change of type (11.1).

### 5.3 Functions *(M1)*

```
function-declaration = [ "export" ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
```

Functions are declared at the top level only (`fn` inside a block is a compile error) and are visible throughout the
module. Parameters are immutable bindings; a function has at most 255 parameters. Functions may be recursive and
mutually recursive. Overloading by parameter types is not allowed within a module: one name, one function. A function
is not a value: it can only be called (function values are M6).

A call passes one argument per parameter, each assignable to the parameter's type (4.4; no implicit conversion). The
arguments are evaluated left to right, then the function runs.

A function with a return type `-> T` returns with `return expression;`, whose value must be assignable to `T`, and must
return on every path: the end of its body must be unreachable, or it is a compile error. Reachability follows Java's
rules: `return`, `break` and `continue` do not complete normally; a block does not if one of its statements does not;
an `if` with an `else` does not when none of its branches does; a `while` whose condition is a constant expression with
the value `true` does not, unless a reachable `break` leaves it; every other statement does, `for` included, unless
an expression it always evaluates cannot complete normally. Such an expression is a block or an `if` used as a value
that cannot complete (`let v = { return 1; 0 };`), or an expression that always evaluates one; the right operand of
`&&` and `||` does not count, since it may not run. The statements after it are unreachable code. A body that ends with
an expression without `;` does not return it: that is a compile error that says to use `return`. A function without a
return type returns with `return;` or by reaching the end of its body.

An **entry point** is an exported function the host calls, such as `export fn update(dt: f32)`. *(M2)* The host can
call any exported function of an installed module, and only those ([design 5.5](../design/05-05-calls.md)); a module's functions become
callable once its initialiser has returned (section 2). `export` before anything but `fn` is a compile error until
the milestones that export variables (M6) and types (M4).

### 5.4 Structs *(M4)*

```
struct-declaration = [ "export" ] , "struct" , identifier , "{" , struct-member , { struct-member } , "}" ;
struct-member      = field , "," | method | operator-definition ;
field              = identifier , ":" , type , [ "=" , constant-expression ] ;
```

A struct is a value type with named fields. Fields may have constant default values. Methods and operators are
declared in the struct body:

```
struct Money {
    cents: i32,

    fn dollars(self) -> f32 {
        return f32(self.cents) / 100.0;
    }

    operator +(self, other: Money) -> Money {
        return Money { cents: self.cents + other.cents };
    }
}
```

- **Construction:** `Money { cents: 250 }`. Every field without a default must be given; order is free.
- **Value semantics:** assignment and argument passing copy. `==` and `!=` compare field by field, each field with its
  own type's `==` (see 6.3); they are defined for a struct only if every field type has `==`. There is no reference
  equality and no null struct.
- **Field update:** a field of a `var` struct can be assigned: `money.cents += 5;`.
- **Methods** take `self` by value and cannot modify it; they return new values. Methods are called with
  `value.method(arguments)`.
- A struct cannot contain itself, directly or through other structs or sum types (it would have infinite size); use a
  `List` for recursive data.

### 5.5 Sum types *(M4)*

```
enum-declaration = [ "export" ] , "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                   { method | operator-definition } , "}" ;
variant          = identifier , [ "{" , fields , "}" | "(" , types , ")" ] ;
```

An `enum` is a closed set of variants, each with its own fields: named (`Hit { damage: i32 }`), positional
(`Heal(i32)`), or none (`Miss`). Sum types are values with the same semantics as structs.

```
enum AttackOutcome {
    Hit { damage: i32, critical: bool },
    Heal(i32),
    Miss,
}

let outcome = AttackOutcome.Hit { damage: 12, critical: false };
```

Variants are written qualified by the enum name in expressions. In patterns whose scrutinee has a known enum type,
the variant name may be written unqualified.

### 5.6 Option and Result *(M4)*

The built-in sum types:

```
enum Option<T> { Some(T), None }
enum Result<T, E> { Ok(T), Err(E) }
```

Their variants are predeclared unqualified: `Some(3)`, `None`, `Ok(value)`, `Err("not enough gold")`. `None` needs an
expected type to infer `T`. These are the only generic types besides `Array`, `List` and `Map`; scripts cannot declare
their own generic types or functions.

### 5.7 Operator definitions *(M4)*

```
operator-definition = "operator" , overloadable-operator , "(" , operator-parameters , ")" , "->" , type , block ;
overloadable-operator = "+" | "-" | "*" | "/" | "%" | "<" ;
operator-parameters = operator-parameter , [ "," , operator-parameter ] ;
operator-parameter  = "self" | parameter ;
method              = "fn" , identifier , "(" , "self" , { "," , parameter } , ")" , [ "->" , type ] , block ;
```

`self` may stand in either position of an operator, so `operator *(self, scale: f32)` and
`operator *(scale: f32, self)` are both valid.

A struct or enum may define the binary arithmetic operators `+ - * / %`, unary `-` (one parameter), and `<`. Defining
`<` also defines `>`, `<=` and `>=` in terms of it. `==` and `!=` are always field-wise and cannot be redefined.
Assignment, logic, indexing, member access and calls cannot be overloaded, and no new operators can be invented.
At least one parameter must be of the declaring type; the other may be any type, which allows `vector * scale` and
`scale * vector` as two definitions. Compound assignment `a += b` is defined whenever `a + b` is and has type `a`.

### 5.8 Event handlers and coroutines

See sections 12 and 13.
