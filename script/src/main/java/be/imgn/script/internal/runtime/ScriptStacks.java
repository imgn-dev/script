package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptStackFrame;
import be.imgn.script.internal.semantics.OverloadableOperator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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

    /// The prefix of the name of a global variable's bridge unit (milestone 4 design 8.3), which its path follows. It
    /// is not an identifier, so no module can have it.
    public static final String GLOBAL_BRIDGE_UNIT_PREFIX = "<global ";

    /// The suffix of the name of an exported function's host bridge (milestone 4 design 8.3): `f$host` for `f`.
    public static final String HOST_BRIDGE_SUFFIX = "$host";

    /// The prefix of the name of a map type's lookup helper (milestone 5 design 5.3), its number following it.
    public static final String FIND_HELPER_PREFIX = "$find$";

    /// The prefix of the name of a map type's insertion helper (milestone 5 design 5.3), its number following it.
    public static final String SLOT_HELPER_PREFIX = "$slot$";

    /// The prefix of the name of a collection type's equality helper (milestone 5 design 5.3), its number following it.
    public static final String EQUALS_HELPER_PREFIX = "$equals$";

    /// The prefix of the name of a collection type's text helper (milestone 5 design 5.3), its number following it.
    public static final String TEXT_HELPER_PREFIX = "$text$";

    /// What joins a type's name and its method's in the name of the method's static method.
    private static final char TYPE_SEPARATOR = '$';

    private ScriptStacks() {}

    /// Returns the script frames of `stackTrace`, innermost first. The frame of an exported function's host bridge
    /// `f$host` (milestone 4 design 8.3) is left out when it called `f`, whose own frame already shows the
    /// function; it shows as `f` when the bridge itself raised the trap, through a record's accessor or
    /// constructor. The frames of collection helpers are left out too (milestone 5 design 5.3).
    public static List<ScriptStackFrame> scriptFrames(StackTraceElement[] stackTrace) {
        var frames = new ArrayList<ScriptStackFrame>();
        for (var index = 0; index < stackTrace.length; index++) {
            var element = stackTrace[index];
            var callsItsFunction = index > 0 && isBridgeCalling(element, stackTrace[index - 1]);
            if (isScriptFrame(element) && !callsItsFunction && !isHelperMethod(element.getMethodName())) {
                frames.add(toScriptFrame(element));
            }
        }
        return List.copyOf(frames);
    }

    /// Returns whether `element` is the frame of a host bridge `f$host` and `callee`, the frame it called, is the
    /// frame of `f` in the same class.
    private static boolean isBridgeCalling(StackTraceElement element, StackTraceElement callee) {
        var methodName = element.getMethodName();
        return methodName.endsWith(HOST_BRIDGE_SUFFIX)
                && callee.getMethodName().equals(functionOfBridge(methodName))
                && callee.getClassName().equals(element.getClassName())
                && Objects.equals(callee.getClassLoaderName(), element.getClassLoaderName());
    }

    /// Returns the name of the function whose host bridge is the method `methodName`.
    private static String functionOfBridge(String methodName) {
        return methodName.substring(0, methodName.length() - HOST_BRIDGE_SUFFIX.length());
    }

    /// Returns whether `methodName` names a collection helper (milestone 5 design 5.3): it has no line numbers of
    /// its own, so a trap inside it shows at the line of the expression that called it.
    private static boolean isHelperMethod(String methodName) {
        return methodName.startsWith(FIND_HELPER_PREFIX)
                || methodName.startsWith(SLOT_HELPER_PREFIX)
                || methodName.startsWith(EQUALS_HELPER_PREFIX)
                || methodName.startsWith(TEXT_HELPER_PREFIX);
    }

    /// Returns whether `element` is the frame of a script's code. A global variable's bridge, which the host
    /// calls to read or write the variable, runs no script code: it has no frame, so its traps name no module.
    private static boolean isScriptFrame(StackTraceElement element) {
        var loaderName = element.getClassLoaderName();
        return loaderName != null
                && loaderName.startsWith(LOADER_NAME_PREFIX)
                && !loaderName.startsWith(GLOBAL_BRIDGE_UNIT_PREFIX, LOADER_NAME_PREFIX.length());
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
    /// `T$operator$multiply$k` of an operator definition (milestone 4 design 7.10), `f` for the host
    /// bridge `f$host` of the exported function `f` (design 8.3), and otherwise the function the method compiles.
    private static String functionNameOf(String methodName) {
        if (isInitializerMethod(methodName)) {
            return INITIALIZER_FUNCTION_NAME;
        }
        if (methodName.equals(SNIPPET_METHOD_NAME)) {
            return SNIPPET_NAME;
        }
        var functionMethod = methodName.endsWith(HOST_BRIDGE_SUFFIX) ? functionOfBridge(methodName) : methodName;
        var separator = functionMethod.indexOf(TYPE_SEPARATOR);
        if (separator < 0) {
            return functionMethod;
        }
        var member = OverloadableOperator.displayNameOf(functionMethod.substring(separator + 1));
        return functionMethod.substring(0, separator) + "." + member.replace(TYPE_SEPARATOR, '.');
    }

    /// Returns whether `methodName` names a method of the module initialiser: `$initialize`, the parts
    /// a large initialiser is split into (`$initialize$part1`...), or a module variable's initialiser
    /// (`$init$score`). Script names never contain `$`, so no function's method can match.
    static boolean isInitializerMethod(String methodName) {
        return methodName.startsWith(INITIALIZER_METHOD_NAME) || methodName.startsWith(VARIABLE_INITIALIZER_PREFIX);
    }
}
