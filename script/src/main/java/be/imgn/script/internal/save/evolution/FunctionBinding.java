package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.SavedFunctionEntry;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Binds the functions a save's values refer to (milestone 7 design 7.2), each with the enclosing functions it
/// needs, outermost first, in the order the walk of the restored values first meets them:
///
/// - **B1.** A named function, method or operator by module and name, its type the same; a method or operator of
///   a renamed type under the type's new name ([NamedFunctions]). Otherwise a [Mismatch.FunctionMissing], asked
///   also for a named function no value holds that saved lambdas need as their enclosing function.
/// - **B2.** The lambdas of each bound enclosing function, and the declared handlers of one event in one module,
///   as one [SiblingAssignment]; a substitution is a [Mismatch.LambdaSubstituted]; a lambda follows its
///   enclosing function's binding, and one whose enclosing function is unbound has none.
/// - **B3.** A path value by its path and type.
/// - **B4.** A lambda paired by fingerprint binds only with the same capture names; a capture whose type changed
///   converts as a field of the lambda.
/// - **B6.** A [Mismatch.FunctionMissing] accepts `rename` (a named function, its lambdas following), `rebind`
///   (to a named function of the same type), `unavailable` and `cancel`.
/// - **B7.** Every binding of a value is to a function of exactly the saved type.
///
/// A function no value holds is asked about only if it is a named function enclosing saved lambdas; lambdas and
/// handlers that only enclose others are never asked about, the lambdas inside them are.
final class FunctionBinding {

    private static final String NOT_IN_CODE = "is not in the current code";
    private static final String OTHER_TYPE = "has another type";
    private static final String CAPTURES_DIFFER = "captures differ";
    private static final char KEY_SEPARATOR = '\u0000';

    private static final Set<Answer.Kind> NAMED_ANSWERS =
            Set.of(Answer.Kind.RENAME, Answer.Kind.REBIND, Answer.Kind.UNAVAILABLE, Answer.Kind.CANCEL);
    private static final Set<Answer.Kind> OTHER_ANSWERS =
            Set.of(Answer.Kind.REBIND, Answer.Kind.UNAVAILABLE, Answer.Kind.CANCEL);
    private static final Set<Answer.Kind> SUBSTITUTION_ANSWERS = Set.of(Answer.Kind.ACCEPT, Answer.Kind.UNAVAILABLE);

    private final CurrentCode code;
    private final TypeMatcher types;
    private final ConversionPlans plans;
    private final Fillers fillers;
    private final MigrationLog log;
    private final SavedFunctions saved;
    private final NamedFunctions named;

    /// Each saved function's binding for its values, by index; `null` before it is bound or if it has none.
    private final @Nullable Bound[] bindings;

    /// Each saved function's current function as the enclosing function of saved lambdas; `null` if none.
    private final @Nullable FunctionIdentity[] enclosingTargets;

    /// Whether values of the restored state hold each saved function.
    private final boolean[] valued;

    private final boolean[] visited;

    /// Each saved lambda's and handler's position among its siblings, once their assignment is made.
    private final int[] positions;

    /// The assignment of the lambdas of each saved function, by its index; made on first use.
    private final @Nullable Siblings[] lambdaAssignments;

    /// The assignment of the handlers of each event of a module, by the index of the first saved one; made on
    /// first use. Looked up only.
    private final Map<Integer, Siblings> handlerAssignments = new HashMap<>();

    /// The walk of the values bound, whose paths name the functions in mismatches; set by
    /// [#bind(List, ValueWalk)].
    private @Nullable ValueWalk valueWalk;

    /// The last unavailable value made of each saved function, by index, and the current type it was made for.
    private final @Nullable FunctionValue[] unavailableValues;

    private final @Nullable Type[] unavailableTypes;

    /// The description of each saved function as an enclosing function of an unavailable value, then of its own
    /// enclosing functions, innermost first; made once per function, so that the values of many lambdas of one
    /// chain describe it once ([#enclosingChain(int)]).
    private final List<@Nullable List<SavedFunction>> enclosingChains;

    FunctionBinding(
            SavedSchema schema,
            CurrentCode code,
            Map<String, String> moduleNames,
            TypeMatcher types,
            ConversionPlans plans,
            Fillers fillers,
            MigrationLog log) {
        this.code = code;
        this.types = types;
        this.plans = plans;
        this.fillers = fillers;
        this.log = log;
        this.saved = new SavedFunctions(schema, Map.copyOf(moduleNames));
        var count = schema.functions().size();
        this.bindings = new Bound[count];
        this.enclosingTargets = new FunctionIdentity[count];
        this.valued = new boolean[count];
        this.visited = new boolean[count];
        this.lambdaAssignments = new Siblings[count];
        this.positions = new int[count];
        this.unavailableValues = new FunctionValue[count];
        this.unavailableTypes = new Type[count];
        this.enclosingChains = new ArrayList<>(count);
        for (var index = 0; index < count; index++) {
            enclosingChains.add(null);
        }
        this.named = new NamedFunctions(saved, code, types, this::sameType);
    }

    /// Binds each function of `order`, saved indices in the order values first refer to them, with the enclosing
    /// functions each needs, outermost first; `walk` names where values are held.
    void bind(List<Integer> order, ValueWalk walk) {
        this.valueWalk = walk;
        for (var function : order) {
            valued[function] = true;
        }
        var unvisited = new ArrayList<Integer>();
        for (var function : order) {
            // The links not visited yet are the innermost of the chain: each is visited once in all.
            unvisited.clear();
            for (var link = function;
                    link != SavedFunctionEntry.NO_ENCLOSING && !visited[link];
                    link = enclosingOf(link)) {
                visited[link] = true;
                unvisited.add(link);
            }
            SaveWork.charge(unvisited.size() + 1L);
            for (var position = unvisited.size() - 1; position >= 0; position--) {
                resolve(unvisited.get(position), function);
            }
        }
        for (var function : order) {
            // Every function value has a binding, or the restore fails: never a value of no function.
            if (bindings[function] == null && !log.hasUnresolved()) {
                throw new IllegalStateException("the function '" + saved.display(function) + "' has no binding");
            }
        }
    }

    private int enclosingOf(int function) {
        var entry = saved.entry(function);
        return entry.kind() == SaveFormat.FUNCTION_LAMBDA ? entry.enclosing() : SavedFunctionEntry.NO_ENCLOSING;
    }

    private ValueWalk walk() {
        return Objects.requireNonNull(valueWalk, "the walk of the values bound");
    }

    /// Resolves the saved function `function`, which a value of the saved function `heldAs` needs: that value's
    /// path names it in a mismatch.
    private void resolve(int function, int heldAs) {
        switch (saved.entry(function).kind()) {
            case SaveFormat.FUNCTION_NAMED -> resolveNamed(function, heldAs);
            case SaveFormat.FUNCTION_GLOBAL_PATH -> resolvePath(function, heldAs);
            case SaveFormat.FUNCTION_HANDLER -> resolveHandler(function, heldAs);
            default -> resolveLambda(function, heldAs);
        }
    }

    private void resolveNamed(int function, int heldAs) {
        // The module initialiser encloses top-level lambdas, but no value denotes it.
        if (valued[function]
                && NamedFunctions.isInitializer(saved.entry(function).name())) {
            askMissing(function, NOT_IN_CODE, heldAs);
            return;
        }
        var current = named.find(function);
        if (current == null) {
            askMissing(function, named.namesake(function) == null ? NOT_IN_CODE : OTHER_TYPE, heldAs);
        } else {
            bindNamed(function, current);
        }
    }

    private void bindNamed(int function, ModuleStateSchema.NamedFunction current) {
        enclosingTargets[function] = current.identity();
        if (valued[function]) {
            bindings[function] = Bound.function(current.identity());
        }
    }

    /// B3: binds a path value to the VM's value of its path, if a function of the same type is there.
    private void resolvePath(int function, int heldAs) {
        var entry = saved.entry(function);
        var type = code.globalFunctionType(entry.name());
        if (type == null) {
            askMissing(function, NOT_IN_CODE, heldAs);
        } else if (!sameType(function, entry.type(), type)) {
            askMissing(function, OTHER_TYPE, heldAs);
        } else {
            bindings[function] = Bound.path(FunctionIdentity.globalPath(entry.name()));
        }
    }

    /// Binds a declared handler, which only encloses saved lambdas, among the handlers of its event and module.
    private void resolveHandler(int function, int heldAs) {
        // A declared handler encloses saved lambdas, but no value denotes it.
        if (valued[function]) {
            askMissing(function, NOT_IN_CODE, heldAs);
            return;
        }
        var siblings = handlerAssignments.computeIfAbsent(
                saved.handlersLike(function).getFirst(), _ -> handlerSiblings(function));
        var position = positions[function];
        var current = siblings.partnerOf(position);
        if (current != null && accepts(function, siblings.kindOf(position), current)) {
            enclosingTargets[function] = current;
        }
    }

    private Siblings handlerSiblings(int function) {
        var entry = saved.entry(function);
        var savedHandlers = saved.handlersLike(function);
        var current = code.handlers(saved.moduleOf(entry), entry.name());
        var sides = new HandlerSides(savedHandlers, current);
        var identities = new ArrayList<FunctionIdentity>();
        current.forEach(handler -> identities.add(handler.identity()));
        numberPositions(savedHandlers);
        return new Siblings(identities, List.of(), SiblingAssignment.of(sides));
    }

    /// Binds a lambda among the lambdas of the function its enclosing function binds to (B2, B4).
    private void resolveLambda(int function, int heldAs) {
        var enclosing = saved.entry(function).enclosing();
        var target = enclosingTargets[enclosing];
        if (target == null) {
            askIfValued(function, NOT_IN_CODE, heldAs);
            return;
        }
        var siblings = lambdaSiblings(enclosing, target);
        var position = positions[function];
        var current = siblings.partnerOf(position);
        if (current == null) {
            var reason = siblings.assignment().hasFingerprintOfAnotherType(position) ? OTHER_TYPE : NOT_IN_CODE;
            askIfValued(function, reason, heldAs);
            return;
        }
        var lambda = siblings.lambdaOf(position);
        if (!sameCaptureNames(saved.entry(function), lambda)) {
            askIfValued(function, CAPTURES_DIFFER, heldAs);
        } else if (accepts(function, siblings.kindOf(position), current)) {
            enclosingTargets[function] = current;
            if (valued[function]) {
                bindCaptures(function, lambda);
            }
        }
    }

    private Siblings lambdaSiblings(int enclosing, FunctionIdentity target) {
        var known = lambdaAssignments[enclosing];
        if (known != null) {
            return known;
        }
        var savedLambdas = saved.lambdasIn(enclosing);
        var current = code.lambdasIn(target);
        var identities = new ArrayList<FunctionIdentity>();
        current.forEach(lambda -> identities.add(lambda.identity()));
        numberPositions(savedLambdas);
        var siblings = new Siblings(identities, current, SiblingAssignment.of(new LambdaSides(savedLambdas, current)));
        lambdaAssignments[enclosing] = siblings;
        return siblings;
    }

    private void numberPositions(List<Integer> siblings) {
        for (var position = 0; position < siblings.size(); position++) {
            positions[siblings.get(position)] = position;
        }
    }

    /// Returns whether the saved function `function` binds to its partner `current`: at once if they were paired
    /// exactly, else if the migration accepts the substitution; `unavailable` makes its values unavailable.
    private boolean accepts(int function, SiblingAssignment.Kind kind, FunctionIdentity current) {
        if (kind == SiblingAssignment.Kind.EXACT) {
            return true;
        }
        var mismatch = new Mismatch.LambdaSubstituted(
                SavedFunctions.substitutionText(saved.identityOf(function)),
                SavedFunctions.substitutionText(current),
                kind == SiblingAssignment.Kind.UNIQUE);
        var answer = log.ask(mismatch, SUBSTITUTION_ANSWERS);
        if (answer.kind() == Answer.Kind.UNAVAILABLE && valued[function]) {
            bindings[function] = Bound.unavailable(false);
        }
        return answer.kind() == Answer.Kind.ACCEPT;
    }

    /// B4: the saved and current captures must have equal name sets, whatever the fingerprints say.
    private static boolean sameCaptureNames(SavedFunctionEntry entry, ModuleStateSchema.Lambda lambda) {
        var saved = entry.captures();
        if (saved.size() != lambda.captures().size()) {
            return false;
        }
        for (var capture : saved) {
            if (captureIndex(lambda.captures(), capture.name()) < 0) {
                return false;
            }
        }
        return true;
    }

    /// Binds the values of the saved lambda `function` to `lambda`, each capture converting as a field of the
    /// lambda whose type changed (B4).
    private void bindCaptures(int function, ModuleStateSchema.Lambda lambda) {
        var captures = saved.entry(function).captures();
        var current = lambda.captures();
        var captureOf = new int[captures.size()];
        var capturePlans = new ConversionPlan[captures.size()];
        for (var index = 0; index < captures.size(); index++) {
            var capture = captures.get(index);
            captureOf[index] = captureIndex(current, capture.name());
            var currentType = current.get(captureOf[index]).type();
            var change = new ConversionPlans.Change(
                    new Mismatch.FieldTypeChanged(
                            saved.display(function),
                            capture.name(),
                            types.savedName(capture.type()),
                            TypeMatcher.currentName(currentType)),
                    true,
                    false,
                    fillers.zero(currentType));
            capturePlans[index] = plans.holder(capture.type(), currentType, change);
        }
        bindings[function] = Bound.ofLambda(lambda.identity(), lambda, captureOf, capturePlans);
    }

    private static int captureIndex(List<ModuleStateSchema.Capture> captures, String name) {
        for (var index = 0; index < captures.size(); index++) {
            if (captures.get(index).name().equals(name)) {
                return index;
            }
        }
        return -1;
    }

    private void askIfValued(int function, String reason, int heldAs) {
        if (valued[function]) {
            askMissing(function, reason, heldAs);
        }
    }

    /// Asks a [Mismatch.FunctionMissing] for the saved function `function`, and carries out the answer (B6).
    private void askMissing(int function, String reason, int heldAs) {
        var entry = saved.entry(function);
        var mismatch = new Mismatch.FunctionMissing(
                saved.display(function), types.savedName(entry.type()), reason, walk().functionPath(heldAs));
        var answer = log.ask(mismatch, entry.kind() == SaveFormat.FUNCTION_NAMED ? NAMED_ANSWERS : OTHER_ANSWERS);
        switch (answer.kind()) {
            case RENAME -> rename(function, mismatch, answer);
            case REBIND -> rebind(function, mismatch, answer);
            case UNAVAILABLE -> bindIfValued(function, Bound.unavailable(false));
            case CANCEL -> bindIfValued(function, Bound.unavailable(true));
            default -> {
                // Failed: the mismatch is unresolved.
            }
        }
    }

    private void bindIfValued(int function, Bound bound) {
        if (valued[function]) {
            bindings[function] = bound;
        }
    }

    /// Binds the saved named function `function` to the current one of its module the answer names, which the
    /// lambdas inside it follow (R2-S5).
    private void rename(int function, Mismatch mismatch, Answer answer) {
        var name = Objects.requireNonNull(answer.name());
        var refusal = named.renameRefusal(function, name);
        if (refusal != null) {
            log.refuse(mismatch, answer, refusal);
            return;
        }
        named.markRenamed(function, name);
        bindNamed(function, Objects.requireNonNull(named.current(function, name)));
    }

    /// Binds the values of the saved function `function` to the named function the answer names, of the same
    /// type; a lambda's captures are dropped. The lambdas inside it do not follow.
    private void rebind(int function, Mismatch mismatch, Answer answer) {
        var module = Objects.requireNonNull(answer.module());
        var name = Objects.requireNonNull(answer.name());
        var refusal = named.rebindRefusal(function, module, name, valued[function]);
        if (refusal != null) {
            log.refuse(mismatch, answer, refusal);
            return;
        }
        var target = Objects.requireNonNull(code.function(module, name));
        bindIfValued(function, Bound.function(target.identity()));
    }

    /// Returns whether the saved type `savedType` of the saved function `function` is `current`: by name, for
    /// a function values hold, whose types the matcher resolved and asked about (B7); without asking, for one
    /// that only encloses saved lambdas.
    private boolean sameType(int function, int savedType, Type current) {
        // Either way the comparison asks nothing: the matcher asked about the types of the functions values hold.
        return types.isSame(savedType, current);
    }

    /// Returns the binding of the saved function `function`, or `null` if it has none.
    @Nullable
    Bound bound(int function) {
        return bindings[function];
    }

    /// Returns whether the values of the saved function `function` are cancelled where they are handlers of
    /// subscriptions (B6).
    boolean isCancelled(int function) {
        var bound = bindings[function];
        return bound != null && bound.outcome() == Outcome.CANCELLED;
    }

    /// Returns a value of the saved function `function`, which has a binding, without captures: the
    /// installation constant of a named function or of a lambda without captures, a path value, or an
    /// unavailable value of the current type `type` (B5, B6), the saved type's if `null`.
    FunctionValue valueWithoutCaptures(int function, @Nullable Type type) {
        var bound = bindings[function];
        if (bound == null) {
            throw new IllegalStateException("an unbound function: " + saved.display(function));
        }
        return switch (bound.outcome()) {
            case FUNCTION -> code.provider().constantValue(bound.identity());
            case PATH -> code.provider().pathValue(bound.identity().name());
            default -> unavailableValue(function, type != null ? type : currentTypeOf(function));
        };
    }

    private Type currentTypeOf(int function) {
        var type = types.currentOf(saved.entry(function).type());
        if (type == null) {
            throw new IllegalStateException("the type of an unavailable function has no current type");
        }
        return type;
    }

    /// Returns an unavailable value of the saved function `function` (B5), of the current type `type`, with the
    /// descriptions a later save writes again: its own, then its enclosing functions', innermost first. Made once
    /// per function and type, every value of them sharing it.
    FunctionValue unavailableValue(int function, Type type) {
        var known = unavailableValues[function];
        if (known != null && type.equals(unavailableTypes[function])) {
            return known;
        }
        var value = newUnavailableValue(function, type);
        unavailableTypes[function] = type;
        unavailableValues[function] = value;
        return value;
    }

    private FunctionValue newUnavailableValue(int function, Type type) {
        var chain = new ArrayList<SavedFunction>();
        chain.add(describe(function, (FunctionType) type));
        var entry = saved.entry(function);
        if (entry.kind() == SaveFormat.FUNCTION_LAMBDA) {
            chain.addAll(enclosingChain(entry.enclosing()));
        }
        SaveWork.charge(chain.size());
        return code.provider().unavailableValue(chain);
    }

    /// Returns the descriptions of the saved function `function` as the enclosing function of an unavailable
    /// value, then of its enclosing functions, innermost first: made once per function, from its enclosing
    /// function's, with a work list (a chain is at most [be.imgn.script.internal.layout.Limits#MAX_SOURCE_NESTING]
    /// lambdas deep, V4).
    private List<SavedFunction> enclosingChain(int function) {
        var pending = new ArrayDeque<Integer>();
        var next = function;
        while (enclosingChains.get(next) == null) {
            pending.push(next);
            var entry = saved.entry(next);
            if (entry.kind() != SaveFormat.FUNCTION_LAMBDA) {
                break;
            }
            next = entry.enclosing();
        }
        while (!pending.isEmpty()) {
            var described = pending.pop();
            var entry = saved.entry(described);
            // An enclosing function whose type the code no longer has is described without parameters.
            var current = types.currentOf(entry.type()) instanceof FunctionType functionType
                    ? functionType
                    : new FunctionType(List.of(), BuiltinType.UNIT);
            var chain = new ArrayList<SavedFunction>();
            chain.add(describe(described, current));
            if (entry.kind() == SaveFormat.FUNCTION_LAMBDA) {
                chain.addAll(Objects.requireNonNull(enclosingChains.get(entry.enclosing())));
            }
            SaveWork.charge(chain.size());
            enclosingChains.set(described, List.copyOf(chain));
        }
        return Objects.requireNonNull(enclosingChains.get(function));
    }

    private SavedFunction describe(int function, FunctionType type) {
        var entry = saved.entry(function);
        var captures = new ArrayList<ModuleStateSchema.Capture>();
        SaveWork.charge(entry.captures().size() + 1L);
        for (var capture : entry.captures()) {
            // A capture whose type the code no longer has is left out: no value holds it (B5).
            var current = types.currentOf(capture.type());
            if (current != null) {
                captures.add(new ModuleStateSchema.Capture(capture.name(), current));
            }
        }
        return new SavedFunction(saved.identityOf(function), type, captures, entry.bodyFingerprint());
    }

    /// Returns how messages name the saved function `function`.
    String savedDisplay(int function) {
        return saved.display(function);
    }

    /// The key of a function `name` of the module `module` among renames.
    static String key(String module, String name) {
        return module + KEY_SEPARATOR + name;
    }

    /// What a saved function's values become.
    enum Outcome {
        /// The installation constant or the slot of a current function.
        FUNCTION,
        /// The VM's value of a global path (B3).
        PATH,
        /// An unavailable value (B5).
        UNAVAILABLE,
        /// Cancelled where they are handlers of subscriptions, unavailable elsewhere (B6).
        CANCELLED
    }

    /// The binding of a saved function's values: what they become, the current function for [Outcome#FUNCTION]
    /// and [Outcome#PATH], the current lambda for a lambda whose values keep their captures, and per saved
    /// capture, the current capture it becomes and its plan.
    static final class Bound {

        private final Outcome outcome;
        private final @Nullable FunctionIdentity identity;
        private final ModuleStateSchema.@Nullable Lambda lambda;
        private final int[] captureOf;
        private final ConversionPlan[] capturePlans;

        private Bound(
                Outcome outcome,
                @Nullable FunctionIdentity identity,
                ModuleStateSchema.@Nullable Lambda lambda,
                int[] captureOf,
                ConversionPlan[] capturePlans) {
            this.outcome = outcome;
            this.identity = identity;
            this.lambda = lambda;
            this.captureOf = captureOf;
            this.capturePlans = capturePlans;
        }

        static Bound function(FunctionIdentity identity) {
            return new Bound(Outcome.FUNCTION, identity, null, new int[0], new ConversionPlan[0]);
        }

        static Bound path(FunctionIdentity identity) {
            return new Bound(Outcome.PATH, identity, null, new int[0], new ConversionPlan[0]);
        }

        static Bound ofLambda(
                FunctionIdentity identity,
                ModuleStateSchema.Lambda lambda,
                int[] captureOf,
                ConversionPlan[] capturePlans) {
            return new Bound(Outcome.FUNCTION, identity, lambda, captureOf, capturePlans);
        }

        static Bound unavailable(boolean cancelled) {
            return new Bound(
                    cancelled ? Outcome.CANCELLED : Outcome.UNAVAILABLE, null, null, new int[0], new ConversionPlan[0]);
        }

        Outcome outcome() {
            return outcome;
        }

        /// Returns the current function of a binding to one.
        FunctionIdentity identity() {
            return Objects.requireNonNull(identity, "the identity of a binding to no function");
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

    /// One assignment of saved functions to current ones, which numbers the saved ones by their position: the
    /// current ones' identities and, for lambdas, the current lambdas, in source order, and the assignment.
    private record Siblings(
            List<FunctionIdentity> current, List<ModuleStateSchema.Lambda> lambdas, SiblingAssignment assignment) {

        @Nullable
        FunctionIdentity partnerOf(int position) {
            var partner = assignment.partner(position);
            return partner < 0 ? null : current.get(partner);
        }

        SiblingAssignment.Kind kindOf(int position) {
            return assignment.kind(position);
        }

        ModuleStateSchema.Lambda lambdaOf(int position) {
            return lambdas.get(assignment.partner(position));
        }
    }

    /// The sides of the assignment of the saved lambdas of one function to the current ones.
    private final class LambdaSides implements SiblingAssignment.Sides {

        private final List<Integer> savedLambdas;
        private final List<ModuleStateSchema.Lambda> current;

        LambdaSides(List<Integer> savedLambdas, List<ModuleStateSchema.Lambda> current) {
            this.savedLambdas = savedLambdas;
            this.current = current;
        }

        @Override
        public int savedCount() {
            return savedLambdas.size();
        }

        @Override
        public int currentCount() {
            return current.size();
        }

        @Override
        public long savedFingerprint(int index) {
            return saved.entry(savedLambdas.get(index)).fingerprint();
        }

        @Override
        public long currentFingerprint(int index) {
            return current.get(index).identity().fingerprint();
        }

        @Override
        public boolean needsSlot(int index) {
            return valued[savedLambdas.get(index)];
        }

        @Override
        public boolean hasSlot(int index) {
            return current.get(index).valueMethod() != null;
        }

        @Override
        public boolean sameType(int savedIndex, int currentIndex) {
            var function = savedLambdas.get(savedIndex);
            return FunctionBinding.this.sameType(
                    function,
                    saved.entry(function).type(),
                    current.get(currentIndex).type());
        }

        @Override
        public boolean sameCaptures(int savedIndex, int currentIndex) {
            var function = savedLambdas.get(savedIndex);
            var captures = saved.entry(function).captures();
            var currentCaptures = current.get(currentIndex).captures();
            if (captures.size() != currentCaptures.size()) {
                return false;
            }
            for (var capture : captures) {
                var index = captureIndex(currentCaptures, capture.name());
                if (index < 0
                        || !FunctionBinding.this.sameType(
                                function,
                                capture.type(),
                                currentCaptures.get(index).type())) {
                    return false;
                }
            }
            return true;
        }
    }

    /// The sides of the assignment of the saved declared handlers of one event in one module to the current
    /// ones: their body fingerprints, no captures, no values.
    private final class HandlerSides implements SiblingAssignment.Sides {

        private final List<Integer> savedHandlers;
        private final List<ModuleStateSchema.Handler> current;

        HandlerSides(List<Integer> savedHandlers, List<ModuleStateSchema.Handler> current) {
            this.savedHandlers = savedHandlers;
            this.current = current;
        }

        @Override
        public int savedCount() {
            return savedHandlers.size();
        }

        @Override
        public int currentCount() {
            return current.size();
        }

        @Override
        public long savedFingerprint(int index) {
            return saved.entry(savedHandlers.get(index)).bodyFingerprint();
        }

        @Override
        public long currentFingerprint(int index) {
            return current.get(index).bodyFingerprint();
        }

        @Override
        public boolean needsSlot(int index) {
            return false;
        }

        @Override
        public boolean hasSlot(int index) {
            return false;
        }

        @Override
        public boolean sameType(int savedIndex, int currentIndex) {
            var function = savedHandlers.get(savedIndex);
            return FunctionBinding.this.sameType(
                    function,
                    saved.entry(function).type(),
                    current.get(currentIndex).type());
        }

        @Override
        public boolean sameCaptures(int savedIndex, int currentIndex) {
            return true;
        }
    }
}
