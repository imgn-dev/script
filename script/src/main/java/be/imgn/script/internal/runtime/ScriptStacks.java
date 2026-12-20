package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.SourceLocation;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.OverloadableOperator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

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

    /// What follows [#INITIALIZER_METHOD_NAME] in the name of a part of a large module initialiser, before the
    /// part's number from 1: `$initialize$part1`.
    public static final String INITIALIZER_PART_INFIX = "$part";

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

    /// The prefix of the name of an engine's adapter unit (milestone 6 design 5.2), which the binary name of its
    /// host functional interface follows. It is not an identifier, so no module can have it.
    public static final String ADAPTER_UNIT_PREFIX = "<adapter ";

    /// The name of an engine's event bridge unit (milestone 6 design 9.5). It is not an identifier, so no
    /// module can have it.
    public static final String EVENT_BRIDGE_UNIT_NAME = "<events>";

    /// The prefix of the name of a declared event handler's method (milestone 6 design 9.2): `on$entityHit$1`
    /// for the first handler of `entityHit` in its module, `on$player$enteredArea$1` for `player.enteredArea`.
    /// `on` is a keyword, so no function's method can have it.
    public static final String HANDLER_METHOD_PREFIX = "on$";

    /// How a stack frame names a handler before its event's path: `on entityHit`.
    public static final String HANDLER_NAME_PREFIX = "on ";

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

    /// What joins the name of a lambda's enclosing function's method and the lambda's ordinal in the name of the
    /// lambda's method (milestone 6 design 2.1): `update$lambda$1`.
    public static final String LAMBDA_METHOD_INFIX = "$lambda$";

    /// What joins a type's name and its method's in the name of the method's static method.
    private static final char TYPE_SEPARATOR = '$';

    /// The meter, whose check at a function's entry reports its faults at the call (milestone 8 design TR4).
    private static final String METER_CLASS_NAME = Meter.class.getName();

    private static final String METER_ENTRY = "enter";

    /// The most Java frames a walk of the stack reads, innermost first: the default depth of the JVM's own stack
    /// traces (`MaxJavaStackTraceDepth`), so that a trap's script frames are those its Java stack trace shows.
    private static final int MAX_FRAMES = 1024;

    /// What a frame from a stack trace element has for its bytecode index, which it does not know.
    private static final int UNKNOWN_BCI = -1;

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private ScriptStacks() {}

    /// Returns the script frames of `stackTrace`, innermost first, with the positions of their lines only: a stack
    /// trace element names no class loader to find the unit's positions by. The frame of an exported function's
    /// host bridge `f$host` (milestone 4 design 8.3) is left out when it called `f`, whose own frame already shows
    /// the function; it shows as `f` when the bridge itself raised the trap, through a record's accessor or
    /// constructor. The frames of collection helpers are left out too (milestone 5 design 5.3). A fault raised in
    /// the meter's entry check of a function, a counted limit or a stack overflow there, is reported at the call
    /// (milestone 8 design TR4): the frame of the function entering is left out when a script frame lies below it.
    public static List<ScriptStackFrame> scriptFrames(StackTraceElement[] stackTrace) {
        return trace(stackTrace, _ -> null).frames().stream()
                .map(frame -> frame.resolve(null))
                .toList();
    }

    /// Returns the script frames of the current thread's stack, innermost first, as
    /// [#scriptFrames(StackTraceElement\[\])] selects them, with the functions of its innermost and outermost
    /// frames. Each frame knows its unit and its bytecode index, so its position is that of the expression or
    /// statement it stands at (design 5.6), resolved when it is read.
    public static ScriptTrace trace() {
        return WALKER.walk(
                frames -> trace(frames.limit(MAX_FRAMES).map(JavaFrame::of).toList()));
    }

    /// Returns the script frames of `stackTrace`, the trace of a fault created elsewhere, as
    /// [#trace()] does: the positions of a frame are those of the unit `units` gives for its loader's name, found
    /// by its line, since a stack trace element has no bytecode index.
    public static ScriptTrace trace(StackTraceElement[] stackTrace, Units units) {
        var frames = new ArrayList<JavaFrame>(stackTrace.length);
        for (var element : stackTrace) {
            var loaderName = element.getClassLoaderName();
            frames.add(JavaFrame.of(element, loaderName == null ? null : units.positionsOf(loaderName)));
        }
        return trace(frames);
    }

    private static ScriptTrace trace(List<JavaFrame> stack) {
        var elements = scriptElements(stack);
        var frames =
                List.copyOf(elements.stream().map(ScriptStacks::toScriptFrame).toList());
        return elements.isEmpty()
                ? new ScriptTrace(frames, null, null, Set.of())
                : new ScriptTrace(
                        frames,
                        functionOf(frames.getFirst()),
                        functionOf(frames.getLast()),
                        elements.getFirst().plainTrapMessages());
    }

    /// The frames of `stack` that are script frames, innermost first.
    private static List<JavaFrame> scriptElements(List<JavaFrame> stack) {
        var elements = new ArrayList<JavaFrame>();
        var entering = false;
        for (var index = 0; index < stack.size(); index++) {
            var element = stack.get(index);
            entering |= elements.isEmpty() && isMeterEntry(element);
            var callsItsFunction = index > 0 && isBridgeCalling(element, stack.get(index - 1));
            if (isScriptFrame(element) && !callsItsFunction && !isHelperMethod(element.methodName())) {
                elements.add(element);
            }
        }
        if (entering && elements.size() > 1) {
            elements.removeFirst();
        }
        return elements;
    }

    /// Returns the function whose code the script frame `frame` runs, named as the frame names it.
    private static ScriptFunction functionOf(Frame frame) {
        return new ScriptFunction(kindOf(frame.methodName()), frame.moduleName(), frame.functionName());
    }

    /// Returns the kind of the function whose code the method `methodName` compiles.
    static ScriptFunction.Kind kindOf(String methodName) {
        if (lambdaInfixOf(methodName) >= 0) {
            return ScriptFunction.Kind.LAMBDA;
        }
        if (isInitializerMethod(methodName)) {
            return ScriptFunction.Kind.INITIALIZER;
        }
        if (methodName.equals(SNIPPET_METHOD_NAME)) {
            return ScriptFunction.Kind.SNIPPET;
        }
        return methodName.startsWith(HANDLER_METHOD_PREFIX) ? ScriptFunction.Kind.HANDLER : namedKindOf(methodName);
    }

    /// Returns the kind of the named function or coroutine function whose code the method `methodName`, or the
    /// host bridge `methodName`, compiles.
    private static ScriptFunction.Kind namedKindOf(String methodName) {
        var functionMethod = methodName.endsWith(HOST_BRIDGE_SUFFIX) ? functionOfBridge(methodName) : methodName;
        return coroutineOf(functionMethod) != null ? ScriptFunction.Kind.COROUTINE : ScriptFunction.Kind.FUNCTION;
    }

    /// Returns whether `element` is the frame of the meter's check at a function's entry.
    private static boolean isMeterEntry(JavaFrame element) {
        return element.className().equals(METER_CLASS_NAME)
                && element.methodName().equals(METER_ENTRY);
    }

    /// Returns whether `element` is the frame of a host bridge `f$host` and `callee`, the frame it called, is the
    /// frame of `f` in the same class.
    private static boolean isBridgeCalling(JavaFrame element, JavaFrame callee) {
        var methodName = element.methodName();
        return methodName.endsWith(HOST_BRIDGE_SUFFIX)
                && callee.methodName().equals(functionOfBridge(methodName))
                && callee.className().equals(element.className())
                && Objects.equals(callee.loaderName(), element.loaderName());
    }

    /// Returns the name of the function whose host bridge is the method `methodName`.
    private static String functionOfBridge(String methodName) {
        return methodName.substring(0, methodName.length() - HOST_BRIDGE_SUFFIX.length());
    }

    /// Returns whether `methodName` names a collection helper (milestone 5 design 5.3), or the start method of a
    /// coroutine function (milestone 10 design 4.1): a trap inside it shows at the line of the code that called
    /// it, the `start`.
    private static boolean isHelperMethod(String methodName) {
        return methodName.endsWith(FunctionSymbol.START_METHOD_SUFFIX)
                || methodName.startsWith(FIND_HELPER_PREFIX)
                || methodName.startsWith(SLOT_HELPER_PREFIX)
                || methodName.startsWith(EQUALS_HELPER_PREFIX)
                || methodName.startsWith(TEXT_HELPER_PREFIX);
    }

    /// Returns whether `element` is the frame of a script's code. A global variable's bridge, which the host
    /// calls to read or write the variable, an adapter, through which Java calls a function value, and the
    /// event bridge unit, which dispatches events, are not script code: they have no frame, so their own traps
    /// name no module.
    private static boolean isScriptFrame(JavaFrame element) {
        var loaderName = element.loaderName();
        return loaderName != null
                && loaderName.startsWith(LOADER_NAME_PREFIX)
                && !loaderName.startsWith(GLOBAL_BRIDGE_UNIT_PREFIX, LOADER_NAME_PREFIX.length())
                && !loaderName.startsWith(ADAPTER_UNIT_PREFIX, LOADER_NAME_PREFIX.length())
                && !loaderName.startsWith(EVENT_BRIDGE_UNIT_NAME, LOADER_NAME_PREFIX.length());
    }

    private static Frame toScriptFrame(JavaFrame element) {
        var loaderName = element.loaderName();
        var moduleName = loaderName == null ? "" : loaderName.substring(LOADER_NAME_PREFIX.length());
        var fileName = element.fileName();
        var sourceName = fileName == null ? moduleName : fileName;
        var methodName = element.methodName();
        return new Frame(
                moduleName,
                sourceName,
                functionNameOf(methodName),
                element.line(),
                element.positions(),
                element.className(),
                methodName,
                element.descriptor(),
                element.bci());
    }

    /// Returns how a frame names the function of the method `methodName`: `update.<lambda>` for the method
    /// `update$lambda$1` of a lambda, a `.<lambda>` per level of nesting (milestone 6 design 8), after how it names
    /// the lambda's enclosing function's method.
    static String functionNameOf(String methodName) {
        var method = methodName;
        var lambdas = 0;
        for (var infix = lambdaInfixOf(method); infix >= 0; infix = lambdaInfixOf(method)) {
            method = method.substring(0, infix);
            lambdas++;
        }
        var name = new StringBuilder(namedFunctionOf(method));
        for (var level = 0; level < lambdas; level++) {
            name.append('.').append(FunctionIdentity.LAMBDA_NAME);
        }
        return name.toString();
    }

    /// Returns where the last `$lambda$` that a lambda's ordinal follows starts in `method`, or -1 if `method`
    /// does not end with one.
    private static int lambdaInfixOf(String method) {
        var infix = method.lastIndexOf(LAMBDA_METHOD_INFIX);
        var ordinal = infix + LAMBDA_METHOD_INFIX.length();
        if (infix < 0 || ordinal == method.length()) {
            return -1;
        }
        for (var index = ordinal; index < method.length(); index++) {
            if (!Character.isDigit(method.charAt(index))) {
                return -1;
            }
        }
        return infix;
    }

    /// Returns how a frame names the function of the method `methodName`, which is not a lambda's: the module
    /// initialiser for its methods, a snippet for its method, `on e` for a handler of the event `e`, `T.m` for
    /// the method `T$m` of a type's method, `T.operator *` for the method `T$operator$multiply$k` of an
    /// operator definition (milestone 4 design 7.10), `f` for the host bridge `f$host` of the exported function
    /// `f` (design 8.3), `f` for the resume method `f$$resume` of the coroutine function `f` and the start method
    /// `f$start` its lambdas are named after (milestone 10 design 4.1), and otherwise the function the method
    /// compiles.
    private static String namedFunctionOf(String methodName) {
        var generated = generatedFunctionOf(methodName);
        if (generated != null) {
            return generated;
        }
        var functionMethod = methodName.endsWith(HOST_BRIDGE_SUFFIX) ? functionOfBridge(methodName) : methodName;
        var coroutine = coroutineOf(functionMethod);
        if (coroutine != null) {
            return coroutine;
        }
        var separator = functionMethod.indexOf(TYPE_SEPARATOR);
        if (separator < 0) {
            return functionMethod;
        }
        var member = OverloadableOperator.displayNameOf(functionMethod.substring(separator + 1));
        return functionMethod.substring(0, separator) + "." + member.replace(TYPE_SEPARATOR, '.');
    }

    /// Returns the coroutine function whose start method (`f$start`) or resume method (`f$$resume`) `methodName`
    /// names (milestone 10 design 4.1), `null` if it names neither.
    private static @Nullable String coroutineOf(String methodName) {
        if (methodName.endsWith(FunctionSymbol.START_METHOD_SUFFIX)) {
            return methodName.substring(0, methodName.length() - FunctionSymbol.START_METHOD_SUFFIX.length());
        }
        if (methodName.endsWith(FunctionSymbol.RESUME_METHOD_SUFFIX)) {
            return methodName.substring(0, methodName.length() - FunctionSymbol.RESUME_METHOD_SUFFIX.length());
        }
        return null;
    }

    /// Returns how a frame names the function of the method `methodName` if the compiler names it: the module
    /// initialiser for its methods, a snippet for its method, `on e` for a handler of the event `e`; `null` for
    /// any other method.
    private static @Nullable String generatedFunctionOf(String methodName) {
        if (isInitializerMethod(methodName)) {
            return INITIALIZER_FUNCTION_NAME;
        }
        if (methodName.equals(SNIPPET_METHOD_NAME)) {
            return SNIPPET_NAME;
        }
        return methodName.startsWith(HANDLER_METHOD_PREFIX) ? handlerNameOf(methodName) : null;
    }

    /// Returns how a frame names the declared handler whose method is `methodName`, `on$player$enteredArea$2`:
    /// `on player.enteredArea`, its ordinal dropped (milestone 6 design 9.2).
    static String handlerNameOf(String methodName) {
        var path = methodName.substring(HANDLER_METHOD_PREFIX.length(), methodName.lastIndexOf(TYPE_SEPARATOR));
        return HANDLER_NAME_PREFIX + path.replace(TYPE_SEPARATOR, '.');
    }

    /// Returns whether `methodName` names a method of the module initialiser: `$initialize`, the parts
    /// a large initialiser is split into (`$initialize$part1`...), or a module variable's initialiser
    /// (`$init$score`). Script names never contain `$`, so no function's method can match.
    static boolean isInitializerMethod(String methodName) {
        return methodName.startsWith(INITIALIZER_METHOD_NAME) || methodName.startsWith(VARIABLE_INITIALIZER_PREFIX);
    }

    /// Returns whether `methodName` names a method holding top-level statements of a module: `$initialize` or one
    /// of its parts, not a variable's initialiser or a lambda.
    static boolean isInitializerBody(String methodName) {
        return methodName.equals(INITIALIZER_METHOD_NAME)
                || methodName.startsWith(INITIALIZER_METHOD_NAME + INITIALIZER_PART_INFIX);
    }

    /// The script frames of a stack trace, innermost first, and the functions of the innermost and the outermost,
    /// `null` without a frame.
    ///
    /// @param frames the script frames
    /// @param innermost the function of the innermost frame
    /// @param outermost the function of the outermost frame
    /// @param plainTrapMessages the exception types whose traps read their message alone, of the engine of the
    ///     innermost frame's unit (`Engine.Builder.plainTrapMessages`); empty without a frame, or for the frames
    ///     of a stack trace
    public record ScriptTrace(
            List<Frame> frames,
            @Nullable ScriptFunction innermost,
            @Nullable ScriptFunction outermost,
            Set<Class<? extends RuntimeException>> plainTrapMessages) {}

    /// Finds the positions of a unit by its class loader's name, for the frames of a stack trace (design 5.6).
    @FunctionalInterface
    public interface Units {

        /// Returns the positions of the unit whose class loader is named `loaderName`, or `null` if it is not
        /// known.
        @Nullable
        UnitPositions positionsOf(String loaderName);
    }

    /// A script frame of a trap, kept as the stack gave it until its position is read (design 5.6).
    ///
    /// @param moduleName the module the code belongs to
    /// @param sourceName the name of the source the module was compiled from
    /// @param functionName the script function, as a frame names it
    /// @param line the line of the frame's code, as the class's line number table records it
    /// @param positions the positions of the frame's unit, `null` if they are not known
    /// @param className the binary name of the frame's class
    /// @param methodName the name of the frame's method
    /// @param descriptor the descriptor of the frame's method, `null` if it is not known
    /// @param bci the bytecode index of the frame, `-1` if it is not known
    public record Frame(
            String moduleName,
            String sourceName,
            String functionName,
            int line,
            @Nullable UnitPositions positions,
            String className,
            String methodName,
            @Nullable String descriptor,
            int bci) {

        /// Returns the position of the frame's code, or `null` if its unit's positions are not known.
        public @Nullable SourceLocation locate() {
            return positions == null ? null : positions.locate(className, methodName, descriptor, bci, line);
        }

        /// Returns the frame at `location`, its position as [#locate()] gives it; at its line alone if `null`.
        public ScriptStackFrame resolve(@Nullable SourceLocation location) {
            var known = location != null ? location : new SourceLocation(sourceName, Math.max(line, 1), 1, 0, 0);
            return new ScriptStackFrame(moduleName, functionName, known);
        }

        /// Returns the text of the source line `line`, which a position [#locate()] gave is on.
        public String lineText(int line) {
            return Objects.requireNonNull(positions, "the frame's positions").lineText(line);
        }
    }

    /// A Java frame of a stack: from a stack walk, which knows its unit and its bytecode index, or from a stack
    /// trace element, which knows neither but may be given its unit.
    private record JavaFrame(
            @Nullable String loaderName,
            String className,
            String methodName,
            @Nullable String fileName,
            int line,
            @Nullable UnitPositions positions,
            @Nullable String descriptor,
            int bci,
            Set<Class<? extends RuntimeException>> plainTrapMessages) {

        static JavaFrame of(StackTraceElement element, @Nullable UnitPositions positions) {
            return new JavaFrame(
                    element.getClassLoaderName(),
                    element.getClassName(),
                    element.getMethodName(),
                    element.getFileName(),
                    element.getLineNumber(),
                    positions,
                    null,
                    UNKNOWN_BCI,
                    Set.of());
        }

        static JavaFrame of(StackWalker.StackFrame frame) {
            var loader = frame.getDeclaringClass().getClassLoader();
            return new JavaFrame(
                    loader == null ? null : loader.getName(),
                    frame.getClassName(),
                    frame.getMethodName(),
                    frame.getFileName(),
                    frame.getLineNumber(),
                    loader instanceof ScriptClassLoader unit ? unit.positions() : null,
                    frame.getDescriptor(),
                    frame.getByteCodeIndex(),
                    loader instanceof ScriptClassLoader unit ? unit.plainTrapMessages() : Set.of());
        }
    }
}
