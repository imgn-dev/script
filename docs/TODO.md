# To do

Features asked for by the owner and not yet built. Remove an entry when it is done. Letters and numbers are those of
the owner's request of 2026-12-17.

## L. What got in a host's way, second list (owner's list of 2026-12-20)

Numbers are those of the list, which continue the first (K, done).

3. A declaration limited to the modules under given module-name prefixes; a refused import reports E0319 alone.
13. A diagnostic without a position: one that names only a source, or none.
14. `CompiledModule.value(name, Class)`: an exported constant read without a VM.
15. `declareEnum(Class<?>)`, for an enum found by reflection.
16. An exact-result check of a function against a host interface: no dropped, nullable or `Option` result that
    could hand the host a `null`; type variables in a host method refused or resolved.
17. `ClassDeclaration.describe(Member, String)`.
18. Parameter names in the definitions listing.
19. `Engine.Builder.plainTrapMessages(...)`: host exception types whose traps read their message alone.
20. Cheap traps on the host's thread: a few microseconds and about 1 KB, whatever the Java stack depth.
21. Which engine compiled a module.
22. After `Vm.prepare()`, the first run of any instruction allocates nothing.
23. `Vm.timing(boolean)`: timing turned on and off per VM.

## J. Delivery (must before the game's release)

1. A release on Maven Central.
2. The language reference shipped as an artifact, versioned with the code.
3. A statement that the library builds and runs without preview features on JDK 25.
