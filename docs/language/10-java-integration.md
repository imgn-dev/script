## 10. Java integration *(M3)*

Scripts use the Java classes the host declares on the engine (`Engine.Builder.declareClass`, [design 5.15](../design/05-15-declared-java-classes.md)) as
native types: compiled code constructs their objects, calls their methods and reads and writes their fields with the
JVM instructions Java code would use, without reflection or boxing. Nothing else of Java is reachable.

*(after M10)* A host may also declare classes, enums, records and interfaces that are not public, or whose package its
module does not export, through a lookup that can access them (`Engine.Builder.lookup`,
[design 5.15](../design/05-15-declared-java-classes.md)). Scripts see no difference: the same rules give the same
members, the public ones, and compiled code reaches them through method handles in place of the instructions it
cannot name.

### 10.1 Declared classes

Only the classes the host declared on the engine are visible, under the name the host chose, by default the simple class
name. Scripts cannot write a fully qualified Java name; there is no syntax for it. A class name is used in three places:
as a **type** (`let target: Monster? = null;`), in **`new`** (`new Monster(3)`), and as the receiver of a **static
member** (`Monster.create()`, `Direction.NORTH`). Type names are looked up among the built-in types, then the declared
classes; *(M4)* the module's own structs and sum types come before the declared classes and the engine's struct types
(10.9), and hide them. As a receiver, the name follows the ordinary lookup of 11.1, so a local named `Monster` hides the
class's static members, as it would hide a global; the class remains usable as a type and in `new`. A class name is not
a value (`'Monster' is a class, not a value`) and cannot be assigned. It takes a one-segment path of the global scope,
so no global definition can have that name or extend it (11.1).

By default a script sees every public member of a declared class, as section 10.3 defines them. The host can narrow
that to a selection (`expose`) or remove members (`hide`), by name or one overload exactly. A hidden member is hidden
**through that class's type** only: a member that `Hero` hides but its declared superclass `Entity` exposes is still
callable on a value of type `Entity`, and Java's virtual dispatch then runs `Hero`'s implementation.

*(after M10)* **Engines that show only exposed members.** A host can build its engine to deny by default
(`exposedMembersOnly`): every declaration is then a selection, even one that exposes nothing, so a script sees only
the members the host exposed, by name (every overload of it, and a field of that name; `new` for the constructors) or
one overload exactly. A member inherited from a declared supertype is seen through a subclass only if both classes'
declarations expose it; an enum's constants are static fields, exposed by name (`declareEnum` exposes them all); a
class that exposes nothing is still a type, which scripts name, hold and pass. A member that is not exposed is, to a
script, a member the class does not have: `'Hero' has no member 'tag'` (E0230), and `new` of a class whose
constructors are not exposed is E0251. The records that stand for structs (10.9) and mapped enums are not declared
classes: their fields and variants are always there.

*(after M10)* **What the engine lists.** The host can list everything a script reaches, from the same data the
checker uses (`Engine.definitions()`, [design 5.15](../design/05-15-declared-java-classes.md)): for each declared
class its constructors, methods and fields as this chapter defines them, with their script types and nullness, and the
descriptions the host gave them. A description is documentation only: it changes neither what scripts see nor what
they compile to.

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
parameter is opaque, held and passed back but never indexed (*(M5)* `cannot index a value of type '<opaque
com.example.Hero[]>'`), and has no `length`. A variable-arity method is an ordinary method whose last parameter is an
array, so a script can only pass it an array that came from Java. Hosts expose data through methods, or *(M5)* as host
arrays (10.10). A host function's array parameter is another matter: it takes a script collection, copied (10.13).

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
- The constants of a Java enum are its static fields, never `null`, and compare with `==`. *(M4)* A constant whose name
  is a keyword or holds a `$` cannot be written, so a `match` on its enum needs a catch-all (8.3).
- A field can be assigned unless it is `final`, or read-only because its type mentions a type variable or a
  parameterized type (10.8) or is a class scripts cannot access. An object is shared, not copied: a field assigned
  through a `let` variable or a parameter is the object's field, which every holder of the object, Java included,
  sees.
- A value of a nullable type `T?` has no members until it is tested with `if let` (8.4) or *(M4)* `match` (8.1), which
  gives it the type `T`.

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

There is no boxing, so Java's boxing phase does not exist. **Two differences from Java:** an `i32` never converts to
`float`, which could round it, nor to `long`, which is `i64`, the other integer type (10.5). With `real(float)` and
`real(double)`, an `i32` argument therefore calls `real(double)`, where Java would call `real(float)`; an `f32` argument
still calls `real(float)`. With `wide(long)` and `wide(double)`, an `i32` argument calls `wide(double)`, where Java
would call `wide(long)`; an `i64` argument calls `wide(long)`, and `wide(i64(n))` chooses it for an `i32` `n`.

*(M6)* A function argument is applicable to a parameter whose type is a functional interface of the function's type,
and a lambda without parameter types takes them from the parameter every candidate of the arity shares (10.11).

### 10.5 Java primitives

Java `int`, `long`, `float`, `boolean` and `String` are `i32`, `i64`, `f32`, `bool` and `string`, wherever they appear:
a `long` parameter takes an `i64`, a `long` result or field read is an `i64`, and a `long` field is an `i64` place,
which a compound assignment changes (`numbers.total += 1i64;`). They cross unboxed, as the JVM passes them. The boxed
classes `Integer`, `Long`, `Float`, `Boolean` and the others cannot be declared: there is no boxing, so a `Long` result
is an opaque value (10.2), which a script holds and passes back to Java but never reads as an `i64`.

Java `double`, `short`, `byte` and `char` are not script types. A call of a Java method, or a read of a Java field,
that gives one of them is valid only

- as the argument of a **result form**, which must enclose the call or the field read directly;
- directly as an argument of a Java call, or as the value of a Java field assignment, whose type accepts it: the same
  type, or one Java widens it to without loss (below);
- for a call only, as an expression statement, which discards it. A field read is not a call, so `numbers.total;` is
  E0206, as for any other expression statement that is not a call (7).

Anywhere else, including a variable's initialiser, an operator and `print`, it is a compile error that names the
forms that convert it. The result forms convert to script types:

| Form                                    | Takes               | Result                                                   |
|-----------------------------------------|---------------------|----------------------------------------------------------|
| `f32.fromDouble(e)`                     | a Java `double`     | the nearest `f32`, as Java's `(float)`                   |
| `i32.fromShort(e)`, `i32.fromByte(e)`   | a Java `short`, `byte` | the value, exactly                                    |
| `i32.fromChar(e)`                       | a Java `char`       | its code unit, exactly                                   |

Going the other way, a script value converts **implicitly** only into a Java parameter or a Java field, and only where
nothing can be lost: `i32` and `f32` to `double`; and a Java value of these types as Java widens it, `short`, `byte`
and `char` to `int`, `long`, `float` and `double`, `byte` to `short`, a `double` to its own type. Java's other
widenings are not implicit: `int` to `float`, `long` to `float` or `double` can round, and `int` to `long` would mix
the two integer types, which scripts convert explicitly everywhere else (6.8): `i64(n)` gives the `i64` of an `i32`,
and `i32(x)` (which traps with `conversion out of range` unless it fits) or `i32.wrap(x)` (its low 32 bits, as Java's
`(int)`) the `i32` of an `i64`. The **argument forms** give the narrower Java types: `i32.toShort(x)`,
`i32.toByte(x)` and `i32.toChar(x)` trap with `conversion out of range` unless the value fits, and are valid only
directly as an argument of a Java call or as the value of a Java field assignment.

```
let ticks = clock.ticks();                     // a Java long: an i64
let slot = i32(ticks % 64i64);                 // traps if it does not fit in an i32
let ratio = f32.fromDouble(stats.ratio);
stats.total = i64(count);                      // an i32 count into a Java long field
stats.ratio = 5;                               // an i32 into a Java double field
sound.play(i32.toShort(volume));               // a Java short parameter
numbers.total += 1i64;                         // a Java long field is an i64 place
```

A compound assignment of a field of a type that is not a script type (`numbers.ratio *= 2.0;`) is a compile error,
since its operator would apply to the Java value: read it with a result form and assign the result instead.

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

A nullable parameter accepts `T`, `T?` and `null`; a non-null one accepts only `T`, so a script cannot pass `null` where
Java said it must not. A nullable result is a `T?`, tested with `if let` or `match`; *(M4)* a nullable record is an
`Option` of its struct instead (10.9). A non-null result, and a non-null field read, is checked right after the call or
the read: a `null` there traps with `java returned null` at that line, so it never travels into script code.

### 10.7 Exceptions

A `java.lang.Exception` thrown by a Java method or constructor **traps** with `java exception` at the line of the
call (the line of the method's name, in a chain split over lines), whose cause is the exception, unless the host
mapped it to a result. The trap's message names the exception, its class and its message: `java exception:
java.io.IOException: disk full`, unless the host named the exception's type, or a supertype of it, for its message alone
(15). A trap raised by script code that the Java method called back passes through the Java call
unchanged. JVM errors (`Error`) are not caught: they reach the host as they are, except a stack overflow, which
becomes the `call depth exceeded` trap (15). Reading or writing a field cannot throw an exception.

**Mapped exceptions.** The host can map an exception type, with its subclasses, to a result for a method or
constructor (every overload of a name, or one overload). A call of it then has the type `Result<T, E>`:

- `T` is the method's result type, `i64` for a `long`; *(M4)* a method without a result gives `()` (5.6), so its
  success is matched with `Ok()` or `Ok(_)`. A method whose result is not a script type (`double`, `short`, `byte`,
  `char`, 10.5) cannot be mapped: the host's declaration fails, since a result form must enclose the call itself;
- `E` is the first declared class on the superclass chain of the mapped exception type that is a supertype of every
  exception type mapped for that method, or else `string`: the exception's message, or the simple name of its class
  when it has no message (an exception thrown while reading the message traps as `java exception`).

A mapped exception that is thrown is an `Err`; any other exception still traps. *(M4)* The `Result` is an ordinary
value (5.6), with no restriction on where the call stands: a `match` handles both outcomes of one call, an `if let`
one of them, and the value can be stored, passed, returned and compared like any other:

```
match Numbers.parse(text) {                     // parse maps NumberFormatException
    Ok(amount) => { gold += amount; }
    Err(problem) => print(problem),
}
if let Err(problem) = Route.parse(orders) {
    print(problem);
}
let found = quests.find(name);                  // stored, and matched later
```

- A mapped exception is an expected failure, which the script handles: a call whose `Result` is discarded as a statement
  is a compile error (`the result of 'find' is discarded; it can fail with NotFoundException`), and a local holding a
  `Result` that is never read gets a warning (7). `let _ = quests.find(name);` ignores the error on purpose.
- A `string` error is the exception's message, read when the `Result` is stored, passed or bound whole, or when a
  pattern tests or binds the error. A `match` or `if let` directly over the call that never looks inside `Err`
  (`Err(_) => ...`, or `if let Ok(n) = ...`), and `let _ = ...`, do not read it: an exception whose message cannot be
  read then traps only when the message is needed.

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

A host can give scripts its Java records as **struct values**: a script works on them as on its own structs (5.4),
and they cross to Java and back by copy.

```java
Engine.builder()
    .declareStruct(Stats.class)                 // the struct 'Stats': its fields are the record's components
    .declareStruct(SpawnPoint.class, "Spawn")   // the struct 'Spawn'
    .mapRecord(Position.class, "vec3")          // Position(float x, float y, float z) is a vec3
    .declareClass(Hero.class)                   // whose methods take and return Position and Stats
```

- `declareStruct` makes a record an **engine struct type**: a struct of every module and snippet of the engine's VMs,
  named by the record's simple name or the name given, whose fields are the record's components, in order. Scripts
  build it with a construction (`Stats { hp: 10, mana: 5 }`), never with `new`. A type a module declares with the same
  name hides it in that module.
- `mapRecord` maps another record to an existing struct: a vector type, `quat`, or a struct declared with
  `declareStruct`. Its components match the struct's fields exactly, in name, order and type. Several records may map
  to one struct, so a host can keep its own vector class, or use two libraries' ones.
- A component's type is `int`, `long`, `float`, `boolean` or `String` (`i32`, `i64`, `f32`, `bool`, and `string` or
  `string?` by the nullness rules of 10.6), a declared class or Java enum (`T` or `T?`), or a record declared or mapped
  as a struct (its struct, or an `Option` of it when nullable). A component's name is its field's, so it must be an
  identifier that is not a keyword (3.2): a component named `match`, or with a `$`, is rejected. The limits of 5.4 hold.
  A record class is declared once: as a class, as a struct or as a mapping. The engine checks all this when it is built.
- A struct's **primary record** is the record of its `declareStruct`, or for a vector type or `quat` the first record
  mapped to it. The host receives and gives that record where it names no record class: `vm.call`, `vm.function` and
  the untyped `vm.evaluate` (below, 11.2). A typed snippet (11.2) and a struct global variable (11.1) name their
  record, which may be any record declared or mapped to the struct.

**Records are not classes to scripts.** A record declared or mapped as a struct is never a Java class type in scripts:
`new Position(1.0, 2.0, 3.0)` and the type pattern `Position p` name an unknown type, and none of the record's methods
is visible. Scripts see only its struct.

**Crossing.** Wherever the signature of a visible Java member, or of a host function, names such a record, scripts
see its struct:

- **from Java** (a result, a field read): the record's accessors are called, one per component, at every depth, and
  the struct holds their values. Nothing is allocated.
- **to Java** (an argument, a field write): a new record is built through its canonical constructor, nested records
  first. This is the one place a struct allocates: one record per struct and nested struct, per crossing. A host that
  wants to avoid it offers methods with primitive parameters. Java calls and fields of primitives, `long`s, strings
  and references allocate nothing.

```
let probe = new Probe();
probe.moveTo(vec3(1.0, 2.0, 3.0));        // Probe.moveTo(Position) receives a new Position
let position = probe.position();          // Probe.position() returns a Position: a vec3 in the script
print(position.y);
```

A record's constructor and accessors are Java code: an exception one of them throws traps with `java exception` at the
line of the script call (15). A record that is `null` where Java declares it non-null, the record itself or one of
its components, traps with `java returned null` there.

**Nullable records.** A record type in a position that may be `null` (10.6) is an `Option` of its struct in scripts:
from Java, `null` is `None` and a record is `Some` of its struct; to Java, `None` is `null` and `Some(s)` a new record.
A Java parameter or field of such a type also accepts a plain struct, as `Some` of it (4.3). A nullable record
component is a field of type `Option<S>`.

```
probe.aim(None);                          // Probe.aim(@Nullable Position)
probe.aim(vec3(1.0, 2.0, 3.0));           // the same as Some(vec3(1.0, 2.0, 3.0))
match probe.maybePosition(true) {         // returns @Nullable Position
    Some(position) => print(position),
    None => print("nowhere"),
}
```

**Fields read from Java.** A struct read from a Java field is a copy of the record the field holds, so its fields are
not places: `settings.origin.x = 1.0;` is a compile error (`cannot assign to a field of 'vec3', a struct read from
Java; assign the whole value`), and so is `settings.origin.x += 1.0;`. Assign the whole field, which builds a new
record: `settings.origin = vec3(1.0, settings.origin.y, settings.origin.z);` or `settings.origin += v;`.

**Overloads.** Overload resolution (10.4) treats a record parameter as its struct: two overloads that differ only by
two records mapped to `vec3` are ambiguous for a `vec3` argument.

**The host's side.** The host calls an exported function (`vm.function`, `vm.call`) whose parameters and result are
scalar types, declared classes or structs with a primary record, passing and receiving the primary records, and one
whose signature holds a collection, an `Option` or an enum without fields, converting them (10.13). An exported
function whose signature holds a sum type with fields, a `Result`, a function type, a struct declared by a script, or a
struct without a primary record (a vector type no record is mapped to) cannot be called by the host, which gets an
`IllegalArgumentException` naming the type; scripts still call it. Host functions take and return records (11.1),
snippets return them (11.2), and global variables may hold them (11.1).

### 10.10 Host arrays *(M5, M7)*

A host can give scripts an `Array` whose elements live in its own primitive arrays, one array per value of the element
type, so that scripts and the host work on the same data in place, with no copy and no object per element on either
side:

```java
Engine engine = Engine.builder()
    .mapRecord(Vector.class, "vec2")                // record Vector(float x, float y)
    .declareStruct(Spark.class)                     // record Spark(Vector position, Vector velocity, boolean alive)
    .declareHostArray("particles", ScriptType.of(Spark.class))
    .build();
Vm vm = engine.newVm(printSink);
HostArray particles = vm.hostArray("particles");
particles.columns();          // position.x float[], position.y float[], velocity.x ..., alive boolean[]
particles.bind(count, xs, ys, vxs, vys, alive);    // the host's arrays, in column order
particles.setLength(count + 1);                     // after the host filled one more entry of every array
```

```
for var p in particles {
    p.position += p.velocity * dt;
}
```

- **Declaring.** `Engine.Builder.declareHostArray(name, elementType)` declares a host array, an engine definition that
  every VM of the engine has, at the path `name` of the global scope (11.1). The element type is `ScriptType.I32`,
  `I64`, `F32`, `BOOL`, or `ScriptType.of(R)` for a record `R` declared or mapped as a struct (10.9) whose components
  are, at any depth, `int`, `long`, `float`, `boolean` or records of the same kind, none nullable. A `String` or class
  component, a nullable record component (an `Option` in scripts, whose tag no host array could validate) and a record
  without components are refused with an `IllegalArgumentException` naming the component, when the engine is built. The
  nullness rules of 10.6 apply to the components: outside a null-marked scope, a record component of a record type is
  nullable, and refused, unless it is annotated `@NonNull`.
- **Columns.** `HostArray.columns()` lists one `HostColumn(name, arrayClass)` per value of the element type, in the
  order of the record's components, nested records flattened: the names are the paths of the values (`position.x`,
  `alive`), or `value` for an `i32`, `i64`, `f32` or `bool` element; the classes are `int[].class`, `long[].class`,
  `float[].class` and `boolean[].class`.
- **Binding.** `vm.hostArray(name)` gives the VM's handle, the same at each call, of length 0 until the host binds
  arrays. `bind(length, arrays...)` binds one array per column, in column order, and the length scripts see;
  `setLength(length)` changes only the length. Both check everything before they change anything, and throw an
  `IllegalArgumentException` naming the column for a missing, `null` or wrongly typed array, an array given twice or
  bound to another host array of the VM, or a length that is negative or beyond an array's length. Nothing is copied,
  and the contents need no check: every `int`, `long`, `float` and `boolean` is a valid script value.
- **While scripts run.** The arrays stay the host's: the host reads and writes them whenever it runs on the VM's
  thread, between calls or in a host function a script calls, and the script sees those writes. `bind` and
  `setLength` called from a host function throw an `IllegalStateException` while a script loop iterates the host
  array or a call or loop has borrowed it (9.6), since the loop and the borrower would see the columns or the length
  change under them; the script then traps with `java exception`. A host that binds the same arrays in two VMs on two
  threads makes its own data race.
- **In scripts**, a host array is an `Array<T>` whose elements are places and whose name cannot be assigned (9.7).
  Every module and snippet of the VM sees it. `vm.variable` refuses its name.
- *(M7)* **Saves.** A host array's contents are the host's and are not saved with the VM, unless the engine opts it in
  with `Engine.Builder.saveHostArray(name)`: a save then holds its length and each column by name, and a restore copies
  them into the arrays the host bound before `restore`, which must be at least that long, and sets the length ([design
  5.17](../design/05-17-host-arrays.md)). A saved `int[]` column restores into a `long[]` column of the same name, each
  value widened, as a saved `i32` widens to an `i64` elsewhere in a restore. A hot reload never touches host arrays.

### 10.11 Functions as Java callbacks *(M6)*

A script function crosses to Java wherever a declared class `I` is expected and `I` is a **functional interface the host
can implement**: an argument of a Java method or constructor, an argument of a host function (11.1), and the value
assigned to a Java field of type `I`. `I` is a public interface that is not sealed, has exactly one abstract method
(methods matching a public method of `Object` do not count), and is in a package its module exports, or one that a
lookup given to the engine opens, the rule `vm.function` follows. Java receives an object implementing `I` whose method
calls the function:

```
fn bury(name: string) -> fn() {
    return fn() => print("${name} is buried");
}

let goblin = new Creature("goblin");
goblin.onDeath = bury(goblin.name());     // onDeath: a field of the interface Callback, 'void run()'
Callbacks.runNow(fn() => print("now"));   // runNow(Callback)
print(Callbacks.check(fn(x) => x > 3, 5));  // check(IntCheck, int), 'boolean test(int)': true
```

**Types.** The method's types must map **exactly** to the function's: `int` to `i32`, `long` to `i64`, `float` to `f32`,
`boolean` to `bool`, `String` to `string`, a declared class to itself, a record declared or mapped as a struct (10.9) to
that struct, and `void` to no result. So `IntCheck` is `fn(i32) -> bool` and the JDK's `LongUnaryOperator` is `fn(i64)
-> i64`; a value of the interface's type, a named function or a lambda, passes; a value of another type is a type
mismatch (`expected a value of type 'fn(i32) -> bool', found 'fn(i32) -> i32'`). An interface whose method has another
type, or that the host cannot implement, takes no function: `a function of type 'fn(f32) -> f32' cannot be passed as
'DoubleUnaryOperator': its method takes 'double'`, `... returns 'double'`, `... as 'TwoMethods': it is not a functional
interface the host can implement`, and a method whose parameters take more than 243 slots, a `long` taking two and any
other parameter one. A generic interface is seen after erasure (10.2): the method of `Predicate<Creature>` is
`test(Object)`, which maps only if the engine declares `Object` (`... its method takes 'Object', which the engine does
not declare`). A host offers callbacks through interfaces of its own, with exact types, as it offers host functions.

A lambda without parameter types takes them from the method. Overload resolution (10.4) applies a candidate whose
parameter is an interface of the function's type; a lambda without parameter types takes them from the parameter that
every candidate of the call's arity has at its position, and is a compile error when they differ (`the parameter types
of this lambda cannot be inferred; ...`).

**What Java holds.** Java never holds the script's function value itself, but a **frozen copy**: the values the function
captured are copied once, when it crosses, so nothing the VM does afterwards changes what Java calls, and nothing Java
keeps changes the VM. Module and global variables are read as they are at each call. Passing a named function, a lambda
that captures nothing or a published function to the same interface again gives the same object, so a Java API that
removes a listener by identity works with them; a capturing lambda gives a new object at each crossing, which allocates.
*(M7)* After a hot reload, what Java holds of a named function or of a lambda whose body did not change runs the new
code, through the same object; if the function is gone, its layout changed, or the lambda's body changed, it is retired,
and calling it traps with `function unavailable`. A restored VM is a new VM: Java holds nothing of it until the host
takes callbacks from it again.

**Calls.** Java's call of the interface method enters the VM as the host's calls do: on the VM's thread only, never
while another call into the VM runs on another thread. A call that Java makes while a script runs, such as a Java
method calling back a function it was given, is a nested call (15). A trap in the function ends that call and reaches
the Java caller as the host's `ScriptTrap`; if the Java code catches it, the script that called Java goes on. A
`null` argument for a `String`, declared class or record parameter is a `NullPointerException` to the Java caller,
naming the parameter, and an exception thrown by a record's accessor or constructor while the arguments or the result
cross reaches the Java caller as it is. A function of a module whose installation failed traps with `function
unavailable` (section 2). A Java API that calls its callback on another thread (an executor, a UI toolkit) must be
given a function that hands the work back to the game thread through the host's own means.

A Java object that implements a functional interface and comes back from Java is a Java object: scripts call its method,
and it is never a function value.

### 10.12 Java values in saves *(M7)*

A save holds the script state of a VM ([design 5.13](../design/05-13-serialization-and-hot-reload.md)): Java objects
in that state, wherever they are (module variables, collection elements, struct fields, captures), and host variables
are saved as follows.

- **Codecs.** An object of a Java class is saved only through a **codec** the host registers on the engine for its
  class: `Engine.Builder.declareCodec(name, type, codec)`, a `ValueCodec` that writes the object to a `DataOutput` and
  reads it back from a `DataInput`. The save holds the codec's name, not the class's, so a class can be renamed and old
  saves keep loading. An object takes the codec of its class, else of its nearest superclass with one, else of the
  first interface with one. A codec writes only primitives, strings and bytes, never other VM values: a host whose
  objects refer to each other writes identifiers and resolves them when it reads. A codec should begin its bytes with
  a version number of its own, so that it can change its encoding and still read old saves.
- **Enums.** A constant of a declared enum class without a codec is saved by its name, and restored as the constant of
  that name in the declared class.
- **Identity.** Each object is written once: two variables holding the same object hold one object after a restore,
  and two equal objects stay two. `null` needs no codec.
- **Without a codec**, saving fails with an `IllegalStateException` naming the object's class and where it is held
  (`cannot save: no codec for com.example.Monster at 'combat.target'`); the save is not made, and the scripts are not
  told.
- **Host variables** (11.1). A writable host variable of a type a script value has (`i32`, `i64`, `f32`, `bool`,
  `string`, their nullable forms, a struct whose record has no Java-typed field) is saved with its value, and a restore
  writes the value into the restoring VM's variable of the same path and type. One of a Java class type is a
  **binding**: the save holds its path and type only, and a restore keeps the value the restoring host gave it, after
  checking that the variable still exists with that type. Read-only host variables, constants and host functions are not
  saved: the host defines them again before it restores.

### 10.13 Script content in the host

A game often declares its content in scripts, a table of monsters for example, and reads it from Java. The host reads
the **exported** constants and module variables of an installed module (`Vm.value`), calls exported functions whose
signatures hold collections, `Option`s and enums (`vm.function`, `vm.call`), passes nothing but copies, and finds every
export with its type and the location of its declaration ([design 5.19](../design/05-19-host-values.md)):

```
export struct Loot { gold: i32 }
export const SKELETON: MonsterDef = MonsterDef { name: "skeleton", health: 30 };
export let spawnRates: Array<i32> = [3, 1, 4];
export let boss: Option<MonsterDef> = None;
const HIDDEN = 7;
```

The host reads `SKELETON` as its record, `spawnRates` as an `int[]` or an unmodifiable list, `boss` as an empty
`Optional`; it cannot read `HIDDEN`, which the module does not export, nor `Loot`, a type. `export` is the module's
whole interface, to the host as to other modules (11.3), so a declaration a module keeps to itself can change or go
away in a reload without breaking the host. A value read after a reload or a restore is the module's current one.

**What crosses.** Each value reaches Java as a new object, never a view of the VM's data, so later changes by the script
do not show in what the host holds:

| Script type                    | Java                                                                                     |
|--------------------------------|------------------------------------------------------------------------------------------|
| `i32`, `i64`, `f32`, `bool`    | `Integer`, `Long`, `Float`, `Boolean`, or `int`, `long`, `float`, `boolean` in a method  |
| `string`, a declared class     | the object; `null` for the `null` of a nullable type                                      |
| a struct with a record (10.9)  | a new record                                                                             |
| `List<T>`, `Array<T>`          | an unmodifiable `List`, or a new Java array (`int[]`, `String[]`, `MonsterDef[]`, `int[][]`) |
| `Map<K, V>`                    | an unmodifiable `SequencedMap` in the map's order; the host never passes a map            |
| `Option<T>`                    | `Optional`, `OptionalInt`, `OptionalLong`, or the payload itself with `null` for `None`   |
| an enum whose variants have no fields | the Java enum mapped to it, or the name of the variant                            |

The Java type the host asks for chooses among the forms of a row; the reader that names a class never gives `null`,
and a value a module may leave out, of a nullable type or an `Option`, is read as an `Optional` of that class
(`Vm.optionalValue`). A sum type with fields, a `Result`, a function type, a `Subscription`, a coroutine and a struct
without a record (one a module declares) do not cross: the host gets an `IllegalArgumentException` naming the type and
the reason, and scripts still use them freely. A host function takes a `List` or an `Array` as a Java array parameter,
or a `java.util.List` parameter of a host interface's method, and receives a copy for each call; it cannot return a
collection.

**Enums mapped to Java enums.** The host may map a Java enum to an enum a module declares, by the module's name and the
enum's (`Engine.Builder.mapEnum(Element.class, "monsters.Element")`). The enum's variants must then name the Java
enum's constants, all of them, in any order, and have no fields; otherwise its declaration is an error (E0298):

```
// The engine maps game.Direction, with NORTH, EAST, SOUTH and WEST, to compass.Direction.
export enum Direction { NORTH, EAST, SOUTH } // error E0298: ... it has no variant 'WEST'
```

**Locations and host errors.** Each export the host lists carries the location of its name, so the host can report its
own validation error at the declaration, rendered like a compile error with the source line and carets, under a code of
its own. A host function that rejects what a script passed it throws a `HostFunctionException`: the trap then has its
message alone, at the script's line (15).
