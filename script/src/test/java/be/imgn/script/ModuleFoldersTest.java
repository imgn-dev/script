package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.runtime.VmInvariants;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Modules named after the folders of their sources: the names a source path gives, explicit module names, imports
/// of dotted names, the order of a batch, folder discovery, and the host APIs, diagnostics, traps and saves that name
/// such modules.
class ModuleFoldersTest {

    private static final Engine ENGINE =
            Engine.builder().declareEvent("tick", ScriptType.F32).build();

    private final List<String> printed = new ArrayList<>();
    private final Vm vm = ENGINE.newVm(printed::add);

    @Test
    void aSourcePathNamesItsModuleWithEverySeparator() {
        assertThat(Source.of("monsters/skeleton.script", "").moduleName()).isEqualTo("monsters.skeleton");
        assertThat(Source.of("monsters\\undead\\skeleton.script", "").moduleName())
                .isEqualTo("monsters.undead.skeleton");
        assertThat(Source.of("monsters/undead\\skeleton.script", "").moduleName())
                .isEqualTo("monsters.undead.skeleton");
        assertThat(Source.of("combat.script", "").moduleName()).isEqualTo("combat");
        assertThat(Source.of("combat", "").moduleName()).isEqualTo("combat");
    }

    @Test
    void anExplicitModuleNameReplacesTheDerivedOne() {
        var source =
                Source.of("/home/game/scripts/skeleton.script", "print(1);").withModuleName("monsters.skeleton");

        assertThat(source.moduleName()).isEqualTo("monsters.skeleton");
        assertThat(source.name()).isEqualTo("/home/game/scripts/skeleton.script");
        assertThat(source)
                .isEqualTo(Source.of("/home/game/scripts/skeleton.script", "print(1);")
                        .withModuleName("monsters.skeleton"));
        assertThat(source).isNotEqualTo(Source.of("/home/game/scripts/skeleton.script", "print(1);"));
        assertThat(source).hasToString("Source[/home/game/scripts/skeleton.script as module monsters.skeleton]");
        assertThat(vm.load(source).moduleName()).isEqualTo("monsters.skeleton");
        assertThat(vm.inspect().modules())
                .extracting(Inspection.Module::name, Inspection.Module::sourceName)
                .containsExactly(tuple("monsters.skeleton", "/home/game/scripts/skeleton.script"));
    }

    @Test
    void anInvalidExplicitModuleNameIsRejected() {
        var source = Source.of("a.script", "");
        for (var name : List.of("", "a.", ".a", "a..b", "a.fn", "a._", "a-b", "a/b", "2a")) {
            assertThatThrownBy(() -> source.withModuleName(name))
                    .as(name)
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("'" + name + "' is not a valid module name: it must be identifiers separated by '.', "
                            + "none of them a keyword");
        }
    }

    @Test
    void aSegmentThatIsNoIdentifierIsNamedInTheError() {
        assertThatThrownBy(() -> Source.of("my-monsters/skeleton.script", "").moduleName())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("source 'my-monsters/skeleton.script' gives no module name: 'my-monsters' is not a module "
                        + "name segment: an identifier that is not a keyword; give the source a module name with "
                        + "Source.withModuleName");
        assertThatThrownBy(() -> Source.of("./skeleton.script", "").moduleName())
                .hasMessage("source './skeleton.script' gives no module name: it has a '.' segment; give the source a "
                        + "module name with Source.withModuleName");
        assertThatThrownBy(() -> Source.of("../skeleton.script", "").moduleName())
                .hasMessageContaining("it has a '..' segment");
        assertThatThrownBy(() -> Source.of("/srv/skeleton.script", "").moduleName())
                .hasMessageContaining("it is an absolute path");
        assertThatThrownBy(() -> Source.of("D:\\skeleton.script", "").moduleName())
                .hasMessageContaining("it is an absolute path");
    }

    /// An explicit module name and a name derived from another source's path that collide are one module twice.
    @Test
    void anExplicitNameCollidingWithADerivedOneIsTheSameModule() {
        var derived = Source.of("monsters/skeleton.script", "print(1);");
        var explicit = Source.of("elsewhere.script", "print(2);").withModuleName("monsters.skeleton");

        assertThatThrownBy(() -> vm.loadAll(List.of(derived, explicit)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("two sources of the batch are of module 'monsters.skeleton'");
        vm.load(derived);
        assertThatThrownBy(() -> vm.load(explicit))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("a module named 'monsters.skeleton' is already loaded");
        assertThat(printed).containsExactly("1");
    }

    @Test
    void twoFilesOfOneNameInTwoFoldersAreTwoModules() {
        vm.loadAll(List.of(
                Source.of("monsters/skeleton.script", "export fn kind() -> string { return \"monster\"; }"),
                Source.of("items/skeleton.script", "export fn kind() -> string { return \"key\"; }"),
                Source.of("game.script", """
                        import monsters.skeleton;
                        import items.skeleton as skeletonKey;
                        print("${skeleton.kind()} ${skeletonKey.kind()}");
                        """)));

        assertThat(printed).containsExactly("monster key");
        assertThat(vm.call("items.skeleton", "kind")).isEqualTo("key");
        assertThat(vm.call("monsters.skeleton", "kind")).isEqualTo("monster");
    }

    @Test
    void importsReachExportsOfNestedModules() {
        vm.loadAll(List.of(Source.of("monsters/undead/skeleton.script", """
                        export struct Skeleton { hp: i32 }
                        export enum Mood { Calm, Angry { level: i32 } }
                        export const BONES = 206;
                        export var spawned = 0;
                        export fn spawn(hp: i32) -> Skeleton {
                            spawned += 1;
                            return Skeleton { hp: hp };
                        }
                        """), Source.of("game.script", """
                        import monsters.undead.skeleton;
                        from monsters.undead.skeleton import Skeleton, Mood, spawn, BONES;
                        let first: skeleton.Skeleton = skeleton.spawn(3);
                        let second: Skeleton = spawn(4);
                        let mood = skeleton.Mood.Angry { level: 2 };
                        let text = match mood {
                            Mood.Calm => "calm",
                            skeleton.Mood.Angry { level } => "angry ${level}",
                        };
                        print("${first.hp + second.hp} ${skeleton.spawned} ${BONES} ${text}");
                        """)));

        assertThat(printed).containsExactly("7 2 206 angry 2");
    }

    @Test
    void twoImportsBindingOneLastSegmentNeedAnAlias() {
        vm.load(Source.of("monsters/skeleton.script", "export fn f() { }"));
        vm.load(Source.of("items/skeleton.script", "export fn f() { }"));

        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(Source.of("game.script", "import monsters.skeleton;\nimport items.skeleton;")));

        assertThat(failure.diagnostics())
                .extracting(
                        Diagnostic::code,
                        Diagnostic::message,
                        d -> requireNonNull(d.location()).line(),
                        d -> requireNonNull(d.location()).column())
                .containsExactly(tuple(
                        "E0303",
                        "'skeleton' is imported from module 'items.skeleton' and already defined in this module by "
                                + "the import from module 'monsters.skeleton'",
                        2,
                        14));
    }

    @Test
    void anImportOfAMissingNestedModuleIsAnError() {
        vm.load(Source.of("monsters/skeleton.script", "export fn f() { }"));

        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(Source.of("game.script", "import monsters.ghost;\nfrom monsters import f;")));

        assertThat(failure.diagnostics())
                .extracting(
                        Diagnostic::code,
                        Diagnostic::message,
                        d -> requireNonNull(d.location()).column())
                .containsExactly(
                        tuple("E0301", "no module named 'monsters.ghost' is installed", 8),
                        tuple("E0301", "no module named 'monsters' is installed", 6));
    }

    /// A module path is reached only through an import: without one, its first segment names nothing.
    @Test
    void aModulePathWithoutAnImportNamesNothing() {
        vm.load(Source.of("monsters/skeleton.script", "export fn f() -> i32 { return 1; }"));

        var failure = catchThrowableOfType(
                CompilationException.class, () -> vm.load(Source.of("game.script", "print(monsters.skeleton.f());")));

        assertThat(failure.diagnostics()).extracting(Diagnostic::code).containsExactly("E0201");
    }

    @Test
    void aCycleAcrossFoldersIsNamedWithTheFullModuleNames() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.loadAll(List.of(
                        Source.of("quests/intro.script", "import npcs.guard;"),
                        Source.of("npcs/guard.script", "import quests.intro;"))));

        var message = "modules 'npcs.guard' and 'quests.intro' import each other: npcs.guard imports quests.intro, "
                + "quests.intro imports npcs.guard; move what both need into another module";
        assertThat(failure.diagnostics())
                .extracting(d -> requireNonNull(d.location()).sourceName(), Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("npcs/guard.script", "E0304", message), tuple("quests/intro.script", "E0304", message));
    }

    @Test
    void diagnosticsShowTheFullSourceName() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(Source.of("monsters/skeleton.script", "\nlet hp: i32 = \"no\";")));

        var diagnostic = failure.diagnostics().getFirst();
        assertThat(requireNonNull(diagnostic.location()).sourceName()).isEqualTo("monsters/skeleton.script");
        assertThat(diagnostic.render()).contains(" --> monsters/skeleton.script:2:15\n");
        assertThat(failure).hasMessageContaining("monsters/skeleton.script");
    }

    @Test
    void aTrapShowsTheFullSourceNameAndTheModuleName() {
        vm.load(Source.of("monsters/skeleton.script", "export fn hit(hp: i32) -> i32 {\n    return 10 / hp;\n}"));
        vm.load(Source.of(
                "game.script", "import monsters.skeleton;\nexport fn run() -> i32 { return skeleton.hit(0); }"));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("game", "run"));

        assertThat(trap.moduleName()).isEqualTo("monsters.skeleton");
        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("hit (monsters/skeleton.script:2:15)", "run (game.script:2:33)");
        assertThat(trap.scriptStackTrace().getFirst().moduleName()).isEqualTo("monsters.skeleton");
        assertThat(trap.getStackTrace()).anySatisfy(element -> {
            assertThat(element.getClassLoaderName()).isEqualTo("script:monsters.skeleton");
            assertThat(element.getClassName()).isEqualTo("script.monsters.skeleton");
            assertThat(element.getFileName()).isEqualTo("monsters/skeleton.script");
            assertThat(element.getLineNumber()).isEqualTo(2);
        });
        assertThat(vm.faultCount("monsters.skeleton")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// Every host API that names a module takes the dotted name.
    @Test
    void theHostNamesANestedModuleByItsDottedName() {
        var module = Source.of("npcs/guard.script", """
                var alerts = 0;
                export fn alert() -> i32 {
                    alerts += 1;
                    return alerts;
                }
                coroutine fn patrol() { wait 10.0; }
                start patrol();
                """);
        vm.load(module);
        vm.load(Source.of(
                "npcs/captain.script",
                "import npcs.guard;\nexport global fn order() -> i32 { return guard.alert(); }"));

        assertThat(vm.call("npcs.guard", "alert")).isEqualTo(1);
        assertThat(vm.function("npcs.guard", "alert", IntSupplier.class).getAsInt())
                .isEqualTo(2);
        assertThat(vm.evaluateInModule("npcs.guard", "alerts")).isEqualTo(2);
        assertThat(vm.console("npcs.guard", "alerts")).isEqualTo(new ConsoleResult("i32", "2"));
        assertThat(vm.definingModule("order")).contains("npcs.captain");
        var heard = new ArrayList<String>();
        vm.watch("npcs.guard", "alerts", () -> heard.add("alerts"));
        vm.evaluate("order();");
        assertThat(heard).containsExactly("alerts");
        var coroutine = vm.inspect().coroutines().getFirst();
        assertThat(coroutine.module()).contains("npcs.guard");
        assertThat(coroutine.function()).isEqualTo("npcs.guard.patrol");
        assertThat(coroutine.location()).isEqualTo("npcs/guard.script:6");
        assertThat(vm.cancelCoroutines("npcs.guard")).isEqualTo(1);
        vm.disableModule("npcs.guard");
        assertThat(vm.isModuleEnabled("npcs.guard")).isFalse();
        vm.enableModule("npcs.guard");
        assertThat(vm.faultCount("npcs.guard")).isZero();
        assertThat(SavedVm.parse(vm.save()).moduleNames()).containsExactly("npcs.guard", "npcs.captain");
    }

    @Test
    void aModuleOfAFolderMayReplaceAPermittedFunction() {
        vm.defineFunction("roll", IntSupplier.class, () -> 4);
        vm.permitReplacement("roll", "mods.dice");

        vm.load(Source.of("mods/dice.script", "export global fn roll() -> i32 { return 6; }"));

        assertThat(vm.evaluate("roll()")).isEqualTo(6);
        assertThat(vm.definingModule("roll")).contains("mods.dice");
    }

    @Test
    void timingsNameTheDottedModule() {
        var timed = Engine.builder().timing(true).build().newVm(printed::add);
        timed.load(Source.of("npcs/guard.script", "export fn f() -> i32 { return 1; }"));
        timed.call("npcs.guard", "f");

        assertThat(timed.moduleTimings()).extracting(Timing::name).contains("npcs.guard");
        assertThat(timed.entryPointTimings()).extracting(Timing::name).contains("function npcs.guard.f");
    }

    /// The order of a batch, and so the order of event handlers and the bytes of a save, does not depend on the
    /// order the host lists the sources in: the same sources install the same classes in the same order.
    @Test
    void theOrderOfTheListChangesNothing() {
        var sources = List.of(
                Source.of("monsters/skeleton.script", "on tick(dt: f32) { print(\"monsters.skeleton\"); }"),
                Source.of("monsters.script", "on tick(dt: f32) { print(\"monsters\"); }"),
                Source.of("monstersAll.script", "on tick(dt: f32) { print(\"monstersAll\"); }"),
                Source.of("items/key.script", "import monsters.skeleton;\non tick(dt: f32) { print(\"items.key\"); }"),
                Source.of("a/b.script", "on tick(dt: f32) { print(\"a.b\"); }"),
                Source.of("ab.script", "on tick(dt: f32) { print(\"ab\"); }"),
                Source.of("a/c.script", "on tick(dt: f32) { print(\"a.c\"); }"));
        var expected = List.of("a.b", "a.c", "ab", "monsters", "monsters.skeleton", "items.key", "monstersAll");

        String firstSave = null;
        List<String> firstClasses = null;
        for (var shift = 0; shift < sources.size(); shift++) {
            for (var reversed : List.of(false, true)) {
                var order = new ArrayList<>(reversed ? sources.reversed() : sources);
                Collections.rotate(order, shift);
                var output = new ArrayList<String>();
                var shuffled = ENGINE.newVm(output::add);

                var installed = shuffled.loadAll(order);
                shuffled.raise("tick", 0.5f);

                assertThat(installed).extracting(CompiledModule::moduleName).containsExactlyElementsOf(expected);
                assertThat(output).containsExactlyElementsOf(expected);
                assertThat(shuffled.inspect().handlers())
                        .extracting(Inspection.Handler::owner)
                        .containsExactlyElementsOf(expected);
                var save = HexFormat.of().formatHex(shuffled.save());
                var classes = classesOf(installed);
                if (firstSave == null) {
                    firstSave = save;
                    firstClasses = classes;
                }
                assertThat(save).isEqualTo(firstSave);
                assertThat(classes).isEqualTo(firstClasses);
            }
        }
    }

    @Test
    void aMovedModuleIsARemovedModuleAndANewOne() {
        vm.load(Source.of("monsters/skeleton.script", "export var kills = 3;"));
        var save = SavedVm.parse(vm.save());
        assertThat(save.moduleNames()).containsExactly("monsters.skeleton");

        var moved = List.of(Source.of("undead/skeleton.script", "export var kills = 0;"));
        var failing = ENGINE.newVm(printed::add);
        var mismatch = catchThrowableOfType(
                StateMismatchException.class,
                () -> failing.restore(save, ENGINE.compileAll(moved, failing.definitions())));
        assertThat(mismatch.unresolved()).containsExactly(new Mismatch.ModuleMissing("monsters.skeleton"));

        var dropped = ENGINE.newVm(printed::add);
        dropped.restore(save, ENGINE.compileAll(moved, dropped.definitions()), _ -> Resolution.drop());
        assertThat(dropped.evaluateInModule("undead.skeleton", "kills")).isEqualTo(0);

        var renamed = ENGINE.newVm(printed::add);
        renamed.restore(
                save, ENGINE.compileAll(moved, renamed.definitions()), _ -> Resolution.rename("undead.skeleton"));
        assertThat(renamed.evaluateInModule("undead.skeleton", "kills")).isEqualTo(3);
        VmInvariants.check(renamed);
    }

    /// A moved module's types go with it; a type renamed in a nested module is named whole, the module's dots and all.
    @Test
    void theTypesOfANestedModuleAreNamedByItsDottedName() {
        var text = "export struct Bone { length: i32 }\nexport var bones: List<Bone> = [Bone { length: 2 }];";
        vm.load(Source.of("monsters/skeleton.script", text));
        var save = SavedVm.parse(vm.save());

        var asked = new ArrayList<Mismatch>();
        var moved = ENGINE.newVm(printed::add);
        moved.restore(
                save,
                ENGINE.compileAll(List.of(Source.of("undead/skeleton.script", text)), moved.definitions()),
                mismatch -> {
                    asked.add(mismatch);
                    return Resolution.rename("undead.skeleton");
                });
        assertThat(asked).containsExactly(new Mismatch.ModuleMissing("monsters.skeleton"));
        assertThat(moved.evaluateInModule("undead.skeleton", "bones[0].length")).isEqualTo(2);

        asked.clear();
        var renamed = ENGINE.newVm(printed::add);
        renamed.restore(
                save,
                ENGINE.compileAll(
                        List.of(Source.of("monsters/skeleton.script", text.replace("Bone", "Femur"))),
                        renamed.definitions()),
                mismatch -> {
                    asked.add(mismatch);
                    return Resolution.rename("monsters.skeleton.Femur");
                });
        assertThat(asked).containsExactly(new Mismatch.TypeMissing("monsters.skeleton.Bone"));
        assertThat(renamed.evaluateInModule("monsters.skeleton", "bones[0].length"))
                .isEqualTo(2);
        VmInvariants.check(renamed);
    }

    @Test
    void aNestedModuleReloadsAndRoundTrips() {
        vm.loadAll(List.of(
                Source.of("monsters/skeleton.script", "export var kills = 3;\nexport fn hp() -> i32 { return 1; }"),
                Source.of(
                        "game.script", "import monsters.skeleton;\nexport fn hp() -> i32 { return skeleton.hp(); }")));

        vm.reload(List.of(
                Source.of("monsters\\skeleton.script", "export var kills = 0;\nexport fn hp() -> i32 { return 2; }")));

        assertThat(vm.call("game", "hp")).isEqualTo(2);
        assertThat(vm.evaluateInModule("monsters.skeleton", "kills")).isEqualTo(3);
        var restored = ENGINE.newVm(printed::add);
        restored.restore(
                SavedVm.parse(vm.save()),
                ENGINE.compileAll(
                        List.of(
                                Source.of(
                                        "game.script",
                                        "import monsters.skeleton;\n"
                                                + "export fn hp() -> i32 { return skeleton.hp(); }"),
                                Source.of(
                                        "monsters/skeleton.script",
                                        "export var kills = 0;\n" + "export fn hp() -> i32 { return 2; }")),
                        restored.definitions()));
        assertThat(restored.save()).isEqualTo(vm.save());
    }

    @Test
    void aFolderListsItsScriptsByModuleName(@TempDir Path root) throws IOException {
        write(root.resolve("monsters/undead/skeleton.script"), "export fn bones() -> i32 { return 206; }");
        write(root.resolve("monsters/goblin.script"), "print(\"goblin\");");
        write(root.resolve("monsters.script"), "print(\"monsters\");");
        write(root.resolve("game.script"), "import monsters.undead.skeleton;\nprint(\"\u00e9 ${skeleton.bones()}\");");
        write(root.resolve("notes.txt"), "not a script");
        write(root.resolve("monsters/README.md"), "not a script either");
        write(root.resolve("monsters/skeleton.script.bak"), "not a script either");
        Files.createDirectories(root.resolve("empty/inside"));

        var sources = Source.allIn(root);

        assertThat(sources)
                .extracting(Source::name, Source::moduleName)
                .containsExactly(
                        tuple("game.script", "game"),
                        tuple("monsters.script", "monsters"),
                        tuple("monsters/goblin.script", "monsters.goblin"),
                        tuple("monsters/undead/skeleton.script", "monsters.undead.skeleton"));
        vm.loadAll(sources);
        assertThat(printed).containsExactly("monsters", "goblin", "\u00e9 206");
    }

    @Test
    void anEmptyFolderHasNoScripts(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("a/b"));

        assertThat(Source.allIn(root)).isEmpty();
        assertThat(vm.loadAll(Source.allIn(root))).isEmpty();
    }

    @Test
    void aFolderThatGivesNoModuleNameIsNamedInTheError(@TempDir Path root) throws IOException {
        write(root.resolve("my-monsters/skeleton.script"), "");

        assertThatThrownBy(() -> Source.allIn(root))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("source 'my-monsters/skeleton.script' gives no module name: 'my-monsters'");
    }

    @Test
    void twoPathsOfOneModuleNameAreRefused(@TempDir Path root) throws IOException {
        write(root.resolve("a/b.script"), "");
        try {
            write(root.resolve("a\\b.script"), "");
        } catch (InvalidPathException exception) {
            // Only a file system whose file names may hold a '\' has a second path to the module.
            return;
        }

        assertThatThrownBy(() -> Source.allIn(root))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("scripts 'a/b.script' and 'a\\b.script' both give the module name 'a.b'");
    }

    @Test
    void symbolicLinksAreNotFollowed(@TempDir Path root, @TempDir Path elsewhere) throws IOException {
        write(root.resolve("real.script"), "");
        write(elsewhere.resolve("linked/outside.script"), "");
        try {
            Files.createSymbolicLink(root.resolve("link.script"), root.resolve("real.script"));
            Files.createSymbolicLink(root.resolve("folder"), elsewhere.resolve("linked"));
        } catch (UnsupportedOperationException | IOException exception) {
            // A file system without symbolic links has nothing to test here.
            return;
        }

        assertThat(Source.allIn(root)).extracting(Source::name).containsExactly("real.script");
    }

    @Test
    void aRootThatIsNoFolderIsRefused(@TempDir Path root) throws IOException {
        var file = root.resolve("a.script");
        write(file, "");

        assertThatThrownBy(() -> Source.allIn(file)).isInstanceOf(NotDirectoryException.class);
        assertThatThrownBy(() -> Source.allIn(root.resolve("missing"))).isInstanceOf(NotDirectoryException.class);
    }

    @Test
    void aScriptThatIsNotUtf8IsAnIoError(@TempDir Path root) throws IOException {
        Files.write(root.resolve("broken.script"), new byte[] {(byte) 0xC3, (byte) 0x28});

        assertThatThrownBy(() -> Source.allIn(root)).isInstanceOf(IOException.class);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /// Returns the binary name and SHA-256 of each class of `modules`, in order.
    private static List<String> classesOf(List<CompiledModule> modules) {
        var classes = new ArrayList<String>();
        for (var module : modules) {
            for (var generated : module.compilationResult().classes()) {
                classes.add(generated.binaryName() + " " + sha256(generated.classBytes()));
            }
        }
        return classes;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
