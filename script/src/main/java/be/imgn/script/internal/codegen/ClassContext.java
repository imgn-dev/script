package be.imgn.script.internal.codegen;

import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import org.jspecify.annotations.Nullable;

/// What every method of the class being generated shares.
///
/// @param moduleName the module's name, which the identities of its lambdas name (milestone 6 design 1.6)
/// @param source the module's source, for line numbers
/// @param moduleClass the class being generated, which declares the module's methods
/// @param linkage the unit's linkage list, numbered across all its methods
/// @param descriptors the method types of the module's functions
/// @param collectionHelpers the helpers of the collection types the unit uses, numbered across all its methods
/// @param metering the metering of the unit in a metered compile (milestone 8 design 4.2); `null` in an
/// unmetered one
/// @param scopeModule the module whose scope a console snippet is compiled in (milestone 9 design 5.2), whose
///     functions it calls through the console's call sites and whose variables are cells of that module; `null`
///     for a module and a global-scope snippet
record ClassContext(
        String moduleName,
        SourceText source,
        ClassDesc moduleClass,
        LinkageTable linkage,
        MethodDescriptors descriptors,
        CollectionHelpers collectionHelpers,
        @Nullable MeteringPlan metering,
        @Nullable String scopeModule) {

    /// Returns the emission context of a new method whose code `code` builds; its locals start at slot 0, since every
    /// method is static.
    EmissionContext newMethodContext(CodeBuilder code) {
        return new EmissionContext(code, this, 0);
    }

    /// Returns the context of a method whose code `code` builds and whose parameters take the slots before
    /// `firstFreeSlot`.
    EmissionContext newMethodContext(CodeBuilder code, int firstFreeSlot) {
        return new EmissionContext(code, this, firstFreeSlot);
    }
}
