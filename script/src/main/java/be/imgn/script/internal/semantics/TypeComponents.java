package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Splits types into the strongly connected components of what they contain, through collections included
/// (milestone 5 design 1.1): two types are in one component when each contains the other, which only a collection
/// allows, since a cycle of values held by value is an error (E0257). The types of a component hold each other as
/// recursive data.
///
/// The components come out in Tarjan's order: a component after every component its types contain. The walk uses an
/// explicit stack, since a module may declare a long chain of types.
final class TypeComponents {

    private final Map<TypeSymbol, List<TypeSymbol>> successors;
    private final Map<TypeSymbol, Integer> indexes = new HashMap<>();
    private final Map<TypeSymbol, Integer> lowLinks = new HashMap<>();
    private final Set<TypeSymbol> onStack = new HashSet<>();
    private final Deque<TypeSymbol> stack = new ArrayDeque<>();
    private final List<List<TypeSymbol>> components = new ArrayList<>();

    private TypeComponents(Map<TypeSymbol, List<TypeSymbol>> successors) {
        this.successors = successors;
    }

    /// Returns the components of `types`, each type's contained types given by `successors` (which holds an entry,
    /// possibly empty, for each of `types`, and names no other type), every component after those its types
    /// contain. The walks start from `types` in their order, so the result depends on that order only.
    static List<List<TypeSymbol>> of(List<TypeSymbol> types, Map<TypeSymbol, List<TypeSymbol>> successors) {
        var walk = new TypeComponents(successors);
        for (var type : types) {
            if (!walk.indexes.containsKey(type)) {
                walk.walkFrom(type);
            }
        }
        return walk.components;
    }

    private void walkFrom(TypeSymbol root) {
        var path = new ArrayDeque<Frame>();
        path.push(visit(root));
        while (!path.isEmpty()) {
            var frame = path.peek();
            if (frame.hasNext()) {
                var next = frame.next();
                if (!indexes.containsKey(next)) {
                    path.push(visit(next));
                } else if (onStack.contains(next)) {
                    lowerLowLink(frame.type(), indexOf(next));
                }
                continue;
            }
            path.pop();
            var parent = path.peek();
            if (parent != null) {
                lowerLowLink(parent.type(), lowLinkOf(frame.type()));
            }
            if (lowLinkOf(frame.type()) == indexOf(frame.type())) {
                popComponent(frame.type());
            }
        }
    }

    private Frame visit(TypeSymbol type) {
        var index = indexes.size();
        indexes.put(type, index);
        lowLinks.put(type, index);
        stack.push(type);
        onStack.add(type);
        return new Frame(type, requireNonNull(successors.get(type)));
    }

    private void lowerLowLink(TypeSymbol type, int candidate) {
        lowLinks.put(type, Math.min(lowLinkOf(type), candidate));
    }

    /// Pops the component whose first visited type is `root` off the stack.
    private void popComponent(TypeSymbol root) {
        var component = new ArrayList<TypeSymbol>();
        TypeSymbol member;
        do {
            member = stack.pop();
            onStack.remove(member);
            component.add(member);
        } while (member != root);
        components.add(component);
    }

    private int indexOf(TypeSymbol type) {
        return requireNonNull(indexes.get(type));
    }

    private int lowLinkOf(TypeSymbol type) {
        return requireNonNull(lowLinks.get(type));
    }

    /// A type on the walk's path, with the index of the next of its contained types to follow.
    private static final class Frame {

        private final TypeSymbol type;
        private final List<TypeSymbol> contained;
        private int next;

        Frame(TypeSymbol type, List<TypeSymbol> contained) {
            this.type = type;
            this.contained = contained;
        }

        TypeSymbol type() {
            return type;
        }

        boolean hasNext() {
            return next < contained.size();
        }

        TypeSymbol next() {
            var type = contained.get(next);
            next++;
            return type;
        }
    }
}
