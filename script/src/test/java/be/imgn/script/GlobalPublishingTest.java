package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The global scope with modules as definers (milestone 6 design 7, 8): what the host sees of the paths modules
/// publish (`definingModule`, `variable`), the host's definitions refused on them, the reservation of a module's
/// paths while it installs, and the host's permission to replace a function, with its refusals.
class GlobalPublishingTest {

    private static final String WAVES = """
            export global fn spawnWave(size: i32) -> i32 { return size; }
            export global var waveNumber = 1;
            export global var title: string? = null;
            export global var sizes = [1, 2];
            export global var origin = vec3(0.0, 0.0, 0.0);
            export global const MAX_WAVE = 12;
            export global struct Wave { size: i32 }
            export fn nextWave() { waveNumber += 1; title = "wave"; }
            """;

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder()
            .defineFunction("engineRoll", IntUnaryOperator.class, sides -> sides)
            .build();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void definingModuleNamesTheModuleThatPublishedAPath() {
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> 4);
        vm.defineVariable("character.level", ScriptType.I32, 1);
        vm.load(source("waves", WAVES));

        assertThat(vm.definingModule("spawnWave")).contains("waves");
        assertThat(vm.definingModule("waveNumber")).contains("waves");
        assertThat(vm.definingModule("MAX_WAVE")).contains("waves");
        assertThat(vm.definingModule("Wave")).contains("waves");
        assertThat(vm.definingModule("roll")).isEmpty();
        assertThat(vm.definingModule("engineRoll")).isEmpty();
        assertThat(vm.definingModule("character")).isEmpty();
        assertThat(vm.definingModule("character.level")).isEmpty();
    }

    @Test
    void definingModuleRefusesAnUndefinedPath() {
        assertThatThrownBy(() -> vm.definingModule("nowhere"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'nowhere' is not defined in the global scope");
        assertThatThrownBy(() -> vm.definingModule("a..b")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHostReadsAPublishedVariableThatOnlyItsModuleChanges() {
        vm.load(source("waves", WAVES));
        var waveNumber = vm.variable("waveNumber");
        var title = vm.variable("title");

        assertThat(waveNumber.getInt()).isEqualTo(1);
        assertThat(waveNumber.isReadOnly()).isTrue();
        assertThat(waveNumber.type()).isEqualTo(ScriptType.I32);
        assertThat(title.get()).isNull();
        assertThat(title.type()).isEqualTo(ScriptType.STRING.nullable());
        vm.function("waves", "nextWave", Runnable.class).run();
        assertThat(waveNumber.getInt()).isEqualTo(2);
        assertThat(title.get()).isEqualTo("wave");
    }

    @Test
    void theHostCannotSetAPublishedVariable() {
        vm.load(source("waves", WAVES));
        var waveNumber = vm.variable("waveNumber");

        assertThatThrownBy(() -> waveNumber.setInt(5))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot set 'waveNumber': it belongs to module 'waves', and only its module changes it");
        assertThatThrownBy(() -> waveNumber.set(5)).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.variable("title").set("x")).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(waveNumber.getInt()).isEqualTo(1);
    }

    @Test
    void aPublishedVariableOfATypeTheHostCannotHaveIsRefused() {
        vm.load(source("waves", WAVES));

        assertThatThrownBy(() -> vm.variable("sizes"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'sizes' is a variable of module 'waves' of type 'List<i32>', which the host cannot read: "
                        + "only a variable of type i32, i64, f32, bool, string or a declared class, nullable or not, "
                        + "can be read; see its value with Vm.console() or Vm.inspect()");
        assertThatThrownBy(() -> vm.variable("origin")).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.variable("spawnWave"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'spawnWave' is not a global variable: it is a function");
        assertThatThrownBy(() -> vm.variable("MAX_WAVE"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'MAX_WAVE' is not a global variable: it is a constant");
        assertThatThrownBy(() -> vm.variable("Wave"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'Wave' is not a global variable: it is a type");
    }

    @Test
    void theHostCannotDefineAPathAModuleOwns() {
        vm.load(source("waves", WAVES));

        assertThatThrownBy(() -> vm.defineVariable("waveNumber", ScriptType.I32, 3))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'waveNumber': module 'waves' owns it, and only its owner defines it");
        assertThatThrownBy(() -> vm.defineFunction("spawnWave", IntUnaryOperator.class, size -> size))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.defineConstant("Wave", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.defineReadOnlyVariable("MAX_WAVE", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThat(vm.definingModule("waveNumber")).contains("waves");
        assertThat(vm.variable("waveNumber").getInt()).isEqualTo(1);
    }

    @Test
    void theHostCannotMakeAPublishedPathANamespace() {
        vm.load(source("waves", WAVES));

        assertThatThrownBy(() -> vm.defineVariable("spawnWave.count", ScriptType.I32, 3))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'spawnWave.count': 'spawnWave' is a definition of module 'waves', so it "
                        + "cannot be a namespace");
        assertThatThrownBy(() -> vm.definingModule("spawnWave.count")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aPathDefinedBetweenCompilationAndInstallationRefusesTheInstallation() {
        var compiled = engine.compile(source("waves", WAVES), vm.definitions());
        vm.defineVariable("waveNumber", ScriptType.I32, 7);

        var refusal = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(compiled));

        assertThat(refusal.definitionName()).isEqualTo("waveNumber");
        assertThat(refusal)
                .hasMessage("'waveNumber' was defined in the global scope by the host since the module was compiled");
        assertThat(vm.definingModule("waveNumber")).isEmpty();
        assertThatThrownBy(() -> vm.definingModule("spawnWave")).isInstanceOf(IllegalArgumentException.class);
        VmInvariants.check(vm);
    }

    @Test
    void aPathAnotherModulePublishedBetweenCompilationAndInstallationRefusesTheInstallation() {
        var compiled = engine.compile(source("waves", WAVES), vm.definitions());
        vm.load(source("rival", "export global fn spawnWave(size: i32) -> i32 { return 0; }"));

        var refusal = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(compiled));

        assertThat(refusal)
                .hasMessage("'spawnWave' was defined in the global scope by module 'rival' since the module was "
                        + "compiled");
        VmInvariants.check(vm);
    }

    @Test
    void aModulesPathsAreReservedWhileItsInitialiserRuns() {
        var attempts = new ArrayList<String>();
        vm.defineFunction("defineDuringInstallation", Runnable.class, () -> {
            try {
                vm.defineVariable("waveNumber", ScriptType.I32, 3);
            } catch (IllegalStateException refused) {
                attempts.add(refused.getMessage());
            }
        });

        vm.load(source("waves", "export global var waveNumber = 1;\ndefineDuringInstallation();"));

        assertThat(attempts)
                .containsExactly("cannot define 'waveNumber': module 'waves', being installed, publishes it");
        assertThat(vm.definingModule("waveNumber")).contains("waves");
        VmInvariants.check(vm);
    }

    @Test
    void aFailedInstallationFreesItsPaths() {
        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(source(
                        "waves",
                        "export global fn spawnWave(size: i32) -> i32 { return size; }\n"
                                + "fn zero() -> i32 { return 0; }\nprint(1 / zero());")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThatThrownBy(() -> vm.definingModule("spawnWave")).isInstanceOf(IllegalArgumentException.class);
        vm.defineFunction("spawnWave", IntUnaryOperator.class, size -> size * 3);
        vm.load(source("user", "print(spawnWave(2));"));
        assertThat(printed).containsExactly("6");
        VmInvariants.check(vm);
    }

    @Test
    void permitReplacementRefusesWhatCannotBeReplaced() {
        vm.defineVariable("gold", ScriptType.I32, 1);
        vm.defineVariable("character.level", ScriptType.I32, 1);
        vm.load(source("waves", WAVES));

        assertThatThrownBy(() -> vm.permitReplacement("engineRoll", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot permit replacing 'engineRoll': the engine defines it, and every VM of the engine "
                        + "shares its definitions");
        assertThatThrownBy(() -> vm.permitReplacement("gold", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot permit replacing 'gold': it is not a function ('i32'), and only a function can "
                        + "be replaced");
        assertThatThrownBy(() -> vm.permitReplacement("waveNumber", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.permitReplacement("Wave", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.permitReplacement("character", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot permit replacing 'character': it is a namespace");
        assertThatThrownBy(() -> vm.permitReplacement("nowhere", "dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot permit replacing 'nowhere': it is not defined");
        assertThatThrownBy(() -> vm.permitReplacement("spawnWave", "fn"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'fn' is not a valid module name: it must be identifiers separated by '.', none of them "
                        + "a keyword");
        assertThatThrownBy(() -> vm.permitReplacement("spawnWave", "mods..dice"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("'mods..dice' is not a valid module name");
    }

    @SuppressWarnings("NullAway")
    @Test
    void nullArgumentsAreRefused() {
        assertThatThrownBy(() -> vm.definingModule(null)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.permitReplacement(null, "dice")).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.permitReplacement("roll", null)).isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void aPermissionGivenToAnotherModuleSinceCompilationRefusesTheInstallation() {
        vm.load(source("waves", WAVES));
        vm.permitReplacement("spawnWave", "mod2");
        var mod2 = engine.compile(
                source("mod2", "export global fn spawnWave(size: i32) -> i32 { return size * 2; }"), vm.definitions());
        vm.permitReplacement("spawnWave", "mod3");

        var refusal = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(mod2));

        assertThat(refusal.definitionName()).isEqualTo("spawnWave");
        assertThat(refusal)
                .hasMessage("the host permitted module 'mod3' to replace 'spawnWave' since the module was compiled");
        assertThat(vm.definingModule("spawnWave")).contains("waves");
        VmInvariants.check(vm);
    }

    @Test
    void aReplacementEndsThePermissionAndMakesTheModuleTheOwner() {
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> 4);
        vm.permitReplacement("roll", "dice");
        vm.load(source("dice", "export global fn roll(sides: i32) -> i32 { return sides * 10; }"));

        assertThat(vm.definingModule("roll")).contains("dice");
        assertThatThrownBy(() -> vm.defineFunction("roll", IntUnaryOperator.class, sides -> 5))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'roll': module 'dice' owns it, and only its owner defines it");
        vm.load(source("user", "print(roll(2));"));
        assertThat(printed).containsExactly("20");
        VmInvariants.check(vm);
    }

    @Test
    void theHostMayRedefineAFunctionWhoseReplacementIsPermittedButNotInstalled() {
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> 4);
        vm.permitReplacement("roll", "dice");
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> 5);
        vm.load(source("dice", "export global fn roll(sides: i32) -> i32 { return sides * 10; }"));

        assertThat(vm.definingModule("roll")).contains("dice");
    }

    @Test
    void aTrapInAReplacementIsTheReplacingModules() {
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> sides);
        vm.load(source("before", "export fn rollZero() -> i32 { return roll(0); }"));
        vm.permitReplacement("roll", "dice");
        vm.load(source("dice", "export global fn roll(sides: i32) -> i32 {\n    return 6 / sides;\n}"));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("before", "rollZero"));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("dice");
        assertThat(trap.scriptStackTrace())
                .extracting(ScriptStackFrame::moduleName, ScriptStackFrame::functionName, ScriptStackFrame::line)
                .startsWith(tuple("dice", "roll", 2), tuple("before", "rollZero", 1));
        VmInvariants.check(vm);
    }

    @Test
    void aReplacedHostFunctionStaysNoValue() {
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> sides);
        vm.permitReplacement("roll", "dice");
        vm.load(source("dice", "export global fn roll(sides: i32) -> i32 { return sides * 10; }"));

        var failure = catchThrowableOfType(CompilationException.class, () -> vm.load(source("user", "let f = roll;")));

        assertThat(failure.diagnostics()).extracting(Diagnostic::code).containsExactly("E0207");
    }

    /// A snippet depends on each publication it uses by signature (design 6.8): compiled where a module published
    /// a path, it is refused where none did; and the engine's snippet cache, shared by the VMs, gives each VM a
    /// snippet compiled against its own publication.
    @Test
    void aSnippetDependsOnThePublicationsItUses() {
        vm.load(source("waves", WAVES));
        var compiled = engine.compileSnippet("spawnWave(2)", ScriptType.I32, vm.definitions());
        var other = engine.newVm(printed::add);

        var refusal = catchThrowableOfType(
                DefinitionsChangedException.class, () -> other.snippet(compiled, IntSupplier.class));

        assertThat(refusal.definitionName()).isEqualTo("spawnWave");
        other.load(source("waves", "export global fn spawnWave(size: i32) -> i32 { return size * 5; }"));
        assertThat(vm.evaluate("spawnWave(2)")).isEqualTo(2);
        assertThat(other.evaluate("spawnWave(2)")).isEqualTo(10);
        VmInvariants.check(other);
    }

    /// A snippet depends on a publication by its fingerprint, not by the identity of the types its signature
    /// names: the same module installed in another VM of the engine has a struct type of its own, and the
    /// snippet runs there, and the engine's cache gives that VM the snippet compiled against the first one.
    @Test
    void aSnippetUsingAModuleTypeRunsInAnotherVmWithTheSameModule() {
        var text = """
                export global struct Pair { a: i32, b: i32 }
                export global fn make() -> Pair { return Pair { a: 1, b: 2 }; }
                export global var current = Pair { a: 3, b: 4 };
                """;
        var other = engine.newVm(printed::add);
        vm.load(source("pairs", text));
        other.load(source("pairs", text));
        var compiled =
                engine.compileSnippet("make().b + current.a + Pair { a: 5, b: 6 }.b", ScriptType.I32, vm.definitions());

        assertThat(other.snippet(compiled, IntSupplier.class).getAsInt()).isEqualTo(11);
        assertThat(engine.compileSnippet(
                                "make().b + current.a + Pair { a: 5, b: 6 }.b", ScriptType.I32, other.definitions())
                        .compilationResult())
                .isSameAs(compiled.compilationResult());
        assertThat(vm.evaluate("make().b * current.b")).isEqualTo(8);
        assertThat(other.evaluate("make().b * current.b")).isEqualTo(8);
        VmInvariants.check(other);
    }

    /// A snippet compiled against a publication is refused where the layout a publication reaches differs, and
    /// the refusal says what changed: a published struct's field, or a field of a type of another module that a
    /// published function returns. The engine's cache does not give that VM the snippet either.
    @Test
    void aSnippetIsRefusedWhereALayoutItReachesChanged() {
        var other = engine.newVm(printed::add);
        vm.load(source(
                "pairs",
                "export global struct Pair { a: i32, b: i32 }\n"
                        + "export global fn make() -> Pair { return Pair { a: 1, b: 2 }; }"));
        other.load(source(
                "pairs",
                "export global struct Pair { a: string, b: i32 }\n"
                        + "export global fn make() -> Pair { return Pair { a: \"x\", b: 9 }; }"));
        vm.load(source(
                "quads",
                "export struct Quad { a: i32, b: i32 }\n"
                        + "export global fn quad() -> Quad { return Quad { a: 1, b: 2 }; }"));
        other.load(source(
                "quads",
                "export struct Quad { b: i32, a: string }\n"
                        + "export global fn quad() -> Quad { return Quad { b: 5, a: \"s\" }; }"));
        var published = engine.compileSnippet("make().b", ScriptType.I32, vm.definitions());
        var reached = engine.compileSnippet("quad().b", ScriptType.I32, vm.definitions());

        var publishedRefusal = catchThrowableOfType(
                DefinitionsChangedException.class, () -> other.snippet(published, IntSupplier.class));
        var reachedRefusal = catchThrowableOfType(
                DefinitionsChangedException.class, () -> other.snippet(reached, IntSupplier.class));

        assertThat(publishedRefusal.definitionName()).isEqualTo("pairs.Pair");
        assertThat(publishedRefusal)
                .hasMessage("type 'pairs.Pair' changed since the snippet was compiled: "
                        + "'field a: i32' became 'field a: string'");
        assertThat(reachedRefusal.definitionName()).isEqualTo("quads.Quad");
        assertThat(reachedRefusal)
                .hasMessage("type 'quads.Quad' changed since the snippet was compiled: "
                        + "'field a: i32' became 'field b: i32'");
        assertThat(other.snippet("make().b", IntSupplier.class).getAsInt()).isEqualTo(9);
        assertThat(other.snippet("quad().b", IntSupplier.class).getAsInt()).isEqualTo(5);
        VmInvariants.check(other);
    }

    private static Source source(String moduleName, String text) {
        return Source.of(moduleName + ".script", text);
    }
}
