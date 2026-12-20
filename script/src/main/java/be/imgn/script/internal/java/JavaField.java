package be.imgn.script.internal.java;

import java.lang.constant.ClassDesc;
import java.lang.reflect.Field;

/// A visible field of a declared class (milestone 3 design 2.1).
///
/// @param declaringClass the declared class that declares it
/// @param name its name
/// @param isStatic whether it is static
/// @param type its type, erased, with its nullness: read with the result mapping, written with the parameter
///     mapping (design 2.4)
/// @param writability whether scripts may assign it, and if not, why
/// @param member the field
public record JavaField(
        DeclaredClass declaringClass,
        String name,
        boolean isStatic,
        JavaValueType type,
        Writability writability,
        Field member)
        implements JavaMember {

    /// Returns the erased descriptor, which a reference to the field names.
    public ClassDesc descriptor() {
        return type.descriptor();
    }

    /// Returns whether scripts may assign the field.
    public boolean writable() {
        return writability == Writability.WRITABLE;
    }

    /// Whether scripts may assign a field, and if not, why: the two reasons have their own diagnostics (plan
    /// amendment 13).
    public enum Writability {

        /// Scripts may assign it.
        WRITABLE,

        /// It is `final`.
        FINAL,

        /// It is read-only to scripts: its generic type is unsafe (design 2.1), or its type is not accessible to
        /// script code (design 2.4).
        READ_ONLY
    }
}
