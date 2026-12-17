package be.imgn.script.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/// Every `java` block of the guide is code the build compiles and the tests run: it occurs verbatim, leading
/// indentation aside, in its page's example package or among its page's module examples.
class ExampleBlocksTest {

    @Test
    void everyJavaBlockOccursInItsPagesExamples() {
        var missing = new ArrayList<String>();
        var checked = 0;
        for (var block : Guide.blocks()) {
            if (block.info().equals("java")) {
                checked++;
                var page = Guide.examplePackage(block.page());
                var files = Stream.concat(
                                Guide.files(Guide.EXAMPLES.resolve(page)).stream(),
                                Guide.files(Guide.MODULES.resolve(page)).stream())
                        .toList();
                if (files.stream().noneMatch(file -> Guide.occursIn(block.lines(), Guide.lines(file)))) {
                    missing.add(block + " is not in " + Guide.EXAMPLES.resolve(page) + " nor "
                            + Guide.MODULES.resolve(page));
                }
            }
        }
        assertThat(checked).isPositive();
        assertThat(missing).isEmpty();
    }

    @Test
    void theSetupNamesTheLibrary() {
        var setup = String.join(
                "\n",
                Guide.blocks().stream()
                        .filter(block ->
                                block.page().equals("index.md") && block.info().equals("xml"))
                        .flatMap(block -> block.lines().stream())
                        .toList());

        assertThat(setup).contains("<groupId>be.imgn.script</groupId>").contains("<artifactId>script</artifactId>");
    }

    @Test
    void theRuleIgnoresIndentationOnly() {
        List<String> file = List.of("class A {", "    void a() {", "", "        b();", "    }", "}");

        assertThat(Guide.occursIn(List.of("void a() {", "", "    b();", "}"), file))
                .isTrue();
        assertThat(Guide.occursIn(List.of("void a() {", "    b();", "}"), file)).isFalse();
        assertThat(Guide.occursIn(List.of("void a() {", "", "  b();", "}"), file))
                .isFalse();
    }
}
