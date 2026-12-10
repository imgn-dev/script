package be.imgn.script.internal.lowering;

import be.imgn.script.testsuite.ScriptField;
import java.util.ArrayList;
import java.util.List;

/// The class [SpillingTest]'s engine declares, which scripts name `Spy`: members that map exceptions to results
/// (`parse` and `find` map [BadInput]), a constructor of two arguments, a field that scripts assign, and methods
/// that record what they receive, in order.
public final class SpillProbe {

    /// A field scripts assign.
    @ScriptField
    public String title = "untitled";

    private final String label;
    private final int code;
    private final List<String> received = new ArrayList<>();

    /// Creates a probe labelled `probe`, with the code 0.
    public SpillProbe() {
        this("probe", 0);
    }

    /// Creates a probe labelled `label`, with `code`.
    public SpillProbe(String label, int code) {
        this.label = label;
        this.code = code;
    }

    /// Returns the number `text` holds.
    ///
    /// @throws BadInput if `text` is not a number
    public static int parse(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw new BadInput("not a number: " + text);
        }
    }

    /// Returns `the dragon's lair` for `dragon`.
    ///
    /// @throws BadInput for any other name
    public String find(String name) {
        if ("dragon".equals(name)) {
            return "the dragon's lair";
        }
        throw new BadInput("no quest named " + name);
    }

    public String label() {
        return label;
    }

    public int code() {
        return code;
    }

    /// Records `text`.
    public void receive(String text) {
        received.add(text);
    }

    /// Records `first+second`, the order in which the call received them.
    public void receiveBoth(String first, String second) {
        received.add(first + "+" + second);
    }

    /// Returns what the probe received, in order, separated by `, `.
    public String received() {
        return String.join(", ", received);
    }

    /// The exception `parse` and `find` throw, which the engine maps to an error of type `string`.
    public static final class BadInput extends RuntimeException {

        private static final long serialVersionUID = 1L;

        BadInput(String message) {
            super(message);
        }
    }
}
