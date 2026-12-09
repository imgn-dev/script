## 10. Java integration *(M3)*

Scripts use the Java classes the host declares on the engine (`Engine.Builder.declareClass`, [design 5.15](../design/05-15-declared-java-classes.md)) as
native types: compiled code constructs their objects, calls their methods and reads and writes their fields with the
JVM instructions Java code would use, without reflection or boxing. Nothing else of Java is reachable.

### 10.1 Declared classes

Only the classes the host declared on the engine are visible, under the name the host chose, by default the simple
class name. Scripts cannot write a fully qualified Java name; there is no syntax for it. A class name is used in three
places: as a **type** (`let target: Monster? = null;`), in **`new`** (`new Monster(3)`), and as the receiver of a
**static member** (`Monster.create()`, `Direction.NORTH`). Type names are looked up among the built-in types, then
the declared classes. As a receiver, the name follows the ordinary lookup of 11.1, so a local named `Monster` hides
the class's static members, as it would hide a global; the class remains usable as a type and in `new`. A class
name is not a value (`'Monster' is a class, not a value`) and cannot be assigned. It takes a one-segment path of the
global scope, so no global definition can have that name or extend it (11.1).

By default a script sees every public member of a declared class, as section 10.3 defines them. The host can narrow
that to a selection (`expose`) or remove members (`hide`), by name or one overload exactly. A hidden member is hidden
**through that class's type** only: a member that `Hero` hides but its declared superclass `Entity` exposes is still
callable on a value of type `Entity`, and Java's virtual dispatch then runs `Hero`'s implementation.

### 10.2 Types

A declared class `T` is a type, and `T?` its nullable form (4.1). A value of a declared class is assignable to each
declared superclass and interface of its class (4.4): the Java class hierarchy restricted to declared classes, where
the undeclared classes in between do not matter.

**Undeclared types.** A member's signature may mention Java types the host did not declare. As the type of a result,
or of a field that is read, such a type `X` is seen as its **nearest declared supertype**: the first declared class on
`X`'s superclass chain, else the first declared interface found walking `X`'s interfaces, and those of its
superclasses, breadth first. The value then has the members of that supertype, and calls on it still dispatch to
`X`'s implementations. If `X` has no declared supertype, the value is **opaque**:

```
let handle = world.newHandle();      // an opaque value: its type cannot be written
world.release(handle);               // passed back to Java
```

An opaque value can be held in variables, a local's type being inferred from its initialiser, and passed back to
Java. It has no members, no `==` (only `== null` and `!= null` when it is nullable), cannot be printed or
interpolated, and its type cannot be written. Each opaque type is distinct by its Java class, and a value is
assignable to an opaque type when Java would accept it: an opaque `ArrayList` where an opaque `List` is expected, and
a `Hero`, a `string` or any opaque value where an opaque `Object` is expected. A result of a type scripts cannot
access (a package-private class, or a class of a package its module does not export) is seen as its nearest declared
supertype, or else as the nearest accessible class on its superclass chain, `Object` at worst.

As the type of a parameter, or of a field that is assigned, an undeclared type `X` accepts every script value whose
Java class is assignable to `X`: `Object` accepts every declared class value, `string` and opaque value. A field is
therefore read with the first rule and written with the second: a field of an undeclared class `X`, read as its
declared supertype `D`, accepts a value of type `D` only if `D` itself is assignable to `X`.

**Generics and arrays.** Java generics are seen after erasure: a type variable is its bound, and a generic type
`List<Monster>` is the class `List`, declared or opaque. A Java array is never a script type: an array result or
parameter is opaque, held and passed back but never indexed, and has no `length`. A variable-arity method is an
ordinary method whose last parameter is an array, so a script can only pass it an array that came from Java. Hosts
expose data through methods, or as host-owned arrays (9.6).

**Equality.** `==` and `!=` compare two declared class values by identity, when the type of one is assignable to the
other's; `string?` values compare by content (6.3). Nothing else compares references, and no other operator applies
to them.

### 10.3 Members

| Script                       | Meaning                                                    |
|------------------------------|------------------------------------------------------------|
| `new Monster(10, "orc")`     | calls a visible constructor                                |
| `monster.attack(target)`     | calls a visible instance method                            |
| `Monster.create()`           | calls a visible static method                              |
| `monster.health`             | reads a visible instance field                             |
| `Direction.NORTH`            | reads a visible static field, here an enum constant        |
| `monster.health -= 5;`       | assigns a visible instance field that is not `final`       |
| `Settings.volume = 5;`       | assigns a visible static field that is not `final`         |

The receiver is evaluated first, then the arguments, left to right. A method without a result (`void` in Java) is
used as a statement only. A method cannot be used without being called. A field is read each time the script reads
it, so a script sees what Java code wrote in between.

**Visible members.** A public constructor, method or field of a declared class `C` is visible when it is declared by a
declared class: `C` itself or one of its declared supertypes. A member that only undeclared classes declare is not
visible, even though `C` inherits it: the public methods of an undeclared superclass or interface, the methods of
`Object` (`toString`, `hashCode`, `equals`, `getClass`) unless a declared class redeclares them, and the public methods
a class inherits from a package-private superclass. A member whose signature mentions a type that leads to reflection,
class loading or method handles is never visible (10.8), nor is a method with a parameter that could break the host's
generic types (10.8). The host's `hide` and `expose` apply on top (10.1).

- An overridden method is one member; its result has the most specific type among its declarations, so a covariant
  override in a subclass gives the subclass's result type on a value of the subclass.
- A static member is a member of the class that declares it only: `Hero.named()` is a compile error when `Entity`
  declares `named`, and a static method of an interface is called through the interface, as in Java. Using a static
  member through a value, or an instance member through the class name, is a compile error that says which to use.
- Constructors are visible on concrete classes only: an interface or an abstract class cannot be constructed with
  `new`, and its objects come from Java.
- The constants of a Java enum are its static fields, never `null`, and compare with `==`.
- A field can be assigned unless it is `final`, or read-only because its type mentions a type variable or a
  parameterized type (10.8) or is a class scripts cannot access. An object is shared, not copied: a field assigned
  through a `let` variable or a parameter is the object's field, which every holder of the object, Java included,
  sees.
- A value of a nullable type `T?` has no members until it is tested with `if let` (8.4), which gives it the type `T`.

### 10.4 Overload resolution

A call of a Java method or constructor considers the visible members of that name, and resolves at compile time with
Java's rules (JLS 15.12.2), restricted to the conversions of the language:

1. A member is **applicable** when it has as many parameters as there are arguments (there is no variable-arity
   call), and each argument is assignable to its parameter (4.4) or converts to it implicitly (10.5). `null`, and a
   value of a nullable type, are applicable only to a nullable parameter (10.6).
2. Among the applicable members, the **most specific** is chosen as Java chooses it, from the Java parameter types:
   one member is more specific than another when each of its parameter types is a subtype of the other's, references
   by the Java class hierarchy (undeclared classes included, so `pick(Hero)` beats `pick(Entity)`, which beats
   `pick(Object)`), primitives in the order `byte < short < int < long < float < double` and `char < int`. Nullness
   plays no part.
3. If no member is applicable, the call is a compile error listing the argument types (`no form of 'pick' accepts
   ('i32')`); if several are, and none is more specific than all the others, the call is ambiguous, a compile error
   naming two of them (`call of 'meet' is ambiguous: both 'meet(Entity)' and 'meet(Named)' apply`). A name with a
   single member of the call's arity reports each wrong argument instead.

There is no boxing, so Java's boxing phase does not exist. **One difference from Java:** an `i32` never converts to
`float`, which could round it (10.5). With `real(float)` and `real(double)`, an `i32` argument therefore calls
`real(double)`, where Java would call `real(float)`; an `f32` argument still calls `real(float)`. With `wide(long)`
and `wide(double)`, an `i32` calls `wide(long)`, as in Java.

### 10.5 Java primitives

Java `int`, `float`, `boolean` and `String` are `i32`, `f32`, `bool` and `string`. Java `long`, `double`, `short`,
`byte` and `char` are not script types. A call of a Java method, or a read of a Java field, that gives one of them is
valid only

- as the argument of a **result form**, which must enclose the call or the field read directly;
- directly as an argument of a Java call, or as the value of a Java field assignment, whose type accepts it: the same
  type, or one Java widens it to without loss (below);
- for a call only, as an expression statement, which discards it. A field read is not a call, so `numbers.total;` is
  E0206, as for any other expression statement that is not a call (7).

Anywhere else, including a variable's initialiser, an operator and `print`, it is a compile error that names the
forms that convert it. The result forms convert to script types:

| Form                                    | Takes               | Result                                                   |
|-----------------------------------------|---------------------|----------------------------------------------------------|
| `i32.fromLong(e)`                       | a Java `long`       | the value; traps with `conversion out of range` unless it fits |
| `i32.wrapLong(e)`                       | a Java `long`       | its low 32 bits, as Java's `(int)`                       |
| `f32.fromDouble(e)`                     | a Java `double`     | the nearest `f32`, as Java's `(float)`                   |
| `i32.fromShort(e)`, `i32.fromByte(e)`   | a Java `short`, `byte` | the value, exactly                                    |
| `i32.fromChar(e)`                       | a Java `char`       | its code unit, exactly                                   |

Going the other way, a script value converts **implicitly** only into a Java parameter or a Java field, and only where
nothing can be lost: `i32` to `long` and `double`, `f32` to `double`; and a Java value of these types as Java widens
it, `short`, `byte` and `char` to `int`, `long`, `float` and `double`, `byte` to `short`, a `long` or `double` to its
own type. Java's other widenings (`int` to `float`, `long` to `float` or `double`) can round, and are not implicit.
The **argument forms** give the narrower Java types: `i32.toShort(x)`, `i32.toByte(x)` and `i32.toChar(x)` trap with
`conversion out of range` unless the value fits, and are valid only directly as an argument of a Java call or as the
value of a Java field assignment.

```
let ticks = i32.fromLong(clock.ticks());       // traps if it does not fit in an i32
let ratio = f32.fromDouble(stats.ratio);
stats.total = 5;                               // an i32 into a Java long field
sound.play(i32.toShort(volume));               // a Java short parameter
numbers.total = i32.fromLong(numbers.total) + 1;
```

A compound assignment of a field of one of these types (`numbers.total += 1;`) is a compile error, since its operator
would apply to the Java value: write it with a result form, as on the last line above.

### 10.6 Nullness

Each reference type in a visible member's signature, a parameter, a result or a field, is non-null or nullable:

1. the host's declaration may state it, for a result or a field (`nullable(...)`, `nonNull(...)`), which wins;
2. otherwise a JSpecify type-use annotation on that type: `@Nullable` makes it nullable, `@NonNull` non-null;
3. otherwise the type is non-null in a null-marked scope, nullable outside one. The scope is `@NullMarked` on the
   method or constructor, its class, an enclosing class, its package or its module, the nearest `@NullMarked` or
   `@NullUnmarked` winning, as JSpecify defines it; or the host's declaration of the class says `nullMarked()`.

Two exceptions to rule 3: an unannotated type variable in null-marked code (`Map.get`'s `V`) may be `null` when its
caller made it nullable, so such a result or field is nullable, and such a parameter non-null, since a script cannot
know how Java instantiated it; and the constants of an enum, like the results of constructors, are never `null`.

So without annotations or declaration, every Java reference type is nullable, the safe reading of an unannotated
API, and a host opts in to convenience with `nullMarked()`. A Java `String` follows the same rules: a nullable one is a
`string?`. The engine reads the annotations by their names, through reflection, when it is built: JSpecify must be
present at run time for that, in the class loader of the declared class; without it every type counts as
unannotated.

A nullable parameter accepts `T`, `T?` and `null`; a non-null one accepts only `T`, so a script cannot pass `null`
where Java said it must not. A nullable result is a `T?`, tested with `if let`. A non-null result, and a non-null
field read, is checked right after the call or the read: a `null` there traps with `java returned null` at that
line, so it never travels into script code.

### 10.7 Exceptions

A `java.lang.Exception` thrown by a Java method or constructor **traps** with `java exception` at the line of the
call (the line of the method's name, in a chain split over lines), whose cause is the exception, unless the host
mapped it to a result. A trap raised by script code that the Java method called back passes through the Java call
unchanged. JVM errors (`Error`) are not caught: they reach the host as they are, except a stack overflow, which
becomes the `call depth exceeded` trap (15). Reading or writing a field cannot throw an exception.

**Mapped exceptions.** The host can map an exception type, with its subclasses, to a result for a method or
constructor (every overload of a name, or one overload). A call of it then has the type `Result<T, E>`:

- `T` is the method's result type; a method without a result gives no value, so its success can only be `Ok(_)`;
- `E` is the first declared class on the superclass chain of the mapped exception type that is a supertype of every
  exception type mapped for that method, or else `string`: the exception's message, or the simple name of its class
  when it has no message (an exception thrown while reading the message traps as `java exception`).

A mapped exception that is thrown is an `Err`; any other exception still traps. A `Result` is matched with
`if let Ok(...)` and `if let Err(...)` (8.4):

```
if let Ok(amount) = Numbers.parse(text) {        // parse maps NumberFormatException
    gold += amount;
} else {
    print("not a number");
}
if let Err(problem) = Route.parse(orders) {
    print(problem);
}
```

**Restrictions until M4.** `Result` becomes an ordinary value with M4's sum types. Until then a `Result` can only be
**the scrutinee of an `if let`, directly**: storing it, passing it, returning it, using it as an operand or a
receiver, and discarding it as a statement are compile errors, so a script always handles a mapped exception, which
is an expected failure.

When a mapped exception is caught, the JVM drops the values pending on the operand stack, so an `if let` over a
`Result` is also allowed only where nothing is pending: a statement (of a function, of the top level, of a block), a
condition or branch of an `if` or `while`, the body or a bound of a `for`, the whole initialiser of a local, the whole
value of a `return` or of a plain `=` assignment to a local, and a statement of a block or `if` used as a value in one
of those places. Anywhere else (an operand, an argument, a receiver, an interpolation, a compound assignment, the
value of an assignment to a module or global variable or a field, a module variable's initialiser, an argument of
`print` or of a conversion) it is a compile error: assign it to a local first. An `if let` over a nullable value is
allowed everywhere.

```
let parsed = if let Ok(n) = Numbers.parse(text) { n } else { 0 };   // allowed: the whole initialiser of a local
print(1 + parsed);                                                  // not 1 + if let ...
```

**Both outcomes of one call need M4.** An `if let` tests one variant, and its `else` has no access to the other's
value: a script that needs the value on success and the error on failure calls the method twice, as
`if let Ok(...) = ... { } else if let Err(...) = ... { }`, and the method's side effects then run twice. M4's
`match` handles both on one call. Until then, hosts should map exceptions on methods that are safe to call twice, such
as parsers without side effects.

A trapped Java call leaves the VM as every trap does (15): what the script wrote before stays, and what the Java
method did before throwing is the host's to undo.

### 10.8 What scripts cannot reach

**Reflection, class loading and method handles.** A member whose signature mentions `Class`, `ClassLoader` or a
subclass, `Module`, `ModuleLayer`, `Package`, `StackWalker`, or a type of `java.lang.reflect`, `java.lang.invoke`,
`java.lang.constant` or `java.lang.runtime` (or an array of one) is never visible, and the host cannot declare those
classes. A value of such a type can still reach a script from a method that returns `Object`, as an opaque value,
with no members. Everything else is the host's choice: declaring `System` exposes `System.exit`, as the host asked.

**Unsafe generic parameters.** Erasure is sound for results but not for inputs: `List.add(E)` erases to
`add(Object)`, through which a script could put a `string` into the host's `List<Monster>`, and the host would fail
later, in its own code. So a method or constructor is not visible when a parameter's generic type mentions a type
variable of its class (`E`, `List<E>`, `E[]`), contains a parameterized type with a type argument other than an
unbounded `?` (`List<Monster>`), uses a type variable of the method that also appears in another parameter or the
result (`T` in `<T> void set(Key<T> key, T value)`), or uses a type variable whose bound is unsafe by these rules
(`<L extends List<Monster>> void add(L list)`, and `<T extends Comparable<T>>`). A field whose type is unsafe by the
same rules can be read but not assigned. A type variable of the method used once, with a safe bound, is safe
(`<T> void log(T value)`). A host whose generic API accepts any value opts in with `allowErasedParameters()`, for
every value seen as that class: a script can widen a value of a declared subclass to it and use those members there.

### 10.9 Records *(M4)*

A struct mapped to a Java record converts at the call boundary in both directions ([design 4.1](../design/04-data-layout.md)). In M3 a declared
record is a declared class like any other, whose accessors are its methods.
