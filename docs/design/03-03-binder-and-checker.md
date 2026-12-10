### 3.3 Binder and checker *(M0, grows every milestone)*

Resolves names against scopes (local, module, imports, global, built-ins), computes and checks every expression's
type, and produces a bound tree whose nodes carry their `Type` and resolved `Symbol`. Types are a sealed interface,
`internal.semantics.Type` (the public `ScriptType` is the host's token for one, section 2), implemented by the enum
`BuiltinType` (`i32`, `f32`, `bool`, `string`, the empty type `()` and the error type), by the M3 and M4 types below,
and later by list, map and function types. An expression whose type cannot be computed gets the error type,
which is compatible with everything and suppresses follow-on diagnostics, so one mistake yields one error.

*(M2)* The checker binds a module in a fixed order: it declares the types (M4, below), declares the functions, folds the
top-level constants, declares every module variable, binds the top-level statements and variable declarations in source
order (fixing each variable's type at its declaration), then binds the bodies of functions, methods and operator
definitions; last it reports the unread `Result` locals and analyses every pattern (M4, 3.7). Names resolve through the
local scopes, the module's top-level names, then the VM's global scope (a `GlobalScope` view of a definition table,
5.11); namespace paths are resolved segment by segment (`GlobalPathResolver`). Every global definition a unit resolves
is a **dependency**, kept with the signature it had, ordered by the source position of its first use; definitions of the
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
| `JavaPrimitiveType(kind)`         | a Java `long`, `double`, `short`, `byte` or `char`, never stored     |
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
folded.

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
