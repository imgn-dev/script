package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A pattern of the syntax tree: the grammar of milestone 4 design 4.1, shared by `match` arms and `if let`.
///
/// The patterns that compare the matched value with a value written in the pattern are grouped as [ValuePattern],
/// so that a stage can dispatch on a handful of cases and leave that family to a method of its own.
public sealed interface Pattern {

    SourceSpan span();

    /// A pattern that compares the matched value with values written in it: a literal, a numeric constant, a range
    /// or `null`.
    sealed interface ValuePattern extends Pattern {}

    /// A single name, which the binder resolves: a unit variant of the expected sum type (`Miss`, `None`), or else a
    /// binding of the matched value to an immutable variable of that name.
    record BindingPattern(String name, SourceSpan span) implements Pattern {}

    /// `_`, which matches a value and binds nothing.
    record WildcardPattern(SourceSpan span) implements Pattern {}

    /// A literal: `42`, `-1`, `-2147483648`, `5i64`, `1.5`, `-0.0`, `true` or `"north"` (never with interpolations).
    ///
    /// @param value the literal's value, negated when written after `-`: an [Integer], a [Long] for an `i64`, a
    ///     [Float], a [Boolean] or a [String]
    record LiteralPattern(Object value, SourceSpan span) implements ValuePattern {}

    /// A numeric constant of `i32`, `i64` or `f32` (milestone 4 design 4.2): `i32.max`, `f32.nan`, `-f32.infinity`.
    /// The parser accepts any member name; the binder checks it.
    ///
    /// @param typeName `i32`, `i64` or `f32`
    /// @param constantName the member after the `.`
    /// @param negated whether `-` is written before the type's name
    record NumericConstantPattern(String typeName, String constantName, boolean negated, SourceSpan span)
            implements ValuePattern {}

    /// `low..high`, or `low..=high` when `inclusive`. Each bound is a [LiteralPattern] or a
    /// [NumericConstantPattern].
    record RangePattern(Pattern low, Pattern high, boolean inclusive, SourceSpan span) implements ValuePattern {}

    /// `null`, which matches the `null` reference.
    record NullPattern(SourceSpan span) implements ValuePattern {}

    /// A type test: `Monster m`, `Hero _`, `string s`. It matches a non-null value of the named type, and binds it
    /// unless the binding is `_`.
    ///
    /// @param type the named type, with its type arguments if any
    /// @param binding the name bound to the matched value, or `null` for `_`
    record TypePattern(TypeSyntax.Named type, @Nullable String binding, SourceSpan span) implements Pattern {}

    /// A path of two or more names: `Direction.NORTH`, `Outcome.Miss`.
    record PathPattern(List<String> path, SourceSpan span) implements Pattern {

        public PathPattern {
            path = List.copyOf(path);
        }
    }

    /// A struct or named variant with field patterns: `Point { x, y: 0.0, .. }`, `Outcome.Hit { damage, .. }`.
    ///
    /// @param path the names before `{`, one or more
    /// @param pathSpan where the names are written, from the first to the last
    /// @param fields the field patterns in written order
    /// @param rest whether `..` ends the list, standing for the fields not listed
    record StructPattern(
            List<String> path, SourceSpan pathSpan, List<FieldPattern> fields, boolean rest, SourceSpan span)
            implements Pattern {

        public StructPattern {
            path = List.copyOf(path);
            fields = List.copyOf(fields);
        }
    }

    /// A field of a [StructPattern]: `name: pattern`, or `name` alone, which stands for `name: name`.
    ///
    /// @param pattern the field's pattern, or `null` for the shorthand
    record FieldPattern(
            String name, SourceSpan nameSpan, @Nullable Pattern pattern) {}

    /// A path followed by parenthesised patterns: `Some(x)`, `Outcome.Heal(n)`, `Ok()`. The parser accepts any path
    /// and any number of patterns; the binder checks them against the variant.
    ///
    /// @param path the names before `(`, one or more
    /// @param pathSpan where the names are written, from the first to the last
    /// @param arguments the patterns between the parentheses, in written order
    record VariantPattern(List<String> path, SourceSpan pathSpan, List<Pattern> arguments, SourceSpan span)
            implements Pattern {

        public VariantPattern {
            path = List.copyOf(path);
            arguments = List.copyOf(arguments);
        }
    }

    /// Alternatives separated by `|`, two or more, each a pattern without alternatives of its own.
    record AlternativePattern(List<Pattern> alternatives, SourceSpan span) implements Pattern {

        public AlternativePattern {
            alternatives = List.copyOf(alternatives);
        }
    }
}
