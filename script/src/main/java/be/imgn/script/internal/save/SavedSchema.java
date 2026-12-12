package be.imgn.script.internal.save;

import java.util.List;

/// The `SCHEMA` section of a save as read and checked (milestone 7 design 4.4, V3 to V5): its tables of types,
/// functions, events, codec names and enum classes' script names, each entry referred to by its index.
///
/// @param types the types; two indices are equal exactly when the types are (FMT6)
/// @param functions the function identities
/// @param events the events
/// @param codecs the codec names
/// @param enumClasses the script names of the declared enum classes whose constants the Java table holds
public record SavedSchema(
        List<SavedType> types,
        List<SavedFunctionEntry> functions,
        List<SavedEvent> events,
        List<String> codecs,
        List<String> enumClasses) {

    public SavedSchema {
        types = List.copyOf(types);
        functions = List.copyOf(functions);
        events = List.copyOf(events);
        codecs = List.copyOf(codecs);
        enumClasses = List.copyOf(enumClasses);
    }

    /// Returns the type of index `index`.
    public SavedType type(int index) {
        return types.get(index);
    }
}
