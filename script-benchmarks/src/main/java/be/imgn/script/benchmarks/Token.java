package be.imgn.script.benchmarks;

/// A Java object that the realistic state holds: the host's handle to one of its game objects, which a save writes
/// by its id ([RealisticState]).
public final class Token {

    private final int id;

    /// Creates a token.
    ///
    /// @param id its id
    public Token(int id) {
        this.id = id;
    }

    /// {@return the token's id}
    public int id() {
        return id;
    }
}
