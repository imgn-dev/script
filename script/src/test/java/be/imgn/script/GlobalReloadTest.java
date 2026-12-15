package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Milestone 7 design 11.2, 11.3 and 11.5: a reload of modules that publish global definitions or
/// replace functions. A publication whose fingerprint and layout stay is kept, with its handles; any other is
/// retired, its handles refusing use and snippets relinking; a reload that would leave code outside the batch on
/// a retired definition, or a replaced function without its replacement, is refused. After every successful
/// reload the VM's invariants hold, and its save restores into a new VM with the current code and saves again to
/// the same bytes.
@ParameterizedClass
@EnumSource(Metering.class)
class GlobalReloadTest {

    private static final Pattern IMPORT = Pattern.compile("import (\\w+);");

    private final Engine engine;

    private final List<String> printed = new ArrayList<>();

    /// What the host function `probe` returns: what a test makes it run.
    private IntSupplier probed = () -> 0;

    private final Vm vm;

    /// The current source of each module, by name, in position order.
    private final Map<String, String> current = new LinkedHashMap<>();

    /// The modules the host permitted to replace a function, by path, in the order of the permissions.
    private final Map<String, String> permits = new LinkedHashMap<>();

    GlobalReloadTest(Metering metering) {
        engine = metering.builder().build();
        vm = newVm(printed);
    }

    private Vm newVm(List<String> output) {
        var newVm = engine.newVm(output::add);
        newVm.defineFunction("roll", IntUnaryOperator.class, sides -> sides);
        newVm.defineVariable("gold", ScriptType.I32, 1);
        newVm.defineFunction("probe", IntSupplier.class, () -> probed.getAsInt());
        return newVm;
    }

    private static Source sourceOf(String source) {
        var colon = source.indexOf(':');
        return Source.of(source.substring(0, colon).strip() + ".script", source.substring(colon + 1));
    }

    private static List<Source> sourcesOf(String... sources) {
        var list = new ArrayList<Source>();
        for (var source : sources) {
            list.add(sourceOf(source));
        }
        return list;
    }

    private static String nameOf(String source) {
        return source.substring(0, source.indexOf(':')).strip();
    }

    private void load(String source) {
        vm.load(sourceOf(source));
        current.put(nameOf(source), source);
    }

    private void permit(String path, String moduleName) {
        vm.permitReplacement(path, moduleName);
        permits.put(path, moduleName);
    }

    private List<Mismatch> reload(String... sources) {
        return reload(Migration.DEFAULT, sources);
    }

    private List<Mismatch> reload(Migration migration, String... sources) {
        var slots = VmInvariants.slotsOf(vm);
        var report = vm.reload(sourcesOf(sources), migration);
        for (var source : sources) {
            current.put(nameOf(source), source);
        }
        VmInvariants.checkAfterReload(vm, slots);
        checkReloaded();
        return report;
    }

    /// Checks that the save of the VM restores into a new VM, with the current code compiled module by module in
    /// a scratch VM given the host's permissions, and saves again to the same bytes. The modules are compiled in
    /// position order, except that a module whose imports are not compiled yet waits for them: a replaced module
    /// may import an addition, which comes after it.
    private void checkReloaded() {
        var bytes = vm.save();
        var scratch = newVm(new ArrayList<>());
        var modules = new ArrayList<CompiledModule>();
        var waiting = new ArrayList<>(current.entrySet());
        while (!waiting.isEmpty()) {
            var module = firstCompilable(waiting);
            var name = module.getKey();
            for (var permit : permits.entrySet()) {
                if (permit.getValue().equals(name)) {
                    scratch.permitReplacement(permit.getKey(), permit.getValue());
                }
            }
            modules.add(scratch.load(sourceOf(module.getValue())));
            waiting.remove(module);
        }
        var restored = newVm(new ArrayList<>());
        restored.restore(SavedVm.parse(bytes), modules);
        VmInvariants.check(restored);
        assertThat(restored.save()).as("the save of the reloaded VM, restored").isEqualTo(bytes);
    }

    /// Returns the first of the modules `waiting`, by name with their source, that imports none of them.
    private static Map.Entry<String, String> firstCompilable(List<Map.Entry<String, String>> waiting) {
        for (var module : waiting) {
            var imports = IMPORT.matcher(module.getValue());
            var ready = true;
            while (imports.find()) {
                ready &= !contains(waiting, imports.group(1));
            }
            if (ready) {
                return module;
            }
        }
        throw new AssertionError("modules that import each other: " + waiting);
    }

    private static boolean contains(List<Map.Entry<String, String>> modules, String name) {
        for (var module : modules) {
            if (module.getKey().equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void aPublicationWhoseLayoutStaysIsKeptWithItsHandles() {
        load("m: export global fn twice(n: i32) -> i32 { return n * 2; }\nexport global var level = 3;");
        load("u: export let f = twice;\nexport fn viaValue(n: i32) -> i32 { return f(n); }");
        var snippet = vm.snippet("twice(level)", IntSupplier.class);
        var level = vm.variable("level");
        assertThat(vm.evaluate("twice(4)")).isEqualTo(8);

        reload("m: export global fn twice(n: i32) -> i32 { return n * 3; }\nexport global var level = 7;");

        assertThat(snippet.getAsInt()).isEqualTo(9);
        assertThat(level.get()).isEqualTo(3);
        assertThat(vm.call("u", "viaValue", 2)).isEqualTo(6);
        assertThat(vm.evaluate("twice(4)")).isEqualTo(12);
        assertThat(vm.definingModule("twice")).contains("m");
    }

    /// A kept publication takes the signature of its publisher's new version: code compiled after the reload sees
    /// one type where the path's signature and the new interface meet.
    @Test
    void aKeptPublicationHasTheNewVersionsTypes() {
        load("m: export struct Spot { x: i32 }\nexport global fn spot() -> Spot { return Spot { x: 2 }; }");

        reload("m: export struct Spot { x: i32 }\nexport global fn spot() -> Spot { return Spot { x: 4 }; }");
        load("w: import m;\nexport fn same() -> i32 { let s: m.Spot = spot(); return s.x; }");

        assertThat(vm.call("w", "same")).isEqualTo(4);
        assertThat(vm.evaluate("spot().x")).isEqualTo(4);
        checkReloaded();
    }

    /// A value of a path whose definition the reload retires, held in the state, binds to the new definition's
    /// value; the old value, which Java may hold, is retired.
    @Test
    void aSavedValueOfARetiredPathBindsToTheNewDefinition() {
        load("m: export global struct Spot { x: i32 }\nexport global fn spotX(s: Spot) -> i32 { return s.x; }");
        load("u: var f = spotX;\nexport fn run() -> i32 { return f(Spot { x: 3 }); }");
        assertThat(vm.call("u", "run")).isEqualTo(3);

        var report = reload(
                "m: export global struct Spot { x: i32, y: i32 = 1 }"
                        + "\nexport global fn spotX(s: Spot) -> i32 { return s.x + s.y; }",
                "u: import m;\nvar f = spotX;\nexport fn run() -> i32 { return f(Spot { x: 3 }); }");

        assertThat(report).isEmpty();
        assertThat(vm.call("u", "run")).isEqualTo(4);
    }

    @Test
    void aPublicationWhoseSignatureChangesIsRetired() {
        load("m: export struct Spot { x: i32 }\nexport global fn spot() -> Spot { return Spot { x: 2 }; }"
                + "\nexport global var level = 3;");
        var snippet = vm.snippet("spot().x", IntSupplier.class);
        var level = vm.variable("level");
        assertThat(snippet.getAsInt()).isEqualTo(2);

        reload(
                _ -> Resolution.reset(),
                "m: export struct Spot { x: i32, y: i32 }"
                        + "\nexport global fn spot() -> Spot { return Spot { x: 5, y: 1 }; }"
                        + "\nexport global var level = \"high\";");

        assertThat(snippet.getAsInt()).as("the snippet relinks").isEqualTo(5);
        assertThatThrownBy(level::get)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the definition of global variable 'level' was retired by a reload");
        assertThat(vm.variable("level").get()).isEqualTo("high");
        assertThat(vm.evaluate("spot().x + spot().y")).isEqualTo(6);
    }

    /// R2-S7: the switch invalidates the redefinition switch point, so a snippet handle made before the reload and
    /// one made during it, both called by an initialiser of the batch once the publisher's new version published,
    /// link to the new definitions.
    @Test
    void snippetHandlesCalledDuringTheReloadLinkToTheNewDefinitions() {
        load("m: export struct Spot { x: i32 }\nexport global fn spot() -> Spot { return Spot { x: 2 }; }");
        var before = vm.snippet("spot().x", IntSupplier.class);
        assertThat(before.getAsInt()).isEqualTo(2);
        probed = () -> before.getAsInt() * 10
                + vm.snippet("spot().y", IntSupplier.class).getAsInt();

        reload(
                "m: export struct Spot { x: i32, y: i32 }"
                        + "\nexport global fn spot() -> Spot { return Spot { x: 5, y: 1 }; }",
                "n: import m;\nvar seen = probe();\nexport fn read() -> i32 { return seen; }");

        assertThat(vm.call("n", "read")).isEqualTo(51);
        assertThat(before.getAsInt()).isEqualTo(5);
    }

    @Test
    void aRemovedPublicationIsRetired() {
        load("m: export global fn twice(n: i32) -> i32 { return n * 2; }\nexport global var level = 3;");
        var snippet = vm.snippet("twice(2)", IntSupplier.class);
        var level = vm.variable("level");

        reload("m: var level = 3;\nexport fn other() -> i32 { return level; }");

        assertThatThrownBy(snippet::getAsInt).isInstanceOf(CompilationException.class);
        assertThatThrownBy(level::get).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.definingModule("twice")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.evaluate("twice(2)")).isInstanceOf(CompilationException.class);
        vm.defineFunction("twice", IntUnaryOperator.class, n -> n * 4);
        assertThat(vm.evaluate("twice(2)")).isEqualTo(8);
    }

    @Test
    void aModuleOutsideTheBatchThatUsesARetiredPublicationRefusesTheReload() {
        load("m: export global fn twice(n: i32) -> i32 { return n * 2; }\nexport global var level = 3;");
        load("u: export fn use() -> i32 { return twice(level); }");
        load("v: export let f = twice;");
        var before = vm.save();

        assertThatThrownBy(() -> vm.reload(sourcesOf(
                        "m: export global fn twice(n: f32) -> f32 { return n; }\nexport global var level = 3;")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'u' uses 'twice', whose layout changed in the reload; reload 'u' with it")
                .hasMessageContaining("module 'v' uses 'twice'")
                .hasMessageNotContaining("'level'");
        assertThatThrownBy(() ->
                        vm.reload(sourcesOf("m: var level = 3;\nexport global fn twice(n: i32) -> i32 { return n; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'u' uses 'level', which the reload removes; reload 'u' with it");
        assertThat(vm.save()).isEqualTo(before);
        assertThat(vm.call("u", "use")).isEqualTo(6);

        reload(
                _ -> Resolution.reset(),
                "m: export global fn twice(n: f32) -> f32 { return n; }\nexport global var level = 3;",
                "u: import m;\nexport fn use() -> f32 { return twice(1.5) + f32(level); }",
                "v: import m;\nexport let f = twice;");
        assertThat(vm.call("u", "use")).isEqualTo(4.5f);
    }

    /// A path whose publisher the reload changes is a new definition: the old one is retired, and a module
    /// outside the batch that uses it refuses the reload.
    @Test
    void aPathThatChangesPublisherIsANewDefinition() {
        load("m: export global fn twice(n: i32) -> i32 { return n * 2; }");
        load("u: export fn use() -> i32 { return twice(2); }");
        var snippet = vm.snippet("twice(2)", IntSupplier.class);

        assertThatThrownBy(() -> vm.reload(sourcesOf(
                        "m: export fn none() -> i32 { return 0; }",
                        "n: export global fn twice(n: i32) -> i32 { return n * 5; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining(
                        "module 'u' uses 'twice', which the reload moves to module 'n'; reload 'u'" + " with it");
        reload(
                "m: export fn none() -> i32 { return 0; }",
                "n: export global fn twice(n: i32) -> i32 { return n * 5; }",
                "u: import n;\nexport fn use() -> i32 { return twice(2); }");

        assertThat(vm.definingModule("twice")).contains("n");
        assertThat(snippet.getAsInt()).isEqualTo(10);
        assertThat(vm.call("u", "use")).isEqualTo(10);
    }

    /// An addition replaces a function with the host's permission, once its initialiser ran, as an installation
    /// does.
    @Test
    void anAdditionReplacesAHostFunction() {
        load("m: export fn one() -> i32 { return 1; }");
        var snippet = vm.snippet("roll(2)", IntSupplier.class);
        permit("roll", "dice");

        reload("dice: export global fn roll(sides: i32) -> i32 { return sides * 10; }\nvar first = roll(1);"
                + "\nexport fn read() -> i32 { return first; }");

        assertThat(vm.call("dice", "read")).as("its own function, by name").isEqualTo(10);
        assertThat(snippet.getAsInt()).isEqualTo(20);
        assertThat(vm.definingModule("roll")).contains("dice");
    }

    @Test
    void anAdditionPublishes() {
        load("m: export fn one() -> i32 { return 1; }");

        reload(
                "n: export global fn three() -> i32 { return 3; }\nexport global var count = 2;",
                "o: import n;\nexport fn six() -> i32 { return three() * count; }");

        assertThat(vm.evaluate("three() + count")).isEqualTo(5);
        assertThat(vm.call("o", "six")).isEqualTo(6);
        assertThat(vm.definingModule("three")).contains("n");
    }

    @Test
    void aReplacedHostFunctionIsKept() {
        permit("roll", "dice");
        load("dice: export global fn roll(sides: i32) -> i32 { return sides * 10; }");
        var snippet = vm.snippet("roll(2)", IntSupplier.class);
        assertThat(snippet.getAsInt()).isEqualTo(20);

        reload("dice: export global fn roll(sides: i32) -> i32 { return sides * 100; }");

        assertThat(snippet.getAsInt()).isEqualTo(200);
        assertThat(vm.evaluate("roll(3)")).isEqualTo(300);
        assertThat(vm.definingModule("roll")).contains("dice");
    }

    @Test
    void aReloadThatStopsReplacingAFunctionIsRefused() {
        permit("roll", "dice");
        load("dice: export global fn roll(sides: i32) -> i32 { return sides * 10; }");
        var before = vm.save();

        assertThatThrownBy(() -> vm.reload(sourcesOf("dice: export fn other() -> i32 { return 1; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'dice' replaces 'roll' ('fn(i32) -> i32'), and its new version does"
                        + " not replace it");
        assertThatThrownBy(
                        () -> vm.reload(sourcesOf("dice: export global fn roll(sides: f32) -> f32 { return sides; }")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0306");
        assertThat(vm.save()).isEqualTo(before);
        assertThat(vm.evaluate("roll(3)")).isEqualTo(30);
    }

    @Test
    void aReplacedModuleFunctionIsKeptAcrossReloadsOfEitherModule() {
        load("waves: export global fn spawnWave(size: i32) -> i32 { return size; }");
        permit("spawnWave", "mod2");
        load("mod2: export global fn spawnWave(size: i32) -> i32 { return size * 100; }");
        var snippet = vm.snippet("spawnWave(3)", IntSupplier.class);

        reload("waves: export global fn spawnWave(size: i32) -> i32 { return size + 1; }");
        assertThat(snippet.getAsInt()).isEqualTo(300);
        assertThat(vm.definingModule("spawnWave")).contains("mod2");

        reload("mod2: export global fn spawnWave(size: i32) -> i32 { return size * 1000; }");
        assertThat(snippet.getAsInt()).isEqualTo(3000);
        assertThat(vm.evaluate("spawnWave(1)")).isEqualTo(1000);

        assertThatThrownBy(() ->
                        vm.reload(sourcesOf("waves: export global fn spawnWave(size: f32) -> f32 { return size; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'mod2' replaces 'spawnWave', which the reload changes");
        assertThatThrownBy(() -> vm.reload(sourcesOf("waves: export fn none() -> i32 { return 0; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'mod2' replaces 'spawnWave', which the reload removes");
        assertThat(vm.evaluate("spawnWave(1)")).isEqualTo(1000);
    }

    @Test
    void aPublishedStructVariableIsKeptOrRebuiltByItsLayout() {
        load("m: export struct Spot { x: i32 }\nexport global var spot = Spot { x: 1 };"
                + "\nexport fn move() { spot.x += 1; }");
        vm.call("m", "move");

        reload("m: export struct Spot { x: i32 }\nexport global var spot = Spot { x: 5 };"
                + "\nexport fn move() { spot.x += 10; }");
        vm.call("m", "move");
        assertThat(vm.evaluate("spot.x")).isEqualTo(12);

        reload("m: export struct Spot { x: i32, y: i32 = 4 }\nexport global var spot = Spot { x: 5, y: 1 };"
                + "\nexport fn move() { spot.x += 10; }");
        assertThat(vm.evaluate("spot.x + spot.y")).isEqualTo(16);
    }
}
