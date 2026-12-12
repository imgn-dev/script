/// Matching a save to the current code (milestone 7 design 9): the matcher of modules, variables, host
/// variables, types, functions, events, codecs and host arrays, which asks a migration hook for every mismatch;
/// the conversion plans from saved types to current ones; and the building of the save's state into
/// [DetachedState], detached from any VM, through those plans.
@NullMarked
package be.imgn.script.internal.save.evolution;

import org.jspecify.annotations.NullMarked;
