# Milestone 5: Collections and data layout — design

Milestone 5 gives scripts collections whose elements are stored as columns of primitive arrays. It delivers what the
brief lists for it:

1. **struct arrays in structure-of-arrays form**: `Array<T>` and `List<T>` of any element type, a struct or sum type
   stored as one primitive array per scalar, iterated by plain indexed loops over those arrays (sections 1, 4, 5);
2. **host-owned columns**: a host declares on its engine an `Array` of a struct whose columns each VM binds to the
   host's own primitive arrays, read and written in place by scripts (section 6);
3. **sum types in columns**: a tag column of `byte` plus the union of the variants' columns (4.1);
4. **lists and maps**: growable lists, insertion-ordered maps keyed by scalars and by structs of scalars (sections 1,
   4.4);
5. **the stale-handle rules**: no element reference outlives a statement except the `for var` alias, and what may
   change a collection while a loop runs over it or a call borrows it (section 3).

The language reference (`docs/language/09-collections.md` 9, the rows of `04-types.md` 4.1, `06-expressions.md` 6.3,
`07-statements.md` 7 and `16-grammar-summary.md` 16) and the design (`docs/design/04-data-layout.md` 4.2 and 4.3)
draft most of this. This document decides what they leave open and records where M5 departs from them (section 17
lists the departures); both are updated when the milestone is implemented (section 18).

**Scope.** Everything here builds on milestone 4's layouts (`internal.layout`), scalarisation, return registers,
expected types and lowering pipeline, which this document cites as "M4 *n*" for section *n* of
`docs/milestones/04-data-types/design.md`. Not in M5: operations that take a function (`removeWhere`, sorting,
searching), which need M6's lambdas (section 7); exporting collection-typed definitions across modules (M6); saving
collections and host-array opt-in saving (M7); budgets and size caps below the hard maximum (M8); inspection and
change notifications (M9); loops that span a coroutine suspension (M10). Section 16 lists them with their owners.
The counting rules, the cleanup handler and the pin stack are the riskiest part: the plan gives them three steps,
preceded by the two test-only checkers that are their main defence (13).

## 1. Types and syntax

### 1.1 Types

| Type          | Values                                                  | Storage (4.2)               |
|---------------|---------------------------------------------------------|-----------------------------|
| `Array<T>`    | a sequence whose length is fixed when it is made        | `ColumnStorage`             |
| `List<T>`     | a growable sequence                                     | `ColumnStorage`             |
| `Map<K, V>`   | keys mapped to values, iterated in insertion order      | `MapStorage`                |

`Array`, `List` and `Map` become supported predeclared names (`docs/language/03-lexical-structure.md` 3.2; E0237 no
longer lists them). Each takes exactly its type arguments (E0277 otherwise, `'Map' takes two type arguments, found 1`).

**Element types.** `T`, `K` and `V` may be any type a local can hold: `i32`, `f32`, `bool`, `string`, `string?`,
declared Java class types and their nullable forms, opaque types (inferred only, since they cannot be written),
structs, sum types, `Option`, `Result`, the vector types and `quat`, and collections. Not `()`: E0280 now reads `'()'
can only be a type argument of 'Option' or 'Result'`, so `List<()>` is an error and `Option<()>` is not. `never`
cannot be written, and a literal whose elements are all `never` needs an expected type (1.2), so no collection has a
`never` argument. A struct without fields (`struct Marker {}`) is an element type without scalars: its collections
have a length and no columns (4.1). M6's function types join the list with M6.

**Key types.** `K` is `i32`, `f32`, `bool`, `string`, `string?`, or a struct, sum type, `Option` or `Result` whose
scalars are all of those (nested at any depth). Anything else is E0283 (`'Hero' cannot be a map key: keys are i32,
f32, bool, string, string?, and structs and sum types made only of those`): Java references have no hash that does not
depend on identity, and a collection key would make a key changeable through another holder.

**Invariance.** Type arguments are invariant, as M4 3.2 made them for `Option` and `Result`: a `List<Hero>` is not a
`List<Entity>`, since storing an `Entity` into it would then be allowed. Literals take their element type from the
expected type instead (1.2).

**Nesting and recursion.** Collections nest freely: `List<List<i32>>`, `Map<string, Array<vec3>>`, a struct with a
`List` field, a `List` of such structs. A collection is one reference scalar in the layout of the type that holds it
(4.1), so it adds one scalar to M4's 127-scalar limit whatever its contents. Recursion through a collection is allowed,
since a collection may be empty: `struct Node { value: i32, children: List<Node> }` is valid, and E0257 (containment
cycle) is no longer reported for a cycle that passes through a collection; `Option<Node>` inside `Node` stays E0257.
The nesting limit (E0259, 32 levels) counts a collection as one level, and a type met again through a collection
(recursive data) is not counted again, so every walk over types stays bounded: inside a collection, a type that holds
the collection's holder in turn (of its strongly connected component) counts no level (plan, amendment 6). Walks
over recursive *data* are bounded by 5.3 and R6 (2.3).

### 1.2 Literals and creation

```
list-literal = "[" , [ expression , { "," , expression } , [ "," ] ] , "]" ;
map-literal  = "[" , ":" , "]" | "[" , map-entry , { "," , map-entry } , [ "," ] , "]" ;
map-entry    = expression , ":" , expression ;
```

A literal starting with an entry (`expression :`) is a map literal, otherwise a list literal; mixing the two forms is
E0116 (`a literal cannot mix list elements and map entries`). Literals are primary expressions; in a head expression
they need no parentheses, since `[` cannot start a block.

| Form                         | Type                                                                      |
|------------------------------|---------------------------------------------------------------------------|
| `[a, b, c]`                  | `List<T>`, or `Array<T>` when the expected type is an `Array`             |
| `[]`                         | the expected `List<T>` or `Array<T>`; E0262 without one                   |
| `["sword": 10, "shield": 5]` | `Map<K, V>`                                                               |
| `[:]`                        | the expected `Map<K, V>`; E0262 without one                               |
| `Array.filled(n, v)`         | `Array<T>` of `n` copies of `v`; `invalid argument` trap for `n < 0`      |
| `List.filled(n, v)`          | `List<T>`, likewise                                                       |

`Array.of` from the draft is not added: a list literal with an expected `Array` type does the same.

**Element types of literals** extend M4 3.4's expected types:

- The expected type of each element of a list literal is the element type of the literal's expected `List` or `Array`
  type; of each key and value of a map literal, `K` and `V`. Expected types flow on into the elements, so
  `let a: Array<Option<i32>> = [None, Some(2)];` and `let m: Map<string, List<i32>> = ["a": []];` work.
- Without an expected type, the element type is the type of the first element whose type does not need an expected
  type, and is neither `never` nor erroneous (M4 3.4's rule for branches); the other elements then have it as their
  expected type and must be assignable to it (E0210). Keys and values are inferred separately. A literal whose
  elements all need an expected type (`[None]`), or are all `never`, is E0262 on the literal (`the type of '[None]'
  cannot be inferred here; store it in a typed variable first`).
- `Array.filled(n, v)` and `List.filled(n, v)` pass their own expected type's element type to `v`; without one, `T` is
  `v`'s type. Arguments of collection members get the expected types of their parameters: `list.add(None)` on a
  `List<Option<i32>>`, `map[key] = None` and `list[i] = None` work.
- Each other operand keeps M4's rules: the other operand of `==` gives an expected type (`list == []`).

A map literal with a key written twice keeps the first position and the last value, as successive insertions do (1.3).

**Constants.** The empty literals `[]` and `[:]` are constant expressions (`docs/language/05-declarations.md` 5.2), so
`struct Bag { items: List<i32> = [] }` and `const none: Map<string, i32> = [:];` are valid. They never allocate: an
empty literal is the installation's immortal empty storage for its element layout (2.4). A non-empty literal and
`filled` are not constant expressions (E0226, whose message gains `collection literals with elements are not
constant`).

### 1.3 Members and indexing

Indexing is the postfix operator `[]` of `docs/language/06-expressions.md` 6.1 (precedence 13). Indices are `i32`
(E0210 otherwise); indexing any other type is E0288 (`cannot index a value of type 'string'`), Java arrays included,
which stay opaque (`docs/language/10-java-integration.md` 10.2).

**Arrays and lists.** `c` is either, `array` an `Array<T>`, `list` a `List<T>`.

| Member                   | Result      | Meaning                                                                   |
|--------------------------|-------------|---------------------------------------------------------------------------|
| `c.length`               | `i32`       | the number of elements                                                    |
| `c[i]`                   | `T`         | element `i`; `index out of bounds` unless `0 <= i < length`               |
| `c.get(i)`               | `Option<T>` | `Some` of element `i`, or `None` outside `0..length`                      |
| `c[i] = v`, `c[i] op= v` | —           | writes element `i`; `c[i].f = v` writes a field of it (1.4)               |
| `array.toList()`         | `List<T>`   | a list of the same elements                                               |
| `list.toArray()`         | `Array<T>`  | an array of the same elements                                             |
| `list.add(v)`            | —           | appends `v`                                                               |
| `list.insert(i, v)`      | —           | inserts `v` before element `i`; traps unless `0 <= i <= length`          |
| `list.removeAt(i)`       | `T`         | removes element `i`, shifting the later ones down; returns it             |
| `list.swapRemove(i)`     | `T`         | removes element `i`, moving the last one into its place; returns it       |
| `list.removeLast()`      | `Option<T>` | removes and returns the last element, `None` when empty                   |
| `list.clear()`           | —           | removes every element                                                     |

**Maps.**

| Member                   | Result      | Meaning                                                                   |
|--------------------------|-------------|---------------------------------------------------------------------------|
| `map.length`             | `i32`       | the number of entries                                                     |
| `map[key]`               | `V`         | the value of `key`; `key not found` trap when absent                      |
| `map.get(key)`           | `Option<V>` | `Some` of the value, or `None`                                            |
| `map.contains(key)`      | `bool`      | whether `key` is present                                                  |
| `map[key] = v`           | —           | replaces the value of `key`, keeping its position, or appends an entry    |
| `map[key] op= v`         | —           | updates the value of a present key; `map[key].f = v` a field of it        |
| `map.remove(key)`        | `Option<V>` | removes the entry and returns its value, or `None`                        |
| `map.clear()`            | —           | removes every entry                                                       |

`length` is a field (no parentheses) and the other members are methods, as for strings; an unknown member is E0230.
Reading `map[key]`, or updating it with `op=` or through a field, traps with `key not found` when the key is absent;
`get`, `contains`, `remove` and `map[key] = v` never do. Methods that change a collection (`add`, `insert`, the
removals, `clear`, and assignments through `[]`) need a place (1.4): on a `let` local or a parameter they are E0216
(`cannot change 'items' because it is a 'let' variable`), and on a value that is not a place (`make().add(1)`) E0284
(`'add' changes its collection, so it needs a variable or field that can be assigned`). Keys follow the identity rule
of `docs/language/06-expressions.md` 6.3: every NaN is one key, `-0.0` and `0.0` are two, and `null` is one `string?`
key.

`removeWhere` (draft 9.2) is not an M5 member (E0230 until M6, section 7). Neither is sorting, which
`docs/language/06-expressions.md` 6.3 announced for M5: a sort without a comparator covers scalar lists only, so
`sort()` and `sortBy` come together in M6.

### 1.4 Places and evaluation order

`docs/language/07-statements.md` 7's places gain elements: a place is a name or a field of a place (M4), or **an element
`c[i]` or map value `m[k]` of a place**, at any depth: `squads[i].members[j].hp -= 1`. An element of a collection held
in a `let`, a parameter, `self` or a constant is not a place (E0216), and a host array's elements are places although
the host array itself is not (6.3).

Order of evaluation for `place = v`, `place op= v` and the changing methods, which every trap position follows:

1. the indices and keys along the place's path, left to right, each once;
2. for `op=`, the current value of the place, with its index or key checked (`index out of bounds`, `key not found`);
3. the value `v` and the method's arguments, left to right;
4. the place is **resolved** from its root: each collection on the path is checked (a borrowed one traps, 3.1 rule 5)
   and made unique (2.4), and indexed with the values of step 1, its index or key checked again (step 3 may have
   shortened it);
5. the store, or the method's change.

So a value whose evaluation changes the collection (`list[0] = { list.clear(); 5 }`) is stored into the collection as
it is after that change, here trapping with `index out of bounds`, and every index is evaluated exactly once. Between
steps 3 and 4, every collection the value and the arguments hold is retained (2.6), so a value that contains the
place's own storage (`n.children.add(n)`) is stored into a copy, never into itself.

**Reads are left to right**, as every expression is (`docs/language/06-expressions.md` 6.7): `ys[f()]`, `m.get(k())`
and `c.contains(x)` read their collection, then their indices, keys and arguments; when one of these can change the
collection, it is protected from its read (R3, 2.6). So `ys[f()]` reads the `ys` that `f` found, and
`stack[popIndex()]`, where `popIndex` removes the last element and returns its index, reads the old top, as in Java.
Only places resolve their path after the value (step 4): a change goes into the collection as it is when it is made.

### 1.5 `for` loops

```
for-statement = "for" , for-variables , "in" , head-expression , block ;
for-variables = [ "var" ] , loop-name | loop-name , "," , [ "var" ] , loop-name ;
loop-name     = identifier | "_" ;
```

| Form                          | Over          | Variables                                                       |
|-------------------------------|---------------|-----------------------------------------------------------------|
| `for i in a..b`, `a..=b`      | range         | M1's range loop, unchanged                                      |
| `for e in c`                  | array, list   | `e` an immutable copy of each element in turn                   |
| `for i, e in c`               | array, list   | also `i`, the element's index                                   |
| `for var e in c`, `for i, var e in c` | array, list | `e` an **alias** of the element (3.1)                     |
| `for k, v in m`               | map           | each key and its value, in insertion order                      |
| `for k, var v in m`           | map           | `v` an alias of the value; keys are never aliases               |

`_` takes no variable (`for _, v in m`, `for i, _ in c`). A loop over a value that is neither a range nor a collection
is E0228 (`cannot iterate over a value of type 'string'`, M1's code, whose description loses its M1 restriction). A
wrong variable list is E0287: `a map is iterated with two variables: 'for key, value in map'`, `a range has one loop
variable`, `'var' applies to the element: write 'for i, var e in c'`, `a range's variable cannot be 'var'`. Loop
variables are immutable (E0216) except a `var` alias, which is a place, as are its fields. `for var` needs its
collection to be a place (1.4): `for var e in make()` and `for var e in items` on a `let` are E0284 (`'for var' changes
the elements it iterates, so it needs a variable or field that can be assigned`), or E0216 for a `let` or a
parameter. Index and key variables are `i32` and `K`.

The collection is evaluated once, before the first iteration. `break`, `continue` and `return` work as in any loop.
What a loop sees when its collection changes while it runs is section 3's subject.

### 1.6 Equality and text form

`==` and `!=` (`docs/language/06-expressions.md` 6.3) are defined on two collections of the same type when the element
types (keys and values for maps) have `==`: arrays and lists compare their lengths, then their elements in order with
the element type's own `==` (IEEE for `f32`, so a list holding NaN is not equal to itself); maps are equal when they
have the same keys (by the identity rule) with equal values, in any order, so two equal maps can have different text
forms (their insertion orders differ), which the language reference states. Unlike M4's struct `==`, a collection
comparison stops at the first difference: no user code runs in an equality (operators cannot define `==`), so this is
not observable. A struct or sum type holding a collection compares it with this rule, as a field.

Text form (`docs/language/06-expressions.md` 6.10), defined when every element (key and value) type has one:
`[1, 2, 3]`, `[]`, `["sword": 10, "shield": 5]` in insertion order, `[:]`. A `string` element is written as a string
literal would be: in double quotes, with `\\`, `\"`, `\$`, `\n`, `\r`, `\t`, `\0`, and `\u{X}` for any other code
point below `U+0020` and for `U+007F`; a `string?` element that is `null` is written `null`. Other elements use their
own text form (`[vec2(1.0, 2.0)]`), structs and sum types through their `toString`. So `List<Option<i32>>` has no text
form, as `Option<i32>` has none (E0205 and E0232 as in M4).

Equality and text forms of recursive data go as deep as the data: past the VM's call depth, they trap with `call
depth exceeded` (5.3), never with a JVM error reaching the host.

### 1.7 Patterns, `Option` and `Result`

A collection is matched only by `_` and a name; the pattern analysis treats a collection column as one without
constructors, as it treats an `f32` column without literals (M4 4.6), so a name or `_` covers it. Any other pattern on a
collection type is E0210 (`expected a value of type 'i32', found 'List<i32>'`), and `[a, b]` in a pattern is E0111
(`expected a pattern, found '['`): there are no list patterns. A struct or variant pattern binds a collection field by
name (`Squad { members, .. }`), as a copy (2.1). `Option` and `Result` hold collections like any value
(`Option<List<i32>>`), and `get`, `removeLast` and `remove` return `Option`s of copies.

## 2. Value semantics

### 2.1 The rule

Arrays, lists and maps are **values**, as M4's structs are: assigning one, storing it in a field, an element or a map
value, returning it, binding it in a pattern, and (M6) capturing it give an independent value; changing one never
changes another. A parameter holds the value passed in for the whole call, whatever the callee does to the variable
it came from, and a loop without `var` iterates the value its collection had when the loop began.

Two constructs are not values, and both are visible where they are written: a `for var` alias is the element itself
(3.1 rule 2), and in the body of a `for var` loop a loop over a collection it pins reads it as it is now (rule 4).
When value semantics would need a copy of a collection that a `for var` loop is changing, the collection is **lent**
instead, and any change to it during the loan traps (rule 5), or, for a write through the alias in a later operand,
does not compile (E0289): the program computes what it would with a copy, or stops. Host arrays add one more case:
the host's own writes, which every reader sees when it reads (6.3).

The implementation shares storage and copies only when a shared storage is about to change (**copy-on-write**), so a
collection held in one place and changed there is never copied. Copies are never observable: only their cost, which
reference counts make exact and deterministic (2.3).

### 2.2 Representation

A collection value is one reference scalar (M4 7.1): a `ColumnStorage` for arrays and lists, a `MapStorage` for maps
(4.2), runtime support classes whose instances are VM data. It is held:

| Where                                | As                                                                            |
|--------------------------------------|-------------------------------------------------------------------------------|
| a local, a hidden local, a parameter | one JVM local of the storage class, as any reference scalar (M4 7.2, 7.3)     |
| a returned value                     | the JVM result or a reference return register (M4 7.4)                        |
| a module variable                    | a `ReferenceCell` (design 5.2), one per collection scalar of the variable     |
| a struct field                       | the field's scalar, wherever the struct is held                               |
| a variant's field                    | a reference pool slot of the storage class (M4 7.1), `null` in other variants |
| an element of another collection     | an entry of an `Object[]` column of that collection (4.1)                     |
| a host array                         | a `ColumnStorage` of the VM, wrapping the arrays the host bound (6)           |

Global variables of collection types cannot be defined by the host in M5 (`ScriptType` has no collection tokens), and
exported functions taking or returning collections are not callable from the host (section 9). A storage holds no
reference to generated classes (until M6's function values, section 16), so collections never keep a unit from
unloading, and they are the VM's state as the brief requires.

### 2.3 Reference counts

Each storage has three `int` counters: **holders**, the exact number of counted references to it; **pins**, the
number of running `for var` loops whose path passes through it, plus one permanent pin of a host array (3.2); and
**lends**, the number of running loans (3.2).

**Counted references.** Exactly these hold a count of one each:

1. a module variable's cell, per collection scalar;
2. an entry of a collection column of a storage: an element, a map value, or a collection field nested in one;
3. a counted local (5.4 rule 6): a named local (`let` or `var`), a pattern binding, the variable of a live loop
   (3.1 rule 4) during an iteration, and a hidden local holding an owned value;
4. a counting protection on the VM's pin stack (R3, 3.2);
5. the VM's reference to the storage of each host array (6);
6. from M6 and M10, a function value's capture and a coroutine frame's slot (section 16).

**Owned and borrowed values.** The lowering classifies each collection scalar of each value an expression produces.
**Owned** values carry one count and are held by a counted local from their production until they are moved or
released: a literal; a `filled`, `toList` or `toArray` result; a call's result; an element that `removeAt`,
`swapRemove`, `removeLast` or `remove` took out; a construction of a struct, a variant, `Some`, `Ok` or `Err` (which
retains its borrowed fields at their reads, 2.6); the value of a block, `if`, `match` or `if let` (which retains a
borrowed branch value before the branch's locals end, 2.6); the projected field of an owned compound value (the
projection releases the others); a **read through a temporary source**: an element, map value or `get` result (and
any field of one) read through an owned value, or through a storage protected only for that read (1.4), whose
collection scalars the read retains (R1) before its source is released (R4) or its protection undone; a `retain`'s
result. **Borrowed** values carry no count: any other read of a local, parameter, `self`, module or global variable,
field, element, map value or alias, and the `Option` that `get` returns from them.

**The coverage rule.** A borrowed reference is live from its read to its last use. *If any code between those points
can release, overwrite or change in place the source it was read from (another operand with an effect, a call that
runs script code when other code can reach the source, the end of the source local, owned temporary or protection,
or the operation's own change of a place), the reference is protected at its read (R3), or retained at its read
(R1).* Section 2.6 applies the rule to every construct of the language.

**Operations.** All are static runtime methods that accept `null` (an unused sum-type slot) and do nothing for it.

- **R1. Retain and move.** A value stored into a counted reference is **moved** if owned: the source local is set to
  `null` in the same step, so that it is never released twice. If borrowed, it is **retained**: `holders` is
  incremented, or, if the storage is pinned, a copy (2.4) is taken instead, so that a pinned storage never has a
  second holder. `filled(n, v)` retains `v` (or copies it once, if pinned) and then counts `n` holders of the result.
- **R2. Overwrite.** Overwriting a counted reference stores the new value first and releases the old one after (after
  the replacement check, 5.4).
- **R3. Protection.** A borrowed operand is **protected** from its read to the end of the operation it belongs to
  when, between those points, code could change its source:
  - read from a `let` local, a parameter, `self`, or a hidden local holding an owned value: never protected (the
    owned value itself lives until its use ends, R4; what is read *through* it is retained at the read instead);
  - read from a `var` local: protected when later code of the operation **changes that local**: an assignment,
    compound assignment, changing method, or element or field write whose place is rooted at the local, at any depth,
    or a `for var` whose place is rooted at it (a static test: no callee reaches the caller's locals; W0007's
    "changes" is the same set);
  - read from any other place (module or global variable, a field, element or map value of one, an alias): protected
    when later code of the operation has an effect on a place that is not one of its function's locals, or the
    operation itself can run script code (a call of a function, method or operator; a text-form helper calling
    `toString`, 5.3). The effects, the same for a loop body (5.2; M4 7.5 rule 1), are: a call of any kind, an
    interpolation or a compound `==`, a text form whose elements have a script `toString`, and a store, a changing
    method or a `for var` whose place is a module, global or Java variable or field, or is rooted at one or at an
    alias. Arithmetic, conversions, constructions, literals and reads change nothing such a source
    reaches: `cells.get(Cell { x: i % 40, y: i / 40 })` reads `cells` unprotected (plan amendment 74).

  A hidden local holding a borrowed value (M4 7.5 rule 1 spills module variables and elements into them) takes the
  protection of the place it was read from, applied at that read. The operations are those of 2.6; that of an index
  or member read ends with the read (1.4), that of a scrutinee when an arm is chosen (2.6). Protecting increments
  `holders`; if the storage is pinned, it **lends** it instead (3.2). Either way it is a pin-stack entry, undone when
  the operation ends; undoing a counting protection is a release (R6 included, when it was the last holder).
- **R4. Consume.** An owned value used without being stored is released when its use ends: a read through it (an
  index, `get`, a member, a field projection) right after the read, once the read's collection scalars are retained;
  a call's argument after the call's register reads (M4 7.4); an operand of `==`, a text form or an interpolation
  after the operation; a loop's collection at the loop's exits; a scrutinee once an arm is chosen and its bindings
  are made, or when an `if let` fails (2.6); a discarded value (`let _ =`, an expression statement) at once.
- **R5. Release points.** A named local or binding is released right after the last statement of its declaring block
  that mentions it, where a statement includes everything nested in it (a loop or an `if` counts as one statement), or
  at the exit that leaves its block first. A hidden local holding an owned value is released only by its consumer
  (R4) or by an exit that leaves it (2.6), unless a store moves it (R1). The variable of a live loop is retained at
  the start of each iteration and released at its end and at every exit; the variables of other loops are borrowed,
  covered by the loop's protection or its immutable or owned source.
- **R6. Storage contents.** Copying a storage retains each entry of its collection columns (R1), so an entry that is
  pinned itself (the next collection on a `for var` path, when R1 copies a pinned storage) is copied in turn, and a
  pinned storage keeps one holder. A storage whose `holders` falls to 0 releases its collection entries; removing,
  clearing and overwriting elements release the collections they held, except those a removal returns (they move to
  its owned result). The release of nested data walks a work list kept in the storages themselves (4.2), so it
  neither recurses nor allocates.
- **R7. Immortal storages.** Immortality is a **flag** of the storage, part of its state, never inferred from
  `holders`: an installation's empty storages (2.4) are created with it, and a retain that would bring `holders` to
  `Integer.MAX_VALUE` sets it. An immortal storage keeps `holders` at `Integer.MAX_VALUE`, so `isShared` needs no
  other test and every change detaches it; retains, releases and protections change nothing; the recount and M7's
  loader leave it as it is. A program reaches saturation only by holding that many references (`Array.filled` of a
  collection twice at the maximum length); it then copies that storage at each change, correct and costly.
- **R8. Order of effects.** Every runtime method and every emitted sequence is ordered so that a JVM `Error` thrown at
  any call or allocation inside it (a `StackOverflowError`, an `OutOfMemoryError`) leaves storages consistent and
  counts too high, never too low: it allocates everything before changing anything (growth, compaction, detach); it
  retains or copies before it stores; it stores into the holder before it releases what the holder held (a detach
  publishes the copy, then releases the original); it writes a new element's or map entry's columns before the call
  that publishes it (4.3, 4.4); it records a pin-stack entry before incrementing the counter the entry undoes, the
  increment being the method's last action, with no call or allocation between; and it pops an entry before undoing
  it, so that an `Error` inside the undo's release cannot make an outer unwinding undo it again.

**Invariant.** For every mortal storage, `holders` equals the number of its counted references; every borrowed
reference is covered by a count, a pin or a loan that outlives its last use; and **no storage is reachable from
itself**. So `holders` at most 1 at a change means that the place being changed is the only reference, and a copy is
made exactly when another reference exists. Counts are a function of the VM's state: two VMs in the same state make
the same copies, whatever their histories, which M7 and M8 rely on (section 16).

No cycle can form, because an edge between storages is made only by a store, and a store retains its value before it
resolves its place (2.6, "changes of places"): if the place's path contains a storage reachable from the value, the
first such storage on the path has a second holder through the value (or a pinned one would have been copied by the
retain), so resolution copies it and every storage after it on the path, and the store goes into a fresh storage the
value cannot reach. Storages are created without edges to themselves, so none ever reaches itself.

**Traps and errors.** A trap keeps the invariant: the cleanup handler of each frame releases its counted locals (5.4
rule 6), and the host entry unwinds the pin stack (3.2). A JVM `Error` that is not a trap crosses frames without running
their cleanup, which by R8 leaves counts too high and storages consistent; so does `call depth exceeded` before M8,
which the host entry makes from a `StackOverflowError`. In both cases the host entry marks the VM's counts **dirty**;
the next outermost host entry, or a save, first **recounts**: a walk from the roots (installed units' cells, host
arrays' storages; M6 and M10 add theirs, 16) with an explicit work list sets every reachable mortal storage's `holders`
to the number of references found, `lends` to 0 and `pins` to 0 (1 for host arrays), leaves immortal storages as they
are (R7), and neutralises the entries beyond each script-owned storage's length (an element written but not published,
R8). This is the walk M7's loader and the test oracle of 13 use; it costs nothing until an `Error` happens. Between the
`Error` and the recount, extra `holders` cost copies, never a wrong result; `pins` and `lends` stay exact, since their
entries are pushed and popped with no call or allocation between the stack's change and the counter's (R8).

**What it costs.** Reading a collection never touches a counter: `enemies.length`, `enemies[i].hp`, a loop over a
local, passing a local. A counter changes when a reference is stored or dropped, or protected across code that could
change its source. A collection held in one place and changed there is never copied, including when functions read it
into locals each frame, as long as those locals' last mention comes before the change (R5):

```
fn update() {
    let es = enemies;          // holders 2
    for e in es { ... }        // last mention: es is released after this loop
    enemies.add(spawn());      // holders 1: no copy
}
```

A local mentioned after the change keeps its old value, which costs one copy, as value semantics requires. A function
that returns a changed copy of its parameter (`fn grown(xs: List<i32>) -> List<i32> { var ys = xs; ys.add(1); ys }`)
copies the whole collection at each call, since the caller still holds the argument; the copy-free styles are to
change the module variable directly or to use `for var` (section 16 records the later options).

### 2.4 Copy-on-write

**Resolving a place** for a change (1.4 step 4, the start of a `for var` loop, 3.1) walks its path from the root. For
each collection on it: read the storage from its holder; if it is lent, trap with `collection is borrowed` (3.1 rule
5); if `holders > 1`, **detach**: make a copy, store the copy in the holder (the copy has `holders` 1), and release the
original (R8's order); then go on into the (now unique) storage's element. The copy is shallow: each collection entry
is retained (R6), so a list of lists is copied one level at a time, as each level is changed; a detached storage is
shared, so neither it nor its entries are pinned (only R1's copy of a pinned storage meets pinned entries, R6).

A detach made for a change gives the copy the original's capacity, so that an `add` after it does not grow again; the
copy of a host array has exactly its length. The **empty storage** of an empty literal (1.2) is immortal (R7), so its
first change detaches it like any shared storage; there is one per element layout per installed unit, created when the
unit is installed in a VM (8.4).

**`toList` and `toArray`** share their storage (a retain): an array and a list with the same elements have the same
columns, and only the static type says which operations apply.

### 2.5 What allocates

Element reads and writes, `length`, `get`, `contains`, map lookups and updates of present keys, iteration of every
form over an unshared or pinned storage (a `for var` over an empty collection included, 5.2), counting, protections
and loans **never allocate**. Allocation happens only in runtime support methods of the storage classes, each of which
is an allocation point for M8 (section 16):

| Allocation point                           | Allocates                                                       |
|--------------------------------------------|-----------------------------------------------------------------|
| a non-empty literal, `filled`              | a storage and its columns at exactly the length                 |
| growth (`add`, `insert`, map insertion)    | columns of double the capacity (4.3)                            |
| a detach, a retain of a pinned storage     | a storage and its columns                                       |
| map index growth and compaction            | the index, hash and removal arrays (4.4)                        |
| a text form                                | the strings and a `String[]` of the element texts               |
| the VM's pin stack                         | its arrays, doubled when a depth is first reached (3.2)         |

A retain of a pinned storage happens on a store, and also at each iteration of a live loop whose variable holds a
collection that an enclosing `for var` pins (`for var m in squads[i].members { for s in squads { use(s.members) } }`
copies `members` when `s` reaches `squads[i]`). `removeAt`, `swapRemove`, `removeLast`, `remove` and `clear` never
shrink storage.

### 2.6 How each construct meets the coverage rule

The constructs of the language reference's chapters 5 to 8 that read, hold, move or store a collection reference, and
how each meets 2.3's rule:

- **Declarations** (`let`, `var`, `let _ =`; 5.1). The initialiser is read last, then stored: moved if owned,
  retained if borrowed (R1); `let _ = e` consumes it (R4). The local is released at its last mention (R5).
- **Changes of places** (assignment, `op=`, the changing methods; 1.4). Every borrowed collection scalar of the value
  and the arguments is **retained** (R1) after step 3 and before step 4 resolves the place, so a value holding a
  storage of the path makes it shared and resolution copies it (2.3's acyclicity); step 5 moves them. The current
  value read for `op=` is an operand of the operator call (R3). Replacement check and release: 5.4 rule 3.
- **Reads through `[]` and non-changing members** (`c[i]`, `c.get(i)`, `m.contains(k)`; 1.4). An operation whose
  operands are the collection, then its indices, keys and arguments. Read from a place, the collection is protected
  by R3 until the read when one of these can change it; read from an owned temporary (`make()[i]`, `make().items[0]`),
  it is released by R4 right after the read. Either way the source is covered only for the read, so the read retains
  its result's collection scalars (2.3), owned wherever they go: an operand, a scrutinee, a loop, a further read
  (`make()[0][0]`). Any other read from a place is borrowed.
- **Calls** (functions, methods with `self`, operator definitions, `print`, conversions, host functions). Arguments
  are operands of the call, left to right: borrowed ones are protected by R3, owned ones held in counted hidden locals
  and released after the call's register reads (R4). The callee's parameters and `self` are uncounted, covered by the
  caller's local, protection or owned local for the whole call.
- **Constructions and literals** (structs, variants, `Some`, `Ok`, `Err`, list and map literals). Each borrowed
  collection field, element, key or value is retained at its read (R1), not at the end, so later operands cannot change
  it; the result is owned. A pinned collection is copied by that retain (3.1 rule 5).
- **Interpolation and `==`**. Operations under R3: a collection part or operand read from a source that a later part
  or operand can change is protected; a text form whose elements have a script `toString` runs script code (5.3).
- **Block, `if`, `match` and `if let` values** (6.6, 8.1, 8.4). Each branch that completes stores its value into the
  construct's counted result local (owned, retained if borrowed) before the branch's own locals and bindings are
  released; a `never` branch stores nothing. The value is owned; a pinned branch value is copied (3.1 rule 5). A block
  that only holds a value, without statements (`{ xs }`), is that value itself: read from a place, it is an operand
  protected as the read is (R3; plan amendment 83).
- **Scrutinees, bindings and guards** (8.1, 8.4). A scrutinee is an operand of its `match` or `if let`, an operation
  whose later code is its patterns and guards and which **ends when an arm is chosen** (its pattern matched and its
  guard succeeded): a scrutinee read from a place is protected only when an arm has a guard (R3; plan amendment
  25), undone (`unwindTo`) at the choice, and an owned one is released then, once the arm's bindings are made (R4).
  Bindings are counted locals, retained when made and released when their guard fails or at their last mention, so
  the arm's body needs nothing more: `if let Some(_) = groups.get(id) { groups[id].add(x); }` neither copies nor traps.
- **Loops** (1.5, 7). A `for var` resolves and pins its place (5.2); its alias is a place, not a reference. A loop
  without `var` is an operation whose later code is its body: its collection is protected by R3 (counted or lent),
  except an owned value (a read through a temporary source included) or immutable local, and except a live loop (3.1
  rule 4), which is covered by the pin of the enclosing `for var`. Its variable is borrowed from the covered storage,
  or counted per iteration in a live loop (R5). `while` conditions and range bounds are ordinary operands.
- **Writes through an alias inside an operand.** Alias writes are plain column stores that check no counter, so a
  loan cannot see them. In the body of a `for var` loop, an operation in which an operand reads a collection on the
  loop's **whole path** and a later operand writes through that loop's alias is E0289 (`'x' is written in an operand
  after 'xs', which its loop iterates, was read: compute that operand in a 'let' first`), the indices and keys of a
  read included (`xs[{ x += 1; 0 }]`). The whole path of a loop whose place is rooted at the alias of an enclosing
  `for var` is that place with the alias replaced by the enclosing loop's whole path and its element (`for var row in
  grid { for var x in row { ... } }` iterates `grid[i]`), so the inner alias's writes reach every collection on the
  way, at any depth of nesting (plan amendment 81). A `match` is such an operation: its scrutinee is its first
  operand and each guard a later one (amendment 82). A block that only holds a value (`{ xs }`) is the read it holds,
  for E0289 and for R3 alike (amendment 83). Indices and keys of the read and of the path are compared as possibly
  equal. Rule 4's live loops are not operands: their body sees the alias's writes.
- **`return`, `break`, `continue`** out of loops, statements and operands (5.3, 6.6). A returned value is evaluated
  into counted hidden locals (owned); then everything the jump leaves is released or undone, innermost first: counted
  locals and bindings, the owned hidden locals of the statements and operands it leaves, and the pin-stack entries of
  the loops and operations it leaves (by `unwindTo` the depth recorded at the outermost one, 3.2); then the return
  registers are written. A `return` inside an argument (`f(log, { if c { return; } 1 })`) thus ends `f`'s protections.
- **Return registers** (M4 7.4). An owned value in flight: nothing runs between the callee's writes and the caller's
  reads, and the caller moves the read scalars into counted hidden locals at once.
- **Module variables** (5.1). Cells are counted references (2.3 item 1); initialisers return owned values, moved in.
- **Constants and field defaults** (5.2, 5.4). Only empty literals: immortal storages, never counted.
- **Expression statements** (7). A discarded owned value is released (R4).
- **Snippets** (11.2). Compiled like functions, under the same rules; their value is never a collection (E0279).
- **Host entries** (5.6). No collection crosses; each entry records the pin-stack depth, unwinds it when a throwable
  leaves, and marks the counts dirty for an `Error` (2.3).

## 3. Element access and stale handles

### 3.1 The language rules

1. **No element reference outlives its statement.** `c[i]` and `m[k]` name an element for the duration of the
   operation they are part of, and are resolved again at every use. An index or key is a plain value: it never goes
   stale, it can only be out of range (`index out of bounds`) or absent (`key not found`).
2. **`for var` aliases.** The variable of `for var e in c` (and `for i, var e in c`, `for k, var v in m`) is the
   element itself for the body of one iteration: reading `e.hp` reads the element, `e.hp -= 1` writes it, at once. A
   `for var` loop makes its collection unique (2.4) and **pins** it for its duration, together with every collection
   on the path of its place (`squads[i].members` pins both `squads` and that `members`).
3. **A pinned collection cannot change its length or be replaced.** While pinned: `add`, `insert`, `removeAt`,
   `swapRemove`, `removeLast`, `clear`, a map insertion of a new key and `remove` on it trap with `collection modified
   during iteration` before changing anything; so does any write that would replace it in its holder (an assignment
   to its variable or field, the overwrite of the element or map value that holds it). Writing its elements, and
   replacing values of present map keys, is allowed and goes into the same storage.
4. **The body of a `for var` reads what it pins as it is now.** A loop without `var` written in the body of a `for
   var` loop (in the same function, not in the functions it calls) over a collection that loop pins iterates it
   **live**: it reads each element as it is when it reaches it, so it sees the writes made through the alias, and its
   loop variable is a copy of the element made at the start of each iteration. This is the n-body loop:
   `for var a in bodies { for b in bodies { a.velocity += force(a, b); } }`, which neither copies nor traps. The rule
   is lexical: moving the inner loop into a function that receives `bodies` makes it a loan (rule 5), so a write
   through the module variable inside that function traps; chapter 9 shows both forms. A collection reached through
   elements is covered when its indices are literals or locals (`squads[0].members`, `grid[k]`); through any other
   index (`grid[k + 1]`, `grid[next()]`) the loop iterates a copy of that element made at its start (R1).
5. **Elsewhere, a pinned collection is lent, never shared.** Where R3 protects a pinned collection read from a place, it
   is lent for the operation instead of counted: as an argument of a call (itself, or held in a struct, `Option` or
   variant read from a place), as the collection of a loop without `var` that rule 4 does not cover, and as any other
   protected operand. Where R3 protects nothing (a `var` local the operation does not change, a loop body without
   effects), nothing can change it during the operation, and it needs neither a loan nor a copy. While lent, any change
   to it, or to a collection inside it, traps with `collection is borrowed`: element writes, changing methods and
   assignments through any place, and the start of a non-empty `for var` loop over it (an empty one changes nothing,
   5.2); a host's `bind` and `setLength` throw (6.2). A write through an alias in a later operand of the operation that
   lent it is a compile error instead (E0289, 2.6). So the callee, the loop or the operation sees exactly what a copy
   would hold, or the program traps; no copy is made. **Storing a pinned collection copies it** (R1): into a local, a
   field, an element, a cell, and into every owned temporary: a construction or literal holding it, a block, `if`,
   `match` or `if let` value, a return value, a read through a temporary source, and a live loop's variable (2.5). In
   the body of `for var e in enemies`, `nearest(enemies, e.pos)` lends `enemies`, while `nearest(if flee { allies } else
   { enemies }, e.pos)` and `pick(Context { all: enemies, me: e.id })` copy it at each iteration.
6. **A `for` loop without `var` iterates a value**: the collection as it was when the loop began (rule 4 aside).
   Changing the collection's variable during the loop (adding, removing, writing elements, assigning it) changes the
   variable, not what the loop iterates, and is allowed: the first such change copies the storage once (2.4); on a
   pinned collection, the loop holds a loan and the change traps (rule 5). The loop variable is a copy of the element
   made at the start of each iteration.
7. **Statically visible conflicts are diagnosed.** In the body of a `for var` loop (its own statements, not the
   functions they call), a changing method or an assignment whose target is the loop's place, or a place on its path,
   is E0285: `cannot change the length of 'enemies' while a 'for var' loop iterates it`, `cannot assign 'enemies' while
   a 'for var' loop iterates it`. A target is on the path when it names the same root and the same fields, and each of
   its indices or keys is the same immutable local or the same literal as the loop place's; any other target is checked
   at run time by rule 3. In the body of a loop without `var`, a change (R3's set: a write, a changing method or a
   `for var`) whose target is the loop's place, on its path or inside it (by the same comparison) is warning W0007
   (`the loop iterates the value 'enemies' had when it began, and its body changes 'enemies': write 'for var' to change
   elements in place`): the change copies the whole collection (rule 6) or traps (rule 5), and
   `for i, e in list { list.removeAt(i); }` removes by stale indices.

These rules make a stale handle impossible by construction: an alias exists only while its storage cannot be
reallocated, shifted, detached or changed by anyone who borrowed it, and every other access names its element afresh.
And no function's result depends on what its callers' loops do: a callee computes what it would with copies, or traps.

### 3.2 Pins, loans and the pin stack

Rule 3's checks are `pins > 0` tests in the runtime methods that change length (`collection modified during
iteration`) and in the **replacement check** the lowering emits before overwriting a place holding collection scalars
(5.4); rule 5's are a `lends > 0` test in place resolution (2.4), in the replacement check (tested first) and in `pin`.

The VM owns a **pin stack** (`PinStack`, reached through a linkage entry, 8.4) holding every pin, loan and counting
protection of the running calls, so that a trap can undo them:

- `depth()`, read into a hidden `int` local when a loop or an operation that will push entries begins;
- `pin(storage)`, once per collection on a `for var` loop's path, root first, after the loop resolved its place:
  traps with `collection is borrowed` if `lends > 0`, else pushes the storage and then increments `pins`;
- `protect(storage)`, for an operand R3 protects and for a loop without `var` that needs it (5.2): pushes the storage
  with the counter it will increment, then increments `lends` if `pins > 0` (a loan), `holders` otherwise (a counting
  protection);
- `unwindTo(depth)`, at every end of that loop or operation (its end, and every `break`, `continue` or `return` that
  leaves it, from its body or from inside one of its operands; 5.4 rule 4): pops entries down to the recorded depth,
  undoing each after popping it (R8): `pins` or `lends` decremented, a counting protection released (R6 included,
  when it was the last holder).

Each push grows the stack's arrays first and increments its counter last (R8), so an entry exists for every
increment. A storage cannot become pinned while a counting protection holds it (`holders > 1`, so a `for var`
resolving its place detaches it first), nor lose its last pin while a loan holds it (pins end in the order they
began), so each entry undoes exactly what it did. Exits by depth are idempotent: an exit that finds the stack already
at or below its depth does nothing. Every host entry (`HostEntry`, `docs/design/05-06-traps.md` 5.6) records the
stack's depth when it is entered and, when any throwable leaves it, unwinds the stack to that depth; a trap in a nested
host entry (a host function calling back into the VM from inside a loop) undoes only its own entries. The stack is not
saved (M7): between calls from the host, it is empty, and the only pins are host arrays' own.

**Why no alias write reaches a lent storage.** Alias writes are column stores that check nothing, so the guarantee is
structural. A loan made for a call lasts while the frames holding aliases are suspended in the call, and a `for var`
started during the loan traps (rule 5). A loan made for a loop is never taken by a loop that rule 4 makes live, and any
other loop without `var` lexically inside a `for var` iterates a storage that is not on that `for var`'s path (5.2's
identity test), so the enclosing alias writes elsewhere. A loan made for an operand can meet an alias write only in a
later operand of the same operation, a guard after its `match`'s scrutinee included; the storages an alias write
changes, itself or an element of it, are those on its loop's whole path, which reaches through the places of the
enclosing `for var` loops whose aliases it is rooted at, so E0289 rejects every such write (2.6; plan amendments 81 and
82). So no alias writes into a lent storage. The borrow checker tests this too: each alias write advances the version of
every storage on that whole path (13).

### 3.3 Checked cases

Each case below has a script test (12.2).

- `for var e in list { list.add(x); }`: E0285.
- `for var e in list { f(); }` where `f` adds to the module variable `list`: trap in `f`, at the `add` (`collection
  modified during iteration`).
- `for var e in list { list = []; }`: E0285; the same assignment made by a callee: trap at the assignment.
- `for var m in squads[i].members { squads.removeAt(j); }`: E0285, since `squads` is on the path.
- `for var m in squads[i].members { squads[j] = s; }` with `j == i` at run time: trap at the store, which would replace
  a pinned `members`; with `j != i`, allowed.
- `for var m in squads[i].members { squads[j].hp = 1; }`: allowed, a write of an element of the pinned `squads`.
- `for var e in list { g(list); }`: `list` is lent; `g` reading its parameter works without a copy; `g` writing
  `list[0]` through the module variable traps there with `collection is borrowed`.
- `for var x in enemies { total(enemies); }` where `total` calls `damageAll`, whose `for var e in enemies` would change
  the lent list: trap at `damageAll`'s loop. Without the argument (`for var x in enemies { damageAll(); }`), the
  second `for var` pins `enemies` again and works; `x` then reads its element as changed, being that element.
- `for var a in bodies { for b in bodies { a.velocity += force(a, b); } }`: allowed, no copy, the inner loop sees
  `a`'s writes (rule 4).
- `for var outer in lists { for inner in lists { outer.add(2); print(inner.length); } }`: prints the length `inner`
  had at the start of its iteration; `inner` holds a count (R5), so `outer.add` copies that element once.
- `for e in list { list.add(e); }`: allowed and W0007; `list` doubles, the loop sees the old elements, one copy.
- `for i, e in list { if e.dead { list.removeAt(i); } }`: W0007, and wrong: `i` indexes the old value. Remove with a
  backward index loop (`var i = list.length; while i > 0 { i -= 1; if list[i].dead { list.swapRemove(i); } }`), or
  M6's `removeWhere`.
- `f(list)` where `f` changes or assigns the module variable `list`: the argument is protected, so `f`'s change copies
  first and the parameter keeps its value.
- `show(log, push())` where `push` adds to the module variable `log`: `log` is protected from its read, so `show`
  sees the old value; likewise `Bag { items: a, n: { a.add(2); 1 } }` stores the old `a`.
- `n.children.add(n)`, and `n.children[0] = n`: the value is retained before the place is resolved, so `children` is
  shared and copied; `n.children[1].children.length` is the old length, and no storage contains itself.
- `let v = ys[f()];` where `f` assigns `ys`: `ys` is read first and protected (R3), so `v` is an element of the old
  `ys`, retained at the read before the protection ends, and nothing reads a released storage.
  `let top = stack[popIndex()];`, where `popIndex` calls `removeLast` and returns the old last index, reads the old top.
- `show(snapshot()[0], grow())`, where `snapshot` returns the module variable `xs: List<List<i32>>`, `grow` runs
  `xs[0].add(2)` and `show` prints its list's length: prints 1, since `[0]` retains the inner list before the owned
  outer one is released, and `grow`'s `add` copies. Likewise, each followed by code that changes the element's source:
  `make().get(0)`, `(if c { a } else { b })[0]`, `{ let t = make(); t }[0]`, `make().items[0]`, `make()[0][0]` over
  three levels, `match make()[0]` with an effectful guard, `for e in make()[0]`; and `let mid = make()[0];`, where
  `make` returns a fresh three-level list whose innermost list is the module variable `g`: a later `g.add(9)` copies,
  `mid[0]` does not show it, and the counts stay exact.
- `let y = { let t = make(); t };`, and the same through a `match` arm or `if let` binding: the value is retained into
  the result local before `t` is released.
- `match make() { Some(l) if l.length > 5 => {}, Some(l) => { ... } }`: the owned scrutinee stays held until the
  second arm is chosen.
- `if let Some(_) = groups.get(id) { groups[id].add(x); }`, also in the body of `for var g in groups`: the scrutinee
  is not held into the arm, so the `add` neither copies nor traps.
- `show(v[0], { for var x in v[0] { x = 5; } 0 })` on a local `var v: List<List<i32>>`: the `for var` changes `v`
  (R3), so `v[0]` is protected and `show` prints 1; likewise a snapshot loop over `v` whose body runs `for var x in v`.
- `for var m in squads[0].members { let snap = squads; m.hp = 0; }`: `snap` is a copy, and so is its `members`
  (pinned too, R6), so `snap[0].members` keeps the old `hp`.
- Rule 5's `nearest` and `pick` calls: the first copies nothing, the other two copy `enemies` at each iteration.
- `f(log, { if c { return; } 1 })`: the `return` unwinds the protection of `log` and releases the call's owned locals.
- `for var x in xs { show(xs, { x += 1; 0 }); }`: E0289.
- `for p in particles { particles[0].x = 1.0; }` over a host array: W0007, and a trap at the write (a loan).
- A host function called in a `for var` loop calls `vm.call(...)`, which traps, and catches the trap: the inner host
  entry undoes only its own pin-stack entries, and the outer loop goes on pinned.
- `particles.bind(...)` from a host function while a script loop iterates `particles`: `IllegalStateException` to the
  host (6.2), which reaches the script as a `java exception` trap.
- `[]` stored and released ten million times: it stays the empty storage, and the next `add` detaches it (R7).

### 3.4 Why the rules hold

- **No alias writes into storage someone else holds.** A `for var` resolves its path, so each storage on it has
  `holders` 1 and no loan when it is pinned. While pinned, a store copies instead of counting (R1) and a protection
  lends instead of counting (R3), so `holders` stays 1 and no detach can move the place away from the storage; an
  assignment of the place traps (rule 3).
- **No alias writes into a reallocated or shifted array.** Growth, insertion, removal and clearing refuse a pinned
  storage, so the columns a loop hoisted (5.2) are the storage's columns until the loop exits.
- **Values stay values and counts stay exact** by 2.3's coverage rule and invariant, construct by construct (2.6).
  Which changes copy depends only on the program's state.

## 4. Structure-of-arrays storage

### 4.1 Columns

A storage has one **column** per scalar of the element layout (M4 7.1), in layout order: nested structs flattened, a
sum type as its tag and its pools. The column of a scalar has the kind its scalar needs:

| Scalar                                                                                        | Column      |
|-----------------------------------------------------------------------------------------------|-------------|
| a tag, of the element type or of a nested sum-type field                                      | `byte[]`    |
| a `bool` field                                                                                | `boolean[]` |
| any other `int` scalar (`i32`, an `int` pool slot)                                            | `int[]`     |
| a `float` scalar                                                                              | `float[]`   |
| a reference scalar (a `string`, `string?`, Java class or opaque value, a collection; M6's functions) | `Object[]` |

A tag is at most 255 (M4 1.7's 256 variants) and is stored as a `byte`; reading it masks the sign (5.1). A `bool` field
takes a byte instead of an `int`'s four, and a host's `boolean[]` binds directly (6.2); an `int` pool slot that holds a
`bool` of some variant stays an `int` column, since its scalar is an `int`. Reference columns are `Object[]`, read with
a `checkcast` to the scalar's JVM class: M4's per-class pools stay, so a column holds one class, and the cast always
succeeds. A collection of scalars is one column: `List<string>` is one `Object[]`, `List<f32>` one `float[]`. That is
the brief's "no lowering where it does not pay": the struct rules apply only when there are several scalars. An
element type without scalars has no columns: its storage is a length and a capacity.

Element *i* is entry *i* of every column. In script-owned storage, unused entries (beyond the length, or the slots a
variant does not use, M4 7.1) hold neutral values (`0`, `0.0f`, `false`, `null`): every element is fully defined, which
equality, hashing and M7's save rely on, and no removed element keeps a host object reachable. Host arrays have no tags
and no pools (6.1), so every value a host writes is a valid value of its scalar.

### 4.2 Storage classes

Classes of the runtime support package (`be.imgn.script.internal.runtime.support`), fixed for every layout:

- **`ColumnShape`**: immutable, the description of a storage's columns: their kinds in order, which reference columns
  hold collections (so that a copy retains them and a release walks them), and the element type's logical layout
  (`LayoutDescription`, M4 7.1: field and variant names, each field's slots) and display name, for M7 and M9. Generated
  code never reads it; it passes it to `create`.
- **`ColumnStorage`**: arrays, lists and host arrays. Fields: the shape, `length`, `capacity`, `holders`, `pins`,
  `lends`, the `immortal` flag (R7), a `version` that only the test-only borrow checker writes and reads (13), a `next`
  link used only by the release work list (R6), and one array of columns per kind (`int[][]`, `float[][]`,
  `boolean[][]`, `byte[][]`, `Object[][]`), the column of kind *k* and number *n* (the *n*-th column of that kind in
  layout order) at index *n* of its kind's array.
- **`MapStorage`**: maps (4.4): the same counters, flag, version and columns, for its entries (the key's columns, then
  the value's), plus its index.
- **`Storage`**: the abstract sealed base of `ColumnStorage` and `MapStorage`, both final (plan amendment 48): the
  shape, the counters, the flag, the version and the `next` link live there, with the release, copy and recount work
  both classes share, so that one release work list chains storages of both classes. Generated code names only the
  two final classes.

**Why fixed runtime classes, not classes generated per layout.** A generated class with one field per column would save
one array load per column at a loop's start (5.2) and none inside the loop. It would also need fields, which the sandbox
audit forbids in generated classes (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4) for good reasons; and storage
is VM data that outlives code: a storage made by a unit must survive that unit's unloading, a hot reload (M7) and a
snippet's eviction, so a class per layout would pin its loader or need to live in an engine-wide loader that never
unloads. Fixed classes have none of these problems and keep the member allowlist small and auditable.

### 4.3 Growth and removal

- A list's capacity grows only when an `add` or `insert` finds it full: to 8 when it is smaller, otherwise to twice
  the capacity, at most the **maximum length**, `Integer.MAX_VALUE - 8` (the largest array the JVM allocates). An
  operation that would make a length exceed it traps with `collection too large`; `filled` with a length above it
  too. Literals and `filled` allocate exactly their length; a detach keeps the capacity (2.4); host arrays never grow.
- `add(v)` and `insert(i, v)` publish the new element last (R8): `reserveSlot` traps if the storage is pinned or lent
  and grows it if it is full, changing nothing a reader sees; generated code writes the element's columns at entry
  `length`, beyond the length; then `appendSlot` raises the length, or `insertSlot(i)` moves entries `i` and later up
  by one, the new entry into `i`, and raises it. An `Error` in between leaves the element unseen.
- `removeAt(i)` and `insert(i, v)` shift each column with `System.arraycopy`, `swapRemove(i)` moves the last element
  into `i`; each removal then writes neutral values into the entry it vacated. `clear()` releases the collections of
  the first `length` entries (R6), writes neutral values into the reference columns (primitive entries beyond the
  length are never read) and sets the length to 0. None shrinks the capacity.
- The element a removal returns is owned: the storage stops holding its collections, which move to the result.

### 4.4 Maps

A `MapStorage` keeps its entries **in insertion order** in its columns, as a list does, with three more arrays:
`hashes` (each entry's key hash), `removed` (a `boolean` per entry) and `index`, an open-addressing table of entry
numbers (`-1` for an empty slot) whose size is a power of two at least twice the entry capacity. The largest index is
2^30 slots, so a map holds at most 2^29 entries: an insertion beyond traps with `collection too large` before any
array is allocated.

- **Hash.** Defined on the key's scalars in layout order: `h = 31 * h + s` from `h = 0`, where `s` is the value of an
  `int` scalar or tag, `1` or `0` for a `bool`, `Float.floatToIntBits` of an `f32` (`Floats.keyBits`, one bit pattern
  for every NaN, distinct ones for `0.0` and `-0.0`), `String.hashCode()` for a `string` and
  `Strings.hashNullable` (0 for `null`) for a `string?`, all specified by the JLS and the JDK. The table spreads it
  (`h ^ (h >>> 16)`, in `MapStorage.firstSlot`) and probes linearly. Unused variant slots are neutral (4.1), so equal
  sum-type keys hash equally. No identity hash code is involved, and the hash only decides where a lookup looks, never
  what it finds or the order of anything.
  Keys chosen to collide (`String.hashCode` is not keyed) make lookups linear in the map's size; that costs time,
  never correctness, and M8's budgets charge the probe loops (section 16).
- **Key equality** is the identity rule per scalar: `int` and tag equality, `Floats.identical` for `f32`,
  `Strings.equalsNullable` for `string` and `string?`.
- **Lookup** (`$find`, 5.3) probes from `firstSlot(h)` until an empty slot (absent) or an entry not removed whose key
  scalars are equal. For a key with a `string` scalar, it compares the entry's hash first, which spares the comparison
  of texts for an entry of another key; for any other key, it compares the scalars at once, since equal scalars have
  equal hashes (plan amendment 75).
- **Insertion** of a new key calls `reserveEntry(h)` (runtime code, which traps if the map is pinned or lent,
  compacts or grows it if full, and records the hash of the entry after the last, which no probe reaches yet);
  generated code writes the key's and the value's columns of that entry; then `appendEntry` publishes it, writing its
  index slot and raising the counts, last (R8). Replacing the value of a present key writes its value columns in
  place and keeps its position. Generated code only reads `index`, `hashes` and `removed`: every write to them is
  runtime code (8.3 enforces it).
- **Removal** marks the entry removed, moves its value's collections to `remove`'s result (released with it if the
  result is discarded), writes neutral values into its columns and decrements the length; its index slot stays, as a
  tombstone the probe skips. Re-inserting the key appends a new entry at the end.
- **Growth and compaction.** When `reserveEntry` finds the entry columns full, it compacts them if at least half the
  entries are removed, or if any is and the capacity is the maximum (plan amendment 69) (moving the live ones down
  in order and rebuilding the index from `hashes`), and otherwise doubles the capacity and rebuilds the index.
  Neither runs while the map is pinned, since insertion traps first.
- **Iteration** walks entries 0 to the entry count, skipping removed ones: insertion order, the same on every machine.
- `clear()` releases and neutralises the entries, empties the index and sets both counts to 0.

## 5. Code generation

### 5.1 Element access

A storage's column is fetched by an accessor the JIT inlines (`intColumn(I)[I`, `floatColumn(I)[F`,
`boolColumn(I)[Z`, `tagColumn(I)[B`, `referenceColumn(I)[Ljava/lang/Object;`), then indexed with the JVM's array
instructions. An index from the script is checked against the **length**, not the array's capacity, by
`ColumnStorage.checkIndex(I)I`, which returns its argument or traps with `index out of bounds`:

```
let h = enemies[i].hp;                 // enemies: List<Enemy> module variable, hp: the 3rd int column
    ldc #enemies; invokevirtual ReferenceCell.get()Object; checkcast ColumnStorage; astore $s
    aload $s; iconst_2; invokevirtual ColumnStorage.intColumn(I)[I
    aload $s; iload i; invokevirtual ColumnStorage.checkIndex(I)I
    iaload; istore h

enemies[i].hp -= 1;                    // resolve the place (2.4), then write
    ...$s read from the cell...; aload $s; invokevirtual ColumnStorage.isShared()Z; ifeq L
    aload $s; invokevirtual ColumnStorage.detach()ColumnStorage; astore $t        // the copy, holders 1
    ldc #enemies; aload $t; invokevirtual ReferenceCell.set(Object)V             // published first (R8)
    aload $s; invokestatic ColumnStorage.release(ColumnStorage)ColumnStorage; pop; aload $t; astore $s
L:  aload $s; iconst_2; invokevirtual ColumnStorage.intColumn(I)[I; astore $c
    aload $s; iload i; invokevirtual ColumnStorage.checkIndex(I)I; istore $k
    aload $c; iload $k; aload $c; iload $k; iaload; iconst_1; isub; iastore
```

`isShared()` is `holders > 1 || lends > 0`, one inlined test on the fast path; `detach()` traps with `collection is
borrowed` when the storage is lent, and otherwise returns a copy, leaving the original's count to the release that
follows the store. A tag is read with `baload` followed by a masking of the sign (`sipush 255; iand`, emitted by one
named emitter method, `emitTagRead`), and stored with `bastore` of the `int`'s low byte; a reference with `aaload` and a
`checkcast` to the scalar's class. A collection scalar is never written by a bare store when the place may hold one
already: the replacement check and the release come with it (5.4).

### 5.2 Loops

A collection loop compiles to a plain counted loop over the hoisted columns, so that C2 recognises a counted loop, moves
the range checks of the column accesses out of it by loop predication (`$n` is at most every column's length), and
can vectorise a body without calls:

```
for var p in particles { p.position += p.velocity * dt; }       // Particle { position: vec3, velocity: vec3 }

    ...read 'particles' without resolving it; if its length is 0, jump to Lx...
    ...resolve the place 'particles' into $s (2.4)...
    ldc #pins; invokevirtual PinStack.depth()I; istore $d
    ldc #pins; aload $s; invokevirtual PinStack.pin(ColumnStorage)V
    aload $s; iconst_0; invokevirtual ColumnStorage.floatColumn(I)[F; astore $px       // the six float columns,
    ...                                                                                // only those the body uses
    aload $s; invokevirtual ColumnStorage.length()I; istore $n
    iconst_0; istore $i
Lt: iload $i; iload $n; if_icmpge Le
    aload $px; iload $i; aload $px; iload $i; faload; aload $vx; iload $i; faload; fload dt; fmul; fadd; fastore
    ...y, z...
    iinc $i 1; goto Lt
Le: ldc #pins; iload $d; invokevirtual PinStack.unwindTo(I)V
Lx:
```

- **Entry of a `for var`.** The loop first reads its collection along its path without resolving it (the same index
  and key checks as resolution, so the same traps); an empty collection ends the loop there, so that a `for var` over
  a shared empty storage (a field default) neither detaches nor pins it. Otherwise it resolves its place and pins
  each collection on the path, root first.
- **Entry of a loop without `var`.** If the loop is lexically inside `for var` loops of the same function that pin
  storages of its type, it first compares its storage (`if_acmpeq`) with those storages, held in their hidden locals:
  if one is the same, the loop is live (rule 4) and takes nothing. A collection read as an element through indices
  that are literals or locals (`squads[0].members`, `grid[k]`) is read in place for this test, without retaining it,
  and retained only when the loop is not live; any other element read is retained first, which copies a pinned
  storage (R1), so it is never live. Otherwise, if its collection is an immutable local or an owned value (held in a
  counted hidden local, released at the exit), it takes nothing either; otherwise, when R3 protects it (read from a
  `var` local the body changes, or from any other place when the body has an effect), it calls `protect` (3.2),
  which counts or lends.
- **Hoisting.** The columns the body uses and the length are read into hidden locals once, after the entry. They stay
  valid for the whole loop: the storage cannot grow, shift or be detached while pinned, counted (any change copies
  first) or lent (any change traps), and a live storage changes only in its entries, which the loop reads afresh at
  each access.
- **Aliases** have no locals of their own: each use of `p.position.x` is a column access at `$i`, read or written in
  place, so that two uses see each other's writes and writes made by calls in between. A use as a whole value (`f(p)`,
  `let q = p`) reads every scalar.
- **Loop variables without `var`** are copied at the start of each iteration into their scalar locals (M4 7.2), only
  the scalars the body reads. Their collection scalars are borrowed from the iterated storage, which the loop's
  protection, owned value or immutable source keeps unchanged; in a live loop only, where the alias may change that
  storage, they are retained at each iteration (R5).
- **Index variables** are the counter `$i` itself, immutable to the body. **Maps** iterate `$i` over the entry count,
  hoisting the `removed` array too and skipping removed entries; keys are copied like variables without `var`.
- **Exits.** `PinStack.unwindTo($d)` runs at the loop's end and before every `break` that leaves it, each `return`
  inside it and every `break` or `continue` of an outer loop that leaves it (5.4 rule 4); a loop that pushes nothing
  records no depth and emits no exit.
- **`for i in 0..c.length` with `c[i]`** stays M1's range loop: each access fetches its column and checks its index.
  C2 may still hoist and eliminate both, but `for var` is the form whose shape is guaranteed, and what the
  documentation recommends for hot loops.

The loop is a needy node (M4 7.5): it starts on an empty operand stack, so C2 can compile it on-stack.
`LocalVariableTable` entries: the loop variables' scalars as M4 7.2 names them, and for an alias one `int` entry
`p$index` holding its index, so a debugger can find the element; the hoisted columns, length and storage are hidden.

### 5.3 Generated helpers

Operations whose code depends on the element layout and that loop over elements are compiled once per collection type
per unit, as private static methods of the unit's class, called from each use:

| Helper      | Signature                        | For                                                              |
|-------------|----------------------------------|------------------------------------------------------------------|
| `$equals$n` | `(S, S)Z`                        | `==` and `!=` of a collection type (for maps, through `$find$n`) |
| `$text$n`   | `(S)String`                      | the text form (1.6)                                              |
| `$find$n`   | `(MapStorage, key scalars...)I`  | the entry of a key, or `-1`                                      |
| `$slot$n`   | `(MapStorage, key scalars...)I`  | the entry of a key, reserving one with the key if it is absent   |

`S` is the storage class; `n` numbers the collection types of the unit in order of first use, so the same source gives
the same bytes. A helper hoists its columns like a loop, except that `$find$n` fetches a key column only for an
entry it compares (plan amendments 51 and 75). `$text$n` builds the element texts into a `String[]` (the
`anewarray` of `String` the audit already admits) and joins them with `TextForms.list` or `TextForms.map`, quoting
strings with `TextForms.quoted`. Helpers take at most 128 parameter slots (a storage and a key of at most 127
scalars), within the JVM's 255; none returns through the registers. `$slot$n` calls `reserveEntry` for an absent key,
writes the key's columns and returns `-1 - entry`; the caller writes the value's, then publishes a reserved entry with
`appendEntry` (4.4), so that values never pass through a helper. Helpers have no line numbers of their own: a trap
inside one (a `toString` that traps) is reported at the line of the expression that called it, and `ScriptStacks`
leaves helper frames out, as it leaves out bridges' (M4 7.10).

A helper call that can run script code (`$text$n` of elements with a script `toString`) is a call under R3, so its
storage argument read from a place is protected: a `toString` that changes the collection through a module variable
makes it copy, or traps if it is lent, and a host function it calls cannot rebind a host array the helper has hoisted
(6.2). `$equals$n` and the map helpers run no script code.

**Depth.** `$equals$n` and `$text$n` call the helper of a nested collection type, so they recurse as deep as the data (a
list of nodes a million levels deep). They count as calls for the call depth: in M5 a recursion that deep ends, as any
script recursion does, in a JVM stack overflow that becomes a `call depth exceeded` trap. The JVM keeps only the
innermost frames of its stack trace, all of them helpers' for `$equals$n`, which have no line: so each call of
`$equals$n` is covered by a handler of `StackOverflowError`, in the comparison's frame, that throws the trap of
`Overflows.trap` at once, made there and so attributed to the comparison's line (8.3; plan amendment 84). The innermost
frames of `$text$n`'s recursion are a script `toString`'s, so the host entry's conversion of the overflow
(`docs/design/05-06-traps.md` 5.6) already names a line; M8's counted call depth counts each helper entry as a function
entry, so deep data then traps at the same depth on every machine. Runtime code never recurses over data: the release of
nested collections (R6), and M7's and M9's walks (section 16), use explicit work lists.

Copying, growth, shifting, neutralising, releasing and the index maintenance do not depend on the element layout beyond
the shape, so they are written once in Java, in the storage classes.

### 5.4 Lowering

The lowering (`docs/design/03-04-lowering.md` 3.4) takes collection operations apart in its one walk, after scalar
expansion, with new lowered-only nodes: `ColumnRead` and `ColumnWrite` (an element scalar at an index, through a
hoisted or fetched column), `PlaceResolution` (2.4's walk), `CollectionLoop` (the counted loop of 5.2), `Ownership`
(retain, move, release, protection, replacement check, depth and unwinding) and `HelperCall`. It applies 2.6 construct
by construct; in addition to M4 7.5's rules:

1. **Operands.** An element read `c[i]` used as an operand is impure (another operand may change the collection), so
   M4's rule 1 stores it into hidden locals when a later operand has an effect, like a module variable; such a hidden
   local takes the protection of the place read (R3). A field read of an element reads only that field's columns, as
   M4 reads only a field's cells. An operation that protects an operand records the pin-stack depth before its first
   protection and unwinds to it at its end, after the call's register reads.
2. **Ownership.** Each collection scalar of each value carries its classification (2.3); stores retain or move (R1),
   consumers release (R4), and owned scalars live in counted hidden locals until moved or released.
3. **Places.** An assignment, compound assignment or changing method whose target holds collection scalars (a
   collection, or a compound value with collection fields) evaluates per 1.4 and 2.6, then emits a **replacement
   check** on each collection scalar of the old value (`requireReplaceable`: `collection is borrowed` if lent,
   `collection modified during iteration` if pinned, trapping before any store), then the stores, then a release of
   each old scalar (R2). All checks come before the first store, so a trap leaves the place unchanged. The old
   scalars are typed by the place's layout, never by the new value, which may hold a `null` of no storage class at a
   collection position. A local's old value needs no check: a pinned or lent storage has one holder, so a local
   holding one is on the path of a `for var` of its own function, whose replacement E0285 rejects.
4. **Releases and exits.** Named locals and bindings are released at their last mention (R5), owned hidden locals when
   their use ends (R4). A `break`, `continue` or `return` releases, innermost first, the counted locals of every scope
   it leaves, the owned hidden locals of every statement and operand it leaves, and unwinds the pin stack to the depth
   recorded by the outermost loop or operation it leaves (one `unwindTo`); a returned value is first evaluated into
   counted hidden locals, and all of this comes **before writing the return registers**, so that M4's register invariant
   holds.
5. **Iteration.** A collection loop enters and exits as 5.2 says.
6. **Counted locals and the cleanup handler.** Counted locals (named locals, bindings, live loop variables, hidden
   locals of owned values, result locals of 2.6) take their slots from a separate method-wide pool of reference slots:
   a slot of the pool is never used for another kind of value, and is reused only by counted locals of the same storage
   class, so that its type is the same at every instruction. The method's prologue sets every pool slot to `null`
   before the handler's range begins. A method with a non-empty pool gets one exception-table entry, placed after every
   other entry, whose range covers the body after the prologue and excludes the handler itself, catching
   `java/lang/Exception` (the type every trap has, and the only catch type the audit admits,
   `docs/design/05-04-compiler-runtime-allowlist.md` 5.4). Its handler releases each pool slot and rethrows the
   exception (`athrow`). Every release and every move sets its slot back to `null` (`release` returns `null`:
   `aload x; invokestatic release; astore x`; a move stores `aconst_null` into its source), so the handler releases
   exactly the references held at the trap, each once. Pins, loans and protections are not the handler's: the host
   entry unwinds them (3.2). The JIT removes the `null` stores it does not need; the handler costs nothing on the
   normal path. `ModuleSizeCheck` counts the pool's slots in a method's locals.
7. **Spilling** (M4 7.5) is unchanged: collection loops are needy, as every loop is; ownership calls and helper calls
   are ordinary calls, and an operation's unwinding is placed in the evaluation point of the operation.

Code size (`ModuleSizeCheck`, M4 7.11) weighs the new nodes by exactly what they emit at most, measured on real classes
(column accesses, the loop's prologue per hoisted column, ownership calls, the cleanup handler per pool slot, each exit
by the slots it releases), local accesses narrow when the method's peak of slots fits in a byte, and counts each helper
as a method of the unit, with its constant-pool members (plan amendment 85). `ModuleSizeCheckTest` checks that the
estimate of each kind of collection code is at least its real code and at most 1.5 times it, and that of every
function of the script suite at least its real code.

## 6. Host arrays

### 6.1 API

```java
Engine engine = Engine.builder()
        .declareStruct(Particle.class)
        .declareHostArray("particles", ScriptType.of(Particle.class))
        .build();
Vm vm = engine.newVm(printSink);
HostArray particles = vm.hostArray("particles");
particles.columns();                    // [position.x float[], position.y float[], ..., alive boolean[]]
particles.bind(count, xs, ys, zs, vxs, vys, vzs, alive);   // the host's arrays, in column order
particles.setLength(count + 1);         // after the host filled one more entry of every array
```

- `Engine.Builder.declareHostArray(String name, ScriptType elementType)` declares, among the engine's definitions, a
  **host array** named `name` in the global scope (`docs/language/11-scopes-snippets-and-modules.md` 11.1), whose
  script type is `Array<T>` for the element type: `I32`, `F32`, `BOOL`, or `ScriptType.of(R)` for a record `R`
  declared or mapped as a struct (M4 8.1) whose components are, at any depth, `int`, `float`, `boolean` or records of
  the same kind, none nullable. Any other element type (a `String` or class component, a nullable record component,
  which would be an `Option` with a tag, a record without components) is refused with `IllegalArgumentException`
  naming the component. The name follows the rules of every engine definition: unique among them, and a VM cannot
  define it again (`IllegalStateException`, `docs/design/05-09-redefinition.md` 5.9).
- `Vm.hostArray(String name)` returns the VM's `HostArray` for a declared host array, the same object at each call,
  of length 0 with empty columns until the host binds it; `IllegalArgumentException` if the engine declares none.
  `vm.variable` refuses a host array's name.
- `HostArray.columns()` lists the columns as `HostColumn(String name, Class<?> arrayClass)` records in column order:
  the scalar paths of 4.1 with `.` for `$` (`position.x`, `alive`), or `value` for a scalar element type; the array
  class is `int[].class`, `float[].class` or `boolean[].class`.
- `HostArray.bind(int length, Object... columns)` replaces every column and the length at once. `setLength(int)`
  changes only the length. `length()`, `name()` and `elementType()` read them back.

`HostArray` and `HostColumn` are new public types of `be.imgn.script`; nothing else changes shape (section 11).

### 6.2 Validation and binding

`bind` checks, before it changes anything, with `IllegalArgumentException` naming the column: one array per column,
none `null`, each of exactly the column's array class, no array given twice, nor already bound to another host array
of the same VM (two columns sharing one array would make two fields one, and a write through one host array would
change another during its loan), and `0 <= length <=` every array's length. `setLength` checks the last condition
against the bound arrays. A host array has no capacity of its own: its storage's capacity is its length, so a copy (2.4)
has exactly that length. Contents need no validation: element types have only `int`, `float` and `boolean` scalars
(6.1), and every value of an `int[]`, `float[]` or `boolean[]` entry is a valid `i32`, `f32` (NaN included) or `bool`,
so every reader (equality, hashing, copies, text forms, patterns) gives the same results on host data as on script data.
That is why sum types and nullable components are refused rather than validated: a tag or a pool slot would need a check
at every read of every `Array`, host-owned or not.

The arrays stay the host's: `bind` copies nothing, scripts read and write them in place, and the host reads and
writes them whenever it runs on the VM's thread: between calls, or from a host function a script calls, whose writes
the script then sees. A host that binds the same arrays in two VMs on two threads makes its own data race.

`bind` and `setLength` throw `IllegalStateException` while a script loop pins the host array (pins above its permanent
one) or a loan holds it (3.2), which can happen only from a host function called while a script runs: the hoisted
columns and length of a loop or a helper, and the value a borrower sees, would otherwise change under them.

### 6.3 Semantics in scripts

A host array is an `Array<T>` global whose storage the VM holds (a counted reference, 2.3) with one permanent pin.
Its elements are places (`particles[i].hp -= 1`, `for var p in particles`), indexed against the length the host set;
being always pinned, it follows 3.1's rules for pinned collections:

- the binding cannot be assigned, as a whole or by compound assignment: E0286 (`'particles' is a host array: its
  elements can be changed, but not the array itself`); an `Array` has no length-changing method;
- storing it copies its elements into a script-owned array (`let snapshot = particles;`, a field, `toList()`), which is
  then an ordinary value, independent of the host's later writes;
- passing it to a function lends it, and so does iterating it with a loop without `var` (outside rule 4) whose body
  has an effect (R3; a body without effects cannot write it): script writes to it during the call or the loop trap
  with `collection is borrowed`. A place through a host array never detaches it, since the VM is its only holder:
  its resolution checks that no loan holds it (`ColumnStorage.checkNotLent`, 8.2) where another root's checks
  whether it is shared.

The host's own writes are not script changes: every reader, a lent parameter and a loop included, sees each entry as
the host left it when it reads it. Host data is not a script value, as a host function's results are not.

Host arrays are visible to every module and snippet, as globals are (`vm.snippet("particles.length > 0", ...)`), and
snippets may write their elements. They are not saved unless the host opts in (M7).

### 6.4 Engine definition, linkage, threading

A host array is an engine definition (`HostArraySignature(name, element type, record class)` in `EngineDefinitions`),
immutable for the engine's life as the engine's classes and functions are: compiled code depends on it as on any
engine definition, so nothing is ever redefined or retired. Each VM creates the storage of each declared host array
when it is created, and a module links to its VM's storage through a linkage entry (8.4), so a module's loops read the
host's current arrays and length at each loop start. Every `HostArray` method runs on the VM's thread, as every `Vm`
method does, and may be called from a host function while a script runs, under 6.2's rule. A host array holds no
generated class, so it never keeps a unit from unloading.

**What crosses the boundary.** No record: element access in scripts reads columns, and the host reads its own arrays.
Nothing allocates per element on either side; `bind` allocates nothing in the VM.

## 7. Operations that take a function

M5 ships no operation that takes a function: there are no function values or lambdas before M6, and a special syntax
for a predicate in M5 would be a second lambda form to keep forever. `removeWhere`, sorting (`sort()` and `sortBy`),
searching (`indexWhere`, `any`, `find`) come with M6 as members of `List` and `Array`, under these decisions taken now
so that M6 only adds them:

- each is lowered per element layout as a `CollectionLoop` (5.2) over hoisted columns; a lambda literal passed to it is
  inlined into the loop body (no `FunctionValue`, no capture storage), and any other function value is called through
  M6's function-value call;
- the loop pins its collection as a `for var` does (3.1), so a predicate that changes the collection's length traps,
  and `removeWhere` compacts the columns in place, stably, after resolving its place;
- sorting is stable, orders `f32` by the identity rule's total order (`docs/language/06-expressions.md` 6.3) and
  `string` by `compareTo`, and a comparator's traps end the call as any trap does.

Until then, a removal is written with indices (3.3) and `swapRemove`.

## 8. Runtime and sandbox

### 8.1 Support classes

New in `be.imgn.script.internal.runtime.support`: `ColumnShape`, `Storage`, `ColumnStorage`, `MapStorage` (4.2),
`PinStack` (3.2), `BorrowChecks` (13) and `Overflows` (5.3; plan amendment 84). `Floats` gains `keyBits(F)I`
(`Float.floatToIntBits`, kept in a helper so that `Float` stays off the allowlist), `Strings` gains
`hashNullable(String)I`, and `TextForms` gains `quoted(String)String`, `list(String[])String` and `map(String[],
String[])String`. `Traps` gains the four new kinds (8.5). Every storage method that generated code calls is static or
final and small enough for the JIT to inline, except the allocating ones (2.5) and the release of a storage whose
`holders` reaches 0, which are kept out of line. `VmCounts` (runtime code, not on the allowlist) holds the recount of
2.3, used by the host entry, M7's loader and the test oracle (13).

### 8.2 Allowlist additions (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4)

New members, all of milestone 5 (the plan may rename them, and this list changes with it):

- `ColumnStorage`: `create`, `length`, the five column accessors, `checkIndex`, `checkInsertIndex` (element access,
  5.1); `isShared`, `detach`, `reserveSlot`, `appendSlot`, `insertSlot`, `removeAt`, `swapRemove`, `removeLast`,
  `clear` (list operations, 4.3); `fill`, which copies the element `filled` wrote at entry 0 into every entry and
  counts the collections it holds once per entry (1.2, R1; plan amendment 44);
- `ColumnStorage.checkNotLent`, which the resolution of a place through a host array calls instead of `isShared` and
  `detach`: the VM's holder is the only one a pinned storage ever has, so a host array is never shared, but a write
  through it during a loan traps (6.3; plan amendment 62);
- `MapStorage`: `create`, `length`, `entryCount`, the column accessors, the read-only accessors `removedColumn`,
  `hashColumn` and `indexColumn`, `firstSlot`, `nextSlot`, `checkFound` (`key not found` for a lookup's `-1`),
  `reserveEntry`, `appendEntry`, `removeEntry`, `clear`, `isShared`, `detach` (maps, 4.4 and 5.3; plan amendment 49);
- both storage classes' static `retain`, `release` and `requireReplaceable` (ownership, 2.3, 5.4);
- `PinStack.depth`, `pin` and `protect` (one of each per storage class) and `unwindTo` (3.2);
- `Floats.keyBits(F)I` and `Strings.hashNullable(String)I` (key hashes, 4.4; `Strings.equalsNullable` is already on
  the list); `TextForms.quoted`, `list` and `map` (text forms, 1.6);
- `BorrowChecks.read`, `check` and `changed`, which only code compiled with the test-only borrow checker calls (13).
- `Overflows.trap(StackOverflowError)Exception`, which the overflow handler of a call of `$equals$n` calls (5.3; plan
  amendment 84); `StackOverflowError` becomes a type generated code may name, as that handler's catch type only.

Types: the six classes are support types, and the column array types (`int[]`, `float[]`, `boolean[]`, `byte[]`,
`Object[]`) are already admitted by the row "arrays of any of these, and of primitives". `ColumnShape` appears only as
an `ldc` constant's type and in `create`'s descriptor.

### 8.3 Audit changes

The audit (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4) rejects every array load and every primitive array
store today, and admits `aastore` because it cannot tell the interpolation's `String[]` from a host's array without a
data-flow analysis. M5 adds that analysis, so that the audit stays an independent check (the brief's "enforce it with
a test, not only by construction") instead of relying on what the compiler emits:

- **Provenance.** For each method, the audit runs a forward dataflow analysis over the method's control flow, flow
  sensitive for both the operand stack and the locals, on the finite lattice {**column**, **read-only column**, **text
  array**, **other**}: a column accessor of 8.2 gives a column, `removedColumn`, `hashColumn` and `indexColumn` give a
  read-only column, an `anewarray` of `String` in the same method gives a text array, and everything else (parameters
  included) is other. A store into a local sets the local's value at that point; a load pushes it. At a join, equal
  values stay and different ones become other. The lattice is finite and the transfer functions monotone, so the
  analysis terminates; it needs no assumption about how the emitter reuses slots.
- **Admitted array instructions.** `iaload`, `faload`, `baload` (for `byte[]` and `boolean[]`) and `aaload` need a
  column or read-only column operand; `iastore`, `fastore`, `bastore` need a column operand, never a read-only one;
  `aastore` needs a column or a text array. Everything else stays rejected: `arraylength`, `newarray`,
  `multianewarray`, `anewarray` of anything but `String`, the loads and stores of `char`, `short`, `long` and `double`
  arrays, and every array instruction on an array of other provenance, such as an opaque Java array a declared method
  returned (which no script can index, E0288) or a parameter.

The emitter keeps a fetched column in a hidden local for as long as it uses it, so the analysis accepts all it emits;
`SandboxAuditTest` gains hand-built classes for each rejected case: an array instruction on a declared method's
array result, on a parameter, on a local also stored from elsewhere, an `aastore` into an opaque `Object[]`, and an
`iastore` into an `indexColumn` result. The cleanup handlers of 5.4 catch `java/lang/Exception` and rethrow, so the
existing rule on catch types covers them; M8's check of handler shapes (each rethrows what it catches) includes them.

- **Overflow handlers** (plan amendment 84). A handler may also catch `java/lang/StackOverflowError` when its code is
  exactly the `invokestatic` of `Overflows.trap` and an `athrow` (`OverflowHandlerAudit`): generated code never goes on
  after an overflow; the handler, in the comparison's frame once the helper's frames are gone, only makes the trap and
  throws it. `SandboxAuditTest` checks that such a handler is accepted and that one that rethrows the error, returns,
  calls another member first or goes on after the call is rejected.

### 8.4 Linkage entries (`docs/design/05-02-generated-code-and-vm-state.md` 5.2)

- **pin stack**: the VM's `PinStack`, for loops and protections (3.2);
- **collection shape** `descriptor`: a `ColumnShape` built for this installation, for literals and `filled`;
- **empty collection** `descriptor`: this installation's empty storage of that shape (2.4), for `[]` and `[:]`;
- **host array** `name: signature`: the VM's storage of that engine host array (6.4).

A shape descriptor is the element (or key and value) layout's column kinds, collection flags and logical layout, written
as a string, so the same source gives the same bytes. A map's descriptor writes a `:` between the key's column codes and
the value's, and a `=` between their logical layouts (plan amendment 50). Shapes and empty storages are made per
installation: structurally equal shapes are interchangeable, and storages never compare shapes. A unit's module
variables of collection types use M3's `ReferenceCell` entries, one per collection scalar.

### 8.5 Traps

- `INDEX_OUT_OF_BOUNDS` (extended), `index out of bounds`: `c[i]`, `insert`, `removeAt` or `swapRemove` out of range;
- `KEY_NOT_FOUND` (new), `key not found`: `m[k]` read, or updated with `op=` or through a field, for an absent key;
- `COLLECTION_MODIFIED_DURING_ITERATION` (new), `collection modified during iteration`: a length change or a
  replacement of a pinned collection (3.1 rule 3);
- `COLLECTION_BORROWED` (new), `collection is borrowed`: a change to a lent collection, or a `for var` over it (rule 5);
- `COLLECTION_TOO_LARGE` (new), `collection too large`: a length above the maximum, or a map above 2^29 entries (4.3,
  4.4); M8 raises it for its configurable cap too;
- `INVALID_ARGUMENT` (extended), `invalid argument`: `filled` with a negative length;
- `CALL_DEPTH_EXCEEDED` (extended): equality and text forms of data nested deeper than the call depth (5.3).

Each is raised inside a runtime method called from the script line of the operation, so the script stack trace shows
that line, as for `substring`'s traps (M1). A trap leaves every storage consistent: checks run before any change, the
cleanup handlers release the counted locals, and the host entry unwinds the pin stack (8.6). Until M8, `call depth
exceeded` comes from a `StackOverflowError`, so it marks the counts dirty, as a JVM `Error` does (2.3).

### 8.6 Host entries

`HostEntry.wrap` (M4 7.4) gains the pin stack: it records the stack's depth on entry (a `foldArguments` step reading
`PinStack.depth()`) and, in the handler that already clears the reference registers when a throwable leaves, unwinds
the stack to that depth. When that throwable is not a `ScriptTrap`, or is the `call depth exceeded` trap it made from a
`StackOverflowError`, it also marks the VM's counts dirty (2.3). The outermost host entry, when the counts are dirty,
recounts them (`VmCounts.recount`) before it runs anything. The normal path is unchanged: balanced loops and operations
leave the depth as they found it. Module initialisers, snippets, exported-function call sites and
bridges all go through it, so every way into script code is covered.

### 8.7 Warm-up

`RuntimeWarmUp`'s module adds: a list, an array and a map of `i32`, of `string`, of a struct with a `bool`, a sum type
and a nested collection, and keyed by a struct; every member of 1.3 on each; a `for var`, a live inner loop and a
snapshot loop over each, a protected argument, a loan, a detach, a store of a pinned storage, the release of nested
data, the text form and `==` of each; a host array bound, iterated and copied; a trap inside a `for var` loop, so
that the cleanup handler and the host entry's unwinding run; and a recount. `WarmUpCoverageTest` extends to
these paths: no class is initialised and no `LambdaForm` spun afterwards.

## 9. VM, modules and snippets

- **Module variables** may have collection types and struct types holding collections (`var enemies: List<Enemy> =
  [];`), stored in `ReferenceCell`s (8.4); their initialisers return owned values (2.3).
- **Host calls.** An exported function whose signature contains a collection, directly or in a struct, is not callable
  from the host: `vm.function` and `vm.call` throw `IllegalArgumentException` naming the function and the type, as for
  sum types (M4 8.3). A snippet whose value is a collection is E0279 (`a value of type 'List<i32>' cannot be returned to
  the host`).
- **Snippets** use collections freely (literals, locals, host arrays, members, loops) and may write host arrays'
  elements.
- **Global variables** of collection types cannot be defined by the host (2.2); host arrays (6) are the host's way to
  share bulk data. M6's publishing of module variables into the global scope brings script-owned collection globals.
- **Background compilation** is unchanged: shapes and helpers are computed per compilation from declaration order;
  host arrays are engine definitions, the same in every snapshot.
- **State after a trap.** Writes made before the trap stay (`docs/language/15-runtime-errors.md` 15), including element
  writes through an alias and partial loops; no storage is left pinned or lent, and counts are exact, or marked dirty
  and recounted before the next call after `call depth exceeded` or a JVM `Error` (2.3).

## 10. Diagnostics

New codes (each with script tests and an entry in `docs/DIAGNOSTICS.md`):

- **E0116** `a literal cannot mix list elements and map entries`
- **E0283** `'%s' cannot be a map key: keys are i32, f32, bool, string, string?, and structs and sum types made only of
  those`
- **E0284** `'%s' changes its collection, so it needs a variable or field that can be assigned`; `'for var' changes
  the elements it iterates, so it needs a variable or field that can be assigned`
- **E0285** `cannot change the length of '%s' while a 'for var' loop iterates it`; `cannot assign '%s' while a 'for
  var' loop iterates it`
- **E0286** `'%s' is a host array: its elements can be changed, but not the array itself`
- **E0287** `a map is iterated with two variables: 'for key, value in map'`; `a range has one loop variable`; `'var'
  applies to the element: write 'for i, var e in c'`; `a range's variable cannot be 'var'`
- **E0288** `cannot index a value of type '%s'`
- **E0289** `'%s' is written in an operand after '%s', which its loop iterates, was read: compute that operand in a
  'let' first` (2.6)
- **W0007** `the loop iterates the value '%s' had when it began, and its body changes '%s': write 'for var' to change
  elements in place` (3.1 rule 7)

Changed: E0216 (changing methods and element places of `let` locals and parameters: `cannot change 'items' because it is
a 'let' variable`), E0226 (non-empty collection literals are not constant), E0228 (its description: ranges and
collections), E0237 (no longer for `Array`, `List`, `Map`), E0257 (not for cycles through a collection), E0259 (a
collection counts one level; recursive data is not counted again), E0262 (literals and `filled` without an expected
type), E0277 (`Array`, `List`, `Map`), E0279 (collections), E0280 (`'()' can only be a type argument of 'Option' or
'Result'`). Reused: E0204, E0205 and E0232 (no text form), E0202 (`==` on collections of types without `==`), E0210
(element and key types, index types, patterns on collections), E0230 (unknown members, `removeWhere` included), E0111
(`[` in a pattern). The messages above are final for the plan; the script tests pin them.

## 11. Public API summary

`Engine.Builder.declareHostArray(String, ScriptType)` and `Vm.hostArray(String)`; the new public types `HostArray`
(`name`, `elementType`, `columns`, `length`, `bind`, `setLength`) and `HostColumn` (a record: `name`, `arrayClass`); the
`TrapKind`s `KEY_NOT_FOUND`, `COLLECTION_MODIFIED_DURING_ITERATION`, `COLLECTION_BORROWED` and `COLLECTION_TOO_LARGE`,
with `INDEX_OUT_OF_BOUNDS`, `INVALID_ARGUMENT` and `CALL_DEPTH_EXCEEDED` documented for their new causes; `vm.function`,
`vm.call` and `vm.variable` refusing collection signatures and host arrays (9). No collection crosses to Java as an
object, and no `ScriptType` names a collection. Nothing else changes shape.

## 12. The script test suite

### 12.1 Fixtures

A new setup form `// setup: hostarray NAME: TYPE = [(v1, v2, ...), ...]` declares a host array of `TYPE` (`i32`,
`f32`, `bool`, or a fixture record declared or mapped by a struct directive) on the file's engine and binds it in the
file's VM to new arrays holding the listed elements, each a parenthesised list of its scalars in column order (a scalar
element type writes bare values: `[1, 2, 3]`). A new fixture record: `Particle(Position position, Position velocity,
boolean alive)`. New fixture host functions acting on the file's host array named `particles`:
`hostArrays.setLength(i32)`, `hostArrays.rebind()` (binds copies of its arrays, so the length stays) and
`hostArrays.setX(i32, f32)` (writes the first `float` column from Java); the first two report the host's
`IllegalStateException` as a `java exception` trap when a loop pins the array or a loan holds it.

### 12.2 Directories

- `collections/arrays/`, `collections/lists/`, `collections/maps/`: every member of 1.3 on scalar, string, struct,
  sum-type, zero-scalar and nested element types, bounds and their traps, `get` and `removeLast` on empty collections,
  `swapRemove` of the last element, growth past several capacities, map insertion order, replacement keeping position,
  removal and re-insertion, compaction (many removals, then insertions), `f32` keys with NaN and `-0.0`, `string?`
  keys with `null`, struct and sum-type keys, E0283.
- `collections/literals/`: list and map literals, `[]`, `[:]`, expected types in every position of 1.2 (variables,
  arguments, fields, returns, `add`, `[]=`, `filled`, nested literals, `==`), inference from the first element that
  needs none, E0262 (all elements `never` included), E0116, duplicate keys, empty literals as field defaults and
  constants, E0226, `[]` released many times staying empty.
- `collections/values/`: value semantics (2.1) through every way of storing (assignment, fields, elements, map values,
  returns, pattern bindings), parameters keeping their value when the callee changes the module variable they came
  from, protected operands in argument lists, constructions, list and map literals, interpolations, `==` operands and
  `match` guards (3.3's `show` and `Bag` cases), every case of 2.6 (self-stores, `ys[f()]` and `stack[popIndex()]`,
  block, `if`, `match` and `if let` values from inner locals, guards falling through, `return` from inside arguments
  and constructions), 3.3's reads through temporaries (`snapshot()[0]` and its variants) and `for var` inside an
  operand, nested collections changed one level at a time, structs holding collections copied and changed, a
  collection changed in one place every frame (with a Java test checking it is never copied, 13).
- `collections/iteration/`: every form of 1.5 over empty and non-empty collections, `_`, index and key variables,
  `break`/`continue`/`return` out of nested collection loops, snapshot loops whose collection changes during the loop
  (rule 6), loop variables holding nested collections (3.3's `inner` case), loops over temporaries, E0228, E0287,
  W0007.
- `collections/aliases/`: `for var` writes, whole-element assignment through an alias, aliases on nested paths, live
  inner loops (rule 4), every trap of rule 3 reached directly (E0285) and through a call, E0284, E0216, E0289.
- `collections/loans/`: 3.3's loan cases: a pinned collection passed and read, written by the callee through a module
  variable, iterated by a callee's loop, changed in a callee's loop, passed inside a struct, nested collections of a
  lent collection changed, loans in snippets and through host functions calling back.
- `collections/equality/` and `collections/text/`: `==` per element type (NaN, `-0.0`, strings, Java references),
  maps in different orders (equal, with different text forms), text forms with quoting and escapes, nested
  collections, E0205 and E0232 for element types without a text form, and recursive data deeper than the call depth
  trapping with `call depth exceeded`.
- `collections/types/`: element-type restrictions (`List<()>` E0280, opaque elements), invariance (E0210), recursion
  through collections (no E0257), E0259 counting, E0277, E0288, patterns on collections (E0210, E0111), collections in
  `Option` and `Result`, struct fields and sum-type variants.
- `java/hostarrays/`: reading and writing host arrays in modules and snippets, loops with and without `var`, copies,
  host writes seen during a loop, loans of a host array (passed to a function, iterated without `var`, written during
  the loan), `setLength` and `rebind` from a host function inside a loop or a loan (trap) and outside one, E0286.
- `traps/`: each trap of 8.5 with its line, and a trap inside a `for var` loop and inside a loan, each followed by a
  second section that changes the same collection's length (nothing left pinned or lent).

Every new diagnostic has at least one file (`ScriptSuiteCoverageTest`).

### 12.3 Existing scripts that change

- `loops/forVarNotYetSupported.script` is renamed `forVarOverRange.script` and expects E0287 (`a range's variable
  cannot be 'var'`) instead of E0102.
- `loops/forOverNonRange.script`: its comment says that ranges and collections can be iterated; the error stays.
- `names/laterTypeName.script`: `let l: List = 1;` is E0277 (`'List' takes one type argument, found 0`).
- `java/sandbox/arrayIndexing.script`: `heroes[0]` now parses and is E0288 (`cannot index a value of type
  '<opaque ...Hero[]>'`); its comment changes with it.

`docs/DIAGNOSTICS.md`'s examples for E0228 and E0237 change with their descriptions.

## 13. Java tests

The counting rules (2.3, 2.6), the cleanup handler (5.4 rule 6) and the pin stack (3.2) are the riskiest part of the
milestone, in three ordered plan steps: (1) the runtime storages, the pin stack, `VmCounts`, `VmInvariants` and the
borrow checker, before any counting rule, so that every later test runs under them; (2) the ownership classification
and stores; (3) loops, exits, cleanup handlers and E0289. **The borrow checker, not design review, is the main defence
of the counting rules**: each review round found constructs whose counts end exact while a borrowed reference was
changed or released under its reader, which `VmInvariants` cannot see.

- `VmInvariants` (test code): `VmInvariants.check(vm)` recounts from the roots with `VmCounts` (2.3) and checks that
  each reachable mortal storage's `holders` equals the counted references found, that each immortal one has
  `Integer.MAX_VALUE` and each empty storage the length 0, that `pins` is 0 except host arrays' 1, `lends` is 0, the
  pin stack is empty, and no storage is reachable from itself. The script test runner calls it after every host call
  of every file, traps included; a failure names the file and the storage's path from a root.
- **Borrow checker** (`BorrowChecks`, test builds only). With it on, the lowering records each borrowed reference's
  storage `version` at the read (2.3), and checks at the reference's last use that the storage is still held
  (`holders` above 0, or immortal) at the same `version`; a mismatch throws an `AssertionError` naming both lines.
  Every borrowed operand of an operation is checked when the operation ends, whether or not it runs script code, and
  a protected scrutinee when an arm is chosen (plan amendment 80). Checked code advances the `version` after every
  in-place change it makes (each column store through a place or an alias, each call of a changing runtime method),
  and **deeply**: of every storage on the change's resolved path, and for an alias write of every storage on its
  loop's whole path (2.6). A storage on a resolved path is unique or pinned, so every storage from which the changed
  one is reachable lies on that path: advancing them all is exact, and a reference to a collection holding the
  changed one sees the change. Exempt: the storages a `for var` pins and a live loop reads, which alias writes change
  by design, and host writes to host arrays. The switch is an internal compiler setting reached through `ApiAccess`,
  not the public API; `TestEngines` turns it on for every engine it builds, so the whole script suite runs checked,
  and production code, compiled without it, contains none of these calls.
- `ColumnStorageTest`, `MapStorageTest`: growth and capacities, shifting and neutral values after every removal,
  detach (capacity kept, collection columns retained), immortal storages (the empty storage and a saturated one, under
  more releases than retains), the release of a storage reaching 0 holders releasing its nested collections, iteratively
  on a chain a million levels deep, `clear`, the maximum length (with a test-only maximum), the map limit of 2^29
  entries (with a test-only limit), map tombstones, compaction keeping order, index rebuilds, hash and identity-rule
  equality per scalar kind (`null` keys included).
- `PinStackTest`: entries and depth-based exits per loop form and protection, counting against lending decided by
  pins, a counting protection that is the last holder releasing the contents, idempotent exits, unwinding
  by a host entry after a trap, nested host entries (a host function that catches the trap of an inner `vm.call` leaves
  the outer loop's pins intact), growth.
- `OwnershipTest`: lowered trees of every construct of 2.6 carry the right ownership nodes; and, on running scripts,
  `holders` equals the true number of counted references after each statement of programs covering each construct of
  2.6 and each case of 3.3, `return` from inside an argument and a construction, and traps in nested frames and host
  entries.
- `CountErrorTest`: an injected `Error` (a test hook in `PinStack`, the storage classes and the cleanup path) at each
  call and allocation of every runtime sequence of R8 leaves storages consistent, counts never too low and the counts
  marked dirty; the next host call recounts them, and `VmInvariants` then holds. After an `Error` and a recount, an
  `add` on a module variable holding `[]` detaches the empty storage, and a fresh `[]` and a field default are still
  empty; an `Error` between a reservation and its publication (4.3, 4.4) leaves the element unseen and neutralised.
- `CleanupHandlerTest`: generated methods with counted locals have one `Exception` entry, last in the table, whose
  range starts after the prologue that sets the pool to `null` and excludes the handler, and whose handler releases
  and rethrows; pool slots hold one storage class throughout the method; each release and each move sets its slot to
  `null`; methods without counted locals have none.
- `CopyCountTest`: copies counted through a test hook. A module-variable list changed every frame by a function that
  also reads it into `let` locals whose last mention precedes the change, passes it to functions and iterates it is
  never copied; the same with a local mentioned after the change is copied exactly once per frame; a snapshot loop
  whose body changes its collection copies once per loop; `if let Some(_) = groups.get(id) { groups[id].add(x); }`
  never copies, nor traps in the body of a `for var` over `groups`; in the body of `for var e in enemies`, passing
  `enemies` copies nothing, and passing it in a construction or a branch value copies once per call (3.1 rule 5).
- `CollectionBytecodeTest`: the loop shape of 5.2 (columns and length hoisted before the loop, no call between the
  loop's head and back edge for a call-free body, `iinc` counter, `if_icmpge` exit, no pin-stack call for a loop over
  an immutable local), a `for var` alias with no locals of its own, column reads with `checkcast` only on reference
  columns, tag reads masked.
- `NoAllocationTest`: generated code for element reads and writes, loops of every form, `get`, map lookups and updates
  of present keys contains no `new`, `newarray`, `anewarray` (but the text form's) or `multianewarray`, and no boxing
  call; measured, 100,000 calls of a warmed-up function doing element reads and writes on lists of structs and sum
  types, `for var`, live and snapshot loops, loans of a pinned list, map lookups by `i32`, `string` and struct keys,
  `get` returning `Option`s, and a `swapRemove` then `add` at a steady capacity, allocate less than 1 KiB in total.
- `HostArrayTest` (public API): every check of 6.1 and 6.2 (element types refused per component kind, a VM
  defining the name again), `columns()` names and classes per element type (nested records), binding and lengths seen
  by scripts, host writes seen in a loop and by a lent parameter, `IllegalStateException` from `bind` and `setLength`
  during a loop and a loan, one engine with two VMs binding different arrays, the snapshot compile path.
- `SandboxAuditTest`: the admitted array instructions pass on columns; the rejected cases of 8.3 (provenance and
  instructions) fail; unlisted storage members are rejected.
- `ModuleSizeCheckTest`, `CompilerLimitsTest`: weights of the new nodes, handlers and helpers against real classes,
  within 1.5 times the real code of each kind of collection code (plan amendment 85);
  `RegisterDisciplineTest`: releases and pin-stack exits never sit between a register write and its reads;
  `LocalVariableTableTest`: the entries of 5.2; `ScriptStacksTest`: helper frames left out, traps in a `toString`
  called by a text form.

## 14. Examples and benchmarks

**Example.** `be.imgn.script.examples.particles`: a host owns particle columns (`float[]` positions and velocities, a
`boolean[]` alive flag), declares them as a host array on its engine and binds them in its VM; a script integrates
them each frame with `for var`, spawns bursts into a script-owned `List` of structs it merges into the host's columns
through a host function, keeps a `Map<string, i32>` of counters, and removes dead entries with a backward index loop
and `swapRemove`; a transcript test as for the other examples.

**Benchmarks**, recorded in `docs/milestones/05-collections/benchmarks.md` with time and allocation (`-prof gc`), under
M4's noise rule (M4 15: 3 forks, 5 and 5 iterations, 99.9% intervals taken in the script's favour, a rerun with 5 forks
when an interval is wider than 5%, "0 B/op" below 0.5 B/op). Each Java baseline is what a game developer would write in
plain Java 25, on the same machine and run. Sizes: 10,000 elements unless stated.

Each benchmark below gives the script, its Java baseline and its threshold:

- `StructArrayBenchmark.update`: `for var p in particles { p.position += p.velocity * dt; }` over a script-owned
  `Array`, against the same loop over six `float[]`: ≤ 1.10×, 0 B/op. Java over an array of mutable `Particle`
  objects (the brief's object-per-entity version) is reported.
- `StructArrayBenchmark.hostUpdate`: the same loop over a host array, against the same six `float[]`: ≤ 1.10×,
  0 B/op.
- `StructArrayBenchmark.sum`: a snapshot loop summing one `f32` field of a 7-field struct, against the same sum over
  one `float[]`: ≤ 1.10×, 0 B/op.
- `StructArrayBenchmark.scale`: `for var x in xs { x *= 2.0; }` over `Array<f32>`, against `xs[i] *= 2` over a
  `float[]`, which C2 vectorises: ≤ 1.10×, 0 B/op, which shows that the script loop vectorises too.
- `StructArrayBenchmark.nbody`: the n-body loop of 3.1 rule 4 on 1,000 bodies, against the same nested loops over
  `float[]`: ≤ 1.25×, 0 B/op.
- `StructArrayBenchmark.indexed`: `for i in 0..list.length { list[i].hp -= 1; }`, against the same over an `int[]`:
  ≤ 1.50×, 0 B/op.
- `StructArrayBenchmark.smallLoops`: 1,000 `for var` loops over 4-element lists per call, against the same over
  `float[]`: ≤ 1.50×, 0 B/op; this measures pinning.
- `ListBenchmark.addStructs`: 10,000 `add`s of a 3-field struct into a new `List`, against a hand-written growable
  structure of arrays in Java (doubling `float[]` columns): ≤ 1.25×, B/op at most 1.1× the baseline's. An
  `ArrayList` of records is reported.
- `ListBenchmark.swapRemove`: removing every other element with `swapRemove`, then refilling, against the same on
  Java columns: ≤ 1.25×, 0 B/op at steady capacity.
- `MapBenchmark.lookupInt`, `.lookupString`, `.lookupStruct`: `map.get(k)` matched, on 1,000 entries with `i32`,
  `string` and two-`i32` struct keys, against `HashMap<Integer, Integer>`, `HashMap<String, Integer>` and a `HashMap`
  with a record key: ≤ 1.25×, 0 B/op; Java's boxing is reported.
- `MapBenchmark.insert`: building a 1,000-entry `Map<i32, f32>` from `[:]`, against a `LinkedHashMap<Integer,
  Float>`: ≤ 1.25×; B/op reported.
- `CopyOnWriteBenchmark`: a frame function that reads a module-variable list into a `let` whose last mention comes
  first, passes the list to a function (a protected argument), then adds one element and removes one with
  `swapRemove`, against the same on a Java `ArrayList` field: ≤ 1.25×, 0 B/op at steady capacity, which shows that no
  frame copies the list.

A missed threshold is a finding for the implementation review, which decides between a fix and a documented
exception, as in M4.

## 15. Alternatives considered

- **Copying on every store, no sharing.** Simple and count-free, but M4's lowering stores operands into hidden locals
  in many places (rule 1, result locals, spilling), and reading a struct that holds a list into a local would copy the
  list: allocation on the paths the brief cares most about. Rejected for copy-on-write.
- **Counts that may be too high** (decremented on normal paths, never on traps, never for elements of dropped
  storages). Cheaper to specify, but every count would be a function of the VM's history: a saved and loaded VM would
  copy where an uninterrupted one would not, which M8's allocation budget would turn into a different behaviour.
- **Counts released at scope ends only.** A local read each frame and still in scope at the change would copy the
  collection every frame; R5's last mention removes that for a static rule anyone can apply by reading the block.
- **Cleanup by the pin stack alone** (every counted local registered on it). Exact even after JVM errors, but a stack
  push for each collection local; handlers cost nothing on the normal path.
- **A catch-all (`any`) cleanup handler.** It would also clean up after JVM errors, but generated code would then catch
  `StackOverflowError` and run code at the stack's limit, where the cleanup itself overflows; the audit's rule that
  generated code catches only `Exception` stays (but for the handler around `$equals$n`, which only makes a trap, 8.3),
  and the recount after an `Error` (2.3) restores exact counts.
- **Live collections** (a collection a `for var` iterates is seen live by every callee and loop). Free, but
  dynamically scoped: whether a function's parameter keeps its value would depend on its callers' loops, which
  nothing at the function says. Loans give the same cost with value semantics or a trap.
- **Eager copies of pinned collections passed as arguments or iterated**: exact value semantics without traps, but an
  allocation per call or per outer iteration in the loops games run each frame.
- **Lending pinned collections held in temporaries** (a construction or branch value consumed in its operation
  protecting instead of retaining): no copy for `pick(Context { all: enemies })`, but every temporary would become a
  borrowed value needing R3's analysis; loans stay reads from places (rule 5), and chapter 9 shows copy-free forms.
- **Swift's exclusivity rule** (no access at all to a collection while a `for var` modifies it): forbids the nested
  loop of n-body updates and `nearest(enemies)` inside `for var e in enemies`. Loans are exclusivity restricted to
  writes, and rule 4 exempts the loop body that can see both accesses.
- **Generation-checked handles** (the brief's other option): a handle stored anywhere, checked at every use against a
  per-element generation column. Costs a column and a check per access, and handles that outlive a statement are
  exactly what value semantics makes unnecessary; aliases in loops and plain indices cover the uses.
- **Storage classes generated per layout**: section 4.2.
- **One `int[]` per tag and per `bool`**: four times the memory of `byte[]` and `boolean[]`, and a host's `boolean[]`
  could not bind.
- **Maps on `java.util.HashMap`**: boxing, hash order, and identity hash codes for Java keys. **Hash-ordered maps**:
  iteration order and saves would depend on hash functions and capacities.
- **A length supplier for host arrays** (the draft's "length supplier"): host code would run at every loop start and
  index check, and the length could change in the middle of a loop; an explicit `setLength` between calls, refused
  during a loop or a loan, keeps it a field read.
- **Host arrays defined per VM** (`vm.defineHostArray`): the arrays are per-VM data, but the brief puts "exposing
  host-owned data columns" in the engine declaration, and the declaration is configuration, as a declared class is;
  per-VM binding keeps the data per VM without redefinition rules.
- **Sum types and references in host arrays**, validated or normalised at each read (clamping tags, testing `null`):
  costs every read of every `Array`, since code that receives an `Array` parameter does not know whether the host owns
  it; a host with optional data binds an `int[]` flag and decodes it in script code.
- **Reading a collection after the indices, keys and arguments of a read**, as places resolve theirs (1.4): no
  protection for `ys[f()]`, but an exception to left-to-right evaluation that Java, C# and JavaScript programmers do
  not expect (`stack[popIndex()]` would trap instead of reading the old top), and uneven (`bag.items.contains(f())`
  against a struct method `bag.has(f())`); the protection costs only when an index, key or argument has an effect.
- **Auditing array instructions by construction only** (the first draft): the audit would accept an `iaload` on an
  opaque `int[]` a declared method returns, leaving three milestones with a weaker sandbox check (8.3).

## 16. Interaction with later milestones

Every milestone below keeps M4's register rule and adds nothing between a call and its register reads, releases and
pin-stack exits included (5.4), and keeps 2.3's invariant: whatever it adds that holds a collection is a counted
reference or covered by one.

- **M6.** Function values and lambdas bring section 7's operations, under its decisions. Capturing a collection is a
  store (R1: a count, or a copy if pinned); a lambda body is other code for rule 4, so a loop in it over a pinned
  collection takes a loan. Cross-module calls are calls: arguments read from another module's exported variables are
  protected as in R3. Exported struct and enum types used as element types make shapes whose logical layout names the
  declaring module. A module variable published into the global scope may have a collection type; host access to
  script-owned collections waits for M9's inspection. Function types become element types (a reference column of
  `FunctionValue`), and then a storage can reference generated classes: M6's reload and unloading rules for function
  values apply to those held in storages. Two constraints keep 2.3's invariant: a function value is a counted object
  with its own `holders` and R6's release walk, which releases its captures when its last holder lets go (counting
  only captures would leave a dead function value's captures counted forever, making counts depend on history); and
  `removeWhere` compacts after its loop has run the predicate on every element (or lends the collection to the
  predicate), so that an inlined predicate never sees a half-compacted collection. M6's event dispatch, which catches
  a handler's trap and goes on, is a host entry for the pin stack: it records the depth before each handler and
  unwinds to it, as `HostEntry` does. The recount's roots (2.3) grow with M6: function values held outside storages
  and module variables published into the global scope. Once collections cross modules, M6 also releases the cells of
  a module whose initialiser traps; in M5 nothing else can reach them.
- **M7.** A storage is enumerable from its shape: its length and capacity, then each element's scalars by the logical
  layout (field and variant names), in index order; a map's live entries in insertion order. M7 writes **each storage
  once**, in a deterministic first-visit order of its walk (cells in declaration order, then storages depth-first by an
  explicit work list), and writes later references as back-references, so sharing costs nothing in the save
  (`var x = [0]; for i in 0..40 { x = [x, x]; }` saves 41 storages). It loads each storage with its capacity, with
  `holders` equal to the number of counted references the loaded state has (cells, collection columns, host arrays'
  storages; a save is taken between calls, when no local, protection or loan exists), with `pins` 0 except host
  arrays' permanent pin, and `lends` 0; an installation's empty storage is saved as such and loaded as the loading
  installation's empty storage of that shape, and a saturated storage keeps its immortal flag (R7). A loaded VM then
  has the counts of the saved one (2.3's invariant), so it makes the same copies. The loader computes the counts with
  the recount of 2.3 (`VmCounts`), which leaves immortal storages as they are, and rejects a save whose back-references
  make a storage reach itself, which no VM can produce (2.3) and a hostile file could. Schema evolution of an element
  layout (a field added, removed or retyped, a variant added) is M4's matching by name, applied per column: an added
  field's column is filled with the field's default for every element; storages survive hot reload as VM data and are
  rebuilt only when their element layout changes. Host arrays are the host's unless it opts in, as the brief says: M7
  adds the opt-in, saving the bound columns' contents by name.
- **M8.** Every allocation point of 2.5 is a runtime method, so M8 meters them there, charging the bytes of the arrays
  they allocate, detaches included: counts are exact and a function of the VM's state, so a loaded VM is charged as an
  uninterrupted one. M8 adds a configurable cap on any one collection's length, raised as `collection too large`; the
  VM-size accounting of `docs/design/05-07-resource-limits.md` 5.7 counts each storage reachable from the VM's roots
  once, never per holder. **Loops:** a collection loop is bounded by its length, so it charges its iteration count to
  the instruction budget in one step at its entry; its body's own loops and calls carry their own checks, and a
  call-free body has no back-edge check, so the loop shape of 5.2 and the thresholds of 14 survive M8. Helper probe
  and element loops (5.3) charge likewise. **Call depth:** M8's counted depth counts helper entries (5.3) and traps
  well before the JVM's stack ends, so the cleanup handlers always run and counts stay exact. Before M8, a collection
  so large that its allocation fails (`List.filled(2_000_000_000, s)` on a small heap) reaches the host as a raw
  `OutOfMemoryError`, with storages consistent and counts marked dirty (R8, 2.3); M8's caps turn it into a trap.
  **Transactional calls** restore overwritten values on a trap: the undo log retains each collection reference it logs
  (R1) and releases it when the call commits or after restoring it, so restored references are counted. M8's
  data-flow audit covers handler shapes, cleanup handlers included.
- **M9.** Inspection reads storages through their shapes, with explicit work lists. Element writes are plain array
  stores with no hook, so unwatched collections pay nothing; M9 detects changes of a watched collection after each call
  by comparing it with a mirror of its contents taken when it was last reported, a cost paid only by watched
  collections; the mirror is an uncounted copy of the contents, never a reference to the storage, so watching changes no
  count, no copy and no allocation charge of the program. Per-module timing wraps calls from the caller's side, outside
  loops' ownership code. The `p$index` entry (5.2) lets a debugger find an alias's element.
- **M10.** A coroutine's locals live in its frame object and are counted references (and roots of the recount),
  released when the coroutine ends or is cancelled. Pins, loans and protections never outlive a call from the host,
  so: a `for var` loop whose body can suspend is a compile error; a loop without `var` whose body can suspend takes no
  pin-stack entry, holding its collection in a frame slot with a retain (R1, a copy if pinned), so it always iterates
  a snapshot; and a call that can suspend protects its arguments the same way, with retains into frame slots. Each of
  these is decided from the syntax and the callee's type, at compile time.

**Out of scope**, with their owners: function-taking operations and sorting (M6); script-owned collection globals and
cross-module collection types (M6); saving collections and host-array opt-in (M7); allocation metering, configurable
length caps, loop and call-depth budgets, and VM-size accounting (M8); inspecting and watching collections (M9);
loops and calls across suspensions (M10). Not planned: list patterns, a `string` iteration, slices, `Set`, Java arrays
as script collections, records crossing for collections, sum types and references in host arrays, and `inout`
parameters or moving a dying argument (`xs = f(xs)` copies when `f` returns a changed copy, 2.3); the language
reference documents the copy-free styles.

## 17. Departures from the milestone-0 drafts

- **Read-only loops iterate a snapshot** (3.1 rule 6); the draft left their behaviour open. A `for var`'s direct
  conflicts are compile errors as the draft said, and a snapshot loop whose body changes its collection is a warning.
- **Counts are exact** (2.3) instead of never decremented; the draft's call-duration raise is R3's protection.
- **Loans** replace the draft's eager copy of a collection under iteration: a pinned collection a call or another loop
  needs unchanged is lent, and changes during the loan trap (3.1 rule 5); the body of a `for var` reads what it pins
  live (rule 4).
- **Pins, loans and a VM pin stack** replace the draft's per-list iteration count and list of lists to reset; the
  stack also covers `for var` paths through nested collections, and nested host entries.
- **Host arrays** are declared on the engine, as the draft and the brief say, and bound per VM; their length is set by
  the host, not supplied; their element types have `int`, `float` and `boolean` scalars only (6).
- **Columns**: tags are always `byte[]`, `bool` fields `boolean[]` (the draft: `int[]` or `byte[]`, and no `bool`
  kind); copying, growth, removal and releases are runtime code, and only equality, text forms and key probing are
  generated per layout (the draft generated every layout-dependent operation).
- **Members**: `removeWhere` and sorting move to M6, `Array.of` is dropped, and `swapRemove`, `removeLast`, `filled`
  on lists, `toList`, `toArray`, `map[key]` reads and `map.clear()` are added.

## 18. Changes to the language reference and the design

The language reference gets no new chapter: chapter 9 is rewritten. The design gains one subsection with a file of its
own and an entry in the index: 5.17 Host arrays (`05-17-host-arrays.md`). When a section's title or milestone tag
changes, its entry in the directory's `README.md` index changes with it.

**Language reference (`docs/language/`):**

- `03-lexical-structure.md`: 3.2 (`Array`, `List`, `Map` supported).
- `04-types.md`: 4.1 (collection rows, value semantics, aliases, pinned and lent collections), 4.2 (invariance of
  collections).
- `05-declarations.md`: 5.1 (collection variables), 5.2 (empty literals as constant expressions), 5.4 (collection
  fields, recursion through collections, E0257 and E0259), 5.6 (expected types of literals and members).
- `06-expressions.md`: 6.1 (indexing), 6.3 (collection equality, maps equal in any order; sorting moves to M6), 6.7
  (members; reads stay left to right, 1.4), 6.10 (text forms of collections), 6.11 (the inlined collection operations
  are M6's, section 7).
- `07-statements.md`: 7 (element places, the evaluation order of 1.4, every `for` form, live, lent and snapshot loops,
  W0007).
- `08-pattern-matching.md`: 8.2 and 8.3 (collections in patterns and exhaustiveness).
- `09-collections.md`: 9 (rewritten from sections 1 to 3, 6 and 7: types, literals, members, value semantics, aliases
  and their rules, loans, host arrays, the n-body loop inline and extracted into a function (rule 4), the copy-free
  styles of updating a collection (2.3), what waits for M6), with warnings for what copies or traps without a
  diagnostic: which forms lend a pinned collection and which copy it (3.1 rule 5: a place passed or iterated lends;
  a construction, literal, branch value, return value or `let` of it copies, at each iteration of the `for var`); a
  snapshot loop over a module variable whose body changes it through a call (`for message in inbox { handle(message); }`
  copies each frame, with no W0007; the copy-free form is `let batch = inbox; inbox = []; for message in batch { … }`;
  plan amendment 78);
  and places resolving their path after their value, unlike reads (1.4: `list[0] = { list.clear(); 5 }` traps).
- `10-java-integration.md`: 10.2 (Java arrays stay opaque and cannot be indexed), 10.x (host arrays declared on the
  engine).
- `11-scopes-snippets-and-modules.md`: 11.1 (host arrays in the global scope), 11.2 (snippets and collections, E0279).
- `15-runtime-errors.md`: 15 (the traps of 8.5; `collection too large` is M5's for the maximum, M8's for its cap).
- `16-grammar-summary.md`: 16 and 16.1 (literals, indexing, places, `for` forms, type arguments).

**Design (`docs/design/`):**

- `01-project-and-build.md`: 1.4 (the M5 benchmarks and the `particles` example).
- `02-public-api.md`: 2 (`Engine.Builder.declareHostArray`, `Vm.hostArray`, `HostArray`, `HostColumn`, the new trap
  kinds).
- `03-01-pipeline-lexer-and-parser.md`: 3.1 (literals, indexing, `for` variables).
- `03-03-binder-and-checker.md`: 3.3 (collection types, expected types of literals and members, places, E0285's and
  W0007's path comparison).
- `03-04-lowering.md`: 3.4 (ownership classification, protections, last mentions, place resolution, collection loops,
  cleanup handlers, the rules of 5.4, helpers).
- `03-05-emitter.md`: 3.5 (column access, the loop shape of 5.2, tag reads, helpers, handlers, size weights).
- `04-data-layout.md`: 4.2 and 4.3 (rewritten from sections 2 to 5: columns, storage classes, reference counts,
  copy-on-write, pins, loans and the pin stack, maps).
- `05-01-engine-and-vm.md`: 5.1 (host arrays as engine definitions; storages and the pin stack as VM state).
- `05-02-generated-code-and-vm-state.md`: 5.2 (the linkage entries of 8.4).
- `05-04-compiler-runtime-allowlist.md`: 5.4 (the rows of 8.2, the provenance analysis of 8.3, `aastore` covered).
- `05-05-calls.md`: 5.5 (protected arguments and loans; host calls refusing collections).
- `05-06-traps.md`: 5.6 (the new kinds; cleanup handlers; the host entry unwinding the pin stack, marking counts dirty
  and recounting them).
- `05-07-resource-limits.md`: 5.7 (the allocation points of 2.5; loop charging at entry and helper depth, from 16).
- `05-10-snippets.md`: 5.10 (collections in snippets, host arrays).
- `05-11-threading-and-snapshots.md`: 5.11 (host arrays and the VM's thread).
- `05-13-serialization-and-hot-reload.md`: 5.13 (storages saved once with back-references, counts on load,
  enumeration through shapes, host-array opt-in, from 16).
- `05-14-determinism.md`: 5.14 (insertion order, hashes that decide nothing observable, colliding keys cost time,
  copies a function of state).
- `05-17-host-arrays.md` (new): 5.17 (section 6).
- `06-testing.md`: 6 (the `hostarray` directive, `VmInvariants` after every host call, the borrow checker over the
  whole suite, the ownership, copy-count and error-injection test hooks, the new test classes).

`docs/DIAGNOSTICS.md` gains the codes of section 10 and the changes listed there. The root `README.md` status line is
updated by the final check step of the plan when the milestone completes.
