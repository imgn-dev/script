package be.imgn.script.internal.vm;

/// Writes a global variable of a struct type from an instance of its record (milestone 4 design 8.3): the method
/// `set$host` of the variable's bridge unit, through a proxy of this fixed shape, whatever the record.
@FunctionalInterface
public interface StructSetter {

    /// Calls every accessor of `value`, an instance of the variable's record, then writes every cell of the
    /// variable; an exception of an accessor propagates unchanged, before any cell is written.
    void set(Object value);
}
