package be.imgn.script.internal.java;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.java.DeclarationFixtures.Monster;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The script name of a declared class as a definition of the engine's global scope (milestone 3 design 1.4, plan
/// amendment 5): it is not a value, cannot be assigned, gives its static members only (and of them, only a writable
/// field as a place), and no VM can define its path or a path under it.
class DeclaredClassNamesTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder().declareClass(Monster.class).build();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void aClassIsNotAValue() {
        assertErrors("print(Monster);", "E0231 'Monster' is a class, not a value");
        assertErrors("let m = (Monster);", "E0231 'Monster' is a class, not a value");
        assertErrors("Monster(3);", "E0231 'Monster' is a class, not a value");
    }

    @Test
    void aClassCannotBeAssigned() {
        assertErrors("Monster = 3;", "E0216 cannot assign to 'Monster' because it is a class");
        assertErrors("Monster += 3;", "E0216 cannot assign to 'Monster' because it is a class");
    }

    @Test
    void aClassGivesItsStaticMembersOnly() {
        assertErrors("print(Monster.health);", "E0252 'health' is an instance member; use it through a value of type");
        assertErrors("Monster.hit(3 + true);", "E0252 'hit' is an instance member", "E0202 ");
        assertErrors("print(Monster.missing);", "E0230 'Monster' has no member 'missing'");
    }

    @Test
    void onlyAWritableStaticFieldOfAClassCanBeAssigned() {
        assertErrors(
                "Monster.health = 3;",
                "E0252 'health' is an instance member; use it through a value of type 'Monster'");
        assertErrors(
                "Monster.MAXIMUM_HEALTH += 1;", "E0216 cannot assign to 'Monster.MAXIMUM_HEALTH' because it is final");
    }

    @Test
    void aScriptNameHidesTheClassAsAValue() {
        vm.load(Source.of(
                "shadow.script",
                "let Monster = 3;\nprint(Monster);\nfn f(Monster: i32) -> i32 { return Monster; }\n" + "print(f(4));"));

        assertThat(printed).containsExactly("3", "4");
    }

    @Test
    void snippetsSeeTheClassName() {
        var exception = catchThrowableOfType(CompilationException.class, () -> vm.evaluate("Monster"));

        assertThat(exception.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("'Monster' is a class, not a value");
    }

    @Test
    void aVmCannotDefineTheClassNameOrAPathUnderIt() {
        assertThatThrownBy(() -> vm.defineVariable("Monster", ScriptType.I32, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'Monster': the engine defines it, and a VM cannot redefine the engine's "
                        + "definitions");
        assertThatThrownBy(() -> vm.defineConstant("Monster.count", ScriptType.I32, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'Monster.count': 'Monster' is a definition, so it cannot be a namespace");
        assertThatThrownBy(() -> vm.variable("Monster"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("'Monster' is not a global variable: it is a class");
    }

    @Test
    void theClassIsADefinitionOfEveryVmOfTheEngine() {
        var other = engine.newVm(printed::add);

        assertThatThrownBy(() -> other.defineVariable("Monster", ScriptType.I32, 1))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> Engine.create().newVm(printed::add).load(Source.of("m.script", "print(Monster);")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("unknown name 'Monster'");
    }

    /// Checks that compiling `source` reports exactly the diagnostics that start with `expected`, each a code and
    /// the start of a message.
    private void assertErrors(String source, String... expected) {
        var exception = catchThrowableOfType(
                CompilationException.class, () -> engine.compile(Source.of("names.script", source), vm.definitions()));

        assertThat(exception).as(source).isNotNull();
        var reported = exception.diagnostics().stream()
                .map(diagnostic -> diagnostic.code() + " " + diagnostic.message())
                .toList();
        assertThat(reported).as(source).hasSameSizeAs(expected);
        for (var index = 0; index < expected.length; index++) {
            assertThat(reported.get(index)).as(source).startsWith(expected[index]);
        }
    }
}
