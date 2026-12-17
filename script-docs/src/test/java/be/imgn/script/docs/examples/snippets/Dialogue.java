package be.imgn.script.docs.examples.snippets;

import be.imgn.script.CompilationException;
import be.imgn.script.CompiledSnippet;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;

/// An elder's dialogue: lines whose conditions are snippets, compiled once and evaluated whenever the dialogue
/// opens.
final class Dialogue {

    private final List<Line> lines = new ArrayList<>();
    private final List<Diagnostic> problems = new ArrayList<>();
    private final Vm vm;

    Dialogue(Vm vm) {
        this.vm = vm;
    }

    /// Defines on `vm` the globals the conditions use.
    static void define(Vm vm) {
        vm.defineVariable("party.gold", ScriptType.I32, 30);
        vm.defineReadOnlyVariable("character.current.MOD", ScriptType.I32, 2);
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
    }

    /// Adds a line that the elder says when `condition` holds.
    void addLine(String text, String condition) {
        try {
            lines.add(new Line(text, vm.snippet(condition, BooleanSupplier.class)));
        } catch (CompilationException e) {
            problems.addAll(e.diagnostics());
        }
    }

    /// Returns the lines whose conditions hold now.
    List<String> available() {
        var available = new ArrayList<String>();
        for (var line : lines) {
            if (line.condition().getAsBoolean()) {
                available.add(line.text());
            }
        }
        return available;
    }

    /// Compiles `condition` on `executor`, and returns its handle, installed on the VM's thread, the calling one.
    BooleanSupplier precompile(Engine engine, String condition, Executor executor) {
        var definitions = vm.definitions();
        var compiling = CompletableFuture.supplyAsync(
                () -> engine.compileSnippet(condition, ScriptType.BOOL, definitions), executor);
        CompiledSnippet snippet = compiling.join();
        return vm.snippet(snippet, BooleanSupplier.class);
    }

    /// Lets the module `loadedDice` replace the host's `roll`.
    void allowLoadedDice() {
        vm.permitReplacement("roll", "loadedDice");
    }

    List<Diagnostic> problems() {
        return problems;
    }

    /// A line of the dialogue and its condition.
    private record Line(String text, BooleanSupplier condition) {}
}
