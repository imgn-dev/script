package be.imgn.script.docs;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteGeneratorTest {

    @TempDir
    Path repository;

    private Path markdown;
    private Path language;
    private Path theme;
    private Path output;

    @BeforeEach
    void createTheme() throws IOException {
        markdown = Files.createDirectories(repository.resolve("guide"));
        language = Files.createDirectories(repository.resolve("docs/language"));
        theme = Files.createDirectories(repository.resolve("theme"));
        output = repository.resolve("output");
        write(
                theme.resolve("template.html"),
                "<title>{{title}}</title>\n<link href=\"{{root}}style.css\">\n<nav>{{navigation}}</nav>\n{{content}}");
        write(theme.resolve("style.css"), "body {}");
        write(language.resolve("README.md"), "# The language\n");
        reference("docs/language/README.md");
    }

    @Test
    void writesEachPageInTheTemplateInNavigationOrder() throws IOException {
        page("index.md", "# imgn script\n\nA scripting language.");
        page("modules.md", "# Modules & imports\n\nModules.");
        pages("index.md", "modules.md");
        write(language.resolve("01-overview.md"), "## 1. Overview *(M0, M1)*\n\nThe language.");
        write(repository.resolve("docs/DIAGNOSTICS.md"), "# Diagnostics\n");
        reference("docs/language/README.md", "docs/language/01-overview.md", "docs/DIAGNOSTICS.md");

        generate();

        assertThat(output.resolve("index.html"))
                .content(UTF_8)
                .contains("<title>imgn script</title>")
                .contains("<link href=\"style.css\">")
                .contains("""
                        <h2>Guide</h2>
                        <ul>
                        <li><a href="index.html" aria-current="page">imgn script</a></li>
                        <li><a href="modules.html">Modules &amp; imports</a></li>
                        </ul>
                        <h2>Language reference</h2>
                        <ul>
                        <li><a href="reference/index.html">The language</a></li>
                        <li><a href="reference/01-overview.html">1. Overview</a></li>
                        <li><a href="reference/diagnostics.html">Diagnostics</a></li>
                        </ul>""")
                .contains("<p>A scripting language.</p>");
        assertThat(output.resolve("modules.html"))
                .content(UTF_8)
                .contains("<title>Modules &amp; imports · imgn script</title>")
                .contains("<li><a href=\"modules.html\" aria-current=\"page\">");
        assertThat(output.resolve("reference/01-overview.html"))
                .content(UTF_8)
                .contains("<title>1. Overview · imgn script</title>")
                .contains("<link href=\"../style.css\">")
                .contains("<li><a href=\"../index.html\">imgn script</a></li>")
                .contains("<li><a href=\"01-overview.html\" aria-current=\"page\">1. Overview</a></li>")
                .contains("<h2 id=\"1-overview-m0-m1\">1. Overview <em>(M0, M1)</em></h2>");
        assertThat(output.resolve("style.css")).hasContent("body {}");
        assertThat(output.resolve("template.html")).doesNotExist();
    }

    @Test
    void identifiesHeadingsAsGitHubDoes() throws IOException {
        page("index.md", """
                # imgn script

                ## Where is `main`?

                ## Where is `main`?

                ### 5.1 Variables *(local M1)*

                ### Über_alles
                """);
        pages("index.md");

        generate();

        assertThat(output.resolve("index.html"))
                .content(UTF_8)
                .contains("<h1 id=\"imgn-script\">imgn script</h1>")
                .contains("<h2 id=\"where-is-main\">")
                .contains("<h2 id=\"where-is-main-1\">")
                .contains("<h3 id=\"51-variables-local-m1\">")
                .contains("<h3 id=\"über_alles\">");
    }

    @Test
    void resolvesLinks() throws IOException {
        page("index.md", """
                # imgn script

                [Modules](modules.md), [imports](modules.md#imports), [above](#imgn-script), \
                [web](https://example.com/a.md), [Engine](api:be.imgn.script.Engine), \
                [Builder](api:be.imgn.script.Engine.Builder), [types](../docs/language/04-types.md#41-overview), \
                [design](../docs/design/README.md), [milestones](../docs/milestones)
                """);
        page("modules.md", "# Modules\n\n## Imports\n");
        pages("index.md", "modules.md");
        write(language.resolve("04-types.md"), """
                ## 4. Types

                ### 4.1 Overview

                [Back](README.md), [guide](../../guide/modules.md#imports), [Vm](api:be.imgn.script.Vm), \
                [design](../design/README.md#layout)
                """);
        reference("docs/language/README.md", "docs/language/04-types.md");
        write(Files.createDirectories(repository.resolve("docs/design")).resolve("README.md"), "# Design\n");
        Files.createDirectories(repository.resolve("docs/milestones"));

        generate();

        assertThat(output.resolve("index.html"))
                .content(UTF_8)
                .contains("<a href=\"modules.html\">Modules</a>")
                .contains("<a href=\"modules.html#imports\">imports</a>")
                .contains("<a href=\"#imgn-script\">above</a>")
                .contains("<a href=\"https://example.com/a.md\">web</a>")
                .contains("<a href=\"api/latest/be.imgn.script/be/imgn/script/Engine.html\">Engine</a>")
                .contains("<a href=\"api/latest/be.imgn.script/be/imgn/script/Engine.Builder.html\">Builder</a>")
                .contains("<a href=\"reference/04-types.html#41-overview\">types</a>")
                .contains("<a href=\"https://github.com/imgn-dev/script/blob/main/docs/design/README.md\">design</a>")
                .contains("<a href=\"https://github.com/imgn-dev/script/tree/main/docs/milestones\">milestones</a>");
        assertThat(output.resolve("reference/04-types.html"))
                .content(UTF_8)
                .contains("<a href=\"index.html\">Back</a>")
                .contains("<a href=\"../modules.html#imports\">guide</a>")
                .contains("<a href=\"../api/latest/be.imgn.script/be/imgn/script/Vm.html\">Vm</a>")
                .contains("<a href=\"https://github.com/imgn-dev/script/blob/main/docs/design/README.md#layout\">");
    }

    @Test
    void reportsEveryProblem() throws IOException {
        page("index.md", """
                # imgn script

                [a](missing.md) [b](modules.md#nowhere) [c](#nowhere) [d](other.txt)
                [e](api:be.imgn.script.Nothing) [f](api:java.lang.String)
                [g](api:be.imgn.script.internal.vm.EngineState)
                ![i](picture.png)
                """);
        page("modules.md", "No title.");
        page("unlisted.md", "# Unlisted");
        pages("index.md", "modules.md", "modules.md", "absent.md", "notes.txt");
        write(language.resolve("01-overview.md"), "No heading. [x](02-types.md)");
        write(language.resolve("03-unlisted.md"), "## 3. Unlisted");
        reference(
                "docs/language/README.md",
                "docs/language/01-overview.md",
                "docs/language/01-overview.md",
                "docs/language/absent.md",
                "../outside.md");

        assertThatIllegalStateException().isThrownBy(this::generate).withMessage("""
                        The site has problems:
                          modules.md: no level-1 heading for the title
                          pages.txt: modules.md is listed twice
                          pages.txt: no page absent.md
                          pages.txt: no page notes.txt
                          unlisted.md: not listed in pages.txt
                          docs/language/01-overview.md: no heading for the title
                          reference.txt: docs/language/01-overview.md is listed twice
                          reference.txt: no page docs/language/absent.md
                          reference.txt: no page ../outside.md
                          docs/language/03-unlisted.md: not listed in reference.txt
                          index.md: broken link to missing.md
                          index.md: no heading nowhere in modules.md
                          index.md: no heading nowhere in index.md
                          index.md: broken link to other.txt
                          index.md: no API documentation for be.imgn.script.Nothing
                          index.md: no API documentation for java.lang.String
                          index.md: no API documentation for be.imgn.script.internal.vm.EngineState
                          index.md: images are not supported: picture.png
                          docs/language/01-overview.md: broken link to 02-types.md""");
        assertThat(output).doesNotExist();
    }

    @Test
    void reportsASecondTitleAnInsecureLinkAndAnEmptyLink() throws IOException {
        page("index.md", """
                # imgn script

                [web](http://example.com) [nothing]()

                # Another title
                """);
        pages("index.md");

        assertThatIllegalStateException().isThrownBy(this::generate).withMessage("""
                        The site has problems:
                          index.md: 2 level-1 headings; a page has one, its title
                          index.md: insecure link, use https: http://example.com
                          index.md: empty link destination""");
    }

    @Test
    void reportsRawHtml() throws IOException {
        page("index.md", """
                # imgn script

                <div class="note">
                Raw.
                </div>

                Some <b>bold</b> text.

                ```xml
                <div>In a code block.</div>
                ```

                In code: `<b>`.
                """);
        pages("index.md");

        assertThatIllegalStateException().isThrownBy(this::generate).withMessage("""
                        The site has problems:
                          index.md: HTML is not supported: <div class="note">
                          index.md: HTML is not supported: <b>
                          index.md: HTML is not supported: </b>""");
    }

    @Test
    void acceptsTheKnownFencesOnlyInTheGuide() throws IOException {
        page("index.md", """
                # imgn script

                ```java
                class A {}
                ```

                ```script
                print(1);
                ```

                ```script invalid fixture=Heroes
                let a: i32 = "a";
                ```

                ```script trap
                print(1 / 0);
                ```

                ```xml
                <a/>
                ```

                ```shell
                ./mvnw verify
                ```

                ```text
                1
                ```

                ```kotlin
                class C
                ```

                ```script fixture=heroes
                print(1);
                ```

                ```
                untagged
                ```

                    indented code
                """);
        pages("index.md");
        write(language.resolve("README.md"), "# The language\n\n```\nuntagged\n```\n\n```ebnf\nrule = a ;\n```\n");

        assertThatIllegalStateException().isThrownBy(this::generate).withMessage("""
                        The site has problems:
                          index.md: unknown code block info string 'kotlin', not one of java, xml, shell, text or \
                        script [invalid|trap] [fixture=NAME]
                          index.md: unknown code block info string 'script fixture=heroes', not one of java, xml, \
                        shell, text or script [invalid|trap] [fixture=NAME]
                          index.md: unknown code block info string '', not one of java, xml, shell, text or \
                        script [invalid|trap] [fixture=NAME]
                          index.md: indented code is not supported, fence it: indented code""");
    }

    @Test
    void highlightsScriptCodeAndMarksBlocksThatFail() throws IOException {
        page("index.md", """
                # imgn script

                ```script
                let name = "Aria"; // a hero
                print(name.length + 1);
                ```

                ```script invalid
                let a: i32 = "a";
                ```

                ```script trap fixture=Heroes
                print(1 / 0);
                ```

                ```java
                var name = "Aria";
                ```
                """);
        pages("index.md");
        write(language.resolve("README.md"), "# The language\n\n```\nfn f() {}\n```\n\n```java\nvoid f() {}\n```\n");

        generate();

        assertThat(output.resolve("index.html"))
                .content(UTF_8)
                .contains("""
                        <pre><code class="language-script"><span class="keyword">let</span> name = \
                        <span class="string">&quot;Aria&quot;</span>; <span class="comment">// a hero</span>
                        print(name.length + <span class="number">1</span>);
                        </code></pre>""")
                .contains("<pre class=\"invalid\"><code class=\"language-script\"><span class=\"keyword\">let</span>")
                .contains("<pre class=\"trap\"><code class=\"language-script\">print(")
                .contains("<pre><code class=\"language-java\">var name = &quot;Aria&quot;;\n</code></pre>");
        assertThat(output.resolve("reference/index.html"))
                .content(UTF_8)
                .contains("<pre><code><span class=\"keyword\">fn</span> f() {}\n</code></pre>")
                .contains("<pre><code class=\"language-java\">void f() {}\n</code></pre>");
    }

    @Test
    void copiesTheThemeWithItsDirectories() throws IOException {
        page("index.md", "# imgn script");
        pages("index.md");
        write(Files.createDirectories(theme.resolve("fonts/latin")).resolve("text.woff2"), "font");

        generate();

        assertThat(output.resolve("fonts/latin/text.woff2")).hasContent("font");
        assertThat(output.resolve("style.css")).hasContent("body {}");
    }

    @Test
    void requiresAHomePage() throws IOException {
        page("modules.md", "# Modules");
        pages("modules.md");

        assertThatIllegalStateException()
                .isThrownBy(this::generate)
                .withMessage("The site has problems:\n  pages.txt: no index.md");
    }

    private void generate() throws IOException {
        SiteGenerator.generate(markdown, repository, theme, output);
    }

    private void page(String name, String content) throws IOException {
        write(markdown.resolve(name), content);
    }

    private void pages(String... names) throws IOException {
        write(markdown.resolve("pages.txt"), "# The pages, in order\n\n" + String.join("\n", names) + "\n");
    }

    private void reference(String... paths) throws IOException {
        write(markdown.resolve("reference.txt"), "# The reference, in order\n\n" + String.join("\n", paths) + "\n");
    }

    private static void write(Path file, String content) throws IOException {
        Files.writeString(file, content, UTF_8);
    }
}
