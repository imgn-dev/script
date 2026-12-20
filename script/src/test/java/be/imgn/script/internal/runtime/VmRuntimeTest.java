package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.VmRuntime.UnitDefiner;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import be.imgn.script.testsuite.fixtures.Position;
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
            return ModuleInstaller.defineUnit(
                    compiled, linkageTable, CompilerRuntime.loadableClasses(), TrapSettings.DEFAULT);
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
                (compiled, linkageTable) -> ModuleInstaller.defineUnit(
                        compiled, linkageTable, CompilerRuntime.loadableClasses(), TrapSettings.DEFAULT),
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
        var withRegisters = withLinkage(compiled, linkage);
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

    /// A unit's collection entries resolve per VM (milestone 5 design 8.2): the pin stack to the VM's own; a shape to
    /// one instance per descriptor, which the installation's empty storage of that descriptor shares; and an empty
    /// storage to an immortal storage of length 0, one per installation (a unit lists each request once).
    @Test
    void theCollectionEntriesResolvePerVm() {
        var compiled = compile("collections", "print(1);");
        var linkage = new ArrayList<>(compiled.linkage());
        var start = linkage.size();
        linkage.add(new LinkageRequest.PinStack());
        linkage.add(new LinkageRequest.CollectionShape("I//i32"));
        linkage.add(new LinkageRequest.EmptyCollection("I//i32"));
        linkage.add(new LinkageRequest.EmptyCollection("Z//bool"));
        var withCollections = withLinkage(compiled, linkage);
        var firstTable = new ArrayList<Object>();
        var secondTable = new ArrayList<Object>();
        var first = runtimeRecordingLinkage(firstTable);
        var second = runtimeRecordingLinkage(secondTable);

        first.install(withCollections);
        second.install(withCollections);

        assertThat(firstTable.get(start)).isSameAs(first.entryState().pinStack());
        assertThat(secondTable.get(start)).isSameAs(second.entryState().pinStack());
        assertThat(first.entryState().pinStack())
                .isNotSameAs(second.entryState().pinStack());
        var shape = (ColumnShape) firstTable.get(start + 1);
        var empty = (ColumnStorage) firstTable.get(start + 2);
        assertThat(shape.descriptor()).isEqualTo("I//i32");
        assertThat(empty.shape()).isSameAs(shape);
        assertThat(empty.isImmortal()).isTrue();
        assertThat(empty.length()).isZero();
        assertThat(((ColumnStorage) firstTable.get(start + 3)).shape().descriptor())
                .isEqualTo("Z//bool");
        assertThat(secondTable.get(start + 2)).isNotSameAs(empty);
    }

    /// A unit that reads a field of a global variable of a struct type links to the cell of each scalar it
    /// reads, which the VM owns (milestone 4 design 7.6).
    @Test
    void aGlobalScalarEntryResolvesToItsCell() {
        var engineState = ApiAccess.factory()
                .runtimeOf(Engine.builder()
                        .mapRecord(Position.class, "vec3")
                        .build()
                        .newVm(_ -> {}))
                .engineState();
        var table = new ArrayList<Object>();
        var runtime = runtimeRecordingLinkage(engineState, table);
        var type = HostTypes.toType(ScriptType.of(Position.class), engineState.javaClasses());
        var signature = new VariableSignature(type, false, Position.class);
        var entry = runtime.defineVariable("world.spawn", signature, new Position(1, 2, 3));
        var compiled = Compiler.compile(
                Source.of("reader.script", "print(world.spawn.y);"),
                "reader",
                runtime.globals().scope());

        runtime.install(compiled);

        var index = compiled.linkage().indexOf(new LinkageRequest.GlobalScalar("world.spawn", signature, 1));
        assertThat(index).isNotNegative();
        assertThat(table.get(index)).isSameAs(entry.scalarCells().get(1));
        assertThat(compiled.linkage()).doesNotContain(new LinkageRequest.GlobalScalar("world.spawn", signature, 0));
    }

    /// Returns a runtime that defines units as a VM does, after adding their resolved linkage table to `table`.
    private static VmRuntime runtimeRecordingLinkage(List<Object> table) {
        return runtimeRecordingLinkage(new EngineState(1), table);
    }

    /// Returns a runtime of an engine of state `engineState` that defines units as a VM does, after adding their
    /// resolved linkage table to `table`.
    private static VmRuntime runtimeRecordingLinkage(EngineState engineState, List<Object> table) {
        UnitDefiner unitDefiner = (compiled, linkageTable) -> {
            table.addAll(linkageTable);
            return ModuleInstaller.defineUnit(
                    compiled, linkageTable, CompilerRuntime.loadableClasses(), TrapSettings.DEFAULT);
        };
        return new VmRuntime(engineState, _ -> {}, unitDefiner, GlobalState::addDependant);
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

    private static CompilationResult withLinkage(CompilationResult compiled, List<LinkageRequest> linkage) {
        return new CompilationResult(
                compiled.moduleName(),
                compiled.sourceName(),
                compiled.diagnostics(),
                compiled.classes(),
                linkage,
                compiled.dependencies(),
                compiled.exportedFunctions(),
                compiled.layouts(),
                compiled.valueCallTypes(),
                compiled.moduleInterface(),
                compiled.linkedModules(),
                compiled.interfaceUses(),
                compiled.publications(),
                compiled.publicationUses(),
                compiled.stateSchema(),
                compiled.source(),
                compiled.consoleResult());
    }

    private static CompilationResult compile(String moduleName, String text) {
        return Compiler.compile(Source.of(moduleName + ".script", text), moduleName, GlobalScope.EMPTY);
    }
}
