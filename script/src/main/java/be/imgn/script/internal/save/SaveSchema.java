package be.imgn.script.internal.save;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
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
import be.imgn.script.internal.syntax.VariantForm;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/// The `SCHEMA` section of a save (milestone 7 design 4.4): every type, function, event, codec and enum class
/// the data refers to, each numbered as the writer's walk first needs it.
///
/// - **Types** are numbered in pre-order (S13): a type gets its index when first needed, before its components,
///   which follow in field, variant and parameter order. Each type appears once (FMT6): a named type once per
///   qualified name, a structural type once per form, so two indices are equal exactly when the types are.
/// - **Functions** are numbered when first needed, each after its enclosing functions, outermost first, so that
///   the index of an entry's enclosing function is always below its own.
/// - **Events** are numbered in the engine's declaration order (R2-m4); **codecs** and **enum classes** when
///   first needed.
final class SaveSchema {

    private final FunctionDirectory functions;

    private final List<Type> types = new ArrayList<>();

    /// Each type's index, by its name outside every module, which tells types apart exactly. Looked up only.
    private final Map<String, Integer> typeIndices = new HashMap<>();

    /// Each type's index, by the type itself: a cache in front of [#typeIndices]. Looked up only.
    private final Map<Type, Integer> knownTypes = new HashMap<>();

    /// Each type's index, by the type object: a cache in front of [#knownTypes], whose keys are costly to hash
    /// (a function type hashes its parameter types), for the type objects met again and again. Looked up only.
    private final IdentityHashMap<Type, Integer> typeObjects = new IdentityHashMap<>();

    private final List<SavedFunction> functionEntries = new ArrayList<>();

    /// The index of each function entry's enclosing entry, by entry index; -1 for none.
    private final List<Integer> enclosingEntries = new ArrayList<>();

    /// Each function's index, by its description and its enclosing function's index, which stand for its chain,
    /// so that two slots of one identity described otherwise (a retired one and a live one) get two entries.
    /// Looked up only, never iterated.
    private final Map<ChainLink, Integer> functionIndices = new HashMap<>();

    /// Each slot's function index, by the slot: a cache in front of [#functionIndices], whose keys are costly to
    /// build and hash, for the slots whose chain does not depend on their holder's type (every slot but a global
    /// path's). Looked up only, never iterated.
    private final IdentityHashMap<FunctionSlot, Integer> slotIndices = new IdentityHashMap<>();

    private final List<VmStateView.RegistryState> events = new ArrayList<>();

    /// Each event's index, by path. Looked up only, never iterated.
    private final Map<String, Integer> eventIndices = new HashMap<>();

    private final List<String> codecNames = new ArrayList<>();

    /// Each codec's index, by name. Looked up only, never iterated.
    private final Map<String, Integer> codecIndices = new HashMap<>();

    private final List<String> enumClasses = new ArrayList<>();

    /// Each enum class's index, by script name. Looked up only, never iterated.
    private final Map<String, Integer> enumIndices = new HashMap<>();

    /// The description of each coroutine function entry, by entry index. Looked up only, never iterated.
    private final Map<Integer, ModuleStateSchema.Coroutine> coroutineEntries = new HashMap<>();

    /// Each coroutine function's entry index, by identity. Looked up only, never iterated.
    private final Map<FunctionIdentity, Integer> coroutineIndices = new HashMap<>();

    /// The number of entries of `COROUTINES`, which the section ends with (milestone 10 design 6.1).
    private int coroutineCount;

    /// Whether the section is written: nothing may be numbered any more.
    private boolean sealed;

    SaveSchema(FunctionDirectory functions) {
        this.functions = functions;
    }

    /// Returns the index of `type`, numbering it and the types it is made of first if it is new.
    int typeIndex(Type type) {
        var met = typeObjects.get(type);
        if (met != null) {
            return met;
        }
        var known = knownTypes.get(type);
        if (known != null) {
            typeObjects.put(type, known);
            return known;
        }
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (knownTypes.containsKey(next)) {
                continue;
            }
            var name = CompilingModule.nameOutsideEveryModule(next);
            var index = typeIndices.get(name);
            if (index == null) {
                requireOpen(next.displayName());
                index = types.size();
                types.add(next);
                typeIndices.put(name, index);
                var components = componentsOf(next);
                for (var position = components.size() - 1; position >= 0; position--) {
                    pending.push(components.get(position));
                }
            }
            knownTypes.put(next, index);
        }
        return requireNonNull(knownTypes.get(type), "type index");
    }

    /// Returns the types `type` refers to by index, in the order its entry lists them.
    private static List<Type> componentsOf(Type type) {
        var components = new ArrayList<Type>();
        switch (type) {
            case StructType struct -> struct.symbol().fields().forEach(field -> components.add(field.type()));
            case SumType sum -> {
                for (var variant : sum.symbol().variants()) {
                    variant.fields().forEach(field -> components.add(field.type()));
                }
            }
            case OptionType(var valueType) -> components.add(valueType);
            case ResultType(var valueType, var errorType) -> {
                components.add(valueType);
                components.add(errorType);
            }
            case ArrayType(var elementType) -> components.add(elementType);
            case ListType(var elementType) -> components.add(elementType);
            case MapType(var keyType, var valueType) -> {
                components.add(keyType);
                components.add(valueType);
            }
            case FunctionType function -> {
                components.addAll(function.parameterTypes());
                if (function.hasResult()) {
                    components.add(function.resultType());
                }
            }
            default -> {
                // A scalar type, a Java type or Subscription: no component.
            }
        }
        return components;
    }

    /// Returns the index of the function of the values of `slot`, which a holder of type `holderType` refers to,
    /// numbering it, after its enclosing functions, if it is new.
    ///
    /// @throws IllegalStateException if the VM knows no description of it, or its type is not `holderType`
    int functionIndex(FunctionSlot slot, FunctionType holderType) {
        var known = slotIndices.get(slot);
        if (known == null) {
            known = indexOfChain(functions.chainOf(slot, holderType));
            if (slot.identity().kind() != FunctionIdentity.Kind.GLOBAL_PATH) {
                slotIndices.put(slot, known);
            }
        }
        if (typeIndex(functionEntries.get(known).type()) != typeIndex(holderType)) {
            throw new IllegalStateException("cannot save: the function '" + slot.displayText() + "' is of type "
                    + functionEntries.get(known).type().displayName() + ", but its holder is of type "
                    + holderType.displayName());
        }
        return known;
    }

    /// Returns the index of the first function of `chain`, numbering each function of the chain that is new,
    /// outermost first.
    /// A function of a chain is known by its description and its enclosing function's index, which stands for
    /// the rest of the chain: one lookup a function, rather than one of each suffix of the chain.
    private int indexOfChain(List<SavedFunction> chain) {
        SaveWork.charge(chain.size());
        var enclosing = -1;
        for (var start = chain.size() - 1; start >= 0; start--) {
            var link = new ChainLink(enclosing, chain.get(start));
            var index = functionIndices.get(link);
            if (index == null) {
                index = addFunction(link);
            }
            enclosing = index;
        }
        return enclosing;
    }

    private int addFunction(ChainLink link) {
        var function = link.function();
        requireOpen(function.identity().displayText());
        var index = functionEntries.size();
        functionEntries.add(function);
        enclosingEntries.add(link.enclosing());
        functionIndices.put(link, index);
        typeIndex(function.type());
        for (var capture : function.captures()) {
            typeIndex(capture.type());
        }
        return index;
    }
    /// Returns the entry index of the coroutine function `identity`, numbering it, then the callees of its
    /// `wait f(args)` states, and theirs, if it is new (milestone 10 design 6.1): a callee may come after its
    /// caller, since callees can call each other in a cycle.
    int coroutineIndex(FunctionIdentity identity) {
        var known = coroutineIndices.get(identity);
        if (known != null) {
            return known;
        }
        var pending = new ArrayDeque<FunctionIdentity>();
        pending.add(identity);
        while (!pending.isEmpty()) {
            var next = pending.poll();
            if (coroutineIndices.containsKey(next)) {
                continue;
            }
            requireOpen(next.displayText());
            var coroutine = functions.coroutine(next);
            var index = functionEntries.size();
            functionEntries.add(new SavedFunction(next, coroutine.type(), List.of(), 0));
            enclosingEntries.add(-1);
            coroutineEntries.put(index, coroutine);
            coroutineIndices.put(next, index);
            SaveWork.charge(coroutine.variables().size() + coroutine.states().size() + 1L);
            typeIndex(coroutine.type());
            for (var variable : coroutine.variables()) {
                typeIndex(variable.type());
            }
            for (var state : coroutine.states()) {
                var callee = state.callee();
                if (callee != null) {
                    pending.add(callee);
                }
            }
        }
        return requireNonNull(coroutineIndices.get(identity), "coroutine index");
    }

    /// Returns the description of the coroutine function entry `index`.
    ModuleStateSchema.Coroutine coroutine(int index) {
        return requireNonNull(coroutineEntries.get(index), "coroutine entry");
    }

    /// Sets the number of entries of `COROUTINES`, once the walk numbered them.
    void setCoroutineCount(int count) {
        coroutineCount = count;
    }

    /// Numbers `used`, the registries of the events the data refers to, in the engine's declaration order.
    void numberEvents(List<VmStateView.RegistryState> used) {
        for (var registry : used) {
            eventIndices.put(registry.path(), events.size());
            events.add(registry);
            for (var parameterType : registry.parameterTypes()) {
                typeIndex(parameterType);
            }
        }
    }

    /// Returns the index of the event `path`, numbered by [#numberEvents(List)].
    int eventIndex(String path) {
        var index = eventIndices.get(path);
        if (index == null) {
            throw new IllegalStateException("cannot save: the event '" + path + "' is not in the schema");
        }
        return index;
    }

    /// Returns the index of the codec `name`, numbering it if it is new.
    int codecIndex(String name) {
        return indexOf(name, codecNames, codecIndices);
    }

    /// Returns the index of the enum class whose script name is `scriptName`, numbering it if it is new.
    int enumClassIndex(String scriptName) {
        return indexOf(scriptName, enumClasses, enumIndices);
    }

    private int indexOf(String name, List<String> names, Map<String, Integer> indices) {
        var index = indices.get(name);
        if (index == null) {
            requireOpen(name);
            index = names.size();
            names.add(name);
            indices.put(name, index);
        }
        return index;
    }

    /// Writes the section's content: the types, the functions, the events, the codecs and the enum classes, each a
    /// count followed by its entries in index order, then the number of entries of `COROUTINES`.
    void write(SaveOutput output) {
        output.writeCount(types.size());
        for (var type : types) {
            writeType(output, type);
        }
        output.writeCount(functionEntries.size());
        for (var function = 0; function < functionEntries.size(); function++) {
            writeFunction(output, function);
        }
        output.writeCount(events.size());
        for (var event : events) {
            output.writeString(event.path());
            output.writeCount(event.parameterTypes().size());
            for (var parameterType : event.parameterTypes()) {
                output.writeCount(typeIndex(parameterType));
            }
        }
        writeNames(output, codecNames);
        writeNames(output, enumClasses);
        output.writeCount(coroutineCount);
    }

    private static void writeNames(SaveOutput output, List<String> names) {
        output.writeCount(names.size());
        for (var name : names) {
            output.writeString(name);
        }
    }

    private void writeType(SaveOutput output, Type type) {
        switch (type) {
            case BuiltinType.I32,
                    BuiltinType.I64,
                    BuiltinType.F32,
                    BuiltinType.BOOL,
                    BuiltinType.STRING,
                    BuiltinType.UNIT -> output.writeByte(simpleTypeCode((BuiltinType) type));
            case JavaClassType _, OpaqueType _, NullableType _ -> writeReferenceType(output, type);
            case StructType struct -> writeStruct(output, struct);
            case SumType sum -> writeSum(output, sum);
            case SubscriptionType _ -> output.writeByte(SaveFormat.TYPE_SUBSCRIPTION);
            case CoroutineType _ -> output.writeByte(SaveFormat.TYPE_COROUTINE);
            case FunctionType function -> writeFunctionType(output, function);
            default -> writeGenericType(output, type);
        }
    }

    /// Returns the code of the simple type `type`: `i32`, `i64`, `f32`, `bool`, `string` or `()`.
    private static int simpleTypeCode(BuiltinType type) {
        return switch (type) {
            case I32 -> SaveFormat.TYPE_I32;
            case I64 -> SaveFormat.TYPE_I64;
            case F32 -> SaveFormat.TYPE_F32;
            case BOOL -> SaveFormat.TYPE_BOOL;
            case STRING -> SaveFormat.TYPE_STRING;
            case UNIT -> SaveFormat.TYPE_UNIT;
            default -> throw noEntryFor(type);
        };
    }

    /// Writes `string?`, a declared Java class or an opaque one, nullable or not.
    private static void writeReferenceType(SaveOutput output, Type type) {
        var nullable = type instanceof NullableType;
        switch (NullableType.nonNullBase(type)) {
            case BuiltinType.STRING -> output.writeByte(SaveFormat.TYPE_NULLABLE_STRING);
            case JavaClassType(var declaredClass) -> {
                output.writeByte(SaveFormat.TYPE_DECLARED_CLASS);
                output.writeString(declaredClass.scriptName());
                output.writeBoolean(nullable);
            }
            case OpaqueType(var javaClass) -> {
                output.writeByte(SaveFormat.TYPE_OPAQUE_CLASS);
                output.writeString(javaClass.getName());
                output.writeBoolean(nullable);
            }
            default -> throw noEntryFor(type);
        }
    }

    private void writeStruct(SaveOutput output, StructType struct) {
        output.writeByte(SaveFormat.TYPE_STRUCT);
        output.writeString(CompilingModule.nameOutsideEveryModule(struct));
        var fields = struct.symbol().fields();
        output.writeCount(fields.size());
        for (var field : fields) {
            output.writeString(field.name());
            output.writeCount(typeIndex(field.type()));
        }
    }

    private void writeSum(SaveOutput output, SumType sum) {
        output.writeByte(SaveFormat.TYPE_SUM);
        output.writeString(CompilingModule.nameOutsideEveryModule(sum));
        var variants = sum.symbol().variants();
        output.writeCount(variants.size());
        for (var variant : variants) {
            output.writeString(variant.name());
            var form = variant.form();
            output.writeByte(formOf(form));
            if (form == VariantForm.UNIT) {
                continue;
            }
            output.writeCount(variant.fields().size());
            for (var field : variant.fields()) {
                if (form == VariantForm.NAMED) {
                    output.writeString(field.name());
                }
                output.writeCount(typeIndex(field.type()));
            }
        }
    }

    private static int formOf(VariantForm form) {
        return switch (form) {
            case UNIT -> SaveFormat.VARIANT_UNIT;
            case POSITIONAL -> SaveFormat.VARIANT_POSITIONAL;
            case NAMED -> SaveFormat.VARIANT_NAMED;
        };
    }

    private void writeFunctionType(SaveOutput output, FunctionType function) {
        output.writeByte(SaveFormat.TYPE_FUNCTION);
        output.writeCount(function.parameterTypes().size());
        for (var parameterType : function.parameterTypes()) {
            output.writeCount(typeIndex(parameterType));
        }
        output.writeBoolean(function.hasResult());
        if (function.hasResult()) {
            output.writeCount(typeIndex(function.resultType()));
        }
    }

    /// Writes `Option`, `Result`, `Array`, `List` or `Map`: its kind, then its components' indices.
    private void writeGenericType(SaveOutput output, Type type) {
        var kind = switch (type) {
            case OptionType _ -> SaveFormat.TYPE_OPTION;
            case ResultType _ -> SaveFormat.TYPE_RESULT;
            case ArrayType _ -> SaveFormat.TYPE_ARRAY;
            case ListType _ -> SaveFormat.TYPE_LIST;
            case MapType _ -> SaveFormat.TYPE_MAP;
            default -> throw noEntryFor(type);
        };
        output.writeByte(kind);
        for (var component : componentsOf(type)) {
            output.writeCount(typeIndex(component));
        }
    }

    private static IllegalStateException noEntryFor(Type type) {
        return new IllegalStateException("cannot save: a value of type " + type.displayName() + " in VM state");
    }

    private void writeFunction(SaveOutput output, int index) {
        var function = functionEntries.get(index);
        var identity = function.identity();
        output.writeByte(kindOf(identity.kind()));
        output.writeString(identity.module());
        output.writeString(identity.name());
        output.writeCount(enclosingEntries.get(index) + 1);
        output.writeCount(identity.ordinal());
        var coroutine = coroutineEntries.get(index);
        output.writeLong(coroutine == null ? identity.fingerprint() : coroutine.fingerprint());
        output.writeCount(typeIndex(function.type()));
        if (coroutine != null) {
            writeCoroutine(output, coroutine);
        } else if (identity.kind() == FunctionIdentity.Kind.LAMBDA) {
            writeCaptures(output, function.captures());
        } else if (identity.kind() == FunctionIdentity.Kind.HANDLER) {
            output.writeLong(function.bodyFingerprint());
        }
    }

    /// Writes the frame of `coroutine` (milestone 10 design 6.1): its frame variables, each a name, a type index and
    /// a role, a loop counter's followed by its held variable's position; then its states, each a form, a
    /// `wait f(args)`'s followed by its callee's entry index, and its live set, a count and increasing positions.
    private void writeCoroutine(SaveOutput output, ModuleStateSchema.Coroutine coroutine) {
        var variables = coroutine.variables();
        output.writeCount(variables.size());
        for (var variable : variables) {
            output.writeString(variable.name());
            output.writeCount(typeIndex(variable.type()));
            output.writeByte(roleOf(variable.role()));
            if (variable.held() >= 0) {
                output.writeCount(variable.held());
            }
        }
        var states = coroutine.states();
        output.writeCount(states.size());
        for (var state : states) {
            output.writeByte(waitFormOf(state.form()));
            var callee = state.callee();
            if (callee != null) {
                output.writeCount(requireNonNull(coroutineIndices.get(callee), "callee"));
            }
            output.writeCount(state.liveSet().size());
            for (var position : state.liveSet()) {
                output.writeCount(position);
            }
        }
    }

    private static int roleOf(CoroutineFrameLayout.FrameRole role) {
        return switch (role) {
            case PLAIN -> SaveFormat.ROLE_PLAIN;
            case INDEX -> SaveFormat.ROLE_INDEX;
            case ENTRY_INDEX -> SaveFormat.ROLE_ENTRY_INDEX;
        };
    }

    private static int waitFormOf(BoundStatement.WaitForm form) {
        return switch (form) {
            case NEXT -> SaveFormat.FORM_NEXT;
            case SECONDS -> SaveFormat.FORM_SECONDS;
            case HANDLE -> SaveFormat.FORM_HANDLE;
            case CALL -> SaveFormat.FORM_CALL;
            case TICKS -> SaveFormat.FORM_TICKS;
        };
    }

    private void writeCaptures(SaveOutput output, List<ModuleStateSchema.Capture> captures) {
        output.writeCount(captures.size());
        for (var capture : captures) {
            output.writeString(capture.name());
            output.writeCount(typeIndex(capture.type()));
        }
    }

    private static int kindOf(FunctionIdentity.Kind kind) {
        return switch (kind) {
            case FUNCTION -> SaveFormat.FUNCTION_NAMED;
            case HANDLER -> SaveFormat.FUNCTION_HANDLER;
            case LAMBDA -> SaveFormat.FUNCTION_LAMBDA;
            case GLOBAL_PATH -> SaveFormat.FUNCTION_GLOBAL_PATH;
            case COROUTINE -> SaveFormat.FUNCTION_COROUTINE;
        };
    }

    /// Returns the function of index `index`.
    SavedFunction function(int index) {
        return functionEntries.get(index);
    }

    /// Marks the section written: numbering anything new from now on is a bug of the writer, whose second pass
    /// must meet only what its first pass numbered.
    void seal() {
        sealed = true;
    }

    private void requireOpen(String what) {
        if (sealed) {
            throw new IllegalStateException("cannot save: '" + what + "' was not met by the walk");
        }
    }

    /// A function of a chain: its description, and the index of its enclosing function, -1 for none.
    private record ChainLink(int enclosing, SavedFunction function) {}
}
