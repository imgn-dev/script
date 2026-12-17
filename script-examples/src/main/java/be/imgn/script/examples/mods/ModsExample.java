package be.imgn.script.examples.mods;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/// A game host that runs untrusted mods, so that no mod can freeze the game or exhaust its memory.
///
/// The engine is built **with metering** and **limits** on each call: an execution budget, an allocation budget
/// and a maximum size of the VM. A host raise of the event `tick` gives each module's handlers a share of their
/// own, so a mod that spends its share traps alone, and the others run.
///
/// Four modules are loaded: the game's own `game`, which keeps the treasury and the shop, and three mods:
///
/// - `bounty` adds 10 gold to the treasury on every tick;
/// - `forever` loops forever on every tick, and traps with `execution budget exceeded`;
/// - `hoarder` keeps every coin it makes in a list that grows without bound, and traps with
///   `allocation budget exceeded`.
///
/// The host's **event trap listener** reports each handler's trap, and the VM **counts the faults** of each
/// module. After each tick, the host **disables** a mod whose fault count reached [#FAULTS_BEFORE_DISABLING]: its
/// handlers are skipped from then on. Last, the game buys more items than its shop has in a **transactional call**:
/// the call traps halfway, and the transaction puts the treasury and the inventory back as they were.
public final class ModsExample {

    /// How many faults a mod may make before the host disables it.
    static final int FAULTS_BEFORE_DISABLING = 3;

    /// The steps each mod may take per tick: about a millisecond of script code.
    private static final long EXECUTION_BUDGET = 1_000_000;

    /// The bytes each mod may allocate per tick.
    private static final long ALLOCATION_BUDGET = 1L << 20;

    /// The bytes of live script data the whole VM may hold.
    private static final long MAX_VM_SIZE = 16L << 20;

    /// How many items the game tries to buy: one more than its shop sells.
    private static final int ITEMS_TO_BUY = 4;

    private static final int TICKS = 5;

    private static final float TICK_SECONDS = 0.05f;

    private static final List<String> MODS = List.of("bounty", "forever", "hoarder");

    private final PrintStream out;
    private final Vm vm;

    private ModsExample(PrintStream out) {
        this.out = out;
        vm = newEngine().newVm(out::println);
        vm.setEventTrapListener((path, trap) -> out.println("  " + describe(trap) + " in a handler of " + path + "."));
    }

    /// Runs the example, printing the story to the standard output.
    ///
    /// @param args ignored
    public static void main(String[] args) {
        run(System.out);
    }

    /// Runs the example, printing the story to `out`. The story is the same on every run.
    ///
    /// @param out where the host and the scripts print
    public static void run(PrintStream out) {
        new ModsExample(out).play();
    }

    /// The metered engine, with the event `tick` and the limits of each call.
    static Engine newEngine() {
        return Engine.builder()
                .metering(true)
                .limits(ResourceLimits.DEFAULT
                        .withExecutionBudget(EXECUTION_BUDGET)
                        .withAllocationBudget(ALLOCATION_BUDGET)
                        .withMaxVmSize(MAX_VM_SIZE))
                .declareEvent("tick", ScriptType.F32)
                .build();
    }

    private void play() {
        var modules = vm.loadAll(List.of(
                resource("mods/game.script"),
                resource("mods/bounty.script"),
                resource("mods/forever.script"),
                resource("mods/hoarder.script")));
        out.println("Loaded "
                + String.join(
                        ", ", modules.stream().map(CompiledModule::moduleName).toList()) + ".");
        var treasury = vm.function("game", "treasury", IntSupplier.class);
        for (var tick = 1; tick <= TICKS; tick++) {
            out.println("[tick " + tick + "]");
            vm.raise("tick", TICK_SECONDS);
            disableFailingMods();
            out.println("  The treasury holds " + treasury.getAsInt() + " gold.");
        }
        shop(treasury);
    }

    private void disableFailingMods() {
        for (var mod : MODS) {
            if (vm.isModuleEnabled(mod) && vm.faultCount(mod) >= FAULTS_BEFORE_DISABLING) {
                vm.disableModule(mod);
                out.println("  The mod " + mod + " made " + vm.faultCount(mod) + " faults: it is disabled.");
            }
        }
    }

    private void shop(IntSupplier treasury) {
        var buy = vm.function("game", "buy", IntConsumer.class);
        var items = vm.function("game", "items", IntSupplier.class);
        out.println("The game buys " + ITEMS_TO_BUY + " items in a transactional call, with " + treasury.getAsInt()
                + " gold and " + items.getAsInt() + " items.");
        try {
            vm.transaction(() -> buy.accept(ITEMS_TO_BUY));
        } catch (ScriptTrap trap) {
            out.println("  " + describe(trap) + ": the call is rolled back.");
        }
        out.println("  The treasury holds " + treasury.getAsInt() + " gold and " + items.getAsInt() + " items.");
    }

    private static String describe(ScriptTrap trap) {
        var limit = trap.limit();
        var description =
                "The module " + trap.moduleName() + " trapped: " + trap.kind().description();
        return limit.isPresent() ? description + " (limit " + limit.getAsLong() + ")" : description;
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = ModsExample.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("the resource " + name + " is missing");
            }
            var module = name.substring(name.lastIndexOf('/') + 1, name.length() - ".script".length());
            return Source.of(name, new String(input.readAllBytes(), StandardCharsets.UTF_8))
                    .withModuleName(module);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
