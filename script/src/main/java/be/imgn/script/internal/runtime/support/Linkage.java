package be.imgn.script.internal.runtime.support;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/// The bootstraps through which generated code reaches VM state (`docs/design/05-02-generated-code-and-vm-state.md`
/// 5.2).
///
/// A script class loads a linkage object with `ldc` of a dynamic constant whose bootstrap is [#entry], and calls a
/// host function with an `invokedynamic` whose bootstrap is [#callSite]; the JVM calls the bootstrap once per
/// instruction, and afterwards the JIT treats the result as a constant.
///
/// Messages are built with [String#concat(String)]: string concatenation with `+` compiles to `invokedynamic`, which
/// no support class may contain.
public final class Linkage {

    private Linkage() {}

    /// Returns entry `index` of the linkage table of the calling class's loader.
    ///
    /// @param lookup the lookup of the script class that loads the constant
    /// @param name the constant's name, unused (it only documents the constant in the class file)
    /// @param type the constant's type
    /// @param index the position of the entry in the linkage table
    public static Object entry(MethodHandles.Lookup lookup, String name, Class<?> type, int index) {
        return type.cast(providerOf(lookup).linkageEntry(index));
    }

    /// Returns the call site that is entry `index` of the linkage table of the calling class's loader: the call site
    /// of a host function (milestone 2 design 3.3), which several call instructions of a unit may share.
    ///
    /// @param lookup the lookup of the script class that calls the function
    /// @param name the instruction's name, unused (it only documents the call in the class file)
    /// @param type the type of the call instruction
    /// @param index the position of the entry in the linkage table
    /// @throws IllegalStateException if the entry's type is not `type`
    public static CallSite callSite(MethodHandles.Lookup lookup, String name, MethodType type, int index) {
        var callSite = (CallSite) providerOf(lookup).linkageEntry(index);
        if (!callSite.type().equals(type)) {
            throw new IllegalStateException("the call site of '"
                    .concat(name)
                    .concat("' has the type ")
                    .concat(callSite.type().toString())
                    .concat(", not ")
                    .concat(type.toString()));
        }
        return callSite;
    }

    private static LinkageProvider providerOf(MethodHandles.Lookup lookup) {
        if (!(lookup.lookupClass().getClassLoader() instanceof LinkageProvider provider)) {
            throw new IllegalStateException(
                    "not a script class: ".concat(lookup.lookupClass().getName()));
        }
        return provider;
    }
}
