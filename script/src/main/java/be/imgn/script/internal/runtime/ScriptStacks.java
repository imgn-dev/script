package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptStackFrame;
import be.imgn.script.internal.semantics.OverloadableOperator;
import java.util.Arrays;
import java.util.List;

/// Extracts the script frames from a Java stack trace (`docs/design/05-06-traps.md` 5.6).
///
/// Script classes are defined by script class loaders whose names start with [#LOADER_NAME_PREFIX] followed by the
/// module name, and stack trace elements carry their loader's name, so script frames are recognised without holding
/// on to the classes.
public final class ScriptStacks {

    /// The prefix of every script class loader's name; the module name follows it.
    public static final String LOADER_NAME_PREFIX = "script:";

    /// The name of the generated method holding a module's top-level statements.
    public static final String INITIALIZER_METHOD_NAME = "$initialize";

    /// The prefix of the name of the generated method that computes the initial value of a module variable; the
    /// variable's name follows it.
    public static final String VARIABLE_INITIALIZER_PREFIX = "$init$";

    /// How a stack frame names the module initialiser.
    public static final String INITIALIZER_FUNCTION_NAME = "<module initialiser>";

    /// The name of the generated method that runs a snippet, and of its class in the package `script` (milestone 2
    /// design 6.2).
    public static final String SNIPPET_METHOD_NAME = "$snippet";

    /// How a stack frame names a snippet, as its module and as its function, and the name of a snippet's unit and
    /// source. It is not an identifier, so no module can have it.
    public static final String SNIPPET_NAME = "<snippet>";

    /// What joins a type's name and its method's in the name of the method's static method.
    private static final char TYPE_SEPARATOR = '$';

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
        var functionName = functionNameOf(methodName);
        return new ScriptStackFrame(moduleName, sourceName, functionName, element.getLineNumber());
    }

    /// Returns how a frame names the function of the method `methodName`: the module initialiser for its methods, a
    /// snippet for its method, `T.m` for the method `T$m` of a type's method, `T.operator *` for the method
    /// `T$operator$multiply$k` of an operator definition (milestone 4 design 7.10), and otherwise the function the
    /// method compiles.
    private static String functionNameOf(String methodName) {
        if (isInitializerMethod(methodName)) {
            return INITIALIZER_FUNCTION_NAME;
        }
        if (methodName.equals(SNIPPET_METHOD_NAME)) {
            return SNIPPET_NAME;
        }
        var separator = methodName.indexOf(TYPE_SEPARATOR);
        if (separator < 0) {
            return methodName;
        }
        var member = OverloadableOperator.displayNameOf(methodName.substring(separator + 1));
        return methodName.substring(0, separator) + "." + member.replace(TYPE_SEPARATOR, '.');
    }

    /// Returns whether `methodName` names a method of the module initialiser: `$initialize`, the parts
    /// a large initialiser is split into (`$initialize$part1`...), or a module variable's initialiser
    /// (`$init$score`). Script names never contain `$`, so no function's method can match.
    static boolean isInitializerMethod(String methodName) {
        return methodName.startsWith(INITIALIZER_METHOD_NAME) || methodName.startsWith(VARIABLE_INITIALIZER_PREFIX);
    }
}
