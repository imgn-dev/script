package be.imgn.script.internal.syntax;

import java.util.List;

/// Finds where a name is written inside a larger span, for the compiler stages that keep only the span of a whole
/// construct: a constant's declaration, a pattern's path, a type written through its module (milestone 9 design 6.2).
public final class NameSpans {

    private NameSpans() {}

    /// Returns the span of the first token of `tokens`, in source order, that lies in `span` and whose text is
    /// `name`; `span` itself if none is.
    public static SourceSpan firstIn(List<Token> tokens, SourceSpan span, String name) {
        for (var index = firstTokenFrom(tokens, span.start()); index < tokens.size(); index++) {
            var token = tokens.get(index);
            if (token.span().end() > span.end()) {
                break;
            }
            if (token.text().equals(name)) {
                return token.span();
            }
        }
        return span;
    }

    /// Returns the span of the last token of `tokens`, in source order, that lies in `span` and whose text is
    /// `name`; `span` itself if none is.
    public static SourceSpan lastIn(List<Token> tokens, SourceSpan span, String name) {
        var found = span;
        for (var index = firstTokenFrom(tokens, span.start()); index < tokens.size(); index++) {
            var token = tokens.get(index);
            if (token.span().end() > span.end()) {
                break;
            }
            if (token.text().equals(name)) {
                found = token.span();
            }
        }
        return found;
    }

    /// Returns the index of the first token of `tokens`, which are in source order, that starts at `offset` or
    /// after it.
    private static int firstTokenFrom(List<Token> tokens, int offset) {
        var low = 0;
        var high = tokens.size();
        while (low < high) {
            var middle = (low + high) / 2;
            if (tokens.get(middle).span().start() < offset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}
