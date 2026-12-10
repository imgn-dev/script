package be.imgn.script.internal.vm;

/// The host's way into a global variable of a struct type (milestone 4 design 8.3): the two methods of the
/// variable's bridge unit, a generated unit whose linkage table holds the variable's cells. The entry of the
/// variable holds the bridge, and nothing else references the unit, so that it unloads once the entry is retired.
///
/// @param getter reads the variable as a new record
/// @param setter writes the variable from a record
public record StructBridge(StructGetter getter, StructSetter setter) {}
