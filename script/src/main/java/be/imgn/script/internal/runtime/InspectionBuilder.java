package be.imgn.script.internal.runtime;

import be.imgn.script.Inspection;
import be.imgn.script.Inspection.Definition;
import be.imgn.script.Inspection.Kind;
import be.imgn.script.internal.inspect.InspectionText;
import be.imgn.script.internal.inspect.ValueWalker;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.Scheduler;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.TickClock;
import be.imgn.script.internal.save.CellScalars;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Signature;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Builds the [Inspection] of a VM (milestone 9 design 2): its installed modules with the definitions of their state
/// schemas and interfaces, its global definitions, and its active event handlers, each value written by
/// [InspectionText]. It reads the VM's state and runs no script code. Module definitions name types as their module's
/// code does, global definitions as code outside every module does.
final class InspectionBuilder {

    /// The state of a coroutine whose code runs: a host function it called inspects the VM.
    private static final String RUNNING_STATE = "running";

    private final VmRuntime runtime;
    private final ValueWalker walker = new ValueWalker();

    InspectionBuilder(VmRuntime runtime) {
        this.runtime = runtime;
    }

    Inspection build() {
        var modules = new ArrayList<Inspection.Module>();
        for (var module : runtime.modules()) {
            if (module.state() == InstalledModule.State.INSTALLED) {
                modules.add(CompilingModule.compile(module.name(), () -> moduleOf(module)));
            }
        }
        var globals = CompilingModule.outsideEveryModule(this::globals);
        return new Inspection(modules, globals, handlers(), coroutines());
    }

    private Inspection.Module moduleOf(InstalledModule module) {
        var moduleInterface = Objects.requireNonNull(module.compiled().moduleInterface(), "moduleInterface");
        var schema = module.schema();
        var definitions = new ArrayList<Definition>();
        for (var variable : schema.variables()) {
            definitions.add(new Definition(
                    variable.name(),
                    variable.mutable() ? Kind.VARIABLE : Kind.READ_ONLY_VARIABLE,
                    variable.type().displayName(),
                    moduleInterface.export(variable.name()) instanceof ModuleExport.VariableExport,
                    null,
                    valueOf(variable, module.links())));
        }
        for (var function : schema.functions()) {
            if (!isInitializer(function)) {
                definitions.add(new Definition(
                        function.identity().displayText(),
                        Kind.FUNCTION,
                        functionTypeText(schema, function),
                        function.exported(),
                        null,
                        null));
            }
        }
        for (var declared : schema.types()) {
            var type = declared.type();
            definitions.add(new Definition(
                    type.displayName(),
                    type instanceof StructType ? Kind.STRUCT : Kind.ENUM,
                    type.displayName(),
                    isExportedType(moduleInterface, type),
                    null,
                    null));
        }
        for (var export : moduleInterface.exports()) {
            if (export instanceof ModuleExport.ConstantExport(var name, var type, var value)) {
                definitions.add(new Definition(
                        name,
                        Kind.CONSTANT,
                        type.displayName(),
                        true,
                        null,
                        InspectionText.ofConstant(walker, type, value)));
            }
        }
        var name = module.name();
        return new Inspection.Module(
                name,
                moduleInterface.sourceName(),
                runtime.isModuleEnabled(name),
                runtime.faultCount(name),
                definitions);
    }

    /// Returns the type of the named function `function` of `schema` as script source writes it: a coroutine
    /// function's with `coroutine` before it (milestone 10 design 8).
    private static String functionTypeText(ModuleStateSchema schema, ModuleStateSchema.NamedFunction function) {
        var identity = function.identity();
        var coroutine = identity.enclosing() == null
                && identity.kind() == FunctionIdentity.Kind.FUNCTION
                && schema.coroutineOf(FunctionIdentity.coroutine(identity.module(), identity.name())) != null;
        var type = function.type().displayName();
        return coroutine ? "coroutine " + type : type;
    }

    private static boolean isInitializer(ModuleStateSchema.NamedFunction function) {
        var identity = function.identity();
        return identity.enclosing() == null
                && identity.kind() == FunctionIdentity.Kind.FUNCTION
                && identity.name().equals(ScriptStacks.INITIALIZER_FUNCTION_NAME);
    }

    /// Returns whether the module whose interface is `moduleInterface` exports its declared type `type`.
    private static boolean isExportedType(ModuleInterface moduleInterface, Type type) {
        var symbolName = switch (type) {
            case StructType(var symbol) -> symbol.name();
            case SumType(var symbol) -> symbol.name();
            default -> type.displayName();
        };
        return moduleInterface.export(symbolName) instanceof ModuleExport.TypeExport;
    }

    private List<Definition> globals() {
        var globals = new ArrayList<Definition>();
        for (var record : runtime.globals().scope().definitions()) {
            var definition = globalOf(record);
            if (definition != null) {
                globals.add(definition);
            }
        }
        for (var event : runtime.globals().scope().events().all()) {
            var type = new FunctionType(event.parameterTypes(), BuiltinType.UNIT);
            globals.add(new Definition("events." + event.path(), Kind.EVENT, type.displayName(), true, null, null));
        }
        return globals;
    }

    /// Returns the description of the global definition `record`, `null` for a declared class, which the engine's
    /// declarations describe.
    private @Nullable Definition globalOf(DefinitionRecord record) {
        var path = record.path();
        var owner = record.module();
        return switch (record.signature()) {
            case Signature.VariableSignature(var type, var readOnly, var _) ->
                new Definition(
                        path,
                        readOnly ? Kind.READ_ONLY_VARIABLE : Kind.VARIABLE,
                        type.displayName(),
                        true,
                        owner,
                        hostVariableValue(path, type));
            case Signature.ConstantSignature(var type, var value) ->
                new Definition(
                        path,
                        Kind.CONSTANT,
                        type.displayName(),
                        true,
                        owner,
                        InspectionText.ofConstant(walker, type, value));
            case Signature.FunctionSignature function ->
                functionDefinition(path, function.parameterTypes(), function.returnType(), owner);
            case Signature.ScriptFunctionSignature function ->
                functionDefinition(path, function.parameterTypes(), function.returnType(), owner);
            case Signature.PublishedSignature(var export) -> publishedOf(path, export, owner);
            case Signature.StructSignature(var struct) -> typeDefinition(path, new StructType(struct), owner);
            case Signature.HostArraySignature array -> hostArrayOf(path, array);
            case Signature.ClassSignature _ -> null;
        };
    }

    private static Definition functionDefinition(
            String path, List<Type> parameterTypes, Type returnType, @Nullable String owner) {
        var type = new FunctionType(parameterTypes, returnType);
        return new Definition(path, Kind.FUNCTION, type.displayName(), true, owner, null);
    }

    private static Definition typeDefinition(String path, Type type, @Nullable String owner) {
        var kind = type instanceof StructType ? Kind.STRUCT : Kind.ENUM;
        return new Definition(path, kind, type.displayName(), true, owner, null);
    }

    private Definition publishedOf(String path, ModuleExport export, @Nullable String owner) {
        return switch (export) {
            case ModuleExport.TypeExport(var symbol, var _) ->
                new Definition(
                        path,
                        symbol instanceof StructSymbol ? Kind.STRUCT : Kind.ENUM,
                        symbol.displayName(),
                        true,
                        owner,
                        null);
            case ModuleExport.ConstantExport(var _, var type, var value) ->
                new Definition(
                        path,
                        Kind.CONSTANT,
                        type.displayName(),
                        true,
                        owner,
                        InspectionText.ofConstant(walker, type, value));
            case ModuleExport.VariableExport(var name, var type, var mutable) ->
                new Definition(
                        path,
                        mutable ? Kind.VARIABLE : Kind.READ_ONLY_VARIABLE,
                        type.displayName(),
                        true,
                        owner,
                        publishedValue(owner, name));
            case ModuleExport.FunctionExport function ->
                throw new IllegalStateException("a published function has a function signature: " + function.name());
        };
    }

    /// Returns the text of the value of the host variable `path` of type `type`, `null` if the VM has no entry of it.
    private @Nullable String hostVariableValue(String path, Type type) {
        var entry = runtime.globals().entry(path);
        if (entry == null) {
            return null;
        }
        var cells = VmRoots.cellsOfHostVariable(entry);
        return InspectionText.of(walker, type, new CellScalars(cells), consecutive(cells.size()), 0);
    }

    /// Returns the text of the value of the variable `name` of the installed module `owner`, `null` if it has none.
    private @Nullable String publishedValue(@Nullable String owner, String name) {
        var module = owner == null ? null : runtime.installedModuleOrNull(owner);
        var variable = module == null ? null : module.schema().variableNamed(name);
        return module == null || variable == null ? null : valueOf(variable, module.links());
    }

    private String valueOf(ModuleStateSchema.Variable variable, ModuleLinks links) {
        var cells = new ArrayList<Object>();
        for (var cellName : variable.cellNames()) {
            cells.add(links.cell(cellName));
        }
        return InspectionText.of(walker, variable.type(), new CellScalars(cells), consecutive(cells.size()), 0);
    }

    private Definition hostArrayOf(String path, Signature.HostArraySignature array) {
        var binding = runtime.hostArrays().get(array.name());
        var value = binding == null ? null : InspectionText.ofConstant(walker, array.type(), binding.storage());
        return new Definition(path, Kind.HOST_ARRAY, array.type().displayName(), true, null, value);
    }

    private List<Inspection.Handler> handlers() {
        var handlers = new ArrayList<Inspection.Handler>();
        for (var registry : runtime.events().registries()) {
            for (var subscription : registry.entries()) {
                var function = subscription.value();
                if (function != null) {
                    handlers.add(new Inspection.Handler(
                            registry.path(),
                            subscription.owner(),
                            InspectionText.functionName(function.slot().identity())));
                }
            }
        }
        return handlers;
    }

    /// Returns the live coroutines, in start order (milestone 10 design 8).
    private List<Inspection.Coroutine> coroutines() {
        var modulesByIndex = new HashMap<Integer, InstalledModule>();
        for (var module : runtime.modules()) {
            modulesByIndex.put(module.links().moduleIndex(), module);
        }
        var coroutines = new ArrayList<Inspection.Coroutine>();
        for (var frame : runtime.scheduler().liveCoroutines()) {
            coroutines.add(coroutineOf(frame, modulesByIndex));
        }
        return coroutines;
    }

    private Inspection.Coroutine coroutineOf(CoroutineFrame frame, Map<Integer, InstalledModule> modulesByIndex) {
        var identity = frame.resumeSlot().identity();
        var starting = modulesByIndex.get(frame.startingModule());
        var defining = runtime.installedModuleOrNull(identity.module());
        var coroutine = defining == null ? null : defining.schema().coroutineOf(identity);
        var state = frame.isSuspended() ? waitingText(frame, coroutine) : RUNNING_STATE;
        var location = defining == null || coroutine == null
                ? identity.module()
                : defining.compiled().sourceName() + ":" + lineOf(frame, coroutine);
        return new Inspection.Coroutine(
                InspectionText.functionName(identity), starting == null ? null : starting.name(), state, location);
    }

    /// Returns what the suspended coroutine `frame`, of the coroutine function `coroutine`, waits for.
    private String waitingText(CoroutineFrame frame, ModuleStateSchema.@Nullable Coroutine coroutine) {
        return switch (frame.waitKind()) {
            case CoroutineFrame.WAIT_DEADLINE -> {
                var secondsLeft = (float)
                        Math.max(0, frame.deadline() - runtime.scheduler().clock());
                yield "waiting " + TextForms.of(secondsLeft) + " s";
            }
            case CoroutineFrame.WAIT_TICK -> {
                if (frame.tickDeadline() == TickClock.NEVER) {
                    yield "waiting forever";
                }
                var ticksLeft =
                        Math.max(0, frame.tickDeadline() - runtime.scheduler().ticks());
                yield "waiting " + ticksLeft + (ticksLeft == 1 ? " tick" : " ticks");
            }
            case CoroutineFrame.WAIT_JOIN -> {
                var joined = Objects.requireNonNull(frame.joined(), "joined");
                yield Scheduler.isEndedShell(joined)
                        ? "waiting for a coroutine that ended"
                        : "waiting for "
                                + InspectionText.functionName(
                                        joined.resumeSlot().identity());
            }
            default -> isWaitUntil(frame, coroutine) ? "waiting until a condition" : "waiting for the next tick";
        };
    }

    private static boolean isWaitUntil(CoroutineFrame frame, ModuleStateSchema.@Nullable Coroutine coroutine) {
        var state = frame.state();
        return coroutine != null
                && state > 0
                && state <= coroutine.states().size()
                && coroutine.states().get(state - 1).until();
    }

    /// Returns the source line of the `wait` the coroutine `frame`, of the coroutine function `coroutine`, is
    /// suspended at or resumed from, or of its declaration before its first suspension.
    private static int lineOf(CoroutineFrame frame, ModuleStateSchema.Coroutine coroutine) {
        var state = frame.state();
        return state > 0 && state <= coroutine.states().size()
                ? coroutine.states().get(state - 1).line()
                : coroutine.line();
    }

    /// Returns the slots `0` to `count - 1`, in order: those of a variable's cells, one per scalar.
    static int[] consecutive(int count) {
        var slots = new int[count];
        for (var index = 0; index < count; index++) {
            slots[index] = index;
        }
        return slots;
    }
}
