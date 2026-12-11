package be.imgn.script.testsuite;

import be.imgn.script.Engine;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The engines test files run on (milestone 3 plan, amendments 15 and 29). Every engine declares each fixture class
/// of [FixtureClasses], but those declared only on request, which it declares only when a directive names them,
/// then declares or maps the fixture records of [FixtureClasses#structs()] as structs (milestone 4 design 13.1).
/// The **standard engine**, which declares them with default options, is built once per test run and shared by
/// every file without `// setup: class`, `// setup: struct`, `// setup: record` or `// setup: hostarray` directives;
/// a file with such directives gets an engine of its own, which declares the classes those directives name with
/// their options, and the others as the standard engine does, declares each record a struct directive names as
/// that directive says, after the others, instead of its standard declaration, and declares the host array of each
/// hostarray directive (milestone 5 design 6).
///
/// Every engine compiles with the borrow checker on (milestone 5 plan refinement 6), so that the whole suite runs
/// checked.
final class TestEngines {

    private static @Nullable Engine standard;

    private TestEngines() {}

    /// Returns the standard engine, building it on first use.
    static synchronized Engine standard() {
        if (standard == null) {
            standard = declaring(List.of(), List.of(), List.of());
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
                : declaring(classDirectives, structDirectives, hostArrays);
    }

    private static Engine declaring(
            List<ClassDirective> directives,
            List<StructDirective> structDirectives,
            List<SetupStep.DefineHostArray> hostArrays) {
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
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
        declareHostArrays(builder, hostArrays);
        try {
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

    /// Declares the host array of each of `hostArrays`, in file order.
    private static void declareHostArrays(Engine.Builder builder, List<SetupStep.DefineHostArray> hostArrays) {
        for (var hostArray : hostArrays) {
            try {
                builder.declareHostArray(hostArray.path(), hostArray.type());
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
