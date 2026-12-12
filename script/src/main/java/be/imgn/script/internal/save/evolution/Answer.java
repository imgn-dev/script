package be.imgn.script.internal.save.evolution;

import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What a [be.imgn.script.Resolution] says, as the matcher reads it (milestone 7 design 9.5): its kind and its
/// arguments. Immutable.
///
/// @param kind what to do
/// @param name the name of `rename`, or the function of `rebind`; `null` otherwise
/// @param module the module of `rebind`; `null` otherwise
/// @param value the value of `replace`, which may be `null`
/// @param converter the converter of `convert`; `null` otherwise
public record Answer(
        Kind kind,
        @Nullable String name,
        @Nullable String module,
        @Nullable Object value,
        @Nullable Function<@Nullable Object, @Nullable Object> converter) {

    /// Returns an answer of `kind` without arguments.
    public static Answer of(Kind kind) {
        return new Answer(kind, null, null, null, null);
    }

    /// Returns how a report names the answer: `rename("health")`, `replace(3)`, `convert(…)`.
    public String text() {
        return switch (kind) {
            case RENAME -> "rename(\"" + name + "\")";
            case REPLACE -> "replace(" + value + ")";
            case CONVERT -> "convert(…)";
            case REBIND -> "rebind(\"" + module + "\", \"" + name + "\")";
            default -> kind.text() + "()";
        };
    }

    /// The kinds of answers.
    public enum Kind {
        FAIL("fail"),
        ACCEPT("accept"),
        DROP("drop"),
        RESET("reset"),
        RENAME("rename"),
        REPLACE("replace"),
        CONVERT("convert"),
        REBIND("rebind"),
        UNAVAILABLE("unavailable"),
        CANCEL("cancel");

        private final String text;

        Kind(String text) {
            this.text = text;
        }

        /// Returns the name of the factory of [be.imgn.script.Resolution] that gives this kind.
        public String text() {
            return text;
        }
    }
}
