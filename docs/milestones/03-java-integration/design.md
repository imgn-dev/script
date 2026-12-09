# Milestone 3: Java integration — design

Milestone 3 lets scripts use Java objects natively, restricted to the classes the host declares on the engine. It
delivers what the brief lists for it:

1. **declaring classes** on the engine, with their script names (section 1);
2. **member narrowing**: exposing all public members by default, or a selection (1.2);
3. **native calls and field access**: constructors, instance and static methods, instance and static fields, compiled
   to direct `new`, `invoke*` and field instructions, with overload resolution (sections 3 and 4);
4. **the leak rules**: nothing outside the declared classes reaches generated code, through signatures, inheritance,
   generics or arrays (section 2);
5. **the constant-pool enforcement test**, now aware of the engine's declared classes, with adversarial scripts
   (section 9);
6. **type mapping for the other Java primitives** (`long`, `double`, `short`, `byte`, `char`) (4.5);
7. **the trap model for Java calls**: an exception thrown by a Java method traps, unless the host **mapped it to a
   result** for that method (section 6), and nullability at the boundary (section 5).

What LANGUAGE.md (4, 6.12, 10, 15) and DESIGN.md (5.3, 5.4, 5.6) say about M3 is the starting point. This document
records where M3 refines them; both are updated when the milestone is implemented (section 18).

**Scope cut with M4.** Patterns, `match` and the `Option`/`Result` sum types are M4. M3 needs a way to test a
nullable value and to handle a mapped exception, so it implements the smallest part of M4 that does it, with M4's
syntax and meaning, which M4 then generalises: `if let` with four pattern forms (a binding, `_`, `Ok(...)` and
`Err(...)`), the type `T?`, the literal `null` and `== null` (section 4.6), and `Result<T, E>` as the type of a call
of a method with mapped exceptions, consumable only by `if let` in M3 (6.3). Nothing M3 adds is replaced in M4.

## 1. Declaring classes

### 1.1 Engine builder

```java
var engine = Engine.builder()
        .declareClass(Monster.class)                              // name "Monster", every public member
        .declareClass(Inventory.class, inventory -> inventory
                .name("Bag")                                      // scripts write Bag
                .hide("clear")                                    // every overload of clear
                .mapException("parse", NumberFormatException.class))
        .declareClass(Settings.class, settings -> settings.expose("volume", "new"))
        .build();
```

New public API (`@since 0.1.0`; the project is unreleased):

```java
public static final class Builder {                       // Engine.Builder
    public Builder declareClass(Class<?> type);
    public Builder declareClass(Class<?> type, Consumer<ClassDeclaration> configuration);
}

public final class ClassDeclaration {                     // new; configured inside declareClass only
    public ClassDeclaration name(String scriptName);      // default: the class's simple name
    public ClassDeclaration expose(String... memberNames);
    public ClassDeclaration expose(Member... members);    // one field, method or constructor exactly
    public ClassDeclaration hide(String... memberNames);
    public ClassDeclaration hide(Member... members);      // java.lang.reflect.Member: one field, method or constructor
    public ClassDeclaration nullMarked();                 // 5.1
    public ClassDeclaration nullable(String... memberNames);  // 5.1: results and field types
    public ClassDeclaration nonNull(String... memberNames);
    public ClassDeclaration mapException(String methodName, Class<? extends Exception> exceptionType);
    public ClassDeclaration mapException(Member method, Class<? extends Exception> exceptionType);  // one overload
    public ClassDeclaration allowErasedParameters();     // 2.1: parameters typed by the class's type variables
}

public final class ScriptType {
    public static ScriptType of(Class<?> declaredClass);  // new: a declared Java class
    public ScriptType nullable();                         // new: T? for a Java class type or string
    public boolean isNullable();                          // new
}
```

A `ClassDeclaration` is valid only during the `configuration` call; using it afterwards throws
`IllegalStateException`. Members are named by their Java name; `"new"` names the constructors. A name covers every
overload and both a field and methods of that name. `expose` narrows the class to the named members (several calls
add up); `hide` removes members, by name or one `Member` exactly, and wins over `expose`. Naming a member the class
does not have as a public member, or a `Member` of another class, is an `IllegalArgumentException`, so a typo cannot
silently expose or keep a member.

### 1.2 What is checked when a class is declared

`declareClass` checks, and throws `IllegalArgumentException` saying why, that the class:

- is a public class, interface, enum or record, top level or a public static nested class (a non-static inner class
  is accepted too: its constructors take the outer instance as their first parameter, as in reflection);
- is not an array, a primitive, `void`, `String`, a boxed primitive class (those are script types or would make a
  second `i32`), `java.lang.Object` (it would make `wait`, `notify` and the identity `hashCode` and `toString` members
  of every declared class: a frozen game thread, and results that differ between runs), nor a **forbidden type**
  (2.3);
- is in a package that its module exports to the unnamed modules of script class loaders: unconditionally, or to
  all unnamed modules (`--add-exports`/`--add-opens ...=ALL-UNNAMED`). The check is
  `module.isExported(packageName, probeModule)` where `probeModule` is the unnamed module of a class loader, so it
  states exactly the access the generated code needs (DESIGN.md 5.3). M2's host-interface check stays as it is
  (exported to everyone): host interfaces are reached through `MethodHandles.publicLookup()`, which needs exactly
  that;
- has a script name that is an identifier, not a keyword, not a predeclared name (so `java.util.List` must be renamed,
  since `List` is the built-in collection), and not the name of another declared class;
- is not declared twice on the builder.

The script name is also a path of the engine's global scope (1.4), so it must not conflict with the builder's
constants and functions: `IllegalStateException`, as for any conflicting engine definition (M2).

The member model (section 2) is computed at `build()`, since it depends on the whole set of declared classes; the
engine keeps it as an immutable `JavaClasses` table (internal, `internal.java`), shared by every VM and read by the
compiler on any thread. All reflection happens at `build()`: compilation never calls into host classes. `build()`
throws `IllegalStateException` when two classes that scripts can reach, declared or boundary (2.4), or one of them
and a class of the compiler-runtime list, have the same binary name but are different `Class` objects (two mods'
`util.Handle` from two class loaders): a script class loader resolves classes by name, so it can see only one.

**Initialisation.** `build()` also initialises every declared class (`Class.forName(name, true, loader)`), on the
host's thread and at the host's depth. A class's static initialiser that fails with a `StackOverflowError` marks the
class unusable for the rest of the process, and a hostile script could otherwise recurse to near the end of the
stack and then make the first use of a declared class (M1's runtime warm-up has the same reason). A failing
initialiser makes `build()` throw the JVM's error. Boundary types are not initialised: scripts cannot construct them
or reach their static members (9.2), so only host code ever triggers their initialisation.

### 1.3 Java types in global definitions

With `ScriptType.of(Class)` and `nullable()`, the host can type its definitions with declared classes:

- **Global variables** (`vm.defineVariable`, `defineReadOnlyVariable`) of a declared class type `T` or `T?`, or of
  `string?`. The value is the object itself (`null` only for a nullable type). The cell is a new `ReferenceCell`
  (DESIGN.md 5.2); `GlobalVariable.get()` becomes `@Nullable Object` and `set(Object)` accepts `null` for a nullable
  type.
- **Host functions** (`defineFunction`, VM and engine): a parameter or return class that is a declared class maps to
  its class type, non-null. A `MethodHandle` carries no nullness, so host function types are never nullable: a `null`
  returned for any reference type traps with `java returned null` (M2 did this for `String`).
- **Host interfaces** (`vm.function`, `vm.snippet`) map declared classes the same way, non-null.
- **Snippet results**: `Engine.compileSnippet(text, ScriptType.of(Monster.class).nullable(), ...)` is allowed;
  `vm.evaluate` returns Java objects as they are.
- **Constants** stay `i32`, `f32`, `bool` and `string`: a constant is folded into the bytes, which an object cannot be.

**Values from the host are checked.** No `null` and no object of the wrong class may reach script code under a type
that excludes it, since it would surface as a raw `NullPointerException` or `ClassCastException` inside script code,
neither a trap nor a host error:

- `defineVariable`, `defineReadOnlyVariable` and `GlobalVariable.set` check the value against the type: an instance
  of the declared class (`isInstance`), and `null` only for a nullable type; otherwise `IllegalArgumentException`
  (`NullPointerException` for a `null` under a non-null type, as for M2's values);
- `vm.call` checks its boxed arguments the same way;
- the proxies of `vm.function`, and the host entries of snippets with parameters if a later milestone adds them,
  filter every reference argument with a null check that throws `NullPointerException` naming the parameter before
  entering script code (a `filterArguments` combinator in the host entry, DESIGN.md 5.6). The class of a non-null
  argument needs no check: the proxy's interface method has the declared class as its parameter type, so the JVM
  already guarantees it. This also closes M2's gap, where a host could pass a `null` `String` through a
  `vm.function` proxy; that fix starts with a test reproducing it.

A token of a class not declared on the VM's engine is an `IllegalArgumentException` where it is used. A class used by
a host function or variable must therefore be declared on the engine; on a builder, before the function that uses it.
`ScriptType.of(c).name()` is the class's Java name (`com.example.Monster`, `com.example.Monster?` when nullable): the
token belongs to no engine, and each engine may give the class another script name.

### 1.4 Names and scopes

A declared class is an **engine-level definition** of a new kind, *class*, at a one-segment path of the global scope.
So it conflicts with every other definition and namespace at that path (M2's rules), a VM cannot define `Monster` or
`Monster.x`, and, being engine-level, it is never a dependency of compiled code (DESIGN.md 5.1). A class name is used
in three places: as a **type** (`let target: Monster? = null;`), in **`new`** (`new Monster(3)`), and as the receiver
of a **static member** (`Monster.create()`, `Direction.NORTH`). Type names are looked up among the built-in types,
then the declared classes. As a value receiver, the name follows the ordinary lookup (locals, module names, global
scope), so a local named `Monster` hides the class's static members, as it would hide a global; the class remains
usable as a type and in `new`.

## 2. The Java class model

### 2.1 Visible members

For each declared class `C`, the engine computes at `build()` the **visible members**: what scripts may use, and the
exact set of member references generated code may contain for `C` (9.2). A member is visible on `C` when all hold:

1. it is public, not synthetic and not a bridge method;
2. it is **declared by a declared class**: `C` itself, or a declared supertype `D` of `C` on which it is visible
   (inherited members follow the declaration of the class that declares them, so a member `D` hides is not visible
   through `C` unless `C` redeclares it). A member declared only by an undeclared class (an undeclared superclass, an
   undeclared interface, `Object`) is not visible, even if `C` inherits it;
3. its erased signature (parameter types, result type, field type) mentions no forbidden type (2.3);
4. `C`'s declaration does not hide it, and exposes it if `C`'s declaration uses `expose`;
5. none of its parameters, and for a writable field not its type, is an unsafe erased type (below), unless the
   declaration allows them.

Methods overridden along the chain are one member (same name and erased parameter types); its result type is the
most specific one among the declared classes that declare it. Static members are visible only on the class that
declares them (as Java does for interfaces; `Sub.staticOfSuper()` is not supported). Constructors are visible on
concrete classes only. `getClass()` is never visible (rule 3: it returns `Class`), nor are `wait`, `notify` and
`notifyAll` (final in `Object`, which cannot be declared, so rule 2 already excludes them).

**What `hide` and `expose` mean.** They narrow what scripts can name **through that class's type**. They are not a
boundary on the object: a member that `C` hides but a declared supertype `D` exposes is still reachable through a
value of type `D`, and virtual dispatch then runs `C`'s implementation, as Java would. (The Javadoc also states that
public methods inherited from a package-private superclass are not visible: an undeclared class declares them, and
javac's visibility bridges are synthetic, rule 1.) A host that must keep a method
from scripts altogether hides it on every declared class that declares it (the `ClassDeclaration` Javadoc says so).

Generic members are seen after **erasure**: a type variable is its erased bound, `List<Monster>` is `List`. Varargs
methods are ordinary methods whose last parameter is an array (2.4).

**Unsafe erased types.** Erasure is sound for results (a value of the bound is what the method returns) but not for
inputs: `List.add(E)` erases to `add(Object)`, through which a script could put a `string` into the host's
`List<Monster>`, and the host would fail later, in its own code, with a `ClassCastException` outside the trap model.
The same happens through a parameterized parameter: `register(List<Monster>)` accepts the opaque `List` that
`List<String> names()` returned, and `<T> void set(Key<T> key, T value)` accepts a `Key<Health>` with a `string`. So a
parameter's generic type is **unsafe** when it:

- mentions a type variable of the member's class or of an enclosing class (`E`, `List<E>`, `E[]`);
- is, or contains, a parameterized type with a type argument other than an unbounded `?` (`List<Monster>`,
  `Map<String, ?>`), or a generic array of one;
- is a type variable of the method itself that also appears in another parameter or in the result (`T` in
  `<T> void set(Key<T>, T)`), since its other uses tie it to a type the script cannot see.

A method or constructor with an unsafe parameter is not visible, and a field whose generic type is unsafe by the
same rules is read-only. A type variable of the method that appears once (`<T> void log(T value)`) is safe: Java lets
every caller choose `T`, and nothing ties it to another type. Results are never unsafe. A host whose generic API does
accept any value opts in per class with `ClassDeclaration.allowErasedParameters()`. The adversarial scripts (9.3)
include each case.

### 2.2 Subtyping

A declared class type `C` is a subtype of a declared class type `D` when `D.isAssignableFrom(C)`: the Java hierarchy
restricted to declared classes, interfaces included. Undeclared classes in between do not matter.

### 2.3 Forbidden types

A member whose erased signature mentions any of these types, or an array of them, is never visible, and declaring
one of them is rejected (1.2):

- `java.lang.Class`, `java.lang.ClassLoader` and its subclasses, `java.lang.Module`, `java.lang.ModuleLayer`,
  `java.lang.Package`, `java.lang.StackWalker` and its nested types;
- every type of `java.lang.reflect`, `java.lang.invoke`, `java.lang.constant` and `java.lang.runtime`.

These are the types that lead to reflection, class loading or method handles (brief). Everything else is the host's
choice: declaring `System` exposes `System.exit`, as the host asked. A value of a forbidden type can still reach a
script as an opaque `Object` from a method that returns `Object` (2.4); with no members, it cannot be used.

### 2.4 Undeclared types: nearest declared supertype, or opaque

A visible member's signature may mention Java types that are not declared. Each such type `X`:

- **as a result or field type** is seen as its **nearest declared supertype**: the first declared class on `X`'s
  superclass chain; if there is none, the first declared interface found walking `X`'s interfaces (and those of its
  superclasses, nearest class first) breadth first, in declaration order. The order is deterministic and prefers the
  most specific declared superclass. If there is no declared supertype, `X` is **opaque**: a value of
  type `opaque X` (`<opaque com.example.Handle>` in diagnostics) can be held in locals (inferred from its
  initialiser, since the type cannot be written) and passed back to Java, but has no members, no `==` (3.3), cannot
  be printed or interpolated, and cannot be written as a type;
- **as a parameter type, or the type of a field being written,** accepts every script value whose Java class is
  assignable to `X` (`Object` accepts every declared class value, `string` and opaque value). A field is therefore
  read with the result mapping and written with the parameter mapping: a write of a `D` to a field of an undeclared
  class type `X` seen as `D` is a type error unless `D` is assignable to `X`, since a `putfield` of a non-`X` would
  fail verification, and one into an interface-typed field would break the host's type.

Arrays are never script types: a Java array type is always opaque, so a Java array can be passed back, never indexed
(LANGUAGE.md 10). Each opaque type is distinct by its Java class, and opaque `X` is a subtype of opaque `Y` and of
declared `D` when `Y` or `D` is assignable from `X`, so that passing one Java value to another method type-checks
exactly as Java would check it.

The set of undeclared types mentioned by visible members are the engine's **boundary types** (DESIGN.md 5.4):
generated code may name them in descriptors and class entries, never as the owner of a member reference.

**Accessibility.** A public method may return a package-private type, or one from a package its module does not
export. Generated code that names such a type in a class entry (a `checkcast` after reading a module variable of that
opaque type) fails resolution with an `IllegalAccessError` (JVMS 5.4.4), outside the trap model. So a boundary type
must be **accessible** to the script class loaders: public, and its package exported to the probe module (1.2); for
an array type, its element type. An
undeclared result type that is not accessible is seen as its nearest declared supertype, or else as the nearest
accessible undeclared supertype on its superclass chain (opaque), ending at `Object`. A member with a parameter whose
type is not accessible is not visible: no script value can have that type without a `checkcast` to it.

## 3. Types

### 3.1 New types

`internal.semantics.Type` gains:

| Type                        | Meaning                                                   | Written as      |
|-----------------------------|-----------------------------------------------------------|-----------------|
| `JavaClassType(DeclaredClass)` | a non-null reference to a declared class               | `Monster`       |
| `NullableType(Type)`        | a reference that may be `null`; only of a Java class type, an opaque type or `string` | `Monster?`, `string?` |
| `OpaqueType(Class)`         | a value of an undeclared Java type (2.4)                  | cannot be written |
| `JavaPrimitiveType(kind)`   | a Java `long`, `double`, `short`, `byte` or `char` value (4.5) | cannot be written |
| `ResultType(T, E)`          | a call of a method with mapped exceptions (6.2)           | cannot be written in M3 |
| `NullType`                  | the type of the literal `null` before it meets an expected type | cannot be written |

A type annotation (`let`, `var`, `const`, parameters, return types) may now name a declared class, and add `?` to a
class name or `string`; `i32?` and the others are a compile error (only Java values can be null).

### 3.2 Assignability

Where M2 required the exact type (an initialiser with a written type, an argument of a script or host function, an
assigned value, a returned value, a snippet result), M3 requires the value's type to be **assignable** to the expected
type: equal, or a subtype (a declared class to a declared supertype, 2.2; an opaque type, a declared class or
`string` to an opaque type assignable from its Java class, 2.4), or `T` to `T?`, or `null` to any `T?`. Every other pair is still a type error, so the script types of M2 behave exactly as
before. `if` branches and the arms of an `if let` used as a value must have the same type, or one assignable to the
other (the value has the wider type); otherwise E0211 as before. An inferred variable takes its initialiser's type;
`let x = null;` is a compile error (the type of `null` cannot be inferred).

### 3.3 Equality

`==` and `!=` on Java references compare **identity**, and only between **declared class types** (`T` or `T?`) where
one is assignable to the other: the host chose those classes, and identity is what their objects mean. They are not
defined on opaque types, nor between `string` and a reference type: the identity of value-based classes (boxed
numbers, `Optional`, `List.of`, `java.time`) and of strings depends on JVM caches, flags and interning, which would
break determinism (brief). `x == null` and `x != null` are allowed for every `T?`, opaque ones included. `string?`
compares by content, with `null` equal only to `null`; `string` and `string?` can be compared. No other operator
applies to references. `print` and interpolation take no reference type, `string?` included: a nullable string is
tested with `if let` first.

## 4. Expressions and statements

### 4.1 Construction, calls and fields

| Script                       | Meaning                                               | Bytecode                          |
|------------------------------|-------------------------------------------------------|-----------------------------------|
| `new Monster(10, "orc")`     | a visible constructor                                 | `new`, `dup`, arguments, `invokespecial <init>` |
| `monster.attack(target)`     | a visible instance method                             | `invokevirtual` / `invokeinterface` |
| `Monster.create()`           | a visible static method                               | `invokestatic`                    |
| `monster.health`             | a visible instance field                              | `getfield`                        |
| `Direction.NORTH`            | a visible static field                                | `getstatic`                       |
| `monster.health = 5;`        | a visible, non-final instance field (also `+=`...)    | `putfield`                        |
| `Settings.volume = 5;`       | a visible, non-final static field                     | `putstatic`                       |

Arguments are evaluated left to right after the receiver, as everywhere. A method whose result is `void` has no value
(used as a statement, as a host function without a result). An instance member through a class name, or a static
member through a value, is a compile error. A member on a nullable receiver (`T?`) is a compile error that says to
check it with `if let` first. An opaque value has no members.

**Places.** An assignment place (LANGUAGE.md 7) may now end with a field: a path of names whose last segments are
fields (`hero.weapon.damage = 3;`, `Settings.volume = 5;`, `player.health -= 1;` where `player` is a global
variable). Only names and fields: `getHero().health = 3;` remains a syntax error, as in M2. A compound assignment
evaluates the receiver once (the lowering stores it in a hidden local). A `final` field is not assignable (E0216,
"because it is final").

**Field reads are not cached**: each read executes the field instruction, so a script sees what Java code wrote in
between.

### 4.2 Overload resolution

A call of a Java method or constructor considers the **visible** members of that name on the receiver's type (or
the class), and resolves at compile time with Java's rules (JLS 15.12.2), restricted to the conversions of the
language:

1. **Applicable** methods: same number of parameters (no variable arity: the array parameter of a varargs method is
   opaque), and each argument assignable to its parameter (3.2), or convertible by an implicit numeric conversion
   (4.5); `null` is applicable only to nullable parameters.
2. **Most specific** among them, by JLS 15.12.2.5 over the **Java parameter types**: `m1` is more specific than
   `m2` if each parameter type of `m1` is a subtype of `m2`'s, references by `isAssignableFrom` (undeclared types
   included, so `m(String)` beats `m(Object)` and `m(Monster)` beats `m(Entity)`), primitives by JLS 4.10.1's order
   (`byte < short < int < long < float < double`, `char < int`). Only applicability is restricted to lossless
   conversions; specificity is Java's. So `m(i32)` with `m(long)` and `m(double)` picks `m(long)`, as Java does. One
   difference remains: an `i32` argument is never applicable to a `float` parameter, so with `m(float)` and
   `m(double)` the script calls `m(double)` where Java would call `m(float)`; LANGUAGE.md 10 says so.
3. No applicable method is E0238 (`no form of 'attack' accepts (string)`), as for the built-in forms; several
   maximally specific ones are the new E0244, naming two of them with their Java parameter types.

Java's boxing phase does not exist, since the language does not box. The resolved member is recorded in the bound
tree with its exact owner, name and descriptor (7.1).

### 4.3 Nullability in expressions

A value of type `T?` must be tested before its members can be used. M3 offers `if let` (4.6), `== null` and
`!= null`; there is no flow-sensitive narrowing after `!= null` (M4's `match` adds the `null` pattern). A `T?` value
can be stored, passed to nullable parameters, compared and returned.

### 4.4 Results from Java

A value a Java method or field gives back is typed from its Java type and nullness (section 5). If it is declared
non-null, the code checks it right after the call or read and traps with `java returned null` if it is `null`
(LANGUAGE.md 10), so a `null` never travels into script code under a non-null type.

### 4.5 The other Java primitives

`long`, `double`, `short`, `byte` and `char` are not script types (brief). A Java call or field read of one of them has
a `JavaPrimitiveType`, which is only valid in these positions:

- **as an argument of a result form**, which must enclose the call or field read directly (LANGUAGE.md 10):
  `i32.fromLong(e)` (traps with `conversion out of range` unless the value fits), `i32.wrapLong(e)` (keeps the low 32
  bits, `l2i`), `f32.fromDouble(e)` (rounds to nearest, `d2f`), `i32.fromShort(e)`, `i32.fromByte(e)`,
  `i32.fromChar(e)` (exact; the JVM already holds them as `int`);
- **directly as an argument of a Java call or the value of a Java field assignment**, where the parameter or field
  accepts it with an implicit conversion below;
- **as an expression statement** (the value is discarded).

Anywhere else (a variable's initialiser, an operator, `print`) it is the new E0245, which names the Java type and the
forms that convert it.

**Implicit numeric conversions** apply only into a Java parameter or field, and only where no information can be lost:
Java's widening primitive conversions (JLS 5.1.2) except `int → float`, `long → float` and `long → double`. So `i32`
goes to `long` and `double`, `f32` to `double`, and a Java `short` passes to an `int` or `long` parameter. All other
directions use the **argument forms** `i32.toShort(x)`, `i32.toByte(x)`, `i32.toChar(x)` (each traps with
`conversion out of range` unless the value fits), valid only directly as an argument of a Java call or the value of a
Java field assignment (E0250 elsewhere). LANGUAGE.md 10 allowed the implicit conversions and argument forms at calls
only; M3 extends them to field assignments, which are the same boundary.

### 4.6 `if let` (M3 subset)

```
if let monster = world.findMonster(id) {      // world.findMonster returns Monster?
    monster.flee();
} else {
    print("nothing there");
}

if let Ok(amount) = Numbers.parse(text) {     // parse maps NumberFormatException
    gold += amount;
}
if let Err(message) = Numbers.parse(text) { print(message); }
```

Grammar (LANGUAGE.md 16 already has it): `condition = head-expression | "let" , pattern , "=" , head-expression`, in
`if` statements and `if` expressions, including `else if let`. M3's patterns:

| Pattern           | Scrutinee      | Matches                          | Binds                             |
|-------------------|----------------|----------------------------------|-----------------------------------|
| `name`            | `T?`           | a non-null value                 | `name: T`                         |
| `_`               | `T?`           | a non-null value                 | nothing                           |
| `Ok(p)`           | `Result<T, E>` | the call returned                | `p` (a name or `_`) of type `T`   |
| `Err(p)`          | `Result<T, E>` | the call threw a mapped exception | `p` (a name or `_`) of type `E`  |

The binding is an immutable local whose scope is the arm's block. The parser reads a pattern as a name, `_`, or a
name followed by one parenthesised pattern; any other pattern (a literal, a range, a dotted path, braces,
alternatives, several positional sub-patterns) is E0246 (`this pattern is not supported until milestone 4`) at the
pattern, and parsing resumes at the `=`. So is a name other than `Ok` and `Err` before parentheses, and a sub-pattern
of `Ok`/`Err` other than a name or `_`. M4 replaces this with LANGUAGE.md 16's full pattern grammar. A binding or `_` pattern on a non-nullable scrutinee is E0247 (`'if let' needs a
value that may not match: a nullable value or a 'Result', found 'Monster'`); `Ok`/`Err` on anything but a `Result`,
or a binding on a `Result`, is E0210 (type mismatch). An `if let` used as a value needs an `else`, as any `if`.

`Ok` and `Err` stay unavailable as expressions until M4 (E0237): in M3 they appear only in `if let` patterns.

## 5. Nullability

### 5.1 From annotations

Each reference type in a visible member's signature (a parameter, a result, a field) is non-null or nullable:

1. a **declaration override** of the member's result or field type (`nullable(...)`, `nonNull(...)`) wins;
2. else a JSpecify type-use annotation on that type: `@Nullable` makes it nullable, `@NonNull` non-null;
3. else the **null-marked scope**: non-null if the member is inside `@NullMarked` (on the method or constructor, the
   class, an enclosing class, the package or the module, the nearest of `@NullMarked`/`@NullUnmarked` winning, as JSpecify defines), or if the
   declaration says `nullMarked()`; nullable otherwise.

Two exceptions to rule 3. An unannotated use of a **type variable** (after erasure, its bound) in null-marked code
has *parametric* nullness in JSpecify: it may be `null` when the caller instantiated it nullable, as in a
`Map.get`-style API. Such a result or field type is nullable; such a parameter is non-null (a script cannot know the
instantiation, so it may not pass `null`). And **enum constants** (`Field.isEnumConstant()`) are always non-null, like
constructor results.

Annotations are recognised **by their type's name** (`org.jspecify.annotations.Nullable`...), so a JSpecify loaded by
another class loader (a mod's) is recognised too. They are read through reflection at `build()`
(`getAnnotatedReturnType()` and the other `getAnnotated...` methods), which sees an annotation only if its class can
be loaded from the declared class's loader; without JSpecify at run time, every type counts as unannotated and the
declaration's `nullMarked()` and overrides are the host's way to state nullness. LANGUAGE.md 10 said JSpecify need not
be present at run time; that holds for the host's own build, not for reading the annotations, and is corrected.
Without annotations or overrides, every Java reference type is nullable: safe, and the host opts in to convenience
with `nullMarked()`.

A **nullable parameter** accepts `T`, `T?` and `null`; a **non-null parameter** accepts only `T`, so a script cannot
pass `null` where Java said it must not. A nullable result is `T?`; a non-null one is `T`, checked (4.4).

### 5.2 Checks at the boundary

A value returned by a Java method, or read from a Java field, under a non-null type is checked right after the
instruction (7.4). Constructors never return `null`. Values going into Java need no check:
the type system only lets a `null` into nullable parameters. Host functions and host interfaces (M2) are non-null
throughout (1.3).

## 6. Exceptions

### 6.1 Traps by default

Every Java method and constructor call is covered by its own **exception handler** in the generated code, catching
`java.lang.Exception` (DESIGN.md 5.6). The handler calls `JavaBoundary.trap(Exception)`, which returns the exception
itself when it is a `ScriptTrap` (a nested entry that trapped: it passes through unchanged) and otherwise a new
`java exception` trap whose cause is the exception; the handler throws what it returns. The trap is created in the
handler, inside the script method, while the script frames are on the stack, so its script stack trace is taken there
and its innermost frame is the line of the call, whatever the exception's own trace (empty or foreign, M2 9). JVM
errors (`Error`) are not caught; `StackOverflowError` becomes `call depth exceeded` at the host entry (M1). So an
`Error` a host method throws (an `AssertionError`, an `OutOfMemoryError`) reaches the host as it is, without a script
stack or module attribution, and M8's fault counts will not see it; LANGUAGE.md 15 says so. Trapping the errors that
are not `VirtualMachineError` or `LinkageError` would attribute more failures to modules, but some (an
`AssertionError` of a broken host invariant) are not the script's fault either; M8 revisits it with its fault hooks.

**Until M8: stack overflow inside host code.** A hostile script can recurse to near the end of the stack and then call
a Java method, which may make the first use of a host class that is not declared (a helper of the declared class); a
`StackOverflowError` in that class's static initialiser breaks it for the rest of the process. Declared classes are
initialised at `build()` (1.2), but their dependencies cannot all be found. M8's counted call depth, which keeps a
margin for host code (DESIGN.md 5.6), removes this; LANGUAGE.md 15 documents it with M1's other call-depth caveats.

Field instructions are not covered: a field read or write cannot throw an `Exception` (the receiver is non-null by
typing). The first use of a class may run its static initialiser, whose failure is an `ExceptionInInitializerError`,
an `Error`, which reaches the host as it is; so does a `NoClassDefFoundError` of a broken host class.

### 6.2 Mapping exceptions to results

`declaration.mapException("parse", NumberFormatException.class)` maps that exception type, and its subclasses, for
every overload of `parse` (`"new"`: the constructors). Several calls map several types. Then a call of that method has
the type `Result<T, E>`:

- `T` is the method's result type (5.1), or the unit type for a `void` method, whose `Ok` pattern can only be
  `Ok(_)` (a binding is E0256, `'%s' returns no value, so 'Ok' can only match '_'`);
- `E` is the **first declared class on the superclass chain of the mapped type** that is a supertype of every mapped
  type of that method (interfaces are not considered, so the choice is unique), or `string` if there is none. A
  `string` error is the exception's message, or its class's simple name if it has no message
  (`JavaBoundary.messageOf`).

A method whose result is a Java `long`, `double`, `short`, `byte` or `char` cannot have mapped exceptions:
`mapException` rejects it (`IllegalArgumentException`), since the value could neither be bound (4.5) nor converted (a
result form needs the call itself), and these types never become script types. A host maps a wrapper that returns
`int` or `float` instead.

Mappings can name one overload exactly: `mapException(Member, Class)` (a `Method` or `Constructor` of the class), as
`hide(Member...)` does, alongside the name form that covers every overload. Likewise `expose(Member...)`.

A mapped exception that is thrown becomes `Err(e)`; any other exception still traps. The engine rejects at
`declareClass` time (`IllegalArgumentException`) a mapping for a name with no visible method or constructor, and a
mapping of `ScriptTrap` or one of its supertypes (`RuntimeException`, `Exception`): a script trap must always pass
through a Java call unchanged. A checked or unchecked exception type may be mapped whether or not the method declares
it.

The generated handler tests the mapping without naming the exception classes, which may be undeclared: a linkage
entry (7.5) gives the method's `ExceptionMapping`, a runtime object holding the mapped classes, and
`ExceptionMapping.matches(Exception)` decides.

### 6.3 `Result` values in M3

`Result<T, E>` is a sum type, and sum type values are M4's scalarisation (DESIGN.md 4.1). M3 therefore restricts a
value of type `Result` to **the scrutinee of an `if let`, directly**. Storing it, passing it, returning it,
discarding it as a statement, or using it as an operand is the new E0248 (`the result of 'parse' must be matched with
'if let'; it can fail with NumberFormatException`). Discarding is an error on purpose: a mapped exception is an
expected failure, which the script must handle. M4 lifts the restriction when `Result` becomes an ordinary value.

So the result never exists as a value at run time: `if let Ok(x) = call(...)` compiles to the call, with its normal
return path storing `x` and entering the arm, and its handler for mapped exceptions jumping to the `else` (for
`Err(e)`, the other way round). This is the decision tree M4's `match` produces for a call in scrutinee position.

**Position rule.** A handler that resumes (as the `Result` handler does) starts with an empty operand stack: the JVM
discards whatever the expression had pending under the call, such as the `1` of `1 + (if let Ok(x) = f() { x } else
{ 0 })`, and then the handler path and the normal path reach their join with different stack heights, which neither
stack map generation nor the verifier accepts. M4 spills pending operands to locals (DESIGN.md 3.5); until then, an
`if let` over a `Result` is allowed only where the **operand stack is empty**, which the checker tracks with a flag
while binding:

- the flag is set at the start of every function body, the module's top-level statements and a snippet;
- it is kept (inherited) by: the statements of a block, the branches and condition of an `if` or `if let`, the body
  and condition of a `while`, the body of a `for` and its range bounds, the value of an expression statement, the
  whole initialiser of a local `let`/`var`, the whole value of a `return`, and the whole value of a plain (`=`)
  assignment to a **local** variable;
- it is cleared by everything else: an operand of an operator, an argument or receiver of a call, an interpolated
  part, the value of any compound assignment (`x += e` is lowered to `x = x + e`, so `x` is pending while `e` runs),
  the value of an assignment to a module, global or Java field place (the emitter loads the cell or the receiver
  first), the value of a module variable's initialiser, and an argument of `print` or a conversion;
- a block or `if` used as a value passes on the flag of its own position, so a statement nested in a value block is
  allowed only if the block itself sits where the stack is empty.

An `if let` over a `Result` where the flag is clear is E0249 (`'if let' on a 'Result' cannot be nested in an
expression until milestone 4; assign it to a local first`). A test covers each clearing position, including a
statement inside an `if` branch that is an operand. An `if let` over a nullable value has no handler and is allowed
everywhere.

**Both outcomes of one call.** With `if let` alone, a script that needs the value on success and the error on failure
calls the method twice (`if let Ok(...)`, then `if let Err(...)`), and its side effects run twice. M4's `match` gives
both arms on one call; M3 does not anticipate it (a two-arm `match` would be a second, partial syntax for M4 to keep
consistent). The LANGUAGE.md section on Java exceptions recommends hosts expose idempotent parsers for mapped
methods until then.

## 7. Code generation

### 7.1 Member references

Every member reference names, as its owner, **the declared class that declares the member** (2.1 rule 2), with the
member's exact name and erased descriptor; never an undeclared class and never a boundary type. When several declared
classes on the chain declare it (an override, possibly with a covariant result type and so another descriptor; a
field hiding another), the owner is the **nearest declaring declared class on the receiver's static type's
supertype chain**, with that class's descriptor: for fields this is the field Java would resolve through the declared
classes, and for methods virtual dispatch makes the choice invisible except for the result type, which is the most
specific one. Naming the declaring
class rather than the receiver's static type keeps field resolution from finding a field of an undeclared class in
between that hides it, and makes the audit exact (9.2). An instance call is `invokeinterface` when the owner is an
interface, `invokevirtual` otherwise; a static call has the interface flag when its owner is an interface. The
verifier then checks that the receiver's type is assignable to the owner, which loads both, declared classes that the
script class loader resolves (8.1).

### 7.2 Results seen as a declared supertype

When a member's result or field type is an undeclared `X` seen as a declared `D` (2.4), the code emits `checkcast D`
right after the call, so that the verifier never has to load `X` to check an assignment of the value to `D`, and
stack map frames name `D`. For an opaque result, the value keeps its type `X` (a boundary type the loader resolves,
8.1).

### 7.3 Values and slots

Declared class, nullable and opaque values are references: one slot, `aload`/`astore`, `areturn`, `LocalVariableTable`
descriptors naming their JVM class (`Lcom/example/Monster;`). Module and global variables of these types use a
`ReferenceCell` (`get()Object`, `set(Object)V`) with a `checkcast` to the declared or boundary class after `get`. A
`string?` cell is a `ReferenceCell` too (a `StringCell` starts as `""` and holds no `null`). Script functions with
Java class parameters and results have them in their descriptors (`(Lcom/example/Monster;)V`).

### 7.4 Null checks

After a call or field read whose result is declared non-null: `dup`, `invokestatic JavaBoundary.checkReturned(Object)V`,
which throws the `java returned null` trap if its argument is `null`. The JIT inlines it; the trap's innermost script
frame is the call's line.

### 7.5 Exception handlers

For each Java call: the invoke instruction is the whole range of an exception-table entry catching
`java/lang/Exception` (already on the allowlist's types), with its handler emitted right after the normal path and
jumped over, under the same line number entry as the call, so that a trap created in it reports the call's line. An
unmapped call's handler is `invokestatic JavaBoundary.trap(Exception)Exception`, `athrow` (four bytes). A mapped
call's handler (only in an `if let`, 6.3) is: `dup`, `ldc` of the method's `ExceptionMapping` linkage constant,
`swap`, `invokevirtual ExceptionMapping.matches(Exception)Z`, `ifeq` to the trapping sequence; then, for an `Err`
binding, convert the exception to `E` (a `checkcast` to the declared `E`, or `JavaBoundary.messageOf(Exception)String`)
and store it, else pop it, and jump to the arm or `else`.

**Linkage.** A new `LinkageRequest.ExceptionMapping(className, memberName)` resolves at installation to the engine's
mapping object for that member, shared by the VMs (it is immutable). The dynamic constant is named after the class and
member (`Inventory$parse`).

### 7.6 Conversions

`i32 → long` is `i2l`, `i32 → double` `i2d`, `f32 → double` `f2d`, and Java's own widenings between the other
primitives are their JVM instructions (`short`, `byte` and `char` are `int` on the stack, so `→ int` is nothing).
`i32.fromLong` is `JavaConversions.fromLong(J)I` (traps), `i32.wrapLong` `l2i`, `f32.fromDouble` `d2f`, the
`from` forms of `short`, `byte`, `char` nothing; `i32.toShort`, `toByte`, `toChar` are `JavaConversions.toShort(I)S`,
`toByte(I)B`, `toChar(I)C`, each trapping when the value does not fit.

### 7.7 Size estimates

`ModuleSizeCheck` counts each Java call node with its handler (a mapped handler about 20 bytes) within its 16-byte
estimate per node plus a fixed handler allowance, and adds to the constant-pool estimate five entries per distinct
member referenced, two per distinct declared or boundary class, and three per exception-mapping constant. The
`CompilerLimitsTest` checks the allowance against real classes, as for M1's largest node.

## 8. Runtime

### 8.1 Class loading and the stack map resolver

The unit class loader (`ScriptClassLoader`) resolves, besides the unit's own classes and the compiler-runtime list,
the engine's declared classes and boundary types, by binary name, each as the existing `Class` object (DESIGN.md 5.3).
The visible-class map is built once per engine (immutable, shared by every loader).

**The stack map resolver presents a restricted hierarchy.** The Class-File API computes each stack map frame from the
bytecode: where two paths meet with references of two classes, it asks the `ClassHierarchyResolver` for their
superclasses and records their nearest common ancestor. Given the real hierarchy, it would record an undeclared class
between them (`var e: Entity = hero; if c { e = villain; }` with `Hero` and `Villain` extending an undeclared `Base`
gives a frame naming `Base`), which the audit rejects and the unit loader cannot resolve. So the resolver used to
build and verify classes describes **only declared classes and boundary types**, plus the classes generated code
itself handles: `Object`, `String`, `Exception` and `Throwable` (handler frames, `athrow`), and the runtime support
classes (with their real superclasses, all of which are on that list). The superclass of a declared or boundary class
is its nearest superclass that is declared or a boundary type, or `Object`; interfaces are reported as interfaces (the
API merges them to `Object`). So `string` merged with an opaque `Object` gives `Object`. Every class a frame can then name is declared, a boundary type or `Object`, and is a real
supertype of the values it describes, so the JVM's verifier, which uses the real hierarchy, accepts it. The resolver
is built from the `Class` objects and never falls back to the default resolver, so no host class is looked up as a
resource, and an unknown class fails at compilation rather than at class load. A test compiles the sibling case above
and an `if` value over two declared classes with an undeclared common ancestor, verifies and audits the classes, and
runs them.

### 8.2 JPMS

Unchanged: unit classes live in their loader's unnamed module, which reads every module; access to a declared class
needs its package exported to that module, which `declareClass` checked (1.2). `IsolatedLayerTest` declares a class
from a named module in a fresh layer: accepted when its package is exported, rejected when it is not.

### 8.3 Traps

`TrapKind` gains `CONVERSION_OUT_OF_RANGE` (`conversion out of range`). The `JAVA_EXCEPTION` and `JAVA_RETURNED_NULL`
descriptions extend to Java calls and field reads. The trap's module is that of the innermost script frame, as for
every trap.

### 8.4 State after a trap

A trapped Java call leaves the VM as every trap does: script writes made before it stay, nothing is rolled back; what
the Java method did before throwing is the host's (LANGUAGE.md 15).

## 9. The sandbox

### 9.1 Allowlist additions (DESIGN.md 5.4)

Types: none new (`Exception` was listed for this milestone). Support classes and members:

| Member                                                   | Why                                    |
|----------------------------------------------------------|----------------------------------------|
| `JavaBoundary.trap(Exception)Exception`                  | unmapped exception handler (6.1)       |
| `JavaBoundary.checkReturned(Object)V`                    | non-null results (7.4)                 |
| `JavaBoundary.messageOf(Exception)String`                | `string` errors of mapped exceptions (6.2) |
| `ExceptionMapping.matches(Exception)Z`                   | mapped exception handlers (7.5)        |
| `JavaConversions.fromLong(J)I`, `toShort(I)S`, `toByte(I)B`, `toChar(I)C` | checked conversions (7.6) |
| `ReferenceCell.get()Object`, `set(Object)V`              | Java-typed module and global variables (7.3) |
| `Strings.equalsNullable(String, String)Z`                | `==` on `string?` (3.3)                |

`Object.<init>()V` is not added: M3 generates no adapter classes (17).

### 9.2 Engine-aware audit

`SandboxAudit.violations(classBytes)` becomes `violations(classBytes, JavaClasses)`: besides the allowlist, it
accepts:

- class entries for declared classes and boundary types, and arrays of them;
- field and method references whose owner is a declared class that **declares** that member as visible (7.1),
  with the exact name and descriptor, invoked the right way (static or not, interface or not, `<init>` only by
  `invokespecial` after `new` of the same class);
- descriptors mentioning declared classes; boundary types only in descriptors of visible members' references, in
  stack map frames (`StackMapTable` entries) and in `checkcast`/class entries — never as a member owner.

At the instruction level it also checks that `new` names only a declared class with a visible constructor (so no
boundary type's static initialiser can be triggered by script code), that `putfield` and `putstatic` target only
writable visible fields (not `final`, not read-only by 2.1's erasure rule), and that every exception-table entry's
catch type is `java/lang/Exception`, the only catch type generated code uses.

`ScriptSuiteTest` audits every class against the test engine's `JavaClasses`. Generated code may name the
exception-mapping linkage only through the `Linkage.entry` bootstrap, as every linkage constant.

### 9.3 Adversarial scripts

A directory `java/sandbox/` of scripts that try to get out, each expecting a compile error, through:

- `getClass()` on a declared object, and on an opaque one; `hashCode`/`toString` inherited from `Object` and not
  redeclared;
- `==` between opaque values (identity of value-based classes) and between a `string` and an opaque `Object`;
- writing a value of the seen-as supertype into a field of an undeclared class type (3.2, 2.4);
- a public method inherited from an undeclared superclass, and one declared by an undeclared interface;
- the result of a method returning an undeclared type with no declared supertype (opaque: no members), and with one
  (only the supertype's members);
- a generic method returning `T` and a `List<Monster>` (erased; no `get`); a declared generic container whose
  `add(E)` is not visible and whose `E`-typed field is read-only, unless `allowErasedParameters()`;
- a Java array result (no indexing, no `length`);
- a method returning `Object` that hands back a `Class` (opaque);
- members hidden by the declaration (`hide`, `expose`), and a hidden member reached through an undeclared subclass
  instance;
- a static member through an instance, a member of a forbidden type;
- string-based reflection: a declared method `static Object load(String className)` exists only if the host wrote it,
  and its result is opaque.

And Java tests: hand-built class files with each kind of forbidden reference (an undeclared owner, a boundary type as
owner, an undeclared field of a declared class's superclass, a hidden member, `getClass`), each rejected by the audit;
`declareClass` rejecting every forbidden type (`Class`, a `ClassLoader` subclass, `Method`, `MethodHandle`,
`Lookup`...) and classes in unexported packages; a member signature with a forbidden type being invisible; and the
unit class loader refusing an undeclared class name (`ClassNotFoundException`).

## 10. Warm-up

`RuntimeWarmUp` calls the new support methods on every path (each `JavaConversions` method in and out of range,
`checkReturned` with `null` and a value, `trap` with a trap and an exception, `messageOf` with and without a message,
`matches`, `ReferenceCell` accessors), and its warm-up module now runs against an internal engine that declares a
small internal class, `WarmUpTarget`, in the runtime support package. That package is exported only to each unit
loader's module as the loader is created (DESIGN.md 5.3), so it would fail 1.2's export check: the internal engine is
built through an internal entry of the class model that skips the export check for the support package only, and the
public `declareClass` keeps rejecting it (a test checks both). The warm-up module constructs
it, calls instance and static methods and fields of each kind, one that throws (a trap), one that throws a mapped
exception (an `Err`), one that returns `null` under a non-null type (a trap), and reads and writes a `ReferenceCell`
variable. `WarmUpCoverageTest` extends to running Java calls, mapped and unmapped exceptions and null checks deep in a
recursion: no class is initialised, the declared fixture classes included, since `build()` initialised them (1.2).

## 11. Diagnostics

New codes (each with script tests and an entry in `docs/DIAGNOSTICS.md`):

| Code  | Message                                                                                   |
|-------|-------------------------------------------------------------------------------------------|
| E0243 | `'%s' may be null; check it with 'if let' before using its members` (member on `T?`)       |
| E0244 | `call of '%s' is ambiguous: both %s and %s apply`                                          |
| E0245 | `a Java '%s' is not a script type; convert it with %s` (a `JavaPrimitiveType` value outside 4.5's positions) |
| E0246 | `this pattern is not supported until milestone 4`                                         |
| E0247 | `'if let' needs a value that may not match: a nullable value or a 'Result', found '%s'`   |
| E0248 | `the result of '%s' must be matched with 'if let'; it can fail with %s`                   |
| E0249 | `'if let' on a 'Result' cannot be nested in an expression until milestone 4; assign it to a local first` |
| E0250 | `'%s' can only be used directly as an argument of a Java call or the value of a Java field assignment` |
| E0251 | `'%s' cannot be constructed: %s` (interface, abstract class, no visible constructor)       |
| E0252 | `'%s' is %s member; use it through %s` (static through a value, instance through the class) |
| E0253 | `only Java class types and 'string' can be nullable`                                       |
| E0254 | `the type of 'null' cannot be inferred; write the variable's type`                         |
| E0255 | `'%s' is a result form and needs a Java call or field read of type '%s' as its argument` (result form misuse) |
| E0256 | `'%s' returns no value, so 'Ok' can only match '_'` (6.2) |

Reused: E0201 (unknown name), E0202 (operators on references), E0205 (printing a reference), E0210 (type mismatch,
`T?` where `T` is expected), E0216 (`because it is final`), E0229 (unknown type, including `new` of an undeclared
name), E0230 (no member, also on opaque values), E0237 (`Ok`, `Err` as expressions), E0238 (no applicable overload).
Exact wording and numbering may be adjusted in the plan.

## 12. Public API summary

`Engine.Builder.declareClass` (two forms), `ClassDeclaration` (with `allowErasedParameters()`), `ScriptType.of(Class)`, `ScriptType.nullable()`,
`ScriptType.isNullable()`, `TrapKind.CONVERSION_OUT_OF_RANGE`, `GlobalVariable.get()` `@Nullable`. Nothing else
changes shape; `Vm` methods accept the new tokens.

## 13. The script test suite

### 13.1 Fixtures

The standard test engine declares a fixed set of **fixture classes**, in a test package
`be.imgn.script.testsuite.fixtures` (Surefire opens test packages to all unnamed modules, which 1.2's check accepts;
`IsolatedLayerTest` covers named modules). They are listed in the suite README with their members, and are small:

- `Counter`: a mutable `int` field, a constructor, instance methods (`increment`, `add(int)`, `get`), a static factory,
  a `static final` constant;
- `Entity` (declared) with an undeclared base class `BaseObject` and an undeclared interface, a declared interface
  `Named`, and `Hero extends Entity implements Named` (declared): inheritance, interface calls, hidden inherited
  members;
- `Overloads`: overloads by `int`/`long`/`double`/`float`/`Object`/`String`/`Named`/`Entity`, including ambiguous pairs;
- `JavaNumbers`: methods and fields of `long`, `double`, `short`, `byte`, `char` in both directions;
- `Failing`: methods that throw checked and unchecked exceptions, mapped and unmapped, one that calls back into the
  VM through a host function and lets its trap pass through;
- `Nullness` (`@NullMarked`, with `@Nullable` members) and `Unannotated` (no annotations), plus overrides;
- `Escapes`: the adversarial members of 9.3 (`Object` results, arrays, generics, a `Class`-returning method, an
  undeclared return type with and without a declared supertype);
- `Direction`: a Java enum, its constants used as static fields.

A file may replace a fixture's declaration with `// setup: class FIXTURE [as NAME] [expose m, ...] [hide m, ...]
[nullmarked] [map method: ExceptionFixture, ...]`, given before any section (the engine is built before the VM). Such a
file gets an engine of its own; others share the standard engine. Fixture objects reach scripts through `new` or
through `// setup: object PATH = FIXTURE(arguments)` (a global variable of the fixture's type holding a new instance,
arguments as literals), and a fixture `Probe` records what Java received, which scripts print through its methods.

### 13.2 Directories

`java/` with subdirectories `construction/`, `methods/`, `fields/`, `statics/`, `overloads/`, `inheritance/`,
`nullability/`, `iflet/`, `exceptions/`, `results/`, `primitives/`, `opaque/`, `globals/` (Java-typed globals and host
functions), `sandbox/`. Every new diagnostic and the new trap kind have at least one file
(`ScriptSuiteCoverageTest`).

## 14. Java tests

- `ClassDeclarationTest`: every check of 1.2 and 1.1 (names, duplicates, unknown members, forbidden types, packages,
  mappings), the member model of section 2 (visibility, inheritance through undeclared classes, erasure, the nearest
  declared supertype order, boundary types), and nullness from annotations, scopes and overrides (5.1), including a
  JSpecify-annotated class in another class loader.
- `JavaCallsTest` (public API): Java-typed globals and host functions, `ScriptType.of` checks, `vm.call` with Java
  objects, a trap's cause and script stack for an exception thrown deep in Java code with an empty stack trace.
- `SandboxAuditTest`: the hand-built class files of 9.3.
- `JavaCallBytecodeTest`: generated code for a Java call contains no allocation besides `new` of the constructed class
  (no boxing), member owners are the declaring classes, and each call has its handler.
- `CompilerLimitsTest`: the handler allowance of 7.7.
- `StackMapHierarchyTest`: the restricted resolver of 8.1 (siblings with an undeclared common ancestor, as a
  variable and as an `if` value), and `build()` rejecting binary-name collisions between declared, boundary and
  runtime classes (1.2).
- Host values (1.3): `defineVariable`, `GlobalVariable.set` and `vm.call` rejecting `null` and wrong classes, and a
  `vm.function` proxy rejecting a `null` reference argument (first a test reproducing M2's `null` `String`).

## 15. Examples and benchmarks

**Example.** `be.imgn.script.examples.guards`: a small piece of AI logic (brief), in which a script steers guards
of a host `World` (declared classes `Guard`, `World`, a Java enum `Alert`), calling Java methods and reading fields
every tick, and handling a mapped exception of a host parser; a transcript test as for the dialogue example.

**Benchmarks.** `JavaCallBenchmark`: a script loop calling an instance getter and setter and a static method of a
declared class against the same loop in Java, and a call whose exception is mapped (normal path); time and allocation
(`-prof gc`), recorded in `benchmarks.md`. The expected result is parity with Java within noise, since the calls are
the same instructions; the handlers cost nothing on the normal path.

## 16. Alternatives considered

- **Members exposed through reflection or method handles at run time**: rejected by the brief (no reflective calls);
  direct instructions also let the JIT inline Java code into scripts.
- **One opaque type for every undeclared class**: simpler, but would let a script pass a value of one undeclared class
  where another is expected, a `ClassCastException` at run time; a type per Java class keeps Java's own checks at
  compile time.
- **Nullable by default without annotations, versus non-null with run-time checks**: non-null by default would be
  more convenient for unannotated host code and still safe (results are checked), but would forbid passing `null` to
  unannotated parameters that accept it; nullable is the safe reading of an unannotated API and LANGUAGE.md's rule.
  `nullMarked()` gives the convenient reading per class.
- **Flow-sensitive narrowing after `!= null`**: convenient, but a second mechanism beside patterns that M4 would have
  to keep consistent; `if let` is the language's form.
- **A `Result` value in locals in M3** (three slots: tag, value, error): it would anticipate M4's scalarisation with an
  ad-hoc form M4 would replace; restricting `Result` to `if let` keeps M3 within what M4 generalises.
- **One shared exception handler per method**: less code, but the trap would report the handler's line instead of the
  call's; one handler per call, four bytes, keeps lines exact.
- **Catching `Throwable`** at the boundary: would turn JVM errors (out of memory, linkage errors) into script traps the
  VM may not survive; the brief makes Java exceptions traps, and M1 already maps stack overflow at the host entry.
- **Owner = receiver's static type** in member references: shorter descriptors in the pool, but a field of an
  undeclared intermediate class could capture the reference (field hiding); the declaring class is exact.
- **Narrowing by include/exclude lists of signature strings**: harder to write than names plus `Member` objects for
  the rare single-overload case.
- **Reading nullness annotations from class files** (Class-File API on the class's resource) to support hosts without
  JSpecify at run time: it needs the class bytes as a resource, which mod loaders do not always provide; reflection plus
  declaration overrides is simpler and always available.

## 17. Interaction with later milestones

- **M4** turns `Result` and `Option` into ordinary sum type values (locals, parameters, returns), adds `match` with the
  `null`, type and Java enum constant patterns over declared classes, spills pending operands so a `Result` handler
  can resume anywhere (6.3's position rule goes), maps records to structs at the boundary, and lets `ScriptType` name
  structs. The `if let` subset becomes the general pattern form.
- **M5** may let host-owned arrays be typed by declared classes in object columns.
- **M6** passes script function values to declared Java functional interfaces (generated adapters, or proxies, which
  need `Object.<init>` on the allowlist then), and lets the host's `vm.function` interfaces be declared classes.
- **M7** saves Java objects through codecs registered on the engine by class; a cell holding a Java object needs one.
- **M8** counts call depth before Java calls, so a script cannot overflow the stack inside host code; and charges no
  allocation for Java objects (they are the host's).
- **M9** shows Java values in inspection by their script type name.

## 18. Changes to LANGUAGE.md and DESIGN.md

- **LANGUAGE.md:** 4.1 (the Java types, opaque values, `T?` of `string`), 4.3 (implicit conversions at Java calls and
  field writes, as in 4.5), 5.1 (types that can be written), 6.3 (reference equality, `string?`), 6.7 and 6.12 (Java
  members, places with fields), 7 (`if let`, places), 8.2 (`if let` subset of M3), 10 (rewritten from sections 1–6),
  11.1 (types of globals and host functions), 15 (`conversion out of range`; Java traps), 16 and 16.1 (`new`, `null`,
  nullable types, `if let`, field places).
- **DESIGN.md:** 2 (API table: `ClassDeclaration`, `ScriptType` factories), 3.3 (subtyping and assignability), 3.5
  (JVM mapping of Java types; exception handlers; size estimates), 5.2 (`ReferenceCell`, exception-mapping linkage),
  5.3 (loader visibility, resolver without fallback, export check), 5.4 (allowlist rows of 9.1, the engine-aware
  audit, boundary types; `StackOverflowError` leaves the list of catch types, since only the host entry's combinator
  catches it and generated code never does), 5.6 (Java boundary as built), and a new section on the Java class model
  (section 2).
