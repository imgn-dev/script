package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.VmRuntime.UnitDefiner;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class VmRuntimeTest {

    private static final int MAXIMUM_COLLECTION_ROUNDS = 50;

    /// An engine that outlives the VMs created from it, as a host's does.
    private static final Engine ENGINE = Engine.create();

    @Test
    void aModulesClassesAreUnloadedWhenItsVmIsDropped() throws InterruptedException {
        var loaderReference = loadModuleAndForgetTheVm();

        for (var round = 0; round < MAXIMUM_COLLECTION_ROUNDS && loaderReference.get() != null; round++) {
            System.gc();
            Thread.sleep(10);
        }

        assertThat(loaderReference.get())
                .as("the module's class loader should be collected once nothing references its VM; if this fails, "
                        + "something outside the VM (a cache, a static field, a proxy) still holds a script class")
                .isNull();
    }

    @Test
    void aSnippetsClassesAreUnloadedWhenItsVmIsDropped() throws InterruptedException {
        var loaderReference = evaluateSnippetAndForgetTheVm();

        for (var round = 0; round < MAXIMUM_COLLECTION_ROUNDS && loaderReference.get() != null; round++) {
            System.gc();
            Thread.sleep(10);
        }

        assertThat(loaderReference.get())
                .as("the snippet's class loader should be collected once nothing references its VM; the engine's "
                        + "snippet cache holds only class bytes")
                .isNull();
    }

    @Test
    void aStackOverflowWhileTheUnitIsDefinedLeavesTheNameFree() {
        var printed = new ArrayList<String>();
        // Simulates a host function loading a module at the very end of the stack: defining the unit overflows once.
        var overflowNext = new AtomicBoolean(true);
        UnitDefiner unitDefiner = (compiled, linkageTable) -> {
            if (overflowNext.getAndSet(false)) {
                throw new StackOverflowError();
            }
            return ModuleInstaller.defineUnit(compiled, linkageTable, CompilerRuntime.loadableClasses());
        };
        var runtime = new VmRuntime(new EngineState(1), printed::add, unitDefiner, GlobalState::addDependant);
        var module = compile("overflow", "print(\"initialised\");");

        assertThatThrownBy(() -> runtime.install(module)).isInstanceOf(StackOverflowError.class);
        assertThat(runtime.unitLoaders()).isEmpty();
        assertThat(printed).isEmpty();

        runtime.install(module);

        assertThat(printed).containsExactly("initialised");
        assertThat(runtime.unitLoaders()).hasSize(1);
    }

    @Test
    void anErrorWhileRegisteringTheDependantsLeavesTheNameFreeAndTheDefinitionsRedefinable() {
        var printed = new ArrayList<String>();
        // Simulates a host function loading a module at the very end of the stack: the registrations overflow once,
        // after the first dependency.
        var overflowNext = new AtomicBoolean(true);
        var runtime = new VmRuntime(
                new EngineState(1),
                printed::add,
                (compiled, linkageTable) ->
                        ModuleInstaller.defineUnit(compiled, linkageTable, CompilerRuntime.loadableClasses()),
                (globals, moduleName, dependencies) -> {
                    if (overflowNext.getAndSet(false)) {
                        globals.addDependant(moduleName, dependencies.subList(0, 1));
                        throw new StackOverflowError();
                    }
                    globals.addDependant(moduleName, dependencies);
                });
        runtime.globals().defineVariable("first", BuiltinType.I32, false, 1);
        runtime.globals().defineVariable("second", BuiltinType.I32, false, 2);
        var module = Compiler.compile(
                Source.of("partial.script", "print(first + second);"),
                "partial",
                runtime.globals().scope());
        assertThat(module.dependencies()).hasSize(2);

        assertThatThrownBy(() -> runtime.install(module)).isInstanceOf(StackOverflowError.class);

        assertThat(printed).isEmpty();
        assertThat(runtime.unitLoaders()).isEmpty();
        runtime.requireNameIsFree("partial");
        runtime.globals().defineVariable("first", BuiltinType.BOOL, false, true);
        runtime.globals().defineVariable("second", BuiltinType.BOOL, false, true);
    }

    @Test
    void aModuleThatTrappedLeavesNoLoaderBehind() {
        var runtime = ApiAccess.factory().runtimeOf(Engine.create().newVm(_ -> {}));

        assertThatThrownBy(() -> runtime.install(compile("trapping", "print(1 / 0);")))
                .isInstanceOf(ScriptTrap.class);

        assertThat(runtime.unitLoaders()).isEmpty();
        runtime.requireNameIsFree("trapping");
    }

    /// Each VM has return registers of its own, which the linkage entry of a unit installed in it resolves to
    /// (milestone 4 design 7.4).
    @Test
    void theReturnRegistersEntryResolvesToTheVmsOwnRegisters() {
        var compiled = compile("registers", "print(1);");
        var linkage = new ArrayList<>(compiled.linkage());
        linkage.add(new LinkageRequest.ReturnRegisters());
        var withRegisters = new CompilationResult(
                compiled.moduleName(),
                compiled.sourceName(),
                compiled.diagnostics(),
                compiled.classes(),
                linkage,
                compiled.dependencies(),
                compiled.exportedFunctions(),
                compiled.layouts());
        var firstTable = new ArrayList<Object>();
        var secondTable = new ArrayList<Object>();
        var first = runtimeRecordingLinkage(firstTable);
        var second = runtimeRecordingLinkage(secondTable);

        first.install(withRegisters);
        second.install(withRegisters);

        assertThat(firstTable.getLast()).isSameAs(first.registers());
        assertThat(secondTable.getLast()).isSameAs(second.registers());
        assertThat(first.registers()).isNotSameAs(second.registers());
    }

    /// Returns a runtime that defines units as a VM does, after adding their resolved linkage table to `table`.
    private static VmRuntime runtimeRecordingLinkage(List<Object> table) {
        UnitDefiner unitDefiner = (compiled, linkageTable) -> {
            table.addAll(linkageTable);
            return ModuleInstaller.defineUnit(compiled, linkageTable, CompilerRuntime.loadableClasses());
        };
        return new VmRuntime(new EngineState(1), _ -> {}, unitDefiner, GlobalState::addDependant);
    }

    private static WeakReference<ScriptClassLoader> loadModuleAndForgetTheVm() {
        var runtime = ApiAccess.factory().runtimeOf(Engine.create().newVm(line -> {}));
        runtime.install(compile("transient", "print(1 + 1);"));
        var loader = runtime.unitLoaders().getFirst();
        assertThat(loader.getName()).isEqualTo("script:transient");
        return new WeakReference<>(loader);
    }

    private static WeakReference<ScriptClassLoader> evaluateSnippetAndForgetTheVm() {
        var runtime = ApiAccess.factory().runtimeOf(ENGINE.newVm(line -> {}));
        assertThat(runtime.snippets().evaluate("1 + 1")).isEqualTo(2);
        var loader = runtime.snippets().cachedLoaders().getFirst();
        assertThat(loader.getName()).isEqualTo("script:<snippet>");
        return new WeakReference<>(loader);
    }

    private static CompilationResult compile(String moduleName, String text) {
        return Compiler.compile(Source.of(moduleName + ".script", text), moduleName, GlobalScope.EMPTY);
    }
}
