package be.imgn.script.internal.save;

import java.util.List;

/// The `SCHEMA` section of a save as read and checked (milestone 7 design 4.4, V3 to V5): its tables of types,
/// functions, events, codec names and enum classes' script names, each entry referred to by its index, and the number
/// of coroutines it saves.
///
/// @param types the types; two indices are equal exactly when the types are (FMT6)
/// @param functions the function identities
/// @param events the events
/// @param codecs the codec names
/// @param enumClasses the script names of the declared enum classes whose constants the Java table holds
/// @param coroutineCount the number of entries of `COROUTINES` (milestone 10 design 6.1); 0 in version 1
public record SavedSchema(
        List<SavedType> types,
        List<SavedFunctionEntry> functions,
        List<SavedEvent> events,
        List<String> codecs,
        List<String> enumClasses,
        int coroutineCount) {

    public SavedSchema {
        types = List.copyOf(types);
        functions = List.copyOf(functions);
        events = List.copyOf(events);
        codecs = List.copyOf(codecs);
        enumClasses = List.copyOf(enumClasses);
    }

    /// Creates a schema without coroutines.
    public SavedSchema(
            List<SavedType> types,
            List<SavedFunctionEntry> functions,
            List<SavedEvent> events,
            List<String> codecs,
            List<String> enumClasses) {
        this(types, functions, events, codecs, enumClasses, 0);
    }

    /// Returns the type of index `index`.
    public SavedType type(int index) {
        return types.get(index);
    }
}
