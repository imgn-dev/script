import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.connect.LaunchingConnector;
import com.sun.jdi.connect.VMStartException;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.StepEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.StepRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/// The debugger side of `DebuggerTest` (milestone 9 design 7): a single-file program the JDK's source launcher runs
/// (`java DebuggerProbe.java CLASS_PATH MAIN_CLASS`), whose unnamed module resolves `jdk.jdi` by default, so that
/// neither the build nor the test JVM needs JDI.
///
/// It launches the debuggee, `MAIN_CLASS` on `CLASS_PATH`, through JDI's `CommandLineLaunch` connector, which picks a
/// free port of its own, and debugs it as a developer would with `jdb`: a breakpoint by line in a module's class,
/// its visible variables, a step over, a step into a call of another module's function with the JDK's and the
/// engine's classes filtered out, the stack's script frames, a breakpoint in a snippet's class, and a breakpoint
/// after a coroutine's `wait`, which only a tick's resume reaches. It prints one line per fact, for the test to
/// assert, and `done` once the debuggee ended.
public final class DebuggerProbe {

    /// The line of `combat.script` the probe stops at first: the struct local is not stored yet.
    private static final int COMBAT_LINE = 6;

    /// The line of the snippet the probe stops at.
    private static final int SNIPPET_LINE = 2;

    /// The line of `quests.script` the probe stops at: after the coroutine's `wait`, which a tick resumed.
    private static final int QUESTS_LINE = 5;

    /// The classes a step never stops in: the JDK's, among them the hidden classes call sites run through, and the
    /// engine's, which links the call sites when they first run.
    private static final List<String> STEP_FILTERS = List.of("java.*", "jdk.*", "sun.*", "be.imgn.script.*");

    private final VirtualMachine vm;
    private int steps;

    private DebuggerProbe(VirtualMachine vm) {
        this.vm = vm;
    }

    public static void main(String[] arguments) throws Exception {
        var vm = launch(arguments[0], arguments[1]);
        try {
            new DebuggerProbe(vm).run();
        } finally {
            vm.process().destroyForcibly();
        }
        System.out.println("done");
    }

    private static VirtualMachine launch(String classPath, String mainClass)
            throws IOException, IllegalConnectorArgumentsException, VMStartException {
        LaunchingConnector connector = Bootstrap.virtualMachineManager().defaultConnector();
        Map<String, Connector.Argument> launchArguments = connector.defaultArguments();
        launchArguments.get("options").setValue("-cp \"" + classPath + "\"");
        launchArguments.get("main").setValue(mainClass);
        var vm = connector.launch(launchArguments);
        drain(vm.process().getInputStream());
        drain(vm.process().getErrorStream());
        return vm;
    }

    /// Reads `stream` to its end on a thread of its own, so that the debuggee never blocks on a full pipe; its
    /// lines are printed with a prefix the test ignores.
    private static void drain(InputStream stream) {
        var thread = new Thread(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(stream))) {
                reader.lines().forEach(line -> System.out.println("debuggee: " + line));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private void run() throws Exception {
        var prepare = vm.eventRequestManager().createClassPrepareRequest();
        prepare.addClassFilter("script.*");
        prepare.enable();
        while (true) {
            var events = vm.eventQueue().remove();
            for (var event : events) {
                if (event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
                    return;
                }
                handle(event);
            }
            events.resume();
        }
    }

    private void handle(Event event) throws AbsentInformationException, IncompatibleThreadStateException {
        switch (event) {
            case ClassPrepareEvent prepared -> prepared(prepared.referenceType());
            case BreakpointEvent breakpoint -> stopped("breakpoint", breakpoint.thread(), breakpoint.location());
            case StepEvent step -> stepped(step);
            default -> {
                // The start of the debuggee and the events of other requests need nothing.
            }
        }
    }

    private void prepared(ReferenceType type) throws AbsentInformationException {
        // The engine compiles snippets of its own when it is created, to warm up: the snippet's breakpoint is set
        // once the steps in the modules are done, so that only the debuggee's own snippet stops. Other classes are
        // engine units, such as call-shape linkers, which have no source.
        var line = switch (type.name()) {
            case "script.combat" -> COMBAT_LINE;
            case "script.$snippet" -> steps == 2 ? SNIPPET_LINE : 0;
            case "script.quests" -> QUESTS_LINE;
            default -> 0;
        };
        if (line == 0) {
            return;
        }
        System.out.println("prepared " + type.name() + " " + type.sourceName());
        for (var location : type.locationsOfLine(line)) {
            vm.eventRequestManager().createBreakpointRequest(location).enable();
        }
    }

    private void stopped(String kind, ThreadReference thread, Location location)
            throws AbsentInformationException, IncompatibleThreadStateException {
        System.out.println(kind + " " + where(location));
        var frame = thread.frame(0);
        var variables = new ArrayList<>(frame.visibleVariables());
        variables.sort(Comparator.comparing(LocalVariable::name));
        for (var variable : variables) {
            System.out.println("variable " + variable.name() + " = " + text(frame.getValue(variable)));
        }
        if (location.declaringType().name().equals("script.combat") && steps == 0) {
            step(thread, StepRequest.STEP_OVER);
        }
        if (location.declaringType().name().equals("script.quests")) {
            printScriptFrames(thread);
        }
    }

    private void stepped(StepEvent step) throws AbsentInformationException, IncompatibleThreadStateException {
        vm.eventRequestManager().deleteEventRequest(step.request());
        steps++;
        var kind = steps == 1 ? "step over" : "step into";
        stopped(kind, step.thread(), step.location());
        if (steps == 1) {
            step(step.thread(), StepRequest.STEP_INTO);
            return;
        }
        printScriptFrames(step.thread());
    }

    private static void printScriptFrames(ThreadReference thread)
            throws AbsentInformationException, IncompatibleThreadStateException {
        for (var frame : thread.frames()) {
            var location = frame.location();
            if (location.declaringType().name().startsWith("script.")) {
                System.out.println("frame " + where(location));
            }
        }
    }

    private void step(ThreadReference thread, int depth) {
        var request = vm.eventRequestManager().createStepRequest(thread, StepRequest.STEP_LINE, depth);
        STEP_FILTERS.forEach(request::addClassExclusionFilter);
        request.addCountFilter(1);
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        request.enable();
    }

    private static String where(Location location) throws AbsentInformationException {
        return location.sourceName() + ":" + location.lineNumber() + " " + location.declaringType().name() + "."
                + location.method().name();
    }

    private static String text(Value value) {
        return value instanceof StringReference string ? string.value() : String.valueOf(value);
    }
}
