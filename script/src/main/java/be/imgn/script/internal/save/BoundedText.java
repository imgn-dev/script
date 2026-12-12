package be.imgn.script.internal.save;

/// A text for a message that stops growing at a maximum length (milestone 7 design 5.13 "Bounded cost"): a part
/// that does not fit is cut, and the text then ends with `…`. Appending a part costs only the characters
/// kept, whatever the part's length, so that a message names a long or deeply nested thing in bounded time. Each
/// character kept is charged to [SaveWork].
public final class BoundedText {

    /// The most characters of a text a mismatch composes, a path or a name made of several (milestone 7 design
    /// 5.13 "Bounded cost").
    public static final int MESSAGE_LENGTH = 200;

    private static final String CUT = "…";

    private final StringBuilder text = new StringBuilder();
    private final int maximum;
    private boolean cut;

    /// Creates an empty text of at most `maximum` characters before its `…`.
    public BoundedText(int maximum) {
        this.maximum = maximum;
    }

    /// Returns a text of `parts`, joined as they are, cut at `maximum` characters.
    public static String of(int maximum, String... parts) {
        var text = new BoundedText(maximum);
        for (var part : parts) {
            text.append(part);
        }
        return text.toString();
    }

    /// Returns `name` between quotes, `'name'`, cut at [#MESSAGE_LENGTH] characters: how a message of a save quotes a
    /// name the save holds, which may be any length.
    public static String quoted(String name) {
        return "'" + of(MESSAGE_LENGTH, name) + "'";
    }

    /// Appends as much of `part` as fits, and returns this text.
    public BoundedText append(String part) {
        var room = maximum - text.length();
        if (part.length() > room) {
            cut = true;
        }
        var kept = Math.min(room, part.length());
        text.append(part, 0, kept);
        SaveWork.charge(kept + 1L);
        return this;
    }

    /// Appends `character` if it fits, and returns this text.
    public BoundedText append(char character) {
        if (text.length() < maximum) {
            text.append(character);
        } else {
            cut = true;
        }
        SaveWork.charge(1);
        return this;
    }

    /// Appends the decimal text of `number` if it fits, and returns this text.
    public BoundedText append(long number) {
        return append(Long.toString(number));
    }

    /// Returns whether the text is cut: nothing more would show.
    public boolean isFull() {
        return cut || text.length() >= maximum;
    }

    /// Marks the text as cut, as if a part had not fit.
    public void markCut() {
        cut = true;
    }

    @Override
    public String toString() {
        return cut ? text + CUT : text.toString();
    }
}
