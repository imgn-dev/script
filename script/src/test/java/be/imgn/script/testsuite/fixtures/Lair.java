package be.imgn.script.testsuite.fixtures;

/// The lair of a [Villain]: a class scripts cannot access, without a declared supertype, so its objects are opaque
/// `Object`s to scripts.
final class Lair {

    private final String owner;

    Lair(String owner) {
        this.owner = owner;
    }

    @Override
    public String toString() {
        return owner + "'s lair";
    }
}
