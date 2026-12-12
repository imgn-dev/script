package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.ValueCodec;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedSchema;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Builds the entries of a save's Java table that the kept state refers to (milestone 7 design 8.1, 8.2): runs
/// each value's codec, found by name (K1), with K2's checks (the codec reads exactly its bytes and returns a
/// non-null instance of its class), each failure a [Mismatch.ValueRejected] at the value's first path; and finds
/// each enum constant among its class's constants. A codec or a constant the engine lacks is asked once
/// ([Mismatch.CodecMissing], [Mismatch.EnumConstantMissing]), at the first path that holds one of its values.
///
/// A host's replacement may be `null` or of another class whatever the positions that hold the entry: the
/// building sink checks it at each position, as any Java value (X3), and refuses `null` where the type is not
/// nullable. Each codec and enum class of the save is looked up in the engine once.
final class JavaValues {

    private static final Set<Answer.Kind> REPLACE = Set.of(Answer.Kind.REPLACE);

    private final SavedSchema schema;
    private final CurrentCode code;
    private final MigrationLog log;
    private final ValueWalk walk;
    private final @Nullable Object[] values;

    /// Whether each entry's value is a host's replacement rather than what the save holds.
    private final boolean[] replaced;

    /// The answers to the missing codecs asked about, by codec index, and to the missing enum constants, by enum
    /// class index and constant name. Looked up only.
    private final Map<Integer, Answer> codecAnswers = new HashMap<>();

    private final Map<Integer, Map<String, Answer>> constantAnswers = new HashMap<>();

    /// The engine's codec of each saved codec, by index, once looked up; a missing one is not kept. Looked up
    /// only.
    private final Map<Integer, CodecTable.Codec> codecs = new HashMap<>();

    /// The constants of each saved enum class by name, by index, once looked up; empty for a class the engine
    /// does not declare as an enum. Looked up only.
    private final Map<Integer, Map<String, Object>> constants = new HashMap<>();

    JavaValues(SavedSchema schema, CurrentCode code, MigrationLog log, ValueWalk walk, int count) {
        this.schema = schema;
        this.code = code;
        this.log = log;
        this.walk = walk;
        this.values = new Object[count];
        this.replaced = new boolean[count];
    }

    /// Returns the value of entry `entry`, `null` if it was not built.
    @Nullable
    Object value(int entry) {
        return values[entry];
    }

    /// Returns whether the value of entry `entry` is a host's replacement, which may be `null`.
    boolean isReplaced(int entry) {
        return replaced[entry];
    }

    /// Builds entry `entry`, written by the codec `codec` as `block`, if the kept state refers to it.
    void codecValue(int entry, int codec, byte[] block) {
        if (!walk.reachesJava(entry)) {
            return;
        }
        var current = codecOf(codec);
        if (current == null) {
            var name = schema.codecs().get(codec);
            var answer = codecAnswers.computeIfAbsent(
                    codec, _ -> log.ask(new Mismatch.CodecMissing(name, walk.javaPath(entry)), REPLACE));
            replace(entry, answer);
            return;
        }
        read(entry, current, block);
    }

    private CodecTable.@Nullable Codec codecOf(int codec) {
        var known = codecs.get(codec);
        if (known != null || codecs.containsKey(codec)) {
            return known;
        }
        var name = schema.codecs().get(codec);
        CodecTable.Codec found = null;
        for (var candidate : code.provider().codecs().codecs()) {
            if (candidate.name().equals(name)) {
                found = candidate;
                break;
            }
        }
        codecs.put(codec, found);
        return found;
    }

    /// Gives entry `entry` the replacement `answer` carries, if it is one.
    private void replace(int entry, Answer answer) {
        if (answer.kind() == Answer.Kind.REPLACE) {
            values[entry] = answer.value();
            replaced[entry] = true;
        }
    }

    private void read(int entry, CodecTable.Codec codec, byte[] block) {
        var input = new DataInputStream(new ByteArrayInputStream(block));
        var result = new Object[1];
        ValueCodec<?> valueCodec = codec.codec();
        var exception = CodecTable.callGuarded(() -> {
            result[0] = valueCodec.read(input);
            return null;
        });
        var reason = exception != null ? failureOf(exception) : checkRead(codec, result[0], remaining(input));
        if (reason == null) {
            values[entry] = result[0];
            return;
        }
        var mismatch = new Mismatch.ValueRejected(walk.javaPath(entry), reason, exception == null ? result[0] : null);
        replace(entry, log.ask(mismatch, REPLACE));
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
        var constant = constantsOf(enumClass).get(name);
        if (constant != null) {
            values[entry] = constant;
            return;
        }
        var className = schema.enumClasses().get(enumClass);
        Supplier<Mismatch> mismatch = () -> new Mismatch.EnumConstantMissing(className, name, walk.javaPath(entry));
        var answer = constantAnswers
                .computeIfAbsent(enumClass, _ -> new HashMap<>())
                .computeIfAbsent(name, _ -> log.ask(mismatch.get(), REPLACE));
        replace(entry, answer);
    }

    private Map<String, Object> constantsOf(int enumClass) {
        return constants.computeIfAbsent(enumClass, _ -> {
            var className = schema.enumClasses().get(enumClass);
            var javaClass = TypeMatcher.javaClassOf(code.provider().declaredClassType(className));
            var found = javaClass == null ? null : javaClass.getEnumConstants();
            var byName = new HashMap<String, Object>();
            if (found != null) {
                for (var constant : found) {
                    byName.putIfAbsent(((Enum<?>) constant).name(), constant);
                }
                SaveWork.charge(found.length + 1L);
            }
            return byName;
        });
    }
}
