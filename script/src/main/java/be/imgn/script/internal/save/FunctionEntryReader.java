package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Limits;
import java.util.ArrayList;
import java.util.List;

/// Reads and checks one function entry of a save's schema (milestone 7 design 4.4, V3, V11): its kind, module,
/// name, enclosing function, ordinal, fingerprint, function type, and a lambda's captures or a handler's body
/// fingerprint. Only a lambda has an enclosing function, which comes earlier in the table, is of its module and is
/// no global path, and a chain of enclosing lambdas is at most [Limits#MAX_SOURCE_NESTING] long, as the parser
/// nests lambdas; only a lambda declares captures, with distinct names.
final class FunctionEntryReader {

    /// The fewest bytes of a capture: its name and its type.
    private static final int CAPTURE_BYTES = 2;

    private final SaveInput input;
    private final List<SavedType> types;
    private final List<SavedFunctionEntry> earlier;

    /// The number of lambdas each entry is, with the lambdas enclosing it: 0 for any other kind.
    private final int[] lambdaDepths;

    /// The format version of the save: version 1 has no coroutine function.
    private final int version;

    /// Creates the reader of an entry of a table whose types are `types`, whose earlier entries are `earlier` and
    /// whose entries' lambda depths go to `lambdaDepths`, in a save of format `version`.
    FunctionEntryReader(
            SaveInput input, List<SavedType> types, List<SavedFunctionEntry> earlier, int[] lambdaDepths, int version) {
        this.input = input;
        this.types = types;
        this.earlier = earlier;
        this.lambdaDepths = lambdaDepths;
        this.version = version;
    }

    /// Reads the entry of index `index`.
    SavedFunctionEntry read(int index) {
        var offset = input.position();
        var kind = input.readByte();
        var lastKind =
                version == SaveFormat.VERSION_1 ? SaveFormat.FUNCTION_GLOBAL_PATH : SaveFormat.FUNCTION_COROUTINE;
        if (kind > lastKind) {
            throw input.failure(offset, "unknown function kind " + kind);
        }
        var module = input.readString("a module name");
        var name = input.readString("a function name");
        var enclosing = readEnclosing(index, kind, module);
        var ordinalOffset = input.position();
        var ordinal = input.readVarint();
        if (ordinal > Integer.MAX_VALUE) {
            throw input.failure(ordinalOffset, "an ordinal of " + ordinal + " is above the maximum");
        }
        if (kind == SaveFormat.FUNCTION_COROUTINE && ordinal != 0) {
            throw input.failure(ordinalOffset, "a coroutine function has the ordinal " + ordinal + ", not 0");
        }
        var fingerprint = input.readLong();
        var typeOffset = input.position();
        var type = input.readIndex(types.size(), "type");
        if (!(types.get(type) instanceof SavedType.Function)) {
            throw input.failure(typeOffset, "the type of a function is " + SavedTypeNames.nameOf(types, type));
        }
        var captures = kind == SaveFormat.FUNCTION_LAMBDA ? readCaptures() : List.<SavedFunctionEntry.Capture>of();
        var bodyFingerprint = kind == SaveFormat.FUNCTION_HANDLER ? input.readLong() : 0L;
        var coroutine = kind == SaveFormat.FUNCTION_COROUTINE
                ? new CoroutineEntryReader(input, types, version).read(offset, (SavedType.Function) types.get(type))
                : null;
        return new SavedFunctionEntry(
                kind, module, name, enclosing, (int) ordinal, fingerprint, type, captures, bodyFingerprint, coroutine);
    }

    private int readEnclosing(int index, int kind, String module) {
        var offset = input.position();
        var reference = input.readVarint();
        if (reference == 0) {
            if (kind == SaveFormat.FUNCTION_LAMBDA) {
                throw input.failure(offset, "a lambda without an enclosing function");
            }
            return SavedFunctionEntry.NO_ENCLOSING;
        }
        if (kind != SaveFormat.FUNCTION_LAMBDA) {
            throw input.failure(offset, "only a lambda has an enclosing function");
        }
        var enclosing = reference - 1;
        if (enclosing >= index) {
            throw input.failure(
                    offset, "the enclosing function " + enclosing + " does not come before function " + index);
        }
        var depth = lambdaDepths[(int) enclosing] + 1;
        if (depth > Limits.MAX_SOURCE_NESTING) {
            throw input.failure(
                    offset, "lambdas nest " + depth + " deep; the parser nests at most " + Limits.MAX_SOURCE_NESTING);
        }
        lambdaDepths[index] = depth;
        var enclosingEntry = earlier.get((int) enclosing);
        if (enclosingEntry.kind() == SaveFormat.FUNCTION_GLOBAL_PATH) {
            throw input.failure(offset, "a global path cannot enclose a lambda");
        }
        if (!enclosingEntry.module().equals(module)) {
            throw input.failure(
                    offset,
                    "a lambda of module " + BoundedText.quoted(module) + " in a function of module "
                            + BoundedText.quoted(enclosingEntry.module()));
        }
        return (int) enclosing;
    }

    private List<SavedFunctionEntry.Capture> readCaptures() {
        var offset = input.position();
        var count = input.readCount(CAPTURE_BYTES, "captures");
        var captures = new ArrayList<SavedFunctionEntry.Capture>(count);
        for (var index = 0; index < count; index++) {
            var name = input.readString("a capture name");
            captures.add(new SavedFunctionEntry.Capture(name, input.readIndex(types.size(), "type")));
        }
        var repeated = IndexSort.firstRepeatedName(captures, SavedFunctionEntry.Capture::name);
        if (repeated >= 0) {
            throw input.failure(
                    offset,
                    "the capture " + BoundedText.quoted(captures.get(repeated).name()) + " appears twice");
        }
        return captures;
    }
}
