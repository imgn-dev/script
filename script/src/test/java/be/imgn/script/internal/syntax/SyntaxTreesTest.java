package be.imgn.script.internal.syntax;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.SyntaxNode;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// [SyntaxTrees] (design 3.8): every kind of node is in the tree of a source that writes every construct, with each
/// name and literal in a node of its own, every child but the root with a role, inside its parent and in source
/// order.
class SyntaxTreesTest {

    /// The words that are names only after `wait`, which the tree keeps as flags or forms, not as names.
    private static final Set<String> CONTEXTUAL_WORDS = Set.of("next", "until", "ticks");

    /// A source that writes every construct of the language, one with a syntax error included.
    private static final String EVERY_CONSTRUCT = """
            import combat as fight;
            from combat import hit, Damage;

            struct Point {
                x: i32,
                y: i32,
                fn sum(self) -> i32 { return self.x + self.y; }
                operator +(self, other: Point) -> Point { return Point { x: self.x, y: other.y }; }
            }

            enum Shape { Circle { radius: f32 }, Square(f32), Dot }

            const LIMIT: i32 = 3;
            var total = 0;

            fn work(items: List<i32>, callback: fn(i32) -> (), maybe: string?) -> Option<i32> {
                let _ = items;
                let names = ["a": 1];
                let list = [1, 2, 3];
                var counter = -1;
                counter += 2;
                if counter > 0 { print("big"); } else if let Some(v) = items.get(0) { print(v); }
                while counter < 10 { counter = counter + 1; if counter == 5 { break; } continue; }
                for index, var value in items { print(value); }
                for i in 0..10 { print(i); }
                { print(1.5); print(7i64); }
                let block = { 1 };
                let chosen = if true { 1 } else { 2 };
                let matched = match counter {
                    0 => 1,
                    1 | 2 => 2,
                    i32.max => 3,
                    3..=4 => 4,
                    n => n,
                    _ => 0,
                };
                match maybe { null => print("none"), string s => print(s) }
                match Shape.Dot {
                    Shape.Circle { radius } => print(radius),
                    Shape.Square(side) => print(side),
                    Shape.Dot => print(0),
                }
                let made = new Gauge();
                let text = "count ${counter}";
                let element = list[(0)];
                let doubled = fn(x: i32) -> i32 => x * 2;
                let absent = null;
                let flag = !false;
                callback(element);
                return Some(1);
            }

            coroutine fn walk(steps: i32) {
                wait next; wait 0.5; wait until steps > 0; wait 30 ticks; let late = wait 1;
            }
            fn begin() { let walking = start walk(1); }

            on tick(dt) { print(dt); }
            let broken = ;
            """;

    @Test
    void everyKindIsANodeOfTheTreeOfASourceThatWritesEveryConstruct() {
        var tree = treeOf(EVERY_CONSTRUCT);

        assertThat(kindsIn(tree)).containsAll(EnumSet.allOf(SyntaxNode.Kind.class));
    }

    /// A component of a syntax record that the tree leaves out would leave its names and literals in a node that
    /// has neither text nor value: the innermost node around each holds it as its text or value.
    @Test
    void theInnermostNodeAroundEachNameAndLiteralHasATextOrAValue() {
        var source = new SourceText("every.script", EVERY_CONSTRUCT);
        var tokens = Lexer.tokenize(source, new DiagnosticBag(source));
        var tree = treeOf(EVERY_CONSTRUCT);

        var written = tokens.stream()
                .filter(token -> token.kind().category() == TokenCategory.IDENTIFIER
                        || token.kind().category() == TokenCategory.LITERAL)
                .filter(token -> !CONTEXTUAL_WORDS.contains(token.text()))
                .toList();

        assertThat(written).hasSizeGreaterThan(100);
        for (var token : written) {
            var innermost = innermostAround(tree, token.span());
            assertThat(innermost.text().isPresent() || innermost.value().isPresent())
                    .as("%s at %s, in %s", token.text(), token.span(), innermost)
                    .isTrue();
        }
    }

    @Test
    void eachChildIsInsideItsParentAndTheChildrenAreInSourceOrder() {
        var tree = treeOf(EVERY_CONSTRUCT);

        assertThat(tree.location().startOffset()).isZero();
        assertThat(tree.location().endOffset()).isEqualTo(EVERY_CONSTRUCT.length());
        assertThat(tree.role()).isEmpty();
        assertNested(tree);
    }

    @Test
    void everyNodeButTheRootHasARole() {
        assertThat(nodesIn(treeOf(EVERY_CONSTRUCT)).stream().skip(1))
                .allMatch(node -> node.role().isPresent());
    }

    @Test
    void theWalkIsDeterministic() {
        assertThat(treeOf(EVERY_CONSTRUCT)).isEqualTo(treeOf(EVERY_CONSTRUCT));
    }

    @Test
    void aNodeWithoutASpanOfItsOwnSpansWhatItHolds() {
        var text = "fn f(a: i32) { let r = if a > 0 { 1 } else { 2 }; }";
        var ifArm = find(treeOf(text), SyntaxNode.Kind.IF_ARM);

        assertThat(text.substring(
                        ifArm.location().startOffset(), ifArm.location().endOffset()))
                .isEqualTo("a > 0 { 1 }");
    }

    @Test
    void aWrapperIsTheNodeOfWhatItWrapsAndAConditionIsItsExpression() {
        var tree = treeOf("fn f(a: bool) { if a { } { } print(1); }");

        var body = find(tree, SyntaxNode.Kind.FUNCTION_DECLARATION)
                .child(SyntaxNode.Role.BODY)
                .orElseThrow();
        assertThat(body.children(SyntaxNode.Role.STATEMENT))
                .extracting(SyntaxNode::kind)
                .containsExactly(SyntaxNode.Kind.IF, SyntaxNode.Kind.BLOCK, SyntaxNode.Kind.EXPRESSION_STATEMENT);
        var arm = find(tree, SyntaxNode.Kind.IF_ARM);
        assertThat(arm.child(SyntaxNode.Role.CONDITION).orElseThrow().kind())
                .isEqualTo(SyntaxNode.Kind.NAME_EXPRESSION);
    }

    @Test
    void thePiecesOfAnInterpolatedStringSpanTheirTokens() {
        var text = "let s = \"a${1}b${ 2 }\";";
        var string = find(treeOf(text), SyntaxNode.Kind.INTERPOLATED_STRING);

        assertThat(string.children(SyntaxNode.Role.PART))
                .extracting(part -> text.substring(
                        part.location().startOffset(), part.location().endOffset()))
                .containsExactly("\"a${", "1", "}b${", "2", "}\"");
    }

    private static SyntaxNode treeOf(String text) {
        var source = new SourceText("every.script", text);
        var diagnostics = new DiagnosticBag(source);
        var tokens = Lexer.tokenize(source, diagnostics);
        return SyntaxTrees.of(Parser.parse(source, tokens, diagnostics));
    }

    private static List<SyntaxNode> nodesIn(SyntaxNode node) {
        var nodes = new ArrayList<SyntaxNode>();
        nodes.add(node);
        for (var child : node.children()) {
            nodes.addAll(nodesIn(child));
        }
        return nodes;
    }

    private static List<SyntaxNode.Kind> kindsIn(SyntaxNode node) {
        return nodesIn(node).stream().map(SyntaxNode::kind).toList();
    }

    /// Returns the innermost node of `node` whose location holds `span`.
    private static SyntaxNode innermostAround(SyntaxNode node, SourceSpan span) {
        for (var child : node.children()) {
            if (child.location().startOffset() <= span.start()
                    && span.end() <= child.location().endOffset()) {
                return innermostAround(child, span);
            }
        }
        return node;
    }

    private static SyntaxNode find(SyntaxNode node, SyntaxNode.Kind kind) {
        return nodesIn(node).stream()
                .filter(candidate -> candidate.kind() == kind)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + kind + " in the tree"));
    }

    private static void assertNested(SyntaxNode node) {
        var previousStart = node.location().startOffset();
        for (var child : node.children()) {
            assertThat(child.location().startOffset())
                    .as("%s in %s", child.kind(), node.kind())
                    .isGreaterThanOrEqualTo(previousStart);
            assertThat(child.location().endOffset())
                    .as("%s in %s", child.kind(), node.kind())
                    .isLessThanOrEqualTo(node.location().endOffset());
            previousStart = child.location().startOffset();
            assertNested(child);
        }
    }
}
