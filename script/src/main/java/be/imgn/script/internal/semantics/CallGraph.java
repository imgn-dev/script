package be.imgn.script.internal.semantics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The calls between the functions of a module, a named function taken as a value counting as a call (milestone 6
/// design 1.4), and so does a `start` (milestone 10 design 2.2), and the module variables each function uses (reads
/// or assigns) directly, for [InitialisationOrder]. The bodies of the lambdas written in a function, at any depth,
/// count as its own, since nothing bounds when a function value runs. Functions and variables are numbered:
/// functions in source order, variables in declaration order, so that a set of variables is a [BitSet] whose
/// ascending order is the declaration order.
final class CallGraph {

    private final IdentityHashMap<FunctionSymbol, Integer> functionIndices = new IdentityHashMap<>();
    private final List<BitSet> directUses = new ArrayList<>();
    private final List<int[]> callees = new ArrayList<>();

    /// Builds the graph of `functions`, numbering module variables with `variableIndices`.
    CallGraph(List<BoundFunction> functions, IdentityHashMap<ModuleVariableSymbol, Integer> variableIndices) {
        for (var function : functions) {
            functionIndices.put(function.symbol(), functionIndices.size());
        }
        for (var function : functions) {
            var uses = new BitSet();
            var calledFunctions = new ArrayList<Integer>();
            Consumer<BoundStatement> onStatement = statement -> {
                if (statement instanceof BoundStatement.ModuleVariableStore store) {
                    uses.set(numberOf(variableIndices, store.variable()));
                } else if (statement instanceof BoundStatement.FieldStore store
                        && store.place().root() instanceof FieldPlace.PlaceRoot.ModuleVariableRoot root) {
                    uses.set(numberOf(variableIndices, root.variable()));
                }
            };
            Consumer<BoundExpression> onExpression = expression -> {
                var called = usedFunction(expression);
                if (expression instanceof BoundExpression.ModuleVariableRead read
                        && read.variable().importedFrom() == null) {
                    uses.set(numberOf(variableIndices, read.variable()));
                } else if (called != null) {
                    calledFunctions.add(numberOf(functionIndices, called));
                }
            };
            LambdaBodies.walk(new BoundStatement.BlockStatement(function.body()), onStatement, onExpression);
            directUses.add(uses);
            callees.add(calledFunctions.stream().mapToInt(Integer::intValue).toArray());
        }
    }

    /// Returns the function of the module whose module variables `expression` uses: the function it calls, if it is
    /// a call of a function or a method, a `start` of a coroutine function, which runs it at once (milestone 10
    /// design 2.2), or an operation that calls an operator definition (milestone 4 design 5); or the function it
    /// takes as a value (milestone 6 design 1.4), which may run whenever the value is called, so that taking it
    /// counts as calling it. A function of another module uses none of this module's variables: that module was
    /// installed before this one, so it imports nothing of it.
    static @Nullable FunctionSymbol usedFunction(BoundExpression expression) {
        var function = calledOrTaken(expression);
        return function == null || CompilingModule.isForeign(function) ? null : function;
    }

    private static @Nullable FunctionSymbol calledOrTaken(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Call call -> call.function();
            case BoundExpression.Start start -> start.function();
            case BoundExpression.FunctionConstant(FunctionSymbol function, var _, var _) -> function;
            case BoundExpression.OperatorCall call -> call.operator();
            case BoundExpression.UnaryOperatorCall call -> call.operator();
            default -> null;
        };
    }

    /// Returns the number of `function` in this graph.
    int indexOf(FunctionSymbol function) {
        return numberOf(functionIndices, function);
    }

    /// Returns, for each function by number, the module variables it uses directly or through the functions it
    /// calls.
    ///
    /// Functions that call each other, directly or through others, form a strongly connected component, and all use
    /// the same variables. Tarjan's algorithm finds the components, each after every component it calls, so
    /// that each component's set is computed once, from its members' direct uses and the finished sets of the
    /// components it calls. That takes time proportional to the number of functions and calls, plus one union
    /// of variable sets per call; the search keeps its own stack, so a long chain of calls cannot overflow the
    /// compiler's.
    List<BitSet> transitiveUses() {
        return new ComponentSearch().run();
    }

    private static <K> int numberOf(IdentityHashMap<K, Integer> indices, K key) {
        var index = indices.get(key);
        if (index == null) {
            throw new IllegalStateException("not part of the module: " + key);
        }
        return index;
    }

    /// The state of Tarjan's strongly connected components algorithm over this graph.
    private final class ComponentSearch {

        private static final int UNVISITED = -1;

        private final int functionCount = callees.size();
        private final int[] discoveryOrder = new int[functionCount];
        private final int[] lowLink = new int[functionCount];
        private final boolean[] onComponentStack = new boolean[functionCount];
        private final ArrayDeque<Integer> componentStack = new ArrayDeque<>();
        private final BitSet[] usesByFunction = new BitSet[functionCount];
        private int discovered;

        List<BitSet> run() {
            Arrays.fill(discoveryOrder, UNVISITED);
            for (var function = 0; function < functionCount; function++) {
                if (discoveryOrder[function] == UNVISITED) {
                    search(function);
                }
            }
            return List.of(usesByFunction);
        }

        /// Visits every function reachable from `root` depth first, with an explicit stack of frames.
        private void search(int root) {
            var frames = new ArrayDeque<Frame>();
            frames.push(discover(root));
            while (!frames.isEmpty()) {
                var frame = frames.peek();
                var function = frame.function();
                var calledFunctions = callees.get(function);
                if (frame.nextCallee < calledFunctions.length) {
                    var callee = calledFunctions[frame.nextCallee];
                    frame.nextCallee++;
                    if (discoveryOrder[callee] == UNVISITED) {
                        frames.push(discover(callee));
                    } else if (onComponentStack[callee]) {
                        lowLink[function] = Math.min(lowLink[function], discoveryOrder[callee]);
                    }
                } else {
                    frames.pop();
                    finish(function, frames.peek());
                }
            }
        }

        /// Ends the visit of `function`, whose callees have all been visited: it completes a component if it is the
        /// first discovered function of one, and passes its low link to its caller.
        private void finish(int function, @Nullable Frame caller) {
            if (lowLink[function] == discoveryOrder[function]) {
                completeComponent(function);
            }
            if (caller != null) {
                lowLink[caller.function()] = Math.min(lowLink[caller.function()], lowLink[function]);
            }
        }

        /// Numbers `function` in discovery order, pushes it on the component stack, and returns its frame.
        private Frame discover(int function) {
            discoveryOrder[function] = discovered;
            lowLink[function] = discovered;
            discovered++;
            componentStack.push(function);
            onComponentStack[function] = true;
            return new Frame(function);
        }

        /// Pops the component whose first discovered function is `root`, and gives all its functions the union of
        /// their direct uses and the uses of the components they call, which are complete.
        private void completeComponent(int root) {
            var members = new ArrayList<Integer>();
            int member;
            do {
                member = componentStack.pop();
                onComponentStack[member] = false;
                members.add(member);
            } while (member != root);
            var uses = new BitSet();
            for (var function : members) {
                uses.or(directUses.get(function));
                for (var callee : callees.get(function)) {
                    // A callee in this component has no set yet; its direct uses are added as a member.
                    var calleeUses = usesByFunction[callee];
                    if (calleeUses != null) {
                        uses.or(calleeUses);
                    }
                }
            }
            for (var function : members) {
                usesByFunction[function] = uses;
            }
        }
    }

    /// A function being visited by the search, and the position in its callees of the next one to follow.
    private static final class Frame {

        private final int function;
        private int nextCallee;

        Frame(int function) {
            this.function = function;
        }

        int function() {
            return function;
        }
    }
}
