package be.imgn.script.testsuite;

import be.imgn.script.Engine;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The engines test files run on (milestone 3 plan, amendments 15 and 29). Every engine declares each fixture class
/// of [FixtureClasses], but those declared only on request, which it declares only when a directive names them. The
/// **standard engine**, which declares them with default options, is built once per test run and shared by every
/// file without `// setup: class` directives; a file with such directives gets an engine of its own, which declares
/// the classes those directives name with their options, and the others as the standard engine does.
final class TestEngines {

    private static @Nullable Engine standard;

    private TestEngines() {}

    /// Returns the standard engine, building it on first use.
    static synchronized Engine standard() {
        if (standard == null) {
            standard = declaring(List.of());
        }
        return standard;
    }

    /// Returns the engine for a file with the class directives `directives`: the standard engine if there are none,
    /// else a new engine.
    ///
    /// @throws TestScriptException if the engine rejects a declaration, naming the directive's line
    static Engine forDirectives(List<ClassDirective> directives) {
        return directives.isEmpty() ? standard() : declaring(directives);
    }

    private static Engine declaring(List<ClassDirective> directives) {
        var builder = Engine.builder();
        for (var fixture : FixtureClasses.byName().values()) {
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
        try {
            return builder.build();
        } catch (IllegalStateException rejected) {
            var failure = new TestScriptException(
                    "the engine of the setup class directives cannot be built: " + rejected.getMessage());
            failure.initCause(rejected);
            throw failure;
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
