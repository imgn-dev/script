package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.VmServices;
import be.imgn.script.internal.semantics.TypeFixtures;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptClassLoaderTest {

    @Test
    void isNamedAfterItsModule() {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses(), null);

        assertThat(loader.getName()).isEqualTo("script:combat");
    }

    @Test
    void resolvesTheCompilerRuntimeClasses() throws ClassNotFoundException {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses(), null);

        for (var entry : CompilerRuntime.loadableClasses().entrySet()) {
            assertThat(loader.loadClass(entry.getKey())).isSameAs(entry.getValue());
        }
    }

    @Test
    void refusesEveryOtherClass() {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses(), null);

        assertThatThrownBy(() -> loader.loadClass("java.lang.System")).isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> loader.loadClass("java.lang.reflect.Method"))
                .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> loader.loadClass("java.lang.RuntimeException"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    /// The verifier loads [Throwable] to check exception handlers and `athrow`, so the loader resolves it, as it
    /// resolves [Exception], the catch type of the handlers of Java calls (milestone 3 design 7.5).
    @Test
    void resolvesTheThrowableTypesOfHandlers() throws ClassNotFoundException {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses(), null);

        assertThat(loader.loadClass("java.lang.Throwable")).isSameAs(Throwable.class);
        assertThat(loader.loadClass("java.lang.Exception")).isSameAs(Exception.class);
    }

    @Test
    void refusesTheClassesOfAnotherUnit() {
        var firstUnit = new ScriptClassLoader("first", List.of(), CompilerRuntime.loadableClasses(), null);
        firstUnit.define("script.first", ClassFile.of().build(ClassDesc.of("script.first"), classBuilder -> {}));
        var secondUnit = new ScriptClassLoader("second", List.of(), CompilerRuntime.loadableClasses(), null);

        assertThatThrownBy(() -> secondUnit.loadClass("script.first")).isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void resolvesTheClassesItsEngineMakesReachableAndNoOthers() throws ClassNotFoundException {
        var javaClasses = TypeFixtures.scopeDeclaring(TypeFixtures.ENTITY, TypeFixtures.HERO)
                .javaClasses();
        var loader = new ScriptClassLoader("combat", List.of(), javaClasses.reachableClasses(), null);

        assertThat(loader.loadClass(TypeFixtures.Hero.class.getName())).isSameAs(TypeFixtures.Hero.class);
        assertThat(loader.loadClass(TypeFixtures.Entity.class.getName())).isSameAs(TypeFixtures.Entity.class);
        assertThat(loader.loadClass(VmServices.class.getName())).isSameAs(VmServices.class);
        assertThatThrownBy(() -> loader.loadClass(TypeFixtures.Villain.class.getName()))
                .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> loader.loadClass(TypeFixtures.Base.class.getName()))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void holdsTheLinkageTable() {
        var services = new Object();
        var loader = new ScriptClassLoader("combat", List.of(services), CompilerRuntime.loadableClasses(), null);

        assertThat(loader.linkageEntry(0)).isSameAs(services);
    }
}
