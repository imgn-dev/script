package be.imgn.script.internal.runtime;

import be.imgn.script.PrintSink;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.InstalledModule.State;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.VmServices;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The internal state of one VM: its engine's shared state, its services, its random generator, the state its host
/// entries keep (its return registers, its pin stack and whether its counts are dirty), its global definitions, the
/// modules installed in it with their class loaders, and its snippets.
///
/// `be.imgn.script.Vm` checks the host's arguments and delegates to it; the script test runner uses it directly
/// (through `ApiAccess.Factory.runtimeOf`), so that tests install modules through exactly the code a host uses.
///
/// Before the first VM is created, the runtime is warmed up ([WarmUp]), so that no class is first initialised
/// deep in a script's recursion (design 4).
public final class VmRuntime {

    /// The seed of a new VM's generator (design 8.2).
    private static final long DEFAULT_SEED = 0;

    private final EngineState engineState;
    private final VmServices services;
    private final DeterministicRandom random;
    private final ReturnRegisters registers;
    private final HostEntryState entryState;
    private final UnitDefiner unitDefiner;
    private final DependantRegistrar dependantRegistrar;
    private final Map<String, InstalledModule> modulesByName = new LinkedHashMap<>();
    private final GlobalState globals;
    private final VmSnippets snippets;
    private final GlobalBridgeCompiler globalBridges;
    private final HostArrayBindings hostArrays;

    public VmRuntime(EngineState engineState, PrintSink printSink) {
        this(
                engineState,
                printSink,
                (compiled, linkageTable) -> ModuleInstaller.defineUnit(
                        compiled, linkageTable, engineState.javaClasses().reachableClasses()),
                GlobalState::addDependant);
    }

    /// Creates a runtime that defines units with `unitDefiner` and registers modules as dependants with
    /// `dependantRegistrar`; tests pass ones that fail.
    VmRuntime(
            EngineState engineState,
            PrintSink printSink,
            UnitDefiner unitDefiner,
            DependantRegistrar dependantRegistrar) {
        WarmUp.ensureDone();
        this.engineState = engineState;
        this.services = new VmServices(printSink);
        this.random = new DeterministicRandom(DEFAULT_SEED);
        this.registers = new ReturnRegisters();
        this.hostArrays = new HostArrayBindings(engineState.definitions());
        // The arena of a VM whose code calls the borrow checker never reuses an object and poisons popped ones.
        var pinStack = new PinStack(engineState.compilerSettings().borrowChecks());
        this.entryState = new HostEntryState(registers, pinStack, this::countRoots);
        this.unitDefiner = unitDefiner;
        this.dependantRegistrar = dependantRegistrar;
        this.globals = new GlobalState(engineState.definitions());
        this.snippets = new VmSnippets(engineState, globals, entryState, this::defineUnit);
        this.globalBridges = new GlobalBridgeCompiler(engineState.javaClasses());
    }

    /// Returns the state this VM shares with the other VMs of its engine.
    public EngineState engineState() {
        return engineState;
    }

    /// Returns the VM's global definitions and their state: the live scope compilations on the VM's thread resolve
    /// names against, snapshots, and the definitions the host makes.
    public GlobalState globals() {
        return globals;
    }

    /// Returns the VM's snippets: its snippet cache, and the handles and evaluations of snippets (design 6).
    public VmSnippets snippets() {
        return snippets;
    }

    /// Returns the VM's host arrays (milestone 5 design 6), created with the VM, one per host array of its engine.
    public HostArrayBindings hostArrays() {
        return hostArrays;
    }

    /// Returns the VM's random generator, which scripts and the host's `VmRandom` share (design 8.3).
    public DeterministicRandom random() {
        return random;
    }

    /// Returns the VM's return registers, through which its script functions return compound values (milestone 4
    /// design 7.4).
    public ReturnRegisters registers() {
        return registers;
    }

    /// Defines a global variable of signature `signature`, or redefines one, and sets its value to `initialValue`,
    /// a value of its type checked by the caller (design 4.1). A variable of a struct type gets the bridge unit
    /// through which the host reads and writes it (milestone 4 design 8.3), and its initial value is written
    /// through it, so an exception of the record's code leaves the old definition, if any, in place.
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the redefinition is not allowed
    public GlobalEntry defineVariable(String path, VariableSignature signature, @Nullable Object initialValue) {
        if (signature.record() == null) {
            return globals.defineVariable(path, signature.type(), signature.readOnly(), initialValue);
        }
        return globals.defineStructVariable(
                path, signature, Objects.requireNonNull(initialValue, "initialValue"), globalBridges);
    }

    /// Defines a host function of signature `signature`, which the caller computed from `implementation`'s type with
    /// [HostFunctions#signatureOf], or redefines one (design 3.3, 4.1).
    ///
    /// @throws IllegalStateException if the redefinition is not allowed
    public void defineFunction(String path, FunctionSignature signature, MethodHandle implementation) {
        globals.defineFunction(path, signature, HostFunctions.prepare(implementation));
    }

    /// Checks that no module named `moduleName` is installed or being installed.
    ///
    /// @throws IllegalStateException if the name is taken
    public void requireNameIsFree(String moduleName) {
        var module = modulesByName.get(moduleName);
        if (module != null) {
            var reason = module.state() == State.INSTALLED ? " is already loaded" : " is being installed";
            throw new IllegalStateException("a module named '" + moduleName + "'" + reason);
        }
    }

    /// Installs a compiled module and runs its initialiser (design 2.5). Installation is all or nothing
    /// (`docs/design/05-02-generated-code-and-vm-state.md` 5.2): the module counts as installed only once its
    /// initialiser has returned, so after a trap, or any other throwable, the same name can be installed again.
    ///
    /// @throws IllegalStateException if a module of the same name is installed or being installed
    /// @throws be.imgn.script.DefinitionsChangedException if a global definition the module depends on
    ///     changed since it was compiled (design 7.3)
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    public void install(CompilationResult compiled) {
        if (compiled.hasErrors()) {
            throw new IllegalArgumentException("cannot install a module that has errors: " + compiled.moduleName());
        }
        var moduleName = compiled.moduleName();
        requireNameIsFree(moduleName);
        var dependencies = compiled.dependencies();
        globals.validate(dependencies, "module");
        // Creating the cells, defining the unit and creating the call sites of its exported functions run no script or
        // host code and change no VM state, so if they fail (a JVM error, such as a stack overflow when a host function
        // loads a module deep in a recursion), there is nothing to undo.
        var linkageTable = resolveLinkage(moduleName, compiled.linkage());
        var loader = defineAndLink(compiled, linkageTable);
        var module = new InstalledModule(
                moduleName,
                loader,
                HostCalls.exportedCalls(loader, moduleName, compiled.exportedFunctions()),
                rootCellsOf(compiled.linkage(), linkageTable),
                State.INSTALLING);
        // Reserving the name and registering as a dependant before the initialiser runs keep code it calls from
        // installing a module of that name, and from redefining a global the module uses incompatibly. They run inside
        // the `try`, since a stack overflow can hit them too; the name was free and no code has run since, so any
        // entry of that name, and any registration of the module, is this installation's to undo.
        var installed = false;
        try {
            modulesByName.put(moduleName, module);
            dependantRegistrar.register(globals, moduleName, dependencies);
            HostEntry.runInitializer(loader, moduleName, entryState);
            modulesByName.put(moduleName, module.withState(State.INSTALLED));
            installed = true;
        } finally {
            if (!installed) {
                globals.removeDependant(moduleName, dependencies);
                modulesByName.remove(moduleName);
            }
        }
    }

    /// Returns an instance of the host interface `functionalInterface` whose method calls the exported function
    /// `functionName`, already validated, of the installed module `moduleName` (design 5.1).
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, the module is not
    ///     installed, it has no exported function of that name, or the interface's method does not match the
    ///     function's signature
    public <F> F function(String moduleName, String functionName, Class<F> functionalInterface) {
        var method = HostInterfaces.functionalMethod(functionalInterface);
        return function(moduleName, functionName, functionalInterface, method);
    }

    /// Returns an instance of `functionalInterface`, whose method `method` calls the exported function
    /// `functionName` of the installed module `moduleName`, as [#function(String, String, Class)] does, without
    /// checking that the interface is a host interface: the warm-up's are in a package the module does not export.
    ///
    /// @throws IllegalArgumentException if the module is not installed, it has no exported function of that name,
    ///     or the method does not match the function's signature
    <F> F function(String moduleName, String functionName, Class<F> functionalInterface, Method method) {
        var call = exportedCall(moduleName, functionName);
        return HostCalls.typedEntryPoint(moduleName, call, functionalInterface, method, entryState);
    }

    /// Calls the exported function `functionName`, already validated, of the installed module `moduleName` with
    /// `arguments`, boxed; returns its result boxed, or `null` for a function without a value (design 5.1).
    ///
    /// @throws NullPointerException if an argument is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if the module is not installed, it has no exported function of that name,
    ///     or the arguments do not match the function's parameters
    /// @throws be.imgn.script.ScriptTrap if the call traps
    public @Nullable Object call(String moduleName, String functionName, @Nullable Object[] arguments) {
        return HostCalls.call(moduleName, exportedCall(moduleName, functionName), arguments, entryState);
    }

    /// Returns the exported function `functionName` of the installed module `moduleName`, with its call site: only
    /// installed modules are callable, not one whose initialiser runs (design 5.2), and only functions without
    /// compound types (milestone 4 design 8.3).
    private HostCalls.ExportedCall.Callable exportedCall(String moduleName, String functionName) {
        var module = modulesByName.get(moduleName);
        if (module == null) {
            throw new IllegalArgumentException("no module named '" + moduleName + "' is installed");
        }
        if (module.state() != State.INSTALLED) {
            throw new IllegalArgumentException("module '" + moduleName
                    + "' is being installed: its functions can be called once its top-level statements have run");
        }
        var call = module.exportedFunctions().get(functionName);
        if (call == null) {
            throw new IllegalArgumentException(
                    "module '" + moduleName + "' has no exported function '" + functionName + "'");
        }
        return HostCalls.callable(call);
    }

    /// Resolves the linkage list of a unit in this VM (design 2.5): the services, the generator, the return
    /// registers, a new cell for each module variable, so that a module installed in two VMs, or installed
    /// again after its initialiser failed, has cells of its own, the VM's cell of each global variable, and of
    /// each scalar of one of a struct type, the call site of each host function, the engine's exception mapping
    /// of each mapped Java member (milestone 3 design 7.5), the entries of collections
    /// ([#resolveCollectionLinkage]), and a new immortal value of each function of the module `moduleName` the
    /// unit takes as a value, whose slot is linked once the unit is defined ([FunctionConstants]).
    private List<Object> resolveLinkage(String moduleName, List<LinkageRequest> requests) {
        var entries = new ArrayList<Object>();
        // Looked up only, never iterated: the shapes of this unit, by descriptor.
        var shapes = new HashMap<String, ColumnShape>();
        for (var request : requests) {
            entries.add(
                    switch (request) {
                        case LinkageRequest.Services _ -> services;
                        case LinkageRequest.Random _ -> random;
                        case LinkageRequest.ReturnRegisters _ -> registers;
                        case LinkageRequest.ModuleVariable variable -> Cells.newCell(variable.type());
                        case LinkageRequest.GlobalVariable variable ->
                            globals.cellOf(variable.path(), variable.signature());
                        case LinkageRequest.GlobalScalar scalar ->
                            globals.scalarCellOf(scalar.path(), scalar.signature(), scalar.scalar());
                        case LinkageRequest.GlobalFunction function ->
                            globals.callSiteOf(function.path(), function.signature());
                        case LinkageRequest.ExceptionMapping mapping ->
                            engineState
                                    .javaClasses()
                                    .exceptionMapping(
                                            mapping.seenThrough(), mapping.memberName(), mapping.descriptor());
                        case LinkageRequest.FunctionConstant function -> FunctionConstants.create(moduleName, function);
                        case LinkageRequest.CollectionLinkage collectionRequest ->
                            resolveCollectionLinkage(collectionRequest, shapes);
                    });
        }
        return entries;
    }

    /// Resolves an entry of the runtime of collections for a unit whose shapes so far are `shapes`, by descriptor
    /// (milestone 5 design 8.4): the VM's pin stack, or the unit's own shape or immortal empty storage of a
    /// descriptor, the two sharing one shape.
    private Object resolveCollectionLinkage(LinkageRequest.CollectionLinkage request, Map<String, ColumnShape> shapes) {
        return switch (request) {
            case LinkageRequest.PinStack _ -> entryState.pinStack();
            case LinkageRequest.CollectionShape shape -> shapes.computeIfAbsent(shape.descriptor(), ColumnShape::new);
            case LinkageRequest.EmptyCollection empty ->
                emptyStorage(shapes.computeIfAbsent(empty.descriptor(), ColumnShape::new));
            case LinkageRequest.HostArray hostArray -> hostArrayStorage(hostArray.name());
        };
    }

    /// Returns the VM's storage of the host array `name`, which the unit's engine declares (design 6.4).
    private ColumnStorage hostArrayStorage(String name) {
        var binding = hostArrays.get(name);
        if (binding == null) {
            throw new IllegalStateException("the engine declares no host array '" + name + "'");
        }
        return binding.storage();
    }

    /// Returns a new immortal empty storage of shape `shape`: a map's for the shape of a map's entries, an array's or
    /// a list's otherwise (milestone 5 design 2.4).
    private static Object emptyStorage(ColumnShape shape) {
        return shape.isMap() ? MapStorage.createEmpty(shape) : ColumnStorage.createEmpty(shape);
    }

    /// Returns the cells of `linkageTable`, the resolved entries of `requests`, that are counted references to
    /// storages: the [ReferenceCell] of each module variable, named after the variable (milestone 5 design 2.3).
    private static List<RootCell> rootCellsOf(List<LinkageRequest> requests, List<Object> linkageTable) {
        var cells = new ArrayList<RootCell>();
        for (var index = 0; index < requests.size(); index++) {
            if (requests.get(index) instanceof LinkageRequest.ModuleVariable variable
                    && linkageTable.get(index) instanceof ReferenceCell cell) {
                cells.add(new RootCell(variable.name(), cell));
            }
        }
        return cells;
    }

    /// Returns the counted references outside storages (milestone 5 design 2.3): the VM's references to the storages
    /// of its host arrays, each named after its host array, then the cells of the module variables of every module
    /// installed or being installed, in installation order, each named after its module and variable.
    List<VmCounts.Root> countRoots() {
        var roots = new ArrayList<VmCounts.Root>(hostArrays.roots());
        for (var module : modulesByName.values()) {
            for (var rootCell : module.rootCells()) {
                roots.add(new VmCounts.Root(
                        module.name() + "." + rootCell.name(), rootCell.cell().get()));
            }
        }
        return roots;
    }

    /// Returns the state the VM's host entries keep: its pin stack and whether its counts are dirty; for the checks of
    /// tests.
    HostEntryState entryState() {
        return entryState;
    }

    /// Defines a compiled unit, validated against the current definitions, in a new class loader whose linkage table
    /// is resolved in this VM.
    private ScriptClassLoader defineUnit(CompilationResult compiled) {
        return defineAndLink(compiled, resolveLinkage(compiled.moduleName(), compiled.linkage()));
    }

    /// Defines a compiled unit in a new class loader whose linkage table is `linkageTable`, then links the
    /// slots of the functions the unit takes as values to their methods, before any of its code runs. The shape
    /// of each call through a function value it makes is pre-linked first, at the host's depth
    /// ([HostCallShapes]).
    private ScriptClassLoader defineAndLink(CompilationResult compiled, List<Object> linkageTable) {
        for (var type : compiled.valueCallTypes()) {
            HostCallShapes.ensureValueCallLinked(type);
        }
        var loader = unitDefiner.define(compiled, linkageTable);
        FunctionConstants.link(loader, compiled.moduleName(), compiled.linkage(), linkageTable);
        return loader;
    }

    /// Returns the class loaders of the installed units; for tests.
    List<ScriptClassLoader> unitLoaders() {
        return modulesByName.values().stream().map(InstalledModule::loader).toList();
    }

    /// A module variable's cell that holds a counted reference.
    ///
    /// @param name the variable's name
    /// @param cell its cell
    record RootCell(String name, ReferenceCell cell) {}

    /// Defines a compiled unit in a new class loader whose linkage table is `linkageTable`.
    @FunctionalInterface
    interface UnitDefiner {
        ScriptClassLoader define(CompilationResult compiled, List<Object> linkageTable);
    }

    /// Registers `moduleName` in `globals` as a dependant of each of its `dependencies`.
    @FunctionalInterface
    interface DependantRegistrar {
        void register(GlobalState globals, String moduleName, List<Dependency> dependencies);
    }
}
