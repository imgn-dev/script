package be.imgn.script.docs.examples.saving;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import be.imgn.script.UnsupportedSaveVersionException;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/// The host of the page: it starts a campaign, saves it, and loads a save into a new VM, with the same scripts or
/// with a newer version of them.
final class Campaign {

    /// Resolves what changed between `camp.script` and `camp-v2.script`.
    static final Migration CAMP_V2 = mismatch -> switch (mismatch) {
        case Mismatch.VariableMissing missing when missing.variable().equals("bag") -> Resolution.rename("backpack");
        case Mismatch.CoroutineChanged _ -> Resolution.reset();
        default -> Resolution.fail();
    };

    private final Engine engine = engine();
    private final Consumer<String> console;

    Campaign(Consumer<String> console) {
        this.console = console;
    }

    /// Returns the engine of the campaign, which saves captains through their codec.
    static Engine engine() {
        return Engine.builder()
                .declareClass(Captain.class)
                .declareCodec("captain", Captain.class, new CaptainCodec())
                .build();
    }

    /// Starts a new campaign with the first version of the camp.
    Vm newGame() {
        var vm = engine.newVm(console::accept);
        vm.load(Source.of("camp.script", script("camp.script")));
        return vm;
    }

    /// Loads `bytes`, a save, into a new VM, with the camp's script `campScript`, resolving changes with
    /// `migration`.
    Vm loadGame(byte[] bytes, String campScript, Migration migration) {
        var vm = engine.newVm(console::accept);
        var modules = engine.compileAll(List.of(Source.of("camp.script", campScript)), vm.definitions());
        var resolved = vm.restore(SavedVm.parse(bytes), modules, migration);
        resolved.forEach(mismatch -> console.accept("migrated: " + mismatch.description()));
        return vm;
    }

    /// Loads `bytes` as [#loadGame] does, and tells the player instead when this version of the game cannot read
    /// the save.
    Optional<Vm> tryLoad(byte[] bytes, String campScript) {
        try {
            return Optional.of(loadGame(bytes, campScript, Migration.DEFAULT));
        } catch (UnsupportedSaveVersionException unsupported) {
            console.accept(
                    unsupported.isNewer()
                            ? "This save was made by a newer version of the game: please update."
                            : "This save is too old for this version of the game.");
            return Optional.empty();
        }
    }

    /// Saves the camp's state only, without the state of the mods, which start afresh at every load.
    byte[] saveCampOnly(Vm vm) {
        return vm.save(Set.of("camp"));
    }

    static String script(String name) {
        try (var in = Objects.requireNonNull(Campaign.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
