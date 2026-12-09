# Milestone 3: Java integration — implementation plan

This plan implements [design.md](design.md) (cited as "design N.N"). Each step is delegated to one implementation
agent, works in the worktree `.claude/worktrees/milestone-3` on the branch `milestone-3`, and ends with `./mvnw -B
verify` and `./mvnw -B -Pfast javadoc:javadoc` green and one commit on the branch with a message saying what now works
(Conventional Commits, subject only). A deviation from this plan is recorded as an amendment at the end of this file,
never made silently. A bug found in earlier code is first reproduced by a test.

Conventions that apply to every step: the brief's readability rules (descriptive names, no dense expressions, small
methods, comments on the operand stack in emitters); the parent's static analysis (NullAway, Checkstyle: 60-line
methods, complexity 12, at most 4 returns, no catching `Exception`/`RuntimeException`/`Throwable` in Java code);
`///` Markdown doc comments with lines kept under about 116 columns (Spotless splits longer ones); `@since 0.1.0` on
new public API; every public method checks its arguments first (`NullPointerException`, `IllegalArgumentException`,
`IllegalStateException`), as in M2. Every new diagnostic code gets an entry in `docs/DIAGNOSTICS.md` and at least one
script test in the step that adds it (`ScriptSuiteCoverageTest` enforces both); every new trap kind a script test.

## Diagnostic codes and messages

| Code  | Constant                      | Message                                                                     | Step |
|-------|-------------------------------|-----------------------------------------------------------------------------|------|
| E0243 | `NULLABLE_RECEIVER`           | `'%s' may be null; check it with 'if let' before using its members`         | 3    |
| E0244 | `AMBIGUOUS_CALL`              | `call of '%s' is ambiguous: both %s and %s apply`                            | 3    |
| E0245 | `JAVA_PRIMITIVE_VALUE`        | `a Java '%s' is not a script type; convert it with %s`                       | 3, 4 |
| E0246 | `PATTERN_NOT_SUPPORTED`       | `this pattern is not supported until milestone 4`                            | 5    |
| E0247 | `IF_LET_ALWAYS_MATCHES`       | `'if let' needs a value that may not match: a nullable value or a 'Result', found '%s'` | 5 |
| E0248 | `RESULT_NOT_MATCHED`          | `the result of '%s' must be matched with 'if let'; it can fail with %s`       | 6    |
| E0249 | `RESULT_IF_LET_NESTED`        | `'if let' on a 'Result' cannot be nested in an expression until milestone 4; assign it to a local first` | 6 |
| E0250 | `ARGUMENT_FORM_MISPLACED`     | `'%s' can only be used directly as an argument of a Java call or the value of a Java field assignment` | 4 |
| E0251 | `NOT_CONSTRUCTIBLE`           | `'%s' cannot be constructed: %s`                                             | 3    |
| E0252 | `WRONG_MEMBER_KIND`           | `'%s' is %s member; use it through %s`                                        | 3    |
| E0253 | `NOT_NULLABLE_TYPE`           | `only Java class types and 'string' can be nullable`                         | 2    |
| E0254 | `NULL_TYPE_NOT_INFERRED`      | `the type of 'null' cannot be inferred; write the variable's type`           | 2    |
| E0255 | `RESULT_FORM_MISUSED`         | `'%s' is a result form and needs a Java call or field read of type '%s' as its argument` | 4 |
| E0256 | `OK_OF_VOID`                  | `'%s' returns no value, so 'Ok' can only match '_'`                          | 6    |

Reused codes with new uses: E0201, E0202, E0205, E0210, E0216 (`because it is final`), E0229, E0230, E0237, E0238.

## Trap kinds

`TrapKind.CONVERSION_OUT_OF_RANGE` (`conversion out of range`), step 4. `JAVA_EXCEPTION` and `JAVA_RETURNED_NULL`
gain Java calls and field reads (Javadoc updated in step 3).

## Step 1. The class model and the engine declaration (no language change)

New internal package `be.imgn.script.internal.java` (with `package-info.java`, `@NullMarked`), holding everything
computed from reflection at `build()`; nothing in it is used by the compiler yet.

- **Public API** (design 1.1, 1.3, 12): `ClassDeclaration` (final; package-private constructor reached through
  `ApiAccess` if internal code needs it; becomes unusable after the configuration callback returns:
  `IllegalStateException`); `Engine.Builder.declareClass(Class<?>)` and `declareClass(Class<?>,
  Consumer<ClassDeclaration>)`; `ScriptType.of(Class<?>)`, `nullable()`, `isNullable()`, with value equality
  (`equals`/`hashCode` by class and nullability; the existing constants stay singletons). `ScriptType.of` rejects only
  what can never be declared (primitives, arrays, `String`, boxed, `Object`, forbidden types); "not declared on this
  engine" is checked where a token is used (step 2). `STRING.nullable()` is allowed; `I32.nullable()` and the others
  throw `IllegalArgumentException`.
- **`DeclarationOptions`** (internal record): what a `ClassDeclaration` collected (script name, exposed and hidden
  names and members, `nullMarked`, nullable and non-null member names, exception mappings by name and by member,
  `allowErasedParameters`). `declareClass` validates the class itself (design 1.2 list: public, kinds, not
  array/primitive/`String`/boxed/`Object`/forbidden, export to the probe module, script name rules, duplicate) and the
  options that need only the class (unknown member names or foreign `Member`s, mappings of `ScriptTrap`,
  `RuntimeException`, `Exception`, mappings on methods returning `long`/`double`/`short`/`byte`/`char`, a mapping name
  with no public method or constructor) and throws `IllegalArgumentException` saying why.
- **Probe module**: a tiny internal class loader (no parent, defines nothing) whose unnamed module is the probe of
  `Module.isExported(packageName, probe)`; created once (static holder). The internal-only entry that skips the export
  check for the runtime support package (design 10) is added here, used in step 8.
- **`ForbiddenTypes`**: the list of design 2.3, by class and by package, applied to arrays by element type.
- **`JavaClasses`** (immutable, the engine's table), built by `JavaClassesBuilder` at `Engine.Builder.build()`:
  - for each declared class a `DeclaredClass` (script name, `Class`, superclass/interfaces as declared classes,
    visible constructors, methods by name, fields by name, static and instance apart);
  - visible members by design 2.1 rules 1 to 5: public, not synthetic or bridge, declared by a declared class (walk the
    declared supertypes; overrides merged by name and erased parameter types, result type the most specific), no
    forbidden type, hide/expose applied (by name and by `Member`), unsafe generic parameters (2.1: class type
    variables, parameterized types with a non-`?` argument, generic arrays of them, method type variables used
    elsewhere in the signature) hide the member unless `allowErasedParameters`; unsafe field types make the field
    read-only; static members only on their declaring class; constructors only on concrete classes; `final` fields
    read-only;
  - each member as a `JavaMember` record: kind (constructor, method, field), static, interface owner, declaring
    declared class (design 7.1: the nearest declaring declared class is chosen per receiver at lookup), name, erased
    descriptor (`MethodTypeDesc` / `ClassDesc`), and per parameter and result a `JavaValueType` (see below) with its
    nullness, writable flag for fields, exception mapping (mapped classes, error type) for methods and constructors;
  - `JavaValueType`: one of primitive (`int`, `float`, `boolean`, `long`, `double`, `short`, `byte`, `char`, `void`),
    `String`, declared class, or undeclared (the Java class, with for results its **seen-as** type by design 2.4: the
    nearest declared supertype by the superclass chain then interfaces breadth first, else the nearest accessible
    undeclared class on its chain, opaque; arrays opaque by their own class, accessibility by element type);
  - members whose parameter types are inaccessible undeclared types are invisible (design 2.4 "Accessibility");
  - **boundary types**: every undeclared class mentioned by a visible member (after the accessibility mapping);
  - **nullness** by design 5.1: overrides, JSpecify type-use annotations matched by annotation type name
    (`org.jspecify.annotations.Nullable`, `NonNull`), `@NullMarked`/`@NullUnmarked` scope (method or constructor,
    class, enclosing classes, package, module; nearest wins), `nullMarked()`; type-variable uses (results and fields
    nullable, parameters non-null in null-marked code); enum constants non-null; inner-class constructor's outer
    parameter like any parameter;
  - **exception mappings**: for each mapped method an `ExceptionMappingInfo(classes, errorType)` where `errorType` is the
    first declared class on the superclass chain of the mapped type that is a supertype of every mapped type, else
    `string` (design 6.2); the runtime object (`ExceptionMapping`, step 6) is created from it later;
  - **collisions** (design 1.2): binary names of declared and boundary classes and the compiler-runtime list must map
    to one `Class` each, else `IllegalStateException` from `build()`;
  - **initialisation**: `Class.forName(name, true, loader)` for every declared class, in declaration order.
- **Engine definitions**: the script name of each declared class becomes an engine-level definition record with a new
  signature `Signature.ClassSignature(DeclaredClass)` (describe: `class com.example.Monster`), so that the existing
  conflict rules apply (a VM defining `Monster` or `Monster.x`, a builder constant `Monster`). Records are added in
  declaration order at `build()`; a builder constant or function conflicting with a class name declared earlier or
  later on the same builder is an `IllegalStateException` (from `declareClass` or from the definition, whichever comes
  second). `EngineState` keeps the `JavaClasses`.
- **Tests** (`internal.java.ClassDeclarationTest`, `JavaClassModelTest`, `NullnessTest`, `EngineTest` additions), with
  fixture classes in a test package (they need not be in the suite's fixture package yet): every check of design 1.2 and
  the option checks above; visible members through declared and undeclared supertypes, overrides with covariant
  results, field hiding, statics, constructors of abstract classes and interfaces, bridges and synthetics excluded,
  forbidden-type members and classes, `Object` and `String` rejected, `hide`/`expose` by name and member, unsafe
  generic parameters (each case of 2.1) and the opt-in, seen-as types (superclass first, then interfaces, opaque),
  inaccessible types (package-private, unexported package with a fresh module layer as in `IsolatedLayerTest`),
  boundary set, nullness (annotations, scopes at each level, overrides, type variables, enum constants, a class
  annotated with a JSpecify loaded by another class loader, and an unannotated class), error types of mappings,
  collisions (two classes of one name from two loaders), initialisation at `build()` (a fixture whose initialiser
  records it ran), conflicts with engine definitions, `ScriptType` tokens.

## Step 2. Java types in the language and at the API

Types, values of declared classes, nullability, and the runtime plumbing every later step needs; no member access yet.
Values come from Java through globals and host functions only.

- **Types** (design 3.1): `JavaClassType(DeclaredClass)`, `NullableType(Type)`, `OpaqueType(Class<?>)`,
  `JavaPrimitiveType(JavaPrimitiveKind)` (only declared, used from step 4), `ResultType` (step 6), `NullType`; `Type`'s
  `permits` grows. `displayName`: script name, `T?`, `<opaque com.example.Handle>`, `long`.
- **Assignability** (design 3.2): a new `internal.semantics.Assignability.isAssignable(Type from, Type to)`;
  `BindingContext.requireType` uses it instead of `==` (keeping the error-type rule). `if` branch unification (E0211)
  accepts one branch assignable to the other, taking the wider type. Every M2 path that requires a type goes through
  `requireType`; check them all (initialisers with a written type, arguments of script and host functions, assignments,
  returns, snippet results).
- **Type syntax**: `TypeSyntax` gains `nullable` (parser reads an optional `?` after the name; `?` is already a token).
  `BindingContext.resolveType` looks up built-in types, then the engine's declared classes through the global scope
  (a `ClassSignature` record at a one-segment path); `T?` for a declared class or `string`, else E0253.
- **`null`**: `null` (a keyword) becomes a primary expression of `NullType`, assignable to every `T?`; an inferred
  variable from `null` is E0254; `null` with no expected nullable type where one is required is E0210.
- **Equality** (design 3.3): `==`/`!=` between declared class types (and their nullable forms) when one is assignable to
  the other (`if_acmpeq`/`if_acmpne`); `== null`/`!= null` on every `T?` (`ifnull`/`ifnonnull`), either operand order;
  `string?` with `string?` or `string` by content through `Strings.equalsNullable(String, String)Z` (new support member);
  everything else E0202. No ordering operators on references. `print` and interpolation reject reference types (E0205
  and the interpolation equivalent).
- **JVM mapping**: `JvmTypes` maps the new types (declared class to its `ClassDesc`, nullable to its base, opaque to
  its class, `string?` to `String`); `LocalVariableTable` descriptors follow. Script functions can take and return
  these types; module variables of them use a new support class `ReferenceCell` (`get()Object`, `set(Object)V`, start
  `null`) with a `checkcast` after `get` (not for `Object`); `string?` too. `Cells` and the linkage of module variables
  are extended; `CompilerRuntime` gets the class and members.
- **Class loading**: `ScriptClassLoader`'s visible classes become the compiler-runtime list plus the engine's declared
  and boundary classes (one immutable map per engine, built in step 1's `JavaClasses` or next to it).
- **Stack map resolver** (design 8.1): `CompilerRuntime.classHierarchyResolver()` becomes a per-engine resolver built
  from `Class` objects: declared and boundary classes with their restricted superclass (nearest declared-or-boundary
  superclass, else `Object`), interfaces as interfaces, plus `Object`, `String`, `Exception`, `Throwable` and the
  support classes with their real superclasses; no default-resolver fallback. Used for building and for
  `ClassFile.verify` in tests. The compiler receives the engine's `JavaClasses` (through the `GlobalScope` or a new
  parameter of `Compiler.compile`; pick one and record it) so that it can build the resolver and look up classes.
- **Audit** (design 9.2, first part): `SandboxAudit.violations(byte[], JavaClasses)`: class entries and descriptors may
  name declared and boundary classes (boundary ones never as owners); the existing `violations(byte[])` keeps meaning
  "no declared classes". `StandardTestHost` passes its engine's table.
- **Host API** (design 1.3): `HostTypes` maps tokens and JVM classes against an engine (a declared class maps to its
  type; a token of an undeclared class is `IllegalArgumentException` where used); `Signature.FunctionSignature.methodType`
  maps declared classes to their classes; global variables of `T`, `T?` and `string?` with a `ReferenceCell`;
  `GlobalVariable.get()` `@Nullable`, `set` checking the value (`isInstance`, nullness); `defineVariable` and `vm.call`
  checking the same way; host functions with declared class parameters and results (non-null; `HostCallAdapter`'s
  `null`-result trap extends to every reference result); host interfaces of `vm.function`/`vm.snippet` with declared
  classes; the `vm.function` proxy null-filters reference arguments with `NullPointerException` naming the parameter
  (a `filterArguments` in the host entry). **Test first**: a test that passes `null` for a `string` parameter through a
  `vm.function` proxy and gets today's raw failure, then the fix. Constants stay the four M2 types
  (`IllegalArgumentException` otherwise).
- **Test suite infrastructure** (design 13.1): fixture classes in `be.imgn.script.testsuite.fixtures` (public, listed in
  the README, small, deterministic); the standard engine declares them all; `// setup: object PATH = FIXTURE(ARGS)`
  (a global variable of the fixture's type holding a new instance, arguments as literals of `i32`, `f32`, `bool`,
  `string`); `// setup: class FIXTURE [as NAME] [expose m, ...] [hide m, ...] [nullmarked] [map method:
  ExceptionFixture, ...]` (before any section; gives the file an engine of its own; `map` lands in step 6 but its
  syntax is parsed now); `// setup: variable PATH: TYPE = null` for nullable types; `TYPE` accepts declared class
  names and `?`. `TestScriptParserTest` covers the new directives. Only the fixtures this step needs are written now
  (`Counter`, `Entity`/`Hero`/`Named` hierarchy with an undeclared base, `Probe`); later steps add theirs.
- **Script tests** (`java/globals/`, `java/nullability/`, `java/types/`): Java-typed global variables, read-only ones,
  reassigning, `null` and `== null`, identity `==` (same and different objects, subtype and supertype), E0202 cases
  (opaque values come in step 3), `string?` equality, E0253, E0254, E0210 for `T?` into `T`, module variables and
  function parameters/results of class types, host functions taking and returning fixture objects (new fixture host
  functions in `TestFixtures`), the `java returned null` trap of a host function returning `null` for a class type,
  an `if` value over two sibling declared classes with an undeclared common superclass (design 8.1).
- **Java tests**: `StackMapHierarchyTest` (sibling merge as a variable and as an `if` value: verify, audit, run); host
  value checks (design 1.3); `ScriptTypeTest` additions; `IsolatedLayerTest`: declaring a class of a named module in a
  fresh layer, accepted when exported, rejected when not, and a script using it runs.

## Step 3. Members: construction, calls, fields, overloads, traps of Java calls

- **Binding**: `new Type(args)` (parser: `new` named-type `(` arguments `)` as a primary; `Expression.NewExpression`);
  member access on a declared class value or a class name (`MemberResolver` gains a Java branch before the M1 value
  members; a name resolving to a class definition as receiver means statics); fields as values and as places.
  Diagnostics: E0251 (interface, abstract, no visible constructor), E0252 (static through value, instance through
  class), E0243 (member on `T?`), E0230 (unknown member, and any member of an opaque value), E0229 (`new` of a name
  that is not a declared class).
- **Overload resolution** (design 4.2) in a new `internal.semantics.OverloadResolver`: applicability with
  assignability, `null` only to nullable parameters (the implicit numeric conversions arrive in step 4: the resolver
  gets a hook that step 4 fills), most specific by Java parameter types (`isAssignableFrom`, JLS 4.10.1 primitive
  order), E0238 when none applies (message lists the argument types), E0244 when ambiguous (two candidates with their
  Java parameter types, in declaration order). Deterministic: candidates in a stable order (declared class order,
  then `Class.getMethods()` sorted by name and descriptor, never hash order).
- **Bound tree**: `BoundExpression.JavaNew`, `JavaCall` (instance or static), `JavaFieldRead`; `BoundStatement`
  field stores and compound stores (`JavaFieldAssignment`, `JavaFieldCompoundAssignment`); each carries the resolved
  `JavaMember` and the owner chosen by design 7.1 (nearest declaring declared class on the receiver's static type
  chain). Results typed by `JavaValueType` → script type: `int` `i32`, `float` `f32`, `boolean` `bool`, `String`
  `string`/`string?`, declared class `T`/`T?`, undeclared seen-as type or opaque (`T?` when nullable), `void` unit,
  others `JavaPrimitiveType`. Members with those types are bound in this step, and a value of a `JavaPrimitiveType`
  anywhere but an expression statement is reported with E0245 already (its message's list of forms is filled in step
  4); arguments of those types are never applicable until step 4 adds the widenings and argument forms.
- **Places** (design 4.1): an assignment path whose last segments are fields of a declared class value (local, module
  or global variable, or a static field through a class name); `final` and read-only (unsafe generic) fields E0216
  (`because it is final` / `because it is read-only`); writes checked with the parameter mapping (design 2.4); compound
  assignment evaluates the receiver once (the lowering stores it in a hidden local, as `for` does for its bound).
- **Lowering**: compound field assignment into a hidden receiver local plus a plain store.
- **Emission** (design 7.1–7.5): `new`/`dup`/args/`invokespecial`; `invokevirtual`/`invokeinterface`/`invokestatic`
  with the interface flag; `getfield`/`getstatic`/`putfield`/`putstatic`; `checkcast` to the seen-as declared class
  after a result of an undeclared class type (design 7.2); `dup` + `JavaBoundary.checkReturned(Object)V` after a
  non-null reference result (method or field) — not after constructors; for every method and constructor call an
  exception-table entry covering exactly the invoke instruction, catching `java/lang/Exception`, with its handler
  (`invokestatic JavaBoundary.trap(Exception)Exception`, `athrow`) emitted out of line after the normal path, jumped
  over, under the call's line number entry. A new emitter class `JavaEmitter` groups this, commented with the operand
  stack. Line entries mark each Java call.
- **Runtime**: support class `JavaBoundary` (`trap`, `checkReturned`; no static initialiser) and the allowlist rows of
  design 9.1 for them; `CompilerRuntime` keeps the support list and its test in sync.
- **Audit** (design 9.2, rest): member references must name a declared class that declares a visible member with that
  exact name and descriptor, invoked the right way (`invokestatic` for statics, `invokeinterface` iff the owner is an
  interface, `invokespecial` only for `<init>` after `new` of the same class); `new` only of declared classes with a
  visible constructor; `put*` only on writable fields; every exception-table catch type `java/lang/Exception`.
- **Size check** (design 7.7): Java call nodes estimated with their handler; constant-pool estimate counts each
  distinct member (five entries) and class (two); `CompilerLimitsTest` checks the allowance against a real class with
  many Java calls.
- **Fixtures**: `Counter` completed, `Overloads`, `Failing` (throws checked, unchecked, and calls back into the VM
  through a host function whose trap must pass through), `Escapes` (design 9.3 members), `Direction` (Java enum).
- **Script tests** (`java/construction/`, `java/methods/`, `java/fields/`, `java/statics/`, `java/overloads/`,
  `java/inheritance/`, `java/opaque/`, `java/exceptions/`): each form of design 4.1, chained calls, evaluation order
  (a `Probe` records argument order), void methods as statements and E0213 as values, field reads seeing Java's writes,
  compound field assignment evaluating the receiver once, `final` fields, overload choices (including `m(long)` over
  `m(double)` once step 4 lands: write that file in step 4), E0244, E0238, inherited members through declared and
  undeclared classes, interface calls, static fields of a Java enum, opaque values passed back to Java and their
  E0230, the `java exception` trap (checked and unchecked) with its line, a `ScriptTrap` passing through a Java call
  unchanged (the nested call's kind and line), the `java returned null` trap of a non-null method and field.
- **Java tests**: `JavaCallBytecodeTest` (no allocation besides the constructed object, owners are declaring classes,
  one handler per call, line numbers of handlers); `SandboxAuditTest` hand-built classes (design 9.3 list); a trap's
  cause and script stack for an exception without stack trace thrown deep in Java code; `ScriptClassLoader` refusing an
  undeclared name.

## Step 4. The other Java primitives

- Binder (design 4.5): `JavaPrimitiveType` values are valid only as the argument of a result form, directly as an
  argument of a Java call or the value of a Java field assignment (when the parameter or field accepts it by a lossless
  widening), and as an expression statement; elsewhere E0245, naming the forms that convert it.
- Implicit lossless widenings (JLS 5.1.2 minus `int → float`, `long → float`, `long → double`) into Java parameters and
  fields only; the overload resolver's hook from step 3 uses them for applicability; specificity already follows JLS.
- Result forms `i32.fromLong`, `i32.wrapLong`, `f32.fromDouble`, `i32.fromShort`, `i32.fromByte`, `i32.fromChar` (as
  built-in functions of the `i32`/`f32` receivers, whose argument must be directly a Java call or field read of the
  matching type: E0255 otherwise); argument forms `i32.toShort`, `i32.toByte`, `i32.toChar` (E0250 outside a Java
  argument or field value).
- Emission (design 7.6): `i2l`, `i2d`, `f2d`, the JVM widenings, `l2i`, `d2f`; support class `JavaConversions`
  (`fromLong(J)I`, `toShort(I)S`, `toByte(I)B`, `toChar(I)C`, trapping with `conversion out of range`); allowlist rows.
- `TrapKind.CONVERSION_OUT_OF_RANGE`; LANGUAGE.md 15's row.
- Fixture `JavaNumbers`. Script tests in `java/primitives/`: each form at its bounds and out of range (trap), each
  widening, each misuse (E0245, E0250, E0255), `m(long)` chosen over `m(double)` for an `i32`, `m(double)` chosen for
  an `i32` when only `m(float)` and `m(double)` exist (the documented difference), discarding a `long` result.

## Step 5. `if let` over nullable values

- Parser: `if let pattern = head-expression` in `if` statements and expressions, `else if let`; pattern syntax of
  design 4.6 (name, `_`, name `(` pattern `)`), E0246 for anything else with resynchronisation at `=`; new syntax nodes
  `Pattern` (sealed: `BindingPattern`, `WildcardPattern`, `VariantPattern`) and an `IfArm` that holds either a
  condition or a let-condition (record the choice).
- Binder: a binding or `_` on `T?` narrows to `T` in the arm's block (a new immutable local); E0247 on a non-nullable
  scrutinee; `Ok`/`Err` patterns report E0210 on a non-`Result` scrutinee (the `Result` case is step 6); `if let` as a
  value needs `else` (E0212); branches unify as in step 2.
- Bound tree, lowering and emission: the scrutinee is evaluated once into a hidden local or kept on the stack,
  `ifnull` to the next arm, the binding stored, the arm emitted; `LocalVariableTable` entries for bindings. The
  completion analysis treats `if let` like `if`.
- Script tests in `java/iflet/`: statement and value forms, `else if let` chains, `_`, shadowing, the binding's scope,
  `string?`, nested `if let`, each E0246 form, E0247, E0212.

## Step 6. Exceptions mapped to results

- Types and binding (design 6.2, 6.3): a call of a method with an exception mapping has `ResultType(T, E)` (`E` from
  step 1's error type: the declared class's type, or `string`); it is valid only directly as the scrutinee of an `if
  let` (E0248 elsewhere, statements included); `Ok(p)` binds `T` (E0256 for a binding when `T` is unit), `Err(p)` binds
  `E`; the **stack-empty flag** of design 6.3 tracked in `BindingContext` (set at function bodies, top level, snippets;
  inherited and cleared per design 6.3's lists, compound assignments clearing it); E0249 where it is clear.
- Runtime: support class `ExceptionMapping` (immutable, holds the mapped classes; `matches(Exception)Z` by
  `isInstance`), created by `JavaClasses` from step 1's info; `JavaBoundary.messageOf(Exception)String` (message, else
  simple class name); a new `LinkageRequest.ExceptionMapping(className, memberKey)` resolved at installation to the
  engine's object, named `Class$member` (with the descriptor's hash or overload index when overloads differ in
  mapping; record the scheme).
- Emission (design 7.5): the call's handler for a mapped call tests the mapping (`dup`, `ldc` mapping, `swap`,
  `invokevirtual matches`, `ifeq` to the trap sequence), converts the exception to `E` (`checkcast` or `messageOf`),
  stores or pops it, and jumps to the arm or the `else`; the normal path stores or pops the result and goes the other
  way.
- Test host: `// setup: class ... map method: ExceptionFixture, ...` now applies; exception fixture classes in the
  fixture package.
- Script tests in `java/results/`: `Ok` and `Err` arms, `_`, a void method's `Ok(_)` and E0256, `E` as a declared
  exception class (its members callable) and as `string` (message and no-message cases), an unmapped exception still
  trapping in a mapped method, a subclass of a mapped type, a mapping by `Member` on one overload, every E0248 position
  (statement, `let`, argument, operand, return), every E0249 clearing position of design 6.3 (operand, argument,
  receiver, interpolation, compound assignment to a local, module/global/field assignment values, module variable
  initialiser, `print` argument, a statement in a value block that is an operand) and every allowed position (each runs
  and resumes correctly after a mapped exception).

## Step 7. Sandbox suite and adversarial tests

- `java/sandbox/` scripts of design 9.3, each expecting its compile error: `getClass()`, inherited `Object` members,
  members inherited from undeclared superclasses and interfaces, opaque results and seen-as types, generic erasure
  (`List<Monster>`, a container's hidden `add(E)` and read-only `E` field, `Key<T>`/`T`, `List<String>` into
  `List<Monster>`), arrays, `Object` handing back a `Class`, hidden and exposed members, statics through values, `==` on
  opaque values and `string` against `Object`, writing a seen-as supertype into an undeclared-class field,
  package-private superclass methods.
- Java tests: `declareClass` of every forbidden type and of unexported packages (already in step 1: check coverage),
  and an audit test that every class compiled from `java/sandbox/`-adjacent valid scripts references only declared,
  boundary and allowlisted entries (the suite does this already; add a test that a deliberately widened `JavaClasses`
  would be caught, by auditing a class compiled against a larger engine against a smaller table).
- Review the suite for missing coverage of design sections 2 to 6 and fill the gaps.

## Step 8. Warm-up

- `RuntimeWarmUp` (design 10): every new support method on every path; an internal engine declaring `WarmUpTarget`
  (runtime support package, through step 1's internal entry that skips the export check; a test checks that the public
  `declareClass` rejects it) and a warm-up module that constructs it, calls instance and static methods, reads and
  writes fields, traps through an unmapped exception, takes an `Err` from a mapped one, traps on a `null` result, and
  uses a `ReferenceCell` variable.
- `RuntimeWarmUpTest` (every allowlisted support method called) and `WarmUpCoverageTest` (Java calls, both exception
  paths and null checks deep in a recursion initialise no class).

## Step 9. Example and benchmark

- `script-examples`: `be.imgn.script.examples.guards` (design 15) with its script resource, host, README entry and
  transcript test.
- `script-benchmarks`: `JavaCallBenchmark` (instance getter and setter, static method, a mapped call on its normal
  path, each against Java), run with `-prof gc`; figures in `docs/milestones/03-java-integration/benchmarks.md` in M2's
  format (machine, JDK, command).

## Step 10. Documents and final check

- LANGUAGE.md and DESIGN.md as design 18 lists (including DESIGN.md 5.4's catch types); DIAGNOSTICS.md complete; the
  suite README (fixtures, directives); `docs/MILESTONES.md`. Sweep for stale statements about M3 ("later", "M3 adds").
- Full `./mvnw -B verify` from a clean checkout of the branch, `./mvnw -B -Pfast javadoc:javadoc`.

## Risks

- **Stack maps and the restricted resolver.** A resolver mistake gives verifier errors at class load, not at
  compilation. Mitigation: every suite class is verified with `ClassFile.verify` and loaded and run; step 2's
  `StackMapHierarchyTest` targets merges.
- **Reflection order.** `getMethods()` order is unspecified; any ordering visible in diagnostics or bytecode must be
  sorted (step 3), or the same source could compile differently on two JVMs.
- **Annotation visibility.** Type-use annotations are visible only if JSpecify loads from the class's loader; tests
  include the "not loadable" case.
- **Scope of step 1 and step 3.** Both are large. Agents may split them into two commits each if the diff gets hard to
  review; the split is recorded as an amendment.
- **Checkstyle limits** in the overload resolver and the class model builder: keep them in small classes and methods.
- **Initialising host classes at `build()`** runs host code at engine construction; documented on `declareClass`.
- **The position flag** (step 6) must follow the emitter's real stack behaviour: tests run every allowed position
  through a mapped exception, so a wrong "allowed" shows up as a verification failure.

## Amendments from the plan review, round 1

These amendments take precedence over the step texts above where they differ.

1. **Warm-up grows with each step (B1).** `RuntimeWarmUpTest` requires `RuntimeWarmUp` to call every non-bootstrap
   support member of `CompilerRuntime.members()`. So every step that adds an allowlisted support member also adds its
   warm-up calls, on every path (normal and trapping): step 2a (`ReferenceCell`, `Strings.equalsNullable`), step 3a
   (`JavaBoundary.trap`, `checkReturned`), step 4 (`JavaConversions`), step 6 (`ExceptionMapping.matches`,
   `JavaBoundary.messageOf`). Step 8 keeps only the `WarmUpTarget` engine and module, the public-rejection test and the
   `WarmUpCoverageTest` extension. Support classes follow the existing rules their tests enforce: no static
   initialiser, no lambdas, no string `+` (use the existing helpers).
2. **Per-engine plumbing, decided (S1).**
   - `GlobalScope` gains `JavaClasses javaClasses()`; the engine's `DefinitionTable` snapshot carries the engine's table
     (an empty table for engines without classes), so `VmDefinitions`, background compilation and the VM's live
     scope all reach it without new parameters to `Compiler.compile`.
   - `ModuleClassEmitter.classFileApi()` becomes `classFileApi(JavaClasses)` (the resolver of design 8.1); every caller
     is updated (`SnippetClassEmitter`, `HostCallShapes`, `StandardTestHost`, `EmitterTest`, `CompilerLimitsTest`,
     `HostCallShapesTest`).
   - `ModuleInstaller.defineUnit` takes the visible-class map (the engine's: runtime list plus declared and boundary
     classes) instead of reading `CompilerRuntime.loadableClasses()`.
   - `HostCallShapes` links each shape with its **erased** type (`type.erase()`, which is already the cache key), so
     the linker unit never names a host class; the linker's normal target returns a non-null `Object` for reference
     results, since step 2b extends the `null`-result trap to every reference type.
3. **Step splits (S2).** Steps 1, 2 and 3 are split, each part one agent and one commit, in this order:
   - **1a**: public API (`ClassDeclaration`, `declareClass`, `ScriptType.of`/`nullable`/`isNullable`/`name`),
     `DeclarationOptions`, the class-level and option checks, the probe module, `ForbiddenTypes`, `ClassSignature`
     definitions and conflicts (amendment 5).
   - **1b**: `JavaClasses`: visible members, unsafe generics, seen-as types, accessibility, boundary types, nullness,
     exception-mapping info, collisions, initialisation at `build()`, the build-time mapping check (amendment 7).
   - **2a**: types, assignability (including `SnippetBinder`), type syntax, `null`, equality, JVM mapping,
     `ReferenceCell` and module variables of Java types.
   - **2b**: loader and resolver per engine (amendment 2), engine-aware audit (class entries and descriptors), host
     API (globals, host functions, interfaces, value checks, the `vm.function` null filter test-first), snippets typed
     by classes (amendment 6), test-host restructuring and fixtures (amendment 15).
   - **3a**: `new`, method calls (with a single candidate or exact match only), field reads, emission with handlers
     and null checks, `JavaBoundary`, `Exception` on the loader's list (amendment 11), member-level audit, the
     `Counter`, `Failing`, `Direction`, `Nullness`, `Unannotated` fixtures and their tests.
   - **3b**: `OverloadResolver` (applicability, specificity, E0238, E0244, deterministic order), the `Overloads` and
     `Escapes` fixtures and their tests.
   - **3c**: field places, compound field assignment (hidden receiver local), instruction-level audit checks, size
     estimates.
   Steps 4 to 10 are unchanged in number.
4. **Nullness in the suite (S3).** Step 3a adds the `Nullness` (`@NullMarked` with `@Nullable` members, a generic
   type-variable result) and `Unannotated` fixtures, with `java/nullability/` files: a `@Nullable` result is `T?` and
   E0243 on it; `null` and `T?` into a nullable parameter; E0210 into a non-null one; `// setup: class Unannotated
   nullmarked`; type-variable results nullable; enum constants non-null.
5. **Class names before step 3 (S5).** Step 1a handles `ClassSignature` in every switch over `Signature`
   (`GlobalPathResolver`, `GlobalState`): a class name used as a value is E0231 (`'Monster' is a class, not a value`),
   assigning it is E0216 (`because it is a class`), and a member of it is E0230 until step 3a turns members into
   static member access. Java tests in step 1a; step 3a updates them.
6. **Snippets typed by classes (S6).** Step 2b: `ExpectedResult` from `ScriptType.of(C)` and `.nullable()`;
   `SnippetBinder` checks the result with assignability (`requireType`), not `!=`; `vm.snippet` with interfaces
   returning declared classes; `vm.evaluate` returning Java objects; `SnippetsTest` cases. The suite's `// snippet:
   TYPE` stays limited to built-in types and `any`; an `any` snippet whose result is a reference prints through the
   runner's text form, which for a Java object is a failure of the test (the runner rejects printing references), so
   suite files never evaluate one to a reference.
7. **Mapping visibility checked at `build()` (S7).** A mapping whose name (or `Member`) has no visible method or
   constructor once the member model is computed (hidden, unsafe generic, declared by an undeclared class) makes
   `build()` throw `IllegalStateException` naming class and member; tested in step 1b. Design 6.2's
   "`declareClass` time" is refined to "`declareClass` for what the class alone decides, `build()` for visibility".
8. **Step 7 additions (S4).** Step 7's list adds: string-based lookup (`static Object load(String)` in `Escapes`,
   result opaque); a member whose signature contains a forbidden type (invisible); a hidden member reached through an
   undeclared subclass instance; `getClass()` on an opaque value. The members are added to `Escapes` in step 3b.
9. **Size estimates for mapped calls (M1).** Step 6 adds the mapped handler (about 20 bytes) and three constant-pool
   entries per mapping constant to `ModuleSizeCheck`, with a `CompilerLimitsTest` case.
10. **Mapping linkage names (M2).** A mapping linkage entry is keyed by class, member name and erased descriptor; its
    constant is named `Class$member`, with `$n` appended (the overload's index in descriptor order) only when overloads
    of that name differ in their mappings.
11. **`Exception` on the loader's list (M4).** Step 3a adds `java.lang.Exception` to `CompilerRuntime`'s operand
    classes and the loader's visible map (DESIGN.md 5.4 lists it; the code does not have it yet).
12. **`<init>` audit (M3).** The audit checks an `invokespecial <init>` by owner (a declared class) and visible
    constructor descriptor; the verifier already ties it to an uninitialised object of that class, so no stack
    simulation.
13. **Read-only fields (M5).** A field read-only by the unsafe-generic rule reports E0240 (`because it is read-only`);
    `final` fields report E0216 (`because it is final`).
14. **`map` before step 6 (M6).** Until step 6, `// setup: class ... map ...` fails the test with "not supported yet",
    so a directive never silently does nothing.
15. **Test host restructuring (M9).** One standard engine is built once per test run and shared; a file with `//
    setup: class` directives gets an engine of its own; the VM is created after the file's directives are read. Early
    in step 2b, check that Surefire opens `be.imgn.script.testsuite.fixtures` to all unnamed modules (it holds no test
    classes); if not, add a test class there or an explicit `--add-opens` in the POM's Surefire configuration, and
    record which.
16. **E0245 before step 4 (M7).** Step 3a adds a fixture member returning `long` (on `Counter`) and an E0245 test;
    step 4 updates that test's expected message.
17. **Small choices and tests (M8).** Step 5 stores the scrutinee in a hidden local (never left on the stack across
    the branch), and adds tests for assigning to the binding (E0216, a `let`) and `Ok`/`Err` on a nullable scrutinee
    (E0210). Step 6 tests a mapped constructor (`"new"`). Step 3a tests an opaque module variable (the `checkcast`
    after `ReferenceCell.get`), opaque-to-opaque subtyping, and a local hiding a class name (design 1.4). The existing
    `globals/assignToMemberOfValue.script` (E0107 on assigning a member of a value) keeps its error for non-Java values
    (`title.length = 3` stays E0107 or becomes E0216; step 3c states which and updates the file).
18. **Step 1a extras (M10).** `ScriptType.name()` returns the Java name for class tokens (with `?` when nullable), and
    the `ClassDeclaration` Javadoc states that `hide`/`expose` narrow naming through that type only, that a member is
    hidden from scripts entirely only by hiding it on every declared class declaring it, and that public methods
    inherited from a package-private superclass are not visible.

## Amendments from the plan review, round 2

19. **`DeclaredClass` identity (S-1).** `DeclaredClass` is a record `(Class<?> javaClass, String scriptName)` with
    value equality, created by `declareClass` (step 1a). Step 1b's `JavaClasses` attaches the member model to it (a map
    from `DeclaredClass` to its members and supertypes); it never creates another. So `ClassSignature`, `JavaClassType`
    and `FunctionSignature` compare by value, and an engine-level host function whose type mentions a class declared
    earlier on the builder (design 1.3) builds its signature at once, as today.
20. **What 2a tests and what moves on (S-2).** Step 2a tests only what runs without declared classes: E0253, E0254,
    E0210 for `string?` into `string`, `string?` module variables, parameters, results and equality, E0205 on
    `string?`, and unit tests of `Assignability` and `JvmTypes` (including class types, built from a `DeclaredClass` in
    the test). Every class-typed end-to-end test (module variable, parameter, result, `if` value over classes, identity
    `==`), `StackMapHierarchyTest`, `IsolatedLayerTest`, the `TestScriptParserTest` directives and the Java-typed
    globals belong to steps 2b and 2c (amendment 24).
21. **Argument diagnostics (S-3).** For Java calls, as for M2's functions: a member name with **one** visible
    candidate (of that kind and arity) reports per argument (E0204 for the count, E0210 for a type, `null` into a
    non-null parameter included); several candidates report E0238 (none applies) or E0244 (ambiguous). Step 3a handles
    the one-candidate case and, for names with several candidates, accepts a call only when exactly one candidate's
    parameter types equal the argument types (E0238 otherwise); step 3b replaces that with the full resolver. Step 3a's
    suite files use only one-candidate names or exact matches, so 3b changes none of them.
22. **Host-call shapes of class types (S-4).** Step 2b adds a `WarmUpCoverageTest` case: a host function taking and
    returning a declared class, first called deep in a recursion, after another host function of the same erased shape
    was defined. If it initialises a class, `HostCallShapes` links and caches by the exact type instead of the erased
    one, and the linker unit's loader sees the engine's classes; the step records which.
23. **Wording of amendment 2 (m-2).** The VM's `DefinitionTable` and every snapshot it takes carry the engine's
    `JavaClasses`; `GlobalScope.EMPTY` has an empty table. Callers of `classFileApi()` are whatever calls it today
    (`ModuleClassEmitter.build` serves `SnippetClassEmitter`); `ScriptClassLoaderTest` and `CompilerRuntimeTest`, which
    use `loadableClasses()`, are updated with the loader change.
24. **Step 2b split (m-1).** Step 2b keeps the runtime and host API (loader, resolver, engine-aware audit, globals,
    host functions, host interfaces, value checks and the `vm.function` null filter, snippets typed by classes, the
    shape test of amendment 22) with Java tests. A new **step 2c** does the test host (amendment 15), the directives
    (`setup: object`, `setup: class` with its options including `allowerased` for `allowErasedParameters()`,
    `setup: variable ... = null`), the first fixtures, the runner's text form (amendment 27), and the class-typed
    script tests of steps 2 and 20.
25. **Size estimates with the nodes (m-3).** Step 3a adds the estimates of Java call nodes, handlers and member
    constants to `ModuleSizeCheck` when it adds the nodes; 3c adds those of field stores; step 6 those of mapped calls.
26. **`SnippetBinder` (m-4).** Its result check moves to assignability in step 2a (not 2b).
27. **Runner text form (m-4).** Step 2c changes `StandardTestHost`'s text form so that a snippet result that is a
    non-`String` object fails the test ("a snippet section cannot print a Java object"), instead of calling `toString()`.
28. **Diagnostics table (m-5).** Steps by the split: E0253 and E0254 in 2a; E0243, E0245 (amendment 16), E0251 and
    E0252 in 3a; E0244 in 3b; the others as listed. Reused codes also include E0204, E0231 and E0240. Each code's
    script test lands in the commit that adds the code.
29. **Suite gaps (m-6).** Step 2c's `setup: class` option `allowerased`, used by step 7's opt-in file. Step 6 tests a
    binding pattern on a `Result` (E0210). Step 3a tests `Sub.staticOfSuper()` (E0230). Step 3c tests that
    `getHero().health = 3;` stays a syntax error (E0107). A file's own engine (from `setup: class`) declares every
    other fixture as the standard engine does, and replaces only the fixtures its directives name.
30. **Open choices closed (m-7).** Assigning a member of a non-Java value (`title.length = 3;`) keeps M2's diagnostic
    unchanged; `globals/assignToMemberOfValue.script` does not change. Between steps 3a and 3c, assigning a Java field
    reports what M2 reports for a member of a value; step 3c changes it and adds its files. Step 1b's `NullnessTest`
    first asserts that a JSpecify annotation on a fixture is visible through reflection in the test run, so a missing
    JSpecify at test run time fails loudly instead of making every type unannotated.

## Amendments during implementation

31. **Step 1a: class definitions recorded at `declareClass` (implementation).** The `ClassSignature` record of a
    declared class is added to the builder's engine definitions by `declareClass` itself, not at `build()`. The order
    of the definitions is then the order of the builder's calls, whatever their kind, and the conflict rule of step 1
    ("from `declareClass` or from the definition, whichever comes second") falls out of the existing table. The
    builder also keeps the declarations (`ClassDeclarations`, a list of `DeclarationOptions`) for step 1b, which
    builds `JavaClasses` from them at `build()`.
32. **Step 1a: option checks beyond the step text (implementation).** `ClassDeclaration` also rejects, with
    `IllegalArgumentException`: a varargs option given no element (`expose()` would otherwise be ambiguous between
    "no change" and "expose nothing"); `nullable`/`nonNull` names that are not a public method or field (`"new"`
    included: constructor results are never null); a name made both nullable and non-null. A `Member` belongs to the
    class when it is a public constructor of the class itself, or a public field or method of the class or one of its
    supertypes (so a method inherited from an undeclared class can be named exactly); whether it is visible is step
    1b's question. `mapException` by name rejects the name when any overload returns `long`, `double`, `short`, `byte`
    or `char` (the host maps the other overloads by `Member`). `ScriptType.nullable()` on a nullable token returns it.
33. **Step 1a: `ScriptType` value equality (implementation).** Since `ScriptType` now overrides `equals`, the existing
    identity comparisons of tokens (`DefinitionChecks`, `GlobalVariable`, the test suite's `SetupDirectiveParser`)
    use `equals`, as Error Prone's `ReferenceEquality` requires. `HostTypes` rejects class and nullable tokens with
    `the type 'T' cannot be used here` until step 2b maps them.
34. **Public fields in test fixtures (owner's decision, 2026-12-09).** The parent's Checkstyle `VisibilityModifier`
    rule applies to test sources and rejects public non-final fields, which field-access fixtures need. The owner
    approved using the parent's knob for this case: a test-only annotation `be.imgn.script.testsuite.ScriptField`
    (documented as marking fields that generated script code reaches) is listed in
    `checkstyle.visibility.ignoredAnnotations` in `script/pom.xml`, and every public non-final fixture field carries
    it. This is the one override of a parent setting in the project; DESIGN.md 1.2 records it (step 10). It is added by
    the first step that needs a public field fixture (step 1b), and no suppression is used anywhere.
35. **Step 1b: shape of the table (implementation).** `JavaMember` is a sealed interface with two records rather than
    one record: `JavaMethod` (constructors, named `<init>`, and methods, with a `Kind`) and `JavaField`; descriptors
    are derived from their value types. `JavaValueType` has five kinds: `Primitive` (with `void`), `JavaString`,
    `Declared`, `SeenAsDeclared` (an undeclared class seen as its declared supertype) and `Opaque` (an undeclared class
    or array, with the accessible `opaqueClass` its values are seen as). The per-class model is `ClassModel`
    (declared supertypes, constructors, methods and fields by name, sorted); `JavaClasses` adds the boundary types
    (sorted by name) and `reachableClasses()`, the runtime list plus declared and boundary classes by binary name,
    for step 2b's loader. An engine without classes shares `JavaClasses.EMPTY`.
36. **Step 1b: rules the design left open (implementation).**
    - *Inherited members.* A declaration by a declared supertype `D` is visible through `C` when it is visible on `D`
      by `D`'s declaration (rules 1, 3 to 5 and accessibility) and `C`'s declaration selects it (rule 4). Rule 5 needs
      both declarations to allow erased parameters for `add(E)` to show through a declared `MonsterBox extends
      Box<Monster>`'s own type. *Corrected by amendment 62:* this does not close the route, since a script can widen
      a `MonsterBox` to `Box` and call `add(E)` there; opting in on `Box` accepts heap pollution for its whole
      hierarchy.
    - *Overrides.* The declaration listed for an overridden method is the one with the most specific result, the
      nearest (`C`, its superclass chain, then its interfaces) on a tie. A `Member` given to `hide`, `expose` or
      `mapException` names a method and every override of it (same name and parameter types); a static method only
      in its own class.
    - *Fields.* The nearest visible field of a name hides the others, a static field of `C` included. A field whose
      type is not accessible (design 2.4) is read-only, as a parameter of that type hides its member: writing a value
      of a declared subclass would make the verifier load the inaccessible type.
    - *Nullness and mappings through a subtype.* A `nullable`/`nonNull` override of the class a member is seen through
      wins over one of the class declaring it; `nullMarked()` applies to the members its own class declares. The
      exception mappings of a member seen through `C` are the union of `C`'s and those of the classes declaring it.
    - *Interface order (design 2.4).* The breadth-first walk starts with the interfaces the class and then each of its
      superclasses name (nearest class first, each in declaration order), then their superinterfaces.
    - *Boundary types* are element types of arrays, never `String`; an inaccessible result or field type is not a
      boundary type, though it stays in the member's descriptor: step 2b's audit accepts a visible member's exact
      descriptor, and step 3a emits a `checkcast` to the seen-as or opaque class after such a result (design 7.2).
    - *Unsafe generics* follow design 2.1's three cases; reflection cannot tell `? extends Object` from `?`, so both
      are unbounded. **Orchestrator's decision, extending design 2.1:** a parameter (or field) whose type mentions a
      type variable is also unsafe when a bound of that variable, followed transitively through the bounds of other
      type variables (with a guard against cycles), is unsafe by those rules: `<T extends List<Monster>> void f(T)`
      is the same hole as `register(List<Monster>)`. This covers method type variables and class type variables
      used as bounds; a recursive bound such as `<T extends Comparable<T>>` is unsafe (a script could pass an
      unrelated `Comparable`), while `<T extends Comparable<?>>` and `<T extends Number>` stay safe.
      `allowErasedParameters()` opts in as for the other cases.
37. **Step 2a: choices the step left open (implementation).**
    - *Types.* `NullType` is an enum with one constant (`NULL`), `JavaPrimitiveKind` an enum of the five Java
      primitives that are not script types; `NullableType` rejects any base other than a Java class type, an opaque
      type or `string`. The JVM type of `NullType` is `Object` (an `if` whose branches are all `null` is still a
      value). `OpaqueType.displayName` uses `Class.getTypeName()`, so nested classes show with `$` and arrays with `[]`.
    - *Assignability* is `Assignability.isAssignable` plus `widerOf`, which `if` values fold over their branches left to
      right; E0211 names the type of the branches before the failing one and the failing branch's type, so M2's
      messages are unchanged. `string` and `null` have no common type (design 3.2), so `if c { "a" } else { null }` is
      E0211 even where a `string?` is expected.
    - *Type names* are looked up among the built-in types, then as a `ClassSignature` of the global scope; locals never
      hide a type. E0253 is reported at the whole type, `?` included, and the type becomes the error type; `?` after
      an unknown name reports only E0229.
    - *Equality* (`ReferenceEquality`, reached from `OperatorTable.resolveBinary` when the table has no entry): four new
      bound operators, `REFERENCE_EQUAL`/`NOT_EQUAL` (identity, or a test against `null`) and
      `NULLABLE_STRING_EQUAL`/`NOT_EQUAL`. `x == null` and `null == x` emit `ifnull`/`ifnonnull` on `x` without loading
      the literal; `null == null` and `string == null` are E0202. The "interpolation equivalent" of E0205 is E0232
      (`cannot convert 'string?' to 'string'`), since interpolation converts with the rules of `string(...)`.
    - *Constants.* `null` is not a constant expression (E0226). A constant whose annotation is `string?` keeps working
      as in M2: each use is the literal of its value, of type `string`.
    - *Size estimates.* `ModuleSizeCheck` counts two constant-pool entries per distinct class a variable read casts to.
    - *Left for step 2b:* `Cells.get`/`set` (the host's boxed access to cells) do not handle `ReferenceCell` yet, and
      `FunctionSignature.methodType` throws for the new types: neither is reachable before the host API accepts them.
38. **Step 2b: where the per-engine pieces live (implementation).**
    - *Resolver.* The restricted hierarchy of design 8.1 is `StackMapHierarchy.of(declaredClasses, boundaryTypes)` in
      the `java` package, built once per table and returned by `JavaClasses.classHierarchyResolver()`;
      `CompilerRuntime.classHierarchyResolver()` is removed, and `CompilerRuntime.operandClasses()` gives the runtime
      operand classes it describes. It describes the operand classes, `Exception` and `Throwable`, the declared
      classes and the boundary types; each class's superclass is its nearest described superclass, else `Object`.
      `JavaClasses.EMPTY` gives M2's hierarchy, which `HostCallShapes`' linker unit uses.
    - *Class lookup.* A small interface `ClassLookup` (`declaredClassOf(Class)`) is implemented by `JavaClasses` and
      by the builder's `ClassDeclarations`, so `HostTypes`, `HostFunctions.signatureOf` and `SnippetInterfaces` map
      Java classes to script types both for a VM (the engine's table) and for the builder's own host functions,
      which can use the classes the builder declared **before** them (a class declared later has no script type yet:
      `IllegalArgumentException`, tested).
    - *Loader.* `ScriptClassLoader` keeps the visible-class map it is given (the engine's `reachableClasses()`, already
      immutable and shared) instead of copying it per unit.
39. **Step 2b: signatures of exported functions (implementation).** `vm.call` and the `vm.function` proxy need each
    parameter's script type (nullability is not in the JVM type) and name (for the null filter's message). The
    compiler now returns them: `CompilationResult.exportedFunctions()`, a list of `ExportedFunction(name,
    parameterNames, parameterTypes, returnType)` (empty for snippets), and `InstalledModule` keeps an
    `HostCalls.ExportedCall(function, callSite)` per exported function. `vm.call` checks each argument with the host
    API's value rule (NPE `argument N` for a `null` under a non-nullable type, IAE for a wrong class); the typed entry
    point filters each `string` or class parameter with a null check whose message is
    `argument N ('name') of function 'f' of module 'm' is null, but its type 'T' is not nullable`.
40. **Step 2b: host value checks (implementation).** One rule, `HostTypes.requireValue(type, value, ...)`, serves
    `defineVariable`, `defineReadOnlyVariable`, `GlobalVariable.set` and `vm.call`: boxed built-in values of the exact
    class, instances of the declared class, `null` only under a nullable type (`NullPointerException` naming the
    parameter otherwise), and the message names the full type (`'string?'`, `'Hero'`). `GlobalVariable.set` checks the
    definition is live before the value. An undeclared class token is `IllegalArgumentException` (`the type 'X' cannot
    be used: its class is not declared on this engine`); constants reject class and nullable tokens (`a constant is
    of type i32, f32, bool or string`). The host-function `null`-result trap is built as `foldArguments(identity(R),
    check.asType((R)void))`, so it adds no downcast and its `LambdaForm`s depend only on the erased shape.
41. **Step 2b: snippet handles of nullable types (implementation).** A snippet compiled for `string?` or `C?` installs
    into a handle whose method returns `String` or `C` (Java cannot say "nullable" in a return type); the handle then
    returns `null` for a `null` result. `vm.snippet(String, Class)` with a method returning `C` expects `C` exactly
    (non-null), so `vm.snippet("maybeHero", HeroSnippet.class)` over a `Hero?` is a compile error.
42. **Step 2b: shapes of class types (amendment 22's outcome).** The `WarmUpCoverageTest` case (`host.same`, taking and
    returning a declared class, defined after `host.echo` of the erased shape `(Object)Object` and first called at the
    bottom of the 256-deep recursion) initialises no class: linking by the erased type stands, and `HostCallShapes`
    keeps no exact-type cache and no engine loader.
43. **Step 2b: audit scope (implementation).** The engine-aware audit accepts declared classes and boundary types,
    and arrays of them, in class entries and in every descriptor (own methods and dynamic call sites included).
    Member references whose owner is a declared class, the `new`/`putfield` checks and the restriction of boundary
    types to visible members' descriptors (design 9.2) come with the member references they check, in step 3a; until
    then a member reference to a declared class is rejected (tested). Allowing a boundary type in an own descriptor
    meanwhile grants nothing a `checkcast` to it does not: loading a class does not initialise it.
44. **Step 2b: Surefire and the fixtures package (amendment 15's check).** Surefire does **not** open or export a
    test-source package that holds no test class: checked with a temporary class in `be.imgn.script.testsuite.fixtures`
    and a test in `be.imgn.script`, `declareClass` failed with "does not export its package ... to the unnamed modules
    of script class loaders"; with a test class added to the package it succeeded, and so did an explicit
    `--add-exports be.imgn.script/be.imgn.script.testsuite.fixtures=ALL-UNNAMED` in Surefire's `argLine`. **Decision
    for step 2c:** add a test class to `be.imgn.script.testsuite.fixtures` (one that checks the fixtures themselves),
    keeping the POM free of module flags. The catch: Surefire opens only the packages of the tests **it runs**, so a
    single-test run (`-Dtest=ScriptSuiteTest`) still fails to declare the fixtures; step 2c either documents running
    the suite with the fixtures' test, or switches to the `argLine` if that proves a nuisance (the `argLine` must then
    start with `@{argLine}`, which the parent's JaCoCo agent sets). The same caveat is why `JavaTypeEmissionTest`
    builds its table with `TypeFixtures.scopeDeclaring` (no export check) and `StackMapHierarchyTest` keeps its
    fixtures in its own package.
45. **Step 2c: the test host and directives (implementation).**
    - *Fixtures.* Besides `Counter`, `Entity`/`Hero`/`Named` (with the undeclared `BaseObject` and its undeclared
      interface `Tagged`) and `Probe`, step 2c adds `Villain extends BaseObject implements Named`: design 8.1's `if`
      value needs two declared classes whose only common superclass is undeclared, and `Hero` and `Entity` have a
      declared one. Members are kept to what the scripts and step 3a need first (`Entity(String)` and `Hero(String)`
      with `name()` and `tag()`; `Counter` as design 13.1 lists it); later steps add theirs. The package's test class
      is `FixtureClassesTest` (amendment 44): Surefire is left without module flags, the README says to run it with
      `ScriptSuiteTest` when running the suite alone, and the standard engine's failure says the same.
    - *Engines.* `TestEngines` builds the standard engine once (lazily, on first use) and an engine per file with class
      directives; every engine declares every fixture class, in one fixed order.
    - *Directives beyond the step text.* `// setup: readonly object PATH = CLASS(ARGS)` defines a read-only object
      global (the read-only Java-typed globals of step 2's tests). A `// setup: class` directive needs at least one
      option (else it would do nothing), takes each option once, and comes before every section, every other setup
      directive and all code, one per class; a class it renames goes by its new name in the file's other directives,
      whose class names are those of the file's engine. `map` is parsed in full, then fails the test at parse time.
      Directive types: a class type is either nullable with `= null` or comes from `setup: object`; `?` applies to
      `string` and classes; constants stay `i32`, `f32`, `bool` and `string`. The constructor of `setup: object` is
      looked up at parse time, so a wrong argument list fails before anything runs.
    - *Host functions.* `newCounter`, `counterValue`, `incremented`, `describe(Entity)`, `nameOf(Named)`, `nullHero`,
      `probeReceive` and `probeReceived`. `TestFixtures` now defines the method-handle fixtures from a table of their
      types, which keeps `define` under the complexity limit.
    - *Text form (amendment 27).* A snippet result that is not a `String`, `Integer`, `Float` or `Boolean` throws
      `TestScriptException` (tested in `StandardTestHostTest`); a `null` result still prints nothing, as before.
    - *Guard.* `ScriptSuiteCoverageTest` checks that the README lists every fixture class.
46. **Step 3a: diagnostics the step left open (implementation).**
    - *E0252* reads `'x' is a static member; use it through the class 'C'` (static through a value) and `'x' is an
      instance member; use it through a value of type 'C'` (instance through the class name). A method named without
      a call is E0207 (`'C.m'` for a static, `'m'` for an instance method) when it is of the right kind, E0252 when it
      is not; a field called is E0208 with the field's type.
    - *E0251* also covers `new` of a type that is not a Java class (`new string()`: `it is not a Java class`); an
      unknown name stays E0229. Its other reasons: `it is an interface`, `it is abstract`, `it has no visible
      constructor`. A constructor is named `new C` in E0204 and E0238.
    - *E0243* is reported at the receiver for any nullable receiver, `string?` included, with the nullable type's
      display name (`'Hero?' may be null ...`).
    - *E0245* already names step 4's conversion forms (`convert it with 'i32.fromLong' or 'i32.wrapLong'`), from
      `JavaPrimitiveKind.conversionForms()`, so step 4 need not change the message. `print` of such a value is E0245,
      not E0205. A Java primitive result discarded by an expression statement is allowed: `long` and `double` are
      popped with `pop2`.
47. **Step 3a: emission details (implementation).** A call's line entry, and so its trap's line, is the line of the
    method's name (`JavaCall.nameSpan`), so a chain split over lines traps at the right line; `new` uses the line of
    its keyword. The `checkcast` (whenever the script type's class differs from the class the member's descriptor
    names, `Object` for an inaccessible opaque class included) and the null check come before the `goto` over the
    handler, so no stack map frame ever names a class scripts cannot access. The handler follows its call with no
    line entry in between, so it is under the call's line.
48. **Step 3a: `Throwable` on the loader's list (implementation).** The verifier loads `java.lang.Throwable` through
    the script class loader to check a handler's catch type and `athrow` (every Java call failed with
    `NoClassDefFoundError: java/lang/Throwable` without it). `CompilerRuntime` lists it as a *verifier-only* class:
    loadable, but not an operand type, so the audit still rejects it in class entries and descriptors.
49. **Step 3a: audit (implementation).** `JavaMemberAudit` holds the visible members of the declared classes by
    owner, name, descriptor and kind of reference (`Methodref`, `InterfaceMethodref`, `Fieldref`), and checks
    invokes (`invokespecial` only for `<init>`, the interface flag of `invokestatic`), field instructions (static or
    not; `put*` only on writable fields), `new` (a declared class with a visible constructor) and every handler's
    catch type (`java/lang/Exception`). So 3c's "instruction-level audit checks" are done; 3c only adds tests of
    `put*` as field writes are emitted. Design 9.2's narrower rule for boundary types ("only in descriptors of
    visible members' references") is not applied: own descriptors need them too (the initialiser of a module
    variable of an opaque type returns it, a local of one has it in the `LocalVariableTable`). A boundary type
    never owns a member reference (tested), which is what keeps its members out of reach.
50. **Step 3a: fixtures (implementation).** Members added for the tests: `Counter.plus(int)` (chaining) and
    `asLong()` (E0245); `Entity.health` (a `@ScriptField`), `hit(int)`, the statics `named(String)` (for
    `Hero.named()`'s E0230), `kindOf(BaseObject)` and `tagOf(Tagged)`, `asBase()` (opaque) and `sidekick()`,
    returning the package-private `Sidekick extends Entity` (seen as `Entity`); `Villain.lair()` returning the
    package-private `Lair` (an opaque `Object`); `Probe.receiveBoth` and `receiveAny(Object)`. `Failing`'s calling-back
    constructor takes a `BiConsumer<String, String>` (a parameterized type, so invisible to scripts) and the test
    host's new `callingBack()` function makes one bound to the VM. `Nullness<T extends Entity>` has a static factory
    and no public constructor (E0251's `no visible constructor`). `Direction` and `Unannotated` carry `@NullUnmarked`
    because the fixtures' package is `@NullMarked`. Java tests use `MemberFixtures` in the test package
    `be.imgn.script.internal.semantics` (no export check, amendment 44), except `JavaCallTrapsTest`, which lives in
    the fixtures' package. `StandardTestHostTest`'s rejected declaration now hides `stamina`: `Hero` has `health`.
51. **Step 3a: shared operand lists (implementation).** `Operands.of(Invocation)` and `Operands.of(JavaFieldRead)`
    give the operands of every invocation and field read in evaluation order; the tree walker, `ExpressionCompletion`,
    the lowerer and the lowering invariant test use them, which keeps their switches under the complexity limit.
52. **Step 3b: overload resolution (implementation).**
    - *Shape.* `OverloadResolver.resolve(candidates, argumentTypes)` is a pure function returning a sealed
      `Resolution` (`Resolved`, `NoneApplicable`, `Ambiguous(first, second)`); `JavaCallArguments` reports E0238 and
      E0244 from it, so the rules are unit-tested without a binder (`OverloadResolverTest`). Step 4's hook is
      `OverloadResolver.isWidenedTo(argumentType, parameterType)`, `false` for now; step 4 also inserts the
      conversions into the selected candidate's arguments.
    - *Arguments without a script value.* In the several-candidate path each argument first goes through
      `requireValue`, as in the one-candidate path: unit is E0213 and a Java primitive E0245 (not E0238); an
      erroneous argument makes the call fail silently. Step 4 relaxes the check for Java primitive arguments.
    - *"Declaration order"* (design 4.2, E0244) is the model's order: overloads sorted by erased parameter descriptor
      (amendment 35), since reflection has no source order. E0244 names each candidate as the call's name followed
      by the simple names (`Class.getSimpleName()`) of its Java parameter types: `'meet(Entity)'`,
      `'new Overloads(Named)'`; nullness is not shown, since specificity ignores it.
    - *Fixtures.* `Overloads` has no `long`/`double` overloads; step 4 adds them with its `m(long)`/`m(double)`
      files. `Escapes` is itself the generic container (`Escapes<E extends Entity>`, `add(E)` invisible, field `item`
      read-only), with the undeclared `EscapeHatch`, `EscapeRoute`, `Key<T>` and `EscapesSubclass` beside it. Design
      9.3's "generic method returning `T`" is the class type variable result `last()`: Error Prone
      (`TypeParameterUnusedInFormals`) rejects a method type variable used only in the result, and `<T> T m(T)` is
      invisible anyway. `size(List<?>)` lets a script pass the opaque `List` back. The few binding tests of `Escapes`
      are in `java/sandbox/`, where step 7 adds the adversarial files.
53. **Step 3c: field places (implementation).**
    - *Final or read-only.* `JavaField`'s `boolean writable` becomes `Writability` (`WRITABLE`, `FINAL`, `READ_ONLY`),
      so that `final` (E0216, `because it is final`) and read-only (E0240) are told apart; a field of an inaccessible
      type is `READ_ONLY` too. `writable()` remains, for the audit.
    - *Diagnostics.* A field is named `Type.field`, `Type` being the receiver's type or the class named:
      `cannot assign to 'Counter.LIMIT' because it is final`. A method assigned is E0216 with a new description,
      `because it is a method`; a member of the wrong kind is E0252 and an unknown one E0230, as for reads; a field
      of a nullable receiver, `string?` included, is E0243. The parser already makes `getHero().health = 3;` E0107
      (only paths are places), tested in `java/fields/assignToCallResult.script`. A member of a value of a built-in
      or opaque type keeps M2's diagnostics: `globals/assignToMemberOfValue.script` is unchanged.
    - *Types.* A plain store checks its value with the parameter mapping. A compound one applies its operator to the
      field read with the result mapping and stores the result; the two mappings agree on `i32`, `f32` and `string`,
      the only types with compound operators, so the result is always assignable. Until step 4, a `long` or `double`
      field accepts no script value (E0210, E0202 for a compound assignment): step 4's widenings make it writable.
    - *Bound tree and lowering.* The `JavaFieldStore` family (`JavaFieldAssignment`, `JavaFieldCompoundAssignment`),
      with `Operands.of(JavaFieldStore)` (receiver, value). `r.f op= e` lowers to a block declaring a hidden variable
      `receiver`; `Type.f op= e` reads the static field twice.
    - *Receiver once, tested from Java.* A place is made of names and fields only, whose reads have no side effects,
      so no script can count how often its receiver is evaluated. `compoundReceiverBeforeValue.script` checks the
      order instead (the receiver before the value, which a `Probe` records), and `JavaCallBytecodeTest` checks that
      the receiver chain is read once and kept in a local.
    - *Suite and tests changed.* `java/fields/fieldAssignmentNotYet.script` (E0230, amendment 30's interim) is replaced
      by the `java/fields/assign*` files, and `DeclaredClassNamesTest.aClassMemberCannotBeAssignedYet` by
      `onlyAWritableStaticFieldOfAClassCanBeAssigned` (E0252, E0216).
    - *Fixtures.* `Settings` (a static `volume`, `favourite` of type `Entity`, `title`, a nullable `motto`, a `final`
      `version`, `summary()`), declared by every test engine. `MemberFixtures` gains `Box.count` (static) and
      `Crate.contents`; the latter is read-only in Java tests, since the test package is not exported to scripts there
      (its type is not accessible), so those tests write `size` and `count` only.
    - *Size check.* A field store counts its member and owner class in the constant-pool estimate; its instruction
      (three bytes) fits in the statement's 16-byte node estimate.
54. **Step 4: the other Java primitives (implementation).**
    - *Conversion forms.* `JavaConversionForm` lists the nine forms as built-in functions of `i32` and `f32`
      (`BuiltinTable` lists them as such, so `i32.fromLong` without a call is E0207 and assigned E0216), compiled as
      `BuiltinCall`s: `JavaConversions` helpers, or the inline `l2i`, `d2f` and nothing for `short`, `byte`, `char`.
      A record, not an enum: Error Prone's `ImmutableEnumChecker` rejects an enum holding a `BuiltinFunction`.
    - *Widenings.* `OverloadResolver.isWidenedTo` holds the table (JLS 5.1.2 minus `int → float`, `long → float`,
      `long → double`; `byte → short` included). A widening is a new bound node `BoundExpression.JavaWidening`,
      inserted by `JavaValueChecks` into the selected candidate's arguments and into a field store's value, and
      emitted with `CodeBuilder.conversion` (`i2l`, `i2f`, `i2d`, `f2d`, nothing between `int`-sized types).
    - *Direct positions.* Java arguments are bound with `ExpressionBinder.bindJavaValue`, which reports unit (E0213)
      and keeps a Java primitive value only when it is directly a Java call, a Java field read or an argument form
      call (parentheses are transparent, as everywhere); any other expression of such a type, such as a block or
      `if` value, is E0245. A plain assignment binds its value before its place without requiring a value, and
      checks it as a Java argument when the place is a field, with `requireValue` otherwise.
    - *Mismatches.* A Java value of a type the parameter or field does not accept (a `long` into `int` or `double`)
      is E0245, with its conversion forms; an argument form or script value of the wrong type is E0210 naming the
      Java type (`expected a value of type 'short', found 'i32'`). With several candidates, a Java primitive argument
      takes part in resolution, so one that no overload accepts is E0238 (`no form of 'pick' accepts ('long')`):
      `java/overloads/argumentWithoutScriptValue.script` changes from E0245 to E0238 for its `long` argument.
    - *Diagnostics.* E0250 comes from `BindingContext.requireValue` (an argument form wherever a script value is
      required), and for an argument form used as an expression statement. E0255 is reported at the argument; an
      erroneous argument is silent, and a wrong argument count is E0204 naming `'i32.fromLong'`.
    - *Compound assignment of a field of a Java primitive type* (`numbers.total += 1;`) is E0245 at the place, naming
      the field's Java type and its forms (it was E0202): the operator would apply to a `long`, as in
      `numbers.total = numbers.total + 1;`, which is E0245 too. `numbers.total = i32.fromLong(numbers.total) + 1;`
      is the way to write it.
    - *Fixtures.* `JavaNumbers` (README row); `Overloads` gains `wide(long)`, `wide(double)`, `real(float)` and
      `real(double)` for the `m(long)`/`m(double)` and `m(float)`/`m(double)` files.
    - *Documents.* LANGUAGE.md 15's row was already there; LANGUAGE.md 10 still says the argument forms are valid
      only at calls, which step 10 rewrites (design 18).
55. **Step 5: `if let` over nullable values (implementation).**
    - *Syntax.* `Expression.IfArm` holds an `IfCondition` (sealed: `BooleanCondition(head)` and
      `LetCondition(pattern, head, span)`) and its block, so a chain mixes both kinds of arms. `Pattern` is sealed:
      `BindingPattern`, `WildcardPattern`, `VariantPattern(name, nameSpan, inner, span)`. The scrutinee is parsed as an
      `if` condition is, so a `{` at its outer level opens the arm's block.
    - *E0246.* `PatternParser` recognises the supported patterns by looking ahead, before consuming anything. Anything
      else is reported as a syntax error of its statement (so the statement is dropped and nothing more is reported
      about it: an `E02xx` code reported by the parser), and skipped up to its `=`, which is looked for through the
      tokens patterns are made of and balanced brackets only. Without such an `=`, a supported pattern reports the
      missing `=` (E0102), and an unsupported one E0246 at its first token, the rest being parsed as the scrutinee;
      `if let = x` is E0102 (`expected an identifier`).
    - *Bound tree.* `BoundIfArm(BoundCondition condition, BoundBlock block)`, with a constructor taking a `bool`
      expression for the arms lowering builds. `BoundCondition` is sealed: `BooleanCondition(head)` and
      `NonNullMatch(head, scrutinee, binding)`, the scrutinee a hidden variable and the binding `null` for `_`. Every
      condition evaluates its `head()` first and once, so the completion analysis, lowering (`withHead`) and the tree
      walker treat all conditions through it. Step 6 adds its `Result` condition beside `NonNullMatch`.
    - *Binder.* `IfConditionBinder` binds an arm in two calls, the condition then the block in a scope of its own
      holding the binding, so that the statement form still marks the block unreachable after a head that cannot
      complete. The binding is a `LocalKind.LET` variable: assigning it is E0216 `because it is a 'let' variable`; it
      may shadow any variable, a parameter with W0001 as any shadowing does. E0247 is reported at the scrutinee, also
      for `null` (`found 'null'`); an `Ok` or `Err` pattern is E0210 (`expected a value of type 'Result', found
      'string?'`) at the scrutinee on every value until step 6. After either, the binding has the error type.
    - *Emission.* The scrutinee is stored in its hidden variable, loaded and tested with `ifnull` to the next arm,
      then loaded and stored in the binding, whose `LocalVariableTable` scope is the arm's block; both variables are
      declared in a slot block around the arm, so the next arm and the `else` reuse their slots.
    - *Size check.* Each `if let` arm adds 20 bytes to its `if`'s estimate (four local loads and stores, `wide`
      included, and the `ifnull`), and each binding counts as a local in the constant-pool estimate.
56. **Step 6: exceptions mapped to results (implementation).**
    - *Types.* `ResultType(valueType, errorType)`, shown as `Result<T, E>`, is the `type()` of a mapped `JavaCall` or
      `JavaNew`; their `valueType()` is `T`. `ExpressionBinder.bind` reports E0248 for every expression bound except
      the scrutinee of an `if let` (`bindScrutinee`), so each position, statements included, gets it once, at the
      call (parentheses are transparent). E0248 names a constructor `new C`, and lists the mapped exceptions' simple
      names separated by `or`.
    - *Patterns.* A binding or `_` on a `Result` is E0210 `expected a value of type 'T?', found 'Result<string,
      GameException>'` (amendment 29; the expected text is this step's choice). E0249 is reported at the `let`
      condition, for `Ok`/`Err` patterns; E0256 at the inner binding. The bound condition is
      `BoundCondition.ResultMatch(head, variant, binding, mapping)`; `BoundCondition.binding()` gives any
      condition's binding.
    - *Stack-empty flag.* `BindingContext` starts with it set (top-level statements, snippets); `FunctionBinder` sets
      it for a body; `ExpressionBinder` clears it while it binds the operands of any expression but a block, an `if`
      or parentheses; `AssignmentBinder` keeps it only for a plain assignment to a local; `ModuleVariableBinder`
      clears it. A module variable's initialiser is emitted in a method of its own, whose stack is empty, so design
      6.3's rule is stricter than the bytecode needs there; it is kept as designed.
    - *Linkage (amendment 10).* `LinkageRequest.ExceptionMapping(seenThrough, memberName, descriptor)`: the class
      of the key is the declared class the member is **seen through** (the receiver's class; the declaring class
      for statics and constructors), since amendment 36 makes the mapping depend on it. The constant is named
      `Class$member` from that class's script name, `new` for constructors, with `$n` (the index among that model's
      overloads of the name, in descriptor order) when those overloads differ in their mappings. `JavaClasses`
      creates the `ExceptionMapping` objects at build, one per distinct mapping, keyed by class, name and
      descriptor; `VmRuntime` resolves the request to it.
    - *Runtime.* `ExceptionMapping` keeps the mapped classes in an array, so `matches` uses no iterator class. It is
      an operand class of `CompilerRuntime`, the type of its linkage constants, which is what the audit checks of
      them.
    - *Emission.* The binding's slot is declared before the call. The normal path stores the `Ok` binding or pops
      the value (nothing for `void`), then jumps to the arm or to the next arm; the handler (`dup`, `ldc`, `swap`,
      `invokevirtual matches`, `ifeq` to the trap) stores the `Err` binding (`checkcast E` or `messageOf`) or pops
      the exception, then jumps the other way; the trap sequence follows. `messageOf` runs the host's
      `getMessage()`, so its `invokestatic` has an exception-table entry of its own, catching `java/lang/Exception`,
      whose handler is that trap sequence: an exception thrown while the message is read traps as `java exception`
      at the call's line, like one thrown by the call (`GarbledException`, `unreadableMessageTraps.script`). The
      entry adds no code, so the size estimate is unchanged.
    - *Size check (amendment 9).* `MAPPED_HANDLER_ALLOWANCE` is 24 bytes per result arm (21 at most in real code),
      on top of the `if let` allowance. A mapping constant counts as a linkage constant, four entries rather than
      amendment 9's three (the dynamic constant, its name-and-type, its name and its index); the `ExceptionMapping`
      class and each declared error class cast to count as classes.
    - *Test host.* `map` takes `name: E` or one member with its parameter types' simple names, `pick(String): E`
      (`ClassDirective.Mapping`); `E` is one of the exception fixtures, by simple name. Fixtures: `GameException`
      (declared, with `code()` and `reason()`) and `Quests` (declared), and the undeclared `NotFoundException`,
      `RuleException`, `BadInputException` and `QuietException`. `Quests`' method without a result is `launch`:
      `start` is a reserved word. Java tests use `MemberFixtures.mappingScope()` (`Lookup`, `BoxException`):
      `ResultBytecodeTest` (the handler's code and the constant names), `ModuleSizeCheckTest`, `CompilerLimitsTest`.
57. **Step 7: the audit checks the class hierarchy (hole found).** The audit accepted a generated class whose
    superclass was a declared class (its class entry is allowed) or that implemented a declared interface, and it
    accepted any field reference whose owner was the audited class. Together they let a hand-built class reach a
    member the engine does not make visible: `getstatic Probe.MOTTO` in a class extending a declared class resolves to
    a static field of that class's undeclared superclass, and initialising the class initialises the undeclared
    superclass. The compiler never emits either, but the audit is the independent check. `SandboxAudit` now rejects
    a superclass other than `Object`, any interface, and every field reference that is not a visible field of a
    declared class (generated classes declare no field, so an own field reference could only resolve to an
    inherited one). Tests: `SandboxAuditTest.rejectsASuperclassOtherThanObjectAndInterfaces` and
    `rejectsReferencesToOwnFields`.
58. **Step 7: adversarial suite (implementation).**
    - *Fixtures.* `Escapes` gains the members the new files need: `names()` (`List<String>`), the invisible statics
      `heroCount(List<Hero>)` and `boundedCount(<L extends List<Hero>>)` (amendment 36's bound rule), `countAll(Hero...)`
      (varargs), the overloads `inspect(Object)` and `inspect(Class)` (invisible), the fields `special`
      (`EscapesSubclass`), `disguise` (the new undeclared `Disguise extends Named`) and `sidekick` (inaccessible,
      read-only), `disguised()` and `unmask(Disguise)`. New declared fixture `Strongbox` (abstract, public
      constructor, package-private superclass `StrongboxBase` whose public method javac bridges synthetically).
      `Named` gains a default `greeting()` and a static `called(String)`; `Entity.copy()` is overridden covariantly
      by `Hero.copy()`.
    - *Existing coverage reused, not duplicated:* statics through values (`statics/staticThroughValue`), a `final`
      static (`fields/assignFinalField`), `new` of an undeclared class (`construction/newUndeclaredClass`), the
      read-only `E` field (`fields/assignReadOnlyGenericField`), hidden members through an undeclared subclass and
      exposed members (`sandbox/escapes*`).
    - *Checked, design-consistent, not changed.* The members javac writes for a record (`equals`, `hashCode`,
      `toString`, accessors) and an enum (`values`, `valueOf`) are declared by that class and not synthetic, so they
      are visible like hand-written ones (a host hides them with `hide`); the members of `Record`, `Enum`
      (`ordinal`, `name`, `compareTo`, `getDeclaringClass`) and `Throwable` (`getCause`, `getStackTrace`...) are not
      (`JavaClassModelTest`). `expose` of a member of `Object`, of an undeclared superclass or with a forbidden type
      is accepted by `declareClass` and makes nothing visible (`sandbox/exposeCannotReachObjectMembers`).
    - *Residual audit limit, noted.* The audit checks each exception handler's catch type (`Exception`), not what the
      handler does: a hand-built class could catch a `ScriptTrap` thrown by a nested call and go on. The compiler's
      handlers always rethrow it (`JavaBoundary.trap`, and `ExceptionMapping.matches` is false for a trap, which
      cannot be mapped). Checking handler shapes is left to a later milestone.
59. **Step 8: warm-up (implementation).**
    - *Internal entry.* `ApiAccess.Factory.declareRuntimeSupportClass` takes a `Consumer<ClassDeclaration>`, like
      `declareClass`, since the warm-up's declaration maps exceptions and overrides a nullness. The warm-up's engine
      declares `WarmUpTarget` and its nested exception `WarmUpTarget.Refusal` (the declared error class), with
      `nullMarked()`, `nonNull("nothing")` (an `@Nullable` method, so that it can return `null` without a
      suppression) and mappings of `parse` (`NumberFormatException`, a `string` error) and `refuse` (`Refusal`).
      `RuntimeWarmUp` now takes its runtime from a VM of that engine (built with a snippet cache of 4), so every
      warm-up module runs against it; the Java module's exported functions trap through an unmapped exception, an
      exception a mapped call does not match, and a `null` result, called by the host with boxed calls.
    - *No field writes in the warm-up.* The parent's Checkstyle `VisibilityModifier` (`allowPublicFinalFields`
      false) rejects public fields other than `static final` in main code, and amendment 34's `ScriptField` exemption
      is test-only. So `WarmUpTarget` has one public field, `static final String NAME`, which the module reads (with
      its `null` check); it writes none. Field instructions call no support code, and `WarmUpCoverageTest` shows
      that instance and static field reads, writes and compound assignments first run deep in the recursion
      initialise no class (`ProbeGadget`, a fixture in the test's package). Extending the exemption to a main-code
      annotation is the owner's call, not made here.
    - *Coverage test.* `ClassInitialisationProbe` declares `ProbeGadget` and `ProbeGadget.Refusal`; `deep` gains path
      6 (construction, methods, fields, a `ReferenceCell` variable narrowed with `if let`, each conversion form, the
      `Ok` and `Err` of both kinds of mapping) and paths 7 to 10 (unmapped exception, `null` result, conversion out
      of range, exception a mapping does not match), each checked for its output or its trap. Checked by removing the
      Java module from the warm-up: the probe then reports one class, `java.lang.NumberFormatException`, initialised
      by host code's throw; the mapping constant, the handler and the `checkcast` initialise no class of their own,
      as their linkage reuses what the warm-up's cells already linked.
    - *Start-up cost* (dev container, JDK 25, eight fresh JVMs each, a host declaring one class with a mapping): the
      first `newVm`, which runs the warm-up, went from about 113 ms to 135 ms; the host's first module with Java
      calls then loads in about 2 ms instead of 7, so the time to that module grew from about 177 ms to 195 ms.
60. **Step 9: the guards example (implementation).**
    - *No writable public field.* `script-examples` inherits the parent's Checkstyle `VisibilityModifier`, which rejects
      public fields other than `static final` in main code; amendment 34's `ScriptField` exemption covers the script
      module's test sources only, and extending it is the owner's call (as in amendment 59). So the example shows
      fields as static fields only: the `public static final` constants `Guard.SIGHT_RANGE` and
      `Guard.HEARING_RANGE`, and the constants of the enum `Alert`. Field writes stay covered by `java/fields/`.
    - *Classes.* Besides design 15's `Guard`, `World` and `Alert`, the example declares `Route` (a record whose static
      `parse` is the host parser; its checked `RouteFormatException` is undeclared and mapped, so the error is its
      message, a `string`) and `Noise` (a record, the `@Nullable` result of `World.noiseNear`). `Guard` is declared
      with `hide("teleport")`, `World` with `expose(...)` of the members scripts may use. The script reads the wall
      through a read-only global of a declared class type (`ScriptType.of(World.class)`), and the host calls its
      exported `readOrders` and `tick` as `Runnable`s. The route's ends are `home` and `away`: `start` is a reserved
      word. The parser is called once per outcome (`if let Ok`, then `else if let Err`), as design 6.3 says for M3.
    - *Exports.* The examples are on the class path, in the unnamed module, which exports every package, so
      `declareClass` accepts their classes with no module flag; the README says that a host in a named module
      exports the package of its declared classes.
    - *JSpecify at run time.* The example relies on its `@NullMarked` package and a `@Nullable` result, which
      reflection sees only if JSpecify is on the class path (design 5.1). The README's command to run it adds the
      jar; without it every reference type is nullable and the script does not compile.
    - *Test.* `GuardsExampleTest` compares the story with `transcript.txt` (no seed: the example draws no random
      numbers) and also checks that a script calling the hidden `teleport` or the unexposed `moveThief` is E0230, and
      one ignoring the mapped result E0248.
61. **Step 9: `JavaCallBenchmark` (implementation).** The declared classes are nested in the benchmark (`Cell`, `Mixer`,
    and the undeclared `MixException`), and the script receives the `Cell` as a parameter of its exported function,
    through a host interface whose method takes the declared class (design 1.3). The run uses M2's settings and
    command, restricted to this benchmark, in full (three forks of five plus five one-second iterations): the script
    is at parity with Java in the three pairs and allocates nothing (`benchmarks.md`).
62. **Review round 1 (fixes).**
    - *Generic overrides in `hide`, `expose` and `mapException`.* A `Member` of a generic supertype names its
      overrides after substituting the subtype's type arguments: `Handler.handle(Object)` names
      `HeroHandler.handle(Hero)`, which Java reaches through a bridge. The match is computed from the generic
      signatures (`GenericOverrides`), not by reading the bridge, so it holds for an abstract class in between. A
      `Member` given to `hide` or `expose` that selects no member scripts could see through the class now fails
      `build()`, rather than doing nothing.
    - *Erased parameters and widening.* Amendment 36's claim was wrong: `allowErasedParameters()` applies to every
      value seen as the class, a subclass's widened to it included, so it accepts heap pollution for the hierarchy.
      The Javadoc, DESIGN.md, LANGUAGE.md and amendment 36 say so; the test of the two-declaration rule is renamed
      after what it checks (the subclass's own type), and a new test widens a `StringBox` to `Box` and stores a
      `Creature`.
    - *Field shadowing.* A field is visible through `C` only if it is the field Java resolves for that name (JVMS
      5.4.3.2), so a field `C` declares, of any access, shadows inherited ones even when it is not visible itself.
    - *Member order.* Members of one name and parameter types are ordered by their result descriptor too, so the
      order no longer depends on reflection's.
    - *Classes of the library.* `declareClass` rejects the classes of `be.imgn.script`, `be.imgn.script.internal` and
      its subpackages (`it is a class of the script library`). The rule checks the package name **and** the code
      source: a class of those packages that is not loaded from the library's own jar or directory is accepted. Test
      fixtures live in library packages (`ArenaFixtures`, `DeclarationFixtures`, `StackMapFixtures`, the probe
      classes), and Surefire loads them from `target/test-classes`, apart from `target/classes`; one test declares
      a copy of `StringCell` defined by a child-first loader. The internal entry, which declares runtime support
      classes, skips the check as it skips the export check.
    - *Class initialisation.* `ClassInitialisation` checks that `Class.forName` returns the declared class itself.
      There is no test: the JVM looks a name up in the defining loader's own records first, so `forName` cannot
      return another class through that loader.
    - *Anonymous classes.* A host value of an anonymous class is named by its binary name in the rejection message,
      since it has no simple name to take the article from.
    - *Audit.* `SandboxAudit` rejects `monitorenter`, `monitorexit`, every array load, the primitive array stores,
      `arraylength`, `newarray`, `multianewarray` and `anewarray` of another type than `String`; the compiler emits
      none of them (the suite passes under the stricter audit). Reviewed and already covered: `invokedynamic`
      (bootstrap allowlist and call-site descriptor), `ldc` of classes, method types and method handles, field,
      `new`, invoke and catch checks; `athrow` is needed. Remaining: an `aastore` into a host-owned reference array
      the script holds as an opaque value cannot be told from one into the interpolation array without data flow.
      DESIGN.md 5.4 assigns it, with the handler-shape gap, to **milestone 8**, whose budget and limit traps must not
      be swallowed by a handler either. DESIGN.md 5.4 also records how this project reads the brief's "only declared
      classes can appear in generated bytecode" (boundary types appear in class entries and descriptors, never as
      the owner of a member reference) and that `Error`s thrown by Java methods stay unconverted until milestone 8.
    - *Javadoc.* `nullMarked()` covers the members the class itself declares; inherited ones keep their declaring
      class's nullness, while `nullable` and `nonNull` reach them too. `ClassDeclaration` explains which members of
      records and enums scripts see.
    - *Compiler.* `ModuleSizeCheck` counts the class of every reference-typed parameter, local and arm binding,
      which stack map frames name even when no instruction casts to it; its arm counts share one helper. A bare
      `null` in an untyped snippet (`vm.evaluate`) is E0254, as for a variable without a written type. `ResultMatch`
      checks that its head is a Java call or construction of a result type. `NullableType.nonNullBase` replaces the
      copies in `Assignability`, `ReferenceEquality` and `HostTypes`, and `JavaMemberBinder` reports why a name is
      not a field through one helper per kind of receiver.
    - *Suite.* New files: `java/statics/classIsNotAValue` (E0231) and `classIsNotAssignable` (E0216);
      `java/results/okErrAreNotExpressions` (E0237, as design 4.6 and 11 say); `java/sandbox/hiddenThroughItsClass`
      and `hiddenReachableThroughSupertype`; `java/fields/fieldSeesJavaWrites` reads a field before and after a Java
      write in one function; `java/construction/newArgumentWithControlFlow`; `java/primitives/
      javaPrimitiveFieldReadNotAStatement` (E0206: only a call discards a Java primitive, as LANGUAGE.md 10.5 now
      says); `snippets/anyNullNotInferred`; and five `java/nullability/declared*` files for the new `nullable` and
      `nonnull` options of `// setup: class`. An `if let` over a mapped call as a `new` argument is E0249 until
      milestone 4, like any other argument, so `newArgumentWithControlFlow` nests `if let` over nullable values only,
      and `java/results/nestedResultIfLet` gains a `new` argument and a method argument.
    - *Tests of design 14.* Design 14's `JavaCallsTest` is realised as `DeclaredClassesTest` (Java-typed globals and
      host functions, `ScriptType.of` checks, `vm.call` with Java objects) and `JavaCallTrapsTest` (a trap's cause
      and script stack for an exception thrown deep in Java code with an empty stack trace).
    - *Benchmark.* `JavaCallBenchmark`'s `steps` is no longer `final`, so javac cannot fold it into the Java loops;
      `benchmarks.md` has the rerun.
    - *Review round 2.*
      - *Bridges.* `getMethod("handle", Object.class)` on a class implementing `Handler<Hero>` returns javac's bridge.
        A named bridge now stands for the methods it calls: the methods of its class, not bridges, that override in
        that class a supertype method with the bridge's name and erased parameter types. `hide`, `expose` and
        `mapException` all resolve it.
      - *Inherited implementations.* The type arguments come from the class seen through, which must be a subtype
        of both declaring classes, not from the overriding method's class: in `C extends Base implements
        Handler<Hero>`, `Base.handle(Hero)` overrides `Handler.handle(T)` though `Base` is not generic.
      - *Defensive hides.* Hiding a `Member` that scripts cannot see anyway (an unsafe generic member, an inherited
        static member, a member the declaring class's own declaration hides, a member of an undeclared supertype)
        no longer fails `build()`: the declaration already checks that the class declares or inherits it. Exposing
        one still fails, since the host would believe it exposed, and so does mapping one (amendment 7).
      - *Frames where paths meet.* A merge frame names the least upper bound of two classes in the restricted
        hierarchy, which no expression of the script may have. `ModuleSizeCheck` now counts, for each class it
        counts, its superclasses in that hierarchy (`JavaClasses.stackMapSuperclasses`, from `StackMapHierarchy`),
        and takes the engine's `JavaClasses`. The test declares or not the common superclasses of sibling JDK
        classes the script never names, and checks that the estimate grows at least as much as the real pool.
        `TypeFixtures.scopeDeclaring` now declares each class under its given script name.
      - *E0254 in snippets.* The message's advice is a parameter of the code, as `E0209` does for its reason: `write
        the variable's type` for a variable, `state the snippet's result type` for an untyped snippet.
