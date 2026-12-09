package be.imgn.script.internal.runtime.support;

import be.imgn.script.PrintSink;

/// The services a VM offers to the code running in it. Each VM has one; it is the linkage entry of every unit that
/// prints.
public final class VmServices {

    private final PrintSink printSink;

    public VmServices(PrintSink printSink) {
        this.printSink = printSink;
    }

    /// Implements the language's `print`: one call of the host's sink per call of `print`.
    public void print(String text) {
        printSink.printLine(text);
    }
}
