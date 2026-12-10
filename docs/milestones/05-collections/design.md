# Milestone 5: Collections and data layout — design

Milestone 5 gives scripts collections whose elements are stored as columns of primitive arrays. It delivers what the
brief lists for it:

1. **struct arrays in structure-of-arrays form**: `Array<T>` and `List<T>` of any element type, a struct or sum type
   stored as one primitive array per scalar, iterated by plain indexed loops over those arrays (sections 1, 4, 5);
2. **host-owned columns**: a host exposes its own primitive arrays to scripts as an `Array` of a struct, read and
   written in place (section 6);
3. **sum types in columns**: a tag column of `byte` plus the union of the variants' columns (4.1);
4. **lists and maps**: growable lists, insertion-ordered maps keyed by scalars and by structs of scalars (sections 1,
   4.4);
5. **the stale-handle rules**: no element reference outlives a statement except the `for var` alias, and what may
   change a collection while a loop runs over it (section 3).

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
can only be a type argument of 'Option' or 'Result'`, so `List<()>` is an error and `Option<()>` is not. M6's function
types join the list with M6.

**Key types.** `K` is `i32`, `f32`, `bool`, `string`, or a struct, sum type, `Option` or `Result` whose scalars are all
of those (nested at any depth). Anything else is E0283 (`'Hero' cannot be a map key: keys are i32, f32, bool, string,
and structs and sum types made only of those`): Java references have no hash that does not depend on identity, and a
collection key would make a key changeable through another holder.

**Invariance.** Type arguments are invariant, as M4 3.2 made them for `Option` and `Result`: a `List<Hero>` is not a
`List<Entity>`, since storing an `Entity` into it would then be allowed. Literals take their element type from the
expected type instead (1.2).

**Nesting and recursion.** Collections nest freely: `List<List<i32>>`, `Map<string, Array<vec3>>`, a struct with a
`List` field, a `List` of such structs. A collection is one reference scalar in the layout of the type that holds it
(4.1), so it adds one scalar to M4's 127-scalar limit whatever its contents. Recursion through a collection is allowed,
since a collection may be empty: `struct Node { value: i32, children: List<Node> }` is valid, and E0257 (containment
cycle) is no longer reported for a cycle that passes through a collection; `Option<Node>` inside `Node` stays E0257.
The nesting limit (E0259, 32 levels) counts a collection as one level, and a type met again through a collection
(recursive data) is not counted again, so every walk over types stays bounded.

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
  elements all need an expected type (`[None]`) is E0262 on the literal (`the type of '[None]' cannot be inferred
  here; store it in a typed variable first`).
- `Array.filled(n, v)` and `List.filled(n, v)` pass their own expected type's element type to `v`; without one, `T` is
  `v`'s type. Arguments of collection members get the expected types of their parameters: `list.add(None)` on a
  `List<Option<i32>>`, `map[key] = None` and `list[i] = None` work.
- Each other operand keeps M4's rules: the other operand of `==` gives an expected type (`list == []`).

A map literal with a key written twice keeps the first position and the last value, as successive insertions do (1.3).

**Constants.** The empty literals `[]` and `[:]` are constant expressions (`docs/language/05-declarations.md` 5.2), so
`struct Bag { items: List<i32> = [] }` and `const none: Map<string, i32> = [:];` are valid. They never allocate: an
empty literal is the VM's shared empty storage for its element layout (2.4). A non-empty literal and `filled` are not
constant expressions (E0226, whose message gains `collection literals with elements are not constant`).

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
of `docs/language/06-expressions.md` 6.3: every NaN is one key, and `-0.0` and `0.0` are two.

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
4. the place is **resolved** from its root: each collection on the path is made unique (2.4) and indexed with the
   values of step 1, its index or key checked again (step 3 may have shortened it);
5. the store, or the method's change.

So a value whose evaluation changes the collection (`list[0] = { list.clear(); 5 }`) is stored into the collection as
it is after that change, here trapping with `index out of bounds`, and every index is evaluated exactly once.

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
have the same keys (by the identity rule) with equal values, in any order. Unlike M4's struct `==`, a collection
comparison stops at the first difference: no user code runs in an equality (operators cannot define `==`), so this is
not observable. A struct or sum type holding a collection compares it with this rule, as a field.

Text form (`docs/language/06-expressions.md` 6.10), defined when every element (key and value) type has one:
`[1, 2, 3]`, `[]`, `["sword": 10, "shield": 5]` in insertion order, `[:]`. A `string` element is written as a string
literal would be: in double quotes, with `\\`, `\"`, `\$`, `\n`, `\r`, `\t`, `\0`, and `\u{X}` for any other code
point below `U+0020` and for `U+007F`; a `string?` element that is `null` is written `null`. Other elements use their
own text form (`[vec2(1.0, 2.0)]`), structs and sum types through their `toString`. So `List<Option<i32>>` has no text
form, as `Option<i32>` has none (E0205 and E0232 as in M4).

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
it came from. The one exception is a **live** collection: a host array (6.3), or a collection that a `for var` loop is
iterating at that moment (3.1). A live collection passed as an argument, or iterated by a `for` loop, is seen as it
changes; storing it anywhere still stores a copy.

The implementation shares storage and copies only when a shared storage is about to change (**copy-on-write**), so a
collection held in one place and changed there is never copied. Copies are never observable: only their cost is.

### 2.2 Representation

A collection value is one reference scalar (M4 7.1): a `ColumnStorage` for arrays and lists, a `MapStorage` for maps
(4.2), runtime support classes whose instances are VM data. It is held:

| Where                                | As                                                                            |
|--------------------------------------|-------------------------------------------------------------------------------|
| a local, a hidden local, a parameter | one JVM local of the storage class, as any reference scalar (M4 7.2, 7.3)     |
| a returned value                     | the JVM result or a reference return register (M4 7.4)                        |
| a module variable                    | a `ReferenceCell` (design 5.2), one per collection scalar of the variable   |
| a struct field                       | the field's scalar, wherever the struct is held                               |
| a variant's field                    | a reference pool slot of the storage class (M4 7.1), `null` in other variants |
| an element of another collection     | an entry of an `Object[]` column of that collection (4.1)                     |
| a host array                         | a `ColumnStorage` of the VM's definition, wrapping the host's arrays (6)      |

Global variables of collection types cannot be defined by the host in M5 (`ScriptType` has no collection tokens), and
exported functions taking or returning collections are not callable from the host (section 9). A storage holds no
reference to generated classes, so collections never keep a unit from unloading, and they are the VM's state as the
brief requires.

### 2.3 Holders, owned and borrowed values

Each storage has two counters, both `int` fields: **holders**, the number of places that hold it, never less than the
truth (it may be more), and **pins**, the number of loops and host bindings that make it live (3.2).

The lowering classifies every collection scalar of every value an expression produces as **owned** (already counted
for this value) or **borrowed** (counted for the place it was read from):

| Owned                                                | Borrowed                                                     |
|------------------------------------------------------|--------------------------------------------------------------|
| a literal, a `filled`, `toList` or `toArray` result  | a read of a local or hidden local                            |
| the result of a call (functions return owned values) | a read of a module or global variable, a field, an element   |
| a value removed from a collection (`removeAt`...)    | a read of a map value, a parameter, `self`                   |
| a retained value (below)                             | a loop variable or alias                                     |

Operations on them, all static runtime methods that accept `null` (an unused sum-type slot) and do nothing for it:

- **retain**, applied to a borrowed value that is **stored**: into a local or hidden local, a module variable, a
  field or element of a place, a map, a construction, a return, a capture (M6), or the argument of `add`, `insert`,
  `[]=` and `filled`. It increments `holders`, unless the storage is pinned: then it returns a **copy** (2.4), so that
  nothing but its place shares a live storage. An owned value is stored as it is (a move).
- **release**, applied when a holder stops holding: when a local's scope ends (on every normal exit: the end of its
  block, `break`, `continue`, `return`; 5.4), when a place is overwritten (after the store), and to an owned value
  that a non-storing use consumed (a member read, an index, an iteration, `==`, a text form, an argument), right after
  that use. It decrements `holders`.
- **borrow** and **release borrow**, around the calls whose arguments are read from a place the callee could reach:
  a module variable, a global, a field, element or map value of one, or a `for var` alias whose collection is one of
  these. Borrowing increments `holders` for the call, so that if the callee changes that place, it copies first and the
  parameter keeps its value; on a pinned storage it does nothing, which makes the argument live (2.1). Calls here are
  those that can run script code: functions, methods, operators, the text-form helpers (which call `toString`, 5.3).
  An argument read from a local needs nothing: no callee can reach the caller's locals.

`holders` saturates at `Integer.MAX_VALUE`: a saturated storage is shared forever, so it is copied before every
change. Every increment comes with a holder or a borrow, and a decrement only follows the end of one. A trap skips the
releases of the call it ends, which leaves counts too high, never too low; dropping a storage (or clearing it)
releases nothing in its elements, with the same effect. So `holders` is never less than the truth, and **`holders` at
most 1 means that the place being changed is the only holder.** Too high a count costs at most one copy per place,
which the next change of that place makes: after it, the place holds a fresh storage counted exactly.

Two consequences keep the cost where it belongs. Reading a collection never touches a counter: `enemies.length`,
`enemies[i].hp` and passing `enemies` held in a local are free. And a collection held in one place and changed there
(a module variable updated every frame) never has `holders` above one, so it is never copied, including when functions
read it into `let` locals each frame, since those locals release it when they end.

### 2.4 Copy-on-write

**Resolving a place** for a change (1.4 step 4, the start of a `for var` loop, 3.1) walks its path from the root. For
each collection on it: read the storage from its holder; if `holders > 1`, **detach**: make a copy, store the copy in
the holder (the copy has `holders` 1), and release the original; then go on into the (now unique) storage's element.
The copy is shallow: an element that is a collection is shared between the original and the copy, and retained once
more (with retain's rule: a pinned element is copied instead). So a list of lists is copied one level at a time, as
each level is changed.

A detach made for a change gives the copy the original's capacity, so that an `add` after it does not grow again. The
shared **empty storage** of an empty literal (1.2) starts saturated, so its first change detaches it like any shared
storage; there is one per element layout per installed unit, created when the unit is installed in a VM (8.4).

**`toList` and `toArray`** share their storage (a retain): an array and a list with the same elements have the same
columns, and only the static type says which operations apply.

### 2.5 What allocates

Element reads and writes, `length`, `get`, `contains`, map lookups and updates of present keys, iteration of every
form, releases, borrows and retains of storages that are not pinned **never allocate**. Allocation happens only in
runtime support methods of the storage classes, each of which is an allocation point for M8 (section 16):

| Allocation point                           | Allocates                                                       |
|--------------------------------------------|-----------------------------------------------------------------|
| a non-empty literal, `filled`              | a storage and its columns at exactly the length                 |
| growth (`add`, `insert`, map insertion)    | columns of double the capacity (4.3)                            |
| a detach, a retain of a pinned storage     | a storage and its columns                                       |
| map index growth and compaction            | the index, hash and removal arrays (4.4)                        |
| a text form                                | the strings and a `String[]` of the element texts               |
| the VM's iteration stack                   | its array, doubled when a nesting depth is first reached (3.2)  |

`removeAt`, `swapRemove`, `removeLast`, `remove` and `clear` never shrink storage.

## 3. Element access and stale handles

### 3.1 The language rules

1. **No element reference outlives its statement.** `c[i]` and `m[k]` name an element for the duration of the
   operation they are part of, and are resolved again at every use. An index or key is a plain value: it never goes
   stale, it can only be out of range (`index out of bounds`) or absent (`key not found`).
2. **`for var` aliases.** The variable of `for var e in c` (and `for i, var e in c`, `for k, var v in m`) is the
   element itself for the body of one iteration: reading `e.hp` reads the element, `e.hp -= 1` writes it, at once. A
   `for var` loop makes its collection unique (2.4) and **live** for its duration, together with every collection on
   the path of its place (`squads[i].members` makes both `squads` and that `members` live).
3. **A live collection cannot change its length or be replaced.** While live: `add`, `insert`, `removeAt`,
   `swapRemove`, `removeLast`, `clear`, a map insertion of a new key and `remove` on it trap with `collection modified
   during iteration` before changing anything; so does any write that would replace it in its holder (an assignment
   to its variable or field, the overwrite of the element or map value that holds it). Writing its elements, and
   replacing values of present map keys, is allowed and goes into the same storage.
4. **Storing a live collection stores a copy** (2.3), of its elements as they are at that moment. Passing it as an
   argument, or iterating it with another `for` loop, does not copy: those see it live.
5. **A `for` loop without `var` iterates a value**: the collection as it was when the loop began. Changing the
   collection's variable during the loop (adding, removing, writing elements, assigning it) changes the variable, not
   what the loop iterates, and is allowed: the first such change copies the storage once (2.4). The exception is a
   live collection: the loop sees each element as it is when the loop reaches it, and rule 3 keeps its length fixed.
   The loop variable is a copy of the element made at the start of each iteration.
6. **Statically visible conflicts are compile errors.** In the body of a `for var` loop (its own statements, not the
   functions they call), a changing method or an assignment whose target is the loop's place, or a place on its path,
   is E0285: `cannot change the length of 'enemies' while a 'for var' loop iterates it`, `cannot assign 'enemies'
   while a 'for var' loop iterates it`. A target is on the path when it names the same root and the same fields, and
   each of its indices or keys is the same immutable local or the same literal as the loop place's; any other target
   is checked at run time by rule 3. Nothing is a compile error for loops without `var` (rule 5).

These rules make a stale handle impossible by construction: an alias exists only while its storage cannot be
reallocated, shifted or detached, and every other access names its element afresh.

### 3.2 Pins and the iteration stack

A storage's **pins** count what makes it live: each running `for var` loop that iterates it or passes through it, each
running `for` loop over it while it is already live, and, for a host array, one permanent pin (6.3). Rule 3's checks are
`pins > 0` tests in the runtime methods that change length (`collection modified during iteration`) and in the
**replacement check** that the lowering emits before overwriting a place holding collection scalars (5.4); rule 4 is
retain's `pins > 0` test.

The VM owns an **iteration stack** (`IterationStack`, reached through a linkage entry, 8.4) on which every collection
loop registers, so that a trap can undo it:

- `enterAlias(storage)`, once per collection on a `for var` loop's path, root first, after the loop resolved its
  place: increments `pins` and pushes the storage;
- `enterRead(storage)`, for a loop without `var`: if the storage has `pins > 0`, increments `pins` (a live
  iteration); otherwise increments `holders` (a snapshot: from now on a change through any place copies first, and
  rule 5 follows); it pushes the storage and which counter it incremented;
- `exit(count)`, at every exit of the loop (its end, a `break`, and each `return`, or `break` or `continue` of an outer
  loop, that leaves it; 5.4): pops the loop's `count` entries and decrements the counter each incremented.

Release borrow likewise decrements `holders` only if the storage has `pins == 0`, which is the state it had when
borrowed: a storage cannot become pinned while a counted borrow holds it (resolving it for a `for var` would find
`holders > 1` and detach), nor lose its last pin while an uncounted borrow runs (pins end in the order they began).

Every host entry (`HostEntry`, `docs/design/05-06-traps.md` 5.6) records the stack's depth when it is entered, and
when a throwable leaves it, unwinds the stack to that depth, undoing each entry. So a trap leaves no storage pinned,
and a trap in a nested host entry (a host function calling back into the VM from inside a loop) undoes only its own
loops. The stack is not saved (M7): no pin outlives a call from the host, so a VM between calls has no pins besides
host arrays' own.

### 3.3 Checked cases

Each case below has a script test (12.2).

- `for var e in list { list.add(x); }`: E0285.
- `for var e in list { f(); }` where `f` adds to the module variable `list`: trap in `f`, at the `add`.
- `for var e in list { list = []; }`: E0285; the same assignment made by a callee: trap at the assignment.
- `for var m in squads[i].members { squads.removeAt(j); }`: E0285, since `squads` is on the path.
- `for var m in squads[i].members { squads[j] = s; }` with `j == i` at run time: trap at the store, which would replace
  a live `members`; with `j != i`, allowed.
- `for var m in squads[i].members { squads[j].hp = 1; }`: allowed, a write of an element of the live `squads`.
- `for var e in list { let copy = list; }`: allowed; `copy` is a copy made at that moment.
- `for var e in list { g(list); }` where `g` writes `list[0]` through the module variable: allowed, and `g`'s
  parameter sees the write, since `list` is live.
- `for var a in bodies { for b in bodies { a.velocity += force(a, b); } }`: allowed, without a copy; the inner loop
  sees `a`'s writes (live).
- `for e in list { list.add(e); }`: allowed; `list` doubles, the loop sees the old elements only, one copy is made.
- `for e in list { list[0].hp = 0; }` in a function called from `for var x in list`: allowed; the write is seen (live).
- `for i, e in list { if e.dead { list.removeAt(i); } }`: allowed, and wrong: `i` indexes the old value (rule 5), not
  the shrinking list. Remove with a backward index loop
  (`var i = list.length; while i > 0 { i -= 1; if list[i].dead { list.swapRemove(i); } }`), or M6's `removeWhere`.
- `for i in 0..list.length { list.removeAt(i); }`: `index out of bounds` once `i` reaches the shortened length.
- `for var e in list` where `list` is shared with a `let` local: the loop detaches `list` first; the local keeps the
  old value.
- `f(list)` where `f` changes or assigns the module variable `list`: the borrow makes `f`'s change copy first, so the
  parameter keeps its value.
- A host function called in a `for var` loop calls `vm.call(...)`, which traps, and catches the trap: the inner host
  entry unpins only its own loops, and the outer loop goes on pinned.
- `particles.bind(...)` from a host function while a script loop iterates `particles`: `IllegalStateException` to the
  host (6.2), which reaches the script as a `java exception` trap.

### 3.4 Why the rules hold

- **No alias writes into storage someone else holds.** A `for var` resolves its path, so each storage on it has
  `holders` 1 when it is pinned. While pinned, retain copies instead of counting, and borrows do not count, so `holders`
  stays 1: no detach can move the place away from the storage, and an assignment of the place is refused (rule 3).
- **No alias writes into a reallocated or shifted array.** Growth, insertion, removal and clearing refuse a pinned
  storage, so the columns a loop hoisted (5.2) are the storage's columns until the loop exits.
- **Snapshots are stable.** A loop without `var` over an unpinned storage holds a counted borrow, so every change
  through any place copies first; the storage it iterates never changes.
- **Counters never drift below the truth**, and the stack restores pins after a trap (2.3, 3.2). Rules 4 and 5 depend
  only on pins, which are exact; which changes copy depends on `holders`, which is not, but copies are not observable.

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
the brief's "no lowering where it does not pay": the struct rules apply only when there are several scalars.

Element *i* is entry *i* of every column. Unused entries (beyond the length, or the slots a variant does not use, M4
7.1) hold neutral values (`0`, `0.0f`, `false`, `null`): every element is fully defined, which M7's save relies on, and
no removed element keeps a host object reachable.

### 4.2 Storage classes

Three final classes of the runtime support package (`be.imgn.script.internal.runtime.support`), fixed for every
layout:

- **`ColumnShape`**: immutable, the description of a storage's columns: their kinds in order, which reference columns
  hold collections (so that a copy retains them), and the element type's logical layout (`LayoutDescription`, M4 7.1:
  field and variant names, each field's slots) and display name, for M7 and M9. Generated code never reads it; it passes
  it to `create`.
- **`ColumnStorage`**: arrays, lists and host arrays. Fields: the shape, `length`, `capacity`, `holders`, `pins`, and
  one array of columns per kind (`int[][]`, `float[][]`, `boolean[][]`, `byte[][]`, `Object[][]`), the column of kind
  *k* and number *n* (the *n*-th column of that kind in layout order) at index *n* of its kind's array.
- **`MapStorage`**: maps (4.4): the same counters and columns, for its entries (the key's columns, then the value's),
  plus its index.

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
- `removeAt(i)` and `insert(i, v)` shift each column with `System.arraycopy`, `swapRemove(i)` moves the last element
  into `i`; each removal then writes neutral values into the entry it vacated. `clear()` writes neutral values into the
  first `length` entries of the reference columns (primitive entries beyond the length are never read) and sets the
  length to 0. None shrinks the capacity.
- The element a removal returns is owned: the storage stops holding its collections, which move to the result.

### 4.4 Maps

A `MapStorage` keeps its entries **in insertion order** in its columns, as a list does, with three more arrays:
`hashes` (each entry's key hash), `removed` (a `boolean` per entry) and `index`, an open-addressing table of entry
numbers (`-1` for an empty slot) whose size is a power of two at least twice the entry capacity.

- **Hash.** Defined on the key's scalars in layout order: `h = 31 * h + s` from `h = 0`, where `s` is the value of an
  `int` scalar or tag, `1` or `0` for a `bool`, `Float.floatToIntBits` of an `f32` (`Floats.keyBits`, one bit pattern
  for every NaN, distinct ones for `0.0` and `-0.0`), and `String.hashCode()` for a `string`, all specified by the JLS
  and the JDK. The table spreads it (`h ^ (h >>> 16)`, in `MapStorage.firstSlot`) and probes linearly. Unused variant
  slots are neutral (4.1), so equal sum-type keys hash equally. No identity hash code is involved, and the hash only
  decides where a lookup looks, never what it finds or the order of anything.
- **Key equality** is the identity rule per scalar: `int` and tag equality, `Floats.identical` for `f32`,
  `String.equals` for strings.
- **Lookup** (`$find`, 5.3) probes from `firstSlot(h)` until an empty slot (absent) or an entry with the same hash, not
  removed, whose key scalars are equal.
- **Insertion** of a new key appends an entry (`appendEntry(h)`, which traps if pinned) and records it in the index;
  replacing the value of a present key writes its value columns in place and keeps its position.
- **Removal** marks the entry removed, writes neutral values into its columns and decrements the length; its index
  slot stays, as a tombstone the probe skips. Re-inserting the key appends a new entry at the end.
- **Growth and compaction.** When `appendEntry` finds the entry columns full, it compacts them if at least half the
  entries are removed (moving the live ones down in order and rebuilding the index from `hashes`), and otherwise
  doubles the capacity and rebuilds the index. Neither runs while the map is pinned, since insertion traps first.
- **Iteration** walks entries 0 to the entry count, skipping removed ones: insertion order, the same on every machine.
- `clear()` neutralises the entries, empties the index and sets both counts to 0.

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
    aload $s; invokevirtual ColumnStorage.detach()ColumnStorage; astore $s
    ldc #enemies; aload $s; invokevirtual ReferenceCell.set(Object)V
L:  aload $s; iconst_2; invokevirtual ColumnStorage.intColumn(I)[I; astore $c
    aload $s; iload i; invokevirtual ColumnStorage.checkIndex(I)I; istore $k
    aload $c; iload $k; aload $c; iload $k; iaload; iconst_1; isub; iastore
```

A tag is read with `baload` followed by a masking of the sign (`sipush 255; iand`, emitted by one named emitter method,
`emitTagRead`), and stored with `bastore` of the `int`'s low byte; a reference with `aaload` and a `checkcast` to the
scalar's class. A collection scalar is never written by a bare store when the place may hold one already: the
replacement check and the release come with it (5.4).

### 5.2 Loops

A collection loop compiles to a plain counted loop over the hoisted columns, so that C2 recognises a counted loop, moves
the range checks of the column accesses out of it by loop predication (`$n` is at most every column's length), and
can vectorise a body without calls:

```
for var p in particles { p.position += p.velocity * dt; }       // Particle { position: vec3, velocity: vec3 }

    ...resolve the place 'particles' into $s (2.4)...
    ldc #iterations; aload $s; invokevirtual IterationStack.enterAlias(ColumnStorage)V
    aload $s; iconst_0; invokevirtual ColumnStorage.floatColumn(I)[F; astore $px       // the six float columns,
    ...                                                                                // only those the body uses
    aload $s; invokevirtual ColumnStorage.length()I; istore $n
    iconst_0; istore $i
Lt: iload $i; iload $n; if_icmpge Le
    aload $px; iload $i; aload $px; iload $i; faload; aload $vx; iload $i; faload; fload dt; fmul; fadd; fastore
    ...y, z...
    iinc $i 1; goto Lt
Le: ldc #iterations; iconst_1; invokevirtual IterationStack.exit(I)V
```

- **Hoisting.** The columns the body uses and the length are read into hidden locals once, after `enter...`. They stay
  valid for the whole loop: the storage cannot grow, shift or be detached (3.4) while pinned, nor change at all while
  snapshotted, and a live storage changes only in its entries, which the loop reads afresh at each access.
- **Aliases** have no locals of their own: each use of `p.position.x` is a column access at `$i`, read or written in
  place, so that two uses see each other's writes and writes made by calls in between. A use as a whole value (`f(p)`,
  `let q = p`) reads every scalar.
- **Loop variables without `var`** are copied at the start of each iteration into their scalar locals (M4 7.2), only
  the scalars the body reads; for a snapshot these are the same values every read would give, for a live storage they
  make the variable a value, as rule 5 says.
- **Index variables** are the counter `$i` itself, immutable to the body. **Maps** iterate `$i` over the entry count,
  hoisting the `removed` array too and skipping removed entries; keys are copied like variables without `var`.
- **Exits.** `IterationStack.exit(count)` runs at the loop's end and before every `break` that leaves it, each `return`
  inside it and every `break` or `continue` of an outer loop that leaves it (5.4), `count` being the number of
  entries the loop pushed (one, or one per collection on a `for var` loop's path).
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
| `$slot$n`   | `(MapStorage, key scalars...)I`  | the entry of a key, appending one with the key if it is absent   |

`S` is the storage class; `n` numbers the collection types of the unit in order of first use, so the same source gives
the same bytes. A helper hoists its columns like a loop. `$text$n` builds the element texts into a `String[]` (the
`anewarray` of `String` the audit already admits) and joins them with `TextForms.list` or `TextForms.map`, quoting
strings with `TextForms.quoted`. Helpers take at most 128 parameter slots (a storage and a key of at most 127
scalars), within the JVM's 255; none returns through the registers. Value columns of `$slot$n`'s result are written by
the caller, so that values never pass through a helper. Helpers have no line numbers of their own: a trap inside one
(a `toString` that traps) is reported at the line of the expression that called it, and `ScriptStacks` leaves helper
frames out, as it leaves out bridges' (M4 7.10).

Copying, growth, shifting, neutralising and the index maintenance do not depend on the element layout beyond the shape,
so they are written once in Java, in the storage classes.

### 5.4 Lowering

The lowering (`docs/design/03-04-lowering.md` 3.4) takes collection operations apart in its one walk, after scalar
expansion, with new lowered-only nodes: `ColumnRead` and `ColumnWrite` (an element scalar at an index, through a
hoisted or fetched column), `PlaceResolution` (2.4's walk), `CollectionLoop` (the counted loop of 5.2), `Ownership`
(retain, release, borrow, release borrow, replacement check) and `HelperCall`. Rules, in addition to M4 7.5's:

1. **Element operands.** An element read `c[i]` used as an operand is impure (another operand may change the
   collection), so M4's rule 1 stores it into hidden locals when a later operand has an effect, like a module variable.
   A field read of an element reads only that field's columns, as M4 reads only a field's cells.
2. **Ownership.** Each collection scalar of each value carries its classification (2.3). A store of a borrowed scalar
   gets a retain; a non-storing consumer of an owned scalar gets a release after it. For a call, the releases of its
   owned arguments come **after the call's register reads** (M4 7.4: nothing may run between the call and them).
3. **Places.** An assignment, compound assignment or changing method whose target holds collection scalars (a
   collection, or a compound value with collection fields) evaluates per 1.4, then emits a **replacement check** on
   each collection scalar of the old value (`requireUnpinned`, trapping before any store), then the stores, then a
   release of each old scalar. All checks come before the first store, so a trap leaves the place unchanged.
4. **Scope exits.** Every local and hidden local with collection scalars is released when its scope ends. Every
   collection loop exits the iteration stack when it ends. At each `break`, `continue` and `return`, the lowering emits
   the releases and loop exits of every scope the jump leaves, innermost first, after evaluating a returned value into
   hidden locals (retained if borrowed) and **before writing the return registers**, so that M4's register invariant
   holds. Statement scopes (`StatementScopes`, 3.4) group the hidden locals of one statement, so their releases run at
   the end of that statement.
5. **Places for the iteration.** A `for var` loop resolves its place (2.4) for every collection on its path and enters
   each, root first; a loop without `var` evaluates its collection as an ordinary operand (borrowed or owned; an owned
   one is released after the loop exits).
6. **Spilling** (M4 7.5) is unchanged: collection loops are needy, as every loop is; ownership calls and helper calls
   are ordinary calls, and a borrow's release is placed in the evaluation point of its call.

Code size (`ModuleSizeCheck`, M4 7.11) weighs the new nodes as it weighs M4's, by a bound of what they emit measured on
real classes (column accesses, the loop's prologue per hoisted column, ownership calls), and counts each helper as a
method of the unit, with its constant-pool members. `ModuleSizeCheckTest` checks the weights against real classes.

## 6. Host arrays

### 6.1 API

```java
HostArray particles = vm.defineHostArray("particles", ScriptType.of(Particle.class));
particles.columns();                    // [position.x float[], position.y float[], ..., alive boolean[]]
particles.bind(count, xs, ys, zs, vxs, vys, vzs, alive);   // the host's arrays, in column order
particles.setLength(count + 1);         // after the host filled one more entry of every array
```

- `Vm.defineHostArray(String path, ScriptType elementType)` defines, at a global path
  (`docs/language/11-scopes-snippets-and-modules.md` 11.1), a **host array** whose script type is `Array<T>` for the
  element type: `I32`, `F32`, `BOOL`, or `ScriptType.of(R)` for a record `R` declared or mapped as a struct (M4 8.1),
  so an engine struct or a vector type. It returns a `HostArray` handle, initially of length 0 with empty columns.
  `Vm.hostArray(String path)` returns the handle of an existing one; `vm.variable` refuses a host array's path, and
  `vm.hostArray` a variable's.
- `HostArray.columns()` lists the columns as `HostColumn(String name, Class<?> arrayClass)` records in column order:
  the scalar paths of 4.1 with `.` for `$` (`position.x`, `target.tag`, `target.float0`), or `value` for a scalar
  element type; the array class is `int[].class`, `float[].class`, `boolean[].class` or `byte[].class` (tags).
- `HostArray.bind(int length, Object... columns)` replaces every column and the length at once. `setLength(int)`
  changes only the length. `length()`, `name()` and `elementType()` read them back.

`HostArray` and `HostColumn` are new public types of `be.imgn.script`; nothing else changes shape (section 11).

### 6.2 Validation and binding

`bind` checks, before it changes anything, with `IllegalArgumentException` naming the column: one array per column,
none `null`, each of exactly the column's array class, no array given twice (two columns sharing one array would make
two fields one), and `0 <= length <=` every array's length. `setLength` checks the last condition against the bound
arrays. An element type with a reference scalar (a `String` or declared-class component, at any depth) is refused by
`defineHostArray`: the brief asks for primitive arrays, and a host's reference array could hold `null` or another class
behind a non-null script type at any time, which generated code would have to check at every read. Sum types are
accepted (an `Option` of a nested record, from a nullable component, M4 8.2): their tags are a `byte[]` column, and a
tag the host writes outside the type's variants reads as the **last variant** everywhere, since every tag consumer is
a switch whose default case is the last variant (M4 7.7); no runtime code indexes anything by tag. Contents are never
validated: the host owns them.

The arrays stay the host's: `bind` copies nothing, scripts read and write them in place, and the host reads and
writes them whenever it runs on the VM's thread: between calls, or from a host function a script calls, whose writes
the script then sees. A host that binds the same arrays in two VMs on two threads makes its own data race.

`bind` and `setLength` throw `IllegalStateException` while a script loop iterates the host array (its pins above its
permanent one, 6.3), which can happen only from a host function called inside such a loop: the loop's hoisted columns
and length would otherwise go stale. A `HostArray` of a retired definition refuses every use with
`IllegalStateException`, as `GlobalVariable` does.

### 6.3 Semantics in scripts

A host array is an `Array<T>` global: its elements are places (`particles[i].hp -= 1`, `for var p in particles`),
indexed against the length the host set. Its storage has one permanent pin, so it is always **live** (2.1):

- the binding cannot be assigned, as a whole or by compound assignment: E0286 (`'particles' is a host array: its
  elements can be changed, but not the array itself`); an `Array` has no length-changing method;
- storing it copies its elements into a script-owned array (`let snapshot = particles;`, a field, `toList()`), which is
  then an ordinary value, independent of the host's later writes;
- a loop over it, with `var` or without, sees each element as it is when reached; a function it is passed to sees it
  live too.

Host arrays are visible to every module and snippet, as globals are (`vm.snippet("particles.length > 0", ...)`), and
snippets may write their elements. They are not saved unless the host opts in (M7).

### 6.4 Definition, redefinition, threading

A host array is a global definition (`docs/design/05-09-redefinition.md` 5.9) whose signature is
`HostArraySignature(element type, record class)`. Compiled code depends on it by path and signature and links to its
storage through a linkage entry (8.4), so a module's loops read the host's current arrays and length at each loop
start. Redefining it with the same signature keeps the definition, its storage, its binding and its handles; another
signature follows 5.9's table (refused while a module depends on it, otherwise the old one is retired). Every
`HostArray` method runs on the VM's thread, as every `Vm` method does, and may be called from a host function while a
script runs, under 6.2's rule. A host array holds no generated class, so it never keeps a unit from unloading.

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

New in `be.imgn.script.internal.runtime.support`: `ColumnShape`, `ColumnStorage`, `MapStorage` (4.2) and
`IterationStack` (3.2). `Floats` gains `keyBits(F)I` (`Float.floatToIntBits`, kept in a helper so that `Float` stays
off the allowlist), and `TextForms` gains `quoted(String)String`, `list(String[])String` and
`map(String[], String[])String`. `Traps` gains the three new kinds (8.5). Every storage method that generated code
calls is static or final and small enough for the JIT to inline, except the allocating ones (2.5), which are kept out
of line.

### 8.2 Allowlist additions (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4)

New members, all of milestone 5 (the plan may rename them, and this list changes with it):

- `ColumnStorage`: `create`, `length`, the five column accessors, `checkIndex`, `checkInsertIndex` (element access,
  5.1); `isShared`, `detach`, `appendSlot`, `insertSlot`, `removeAt`, `swapRemove`, `removeLast`, `clear` (list
  operations, 4.3);
- `MapStorage`: `create`, `length`, `entryCount`, the column accessors, `removedColumn`, `hashColumn`, `indexColumn`,
  `firstSlot`, `appendEntry`, `removeEntry`, `clear`, `isShared`, `detach` (maps, 4.4 and 5.3);
- both storage classes' static `retain`, `release`, `borrow`, `releaseBorrow` and `requireUnpinned` (ownership, 2.3);
- `IterationStack.enterAlias` and `enterRead` (one of each per storage class) and `exit` (loops, 3.2);
- `Floats.keyBits(F)I` (`f32` key hashes, 4.4); `TextForms.quoted`, `list` and `map` (text forms, 1.6).

Types: the four classes are support types, and the column array types (`int[]`, `float[]`, `boolean[]`, `byte[]`,
`Object[]`) are already admitted by the row "arrays of any of these, and of primitives". `ColumnShape` appears only as
an `ldc` constant's type and in `create`'s descriptor.

### 8.3 Audit changes

The audit (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4) rejects every array load and every primitive array
store today. M5 admits exactly the instructions of the five column kinds: `iaload`, `iastore`, `faload`, `fastore`,
`baload`, `bastore` (both `byte[]` and `boolean[]` use them), and `aaload` (`aastore` was already admitted).
`arraylength`, `newarray`, `multianewarray`, `anewarray` of anything but `String`, and the loads and stores of `char`,
`short`, `long` and `double` arrays stay rejected: generated code never needs a column's capacity, and never creates
an array besides the interpolation's and the text form's `String[]`.

Why this is safe: an array instruction reaches the elements of an array the class already holds, never a class, a
member or a static state. The arrays compiled code holds are columns returned by the storage accessors, the `String[]`
it creates, and opaque Java arrays the host's members return, which no script can index (E0288). A hand-built class
could read or write an opaque Java array it was given, as it can already `aastore` into one; the engine loads only
the classes its own compiler emits, and M8's data-flow check of handlers and `aastore` (5.4) extends to the array
operand of every admitted array instruction. `SandboxAuditTest` gains classes with each still-rejected instruction.

### 8.4 Linkage entries (`docs/design/05-02-generated-code-and-vm-state.md` 5.2)

- **iteration stack**: the VM's `IterationStack`, for collection loops (3.2);
- **collection shape** `descriptor`: a `ColumnShape` built for this installation, for literals and `filled`;
- **empty collection** `descriptor`: this installation's empty storage of that shape (2.4), for `[]` and `[:]`;
- **host array** `path: signature`: the VM's storage of that host array (6.4).

A shape descriptor is the element (or key and value) layout's column kinds, collection flags and logical layout,
written as a string, so the same source gives the same bytes. Shapes and empty storages are made per installation:
structurally equal shapes are interchangeable, and storages never compare shapes. A unit's module variables of
collection types use M3's `ReferenceCell` entries, one per collection scalar.

### 8.5 Traps

- `INDEX_OUT_OF_BOUNDS` (extended), `index out of bounds`: `c[i]`, `insert`, `removeAt` or `swapRemove` out of range;
- `KEY_NOT_FOUND` (new), `key not found`: `m[k]` read, or updated with `op=` or through a field, for an absent key;
- `COLLECTION_MODIFIED_DURING_ITERATION` (new), `collection modified during iteration`: a length change or a
  replacement of a live collection (3.1);
- `COLLECTION_TOO_LARGE` (new), `collection too large`: a length above the maximum (4.3); M8 raises it for its
  configurable cap too;
- `INVALID_ARGUMENT` (extended), `invalid argument`: `filled` with a negative length.

Each is raised inside a runtime method called from the script line of the operation, so the script stack trace shows
that line, as for `substring`'s traps (M1). A trap leaves every storage consistent: checks run before any change, and
the iteration stack is unwound by the host entry (8.6).

### 8.6 Host entries

`HostEntry.wrap` (M4 7.4) gains the iteration stack: it records the stack's depth on entry (a `foldArguments` step
reading `IterationStack.depth()`) and, in the handler that already clears the reference registers when a throwable
leaves, unwinds the stack to that depth (`unwindTo`, runtime code, not on the allowlist). The normal path is unchanged:
balanced loops leave the depth as they found it. Module initialisers, snippets, exported-function call sites and
bridges all go through it, so every way into script code is covered.

### 8.7 Warm-up

`RuntimeWarmUp`'s module adds: a list, an array and a map of `i32`, of `string`, of a struct with a `bool`, a sum type
and a nested collection, and keyed by a struct; every member of 1.3 on each; a `for var` and a snapshot loop over each,
a live read inside a `for var`, a detach, a retain of a pinned storage, the text form and `==` of each; a host array
bound, iterated and copied; and a trap inside a `for var` loop, so that the host entry's unwinding runs.
`WarmUpCoverageTest` extends to these paths: no class is initialised and no `LambdaForm` spun afterwards.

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
  host array definitions are part of `VmDefinitions` snapshots like any global definition.
- **State after a trap.** Writes made before the trap stay (`docs/language/15-runtime-errors.md` 15), including element
  writes through an alias and partial loops; no storage is left pinned, and counts are at worst too high (2.3).

## 10. Diagnostics

New codes (each with script tests and an entry in `docs/DIAGNOSTICS.md`):

- **E0116** `a literal cannot mix list elements and map entries`
- **E0283** `'%s' cannot be a map key: keys are i32, f32, bool, string, and structs and sum types made only of those`
- **E0284** `'%s' changes its collection, so it needs a variable or field that can be assigned`; `'for var' changes
  the elements it iterates, so it needs a variable or field that can be assigned`
- **E0285** `cannot change the length of '%s' while a 'for var' loop iterates it`; `cannot assign '%s' while a 'for
  var' loop iterates it`
- **E0286** `'%s' is a host array: its elements can be changed, but not the array itself`
- **E0287** `a map is iterated with two variables: 'for key, value in map'`; `a range has one loop variable`; `'var'
  applies to the element: write 'for i, var e in c'`; `a range's variable cannot be 'var'`
- **E0288** `cannot index a value of type '%s'`

Changed: E0216 (changing methods and element places of `let` locals and parameters: `cannot change 'items' because it is
a 'let' variable`), E0226 (non-empty collection literals are not constant), E0228 (its description: ranges and
collections), E0237 (no longer for `Array`, `List`, `Map`), E0257 (not for cycles through a collection), E0259 (a
collection counts one level; recursive data is not counted again), E0262 (literals and `filled` without an expected
type), E0277 (`Array`, `List`, `Map`), E0279 (collections), E0280 (`'()' can only be a type argument of 'Option' or
'Result'`). Reused: E0204, E0205 and E0232 (no text form), E0202 (`==` on collections of types without `==`), E0210
(element and key types, index types, patterns on collections), E0230 (unknown members, `removeWhere` included), E0111
(`[` in a pattern). The messages above are final for the plan; the script tests pin them.

## 11. Public API summary

`Vm.defineHostArray(String, ScriptType)` and `Vm.hostArray(String)`; the new public types `HostArray` (`name`,
`elementType`, `columns`, `length`, `bind`, `setLength`) and `HostColumn` (a record: `name`, `arrayClass`); the
`TrapKind`s `KEY_NOT_FOUND`, `COLLECTION_MODIFIED_DURING_ITERATION` and `COLLECTION_TOO_LARGE`, with
`INDEX_OUT_OF_BOUNDS` and `INVALID_ARGUMENT` documented for their new causes; `vm.function`, `vm.call` and
`vm.variable` refusing collection signatures and host arrays (9). No collection crosses to Java as an object, and no
`ScriptType` names a collection. Nothing else changes shape.

## 12. The script test suite

### 12.1 Fixtures

A new setup form `// setup: hostarray PATH: TYPE = [(v1, v2, ...), ...]` defines a host array of `TYPE` (`i32`, `f32`,
`bool`, or a fixture record declared or mapped by a struct directive) bound to new arrays holding the listed elements,
each a parenthesised list of its scalars in column order (a scalar element type writes bare values: `[1, 2, 3]`). New
fixture records: `Particle(Position position, Position velocity, boolean alive)` and `Slot(int id, @Nullable Position
target)` (a tag column). New fixture host functions acting on the file's host array named `particles`:
`hostArrays.setLength(i32)`, `hostArrays.rebind()` (binds copies of its arrays, so the length stays) and
`hostArrays.setX(i32, f32)` (writes the first `float` column from Java); the first two report the host's
`IllegalStateException` as a `java exception` trap when a loop iterates the array.

### 12.2 Directories

- `collections/arrays/`, `collections/lists/`, `collections/maps/`: every member of 1.3 on scalar, string, struct,
  sum-type and nested element types, bounds and their traps, `get` and `removeLast` on empty collections, `swapRemove`
  of the last element, growth past several capacities, map insertion order, replacement keeping position, removal and
  re-insertion, compaction (many removals, then insertions), `f32` keys with NaN and `-0.0`, struct and sum-type keys,
  E0283.
- `collections/literals/`: list and map literals, `[]`, `[:]`, expected types in every position of 1.2 (variables,
  arguments, fields, returns, `add`, `[]=`, `filled`, nested literals, `==`), inference from the first element that
  needs none, E0262, E0116, duplicate keys, empty literals as field defaults and constants, E0226.
- `collections/values/`: value semantics (2.1) through every way of storing (assignment, fields, elements, map values,
  returns, pattern bindings), parameters keeping their value when the callee changes the module variable they came
  from, nested collections changed one level at a time, structs holding collections copied and changed, a collection
  changed in one place every frame (with a Java test checking it is never copied, 13).
- `collections/iteration/`: every form of 1.5, `_`, index and key variables, `break`/`continue`/`return` out of
  nested collection loops, snapshot loops whose collection changes during the loop (rule 5), loops over temporaries,
  E0228, E0287.
- `collections/aliases/`: `for var` writes, whole-element assignment through an alias, aliases on nested paths, live
  reads (3.3's table, row by row), every trap of rule 3 reached directly (E0285) and through a call, E0284, E0216.
- `collections/equality/` and `collections/text/`: `==` per element type (NaN, `-0.0`, strings, Java references),
  maps in different orders, text forms with quoting and escapes, nested collections, E0205 and E0232 for element types
  without a text form.
- `collections/types/`: element-type restrictions (`List<()>` E0280, opaque elements), invariance (E0210), recursion
  through collections (no E0257), E0259 counting, E0277, E0288, patterns on collections (E0210, E0111), collections in
  `Option` and `Result`, struct fields and sum-type variants.
- `java/hostarrays/`: reading and writing host arrays in modules and snippets, loops with and without `var`, copies,
  host writes seen during a loop, `setLength` and `rebind` from a host function inside a loop (trap) and outside one,
  E0286, records with a tag column and an out-of-range tag reading as the last variant.
- `traps/`: each trap of 8.5 with its line, and a trap inside a `for var` loop followed by a second section that
  changes the same collection's length (no pin left behind).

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

- `ColumnStorageTest`, `MapStorageTest`: growth and capacities, shifting and neutral values after every removal,
  detach (capacity kept, collection columns retained, pinned elements copied), saturation of `holders`, `clear`, the
  maximum length (with a test-only maximum), map tombstones, compaction keeping order, index rebuilds, hash and
  identity-rule equality per scalar kind.
- `IterationStackTest`: entries and exits per loop form, unwinding by a host entry after a trap, nested host entries
  (a host function that catches the trap of an inner `vm.call` leaves the outer loop's pins intact), growth.
- `OwnershipTest`: lowered trees of every store, consumer and scope exit of 2.3 and 5.4 carry the right ownership
  nodes; and, on running scripts, `holders` read through a test hook equals the true number of holders after each
  statement of a set of programs covering locals, fields, elements, returns, loops, `break` and `return` from nested
  loops, so that counts are exact where 2.3 says they are and too high only after traps.
- `CopyCountTest`: a module-variable list changed every frame by a function that also reads it into `let` locals,
  passes it to functions and iterates it is never copied (allocation measured as in `NoAllocationTest`).
- `CollectionBytecodeTest`: the loop shape of 5.2 (columns and length hoisted before the loop, no call between the
  loop's head and back edge for a call-free body, `iinc` counter, `if_icmpge` exit), a `for var` alias with no locals
  of its own, column reads with `checkcast` only on reference columns, tag reads masked.
- `NoAllocationTest`: generated code for element reads and writes, loops of every form, `get`, map lookups and updates
  of present keys contains no `new`, `newarray`, `anewarray` (but the text form's) or `multianewarray`, and no boxing
  call; measured, 100,000 calls of a warmed-up function doing element reads and writes on lists of structs and sum
  types, `for var` and snapshot loops, map lookups by `i32`, `string` and struct keys, `get` returning `Option`s, and a
  `swapRemove` then `add` at a steady capacity, allocate less than 1 KiB in total.
- `HostArrayTest` (public API): every check of 6.2, `columns()` names and classes per element type (nested records, a
  nullable record's tag), binding and lengths seen by scripts, host writes seen in a loop, `IllegalStateException` from
  `bind` and `setLength` during a loop and from a retired handle, redefinition with the same and another signature, a
  module depending on a host array, the snapshot compile path, refusal of reference components.
- `SandboxAuditTest`: the admitted array instructions pass; `arraylength`, `newarray`, `anewarray` of `Object`,
  `caload` and `castore` are rejected; unlisted storage members are rejected.
- `ModuleSizeCheckTest`, `CompilerLimitsTest`: weights of the new nodes and helpers against real classes;
  `RegisterDisciplineTest`: releases and loop exits never sit between a register write and its reads;
  `LocalVariableTableTest`: the entries of 5.2; `ScriptStacksTest`: helper frames left out, traps in a `toString` called
  by a text form.

## 14. Examples and benchmarks

**Example.** `be.imgn.script.examples.particles`: a host owns particle columns (`float[]` positions and velocities, a
`boolean[]` alive flag) and binds them as a host array; a script integrates them each frame with `for var`, spawns
bursts into a script-owned `List` of structs it merges into the host's columns through a host function, keeps a
`Map<string, i32>` of counters, and removes dead entries with a backward index loop and `swapRemove`; a transcript test
as for the other examples.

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
- `StructArrayBenchmark.indexed`: `for i in 0..list.length { list[i].hp -= 1; }`, against the same over an `int[]`:
  ≤ 1.50×, 0 B/op.
- `StructArrayBenchmark.smallLoops`: 1,000 `for var` loops over 4-element lists per call, against the same over
  `float[]`: ≤ 1.50×, 0 B/op; this measures the iteration stack's cost.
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
- `CopyOnWriteBenchmark`: a frame function that reads a module-variable list into a `let`, passes it to a function,
  then adds one element and removes one with `swapRemove`, against the same on a Java `ArrayList` field: ≤ 1.25×,
  0 B/op at steady capacity, which shows that no frame copies the list.

A missed threshold is a finding for the implementation review, which decides between a fix and a documented
exception, as in M4.

## 15. Alternatives considered

- **Copying on every store, no sharing.** Simple and count-free, but M4's lowering stores operands into hidden locals
  in many places (rule 1, result locals, spilling), and reading a struct that holds a list into a local would copy the
  list: allocation on the paths the brief cares most about. Rejected for copy-on-write.
- **The draft's share count, never decremented.** Simpler, but a function that reads a module-variable list into a
  `let` every frame would make the next change of that list copy it, every frame. Releases at scope ends, overwrites and
  after borrows (2.3) remove that cost for a field increment and decrement; traps still only overcount.
- **Exact reference counting, releases on traps too.** Needs a `finally` path in every function that holds a
  collection, for no observable gain: an overcount costs one copy, never a wrong result.
- **Live iteration for loops without `var`** (Java's model: a loop sees later writes, length changes trap). Then
  whether a write is seen would depend on whether the storage is shared, which depends on `holders`, which may be too
  high: results would depend on an implementation detail. Snapshots (rule 5) depend on nothing but the program;
  live iteration is kept for the cases where it is exact (pins).
- **Swift's exclusivity rule** (no access at all to a collection while a `for var` modifies it): forbids the nested
  loop of n-body updates and `nearest(enemies)` inside `for var e in enemies`, the bread and butter of game code.
- **Eager copies of live collections passed as arguments or iterated**: exact value semantics, but allocation per call
  or per outer iteration in those same loops. The live exception (2.1) is deterministic, documented, and costs nothing.
- **Generation-checked handles** (the brief's other option): a handle stored anywhere, checked at every use against a
  per-element generation column. Costs a column and a check per access, and handles that outlive a statement are
  exactly what value semantics makes unnecessary; aliases in loops and plain indices cover the uses.
- **Persistent (immutable, structurally shared) collections**: every element write allocates a path; no columns.
- **Storage classes generated per layout**: section 4.2.
- **One `int[]` per tag and per `bool`**: four times the memory of `byte[]` and `boolean[]`, and a host's `boolean[]`
  could not bind.
- **Reference columns typed exactly** (`String[]`, `Hero[]`, made with `java.lang.reflect.Array.newInstance`): no
  `checkcast` per read, but reflection in the runtime, an array-store check per write, and two classes of failure to
  reason about; a `checkcast` against a constant class whose profile never fails costs about nothing in C2.
- **Merging reference pools into shared `Object` columns** (M4 17 allowed it): fewer columns for sum types, but column
  counts would differ from M4's layouts, which M7's metadata and the host column names follow.
- **Off-heap columns** through the foreign memory API: the brief makes primitive arrays the default; the benchmarks of
  14 measure them against Java arrays, and only a miss would reopen the question.
- **Maps on `java.util.HashMap`**: boxing, hash order, and identity hash codes for Java keys. **Hash-ordered maps**:
  iteration order and saves would depend on hash functions and capacities.
- **`map[key]` returning `Option`**: `get` already does; `[]` reads a value that the script knows is there, and
  traps otherwise, which makes `counts[k] += 1` and `table[k].hp -= 1` possible.
- **A length supplier for host arrays** (the draft's "length supplier"): host code would run at every loop start and
  index check, and the length could change in the middle of a loop; an explicit `setLength` between calls, refused
  during a loop, keeps it a field read.
- **Reference columns in host arrays** with a `null` check per read: costs every script read of every array, since
  code that receives an `Array` parameter does not know whether the host owns it.
- **Host arrays declared on the engine builder** (the draft): the arrays are per-VM game data, so the definition is a
  VM global, with 5.9's redefinition rules.
- **`removeWhere` in M5** with a predicate syntax of its own (section 7).
- **`sort()` in M5** for scalar lists (as `docs/language/06-expressions.md` 6.3 announced): a half feature, without
  struct lists; it comes with comparators in M6.
- **`Array.of(a, b, c)`** (the draft): redundant with a list literal whose expected type is an `Array`.

## 16. Interaction with later milestones

Every milestone below keeps M4's register rule and adds nothing between a call and its register reads, releases and
loop exits included (5.4).

- **M6.** Function values and lambdas bring section 7's operations, under its decisions. Capturing a collection is a
  store (a retain, a copy if live). Cross-module calls are calls: arguments read from another module's exported
  variables are borrowed as in 2.3. Exported struct and enum types used as element types make shapes whose logical
  layout names the declaring module. A module variable published into the global scope may have a collection type;
  host access to script-owned collections waits for M9's inspection. Function types become element types (a reference
  column of `FunctionValue`).
- **M7.** A storage is enumerable from its shape: its length, then each element's scalars by the logical layout (field
  and variant names), in index order; a map's live entries in insertion order. Every collection is reachable from a
  cell, a host array, another storage, and later a function value's captures or a coroutine frame. Collections are
  saved **by value**: sharing is not observable (2.1), so M7 may write a shared storage once per holder or once in
  write order, and loads storages unshared (`holders` 1, `pins` 0); either way, saving the same state gives the same
  bytes, with no hash order and no identity hash code. A save is taken between calls, when no storage is pinned but
  host arrays (3.2). Schema evolution of an element layout (a field added, removed or retyped, a variant added) is
  M4's matching by name, applied per column: an added field's column is filled with the field's default for every
  element; storages survive hot reload as VM data and are rebuilt only when their element layout changes. Host arrays
  are the host's unless it opts in, as the brief says: M7 adds the opt-in, saving the bound columns' contents by name.
- **M8.** Every allocation point of 2.5 is a runtime method, so M8 meters them there (charging the bytes of the
  arrays they allocate) and adds a configurable cap on any one collection's length, raised as `collection too large`
  (8.5's kind); the VM-size accounting of `docs/design/05-07-resource-limits.md` 5.7 adds each storage's accounted
  size, counted once per holder. The methods may gain a services argument: generated code is regenerated by each
  milestone, so their descriptors are free to change. Loops over collections are loops: their back edges carry M8's
  budget checks like any loop's. M8's data-flow audit covers the array instructions of 8.3.
- **M9.** Inspection reads storages through their shapes. Element writes are plain array stores with no hook, so
  unwatched collections pay nothing; M9 detects changes of a watched collection after each call by comparing it with a
  copy taken when it was last reported, a cost paid only by watched collections. Per-module timing wraps calls from the
  caller's side, outside loops' ownership code. The `p$index` entry (5.2) lets a debugger find an alias's element.
- **M10.** A coroutine's locals live in its frame object and hold owned values, so they are released when the
  coroutine ends. Its parameters are borrowed only for a call, so starting a coroutine retains its collection
  arguments. Pins never outlive a call from the host (3.2), so a loop that pins a storage (a `for var`, or a loop over
  a live collection) cannot contain a suspension: M10 makes `wait` in such a loop's body a compile error when the loop
  is a `for var`, and either the same or a copy of a live collection for a loop without `var`. A snapshot loop may
  suspend: its counted borrow lives in the frame.

**Out of scope**, with their owners: function-taking operations and sorting (M6); script-owned collection globals and
cross-module collection types (M6); saving collections and host-array opt-in (M7); allocation metering, configurable
length caps and VM-size accounting (M8); inspecting and watching collections (M9); loops across suspensions (M10). Not
planned: list patterns, a `string` iteration, slices, `Set`, Java arrays as script collections, records crossing for
collections.

## 17. Departures from the milestone-0 drafts

- **Read-only loops iterate a snapshot** (3.1 rule 5); the draft left their behaviour open. Length changes are refused
  only for live collections, and a `for var`'s direct conflicts are compile errors as the draft said.
- **Counts are decremented** at releases (2.3) instead of never; the draft's call-duration raise is the borrow, and it
  does nothing for live collections, which the draft did not have.
- **Live collections** replace the draft's eager copy of a collection under iteration on every use: only storing copies
  (2.1, 3.1).
- **Pins and a VM iteration stack** replace the draft's per-list iteration count and list of lists to reset; the stack
  also covers `for var` paths through nested collections, and nested host entries.
- **Host arrays** are defined on the VM, not the engine builder; their length is set by the host, not supplied; their
  element types have primitive scalars only; they are always live (6).
- **Columns**: tags are always `byte[]`, `bool` fields `boolean[]` (the draft: `int[]` or `byte[]`, and no `bool`
  kind); copying, growth and removal are runtime code, and only equality, text forms and key probing are generated per
  layout (the draft generated every layout-dependent operation).
- **Members**: `removeWhere` and sorting move to M6, `Array.of` is dropped, and `swapRemove`, `removeLast`, `filled`
  on lists, `toList`, `toArray`, `map[key]` reads and `map.clear()` are added.

## 18. Changes to the language reference and the design

The language reference gets no new chapter: chapter 9 is rewritten. The design gains one subsection with a file of its
own and an entry in the index: 5.17 Host arrays (`05-17-host-arrays.md`). When a section's title or milestone tag
changes, its entry in the directory's `README.md` index changes with it.

**Language reference (`docs/language/`):**

- `03-lexical-structure.md`: 3.2 (`Array`, `List`, `Map` supported).
- `04-types.md`: 4.1 (collection rows, value semantics and live collections), 4.2 (invariance of collections).
- `05-declarations.md`: 5.1 (collection variables), 5.2 (empty literals as constant expressions), 5.4 (collection
  fields, recursion through collections, E0257 and E0259), 5.6 (expected types of literals and members).
- `06-expressions.md`: 6.1 (indexing), 6.3 (collection equality; sorting moves to M6), 6.7 (members), 6.10 (text forms
  of collections), 6.11 (the inlined collection operations are M6's, section 7).
- `07-statements.md`: 7 (element places, the evaluation order of 1.4, every `for` form, live and snapshot loops).
- `08-pattern-matching.md`: 8.2 and 8.3 (collections in patterns and exhaustiveness).
- `09-collections.md`: 9 (rewritten from sections 1 to 3, 6 and 7: types, literals, members, value semantics, live
  collections, aliases and their rules, host arrays, what waits for M6).
- `10-java-integration.md`: 10.2 (Java arrays stay opaque and cannot be indexed).
- `11-scopes-snippets-and-modules.md`: 11.1 (host arrays in the global scope), 11.2 (snippets and collections, E0279).
- `15-runtime-errors.md`: 15 (the traps of 8.5; `collection too large` is M5's for the maximum, M8's for its cap).
- `16-grammar-summary.md`: 16 and 16.1 (literals, indexing, places, `for` forms, type arguments).

**Design (`docs/design/`):**

- `01-project-and-build.md`: 1.4 (the M5 benchmarks and the `particles` example).
- `02-public-api.md`: 2 (`HostArray`, `HostColumn`, the new trap kinds).
- `03-01-pipeline-lexer-and-parser.md`: 3.1 (literals, indexing, `for` variables).
- `03-03-binder-and-checker.md`: 3.3 (collection types, expected types of literals and members, places, E0285's path
  comparison).
- `03-04-lowering.md`: 3.4 (ownership classification, place resolution, collection loops, scope exits, the rules of
  5.4, helpers).
- `03-05-emitter.md`: 3.5 (column access, the loop shape of 5.2, tag reads, helpers, size weights).
- `04-data-layout.md`: 4.2 and 4.3 (rewritten from sections 2 to 5: columns, storage classes, copy-on-write, pins and
  the iteration stack, maps).
- `05-01-engine-and-vm.md`: 5.1 (storages, the iteration stack and host arrays as VM state).
- `05-02-generated-code-and-vm-state.md`: 5.2 (the linkage entries of 8.4).
- `05-04-compiler-runtime-allowlist.md`: 5.4 (the rows of 8.2 and the audit changes of 8.3).
- `05-05-calls.md`: 5.5 (borrowed arguments; host calls refusing collections).
- `05-06-traps.md`: 5.6 (the new kinds; the host entry unwinding the iteration stack).
- `05-07-resource-limits.md`: 5.7 (the allocation points of 2.5).
- `05-09-redefinition.md`: 5.9 (host array definitions).
- `05-10-snippets.md`: 5.10 (collections in snippets, host arrays).
- `05-11-threading-and-snapshots.md`: 5.11 (host arrays and the VM's thread; definitions in snapshots).
- `05-13-serialization-and-hot-reload.md`: 5.13 (collections saved by value, enumeration through shapes, host-array
  opt-in, from 16).
- `05-14-determinism.md`: 5.14 (insertion order, hashes that decide nothing observable).
- `05-17-host-arrays.md` (new): 5.17 (section 6).
- `06-testing.md`: 6 (the `hostarray` directive, the ownership test hook, the new test classes).

`docs/DIAGNOSTICS.md` gains the codes of section 10 and the changes listed there. The root `README.md` status line is
updated by the final check step of the plan when the milestone completes.
