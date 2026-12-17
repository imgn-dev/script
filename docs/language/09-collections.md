## 9. Collections *(M5; members that take a function M6; saves M7; limits M8; inspection M9)*

Arrays, lists and maps hold many values of one type. They are **values**, as structs are: assigning one, storing it
or passing it never lets two places share it (9.5). An array or list of structs or sum types is stored as **columns**,
one primitive array per field ([design 4.2](../design/04-data-layout.md)), so a loop over it reads plain arrays, as
hand-written Java over `float[]` would.

### 9.1 Types

| Type        | Values                                              |
|-------------|-----------------------------------------------------|
| `Array<T>`  | a sequence whose length is fixed when it is made     |
| `List<T>`   | a growable sequence                                  |
| `Map<K, V>` | keys mapped to values, iterated in insertion order   |

Each takes exactly its type arguments: `'List' takes one type argument, found 0`, `'Map' takes two type arguments,
found 1` (E0277).

**Element types.** `T` and `V` may be any type a local can hold: `i32`, `i64`, `f32`, `bool`, `string`, `string?`,
declared Java classes and their nullable forms, opaque types (inferred only, since they cannot be written), structs, sum
types, `Option`, `Result`, the vector types, `quat` and collections. Not `()`: `List<()>` is a compile error, while
`List<Option<()>>` is valid.

**Key types.** `K` is `i32`, `i64`, `f32`, `bool`, `string`, `string?`, or a struct, sum type, `Option` or `Result`
whose fields are, at any depth, of those types (`vec3` and `Option<i32>` included). Anything else is a compile error:
`'List<i32>' cannot be a map key: keys are i32, i64, f32, bool, string, string?, and structs and sum types made only of
those`. Keys compare by the identity rule of 6.3: every NaN is one key, `0.0` and `-0.0` are two, and `null` is one
`string?` key. A Java object has no key that does not depend on its identity, and a collection key could change through
another holder, so neither is a key.

**Invariance.** Type arguments are invariant (4.2): a `List<Hero>` is not a `List<Entity>`, and a `List<i32>` is not
an `Array<i32>`. Literals take their element type from the type expected where they stand (9.2), so
`let all: List<Entity> = [hero];` is valid.

**Nesting and recursion.** Collections nest freely: `List<List<i32>>`, `Map<string, Array<vec3>>`, a struct with a
`List` field, a `List` of such structs. A collection holds its elements in a storage of its own and may be empty, so
a type may contain itself through one: `struct Node { value: i32, children: List<Node> }` is valid, while
`Option<Node>` as a field of `Node` is still an error (5.4). A collection is one level deeper than its element type
for the nesting limit of 5.4, except that a type met again through a collection (recursive data, such as `Node`
above) counts no level: `Node` is two levels deep. A collection field counts one value toward the 127 values of its
struct, whatever its contents.

### 9.2 Literals and creation

```
list-literal = "[" , [ expression , { "," , expression } , [ "," ] ] , "]" ;
map-literal  = "[" , ":" , "]" | "[" , map-entry , { "," , map-entry } , [ "," ] , "]" ;
map-entry    = expression , ":" , expression ;
```

| Form                         | Type                                                                    |
|------------------------------|-------------------------------------------------------------------------|
| `[a, b, c]`                  | `List<T>`, or `Array<T>` when an `Array` is expected                    |
| `[]`                         | the `List<T>` or `Array<T>` expected; a compile error without one       |
| `["sword": 10, "shield": 5]` | `Map<K, V>`                                                             |
| `[:]`                        | the `Map<K, V>` expected; a compile error without one                   |
| `Array.filled(n, v)`         | `Array<T>` of `n` copies of `v`                                         |
| `List.filled(n, v)`          | `List<T>` of `n` copies of `v`                                          |

A literal whose first item is an entry `key: value` is a map literal; mixing elements and entries is a compile error
(`a literal cannot mix list elements and map entries`). Literals are primary expressions: they need no parentheses in
the head of an `if`, `while`, `for` or `match`, since `[` cannot start a block. A map literal with a key written twice
keeps the key's first position and its last value, as successive insertions do (9.3). `filled` traps with `invalid
argument` for a negative `n`, and with `collection too large` above the maximum length (9.3).

**Types of literals.** The expected type of each element of a literal is the element type of the `List` or `Array`
expected for the literal, and of each key and value the `K` and `V` of the `Map` expected; expected types flow on into
nested literals and into `Some`, `None`, `Ok` and `Err` (5.6):

```
let slots: Array<Option<i32>> = [None, Some(2)];
let groups: Map<string, List<i32>> = ["a": [], "b": [1]];
var queue: List<Option<i32>> = [];
queue.add(None);                    // the parameter of 'add' expects an Option<i32>
```

A type is expected where 5.6 says, and also by `add`, `insert` and `filled` for their element and by the place of an
element or map value assigned (`list[i] = None`, `map[key] = []`). Without an expected type, a literal takes its
element type from its first element whose type needs no expected type and is not `never`; the other elements then
expect that type: `[None, Some(1)]` is a `List<Option<i32>>`. Keys and values are inferred separately. A literal all of
whose elements need an expected type, or are `never`, is a compile error: `the type of '[None]' cannot be inferred
here; store it in a typed variable first`. `filled` takes its type from where it stands, and otherwise from `v`.

**Constants.** The empty literals `[]` and `[:]` are constant expressions (5.2), so `struct Bag { items: List<i32> =
[] }` and `const none: Map<string, i32> = [:];` are valid, and making one never allocates. A literal with elements and
`filled` are not constant: `the initialiser of constant 'SOME' is not a constant expression: collection literals with
elements are not constant`.

### 9.3 Members and indexing

Indexing is the postfix operator `[]` (6.1). An index is an `i32`; indexing any other type is a compile error
(`cannot index a value of type 'string'`), Java arrays included (10.2). In the tables, `c` is an array or a list.

| Member                   | Result      | Meaning                                                                |
|--------------------------|-------------|------------------------------------------------------------------------|
| `c.length`               | `i32`       | the number of elements                                                 |
| `c[i]`                   | `T`         | element `i`; traps with `index out of bounds` unless `0 <= i < length` |
| `c.get(i)`               | `Option<T>` | `Some` of element `i`, or `None` outside `0..length`                   |
| `c[i] = v`, `c[i] op= v` | —           | writes element `i`; `c[i].f = v` writes a field of it                  |
| `array.toList()`         | `List<T>`   | a list of the same elements                                            |
| `list.toArray()`         | `Array<T>`  | an array of the same elements                                          |
| `list.add(v)`            | —           | appends `v`                                                            |
| `list.insert(i, v)`      | —           | inserts `v` before element `i`; traps unless `0 <= i <= length`        |
| `list.removeAt(i)`       | `T`         | removes element `i`, moving the later ones down; returns it            |
| `list.swapRemove(i)`     | `T`         | removes element `i`, moving the last one into its place; returns it    |
| `list.removeLast()`      | `Option<T>` | removes and returns the last element; `None` when the list is empty    |
| `list.clear()`           | —           | removes every element                                                  |

| Member              | Result      | Meaning                                                                    |
|---------------------|-------------|----------------------------------------------------------------------------|
| `map.length`        | `i32`       | the number of entries                                                      |
| `map[key]`          | `V`         | the value of `key`; traps with `key not found` when it is absent           |
| `map.get(key)`      | `Option<V>` | `Some` of the value of `key`, or `None`                                    |
| `map.contains(key)` | `bool`      | whether `key` is present                                                   |
| `map[key] = v`      | —           | replaces the value of `key`, keeping its position, or appends an entry     |
| `map[key] op= v`    | —           | updates the value of a present key; `map[key].f = v` a field of it         |
| `map.remove(key)`   | `Option<V>` | removes the entry and returns its value, or `None` when the key is absent  |
| `map.clear()`       | —           | removes every entry                                                        |

`length` is a field and the others are methods, as for strings (6.5); an unknown member is a compile error
(`'Array<i32>' has no member 'add'`: an array has no method that changes its length). Reading `map[key]`, or updating
it with `op=` or through a field, traps with `key not found` when the key is absent; `get`, `contains`, `remove` and
`map[key] = v` never do. `removeAt` and `swapRemove` trap with `index out of bounds` unless `0 <= i < length`. A
removed key inserted again goes to the end of the map's order.

**Changing members need a place.** The methods that change their collection (`add`, `insert`, the removals and
`clear`), assignments through `[]` and `for var` (9.4) change the place that holds the collection, as an assignment
does (7): a `var` local, a module `var`, a global variable, or a field or element of one, at any depth. On a `let`
local, a parameter, `self` or a loop variable, they are a compile error (`cannot change 'items' because it is a 'let'
variable`); on a value that is not a place, such as a call's result, too (`'add' changes its collection, so it needs a
variable or field that can be assigned`), since the change would be lost at once.

*(M6)* **Members that take a function.** On arrays and lists (`c`), and on lists only (`list`):

| Member                    | Result        | Meaning                                                               |
|---------------------------|---------------|-----------------------------------------------------------------------|
| `list.removeWhere(f)`     | `i32`         | removes the elements for which `f` is true; returns how many          |
| `c.sort()`                | —             | sorts elements of type `i32`, `i64`, `f32` or `string` in ascending order |
| `c.sortDescending()`      | —             | the same, in descending order                                         |
| `c.sortBy(key)`           | —             | sorts by `key: fn(T) -> K`, `K` one of `i32`, `i64`, `f32` and `string` |
| `c.sortByDescending(key)` | —             | the same, in descending order                                         |
| `c.indexWhere(f)`         | `Option<i32>` | the index of the first element for which `f` is true                  |
| `c.find(f)`               | `Option<T>`   | the first element for which `f` is true                               |
| `c.any(f)`                | `bool`        | whether `f` is true for some element; `false` for an empty collection |

`f` is a `fn(T) -> bool`. Any function of the right type works, a named function or a value held anywhere, and a
lambda without parameter types takes them from the element type: `enemies.removeWhere(fn(e) => e.hp <= 0)`,
`units.sortBy(fn(u) => u.distance)`. A lambda written as the argument is compiled into the member's loop, where it
allocates nothing (6.11).

- **Orders.** `i32` and `i64` by value; `f32` by the identity rule's total order (6.3): `-0.0` before `0.0`, every NaN
  after positive infinity; `string` by code unit, as `<` orders strings. Every sort is **stable**: elements with equal
  keys, or equal elements, keep their order, so a two-key order is two sorts, the second key first. Sorting any other
  element type, or by a key of another type, is a compile error (`'List<vec3>' cannot be sorted: 'sort' needs elements
  of type i32, i64, f32 or string; use 'sortBy'`, `a sort key must be of type i32, i64, f32 or string, found 'vec3'`);
  `string?` is not ordered. There are no comparators: a key function never runs while elements move.
- **Keys first.** `sortBy` calls `key` once per element, in index order, before any element moves, then sorts. The
  collection and its path are pinned while `key` runs, as for `removeWhere` below, and a key function that writes
  elements changes the elements, not their keys. `sort()` and `sortDescending()` run no script code.
- **`removeWhere` in two passes.** `f` is called once per element, in index order, and sees the whole list as it was
  before the call, through any variable that holds it; only then are the elements it chose removed, the others keeping
  their order. While `f` runs, the list and every collection on its path are pinned, as by a `for var` loop (9.6), so a
  change of the list's length or a replacement of a collection on that path traps with `collection modified during
  iteration`; a write of an element is kept and seen by the later calls. A trap in `f` removes nothing.
- **Searches** stop at the first match, which `find` returns as a copy. While `f` runs the collection is not pinned:
  a change `f` makes is made to a copy if the collection is held elsewhere, so the search goes on over the elements it
  started with; `f` changing a collection a `for var` loop pins traps with `collection is borrowed`.
- **Places.** `removeWhere` and the sorts change their collection, so they need a place, as `add` does (`'sort'
  changes its collection, so it needs a variable or field that can be assigned`), and not a host array (`'scores' is a
  host array: its elements can be changed, but not the array itself`). In the body of a `for var` loop over the same
  collection, `removeWhere` is a compile error (`cannot change the length of 'list' while a 'for var' loop iterates
  it`), and so is a sort (`cannot reorder 'list' while a 'for var' loop iterates it`); reached through a call, either
  traps with `collection modified during iteration`.
- **Not members:** `removeWhere` on an array (its length is fixed), these members on maps, and `sort()` of structs:
  sort them with `sortBy`.

```
struct Unit { name: string, hp: i32, distance: f32 }

var units: List<Unit> = [];
units.sortBy(fn(u) => u.name);                  // by name, then
units.sortByDescending(fn(u) => u.distance);    // by distance, farthest first, equal distances by name
let wounded = units.removeWhere(fn(u) => u.hp <= 0);
if let Some(i) = units.indexWhere(fn(u) => u.hp < 10) {
    print("${units[i].name} is weak");
}
```

### 9.4 Loops

```
for-statement = "for" , for-variables , "in" , head-expression , block ;
for-variables = [ "var" ] , loop-name | loop-name , "," , [ "var" ] , loop-name ;
loop-name     = identifier | "_" ;
```

| Form                                  | Over          | Variables                                         |
|---------------------------------------|---------------|---------------------------------------------------|
| `for e in c`                          | array, list   | `e`, a copy of each element in turn               |
| `for i, e in c`                       | array, list   | also `i`, the element's index                     |
| `for var e in c`, `for i, var e in c` | array, list   | `e`, an **alias** of the element (9.6)            |
| `for k, v in m`                       | map           | each key and its value, in insertion order        |
| `for k, var v in m`                   | map           | `v`, an alias of the value; a key is always a copy |

`_` takes no variable (`for _, v in m`, `for i, _ in c`). The collection is evaluated once, before the first
iteration. Index variables are `i32`, key variables `K`; loop variables are immutable (`cannot assign to 'e' because
it is a loop variable`), except a `var` alias, which is a place, as are its fields. `break`, `continue` and `return`
work as in any loop.

Errors: a loop over a value that is neither a range nor a collection (`cannot iterate over a value of type
'string'`); a map with one variable (`a map is iterated with two variables: 'for key, value in map'`, write `_` for
the one not needed); `for var i, e in c` (`'var' applies to the element: write 'for i, var e in c'`). `for var` needs
its collection to be a place (9.3): `for var e in make()` and a `for var` over a `let` are compile errors.

A loop without `var` iterates the collection as it was when the loop began, a value (9.5); a `for var` loop changes
the elements in place (9.6). For hot loops, `for var` and `for e in c` compile to a plain indexed loop over the columns
the body uses; `for i in 0..c.length` with `c[i]` checks the index at each access.

In a coroutine (13.3), a loop without `var` may suspend in its body: it then holds the collection it iterates, as a
copy would, so that a change other code makes to the collection, or to the variable it was read from, while the
coroutine waits copies first and does not reach the loop; its element and key variables own what they hold for their
iteration. A `for var` loop cannot suspend: its alias is a place, which a change made meanwhile could move or remove
(E0313).

### 9.5 Value semantics

Assigning a collection, storing it in a field, an element or a map value, returning it, binding it in a pattern and
passing it give an independent value: changing one never changes another. A parameter holds the value passed in for
the whole call, whatever the callee does to the variable it came from, and a loop without `var` iterates the value its
collection had when the loop began. Changing the variable during such a loop is allowed and changes the variable, not
what the loop sees:

```
var log = [1, 2];
for entry in log {
    log.add(entry);          // warning W0007 (below); the loop sees 1 and 2 only
}
print(log);                  // [1, 2, 1, 2]
```

**Copy-on-write.** Values share their storage until one is about to change while another still holds it; that change
copies it first. A collection held in one place and changed there is never copied, and reading never copies. So the
cost of value semantics is the copies, each of the whole collection being changed (one level of a nested collection:
`grid[0].add(1)` copies `grid` and `grid[0]` only if each is shared). Which changes copy depends only on what holds the
storages, the same on every machine and every run:

- A local holds its value until the end of the last statement of its block that mentions it (a loop or an `if` counts
  as one statement). A function that reads a module variable into a local and changes the variable after its last
  mention copies nothing:

  ```
  fn update() {
      let es = enemies;
      for e in es { ... }      // the last mention of 'es'
      enemies.add(spawn());    // no copy: 'es' no longer holds the list
  }
  ```

  A local mentioned after the change keeps its old value, which costs one copy.
- **A function returning a changed copy of its argument copies at every call.** In `fn grown(xs: List<i32>) ->
  List<i32> { var ys = xs; ys.add(1); return ys; }`, the caller still holds the argument when `ys.add` runs, so
  `items = grown(items);` copies `items` each time, even though the caller then drops the old value. To change a
  collection without copying, change it where it is held: change the module variable or the field directly, or use
  `for var`.
- **A loop without `var` whose body changes its collection** copies it once, at the first change, so the loop goes on
  over the old value. In the body, a change of the loop's collection, of a place on its path or of one inside it, is
  warning W0007 (`the loop iterates the value 'log' had when it began, and its body changes 'log': write 'for var' to
  change elements in place`). W0007 sees only the body's own statements: a change made by a function the body calls
  is not reported, yet copies all the same. `for message in inbox { handle(message); }`, where `handle` adds to
  the module variable `inbox`, copies `inbox` at each loop. The copy-free form takes the messages out first:

  ```
  let batch = inbox;
  inbox = [];
  for message in batch { handle(message); }
  ```

**Order of evaluation.** Reads are left to right, as every expression is (6.7): `ys[f()]`, `m.get(k())` and
`c.contains(x)` read their collection, then their indices, keys and arguments, so `ys[f()]` reads `ys` as it was before
`f` ran, even if `f` assigns it, and `stack[popIndex()]`, where `popIndex` removes the last element and returns its
index, reads the old top. A collection read as an operand keeps the value it had when it was read while the later
operands run: in `show(log, push())`, where `push` adds to `log`, `show` receives the old `log`. Places are different:
for `place = v`, `place op= v` and a changing method, the indices and keys along the place come first, left to right,
then the value and the arguments, and only then is the place **resolved**, so a change goes into the collection as it is
when the change is made:

```
var list = [1, 2];
list[0] = { list.clear(); 5 };     // traps: index out of bounds, since the list is empty when the store is made
```

Each index and key is evaluated exactly once. A value holding the collection being changed is stored as a copy, so
no collection ever contains itself: `n.children.add(n)` adds a copy of `n` whose `children` is the old list.

**Patterns.** A collection is matched only by `_` and a name: there are no list patterns (`[a, b]` in a pattern is a
compile error), and any other pattern on a collection is a type error. A struct or variant pattern binds a collection
field by name (`Squad { members, .. }`), as a copy. `get`, `removeLast` and `remove` return `Option`s of copies. A
`match` or `if let` whose arms have guards reads its scrutinee once and keeps it unchanged until an arm is chosen: a
guard that changes the variable it came from makes that variable copy first.

**Equality and text form.** `==` and `!=` compare two collections of one type element by element, when the element
types have `==`; maps compare as equal when they have the same keys with equal values, in any order (6.3). Arrays,
lists and maps have a text form when their element types have one: `[1, 2, 3]`, `["sword": 10, "shield": 5]` in
insertion order, `[]`, `[:]` (6.10). A struct or sum type holding a collection has a text form only through its own
`toString`.

### 9.6 Element access and `for var`

A collection of structs is stored as columns, so there is no object to hold a reference to. The rules of this section
make a stale reference to an element impossible:

1. **No element reference outlives its statement.** `c[i]` and `m[k]` name an element for the operation they are part
   of, and are resolved again at each use. An index or a key is a plain value: it never goes stale, it can only be out
   of range (`index out of bounds`) or absent (`key not found`). So elements are addressed by index:
   `squads[i].members[j].hp -= 1;`.
2. **`for var` aliases.** The variable of `for var e in c` (and of `for i, var e in c`, `for k, var v in m`) is the
   element itself for one iteration: reading `e.hp` reads the element, `e.hp -= 1` writes it, at once, and `e = x`
   replaces it. A `for var` loop makes its collection unique (copying it if another value shares it) and **pins** it
   until the loop ends, with every collection on the path of its place: `for var m in squads[i].members` pins both
   `squads` and that `members`.
3. **A pinned collection cannot change its length or be replaced.** `add`, `insert`, `removeAt`, `swapRemove`,
   `removeLast`, `clear`, a map insertion of a new key and `remove` trap with `collection modified during iteration`
   before changing anything, and so does an assignment that would replace the collection in its holder (its variable,
   its field, or the element or map value holding it). Writing its elements, and replacing values of present keys,
   is allowed. In the loop's own body, a change of the loop's place or of a place on its path is a compile error
   (`cannot change the length of 'enemies' while a 'for var' loop iterates it`, `cannot assign 'enemies' while a 'for
   var' loop iterates it`), where the indices are the same literal or the same local that cannot be assigned; other
   changes, and those made by called functions, trap when they run. Two cases trap where the code might seem harmless:
   `remove` on a pinned map traps even when the key is absent, and `removeAt` or `swapRemove` with an index out of
   range traps with `index out of bounds` rather than with `collection modified during iteration`.
4. **The body of a `for var` reads what it pins as it is now.** A loop without `var`, written in the body of a `for
   var` loop of the same function, over a collection that loop pins, iterates it **live**: it reads each element when
   it reaches it, so it sees the writes made through the alias. Its variable is a copy of the element made at the start
   of each iteration. This is the n-body loop, which neither copies nor traps:

   ```
   for var a in bodies {
       for b in bodies {
           a.velocity += force(a, b);
       }
   }
   ```

   The rule is lexical: the inner loop must be written in the body. Moved into a function that receives `bodies`,
   the inner loop iterates its parameter, a value, and the `for var` lends `bodies` to the call (rule 5); the function
   sees the alias writes made before the call, and a change of the module variable `bodies` inside it traps:

   ```
   fn pull(a: Body, all: List<Body>) -> vec3 {
       var total = vec3(0.0, 0.0, 0.0);
       for b in all { total += force(a, b); }
       return total;
   }

   for var a in bodies {
       a.velocity += pull(a, bodies);     // 'bodies' is lent: no copy
   }
   ```

   An inner loop over an element of a pinned collection is live only when the element is reached through literal or
   local indices (`squads[0].members`, `grid[k]`); through any other index (`grid[k + 1]`, `grid[next()]`), it
   iterates a copy of that element made at its start.
5. **Elsewhere, a pinned collection is lent, or copied.** Where a pinned collection is passed to a call, iterated by a
   loop that rule 4 does not cover, or read as an operand that later operands could change, it is **lent** for that
   operation: nothing is copied, and any change to it during the loan, or to a collection inside it, traps with
   `collection is borrowed` (an element write, a changing method or an assignment through any place, and the start of a
   non-empty `for var` over it). So the callee or the loop sees exactly what a copy would hold, or the program traps.
   **Storing a pinned collection copies it**, every time, with no warning: into a local, a field, an element or a
   module variable, and into every temporary value: a construction or literal holding it, a block, `if` or `match`
   value, a returned value. In the body of `for var e in enemies`:

   | Code                                            | What happens                     |
   |-------------------------------------------------|----------------------------------|
   | `nearest(enemies, e.pos)`                       | `enemies` is lent; no copy       |
   | `for other in enemies { ... }`                  | live (rule 4); no copy           |
   | `pick(Context { all: enemies, me: e.id })`      | copies `enemies` at each iteration |
   | `nearest(if flee { allies } else { enemies }, e.pos)` | copies `enemies` at each iteration |
   | `let snapshot = enemies;`                       | copies `enemies` at each iteration |

   To avoid the copies, pass the collection itself and the other values as separate arguments.
6. **Writes through the alias in a later operand** of an operation that read the alias's collection are a compile
   error, since the alias write would change what the earlier operand holds: in the body of `for var x in xs`,
   `show(xs, { x += 1; 0 })` is `'x' is written in an operand after 'xs', which its loop iterates, was read: compute
   that operand in a 'let' first`. The alias's collection is every collection on the way to it: in `for var row in
   grid { for var x in row { ... } }`, the inner alias writes into an element of `grid`, so an operand that reads
   `grid` before one that writes `x` is the same error. A `match` is such an operation too, its scrutinee read first
   and each guard a later operand: `match xs { l if { x += 1; true } => l.length, _ => 0 }` is the same error.
7. **Nothing stays pinned or lent across a suspension** (13.3). A `wait` in the body of a `for var` loop is a compile
   error (`'wait' is not allowed in a 'for var' loop: its alias cannot outlive the suspension`), at any depth, since
   the code that runs while the coroutine waits could otherwise not change the pinned collections. A loop without
   `var` whose body suspends holds its collection instead of borrowing it (9.4): changing the collection meanwhile
   neither traps nor reaches the loop.

**Removing while iterating.** `for i, e in list { if e.dead { list.removeAt(i); } }` is W0007 and wrong: the loop
iterates the old value, so after the first removal `i` no longer indexes the same element. Remove with a backward
index loop, which `swapRemove` makes cheap when the order does not matter:

```
var i = list.length;
while i > 0 {
    i -= 1;
    if list[i].dead {
        list.swapRemove(i);
    }
}
```

**After a trap.** Writes made before the trap stay (15), element writes through an alias and partial loops
included; no collection is left pinned or lent, so the next call from the host may change any of them.

### 9.7 Host arrays

A host may declare an `Array` whose elements live in its own primitive arrays (10.10). To scripts it is a global
`Array<T>` (11.1) of `i32`, `i64`, `f32`, `bool` or a struct of those, whose length the host sets:

- its elements are places, read and written in place: `particles[i].hp -= 1;`, `for var p in particles { ... }`;
- the name itself cannot be assigned, with `=` or a compound assignment (`'particles' is a host array: its elements
  can be changed, but not the array itself`), and an `Array` has no method that changes its length;
- storing it copies its elements into a script-owned array (`let snapshot = particles;`, a field, `toList()`), which
  is then an ordinary value, independent of the host's later writes;
- a host array is always pinned, so rule 5 of 9.6 applies to it everywhere: passing it to a function lends it, and so
  does a loop without `var` over it whose body has an effect (a call, an interpolation, or a change of anything but
  the function's own locals), so a script write to it during the call or the loop traps with `collection is
  borrowed`. A snapshot loop that writes it gets W0007 and traps.

The host's own writes are not changes made by the script: every reader, a lent parameter and a loop included, sees
each element as the host left it when it reads it. A host function called from a script may write the host's arrays,
and the script sees the writes. A host array is visible to every module and snippet of the VM, which may write its
elements.

### 9.8 Cost and limits

- **Allocation.** Element reads and writes, `length`, `get`, `contains`, map lookups and updates of present keys, every
  loop over a collection held in one place, counting and loans allocate nothing. A non-empty literal and `filled`
  allocate a storage of exactly their length; `add`, `insert` and a map insertion that find their storage full double
  it; a copy allocates a storage of the same capacity (of the length, for a host array); a text form allocates its
  strings. A string comparison, `match` on strings, `length`, `contains`, `startsWith`, `endsWith` and `indexOf`
  allocate nothing; `+`, an interpolation, `substring`, `trim` and a text form allocate their result
  ([design 5.20](../design/05-20-allocation-and-preparation.md) lists every construct). Removals and `clear` never
  shrink a storage. Capacity is not part of a value: no member shows it, and it decides only when an allocation
  happens, never a result. *(M8)* In a metered engine, a storage's capacity follows
  its length instead, so that what it holds stays within what its allocation budget charged (15): a copy allocates
  the capacity its length needs, a removal that leaves a quarter of the capacity used halves it, and `clear` drops
  any storage of more than 256 bytes; a sort's shared scratch is kept only up to 4,096 elements. A map addition or
  removal that moves the length across a power of two (8, 16, 32...) also charges the new index it builds, 8 bytes
  per entry of the new power of two, so adding and removing one key there back and forth pays for every index.
- *(M7)* **Saves.** A collection is saved with the VM as its length and its elements, a map as its entries in insertion
  order, each storage once however many variables, elements and captures share it, so a restored VM shares and copies
  exactly as the saved one did ([design 5.13](../design/05-13-serialization-and-hot-reload.md)). Capacities and removed
  map entries are not saved: a restored collection has a capacity equal to its length, so its next growth may allocate
  where the saved one's would not have, with the same result. A host array's contents are saved only if the host opts in
  (10.10).
- **Loops.** A `for var` loop pays a fixed cost to pin its collection and unpin it at its end, a few nanoseconds,
  which only a loop over a handful of elements shows: in a hot inner loop, a struct (a `vec4`, say) is cheaper than a
  list of four elements. Loops over a collection held in one place run as fast as the same loop over Java arrays.
- **Changing methods.** `add`, `insert`, the removals and `clear` are calls into the runtime, which checks pins and
  loans, may grow the storage, and moves every column of the element: a list of structs costs more per `add` than a
  hand-written Java array per field.
- *(M6)* **Members that take a function** allocate nothing at a steady capacity: `removeWhere`'s marks and `sortBy`'s
  keys are kept with the storage, made at its first use and grown with it, and the order a sort computes is kept per
  element layout, grown to the longest list sorted, so the first sort of a longer list allocates. Their speed, measured
  by the milestone 6 benchmarks ([benchmarks](../milestones/06-modules-functions-events/benchmarks.md)): `sortBy` over
  10,000 structs is faster than `ArrayList.sort` of Java records; `removeWhere` of half of 10,000 structs, with the
  refill that follows it, takes about 1.8 times as long as a hand-written compaction of Java arrays (milestone 10
  [benchmarks](../milestones/10-coroutines/benchmarks.md), after the milestone); and `sort()` of an `Array<i32>` about
  as long as `Arrays.sort` of an `int[]` (milestone 9).
- *(M8)* **Runtime work under limits.** In a metered engine (15), what a collection's members do in proportion to
  its length is charged to the execution budget before they start, one step per 16 elements (counting each field of
  a struct element): `filled`, a literal and a copy charge their elements, `insert` and the removals the elements they
  shift, `sort` and `sortBy` their `n × ceil(log2 n)` comparisons (more for long string keys) and the reordering,
  `removeWhere` its last pass, and the text form its result. Such a member traps before it changes anything. A map
  lookup is charged the slots it probes and the string keys it compares; a metered map lays out its index from its
  live keys alone, rebuilding it in insertion order each time its length crosses a power of two (8, 16, 32...),
  which is charged too, so a lookup probes the same slots and costs the same after removals, a save and restore or a
  reload as in the map built afresh from its entries, on every machine ([design
  4.2](../design/04-data-layout.md)). A removal costs a few slots of the index whatever the order the keys are
  removed in, sequential keys oldest first included; only keys chosen to collide make it move, and be charged, as
  many slots as the colliding keys inserted after it. Rebuilding the index, when the length crosses a power of two
  either way, or copying the map takes time in proportion to its length whatever the keys, so no key
  set makes a map do more work than its charges cover. An unmetered engine charges nothing and keeps the faster
  layout of M5.
- **Maximum length.** A collection holds at most `2147483639` elements (`Integer.MAX_VALUE - 8`, the largest array
  the JVM allocates), a map at most 2^29 entries; going beyond traps with `collection too large`. Long before that,
  an allocation the JVM's heap cannot satisfy reaches the host as an `OutOfMemoryError`. *(M8)* A metered engine's
  VM can cap the length lower (15): `filled`, a literal, an addition or an insertion that would pass the cap traps with
  `collection too large` before it changes anything, and the allocation budget and the VM size bound the heap a
  script takes.
- **Function size.** The compiler bounds the code of a function (`module is too large to compile`, E0209) by an
  estimate of at most about 1.4 times the real code of collection code: a function reaches the limit at about 30 to
  50 KiB of real code, such as 295 `for var` loops, or 229 repetitions of a pair of statements writing fields of list
  elements. Split such code into functions.
- **Equality and text form of recursive data** go as deep as the data: past the call depth, they trap with `call depth
  exceeded` (15): `==` at its own line, a text form at the line of the innermost `toString` it ran.

### 9.9 What is not supported

- The host receives a collection only as a copy, a Java array or an unmodifiable list (10.13): it reads an exported
  module variable, calls an exported function that takes or returns one, or receives one as a host function's
  argument. No `ScriptType` names a collection, so the host cannot define a global variable of a collection type or
  read a published one through `vm.variable` (11.1), and a script never holds a Java collection; it sees collections
  as text through `Vm.inspect()` (M9). Modules share collections through exported and published variables and
  functions (11.3).
- Not planned: list patterns, iterating a `string`, slices, sets, Java arrays as script collections, and sum types or
  references in host arrays.
