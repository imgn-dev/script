package be.imgn.script.internal.java;

import java.lang.reflect.Member;

/// A member of a declared class that scripts can use (milestone 3 design 2.1): a constructor, a method or a field.
///
/// Its [#declaringClass()] is the declared class that declares it, which generated code names as the owner of
/// the member reference (design 7.1); it may be a supertype of the class whose model lists the member.
public sealed interface JavaMember permits JavaMethod, JavaField {

    /// Returns the declared class that declares the member.
    DeclaredClass declaringClass();

    /// Returns the member's Java name: `<init>` for a constructor.
    String name();

    /// Returns whether the member is static.
    boolean isStatic();

    /// Returns the Java member it stands for, which a host names in its declaration.
    Member member();

    /// Returns whether the declaring class is an interface, so that a call is `invokeinterface`, or a static
    /// call has the interface flag.
    default boolean ownerIsInterface() {
        return declaringClass().javaClass().isInterface();
    }
}
