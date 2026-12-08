package be.imgn.script.internal.compiler;

/// One class file produced by the compiler.
public final class GeneratedClass {

    private final String binaryName;
    private final byte[] classBytes;

    public GeneratedClass(String binaryName, byte[] classBytes) {
        this.binaryName = binaryName;
        this.classBytes = classBytes.clone();
    }

    public String binaryName() {
        return binaryName;
    }

    /// Returns a copy of the class file's bytes.
    public byte[] classBytes() {
        return classBytes.clone();
    }
}
