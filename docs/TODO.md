# To do

Features asked for by the owner and not yet built. Remove an entry when it is done. Letters and numbers are those of
the owner's request of 2026-12-17.

## D. Getting content out of scripts (must)

6. The column of a trap's script position: `ScriptTrap.location()` gives the line of the innermost script frame only.
   A side table from bytecode offsets to columns would leave the classes and the hot paths unchanged, but a
   `StackTraceElement` carries no bytecode offset, and the traps built from a cause's trace (`java exception`, `call
   depth exceeded`) cannot be walked with `StackWalker` for one (design 5.6). It needs another way to find the offset
   of a frame, such as recording it in the trap where the generated code throws, which costs bytecode.

## K. What got in a host's way (owner's list of 2026-12-19)

Numbers are those of the list. D6 above is its number 6.

1. An engine setting that makes module-level mutable state a compile error: a top-level `var` and a top-level
   `coroutine`, each with its own code.
2. An engine setting that refuses `global` declarations.
3. An import rule: the module-name prefixes that the modules of a prefix may import.
4. The `SourceAnalysis` of a source from the result of compiling it, so that a host parses once.
5. Syntax node kinds as public, stable API, with named children.
6. A trap's full position (line, column, offsets), the name of its source, and a `Diagnostic` from a trap.
7. Typed readers: a non-null `vm.value` that throws when absent, and `vm.values` for a list of structs.
8. A warning for a module-level `let` or `const` that is neither exported nor used.
9. `declareEnum(Class)`, which exposes every constant.
10. A check, without a VM, of an exported function against a host functional interface; constants for the built-in
    types of `TypeInfo`.
11. Literal values in the syntax tree: a string's decoded value, a field initialiser's field name.
12. Declaring a non-public type through a `MethodHandles.Lookup`.

## J. Delivery (must before the game's release)

1. A release on Maven Central.
2. The language reference shipped as an artifact, versioned with the code.
3. A statement that the library builds and runs without preview features on JDK 25.
