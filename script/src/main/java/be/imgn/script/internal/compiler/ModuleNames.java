package be.imgn.script.internal.compiler;

import be.imgn.script.internal.syntax.Lexer;
import java.util.Comparator;

/// The rules for module names: a module name is one or more **segments** separated by `.`, each an identifier that
/// is neither a keyword nor `_` (`combat`, `monsters.skeleton`). By default it is derived from the source name, whose
/// folders are its first segments.
public final class ModuleNames {

    /// The order of module names that orders the modules of a batch free of each other (language 11.3): segment
    /// by segment from the first, each segment by the UTF-16 code units of its text, and a name before every
    /// longer name it is a prefix of (`a` before `a.b`, `a.b` before `a.c` and before `ab`).
    ///
    /// For valid names it is [String#compareTo(String)]: `.` sorts before every character of a segment (digits,
    /// letters and `_`), so where two names first differ, a segment that ended sorts first, as prefix order wants.
    public static final Comparator<String> ORDER = String::compareTo;

    private static final String SCRIPT_EXTENSION = ".script";

    private ModuleNames() {}

    /// Returns whether `name` can name a module: segments separated by `.`, each an identifier that is neither a
    /// keyword nor `_`.
    public static boolean isValid(String name) {
        var start = 0;
        while (true) {
            var dot = name.indexOf('.', start);
            var end = dot < 0 ? name.length() : dot;
            if (!isSegment(name.substring(start, end))) {
                return false;
            }
            if (dot < 0) {
                return true;
            }
            start = dot + 1;
        }
    }

    /// Returns whether `word` can be one segment of a module name, or the name of a script function or a codec: an
    /// identifier that is neither a keyword nor `_`.
    public static boolean isSegment(String word) {
        return Lexer.isIdentifier(word) && !"_".equals(word) && !Lexer.isKeyword(word);
    }

    /// Returns the message of the [IllegalArgumentException] that refuses `name` as a module name.
    public static String invalidMessage(String name) {
        return "'" + name + "' is not a valid module name: it must be identifiers separated by '.', none of them a"
                + " keyword";
    }

    /// Returns the module name derived from a source name: its path, its segments separated by `/` or `\`, the
    /// last one without a `.script` extension, joined by `.` (`monsters/skeleton.script` gives `monsters.skeleton`,
    /// as `monsters\skeleton.script` does).
    ///
    /// @throws IllegalArgumentException if the source name is empty or absolute (it starts with `/` or `\`, or a
    ///     drive such as `C:`), has an empty, `.` or `..` segment, or a segment that is not a valid segment of a
    ///     module name: the message names the source and says why
    public static String fromSourceName(String sourceName) {
        if (sourceName.isEmpty()) {
            throw notDerivable(sourceName, "it is empty");
        }
        if (isAbsolute(sourceName)) {
            throw notDerivable(sourceName, "it is an absolute path");
        }
        var path = sourceName.endsWith(SCRIPT_EXTENSION)
                ? sourceName.substring(0, sourceName.length() - SCRIPT_EXTENSION.length())
                : sourceName;
        var moduleName = new StringBuilder();
        var start = 0;
        while (true) {
            var end = nextSeparator(path, start);
            var segment = path.substring(start, end);
            if (segment.isEmpty()) {
                throw notDerivable(sourceName, "it has an empty segment");
            }
            if (segment.equals(".") || segment.equals("..")) {
                throw notDerivable(sourceName, "it has a '" + segment + "' segment");
            }
            if (!isSegment(segment)) {
                throw notDerivable(
                        sourceName,
                        "'" + segment + "' is not a module name segment: an identifier that is not a keyword");
            }
            if (!moduleName.isEmpty()) {
                moduleName.append('.');
            }
            moduleName.append(segment);
            if (end == path.length()) {
                return moduleName.toString();
            }
            start = end + 1;
        }
    }

    private static boolean isAbsolute(String sourceName) {
        var first = sourceName.charAt(0);
        return first == '/' || first == '\\' || (sourceName.length() >= 2 && sourceName.charAt(1) == ':');
    }

    /// Returns the index of the first `/` or `\` of `path` from `start`, or its length if there is none.
    private static int nextSeparator(String path, int start) {
        for (var index = start; index < path.length(); index++) {
            var character = path.charAt(index);
            if (character == '/' || character == '\\') {
                return index;
            }
        }
        return path.length();
    }

    private static IllegalArgumentException notDerivable(String sourceName, String reason) {
        return new IllegalArgumentException("source '" + sourceName + "' gives no module name: " + reason
                + "; give the source a module name with Source.withModuleName");
    }
}
