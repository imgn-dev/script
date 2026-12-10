package be.imgn.script.internal.java;

import be.imgn.script.internal.runtime.CompilerRuntime;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The class hierarchy the Class-File API sees when it computes and verifies the stack map frames of an engine's
/// generated classes (milestone 3 design 8.1): restricted to the classes generated code may name, so that a frame
/// where two paths meet never names an undeclared class.
///
/// It describes the compiler-runtime operand classes, [Exception] and [Throwable] (handler frames and `athrow`),
/// the declared classes, the struct records (milestone 4 design 8.4) and the boundary types, built from their `Class`
/// objects. The superclass of each is its nearest superclass among them, else [Object]: a real supertype, so the
/// JVM's verifier, which uses the real hierarchy, accepts every frame. Interfaces are reported as interfaces, which
/// the API merges to [Object]. Any other class is unknown, and fails the compilation: the resolver never falls back
/// to looking classes up.
final class StackMapHierarchy {

    private final ClassHierarchyResolver resolver;

    /// The restricted superclass of each class described that is not an interface, by class.
    private final Map<ClassDesc, ClassDesc> superclasses;

    private StackMapHierarchy(ClassHierarchyResolver resolver, Map<ClassDesc, ClassDesc> superclasses) {
        this.resolver = resolver;
        this.superclasses = Map.copyOf(superclasses);
    }

    /// Returns the hierarchy of an engine that declares `declaredClasses` (struct records included), whose boundary
    /// types are
    /// `boundaryTypes`.
    static StackMapHierarchy of(Collection<Class<?>> declaredClasses, Collection<Class<?>> boundaryTypes) {
        var described = new LinkedHashSet<Class<?>>(CompilerRuntime.operandClasses());
        described.add(Exception.class);
        described.add(Throwable.class);
        described.addAll(declaredClasses);
        described.addAll(boundaryTypes);
        var interfaces = new ArrayList<ClassDesc>();
        var superclasses = new HashMap<ClassDesc, ClassDesc>();
        for (var type : described) {
            if (type.isInterface()) {
                interfaces.add(describe(type));
            } else if (type != Object.class) {
                superclasses.put(describe(type), describe(restrictedSuperclass(type, described)));
            }
        }
        return new StackMapHierarchy(ClassHierarchyResolver.of(List.copyOf(interfaces), superclasses), superclasses);
    }

    /// Returns the resolver the Class-File API computes and verifies stack map frames with.
    ClassHierarchyResolver resolver() {
        return resolver;
    }

    /// Returns the superclasses of the class `type` in this hierarchy, nearest first and without [Object]; empty
    /// for an interface or a class it does not describe.
    List<ClassDesc> superclassesOf(ClassDesc type) {
        var chain = new ArrayList<ClassDesc>();
        for (var superclass = superclasses.get(type);
                superclass != null && !superclass.equals(ConstantDescs.CD_Object);
                superclass = superclasses.get(superclass)) {
            chain.add(superclass);
        }
        return chain;
    }

    /// Returns the nearest superclass of the class `type` among `described`, or [Object].
    private static Class<?> restrictedSuperclass(Class<?> type, Set<Class<?>> described) {
        for (var superclass = type.getSuperclass(); superclass != null; superclass = superclass.getSuperclass()) {
            if (described.contains(superclass)) {
                return superclass;
            }
        }
        return Object.class;
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }
}
