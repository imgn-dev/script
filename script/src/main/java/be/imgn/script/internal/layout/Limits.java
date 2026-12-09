package be.imgn.script.internal.layout;

/// The limits on the size and shape of struct and sum types (milestone 4 design 1.7), and the number of return
/// registers they imply (design 7.4).
public final class Limits {

    /// The most scalars a type may have, its tag included: a binary operator on two values of the type then takes at
    /// most 254 parameter slots, within the JVM's 255.
    public static final int MAX_SCALARS = 127;

    /// The most variants a sum type may have, so that a tag fits in a byte (milestone 5's columns).
    public static final int MAX_VARIANTS = 256;

    /// The deepest nesting of types inside types, which bounds the recursion of the layout code.
    public static final int MAX_NESTING = 32;

    /// The number of return registers of each kind: every scalar of a result but the first, which is the method's JVM
    /// result.
    public static final int REGISTER_COUNT = MAX_SCALARS - 1;

    private Limits() {}
}
