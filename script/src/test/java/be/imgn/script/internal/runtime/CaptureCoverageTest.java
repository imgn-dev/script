package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Table 3 of milestone 6 design 13: each capture source of design 1.3, holding a list, × each change that can
/// follow the capture × the lambda's form. An allocating lambda is stored in a module list, the change runs,
/// then the lambda prints what it captured: the list as it was (capture by value); the module list is then
/// emptied, which releases the lambdas and their captures. A direct lambda (design 2.2), bound to a `let`
/// local, is called after the change, in the same scope; a scoped one is passed to a helper whose later
/// argument makes the change (F11 rule 3); an inlined one (design 4.2), passed to `any`, prints from its body,
/// then the change follows in the same scope. [VmInvariants#check] runs after each step, and the borrow checker,
/// whose capture-version check guards the lambda's reads and whose arena poisons popped scoped values, is on.
class CaptureCoverageTest {

    /// The declarations every program starts with: the module list holding the lambdas, and the struct the
    /// struct sources use.
    private static final String PRELUDE = """
            var fs: List<fn() -> string> = [];
            fn apply(f: fn() -> string, n: i32) -> string { return f(); }
            struct T { items: List<i32>, n: i32 }
            """;

    /// The creation of the lambda: it captures what `@READ@` names and prints its length and first element.
    private static final String CREATE = "fs.add(fn() => \"${@READ@.length}:${@READ@[0]}\");";

    /// The creation of a direct lambda, then the change `@NOW@`, then its call.
    private static final String CREATE_DIRECT =
            "let g = fn() => \"${@READ@.length}:${@READ@[0]}\";\n@NOW@\nprint(g());";

    /// The creation of a scoped lambda, passed to `apply`, whose later argument makes the change `@NOW@`.
    private static final String CREATE_SCOPED = "print(apply(fn() => \"${@READ@.length}:${@READ@[0]}\", { @NOW@ 0 }));";

    /// The creation of an inlined lambda (design 2.2), passed to `any`, whose body prints what it captured, then
    /// the change `@NOW@`.
    private static final String CREATE_INLINED =
            "let seen = [0].any(fn(z) => {\nprint(\"${@READ@.length}:${@READ@[0]}\");\nz == 0\n});\n@NOW@";

    private static final List<CaptureSource> SOURCES = List.of(
            new CaptureSource("var local", "", "var c = [1, 2];\n@CREATE@\n@CHANGE@", "c", "c"),
            new CaptureSource("let local", "", "let c = [1, 2];\n@CREATE@", "c", ""),
            new CaptureSource(
                    "let local copied from a var",
                    "",
                    "var base = [1, 2];\nlet c = base;\n@CREATE@\n@CHANGE@",
                    "c",
                    "base"),
            new CaptureSource("parameter", "fn source(c: List<i32>) {\n@CREATE@\n}", "source([1, 2]);", "c", ""),
            new CaptureSource(
                    "parameter of a changed list",
                    "var base = [1, 2];\nfn source(c: List<i32>) {\n@CREATE@\n@CHANGE@\n}",
                    "base = [1, 2];\nsource(base);",
                    "c",
                    "base"),
            new CaptureSource(
                    "self",
                    "struct H {\n    items: List<i32>,\n    fn source(self) {\n@CREATE@\n    }\n}",
                    "H { items: [1, 2] }.source();",
                    "self.items",
                    ""),
            new CaptureSource("loop variable", "", "for c in [[1, 2]] {\n@CREATE@\n}", "c", ""),
            new CaptureSource(
                    "loop variable of a changed list",
                    "",
                    "var rows = [[1, 2]];\nfor c in rows {\n@CREATE@\n}\n@CHANGE@",
                    "c",
                    "rows[0]"),
            new CaptureSource(
                    "pattern binding",
                    "",
                    "let o: Option<List<i32>> = Some([1, 2]);\nif let Some(c) = o {\n@CREATE@\n}",
                    "c",
                    ""),
            new CaptureSource(
                    "match binding",
                    "",
                    "let o: Option<List<i32>> = Some([1, 2]);\nmatch o {\n    Some(c) => {\n@CREATE@\n    }\n"
                            + "    None => {}\n}",
                    "c",
                    ""),
            new CaptureSource(
                    "for var alias", "", "var rows = [[1, 2]];\nfor var c in rows {\n@CREATE@\n@CHANGE@\n}", "c", "c"),
            new CaptureSource(
                    "lambda parameter", "", "let outer = fn(c: List<i32>) {\n@CREATE@\n};\nouter([1, 2]);", "c", ""),
            new CaptureSource(
                    "capture of the enclosing lambda",
                    "",
                    "var c = [1, 2];\nlet outer = fn() {\n@CREATE@\n};\nouter();\n@CHANGE@",
                    "c",
                    "c"),
            new CaptureSource(
                    "struct local", "", "var t = T { items: [1, 2], n: 0 };\n@CREATE@\n@CHANGE@", "t.items", "t.items"),
            new CaptureSource(
                    "struct pinned by a for var",
                    "",
                    "var t = T { items: [1, 2], n: 0 };\nfor var e in t.items {\n@CREATE@\ne = 9;\nbreak;\n}\n"
                            + "@CHANGE@",
                    "t.items",
                    "t.items"),
            new CaptureSource(
                    "element of a list pinned by a for var",
                    "",
                    "var rows = [[1, 2], [3]];\nfor var row in rows {\nlet c = rows[0];\n@CREATE@\n"
                            + "row = [5];\nbreak;\n}\n@CHANGE@",
                    "c",
                    "rows[0]"));

    /// The changes that follow the capture, of the place `@PLACE@`.
    private static final List<String> CHANGES = List.of(
            "",
            "@PLACE@ = [7];",
            "@PLACE@.add(9);",
            "@PLACE@[0] = 9;",
            "@PLACE@[0] += 5;",
            "@PLACE@.removeAt(0);",
            "@PLACE@.clear();",
            "for var e in @PLACE@ { e = 9; }");

    /// The sources whose change follows the creation outside its scope: inside it, the captured local is
    /// immutable (E0216) or the list pinned by the loop (E0285, `collection is borrowed`), so the direct and
    /// scoped forms, which make the change in the creation's scope, run them without a change.
    private static final Set<String> CHANGED_OUT_OF_SCOPE =
            Set.of("capture of the enclosing lambda", "struct pinned by a for var");

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var form : Form.values()) {
            for (var source : SOURCES) {
                var unchanged = source.place().isEmpty()
                        || (form != Form.ALLOCATING && CHANGED_OUT_OF_SCOPE.contains(source.name()));
                var changes = unchanged ? List.of("") : CHANGES;
                for (var change : changes) {
                    var name = form + ", " + source.name() + ", " + (change.isEmpty() ? "no change" : change);
                    cases.add(Arguments.of(name, program(form, source, change)));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void aCaptureKeepsItsValueThroughEveryLaterChangeWithExactCounts(String name, String program) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("capture.script", program));
        VmInvariants.check(vm);
        vm.function("capture", "run", Runnable.class).run();
        VmInvariants.check(vm);
        vm.function("capture", "show", Runnable.class).run();
        VmInvariants.check(vm);
        vm.function("capture", "release", Runnable.class).run();
        VmInvariants.check(vm);

        assertThat(lines).containsExactly("2:1");
    }

    /// A scoped lambda capturing a collection on the path of an enclosing `for var`, with a later operand of
    /// the call writing through the loop's alias: the capture is an operand read, so the write is E0289 (design
    /// F11 rule 3), whatever path leads to the captured collection.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "var rows = [[1, 2]];\nfor var c in rows {\n"
                        + "print(apply(fn() => \"${rows.length}\", { c[0] = 9; 0 }));\n}",
                "var rows = [[1, 2]];\nfor var c in rows {\n"
                        + "print(apply(fn() => \"${rows[0][0]}\", { c = [9]; 0 }));\n}",
                "var t = T { items: [1, 2], n: 0 };\nfor var e in t.items {\n"
                        + "print(apply(fn() => \"${t.n}\", { e = 9; 0 }));\n}",
                "var grid = [[[1]]];\nfor var row in grid[0] {\nfor var c in row {\n"
                        + "print(apply(fn() => \"${grid.length}\", { c = 9; 0 }));\n}\n}"
            })
    void aScopedCaptureOnTheLoopsPathBeforeAnAliasWriteIsE0289(String code) {
        var program = PRELUDE + "export fn run() {\n" + code + "\n}\n";
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(_ -> {});

        assertThatThrownBy(() -> vm.load(Source.of("capture.script", program)))
                .isInstanceOfSatisfying(
                        CompilationException.class,
                        failure -> assertThat(failure.diagnostics())
                                .filteredOn(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                                .extracting(Diagnostic::code)
                                .containsExactly("E0289"));
    }

    /// Returns the program of `source` with the change `text` and a lambda of form `form`: the prelude, the
    /// source's declarations, `run`, which creates the lambda and makes the change, `show`, which calls the stored
    /// lambdas, and `release`, which drops them. A direct or scoped lambda makes the change itself, right after
    /// its creation or as the later argument of its call.
    private static String program(Form form, CaptureSource source, String text) {
        var now = text.replace("@PLACE@", source.place());
        var template = switch (form) {
            case ALLOCATING -> CREATE;
            case DIRECT -> CREATE_DIRECT.replace("@NOW@", now);
            case SCOPED -> CREATE_SCOPED.replace("@NOW@", now);
            case INLINED -> CREATE_INLINED.replace("@NOW@", now);
        };
        var create = template.replace("@READ@", source.read());
        var change = form == Form.ALLOCATING ? text : "";
        var code = source.runCode()
                .replace("@CREATE@", create)
                .replace("@CHANGE@", change.replace("@PLACE@", source.place()));
        var declarations = source.moduleCode()
                .replace("@CREATE@", create)
                .replace("@CHANGE@", change.replace("@PLACE@", source.place()));
        return PRELUDE
                + declarations + "\n"
                + "export fn run() {\n" + code + "\n}\n"
                + "export fn show() {\n    for f in fs { print(f()); }\n}\n"
                + "export fn release() {\n    fs = [];\n}\n";
    }

    /// The form of the lambda (design 2.2).
    enum Form {
        ALLOCATING,
        DIRECT,
        SCOPED,
        INLINED
    }

    /// A source of a capture: the declarations at module level and the code of `run`, each a template where
    /// `@CREATE@` creates the lambda and `@CHANGE@` is the change; what the lambda reads, and the place the
    /// change writes, empty when nothing can change the captured list.
    record CaptureSource(String name, String moduleCode, String runCode, String read, String place) {}
}
