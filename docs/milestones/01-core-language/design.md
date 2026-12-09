# Milestone 1: Core language — design

Milestone 1 turns the expression calculator of milestone 0 into a small programming language. It delivers what the
brief lists for it:

1. typed local variables with inference, assignment, and compile-time constants;
2. control flow: blocks (also as values), `if` (statement and expression), `while`, `for` over `i32` ranges, `break`,
   `continue`, `return`;
3. functions: declarations, parameters, return values, recursion, calls, return-path checking;
4. the numeric rules completed: bitwise operators and shifts, explicit conversions, numeric constants, string
   ordering, string interpolation, a small string library;
5. the deterministic math library `math`;
6. diagnostics rendered with source snippets, more recovery so that several errors are reported per run;
7. line numbers and local variable names in generated classes;
8. the lowering stage (DESIGN.md 3.4) and the benchmark module (DESIGN.md 1.4).

What a section of LANGUAGE.md tagged *(M1)* says is the starting point. This document records where M1 refines it;
LANGUAGE.md and DESIGN.md are updated to match when the milestone is implemented.

## 1. What a module contains in M1

```
module-body = { top-level-item } ;
top-level-item = function-declaration | constant-declaration | statement ;
```

- **Functions** (section 4) are visible throughout the module, regardless of order.
- **Constants** (section 3.2) are `const` declarations.
- **Statements** form the module initialiser, as in M0: run once, in order, when the module is loaded.

**Module variables are M2.** A top-level `let` or `var` declares a module variable (LANGUAGE.md 5.1), whose storage is
a VM cell (DESIGN.md 5.2): that is milestone 2's persistent global state. M1 rejects it with a diagnostic that says
module variables are not supported yet and suggests `const` for a constant or a local inside a block or function. The
alternatives were rejected:

- *Treating top-level variables as locals of the initialiser.* Functions could not see them, so their meaning would
  change in M2; and the initialiser is split into several methods when it is large (DESIGN.md 3.5), which locals cannot
  cross.
- *Implementing cells now.* That is M2's scope (persistent state, redefinition rules); the brief says not to reorder
  milestones.

Top-level statements can still use locals inside blocks and loops (`{ var total = 0; ... }`), and functions can be
called from the initialiser, so test scripts and examples lose nothing essential. The diagnostic is retired in M2.

`export` is accepted before `fn` (LANGUAGE.md 5.3). In M1 it marks a function as an **entry point**: exported
functions are the ones the host may call. The public API for host calls is M2 (`vm.function`, DESIGN.md 5.5); M1 adds
an internal lookup used by the benchmark and Java tests (section 9). `export` before anything else is a syntax error in
M1 (exports of variables and types arrive with them, in M2 to M6).

## 2. Names, scopes and predeclared names

Name lookup, innermost first: the local scopes (blocks, then function parameters), the module's functions and
constants, the predeclared names. M1 has no imports and no global scope (M2, M6).

- **Blocks** open a scope. A local variable is visible from the end of its declaration (so `let x = x + 1;` reads the
  outer `x`) to the end of its block.
- **Shadowing.** A local may shadow a local of an enclosing block, a parameter, a constant or a function, but not a
  local of the same block or a parameter list's other parameters (error: already defined). Shadowing a parameter is a
  warning (LANGUAGE.md 5.1).
- **Module level.** Two functions, two constants, or a function and a constant with the same name are an error. A
  function is visible everywhere in the module; a top-level constant is visible in every function, and in top-level
  code (other constants' initialisers and top-level statements) only after its declaration: using it earlier is an
  error (`'limit' is used before its declaration`). That is the visibility rule LANGUAGE.md 2 gives top-level
  variables, so it stays the same when module variables arrive in M2, and it makes cycles between constants
  impossible. A `const` inside a block follows the rules of locals (visible after its declaration, to the end of the
  block).
- **Predeclared names** cannot be declared by a script anywhere (function, constant, local or parameter): an error
  says the name is built in. They are the type names of LANGUAGE.md 3.2 (`i32`, `f32`, `bool`, `string`, `vec2`,
  `vec3`, `vec4`, `quat`, `Option`, `Result`, `Array`, `List`, `Map`, `Subscription`, `Coroutine`), the built-in
  values and namespaces `print`, `math`, `random` (M2), `events` (M6), and the variants `Some`, `None`, `Ok`, `Err`
  (M4). The whole list is reserved now, so that no later milestone breaks a script by predeclaring a name it used.
  This refines LANGUAGE.md 3.2, which reserved only the type names; LANGUAGE.md is updated. It forbids locals named
  `random` or `events`, a small cost against a later milestone silently changing what such a name means.
- Using a type or namespace as a value (`let m = math;`) is an error naming what the name is; using a function without
  calling it is an error too (function values are M6).

## 3. Variables, constants and assignment

### 3.1 Local variables

`let name [: type] = expression;` and `var name [: type] = expression;` as in LANGUAGE.md 5.1. In M1 a type annotation
is one of `i32`, `f32`, `bool`, `string`; any other name is an unknown type (the type grammar of LANGUAGE.md 16 is
parsed only as far as M1 needs: a single identifier). With an annotation, the initialiser must have exactly that type;
without one, the variable takes the initialiser's type. An initialiser that produces no value (a call of a function
without a return type) is an error. An initialiser with an error gets no further diagnostic, and the variable gets
the error type, which suppresses diagnostics about its uses.

A local compiles to a JVM local slot of its type (`int`, `float`, `int` for `bool`, `String`): no boxing, no
allocation. Slots are allocated in stack order and reused after their block ends. A `bool` local's
`LocalVariableTable` descriptor is `Z`, as javac emits, so a debugger shows `true` and `false`.

### 3.2 Constants

```
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , constant-expression , ";" ;
```

**Constants are declared with a new keyword, `const`**, at the top level or in a block. This refines LANGUAGE.md 5.2,
where a top-level `let` was a constant if its initialiser happened to be a constant expression. With that rule the
initialiser's shape decided whether a declaration had storage, was saved with the VM and kept its value on reload
(module variable, DESIGN.md 5.13), or was folded and took its new value on reload (constant); a later milestone
widening the set of constant expressions (vector constants in M4, say) would have silently moved existing declarations
from one kind to the other. With `const` the kind is written down: a top-level `let` or `var` is always a module
variable, and a `const` whose initialiser is not a constant expression is an error. `const` becomes a reserved keyword;
the project is unreleased, so no script breaks.

**Constant expressions** in M1: literals, interpolated strings whose parts are constant, names of constants visible at
that point, `i32.min`, `i32.max`, the `f32` constants, `math.pi`, `math.tau`, parentheses, every prefix and binary
operator of M1 applied to constant operands, and the conversions `i32(...)`, `f32(...)`, `string(...)` of a constant.
Later milestones may add forms; that only makes more declarations valid and never changes the meaning of one.

Folding computes the value with exactly the run-time semantics (wrapping `i32`, IEEE `f32` in Java `float`, the text
forms of LANGUAGE.md 6.10), so a constant means the same as the expression it replaces. `&&` and `||` fold with
short-circuit evaluation: the right operand of `false && ...` is checked for types and constness but not evaluated, so
`false && 1 / 0 == 0` is the constant `false`. An `i32` division or remainder by zero that is evaluated is a compile
error, since the constant has no run time at which to trap. Ordinary expressions are not folded: `print(1 / 0);`
still traps at run time, as in M0.

**Bounded folding.** Compilation runs inside the game on scripts that may be hostile, so folding may not allocate
without bound. Before folding a string concatenation or interpolation, the compiler computes the result's length in
modified UTF-8 bytes from its parts' lengths; if it exceeds 65535 bytes, the limit of a class-file string constant, it
reports the existing "string literal is too long" error (E0010, its message generalised to "string constant") at the
constant's initialiser and gives the constant the error type. So `const b = a + a; const c = b + b; ...` stops at 64
KiB, and every folded string can be emitted with one `ldc`.

A per-constant limit does not bound the total: thousands of constants of 64 KiB each (`const c1 = big + "1";`) would
still fill the heap and the class file, and strings built in the middle of an expression (`(a + a) == "x"`, a `bool`
constant) would be garbage the game's collector has to clear. So a compilation has a **folding budget of 1 MiB**,
which bounds all string work the folder does, whatever the expression's type: every string the folder builds (an
intermediate or final concatenation or interpolation result, measured in modified UTF-8 bytes) and every string
comparison it evaluates (charged the length of both operands) is charged to the budget *before* it is done. When an
operation would exceed the budget, the compiler reports a new error (`constant expressions are too large in total; the
limit is 1048576 bytes`) at the declaration being folded, which gets the error type, and folds nothing more in that
compilation. 1 MiB is far beyond any real script's constants and keeps both the memory and the work of folding bounded
whatever the source.

**Each constant is folded once.** Its value is stored with its symbol when its declaration is checked, and every use
reads the stored value, so a chain `const a1 = a0 + a0; ... const a64 = a63 + a63;` costs one operation per line, not
2⁶⁴, and a constant's string is charged to the budget once. Top-level constants are checked and folded in declaration
order before any function body (functions see every top-level constant, including those declared after them).

**Conditions.** Reachability (section 4) needs to know whether a `while` condition is a constant expression with the
value `true`. That is the only folding of an expression outside a `const` declaration, and it never reports anything:
the condition counts as constant only if it is a constant expression and folding it succeeds within the remaining
budget without a fault. A condition whose folding would divide by zero, exceed a string limit or the budget is simply
not constant: no diagnostic, it is compiled as written, and it traps at run time if it is evaluated. Its folding work is
charged to the same budget, so conditions cannot be used to bypass it. The class file is bounded too:
`ModuleSizeCheck` adds up the modified UTF-8 bytes of the distinct string constants the class will hold (source
literals and folded constants) and reports E0209 above 8 MiB, so the Class-File API never has to build an
unreasonably large class.

A use of a constant compiles to its value (an `ldc` or a short-form instruction). Constants have no storage. A
constant with an error in its initialiser gets the error type, with no further diagnostic.

### 3.3 Assignment

`name = expression;` and the compound forms `name op= expression;` for every operator of LANGUAGE.md 7 (`+= -= *= /=
%= &= |= ^= <<= >>= >>>=`). In M1 the only assignable place is a `var` local; assigning to a `let` local, a
parameter, a `for` loop variable, a constant or a function is an error saying which it is, and any other target
(`s.length = 1;`, `f() = 2;`) is an error. The value must have the variable's type. `x op= e` is defined when `x op e`
is and has the type of `x`; it evaluates `x` once (trivially, for a local). Assignment is a statement, not an
expression, so `a = b = c` is a syntax error.

## 4. Functions

```
function-declaration = [ "export" ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
```

- Declared at the top level only; `fn` inside a block is a syntax error saying so (anonymous functions are M6).
- One name, one function (no overloading); recursion and mutual recursion are allowed.
- Parameters are immutable. Arguments are evaluated left to right, then the function runs.
- **Calls** are checked for the number of arguments (the existing arity error, now naming any function) and each
  argument's type (exact match: no implicit conversion).
- **Return.** A function with `-> T` returns with `return expression;`, whose value must be a `T`. A function without
  a return type returns *unit*: `return;` or falling off the end. `return value;` in a unit function and `return;` in
  a value function are errors. `return` in top-level code is an error (the initialiser is not a function).
- **Every path returns.** In a function with a return type, the end of the body must be unreachable: falling off the
  end is a compile error. Reachability follows Java's rules (JLS 14.22) restricted to M1's statements: `return`,
  `break` and `continue` do not complete normally; a block does not complete normally if one of its reachable
  statements does not; an `if` with an `else` does not if neither branch does; an `if` without `else` does; a
  `while` whose condition is a constant expression (3.2) with the value `true` does not, unless its body contains a
  *reachable* `break` that targets it; a `for` loop does (its range may be empty); every other statement does.
  Beyond Java's rules (plan amendment 21), none of these statements completes normally when an expression it always
  evaluates cannot: a value block or `if` value that cannot complete, or an operation, call or conversion that always
  evaluates one (not counting the right operand of `&&` and `||`); so an `if` or `while` whose condition cannot
  complete does not, and its blocks are unreachable.
  A `while` whose condition is the constant `false` is not treated specially (its body is checked and compiled, and
  simply never runs). A function body whose end is reachable and that ends with an expression without `;` (including a
  trailing `if` or block, 5.1) gets one specific error (`use 'return' to return a value from a function`) instead of the missing-return error
  and of "expression result is unused" for the expressions inside it, since returning that value is the likely intent;
  LANGUAGE.md keeps `return` explicit, the C-family way.
- **Unreachable code.** A statement after one that cannot complete normally is a warning (`unreachable code`, once per
  block, on the first unreachable statement). Unreachable statements are still checked, so their errors are reported,
  but no code is generated for them (lowering drops them).
- **Call depth.** The counted call-depth limit is milestone 8 (DESIGN.md 5.7). M1 already installs its fallback
  (DESIGN.md 5.6): a `StackOverflowError` raised by script code is caught where the VM enters script code and becomes
  a trap of the new kind `CALL_DEPTH_EXCEEDED` (`call depth exceeded`), with the error as its cause and its script
  stack trace taken from the error's stack trace (which the JVM cuts at 1024 frames by default, so the outermost frames
  of a deep recursion may be missing; documented). The entry points are the code that runs a module initialiser, and
  the internal function lookup of section 10, whose handle is wrapped with `MethodHandles.catchException` for
  `StackOverflowError` and a converter to the trap. So runaway recursion reaches the host as the one trap type, and the
  trap is testable in script files. Catching a `StackOverflowError` is a narrow catch of one `Error`, which the
  parent's Checkstyle rules allow. An infinite loop is only stopped by M8's execution budget.

  This fallback has two known weaknesses, documented in LANGUAGE.md and DESIGN.md 5.6 and both removed by M8's counted
  limit: the depth at which recursion traps depends on the thread's stack size and on whether frames are interpreted or
  compiled, so it is not the same on every machine (the brief's determinism holds only for scripts that stay within the
  stack); and the overflow can strike inside host code a script calls (in M1, the `PrintSink`), leaving host state
  half-updated, or poisoning a host class whose first initialisation needs deep stack. Section 14 therefore requires
  M8's counted limit to be on by default, with enough stack headroom left for host code.

  **No class may first be initialised deep in a recursion.** A `StackOverflowError` thrown while the JVM runs a class's
  static initialiser marks that class as failed for the whole process: every later use throws `NoClassDefFoundError`.
  A hostile script could recurse to near the stack limit and then make the first call that initialises a class (the
  first trap initialises `TrapKind`; the first `print` of an `f32` initialises the JDK's `FloatToDecimal` behind
  `Float.toString`). HotSpot keeps a safety margin for shallow initialisers, but an initialiser that itself needs deep
  stack is exposed. So: the runtime support classes have no static initialisers beyond compile-time constants, and use
  no `invokedynamic` (lambdas, string concatenation) whose first call would link a call site; and the engine **warms up
  the runtime** once per process before any script runs (from a static initialiser of `VmRuntime`, on the host's thread
  at a normal depth): it calls every support method generated code can reach, on every path (each `TextForms.of`, each
  `Strings` method including its trapping path, each `DeterministicMath` function, the division helpers with a zero
  divisor), and creates one trap of each kind through the same factory generated code uses, so that every class and
  every lazily initialised JDK class behind them is initialised and linked. It also compiles a tiny module and runs
  it in a unit of its own, as a VM installs one: the module prints, calls a function and traps in it, which links what
  only generated code reaches (the first `ldc` of the VM's services resolves a dynamic constant through
  `Linkage.entry`, which links method handles and spins `LambdaForm` classes; a trap under script frames builds script
  stack frames) (plan amendment 23). A test runs, in a fresh JVM (a child process started by the test, because the
  test JVM's classes are already initialised, and interpreted only, so that frames keep their size), a script that
  finds the edge of the stack with calls that skip the helpers, then calls a function that traps and calls every
  helper from just above the edge downward, one depth at a time, so that the first call to reach the helpers runs
  them at the edge; it then checks that the VM and a new VM still run every helper and trap normally. A second
  child-JVM test logs class initialisation and checks that, after the warm-up, calling every support method with
  extreme arguments and running an installed module's generated code (prints, calls, traps, a stack overflow)
  initialises no class (plan amendments 22 and 23).

  **Testing the trap line.** At a stack overflow the innermost frame's line is the function's first line when the frame
  is interpreted and the line of the recursive call when it is compiled. Recursion test scripts therefore write the
  whole recursive function on one line, so the expected trap line is the same either way.

**Code generation.** Each function compiles to a static method of the module class, named after the function, with the
parameters' JVM types and the return type's (`void` for unit), and a `MethodParameters` attribute with the parameter
names. Exported functions are `public`, others `private`. A call within the module is an `invokestatic` of that method:
direct and inlinable, as DESIGN.md 5.5 plans. The JVM limit of 255 parameter slots is checked: a function with more
parameters is a compile error (every M1 type takes one slot). A function whose code would not fit in one JVM method is
the existing "module too large" error, naming the function: `ModuleSizeCheck` estimates the code of each function
separately (as it does for each initialiser part), and its constant-pool estimate also counts, per function, the
method's name, descriptor and method reference, the names and descriptors of its `LocalVariableTable` and
`MethodParameters` entries; a module with more functions than a class can hold (65535 methods, far beyond the pool
budget) is caught by the same pool estimate.

Stack traces show the function's name, so a trap inside `fn applyDamage` reports frames `applyDamage` (line of the
operator) and the callers' lines, innermost first, ending with `<module initialiser>`.

## 5. Control flow

### 5.1 Blocks

`{ statements [expression] }` (LANGUAGE.md 6.6). A block used as a value has the value of its trailing expression;
without one it has no value, and using it as a value is an error. A block used as a statement (including the bodies of
`if`, `while`, `for` and functions) checks its trailing expression like an expression statement: it must be a call,
block or `if` (otherwise "expression result is unused"), and its value is discarded. So `if ready { print("go") }`
needs no `;`, as in Rust.

**Trailing `if` and blocks (Rust's rule).** A block or `if` that starts a statement is parsed as a statement, without
a `;` after it. If it is the last item of its enclosing block and no `;` follows it, it is that block's trailing
expression: its value is the block's value when the block is used as a value, and is discarded otherwise. So
`let v = { let t = f(); if t > 0 { t } else { 0 } };` gives `v` the value of the `if`. Inside such a trailing `if`,
the branches are value blocks when the enclosing block is used as a value, and statement blocks otherwise.

### 5.2 `if`

At the start of a statement, `if` is a statement: `else` is optional and the branches are statement blocks (except as
the trailing expression of a value block, 5.1). In an expression position it is an `if` expression: it needs an `else`
(error otherwise), and both branches must have the same type (error naming both types). `else if` chains work in both
forms. The condition must be a `bool`. A condition of an `if` or `while` (and the range of a `for`) cannot start a
block expression at its outer level, since its `{` opens the body; a block there needs parentheses (`if ({ ... }) {`).
Inside parentheses, call arguments, interpolation parts and blocks the restriction does not apply.

### 5.3 `while` and `for`

`while condition { ... }` with a `bool` condition. `for name in start..end { ... }` and `for name in start..=end { ...
}` iterate an `i32` range (LANGUAGE.md 7): both bounds are `i32`, evaluated once, left to right, before the first
iteration; an empty range runs no iteration; the loop variable is immutable and fresh in each iteration. An inclusive
range ending at `i32.max` terminates (no overflow). Iterating anything else is an error (collections are M5), and a
range (`..`, `..=`) anywhere else is an error saying ranges are only allowed there (range patterns are M4). A
parenthesised range (`for i in (0..10)`) is still a range and allowed. `for var` and `for key, value` are M5 and
syntax errors in M1.

### 5.4 `break` and `continue`

They apply to the innermost loop; outside a loop they are errors. `continue` in a `for` loop goes to the next value of
the range.

**Leaving a value.** A `break` or `continue` inside a block or `if` used as a value may not target a loop outside that
block: `let x = { break; 1 };` inside a loop is an error. The reason is the JVM: when an expression such as `1 + {
...}` is being evaluated, its operands are on the operand stack, and a jump to the loop's exit would arrive there with a
different stack height than the other paths, which the verifier rejects. `return` is allowed there (a return
instruction may leave values on the stack). The rule is deliberately simple rather than minimal: `let v = { if done {
break; } f() };` has nothing pending on the stack and would be safe, but it is rejected too, because a rule that depends
on where the block sits in an expression is hard to explain and would have to be relaxed again by M4's spilling anyway.
Lifting the restriction later needs two things: a "never" type for blocks
that cannot complete normally (typing), and a lowering step that spills the operands pending around such a block into
locals before it runs (so that every jump leaves an empty operand stack). Both can come with `match` in M4, and the
restriction can be lifted then without breaking a script. Milestone 10 needs the same spilling for `wait` (a coroutine
cannot suspend with values on the JVM operand stack), or LANGUAGE.md 13 forbids `wait` inside value blocks; section
14 notes it for M10.

**Performance cost of loops under pending operands.** HotSpot cannot compile a loop on-stack (OSR) while values sit on
the operand stack beneath it, so a long loop inside a value block with a pending operand (`1 + { while ... { } 2 }`)
runs interpreted until the method is compiled as a whole (the reviewer measured about 10 times slower for a loop in
code that runs once). Hot functions are compiled whole and are not affected; module initialisers and, from M2, cold
snippets are. M1 documents this (DESIGN.md 3.5) and leaves the fix to the operand spilling of M4 above, which removes
the cause; writing the loop as a statement before the expression avoids it today.

### 5.5 Expression statements

M0 allowed only calls of `print` as statements. M1 allows any call (user functions, `print`, `math` functions, string
methods), blocks and `if`; any other expression is "expression result is unused". The value of a call used as a
statement is discarded.

## 6. Operators, numbers and strings

### 6.1 New operators

| Operators              | Operands         | Result   | Notes                                                        |
|------------------------|------------------|----------|--------------------------------------------------------------|
| `&` `\|` `^`           | `i32` × `i32`    | `i32`    | precedence levels 8, 6, 7 (LANGUAGE.md 6.1)                  |
| `<<` `>>` `>>>`        | `i32` × `i32`    | `i32`    | count masked to 5 bits; `>>` arithmetic, `>>>` logical      |
| `~`                    | `i32`            | `i32`    | prefix, level 12                                             |
| `<` `<=` `>` `>=`      | `string` × `string` | `bool` | lexicographic by UTF-16 code unit (`String.compareTo`)       |

They map directly to `iand`, `ior`, `ixor`, `ishl`, `ishr`, `iushr`, `iconst_m1; ixor`, and `String.compareTo` followed
by an integer comparison with zero. The bitwise operators are not defined on `bool` (`&&` and `||` are the logic
operators).

### 6.2 Conversions

`f32(x)`, `i32(x)` and `string(x)` as in LANGUAGE.md 6.8: `f32(i32)` is `i2f`, `i32(f32)` is `f2i` (truncating,
saturating, NaN gives 0: exactly the JVM's definition), `string` of an `i32`, `f32` or `bool` is the text form
(`TextForms.of`). Converting a value to its own type is allowed and does nothing. Any other conversion (`i32(true)`,
`f32("1.5")`) is an error naming both types: parsing numbers from text needs `Option` and arrives with it in M4.

### 6.3 Numeric constants and methods

| Name                   | Value                                                                 |
|------------------------|-----------------------------------------------------------------------|
| `i32.min`, `i32.max`   | −2147483648, 2147483647                                               |
| `f32.nan`              | the canonical NaN (`0x7fc00000`)                                      |
| `f32.infinity`         | positive infinity (`-f32.infinity` is negative infinity)             |
| `f32.max`              | the largest finite value, 3.4028235E38                                |
| `f32.min`              | the most negative finite value, −3.4028235E38                         |
| `f32.minPositive`      | the smallest positive normal value, printed `1.1754944E-38`           |
| `f32.epsilon`          | the difference between 1.0 and the next larger `f32`, 2⁻²³ (1.1920929E-7) |

This refines LANGUAGE.md 14.2, which defined `f32.epsilon` as the smallest positive normal value: that is not what the
word means in C (`FLT_EPSILON`), Rust or C#'s documentation, so a game developer would misuse it. The normal minimum gets
its own name.

`x.isNaN()` and `x.isFinite()` on an `f32` value return `bool` (`x != x`, and `Float.isFinite` semantics: neither
infinite nor NaN).

**NaN bits are never observable.** No M1 operation exposes a NaN's sign or payload: comparisons treat every NaN alike,
`string(...)` prints `NaN`, and there is no bit-level conversion. Different arithmetic paths may produce NaNs with
different bits on different JVMs, so this matters for determinism; M7 must write every NaN in one canonical form so
that saves are byte-identical across machines (recorded in section 14).

### 6.4 Strings

`s.length` (UTF-16 code units, LANGUAGE.md 6.5) and these methods, chosen to be small and allocation-light; every one
that creates a string goes through the runtime class `Strings`, the allocation point M8 instruments (DESIGN.md 5.7):

| Member                     | Result   | Meaning                                                                    |
|----------------------------|----------|----------------------------------------------------------------------------|
| `s.length`                 | `i32`    | number of UTF-16 code units                                                |
| `s.substring(start, end)`  | `string` | code units `start` (inclusive) to `end` (exclusive); traps with `index out of bounds` unless `0 <= start <= end <= length` |
| `s.contains(t)`            | `bool`   | whether `t` occurs in `s`                                                  |
| `s.startsWith(t)`, `s.endsWith(t)` | `bool` |                                                                |
| `s.trim()`                 | `string` | without leading and trailing characters at or below U+0020                 |

Searching for a position (`indexOf`) is left to M4, where "not found" can be `Option<i32>` instead of a magic `-1`
(brief: expected failures are values). `length` is a property, the others are methods; using a method without calling
it, or calling `length`, is an error.

**`index out of bounds` becomes a trap kind in M1** (LANGUAGE.md 15 listed it for M5): `substring` needs it, and M5's
array indexing reports the same kind. `TrapKind` gains `INDEX_OUT_OF_BOUNDS`.

**No case mapping.** LANGUAGE.md 6.5 listed case mapping among the string methods. The JDK's case mappings follow the
Unicode version of the running Java release, which changes between feature releases, so `toUpperCase` would be the
only result in the language that could differ between two players' machines, contrary to the brief's determinism
requirement. ASCII-only mapping would be deterministic but wrong for most languages games are written in (`"élan"`
would become `"éLAN"`), and shipping a pinned Unicode case table is a large addition nothing in the brief asks for. So
the language has no case mapping: a host that wants it can expose its own Java method (M3), accepting that dependency
knowingly. LANGUAGE.md 6.5 is updated. Every M1 string method depends only on UTF-16 code units, which no JDK release
changes.

### 6.5 String interpolation

`"hp: ${hp}/${maxHp}"` (LANGUAGE.md 6.9). Each embedded expression is any expression of type `i32`, `f32`, `bool` or
`string`, converted with the rules of `string(...)`; an expression without a value is an error. Interpolations nest
(`"${ "a" + "b" }"` and `"${ if ok { "yes" } else { "no" } }"` are valid), but a string literal, its interpolations
included, lies on one line. `\$` still writes a literal `$`; a `$` not followed by `{` is an ordinary character.

**Lexing.** A string without interpolation is still one `STRING_LITERAL` token. A string with interpolations becomes a
`STRING_START` token (the text before the first `${`), the tokens of the expression, a `STRING_MIDDLE` token for each
text between `}` and the next `${`, and a `STRING_END` token for the text after the last `}`. The lexer keeps a stack of
open interpolations with their brace depth, so a `}` closes an interpolation only at depth zero. A line ending inside
an interpolation is an error (unterminated interpolation), after which lexing resumes on the next line as for an
unterminated string. `${}` is an "expected an expression" error. Each text piece (`STRING_START`, `STRING_MIDDLE`,
`STRING_END`) becomes a string constant of its own, so E0010 applies to each piece separately, as to a plain literal.

M0's error "string interpolation is not supported yet" is **retired**: its constant is removed from `DiagnosticCode`,
and DIAGNOSTICS.md moves E0006 to a "Retired codes" section, so the code is never reused. `ScriptSuiteCoverageTest`
treats that section as the list of retired codes: each must be absent from `DiagnosticCode` and needs no script test,
and a code may not be both retired and active.

**Code.** Lowering turns an interpolation into the text form of each non-string part (`TextForms.of`) and a call of a
new helper `Strings.interpolate`, which joins the parts (plan amendment 16 gives how each form does it).
It has fixed-arity overloads for two, three and four parts and a `String[]` form for more, so common interpolations
allocate no array. The allocations are therefore: the text form of each non-string part, the array for five or more
parts, and the result. All happen in runtime helpers: `TextForms` and `Strings` are the string allocation points M8
instruments (DESIGN.md 5.7 is updated to name `TextForms` too, which `print` and `string(...)` already use).
Alternatives: a chain of `Strings.concat` (allocates every intermediate string), `StringConcatFactory` (an
`invokedynamic` that bypasses the allocation points, rejected in M0's design).

## 7. The deterministic math library

The namespace `math` (LANGUAGE.md 14.3), called as `math.sqrt(x)`. `math` is not a value; its members are not
function values (M6). All functions are runtime helpers in a new support class `DeterministicMath`, so generated code
references only allowlisted members (DESIGN.md 5.4) and the JIT inlines them.

| Function                        | Types                          | Definition and guaranteed precision                                    |
|---------------------------------|--------------------------------|------------------------------------------------------------------------|
| `abs(x)`                        | `i32`, `f32`                   | `i32`: `abs(i32.min)` is `i32.min` (wraps); `f32`: clears the sign bit. Exact |
| `min(a, b)`, `max(a, b)`        | `i32`, `f32`                   | `f32`: NaN if either is NaN; `-0.0 < 0.0` (Java `Math.min/max`). Exact  |
| `clamp(x, low, high)`           | `i32`, `f32`                   | `max(low, min(x, high))`, so `low` wins if `low > high`. Exact          |
| `sign(x)`                       | `i32`, `f32`                   | −1, 0, 1 (`f32`: keeps the sign of zero, NaN gives NaN). Exact          |
| `floor`, `ceil`, `trunc`        | `f32`                          | exact                                                                   |
| `round(x)`                      | `f32`                          | to the nearest integer, halves away from zero, `-0.3` gives `-0.0`. Exact |
| `sqrt(x)`                       | `f32`                          | correctly rounded                                                       |
| `pow`, `exp`, `log`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `atan2(y, x)`, `hypot(x, y)` | `f32` | faithfully rounded: less than 1 ulp from the exact result whenever that result is finite in `f32`; a result beyond `f32.max` gives infinity (`math.exp(89.0)`) |
| `lerp(a, b, t)`                 | `f32`                          | exactly `a + (b - a) * t` in `f32` arithmetic (three roundings: subtract, multiply, add); `lerp(a, b, 1.0)` need not equal `b` |
| `pi`, `tau`                     | `f32` constants                | the `f32` nearest to π and 2π                                           |

**Implementation and why it is deterministic.** Every transcendental function converts its `f32` arguments to
`double` (exact), calls the `StrictMath` method (fdlibm, whose results the Java specification fixes bit for bit), and
rounds the `double` result to `float` once. `sqrt` this way is correctly rounded (a `double` square root carries more
than twice the bits of a `float`, so rounding twice cannot err). The `StrictMath` functions are within 1 `double` ulp
of the exact result (`atan2` within 2), an error of at most 2⁻²⁸ `float` ulp; rounding to the nearest `float` adds at
most half a `float` ulp, so the result is less than 1 `float` ulp from the exact value (faithfully rounded, and
correctly rounded except in rare cases near a halfway point). `floor`, `ceil`, `trunc`, `abs`,
`min`, `max`, `sign` are exact operations. `round` is not `Math.round` (which rounds halves up and returns an integer
type): it is computed in `double` as `floor(|x| + 0.5)` with the sign of `x` restored; the sum is exact for every
`f32` from 2⁻³⁰ up to 2²³, and for smaller magnitudes its rounding cannot reach 1, so the result (zero with the sign of
`x`) is still exact. Values of 2²³ and above (already integers), infinities and NaN are returned unchanged.

`i32` overloads are chosen by the argument types; mixing `i32` and `f32` arguments is an error (no implicit
conversion). A wrong argument count is the arity error.

Tests pin the guarantees: a Java test compares every function with an independent high-precision reference, computed
in `BigDecimal` with at least 40 significant digits (series with argument reduction for `exp`, `log`, `sin`, `cos`,
`atan`, and from those `tan`, `asin`, `acos`, `atan2`, `pow`, `hypot`; `BigDecimal.sqrt` for `sqrt`; π to about 90
digits, so that `sin`, `cos` and `tan` arguments near 2¹²⁸ are reduced exactly), over a deterministic sample of
arguments (edge cases, powers of two, a seeded pseudo-random spread), and asserts the ulp bound (less than 1 ulp for
finite results; infinity exactly when the exact result exceeds `f32.max`; exact or correctly rounded where the table
says so). A second test pins the exact bits of a few
hundred results in a committed golden table, so a JVM that computed anything differently would fail.

## 8. Diagnostics

### 8.1 Rendering

`Diagnostic` gains a component `sourceLine`: the text of the source line where the diagnostic starts, without its line
terminator. `Diagnostic.render()` (new public method) produces the form DESIGN.md 3.6 shows:

```
error[E0202]: operator '+' cannot be applied to 'i32' and 'f32'
  --> combat.script:12:17
   |
12 |     let total = base + bonus;
   |                 ^^^^^^^^^^^^
```

The caret line marks the span from its column to its end, clipped to the end of the first line; an empty span (a
missing `;`) gets one caret. The caret line is padded with one space per code point before the column (a character
outside the Basic Multilingual Plane is two UTF-16 units but one space), and tabs are copied, so the carets line up in
a terminal for ordinary text; characters a terminal shows double-width (CJK, emoji) still misalign, which is
documented. The gutter is as wide as the line number. `toString()` keeps the one-line form, which
`CompilationException`'s message uses; `CompilationException` gains no new method (a host renders each diagnostic it
wants to show).

Keeping the line text in the diagnostic, rather than the whole source, means a diagnostic stays a small, self-contained
value that a host can log or send to an editor.

**Bounded memory.** A hostile script must not make diagnostics exhaust memory. Two rules: `SourceText` creates each
line's text at most once and every diagnostic on that line shares the same `String`, so the line texts together are
never larger than the source; and a compilation records at most 100 errors and, separately, at most 100 warnings.
When the 101st error would be reported, the bag records one final error `too many errors; stopping after 100` (a new
code) and ignores further errors; when the 101st warning would be reported, it records one final warning `too many
warnings; stopping after 100` (a new warning code) and ignores further warnings. So the cap never turns a valid module
with many warnings into a failure. The lexer, parser and checker keep running (their work is bounded by the source
size), but nothing more is stored. Each final diagnostic is placed at the span of the diagnostic that would have been
the 101st. Both codes have script tests (a file of about 102 lines each), as the brief asks of every diagnostic, and
`CompilerLimitsTest` checks them on thousands of errors and warnings.

**Long lines.** `render()` shows at most 120 code units of the source line: when the line is longer, a window around
the diagnostic's column, with `...` marking the cut ends and the caret line shifted to match. A minified one-line
script therefore renders readably, and rendering stays proportional to the window, not the line.

### 8.2 Recovery

M0 resynchronised after the next `;`. With blocks and declarations, the parser recovers at three levels:

- **In a statement:** after the first syntax error, skip to the next `;` *at the same brace depth*, or stop before the
  `}` that closes the enclosing block, or before a token that can only start a statement or declaration (`let`, `var`,
  `const`, `fn`, `export`, `if`, `while`, `for`, `return`, `break`, `continue`) at the start of a line. The existing rules (missing `;`
  before a new line, unterminated strings, bad tokens) are kept.
- **In a block:** a missing `}` is reported at the end of the file (or where a top-level `fn` starts at the beginning
  of a line, which is then parsed as a new declaration).
- **At the top level:** a broken function declaration header skips to its body's `{` or to the next declaration.

The checker checks every function and every statement that parsed, even when others had errors, with the error type
suppressing follow-on diagnostics. So a module with one error in each of three functions reports three errors.

### 8.3 New diagnostics

The plan fixes the codes and exact messages; DIAGNOSTICS.md lists them. Problems that get a diagnostic in M1:

- *lexical:* unterminated interpolation;
- *syntax:* `fn` inside a block; assignment to something that is not a name (`f() = 1`); `export` not followed by
  `fn`; missing `{`, `}`, `in`, parameter type, and the like through the existing "expected token" error;
- *semantic:* type mismatch (initialiser with annotation, assignment, argument, `return`, condition, range bound,
  interpolation part of a constant); `if` branches of different types; `if` used as a value without `else`; expression
  without a value used as a value; name already defined in this scope; predeclared name declared; assignment to a
  `let`, parameter, loop variable, constant or function; `break`/`continue` outside a loop; `break`/`continue` leaving a
  value block; `return` outside a function; `return` with or without a value against the function's type; missing
  return on some path; a value function's body ending in an expression; module variable not supported yet; constant
  used before its declaration; `const` initialiser that is not a constant expression; range outside `for`; iterating
  a non-range; unknown type; unknown member; type or namespace used as a value; invalid conversion; division by zero
  in a constant; too many parameters; too many errors and too many warnings (8.1); a folded string constant too long
  (E0010, 3.2); folding budget exceeded (3.2);
- *warnings:* a local shadows a parameter; unreachable code.

M0's messages that named `print` become general: the arity error (`'clamp' expects 3 arguments but got 2`) and "must
be called" (`'isNaN' is a function and must be called`). Their codes are unchanged; messages may be reworded
(DIAGNOSTICS.md).

### 8.4 Nesting limit

M0 limited expressions to 256 levels (E0105). Blocks, `if`, loops and function bodies now nest statements inside
expressions and the reverse, so the limit counts all of them together: each block, each statement that contains a
block, and every expression level of M0 is a level; an interpolated expression is one level inside its string. The
message says "code is nested too deeply"; the code stays E0105. This keeps every recursive compiler stage (checker,
lowering, emitter, size estimate) within a bounded depth, as M0's limit did for expressions.

**`else if` chains are flat.** A chain `if a { } else if b { } else if c { } ...` is a list of arms, not nested `if`s:
the parser collects the arms in a loop, the syntax and bound trees hold an `if` with a list of condition/block arms and
an optional final `else`, and every stage processes the arms iteratively. So a long chain (generated dialogue code
before `match` exists) counts as one level, not one per arm.

**The limit fits in a modest stack.** `CompilerLimitsTest` compiles the deepest program the limit accepts (mixing
nested blocks, `if`s, loops, parentheses, member accesses and operator chains up to 256 levels) on a thread with a 512
KiB stack (the default thread stack is 1 MiB on Linux x64 and about 2 MiB on Linux aarch64), so a host compiling on a
background thread (M2) cannot be crashed by a script within the limit. It also compiles inputs far beyond the limit (thousands of nested
parentheses, blocks and `if`s) on that stack, so the rejection paths are shown not to recurse past the limit either.
The plan review measured M0's parser at about seven frames per parenthesis level: 256 levels need about 384 KiB, and
a 256 KiB stack holds only about 164 levels. The implementation therefore keeps the frames per level of every
recursive stage small (the parser merges its per-level methods where that costs no readability) and measures the
margin; the nesting limit itself stays at 256. Member accesses (`a.b.c`) count one level each, like calls.

Each small-stack case runs in its own child JVM: a stack overflow during the first use of some JDK classes (the reviewer reproduced it with `String.format`'s locale provider) leaves them unusable for the rest
of that JVM, so the compiler stores diagnostic arguments and formats each message only when it is read, never inside
its recursion.

## 9. Generated code

### 9.1 Class layout

Unchanged from M0 except for functions: `script.<module>` holds `$initialize` (and its parts) and one static method per
function. No fields, no instances (DESIGN.md 3.5).

### 9.2 Line numbers and local variable names

`LineNumberTable` entries as in M0 (each statement, each call, each trapping operator), now also for each condition of
`if`/`while`, each loop step, and each `return`. Every script local and parameter gets a `LocalVariableTable` entry
with its script name, its JVM descriptor and the code range of its scope, so a Java debugger shows script variables
by name. Locals the lowering introduces (the end bound of a `for`) are not listed: a debugger shows only what the
script wrote. The loop variable of a `for` is listed under its name. Nothing else changes in stack traces; M9 confirms
and documents debugging end to end (brief, "Tooling").

### 9.3 Lowering (DESIGN.md 3.4)

A new stage, `internal.lowering.Lowerer`, between the checker and the emitter, rewrites the bound tree into a smaller
set of nodes:

| Bound node | Lowered to |
|------------|------------|
| `for i in a..b body` | a block: evaluate `a` into the loop variable's slot and `b` into a hidden local; a loop with condition `i < end`, the body, and the step `i += 1` |
| `for i in a..=b body` | the same with condition `start <= end` tested once before the loop, no loop condition, and the step `if i == end { break } i += 1`, so `i32.max` is never exceeded |
| `while c body` | a loop with condition `c` and no step |
| `x op= e` | `x = x op e` (with the compound operator's span, so a division trap reports its line) |
| interpolation | `Strings.interpolate` of the parts' text forms |
| conversion to the same type | its operand |
| statements after one that cannot complete normally | removed (the warning was reported by the checker) |

The lowered **loop** node has an optional condition, a body and a step; `continue` jumps to the step, `break` past the
loop. A `while` whose condition is a constant expression with the value `true` (the case reachability treats as an
endless loop, section 4) is lowered with no condition at all, so the emitter emits no test and no exit branch; if no
`break` targets it, no exit label is bound. Emitting `iconst_1; ifeq exit` instead would leave a branch to an exit label
that is never bound or bound past the last instruction, which the Class-File API rejects. `fn f(n: i32) -> i32 {
while true { if n > 0 { return n; } } }` is a test case. Short-circuit `&&`/`||` and `if` expressions stay as nodes the emitter translates directly into branches: they are
already one-node-at-a-time translations, and DESIGN.md 3.4 is updated to say so.

The lowered tree uses the bound tree's record types (a lowered module is a `BoundModule` containing only the lowered
subset), so later milestones add lowering rules without a second tree hierarchy. The emitter rejects a non-lowered node
with an internal error, so a missing lowering rule fails loudly in tests.

**Code after branches that do not complete.** Bound statements carry whether they can complete normally (computed by
the checker's reachability analysis, 4). The emitter uses it: after a branch of an `if` that cannot complete normally
it emits no `goto` to the merge point, and when no branch completes normally it binds no merge label, and the same for
loops whose exit is unreachable. Otherwise a dead `goto` or a label bound past the last instruction would be rejected by
the Class-File API ("branch target out of bytecode range"). The function `fn f(c: bool) -> i32 { if c { return 1; }
else { return 2; } }` is a test case for exactly this. The nodes the lowering synthesises carry the same information:
the guard `if` of an inclusive `for` and the `break` in its step record whether they complete normally and which loop
the `break` targets, like the nodes the checker built.

Dead code inside an expression, such as an `if` *expression* whose branches both `return`
(`print(if c { return 1; 0 } else { return 2; 0 })` leaves the `print` unreachable; each `0` after a `return` is an
unreachable trailing expression, which gets W0002 like an unreachable statement and is dropped by lowering, the block
keeping its type), is removed by lowering too (plan amendment 21): an operation, call or conversion with an operand
that cannot complete becomes a block of its operands up to that one; a statement made of such an expression keeps only
that block, so a declaration whose initialiser cannot complete stores nothing; `a && b` with a `b` that cannot complete
becomes `if a { b } else { false }` (and `||` likewise); and the arms after a condition that cannot complete give way
to that condition. The Class-File API's default, `DeadCodeOption.PATCH_DEAD_CODE`, would otherwise replace the dead
instructions with an `athrow` whose stack map frame names `java/lang/Throwable`, outside the allowlist, and a local
stored only in dead code would be missing from `max_locals` while its `LocalVariableTable` entry remains, which the JVM
rejects. The emitter therefore sets `DeadCodeOption.KEEP_DEAD_CODE`, with which the API refuses to compute a stack map
frame for dead code: any dead code lowering leaves (a disagreement between the checker and lowering) fails the
compilation with an internal error (plan amendment 23). A unit test walks lowered trees for the invariant that
`lowering.Completion` states: nothing follows a statement that cannot complete, and an expression that cannot complete
is a block or an `if` at the top of an expression tree, never an operand, an argument or a condition.

### 9.4 Allowlist additions (DESIGN.md 5.4)

| Member | Why |
|--------|-----|
| `String.length()I` | `s.length` (already planned for M1) |
| `String.compareTo(String)I` | string ordering |
| `String.startsWith(String)Z`, `String.endsWith(String)Z` | string methods that allocate nothing |
| `Strings.interpolate` (2, 3 and 4 `String` parameters, and `String[]`), `Strings.substring`, `Strings.contains`, `Strings.trim` | string operations; those that allocate are M8's allocation points; `contains` wraps `String.contains`, whose `CharSequence` parameter would otherwise widen the type list |
| the `DeterministicMath` static methods | the math library |
| `DeterministicMath.isFinite(F)Z` | `x.isFinite()`; a helper rather than `Float.isFinite`, to keep JDK classes off the list where a helper costs nothing (`isNaN` is `x != x`, no call) |

`String[]` is already allowed (arrays of listed types). The sandbox audit and its tests cover every addition.

## 10. Public and internal API

- `Diagnostic`: new component `sourceLine`, new method `render()` (section 8.1). The canonical constructor gains the
  parameter; the project is unreleased, so this is not a compatibility break.
- `TrapKind.INDEX_OUT_OF_BOUNDS` (section 6.4) and `TrapKind.CALL_DEPTH_EXCEEDED` (section 4, the fallback for
  `StackOverflowError`; M8 adds the counted limit that raises it first).
- No other public change: `Vm.load` compiles, installs and runs the initialiser as in M0; host calls to functions are
  M2.
- Internal: `VmRuntime.exportedFunction(moduleName, functionName, MethodType)` returns a `MethodHandle` for an
  exported function of an installed module, for Java tests and the benchmark (which runs on the class path, see
  section 11). M2 builds the public typed entry points on the same lookup.

## 11. Benchmarks

The `script-benchmarks` module (DESIGN.md 1.4) is added: JMH, never published (`maven.deploy.skip`,
`maven.install.skip`, `gpg.skip`), following json's benchmark module, running on the class path so that it can use the
internal function lookup until M2's public API exists. JMH's version is taken from the Versions plugin (latest release),
not the parent, which does not manage it.

Benchmarks in M1, each reporting time and allocation (`-prof gc`):

- **Hot function:** a script function doing a realistic per-frame computation (integrating a damped spring over a few
  hundred time steps with `math.sin` and `math.sqrt`, its state in local variables, since M1 has neither arrays nor
  module variables) against the same code hand-written in Java. Target: within a small
  factor of Java (the code is the same bytecode shape), and zero allocation.
- **Call overhead:** a tiny script function (two `f32` in, one out) called from Java through the method handle, against
  a Java static method; this informs M2's entry adapters.

The numbers are recorded in this milestone's folder (`benchmarks.md`), with the machine and JDK. The allocation tests
the brief asks for (bytecode inspection) start in M4 with structs; M1 checks that a script function using only
primitives and `math` allocates nothing in the benchmark.

## 12. Tests

- **Script suite** (new directories `variables/`, `constants/`, `functions/`, `control/`, `loops/`, `conversions/`,
  `bitwise/`, `math/`, `interpolation/`, plus additions to `strings/`, `traps/`, `diagnostics/`, `syntax/`): every
  construct, every new diagnostic (the coverage test enforces it), the edge cases (shadowing, `i32.max` inclusive
  range, empty ranges, `continue` in `for`, recursion, mutual recursion, unreachable code, NaN conversions, saturation,
  shift masking, string ordering of non-ASCII and empty strings, `substring` traps, interpolation nesting and of each
  type, `-0.0` from `round`, constant folding matching run time, short-circuit folding, trailing `if` as a block's
  value, an `if` whose branches all return, runaway recursion trapping with `call depth exceeded`). Traps inside
  functions check the innermost frame line.
- **Java tests:** lexer tokens for interpolation; parser recovery with several errors in several functions; checker
  scopes and reachability; lowering of each rule (bound tree in, lowered tree out); emitter: `LocalVariableTable` and
  `MethodParameters` present with script names, line entries for conditions and returns, private versus public
  methods, every class verifies; `Diagnostic.render()` formats (tabs, empty span, multi-line span, wide line numbers);
  a trap's full script stack through three functions; `exportedFunction` finds exported functions only; the math
  precision and golden tests (section 7); `CompilerLimitsTest` cases for nested blocks beyond the limit, a function too
  large, a doubling chain of string constants (E0010), many 64 KiB constants and many `bool` constants comparing large
  strings (the folding budget, which also has a script test), a doubling chain of thousands of `i32` constants that
  must compile in linear time (each constant folded once), a `while` condition whose folding would fault (no
  diagnostic, traps at run time), a module whose string
  constants exceed 8 MiB (E0209), thousands of errors and, separately, thousands of warnings (each capped at 100 plus
  its final diagnostic, a warnings-only module still loading), the deepest accepted program on a 512 KiB stack, and an
  `else if` chain of thousands of arms; the fresh-JVM stack-overflow test of section 4.

## 13. Alternatives considered

- **Implicit return of a function body's trailing expression** (Rust): rejected for familiarity to C-family users and
  to keep one way to return; the dedicated error teaches it.
- **Constant folding of all expressions:** rejected; it would change `print(1 / 0)` from a trap into a compile error
  and buys nothing the JIT does not already do.
- **A separate lowered-tree type hierarchy:** rejected for now; one hierarchy with a lowered subset is smaller, and the
  emitter's check catches a missing rule.
- **Constants visible everywhere, with cycle detection:** rejected; uniform "visible after declaration" for all
  top-level declarations with values is easier to explain and stays true in M2.
- **Constants recognised by the shape of a top-level `let`** (LANGUAGE.md 5.2 as drafted): rejected for `const`
  (section 3.2).
- **`indexOf` returning −1:** rejected (section 6.4).
- **Case mapping with the JDK's tables, or ASCII-only:** rejected (section 6.4).
- **Letting `StackOverflowError` reach the host until M8:** rejected; the fallback is a few lines and keeps the one
  trap type (section 4).

## 14. Interaction with later milestones

- **M2** adds module variables (retiring the M1 error), the public host-call API on top of `exportedFunction`, the
  `random` namespace (name already reserved), snippets. Local variables and functions compile unchanged; module
  variable access goes through cells (DESIGN.md 5.2).
- **M3** adds Java calls and `Type.member` access; the member-access resolution of M1 (`i32.min`, `math.sqrt`,
  `s.length`) is the first client of the same lookup.
- **M4** adds structs (scalarised locals reuse M1's slot allocator), `match`, `Option` (string `indexOf`, number
  parsing), possibly a "never" type and operand spilling that together lift the break-in-value restriction (5.4). It
  must decide what a constant's name means in a pattern: as a binding it would silently shadow the constant, so it
  should compare against the constant's value, as Rust does.
- **M5** adds `for` over collections and `for var`; the loop node's step and condition already fit indexed iteration.
- **M6** makes functions values and adds `export` for other declarations.
- **M8** adds budget checks at loop back-edges and function entry: the lowered loop has a single back-edge, and every
  function has one entry, where the checks go. It also adds the counted call-depth limit in front of M1's
  `StackOverflowError` fallback; that limit must be on by default and leave enough stack headroom for host code (4).
  The compile-time limits stay as M1 sets them (folding budget, diagnostics count, nesting).
- **M7** must write NaN values in one canonical form (6.3).
- **M10** must spill pending operands before a `wait` inside a value block, as 5.4 describes, or forbid `wait` there.
