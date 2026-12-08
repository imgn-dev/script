package be.imgn.script.internal.compiler;

import be.imgn.script.internal.syntax.Lexer;
import java.util.regex.Pattern;

/// The rules for module names (milestone 0 design 3): a module name is an identifier that is not a keyword, and by
/// default it is derived from the source name.
public final class ModuleNames {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final String SCRIPT_EXTENSION = ".script";

    private ModuleNames() {}

    /// Returns whether `name` can name a module.
    public static boolean isValid(String name) {
        return IDENTIFIER.matcher(name).matches() && !"_".equals(name) && !Lexer.isKeyword(name);
    }

    /// Returns the module name derived from a source name: the part after the last `/`, without a `.script`
    /// extension (`scripts/combat.script` gives `combat`). The result may not be a valid module name.
    public static String fromSourceName(String sourceName) {
        var fileName = sourceName.substring(sourceName.lastIndexOf('/') + 1);
        return fileName.endsWith(SCRIPT_EXTENSION)
                ? fileName.substring(0, fileName.length() - SCRIPT_EXTENSION.length())
                : fileName;
    }
}
