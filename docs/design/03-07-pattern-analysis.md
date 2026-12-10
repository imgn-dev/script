### 3.7 Pattern analysis *(M4)*

The patterns of every `match` and `if let` ([language 8](../language/08-pattern-matching.md)) are analysed by the
package `internal.patterns` after binding, in the checker (3.3): which arms are unreachable, which `match` misses a
value, which `if let` cannot fail, and the decision tree each compiles to (4.4). The entry point is
`PatternAnalysis.analyse`, called by `BindingContext.analysePatterns` from `Checker.check`, over the top-level
statements and then each function body as a block, and from `SnippetBinder` over a snippet. It runs **whatever other
errors the module has**, so that a module with a type error still gets its missing-arm and unreachable-arm
diagnostics. Matches are analysed in source order, collected by a walk of the bound tree.

**Results.** Bound nodes are never rebuilt for the analysis: its results go into `PatternResults`, a side table keyed
by **identity** on the bound `match` value or statement and the `if let` condition (`PatternMatch`), since two equal
records written at different places are different matches. Each entry is a `PatternResult(boolean checked,
@Nullable DecisionTree tree)`: `checked` when the analysis ran in full (the scrutinee has a type, no pattern has an
error, the budgets held), and the tree when, besides, the `match` covers every value or the `if let` can fail.
`BoundModule` and `BoundSnippet` carry the table to the lowering, which compiles each match from its tree (3.4).

**Usefulness.** Exhaustiveness and reachability use Maranget's usefulness algorithm ("Warnings for pattern matching",
2007) with its witnesses: a row is useful against a matrix if some value matches the row and no row of the matrix.

- W0004 on an arm, or on a top-level alternative of an arm, that is not useful against the unguarded arms before it
  and the alternatives before it in its arm: on the whole pattern when every alternative is unreachable, else on each
  unreachable alternative. `if let` patterns get the same check of their alternatives.
- E0269 on the `match` keyword when the true wildcard is useful after the unguarded arms; the witness, printed as a
  pattern (`Witness`), names a value no arm matches: a struct or variant with the fields that matter and `..`
  (`Outcome.Hit { critical: false, .. }`), `None`, `null`, `Direction.WEST`, the smallest uncovered `i32` of an
  interval, a cell of a Java class as `Hero _`, and `_` for any value (every `f32` and `string` value included).
- E0247 on the scrutinee of an `if let` whose pattern cannot fail: the true wildcard is not useful after it.

`PatternHeads` reads each bound pattern as a **head** of a column of a given type (`Head`: a wildcard, alternatives,
or a `Constructor` with argument patterns). `_` and a name are the true wildcard, except at the top of a pattern on a
nullable column, where they are the non-null constructor around a wildcard, since there they match only a value that
is not `null` ([language 8.2](../language/08-pattern-matching.md)); every other pattern on a nullable column but
`null` is the non-null constructor around itself. `string s` on a `string` column, and a type pattern naming the
column's class or a supertype of it, are wildcards. **Alternatives that cover everything** (they bind no name, and
either have an irrefutable branch or list a complete set of constructors with irrefutable arguments: `null | _` on a
`T?`, `true | false`, `Circle _ | Square _` on a sealed `Shape` of those two) are read as the true wildcard, so that
their expansion costs nothing; without this, a struct of 100 fields of `true | false` would exceed the budget. W0004
still checks each top-level alternative on its own (`true | false | true` warns on the third).

**Constructors per type** (`Columns`):

| Column type                  | Complete set                                     |
|------------------------------|--------------------------------------------------|
| `bool`                       | `true` and `false`                               |
| struct, `()`                 | its one constructor                              |
| sum type, `Option`, `Result` | every variant                                    |
| `T?`                         | `null` and non-null                              |
| the type of `null`           | `null`                                           |
| `i32`                        | the disjoint intervals the column's literals and ranges split `i32.min..=i32.max` into (`IntervalSplit`) |
| declared Java enum           | every constant, if scripts can see and write every one (a constant named with a keyword or a `$` counts as hidden); otherwise a wildcard is needed |
| declared Java class          | its cells, given a type pattern                  |
| `f32`, `string`, opaque type | never: a wildcard or a binding is needed         |

**Java class columns.** Type patterns overlap, so they are not constructors themselves; `ClassCells` splits a column
whose non-null type is a declared class or interface `D` into **cells**. `K` is `D` and every class a type pattern of
the column names that is a proper subtype of `D`; for each sealed class of `K` whose permitted subclasses are all
declared, those join `K` (the sealed closure; `ClassCells` sorts them by script name, since
`Class.getPermittedSubclasses` has no specified order); the cell of each class `C` of `K` holds the instances of `C`
that are not instances of another class of `K` below `C`, and an interface or abstract class whose sealed closure was
taken has no cell of its own. A permitted subclass that is not declared as a class, such as a record declared as a
struct (5.16), stops the closure, so the sealed type keeps its own cell and its witness is the sealed type (`Marker
_`). The cells form a complete set. A type pattern heads its row as the `Cell` of its class, and `Cell.covers` is the
subtype test, so specialising by a cell keeps exactly the rows that cover it and the wildcards; a row under test whose
head is a type pattern is specialised by every cell it covers or may match. A type pattern on an opaque column covers
nothing (its one cell only a wildcard covers). The precision is one-sided: a type pattern no cell admits is reported
unreachable only after another arm, and the analysis may miss a warning, never give a false one.

**No recursion per column.** The paper's recursion goes one level deeper per column consumed, and a matrix can have
far more columns than the type nesting limit allows levels (a struct of thousands of fields), so `Usefulness` keeps an
explicit stack of frames (alternatives, specialisations, the default matrix), each rebuilding its witness from its
child's. Only `PatternHeads` and `Witness` recurse, once per level of a type, which the nesting limit bounds.

**Decision trees.** `DecisionTreeBuilder` builds the tree of each match that covers every value and of each `if let`
that can fail, by Maranget's algorithm ("Compiling pattern matching to good decision trees", 2008) over a
`ClauseMatrix` of the same heads: the first row whose patterns are all wildcards is a leaf (a `GuardLeaf` going on
with the rows after its arm's when the arm has a guard); otherwise the leftmost column whose first row has a
constructor is tested, and replaced in place by its argument columns. 4.4 lists the nodes and the code each compiles
to. Arms are numbered by their index in the `match`; an `if let`'s block is arm 0 and its `else` a `Fail` leaf. The
builder too keeps an explicit stack of pending nodes rather than recursing, since a tree may be as deep as its
scrutinee has positions; only the binary search over `i32` intervals recurses, once per halving.

**Budget.** Matrices can grow exponentially, so the analysis has a budget of work (`PatternBudget`), counted in rows
scanned and pattern cells built: every matrix built from another charges the rows of the other it scans plus its own
cells (rows times columns), so that specialising a long column by each of its constructors counts even when nothing
is left to build, and tests a tree repeats on several paths count. That covers every specialisation, default matrix
and expansion of alternatives of the usefulness check and of the tree builder; the usefulness check also charges the
one-column matrices it starts from and the rows specialised for the row under test. A default matrix of the
usefulness check shares the tails of its rows, so it charges the rows it scans alone. One match may spend 1,600,000
units and a module or snippet 20,000,000 in total, what a match past its own budget spent counting toward the
module's. A match past its budget is E0276 on its scrutinee, alone: a match's diagnostics are held until its analysis
completes. Past the module's budget, E0276 is reported once, at the match that exhausted it, and no later match is
checked. Since the trees are built in the checker, under the same budget object, every E0276 comes from one phase. As
measured: a struct of `n` fields of `Option<bool>`, each matched by `Some(true) | Some(false) | None`, costs 1,239,942
units at `n = 10` (usefulness and tree) and passes the match budget at `n = 11`; a match of 450 `i32` literal arms
costs 407,704, and one of about 850 is the largest that fits; `Some(0 | 1 | ... | 1999)` is too complex.

An arm whose pattern has an error is left out of the analysis and its `match` is not checked for exhaustiveness; a
match whose scrutinee has the error type, or an `if let` whose pattern has an error, is not checked at all, so one
mistake gives one diagnostic. Nor is a match whose scrutinee has the type `never`, whose patterns are never tested.
