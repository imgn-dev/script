package be.imgn.script.internal.syntax;

import be.imgn.script.SyntaxNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Turns a module's syntax tree into the [SyntaxNode] tree an editor walks (milestone 9 design 6.1).
///
/// The walk is generic over the syntax records, so that a new construct needs no change here: a node is a record of
/// this package; its children are the values of its components, alone or in a list, that are records of this
/// package; its span is its `span` component, or else the union of the spans it holds and of its children's spans.
/// The children are sorted by where they start, since components are not always declared in source order (a type's
/// methods come before its operator definitions). Only the records of this package are reflected on.
public final class SyntaxTrees {

    /// The accessors of the components of each syntax record, looked up once per record class.
    private static final ClassValue<List<Method>> ACCESSORS = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            var accessors = new ArrayList<Method>();
            for (RecordComponent component : type.getRecordComponents()) {
                accessors.add(component.getAccessor());
            }
            return List.copyOf(accessors);
        }
    };

    private static final String PACKAGE_NAME = SyntaxTrees.class.getPackageName();

    private SyntaxTrees() {}

    /// Returns the tree of `syntax`, whose root spans the whole source.
    public static SyntaxNode of(ModuleSyntax syntax) {
        var source = syntax.source();
        var children = new ArrayList<SyntaxNode>();
        for (var item : syntax.items()) {
            addChild(source, item, children);
        }
        children.sort(Comparator.comparingInt(child -> child.location().startOffset()));
        var whole = new SourceSpan(0, source.length());
        return new SyntaxNode(ModuleSyntax.class.getSimpleName(), source.locationOf(whole), children);
    }

    /// Returns whether `type` is the class of a node of the tree: a record of this package other than the spans,
    /// the tokens and the roots, which the walk handles apart.
    public static boolean isNodeClass(Class<?> type) {
        return type.isRecord()
                && type.getPackageName().equals(PACKAGE_NAME)
                && type != SourceSpan.class
                && type != Token.class
                && type != ModuleSyntax.class
                && type != SnippetSyntax.class;
    }

    private static SyntaxNode nodeOf(SourceText source, Record syntax) {
        var children = new ArrayList<SyntaxNode>();
        SourceSpan span = null;
        SourceSpan covered = null;
        for (var accessor : ACCESSORS.get(syntax.getClass())) {
            var value = valueOf(accessor, syntax);
            if (value instanceof SourceSpan held) {
                covered = covered == null ? held : union(covered, held);
                if (accessor.getName().equals("span")) {
                    span = held;
                }
            } else if (value instanceof List<?> list) {
                for (var element : list) {
                    addChild(source, element, children);
                }
            } else {
                addChild(source, value, children);
            }
        }
        children.sort(Comparator.comparingInt(child -> child.location().startOffset()));
        for (var child : children) {
            var location = child.location();
            var childSpan = new SourceSpan(location.startOffset(), location.endOffset());
            covered = covered == null ? childSpan : union(covered, childSpan);
        }
        var nodeSpan = span != null ? span : covered != null ? covered : SourceSpan.emptyAt(0);
        return new SyntaxNode(syntax.getClass().getSimpleName(), source.locationOf(nodeSpan), children);
    }

    private static SourceSpan union(SourceSpan first, SourceSpan second) {
        return new SourceSpan(Math.min(first.start(), second.start()), Math.max(first.end(), second.end()));
    }

    private static void addChild(SourceText source, @Nullable Object value, List<SyntaxNode> children) {
        if (value instanceof Record child && isNodeClass(child.getClass())) {
            children.add(nodeOf(source, child));
        }
    }

    private static @Nullable Object valueOf(Method accessor, Record syntax) {
        try {
            return accessor.invoke(syntax);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("cannot read " + accessor + " of a syntax record", e);
        }
    }
}
