package be.imgn.script.internal.compiler;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.OverloadableOperator;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.EventHandler;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The identities of lambdas (milestone 6 design 1.6): a lambda's module, its enclosing function's identity, its
/// ordinal and its fingerprint, the first 64 bits of the SHA-256 of its canonical text, in UTF-8.
///
/// The canonical text names the lambda's parameter types, the names and types of its captures, and its syntax
/// tree: each node by its kind, then its parts in order (names, literals, written types, nested nodes, lists of
/// them), with no position or comment, so that the same source gives the same text in every compilation, and
/// only a change to the lambda's own syntax, types or captures changes it. The tree is walked with a stack of its
/// own, so that a deeply nested body cannot overflow the compiler's.
public final class CanonicalSyntax {

    private static final String DIGEST = "SHA-256";

    private CanonicalSyntax() {}

    /// Returns the identity of `lambda`, of the module `moduleName`.
    public static FunctionIdentity identityOf(String moduleName, LambdaSymbol lambda) {
        var enclosing = switch (lambda.enclosing()) {
            case null -> FunctionIdentity.function(moduleName, ScriptStacks.INITIALIZER_FUNCTION_NAME);
            case FunctionSymbol function -> identityOf(moduleName, function);
            case LambdaSymbol outer -> identityOf(moduleName, outer);
        };
        return FunctionIdentity.lambda(enclosing, lambda.ordinal(), fingerprintOf(lambda));
    }

    /// Returns the identity of the function `function` of the module `moduleName` (milestone 6 design 1.6): a
    /// declared handler's is its event's path and its ordinal, an operator's its qualified name and its
    /// parameter types (`Meters.operator -(Meters,Meters)`), since a type may define one operator several
    /// times, and any other function's its qualified name.
    public static FunctionIdentity identityOf(String moduleName, FunctionSymbol function) {
        var eventPath = function.eventPath();
        if (eventPath != null) {
            return FunctionIdentity.handler(moduleName, eventPath, function.handlerOrdinal());
        }
        if (function.owner() != null && OverloadableOperator.isOperatorFunction(function.name())) {
            return FunctionIdentity.function(moduleName, operatorNameOf(moduleName, function));
        }
        return FunctionIdentity.function(moduleName, function.qualifiedName());
    }

    /// Returns the name of the operator `function` of the module `moduleName` in its identity: its qualified
    /// name and its parameter types, named as its own module names them, wherever the identity is computed.
    private static String operatorNameOf(String moduleName, FunctionSymbol function) {
        return CompilingModule.compile(moduleName, () -> {
            var text = new StringBuilder(function.qualifiedName()).append('(');
            appendTypes(text, function.parameterTypes());
            return text.append(')').toString();
        });
    }

    /// Returns the fingerprint of `lambda`: the first 64 bits of the SHA-256 of [#textOf(LambdaSymbol)], with
    /// the types written as its own module names them, so that the fingerprint is the same in every module that
    /// links its value (milestone 6 design 6.6).
    public static long fingerprintOf(LambdaSymbol lambda) {
        return hashOf(CompilingModule.compile(lambda.module(), () -> textOf(lambda)));
    }

    /// Returns the body fingerprint of the declared handler written as `handler` in the module `moduleName`,
    /// whose parameters are of `parameterTypes` (milestone 7 design 7.3): computed as a lambda's is, from its
    /// parameter types, its captures (a handler has none) and its syntax, so that only a change to the
    /// handler's own code changes it.
    public static long handlerFingerprintOf(String moduleName, List<Type> parameterTypes, EventHandler handler) {
        return hashOf(CompilingModule.compile(moduleName, () -> handlerTextOf(parameterTypes, handler)));
    }

    private static String handlerTextOf(List<Type> parameterTypes, EventHandler handler) {
        var text = new StringBuilder("parameters(");
        appendTypes(text, parameterTypes);
        text.append(") captures() ");
        appendSyntax(text, handler);
        return text.toString();
    }

    /// Returns the first 64 bits of the SHA-256 of `canonicalText`, in UTF-8.
    private static long hashOf(String canonicalText) {
        try {
            var digest = MessageDigest.getInstance(DIGEST).digest(canonicalText.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("every Java platform supports " + DIGEST, exception);
        }
    }

    /// Returns the canonical text of `lambda`: its parameter types, its captures' names and types, then its syntax.
    public static String textOf(LambdaSymbol lambda) {
        var text = new StringBuilder("parameters(");
        appendTypes(text, lambda.type().parameterTypes());
        text.append(") captures(");
        var first = true;
        for (var capture : lambda.captures()) {
            if (!first) {
                text.append(',');
            }
            first = false;
            text.append(capture.variable().name())
                    .append(':')
                    .append(capture.variable().type().displayName());
        }
        text.append(") ");
        appendSyntax(text, lambda.syntax());
        return text.toString();
    }

    private static void appendTypes(StringBuilder text, List<Type> types) {
        for (var index = 0; index < types.size(); index++) {
            if (index > 0) {
                text.append(',');
            }
            text.append(types.get(index).displayName());
        }
    }

    /// Appends the canonical text of `root`, a syntax node, to `text`: a record as its simple name and its
    /// components but its positions in parentheses, a list in brackets, a string quoted, and any other value
    /// (a number, a boolean, an enum constant) as its text.
    private static void appendSyntax(StringBuilder text, Object root) {
        // Each entry is a part still to write, or a closing token already decided.
        var pending = new ArrayDeque<Object>();
        pending.push(root);
        while (!pending.isEmpty()) {
            var part = pending.pop();
            switch (part) {
                case Absent _ -> text.append("null ");
                case Closing closing -> text.append(closing.token()).append(' ');
                case String string -> appendString(text, string);
                case List<?> list -> {
                    text.append("[ ");
                    pending.push(new Closing("]"));
                    for (var index = list.size() - 1; index >= 0; index--) {
                        push(pending, list.get(index));
                    }
                }
                case Record record -> pushRecord(text, pending, record);
                case Number _, Boolean _, Character _, Enum<?> _ ->
                    text.append(part).append(' ');
                default -> throw new IllegalStateException("not a part of the syntax tree: " + part.getClass());
            }
        }
    }

    private static void pushRecord(StringBuilder text, ArrayDeque<Object> pending, Record record) {
        var type = record.getClass();
        text.append(type.getSimpleName()).append("( ");
        pending.push(new Closing(")"));
        var components = type.getRecordComponents();
        for (var index = components.length - 1; index >= 0; index--) {
            var component = components[index];
            if (component.getType() == SourceSpan.class) {
                continue;
            }
            try {
                var value = component.getAccessor().invoke(record);
                if (value == null
                        && record instanceof TypeSyntax.Named
                        && component.getName().equals("module")) {
                    // Only a type written with its module writes one (milestone 6 plan amendment 63).
                    continue;
                }
                push(pending, value);
            } catch (IllegalAccessException | InvocationTargetException exception) {
                throw new IllegalStateException("the syntax tree cannot be read: " + type, exception);
            }
        }
    }

    private static void appendString(StringBuilder text, String string) {
        text.append('"');
        for (var index = 0; index < string.length(); index++) {
            var character = string.charAt(index);
            if (character == '"' || character == '\\') {
                text.append('\\');
            }
            text.append(character);
        }
        text.append("\" ");
    }

    /// Pushes `part` onto `pending`, an absent part as [Absent].
    private static void push(ArrayDeque<Object> pending, @Nullable Object part) {
        pending.push(part == null ? new Absent() : part);
    }

    /// A part that is absent: a `null` component, such as a type left out.
    private record Absent() {}

    /// The token that closes a record or a list, written once its parts are.
    private record Closing(String token) {}
}
