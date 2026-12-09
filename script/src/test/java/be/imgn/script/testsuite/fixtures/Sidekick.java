package be.imgn.script.testsuite.fixtures;

/// A subclass of [Entity] that scripts cannot access: it is not public, so a script class loader cannot name it,
/// and a script sees the result of [Entity#sidekick()] as an `Entity`.
final class Sidekick extends Entity {

    Sidekick(String name) {
        super(name);
    }

    @Override
    public String tag() {
        return "sidekick";
    }
}
