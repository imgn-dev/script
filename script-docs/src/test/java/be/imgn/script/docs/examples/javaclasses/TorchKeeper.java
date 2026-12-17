package be.imgn.script.docs.examples.javaclasses;

import be.imgn.script.Vm;

/// The host's side of the host array `torches`: the game keeps its torches in two arrays, one per component of
/// [Torch], which scripts read and write in place.
final class TorchKeeper {

    private final float[] fuel = {5.0f, 1.5f, 0.5f, 9.0f};
    private final boolean[] lit = {true, true, true, true};

    TorchKeeper(Vm vm) {
        var torches = vm.hostArray("torches");
        // torches.columns(): fuel, a float[], then lit, a boolean[]
        torches.bind(3, fuel, lit);
    }

    float fuel(int torch) {
        return fuel[torch];
    }

    boolean lit(int torch) {
        return lit[torch];
    }
}
