### 5.19 Values at the host boundary

A game keeps much of its content in scripts: tables of monsters, spawn rates, names. This section is how the host gets
that content out, and how it validates it: it reads exported constants and variables, calls exported functions whose
signatures hold collections, `Option`s and enums, passes collections to host functions, lists what a module exports with
the location of each declaration, and reports its own errors at those locations. A host function failing reads as a
diagnostic at the script's line.

The typed paths of 5.5 and 5.16, where every type is a primitive, a string, a Java class or a struct with a record,
convert nothing and allocate nothing beyond a record per struct. Everything below is a second path, taken only by what
the first cannot carry, and it allocates freely: a host reading content does so at load time, not per frame.

**Forms.** A **host form** (`HostForm`, in `internal.host`) converts the scalars of one script type (4.1) to one Java
type and back. `HostForms.of(type, javaType, direction)` chooses it from the script type, the Java type the host
declares (a parameter or return type of an interface's method, the class given to `Vm.value`, `Object` for the untyped
forms) and the direction, and refuses with an `IllegalArgumentException` naming both types and the reason. The forms
are:

| Script type                          | Default form (`Object`)                         | Other forms                                                    |
|--------------------------------------|-------------------------------------------------|----------------------------------------------------------------|
| `i32`, `i64`, `f32`, `bool`          | `Integer`, `Long`, `Float`, `Boolean`           | `int`, `long`, `float`, `boolean` where a method declares them |
| `string`, a Java class, `T?`         | the reference                                   |                                                                |
| a struct with a record               | its primary record (5.16)                       | any record declared or mapped to it, `Record`                  |
| `List<T>`, `Array<T>`                | an unmodifiable `List` of the elements' forms   | a new Java array of the element's form, `T[]` or `int[]`...; any `Collection` or array as an argument |
| `Map<K, V>`                          | an unmodifiable `SequencedMap`, insertion order | to the host only                                               |
| `Option<T>`                          | an `Optional`                                   | `OptionalInt`, `OptionalLong`, or the payload's own class with `null` for `None` when the payload is a reference that is never `null` |
| an enum without fields               | the mapped Java enum's constant, else the variant's name | `String` for a mapped enum                            |

A sum type with fields, a `Result`, a function type, a `Subscription`, a coroutine handle and a struct without a record
(one a module declares, or a built-in vector no record is mapped to) have no form. A form reads from a `ScalarSource` (a
call's arguments and return registers, a module's cells, a constant's scalars, the columns of a storage) and writes to a
`ScalarSink`; a collection form reads its storage's columns with `StorageScalars`, as the inspection does (5.18), so the
element layouts are those of 4.2, nested collections included. Every value the host receives is a copy: a fresh array or
an unmodifiable list built for that read, never a view of the VM's storage, so a script that changes the collection
afterwards changes nothing the host holds. A record form builds and reads a record through proxies of the handles of its
canonical constructor and accessors (`HostLookups.handleOf`), found with the lookup that opened the record if it is not
public (5.15).

**Enums.** `Engine.Builder.mapEnum(enumClass, "module.Enum")` maps a Java enum to the enum a module declares, named by
the module's whole name and the enum's own. The binder checks the mapping where the module declares the enum
(`TypeDeclarationBinder.checkEnumMapping`): each variant names a constant, each constant a variant, and no variant has
fields, else E0298 at the enum's name. The check is at compile time so that a mismatch is a diagnostic of the script,
with its line, not an exception at the first read. The order of the two declarations does not matter: the tag is the
variant's index, and the Java constant is looked up by the variant's name once, when the form is built. An unmapped enum
crosses as the variant's name, a `String`. A mapping is not narrowed on an engine that shows only exposed members
(5.15): the variants are the module's.

**Reading values.** `Vm.value(module, name)` and `Vm.value(module, name, Class)` (`VmRuntime.value`) find `name` in the
installed module's `ModuleInterface`: an exported constant gives its value, the folded scalars of a compound constant
(3.3); an exported variable its cells, through the module's links (5.2), read without running script code. A variable of
a module being restored whose initialiser has not run yet is refused, as a host read of it is in 5.13.9
(`PendingVariables.checkHostRead`). A read after a reload or a restore reads the module's current cells. The host reads
exported declarations only: `export` is the module's interface to the host as to other modules, and a declaration that
is not exported can be renamed, folded away or removed by a reload without breaking the host. A constant that is not
exported has no cell either, since uses fold it, so reading it would need state that exists for the host alone.

**Typed readers.** The reader that names a class, `Vm.value(module, name, Class<T>)`, returns a non-null `T`: a host
reading content wants its type without a cast or a `null` check, and an absent name or a type that does not fit is an
`IllegalArgumentException` already. A `null` could come from two forms only: a nullable type (`string?`, a Java
class's), and an `Option` read as its payload's own class, `null` for `None`. `VmRuntime.value` refuses them by
form, before reading (`HostForm.readsNull()`, also true of an array or list of them), not by value: a refusal that
depended on the value would let a host pass its tests and break once a modder writes `None`. The untyped
`value(module, name)` keeps every form and stays `@Nullable`. `Vm.optionalValue(module, name, Class<T>)` reads with
the same forms and nothing refused, wrapping the result in an `Optional`: so the payload form of an `Option` and the
reference of a nullable type give an `Optional<T>`, typed by the class, which `value(module, name, Optional.class)`,
a raw `Optional`, could not give without an unchecked conversion. `Vm.values(module, name, Class<T>)` reads a list or
an array as `T[]` (`elementType.arrayType()`), through the sequence form a Java array already has, then returns its
elements as an unmodifiable `List<T>`; the refusal of a form that reads `null` covers the elements, and an element
type that is primitive is refused as for `value`, its box giving the same values.

**Converted calls.** An exported function whose signature has a type that is neither primitive, string, Java class nor
struct with a record is **scalarised**: `HostCalls.ExportedCall.Callable(function, callSite, true)`, whose call site
targets the function's own method rather than a host bridge (8.3 of milestone 4). `vm.function` and `vm.call` then build
their entry point with `ConvertedCalls`: a method handle chain that writes each argument's form to the function's
parameter scalars, calls through the host entry (5.1) and the call site, reads the result's form from the first scalar
and the return registers (5.5), and releases what the call owns. A collection argument is a new storage, counted once
(4.3), released after the call by a `tryFinally`, also when it traps; a collection result is owned by the caller (4.3)
and released once read. A string the host writes into a new storage adds its bytes to the VM's size first (5.7), as a
script's store does, so the storage gives back exactly what it counted when it is freed. A function with a type that has
no form, even converted (`HostBridges.typeThatCannotCross`), is `NotCallable`, and `vm.function` and `vm.call` refuse
it with a message naming the function and the type: what the host cannot pass or receive is refused when it asks for the
entry point, not at the call.

**Host functions taking collections.** A host function's parameter may be a Java array of a type that has a script type,
or of arrays (`int[]`, `String[]`, `MonsterDef[]`, `int[][]`): an `Array<T>`. A `java.util.List<X>` parameter is a
`List<X>`, but only through the generic method of a host interface, since a `MethodHandle`'s type erases `X`; a raw
`List` is refused with that reason. The function's call-site type takes the storage (`ColumnStorage`), and
`HostFunctions.withCollectionParameters` adapts the implementation with `filterArguments`: the copy is made at each
call, from the storage the script passes, which the script keeps owning (5.5). Engine-level host functions take
collections as VM-level ones do: their call sites are created in `EngineDefinitions.Builder.build`, once the engine's
classes and records, which the forms need, are known. A host function cannot return a collection, nor take an `Option`,
and a Java enum mapped with `mapEnum` is no parameter type of its own: their storage would be the host's to create,
charged to no script, and scripts build collections themselves at no cost to the boundary.

**Exports.** `Vm.exports(module)` and `CompiledModule.exports()`, the latter before installation, list a module's
exports in source order (`Exports.of`): each an `Export` with the name, the `Inspection.Kind`, the `TypeInfo` and the
`SourceLocation` of the declared name. `TypeInfo` is a sealed tree of the script type as the host can use it: a `Struct`
lists the records that stand for it, so a host finds every exported `MonsterDef` without parsing type names; an
`EnumType` its module, variants and whether one has fields; `ListOf`, `ArrayOf`, `MapOf`, `OptionOf`, `ResultOf`,
`NullableOf` their parts; `JavaClass` the class; `Opaque` the class of an opaque Java type; `FunctionOf` the
signature, named as scripts write it (`fn(i32)` for a function without a value); `Other` the rest by name. The same
tree types the engine's listing (`VmDefinitions`, 5.15), which also lists the mapped enums, each with the constants of
its Java enum and the host's description. `Builtin` is a record with one constant per built-in type (`I32`, `I64`,
`F32`, `BOOL`, `STRING`, `UNIT`), whose constructor refuses any other name, so a host compares with the constants and
no misspelt name can exist. An enum would have suited a closed set better, but `Enum.name()` is final and returns the
constant's name, `I32`, where `TypeInfo.name()` must return `i32`.

**Checking a function without a VM.** `CompiledModule.functionMismatch(name, interface)` tells whether `vm.function`
will accept an exported function through a host functional interface, and what differs if not, from the compiled
module alone, so that a host reports every wrong signature of a mod when it loads it. Both go through
`HostCalls.mismatch`, the one statement of the rules: a function that cannot be called at all (a coroutine, or a type
that cannot cross) gets `callable`'s message; then the arity, then a method returning a value of a function without
one; then, for a function the typed paths carry, each parameter and the result must be exactly the JVM type of its
host call site, and for any other each must have a form as the method declares it. The VM's call site does not exist
before installation, so the JVM type is computed (`HostCalls.hostMethodType`): the scalars' classes as for a host
function (`FunctionSignature.jvmClassOf`), a nullable type's base class, the primary record of a struct, which is
the type the call site gets from the module class's method or bridge. `Vm.function` throws the message the check
returns, and builds its entry point only after it, so the converting path builds forms that cannot fail. The message
names the function, the module and the interface, then the parameter (index and name) with its script type and both
Java types, the counts, or the result.

**Reporting at a declaration.** `Diagnostic.error(location, code, message, source)` builds an error at a location the
host has, such as `Export.location()`, under a code of the host's choosing: its `render()` shows the source line and
carets as the compiler's do (3.6). The source must be the one the location names, so the line shown is the right one.

**Host function failures.** A `JAVA_EXCEPTION` trap's message is `java exception: ` followed by the cause's
`toString()`, its class and message, so that the trap alone says what failed. A `HostFunctionException` is the host's
way to report a problem of the script, such as an unknown monster name: the trap's message is then the exception's
message alone. `ScriptTrap.location()` is the innermost script frame's position, and `render()` gives `source:line:
message` followed by the script stack trace, one frame a line. The position has the line only: a frame's position comes
from the line number table of the generated class (5.6), which records no columns, and a column for every call would
need a table of its own in each class. The trap's kind stays `JAVA_EXCEPTION` either way: only the message tells the two
apart.

**Known limits.** A `Map` crosses to the host only. Host functions take collections, never return them, and take no
`Option` and no enum mapped with `mapEnum`. A constant that is not exported reports that the module exports no constant
or variable of that name, since nothing at run time remembers it.
