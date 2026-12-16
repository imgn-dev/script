package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Engine;
import be.imgn.script.RecordMappingTest.OtherPosition;
import be.imgn.script.RecordMappingTest.OtherPositionSnippet;
import be.imgn.script.RecordMappingTest.Position;
import be.imgn.script.RecordMappingTest.PositionSnippet;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandleProxies;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// The snippet caches as a VM uses them (milestone 2 design 6.4, 6.5): the engine's cache shared by its VMs, the VM's
/// cache in least-recently-used order, and a slot's relinking, which keeps or replaces the installed snippet.
class SnippetCacheTest {

    @Test
    void twoVmsOfAnEngineShareOneCompilation() {
        var engine = Engine.create();
        var first = runtimeOf(engine.newVm(_ -> {}));
        var second = runtimeOf(engine.newVm(_ -> {}));
        var key = new SnippetKey("1 + 2", ExpectedResult.ANY);

        assertThat(first.snippets().evaluate("1 + 2")).isEqualTo(3);
        assertThat(second.snippets().evaluate("1 + 2")).isEqualTo(3);

        var installedInFirst = first.snippets().installed(key);
        var installedInSecond = second.snippets().installed(key);
        assertThat(installedInSecond.compiled()).isSameAs(installedInFirst.compiled());
        assertThat(installedInSecond.loader()).isNotSameAs(installedInFirst.loader());
    }

    @Test
    void aSnippetCompiledByTheEngineIsInstalledFromItsCache() {
        var engine = Engine.create();
        var vm = engine.newVm(_ -> {});
        engine.compileSnippet("40 + 2", ScriptType.I32, vm.definitions());
        var runtime = runtimeOf(vm);
        var key = new SnippetKey("40 + 2", ExpectedResult.of(BuiltinType.I32));

        var cached = runtime.engineState()
                .snippetCache()
                .lookup(key, runtime.globals().scope());

        assertThat(cached).isPresent();
        assertThat(vm.snippet("40 + 2", IntSupplier.class).getAsInt()).isEqualTo(42);
        assertThat(runtime.snippets().installed(key).compiled()).isSameAs(cached.get());
    }

    @Test
    void aSnippetThatFailsToCompileIsNotCached() {
        var vm = Engine.create().newVm(_ -> {});
        var runtime = runtimeOf(vm);
        var key = new SnippetKey("late * 2", ExpectedResult.ANY);

        assertThatThrownBy(() -> vm.evaluate("late * 2")).isInstanceOf(CompilationException.class);

        assertThat(runtime.engineState()
                        .snippetCache()
                        .lookup(key, runtime.globals().scope()))
                .isEmpty();
        assertThat(runtime.snippets().cachedKeys()).isEmpty();
        vm.defineVariable("late", ScriptType.I32, 21);
        assertThat(vm.evaluate("late * 2")).isEqualTo(42);
    }

    @Test
    void theVmCacheDropsTheLeastRecentlyUsedSnippetsBeyondItsCapacity() {
        var vm = Engine.builder().snippetCacheCapacity(2).build().newVm(_ -> {});
        var snippets = runtimeOf(vm).snippets();

        vm.evaluate("1");
        vm.evaluate("2");
        vm.evaluate("1");
        vm.evaluate("3");

        assertThat(snippets.cachedKeys()).extracting(SnippetKey::text).containsExactly("1", "3");
    }

    @Test
    void aSlotKeepsItsSnippetAfterAnUnrelatedRedefinitionAndReplacesItAfterARelatedOne() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineVariable("gold", ScriptType.I32, 10);
        vm.defineVariable("other", ScriptType.I32, 0);
        var snippets = runtimeOf(vm).snippets();
        var key = new SnippetKey("gold + 1", ExpectedResult.of(BuiltinType.I32));
        var original = snippets.installed(key);
        var slot = snippets.newSlot(key, original);
        var handle = MethodHandleProxies.asInterfaceInstance(IntSupplier.class, slot.invoker());
        assertThat(handle.getAsInt()).isEqualTo(11);

        vm.defineVariable("other", ScriptType.F32, 0f);

        assertThat(handle.getAsInt()).isEqualTo(11);
        assertThat(slot.installed()).isSameAs(original);

        vm.defineReadOnlyVariable("gold", ScriptType.I32, 20);

        assertThat(handle.getAsInt()).isEqualTo(21);
        assertThat(slot.installed()).isNotSameAs(original);
        assertThat(slot.installed().compiled()).isNotSameAs(original.compiled());
    }

    @Test
    void anInvalidSnippetLeavesTheVmCacheOnLookup() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineConstant("bonus", ScriptType.I32, 1);
        var snippets = runtimeOf(vm).snippets();
        var key = new SnippetKey("bonus", ExpectedResult.ANY);
        var original = snippets.installed(key);

        vm.defineConstant("bonus", ScriptType.I32, 2);

        assertThat(snippets.installed(key)).isNotSameAs(original);
        assertThat(vm.evaluate("bonus")).isEqualTo(2);
    }

    @Test
    void evaluatingACachedTextReusesItsInstallationAndEntry() {
        var vm = Engine.create().newVm(_ -> {});
        var snippets = runtimeOf(vm).snippets();
        var key = new SnippetKey("1 + 2", ExpectedResult.ANY);

        assertThat(vm.evaluate("1 + 2")).isEqualTo(3);
        var installed = snippets.installed(key);
        var evaluator = installed.evaluator();
        assertThat(vm.evaluate("1 + 2")).isEqualTo(3);

        assertThat(snippets.installed(key)).isSameAs(installed);
        assertThat(installed.evaluator()).isSameAs(evaluator);
    }

    @Test
    void aStaleSnippetIsNotEvaluatedThroughTheEntryItWasEvaluatedWith() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineConstant("bonus", ScriptType.I32, 1);
        vm.defineVariable("gold", ScriptType.I32, 10);
        var snippets = runtimeOf(vm).snippets();
        assertThat(vm.evaluate("bonus")).isEqualTo(1);
        assertThat(vm.evaluate("gold")).isEqualTo(10);
        var bonusEntry =
                snippets.installed(new SnippetKey("bonus", ExpectedResult.ANY)).evaluator();
        var goldEntry =
                snippets.installed(new SnippetKey("gold", ExpectedResult.ANY)).evaluator();

        vm.defineConstant("bonus", ScriptType.I32, 2);
        vm.defineVariable("gold", ScriptType.F32, 2.5f);

        assertThat(vm.evaluate("bonus")).isEqualTo(2);
        assertThat(vm.evaluate("gold")).isEqualTo(2.5f);
        assertThat(snippets.installed(new SnippetKey("bonus", ExpectedResult.ANY))
                        .evaluator())
                .isNotSameAs(bonusEntry);
        assertThat(snippets.installed(new SnippetKey("gold", ExpectedResult.ANY))
                        .evaluator())
                .isNotSameAs(goldEntry);
    }

    @Test
    void aCachedEntryKeepsTrapsAndResultsWithoutAValue() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineVariable("zero", ScriptType.I32, 0);

        for (var evaluation = 0; evaluation < 2; evaluation++) {
            assertThatThrownBy(() -> vm.evaluate("1 % zero"))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class,
                            trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO));
            assertThat(vm.evaluate("zero += 0;")).isNull();
        }
    }

    /// The record a typed snippet returns is part of its key (milestone 4 design 8.3): one text requested as two
    /// records of one struct is two entries, each installed in a class whose method returns its record.
    @Test
    void twoRecordsOfOneStructAreTwoEntriesOfOneText() {
        var vm = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .mapRecord(OtherPosition.class, "vec3")
                .build()
                .newVm(_ -> {});
        var snippets = runtimeOf(vm).snippets();
        var text = "vec3(1.0, 2.0, 3.0)";

        assertThat(vm.snippet(text, PositionSnippet.class).get()).isEqualTo(new Position(1, 2, 3));
        assertThat(vm.snippet(text, OtherPositionSnippet.class).get()).isEqualTo(new OtherPosition(1, 2, 3));

        assertThat(snippets.cachedKeys())
                .extracting(SnippetKey::expected)
                .extracting(expected -> (Object) ((ExpectedResult.AsRecord) expected).record())
                .containsExactly(Position.class, OtherPosition.class);
        assertThat(snippets.cachedKeys())
                .extracting(
                        key -> (Object) snippets.installed(key).method().type().returnType())
                .containsExactly(Position.class, OtherPosition.class);
    }

    /// One text evaluated with no stated type, requested as a handle of a stated type and run in a module's
    /// scope is three entries of the VM's cache, the evaluation's keyed by its text (milestone 9 design 9, P4),
    /// each with its own installation, all three under the one capacity.
    @Test
    void oneTextWithAndWithoutAStatedTypeIsThreeEntriesUnderOneCapacity() {
        var vm = Engine.builder().snippetCacheCapacity(3).build().newVm(_ -> {});
        vm.load(Source.of("shop.script", "var price = 4;"));
        var snippets = runtimeOf(vm).snippets();
        var untyped = new SnippetKey("2 + 3", ExpectedResult.ANY);
        var typed = new SnippetKey("2 + 3", ExpectedResult.of(BuiltinType.I32));

        assertThat(vm.evaluate("2 + 3")).isEqualTo(5);
        assertThat(vm.snippet("2 + 3", IntSupplier.class).getAsInt()).isEqualTo(5);
        assertThat(vm.evaluateInModule("shop", "2 + 3")).isEqualTo(5);
        assertThat(vm.evaluate("2 + 3")).isEqualTo(5);

        var inModule = new SnippetKey("2 + 3", ExpectedResult.ANY, "shop");
        assertThat(snippets.cachedKeys()).containsExactly(typed, inModule, untyped);
        vm.evaluate("7");
        assertThat(snippets.cachedKeys()).containsExactly(inModule, untyped, new SnippetKey("7", ExpectedResult.ANY));
        assertThat(snippets.installed(untyped)).isNotSameAs(snippets.installed(typed));
    }

    /// An evaluation found by its text is invalidated as any snippet is: a redefinition of a global it uses
    /// compiles it again, and a redefinition of another global keeps its installation.
    @Test
    void anEvaluationFoundByItsTextIsInvalidatedByARelatedRedefinitionOnly() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineConstant("bonus", ScriptType.I32, 1);
        vm.defineConstant("other", ScriptType.I32, 1);
        var snippets = runtimeOf(vm).snippets();
        var key = new SnippetKey("bonus + 1", ExpectedResult.ANY);
        assertThat(vm.evaluate("bonus + 1")).isEqualTo(2);
        var original = snippets.installed(key);

        vm.defineConstant("other", ScriptType.I32, 5);
        assertThat(vm.evaluate("bonus + 1")).isEqualTo(2);
        assertThat(snippets.installed(key)).isSameAs(original);

        vm.defineConstant("bonus", ScriptType.I32, 10);
        assertThat(vm.evaluate("bonus + 1")).isEqualTo(11);
        assertThat(snippets.installed(key)).isNotSameAs(original);
    }

    private static VmRuntime runtimeOf(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm);
    }
}
