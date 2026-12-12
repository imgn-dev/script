package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.SavedFunctionEntry;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Binds the functions a save's values refer to (milestone 7 design 7.2) by the interim exact rules of the plan:
/// a named function by module and name (B1, without renames of its own), a lambda by its enclosing function's
/// name, its fingerprint and its whole function type, a declared handler by its event and body fingerprint, those
/// of one key paired by rank in ordinal order (B2.1); a path value by B3; and always B4's capture check. Anything
/// else is a [Mismatch.FunctionMissing] that only `fail` answers.
final class FunctionBinding {

    private static final String NOT_IN_CODE = "is not in the current code";
    private static final String OTHER_TYPE = "has another type";
    private static final String CAPTURES_DIFFER = "captures differ";
    private static final char KEY_SEPARATOR = '\u0000';

    private final SavedSchema schema;
    private final CurrentCode code;
    private final Map<String, String> moduleNames;
    private final TypeMatcher types;
    private final ConversionPlans plans;
    private final Fillers fillers;
    private final MigrationLog log;

    /// Each saved function's binding, by index; `null` before it is bound or if it has none.
    private final @Nullable Bound[] bindings;

    /// The current lambdas and handlers by key, in ordinal order; built on first use. Looked up only.
    private @Nullable Map<String, List<Candidate>> currentByKey;

    /// The saved lambdas and handlers by key, in ordinal order; built on first use. Looked up only.
    private @Nullable Map<String, List<Integer>> savedByKey;

    FunctionBinding(
            SavedSchema schema,
            CurrentCode code,
            Map<String, String> moduleNames,
            TypeMatcher types,
            ConversionPlans plans,
            Fillers fillers,
            MigrationLog log) {
        this.schema = schema;
        this.code = code;
        this.moduleNames = Map.copyOf(moduleNames);
        this.types = types;
        this.plans = plans;
        this.fillers = fillers;
        this.log = log;
        this.bindings = new Bound[schema.functions().size()];
    }

    /// Binds each function of `order`, saved indices in the order values first refer to them, `walk` naming
    /// where.
    void bind(List<Integer> order, ValueWalk walk) {
        for (var function : order) {
            var entry = schema.functions().get(function);
            var reason = bindOne(function, entry);
            if (reason != null) {
                log.ask(
                        new Mismatch.FunctionMissing(
                                savedDisplay(function),
                                types.savedName(entry.type()),
                                reason,
                                walk.functionPath(function)),
                        Set.of());
            }
        }
    }

    /// Binds the saved function `function`, and returns `null`, or the reason it has no binding.
    private @Nullable String bindOne(int function, SavedFunctionEntry entry) {
        return switch (entry.kind()) {
            case SaveFormat.FUNCTION_NAMED -> bindNamed(function, entry);
            case SaveFormat.FUNCTION_GLOBAL_PATH -> bindPath(function, entry);
            default -> bindRanked(function, entry);
        };
    }

    private @Nullable String bindNamed(int function, SavedFunctionEntry entry) {
        var current = code.function(moduleOf(entry), entry.name());
        if (current == null) {
            return NOT_IN_CODE;
        }
        if (!types.isSame(entry.type(), current.type())) {
            return OTHER_TYPE;
        }
        bindings[function] =
                new Bound(current.identity(), current.type(), false, null, new int[0], new ConversionPlan[0]);
        return null;
    }

    private @Nullable String bindPath(int function, SavedFunctionEntry entry) {
        var type = code.globalFunctionType(entry.name());
        if (type == null) {
            return NOT_IN_CODE;
        }
        if (!types.isSame(entry.type(), type)) {
            return OTHER_TYPE;
        }
        var identity = FunctionIdentity.globalPath(entry.name());
        bindings[function] = new Bound(identity, type, true, null, new int[0], new ConversionPlan[0]);
        return null;
    }

    /// Binds a lambda or a handler: the current one of its key and of its rank among the saved ones of its key.
    private @Nullable String bindRanked(int function, SavedFunctionEntry entry) {
        var key = savedKey(function);
        var saved = savedByKey().getOrDefault(key, List.of());
        var current = currentByKey().getOrDefault(key, List.of());
        var rank = saved.indexOf(function);
        if (rank < 0 || rank >= current.size()) {
            return NOT_IN_CODE;
        }
        return bindCandidate(function, entry, current.get(rank));
    }

    /// Binds the saved lambda or handler `function` to `candidate`, of its key and rank.
    private @Nullable String bindCandidate(int function, SavedFunctionEntry entry, Candidate candidate) {
        if (!types.isSame(entry.type(), candidate.type())) {
            return OTHER_TYPE;
        }
        var lambda = candidate.lambda();
        if (lambda == null) {
            bindings[function] =
                    new Bound(candidate.identity(), candidate.type(), false, null, new int[0], new ConversionPlan[0]);
            return null;
        }
        return lambda.valueMethod() == null ? NOT_IN_CODE : bindCaptures(function, entry, candidate, lambda);
    }

    /// Applies B4: the saved and current captures must have equal name sets; a capture whose type changed converts
    /// as a field of the lambda.
    private @Nullable String bindCaptures(
            int function, SavedFunctionEntry entry, Candidate candidate, ModuleStateSchema.Lambda lambda) {
        var saved = entry.captures();
        var current = lambda.captures();
        if (saved.size() != current.size()) {
            return CAPTURES_DIFFER;
        }
        var captureOf = new int[saved.size()];
        for (var index = 0; index < saved.size(); index++) {
            captureOf[index] = captureIndex(current, saved.get(index).name());
            if (captureOf[index] < 0) {
                return CAPTURES_DIFFER;
            }
        }
        var capturePlans = new ConversionPlan[saved.size()];
        for (var index = 0; index < saved.size(); index++) {
            var capture = saved.get(index);
            var currentType = current.get(captureOf[index]).type();
            var change = new ConversionPlans.Change(
                    new Mismatch.FieldTypeChanged(
                            savedDisplay(function),
                            capture.name(),
                            types.savedName(capture.type()),
                            TypeMatcher.currentName(currentType)),
                    true,
                    false,
                    fillers.zero(currentType));
            capturePlans[index] = plans.holder(capture.type(), currentType, change);
        }
        bindings[function] = new Bound(candidate.identity(), candidate.type(), false, lambda, captureOf, capturePlans);
        return null;
    }

    private static int captureIndex(List<ModuleStateSchema.Capture> captures, String name) {
        for (var index = 0; index < captures.size(); index++) {
            if (captures.get(index).name().equals(name)) {
                return index;
            }
        }
        return -1;
    }

    /// Returns the binding of the saved function `function`, or `null` if it has none.
    @Nullable
    Bound bound(int function) {
        return bindings[function];
    }

    /// Returns the installation constant, or path value, of the function the saved function `function` binds to.
    FunctionValue constantValue(int function) {
        var bound = bindings[function];
        if (bound == null) {
            throw new IllegalStateException("an unbound function: " + savedDisplay(function));
        }
        return bound.path()
                ? code.provider().pathValue(bound.identity().name())
                : code.provider().constantValue(bound.identity());
    }

    /// Returns an unavailable value of the saved function `function` (B5), of the current type `type`, with the
    /// descriptions a later save writes again: its own, then its enclosing functions', innermost first.
    FunctionValue unavailableValue(int function, Type type) {
        var chain = new ArrayList<SavedFunction>();
        chain.add(describe(function, (FunctionType) type));
        var entry = schema.functions().get(function);
        while (entry.kind() == SaveFormat.FUNCTION_LAMBDA) {
            var enclosing = entry.enclosing();
            entry = schema.functions().get(enclosing);
            // An enclosing function whose type the code no longer has is described without parameters.
            var current = types.currentOf(entry.type()) instanceof FunctionType functionType
                    ? functionType
                    : new FunctionType(List.of(), BuiltinType.UNIT);
            chain.add(describe(enclosing, current));
        }
        return code.provider().unavailableValue(chain);
    }

    private SavedFunction describe(int function, FunctionType type) {
        var entry = schema.functions().get(function);
        var captures = new ArrayList<ModuleStateSchema.Capture>();
        for (var capture : entry.captures()) {
            // A capture whose type the code no longer has is left out: no value holds it (B5).
            var current = types.currentOf(capture.type());
            if (current != null) {
                captures.add(new ModuleStateSchema.Capture(capture.name(), current));
            }
        }
        return new SavedFunction(savedIdentity(function), type, captures, entry.bodyFingerprint());
    }

    /// Returns the identity of the saved function `function`, its module renamed.
    private FunctionIdentity savedIdentity(int function) {
        var chain = new ArrayList<SavedFunctionEntry>();
        for (var index = function; index != SavedFunctionEntry.NO_ENCLOSING; ) {
            var entry = schema.functions().get(index);
            chain.add(entry);
            index = entry.kind() == SaveFormat.FUNCTION_LAMBDA ? entry.enclosing() : SavedFunctionEntry.NO_ENCLOSING;
        }
        var outermost = chain.getLast();
        var identity = switch (outermost.kind()) {
            case SaveFormat.FUNCTION_GLOBAL_PATH -> FunctionIdentity.globalPath(outermost.name());
            case SaveFormat.FUNCTION_HANDLER ->
                new FunctionIdentity(
                        moduleOf(outermost),
                        FunctionIdentity.Kind.HANDLER,
                        outermost.name(),
                        null,
                        outermost.ordinal(),
                        0);
            default -> FunctionIdentity.function(moduleOf(outermost), outermost.name());
        };
        for (var index = chain.size() - 2; index >= 0; index--) {
            var lambda = chain.get(index);
            identity = FunctionIdentity.lambda(identity, lambda.ordinal(), lambda.fingerprint());
        }
        return identity;
    }

    /// Returns how messages name the saved function `function`: its module, then its enclosing functions'
    /// names and its own, joined by `.`.
    String savedDisplay(int function) {
        var entry = schema.functions().get(function);
        return entry.kind() == SaveFormat.FUNCTION_GLOBAL_PATH
                ? entry.name()
                : moduleOf(entry) + "." + savedIdentity(function).displayText();
    }

    private String moduleOf(SavedFunctionEntry entry) {
        return moduleNames.getOrDefault(entry.module(), entry.module());
    }

    private String savedKey(int function) {
        var entry = schema.functions().get(function);
        if (entry.kind() == SaveFormat.FUNCTION_HANDLER) {
            return key(moduleOf(entry), entry.name(), entry.bodyFingerprint());
        }
        var enclosing = savedIdentity(function).enclosing();
        var enclosingText = enclosing == null ? "" : enclosing.displayText();
        return key(moduleOf(entry), enclosingText, entry.fingerprint());
    }

    private static String key(String module, String scope, long fingerprint) {
        return module + KEY_SEPARATOR + scope + KEY_SEPARATOR + fingerprint;
    }

    private Map<String, List<Integer>> savedByKey() {
        var known = savedByKey;
        if (known != null) {
            return known;
        }
        // In insertion order, iterated only to sort each list.
        var byKey = new LinkedHashMap<String, List<Integer>>();
        for (var function = 0; function < schema.functions().size(); function++) {
            var kind = schema.functions().get(function).kind();
            if (kind == SaveFormat.FUNCTION_LAMBDA || kind == SaveFormat.FUNCTION_HANDLER) {
                byKey.computeIfAbsent(savedKey(function), _ -> new ArrayList<>())
                        .add(function);
            }
        }
        for (var list : byKey.values()) {
            list.sort(Comparator.comparingInt(
                    function -> schema.functions().get(function).ordinal()));
        }
        savedByKey = byKey;
        return byKey;
    }

    private Map<String, List<Candidate>> currentByKey() {
        var known = currentByKey;
        if (known != null) {
            return known;
        }
        // In insertion order, iterated only to sort each list.
        var byKey = new LinkedHashMap<String, List<Candidate>>();
        for (var module : code.modules()) {
            for (var lambda : module.lambdas()) {
                var identity = lambda.identity();
                var enclosing = Objects.requireNonNull(identity.enclosing(), "a lambda's enclosing function");
                var key = key(identity.module(), enclosing.displayText(), identity.fingerprint());
                byKey.computeIfAbsent(key, _ -> new ArrayList<>()).add(new Candidate(identity, lambda.type(), lambda));
            }
            for (var handler : module.handlers()) {
                var identity = handler.identity();
                var key = key(identity.module(), identity.name(), handler.bodyFingerprint());
                byKey.computeIfAbsent(key, _ -> new ArrayList<>()).add(new Candidate(identity, handler.type(), null));
            }
        }
        for (var list : byKey.values()) {
            list.sort(Comparator.comparingInt(candidate -> candidate.identity().ordinal()));
        }
        currentByKey = byKey;
        return byKey;
    }

    /// The current function a saved one binds to: its identity and function type, whether it is a path value, the
    /// current lambda for a lambda, and per saved capture, the current capture it becomes and its plan.
    static final class Bound {

        private final FunctionIdentity identity;
        private final FunctionType type;
        private final boolean path;
        private final ModuleStateSchema.@Nullable Lambda lambda;
        private final int[] captureOf;
        private final ConversionPlan[] capturePlans;

        Bound(
                FunctionIdentity identity,
                FunctionType type,
                boolean path,
                ModuleStateSchema.@Nullable Lambda lambda,
                int[] captureOf,
                ConversionPlan[] capturePlans) {
            this.identity = identity;
            this.type = type;
            this.path = path;
            this.lambda = lambda;
            this.captureOf = captureOf;
            this.capturePlans = capturePlans;
        }

        FunctionIdentity identity() {
            return identity;
        }

        FunctionType type() {
            return type;
        }

        boolean path() {
            return path;
        }

        ModuleStateSchema.@Nullable Lambda lambda() {
            return lambda;
        }

        int[] captureOf() {
            return captureOf;
        }

        ConversionPlan[] capturePlans() {
            return capturePlans;
        }
    }

    /// A current lambda or handler that a saved one may bind to.
    ///
    /// @param identity its identity
    /// @param type its function type
    /// @param lambda the lambda; `null` for a handler
    private record Candidate(FunctionIdentity identity, FunctionType type, ModuleStateSchema.@Nullable Lambda lambda) {}
}
