## 4. Types

### 4.1 Overview

| Type                          | Values                                         | Milestone |
|-------------------------------|------------------------------------------------|-----------|
| `i32`                         | 32-bit two's complement integers               | M0        |
| `i64`                         | 64-bit two's complement integers               | after M10 |
| `f32`                         | IEEE 754 binary32 numbers                      | M0        |
| `bool`                        | `true`, `false`                                | M0        |
| `string`                      | immutable sequences of UTF-16 code units       | M0        |
| `struct` types                | value records of named fields                  | M4        |
| `enum` types                  | closed sum types (tagged unions)               | M4        |
| `Option<T>`, `Result<T, E>`   | built-in sum types                             | M4        |
| `()`                          | the empty type: no value, as a type argument   | M4        |
| `vec2`, `vec3`, `vec4`, `quat` | built-in `f32` vector and quaternion structs  | M4        |
| `Array<T>`                    | fixed-length sequences (struct arrays)         | M5        |
| `List<T>`                     | growable sequences                             | M5        |
| `Map<K, V>`                   | insertion-ordered maps                         | M5        |
| `fn(A, B) -> R`               | function values                                | M6        |
| `Subscription`, `Coroutine`   | handles to event subscriptions and coroutines  | M6, M10   |
| declared Java classes         | references to host objects                     | M3        |
| `T?` for a Java class `T`, `string?` | a value of `T`, or `null`                 | M3        |
| opaque Java values            | values of undeclared Java types (10.2)         | M3        |

*(M3)* A declared Java class is a type under its script name (`Monster`, 10.1). `T?` is the **nullable** form of a
Java class type or of `string`: its values are those of `T` and `null`. Only Java values can be null, so `i32?`,
`i64?`, `f32?` and `bool?` are compile errors. A script obtains a `null` from Java, or writes the literal `null` where a
nullable type is expected; a value of a type without `?` is never null. An **opaque** value is a value of a Java type
the engine does not declare (10.2): it has a type, shown in diagnostics as `<opaque com.example.Handle>`, but that type
cannot be written. A Java `long` is an `i64`; the Java primitives `double`, `short`, `byte` and `char` are not script
types (10.5).

*(M4)* Structs, sum types, `Option`, `Result` and the vector types are **values**: assignment, argument passing and
returning copy them, and `==` compares their contents (6.3). None of them is ever `null`, and none can be made
nullable: `Point?` and `Option<i32>?` are compile errors. A value that may be absent is an `Option` (5.6).

*(M5)* Arrays, lists and maps are values too (9.5): assignment, argument passing, returning and storing them give an
independent value, and `==` compares their elements when the element types have `==` (6.3). They share their storage
until one is about to change while another holds it, and that change copies it first (copy-on-write), so a collection
held in one place is never copied. Two constructs are not values, and both are visible where they are written: the
variable of a `for var` loop is an **alias** of the current element, and a loop written in the body of a `for var`
loop reads the collection the `for var` pins as it is now. A pinned collection passed to a call or iterated is
**lent** instead of copied, and a change to it during the loan traps (9.6). No collection is ever `null`.

There is no `void` type: a function that returns nothing omits `->`. *(M4)* The type of no value is written `()`, and
only as a type argument (`Result<(), string>`, 5.6); anywhere else it is a compile error. A call of a function without
a result, `print` or a Java method without a result (`void`) has this type, and its value cannot be used.

*(M4)* A block without a trailing value whose end cannot be reached, such as a block that always returns, has the type
**`never`**, and so has an `if` or `match` all of whose branches do (6.6). `never` cannot be written; it appears in
diagnostics, and it is assignable to every type (4.4).

*(M6)* **Function types.** `fn(i32, i32) -> bool` is the type of functions taking two `i32` and returning a `bool`;
`fn(Enemy)` returns nothing, and `fn()` takes and returns nothing. `->` binds to the right, so `fn(i32) -> fn(i32) ->
i32` returns a function. Their values are the functions a module declares and lambdas (6.11):

```
type = ... | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
```

A function type can be written wherever a type can: locals, parameters, results, struct and variant fields, `Option`
and `Result` payloads, collection elements and map values, module variables, exported and published ones included.
Function values are immutable, so copying one shares it and nothing can tell. They have no `==` (6.3) and no text form
(6.10), and neither have structs, sum types and collections holding them; a pattern matches one only by a binding or
`_`. A function type cannot be a map key (`'fn() -> i32' cannot be a map key: ...`), cannot be nullable (`fn()?` is a
compile error; use `Option<fn()>`), cannot be a snippet's result (11.2) or a global variable's type the host defines,
and the host cannot call an exported function whose parameters or result hold one (it gets an
`IllegalArgumentException`; scripts call it freely). A function value is a reference, so a struct may hold a function
returning that struct (`struct Node { value: i32, next: fn() -> Node }`); a function type counts as one level of the
nesting limit of 5.4, and its parameters take at most 253 slots, one per value they hold (5.3), all the values of a
recursive type counted: a `Node` of 127 values cannot hold an `Option<fn(Node, Node)>` (compile error at `Node`).

*(M6)* **`Subscription`** is the type of the handle `subscribe` returns (12). Like a Java reference, its copies refer to
the same subscription. It has one member, `cancel()`, no `==`, no text form, cannot be nullable, a map key or a
snippet's result, and can be held anywhere else a value can; the host cannot call an exported function whose
parameters or result hold one.

*(M10)* **`Coroutine`** is the type of the handle `start` returns (13.4). Like a `Subscription`, its copies refer to the
same coroutine. It has the members `done` and `cancel()`, no `==`, no text form, cannot be nullable, a map key or a
snippet's result, does not cross to Java, and can be held anywhere else a value can.

### 4.2 Type equivalence

Built-in types are equal by name and type arguments. Struct and enum types are **nominal**: two declarations with the
same fields are different types. *(M6)* Function types are **structural**: two are equal when their parameter types
are equal in order and their results are equal or both absent. A declared Java class type is equal only to itself;
subtyping between Java classes follows the Java class hierarchy restricted to declared classes (see 10.2).

*(M4)* A struct or enum belongs to the module that declares it: two modules may each declare a `Point`, and they are
two types. The vector types and the engine's struct types (10.9) are the same type in every module. *(M6)* Diagnostics
name a type of another module with that module, as importers write it (`a.Point`), and the module's own types by their
plain names, so a module `b` passing its own `Point` where `a`'s is expected reads `expected 'a.Point', found 'Point'`.

*(M4)* **Type arguments are invariant.** `Option<Hero>` is not an `Option<Entity>`, even though a `Hero` is an
`Entity` (4.4): the two are laid out differently, so neither is assignable to the other. A construction of `Some`,
`Ok` or `Err` takes its type from the type expected where it stands, so `let o: Option<Entity> = Some(hero);` is
valid (5.6).

*(M5)* So are the type arguments of `Array`, `List` and `Map`: a `List<Hero>` is not a `List<Entity>`, since storing an
`Entity` into it would then be allowed, and an `Array<i32>` is not a `List<i32>`. A list or map literal takes its
element types from the type expected where it stands, so `let all: List<Entity> = [hero];` is valid (9.2).

*(M6)* Function types are invariant too: a `fn(Hero)` is not a `fn(Entity)`, nor the reverse. A lambda takes its
parameter types from the function type expected where it stands (6.11), which covers the cases where variance would
help.

### 4.3 No implicit conversions

No value changes type implicitly, with these exceptions, none of which can lose information:

- *(M3)* a value is **assignable** to a type other than its own (4.4): a declared Java class to a declared supertype
  of that class, `T` to `T?`, `null` to every `T?`, and a value to an opaque type whose Java class accepts it;
- *(M3)* into a Java method's parameter or a Java field, `i32` and `f32` convert to Java `double`, and the Java
  primitives that are not script types widen as Java widens them without loss (10.5);
- *(M4)* into a Java parameter or field whose type is a nullable record, a struct converts to `Some` of it (10.9).

Every other conversion is written explicitly (see 6.8).

### 4.4 Assignability *(M3)*

Wherever a value of a type is required (the initialiser of a variable with a written type, an argument, an assigned
value, a returned value, a snippet's result, *(M4)* a field's value in a construction, the value of a variant), the
value's type must be **assignable** to that type: equal to it, or

- a declared Java class to a declared superclass or interface of that class (10.2);
- `T` to `T?`, and `null` to any `T?`;
- an opaque value, a declared class value or a `string` to an opaque type whose Java class is a supertype of the
  value's Java class (10.2);
- *(M4)* `never` to every type (6.6).

So the built-in types still need exactly their own type: an `i32` is never an `i64` or an `f32`, and a `string?` is
not a `string`. A variable without a written type takes its initialiser's exact type; `let target = null;` is a compile
error, since the type of `null` cannot be inferred (write `let target: Monster? = null;`).
