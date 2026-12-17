package be.imgn.script.docs;

import be.imgn.script.Engine;
import be.imgn.script.Vm;

/// What a page's `script` blocks run on, when the default, a VM of [Engine#create()], does not do: an engine with
/// declared classes, globals the host defines, calls the host makes after loading. A block names its fixture in its
/// fence, `script fixture=NAME`: the class `NAME` of its page's example package, which implements this interface
/// and has a constructor without parameters. The test creates one instance per fixture and asks it for its engine
/// once, then makes a new VM of that engine for each block.
public interface Fixture {

    /// Returns the engine the blocks compile and run on.
    Engine engine();

    /// Prepares a new VM before the block's modules load into it, such as by defining globals.
    default void prepare(Vm vm) {}

    /// Runs the block once its modules are loaded, such as by calling their exported functions or advancing the VM.
    /// What it prints, and any trap, count as the block's.
    default void run(Vm vm) {}
}
