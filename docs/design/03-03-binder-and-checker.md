### 3.3 Binder and checker *(M0, grows every milestone)*

Resolves names against scopes (local, module, imports, global, built-ins), computes and checks every expression's type,
and produces a bound tree whose nodes carry their `Type` and resolved `Symbol`. Types are a sealed interface,
`internal.semantics.Type` (the public `ScriptType` is the host's token for one, section 2), implemented by the enum
`BuiltinType` (`i32`, `i64`, `f32`, `bool`, `string`, the empty type `()` and the error type), by the M3, M4 and M5
types below, and later by function types. An expression whose type cannot be computed gets the error type, which is
compatible with everything and suppresses follow-on diagnostics, so one mistake yields one error.

*(M2)* The checker binds a module in a fixed order: it declares the types (M4, below), declares the functions, folds the
top-level constants, declares every module variable, binds the top-level statements and variable declarations in source
order (fixing each variable's type at its declaration), then binds the bodies of functions, methods and operator
definitions; last it reports the unread `Result` locals and the unused module definitions (W0009, below) and analyses
every pattern (M4, 3.7). Names resolve through the local scopes, the module's top-level names, then the VM's
global scope (a `GlobalScope` view of a definition table, 5.11); namespace paths are resolved segment by segment
(`GlobalPathResolver`). Every global definition a unit resolves is a **dependency**, kept with the signature it had,
ordered by the source position of its first use; definitions of the
engine are not recorded, since they cannot change. After binding, `InitialisationOrder` computes for each function the
module variables it uses, directly or through its callees (Tarjan's strongly connected components over the module's call
graph, linear in functions and calls), and reports each top-level call that reaches a variable not yet declared
([language 2](../language/02-source-files-and-modules.md)). A snippet is bound as a block under the global scope, with
no module scope, and its result checked against the expected type (5.10).

*(M3)* The types of Java integration (milestone 3 design 3.1):

| Type                              | Meaning                                                              |
|-----------------------------------|----------------------------------------------------------------------|
| `JavaClassType(DeclaredClass)`    | a non-null reference to a declared class                             |
| `NullableType(Type)`              | `T?`, only of a Java class type, an opaque type or `string`          |
| `OpaqueType(Class)`               | a value of an undeclared Java type (5.15), distinct by its class     |
| `JavaPrimitiveType(kind)`         | a Java `double`, `short`, `byte` or `char`, never stored (a `long` is `i64`) |
| `ResultType(T, E)`                | the type of a call of a member with mapped exceptions; any `Result` value from M4 |
| `NullType.NULL`                   | the type of the literal `null` before it meets an expected type     |

Every check that M2 made by type equality (initialisers with a written type, arguments, assigned and returned values,
snippet results) goes through `BindingContext.requireType`, which uses `Assignability.isAssignable` ([language 4.4](../language/04-types.md));
the `if` value takes `Assignability.widerOf` of its branches, folded left to right. Type names resolve among the
built-in types, then as a class definition of the global scope (a `ClassSignature` at a one-segment path, 5.15);
locals never hide a type. Member access on a Java value or class name goes through `JavaMemberBinder`, before M1's
value members; calls with several visible candidates go through `OverloadResolver`, a pure function from the
candidates and the argument types to a sealed `Resolution` (`Resolved`, `NoneApplicable`, `Ambiguous`), which applies
JLS 15.12.2 restricted to assignability and the lossless widenings ([language 10.4](../language/10-java-integration.md)), over candidates in the class
model's sorted order, so the choice and its diagnostics never depend on reflection order. A Java primitive value is
kept only where [language 10.5](../language/10-java-integration.md) allows it (`bindJavaValue`); elsewhere it is E0245.

`if let` conditions ([language 8.4](../language/08-pattern-matching.md)) are bound by `IfConditionBinder`, the
condition and then the arm's block in a scope of its own holding the bindings, into a `BoundCondition`: a
`BooleanCondition`, or a `PatternMatch` of a head, a pattern and the locals it binds, its pattern bound in a scope of
its own so that its bindings are checked against the scope of the arm's block. M3's forms are pattern matches like
any other: `if let x = e` on a `T?` matches a non-null value (the `null` rule of
[language 8.2](../language/08-pattern-matching.md)), and `if let Ok(v) = call(...)` a variant of the call's `Result`.

*(M4)* The types of data types ([language 4.1](../language/04-types.md)):

| Type                              | Meaning                                                              |
|-----------------------------------|----------------------------------------------------------------------|
| `StructType(StructSymbol)`        | a struct: one declared by a module, an engine struct type (5.16) or a built-in vector type |
| `SumType(SumTypeSymbol)`          | a sum type (`enum`) declared by a module                             |
| `OptionType(T)`                   | `Option<T>`: the sum type `Some(T) \| None`                          |
| `ResultType(T, E)`                | `Result<T, E>`: the sum type `Ok(T) \| Err(E)`                       |
| `NeverType.NEVER`                 | `never`, the type of an expression that cannot complete normally     |
| `BuiltinType.UNIT`                | `()`, the empty type, with one value and no scalar                   |

A struct or sum type is equal to another only when it has the same symbol: each declaration is its own type. A
symbol's `TypeOrigin` says where it was declared: a module, the engine or the language (`vec2`, `vec3`, `vec4` and
`quat`, whose `StructSymbol`s are constants of `BuiltinStructs`, so one `vec3` is the same type in every module and
snippet). Built-in structs are declared in the root scope of every `BindingContext`, engine struct types in a scope
around the module's, so every lookup that finds a module's struct finds them too; a type the module declares hides an
engine struct of its name in that module. `TypeResolver` resolves a type name to a module type, then to a built-in
type, then to an engine definition (`ClassSignature` or `StructSignature`).

**Type declaration pass.** `TypeDeclarationBinder` runs first: it creates a `StructSymbol` or `SumTypeSymbol` per
declaration, so that every function, constant and variable sees every type wherever it is declared, and a function,
constant or module variable named like a type is E0214 whatever the source order. It then resolves the fields' and
variants' types, and `TypeContainment` checks that no type contains itself (a coloured depth-first search from each
struct in declaration order, each back edge a cycle reported once per member set) and measures each type's depth and
scalar count against the limits (E0259, E0258), with explicit stacks and without building layouts: a type of valid
depth can have exponentially many scalars, which `Layouts` would build before the limit could be reported. Last, the
methods and operator definitions are declared, their bodies bound with the functions', a type's at the type's place.
A type that cannot have a layout (a broken declaration, one without fields or variants, one with a field whose type
has an error, one on a cycle, past a limit, or containing an erroneous type) is **erroneous**: its name resolves to
the error type, so its uses report nothing more, and only valid types ever get a layout. From then on
`TypeResolver.checkLimitsWith` measures every `Option` and `Result` a type expression forms, and `Some(v)` without an
expected type the `Option` it forms, against the same limits.

**Constants.** Top-level constants and fields' defaults are folded on demand (`ConstantResolution`): the constants
in source order, then the defaults in declaration order, a cycle reported once on its member resolved first. A
constant construction folds to a `CompoundConstant` (a type and one value per scalar), which each use of the constant
or default copies with its own span; the folding budget is charged the scalars of each construction and field read
folded. Integer arithmetic folds as it runs: an `i32` result is computed in `long` and an `i64` one with
`LongArithmetic`'s predicates, and one that does not fit is E0297, as a negated literal or pattern whose value does not
exist (`-0x80000000`, `-i32.min`) is. The wrapping forms of `math` are calls, so they are not folded.

**Expected types.** `None`, `Ok` and `Err`, and `Some(null)`, take their type from the position they stand in
([language 5.6](../language/05-declarations.md)): a written type of a `let`, `var` or `const`, a parameter of a
function, method, host function, variant or Java member (`JavaCallArguments.expectedTypes`, from the candidates found
before the arguments are bound), a field's type, the return type, an assigned place, the type of the branches and arms
already bound; without one they are E0262. So that a branch can give the others their type, an `if` or `match` used as
a value binds its conditions first, then the first branch whose value needs no expected type, then the others with
that branch's type. The binder adds no stack frame per level of nesting for it, as the nesting limit's stack budget
requires (3.5).

**Operators.** An operation whose operand types include a struct or sum type resolves through `VectorOperators` for
the built-in structs, then through `OperatorResolver` for operator definitions ([language
5.7](../language/05-declarations.md)), whose derived comparisons call `less` (`a > b` is `b < a`, swapped; `a <= b` is
`!(b < a)`, negated) and whose compound assignments are plain assignments of the operation. An operator definition is
a function (`OverloadableOperator.functionName`, `operator$add$0`) bound with the others, and its call an
`OperatorCall`, which the lowering turns into a call.

**Patterns.** `MatchBinder` binds a `match`, its scrutinee as any value (a `Result` included), and each arm's pattern
and guard in a scope of their own, then its body in a scope declaring the same variables; `PatternBinder` and
`ValuePatternBinder` bind patterns against the matched type, `PatternPaths` decides what a name or path in a pattern
means (a built-in variant, a variant of the matched sum type, a struct, then an error). One error per pattern: binding
stops at the first, the arm's pattern is `Invalid`, and the names it would bind are declared with the error type, so
their uses report nothing. Alternatives bind the same variables. Usefulness, budgets and decision trees are the
pattern analysis of 3.7, which runs over the bound module after binding.

**`Result` values and the statement rule.** A call of a Java member with mapped exceptions is a value of type
`Result<T, E>` wherever it stands, and carries its mapping's linkage constant (`MappingConstant`) for the lowering;
nothing restricts its position, since the spilling of 3.4 runs every such call on an empty operand stack.
`StatementRule` checks a discarded value: E0206 for a value that is not a call, E0248 for a discarded `Result`
([language 7](../language/07-statements.md)); a breach at the end of the body of a function that returns a value is
deferred, and the function gets E0223 alone when its end can be reached. `let _ = e;` discards a value explicitly (a
`Discard` statement). `UnreadResultWarning` reports W0006 on a local of a `Result` type that nothing reads.
*(after M10)* W0009 reports a top-level `let` or `const` that the module neither exports nor uses: the checker
watches the names of those declarations (`BindingContext.watchUses`), `BindingContext.recordName`, which the binders
call wherever a name resolves, notes the symbol a watched name resolves to in the current scope, and after binding
each declaration whose symbol in the module scope was never noted is reported at its name, unless the module has
errors, since code that failed to parse or bind may hold the use. So a local of the same name, a different symbol,
does not count as a use.

**`never`.** An expression that cannot complete normally has the type `never`, assignable to every type, which
`Assignability.widerOf` ignores among branches; `ExpressionCompletion` computes completion from the bound tree, a
`match` completing when its scrutinee does and some arm (guard and body) does. An operation or a construction with an
operand of type `never` is bound as the evaluation of its operands up to that one (`NeverOperands`), so no type holds
`never`; the patterns of a `match` or an `if let` on a `never` scrutinee are bound unchecked, their names of type
`never` (`PatternBinder`), and `MatchLowering` keeps the scrutinee alone.

**Records.** A Java signature type that is a record declared or mapped as a struct is that struct, or `Option` of it
in a nullable position (`JavaTypes`, from `JavaValueType.StructRecord`, 5.16). At a Java argument or field write of an
`Option<S>`, a plain `S` is accepted and wrapped in `Some` (`JavaValueChecks`), and overload resolution compares two
record parameters by their struct, so overloads that differ only by records of one struct are ambiguous (E0244).

*(M5)* The collection types ([language 9.1](../language/09-collections.md)): `ArrayType(T)`, `ListType(T)` and
`MapType(K, V)`. All three implement `CollectionType`, whose `elementType()` is a map's value type, so that the
counting, ownership, protection and pin code that treats a collection as one storage reference covers maps; the places
that differ dispatch on `MapType` (the index type, the columns, the storage members). Two collection types are equal
when their arguments are: collections are invariant. `TypeResolver` resolves `Array` and `List` with one type argument
and `Map` with two (E0277 otherwise), refuses `()` as an argument (E0280), and checks map key types with `MapKeys`
(E0283) once the module's types are resolved, since a struct key's fields may be resolved later. `TypeContainment`
splits the module's types into the strongly connected components of what they contain, through collections included
(`TypeComponents`, Tarjan's algorithm on an explicit stack), and measures one component at a time, each after those
its types contain: a collection is one level deeper than its element type, where a type of the component being
measured counts no level, so recursion through a collection (`struct Node { children: List<Node> }`) is valid and
every depth is finite and independent of declaration order. Once a recursive component is measured, the parameter
slots of the function types its types hold are measured again with the component's sizes complete, so that a
parameter of a type of the component counts all its scalars (E0258). Cycles of values held by value (E0257) are still
found by the walk that does not pass through collections. The types of other modules (and those published into the
global scope) that the module's types contain are walked and measured with them, also those held only through a
collection or a function type (`List<a.P>`, `fn(a.P) -> i32`); one that only code names (`Option<a.P>` in a function,
any module's type in a snippet) is measured, with what it contains, when first met.


**Collection expressions** (`CollectionBinder`, members in `CollectionMember`). A list or map literal, `filled` and `[]`
take their type from the expected type ([language 5.6](../language/05-declarations.md)), which a literal also gives its
elements, keys and values, `filled` its value, and a collection method its arguments and an element store its value;
without one, a literal takes it from its first element (or key and value) that needs none, and
`VariantBinder.needsExpectedType` is true for `[]`, `[:]`, a `filled` whose value needs one and a literal whose elements
all do, which are otherwise E0262. A list literal where a map is expected, or the reverse, is bound as if nothing were
expected, so it is E0210. `Array.filled` and `List.filled` bind through
`MemberResolver.bindPredeclaredCall` to a `FilledCollection`. `c[i]` is an `ElementRead` whose index has the
collection's index type (`CollectionBinder.indexTypeOf`: `i32`, or a map's key type); indexing any other value, an
opaque Java array included, is E0288. Members are `CollectionMember`s, each with the receivers it applies to (`toList`
on arrays only, `toArray` and the length changes on lists only, `contains` and `remove` on maps only); any other member,
`removeWhere` and sorting included, is E0230. A changing member binds to a `CollectionChange`, the others to a
`CollectionCall`. Non-empty literals are not constant expressions (E0226); empty ones are, so a field default or a
`const` may be `[]`.

**Places.** A place through an element (`c[i] = v`, `c[i].f += v`, `c[i].add(v)`) is an `ElementPlace`: a root and a
path of field and element steps, beside M4's `FieldPlace` for paths of fields only. `CollectionBinder.placeOf` checks
that the target of a changing method or of a `for var` is a place that can be assigned: E0284 for a value that is not
one (`make().add(1)`, `for var x in make()`), E0216 for a `let` local, a parameter or a loop variable. An element store
on a value that is no place (`make()[0] = 5`) is E0107. A host array's name binds to a `HostArrayRead` and a place
rooted at it to a `HostArrayRoot`; assigning it is E0286, reported by `GlobalPathResolver.resolveTarget`, the path of
every assignment of a global name.

**Loops.** A `for` over a collection binds to a `CollectionFor`: an optional index variable and an element variable
(`_` for neither), E0287 for a map with one variable, a range with two or with `var`, and `var` before an index;
E0228 for a value that is neither a range nor a collection. A map's key variable is a loop variable, a copy that
cannot be assigned. A `for var` binds its element as a local of kind `ALIAS` and carries the loop's `ElementPlace`; a
write through the alias binds as an `ElementStore` rooted at it (`LocalRoot(alias)`), so every assignment form goes
through the same places as element stores.

**Conflicts** (`LoopConflicts`). Paths are compared by root, fields and indices: two indices or keys are the same when
they are the same integer or string literal or the same local that only its declaration assigns. In the body of a `for
var` loop (its own statements, not the functions they call), an assignment or changing method whose target is the loop's
place or a prefix of its path is E0285; storing under a map key is not, since replacing a present key's value is
allowed. Any other target is left to the run-time checks of 4.3 (`grid[j]` with a `var` local `j`). In the body of a
loop without `var`, a change (an assignment, a compound assignment, a field or element store, a changing method or a
`for var`) whose target is the loop's place, on its path or inside it is W0007, reported once per place and change
(`DiagnosticBag.reportOnce`) and naming the changed place by its root, fields and the source text of its indices; a
change through a called function is not seen. E0289 reports an operand that writes through an alias (an assignment, a
compound assignment, a changing method, or a nested `for var` over the alias) after an earlier operand of the same
operation read a collection that may be on the alias's loop **whole path**, two indices being possibly equal unless they
are different literals. The whole path of a loop whose place is rooted at the alias of an enclosing `for var`
(`BindingContext.placeOfAlias`) is that place with the alias replaced by the enclosing loop's whole path and an element
step at its counter; a `match`'s operands are its scrutinee, then each guard; and a block that only holds a value is the
read of that value. E0289 is checked only when `CompilerSettings.aliasWriteCheck` is on, which every engine sets; only a
test turns it off, to show the borrow checker catching what it would reject (6).

**Equality and text forms** (`CollectionForms`). A collection type has `==` when no element, at any depth of collections
held by value, is an opaque Java value (`hasEquality`; E0202 otherwise), and a text form when its elements have one
(`hasTextForm`: `i32`, `i64`, `f32`, `bool`, `string`, `string?`, the built-in structs, the structs and sum types
declaring `toString`, and collections of those; E0205 for `print`, E0232 for `string(...)` and interpolation). A struct
holding a collection has a text form only through its own `toString`. `==` on two collections binds in
`ExpressionBinder.resolveBinary`, and on a struct or sum type holding collections in `StructBinder.bindOperation`, both
as M4's `CompoundEquality`. A text form wraps the collection in a `CollectionText` (`withTextForm`), which `print`,
`string(...)` and interpolation share. Patterns on a collection are `_` or a name (E0210 otherwise; `[` in a pattern is
the parser's E0111). The statement rule counts collection method calls as calls (`list.add(x);`), while `c.length;` and
`c[0];` stay E0206. A snippet whose value holds a collection is E0279.

*(M9)* For the editor API (3.8), `Checker.check` takes a `SymbolRecorder`, which the `BindingContext` holds and the
binders report to: each name they resolve, with the symbol, field, variant, global definition, Java member, event or
predeclared name it refers to; each declaration they put in a scope (`BindingContext.declare`) and each member of the
module's types; and the receiver of each member access. `compile` passes `null`: the reports are calls that test it
and return, so compiling resolves names as before. Declarations go through `BindingContext.declare` rather than
`scope().declare`, which also tells the recorder whether a name is the module's, visible everywhere, or a local.
