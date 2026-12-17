package be.imgn.script.docs;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.SourceToken;
import be.imgn.script.VmDefinitions;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlNodeRendererContext;
import org.jspecify.annotations.Nullable;

/// Renders fenced code blocks as the core renderer does, but with script code highlighted: each keyword, number,
/// string and comment in a `span` whose class the theme colours. The tokens come from the library's editor API
/// ([Engine#analyze(Source, VmDefinitions)]), so the site highlights script code as an editor does, and follows the
/// language as it changes.
final class CodeBlockRenderer implements NodeRenderer {

    /// The analysis names the module after the source; any valid module name does.
    private static final String SOURCE_NAME = "block.script";

    private final HtmlNodeRendererContext context;
    private final Predicate<FencedCodeBlock> isScript;
    private final Engine engine;
    private final VmDefinitions definitions;

    /// @param isScript whether a block holds script code
    /// @param engine the engine whose analysis gives the tokens: a block is analysed as a module of a new VM of it
    CodeBlockRenderer(HtmlNodeRendererContext context, Predicate<FencedCodeBlock> isScript, Engine engine) {
        this.context = context;
        this.isScript = isScript;
        this.engine = engine;
        this.definitions = engine.newVm(_ -> {}).definitions();
    }

    @Override
    public Set<Class<? extends Node>> getNodeTypes() {
        return Set.of(FencedCodeBlock.class);
    }

    @Override
    public void render(Node node) {
        var block = (FencedCodeBlock) node;
        var codeAttributes = new LinkedHashMap<String, String>();
        var info = block.getInfo().strip();
        if (!info.isEmpty()) {
            var space = info.indexOf(' ');
            codeAttributes.put("class", "language-" + (space < 0 ? info : info.substring(0, space)));
        }
        var html = context.getWriter();
        html.line();
        html.tag("pre", context.extendAttributes(block, "pre", Map.of()));
        html.tag("code", context.extendAttributes(block, "code", codeAttributes));
        if (isScript.test(block)) {
            highlight(block.getLiteral());
        } else {
            html.text(block.getLiteral());
        }
        html.tag("/code");
        html.tag("/pre");
        html.line();
    }

    // The analysis reports problems as diagnostics, never as exceptions, so any text gets its tokens: a fragment, a
    // block that shows an error, even a grammar rule. Text between tokens, and tokens without a colour, stay plain.
    private void highlight(String code) {
        var html = context.getWriter();
        var tokens = engine.analyze(Source.of(SOURCE_NAME, code), definitions).tokens().stream()
                .sorted(Comparator.comparingInt(token -> token.location().startOffset()))
                .toList();
        var position = 0;
        for (var token : tokens) {
            var start = token.location().startOffset();
            var end = token.location().endOffset();
            var style = style(token.kind());
            if (style == null || start < position || end > code.length()) {
                continue;
            }
            html.text(code.substring(position, start));
            html.tag("span", Map.of("class", style));
            html.text(code.substring(start, end));
            html.tag("/span");
            position = end;
        }
        html.text(code.substring(position));
    }

    private static @Nullable String style(SourceToken.Kind kind) {
        return switch (kind) {
            case KEYWORD -> "keyword";
            case NUMBER -> "number";
            case STRING -> "string";
            case COMMENT -> "comment";
            case IDENTIFIER, OPERATOR, PUNCTUATION, BAD -> null;
        };
    }
}
