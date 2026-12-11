package be.imgn.script.internal.codegen;

import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;

/// What every method of the class being generated shares.
///
/// @param source the module's source, for line numbers
/// @param moduleClass the class being generated, which declares the module's methods
/// @param linkage the unit's linkage list, numbered across all its methods
/// @param descriptors the method types of the module's functions
/// @param collectionHelpers the helpers of the collection types the unit uses, numbered across all its methods
record ClassContext(
        SourceText source,
        ClassDesc moduleClass,
        LinkageTable linkage,
        MethodDescriptors descriptors,
        CollectionHelpers collectionHelpers) {

    /// Returns the emission context of a new method whose code `code` builds; its locals start at slot 0, since every
    /// method is static.
    EmissionContext newMethodContext(CodeBuilder code) {
        return new EmissionContext(code, source, moduleClass, linkage, descriptors, collectionHelpers, 0);
    }
}
