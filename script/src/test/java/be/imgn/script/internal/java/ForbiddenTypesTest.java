package be.imgn.script.internal.java;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.java.DeclarationFixtures.Monster;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import java.lang.constant.ConstantDesc;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.lang.runtime.SwitchBootstraps;
import java.net.URLClassLoader;
import java.util.List;
import org.junit.jupiter.api.Test;

class ForbiddenTypesTest {

    @Test
    void typesLeadingToReflectionClassLoadingOrMethodHandlesAreForbidden() {
        for (var type : List.of(
                Class.class,
                ClassLoader.class,
                URLClassLoader.class,
                Module.class,
                ModuleLayer.class,
                ModuleLayer.Controller.class,
                Package.class,
                StackWalker.class,
                StackWalker.Option.class,
                StackWalker.StackFrame.class,
                Method.class,
                MethodHandle.class,
                ConstantDesc.class,
                SwitchBootstraps.class)) {
            assertThat(ForbiddenTypes.isForbidden(type)).as(type.getName()).isTrue();
        }
    }

    @Test
    void anArrayIsForbiddenWhenItsElementTypeIs() {
        assertThat(ForbiddenTypes.isForbidden(Class[].class)).isTrue();
        assertThat(ForbiddenTypes.isForbidden(Method[][].class)).isTrue();
        assertThat(ForbiddenTypes.isForbidden(Monster[].class)).isFalse();
        assertThat(ForbiddenTypes.isForbidden(int[].class)).isFalse();
    }

    @Test
    void everythingElseIsTheHostsChoice() {
        for (var type : List.of(
                Object.class, String.class, System.class, Thread.class, Runtime.class, Monster.class, int.class)) {
            assertThat(ForbiddenTypes.isForbidden(type)).as(type.getName()).isFalse();
        }
    }

    @Test
    void aClassDefinitionIsDescribedByItsJavaName() {
        var signature = new ClassSignature(new DeclaredClass(Monster.class, "Beast"));

        assertThat(signature.describe()).isEqualTo("class " + Monster.class.getName());
        assertThat(signature).isEqualTo(new ClassSignature(new DeclaredClass(Monster.class, "Beast")));
        assertThat(signature).isNotEqualTo(new ClassSignature(new DeclaredClass(Monster.class, "Monster")));
    }
}
