package be.imgn.script.internal.java;

import be.imgn.script.internal.semantics.StructSymbol;
import java.lang.reflect.RecordComponent;
import java.util.List;

/// A Java record that stands for a struct at the Java boundary (milestone 4 design 8.1): a value of the struct
/// crosses as an instance of the record, its fields as the record's components, in order.
///
/// @param record the record class
/// @param struct the struct it stands for: an engine struct type, a built-in vector type or `quat`
/// @param components the record's components, which match the struct's fields in name, order and type
public record StructRecord(Class<? extends Record> record, StructSymbol struct, List<RecordComponent> components) {

    public StructRecord {
        components = List.copyOf(components);
    }
}
