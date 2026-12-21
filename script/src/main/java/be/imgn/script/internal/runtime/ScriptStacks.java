package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.SourceLocation;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.WarmUpTarget;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.OverloadableOperator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Finds the script frames of the current thread's stack, down to where the host entered the VM, or of a Java stack
/// trace (`docs/design/05-06-traps.md` 5.6).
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

    /// The prefix of the name of a call site's method in a generated class (design 5.20.4), its number following it:
    /// a trap inside it shows at the line of the code that called it.
    public static final String SITE_METHOD_PREFIX = "$site$";

    /// The name of the public static method of a generated class that links its instructions (design 5.20.4).
    public static final String LINK_METHOD_NAME = "$link";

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
    /// traces (`MaxJavaStackTraceDepth`), so that a trap's script frames are at most those its Java stack trace
    /// shows.
    private static final int MAX_FRAMES = 1024;

    /// The Java frames a walk asks for at first: those of the trap's creation, of the runtime and of a few script
    /// functions, before the host's.
    private static final int FIRST_FRAMES = 8;

    /// What a frame from a stack trace element has for its bytecode index, which it does not know.
    private static final int UNKNOWN_BCI = -1;

    /// The prefix of the binary names of the runtime support classes, the only library classes generated code calls
    /// (design 5.4), whose frames are the VM's.
    private static final String SUPPORT_PREFIX = Meter.class.getPackageName() + ".";

    /// The binary name of the class through which the runtime creates traps, whose frame lies between a trap's and
    /// the runtime's.
    private static final String FACTORY_CLASS_NAME = ScriptTrap.class.getPackageName() + ".ApiFactory";

    private static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE), FIRST_FRAMES);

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
    /// [#scriptFrames(StackTraceElement\[\])] selects them, down to where the host entered the VM: the walk ends at
    /// the first frame of code that is not the VM's ([#isInVm(StackWalker.StackFrame)]), the host's code that
    /// called into the VM or that a nested call into it came from (design 5.6). Each frame knows its unit and its
    /// bytecode index, so its position is that of the expression or statement it stands at, resolved when it is
    /// read.
    public static ScriptTrace trace() {
        return WALKER.walk(frames -> walk(frames, true));
    }

    /// Returns the script frames of `stackTrace`, the trace of a fault created elsewhere, as [#trace()] does, but
    /// from the whole stack: the positions of a frame are those of the unit `units` gives for its loader's name,
    /// found by its line, since a stack trace element has no bytecode index.
    public static ScriptTrace trace(StackTraceElement[] stackTrace, Units units) {
        var frames = new ArrayList<Frame>(stackTrace.length);
        for (var element : stackTrace) {
            var loaderName = element.getClassLoaderName();
            frames.add(Frame.of(element, loaderName == null ? null : units.positionsOf(loaderName)));
        }
        return scriptTrace(frames, true, true);
    }

    /// Returns the script frames of the current thread's stack down to where the host entered the VM, as
    /// [#trace()] does but with no entering function left out: for a trap of a nested call into the VM, from the
    /// host's code that a host function or a Java method runs, those of the script code that made that call, which
    /// the trap's own walk ended before.
    public static List<Frame> outerFrames() {
        return WALKER.walk(frames -> walk(frames, false)).frames();
    }

    /// Returns whether the host's code called the host entry whose handler of a throwable leaving it is `caller`'s
    /// caller, as [StackWalker#getCallerClass()] in that handler gives it, past hidden frames and those of method
    /// handles: whether that class is not the VM's. A walk for a trap ends at that caller, before the script code
    /// that called the host's code; an entry that script code called through a host function that is itself an
    /// entry, such as a function of another VM, has no frame of its own, which a walk passes.
    public static boolean isHostCalling(Class<?> caller) {
        return !isInVm(caller);
    }

    /// Returns the script frames among `frames`, innermost first, up to the first frame that is not the VM's,
    /// keeping for [#scriptElements(List, boolean)] only those of units and of the meter.
    private static ScriptTrace walk(Stream<StackWalker.StackFrame> frames, boolean innermost) {
        var stack = frames.limit(MAX_FRAMES)
                .takeWhile(frame -> isInVm(frame))
                .filter(frame -> frame.getDeclaringClass().getClassLoader() instanceof ScriptClassLoader
                        || frame.getDeclaringClass() == Meter.class)
                .map(Frame::of)
                .toList();
        return scriptTrace(stack, innermost, false);
    }

    /// Returns whether `frame` runs code of the VM: a unit's, the runtime support's that a unit calls, or the
    /// creation of a trap, which a host function's adapter makes for its exception. Any other frame is the host's,
    /// the JDK's or the library's entry into the VM: script code calls Java only through host functions and
    /// declared classes, and a call back into the VM from there is a nested entry, whose trap the call's adapter or
    /// [JavaBoundary] gives the frames of the script code that made the call (design 5.6). The warm-up's declared
    /// class, [WarmUpTarget], is not the runtime's, though in its package; a meter of the tests' is.
    private static boolean isInVm(StackWalker.StackFrame frame) {
        return isInVm(frame.getDeclaringClass());
    }

    private static boolean isInVm(Class<?> type) {
        if (type.getClassLoader() instanceof ScriptClassLoader) {
            return true;
        }
        return (type.getName().startsWith(SUPPORT_PREFIX) && type != WarmUpTarget.class)
                || Meter.class.isAssignableFrom(type)
                || type == ScriptStacks.class
                || type == ScriptTrap.class
                || type.getName().equals(FACTORY_CLASS_NAME)
                || type == HostCallAdapter.class;
    }

    private static ScriptTrace scriptTrace(List<Frame> stack, boolean innermost, boolean wholeStack) {
        var frames = scriptElements(stack, innermost);
        var settings =
                frames.isEmpty() ? TrapSettings.DEFAULT : frames.getFirst().trapSettings();
        return new ScriptTrace(frames, settings, wholeStack);
    }

    /// The frames of `stack` that are script frames, innermost first; the frame of a function whose meter entry
    /// check raised the fault is left out if `innermost`, when the stack is the trap's own.
    private static List<Frame> scriptElements(List<Frame> stack, boolean innermost) {
        var elements = new ArrayList<Frame>();
        var entering = false;
        for (var index = 0; index < stack.size(); index++) {
            var element = stack.get(index);
            entering |= innermost && elements.isEmpty() && isMeterEntry(element);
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
    private static boolean isMeterEntry(Frame element) {
        return element.className().equals(METER_CLASS_NAME)
                && element.methodName().equals(METER_ENTRY);
    }

    /// Returns whether `element` is the frame of a host bridge `f$host` and `callee`, the frame it called, is the
    /// frame of `f` in the same class.
    private static boolean isBridgeCalling(Frame element, Frame callee) {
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

    /// Returns whether `methodName` names a collection helper (milestone 5 design 5.3), a call site's method
    /// (design 5.20.4), or the start method of a coroutine function (milestone 10 design 4.1): a trap inside it
    /// shows at the line of the code that called it, the `start` for a start method.
    private static boolean isHelperMethod(String methodName) {
        return methodName.endsWith(FunctionSymbol.START_METHOD_SUFFIX)
                || methodName.startsWith(SITE_METHOD_PREFIX)
                || methodName.startsWith(FIND_HELPER_PREFIX)
                || methodName.startsWith(SLOT_HELPER_PREFIX)
                || methodName.startsWith(EQUALS_HELPER_PREFIX)
                || methodName.startsWith(TEXT_HELPER_PREFIX);
    }

    /// Returns whether `element` is the frame of a script's code. A global variable's bridge, which the host
    /// calls to read or write the variable, an adapter, through which Java calls a function value, and the
    /// event bridge unit, which dispatches events, are not script code: they have no frame, so their own traps
    /// name no module.
    private static boolean isScriptFrame(Frame element) {
        var loaderName = element.loaderName();
        return loaderName != null
                && loaderName.startsWith(LOADER_NAME_PREFIX)
                && !loaderName.startsWith(GLOBAL_BRIDGE_UNIT_PREFIX, LOADER_NAME_PREFIX.length())
                && !loaderName.startsWith(ADAPTER_UNIT_PREFIX, LOADER_NAME_PREFIX.length())
                && !loaderName.startsWith(EVENT_BRIDGE_UNIT_NAME, LOADER_NAME_PREFIX.length());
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

    /// The script frames of a stack, innermost first, and how the engine of the innermost frame's unit makes traps.
    ///
    /// @param frames the script frames
    /// @param settings the trap settings of the engine of the innermost frame's unit; [TrapSettings#DEFAULT]
    ///     without a frame, or for the frames of a stack trace
    /// @param wholeStack whether the frames are the whole stack's, from a stack trace, rather than those of a walk,
    ///     which ends where the host entered the VM
    public record ScriptTrace(List<Frame> frames, TrapSettings settings, boolean wholeStack) {}

    /// Finds the positions of a unit by its class loader's name, for the frames of a stack trace (design 5.6).
    @FunctionalInterface
    public interface Units {

        /// Returns the positions of the unit whose class loader is named `loaderName`, or `null` if it is not
        /// known.
        @Nullable
        UnitPositions positionsOf(String loaderName);
    }

    /// A Java frame of a stack, kept as the stack gave it until its position is read (design 5.6): from a stack
    /// walk, which knows its unit and its bytecode index, or from a stack trace element, which knows neither but
    /// may be given its unit. It holds no [Class] and no class loader, so a trap a host keeps does not keep a unit
    /// loaded.
    ///
    /// @param loaderName the name of the class loader of the frame's class, `null` for a frame that is not a unit's
    /// @param className the binary name of the frame's class
    /// @param methodName the name of the frame's method
    /// @param fileName the name of the source of the frame's class, `null` if it is not known
    /// @param line the line of the frame's code, as the class's line number table records it
    /// @param positions the positions of the frame's unit, `null` if they are not known
    /// @param descriptor the descriptor of the frame's method, `null` if it is not known
    /// @param bci the bytecode index of the frame, `-1` if it is not known
    /// @param trapSettings how the engine of the frame's unit makes traps
    public record Frame(
            @Nullable String loaderName,
            String className,
            String methodName,
            @Nullable String fileName,
            int line,
            @Nullable UnitPositions positions,
            @Nullable String descriptor,
            int bci,
            TrapSettings trapSettings) {

        static Frame of(StackTraceElement element, @Nullable UnitPositions positions) {
            return new Frame(
                    element.getClassLoaderName(),
                    element.getClassName(),
                    element.getMethodName(),
                    element.getFileName(),
                    element.getLineNumber(),
                    positions,
                    null,
                    UNKNOWN_BCI,
                    TrapSettings.DEFAULT);
        }

        /// Returns the frame of a walk; of the meter's code, its class and method only, which is all a walk reads.
        static Frame of(StackWalker.StackFrame frame) {
            if (!(frame.getDeclaringClass().getClassLoader() instanceof ScriptClassLoader unit)) {
                return new Frame(
                        null,
                        frame.getClassName(),
                        frame.getMethodName(),
                        null,
                        0,
                        null,
                        null,
                        UNKNOWN_BCI,
                        TrapSettings.DEFAULT);
            }
            return new Frame(
                    unit.getName(),
                    frame.getClassName(),
                    frame.getMethodName(),
                    frame.getFileName(),
                    frame.getLineNumber(),
                    unit.positions(),
                    frame.getDescriptor(),
                    frame.getByteCodeIndex(),
                    unit.trapSettings());
        }

        /// Returns the module the frame's code belongs to, the empty string for a frame that is not a unit's.
        public String moduleName() {
            return loaderName == null ? "" : loaderName.substring(LOADER_NAME_PREFIX.length());
        }

        /// Returns the function whose code the frame runs, named as the frame names it.
        public ScriptFunction function() {
            return new ScriptFunction(kindOf(methodName), moduleName(), functionNameOf(methodName));
        }

        /// Returns the position of the frame's code, or `null` if its unit's positions are not known.
        public @Nullable SourceLocation locate() {
            return positions == null ? null : positions.locate(className, methodName, descriptor, bci, line);
        }

        /// Returns the frame at `location`, its position as [#locate()] gives it; at its line alone if `null`.
        public ScriptStackFrame resolve(@Nullable SourceLocation location) {
            var moduleName = moduleName();
            var known = location != null
                    ? location
                    : new SourceLocation(fileName == null ? moduleName : fileName, Math.max(line, 1), 1, 0, 0);
            return new ScriptStackFrame(moduleName, functionNameOf(methodName), known);
        }

        /// Returns the text of the source line `line`, which a position [#locate()] gave is on.
        public String lineText(int line) {
            return Objects.requireNonNull(positions, "the frame's positions").lineText(line);
        }
    }
}
