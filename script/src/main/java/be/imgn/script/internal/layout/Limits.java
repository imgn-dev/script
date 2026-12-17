package be.imgn.script.internal.layout;

/// The limits on the size and shape of struct and sum types (milestone 4 design 1.7), the number of return
/// registers they imply (design 7.4), and the deepest nesting of a source's syntax.
public final class Limits {

    /// The most scalars a type may have, its tag included: a binary operator on two values of the type then takes at
    /// most 254 parameter slots, within the JVM's 255.
    public static final int MAX_SCALARS = 127;

    /// The most parameter slots a function may take, the JVM's limit on a method's parameters: a parameter takes
    /// one per scalar of its type.
    public static final int MAX_PARAMETER_SLOTS = 255;

    /// The most parameter slots an exported function may take (plan amendment 105). The host calls it through a
    /// host entry, whose exception handlers take the throwable and the pin stack's depth before the arguments and
    /// whose `finally` handler takes the result too: in the JDK's method handle forms, a function with a result
    /// and 252 slots needs 256. An `i64` result takes two slots, so a function returning one may take one slot
    /// fewer. Importers call it through call sites and may take it as a value, which allow more.
    public static final int MAX_EXPORTED_PARAMETER_SLOTS = 251;

    /// The most parameter slots of a function type (milestone 6 design 1.1; plan amendment 105): a call through a
    /// function value invokes a method handle with the value before the arguments, and an `invokeExact` takes at
    /// most 255 slots, the handle included.
    public static final int MAX_FUNCTION_VALUE_PARAMETER_SLOTS = 253;

    /// The most variants a sum type may have, so that a tag fits in a byte (milestone 5's columns).
    public static final int MAX_VARIANTS = 256;

    /// The deepest nesting of types inside types, which bounds the recursion of the layout code.
    public static final int MAX_NESTING = 32;

    /// The deepest nesting of a source's syntax the parser accepts (`E0105`): expressions, blocks,
    /// statements and patterns inside one another. Each lambda is one level of it, so no function encloses a chain
    /// of more lambdas, which bounds the enclosing chains of a save's function table (milestone 7 design V3).
    public static final int MAX_SOURCE_NESTING = 256;

    /// The number of return registers of each kind: every scalar of a result but the first, which is the method's JVM
    /// result.
    public static final int REGISTER_COUNT = MAX_SCALARS - 1;

    private Limits() {}
}
