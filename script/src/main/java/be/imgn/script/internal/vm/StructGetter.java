package be.imgn.script.internal.vm;

/// Reads a global variable of a struct type as a new instance of its record (milestone 4 design 8.3): the method
/// `get$host` of the variable's bridge unit, through a proxy of this fixed shape, whatever the record, so that the
/// host's first read of any struct global links nothing the warm-up has not linked.
@FunctionalInterface
public interface StructGetter {

    /// Returns a new record built from the variable's cells.
    Object get();
}
