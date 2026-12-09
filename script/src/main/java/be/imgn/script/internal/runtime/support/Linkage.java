package be.imgn.script.internal.runtime.support;

import java.lang.invoke.MethodHandles;

/// The bootstrap of the dynamic constants through which generated code reaches VM state (DESIGN.md 5.2).
///
/// A script class loads a linkage object with `ldc` of a dynamic constant whose bootstrap is [#entry]; the JVM calls
/// it once, and afterwards the JIT treats the result as a constant.
public final class Linkage {

    private Linkage() {}

    /// Returns entry `index` of the linkage table of the calling class's loader.
    ///
    /// @param lookup the lookup of the script class that loads the constant
    /// @param name the constant's name, unused (it only documents the constant in the class file)
    /// @param type the constant's type
    /// @param index the position of the entry in the linkage table
    public static Object entry(MethodHandles.Lookup lookup, String name, Class<?> type, int index) {
        if (!(lookup.lookupClass().getClassLoader() instanceof LinkageProvider provider)) {
            throw new IllegalStateException(
                    "not a script class: ".concat(lookup.lookupClass().getName()));
        }
        return type.cast(provider.linkageEntry(index));
    }
}
