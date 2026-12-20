package be.imgn.script.docs;

import static java.util.Objects.requireNonNull;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Checks the `script` blocks of the guide: each compiles on a new VM of its fixture's engine, module after module,
/// then runs, and the outcome is the one its comments state ([ScriptBlock]): the lines it prints, every
/// diagnostic, and the trap. A `script` block reports no error and does not trap, a `script invalid` block reports
/// an error, and a `script trap` block traps.
final class ScriptCheck {

    /// The fixture of a block whose fence names none.
    private static final Fixture DEFAULT = Engine::create;

    private static final String DEFAULT_NAME = "";

    private final Map<String, Fixture> fixtures = new HashMap<>();
    private final Map<String, Engine> engines = new HashMap<>();

    /// Checks a block.
    ///
    /// @return the problems found, each starting with the block's page and line
    List<String> check(Guide.Block block) {
        var fence = Fence.parse(block.info()).orElseThrow();
        var script = ScriptBlock.read(block.lines());
        var problems = new ArrayList<>(script.problems());
        var errors = script.diagnostics().stream().anyMatch(d -> d.contains(": error "));
        if (errors != (fence.kind() == Fence.Kind.SCRIPT_INVALID)) {
            problems.add("a block with an expected error is fenced as 'script invalid', and only such a block");
        }
        if ((script.trap() != null) != (fence.kind() == Fence.Kind.SCRIPT_TRAP)) {
            problems.add("a block with an expected trap is fenced as 'script trap', and only such a block");
        }
        var fixtureName = fence.fixture();
        var key = fixtureName == null ? DEFAULT_NAME : className(block, fixtureName);
        var fixture = fixtures.computeIfAbsent(key, ScriptCheck::instantiate);
        var engine = engines.computeIfAbsent(key, _ -> fixture.engine());
        compare(script, run(script, fixture, engine), problems);
        return problems.stream().map(problem -> block + ": " + problem).toList();
    }

    private static String className(Guide.Block block, String fixture) {
        return ScriptCheck.class.getPackageName() + ".examples." + Guide.examplePackage(block.page()) + "." + fixture;
    }

    private static Fixture instantiate(String className) {
        if (className.equals(DEFAULT_NAME)) {
            return DEFAULT;
        }
        try {
            var constructor = Class.forName(className).asSubclass(Fixture.class).getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No fixture " + className + " with a constructor without parameters", e);
        }
    }

    private static Outcome run(ScriptBlock script, Fixture fixture, Engine engine) {
        var printed = new ArrayList<String>();
        var diagnostics = new ArrayList<String>();
        // As in the script test suite, a printed text is as many lines as it has line feeds and one.
        var vm = engine.newVm(text -> printed.addAll(List.of(text.split("\n", -1))));
        fixture.prepare(vm);
        try {
            for (var module : script.modules()) {
                // A dotted module is the script of its folders, as the game would load it.
                var compiled = vm.load(Source.of(module.name().replace('.', '/') + ".script", module.text()));
                compiled.warnings().forEach(warning -> diagnostics.add(describe(warning)));
            }
            fixture.run(vm);
        } catch (CompilationException e) {
            e.diagnostics().forEach(diagnostic -> diagnostics.add(describe(diagnostic)));
        } catch (ScriptTrap trap) {
            var frames = trap.scriptStackTrace();
            var line = frames.isEmpty() ? 0 : frames.getFirst().line();
            return new Outcome(printed, diagnostics, "line " + line + ": " + trap.getMessage());
        }
        return new Outcome(printed, diagnostics, null);
    }

    private static String describe(Diagnostic diagnostic) {
        return "line " + requireNonNull(diagnostic.location()).line() + ": "
                + diagnostic.severity().label() + " " + diagnostic.code() + ": " + diagnostic.message();
    }

    private static void compare(ScriptBlock script, Outcome outcome, List<String> problems) {
        if (!outcome.printed().equals(script.output())) {
            problems.add("prints " + outcome.printed() + ", not " + script.output());
        }
        if (!outcome.diagnostics().stream()
                .sorted()
                .toList()
                .equals(script.diagnostics().stream().sorted().toList())) {
            problems.add("reports " + outcome.diagnostics() + ", not " + script.diagnostics());
        }
        if (!String.valueOf(outcome.trap()).equals(String.valueOf(script.trap()))) {
            problems.add("traps " + (outcome.trap() == null ? "nowhere" : "at " + outcome.trap()) + ", not "
                    + (script.trap() == null ? "nowhere" : "at " + script.trap()));
        }
    }

    /// What running a block did.
    ///
    /// @param printed the lines it printed
    /// @param diagnostics its diagnostics, as [ScriptBlock#diagnostics()] writes them
    /// @param trap its trap, as [ScriptBlock#trap()] writes it, or `null` if it ran to its end
    private record Outcome(
            List<String> printed,
            List<String> diagnostics,
            @Nullable String trap) {}
}
