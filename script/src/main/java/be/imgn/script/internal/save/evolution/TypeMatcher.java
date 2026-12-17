package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.save.SavedType;
import be.imgn.script.internal.save.SavedTypeNames;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Matches the types of a save's schema to current types (milestone 7 design 9.1, X1, X3): named types by name,
/// after the renames of their modules and their own (9.4), which [#resolveNamedTypes(boolean[])] asks for; every
/// other type structurally. Every walk of saved types has an explicit work list: a hostile schema may nest
/// collections without bound.
final class TypeMatcher {

    /// The most nodes of a saved type written out as a tree that [#currentOf(int)] describes, unless the current
    /// code has a wider type: a type written in a source is far smaller, and a larger one is a type the code no
    /// longer has (plan amendment 132).
    static final long DESCRIBED_NODES = 1_024;

    private static final Set<Answer.Kind> RENAME_OR_DROP = Set.of(Answer.Kind.RENAME, Answer.Kind.DROP);

    private static final byte UNKNOWN = 0;
    private static final byte MENTIONS_NONE = 1;
    private static final byte MENTIONS = 2;

    private final SavedSchema schema;
    private final CurrentCode code;
    private final Map<String, String> moduleNames;
    private final MigrationLog log;

    /// Each saved named type's current type, by index; `null` before it is resolved or if it has none.
    private final @Nullable Type[] targets;

    /// Whether each saved named type was asked about as a [Mismatch.TypeMissing] and has no current type.
    private final boolean[] missing;

    /// Whether each missing saved named type is gone: its [Mismatch.TypeMissing] was answered `drop`, so the
    /// holders of its values are asked about their own type changes (milestone 7 plan, amendment 55).
    private final boolean[] gone;

    /// Whether each saved type mentions a missing type that is not gone, and one that is, once found: the walks
    /// of [#mentionsMissing(int)] and [#mentionsGone(int)], made after the named types are resolved.
    private final byte[] mentionsMissing;

    private final byte[] mentionsGone;

    /// The name each saved named type has in the current code before any rename of its own, once found.
    private final @Nullable String[] currentNames;

    /// The name of each saved type, as messages give it, once built.
    private final @Nullable String[] savedNames;

    /// The nodes of each saved type written out as a tree ([CurrentCode#nodesOf(Type)]), once counted, at most
    /// one more than [#describedNodes()]; 0 before. A schema's structural types may share their
    /// components, so that a type of a few bytes may stand for a tree of billions of nodes.
    private final long[] nodes;

    /// The type [#currentOf(int)] returned for each saved type, once asked; whether it was asked.
    private final @Nullable Type[] currentTypes;

    private final boolean[] currentKnown;

    /// How well a saved type's values fit a current type.
    enum Fit {
        /// The same type, by name: the values convert by the type's plan.
        SAME,
        /// A widening without a hook (X3): `string` to `string?`, `i32` to `i64`, a Java type to its nullable form or
        /// a declared supertype.
        WIDENED,
        /// Another type: the holder's type changed.
        OTHER
    }

    /// Creates the matcher of `schema`'s types to `code`'s, the saved modules renamed as `moduleNames` says (a
    /// saved module's name to its current one): the matcher's map, which it fills as it matches the modules,
    /// before any type is resolved, so that a renamed module's types are renamed with it.
    TypeMatcher(SavedSchema schema, CurrentCode code, Map<String, String> moduleNames, MigrationLog log) {
        this.schema = schema;
        this.code = code;
        this.moduleNames = Collections.unmodifiableMap(moduleNames);
        this.log = log;
        this.targets = new Type[schema.types().size()];
        this.missing = new boolean[schema.types().size()];
        this.gone = new boolean[schema.types().size()];
        this.mentionsMissing = new byte[schema.types().size()];
        this.mentionsGone = new byte[schema.types().size()];
        this.currentNames = new String[schema.types().size()];
        this.savedNames = new String[schema.types().size()];
        this.nodes = new long[schema.types().size()];
        this.currentTypes = new Type[schema.types().size()];
        this.currentKnown = new boolean[schema.types().size()];
    }

    /// Marks in `needed` the saved type `type` and every type its values may hold: of a sum type, an `Option` or a
    /// `Result`, only the variants some saved value of `skeleton` selects.
    void markNeeded(int type, boolean[] needed, SaveSkeleton skeleton) {
        var pending = new ArrayDeque<Integer>();
        pending.push(type);
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (needed[next]) {
                continue;
            }
            needed[next] = true;
            var savedType = schema.type(next);
            if (SavedTypes.hasVariants(savedType)) {
                for (var variant = 0; variant < SavedTypes.variantCount(savedType); variant++) {
                    if (skeleton.usesVariant(next, variant)) {
                        SavedTypes.variantFieldTypes(savedType, variant).forEach(pending::push);
                    }
                }
            } else {
                componentsOf(savedType).forEach(pending::push);
            }
        }
    }

    private static List<Integer> componentsOf(SavedType type) {
        return switch (type) {
            case SavedType.Struct struct ->
                struct.fields().stream().map(SavedType.Field::type).toList();
            case SavedType.Sequence(var _, var element) -> List.of(element);
            case SavedType.MapOf(var key, var value) -> List.of(key, value);
            case SavedType.Function function -> {
                var components = new ArrayList<>(function.parameters());
                if (function.result() != SavedType.Function.NO_RESULT) {
                    components.add(function.result());
                }
                yield components;
            }
            default -> List.of();
        };
    }

    /// Finds the current type of each named type `needed` marks, in schema order, asking for a
    /// [Mismatch.TypeMissing] when the current code has no type of its name (X1, 9.4). A namesake of another kind
    /// (a struct that became a sum type) is no match and asks nothing: its holders' types changed.
    void resolveNamedTypes(boolean[] needed) {
        // Looked up only: the saved types each current name was given to, by name.
        var taken = new HashMap<String, Integer>();
        for (var index = 0; index < targets.length; index++) {
            if (needed[index] && SavedTypes.isNamed(schema.type(index))) {
                var name = currentNameOf(index);
                var found = lookUp(schema.type(index), name);
                if (found != null) {
                    targets[index] = found;
                    taken.put(name, index);
                }
            }
        }
        for (var index = 0; index < targets.length; index++) {
            var type = schema.type(index);
            if (needed[index] && SavedTypes.isNamed(type) && targets[index] == null) {
                var name = currentNameOf(index);
                if (lookUpAnyKind(type, name) == null) {
                    askMissing(index, taken);
                }
            }
        }
    }

    private void askMissing(int index, Map<String, Integer> taken) {
        var type = schema.type(index);
        missing[index] = true;
        var mismatch = new Mismatch.TypeMissing(SavedTypes.nameOf(type));
        var answer = log.ask(mismatch, RENAME_OR_DROP);
        if (answer.kind() == Answer.Kind.DROP) {
            gone[index] = true;
        }
        if (answer.kind() != Answer.Kind.RENAME) {
            return;
        }
        var name = Objects.requireNonNull(answer.name());
        var found = lookUp(type, name);
        if (found == null) {
            log.refuse(mismatch, answer, "names no type of its kind in the current code");
        } else if (taken.containsKey(name)) {
            log.refuse(mismatch, answer, "names a type the save also has, or one another type is renamed to");
        } else {
            targets[index] = found;
            missing[index] = false;
            taken.put(name, index);
        }
    }

    /// Returns whether the values of the saved type `saved` are, or hold outside any named type, a named type
    /// that is missing and not gone: their holders' type changes are not asked, its [Mismatch.TypeMissing]
    /// failing already.
    boolean mentionsMissing(int saved) {
        return mentions(saved, false);
    }

    /// Returns whether the values of the saved type `saved` are, or hold outside any named type, a named type
    /// that is gone: their holders' type changes are asked, and no value of it is converted.
    boolean mentionsGone(int saved) {
        return mentions(saved, true);
    }

    private boolean mentions(int saved, boolean goneOnes) {
        var memo = goneOnes ? mentionsGone : mentionsMissing;
        if (memo[saved] == UNKNOWN) {
            findMentions(saved, goneOnes, memo);
        }
        return memo[saved] == MENTIONS;
    }

    /// Finds in `memo` whether `saved` and the types its walk reaches mention a missing named type, gone if
    /// `goneOnes`: each type is found once, from its components, which structural types reach without a cycle
    /// (amendment 12), named types ending the walk.
    private void findMentions(int saved, boolean goneOnes, byte[] memo) {
        var pending = new ArrayDeque<Integer>();
        pending.push(saved);
        while (!pending.isEmpty()) {
            var next = pending.peek();
            if (memo[next] != UNKNOWN) {
                pending.pop();
                continue;
            }
            var type = schema.type(next);
            if (missing[next] && gone[next] == goneOnes) {
                memo[next] = MENTIONS;
            } else if (SavedTypes.isNamed(type)) {
                memo[next] = MENTIONS_NONE;
            } else {
                var outcome = componentsOutcome(structuralComponentsOf(type), memo, pending);
                if (outcome == UNKNOWN) {
                    continue;
                }
                memo[next] = outcome;
            }
            pending.pop();
        }
    }

    /// Returns whether one of `components` mentions a missing type by `memo`, pushing those not known yet on
    /// `pending` and returning [#UNKNOWN] if there are any.
    private static byte componentsOutcome(List<Integer> components, byte[] memo, ArrayDeque<Integer> pending) {
        SaveWork.charge(components.size() + 1L);
        var outcome = MENTIONS_NONE;
        for (var component : components) {
            if (memo[component] == UNKNOWN) {
                pending.push(component);
                outcome = UNKNOWN;
            } else if (memo[component] == MENTIONS && outcome != UNKNOWN) {
                outcome = MENTIONS;
            }
        }
        return outcome;
    }

    private static List<Integer> structuralComponentsOf(SavedType type) {
        return switch (type) {
            case SavedType.Option(var value) -> List.of(value);
            case SavedType.Result(var value, var error) -> List.of(value, error);
            default -> componentsOf(type);
        };
    }

    /// Returns the name the saved named type `index` has in the current code before any rename of its own: a
    /// module's type named after its module's current name. Found once per type, after the modules are matched.
    private String currentNameOf(int index) {
        var known = currentNames[index];
        if (known == null) {
            known = findCurrentName(schema.type(index));
            currentNames[index] = known;
        }
        return known;
    }

    private String findCurrentName(SavedType type) {
        var name = SavedTypes.nameOf(type);
        SaveWork.charge(name.length() + 1L);
        if (type instanceof SavedType.JavaClass) {
            return name;
        }
        // A module name may have dots of its own; a type's name has none.
        var dot = name.lastIndexOf('.');
        if (dot < 0) {
            return name;
        }
        var module = moduleNames.get(name.substring(0, dot));
        return module == null ? name : module + name.substring(dot);
    }

    /// Returns the current type named `name` of the kind of `type`, or `null`.
    private @Nullable Type lookUp(SavedType type, String name) {
        var found = lookUpAnyKind(type, name);
        var sameKind = switch (type) {
            case SavedType.Struct _ -> found instanceof StructType;
            case SavedType.Sum _ -> found instanceof SumType;
            default -> found != null;
        };
        return sameKind ? found : null;
    }

    private @Nullable Type lookUpAnyKind(SavedType type, String name) {
        if (type instanceof SavedType.JavaClass javaClass) {
            return javaClass.kind() == SaveFormat.TYPE_DECLARED_CLASS
                    ? code.provider().declaredClassType(name)
                    : code.provider().opaqueType(name);
        }
        return code.namedType(name);
    }

    /// Returns the current type of the saved named type `type`, or `null` if it has none.
    @Nullable
    Type target(int type) {
        return targets[type];
    }

    /// Returns the current type the saved type `saved` names, without asking: a named type its target, or else
    /// the current type of its name; `null` if a named type in it has none, or if written out as a tree it has
    /// more nodes than [#DESCRIBED_NODES] and than any type of the current code ([CurrentCode#widestType()]).
    /// For what no value needs, such as the captures of an unavailable value's lambda (B5), which a later save
    /// describes again. Memoised by saved type, so that a component several types share is one object. The
    /// saved types may share components, so that a type of a few bytes unfolds into a tree of billions of nodes
    /// (B1): the bound keeps every later walk of the type, its equality, its hash, a later save's writing of it,
    /// within a constant or the current code's widest type. The schema's types nest at most
    /// [be.imgn.script.internal.layout.Limits#MAX_NESTING] levels without a structural cycle (V5, amendment 12),
    /// which bounds the recursion.
    @Nullable
    Type currentOf(int saved) {
        if (currentKnown[saved]) {
            return currentTypes[saved];
        }
        var current = nodesOf(saved) > describedNodes() ? null : buildCurrent(saved);
        currentTypes[saved] = current;
        currentKnown[saved] = true;
        return current;
    }

    private @Nullable Type buildCurrent(int saved) {
        SaveWork.charge(1);
        var type = schema.types().get(saved);
        return switch (type) {
            case SavedType.Simple(var kind) -> simpleTypeOf(kind);
            case SavedType.JavaClass javaClass -> {
                var target = namedTarget(saved, type);
                yield target == null || !javaClass.nullable() ? target : new NullableType(target);
            }
            case SavedType.Struct _, SavedType.Sum _ -> namedTarget(saved, type);
            default -> structuralOf(type);
        };
    }

    private @Nullable Type structuralOf(SavedType type) {
        var components = new ArrayList<Type>();
        for (var component : structuralComponentsOf(type)) {
            var current = currentOf(component);
            if (current == null) {
                return null;
            }
            components.add(current);
        }
        return switch (type) {
            case SavedType.Option _ -> new OptionType(components.getFirst());
            case SavedType.Result _ -> new ResultType(components.getFirst(), components.getLast());
            case SavedType.Sequence(var kind, var _) ->
                kind == SaveFormat.TYPE_ARRAY
                        ? new ArrayType(components.getFirst())
                        : new ListType(components.getFirst());
            case SavedType.MapOf _ -> new MapType(components.getFirst(), components.getLast());
            default -> functionTypeOf((SavedType.Function) type, components);
        };
    }

    /// Returns the nodes of the saved type `saved` written out as a tree, counted as [CurrentCode#nodesOf(Type)]
    /// counts a current type's, at most one more than [#describedNodes()]: once per saved type, from
    /// its components', so in work linear in the schema.
    private long nodesOf(int saved) {
        if (nodes[saved] == 0) {
            var limit = describedNodes() + 1;
            var pending = new ArrayDeque<Integer>();
            pending.push(saved);
            while (!pending.isEmpty()) {
                var next = pending.peek();
                if (nodes[next] != 0) {
                    pending.pop();
                    continue;
                }
                var type = schema.type(next);
                // A named type is one node: the current code names it.
                var components = SavedTypes.isNamed(type) ? List.<Integer>of() : structuralComponentsOf(type);
                SaveWork.charge(components.size() + 1L);
                var count = 1L;
                var ready = true;
                for (var component : components) {
                    if (nodes[component] == 0) {
                        pending.push(component);
                        ready = false;
                    } else {
                        count = Math.min(limit, count + nodes[component]);
                    }
                }
                if (ready) {
                    nodes[next] = count;
                    pending.pop();
                }
            }
        }
        return nodes[saved];
    }

    private long describedNodes() {
        return Math.max(DESCRIBED_NODES, code.widestType());
    }

    private static FunctionType functionTypeOf(SavedType.Function function, List<Type> components) {
        if (function.result() == SavedType.Function.NO_RESULT) {
            return new FunctionType(components, BuiltinType.UNIT);
        }
        return new FunctionType(components.subList(0, components.size() - 1), components.getLast());
    }

    private @Nullable Type namedTarget(int saved, SavedType type) {
        var target = targets[saved];
        return target != null ? target : lookUp(type, currentNameOf(saved));
    }

    private static Type simpleTypeOf(int kind) {
        return switch (kind) {
            case SaveFormat.TYPE_I32 -> BuiltinType.I32;
            case SaveFormat.TYPE_I64 -> BuiltinType.I64;
            case SaveFormat.TYPE_F32 -> BuiltinType.F32;
            case SaveFormat.TYPE_BOOL -> BuiltinType.BOOL;
            case SaveFormat.TYPE_STRING -> BuiltinType.STRING;
            case SaveFormat.TYPE_NULLABLE_STRING -> new NullableType(BuiltinType.STRING);
            case SaveFormat.TYPE_UNIT -> BuiltinType.UNIT;
            case SaveFormat.TYPE_COROUTINE -> CoroutineType.COROUTINE;
            default -> SubscriptionType.SUBSCRIPTION;
        };
    }

    /// Returns how the values of the saved type `saved` fit the current type `current`.
    Fit fit(int saved, Type current) {
        var type = schema.type(saved);
        return switch (type) {
            case SavedType.Simple(var kind) -> simpleFit(kind, current);
            case SavedType.JavaClass javaClass -> javaFit(saved, javaClass.nullable(), current);
            case SavedType.Struct _, SavedType.Sum _ -> sameName(saved, current) ? Fit.SAME : Fit.OTHER;
            case SavedType.Option _, SavedType.Result _ -> variantsFit(saved, current);
            default -> isSame(saved, current) ? Fit.SAME : Fit.OTHER;
        };
    }

    private static Fit simpleFit(int kind, Type current) {
        var same = switch (kind) {
            case SaveFormat.TYPE_I32 -> current == BuiltinType.I32;
            case SaveFormat.TYPE_I64 -> current == BuiltinType.I64;
            case SaveFormat.TYPE_F32 -> current == BuiltinType.F32;
            case SaveFormat.TYPE_BOOL -> current == BuiltinType.BOOL;
            case SaveFormat.TYPE_STRING -> current == BuiltinType.STRING;
            case SaveFormat.TYPE_NULLABLE_STRING -> isNullableString(current);
            case SaveFormat.TYPE_UNIT -> current == BuiltinType.UNIT;
            case SaveFormat.TYPE_COROUTINE -> current == CoroutineType.COROUTINE;
            default -> current == SubscriptionType.SUBSCRIPTION;
        };
        if (same) {
            return Fit.SAME;
        }
        return widens(kind, current) ? Fit.WIDENED : Fit.OTHER;
    }

    /// Returns whether a value of the simple saved type `kind` widens to the different type `current`: a `string` to
    /// `string?`, an `i32` to `i64`.
    private static boolean widens(int kind, Type current) {
        return switch (kind) {
            case SaveFormat.TYPE_STRING -> isNullableString(current);
            case SaveFormat.TYPE_I32 -> current == BuiltinType.I64;
            default -> false;
        };
    }

    private static boolean isNullableString(Type type) {
        return type instanceof NullableType(var base) && base == BuiltinType.STRING;
    }

    private Fit javaFit(int saved, boolean savedNullable, Type current) {
        var savedClass = javaClassOf(comparedTarget(saved));
        var currentClass = javaClassOf(NullableType.nonNullBase(current));
        var currentNullable = current instanceof NullableType;
        if (savedClass == null || currentClass == null || (savedNullable && !currentNullable)) {
            return Fit.OTHER;
        }
        if (savedClass == currentClass && savedNullable == currentNullable) {
            return Fit.SAME;
        }
        return currentClass.isAssignableFrom(savedClass) ? Fit.WIDENED : Fit.OTHER;
    }

    /// Returns the Java class of a declared or opaque class type, `null` for any other type.
    static @Nullable Class<?> javaClassOf(@Nullable Type type) {
        return switch (type) {
            case JavaClassType(var declared) -> declared.javaClass();
            case OpaqueType(var opaque) -> opaque;
            case null, default -> null;
        };
    }

    /// Returns whether an `Option` or a `Result` fits `current`, of the same kind, each component fitting.
    private Fit variantsFit(int saved, Type current) {
        var pending = new ArrayDeque<Object[]>();
        pending.push(new Object[] {saved, current});
        var fit = Fit.SAME;
        while (!pending.isEmpty()) {
            var pair = pending.pop();
            var index = (int) pair[0];
            var type = (Type) pair[1];
            var componentFit = switch (schema.type(index)) {
                case SavedType.Option(var value)
                when type instanceof OptionType(var currentValue) -> {
                    pending.push(new Object[] {value, currentValue});
                    yield Fit.SAME;
                }
                case SavedType.Result(var value, var error)
                when type instanceof ResultType(var ok, var err) -> {
                    pending.push(new Object[] {value, ok});
                    pending.push(new Object[] {error, err});
                    yield Fit.SAME;
                }
                case SavedType.Option _, SavedType.Result _ -> Fit.OTHER;
                default -> fit(index, type);
            };
            if (componentFit == Fit.OTHER) {
                return Fit.OTHER;
            }
            if (componentFit == Fit.WIDENED) {
                fit = Fit.WIDENED;
            }
        }
        return fit;
    }

    private boolean sameName(int saved, Type current) {
        var target = comparedTarget(saved);
        return target != null && currentName(target).equals(currentName(current));
    }

    /// Returns the current type a holder's type compares the saved named type `saved` with: its target, or for a
    /// type that no kept value selects, which nothing asked about (a payload of a `None`, or the error of an `Ok`
    /// holder), the current type of its name and kind; `null` for a type asked about and still missing.
    private @Nullable Type comparedTarget(int saved) {
        var target = targets[saved];
        if (target != null || missing[saved]) {
            return target;
        }
        var type = schema.type(saved);
        return lookUp(type, currentNameOf(saved));
    }

    /// Returns whether the saved type `saved` is the current type `current`, by name, component by component:
    /// what a collection's or a function's type must be, its objects being shared (FMT7, B7); and what the type
    /// of a function that no value holds is compared with, as the enclosing function of saved lambdas (B1, B2).
    /// It asks nothing: a named type that matching did not resolve is compared with the current type of its
    /// name, so that a type only such a function mentions is never asked about. The walk follows `current`, a tree
    /// of the current code, so its work is bounded by that type's nodes, however the saved types share theirs.
    boolean isSame(int saved, Type current) {
        var pending = new ArrayDeque<Object[]>();
        pending.push(new Object[] {saved, current});
        while (!pending.isEmpty()) {
            var pair = pending.pop();
            SaveWork.charge(1);
            if (!pushComponents((int) pair[0], (Type) pair[1], pending)) {
                return false;
            }
        }
        return true;
    }

    /// Checks the kind and name of a pair of a structural comparison, and pushes its component pairs.
    private boolean pushComponents(int saved, Type current, ArrayDeque<Object[]> pending) {
        return switch (schema.type(saved)) {
            case SavedType.Simple(var kind) -> simpleFit(kind, current) == Fit.SAME;
            case SavedType.JavaClass javaClass -> javaFit(saved, javaClass.nullable(), current) == Fit.SAME;
            case SavedType.Struct _, SavedType.Sum _ -> sameName(saved, current);
            case SavedType.Option(var value) -> push(pending, current instanceof OptionType(var v) ? v : null, value);
            case SavedType.Result result -> pushResult(result, current, pending);
            case SavedType.Sequence(var kind, var element) -> push(pending, elementOf(kind, current), element);
            case SavedType.MapOf map -> pushMap(map, current, pending);
            case SavedType.Function function -> pushFunction(function, current, pending);
        };
    }

    private static boolean pushResult(SavedType.Result result, Type current, ArrayDeque<Object[]> pending) {
        return current instanceof ResultType(var ok, var err)
                && push(pending, ok, result.value())
                && push(pending, err, result.error());
    }

    private static boolean pushMap(SavedType.MapOf map, Type current, ArrayDeque<Object[]> pending) {
        return current instanceof MapType(var key, var value)
                && push(pending, key, map.key())
                && push(pending, value, map.value());
    }

    private static @Nullable Type elementOf(int kind, Type current) {
        return switch (current) {
            case ArrayType(var element) when kind == SaveFormat.TYPE_ARRAY -> element;
            case ListType(var element) when kind == SaveFormat.TYPE_LIST -> element;
            default -> null;
        };
    }

    private static boolean push(ArrayDeque<Object[]> pending, @Nullable Type current, int saved) {
        if (current == null) {
            return false;
        }
        pending.push(new Object[] {saved, current});
        return true;
    }

    private static boolean pushFunction(SavedType.Function function, Type current, ArrayDeque<Object[]> pending) {
        if (!(current instanceof FunctionType currentFunction)
                || currentFunction.parameterTypes().size()
                        != function.parameters().size()
                || currentFunction.hasResult() != (function.result() != SavedType.Function.NO_RESULT)) {
            return false;
        }
        for (var index = 0; index < function.parameters().size(); index++) {
            push(
                    pending,
                    currentFunction.parameterTypes().get(index),
                    function.parameters().get(index));
        }
        if (currentFunction.hasResult()) {
            push(pending, currentFunction.resultType(), function.result());
        }
        return true;
    }

    /// Returns how messages name the saved type `type`.
    String savedName(int type) {
        var known = savedNames[type];
        if (known == null) {
            known = SavedTypeNames.nameOf(schema.types(), type);
            savedNames[type] = known;
        }
        return known;
    }

    /// Returns how messages name the current type `type`: as outside every module.
    static String currentName(Type type) {
        return CompilingModule.nameOutsideEveryModule(type);
    }

    /// Returns `name`, a type name or a binary class name, after its indefinite article, chosen by how the name
    /// is read aloud: `an` before a vowel and before `f` and a digit (`an i32`, `an f32`, `an Item`), `a`
    /// otherwise, a leading `u` included (`a u8`, `a string`, `a java.lang.String`).
    static String withArticle(String name) {
        var first = Character.toLowerCase(name.charAt(0));
        var readAsVowel =
                "aeio".indexOf(first) >= 0 || (first == 'f' && name.length() > 1 && Character.isDigit(name.charAt(1)));
        return (readAsVowel ? "an " : "a ").concat(name);
    }

    SavedSchema schema() {
        return schema;
    }
}
