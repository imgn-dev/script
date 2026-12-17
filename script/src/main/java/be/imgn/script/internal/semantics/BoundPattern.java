package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A pattern of a `match` arm or an `if let`, checked against the type of the value it matches (milestone 4 design
/// 4.2).
///
/// The patterns that compare the matched value with constants written in the pattern are grouped as [Value], so that
/// a stage can dispatch on a handful of cases and leave that family to a method of its own.
public sealed interface BoundPattern {

    /// The pattern as written: where diagnostics about it are reported.
    SourceSpan span();

    /// A pattern that compares the matched value with constants: a literal, a range or `null`.
    sealed interface Value extends BoundPattern {}

    /// A pattern that takes the matched value apart and matches its fields: a struct or a variant.
    sealed interface Structural extends BoundPattern {}

    /// `_`: matches every value, or every value but `null` when `nonNull` (design 4.3: at the top of a pattern on a
    /// nullable value).
    record Wildcard(boolean nonNull, SourceSpan span) implements BoundPattern {}

    /// A name: matches as [Wildcard] does, and binds the matched value to `local`, of the type of the value matched,
    /// without `?` when `nonNull`.
    record Binding(LocalVariable local, boolean nonNull, SourceSpan span) implements BoundPattern {}

    /// An `i32` literal or numeric constant: matches an equal value.
    record IntLiteral(int value, SourceSpan span) implements Value {}

    /// An `i64` literal or numeric constant: matches an equal value.
    record LongLiteral(long value, SourceSpan span) implements Value {}

    /// An `f32` literal or numeric constant: matches an identical value (design 4.7: NaN matches every NaN, `0.0`
    /// does not match `-0.0`).
    record FloatLiteral(float value, SourceSpan span) implements Value {}

    /// `true` or `false`.
    record BoolLiteral(boolean value, SourceSpan span) implements Value {}

    /// A string literal: matches a string of equal content.
    record StringLiteral(String value, SourceSpan span) implements Value {}

    /// A range of `i32` values, from `low` to `high`, both included: `a..b` is normalised to `a..=b - 1`. It
    /// contains at least one value.
    record IntRange(int low, int high, SourceSpan span) implements Value {}

    /// A range of `i64` values, from `low` to `high`, both included, normalised as [IntRange] is. It contains at
    /// least one value.
    record LongRange(long low, long high, SourceSpan span) implements Value {}

    /// A range of `f32` values, with IEEE comparisons: no range contains NaN, and `0.0..1.0` contains `-0.0`. It
    /// contains at least one value, and neither bound is NaN.
    ///
    /// @param inclusive whether `high` belongs to the range
    record FloatRange(float low, float high, boolean inclusive, SourceSpan span) implements Value {}

    /// A range of strings, ordered as `<` orders them. It contains at least one value.
    ///
    /// @param inclusive whether `high` belongs to the range
    record StringRange(String low, String high, boolean inclusive, SourceSpan span) implements Value {}

    /// `null`: matches the `null` reference.
    record Null(SourceSpan span) implements Value {}

    /// `Type name` or `Type _`: matches a non-null instance of the declared class `type`, and binds it with that type
    /// to `binding`, if any.
    record TypeTest(DeclaredClass type, @Nullable LocalVariable binding, SourceSpan span) implements BoundPattern {}

    /// `string s` or `string _` on a `string?`: matches a non-null string, and binds it as a `string` to `binding`,
    /// if any.
    record NonNullString(@Nullable LocalVariable binding, SourceSpan span) implements BoundPattern {}

    /// `Direction.NORTH`: matches the constant `constant` of the declared Java enum `enumClass`.
    record EnumConstant(DeclaredClass enumClass, String constant, SourceSpan span) implements BoundPattern {}

    /// `p | q | ...`: matches what one of the alternatives matches. Every alternative binds the same variables.
    record Alternatives(List<BoundPattern> alternatives, SourceSpan span) implements BoundPattern {

        public Alternatives {
            alternatives = List.copyOf(alternatives);
        }
    }

    /// `Point { x, y: 0.0, .. }`: matches a value of the struct `type` whose fields match their patterns.
    ///
    /// @param fields every field of the struct, in declaration order, with its pattern: a [Wildcard] matching every
    ///     value, `null` included, for a field the pattern does not mention
    record Struct(StructType type, List<BoundFieldPattern> fields, SourceSpan span) implements Structural {

        public Struct {
            fields = List.copyOf(fields);
        }
    }

    /// `Outcome.Hit { damage, .. }`, `Heal(n)`, `Miss`, `Some(p)`, `None`, `Ok(p)`, `Err(p)`: matches a value of
    /// `type`, a sum type, an `Option` or a `Result`, whose variant has the tag `tag` and whose fields match their
    /// patterns.
    ///
    /// @param fields a pattern for each field of the variant, in declaration order: a [Wildcard] matching every
    ///     value, `null` included, for a field the pattern does not mention, and for the field of type `()` of
    ///     `Ok()`
    record Variant(Type type, int tag, List<BoundPattern> fields, SourceSpan span) implements Structural {

        public Variant {
            fields = List.copyOf(fields);
        }
    }

    /// A pattern with an error, already reported: its arm is left out of the analysis of the `match` (design 4.2,
    /// "Errors").
    record Invalid(SourceSpan span) implements BoundPattern {}
}
