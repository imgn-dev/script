## 15. Runtime errors *(M0 for division, M1, M2; M3, M4, M5, M6, M7, M8)*

A **trap** ends the current call from the host into the VM; the script cannot catch it. Traps:

| Trap                                    | Cause                                                          | Milestone |
|-----------------------------------------|----------------------------------------------------------------|-----------|
| `integer division by zero`              | `i32` `/` or `%` by zero                                       | M0        |
| `index out of bounds`                   | `substring` outside the string (M1); an array or list index outside `0..length`, `insert` outside `0..=length`, `removeAt` or `swapRemove` outside `0..length` (M5, 9.3) | M1, M5    |
| `java exception`                        | an exception thrown by a host function (M2), or by a Java method or constructor and not mapped to a result (M3, 10.7), or by the canonical constructor or an accessor of a record that crosses to or from Java (M4, 10.9); an exception other than a trap thrown by the host's event trap listener during a raise from a script (M6, 12.5) | M2, M3, M4, M6 |
| `java returned null`                    | `null` returned by a host function for a `string` (M2), a Java class (M3) or a record (M4), or by a Java method, or read from a Java field, under a type declared non-null (M3, 10.6); a `null` record, or a `null` component of a record declared non-null, at any depth, read from Java (M4, 10.9), or in a record the host gives a global variable of a struct type (M4, 11.1) | M2, M3, M4 |
| `invalid argument`                      | a function of `random` called outside its domain (M2, 14.5); `Array.filled` or `List.filled` with a negative length (M5, 9.2) | M2, M5 |
| `conversion out of range`               | `i32.fromLong`, `i32.toShort`, `i32.toByte` or `i32.toChar` of a value that does not fit (10.5) | M3 |
| `key not found`                         | `map[key]` read, or updated with `op=` or through a field, for an absent key (9.3) | M5 |
| `collection modified during iteration`  | a change of the length of a collection a `for var` loop pins, or its replacement (9.6), or of a collection `removeWhere` or `sortBy` is calling its function for (M6, 9.3) | M5, M6 |
| `collection is borrowed`                | a change to a lent collection, or a `for var` loop over it (9.6) | M5 |
| `function unavailable`                  | a call of a function value of a module whose installation failed, from a script or from Java (M6, section 2); *(M7)* of a value the host's migration made unavailable, or loaded unavailable from a save; through a value Java holds, a host handle or a published path whose function a reload removed or changed (6.11, 10.11, 11.3) | M6, M7 |
| `collection too large`                  | a collection beyond the maximum length, `2147483639`, or a map beyond 2^29 entries (M5, 9.8); a collection beyond the configured cap (M8) | M5, M8 |
| `execution budget exceeded`             | the call ran too long                                          | M8        |
| `call depth exceeded`                   | nesting deeper than the limit (M8); until then, a call that overflowed the thread's stack, *(M5)* or the equality or text form of data nested that deep | M1, M5, M8 |
| `allocation budget exceeded`, `string too large`, `vm size exceeded` | resource limits | M8 |

The host receives a trap as one exception type carrying the trap kind, a script stack trace (module, function, line),
the module at fault (that of the innermost script frame), and the Java cause if any. A trap raised by a host function
or a Java call (`java exception`, `java returned null`) has as its innermost frame the line of the script call, and as
its cause the exception, if any, whatever the exception's own stack trace. When a host function or a Java method calls
back into the VM and that nested call traps, the trap passes through the Java code unchanged, unless that code
catches it, and ends the script call that called it too.

*(M6)* The module at fault follows the code, wherever a value travelled: a lambda's frame belongs to the module whose
source contains it, a handler's frame (`on entityHit`) to its module, and a trap in another module's function names that
module, as for a direct call. `function unavailable` is the exception: its innermost frame is the caller's line, but it
names the module of the function that is not available (the module whose installation failed, or the module of the
function a migration or a reload made unavailable). A handler trap reaches the host through the event trap listener, or
through the raise (12.5). Which module a trap came from is reported; how much time each module used is not measured yet:
per-module time comes with M9.

*(M2, M3)* JVM errors (`Error`) thrown by Java code are not traps: an `AssertionError` or an `OutOfMemoryError` from a
host function or a Java method, or an `ExceptionInInitializerError` from a class's static initialiser, reaches the
host as it is, without a script stack trace or a module at fault. The one exception is a stack overflow, the
`call depth exceeded` trap below.

**State after a trap.** Apart from the all-or-nothing installation of a module (section 2), a trap undoes nothing: what
the script wrote to its variables and to Java objects before the trap stays, and what a host function or a Java method
did before it threw is the host's. *(M5)* The changes made to collections stay too, those made through aliases and in
partial loops included, and no collection stays pinned or lent after a trap: the next call may change any of them.

*(M5)* **Collections too large for the heap.** Until M8 caps collection sizes, a collection so large that the JVM cannot
allocate it (`List.filled(2000000000, "x")` on a small heap) reaches the host as an `OutOfMemoryError`, not a trap.
The VM stays usable: its collections are consistent, and the next call puts its bookkeeping right first.

**Call depth before M8.** Until M8 counts call depth, `call depth exceeded` is raised when script code overflows the
JVM's thread stack, so runaway recursion still reaches the host as a trap. The depth at which it happens depends on
the thread's stack size and on whether the JVM interpreted or compiled the frames, so it is not the same on every
machine; scripts that stay within the stack behave identically everywhere. The overflow can also strike inside host
code a script calls (the print sink, a host function, a Java method), leaving that code's state half-updated. If it
strikes in the static initialiser of a host class that Java code uses for the first time, the JVM marks that class
unusable for the rest of the process; the engine initialises the declared classes when it is built for that reason,
but the classes they use in turn cannot all be found. The trap's script stack trace comes from the JVM's, which keeps
at most 1024 frames by default, so the outermost frames of a deep recursion may be missing.
