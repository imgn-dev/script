package be.imgn.script.docs.examples.tooling;

import be.imgn.script.CompilationException;
import be.imgn.script.CompiledModule;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.SourceAnalysis;
import be.imgn.script.SymbolInfo;
import be.imgn.script.SyntaxNode;
import be.imgn.script.Vm;
import be.imgn.script.Watch;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/// The development tools of a game: an editor's problems, hovers and completions, the texts of a module, a
/// console, watches, a profiler and a list of the running coroutines.
final class DevTools {

    private final List<String> changes = new ArrayList<>();
    private final Engine engine;
    private final Vm vm;

    DevTools(Engine engine, Vm vm) {
        this.engine = engine;
        this.vm = vm;
    }

    /// Analyses the text of an open editor against the definitions of the running VM.
    SourceAnalysis analyze(String name, String text) {
        return engine.analyze(Source.of(name, text), vm.definitions());
    }

    /// Returns the problems panel's lines: one per diagnostic.
    static List<String> problems(SourceAnalysis analysis) {
        return analysis.diagnostics().stream().map(Diagnostic::toString).toList();
    }

    /// Returns what a hover over the name at `line` and `column` shows.
    static String hover(SourceAnalysis analysis, int line, int column) {
        return analysis.symbolAt(line, column)
                .map(symbol -> symbol.kind() + " " + symbol.name() + ": " + symbol.type())
                .orElse("");
    }

    /// Returns the names a completion list offers at `line` and `column`.
    static List<String> complete(SourceAnalysis analysis, int line, int column) {
        return analysis.completionsAt(line, column).stream()
                .map(SymbolInfo::name)
                .toList();
    }

    /// Returns the text of each string `module` writes, with its line: what a translator must see. A string with
    /// interpolations gives its pieces of text.
    static List<String> texts(CompiledModule module) {
        var texts = new ArrayList<String>();
        var pending = new ArrayDeque<SyntaxNode>(List.of(module.analysis().syntaxTree()));
        while (!pending.isEmpty()) {
            var node = pending.pop();
            if (node.kind() == SyntaxNode.Kind.STRING_LITERAL || node.kind() == SyntaxNode.Kind.STRING_PART) {
                texts.add(node.location().line() + ": " + node.value().orElseThrow());
            }
            node.children().reversed().forEach(pending::push);
        }
        return texts;
    }

    /// Runs one line typed in the console, in the scope of `module`, and returns what the console shows.
    String console(String module, String line) {
        try {
            var result = vm.console(module, line);
            return result.text() + " : " + result.type();
        } catch (CompilationException e) {
            return e.diagnostics().stream().map(Diagnostic::render).collect(Collectors.joining());
        } catch (ScriptTrap trap) {
            return "trap: " + trap.getMessage();
        }
    }

    /// Shows each new value of the variable or field `path` of `module` in the watch panel.
    Watch watch(String module, String path) {
        return vm.watch(module, path, () -> changes.add(path + " = " + console(module, path)));
    }

    /// Returns what each module took since the last report, in microseconds.
    List<String> profile() {
        var report = vm.moduleTimings().stream()
                .map(timing ->
                        timing.name() + ": " + timing.calls() + " calls, " + timing.nanoseconds() / 1_000 + " µs")
                .toList();
        vm.resetTimings();
        return report;
    }

    /// Returns the live coroutines: what each runs, who started it, what it waits for and where.
    List<String> coroutines() {
        return vm.inspect().coroutines().stream().map(Object::toString).toList();
    }

    List<String> changes() {
        return changes;
    }
}
