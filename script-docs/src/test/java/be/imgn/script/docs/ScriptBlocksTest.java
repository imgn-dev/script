package be.imgn.script.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Every `script` block of the guide compiles and runs as its comments say ([ScriptCheck]), and every script that
/// a Java example loads is a `script` block of its page, so that the reader sees the script the example runs.
class ScriptBlocksTest {

    private static final String TYPE_ERROR =
            "let a: i32 = \"a\"; // expect error E0210: expected a value of type 'i32', found 'string'";

    private final ScriptCheck check = new ScriptCheck();

    @Test
    void everyScriptBlockCompilesAndRunsAsItsCommentsSay() {
        var problems = new ArrayList<String>();
        var checked = 0;
        for (var block : Guide.blocks()) {
            if (Fence.parse(block.info()).map(fence -> fence.kind().isScript()).orElse(false)) {
                checked++;
                problems.addAll(check.check(block));
            }
        }
        assertThat(checked).isPositive();
        assertThat(problems).isEmpty();
    }

    @Test
    void everyScriptOfTheExamplesIsABlockOfItsPage() {
        var problems = new ArrayList<String>();
        var blocks = Guide.blocks();
        for (var page : Guide.pages()) {
            for (var file : Guide.files(Guide.SCRIPTS.resolve(Guide.examplePackage(page)))) {
                var lines = Guide.lines(file);
                if (blocks.stream()
                        .noneMatch(block -> block.page().equals(page)
                                && block.info().startsWith("script")
                                && block.lines().equals(lines))) {
                    problems.add(file + " is no script block of " + page);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void comparesWhatABlockPrints() {
        assertThat(check("script", """
                        fn twice(x: i32) -> i32 { return x * 2; }
                        print(twice(2)); // expect: 4
                        print("a\\nb"); // expect: a
                        // expect: b
                        """)).isEmpty();
        assertThat(check("script", "print(5); // expect: 4")).containsExactly("checks.md:1: prints [5], not [4]");
    }

    @Test
    void comparesTheDiagnosticsOfAnInvalidBlock() {
        assertThat(check("script invalid", TYPE_ERROR)).isEmpty();
        assertThat(check("script invalid", "let a: i32 = \"a\"; // expect error E0210: wrong"))
                .singleElement()
                .asString()
                .startsWith("checks.md:1: reports [line 1: error E0210: ");
    }

    @Test
    void comparesTheTrapOfATrapBlock() {
        assertThat(check("script trap", """
                        let zero = 0;
                        print(1); // expect: 1
                        print(1 / zero); // expect trap: integer division by zero
                        """)).isEmpty();
        assertThat(check("script trap", "let zero = 0;\nprint(1 / zero);\n// expect trap: integer division by zero"))
                .containsExactly("checks.md:1: traps at line 2: integer division by zero, not at line 3: integer "
                        + "division by zero");
    }

    @Test
    void requiresTheFenceThatMarksAFailure() {
        assertThat(check("script", "let zero = 0;\nprint(1 / zero); // expect trap: integer division by zero"))
                .containsExactly("checks.md:1: a block with an expected trap is fenced as 'script trap', and only "
                        + "such a block");
        assertThat(check("script trap", "print(1);  // expect: 1"))
                .contains("checks.md:1: a block with an expected trap is fenced as 'script trap', and only such a "
                        + "block");
        assertThat(check("script", TYPE_ERROR))
                .containsExactly("checks.md:1: a block with an expected error is fenced as 'script invalid', and "
                        + "only such a block");
    }

    @Test
    void loadsTheModulesOfABlockInOrder() {
        assertThat(check("script", """
                        // module: shop
                        export fn price() -> i32 { return 30; }

                        // module: hall
                        import shop;
                        print(shop.price()); // expect: 30
                        """)).isEmpty();
    }

    @Test
    void runsOnTheFixtureItsFenceNames() {
        assertThat(check("script fixture=Heroes", "print(hero.name()); // expect: Aria"))
                .isEmpty();
        assertThat(check("script fixture=Ticking", """
                        var ticks = 0;
                        export fn tick() {
                            ticks += 1;
                            print("tick ${ticks}"); // expect: tick 1
                            // expect: tick 2
                        }
                        """)).isEmpty();
    }

    @Test
    void rejectsADirectiveThatDoesNotParse() {
        assertThat(check("script", "print(1); // expect 1"))
                .contains("checks.md:1: line 1: a directive that does not parse, or a second trap, or a module "
                        + "line after code: // expect 1");
    }

    private List<String> check(String info, String code) {
        return check.check(new Guide.Block("checks.md", 1, info, code.lines().toList()));
    }
}
