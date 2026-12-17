package be.imgn.script.docs;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.Heading;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.jspecify.annotations.Nullable;

/// A Markdown page of the site, parsed, with an identifier for each of its headings.
final class Page {

    private final String name;
    private final Path source;
    private final Section section;
    private final String output;
    private final Node document;
    private final @Nullable String title;
    private final int titles;
    private final Map<Heading, String> headingIds;

    private Page(String name, Path source, Section section, String output, Node document, HeadingCollector headings) {
        this.name = name;
        this.source = source;
        this.section = section;
        this.output = output;
        this.document = document;
        this.title = headings.title != null ? headings.title : headings.firstHeading;
        this.titles = headings.titles;
        this.headingIds = headings.ids;
    }

    /// Parses a page.
    ///
    /// @param name how problems name the page, such as `systems.md` or `docs/language/04-types.md`
    /// @param output the path of its HTML file in the site, such as `reference/04-types.html`
    static Page parse(Parser parser, String name, Path source, Section section, String output) throws IOException {
        var document = parser.parse(Files.readString(source, UTF_8));
        var headings = new HeadingCollector();
        document.accept(headings);
        return new Page(name, source.toAbsolutePath().normalize(), section, output, document, headings);
    }

    /// How problems name the page.
    String name() {
        return name;
    }

    /// The Markdown file, absolute.
    Path source() {
        return source;
    }

    Section section() {
        return section;
    }

    /// The path of the HTML file in the site, such as `index.html` or `reference/04-types.html`.
    String output() {
        return output;
    }

    Node document() {
        return document;
    }

    /// The page's title: the text of its first level-1 heading, or of its first heading if it has no level-1
    /// heading, as the reference's chapters have none; emphasized text in parentheses, such as a chapter's
    /// milestone tag `*(M4)*`, is left out. `null` if the page has no heading.
    @Nullable
    String title() {
        return title;
    }

    /// The number of level-1 headings; a page of the guide has exactly one, its title.
    int titles() {
        return titles;
    }

    @Nullable
    String id(Heading heading) {
        return headingIds.get(heading);
    }

    boolean hasAnchor(String id) {
        return headingIds.containsValue(id);
    }

    /// Returns the identifier of a heading: its text in lowercase, with spaces as hyphens and without the
    /// characters that are neither letters, digits, hyphens nor underscores, as GitHub writes them.
    static String slug(String text) {
        var slug = new StringBuilder();
        text.strip().toLowerCase(Locale.ROOT).codePoints().forEach(c -> {
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_') {
                slug.appendCodePoint(c);
            } else if (Character.isWhitespace(c)) {
                slug.append('-');
            }
        });
        return slug.toString();
    }

    /// A set of pages, which the navigation shows under its title.
    enum Section {
        GUIDE("Guide"),
        REFERENCE("Language reference");

        private final String title;

        Section(String title) {
            this.title = title;
        }

        String title() {
            return title;
        }
    }

    private static final class HeadingCollector extends AbstractVisitor {

        private final Map<Heading, String> ids = new HashMap<>();
        private final Set<String> used = new HashSet<>();
        private @Nullable String title;
        private @Nullable String firstHeading;
        private int titles;

        @Override
        public void visit(Heading heading) {
            var text = new StringBuilder();
            heading.accept(new TextCollector(text, true));
            var plain = new StringBuilder();
            heading.accept(new TextCollector(plain, false));
            var shown = plain.toString().strip();
            if (firstHeading == null) {
                firstHeading = shown;
            }
            if (heading.getLevel() == 1) {
                titles++;
                if (title == null) {
                    title = shown;
                }
            }
            var slug = slug(text.toString());
            var id = slug;
            for (var n = 1; !used.add(id); n++) {
                id = slug + "-" + n;
            }
            ids.put(heading, id);
        }
    }

    private static final class TextCollector extends AbstractVisitor {

        private final StringBuilder text;
        private final boolean tags;

        /// @param tags whether to collect the text of emphasized parentheses, such as `*(M4)*`
        TextCollector(StringBuilder text, boolean tags) {
            this.text = text;
            this.tags = tags;
        }

        @Override
        public void visit(Text node) {
            text.append(node.getLiteral());
        }

        @Override
        public void visit(Code node) {
            text.append(node.getLiteral());
        }

        @Override
        public void visit(Emphasis node) {
            if (!tags) {
                var inner = new StringBuilder();
                node.accept(new TextCollector(inner, true));
                var stripped = inner.toString().strip();
                if (stripped.startsWith("(") && stripped.endsWith(")")) {
                    return;
                }
            }
            visitChildren(node);
        }
    }
}
