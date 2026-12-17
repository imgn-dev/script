package be.imgn.script.docs;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.util.Objects.requireNonNull;

import be.imgn.script.Engine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jspecify.annotations.Nullable;

/// Turns the Markdown pages of the guide and of the language reference into the HTML pages of one site.
///
/// **The guide.** The Markdown directory holds its pages and `pages.txt`, which lists them in the order of the
/// navigation, one file name per line; `index.md` is the home page of the site. Each page has one level-1
/// heading, its title. A code block is fenced, with one of the info strings [Fence] lists.
///
/// **The reference.** The Markdown directory also holds `reference.txt`, which lists the pages of the reference in
/// the order of the navigation, one path per line, relative to the repository: `docs/language/README.md` first,
/// whose directory is the reference's own, and every other Markdown file of that directory, then any other
/// document published with it, such as `docs/DIAGNOSTICS.md`. They stay where they are, read on GitHub as well,
/// and are written to `reference/` in the site: the first as `index.html`, the others under their file name in
/// lowercase. A page's title is its first heading; its code blocks are not checked, and those without an info
/// string are highlighted as script code.
///
/// **Links.** A link goes to a Markdown file by its relative path, as on GitHub (`systems.md`,
/// `../../../../docs/language/05-declarations.md`), optionally to one of its headings (`systems.md#declaring` or
/// `#declaring`, by the heading's identifier as GitHub writes it); to a class in the API documentation
/// (`api:be.imgn.script.Engine`); or to a web page (`https://...`). A link to a published page goes to its HTML
/// page; a link to another file of the repository goes to that file on GitHub. Every other link is an error, and so
/// are images and HTML outside code.
///
/// The theme directory holds `template.html`, where `{{title}}`, `{{navigation}}` and `{{content}}` are replaced by
/// those of each page, and `{{root}}` by the path from the page to the root of the site, and the files to copy
/// beside the pages, such as style sheets, with their directories.
///
/// Every problem found, such as a broken link, is reported at once, and fails the generation.
public final class SiteGenerator {

    private static final int ARGUMENTS = 4;
    private static final String PAGES = "pages.txt";
    private static final String REFERENCE = "reference.txt";
    private static final String HOME = "index.md";
    private static final String TEMPLATE = "template.html";
    private static final String REFERENCE_DIRECTORY = "reference/";
    private static final String GITHUB = "https://github.com/imgn-dev/script/";
    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());

    private final Parser parser = Parser.builder().extensions(EXTENSIONS).build();
    private final List<String> problems = new ArrayList<>();
    private final Map<Path, Page> pages = new LinkedHashMap<>();
    private final Path repository;

    private SiteGenerator(Path repository) {
        this.repository = repository.toAbsolutePath().normalize();
    }

    /// Generates the site.
    ///
    /// @param args the Markdown directory of the guide, the repository, the theme directory and the output
    ///     directory
    /// @throws IllegalArgumentException if there are not four arguments
    /// @throws IOException if a file cannot be read or written
    public static void main(String[] args) throws IOException {
        if (args.length != ARGUMENTS) {
            throw new IllegalArgumentException(
                    "Usage: SiteGenerator <markdown directory> <repository> <theme directory> <output>");
        }
        generate(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Path.of(args[ARGUMENTS - 1]));
    }

    /// Generates the site.
    ///
    /// @throws IllegalStateException listing every problem found, if any
    static void generate(Path markdown, Path repository, Path theme, Path output) throws IOException {
        var generator = new SiteGenerator(repository);
        generator.readGuide(markdown);
        generator.readReference(markdown);
        generator.check();
        if (!generator.problems.isEmpty()) {
            throw new IllegalStateException("The site has problems:\n  " + String.join("\n  ", generator.problems));
        }
        generator.write(theme, output);
    }

    private void readGuide(Path markdown) throws IOException {
        var listed = listed(markdown.resolve(PAGES));
        var names = new HashSet<String>();
        for (var name : listed) {
            var file = markdown.resolve(name);
            if (!name.endsWith(".md") || !Files.isRegularFile(file)) {
                problems.add(PAGES + ": no page " + name);
            } else if (!names.add(name)) {
                problems.add(PAGES + ": " + name + " is listed twice");
            } else {
                var page = Page.parse(parser, name, file, Page.Section.GUIDE, htmlName(name));
                if (page.titles() == 0) {
                    problems.add(name + ": no level-1 heading for the title");
                } else if (page.titles() > 1) {
                    problems.add(name + ": " + page.titles() + " level-1 headings; a page has one, its title");
                }
                pages.put(page.source(), page);
            }
        }
        if (!names.contains(HOME)) {
            problems.add(PAGES + ": no " + HOME);
        }
        for (var name : markdownFiles(markdown)) {
            if (!listed.contains(name)) {
                problems.add(name + ": not listed in " + PAGES);
            }
        }
    }

    private void readReference(Path markdown) throws IOException {
        var listed = listed(markdown.resolve(REFERENCE));
        if (listed.isEmpty()) {
            problems.add(REFERENCE + ": no page");
            return;
        }
        var outputs = new HashSet<String>();
        var files = new ArrayList<Path>();
        for (var name : listed) {
            readReferencePage(name, files, outputs);
        }
        if (!files.isEmpty()) {
            // A file of the repository is in a directory.
            var directory = requireNonNull(files.getFirst().getParent());
            for (var name : markdownFiles(directory)) {
                if (!files.contains(directory.resolve(name))) {
                    problems.add(repository.relativize(directory.resolve(name)) + ": not listed in " + REFERENCE);
                }
            }
        }
    }

    // Reads a page of the reference, the first of the files read being its home page.
    private void readReferencePage(String name, List<Path> files, Set<String> outputs) throws IOException {
        var file = repository.resolve(name).normalize();
        if (!name.endsWith(".md") || !file.startsWith(repository) || !Files.isRegularFile(file)) {
            problems.add(REFERENCE + ": no page " + name);
            return;
        }
        var output = REFERENCE_DIRECTORY
                + (files.isEmpty() ? "index.html" : htmlName(file.getFileName().toString())).toLowerCase(Locale.ROOT);
        if (files.contains(file)) {
            problems.add(REFERENCE + ": " + name + " is listed twice");
        } else if (!outputs.add(output)) {
            problems.add(REFERENCE + ": " + name + " would be written to " + output + " as another page is");
        } else {
            files.add(file);
            var page = Page.parse(parser, name, file, Page.Section.REFERENCE, output);
            if (page.title() == null) {
                problems.add(name + ": no heading for the title");
            }
            pages.put(page.source(), page);
        }
    }

    private static List<String> listed(Path list) throws IOException {
        return Files.readAllLines(list, UTF_8).stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    private static String htmlName(String markdownName) {
        return markdownName.substring(0, markdownName.length() - ".md".length()) + ".html";
    }

    private static Set<String> markdownFiles(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".md"))
                    .collect(TreeSet::new, Set::add, Set::addAll);
        }
    }

    private void check() {
        for (var page : pages.values()) {
            page.document().accept(new AbstractVisitor() {
                @Override
                public void visit(Link link) {
                    resolve(page, link);
                    visitChildren(link);
                }

                @Override
                public void visit(Image image) {
                    problems.add(page.name() + ": images are not supported: " + image.getDestination());
                }

                // HTML would bypass the link check and the image ban. In a code block or code span, it is text.
                @Override
                public void visit(HtmlBlock html) {
                    problems.add(page.name() + ": HTML is not supported: " + firstLine(html.getLiteral()));
                }

                @Override
                public void visit(HtmlInline html) {
                    problems.add(page.name() + ": HTML is not supported: " + firstLine(html.getLiteral()));
                }

                @Override
                public void visit(FencedCodeBlock block) {
                    var info = block.getInfo().strip();
                    if (page.section() == Page.Section.GUIDE
                            && Fence.parse(info).isEmpty()) {
                        problems.add(page.name() + ": unknown code block info string '" + info + "', not one of "
                                + Fence.OTHERS + " or script [invalid|trap] [fixture=NAME]");
                    }
                }

                @Override
                public void visit(IndentedCodeBlock block) {
                    problems.add(page.name() + ": indented code is not supported, fence it: "
                            + firstLine(block.getLiteral()));
                }
            });
        }
    }

    private static String firstLine(String text) {
        return text.strip().lines().findFirst().orElse("");
    }

    private void resolve(Page page, Link link) {
        var destination = link.getDestination();
        if (isExternal(page, destination)) {
            return;
        }
        if (destination.startsWith(ApiLinks.SCHEME)) {
            var className = destination.substring(ApiLinks.SCHEME.length());
            ApiLinks.href(className)
                    .ifPresentOrElse(
                            href -> link.setDestination(root(page) + href),
                            () -> problems.add(page.name() + ": no API documentation for " + className));
            return;
        }
        var hash = destination.indexOf('#');
        var target = hash < 0 ? destination : destination.substring(0, hash);
        var anchor = hash < 0 ? null : destination.substring(hash + 1);
        var file = page.source().resolveSibling(target).normalize();
        var targetPage = target.isEmpty() ? page : pages.get(file);
        if (targetPage == null) {
            linkToGitHub(page, link, file);
        } else if (anchor != null && !targetPage.hasAnchor(anchor)) {
            problems.add(page.name() + ": no heading " + anchor + " in " + targetPage.name());
        } else if (!target.isEmpty()) {
            link.setDestination(href(page, targetPage) + (anchor == null ? "" : "#" + anchor));
        }
    }

    // A file the site does not publish, such as a design document, is read on GitHub, on the default branch.
    private void linkToGitHub(Page page, Link link, Path file) {
        var destination = link.getDestination();
        if (!file.startsWith(repository) || !Files.exists(file)) {
            problems.add(page.name() + ": broken link to " + destination);
            return;
        }
        var hash = destination.indexOf('#');
        var path = repository.relativize(file).toString().replace('\\', '/');
        link.setDestination(GITHUB
                + (Files.isDirectory(file) ? "tree/main/" : "blob/main/")
                + path
                + (hash < 0 ? "" : destination.substring(hash)));
    }

    // An empty destination and a web link are not resolved: the first is a problem, the second is checked for https.
    private boolean isExternal(Page page, String destination) {
        if (destination.isEmpty()) {
            problems.add(page.name() + ": empty link destination");
        } else if (destination.startsWith("http://")) {
            problems.add(page.name() + ": insecure link, use https: " + destination);
        }
        return destination.isEmpty() || destination.startsWith("http://") || destination.startsWith("https://");
    }

    private static String href(Page from, Page to) {
        var directory = from.output().substring(0, from.output().lastIndexOf('/') + 1);
        return to.output().startsWith(directory) ? to.output().substring(directory.length()) : root(from) + to.output();
    }

    // The path from a page to the root of the site: the reference's pages are one directory down.
    private static String root(Page page) {
        return "../".repeat((int) page.output().chars().filter(c -> c == '/').count());
    }

    private void write(Path theme, Path output) throws IOException {
        var template = Files.readString(theme.resolve(TEMPLATE), UTF_8);
        var engine = Engine.create();
        Files.createDirectories(output.resolve(REFERENCE_DIRECTORY));
        for (var page : pages.values()) {
            var renderer = HtmlRenderer.builder()
                    .extensions(EXTENSIONS)
                    .nodeRendererFactory(
                            context -> new CodeBlockRenderer(context, block -> isScript(page, block), engine))
                    .attributeProviderFactory(context -> (node, tagName, attributes) -> {
                        if (node instanceof Heading heading) {
                            var id = page.id(heading);
                            if (id != null) {
                                attributes.put("id", id);
                            }
                        } else if (node instanceof FencedCodeBlock block && tagName.equals("pre")) {
                            var marker = marker(page, block);
                            if (marker != null) {
                                attributes.put("class", marker);
                            }
                        }
                    })
                    .build();
            var html = template.replace("{{title}}", escape(title(page)))
                    .replace("{{navigation}}", navigation(page))
                    .replace("{{root}}", root(page))
                    .replace("{{content}}", renderer.render(page.document()));
            Files.writeString(output.resolve(page.output()), html, UTF_8);
        }
        var templateFile = theme.resolve(TEMPLATE);
        try (var files = Files.walk(theme)) {
            for (var file : files.filter(file -> !file.equals(templateFile)).toList()) {
                var target = output.resolve(theme.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(file, target, REPLACE_EXISTING);
                }
            }
        }
    }

    private static boolean isScript(Page page, FencedCodeBlock block) {
        var info = block.getInfo().strip();
        if (page.section() == Page.Section.REFERENCE) {
            return info.isEmpty();
        }
        return Fence.parse(info).map(fence -> fence.kind().isScript()).orElse(false);
    }

    // The class of a block that does not compile, or traps, which the theme marks.
    private static @Nullable String marker(Page page, FencedCodeBlock block) {
        var fence = Fence.parse(block.getInfo().strip()).orElse(null);
        if (page.section() != Page.Section.GUIDE || fence == null) {
            return null;
        }
        return switch (fence.kind()) {
            case SCRIPT_INVALID -> "invalid";
            case SCRIPT_TRAP -> "trap";
            case JAVA, SCRIPT, XML, SHELL, TEXT -> null;
        };
    }

    private static String title(Page page) {
        var title = String.valueOf(page.title());
        return page.output().equals("index.html") ? title : title + " · imgn script";
    }

    private String navigation(Page current) {
        var navigation = new StringBuilder();
        for (var section : Page.Section.values()) {
            navigation.append("<h2>").append(escape(section.title())).append("</h2>\n<ul>\n");
            for (var page : pages.values()) {
                if (page.section() != section) {
                    continue;
                }
                navigation
                        .append("<li><a href=\"")
                        .append(href(current, page))
                        .append('"')
                        .append(page == current ? " aria-current=\"page\"" : "")
                        .append('>')
                        .append(escape(String.valueOf(page.title())))
                        .append("</a></li>\n");
            }
            navigation.append("</ul>\n");
        }
        return navigation.toString().strip();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
