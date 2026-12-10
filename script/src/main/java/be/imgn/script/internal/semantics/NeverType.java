package be.imgn.script.internal.semantics;

/// The type of an expression whose end cannot be reached (milestone 4 design 3.5): a block without a trailing value
/// that returns, breaks or traps, and an `if` whose branches all have this type. It is assignable to every type, and
/// branches of this type are ignored when an `if` computes its type. Scripts cannot write it.
public enum NeverType implements Type {
    NEVER;

    @Override
    public String displayName() {
        return "never";
    }
}
