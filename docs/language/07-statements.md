## 7. Statements *(M1, unless noted)*

```
statement = variable-declaration | constant-declaration | discard-statement | expression-statement | assignment
          | if-statement | match-expression | while-statement | for-statement | "break" , ";" | "continue" , ";"
          | return-statement | wait-statement | block ;
discard-statement = "let" , "_" , "=" , expression , ";" ;
wait-statement = "wait" , ( "next" | "until" , expression | expression ) , ";" ;
block     = "{" , { statement } , [ expression ] , "}" ;
```

- **Expression statement** *(M0)*: an expression followed by `;`. Its value is discarded, so it must be a call (`new`
  included, M3), a block, an `if`, *(M4)* a `match`, or `start` (M10); anything else is a compile error (`expression
  result is unused`), such as `1 + 2;`. *(M4)* Constructions are values, not calls: `Some(x);`, `Outcome.Heal(5);` and
  `Point { x, y };` are reported, and so is an operation that calls an operator definition (`a + b;`, 5.7). *(M5)* A
  method of a collection is a call (`list.add(x);`, `list.removeLast();`), while `list.length;` and `list[0];` are
  reported. *(M6)* A call through a function value (`f(x);`) and a raise (`events.tick.raise(dt);`) are calls, while a
  lambda alone (`fn() => 1;`) is reported. A block, `if` or `match` that starts a statement needs no `;`, and is the
  trailing expression of its enclosing block when it ends it (6.6). This **statement rule** holds wherever a value is
  thrown away: for the trailing expression of a block used as a statement (including the bodies of `if`, loops and
  functions), so `if ready { print("go") }` needs no `;`, and *(M4)* for the body of each arm of a `match` used as a
  statement and of each branch of an `if` used as a statement. To evaluate a value and drop it on purpose, write
  `let _ = value;` (5.1).
- *(M4)* **Discarded `Result`s.** A call whose value is a `Result`, of a script function or method or of a
  mapped Java method or constructor (10.7), must not be discarded where the statement rule applies:
  its error is an expected failure, which the script handles (`the result of 'load' is discarded; it can fail with
  'string'`). A call whose value only contains a `Result`, such as a struct with a `Result` field, may be discarded.
  At the end of the body of a function that returns a value, a discarded `Result` is reported as any value left there
  is (use `return`, 5.3). A `let` or `var` local of a `Result` type that no expression reads gets a warning (`'r'
  holds a Result that is never read; its error is ignored`): assigning the local does not read it, while a read in
  unreachable code does. `let _ = load();` says that the error is ignored on purpose.
- **Assignment**: `place = expression;` and compound forms `place op= expression;` for every operator of 3.4 (`+= -= *=
  /= %= &= |= ^= <<= >>= >>>=`). A place is a `var` variable, a global variable, a field of a place (M4), *(M5)* an
  element `list[index]` or map value `map[key]` of a place, or a writable Java field (M3). *(M2)* It is a `var` local or
  module variable, or a global variable that is not read-only, named by its path (`questFlags.villageFound = true;`,
  11.1). Assigning to a `let` variable, a parameter, a `for` loop variable, a constant (a script's, a global one, or a
  built-in one such as `math.pi`), a function, a namespace or a member of a value (`title.length`) is a compile error,
  and so is assigning a read-only global variable. *(M3)* A path may also end with fields of Java objects, the fields
  before the last one being read: `hero.weapon.damage = 3;`, `player.health -= 1;` where `player` is a global variable,
  `Settings.volume = 5;` for a static field (10.3). Only names, fields *(M5)* and elements make a place:
  `getHero().health = 3;` and `make()[0] = 5;` are compile errors. *(M4)* A field of a struct is a place when the struct
  is held in a `var` local, a module `var` or a global variable that is not read-only, at any depth (`hero.position.x +=
  1.0;`, 5.4); a field of a struct held in a `let`, a parameter, `self`, a constant or a read-only global variable is
  not, nor is a field of a struct read from a Java field (`settings.origin.x = 1.0;` is a compile error: assign the
  whole value, 10.9). A sum type has no fields to assign: a variant is changed by building a new value. The value must
  be assignable to the place's type (4.4). `x op= e` is defined when `x op e` is, has the type of `x` and evaluates `x`
  once: for a field, its receiver is evaluated once. *(M4)* It is defined on structs and sum types through their
  operator definitions (5.7), and on the vector types for their operators (14.4). *(M5)* Elements are places at any
  depth (`squads[i].members[j].hp -= 1;`) when the collection is held in a place: an element of a collection held in a
  `let`, a parameter, `self` or a constant is not one (`cannot change 'items' because it is a 'let' variable`), and a
  host array's elements are places although its name cannot be assigned (9.7). For `place = v`, `place op= v` and a
  method that changes a collection, the indices and keys along the place are evaluated first, left to right, each once;
  then, for `op=`, the current value of the place (an absent key traps with `key not found`); then the value and the
  arguments; and only then is the place resolved and changed, so the change goes into the collection as it is at that
  moment (9.5). Assignment is a statement, not an expression, so `a = b = c;` is a compile error.
- **if**: `if condition { ... } else if condition { ... } else { ... }`. No parentheses are needed around the
  condition; braces are always required. The condition is a `bool`. Since a `{` after the condition opens the body, a
  block in the condition needs parentheses: `if ({ ... }) { ... }`. As a statement, `else` is optional; as a value, see
  6.6. `if let pattern = expression { ... } else { ... }` runs its block when the pattern matches (8.4);
  `else if let ...` continues an `if` chain, whose arms may mix both forms.
- *(M4)* **match**: `match value { pattern => body, ... }` runs the first arm whose pattern matches and whose guard is
  `true` (8.1). As a statement it needs no `;`, the values of its arms are discarded, and each arm body follows the
  statement rule above; it must still cover every value.
- **while**: `while condition { ... }`, with a `bool` condition. The rule for blocks in the condition applies here and
  to the range of a `for` too.
- **for**: `for index in start..end { ... }` (exclusive end) and `start..=end` (inclusive end) over `i32`; the bounds
  are evaluated once, left to right, before the first iteration, and an empty range runs no iteration. The loop variable
  is immutable and fresh in each iteration; an inclusive range ending at `i32.max` ends normally. A range is allowed
  only there (and in patterns, 8.2), parenthesised or not. *(M5)* `for element in collection { ... }` iterates an array
  or a list in order, `for index, element in collection` gives the index too, and `for key, value in map` a map in
  insertion order; each iterates the value the collection had when the loop began. `for var element in collection` makes
  `element` an alias of each element in turn, which the body changes in place; while it runs, the collection cannot
  change its length or be replaced, and a loop over it written in its body reads it live. A pinned collection passed to
  a call or iterated elsewhere is lent, and changing it then traps. A loop without `var` whose body changes its own
  collection gets warning W0007. Section 9.4 lists every form and 9.6 the rules.
- **break** and **continue** apply to the innermost loop and are compile errors outside a loop. `continue` in a `for`
  loop goes on with the next value of the range, or *(M5)* the next element. Neither may leave a block, `if` or `match`
  used as a value (6.6).
- **return**: `return expression;` or `return;`, only inside a function (5.3); top-level code and snippets (11.2)
  cannot `return`.
- *(M10)* **wait**: `wait seconds;`, `seconds` an `f32`, and `wait next;` suspend a coroutine until a later tick of the
  VM's clock, and `wait until condition;` until `condition` holds (13.3). A `wait` stands only in the body of a
  `coroutine fn`, as a statement: never in an ordinary function, a handler, a lambda, top-level code or a snippet,
  nor inside an expression or the body of a `for var` loop. A coroutine's `return` ends
  it. `c.cancel()` on a handle satisfies the statement rule, as a call does.
- **Unreachable code**: a statement after one that cannot complete normally (5.3), or a block's final value after it,
  gets a warning (`unreachable code`, once per block). It is still checked for errors, but never runs.
