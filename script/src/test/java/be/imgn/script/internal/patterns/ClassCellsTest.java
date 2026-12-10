package be.imgn.script.internal.patterns;

import static be.imgn.script.internal.patterns.CellFixtures.BOAT;
import static be.imgn.script.internal.patterns.CellFixtures.CAR;
import static be.imgn.script.internal.patterns.CellFixtures.CIRCLE;
import static be.imgn.script.internal.patterns.CellFixtures.COIN;
import static be.imgn.script.internal.patterns.CellFixtures.ENTITY;
import static be.imgn.script.internal.patterns.CellFixtures.FLAG;
import static be.imgn.script.internal.patterns.CellFixtures.HERO;
import static be.imgn.script.internal.patterns.CellFixtures.MARKER;
import static be.imgn.script.internal.patterns.CellFixtures.MONSTER;
import static be.imgn.script.internal.patterns.CellFixtures.NAMED;
import static be.imgn.script.internal.patterns.CellFixtures.RAFT;
import static be.imgn.script.internal.patterns.CellFixtures.SHAPE;
import static be.imgn.script.internal.patterns.CellFixtures.SQUARE;
import static be.imgn.script.internal.patterns.CellFixtures.TOKEN;
import static be.imgn.script.internal.patterns.CellFixtures.TRIANGLE;
import static be.imgn.script.internal.patterns.CellFixtures.VEHICLE;
import static be.imgn.script.internal.patterns.CellFixtures.YACHT;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.patterns.ClassCells.Relation;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The cells of class columns (milestone 4 design 4.6, steps 1 to 3) and how type patterns relate to them.
class ClassCellsTest {

    private final ClassCells cells = new ClassCells(CellFixtures.everyClass().javaClasses());

    /// The design's worked example: `K` is `Entity` and `Hero`, since `Named` is not below `Entity`; `Hero h`
    /// covers the heroes' cell and is disjoint from the other entities; `Named n` is disjoint from the final `Hero`
    /// and may match the other entities.
    @Test
    void theWorkedExampleHasTwoCells() {
        var column = cells.of(ENTITY, List.of(HERO, NAMED));

        assertThat(column.members()).containsExactly(ENTITY, HERO);
        assertThat(column.cellClasses()).containsExactly(ENTITY, HERO);
        assertThat(column.relation(HERO, HERO)).isEqualTo(Relation.COVERS);
        assertThat(column.relation(HERO, ENTITY)).isEqualTo(Relation.DISJOINT);
        assertThat(column.relation(NAMED, HERO)).isEqualTo(Relation.DISJOINT);
        assertThat(column.relation(NAMED, ENTITY)).isEqualTo(Relation.MAY_MATCH);
        assertThat(column.relation(ENTITY, HERO)).isEqualTo(Relation.COVERS);
        assertThat(column.matchedBy(NAMED)).containsExactly(new Constructor.Cell(ENTITY));
    }

    /// A class implementing the interface a type pattern names is covered by it; a class below a member of `K` is
    /// disjoint from the cells above that member.
    @Test
    void aTypePatternCoversTheCellsOfItsSubtypes() {
        var column = cells.of(ENTITY, List.of(MONSTER));

        assertThat(column.relation(NAMED, MONSTER)).isEqualTo(Relation.COVERS);
        assertThat(column.relation(NAMED, ENTITY)).isEqualTo(Relation.MAY_MATCH);
        assertThat(column.relation(MONSTER, ENTITY)).isEqualTo(Relation.DISJOINT);
        assertThat(column.coveredBy(List.of(NAMED))).isFalse();
        assertThat(column.coveredBy(List.of(NAMED, ENTITY))).isTrue();
    }

    /// The sealed closure adds the permitted subclasses when every one is declared, recursively, and empties the
    /// cells of interfaces and abstract classes so closed. A sealed class that is not abstract keeps its cell.
    @Test
    void sealedHierarchiesAreClosed() {
        assertThat(cells.of(SHAPE, List.of(CIRCLE)).cellClasses()).containsExactly(CIRCLE, SQUARE, TRIANGLE);
        assertThat(cells.of(VEHICLE, List.of(RAFT)).members()).containsExactly(VEHICLE, RAFT, BOAT, CAR, YACHT);
        assertThat(cells.of(VEHICLE, List.of(RAFT)).cellClasses()).containsExactly(RAFT, CAR, YACHT);
        assertThat(cells.of(TOKEN, List.of(COIN)).cellClasses()).containsExactly(TOKEN, COIN);
    }

    /// A permitted subclass that is not declared, such as a record declared as a struct, stops the closure: the
    /// sealed type keeps its cell. An open interface keeps its cell too.
    @Test
    void anUndeclaredPermittedSubclassStopsTheClosure() {
        assertThat(cells.of(MARKER, List.of(FLAG)).cellClasses()).containsExactly(MARKER, FLAG);
        var withoutTriangle =
                new ClassCells(CellFixtures.shapesWithoutTriangle().javaClasses());
        assertThat(withoutTriangle.of(SHAPE, List.of(CIRCLE, SQUARE)).cellClasses())
                .containsExactly(SHAPE, CIRCLE, SQUARE);
        assertThat(cells.of(NAMED, List.of(MONSTER)).cellClasses()).containsExactly(NAMED, MONSTER);
    }
}
