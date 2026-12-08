package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptStackFrame;
import java.util.Arrays;
import java.util.List;

/// Extracts the script frames from a Java stack trace (DESIGN.md 5.6).
///
/// Script classes are defined by script class loaders whose names start with [#LOADER_NAME_PREFIX] followed by the
/// module name, and stack trace elements carry their loader's name, so script frames are recognised without holding
/// on to the classes.
public final class ScriptStacks {

    /// The prefix of every script class loader's name; the module name follows it.
    public static final String LOADER_NAME_PREFIX = "script:";

    /// The name of the generated method holding a module's top-level statements.
    public static final String INITIALIZER_METHOD_NAME = "$initialize";

    /// How a stack frame names the module initialiser.
    public static final String INITIALIZER_FUNCTION_NAME = "<module initialiser>";

    private ScriptStacks() {}

    /// Returns the script frames of `stackTrace`, innermost first.
    public static List<ScriptStackFrame> scriptFrames(StackTraceElement[] stackTrace) {
        return Arrays.stream(stackTrace)
                .filter(ScriptStacks::isScriptFrame)
                .map(ScriptStacks::toScriptFrame)
                .toList();
    }

    private static boolean isScriptFrame(StackTraceElement element) {
        var loaderName = element.getClassLoaderName();
        return loaderName != null && loaderName.startsWith(LOADER_NAME_PREFIX);
    }

    private static ScriptStackFrame toScriptFrame(StackTraceElement element) {
        var loaderName = element.getClassLoaderName();
        var moduleName = loaderName == null ? "" : loaderName.substring(LOADER_NAME_PREFIX.length());
        var fileName = element.getFileName();
        var sourceName = fileName == null ? moduleName : fileName;
        var methodName = element.getMethodName();
        // The initialiser may be split into parts named $initialize$part1, $initialize$part2...
        var functionName = methodName.startsWith(INITIALIZER_METHOD_NAME) ? INITIALIZER_FUNCTION_NAME : methodName;
        return new ScriptStackFrame(moduleName, sourceName, functionName, element.getLineNumber());
    }
}
