package be.imgn.script.internal.save;

import java.util.List;

/// What parsing a save keeps besides its bytes: its format version and its modules' names in position order.
///
/// @param formatVersion the version of the format the save was written in
/// @param moduleNames the names of its modules, in position order
public record SaveDirectory(int formatVersion, List<String> moduleNames) {

    public SaveDirectory {
        moduleNames = List.copyOf(moduleNames);
    }
}
