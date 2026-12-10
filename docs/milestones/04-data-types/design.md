# Milestone 4: Data types — design

Milestone 4 gives scripts value types that never allocate. It delivers what the brief lists for it:

1. **value structs** with scalarised locals, parameters and returns, field mutation, methods (section 1, section 7);
2. **sum types**: closed tagged unions with value semantics (section 2);
3. **option and result**: `Option<T>` and `Result<T, E>` as ordinary sum types, with M3's mapped Java calls producing a
   storable `Result` without allocation (section 3);
4. **pattern matching** with exhaustiveness: `match` as an expression and a statement, the full pattern grammar,
   `if let` generalised, and decision-tree compilation (section 4, 7.7);
5. **operator definitions** on structs and sum types (section 5);
6. **the built-in vector types** `vec2`, `vec3`, `vec4` and `quat`, bit-identical on every machine (section 6);
7. **record mapping at the Java boundary**: Java records the host declares as structs, converted at each crossing
   (section 8).

The language reference (`docs/language/04-types.md` 4, `docs/language/05-declarations.md` 5.4–5.7,
`docs/language/06-expressions.md` 6.3, `docs/language/08-pattern-matching.md` 8, `docs/language/10-java-integration.md`
10.9, `docs/language/14-standard-library.md` 14.4, `docs/language/16-grammar-summary.md` 16) and the design
(`docs/design/03-04-lowering.md` 3.4, `docs/design/03-05-emitter.md` 3.5, `docs/design/04-data-layout.md` 4.1 and 4.4,
`docs/design/05-02-generated-code-and-vm-state.md` 5.2) already draft most of this. This document decides what they
leave open and records where M4 departs from them; both are updated when the milestone is implemented (section 18).

**Scope cut with M5 and M6.** Struct arrays, columns, lists and maps are M5: M4 values live in locals, parameters,
returns, module variables, global variables of struct types (8.3), constants, and fields of other structs and sum types.
Exporting types, importing them, and cross-module struct parameters are M6: `export struct` and `export enum` stay E0108
(only functions can be exported). Function values (M6) and coroutines (M10) use the conventions of section 7.

## 1. Structs

### 1.1 Declaration

```
struct-declaration = "struct" , identifier , "{" , struct-body , "}" ;
struct-body        = field , { "," , field } , [ "," ] , { method | operator-definition } ;
field              = identifier , ":" , type , [ "=" , field-default ] ;
field-default      = constant-expression | "null" ;
method             = "fn" , identifier , "(" , "self" , { "," , parameter } , [ "," ] , ")" , [ "->" , type ] , block ;
type               = named-type , [ "?" ] | "(" , ")" ;
named-type         = identifier , [ "<" , type , { "," , type } , ">" ] ;
```

`docs/language/05-declarations.md` 5.4 changes in two places: fields come first, separated by commas with an optional
trailing comma (as enum variants and arguments are), and a struct has at least one field (E0114). A struct is declared
at the top level of a module only (E0110, also in a snippet); it is visible in the whole module, before and after its
declaration, like a function.

Field types: `i32`, `f32`, `bool`, `string`, `string?`, declared Java class types and their nullable forms, other
structs, sum types, `Option`, `Result` and the vector types. Opaque types cannot be written
(`docs/language/10-java-integration.md` 10.2), so they are never field types; they appear only in inferred types
(`let o = Some(world.newHandle());`). A default is a constant expression of the field's type (1.8; E0226 otherwise), or
`null` for a nullable field. Type arguments are written only on `Option` and `Result` (E0277 for a wrong count, or
arguments on any other type). `()` (3.7) is written only as a type argument (E0280). In a type, the parser splits a
token that begins with `>` (`>>`, `>>>`, `>=`, `>>=`, `>>>=`) when it closes a type argument list, so
`Option<Option<i32>>` and `let x: Option<i32>= None;` parse.

**Names.** A type's name follows the rules of top-level names (E0214 for a duplicate, E0215 for a predeclared name)
and shares their namespace: a struct and a function cannot have the same name, and a local or parameter cannot be
named like a type of the module or an engine struct type (E0214), so `Outcome.Hit` always names the type. A module's
type named like an engine definition (a declared Java class, an engine struct) hides it within the module, as module
names hide globals.

### 1.2 Construction

```
construction      = path , "{" , [ field-initialiser , { "," , field-initialiser } , [ "," ] ] , "}" ;
field-initialiser = identifier , [ ":" , expression ] ;
```

`Money { cents: 250 }`. Every field without a default is given (E0260 names the first missing one), no field twice
(E0261), no unknown field (E0230). The initialisers are evaluated **in written order**, then the omitted fields take
their defaults. The shorthand `Point { x, y }` reads the variables `x` and `y`. A construction is an expression; in a
head expression it needs parentheses (`docs/language/16-grammar-summary.md` 16). The parser reads `path {` as a
construction everywhere except in a head expression, where the restriction resolves the ambiguity. In a pattern,
`path {` always starts a struct or variant pattern, including in `if let`: `if let text {` is read as the start of a
struct pattern and fails inside its field list (13.3). A pattern has no head-expression restriction, since the `=` of
`if let` and the `=>` of an arm end it.

### 1.3 Value semantics and equality

A struct value is its fields. Assignment, argument passing, returning and storing copy it; nothing can observe two
places sharing one value. There is no `null` struct and no `T?` of a struct (E0253, unchanged).

`==` and `!=` compare field by field in declaration order, each with its own type's `==`
(`docs/language/06-expressions.md` 6.3): `f32` fields with IEEE comparison (so a struct holding a NaN is not equal to
itself), `string` by content, Java references by identity. Every struct has them: every type a field can have has `==`
(opaque types are never field types, 1.1). Equality evaluates every comparison (no short-circuit): the result is the
same and the code has no branches for the JIT to mispredict.

### 1.4 Fields and mutation

`p.x` reads a field, at any depth (`body.position.x`). A field is a place when the struct is a `var` local, a module
`var` or a global variable that is not read-only (8.3), through any depth of struct fields:

```
var hero = Hero { position: vec3(0.0, 0.0, 0.0), hp: 10 };
hero.position.x += 1.0;
hero.hp -= 1;
```

Assigning a field of a `let` local, a parameter or `self` is E0216 (`cannot assign to 'p.x' because 'p' is a 'let'
variable`), and a field of a read-only global variable is E0240. A field of a struct read from a Java field (section 8;
a target is a path, so a method's result is never one) is not a place: `entity.position.x = 1.0` is E0263, since it
would build a new record behind the script's back; `entity.position = v` (one construction) is allowed. Sum type
fields are never places: a variant is changed by building a new value. A Java object held in a struct field is still a
Java object: `spawn.target.hp = 1` writes the object's field, even when `spawn` is a `let`, since the struct itself
does not change (as `let m = ...; m.hp = 1;` in M3).

### 1.5 Methods

A method is a function whose first parameter is `self`, of the struct's type, immutable (E0216 on assignment). It is
called on any value of the type, `money.dollars()`, including temporaries (`(a + b).length()`). Methods, fields and
operators share the struct's member namespace (E0214). A method cannot be called through the type (`Money.dollars`
is E0231). Methods may be recursive and may call each other and the module's functions, which may call them. A `fn`
in a struct or enum body whose first parameter is not `self` is E0112; `self` anywhere else (a function's parameter, a
later parameter of an operator that already has one) is E0113.

`fn toString(self) -> string` gives the type a text form: `print`, `string(...)` and interpolation call it
(`docs/language/06-expressions.md` 6.9 and 6.10). Any other signature for a method named `toString` is E0268. A struct
without it has no text form (E0205, E0232).

### 1.6 Strings and Java objects in structs

A field of a reference type (`string`, `string?`, a Java class, nullable or not) holds a reference, copied with the
struct: the Java object itself is shared, as it is between two variables. `==` on such fields follows
`docs/language/06-expressions.md` 6.3 (content for strings, identity for declared classes). A non-null field never holds
`null`: every value written to it comes from an expression of its non-null type.

### 1.7 Recursion and size limits

- **No containment cycle.** A struct or sum type that contains itself through any chain of fields, variants and
  `Option`/`Result` arguments is E0257, reported once per cycle on the type declared first, naming the path
  (`'Node' contains itself through 'next' (Option<Node>)`). `Option<Node>` is a cycle: the value would have infinite
  size. Recursive data waits for M5's lists.
- **At most 127 scalars per type** (E0258): the scalars of section 7.1, the tag included. With it, a binary operator
  on two values of the type takes at most 254 parameter slots and fits the JVM's limit; it also bounds the return
  registers (7.4) and the cost of a copy.
- **At most 256 variants per sum type** (E0258), so that M5 can store tags in a `byte[]` column.
- **At most 32 levels of nesting** (E0259): types inside types, counted through structs, sum types and `Option`/
  `Result`. It bounds the recursion of the compiler's layout code, since a chain of one-field structs is small but
  deep.
- **Every type is measured**, not only the declared ones: an `Option` or a `Result` written as a type, or formed by
  `Some(v)` without an expected type, is measured where it is formed and reported there under its displayed name
  (`'Option<Big>' has too many values: 128, the limit is 127` for a `Big` of 127 scalars; E0259 likewise), and then
  stands for the error type.
- **At most 255 parameter slots per function** (E0234, now counted after scalarisation, `self` included): the JVM's
  limit. Its message counts slots: `function 'wide' needs 256 parameter slots, the limit is 255`.

### 1.8 Constant expressions

A game script wants defaults such as `position: vec3 = vec3(0.0, 0.0, 0.0)` and `target: Option<Monster> = None`, and
constants such as `const origin = vec3(0.0, 0.0, 0.0);`. Constant expressions (`docs/language/05-declarations.md`
5.2) therefore extend to:

- a construction of a struct or a vector (`vec3(...)` or `vec3 { ... }`) whose initialisers are constant expressions;
- a variant of a sum type whose fields are constant expressions, a unit variant, `None`, and `Some`, `Ok`, `Err` of a
  constant expression (`Ok()` included);
- a field of a constant struct (`origin.x`).

Operators and methods on struct constants are not constant expressions (they are functions), and `==` between two
constant structs is not folded. A struct or sum type constant folds into one constant per scalar at each use, so it
costs nothing at run time. `null` is a constant expression as the default of a nullable field (as in M3) and as the
initialiser of a nullable field inside a constant construction: `const lonely = Spawn { target: null };` is a constant,
as `Spawn {}` is when `target` defaults to `null`. Host constants stay scalar (`defineConstant` takes `i32`, `f32`,
`bool` and `string`).

**Defaults and cycles.** A field default may use every top-level constant of the module, wherever it is declared (as a
function may), and the global constants. Since a constant may construct a struct and so use its defaults, constants and
defaults can now depend on each other in a cycle that E0225 does not catch:
`struct Config { size: i32 = base.size } const base = Config {};`. The compiler folds constants and defaults on demand,
remembering each one it is folding; reaching one again is E0281, reported once per cycle on its first constant in
source order (on its first default, in declaration order, when it has no constant) and naming the path (`'base'
depends on itself through the default of 'Config.size'`). Every declaration of the cycle is then treated as an error
value, so no further diagnostic follows from it.

## 2. Sum types

### 2.1 Declaration

```
enum-declaration = "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                   { method | operator-definition } , "}" ;
variant          = identifier , [ "{" , variant-field , { "," , variant-field } , [ "," ] , "}"
                                | "(" , type , { "," , type } , [ "," ] , ")" ] ;
variant-field    = identifier , ":" , type ;
```

As `docs/language/05-declarations.md` 5.5, with the declaration rules of 1.1 and at most 256 variants (1.7). Variant
fields have no defaults. Variant names are unique in the enum (E0214) and are not top-level names: they are reached
through the enum (`Outcome.Hit`), so two enums may share variant names. The predeclared `Some`, `None`, `Ok` and `Err`
cannot name a variant (E0215).

### 2.2 Construction

Qualified in expressions: `Outcome.Hit { damage: 12, critical: false }` (with 1.2's rules), `Outcome.Heal(5)`
(one argument per type, E0204 otherwise), `Outcome.Miss`. Writing a variant in another form than its own
(`Outcome.Hit`, `Outcome.Miss(1)`, `Outcome.Heal { ... }`) is E0278 (`variant 'Hit' has named fields; write
'Outcome.Hit { ... }'`).

### 2.3 Semantics

A sum type value is one variant with its fields, copied like a struct. `==` compares the variants, then the fields of
the variant both have, with 1.3's rules; every sum type has it, as every struct does. Methods and
`toString` as in 1.5; methods usually `match self`. There is no field access on a sum type: patterns read variant
fields.

## 3. Option and Result

### 3.1 `Option<T>` and `T?`

They stay **two types**:

- `T?` is the Java form: a nullable reference, only for Java class types, opaque types and `string` (M3). It is
  matched with `null`, type, name and `_` patterns, and, by its type, with string literals and ranges (`string?`) and
  Java enum constants (`T?` of a Java enum) (4.2, 4.3).
- `Option<T>` is the script's sum type `Some(T) | None`, for any `T`, references and nullable references included
  (`Option<Hero?>` is legal; its `Some(null)` is matched by `Some(null)`, `Some(_)` or `Some(h)`, 4.3). It is matched
  with `Some(p)` and `None`.

No conversion between them is implicit, and neither pattern family applies to the other (E0210). The reasons: `T?` is
free at the boundary (it is the Java reference), while `Option` has its own tag; unifying them would make `_` and name
patterns mean "not null" at the top of a pattern on one spelling and "anything" on the other; and `i32?`, which the
unification would admit, would be a third spelling of the same thing. `docs/language/05-declarations.md` 5.6 recommends
`T?` for values that come from Java and `Option<T>` for script values; `match x { null => None, v => Some(v) }`
converts. One boundary rule joins them: a Java position of a record type that may be `null` is an `Option` in scripts
(8.2).

### 3.2 `Result<T, E>` is a value

`Result<T, E>` is the sum type `Ok(T) | Err(E)` for any `T` and `E`. A script function may take and return one, a
local or module variable may hold one, a struct may contain one. Type arguments are invariant: `Option<Hero>` is not
an `Option<Entity>` (their layouts differ, 7.1); a constructor takes its type from the expected type (3.4) instead.

`Ok(v)`, `Err(e)`, `Some(v)` and `None` are expressions now, typed by 3.4.

### 3.3 Mapped Java calls

A call of a Java method or constructor with mapped exceptions has type `Result<T, E>` (M3,
`docs/language/10-java-integration.md` 10.7), and is now an ordinary expression of that type: it can be stored, passed,
returned, matched with `match` (both outcomes of one call, the M3 deferral) or `if let`. At run time the result is
materialised into its scalars by the call's own exception handler, without allocation (7.8). A void method gives
`Result<(), E>` (3.7), whose `Ok` matches only `Ok(_)` or `Ok()` (E0256, 3.7).

M3's restrictions go:

- **E0249 is retired.** An `if let` or `match` over a mapped call may appear anywhere: the lowering spills pending
  operands before the call (7.5).
- **E0248 is narrowed** to discarding: a call whose value is a `Result`, of a Java method or constructor or of a script
  function, method or operator, must not have its value discarded, since a mapped exception is an expected failure the
  script must handle. Discarding follows `docs/language/07-statements.md` 7's statement rule, which M4 extends to every
  value that is thrown away: an expression statement, the trailing expression of a block used as a statement, and the
  body of an arm of a `match` or of a branch of an `if` used as a statement. In each such position only a call (`new`
  included), a block, an `if` or a `match` is allowed, and anything else is E0206 (`expression result is unused`), so
  `match c { true => 1 + 2, false => 0 }` as a statement is E0206 on both arms. Constructions are not calls:
  `Some(q.find(x));`, `Outcome.Heal(5);` and `Point { x, y };` are E0206 too. A call in such a position whose type is a
  `Result` is E0248; a call whose type only contains one (a struct with a `Result` field, an `Option<Result<...>>`) is
  not reported, since what it holds is the callee's data, already built. E0248 always names a call:
  `the result of 'parse' is discarded; it can fail with BadInputException or QuietException` for a Java call,
  `the result of 'load' is discarded; it can fail with 'string'` otherwise.
- **An unread `Result` local is warning W0006.** A `let` or `var` local of a `Result` type that no expression reads
  (`let r = q.find(x);` and nothing else) drops the error as surely as a discard: `'r' holds a Result that is never
  read; its error is ignored`. Assignments to the local do not count as reads; a read in unreachable code does.
  `let _ = ...` binds nothing and is the way to say the error is ignored on purpose.
- **E0246 is retired**: every pattern of 4.1 is supported.

`let _ = expression;` evaluates an expression and discards its value, any value. It is the explicit way to ignore a
`Result`, and the only `let` that takes `_`. It takes no type annotation, and its expression must have a value
(E0213 for a call without one, as for any `let`). At the end of the body of a function that returns a value, a
discarded `Result` is reported as an unused value is there: E0223 (`use 'return'`) when the end can be reached, the
call's own E0248 otherwise, so one mistake gives one diagnostic.

### 3.4 Expected types

`None`, `Ok(v)`, `Err(e)` and `Some(v)` take their type arguments from an **expected type** when there is one; without
one, `Some(v)` has type `Option<type of v>` (`Some()` has `Option<()>`) and the others are E0262 (`the type of 'None'
cannot be inferred here; store it in a typed variable first`). Expected types come from:

- the written type of a variable, a parameter's type for an argument of a script function, method or operator call, a
  field's type in a construction, the function's return type for `return`, the place's type for an assignment;
- an argument of a Java method, constructor or host function: the parameter's type when every overload of that name
  with that number of arguments has the same script type at that position (a nullable record parameter is an
  `Option<S>`, 8.2); otherwise the argument has no expected type, and overload resolution (M3) runs on the types the
  arguments have without one;
- the other operand of `==` and `!=`, when its type does not itself need an expected type (`target == None`);
- for an `if` or `match` used as a value, the expected type of the whole, else the type of its first branch whose type
  does not need one and is neither `never` nor erroneous;
- inside those: branches, blocks' trailing expressions, and the arguments of `Some`, `Ok` and `Err`, so
  `let r: Result<Option<i32>, string> = Ok(None);` and `let o: Option<Entity> = Some(hero);` work.

An expected type that is not an `Option` counts as none for `Some` and `None`, and one that is not a `Result` as none
for `Ok` and `Err`: `let n: i32 = None;` is E0262, and `let s: i32 = Some(1);` is E0210 for the `Option<i32>`.

The operands of other operators (arithmetic, comparisons, user-defined operators) have no expected type: a user
operator is chosen from its operands' types (5), so `money + None` is E0262. Expected types are used for these
constructors only; every other expression keeps its own type, and M3's rules for `null` (E0254) and `if` branches are
unchanged. One consequence, stated in `docs/language/05-declarations.md` 5.6: `if c { hero } else { rock }` widens to
`Entity`, but `if c { Some(hero) } else { Some(rock) }` without an expected type is E0210 (the first branch makes the
expected type `Option<Hero>`, and `Option` is invariant); `let o: Option<Entity> = if c { ... }` works.

### 3.5 The never type

A block **without a trailing value** whose end cannot be reached (it returns, breaks or traps; `break` and
`continue` only where the block is not used as a value, E0218) has the internal type `never`, and so has an `if` or
`match` every branch or arm of which has type `never`; `never` is assignable to every type and shown as `never` in
diagnostics; it cannot be written. A block with a trailing value keeps that value's type, even when its end cannot be
reached (`{ return 1; 2 }` is an `i32`). This removes the placeholder value `docs/language/06-expressions.md` 6.6 asks
for:

```
let amount = match Numbers.parse(text) {
    Ok(n) => n,
    Err(_) => { return 0; }
};
```

Branches of type `never` are ignored when computing an `if` or `match` value's type. Existing scripts with a
placeholder stay valid (the placeholder is still reported as unreachable code, W0002).

A value of type `never` never exists, so an operator, a compound assignment, a conversion, a member access, `print`,
an interpolation or a construction (of a struct, a variant, `Some`, `Ok` or `Err`) applied to it is not checked, as
one applied to an erroneous value is not, and assigning a variable of type `never` checks only the value: the checker
binds the operation as the evaluation of its operands, in order, up to the first of type `never` (`NeverOperands`),
so the emitter never sees an operation on it, and no type holds `never` (`Some({ return 1; })` is not an
`Option<never>`). `&&` and `||` take a right operand of type `never` for a `bool`, since they may not evaluate it. The
patterns of a `match` or an `if let` whose scrutinee has the type `never` are never tested: they are not checked
against it, the names they bind have the type `never`, the pattern analysis skips them, and lowering keeps the
scrutinee alone. A local of type `never` is only used after its declaration, which never completes, so lowering drops
every use. A module variable cannot take the type `never` from its initialiser (E0282): a function that uses it is
compiled, and would need a cell of that type.

### 3.6 Searching and parsing

The two operations `docs/language/06-expressions.md` (6.5, 6.8) defers to `Option`:

| Member                | Result        | Meaning                                                                         |
|-----------------------|---------------|---------------------------------------------------------------------------------|
| `s.indexOf(t)`        | `Option<i32>` | the first code-unit index of `t` in `s`, `Some(0)` for an empty `t`             |
| `i32.parse(s)`        | `Option<i32>` | `-`? ASCII digits, nothing else (no `+`, no spaces), within range; else `None`  |
| `f32.parse(s)`        | `Option<f32>` | `-`? digits [`.` digits] [(`e`\|`E`) [`+`\|`-`] digits], or `NaN`, `Infinity`, `-Infinity`; the nearest `f32` (round half to even); else `None` |

`f32.parse` accepts every text form of `docs/language/06-expressions.md` 6.10, so `f32.parse(string(x))` gives `x` back
for every `x` (bit for bit apart from NaN payloads). Both reject non-ASCII digits, which `Integer.parseInt` would accept
by Unicode version. `f32("1.5")` stays E0232.

### 3.7 The empty type `()`

A `Result` whose success carries nothing, the brief's "cannot afford" case, is written `Result<(), E>`:

```
fn buy(item: Item) -> Result<(), string> {
    if gold < item.price {
        return Err("cannot afford");
    }
    gold -= item.price;
    return Ok();
}
```

`()` is the type of no value, the type M3 calls `unit` internally (a call of a function without a result, `print`, a
`void` Java method). It is written only as a type argument (E0280 elsewhere; a function without a result still omits
`->`). It has no scalars (7.1). Every case:

- **Values.** The value is written by omitting the argument: `Ok()`, `Err()`, `Some()`. No other expression produces a
  `()` that can be used: a call of a function without a result stays E0213 as an argument (`Some(log("x"))`), and
  `()` is not an expression.
- **Typing.** `Ok()` where a `Result<i32, string>` is expected is E0210 (`expected a value of type 'i32', found
  '()'`). `Some()` without an expected type is an `Option<()>`; `Ok()` and `Err()` without one are E0262.
- **Equality.** `()` has `==`, always `true`, so `Result<(), string>` and `Option<()>` have `==` and `print(r ==
  Ok());` is valid.
- **Patterns.** `Ok()` and `Ok(_)` (likewise for `Err` and `Some`) match it. A name cannot bind it: E0256 is
  generalised to every `()` position, `'Ok' holds no value here, so it cannot bind 'x'; write 'Ok(_)' or 'Ok()'`
  (for `if let Ok(x) = buyResult`, `if let Some(x) = c`, and M3's `if let Ok(nothing) = quests.launch(1)`).
- **Java.** A void mapped Java method has type `Result<(), E>`, so its result can be stored, passed and returned.
- **Spelling.** Diagnostics spell the type `()` everywhere, replacing M3's `'unit'`: `a value of type '()' cannot be
  called`, `cannot print a value of type '()'`, `Result<(), RuleException>`. 13.3 lists the scripts that change.

## 4. Pattern matching

### 4.1 Grammar

`docs/language/16-grammar-summary.md` 16's pattern grammar, with these additions:

```
match-expression = "match" , head-expression , "{" , [ arm , { arm-separator , arm } , [ "," ] ] , "}" ;
arm              = pattern , [ "if" , expression ] , "=>" , ( block | expression ) ;
arm-separator    = "," | (nothing after an arm whose body is a block) ;
single-pattern   = ... | named-type , ( identifier | "_" ) | path , "(" , ")" ;
literal-pattern  = ... | ( "i32" | "f32" ) , "." , identifier ;     (the numeric constants of 14.2, 4.2)
```

- A `match` starting a statement is a statement, as `if` is, and needs no `;`.
- An arm body that starts with `{` is a block, and the arm ends at its `}`: `x => { a } + 1` is not one expression.
  A block body needs no `,` after it.
- A guard is an ordinary expression ending at `=>`: the head-expression restriction does not apply to it. The
  scrutinee follows the restriction; a `match` may itself appear in a head expression (`if match x { ... } { ... }`),
  since `match` starts it unambiguously.
- A string literal pattern cannot contain `${...}` (E0111).
- A `match` with no arms is allowed only on a scrutinee of a type with no values, and there is none in M4, so it is
  E0269. A bad pattern is E0111 (`expected a pattern, found '+'`).

### 4.2 Patterns and their types

A pattern is checked against the type of the value it matches (its *expected type*), from the scrutinee down. Every
mismatch is E0210 with M3's wording, the pattern's type first: `expected a value of type 'Result', found 'string'`,
`expected a value of type 'i32', found 'string?'`.

| Pattern                    | Expected type                                       | Matches                                     |
|----------------------------|-----------------------------------------------------|---------------------------------------------|
| `_`                        | any                                                 | anything (at the top of a pattern on a `T?`, anything but `null`: 4.3) |
| `name`                     | any                                                 | as `_`, binding an immutable local          |
| `42`, `-1`, `i32.max`      | `i32`                                               | equal value                                 |
| `1.5`, `-0.0`, `f32.nan`, `f32.infinity`, `-f32.infinity` | `f32`                | identity rule: NaN matches NaN, `-0.0` only `-0.0` |
| `true`, `false`            | `bool`                                              | equal value                                 |
| `"north"`                  | `string`, `string?`                                 | equal content                               |
| `a..b`, `a..=b`            | `i32`, `f32`, `string`, `string?`                   | `a <= x < b`, `a <= x <= b` with `docs/language/06-expressions.md` 6.3's comparisons (IEEE for `f32`: never NaN, `-0.0` inside `0.0..1.0`) |
| `null`                     | `T?`                                                | `null`                                      |
| `Type name`, `Type _`      | a Java class type, `T?` of one, an opaque type    | a non-null instance of the declared class `Type`, bound with that type |
| `string s`, `string _`     | `string?`                                           | a non-null string, bound as `string`        |
| `Direction.NORTH`          | a declared Java enum, or `T?` of one                | that constant (identity)                    |
| `Point { x, y: 0.0, .. }`  | the struct                                          | every listed field's pattern                |
| `Outcome.Hit { .. }`, `Hit { .. }`, `Heal(n)`, `Miss` | the sum type             | that variant and its fields' patterns       |
| `Some(p)`, `None`, `Ok(p)`, `Err(p)`, `Ok()` | `Option<T>`, `Result<T, E>`       | that variant                                |
| `p \| q`                   | any                                                 | either                                      |

Rules:

- **Names and variants.** A single identifier that names a variant of the expected sum type is a variant pattern, never
  a binding: a unit variant (`Miss`, `None`) matches it, and a variant with fields written bare (`Hit`, `Some`) is
  E0278. The predeclared `Some`, `None`, `Ok` and `Err` are never bindings: on a type that is not `Option` or `Result`
  they are E0210. Any other identifier is a binding. Warning W0005 flags a binding named like a constant in scope (a
  module `const`, a global constant) or like a constant of the expected Java enum (`NORTH` on a `Direction`): `'NORTH'
  binds a new name here; it does not compare with the constant 'Direction.NORTH'`. It also flags a binding named like a
  declared Java class, the likely slip for a type pattern: `match e { Hero => 1, _ => 2 }` warns `'Hero' binds a new
  name here; to test the type, write 'Hero _'`. (A binding, like a `let` or parameter, named like a type of the module
  or an engine struct type is E0214, 1.1, and one named like a built-in type E0215; declared Java classes only warn,
  since M3 scripts may already use such names for locals.)
- **Qualified paths** name a variant of the expected sum type or a constant of the expected Java enum (E0210 for
  another type, E0230 for an unknown member).
- **Fields.** A struct or named-variant pattern lists each field once (E0261), and either all of them or `..` (E0274
  names the first missing one). `x` alone is `x: x`. A positional variant pattern has one sub-pattern per field
  (E0273). A struct, vectors included, has only the named form: `vec2(0.0, y)` as a pattern is E0278 (`'vec2' is a
  struct; write 'vec2 { ... }'`).
- **Literals and ranges.** Literals are those of `docs/language/03-lexical-structure.md` 3.3 (`-2147483648` allowed)
  and the numeric constants `i32.min`, `i32.max`, `f32.nan`, `f32.infinity` (also negated), `f32.max`, `f32.min`,
  `f32.minPositive` and `f32.epsilon`. Named constants of the script or the host are not patterns (16). A range must
  contain a value (E0272 for `5..5`, `5..=4`, a NaN bound or an empty string range).
- **Type patterns** name a declared class or interface (E0229 otherwise), or `string` on a `string?`. A type pattern
  is E0275 (`a value of type 'Item' is never a 'Monster'`) if and only if its type and the expected type are provably
  disjoint (7.7); every other pairing is allowed. They never match `null`. A pattern of the expected type itself, or of
  one of its supertypes, is a non-null test.
- **Alternatives** bind the same names with the same types in every branch (E0270); a name is bound at most once in a
  pattern (E0271).
- **Bindings** are immutable locals, in scope in the guard and the arm's body. A binding of a struct or sum type
  binds a copy. A binding may shadow a parameter (W0001, as any local) or an outer local.
- **Errors.** A pattern with an error is reported once, at its first erroneous sub-pattern, and its arm is left out of
  the analysis of 4.6; a `match` with such an arm is not checked for exhaustiveness. So one mistake gives one
  diagnostic, never a W0004 or E0269 that follows from it.

### 4.3 `null` in patterns

One rule, stated once in `docs/language/08-pattern-matching.md`: **the scrutinee is tested for `null`; what it
contains is not.**

- At the **top** of a pattern (the whole pattern of an `if let` or of a `match` arm, or one of its top-level
  alternatives), on a scrutinee of type `T?`, `_` and a name match only a non-null value, and a name binds it as `T`.
  This is M3's `if let hero = world.findHero(name)`.
- **Everywhere else** (inside `Ok`, `Err`, `Some`, a variant or a struct), `_` and a name match every value of their
  position, `null` included, and a name binds the position's own type, `T?`. This is M3's `if let Ok(place) =
  quests.find(name)`, where `place` is a `string?` and matches a `null` result.
- To test for non-null inside a pattern, write a type pattern (`Some(Hero h)`, `Spawn { target: Monster m, .. }`,
  `Ok(string s)`); to test for `null`, write `null`.

So no M3 script changes meaning, `null` at the top is always explicit (a `match` over a `T?` needs a `null` arm, and
`null | _` is the catch-all), and `Spawn { target: _, .. }` is as irrefutable as `Spawn { .. }`.

### 4.4 `match`

`match` evaluates its scrutinee once, then tries the arms in order; the first arm whose pattern matches and whose
guard is `true` runs. Guards run in arm order, only for arms whose pattern matched, and may have side effects.

As a value, a `match` has the type of its arms under 6.6's rules for `if` (E0211, now also `'match' arms have
different types`), with 3.5's `never` arms ignored. As a statement, arm values are discarded and arms may
have any types; each arm body follows the statement rule of 3.3 (a call, block, `if` or `match`, else E0206; E0248 for
a call of type `Result`).

A `match` is exhaustive (E0269), whether used as a value or not: `this 'match' does not cover every value: missing case
'Outcome.Hit { critical: false, .. }'`. An unreachable arm or alternative is warning W0004 (`unreachable pattern`),
reported on the pattern.

### 4.5 `if let`

`if let pattern = scrutinee` accepts every pattern; M3's four forms keep their meaning (4.3). The pattern must be able
to fail for the scrutinee's type: E0247 keeps its code and states the general rule, `'if let' needs a pattern that can
fail; this one matches every value of type 'Hero'`. A name or `_` on a `T?` can fail (top of the pattern, 4.3); on a
`Result` it cannot, so M3's `bindingPatternOnResult.script` reports E0247 instead of E0210. On the literal `null`,
whose type is not a `T?`, a name matches every value (there is only one), so `if let nothing = null` stays E0247.
Bindings are visible in the `if` arm only, as in M3. `while let` is not added.

### 4.6 Exhaustiveness and reachability

The checker runs the **usefulness** algorithm of Maranget ("Warnings for pattern matching", 2007) on the matrix of
the arms' patterns, one row per top-level alternative, guarded rows excluded from coverage:

- an arm (or top-level alternative) is unreachable if its pattern is not useful against the unguarded rows before it
  (W0004);
- the `match` is exhaustive if the **true wildcard** (matching every value, `null` included) is not useful after all
  unguarded rows; if it is, the algorithm's witness is the missing case (E0269).

Alternatives nested inside a pattern (`F { a: true | false, .. }`) are expanded **lazily**, as in Maranget's
algorithm: a row is split into one row per alternative only when the alternative reaches the head column of the matrix
being specialised, and never before. A struct of 100 `bool` fields each written `true | false` therefore costs rows in
proportion to the columns visited, not 2^100 up front, and every expansion is charged to the budget below.

The user's `_` and names are the true wildcard, except at the top of a pattern on a `T?` column, where they are the
*non-null* constructor with a true wildcard below (4.3). Constructors per type:

| Type                          | Constructors                                    | Complete set                                     |
|-------------------------------|-------------------------------------------------|--------------------------------------------------|
| `bool`                        | `true`, `false`                                 | both                                             |
| struct, vector, `()`          | one, with its fields as sub-columns             | always                                           |
| sum type, `Option`, `Result`  | its variants                                    | all variants                                     |
| `T?`                          | `null`, and *non-null* with a `T` sub-column    | both                                             |
| `i32`                         | disjoint intervals split at every literal and range bound of the column | intervals covering `i32.min..=i32.max` |
| declared Java enum            | its constants                                   | all constants, if every one is visible (M3 narrowing may hide some) and its name is an identifier that is not a keyword |
| declared Java class or interface, opaque type | the cells of the column (below) | always, by construction (below)          |
| `f32`, `string`               | each distinct literal and each distinct range   | never: a wildcard or name is required            |

**Java classes.** Type patterns overlap (a class and its subclasses; an interface and the unrelated classes that
implement it), so they are not constructors themselves. Instead, a column whose (non-null) type is a declared class or
interface `D` is split into **cells**, which are the constructors:

1. **Named types.** Let `K` be `D` together with every type named by a type pattern in the column that is a proper
   subtype of `D`. Patterns naming `D` or a supertype of `D` are wildcards; patterns naming a type that is neither a
   subtype nor a supertype of `D` (an interface overlapping `D`) add nothing to `K`.
2. **Sealed closure.** Repeatedly, for each `C` in `K` that is sealed and whose permitted subclasses are all declared
   classes (a record declared as a struct, 8.4, counts as not declared), add the permitted subclasses to `K`.
3. **Cells.** For each `C` in `K`, `cell(C)` is the set of instances of `C` that are not instances of another member of
   `K` that is a proper subtype of `C`. A cell is **empty**, and dropped, when `C` is an interface or an abstract
   class that is sealed and all of whose permitted subclasses are in `K`. A sealed class that is not abstract keeps its
   cell: its own instances, which no subclass pattern covers (witness `Token _`). An open class or interface keeps its
   cell: the instances of subclasses the engine does not know.

Every non-null value of type `D` lies in at least one cell, so the cells are a complete set and no default matrix is
needed. A type pattern `T` and a cell `cell(C)` relate in one of three ways:

- `T` **covers** the cell if `C` is a subtype of `T` (every value of the cell is a `T`);
- `T` is **disjoint** from the cell if `T` and `C` are provably disjoint (7.7), or `T` is a subtype of a member of `K`
  that is a proper subtype of `C` (whose instances the cell excludes);
- otherwise `T` **may match** the cell (an interface that some unknown subclass of `C` may implement).

Specialising the matrix of earlier rows by a cell keeps the rows that cover it and the wildcard rows (the column is
removed: a type pattern has no sub-patterns) and drops the others, including rows that only may match: such a row is
never counted as covering, so exhaustiveness is sound. Specialising the row under test (the arm being checked, or the
true wildcard) keeps it when it covers or may match the cell, so a row is reported unreachable only when every cell it
could match is covered by earlier rows: a missed warning is possible, never a false one. A row of type pattern `T` is
useful if it is useful in some cell it covers or may match; the true wildcard is useful if it is useful in some cell,
and the first such cell gives the witness `C _`.

A nullable column of type `D?` first splits into `null` and *non-null* (4.3); the non-null sub-column is the class
column above. An opaque type's column is a class column whose `K` is the opaque class alone: only a wildcard covers its
cell.

Worked example. `Entity` is an open class, `Hero` a final subclass that does not implement the interface `Named`, and
`Monster` a subclass of `Entity` that implements it:

```
match e {                 // e: Entity
    Hero h => 1,
    Named n => 2,
    Entity _ => 3,
}
```

`K` = {`Entity`, `Hero`} (`Named` is not a subtype of `Entity`); the cells are `cell(Hero)` and `cell(Entity)`, the
entities that are not heroes. Row 1 covers `cell(Hero)` and is disjoint from `cell(Entity)`. Row 2 is disjoint from
`cell(Hero)` (`Hero` is final and does not implement `Named`) and may match `cell(Entity)`; against row 1 alone,
`cell(Entity)` is uncovered, so row 2 is reachable. Row 3 is a wildcard (`Entity` is `D`); in `cell(Entity)`, row 1 is
dropped as disjoint and row 2 as only may-match, so row 3 is reachable. The true wildcard is not useful after row 3, so
the `match` is exhaustive; without row 3, `cell(Entity)` is uncovered and the witness is `Entity _`. Had `Hero`
implemented `Named`, row 2 would cover `cell(Hero)`, and a later `Hero h` row would be unreachable (W0004).

With a sealed hierarchy: `sealed interface Shape permits Circle, Square` (both final and declared) gives `K` =
{`Shape`, `Circle`, `Square`}, the cell of `Shape` is empty, and `Circle c => .., Square s => ..` is exhaustive. A
non-abstract `sealed class Token permits Coin` gives the cells `cell(Token)` (exactly `Token`) and `cell(Coin)`, so
`Coin c => ..` alone misses `Token _`.

Precision: `i32` coverage and reachability are exact. For `f32` and `string`, a row is found unreachable only when the
same literal or the same range appears earlier, or after a wildcard: a literal inside an earlier range is not reported
(a missed warning, never a false one). For Java classes, precision is as stated above; cells of interfaces named in
`K` may overlap other cells, which can only make the checker ask for a wildcard that a closed set of rows would not
need, never accept a `match` that misses a value.

The witness is printed as a pattern: the variant with its relevant fields and `..`, `null`, a Java enum constant, the
smallest uncovered `i32` value, a cell as `Villain _` (a non-abstract sealed class as `Token _`), or `_` for `f32` and
`string`.

**Budget.** Usefulness is exponential in the worst case, and each step's cost grows with the matrix. The unit is one
row scanned or one pattern cell built: every specialisation (by a constructor, a cell or an interval) charges the rows
it scans plus the rows it produces times the number of columns of the result, so that specialising a long column by
each of its many constructors counts even when no column is left (an `i32` column of literals, nested in `Some(...)`
or a field, specialised by each of them); every lazy expansion of alternatives charges its rows times its columns. A
default matrix of the usefulness check shares the tails of the rows it keeps and builds no cell, so it charges the
rows it scans; a dispatch on 55 `bool` fields, one arm per field, then spends about a seventh of a match's budget. The
decision-tree builder of 7.7 charges the same way for each node's matrix, so tests it duplicates across paths are
counted. One `match` or `if let` may spend 1,600,000 units and a module 20,000,000, as `FoldingBudget` bounds constant
folding; a match of about 850 `i32` literal arms is the largest that fits. A `match` or `if let` past its own budget
is E0276 (`this pattern match is too complex to check; split it`) on its scrutinee; it is not compiled, and checking
goes on with the next one, each such match charging what it spent to the module's budget. Past the module's budget,
E0276 is reported once more (`the pattern matches of this module are too complex to check in total; split them`) at
the match that exceeds it, and later matches of the module are neither checked nor compiled. So neither one hostile
`match` nor thousands of them stall a compilation, and a compilation reports at most one E0276 per match plus one for
the module.

### 4.7 NaN and zeros

Literal patterns use the identity rule (`docs/language/06-expressions.md` 6.3): `f32.nan` matches every NaN, `0.0` does
not match `-0.0`. Ranges use IEEE comparisons: no range matches NaN, `0.0..1.0` contains `-0.0`. Struct `==` uses IEEE
for its `f32` fields. So `match p { vec2 { x: f32.nan, .. } => ... }` matches a NaN `x`, while `p == p` is false. Both
are stated in `docs/language/08-pattern-matching.md` 8.2.

## 5. Operator definitions

`docs/language/05-declarations.md` 5.7's grammar and rules, made precise:

- **Shape.** Binary `+ - * / %` and `<` take two parameters, unary `-` one (E0265). One parameter is `self` (the
  declaring type) or the other is of the declaring type (E0264). `<` returns `bool` (E0266); the others return any
  type. Operators are declared in a struct or enum body only, so the built-in types and Java classes get none.
- **Duplicates.** Two definitions of one operator with the same parameter types in one type are E0214.
- **Resolution.** For `a op b` where either operand is a struct or sum type, the candidates are that operator's
  definitions in the operand types' bodies whose parameter types equal the operands' types (exactly; assignability
  only for Java class parameters). One candidate is called; none is E0202; two (one in each type) is E0267
  (`'a * b' is ambiguous: both 'Meters' and 'Ratio' define it`). Unary `-` resolves in its operand's type.
- **Derived comparisons.** `a > b` is `b < a`, `a <= b` is `!(b < a)`, `a >= b` is `!(a < b)`: the operands are
  evaluated left to right first (spilled to locals when swapped), then the call. These are the definitions for a total
  order; a type whose `<` is not one gets what these formulas give, as `docs/language/05-declarations.md` 5.7 states.
- **Compound assignment.** `a op= b` is `a = a op b`, allowed when the result type equals `a`'s (otherwise E0202 on the
  operator, as M3 reports for scalars: `operator '+=' cannot be applied to 'Meters' and 'Ratio'`), on every place: a
  local, a field, a module or global variable, a Java field. The place is evaluated once: a receiver the place is
  reached through (`x.next()` in `x.next().pos += v`) is stored in a hidden local first, then the place is read and
  written through it.
- `==`, `!=`, logic, assignment, indexing, calls and member access cannot be defined (the grammar has no place for
  them). Operators are not values.

An operator is a function: it can recurse, call others, and its traps show it in the stack as `Money.operator +`
(7.10).

## 6. Vectors and quaternions

### 6.1 Types and operations

`vec2`, `vec3`, `vec4` (fields `x`, `y`, `z`, `w` in that order) and `quat` (`x`, `y`, `z`, `w`) are built-in
structs of `f32` fields: everything in section 1 applies (field places, `==` with IEEE comparison, patterns, fields of
other types, constants). Their names are predeclared types.

| Form                                        | Types                                  | Result                             |
|---------------------------------------------|----------------------------------------|------------------------------------|
| `vec3(x, y, z)`, `vec3 { x: .., y: .., z: .. }` | `f32` arguments                    | construction (likewise each type)  |
| `a + b`, `a - b`, `a * b`, `a / b`          | two vectors of one size                | component-wise                     |
| `a * s`, `s * a`, `a / s`                   | vector and `f32`                       | each component times / divided by `s` |
| `-a`                                        | vector, `quat`                         | each component negated             |
| `a.dot(b)`                                  | two vectors of one size                | `f32`                              |
| `a.cross(b)`                                | `vec3`                                 | `vec3`                             |
| `a.lengthSquared()`, `a.length()`           | vector                                 | `f32`                              |
| `a.normalized()`                            | vector, `quat`                         | same type                          |
| `a.distance(b)`                             | two vectors of one size                | `f32`                              |
| `a.lerp(b, t)`                              | two vectors of one size, `f32`         | same type                          |
| `quat.fromAxisAngle(axis, angle)`           | `vec3`, `f32` (radians)                | `quat`                             |
| `q * r`                                     | two `quat`                             | Hamilton product                   |
| `q.conjugate()`                             | `quat`                                 | `quat`                             |
| `q.rotate(v)`                               | `quat`, `vec3`                         | `vec3`                             |
| `q.slerp(r, t)`                             | two `quat`, `f32`                      | `quat`                             |

The computed members are methods (a call): `v.length()` with parentheses, unlike `s.length`, which reads a string's
stored count. `docs/language/14-standard-library.md` 14.4 says so next to the table, since writers will mix them up.
Compound assignment (`position += velocity`, `v *= 2.0`) follows 5's rule for every operator of the table whose result
has the place's type. Vectors and `quat` have a text form, `vec3(1.0, 2.0, 3.0)` and `quat(0.0, 0.0, 0.0, 1.0)` with
`docs/language/06-expressions.md` 6.10's `f32` forms, so they print and interpolate. No other operators (`%`, `<`,
`s / a`) are defined, and scripts cannot add operators to these types.

### 6.2 Exact definitions

Every operation is defined as a sequence of `f32` operations, evaluated left to right with one rounding each, and calls
of the deterministic math of `docs/language/14-standard-library.md` 14.3. JVM `float` arithmetic is IEEE 754 binary32
with round-to-nearest-even on every JVM since Java 17, and the JVM never contracts a multiply and an add into a fused
one, so these are bit-identical everywhere. Sums associate to the left: `p + q + r` is `(p + q) + r`.

- `dot`: `ax*bx + ay*by` for `vec2`, `ax*bx + ay*by + az*bz` for `vec3`, `ax*bx + ay*by + az*bz + aw*bw` for `vec4`
  and for the four components of `quat` (used by `slerp`); `lengthSquared()` is `a.dot(a)`; `length()` is
  `math.sqrt(a.lengthSquared())` (correctly rounded; it overflows to infinity beyond about `1.8E19`, with no scaling);
- `distance(b)`: `(a - b).length()`;
- `normalized()`: with `l = a.length()`, `a` itself if `l == 0.0`, else each component divided by `l` (a NaN or
  infinite length gives what the divisions give);
- `lerp(b, t)`: per component `ac + (bc - ac) * t`, as `math.lerp`;
- `cross(b)`: `(ay*bz - az*by, az*bx - ax*bz, ax*by - ay*bx)`;
- `fromAxisAngle(v, angle)`: `h = angle * 0.5`, `s = math.sin(h)`, `(vx*s, vy*s, vz*s, math.cos(h))`; the axis is used
  as given, and should have length one;
- `q * r` (Hamilton product): `x = qw*rx + qx*rw + qy*rz - qz*ry`, `y = qw*ry - qx*rz + qy*rw + qz*rx`,
  `z = qw*rz + qx*ry - qy*rx + qz*rw`, `w = qw*rw - qx*rx - qy*ry - qz*rz`;
- `conjugate()`: `(-qx, -qy, -qz, qw)`;
- `rotate(v)`: `t = ((qy*vz - qz*vy) * 2.0, (qz*vx - qx*vz) * 2.0, (qx*vy - qy*vx) * 2.0)`, then
  `v + t * qw + (qy*tz - qz*ty, qz*tx - qx*tz, qx*ty - qy*tx)`, component by component, for a unit `q`;
- `slerp(r, t)`: `d` = the four-component dot product of `q` and `r`; if `d < 0.0`, `r = -r` and `d = -d`; if
  `d > 0.9995`, `q.lerp(r, t).normalized()` (component-wise lerp of the four); else `θ = math.acos(d)`,
  `s = math.sin(θ)`, `a = math.sin((1.0 - t) * θ) / s`, `b = math.sin(t * θ) / s`, and each component `qc*a + rc*b`.

These definitions go into `docs/language/14-standard-library.md` 14.4, and a Java test pins their bits (14).

### 6.3 Quaternions in, matrices out

`docs/language/14-standard-library.md` 14.4's decision stands: `quat` covers rotating and turning toward targets, the
gameplay uses, and costs four scalars like a `vec4`; a `mat4` would cost sixteen in every local, parameter and register,
and composing transforms is the host engine's work. A host exposes its matrix class as a declared Java class if scripts
need one.

### 6.4 Java

A vector crosses the Java boundary as a host record mapped to it (8.1), so a host keeps its own vector classes. A host
whose vector class is not a record exposes methods with `float` parameters, which the brief recommends anyway.

## 7. Representation and code generation

### 7.1 Scalars and layouts

Every type has a **layout**: an ordered list of scalars, each with a JVM kind (`int`, `float`, or a reference class).

- `i32`, `bool`: one `int`; `f32`: one `float`; `string`, `string?`: `String`; a Java class type `T` or `T?`: `T`'s
  JVM class (the boundary class for opaque types, M3 7.3); `()`: no scalar.
- A struct: its fields' layouts concatenated in declaration order (nested structs flattened).
- A sum type: an `int` **tag** (the variant's index in declaration order), then the **union** of its variants'
  layouts. Each variant lays its own scalars out in order over per-kind **pools**: the *n*-th `int` scalar of a
  variant takes the pool's `int` slot *n*, and so on for `float` and for each reference class. A pool has as many
  slots as the variant that uses most. Slots are shared only within one kind, and reference slots only between
  scalars of **the same JVM class**: two variants holding a `Hero` share a slot, a `Hero` and a `string` do not. This
  keeps every slot typed exactly, so reads need no `checkcast` and stack map frames never merge two classes into
  `Object`.
- `Option<T>`: the sum type `Some(T) | None` (tag 0 is `Some`); `Result<T, E>`: `Ok(T) | Err(E)` (tag 0 is `Ok`), so
  `Result<string, string>` is a tag and one `String` slot.

Slot order: the tag, then the `int` pool, the `float` pool, then the reference pools in the order their classes first
appear in the declaration. **Every slot is written by every construction**: a variant writes zero, `0.0f` or `null`
to the slots it does not use. A value is then always fully defined, which M7's saves and M5's columns rely on, and no
dead reference keeps a host object alive.

```
enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss, Taunt(Monster) }
    tag:int   int0   int1   ref0:Monster
Hit     0     damage critical null
Heal    1     amount 0      null
Miss    2     0      0      null
Taunt   3     0      0      monster
```

The compiler records each layout (variant names per tag, the slot of each field) in the compilation result, with the
module's variables, for M7 and M9 (17).

### 7.2 Locals and debugging

A local of a struct or sum type is one JVM local per scalar (`LocalSlots` declares a run of slots). The
`LocalVariableTable` has one entry per scalar, named with `$` (the JVM forbids `.` in local names): `position$x`,
`hero$position$x`, `outcome$tag`, `outcome$int0`, `outcome$ref0`, each with its scalar's descriptor and the local's
scope. A debugger shows the scalars; M9's inspection rebuilds values from the recorded layouts. Hidden locals have no
entries, as in M1. The hidden locals of one statement are scoped to it, so the next statement reuses their slots
(`docs/design/03-04-lowering.md`, "Statement scopes"): a variable the statement declares for later ones is declared
before them, holding the zero of its type.

### 7.3 Parameters

A parameter is passed as its scalars, in layout order, as `docs/design/04-data-layout.md` 4.1 states:
`fn move(p: vec2, speed: f32)` is `move(FFF)`, `fn dollars(self)` of `Money` is `Money$dollars(I)`. The
`MethodParameters` attribute names each slot as the `LocalVariableTable` does.

### 7.4 Returns: return registers

A script function returning a value of *n* > 1 scalars returns **the first scalar** as its JVM result, and writes the
other *n* − 1 into the VM's **return registers** just before returning; the caller reads them right after the call. A
sum type returns its tag first.

`ReturnRegisters` is a final class of the runtime support package, one instance per VM, reached through a new linkage
entry (`docs/design/05-02-generated-code-and-vm-state.md` 5.2), with three arrays of 126 entries (`int[]`, `float[]`,
`Object[]`) and accessors the JIT inlines: `setInt(II)V`, `getInt(I)I`, `setFloat(IF)V`, `getFloat(I)F`,
`setReference(ILjava/lang/Object;)V` and `takeReference(I)Ljava/lang/Object;`, which also clears the entry so that no
host object stays reachable through it. Register *k* of a kind holds the *k*-th scalar of that kind after the first
scalar; a reference read is followed by a `checkcast` to the slot's class. Generated code never touches the arrays (the
audit's array rules are unchanged): the index is a constant operand of an accessor call.

```
fn mid(a: vec2, b: vec2) -> vec2 { return (a + b) * 0.5; }

static float mid(float a$x, float a$y, float b$x, float b$y)
    fload a$x; fload b$x; fadd; ldc 0.5f; fmul; fstore $0
    fload a$y; fload b$y; fadd; ldc 0.5f; fmul; fstore $1
    ldc #registers; iconst_0; fload $1; invokevirtual ReturnRegisters.setFloat(IF)V
    fload $0; freturn

let m = mid(p, q);
    fload p$x; fload p$y; fload q$x; fload q$y; invokestatic mid(FFFF)F; fstore m$x
    ldc #registers; iconst_0; invokevirtual ReturnRegisters.getFloat(I)F; fstore m$y
```

**Who uses them.** Script functions, methods, operators, module variable initialisers (`$init$name`), the snippet
method, the support methods of 7.9 (which take the registers as their first argument), and M6's function values.
**Nothing on the Java side does**: Java methods and host functions return records, which generated code takes apart
itself (8.2), and the host reaches struct results only through generated bridge methods (8.3). So no adapter shared by
several VMs, such as an engine host function's `ConstantCallSite`, ever touches a register.

**A rule for later milestones.** The invariant holds only while nothing runs on a script-to-script return path. So no
method-handle combinator, instrumentation or call-site wrapper (M6's cross-module `MutableCallSite`s, M8's metering,
M9's per-module timing and breakpoints) may run code that can reach host or script code after a struct-returning
target returns and before the caller's register reads. Such work wraps the call from the caller's side, around the call
and its register reads together, or runs before the call. `docs/design/04-data-layout.md` 4.1 states this rule, and
17 repeats it for each milestone concerned.

**Why it is safe.** The invariant: *between a register write and the reads that consume it, no other code runs.* A
function evaluates its whole return value into locals before writing any register, then writes them and returns; the
caller's reads are the next instructions after the call, into locals. **Every caller reads every register of the
result**, whatever it uses: the JIT drops `int` and `float` reads whose values are dead (they have no effect), and
reference reads clear their entries. No Java call (constructor, accessor, method, host function) sits between a write
and its reads, in a function or in a bridge (8.3). So nested calls, host functions calling back into the VM and
recursion cannot overwrite registers in flight, and a VM is confined to one thread
(`docs/design/05-11-threading-and-snapshots.md` 5.11), with registers per VM.

**Traps between a write and a read.** No instruction there can throw, except the JVM's own errors: until M8, a
`StackOverflowError` is the call-depth mechanism (`docs/design/05-06-traps.md` 5.6), and it can strike inside an
accessor call, after some `setReference` calls and before the caller's `takeReference` calls. The references written
would then stay reachable until the next call of that shape overwrote them. So every host entry (`HostEntry`,
`docs/design/05-06-traps.md` 5.6), when it turns an error into a trap or lets a trap or exception leave the VM, first
calls `ReturnRegisters.clearReferences()`, which nulls the reference array; it is runtime code, never called from
generated code, and costs nothing on the normal path. After any trap, no host object is reachable through the registers.

**Costs.** One `ldc`, a constant, a store or load and an array bounds check per extra scalar on each side; the JIT
inlines the accessors, but cannot remove the array stores, which are heap writes, and a reference register costs a GC
write barrier on `setReference` and on the clearing store of `takeReference`. No allocation. 15 measures each kind.

**No inlining in M4.** `docs/design/04-data-layout.md` 4.1 planned to inline small struct-returning functions in the
lowering. M4 does not: the JIT already inlines small static methods, inlining in the compiler would remove frames from
trap stack traces and break line attribution, and the benchmark (15) measures what the registers cost against
hand-written Java. If the cost matters, a later milestone adds inlining with frame metadata.

### 7.5 Lowering

Struct and sum type values are taken apart in the lowering step (`docs/design/03-04-lowering.md` 3.4). Two notions
first:

- A **pure** expression has no effect and its value cannot be changed by any other expression: a literal, a constant
  (folded), a read of an immutable local (`let`, parameter, `self`, a hidden local), and a linkage constant the
  emitter loads (a cell object, the services, the registers, the random generator, an exception mapping; the *cell
  object*, not the variable's value). Nothing else is pure: not a `var` local (a block in a later operand may assign
  it), not a module or global variable or a Java field (a call may re-enter the VM or run host code), not a call.
- A **needy** node needs an empty operand stack: a Java call or construction with mapped exceptions (its handler
  resumes, and a handler starts with an empty stack: correctness), and a loop (HotSpot compiles a loop on-stack only
  when nothing is pending under it, `docs/design/03-05-emitter.md` 3.5: performance).

Rules, in this order:

1. **Struct operands are immutable locals.** In every operation on struct or sum type values (component-wise arithmetic,
   `==`, a field read of a temporary, an argument, a construction's initialiser), each struct or sum type operand that
   is not an immutable local, and each scalar operand that is not pure, is first stored into hidden locals, left to
   right, by wrapping the operation in a value block where it occurs: `a * f()` on a module variable `a` becomes
   `{ let $1 = a; let $2 = f(); $1 * $2 }`. The block sits where the expression was, so conditional evaluation (`&&`,
   `if`, arms) is kept, `f()` runs once, and a call's register reads always follow it immediately. A hidden local is
   left out where the order of evaluation cannot be observed (plan amendment 4): a field read whose other scalars
   have no effect, an argument list or a construction whose impure scalars keep their order, an equality whose
   scalars have no effect.
2. **Component-wise expansion.** An operation whose operands are now immutable locals and pure scalars becomes one
   scalar expression per scalar: `$1 * $2` on `vec3` is three `f32` multiplications. Every operand is pure, so the
   order in which components read them is unobservable.
3. **Construction** evaluates initialisers in written order; an initialiser that is not pure goes into a hidden local
   first when the written order differs from the layout order.
4. **Assignment of a whole value** pushes every scalar of the source, then stores them into the target in reverse
   order: `p = vec2(p.y, p.x)` needs no temporaries and reads every source scalar before writing any.
5. **Equality** expands to the pairwise comparisons of 1.3, combined with `&` (sum types: tag first, then a
   `tableswitch` on the tag selecting the variant's comparisons).
6. **Returns** of a struct or sum type become a store into hidden locals, the register writes, and the return of the
   first scalar.
7. **Compound values of `if`, blocks and `match`.** A block, `if` or `match` used as a value whose type is a struct, a
   sum type, `Option` or `Result` gets **result locals**: hidden scalar locals, one per scalar of the type's layout,
   declared before the node with neutral values (`0`, `0.0f`, `null`) so that every path into a join assigns them.
   Each branch, arm or block that completes normally ends with a whole-value assignment (rule 4) of its value into
   the result locals; a branch, arm or block that cannot complete normally (a `never` one, or a placeholder such as
   `{ return q; q }`) gets none. When no branch, arm or block completes, the node gets no result locals and is lowered
   to its statement form, as M1 lowers a value that cannot complete. Otherwise the node becomes a statement, and
   its value is the result locals, read like an immutable local's scalars: the whole is the value block
   `{ let $r… = neutral; if c { …; $r = a } else { …; $r = b }; $r }`. Each assignment is the last statement of its
   branch's own statement list, so it stays in that branch's evaluation point; the spilling algorithm below treats
   the value block like any other, and the control node inside it is a statement on an empty stack, never wrapped in
   `let $t = C'`. A `match` uses the same result locals on every path to every arm, so stack map frames agree at the
   end label. A value of one scalar's type (`i32`, `f32`, `bool`, a reference) keeps M1's value-producing `if` and
   block, except an `if` with an `if let` condition (a pattern match, 7.7), which is lowered like a `match` value:
   with result locals, one for a scalar type, the rest of an `else if` chain included.
8. **Spilling**, last, over the whole lowered tree, so that every needy node runs on an empty stack (below).

**Spilling algorithm.** Spilled statements must run exactly when, and as often as, the expression they come from.
So the algorithm places them by **evaluation point**: the statement list that runs once each time a sub-expression is
evaluated. The evaluation points are the statements of a block, and the positions that are evaluated conditionally or
repeatedly, each of which gets a statement list of its own:

- the condition of every arm of an `if` after the first (evaluated only when the earlier conditions are false);
- the right operand of `&&` and `||` (evaluated only when the left one does not decide);
- the body of every branch of an `if` and every arm of a `match`, whether used as a value or a statement;
- a guard (evaluated at its leaf of the decision tree, 7.7, only when the pattern matched);
- the condition of a loop (evaluated before every iteration).

A `for` loop's bounds are evaluated once, before the loop, and spill in front of it like any operand; its step
statements are statements of their own. `lower(S)` rewrites a statement `S` into a list of statements;
`spill(e, top)` returns a list of hidden-local statements `P` and a residual expression `r` such that running `P` then
evaluating `r` is `e`, where `top` says that `e` itself sits on an empty stack (the whole value of an expression
statement, of a `let` initialiser, of a `return`, of a plain `=` to a local, or a first condition or a scrutinee).

Statements:

- **Simple statements** (expression statement, `let`, `return`, assignment, `print`): `(P, r) = spill(e, top)` for
  each expression in emission order (`spillOperands`, below), giving `P + [S(r)]`.
- **`if` chain** `if c₁ { B₁ } else if c₂ { B₂ } … else { E }`: `(P₁, r₁) = spill(c₁, true)` goes before the `if`;
  each branch block is `lower`ed in place. If spilling a later condition `cₖ` gives statements (`Pₖ` not empty), the
  chain is split before it: arms `k…` become the `else` block `{ Pₖ; if rₖ { Bₖ } else if … else { E } }` of arm
  `k − 1`, with `(Pₖ, rₖ) = spill(cₖ, true)`, and the rest of the chain is lowered the same way inside it.
- **Loop** (`while`, and the lowered `Loop`): a condition without a needy node stays. Otherwise the loop becomes
  `Loop(no condition, { P_c; if !r_c { break; } body }, step)` with `(P_c, r_c) = spill(c, true)`: the spilled
  statements run before every test, and `continue`, which runs the step and goes back to the top, runs them again.
- **`match`**: `(P_s, r_s) = spill(scrutinee, true)` goes before it; each arm body is `lower`ed in place as a block;
  a guard `g` with a needy node becomes the **guard block** `{ P_g; r_g }` with `(P_g, r_g) = spill(g, true)`, which
  stays at the guard's leaf.

Expressions, `spill(e, top)`:

- If `e` contains no needy node: `([], e)`.
- **Value block** `{ S₁; …; Sₖ; v }`: `(lower(S₁) + … + lower(Sₖ) + Pᵥ, rᵥ)` with `(Pᵥ, rᵥ) = spill(v, top)`: its
  statements, loops included, move to the statement list of the block's own evaluation point. Locals are symbols in
  the bound tree, so this changes no name's meaning. The move never crosses an evaluation point: a value block inside
  a guard, a branch, a later condition, a loop condition or the right operand of `&&`/`||` is flattened into that
  position's own list, never into the enclosing statement.
- **`a && b`, `a || b`**: if only `a` contains a needy node, `a` is spilled as the first operand of the operation
  (`(P_a, r_a && b)`). If `b` does, the node is first rewritten as `if a { b } else { false }` (or
  `if a { true } else { b }`), whose branch is an evaluation point, then handled as a control node.
- **Control node** (`if`, `match` or a rewritten `&&`/`||` used as a value): its first condition or scrutinee gives
  `(P_c, r_c) = spill(c, true)`; later conditions, branch bodies and guards are lowered as for statements, each branch
  value being spilled as `top` at the end of its own block (a branch starts with an empty stack when its control node
  does: a condition is consumed by the branch instruction, a scrutinee is stored before the tree). If `top`, the result
  is `(P_c, C')`; otherwise `(P_c + [let $t = C'], $t)`, so that `C'` is itself on an empty stack.
- **Needy call** with operands `a₁…aₙ`: `(P, a') = spillOperands(a₁…aₙ)`; the result is `(P, call(a'))` if `top`,
  else `(P + [let $t = call(a')], $t)`.
- **Any other operation** `O` (operators, conversions, interpolation, calls, constructions, `new`, `print`, field
  reads, stores with their place): `(P, a') = spillOperands(operands in emission order)`, result `(P, O(a'))`. The
  operands in emission order include what the emitter pushes before the operands (list below).

`spillOperands(a₁…aₙ)`: let `m` be the last index whose operand contains a needy node; for `i` from 1 to `m`, with
`(Pᵢ, rᵢ) = spill(aᵢ, false)`, append `Pᵢ`, then, if `i < m` and `rᵢ` is not pure, append `let $tᵢ = rᵢ` and use `$tᵢ`;
use `rₘ` as is, and `aₘ₊₁…aₙ` unchanged.

**Emitter sites that push before their operands**, each treated as an operation whose first operand is what it pushes:
`JavaEmitter.emitNew` (`new C; dup` before the arguments; M4's record constructions likewise), the five-or-more-part
interpolation of `ExpressionEmitter.emitStringArray` (`anewarray`, then `dup` and the index before each element),
`PrintEmitter` (the services object), random functions in `ExpressionEmitter` (the generator), `VariableEmitter`'s
module and global stores (the cell), and `JavaEmitter.emitFieldStore` (the receiver). The pushed constants are pure and
are pushed after the spilled statements; a receiver that is not pure is spilled like any operand. The cell is pushed
before the value of an assignment to a module or global variable only: a module variable's declaration evaluates its
initialiser in a method of its own (`$init$name`), on an empty stack, so its initialiser is `top`, and what it
spills stays in that method, as a value block `{ P; r }` (plan amendment 19). Register writes and record
constructions of M4 take only immutable locals (rules 1 and 6), so they have no needy operand.

**Why it is correct** (sketch, by induction on the tree).

- *Empty stack.* Every needy node in the output is the whole initialiser of a `let` in a statement list, or a `top`
  value of a statement, of a guard block or of a branch, or a first condition or scrutinee. Each of these starts with
  an empty stack: the statement lists of a function body, the top level and a snippet (M1); a branch block and an
  `else` block holding a split chain (the condition was consumed by the jump); a loop body's first statement (the
  loop's back edge carries nothing); a guard block at its leaf (the scrutinee and the bindings are in locals, 7.7).
  Value blocks no longer hold statements that contain needy nodes, since they were moved out.
- *Same evaluations.* Every `P` is placed in the statement list of the evaluation point of the expression it comes
  from, immediately before the residual's use, and value blocks never move statements across an evaluation point.
  So each spilled statement runs exactly when, and as many times as, its expression did: a later condition only when
  the earlier ones failed, a loop condition before every iteration, a guard only at its leaf, the right operand of
  `&&`/`||` only when needed.
- *Left to right.* `spillOperands` appends `P₁, $t₁, P₂, $t₂, …, Pₘ` in operand order, and each `(Pᵢ, rᵢ)` evaluates
  `aᵢ` in order by induction; an operand left in place is either pure (no effect, a value no later operand can change)
  or after the last needy one (evaluated in its original position).

Every rewrite is a sequence of hidden `let`s, `if`s and `break`s carrying the original spans, so a trap reports the
same line.

```
print(1 + match Quests.parse(s) { Ok(n) => n, Err(_) => 0 });
// the services object and the literal 1 are pure and stay in place
let $r = Quests.parse(s); print(1 + match $r { Ok(n) => n, Err(_) => 0 });

new Box(f(), match Quests.parse(s) { Ok(n) => n, Err(_) => 0 })
// 'new Box; dup' is pushed after the spilled statements
let $1 = f(); let $2 = Quests.parse(s); ... new Box($1, match $2 { ... }) ...

if x > 0 { a() } else if 1 + match Q.parse(s) { Ok(n) => n, Err(_) => 0 } > 2 { b() }
if x > 0 { a() } else { let $1 = Q.parse(s); let $2 = match $1 { ... }; if 1 + $2 > 2 { b() } }

while n < match Q.parse(s) { Ok(v) => v, Err(_) => 0 } { n += 1; }      // n is a 'var'
loop { let $1 = n; let $2 = Q.parse(s); let $3 = match $2 { ... }; if !($1 < $3) { break; } n += 1; }

match o { Hit { damage, .. } if damage > match Q.parse(s) { ... } => A, _ => B }
// the guard block stays at its leaf: { let $1 = Q.parse(s); let $2 = match $1 { ... }; damage > $2 }
```

`SpillingTest` (14) has one case per evaluation point, observing through side effects that each spilled call runs
exactly as often as the original.

This replaces M3's position rule (E0249) and the binder's `stackEmpty` flag, and lifts `docs/design/03-05-emitter.md`
3.5's loop caveat.

### 7.6 Module and global variables

A module variable of a struct or sum type, and a global variable of a struct type (8.3), is **one cell per scalar**,
using M2/M3's cell classes (`I32Cell` for `int` scalars, `F32Cell`, `StringCell` for `string` fields, `ReferenceCell`
for every other reference slot, sum type reference slots included since they hold `null` when unused). A read of
`player.position.x` is one cell read, as for a scalar variable. Each cell is its own linkage entry, named by the
variable and the scalar's path (`player$position$x`). A global variable's cells are created by `defineVariable` and
named by its path and the scalar's path (`character.position$x`). Cells remain the identity of storage
(`docs/design/05-02-generated-code-and-vm-state.md` 5.2); M7 matches them through the recorded layouts (7.1), by field
and variant names, not by slot.

### 7.7 Match compilation

`match` and `if let` compile to a **decision tree** (`docs/design/04-data-layout.md` 4.4), built by Maranget's algorithm
("Compiling pattern matching to good decision trees", 2008) over the same matrix as 4.6, choosing at each step the
leftmost column whose first row has a constructor. The scrutinee is first stored into hidden scalar locals, except the
scalars that read a `let` local, a parameter, `self` or a hidden local, which are read directly (a guard could
otherwise change a `var` scrutinee through a block).

Tests by type:

| Column type          | Test                                                                                 |
|----------------------|--------------------------------------------------------------------------------------|
| sum type tag         | `tableswitch` over 0..*n*−1                                                          |
| `i32` literals       | `tableswitch` or `lookupswitch`, chosen by javac's cost heuristic                     |
| `i32` ranges         | comparisons at the interval bounds, by binary search                                  |
| `bool`               | `ifeq`                                                                                |
| `f32` literal        | `fcmpl` + `ifne`; for `0.0` and `-0.0`, `Floats.identical(FF)Z`; `f32.nan` is `x != x` (`fload x; fload x; fcmpl; ifne`) |
| `f32` range          | `fcmpg`/`fcmpl` chosen so that NaN fails                                              |
| `string` literals    | up to two: `String.equals` chain; more: `String.hashCode` `lookupswitch`, then `String.equals` per bucket |
| `string` range       | `String.compareTo` at each bound                                                      |
| `null`               | `ifnull` / `ifnonnull`                                                                |
| Java class           | `instanceof`, then `checkcast` into the binding                                       |
| Java enum constant   | `getstatic` + `if_acmpne`, in arm order                                               |

Type tests are binary nodes (Java classes overlap, interfaces cross): in the *yes* branch, rows whose class is a
supertype of the tested one lose their test, and rows whose class is provably disjoint from it are dropped; in the
*no* branch, rows whose class is a subtype are dropped; all others keep their own test. Two declared types are
**provably disjoint** when both are classes (not interfaces) and neither is a subclass of the other, or when one is a
final class (records and enums included) that does not implement the other, an interface. Interfaces are otherwise
never disjoint. The class tests of a column follow the cells of 4.6: on each path, once the earlier tests leave a
single uncovered cell, it is taken without a test.

Arm bodies are emitted **once each**, at a label; each leaf stores the arm's bindings (the same locals on every path
to the arm, so stack maps agree) and jumps there. Alternatives are separate rows leading to the same arm. A guard is a
leaf that evaluates the guard and on `false` continues with the tree of the remaining rows. A guard is emitted once:
when several leaves reach it, each stores its index in a hidden local before jumping to it, and a `tableswitch` on that
index after it leads each to its own remaining tree. Tree size (tests duplicated across paths) counts against 4.6's
budget (E0276).

A test over a complete set (a sum type, `bool`, a fully listed enum, or the cells of a class column as 4.6 defines them,
a non-abstract sealed class's own cell included) has no default path: the last case is taken without testing, so there
is no trap and no dead code. Since a declared class is loaded once per engine, no Java enum constant or permitted
subclass can appear at run time that the compiler did not see, and the JVM enforces `permits`. There is no
`MatchException`, no `invokedynamic` and no `SwitchBootstraps`.

```
match o { Hit { damage, critical: true } => A, Hit { .. } => B, Heal(n) => C, Miss | Taunt(_) => D }

    iload o$tag
    tableswitch 0: Lhit, 1: Lheal, 2: Ld, default: Ld        // tag 3 (Taunt) is the default
Lhit:  iload o$int1; ifeq Lb; iload o$int0; istore damage; goto La
Lheal: iload o$int0; istore n; goto Lc
La: ...A...  goto Lend      Lb: ...B...  goto Lend      Lc: ...C...  goto Lend      Ld: ...D...
Lend:
```

### 7.8 Mapped Java calls as values

A mapped call's normal path and handler write the `Result`'s scalars into hidden locals (the destination of the
lowering), then join; the M3 handler sequence is kept:

```
let r = Quests.parse(text);           // Result<i32, GameException>: tag, int0, ref0:GameException

    aload text
Ls: invokestatic Quests.parse(Ljava/lang/String;)I
Le: istore r$int0; aconst_null; astore r$ref0; iconst_0; istore r$tag; goto Lj
Lh: dup; ldc #Quests$parse; swap; invokevirtual ExceptionMapping.matches(Ljava/lang/Exception;)Z; ifeq Lt
    checkcast GameException; astore r$ref0; iconst_0; istore r$int0; iconst_1; istore r$tag; goto Lj
Lt: invokestatic JavaBoundary.trap(Ljava/lang/Exception;)Ljava/lang/Exception; athrow
Lj:
    exception table: [Ls, Le) -> Lh, java/lang/Exception
```

The mapped range covers the invoke instruction only, as in M3. A non-null result is checked (`checkReturned`) on the
normal path before its stores. When `T` is a record type (8.2), the accessor calls that take the result apart come
after `Le`, each a Java call with its own unmapped handler: an exception from an accessor traps, it never becomes an
`Err`. `if let Ok(x) = call` is this, then a tag test; the JIT removes the stores the test makes dead. When no
pattern tests or binds the error, the handler stores `null` in its slot instead of converting the exception, so a
`string` error's message is read only for a pattern that reads it, as in M3 (13.3). M3's special emission of a
`Result` arm (`ControlFlowEmitter.emitResultArm`) is replaced by this one path.

### 7.9 Vectors

Component-wise operations, `dot`, `cross`, `lengthSquared`, `length` (with `DeterministicMath.sqrt`), `distance`,
`lerp`, `conjugate`, `q * r`, `rotate` and `fromAxisAngle` (with `DeterministicMath.sin` and `cos`) are expanded
inline by the lowering, following 6.2. `normalized` (a branch) calls the support methods `VectorMath.normalized2`,
`normalized3` and `normalized4`, which take the registers first and return the first component, like a script
function. `slerp` (branches and four math calls) is lowered from its definition in 6.2: the dot product, the sign
flip and the choice of path become `if` values, the linear path calls `normalized4`, and the other calls
`DeterministicMath.acos` and `sin` inline; a support method would take the registers and nine `float`s, more than
the seven parameters the build allows a method (plan amendment 24). The text form lowers to an interpolation.

### 7.10 Method names and stack traces

Functions keep their names. A method `m` of type `T` is the static method `T$m`; an operator is `T$operator$name$k` with
`name` one of `add`, `subtract`, `multiply`, `divide`, `remainder`, `negate`, `less`, and `k` its index among the type's
operator definitions (two `*` definitions of `vec`-like types can have the same scalarised descriptor). A host bridge
(8.3) is `f$host`. Script names never contain `$`, so no collision is possible. `ScriptStacks` shows them as `T.m`,
`T.operator *` and `f`.

### 7.11 Size estimates

`ModuleSizeCheck` weighs each lowered node by its scalars (a struct copy of *n* scalars counts *n* nodes), each by a
bound of what it emits measured on real classes. The code that scalar expansion multiplies is weighed exactly: local
loads and stores (4 bytes), literals (1 or 3), arithmetic, prefix operators, conversions and the eager `&` of a compound
equality (3), comparisons (11, their jumps counted short), cell reads (9) and writes (6), register reads (12) and writes
(9), calls (5) and block values (nothing besides their parts), as the stores and operands whose parents emit nothing per
operand (`docs/design/03-05-emitter.md` 3.5). Every other node counts 16 bytes, with an allowance of 16 more per
register transfer and per record component (8.2) weighed that way; decision trees (7.7) count their tests, switches (the
emitter's own `tableswitch` or `lookupswitch`), range bounds, leaves, bindings and jumps, and a materialised call its
handler and stores (7.8). Jumps count short; a method fits if its code does with short jumps within 32,767 bytes, or
with every jump long (the rest of the code, which alone holds jumps, grown by eight thirds) within 65,535. The constant
pool counts the registers entry (once), one cell entry per scalar of a module variable, and the members of record
crossings. Bridge methods `f$host` (8.3) count as methods of the module class, weighed like functions: 16 bytes per
accessor call, register read and record component beyond their nodes, one exception-table entry per Java call, and their
constant-pool members. A method whose locals would exceed 65,535 slots is E0209. A global variable's bridge unit (8.3)
is bounded by the 127-scalar limit and needs no check. `ModuleSizeCheckTest` and `CompilerLimitsTest` check the weights
against real classes.

## 8. Record mapping at the Java boundary

### 8.1 Declaring

```java
Engine.builder()
    .declareStruct(Stats.class)                 // struct type 'Stats', fields = components
    .declareStruct(SpawnPoint.class, "Spawn")   // under another script name
    .mapRecord(Position.class, "vec3")          // Position(float x, float y, float z) is a vec3
    .declareClass(Hero.class)                   // whose methods take and return Position and Stats
```

- `declareStruct(Class<? extends Record>)` and `declareStruct(Class<? extends Record>, String)` make the record an
  **engine struct type**: a definition at a one-segment path like a declared class (M3), visible to every module and
  snippet of the engine's VMs, never redefined. The record is that struct's **primary record**.
- `mapRecord(Class<? extends Record>, String structName)` maps another record to an existing struct: a built-in vector
  type, `quat`, or a struct declared with `declareStruct`. Its components must match the struct's fields exactly in
  name, order and type. Several records may map to one struct; this is how a host uses its own vector class, or two
  libraries' ones. The first record mapped to a built-in type is its primary record.

Each is checked at `build()`, with `IllegalArgumentException` naming the record and the reason: the class must pass
M3's `declareClass` checks (public, exported to the script loader's module, not forbidden, no binary-name collision),
be a record class, have no type parameters, name each component as a script can name a field (an identifier of ASCII
letters, digits and `_` that is not a keyword; so no `$`, which would also let two scalars of a global share a linkage
name: `b$c` and the field `c` of `b`), and have components of these types only: `int` (`i32`), `float` (`f32`),
`boolean` (`bool`), `String` (`string`, or `string?` when nullable by M3's nullness rules), a declared class or Java
enum (`T` or `T?` by those rules), or a record declared or mapped as a struct (`S`, or `Option<S>` when nullable, 8.2).
No containment cycle (1.7), at most 127 scalars, 32 levels. A record class is declared once: as a class, a struct, or
a mapping.

### 8.2 Crossing in generated code

Java members of declared classes and host functions cross structs **in generated code**, by copy, as instances of the
record type the Java signature names: a Java signature type that is a record declared or mapped as a struct is
classified as such, before M3's rules for declared, seen-as-declared and opaque classes, so a struct record is never
seen as a Java class type in scripts (not even as its declared sealed supertype):

- **Script to Java** (an argument, a Java field write, a host function argument): `new R(...)` with the scalars,
  through the canonical constructor, nested records first. This is **the one place a struct allocates**: one record
  per struct and nested struct, per crossing. The constructor is Java code (a compact constructor may validate): its
  exception traps with `java exception`.
- **Java to script** (a result, a Java field read, a host function result): the accessors are called, one per
  component, recursively, and the scalars go into locals. No allocation by the script. Every reference that Java hands
  over in a non-null position is checked with M3's `checkReturned` before it is used: the record itself (a result, a
  field read) and each non-null `String`, declared-class and **record** component after its accessor, at every depth.
  So a `null` nested record is the `java returned null` trap (10.3), never a `NullPointerException` from the next
  accessor.

**Nullable records.** Nullability is taken from the Java side as in M3 (annotations, `nullMarked()`, unannotated means
nullable). A record type in a position that may be `null` is `Option<S>` in scripts: from Java, `null` is `None` and a
record is `Some` of its struct; to Java, `None` is `null` and `Some(s)` a new record, and at a Java argument or field
write of that kind a plain `S` is accepted as well (the boundary conversion `S` to `Some(S)`, as M3 widens `i32` to
`long` there). A record component that may be `null` is a struct field of type `Option<S>`. In a position declared
non-null, a `null` record is a broken contract and traps with `java returned null`. Host functions keep M2's rule that
their types are non-null (`docs/language/11-scopes-snippets-and-modules.md` 11.1), so their records are `S`.

Every constructor and accessor call is a Java call with M3's handler (M3 design 7.5): a trap reports the line of the
script call. Overload resolution treats a record parameter as its struct type: two overloads taking two records
mapped to `vec3` are ambiguous (E0244). A field of a struct read from Java is not a place (E0263). The host avoids the
allocation by offering methods with primitive parameters (brief; `docs/language/10-java-integration.md` 10.9).

```
hero.moveTo(target);                   // Hero.moveTo(Position), Position mapped to vec3, non-null
    aload hero; new Position; dup; fload target$x; fload target$y; fload target$z
    invokespecial Position.<init>(FFF)V        // covered by its handler
    invokevirtual Hero.moveTo(LPosition;)V     // covered by its handler
let p = hero.position();
    aload hero; invokevirtual Hero.position()LPosition; dup; invokestatic JavaBoundary.checkReturned
    astore $0; aload $0; invokevirtual Position.x()F; fstore p$x; ...y...; ...z...
```

**Host functions.** A host function's call-site type is its implementation's Java type as it is, records included
(`spawnPoint()LPosition;`, `(LPosition;F)V`): generated code builds argument records before the `invokedynamic` and
takes the result record apart after it, as for a Java method. M2/M3's adapter `HostCallAdapter` turns an exception into
a trap as before, and its `null` check, which M3 applies to `string` and declared-class results, is extended to record
results (`java returned null`); the components are then checked by generated code as above. No VM-specific state is
involved, so an engine-level host function's single `ConstantCallSite` serves every VM on every thread, and
`HostCallShapes.ensureLinked` pre-links the shape erased as M3 erases declared classes (records to `Object`). A host
function's signature records its record classes, so two host functions may use two `vec3` records; redefining one with
another record class is another signature (`docs/design/05-09-redefinition.md` 5.9). On an engine builder, as for
declared classes, a host function may use the records declared or mapped before it; its signature is mapped at
`build()`, against the struct types of the engine built.

### 8.3 Crossing at the host entry

The host reaches script values through exported functions (`vm.function`, `vm.call`), snippets and global variables.
These cross structs through generated code too, under one discipline, that of 7.4: **read everything, then
construct; call every accessor, then write.** No host code (a record's constructor or accessor) runs between two
register reads or between two cell writes of one value.

**Primary records.** Several records may map to one struct (8.1), so the host-facing forms need one record class per
struct: its **primary record**, the record of `declareStruct`, or for a built-in vector type or `quat` the first
record mapped to it by `mapRecord` in builder call order. `mapRecord`'s Javadoc and `docs/design/05-05-calls.md` 5.5
say so, and that a host whose interfaces use another mapped record must map that one first.

**Exported functions.**

- **Bridges.** An exported function whose parameter and result types are M3's host types or struct types with a
  primary record, at least one of them a struct, gets a public static **bridge method** `f$host` in its module class,
  with the primary records in place of the structs' scalars. It calls every accessor of every record argument
  (recursively; each a Java call with M3's handler, `checkReturned` on non-null reference components), then calls
  `f`, then reads all the result's registers into locals, then constructs the result record. The VM-owned host call
  site of the exported function (`docs/design/05-05-calls.md` 5.5) targets `f$host` instead of `f`, so `vm.function`
  and `vm.call` bind to it as they bind to a function today, and M2/M3's entry checks, pre-linking of the erased
  shape and warm-up apply unchanged; a `null` record argument is rejected with M3's `NullPointerException` naming the
  argument. An interface method whose record types are not the primary records is rejected by `vm.function` with
  `IllegalArgumentException` naming the parameter and the primary record.
- **Not callable from the host:** an exported function whose signature contains a sum type, `Option`, `Result`, a
  script-declared struct, or a struct without a primary record (a built-in vector type nothing is mapped to). It stays
  callable from scripts, it has no bridge and no host call site, and `vm.function` and `vm.call` throw
  `IllegalArgumentException` naming the function and the type.
- Exported functions without struct types keep their M2 call site, targeting `f` itself.

**Snippets.** A typed snippet whose expected type is `ScriptType.of(R)`, for a record `R` declared or mapped as a
struct, returns an `R`: `$snippet` reads its value's registers, then constructs `R`. The record class is part of the
expected result: `ExpectedResult` gains the case `AsRecord(Type struct, Class<? extends Record> record)`, so it is part
of the `SnippetKey` and of the snippet slot's method type, and `vm.snippet("spawn()", ScriptType.of(Position))` and
`vm.snippet("spawn()", ScriptType.of(OtherVec))` are two cache entries returning two classes. An untyped snippet
(`vm.evaluate`) whose value is a struct with a primary record returns that record. A snippet whose value is any other
struct or sum type is E0279 (`a value of type 'Outcome' cannot be returned to the host`).

**Global variables of struct types.** A host defines one with `vm.defineVariable(path, ScriptType.of(R), initial)` or
`vm.defineReadOnlyVariable(...)`, for a record `R` declared or mapped as a struct; sum types, `Option`, `Result` and
structs without a record stay `IllegalArgumentException`. The state lives in the VM: one cell per scalar (7.6), which
scripts read and write like a module variable's (a field is a place unless the variable is read-only, 1.4).

- **Bridge unit.** `defineVariable` compiles, on the VM's thread, a small generated unit for the definition, named
  `script.$global` followed by a counter, in its own `ScriptClassLoader`, audited by the sandbox audit like every unit,
  whose linkage table holds the definition's cells. It has two static methods: `get$host()R`, which reads every cell
  into locals and then constructs `R` (nested records first), and `set$host(R)V`, which calls every accessor
  (recursively, with `checkReturned` on non-null reference components) into locals and then writes every cell. The
  `GlobalEntry` holds the unit, through two `MethodHandleProxies` instances of internal interfaces with the fixed shapes
  `()Object` and `(Object)V`; nothing else references it.
- **`GlobalVariable`.** `get()` returns a new `R` from `get$host`; `set(Object)` requires an `R` (`NullPointerException`
  for `null`, `IllegalArgumentException` for another class, as for other types) and calls `set$host`. `getInt()`,
  `setFloat(float)` and the other typed accessors throw `IllegalStateException`, as for a variable of another type.
  `type()` is `ScriptType.of(R)`. An exception thrown by `R`'s constructor or an accessor (only unchecked exceptions:
  a record's canonical constructor and accessors cannot declare checked ones) propagates to the host unchanged; from
  `set`, no cell has been written. `defineVariable` sets the initial value through `set$host`, so an invalid initial
  value leaves no definition behind. No script code runs in a bridge, so script stacks leave its frames out: a
  `java returned null` trap from `set` or `defineVariable` has no script frame and names no module at fault (`""`).
  If an accessor of `R` retires the definition while `set` reads the record (by redefining the variable), `set`
  throws `IllegalStateException` once the accessors return, as `defineVariable` does (amendment 33).
- **Read-only.** `defineReadOnlyVariable` is the same with scripts unable to assign the variable or any of its fields
  (E0240); the host's `set` works as for any read-only variable.
- **Redefinition** (`docs/design/05-09-redefinition.md` 5.9). The signature is the variable's `ScriptType`, which names
  the record class, and its read-only flag. Redefining with the same signature keeps the definition, its cells, its
  bridge unit and its handles, and sets the new initial value through `set$host`. A different signature, a record
  mapped to the same struct included, follows 5.9's table: `IllegalStateException` if an installed module depends on
  the definition, else retirement.
  A record's accessors are host code, and may themselves define the same path while `set$host` writes the value:
  the definition they make stays, whole, and the outer `defineVariable` then throws `IllegalStateException` and
  installs nothing (plan amendment 33). A module that reads the variable depends on its path once, as for any
  global, and links to each scalar's cell it uses (7.6).
- **Unloading.** Retiring the definition drops the `GlobalEntry`'s reference to the bridge unit, and handles of a
  retired definition refuse every use (M2), so the unit's loader becomes unreachable and unloads, as a snippet unit
  does (`docs/design/05-10-snippets.md` 5.10). It also unloads with its VM.
- **Pre-linking and warm-up.** The host calls the bridges through the two fixed-shape interfaces, whatever `R` is,
  so the proxy classes and the `asType` adaptation to `()Object` and `(Object)V` are the same for every record.
  `RuntimeWarmUp` defines a struct global of `WarmUpTarget`'s record and calls `get` and `set` once, so no
  `LambdaForm` is spun when a host first uses a struct global, at any depth. The bridges run no script code, so they
  need no host entry; their only trap is `java returned null`, when `set` meets a `null` component the struct
  declares non-null (plan amendment 32).

`ScriptType.of(R)` with a declared or mapped record names that struct type, seen through `R` (resolved at the engine,
like a class token). It is accepted by typed snippets, `defineVariable` and `defineReadOnlyVariable`, and rejected by
`defineConstant`. Its nullable form, `ScriptType.of(R).nullable()`, would mean `Option<S>`, which the host cannot
receive: a token belongs to no engine, so it is rejected where the engine resolves it (a typed snippet, a variable
definition), with `IllegalArgumentException` naming the record.

### 8.4 The sandbox

A struct record is a declared class for everything M3 checks at the class level (export check, binary-name collisions,
loader visibility, `StackMapHierarchy`, initialisation at `build()`), but its only members visible to generated code
are its canonical constructor and its accessors: no other method or field of the record is visible to scripts, and
the engine-aware audit (M3 9.2) accepts exactly those member references. It is not a class type in scripts: `new
Position(...)` and `Position p` patterns are E0229 (unknown type), and `Position` names nothing unless declared under
that name as a struct. For pattern matching, a struct record that a sealed class or interface permits counts as
a permitted subclass that is not declared (4.6): the column keeps the sealed type's own cell, and the witness is that
type (`Shape _`), never `Position _`, which a script cannot write.

## 9. VM, modules and snippets

- **Script types belong to their module.** A struct or enum declared in a module is visible in that module only (until
  M6's exports). Its identity is the module and its name. Two modules may declare different `Point` types; neither
  sees the other's.
- **Engine struct types** (`declareStruct`) are engine definitions: immutable, shared by the engine's VMs, reachable
  from snapshots on any thread, never redefined. A VM cannot define types.
- **Snippets** cannot declare types (E0110); they use engine and built-in types, and return structs to the host as
  8.3 says.
- **Global variables** may also have a struct type with a record (8.3), stored in per-scalar cells of the VM; host
  functions take and return engine struct types and vectors through records (8.2).
- **Background compilation** is unchanged: layouts are computed per compilation from declaration order, so the same
  source gives the same bytes; engine struct types are immutable inputs of the snapshot.

## 10. Runtime

### 10.1 Support classes

New in the runtime support package: `ReturnRegisters` (7.4), `VectorMath` (7.9), `Floats.identical(FF)Z` (the identity
rule on two `float`s, kept in a helper so that `Float` stays off the allowlist, as M1 did for `isFinite`),
`Numbers.parseI32` and `parseF32` (3.6, registers-first, returning the tag). `VmServices` is unchanged;
`docs/design/05-02-generated-code-and-vm-state.md` 5.2's note that registers live in the services object is replaced by
their own linkage entry, so a unit that prints does not need registers and the reverse.

### 10.2 Allowlist additions (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4)

| Member                                                    | Why                                         | Milestone |
|-----------------------------------------------------------|---------------------------------------------|-----------|
| `ReturnRegisters` accessors (7.4)                         | struct and sum type returns                 | M4        |
| `VectorMath.normalized2/3/4`                              | `normalized()`, which branches              | M4        |
| `Floats.identical(FF)Z`                                   | `f32` literal patterns `0.0`, `-0.0`        | M4        |
| `Numbers.parseI32`, `parseF32`                            | `i32.parse`, `f32.parse`                    | M4        |
| `String.indexOf(Ljava/lang/String;)I`                     | `s.indexOf(t)`; allocates nothing           | M4        |

`String.hashCode` is already listed for M4. No audit rule changes: generated code still has no array instructions
and no fields; record members are checked by the engine-aware audit (8.4). New adversarial class files (14) check
that a record's non-accessor method and a `ReturnRegisters` member outside the list are rejected.

### 10.3 Traps

**No new trap kind.** A `match` cannot fail (exhaustive, no default path, 7.7); `normalized` of a zero vector, parsing
and searching return values; a record constructor's exception is `java exception` and a `null` record in a non-null
position `java returned null`. Division in an operator traps as division does. The bridges of global variables
(8.3) cover no call with a handler: an exception of a record's code propagates to the host unchanged, and only a
`null` non-null component traps, with `java returned null`.

### 10.4 Warm-up

`RuntimeWarmUp`'s module adds: a struct-returning function and method (every register kind), an operator, a sum type
`match` (`tableswitch`), `i32` (`lookupswitch` and ranges), `string` (hash switch), `f32` (identity rule and NaN), Java
type and enum patterns, a mapped call materialised as a `Result` on both paths, each `VectorMath` method on both
branches, `slerp` on its four paths, `i32.parse`/`f32.parse` success and failure, `indexOf`, a struct module
variable, record crossings in both directions (a Java method, a nullable result as `Option`, a host function) through
a small record nested in `WarmUpTarget` (declared through the internal engine as in M3), and a bridge called through
`vm.function` and `vm.call`, a struct-typed snippet, and `get` and `set` of a struct global variable (8.3).
`WarmUpCoverageTest` extends to these paths, each first called deep in a recursion: no class is initialised and no
`LambdaForm` is spun afterwards. Since every crossing is generated code, an M2/M3 entry over an erased shape, or one of
the two fixed-shape proxies of struct globals warmed up here, no other method-handle combinator needs pre-linking.

## 11. Diagnostics

New codes (each with script tests and an entry in `docs/DIAGNOSTICS.md`):

| Code  | Message                                                                                                  |
|-------|----------------------------------------------------------------------------------------------------------|
| E0110 | `types can only be declared at the top level of a module` (in a block, a function, a snippet; as E0106 for functions) |
| E0111 | `expected a pattern, found '%s'`                                                                         |
| E0112 | `a method must take 'self' as its first parameter` (a `fn` in a struct or enum body)                     |
| E0113 | `'self' can only be the first parameter of a method or a parameter of an operator`                       |
| E0114 | `'%s' needs at least one %s` (a field of a struct, a variant of an enum)                                 |
| E0257 | `'%s' contains itself through %s; a struct or sum type cannot contain itself`                            |
| E0258 | `'%s' has too many values: %d, the limit is 127`; `'%s' has too many variants: %d, the limit is 256`      |
| E0259 | `'%s' nests types too deeply: %d levels, the limit is 32`                                                |
| E0260 | `'%s' needs a value for '%s'` (construction)                                                             |
| E0261 | `field '%s' is given twice`                                                                              |
| E0262 | `the type of '%s' cannot be inferred here; store it in a typed variable first`                         |
| E0263 | `cannot assign to a field of '%s', a struct read from Java; assign the whole value`                      |
| E0264 | `operator '%s' of '%s' needs a parameter of type '%s'`                                                   |
| E0265 | `operator '%s' takes %s`                                                                                 |
| E0266 | `operator '<' must return 'bool'`                                                                        |
| E0267 | `'%s' is ambiguous: both '%s' and '%s' define it`                                                        |
| E0268 | `'toString' must take only 'self' and return 'string'`                                                  |
| E0269 | `this 'match' does not cover every value: missing case '%s'`                                             |
| E0270 | `the alternatives of this pattern bind different names or types: %s`                                     |
| E0271 | `'%s' is bound twice in this pattern`                                                                    |
| E0272 | `this range matches no value`                                                                            |
| E0273 | `'%s' has %d fields, but the pattern gives %d`                                                           |
| E0274 | `the pattern of '%s' does not mention '%s'; add it or '..'`                                              |
| E0275 | `a value of type '%s' is never a '%s'`                                                                   |
| E0276 | `this pattern match is too complex to check; split it`; `the pattern matches of this module are too complex to check in total; split them` |
| E0277 | `'%s' takes %s, found %d` (`one type argument`, `two type arguments`, `no type arguments`)              |
| E0278 | `variant '%s' has %s; write '%s'`; `'%s' is a struct; write '%s { ... }'`                                     |
| E0279 | `a value of type '%s' cannot be returned to the host`                                                    |
| E0280 | `'()' can only be a type argument`                                                                       |
| E0281 | `'%s' depends on itself through %s` (a cycle of constants and field defaults, 1.8)                        |
| W0004 | `unreachable pattern`                                                                                    |
| W0005 | `'%s' binds a new name here; it does not compare with the constant '%s'`; `'%s' binds a new name here; to test the type, write '%s _'` |
| W0006 | `'%s' holds a Result that is never read; its error is ignored` (3.3)                                       |

Changed: E0247 (general refutability, 4.5), E0248 (discarding, wherever it happens, 3.3), E0206 (also for arm and branch
values of statements and for constructions used as statements, 3.3), E0211 (`match` arms too), E0256 (generalised to
every `()` position: `'Ok' holds no value here, so it cannot bind 'x'; write 'Ok(_)' or 'Ok()'`, 3.7), E0240 (fields of
read-only struct globals), every message naming the type of no value (`'()'` instead of `'unit'`: E0205, E0208, 3.7),
E0234 (counts slots after scalarisation; message `function 'wide' needs 256 parameter slots, the limit is 255`), E0237
(no longer for `vec2`, `vec3`, `vec4`, `quat`, `Option`, `Result`, `Some`, `None`, `Ok`, `Err`). Reused: E0202
(undefined operators), E0204, E0205 and E0232 (no text form), E0210 (pattern types, M3's wording), E0214 (duplicates,
locals named like types), E0216 (fields of `let`, `self`), E0226 (defaults), E0229, E0230, E0231, E0244, E0253.
**Retired:** E0246 and E0249, moved to "Retired codes". The messages above are final for the plan; the script tests pin
them.

## 12. Public API summary

`Engine.Builder.declareStruct(Class<? extends Record>)`, `declareStruct(Class<? extends Record>, String)`,
`mapRecord(Class<? extends Record>, String)` (its Javadoc states the primary-record rule, 8.3); `ScriptType.of(Class)`
accepting struct records (typed snippets, global variables); `vm.call`, `vm.function` and snippets accepting and
returning records through bridges (8.3); `defineVariable`, `defineReadOnlyVariable` and `GlobalVariable.get`/`set` for
struct types with a record (8.3); host functions and declared classes whose Java signatures use records (8.2). No new
`TrapKind`. Nothing else changes shape.

## 13. The script test suite

### 13.1 Fixtures

New fixture records in `be.imgn.script.testsuite.fixtures`: `Position(float x, float y, float z)` and `Rotation`
(`quat`'s four components), mapped to `vec3` and `quat` by the standard engine; `Stats(int hp, int mana)` declared as
struct `Stats`; `Placement(String label, Position at, @Nullable Hero owner, @Nullable Position target)` declared as
struct `Placement` (nesting, a nullable reference, a nullable record as `Option<vec3>`); `Strict(int value)` whose
compact constructor throws for negative values; a sealed interface `Shape` with declared `Circle` and `Square`, and a
permitted `Triangle` left undeclared in a second setup; a non-abstract sealed class `Token` permitting a declared
`Coin`; methods on `Probe` taking and returning these records, one returning `null` under a non-null type, one
returning a `@Nullable Position`, and a primitive-parameter variant for the benchmark comparison; a `Quests` mapping
whose method returns `null` for a missing quest (M3's `Ok(x)` binding `null`).

New setup forms: `// setup: struct RECORD [as NAME]` and `// setup: record RECORD as STRUCT`, which give the file an
engine of its own; `// setup: function` accepts record types; `// setup: variable NAME: RECORD = (v1, v2, ...)` and
`// setup: readonly NAME: RECORD = (...)` define a struct global variable from its components in order, a nested
record written as a parenthesised list.

### 13.2 Directories

- `structs/`: declaration, construction and its evaluation order, defaults, constants (1.8) including `null` in a
  constant construction and cycles through defaults (E0281), copies, equality, fields and places, methods,
  `toString`, limits, cycles, names (1.1), struct and sum type module variables, struct-returning recursion, and
  struct-returning calls nested as arguments of struct-returning calls.
- `enums/`, `options/`, `results/`: variants, `Some`/`None`/`Ok`/`Err` with expected types in each position of 3.4
  (Java arguments with one and several overloads, `==`, operators, branches), `let _`, E0248 and E0206 in every
  discarding position (arm and branch values, constructions as statements), W0006, the never type in each branch form.
- `unit/`: every case of 3.7: `Ok()`, `Err()`, `Some()` with and without an expected type, `Ok()` against a
  `Result<i32, string>`, `==` on `()`, `Option<()>`, a void call as an argument, names in `()` positions (E0256), the
  `()` spelling in messages, E0280.
- `patterns/`: every row of 4.2, `null` at the top and inside (4.3), alternatives (nested ones expanded lazily),
  guards (order and side effects), bindings (one shadowing a parameter, W0001), misspelled variants, W0005 for
  constants and type names, numeric constants, `vec2(0.0, y)`, one diagnostic per erroneous pattern.
- `match/`: values, statements, exhaustiveness and witnesses per type, unreachable arms, both budgets (a match past
  its own and a module past its total), NaN and zeros, arm bodies and separators, `match` in a head expression.
- `iflet/`: the general form, refutability, the budget on `if let`.
- `operators/`: definitions, resolution, ambiguity, evaluation order of derived comparisons.
- `vectors/`: each operation with exact expected text forms, `quat` printing.
- `strings/` and `conversions/`: `indexOf`, `parse`.
- `syntax/`: `>`-token splitting in types (`>>`, `>=`, `>>=`, `>>>`, `>>>=`), patterns, E0110–E0114.
- `snippets/`: E0110 in a snippet; `match`, struct constructions and `Ok()` inside snippets; typed and untyped
  snippets returning structs, two records mapped to one struct requested from the same text; E0279.
- `java/records/`: every crossing of 8.2 and 8.3, nullable records as `Option`, null and constructor traps (a `null`
  nested record included), ambiguity, host functions with records on an engine shared by two VMs.
- `java/globals/`: struct global variables read, written field by field and whole by scripts; read-only ones (E0240 on
  a field); host `get` and `set` (from a host function too, while a script runs).
- `java/patterns/`: type patterns, `string s`, Java enums (including a constant hidden by narrowing), the worked
  example of 4.6, sealed hierarchies with and without an undeclared permitted class, a non-abstract sealed root, a
  struct record permitted by a sealed interface, `null`.
- `java/results/`: mapped calls as values, both outcomes of one call, spilling in every M3 position, under `new`,
  five-part interpolations and field stores, and in each evaluation point of 7.5 (a later `else if` condition, a
  loop condition, a guard, the right operand of `&&`), `Ok(x)` on a `null` result.

Every new diagnostic has at least one file (`ScriptSuiteCoverageTest`).

### 13.3 Existing scripts that change

No valid M3 script changes its result: 4.3 keeps M3's meaning of names and `_` at the top and inside `Ok`/`Err`, and
the E0210 wording for pattern types is M3's. W0006 cannot touch a valid M3 script, which could not store a `Result`.
These files change (positions `at line:column` follow the parser's convention, just after the previous token):

| File                                                   | Change                                                               |
|--------------------------------------------------------|----------------------------------------------------------------------|
| `java/results/resultNotMatched.script`                 | the three discards (two statements, one parenthesised) stay E0248 with the new message; `let place = ...`, moved into a function (a top-level `let` declares a module variable, which W0006 does not cover), is valid with W0006; `print(...)` is E0205, `.length` E0230, `+ "!"` E0202; passing to `Quests.parse(String)` and returning from `-> string` are E0210; the header comment states the new rule |
| `java/results/constructorResultNotMatched.script`      | `let quests = new Quests(1);`, moved into a function, is valid with W0006; a new discard statement `new Quests(1);` is E0248; header comment |
| `java/results/resultNotMatchedNamesEveryException.script` | the store becomes a discard statement `Quests.parse("1");`, E0248's new message |
| `java/results/nestedResultIfLet.script`                | every position becomes a valid run printing its value (E0249 retired); header comment |
| `java/results/allowedPositions.script`, `allowedPositionsInLoops.script` | still valid; their header comments no longer speak of an empty stack |
| `java/iflet/unsupportedPatterns.script`                | rewritten (E0246 retired), header comment included: `"a"` and `null` become valid cases; `-1`, `1..=5`, `0`, `Direction.NORTH`, `Hero hero`, `Some(text)`, `Hit(a, b)`, `Ok(a, b)`, `Ok(1)`, `Err(Some(text))` and `Ok(text) \| Err(text)` are one E0210 each against `string?`; `Point { .. }` is E0229; `a \| b` is E0270 alone (an erroneous pattern gets no W0004, 4.2); `if let 5 {` is E0102 (`expected '='`) |
| `java/iflet/ifLetSyntaxErrors.script`                  | `if let text {` now starts a struct pattern: E0102 at 4:10 `expected ':', ',' or '}', found '('` replaces the error at 3:12; `if let = maybe` is E0111 at 6:7 `expected a pattern, found '='`; the third line is unchanged |
| `java/results/okErrAreNotExpressions.script`           | `let made = Ok(1);` and `let failed = Err("no");` are E0262; a typed `Ok` stored and matched runs; header comment |
| `java/results/bindingPatternOnResult.script`           | E0210 becomes E0247 (`... this one matches every value of type 'Result<string, GameException>'`); header comment |
| `java/results/okOfVoid.script`                         | E0256's new message: `'Ok' holds no value here, so it cannot bind 'nothing'; write 'Ok(_)' or 'Ok()'` |
| `java/iflet/notNullable.script`                        | E0247's new message on each line, `if let nothing = null` included  |
| `calls/callingAUnitValue.script`                       | `a value of type '()' cannot be called`                              |
| `print/printUnitValue.script`                          | `cannot print a value of type '()'`                                  |
| `strings/unknownStringMember.script`                   | `s.indexOf("b")` is valid now; the line uses `s.lastIndexOf("b")`, which stays E0230 |
| `names/laterTypeName.script`                           | `let v: vec2 = 1;` is E0210                                          |
| `names/laterVariant.script`                            | `print(None)` is E0262                                               |
| `names/laterVariantCall.script`                        | `print(Some(1))` is E0205                                            |
| `lexical/keywordReserved.script`                       | `match speed;` reports E0102 (`expected '{'`)                        |
| `functions/tooManyParameters.script`                   | E0234's new message                                                  |
| `conversions/stringToFloat.script`                     | its comment points to `f32.parse`; the error is unchanged            |
| `syntax/laterOperatorNotYetSupported.script`           | its comment no longer says `?` arrives with `Option` and `Result` (M4 adds no `?` operator); the error is unchanged |

`CheckerTest` (Java) expects `'unit'` in one message and changes with the spelling. Checked and unchanged:
`java/iflet/variantPatternWithoutResult.script` and `java/results/mappingOfOneOverloadNotResult.script` (E0210 keeps
M3's wording), `names/laterNamespace.script` and `laterNamespaceAsValue.script` (`events`).

## 14. Java tests

- `LayoutTest`: layouts and slot sharing of 7.1 (pools, reference classes, `Option`, `Result`, `()`, nesting), the
  limits of 1.7, cycles through `Option`, the recorded layout metadata.
- `UsefulnessTest`: the algorithm of 4.6 on matrices per type (intervals, class specialisation, sealed hierarchies
  abstract and not, open classes and interfaces, the worked example, a struct record in a sealed hierarchy, nullable
  at the top and inside, witnesses), missed-but-never-false warnings for `f32`, `string` and classes, lazy expansion
  of nested alternatives (a 100-field struct of `true | false` stays within budget), and both budgets on adversarial
  matrices, on the decision-tree builder, and on a module of many matches.
- `SpillingTest`: the lowering of 7.5 on bound trees: every needy node on an empty stack, evaluation order observed
  through side effects for each emitter site that pushes before its operands and for each evaluation point (later
  `if` conditions, loop conditions with `continue`, guards, the right operand of `&&`/`||`, branch values), each
  spilled call run exactly as often as the original, and pure operands left in place.
- `MatchBytecodeTest`: the tests of 7.7 appear as specified (`tableswitch` on tags, `lookupswitch`, hash switch, no
  `invokedynamic`), and a complete `match` has no default path.
- `NoAllocationTest`: generated code for struct, sum type, `Option`/`Result`, vector and `match` code contains no `new`,
  `newarray`, `anewarray` or `multianewarray`, and no boxing call; and, measured with
  `com.sun.management.ThreadMXBean.getThreadAllocatedBytes`, 100,000 calls of a warmed-up script function doing vector
  arithmetic, struct returns, sum type matches, `Option` returns and a mapped call on its `Ok` path allocate less than
  1 KiB in total on the calling thread. A record crossing is measured too, and its allocation equals one record per
  crossing.
- `ReturnRegistersTest`: re-entrancy (a struct-returning function whose return expression calls a host function that
  calls back into a struct-returning script function; a bridge whose record accessor calls back into the VM), reference
  registers cleared after a call, after a discarded result and after a `StackOverflowError` that strikes between a
  write and a read (cleared by the host entry), two VMs on two threads calling one engine-level host function that
  returns a record.
- `VectorMathTest`: the bits of every operation of 6.2 on fixed inputs, including zero, infinite and NaN components,
  `slerp` on both branches, and agreement between the inline expansion and the definitions.
- `NumbersTest`: `parse` grammars, bounds, non-ASCII digits, round trips of every text form.
- `RecordMappingTest` (public API): every check of 8.1, each crossing of 8.2 and 8.3, nested and nullable records,
  bridges with primary and other records, `vm.call` and `vm.function` errors for functions with sum types or unmapped
  structs, the primary-record rule, typed snippets (two records mapped to one struct, one snippet text: two cache
  entries, two classes).
- `GlobalStructVariableTest` (public API): `defineVariable` and `defineReadOnlyVariable` with struct types, `get` and
  `set` (typed accessors refused, wrong class, `null`, an accessor or constructor that throws: no cell written),
  redefinition with the same signature (handles, cells and bridge unit kept), with another record (retired, or
  refused when a module depends on it), unloading of a retired definition's bridge unit, and rejection of sum types.
- `SandboxAuditTest`: a record's other members and unlisted `ReturnRegisters` members are rejected.
- `CompilerLimitsTest`: the allowances of 7.11; `ScriptStacksTest`: method, operator and bridge frames (7.10);
  `LocalVariableTableTest`: the entries of 7.2.

## 15. Examples and benchmarks

**Example.** `be.imgn.script.examples.turrets`: turrets of a host `World` track targets: the script keeps an AI state
as a sum type (`Idle`, `Tracking { target: Drone, since: f32 }`, `Cooling(f32)`), turns with `quat.slerp` toward a
target's `vec3` position read from a host record, matches drones by type and state, and parses a configuration line
with `i32.parse`; a transcript test as for the other examples.

**Benchmarks**, recorded in `docs/milestones/04-data-types/benchmarks.md` with time and allocation (`-prof gc`). Each
Java baseline is what a game developer would write in plain Java 25: a `record Vec3(float x, float y, float z)` with
methods returning new records (which the JIT scalarises when it inlines them), `Optional`, sealed interfaces of
records with pattern `switch`, `try`/`catch`. The thresholds compare the script's time to the baseline's on the same
machine and run:

| Benchmark | Script | Java baseline | Threshold |
|-----------|--------|---------------|-----------|
| `VectorBenchmark.loop` | particle integration over `vec3` (add, scale, `normalized`, `length`) | the same loop on `Vec3` records | ≤ 1.10×, 0 B/op; the loop on `float` locals is reported as a reference |
| `VectorBenchmark.callSmall` | a small function returning `vec3` (two `float` registers) | a static method returning a `Vec3` (inlined and scalarised) | ≤ 1.50×, 0 B/op |
| `VectorBenchmark.callLarge` | a function returning `vec3` whose body exceeds the JIT's inlining size | the same body in Java returning a `Vec3`, not inlined (the record escapes) | ≤ 1.10×, 0 B/op (Java's allocation is reported) |
| `WideStructBenchmark` | copy and return of a 24-scalar struct (`f32` and `i32` fields) | a 24-component record returned by a static method | ≤ 1.50×, 0 B/op |
| `ReturnBenchmark.references` | a function returning `Option<Hero>`, and one returning a sum type holding a `Hero` or a `string` (reference registers) | methods returning `Optional<Hero>` and a sealed interface of two records | ≤ 1.50×, 0 B/op |
| `ModuleVariableBenchmark` | `position += velocity` on two `vec3` module variables, `position` read and written each iteration | the same on two `static Vec3` fields (which allocate), and on six `static float` fields | ≤ 1.10× against the `float` fields, 0 B/op |
| `MatchBenchmark.sum` / `.strings` | `match` over a sum type, over `string` literals | `switch` with record patterns over a sealed interface; `switch` on a `String` | ≤ 1.10×, 0 B/op |
| `MatchBenchmark.types` | `match` with type patterns over three declared classes | a `switch` with type patterns over the same classes | ≤ 1.10×, 0 B/op |
| `ResultBenchmark` | a mapped call stored as a `Result` and matched, `Ok` path and `Err` path | `try`/`catch` around the same call | `Ok` ≤ 1.10× and 0 B/op; `Err` ≤ 1.10× (the exception is the host's allocation) |
| `RecordBoundaryBenchmark` | a Java method taking a record mapped to `vec3` | its `float` overload, called from Java | one record per call (24 B/op); the primitive form 0 B/op |
| `BridgeBenchmark` | `vm.function` calling an exported function through `f$host`, taking and returning a `vec3` record | a direct Java call of a method taking and returning a `Vec3` | time ≤ 1.50 × (the same `vm.function` call of a function taking three `float`s and returning one, measured in the same run, + the baseline); exactly one record per call (the result) |

**Noise rule.** Every benchmark runs with JMH in 3 forks of 5 warm-up and 5 measurement iterations of one second. A
time threshold counts as missed only when it is missed with the 99.9% confidence intervals JMH reports taken in the
script's favour: the lower bound of the script's score divided by the upper bound of the baseline's exceeds the
threshold. When either interval is wider than 5% of its score, the pair is run again with 5 forks before judging. "0
B/op" means a normalised allocation rate (`gc.alloc.rate.norm`) below 0.5 B/op. A missed threshold is a finding for
the implementation review, which decides between a fix and a documented exception.

`ModuleVariableBenchmark` misses its threshold: 1.37 against the `static float` fields. The implementation review
(round 1, `reviews.md`) made it a documented exception (benchmarks, "Exceptions"): the cost comes from the cell storage
of module variables introduced in milestone 2, not from structs. Every module variable's scalar is a cell, and cells
share one field, so C2 stores and reloads each component after each store where Java's `static` fields stay in
registers; a `vec3` module variable costs exactly three `f32` module variables. As evidence of that cause, the
benchmark also measures Java on objects of a one-`float` cell class (`javaFloatCells`), which costs the same as the
script (1286.2 ± 14.4 against 1290.5 ± 26.8 ns, a ratio of 0.97; `docs/design/05-02-generated-code-and-vm-state.md`,
5.2); that figure is not a threshold.

## 16. Alternatives considered

- **Returning structs as allocated objects** (a record per return): simplest, but allocates on the paths the brief
  cares most about. **Caller-allocated destinations**: a pooled object per call site is still per-VM state, needs a
  class per layout (generated classes may not have fields), and is no cheaper than registers. **Packing two `float`s
  into a `long` return**: free for `vec2` only, a second convention for one type. **Escape analysis**: forbidden by
  the brief.
- **Inlining struct-returning functions in the compiler** (`docs/design/04-data-layout.md` 4.1's plan): deferred (7.4)
  for stack traces and because the JIT inlines; the benchmark decides whether it is needed.
- **Registers in `VmServices`** (`docs/design/05-02-generated-code-and-vm-state.md` 5.2's plan): a separate linkage
  entry keeps the two independent (10.1).
- **`ReturnRegisters` as a record**, whose final fields HotSpot trusts: Error Prone's `ArrayRecordComponent` check
  flags array components, and the build may not suppress checks; 15 measures the bounds checks instead.
- **Passing the VM's registers to host functions** (a leading `ReturnRegisters` argument of struct-returning host
  calls, adapted by method-handle combinators), or **a per-VM call site** for them: both make engine-level host
  functions correct across VMs, but add combinator chains to pre-link and a second return convention on the Java side;
  taking records apart in generated code needs neither (8.2).
- **Host-side record adapters** for `vm.call`, `vm.function`, globals and snippets (method handles of constructors and
  accessors): `LambdaForm`s spun at the depth of the first call, and host code running between register or cell
  accesses; generated bridges (8.3) avoid both.
- **Struct global variables kept out of M4**, the host keeping such state in its own Java objects: it would move game
  state out of the VM, against the brief, and leave M7 a host codec to save it. Generated `get$host` and `set$host`
  bridges solve it with the discipline of `f$host` (8.3). **One bridge per record class at the engine**, taking the
  cells as arguments, would avoid compiling a unit per definition, but needs up to 127 parameters and a
  per-arity invoker on the host side; definitions are rare, and a per-definition unit has the fixed shapes
  `()Object` and `(Object)V`.
- **One cell object per struct variable** holding arrays: one linkage entry instead of *n*, but a bounds check per
  access and a cell class per layout or boxed indices; per-scalar cells reuse M2's cells.
- **Reference slots shared as `Object`** across classes: fewer slots, but a `checkcast` on every read and stack map
  frames naming `Object` at merges; per-class pools keep exact types (7.1).
- **`T?` as an alias of `Option<T>`**: one concept, but `_` and names would mean "not null" in one spelling and
  "anything" in the other, or M3's `if let` would change meaning (3.1).
- **`null` rules for patterns.** *Names and `_` never match `null`, anywhere*: uniform, but it changes M3's
  `Ok(place)` on a `null` result silently. *Names and `_` always match `null`*: uniform, but M3's `if let hero =
  maybeHero` would always match and become E0247. The chosen rule (4.3) is the one that keeps both M3 forms: test the
  scrutinee, not its contents.
- **A niche representation of `Option<T>` for references** (`null` as `None`, no tag): saves one `int` slot, at the
  cost of a special case in every layout, copy and column rule; not worth it in M4.
- **Covariant `Option` and `Result`**: their layouts differ by reference class, so a conversion would switch on the
  tag; expected types cover the common case (3.4).
- **Nullable records: trap on `null`, or hide the member.** Trapping ignores the Java side's own declaration; hiding
  makes most members of unannotated host classes invisible. `Option<S>` (8.2) follows the annotations as M3 does for
  references.
- **A writable `unit` name** for `Result<unit, E>`: a new predeclared name that existing scripts may use as an
  identifier; `()` takes no name (3.7).
- **Mapping non-record host vector classes** (mutable classes with public fields, JOML style): needs per-class
  conversion code the host would describe; records are self-describing and immutable, and the brief names them.
- **Struct records' own Java methods visible to scripts**: each call would build a record; script methods are free.
- **`SwitchBootstraps` / pattern `invokedynamic`**: forbidden by `docs/design/04-data-layout.md` 4.4 (allocation,
  linkage cost, allowlist); explicit trees are faster and auditable.
- **Backtracking automata** instead of decision trees: no code duplication, but tests repeated at run time; trees
  with arm bodies emitted once keep duplication to tests, bounded by the budget.
- **Constants in patterns by bare name** (Rust's rule): the meaning of a pattern would change when a host defines a
  global later; names always bind, with W0005 for the likely mistake, and the built-in numeric constants are literals.
  **Bare Java enum constants as patterns** (`NORTH`): an M3 `if let NORTH = maybeDirection` would change meaning;
  W0005 covers the mistake.
- **A `MatchException` trap for a value no arm covers**: impossible by construction here (7.7).
- **Structs declared in snippets**: they would need type identity across evaluations of the snippet cache and in the
  global scope; snippets are for expressions.

## 17. Interaction with later milestones

Every milestone below keeps the register rule of 7.4: no combinator, instrumentation or call-site wrapper may run code
that can reach host or script code after a struct-returning target returns and before the caller's register reads;
such work wraps the call from the caller's side, around the call and its reads together.

- **M5** stores struct and sum type values in columns. The layout recorded for M7 and M9 (7.1) is **logical**: per
  field and per variant, with each scalar's kind, not tied to the per-class reference pools of locals. So M5 may give a
  column per scalar of 7.1's layout, or merge reference pools of different classes into `Object` columns read with a
  `checkcast`, without breaking the M7 or M9 metadata; the tag column is a `byte[]` (1.7). `for var` elements alias
  scalars like locals. Its generated per-layout operations use the registers convention for struct results. Struct map
  keys need the identity rule (`docs/language/06-expressions.md` 6.3), not struct `==`, which is IEEE for `f32` fields:
  M5 defines key equality per scalar with it.
- **M6** exports and imports types (identity: module and name, 9), lets cross-module calls pass struct scalars and read
  registers, and gives function values scalarised descriptors (`docs/design/05-12-function-values-events-coroutines.md`
  5.12). A function value adds the `FunctionValue` and the method handle to the invoked type, so function types are
  limited to 253 parameter slots, which M6 checks. An exported function with a bridge then has two VM-owned call sites:
  M4's host call site targeting `f$host` (8.3), and M6's script call site targeting the scalarised `f`; an exported
  function the host cannot call has only the latter. Cross-module call sites are `MutableCallSite`s whose targets are
  the methods themselves, never wrapped (the register rule above). When a module publishes a struct-typed `var` into
  the global scope, it uses the cells and bridges of 8.3.
- **M7** saves struct and sum type variables, module and global, cell by cell and matches them through the recorded
  layouts (7.1): by variant name, not tag, and by field name, not slot, so reordering variants or adding a field keeps
  values. Layouts are deterministic, and unused slots are always neutral (7.1). Hot reload retargets both call sites of
  a bridged exported function, and regenerates a struct global's bridge unit when its record or layout changes.
- **M8** counts the record allocations of 8.2 and 8.3 as allocation points, and charges nothing for registers. Its
  metering is emitted inline in the caller, never as a wrapper on a return path. With M8's own call-depth counter, the
  `StackOverflowError` case of 7.4 disappears, and the host entry's clearing of reference registers stays as a guard.
- **M9** shows scalarised locals, struct module variables and struct globals as values, using the recorded layouts;
  `watch` of a struct path (`player.position`) reads its cells. Per-module timing wraps calls from the caller's side.
- **M10** stores a coroutine's struct locals as scalars in its frame object. A struct result of a call that may
  suspend cannot come back through the registers, since other code runs before the caller resumes: it goes through
  the frame object.

## 18. Changes to the language reference and the design

No new chapter of the language reference. The design gains two subsections, each in a file of its own with an entry in
the index: 3.7 Pattern analysis (`03-07-pattern-analysis.md`) and 5.16 Struct records (`05-16-struct-records.md`);
existing section numbers do not change. When a section's title or milestone tag changes, its entry in the directory's
`README.md` index changes with it.

**Language reference (`docs/language/`):**

- `03-lexical-structure.md`: 3.2 (the M4 predeclared names are supported).
- `04-types.md`: 4.1 (struct, sum type, `Option`, `Result`, vector rows; `()`; `never`), 4.2 (invariant type
  arguments).
- `05-declarations.md`: 5.1 (`let _`), 5.2 (constant expressions of 1.8, `null` in constant constructions, cycles
  through defaults), 5.3 (exported types move to M6; reachability with `match` and `never`), 5.4 (field commas, at least
  one field, defaults, evaluation order, fields of Java types, limits, names), 5.5 (variant forms, unit variants as
  values, variant limit), 5.6 (expected types, `T?` versus `Option`, `()` and every case of 3.7, invariance with
  branches of `Some`), 5.7 (resolution, derived comparisons, ambiguity).
- `06-expressions.md`: 6.3 (struct equality without short-circuit), 6.5 (`indexOf`), 6.6 (`never` replaces the
  placeholder), 6.8 (`parse`), 6.9 and 6.10 (`toString`, vector and `quat` text forms).
- `07-statements.md`: 7 (field places, `match` statements, the statement rule for arm and branch values and
  constructions, discarded `Result`s, W0006).
- `08-pattern-matching.md`: 8 (rewritten: grammar, pattern table, the `null` rule of 4.3, exhaustiveness and its
  precision, the cells of class columns, budgets, `if let` refutability).
- `10-java-integration.md`: 10.7 (restrictions until M4 removed; both outcomes with `match`; discarding; `()`), 10.9
  (record mapping, from section 8, nullable records as `Option`).
- `11-scopes-snippets-and-modules.md`: 11.1 (host functions with records; struct global variables), 11.2 (snippets
  returning structs).
- `14-standard-library.md`: 14.2 (numeric constants as patterns), 14.4 (exact definitions of 6.2, methods, the
  `length()` note).
- `15-runtime-errors.md`: 15 (the `java exception` and `java returned null` rows gain record crossings).
- `16-grammar-summary.md`: 16 and 16.1 (grammar of structs, enums, types, `()`, patterns, `match`).

**Design (`docs/design/`):**

- `01-project-and-build.md`: 1.4 (the M4 benchmark classes and the `turrets` example).
- `02-public-api.md`: 2 (API table: `declareStruct`, `mapRecord`, record crossings at the host entry, struct global
  variables).
- `03-01-pipeline-lexer-and-parser.md`: 3.1 (`>` splitting in types, the pattern grammar, constructions and
  head expressions, the pass order of the checker and the lowering).
- `03-03-binder-and-checker.md`: 3.3 (type declaration pass, expected types, usefulness and budgets).
- `03-04-lowering.md`: 3.4 (lowering rules of 7.5, the spilling algorithm).
- `03-07-pattern-analysis.md` (new): 3.7 (usefulness, budgets, decision trees, class cells).
- `03-05-emitter.md`: 3.5 (JVM mapping of structs and `Result`; the loop caveat lifted; bridges; size estimates).
- `04-data-layout.md`: 4.1 (layouts with per-class reference pools, registers through accessors and their invariant, no
  inlining, the rule for wrappers on return paths of 7.4 and 17), 4.4 (the test table, binary type tests and
  disjointness of 7.7).
- `05-01-engine-and-vm.md`: 5.1 (struct records in the engine; registers and bridge units in the VM).
- `05-02-generated-code-and-vm-state.md`: 5.2 (registers and per-scalar cells as linkage entries; the cost of cells
  with several module variables, `ModuleVariableBenchmark`'s exception).
- `05-03-class-loading.md`: 5.3 (struct records at the class level; one loader per struct-global bridge unit).
- `05-04-compiler-runtime-allowlist.md`: 5.4 (allowlist rows of 10.2).
- `05-05-calls.md`: 5.5 (host functions with records, bridges for `vm.call` and `vm.function`, primary records).
- `05-06-traps.md`: 5.6 (record crossings; the host entry clears reference registers).
- `05-09-redefinition.md`: 5.9 (struct global variables: signature with the record class, bridge units).
- `05-10-snippets.md`: 5.10 (the record class in the expected result and the snippet key; bridge units unload like
  snippet units).
- `05-11-threading-and-snapshots.md`: 5.11 (engine struct types as immutable snapshot inputs; registers per VM).
- `05-14-determinism.md`: 5.14 (bit-exact vector and `quat` operations, 6.2).
- `05-15-declared-java-classes.md`: 5.15 (struct records in the class model).
- `05-16-struct-records.md` (new): 5.16 (declaration and mapping, crossings, bridges, struct global variables).
- `06-testing.md`: 6 (`RegisterDiscipline`, the child-JVM allocation measurement, the warm-up markers, the new test
  directives).

The root `README.md` status line is updated by the final check step of the plan when the milestone completes.
