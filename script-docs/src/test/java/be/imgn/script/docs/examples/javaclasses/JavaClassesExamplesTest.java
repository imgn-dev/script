package be.imgn.script.docs.examples.javaclasses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.HostColumn;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import org.junit.jupiter.api.Test;

class JavaClassesExamplesTest {

    @Test
    void scriptsChangeTheObjectsTheGameHolds() {
        var world = new World();
        var vm = Bestiary.declare().newVm(_ -> {});
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), world);

        vm.load(Source.of("hunt.script", """
                let wolf = world.spawn(new Monster("wolf", 20));
                wolf.hit(new Dragon("Zmiy").breath() / 4);
                world.setHeroStats(Stats { hp: 1, mana: 2 });
                world.moveHero(vec3(1.0, 2.0, 3.0));
                """));

        assertThat(world.monster(0).health()).isEqualTo(10);
        assertThat(world.heroStats()).isEqualTo(new Stats(1, 2));
        assertThat(world.heroPosition()).isEqualTo(new Position(1.0f, 2.0f, 3.0f));
    }

    @Test
    void aJavaExceptionTraps() {
        var vm = Bestiary.declare().newVm(_ -> {});
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), new World());

        assertThatThrownBy(() -> vm.load(Source.of("empty.script", "world.monster(0);")))
                .isInstanceOfSatisfying(ScriptTrap.class, trap -> {
                    assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
                    assertThat(trap.getCause()).isInstanceOf(IndexOutOfBoundsException.class);
                });
    }

    @Test
    void aNullWhereTheDeclarationSaysNonNullTraps() {
        var engine = Engine.builder()
                .declareClass(Entity.class)
                .declareClass(Monster.class, monster -> monster.nonNull("leader"))
                .build();
        var vm = engine.newVm(_ -> {});

        assertThatThrownBy(() -> vm.load(Source.of("lone.script", "new Monster(\"wolf\", 20).leader();")))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_RETURNED_NULL));
    }

    @Test
    void scriptsBurnTheTorchesInTheGamesArrays() {
        var vm = Bestiary.declare().newVm(_ -> {});
        var keeper = new TorchKeeper(vm);
        vm.load(Source.of("torches.script", """
                export fn burn(dt: f32) {
                    for var torch in torches {
                        torch.fuel = math.max(torch.fuel - dt, 0.0);
                        if torch.fuel == 0.0 {
                            torch.lit = false;
                        }
                    }
                }
                """));

        vm.call("torches", "burn", 2.0f);

        assertThat(vm.hostArray("torches").columns())
                .containsExactly(new HostColumn("fuel", float[].class), new HostColumn("lit", boolean[].class));
        assertThat(keeper.fuel(0)).isEqualTo(3.0f);
        assertThat(new boolean[] {keeper.lit(0), keeper.lit(1), keeper.lit(2)}).containsExactly(true, false, false);
        assertThat(keeper.fuel(3)).isEqualTo(9.0f);
        assertThat(keeper.lit(3)).isTrue();
    }
}
