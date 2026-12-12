package be.imgn.script.internal.save;

import java.util.List;

/// An event of a save's schema (milestone 7 design 4.4): its path and its parameter types. Its handlers are of the
/// function type of those parameters, without a result.
///
/// @param path the event's path
/// @param parameterTypes the indices of its parameter types
public record SavedEvent(String path, List<Integer> parameterTypes) {

    public SavedEvent {
        parameterTypes = List.copyOf(parameterTypes);
    }
}
