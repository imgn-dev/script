package be.imgn.script.docs.examples.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class ContentExamplesTest {

    private static final Source UNDEAD = Source.of("monsters/undead.script", script("undead.script"));

    private final List<String> printed = new ArrayList<>();
    private final Vm vm = MonsterTable.engine().newVm(printed::add);
    private final MonsterTable table = new MonsterTable();

    ContentExamplesTest() {
        vm.defineFunction("monsters.spawn", Spawner.class, table::spawn);
        vm.load(UNDEAD);
    }

    @Test
    void theTableHoldsTheValidMonstersAndReportsTheOthersAtTheirDeclarations() {
        table.read(vm, UNDEAD);

        assertThat(table.monsters()).containsOnlyKeys("skeleton");
        assertThat(table.monsters().get("skeleton")).isEqualTo(new MonsterDef("skeleton", 30, 4));
        assertThat(table.problems()).extracting(Diagnostic::render).containsExactly("""
                error[MONSTER01]: 'ghoul' needs some health
                 --> monsters/undead.script:4:14
                  |
                4 | export const GHOUL: MonsterDef = MonsterDef { name: "ghoul", health: 0, damage: 6 };
                  |              ^^^^^
                """);
    }

    @Test
    void otherValuesAreReadInTheFormTheGameAsksFor() {
        int[] spawnRates = vm.value("monsters.undead", "spawnRates", int[].class);
        List<Element> weakTo = vm.values("monsters.undead", "weakTo", Element.class);

        assertThat(spawnRates).containsExactly(5, 2);
        assertThat(weakTo).containsExactly(Element.FIRE);
    }

    @Test
    void aFunctionOfAnotherSignatureIsReportedAtItsDeclaration() {
        var good = Source.of("monsters/rats.script", "export fn dropRate(level: i32) -> i32 { return level * 2; }");
        var bad = Source.of("monsters/bats.script", "export fn dropRate(level: f32) -> i32 { return 1; }");

        var engine = MonsterTable.engine();
        table.check(engine.compile(good, engine.definitions()), good);
        table.check(engine.compile(bad, engine.definitions()), bad);

        assertThat(table.problems()).extracting(Diagnostic::render).containsExactly("""
                error[MONSTER02]: cannot call function 'dropRate' of module 'monsters.bats' through \
                be.imgn.script.docs.examples.content.DropRate: parameter 1 ('level') of type 'f32' must be float, \
                not int
                 --> monsters/bats.script:1:11
                  |
                1 | export fn dropRate(level: f32) -> i32 { return 1; }
                  |           ^^^^^^^^
                """);
    }

    @Test
    void anUnknownMonsterIsReportedAtTheScriptsLine() {
        table.read(vm, UNDEAD);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("crypt.script", """
                fn wave() {
                    monsters.spawn("skeleton");
                    monsters.spawn("skeletn");
                }
                wave();
                """)));

        assertThat(trap.render()).isEqualTo("""
                crypt.script:3:5: no monster named 'skeletn'
                    at wave (crypt.script:3:5)
                    at <module initialiser> (crypt.script:5:1)
                """);
        assertThat(table.spawned()).containsExactly("skeleton");
    }

    private static String script(String name) {
        try (var in = Objects.requireNonNull(ContentExamplesTest.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
