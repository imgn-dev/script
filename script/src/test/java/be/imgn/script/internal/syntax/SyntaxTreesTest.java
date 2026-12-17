package be.imgn.script.internal.syntax;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.SyntaxNode;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// [SyntaxTrees] (milestone 9 design 6.1): every kind of syntax record a module can hold, found from the sealed
/// hierarchies and the record components under [ModuleSyntax], is a node of the tree of a source that writes each
/// construct, with its children inside it and in source order.
class SyntaxTreesTest {

    /// A source that writes every construct of the language, one with a syntax error included.
    private static final String EVERY_CONSTRUCT = """
            import combat;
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
    void everyKindOfSyntaxRecordIsANodeOfTheTreeOfASourceThatWritesIt() {
        var kinds = nodeKindsUnder(ModuleSyntax.class);
        var tree = treeOf(EVERY_CONSTRUCT);

        assertThat(kinds).hasSizeGreaterThan(60);
        assertThat(kindsIn(tree)).containsAll(kinds);
    }

    @Test
    void theNodeKindsAreDistinctSimpleNames() {
        var classes = nodeClassesUnder(ModuleSyntax.class);

        assertThat(classes.stream().map(Class::getSimpleName).distinct()).hasSameSizeAs(classes);
    }

    @Test
    void eachChildIsInsideItsParentAndTheChildrenAreInSourceOrder() {
        var tree = treeOf(EVERY_CONSTRUCT);

        assertThat(tree.location().startOffset()).isZero();
        assertThat(tree.location().endOffset()).isEqualTo(EVERY_CONSTRUCT.length());
        assertNested(tree);
    }

    @Test
    void theWalkIsDeterministic() {
        assertThat(treeOf(EVERY_CONSTRUCT)).isEqualTo(treeOf(EVERY_CONSTRUCT));
    }

    @Test
    void aNodeWithoutASpanComponentSpansWhatItHolds() {
        var text = "fn f(a: i32) { let r = if a > 0 { 1 } else { 2 }; }";
        var ifArm = find(treeOf(text), "IfArm");

        assertThat(text.substring(
                        ifArm.location().startOffset(), ifArm.location().endOffset()))
                .isEqualTo("a > 0 { 1 }");
    }

    private static SyntaxNode treeOf(String text) {
        var source = new SourceText("every.script", text);
        var diagnostics = new DiagnosticBag(source);
        var tokens = Lexer.tokenize(source, diagnostics);
        return SyntaxTrees.of(Parser.parse(source, tokens, diagnostics));
    }

    private static Set<String> nodeKindsUnder(Class<?> root) {
        var kinds = new TreeSet<String>();
        for (var type : nodeClassesUnder(root)) {
            kinds.add(type.getSimpleName());
        }
        return kinds;
    }

    /// Returns the node classes reachable from `root`: the records of the syntax package that its components hold,
    /// alone or in a list, and the records those hold, through the permitted subclasses of sealed interfaces.
    private static List<Class<?>> nodeClassesUnder(Class<?> root) {
        var found = new LinkedHashSet<Class<?>>();
        var pending = new ArrayDeque<Class<?>>();
        pending.add(root);
        var seen = new LinkedHashSet<Class<?>>();
        while (!pending.isEmpty()) {
            var type = pending.poll();
            if (!seen.add(type)) {
                continue;
            }
            if (type.isSealed()) {
                pending.addAll(List.of(type.getPermittedSubclasses()));
            }
            if (type.isRecord()) {
                if (SyntaxTrees.isNodeClass(type)) {
                    found.add(type);
                }
                for (var component : type.getRecordComponents()) {
                    pending.addAll(syntaxClassesIn(component.getGenericType()));
                }
            }
        }
        return new ArrayList<>(found);
    }

    private static List<Class<?>> syntaxClassesIn(Type type) {
        if (type instanceof ParameterizedType parameterized) {
            var classes = new ArrayList<Class<?>>();
            for (var argument : parameterized.getActualTypeArguments()) {
                classes.addAll(syntaxClassesIn(argument));
            }
            return classes;
        }
        if (type instanceof Class<?> syntaxClass
                && syntaxClass.getPackageName().equals(SyntaxTrees.class.getPackageName())) {
            return List.of(syntaxClass);
        }
        return List.of();
    }

    private static List<String> kindsIn(SyntaxNode node) {
        var kinds = new ArrayList<String>();
        kinds.add(node.kind());
        for (var child : node.children()) {
            kinds.addAll(kindsIn(child));
        }
        return kinds;
    }

    private static SyntaxNode find(SyntaxNode node, String kind) {
        var found = findOrNull(node, kind);
        if (found == null) {
            throw new AssertionError("no " + kind + " in the tree");
        }
        return found;
    }

    private static @Nullable SyntaxNode findOrNull(SyntaxNode node, String kind) {
        if (node.kind().equals(kind)) {
            return node;
        }
        for (var child : node.children()) {
            var found = findOrNull(child, kind);
            if (found != null) {
                return found;
            }
        }
        return null;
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
