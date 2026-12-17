package be.imgn.script.docs;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

/// The guide's pages as the tests read them: their code blocks, and where their examples live.
final class Guide {

    /// The pages, with `pages.txt`.
    static final Path MARKDOWN = Path.of("src/main/markdown");

    /// The Java examples, one package per page, which also holds the page's fixtures.
    static final Path EXAMPLES = Path.of("src/test/java/be/imgn/script/docs/examples");

    /// The scripts the Java examples load, one directory per page.
    static final Path SCRIPTS = Path.of("src/test/resources/be/imgn/script/docs/examples");

    /// The module examples, one directory per page, holding one directory per module.
    static final Path MODULES = Path.of("src/test/resources/modules");

    private static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create()))
            .includeSourceSpans(IncludeSourceSpans.BLOCKS)
            .build();

    private Guide() {}

    /// Returns the pages, in the order of `pages.txt`.
    static List<String> pages() {
        return lines(MARKDOWN.resolve("pages.txt")).stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    /// Returns the name of a page's example package: its file name without `.md` and hyphens.
    static String examplePackage(String page) {
        return page.substring(0, page.length() - ".md".length()).replace("-", "");
    }

    /// Returns the fenced code blocks of every page.
    static List<Block> blocks() {
        var blocks = new ArrayList<Block>();
        for (var name : pages()) {
            Page page;
            try {
                page = Page.parse(PARSER, name, MARKDOWN.resolve(name), Page.Section.GUIDE, name);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            page.document().accept(new AbstractVisitor() {
                @Override
                public void visit(FencedCodeBlock block) {
                    blocks.add(new Block(
                            name,
                            block.getSourceSpans().getFirst().getLineIndex() + 1,
                            block.getInfo().strip(),
                            block.getLiteral().lines().toList()));
                }
            });
        }
        return blocks;
    }

    /// Returns whether a block's lines occur in a file, as a run of consecutive lines, each side with its common
    /// leading indentation removed; blank lines count, as empty lines.
    static boolean occursIn(List<String> block, List<String> file) {
        var wanted = unindent(block);
        for (var start = 0; start + wanted.size() <= file.size(); start++) {
            if (unindent(file.subList(start, start + wanted.size())).equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    /// Returns the files under a directory, none if it does not exist.
    static List<Path> files(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Returns a file's lines.
    static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file, UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> unindent(List<String> lines) {
        var indent = lines.stream()
                .filter(line -> !line.isBlank())
                .mapToInt(line -> line.length() - line.stripLeading().length())
                .min()
                .orElse(0);
        return lines.stream()
                .map(line -> line.isBlank() ? "" : line.substring(indent).stripTrailing())
                .toList();
    }

    /// A fenced code block of a page.
    ///
    /// @param page the page's file name
    /// @param line the 1-based line of its opening fence
    /// @param info its info string
    /// @param lines its lines
    record Block(String page, int line, String info, List<String> lines) {

        @Override
        public String toString() {
            return page + ":" + line;
        }
    }
}
