package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.NullUnmarked;

/// A Java enum, whose constants scripts read as static fields. It is outside the package's null-marked scope, so its
/// methods' results are nullable, but its constants, like every enum constant, are not (milestone 3 design 5.1).
@NullUnmarked
public enum Direction {
    NORTH(0),
    EAST(90),
    SOUTH(180),
    WEST(270);

    private final int degrees;

    Direction(int degrees) {
        this.degrees = degrees;
    }

    /// Returns the direction's angle, clockwise from north, in degrees.
    public int degrees() {
        return degrees;
    }

    /// Returns the opposite direction.
    public Direction opposite() {
        return switch (this) {
            case NORTH -> SOUTH;
            case EAST -> WEST;
            case SOUTH -> NORTH;
            case WEST -> EAST;
        };
    }
}
