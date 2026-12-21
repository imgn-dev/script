package be.imgn.script.internal.runtime.support;

import be.imgn.script.internal.java.HostLookups;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;

/// The bootstraps through which generated code reaches VM state (`docs/design/05-02-generated-code-and-vm-state.md`
/// 5.2).
///
/// A script class loads a linkage object with `ldc` of a dynamic constant whose bootstrap is [#entry], and calls a
/// host function with an `invokedynamic` whose bootstrap is [#callSite], and reaches a type the host opened through a
/// lookup with an `invokedynamic` whose bootstrap is [#hostMember]; the JVM calls the bootstrap once per
/// `invokedynamic` instruction, and afterwards the JIT treats the result as a constant. Each `invokedynamic` stands in
/// a method of
/// its own, which the class's `$link` method calls to link it ahead of its first run, with default arguments, while
/// the call site it links to has an empty target (`docs/design/05-20-allocation-and-preparation.md` 5.20.4); so a
/// call instruction always links to a [MutableCallSite]: the linkage entry itself if it is one, else a call site of
/// the unit's own ([LinkageProvider#ownCallSite(MethodHandle)]). `$link` links each `invokeExact` of the class
/// through a handle of [#emptyHandle].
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

    /// Returns the call site of the call instruction of type `type` whose entry `index` of the linkage table of the
    /// calling class's loader is a call site: the call site of a host function (milestone 2 design 3.3), which
    /// several call instructions of a unit may share. It is that call site if it is mutable and has the type
    /// `type`, and otherwise a call site of the unit's own whose target is its target.
    ///
    /// A call site whose type names a type the host opened through a lookup, which generated code holds as
    /// [Object] (design 5.15), is called through its dynamic invoker, adapted to `type`: it follows the call site's
    /// target as the call site itself does.
    ///
    /// @param lookup the lookup of the script class that calls the function
    /// @param name the instruction's name, unused (it only documents the call in the class file)
    /// @param type the type of the call instruction
    /// @param index the position of the entry in the linkage table
    /// @throws IllegalStateException if the entry's type is not `type`, nor the type `type` erases
    public static CallSite callSite(MethodHandles.Lookup lookup, String name, MethodType type, int index) {
        var provider = providerOf(lookup);
        var callSite = (CallSite) provider.linkageEntry(index);
        if (callSite.type().equals(type)) {
            return callSite instanceof MutableCallSite ? callSite : provider.ownCallSite(callSite.getTarget());
        }
        if (type.equals(HostLookups.carrierType(callSite.type()))) {
            return provider.ownCallSite(callSite.dynamicInvoker().asType(type));
        }
        throw new IllegalStateException("the call site of '"
                .concat(name)
                .concat("' has the type ")
                .concat(callSite.type().toString())
                .concat(", not ")
                .concat(type.toString()));
    }

    /// Returns the call site of a member of a type the host opened through a lookup (design 5.15), or of a member
    /// whose signature names such a type: a call site of the unit's own whose target is the member's handle,
    /// adapted to the types generated code holds ([HostLookups#target]).
    ///
    /// @param lookup the lookup of the script class that reaches the member
    /// @param name the instruction's name, unused (it only documents the call in the class file)
    /// @param type the type of the call instruction
    /// @param kind the member's reference kind ([java.lang.invoke.MethodHandleInfo]), or [HostLookups#TYPE_TEST]
    /// @param owner the binary name of the class that declares the member
    /// @param member the member's name, `<init>` for a constructor
    /// @param descriptor the member's descriptor, a field's type for a field
    /// @throws ClassNotFoundException if the script class cannot see the owner
    public static CallSite hostMember(
            MethodHandles.Lookup lookup,
            String name,
            MethodType type,
            int kind,
            String owner,
            String member,
            String descriptor)
            throws ClassNotFoundException {
        var target = HostLookups.target(lookup, type, kind, owner, member, descriptor);
        return providerOf(lookup).ownCallSite(target);
    }

    /// Returns a handle of the method type `descriptor` that does nothing and returns the default value of its
    /// return type: what the calling class's `$link` method calls through an `invokeExact` of that type, which
    /// links the class's calls of the type.
    ///
    /// @param lookup the lookup of the script class that loads the constant
    /// @param name the constant's name, unused (it only documents the constant in the class file)
    /// @param type the constant's type, [MethodHandle]
    /// @param descriptor the descriptor of the handle's type, whose classes the script class's loader resolves
    public static MethodHandle emptyHandle(MethodHandles.Lookup lookup, String name, Class<?> type, String descriptor) {
        return MethodHandles.empty(MethodType.fromMethodDescriptorString(
                descriptor, lookup.lookupClass().getClassLoader()));
    }

    private static LinkageProvider providerOf(MethodHandles.Lookup lookup) {
        if (!(lookup.lookupClass().getClassLoader() instanceof LinkageProvider provider)) {
            throw new IllegalStateException(
                    "not a script class: ".concat(lookup.lookupClass().getName()));
        }
        return provider;
    }
}
