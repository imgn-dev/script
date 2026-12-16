package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// What an importer installs against (milestone 6 design 6.5): a module compiled against the interfaces of the
/// modules it imports installs wherever the definitions it uses, and the layouts of every type they reach, are
/// unchanged, in any VM of the engine, and nowhere else. Each refusal is a [DefinitionsChangedException] naming
/// the first change, thrown before anything is linked, never a `WrongMethodTypeException`; and each importer
/// refused installs in a VM where the modules it was compiled against are loaded again from the same sources.
class InterfaceFingerprintTest {

    /// `b` uses only `a.apply(a.make())` and never names `a.Damage`, whose layout its code depends on.
    private static final String DAMAGE = """
            export struct Damage { amount: i32, bonus: i32 = 1 }
            export fn make() -> Damage { return Damage { amount: 3 }; }
            export fn apply(d: Damage) -> i32 { return d.amount * 10 + d.bonus; }
            """;

    private static final String APPLY_MAKE = "import a;\nprint(a.apply(a.make()));";

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();

    @Test
    void aFunctionWhoseParameterTypeChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", "export fn f(x: i32) -> i32 { return x; }")),
                List.of(source("a", "export fn f(x: f32) -> i32 { return 1; }")),
                source("b", "import a;\nprint(a.f(2));"));

        assertThat(refusal.definitionName()).isEqualTo("a.f");
        assertThat(refusal)
                .hasMessage("'a.f' changed from 'fn a.f(i32) -> i32' to 'fn a.f(f32) -> i32' since the module was "
                        + "compiled");
    }

    static Stream<Arguments> changedDamageLayouts() {
        return Stream.of(
                Arguments.of(
                        "two i32 fields swapped",
                        "export struct Damage { bonus: i32 = 1, amount: i32 }",
                        "'field amount: i32' became 'field bonus: i32 = 1'"),
                Arguments.of(
                        "a field retyped",
                        "export struct Damage { amount: f32, bonus: i32 = 1 }",
                        "'field amount: i32' became 'field amount: f32'"),
                Arguments.of(
                        "a default changed",
                        "export struct Damage { amount: i32, bonus: i32 = 2 }",
                        "'field bonus: i32 = 1' became 'field bonus: i32 = 2'"),
                Arguments.of(
                        "a default added",
                        "export struct Damage { amount: i32 = 0, bonus: i32 = 1 }",
                        "'field amount: i32' became 'field amount: i32 = 0'"),
                Arguments.of(
                        "a field added",
                        "export struct Damage { amount: i32, bonus: i32 = 1, extra: i32 = 0 }",
                        "it gained 'field extra: i32 = 0'"),
                Arguments.of(
                        "a field removed", "export struct Damage { amount: i32 }", "it lost 'field bonus: i32 = 1'"),
                Arguments.of(
                        "a field renamed",
                        "export struct Damage { amount: i32, extra: i32 = 1 }",
                        "'field bonus: i32 = 1' became 'field extra: i32 = 1'"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("changedDamageLayouts")
    void aLayoutChangeOfATypeTheImporterNeverNamesIsRefused(String change, String changedType, String difference) {
        var changed = DAMAGE.replace("export struct Damage { amount: i32, bonus: i32 = 1 }", changedType)
                .replace("d.amount * 10 + d.bonus", "1");
        var changedSource = changedType.contains("amount: f32")
                ? changed.replace("Damage { amount: 3 }", "Damage { amount: 3.0 }")
                : changed;

        var refusal =
                refusal(List.of(source("a", DAMAGE)), List.of(source("a", changedSource)), source("b", APPLY_MAKE));

        assertThat(refusal.definitionName()).as(change).isEqualTo("a.Damage");
        assertThat(refusal).hasMessage("type 'a.Damage' changed since the module was compiled: " + difference);
    }

    static Stream<Arguments> changedOutcomes() {
        return Stream.of(
                Arguments.of("export enum Outcome { Hit(i32), Miss, Crit(i32) }", "it gained 'variant Crit(i32)'"),
                Arguments.of("export enum Outcome { Miss, Hit(i32) }", "'variant Hit(i32)' became 'variant Miss'"),
                Arguments.of("export enum Outcome { Hit(f32), Miss }", "'variant Hit(i32)' became 'variant Hit(f32)'"),
                Arguments.of(
                        "export enum Outcome { Hit { amount: i32 }, Miss }",
                        "'variant Hit(i32)' became 'variant Hit { amount: i32 }'"));
    }

    /// An enum reached only through `Result`, the result of one function and a parameter of another.
    @ParameterizedTest(name = "{0}")
    @MethodSource("changedOutcomes")
    void aVariantChangeOfAnEnumReachedThroughAResultIsRefused(String changedEnum, String difference) {
        var outcome = """
                export enum Outcome { Hit(i32), Miss }
                export fn roll() -> Result<Outcome, string> { return Err("none"); }
                export fn score(r: Result<Outcome, string>) -> i32 { return 1; }
                """;
        var changed = outcome.replace("export enum Outcome { Hit(i32), Miss }", changedEnum);

        var refusal = refusal(
                List.of(source("a", outcome)),
                List.of(source("a", changed)),
                source("b", "import a;\nprint(a.score(a.roll()));"));

        assertThat(refusal.definitionName()).isEqualTo("a.Outcome");
        assertThat(refusal).hasMessage("type 'a.Outcome' changed since the module was compiled: " + difference);
    }

    static Stream<Arguments> containersOfInner() {
        return Stream.of(
                Arguments.of("Option<Inner>", "Some(Inner { v: 1 })"),
                Arguments.of("Result<i32, Inner>", "Err(Inner { v: 1 })"),
                Arguments.of("List<Inner>", "[Inner { v: 1 }]"),
                Arguments.of("Array<Inner>", "[Inner { v: 1 }]"),
                Arguments.of("Map<string, Inner>", "[\"k\": Inner { v: 1 }]"),
                Arguments.of("fn(Inner) -> i32", "fn(i: Inner) => i.v"),
                Arguments.of("fn() -> Option<List<Inner>>", "fn() => None"),
                Arguments.of("Outer", "Outer { inner: Inner { v: 1 } }"),
                Arguments.of("List<Option<Outer>>", "[None]"));
    }

    /// A type reached at any depth, inside each container and through another type's field.
    @ParameterizedTest(name = "{0}")
    @MethodSource("containersOfInner")
    void aLayoutChangeOfATypeNestedInAnotherTypeIsRefused(String container, String value) {
        var exporter = """
                export struct Inner { v: i32 }
                export struct Outer { inner: Inner }
                export fn make() -> %s { return %s; }
                export fn pass(x: %s) -> %s { return x; }
                """.formatted(container, value, container, container);
        var changed = exporter.replace("export struct Inner { v: i32 }", "export struct Inner { v: i32, w: i32 = 0 }");

        var refusal = refusal(
                List.of(source("a", exporter)),
                List.of(source("a", changed)),
                source("b", "import a;\nlet kept = a.pass(a.make());\nprint(1);"));

        assertThat(refusal.definitionName()).isEqualTo("a.Inner");
        assertThat(refusal).hasMessageContaining("it gained 'field w: i32 = 0'");
    }

    /// `b` imports only `a`, whose function returns a type of `c`: a change of `c`'s type is refused, though
    /// `b` neither imports nor names `c`.
    @Test
    void aTypeOfAModuleReachedOnlyThroughAnotherModuleIsChecked() {
        var c = source("c", "export struct Inner { v: i32 }");
        var changedC = source("c", "export struct Inner { w: i32 }");
        var a = source("a", """
                import c;
                export fn make() -> List<c.Inner> { return []; }
                export fn count(items: List<c.Inner>) -> i32 { return items.length; }
                """);

        var refusal = refusal(List.of(c, a), List.of(changedC, a), source("b", "import a;\nprint(a.count(a.make()));"));

        assertThat(refusal.definitionName()).isEqualTo("c.Inner");
        assertThat(refusal).hasMessageContaining("'field v: i32' became 'field w: i32'");
    }

    @Test
    void aMethodAddedOrAnotherChangedLeavesTheImporterInstallable() {
        var original = source("a", """
                export struct Damage {
                    amount: i32
                    fn scaled(self, factor: i32) -> i32 { return self.amount * factor; }
                    fn other(self) -> i32 { return 0; }
                }
                export fn make() -> Damage { return Damage { amount: 3 }; }
                """);
        var changed = source("a", """
                export struct Damage {
                    amount: i32
                    fn added(self) -> string { return "new"; }
                    fn scaled(self, factor: i32) -> i32 { return self.amount * factor + 1; }
                    fn other(self, extra: f32) -> f32 { return extra; }
                }
                export fn make() -> Damage { return Damage { amount: 3 }; }
                """);
        var importer = source("b", "import a;\nlet damage: a.Damage = a.make();\nprint(damage.scaled(2));");
        var compiled = engine.compileAll(
                List.of(original, importer), engine.newVm(printed::add).definitions());
        var other = engine.newVm(printed::add);
        other.load(changed);

        other.install(compiled.getLast());

        assertThat(printed).containsExactly("7");
        VmInvariants.check(other);
    }

    @Test
    void aCalledMethodWhoseSignatureChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", """
                        export struct Damage {
                            amount: i32
                            fn scaled(self, factor: i32) -> i32 { return self.amount * factor; }
                        }
                        export fn make() -> Damage { return Damage { amount: 3 }; }
                        """)),
                List.of(source("a", """
                        export struct Damage {
                            amount: i32
                            fn scaled(self, factor: f32) -> i32 { return self.amount; }
                        }
                        export fn make() -> Damage { return Damage { amount: 3 }; }
                        """)),
                source("b", "import a;\nprint(a.make().scaled(2));"));

        assertThat(refusal.definitionName()).isEqualTo("a.Damage.scaled");
        assertThat(refusal).hasMessageContaining("'fn a.Damage.scaled(a.Damage, f32) -> i32'");
    }

    @Test
    void aCalledOperatorWhoseSignatureChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", """
                        export struct Money {
                            cents: i32
                            operator +(self, other: Money) -> Money { return Money { cents: other.cents }; }
                        }
                        """)),
                List.of(source("a", """
                        export struct Money {
                            cents: i32
                            operator +(self, other: i32) -> Money { return Money { cents: self.cents + other }; }
                        }
                        """)),
                source("b", "import a;\nlet m = a.Money { cents: 1 };\nprint((m + m).cents);"));

        assertThat(refusal.definitionName()).isEqualTo("a.Money.operator +");
    }

    @Test
    void aMethodTheImporterCallsThatIsGoneIsRefused() {
        var refusal = refusal(
                List.of(source("a", """
                        export struct Damage {
                            amount: i32
                            fn scaled(self) -> i32 { return self.amount; }
                        }
                        """)),
                List.of(source("a", "export struct Damage { amount: i32 }")),
                source("b", "import a;\nprint(a.Damage { amount: 2 }.scaled());"));

        assertThat(refusal.definitionName()).isEqualTo("a.Damage.scaled");
        assertThat(refusal).hasMessage("'a.Damage.scaled' is no longer exported by module 'a'");
    }

    @Test
    void anExportThatIsGoneOrPrivateIsRefused() {
        var refusal = refusal(
                List.of(source("a", "export fn f() -> i32 { return 1; }")),
                List.of(source("a", "fn f() -> i32 { return 1; }\nexport fn g() -> i32 { return 1; }")),
                source("b", "import a;\nprint(a.f());"));

        assertThat(refusal.definitionName()).isEqualTo("a.f");
        assertThat(refusal).hasMessage("'a.f' is no longer exported by module 'a'");
    }

    static Stream<Arguments> changedExports() {
        return Stream.of(
                Arguments.of("export var score = 0;", "export var score = 0.0;", "print(a.score);", "a.score"),
                Arguments.of("export let score = 0;", "export var score = 0;", "print(a.score);", "a.score"),
                Arguments.of(
                        "export var items = [1];", "export var items = [1.0];", "print(a.items.length);", "a.items"),
                Arguments.of("export const limit = 10;", "export const limit = 11;", "print(a.limit);", "a.limit"),
                Arguments.of(
                        "export const label = \"x\";", "export const label = \"y\";", "print(a.label);", "a.label"),
                Arguments.of(
                        "export const pick: fn(i32) -> i32 = fn(x) => x;",
                        "export const pick: fn(i32) -> i32 = fn(x) => x + 1;",
                        "print(a.pick(2));",
                        "a.pick"),
                Arguments.of("""
                        export fn double(x: i32) -> i32 { return x * 2; }
                        export fn triple(x: i32) -> i32 { return x * 3; }
                        export const pick: fn(i32) -> i32 = double;
                        """, """
                        export fn double(x: i32) -> i32 { return x * 2; }
                        export fn triple(x: i32) -> i32 { return x * 3; }
                        export const pick: fn(i32) -> i32 = triple;
                        """, "print(a.pick(2));", "a.pick"),
                Arguments.of("""
                        export struct Rule { name: string, apply: fn(i32) -> i32 }
                        export const rule = Rule { name: "r", apply: fn(x) => x };
                        """, """
                        export struct Rule { name: string, apply: fn(i32) -> i32 }
                        export const rule = Rule { name: "r", apply: fn(y) => y };
                        """, "print(a.rule.apply(2));", "a.rule"),
                Arguments.of(
                        "export struct Hit { amount: i32 = 1 }",
                        "export struct Hit { amount: i32 = 2 }",
                        "print(a.Hit {}.amount);",
                        "a.Hit"),
                Arguments.of(
                        "export fn f(x: i32) -> i32 { return x; }",
                        "export fn f(x: i32) -> f32 { return 1.0; }",
                        "let g = a.f;\nprint(g(1));",
                        "a.f"));
    }

    /// Each kind of export, used by name: its type, its value for a constant (a function in it by identity),
    /// its layout for a type, its signature for a function taken as a value.
    @ParameterizedTest(name = "{3}: {0} -> {1}")
    @MethodSource("changedExports")
    void aChangedExportOfEachKindIsRefused(String exported, String changed, String use, String name) {
        var refusal = refusal(
                List.of(source("a", exported)), List.of(source("a", changed)), source("b", "import a;\n" + use));

        assertThat(refusal.definitionName()).isEqualTo(name);
    }

    /// A constant of `a` holding a function of `c`, which `b` links without importing `c` (plan amendment 66).
    @Test
    void aFunctionAConstantOfAnotherModuleNamesIsCheckedInItsModule() {
        var c = source("c", "export fn f(x: i32) -> i32 { return x + 1; }\nexport fn g(x: i32) -> i32 { return x; }");
        var a = source("a", "import c;\nexport const k: fn(i32) -> i32 = c.f;");
        var changedA = source("a", "import c;\nexport const k: fn(i32) -> i32 = c.g;");
        var importer = source("b", "import a;\nprint(a.k(2));");

        var refusal = refusal(List.of(c, a), List.of(c, changedA), importer);
        var compiled = engine.compileAll(
                List.of(c, a, importer), engine.newVm(printed::add).definitions());
        var withoutC = catchThrowable(() -> engine.newVm(printed::add).install(compiled.getLast()));

        assertThat(refusal.definitionName()).isEqualTo("a.k");
        assertThat(compiled.getLast().compilationResult().linkedModules()).containsExactly("a", "c");
        assertThat(withoutC).isExactlyInstanceOf(DefinitionsChangedException.class);
        assertThat(((DefinitionsChangedException) withoutC).definitionName()).isEqualTo("a");
    }

    @Test
    void anImporterIsRefusedWhereItsModuleIsNotInstalled() {
        var combat = source("combat", "export fn hit(damage: i32) -> i32 { return damage * 2; }");
        var compiled = engine.compileAll(
                List.of(combat, source("game", "import combat;\nprint(combat.hit(3));")),
                engine.newVm(printed::add).definitions());

        var missing = catchThrowable(() -> engine.newVm(printed::add).install(compiled.getLast()));

        assertThat(missing).isExactlyInstanceOf(DefinitionsChangedException.class);
        assertThat(((DefinitionsChangedException) missing).definitionName()).isEqualTo("combat");
        assertThat(missing).hasMessage("module 'combat' is not installed");
        assertThat(printed).isEmpty();
    }

    /// The same module loaded from the same source in another VM is another installation with the same
    /// interface: the importer compiled against the first installs there too, and calls the second.
    @Test
    void anImporterInstallsInAnotherVmWithTheSameInterfaces() {
        var combat = source("combat", """
                export struct Hit { damage: i32, label: string = "hit" }
                export enum Outcome { Struck(Hit), Missed }
                export var hits = 0;
                export const limit = 10;
                export fn strike(h: Hit) -> Outcome {
                    hits += 1;
                    return if h.damage > limit { Outcome.Missed } else { Outcome.Struck(h) };
                }
                """);
        var first = engine.newVm(printed::add);
        first.load(combat);
        var game = engine.compile(source("game", """
                import combat;
                match combat.strike(combat.Hit { damage: 3 }) {
                    combat.Outcome.Struck(h) => print("${h.label} ${h.damage} ${combat.hits}"),
                    combat.Outcome.Missed => print("missed"),
                }
                """), first.definitions());
        var second = engine.newVm(printed::add);
        second.load(combat);

        second.install(game);
        first.install(game);

        assertThat(printed).containsExactly("hit 3 1", "hit 3 1");
        VmInvariants.check(second);
    }

    /// Where an export is declared is recorded for an editor (milestone 9 design 6.2) but is no part of the
    /// interface: an importer compiled against a module installs where the module's declarations moved, and an
    /// analysis finds each one where it now is.
    @Test
    void anImporterInstallsWhereTheExportedDeclarationsMoved() {
        var combat = source("combat", """
                export struct Hit { damage: i32 }
                export const limit = 10;
                export var hits = 0;
                export fn strike(h: Hit) -> i32 { hits += 1; return h.damage + limit; }
                """);
        var moved = source("combat", """
                // the same declarations, moved

                export fn strike(h: Hit) -> i32 { hits += 1; return h.damage + limit; }

                export var hits = 0;
                export const limit = 10;
                export struct Hit {
                    damage: i32,
                }
                """);
        var original = engine.newVm(printed::add);
        original.load(combat);
        var game = source("game", "import combat;\nprint(combat.strike(combat.Hit { damage: 3 }) + combat.hits);");
        var compiled = engine.compile(game, original.definitions());
        var other = engine.newVm(printed::add);
        other.load(moved);

        other.install(compiled);

        assertThat(printed).containsExactly("14");
        var strike = engine.analyze(game, other.definitions()).symbolAt(2, 14).orElseThrow();
        assertThat(strike.definition().orElseThrow())
                .isEqualTo(new SourceLocation(
                        "combat.script",
                        3,
                        11,
                        moved.text().indexOf("strike("),
                        moved.text().indexOf("strike(") + "strike".length()));
        var damage = engine.analyze(game, other.definitions()).symbolAt(2, 35).orElseThrow();
        assertThat(damage.definition().orElseThrow().line()).isEqualTo(8);
        VmInvariants.check(other);
    }

    @Test
    void aPublishedFunctionWhoseSignatureChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", "export global fn spawnWave(n: i32) -> i32 { return n; }")),
                List.of(source("a", "export global fn spawnWave(n: f32) -> i32 { return 1; }")),
                source("b", "import a;\nprint(spawnWave(2));"));

        assertThat(refusal.definitionName()).isEqualTo("spawnWave");
        assertThat(refusal)
                .hasMessage("'spawnWave' changed from 'fn spawnWave(i32) -> i32' to 'fn spawnWave(f32) -> i32' since "
                        + "the module was compiled");
    }

    @Test
    void aPublishedFunctionWhoseReachedLayoutChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", """
                        export struct Damage { amount: i32 }
                        export global fn hit() -> Damage { return Damage { amount: 3 }; }
                        """)), List.of(source("a", """
                        export struct Damage { amount: f32 }
                        export global fn hit() -> Damage { return Damage { amount: 3.0 }; }
                        """)), source("b", "import a;\nprint(hit().amount);"));

        assertThat(refusal.definitionName()).isEqualTo("a.Damage");
        assertThat(refusal).hasMessageContaining("'field amount: i32' became 'field amount: f32'");
    }

    @Test
    void aPublishedVariableWhoseTypeChangedIsRefused() {
        var refusal = refusal(
                List.of(source("a", "export global var waveNumber = 1;")),
                List.of(source("a", "export global var waveNumber = 1.5;")),
                source("b", "import a;\nprint(waveNumber);"));

        assertThat(refusal.definitionName()).isEqualTo("waveNumber");
    }

    @Test
    void aPathPublishedByAnotherModuleThanWhenCompiledIsRefused() {
        var compiled = engine.compileAll(
                List.of(source("a", "export global var waveNumber = 1;"), source("b", "import a;\nprint(waveNumber);")),
                engine.newVm(printed::add).definitions());
        var other = engine.newVm(printed::add);
        other.loadAll(
                List.of(source("a", "export fn unrelated() { }"), source("c", "export global var waveNumber = 1;")));

        var thrown = catchThrowable(() -> other.install(compiled.getLast()));

        assertThat(thrown)
                .isExactlyInstanceOf(DefinitionsChangedException.class)
                .hasMessage(
                        "'waveNumber' is published by module 'c', not by module 'a' as when the module was compiled");
        VmInvariants.check(other);
    }

    @Test
    void aPathNoLongerPublishedIsRefused() {
        var compiled = engine.compileAll(
                List.of(source("a", "export global fn spawnWave() { }"), source("b", "import a;\nspawnWave();")),
                engine.newVm(printed::add).definitions());
        var other = engine.newVm(printed::add);
        other.load(source("a", "export fn spawnWave() { }"));

        var thrown = catchThrowable(() -> other.install(compiled.getLast()));

        assertThat(thrown)
                .isExactlyInstanceOf(DefinitionsChangedException.class)
                .hasMessage("'spawnWave' is no longer published in the global scope by a module");
        VmInvariants.check(other);
    }

    /// Returns the refusal to install `importer`, compiled with `modules` in one batch, in a VM where
    /// `changedModules` are loaded; and checks that it installs where `modules` are loaded again.
    private DefinitionsChangedException refusal(List<Source> modules, List<Source> changedModules, Source importer) {
        var batch = new ArrayList<>(modules);
        batch.add(importer);
        var compiled = engine.compileAll(batch, engine.newVm(printed::add).definitions());
        assertThat(compiled.getLast().moduleName()).isEqualTo(importer.name().replace(".script", ""));
        var changed = engine.newVm(printed::add);
        changed.loadAll(changedModules);

        var thrown = catchThrowable(() -> changed.install(compiled.getLast()));

        assertThat(thrown).isExactlyInstanceOf(DefinitionsChangedException.class);
        VmInvariants.check(changed);
        var same = engine.newVm(printed::add);
        same.loadAll(modules);
        same.install(compiled.getLast());
        VmInvariants.check(same);
        return (DefinitionsChangedException) thrown;
    }

    private static Source source(String moduleName, String text) {
        return Source.of(moduleName + ".script", text);
    }
}
