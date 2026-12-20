# Diagnostics

Every compile error and warning the compiler reports, each under its code and its title, a few words naming the
problem. Codes are stable: a code is never reused for another problem. Titles name the problem; messages are meant for
people and may be reworded. `Diagnostic.codes()` returns the same list, codes, severities and titles, from the jar,
and `ScriptSuiteCoverageTest` checks that it is this page's. Errors are `E` followed by four digits, warnings `W`:
`E00xx` for lexical errors, `E01xx` for syntax errors, `E02xx` for semantic errors, `E03xx` for errors about
modules, the global scope and events. Each code has at least one test in the script test suite
(`script/src/test/scripts/`), and `ScriptSuiteCoverageTest` checks that this page and the suite list every code.

A diagnostic is shown on one line as `source:line:column: error CODE: message` (`Diagnostic.toString()`), or in a
terminal with the source line and carets under the problem (`Diagnostic.render()`, [design 3.6](design/03-06-diagnostics.md)). The diagnostics of a
snippet have the source name `<snippet>`, and lines and columns within its text. Every list of diagnostics the API
returns is in source order.

## Lexical errors

### E0001: unexpected character

`unexpected character '#'`: a character that cannot start any token. Invisible characters are shown by code point,
such as `U+0007`.

```
print(1 # 2);
```

### E0002: unterminated string

`unterminated string literal`: a string literal without its closing quote on the same line. The string ends at the
end of the line, so the next line is read normally.

```
print("never closed);
```

### E0003: unterminated block comment

`unterminated block comment`: a `/*` without a matching `*/`. Block comments do not nest.

### E0004: invalid escape

`invalid escape sequence '\q'`: a backslash followed by a character that is not an escape ([language 3.3](language/03-lexical-structure.md)).

### E0005: invalid unicode escape

`invalid unicode escape '\u{D800}'`: a `\u{...}` escape without digits, with more than six, naming a surrogate or a
value above `10FFFF`, or missing its braces.

### E0007: malformed number

`malformed number literal '1.'`: a number with a stray point (`1.`), an exponent without digits (`1e`, `1e+`), a
prefix without digits (`0x`), misplaced underscores (`1__0`, `1_`, `0x_FF`), an upper-case prefix (`0X1F`), letters
glued to it (`1abc`, `0b102`), or the suffix `i64` after anything but the digits of a decimal integer (`0x10i64`,
`1.5i64`).

### E0008: integer literal too large

`integer literal '2147483649' is too large`: a decimal literal above 2147483648, or a hexadecimal or binary literal
with more than 32 bits.

### E0009: float literal out of range

`float literal '1e39' is out of range`: a float literal that rounds to infinity.

### E0010: string too long

`string is too long for a constant: 70000 bytes, the limit is 65535`: a class file stores a string constant in at most
65535 bytes of modified UTF-8 (one byte for most ASCII characters, two or three for others). This applies to a string
literal, to each piece of text of an interpolated string, and to the value of a `const` built by concatenation or
interpolation, where it is reported at the initialiser and the constant gets no value.

### E0011: unterminated interpolation

`unterminated string interpolation; close it with '}' on the same line`: a line ends inside a `${...}` of a string.
A string, its interpolations included, lies on one line; the rest of the line is skipped.

### E0012: i64 literal out of range

`integer literal '9223372036854775808i64' is out of range for 'i64'`: an `i64` literal above `i64.max`. Its magnitude
9223372036854775808 is valid only right after a `-`, where it denotes `i64.min`.

```
let big = 9223372036854775808i64;
```

## Syntax errors

### E0101: expected expression

`expected an expression, found ')'`: an operand is missing.

```
print(1 + );
```

### E0102: expected token

`expected ';', found identifier 'print'`: a required token is missing. The error is placed just after the previous
token, on the line where the missing token was due. Tokens without fixed text are named in words: `expected an
identifier, found '='`.

### E0103: chained comparison

`comparison operators cannot be chained; use '&&' to combine comparisons`: `a < b < c` or `a == b != c`.

### E0104: integer literal out of range

`integer literal '2147483648' is out of range for 'i32'`: 2147483648 is only valid directly after a `-`
(`-2147483648`).

### E0105: nested too deeply

`code is nested too deeply; the limit is 256 levels`: blocks, `if`, `while` and `for` statements, parentheses, prefix
operators, calls, struct constructions, member accesses, string interpolations and chains of binary operators (each
operator of `1 + 1 + 1` counts as a level) nested more than 256 deep. A call, construction or member access is a level
around all that comes before it: the arguments of `vec3(a, b, c).x` are two levels deeper than the expression, so
`vec3(vec3(…).x, 0.0, 0.0).x` nests two levels per `vec3`. An `else if` chain counts as one level however long it is.
The limit keeps a hostile script from overflowing the compiler's stack; the rest of the top-level statement is skipped,
so the error is reported once.

### E0106: function not at top level

`functions can only be declared at the top level of a module`: `fn` inside a block, or in a snippet. The declaration
is skipped.

### E0107: only variable assignable

`only a variable can be assigned`: the target of `=` or of a compound assignment is not a place: a name, or names
separated by `.` (a global variable such as `character.current.gold`), with elements of arrays and lists
(`grid[y][x]`, `units[i].hp`) along the way. The checker reports it too for a member of a value, such as a string's
or a list's `length`, and for an element or a field of a value that is not held in a variable, such as
`make()[0] = 1` or `make()[0].x += 1`: a call's value is a temporary that nothing keeps.

```
f() = 2;
```

### E0108: only declarations exported

`only declarations of functions, types, constants and variables can be exported`: `export` at the top level of a
module before anything but `fn`, `struct`, `enum`, `const`, `let` or `var` (`let _` declares nothing), such as an
`import`, an `on` handler or a statement, or `export` inside a block or a snippet, where nothing is exported. Only the
`export` is wrong: what follows it is checked as without it. `export global` before such an item is reported and
skipped as a whole.

```
var speed = 1;
export speed = 2;
```

### E0109: ranges chained

`ranges cannot be chained`: `0..1..2`. A range has one start and one end.

### E0110: type not at top level

`types can only be declared at the top level of a module`: `struct` inside a block, a function or a snippet. The
declaration is skipped.

```
fn f() {
    struct Point { x: i32 }
}
```

### E0111: expected pattern

`expected a pattern, found '+'`: a token that cannot start a pattern where one is due, in a `match` arm or after
`if let`. It is reported just after the previous token. A string literal with interpolations is not a pattern
either (`expected a pattern, found interpolated string`), reported on the whole string: a string pattern is a plain
literal.

```
match n {
    + => 1,
    _ => 0,
}
```

### E0112: method without self

`a method must take 'self' as its first parameter`: a `fn` in a struct body is a method, called on a value of the
struct, which it receives as `self`, its first parameter. A function that needs no value is declared at the top level.

```
struct Money {
    cents: i32
    fn zero() -> Money { return Money { cents: 0 }; }
}
```

### E0113: self misplaced

`'self' can only be the first parameter of a method or a parameter of an operator`: `self` is the value a method is
called on, so it is the first parameter of a method, or one of the parameters of an operator definition (only once),
and appears in no other parameter list.

```
fn describe(self) -> string { return "nothing"; }
```

### E0114: type without members

`'Point' needs at least one field`: a struct declares at least one field.

```
struct Point { }
```

The same holds for a sum type and its variants: `'Outcome' needs at least one variant`.

```
enum Outcome { }
```

### E0115: construction in head

`a construction in the head of 'if', 'while', 'match' or 'for' needs parentheses`: in the condition of `if` and
`while`, the scrutinee of `match` and the collection of `for`, a `{` after a name opens the body, so a construction
there is written in parentheses. The parser reports a construction whose first field (`x:` or `x,`) shows it is not
the body, and reads it as if it had them.

```
if position == Point { x: 0.0, y: 0.0 } { print("origin"); }
```

Write `if (position == Point { x: 0.0, y: 0.0 }) { ... }`.

### E0116: literal forms mixed

`a literal cannot mix list elements and map entries`: a literal in `[...]` is a list literal, whose items are values,
or a map literal, whose items are entries `key: value`; its first item decides which. An item of the other form is
reported and left out.

```
let stock = ["sword": 1, 2];
```

### E0117: import after other items

`imports must come before every other item of a module`: every `import` and `from ... import` comes before the
module's declarations and statements, and an import never stands in a block or a snippet, whose scope is the global
scope. A misplaced import at the top level still binds its names, so that their uses report nothing more.

```
let x = 1;
import combat;
```

### E0118: handler not at top level

`event handlers can only be declared at the top level of a module`: a declared handler `on path(...) { ... }` stands
at the top level of a module, where installation registers it
([design 9.2 of milestone 6](milestones/06-modules-functions-events/design.md)), never in a block, a function's body
or a snippet. The misplaced handler is skipped up to its closing brace.

```
fn setup() {
    on tick(dt) { }
}
```

## Semantic errors

### E0201: unknown name

`unknown name 'x'`: a name defined nowhere: not a local, a top-level name of the module, a global definition of the VM
nor a predeclared name. For a path such as `characters.current.MOD`, the first name is reported. A global definition
that the engine limits to other modules (`Engine.Builder.restrictDeclaration`) is defined nowhere to this one.

### E0202: binary operator type mismatch

`operator '+' cannot be applied to 'i32' and 'f32'`: a binary operator used on operand types it does not accept. There
are no implicit conversions. On Java references, only `==` and `!=` apply: between two declared class types of which one
is assignable to the other (identity), between `string?` and `string` or `string?` (content), and between a nullable
value and `null`. So `hero == counter`, `aria == "Aria"`, `==` on opaque values and `name == null` for a `name` that
cannot be null are this error ([language 6.3](language/06-expressions.md)). On a struct or an enum, `==` and `!=`
compare two values of one type, and the other operators apply only as the operands' types define them (operator
definitions): `money * money` without a definition of `*` for two `Money` values is this error. Two collections of one
type compare with `==` and `!=` element by element, as do structs and sum types holding them, but only when every
element type has `==`: `[a] == [b]` on opaque Java values, `[1] == [1.0]`, a `List<i32>` compared with an `Array<i32>`,
and `list < other` are this error. A function value and a `Subscription` have no `==`, so neither have the collections,
structs and sum types holding one (`[s] == [s]`). A compound assignment `a op= b` is also this error when the operator's
result does not have `a`'s type. So is a range pattern whose bounds have different types, or are not `i32`, `i64`, `f32`
or `string`: `operator '..' cannot be applied to 'i32' and 'f32'` (`'..='` for an inclusive range).

### E0203: unary operator type mismatch

`operator '!' cannot be applied to 'i32'`: a prefix operator used on an operand type it does not accept.

### E0204: argument count

`'add' expects 2 arguments but got 1`: a call passes one argument per parameter, for `print` (one argument) as
for the module's functions, the host functions of the global scope, and the Java methods and constructors that have
one form of that name (`'new Hero' expects 1 argument but got 0`), and the variants of sum types
with positional fields (`'Shape.Rectangle' expects 2 arguments but got 1`).

### E0205: unprintable type

`cannot print a value of type '()'`: `print` takes an `i32`, `i64`, `f32`, `bool` or `string`; `()` is the type of no
value, such as the result of a call of `print` or of a function without a result. A Java object, a `string?` and `null`
have no text form either (`cannot print a value of type 'Hero?'`), nor have `Option` and `Result` values. A struct or a
sum type has a text form only when it declares `fn toString(self) -> string`, which `print` calls. A collection has a
text form when each of its element types has one, `string?` included (a `null` element is written `null`): a
`List<Option<i32>>`, a map whose keys are a struct without `toString`, and an `Array<Hero>` are this error, and so is a
struct holding a collection that declares no `toString`. A function value and a `Subscription` have no text form.

```
print(print(1));
```

### E0206: unused expression

`expression result is unused`: a value that is thrown away is not a call (`new` included), a block, an `if` or a
`match`. That holds for an expression statement, such as `1 + 2;`; the trailing expression of a block used as a
statement, such as the body of a function without a result or of an `if` statement (`if ready { 1 }`); the body of an
arm of a `match` or of a branch of an `if` used as a statement; and such a trailing expression in a snippet that must
produce no value. A construction is a value, not a call: `Some(x);`, `Outcome.Heal(5);` and `Point { x, y };` are
reported. To evaluate a value and discard it on purpose, write `let _ = value;`.

```
match ready { true => 1 + 2, false => 0 }
```

### E0207: function not called

`'print' is a function and must be called`: a function that is not a value used as one: a built-in one such as
`print`, a host function (named by its path, `'dice.roll' is a function and must be called`), or a method of a
declared Java class (`'Counter.startingAt'` for a static one) or of a struct (`money.dollars`). A function the module
declares is a value of its function type (`let f = tick;`, `handlers.add(onDeath)`), and so are a constant of
function type and a function another module published (`let f = spawnWave;`). A host function stays no value even
after a module replaced it with the host's permission. A `Subscription`'s `cancel` is a method, called as
`s.cancel()`: `let stop = s.cancel;` is this error. The message ends with a hint, `; to use it as a value, wrap it in a
lambda`: `fn(x: f32) => math.sqrt(x)` is a value that calls the function.

### E0208: not callable

`a value of type 'i32' cannot be called`: a call of something that is not a function, such as a field of a Java
object (`counter.value()`), or the result of a call without a value (`a value of type '()' cannot be called`).

```
print(1)(2);
```

### E0209: module too large

`module is too large to compile: this statement generates too much code`: a statement or a function whose code cannot
fit in one JVM method (64 KiB; the reason then names the function), a function whose locals need more than 65,535 JVM
local slots (`module is too large to compile: function 'f' needs more than 65535 local slots`: each scalar of a struct
local takes a slot of its own), a module with too many distinct constants for one class file, or one whose distinct
string constants take more than 8 MiB. Large modules are otherwise split across several methods. A snippet compiles to
one method, estimated like a function's: one too large for it gets `module is too large to compile: the snippet
generates too much code` at its start, and one whose locals need more than 65,535 slots `module is too large to compile:
the snippet needs more than 65535 local slots`. The estimate is an upper bound, close to the real code: for
collection code at most about 1.4 times it, so a function holds about 30 to 50 KiB of real code, such as 295 `for var`
loops, or 229 repetitions of a pair of statements that index several collections each
([language 9.8](language/09-collections.md)); split such a function into smaller ones. Tested from Java
(`CompilerLimitsTest`), since its script would be megabytes. *(M8)* An engine built with metering adds the meter's
checks to the functions that need them, every loop and every heavy branch, and counts them, its locals and its constants in the estimate, so a
function within a few percent of the limit can compile unmetered and get `E0209` from a metered engine only;
`ModuleSizeCheckTest` checks the metered estimate against the real code of every function of the script suite.

### E0210: type mismatch

`expected a value of type 'f32', found 'i32'`: a value of the wrong type where one type is required: an
initialiser with a type annotation, an assigned value, a condition (`bool`). There are no implicit conversions: the
value's type must be the required type or assignable to it ([language 4.4](language/04-types.md)), so a `Hero?` or `null` is not a `Hero`,
and an `Entity` is not a `Hero`.
A value stored in a Java field must have a type whose Java class the field's type accepts, and is `null` or a
nullable value only for a nullable field ([language 10.6](language/10-java-integration.md)). A Java parameter or field of type `short`, `byte` or
`char` takes an argument form or a Java value of a type it accepts: `expected a value of type 'short', found 'i32'`.
An `Ok` or `Err` pattern of `if let` matches a `Result` only, so on any other value, a nullable one included, it
is `expected a value of type 'Result<_, _>', found 'Hero?'`. Conversely a name or `_` pattern tests for `null`, so on a
`Result` it is `expected a value of type 'T?', found 'Result<i32, string>'`: match it with `Ok` or `Err`.

```
let speed: f32 = 2;
```

### E0211: branch types differ

`'if' branches have different types: 'i32' and 'string'`: the branches of an `if` used as a value must all have the
same type, or types assignable to the widest of them (`string` and `string?` give `string?`; `string` and `null` have
no common type). The arms of a `match` used as a value follow the same rule: `'match' arms have different types:
'string' and 'i32'`. A branch or arm that cannot complete normally, of type `never`, is ignored.

### E0212: if without else

`'if' used as a value needs an 'else' branch`: without one, the `if` would have no value when no condition holds.

### E0213: no value

`this expression produces no value`: a value is needed, but the expression is a call of a function without a return
type or of a Java method without a result (`void`), or a block without a trailing expression.

```
let x = print("hi");
```

### E0214: already defined

`'x' is already defined in this scope`: a name declared twice in the same block, or by two top-level declarations of a
module (types, functions, constants and module variables share one namespace), or two members of a struct with the
same name (its fields and methods share one namespace). The same goes for two variants of a sum type, two fields of
one variant, a method named like a variant of its sum type, and two definitions of one operator with the same
parameter types (`'operator +' is already defined in this scope`). An inner block may shadow a name, but not the
name of a type of the module or of a struct type the engine declares: no local, parameter, function, constant or
module variable may be named like one.

### E0215: built in name redefined

`'math' is a built-in name and cannot be redefined`: the predeclared names (built-in types, functions, namespaces
and variants) cannot be declared by a script. A variant of a sum type cannot be named `Some`, `None`, `Ok` or `Err`
either.

### E0216: not assignable

`cannot assign to 'x' because it is a 'let' variable`: only `var` variables, global variables that are not
read-only, writable fields of declared Java classes and the fields of a struct held in a `var` can be assigned. The
message says what the name is: a `let` variable, a parameter, a loop variable, a constant (a script's, a global one,
or a built-in one such as `math.pi`), a function, a struct, a declared Java class, or a method of one; for a `final`
Java field, it says so, naming the field with the type of its receiver: `cannot assign to 'Counter.LIMIT' because it
is final`. The variable an `if let` pattern binds is immutable, and is named as a `let` variable. In a lambda's body,
a local the lambda captures is immutable too: `cannot assign to 'count' because it is captured by value`, and so
for a changing method (`cannot change 'xs' ...`) or a `for var` over it.

A field of a struct, at any depth, is assigned only when the struct is held in a `var` local or a module `var`; the
message names the whole place and its variable: `cannot assign to 'p.x' because 'p' is a 'let' variable`, or `...
because 'body' is a parameter`; `self`, in a method, is a parameter. A struct constant is a value, not a variable:
`cannot assign to 'origin.x' because it is not a variable`.

An element of an array or a list, or a value of a map, at any depth, follows the same rule, and so do a method that
changes its collection in place and a `for var` loop: all change the collection, and the message says so, naming the
variable at the root of the place: `cannot change 'values' because it is a 'let' variable`, for `values[0] = 3`, for
`values.add(3)` and for `for var v in values`.

```
struct Point { x: i32, y: i32 }
let p = Point { x: 0, y: 0 };
p.x = 1;
```

### E0217: not in loop

`'break' can only be used inside a loop`: `break` or `continue` outside any `while` or `for`.

### E0218: jump leaves value

`'break' cannot leave a block that is used as a value`: `break` or `continue` inside a block or `if` used as a value,
targeting a loop outside it: `let v = { break; 1 };`. The value being computed would be abandoned half-way. A loop
written inside the block may use them.

### E0219: return outside function

`'return' can only be used inside a function`: `return` in top-level code or in a snippet, which are not functions.

### E0220: return without value

`function 'score' returns a value of type 'i32', so 'return' needs one`: `return;` in a function with a return type.

### E0221: return with value

`function 'show' does not return a value, so 'return' cannot have one`: `return value;` in a function without a
return type.

### E0222: missing return

`function 'score' must return a value of type 'i32' on every path`: the end of the body of a function with a
return type can be reached. Reachability follows Java's rules: an `if` without `else` may skip its block, a `for`
loop may run no iteration, and only a `while true` loop without a reachable `break` never ends.

### E0223: trailing expression instead of return

`use 'return' to return a value from a function`: the body of a function with a return type ends with an expression
without `;`, which does not return it, a call of a `Result` included. Write `return x * 2;`.

### E0225: used before declaration

`'limit' is used before its declaration`: top-level code (top-level statements and the initialisers of top-level
constants and module variables) may use a top-level constant or module variable only after its declaration, so a
module variable's initialiser cannot read the variable itself. Functions may use every top-level constant and module
variable, wherever it is declared; a call from top-level code is checked by E0239.

### E0226: not constant

`the initialiser of constant 'limit' is not a constant expression`: a `const` is initialised with literals, other
constants, and operators applied to them; not with variables or calls. Constructions of structs from constant
expressions, and fields of struct constants, are constant too; methods, and `==` between two structs, are not. A field
of a struct constant is a constant expression on its own when its type is a struct, `i32`, `i64`, `f32`, `bool` or
`string`; a field of another type (`string?`, a Java class) is constant only as a value copied into a construction.

The default of a struct's field is a constant expression too, or `null` for a nullable field: `the default of field
'Spawn.count' is not a constant expression`. It may use every constant of the module, wherever it is declared.

A constant of function type holds a function the module declares (`const pick: fn(i32) -> i32 = square;`), another
constant of function type, or a struct constant whose function fields are such; any other initialiser of function
type is not constant, such as a call returning a function or a variable of function type.

The empty collection literal `[]` is a constant expression; a list literal with elements is not, nor is
`List.filled(n, v)` or `Array.filled(n, v)`, and the message says so: `the initialiser of constant 'SOME' is not a
constant expression: collection literals with elements are not constant`.

```
fn initialCount() -> i32 { return 3; }
struct Spawn { count: i32 = initialCount() }
```

### E0227: range outside for

`a range can only be used in a 'for' loop`: `..` and `..=` make the range of a `for` loop and nothing else; a range
is not a value.

```
let r = 0..10;
```

### E0228: not iterable

`cannot iterate over a value of type 'string'`: a `for` loop iterates an `i32` range, an array, a list or a map; a
string, a struct or any other value has nothing to iterate.

### E0229: unknown type

`unknown type 'float'`: a type annotation names no type. The types that can be written are `i32`, `i64`, `f32`, `bool`,
`string`, `vec2`, `vec3`, `vec4`, `quat`, `Option<T>`, `Result<T, E>`, the structs and sum types of the module, and the
struct types and Java classes the engine declares, by their script names; a type of the module hides an engine type of
the same name. A struct or class the engine limits to other modules (`Engine.Builder.restrictDeclaration`) is no type
of this one. `new` names a Java class: `new Monstr()` is this error, and so is `new Position(...)` for a record the
engine maps to a struct, which is no class to scripts. Patterns name types too: a type pattern names a declared class
or `string`, so `Point p` for a struct or `Position p` for a mapped record is this error, as are `Point { .. }` and
`Monstr.NORTH` when no such struct or type exists.

### E0230: member not found

`'f32' has no member 'length'`: the type, the namespace, or the type of the value before the `.` has no member of
that name. For a global namespace, the message names its path: `'character.current' has no member 'level'`. The
members of milestone 1 are `i32.min`, `i32.max`, the constants of `f32` (`f32.nan`, `f32.infinity`, `f32.max`,
`f32.min`, `f32.minPositive`, `f32.epsilon`), `isNaN()` and `isFinite()` on `f32` values, `length` and the string
methods (`substring`, `contains`, `startsWith`, `endsWith`, `trim`) on `string` values, and the functions and
constants of `math` ([language 14.3](language/14-standard-library.md)). Milestone 2 adds the functions of `random`: `nextI32`, `nextF32` and
`range` ([language 14.5](language/14-standard-library.md)); scripts cannot seed the generator, so `random.seed(1)` is this error.
For a declared Java class, the member is looked up among the visible members of the class and its declared
supertypes ([language 10.3](language/10-java-integration.md)): `'Monster' has no member 'create'`. A member that only an undeclared class declares
(`toString` or `getClass` of `Object`, a method of an undeclared superclass), a member the declaration hides or does not
expose (on an engine that shows only exposed members, every member the declaration does not expose, [language
10.1](language/10-java-integration.md)), and a member with a type scripts cannot use are not visible. A static method of
a superclass is not a member of its subclasses: call it through the class that declares it. An opaque value has no
members at all (`'<opaque java.util.List>' has no member 'size'`). Assigning a member that the class does not have is
this error too.

Milestone 4 adds the fields of structs, read with `p.x` and named in constructions: `'Point' has no member 'z'`.
The members of a sum type are its variants, named through it (`'Outcome' has no member 'Crit'`), and its methods; a
value of a sum type has no fields to read: `outcome.damage` is `'Outcome' has no member 'damage'`.

Milestone 5 adds the members of collections ([language 9.3](language/09-collections.md)): `length` and `get` on all
three, `toList` on arrays, `toArray`, `add`, `insert`, `removeAt`, `swapRemove`, `removeLast` and `clear` on lists, and
`contains`, `remove` and `clear` on maps; an array has none of the methods that change a length (`'Array<i32>' has no
member 'add'`), and a map has no `add` (`m[k] = v` inserts). Milestone 6 adds the members that take a function
([language 9.3](language/09-collections.md)): `indexWhere`, `find`, `any`, `sort`, `sortDescending`, `sortBy` and
`sortByDescending` on arrays and lists, and `removeWhere` on lists only, since it changes the length: `'Array<i32>' has
no member 'removeWhere'`. Maps have none of them. An event's members are `raise` and `subscribe` ([design 9.3 and 9.4
of milestone 6](milestones/06-modules-functions-events/design.md)): `'events.tick' has no member 'fire'`. A
`Subscription`'s one member is `cancel()`: `'Subscription' has no member 'pause'`.

### E0231: not a value

`'i32' is a type, not a value`: a type or a namespace used where a value is expected, or assigned. A global namespace
is named by its path: `'character.current' is a namespace, not a value`. A declared Java class is not a value either:
`'Monster' is a class, not a value`. Nor is a struct of the module: `'Point' is a struct, not a value`, a sum type:
`'Outcome' is an enum, not a value`, nor one of their methods named through them: `'Money.dollars' is a method, not a
value` (a method is called on a value: `money.dollars()`). Nor is a module an import binds: `'combat' is a module, not a
value` (its exports are reached through it: `combat.lastHit`). Nor is anything under `events`: `'events' is a
namespace, not a value`, `'events.tick' is an event, not a value` (an event is raised: `events.tick.raise(0.5)`),
and `'events.tick.raise' is a method, not a value` (`subscribe` too).

### E0232: invalid conversion

`cannot convert 'bool' to 'i32'`: `i32(...)`, `i64(...)` and `f32(...)` convert between numbers, and `string(...)`
converts an `i32`, `i64`, `f32` or `bool` to its text form, a struct with a `toString` method to the text it returns,
and a collection whose element types have a text form to its text form (`[1, 2]`, `["a": 1]`, see E0205); converting
a value to its own type does nothing. No other conversion exists: parsing a number from text arrives with `Option`.
An interpolated part is converted the same way, so `"${name}"` with a `name` of type `string?` reports
`cannot convert 'string?' to 'string'` at the part.

### E0233: constant division by zero

`division by zero in a constant expression`: a `const` initialiser divides an `i32` or an `i64` by zero, which has no
value; at run time, the same division would trap. The right operand of `false && ...` or `true || ...` is not
evaluated, so it may divide by zero.

### E0234: too many parameter slots

`function 'wide' needs 256 parameter slots, the limit is 255`: the JVM's limit on a method's parameters. A parameter
takes one slot per value of its type: one for `i32` or a Java class, two for `i64`, and one per value a struct holds,
two for each `i64` among them.

What another module or the host calls has a lower limit, which the message names: `function 'wide' needs 252 parameter
slots, the limit is 251 for an exported function`, since the host calls an exported function, a published one included,
through a host entry whose handlers take four slots of a call with a result, and five of one returning an `i64`, whose
result takes two: `function 'wide' needs 251 parameter slots, the limit is 250 for an exported function returning an
i64`; and `function 'Pair.wide' needs 254 parameter slots, the limit is 253 for a method of an exported type`, since an
importer calls a method through a call site that passes the method handle too. A function value is limited the same way,
by E0258.

### E0235: constants too large

`constant expressions are too large in total; the limit is 1048576 bytes`: folding constants may build and compare at
most 1 MiB of strings in one compilation, so that a script cannot make the compiler use unbounded memory or time. The
error is reported once, at the constant whose folding exceeded the budget; that constant and later ones that need
string work get no value, without further errors.

### E0236: too many errors

`too many errors; stopping after 100`: the script has more than 100 errors. The compiler keeps the first 100 in report
order, reports this error at the place of the 101st, and drops the rest, so a broken or hostile script cannot make the
error list grow without bound. The stages report in their own order (the lexer, the parser, then the checker's passes)
and the list is sorted by position afterwards, so the errors kept are not always the first ones in the source, and
this error appears where its place sorts. Fix the errors shown and compile again.

### E0238: no matching form

`no form of 'math.min' accepts ('i32', 'f32')`: a function with an `i32` and an `f32` form (`math.abs`, `min`, `max`,
`clamp`, `sign`, `random.range`) was called with arguments that match neither. Arguments are never converted
implicitly: write `math.min(f32(n), 2.0)`.

The same error reports a call of an overloaded Java method or constructor (several visible candidates, none or
several of them of the call's arity) that no candidate accepts: `no form of 'pick' accepts ('i32')`, or `no form of
'new Monster' accepts ('bool')` for a constructor. A candidate accepts the call when each argument is assignable to
its parameter, `null` and a nullable value only to a nullable parameter. A name with one candidate of the call's
arity reports each argument instead (E0204, E0210).

```
let overloads = new Overloads();
overloads.pick(1);
```

### E0239: used before initialisation

`'score' is used before its initialiser runs (through the call of 'total')`: top-level code calls a function that
uses (reads or assigns) a module variable, directly or through the functions it calls, before the variable's
declaration has run. A variable's own initialiser runs before its declaration. The check is conservative: a call on a
path that never runs still counts. Declare the variable before the call. Each call is reported once per variable, in
declaration order. Taking a function as a value counts as calling it, since the value may be called at any time:
`let f = total;` in top-level code before `var score = 3;` is reported `(through the call of 'total')` too.
The check sees code only: on a restore or a reload, a function value or a subscription the saved state holds may still
reach a new variable before its initialiser runs, and the use fails the restore or the reload at run time with an
`IllegalStateException` naming the variable and the initialiser running (`the initialiser of 'm.n2' used 'm.fresh'
before its initialiser ran`) ([language 2](language/02-source-files-and-modules.md), [design
5.13.9](design/05-13-serialization-and-hot-reload.md)).

### E0240: read only assigned

`cannot assign to 'character.current.level' because it is read-only`: the host defined this global variable as
read-only (`Vm.defineReadOnlyVariable`), so scripts can read it but not assign it; the host sets it.
A variable another module exports is read-only in the modules that import it, which can read it but never assign it,
change its collection or its fields, or iterate it with `for var`: `cannot assign to 'combat.lastHit' because it
belongs to module 'combat'`; only its own module changes it, which its exported functions may do. The same holds for
a variable another module published with `export global var`, in modules and snippets: `cannot assign to 'waveNumber'
because it belongs to module 'waves'`.
The fields of a read-only global variable of a struct type are read-only too, at any depth (`cannot assign to
'character.position.x' because it is read-only`): the variable can only change as a whole, through the host.
A field of a declared Java class is read-only too when writing it could break the host's types: its generic type
mentions a type variable of its class or a parameterized type (`cannot assign to 'Escapes.item' because it is
read-only`), unless the declaration allows erased parameters, or its type is a class that scripts cannot access.

```
character.current.level += 1;
character.position.x = 0.0;
```

### E0241: snippet result type mismatch

`the snippet must produce a value of type 'bool' but produces 'i32'`: the host asked for a snippet of a type
(`Vm.snippet` with an interface returning `boolean`, or `Engine.compileSnippet` with `ScriptType.BOOL`), and the
snippet's trailing expression has another type. There are no implicit conversions. Reported at the trailing
expression.

```
roll("1d20") + character.current.MOD
```

### E0242: snippet without value

`the snippet must produce a value of type 'bool' but produces no value`: the host asked for a snippet of a type, and
the snippet has no trailing expression, or one without a value, such as a call of `print`. Reported at an empty span
at the end of the snippet's last token (after its last `;`, for example), since nothing is missing anywhere else.

```
let roll = roll("1d20");
```

### E0243: nullable receiver

`'Hero?' may be null; check it with 'if let' before using its members`: a method or field used on a value of a
nullable type (`Hero?`, `string?`). Reported at the receiver. Check the value first, or give it a non-null type.

```
let hero: Hero? = new Hero("Aria");
print(hero.name());
```

### E0244: ambiguous call

`call of 'meet' is ambiguous: both 'meet(Entity)' and 'meet(Named)' apply`: several overloads of a Java method or
constructor accept the arguments, and none is more specific than all the others. As in Java, an overload is more
specific than another when each of its Java parameter types is a subtype of the other's, so a `Hero`, which is both
an `Entity` and a `Named`, chooses neither `meet(Entity)` nor `meet(Named)`. The message names two of them, in the
order of their Java descriptors, with the simple names of their Java parameter types. Give the argument the type of
the overload you mean, such as a variable of type `Named`.

```
let overloads = new Overloads();
overloads.meet(new Hero("Aria"));
```

### E0245: java primitive value

`a Java 'double' is not a script type; convert it with 'f32.fromDouble'`: a Java method or field gives a `double`,
`short`, `byte` or `char`, which scripts can only use where it is converted at once: as the argument of a result form
(`f32.fromDouble(stats.ratio())`), directly as an argument of a Java call or the value of a Java field assignment whose
type accepts it (`numbers.ratio = JavaNumbers.quotient(1, 2);`, also when Java would widen it without loss, as a
`short` to an `int` parameter), or as a statement whose value is discarded. The message names the conversion forms of
the Java type. A compound assignment of such a field (`numbers.ratio *= 2.0;`) is reported too, since its operator
applies to the field's value: assign the converted value instead (`numbers.ratio = f32.fromDouble(numbers.ratio) *
2.0;`). A Java `long` is an `i64`, never reported here.

```
let ratio = stats.ratio();
```

### E0247: if let always matches

`'if let' needs a pattern that can fail; this one matches every value of type 'Hero'`: an `if let` whose pattern
matches every value of the scrutinee's type always takes its branch, so it says nothing that a `let` would not. A
name or `_` matches every value that is not `null` at the top of a pattern, so it can fail only on a nullable value
(`Hero?`, `string?`), whose binding then has the non-null type; on a `Result`, whatever its origin, it matches both
outcomes. A struct pattern whose fields all match everything, such as `Point { .. }`, cannot fail either. Use the
value directly, or a `let`; on the literal `null`, the type is `null`, whose one value every name matches.

```
let hero = new Hero("Aria");
if let named = hero { print(named.name()); }
```

### E0248: result discarded

`the result of 'parse' is discarded; it can fail with BadInputException or QuietException`: the value of a call that is
a `Result` is thrown away, where the statement rule applies (E0206): an expression statement, the trailing expression of
a block used as a statement, or the body of an arm or branch of a `match` or `if` used as a statement. The call may be
of a Java method or constructor that maps exceptions to results, whose mapped exception types the message names, or of
a script function or method that returns a `Result`, whose error type it names in quotes (`the result of 'load' is
discarded; it can fail with 'string'`). An error is an expected failure, which the script must handle. A call whose
value only contains a `Result`, such as a struct with a `Result` field, is not reported.

```
Quests.parse(text);
```

Match the result (`if let Ok(number) = Quests.parse(text) { ... }`), store it and read it later, or, to ignore the
error on purpose, write `let _ = Quests.parse(text);`.

### E0250: argument form misplaced

`'i32.toShort' can only be used directly as an argument of a Java call or the value of a Java field assignment`: an
argument form (`i32.toShort`, `i32.toByte`, `i32.toChar`) gives a Java `short`, `byte` or `char`, which is not a
script type: only a Java parameter or field can take it. Pass it directly to the Java method or store it directly in
the Java field.

```
let small = i32.toShort(5);
```

### E0251: not constructible

`'Named' cannot be constructed: it is an interface`: `new` names a declared class that has no visible constructor (on an
engine that shows only exposed members, one whose declaration does not expose `new`), an abstract class or interface, or
a type that is not a Java class (`new string()`: `it is not a Java class`). An unknown name is E0229.

`new` on a struct of the module says how to build it: `'Point' cannot be constructed: it is a struct; write 'Point {
... }'`. A construction `Name { ... }` whose name is a type but not a struct is this error too: `it is not a struct`,
or, for a declared Java class, `it is a Java class; write 'new Hero(...)'`.

```
let named = new Named();
```

### E0252: wrong member kind

`'startingAt' is a static member; use it through the class 'Counter'`: a static method or field used through a
value, or an instance method or field used through the class name (`'value' is an instance member; use it through a
value of type 'Counter'`).

```
let counter = new Counter(1);
counter.startingAt(2);
```

### E0253: not nullable type

`only Java class types and 'string' can be nullable`: `?` after a type makes it nullable, and only Java values can
be `null`: a Java class the engine declares (`Monster?`) or `string` (`string?`). `i32?`, `f32?` and `bool?` are
errors wherever a type is written.

```
let count: i32? = 1;
```

### E0254: null type not inferred

`the type of 'null' cannot be inferred; write the variable's type`: a variable without a type annotation takes its
initialiser's type, and `null` alone does not say which nullable type is meant. The same holds for a snippet with no
stated type (`vm.evaluate`) whose value is `null` alone, whose message ends `state the snippet's result type`: evaluate
it with a stated result type instead.

```
let target = null;      // write: let target: Monster? = null;
```

### E0255: result form misused

`'f32.fromDouble' is a result form and needs a Java call or field read of type 'double' as its argument`: a result form
(`f32.fromDouble`, `i32.fromShort`, `i32.fromByte`, `i32.fromChar`) converts the value of a Java method or field of the
Java type it names, and its argument must be that call or field read itself, not a script value nor any other
expression.

```
let ratio = 1.5;
print(f32.fromDouble(ratio));
```

### E0256: no value to bind

`'Ok' holds no value here, so it cannot bind 'x'; write 'Ok(_)' or 'Ok()'`: the field of `Ok`, `Err` or `Some` has
the type `()` (a `Result<(), E>`, an `Option<()>`, or a mapped method without a result, `void` in Java), which holds
no value for a name to bind. Match it with `_`, or with nothing between the parentheses.

```
if let Ok(nothing) = quests.launch(1) { }
```

### E0257: type contains itself

`'Node' contains itself through 'next' (Node); a struct or sum type cannot contain itself`: a struct holds its
fields by value, so a struct that contains itself, directly or through a chain of fields, would have infinite size.
Each cycle is reported once, on the struct declared first among those of the cycle, with the path from it back to
itself: `'Room' contains itself through 'exit' (Door), then 'room' (Room)`. A struct that contains such a struct is
not reported again. An `Option` or a `Result` holds its value by value too: `'Node' contains itself through 'next'
(Option<Node>)`.
A sum type holds the fields of its variants by value too, and its steps name the variant: `'Tree' contains itself
through 'Node.1' (Tree)` for a positional field, `'Shape' contains itself through 'Group.inner' (Shape)` for a named
one. An array or a list holds its elements in a storage, not by value, and may be empty, so a cycle through one is
not an error: `struct Node { value: i32, children: List<Node> }` is valid, while a struct holding an `Option` of
itself next to such a list still contains itself.

```
struct Node { value: i32, next: Node }
```

### E0258: type too large

`'Wide' has too many values: 128, the limit is 127`: a struct holds at most 127 values, counting the values of the
structs it contains (a `Segment` of two `Point`s of two `f32` holds four). A sum type holds its tag and the slots its
variants share ([design 7.1 of milestone 4](milestones/04-data-types/design.md)), and has at most 256 variants:
`'Big' has too many variants: 257, the limit is 256`. An `Option` or a `Result` written or inferred in code is measured
the same way, as a sum type of its two variants: `'Option<Wide>' has too many values: 128, the limit is 127` for a
`Wide` of 127 values, written `Option<Wide>` or formed by `Some(wide)`.

A function type takes at most 253 parameter slots, one per value of its parameters, since a call through a function
value passes the method handle and the value too: `'fn(Block, Block, Block, Quad, Quad, Quad, vec4, vec4, vec4, i32,
i32)' has too many parameter slots: 254, the limit is 253`, for a function type written so, a lambda, or a function
used as a value; a function that needs more can still be called by its name. A struct or enum whose fields hold
such a function type, at any depth, is reported at its name, the values of a recursive type counted in full: `struct
Node { ..., combine: Option<fn(Node, Node)> }` with `Node` of 127 values gives `'Node' has too many parameter slots: 254,
the limit is 253`.

### E0259: type nested too deeply

`'Level1' nests types too deeply: 33 levels, the limit is 32`: a struct of scalar fields is one level deep, and a
struct holding another struct is one level deeper than it, and so is an `Option` or a `Result` around a type, wherever
it is written: `'Option<Level32>' nests types too deeply: 33 levels, the limit is 32`. Types nest at most 32 levels
deep. An array or a list is one level deeper than its element type (`List<Level32>` is 33 levels deep), except
that a struct or sum type that holds the collection's holder in turn, met again through the collection as recursive
data, counts no level there: in `struct Node { value: i32, children: List<Node> }`, `Node` is two levels deep.

### E0260: missing field value

`'Point' needs a value for 'y'`: a construction gives a value to every field that has no default. The first field
missing, in declaration order, is reported.

```
struct Point { x: i32, y: i32 }
let p = Point { x: 0 };
```

### E0261: field given twice

`field 'x' is given twice`: a construction, or a struct or named-variant pattern, gives each field at most once.

```
struct Point { x: i32, y: i32 }
let p = Point { x: 0, y: 0, x: 1 };
```

### E0262: type not inferred

`the type of 'None' cannot be inferred here; store it in a typed variable first`: `None` says nothing of the type of
the value it lacks, nor `Ok(...)` and `Err(...)` of the type of the other side of their `Result`, so they take their
type from the position they stand in: the written type of a variable or constant, a parameter, a field, a function's
return type, the parameter of a Java method or constructor when all its overloads with that many arguments agree on
it, the place assigned, the other operand of `==` or `!=`, the other branches of an `if`, or the field of an
enclosing `Some`, `Ok` or `Err`. Where no type is expected, or the type expected is not an `Option` (for `None`) or a
`Result` (for `Ok` and `Err`), their type cannot be inferred; the operands of other operators, such as `+`, and the
argument of `print` expect none. `Some(v)` takes its type from `v` when no `Option` is expected, except `Some(null)`,
since `null` says nothing of its type either.

A list or map literal takes its type from the same positions, and from the argument of `add` and `insert`, the element
or map value assigned, and the elements, keys and values of an enclosing literal; where no collection type is expected,
a list literal takes its element type from its first element that needs no expected type and is neither `never` nor
`null`, and a map literal its key type and its value type from its first such key and its first such value. The empty
literals `[]` and `[:]`, and a literal with no such element, key or value, have no type to take: `the type of '[]'
cannot be inferred here`. `List.filled(n, v)` and `Array.filled(n, v)` take their type from the same positions, and
otherwise from `v`, so `List.filled(3, None)` and `List.filled(3, null)` are this error too.

```
let nothing = None;
let total = 1 + None;
```

### E0263: field of java struct assigned

`cannot assign to a field of 'vec3', a struct read from Java; assign the whole value`: a struct read from a Java
field is a copy of the record the field holds, so assigning one of its fields would change only the copy, and the
record in Java would stay as it is. Assign the whole value instead, which builds a new record:
`settings.origin = vec3(1.0, settings.origin.y, settings.origin.z);`. A compound assignment of one of its fields
(`settings.origin.x += 1.0;`) is reported too; one of the whole field (`settings.origin += v;`) is allowed.

```
let settings = new Settings();
settings.origin.x = 1.0;
```

### E0264: operator without own type

`operator '*' of 'Meters' needs a parameter of type 'Meters'`: an operator definition in a struct or enum body defines
the operator for its declaring type, so one of its parameters is `self` or a parameter of that type. The other may be
of any type, which allows both `meters * 2.0` and `2.0 * meters` as two definitions.

```
struct Meters {
    value: f32
    operator *(a: f32, b: f32) -> Meters { return Meters { value: a * b }; }
}
```

### E0265: operator parameter count

`operator '+' takes two parameters`: the binary operators `+`, `-`, `*`, `/`, `%` and `<` take two parameters, unary
`-` one; so `-` takes `one or two parameters`, and the others two. Uses of a definition with a wrong count report
nothing more.

```
struct Money {
    cents: i32
    operator +(self) -> Money { return self; }
}
```

### E0266: less than not bool

`operator '<' must return 'bool'`: defining `<` also defines `>`, `<=` and `>=` from it (`a >= b` is `!(a < b)`), so it
must answer the comparison with a `bool`. Uses of the definition report nothing more.

```
struct Rank {
    value: i32
    operator <(self, other: Rank) -> i32 { return self.value - other.value; }
}
```

### E0267: ambiguous operator

`'m * r' is ambiguous: both 'Meters' and 'Ratio' define it`: an operator is looked for in the types of both operands,
and here each defines it for these operand types. Remove one of the two definitions, or call a method instead.

```
struct Meters {
    value: f32
    operator *(self, ratio: Ratio) -> Meters { return self; }
}
struct Ratio {
    value: f32
    operator *(meters: Meters, self) -> Meters { return meters; }
}
let m = Meters { value: 2.0 } * Ratio { value: 0.5 };
```

### E0268: invalid to string

`'toString' must take only 'self' and return 'string'`: a method named `toString` gives its struct a text form, which
`print`, `string(...)` and interpolation use, so it has exactly that signature.

```
struct Point {
    x: i32
    fn toString(self) -> i32 { return self.x; }
}
```

### E0269: match not exhaustive

`this 'match' does not cover every value: missing case 'Outcome.Hit { critical: false, .. }'`: a `match`, used as a
value or not, has an arm for every value of its scrutinee. The message names a value no arm covers, written as a
pattern: a variant with the fields that matter and `..` for the others, `None`, `null`, a Java enum constant, the
smallest `i32` no arm covers, or `_` when any further value would do, as for `f32` and `string`, whose values no
list of literals covers. A guarded arm does not count, since its guard may be `false`; a `match` with no arms covers
nothing. Add the missing arms, or a last arm `_ => ...`; on a nullable value, `null | _` covers everything.

```
enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss }
let score = match outcome {
    Outcome.Hit { damage, critical: true } => damage * 2,
    Outcome.Heal(_) | Outcome.Miss => 0,
};
```

### E0270: alternatives bind differently

`the alternatives of this pattern bind different names or types: 'x' is not bound in every alternative`: each
alternative of `p | q` binds the same names, each with the same type, since the arm's guard and body use them
whatever alternative matched. The first alternative that differs from the first one is reported, with the first
difference: a name one of them does not bind, or `'x' has type 'Hero' in one alternative and 'Villain' in another`.

```
match named { Hero x | Villain x => print(x.name()), _ => {} }
```

### E0271: name bound twice

`'x' is bound twice in this pattern`: a pattern binds each name once, since the arm could not tell which value the
name means. Alternatives are not concerned: each binds the same names (E0270).

```
match point { Point { x, y: x } => print(x) }
```

### E0272: empty range pattern

`this range matches no value`: a range pattern must contain a value. `5..5` and `"a".."a"` exclude their only value,
`5..=4` and `"b".."a"` go downwards, and a range with a NaN bound contains no `f32`, since NaN is not ordered.

```
match n { 5..5 => print("five"), _ => {} }
```

### E0273: pattern field count

`'Shape.Rectangle' has 2 fields, but the pattern gives 1`: a positional variant pattern gives one pattern per field,
in declaration order; `_` matches a field that does not matter.

```
match shape { Shape.Rectangle(w) => print(w), _ => {} }
```

### E0274: pattern field missing

`the pattern of 'Point' does not mention 'x'; add it or '..'`: a struct or named-variant pattern lists every field,
or ends with `..` to match the others whatever their values. The first field missing in declaration order is named.

```
match point { Point { y } => print(y) }
```

### E0275: type pattern never matches

`a value of type 'Entity' is never a 'Villain'`: a type pattern tests for a class that no value of the matched type
can be an instance of. That is the case when both are classes and neither extends the other, or when one is a final
class (a record or an enum included) that does not implement the other, an interface. A pattern of an interface on a
class that is not final, or of a subclass, can match.

```
match entity { Villain villain => print("villain"), _ => {} }
```

### E0276: match too complex

`this pattern match is too complex to check; split it`: checking the patterns of a `match` or `if let` costs more
than its budget, 1,600,000 units, one per pattern of each matrix the check builds and one per row it scans to build
it. Alternatives multiply the cases to check (each field of `Some(true) | Some(false) | None` triples them), so a
match with many fields of alternatives can pass it, and so can a pattern of thousands of alternatives
(`Some(0 | 1 | ... | 1999)`) or a match of more than about 850 literal arms. The match is not checked, nor compiled;
split it into several matches, or write a catch-all for fields whose alternatives cover everything (`_` rather than
`true | false`). The matches of a module also share a budget of 20,000,000 units: past it, `the pattern matches of
this module are too complex to check in total; split them` is reported once, at the match that passes it, and later
matches are not checked.

```
struct Flags { a: Option<bool>, b: Option<bool>, ... }
match flags { Flags { a: Some(true) | Some(false) | None, b: Some(true) | Some(false) | None, ... } => 1 }
```

### E0277: type argument count

`'Point' takes no type arguments, found 1`: only `Option`, `Result`, `Array`, `List` and `Map` take type arguments,
between `<` and `>`: one for `Option<T>` (`'Option' takes one type argument, found 0` for a bare `Option`), `Array<T>`
and `List<T>` (`'List' takes one type argument, found 0`), and two for `Result<T, E>` (`'Result' takes two type
arguments, found 1`) and `Map<K, V>` (`'Map' takes two type arguments, found 1`).

```
fn f(p: Point<i32>) { }
```

### E0278: wrong constructor form

`variant 'Hit' has named fields; write 'Outcome.Hit { ... }'`: a variant is constructed in the form it is declared
with: braces for named fields, parentheses for positional fields (`variant 'Heal' has positional fields; write
'Outcome.Heal(...)'`), and nothing for a unit variant (`variant 'Miss' has no fields; write
'Outcome.Miss'`). The variants of `Option` and `Result` likewise: `Some`, `Ok` and `Err` with parentheses, `None`
alone (`variant 'None' has no fields; write 'None'`).

A pattern names a variant in the same form, the path as written (`variant 'Hit' has named fields; write 'Hit {
... }'`), so a variant with fields is never matched by its name alone, and a struct pattern has only the named form:
`'Point' is a struct; write 'Point { ... }'`. So has the pattern of a built-in struct, although
`vec2(0.0, 1.0)` constructs one: `'vec2' is a struct; write 'vec2 { ... }'`.

```
enum Outcome { Hit { damage: i32 }, Heal(i32), Miss }
let o = Outcome.Hit(12);
```

### E0279: not returnable to host

`a value of type 'Option<i32>' cannot be returned to the host`: a snippet gives its value to the host as one Java value.
A struct with a primary record (the record the engine declares as that struct, or for a built-in vector type or `quat`
the first record mapped to it) is returned as a new instance of that record; a sum type, an `Option`, a `Result`, or a
struct without a primary record (such as `vec2` when no record is mapped to it) cannot be returned, nor an array, a list
or a map, nor a value holding one, nor a `Subscription` (a handle the module's code keeps, [design 9.3 of milestone
6](milestones/06-modules-functions-events/design.md)).

```
Some(1)
```

### E0280: empty type misplaced

`'()' can only be a type argument of 'Option' or 'Result'`: the empty type `()` is written only as a type argument
of `Option` or `Result`, as in `Result<(), string>`. A function without a value has no return type, and an array or a
list holds values a local can hold, so `List<()>` is an error too.

```
fn f() -> () { }
```

### E0281: constant cycle

`'base' depends on itself through the default of 'Config.size'`: constants and the defaults of fields are folded when
they are first needed, and a constant may construct a struct and so use its defaults. A chain of constants and
defaults that leads back to where it started has no value. The cycle is reported once, on its first constant in
source order (on its first default when it has no constant), with the path back to it: a constant as `'b'`, a default
as `the default of 'S.f'`, steps joined by `, then `.

```
struct Config { size: i32 = base.size }
const base = Config {};
```

### E0282: never type not inferred

`the type of 'spin' cannot be inferred: its initialiser never completes; write the variable's type`: a module
variable without a type annotation takes its initialiser's type, and an initialiser that never completes (a block
that loops forever) has the type `never`, which no value has. Write the type; the variable still never gets a value,
since the module's top-level code does not get past it. A local variable may have the type `never`: the statements
after its declaration are unreachable.

```
var spin = { while true {} };
```

### E0283: invalid map key

`'List<i32>' cannot be a map key: keys are i32, i64, f32, bool, string, string?, and structs and sum types made only
of those`: a map finds a key by its value, so a key type is one whose values compare by their contents: `i32`, `i64`,
`f32`, `bool`, `string`, `string?`, and structs, sum types, `Option`s and `Result`s whose fields are all such types. The
built-in vectors and `quat` are structs of `f32` and can be keys. A collection, a Java class type, an opaque value, a
function type, a `Subscription` or `()` is not one. The error is reported at the key type of `Map<K, V>`, and at the
first key of a map literal whose key type is inferred or expected: a map literal stored into a variable declared
`Map<List<i32>, i32>` gets it twice, once at the type and once at the literal.

```
fn f(byItems: Map<List<i32>, i32>) { }
```

### E0284: change needs place

`'add' changes its collection, so it needs a variable or field that can be assigned`: a method that changes an array, a
list or a map in place changes the place that holds it, so its receiver is a variable, a field or an element, as for an
assignment; a call's value, or any other temporary, is not one, and changing it would be lost at once.

```
fn make() -> List<i32> { return [1]; }
make().add(2);
```

The same holds for a `for var` loop, which changes the elements it iterates: `'for var' changes the elements it
iterates, so it needs a variable or field that can be assigned`.

```
for var e in make() { e += 1; }
```

### E0285: changed during for var

`cannot change the length of 'enemies' while a 'for var' loop iterates it`, `cannot reorder 'enemies' while a 'for
var' loop iterates it`, or `cannot assign 'enemies' while a 'for var' loop iterates it`: a `for var` loop pins its collection and every collection on the path of its place
(`squads[i].members` pins both `squads` and that `members`), so a change of the length of one of them
(`removeWhere` included), a sort, which reorders it, or an assignment that would replace it, always traps
(`collection modified during iteration`). The error is reported in the loop's body, for each changing method, sort or
assignment whose target is the loop's place or a place on its path: the same
variable, the same fields, and the same indices (the same integer literal, or the same local that cannot be
assigned). Other places, changes made by called functions, and changes made in the body of a lambda passed to
a member that takes a function (which is other code, even when inlined), are checked when they run. Writing elements, through
the alias or any other place, is allowed.

For a map, `remove` and `clear` change its length; a map key on the path is compared as an index is, and two equal
string literals are the same key. Storing under a key (`scores[key] = 1`) is not reported: it replaces the value of a
present key, which is allowed, and traps only when it inserts a new key into a pinned map.

```
var enemies = [1, 2];
for var e in enemies { enemies.add(e); }
```

### E0286: host array assigned

`'particles' is a host array: its elements can be changed, but not the array itself`: a host array ([language
9.7](language/09-collections.md)) holds the arrays the host bound to it, so a script reads and writes its elements in
place, but cannot assign it, with `=` or a compound assignment, since that would replace the host's arrays, nor sort
it, which would move its elements between the host's slots. Its length is the host's to set, and `Array` has no method
that changes it.

```
particles = [];
weights += [1.0];
scores.sort();
```

Copy it into a variable to work on a value of one's own: `var mine = particles;` copies the elements, at the host
array's length.

### E0287: wrong loop variables

`a range has one loop variable`: a loop over a range has its counter as its one variable; only arrays and lists also
have an index variable, as in `for i, e in list`, and maps a key variable.

A map is iterated with both: `a map is iterated with two variables: 'for key, value in map'`, reported for a loop
over a map with one variable. Write `_` for the one the body does not need.

Two forms concern `var`: `a range's variable cannot be 'var'`, since a range's counter is a value, not an element;
and `'var' applies to the element: write 'for i, var e in c'`, since the index of an element is not changed in place.

```
for var i in 0..3 { }
for var i, e in list { }
```

```
for i, j in 0..3 { }
```

### E0288: not indexable

`cannot index a value of type 'string'`: `[...]` after a value reads one of its elements, and only arrays and lists
have elements, and maps values. An array a Java method returns is an opaque value in scripts.

```
let s = "abc";
print(s[0]);
```

### E0289: alias written after read

`'x' is written in an operand after 'xs', which its loop iterates, was read: compute that operand in a 'let' first`:
in the body of a `for var` loop, an operation (a call, a construction, a collection literal, an operator, an
interpolation, or a `match`, whose scrutinee comes before its guards) whose operand reads a collection on the path of
the loop's place lends it, or holds it, until the operation runs, and a later operand that writes through the loop's
alias would change it under that operand. Alias writes are not checked at run time, so this order is rejected. The
path of a loop over a place rooted at the alias of an enclosing `for var` goes on through that loop's place, so the
alias of `for var x in row`, inside `for var row in grid`, writes into `grid` too. The read, or a block that only
holds it (`{ xs }`), is compared with the loop's path as for E0285, except that two indices or map keys are taken as
possibly the same unless they are different integer literals or different string literals.
The captures of a lambda written as an argument of a script call, a scoped value, or of a member that takes a function,
an inlined lambda, are operands of that call at the lambda's position, so a capture whose value holds a collection on
the loop's path is such a read too.

```
fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
var xs = [1, 2];
for var x in xs { print(show(xs, { x += 1; 0 })); }
```

```
fn apply(f: fn(), n: i32) { f(); }
var xs = [1, 2];
for var x in xs { apply(fn() => print(xs[0]), { x += 1; 0 }); }
```

### E0290: lambda parameters not inferred

`the parameter types of this lambda cannot be inferred; write them, as in 'fn(x: i32) => ...'`: a lambda with a
parameter whose type is not written stands where no function type is expected, such as the initialiser of a `let`
without a type. Its parameter types come from the expected type only: a variable's written type, a parameter's, a
field's, a typed collection's element or value, a function's result. Reported once per lambda, at its `fn`.

A lambda passed to an overloaded Java method takes its parameter types from the parameter that every candidate of the
call's arity has at its position (a host functional interface's mapped function type, for instance); when the
candidates' parameters differ there, its types cannot be inferred either:
`print(Callbacks.choose(fn(x) => x > 0));`, where `choose` takes an `IntCheck` or a `Callback`.

```
let twice = fn(x) => x * 2;
```

### E0291: lambda parameter count

`this lambda takes 1 parameter, but 'fn(i32, i32) -> bool' takes 2`: a lambda stands where a function type is
expected, and has another number of parameters. Reported at its `fn`.

```
let less: fn(i32, i32) -> bool = fn(a) => a < 0;
```

### E0292: not a callback interface

`a function of type 'fn(f32) -> f32' cannot be passed as 'DoubleUnaryOperator': its method takes 'double'`: a
function value or a lambda stands where a declared Java interface is expected, and the interface is not a host
functional interface the function maps to. The reason ends the message:

- `its method takes 'double'` or `its method returns 'X'`: its single abstract method has a parameter or a result of
  a type no script type maps to exactly (`int`, `long`, `float`, `boolean`, `String`, a declared class, a declared
  struct's record and `void` map).
- `its method takes 'Object', which the engine does not declare`: the same, for a class the engine does not declare;
  a generic interface is seen after erasure, so `Predicate<Monster>` takes an `Object`.
- `it is not a functional interface the host can implement`: it has more or fewer than one abstract method, or it is
  not public in a package exported to every module, which `MethodHandleProxies` needs.
- `its method's parameters take 244 slots, the limit is 243`: Java calls the function through a chain of method
  handles that the JVM's limit of 255 slots bounds; a `long` parameter takes two slots, any other one.

A function whose type is not the mapped type of an interface that maps is E0210, naming the mapped type. Reported at
the argument, the assigned value or the initialiser.

```
fn twice(n: f32) -> f32 { return n * 2.0; }
Callbacks.refuseDouble(twice);
```

### E0293: not sortable

`'List<vec3>' cannot be sorted: 'sort' needs elements of type i32, i64, f32 or string; use 'sortBy'`: `sort` and
`sortDescending` order elements of type `i32` or `i64` (by value), `f32` (`-0.0` before `0.0`, every NaN after positive
infinity) or `string` (by UTF-16 code units) only; `string?` has no order. Other elements are sorted by a key:
`points.sortBy(fn(p) => p.x)`.

The key of `sortBy` and `sortByDescending` has one of those types too: `a sort key must be of type i32, i64, f32 or
string, found 'vec3'`, reported at the key function. Its result type comes from its body, not from an expected type.

```
var points = [vec3(1.0, 2.0, 3.0)];
points.sort();
points.sortBy(fn(p) => p);
```

### E0294: lambda in snippet

`a lambda written in a snippet must be called or passed to a collection member where it is written`: a snippet has
no module to hold a function value's code, so a lambda in a snippet cannot be created as a value. A lambda called
where it is written, bound to a `let` local that is only called, or passed where it is written to a collection member
that takes a function (`scores.removeWhere(fn(s) => s < 5)`, which inlines it), needs no value and runs. Reported at the lambda's
`fn`. Write the lambda in a module.

```
let f = fn(x: i32) => x + 1;
let g = f;
```

### E0295: numeric types mixed

`operator '+' cannot be applied to 'i64' and 'i32'; convert one operand, as in 'i64(...)'`: an `i64` meets an `i32` or
an `f32` in a binary operator or a compound assignment. `i64` never mixes with the other numbers implicitly; the
message names the conversion that makes the operands agree: `i64(...)` for an `i32`, `f32(...)` when one is an `f32`.
Converting an `i64` down with `i32(...)` works too, and traps when the value does not fit.

```
let total = 5000000000i64;
let more = total + 1;
```

### E0296: bitwise on i64

`operator '<<' does not apply to 'i64'; bitwise operators and shifts take 'i32'`: `&`, `|`, `^`, `~`, `<<`, `>>`,
`>>>` and their compound assignments apply to `i32` only. An `i64` is a number for arithmetic, not a set of bits.

```
let mask = 6i64 & 3i64;
```

### E0297: constant traps

`this constant expression traps with 'integer overflow'`: a `const` initialiser, or a constant pattern such as
`-i32.min`, `-0x80000000` or `-i64.min`, computes a value the run time would trap on: an `i32` or `i64` operation
whose exact result does not fit in its type (`integer overflow`: `i32.max + 1`, `i32.min / -1`), or a conversion to an
integer type that cannot hold the value (`conversion out of range`: `i32(5000000000i64)`, `i64(f32.nan)`). A constant
has no run time at which to trap, so it has no value. A division by zero is E0233. Where going round is meant, a
wrapping form of `math` says so, at run time: `math.wrappingAdd(i32.max, 1)` is `i32.min` (6.2).

```
const NEXT = i32.max + 1;
```

### E0298: enum mapping mismatch

`enum 'Direction' does not match the Java enum game.Direction that the engine maps to it: it has no variant 'WEST'`:
the engine maps a Java enum to this enum with `Engine.Builder.mapEnum` ([design 5.19](design/05-19-host-values.md)),
and their names do not match one to one. Each variant must name a constant of the Java enum, each constant a variant,
and no variant may have fields; order does not matter. The message names the first difference: a variant with fields,
a variant the Java enum has no constant for, or a constant the enum has no variant for. Rename the variants, or map
the Java enum to the right script enum.

```
// The engine maps game.Direction, with NORTH, EAST, SOUTH and WEST, to compass.Direction.
export enum Direction { NORTH, EAST, SOUTH }
```

## Errors about modules, the global scope and events

### E0301: module not installed

`no module named 'combat' is installed`: an import names a module that is not installed in the definitions the
module is compiled against (`Vm.definitions()`). Modules loaded one at a time are loaded in dependency order: load
the imported module first. An import names a module's whole name: a folder of scripts is no module, so `from monsters
import skeleton;` reports `no module named 'monsters' is installed` unless a `monsters.script` sits beside the folder;
import `monsters.skeleton` instead. The names the import binds report nothing more. An import an import rule refuses
reports E0319 alone.

```
import combat;
import monsters.ghost;
```

### E0302: not exported

`module 'combat' exports no 'roll'`: an import (`from combat import roll;`), a member (`combat.roll()`) or a type
(`combat.Roll`) names something the module does not export. The message is the same whether the module has no such
name or keeps it private, so that a module's private names cannot be probed from another.

```
from combat import roll;
```

### E0303: import conflict

`'x' is imported from module 'b' and already defined in this module`: a name an import binds is also one of the
module's own top-level names, or another import binds it already, from another module or from the same one, which the
message then names (`... and already defined in this module by the import from module 'a'`). Import the module under
another name with `as`, or reach the export through its module (`b.x`). Two modules of different folders whose
scripts have the same file name bind the same name: `import monsters.skeleton;` and `import items.skeleton;` both
bind `skeleton`, so the second needs `as` (`import items.skeleton as key;`).

```
from a import x;
from b import x;
```

### E0304: import cycle

`module 'game' imports itself`: a module cannot import itself; a module's own names are already in scope.

```
import game;
```

`modules 'a' and 'b' import each other: a imports b, b imports a; move what both need into another module`: among
modules compiled together (`Engine.compileAll`, `Vm.loadAll`), modules that import each other, directly or through
others, have no order to load in, and the language has no forward declarations across modules to break the cycle.
Each import that is part of a cycle is reported, the cycle named from its module whose name sorts first (`modules
'a', 'b' and 'c' import each other: a imports b, b imports c, c imports a; ...`), with whole names for modules of
folders (`npcs.guard imports quests.intro`), and nothing of the batch is compiled. Move what the modules share into a
module that imports neither.

```
// a.script
import b;
// b.script
import a;
```

A reload (`Engine.compileReload`, `Vm.reload`) reports it too when a new version of an installed module imports,
directly or through others, an installed module outside the batch that imports it: once installed, the two would
import each other. The import of the new version is reported, the cycle named from the new version.

### E0305: private type exported

`exported function 'apply' uses 'Hit', which is private to this module; export 'Hit' or keep 'apply' private`: an
exported declaration names a type the module does not export, at any depth (inside `Option`, `Result`, a collection or
a function type), so that a module importing it could hold values of a type it cannot name. The declaration is a
`function` (its parameters and result), a `variable` or a `constant` (its type), a `struct` (its fields), an `enum`
(its variants' fields), or a `method` or an `operator` of an exported type, which is exported with it: then the
message names the type to keep private (`exported method 'Report.first' uses 'Hit', ...; export 'Hit' or keep
'Report' private`). Each private type is reported once per declaration, at its name.

```
struct Hit { damage: i32 }
export fn apply(hit: Hit) { }
export fn all() -> Option<List<Hit>> { return None; }
```

### E0306: global path taken

`'spawnWave' is already defined in the global scope by module 'waves'; a module cannot replace another's definition
unless the host permits it`: `export global` publishes a declaration at the one-segment path of its name, and every
global path has one owner. The path is already defined by another module (`by module 'waves'`), by the host (`by the
host`, `vm.defineVariable` and its kinds) or by the engine (`by the engine`, an engine definition or a declared class
or struct); or another source of the same batch publishes it too, and each names the other. `'character' is a namespace
in the global scope`: the path is a prefix of defined paths, such as `character` when `character.level` is defined. A
definition the engine limits to other modules (`Engine.Builder.restrictDeclaration`) takes its path too, though the
module cannot use it. The host may permit one module to replace a function it defined or another module published
(`vm.permitReplacement("roll", "dice")`, before the module is compiled); the module's function must then have the same
signature, and replacing a host function, it must take and return only host types, each struct with the record the
host function takes as its primary record, since the host's callers pass that record: `'roll' can be replaced only by a
function of type 'fn(i32) -> i32'`.  Only a function replaces a function. Reported at the declaration's name. A reload
(`Engine.compileReload`) reports it too for a new version that changes the signature of a function one module published
and another replaced, whichever of the two it is, naming the other: one batch cannot hold both, since both publish the
path, so a reload keeps the signature of a replaced function.

```
export global fn spawnWave(size: i32) -> i32 { return size; }   // already published by module 'waves'
export global var character = 2;                                // 'character.level' is defined
export global fn roll(sides: i32) -> f32 { return 1.0; }       // permitted, but roll is 'fn(i32) -> i32'
```

### E0307: event not found

`no event named 'enteredArea' is declared`: the path after `events`, in a raise (`events.enteredArea.raise(...)`) or
in a declared handler (`on enteredArea(...)`), names no event the engine declares (`Engine.Builder.declareEvent`).
Events have their own namespace: a global function or variable of the same path is no event. A raise of what is not
an event reports its receiver: `events.anything.raise(1)` is `no event named 'anything' is declared`.

```
on enteredArea(area) { }
events.enteredArea.raise("gate");
```

### E0308: handler parameter count

`event 'entityHit' has 2 parameters, but this handler takes 1`: a declared handler takes exactly its event's
parameters, in order; each parameter's type, when written, must be the event's (E0210), and is the event's when left
out. Reported at the handler's event path.

```
on entityHit(target) { }
```

### E0309: subscribe outside module

`'subscribe' can only be called in a module's code`: a subscription is owned by the module whose code subscribes, and
is cancelled with that module's failed installation ([design 9.3 and 6.8 of
milestone 6](milestones/06-modules-functions-events/design.md)); a snippet is no module, so it cannot subscribe,
whatever function it passes. Subscribe from a module, in its initialiser or in a function a snippet calls.

```
events.tick.subscribe(log);
```

### E0310: published in batch

`'spawnWave' is published by module 'waves' of this batch; import 'waves' to use it`: in a batch of sources compiled
together (`Engine.compileAll`, `Vm.loadAll`), a source uses a name that another source of the batch publishes with
`export global`, without importing that source, directly or through another import. Each source is compiled after the
sources it imports, and sees only their publications; the import orders it after the publishing source, and the name
resolves. Reported where the name is used: a value, a call, an assignment or a type.

```
// ui.script, compiled together with waves.script, which publishes spawnWave
print(spawnWave(3));
```

### E0311: coroutine misused

`'ask' is a coroutine: start it with 'start ask(...)' or wait for it with 'wait ask(...)'`: a coroutine function
is not a value. Naming it other than in `start ask(...)` or `wait ask(...)`, calling it plainly, or publishing it
with `export global` is an error: start it, which runs its body at once up to its first `wait`, and keep the
`Coroutine` handle `start` yields, or wait for it from a coroutine.

```
coroutine fn ask() { wait next; }
ask();
```

### E0312: wrong coroutine operand

`'start' takes a call of a coroutine fn`: the call after `start` does not call a coroutine function, by its name or
through an imported module.

The same code reports a `wait` on a value it cannot wait on: `cannot wait on a value of type 'i32'; wait takes
seconds (f32), a Coroutine, or a coroutine call`. An integer literal gets the hint to write it as a float, since
no value is converted implicitly: `wait 2;` adds `write 2.0`, and, on an engine whose clock counts ticks, `write 2.0
for seconds or 2 ticks`.

The same code reports the count of `wait n ticks;` when it is no integer of the two widths: `cannot wait for a count
of ticks of type 'f32'; it must be an i32 or an i64`.

```
// on an engine built with ticksPerSecond(60)
coroutine fn pause() { wait 0.5 ticks; }
```

### E0313: wait misplaced

`'wait' is only allowed in a coroutine fn`: a `wait` outside the body of a coroutine function: in a function, an
operator definition, a handler, a lambda, a module initialiser, a snippet or a console line.

The same code reports a `wait` inside an expression, `'wait' cannot be part of an expression`: an operand, an
argument, a condition, or a block, `if` or `match` used as a value. A `wait` is a statement, so that nothing is
left half-evaluated across a suspension.

The same code reports the result of `wait f(args)` given to anything but a local, `the result of 'wait' can only be
assigned to a local variable`: a field, an element, a module variable or a compound assignment, whose place would be
evaluated before the suspension. A `let` or `var` local initialised with it, or a `var` local assigned it, is fine.

```
coroutine fn count() -> i32 { wait next; return 1; }
coroutine fn run() { var total = 0; total += wait count(); }
```

### E0314: built in random unavailable

`'random' is not available: this engine has no built-in random generator; the host must pass a generator to
scripts`: the engine was built with `Engine.builder().builtInRandom(false)`, and a module, a snippet or a console
line uses `random`: a draw, any other member, or the name alone. Such an engine leaves randomness to the host, which
passes scripts generators of its own, for instance as objects of a declared class or through host functions. The
name stays reserved: declaring it is still E0215, so that a script means the same on every engine.

```
// on an engine built with builtInRandom(false)
let roll = random.range(1, 6);
```

### E0315: ticks unavailable

`'wait ... ticks' needs an engine whose clock counts ticks; this engine's clock counts seconds, so wait for seconds
instead`: a `wait n ticks;` or `wait 1 tick;` in a module of an engine built without
`Engine.builder().ticksPerSecond(n)`. Such an engine's clock is a number of seconds that each tick advances by what
the host passes, so a count of ticks has no fixed length there; a wait for seconds means the same on both clocks.

```
// on an engine built without ticksPerSecond
coroutine fn pause() { wait 30 ticks; }
```

### E0316: module variable forbidden

`'hits' is a module variable, which this engine forbids: keep the state in the host, or declare it with 'let' or
'const'`: the engine was built with `Engine.builder().moduleState(false)`, and a module declares a top-level `var`,
exported, published with `export global` or not. Reported at `var`. Such an engine keeps the whole state of the game
in the host: a module holds no value that changes between calls. A top-level `let` or `const`, and a `var` in a
function, a block or a `for var` loop, are no module state.

```
// on an engine built with moduleState(false)
var hits = 0;
export var score = 0;
```

### E0317: module coroutine forbidden

`'patrol' is a coroutine fn, which this engine forbids: a coroutine keeps its state in the VM between ticks`: the
engine was built with `Engine.builder().moduleState(false)`, and a module declares a `coroutine fn`, exported or not.
Reported at `coroutine`. A started coroutine keeps its frame in the VM while it waits, which is module state. A
published coroutine is E0311 as well.

```
// on an engine built with moduleState(false)
coroutine fn patrol() { wait next; }
```

### E0318: global declaration refused

`'spawnWave' cannot be published: this engine refuses 'global' declarations; export it and import its module
instead`: the engine was built with `Engine.builder().globalDeclarations(false)`, and a module declares something
with `export global`: a function, a variable, a constant, a struct or an enum. Reported at `global`. The module does
not compile, so it publishes nothing, and a module that uses one of the names it would have published does not
compile either (E0201). Plain exports and imports are unaffected, and so are the definitions of the engine and the
host in the global scope.

```
// on an engine built with globalDeclarations(false)
export global fn spawnWave(size: i32) -> i32 { return size; }
```

### E0319: import refused

`module 'generation.zones' may not import 'combat': this engine lets the modules of 'generation' import only the
modules of 'generation' and 'balance'`: the engine has an import rule (`Engine.builder().restrictImports("generation",
"generation", "balance")`) for the importing module, and the import names a module outside it. Reported at the imported
module's name, whatever the import's form, on every path that compiles the module. It is the only diagnostic of the
import: not E0301 too when the module is not installed. A prefix covers whole segments: the module of that name and
every module whose name continues it with `.`, so `generation` covers `generation` and `generation.zones.cave`, not
`generations`. A module follows the rule of the longest prefix that covers it alone, and a module no rule covers
imports freely. A rule that allows nothing reads `import no module`.

```
// on an engine built with restrictImports("generation", "generation", "balance"), in generation/zones.script
import combat;
```

## Warnings

A module with warnings but no errors compiles and runs.

### W0001: parameter shadowed

`'x' shadows a parameter`: a local, at any depth of a function's blocks, with the name of one of the function's
parameters. The parameter is hidden until the end of the local's block.

### W0002: unreachable code

`unreachable code`: a statement or a block's final expression after one that never completes normally, such as
`break`, `continue` or `while true { }` without a `break`. It is reported once per block, on the first unreachable
statement. Unreachable code is still checked, but no code is generated for it.

### W0003: too many warnings

`too many warnings; stopping after 100`: the script has more than 100 warnings. The compiler keeps the first 100 in
report order, as for E0236, reports this warning at the place of the 101st, and drops the rest.

### W0004: unreachable pattern

`unreachable pattern`: the arms before this one, or the alternatives before it in its arm, match every value it
matches, so it can never be chosen. Guarded arms do not count, since their guard may be `false`. Integer patterns are
compared exactly; `f32` and `string` patterns only with an equal literal or range, so a literal inside an earlier range
is not reported.

```
match count { 0 => "none", _ => "some", 1 => "one" }
```

### W0005: binding looks like constant

`'limit' binds a new name here; it does not compare with the constant 'limit'`: a single name in a pattern always
binds a new variable that matches every value, even when a constant of the module or of the global scope, or a
constant of the matched Java enum (`'NORTH' binds a new name here; it does not compare with the constant
'Direction.NORTH'`), has that name. Write the enum's constant with its enum's name, `Direction.NORTH`, or compare
with a guard: `n if n == limit`. A name that is a declared Java class is flagged too, since a type pattern names a
variable or `_` after the type: `'Hero' binds a new name here; to test the type, write 'Hero _'`.

### W0006: unread result

`'place' holds a Result that is never read; its error is ignored`: a `let` or `var` local of a `Result` type that no
expression reads, so its error is dropped as surely as a discarded call's (E0248). Assigning the local again is not
reading it; a read in unreachable code is. Read it, for example with `match` or `if let`, or write `let _ = ...` to
ignore the error on purpose.

```
let place = quests.find("dragon");
```

### W0007: snapshot loop changed

`the loop iterates the value 'items' had when it began, and its body changes 'items': write 'for var' to change
elements in place`: a loop without `var` iterates a snapshot of its collection, the value it had when the loop began,
so a change its body makes to the collection is not seen by the loop, and the change copies the collection once per
loop. A `for var` loop in the body changes the place it iterates. The warning is reported at each change, in the
body, of the loop's place, of a place on its path or of a place inside it: the same variable and, where both name
them, the same fields and the same indices or map keys (the same integer or string literal, or the same local that
cannot be assigned); storing under a map key (`counts[key] = 0`) is a change inside the map, and a sort or a
`removeWhere` is a change of the collection. Changes through a called function, or in the body of a lambda, are not
seen. The second name is the changed place. An index variable that stands
for the old value is a mistake too: removing an element by it removes the wrong one once an earlier element was
removed.

```
var items = [1, 2];
for item in items { items.add(item); }
```

### W0008: captured then changed

`'count' is captured by value here and changed afterwards; the lambda keeps the value it had when it was created`:
a lambda copies each local it captures when it is created, so a later change of a `var` local does not reach it. The
warning is reported when a captured `var` local is changed (an assignment, a compound assignment, a changing method,
an element or field write rooted at it, or a `for var` over it) after the lambda in the local's scope, or anywhere in
a loop that encloses the lambda and lies in the local's scope; once per lambda and local, at the lambda's first
mention of it. Module variables and global variables are not captured: a lambda reads them as they are when it runs.

```
var count = 3;
let show = fn() => print(count);
count = 4;
```

### W0009: unused definition

`'limit' is neither exported nor used in this module`: a top-level `let` or `const` that the module does not export
(with `export` or `export global`) and that no code of the module uses: top-level code, a function, a method, a
handler, a lambda, another constant or a field's default. A local of the same name is another variable, so its uses
do not count, and a top-level `var` is never reported. Reported at the name, and only in a module without errors,
since code that failed to parse or bind may hold the use. Export it, use it, or remove it; a value computed only for
its effect is written `let _ = ...;`, which declares nothing.

```
const limit = 10;
let spawned = spawnAll();
```

## Retired codes

Codes that are no longer reported. They are never reused for another error.

### E0006

`string interpolation is not supported yet`: reported for `${` in a string literal until milestone 1 brought string
interpolation.

### E0224

`module variables are not supported yet; use 'const' for a constant, or declare 'x' inside a block or function`:
reported for a top-level `let` or `var` until milestone 2 brought module variables.

### E0237

`the built-in name 'Coroutine' is not supported yet`: reported, until milestone 10, for a predeclared name whose
feature a later milestone was to bring, and during milestone 10 for the forms of `wait` its later steps completed (`a
'wait' inside a 'for' loop is not supported yet`). It is retired in milestone 10, which makes every predeclared name
available and supports every form of `wait`.

### E0246

`this pattern is not supported until milestone 4`: reported in milestone 3 for every pattern of an `if let` but a
name, `_`, or `Ok` or `Err` around a name or `_`. It is retired in milestone 4, which brings the full pattern grammar,
in `match` and `if let`, over every value, the `Result` of a mapped Java call included: the call's `Result` is
materialised into hidden locals, without allocation, and matched as any other `Result`.

### E0249

`'if let' on a 'Result' cannot be nested in an expression until milestone 4; assign it to a local first`: reported
for an `if let` over a mapped Java call where the operand stack might not be empty (an operand, an argument, a
receiver, an interpolation, a compound assignment, the value of a store in a module or global variable or a Java
field, and the statements of a block or `if` used there) until milestone 4. It is retired in milestone 4: lowering
spills what is pending on the operand stack into hidden locals, so the call runs on an empty stack wherever it stands.
