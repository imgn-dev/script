### 3.3 Binder and checker *(M0, grows every milestone)*

Resolves names against scopes (local, module, imports, global, built-ins), computes and checks every expression's
type, and produces a bound tree whose nodes carry their `Type` and resolved `Symbol`. Types are a sealed interface,
`internal.semantics.Type` (the public `ScriptType` is the host's token for one, section 2), implemented by the enum
`BuiltinType` (`i32`, `f32`, `bool`, `string`, the unit type and the error type), by the M3 types below, and later by
struct, enum, vector, list, map and function types. An expression whose type cannot be computed gets the error type,
which is compatible with everything and suppresses follow-on diagnostics, so one mistake yields one error.

*(M2)* The checker binds a module in a fixed order: it declares the functions, folds the top-level constants, declares
every module variable, binds the top-level statements and variable declarations in source order (fixing each
variable's type at its declaration), then binds the function bodies. Names resolve through the local scopes, the
module's top-level names, then the VM's global scope (a `GlobalScope` view of a definition table, 5.11); namespace
paths are resolved segment by segment (`GlobalPathResolver`). Every global definition a unit resolves is a
**dependency**, kept with the signature it had, ordered by the source position of its first use; definitions of the
engine are not recorded, since they cannot change. After binding, `InitialisationOrder` computes for each function the
module variables it uses, directly or through its callees (Tarjan's strongly connected components over the module's
call graph, linear in functions and calls), and reports each top-level call that reaches a variable not yet declared
([language 2](../language/02-source-files-and-modules.md)). A snippet is bound as a block under the global scope, with no module scope, and its result checked
against the expected type (5.10).

*(M3)* The types of Java integration (milestone 3 design 3.1):

| Type                              | Meaning                                                              |
|-----------------------------------|----------------------------------------------------------------------|
| `JavaClassType(DeclaredClass)`    | a non-null reference to a declared class                             |
| `NullableType(Type)`              | `T?`, only of a Java class type, an opaque type or `string`          |
| `OpaqueType(Class)`               | a value of an undeclared Java type (5.15), distinct by its class     |
| `JavaPrimitiveType(kind)`         | a Java `long`, `double`, `short`, `byte` or `char`, never stored     |
| `ResultType(T, E)`                | the type of a call of a member with mapped exceptions                |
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

`if let` conditions ([language 8.4](../language/08-pattern-matching.md)) are bound by `IfConditionBinder`, the condition and then the arm's block in a
scope of its own holding the binding, into a `BoundCondition`: `BooleanCondition`, `NonNullMatch` or `ResultMatch`,
each evaluating its head first and once. A `Result` is valid only as the scrutinee of an `if let`, and an `if let`
over a `Result` only where the operand stack is empty, which `BindingContext` tracks with a flag (milestone 3 design
6.3): set for a function body, the top level and a snippet; kept by the statements of a block, the branches and
conditions of `if` and `while`, the body and bounds of a `for`, the value of an expression statement, the whole
initialiser of a local, the value of a `return` and of a plain assignment to a local; cleared by every other operand.
A mapped exception's handler resumes with an empty stack, so the flag is what keeps the two paths' stack heights
equal at their join until M4 spills pending operands (3.5).
