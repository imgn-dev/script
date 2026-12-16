package be.imgn.script.internal.compiler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Source;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// A console snippet compiled in a module's scope is checked against the installation's state schema (milestone 9
/// design 5.2): a function, variable or type that checking the module's source again binds differently from the
/// installation is refused, naming it, as is a source that no longer compiles.
class ModuleScopeChecksTest {

    private static final String INSTALLED = """
            struct Enemy { hp: i32 }
            var hits = 0;
            fn damage(amount: i32) -> i32 { return amount * 2; }
            """;

    @Test
    void theSameSourceCompiles() {
        var compiled = compileIn(INSTALLED, "damage(hits) + Enemy { hp: 1 }.hp");

        assertThat(compiled.hasErrors()).isFalse();
        assertThat(compiled.linkage()).anyMatch(LinkageRequest.ModuleMethod.class::isInstance);
    }

    @Test
    void aFunctionOfAnotherDescriptorIsRefused() {
        var changed = INSTALLED
                .replace("fn damage(amount: i32)", "fn damage(amount: f32)")
                .replace("amount * 2", "1");

        assertThatThrownBy(() -> compileIn(changed, "damage(1.0)"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("the scope of module 'combat' cannot be rebuilt: its function ")
                .hasMessageContaining("damage")
                .hasMessageEndingWith(" differs from the installed module's");
    }

    @Test
    void aVariableOfAnotherTypeIsRefused() {
        var changed = INSTALLED.replace("var hits = 0;", "var hits = 0.0;");

        assertThatThrownBy(() -> compileIn(changed, "hits"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("the scope of module 'combat' cannot be rebuilt: its variable 'hits' differs from the "
                        + "installed module's");
    }

    @Test
    void aTypeOfAnotherLayoutIsRefused() {
        var changed = INSTALLED.replace("hp: i32", "hp: f32");

        assertThatThrownBy(() -> compileIn(changed, "1"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("the scope of module 'combat' cannot be rebuilt: its type 'Enemy' differs from the "
                        + "installed module's");
    }

    @Test
    void aSourceThatNoLongerCompilesIsRefused() {
        var broken = INSTALLED + "fn broken() -> i32 { return missing; }\n";

        assertThatThrownBy(() -> compileIn(broken, "1"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("the scope of module 'combat' cannot be rebuilt: its source no longer "
                        + "compiles against the VM's definitions: ")
                .hasMessageContaining("missing");
    }

    /// Compiles `snippet` as a console line in the scope of the module installed from [#INSTALLED], whose source is
    /// now `moduleSource`.
    private static CompilationResult compileIn(String moduleSource, String snippet) {
        var installed = Compiler.compile(Source.of("combat.script", INSTALLED), "combat", GlobalScope.EMPTY);
        var schema = Objects.requireNonNull(installed.stateSchema());
        return Compiler.compileInModule(
                Source.of("line", snippet),
                ExpectedResult.CONSOLE,
                Source.of("combat.script", moduleSource),
                schema,
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION);
    }
}
