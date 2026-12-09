package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.NullUnmarked;

/// A class without nullness annotations (milestone 3 design 5.1): outside the package's null-marked scope, so every
/// reference type of its members is nullable, unless a declaration makes it null-marked.
@NullUnmarked
public final class Unannotated {

    private final String label;

    /// Creates an object labelled `label`.
    public Unannotated(String label) {
        this.label = label;
    }

    /// Returns the label.
    public String label() {
        return label;
    }

    /// Returns a hero named after the label.
    public Hero hero() {
        return new Hero(label);
    }

    /// Returns the name of `hero`, or `nobody` if it is `null`.
    public String describe(Hero hero) {
        return hero == null ? "nobody" : hero.name();
    }
}
