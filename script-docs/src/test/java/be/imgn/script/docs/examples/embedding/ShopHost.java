package be.imgn.script.docs.examples.embedding;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.GlobalVariable;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.IntUnaryOperator;

/// The host of the page: an engine, a VM with the globals of a shop, the modules `shop` and `prices`, the calls
/// into them and the frames that advance the VM's clock.
final class ShopHost {

    private final List<String> console = new ArrayList<>();
    private final List<ScriptTrap> traps = new ArrayList<>();
    private final Engine engine;
    private final Vm vm;
    private final GlobalVariable gold;
    private final GlobalVariable hour;

    ShopHost() {
        engine = engine();
        vm = engine.newVm(console::add);
        gold = vm.defineVariable("party.gold", ScriptType.I32, 30);
        hour = vm.defineReadOnlyVariable("world.hour", ScriptType.I32, 8);
        vm.defineFunction(
                "dice.roll", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
    }

    /// Returns the engine of the shop: a constant and a function every VM of it starts with.
    static Engine engine() {
        return Engine.builder()
                .defineConstant("rules.maxStack", ScriptType.I32, 99)
                .defineFunction("xp.forLevel", IntUnaryOperator.class, level -> level * level * 100)
                .build();
    }

    /// Loads both modules, `shop` first in the list although it imports `prices`.
    void load() {
        vm.loadAll(List.of(
                Source.of("shop.script", script("shop.script")), Source.of("prices.script", script("prices.script"))));
    }

    /// Loads every script of the folder `scripts`, at any depth, each named after its path.
    void loadFolder(Path scripts) throws IOException {
        vm.loadAll(Source.allIn(scripts));
    }

    /// Buys an item through the boxed call, and returns whether the shop sold it.
    boolean buy(String item) {
        var sold = (Boolean) vm.call("shop", "buy", item);
        return Objects.requireNonNull(sold);
    }

    /// Sends the cart through a typed entry point.
    void sendCart() {
        Runnable sendCart = vm.function("shop", "sendCart", Runnable.class);
        sendCart.run();
    }

    /// Runs one frame of `dt` seconds.
    void frame(float dt) {
        try {
            vm.advance(dt);
        } catch (ScriptTrap trap) {
            // The coroutine that trapped has ended; the others went on.
            traps.add(trap);
        }
    }

    /// Compiles `source` on `executor`, against a snapshot of the VM's definitions, and installs it on the VM's
    /// thread, the calling thread.
    CompiledModule compileInBackground(Source source, Executor executor) {
        var definitions = vm.definitions();
        var compiling = CompletableFuture.supplyAsync(() -> engine.compile(source, definitions), executor);
        // ... the game goes on with its frames meanwhile ...
        var module = compiling.join();
        vm.install(module);
        return module;
    }

    /// Sets the hour scripts read, which they cannot assign.
    void setHour(int value) {
        hour.setInt(value);
    }

    Vm vm() {
        return vm;
    }

    int gold() {
        return gold.getInt();
    }

    List<String> console() {
        return console;
    }

    List<ScriptTrap> traps() {
        return traps;
    }

    static String script(String name) {
        try (var in = Objects.requireNonNull(ShopHost.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
