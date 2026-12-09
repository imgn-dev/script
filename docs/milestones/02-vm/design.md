# Milestone 2: The VM — design

Milestone 2 turns the VM from a print sink with a list of modules into the long-lived, extensible state container the
brief describes. It delivers what the brief lists for it:

1. the split between an immutable, thread-safe **engine** and mutable **VMs** created from it (section 1);
2. **persistent state held in the VM**: module variables (top-level `let` and `var`) and host-defined global variables,
   stored in VM-owned cells (sections 2 and 3);
3. **incremental definitions** from Java (variables, constants, functions, namespaces) and their **redefinition
   rules** (sections 3 and 4);
4. **host calls** into exported script functions (section 5);
5. **snippet evaluation** with expected result types, the **snippet cache** and its invalidation, and **unloadable**
   snippet classes (section 6);
6. **background compilation** with installation on the VM's thread (section 7);
7. the **VM-owned random generator** (section 8).

It also delivers what earlier milestones deferred to it: warnings reach the host, and diagnostics are reported in
source order (section 11.2); the examples module (DESIGN.md 1.4, section 14).

What LANGUAGE.md and DESIGN.md say about M2 is the starting point. This document records where M2 refines them; both
are updated to match when the milestone is implemented (section 16).

## 1. Engine and VM

### 1.1 What lives where

| Engine (immutable, thread-safe, shared)                    | VM (mutable, one thread at a time)                        |
|------------------------------------------------------------|-----------------------------------------------------------|
| engine-level constants and host functions (1.3)            | VM-level global definitions: variables, constants, functions (section 3) |
| settings (the snippet cache capacity)                      | installed modules, their classes, cells and call sites    |
| the cache of compiled snippets (class bytes, 6.5)          | the cache of installed snippets (6.5)                     |
|                                                            | the random generator (section 8), the print sink          |

Several VMs can be created from one engine. A compiled module or snippet is independent of any VM: its class bytes
contain no VM-specific index (DESIGN.md 5.2), so it can be installed into every VM of its engine whose definitions
match the ones it was compiled against. Each VM defines its own classes from those bytes, because a unit's linkage
table binds its classes to one VM's state.

### 1.2 Public API

The exported package `be.imgn.script` grows as follows (Javadoc with `@since 0.1.0`; the project is unreleased). New
types are marked *new*.

```java
public final class Engine {
    public static Engine create();                                       // builder().build()
    public static Builder builder();                                     // new
    public Vm newVm(PrintSink printSink);
    public CompiledModule compile(Source source, VmDefinitions definitions);           // new, any thread
    public CompiledSnippet compileSnippet(String text, ScriptType resultType, VmDefinitions definitions); // new, any thread
    public CompiledSnippet compileSnippet(String text, VmDefinitions definitions);   // new: no stated result type

    public static final class Builder {                                  // new
        public Builder defineConstant(String name, ScriptType type, Object value);
        public Builder defineFunction(String name, MethodHandle implementation);
        public <F> Builder defineFunction(String name, Class<F> functionalInterface, F implementation);
        public Builder snippetCacheCapacity(int capacity);              // default 1024
        public Engine build();
    }
}

public final class Vm {
    public CompiledModule load(Source source);                           // was void: compile, install, initialise
    public VmDefinitions definitions();                                  // new: snapshot for background compilation
    public void install(CompiledModule module);                          // new: on the VM's thread

    public GlobalVariable defineVariable(String name, ScriptType type, Object initialValue);         // new
    public GlobalVariable defineReadOnlyVariable(String name, ScriptType type, Object initialValue); // new
    public void defineConstant(String name, ScriptType type, Object value);                          // new
    public void defineFunction(String name, MethodHandle implementation);                          // new
    public <F> void defineFunction(String name, Class<F> functionalInterface, F implementation);   // new
    public GlobalVariable variable(String name);                                                   // new

    public <F> F function(String moduleName, String functionName, Class<F> functionalInterface);  // new
    public @Nullable Object call(String moduleName, String functionName, Object... arguments);    // new

    public <F> F snippet(String text, Class<F> functionalInterface);                               // new
    public <F> F snippet(CompiledSnippet snippet, Class<F> functionalInterface);                   // new
    public @Nullable Object evaluate(String text);                                                 // new

    public VmRandom random();                                                                      // new
}

public final class CompiledModule { String moduleName(); String sourceName(); List<Diagnostic> warnings(); }   // new
public final class CompiledSnippet { String text(); Optional<ScriptType> resultType(); List<Diagnostic> warnings(); } // new
public final class ScriptType { I32, F32, BOOL, STRING, VOID; String name(); }   // new, 1.2
public final class VmDefinitions { }                                     // new: opaque, immutable, thread-safe
public final class GlobalVariable { ... }                                // new, 3.5
public final class VmRandom { ... }                                      // new, section 8
public final class DefinitionsChangedException extends IllegalStateException { String definitionName(); } // new
public enum TrapKind { ..., JAVA_EXCEPTION, JAVA_RETURNED_NULL, INVALID_ARGUMENT }                          // 9
```

Every method checks its arguments (`NullPointerException` for `null`, `IllegalArgumentException` for an invalid name,
type or value) before changing anything. `CompilationException` is thrown by every method that compiles, carrying
every diagnostic, sorted (11.2).

**Script types in the host API.** A script type is named by a public `ScriptType` token, a small immutable value
class with the constants `I32`, `F32`, `BOOL`, `STRING` and `VOID` (a function or snippet without a value; not a valid
variable or constant type), `name()` giving the script name and value equality. Later milestones add factories for
the types they introduce: declared Java classes (M3), structs and sum types (M4), `List<T>` and the other collections
(M5), function types (M6). A `java.lang.Class` cannot name those (generics are erased; structs are not Java classes), so
the token is introduced now rather than a second set of overloads later. The internal type hierarchy
(`internal.semantics.ScriptType`) is renamed `internal.semantics.Type` so the two never meet in one file.

Where Java types meet script types (the method types of host functions and the methods of host interfaces, 3.3, 5.1,
6.3), the mapping is exact: `int` is `i32`, `float` `f32`, `boolean` `bool`, `String` `string`, `void` no value; boxed
classes and every other type are rejected. Values are passed boxed where the API takes an `Object` (`Integer`,
`Float`, `Boolean`, `String`, never `null`), and must match the type exactly.

**Host interfaces.** `vm.function`, `vm.snippet` and `defineFunction(path, functionalInterface, implementation)` take a
host **functional interface**: a public, non-sealed interface with exactly one abstract method in the sense of JLS
9.8 (abstract methods that match a public method of `Object`, such as a redeclared `equals`, do not count, as for
`Comparator`), in a package exported unconditionally by its module (any package, on the class path). The engine finds
the method with `Class.getMethods()`,
gets its handle with `MethodHandles.publicLookup()` and builds instances with `MethodHandleProxies.asInterfaceInstance`;
both need those access conditions (`asInterfaceInstance` rejects a non-public interface). An interface that does not
meet them is an `IllegalArgumentException` saying why. A generic interface's erased types do not map: `Supplier<String>`
has an `Object` result and is rejected, so a `string` result needs a host interface, as `f32` does (the JDK has no
`float` functional interfaces).

### 1.3 Engine-level definitions

The brief puts "constants and global functions" in the engine declaration. `Engine.Builder.defineConstant` and
`defineFunction` declare global definitions that every VM of the engine starts with, under the same rules as VM-level
definitions (section 3). They are part of the immutable configuration: a VM cannot redefine them
(`IllegalStateException`), and a module or snippet's dependency on them never needs checking (4.2). Their
implementations are shared by every VM, so a host function that needs one VM's state (its random generator, the
game world of that session) is defined on that VM instead. A builder follows the naming rules of 3.1; defining a path
twice on one builder, or a path that conflicts with a namespace, is an `IllegalStateException` (a builder has no
redefinition: it states one configuration).

### 1.4 Threading

A VM is confined to one thread at a time; it does not check which thread calls it (the brief: not thread-safe). The
engine is thread-safe: `Engine.compile` and `Engine.compileSnippet` may run on any thread concurrently with each other
and with the VMs, against a `VmDefinitions` snapshot (section 7). The compiler is stateless apart from each
compilation's own objects, so concurrent compilations do not interact; the engine's snippet cache is the one shared
mutable structure, and it synchronises.

## 2. Module variables

### 2.1 Language

A top-level `let` or `var` declares a **module variable** (LANGUAGE.md 5.1): its state lives in the VM and persists
between calls. M1's error for them (E0224) is retired. The rules:

- **Types.** As for locals: written (`i32`, `f32`, `bool`, `string`) or inferred from the initialiser, which is
  required and must produce a value.
- **Mutability.** A `var` can be assigned by any code of the module; a `let` only by its declaration. Assigning a `let`
  module variable is E0216 (`cannot assign to 'x' because it is a 'let' variable`).
- **Visibility.** Private to the module in M2: `export` before `let` or `var` stays a syntax error until M6, which adds
  exported variables (read-only to importers). Functions see every module variable; top-level code sees one only after
  its declaration (E0225, `'x' is used before its declaration`, now also for variables).
- **Scope.** Module variables, functions and constants share the module's top-level namespace: one name, one
  definition (E0214).
- **Initialisation.** The initialiser of a module runs once, on its first installation, interleaving top-level
  statements and variable initialisers in source order (LANGUAGE.md 2).

### 2.2 No read before initialisation

The visibility rule stops top-level code from naming a variable before its declaration, but a function called from
top-level code can still reach one:

```
fn total() -> i32 { return score * 2; }
print(total());   // 'score' is used before its initialiser runs (through 'total')
var score = 1;
```

The checker rejects this conservatively, as LANGUAGE.md 2 specifies: after binding, it computes for each function the
set of module variables it uses (reads or assigns), directly or through the functions it calls, over the module's call
graph (a depth-first search with memoisation; a cycle of mutually recursive functions shares one set). Then it walks
the top-level items in order, keeping the set of variables declared so far: a call in top-level code (a statement or
a variable's initialiser, including its own) to a function whose set contains a variable not yet declared is a new
error, `'score' is used before its initialiser runs (through the call of 'total')`, reported at the call, once per
call and variable. It is conservative: a call on a path that never runs still counts. M6 adds "takes it as a value"
when functions become values.

### 2.3 Storage: cells

Each module variable is stored in a **cell** owned by the VM (DESIGN.md 5.2): a small final class with one mutable
field of the variable's JVM type, `I32Cell`, `F32Cell`, `BoolCell` and `StringCell`, in the runtime support package.
They have `get()` and `set(...)` methods rather than public fields (the parent's Checkstyle rejects public mutable
fields); the JIT inlines them. This refines DESIGN.md 5.2, which planned one `ReferenceCell` for every reference type:
a `string` cell typed `String` needs no `checkcast` after each read, and keeps `Object` out of the descriptors of the
allowlist. M3 adds a `ReferenceCell` holding an `Object` for Java objects (whose reads need a `checkcast` to the
declared class anyway), and M5 and M6 use it for collections and function values. A cell starts with a neutral value
(`0`, `0.0`, `false`, `""`), which no script can observe (2.2 and the visibility rule).

The cell is the identity of a variable's storage in the VM. A module installed in two VMs has two sets of cells.

### 2.4 Generated code

A unit refers to VM objects through its **symbolic linkage list** (DESIGN.md 5.2), which M2 grows from one entry (the
VM services) to the kinds below; entries are numbered in order of first use, so the same source gives the same bytes:

| Linkage entry                         | Resolved at installation to                       | Used by                      |
|---------------------------------------|---------------------------------------------------|------------------------------|
| VM services                           | the VM's `VmServices`                             | `print`                      |
| random generator                      | the VM's `DeterministicRandom` (section 8)        | `random.*`                   |
| module variable `name: type`          | the installing module's new cell                  | reads and writes             |
| global variable `path: signature`     | the VM's cell for that global (3.2)               | reads and writes             |
| global function `path: signature`     | the call site of that host function (3.3)         | calls                        |

- **Read** of a variable: `ldc` of a dynamic constant (bootstrap `Linkage.entry`, the entry's index, the cell's class
  as the constant's type), then `invokevirtual I32Cell.get()I`. The resolved constant is a true constant to the JIT, so
  a read is a field load from a constant object, unboxed.
- **Write**: `ldc` of the cell, the value, `invokevirtual I32Cell.set(I)V`. Compound assignment lowers to read and write
  as for locals.
- **Initialisers.** Each module variable's initialiser compiles to a private static method `$init$name` that returns
  the value (DESIGN.md 5.13: M7's restore runs only the initialisers of new variables). The module initialiser calls it
  and stores the result in the cell, at the declaration's place in source order. `$init$...` methods are hidden from
  script stack traces like `$initialize`: a trap in an initialiser shows `<module initialiser>` (DESIGN.md 5.6).
- `ModuleSizeCheck` counts the new methods and the linkage constants in its estimates.

### 2.5 Installation

Installing a module (`Vm.load`, `Vm.install`) validates it (7.3), then:

1. creates its cells, resolves its linkage list, defines its class in a new unit class loader, and creates the call
   sites of its exported functions (5.1); this step runs no script or host code and changes no VM state, so if it
   fails (a JVM error such as a `StackOverflowError` when `vm.load` is called from a host function deep in a
   recursion), nothing needs undoing;
2. **reserves** its name: the module is now *installing*, and the name counts as taken for every later installation;
3. **registers** the module as a dependant of each definition it depends on (4.2), so that from this point an
   incompatible redefinition of one of them is rejected (4.1), exactly as for an installed module;
4. runs its initialiser through a host entry (5.3);
5. marks the module *installed*.

Steps 2 to 5 run under a `try`/`finally` that undoes the reservation and the registrations on **every** abnormal exit
from step 4, a trap or any other throwable, so the *installing* state never outlives the call (a `finally` catches
nothing, so it is within the parent's rule against catching broad exception types). A Java test makes step 1 fail and
the initialiser throw a non-trap error, and checks that the VM is as before.

The reservation and registration matter because the initialiser may call host functions, and a host function may
load modules or define globals (3.3): without them, a nested `load` of a module of the same name would pass the name
check, and a nested redefinition of a global the module uses would see no dependant and retire the cell the module
is linked to.

Installation is all or nothing (DESIGN.md 5.2): the module's functions become reachable (`vm.function`, `vm.call`)
only when the initialiser returns, and it is then *installed*. If the initialiser traps (or throws anything else), the
reservation and the registrations are undone, the loader and cells are dropped, and the same module can be loaded again; writes the
initialiser made to global variables, and effects of host functions it called, remain (no rollback: the brief's
default; transactional calls are M8). Installing a module of a name that is installed or installing is an
`IllegalStateException`; replacing a module is hot reload (M7). Java tests cover a nested load of the same name and a
nested incompatible redefinition from an initialiser.

## 3. The global scope

### 3.1 Definitions and names

The VM's **global scope** holds definitions made from Java: variables, constants and functions, each under a **path**
of one or more segments separated by `.` (`gold`, `character.current.MOD`, `dice.roll`). Each segment is an identifier
that is not a keyword (LANGUAGE.md 3.2); the first segment is not a predeclared name (`math.foo` cannot extend a
built-in namespace). Every proper prefix of a defined path is a **namespace**: a name that has members but no value.
A path cannot be both a definition and a namespace: defining `a.b` when `a` is a variable, or `a` when `a.b` is defined,
is an `IllegalStateException`. Namespaces exist only through their members; there is nothing to define or remove.

**Name lookup** (LANGUAGE.md 11): local scopes, then the module's own top-level names (functions, constants,
variables), then the global scope. Imports (M6) will come between the module and the global scope. A module's own
name hides a global of the same name silently, since globals may be added after the module was written. Predeclared
names cannot be defined anywhere, so their place in the order does not matter.

A namespace is resolved through member access: in `character.current.MOD`, `character` resolves to a global namespace,
`.current` to a namespace member, `.MOD` to a variable. A namespace used as a value is E0231 (`'character' is a
namespace, not a value`), an unknown member E0230 (`'character' has no member 'level'`; the message names
the namespace path). Namespaces are not values and cannot be passed or stored.

### 3.2 Variables

`vm.defineVariable(path, type, initialValue)` creates a global variable that scripts may read and assign;
`defineReadOnlyVariable` one that scripts may only read (the host can still set it), such as a value the game updates
every frame. Assigning a read-only global from script code is a new error (`cannot assign to 'character.current.MOD'
because it is read-only`). Global variables are stored in cells like module variables (2.3) and accessed by the same
code (2.4). An assignment's place may now be a path (`questFlags.villageFound = true;`), resolved like an expression;
the grammar's `place` (LANGUAGE.md 16) already allows it. Engines cannot define variables: variables are VM state.

### 3.3 Functions

`vm.defineFunction(path, implementation)` takes a `MethodHandle` whose type gives the function's script signature:
parameters among `int`, `float`, `boolean`, `String`, and a return type among those or `void`. Any other type is an
`IllegalArgumentException` (M3 adds declared classes and the `long`/`double` argument conversions). The overload
`defineFunction(path, functionalInterface, implementation)` takes an instance of a functional interface (one abstract
method, whose parameter and return types follow the same rule) and binds the method handle to it; it is the
convenient form for lambdas:

```java
public interface Roll { int roll(String dice); }
vm.defineFunction("roll", Roll.class, dice -> Dice.roll(vm.random(), dice));
```

Scripts call a host function like a script function, with exactly typed arguments; a function without a return type is
used as a statement. A host function is not a value (function values are M6).

**Call path.** Each host function definition has a VM-owned **call site** whose type is the script signature in JVM
types. A script call compiles to `invokedynamic` with the bootstrap `Linkage.callSite`, which returns the linkage
entry (the call site) itself; several call instructions may share it. The JIT inlines through a `MutableCallSite` as
through a constant until it is retargeted; engine-level functions use a `ConstantCallSite`. The call site's target is
the implementation adapted to the script semantics (section 9): exceptions become traps, a `null` string result traps.
Arguments and results are never boxed.

**Reentrancy.** A host function may call back into the VM: call script functions, evaluate snippets, read and write
globals, even load modules or define globals. Running code is never invalidated by a definition change: every unit
holds its own cells and call sites, which are typed objects, so the JVM's type safety holds however definitions change
around running code (section 4 says which changes are allowed). A host function that compiles (loading a module,
evaluating a new snippet) runs the compiler at the script's current stack depth; hosts should not do that deep in
script recursion (documented on `Vm`).

### 3.4 Constants

`vm.defineConstant(path, type, value)` (and its engine form) defines a compile-time constant: every use compiles to its
value, as a script `const` does, so it costs nothing at run time and may appear in `const` initialisers. Its value is
part of its signature (LANGUAGE.md 5.2). A `string` constant over 65535 bytes of modified UTF-8 (the class-file
constant limit) is an `IllegalArgumentException`. `f32` constants compare by their bits as `Float.floatToIntBits` gives
them (all NaNs are one value; `-0.0` differs from `0.0`), for signatures and for the folder.

### 3.5 Host access: `GlobalVariable`

`defineVariable` and `defineReadOnlyVariable` return, and `vm.variable(path)` looks up, a `GlobalVariable` handle that
reads and writes the cell directly, so a host that updates a value every frame pays no name lookup and no boxing:

```java
public final class GlobalVariable {
    public String name();
    public ScriptType type();
    public boolean isReadOnly();             // read-only to scripts; the host can always set it
    public int getInt();      public void setInt(int value);          // i32 only
    public float getFloat();  public void setFloat(float value);      // f32 only
    public boolean getBoolean(); public void setBoolean(boolean value); // bool only
    public Object get();      public void set(Object value);          // any type, boxed
}
```

A typed accessor of the wrong type, or `set` with a value of the wrong type, throws `IllegalStateException` or
`IllegalArgumentException` respectively. A handle whose definition was retired by an incompatible redefinition (4.1)
throws `IllegalStateException` on every use, so a host never writes to a cell no code reads any more.
`vm.variable(path)` throws `IllegalArgumentException` if the path is not defined, or names a namespace, a constant or a
function. Host reads and writes of module variables are not part of M2 (inspection is M9).

The accessors use Java's names (`getInt`, `setFloat`) because they are Java methods on Java types; `VmRandom` (8.3)
uses the script names (`nextI32`) because each of its methods is the script member of the same name, and a host dice
roller should read like the script it stands beside.

## 4. Redefinition

### 4.1 Rules

Every global definition has a **kind** (variable, constant, function) and a **signature**: for a variable, its type and
whether it is read-only; for a constant, its type and value; for a function, its parameter types and return type.
Defining a path that is already defined:

| Situation                                                    | Outcome                                                        |
|--------------------------------------------------------------|----------------------------------------------------------------|
| the existing definition is engine-level                      | `IllegalStateException`                                        |
| same kind and signature: a variable                          | the definition and its cell are kept; the value is set to the new initial value; handles stay valid |
| same kind and signature: a constant (same value)             | nothing changes                                                |
| same kind and signature: a function                          | its call site is retargeted to the new implementation; running and future calls of every unit use it from the next call |
| different kind or signature, and an installed or installing module (2.5) depends on it | `IllegalStateException` naming the modules; nothing changes |
| different kind or signature, no such module depends on it | the old definition is **retired** (its `GlobalVariable` handles fail, snippets that used it are invalidated, 6.4) and the new one takes the path |
| the path conflicts with a namespace (3.1)                    | `IllegalStateException`                                        |

The VM keeps its global definitions in **definition order**: a new path is added at the end, a compatible
redefinition keeps the definition's place, and a retiring redefinition removes the old definition and adds the new one
at the end. That order is the one snapshots, inspection (M9) and the save format (M7, DESIGN.md 5.13: "global bindings
in definition order") see; no hash order is ever visible.

So installed module code can never see a definition change type: the brief's "prefer rejecting incompatible
redefinition over anything that could break type safety". Snippets never block a redefinition; they are recompiled on
next use instead (6.4). A compatible redefinition never invalidates anything.

DESIGN.md 5.9 also planned replacing a definition "together with its dependants, which are then recompiled and
installed in the same step". Recompiling and replacing an installed module is hot reload, with its state to carry over;
M7 builds it on the same mechanism, and adds that option then. Until M7 a host that must change a signature used by
modules creates a new VM.

### 4.2 Dependencies

The checker records every global definition a compilation resolved, with the signature it saw: the unit's
**dependencies**, in the order the checker first resolved them, which is source order (so "the first changed
definition", 7.3, is well defined). Engine-level definitions are not recorded, since they cannot change. Installing a
module registers it, before its initialiser runs (2.5), as a dependant of each of its dependencies' current
definitions, which is what makes 4.1 reject an incompatible change.
Dependencies are only *positive* in M2 (a name resolved to a definition). DESIGN.md 5.1 also plans *negative* ones (a
name looked up in a scope and not found there, so that a later definition in that scope invalidates code that resolved
past it). M2 needs none: a name that resolves to a global was looked up first in the unit's local scopes and its own
module, which never change for the life of the compiled code, and a global never hides anything. M6, where imports and
modules publishing into the global scope make scopes change, adds them.

## 5. Host calls into scripts

### 5.1 Typed entry points

`vm.function(moduleName, functionName, functionalInterface)` returns an implementation of a host-chosen functional
interface whose method calls an exported function of an installed module:

```java
public interface Update { void update(float dt); }
Update update = vm.function("game", "update", Update.class);
update.update(0.016f);           // calls export fn update(dt: f32) in module 'game', unboxed
```

The interface's method must have exactly the function's parameter types (JVM types, 1.2), and its return type must be
the function's or `void` (the result is then discarded). Otherwise, or if the module is not installed or the function
is not exported, `IllegalArgumentException` with both signatures. JDK interfaces fit where their types do
(`IntBinaryOperator`, `BooleanSupplier`, `Runnable`); `f32` needs a host interface, since the JDK has no `float`
functional interfaces.

Each exported function of an installed module gets a VM-owned `MutableCallSite` at installation, targeting its method.
Host entry points call through it, never through the module class directly, so M7 can retarget it on reload and old
classes unload. The implementation is `MethodHandleProxies.asInterfaceInstance` over the call site's dynamic invoker
wrapped as a host entry (5.3). M1 measured such a proxy at the cost of any method-handle proxy (3.2 ns against 0.6 ns
for a direct Java call); section 14 measures the M2 path again. DESIGN.md 5.5 planned generated adapter classes
instead; they would need the host's interface to be a declared class of the engine (DESIGN.md 5.4), which M3
introduces, and the proxy's few nanoseconds do not justify them now. M9's performance pass revisits it with numbers.

`vm.call(moduleName, functionName, arguments...)` is the boxing convenience: arguments `Integer`, `Float`, `Boolean`,
`String`, matching the parameter types exactly; the result boxed, or `null` for a function without a return type.

### 5.2 What is callable

Only exported functions of installed modules: `export fn` makes a function an entry point (LANGUAGE.md 5.3). A module
being installed is not callable until its initialiser returns (2.5).

### 5.3 Host entries

Every way the host enters script code (a module initialiser, a typed entry point, `call`, a snippet) goes through one
**host entry** wrapper, which turns a `StackOverflowError` into the `call depth exceeded` trap (M1's fallback, DESIGN.md
5.6) and is where M8 will reset per-call bookkeeping (budgets, iteration counts). It is built from `MethodHandles`
combinators (`catchException`), so no Java code catches `Throwable`. A `ScriptTrap` passes through unchanged. Nested
entries (a host function calling back into the VM) are entries too; nothing is shared between them in M2.

## 6. Snippets

### 6.1 Language

A **snippet** is a piece of script text compiled against the VM's current definitions and evaluated, such as a dialogue
condition `roll("1d20") + character.current.MOD >= 12`. Its text is the **contents of a block**: statements, then an
optional trailing expression.

```
snippet = { statement } , [ expression ] ;
```

So a snippet can be a single expression (the common case), or a few statements for a console
(`gold += 100; print(gold)`). It is compiled in the **global scope**: it sees the global definitions (VM and engine),
the predeclared names (`print`, `math`, `random`), and its own locals. A `let`, `var` or `const` in a snippet declares a
local or a block constant of the snippet, never a module variable; `fn`, `return`, and `break` or `continue` outside a
loop are errors, as in any block. Every rule of the language applies unchanged (types, diagnostics, limits).

**Result type.** The host states the type it expects:

- `i32`, `f32`, `bool` or `string`: the snippet must end with a trailing expression of exactly that type, as a block
  used as a value. Otherwise it is an error: a new diagnostic, `the snippet must produce a value of type 'bool' but
  produces 'i32'` (or `... but produces no value`).
- `void` (`Runnable`): the snippet is a statement block; a trailing expression follows the rules of a block used as a
  statement (a call, block or `if`, its value discarded).
- No stated type (`vm.evaluate`): a trailing expression with a value gives the result, whatever its type; otherwise the
  snippet has no value.

Module-scope snippets (evaluated as if inside a chosen module, seeing its private names) are not part of M2: they need
access to another unit's module variables and private functions, which M6 builds for imports. The brief places
"snippet evaluation ... in a chosen module's scope" in M9's console path, which builds on M6. DESIGN.md 5.10 is
updated.

### 6.2 Compiled form

A snippet compiles to a unit of its own: one class `script.$snippet` with a public static method `$snippet` returning
the result's JVM type (`void` without a value), in its own unit class loader named `script:<snippet>`. The source name
is `<snippet>`; diagnostics carry lines and columns within the snippet text. Script stack frames of snippet code show
module `<snippet>` and function `<snippet>`, so a trap in a snippet names `<snippet>` as the module at fault (neither is
an identifier, so no module can have that name).

### 6.3 Host API

- `vm.snippet(text, functionalInterface)` returns an implementation of an interface whose one method takes no
  parameters and returns `int`, `float`, `boolean`, `String` or `void`; that return type is the snippet's expected type.
  The handle evaluates the snippet on each call, allocation-free for primitive results:

  ```java
  BooleanSupplier condition = vm.snippet("roll(\"1d20\") + character.current.MOD >= 12", BooleanSupplier.class);
  if (condition.getAsBoolean()) { ... }
  ```

- `vm.evaluate(text)` compiles (or finds in the cache) and runs a snippet with no stated type, returning its value
  boxed, or `null` without a value: the convenient form for a console or a one-off condition.
- `engine.compileSnippet(text, resultType, definitions)` compiles a snippet on any thread (section 7), and
  `engine.compileSnippet(text, definitions)` one with no stated type. Both also store the result in the engine's cache
  (6.5). `vm.snippet(compiledSnippet, functionalInterface)` installs it on the VM's thread, under the same validation
  as a module (`DefinitionsChangedException` if a dependency changed), enters it in the VM's cache, and returns a handle
  as above; the interface's return type must be the compiled snippet's result type (a snippet with no stated type
  cannot be given a typed handle). The two methods differ in what they take because they do different things: a
  compilation needs only the result type, a handle needs the interface to implement.

Compile errors are a `CompilationException` from the method that compiles; traps are thrown from the handle's method
(or from `evaluate`) as from any host entry.

### 6.4 Handles and invalidation

A snippet handle stays usable for the life of the VM, whatever happens to the definitions it uses. It is a proxy over a
**snippet slot**: a `MutableCallSite` whose target is the installed snippet's method guarded by the VM's
**redefinition switch point**. The VM holds one `SwitchPoint`; every incompatible redefinition (one that retires a
definition, 4.1) invalidates it and replaces it with a new one. Compatible redefinitions and new definitions do not.

- While the switch point is valid, a call goes straight to the snippet's method: the guard costs nothing in compiled
  code (the JIT treats a valid `SwitchPoint` as a constant and deoptimises when it is invalidated).
- After an invalidation, the next call takes the fallback path, which **relinks** the slot: if none of the definitions
  the installed snippet linked against was retired, it guards the same method with the new switch point; otherwise it
  gets a current version of the snippet (from the VM cache, the engine cache, or by compiling the text again, 6.5),
  retargets the slot, and calls it. If the text no longer compiles (a global it used is gone or changed type), the
  call throws the `CompilationException`, and the next call tries again.

So **a call of a handle may compile**, after a definition the snippet used was retired. The `vm.snippet` Javadoc says
so, with the advice of 3.3 for hosts that call handles from host functions deep in script recursion: precompile with
`engine.compileSnippet` after changing definitions, so the relink finds the bytes in the engine cache and only
installs. The warm-up (10.2) runs the relink path once (a handle invalidated and called again), so relinking itself
first initialises no class deep in a recursion; compiling there remains the host's choice.

Validity is decided by **definition identity**, not by signature: an installed snippet is valid only if each definition
it linked against is still the current one. A variable redefined from `i32` to `f32` and back to `i32` has a new cell,
and a snippet linked to the first cell must not keep using it. (The engine-level byte cache, which stores no linked
objects, is validated by signature instead, 6.5.)

A SwitchPoint was rejected for transactions (DESIGN.md 5.6) because a transaction would invalidate it at every use.
Incompatible redefinitions are rare events (a host changing a global's type), so deoptimising snippet code then costs
nothing that matters, and the common path pays nothing.

### 6.5 Caches

Two caches, both keyed by the snippet's **text and expected type** (no stated type is a key of its own):

- **Engine: compiled snippets.** Class bytes, linkage list, dependencies (with signatures) and warnings, shared by every
  VM of the engine and by `compileSnippet`. A lookup for a VM returns an entry whose dependency signatures all equal
  that VM's current ones; a key keeps at most four such variants (different VMs may give a name different types), the
  oldest replaced first. Least-recently-used eviction beyond `snippetCacheCapacity` keys. Thread-safe.
- **VM: installed snippets.** Per VM, keyed the same way: the installed unit (its loader, method handle and the
  definitions it linked against). Validated by identity (6.4) on lookup. Least-recently-used eviction beyond
  `snippetCacheCapacity` entries.

`vm.snippet(text, ...)` and `vm.evaluate(text)` look in the VM cache, then the engine cache (installing the bytes), and
compile only when both miss. A compiled snippet that fails to compile is not cached: its errors are reported each time.

### 6.6 Unloading

Each installed snippet has its own unit loader, reachable only from the VM cache entry and the slots of handles that
target it. When the VM cache evicts it and no handle targets it (handles relink away from invalidated snippets, 6.4),
the loader, its class and its linkage table become unreachable and are collected. So evaluating thousands of distinct
one-off conditions keeps at most `snippetCacheCapacity` snippet classes alive, plus those the host still holds handles
to. A test checks it with weak references to the loaders (section 13).

## 7. Background compilation and installation

### 7.1 Snapshots

`vm.definitions()` returns a `VmDefinitions`: an immutable snapshot of the global definitions (VM and engine), in
definition order (4.1), and the engine it belongs to. It is what the compiler needs to resolve and type global names,
and nothing more (installed modules are not visible to other units in M2; M6's imports add their interfaces).

The VM separates what a compilation reads from what only its own thread touches. Its **definition table** maps each
path to an immutable **definition record**: kind, signature (with a constant's value) and an identity token (a plain
object, new for each definition, which snippet validation compares, 6.4). The mutable per-definition state (the cell,
the call site and its current implementation, the dependants, the `GlobalVariable` handles) lives in a separate map
used only on the VM's thread. The definition table is an insertion-ordered map (`LinkedHashMap`) that the VM copies on
the first change after a snapshot was taken (copy-on-write); a snapshot is a reference to the current table. So a
snapshot is taken on the VM's thread in constant time, holds only immutable records (safe to hand to another thread:
its fields are final and its map is never modified), and pins no cell or host implementation however long it is
kept.

Only `vm.definitions()` takes a snapshot. `vm.load` and the snippet methods of `Vm` compile on the VM's thread,
synchronously, against the live definitions: no definition can change during a compilation, since the compiler calls
no host code. So a start-up that alternates defining globals and loading modules copies nothing. A copy happens only
when the host takes a snapshot and then changes a definition, once per snapshot, and costs time proportional to the
number of definitions: hosts that compile in the background typically take one snapshot per batch of compilations.

### 7.2 Compiling off the VM's thread

`engine.compile(source, definitions)` parses, checks and generates code for a module against the snapshot, on any
thread (a snapshot of another engine's VM is an `IllegalArgumentException`, since its engine-level definitions, which
are not recorded as dependencies, would be folded or linked into code meant for this engine; the same for
`compileSnippet`), and returns a `CompiledModule` (or throws `CompilationException`). It records the dependencies it resolved
(4.2). The module name comes from the source name, as for `load`. A `CompiledModule` holds no VM state and can be
installed into any VM of its engine whose definitions still match. `engine.compileSnippet` does the same for a snippet,
and also stores the result in the engine's cache. `vm.load(source)` compiles against the live definitions and
installs, with the same result as `install(engine.compile(source, definitions()))`.

### 7.3 Installing on the VM's thread

`vm.install(compiledModule)` validates before changing anything:

1. the module was compiled by this VM's engine (`IllegalArgumentException` otherwise);
2. no module of its name is installed or installing (2.5; `IllegalStateException`);
3. every dependency's path has a current definition with the same signature: otherwise
   `DefinitionsChangedException` (a subclass of `IllegalStateException`), whose message and `definitionName()` name the
   first changed definition (`global 'gold' changed from 'i32' to 'f32' since the module was compiled`), so that the
   host compiles again against a new snapshot.

Then it installs as in 2.5. Definitions added since the snapshot do not matter: no dependency is negative (4.2).
Snippets compiled off-thread are validated the same way when installed (6.3).

## 8. The random generator

### 8.1 Language

The predeclared namespace `random` (reserved since M1) gives scripts the VM's generator (LANGUAGE.md 14.5):

| Member                    | Result | Meaning                                                                       |
|---------------------------|--------|-------------------------------------------------------------------------------|
| `random.nextI32(bound)`   | `i32`  | uniform in `0..bound` (exclusive); traps with `invalid argument` if `bound <= 0` |
| `random.nextF32()`        | `f32`  | uniform in `[0, 1)`, a multiple of 2⁻²⁴                                       |
| `random.range(min, max)`  | `i32`  | uniform in `min..=max` (inclusive, the natural form for dice: `random.range(1, 6)`); traps if `min > max` |
| `random.range(min, max)`  | `f32`  | `min(min + (max - min) * nextF32(), max)` in `f32` arithmetic, so in `[min, max]`; traps unless `min <= max` and `max - min` is finite |

The `i32` and `f32` forms of `range` are chosen by the argument types, as for `math` (E0238 if they match neither).
`random` and its members are not values. Scripts cannot seed the generator: seeding is the host's (8.3).

### 8.2 Algorithm

A specified algorithm implemented in the runtime library, so that every machine and every Java release produces the
same sequence, and its state can be saved (M7). `java.util.Random` and the `java.util.random` algorithms are not used:
their bounded methods are not specified to stay the same across releases, and their state cannot be read or restored.
The generator is **PCG32** (PCG-XSH-RR with 64-bit state), small, fast, statistically good and fully specified:

- state: a 64-bit integer; increment `INC = 1442695040888963407` (PCG's default stream);
- **next**: `old = state; state = old * 6364136223846793005 + INC` (mod 2⁶⁴); the output is
  `rotateRight((int) (((old >>> 18) ^ old) >>> 27), (int) (old >>> 59))`;
- **seed(s)**: `state = 0; next(); state += s; next();` (the reference `pcg32_srandom_r` with `INC`'s stream);
- **bounded(b)** for an unsigned bound `b` in `1..2³²−1` (Lemire's method): `m = unsigned(next()) * b` (64-bit);
  if `low32(m) < b`, let `t = (2³² − b) mod b` and, while `low32(m) < t`, draw again; the result is `high32(m)`;
- `nextI32(bound) = bounded(bound)`; `nextF32() = (next() >>> 8) * 2⁻²⁴`;
  `range(min, max)` for `i32` = `next()` when the range covers all 2³² values, else `min + bounded(max − min + 1)`.

A new VM is seeded with `0`. Each draw consumes a deterministic number of outputs, so the sequence of results is a
function of the seed and the calls. A test pins the first outputs for several seeds against the reference algorithm
and pins the results of each method in a golden table.

### 8.3 Host API

`vm.random()` returns the VM's `VmRandom`, the same generator scripts use, so a host function such as a dice roller
draws from the same deterministic sequence:

```java
public final class VmRandom {
    public void seed(long seed);
    public int nextI32(int bound);               // IllegalArgumentException if bound <= 0
    public float nextF32();
    public int rangeI32(int min, int max);       // IllegalArgumentException if min > max
    public float rangeF32(float min, float max); // IllegalArgumentException unless min <= max and max - min is finite
}
```

The generator object (`DeterministicRandom`, in the support package) is a linkage entry of the units that use `random`
(2.4); `VmRandom` is the public face over the same object. Its state is part of the saved VM in M7, which adds the
accessors it needs.

## 9. Traps from host functions

M3 defines the trap model of Java calls; host functions are Java calls that M2 already has, so they follow it now,
built with method-handle combinators instead of the exception tables M3 emits for declared methods (DESIGN.md 5.6):

- An exception (`java.lang.Exception`) thrown by a host function becomes a trap of the new kind `JAVA_EXCEPTION`
  (`java exception`), whose cause is the exception. A `ScriptTrap` (a nested entry that trapped) passes through
  unchanged. JVM errors are not caught, except `StackOverflowError` at the host entry (5.3).
- A host function declared to return `String` that returns `null` traps with the new kind `JAVA_RETURNED_NULL`
  (`java returned null`), right after the call, so no `null` reaches script code.
- `random` with an invalid argument traps with the new kind `INVALID_ARGUMENT` (`invalid argument`).

These traps are created in the handler, while the script frames that called the host function are still on the stack,
and take **their own** stack trace, so the innermost script frame is the calling line and the module at fault is the
caller's. The exception's own stack trace is not used: it can be empty (HotSpot throws preallocated exceptions without
a trace in hot code, `OmitStackTraceInFastThrow`; exceptions can disable their trace) or belong elsewhere (an
exception created on another thread and rethrown). This is what DESIGN.md 5.6 plans for M3's Java calls, so both
milestones produce the same traps. Only `call depth exceeded` keeps M1's rule of taking its cause's trace, because it
is created at the host entry after the stack has unwound. LANGUAGE.md 15 lists these kinds under M2.

## 10. Runtime support and the sandbox

### 10.1 Allowlist additions (DESIGN.md 5.4)

| Entry                                                                 | Why                                  |
|-----------------------------------------------------------------------|--------------------------------------|
| types `I32Cell`, `F32Cell`, `BoolCell`, `StringCell`, `DeterministicRandom` (support package) | module and global variables, `random` |
| members `I32Cell.get()I`, `I32Cell.set(I)V`, and the same for the other cells | variable reads and writes     |
| members `DeterministicRandom.nextI32(I)I`, `nextF32()F`, `rangeI32(II)I`, `rangeF32(FF)F` | `random`          |
| member `Linkage.callSite(Lookup, String, MethodType, int)CallSite` (bootstrap only) | host function calls    |
| types `MethodType`, `CallSite` in bootstrap method descriptors only (already planned) | the `invokedynamic` bootstrap |

The cells and the generator live in `be.imgn.script.internal.runtime.support`, which unit loaders see and the module
exports only to them (DESIGN.md 5.3). `SandboxAudit` and its tests cover each addition.

### 10.2 Warm-up

M1's rule holds: no class may first be initialised deep in a script's recursion (milestone 1 design 4). The warm-up
(`RuntimeWarmUp`) is extended to call every new support method on every path (each cell's `get` and `set`, every
`DeterministicRandom` method including its trapping and redrawing paths), to create one trap of each new kind, and to
run a warm-up module that also reads and writes a module variable and a global, calls a host function (including one
that throws and one that returns `null`, and one through a retargeted `MutableCallSite`), uses `random`, and evaluates a
snippet through a handle, then invalidates the switch point and calls the handle again, so that
`Linkage.callSite`, the call-site adapters, the switch-point guard and the relink path are linked at a normal depth.

**Call shapes.** The warm-up cannot cover every host function: the first execution of an `invokedynamic` whose call
site has a method type of a new **shape** (its erased form, `(ILjava/lang/Object;)I` say) makes the JDK spin and
initialise hidden `LambdaForm` classes, at the depth where the instruction first runs, even when other shapes were
linked before (the design review measured it on JDK 25; pre-invoking the call site's dynamic invoker from Java leaves
one class still spun at link time). So the VM **pre-links each shape** when a host function of that shape is defined
(VM or engine level), at the host's depth: it runs a tiny generated **linker unit**, one class per shape, whose single
method executes an `invokedynamic` of that shape against a throwaway `MutableCallSite` of the same type, through the
same `Linkage.callSite` bootstrap and the same adapters (exception and `null` handling) as a real host function. The
JDK caches the `LambdaForm`s by erased shape, so script code later linking that shape spins nothing. A process-wide
set records the shapes linked, so each shape is linked once per process; there are as many shapes as distinct erased
host-function signatures, a small number. The linker unit is ordinary generated code: it is verified and audited like
any unit in tests.

`WarmUpCoverageTest`'s child JVM runs all these paths after the warm-up, including a host function of a shape the
warm-up does not use, defined (and so pre-linked) before the script that calls it runs, and checks that no class is
initialised while script code runs. Spinning a proxy class for a host's interface (5.1, 6.3) happens when the host asks
for a handle, at the host's depth.

## 11. Diagnostics

### 11.1 New and retired codes

The plan fixes the codes and messages; DIAGNOSTICS.md lists them. New errors: a module variable used before its
initialiser runs through a call (2.2); assignment to a read-only global (3.2); a snippet that does not produce the
expected type, or no value (6.1). E0216 covers `let` module variables; E0225 covers module variables; E0230 and E0231
cover namespaces (3.1). E0224 (module variables not supported yet) is retired (DIAGNOSTICS.md "Retired codes").

### 11.2 Order and warnings

`CompilationException.diagnostics()`, `CompiledModule.warnings()` and `CompiledSnippet.warnings()` list diagnostics in
**source order** (by start offset, then by the order they were reported), so a host shows them as an editor would;
M1 left them in stage order. Warnings never fail a compilation and now reach the host through `CompiledModule` and
`CompiledSnippet` (M1 review, S1).

## 12. The script test suite

### 12.1 Setup directives

M0 reserved `// setup:` for fixtures. M2 defines these, executed in file order, before the module or snippet section
that follows them:

| Directive                                        | Effect                                                     |
|--------------------------------------------------|------------------------------------------------------------|
| `// setup: variable PATH: TYPE = VALUE`          | `vm.defineVariable`                                        |
| `// setup: readonly PATH: TYPE = VALUE`          | `vm.defineReadOnlyVariable`                                |
| `// setup: constant PATH: TYPE = VALUE`          | `vm.defineConstant`                                        |
| `// setup: function FIXTURE [as PATH]`           | `vm.defineFunction` with one of the standard test engine's fixture functions, under its name or `PATH` |
| `// setup: seed N`                               | `vm.random().seed(N)`                                      |

`TYPE` is `i32`, `f32`, `bool` or `string`; `VALUE` is a literal written as in a script (with the string escapes). The
fixture functions are a fixed set in the standard test engine, each a one-liner: `add(i32, i32) -> i32`,
`half(f32) -> f32`, `isEven(i32) -> bool`, `greet(string) -> string`, `log(string)` (prints `log: ` and its argument),
`rollDie(i32) -> i32` (draws from the VM's generator), `fail()` (throws an `IllegalStateException`), and
`nullString() -> string` (returns `null`). A setup step the VM rejects fails the test (rejections are tested in Java,
13).

### 12.2 Snippet sections

`// snippet: TYPE`, alone on its line, starts a **snippet section**, like `// module:` starts a module section. `TYPE`
is `i32`, `f32`, `bool`, `string`, `void`, or `any` (no stated type). The runner evaluates the section's text as a
snippet of that type in the VM, after the sections before it, and prints the result's text form as one output line
(nothing for no value), so `// expect:` lines check results. Its diagnostics and traps are compared like a module's,
at file lines (the runner gives the snippet's text the file's name and pads it with blank lines, through the internal
compiler entry, as it does for modules). The internal entry compiles every section afresh, bypassing both caches (6.5),
whose keys hold the text only: the padded text and the file name would make every section a key of its own, so a
section cannot show a cache hit. A redefinition between two sections still shows what a snippet means after it:

```
// setup: constant bonus: i32 = 1
// snippet: i32
bonus + 1 // expect: 2
// setup: constant bonus: i32 = 5
// snippet: i32
bonus + 1 // expect: 6
```

### 12.3 New script directories

`globals/` (variables, read-only, namespaces, constants, lookup order and shadowing), `hostfunctions/`,
`modulevariables/`, `snippets/`, `random/`, plus additions to `traps/` (the three new kinds), `diagnostics/` and
`names/`. Every new diagnostic and trap kind has a script (the coverage test enforces it). The README is updated and its
note on top-level variables removed.

## 13. Java tests

- **Engine and VM API:** every row of the redefinition table (4.1), including handles failing after retirement and
  engine-level definitions refusing redefinition; name validation (keywords, predeclared first segments, namespace
  conflicts); type tokens and values checked; `function` signature matching (exact, `void` discarding, mismatches named
  in the message); `call` boxing; warnings and sorted diagnostics; a trap in an initialiser leaves no trace and the
  module can be loaded again.
- **Background compilation:** modules compiled concurrently on several threads produce the same bytes as on one
  thread; a module compiled against a snapshot installs after unrelated definitions were added, and fails with
  `DefinitionsChangedException` naming the definition after a dependency changed; a `CompiledModule` installs into a
  second VM of the same engine and is rejected by another engine's VM; `compile` and `compileSnippet` reject a snapshot
  of another engine's VM.
- **Snippets:** typed handles for each result type; relinking after an incompatible redefinition (recompiled), after an
  unrelated one (same method kept), and when the text no longer compiles (the call throws, a later call succeeds once
  the definition is back); the engine cache shared between two VMs (one compilation) and its variants per signature;
  LRU eviction in both caches.
- **Unloading:** a snippet's loader is collected after eviction and after relinking (weak reference, bounded wait with
  `System.gc()`); after thousands of distinct `evaluate` calls with a small capacity, the number of live snippet
  loaders stays bounded; dropping a VM unloads its modules (M0's test, extended to snippets).
- **Random:** reference outputs for several seeds; golden results of each method; the rejection path of `bounded`;
  `VmRandom` and script calls interleave on one sequence.
- **Code:** generated classes verify and pass the sandbox audit (cells, `Linkage.callSite`, random); module variable
  reads compile to `ldc` + `invokevirtual` with no allocation; per-variable initialiser methods exist.
- **Module setup:** `IsolatedLayerTest` loads and runs a module that uses globals, a host function, `random` and a
  snippet with `be.imgn.script` in its own layer, so missing exports or reads of the new paths fail; the host interfaces
  of `vm.function`, `vm.snippet` and `defineFunction` are in a named module of the test layer that exports their
  package, and an interface in a package it does not export is rejected with the documented message (1.2).
  Snippet caching and invalidation are tested here, not in script files (12.2).

## 14. Examples and benchmarks

**Examples.** The `script-examples` module (DESIGN.md 1.4) is added, never published, with a minimal Java host and a
**dialogue** example: a tree of dialogue lines, each with a condition snippet such as
`roll("1d20") + character.current.MOD >= 12`, evaluated against a VM in which the host defined `roll` (drawing from the
VM's generator), read-only globals for the current character, and a quest module with module variables and an exported
function the host calls. A test runs it with a fixed seed and checks its output, so the example cannot rot. The other
examples of the brief come with their features (entities and events from M5 and M6, save and resume in M7).

**Benchmarks** (recorded in `benchmarks.md`, time and allocation, as in M1):

- **Snippets, cold:** the first evaluation of a new snippet text in a warmed-up VM (parse, check, generate, define the
  class, run once), and the same in a fresh JVM (single-shot), which is the brief's "cold snippet" measurement; the
  numbers are recorded, and M9 decides whether a direct evaluator is needed (DESIGN.md 5.10).
- **Snippets, cached:** a call through a snippet handle, and `vm.evaluate` of a cached text.
- **State access:** a hot loop that reads and writes a module variable, and one that uses a global variable, against the
  same loop on locals and the same code in Java with a field.
- **Host functions:** a script calling a host function in a loop, against Java calling the same method.
- **Host entry:** `CallOverheadBenchmark` moves to the public `vm.function` (the internal lookup it used is removed).

## 15. Alternatives considered

- **Get and set by name instead of `GlobalVariable` handles:** a name lookup and boxing per access, every frame for
  host-maintained values. The handle is one small class.
- **A persistent hash map for snapshots:** constant-time snapshots and changes, but a sizeable data structure.
  Copy-on-write after a snapshot gives constant-time snapshots; a change copies the map at most once per snapshot, in
  time proportional to the number of definitions, and the VM's own compilations take no snapshot (7.1).
- **Checking a definitions counter on every snippet call** instead of a `SwitchPoint`: a load and a compare per call,
  where the switch point costs nothing until it is invalidated.
- **Dependants lists on definitions for snippets** (like modules): every one-off snippet would register on the
  definitions it uses and would need weak references to be collectable. The switch point plus identity validation needs
  no registration.
- **Snippets as single expressions:** the dialogue case needs only that, but a console needs statements, and the block
  grammar costs nothing extra; an expression is a block with only a trailing expression.
- **An engine-level cache of compiled modules** (DESIGN.md 5.1): unnecessary, since a `CompiledModule` is itself
  VM-independent and the host can install it into several VMs.
- **Forbidding definition changes while script code runs:** not needed for type safety (3.3), and it would forbid
  useful host functions (a mod loader).
- **Generated entry adapters:** deferred (5.1).
- **xoshiro128\*\* or SplitMix64** for the generator: as good; PCG32 is the smallest specified generator with 32-bit
  outputs whose state is one `long`.

## 16. Interaction with later milestones

- **M3** adds `ScriptType` tokens for declared Java classes, host functions and globals of those types, `long`/`double`
  argument conversions, and the generated exception tables for declared methods, which must produce the same traps as
  section 9. Host interfaces for `vm.function` may then be declared classes, which allows generated adapters (5.1).
- **M4** adds struct-typed globals and module variables (several cells, or one cell per scalar), struct parameters of
  host functions (records), and `ScriptType` factories for structs and sum types (1.2).
- **M5** adds collection-typed variables (reference cells holding runtime collections).
- **M6** adds imports and exported module variables (another unit's cells as linkage entries), `export global`
  (modules publishing definitions, owned by the module: replacing them needs host permission), negative dependencies
  (4.2), the collision between an imported module name and a global namespace, and function values; module-scope
  snippets can then follow in M9.
- **M7** retargets exported-function call sites and replaces module classes on reload, adds replacing a definition
  together with its dependants (4.1), runs only new variables' `$init$` methods, and saves cells, the generator's state,
  and the global definitions (not host function implementations, which the host defines again).
- **M8** resets per-call bookkeeping in the host entry (5.3) and charges limits there.
- **M9** adds inspection (module variables included), the console in a module's scope, watched cells (DESIGN.md 5.2),
  and decides on a cold-snippet evaluator from section 14's numbers.

## 17. Changes to LANGUAGE.md and DESIGN.md

- **LANGUAGE.md:** 2 and 5.1 (module variables, the initialisation check, E0224 retired); 7 (assignment places may be
  global paths; read-only globals); 11 (the global scope of M2: host definitions, namespaces, lookup order); a new
  section on snippets (6.1); 14.5 (the `random` members and algorithm, 8); 15 (the three trap kinds under M2); 16 and
  16.1 (top-level `let`/`var`, dotted places, the snippet rule).
- **DESIGN.md:** 1.4 (the examples module exists); 2 (the API table); 3.6 (warnings and source order); 5.1 (engine and
  VM contents; the snippet cache only, 6.5); 5.2 (linkage kinds, cells with methods); 5.4 (allowlist rows: the M2 additions of 10.1, and the `Object.<init>()V` row for generated adapter classes moves to the milestone that first generates adapters, M3 or later, 5.1); 5.5 (call
  sites, proxies); 5.6 (host function traps); 5.9 (redefinition as in section 4; replacing with dependants in M7);
  5.10 (snippets as in section 6; module scope later); 5.11 (snapshots and installation as in section 7); 5.14 (PCG32).
