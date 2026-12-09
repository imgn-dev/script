package be.imgn.script.internal.syntax;

/// A pattern of the syntax tree (milestone 3 design 4.6): the subset `if let` accepts until milestone 4 brings the
/// full pattern grammar of `docs/language/16-grammar-summary.md` 16.
public sealed interface Pattern {

    SourceSpan span();

    /// A name, which matches a value and binds it to an immutable variable of that name.
    record BindingPattern(String name, SourceSpan span) implements Pattern {}

    /// `_`, which matches a value and binds nothing.
    record WildcardPattern(SourceSpan span) implements Pattern {}

    /// A variant name followed by one parenthesised pattern, such as `Ok(amount)`.
    ///
    /// @param name the variant's name: `Ok` or `Err` in milestone 3
    /// @param nameSpan where the name is written
    /// @param inner the pattern of the variant's value: a [BindingPattern] or a [WildcardPattern] in milestone 3
    record VariantPattern(String name, SourceSpan nameSpan, Pattern inner, SourceSpan span) implements Pattern {}
}
