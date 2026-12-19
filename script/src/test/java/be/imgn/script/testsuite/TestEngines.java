package be.imgn.script.testsuite;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.testsuite.fixtures.Creature;
import be.imgn.script.testsuite.fixtures.Direction;
import be.imgn.script.testsuite.fixtures.Position;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The engines test files run on (milestone 3 plan, amendments 15 and 29). Every engine declares each fixture class
/// of [FixtureClasses], but those declared only on request, which it declares only when a directive names them,
/// then declares or maps the fixture records of [FixtureClasses#structs()] as structs (milestone 4 design 13.1).
/// It maps the fixture enum [Direction] to the script enum `compass.Direction` (design 5.19), whose module a test
/// file declares when it tests the mapping.
/// The **standard engine**, which declares them with default options, is built once per test run and shared by
/// every file without `// setup: class`, `// setup: struct`, `// setup: record` or `// setup: hostarray` directives;
/// a file with such directives gets an engine of its own, which declares the classes those directives name with
/// their options, and the others as the standard engine does, declares each record a struct directive names as
/// that directive says, after the others, instead of its standard declaration, and declares the host array of each
/// hostarray directive (milestone 5 design 6). Every engine declares the same events (milestone 6 design 13).
///
/// Every engine compiles with the borrow checker on (milestone 5 plan refinement 6), so that the whole suite runs
/// checked, except the unchecked ones [ScopedValueCoverageTest] asks for, whose arena really reuses its objects
/// (milestone 6 design F11 rule 8).
///
/// A file with `// setup: engine` directives ([EngineOptions]) gets an engine of its own, built with those options.
///
/// A metered file (`// setup: metered`, or any `// setup: limits` directive) runs on a metered engine
/// (milestone 8 design MS1): the **metered standard engine**, shared as the standard one is, or a metered
/// engine of its own when it has class directives. Its units are audited by `MeteringAudit` rather than
/// digested.
final class TestEngines {

    /// The script enum the engines map the fixture enum [Direction] to.
    private static final String MAPPED_ENUM = "compass.Direction";

    private static @Nullable Engine standard;
    private static @Nullable Engine uncheckedStandard;
    private static @Nullable Engine meteredStandard;

    private TestEngines() {}

    /// Returns the standard engine, building it on first use.
    static synchronized Engine standard() {
        if (standard == null) {
            standard =
                    declaring(List.of(), List.of(), List.of(), RestoreEngine.SAME, EngineOptions.DEFAULT, true, false);
        }
        return standard;
    }

    /// Returns the engine for a file with the class directives `classDirectives`, the struct directives
    /// `structDirectives` and the host array directives `hostArrays`: the standard engine if there are none, else a
    /// new engine.
    ///
    /// @throws TestScriptException if the engine rejects a declaration, naming the directive's line
    static Engine forDirectives(
            List<ClassDirective> classDirectives,
            List<StructDirective> structDirectives,
            List<SetupStep.DefineHostArray> hostArrays) {
        return classDirectives.isEmpty() && structDirectives.isEmpty() && hostArrays.isEmpty()
                ? standard()
                : declaring(
                        classDirectives,
                        structDirectives,
                        hostArrays,
                        RestoreEngine.SAME,
                        EngineOptions.DEFAULT,
                        true,
                        false);
    }

    /// Returns the engine of `script`: the engine of its directives ([#forDirectives(List, List, List)]), metered
    /// if the file runs metered (milestone 8 plan, step 1), the metered standard engine being built once, too.
    ///
    /// @throws TestScriptException if the engine rejects a declaration, naming the directive's line
    static synchronized Engine forScript(TestScript script) {
        var classDirectives = script.classDirectives();
        var structDirectives = script.structDirectives();
        var hostArrays = script.hostArrays();
        var options = script.engineOptions();
        if (!options.isDefault()) {
            return declaring(
                    classDirectives, structDirectives, hostArrays, RestoreEngine.SAME, options, true, script.metered());
        }
        if (!script.metered()) {
            return forDirectives(classDirectives, structDirectives, hostArrays);
        }
        if (!classDirectives.isEmpty() || !structDirectives.isEmpty() || !hostArrays.isEmpty()) {
            return declaring(
                    classDirectives,
                    structDirectives,
                    hostArrays,
                    RestoreEngine.SAME,
                    EngineOptions.DEFAULT,
                    true,
                    true);
        }
        if (meteredStandard == null) {
            meteredStandard =
                    declaring(List.of(), List.of(), List.of(), RestoreEngine.SAME, EngineOptions.DEFAULT, true, true);
        }
        return meteredStandard;
    }

    /// Returns the engine for a file with these directives and the engine options `options` as
    /// [#forDirectives(List, List, List)] does, but with the borrow checker off: a new engine when the options are
    /// not the default ones.
    ///
    /// @throws TestScriptException if the engine rejects a declaration, naming the directive's line
    static synchronized Engine uncheckedForDirectives(
            List<ClassDirective> classDirectives,
            List<StructDirective> structDirectives,
            List<SetupStep.DefineHostArray> hostArrays,
            EngineOptions options) {
        if (!classDirectives.isEmpty()
                || !structDirectives.isEmpty()
                || !hostArrays.isEmpty()
                || !options.isDefault()) {
            return declaring(classDirectives, structDirectives, hostArrays, RestoreEngine.SAME, options, false, false);
        }
        if (uncheckedStandard == null) {
            uncheckedStandard =
                    declaring(List.of(), List.of(), List.of(), RestoreEngine.SAME, EngineOptions.DEFAULT, false, false);
        }
        return uncheckedStandard;
    }

    /// Returns a new engine for the restores of changed code of `script` (`// restore:` sections): the engine of
    /// its directives, changed as its `// setup: restore engine` directives say ([RestoreEngine]), with the
    /// borrow checker on if `borrowChecks`.
    ///
    /// @throws TestScriptException if the engine rejects a declaration
    static Engine forRestore(TestScript script, boolean borrowChecks) {
        var edits = script.restoreEngine();
        var classes = new ArrayList<ClassDirective>();
        for (var directive : script.classDirectives()) {
            var replaced =
                    edits.classes().stream().anyMatch(edit -> edit.fixture().equals(directive.fixture()));
            if (!replaced) {
                classes.add(directive);
            }
        }
        classes.addAll(edits.classes());
        var hostArrays = new ArrayList<SetupStep.DefineHostArray>();
        for (var hostArray : script.hostArrays()) {
            if (!edits.hostArraysNotBoundAgain().contains(hostArray.path())) {
                hostArrays.add(hostArray);
            }
        }
        hostArrays.addAll(edits.hostArrays());
        return declaring(
                classes,
                script.structDirectives(),
                hostArrays,
                edits,
                script.engineOptions(),
                borrowChecks,
                script.metered());
    }

    private static Engine declaring(
            List<ClassDirective> directives,
            List<StructDirective> structDirectives,
            List<SetupStep.DefineHostArray> hostArrays,
            RestoreEngine edits,
            EngineOptions engineOptions,
            boolean borrowChecks,
            boolean metered) {
        var builtInRandom = edits.builtInRandom();
        var builder = Engine.builder()
                .metering(metered)
                .builtInRandom(builtInRandom == null ? engineOptions.builtInRandom() : builtInRandom)
                .exposedMembersOnly(engineOptions.exposedMembersOnly())
                .moduleState(engineOptions.moduleState())
                .globalDeclarations(engineOptions.globalDeclarations());
        engineOptions
                .importRules()
                .forEach((prefix, importable) -> builder.restrictImports(prefix, importable.toArray(String[]::new)));
        var restoreTicks = edits.ticksPerSecond();
        var ticksPerSecond = restoreTicks == null ? engineOptions.ticksPerSecond() : restoreTicks;
        if (ticksPerSecond > 0) {
            builder.ticksPerSecond(ticksPerSecond);
        }
        if (borrowChecks) {
            ApiAccess.factory().enableBorrowChecks(builder);
        }
        for (var fixture : FixtureClasses.classes().values()) {
            var directive = directives.stream()
                    .filter(candidate -> candidate.fixture().equals(fixture))
                    .findFirst();
            if (directive.isEmpty() && FixtureClasses.isOnRequest(fixture)) {
                continue;
            }
            try {
                directive.ifPresentOrElse(
                        options -> builder.declareClass(fixture, options::configure),
                        () -> builder.declareClass(fixture));
            } catch (IllegalArgumentException | IllegalStateException rejected) {
                throw rejection(directives, directive.map(ClassDirective::line).orElse(0), fixture, rejected);
            }
        }
        declareStructs(builder, structDirectives);
        builder.mapEnum(Direction.class, MAPPED_ENUM);
        declareHostArrays(builder, hostArrays, edits.unsavedHostArrays());
        declareCodecs(builder, edits);
        try {
            var events = declareEvents(builder, edits);
            if (!metered) {
                ApiAccess.factory()
                        .captureUnits(builder, (unitName, classBytes) -> captureUnit(unitName, classBytes, events));
            }
            return builder.build();
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            var failure = new TestScriptException(
                    "the engine of the setup directives cannot be built: " + rejected.getMessage());
            failure.initCause(rejected);
            throw failure;
        }
    }

    /// Declares the standard struct records that `directives` do not name, in the standard order, then those
    /// `directives` declare, in file order.
    private static void declareStructs(Engine.Builder builder, List<StructDirective> directives) {
        var declarations = new ArrayList<StructDirective>();
        for (var standardDeclaration : FixtureClasses.structs()) {
            var replaced =
                    directives.stream().anyMatch(directive -> directive.record().equals(standardDeclaration.record()));
            if (!replaced) {
                declarations.add(standardDeclaration);
            }
        }
        declarations.addAll(directives);
        for (var declaration : declarations) {
            try {
                declaration.declare(builder);
            } catch (IllegalArgumentException | IllegalStateException rejected) {
                var failure = new TestScriptException("line " + declaration.line()
                        + ": the engine rejected the setup struct directive: " + rejected.getMessage());
                failure.initCause(rejected);
                throw failure;
            }
        }
    }

    /// Records the class of the engine's unit `unitName` for the digest of unmetered classes ([ClassDigests]): an
    /// adapter by its unit name, the event bridge by its unit name and the engine's `events` in declaration order.
    private static void captureUnit(String unitName, byte[] classBytes, List<RestoreEngine.Event> events) {
        var key = unitName;
        if (unitName.equals(ScriptStacks.EVENT_BRIDGE_UNIT_NAME)) {
            var signatures = new StringBuilder();
            for (var event : events) {
                signatures.append(event.path()).append(event.parameters()).append(';');
            }
            key = unitName + " " + Integer.toHexString(signatures.toString().hashCode());
        }
        ClassDigests.engineUnit(key, classBytes);
    }

    /// Declares the events every engine has (milestone 6 design 13), which the suite README lists:
    /// `entityHit(Creature, i32)`, `tick(f32)`, `named(string)` and `moved(Position)`, the record that is
    /// `vec3`'s primary record; a restore engine leaves out those its edits remove or declare again, and
    /// declares its own after them.
    private static List<RestoreEngine.Event> declareEvents(Engine.Builder builder, RestoreEngine edits) {
        var events = new ArrayList<RestoreEngine.Event>();
        events.add(new RestoreEngine.Event("entityHit", List.of(ScriptType.of(Creature.class), ScriptType.I32)));
        events.add(new RestoreEngine.Event("tick", List.of(ScriptType.F32)));
        events.add(new RestoreEngine.Event("named", List.of(ScriptType.STRING)));
        events.add(new RestoreEngine.Event("moved", List.of(ScriptType.of(Position.class))));
        events.removeIf(event -> edits.withoutEvents().contains(event.path())
                || edits.events().stream().anyMatch(own -> own.path().equals(event.path())));
        events.addAll(edits.events());
        for (var event : events) {
            builder.declareEvent(event.path(), event.parameters().toArray(ScriptType[]::new));
        }
        return events;
    }

    /// Declares the codec of each fixture class whose objects scripts may hold in VM state, under the class's
    /// simple name, so that every file's state can be saved (milestone 7 design 16.6).
    private static void declareCodecs(Engine.Builder builder, RestoreEngine edits) {
        var codec = new FixtureCodec();
        for (var fixture : FixtureClasses.codecClasses()) {
            if (edits.withoutCodecs().contains(fixture.getSimpleName())) {
                continue;
            }
            builder.declareCodec(fixture.getSimpleName(), fixture, codec);
        }
    }

    /// Declares the host array of each of `hostArrays`, in file order, each opted into saves but those of
    /// `unsaved`, so that the round trips save and restore its columns (milestone 7 design K8).
    private static void declareHostArrays(
            Engine.Builder builder, List<SetupStep.DefineHostArray> hostArrays, List<String> unsaved) {
        for (var hostArray : hostArrays) {
            try {
                builder.declareHostArray(hostArray.path(), hostArray.type());
                if (!unsaved.contains(hostArray.path())) {
                    builder.saveHostArray(hostArray.path());
                }
            } catch (IllegalArgumentException | IllegalStateException rejected) {
                var failure = new TestScriptException("line " + hostArray.line()
                        + ": the engine rejected the setup hostarray directive: " + rejected.getMessage());
                failure.initCause(rejected);
                throw failure;
            }
        }
    }

    /// Returns the failure of declaring `fixture` on the engine of `directives`, configured by the directive on
    /// `line`, or by none if `line` is 0.
    private static TestScriptException rejection(
            List<ClassDirective> directives, int line, Class<?> fixture, RuntimeException rejected) {
        String message;
        if (line > 0) {
            message = "line " + line + ": the engine rejected the setup class directive: " + rejected.getMessage();
        } else if (!directives.isEmpty()) {
            message = "the engine of the setup class directives cannot declare the fixture class "
                    + fixture.getSimpleName() + ": " + rejected.getMessage();
        } else {
            message = "the standard engine cannot declare the fixture class " + fixture.getSimpleName() + ": "
                    + rejected.getMessage() + " (Surefire opens the fixtures' package to script class loaders only "
                    + "when it runs FixtureClassesTest, so run it too)";
        }
        var failure = new TestScriptException(message);
        failure.initCause(rejected);
        return failure;
    }
}
