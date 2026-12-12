package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;

/// What an engine says about saving its VMs (milestone 7 design 8): its codecs, and the host arrays it opts
/// into saves (K8), sorted by name. Immutable and thread-safe.
///
/// @param codecs the codecs it registers
/// @param savedHostArrays the names of the host arrays whose contents saves hold, sorted (S13)
public record SaveConfiguration(CodecTable codecs, List<String> savedHostArrays) {

    /// The configuration of an engine without codecs that opts no host array in.
    public static final SaveConfiguration NONE = new SaveConfiguration(CodecTable.NONE, List.of());

    public SaveConfiguration {
        var sorted = new ArrayList<>(savedHostArrays);
        sorted.sort(null);
        savedHostArrays = List.copyOf(sorted);
    }
}
