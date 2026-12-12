package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.save.BoundedText;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedFunctionEntry;
import be.imgn.script.internal.save.SavedSchema;
import java.util.ArrayList;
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

    private static final char ORDINAL_MARK = '#';

    private final SavedSchema schema;
    private final Map<String, String> moduleNames;

    /// The saved lambdas written directly in each function, by its index, in source order.
    private final List<List<Integer>> lambdasIn = new ArrayList<>();

    /// The saved declared handlers by module and name, in source order. Looked up only.
    private final Map<String, Map<String, List<Integer>>> handlers = new HashMap<>();

    /// Each function's identity once made, by index: an identity shares its enclosing function's, so making
    /// every identity of a table costs one step per entry.
    private final @Nullable FunctionIdentity[] identities;

    /// Indexes the functions of `schema`, whose saved modules are renamed as `moduleNames` says.
    SavedFunctions(SavedSchema schema, Map<String, String> moduleNames) {
        this.schema = schema;
        this.moduleNames = moduleNames;
        var functions = schema.functions();
        this.identities = new FunctionIdentity[functions.size()];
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
                handlers.computeIfAbsent(moduleOf(entry), _ -> new HashMap<>())
                        .computeIfAbsent(entry.name(), _ -> new ArrayList<>())
                        .add(function);
            }
        }
        lambdasIn.forEach(list -> list.sort(byOrdinal));
        handlers.values().forEach(byName -> byName.values().forEach(list -> list.sort(byOrdinal)));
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
        return handlers.getOrDefault(moduleOf(entry), Map.of()).getOrDefault(entry.name(), List.of());
    }

    /// Returns the identity of the function `function`, its module renamed. Each identity is made once, after
    /// those of its enclosing functions.
    FunctionIdentity identityOf(int function) {
        var known = identities[function];
        if (known != null) {
            return known;
        }
        var unmade = new ArrayList<Integer>();
        for (var index = function; index != SavedFunctionEntry.NO_ENCLOSING && identities[index] == null; ) {
            unmade.add(index);
            var entry = entry(index);
            index = entry.kind() == SaveFormat.FUNCTION_LAMBDA ? entry.enclosing() : SavedFunctionEntry.NO_ENCLOSING;
        }
        SaveWork.charge(unmade.size());
        for (var position = unmade.size() - 1; position >= 0; position--) {
            var index = unmade.get(position);
            identities[index] = make(entry(index));
        }
        return Objects.requireNonNull(identities[function], "an identity");
    }

    /// Returns the identity of `entry`, whose enclosing function's identity, if any, is made.
    private FunctionIdentity make(SavedFunctionEntry entry) {
        return switch (entry.kind()) {
            case SaveFormat.FUNCTION_GLOBAL_PATH -> FunctionIdentity.globalPath(entry.name());
            case SaveFormat.FUNCTION_HANDLER ->
                new FunctionIdentity(
                        moduleOf(entry), FunctionIdentity.Kind.HANDLER, entry.name(), null, entry.ordinal(), 0);
            case SaveFormat.FUNCTION_LAMBDA ->
                FunctionIdentity.lambda(
                        Objects.requireNonNull(identities[entry.enclosing()], "a lambda's enclosing function"),
                        entry.ordinal(),
                        entry.fingerprint());
            default -> FunctionIdentity.function(moduleOf(entry), entry.name());
        };
    }

    /// Returns how messages name the function `function`, as a stack frame does: its module, then its enclosing
    /// functions' names and its own, joined by `.`; a path value by its path. The text is cut at
    /// [BoundedText#MESSAGE_LENGTH] characters.
    String display(int function) {
        var entry = entry(function);
        if (entry.kind() == SaveFormat.FUNCTION_GLOBAL_PATH) {
            return BoundedText.of(BoundedText.MESSAGE_LENGTH, entry.name());
        }
        var text = new BoundedText(BoundedText.MESSAGE_LENGTH).append(moduleOf(entry));
        var parts = innermostFirst(identityOf(function));
        for (var index = parts.size() - 1; index >= 0; index--) {
            text.append('.').append(parts.get(index).name());
        }
        return text.toString();
    }

    /// Returns how a [be.imgn.script.Mismatch.LambdaSubstituted] names the function `identity`: as a stack frame
    /// does, each lambda and declared handler followed by `#` and its ordinal, so that two lambdas of one
    /// function are told apart (`m.make.<lambda>#2`). The text is cut at [BoundedText#MESSAGE_LENGTH]
    /// characters.
    static String substitutionText(FunctionIdentity identity) {
        var parts = innermostFirst(identity);
        var text = new BoundedText(BoundedText.MESSAGE_LENGTH).append(identity.module());
        for (var index = parts.size() - 1; index >= 0; index--) {
            var part = parts.get(index);
            text.append('.').append(part.name());
            var kind = part.kind();
            if (kind == FunctionIdentity.Kind.LAMBDA || kind == FunctionIdentity.Kind.HANDLER) {
                text.append(ORDINAL_MARK).append(part.ordinal());
            }
        }
        return text.toString();
    }

    /// Returns `identity` and its enclosing functions, innermost first: at most [be.imgn.script.internal.layout
    /// .Limits#MAX_SOURCE_NESTING] lambdas and the function enclosing them.
    private static List<FunctionIdentity> innermostFirst(FunctionIdentity identity) {
        var parts = new ArrayList<FunctionIdentity>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            parts.add(part);
        }
        SaveWork.charge(parts.size());
        return parts;
    }
}
