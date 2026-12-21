### 5.15 Declared Java classes *(M3, M4, M7; deny by default and listing after M10)*

The host makes a Java class usable by scripts with `Engine.Builder.declareClass` (section 2). A declared class is an
**engine-level definition** of the kind *class* at a one-segment path of the global scope, its script name (the
simple name unless `name` sets another), so it conflicts with the builder's constants, functions and namespaces as any
engine definition does (`IllegalStateException`), a VM cannot define at its path, and it is never a dependency of
compiled code (5.1). The definition is recorded by `declareClass` itself, so the order of definitions is the order of
the builder's calls. A class name is a type, follows `new`, and is the receiver of the class's static members; as a
value receiver it follows the ordinary lookup, so a local of that name hides the static members ([language 10.1](../language/10-java-integration.md)).

**Declaration checks.** `declareClass` throws `IllegalArgumentException`, saying why, unless the class:

- is a public class, interface, enum or record, top level or nested in public classes (a non-static inner class's
  constructors take the outer instance first, as in reflection), or one a lookup given to the builder opens (below);
- is not an array, a primitive, `void`, `String`, a boxed primitive class, `Object` (which would make `wait`,
  `notify` and the identity `hashCode` and `toString` members of every class) or a forbidden type (below);
- is in a package exported to the unit loaders' unnamed modules (5.3), unless it is the warm-up's own class or a
  lookup opens it;
- has a script name that is an identifier, not a keyword, not a predeclared name (`java.util.List` must be renamed)
  and not the name of another declared class, and is not declared twice.

The `ClassDeclaration` is valid only during the configuration call (`IllegalStateException` afterwards). Members are
named by their Java name, `"new"` naming the constructors; a name covers every overload, and a field and methods of
that name. `expose` narrows the class to the members named (calls add up), `hide` removes members and wins over
`expose`; the `Member` forms name one field, method or constructor exactly, a method together with its overrides.
Naming a member the class does not have as a public member, a `Member` of another class, an option with no element,
a `nullable` or `nonNull` name that is not a public method or field (constructor results are never `null`), or a name
both nullable and non-null is an `IllegalArgumentException`, so a typo cannot silently expose or keep a member.

**The class model.** The visible members depend on the whole set of declared classes, so `build()` computes them, with
all reflection, into the immutable `JavaClasses` table (`internal.java`), shared by the engine's VMs and read by the
compiler on any thread; compilation never calls into host classes. A member is **visible** on a declared class `C`
when:

1. it is public, not synthetic and not a bridge method;
2. it is declared by a declared class: `C` itself, or a declared supertype `D` on which it is visible by `D`'s own
   declaration (a member only an undeclared class declares, `Object` included, is not visible, even if `C` inherits
   it; so are the public methods inherited from a package-private superclass, whose visibility bridges are
   synthetic);
3. its erased signature mentions no forbidden type;
4. `C`'s declaration does not hide it, and names it if it uses `expose` or the engine shows only exposed members
   (below);
5. no parameter, and for a writable field not its type, is an unsafe erased type (below), unless both `C`'s
   declaration and that of the class declaring it allow erased parameters (this decides what `C`'s own type
   shows; see "Unsafe erased types").

A method overridden along the declared classes is one member (same name and erased parameter types); its result is
the most specific one, from the nearest declaring class on a tie (`C`, its superclass chain, then its interfaces).
Static members are visible only on the class that declares them, and constructors only on concrete classes. A field
is visible through `C` only if it is the one Java finds from `C` (JVMS 5.4.3.2): a field of that name that `C` or a
nearer class declares, of any access, visible or not, shadows it, as `c.x` names it in Java. A `Member` given to
`hide`, `expose` or `mapException` names a method and its overrides in `C`, parameter types compared after
substituting the type arguments `C` gives the supertype (`Handler.handle(Object)` names `handle(Hero)` through a
class implementing `Handler<Hero>`, even when `C` inherits `handle(Hero)` from a class that is not generic); a bridge
javac added names the methods it calls. An exposed or mapped `Member` that scripts cannot see through `C` fails
`build()`; a hidden one does not, since hiding a member that is invisible anyway does no harm.
`hide` and `expose` narrow what scripts can name through that class's type; they are not a boundary on the object: a
member `C` hides but a declared supertype exposes is reachable through a value of the supertype, and dispatch runs
`C`'s implementation, as in Java. Members and overloads are kept sorted by name and descriptor (the result type last),
so the choice of a member, and every diagnostic, is the same whatever order reflection returns them in. Subtyping
between declared classes is `isAssignableFrom`: the Java hierarchy restricted to declared classes, interfaces
included.

**Engines that show only exposed members.** `Engine.Builder.exposedMembersOnly(true)` makes the engine deny by
default: at `build()` every declaration's options are marked narrowed (`DeclarationOptions.withExposedOnly()`), so
rule 4 applies to all of them, one that exposes nothing included, and nothing else changes. So the rules above give the
rest: an exposed name covers every overload and a field of that name, a `Member` one member, `"new"` the constructors,
and `hide` still wins; a member inherited from a declared supertype `D` is visible through `C` only if it is visible
on `D` (rule 2, so `D`'s declaration exposes it) and `C`'s exposes it (rule 4); an enum's constants are static fields,
exposed by name. An exposed or mapped `Member` that is not visible through `C` fails `build()`, as above, and so does a
mapping by name that names no visible member. A member that is not visible is one the class does not have: E0230, and
E0251 for `new` of a class without a visible constructor. A class that exposes nothing is still a type (an engine-level
definition, a supertype for subtyping, a boundary for nearest declared supertypes). Struct records (5.16) and mapped
enums (5.19) are not declared classes and are not narrowed. `Engine.Builder.declareEnum(type)` and
`declareEnum(type, configuration)` declare an enum, any `Class<?>` so that a host passes one found by reflection, such
as a record component's type (`IllegalArgumentException` for a class that is no enum; an enum without a constant is
declared with none to expose), as `declareClass` does, with every constant exposed by name before the configuration
runs: the names of its fields that are enum constants (`Field.isEnumConstant`), read without initialising the class,
which `build()` does. So an enum that a struct's record or a member uses needs no constant listed by hand on such an
engine; the configuration may expose more or hide a constant. The declaration is narrowed on every engine, as any
that exposes members is (rule 4): an enum declared so shows its constants, not `values` and `valueOf`, whatever the
engine.

**Forbidden types.** A member whose erased signature mentions one of these, or an array of one, is never visible, and
declaring one is rejected: `Class`, `ClassLoader` and its subclasses, `Module`, `ModuleLayer`, `Package`,
`StackWalker` and its nested types, and every type of `java.lang.reflect`, `java.lang.invoke`, `java.lang.constant`
and `java.lang.runtime`, the types that lead to reflection, class loading or method handles. So `getClass()` is never
visible. Everything else is the host's choice: declaring `System` exposes `System.exit`, as the host asked.

**Unsafe erased types.** Generic members are seen after erasure, which is sound for results but not for inputs:
`List.add(E)` erases to `add(Object)`, through which a script could put a `string` into the host's `List<Monster>`,
for the host to fail later outside the trap model. A parameter's generic type is unsafe when it mentions a type
variable of the member's class or of an enclosing class; when it is or contains a parameterized type with a type
argument other than an unbounded `?` (reflection cannot tell `? extends Object` from `?`), or a generic array of one;
when it is a type variable of the method that also appears in another parameter or in the result; or when it
mentions a type variable whose bounds, followed transitively through other type variables, are unsafe by these rules
(`<T extends List<Monster>>`, or the recursive `<T extends Comparable<T>>`; `<T extends Number>` stays safe). A
method or constructor with an unsafe parameter is not visible, and a field of an unsafe type is read-only. Results are
never unsafe. `allowErasedParameters()` opts a class in, for every value scripts see as that class: a script can widen
an instance of a declared subclass to it (`let box: Box = stringBox;`) and use the erased members there, so the host
accepts heap pollution for the whole hierarchy. Rule 5 only decides what the subclass's own type shows.

**Undeclared and inaccessible types.** A visible member may mention a class that is not declared. As a result or field
type, it is seen as its **nearest declared supertype**: the first declared class on its superclass chain, else the
first declared interface found breadth first, starting with the interfaces the class and then each of its
superclasses name (nearest class first, each in declaration order), then their superinterfaces; failing that, it is
**opaque** (`OpaqueType`), with no members ([language 10.2](../language/10-java-integration.md)). Arrays are always opaque. As a parameter type, it
accepts every script value whose Java class is assignable to it, so a field is read with the result mapping and
written with the parameter mapping. The engine's **boundary types** (5.4) are the undeclared classes so mentioned,
the element types of arrays, never `String`. A boundary type must be **accessible** to the unit loaders: public, its
package exported to the probe module (5.3), for an array its element type; otherwise generated code naming it would
fail with an `IllegalAccessError`. An inaccessible result type is seen as its nearest declared supertype, or else as
the nearest accessible class on its superclass chain (opaque), ending at `Object`; it is not a boundary type, though
it stays in the member's descriptor, after which the emitter casts (3.5). A member with a parameter of an inaccessible
type is not visible, and a field of one is read-only.

**Types opened through a lookup.** `Engine.Builder.lookup(lookup)`, callable several times, gives the builder lookups
with full privilege access (`IllegalArgumentException` otherwise: the proxies of a host interface are hidden classes
defined with the lookup). A record, enum, class or interface that the checks above refuse for its access alone (not
public, nested in a class that is not, or in a package not exported to the unit loaders) is accepted when one of the
lookups can access it (`Lookup.accessClass`), and for a record its canonical constructor too: `declareClass` and
`declareEnum` check the lookups given before them, `build()` those of the structs and mappings (5.16), the host
interface checks (5.5) the engine's. The first lookup that can is kept as the type's (`HostLookups.find`). A refusal
says why the type needs a lookup and adds that the builder has none (naming `Engine.Builder.lookup`) or that none of
its lookups can access the type; an annotation, hidden, anonymous or local class stays refused. A lookup changes which
types scripts may name, never which members: they are the visible members of the rules above, public ones and a
record's components, and `mapEnum` needs none, since it reads constants with `getEnumConstants()`.

A unit class cannot name such a type, which its loader cannot access, so it holds a value of one as its **carrier**,
`Object` (`HostLookups.carrierOf`), in every descriptor, layout scalar and stack map, and reaches its members through
the `invokedynamic` of a **host member** (`HostMemberEmitter`): bootstrap `Linkage.hostMember`, static arguments the
member's reference kind (`MethodHandleInfo.REF_*`, or `0` for a type test), its owner's binary name, its name and its
descriptor (a field's type for a field), and as type the handle's with each class replaced by its carrier. The
bootstrap finds the owner through the calling class's loader (which resolves only the engine's classes), then the
member's handle through the owner's lookup, else that of a type its signature names, else the public lookup; refuses a
member that is neither public nor a record's canonical constructor; adapts it to the carriers; and returns a
`MutableCallSite` of the unit's own, never retargeted but by `Vm.prepare()` while it links the unit (5.20.4), so the JIT
compiles the call as a direct one. Routed this way are every member of such a class, a
member of a public class whose signature names a declared class or struct record that needs a lookup
(`HostLookups.isHostMember`), the canonical constructor and accessors of a record that needs one or has a component
that does (`isHostRecord`), and the type tests and enum constants of patterns. A public type keeps its direct
instructions, its code and speed unchanged. When the builder has lookups, `build()` finds every routed handle once, so
an engine whose lookups cannot reach one fails to build, and keeps it per member for the bootstraps; each instruction
runs its bootstrap and links its call site when `Vm.prepare()` links the module (5.20.4), or at its first run before
that, at the depth it runs. Since the verifier would not
pass an `Object` where a class is expected, `build()` refuses (`IllegalStateException`) a class opened through a lookup
that extends a declared class generated code names directly; one that implements a declared interface is fine, the
verifier treating interfaces as `Object`.

At the host's side, values of such types cross typed by their Java classes (5.5, 5.16, 5.19): a call site typed by them
that generated code calls through `Linkage.callSite` is called through a call site of the unit's own over its dynamic
invoker adapted to the carriers, the host call sites of exported functions (`HostCalls.exportedCalls`) and the raisers of
events (`EventBridgeCompiler`) are adapted to the Java classes, and adapters and global bridges are found with their
carrier types. A host interface that is not public is accepted when a lookup opens it, its method found through that
lookup (`HostInterfaces`), and its instances are made by `InterfaceProxies`: a proxy of `MethodHandleProxies` for a
public interface or one of the engine's own, else an instance of a hidden class defined with the interface's lookup,
in that lookup's package, that holds the target adapted to each abstract method and calls it with `invokeExact`. The
sandbox audit (5.4) accepts a host member's bootstrap only if its arguments name a member scripts may use the way its
kind says, so a lookup opens nothing a public declaration would not.

**Nullness.** Each reference type of a visible member is non-null or nullable: a declaration override
(`nullable`, `nonNull`) of the result or field type wins, that of the class the member is seen through winning over
that of the class declaring it; else a JSpecify type-use annotation, `@Nullable` or `@NonNull`; else the null-marked
scope: non-null inside `@NullMarked` (on the member, the class, an enclosing class, the package or the module, the
nearest of `@NullMarked` and `@NullUnmarked` winning) or when the declaring class's declaration says `nullMarked()`,
nullable otherwise. An unannotated type variable in null-marked code is nullable as a result or field type and
non-null as a parameter; enum constants are non-null. Annotations are recognised by their type's name, so a JSpecify
loaded by another loader (a mod's) is recognised too, and read through `getAnnotated...` at `build()`, which sees an
annotation only if its class can be loaded from the declared class's loader: without JSpecify at run time every type
counts as unannotated, and `nullMarked()` and the overrides state nullness. A non-null result or field read is checked
(3.5); values going into Java need no check, since only nullable parameters accept `null`.

**Exception mappings.** `mapException(name, type)` maps the exception type and its subclasses for every overload of
that name (`"new"` for constructors), `mapException(Member, type)` for one; mappings add up. `declareClass` rejects a
mapping of `ScriptTrap` or one of its supertypes (`RuntimeException`, `Exception`), since a trap must always pass
through a Java call unchanged, and a mapping by name when an overload returns a Java `double`, `short`, `byte` or
`char` (whose value can be neither bound nor converted inside a `Result`; the host maps the other overloads by
`Member`). `build()` rejects (`IllegalStateException`) a mapping that names no visible method or constructor. The
mappings of a member seen through `C` are the union of `C`'s and those of the classes declaring it. Each mapped member
has an `ExceptionMappingInfo` (the mapped classes and the error type, [language 10.7](../language/10-java-integration.md)), from which the runtime builds
the `ExceptionMapping` its linkage constant holds (5.2).

**Initialisation and collisions.** `build()` initialises every declared class (`Class.forName(name, true, loader)`) on
the host's thread and at its depth, so that a hostile script cannot make the first use of one near the end of the
stack, where a `StackOverflowError` in its static initialiser would break it for the rest of the process (5.6); a
failing initialiser makes `build()` throw the JVM's error. Boundary types are not initialised: scripts can neither
construct them nor reach their static members, so only host code triggers their initialisation. `build()` also throws
`IllegalStateException` when two classes that scripts can reach, declared or boundary, or one of them and a runtime
class, have the same binary name but are different `Class` objects (5.3).

**Host definitions.** Once declared, a class can type the host's global variables (`T`, `T?`), host functions, host
interfaces and snippet results (section 2), on a builder only after the class's own `declareClass`. Constants stay
`i32`, `i64`, `f32`, `bool` and `string`, since a constant is folded into the bytes. A Java `long` is an `i64` in every
member and host definition, so an overload returning one maps to a `Result<i64, E>` like any other.

**Struct records (M4).** A record declared or mapped as a struct (5.16) is classified, wherever a visible member's
signature names it, as `JavaValueType.StructRecord` before the rules above: it is that struct, or an `Option` of it
where its type is nullable by the rules of "Nullness", never a declared class, a declared supertype it is seen as, or
an opaque type, even when a declared sealed type permits it. Members that take or return struct records are visible
like any other; for overload resolution a record parameter is its struct, so two overloads differing only by records
of one struct are ambiguous (E0244). A declared class or struct record counts as reachable when the engine decides
whether a member has a parameter scripts cannot give (`DeclarationRules.hasInaccessibleParameter`). A record class is
declared once: as a class, a struct, or a mapping, and `declareClass` rejects the script name of a struct. Struct
records are initialised at `build()` with the declared classes, and take part in the binary-name collision check.

**Saves (M7).** Objects of declared classes and opaque objects in VM state are saved through **codecs** the host
registers on the engine (`Engine.Builder.declareCodec(name, class, codec)`, 5.13.7): by name in the file, chosen for
an object by its class, else its nearest superclass with a codec, else the first interface with one, breadth first in
the order of the nearest declared supertype above. A codec cannot be registered for a forbidden type, `String`, a boxed
or primitive class, or a struct record, which are struct values. A constant of a declared enum class without a codec
is saved by its class's script name and its constant's name, and restored from `getEnumConstants()` of the engine's
class; no class named by a file is ever loaded. A Java object without a codec that is no such constant makes `save`
throw, naming its path.

**Listing and descriptions.** `VmDefinitions` lists what scripts reach (`DefinitionListing`), each list sorted by name,
from the data the checker uses, so the listing cannot drift from what compiles: host functions, constants, global
variables and host arrays from the scope's definition records by signature; events from the event table; for each
declared class, the members of its `ClassModel` (rules 1 to 5), a parameter typed as an argument
(`JavaTypes.parameterType`), a result as a call (`JavaTypes.callType`, so a mapped member's result is its `Result`), a
field read as a result and, when writable, written as a parameter, so a field of an undeclared class is read as its
nearest declared supertype and written as its opaque type; a member whose Java name is no script identifier or is a
keyword (an enum constant `HELD$DOWN`) is left out, since no script can name it. Statics are listed on the class that
declares them only, as they are visible. Structs come with their fields and the records that stand for them, mapped
enums with the constants of their Java enum, and the built-in namespaces (`events`, `math`, `random` unless the engine
has no generator, 5.14) by name. Types are `TypeInfo` (`Exports.typeInfo`), an opaque class as `TypeInfo.Opaque`.
`Engine.definitions()` is the engine's snapshot as a new VM starts with it. Two overloads whose parameters are records
of one struct are both listed, though a call cannot choose between them (E0244). A test generates, from the listing of
an engine declaring every fixture class of the suite, a script that uses each definition whose types a script can
write, and checks that each compiles, and that each member an engine showing only exposed members leaves out fails
with E0230 or E0251.

A host's **descriptions** are documentation for that listing. Those of the engine's classes, members, events, structs
and mapped enums live in the engine (`EngineDescriptions`); those of global paths (constants, functions, variables,
host arrays) in the definition table, as a copy-on-write map beside the records, outside `Saved` and the fingerprint,
carried by snapshots, overlays and batch scopes (`GlobalScope.description`). A redefinition on a VM states its
description anew, so one without a description removes it; a constant or function the engine defines keeps its
description in every VM. A host function's parameter names travel with its description (`HostDescription`): those the
host gives a method handle, or those of its host interface's method when its class was compiled with `-parameters`
(`Parameter.isNamePresent()`); a member's are those of its `Executable` by the same rule, `arg0`, `arg1`... when
absent, which the listing tells apart. A description by member (`describe(Member, text)`) is matched as `expose(Member)`
is (`MemberSelection`), overrides and bridges included, against the declaration the model chose for the member. A
member of `C` takes the description `C`'s declaration gives it exactly, else its name, else the one the declaring
class's gives it exactly, else its name. A struct takes the description of its `declareStruct`, else that
of its first `mapRecord` that gives one. Descriptions are never saved and never reach the compiler, so they change
neither diagnostics nor class bytes.
