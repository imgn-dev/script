package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// A local variable: declared with `let` or `var`, a function parameter or a `for` loop variable. Each declaration is
/// its own variable, compared by identity, so that the code generator can map it to a JVM local slot.
public final class LocalVariable implements Symbol {

    private final String name;
    private final ScriptType type;
    private final LocalKind kind;
    private final SourceSpan declarationSpan;

    public LocalVariable(String name, ScriptType type, LocalKind kind, SourceSpan declarationSpan) {
        this.name = name;
        this.type = type;
        this.kind = kind;
        this.declarationSpan = declarationSpan;
    }

    @Override
    public String name() {
        return name;
    }

    public ScriptType type() {
        return type;
    }

    public LocalKind kind() {
        return kind;
    }

    public SourceSpan declarationSpan() {
        return declarationSpan;
    }

    @Override
    public String toString() {
        return kind + " " + name + ": " + type.displayName();
    }

    /// How a local variable was declared, which decides whether it can be assigned.
    public enum LocalKind {
        LET("a 'let' variable"),
        VAR(""),
        PARAMETER("a parameter"),
        LOOP_VARIABLE("a loop variable"),

        /// A variable that lowering introduces, such as the end of a `for` range; it has no name in the script.
        HIDDEN("a hidden variable");

        private final String description;

        LocalKind(String description) {
            this.description = description;
        }

        /// Returns how the "cannot assign" diagnostic names a variable of this kind.
        public String description() {
            return description;
        }
    }
}
