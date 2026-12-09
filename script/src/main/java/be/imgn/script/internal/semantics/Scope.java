package be.imgn.script.internal.semantics;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The names declared in one block (or at the top level of a module), with a link to the enclosing scope.
final class Scope {

    private final @Nullable Scope parent;
    private final Map<String, Symbol> symbols = new HashMap<>();

    Scope(@Nullable Scope parent) {
        this.parent = parent;
    }

    @Nullable
    Scope parent() {
        return parent;
    }

    /// Returns the symbol `name` declared in this scope itself, or `null`.
    @Nullable
    Symbol lookupHere(String name) {
        return symbols.get(name);
    }

    /// Returns the symbol `name` from this scope or the innermost enclosing scope that declares it, or `null`.
    @Nullable
    Symbol lookup(String name) {
        for (var scope = this; scope != null; scope = scope.parent) {
            var symbol = scope.symbols.get(name);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    void declare(Symbol symbol) {
        symbols.put(symbol.name(), symbol);
    }
}
