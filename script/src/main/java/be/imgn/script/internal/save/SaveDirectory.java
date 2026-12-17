package be.imgn.script.internal.save;

import java.util.List;

/// What parsing a save keeps besides its bytes: its format version, its modules' names in position order, whether it
/// holds the state of the built-in random generator, and the ticks per second of its clock.
///
/// @param formatVersion the version of the format the save was written in
/// @param moduleNames the names of its modules, in position order
/// @param holdsGenerator whether it holds the generator's state: not when the engine that wrote it had no
///     built-in generator
/// @param generatorOffset the offset of the content of its `GENERATOR` section
/// @param ticksPerSecond the ticks per second of its clock, 0 for a clock in seconds
/// @param clockOffset the offset of the content of its `COROUTINES` section
public record SaveDirectory(
        int formatVersion,
        List<String> moduleNames,
        boolean holdsGenerator,
        int generatorOffset,
        int ticksPerSecond,
        int clockOffset) {

    public SaveDirectory {
        moduleNames = List.copyOf(moduleNames);
    }
}
