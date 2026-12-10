package be.imgn.script.internal.java;

import be.imgn.script.internal.java.DeclarableClasses.ExportCheck;

/// A record that an engine builder declares as a struct, or maps to an existing struct (milestone 4 design 8.1):
/// what `declareStruct` and `mapRecord` state, checked when the engine is built.
///
/// @param record the record class
/// @param kind whether it declares a struct or maps the record to one
/// @param name the struct's script name for a [Kind#STRUCT], the target struct's name for a [Kind#MAPPING]
/// @param exportCheck which packages the check of the record's class requires to be exported: every one, except
///     for the engine of the runtime warm-up, whose record lies in the runtime library's package
public record StructDeclaration(Class<? extends Record> record, Kind kind, String name, ExportCheck exportCheck) {

    /// Creates the declaration of a record whose package must be exported, as every host's must.
    public StructDeclaration(Class<? extends Record> record, Kind kind, String name) {
        this(record, kind, name, ExportCheck.EVERY_CLASS);
    }

    /// What a declaration does with its record.
    public enum Kind {

        /// It declares an engine struct type of the record's components, whose primary record it is.
        STRUCT,

        /// It maps the record to an existing struct: a built-in vector type, `quat`, or a declared struct.
        MAPPING
    }
}
