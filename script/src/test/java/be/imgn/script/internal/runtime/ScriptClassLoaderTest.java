package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptClassLoaderTest {

    @Test
    void isNamedAfterItsModule() {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses());

        assertThat(loader.getName()).isEqualTo("script:combat");
    }

    @Test
    void resolvesTheCompilerRuntimeClasses() throws ClassNotFoundException {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses());

        for (var entry : CompilerRuntime.loadableClasses().entrySet()) {
            assertThat(loader.loadClass(entry.getKey())).isSameAs(entry.getValue());
        }
    }

    @Test
    void refusesEveryOtherClass() {
        var loader = new ScriptClassLoader("combat", List.of(), CompilerRuntime.loadableClasses());

        assertThatThrownBy(() -> loader.loadClass("java.lang.System")).isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> loader.loadClass("java.lang.reflect.Method"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void refusesTheClassesOfAnotherUnit() {
        var firstUnit = new ScriptClassLoader("first", List.of(), CompilerRuntime.loadableClasses());
        firstUnit.define("script.first", ClassFile.of().build(ClassDesc.of("script.first"), classBuilder -> {}));
        var secondUnit = new ScriptClassLoader("second", List.of(), CompilerRuntime.loadableClasses());

        assertThatThrownBy(() -> secondUnit.loadClass("script.first")).isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void holdsTheLinkageTable() {
        var services = new Object();
        var loader = new ScriptClassLoader("combat", List.of(services), CompilerRuntime.loadableClasses());

        assertThat(loader.linkageEntry(0)).isSameAs(services);
    }
}
