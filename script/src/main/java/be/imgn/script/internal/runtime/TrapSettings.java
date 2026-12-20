package be.imgn.script.internal.runtime;

import java.util.Set;

/// How the traps of an engine's units are made (`docs/design/05-06-traps.md` 5.6), which a unit's loader holds for
/// the traps its code raises.
///
/// @param plainMessages the exception types whose traps read their message alone
///     (`Engine.Builder.plainTrapMessages`)
/// @param light whether the traps have no Java stack trace (`Engine.Builder.lightTraps`)
public record TrapSettings(Set<Class<? extends RuntimeException>> plainMessages, boolean light) {

    /// The settings of a trap without a script frame, or of a unit of no engine's: no plain messages, and a Java
    /// stack trace.
    public static final TrapSettings DEFAULT = new TrapSettings(Set.of(), false);
}
