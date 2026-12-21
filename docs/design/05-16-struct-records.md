### 5.16 Struct records *(M4)*

Structs cross the Java boundary as Java **records**, by copy, always in generated code
([language 10.9](../language/10-java-integration.md)). A struct value is never an object inside the VM (4.1); a record
is built only where a struct goes to Java and taken apart where one comes from Java.

**Declaring.** `Engine.Builder.declareStruct(R)` (or `declareStruct(R, name)`) makes the record `R` an **engine struct
type**: an engine-level definition at a one-segment path, its script name, with the signature
`Signature.StructSignature`, like a declared class (5.15), visible to every module and snippet of the engine's VMs and
never redefined; its fields are the record's components, in order. `mapRecord(R, structName)` maps another record to an
existing struct, a built-in vector type or one `declareStruct` declares, before or after the call; several records may
map to one struct, which is how a host uses its own vector class, or those of two libraries. The name is checked at the
call, as for `declareClass`; the records are checked at `build()` (`StructRecordsBuilder`), with an
`IllegalArgumentException` naming the record and the reason, in this order: M3's class checks (public, exported to the
unit loaders' unnamed modules, unless one of the builder's lookups opens it, 5.15; not forbidden), a record class, no
type parameters, component names that are field names a script can write (an identifier, `Lexer.isIdentifier`, that is
not a keyword: no `$`, whose linkage names would otherwise collide, `b$c` with the field `c` of `b`), not declared as a
class nor declared or mapped twice; the mapping's target struct; the component types (`int`, `long`, `float`, `boolean`,
`String`, a declared class or enum, or a record declared or mapped as a struct); no containment cycle; depth, then
scalar count (the limits of script structs); last, a mapping's components against the struct's fields, in name, order
and type. A component is nullable by a JSpecify annotation on its type, else by the null-marked scope of its accessor
(`Nullness.isComponentNullable`); a nullable record component is a field of type `Option<S>`.

**Primary records.** The host-facing forms that name no record class (`vm.call`, `vm.function` and the untyped
`vm.evaluate`) exchange a struct's values through one record class, its **primary record**: the record of
`declareStruct`, or for a built-in type the first record mapped to it, in builder call order. A host whose interfaces
use another mapped record must map that one first. A typed snippet and a struct global variable name their record
class, which may be any record declared or mapped to the struct.

**The table.** `StructRecords` (in `internal.java`) holds each engine struct with its records, the primary first, and
each record with its struct. It is part of the engine's `JavaClasses`, built before the class models, so it travels with
every definitions snapshot (5.11) and the compiler reads it on any thread. An engine builder can build several engines,
so each `build()` makes new `StructSymbol`s and adds their `StructSignature` definitions to a copy of the builder's
table. For the class-level rules a struct record is a declared class: export check, binary-name collisions, loader
visibility (5.3), the restricted stack-map hierarchy (3.5), and initialisation at `build()` (5.15). But it is no class
**type** in scripts: a Java signature type that is a struct record is classified as `JavaValueType.StructRecord` before
M3's rules for declared, seen-as-declared and opaque classes, so it is always its struct (or `Option` of it in a
nullable position), never a class, nor seen as a declared sealed supertype; `new Position(...)` and a `Position p`
pattern are E0229, and in pattern analysis a struct record permitted by a sealed type stops the sealed closure (3.7).
The engine-aware audit (`JavaMemberAudit`, 5.4) accepts of a struct record exactly `new`, the `invokespecial` of its
canonical constructor and the `invokevirtual` of its accessors, or for a record opened through a lookup, or with a
component of such a type, the host members of its canonical constructor and accessors (5.15). Members of declared
classes that take or return struct records are in the class model like any other.

**Crossing in generated code** (`RecordLowering`, 3.4). A record crosses at a Java method or constructor's argument
and result, a Java field read or write, and a host function's argument and result:

- **Java to script.** The call or field read stores the record object in a hidden local whose type is the record
  object's (`OpaqueType(R)`, nullable in a nullable position); a non-null position is checked with `checkReturned`
  (a host function's adapter checks its own result). Then one `RecordAccessor` per component reads the scalars in
  component order, a nested record stored in a hidden local of its own and read the same way, each non-null `String`,
  declared-class and record component checked with `checkReturned`, so a `null` nested record is a `java returned null`
  trap, never a `NullPointerException` from the next accessor. A record that may be `null` is an `Option`: result
  locals with neutral values, then an `if` on the record object writes `None`'s tag for `null`, else `Some`'s tag and
  the struct's scalars. Nothing is allocated.
- **Script to Java.** The struct's scalars are gathered, those that are not literals or local reads stored in hidden
  locals, then nested records are built into hidden locals, then one `RecordConstruction` (`new R`, `dup`, the
  components, `invokespecial` of the canonical constructor) stands at the argument's place. An `Option` is built into a
  hidden local, `null` unless an `if` on its tag builds `Some`'s record; a tag known from a literal decides without the
  `if`. At a Java argument or field write of an `Option<S>`, a plain `S` is accepted. This is **the one place a struct
  allocates**: one record per struct and nested struct, per crossing, never cached.

```
hero.moveTo(target);                   // Hero.moveTo(Position), Position mapped to vec3, non-null
    aload hero; new Position; dup; fload target$x; fload target$y; fload target$z
    invokespecial Position.<init>(FFF)V        // covered by its handler
    invokevirtual Hero.moveTo(LPosition;)V     // covered by its handler
let p = hero.position();
    aload hero; invokevirtual Hero.position()LPosition; dup; invokestatic JavaBoundary.checkReturned
    astore $0; aload $0; invokevirtual Position.x()F; fstore p$x; ...y...; ...z...
```

Every constructor and accessor call is a Java call with M3's handler (5.6): a record's exception traps with `java
exception` on the line of the script's call. A mapped call returning a record materialises a `Result` holding the
record object; its components are read after the join, under the `Ok` tag, so an accessor's exception traps and never
becomes an `Err`. The host avoids the allocation by offering methods with primitive parameters.

**Host functions.** A host function's signature (`FunctionSignature`) keeps its implementation's JVM type, which names
the record classes: it is the call site's type and the `invokedynamic` descriptor, so two host functions may use two
`vec3` records, and a redefinition with another record class is another signature (5.9). Generated code builds the
argument records before the `invokedynamic` and takes the result record apart after it, as for a Java method;
`HostCallAdapter`'s `null` check covers record results. No VM state is involved, so an engine host function's single
`ConstantCallSite` serves every VM (each unit calls it through a call site of its own, 5.20.4), and `HostCallShapes` pre-links the shape erased with records as `Object`. On an
engine builder, a host function may use the records declared or mapped before it; its signature is computed at
`build()` against the engine's `JavaClasses` (the builder keeps a placeholder for its path until then), since each
build makes new struct symbols. Host functions keep non-null types, so their records are plain structs.

**At the host entry: read everything, then construct; call every accessor, then write.** The host reaches script
values through exported functions, snippets and global variables, and these cross structs in generated code too,
under the register discipline (4.1): no host code (a record's constructor or accessor) runs between two register reads
or between two cell writes of one value.

- **Bridges.** An exported function whose compound types are all structs with a primary record, at least one
  (`HostBridges`), gets a public static **bridge method** `f$host` in its module class, built by `BridgeLowering` as a
  lowered function (the size check weighs it, `FunctionEmitter` emits it, line numbers and handlers come with it). It
  takes the primary record of each struct parameter in place of its scalars, calls every accessor of every record
  argument (nested records first into hidden locals, `checkReturned` on non-null components), calls `f`, reads every
  register of the result into hidden locals, and only then builds the result record. Every node of the bridge is at the
  function's name, the line its trap reports. The VM-owned host call site of the function targets `f$host`, so
  `vm.function` and `vm.call` bind to it as to any function (5.5), and script stack traces leave out an `f$host` frame
  that called `f`. The compiler reports for each exported function the first compound type that is not a struct with a
  primary record (`ExportedFunction.typeWithoutRecord`): such a function has no bridge. The host calls it through the
  converted calls of 5.19 when each of its types has a host form (an `Option`, an enum without fields, a collection);
  one with a sum type with fields, a `Result`, a struct the module declares, or a built-in struct no record is mapped to
  cannot be called from the host, and `vm.function` and `vm.call` throw `IllegalArgumentException` naming the function
  and that type (`HostBridges.typeThatCannotCross`).
- **Snippets.** A typed snippet whose expected type is `ScriptType.of(R)` returns an `R`: the expected result is
  `ExpectedResult.AsRecord(struct, record)`, part of the `SnippetKey` and of the snippet method's type, so two records
  of one struct are two cache entries. An untyped snippet whose value is a struct with a primary record returns that
  record; any other compound value is E0279. The lowering builds the record from the value's scalars as the block's
  value, and `$snippet` returns it (5.10).
- **Global variables.** A host defines a struct global with `defineVariable(path, ScriptType.of(R), initial)` or
  `defineReadOnlyVariable`; its `VariableSignature` holds the record class. The VM stores it as one cell per scalar
  (`Cells.newCell` of each scalar's type), which scripts read and write as a module variable's, each a
  `LinkageRequest.GlobalScalar` of the units that use it; a field is a place unless the variable is read-only (E0240
  names the whole path). The host reaches it through a **bridge unit** that `GlobalBridgeCompiler` compiles on the VM's
  thread for each definition: a class `script.$global` followed by a counter, generated directly with the Class-File
  API by `GlobalBridgeEmitter` (it has no source and its linkage list, the cells in layout order, is known before its
  code), audited by the sandbox audit, and defined in a loader of its own named `script:<global path>` (5.3). Its
  `get$host()R` reads every cell, then builds the record, nested records first; its `set$host(R)V` calls every
  accessor, checks each non-null reference component with `checkReturned` (a `null` is a `java returned null` trap that
  reaches the host before any cell is written), then writes every cell. Unlike the record code of compiled scripts,
  these calls have no handler: an exception of a record's constructor or accessor reaches the host unchanged. The
  `GlobalEntry` holds the unit only through two `MethodHandleProxies` instances of the fixed-shape interfaces
  `StructGetter` (`()Object`) and `StructSetter` (`(Object)V`), whatever the record, so the warm-up links them once
  (5.6). `GlobalVariable.get()` returns a new record and `set(Object)` requires an instance of exactly the variable's
  record class; the typed accessors throw `IllegalStateException`. The definition sets its initial value through
  `set$host`, so an invalid initial value leaves no definition behind; redefinition and unloading follow 5.9 and 5.10.
- **Tokens.** `ScriptType.of(R)` with a declared or mapped record names that struct, seen through `R`, resolved at the
  engine like a class token; `defineConstant` rejects it. Its nullable form would be an `Option`, which no `ScriptType`
  names, so it is rejected where the engine resolves it, with `IllegalArgumentException` naming the record.

**Costs** (milestone 4 benchmarks). A record passed to Java costs one allocation of the record per crossing, exactly
what Java allocates for the same call; a call through a bridge taking and returning a `vec3` costs about 1.8 ns more
than the same call on three `float`s (the accessors, the register reads and the result's construction) and allocates
the result record only.
