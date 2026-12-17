package be.imgn.script;

import be.imgn.script.internal.runtime.ScriptStacks;
import java.io.Serial;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/// A runtime fault in script code, such as an integer division by zero. A trap ends the current call from the host
/// into the VM; scripts cannot catch it. The VM stays usable afterwards.
///
/// Every trap names its kind, the module at fault (the module of the innermost script frame, or for a
/// [TrapKind#FUNCTION_UNAVAILABLE] trap the module of the function that is not available), and the script stack
/// trace. Its Java stack trace also contains the script frames, with script source names and lines. The frames
/// of a snippet name `<snippet>` as their module and function, and those of a module's top-level statements
/// name the function `<module initialiser>`.
///
/// @since 0.1.0
public final class ScriptTrap extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// The value of [#limit] of a trap no limit raised.
    private static final long NO_LIMIT = -1;

    private final TrapKind kind;

    /// The script frames, innermost first. Records are not serializable, so the field is transient, and `null` in a
    /// deserialized trap.
    private final transient @Nullable List<ScriptStackFrame> scriptStackTrace;

    /// The function of the innermost script frame, `null` without one or in a deserialized trap.
    private final transient @Nullable ScriptFunction function;

    /// The function of the outermost script frame, `null` without one or in a deserialized trap.
    private final transient @Nullable ScriptFunction outermostFunction;

    /// The function the VM ran for the host, or for a dispatch or a tick, whose run the trap ended, once the
    /// innermost of them noted it; `null` before.
    private transient @Nullable ScriptFunction entryPoint;

    private final String moduleName;

    /// The configured value of the limit that raised the trap, or [#NO_LIMIT] for a trap no limit raised.
    private final long limit;

    /// The module the budget of the call was granted to, when a budget trap was reported in another module's
    /// code; `null` otherwise.
    private final @Nullable String budgetOwner;

    /// Whether the trap was counted as a fault of a module (milestone 8 design FI1), so that it is counted once,
    /// where it first leaves script control, whatever entries and dispatchers it crosses later.
    private transient boolean counted;

    /// The VM whose event dispatch last reported the trap as a handler's (milestone 8 design ED4), `null` before
    /// any did: a trap is charged and counted toward a dispatch's allowance once per VM it reaches, unless it
    /// comes back to a VM after another.
    private transient @Nullable Object reportedBy;

    /// The module that owns the subscription whose handler threw the trap in a dispatch (design TR5), `null` for a
    /// trap no dispatch reported.
    private @Nullable String subscriber;

    /// The index, in the VM whose dispatch noted it, of the module whose handler a budget or VM-size trap left
    /// first (design FI1), the module its fault counts against; 0 for none. Only the counting VM reads it.
    private transient int faultModule;

    /// The handler traps of the dispatch that threw this trap that were reported but not kept as suppressed
    /// exceptions (design ED4).
    private int omittedTraps;

    ScriptTrap(TrapKind kind) {
        this(kind, (Throwable) null);
    }

    /// Creates a trap whose script frames come from the stack where it is created, but which names `moduleName` as
    /// the module at fault: a call through a function value of a failed installation, whose innermost frame is the
    /// caller's (milestone 6 design 2.5, 8).
    ScriptTrap(TrapKind kind, String moduleName) {
        super(kind.description());
        this.kind = kind;
        var trace = ScriptStacks.trace(getStackTrace());
        this.scriptStackTrace = trace.frames();
        this.function = trace.innermost();
        this.outermostFunction = trace.outermost();
        this.moduleName = moduleName;
        this.limit = NO_LIMIT;
        this.budgetOwner = null;
    }

    /// Creates a trap caused by `cause`, a JVM error raised where the fault happened, such as a stack overflow: the
    /// trap takes the cause's stack trace, and its script frames come from it.
    ScriptTrap(TrapKind kind, @Nullable Throwable cause) {
        this(kind, cause, cause == null);
    }

    /// Creates a trap caused by `cause`. With `ownStackTrace`, the trap keeps the stack trace captured where it is
    /// created, and its script frames come from it: for a fault raised while the script frames that caused it are
    /// still on the stack, such as an exception of a host function, whose own trace may be empty or belong to
    /// another thread (milestone 2 design 9). Otherwise it takes the cause's stack trace.
    ScriptTrap(TrapKind kind, @Nullable Throwable cause, boolean ownStackTrace) {
        super(messageOf(kind, cause), cause);
        this.kind = kind;
        // The Java stack trace was captured by the superclass constructor; the script frames are computed now, while
        // the trap is created, so that the fields can be final.
        if (cause != null && !ownStackTrace) {
            // The fault happened where the cause was raised, deeper than where the trap is created.
            setStackTrace(cause.getStackTrace());
        }
        var trace = ScriptStacks.trace(getStackTrace());
        var frames = trace.frames();
        this.scriptStackTrace = frames;
        this.function = trace.innermost();
        this.outermostFunction = trace.outermost();
        this.moduleName = frames.isEmpty() ? "" : frames.getFirst().moduleName();
        this.limit = NO_LIMIT;
        this.budgetOwner = null;
    }

    /// Creates the trap of a resource limit of the VM, `limit` being its configured value, whose message names it
    /// (milestone 8 design TR1), and whose script frames come from the stack where it is created. `owner` is the
    /// module the call's budget was granted to, `null` for none or for a limit other than a budget.
    ScriptTrap(TrapKind kind, long limit, @Nullable String owner) {
        super(limitMessage(kind, limit));
        this.kind = kind;
        var trace = ScriptStacks.trace(getStackTrace());
        var frames = trace.frames();
        this.scriptStackTrace = frames;
        this.function = trace.innermost();
        this.outermostFunction = trace.outermost();
        this.moduleName = frames.isEmpty() ? "" : frames.getFirst().moduleName();
        this.limit = limit;
        this.budgetOwner = owner == null || owner.equals(moduleName) ? null : owner;
    }

    /// Returns the message of a trap of kind `kind` caused by `cause`: the kind's description, followed for a
    /// [TrapKind#JAVA_EXCEPTION] trap by the exception's class and message, or for a [HostFunctionException] only
    /// its message, which the host wrote for the script's author.
    private static String messageOf(TrapKind kind, @Nullable Throwable cause) {
        if (kind != TrapKind.JAVA_EXCEPTION || cause == null) {
            return kind.description();
        }
        return cause instanceof HostFunctionException failure
                ? failure.getMessage()
                : kind.description() + ": " + cause;
    }

    private static String limitMessage(TrapKind kind, long limit) {
        if (kind == TrapKind.TOO_MANY_SUBSCRIPTIONS || kind == TrapKind.TOO_MANY_COROUTINES) {
            return kind.description() + " (limit " + limit + ")";
        }
        var unit = switch (kind) {
            case EXECUTION_BUDGET_EXCEEDED -> "steps";
            case VM_SIZE_EXCEEDED, ALLOCATION_BUDGET_EXCEEDED -> "bytes";
            case COLLECTION_TOO_LARGE -> "elements";
            default -> "units";
        };
        return kind.description() + " (limit " + limit + " " + unit + ")";
    }

    /// Returns the configured value of the resource limit that raised this trap ([ResourceLimits]): the execution
    /// budget of an [TrapKind#EXECUTION_BUDGET_EXCEEDED] trap, the call depth of a
    /// [TrapKind#CALL_DEPTH_EXCEEDED] trap that a metered engine counted, the maximum size of a
    /// [TrapKind#VM_SIZE_EXCEEDED] trap, and the allocation budget, the longest collection or the longest string
    /// of an [TrapKind#ALLOCATION_BUDGET_EXCEEDED], a [TrapKind#COLLECTION_TOO_LARGE] or a
    /// [TrapKind#STRING_TOO_LARGE] trap that a metered engine raised.
    ///
    /// @return the limit, or an empty value for a trap no limit raised, such as a data fault or a stack overflow
    /// @since 0.1.0
    public OptionalLong limit() {
        return limit == NO_LIMIT ? OptionalLong.empty() : OptionalLong.of(limit);
    }

    /// Returns the module the call's budget was granted to, for an [TrapKind#EXECUTION_BUDGET_EXCEEDED],
    /// [TrapKind#ALLOCATION_BUDGET_EXCEEDED] or [TrapKind#VM_SIZE_EXCEEDED] trap reported in another module's code:
    /// a budget is spent by the whole call, so the module whose code was running ([#moduleName()]) may be an
    /// innocent library that a greedy caller called, and [Vm#faultCount(String)] counts the trap against this
    /// module instead, unless the trap left an event handler, whose module it counts against. The budget of a call
    /// of a function is granted to the function's module, that of a module's installation to the module; a
    /// snippet's call has none. In an event dispatch that grants shares, a handler's budget is its module's share,
    /// granted to the module of the handler's function, or to the subscriber once that function is retired.
    ///
    /// @return the module the budget was granted to, or an empty value if it is the module at fault, if the call's
    ///     budget was granted to no module, or for any other trap
    /// @since 0.1.0
    public Optional<String> budgetOwner() {
        return Optional.ofNullable(budgetOwner);
    }

    /// Marks the trap counted as a fault (milestone 8 design FI1), and returns whether it was not counted before.
    boolean markCounted() {
        var first = !counted;
        counted = true;
        return first;
    }

    /// Marks the trap reported by an event dispatch of the VM `vm` (milestone 8 design ED4), and returns whether no
    /// dispatch of that VM reported it last.
    boolean markReported(Object vm) {
        var first = !vm.equals(reportedBy);
        reportedBy = vm;
        return first;
    }

    /// Names `module` as the subscriber of the handler that threw the trap, unless one is named already (TR5).
    void noteSubscriber(String module) {
        if (subscriber == null) {
            subscriber = module;
        }
    }

    /// Notes `function` as the entry point of the run the trap ended, unless one is noted already: the innermost
    /// dispatch, tick or host entry the trap leaves notes it first.
    void noteEntryPoint(ScriptFunction function) {
        if (entryPoint == null) {
            entryPoint = function;
        }
    }

    /// Notes the module of index `index` as the one whose handler the trap left, unless one is noted already: the
    /// innermost handler is the code that spent the budget (FI1).
    void noteFaultModule(int index) {
        if (faultModule == 0) {
            faultModule = index;
        }
    }

    /// Returns the index of the module whose handler the trap left first, 0 for none (FI1).
    int faultModule() {
        return faultModule;
    }

    /// Adds `count` to [#omittedTraps()] (ED4).
    void addOmittedTraps(int count) {
        omittedTraps += count;
    }

    /// Returns the module that owns the subscription, or declares the handler, whose call threw this trap in an
    /// event dispatch (language 12.3): it may differ from the module whose function the handler is, which a
    /// subscription of another module's function runs on, and from [#moduleName()], the module whose code trapped.
    ///
    /// @return the subscribing module, or an empty value for a trap no handler threw in a dispatch
    /// @since 0.1.0
    public Optional<String> subscriber() {
        return Optional.ofNullable(subscriber);
    }

    /// Returns how many handler traps of the dispatch that threw this trap were reported but not kept: a dispatch
    /// without a listener keeps its first trap and at most 63 later ones as suppressed exceptions of it (language
    /// 12.5), and counts the others here.
    ///
    /// @return the traps the dispatch omitted, 0 for a trap that is not a dispatch's first, or that omitted none
    /// @since 0.1.0
    public int omittedTraps() {
        return omittedTraps;
    }

    /// Returns the kind of fault.
    ///
    /// @return the kind of this trap
    /// @since 0.1.0
    public TrapKind kind() {
        return kind;
    }

    /// Returns the script frames at the point of the fault, innermost first.
    ///
    /// @return the script stack trace; empty only for a trap that went through Java serialization, which does not
    ///     keep it, and for one that [GlobalVariable#set(Object)] or [Vm#defineVariable] raise for a record's
    ///     `null` component, where no script code runs
    /// @since 0.1.0
    public List<ScriptStackFrame> scriptStackTrace() {
        return scriptStackTrace == null ? List.of() : scriptStackTrace;
    }

    /// Returns the script function whose code trapped: that of the innermost script frame, as
    /// [#scriptStackTrace()] gives it. A trap of a function value of a failed installation names the caller, whose
    /// code made the call; [#moduleName()] names the function's module.
    ///
    /// @return the function at fault, or an empty value if the trap has no script frame
    /// @since 0.1.0
    public Optional<ScriptFunction> function() {
        return Optional.ofNullable(function);
    }

    /// Returns the script function whose run the trap ended, the definition a host holds responsible: the exported
    /// function the host called ([Vm#call(String, String, Object...)], [Vm#function(String, String, Class)]); the
    /// handler an event dispatch ran, a host's raise or a script's, or the function or lambda subscribed; the
    /// coroutine a tick resumed; the initialiser of a module being installed; the snippet or console line; or, for
    /// a call of a function value from Java, that function. When dispatches or host entries nest, the innermost one
    /// the trap left names it: a handler that traps during a script's raise inside a call is the entry point, not
    /// the function called.
    ///
    /// The value is equal for every trap of one definition, which makes it a key a host counts faults by. Two
    /// declared handlers of one event in one module are one entry point.
    ///
    /// @return the entry point, or an empty value if the trap has no script frame, or went through Java
    ///     serialization
    /// @since 0.1.0
    public Optional<ScriptFunction> entryPoint() {
        return Optional.ofNullable(entryPoint == null ? outermostFunction : entryPoint);
    }

    /// Returns where the fault happened: the source and line of the innermost script frame. A JVM stack trace
    /// records lines only, so the column is not known: the location's column is 1, and its offsets are 0.
    ///
    /// @return the location, or an empty value if the trap has no script frame ([#scriptStackTrace()])
    /// @since 0.1.0
    public Optional<SourceLocation> location() {
        var frames = scriptStackTrace();
        if (frames.isEmpty() || frames.getFirst().line() < 1) {
            return Optional.empty();
        }
        var frame = frames.getFirst();
        return Optional.of(new SourceLocation(frame.sourceName(), frame.line(), 1, 0, 0));
    }

    /// Returns the trap as a diagnostic of the script: `sourceName:line: message` at the innermost script frame,
    /// then one line per script frame, innermost first, as a Java stack trace shows them.
    ///
    /// ```
    /// monsters/skeleton.script:12: no monster named 'skeletn'
    ///     at summon (monsters/skeleton.script:12)
    ///     at <module initialiser> (monsters/skeleton.script:20)
    /// ```
    ///
    /// @return the trap as several lines of text, each ending with a line feed; the message alone on the first
    ///     line for a trap without a script frame
    /// @since 0.1.0
    public String render() {
        var text = new StringBuilder();
        location()
                .ifPresent(location -> text.append(location.sourceName())
                        .append(':')
                        .append(location.line())
                        .append(": "));
        text.append(getMessage()).append('\n');
        for (var frame : scriptStackTrace()) {
            text.append("    at ").append(frame).append('\n');
        }
        return text.toString();
    }

    /// Returns the module at fault: the module of the innermost script frame, except for a
    /// [TrapKind#FUNCTION_UNAVAILABLE] trap, which names the module of the function that is not available, such
    /// as a module whose installation failed.
    ///
    /// @return the name of the module whose code trapped, or the empty string if the trap has no script frame
    /// @since 0.1.0
    public String moduleName() {
        return moduleName;
    }
}
