package be.imgn.script.internal.java;

import java.lang.constant.ClassDesc;

/// The type of a value that crosses the boundary with Java: a parameter or result of a visible method or
/// constructor, or the type of a visible field (milestone 3 design 2.4, 5.1).
///
/// [#javaClass()] is the erased Java type, which the member's descriptor names. A value coming from Java (a
/// result, a field read) is seen as the type each kind states; a value going to Java (an argument, a field write)
/// must be of a Java class assignable to [#javaClass()].
public sealed interface JavaValueType {

    /// Returns the erased Java type.
    Class<?> javaClass();

    /// Returns whether the value may be `null`; never for a primitive.
    boolean nullable();

    /// Returns the descriptor of the erased Java type.
    default ClassDesc descriptor() {
        return javaClass().describeConstable().orElseThrow();
    }

    /// A Java primitive type, or `void` for a method without a result.
    ///
    /// @param javaClass the primitive class, such as `int.class` or `void.class`
    record Primitive(Class<?> javaClass) implements JavaValueType {

        @Override
        public boolean nullable() {
            return false;
        }
    }

    /// [String], the script type `string`.
    ///
    /// @param nullable whether the value may be `null`
    record JavaString(boolean nullable) implements JavaValueType {

        @Override
        public Class<?> javaClass() {
            return String.class;
        }
    }

    /// A class declared on the engine.
    ///
    /// @param declaredClass the declared class
    /// @param nullable whether the value may be `null`
    record Declared(DeclaredClass declaredClass, boolean nullable) implements JavaValueType {

        @Override
        public Class<?> javaClass() {
            return declaredClass.javaClass();
        }
    }

    /// A record declared or mapped as a struct (milestone 4 design 8.2): never a declared class, nor seen as a
    /// declared supertype or as opaque, even when a sealed declared type permits it.
    ///
    /// @param record the record and the struct it stands for
    /// @param nullable whether the value may be `null`
    record StructRecord(be.imgn.script.internal.java.StructRecord record, boolean nullable) implements JavaValueType {

        @Override
        public Class<?> javaClass() {
            return record.record();
        }
    }

    /// A class that is not declared and has a declared supertype: a value coming from Java is seen as that
    /// supertype, the first declared class on the superclass chain, else the first declared interface found
    /// breadth first.
    ///
    /// @param javaClass the undeclared class, which may be inaccessible to script code
    /// @param declaredSupertype the declared supertype the value is seen as
    /// @param nullable whether the value may be `null`
    record SeenAsDeclared(Class<?> javaClass, DeclaredClass declaredSupertype, boolean nullable)
            implements JavaValueType {}

    /// A class that is not declared and has no declared supertype, or an array type: a value coming from Java is
    /// opaque, of the type [#opaqueClass()], which is `javaClass` when script code can access it, else the
    /// nearest accessible class on its superclass chain ([Object] for an inaccessible array type).
    ///
    /// @param javaClass the undeclared class or array type
    /// @param opaqueClass the class of the opaque type, a boundary type or an array of one or of a primitive
    /// @param nullable whether the value may be `null`
    record Opaque(Class<?> javaClass, Class<?> opaqueClass, boolean nullable) implements JavaValueType {}
}
