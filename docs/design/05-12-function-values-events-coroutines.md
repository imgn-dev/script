### 5.12 Function values, events, coroutines *(M6, M10)*

**Function values are VM data, not generated objects.** A function value is an instance of the runtime library's
final class `FunctionValue`, holding a reference to a VM-owned **function slot** and its captured values in
runtime-owned storage (an `int[]`, a `float[]` and an `Object[]`, each present only if needed). The function slot,
one per function identity in the VM, holds the current target: a `MethodHandle` of exact type `(FunctionValue,
parameter scalars...) result` that reads the captures and calls the compiled body. A call compiles to: load the
slot's target from the value, then `MethodHandle.invokeExact` with the exact scalarised descriptor, so primitives are
never boxed. Hot reload replaces slot targets; no function value refers to a generated class, so old units unload.
A function value that never escapes the expression that creates it is not created at all: the lowering step inlines
it or passes its captures as extra arguments (no allocation). Passing a function value to a Java functional interface
(M6) uses an adapter holding the `FunctionValue`: a proxy, or a generated class once those exist (5.5).

**Identity.** A named function's identity is its module and name. An anonymous function's identity is its module, the
path of enclosing functions (named functions and, for a lambda inside a lambda, the enclosing lambdas' identities), its
ordinal among the lambdas of that function, and a structural fingerprint: its parameter types, the names and types of
its captures, and a hash of its body's syntax tree. When a saved or reloaded function value is bound to the current
code: an exact identity match binds; otherwise, if exactly one lambda in the same enclosing function has the same
parameter and capture signature, it binds to that one and the VM reports the substitution to the host; otherwise binding
fails with an error naming the function, unless a host migration hook supplies a replacement or removes the value. A
named function whose signature changed fails the same way.

**Events.** Declared handlers (`on`) are code, registered at install and replaced on reload or restore; dynamic
subscriptions are `Subscription` values holding a function value, stored in per-event lists ordered by registration.

**Coroutines (M10).** Coroutines are lowered to state machines: a coroutine's locals live in a VM-owned frame object
(runtime storage for its scalars), a resume method switches on the state index, and `wait` saves the state and
returns, which makes a suspended coroutine ordinary saveable VM data. A suspended coroutine records the body
fingerprint of its `coroutine fn`; if the current code's fingerprint differs on reload or restore, resuming it is
refused with an error unless a host hook decides (cancel, restart, or migrate).
