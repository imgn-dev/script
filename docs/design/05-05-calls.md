### 5.5 Calls *(M1, M2, M3, M4, M5, M6, M9)*

- Within a module: `invokestatic` of the module class's own methods (direct, inlinable).
- Across modules (M6): an `invokedynamic` named `$script$<module>$<method>`, through the bootstrap `Linkage.callSite`,
  of the exporting module's **script call site** for that function, method or operator: a `MutableCallSite` owned by the
  VM, one per exported method per installation, of the scalarised type (4.1), whose target is the method itself, never
  wrapped, so that the return-register rule holds. It is a second call site beside the host's below, which takes
  records. A reload retargets it (5.13.10); between reloads the JIT inlines through it as through a constant, so a
  cross-module call costs what a call of a VM's host function does. A function a module published is called through a VM
  call site of its path whose target is the owner's script call site (5.8), so a replacement retargets it.
- Calls through function values (M6): `FunctionValue.target()`, then `MethodHandle.invokeExact` with the descriptor
  `(FunctionValue, P...)R`, scalarised, so primitives are never boxed (5.12). HotSpot does not inline a handle that is
  not a constant, so such a call costs a few nanoseconds more than a direct one; a named function called by its name
  stays a direct call. *(M9)* The performance pass left these calls as they are (milestone 9 design 9): an inline
  cache on the slot at each value-call site would be new emitter and linkage machinery that must survive slot
  retirement, reloads and relinking deep in a recursion, while lambdas passed to built-ins are already inlined. A
  slot's target is never wrapped by code that runs after the target returns: it is the method itself, `dropArguments`
  of it, or a call site's dynamic invoker.
- Calls of declared Java methods and constructors (M3): the JVM instruction Java code would use (`invokevirtual`,
  `invokeinterface`, `invokestatic`, `new` and `invokespecial`), on the member of the declaring declared class
  (3.5), so the JIT inlines Java code into scripts as into Java; no reflection, method handle or boxing.

**Host functions (M2).** Each host function has a call site whose type is its script signature in JVM types: a
`MutableCallSite` owned by the VM for a function the VM defines, a `ConstantCallSite` owned by the engine and shared by
its VMs for one the engine defines. A script call compiles to an `invokedynamic` of that type, named after the
function's path, whose bootstrap `Linkage.callSite` returns the linkage entry, the call site itself, when it is a
`MutableCallSite` of the instruction's type, and otherwise a `MutableCallSite` of the unit's own over the entry's target,
so that `Vm.prepare()` can point every call site a unit links to at an empty handle while it links the unit's
instructions ahead (5.20.4); several call instructions of a unit share it, through the call site's method `$site$n`
that holds the `invokedynamic`. The JIT inlines through a `MutableCallSite` as through a constant until it is
retargeted, and an engine's `ConstantCallSite`, never retargeted, keeps the unit's call site constant in effect. A redefinition with the same signature retargets the VM's call site
(`setTarget`), so running and future calls of every unit use the new implementation from their next call. The call
site's target is the implementation adapted to the script semantics by `HostCallAdapter`: an exception becomes a trap
(5.6) through `MethodHandles.catchException`, and a `null` returned for a `String`, a declared class (M3) or a record
(M4) traps through a check folded over the result (`filterReturnValue` of `foldArguments(identity, check)`, which adds
no downcast, so its forms depend only on the erased shape). Arguments and results are never boxed. The implementation is
a `MethodHandle`, or an instance of a host functional interface (section 2) whose method's handle, from
`MethodHandles.publicLookup().findVirtual` on the interface, or the lookup that opened an interface that is not public
(5.15), is bound to the instance. A call site whose type names a class opened through a lookup keeps the Java classes;
generated code, which holds them as `Object`, calls it through a call site of the unit's own over its dynamic invoker
adapted with `asType`, which `Linkage.callSite` returns when the instruction's type is the call site's with carriers (5.15).

**Shape pre-linking.** The first execution of an `invokedynamic` whose call site has a method type of a new erased
**shape** (`(ILjava/lang/Object;)I`, say) makes the JDK spin and initialise hidden `LambdaForm` classes at the depth
where it runs, which a script may reach deep in a recursion (5.6). So when a host function is defined, on a VM or an
engine builder, at the host's depth, `HostCallShapes` links its shape once per process: it generates a tiny **linker
unit**, `script.$linker`, whose method executes `invokedynamic` instructions of that shape through the same bootstrap
and the same adapters as a script call, against `MutableCallSite`s, as script code always links a host function (5.20.4):
one whose target returns normally and one whose target throws. The JDK caches the forms by shape, so script code that links the shape later spins nothing. A
process-wide set records the shapes linked; there are as many as distinct erased host-function signatures, a small
number. The linker is verified and audited like any unit in tests. A shape whose types include declared classes (M3) is
linked by its erased form, with `Object` in their place, so the linker never names a host class and needs no engine
loader; `WarmUpCoverageTest` checks that a host function of a declared class, first called deep in a recursion after
one of the same erased shape was defined, initialises no class. *(M6)* The linker has two more kinds of methods: one
calls through a function value's target, as generated code does, and links each **value-call** shape a unit makes
when it is installed; the other links a **script call site** and a call through its dynamic invoker, as the value of an
exported function makes it, when a unit is installed. Both record their erased shapes per process, as host functions'.
When an engine is built, for each declared functional interface a function converts to (5.12), it calls once a proxy
of the interface over a throwing handle, through a handle on the method found on the interface itself (section 2), which
defines and initialises the proxy class, runs the converter's chain once returning and once throwing, and links the
adapter's value-call shape; the event bridge unit pre-links each event's call shapes (5.3). So no first call through a
value, a callback or an event deep in a script's recursion initialises a class.

**Calls from the host into scripts (M2).** Only the exported functions of installed modules can be called. At
installation each exported function gets a VM-owned `MutableCallSite` targeting its method, typed by the Java classes of
the types opened through a lookup that the method holds as `Object` (5.15), which a reload retargets (5.13.10), so the
host never names a module class and old classes can unload. `vm.function(module, function, FunctionalInterface.class)`
returns an implementation of a host functional interface whose method calls the function with primitives unboxed: a
prepared proxy (5.20.4; an interface opened through a lookup, 5.15, stays unprepared, since reflection cannot call it)
over the call site's dynamic invoker wrapped as a host entry (5.6), with its result dropped if the interface's method
returns `void`; otherwise the interface's method type must equal the function's. `vm.call(module, function,
arguments...)` is the boxing convenience: it binds the arguments to the invoker, adapted with `asSpreader` and `asType`,
and calls it through a `Supplier` proxy built per call; repeated calls should use `vm.function`. A call through a proxy
costs about 3.1 ns, against 0.6 ns for a direct Java call (milestone 2 benchmarks). The proxy is prepared as it is made,
so its first call links and generates nothing; making one may generate a class or two at its depth, and the
`Vm.function` Javadoc tells hosts not to make one deep in a script's recursion. *(after M10)* The module class is
initialised when its call sites are made, so the handles on its methods carry no initialisation barrier (5.20.4).
*(after M10)* Whether the interface fits is decided before anything is built, by `HostCalls.mismatch`, which
`CompiledModule.functionMismatch` shares to give the same answer before installation (5.19): the arity, a value returned
by a method of a function without one, then each parameter and the result against the JVM type of the call site,
computed from the function's script types and the engine's primary records; the message names what differs (`parameter 1
('x') of type 'f32' must be float, not int`).

*(M3)* Nullness is not in a JVM type, so the compiler returns each exported function's parameter names and script
types (`CompilationResult.exportedFunctions()`), and the VM keeps them with its call site. `vm.call` checks each
boxed argument against its type (section 2), and the entry point of `vm.function` filters each `string` or class
parameter of a non-null type with a null check (`filterArguments`), which throws a `NullPointerException` naming the
argument, the function and the module before script code runs; the JVM already guarantees the class of a non-null
argument, since the proxy's method takes the declared class.

A Java `long` is an `i64` everywhere a Java type meets a script type, so an `i64` crosses as a `long` in the JVM types
of host functions, exported functions, events and snippets, exactly as an `i32` crosses as an `int`: the same call
sites, invokers and proxies carry it, and nothing is boxed. Only the boxed conveniences (`vm.call`,
`vm.raise(Object...)`, `vm.evaluate`, `GlobalVariable.get` and `set`) take or give a `Long`. A call of a declared
class's method returning `int`, `long` or `float` is one `invoke` instruction whose result stays on the operand stack,
as `NoAllocationTest` checks for each (5.15).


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
sites target the scalarised `f` itself, never a wrapper (4.1).

*(M5)* A collection argument is one storage reference, passed as any reference scalar. The callee's parameters and
`self` are uncounted: the caller covers them for the whole call (4.3), with a counted local, an owned hidden local
released after the call's register reads, or a protection of an argument read from a place the callee could change (a
`var` local that a later argument changes, or a module variable, global, host array or alias when a later argument has
an effect or the call runs script code, as every call of a function, method or operator does). A protection counts, so
that a change through that place during the call copies first and the parameter keeps its value; on a pinned collection
it lends, so that such a change traps. A host function may take a collection, declared as a Java array or, through a
host interface's generic method, a `List<X>` (5.19): its call site takes the storage, which the caller covers as for any
callee, and an adapter copies it into the Java value before the function runs. An exported function whose signature
holds a collection, an `Option` or an enum without fields has a host call site on its own method, and `vm.function` and
`vm.call` convert the host's values to and from its scalars (5.19); one whose signature holds a struct holding a
collection has none, since such a struct is the module's own and has no record: `vm.function` and `vm.call` throw
`IllegalArgumentException` naming the function and the type (`function 'total' cannot be called from the host: its type
'Bag' has no record`).

*(M6)* A function whose signature holds a function type or a `Subscription` has no host call site either: `vm.function`
and `vm.call` throw `IllegalArgumentException`. An exported function takes at most 251 parameter slots (E0234), so that
the host entry around a call of it stays within the JVM's limits; one returning an `i64` takes at most 250, since the
entry's `finally` handler takes the result too, in two slots. Script functions reach Java the other way, as
implementations of declared functional interfaces (5.12): an adapter unit per interface, a static method the VM's
converter wraps as a host entry, under a `MethodHandleProxies` proxy, or for an interface opened through a lookup, an
instance of a hidden class defined with that lookup (`InterfaceProxies`, 5.15). Generated adapter classes implementing
the host's interface for `vm.function` too, one per (interface, function type) in their own unit loader, would save the
proxy's few nanoseconds. *(M9)* The performance pass left them out (milestone 9 design 9): about 3 ns per call, for a
few calls per frame.
