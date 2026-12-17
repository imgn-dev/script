package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// A symbol of a source as an editor shows it ([SourceAnalysis#symbolAt(int, int)],
/// [SourceAnalysis#completionsAt(int, int)]): what a name refers to, its type, where it is written and where it is
/// declared.
///
/// @since 0.1.0
public final class SymbolInfo {

    private final String name;
    private final Kind kind;
    private final String type;
    private final SourceLocation reference;
    private final @Nullable SourceLocation definition;
    private final @Nullable String module;

    /// Creates the description of a symbol.
    ///
    /// @param name the symbol's name as a script writes it: `hp`, `Outcome`, `Hit`, `events.entity.hit`,
    ///     `operator +`
    /// @param kind what it is
    /// @param type its type as a script writes it (see [#type()])
    /// @param reference where the name is written
    /// @param definition where the symbol is declared, `null` for a definition of the engine, the host or the
    ///     language
    /// @param module the name of the module that declares it, `null` for a local, a parameter, or a definition of
    ///     the engine, the host or the language
    /// @throws NullPointerException if `name`, `kind`, `type` or `reference` is `null`
    /// @since 0.1.0
    public SymbolInfo(
            String name,
            Kind kind,
            String type,
            SourceLocation reference,
            @Nullable SourceLocation definition,
            @Nullable String module) {
        this.name = requireNonNull(name, "name");
        this.kind = requireNonNull(kind, "kind");
        this.type = requireNonNull(type, "type");
        this.reference = requireNonNull(reference, "reference");
        this.definition = definition;
        this.module = module;
    }

    /// Returns the symbol's name as a script writes it: `hp`, `Outcome`, `Hit`, `events.entity.hit`, `operator +`.
    ///
    /// @return the name
    /// @since 0.1.0
    public String name() {
        return name;
    }

    /// Returns what the symbol is.
    ///
    /// @return the kind
    /// @since 0.1.0
    public Kind kind() {
        return kind;
    }

    /// Returns the symbol's type as a script writes it: a variable's, a constant's, a field's or a host array's
    /// type (`List<Monster>`); a function's, a method's or an operator's function type (`fn(i32) -> bool`), `self`
    /// first for a method, and `coroutine` before a coroutine function's (`coroutine fn(Npc)`); an event's handler
    /// type; a type's, a variant's or a Java class's own type; a module's name, a namespace's path.
    ///
    /// @return the type
    /// @since 0.1.0
    public String type() {
        return type;
    }

    /// Returns where the name is written: the name at the position asked about, or, for a completion, the name
    /// being written, which the completion replaces (empty at the position when there is none yet).
    ///
    /// @return the location of the name
    /// @since 0.1.0
    public SourceLocation reference() {
        return reference;
    }

    /// Returns where the symbol is declared: its name in its declaration, in the source analysed or, for an import
    /// or a publication, in the source of the module that declares it.
    ///
    /// @return the location of the declaration, empty for a definition of the engine, the host or the language
    /// @since 0.1.0
    public Optional<SourceLocation> definition() {
        return Optional.ofNullable(definition);
    }

    /// Returns the name of the module that declares the symbol: the module analysed, or the module an import or a
    /// publication comes from.
    ///
    /// @return the module's name, empty for a local, a parameter, or a definition of the engine, the host or the
    ///     language
    /// @since 0.1.0
    public Optional<String> module() {
        return Optional.ofNullable(module);
    }

    /// Returns whether `other` describes a symbol with the same components.
    ///
    /// @return whether they are equal
    /// @since 0.1.0
    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof SymbolInfo that
                && name.equals(that.name)
                && kind == that.kind
                && type.equals(that.type)
                && reference.equals(that.reference)
                && Objects.equals(definition, that.definition)
                && Objects.equals(module, that.module);
    }

    /// Returns a hash code of the components.
    ///
    /// @return the hash code
    /// @since 0.1.0
    @Override
    public int hashCode() {
        return Objects.hash(name, kind, type, reference, definition, module);
    }

    /// Returns the symbol as `name: type [kind]`, with its module and the line and column of its definition.
    ///
    /// @return the text
    /// @since 0.1.0
    @Override
    public String toString() {
        var text =
                new StringBuilder(name).append(": ").append(type).append(" [").append(kind);
        if (module != null) {
            text.append(", module ").append(module);
        }
        if (definition != null) {
            text.append(", defined at ")
                    .append(definition.sourceName())
                    .append(':')
                    .append(definition.line())
                    .append(':')
                    .append(definition.column());
        }
        return text.append(']').toString();
    }

    /// What a symbol is.
    ///
    /// @since 0.1.0
    public enum Kind {
        /// A local variable, `let` or `var`, a pattern's binding or a loop's variable.
        LOCAL,
        /// A parameter of a function, a method, a lambda or a handler, `self` included.
        PARAMETER,
        /// A module variable.
        MODULE_VARIABLE,
        /// A global variable the host defines.
        GLOBAL_VARIABLE,
        /// A constant: of a module, or global.
        CONSTANT,
        /// A function of a module.
        FUNCTION,
        /// A function the host or the engine defines.
        HOST_FUNCTION,
        /// A struct: of a module, or the engine's.
        STRUCT,
        /// A sum type, which the language declares with `enum`.
        ENUM,
        /// A variant of a sum type.
        VARIANT,
        /// A field of a struct or of a variant.
        FIELD,
        /// A method or an operator definition of a struct or a sum type.
        METHOD,
        /// An imported module.
        MODULE,
        /// An event of the engine.
        EVENT,
        /// A Java class the engine declares.
        JAVA_CLASS,
        /// A field or a method of a declared Java class.
        JAVA_MEMBER,
        /// A host array.
        HOST_ARRAY,
        /// A namespace of global definitions or events: `rules`, `events.entity`.
        NAMESPACE,
        /// A name the language predeclares (`print`, `math`, `i32`), or a member of a built-in type (`length`).
        BUILTIN
    }
}
