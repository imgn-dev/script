package be.imgn.script.internal.semantics;

/// The type of the literal `null` before it meets an expected type (milestone 3 design 3.1, 3.2): assignable to every
/// nullable type and to nothing else. Scripts cannot write it, and no variable can be inferred to have it.
public enum NullType implements Type {
    NULL;

    @Override
    public String displayName() {
        return "null";
    }
}
