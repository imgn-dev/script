package be.imgn.script.internal.save.evolution;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/// Saves state with one version of some modules and decodes it against another (milestone 7 design 9), for the
/// tests of the matcher. A module is given as `name: text`, its source named after it.
final class Evolution {

    private Evolution() {}

    /// Returns an engine that declares what the tests use: the class `Item`, saved by the codec `item`, the
    /// function `item`, the enum class `Direction`, the event `hit(i32)`, and the saved host array `speeds`.
    static Engine.Builder engineBuilder() {
        return Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("hit", ScriptType.I32);
    }

    static Engine engine() {
        return engineBuilder().build();
    }

    /// Returns the bytes of a VM of `engine` that `setUp` prepared and that loaded `modules`.
    static byte[] save(Engine engine, Consumer<Vm> setUp, String... modules) {
        var vm = engine.newVm(_ -> {});
        setUp.accept(vm);
        for (var module : modules) {
            vm.load(sourceOf(module));
        }
        return vm.save();
    }

    static byte[] save(Engine engine, String... modules) {
        return save(engine, _ -> {}, modules);
    }

    /// Decodes `bytes` against `modules`, compiled for a new VM of `engine` that `setUp` prepared.
    /// Decodes as [#decode(Engine, byte[], Migration, String...)] does, and returns the number of struct and
    /// sum-type conversion plans built.
    static int plansBuilt(Engine engine, byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(_ -> {});
        var sources = new ArrayList<Source>();
        for (var module : modules) {
            sources.add(sourceOf(module));
        }
        var factory = ApiAccess.factory();
        var results = new ArrayList<CompilationResult>();
        for (var compiled : engine.compileAll(sources, vm.definitions())) {
            results.add(factory.compilationResultOf(compiled));
        }
        return StateMatcher.plansBuilt(bytes, results, factory.runtimeOf(vm).restoreSlots(), migration);
    }

    static DetachedState decode(
            Engine engine, Consumer<Vm> setUp, byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(_ -> {});
        setUp.accept(vm);
        var sources = new ArrayList<Source>();
        for (var module : modules) {
            sources.add(sourceOf(module));
        }
        var factory = ApiAccess.factory();
        var results = new ArrayList<CompilationResult>();
        for (var compiled : engine.compileAll(sources, vm.definitions())) {
            results.add(factory.compilationResultOf(compiled));
        }
        return StateMatcher.decode(bytes, results, factory.runtimeOf(vm).restoreSlots(), migration);
    }

    static DetachedState decode(Engine engine, byte[] bytes, Migration migration, String... modules) {
        return decode(engine, _ -> {}, bytes, migration, modules);
    }

    private static Source sourceOf(String module) {
        var colon = module.indexOf(':');
        return Source.of(module.substring(0, colon).strip() + ".script", module.substring(colon + 1));
    }

    /// Returns the values of the variables of module `module` of `state`, as `name=[scalars]` lines.
    static List<String> values(DetachedState state, String module) {
        var lines = new ArrayList<String>();
        for (var values : state.modules()) {
            if (values.name().equals(module)) {
                values.variables().forEach(variable -> lines.add(variable.toString()));
            }
        }
        return lines;
    }
}
