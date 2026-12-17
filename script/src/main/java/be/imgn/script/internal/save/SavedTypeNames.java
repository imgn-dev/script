package be.imgn.script.internal.save;

import java.util.ArrayDeque;
import java.util.List;

/// Names the types of a save's schema for messages, as the language writes them (`List<combat.Damage>`,
/// `fn(i32) -> string`), each name cut at [#MAXIMUM_LENGTH] characters: the components of structural types may
/// nest without bound and even refer back to each other in a malformed file, so the walk has an explicit stack and
/// stops once the text is long enough. A name is appended only as far as it shows, so the cost of a name is
/// bounded by [#MAXIMUM_LENGTH] whatever the types' names.
public final class SavedTypeNames {

    /// The most characters of a name before it is cut with `…`.
    static final int MAXIMUM_LENGTH = 80;

    private static final String CUT = "…";

    private SavedTypeNames() {}

    /// Returns the name of the type `index` of `types`.
    public static String nameOf(List<SavedType> types, int index) {
        var text = new StringBuilder();
        var pending = new ArrayDeque<Object>();
        pending.push(index);
        while (!pending.isEmpty() && text.length() < MAXIMUM_LENGTH) {
            var next = pending.pop();
            if (next instanceof String literal) {
                text.append(literal);
            } else if (next instanceof Integer type && type >= 0 && type < types.size()) {
                pushPartsOf(types.get(type), pending, text);
            } else {
                text.append('#').append(next);
            }
        }
        if (!pending.isEmpty() || text.length() > MAXIMUM_LENGTH) {
            text.setLength(Math.min(text.length(), MAXIMUM_LENGTH));
            text.append(CUT);
        }
        return text.toString();
    }

    /// Appends the text `type` starts with and pushes the rest, its components and the text between them.
    private static void pushPartsOf(SavedType type, ArrayDeque<Object> pending, StringBuilder text) {
        switch (type) {
            case SavedType.Simple simple -> text.append(simpleName(simple.kind()));
            case SavedType.JavaClass javaClass -> {
                appendName(text, javaClass.name());
                text.append(javaClass.nullable() ? "?" : "");
            }
            case SavedType.Struct struct -> appendName(text, struct.name());
            case SavedType.Sum sum -> appendName(text, sum.name());
            case SavedType.Option(var value) -> pushGeneric("Option", pending, text, value);
            case SavedType.Result(var value, var error) -> pushGeneric("Result", pending, text, value, error);
            case SavedType.Sequence(var kind, var element) ->
                pushGeneric(kind == SaveFormat.TYPE_ARRAY ? "Array" : "List", pending, text, element);
            case SavedType.MapOf(var key, var value) -> pushGeneric("Map", pending, text, key, value);
            case SavedType.Function function -> pushFunction(function, pending, text);
        }
    }

    /// Appends as much of `name` as can show: a name may be any length, and only the first [#MAXIMUM_LENGTH]
    /// characters of the whole text show, so a long name costs no more than a short one.
    private static void appendName(StringBuilder text, String name) {
        var shown = Math.min(name.length(), MAXIMUM_LENGTH + 1 - text.length());
        if (shown > 0) {
            text.append(name, 0, shown);
        }
        SaveWork.charge(shown + 1L);
    }

    private static String simpleName(int kind) {
        return switch (kind) {
            case SaveFormat.TYPE_I32 -> "i32";
            case SaveFormat.TYPE_I64 -> "i64";
            case SaveFormat.TYPE_F32 -> "f32";
            case SaveFormat.TYPE_BOOL -> "bool";
            case SaveFormat.TYPE_STRING -> "string";
            case SaveFormat.TYPE_NULLABLE_STRING -> "string?";
            case SaveFormat.TYPE_UNIT -> "()";
            case SaveFormat.TYPE_COROUTINE -> "Coroutine";
            default -> "Subscription";
        };
    }

    private static void pushGeneric(String name, ArrayDeque<Object> pending, StringBuilder text, int... components) {
        text.append(name).append('<');
        pending.push(">");
        for (var index = components.length - 1; index >= 0; index--) {
            pending.push(components[index]);
            if (index > 0) {
                pending.push(", ");
            }
        }
    }

    private static void pushFunction(SavedType.Function function, ArrayDeque<Object> pending, StringBuilder text) {
        text.append("fn(");
        if (function.result() != SavedType.Function.NO_RESULT) {
            pending.push(function.result());
            pending.push(") -> ");
        } else {
            pending.push(")");
        }
        var parameters = function.parameters();
        var shown = Math.min(parameters.size(), MAXIMUM_LENGTH);
        if (shown < parameters.size()) {
            pending.push(", " + CUT);
        }
        for (var index = shown - 1; index >= 0; index--) {
            pending.push(parameters.get(index));
            if (index > 0) {
                pending.push(", ");
            }
        }
    }
}
