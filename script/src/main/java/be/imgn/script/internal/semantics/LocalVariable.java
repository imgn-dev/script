package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// A local variable: declared with `let` or `var`, a function parameter, a `for` loop variable, a `for var` alias,
/// or a lambda's capture of one of these. Each declaration is its own variable, compared by identity, so that the
/// code generator can map it to a JVM local slot.
public final class LocalVariable implements Symbol {

    private final String name;
    private final Type type;
    private final LocalKind kind;
    private final SourceSpan declarationSpan;

    public LocalVariable(String name, Type type, LocalKind kind, SourceSpan declarationSpan) {
        this.name = name;
        this.type = type;
        this.kind = kind;
        this.declarationSpan = declarationSpan;
    }

    @Override
    public String name() {
        return name;
    }

    public Type type() {
        return type;
    }

    public LocalKind kind() {
        return kind;
    }

    public SourceSpan declarationSpan() {
        return declarationSpan;
    }

    /// Returns whether the variable is a counted reference (milestone 5 design 2.3, 5.4 rule 6; milestone 6
    /// design F1): a `let` or `var` local, a pattern binding, a held loop variable, or a hidden variable holding
    /// an owned value, of a counted type, a collection or a function; the scalars of a compound local of these
    /// kinds take its kind, so its counted scalars are counted too. Its JVM local is a slot of the method's pool
    /// of counted references, which the cleanup handler releases.
    public boolean isCounted() {
        return type instanceof CountedType
                && (kind == LocalKind.LET
                        || kind == LocalKind.VAR
                        || kind == LocalKind.OWNED
                        || kind == LocalKind.HELD_LOOP_VARIABLE);
    }

    /// Returns whether the compiler introduced the variable, which has no name in the script.
    public boolean isHidden() {
        return kind == LocalKind.HIDDEN || kind == LocalKind.OWNED || kind == LocalKind.PIN_DEPTH;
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

        /// The element or key variable of a loop without `var` in a coroutine whose body can suspend (milestone 10
        /// design 4.3, 4.4): a loop variable that owns the counted references it holds, retained at each
        /// iteration and released at its end, since it lives in the coroutine's frame across suspensions.
        HELD_LOOP_VARIABLE("a loop variable"),

        /// The element variable of a `for var` loop: an alias of the element at the loop's index, a place that can be
        /// assigned, which has no JVM local of its own (milestone 5 design 3.1 rule 2, 5.2).
        ALIAS("a 'for var' alias"),

        /// A local of an enclosing function that a lambda captures by value (milestone 6 design 1.3), as the
        /// lambda's body sees it: immutable, and borrowed from the function value, which the call covers (F6).
        CAPTURE("captured by value"),

        /// A variable that the compiler introduces, such as the end of a `for` range; it has no name in the script.
        HIDDEN("a hidden variable"),

        /// A variable that the compiler introduces to hold an owned counted value, which counts as one of its
        /// counted object's holders (milestone 5 design 2.3, 5.4 rule 6); it has no name in the script.
        OWNED("a hidden variable"),

        /// A variable that the compiler introduces to hold the depth of the VM's pin stack before an operation's
        /// first protection, which the operation and the jumps out of it unwind to (milestone 5 design 5.4
        /// rule 1).
        PIN_DEPTH("a hidden variable");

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
