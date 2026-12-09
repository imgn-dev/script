package be.imgn.script.internal.java;

/// Classes the tests load a second time with a [ChildFirstClassLoader], to get two classes of one binary name.
public final class CollisionFixtures {

    private CollisionFixtures() {}

    /// A class declared twice, from two class loaders.
    public static final class Collider {}

    /// A class declared from one class loader, and mentioned by a member of [Holder] from another.
    public static final class Handle {}

    /// A class whose member makes [Handle] a boundary type.
    public static final class Holder {

        public Handle handle() {
            return new Handle();
        }
    }
}
