package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SavedFunctionEntry;
import be.imgn.script.internal.save.SavedSchema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The function entries of a save's schema as binding reads them (milestone 7 design 4.4, 7.2): each one's
/// identity with its modules renamed, its chain of enclosing functions, the saved lambdas written directly in
/// each, the saved declared handlers of each event of a module, and how messages name them. Enclosing functions
/// come before the functions they enclose (plan amendment 5), so every chain is walked without recursion.
final class SavedFunctions {

    private static final char KEY_SEPARATOR = '\u0000';
    private static final char ORDINAL_MARK = '#';

    private final SavedSchema schema;
    private final Map<String, String> moduleNames;

    /// The saved lambdas written directly in each function, by its index, in source order.
    private final List<List<Integer>> lambdasIn = new ArrayList<>();

    /// The saved declared handlers by module and name, in source order. Looked up only.
    private final Map<String, List<Integer>> handlers = new HashMap<>();

    /// Indexes the functions of `schema`, whose saved modules are renamed as `moduleNames` says.
    SavedFunctions(SavedSchema schema, Map<String, String> moduleNames) {
        this.schema = schema;
        this.moduleNames = moduleNames;
        var functions = schema.functions();
        for (var function = 0; function < functions.size(); function++) {
            lambdasIn.add(new ArrayList<>());
        }
        Comparator<Integer> byOrdinal =
                Comparator.comparingInt(function -> functions.get(function).ordinal());
        for (var function = 0; function < functions.size(); function++) {
            var entry = functions.get(function);
            if (entry.kind() == SaveFormat.FUNCTION_LAMBDA) {
                lambdasIn.get(entry.enclosing()).add(function);
            } else if (entry.kind() == SaveFormat.FUNCTION_HANDLER) {
                handlers.computeIfAbsent(handlerKey(moduleOf(entry), entry.name()), _ -> new ArrayList<>())
                        .add(function);
            }
        }
        lambdasIn.forEach(list -> list.sort(byOrdinal));
        handlers.values().forEach(list -> list.sort(byOrdinal));
    }

    private static String handlerKey(String module, String name) {
        return module + KEY_SEPARATOR + name;
    }

    /// Returns the entry of the function `function`.
    SavedFunctionEntry entry(int function) {
        return schema.functions().get(function);
    }

    /// Returns the current name of the module of `entry`, after the renames of modules.
    String moduleOf(SavedFunctionEntry entry) {
        return moduleNames.getOrDefault(entry.module(), entry.module());
    }

    /// Returns the saved lambdas written directly in the function `function`, in source order.
    List<Integer> lambdasIn(int function) {
        return lambdasIn.get(function);
    }

    /// Returns the saved declared handlers of the module and event of the handler `handler`, in source order.
    List<Integer> handlersLike(int handler) {
        var entry = entry(handler);
        return handlers.getOrDefault(handlerKey(moduleOf(entry), entry.name()), List.of());
    }

    /// Returns the function `function` and its enclosing functions, outermost first.
    List<Integer> chainOf(int function) {
        var chain = new ArrayList<Integer>();
        for (var index = function; index != SavedFunctionEntry.NO_ENCLOSING; ) {
            chain.add(index);
            var entry = entry(index);
            index = entry.kind() == SaveFormat.FUNCTION_LAMBDA ? entry.enclosing() : SavedFunctionEntry.NO_ENCLOSING;
        }
        Collections.reverse(chain);
        return chain;
    }

    /// Returns the identity of the function `function`, its module renamed.
    FunctionIdentity identityOf(int function) {
        @Nullable FunctionIdentity identity = null;
        for (var index : chainOf(function)) {
            var entry = entry(index);
            identity = switch (entry.kind()) {
                case SaveFormat.FUNCTION_GLOBAL_PATH -> FunctionIdentity.globalPath(entry.name());
                case SaveFormat.FUNCTION_HANDLER ->
                    new FunctionIdentity(
                            moduleOf(entry), FunctionIdentity.Kind.HANDLER, entry.name(), null, entry.ordinal(), 0);
                case SaveFormat.FUNCTION_LAMBDA ->
                    FunctionIdentity.lambda(
                            Objects.requireNonNull(identity, "a lambda's enclosing function"),
                            entry.ordinal(),
                            entry.fingerprint());
                default -> FunctionIdentity.function(moduleOf(entry), entry.name());
            };
        }
        return Objects.requireNonNull(identity, "an identity");
    }

    /// Returns how messages name the function `function`, as a stack frame does: its module, then its enclosing
    /// functions' names and its own, joined by `.`; a path value by its path.
    String display(int function) {
        var entry = entry(function);
        return entry.kind() == SaveFormat.FUNCTION_GLOBAL_PATH
                ? entry.name()
                : moduleOf(entry) + "." + identityOf(function).displayText();
    }

    /// Returns how a [be.imgn.script.Mismatch.LambdaSubstituted] names the function `identity`: as a stack frame
    /// does, each lambda and declared handler followed by `#` and its ordinal, so that two lambdas of one
    /// function are told apart (`m.make.<lambda>#2`).
    static String substitutionText(FunctionIdentity identity) {
        var names = new ArrayList<String>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            var kind = part.kind();
            var counted = kind == FunctionIdentity.Kind.LAMBDA || kind == FunctionIdentity.Kind.HANDLER;
            names.add(counted ? part.name() + ORDINAL_MARK + part.ordinal() : part.name());
        }
        Collections.reverse(names);
        return identity.module() + "." + String.join(".", names);
    }
}
