package be.imgn.script.internal.vm;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// What the host tells of one of its definitions, or of one of its engine's, besides what scripts compile against:
/// what `VmDefinitions` lists, never part of compilation, never saved.
///
/// @param text the description, `null` if the host gave none
/// @param parameterNames the names of a host function's parameters, in order, `null` if they are not known: given
///     by the host, or those of its host interface's method compiled with `-parameters`
public record HostDescription(
        @Nullable String text, @Nullable List<String> parameterNames) {

    public HostDescription {
        parameterNames = parameterNames == null ? null : List.copyOf(parameterNames);
    }

    /// Returns whether it tells nothing.
    boolean isEmpty() {
        return text == null && parameterNames == null;
    }
}
