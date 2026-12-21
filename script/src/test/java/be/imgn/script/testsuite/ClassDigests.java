package be.imgn.script.testsuite;

import be.imgn.script.internal.compiler.GeneratedClass;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/// The SHA-256 of every class the unmetered script suite compiles, against the committed digest of milestone
/// 7's classes (milestone 8 design MS2, plan refinement 16): an unmetered engine emits exactly the classes it
/// emitted before metering existed.
///
/// A class is keyed by where it comes from. A unit of a file's run, a module's, a snippet's or a global
/// variable's bridge, by the file's source name, the class's position among the classes the run compiled, and
/// its binary name or unit name: a file that reloads or restores compiles a module more than once, each time a
/// class of its own. An engine's own unit, an adapter or the event bridge, by its unit name alone, the event
/// bridge's with a hash of the engine's events ([TestEngines]), whichever file or test class made the engine
/// compile it.
///
/// The committed file, `src/test/resources/classes/unmetered.sha256`, holds one `DIGEST KEY` line per class,
/// sorted by key. It is written only when the system property `classes.digest.output` names it, by a full build
/// (`./mvnw -B verify -Dclasses.digest.output=$PWD/script/src/test/resources/classes/unmetered.sha256`): the
/// writer keeps every line the file has, adds the keys it lacks, and fails on a key the run met with another
/// digest, so no key ever carries two. It is never regenerated: a changed class fails until a step removes its
/// lines on purpose: the step that gave every method a `CharacterRangeTable` (design 5.6) removed the lines of the
/// suite files' classes and wrote them again, and the step that gave every class its call sites' methods and its
/// `$link` (design 5.20.4) removed every line and wrote them all again.
final class ClassDigests {

    /// The system property naming the file to write.
    static final String OUTPUT_PROPERTY = "classes.digest.output";

    private static final String RESOURCE = "/classes/unmetered.sha256";

    private static final int DIGEST_CHARACTERS = 64;

    /// The digest of each engine unit captured so far by this test JVM, by key.
    private static final Map<String, String> ENGINE_UNITS = new ConcurrentHashMap<>();

    /// The keys of engine units captured with two digests.
    private static final Map<String, String> ENGINE_CONFLICTS = new ConcurrentHashMap<>();

    /// The digest of each class of a file's run captured so far, by key, when the file is being written.
    private static final Map<String, String> FILE_UNITS = new ConcurrentHashMap<>();

    private ClassDigests() {}

    /// Returns whether this run writes the digest file instead of checking it.
    static boolean generating() {
        return System.getProperty(OUTPUT_PROPERTY) != null;
    }

    /// Returns the problems of the classes the run of the file `sourceName` compiled unmetered, in order: a class
    /// whose key has no digest or another digest in the committed file; when writing it, a key met with two
    /// digests.
    static List<String> fileProblems(String sourceName, List<GeneratedClass> classes) {
        var problems = new ArrayList<String>();
        for (var index = 0; index < classes.size(); index++) {
            var generatedClass = classes.get(index);
            var key = sourceName + " " + index + " " + generatedClass.binaryName();
            var digest = digestOf(generatedClass.classBytes());
            if (generating()) {
                var previous = FILE_UNITS.putIfAbsent(key, digest);
                if (previous != null && !previous.equals(digest)) {
                    problems.add("the class " + key + " was compiled with two digests");
                }
            } else {
                problemOf(key, digest, Committed.DIGESTS).ifPresent(problems::add);
            }
        }
        return problems;
    }

    /// Records `classBytes`, the class of the engine unit `key`, captured by an engine of the suite.
    static void engineUnit(String key, byte[] classBytes) {
        var digest = digestOf(classBytes);
        var previous = ENGINE_UNITS.putIfAbsent(key, digest);
        if (previous != null && !previous.equals(digest)) {
            ENGINE_CONFLICTS.put(key, digest);
        }
    }

    /// Returns the problems of the engine units captured so far: a key met with two digests, a key with no digest
    /// or another digest in the committed file. When writing the file, writes it first, with every class captured
    /// so far.
    ///
    /// @throws UncheckedIOException if the file cannot be written
    static List<String> engineProblems() {
        var problems = new ArrayList<String>();
        new TreeMap<>(ENGINE_CONFLICTS)
                .keySet()
                .forEach(key -> problems.add("the engine unit " + key + " was compiled with two digests"));
        var engineUnits = new TreeMap<>(ENGINE_UNITS);
        if (generating()) {
            problems.addAll(write(Path.of(System.getProperty(OUTPUT_PROPERTY)), engineUnits));
            return problems;
        }
        engineUnits.forEach(
                (key, digest) -> problemOf(key, digest, Committed.DIGESTS).ifPresent(problems::add));
        return problems;
    }

    private static Optional<String> problemOf(String key, String digest, Map<String, String> committed) {
        var expected = committed.get(key);
        if (expected == null) {
            return Optional.of("the unmetered class " + key + " has no committed digest");
        }
        if (!expected.equals(digest)) {
            return Optional.of("the unmetered class " + key + " differs from its committed digest");
        }
        return Optional.empty();
    }

    /// Writes `file`: its own lines, then the keys of the files' classes and of `engineUnits` it lacks; returns the
    /// keys whose digest differs from the file's.
    private static List<String> write(Path file, Map<String, String> engineUnits) {
        var lines = Files.exists(file) ? parse(readAll(file)) : new TreeMap<String, String>();
        var problems = new ArrayList<String>();
        var captured = new TreeMap<String, String>(FILE_UNITS);
        captured.putAll(engineUnits);
        captured.forEach((key, digest) -> {
            var previous = lines.putIfAbsent(key, digest);
            if (previous != null && !previous.equals(digest)) {
                problems.add("the class " + key + " differs from the digest the file holds");
            }
        });
        var text = new StringBuilder();
        lines.forEach(
                (key, digest) -> text.append(digest).append(' ').append(key).append('\n'));
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return problems;
    }

    private static String readAll(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static Map<String, String> parse(String text) {
        var digests = new TreeMap<String, String>();
        for (var line : text.lines().toList()) {
            if (line.length() > DIGEST_CHARACTERS) {
                digests.put(line.substring(DIGEST_CHARACTERS + 1), line.substring(0, DIGEST_CHARACTERS));
            }
        }
        return digests;
    }

    private static String digestOf(byte[] classBytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(classBytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("the JDK has no SHA-256", exception);
        }
    }

    /// The committed digests, read once.
    private static final class Committed {

        static final Map<String, String> DIGESTS = load();

        private static Map<String, String> load() {
            try (@Nullable InputStream input = ClassDigests.class.getResourceAsStream(RESOURCE)) {
                if (input == null) {
                    return Map.of();
                }
                return parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
    }
}
