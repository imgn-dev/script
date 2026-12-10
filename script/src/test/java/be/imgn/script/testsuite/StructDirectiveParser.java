package be.imgn.script.testsuite;

import java.util.regex.Pattern;

/// Reads the directives that declare a fixture record as a struct in the file's engine (milestone 4 design 13.1):
/// `setup: struct RECORD [as NAME]`, which declares it as a struct of its simple name or of `NAME`, and `setup:
/// record RECORD as STRUCT`, which maps it to the existing struct `STRUCT`. The record is one the engines declare
/// or map as a struct ([FixtureClasses#structs()]); the names are checked by the engine.
final class StructDirectiveParser {

    private static final Pattern STRUCT = Pattern.compile("^setup: struct (\\S+)(?: as (\\S+))?$");
    private static final Pattern RECORD = Pattern.compile("^setup: record (\\S+) as (\\S+)$");

    private StructDirectiveParser() {}

    /// Returns whether `comment`, the text after `//`, is a `setup: struct` or `setup: record` directive.
    static boolean isStructDirective(String comment) {
        return comment.startsWith("setup: struct ") || comment.startsWith("setup: record ");
    }

    /// Parses the struct directive `comment`, the text after `//`, on line `line`.
    ///
    /// @throws TestScriptException if it is not a valid struct directive
    static StructDirective parse(String comment, int line) {
        var text = comment.stripTrailing();
        var struct = STRUCT.matcher(text);
        if (struct.matches()) {
            return new StructDirective(line, recordNamed(struct.group(1), line), false, struct.group(2));
        }
        var record = RECORD.matcher(text);
        if (record.matches()) {
            return new StructDirective(line, recordNamed(record.group(1), line), true, record.group(2));
        }
        throw new TestScriptException("line " + line + ": malformed setup struct directive; write '// setup: struct "
                + "RECORD [as NAME]' or '// setup: record RECORD as STRUCT': // " + comment);
    }

    private static Class<? extends Record> recordNamed(String name, int line) {
        var record = FixtureClasses.structRecord(name);
        if (record == null) {
            throw new TestScriptException("line " + line + ": unknown fixture record '" + name + "'");
        }
        return record;
    }
}
