package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The current code a save is matched to (milestone 7 design 9): the restoring modules in list order, by name,
/// with their variables and functions, and every struct and sum type they or the engine's structs reach, by
/// qualified name, and, built the first time it is asked for, the lambda literals of each enclosing function in
/// source order. Every map is looked up only, never iterated, but [#modules], which keeps the list order.
final class CurrentCode {

    private final Map<String, ModuleStateSchema> modules = new LinkedHashMap<>();

    /// Each struct and sum type the modules reach, by its name outside every module. Looked up only.
    private final Map<String, Type> namedTypes = new HashMap<>();

    private final SlotProvider provider;

    /// Each coroutine function of the modules, by identity. Looked up only.
    private final Map<FunctionIdentity, ModuleStateSchema.Coroutine> coroutines = new HashMap<>();

    /// The current lambdas by the identity of their enclosing function, each list in source order; built on
    /// first use. Looked up only, but to sort each list.
    private @Nullable Map<FunctionIdentity, List<ModuleStateSchema.Lambda>> lambdasByEnclosing;

    /// The most nodes of a type the modules reach, written out as a tree, struct and sum types counting one
    /// each: what bounds the types a save's descriptions of functions get in the current code
    /// ([TypeMatcher#currentOf(int)]).
    private long widestType;

    /// The module that publishes a function at each global path, by path. Looked up only.
    private final Map<String, String> publishers;

    /// Creates the code of the modules `schemas`, in list order, of which `publishers` names the one that
    /// publishes a function at each global path; `hostTypes` are the types of the VM's host variables at the
    /// saved paths, whose named types count as the code's too.
    CurrentCode(
            List<ModuleStateSchema> schemas,
            List<Type> hostTypes,
            Map<String, String> publishers,
            SlotProvider provider) {
        this.provider = provider;
        this.publishers = Map.copyOf(publishers);
        var pending = new ArrayDeque<Type>();
        for (var schema : schemas) {
            modules.put(schema.moduleName(), schema);
            schema.variables().forEach(variable -> pending.push(variable.type()));
            schema.types().forEach(layout -> pending.push(layout.type()));
            schema.functions().forEach(function -> pending.push(function.type()));
            for (var lambda : schema.lambdas()) {
                pending.push(lambda.type());
                lambda.captures().forEach(capture -> pending.push(capture.type()));
            }
            schema.handlers().forEach(handler -> pending.push(handler.type()));
            for (var coroutine : schema.coroutines()) {
                coroutines.put(coroutine.identity(), coroutine);
                pending.push(coroutine.type());
                coroutine.variables().forEach(variable -> pending.push(variable.type()));
            }
        }
        hostTypes.forEach(pending::push);
        provider.engineStructTypes().forEach(pending::push);
        collectNamedTypes(pending);
    }

    /// Adds every struct and sum type `pending` reaches to [#namedTypes], with a work list.
    private void collectNamedTypes(ArrayDeque<Type> pending) {
        // Looked up only: the types met, by name.
        Set<String> met = new HashSet<>();
        while (!pending.isEmpty()) {
            var type = pending.pop();
            var name = CompilingModule.nameOutsideEveryModule(type);
            if (!met.add(name)) {
                continue;
            }
            widestType = Math.max(widestType, nodesOf(type));
            switch (type) {
                case StructType struct -> {
                    namedTypes.put(name, type);
                    struct.symbol().fields().forEach(field -> pending.push(field.type()));
                }
                case SumType sum -> {
                    namedTypes.put(name, type);
                    sum.symbol()
                            .variants()
                            .forEach(variant -> variant.fields().forEach(field -> pending.push(field.type())));
                }
                case OptionType(var value) -> pending.push(value);
                case ResultType(var value, var error) -> {
                    pending.push(value);
                    pending.push(error);
                }
                case MapType(var key, var value) -> {
                    pending.push(key);
                    pending.push(value);
                }
                case CollectionType collection -> pending.push(collection.elementType());
                case FunctionType function -> {
                    pending.addAll(function.parameterTypes());
                    pending.push(function.resultType());
                }
                case NullableType(var base) -> pending.push(base);
                default -> {
                    // A scalar, Java or Subscription type: nothing inside.
                }
            }
        }
    }

    /// Returns the number of nodes of `type` written out as a tree, a struct, a sum type, a scalar, a Java type or
    /// `Subscription` one each, a nullable type its base's: as [TypeMatcher] counts a saved type's. A type of the
    /// code is a tree written in a source, whose depth bounds the recursion.
    static long nodesOf(Type type) {
        return switch (type) {
            case NullableType(var base) -> nodesOf(base);
            case OptionType(var value) -> 1 + nodesOf(value);
            case ResultType(var value, var error) -> 1 + nodesOf(value) + nodesOf(error);
            case MapType(var key, var value) -> 1 + nodesOf(key) + nodesOf(value);
            case CollectionType collection -> 1 + nodesOf(collection.elementType());
            case FunctionType function -> {
                var nodes = function.hasResult() ? 1 + nodesOf(function.resultType()) : 1;
                for (var parameter : function.parameterTypes()) {
                    nodes += nodesOf(parameter);
                }
                yield nodes;
            }
            default -> 1;
        };
    }

    /// Returns the most nodes of a type the modules, the host variables at saved paths and the engine's structs
    /// reach, by [#nodesOf(Type)].
    long widestType() {
        return widestType;
    }

    /// Returns the restoring modules, in list order.
    List<ModuleStateSchema> modules() {
        return List.copyOf(modules.values());
    }

    /// Returns the coroutine function `identity` of the restoring modules, or `null`.
    ModuleStateSchema.@Nullable Coroutine coroutine(FunctionIdentity identity) {
        return coroutines.get(identity);
    }

    /// Returns the restoring module `name`, or `null`.
    @Nullable
    ModuleStateSchema module(String name) {
        return modules.get(name);
    }

    /// Returns the variable `name` of the restoring module `module`, or `null`.
    ModuleStateSchema.@Nullable Variable variable(String module, String name) {
        var schema = modules.get(module);
        if (schema == null) {
            return null;
        }
        return schema.variableNamed(name);
    }

    /// Returns the struct or sum type the modules reach whose name outside every module is `name`, or `null`.
    @Nullable
    Type namedType(String name) {
        return namedTypes.get(name);
    }

    /// Returns the named function, method or operator `name` of the restoring module `module`, or `null`.
    ModuleStateSchema.@Nullable NamedFunction function(String module, String name) {
        var schema = modules.get(module);
        if (schema == null) {
            return null;
        }
        for (var function : schema.functions()) {
            if (function.identity().name().equals(name)) {
                return function;
            }
        }
        return null;
    }

    /// Returns the current lambda literals written directly in the body of the current function `enclosing`, in
    /// source order: inlined and direct ones included (milestone 7 design B2).
    List<ModuleStateSchema.Lambda> lambdasIn(FunctionIdentity enclosing) {
        var known = lambdasByEnclosing;
        if (known == null) {
            known = new HashMap<>();
            for (var schema : modules.values()) {
                for (var lambda : schema.lambdas()) {
                    var outer = Objects.requireNonNull(lambda.identity().enclosing(), "a lambda's enclosing function");
                    known.computeIfAbsent(outer, _ -> new ArrayList<>()).add(lambda);
                }
            }
            known.values()
                    .forEach(list -> list.sort(
                            Comparator.comparingInt(lambda -> lambda.identity().ordinal())));
            lambdasByEnclosing = known;
        }
        return known.getOrDefault(enclosing, List.of());
    }

    /// Returns the current declared handlers of the restoring module `module` that a frame names `name` (`on`
    /// and the event's path), in source order.
    List<ModuleStateSchema.Handler> handlers(String module, String name) {
        var schema = modules.get(module);
        if (schema == null) {
            return List.of();
        }
        var handlers = new ArrayList<ModuleStateSchema.Handler>();
        for (var handler : schema.handlers()) {
            if (handler.identity().name().equals(name)) {
                handlers.add(handler);
            }
        }
        handlers.sort(Comparator.comparingInt(handler -> handler.identity().ordinal()));
        return List.copyOf(handlers);
    }

    /// Returns the type of the function at the global path `path` once the modules are installed: one a restoring
    /// module publishes, else one the VM defines; `null` if there is none.
    @Nullable
    FunctionType globalFunctionType(String path) {
        var publisher = publishers.get(path);
        if (publisher != null) {
            var function = function(publisher, path);
            return function == null ? null : function.type();
        }
        return provider.globalFunctionType(path);
    }

    SlotProvider provider() {
        return provider;
    }
}
