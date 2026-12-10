package be.imgn.script.testsuite.fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/// Checks the fixture classes themselves, so that a script test failing on a fixture points at the script.
///
/// It is also what makes Surefire open this package to the script class loaders of the suite (milestone 3 plan,
/// amendment 44): running `ScriptSuiteTest` alone needs this test too, as in
/// `./mvnw test -Dtest='ScriptSuiteTest,FixtureClassesTest'`.
class FixtureClassesTest {

    @Test
    void aCounterCounts() {
        var counter = Counter.startingAt(2);

        counter.increment();
        counter.add(3);

        assertThat(counter.get()).isEqualTo(6);
        assertThat(counter.value).isEqualTo(6);
    }

    @Test
    void aCounterStartsAtMostAtItsLimit() {
        assertThat(Counter.startingAt(Counter.LIMIT).get()).isEqualTo(Counter.LIMIT);
        assertThatThrownBy(() -> Counter.startingAt(Counter.LIMIT + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a counter starts at most at 1000: 1001");
    }

    @Test
    void heroesAndVillainsShareOnlyAnUndeclaredSuperclass() {
        var hero = new Hero("Aria");
        var villain = new Villain("Morg");

        assertThat(hero).isInstanceOf(Entity.class).isInstanceOf(Named.class);
        assertThat(villain).isNotInstanceOf(Entity.class).isInstanceOf(Named.class);
        assertThat(Villain.class.getSuperclass()).isEqualTo(BaseObject.class);
        assertThat(Entity.class.getSuperclass()).isEqualTo(BaseObject.class);
        assertThat(hero.name()).isEqualTo("Aria");
        assertThat(villain.name()).isEqualTo("Morg");
        assertThat(new Entity("rock").tag()).isEqualTo("entity");
        assertThat(hero.tag()).isEqualTo("hero");
        assertThat(villain.tag()).isEqualTo("villain");
        assertThat(hero.kind()).isEqualTo("base object");
    }

    @Test
    void javaNumbersShowWhatJavaReceived() {
        var numbers = new JavaNumbers();
        numbers.total = JavaNumbers.sum(Integer.MAX_VALUE, 1);
        numbers.small = JavaNumbers.echoShort((short) -3);

        assertThat(numbers.fields()).isEqualTo("2147483648 0.0 -3 0 65 0.0");
        assertThat(numbers.totalPlus(-1)).isEqualTo(Integer.MAX_VALUE);
        assertThat(JavaNumbers.showChar('B')).isEqualTo("char 66");
        assertThat(JavaNumbers.showDouble(JavaNumbers.quotient(1, 4))).isEqualTo("double 0.25");
    }

    @Test
    void aProbeRecordsWhatItReceivedInOrder() {
        var probe = new Probe();
        assertThat(probe.received()).isEmpty();

        probe.receive("a");
        probe.receive("b");

        assertThat(probe.received()).isEqualTo("a, b");
    }

    @Test
    void aCounterChainsItsAdditions() {
        var counter = new Counter(1).plus(2).plus(3);

        assertThat(counter.get()).isEqualTo(6);
        assertThat(counter.asLong()).isEqualTo(6L);
    }

    @Test
    void anEntityLosesHealthAndHasAnInaccessibleSidekick() {
        var entity = Entity.named("rock");

        entity.hit(3);

        assertThat(entity.health).isEqualTo(7);
        assertThat(entity.asBase()).isSameAs(entity);
        assertThat(entity.sidekick().name()).isEqualTo("rock's sidekick");
        assertThat(entity.sidekick().getClass()).isPackagePrivate();
        assertThat(Entity.kindOf(entity)).isEqualTo("base object");
        assertThat(Entity.tagOf(entity)).isEqualTo("entity");
        assertThat(new Villain("Morg").lair()).hasToString("Morg's lair");
    }

    @Test
    void aProbeRecordsPairsAndAnyObject() {
        var probe = new Probe();

        probe.receiveBoth("a", "b");
        probe.receiveAny(Direction.NORTH);

        assertThat(probe.received()).isEqualTo("a+b, NORTH");
    }

    @Test
    void failingThrowsAndCallsBack() {
        var calls = new StringBuilder();
        var failing = new Failing(
                (module, function) -> calls.append(module).append('.').append(function));

        failing.callBack("main", "run");

        assertThat(calls).hasToString("main.run");
        assertThatThrownBy(() -> new Failing("no")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(failing::failUnchecked).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(failing::failChecked).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> failing.failDeep(5))
                .isInstanceOf(Failing.StacklessException.class)
                .satisfies(exception -> assertThat(exception.getStackTrace()).isEmpty());
        assertThatThrownBy(() -> new Failing().callBack("main", "run")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void directionsTurn() {
        assertThat(Direction.NORTH.opposite()).isEqualTo(Direction.SOUTH);
        assertThat(Direction.WEST.opposite()).isEqualTo(Direction.EAST);
        assertThat(Direction.EAST.degrees()).isEqualTo(90);
    }

    @Test
    void nullnessHoldsNullsWhereItSays() {
        var nullness = Nullness.holding("Aria");

        assertThat(nullness.held().name()).isEqualTo("Aria");
        assertThat(nullness.companion).isNull();
        assertThat(nullness.leader.name()).isEqualTo("Leader");
        assertThat(Nullness.broken().leader).isNull();
        assertThat(nullness.maybeHero(false)).isNull();
        assertThat(nullness.maybeName(true)).isEqualTo("Maybe");
        assertThat(nullness.describe(null)).isEqualTo("nobody");
        assertThat(nullness.brokenHero()).isNull();
        assertThat(new Unannotated("x").describe(null)).isEqualTo("nobody");
        assertThat(new Unannotated("x").hero().name()).isEqualTo("x");
    }

    @Test
    void overloadsSayWhichOverloadRan() {
        var overloads = new Overloads();
        var hero = new Hero("Aria");

        assertThat(new Overloads((Named) hero).made()).isEqualTo("Overloads(Named)");
        assertThat(overloads.pick(hero)).isEqualTo("pick(Hero)");
        assertThat(overloads.pair(hero, (Entity) hero)).isEqualTo("pair(Hero, Entity)");
        assertThat(overloads.either((String) null)).isEqualTo("either(String?)");
        assertThat(Overloads.of(1)).isEqualTo("of(int)");
    }

    @Test
    void escapesHandBackWhatScriptsCannotUse() throws ClassNotFoundException {
        var escapes = new Escapes<Hero>();

        escapes.add(new Hero("Aria"));
        escapes.set(Escapes.healthKey(), 3);

        assertThat(escapes.last()).isSameAs(escapes.item);
        assertThat(escapes.lastValue()).isEqualTo("3");
        assertThat(Escapes.count(escapes.heroArray())).isEqualTo(2);
        assertThat(Escapes.size(escapes.heroes())).isEqualTo(1);
        assertThat(escapes.type()).isEqualTo(Escapes.class);
        assertThat(Escapes.load("java.lang.String")).isEqualTo(String.class);
        assertThat(escapes.hatch()).isEqualTo("hatch");
        assertThat(escapes.route()).isEqualTo("route");
        assertThat(escapes.subclassInstance().hidden()).isEqualTo("hidden by the subclass");
    }

    @Test
    void questsThrowTheExceptionsScriptsMap() {
        var quests = new Quests(2);

        assertThat(quests.level()).isEqualTo(2);
        assertThat(quests.find("dragon")).isEqualTo("the dragon's lair");
        assertThatThrownBy(() -> quests.find("goblin"))
                .isInstanceOf(NotFoundException.class)
                .isInstanceOf(GameException.class)
                .hasMessage("no quest named goblin");
        assertThatThrownBy(() -> quests.find("king")).isInstanceOf(RuleException.class);
        assertThat(((GameException) new NotFoundException("x")).code()).isEqualTo(404);
        assertThat(new RuleException("y").reason()).isEqualTo("y");
        assertThatThrownBy(() -> new Quests(0)).isInstanceOf(RuleException.class);
        assertThat(Quests.parse("12")).isEqualTo(12);
        assertThatThrownBy(() -> Quests.parse("x")).isInstanceOf(BadInputException.class);
        assertThatThrownBy(() -> Quests.parse("")).isInstanceOf(QuietException.class);
        assertThat(new QuietException().getMessage()).isNull();
        assertThatThrownBy(() -> quests.launch(101)).isInstanceOf(IllegalStateException.class);
        quests.launch(1);
        quests.launch(2);
        assertThat(quests.launched()).isEqualTo("1, 2");
        assertThat(quests.pick(1)).isEqualTo("quest 1");
        assertThatThrownBy(() -> quests.pick("")).isInstanceOf(BadInputException.class);
    }

    @Test
    void sealedFixturesPermitTheirSubclasses() {
        assertThat(Shape.class.getPermittedSubclasses())
                .containsExactlyInAnyOrder(Circle.class, Square.class, Triangle.class);
        assertThat(Token.class.getPermittedSubclasses()).containsExactly(Coin.class);
        assertThat(Marker.class.getPermittedSubclasses()).containsExactlyInAnyOrder(Flag.class, Pin.class);
        assertThat(new Circle(1).size() + new Square(2).size() + new Triangle(3).size())
                .isEqualTo(6);
        assertThat(new Coin(5))
                .isInstanceOf(Token.class)
                .extracting(Token::value)
                .isEqualTo(5);
        assertThat(new Token(1).getClass()).isEqualTo(Token.class);
        assertThat(new Flag("start").label()).isEqualTo("start");
        assertThat(new Pin(1, 2)).isInstanceOf(Marker.class).isEqualTo(new Pin(1, 2));
    }

    @Test
    void aStrictRecordRejectsNegativeValues() {
        assertThat(new Strict(0).value()).isZero();
        assertThatThrownBy(() -> new Strict(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("negative value: -1");
    }

    @Test
    void aPlacementMayHaveNoOwnerAndNoTarget() {
        var placement = new Placement("tower", new Position(1, 2, 3), null, null);

        assertThat(placement.at()).isEqualTo(new Position(1, 2, 3));
        assertThat(placement.owner()).isNull();
        assertThat(placement.target()).isNull();
    }
}
