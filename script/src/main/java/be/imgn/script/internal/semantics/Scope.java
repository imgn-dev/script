package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The names declared in one block (or at the top level of a module), with a link to the enclosing scope. The scope
/// of a lambda's parameters holds the lambda's captures (milestone 6 design 1.3): a local found beyond it is
/// captured. The outermost scope of a module or snippet also finds the names that modules publish into the global
/// scope (milestone 6 design 7.2), through a source of symbols it asks the first time a name is looked up there.
final class Scope {

    private final @Nullable Scope parent;
    private final Map<String, Symbol> symbols = new HashMap<>();

    /// The captures of the lambda whose parameters this scope declares, or `null` for any other scope.
    private final @Nullable LambdaCaptures lambda;

    /// Where this scope finds the names it does not declare itself, or `null` if it finds none.
    private final @Nullable SymbolSource source;

    Scope(@Nullable Scope parent) {
        this(parent, null, null);
    }

    Scope(@Nullable Scope parent, @Nullable LambdaCaptures lambda) {
        this(parent, lambda, null);
    }

    private Scope(@Nullable Scope parent, @Nullable LambdaCaptures lambda, @Nullable SymbolSource source) {
        this.parent = parent;
        this.lambda = lambda;
        this.source = source;
    }

    /// Returns an outermost scope that finds the names `source` gives, each asked once.
    static Scope over(SymbolSource source) {
        return new Scope(null, null, source);
    }

    @Nullable
    Scope parent() {
        return parent;
    }

    /// Returns the symbol `name` declared in this scope itself, or `null`.
    @Nullable
    Symbol lookupHere(String name) {
        var symbol = symbols.get(name);
        var symbolSource = source;
        if (symbol == null && symbolSource != null) {
            symbol = symbolSource.symbolNamed(name);
            if (symbol != null) {
                symbols.put(name, symbol);
            }
        }
        return symbol;
    }

    /// Returns the symbol `name` from this scope or the innermost enclosing scope that declares it, or `null`. A
    /// local found beyond a lambda's scope is returned as it is, not captured: this is the lookup of checks that
    /// read no value.
    @Nullable
    Symbol lookup(String name) {
        for (var scope = this; scope != null; scope = scope.parent) {
            var symbol = scope.lookupHere(name);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    /// Returns the symbol `name` as [#lookup(String)] does, for a use of its value at `mention`: a local declared
    /// beyond the scope of one or more lambdas is captured by each of them, the outermost first, and the
    /// innermost lambda's capture is returned (milestone 6 design 1.3).
    @Nullable
    Symbol resolve(String name, SourceSpan mention) {
        List<LambdaCaptures> crossed = null;
        for (var scope = this; scope != null; scope = scope.parent) {
            var symbol = scope.lookupHere(name);
            if (symbol != null) {
                return crossed != null && symbol instanceof LocalVariable local
                        ? captured(local, crossed, mention)
                        : symbol;
            }
            var lambda = scope.lambda;
            if (lambda != null) {
                if (crossed == null) {
                    crossed = new ArrayList<>();
                }
                crossed.add(lambda);
            }
        }
        return null;
    }

    /// Returns the capture of `local` by the innermost of `crossed`, the lambdas between its scope and the
    /// mention, innermost first: each captures the capture of the lambda around it.
    private static LocalVariable captured(LocalVariable local, List<LambdaCaptures> crossed, SourceSpan mention) {
        var variable = local;
        for (var index = crossed.size() - 1; index >= 0; index--) {
            variable = crossed.get(index).capture(variable, mention);
        }
        return variable;
    }

    void declare(Symbol symbol) {
        symbols.put(symbol.name(), symbol);
    }

    /// Where an outermost scope finds the names it does not declare.
    @FunctionalInterface
    interface SymbolSource {

        /// Returns the symbol `name` names, or `null` if it names none.
        @Nullable
        Symbol symbolNamed(String name);
    }
}
