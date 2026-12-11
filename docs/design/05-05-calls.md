### 5.5 Calls *(M1, M2, M3, M4, M5, M6)*

- Within a module: `invokestatic` of the module class's own methods (direct, inlinable).
- Across modules (M6): `invokedynamic` linked to a `MutableCallSite` owned by the VM for that function, like the call
  sites of exported functions below. Hot reload retargets the call site; until then the JIT inlines through it as a
  constant.
- Calls of function values (M6): see 5.12.
- Calls of declared Java methods and constructors (M3): the JVM instruction Java code would use (`invokevirtual`,
  `invokeinterface`, `invokestatic`, `new` and `invokespecial`), on the member of the declaring declared class
  (3.5), so the JIT inlines Java code into scripts as into Java; no reflection, method handle or boxing.

**Host functions (M2).** Each host function has a call site whose type is its script signature in JVM types: a
`MutableCallSite` owned by the VM for a function the VM defines, a `ConstantCallSite` owned by the engine and shared by
its VMs for one the engine defines. A script call compiles to an `invokedynamic` of that type, named after the
function's path, whose bootstrap `Linkage.callSite` returns the linkage entry, the call site itself; several call
instructions of a unit share it. The JIT inlines through a `MutableCallSite` as through a constant until it is
retargeted, and through a `ConstantCallSite` always. A redefinition with the same signature retargets the VM's call site
(`setTarget`), so running and future calls of every unit use the new implementation from their next call. The call
site's target is the implementation adapted to the script semantics by `HostCallAdapter`: an exception becomes a trap
(5.6) through `MethodHandles.catchException`, and a `null` returned for a `String`, a declared class (M3) or a record
(M4) traps through a check folded over the result (`filterReturnValue` of `foldArguments(identity, check)`, which adds
no downcast, so its forms depend only on the erased shape). Arguments and results are never boxed. The implementation is
a `MethodHandle`, or an instance of a host functional interface (section 2) whose method's handle, from
`MethodHandles.publicLookup()`, is bound to the instance.

**Shape pre-linking.** The first execution of an `invokedynamic` whose call site has a method type of a new erased
**shape** (`(ILjava/lang/Object;)I`, say) makes the JDK spin and initialise hidden `LambdaForm` classes at the depth
where it runs, which a script may reach deep in a recursion (5.6). So when a host function is defined, on a VM or an
engine builder, at the host's depth, `HostCallShapes` links its shape once per process: it generates a tiny **linker
unit**, `script.$linker`, whose two methods execute `invokedynamic` instructions of that shape through the same
bootstrap and the same adapters as a script call, one method against `MutableCallSite`s and one against
`ConstantCallSite`s (HotSpot links the two kinds with different forms), each with one target that returns normally and
one that throws. The JDK caches the forms by shape, so script code that links the shape later spins nothing. A
process-wide set records the shapes linked; there are as many as distinct erased host-function signatures, a small
number. The linker is verified and audited like any unit in tests. A shape whose types include declared classes (M3) is
linked by its erased form, with `Object` in their place, so the linker never names a host class and needs no engine
loader; `WarmUpCoverageTest` checks that a host function of a declared class, first called deep in a recursion after
one of the same erased shape was defined, initialises no class.

**Calls from the host into scripts (M2).** Only the exported functions of installed modules can be called. At
installation each exported function gets a VM-owned `MutableCallSite` targeting its method, which M7 retargets on
reload, so the host never names a module class and old classes can unload. `vm.function(module, function,
FunctionalInterface.class)` returns an implementation of a host functional interface whose method calls the function
with primitives unboxed: `MethodHandleProxies.asInterfaceInstance` over the call site's dynamic invoker wrapped as a
host entry (5.6), with its result dropped if the interface's method returns `void`; otherwise the interface's method
type must equal the function's. `vm.call(module, function, arguments...)` is the boxing convenience: it binds the
arguments to the invoker, adapted with `asSpreader` and `asType`, and calls it through a `Supplier` proxy built per
call; repeated calls should use `vm.function`. A call through a proxy costs about 3.1 ns, against 0.6 ns for a direct
Java call (milestone 2 benchmarks). The first call of a proxy of a new method type may spin `LambdaForm`s at its
depth; the `Vm.function` Javadoc tells hosts not to create or first call one deep in a script's recursion.

*(M3)* Nullness is not in a JVM type, so the compiler returns each exported function's parameter names and script
types (`CompilationResult.exportedFunctions()`), and the VM keeps them with its call site. `vm.call` checks each
boxed argument against its type (section 2), and the entry point of `vm.function` filters each `string` or class
parameter of a non-null type with a null check (`filterArguments`), which throws a `NullPointerException` naming the
argument, the function and the module before script code runs; the JVM already guarantees the class of a non-null
argument, since the proxy's method takes the declared class.


*(M4)* Calls pass compound values as their scalars and return them through the return registers (4.1): a call within
the module is still one `invokestatic`, followed by the reads of its registers. Java methods and host functions take
and return structs as records, built and taken apart by generated code around the call (5.16); a host function's
call-site type names its record classes, its shape is pre-linked erased with records as `Object`, and its signature,
on an engine builder, is computed at `build()` against the engine's struct records. An exported function whose
compound types are all structs with a primary record is called from the host through its bridge `f$host`, which its
call site targets instead of `f`, so `vm.function` and `vm.call` bind to it as above: the interface's method type
must equal the bridge's, with the primary records in place of the structs, and an interface method naming another
record is rejected with `IllegalArgumentException` naming the parameter and the primary record; a `null` record
argument is rejected with a `NullPointerException` naming it, and `vm.call` requires each record argument to be an
instance of the primary record. An exported function with any other compound type has no host call site, and
`vm.function` and `vm.call` throw `IllegalArgumentException` naming the function and the type. M6's cross-module call
sites will target the scalarised `f` itself, never a wrapper (4.1).

*(M5)* A collection argument is one storage reference, passed as any reference scalar. The callee's parameters and
`self` are uncounted: the caller covers them for the whole call (4.3), with a counted local, an owned hidden local
released after the call's register reads, or a protection of an argument read from a place the callee could change (a
`var` local that a later argument changes, or a module variable, global, host array or alias when a later
argument has an effect or the call runs script code, as every call of a function, method or operator does). A
protection counts, so that a change through that place during the call copies first and the parameter keeps its value;
on a pinned collection it lends, so that such a change traps. Calls into the host never take a collection: a host
function's signature has no collection type, since no `ScriptType` names one, and an exported function whose signature
holds a collection, directly or in a struct, has no host call site: `vm.function` and `vm.call` throw
`IllegalArgumentException` naming the function and the type (`function 'count' cannot be called from the host: its
type 'List<i32>' cannot cross to the host`).

Generated adapter classes, one per (interface, function type) in their own unit loader, would save the proxy's few
nanoseconds; they need the host's interface to be a declared class of the engine (5.4), and M9's
performance pass decides on them with numbers. A function value passed to a Java functional interface (M6) would use
the same kind of adapter.
