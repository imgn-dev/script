package be.imgn.script.internal.save.evolution;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.save.IdentityTable;
import be.imgn.script.internal.save.SaveDecoder;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Decodes a save against the current code into detached state (milestone 7 design 9, 10.1 phase 1): matches the
/// save's modules, variables, host variables, types, functions, events and host arrays to the current ones,
/// asking a [Migration] for every mismatch, builds every value the kept state holds through conversion plans,
/// and fails with every unresolved mismatch at once (9.6).
///
/// The matcher asks in this order: modules, in saved order; module variables; host variables; the named types
/// saved data uses, in schema order; the holders whose types changed, in saved order, then the binding host
/// variables; the fields and variants of the types whose values convert, in the order plans first need them;
/// the functions values refer to, in the order the writer's walk first meets them; the events active
/// subscriptions use, in schema order; the host arrays, in saved order; then the values, as the decoder meets
/// them: Java values, objects, roots.
public final class StateMatcher {

    private static final Set<Answer.Kind> DROP_OR_RENAME = Set.of(Answer.Kind.DROP, Answer.Kind.RENAME);
    private static final Set<Answer.Kind> CANCEL_OR_RENAME = Set.of(Answer.Kind.CANCEL, Answer.Kind.RENAME);
    private static final Set<Answer.Kind> RESET = Set.of(Answer.Kind.RESET);

    private final byte[] bytes;
    private final SaveSkeleton skeleton;
    private final CurrentCode code;
    private final MigrationLog log;
    private final Layouts layouts = new Layouts();
    private final Decisions decisions;
    private final Map<String, String> moduleRenames = new HashMap<>();
    private final TypeMatcher types;
    private final Fillers fillers;
    private final ConversionPlans plans;

    /// Per root: its saved type's index, -1 for a registry entry.
    private final int[] rootSavedTypes;

    /// The identity table of a reload's round trip; `null` for a restore.
    private final @Nullable IdentityTable identities;

    /// The saved events' paths, made when a rename is first checked against them. Looked up only.
    private @Nullable Set<String> savedEventPaths;

    private StateMatcher(
            byte[] bytes,
            List<CompilationResult> modules,
            SlotProvider provider,
            Migration migration,
            @Nullable IdentityTable identities) {
        this.bytes = bytes;
        this.identities = identities;
        var sink = new SkeletonSink();
        SaveDecoder.decode(bytes, sink, provider::isFieldlessEngineStruct, identities);
        this.skeleton = sink.skeleton();
        var schemas = new ArrayList<ModuleStateSchema>();
        // Looked up only: the module that publishes each global path.
        var publishers = new HashMap<String, String>();
        for (var module : modules) {
            schemas.add(Objects.requireNonNull(module.stateSchema(), "stateSchema"));
            for (var publication : module.publications()) {
                if (publication.descriptor() != null) {
                    publishers.put(publication.path(), module.moduleName());
                }
            }
        }
        // The types of the VM's host variables at the saved paths, which no module may mention.
        var hostTypes = new ArrayList<Type>();
        for (var hostVariable : skeleton.hostVariables()) {
            var type = provider.hostVariable(hostVariable.path()).type();
            if (type != null) {
                hostTypes.add(type);
            }
        }
        this.code = new CurrentCode(schemas, hostTypes, publishers, provider);
        this.log = new MigrationLog(migration);
        this.decisions = new Decisions(skeleton);
        this.types = new TypeMatcher(skeleton.schema(), code, moduleRenames, log);
        this.fillers = new Fillers(layouts, provider);
        this.plans = new ConversionPlans(types, fillers, layouts, log, skeleton);
        this.rootSavedTypes = new int[skeleton.roots().size()];
    }

    /// Decodes `bytes`, a save that [be.imgn.script.SavedVm#parse(byte[])] accepted, against `modules`, the
    /// restoring modules in list order, binding functions through `provider` and asking `migration` for every
    /// mismatch.
    ///
    /// @throws be.imgn.script.InvalidSaveException if the save holds a struct without fields whose name is no
    ///     engine struct without fields (V4)
    /// @throws be.imgn.script.StateMismatchException if a mismatch is left unresolved
    public static DetachedState decode(
            byte[] bytes, List<CompilationResult> modules, SlotProvider provider, Migration migration) {
        return new StateMatcher(bytes, modules, provider, migration, null).run();
    }

    /// Decodes `bytes`, the round trip of a reload written in identity mode with `identities` (milestone 7 design
    /// 11.4, plan refinement 9), against `modules`, the VM's modules as they will be, in position order, as
    /// [#decode(byte[], List, SlotProvider, Migration)] does: Java objects and subscriptions come back as the very
    /// objects the table holds.
    ///
    /// @throws be.imgn.script.StateMismatchException if a mismatch is left unresolved
    public static DetachedState decodeReload(
            byte[] bytes,
            List<CompilationResult> modules,
            SlotProvider provider,
            Migration migration,
            IdentityTable identities) {
        return new StateMatcher(bytes, modules, provider, migration, identities).run();
    }

    /// Decodes as [#decode(byte[], List, SlotProvider, Migration)] does, and returns the number of struct and
    /// sum-type conversion plans it built; for tests.
    static int plansBuilt(byte[] bytes, List<CompilationResult> modules, SlotProvider provider, Migration migration) {
        var matcher = new StateMatcher(bytes, modules, provider, migration, null);
        matcher.run();
        return matcher.plans.built();
    }

    private DetachedState run() {
        matchModules();
        var coroutines = new CoroutineMatching(skeleton, code, moduleRenames, types, log, decisions);
        coroutines.match();
        var holders = new HolderMatching(skeleton, code, decisions, log, rootSavedTypes);
        holders.matchModuleVariables();
        holders.matchHostVariables();
        coroutines.markRoots(rootSavedTypes);
        resolveTypes(ValueWalk.of(skeleton, this::keepsRoot, this::opens), holders);
        planHolders();
        checkBindings(holders);
        plans.buildPending();
        var binding = new FunctionBinding(skeleton.schema(), code, moduleRenames, types, plans, fillers, log);
        var restoredWalk = ValueWalk.of(skeleton, this::keepsRootValue, this::opens);
        binding.bind(restoredWalk.functionOrder(), restoredWalk);
        plans.buildPending();
        matchEvents();
        var hostArrays = new HostArrayMatching(skeleton, code.provider(), log).match();
        var kept = ValueWalk.of(skeleton, this::keepsRootWithEvent, this::opens);
        var restoredCoroutines = new RestoredCoroutines(coroutines, code.provider(), layouts, decisions, skeleton);
        var sink = new BuildingSink(new BuildingSink.Context(
                skeleton,
                kept,
                plans,
                binding,
                fillers,
                code,
                decisions,
                log,
                layouts,
                bytes.length,
                restoredCoroutines));
        SaveDecoder.decode(bytes, sink, null, identities);
        log.requireResolved();
        var restored = restoredCoroutines.finish();
        return new DetachedState(
                modules(sink),
                sink.hostValues(),
                sink.registries(),
                skeleton.generator(),
                hostArrays,
                log.resolved(),
                sink.keptSubscriptions(),
                restored);
    }

    private List<DetachedState.ModuleValues> modules(BuildingSink sink) {
        var modules = new ArrayList<DetachedState.ModuleValues>();
        for (var module = 0; module < skeleton.modules().size(); module++) {
            var name = decisions.moduleNames()[module];
            if (name != null) {
                modules.add(
                        new DetachedState.ModuleValues(name, sink.moduleValues().get(module)));
            }
        }
        return modules;
    }

    /// Matches the saved modules to the current ones by name (9.3), asking a [Mismatch.ModuleMissing] for each
    /// the current code lacks.
    private void matchModules() {
        var saved = new ArrayList<String>();
        skeleton.modules().forEach(module -> saved.add(module.name()));
        // Looked up only: the saved modules' names, which a rename may not take.
        var savedNames = new HashSet<>(saved);
        // Looked up only: the current modules a saved one became.
        var taken = new HashMap<String, Integer>();
        var position = 0;
        for (var module = 0; module < saved.size(); module++) {
            var name = saved.get(module);
            var current = code.module(name) != null ? name : askModule(name, savedNames, taken);
            if (current != null) {
                taken.put(current, module);
                moduleRenames.put(name, current);
                position++;
                decisions.moduleNames()[module] = current;
                decisions.positions()[module] = position;
            }
        }
    }

    private @Nullable String askModule(String name, Set<String> saved, Map<String, Integer> taken) {
        var mismatch = new Mismatch.ModuleMissing(name);
        var answer = log.ask(mismatch, DROP_OR_RENAME);
        if (answer.kind() != Answer.Kind.RENAME) {
            return null;
        }
        var renamed = Objects.requireNonNull(answer.name());
        if (code.module(renamed) == null) {
            log.refuse(mismatch, answer, "names no module of the current code");
            return null;
        }
        if (saved.contains(renamed) || taken.containsKey(renamed)) {
            log.refuse(mismatch, answer, "names a module the save also has, or one another module is renamed to");
            return null;
        }
        return renamed;
    }

    private boolean keepsRoot(int root) {
        var savedRoot = skeleton.roots().get(root);
        if (savedRoot.kind() != SaveSkeleton.Root.REGISTRY_ENTRY) {
            return decisions.rootNames()[root] != null;
        }
        var subscription = skeleton.objects().get(savedRoot.references().target(0));
        return decisions.keepsModule(subscription.owner());
    }

    /// Returns whether the root `root` is kept and its saved value restored: a kept registry entry, or a kept
    /// holder whose plan keeps its value (a reset holder's value is not restored).
    private boolean keepsRootValue(int root) {
        return keepsRoot(root)
                && (skeleton.roots().get(root).kind() == SaveSkeleton.Root.REGISTRY_ENTRY
                        || decisions.rootPlans()[root] != null);
    }

    private boolean keepsRootWithEvent(int root) {
        var savedRoot = skeleton.roots().get(root);
        if (savedRoot.kind() == SaveSkeleton.Root.REGISTRY_ENTRY && decisions.eventPaths()[savedRoot.owner()] == null) {
            return false;
        }
        return keepsRootValue(root);
    }

    /// Returns whether a walk enters the object `object`: every object but an active subscription of a dropped
    /// module, which loads as cancelled (X8), so that its handler is neither matched nor built.
    private boolean opens(int object) {
        var saved = skeleton.objects().get(object);
        return saved.kind() != SaveFormat.OBJECT_SUBSCRIPTION
                || !saved.active()
                || decisions.keepsModule(saved.owner());
    }

    /// Resolves the named types the kept state uses: those the kept holders' types reach through the variants
    /// saved values select, and those of the objects and functions the walk meets.
    private void resolveTypes(ValueWalk walk, HolderMatching holders) {
        var needed = new boolean[skeleton.schema().types().size()];
        for (var hostVariable = 0; hostVariable < skeleton.hostVariables().size(); hostVariable++) {
            if (holders.bindingPath(hostVariable) != null) {
                types.markNeeded(skeleton.hostVariables().get(hostVariable).type(), needed, skeleton);
            }
        }
        for (var root = 0; root < rootSavedTypes.length; root++) {
            if (decisions.rootNames()[root] != null && rootSavedTypes[root] >= 0) {
                types.markNeeded(rootSavedTypes[root], needed, skeleton);
            }
        }
        for (var object = 0; object < skeleton.objects().size(); object++) {
            var saved = skeleton.objects().get(object);
            if (walk.reaches(object) && saved.kind() != SaveFormat.OBJECT_SUBSCRIPTION) {
                types.markNeeded(saved.type(), needed, skeleton);
            } else if (walk.reaches(object) && saved.active()) {
                skeleton.schema()
                        .events()
                        .get(saved.event())
                        .parameterTypes()
                        .forEach(type -> types.markNeeded(type, needed, skeleton));
            }
        }
        for (var function : walk.functionOrder()) {
            var entry = skeleton.schema().functions().get(function);
            types.markNeeded(entry.type(), needed, skeleton);
            entry.captures().forEach(capture -> types.markNeeded(capture.type(), needed, skeleton));
        }
        types.resolveNamedTypes(needed);
    }

    /// Makes the plan of each kept root, asking about the holders whose types changed (9.2).
    private void planHolders() {
        for (var root = 0; root < rootSavedTypes.length; root++) {
            var current = decisions.rootTypes()[root];
            if (decisions.rootNames()[root] == null || current == null) {
                continue;
            }
            var savedRoot = skeleton.roots().get(root);
            var saved = rootSavedTypes[root];
            var change = switch (savedRoot.kind()) {
                case SaveSkeleton.Root.MODULE_VARIABLE -> variableChange(savedRoot, saved, current);
                case SaveSkeleton.Root.HOST_VARIABLE -> hostVariableChange(savedRoot, saved, current);
                default -> coroutineChange(root, saved, current);
            };
            var plan = plans.holder(saved, current, change);
            decisions.rootPlans()[root] = plan.keepsValues() ? plan : null;
        }
    }

    /// Asks a [Mismatch.HostVariableTypeChanged] for each kept binding host variable whose type changed (9.2):
    /// its value is the host's, so `reset` is the only answer besides `fail`, and keeps it.
    private void checkBindings(HolderMatching holders) {
        for (var hostVariable = 0; hostVariable < skeleton.hostVariables().size(); hostVariable++) {
            var path = holders.bindingPath(hostVariable);
            if (path == null) {
                continue;
            }
            var savedVariable = skeleton.hostVariables().get(hostVariable);
            var saved = savedVariable.type();
            var current = code.provider().hostVariable(path).type();
            if (current != null && types.fit(saved, current) != TypeMatcher.Fit.SAME) {
                log.ask(
                        new Mismatch.HostVariableTypeChanged(
                                savedVariable.path(), types.savedName(saved), TypeMatcher.currentName(current)),
                        RESET);
            }
        }
    }

    private ConversionPlans.Change variableChange(SaveSkeleton.Root root, int saved, Type current) {
        var module = skeleton.modules().get(root.owner());
        var mismatch = new Mismatch.VariableTypeChanged(
                module.name(),
                module.variables().get(root.position()).name(),
                types.savedName(saved),
                TypeMatcher.currentName(current));
        return new ConversionPlans.Change(mismatch, true, true, null);
    }

    /// Returns the change of a coroutine's value whose type text is unchanged, its frame being equal, but whose type
    /// is now another (a struct that became a sum type of its name): asked as a variable of the function's module
    /// named `function.variable`, or `function.result`, whose reset gives it its type's zero value.
    private ConversionPlans.Change coroutineChange(int root, int saved, Type current) {
        var savedRoot = skeleton.roots().get(root);
        var function = skeleton.schema()
                .functions()
                .get(skeleton.coroutines().get(savedRoot.owner()).function());
        var mismatch = new Mismatch.VariableTypeChanged(
                function.module(),
                function.name() + "." + Objects.requireNonNull(decisions.rootNames()[root]),
                types.savedName(saved),
                TypeMatcher.currentName(current));
        return new ConversionPlans.Change(mismatch, true, false, fillers.zero(current));
    }

    private ConversionPlans.Change hostVariableChange(SaveSkeleton.Root root, int saved, Type current) {
        var mismatch = new Mismatch.HostVariableTypeChanged(
                skeleton.hostVariables().get(root.owner()).path(),
                types.savedName(saved),
                TypeMatcher.currentName(current));
        return new ConversionPlans.Change(mismatch, true, true, null);
    }

    /// Matches the events active subscriptions of kept modules use (9.2), asking an [Mismatch.EventMissing] for
    /// each the engine lacks or whose parameter types changed.
    private void matchEvents() {
        var events = skeleton.schema().events();
        var used = new boolean[events.size()];
        for (var list : skeleton.registryLists()) {
            for (var subscription : list.subscriptions()) {
                if (decisions.keepsModule(skeleton.objects().get(subscription).owner())) {
                    used[list.event()] = true;
                }
            }
        }
        // Looked up only: the current events a saved one became.
        var taken = new HashMap<String, Integer>();
        for (var event = 0; event < events.size(); event++) {
            if (used[event]) {
                matchEvent(event, taken);
            }
        }
    }

    private void matchEvent(int event, Map<String, Integer> taken) {
        var saved = skeleton.schema().events().get(event);
        var path = saved.path();
        var reason = eventReason(event, path);
        if (reason != null) {
            var mismatch = new Mismatch.EventMissing(path, reason);
            var answer = log.ask(mismatch, CANCEL_OR_RENAME);
            if (answer.kind() != Answer.Kind.RENAME) {
                return;
            }
            path = Objects.requireNonNull(answer.name());
            var renamedReason = eventReason(event, path);
            if (renamedReason != null || taken.containsKey(path) || savedEventNamed(path)) {
                log.refuse(
                        mismatch,
                        answer,
                        renamedReason != null
                                ? "names an event that " + renamedReason
                                : "names an event the save also has, or one another event is renamed to");
                return;
            }
        }
        taken.put(path, event);
        decisions.eventPaths()[event] = path;
        decisions.handlerTypes()[event] =
                new FunctionType(Objects.requireNonNull(code.provider().eventParameterTypes(path)), BuiltinType.UNIT);
    }

    private boolean savedEventNamed(String path) {
        var known = savedEventPaths;
        if (known == null) {
            known = new HashSet<>();
            for (var event : skeleton.schema().events()) {
                known.add(event.path());
            }
            savedEventPaths = known;
        }
        return known.contains(path);
    }

    /// Returns why the current event `path` cannot take the subscriptions of the saved event `event`, or `null`.
    private @Nullable String eventReason(int event, String path) {
        var current = code.provider().eventParameterTypes(path);
        if (current == null) {
            return "is not declared";
        }
        var saved = skeleton.schema().events().get(event).parameterTypes();
        if (saved.size() != current.size()) {
            return "has other parameter types";
        }
        for (var index = 0; index < saved.size(); index++) {
            if (!types.isSame(saved.get(index), current.get(index))) {
                return "has other parameter types";
            }
        }
        return null;
    }
}
