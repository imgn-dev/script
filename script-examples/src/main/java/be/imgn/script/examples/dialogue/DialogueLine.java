package be.imgn.script.examples.dialogue;

import java.util.List;
import java.util.function.BooleanSupplier;

/// A line of a dialogue tree.
///
/// When the dialogue reaches a list of lines, the first line whose condition holds is said: its text is shown, its
/// action runs, and the dialogue goes on with its replies.
///
/// @param condition whether the line can be said: a snippet handle, evaluated each time the line is reached
/// @param text the text of the line
/// @param action what saying the line does to the game, such as accepting a quest
/// @param replies the lines that can follow this one
record DialogueLine(BooleanSupplier condition, String text, Runnable action, List<DialogueLine> replies) {}
