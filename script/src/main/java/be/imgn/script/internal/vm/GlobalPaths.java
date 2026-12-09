package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.PredeclaredNames;
import be.imgn.script.internal.syntax.Lexer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// The rules for the paths of global definitions (design 3.1): one or more segments separated by `.`, each an
/// identifier that is not a keyword nor `_`, the first not a predeclared name (so that `math.foo` cannot extend a
/// built-in namespace).
public final class GlobalPaths {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final String WILDCARD = "_";

    private GlobalPaths() {}

    /// Checks that `path` can name a global definition.
    ///
    /// @throws IllegalArgumentException if it cannot, saying why
    public static void validate(String path) {
        var segments = path.split("\\.", -1);
        for (var segment : segments) {
            var problem = segmentProblem(segment);
            if (problem != null) {
                throw invalid(path, problem);
            }
        }
        if (PredeclaredNames.isPredeclared(segments[0])) {
            throw invalid(path, "'" + segments[0] + "' is a built-in name");
        }
    }

    /// Checks that `name` can name a definition at a one-segment path, such as a declared Java class (milestone 3
    /// design 1.4): an identifier that is not a keyword, `_` nor a predeclared name.
    ///
    /// @param description how the message names what `name` would name, such as `script name of class
    ///     com.example.Monster`
    /// @throws IllegalArgumentException if it cannot, saying why
    public static void validateName(String name, String description) {
        var problem = segmentProblem(name);
        if (problem == null && PredeclaredNames.isPredeclared(name)) {
            problem = "'" + name + "' is a built-in name";
        }
        if (problem != null) {
            throw new IllegalArgumentException("'" + name + "' is not a valid " + description + ": " + problem);
        }
    }

    /// Returns the namespaces `path` implies, its proper prefixes, shortest first: `a` and `a.b` for `a.b.c`.
    static List<String> namespacesOf(String path) {
        var namespaces = new ArrayList<String>();
        for (var dot = path.indexOf('.'); dot >= 0; dot = path.indexOf('.', dot + 1)) {
            namespaces.add(path.substring(0, dot));
        }
        return namespaces;
    }

    /// Returns why `segment` cannot be a segment of a path, or `null` if it can.
    private static @Nullable String segmentProblem(String segment) {
        if (!IDENTIFIER.matcher(segment).matches() || WILDCARD.equals(segment)) {
            return "'" + segment + "' is not an identifier";
        }
        if (Lexer.isKeyword(segment)) {
            return "'" + segment + "' is a keyword";
        }
        return null;
    }

    private static IllegalArgumentException invalid(String path, String reason) {
        return new IllegalArgumentException("'" + path + "' is not a valid global name: " + reason);
    }
}
