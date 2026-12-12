package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.ValueCodec;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SavedSchema;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Builds the entries of a save's Java table that the kept state refers to (milestone 7 design 8.1, 8.2): runs
/// each value's codec, found by name (K1), with K2's checks (the codec reads exactly its bytes and returns a
/// non-null instance of its class), each failure a [Mismatch.ValueRejected] at the value's first path; and finds
/// each enum constant among its class's constants. A codec or a constant the engine lacks is asked once
/// ([Mismatch.CodecMissing], [Mismatch.EnumConstantMissing]), at the first path that holds one of its values.
final class JavaValues {

    private static final Set<Answer.Kind> REPLACE = Set.of(Answer.Kind.REPLACE);

    private final SavedSchema schema;
    private final CurrentCode code;
    private final MigrationLog log;
    private final ValueWalk walk;
    private final @Nullable Object[] values;

    /// The answers to the codecs and enum constants asked about, by name. Looked up only.
    private final Map<String, Answer> answers = new HashMap<>();

    JavaValues(SavedSchema schema, CurrentCode code, MigrationLog log, ValueWalk walk, int count) {
        this.schema = schema;
        this.code = code;
        this.log = log;
        this.walk = walk;
        this.values = new Object[count];
    }

    /// Returns the value of entry `entry`, `null` if it was not built.
    @Nullable
    Object value(int entry) {
        return values[entry];
    }

    /// Builds entry `entry`, written by the codec `codec` as `block`, if the kept state refers to it.
    void codecValue(int entry, int codec, byte[] block) {
        if (!walk.reachesJava(entry)) {
            return;
        }
        var name = schema.codecs().get(codec);
        var current = codecNamed(name);
        if (current == null) {
            values[entry] = missing("codec " + name, new Mismatch.CodecMissing(name, walk.javaPath(entry)));
            return;
        }
        values[entry] = read(entry, current, block);
    }

    private CodecTable.@Nullable Codec codecNamed(String name) {
        for (var codec : code.provider().codecs().codecs()) {
            if (codec.name().equals(name)) {
                return codec;
            }
        }
        return null;
    }

    /// Returns the answer's replacement, asking `mismatch` the first time `key` is met.
    private @Nullable Object missing(String key, Mismatch mismatch) {
        var answer = answers.get(key);
        if (answer == null) {
            answer = log.ask(mismatch, REPLACE);
            answers.put(key, answer);
        }
        return answer.value();
    }

    private @Nullable Object read(int entry, CodecTable.Codec codec, byte[] block) {
        var input = new DataInputStream(new ByteArrayInputStream(block));
        var result = new Object[1];
        ValueCodec<?> valueCodec = codec.codec();
        var exception = CodecTable.callGuarded(() -> {
            result[0] = valueCodec.read(input);
            return null;
        });
        var reason = exception != null ? failureOf(exception) : checkRead(codec, result[0], remaining(input));
        if (reason == null) {
            return result[0];
        }
        var mismatch = new Mismatch.ValueRejected(walk.javaPath(entry), reason, exception == null ? result[0] : null);
        var answer = log.ask(mismatch, REPLACE);
        return answer.kind() == Answer.Kind.REPLACE ? answer.value() : null;
    }

    private static String failureOf(Exception exception) {
        return exception instanceof EOFException
                ? "the codec read past the end of its bytes"
                : "the codec threw " + exception;
    }

    private static int remaining(DataInputStream input) {
        try {
            return input.available();
        } catch (IOException exception) {
            throw new IllegalStateException("an in-memory stream failed", exception);
        }
    }

    private static @Nullable String checkRead(CodecTable.Codec codec, @Nullable Object value, int remaining) {
        if (remaining > 0) {
            return "the codec left " + remaining + " of its bytes unread";
        }
        if (value == null) {
            return "the codec returned null";
        }
        if (!codec.type().isInstance(value)) {
            return "the codec returned "
                    + TypeMatcher.withArticle(value.getClass().getName()) + ", not "
                    + TypeMatcher.withArticle(codec.type().getName());
        }
        return null;
    }

    /// Gives entry `entry` the object `object`, passed by identity in a reload's round trip (plan refinement 9).
    void identityValue(int entry, Object object) {
        if (walk.reachesJava(entry)) {
            values[entry] = object;
        }
    }

    /// Builds entry `entry`, the constant `name` of the enum class `enumClass`, if the kept state refers to it.
    void enumConstant(int entry, int enumClass, String name) {
        if (!walk.reachesJava(entry)) {
            return;
        }
        var className = schema.enumClasses().get(enumClass);
        var constant = constantOf(className, name);
        values[entry] = constant != null
                ? constant
                : missing(
                        "enum " + className + "." + name,
                        new Mismatch.EnumConstantMissing(className, name, walk.javaPath(entry)));
    }

    private @Nullable Object constantOf(String className, String name) {
        var javaClass = TypeMatcher.javaClassOf(code.provider().declaredClassType(className));
        var constants = javaClass == null ? null : javaClass.getEnumConstants();
        if (constants == null) {
            return null;
        }
        for (var constant : constants) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        return null;
    }
}
