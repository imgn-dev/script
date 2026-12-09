## 4. Types

### 4.1 Overview

| Type                          | Values                                         | Milestone |
|-------------------------------|------------------------------------------------|-----------|
| `i32`                         | 32-bit two's complement integers               | M0        |
| `f32`                         | IEEE 754 binary32 numbers                      | M0        |
| `bool`                        | `true`, `false`                                | M0        |
| `string`                      | immutable sequences of UTF-16 code units       | M0        |
| `struct` types                | value records of named fields                  | M4        |
| `enum` types                  | closed sum types (tagged unions)               | M4        |
| `Option<T>`, `Result<T, E>`   | built-in sum types                             | M4        |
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
`f32?` and `bool?` are compile errors. A script obtains a `null` from Java, or writes the literal `null` where a
nullable type is expected; a value of a type without `?` is never null. An **opaque** value is a value of a Java type
the engine does not declare (10.2): it has a type, shown in diagnostics as `<opaque com.example.Handle>`, but that type
cannot be written. The Java primitives `long`, `double`, `short`, `byte` and `char` are not script types (10.5).

There is no `void` type that can be written: a function that returns nothing omits `->`. Internally such a function
returns the *unit* type, which has no values a script can store.

### 4.2 Type equivalence

Built-in types are equal by name and type arguments. Struct and enum types are **nominal**: two declarations with the
same fields are different types. Function types are structural. A declared Java class type is equal only to itself;
subtyping between Java classes follows the Java class hierarchy restricted to declared classes (see 10.2).

### 4.3 No implicit conversions

No value changes type implicitly, with these exceptions, none of which can lose information:

- *(M3)* a value is **assignable** to a type other than its own (4.4): a declared Java class to a declared supertype
  of that class, `T` to `T?`, `null` to every `T?`, and a value to an opaque type whose Java class accepts it;
- *(M3)* into a Java method's parameter or a Java field, `i32` converts to Java `long` and `double`, `f32` to Java
  `double`, and the Java primitives widen as Java widens them without loss (10.5).

Every other conversion is written explicitly (see 6.8).

### 4.4 Assignability *(M3)*

Wherever a value of a type is required (the initialiser of a variable with a written type, an argument, an assigned
value, a returned value, a snippet's result), the value's type must be **assignable** to that type: equal to it, or

- a declared Java class to a declared superclass or interface of that class (10.2);
- `T` to `T?`, and `null` to any `T?`;
- an opaque value, a declared class value or a `string` to an opaque type whose Java class is a supertype of the
  value's Java class (10.2).

So the built-in types still need exactly their own type: an `i32` is never an `f32`, and a `string?` is not a
`string`. A variable without a written type takes its initialiser's exact type; `let target = null;` is a compile
error, since the type of `null` cannot be inferred (write `let target: Monster? = null;`).
