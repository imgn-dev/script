package be.imgn.script.internal.codegen;

import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.CodeBuilder;

/// What every emitter of one method shares: the code builder, and the source line the code being emitted belongs to.
final class EmissionContext {

    private static final int NO_LINE = -1;

    private final CodeBuilder code;
    private final SourceText source;
    private int currentLine = NO_LINE;

    EmissionContext(CodeBuilder code, SourceText source) {
        this.code = code;
        this.source = source;
    }

    CodeBuilder code() {
        return code;
    }

    /// Attributes the code emitted from now on to the line where `span` starts, adding a `LineNumberTable` entry if
    /// the line changes. Called at each statement, before each call and right before each operation that can trap,
    /// so that a trap reports the line of the operator that caused it and a call the line it is written on.
    void markLine(SourceSpan span) {
        var line = source.lineOf(span.start());
        if (line != currentLine) {
            code.lineNumber(line);
            currentLine = line;
        }
    }
}
