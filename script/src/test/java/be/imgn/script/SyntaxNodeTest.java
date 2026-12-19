package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.SyntaxNode.Flag;
import be.imgn.script.SyntaxNode.Kind;
import be.imgn.script.SyntaxNode.Role;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// The syntax tree as stable API (design 3.8): the kinds of the top-level forms and their parts by role, a
/// declaration's name, type, initialiser and flags, an import's module and names, a construction's path and field
/// initialisers, a function's parameters, result type and body, and the values of literals.
class SyntaxNodeTest {

    private static final String EVERY_TOP_LEVEL_FORM = """
            import combat as fight;
            from loot import Coin, drop;

            export struct Point {
                x: i32 = 1,
                y: i32,
                fn sum(self) -> i32 { return self.x + self.y; }
                operator +(self, other: Point) -> Point { return Point { x: self.x + other.x, y }; }
            }

            enum Shape { Circle { radius: f32 }, Square(f32), Dot }

            export const LIMIT: i32 = 3;
            export global var total = 0;
            let y = 2;

            export fn grow(p: Point, by: i32) -> Point {
                return Point { x: p.x + by, y };
            }

            coroutine fn walk() { wait next; }

            on tick(dt) { print(dt); }

            print(LIMIT);
            """;

    private final Engine engine =
            Engine.builder().declareEvent("tick", ScriptType.F32).build();

    @Test
    void aWalkOverEveryTopLevelFormFindsEachPartByItsRole() {
        var root = treeOf(EVERY_TOP_LEVEL_FORM);

        assertThat(root.kind()).isEqualTo(Kind.MODULE);
        assertThat(root.children()).allMatch(item -> item.role().orElseThrow() == Role.ITEM);
        assertThat(root.children())
                .extracting(SyntaxNode::kind)
                .containsExactly(
                        Kind.MODULE_IMPORT,
                        Kind.FROM_IMPORT,
                        Kind.STRUCT_DECLARATION,
                        Kind.ENUM_DECLARATION,
                        Kind.CONSTANT_DECLARATION,
                        Kind.VARIABLE_DECLARATION,
                        Kind.VARIABLE_DECLARATION,
                        Kind.FUNCTION_DECLARATION,
                        Kind.FUNCTION_DECLARATION,
                        Kind.EVENT_HANDLER,
                        Kind.EXPRESSION_STATEMENT);
        var items = root.children();

        var moduleImport = items.get(0);
        assertName(moduleImport, Role.MODULE, "combat");
        assertName(moduleImport, Role.ALIAS, "fight");

        var fromImport = items.get(1);
        assertName(fromImport, Role.MODULE, "loot");
        assertThat(fromImport.children(Role.NAME)).extracting(this::textOf).containsExactly("Coin", "drop");
        assertThat(fromImport.children(Role.NAME)).extracting(SyntaxNode::text).allMatch(text -> text.isPresent());

        var struct = items.get(2);
        assertThat(struct.flags()).containsExactly(Flag.EXPORTED);
        assertName(struct, Role.NAME, "Point");
        var fields = struct.children(Role.FIELD);
        assertThat(fields).extracting(field -> nameOf(field)).containsExactly("x", "y");
        assertThat(part(fields.get(0), Role.TYPE).text()).contains("i32");
        assertThat(part(fields.get(0), Role.VALUE).value()).contains(1);
        assertThat(fields.get(1).child(Role.VALUE)).isEmpty();
        var method = part(struct, Role.METHOD);
        assertThat(method.kind()).isEqualTo(Kind.FUNCTION_DECLARATION);
        assertThat(nameOf(method)).isEqualTo("sum");
        assertThat(part(method, Role.PARAMETER).child(Role.TYPE)).isEmpty();
        var operator = part(struct, Role.OPERATOR);
        assertThat(operator.text()).contains("+");
        assertThat(operator.children(Role.PARAMETER)).extracting(this::nameOf).containsExactly("self", "other");

        var shape = items.get(3);
        assertThat(shape.children(Role.VARIANT)).extracting(this::nameOf).containsExactly("Circle", "Square", "Dot");
        assertThat(shape.children(Role.VARIANT).get(1).children(Role.FIELD))
                .singleElement()
                .satisfies(positional -> assertThat(positional.child(Role.NAME)).isEmpty());

        var constant = items.get(4);
        assertThat(constant.flags()).containsExactly(Flag.EXPORTED);
        assertName(constant, Role.NAME, "LIMIT");
        assertThat(part(constant, Role.TYPE).kind()).isEqualTo(Kind.NAMED_TYPE);
        assertThat(part(constant, Role.VALUE).value()).contains(3);

        var global = items.get(5);
        assertThat(global.flags()).containsExactlyInAnyOrder(Flag.EXPORTED, Flag.GLOBAL, Flag.MUTABLE);
        assertThat(global.child(Role.TYPE)).isEmpty();
        var local = items.get(6);
        assertThat(local.flags()).isEmpty();
        assertThat(nameOf(local)).isEqualTo("y");
        assertThat(textAt(part(local, Role.NAME).location())).isEqualTo("y");

        var grow = items.get(7);
        assertThat(grow.flags()).containsExactly(Flag.EXPORTED);
        assertName(grow, Role.NAME, "grow");
        var parameters = grow.children(Role.PARAMETER);
        assertThat(parameters).extracting(this::nameOf).containsExactly("p", "by");
        assertThat(parameters)
                .extracting(parameter -> textOf(part(parameter, Role.TYPE)))
                .containsExactly("Point", "i32");
        assertThat(part(grow, Role.RESULT_TYPE).text()).contains("Point");
        var body = part(grow, Role.BODY);
        assertThat(body.kind()).isEqualTo(Kind.BLOCK);
        var construction = part(part(body, Role.STATEMENT), Role.VALUE);
        assertThat(construction.kind()).isEqualTo(Kind.CONSTRUCTION_EXPRESSION);
        assertThat(part(construction, Role.PATH).text()).contains("Point");
        var initializers = construction.children(Role.FIELD);
        assertThat(initializers).extracting(this::nameOf).containsExactly("x", "y");
        assertThat(part(initializers.get(0), Role.VALUE).kind()).isEqualTo(Kind.BINARY_EXPRESSION);
        assertThat(initializers.get(0).flags()).isEmpty();

        var walk = items.get(8);
        assertThat(walk.flags()).containsExactly(Flag.COROUTINE);
        assertThat(walk.child(Role.RESULT_TYPE)).isEmpty();

        var handler = items.get(9);
        assertName(handler, Role.NAME, "tick");
        assertThat(handler.children(Role.PARAMETER)).extracting(this::nameOf).containsExactly("dt");
        assertThat(part(handler, Role.BODY).kind()).isEqualTo(Kind.BLOCK);

        var call = part(items.get(10), Role.VALUE);
        assertThat(call.kind()).isEqualTo(Kind.CALL_EXPRESSION);
        assertThat(part(call, Role.CALLEE).text()).contains("print");
        assertThat(part(call, Role.ARGUMENT).text()).contains("LIMIT");
    }

    @Test
    void aShorthandFieldInitializerHasItsNameAndNoValue() {
        var root = treeOf(EVERY_TOP_LEVEL_FORM);

        var shorthand = nodesIn(root).stream()
                .filter(node ->
                        node.kind() == Kind.FIELD_INITIALIZER && node.flags().contains(Flag.SHORTHAND))
                .toList();

        assertThat(shorthand).hasSize(2).allSatisfy(initializer -> {
            assertThat(nameOf(initializer)).isEqualTo("y");
            assertThat(initializer.child(Role.VALUE)).isEmpty();
            assertThat(textAt(initializer.location())).isEqualTo("y");
        });
    }

    @Test
    void aStringLiteralHasItsValueWithItsEscapesDecoded() {
        var text = """
                let plain = "Sword";
                let escaped = "a \\"quote\\"\\n\\\\ \\$ \\u{1F600}";
                """;

        var values = nodesIn(treeOf(text)).stream()
                .filter(node -> node.kind() == Kind.STRING_LITERAL)
                .map(node -> node.value().orElseThrow())
                .toList();

        assertThat(values).containsExactly("Sword", "a \"quote\"\n\\ $ \uD83D\uDE00");
    }

    @Test
    void anInterpolatedStringHasNoValueAndItsPartsAreItsChildren() {
        var text = "let hp = 3; let s = \"hp: ${hp}\\t!\";";

        var string = nodesIn(treeOf(text)).stream()
                .filter(node -> node.kind() == Kind.INTERPOLATED_STRING)
                .findFirst()
                .orElseThrow();

        assertThat(string.value()).isEmpty();
        assertThat(string.children()).allMatch(part -> part.role().orElseThrow() == Role.PART);
        assertThat(string.children())
                .extracting(SyntaxNode::kind)
                .containsExactly(Kind.STRING_PART, Kind.NAME_EXPRESSION, Kind.STRING_PART);
        assertThat(string.children())
                .extracting(part -> part.value().orElseGet(() -> part.text().orElseThrow()))
                .containsExactly("hp: ", "hp", "\t!");
    }

    @Test
    void numberAndBooleanLiteralsAndNamesHaveTheirValuesAndTexts() {
        var text = "let a = -7; let b = 7i64; let c = 1.5; let d = true; let e = a;";

        var values = nodesIn(treeOf(text)).stream()
                .filter(node -> node.role().orElse(null) == Role.VALUE)
                .map(node -> node.value().isPresent()
                        ? node.value().orElseThrow()
                        : node.text().orElseThrow())
                .toList();

        assertThat(values).containsExactly(-7, 7L, 1.5f, true, "a");
    }

    @Test
    @SuppressWarnings("NullAway")
    void aNodeIsComparedByValueAndChecksItsArguments() {
        var location = new SourceLocation("a.script", 1, 1, 0, 1);
        var leaf = new SyntaxNode(Kind.NAME, Role.NAME, location, List.of(), "a", null, Set.of());

        assertThat(leaf).isEqualTo(new SyntaxNode(Kind.NAME, Role.NAME, location, List.of(), "a", null, Set.of()));
        assertThat(leaf)
                .hasSameHashCodeAs(new SyntaxNode(Kind.NAME, Role.NAME, location, List.of(), "a", null, Set.of()));
        assertThat(leaf.toString()).isEqualTo("NAME (NAME) at 1:1 \"a\"");
        assertThat(leaf.child(Role.NAME)).isEmpty();
        assertThatThrownBy(() -> new SyntaxNode(Kind.NAME, null, location, List.of(), null, new Object(), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SyntaxNode(Kind.NAME, null, location, List.of(), null, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> leaf.child(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> leaf.children(null)).isInstanceOf(NullPointerException.class);
    }

    private SyntaxNode treeOf(String text) {
        var analysis = engine.analyze(Source.of("forms.script", text), engine.definitions());
        return analysis.syntaxTree();
    }

    private static List<SyntaxNode> nodesIn(SyntaxNode node) {
        var nodes = new ArrayList<SyntaxNode>();
        nodes.add(node);
        for (var child : node.children()) {
            nodes.addAll(nodesIn(child));
        }
        return nodes;
    }

    private static SyntaxNode part(SyntaxNode node, Role role) {
        return node.child(role).orElseThrow(() -> new AssertionError("no " + role + " in " + node));
    }

    private String nameOf(SyntaxNode node) {
        return textOf(part(node, Role.NAME));
    }

    private String textOf(SyntaxNode node) {
        return node.text().orElseThrow(() -> new AssertionError("no text in " + node));
    }

    private void assertName(SyntaxNode node, Role role, String name) {
        var named = part(node, role);
        assertThat(named.kind()).isEqualTo(Kind.NAME);
        assertThat(named.text()).contains(name);
        assertThat(textAt(named.location())).isEqualTo(name);
    }

    private String textAt(SourceLocation location) {
        return EVERY_TOP_LEVEL_FORM.substring(location.startOffset(), location.endOffset());
    }
}
