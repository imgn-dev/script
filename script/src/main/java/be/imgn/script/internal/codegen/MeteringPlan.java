package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.FunctionSymbol;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/// The metering of one unit of a metered compile (milestone 8 design EB3): which functions check the meter at
/// their entry, and the weight of each charge point, a function's entry, a loop's iterations and a heavy
/// branch, in steps.
///
/// **Metered functions** are those whose calls the unit's code cannot see whole: those on a cycle of its direct
/// calls, those reachable other than by a direct call of the unit's code (exported functions and the bridges of
/// host calls, event handlers, functions taken as values, lambdas, operator definitions, the `toString` of a type,
/// which a collection's text form calls, coroutine functions, which the scheduler resumes, and every function the
/// unit never calls directly), and those whose entry weight exceeds [#METERED_ENTRY_STEPS]. Every other function is
/// **folded**: each direct call of it adds its entry weight to the charge point that covers the call, and its
/// frames to its caller's depth.
///
/// **Regions.** A charge point covers its **region**: its code, up to the charge points nested in it, a loop's
/// body and a heavy branch, each charged where it starts. A region weighs `ceil(S / 256)` steps, `S` being
/// [CodeSizeEstimate]'s estimate of its code, plus the entry weights of the folded functions it calls; a
/// function's entry weighs one step more. A branch, an arm of an `if` or of a `match`, is **heavy** when its
/// region weighs more than [#HEAVY_BRANCH_STEPS]: a light one is charged with the code around it, whether it
/// runs or not. Each region's code is the estimate of the whole minus that of the nested charge points, so the
/// weights of a method cover its code. Sums saturate at [#SATURATION].
///
/// **Depth** (design CD2), in units of 128 bytes of interpreted stack: a metered function's depth weight is its own
/// frame ([FrameSizeEstimate]) plus the deepest chain of folded functions it calls, plus [#VALUE_PATH_UNITS] if it
/// can be reached through a function value, a slot or a call site: the adapter frames of that path.
final class MeteringPlan {

    /// The steps above which a function is metered.
    static final int METERED_ENTRY_STEPS = 256;

    /// The steps above which a branch is charged where it starts.
    static final int HEAVY_BRANCH_STEPS = 4;

    /// The largest weight: every sum saturates there.
    static final int SATURATION = 1 << 20;

    /// The bytes of code a step stands for.
    static final int BYTES_PER_STEP = 256;

    /// The depth units of the adapter frames of a call through a function value, a slot or a call site (design
    /// CD2).
    static final int VALUE_PATH_UNITS = 3;

    private static final String TO_STRING = "toString";

    /// The unit's functions, by symbol.
    private final IdentityHashMap<FunctionSymbol, BoundFunction> functions = new IdentityHashMap<>();

    /// The functions reached other than by a direct call of the unit's code.
    private final Set<FunctionSymbol> indirect = Collections.newSetFromMap(new IdentityHashMap<>());

    /// The direct callees of each function, among the unit's functions.
    private final IdentityHashMap<FunctionSymbol, List<FunctionSymbol>> callees = new IdentityHashMap<>();

    /// Whether each function asked about is metered.
    private final IdentityHashMap<FunctionSymbol, Boolean> metered = new IdentityHashMap<>();

    private final IdentityHashMap<FunctionSymbol, Integer> entryWeights = new IdentityHashMap<>();

    private final IdentityHashMap<FunctionSymbol, Integer> depthWeights = new IdentityHashMap<>();

    /// The weight of each region computed so far, by its statement, block or function body.
    private final IdentityHashMap<Object, Totals> totals = new IdentityHashMap<>();

    /// Plans the unit whose functions are `unitFunctions` and whose other code, its initialiser's statements or its
    /// snippet's body, is `otherCode`.
    MeteringPlan(List<BoundFunction> unitFunctions, List<BoundStatement> otherCode) {
        for (var function : unitFunctions) {
            functions.put(function.symbol(), function);
        }
        var called = Collections.<FunctionSymbol>newSetFromMap(new IdentityHashMap<>());
        for (var function : unitFunctions) {
            var symbol = function.symbol();
            var direct = new ArrayList<FunctionSymbol>();
            walkUses(new BoundStatement.BlockStatement(function.body()), direct);
            callees.put(symbol, direct);
            called.addAll(direct);
            if (symbol.exported()
                    || symbol.eventPath() != null
                    || symbol.coroutine()
                    || TO_STRING.equals(symbol.name())) {
                indirect.add(symbol);
            }
        }
        var fromOtherCode = new ArrayList<FunctionSymbol>();
        otherCode.forEach(statement -> walkUses(statement, fromOtherCode));
        called.addAll(fromOtherCode);
        for (var symbol : functions.keySet()) {
            if (!called.contains(symbol)) {
                indirect.add(symbol);
            }
        }
    }

    /// Adds to `direct` the unit's functions `statement` calls directly; records in [#indirect] those it reaches
    /// otherwise: taken as values, or called as operators.
    private void walkUses(BoundStatement statement, List<FunctionSymbol> direct) {
        new BoundTreeWalker(_ -> {}, expression -> {
                    switch (expression) {
                        case BoundExpression.Call call
                        when functions.containsKey(call.function()) -> direct.add(call.function());
                        case BoundExpression.FunctionConstant(var function, var _, var _)
                        when function instanceof FunctionSymbol symbol && functions.containsKey(symbol) ->
                            indirect.add(symbol);
                        case BoundExpression.OperatorCall call
                        when functions.containsKey(call.operator()) -> indirect.add(call.operator());
                        case BoundExpression.UnaryOperatorCall call
                        when functions.containsKey(call.operator()) -> indirect.add(call.operator());
                        default -> {
                            // Not a use of a function of the unit.
                        }
                    }
                })
                .walk(statement);
    }

    /// Returns whether `function`, a function of the unit, checks the meter at its entry.
    boolean isMetered(FunctionSymbol function) {
        var known = metered.get(function);
        if (known == null) {
            // A function on a cycle is metered before its weight is asked for, which would recurse forever.
            known = indirect.contains(function) || isOnCycle(function) || entryWeight(function) > METERED_ENTRY_STEPS;
            metered.put(function, known);
        }
        return known;
    }

    /// Returns whether `function` calls itself, directly or through other functions of the unit.
    private boolean isOnCycle(FunctionSymbol function) {
        var seen = Collections.<FunctionSymbol>newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<>(callees.getOrDefault(function, List.of()));
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (next == function) {
                return true;
            }
            if (seen.add(next)) {
                pending.addAll(callees.getOrDefault(next, List.of()));
            }
        }
        return false;
    }

    /// Returns the entry weight of `function`, a function of the unit: one step, plus its body's region.
    int entryWeight(FunctionSymbol function) {
        var weight = entryWeights.get(function);
        if (weight == null) {
            weight = saturated(1L
                    + regionWeight(Objects.requireNonNull(functions.get(function), "not a function of the unit")
                            .body()));
            entryWeights.put(function, weight);
        }
        return weight;
    }

    /// Returns the entry weight of a method whose code is `statements`, which no script code calls: an initialiser
    /// or a snippet.
    int entryWeight(List<BoundStatement> statements) {
        return statements.isEmpty() ? 1 : saturated(1L + regionWeight(blockOf(statements)));
    }

    /// Returns the depth weight of `function`, a function of the unit, in units: its own frame, plus the deepest
    /// chain of folded functions it calls, plus [#VALUE_PATH_UNITS] if it is reached other than by a direct call.
    int depthWeight(FunctionSymbol function) {
        var weight = depthWeights.get(function);
        if (weight == null) {
            var deepest = 0;
            for (var callee : callees.getOrDefault(function, List.of())) {
                if (!isMetered(callee)) {
                    deepest = Math.max(deepest, depthWeight(callee));
                }
            }
            var declared = Objects.requireNonNull(functions.get(function), "not a function of the unit");
            var frame = FrameSizeEstimate.units(
                    declared.parameters(), List.of(new BoundStatement.BlockStatement(declared.body())));
            var path = indirect.contains(function) ? VALUE_PATH_UNITS : 0;
            weight = saturated((long) frame + deepest + path);
            depthWeights.put(function, weight);
        }
        return weight;
    }

    /// Returns the depth weight of a method whose code is `statements`, in units: its own frame, plus the deepest
    /// chain of folded functions it calls, plus the deepest frame of the methods that initialise its module
    /// variables, which it calls. The host entry that runs it adds its own.
    int depthWeight(List<BoundStatement> statements) {
        var direct = new ArrayList<FunctionSymbol>();
        statements.forEach(statement -> walkUses(statement, direct));
        var initializer = 0;
        for (var statement : statements) {
            if (statement instanceof BoundStatement.ModuleVariableDeclaration) {
                initializer = Math.max(initializer, FrameSizeEstimate.units(List.of(), List.of(statement)));
            }
        }
        var deepest = 0;
        for (var callee : direct) {
            if (!isMetered(callee)) {
                deepest = Math.max(deepest, depthWeight(callee));
            }
        }
        return saturated((long) FrameSizeEstimate.units(List.of(), statements) + initializer + deepest);
    }

    /// Returns the weight of one iteration of `loop`: its condition, body and step, at least one step.
    int loopWeight(BoundStatement.Looping loop) {
        return Math.max(1, regionWeight(loop));
    }

    /// Returns the weight of `branch`, an arm of an `if` or a `match`: heavy when above [#HEAVY_BRANCH_STEPS].
    int branchWeight(BoundBlock branch) {
        return regionWeight(branch);
    }

    /// Returns whether `branch` is charged where it starts.
    boolean isHeavy(BoundBlock branch) {
        return branchWeight(branch) > HEAVY_BRANCH_STEPS;
    }

    /// Returns the weight of the region of the charge point `point`: a loop, whose region is an iteration, or a
    /// block, a function's body or a branch. Its own code and folded calls count, those of its nested charge points
    /// do not.
    private int regionWeight(Object point) {
        var whole = totalsOf(point);
        var bytes = whole.bytes();
        var folded = whole.folded();
        for (var nested : nestedChargePoints(point)) {
            var part = totalsOf(nested);
            bytes -= part.bytes();
            folded -= part.folded();
        }
        var steps = (Math.max(0, bytes) + BYTES_PER_STEP - 1) / BYTES_PER_STEP;
        return saturated(steps + Math.max(0, folded));
    }

    /// Returns the code size and folded calls of `point`, a statement or a block, nested charge points included.
    private Totals totalsOf(Object point) {
        var known = totals.get(point);
        if (known != null) {
            return known;
        }
        var statement = asStatement(point);
        var folded = new long[1];
        new BoundTreeWalker(_ -> {}, expression -> {
                    if (expression instanceof BoundExpression.Call call
                            && functions.containsKey(call.function())
                            && !isMetered(call.function())) {
                        folded[0] += entryWeight(call.function());
                    }
                })
                .walk(statement);
        // The code of a metered method, without what it adds at the method's entry, which the entry's one step covers.
        var bytes = CodeSizeEstimate.of(statement, true).shortJumpBytes() - CodeSizeEstimate.METERED_METHOD_BYTES;
        var computed = new Totals(bytes, folded[0]);
        totals.put(point, computed);
        return computed;
    }

    /// Returns the charge points nested in `point` that start regions of their own, at the first level: the body
    /// and the step of each loop, and each heavy branch, a block; the light branches are searched through.
    private List<Object> nestedChargePoints(Object point) {
        var found = new ArrayList<Object>();
        var pending = new ArrayDeque<Object>(partsOf(point));
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case BoundStatement.Loop loop -> {
                    found.add(loop.body());
                    found.addAll(loop.step());
                }
                case BoundStatement.CollectionLoop loop -> found.add(loop.body());
                case BoundBlock branch when isHeavy(branch) -> found.add(branch);
                case Object other -> partsOf(other).forEach(pending::push);
            }
        }
        return found;
    }

    /// Returns the parts of `point` that may hold charge points: the statements of a block or a loop, and the
    /// arms of a branch, as blocks.
    private static List<Object> partsOf(Object point) {
        var parts = new ArrayList<Object>();
        switch (point) {
            case BoundBlock block -> parts.addAll(block.statements());
            case BoundStatement.BlockStatement block ->
                parts.addAll(block.block().statements());
            case BoundStatement.Loop loop -> {
                parts.addAll(loop.body().statements());
                parts.addAll(loop.step());
            }
            case BoundStatement.CollectionLoop loop -> parts.addAll(loop.body().statements());
            case BoundStatement.If branch -> {
                branch.arms().forEach(arm -> parts.add(arm.block()));
                if (branch.elseBlock() != null) {
                    parts.add(branch.elseBlock());
                }
            }
            case BoundStatement.LoweredMatch match -> {
                for (var arm : match.arms()) {
                    if (arm.body() != null) {
                        parts.add(arm.body());
                    }
                }
                if (match.otherwise() != null) {
                    parts.add(match.otherwise());
                }
            }
            default -> {
                // No part holds a charge point.
            }
        }
        return parts;
    }

    private static BoundStatement asStatement(Object point) {
        return point instanceof BoundBlock block ? new BoundStatement.BlockStatement(block) : (BoundStatement) point;
    }

    private static BoundBlock blockOf(List<BoundStatement> statements) {
        return new BoundBlock(statements, null, true, statements.getFirst().span());
    }

    private static int saturated(long weight) {
        return (int) Math.min(weight, SATURATION);
    }

    /// The code of a subtree, in bytes, and the entry weights of the folded functions it calls.
    private record Totals(long bytes, long folded) {}
}
