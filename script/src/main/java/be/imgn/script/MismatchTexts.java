package be.imgn.script;

/// How a [Mismatch]'s description shows its components (milestone 7 design 5.13 "Bounded cost"): each cut at
/// [#SHOWN_LENGTH] characters, so that a description stays short whatever the save names.
final class MismatchTexts {

    /// The most characters of a component a description shows, before its `…`.
    static final int SHOWN_LENGTH = 200;

    private MismatchTexts() {}

    /// Returns `component` as a description shows it: cut at [#SHOWN_LENGTH] characters, ending with `…`.
    static String shown(String component) {
        return component.length() <= SHOWN_LENGTH ? component : component.substring(0, SHOWN_LENGTH) + "…";
    }
}
