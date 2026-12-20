package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// An engine without the built-in random generator ([Engine.Builder#builtInRandom(boolean)]): `random` is E0314 in
/// modules, snippets, console lines and analyses, tooling does not offer it, `vm.random()` throws, and saves hold no
/// generator state, so that a save restores only into a VM of an engine that agrees on the generator.
class BuiltInRandomTest {

    private static final String UNAVAILABLE = "'random' is not available: this engine has no built-in random "
            + "generator; the host must pass a generator to scripts";

    private static final String NO_STATE_INTO_GENERATOR = "the save holds no state of the built-in random "
            + "generator, since the engine that wrote it had none, but this engine has the built-in generator; "
            + "restore it into a VM of an engine built with builtInRandom(false)";

    private static final String STATE_INTO_NO_GENERATOR = "the save holds the state of the built-in random "
            + "generator, but this engine has none; restore it into a VM of an engine with the built-in generator";

    private static final String COUNTER = """
            export var count = 0;
            export fn bump() -> i32 {
                count += 1;
                return count;
            }
            """;

    private final List<String> printed = new ArrayList<>();
    private final Engine withoutRandom = Engine.builder().builtInRandom(false).build();
    private final Engine withRandom = Engine.create();
    private final Vm vm = withoutRandom.newVm(printed::add);

    @Test
    void anEngineHasTheBuiltInGeneratorUnlessBuiltWithout() {
        assertThat(Engine.create().builtInRandom()).isTrue();
        assertThat(Engine.builder().build().builtInRandom()).isTrue();
        assertThat(Engine.builder().builtInRandom(true).build().builtInRandom()).isTrue();
        assertThat(withoutRandom.builtInRandom()).isFalse();
        assertThat(Engine.builder().metering(true).builtInRandom(false).build().builtInRandom())
                .isFalse();
    }

    @Test
    void aModuleThatUsesRandomDoesNotCompile() {
        var source = Source.of("dice.script", "fn roll() -> i32 {\n    return random.range(1, 6);\n}\n");

        var failure = catchThrowableOfType(CompilationException.class, () -> vm.load(source));

        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0314", UNAVAILABLE));
        assertThat(requireNonNull(failure.diagnostics().getFirst().location()).line())
                .isEqualTo(2);
        assertThatThrownBy(() -> vm.exports("dice")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSnippetOrAConsoleLineThatUsesRandomDoesNotCompile() {
        vm.load(Source.of("counter.script", COUNTER));

        assertThat(codesOf(() -> vm.snippet("random.nextI32(6)", IntSupplier.class)))
                .containsExactly("E0314");
        assertThat(codesOf(() -> vm.console("random.nextF32()"))).containsExactly("E0314");
        assertThat(codesOf(() -> vm.console("counter", "count + random.nextI32(2)")))
                .containsExactly("E0314");
        assertThat(codesOf(() -> withoutRandom.compileSnippet("random.nextI32(6)", vm.definitions())))
                .containsExactly("E0314");
        assertThat(vm.console("counter", "math.max(count, 2)").text()).isEqualTo("2");
    }

    @Test
    void anAnalysisReportsRandomAndNeitherHoverNorCompletionsOfferIt() {
        var text = "fn roll() -> i32 {\n    return random.range(1, 6);\n}\nfn other() { ra }\n";
        var analysis = withoutRandom.analyze(Source.of("dice.script", text), vm.definitions());

        assertThat(analysis.diagnostics()).extracting(Diagnostic::code).contains("E0314");
        assertThat(analysis.symbolAt(2, 13)).isEmpty();
        assertThat(analysis.completionsAt(2, 13)).extracting(SymbolInfo::name).doesNotContain("random");
        assertThat(analysis.completionsAt(4, 16))
                .extracting(SymbolInfo::name)
                .contains("math", "print")
                .doesNotContain("random");
        var withGenerator = withRandom.analyze(
                Source.of("dice.script", text), withRandom.newVm(_ -> {}).definitions());
        assertThat(withGenerator.symbolAt(2, 13)).map(SymbolInfo::name).contains("random");
        assertThat(withGenerator.completionsAt(4, 16))
                .extracting(SymbolInfo::name)
                .contains("random");
    }

    @Test
    void randomStaysAReservedName() {
        assertThat(codesOf(() -> vm.load(Source.of("own.script", "const random = 1;"))))
                .containsExactly("E0215");
    }

    @Test
    void theVmHasNoGeneratorForTheHost() {
        assertThatThrownBy(vm::random)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("this VM has no random generator: its engine was built with builtInRandom(false), so "
                        + "the host passes scripts generators of its own");
    }

    @Test
    void aSaveHoldsNoGeneratorStateAndRoundTrips() {
        vm.load(Source.of("counter.script", COUNTER));
        var _ = vm.function("counter", "bump", IntSupplier.class).getAsInt();
        var bytes = vm.save();
        var withGenerator = withRandom.newVm(_ -> {});
        withGenerator.load(Source.of("counter.script", COUNTER));
        var _ = withGenerator.function("counter", "bump", IntSupplier.class).getAsInt();

        assertThat(SavedVm.parse(bytes).holdsGenerator()).isFalse();
        assertThat(SavedVm.parse(withGenerator.save()).holdsGenerator()).isTrue();
        assertThat(bytes).hasSize(withGenerator.save().length - Long.BYTES);

        var restored = withoutRandom.newVm(_ -> {});
        var report = restored.restore(
                SavedVm.parse(bytes),
                withoutRandom.compileAll(List.of(Source.of("counter.script", COUNTER)), restored.definitions()));

        assertThat(report).isEmpty();
        assertThat(restored.function("counter", "bump", IntSupplier.class).getAsInt())
                .isEqualTo(2);
        assertThat(restored.save()).isNotEqualTo(bytes);
        assertThat(SavedVm.parse(restored.save()).holdsGenerator()).isFalse();
    }

    @Test
    void aSaveWithoutGeneratorStateDoesNotRestoreIntoAnEngineWithTheGenerator() {
        var bytes = vm.save();
        var target = withRandom.newVm(_ -> {});

        var failure =
                catchThrowableOfType(InvalidSaveException.class, () -> target.restore(SavedVm.parse(bytes), List.of()));

        assertThat(failure).hasMessageEndingWith("(GENERATOR): " + NO_STATE_INTO_GENERATOR);
        assertThat(failure.offset()).isPositive();
        assertThat(target.random().nextI32(1000))
                .isEqualTo(withRandom.newVm(_ -> {}).random().nextI32(1000));
    }

    @Test
    void aSaveWithGeneratorStateDoesNotRestoreIntoAnEngineWithout() {
        var source = withRandom.newVm(_ -> {});
        source.load(Source.of("counter.script", COUNTER));
        var _ = source.function("counter", "bump", IntSupplier.class).getAsInt();
        var bytes = source.save();
        var modules = withoutRandom.compileAll(List.of(Source.of("counter.script", COUNTER)), vm.definitions());

        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules))
                .isExactlyInstanceOf(InvalidSaveException.class)
                .hasMessageEndingWith("(GENERATOR): " + STATE_INTO_NO_GENERATOR);
        assertThatThrownBy(() -> vm.exports("counter")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFormat1SaveRestoresOnlyIntoAnEngineWithTheGenerator() {
        var bytes = resource("/saves/v1/noModule/state.save");

        assertThat(SavedVm.parse(bytes).formatVersion()).isEqualTo(1);
        assertThat(SavedVm.parse(bytes).holdsGenerator()).isTrue();
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), List.of()))
                .isExactlyInstanceOf(InvalidSaveException.class)
                .hasMessageEndingWith(STATE_INTO_NO_GENERATOR);
    }

    @Test
    void reloadAndTransactionsWorkWithoutTheGenerator() {
        vm.load(Source.of("counter.script", COUNTER));
        var bump = vm.function("counter", "bump", IntSupplier.class);
        var _ = bump.getAsInt();

        assertThatThrownBy(() -> vm.transaction(() -> {
                    var _ = bump.getAsInt();
                    throw new IllegalStateException("abandoned");
                }))
                .hasMessage("abandoned");
        assertThat(vm.console("counter", "count").text()).isEqualTo("1");

        assertThat(codesOf(() -> vm.reload(List.of(Source.of("counter.script", COUNTER + "var r = random;\n")))))
                .containsExactly("E0314");
        assertThat(vm.reload(List.of(Source.of("counter.script", COUNTER + "var extra = 2;\n"))))
                .isEmpty();
        assertThat(vm.console("counter", "count + extra").text()).isEqualTo("3");
        assertThat(codesOf(() -> withoutRandom.compileReload(
                        List.of(Source.of("counter.script", "var r = random;")), vm.definitions())))
                .containsExactly("E0314");
    }

    @Test
    void codeCompiledByAnEngineWithTheGeneratorIsRefusedByAVmWithout() {
        var other = withRandom.newVm(_ -> {});
        var module = withRandom.compile(Source.of("dice.script", "var roll = random.nextI32(6);"), other.definitions());
        var snippet = withRandom.compileSnippet("random.nextI32(6)", ScriptType.I32, other.definitions());

        assertThatThrownBy(() -> vm.install(module)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.snippet(snippet, IntSupplier.class)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> withoutRandom.compileSnippet("1", other.definitions()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> codesOf(Runnable action) {
        var failure = catchThrowableOfType(CompilationException.class, action::run);
        return failure.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static byte[] resource(String path) {
        try (var input = Objects.requireNonNull(BuiltInRandomTest.class.getResourceAsStream(path), path)) {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
