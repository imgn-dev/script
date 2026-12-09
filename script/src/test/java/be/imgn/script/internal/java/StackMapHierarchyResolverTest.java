package be.imgn.script.internal.java;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.TypeFixtures;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The restricted class hierarchy of [StackMapHierarchy] (milestone 3 design 8.1): each described class's superclass
/// is its nearest described superclass, else `Object`; nothing else is known.
class StackMapHierarchyResolverTest {

    private final StackMapHierarchy hierarchy = StackMapHierarchy.of(
            List.of(
                    TypeFixtures.Named.class,
                    TypeFixtures.Entity.class,
                    TypeFixtures.Hero.class,
                    TypeFixtures.Sibling.class),
            List.of(CharSequence.class));

    private final ClassHierarchyResolver resolver = hierarchy.resolver();

    /// Where a `Hero` and an `Entity` meet, a frame may name `Entity`: the only superclass it may name for `Hero`.
    @Test
    void theSuperclassesOfAClassAreItsChainInTheRestrictedHierarchy() {
        assertThat(hierarchy.superclassesOf(describe(TypeFixtures.Hero.class)))
                .containsExactly(describe(TypeFixtures.Entity.class));
        assertThat(hierarchy.superclassesOf(describe(TypeFixtures.Entity.class)))
                .isEmpty();
        assertThat(hierarchy.superclassesOf(describe(TypeFixtures.Named.class))).isEmpty();
        assertThat(hierarchy.superclassesOf(describe(TypeFixtures.Base.class))).isEmpty();
    }

    @Test
    void aDeclaredClassExtendsItsNearestDeclaredSuperclass() {
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Hero.class)))
                .isEqualTo(ClassHierarchyInfo.ofClass(describe(TypeFixtures.Entity.class)));
    }

    @Test
    void aDeclaredClassWhoseSuperclassesAreUndeclaredExtendsObject() {
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Entity.class)))
                .isEqualTo(ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object));
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Sibling.class)))
                .isEqualTo(ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object));
    }

    @Test
    void interfacesAreInterfaces() {
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Named.class)))
                .isEqualTo(ClassHierarchyInfo.ofInterface());
        assertThat(resolver.getClassInfo(describe(CharSequence.class))).isEqualTo(ClassHierarchyInfo.ofInterface());
    }

    @Test
    void theRuntimeOperandClassesAndTheExceptionTypesAreDescribed() {
        for (var operandClass : CompilerRuntime.operandClasses()) {
            assertThat(resolver.getClassInfo(describe(operandClass)))
                    .as(operandClass.getName())
                    .isNotNull();
        }
        assertThat(resolver.getClassInfo(ConstantDescs.CD_Exception))
                .isEqualTo(ClassHierarchyInfo.ofClass(describe(Throwable.class)));
        assertThat(resolver.getClassInfo(ConstantDescs.CD_Throwable))
                .isEqualTo(ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object));
    }

    @Test
    void undeclaredClassesAreUnknown() {
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Base.class))).isNull();
        assertThat(resolver.getClassInfo(describe(TypeFixtures.Villain.class))).isNull();
        assertThat(resolver.getClassInfo(ClassDesc.of("java.lang.System"))).isNull();
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }
}
