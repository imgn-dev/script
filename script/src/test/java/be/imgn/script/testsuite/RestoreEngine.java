package be.imgn.script.testsuite;

import be.imgn.script.ScriptType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// How the engine of a file's restores of changed code (`// restore:` sections) differs from the file's own
/// engine, as its `// setup: restore engine EDIT` directives say (milestone 7 design 9.2: what only a restore
/// meets, a reload keeping the engine): classes declared with other options, events removed or declared with
/// other parameters, codecs removed, host arrays removed, not saved or declared anew, the built-in random
/// generator added or removed, and a clock in ticks or in seconds.
///
/// @param classes the class directives of the restore engine, which replace the file's for the same fixture
/// @param withoutEvents the events the restore engine does not declare
/// @param events the events it declares besides, or instead of, the standard ones
/// @param withoutCodecs the codecs it does not declare
/// @param withoutHostArrays the host arrays of the file it does not declare
/// @param unsavedHostArrays the host arrays of the file it declares without opting them into saves
/// @param hostArrays the host arrays it declares instead of the file's of the same path, which the host binds to
///     the directive's elements rather than to the arrays of the VM it saved
/// @param builtInRandom whether the restore engine has the built-in random generator, `null` for the file's
///     choice
/// @param ticksPerSecond the ticks per second of the restore engine's clock, 0 for a clock in seconds, `null` for
///     the file's choice
record RestoreEngine(
        List<ClassDirective> classes,
        List<String> withoutEvents,
        List<Event> events,
        List<String> withoutCodecs,
        List<String> withoutHostArrays,
        List<String> unsavedHostArrays,
        List<SetupStep.DefineHostArray> hostArrays,
        @Nullable Boolean builtInRandom,
        @Nullable Integer ticksPerSecond) {

    /// The engine of a file without `// setup: restore engine` directives: the file's own.
    static final RestoreEngine SAME =
            new RestoreEngine(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, null);

    private static final Pattern WITHOUT = Pattern.compile("^without (event|codec|hostarray) (\\S+)$");
    private static final Pattern UNSAVED = Pattern.compile("^unsaved hostarray (\\S+)$");
    private static final Pattern EVENT = Pattern.compile("^event (\\S+): (.+)$");
    private static final Pattern RANDOM = Pattern.compile("^(with|without) random$");
    private static final Pattern CLOCK = Pattern.compile("^(?:ticks per second ([1-9][0-9]{0,8})|seconds)$");
    private static final String CLASS = "class ";
    private static final String HOST_ARRAY = "hostarray ";

    private static final Map<String, ScriptType> TYPES =
            Map.of("i32", ScriptType.I32, "f32", ScriptType.F32, "bool", ScriptType.BOOL, "string", ScriptType.STRING);

    RestoreEngine {
        classes = List.copyOf(classes);
        withoutEvents = List.copyOf(withoutEvents);
        events = List.copyOf(events);
        withoutCodecs = List.copyOf(withoutCodecs);
        withoutHostArrays = List.copyOf(withoutHostArrays);
        unsavedHostArrays = List.copyOf(unsavedHostArrays);
        hostArrays = List.copyOf(hostArrays);
    }

    /// Returns whether the restore engine is the file's own.
    boolean isSame() {
        return equals(SAME);
    }

    /// Returns the paths of the file's host arrays whose arrays the host does not bind again in a restore: those
    /// the restore engine does not declare, and those it declares anew.
    List<String> hostArraysNotBoundAgain() {
        var paths = new ArrayList<>(withoutHostArrays);
        hostArrays.forEach(hostArray -> paths.add(hostArray.path()));
        return paths;
    }

    /// Returns this engine with the edit `edit`, the text after `setup: restore engine `, of the directive on
    /// line `line`: `class CLASS OPTIONS` (as `// setup: class`), `without event PATH`, `event PATH: TYPE, ...`
    /// (`i32`, `f32`, `bool`, `string` or a fixture class), `without codec NAME`, `without hostarray PATH`,
    /// `unsaved hostarray PATH`, `hostarray PATH: TYPE = [...]` (as `// setup: hostarray`), `with random`,
    /// `without random`, `ticks per second N` or `seconds`. `classNames` maps
    /// the names of the fixture classes, as the file's engine declares them, to the classes.
    ///
    /// @throws TestScriptException if the edit is malformed
    RestoreEngine with(String edit, int line, Map<String, Class<?>> classNames) {
        if (edit.startsWith(CLASS)) {
            var directive = ClassDirectiveParser.parse("setup: " + edit, line);
            return new RestoreEngine(
                    appended(classes, directive),
                    withoutEvents,
                    events,
                    withoutCodecs,
                    withoutHostArrays,
                    unsavedHostArrays,
                    hostArrays,
                    builtInRandom,
                    ticksPerSecond);
        }
        if (edit.startsWith(HOST_ARRAY)) {
            var step = SetupDirectiveParser.parse("setup: " + edit, line, classNames);
            if (!(step instanceof SetupStep.DefineHostArray hostArray)) {
                throw malformed(edit, line);
            }
            return new RestoreEngine(
                    classes,
                    withoutEvents,
                    events,
                    withoutCodecs,
                    withoutHostArrays,
                    unsavedHostArrays,
                    appended(hostArrays, hostArray),
                    builtInRandom,
                    ticksPerSecond);
        }
        var unsaved = UNSAVED.matcher(edit);
        if (unsaved.matches()) {
            return without("unsaved hostarray", unsaved.group(1));
        }
        var without = WITHOUT.matcher(edit);
        return without.matches() ? without("without " + without.group(1), without.group(2)) : withEvent(edit, line);
    }

    /// Returns this engine with `name` added to the list of `kind`: `without event`, `without codec`, `without
    /// hostarray` or `unsaved hostarray`.
    private RestoreEngine without(String kind, String name) {
        return switch (kind) {
            case "without event" ->
                new RestoreEngine(
                        classes,
                        appended(withoutEvents, name),
                        events,
                        withoutCodecs,
                        withoutHostArrays,
                        unsavedHostArrays,
                        hostArrays,
                        builtInRandom,
                        ticksPerSecond);
            case "without codec" ->
                new RestoreEngine(
                        classes,
                        withoutEvents,
                        events,
                        appended(withoutCodecs, name),
                        withoutHostArrays,
                        unsavedHostArrays,
                        hostArrays,
                        builtInRandom,
                        ticksPerSecond);
            case "unsaved hostarray" ->
                new RestoreEngine(
                        classes,
                        withoutEvents,
                        events,
                        withoutCodecs,
                        withoutHostArrays,
                        appended(unsavedHostArrays, name),
                        hostArrays,
                        builtInRandom,
                        ticksPerSecond);
            default ->
                new RestoreEngine(
                        classes,
                        withoutEvents,
                        events,
                        withoutCodecs,
                        appended(withoutHostArrays, name),
                        unsavedHostArrays,
                        hostArrays,
                        builtInRandom,
                        ticksPerSecond);
        };
    }

    /// Returns this engine with the edit `with random`, `without random`, `ticks per second N` or `seconds`, or
    /// the event of the edit `event PATH: TYPE, ...`.
    private RestoreEngine withEvent(String edit, int line) {
        var random = RANDOM.matcher(edit);
        if (random.matches()) {
            return new RestoreEngine(
                    classes,
                    withoutEvents,
                    events,
                    withoutCodecs,
                    withoutHostArrays,
                    unsavedHostArrays,
                    hostArrays,
                    "with".equals(random.group(1)),
                    ticksPerSecond);
        }
        var clock = CLOCK.matcher(edit);
        if (clock.matches()) {
            return new RestoreEngine(
                    classes,
                    withoutEvents,
                    events,
                    withoutCodecs,
                    withoutHostArrays,
                    unsavedHostArrays,
                    hostArrays,
                    builtInRandom,
                    clock.group(1) == null ? 0 : Integer.parseInt(clock.group(1)));
        }
        var event = EVENT.matcher(edit);
        if (!event.matches()) {
            throw malformed(edit, line);
        }
        var parameters = new ArrayList<ScriptType>();
        for (var typeName : event.group(2).split(", ", -1)) {
            parameters.add(typeOf(typeName.strip(), line));
        }
        var declared = new Event(event.group(1), parameters);
        return new RestoreEngine(
                classes,
                withoutEvents,
                appended(events, declared),
                withoutCodecs,
                withoutHostArrays,
                unsavedHostArrays,
                hostArrays,
                builtInRandom,
                ticksPerSecond);
    }

    private static TestScriptException malformed(String edit, int line) {
        return new TestScriptException("line " + line + ": a restore engine directive is one of class CLASS "
                + "OPTIONS, without event PATH, event PATH: TYPE, ..., without codec NAME, without hostarray PATH, "
                + "unsaved hostarray PATH, hostarray PATH: TYPE = [...], with random, without random, ticks per "
                + "second N and seconds: " + edit);
    }

    private static ScriptType typeOf(String typeName, int line) {
        var builtIn = TYPES.get(typeName);
        if (builtIn != null) {
            return builtIn;
        }
        var fixture = FixtureClasses.classes().get(typeName);
        if (fixture == null) {
            throw new TestScriptException("line " + line + ": unknown parameter type '" + typeName + "' of a restore "
                    + "engine event; use i32, f32, bool, string or a fixture class");
        }
        return ScriptType.of(fixture);
    }

    private static <T> List<T> appended(List<T> list, T element) {
        var copy = new ArrayList<>(list);
        copy.add(element);
        return copy;
    }

    /// An event the restore engine declares.
    ///
    /// @param path the event's path
    /// @param parameters its parameter types
    record Event(String path, List<ScriptType> parameters) {

        Event {
            parameters = List.copyOf(parameters);
        }
    }
}
