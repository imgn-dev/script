package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// A node of a source's syntax tree ([SourceAnalysis#syntaxTree()]): one per construct of the source, with its
/// [kind][Kind], its exact span, the nodes of the constructs written in it, each with its [role][Role] in it, and
/// the few attributes a construct has: the [text][#text()] of a name or an operator, the [value][#value()] of a
/// literal and the [flags][Flag] of its modifiers.
///
/// The tree is stable API: the kinds, the roles and the attributes documented here keep their meaning, and a
/// later version only adds kinds, roles and flags for new syntax. The documentation of each [Kind] lists the
/// roles of its children and its attributes; a child that is not written is absent, as the type of `let x = 1;`.
/// Names are nodes of their own, of kind [Kind#NAME], so that both their text and their location are there:
///
/// ```java
/// for (var item : analysis.syntaxTree().children()) {
///     if (item.kind() == SyntaxNode.Kind.VARIABLE_DECLARATION
///             && item.flags().contains(SyntaxNode.Flag.EXPORTED)) {
///         var name = item.child(SyntaxNode.Role.NAME).flatMap(SyntaxNode::text).orElseThrow();
///         var value = item.child(SyntaxNode.Role.VALUE).flatMap(SyntaxNode::value);
///     }
/// }
/// ```
///
/// A source with syntax errors still has a tree: what could not be parsed is an [Kind#ERROR_EXPRESSION] or is
/// missing, and the rest is there.
///
/// Nodes are immutable and compared by value, children included.
///
/// @since 0.1.0
public final class SyntaxNode {

    private final Kind kind;
    private final @Nullable Role role;
    private final SourceLocation location;
    private final List<SyntaxNode> children;
    private final @Nullable String text;
    private final @Nullable Object value;
    private final Set<Flag> flags;

    /// Creates a node.
    ///
    /// @param kind the kind of construct
    /// @param role its role in its parent, `null` for the root
    /// @param location where it is written, from its first to its last character
    /// @param children the nodes of the constructs written in it, in source order
    /// @param text the name or the operator it writes, `null` for a kind without one (see [#text()])
    /// @param value the value of a literal, `null` for a kind without one (see [#value()])
    /// @param flags its flags
    /// @throws NullPointerException if `kind`, `location`, `children`, a child, `flags` or a flag is `null`
    /// @throws IllegalArgumentException if `value` is neither `null` nor a [String], an [Integer], a [Long], a
    ///     [Float] or a [Boolean]
    /// @since 0.1.0
    public SyntaxNode(
            Kind kind,
            @Nullable Role role,
            SourceLocation location,
            List<SyntaxNode> children,
            @Nullable String text,
            @Nullable Object value,
            Set<Flag> flags) {
        this.kind = requireNonNull(kind, "kind");
        this.role = role;
        this.location = requireNonNull(location, "location");
        this.children = List.copyOf(children);
        this.text = text;
        if (value != null
                && !(value instanceof String
                        || value instanceof Integer
                        || value instanceof Long
                        || value instanceof Float
                        || value instanceof Boolean)) {
            throw new IllegalArgumentException(
                    "not the value of a literal: " + value.getClass().getName());
        }
        this.value = value;
        this.flags = flags.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(flags));
    }

    /// Returns the kind of construct.
    ///
    /// @return the kind
    /// @since 0.1.0
    public Kind kind() {
        return kind;
    }

    /// Returns the node's role in its parent: which part of its parent it is.
    ///
    /// @return the role, or empty for the root
    /// @since 0.1.0
    public Optional<Role> role() {
        return Optional.ofNullable(role);
    }

    /// Returns where the node is written, from its first to its last character.
    ///
    /// @return the location
    /// @since 0.1.0
    public SourceLocation location() {
        return location;
    }

    /// Returns the nodes of the constructs written in this one, whatever their roles, in source order.
    ///
    /// @return the children, unmodifiable; empty for a leaf
    /// @since 0.1.0
    public List<SyntaxNode> children() {
        return children;
    }

    /// Returns the children of the role `role`, in source order: the parts of this construct that role names,
    /// such as the [Role#PARAMETER]s of a function or the [Role#FIELD]s of a construction.
    ///
    /// @param role the role
    /// @return the children, unmodifiable; empty if this node has none of that role
    /// @throws NullPointerException if `role` is `null`
    /// @since 0.1.0
    public List<SyntaxNode> children(Role role) {
        requireNonNull(role, "role");
        return children.stream().filter(child -> child.role == role).toList();
    }

    /// Returns the first child of the role `role`: the part of this construct that role names, such as the
    /// [Role#NAME] of a declaration or the [Role#VALUE] of a field initialiser.
    ///
    /// @param role the role
    /// @return the child, or empty if this node has none of that role
    /// @throws NullPointerException if `role` is `null`
    /// @since 0.1.0
    public Optional<SyntaxNode> child(Role role) {
        requireNonNull(role, "role");
        for (var child : children) {
            if (child.role == role) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }

    /// Returns the text of a name, or of an operator: a [Kind#NAME]'s identifier, or its segments joined by `.`
    /// for a module's name or a path (`monsters.skeleton`, `Outcome.Hit`); the name of a
    /// [Kind#NAME_EXPRESSION] or a [Kind#BINDING_PATTERN]; the path of a [Kind#PATH_PATTERN] or a
    /// [Kind#NUMERIC_CONSTANT_PATTERN] (`i32.max`); the name of a [Kind#NAMED_TYPE], with its module
    /// (`inv.Slot`); the operator of a [Kind#UNARY_EXPRESSION], a [Kind#BINARY_EXPRESSION], an
    /// [Kind#ASSIGNMENT] (`=`, `+=`) or an [Kind#OPERATOR_DECLARATION].
    ///
    /// @return the text, or empty for any other kind
    /// @since 0.1.0
    public Optional<String> text() {
        return Optional.ofNullable(text);
    }

    /// Returns the value of a literal, as the compiler reads it: a [String] for a [Kind#STRING_LITERAL] or a
    /// [Kind#STRING_PART], its escapes decoded; an [Integer] for an `i32` [Kind#INTEGER_LITERAL], a [Long] for an
    /// `i64` one, negated when `-` is written directly before it; a [Float] for a [Kind#FLOAT_LITERAL]; a
    /// [Boolean] for a [Kind#BOOLEAN_LITERAL]; and any of these for a [Kind#LITERAL_PATTERN]. A string with
    /// interpolations has no single value: its parts are the children of its [Kind#INTERPOLATED_STRING].
    ///
    /// @return the value, or empty for any other kind, and for `null`
    /// @since 0.1.0
    public Optional<Object> value() {
        return Optional.ofNullable(value);
    }

    /// Returns the flags of the node: the modifiers written on it, such as `export`.
    ///
    /// @return the flags, unmodifiable; empty if it has none
    /// @since 0.1.0
    public Set<Flag> flags() {
        return flags;
    }

    /// Returns whether `other` is a node with the same kind, role, location, children, text, value and flags.
    ///
    /// @return whether they are equal
    /// @since 0.1.0
    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof SyntaxNode that
                && kind == that.kind
                && role == that.role
                && location.equals(that.location)
                && children.equals(that.children)
                && Objects.equals(text, that.text)
                && Objects.equals(value, that.value)
                && flags.equals(that.flags);
    }

    /// Returns a hash code of the components, children included.
    ///
    /// @return the hash code
    /// @since 0.1.0
    @Override
    public int hashCode() {
        return Objects.hash(kind, role, location, children, text, value, flags);
    }

    /// Returns the node as its kind, its role, its line and column, and its text, value and flags, without its
    /// children: `NAME (NAME) at 3:5 "hp"`.
    ///
    /// @return the text
    /// @since 0.1.0
    @Override
    public String toString() {
        var description = new StringBuilder(kind.name());
        if (role != null) {
            description.append(" (").append(role).append(')');
        }
        description.append(" at ").append(location.line()).append(':').append(location.column());
        if (text != null) {
            description.append(" \"").append(text).append('"');
        }
        if (value != null) {
            description.append(" = ").append(value);
        }
        if (!flags.isEmpty()) {
            description.append(' ').append(EnumSet.copyOf(flags));
        }
        return description.toString();
    }

    /// The kind of construct a node is. Each constant lists the roles of the node's children, then its text,
    /// value and flags, if it has any; a role a child may lack is so marked.
    ///
    /// @since 0.1.0
    public enum Kind {
        /// The whole source, the root, spanning it all: each top-level declaration, import, handler and
        /// statement an [Role#ITEM].
        MODULE,
        /// A name as written where it is declared or named as part of a construct: a declaration's name, a
        /// parameter's, a field's, a member's after `.`, an imported name, a module's name, a path. Text: the
        /// name; a module's name or a path with its segments joined by `.`.
        NAME,

        /// `import m;` or `import m as n;`: [Role#MODULE] a [#NAME], [Role#ALIAS] a [#NAME] (may lack).
        MODULE_IMPORT,
        /// `from m import a, b;`: [Role#MODULE] a [#NAME], then each imported name a [Role#NAME], a [#NAME].
        FROM_IMPORT,
        /// `fn name(parameters) -> type { body }`, a function or a method: [Role#NAME], [Role#PARAMETER]s,
        /// [Role#RESULT_TYPE] (may lack), [Role#BODY] a [#BLOCK]. Flags: [Flag#EXPORTED], [Flag#GLOBAL] for
        /// `export global`, [Flag#COROUTINE].
        FUNCTION_DECLARATION,
        /// A parameter of a function, an operator, a lambda or a handler, or `self`: [Role#NAME], [Role#TYPE]
        /// (lacking for `self`, and for a lambda's or a handler's parameter written without its type).
        PARAMETER,
        /// `struct Name { fields, methods, operators }`: [Role#NAME], [Role#FIELD]s each a
        /// [#FIELD_DECLARATION], [Role#METHOD]s each a [#FUNCTION_DECLARATION], [Role#OPERATOR]s each an
        /// [#OPERATOR_DECLARATION]. Flags: [Flag#EXPORTED], [Flag#GLOBAL].
        STRUCT_DECLARATION,
        /// `enum Name { variants, methods, operators }`: [Role#NAME], [Role#VARIANT]s each a
        /// [#VARIANT_DECLARATION], [Role#METHOD]s, [Role#OPERATOR]s. Flags: [Flag#EXPORTED], [Flag#GLOBAL].
        ENUM_DECLARATION,
        /// A field of a struct or of a variant, `name: type = default`: [Role#NAME] (lacking for a positional
        /// field of a variant, `Heal(i32)`), [Role#TYPE], [Role#VALUE] its default (may lack).
        FIELD_DECLARATION,
        /// A variant of an enum, `Hit { damage: i32 }`, `Heal(i32)` or `Miss`: [Role#NAME], [Role#FIELD]s each
        /// a [#FIELD_DECLARATION].
        VARIANT_DECLARATION,
        /// `operator +(self, other: T) -> T { body }` in a struct or an enum: [Role#PARAMETER]s,
        /// [Role#RESULT_TYPE] (may lack after a syntax error), [Role#BODY] a [#BLOCK]. Text: the operator.
        OPERATOR_DECLARATION,
        /// `on path(parameters) { body }`: [Role#NAME] the event's path without `events.`, [Role#PARAMETER]s,
        /// [Role#BODY] a [#BLOCK].
        EVENT_HANDLER,
        /// `let` or `var`, at the top level or in a block: [Role#NAME], [Role#TYPE] (may lack), [Role#VALUE] its
        /// initialiser. Flags: [Flag#MUTABLE] for `var`, [Flag#EXPORTED], [Flag#GLOBAL].
        VARIABLE_DECLARATION,
        /// `const`, at the top level or in a block: [Role#NAME], [Role#TYPE] (may lack), [Role#VALUE] its
        /// initialiser. Flags: [Flag#EXPORTED], [Flag#GLOBAL].
        CONSTANT_DECLARATION,

        /// An expression followed by `;`: [Role#VALUE] the expression.
        EXPRESSION_STATEMENT,
        /// `let _ = value;`: [Role#VALUE].
        DISCARD_STATEMENT,
        /// `target = value;` or a compound assignment, `target += value;`: [Role#TARGET], [Role#VALUE]. Text:
        /// the operator.
        ASSIGNMENT,
        /// `while condition { body }`: [Role#CONDITION], [Role#BODY] a [#BLOCK].
        WHILE_STATEMENT,
        /// `for element in iterable { body }` or `for index, element in iterable { body }`: [Role#INDEX] a
        /// [#LOOP_VARIABLE] (may lack), [Role#ELEMENT] a [#LOOP_VARIABLE], [Role#ITERABLE], [Role#BODY] a
        /// [#BLOCK].
        FOR_STATEMENT,
        /// A variable of a `for` loop, `name`, `var name` or `_`: [Role#NAME] (lacking for `_`). Flags:
        /// [Flag#MUTABLE] for `var`, an alias of the element.
        LOOP_VARIABLE,
        /// `break;`.
        BREAK_STATEMENT,
        /// `continue;`.
        CONTINUE_STATEMENT,
        /// `return;` or `return value;`: [Role#VALUE] (may lack).
        RETURN_STATEMENT,
        /// `wait next;`, `wait operand;` or `wait count ticks;`: [Role#OPERAND] (lacking for `wait next;`).
        /// Flags: [Flag#TICKS] for a count of ticks.
        WAIT_STATEMENT,
        /// `wait until condition;`: [Role#CONDITION].
        WAIT_UNTIL_STATEMENT,

        /// A block, as a statement, as an expression or as a body: [Role#STATEMENT]s, then [Role#VALUE] the
        /// expression written last without `;` (may lack).
        BLOCK,
        /// An `if`, as a statement or as an expression: [Role#ARM]s each an [#IF_ARM], the `if` then each
        /// `else if`, then [Role#ELSE] a [#BLOCK] (may lack).
        IF,
        /// An arm of an `if`: [Role#CONDITION] a `bool` expression or a [#LET_CONDITION], [Role#BODY] a
        /// [#BLOCK].
        IF_ARM,
        /// `let pattern = scrutinee`, the condition of an `if let`: [Role#PATTERN], [Role#SCRUTINEE].
        LET_CONDITION,
        /// A `match`, as a statement or as an expression: [Role#SCRUTINEE], [Role#ARM]s each a [#MATCH_ARM].
        MATCH,
        /// `pattern => body` or `pattern if guard => body`: [Role#PATTERN], [Role#GUARD] (may lack),
        /// [Role#BODY] an expression or a [#BLOCK].
        MATCH_ARM,

        /// An integer literal, `42`, `-1`, `7i64`. Value: an [Integer], or a [Long] for an `i64`.
        INTEGER_LITERAL,
        /// A float literal, `1.5`. Value: a [Float].
        FLOAT_LITERAL,
        /// `true` or `false`. Value: a [Boolean].
        BOOLEAN_LITERAL,
        /// A string literal without interpolations, `"north"`. Value: the [String], its escapes decoded.
        STRING_LITERAL,
        /// `null`.
        NULL_LITERAL,
        /// A string with interpolations, `"hp: ${hp}!"`: [Role#PART]s alternating a [#STRING_PART] and an
        /// expression, starting and ending with a [#STRING_PART], which may be empty.
        INTERPOLATED_STRING,
        /// A piece of text of an [#INTERPOLATED_STRING], spanning with it the quote, `${` or `}` that bounds it,
        /// as its [SourceToken.Kind#STRING] token does. Value: the [String], its escapes decoded.
        STRING_PART,
        /// A name used as a value, `hp`. Text: the name.
        NAME_EXPRESSION,
        /// `(inner)`: [Role#VALUE] the inner expression.
        PARENTHESIZED_EXPRESSION,
        /// `-operand` or `!operand`: [Role#OPERAND]. Text: the operator.
        UNARY_EXPRESSION,
        /// `left operator right`: [Role#LEFT], [Role#RIGHT]. Text: the operator.
        BINARY_EXPRESSION,
        /// `start..end` or `start..=end`: [Role#START], [Role#END]. Flags: [Flag#INCLUSIVE] for `..=`.
        RANGE_EXPRESSION,
        /// `callee(arguments)`: [Role#CALLEE], [Role#ARGUMENT]s.
        CALL_EXPRESSION,
        /// `new Type(arguments)`: [Role#TYPE] a [#NAMED_TYPE], [Role#ARGUMENT]s.
        NEW_EXPRESSION,
        /// `receiver.name`: [Role#RECEIVER], [Role#NAME].
        MEMBER_ACCESS,
        /// `receiver[index]`: [Role#RECEIVER], [Role#INDEX].
        INDEX_EXPRESSION,
        /// `Path { field: value, ... }`, the construction of a struct or a variant: [Role#PATH] the type's
        /// path, a [#NAME_EXPRESSION] or a [#MEMBER_ACCESS] (`Outcome.Hit`), then [Role#FIELD]s each a
        /// [#FIELD_INITIALIZER].
        CONSTRUCTION_EXPRESSION,
        /// `name: value`, or the shorthand `name`, which reads the variable of that name: [Role#NAME],
        /// [Role#VALUE] (lacking for the shorthand). Flags: [Flag#SHORTHAND].
        FIELD_INITIALIZER,
        /// `[a, b, c]`: [Role#ELEMENT]s.
        LIST_LITERAL,
        /// `["a": 1, "b": 2]` or `[:]`: [Role#ENTRY]s each a [#MAP_ENTRY].
        MAP_LITERAL,
        /// `key: value` in a map literal: [Role#KEY], [Role#VALUE].
        MAP_ENTRY,
        /// `fn(parameters) -> type => body` or `fn(parameters) -> type { body }`: [Role#PARAMETER]s,
        /// [Role#RESULT_TYPE] (may lack), [Role#BODY] an expression or a [#BLOCK].
        LAMBDA,
        /// `start f(arguments)`: [Role#OPERAND] the call.
        START_EXPRESSION,
        /// `wait` where a value is expected, which is an error: [Role#OPERAND] (lacking for `wait next`).
        WAIT_EXPRESSION,
        /// What could not be parsed where an expression was expected.
        ERROR_EXPRESSION,

        /// A single name in a pattern, which binds the matched value or names a unit variant (`None`). Text:
        /// the name.
        BINDING_PATTERN,
        /// `_`.
        WILDCARD_PATTERN,
        /// A literal in a pattern, never with interpolations. Value: an [Integer], a [Long], a [Float], a
        /// [Boolean] or a [String], negated when written after `-`.
        LITERAL_PATTERN,
        /// A numeric constant in a pattern, `i32.max`, `-f32.infinity`. Text: the constant's path without the
        /// `-`. Flags: [Flag#NEGATED].
        NUMERIC_CONSTANT_PATTERN,
        /// `low..high` or `low..=high` in a pattern: [Role#START], [Role#END]. Flags: [Flag#INCLUSIVE].
        RANGE_PATTERN,
        /// `null` in a pattern.
        NULL_PATTERN,
        /// A type test, `Monster m` or `Hero _`: [Role#TYPE] a [#NAMED_TYPE], [Role#NAME] the binding (lacking
        /// for `_`).
        TYPE_PATTERN,
        /// A path of two or more names in a pattern, `Direction.NORTH`. Text: the path.
        PATH_PATTERN,
        /// `Path { field, field: pattern, .. }`: [Role#PATH] a [#NAME], [Role#FIELD]s each a [#FIELD_PATTERN].
        /// Flags: [Flag#REST] for `..`.
        STRUCT_PATTERN,
        /// `name: pattern`, or the shorthand `name`, which stands for `name: name`: [Role#NAME], [Role#PATTERN]
        /// (lacking for the shorthand). Flags: [Flag#SHORTHAND].
        FIELD_PATTERN,
        /// `Path(patterns)`, `Some(x)`: [Role#PATH] a [#NAME], [Role#ARGUMENT]s.
        VARIANT_PATTERN,
        /// `a | b`: [Role#ALTERNATIVE]s.
        ALTERNATIVE_PATTERN,

        /// A type written with a name, `i32`, `Monster?`, `List<i32>`, `inv.Slot`: [Role#TYPE_ARGUMENT]s. Text:
        /// the name, with its module. Flags: [Flag#NULLABLE] for `?`.
        NAMED_TYPE,
        /// The empty type `()`.
        EMPTY_TYPE,
        /// A function type, `fn(i32) -> bool`: [Role#PARAMETER]s each a type, [Role#RESULT_TYPE] (may lack).
        /// Flags: [Flag#NULLABLE].
        FUNCTION_TYPE
    }

    /// The role of a node in its parent: which part of its parent it is. The documentation of each [Kind] says
    /// which roles its children have.
    ///
    /// @since 0.1.0
    public enum Role {
        /// A top-level declaration, import, handler or statement of the [Kind#MODULE].
        ITEM,
        /// The name a construct declares or names, a [Kind#NAME].
        NAME,
        /// The module an import names, a [Kind#NAME].
        MODULE,
        /// The name after `as` of an import, a [Kind#NAME].
        ALIAS,
        /// The type written for a declaration, a parameter, a field or a type pattern, or the class of a `new`.
        TYPE,
        /// A type argument of a named type, between `<` and `>`.
        TYPE_ARGUMENT,
        /// A parameter of a function, an operator, a lambda, a handler or a function type.
        PARAMETER,
        /// The type written after `->`.
        RESULT_TYPE,
        /// The body of a function, an operator, a lambda, a handler, a loop or an arm.
        BODY,
        /// The value of a construct: an initialiser, a default, a field's value, an assigned value, a returned
        /// value, a map entry's value, a block's last expression, a parenthesised expression, the expression
        /// of a statement.
        VALUE,
        /// What an assignment writes.
        TARGET,
        /// A statement of a block.
        STATEMENT,
        /// A field of a struct or a variant declaration, a field initialiser of a construction, or a field
        /// pattern.
        FIELD,
        /// A method of a struct or an enum.
        METHOD,
        /// An operator definition of a struct or an enum.
        OPERATOR,
        /// A variant of an enum.
        VARIANT,
        /// The condition of an `if` arm, a `while` or a `wait until`.
        CONDITION,
        /// An arm of an `if` or a `match`.
        ARM,
        /// The `else` block of an `if`.
        ELSE,
        /// The pattern of a `match` arm, an `if let` or a field pattern.
        PATTERN,
        /// What a `match` or an `if let` matches.
        SCRUTINEE,
        /// The guard of a `match` arm, after `if`.
        GUARD,
        /// What a call calls.
        CALLEE,
        /// An argument of a call or a `new`, or a pattern between the parentheses of a variant pattern.
        ARGUMENT,
        /// What a member access or an index expression reads from.
        RECEIVER,
        /// The index of an index expression, or the index variable of a `for` loop.
        INDEX,
        /// An element of a list literal, or the element variable of a `for` loop.
        ELEMENT,
        /// An entry of a map literal.
        ENTRY,
        /// The key of a map entry.
        KEY,
        /// The path of the type a construction or a struct or variant pattern names.
        PATH,
        /// The operand of a unary expression, a `start` or a `wait`.
        OPERAND,
        /// The left operand of a binary expression.
        LEFT,
        /// The right operand of a binary expression.
        RIGHT,
        /// The start of a range, or its low bound in a pattern.
        START,
        /// The end of a range, or its high bound in a pattern.
        END,
        /// A part of a string with interpolations: a piece of text or an expression.
        PART,
        /// An alternative of a pattern with alternatives.
        ALTERNATIVE,
        /// What a `for` loop iterates over.
        ITERABLE
    }

    /// A modifier written on a construct, or a variant of its form.
    ///
    /// @since 0.1.0
    public enum Flag {
        /// `export` precedes the declaration (`export global` included).
        EXPORTED,
        /// `export global` precedes the declaration, which publishes it into the global scope.
        GLOBAL,
        /// The variable is declared with `var`: a mutable variable, or the element of a `for var` loop.
        MUTABLE,
        /// `coroutine` precedes `fn`.
        COROUTINE,
        /// The field initialiser or field pattern is written as its name alone.
        SHORTHAND,
        /// The struct pattern ends with `..`.
        REST,
        /// The type is followed by `?`.
        NULLABLE,
        /// The range includes its end, `..=`.
        INCLUSIVE,
        /// `-` is written before the numeric constant of a pattern.
        NEGATED,
        /// The `wait` waits a count of ticks, `wait 30 ticks;`.
        TICKS
    }
}
