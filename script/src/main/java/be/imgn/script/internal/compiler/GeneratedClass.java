package be.imgn.script.internal.compiler;

import be.imgn.script.internal.syntax.SourceText;
import org.jspecify.annotations.Nullable;

/// One class file produced by the compiler, with the source its code was compiled from, whose offsets its
/// `CharacterRangeTable` records (`docs/design/05-06-traps.md` 5.6).
public final class GeneratedClass {

    private final String binaryName;
    private final byte[] classBytes;
    private final @Nullable SourceText source;

    /// Creates a class of no script source: a unit the runtime generates, such as an adapter or a bridge.
    public GeneratedClass(String binaryName, byte[] classBytes) {
        this(binaryName, classBytes, null);
    }

    public GeneratedClass(String binaryName, byte[] classBytes, @Nullable SourceText source) {
        this.binaryName = binaryName;
        this.classBytes = classBytes.clone();
        this.source = source;
    }

    public String binaryName() {
        return binaryName;
    }

    /// Returns a copy of the class file's bytes.
    public byte[] classBytes() {
        return classBytes.clone();
    }

    /// Returns the source of a module's or a snippet's class, `null` for a class of no script source.
    public @Nullable SourceText source() {
        return source;
    }
}
