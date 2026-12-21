### 5.3 Class definition, loading and unloading *(M0, M2, M3, M4, M6, M7, M9, M10)*

Each compiled unit installed into a VM gets its own **unit class loader** (`ScriptClassLoader`), which defines the
unit's classes as ordinary classes under the package `script` (a module `combat` compiles to `script.combat`, a module
`monsters.skeleton` to `script.monsters.skeleton`, in the package `script.monsters`) and holds the unit's linkage
table. The loader is named after the unit (`script:combat`, `script:monsters.skeleton`), and stack trace elements
carry that name, which is how script frames are recognised: a frame's module is the loader's name after `script:`,
whole, never the class's simple name. The dots of a module's name are package separators in a binary name, which the
unit loader defines as it defines any other, having no parent to consult; the class `script.monsters` of a module
`monsters` and the package `script.monsters` of `monsters.skeleton` live in different loaders and never meet. A member
name cannot hold a `.`, so where a module's name labels a call site or a linkage constant (the `$script$` call of
another module's function, the cell of its variable, its coroutine starters), its dots are written `$`
(`$script$monsters$skeleton$spawn`): the name is only a label, the linkage entry being found by index (5.5). A
snippet's class is `script.$snippet` in a loader named `script:<snippet>`, and the linker unit of a host-function
shape (5.5) `script.$linker` in `script:<linker>`; neither name is an identifier, so no module can have it.
A snippet's class is initialised when it is installed, not at its first call, which a host function may make deep in
a recursion (5.6). *(after M10)* So is a module's class, which has no static initialiser, before the handles on its
methods are made, so that none carries an initialisation barrier its first call would replace (5.20.4). The loader
then links its unit's instructions once (`ScriptClassLoader.link()`): `Vm.prepare()` links the modules, a snippet's
handle links its unit, and an engine's shared units and global bridges are linked when they are defined. It points
every call site the unit links to at an empty handle, resolves the classes and strings the classes name, runs each
class's `$link`, and restores the targets (5.20.4). *(M4)* Each
struct global variable's bridge unit (5.16) is a class `script.$global` followed by a counter, in a loader of its
own named `script:<global path>` (`script:<global world.spawn>`), whose linkage table holds the variable's cells.
*(M6)* An engine's **adapter unit** for a host functional interface (5.12) is a class `script.$adapter` in a loader
named `script:<adapter ` followed by the interface's binary name and `>`, and its **event bridge unit** a class
`script.$events` in `script:<events>`; neither is a script frame in a trap's stack (5.6).

- **Why not hidden classes.** Hidden classes (`Lookup.defineHiddenClass`) would give per-class unloading and class
  data for free, but the JVM leaves their frames out of exception stack traces unless a diagnostic flag is set
  (verified on JDK 25: a hidden class's frame only appears with `-XX:+ShowHiddenFrames`). Stack traces that point at
  script lines are a requirement, and a debugger should see script frames, so script code is defined in ordinary
  classes.
- **Unloading.** A unit's classes are reachable only through its loader and the VM's references to them (the call sites
  of a module's exported functions, the VM's snippet cache and the slots of snippet handles). When a module is reloaded
  or a snippet is evicted from the VM's cache and no handle targets it any more, the VM drops those references and the
  loader, its classes and its linkage table are collected. *(M7)* A reload retargets every kept call site and slot to
  the new version and retires the others to a `function unavailable` target, and its commit drops the journal that held
  the old targets, so the old version's classes are collected while the VM and the host's handles live: what Java holds
  leads only to the new version or to the trap, which names no class. So are the classes of every unit of a VM the host
  drops. A loader per unit costs about as much metaspace bookkeeping as a non-strong hidden class, which also gets its
  own class loader data in HotSpot.
- **Visibility and the sandbox.** A unit loader has no parent delegation. Its `loadClass` resolves only: the unit's own
  classes, the fixed compiler-runtime list (5.4), the classes declared on the engine, and the **boundary types** of the
  engine (5.4), each returned as the existing `Class` object, by exact name. Any other name throws
  `ClassNotFoundException`. So even a compiler bug cannot make script code link against an undeclared class: the
  compile-time rule (no reference is ever emitted) is backed by a link-time rule. Units never reference each other's
  classes; cross-unit calls go through call sites (5.5), *(M6)* calls of another module's functions through its script
  call sites, and reads of its variables through its cells, both linkage entries (5.2). Only the event bridge unit's
  loader resolves `ScriptTrap`, the catch type of its handlers (5.4). The map of these classes is computed once per
  engine (`JavaClasses.reachableClasses()`, M3) and shared, immutable, by every loader of the engine. Since a loader
  resolves by name, it can see only one class of each name: `Engine.Builder.build()` rejects (`IllegalStateException`)
  two declared or boundary classes, or one of them and a runtime class, that have the same binary name but are different
  `Class` objects (two mods' `util.Handle` from two class loaders).
- **JPMS.** Unit classes live in their loader's unnamed module, which reads every module. When it creates a loader, the
  module `be.imgn.script` adds a qualified export of its runtime support package
  (`be.imgn.script.internal.runtime.support`) to that unnamed module, so generated code can call the runtime while the
  package stays unexported to everyone else, and adds a read edge to it so the VM can look up the unit's methods.
  Generated code can access a declared class only if its package is exported to the unit's unnamed module, so
  `declareClass` (M3) checks `module.isExported(packageName, probe)`, where `probe` is the unnamed module of a tiny
  class loader of its own (`ProbeModule`): the package must be exported unconditionally, or to all unnamed modules
  (`--add-exports` or `--add-opens ...=ALL-UNNAMED`); otherwise the class is rejected with a message saying so, unless a
  lookup given to the builder opens it: generated code then never names it, and reaches it through the handles of its
  members (5.15), though the unit loaders still resolve it by name, for the bootstraps. On the class path every package
  is exported. M2's host-interface check stays stricter (exported to everyone), since host interfaces are reached
  through `MethodHandles.publicLookup()`, or through the lookup that opens one. A boundary type must be accessible in
  the same sense (public, its package exported to the probe), or it is replaced by an accessible supertype (5.15). The
  warm-up's own engine declares a class of the runtime support package itself, which only an internal entry
  (`declareRuntimeSupportClass`) accepts (5.6).
- **Struct records (M4).** A record declared or mapped as a struct (5.16) is a declared class for every rule at the
  class level: `JavaClasses.reachableClasses()` includes it, so a unit loader resolves it by name, its package must be
  exported to the probe module, it counts in the binary-name collision check, it is in the restricted stack-map
  hierarchy (3.5), and `build()` initialises it at the host's depth. Only its canonical constructor and accessors are
  visible to generated code (5.4).
- **Adapter and event bridge units (M6).** An adapter unit holds one static method, which calls a function value
  through its target and moves records in and out (5.12); it has no linkage table, since the VM's converter binds the
  VM's return registers to it. The engine generates it under its lock, at the host's depth, when a unit of one of its
  VMs that converts to the interface is installed or linked, keeps it for its life, and shares it with every VM. The
  event bridge unit holds the dispatcher of each event the engine declares and, for an event with record parameters,
  its host-facing method; it is compiled once when the engine is built, initialised at once, and its call shapes
  pre-linked (5.5). Both go with their engine.
- **Failed installations (M6).** A function value of a module whose installation failed may outlive it (5.2): its
  slot is retired, so the value's target no longer reaches the unit's methods, and the unit's loader, classes and
  linkage table are collected once nothing else holds them, as a snippet's are.
- **Bridge units (M4).** A struct global's bridge unit is reachable only through the `GlobalEntry` of its definition,
  which holds its two proxies (5.16). Retiring the definition drops that reference, and handles of a retired
  definition refuse every use, so the unit's loader, class and linkage table are collected as a snippet's are; they
  also go with their VM. One loader per definition makes each unloadable on its own, at the cost of one small class
  per struct global definition.

Alternatives considered: hidden classes (above); one loader per engine holding every unit's classes (no unloading of
individual units); defining classes in `be.imgn.script`'s own loader (cannot see host classes from another loader,
such as a mod loader, and offers no link-time filter).

**Debugging (M9).** Script classes are ordinary classes, not hidden ones, so a Java debugger sees them as it sees
Java code: each has a `SourceFile` attribute (the source's name), a `LineNumberTable` with a line per statement and per
snippet value, and a `LocalVariableTable` naming parameters and locals as the script does, a struct local one variable
per scalar (`position$x`, `position$y`, 3.5). A module's class is `script.<module>`, a snippet's `script.$snippet`.
`DebuggerTest` confirms it with JDI (6): a breakpoint by line in a module's class, its variables by name and value, a
step over, a step into another module's function through its call site, the stack's script frames with their source
names and lines, and a breakpoint on a snippet's value.

*(M10)* A coroutine function `intro` is two methods of its module's class (5.12): `intro$start` creates the
coroutine, and `intro$$resume` holds the whole body, which `intro$start` runs to its first `wait` and each tick of
`vm.advance` resumes. A breakpoint by line after a `wait` stops in `intro$$resume` during the tick that resumes the
coroutine, with its parameters and locals shown by name, since each keeps its slot and its `LocalVariableTable` entry
and is reloaded from the frame before the line runs. The stack's only script frame is then the resume's: whoever
started the coroutine has returned. Stepping over a `wait` leaves the method, as a return does, and lands in the
engine's scheduler (filtered out by the exclusions below); the next resume is reached by a breakpoint after the `wait`,
not by stepping. `DebuggerTest` stops at such a breakpoint, its variables and its stack.

- **`jdb`.** Start the host with `-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:5005` and attach
  with `jdb -attach 5005`. `stop at script.combat:12` sets a breakpoint at line 12 of the module `combat`, deferred
  until its class is loaded; `locals`, `print hits`, `next`, `step`, `where` work as for Java. Set `exclude
  java.*,javax.*,jdk.*,sun.*,be.imgn.script.*`, so that a `step` into a call of another module's function passes the
  JDK's call-site frames and the engine's code that links call sites and lands in the other module's code.
- **An IDE.** Attach a remote JVM debug configuration to the same agent, or debug the host directly. Reach script code
  by stepping into the host's `vm.call` or `vm.function` handle with the engine's and the JDK's packages in the
  stepping filters, or by a breakpoint on the class `script.combat` and a line, where the IDE offers one by class name.
  It shows the source when it finds the file under a source root at the class's package path followed by its
  `SourceFile`, the whole source name (`script/combat.script`, `script/monsters/monsters/skeleton.script`): the
  `SourceFile` keeps the source's folders, so that stack traces name it whole. The IDE side is not tested; the JDI test
  covers what an IDE asks of the JVM.
- **Limits.** Module and global variables are VM cells, not locals: a debugger shows them through the cells' fields,
  not by name (`vm.inspect()` and `vm.console` do, 5.18). Struct values are scalars: an inspector shows `position$x`
  and `position$y`, not a `position`. A breakpoint suspends the host thread that called into the VM, usually the game
  thread, with every engine invariant held mid-call: resuming continues the call, but evaluating script code from
  the debugger is not supported. Snippet classes come and go with the caches, one per loader and all named
  `script.$snippet`: a breakpoint on that name and a line stops in every snippet with such a line, the engine's
  warm-up snippets included.
