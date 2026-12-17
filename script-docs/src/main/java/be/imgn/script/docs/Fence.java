package be.imgn.script.docs;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// The info string of a fenced code block of the guide: what the block holds, and how the build checks it.
///
/// - `java`: Java code that occurs verbatim in an example that the tests compile and run;
/// - `script`: script code that compiles and prints what its `// expect:` comments say;
/// - `script invalid`: script code that does not compile, with the errors its `// expect error` comments say;
/// - `script trap`: script code that traps where its `// expect trap:` comment says;
/// - `xml`, `shell` and `text`: anything else, which is not checked.
///
/// A `script` fence may end with `fixture=NAME`, the simple name of the class, in the page's example package,
/// that gives the engine the block runs on, such as `script fixture=Heroes` or `script trap fixture=Heroes`.
///
/// @param kind what the block holds
/// @param fixture the name of the block's fixture, or `null` for the default one
record Fence(Kind kind, @Nullable String fixture) {

    /// The fence infos that are not script code, which take no fixture.
    static final String OTHERS = "java, xml, shell, text";

    private static final Pattern SCRIPT =
            Pattern.compile("script(?: (invalid|trap))?(?: fixture=([A-Z][A-Za-z0-9]*))?");

    /// Returns the fence an info string stands for.
    ///
    /// @return the fence, or an empty optional if the info string is none of the guide's
    static Optional<Fence> parse(String info) {
        var kind = switch (info) {
            case "java" -> Kind.JAVA;
            case "xml" -> Kind.XML;
            case "shell" -> Kind.SHELL;
            case "text" -> Kind.TEXT;
            default -> null;
        };
        if (kind != null) {
            return Optional.of(new Fence(kind, null));
        }
        var matcher = SCRIPT.matcher(info);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        var marker = matcher.group(1);
        var scriptKind =
                marker == null ? Kind.SCRIPT : marker.equals("invalid") ? Kind.SCRIPT_INVALID : Kind.SCRIPT_TRAP;
        return Optional.of(new Fence(scriptKind, matcher.group(2)));
    }

    /// What a code block holds.
    enum Kind {
        JAVA,
        SCRIPT,
        SCRIPT_INVALID,
        SCRIPT_TRAP,
        XML,
        SHELL,
        TEXT;

        /// Whether the block is script code, which the theme highlights.
        boolean isScript() {
            return this == SCRIPT || this == SCRIPT_INVALID || this == SCRIPT_TRAP;
        }
    }
}
