package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EngineTest {

    private final List<String> printed = new ArrayList<>();

    @Test
    void theDefaultSnippetCacheCapacityIs1024() {
        assertThat(snippetCacheCapacityOf(Engine.create())).isEqualTo(1024);
        assertThat(snippetCacheCapacityOf(Engine.builder().build())).isEqualTo(1024);
    }

    @Test
    void theBuilderSetsTheSnippetCacheCapacity() {
        var builder = Engine.builder();

        assertThat(builder.snippetCacheCapacity(1)).isSameAs(builder);
        assertThat(snippetCacheCapacityOf(builder.build())).isEqualTo(1);
        assertThat(snippetCacheCapacityOf(builder.snippetCacheCapacity(32).build()))
                .isEqualTo(32);
    }

    @Test
    void theSnippetCacheCapacityMustBePositive() {
        for (var capacity : List.of(0, -1, Integer.MIN_VALUE)) {
            assertThatThrownBy(() -> Engine.builder().snippetCacheCapacity(capacity))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("the snippet cache capacity must be positive: " + capacity);
        }
    }

    @Test
    void compilingDoesNotInstall() {
        var engine = Engine.create();
        var vm = engine.newVm(printed::add);

        var module = engine.compile(Source.of("scripts/quest.script", "print(\"quest\");"), vm.definitions());

        assertThat(module.moduleName()).isEqualTo("scripts.quest");
        assertThat(module.sourceName()).isEqualTo("scripts/quest.script");
        assertThat(module.warnings()).isEmpty();
        assertThat(printed).isEmpty();
    }

    @Test
    void aCompiledModuleInstallsIntoEveryVmOfItsEngine() {
        var engine = Engine.create();
        var first = engine.newVm(printed::add);
        var second = engine.newVm(printed::add);
        var module = engine.compile(Source.of("shared.script", "print(\"installed\");"), first.definitions());

        first.install(module);
        second.install(module);

        assertThat(printed).containsExactly("installed", "installed");
    }

    /// The engine declares events once for all its VMs, and each VM has registries of its own (milestone 6
    /// design 9.1, 9.6): a module compiled once handles an event in each VM it is installed in, and a raise in
    /// one VM runs the handlers installed there only.
    @Test
    void eachVmOfAnEngineHasItsOwnHandlersOfTheEnginesEvents() {
        var engine = Engine.builder().declareEvent("tick", ScriptType.F32).build();
        var first = engine.newVm(printed::add);
        var second = engine.newVm(text -> printed.add("second " + text));
        var module =
                engine.compile(Source.of("ticker.script", "on tick(dt) { print(\"${dt}\"); }"), first.definitions());

        first.install(module);
        first.raise("tick", 1f);
        second.raise("tick", 2f);
        second.install(module);
        second.raise("tick", 3f);

        assertThat(printed).containsExactly("1.0", "second 3.0");
    }

    @Test
    void anEngineWithoutEventsRaisesNone() {
        var vm = Engine.create().newVm(printed::add);

        assertThatThrownBy(() -> vm.raise("tick", 1f))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no event named 'tick' is declared");
    }

    @Test
    void aCompiledModuleIsRejectedByAVmOfAnotherEngine() {
        var engine = Engine.create();
        var module = engine.compile(
                Source.of("foreign.script", "print(1);"),
                engine.newVm(printed::add).definitions());
        var otherVm = Engine.create().newVm(printed::add);

        assertThatThrownBy(() -> otherVm.install(module))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'foreign' was compiled by another engine than this VM's");
        assertThat(printed).isEmpty();
        otherVm.load(Source.of("foreign.script", "print(2);"));
        assertThat(printed).containsExactly("2");
    }

    @Test
    void compilingAgainstTheDefinitionsOfAnotherEnginesVmIsRejected() {
        var foreignDefinitions = Engine.create().newVm(printed::add).definitions();

        assertThatThrownBy(() -> Engine.create().compile(Source.of("a.script", "print(1);"), foreignDefinitions))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the definitions were taken from a VM of another engine");
    }

    @Test
    void compilingChecksTheModuleName() {
        var engine = Engine.create();
        var definitions = engine.newVm(printed::add).definitions();

        assertThatThrownBy(() -> engine.compile(Source.of("dir/match.script", "print(1);"), definitions))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("source 'dir/match.script' gives no module name: 'match' is not a module name segment: an "
                        + "identifier that is not a keyword; give the source a module name with Source.withModuleName");
    }

    @Test
    void compileErrorsAreThrownInSourceOrder() {
        var engine = Engine.create();
        var definitions = engine.newVm(printed::add).definitions();

        var exception = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compile(Source.of("broken.script", "print(y);\nprint(1 + true);\nprint(1)"), definitions));

        assertThat(exception.diagnostics()).extracting(Diagnostic::code).containsExactly("E0201", "E0202", "E0102");
    }

    @Test
    void aSnapshotDescribesItsDefinitions() {
        assertThat(Engine.create().newVm(printed::add).definitions()).hasToString("VmDefinitions[definitions=0]");
    }

    // Passing null on purpose, to check that the public API rejects it.
    @SuppressWarnings("NullAway")
    @Test
    void argumentsAreChecked() {
        var engine = Engine.create();
        var vm = engine.newVm(printed::add);
        var source = Source.of("a.script", "print(1);");

        assertThatThrownBy(() -> engine.compile(null, vm.definitions())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.compile(source, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.install(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void theEngineKeepsTheModelOfItsDeclaredClasses() {
        var engine = Engine.builder()
                .declareClass(AtomicInteger.class)
                .declareClass(Number.class, number -> number.name("JavaNumber"))
                .build();

        var javaClasses = engine.state().javaClasses();

        assertThat(javaClasses.declaredClasses())
                .containsExactly(
                        new DeclaredClass(AtomicInteger.class, "AtomicInteger"),
                        new DeclaredClass(Number.class, "JavaNumber"));
        assertThat(javaClasses.model(AtomicInteger.class).orElseThrow().declaredSupertypes())
                .containsExactly(new DeclaredClass(Number.class, "JavaNumber"));
        assertThat(javaClasses.model(Number.class).orElseThrow().constructors()).isEmpty();
        assertThat(Engine.create().state().javaClasses()).isSameAs(JavaClasses.EMPTY);
    }

    @Test
    void aDefinitionsChangedExceptionNamesTheDefinition() {
        var exception = ApiAccess.factory()
                .newDefinitionsChangedException(
                        "gold", "global 'gold' changed from 'i32' to 'f32' since the module was compiled");

        assertThat(exception).isInstanceOf(IllegalStateException.class);
        assertThat(exception.definitionName()).isEqualTo("gold");
        assertThat(exception).hasMessage("global 'gold' changed from 'i32' to 'f32' since the module was compiled");
    }

    private static int snippetCacheCapacityOf(Engine engine) {
        return ApiAccess.factory()
                .runtimeOf(engine.newVm(_ -> {}))
                .engineState()
                .snippetCacheCapacity();
    }
}
