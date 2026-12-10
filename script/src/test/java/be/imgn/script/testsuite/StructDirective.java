package be.imgn.script.testsuite;

import be.imgn.script.Engine;
import org.jspecify.annotations.Nullable;

/// How an engine declares a fixture record as a struct (milestone 4 design 13.1): an entry of the standard list of
/// [FixtureClasses], or a `// setup: struct RECORD [as NAME]` or `// setup: record RECORD as STRUCT` directive,
/// which replaces the record's standard declaration in the file's engine.
///
/// @param line the 1-based line of the directive, or 0 for a standard declaration
/// @param record the fixture record
/// @param mapping whether it maps the record to an existing struct (`mapRecord`) rather than declaring one
/// @param name the struct's script name, or `null` for the record's simple name, when it declares a struct; the
///     target struct when it maps the record
record StructDirective(
        int line,
        Class<? extends Record> record,
        boolean mapping,
        @Nullable String name) {

    /// Returns the standard declaration of `record` as a struct of its simple name.
    static StructDirective struct(Class<? extends Record> record) {
        return new StructDirective(0, record, false, null);
    }

    /// Returns the standard mapping of `record` to the struct `target`.
    static StructDirective mapping(Class<? extends Record> record, String target) {
        return new StructDirective(0, record, true, target);
    }

    /// Declares or maps the record on `builder`.
    void declare(Engine.Builder builder) {
        if (mapping) {
            builder.mapRecord(record, requireName());
        } else if (name == null) {
            builder.declareStruct(record);
        } else {
            builder.declareStruct(record, name);
        }
    }

    private String requireName() {
        if (name == null) {
            throw new IllegalStateException("a mapping names its target struct");
        }
        return name;
    }
}
