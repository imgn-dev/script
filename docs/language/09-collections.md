## 9. Collections *(M5)*

### 9.1 Arrays

`Array<T>` is a fixed-length sequence: its length is set when it is created and never changes. It is the language's
**struct array**: an `Array` of a struct or sum type is stored as columns ([design 4.2](../design/04-data-layout.md)). Creation:
`Array.filled(length, value)` and literals `Array.of(a, b, c)`. Operations: `array.length`, `array[index]` (read and
write; traps with `index out of bounds` outside `0..length`), `array.get(index)` returning `Option<T>`, iteration with
`for`.

### 9.2 Lists

`List<T>` is a growable sequence, also stored as columns when `T` is a struct or sum type. Literals: `[1, 2, 3]`, and
`[]` when the type is known from context. Operations: `list.length`, `list[index]` (as for arrays), `list.add(v)`,
`list.insert(index, v)`, `list.removeAt(index)`, `list.removeWhere(predicate)`, `list.clear()`, `list.get(index)`,
iteration with `for`. Collection operations that take a function (`removeWhere`, and later sorting and searching) are
compiled for the element layout, with the lambda inlined, so they neither box elements nor allocate a closure.

### 9.3 Maps

`Map<K, V>` maps keys to values and iterates in insertion order. Keys can be `i32`, `f32` (identity rule of 6.3),
`bool`, `string`, and structs or sum types built only from those. Literals: `["sword": 10, "shield": 5]`, and `[:]` for
an empty map. `map.get(key)` returns `Option<V>`; `map[key] = value` inserts or replaces; `map.remove(key)` returns
`Option<V>`; `map.contains(key)`, `map.length`.

### 9.4 Value semantics

Arrays, lists and maps are **values**, like structs: assigning one to another variable, storing it in a field or
another collection, or capturing it in a lambda gives an independent copy; changing the copy never changes the
original. Passing one as an argument does not copy, because parameters are immutable. The implementation shares the
storage and copies only when a shared collection is about to be modified (copy-on-write, [design 4.2](../design/04-data-layout.md)), so a
collection held in one place and modified in place is never copied.

### 9.5 Element access and stale handles

A collection of structs is stored as columns, so there is no object to hold a reference to. The language therefore has
**no element references that outlive a statement**, with one exception: the loop variable of `for var element in
collection` is an alias of the current element for the body of the loop, and writes to its fields go straight to the
columns. While such a loop runs, a list cannot change its length: `add`, `insert`, `remove...` and `clear` on the
iterated list are compile errors when the list is named directly in the body, and trap (`collection modified during
iteration`) at the modifying call when reached indirectly, before anything is changed. Elsewhere, elements are
addressed by index (`list[i].hp -= 1`); an index is just an `i32`, which never "goes stale": it may only be out of
bounds, which traps.

### 9.6 Host-owned arrays

A host can expose its own primitive arrays as an `Array` of a struct, bound to a global name ([design 4.2](../design/04-data-layout.md)). Scripts
read and write its elements in place with the usual syntax; the host controls its length, and the binding itself cannot
be assigned. Copying it into a script variable (`let snapshot = hostParticles;`) produces an ordinary script-owned
array.
