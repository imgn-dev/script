## 7. Statements *(M1, unless noted)*

```
statement = variable-declaration | constant-declaration | expression-statement | assignment | if-statement
          | while-statement | for-statement | "break" , ";" | "continue" , ";" | return-statement | block ;
block     = "{" , { statement } , [ expression ] , "}" ;
```

- **Expression statement** *(M0)*: an expression followed by `;`. Only calls (`new` included, M3), blocks, `if`,
  `match` (M4) and `start` (M10) may be used as statements; `1 + 2;` is a compile error ("expression result is
  unused"). The value of a call used as a statement is discarded. A block or `if` that starts a statement needs no
  `;`, and is the trailing expression of its enclosing block when it ends it (6.6). The trailing expression of a block
  used as a statement (including the bodies of `if`, loops and functions) follows the same rule as an expression
  statement, so `if ready { print("go") }` needs no `;`.
- **Assignment**: `place = expression;` and compound forms `place op= expression;` for every operator of 3.4
  (`+= -= *= /= %= &= |= ^= <<= >>= >>>=`). A place is a `var` variable, a global variable, a field of a place (M4),
  an element `list[index]` (M5), or a writable Java field (M3). *(M2)* It is a `var` local or module variable, or a
  global variable that is not read-only, named by its path (`questFlags.villageFound = true;`, 11.1). Assigning to a
  `let` variable, a parameter, a `for` loop variable, a constant (a script's, a global one, or a built-in one such as
  `math.pi`), a function, a namespace or a member of a value (`title.length`) is a compile error, and so is
  assigning a read-only global variable. *(M3)* A path may also end with fields of Java objects, the fields before
  the last one being read: `hero.weapon.damage = 3;`, `player.health -= 1;` where `player` is a global variable,
  `Settings.volume = 5;` for a static field (10.3). Only names and fields make a place: `getHero().health = 3;` is a
  compile error. The value must be assignable to the place's type (4.4). `x op= e` is defined when `x op e` is, has
  the type of `x` and evaluates `x` once: for a field, its receiver is evaluated once. Assignment is a statement, not
  an expression, so `a = b = c;` is a compile error.
- **if**: `if condition { ... } else if condition { ... } else { ... }`. No parentheses are needed around the
  condition; braces are always required. The condition is a `bool`. Since a `{` after the condition opens the body, a
  block in the condition needs parentheses: `if ({ ... }) { ... }`. As a statement, `else` is optional; as a value, see
  6.6. `if let pattern = expression { ... } else { ... }` runs its block when the pattern matches (8.4: M3 for
  nullable values and `Result`s, the full patterns in M4); `else if let ...` continues an `if` chain, whose arms may
  mix both forms.
- **while**: `while condition { ... }`, with a `bool` condition. The rule for blocks in the condition applies here and
  to the range of a `for` too.
- **for**: `for index in start..end { ... }` (exclusive end) and `start..=end` (inclusive end) over `i32`; the bounds
  are evaluated once, left to right, before the first iteration, and an empty range runs no iteration. The loop
  variable is immutable and fresh in each iteration; an inclusive range ending at `i32.max` ends normally. A range is
  allowed only there (and in patterns, M4), parenthesised or not. `for element in collection { ... }` iterates a list in
  order, or a map in insertion order with `for key, value in map` (M5). `for var element in list` iterates by
  reference so the body can update the element in place (M5, see 9.5).
- **break** and **continue** apply to the innermost loop and are compile errors outside a loop. `continue` in a `for`
  loop goes on with the next value of the range. Neither may leave a block or `if` used as a value (6.6).
- **return**: `return expression;` or `return;`, only inside a function (5.3); top-level code and snippets (11.2)
  cannot `return`.
- **Unreachable code**: a statement after one that cannot complete normally (5.3), or a block's final value after it,
  gets a warning (`unreachable code`, once per block). It is still checked for errors, but never runs.
