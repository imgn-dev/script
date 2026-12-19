package be.imgn.script.internal.runtime;

import be.imgn.script.SourceLocation;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.CharacterRangeInfo;
import java.lang.classfile.instruction.CharacterRange;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/// The positions of the code of a module's or a snippet's unit (`docs/design/05-06-traps.md` 5.6): turns where a
/// frame of its code stands, a method and a bytecode index, into the span of the statement or expression there.
///
/// The emitter records each statement and each expression that can trap in its method's `CharacterRangeTable`, as
/// the source offsets of its span over the range of its code. Nothing is read until a trap's stack is: the ranges
/// of a method are read from the class bytes the first time one of its frames is resolved, then kept.
public final class UnitPositions {

    private final SourceText source;
    private final List<GeneratedClass> classes;

    /// The ranges of each method resolved so far, by class, method name and descriptor.
    private final Map<String, List<CharacterRangeInfo>> ranges = new ConcurrentHashMap<>();

    private UnitPositions(SourceText source, List<GeneratedClass> classes) {
        this.source = source;
        this.classes = classes;
    }

    /// Returns the positions of the unit of `classes`, or `null` if they have no script source: a unit the runtime
    /// generates.
    static @Nullable UnitPositions of(List<GeneratedClass> classes) {
        for (var generated : classes) {
            var source = generated.source();
            if (source != null) {
                return new UnitPositions(source, List.copyOf(classes));
            }
        }
        return null;
    }

    /// Returns the name of the unit's source.
    String sourceName() {
        return source.name();
    }

    /// Returns the text of the 1-based `line` of the source, without its terminator.
    String lineText(int line) {
        return source.lineText(line);
    }

    /// Returns the position of a frame of the method `methodName` of the class `className`, whose descriptor is
    /// `descriptor` (`null` for the first method of that name), standing at the bytecode index `bci` (`-1` when it
    /// is not known, in a stack trace element) on the line `line`:
    ///
    /// - the innermost range of the method that holds `bci`;
    /// - otherwise the ranges of the method that start on `line`: the calls among them if there are any, which a
    ///   frame that is not the innermost stands at, from the start of the first to the end of the last;
    /// - otherwise the line, from its first character that is not a space to its last;
    /// - `null` if the source has no such line.
    @Nullable
    SourceLocation locate(String className, String methodName, @Nullable String descriptor, int bci, int line) {
        if (line < 1 || line > source.lineOf(source.length())) {
            return null;
        }
        var methodRanges = ranges.computeIfAbsent(
                className + ' ' + methodName + ' ' + descriptor, _ -> read(className, methodName, descriptor));
        CharacterRangeInfo innermost = null;
        for (var range : methodRanges) {
            if (range.startPc() <= bci
                    && bci <= range.endPc()
                    && (innermost == null
                            || range.endPc() - range.startPc() < innermost.endPc() - innermost.startPc())) {
                innermost = range;
            }
        }
        if (innermost != null) {
            return locationOf(innermost.characterRangeStart(), innermost.characterRangeEnd());
        }
        var calls = onLine(methodRanges, line, CharacterRange.FLAG_INVOKE);
        var onLine = calls != null ? calls : onLine(methodRanges, line, 0);
        return onLine != null ? onLine : lineLocation(line);
    }

    /// Returns the span from the start of the first to the end of the last of `methodRanges` that start on `line`
    /// and have every flag of `flags`, `null` if none does.
    private @Nullable SourceLocation onLine(List<CharacterRangeInfo> methodRanges, int line, int flags) {
        var start = Integer.MAX_VALUE;
        var end = -1;
        for (var range : methodRanges) {
            if ((range.flags() & flags) == flags && source.lineOf(range.characterRangeStart()) == line) {
                start = Math.min(start, range.characterRangeStart());
                end = Math.max(end, range.characterRangeEnd());
            }
        }
        return end < 0 ? null : locationOf(start, end);
    }

    /// Returns the span of the line `line`, from its first character that is not a space to its last.
    private SourceLocation lineLocation(int line) {
        var lineStart = source.offsetOf(line, 1);
        var text = lineText(line);
        var trimmed = text.strip();
        var indent = trimmed.isEmpty() ? 0 : text.indexOf(trimmed);
        return locationOf(lineStart + indent, lineStart + indent + trimmed.length());
    }

    private SourceLocation locationOf(int start, int end) {
        return source.locationOf(new SourceSpan(start, end));
    }

    /// Reads the ranges of the method from its class's bytes.
    private List<CharacterRangeInfo> read(String className, String methodName, @Nullable String descriptor) {
        for (var generated : classes) {
            if (!generated.binaryName().equals(className)) {
                continue;
            }
            for (var method : ClassFile.of().parse(generated.classBytes()).methods()) {
                if (method.methodName().equalsString(methodName)
                        && (descriptor == null || method.methodType().equalsString(descriptor))) {
                    return method.findAttribute(Attributes.code())
                            .flatMap(code -> code.findAttribute(Attributes.characterRangeTable()))
                            .map(table -> List.copyOf(table.characterRangeTable()))
                            .orElse(List.of());
                }
            }
        }
        return List.of();
    }
}
