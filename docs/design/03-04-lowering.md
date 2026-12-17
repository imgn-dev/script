### 3.4 Lowering *(M1, M4, M5, M10)*

Rewrites the bound tree into a form the emitter can translate one node at a time: loops into one loop form, compound
assignment into plain assignment, struct and sum-type values into their scalar components (4.1), `match` into decision
trees (4.4), closures into runtime capture storage (M6, 5.12), and coroutine bodies into state machines (M10).

M1's stage is `internal.lowering.Lowerer`, between the checker and the emitter. It rewrites:

- `while c body` into a loop node with an optional condition, a body and a step, without a condition when `c` is a
  constant expression with the value `true` (so the emitter emits no test and binds no unreachable exit label);
- `for i in a..b` into a block that stores `a` in the loop variable and `b` in a hidden local (evaluated once, left to
  right) and a loop with the condition `i < end` and the step `i = math.wrappingAdd(i, 1)`; `for i in a..=b` into a
  guard `i <= end` tested once and a loop without condition whose step leaves when `i == end` before incrementing, so
  `i32.max` is never exceeded. The step never overflows, so it is the wrapping addition, a plain `iadd`, rather than
  the trapping operator; `ElementPlaces` computes the last index and a reserved slot (`length - 1`, `-1 - slot`) with
  the wrapping subtraction for the same reason. The synthesised code carries the `for` header's span and line;
- `x op= e` into `x = x op e`, keeping the operator's span so that a trap reports its line; *(M3)* for a Java field,
  `r.f op= e` into a block that stores the receiver `r` in a hidden local and assigns `receiver.f = receiver.f op e`,
  so the receiver is evaluated once, and `Type.f op= e` into a read and a write of the static field;
- an interpolation into the text form of each non-string part (`TextForms.of`) joined by `Strings.interpolate`,
  dropping empty pieces (a single remaining part is just its text);
- a conversion to the value's own type into its operand;
- statements after one that cannot complete normally, and the trailing value of a block whose end is unreachable,
  into nothing (the checker has reported and checked them).

The lowered tree uses the bound tree's record types (a lowered module is a `BoundModule` containing only the lowered
subset), so later milestones add rules without a second tree hierarchy; the emitter rejects a node lowering removes
with an internal error. Short-circuit `&&` and `||` and `if` expressions stay as nodes that the emitter translates
directly into branches: they are already one-node-at-a-time translations. The emitter also uses each bound
statement's "completes normally" flag, computed by the checker, to emit no `goto` after a branch that cannot complete
and to bind no label past the last instruction. Lowering also leaves no code after an expression that cannot complete
normally (a value block or `if` value that always returns, or an operation that evaluates one): such an expression
becomes a block of the operands evaluated up to it, and its statement keeps only that block. The emitter thus never
emits dead code. The Class-File API is set to keep dead code, so it rejects any it is given when it computes the stack
maps, and the emitter reports that as an internal error: patching it instead would replace it with an `athrow` whose
stack map names `Throwable`, a type the allowlist (5.4) does not have, and turn a compiler bug into a sandbox rejection.

*(M4)* The lowering takes every compound value apart (4.1), compiles `match` and `if let` from their decision trees
(4.4), compiles mapped Java calls as `Result` values, crosses records at the Java boundary (5.16), and spills pending
operands so that the nodes that need an empty operand stack get one. A `Lowerer` is an instance per module or
snippet, with its own `Layouts`; `Lowerer.lower` takes the engine's `StructRecords`, since only the engine knows each
struct's primary record. It runs in two passes:

```
bound tree ─► one walk: M1's rewrites, scalar expansion, match lowering, materialisation of mapped calls,
              record crossings, host bridges ─► spilling ─► lowered tree (size check, emission)
```

Scalar expansion, match lowering and materialisation run in one walk, since they nest (a `match` value inside a
struct construction inside a mapped call's argument). The spilling runs last over each function body (the `$init$`
functions of compound module variables and the bridges included), each top-level statement and a snippet's body. The
lowered tree holds only scalar values and these lowered-only nodes, which the binder never makes:
`RegisterRead`, `RegisterWrite`, `ScalarAssignment`, `SwitchValue`, `LoweredMatch`, `MaterialisedCall`,
`RecordAccessor`, `RecordConstruction` and `GlobalScalarRead`.

**Purity.** Two notions decide when evaluation may be moved or repeated (`Purity`). A **pure** expression has no
effect and its value cannot be changed by any other expression: a literal, a folded constant, a read of an immutable
local (`let`, parameter, `self`, hidden local), and a linkage constant (a cell object, the services, the registers,
the generator, an exception mapping; the cell object, not the variable's value). Nothing else is pure: not a `var`
local (a block in a later operand may assign it), not a module or global variable or a Java field (a call may
re-enter the VM or run host code), not a call. An expression with **no effect** (a literal, a read of any local, of a
module variable's cell or of a struct global's cell) may be left out or reordered, though another expression may
change its value. A **needy** node needs an empty operand stack (`NeedyNodes`): a Java call or construction with
mapped exceptions, since its handler resumes with an empty stack (correctness), and a loop, since HotSpot compiles a
loop on-stack only when nothing is pending under it (performance).

**Scalar expansion** (`ScalarExpansion`, milestone 4 design 7.5). A compound local or parameter becomes one local per
scalar, named `name$path` with the local's kind and span. A compound expression becomes an `Expansion`: a prelude of
statements (hidden locals holding operands, in evaluation order), then one scalar expression per scalar of the layout,
and whether it completes normally. The rules, in order:

1. **Operands.** The scalars of an operation's operands (a call's arguments, a construction's initialisers, the two
   sides of an equality, the target of a field read) are gathered left to right (`ScalarOperands`); before an operand
   with a prelude, the scalars gathered so far that are not pure are stored in hidden locals, so that they are
   evaluated before that prelude runs. The operation stands in a value block where it occurred, so conditional
   evaluation (`&&`, `if`, arms) is kept and a call's register reads always follow it immediately. A hidden local is
   made only where the order of evaluation could be observed: a field read of a value that is not a local stores its
   target's scalars only when a scalar outside the field has an effect, so `hero.position.x` on a `var` reads
   `hero$position$x` directly, and a field read of a module variable or a struct global reads only the field's cells.
2. **Component-wise operations** become one scalar operation per scalar: the operations of the built-in structs
   follow language 14.4's definitions literally (`VectorLowering`, `VectorFormulas`, `F32Operations`, `SlerpLowering`:
   each `f32` operation one rounding, sums associated to the left, 5.14), and an operation that reads its operands in
   another order or several times first stores those that are not pure when one has an effect. `normalized()` calls
   `VectorMath` with the registers first and reads them after, like a script function; `slerp` is lowered from its
   definition as `if` values, since a support method would take ten parameters.
3. **Construction** evaluates its initialisers in written order, those that are not pure first stored in hidden
   locals only when the written order differs from the layout order; a variant writes its tag and the neutral value of
   every slot it does not use (4.1). A constant is a literal per scalar.
4. **Assignment of a whole value** is a `ScalarAssignment`, which pushes every scalar of the source, then stores them
   into the targets in reverse order: `p = vec2(p.y, p.x)` needs no temporaries. A `let` of a compound value becomes
   its prelude and one declaration per scalar local, since no initialiser can read the local being declared.
5. **Equality** compares the scalars pairwise, combined with an eager `&`, negated for `!=` (`ScalarPairs`); for a sum
   type, the tags, then a `SwitchValue` on the tag selects the comparisons of that variant's slots (none when no variant
   has fields; no switch for a sum type of one variant).
6. **Returns** of a compound value store its scalars in hidden locals (only those that are neither literals nor local
   reads, and only when the value has more than one scalar), write the registers with only local loads and constants as
   operands, and return the first scalar (`RegisterTransfers`). A call of a compound-returning function, method,
   operator or support method stores its result and every register in hidden locals named `returned`, right after it.
7. **Compound values of blocks, `if` and `match`** get **result locals** (`ResultLocals`): hidden scalar locals
   declared before the node with neutral values, so that every path into the join assigns them. Each branch or arm
   that completes normally ends with a whole-value assignment of its value into them, the last statement of its own
   statement list; one that cannot complete gets none; when none completes, the node is lowered to its statement
   form. The node becomes a statement and its value the reads of the result locals. A `match` value, and an `if`
   value with an `if let` condition, use result locals even for a scalar type: one local, none for `()` and for a value
   that cannot complete normally. Other scalar `if` and block values keep M1's value-producing form.

Other compound constructs follow from these. A compound module variable is one scalar module variable per scalar, each
with its own cell, named `name$path` (`ModuleVariableScalars`, 5.2); its initialiser becomes a synthetic function
`$init$name` returning the value, which the module initialiser calls and whose scalars a `ScalarAssignment` stores
into the cells. A top-level statement that expands into several statements stays one block, so that the size check
never splits a call from its register reads. A struct global variable is read with `GlobalScalarRead` and written
through `GlobalCellPlace`s, one cell per scalar (`GlobalVariableScalars`). An operator call becomes a call of its
function, its operands swapped (stored first when impure) or its result negated for a derived comparison. The
built-ins whose value is an `Option` (`i32.parse`, `f32.parse`, `indexOf`) are lowered by `OptionCallLowering`: the
parsers return the tag and the value in a register, like a script function; `indexOf`'s index is stored, and its sign
gives the tag. Records crossing to and from Java, and the bridges `f$host` of exported functions, are built by
`RecordLowering` and `BridgeLowering` from the same nodes (5.16).

**Match lowering** (`MatchLowering`). Each `match`, and each `if` whose condition is an `if let`, becomes a
`LoweredMatch` over the decision tree the checker built (3.7): the scrutinee's type and scalar locals, the tree, each
arm's bindings (each binding with its scalar locals), guard and body, the `otherwise` block of a failed `if let`, and
its completion. The scrutinee is evaluated once into hidden locals, except the scalars that are already pure local
reads (4.4). In an `else if` chain, an `if let` condition ends the `if` before it: the arms from it on become the `else`
block of the arms before, and its own `otherwise` is the rest of the chain. What no path of the tree reaches (the body
of an arm no leaf takes, the rows after a guard that cannot complete normally, `otherwise` when no path fails) is left
out, so a lowered `match` can complete less often than the checker's completion says
(`match x { _ if { return 1; true } => 2, _ => 3 }` cannot). The Class-File API rejects dead code, so the lowering
judges completion from the lowered result wherever it builds a block: statements after one that cannot complete are
dropped (`Completion.endsNormally`), `if` and block values and result-local branches take their completion from their
lowered parts, and a `while true` loop exits only through a `break` that survives (`LoopJumps`); the emitter emits a
loop's step only when a `continue` survives.

**Mapped calls as values** (`ResultMaterialisation`). A Java call with mapped exceptions whose value is used becomes the
statement `MaterialisedCall(call, targets, errorRead)`, whose normal path and handler write the `Result`'s scalars into
hidden locals `result$…` (3.5), and the value is the reads of those locals: the `Result` never exists as an object.
When nothing reads the error (no pattern tests or binds inside `Err`, nor binds the whole `Result`), `errorRead` is
false and the handler stores `null` instead of converting the exception, so a `string` error's message, which runs the
host's `getMessage()`, is read only when a pattern reads it. A discarded mapped call (`let _ = call(...)`) is
materialised without reading its error. A call returning a record materialises a `Result` holding the record object,
whose components are read after the join, under the `Ok` tag (5.16).

**Spilling** (`Spiller`, last). Every needy node must run on an empty operand stack. What would be pending under a
needy node is evaluated first into hidden `let`s named `spilled`, which carry the span of the expression they hold, so
a trap reports the same line; statements of value blocks holding needy nodes move out to the statement list they are
evaluated in. Spilled statements must run exactly when, and as often as, the expression they come from, so they are
placed by **evaluation point**, the statement list that runs once each time a sub-expression is evaluated: the
statements of a block; a later condition of an `if` chain; the right operand of `&&` and `||`; the body of each branch
of an `if` and each arm of a `match`; a guard; the condition of a loop. A `for` loop's bounds are evaluated once,
before the loop, and spill in front of it like any operand.

`spill(e, top)` returns statements `P` and a residual `r` such that running `P` then evaluating `r` is `e`, where `top`
says that `e` itself sits on an empty stack: the whole value of an expression statement, of a `let`, of a `return`,
of a plain assignment to a local or of a store in a static Java field, a module variable's initialiser (evaluated in
its own method `$init$name`, so what it spills stays there, as a value block `{ P; r }`), a first condition or a
scrutinee, the value of a block. An assignment to a module or global variable has the cell under its value, and a
store in an instance field its receiver. Statements:

- a simple statement spills each expression in emission order (`spillOperands`), giving `P + [S(r)]`;
- an `if` chain spills its first condition before it and lowers each branch block in place; a later condition whose
  spilling gives statements splits the chain before it, the arms from it on becoming the `else` block
  `{ Pₖ; if rₖ { Bₖ } else if … }` of the arm before (a condition whose spilling gives none stays in the chain);
- a loop whose condition holds a needy node becomes a loop without condition whose body starts with
  `{ P_c; if !r_c { break; } … }`, so the spilled statements run before every test, `continue` included;
- a `match` spills its scrutinee before it, lowers each arm body in place, and turns a guard holding a needy node into
  a **guard block** `{ P_g; r_g }` that stays at its leaf.

Expressions: an expression without a needy node is returned unchanged. A value block `{ S₁; …; Sₖ; v }` moves its
lowered statements, then `v`'s spilled statements, to the enclosing evaluation point, never across one. `a && b` and
`a || b` spill `a` as a first operand; when `b` holds a needy node, the node is first rewritten as
`if a { b } else { false }` (or `if a { true } else { b }`), then handled as a control node. A control node (`if`,
`match`, or a rewritten `&&`/`||`, used as a value) spills its first condition or scrutinee as `top`, lowers its other
parts as for statements, each branch value spilled as `top` at the end of its own block, and, unless it is itself
`top`, is held in `let $t = C'`. A needy call spills its operands and, unless `top`, is held in a hidden local. Any
other operation spills its operands in emission order (`EmissionOperands`): with `m` the last operand holding a needy
node, each operand before it is spilled and, when its residual is not pure, held in a hidden local; operand `m` keeps
its residual; the operands after it stay. What an emitter pushes before the operands (`new C; dup` of a Java or
record construction, the array of a five-part interpolation, the services object of `print`, the generator, a
module or global variable's cell, an instance field's receiver) is listed as the operation's first operand: the
constants are pure and pushed after the spilled statements, and a receiver that is not pure is spilled like any
operand. Register writes and record constructions take only pure scalars, so they have no needy operand.

Why it is correct, by induction on the tree: every needy node in the output is the whole initialiser of a `let` in a
statement list, or a `top` value of a statement, a guard block or a branch, or a first condition or scrutinee, and
each of these starts on an empty stack (the statement lists of a function body, the top level and a snippet; a branch
block, after its condition was consumed by the jump; a loop body's first statement; a guard block, the scrutinee and
bindings being in locals). Every `P` is placed in the statement list of the evaluation point of its expression,
immediately before the residual's use, so each spilled statement runs exactly when, and as often as, its expression
did. `spillOperands` keeps operands left to right, and an operand left in place is pure or after the last needy one.

```
print(1 + match Quests.parse(s) { Ok(n) => n, Err(_) => 0 });
let $r = Quests.parse(s); print(1 + match $r { Ok(n) => n, Err(_) => 0 });     // services and 1 stay in place

if x > 0 { a() } else if 1 + match Q.parse(s) { Ok(n) => n, Err(_) => 0 } > 2 { b() }
if x > 0 { a() } else { let $1 = Q.parse(s); let $2 = match $1 { ... }; if 1 + $2 > 2 { b() } }

while n < match Q.parse(s) { Ok(v) => v, Err(_) => 0 } { n += 1; }      // n is a 'var'
loop { let $1 = n; let $2 = Q.parse(s); let $3 = match $2 { ... }; if !($1 < $3) { break; } n += 1; }
```

So a mapped call, a `match` over one and a loop may stand in any operand position, and a long loop inside a value
block with a pending operand is compiled on-stack like any other. The spiller is static and keeps no state; a hidden
local may hold an `i64` or a Java `double` (a Java call's result passed directly to a Java parameter), which takes two
slots. `SpillingTest` has one case per evaluation point, observing through side effects that each spilled call runs
exactly as often as the original, and `LoweringInvariantTest` walks lowered modules as the emitter evaluates them
(`StackDepthWalker`) to check that no needy node has anything pending under it.

**Statement scopes** *(M4)* (`StatementScopes`). The emitter frees a block's slots when the block ends (3.5), so the
statements one statement becomes, when lowering or spilling adds hidden locals to them, are kept in a block of their
own, and the next statement reuses their slots: two consecutive `p = p + vel * dt;` use the same six hidden `f32` slots,
and a function of many vector updates keeps its local accesses short (`LocalSlotReuseTest`). A variable the statement
declares for the statements after it (the scalars of `let q = p + v;`) is declared before the block, holding the zero of
its type, and assigned in it. The last statement of a list needs no scope, since the end of the list's own block frees
its slots. The top-level statements of a module are grouped the same way for the initialiser's split. A statement
lowering wrote itself to declare a hidden local (a weight of `slerp`, in the block whose value reads it) is left as it
is, since the statements after it read that local.

**Collections** *(M5)*. The lowering takes collection operations apart in the same walk, after scalar expansion, with
lowered-only nodes: `ColumnRead` and `ColumnWrite` (an element scalar at an index, through a fetched or hoisted column;
a tag read is part of its column read), `NewStorage` and `EmptyStorage` (a storage of a shape descriptor, 4.2),
`RuntimeCall` (a call of an allowlisted support member: every counting operation, `retain`, `release`, `protect`,
`depth`, `unwindTo`, `detach`, `reserveSlot`, `appendSlot` and the others, and the borrow checks), `HelperCall` (a
generated helper of 3.5: `FIND`, `SLOT`, `EQUALS`, `TEXT`), `CollectionLoop` (the counted loop of 3.5) and
`ExitCleanup` (what a `return`, `break` or `continue` releases and unwinds). The classes: `CollectionLowering` (the
ownership of each value, declarations, assignments, discards, module variables, `filled`, conversions, exits),
`CompoundOwnership` (compound values holding collections), `ElementPlaces` (places through elements, their
resolution, `add`, `insert` and the removals), `MapLowering` (keys, map places, literals and members),
`CollectionLoops` and `Aliases` (loops and `for var` aliases), `CollectionHelperCalls` (`==` and text forms),
`OwnershipFrames` (operation frames, protections, borrow-check reads and checks), `Protections` (each operand's source
and the protection rule of 4.3) and `LastMentions` (release points). It applies 4.3's rules construct by construct:

- **Ownership.** Each collection scalar of each value carries its classification, owned or borrowed (4.3). Owned
  scalars live in counted hidden locals until a store moves them or their consumer releases them. Conservatively,
  element reads used as whole values and the values of blocks, `if` and `match` are retained into owned locals; only
  reads of locals, parameters, `self`, bindings, module and global variables, host arrays and aliases, and fields of
  these, stay borrowed. An owned compound value taken apart has each collection scalar either a read of an owned
  hidden local or the empty storage or `null`; a borrowed one is retained into owned locals (`retainBorrowed`), a
  call's result moved into them (`adoptResult`).
- **Operation frames.** A frame opens per statement, per `while` condition, per call with collection operands, per
  block value, per list or map literal element, per `match` or `if let` scrutinee, per guard and per module-variable
  initialiser; an operation that protects an operand records the pin-stack depth before its first protection and
  unwinds to it when its frame ends, after the call's register reads. `Protections` decides each borrowed operand's
  protection from its source: a `var` local when a later operand changes it (`ChangeFinder`), any other place when a
  later operand has an effect (`EffectFinder`: a call of any kind, an interpolation, a compound `==`, a text form
  running script code, a store, changing method or `for var` on a place that is not a local or is an alias). An
  element read used as an operand is impure, so M4's rule 1 stores it into hidden locals when a later operand has an
  effect; such a hidden local takes the protection of the place read. A field read of an element reads only that
  field's columns; a field of a variable is borrowed from the variable at its root.
- **Reads through `[]` and the non-changing members.** The collection is read first, then indices, keys and arguments
  ([language 9.5](../language/09-collections.md)). Read from a place, it is protected until the read when a later
  operand can change it; read from an owned temporary (`make()[i]`), it is released right after the read. Either way the
  source is covered only for the read, so the read retains its result's collections, owned wherever they go.
- **Places.** An element store, compound assignment or changing method (`ElementPlace`: a root and a path of field and
  element steps) evaluates the path's indices and keys, the value and the arguments left to right, retains every
  borrowed collection among them, and only then resolves the place (4.3: each collection on the path detached when
  shared, or `checkNotLent` through a host array), so a change goes into the collection as it is when it is made and no
  storage comes to hold itself. A place whose old value holds collection scalars gets a **replacement check**
  (`requireReplaceable`) on each before the first store, then the stores, then a release of each old scalar: a trap
  leaves the place unchanged. Each old scalar is typed by the place's layout (for a pool slot, the slot's type),
  never by the new value, which may hold a `null` of no storage class there (`None`, `Err`, a variant without
  payload). A local's replacement needs no run-time check: a pinned or lent storage has one holder, so a local holding
  one is on the path of a `for var` of its own function, whose replacement E0285 rejects.
- **Constructions and literals.** Each borrowed collection field, element, key or value is retained at its read, not
  at the end, so later operands cannot change it, and a pinned one is copied by that retain. A list or map literal
  creates its storage (`NewStorage`) and writes each element, or stores each entry as `m[k] = v` would, so a repeated
  key keeps its first position and its last value. `filled(n, v)` evaluates `n`, then `v` owned, creates the storage,
  writes `v` at entry 0 without moving it and calls `fill()`, which counts `v`'s collections once per element; the
  frame then releases `v`. `toList` and `toArray` move an owned receiver or retain a borrowed one.
- **Blocks, `if`, `match` and `if let` values.** Each branch that completes stores its value into the construct's
  owned result locals (retained if borrowed) before the branch's own locals and bindings are released.
- **Scrutinees, bindings and guards.** A scrutinee read from a `var` local or a module variable is protected when any
  arm has a guard; once an arm is chosen (`OwnershipFrames.takeChoice`), the protection is undone and an owned
  scrutinee released, at the start of the arm's body or of the failed path, after the bindings are made. Bindings are
  counted locals: `MatchEmitter` retains each counted binding scalar at its leaf and releases them when the guard is
  `false`, and the body releases them at their last mention. So `if let Some(_) = groups.get(id) { groups[id].add(x); }`
  neither copies nor traps.
- **Loops** (`CollectionLoops`). A `for var` evaluates its path's indices once, reads the collection without resolving
  it and ends on length 0, then resolves the whole path and only then pins each collection on it, root first, so that
  no pin is pushed before the last detach. Its alias has no JVM local (`Aliases`): its reads and writes are
  `ColumnRead`s and `ColumnWrite`s at the loop's counter without an index check, and every assignment through it goes
  through `ElementPlaces`. A loop without `var` lexically inside `for var` loops of the same function first tests its
  storage against the storages they pinned of its element type (an `||` of reference equality tests into a hidden
  `bool`): a live loop takes nothing and retains its variable's collections per iteration. Otherwise it iterates an
  owned value through its owner local, a local that only its declaration assigns through that local, and any other
  borrowed value through an uncounted hidden local, protected when the protection rule says so. A loop variable's
  scalars are copied at the start of each iteration, only those the body reads; an index variable is the counter
  itself, immutable to the body; a map loop's counter runs over `entryCount()` and skips removed entries.
- **Releases and exits.** A named local or binding is released right after the last statement of its declaring block
  that mentions it (`LastMentions`), and one the body never mentions before its first statement. A `return`, `break`
  or `continue` lowers to an `ExitCleanup` before the jump: the emitter releases the counted slots it leaves (the whole
  pool for a `return`, the slots declared or owned-assigned inside the loop for a loop jump), setting each to `null`,
  then unwinds the pin stack to the outermost depth the jump leaves. A returned value is first evaluated into counted
  hidden locals, and all of this comes before the return registers are written, so the register rule (4.1) holds.
- **Module variables.** A collection module variable's initialiser runs in its own `$init$name` method with its own
  pool and frame, and its owned value is moved into the cell.
- **The borrow checker** (test builds only, 6). With `CompilerSettings.borrowChecks` on, each borrowed source records
  its storage's `version` at its read (`BorrowChecks.read`) and checks it at the end of its frame (`check`), every
  borrowed operand of every operation and a protected scrutinee when an arm is chosen; every owned value checks at its
  last use that its storage is still held (`held`); and every in-place change advances the version (`changed`) of every
  storage on its resolved path, and an alias write of every storage on its loop's whole path (E0289's, 3.3): each of
  those is unique or pinned, so a reference to any collection holding the changed one sees the change. Exempt: a `for
  var` loop's own path references, which alias writes change by design, and the iteration reads of a live loop, whose
  version local is `BorrowChecks.LIVE_VERSION`.

`==` on collections and text forms (`CollectionText`) lower to helper calls in a frame of their own, the text's under
the protection rule when an element type has a script `toString`. On a struct or sum type holding collections, the
equality compares field by field following the types, and a sum type's fields only when the tags are equal (`&&`
rather than M4's eager `&`), since a pool slot of storages may hold collections of different types in different
variants.

**Coroutines** *(M10)* (`CoroutineFrames`). The binder lowers `wait until condition;` to `while !condition { wait
next; }`. Lowering a coroutine function's body keeps a stack of the variables its blocks declare, the parameters at
the bottom: each block's locals, the bindings of a `match` or `if let` statement arm, a range `for`'s variable and
end, and the held collection, counter, element and key of a suspending collection loop (below); a direct lambda's
local stands for the snapshots of its captures, which live as long as it does. When R5 releases a counted local
(`LastMentions`), it leaves the stack: its JVM local is `null`, so no later `wait` spills it. Each `wait` becomes a
lowered `Suspend` statement carrying its state index, from 1 in source order, its **live set**, the variables on the
stack at the `wait`, and its operand (`wait seconds`), which the spiller makes a temporary like any needy operand. The
**frame variables** are the parameters, then every variable of a live set, each in the order it is first met, each
with its scalars (a compound variable's are `ScalarExpansion.scalarsOf`'s), its frame name (a hidden variable's is
`$name#ordinal`, after the statement that declares it), its role (a loop's counter is an index or an entry index of
its held collection); the function's `BoundFunction` carries them as a `CoroutineFrameLayout`, with a `CaptureShape`
that gives each scalar its slot among the frame's `int`, `float` and reference slots, the counted ones marked, and the
body fingerprint of the function (`CanonicalSyntax`, milestone 10 design 6.2), which hashes its canonical syntax, its
frame variables and its states' live sets.

A **suspending collection loop**, a loop without `var` whose body holds a `wait`, takes the **held form**
(`CollectionLoops`): neither a protection nor a borrow can outlive the call from the host, so the loop holds its
collection, an owned value as it is and any other retained into an owned hidden local (which copies only a pinned
one, a map as a list); each iteration copies every scalar of its element and key into their variables, of the kind
`HELD_LOOP_VARIABLE`, which the binder gives them when the body holds a `wait`, retaining the counted ones and
releasing them at the iteration's end, `break`, `continue` and `return` releasing them as they release any counted
local of the loop.
