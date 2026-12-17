package be.imgn.script.docs.examples.javaclasses;

import java.io.Serial;

/// Thrown when a spell book does not know a spell.
public final class UnknownSpellException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    /// Creates the exception for the spell `spell`.
    public UnknownSpellException(String spell) {
        super("no spell named " + spell);
    }
}
