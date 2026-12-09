### 3.4 Lowering *(M1, central from M4)*

Rewrites the bound tree into a form the emitter can translate one node at a time: loops into one loop form, compound
assignment into plain assignment, struct and sum-type values into their scalar components (4.1), `match` into decision
trees (4.4), closures into runtime capture storage (M6, 5.12), and coroutine bodies into state machines (M10).

M1's stage is `internal.lowering.Lowerer`, between the checker and the emitter. It rewrites:

- `while c body` into a loop node with an optional condition, a body and a step, without a condition when `c` is a
  constant expression with the value `true` (so the emitter emits no test and binds no unreachable exit label);
- `for i in a..b` into a block that stores `a` in the loop variable and `b` in a hidden local (evaluated once, left to
  right) and a loop with the condition `i < end` and the step `i = i + 1`; `for i in a..=b` into a guard `i <= end`
  tested once and a loop without condition whose step leaves when `i == end` before incrementing, so `i32.max` is
  never exceeded. The synthesised code carries the `for` header's span and line;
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
